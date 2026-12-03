package io.agentscope.dataagent.dataset;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.dataagent.web.persistence.jpa.DatasetEntity;
import io.agentscope.dataagent.web.persistence.jpa.DatasetGroupEntity;
import io.agentscope.dataagent.web.persistence.jpa.DatasetRepository;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ModelingWorkflowServiceTest {
    @TempDir Path home;
    private final DatasetGroupService groups = mock(DatasetGroupService.class);
    private final MdlPublishService publisher = mock(MdlPublishService.class);
    private final MdlCatalog catalog = mock(MdlCatalog.class);
    private final DatasetScope scope = new DatasetScope("alice", List.of("g"));
    private final DatasetEntity orders = mock(DatasetEntity.class);
    private MdlWorkspaceService workspace;
    private MdlQuestionStore questions;
    private ModelingWorkflowStore checks;
    private ModelingWorkflowService service;
    private DatasetGroupEntity group;
    private Path root;

    @BeforeEach
    void setup() throws Exception {
        workspace =
                new MdlWorkspaceService(
                        new WrenProperties("wren", home.toString(), "dataagent", "mysql", 30),
                        (path, timeout, args) -> new WrenCli.Result(0, ""));
        root = workspace.workspaceRoot("g");
        Files.createDirectories(root.resolve("models/order"));
        Files.writeString(root.resolve("models/order/metadata.yml"), "name: order\n");
        Files.createDirectories(root.resolve(".platform"));
        Files.writeString(root.resolve(".platform/datasets.json"), "{\"orders\":\"order\"}");
        questions = new MdlQuestionStore(workspace);
        checks = new ModelingWorkflowStore(workspace, questions);
        service =
                new ModelingWorkflowService(
                        groups,
                        publisher,
                        catalog,
                        questions,
                        checks,
                        workspace,
                        new MdlSeeder(
                                mock(DatasetRepository.class),
                                workspace,
                                mock(WrenTypeNormalizer.class)));
        group = new DatasetGroupEntity("g", "alice", "orders", "");
        group.setMdlVersion(1);
        group.setMdlState("PUBLISHED");
        when(groups.getGroup("alice", "g")).thenReturn(group);
        when(orders.getId()).thenReturn("orders");
        when(groups.listDatasets("alice", "g")).thenReturn(List.of(orders));
        publishedSnapshot(1, List.of("orders"));
        preview(false);
    }

    private void publishedSnapshot(int version, List<String> datasetIds) {
        var models =
                datasetIds.stream()
                        .map(id -> new MdlCatalog.Model(id, id, null, List.of()))
                        .toList();
        when(catalog.load("g"))
                .thenReturn(
                        Optional.of(
                                new MdlCatalog.GroupMdl(
                                        "g", "orders", version, models, List.of(), List.of())));
    }

    private void preview(boolean changed) {
        var current = new MdlTypes.MdlFile("models/order/metadata.yml", "name: order");
        var old =
                new MdlTypes.MdlFile(
                        "models/order/metadata.yml", changed ? "name: previous" : "name: order");
        when(publisher.preview("g"))
                .thenReturn(
                        new MdlTypes.MdlPreview(
                                List.of(current),
                                List.of(old),
                                List.of(),
                                group.getMdlState(),
                                group.getMdlVersion(),
                                null,
                                changed));
    }

    private void question(String definition, String sql, boolean required) throws Exception {
        Files.createDirectories(root.resolve("knowledge/questions"));
        Files.writeString(
                root.resolve("knowledge/questions/sales.yml"),
                "question: 销售额是多少\ndefinition: '"
                        + definition
                        + "'\nsql: '"
                        + sql
                        + "'\nrequired: "
                        + required
                        + "\n");
    }

    private void engineering(boolean ok) {
        checks.record(
                "g",
                new MdlTypes.MdlValidation(
                        ok,
                        ok
                                ? List.of()
                                : List.of(new MdlTypes.MdlIssue("error", "invalid model", "wren")),
                        "",
                        List.of()));
    }

    private MdlQuestionStore.Receipt execute(boolean truncated) throws Exception {
        return questions.saveExecution(
                "g",
                questions.requireQuestion("g", "sales"),
                questions.modelHash(root),
                new ObjectMapper().readTree("{\"columns\":[\"total\"],\"rows\":[{\"total\":100}]}"),
                null,
                truncated);
    }

    @Test
    void basePublishedModelIsQueryableWithoutRequiringQuestions() {
        var state = service.snapshot(scope, "g");
        assertTrue(state.queryAvailable());
        assertEquals("COMPLETE", state.stage());
        assertEquals("MODEL", state.nextAction().type());
        assertEquals(0, state.questionSummary().total());
    }

    @Test
    void unpublishedDatasetsFollowLiveIdsAndTheCurrentPublishedSnapshot() {
        var customers = mock(DatasetEntity.class);
        when(customers.getId()).thenReturn("customers");
        var products = mock(DatasetEntity.class);
        when(products.getId()).thenReturn("products");

        when(groups.listDatasets("alice", "g")).thenReturn(List.of(orders, customers, products));
        assertEquals(
                List.of("customers", "products"),
                service.snapshot(scope, "g").unpublishedDatasetIds());

        when(groups.listDatasets("alice", "g")).thenReturn(List.of(orders, products));
        assertEquals(List.of("products"), service.snapshot(scope, "g").unpublishedDatasetIds());
        when(groups.listDatasets("alice", "g")).thenReturn(List.of(orders));
        assertEquals(List.of(), service.snapshot(scope, "g").unpublishedDatasetIds());

        when(groups.listDatasets("alice", "g")).thenReturn(List.of(orders, customers, products));
        group.setMdlVersion(2);
        assertNull(service.snapshot(scope, "g").unpublishedDatasetIds());
        publishedSnapshot(2, List.of("orders", "customers", "products"));
        assertEquals(List.of(), service.snapshot(scope, "g").unpublishedDatasetIds());
    }

    @Test
    void noDataAndFailedInitializationNeverClaimQueryAvailability() {
        when(groups.listDatasets("alice", "g")).thenReturn(List.of());
        assertEquals("PREPARE_DATA", service.snapshot(scope, "g").nextAction().type());
        assertFalse(service.snapshot(scope, "g").queryAvailable());
        assertFalse(service.snapshot(scope, "g").canPublish());
        when(groups.listDatasets("alice", "g")).thenReturn(List.of(orders));
        when(catalog.load("g")).thenReturn(Optional.empty());
        group.setMdlState("FAILED");
        assertEquals("MODEL", service.snapshot(scope, "g").nextAction().type());
        assertFalse(service.snapshot(scope, "g").queryAvailable());
    }

    @Test
    void scaffoldingAndExistingModelsDoNotHideAnInterruptedAssociation() throws Exception {
        var added = mock(DatasetEntity.class);
        when(added.getId()).thenReturn("users");
        when(groups.listDatasets("alice", "g")).thenReturn(List.of(orders, added));
        engineering(true);

        var interrupted = service.snapshot(scope, "g");
        assertEquals("INITIALIZE", interrupted.nextAction().type());
        assertEquals("MODEL_REQUIRED", interrupted.blockers().get(0).code());
        assertFalse(interrupted.canPublish());

        Files.writeString(
                root.resolve(".platform/datasets.json"),
                "{\"orders\":\"order\",\"users\":\"users\"}");
        assertEquals("INITIALIZE", service.snapshot(scope, "g").nextAction().type());
        Files.createDirectories(root.resolve("models/users"));
        Files.writeString(root.resolve("models/users/metadata.yml"), "name: users\n");
        assertFalse(
                service.snapshot(scope, "g").blockers().stream()
                        .anyMatch(b -> b.code().equals("MODEL_REQUIRED")));
    }

    @Test
    void modelEditExpiresEngineeringButKeepsQuestionConfirmationsAndPublishedQueries()
            throws Exception {
        preview(true);
        question("有效订单", "SELECT SUM(amount) FROM order", true);
        engineering(true);
        execute(false);
        questions.decide("g", "sales", true, "alice");
        assertTrue(service.snapshot(scope, "g").affectedQuestionIds().isEmpty());
        // Uploading source material does not touch the modeled semantics.
        Files.createDirectories(root.resolve("raw/docs"));
        Files.writeString(root.resolve("raw/docs/口径.md"), "营收只算正式账号");
        assertTrue(service.snapshot(scope, "g").affectedQuestionIds().isEmpty());
        Files.writeString(root.resolve("models/order/metadata.yml"), "name: changed\n");
        var state = service.snapshot(scope, "g");
        // spec092: a model changed since confirmation suggests a re-check, never a block.
        assertEquals(java.util.List.of("sales"), state.affectedQuestionIds());
        assertEquals("NOT_CHECKED", state.engineeringStatus());
        assertEquals("VALIDATION", state.stage());
        // spec091: confirmations bind to the question; the publish dry-plan re-checks the SQL.
        assertEquals(1, state.questionSummary().confirmed());
        assertTrue(state.queryAvailable());
        assertEquals(1, state.publishedVersion());
        assertFalse(state.canPublish());
    }

    @Test
    void optionalQuestionsDoNotBlockPublicationButEngineeringStillDoes() throws Exception {
        preview(true);
        question("", "", true);
        assertFalse(service.snapshot(scope, "g").canPublish());
        engineering(true);
        var incomplete = service.snapshot(scope, "g");
        assertEquals("PUBLICATION", incomplete.stage());
        assertTrue(incomplete.canPublish());
        assertTrue(incomplete.blockers().isEmpty());
        assertEquals(1, incomplete.questionSummary().incomplete());
        question("有效订单", "SELECT SUM(amount) FROM order", false);
        engineering(true);
        assertTrue(service.snapshot(scope, "g").canPublish());
        execute(false);
        assertTrue(service.snapshot(scope, "g").canPublish());
        assertEquals(1, service.snapshot(scope, "g").questionSummary().awaitingConfirmation());
        engineering(false);
        assertFalse(service.snapshot(scope, "g").canPublish());
    }

    @Test
    void failedEngineeringIsDistinctFromPendingBusinessConfirmation() {
        preview(true);
        engineering(false);
        var state = service.snapshot(scope, "g");
        assertEquals("FAILED", state.engineeringStatus());
        assertEquals("VALIDATE", state.nextAction().type());
        assertTrue(state.blockers().stream().anyMatch(b -> b.code().equals("ENGINEERING_FAILED")));
        assertFalse(state.canPublish());
    }

    @Test
    void missingOrNarrowedTenantCannotAccessFiles() {
        assertThrows(DatasetException.class, () -> service.snapshot(null, "g"));
        assertThrows(
                DatasetException.class,
                () -> service.snapshot(new DatasetScope("alice", List.of("other")), "g"));
        verifyNoInteractions(publisher, catalog);
    }

    @Test
    void foreignOwnerIsRejectedBeforeWorkspaceReads() {
        when(groups.getGroup("bob", "g")).thenThrow(new DatasetException("not found", 404));
        assertThrows(DatasetException.class, () -> service.snapshot(new DatasetScope("bob"), "g"));
        verifyNoInteractions(publisher, catalog);
    }
}
