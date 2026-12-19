package io.agentscope.dataagent.dataset.dataease;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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
        boolean manageDenied;

        FakeSelfReport(DataEaseProperties properties) {
            super(properties, json);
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
                    return json.readTree("{\"id\":\"44001\",\"name\":\"张三\",\"orgId\":\"58\"}");
                if (path.equals("/rest/dataease/model/listForSelectToBi"))
                    return json.readTree(
                            "[{\"id\":\"900\",\"name\":\"租户_报表_相关信息\",\"editable\":true}]");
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
        final List<Call> calls = new ArrayList<>();
        JsonNode stored;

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
                    case "/chart/listByDQ/900/-1" ->
                            json.readTree(
                                    """
                                    {"dimensionList":[{"id":"11","name":"项目名称","groupType":"d","deType":0,"summary":"count","sort":"none","extField":0}],
                                     "quotaList":[{"id":"21","name":"累计访问次数","groupType":"q","deType":2,"summary":"sum","sort":"none","extField":0}]}
                                    """);
                    case "/dataVisualization/saveCanvas" -> {
                        stored = node.deepCopy();
                        ((com.fasterxml.jackson.databind.node.ObjectNode) stored)
                                .put("id", "555")
                                .put("pid", "0")
                                .put("status", 1)
                                .put("weight", 9);
                        yield json.getNodeFactory().textNode("555");
                    }
                    case "/dataVisualization/findById" ->
                            "777".equals(node.path("id").asText())
                                    ? json.readTree(
                                            """
                                            {"name":"使用情况","canvasViewInfo":{"v":{"tableId":"900","type":"area","title":"用户数",
                                              "xAxis":[{"name":"项目名称"}],"yAxis":[{"name":"累计访问次数","summary":"sum"}]}}}
                                            """)
                                    : stored;
                    case "/datasetTree/details/900" -> json.readTree("{\"id\":\"900\"}");
                    case "/datasetData/previewData" ->
                            json.readTree(
                                    """
                                    {"data":{"fields":[{"name":"项目名称","dataeaseName":"f_p"}],
                                     "data":[{"f_p":"咪咕音乐"},{"f_p":"咪咕视频"}]}}
                                    """);
                    default -> json.nullNode();
                };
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

    @Test
    void newDashboardIsOneSaveCanvasWithDirectoryAndPermissionsThenPublished() throws Exception {
        var saved = service.save(context, SPEC);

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
        service.save(context, SPEC);
        Map<String, Object> current = service.current(context);
        List<Map<String, Object>> charts = (List<Map<String, Object>>) current.get("charts");
        assertThat(charts).hasSize(2).noneMatch(c -> "rich-text".equals(c.get("type")));
        assertThat((List<String>) current.get("pageParts"))
                .singleElement()
                .asString()
                .startsWith("文字：");
    }

    @Test
    void laterSaveChecksForEditsAndLeavesPermissionsAlone() {
        service.save(context, SPEC);
        String firstContent = client.stored.path("contentId").asText();
        client.calls.clear();

        service.save(context, SPEC);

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

    @Test
    void refusesToCreateWithoutDirectoryOrOperators() {
        properties.setDirectoryId("");
        assertThatThrownBy(() -> service.save(context, SPEC))
                .isInstanceOf(DatasetException.class)
                .hasMessageContaining("directory-id");
        assertThat(client.paths()).doesNotContain("/dataVisualization/saveCanvas");
    }

    @Test
    void laterSaveStopsWhenSelfReportWithdrewManagePermission() {
        service.save(context, SPEC);
        client.calls.clear();
        selfReport.manageDenied = true;

        assertThatThrownBy(() -> service.save(context, SPEC))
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
                .containsExactly("900");
        assertThatThrownBy(() -> service.bind("admin", "c3", "901"))
                .isInstanceOf(DatasetException.class)
                .hasMessageContaining("没有这个数据集");
        assertThat(client.paths()).doesNotContain("/datasetTree/tree");
    }

    @Test
    void fieldsCarryPreviewSampleAndUsageOfDashboardsOnTheSameDataset() {
        Map<String, Object> facts = service.fields(context);

        assertThat(facts.get("样本说明").toString()).contains("前 100 行");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> fields = (List<Map<String, Object>>) facts.get("字段");
        assertThat(fields.get(0)).containsEntry("name", "项目名称").containsEntry("样本不同值", 2);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> usage = (List<Map<String, Object>>) facts.get("已有图表用法");
        assertThat(usage).hasSize(1);
        assertThat(usage.get(0)).containsEntry("仪表盘", "使用情况").containsEntry("图表", "用户数");
        // Only DataEase's own preview runs against the data; nothing scans the whole dataset.
        assertThat(client.paths())
                .doesNotContain("/chartData/getData", "/datasetData/getDatasetTotal");
    }
}
