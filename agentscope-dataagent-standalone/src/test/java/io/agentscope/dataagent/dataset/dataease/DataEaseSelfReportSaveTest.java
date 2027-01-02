package io.agentscope.dataagent.dataset.dataease;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.dataagent.dataset.DatasetException;
import io.agentscope.dataagent.dataset.KnowledgeBaseAccessService;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Request sequence and bodies must match what the self-report editor sends (captured 2026-12-19). */
class DataEaseSelfReportSaveTest {
    private final ObjectMapper json = new ObjectMapper();

    private record Call(String path, JsonNode body, String token) {}

    /** Answers like the self-report backend for user 33163 who may pick dataset 900 only. */
    private class FakeSelfReport extends SelfReportClient {
        final List<String> paths = new ArrayList<>();
        final List<String> sessions = new ArrayList<>();
        final List<String> removed = new ArrayList<>();
        boolean manageDenied;
        boolean deleteRefused;
        String org = "58";

        FakeSelfReport(DataEaseProperties properties) {
            super(properties, json);
        }

        @Override
        public void deleteDashboard(SelfReportIdentity identity, String dashboardId) {
            if (deleteRefused) throw new DatasetException("自助报表拒绝：已上线", 400);
            removed.add(identity.biSession() + ":" + dashboardId);
            client.deleted = true;
        }

        @Override
        JsonNode post(SelfReportIdentity identity, String path, Object body) {
            paths.add(path);
            try {
                return json.readTree(
                        """
                        {"rows":[{"id":"777","name":"使用情况","stateName":"已发布","modelList":[{"id":"900"}]},
                                 {"id":"778","name":"别的","stateName":"已发布","modelList":[{"id":"901"}]}]}
                        """);
            } catch (java.io.IOException e) {
                throw new IllegalStateException(e);
            }
        }

        @Override
        JsonNode get(SelfReportIdentity identity, String path) {
            if (identity == null || !identity.present())
                throw new DatasetException("请先登录自助报表", 401);
            paths.add(path);
            sessions.add(identity.biSession());
            try {
                if (path.equals("/rest/auth/operator/get"))
                    return json.readTree(
                            "{\"id\":\"44001\",\"name\":\"张三\",\"orgId\":\"" + org + "\"}");
                if (path.equals("/rest/directory/listDirectoryWithOutLeaf?objType=1"))
                    return json.readTree(
                            "[{\"id\":\"d-1\",\"name\":\"市场经营\",\"children\":"
                                    + "[{\"id\":\"d-2\",\"name\":\"收入\",\"children\":[]}]},"
                                    + "{\"id\":\"dir-1\",\"name\":\"默认目录\"}]");
                if (path.equals("/rest/dataease/model/listForSelectToBi"))
                    return json.readTree(
                            "[{\"id\":\"900\",\"name\":\"租户_报表_相关信息\",\"editable\":true},"
                                    + "{\"id\":\"902\",\"name\":\"Dify问答详情\",\"editable\":true},"
                                    + "{\"id\":\"903\",\"name\":\"三\",\"editable\":true},"
                                    + "{\"id\":\"904\",\"name\":\"四\",\"editable\":true}]");
                if (path.startsWith("/rest/dashboard/checkManagePermission/")) {
                    if (manageDenied) throw new DatasetException("自助报表拒绝：无权限", 400);
                    return json.getNodeFactory().textNode("校验通过");
                }
            } catch (java.io.IOException e) {
                throw new IllegalStateException(e);
            }
            throw new IllegalStateException(path);
        }
    }

    /** Records every DataEase call and answers like the self-report server. */
    private class FakeClient extends DataEaseClient {
        // Datasets are read from several threads.
        final List<Call> calls = new java.util.concurrent.CopyOnWriteArrayList<>();
        JsonNode stored;
        boolean deleted;
        boolean changedByOthers;

        FakeClient(DataEaseProperties properties) {
            super(properties, json);
        }

        @Override
        JsonNode post(String path, Object body) {
            JsonNode node = json.valueToTree(body);
            calls.add(new Call(path, node, DataEaseClient.borrowedToken()));
            try {
                return switch (path) {
                    case "/datasetTree/tree" ->
                            json.readTree(
                                    """
                                    [{"id":"0","name":"root","leaf":false,"children":[
                                      {"id":"900","name":"租户_报表_相关信息","leaf":true}]}]
                                    """);
                    case "/chart/listByDQ/902/-1" ->
                            json.readTree(
                                    """
                                    {"dimensionList":[{"id":"31","name":"created_at","groupType":"d","deType":1,"summary":"count","sort":"none","extField":0},
                                      {"id":"32","name":"应用名称","groupType":"d","deType":0,"summary":"count","sort":"none","extField":0}],
                                     "quotaList":[{"id":"-1","name":"记录数*","groupType":"q","deType":2,"summary":"count","sort":"none","extField":1}]}
                                    """);
                    case "/chart/listByDQ/900/-1" ->
                            json.readTree(
                                    """
                                    {"dimensionList":[{"id":"11","name":"项目名称","groupType":"d","deType":0,"summary":"count","sort":"none","extField":0}],
                                     "quotaList":[{"id":"21","name":"累计访问次数","groupType":"q","deType":2,"summary":"sum","sort":"none","extField":0}]}
                                    """);
                    case "/dataVisualization/saveCanvas" -> {
                        deleted = false;
                        stored = node.deepCopy();
                        ((com.fasterxml.jackson.databind.node.ObjectNode) stored)
                                .put("id", "555")
                                .put("pid", "0")
                                .put("status", 1)
                                .put("weight", 9);
                        yield json.getNodeFactory().textNode("555");
                    }
                    case "/dataVisualization/updateCanvas" -> {
                        var o = (com.fasterxml.jackson.databind.node.ObjectNode) stored;
                        for (String f :
                                List.of("name", "canvasStyleData", "componentData", "contentId"))
                            if (node.has(f)) o.set(f, node.get(f));
                        // Like DataEase: stores the charts it is sent and leaves the others;
                        // publishing drops those that are no longer on the canvas.
                        var views =
                                (com.fasterxml.jackson.databind.node.ObjectNode)
                                        o.path("canvasViewInfo");
                        node.path("canvasViewInfo")
                                .fields()
                                .forEachRemaining(v -> views.set(v.getKey(), v.getValue()));
                        List<String> ids = new ArrayList<>();
                        views.fieldNames().forEachRemaining(ids::add);
                        String canvas = o.path("componentData").asText();
                        ids.stream().filter(v -> !canvas.contains(v)).forEach(views::remove);
                        yield json.nullNode();
                    }
                    case "/dataVisualization/findById" -> {
                        if (deleted && !"777".equals(node.path("id").asText()))
                            throw new DatasetException(
                                    "DataEase /dataVisualization/findById 失败：资源不存在或已经被删除...", 502);
                        yield "777".equals(node.path("id").asText())
                                ? json.readTree(
                                        """
                                        {"name":"使用情况","canvasViewInfo":{"v":{"tableId":"900","type":"area","title":"用户数",
                                          "xAxis":[{"name":"项目名称"}],"yAxis":[{"name":"累计访问次数","summary":"sum"}]}}}
                                        """)
                                : stored;
                    }
                    case "/dataVisualization/checkCanvasChange" ->
                            json.getNodeFactory().textNode(changedByOthers ? "Repeat" : "Success");
                    case "/chartData/getData" ->
                            json.readTree(
                                    """
                                    {"data":{"fields":[{"id":"21","name":"累计访问次数","dataeaseName":"*"}],
                                     "tableRow":[{"*":42.0}]}}
                                    """);
                    case "/datasetTree/details/900" -> json.readTree("{\"id\":\"900\"}");
                    case "/datasetData/previewData" ->
                            json.readTree(
                                    """
                                    {"data":{"fields":[{"name":"项目名称","dataeaseName":"f_p"}],
                                     "data":[{"f_p":"咪咕音乐"},{"f_p":"咪咕视频"}]}}
                                    """);
                    default -> json.nullNode();
                };
            } catch (DatasetException e) {
                throw e;
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }

        List<String> paths() {
            return calls.stream().map(Call::path).toList();
        }

        JsonNode last(String path) {
            JsonNode found = null;
            for (Call c : calls) if (c.path().equals(path)) found = c.body();
            return found;
        }
    }

    private DataEaseProperties properties;
    private FakeClient client;
    private DataEaseDashboardService service;
    private RuntimeContext context;
    private FakeSelfReport selfReport;

    @BeforeEach
    void setUp() {
        properties = new DataEaseProperties();
        properties.setEnabled(true);
        properties.setSaveMode("selfreport");
        properties.setDirectoryId("dir-1");
        properties.setOperatorIds(List.of("33163"));
        properties.setTemplates("dataease/defaults-selfreport-20261219.json");
        client = new FakeClient(properties);
        KnowledgeBaseAccessService access = mock(KnowledgeBaseAccessService.class);
        when(access.isAdmin("admin")).thenReturn(true);
        selfReport = new FakeSelfReport(properties);
        service =
                new DataEaseDashboardService(
                        client,
                        new DataEaseCanvasBuilder(json, properties),
                        access,
                        json,
                        selfReport);
        service.remember("admin", new SelfReportIdentity("bi-session-1", "de-token-1"));
        service.bind("admin", "c1", "900");
        context =
                RuntimeContext.builder()
                        .userId("admin")
                        .sessionId("s")
                        .put(DataEaseTurn.class, new DataEaseTurn("c1"))
                        .build();
    }

    private static final String SPEC =
            """
            {"title":"项目访问","charts":[
             {"type":"indicator","title":"累计访问","measures":[{"field":"累计访问次数","agg":"sum"}]},
             {"type":"bar","title":"各项目","dimensions":["项目名称"],"measures":[{"field":"累计访问次数","agg":"sum"}]}]}
            """;

    private DataEaseDashboardService.Saved create(String conversation, String spec) {
        return service.create(
                "admin",
                conversation,
                DataEaseSpecReader.read(json, spec, DataEaseDashboardSpec.class),
                false);
    }

    private DataEaseDashboardService.Edited edit(String chartId, String text) {
        return service.edit(
                "admin",
                "c1",
                chartId,
                null,
                DataEaseSpecReader.read(json, text, DataEaseDashboardEdit.class));
    }

    @Test
    void newDashboardIsOneSaveCanvasWithDirectoryAndPermissionsThenPublished() throws Exception {
        var saved = create("c1", SPEC);

        assertThat(saved.dashboardId()).isEqualTo("555");
        assertThat(client.paths())
                .containsSubsequence(
                        "/dataVisualization/saveCanvas", "/dataVisualization/updatePublishStatus")
                .doesNotContain("/dataVisualization/updateCanvas");
        JsonNode body = client.last("/dataVisualization/saveCanvas");
        assertThat(body.path("id").isNull()).isTrue();
        assertThat(body.path("parentIds").toString()).isEqualTo("[\"dir-1\"]");
        // The signed-in self-report user, not the configured fallback operator.
        assertThat(body.path("manageOperators").toString()).isEqualTo("[\"44001\"]");
        assertThat(body.path("viewOperators").toString()).isEqualTo("[\"44001\"]");
        assertThat(client.calls).allMatch(c -> "de-token-1".equals(c.token()));
        assertThat(selfReport.sessions).containsOnly("bi-session-1");
        assertThat(body.path("manageGroups")).isEmpty();
        assertThat(body.path("assets").asText()).isEqualTo("NO");
        assertThat(body.path("unit").asText()).isEqualTo("min");
        assertThat(body.path("status").asInt()).isEqualTo(0);
        assertThat(body.path("subcategory").asInt()).isEqualTo(0);
        assertThat(body.path("checkVersion").asText()).isEqualTo("2.10.15");
        assertThat(body.path("dataState").asText()).isEqualTo("ready");
        assertThat(body.path("contentId").asText()).matches("\\d+");
        // Two charts plus the title card (a rich-text view).
        assertThat(json.readTree(body.path("componentData").asText())).hasSize(3);
        assertThat(body.path("canvasViewInfo").size()).isEqualTo(3);

        JsonNode publish = client.last("/dataVisualization/updatePublishStatus");
        assertThat(publish.path("id").asText()).isEqualTo("555");
        assertThat(publish.path("status").asInt()).isEqualTo(1);
        assertThat(publish.path("activeViewIds")).hasSize(3);
    }

    @Test
    @SuppressWarnings("unchecked")
    void currentDashboardListsChartsApartFromTheTitleAndFilter() {
        create("c1", SPEC);
        Map<String, Object> current = service.current(context);
        List<Map<String, Object>> charts = (List<Map<String, Object>>) current.get("charts");
        assertThat(charts).hasSize(2).noneMatch(c -> "rich-text".equals(c.get("type")));
        // The self-report's own ceiling of 1000 rows is not a "top 1000" somebody asked for.
        assertThat(charts).noneMatch(c -> c.containsKey("limit"));
        assertThat(charts.get(1))
                .containsEntry("title", "各项目")
                .containsEntry("dataset", "租户_报表_相关信息")
                .containsEntry("dimensions", List.of("项目名称"))
                .containsEntry(
                        "measures",
                        List.of(Map.of("field", "累计访问次数", "agg", "sum", "label", "累计访问次数")));
        assertThat((List<Map<String, Object>>) current.get("pageParts"))
                .singleElement()
                .satisfies(
                        part ->
                                assertThat(part)
                                        .containsEntry("kind", "标题")
                                        .containsKey("id")
                                        .containsEntry("text", "项目访问")
                                        .hasEntrySatisfying(
                                                "change",
                                                t -> assertThat((String) t).contains("title")));
    }

    @Test
    void laterSaveChecksForEditsAndLeavesPermissionsAlone() {
        create("c1", SPEC);
        String firstContent = client.stored.path("contentId").asText();
        client.calls.clear();

        edit(null, "{\"remove\":[\"%s\"]}".formatted(chartId("各项目")));

        assertThat(selfReport.paths).contains("/rest/dashboard/checkManagePermission/555");
        assertThat(client.paths())
                .containsSubsequence(
                        "/dataVisualization/checkCanvasChange",
                        "/dataVisualization/updateCanvas",
                        "/dataVisualization/updatePublishStatus")
                .doesNotContain("/dataVisualization/saveCanvas");
        JsonNode check = client.last("/dataVisualization/checkCanvasChange");
        assertThat(check.path("contentId").asText()).isEqualTo(firstContent);
        JsonNode update = client.last("/dataVisualization/updateCanvas");
        assertThat(update.path("id").asText()).isEqualTo("555");
        assertThat(update.path("contentId").asText()).isNotEqualTo(firstContent);
        for (String field :
                List.of(
                        "parentIds",
                        "manageOperators",
                        "viewOperators",
                        "manageGroups",
                        "viewGroups",
                        "assets")) assertThat(update.has(field)).as(field).isFalse();
        assertThat(update.path("status").asInt()).isEqualTo(1);
    }

    private String chartId(String title) {
        for (JsonNode v : client.stored.path("canvasViewInfo"))
            if (title.equals(v.path("title").asText())) return v.path("id").asText();
        throw new AssertionError("没有图表 " + title);
    }

    private JsonNode component(String id) throws Exception {
        for (JsonNode c : json.readTree(client.stored.path("componentData").asText()))
            if (id.equals(c.path("id").asText())) return c;
        throw new AssertionError("没有组件 " + id);
    }

    @Test
    void anEditWritesBackEverythingItDoesNotNameAndCanBeUndone() throws Exception {
        create("c1", SPEC);
        String kept = chartId("累计访问");
        String target = chartId("各项目");
        JsonNode keptView = client.stored.path("canvasViewInfo").path(kept).deepCopy();
        JsonNode keptComponent = component(kept);
        String before = client.stored.path("componentData").asText();
        client.calls.clear();

        var edited =
                edit(
                        null,
                        """
                        {"update":[{"id":"%s","type":"line","title":"项目走势"}]}
                        """
                                .formatted(target));

        assertThat(edited.changed()).containsExactly("「各项目」：换成基础折线图、标题改为「项目走势」");
        assertThat(client.stored.path("canvasViewInfo").path(kept)).isEqualTo(keptView);
        assertThat(component(kept)).isEqualTo(keptComponent);
        assertThat(client.stored.path("canvasViewInfo").path(target).path("type").asText())
                .isEqualTo("line");
        assertThat(client.paths())
                .containsSubsequence(
                        "/dataVisualization/checkCanvasChange",
                        "/dataVisualization/updateCanvas",
                        "/dataVisualization/updatePublishStatus")
                // Neither the name check nor the dataset's fields are needed for this change.
                .doesNotContain("/dataVisualization/nameCheck", "/chart/listByDQ/900/-1");

        service.undo("admin", "c1");
        assertThat(client.stored.path("componentData").asText()).isEqualTo(before);
    }

    @Test
    void withAChartPickedNothingElseMayChange() {
        create("c1", SPEC);
        String picked = chartId("各项目");
        String other = chartId("累计访问");
        client.calls.clear();
        for (String text :
                List.of(
                        "{\"update\":[{\"id\":\"%s\",\"title\":\"x\"}]}".formatted(other),
                        "{\"remove\":[\"%s\"]}".formatted(other),
                        "{\"update\":[{\"id\":\"%s\",\"title\":\"x\"}],\"title\":\"新名\"}"
                                .formatted(picked),
                        "{\"add\":[{\"type\":\"indicator\",\"title\":\"x\",\"measures\":[{\"field\":\"累计访问次数\"}]}]}"))
            assertThatThrownBy(() -> edit(picked, text))
                    .as(text)
                    .isInstanceOf(DatasetException.class)
                    .hasMessageContaining("用户选中了图表「各项目」");
        assertThat(client.paths()).doesNotContain("/dataVisualization/updateCanvas");

        assertThat(
                        edit(
                                        picked,
                                        "{\"update\":[{\"id\":\"%s\",\"type\":\"line\"}]}"
                                                .formatted(picked))
                                .changed())
                .containsExactly("「各项目」：换成基础折线图");
    }

    @Test
    void aDashboardSavedByOthersMeanwhileIsNotOverwritten() {
        create("c1", SPEC);
        String target = chartId("各项目");
        client.calls.clear();
        client.changedByOthers = true;
        assertThatThrownBy(() -> edit(null, "{\"remove\":[\"%s\"]}".formatted(target)))
                .isInstanceOf(DatasetException.class)
                .hasMessageContaining("刚刚被别人改过");
        assertThat(client.paths()).doesNotContain("/dataVisualization/updateCanvas");
        assertThat(service.undoable("admin", "c1")).isZero();
    }

    @Test
    void refusesToCreateWithoutDirectoryOrOperators() {
        properties.setDirectoryId("");
        assertThatThrownBy(() -> create("c1", SPEC))
                .isInstanceOf(DatasetException.class)
                .hasMessageContaining("保存目录");
        assertThat(client.paths()).doesNotContain("/dataVisualization/saveCanvas");
    }

    @Test
    void laterSaveStopsWhenSelfReportWithdrewManagePermission() {
        create("c1", SPEC);
        client.calls.clear();
        selfReport.manageDenied = true;

        assertThatThrownBy(() -> edit(null, "{\"remove\":[\"%s\"]}".formatted(chartId("各项目"))))
                .isInstanceOf(DatasetException.class)
                .hasMessageContaining("无权限");
        assertThat(client.paths()).doesNotContain("/dataVisualization/updateCanvas");
    }

    @Test
    void withoutSelfReportLoginNothingIsListedOrBound() {
        assertThatThrownBy(() -> service.datasets("someone-else"))
                .isInstanceOf(DatasetException.class)
                .hasMessageContaining("登录自助报表");
        assertThatThrownBy(() -> service.bind("someone-else", "c2", "900"))
                .isInstanceOf(DatasetException.class);
        assertThat(service.status("someone-else")).containsEntry("allowed", false);
    }

    @Test
    void onlyDatasetsTheSelfReportProjectOffersCanBeBound() {
        assertThat(service.datasets("admin"))
                .extracting(DataEaseClient.Dataset::id)
                .containsExactly("900", "902", "903", "904");
        assertThatThrownBy(() -> service.bind("admin", "c3", "901"))
                .isInstanceOf(DatasetException.class)
                .hasMessageContaining("没有这个数据集");
        assertThat(client.paths()).doesNotContain("/datasetTree/tree");
    }

    private DataEaseDashboardService.Sampled sampled(
            String userId, DataEaseDashboardService.DatasetRef ref) {
        return new DataEaseDashboardService.Sampled(
                client.chartFields(ref.id()), client.previewData(ref.id()));
    }

    @Test
    @SuppressWarnings("unchecked")
    void fieldsCarryPreviewSampleAndUsageOfDashboardsOnTheSameDataset() {
        Map<String, Object> facts = service.fields(context, this::sampled);

        assertThat(facts.get("样本说明").toString()).contains("前 100 行");
        List<Map<String, Object>> datasets = (List<Map<String, Object>>) facts.get("数据集");
        assertThat(datasets)
                .singleElement()
                .satisfies(d -> assertThat(d).containsEntry("dataset", "租户_报表_相关信息"));
        List<Map<String, Object>> fields = (List<Map<String, Object>>) datasets.get(0).get("字段");
        assertThat(fields.get(0)).containsEntry("name", "项目名称").containsEntry("样本不同值", 2);
        List<Map<String, Object>> usage = (List<Map<String, Object>>) datasets.get(0).get("已有图表用法");
        assertThat(usage).hasSize(1);
        assertThat(usage.get(0)).containsEntry("仪表盘", "使用情况").containsEntry("图表", "用户数");
        // Only DataEase's own preview runs against the data; nothing scans the whole dataset.
        assertThat(client.paths())
                .doesNotContain("/chartData/getData", "/datasetData/getDatasetTotal");
    }

    @Test
    @SuppressWarnings("unchecked")
    void usageHintsCanBeTurnedOffSoOnlyFieldsAndSampleAreRead() {
        properties.setUsageDashboards(0);

        Map<String, Object> facts = service.fields(context, this::sampled);

        List<Map<String, Object>> datasets = (List<Map<String, Object>>) facts.get("数据集");
        assertThat(datasets)
                .singleElement()
                .satisfies(d -> assertThat(d).containsKey("字段").doesNotContainKey("已有图表用法"));
        // No other dashboard is opened at all, not merely left out of the answer.
        assertThat(client.paths()).doesNotContain("/dataVisualization/findById");
    }

    @Test
    void conversationsAreListedAndUndoPutsBackThePreviousVersion() {
        create("c1", SPEC);
        String first = client.stored.path("componentData").asText();
        edit(null, "{\"title\":\"项目访问2\",\"remove\":[\"%s\"]}".formatted(chartId("累计访问")));
        assertThat(client.stored.path("componentData").asText()).isNotEqualTo(first);

        Map<String, Object> charts = service.charts("admin", "c1");
        assertThat(charts).containsEntry("undoable", 1);
        assertThat((List<?>) charts.get("charts"))
                .singleElement()
                .satisfies(c -> assertThat(((Map<?, ?>) c).get("title")).isEqualTo("各项目"));

        var restored = service.undo("admin", "c1");
        assertThat(restored.dashboardName()).isEqualTo("项目访问");
        assertThat(client.last("/dataVisualization/updateCanvas").path("componentData").asText())
                .isEqualTo(first);
        assertThat(service.undoable("admin", "c1")).isZero();
        assertThatThrownBy(() -> service.undo("admin", "c1"))
                .isInstanceOf(DatasetException.class)
                .hasMessageContaining("没有可撤销");

        assertThat(service.conversations("admin"))
                .singleElement()
                .satisfies(
                        row ->
                                assertThat(row)
                                        .containsEntry("conversationId", "c1")
                                        .containsEntry("dashboardId", "555")
                                        .containsEntry("dashboardName", "项目访问"));
    }

    /** What people made in the editor meanwhile goes only when they say so, and can come back. */
    @Test
    void undoAsksBeforeItTakesWorkDoneInTheEditorAlong() {
        create("c1", SPEC);
        String first = client.stored.path("componentData").asText();
        edit(null, "{\"remove\":[\"%s\"]}".formatted(chartId("累计访问")));
        edit(null, "{\"title\":\"项目访问2\"}");
        // Somebody saves it in the editor.
        String byHand = client.stored.path("componentData").asText().replace("各项目", "各个项目");
        ((ObjectNode) client.stored).put("componentData", byHand).put("contentId", "by-hand");

        assertThatThrownBy(() -> service.undo("admin", "c1"))
                .isInstanceOf(DataEaseTouchedException.class)
                .hasMessageContaining("手动改过");
        assertThat(client.stored.path("componentData").asText()).isEqualTo(byHand);
        assertThat(service.undoable("admin", "c1")).isEqualTo(2);

        assertThat(service.undo("admin", "c1", true).dashboardName()).isEqualTo("项目访问");
        assertThat(client.stored.path("componentData").asText()).isNotEqualTo(byHand);
        assertThat(service.undoable("admin", "c1")).isEqualTo(2);
        // The next step back is what was made by hand, the one after that the page before.
        service.undo("admin", "c1");
        assertThat(client.stored.path("componentData").asText()).isEqualTo(byHand);
        service.undo("admin", "c1");
        assertThat(client.stored.path("componentData").asText()).isEqualTo(first);
        assertThat(service.undoable("admin", "c1")).isZero();
    }

    @Test
    void thePageDrawsTheLayoutFirstThenEachChartAndRedrawsAfterASave() {
        create("c1", SPEC);
        Map<String, Object> page = service.render("admin", "c1", null, null, false);
        assertThat(page).containsEntry("name", "项目访问").containsEntry("undoable", 0);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> blocks = (List<Map<String, Object>>) page.get("blocks");
        List<Map<?, ?>> charts =
                blocks.stream()
                        .filter(b -> "chart".equals(b.get("kind")))
                        .<Map<?, ?>>map(b -> (Map<?, ?>) b.get("chart"))
                        .toList();
        assertThat(charts)
                .isNotEmpty()
                .allSatisfy(c -> assertThat(c.get("pending")).isEqualTo(true));
        assertThat(client.paths()).doesNotContain("/chartData/getData");
        assertThat(page.get("charts"))
                .as("the list beside the page comes with it")
                .isEqualTo(service.charts("admin", "c1").get("charts"));

        String viewId = (String) charts.get(0).get("viewId");
        Map<String, Object> one =
                service.chartData("admin", "c1", viewId, "2026-12-01", "2026-12-07");
        assertThat(one.get("rows")).isEqualTo(List.of(List.of(42L)));
        assertThatThrownBy(() -> service.chartData("admin", "c1", "nope", null, null))
                .isInstanceOf(DatasetException.class)
                .hasMessageContaining("没有这个图表");
        assertThatThrownBy(
                        () -> service.chartData("admin", "c1", viewId, "2026-12-08", "2026-12-01"))
                .isInstanceOf(DatasetException.class)
                .hasMessageContaining("不能晚于");

        long reads = client.paths().stream().filter("/dataVisualization/findById"::equals).count();
        service.chartData("admin", "c1", viewId, null, null);
        assertThat(client.paths().stream().filter("/dataVisualization/findById"::equals).count())
                .as("charts reuse the definition the page was laid out with")
                .isEqualTo(reads);
        service.render("admin", "c1", null, null, false);
        assertThat(client.paths().stream().filter("/dataVisualization/findById"::equals).count())
                .as("coming back from the editor shows what was changed there")
                .isEqualTo(reads + 1);

        edit(null, "{\"title\":\"项目访问2\",\"remove\":[\"%s\"]}".formatted(chartId("累计访问")));
        assertThat(service.render("admin", "c1", null, null, false))
                .as("a save drops the cached definition")
                .containsEntry("name", "项目访问2");
        assertThatThrownBy(() -> service.render("admin", "nobody-here", null, null, false))
                .isInstanceOf(DatasetException.class);
    }

    @Test
    void aDashboardDeletedInSelfReportIsReportedPlainlyAndTheNextSaveCreatesANewOne() {
        create("c1", SPEC);
        edit(null, "{\"title\":\"项目访问\",\"remove\":[\"%s\"]}".formatted(chartId("累计访问")));
        // The page asks once after a save and may be given what was read right then; it is deleted
        // after that.
        service.render("admin", "c1", null, null, false);
        client.deleted = true;
        assertThatThrownBy(() -> service.render("admin", "c1", null, null, false))
                .isInstanceOf(DatasetException.class)
                .hasMessageContaining("已在自助报表中删除")
                .extracting(e -> ((DatasetException) e).status())
                .isEqualTo(410);
        assertThatThrownBy(() -> service.undo("admin", "c1"))
                .isInstanceOf(DatasetException.class)
                .hasMessageContaining("已在自助报表中删除");

        long creates =
                client.paths().stream().filter("/dataVisualization/saveCanvas"::equals).count();
        create("c1", SPEC);
        assertThat(client.paths().stream().filter("/dataVisualization/saveCanvas"::equals).count())
                .as("a new dashboard is created instead of updating the deleted one")
                .isGreaterThan(creates);
        assertThat(service.render("admin", "c1", null, null, false))
                .containsEntry("name", "项目访问")
                .containsEntry("undoable", 0);
    }

    @Test
    void summaryGivesFieldNamesAndUsageWithoutReadingData() {
        Map<String, Object> summary = service.summary("admin", "902");
        assertThat(summary)
                .containsEntry("name", "Dify问答详情")
                .containsEntry("dimensions", List.of("created_at", "应用名称"))
                .containsEntry("measures", List.of("记录数*"))
                .containsEntry("dateFields", List.of("created_at"));
        assertThat(summary.get("dashboards")).isInstanceOf(Integer.class);
        assertThatThrownBy(() -> service.summary("admin", "999"))
                .isInstanceOf(DatasetException.class)
                .hasMessageContaining("没有这个数据集");
        assertThat(client.paths())
                .doesNotContain("/chartData/getData", "/datasetData/previewData/902");
    }

    @Test
    void bindsAnyNumberOfDatasetsAndOnlyAddsOnceADashboardExists() {
        assertThat(service.bind("admin", "c5", List.of("900", "902", "903", "904")).datasets())
                .hasSize(4);
        var session = service.bind("admin", "c5", List.of("902"));
        // Before a dashboard exists the choice can change freely.
        session = service.bind("admin", "c5", List.of("900", "902"));
        assertThat(session.datasets())
                .extracting(DataEaseDashboardService.DatasetRef::name)
                .containsExactly("租户_报表_相关信息", "Dify问答详情");

        create("c5", MULTI_SPEC);
        assertThatThrownBy(() -> service.bind("admin", "c5", List.of("902")))
                .isInstanceOf(DatasetException.class)
                .hasMessageContaining("只能追加");
        assertThat(service.bind("admin", "c5", List.of("900", "902", "903")).dashboardId())
                .isEqualTo("555");
    }

    private static final String MULTI_SPEC =
            """
            {"title":"平台使用情况","dateFilter":{"field":"created_at","recent":30},"charts":[
             {"type":"indicator","title":"累计访问","dataset":"租户_报表_相关信息","measures":[{"field":"累计访问次数","agg":"sum"}]},
             {"type":"indicator","title":"问答次数","dataset":"Dify问答详情","measures":[{"field":"记录数*","agg":"count"}]},
             {"type":"bar","title":"各项目访问","dataset":"租户_报表_相关信息","dimensions":["项目名称"],"measures":[{"field":"累计访问次数","agg":"sum"}],"limit":10},
             {"type":"area","title":"每日问答","dataset":"Dify问答详情","dimensions":["created_at"],"measures":[{"field":"记录数*","agg":"count"}],"granularity":"day"},
             {"type":"bar-horizontal","title":"应用排行","dataset":"Dify问答详情","dimensions":["应用名称"],"measures":[{"field":"记录数*","agg":"count"}],"limit":10}]}
            """;

    @Test
    void severalDatasetsGetAnOverviewThenOneBlockEachAndPerDatasetDateLinks() throws Exception {
        service.bind("admin", "c6", List.of("900", "902"));
        create("c6", MULTI_SPEC);
        JsonNode body = client.last("/dataVisualization/saveCanvas");
        JsonNode all = json.readTree(body.path("componentData").asText());
        JsonNode views = body.path("canvasViewInfo");

        List<String> headings = new java.util.ArrayList<>();
        JsonNode query = null;
        for (JsonNode c : all) {
            if ("VQuery".equals(c.path("component").asText())) query = c;
            else if ("rich-text".equals(c.path("innerType").asText()) && c.path("y").asInt() > 1)
                headings.add(
                        c.path("propValue").path("textValue").asText().replaceAll("<[^>]+>|▍", ""));
        }
        assertThat(headings).containsExactly("核心指标", "租户_报表_相关信息", "Dify问答详情");
        // Text cards must not query data: "template" makes the editor call getData and fail.
        views.forEach(
                v -> {
                    if ("rich-text".equals(v.path("type").asText()))
                        assertThat(v.path("dataFrom").asText()).isEqualTo("dataset");
                });

        // Both KPI cards share the overview row; each dataset block follows in the chosen order.
        int kpiY = -1, projectsY = -1, difyY = -1;
        for (JsonNode c : all) {
            JsonNode v = views.path(c.path("id").asText());
            switch (v.path("title").asText()) {
                case "累计访问", "问答次数" -> {
                    if (kpiY >= 0) assertThat(c.path("y").asInt()).isEqualTo(kpiY);
                    kpiY = c.path("y").asInt();
                    assertThat(c.path("sizeX").asInt()).isEqualTo(36);
                }
                case "各项目访问" -> projectsY = c.path("y").asInt();
                case "每日问答" -> difyY = c.path("y").asInt();
                default -> {}
            }
        }
        assertThat(kpiY).isLessThan(projectsY);
        assertThat(projectsY).isLessThan(difyY);
        assertThat(views.toString()).contains("\"tableId\":\"902\"", "\"tableId\":\"900\"");

        // The date filter links only the dataset that has created_at, on its field id.
        JsonNode cond = query.path("propValue").get(0);
        assertThat(cond.path("checkedFields")).hasSize(3);
        for (JsonNode id : cond.path("checkedFields")) {
            assertThat(views.path(id.asText()).path("tableId").asText()).isEqualTo("902");
            assertThat(cond.path("checkedFieldsMap").path(id.asText()).asText()).isEqualTo("31");
        }
        assertThat(all.get(0).path("propValue").path("textValue").asText())
                .contains("数据来源：租户_报表_相关信息、Dify问答详情");
    }

    @Test
    void chartsMustNameTheirDatasetWhenThereAreSeveral() {
        service.bind("admin", "c7", List.of("900", "902"));
        assertThatThrownBy(() -> create("c7", SPEC))
                .isInstanceOf(DatasetException.class)
                .hasMessageContaining("每个图表须写 dataset");
        assertThatThrownBy(() -> create("c7", MULTI_SPEC.replace("\"项目名称\"", "\"应用名称\"")))
                .isInstanceOf(DatasetException.class)
                .hasMessageContaining("没有字段「应用名称」");
    }

    @Test
    @SuppressWarnings("unchecked")
    void directoriesAreTheCurrentProjectsAndTheLastChoiceIsPreselected() {
        Map<String, Object> first = service.directories("admin");
        List<SelfReportClient.Directory> dirs =
                (List<SelfReportClient.Directory>) first.get("directories");
        assertThat(dirs)
                .extracting(SelfReportClient.Directory::path)
                .containsExactly("市场经营", "市场经营 / 收入", "默认目录");
        // Nothing chosen yet in this project: the configured directory, since it is here.
        assertThat(first.get("last")).isEqualTo("dir-1");

        service.bind("admin", "c2", List.of("900"), "d-2");
        assertThat(service.directories("admin").get("last")).isEqualTo("d-2");
        assertThat(service.session("admin", "c2").directoryName()).isEqualTo("市场经营 / 收入");
        assertThatThrownBy(() -> service.bind("admin", "c3", List.of("900"), "elsewhere"))
                .isInstanceOf(DatasetException.class)
                .hasMessageContaining("没有这个目录");
    }

    @Test
    void aNewDashboardIsFiledInTheDirectoryChosenForTheConversation() {
        service.bind("admin", "c1", List.of("900"), "d-2");
        create("c1", SPEC);
        assertThat(client.last("/dataVisualization/saveCanvas").path("parentIds").toString())
                .isEqualTo("[\"d-2\"]");
        // Filed: picking another directory afterwards does not move it.
        service.bind("admin", "c1", List.of("900"), "d-1");
        assertThat(service.session("admin", "c1").directoryId()).isEqualTo("d-2");
    }

    @Test
    void deletingRemovesTheDashboardInSelfReportThenTheConversation() throws Exception {
        String saved = json.writeValueAsString(create("c1", SPEC));
        edit(null, "{\"remove\":[\"%s\"]}".formatted(chartId("各项目")));
        assertThat(saved).contains("555").doesNotContain("resourceId", "editUrl");
        assertThat(service.current(context)).doesNotContainKey("editUrl");
        assertThat(service.undoable("admin", "c1")).isPositive();
        service.remember("other", new SelfReportIdentity("bi-session-2", "de-token-2"));
        service.delete("other", "c1");
        assertThat(service.conversations("admin")).hasSize(1);
        assertThat(selfReport.removed).isEmpty();

        service.delete("admin", "c1");

        assertThat(selfReport.removed).containsExactly("bi-session-1:555");
        assertThat(selfReport.paths).contains("/rest/dashboard/checkManagePermission/555");

        assertThat(service.conversations("admin")).isEmpty();
        assertThat(service.session("admin", "c1")).isNull();
        assertThat(service.undoable("admin", "c1")).isZero();
        // A turn still running when the conversation was deleted must not bring it back.
        assertThatThrownBy(() -> create("c1", SPEC)).isInstanceOf(DatasetException.class);
        assertThat(service.conversations("admin")).isEmpty();
        service.delete("admin", "c1");
        assertThat(selfReport.removed).hasSize(1);
    }

    @Test
    void aRefusedDeleteKeepsTheConversationAndAnAlreadyDeletedDashboardOnlyLeavesTheList() {
        create("c1", SPEC);
        selfReport.manageDenied = true;
        assertThatThrownBy(() -> service.delete("admin", "c1")).hasMessageContaining("无权限");
        selfReport.manageDenied = false;
        selfReport.deleteRefused = true;
        assertThatThrownBy(() -> service.delete("admin", "c1")).hasMessageContaining("已上线");
        assertThat(service.conversations("admin")).hasSize(1);
        assertThat(selfReport.removed).isEmpty();

        client.deleted = true;
        service.delete("admin", "c1");
        assertThat(service.conversations("admin")).isEmpty();
        assertThat(selfReport.removed).isEmpty();
    }

    @Test
    void conversationsOfAnotherSelfReportProjectAreHiddenAndCannotBeUsed() {
        create("c1", SPEC);
        assertThat(service.conversations("admin")).hasSize(1);

        assertThat(service.status("admin")).containsEntry("projectId", "58");
        selfReport.org = "959";
        assertThat(service.status("admin")).containsEntry("projectId", "959");

        assertThat(service.conversations("admin")).isEmpty();
        for (Runnable use :
                List.<Runnable>of(
                        () -> service.session("admin", "c1"),
                        () -> service.render("admin", "c1", null, null, false),
                        () -> create("c1", SPEC),
                        () -> service.undo("admin", "c1"),
                        () -> service.delete("admin", "c1"),
                        () -> service.bind("admin", "c1", "900")))
            assertThatThrownBy(use::run)
                    .isInstanceOf(DatasetException.class)
                    .hasMessageContaining("另一个项目")
                    .satisfies(e -> assertThat(((DatasetException) e).status()).isEqualTo(409));
        assertThat(service.directories("admin").get("last")).isEqualTo("dir-1");
    }
}
