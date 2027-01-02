package io.agentscope.dataagent.dataset.dataease;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.agentscope.dataagent.dataset.DatasetException;
import io.agentscope.dataagent.dataset.dataease.DataEaseCanvasBuilder.Source;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardService.DatasetRef;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Only what an edit names may change; what the platform cannot do is refused. */
class DataEaseCanvasEditorTest {
    private static final List<DatasetRef> DATASETS =
            List.of(new DatasetRef("900", "用户维表"), new DatasetRef("901", "访问明细"));

    private final ObjectMapper json = new ObjectMapper();
    private final List<String> fieldReads = new ArrayList<>();
    private DataEaseCanvasBuilder builder;
    private ObjectNode dashboard;

    @BeforeEach
    void aPageThatPeopleHaveChangedByHand() throws Exception {
        builder =
                new DataEaseCanvasBuilder(json, "dataease/defaults-selfreport-20261219.json")
                        .withClock(
                                Clock.fixed(Instant.parse("2026-12-24T03:00:00Z"), ZoneOffset.UTC));
        DataEaseCanvasBuilder.Canvas canvas =
                builder.build(
                        DataEaseSpecReader.read(
                                json,
                                """
                                {"title":"用户构成","dateFilter":{"fields":{"用户维表":"创建时间","访问明细":"访问时间"},"recent":30},"charts":[
                                 {"dataset":"用户维表","type":"indicator","title":"用户总数（累计）","measures":[{"field":"用户ID_copy","agg":"count_distinct"}],"dateFilter":false},
                                 {"dataset":"用户维表","type":"bar-horizontal","title":"部门 Top 10","dimensions":["部门"],"measures":[{"field":"记录数*","agg":"count","label":"人数"}],"limit":10,"section":"组织"},
                                 {"dataset":"用户维表","type":"pie-donut","title":"用户类型占比","dimensions":["用户类型"],"measures":[{"field":"记录数*","agg":"count"}],"limit":6,"dateFilter":false,"section":"组织"},
                                 {"dataset":"访问明细","type":"area","title":"每日访问","dimensions":["访问时间"],"measures":[{"field":"记录数*","agg":"count"}],"granularity":"day","section":"访问"}]}
                                """,
                                DataEaseDashboardSpec.class),
                        List.of(
                                new Source("900", "用户维表", fields("900")),
                                new Source("901", "访问明细", fields("901"))),
                        "800");
        dashboard = json.createObjectNode();
        dashboard.put("name", "用户构成");
        dashboard.put("canvasStyleData", "{\"custom\":true}");
        dashboard.set("canvasViewInfo", canvas.canvasViewInfo());
        ArrayNode components = (ArrayNode) json.readTree(canvas.componentData());
        // By hand: a chart moved and restyled, a note added, a chart put into a tab.
        ObjectNode top = component(components, "部门 Top 10");
        top.put("x", 30).put("y", 40).put("sizeX", 43).put("sizeY", 15);
        ObjectNode view = (ObjectNode) dashboard.at("/canvasViewInfo/" + id("部门 Top 10"));
        ((ObjectNode) view.at("/customAttr/basicStyle")).put("columnWidthRatio", 33);
        ((ObjectNode) view.at("/customStyle/text")).put("color", "#FF0000");
        components
                .addObject()
                .put("id", "note")
                .put("component", "UserView")
                .put("innerType", "rich-text")
                .put("name", "富文本")
                .put("x", 1)
                .put("y", 60)
                .put("sizeX", 72)
                .put("sizeY", 3)
                .putObject("propValue")
                .put("textValue", "<p>口径说明：不含已注销用户</p>");
        ObjectNode tabs = components.addObject();
        tabs.put("id", "tabs").put("component", "DeTabs").put("name", "选项卡");
        tabs.put("x", 1).put("y", 63).put("sizeX", 72).put("sizeY", 14);
        ObjectNode inner = top.deepCopy();
        inner.put("id", "inner").put("name", "内嵌图");
        tabs.putArray("propValue")
                .addObject()
                .put("title", "页一")
                .putArray("componentData")
                .add(inner);
        ObjectNode innerView = view.deepCopy();
        innerView.put("id", "inner").put("title", "内嵌图");
        ((ObjectNode) dashboard.path("canvasViewInfo")).set("inner", innerView);
        dashboard.put("componentData", components.toString());
    }

    private JsonNode fields(String dataset) {
        fieldReads.add(dataset);
        try {
            return json.readTree(
                    "900".equals(dataset)
                            ? """
                            {"dimensionList":[
                              {"id":"1","name":"部门","groupType":"d","deType":0,"summary":"count","sort":"none"},
                              {"id":"2","name":"用户类型","groupType":"d","deType":0,"summary":"count","sort":"none"},
                              {"id":"3","name":"创建时间","groupType":"d","deType":1,"summary":"count","sort":"none","dateStyle":"y_M_d"},
                              {"id":"4","name":"注销时间","groupType":"d","deType":1,"summary":"count","sort":"none","dateStyle":"y_M_d"}],
                             "quotaList":[
                              {"id":"5","name":"用户ID_copy","groupType":"q","deType":0,"summary":"count_distinct","sort":"none"},
                              {"id":"6","name":"积分","groupType":"q","deType":2,"summary":"sum","sort":"none"},
                              {"id":"-1","name":"记录数*","groupType":"q","deType":2,"summary":"count","sort":"none"}]}
                            """
                            : """
                            {"dimensionList":[
                              {"id":"11","name":"访问时间","groupType":"d","deType":1,"summary":"count","sort":"none","dateStyle":"y_M_d"},
                              {"id":"12","name":"页面","groupType":"d","deType":0,"summary":"count","sort":"none"}],
                             "quotaList":[{"id":"-1","name":"记录数*","groupType":"q","deType":2,"summary":"count","sort":"none"}]}
                            """);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static ObjectNode component(JsonNode components, String name) {
        for (JsonNode c : components)
            if (name.equals(c.path("name").asText())) return (ObjectNode) c;
        throw new AssertionError("没有组件 " + name);
    }

    private String id(String title) {
        for (JsonNode v : dashboard.path("canvasViewInfo"))
            if (title.equals(v.path("title").asText())) return v.path("id").asText();
        throw new AssertionError("没有图表 " + title);
    }

    private DataEaseCanvasEditor.Result edit(String text, Object... args) {
        fieldReads.clear();
        return new DataEaseCanvasEditor(json, builder, DATASETS, this::fields)
                .apply(
                        DataEaseSpecReader.read(
                                json, text.formatted(args), DataEaseDashboardEdit.class),
                        null,
                        null,
                        "800",
                        dashboard);
    }

    private void refuses(String message, String text, Object... args) {
        JsonNode before = dashboard.deepCopy();
        assertThatThrownBy(() -> edit(text, args))
                .isInstanceOf(DatasetException.class)
                .hasMessageContaining(message);
        assertThat(dashboard).isEqualTo(before);
    }

    /** Component id → component and view, for comparing two versions of the page. */
    private Map<String, List<JsonNode>> parts(String components, JsonNode views) {
        DataEasePage page =
                DataEasePage.of(
                        json,
                        json.createObjectNode()
                                .put("componentData", components)
                                .set("canvasViewInfo", views));
        Map<String, List<JsonNode>> out = new LinkedHashMap<>();
        page.placed()
                .forEach(
                        (id, p) -> {
                            // A container is compared without its content, which has its own entry.
                            ObjectNode c = p.component().deepCopy();
                            if (DataEasePage.isContainer(c)) c.remove("propValue");
                            out.put(id, List.of(c, views.path(id)));
                        });
        return out;
    }

    /** Ids whose component or view differs, additions and removals included. */
    private List<String> touched(DataEaseCanvasEditor.Result r) {
        var before =
                parts(dashboard.path("componentData").asText(), dashboard.path("canvasViewInfo"));
        var after = parts(r.canvas().componentData(), r.canvas().canvasViewInfo());
        List<String> out = new ArrayList<>();
        before.forEach(
                (id, part) -> {
                    if (!part.equals(after.get(id))) out.add(id);
                });
        after.keySet().stream().filter(id -> !before.containsKey(id)).forEach(out::add);
        return out;
    }

    private JsonNode view(DataEaseCanvasEditor.Result r, String id) {
        return r.canvas().canvasViewInfo().path(id);
    }

    private ObjectNode filter(DataEaseCanvasEditor.Result r) throws Exception {
        return component(json.readTree(r.canvas().componentData()), "查询组件");
    }

    private String filterId() throws Exception {
        return component(json.readTree(dashboard.path("componentData").asText()), "查询组件")
                .path("id")
                .asText();
    }

    @Test
    void topFiveTouchesOnlyThatChart() throws Exception {
        String top = id("部门 Top 10");
        var r = edit("{\"update\":[{\"id\":\"%s\",\"title\":\"部门 Top 5\",\"limit\":5}]}", top);

        assertThat(touched(r)).containsExactly(top);
        assertThat(view(r, top).path("resultCount").asInt()).isEqualTo(5);
        assertThat(view(r, top).at("/yAxis/0/sort").asText()).isEqualTo("desc");
        assertThat(view(r, top).at("/customAttr/basicStyle/columnWidthRatio").asInt())
                .isEqualTo(33);
        assertThat(r.changed()).containsExactly("「部门 Top 10」：只显示前 5、标题改为「部门 Top 5」");
        // The all-time total stays out of the date filter: 2023 must not become 722.
        assertThat(filter(r).at("/propValue/0/checkedFieldsMap/" + id("用户总数（累计）")).asText())
                .isEmpty();
        assertThat(r.canvas().canvasStyleData()).isEqualTo("{\"custom\":true}");
        assertThat(fieldReads).as("no dataset is read for this").isEmpty();
    }

    @Test
    void anOrderIsWrittenAndTakenBackOnThatChartOnly() throws Exception {
        String top = id("部门 Top 10");
        var r =
                edit(
                        "{\"update\":[{\"id\":\"%s\",\"limit\":0,\"sort\":{\"field\":\"部门\",\"order\":\"sequence\",\"values\":[\"甲\",\"乙\"]}}]}",
                        top);
        assertThat(touched(r)).containsExactly(top);
        assertThat(view(r, top).at("/xAxis/0/sort").asText()).isEqualTo("custom_sort");
        assertThat(view(r, top).at("/xAxis/0/customSort").toString()).isEqualTo("[\"甲\",\"乙\"]");
        assertThat(view(r, top).at("/yAxis/0/sort").asText()).isEqualTo("none");

        ((ObjectNode) dashboard.path("canvasViewInfo")).set(top, view(r, top).deepCopy());
        r =
                edit(
                        "{\"update\":[{\"id\":\"%s\",\"sort\":{\"field\":\"人数\",\"order\":\"asc\"}}]}",
                        top);
        assertThat(view(r, top).at("/xAxis/0/sort").asText()).isEqualTo("none");
        assertThat(view(r, top).at("/xAxis/0/customSort")).isEmpty();
        assertThat(view(r, top).at("/yAxis/0/sort").asText()).isEqualTo("asc");
    }

    @Test
    void anotherTypeKeepsPlaceIdAndWhatPeopleRestyled() {
        String top = id("部门 Top 10");
        var r =
                edit(
                        "{\"update\":[{\"id\":\"%s\",\"type\":\"pie-donut\",\"dimensions\":[\"用户类型\"]}]}",
                        top);

        assertThat(touched(r)).containsExactly(top);
        JsonNode v = view(r, top);
        assertThat(v.path("type").asText()).isEqualTo("pie-donut");
        assertThat(v.at("/xAxis/0/name").asText()).isEqualTo("用户类型");
        assertThat(v.at("/yAxis/0/chartShowName").asText()).isEqualTo("人数");
        assertThat(v.at("/customStyle/text/color").asText()).isEqualTo("#FF0000");
        assertThat(v.at("/customAttr/label/position").asText()).isEqualTo("outer");
        assertThat(v.at("/customStyle/legend/show").asBoolean()).isFalse();
        JsonNode c = parts(r.canvas().componentData(), r.canvas().canvasViewInfo()).get(top).get(0);
        assertThat(c.path("innerType").asText()).isEqualTo("pie-donut");
        assertThat(c.path("x").asInt()).isEqualTo(30);
        assertThat(c.path("sizeY").asInt()).isEqualTo(15);
    }

    @Test
    void changedMeasuresKeepTheSettingsOfThoseThatStay() {
        String top = id("部门 Top 10");
        ObjectNode kept = (ObjectNode) dashboard.at("/canvasViewInfo/" + top + "/yAxis/0");
        ((ObjectNode) kept.path("formatterCfg")).put("thousandSeparator", false);
        kept.put("chartShowName", "人数（手改）");
        var r =
                edit(
                        "{\"update\":[{\"id\":\"%s\",\"measures\":[{\"field\":\"记录数*\"},{\"field\":\"积分\",\"agg\":\"avg\"}],\"sort\":{\"field\":\"积分\"}}]}",
                        top);
        JsonNode y = view(r, top).path("yAxis");
        assertThat(y).hasSize(2);
        assertThat(y.get(0).at("/formatterCfg/thousandSeparator").asBoolean()).isFalse();
        assertThat(y.get(0).path("chartShowName").asText()).isEqualTo("人数（手改）");
        assertThat(y.get(0).path("sort").asText()).isEqualTo("none");
        assertThat(y.get(1).path("summary").asText()).isEqualTo("avg");
        assertThat(y.get(1).path("sort").asText()).isEqualTo("desc");
        assertThat(touched(r)).containsExactly(top);
    }

    @Test
    void aNewChartGoesUnderThePageAndJoinsTheDateFilterOnly() throws Exception {
        var r =
                edit(
                        "{\"add\":[{\"dataset\":\"访问明细\",\"type\":\"bar\",\"title\":\"页面排行\",\"dimensions\":[\"页面\"],\"measures\":[{\"field\":\"记录数*\"}],\"limit\":8}]}");
        String added = r.canvas().chartIds().get(0);
        assertThat(touched(r)).containsExactlyInAnyOrder(filterId(), added);
        JsonNode c =
                parts(r.canvas().componentData(), r.canvas().canvasViewInfo()).get(added).get(0);
        assertThat(c.path("y").asInt()).isEqualTo(77);
        assertThat(c.path("sizeX").asInt()).isEqualTo(72);
        // Linked through the field its dataset's other chart uses, like the editor would.
        assertThat(filter(r).at("/propValue/0/checkedFieldsMap/" + added).asText()).isEqualTo("11");
        assertThat(filter(r).at("/propValue/0/checkedFields").toString()).contains(added);
        assertThat(fieldReads).containsExactly("901");
        assertThat(r.added()).containsExactly("页面排行");
    }

    @Test
    void removingAChartLeavesTheRestInPlace() throws Exception {
        String gone = id("每日访问");
        var r = edit("{\"remove\":[\"%s\"]}", gone);
        assertThat(touched(r)).containsExactlyInAnyOrder(gone, filterId());
        assertThat(view(r, gone).isMissingNode()).isTrue();
        assertThat(filter(r).toString()).doesNotContain(gone);
        assertThat(r.removed()).containsExactly("每日访问");
        assertThat(r.notes()).anyMatch(n -> n.contains("原位置留空"));
    }

    @Test
    void chartsInsideTabsAndTextsAreReachableById() {
        assertThat(touched(edit("{\"update\":[{\"id\":\"inner\",\"limit\":3}]}")))
                .containsExactly("inner");
        // What lies under a removed row moves up to close the gap.
        assertThat(touched(edit("{\"remove\":[\"note\"]}"))).containsExactly("note", "tabs");
        refuses("标签页", "{\"remove\":[\"tabs\"]}");
        refuses("不是图表", "{\"update\":[{\"id\":\"note\",\"title\":\"x\"}]}");
    }

    @Test
    void theDateFilterCanBeSwitchedPerChartAndItsDefaultPeriodChanged() throws Exception {
        String top = id("部门 Top 10");
        String total = id("用户总数（累计）");
        var off = edit("{\"update\":[{\"id\":\"%s\",\"dateFilter\":false}]}", top);
        assertThat(touched(off)).containsExactly(filterId());
        assertThat(filter(off).at("/propValue/0/checkedFields").toString()).doesNotContain(top);

        var on =
                edit(
                        "{\"update\":[{\"id\":\"%s\",\"dateFilter\":true,\"dateField\":\"注销时间\"}]}",
                        total);
        assertThat(filter(on).at("/propValue/0/checkedFieldsMap/" + total).asText()).isEqualTo("4");
        assertThat(
                        filter(on)
                                .at("/propValue/0/treeCheckedList/0/checkedFieldsMap/" + total)
                                .asText())
                .isEqualTo("4");

        var period = edit("{\"dateFilter\":{\"recent\":7}}");
        JsonNode cond = filter(period).at("/propValue/0");
        assertThat(cond.path("timeNum").asInt()).isEqualTo(7);
        assertThat(cond.path("timeNumRange").asInt()).isEqualTo(1);
        assertThat(cond.path("checkedFieldsMap"))
                .isEqualTo(
                        component(json.readTree(dashboard.path("componentData").asText()), "查询组件")
                                .at("/propValue/0/checkedFieldsMap"));
        assertThat(period.changed()).containsExactly("默认时间范围：近 30 天（截至昨天） → 近 7 天（截至昨天）");
        assertThat(period.canvas().componentData())
                .contains("默认统计周期：近 7 天（截至昨天），可在右侧调整")
                .doesNotContain("近 30 天");
    }

    @Test
    void theTitleChangesInPlaceAndTwoChartsCanTradePlaces() throws Exception {
        var r = edit("{\"title\":\"平台用户\",\"subtitle\":\"来源：用户维表\"}");
        JsonNode card = component(json.readTree(r.canvas().componentData()), "标题");
        assertThat(touched(r)).containsExactly(card.path("id").asText());
        assertThat(DataEasePage.text(card)).isEqualTo("平台用户 来源：用户维表");
        assertThat(r.title()).isEqualTo("平台用户");

        String a = id("部门 Top 10");
        String b = id("用户类型占比");
        var swapped = edit("{\"swap\":[[\"%s\",\"%s\"]]}", a, b);
        assertThat(touched(swapped)).containsExactlyInAnyOrder(a, b);
        var after = parts(swapped.canvas().componentData(), swapped.canvas().canvasViewInfo());
        assertThat(after.get(b).get(0).path("x").asInt()).isEqualTo(30);
        assertThat(after.get(b).get(0).path("sizeX").asInt()).isEqualTo(43);
    }

    @Test
    void whatThePlatformCannotDoIsRefusedNotIgnored() {
        String top = id("部门 Top 10");
        refuses(
                "写在图的 filter 里",
                "{\"update\":[{\"id\":\"%s\",\"filters\":[{\"field\":\"用户类型\",\"value\":\"外协\"}]}]}",
                top);
        refuses(
                "条件要写成",
                "{\"add\":[{\"dataset\":\"用户维表\",\"type\":\"indicator\",\"title\":\"外协用户数\",\"measures\":[{\"field\":\"记录数*\"}],\"filter\":\"用户类型=外协\"}]}");
        refuses("环比、同比写在指标里", "{\"update\":[{\"id\":\"%s\",\"compare\":\"mom\"}]}", top);
        refuses("图上显示的是原值", "{\"update\":[{\"id\":\"%s\",\"title\":\"人数环比\"}]}", top);
        refuses(
                "图上显示的是原值",
                "{\"add\":[{\"dataset\":\"用户维表\",\"type\":\"indicator\",\"title\":\"人数\",\"measures\":[{\"field\":\"记录数*\",\"label\":\"同比\"}]}]}");
        refuses("不能单独改位置", "{\"update\":[{\"id\":\"%s\",\"width\":72}]}", top);
        refuses("字体、图例和数字格式不由对话修改", "{\"update\":[{\"id\":\"%s\",\"fontSize\":20}]}", top);
        refuses("没有「五彩」这种颜色", "{\"update\":[{\"id\":\"%s\",\"color\":\"五彩\"}]}", top);
        refuses("不是平台支持的设置", "{\"update\":[{\"id\":\"%s\",\"foo\":1}]}", top);
        refuses(
                "不支持按“hour”分组",
                "{\"update\":[{\"id\":\"%s\",\"granularity\":\"hour\"}]}",
                id("每日访问"));
        refuses("没有日期维度", "{\"update\":[{\"id\":\"%s\",\"granularity\":\"month\"}]}", top);
        refuses("需要且只能有 1 个日期维度", "{\"update\":[{\"id\":\"%s\",\"type\":\"chart-mix\"}]}", top);
        refuses("不支持的图表类型", "{\"update\":[{\"id\":\"%s\",\"type\":\"radar\"}]}", top);
        refuses("只能有 1 个指标，不能有维度", "{\"update\":[{\"id\":\"%s\",\"type\":\"indicator\"}]}", top);
        refuses("没有字段", "{\"update\":[{\"id\":\"%s\",\"dimensions\":[\"岗位\"]}]}", top);
        refuses("不能直接换数据集", "{\"update\":[{\"id\":\"%s\",\"dataset\":\"访问明细\",\"limit\":3}]}", top);
        refuses("没有写要改什么", "{\"update\":[{\"id\":\"%s\"}]}", top);
        refuses("不在当前仪表盘中", "{\"remove\":[\"404\"]}");
        refuses("没有任何改动", "{}");
        refuses("没有任何改动", "{\"update\":[{\"id\":\"%s\",\"limit\":10}]}", top);
        refuses(
                "出现了两次",
                "{\"remove\":[\"%s\"],\"update\":[{\"id\":\"%s\",\"limit\":3}]}",
                top,
                top);
        refuses("不是合法 JSON", "{\"update\":");
    }

    @Test
    void withADatasetPickedOnlyItsChartsMayChange() {
        for (String text :
                List.of(
                        "{\"update\":[{\"id\":\"%s\",\"limit\":3}]}".formatted(id("部门 Top 10")),
                        "{\"remove\":[\"%s\"]}".formatted(id("部门 Top 10")),
                        "{\"add\":[{\"dataset\":\"用户维表\",\"type\":\"indicator\",\"title\":\"人数\",\"measures\":[{\"field\":\"记录数*\"}]}]}",
                        "{\"title\":\"新名\"}"))
            assertThatThrownBy(() -> within("901", text))
                    .as(text)
                    .isInstanceOf(DatasetException.class);
        assertThat(
                        touched(
                                within(
                                        "901",
                                        "{\"update\":[{\"id\":\"%s\",\"title\":\"每天访问\"}]}"
                                                .formatted(id("每日访问")))))
                .containsExactly(id("每日访问"));
    }

    private DataEaseCanvasEditor.Result within(String dataset, String text) {
        return new DataEaseCanvasEditor(json, builder, DATASETS, this::fields)
                .apply(
                        DataEaseSpecReader.read(json, text, DataEaseDashboardEdit.class),
                        null,
                        dataset,
                        "800",
                        dashboard);
    }

    /** A chart nobody filtered comes back from DataEase with an empty shell, not without one. */
    @Test
    void onlyAFilterWithConditionsCountsAsOne() throws Exception {
        for (String none :
                List.of(
                        "{}",
                        "{\"customFilter\":{}}",
                        "{\"customFilter\":[]}",
                        "{\"customFilter\":{\"logic\":null,\"items\":null}}",
                        "{\"customFilter\":{\"logic\":\"or\",\"items\":[]}}"))
            assertThat(DataEaseChartFilter.filtered(json.readTree(none))).as(none).isFalse();
        assertThat(
                        DataEaseChartFilter.filtered(
                                json.readTree(
                                        "{\"customFilter\":{\"logic\":\"or\",\"items\":[{\"type\":\"item\",\"fieldId\":\"12\"}]}}")))
                .isTrue();
    }

    @Test
    void aTurnLimitedToAChartNeedsNoDataset() {
        assertThat(new DataEaseTurn("c", "1333635684577185792", "900").datasetId()).isNull();
        assertThat(new DataEaseTurn("c", " ", "900")).isEqualTo(new DataEaseTurn("c", null, "900"));
        assertThat(new DataEaseTurn("c")).isEqualTo(new DataEaseTurn("c", null, null));
    }
}
