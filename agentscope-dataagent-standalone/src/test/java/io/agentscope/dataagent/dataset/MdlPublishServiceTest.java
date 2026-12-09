/*
 * Copyright 2024-2026 the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.agentscope.dataagent.dataset;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.dataagent.dataset.parser.ColumnSchema;
import io.agentscope.dataagent.web.persistence.jpa.DatasetEntity;
import io.agentscope.dataagent.web.persistence.jpa.DatasetGroupEntity;
import io.agentscope.dataagent.web.persistence.jpa.DatasetGroupRepository;
import io.agentscope.dataagent.web.persistence.jpa.DatasetRepository;
import io.agentscope.dataagent.web.persistence.jpa.ExternalDataSourceEntity;
import io.agentscope.dataagent.web.persistence.jpa.ExternalDataSourceRepository;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Locks the workspace-as-truth publishing contract (specs/019 M2, ADR 0033): a publish means
 * reconcile → staging copy → validate --strict → build → per-view and per-cube dry-runs →
 * atomic snapshot swap; the official cube query argv is exercised, the manifest keeps the
 * {@code MdlCatalog} shape, failures preserve the previous snapshot, and the baseline funnel
 * coalesces via the assemble-start tick.
 */
class MdlPublishServiceTest {

    private DatasetRepository datasetRepository;
    private DatasetGroupRepository groupRepository;
    private ExternalDataSourceRepository externalSources;
    private final ObjectMapper mapper = new ObjectMapper();

    private final Map<String, DatasetEntity> datasetsById = new LinkedHashMap<>();
    private final Map<String, DatasetGroupEntity> groupsById = new HashMap<>();
    private final Map<String, ExternalDataSourceEntity> externalSourcesById = new LinkedHashMap<>();

    /** Scriptable probe outcome; most tests keep the default "everything reachable". */
    private WrenSourceProber.ProbeReport probeReport = WrenSourceProber.ProbeReport.success();

    private FakeWrenCli wren;
    private MdlSeeder seeder;
    private Path mdlHome;
    private Path ws;
    private Path groupRoot;
    private MdlPublishService service;
    private MdlWorkspaceService workspaceService;
    private final List<Object> publicationEvents = new ArrayList<>();

    @TempDir Path tempDir;

    @BeforeEach
    void setUp() {
        datasetRepository = mock(DatasetRepository.class);
        groupRepository = mock(DatasetGroupRepository.class);
        externalSources = mock(ExternalDataSourceRepository.class);
        wren = new FakeWrenCli();
        mdlHome = tempDir.resolve("mdl");
        WrenProperties wrenProps =
                new WrenProperties("wren", mdlHome.toString(), "dataagent", "mysql", 10);
        DatasetStoreProperties storeProps = mock(DatasetStoreProperties.class);
        when(storeProps.url()).thenReturn("jdbc:mysql://127.0.0.1:3306/data_agent?useSSL=false");
        when(storeProps.username()).thenReturn("root");
        when(storeProps.password()).thenReturn("p");
        workspaceService = new MdlWorkspaceService(wrenProps, wren);
        WrenTypeNormalizer normalizer = new WrenTypeNormalizer(wrenProps, wren, mapper);
        seeder = new MdlSeeder(datasetRepository, workspaceService, normalizer);
        MdlWorkspaceReader reader =
                new MdlWorkspaceReader(wrenProps, workspaceService, datasetRepository);
        service =
                new MdlPublishService(
                        datasetRepository,
                        groupRepository,
                        externalSources,
                        mapper,
                        wrenProps,
                        wren,
                        new WrenProfileHome(
                                wrenProps,
                                storeProps,
                                externalSources,
                                new ExternalDataSourcePolicy("127.0.0.1:3306,127.0.0.1:13306")),
                        (source, datasets) -> probeReport,
                        seeder,
                        workspaceService,
                        reader,
                        publicationEvents::add);
        ws = mdlHome.resolve("g1").resolve("workspace");
        groupRoot = mdlHome.resolve("g1");

        when(datasetRepository.findByGroupId(anyString()))
                .thenAnswer(
                        inv ->
                                datasetsById.values().stream()
                                        .filter(d -> d.getGroupId().equals(inv.getArgument(0)))
                                        .toList());
        when(datasetRepository.findById(anyString()))
                .thenAnswer(inv -> Optional.ofNullable(datasetsById.get(inv.getArgument(0))));
        when(groupRepository.findById(anyString()))
                .thenAnswer(inv -> Optional.ofNullable(groupsById.get(inv.getArgument(0))));
        when(groupRepository.save(any(DatasetGroupEntity.class)))
                .thenAnswer(inv -> inv.getArgument(0));
        when(externalSources.findById(anyString()))
                .thenAnswer(
                        inv -> Optional.ofNullable(externalSourcesById.get(inv.getArgument(0))));
        when(externalSources.findAll())
                .thenAnswer(inv -> new ArrayList<>(externalSourcesById.values()));
    }

    // ------------------------------------------------------------------ fixtures

    @Test
    void startupRetainsAnUnrecoverableGroupFenceAndContinuesRecoveringHealthyGroups()
            throws IOException {
        registerGroup("g1");
        registerGroup("g2");
        Files.createDirectories(groupRoot);
        Files.writeString(groupRoot.resolve(MdlPublicationStore.JOURNAL), "corrupt intent");
        var other = mdlHome.resolve("g2");
        Files.createDirectories(other.resolve("published"));
        Files.writeString(other.resolve("published/old"), "old snapshot");
        Files.writeString(other.resolve("mdl.json"), "{\"version\":0}");
        Files.writeString(
                other.resolve(MdlPublicationStore.JOURNAL),
                "{\"format\":1,\"previousVersion\":0,\"nextVersion\":1,\"directory\":true,\"manifest\":true}");
        service.recoverPublications();
        assertTrue(MdlPublicationStore.pending(groupRoot));
        assertFalse(MdlPublicationStore.pending(other));
        assertEquals("old snapshot", Files.readString(other.resolve("published/old")));
        var operations =
                new KnowledgeBaseOperations(
                        new WrenProperties("wren", mdlHome.toString(), "dataagent", "mysql", 10));
        org.junit.jupiter.api.Assertions.assertThrows(
                DatasetException.class, () -> operations.requireQueryReady("g1"));
        operations.requireQueryReady("g2");
    }

    @Test
    void annotationCleanupFailureCannotUndoCommittedPublicationOrSuppressItsEvent()
            throws IOException {
        registerGroup("g1");
        registerDataset("a", "g1", "orders", new String[][] {{"id", "bigint"}});
        assertTrue(service.prepareModeling("g1").ok());
        var logDirectory = ws.resolve(".platform/draft-changes.jsonl");
        Files.createDirectories(logDirectory);
        Files.writeString(logDirectory.resolve("locked-fixture"), "prevent directory deletion");
        var result = service.publish("g1");
        assertTrue(result.ok());
        assertEquals(1, result.mdlVersion());
        assertEquals(1, groupsById.get("g1").getMdlVersion());
        assertEquals(1, publicationEvents.size());
        assertTrue(result.issues().stream().anyMatch(issue -> "cleanup".equals(issue.source())));
        assertFalse(Files.exists(groupRoot.resolve(MdlPublicationStore.JOURNAL)));
        assertTrue(Files.exists(groupRoot.resolve("published/target/mdl.json")));
    }

    @Test
    void onlySuccessfulPublicationEmitsQueryPreparationEvent() throws IOException {
        registerGroup("g1");
        registerDataset("a", "g1", "orders", new String[][] {{"id", "bigint"}});
        assertTrue(service.prepareModeling("g1").ok());
        assertTrue(publicationEvents.isEmpty());
        assertTrue(service.publish("g1").ok());
        assertEquals(
                List.of(new PublishedQueryProjectChanged(groupsById.get("g1").getOwnerId(), "g1")),
                publicationEvents);
        write("views/bad/metadata.yml", "name: bad\n");
        write("views/bad/sql.yml", "statement: SELECT * FROM missing_model\n");
        wren.onBuild =
                () -> {
                    throw new DatasetException("编译失败", 502);
                };
        org.junit.jupiter.api.Assertions.assertThrows(
                DatasetException.class, () -> service.publish("g1"));
        assertEquals(1, publicationEvents.size());
    }

    @Test
    void preparationDoesNotPublishAndPublicationCoversOnlyItsStartingRevision() throws IOException {
        registerGroup("g1");
        registerDataset("a", "g1", "orders", new String[][] {{"id", "bigint"}});
        var group = groupsById.get("g1");
        org.springframework.test.util.ReflectionTestUtils.setField(group, "modelingRevision", 1L);
        assertTrue(service.prepareModeling("g1").ok());
        assertTrue(Files.exists(ws.resolve("models/orders/metadata.yml")));
        assertFalse(Files.exists(groupRoot.resolve("mdl.json")));
        assertEquals(0, group.getMdlVersion());
        wren.onBuild =
                () -> {
                    var newer =
                            new DatasetGroupEntity("g1", group.getOwnerId(), group.getName(), "");
                    org.springframework.test.util.ReflectionTestUtils.setField(
                            newer, "modelingRevision", 2L);
                    groupsById.put("g1", newer);
                };
        assertTrue(service.publish("g1").ok());
        org.mockito.Mockito.verify(groupRepository).coverModelingRevision("g1", 1L);
        org.mockito.Mockito.verify(groupRepository, org.mockito.Mockito.never())
                .coverModelingRevision("g1", 2L);
        assertTrue(groupsById.get("g1").isModelingPending());
    }

    @Test
    void assetTimeColumnsBesideTheSnapshotAreNotADraftChange() throws IOException {
        registerGroup("g1");
        registerDataset("ds_a", "g1", "orders", new String[][] {{"amount", "BIGINT"}});
        assertTrue(service.publish("g1").ok());
        Files.writeString(groupRoot.resolve("published").resolve(PublishedAssetWindows.FILE), "{}");
        org.junit.jupiter.api.Assertions.assertFalse(service.preview("g1").changed());
    }

    @Test
    void questionVerificationDoesNotPublishAndUnconfirmedQuestionDoesNotBlockPublication()
            throws IOException {
        registerGroup("g1");
        registerDataset("ds_a", "g1", "orders", new String[][] {{"amount", "BIGINT"}});
        assertTrue(service.publish("g1").ok());
        String before = Files.readString(groupRoot.resolve("mdl.json"));
        write("views/sales/metadata.yml", "name: sales\nproperties:\n  description: 有效营收\n");
        write("views/sales/sql.yml", "statement: SELECT amount FROM orders WHERE amount > 0\n");
        write(
                "knowledge/questions/sales.yml",
                "question: 销售额是多少\n"
                        + "definition: 有效订单金额，不扣退款\n"
                        + "sql: SELECT SUM(amount) AS total FROM orders\n"
                        + "required: false\n");
        var gateway =
                new io.agentscope.dataagent.runtime.wren.WrenQueryGateway() {
                    @Override
                    public WrenCallResult call(
                            String group, String tool, Map<String, Object> args) {
                        throw new AssertionError(
                                "Published gateway must not be used for draft validation");
                    }

                    @Override
                    public void invalidate(String group) {}

                    @Override
                    public WrenCallResult callDraft(
                            String group, Path project, String profile, String sql, int limit) {
                        assertEquals("g1", group);
                        assertEquals(groupRoot.resolve("scratch"), project);
                        assertTrue(sql.contains("SUM(amount)"));
                        assertEquals("dataagent", profile);
                        return new WrenCallResult(
                                true, "{\"columns\":[\"total\"],\"rows\":[{\"total\":1050}]}");
                    }
                };
        var result = service.validateQuestion("g1", "sales", gateway);
        assertEquals("EXECUTED", result.status());
        assertEquals(
                "SELECT SUM(amount) AS total FROM orders", result.validation().evidence().sql());
        assertEquals("sales", result.validation().evidence().views().get(0).name());
        assertTrue(
                result.validation().evidence().views().get(0).sql().contains("WHERE amount > 0"));
        assertEquals(before, Files.readString(groupRoot.resolve("mdl.json")));
        assertTrue(service.publish("g1").ok());
        assertFalse(Files.exists(groupRoot.resolve("published/knowledge/sql/sales.md")));
        var questionWorkspace =
                new MdlWorkspaceService(
                        new WrenProperties("wren", mdlHome.toString(), "dataagent", "mysql", 10),
                        wren);
        new MdlQuestionStore(questionWorkspace).decide("g1", "sales", true, "alice");
        assertTrue(service.publish("g1").ok());
        assertTrue(Files.exists(groupRoot.resolve("published/knowledge/sql/sales.md")));
    }

    @Test
    void slowCaliberBuildReleasesWorkspaceLockAndCleansOnlyItsOwnCopy() throws Exception {
        registerGroup("g1");
        registerDataset("ds_a", "g1", "orders", new String[][] {{"amount", "BIGINT"}});
        assertTrue(service.publish("g1").ok());
        Path legacy = workspaceService.copyToScratch("g1");
        String hash = MdlQuestionStore.semanticModelHash(ws);
        var building = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        wren.onBuild =
                () -> {
                    building.countDown();
                    try {
                        assertTrue(resume.await(10, TimeUnit.SECONDS));
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                        throw new AssertionError(ex);
                    }
                };
        var executor = Executors.newFixedThreadPool(2);
        try {
            var verification =
                    executor.submit(
                            () ->
                                    service.planDraftCubeQueries(
                                            "g1", List.of(List.of("orders")), hash));
            assertTrue(building.await(5, TimeUnit.SECONDS));
            var read =
                    executor.submit(
                            () ->
                                    workspaceService.withWorkspaceLock(
                                            "g1",
                                            () ->
                                                    Files.isRegularFile(
                                                            ws.resolve("wren_project.yml"))));
            assertTrue(read.get(3, TimeUnit.SECONDS));
            Path privateCopy;
            try (var children = Files.list(groupRoot)) {
                privateCopy =
                        children.filter(
                                        p ->
                                                p.getFileName()
                                                        .toString()
                                                        .startsWith("caliber-verify-"))
                                .findFirst()
                                .orElseThrow();
            }
            assertTrue(Files.isRegularFile(privateCopy.resolve("wren_project.yml")));
            resume.countDown();
            assertNull(verification.get(5, TimeUnit.SECONDS).get(0).error());
            assertFalse(Files.exists(privateCopy));
            assertTrue(Files.isDirectory(legacy));
            Files.writeString(
                    ws.resolve("relationships.yml"), "# changed after selecting questions\n");
            int commands = wren.calls.size();
            assertEquals(
                    409,
                    assertThrows(
                                    DatasetException.class,
                                    () ->
                                            service.planDraftCubeQueries(
                                                    "g1", List.of(List.of("orders")), hash))
                            .status());
            assertEquals(commands, wren.calls.size());
        } finally {
            resume.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void verificationKeepsExpansionButFailsWhenTheDatabaseRejectsAColumn() throws IOException {
        // spec149 P0: Wren 0.18 dry-plan expands unknown columns, so EXPLAIN decides.
        registerGroup("g1");
        registerDataset("ds_a", "g1", "orders", new String[][] {{"amount", "BIGINT"}});
        assertTrue(service.publish("g1").ok());
        wren.failDryRunFor = "stat_date";

        var plans =
                service.planDraft(
                        "g1",
                        List.of(
                                "SELECT SUM(amount) AS total FROM orders",
                                "SELECT SUM(amount) AS total FROM orders WHERE stat_date >"
                                        + " '2026-10-01'"));

        assertNull(plans.get(0).error());
        assertEquals("planned", plans.get(1).expanded());
        assertTrue(plans.get(1).error().startsWith("数据库校验未通过"), plans.get(1).error());
        assertTrue(
                service.planDraftSql("g1", "SELECT amount FROM orders WHERE stat_date IS NULL")
                        .startsWith("数据库校验未通过"));
        assertNull(service.planDraftSql("g1", "SELECT amount FROM orders"));
        assertTrue(wren.connectionFiles.stream().noneMatch(Files::exists));
    }

    @Test
    void confirmedQuestionRejectedByExplainIsLeftOutWithoutBlockingPublication()
            throws IOException {
        registerGroup("g1");
        registerDataset("ds_a", "g1", "orders", new String[][] {{"amount", "BIGINT"}});
        assertTrue(service.publish("g1").ok());
        write(
                "knowledge/questions/bad.yml",
                "question: 十月销售额\n"
                        + "definition: 金额合计\n"
                        + "sql: SELECT SUM(amount) AS total FROM orders WHERE stat_date >="
                        + " '2026-10-01'\n");
        var questions =
                new MdlQuestionStore(
                        new MdlWorkspaceService(
                                new WrenProperties(
                                        "wren", mdlHome.toString(), "dataagent", "mysql", 10),
                                wren));
        questions.decide("g1", "bad", true, "alice");
        wren.failDryRunFor = "stat_date";

        var result = service.publish("g1");

        assertTrue(result.ok(), String.valueOf(result.issues()));
        assertFalse(Files.exists(groupRoot.resolve("published/knowledge/sql/bad.md")));
        var bad =
                questions.list("g1").stream()
                        .filter(r -> r.question().id().equals("bad"))
                        .findFirst()
                        .orElseThrow();
        assertEquals("FAILED", bad.status());
        assertTrue(bad.validation().error().contains("数据库校验未通过"));
    }

    @Test
    void confirmedQuestionFailingDryPlanIsLeftOutWithoutBlockingPublication() throws IOException {
        registerGroup("g1");
        registerDataset("ds_a", "g1", "orders", new String[][] {{"amount", "BIGINT"}});
        assertTrue(service.publish("g1").ok());
        write(
                "knowledge/questions/good.yml",
                "question: 销售额\ndefinition: 金额合计\nsql: SELECT SUM(amount) AS total FROM orders\n");
        write(
                "knowledge/questions/bad.yml",
                "question: 退款额\ndefinition: 退款合计\nsql: SELECT SUM(refund) AS total FROM orders\n");
        var questions =
                new MdlQuestionStore(
                        new MdlWorkspaceService(
                                new WrenProperties(
                                        "wren", mdlHome.toString(), "dataagent", "mysql", 10),
                                wren));
        questions.decide("g1", "good", true, "alice");
        questions.decide("g1", "bad", true, "alice");
        wren.failDryPlanFor = "refund";
        DraftChangeLog.record(
                groupRoot.resolve("workspace"),
                "knowledge/questions/good.yml",
                "question",
                "alice");

        var result = service.publish("g1");

        assertTrue(result.ok());
        // ADR0111: after a publish the draft equals the snapshot, so its annotations are spent.
        assertTrue(DraftChangeLog.read(groupRoot.resolve("workspace")).isEmpty());
        assertTrue(Files.exists(groupRoot.resolve("published/knowledge/sql/good.md")));
        assertFalse(Files.exists(groupRoot.resolve("published/knowledge/sql/bad.md")));
        assertTrue(
                result.issues().stream()
                        .anyMatch(
                                i ->
                                        "warning".equals(i.severity())
                                                && "questions".equals(i.source())
                                                && i.message().startsWith("「退款额」发布检查未通过")));
        var bad =
                questions.list("g1").stream()
                        .filter(r -> r.question().id().equals("bad"))
                        .findFirst()
                        .orElseThrow();
        assertEquals("FAILED", bad.status());
        assertTrue(bad.validation().error().contains("column not found"));
    }

    private DatasetGroupEntity registerGroup(String groupId) {
        DatasetGroupEntity g = new DatasetGroupEntity(groupId, "owner", "KB " + groupId, null);
        groupsById.put(groupId, g);
        return g;
    }

    private void registerDataset(String id, String groupId, String name, String[][] columns) {
        DatasetEntity d = new DatasetEntity();
        d.setId(id);
        d.setGroupId(groupId);
        d.setOwnerId("owner");
        d.setName(name);
        d.setTableName("ds_" + id);
        d.setSchemaName("data_agent");
        d.setDescription(name);
        d.setCreatedAt(Instant.parse("2026-09-01T00:00:00Z"));
        setColumns(d, columns);
        datasetsById.put(id, d);
    }

    /** Like {@link #registerDataset} but the table lives on an external datasource. */
    private void registerExternalDataset(
            String id, String groupId, String name, String sourceId, String[][] columns) {
        DatasetEntity d = new DatasetEntity();
        d.setId(id);
        d.setGroupId(groupId);
        d.setOwnerId("owner");
        d.setName(name);
        d.setTableName(name + "_tbl");
        d.setSchemaName("shop");
        d.setDescription(name);
        d.setOrigin("datasource");
        d.setExternalDataSourceId(sourceId);
        d.setCreatedAt(Instant.parse("2026-09-01T00:00:00Z"));
        setColumns(d, columns);
        datasetsById.put(id, d);
    }

    private void registerExternalSource(String id, String kind, String url) {
        externalSourcesById.put(
                id,
                new ExternalDataSourceEntity(
                        id, "owner", "源「" + id + "」", kind, url, "u", "p", true));
    }

    private void setColumns(DatasetEntity d, String[][] columns) {
        List<ColumnSchema> schema = new ArrayList<>();
        for (String[] c : columns) {
            schema.add(new ColumnSchema(c[0], c[0], c[1], true, c.length > 2 ? c[2] : null));
        }
        try {
            d.setColumnSchemaJson(mapper.writeValueAsString(schema));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private void write(String relative, String content) throws IOException {
        Path file = ws.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    /**
     * spec149: Cubes ship only when a caliber list generated them and a person reviewed and
     * verified every row; writes such a list over model {@code orders} with full conclusions.
     */
    private void reviewedCaliberCube(String name, String measure) throws IOException {
        String yaml =
                "model: orders\nname: "
                        + name
                        + "\nscenario:\n  subject: 订单\n  measures:\n    - {column: amount, name: "
                        + measure
                        + "}\ncalibers:\n  - {name: 全部订单, where: {id: '1'}}\n";
        write("calibers/" + name + ".yml", yaml);
        assertTrue(CaliberCompiler.sync(ws).isEmpty());
        CaliberList list = CaliberList.parse("calibers/" + name + ".yml", yaml).list();
        java.util.Map<String, CaliberReviews.RowReview> rows = new java.util.TreeMap<>();
        for (CaliberList.Caliber c : list.calibers()) {
            String h = CaliberSources.hash(c);
            rows.put(
                    c.name(), new CaliberReviews.RowReview(h, "alice", "t", h, "alice", "t", null));
        }
        java.util.Map<String, CaliberReviews.ListReview> all =
                new java.util.TreeMap<>(CaliberReviews.read(ws));
        all.put(
                "calibers/" + name + ".yml",
                new CaliberReviews.ListReview(
                        CaliberReviews.scenarioHash(list),
                        "alice",
                        "t",
                        rows,
                        new java.util.TreeMap<>()));
        CaliberReviews.write(ws, all);
    }

    private JsonNode manifestModel(JsonNode mdl, String name) {
        for (JsonNode node : mdl.get("models")) {
            if (name.equals(node.get("name").asText())) {
                return node;
            }
        }
        throw new AssertionError("model not in manifest: " + name);
    }

    // ------------------------------------------------------------------ end to end

    @Test
    void publishesWorkspaceEndToEnd() throws IOException {
        registerGroup("g1");
        registerDataset(
                "o1",
                "g1",
                "orders",
                new String[][] {
                    {"id", "bigint", "订单ID"},
                    {"customer_id", "bigint", null},
                    {"amount", "decimal", "金额"},
                    {"status", "varchar", null}
                });
        registerDataset(
                "c1",
                "g1",
                "customers",
                new String[][] {{"id", "bigint", "客户ID"}, {"name", "varchar", null}});

        MdlTypes.MdlPublishResult first = service.publishBaseline("g1");
        assertTrue(first.ok(), String.valueOf(first.issues()));
        assertEquals("PUBLISHED", first.mdlState());
        assertEquals(1, first.mdlVersion());
        assertTrue(Files.exists(ws.resolve("models/orders/metadata.yml")));

        // The agent (or the HITL card) adds relationship/cube/view files on top of the seed.
        write(
                "relationships.yml",
                """
                relationships:
                - name: orders_customers
                  models:
                  - orders
                  - customers
                  join_type: MANY_TO_ONE
                  condition: orders.customer_id = customers.id
                """);
        reviewedCaliberCube("revenue", "total_valid_revenue");
        // A hand-written Cube was never reviewed: it stays out of the version with a warning.
        write("cubes/manual/metadata.yml", "name: manual\nbase_object: orders\n");
        write("views/monthly/metadata.yml", "name: monthly\nproperties:\n  description: 月度销售额\n");
        write("views/monthly/sql.yml", "statement: >-\n  SELECT 1\n");

        MdlTypes.MdlPublishResult second = service.publish("g1");
        assertTrue(second.ok(), String.valueOf(second.issues()));
        assertEquals(2, second.mdlVersion());
        assertTrue(
                second.issues().stream().anyMatch(i -> i.message().contains("cubes/manual")),
                String.valueOf(second.issues()));
        assertFalse(Files.exists(groupRoot.resolve("published/cubes/manual")));
        assertTrue(Files.exists(groupRoot.resolve("published/cubes/revenue_metrics/metadata.yml")));

        // ADR 0033 D6: the cube dry-run used the official pure-SQL argv.
        assertTrue(
                wren.calls.stream()
                        .anyMatch(
                                c ->
                                        c.equals(
                                                "cube query --cube revenue_metrics --measures"
                                                        + " total_valid_revenue --sql-only")),
                String.valueOf(wren.calls));
        assertTrue(wren.calls.stream().anyMatch(c -> c.equals("context validate --strict")));
        assertTrue(wren.calls.stream().anyMatch(c -> c.equals("context build")));

        // Snapshot: build output present for the runtime, platform files never leave the
        // workspace, the pinned profile marker is added.
        assertTrue(
                Files.exists(groupRoot.resolve("published").resolve("target").resolve("mdl.json")));
        assertTrue(
                Files.exists(
                        groupRoot
                                .resolve("published")
                                .resolve("models")
                                .resolve("orders")
                                .resolve("metadata.yml")));
        assertEquals(
                "profile=dataagent\n",
                Files.readString(
                        groupRoot.resolve("published").resolve("wren-source.properties"),
                        StandardCharsets.UTF_8));
        try (Stream<Path> published = Files.walk(groupRoot.resolve("published"))) {
            assertFalse(published.anyMatch(p -> p.getFileName().toString().equals(".platform")));
        }

        // Manifest keeps the MdlCatalog shape.
        JsonNode mdl =
                mapper.readTree(
                        Files.readString(groupRoot.resolve("mdl.json"), StandardCharsets.UTF_8));
        assertEquals(2, mdl.get("version").asInt());
        JsonNode orders = manifestModel(mdl, "orders");
        assertEquals("o1", orders.get("datasetId").asText());
        JsonNode relation = mdl.get("relations").get(0);
        assertEquals("o1", relation.get("sourceDatasetId").asText());
        assertEquals("c1", relation.get("targetDatasetId").asText());
        assertEquals("customer_id", relation.get("sourceColumn").asText());
        assertEquals("id", relation.get("targetColumn").asText());
        JsonNode cube = mdl.get("cubes").get(0);
        assertEquals("revenue_metrics", cube.get("name").asText());
        assertEquals("total_valid_revenue", cube.get("measures").get(0).get("name").asText());
        assertEquals(2, mdl.get("views").size());

        // The held-back hand-written Cube keeps the draft different from the publication; once it
        // is removed the diff card converges.
        MdlTypes.MdlPreview preview = service.preview("g1");
        assertTrue(preview.changed());
        Files.delete(ws.resolve("cubes/manual/metadata.yml"));
        Files.delete(ws.resolve("cubes/manual"));
        preview = service.preview("g1");
        assertFalse(preview.changed());
        assertTrue(
                preview.publishedFiles().stream().noneMatch(f -> f.path().startsWith("target/")));
        assertTrue(
                preview.publishedFiles().stream()
                        .noneMatch(f -> f.path().equals("wren-source.properties")));
    }

    // ------------------------------------------------------------------ failure handling

    @Test
    void emptyViewDoesNotBlockPublishingButSqlWithoutMetadataDoes() throws IOException {
        registerGroup("g1");
        registerDataset("o1", "g1", "orders", new String[][] {{"id", "bigint", "订单ID"}});
        Files.createDirectories(ws.resolve("views/empty_view"));
        assertTrue(service.validate("g1").ok());
        assertTrue(service.publish("g1").ok());
        assertFalse(Files.exists(groupRoot.resolve("published/views/empty_view")));

        write("views/incomplete_view/sql.yml", "statement: SELECT id FROM orders\n");
        var validation = service.validate("g1");
        assertFalse(validation.ok());
        assertTrue(
                validation.issues().stream()
                        .anyMatch(issue -> "incomplete_view".equals(issue.incompleteView())));
        var failed = service.publish("g1");
        assertFalse(failed.ok());
        assertTrue(
                failed.issues().stream()
                        .anyMatch(issue -> "incomplete_view".equals(issue.incompleteView())));
        assertEquals(1, failed.mdlVersion());

        Files.delete(ws.resolve("views/incomplete_view/sql.yml"));
        assertTrue(service.publish("g1").ok());
    }

    @Test
    void cubeDryRunFailureFailsFirstPublish() throws IOException {
        registerGroup("g1");
        registerDataset(
                "o1",
                "g1",
                "orders",
                new String[][] {{"id", "bigint", null}, {"amount", "decimal", "金额"}});
        assertTrue(seeder.reconcile("g1").issues().isEmpty());
        reviewedCaliberCube("broken", "total");
        wren.failCubeQuery = true;

        MdlTypes.MdlPublishResult result = service.publishBaseline("g1");

        assertFalse(result.ok());
        assertTrue(
                result.issues().stream()
                        .anyMatch(i -> i.message().contains("Cube「broken_metrics」试跑失败")),
                String.valueOf(result.issues()));
        assertEquals("FAILED", result.mdlState());
        assertFalse(Files.exists(groupRoot.resolve("published")));
    }

    @Test
    void failedPublishKeepsPreviousSnapshot() throws IOException {
        registerGroup("g1");
        registerDataset(
                "o1",
                "g1",
                "orders",
                new String[][] {{"id", "bigint", null}, {"amount", "decimal", "金额"}});
        assertTrue(service.publishBaseline("g1").ok());
        assertFalse(Files.exists(groupRoot.resolve("published").resolve("cubes")));

        reviewedCaliberCube("broken", "total");
        wren.failCubeQuery = true;

        MdlTypes.MdlPublishResult result = service.publish("g1");

        assertFalse(result.ok());
        // Workspace-as-truth (ADR 0033 D3): the old snapshot keeps serving, state stays
        // PUBLISHED and only the error message records the failure.
        assertEquals("PUBLISHED", result.mdlState());
        assertEquals(1, result.mdlVersion());
        assertFalse(Files.exists(groupRoot.resolve("published").resolve("cubes")));
        assertTrue(
                Files.exists(groupRoot.resolve("published").resolve("target").resolve("mdl.json")));
        DatasetGroupEntity group = groupsById.get("g1");
        assertNotNull(group.getMdlLastError());
        assertTrue(group.getMdlLastError().contains("Cube「broken_metrics」"));
    }

    @Test
    void coalescesRapidBaselineRequests() {
        registerGroup("g1");
        registerDataset(
                "o1",
                "g1",
                "orders",
                new String[][] {{"id", "bigint", null}, {"amount", "decimal", "金额"}});

        long tick = System.nanoTime();
        assertTrue(service.publishBaseline("g1", tick).ok());
        int callsAfterFirst = wren.calls.size();

        MdlTypes.MdlPublishResult skipped = service.publishBaseline("g1", tick - 1);
        assertTrue(skipped.ok());
        assertEquals("PUBLISHED", skipped.mdlState());
        assertEquals(1, skipped.mdlVersion());
        assertEquals(callsAfterFirst, wren.calls.size(), "covered request must skip its run");

        assertTrue(service.publishBaseline("g1", System.nanoTime()).ok());
        assertEquals(2, groupsById.get("g1").getMdlVersion());
        assertTrue(wren.calls.size() > callsAfterFirst);
    }

    // ------------------------------------------------------------------ source selection

    @Test
    void disabledSourceCannotPublishButKeepsPreviousSnapshot() throws IOException {
        registerGroup("g1");
        registerExternalSource("cloud", "mysql", "jdbc:mysql://127.0.0.1:13306/cloud_shop");
        registerExternalDataset("e1", "g1", "orders", "cloud", new String[][] {{"id", "bigint"}});
        assertTrue(service.publishBaseline("g1").ok());
        String snapshot = Files.readString(groupRoot.resolve("published/target/mdl.json"));
        externalSourcesById.get("cloud").setEnabled(false);
        var result = service.publish("g1");
        assertFalse(result.ok());
        assertTrue(result.issues().stream().anyMatch(i -> i.message().contains("停用")));
        assertEquals(snapshot, Files.readString(groupRoot.resolve("published/target/mdl.json")));
    }

    @Test
    void externalViewValidationAndPublishUseSelectedConnection() throws IOException {
        registerGroup("g1");
        registerExternalSource(
                "cloud", "mysql", "jdbc:mysql://127.0.0.1:13306/cloud_shop?sslMode=REQUIRED");
        registerExternalDataset("e1", "g1", "orders", "cloud", new String[][] {{"id", "bigint"}});
        write("views/sales/metadata.yml", "name: sales\n");
        write("views/sales/sql.yml", "statement: SELECT id FROM orders\n");
        assertTrue(service.validate("g1").ok());
        assertTrue(service.publish("g1").ok());
        assertEquals(2, wren.checkConnections.size());
        for (JsonNode connection : wren.checkConnections) {
            assertEquals("13306", connection.path("port").asText());
            assertEquals("cloud_shop", connection.path("database").asText());
            assertEquals("ENABLED", connection.path("ssl_mode").asText());
        }
        assertFalse(wren.connectionFiles.get(0).equals(wren.connectionFiles.get(1)));
        for (Path file : wren.connectionFiles) assertFalse(Files.exists(file));
        assertTrue(
                Files.readString(groupRoot.resolve("published/wren-source.properties"))
                        .contains("ext-cloud"));
        try (Stream<Path> paths = Files.walk(groupRoot)) {
            assertFalse(
                    paths.anyMatch(
                            path ->
                                    path.getFileName()
                                            .toString()
                                            .startsWith("dataagent-wren-check-")));
        }
    }

    @Test
    void uploadedViewChecksUseStoreAndFailureKeepsPublishedVersion() throws IOException {
        registerGroup("g1");
        registerDataset("d1", "g1", "orders", new String[][] {{"id", "bigint"}});
        assertTrue(service.publishBaseline("g1").ok());
        String previous = Files.readString(groupRoot.resolve("mdl.json"));
        write("views/sales/metadata.yml", "name: sales\n");
        write("views/sales/sql.yml", "statement: SELECT id FROM orders\n");
        wren.failDryRunFor = "sales";
        var result = service.publish("g1");
        assertFalse(result.ok());
        assertEquals(1, result.mdlVersion());
        assertEquals("PUBLISHED", result.mdlState());
        assertEquals(previous, Files.readString(groupRoot.resolve("mdl.json")));
        assertEquals("data_agent", wren.checkConnections.get(0).path("database").asText());
        assertEquals("3306", wren.checkConnections.get(0).path("port").asText());
        assertFalse(Files.exists(wren.connectionFiles.get(0)));
    }

    @Test
    void concurrentKnowledgeBasesDoNotShareCheckConnections() throws Exception {
        for (String id : List.of("g1", "g2")) {
            registerGroup(id);
            registerExternalSource(id, "mysql", "jdbc:mysql://127.0.0.1:13306/shop_" + id);
            registerExternalDataset("e_" + id, id, "orders", id, new String[][] {{"id", "bigint"}});
            Path views = mdlHome.resolve(id).resolve("workspace/views/sales");
            Files.createDirectories(views);
            Files.writeString(views.resolve("metadata.yml"), "name: sales\n");
            Files.writeString(views.resolve("sql.yml"), "statement: SELECT id FROM orders\n");
        }
        wren.checkBarrier = new CyclicBarrier(2);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var first = executor.submit(() -> service.validate("g1"));
            var second = executor.submit(() -> service.validate("g2"));
            assertTrue(first.get(20, TimeUnit.SECONDS).ok());
            assertTrue(second.get(20, TimeUnit.SECONDS).ok());
        } finally {
            executor.shutdownNow();
        }
        assertEquals(2, wren.checkConnections.size());
        assertEquals(
                java.util.Set.of("shop_g1", "shop_g2"),
                wren.checkConnections.stream()
                        .map(c -> c.path("database").asText())
                        .collect(java.util.stream.Collectors.toSet()));
        assertEquals(2, wren.connectionFiles.stream().distinct().count());
        for (Path file : wren.connectionFiles) assertFalse(Files.exists(file));
    }

    @Test
    void refusesMixedSources() {
        registerGroup("g1");
        registerDataset(
                "o1",
                "g1",
                "orders",
                new String[][] {{"id", "bigint", null}, {"amount", "decimal", null}});
        registerExternalSource("src1", "mysql", "jdbc:mysql://127.0.0.1:3306/shop");
        registerExternalDataset(
                "e1", "g1", "ext_orders", "src1", new String[][] {{"id", "bigint", null}});

        MdlTypes.MdlPublishResult result = service.publishBaseline("g1");

        assertFalse(result.ok());
        assertTrue(
                result.issues().stream().anyMatch(i -> i.message().contains("无法发布")),
                String.valueOf(result.issues()));
        assertEquals("FAILED", result.mdlState());
        assertFalse(Files.exists(groupRoot.resolve("published")));
        assertFalse(
                service.validate("g1").ok(), "validation must apply the same source restrictions");
    }

    @Test
    void emptyKnowledgeBaseFailsFast() {
        registerGroup("g1");

        MdlTypes.MdlPublishResult result = service.publishBaseline("g1");

        assertFalse(result.ok());
        assertTrue(
                result.issues().stream().anyMatch(i -> i.message().contains("没有数据集")),
                String.valueOf(result.issues()));
        assertEquals("FAILED", result.mdlState());
        assertTrue(wren.calls.isEmpty(), "must fail before any wren invocation");
    }

    // ------------------------------------------------------------------ read-only surfaces

    @Test
    void previewDiffCardTracksPublication() throws IOException {
        registerGroup("g1");
        registerDataset(
                "o1",
                "g1",
                "orders",
                new String[][] {{"id", "bigint", null}, {"amount", "decimal", "金额"}});
        // Seed the workspace without publishing: the funnel shows a pending diff.
        assertTrue(seeder.reconcile("g1").issues().isEmpty());

        MdlTypes.MdlPreview before = service.preview("g1");
        assertTrue(before.changed());
        assertTrue(before.publishedFiles().isEmpty());
        assertTrue(
                before.files().stream()
                        .anyMatch(f -> f.path().equals("models/orders/metadata.yml")));
        assertTrue(before.files().stream().noneMatch(f -> f.path().startsWith(".platform/")));

        assertTrue(service.publishBaseline("g1").ok());

        MdlTypes.MdlPreview after = service.preview("g1");
        assertFalse(after.changed());
        assertEquals(
                after.files().stream().map(MdlTypes.MdlFile::path).sorted().toList(),
                after.publishedFiles().stream().map(MdlTypes.MdlFile::path).sorted().toList());
    }

    @Test
    void viewParsesWorkspaceFiles() throws IOException {
        registerGroup("g1");
        registerDataset(
                "o1",
                "g1",
                "orders",
                new String[][] {
                    {"id", "bigint", "订单ID"},
                    {"customer_id", "bigint", null},
                    {"tenant", "varchar", null},
                    {"amount", "decimal", "金额"},
                    {"status", "varchar", null}
                });
        registerDataset(
                "c1",
                "g1",
                "customers",
                new String[][] {{"id", "bigint", "客户ID"}, {"tenant", "varchar", null}});
        assertTrue(service.publishBaseline("g1").ok());
        write(
                "relationships.yml",
                """
                relationships:
                - name: orders_customers
                  models:
                  - orders
                  - customers
                  join_type: MANY_TO_ONE
                  condition: orders.customer_id = customers.id AND orders.tenant = customers.tenant
                """);
        write(
                "cubes/revenue/metadata.yml",
                """
                name: revenue
                base_object: orders
                description: 销售 cube
                measures:
                - name: total_valid_revenue
                  expression: SUM(amount)
                  type: DECIMAL
                dimensions:
                - name: status
                  expression: status
                  type: VARCHAR
                """);
        write("views/monthly/metadata.yml", "name: monthly\nproperties:\n  description: 月度销售额\n");
        write("views/monthly/sql.yml", "statement: >-\n  SELECT 1\n");

        MdlTypes.MdlView view = service.view("g1");

        assertTrue(view.issues().isEmpty(), String.valueOf(view.issues()));
        assertEquals("PUBLISHED", view.state());
        assertEquals(1, view.version());
        assertEquals(2, view.models().size());
        assertEquals(1, view.relations().size());
        MdlTypes.MdlRelationView relation = view.relations().get(0);
        assertEquals(List.of("customer_id", "tenant"), relation.sourceColumns());
        assertEquals(List.of("id", "tenant"), relation.targetColumns());
        assertEquals(1, view.cubes().size());
        MdlTypes.MdlCubeView cube = view.cubes().get(0);
        assertEquals("orders", cube.baseModel());
        assertEquals("total_valid_revenue", cube.measures().get(0).name());
        assertEquals(1, view.views().size());
        assertEquals("月度销售额", view.views().get(0).description());
        assertTrue(view.views().get(0).sql().contains("SELECT 1"));
    }

    @Test
    void viewSeparatesDerivedModelsFromPhysical() throws IOException {
        registerGroup("g1");
        registerDataset(
                "o1",
                "g1",
                "orders",
                new String[][] {{"id", "bigint", null}, {"amount", "decimal", null}});
        assertTrue(service.publishBaseline("g1").ok());
        write(
                "models/monthly_active/metadata.yml",
                """
                name: monthly_active
                columns:
                - name: month
                  type: VARCHAR
                - name: active_users
                  type: BIGINT
                properties:
                  description: 月活用户口径
                """);
        write(
                "models/monthly_active/ref_sql.sql",
                "SELECT DATE_FORMAT(created_at, '%Y-%m') AS month FROM orders GROUP BY 1\n");

        MdlTypes.MdlView view = service.view("g1");

        assertTrue(view.issues().isEmpty(), String.valueOf(view.issues()));
        assertEquals(1, view.models().size());
        assertEquals("orders", view.models().get(0).modelName());
        assertNull(view.models().get(0).refSqlPath());
        assertEquals(1, view.derivedModels().size());
        MdlTypes.MdlModelView derived = view.derivedModels().get(0);
        assertEquals("monthly_active", derived.modelName());
        assertEquals("月活用户口径", derived.description());
        assertEquals("models/monthly_active/ref_sql.sql", derived.refSqlPath());
        assertEquals(2, derived.columns().size());
    }

    @Test
    void publishDryRunsDerivedModelsAndMarksManifest() throws IOException {
        registerGroup("g1");
        registerDataset(
                "o1",
                "g1",
                "orders",
                new String[][] {{"id", "bigint", null}, {"amount", "decimal", null}});
        write(
                "models/monthly_active/metadata.yml",
                """
                name: monthly_active
                columns:
                - name: month
                  type: VARCHAR
                properties:
                  description: 月活口径
                """);
        write("models/monthly_active/ref_sql.sql", "SELECT '2026-10' AS month\n");

        MdlTypes.MdlPublishResult result = service.publishBaseline("g1");

        assertTrue(result.ok(), String.valueOf(result.issues()));
        assertTrue(
                wren.calls.stream()
                        .anyMatch(
                                c ->
                                        c.startsWith(
                                                "dry-run -s SELECT * FROM \"monthly_active\""
                                                        + " --connection-file ")),
                String.valueOf(wren.calls));
        JsonNode manifest =
                mapper.readTree(
                        Files.readString(groupRoot.resolve("mdl.json"), StandardCharsets.UTF_8));
        JsonNode derived = null;
        JsonNode physical = null;
        for (JsonNode n : manifest.path("models")) {
            if ("monthly_active".equals(n.path("name").asText())) {
                derived = n;
            }
            if ("orders".equals(n.path("name").asText())) {
                physical = n;
            }
        }
        assertNotNull(derived, "manifest must carry the derived model");
        assertNotNull(physical, "manifest must carry the physical model");
        assertTrue(derived.path("derived").asBoolean(), derived.toString());
        assertFalse(physical.has("derived"), physical.toString());
    }

    @Test
    void derivedModelDryRunFailureAbortsPublish() throws IOException {
        registerGroup("g1");
        registerDataset(
                "o1",
                "g1",
                "orders",
                new String[][] {{"id", "bigint", null}, {"amount", "decimal", null}});
        write(
                "models/monthly_active/metadata.yml",
                """
                name: monthly_active
                columns:
                - name: month
                  type: VARCHAR
                """);
        write(
                "models/monthly_active/ref_sql.sql",
                "SELECT DATE_SUB(CURRENT_DATE, INTERVAL 30 DAY) AS d\n");
        wren.failDryRunFor = "monthly_active";

        MdlTypes.MdlPublishResult result = service.publishBaseline("g1");

        assertFalse(result.ok());
        assertEquals("FAILED", result.mdlState());
        assertTrue(
                result.issues().stream()
                        .anyMatch(i -> i.message().contains("派生模型「monthly_active」试跑失败")),
                String.valueOf(result.issues()));
        assertFalse(Files.exists(groupRoot.resolve("published")));
        assertFalse(Files.exists(groupRoot.resolve("mdl.json")));
    }

    @Test
    void publishPreservesOfficialDerivedModelRefSqlInSnapshot() throws IOException {
        registerGroup("g1");
        registerDataset(
                "o1",
                "g1",
                "orders",
                new String[][] {{"id", "bigint", null}, {"amount", "decimal", null}});
        write(
                "models/monthly_active/metadata.yml",
                """
                name: monthly_active
                columns:
                - name: c
                  type: BIGINT
                """);
        write("models/monthly_active/ref_sql.sql", "SELECT COUNT(*) AS c FROM orders\n");
        // The build artifact is the engine's own view: physical models carry tableReference,
        // derived models carry the verbatim ref_sql body.
        wren.buildMdlJson =
                """
                {"catalog":"wren","schema":"wren","models":[
                  {"name":"orders","tableReference":{"catalog":"wren","schema":"data_agent","table":"ds_o1"},
                   "columns":[{"name":"id","type":"BIGINT"},{"name":"amount","type":"DECIMAL"}]},
                  {"name":"monthly_active","refSql":"SELECT COUNT(*) AS c FROM orders",
                   "columns":[{"name":"c","type":"BIGINT"}]}
                ]}
                """;

        MdlTypes.MdlPublishResult result = service.publishBaseline("g1");

        assertTrue(result.ok(), String.valueOf(result.issues()));
        // The published snapshot carries the physically-qualified manifest the runtime loads.
        JsonNode built =
                mapper.readTree(
                        Files.readString(
                                groupRoot.resolve("published/target/mdl.json"),
                                StandardCharsets.UTF_8));
        assertEquals(
                "SELECT COUNT(*) AS c FROM orders",
                manifestModel(built, "monthly_active").path("refSql").asText());
        // The workspace copy keeps the human-readable logical name for editing.
        assertEquals(
                "SELECT COUNT(*) AS c FROM orders\n",
                Files.readString(
                        ws.resolve("models/monthly_active/ref_sql.sql"), StandardCharsets.UTF_8));
    }

    @Test
    void publishBlocksOnUnknownRefSqlReference() throws IOException {
        registerGroup("g1");
        registerDataset("o1", "g1", "orders", new String[][] {{"id", "bigint", null}});
        write(
                "models/broken/metadata.yml",
                """
                name: broken
                columns:
                - name: id
                  type: BIGINT
                """);
        write("models/broken/ref_sql.sql", "SELECT id FROM ghost_table\n");
        wren.buildMdlJson =
                """
                {"catalog":"wren","schema":"wren","models":[
                  {"name":"orders","tableReference":{"catalog":"wren","schema":"data_agent","table":"ds_o1"},
                   "columns":[{"name":"id","type":"BIGINT"}]},
                  {"name":"broken","refSql":"SELECT id FROM ghost_table",
                   "columns":[{"name":"id","type":"BIGINT"}]}
                ]}
                """;

        wren.failDryRunFor = "broken";
        MdlTypes.MdlPublishResult result = service.publishBaseline("g1");

        assertFalse(result.ok());
        assertTrue(
                result.issues().stream()
                        .anyMatch(i -> i.message().contains("broken derived model")),
                String.valueOf(result.issues()));
        assertFalse(Files.exists(groupRoot.resolve("published")));
    }

    @Test
    void publishBlocksOnChainedDerivedModelReference() throws IOException {
        registerGroup("g1");
        registerDataset("o1", "g1", "orders", new String[][] {{"id", "bigint", null}});
        write(
                "models/first_stage/metadata.yml",
                """
                name: first_stage
                columns:
                - name: id
                  type: BIGINT
                """);
        write("models/first_stage/ref_sql.sql", "SELECT id FROM orders\n");
        write(
                "models/second_stage/metadata.yml",
                """
                name: second_stage
                columns:
                - name: id
                  type: BIGINT
                """);
        write("models/second_stage/ref_sql.sql", "SELECT id FROM first_stage\n");
        wren.buildMdlJson =
                """
                {"catalog":"wren","schema":"wren","models":[
                  {"name":"orders","tableReference":{"catalog":"wren","schema":"data_agent","table":"ds_o1"},
                   "columns":[{"name":"id","type":"BIGINT"}]},
                  {"name":"first_stage","refSql":"SELECT id FROM orders",
                   "columns":[{"name":"id","type":"BIGINT"}]},
                  {"name":"second_stage","refSql":"SELECT id FROM first_stage",
                   "columns":[{"name":"id","type":"BIGINT"}]}
                ]}
                """;

        wren.failDryRunFor = "first_stage";
        MdlTypes.MdlPublishResult result = service.publishBaseline("g1");

        assertFalse(result.ok());
        assertTrue(
                result.issues().stream()
                        .anyMatch(i -> i.message().contains("broken derived model")),
                String.valueOf(result.issues()));
        assertFalse(Files.exists(groupRoot.resolve("published")));
    }

    @Test
    void publishBlocksOnViewReferenceInRefSql() throws IOException {
        registerGroup("g1");
        registerDataset("o1", "g1", "orders", new String[][] {{"id", "bigint", null}});
        write(
                "models/broken/metadata.yml",
                """
                name: broken
                columns:
                - name: id
                  type: BIGINT
                """);
        write("models/broken/ref_sql.sql", "SELECT * FROM monthly\n");
        wren.buildMdlJson =
                """
                {"catalog":"wren","schema":"wren","models":[
                  {"name":"orders","tableReference":{"catalog":"wren","schema":"data_agent","table":"ds_o1"},
                   "columns":[{"name":"id","type":"BIGINT"}]},
                  {"name":"broken","refSql":"SELECT * FROM monthly",
                   "columns":[{"name":"id","type":"BIGINT"}]}
                ],"views":[{"name":"monthly","statement":"SELECT 1"}]}
                """;

        wren.failDryRunFor = "broken";
        MdlTypes.MdlPublishResult result = service.publishBaseline("g1");

        assertFalse(result.ok());
        assertTrue(
                result.issues().stream()
                        .anyMatch(i -> i.message().contains("broken derived model")),
                String.valueOf(result.issues()));
        assertFalse(Files.exists(groupRoot.resolve("published")));
    }

    @Test
    void deleteArtifactsRemovesGroupRoot() {
        registerGroup("g1");
        registerDataset(
                "o1",
                "g1",
                "orders",
                new String[][] {{"id", "bigint", null}, {"amount", "decimal", "金额"}});
        assertTrue(service.publishBaseline("g1").ok());
        assertTrue(Files.exists(groupRoot));

        service.deleteArtifacts("g1");

        assertFalse(Files.exists(groupRoot));
    }

    // ------------------------------------------------------------------ test double

    /** Scriptable wren CLI: fakes init/parse-types/validate/build/dry-run; cube query can fail. */
    private static final class FakeWrenCli implements WrenCli {

        final List<String> calls = Collections.synchronizedList(new ArrayList<>());
        final List<JsonNode> checkConnections = Collections.synchronizedList(new ArrayList<>());
        final List<Path> connectionFiles = Collections.synchronizedList(new ArrayList<>());
        CyclicBarrier checkBarrier;
        boolean failCubeQuery;
        Runnable onBuild;

        /** When set, dry-run commands mentioning this substring fail (derived/view gate tests). */
        String failDryRunFor;

        /** When set, dry-plan commands mentioning this substring fail (question publish check). */
        String failDryPlanFor;

        /** When set, the build artifact carries this JSON instead of the empty default. */
        String buildMdlJson;

        static final Map<String, String> NORMALIZED =
                Map.of(
                        "bigint", "BIGINT",
                        "int", "INTEGER",
                        "varchar", "VARCHAR",
                        "decimal", "DECIMAL(18, 6)",
                        "date", "DATE",
                        "datetime", "TIMESTAMP");

        @Override
        public Result run(Path projectHome, Duration timeout, List<String> args) {
            String cmd = String.join(" ", args);
            calls.add(cmd);
            if (cmd.startsWith("context init")) {
                return new Result(0, "initialized");
            }
            if (cmd.startsWith("utils parse-types")) {
                return new Result(0, parseTypes(projectHome));
            }
            if (cmd.startsWith("context validate")) {
                return new Result(0, "0 warning(s), 0 error(s)");
            }
            if (cmd.startsWith("context build")) {
                if (onBuild != null) onBuild.run();
                writeBuildOutput(projectHome);
                return new Result(0, "built");
            }
            if (cmd.startsWith("dry-run")) {
                try {
                    Path file = Path.of(args.get(args.indexOf("--connection-file") + 1));
                    connectionFiles.add(file);
                    checkConnections.add(new ObjectMapper().readTree(file.toFile()));
                    if (checkBarrier != null) checkBarrier.await(10, TimeUnit.SECONDS);
                } catch (Exception ex) {
                    throw new IllegalStateException(
                            "SQL checks require a live, explicit connection file", ex);
                }
                if (failDryRunFor != null && cmd.contains(failDryRunFor)) {
                    return new Result(1, "[ERROR] broken derived model");
                }
                return new Result(0, "planned");
            }
            if (cmd.startsWith("dry-plan")) {
                return failDryPlanFor != null && cmd.contains(failDryPlanFor)
                        ? new Result(1, "[ERROR] column not found")
                        : new Result(0, "planned");
            }
            if (cmd.startsWith("cube query")) {
                return failCubeQuery
                        ? new Result(1, "[ERROR] cube broken")
                        : new Result(0, "SELECT");
            }
            return new Result(0, "");
        }

        private void writeBuildOutput(Path projectHome) {
            try {
                Path target = projectHome.resolve("target");
                Files.createDirectories(target);
                Files.writeString(
                        target.resolve("mdl.json"),
                        buildMdlJson != null
                                ? buildMdlJson
                                : "{\"catalog\":\"wren\",\"schema\":\"public\",\"models\":[]}",
                        StandardCharsets.UTF_8);
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        }

        private static String parseTypes(Path dir) {
            try {
                List<Map<String, Object>> input =
                        new ObjectMapper()
                                .readValue(
                                        Files.readString(
                                                dir.resolve("types_in.json"),
                                                StandardCharsets.UTF_8),
                                        new com.fasterxml.jackson.core.type.TypeReference<
                                                List<Map<String, Object>>>() {});
                List<Map<String, String>> out = new ArrayList<>();
                for (Map<String, Object> item : input) {
                    String raw = String.valueOf(item.get("raw_type"));
                    out.add(
                            Map.of(
                                    "column",
                                    String.valueOf(item.get("column")),
                                    "raw_type",
                                    raw,
                                    "type",
                                    NORMALIZED.getOrDefault(
                                            raw.toLowerCase(Locale.ROOT),
                                            raw.toUpperCase(Locale.ROOT))));
                }
                return new ObjectMapper().writeValueAsString(out);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }
    }
}
