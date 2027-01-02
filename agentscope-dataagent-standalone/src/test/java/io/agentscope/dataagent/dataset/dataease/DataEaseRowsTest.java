package io.agentscope.dataagent.dataset.dataease;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.agentscope.dataagent.dataset.dataease.DataEaseCanvasBuilder.Source;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Charts that come and go on a page the platform laid out leave no holes behind. */
class DataEaseRowsTest {
    private static final List<DataEaseDashboardService.DatasetRef> DATASETS =
            List.of(new DataEaseDashboardService.DatasetRef("900", "访问明细"));

    private final ObjectMapper json = new ObjectMapper();
    private DataEaseCanvasBuilder builder;
    private ObjectNode dashboard;

    @BeforeEach
    void aPageThePlatformLaidOut() throws Exception {
        builder = new DataEaseCanvasBuilder(json, "dataease/defaults-selfreport-20261219.json");
        DataEaseCanvasBuilder.Canvas canvas =
                builder.build(
                        DataEaseSpecReader.read(
                                json,
                                """
                                {"title":"访问","dateFilter":{"field":"访问时间","recent":30},"charts":[
                                 {"type":"indicator","title":"次数","measures":[{"field":"记录数*"}]},
                                 {"type":"indicator","title":"时长","measures":[{"field":"时长"}]},
                                 {"type":"area","title":"每日访问","dimensions":["访问时间"],"measures":[{"field":"记录数*"}],"granularity":"day"},
                                 {"type":"bar-horizontal","title":"页面排行","dimensions":["页面"],"measures":[{"field":"记录数*"}],"limit":10},
                                 {"type":"pie-donut","title":"渠道占比","dimensions":["渠道"],"measures":[{"field":"记录数*"}],"limit":6},
                                 {"type":"table-normal","title":"汇总","dimensions":["页面"],"measures":[{"field":"时长"}]}]}
                                """,
                                DataEaseDashboardSpec.class),
                        List.of(new Source("900", "访问明细", fields())),
                        "800");
        dashboard = json.createObjectNode();
        dashboard.put("name", "访问");
        dashboard.put("canvasStyleData", "{}");
        dashboard.set("canvasViewInfo", canvas.canvasViewInfo());
        dashboard.put("componentData", canvas.componentData());
        assertThat(rows())
                .containsExactly(
                        "访问 50|查询组件 22",
                        "核心指标 72",
                        "次数 36|时长 36",
                        "趋势 72",
                        "每日访问 72",
                        "对比与分布 72",
                        "页面排行 36|渠道占比 36",
                        "明细 72",
                        "汇总 72");
    }

    private JsonNode fields() throws Exception {
        return json.readTree(
                """
                {"dimensionList":[
                  {"id":"1","name":"访问时间","groupType":"d","deType":1,"summary":"count","sort":"none","dateStyle":"y_M_d"},
                  {"id":"2","name":"页面","groupType":"d","deType":0,"summary":"count","sort":"none"},
                  {"id":"3","name":"渠道","groupType":"d","deType":0,"summary":"count","sort":"none"}],
                 "quotaList":[
                  {"id":"4","name":"时长","groupType":"q","deType":2,"summary":"sum","sort":"none"},
                  {"id":"-1","name":"记录数*","groupType":"q","deType":2,"summary":"count","sort":"none"}]}
                """);
    }

    private String id(String title) {
        for (JsonNode v : dashboard.path("canvasViewInfo"))
            if (title.equals(v.path("title").asText())) return v.path("id").asText();
        throw new AssertionError("没有 " + title);
    }

    /** Applies an edit, checks nothing but places changed on other charts, and keeps the result. */
    private DataEaseCanvasEditor.Result edit(String text, Object... args) throws Exception {
        JsonNode before = dashboard.deepCopy();
        var r =
                new DataEaseCanvasEditor(
                                json,
                                builder,
                                DATASETS,
                                id -> {
                                    try {
                                        return fields();
                                    } catch (Exception e) {
                                        throw new IllegalStateException(e);
                                    }
                                })
                        .apply(
                                DataEaseSpecReader.read(
                                        json, text.formatted(args), DataEaseDashboardEdit.class),
                                null,
                                null,
                                "800",
                                dashboard);
        dashboard.put("componentData", r.canvas().componentData());
        dashboard.set("canvasViewInfo", r.canvas().canvasViewInfo());
        Map<String, JsonNode> was = plain(before);
        plain(dashboard)
                .forEach(
                        (id, c) -> {
                            if (!was.containsKey(id)) return;
                            assertThat(c).isEqualTo(was.get(id));
                            assertThat(dashboard.path("canvasViewInfo").path(id))
                                    .isEqualTo(before.path("canvasViewInfo").path(id));
                        });
        rows();
        return r;
    }

    private Map<String, JsonNode> plain(JsonNode page) throws Exception {
        Map<String, JsonNode> out = new LinkedHashMap<>();
        for (JsonNode c : json.readTree(page.path("componentData").asText())) {
            if (DataEasePage.isFilter(c)) continue;
            ObjectNode o = c.deepCopy();
            o.remove(List.of("x", "y", "sizeX", "sizeY"));
            out.put(c.path("id").asText(), o);
        }
        return out;
    }

    /** The page line by line; every line must be full, level and directly under the last one. */
    private List<String> rows() throws Exception {
        DataEasePage page = DataEasePage.of(json, dashboard);
        Map<Integer, List<JsonNode>> lines = new TreeMap<>();
        for (JsonNode c : page.components())
            lines.computeIfAbsent(c.path("y").asInt(), k -> new ArrayList<>()).add(c);
        List<String> out = new ArrayList<>();
        int y = 1;
        for (Map.Entry<Integer, List<JsonNode>> line : lines.entrySet()) {
            assertThat(line.getKey()).as("第 %s 行起点，已有 %s", out.size(), out).isEqualTo(y);
            line.getValue().sort(java.util.Comparator.comparingInt(c -> c.path("x").asInt()));
            int x = 1;
            int height = line.getValue().get(0).path("sizeY").asInt();
            List<String> names = new ArrayList<>();
            for (JsonNode c : line.getValue()) {
                assertThat(c.path("x").asInt()).isEqualTo(x);
                assertThat(c.path("sizeY").asInt()).isEqualTo(height);
                x += c.path("sizeX").asInt();
                String name = DataEasePage.isTitleCard(c) ? "访问" : page.title(c);
                names.add(name + " " + c.path("sizeX").asInt());
            }
            assertThat(x).isEqualTo(73);
            y += height;
            out.add(String.join("|", names));
        }
        return out;
    }

    @Test
    void theNeighbourOfARemovedChartTakesTheRow() throws Exception {
        var r = edit("{\"remove\":[\"%s\"]}", id("渠道占比"));
        assertThat(rows()).contains("页面排行 72").hasSize(9);
        assertThat(r.notes()).anyMatch(n -> n.contains("版面已自动对齐"));
        assertThat(r.notes()).noneMatch(n -> n.contains("留空"));
    }

    private List<String> twoDatasets(String charts) throws Exception {
        var spec =
                DataEaseSpecReader.read(
                        json,
                        "{\"title\":\"访问\",\"charts\":[" + charts + "]}",
                        DataEaseDashboardSpec.class);
        var canvas =
                builder.build(
                        spec,
                        List.of(
                                new Source("900", "访问明细", fields()),
                                new Source("901", "耗时明细", fields())),
                        "800");
        dashboard.set("canvasViewInfo", canvas.canvasViewInfo());
        dashboard.put("componentData", canvas.componentData());
        return rows();
    }

    @Test
    void aSingleKeyFigureStandsWithTheChartsOfItsOwnDataset() throws Exception {
        String figure =
                "{\"dataset\":\"耗时明细\",\"section\":\"核心指标\",\"type\":\"indicator\",\"title\":\"时长\",\"measures\":[{\"field\":\"时长\"}]},";
        String visits =
                "{\"dataset\":\"访问明细\",\"section\":\"访问明细\",\"type\":\"area\",\"title\":\"每日访问\",\"dimensions\":[\"访问时间\"],\"measures\":[{\"field\":\"记录数*\"}]},"
                    + "{\"dataset\":\"访问明细\",\"section\":\"访问明细\",\"type\":\"bar\",\"title\":\"各渠道\",\"dimensions\":[\"渠道\"],\"measures\":[{\"field\":\"记录数*\"}]}";
        String times =
                ",{\"dataset\":\"耗时明细\",\"section\":\"耗时明细\",\"type\":\"bar\",\"title\":\"各页面\",\"dimensions\":[\"页面\"],\"measures\":[{\"field\":\"时长\"}]}";
        List<String> with = twoDatasets(figure + visits + times);
        assertThat(with.subList(with.indexOf("耗时明细 72"), with.size()))
                .anyMatch(r -> r.contains("时长") && r.contains("各页面"));
        assertThat(with.subList(0, with.indexOf("耗时明细 72"))).noneMatch(r -> r.contains("时长"));
        // Nothing else of its dataset: it does not pass for a number of the other one.
        List<String> without =
                twoDatasets(
                        figure + visits + "," + visits.replace("每日访问", "a").replace("各渠道", "b"));
        assertThat(without)
                .contains("核心指标 72", "访问明细 72")
                .noneMatch(r -> r.startsWith("时长 ") && r.contains("|"));
    }

    @Test
    void theLastChartOfASectionTakesItsHeadingAlong() throws Exception {
        var r = edit("{\"remove\":[\"%s\"]}", id("每日访问"));
        assertThat(rows()).hasSize(7).noneMatch(l -> l.startsWith("趋势"));
        assertThat(r.notes()).anyMatch(n -> n.contains("「趋势」"));
        assertThat(dashboard.path("canvasViewInfo").toString()).doesNotContain("\"趋势\"");
    }

    @Test
    void newChartsJoinTheirSection() throws Exception {
        var r =
                edit(
                        """
                        {"add":[{"type":"line","title":"每日时长","dimensions":["访问时间"],"measures":[{"field":"时长"}],"granularity":"day"}]}
                        """);
        // The level dates of the daily chart need the full width, so it does not make room.
        assertThat(rows()).containsSubsequence("每日访问 72", "每日时长 72").hasSize(10);
        assertThat(r.notes()).anyMatch(n -> n.contains("「趋势」"));
        assertThat(angle("每日访问")).isZero();
        assertThat(angle("每日时长")).isZero();

        edit(
                """
                {"add":[{"type":"bar","title":"渠道时长","dimensions":["渠道"],"measures":[{"field":"时长"}]},
                        {"type":"bar","title":"渠道次数","dimensions":["渠道"],"measures":[{"field":"记录数*"}]},
                        {"type":"indicator","title":"均时","measures":[{"field":"时长","agg":"avg"}]},
                        {"type":"table-info","title":"流水","dimensions":["页面","渠道"]}]}
                """);
        assertThat(rows())
                .containsExactly(
                        "访问 50|查询组件 22",
                        "核心指标 72",
                        "次数 24|时长 24|均时 24",
                        "趋势 72",
                        "每日访问 72",
                        "每日时长 72",
                        "对比与分布 72",
                        "页面排行 36|渠道占比 36",
                        "渠道时长 36|渠道次数 36",
                        "明细 72",
                        "汇总 72",
                        "流水 72");
    }

    @Test
    void aMonthlyChartSharesItsRowAndNarrowDailyDatesAreAngled() throws Exception {
        edit(
                """
                {"remove":["%s"],"add":[{"type":"bar","title":"每月访问","dimensions":["访问时间"],"measures":[{"field":"记录数*"}],"granularity":"month"}]}
                """,
                id("每日访问"));
        edit(
                """
                {"add":[{"type":"line","title":"每日时长","dimensions":["访问时间"],"measures":[{"field":"时长"}],"granularity":"day"}]}
                """);
        assertThat(rows()).contains("每月访问 36|每日时长 36");
        assertThat(angle("每日时长")).isEqualTo(-30);
        // Alone on the row again it keeps its angle: nobody asked to change it.
        edit("{\"remove\":[\"%s\"]}", id("每月访问"));
        assertThat(rows()).contains("每日时长 72");
        assertThat(angle("每日时长")).isEqualTo(-30);
    }

    private int angle(String title) {
        return dashboard
                .path("canvasViewInfo")
                .path(id(title))
                .at("/customStyle/xAxis/axisLabel/rotate")
                .asInt();
    }

    @Test
    void aReplacedChartStaysInItsSection() throws Exception {
        edit(
                """
                {"remove":["%s"],"add":[{"type":"bar","title":"每月访问","dimensions":["访问时间"],"measures":[{"field":"记录数*"}],"granularity":"month"}]}
                """,
                id("每日访问"));
        assertThat(rows()).hasSize(9).containsSubsequence("趋势 72", "每月访问 72", "对比与分布 72");
    }

    @Test
    void aSectionThatIsNotThereYetIsAdded() throws Exception {
        edit(
                """
                {"add":[{"type":"bar","title":"渠道时长","section":"渠道分析","dimensions":["渠道"],"measures":[{"field":"时长"}]},
                        {"type":"bar","title":"渠道次数","section":"渠道分析","dimensions":["渠道"],"measures":[{"field":"记录数*"}]}]}
                """);
        assertThat(rows()).hasSize(11).containsSubsequence("渠道分析 72", "渠道时长 36|渠道次数 36", "明细 72");
    }

    @Test
    void aSixthKpiCardSplitsTheRow() throws Exception {
        for (int i = 3; i <= 6; i++)
            edit(
                    "{\"add\":[{\"type\":\"indicator\",\"title\":\"指标%s\",\"measures\":[{\"field\":\"时长\"}]}]}",
                    i);
        assertThat(rows()).containsSubsequence("次数 24|时长 24|指标3 24", "指标4 24|指标5 24|指标6 24");
        edit("{\"remove\":[\"%s\"]}", id("指标5"));
        assertThat(rows()).contains("次数 14|时长 14|指标3 15|指标4 14|指标6 15").hasSize(9);
    }

    @Test
    void aHoleLeftEarlierIsFilledFirst() throws Exception {
        ArrayNode components = (ArrayNode) json.readTree(dashboard.path("componentData").asText());
        String gone = id("渠道占比");
        for (int i = components.size() - 1; i >= 0; i--)
            if (gone.equals(components.get(i).path("id").asText())) components.remove(i);
        dashboard.put("componentData", components.toString());
        edit(
                """
                {"add":[{"type":"pie-donut","title":"新占比","dimensions":["渠道"],"measures":[{"field":"时长"}],"limit":6}]}
                """);
        assertThat(rows()).contains("页面排行 36|新占比 36").hasSize(9);
    }
}
