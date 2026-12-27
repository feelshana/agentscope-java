package io.agentscope.dataagent.dataset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.agentscope.dataagent.web.persistence.jpa.DatasetEntity;
import io.agentscope.dataagent.web.persistence.jpa.DatasetGroupEntity;
import io.agentscope.dataagent.web.persistence.jpa.DatasetRepository;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CaliberServiceTest {
    @TempDir Path home;
    private final DatasetGroupService groups = mock(DatasetGroupService.class);
    private final DatasetRepository datasets = mock(DatasetRepository.class);
    private final TableProvisioner provisioner = mock(TableProvisioner.class);
    private final MdlPublishService publisher = mock(MdlPublishService.class);
    private MdlWorkspaceService workspace;
    private CaliberService service;
    private Path root;
    private DatasetEntity dataset;

    static final String LIST =
            """
            model: vip_m
            name: vip
            scenario:
              subject: 会员规模
              measures:
                - {column: cnt_zd, name: members}
              fixed_scope: {province_name: 全国}
            calibers:
              - {name: 足球通, where: {vip_type_6: 足球通会员}}
              - {name: 橄榄球, where: {vip_type_6: 橄榄球会员, vip_type_2: 不限}}
            """;

    @Test
    void publishedStateTellsWhetherQueryUsesTheDraftAnEarlierListOrNone() throws Exception {
        write("calibers/vip_m.yml", LIST);
        assertThat(service.overview("alice", "g").get(0).published()).isEqualTo("NONE");
        Path published = root.getParent().resolve("published").resolve("calibers");
        Files.createDirectories(published);
        Files.writeString(published.resolve("vip_m.yml"), LIST, StandardCharsets.UTF_8);
        assertThat(service.overview("alice", "g").get(0).published()).isEqualTo("CURRENT");
        write("calibers/vip_m.yml", LIST.replace("橄榄球会员", "橄榄球通会员"));
        assertThat(service.overview("alice", "g").get(0).published()).isEqualTo("OLDER");
        // A table without a list has nothing published.
        Files.delete(root.resolve("calibers/vip_m.yml"));
        assertThat(service.overview("alice", "g").get(0).published()).isEqualTo("NONE");
    }

    @Test
    void theRulesPageShowsTheCatalogAndTableTextTheModelReads() throws Exception {
        DatasetGroupEntity caliber = new DatasetGroupEntity("g", "alice", "会员", "");
        caliber.setKnowledgeMode(DatasetGroupEntity.MODE_CALIBER);
        caliber.setMdlVersion(3);
        when(groups.getGroup("alice", "g")).thenReturn(caliber);
        assertThat(service.queryCatalog("alice", "g").text()).isEmpty();
        Path published = root.getParent().resolve("published");
        write("calibers/vip_m.yml", LIST);
        for (String file : List.of("models/vip_m/metadata.yml", "calibers/vip_m.yml")) {
            Files.createDirectories(published.resolve(file).getParent());
            Files.copy(root.resolve(file), published.resolve(file));
        }
        assertThat(CaliberCompiler.sync(published)).isEmpty();

        var catalog = service.queryCatalog("alice", "g");
        assertThat(catalog.version()).isEqualTo(3);
        assertThat(catalog.text())
                .isEqualTo(CaliberContext.catalog(published))
                .contains("## vip_metrics（会员规模");
        assertThat(service.queryTable("alice", "g", "vip_metrics"))
                .isEqualTo(CaliberContext.table(published, "vip_metrics"));
        assertThatThrownBy(() -> service.queryTable("alice", "g", "other"))
                .isInstanceOf(DatasetException.class)
                .hasMessageContaining("没有「other」");
        // Another user's knowledge base stays hidden.
        assertThatThrownBy(() -> service.queryCatalog("bob", "g")).hasMessageContaining("知识库不存在");
        assertThatThrownBy(() -> service.queryTable("bob", "g", "vip_metrics"))
                .hasMessageContaining("知识库不存在");
    }

    @BeforeEach
    void setUp() throws Exception {
        workspace =
                new MdlWorkspaceService(
                        new WrenProperties("wren", home.toString(), "dataagent", "mysql", 10),
                        (cwd, timeout, args) -> new WrenCli.Result(0, ""));
        service = new CaliberService(groups, workspace, datasets, provisioner, publisher);
        when(groups.getGroup("alice", "g"))
                .thenReturn(new DatasetGroupEntity("g", "alice", "会员", ""));
        when(groups.getGroup("bob", "g")).thenThrow(new DatasetException("知识库不存在", 404));
        root = workspace.workspaceRoot("g");
        write(
                "models/vip_m/metadata.yml",
                "name: vip_m\n"
                        + "columns:\n"
                        + "  - {name: cnt_zd, type: BIGINT}\n"
                        + "  - {name: province_name, type: VARCHAR}\n"
                        + "  - {name: vip_type_2, type: VARCHAR}\n"
                        + "  - {name: vip_type_6, type: VARCHAR}\n");
        write("models/other_m/metadata.yml", "name: other_m\ncolumns: []\n");
        write(".platform/datasets.json", "{\"d1\": \"vip_m\"}");
        write("raw/docs/会员.md", "适用模型：`vip_m`\n");
        dataset = new DatasetEntity();
        dataset.setId("d1");
        dataset.setTableName("ds_vip");
        dataset.setRowCount(327);
        dataset.setUpdatedAt(Instant.parse("2026-11-24T00:00:00Z"));
        dataset.setOrigin("upload");
        when(datasets.findByGroupId("g")).thenReturn(List.of(dataset));
    }

    @Test
    void documentedTablesAreDraftableThenCurrentThenOutdatedWhenTheDocumentChanges()
            throws Exception {
        assertThat(service.overview("alice", "g"))
                .singleElement()
                .satisfies(
                        t -> {
                            assertThat(t.model()).isEqualTo("vip_m");
                            assertThat(t.status()).isEqualTo("DRAFTABLE");
                            assertThat(t.documents()).containsExactly("会员.md");
                        });

        draft();
        assertThat(service.overview("alice", "g").get(0).status()).isEqualTo("CURRENT");

        write("raw/docs/会员.md", "适用模型：`vip_m`\n新增橄榄球\n");
        var outdated = service.overview("alice", "g").get(0);
        assertThat(outdated.status()).isEqualTo("OUTDATED");
        assertThat(outdated.changedDocuments()).containsExactly("会员.md");
    }

    @Test
    void uploadedTablesFlagMissingValuesOnceMeasuredAndCached() throws Exception {
        draft();
        when(provisioner.distinctValues("ds_vip", "vip_type_6", CaliberService.VALUE_LIMIT))
                .thenReturn(List.of("足球通会员", "篮球通会员"));
        when(provisioner.distinctValues("ds_vip", "province_name", CaliberService.VALUE_LIMIT))
                .thenReturn(List.of("全国"));
        when(provisioner.distinctValues("ds_vip", "vip_type_2", CaliberService.VALUE_LIMIT))
                .thenReturn(null);

        var rows = service.overview("alice", "g").get(0).rows();

        assertThat(rows.get(0).valueIssues()).isEmpty();
        assertThat(rows.get(1).valueIssues())
                .containsExactly(new CaliberService.ValueIssue("vip_type_6", "橄榄球会员", "missing"));
        assertThat(rows.get(0).source().document()).isEqualTo("会员.md");
        service.overview("alice", "g");
        verify(provisioner, times(1))
                .distinctValues("ds_vip", "vip_type_6", CaliberService.VALUE_LIMIT);
    }

    @Test
    void externalTablesOnlyCompareWithTheirSampleAndNeverQuery() throws Exception {
        draft();
        dataset.setOrigin("datasource");
        dataset.setSampleSummaryJson(
                DatasetSampling.encode(
                        new DatasetSampling.Summary(
                                1,
                                "OK",
                                "2026-11-24",
                                100,
                                100,
                                "limit",
                                List.of(
                                        new DatasetSampling.ColumnSample(
                                                "vip_type_6",
                                                List.of("足球通会员"),
                                                0,
                                                1,
                                                false,
                                                false)))));

        var rows = service.overview("alice", "g").get(0).rows();

        assertThat(rows.get(1).valueIssues())
                .containsExactly(new CaliberService.ValueIssue("vip_type_6", "橄榄球会员", "sample"));
        verifyNoInteractions(provisioner);
    }

    @Test
    void anotherUsersKnowledgeBaseIsRefused() {
        assertThatThrownBy(() -> service.overview("bob", "g"))
                .isInstanceOf(DatasetException.class)
                .hasMessageContaining("不存在");
        verify(provisioner, times(0)).distinctValues(anyString(), anyString(), anyInt());
    }

    @Test
    void reviewThenVerifyThenVerdictPassesRowsAndAnEditVoidsOnlyThatRow() throws Exception {
        draft();
        org.mockito.Mockito.when(
                        publisher.planDraftCubeQueries(
                                org.mockito.ArgumentMatchers.eq("g"), anyList(), anyString()))
                .thenAnswer(
                        inv -> {
                            List<List<String>> queries = inv.getArgument(1);
                            return queries.stream()
                                    .map(
                                            q ->
                                                    new MdlPublishService.DraftPlan(
                                                            String.join(" ", q),
                                                            "SELECT expanded",
                                                            null))
                                    .toList();
                        });
        String path = "calibers/vip_m.yml";

        // Unreviewed rows cannot be verified, and nothing ships yet.
        assertThatThrownBy(() -> service.verify("alice", "g", path, List.of("足球通")))
                .hasMessageContaining("尚未核查");
        var reviewed = service.review("alice", "g", path, true, List.of("足球通", "橄榄球"));
        assertThat(reviewed.scenarioReviewed()).isTrue();
        assertThat(reviewed.rows())
                .allSatisfy(r -> assertThat(r.review()).isEqualTo(CaliberReviews.VERIFY_PENDING));
        assertThat(reviewed.publishable()).isFalse();

        var checks = service.verify("alice", "g", path, null);
        assertThat(checks).extracting(CaliberService.Check::caliber).containsExactly("足球通", "橄榄球");
        assertThat(checks.get(0).query()).contains("--filter caliber:in:足球通", "--measures members");
        assertThat(checks.get(0).segment())
                .contains("vip_type_6 = '足球通会员'", "province_name = '全国'", "FROM vip_m");
        assertThat(checks.get(0).question()).isEqualTo("足球通的cnt_zd");

        var judged =
                service.verdict(
                        "alice", "g", path, java.util.Map.of("足球通", "EXPECTED", "橄榄球", "PROBLEM"));
        assertThat(judged.rows())
                .extracting(CaliberService.Row::review)
                .containsExactly(CaliberReviews.PASSED, CaliberReviews.PROBLEM);
        assertThat(judged.publishable()).isFalse();
        service.verify("alice", "g", path, List.of("橄榄球"));
        assertThat(
                        service.verdict("alice", "g", path, java.util.Map.of("橄榄球", "EXPECTED"))
                                .publishable())
                .isTrue();

        // Editing one row voids only that row; a stale verdict is refused.
        String edited = LIST.replace("vip_type_6: 橄榄球会员", "vip_type_6: 橄榄球通会员");
        write("calibers/vip_m.yml", edited);
        var table = service.overview("alice", "g").get(0);
        assertThat(table.rows())
                .extracting(CaliberService.Row::review)
                .containsExactly(CaliberReviews.PASSED, CaliberReviews.REVIEW_PENDING);
        assertThat(table.publishable()).isFalse();
        assertThatThrownBy(
                        () ->
                                service.verdict(
                                        "alice", "g", path, java.util.Map.of("橄榄球", "EXPECTED")))
                .hasMessageContaining("重新展开验证问题");
    }

    @Test
    void conflictedRowsCannotBeReviewedAndOtherUsersAreRefused() throws Exception {
        draft();
        var state = CaliberSources.read(root);
        var conflicts = new java.util.ArrayList<>(state.conflicts());
        conflicts.add(
                new CaliberSources.Conflict(
                        "calibers/vip_m.yml", "足球通", "edit", "会员.md", null, "now"));
        Files.writeString(
                root.resolve(".platform/caliber-sources.json"),
                new com.fasterxml.jackson.databind.ObjectMapper()
                        .writeValueAsString(
                                new CaliberSources.State(
                                        state.rows(), conflicts, state.documents())));

        assertThatThrownBy(
                        () ->
                                service.review(
                                        "alice", "g", "calibers/vip_m.yml", false, List.of("足球通")))
                .hasMessageContaining("冲突");
        assertThatThrownBy(
                        () ->
                                service.review(
                                        "bob", "g", "calibers/vip_m.yml", true, List.of("橄榄球")))
                .isInstanceOf(DatasetException.class);
        assertThatThrownBy(() -> service.review("alice", "g", "../x.yml", true, List.of()))
                .hasMessageContaining("路径无效");
        assertThat(CaliberReviews.read(root)).isEmpty();
        // spec153 P1.5: a conflicted row cannot be edited either.
        assertThatThrownBy(
                        () ->
                                service.edit(
                                        "alice",
                                        "g",
                                        "calibers/vip_m.yml",
                                        "足球通",
                                        edit(java.util.Map.of("vip_type_6", List.of("足球会员")))))
                .hasMessageContaining("冲突");
    }

    private static CaliberService.RowEdit edit(java.util.Map<String, List<String>> where) {
        return new CaliberService.RowEdit(
                "体育",
                List.of("足球", " 足球 ", ""),
                where,
                "人",
                "说明",
                "",
                where.values().stream().anyMatch(v -> v.size() > 1));
    }

    @Test
    void aCaliberKnowledgeBaseListsTablesWithoutDocumentsAsWaitingForOne() throws Exception {
        write("models/view_m/metadata.yml", "name: view_m\ncolumns: []\n");
        write("models/view_m/ref_sql.sql", "select 1");
        // An ordinary knowledge base only shows tables a document declares.
        assertThat(service.overview("alice", "g"))
                .extracting(CaliberService.Table::model)
                .containsExactly("vip_m");

        DatasetGroupEntity caliber = new DatasetGroupEntity("g", "alice", "会员", "");
        caliber.setKnowledgeMode(DatasetGroupEntity.MODE_CALIBER);
        when(groups.getGroup("alice", "g")).thenReturn(caliber);
        var tables = service.overview("alice", "g");
        assertThat(tables)
                .extracting(CaliberService.Table::model)
                .containsExactlyInAnyOrder("vip_m", "other_m");
        assertThat(tables)
                .filteredOn(t -> t.model().equals("other_m"))
                .singleElement()
                .satisfies(
                        t -> {
                            assertThat(t.status()).isEqualTo("NO_DOCUMENT");
                            assertThat(t.documents()).isEmpty();
                            assertThat(t.listPath()).isNull();
                        });
        assertThat(
                        tables.stream()
                                .filter(t -> t.model().equals("vip_m"))
                                .findFirst()
                                .orElseThrow()
                                .status())
                .isEqualTo("DRAFTABLE");
    }

    @Test
    void aPersonEditsOneCaliberAndItsReviewLapsesWhileDocumentsKeepIt() throws Exception {
        draft();
        String path = "calibers/vip_m.yml";
        when(provisioner.distinctValues("ds_vip", "vip_type_6", CaliberService.VALUE_LIMIT))
                .thenReturn(List.of("足球通会员", "足球会员"));
        service.review("alice", "g", path, true, List.of("足球通", "橄榄球"));
        write(
                "models/vip_m/metadata.yml",
                Files.readString(root.resolve("models/vip_m/metadata.yml"))
                        .replace(
                                "{name: vip_type_6, type: VARCHAR}",
                                "{name: vip_type_6, type: VARCHAR, properties: {displayName:"
                                        + " 会员类型6}}"));

        var table =
                service.edit(
                        "alice",
                        "g",
                        path,
                        "足球通",
                        edit(java.util.Map.of("vip_type_6", List.of("足球通会员", "足球会员"))));

        var row = table.rows().get(0);
        assertThat(row.where()).containsEntry("vip_type_6", List.of("足球通会员", "足球会员"));
        assertThat(row.synonyms()).containsExactly("足球");
        assertThat(row.group()).isEqualTo("体育");
        assertThat(row.note()).isEqualTo("说明");
        assertThat(row.pending()).isNull();
        assertThat(row.source().kind()).isEqualTo(CaliberSources.EDIT);
        assertThat(row.source().user()).isEqualTo("alice");
        assertThat(row.review()).isEqualTo(CaliberReviews.REVIEW_PENDING);
        // The other row keeps its review; the generated view follows the list.
        assertThat(table.rows().get(1).review()).isEqualTo(CaliberReviews.VERIFY_PENDING);
        assertThat(table.viewYaml()).contains("足球会员");
        assertThat(table.columns())
                .anySatisfy(
                        c -> {
                            assertThat(c.name()).isEqualTo("vip_type_6");
                            assertThat(c.label()).isEqualTo("会员类型6");
                            assertThat(c.values()).containsExactly("足球通会员", "足球会员");
                        });
        assertThat(DraftChangeLog.read(root))
                .anySatisfy(
                        e -> {
                            assertThat(e.path()).isEqualTo(path);
                            assertThat(e.source()).isEqualTo(ModelingTurnPurpose.EDIT);
                        });
        verify(groups).markMdlDirty("alice", "g");

        // A later document draft that changes the edited row is kept as a conflict.
        String edited = Files.readString(root.resolve(path));
        assertThat(
                        CaliberSources.apply(
                                root,
                                path,
                                edited,
                                LIST,
                                CaliberSources.DOCUMENT,
                                "alice",
                                BusinessDocumentService.documentsFor(root, "vip_m")))
                .isNotNull();
    }

    @Test
    void invalidEditsAndOtherUsersLeaveTheListUnchanged() throws Exception {
        draft();
        String path = "calibers/vip_m.yml";
        String before = Files.readString(root.resolve(path));

        assertThatThrownBy(
                        () ->
                                service.edit(
                                        "alice",
                                        "g",
                                        path,
                                        "足球通",
                                        edit(java.util.Map.of("city_name", List.of("杭州")))))
                .isInstanceOf(DatasetException.class)
                .hasMessageContaining("未保存");
        assertThatThrownBy(() -> service.edit("alice", "g", path, "足球通", edit(java.util.Map.of())))
                .hasMessageContaining("至少要有一个取数条件");
        assertThatThrownBy(
                        () ->
                                service.edit(
                                        "alice",
                                        "g",
                                        path,
                                        "足球通",
                                        edit(java.util.Map.of("vip_type_6", List.of(" ")))))
                .hasMessageContaining("至少填一个取值");
        assertThatThrownBy(
                        () ->
                                service.edit(
                                        "alice",
                                        "g",
                                        path,
                                        "不存在",
                                        edit(java.util.Map.of("vip_type_6", List.of("x")))))
                .hasMessageContaining("口径不存在");
        // Someone without MANAGE on this knowledge base cannot edit it.
        assertThatThrownBy(
                        () ->
                                service.edit(
                                        "bob",
                                        "g",
                                        path,
                                        "足球通",
                                        edit(java.util.Map.of("vip_type_6", List.of("x")))))
                .isInstanceOf(DatasetException.class);
        assertThat(Files.readString(root.resolve(path))).isEqualTo(before);
        assertThat(DraftChangeLog.read(root)).isEmpty();
    }

    @Test
    void externalTablesReadEachColumnOnceInBackgroundAndNeverExpire() throws Exception {
        draft();
        dataset.setOrigin("datasource");
        dataset.setSampleSummaryJson(
                DatasetSampling.encode(
                        new DatasetSampling.Summary(
                                1,
                                "OK",
                                "2026-11-24",
                                100,
                                100,
                                "limit",
                                List.of(
                                        new DatasetSampling.ColumnSample(
                                                "vip_type_6",
                                                List.of("足球通会员"),
                                                0,
                                                1,
                                                false,
                                                false)))));
        DatasetService datasetService = mock(DatasetService.class);
        when(datasetService.readDistinctValues(
                        org.mockito.ArgumentMatchers.eq(dataset),
                        org.mockito.ArgumentMatchers.eq(List.of("vip_type_6")),
                        org.mockito.ArgumentMatchers.eq(CaliberService.VALUE_LIMIT),
                        isNull()))
                .thenReturn(
                        new DatasetService.DistinctValues(
                                java.util.Map.of("vip_type_6", List.of("足球通会员", "篮球通会员")),
                                false,
                                null,
                                "20261211"));
        java.util.List<Runnable> queued = new java.util.ArrayList<>();
        CaliberService asyncService =
                new CaliberService(
                        groups,
                        workspace,
                        datasets,
                        provisioner,
                        publisher,
                        datasetService,
                        queued::add);

        // spec164: opening the page never reads an external table; only the upload sample counts.
        var first = asyncService.overview("alice", "g").get(0).rows();
        assertThat(first.get(1).valueIssues())
                .containsExactly(new CaliberService.ValueIssue("vip_type_6", "橄榄球会员", "sample"));
        asyncService.overview("alice", "g");
        verifyNoInteractions(datasetService);
        assertThat(queued).isEmpty();

        // A person samples one column: one read of that column, recorded with its day.
        asyncService.sampleColumn("alice", "g", "calibers/vip_m.yml", "vip_type_6");
        verify(datasetService, times(1))
                .readDistinctValues(
                        org.mockito.ArgumentMatchers.eq(dataset),
                        org.mockito.ArgumentMatchers.eq(List.of("vip_type_6")),
                        org.mockito.ArgumentMatchers.eq(CaliberService.VALUE_LIMIT),
                        isNull());
        var second = asyncService.overview("alice", "g").get(0).rows();
        assertThat(second.get(1).valueIssues())
                .containsExactly(new CaliberService.ValueIssue("vip_type_6", "橄榄球会员", "missing"));
        assertThat(CaliberService.sampledDays(root, "vip_m"))
                .containsEntry("vip_type_6", "20261211");

        // Sampled values are stable: an old cache is never re-read on its own.
        Path cache = root.resolve(CaliberService.VALUES_FILE);
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var persisted = mapper.readTree(cache.toFile());
        ((com.fasterxml.jackson.databind.node.ObjectNode) persisted.get(dataset.getId()))
                .put(
                        "checkedAtMs",
                        System.currentTimeMillis() - java.time.Duration.ofDays(30).toMillis());
        mapper.writeValue(cache.toFile(), persisted);
        dataset.setRowCount(999);
        asyncService.overview("alice", "g");
        verify(datasetService, times(1))
                .readDistinctValues(
                        org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.anyCollection(),
                        org.mockito.ArgumentMatchers.anyInt(),
                        org.mockito.ArgumentMatchers.any());
        assertThat(queued).isEmpty();

        // The time column and columns of other tables are refused; another user is refused.
        assertThatThrownBy(
                        () ->
                                asyncService.sampleColumn(
                                        "alice", "g", "calibers/vip_m.yml", "no_such_column"))
                .isInstanceOf(DatasetException.class);
    }

    @Test
    void recentPeriodsEndAtTheSampledDayOrMonth() {
        assertThat(
                        DatasetService.rangePredicate(
                                "`d`",
                                "20261205",
                                new DatasetService.TimeWindow("d", "day", "yyyymmdd"),
                                "VARCHAR",
                                31))
                .isEqualTo("`d` >= '20261105' AND `d` <= '20261205'");
        assertThat(
                        DatasetService.rangePredicate(
                                "`m`",
                                "202611",
                                new DatasetService.TimeWindow("m", "month", "yyyymm"),
                                "INT",
                                3))
                .isEqualTo("`m` >= 202609 AND `m` <= 202611");
        assertThat(
                        DatasetService.rangePredicate(
                                "`dt`",
                                "2026-12-05",
                                new DatasetService.TimeWindow("dt", "day", "date"),
                                "DATE",
                                2))
                .isEqualTo("`dt` >= '2026-12-04' AND `dt` < '2026-12-06'");
        assertThat(
                        DatasetService.rangePredicate(
                                "`d`",
                                "2026-12",
                                new DatasetService.TimeWindow("d", "day", "yyyymmdd"),
                                "VARCHAR",
                                31))
                .isNull();
    }

    @Test
    void timeWindowPruningBuildsSafePredicatesAndPassesTimeHintForExternalTables()
            throws Exception {
        assertThat(
                        DatasetService.buildTimeWindowPredicate(
                                "`period_id`",
                                "202611",
                                new DatasetService.TimeWindow("period_id", "month", "yyyymm"),
                                "INT"))
                .isEqualTo("`period_id` = 202611");
        assertThat(
                        DatasetService.buildTimeWindowPredicate(
                                "`period_id`",
                                "20261130",
                                new DatasetService.TimeWindow("period_id", "day", "yyyymmdd"),
                                "VARCHAR"))
                .isEqualTo("`period_id` = '20261130'");
        assertThat(
                        DatasetService.buildTimeWindowPredicate(
                                "\"dt\"",
                                "2026-11-30 00:00:00",
                                new DatasetService.TimeWindow("dt", "day", "date"),
                                "DATE"))
                .isEqualTo("\"dt\" >= '2026-11-30' AND \"dt\" < '2026-12-01'");
        assertThat(
                        DatasetService.buildTimeWindowPredicate(
                                "`period_id`",
                                "invalid",
                                new DatasetService.TimeWindow("period_id", "day", "yyyymmdd"),
                                "VARCHAR"))
                .isNull();

        write(
                "models/vip_m/metadata.yml",
                "name: vip_m\n"
                        + "columns:\n"
                        + "  - {name: period_id, type: VARCHAR}\n"
                        + "  - {name: cnt_zd, type: BIGINT}\n"
                        + "  - {name: province_name, type: VARCHAR}\n"
                        + "  - {name: vip_type_2, type: VARCHAR}\n"
                        + "  - {name: vip_type_6, type: VARCHAR}\n");
        String timedList =
                LIST.replace(
                        "  subject: 会员规模\n",
                        "  subject: 会员规模\n"
                                + "  time: {column: period_id, grain: day, format: yyyymmdd}\n");
        write("calibers/vip_m.yml", timedList);
        dataset.setOrigin("datasource");
        DatasetService datasetService = mock(DatasetService.class);
        DatasetService.TimeWindow expectedWindow =
                new DatasetService.TimeWindow("period_id", "day", "yyyymmdd");
        when(datasetService.readDistinctValues(
                        org.mockito.ArgumentMatchers.eq(dataset),
                        org.mockito.ArgumentMatchers.anyCollection(),
                        org.mockito.ArgumentMatchers.eq(CaliberService.VALUE_LIMIT),
                        org.mockito.ArgumentMatchers.eq(expectedWindow)))
                .thenReturn(
                        new DatasetService.DistinctValues(
                                java.util.Map.of(
                                        "province_name", List.of("全国"),
                                        "vip_type_2", List.of(),
                                        "vip_type_6", List.of("足球通会员")),
                                true));
        CaliberService syncAsyncService =
                new CaliberService(
                        groups,
                        workspace,
                        datasets,
                        provisioner,
                        publisher,
                        datasetService,
                        Runnable::run);

        syncAsyncService.overview("alice", "g");
        verifyNoInteractions(datasetService);
        syncAsyncService.sampleColumn("alice", "g", "calibers/vip_m.yml", "vip_type_6");
        verify(datasetService, times(1))
                .readDistinctValues(
                        org.mockito.ArgumentMatchers.eq(dataset),
                        org.mockito.ArgumentMatchers.anyCollection(),
                        org.mockito.ArgumentMatchers.eq(CaliberService.VALUE_LIMIT),
                        org.mockito.ArgumentMatchers.eq(expectedWindow));
        assertThat(syncAsyncService.overview("alice", "g").get(0).rows().get(1).valueIssues())
                .containsExactly(new CaliberService.ValueIssue("vip_type_6", "橄榄球会员", "recent"));
    }

    @Test
    void concurrentVerifyCallsShareOnePlanRunAndSampleProfileShortCircuitsNonUniqueColumns()
            throws Exception {
        // Sample fast-path for DatasetService.columnProfile: non-unique sample avoids DB scan.
        DatasetEntity sampled = new DatasetEntity();
        sampled.setSampleSummaryJson(
                DatasetSampling.encode(
                        new DatasetSampling.Summary(
                                1,
                                "OK",
                                "2026-12-07",
                                100,
                                1000,
                                "limit",
                                List.of(
                                        new DatasetSampling.ColumnSample(
                                                "province_name",
                                                List.of("全国", "北京"),
                                                0,
                                                2,
                                                false,
                                                false),
                                        new DatasetSampling.ColumnSample(
                                                "id", List.of("1", "2"), 0, 100, true, false)))));
        assertThat(DatasetService.nonUniqueProfileFromSample(sampled, "province_name"))
                .containsExactly(100L, 2L);
        assertThat(DatasetService.nonUniqueProfileFromSample(sampled, "id")).isNull();

        // Concurrent verify singleflight: two identical verify calls invoke planner only once.
        draft();
        String path = "calibers/vip_m.yml";
        service.review("alice", "g", path, true, List.of("足球通", "橄榄球"));
        var entered = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        when(publisher.planDraftCubeQueries(
                        org.mockito.ArgumentMatchers.eq("g"), anyList(), anyString()))
                .thenAnswer(
                        inv -> {
                            entered.countDown();
                            release.await(5, java.util.concurrent.TimeUnit.SECONDS);
                            List<List<String>> queries = inv.getArgument(1);
                            return queries.stream()
                                    .map(
                                            q ->
                                                    new MdlPublishService.DraftPlan(
                                                            String.join(" ", q),
                                                            "SELECT expanded",
                                                            null))
                                    .toList();
                        });
        var f1 =
                java.util.concurrent.CompletableFuture.supplyAsync(
                        () -> service.verify("alice", "g", path, null));
        assertThat(entered.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        var f2 =
                java.util.concurrent.CompletableFuture.supplyAsync(
                        () -> service.verify("alice", "g", path, null));
        Thread.sleep(50);
        release.countDown();
        assertThat(f1.join()).hasSize(2);
        assertThat(f2.join()).hasSize(2);
        verify(publisher, times(1))
                .planDraftCubeQueries(org.mockito.ArgumentMatchers.eq("g"), anyList(), anyString());
    }

    @Test
    void modelChangesInvalidateRunningAndUnjudgedVerifications() throws Exception {
        draft();
        String path = "calibers/vip_m.yml";
        service.review("alice", "g", path, true, List.of("足球通"));
        var plan = List.of(new MdlPublishService.DraftPlan("query", "SELECT expanded", null));
        when(publisher.planDraftCubeQueries(eq("g"), anyList(), anyString()))
                .thenAnswer(
                        call -> {
                            write("relationships.yml", "# updated while validation was running\n");
                            return plan;
                        })
                .thenReturn(plan);

        assertThatThrownBy(() -> service.verify("alice", "g", path, List.of("足球通")))
                .isInstanceOf(DatasetException.class)
                .hasMessageContaining("草稿已更新");
        assertThat(CaliberReviews.read(root).get(path).lastRun()).isEmpty();
        assertThat(service.verify("alice", "g", path, List.of("足球通"))).hasSize(1);
        write("relationships.yml", "# updated before human verdict\n");
        assertThatThrownBy(
                        () ->
                                service.verdict(
                                        "alice", "g", path, java.util.Map.of("足球通", "EXPECTED")))
                .isInstanceOf(DatasetException.class)
                .hasMessageContaining("验证结果已过期");
        assertThat(service.overview("alice", "g").get(0).rows().get(0).review())
                .isEqualTo(CaliberReviews.VERIFY_PENDING);
    }

    /** spec180: only a person with MANAGE decides how a mixed table is answered. */
    @Test
    void aManagerSwitchesAMixedDeclarationToACombinationTableOrKeepsIt() throws Exception {
        String path = "details/vip_m.yml";
        write(
                "models/vip_m/metadata.yml",
                Files.readString(root.resolve("models/vip_m/metadata.yml"))
                        + "  - {name: day, type: VARCHAR}\n");
        write(
                path,
                """
                model: vip_m
                entry: vip_detail
                subject: 会员规模
                columns: [day, vip_type_2, vip_type_6, cnt_zd]
                time: {column: day, format: yyyymmdd}
                grain: [day, vip_type_2, vip_type_6]
                """);
        // Not read yet: the page offers the check, nothing is decided for the person.
        var unread = service.overview("alice", "g").get(0);
        assertThat(unread.mix().status()).isEqualTo(TableMix.UNKNOWN);
        assertThatThrownBy(() -> service.combine("alice", "g", path))
                .hasMessageContaining("没有发现汇总值");

        dataset.setSampleSummaryJson(
                DatasetSampling.encode(
                        DatasetSampling.withMix(
                                DatasetSampling.empty("SUCCESS"),
                                new TableMix(
                                        TableMix.MIXED,
                                        "20261124",
                                        List.of(
                                                new TableMix.Column(
                                                        "vip_type_6", List.of("全部")))))));
        assertThat(service.overview("alice", "g").get(0).mix().suggest()).isTrue();

        assertThatThrownBy(() -> service.combine("bob", "g", path))
                .isInstanceOf(DatasetException.class);
        assertThatThrownBy(() -> service.keepMix("bob", "g", path, true))
                .isInstanceOf(DatasetException.class);
        assertThatThrownBy(() -> service.detectMix("bob", "g"))
                .isInstanceOf(DatasetException.class);
        assertThat(root.resolve(path)).exists();
        assertThat(TableMix.kept(root, "vip_m")).isFalse();

        var kept = service.keepMix("alice", "g", path, true);
        assertThat(kept.mix().kept()).isTrue();
        assertThat(kept.mix().suggest()).isFalse();

        // Access revoked while waiting for the workspace lock.
        when(groups.getGroup("alice", "g"))
                .thenReturn(new DatasetGroupEntity("g", "alice", "会员", ""))
                .thenThrow(new DatasetException("知识库不存在", 404));
        assertThatThrownBy(() -> service.combine("alice", "g", path))
                .isInstanceOf(DatasetException.class);
        assertThat(root.resolve(path)).exists();

        org.mockito.Mockito.doReturn(new DatasetGroupEntity("g", "alice", "会员", ""))
                .when(groups)
                .getGroup("alice", "g");
        var combined = service.combine("alice", "g", path);
        assertThat(combined.listPath()).isEqualTo("calibers/vip_m.yml");
        // The documents did not change, so nothing asks for a new draft.
        assertThat(combined.documents()).isNotEmpty();
        assertThat(combined.status()).isEqualTo("CURRENT");
        assertThat(combined.lookup().totals()).containsExactly("全部");
        assertThat(combined.publishable()).isFalse();
        assertThat(combined.mix().suggest()).isFalse();
        assertThat(root.resolve(path)).doesNotExist();

        // Turning it off is the person's decision and is not suggested again.
        var off = service.saveLookup("alice", "g", "calibers/vip_m.yml", null);
        assertThat(off.mix().kept()).isTrue();
        assertThat(off.mix().suggest()).isFalse();
    }

    /** spec165: only a person with MANAGE switches a table to the user's words, and back. */
    @Test
    void aManagerSwitchesATableToUserWordsAndBack() throws Exception {
        draft();
        String path = "calibers/vip_m.yml";
        write(
                "models/vip_m/metadata.yml",
                Files.readString(root.resolve("models/vip_m/metadata.yml"))
                        + "  - {name: day, type: VARCHAR}\n");
        write(
                path,
                LIST.replace(
                        "  measures:",
                        "  time: {column: day, grain: day, format: yyyymmdd}\n  measures:"));
        String before = Files.readString(root.resolve(path));
        var lookup =
                new CaliberList.Lookup(
                        List.of("全部"),
                        java.util.Map.of(),
                        List.of(
                                new CaliberList.Wording(
                                        List.of("足球卡"), java.util.Map.of("vip_type_6", "足球通会员"))),
                        null);
        assertThatThrownBy(() -> service.saveLookup("bob", "g", path, lookup))
                .isInstanceOf(DatasetException.class);
        assertThat(Files.readString(root.resolve(path))).isEqualTo(before);

        service.saveLookup("alice", "g", path, lookup);
        assertThat(CaliberList.parse(path, Files.readString(root.resolve(path))).list().lookup())
                .isNotNull();
        String view = "views/vip_caliber/metadata.yml";
        assertThat(Files.readString(root.resolve(view))).doesNotContain("UNION ALL");

        service.saveLookup("alice", "g", path, null);
        assertThat(CaliberList.parse(path, Files.readString(root.resolve(path))).list().lookup())
                .isNull();
        assertThat(Files.readString(root.resolve(view))).contains("caliber_name");

        // Access revoked while waiting for the workspace lock.
        when(groups.getGroup("alice", "g"))
                .thenReturn(new DatasetGroupEntity("g", "alice", "会员", ""))
                .thenThrow(new DatasetException("知识库不存在", 404));
        String kept = Files.readString(root.resolve(path));
        assertThatThrownBy(() -> service.saveLookup("alice", "g", path, lookup))
                .isInstanceOf(DatasetException.class);
        assertThat(Files.readString(root.resolve(path))).isEqualTo(kept);
    }

    private void draft() throws Exception {
        write("calibers/vip_m.yml", LIST);
        assertThat(
                        CaliberSources.apply(
                                root,
                                "calibers/vip_m.yml",
                                null,
                                LIST,
                                CaliberSources.DOCUMENT,
                                "alice",
                                BusinessDocumentService.documentsFor(root, "vip_m")))
                .isNull();
        CaliberCompiler.sync(root);
    }

    private void write(String relative, String content) throws Exception {
        Path file = root.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }
}
