package io.agentscope.dataagent.dataset.dataease;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.agentscope.dataagent.dataset.DatasetException;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Axis;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Measure;
import io.agentscope.dataagent.dataset.dataease.DataEaseDatasetProfile.DateField;
import io.agentscope.dataagent.dataset.dataease.DataEaseFieldRules.DateRole;
import io.agentscope.dataagent.dataset.dataease.DataEaseOutline.Item;
import io.agentscope.dataagent.dataset.dataease.DataEaseOutliner.Data;
import io.agentscope.dataagent.dataset.dataease.DataEaseOutliner.Scope;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Bounds of the value axis, marked points, lines and charts with two axes. */
class DataEaseReadingTest {
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 25);

    private final ObjectMapper json = new ObjectMapper();
    private final DataEaseCanvasBuilder builder =
            new DataEaseCanvasBuilder(
                    new ObjectMapper(), "dataease/defaults-selfreport-20261219.json");
    private Data log;
    private DataEaseOutline outline;

    /** Numbers by measure ("记录数*", "用户编号|count_distinct"), one per group. */
    private final Map<String, double[]> numbers = new HashMap<>();

    private String said = "";
    private String problem;
    private int reads;

    @BeforeEach
    void setUp() throws Exception {
        numbers.put("记录数*", new double[] {600, 1857, 80, 95, 1200});
        numbers.put("访问编号|count", new double[] {600, 1857, 80, 95, 1200});
        numbers.put("用户编号|count_distinct", new double[] {120, 340, 30, 25, 210});
        numbers.put("用户编号|count", new double[] {600, 1857, 79, 95, 1200});
        numbers.put("时长|sum", new double[] {10.5, 12.25, 9, 11, 8});
        log =
                new Data(
                        "1",
                        "访问日志",
                        json.readTree(
                                """
                                {"dimensionList":[
                                  {"id":"11","name":"访问时间","groupType":"d","deType":1,"dateStyle":"y_M_d","sort":"none"},
                                  {"id":"12","name":"部门","groupType":"d","deType":0,"sort":"none"},
                                  {"id":"13","name":"用户类型","groupType":"d","deType":0,"sort":"none"},
                                  {"id":"15","name":"访问编号","groupType":"d","deType":0,"sort":"none"},
                                  {"id":"17","name":"用户编号","groupType":"d","deType":0,"sort":"none"}],
                                 "quotaList":[
                                  {"id":"16","name":"时长","groupType":"q","deType":3,"summary":"sum","sort":"none"},
                                  {"id":"-1","name":"记录数*","groupType":"q","deType":2,"summary":"count","sort":"none"}]}
                                """),
                        new DataEaseDatasetProfile(
                                "1",
                                "访问日志",
                                true,
                                List.of(new DateField("访问时间", DateRole.BUSINESS, false)),
                                List.of(),
                                new LinkedHashMap<>(Map.of("部门", 30, "用户类型", 3))),
                        null);
        outline = outliner().blank();
        outline =
                outliner()
                        .propose(
                                outline,
                                read(
                                        """
                                        {"title":"访问","charts":[
                                         {"dataset":"访问日志","type":"line","title":"每日时长","dimensions":["访问时间"],"measures":[{"field":"时长","agg":"sum"}]},
                                         {"dataset":"访问日志","type":"bar","title":"每日访问次数","dimensions":["访问时间"],"measures":[{"field":"记录数*","label":"访问次数"}]},
                                         {"dataset":"访问日志","type":"bar","title":"部门访问前 10","dimensions":["部门"],"measures":[{"field":"访问编号","agg":"count","label":"访问次数"}],"limit":10},
                                         {"dataset":"访问日志","type":"bar-horizontal","title":"部门排行前 10","dimensions":["部门"],"measures":[{"field":"访问编号","agg":"count","label":"访问次数"}],"limit":10},
                                         {"dataset":"访问日志","type":"bar","title":"次数和人数","dimensions":["访问时间"],"measures":[{"field":"访问编号","agg":"count","label":"访问次数"},{"field":"用户编号","agg":"count_distinct","label":"使用人数"}]},
                                         {"dataset":"访问日志","type":"pie-donut","title":"类型占比","dimensions":["用户类型"],"measures":[{"field":"访问编号","agg":"count"}]},
                                         {"dataset":"访问日志","type":"indicator","title":"总次数","measures":[{"field":"访问编号","agg":"count"}]}]}
                                        """,
                                        DataEaseOutlineEdit.Proposal.class),
                                Scope.PAGE,
                                DataEaseOutline.MODEL)
                        .outline();
    }

    private <T> T read(String text, Class<T> type) {
        return DataEaseSpecReader.read(json, text, type);
    }

    private DataEaseOutliner outliner() {
        return new DataEaseOutliner(json, builder, List.of(log), TODAY).reading(this::answer, said);
    }

    /** What DataEase would answer for a chart. */
    private Map<String, Object> answer(DataEaseOutline o, String id) {
        reads++;
        if (problem != null) return Map.of("error", problem);
        Item i = o.item(id);
        List<Map<String, Object>> columns = new ArrayList<>();
        columns.add(Map.of("label", "组", "role", "dimension"));
        List<double[]> series = new ArrayList<>();
        for (Measure m : i.measures()) {
            columns.add(Map.of("label", m.field(), "role", "measure"));
            series.add(
                    numbers.get(m.field().equals("记录数*") ? m.field() : m.field() + "|" + m.agg()));
        }
        List<List<Object>> rows = new ArrayList<>();
        for (int g = 0; g < series.get(0).length; g++) {
            List<Object> row = new ArrayList<>();
            row.add("第" + (g + 1) + "组");
            for (double[] s : series) row.add(s[g]);
            rows.add(row);
        }
        return Map.of("columns", columns, "rows", rows);
    }

    private String id(String title) {
        return outline.charts().stream()
                .filter(i -> i.title().equals(title))
                .findFirst()
                .orElseThrow(
                        () ->
                                new AssertionError(
                                        title
                                                + " 不在 "
                                                + outline.charts().stream()
                                                        .map(Item::title)
                                                        .toList()))
                .id();
    }

    /** Changes one chart: {@code edit("c1", "\"extremes\":true")}. */
    private DataEaseOutliner.Result edit(String chart, String change) {
        var r =
                outliner()
                        .apply(
                                outline,
                                read(
                                        "{\"update\":[{\"id\":\"" + chart + "\"," + change + "}]}",
                                        DataEaseOutlineEdit.class),
                                Scope.PAGE);
        outline = r.outline();
        return r;
    }

    private void refuses(String chart, String change, String... reasons) {
        DataEaseOutline before = outline;
        var thrown = assertThatThrownBy(() -> edit(chart, change)).as(change);
        thrown.isInstanceOf(DatasetException.class);
        for (String reason : reasons) thrown.hasMessageContaining(reason);
        assertThat(outline).isSameAs(before);
    }

    private JsonNode view(String chart) {
        return new DataEasePreview(json, builder, Clock.system(DataEaseDashboardDesigner.ZONE))
                .page(outline, List.of(new DataEaseCanvasBuilder.Source("1", "访问日志", log.fields())))
                .path("canvasViewInfo")
                .path(chart);
    }

    private static Axis axis(int min, int max) {
        return new Axis(BigDecimal.valueOf(min), BigDecimal.valueOf(max));
    }

    // ---- bounds ----

    @Test
    void boundsAreStoredTheWayTheEditorDoes() {
        String bars = id("每日访问次数");
        var r = edit(bars, "\"axis\":{\"min\":0,\"max\":2000}");
        assertThat(r.changed()).containsExactly("「每日访问次数」：纵轴固定在 0 到 2,000");
        JsonNode v = view(bars).at("/customStyle/yAxis/axisValue");
        assertThat(v.path("auto").asBoolean()).isFalse();
        assertThat(v.path("min").asInt()).isZero();
        assertThat(v.path("max").asInt()).isEqualTo(2000);
        // Numbers along the axis: 0, 500, 1000, 1500, 2000 or 0, 400, ...
        assertThat((2000 - 0) / (v.path("splitCount").asInt() - 1)).isIn(400, 500);
        assertThat(DataEaseReading.read(view(bars)).axis()).isEqualTo(axis(0, 2000));

        // Sideways bars keep their numbers on the other axis.
        String ranking = id("部门排行前 10");
        r = edit(ranking, "\"axis\":{\"max\":3000}");
        assertThat(r.changed()).containsExactly("「部门排行前 10」：横轴固定在 0 到 3,000");
        assertThat(view(ranking).at("/customStyle/xAxis/axisValue/max").asInt()).isEqualTo(3000);
        assertThat(view(ranking).at("/customStyle/yAxis/axisValue/auto").asBoolean()).isTrue();

        r = edit(bars, "\"axis\":{}");
        assertThat(r.changed()).containsExactly("「每日访问次数」：纵轴恢复自动");
        assertThat(view(bars).at("/customStyle/yAxis/axisValue/auto").asBoolean()).isTrue();
    }

    @Test
    void boundsThatHideOrDistortNumbersAreRefusedWithWhatWouldDo() {
        String bars = id("每日访问次数");
        refuses(bars, "\"axis\":{\"min\":100,\"max\":2000}", "2 根柱子", "整个消失", "从 0 开始");
        refuses(bars, "\"axis\":{\"min\":50}", "长短就不再代表数的大小", "换成折线图");
        refuses(bars, "\"axis\":{\"min\":0,\"max\":1500}", "1,857（第2组）", "至少要设到 2,000");
        refuses(bars, "\"axis\":{\"min\":0,\"max\":0}", "小于最大值");
        refuses(id("部门排行前 10"), "\"axis\":{\"min\":100}", "2 条低于它");

        String line = id("每日时长");
        edit(line, "\"axis\":{\"min\":7,\"max\":13}");
        assertThat(outline.item(line).reading().axis()).isEqualTo(axis(7, 13));
        refuses(line, "\"axis\":{\"min\":9,\"max\":13}", "最低的是 8（第5组）", "线会断开");

        for (Item none : outline.charts())
            if (none.type().equals("indicator") || none.type().startsWith("pie"))
                refuses(none.id(), "\"axis\":{\"max\":5000}", "不能设轴的范围");
        refuses(line, "\"axisRight\":{\"max\":50}", "没有右轴");
    }

    @Test
    void negativeNumbersAndUnreadableChartsAreHandled() {
        numbers.put("记录数*", new double[] {50, -20, 30});
        String bars = id("每日访问次数");
        refuses(bars, "\"axis\":{\"min\":0,\"max\":100}", "负数", "-20（第2组）");
        edit(bars, "\"axis\":{\"max\":100}");
        assertThat(outline.item(bars).reading().axis().min().doubleValue())
                .isLessThanOrEqualTo(-20);

        problem = "数据集连不上";
        refuses(id("每日时长"), "\"axis\":{\"min\":0,\"max\":20}", "数据集连不上", "没法确认");
    }

    @Test
    void boundsThatNoLongerHoldAreGivenUpWithAWord() {
        String bars = id("部门访问前 10");
        edit(bars, "\"axis\":{\"max\":2000}");
        numbers.put("访问编号|count", new double[] {5000, 200});
        var r = edit(bars, "\"limit\":2");
        assertThat(outline.item(bars).reading().axis()).isNull();
        assertThat(r.outline().notes()).anyMatch(n -> n.contains("纵轴恢复自动") && n.contains("5,000"));

        // Another measure: the old bounds mean nothing.
        numbers.put("访问编号|count", new double[] {500, 200});
        edit(bars, "\"axis\":{\"max\":2000}");
        r = edit(bars, "\"measures\":[{\"field\":\"用户编号\",\"agg\":\"count_distinct\"}]");
        assertThat(outline.item(bars).reading().axis()).isNull();
        assertThat(r.outline().notes()).anyMatch(n -> n.contains("去掉了固定的轴范围"));
    }

    @Test
    void untouchedChartsAreNotRead() {
        edit(id("每日访问次数"), "\"title\":\"访问\"");
        edit(id("每日时长"), "\"extremes\":true");
        assertThat(reads).isZero();
    }

    // ---- numbers ----

    @Test
    void everyNumberIsWrittenWhereThereIsRoomForIt() {
        String line = id("每日时长");
        assertThat(edit(line, "\"numbers\":true").changed()).containsExactly("「每日时长」：写出每个数");
        JsonNode label = view(line).at("/customAttr/label");
        assertThat(label.path("show").asBoolean()).isTrue();
        assertThat(label.at("/seriesLabelFormatter/0/show").asBoolean()).isTrue();
        assertThat(DataEaseReading.read(view(line)).numbers()).isTrue();
        // Marking both ends as well, and back to those two only.
        edit(line, "\"extremes\":true");
        label = view(line).at("/customAttr/label/seriesLabelFormatter/0");
        assertThat(label.path("show").asBoolean()).isTrue();
        assertThat(label.path("showExtremum").asBoolean()).isTrue();
        assertThat(edit(line, "\"numbers\":false").changed()).containsExactly("「每日时长」：不写每个数");
        label = view(line).at("/customAttr/label/seriesLabelFormatter/0");
        assertThat(label.path("show").asBoolean()).isFalse();
        assertThat(label.path("showExtremum").asBoolean()).isTrue();

        // Bars lying down say their numbers instead of having a scale.
        String ranking = id("部门排行前 10");
        assertThat(DataEaseReading.read(view(ranking)).numbers()).isNull();
        edit(ranking, "\"numbers\":false");
        assertThat(view(ranking).at("/customAttr/label/show").asBoolean()).isFalse();
        assertThat(view(ranking).at("/customStyle/xAxis/axisLabel/show").asBoolean()).isTrue();
        edit(ranking, "\"numbers\":true");
        assertThat(outline.item(ranking).reading().numbers()).isNull();
        assertThat(view(ranking).at("/customStyle/xAxis/axisLabel/show").asBoolean()).isFalse();

        refuses(id("次数和人数"), "\"numbers\":true", "叠在一起看不清");
        refuses(id("类型占比"), "\"numbers\":true", "已经写出了每一类的占比");
        refuses(id("总次数（最新一天）"), "\"numbers\":true", "本来就写着数值");
    }

    /** DataEase would write an average with all its digits, in every place it turns up. */
    @Test
    void averagesAndChosenDecimalsAreWrittenTheSameEverywhere() {
        String line = id("每日时长");
        JsonNode v = view(line);
        assertThat(v.at("/yAxis/0/formatterCfg/type").asText())
                .as("a sum of fractions has as many digits as an average")
                .isEqualTo("value");
        edit(line, "\"measures\":[{\"field\":\"时长\",\"agg\":\"avg\"}]");
        v = view(line);
        for (String at :
                List.of(
                        "/yAxis/0/formatterCfg",
                        "/customAttr/tooltip/seriesTooltipFormatter/0/formatterCfg")) {
            assertThat(v.at(at).path("type").asText()).as(at).isEqualTo("value");
            assertThat(v.at(at).path("decimalCount").asInt()).as(at).isEqualTo(2);
        }
        assertThat(DataEaseReading.read(v).places()).as("nobody chose that").isNull();

        assertThat(edit(line, "\"places\":0,\"extremes\":true").changed().get(0))
                .contains("保留 0 位小数");
        v = view(line);
        assertThat(v.at("/yAxis/0/formatterCfg/decimalCount").asInt()).isZero();
        assertThat(
                        v.at("/customAttr/label/seriesLabelFormatter/0/formatterCfg/decimalCount")
                                .asInt())
                .isZero();
        assertThat(DataEaseReading.read(v).places()).isZero();
        edit(line, "\"type\":\"area\"");
        assertThat(outline.item(line).reading().places()).isZero();
        edit(line, "\"places\":-1");
        assertThat(view(line).at("/yAxis/0/formatterCfg/decimalCount").asInt()).isEqualTo(2);

        // What is counted is whole, until somebody says otherwise.
        String card = id("总次数（最新一天）");
        edit(card, "\"places\":1");
        assertThat(DataEaseReading.read(view(card)).places()).isEqualTo(1);
        refuses(card, "\"places\":9", "最多保留 4 位");
        refuses(id("类型占比"), "\"places\":1", "写的是占比");
    }

    // ---- marks ----

    @Test
    void highestAndLowestAreMarkedWithoutPrintingEveryNumber() {
        String line = id("每日时长");
        var r = edit(line, "\"extremes\":true");
        assertThat(r.changed()).containsExactly("「每日时长」：标出最高和最低");
        JsonNode label = view(line).at("/customAttr/label");
        assertThat(label.path("show").asBoolean()).isTrue();
        assertThat(label.path("seriesLabelFormatter")).hasSize(1);
        assertThat(label.at("/seriesLabelFormatter/0/showExtremum").asBoolean()).isTrue();
        assertThat(label.at("/seriesLabelFormatter/0/show").asBoolean()).isFalse();
        assertThat(DataEaseReading.read(view(line)).extremes()).isTrue();

        edit(line, "\"type\":\"area\"");
        assertThat(outline.item(line).reading().extremes()).isTrue();
        edit(line, "\"extremes\":false");
        assertThat(view(line).at("/customAttr/label/show").asBoolean()).isFalse();

        refuses(id("部门排行前 10"), "\"extremes\":true", "头尾两条就是");
        refuses(id("类型占比"), "\"extremes\":true", "没有坐标轴");
    }

    /** One switch in DataEase: who asks for the highest learns that the lowest comes with it. */
    @Test
    void whoNamesOnlyOneEndIsToldAboutTheOther() {
        String line = id("每日时长");
        said = "标出最高的那个月";
        assertThat(edit(line, "\"extremes\":true").outline().notes())
                .anyMatch(n -> n.contains("最低点也会一起标出来"));
        // It is there already, so there is nothing to tell.
        assertThat(edit(line, "\"extremes\":true,\"title\":\"时长\"").outline().notes())
                .noneMatch(n -> n.contains("一起标出来"));
        edit(line, "\"extremes\":false");
        for (String both : new String[] {"标出最高和最低点", "标一下极值", null}) {
            said = both;
            assertThat(edit(line, "\"extremes\":true").outline().notes())
                    .noneMatch(n -> n.contains("一起标出来"));
            edit(line, "\"extremes\":false");
        }
    }

    @Test
    void aSplitTakesMarksAndAveragesAway() {
        String bars = id("部门访问前 10");
        edit(bars, "\"extremes\":true,\"average\":true");
        var r = edit(bars, "\"series\":\"用户类型\"");
        assertThat(outline.item(bars).reading().extremes()).isFalse();
        assertThat(outline.item(bars).reading().average()).isEmpty();
        assertThat(r.outline().notes()).anyMatch(n -> n.contains("去掉了平均线、最高和最低点"));
        refuses(bars, "\"average\":true", "不是整体的");
    }

    // ---- averages ----

    @Test
    void anAverageSaysWhatItCovers() {
        String bars = id("部门访问前 10");
        var r = edit(bars, "\"average\":[\"访问次数\"]");
        assertThat(r.changed()).containsExactly("「部门访问前 10」：加平均线「前 10 平均」");
        JsonNode line = view(bars).at("/senior/assistLineCfg/assistLine/0");
        assertThat(view(bars).at("/senior/assistLineCfg/enable").asBoolean()).isTrue();
        assertThat(line.path("name").asText()).isEqualTo("前 10 平均");
        assertThat(line.path("field").asText()).isEqualTo("1");
        assertThat(line.path("summary").asText()).isEqualTo("avg");
        assertThat(line.path("fieldId").asText()).isEqualTo(view(bars).at("/yAxis/0/id").asText());
        // Whole numbers next to numbers in the thousands.
        assertThat(view(bars).at("/customStyle/yAxis/axisLabelFormatter/type").asText())
                .isEqualTo("value");
        assertThat(view(bars).at("/customStyle/yAxis/axisLabelFormatter/decimalCount").asInt())
                .isZero();

        r = edit(bars, "\"limit\":5");
        assertThat(r.changed().get(0)).contains("平均线改为「前 5 平均」");
        edit(bars, "\"average\":[]");
        assertThat(view(bars).at("/senior/assistLineCfg/enable").asBoolean()).isFalse();
        assertThat(view(bars).at("/customStyle/yAxis/axisLabelFormatter/type").asText())
                .isEqualTo("auto");

        String line2 = id("每日时长");
        edit(line2, "\"average\":\"时长\"");
        assertThat(view(line2).at("/senior/assistLineCfg/assistLine/0/name").asText())
                .isEqualTo("日均");
        assertThat(view(line2).at("/customStyle/yAxis/axisLabelFormatter/decimalCount").asInt())
                .isEqualTo(1);
        edit(line2, "\"granularity\":\"month\",\"dateFilter\":false");
        assertThat(view(line2).at("/senior/assistLineCfg/assistLine/0/name").asText())
                .isEqualTo("月均");

        refuses(bars, "\"average\":[\"金额\"]", "没有指标「金额」", "访问次数");
        refuses(id("部门排行前 10"), "\"average\":true", "换成柱状图");
        refuses(id("次数和人数"), "\"average\":[\"访问次数\",\"使用人数\"]", "最多 1 条");
    }

    @Test
    void rowCountsAreCountedByAnEqualFieldBecauseTheEditorDrawsNoAverageOfThem() {
        String bars = id("每日访问次数");
        var r = edit(bars, "\"average\":true");
        Measure m = outline.item(bars).measures().get(0);
        assertThat(m.field()).isEqualTo("访问编号");
        assertThat(m.agg()).isEqualTo("count");
        assertThat(m.label()).isEqualTo("访问次数");
        assertThat(r.changed()).containsExactly("「每日访问次数」：加平均线「日均」");

        // Without a field that counts the same there is no line, and the reason is given.
        setBack();
        numbers.put("访问编号|count", new double[] {600, 1857, 80, 95, 1199});
        refuses(id("每日访问次数"), "\"average\":true", "画不出“记录数”的平均线");
    }

    @Test
    void theTablesOwnKeyIsFoundBehindIdentifiersThatMayBeEmpty() {
        var fields = (com.fasterxml.jackson.databind.node.ObjectNode) log.fields().deepCopy();
        var list = fields.withArray("dimensionList");
        for (String name : List.of("看板编号", "项目编号", "操作人编号", "租户编号", "id")) {
            list.addObject()
                    .put("id", "9" + list.size())
                    .put("name", name)
                    .put("groupType", "d")
                    .put("deType", 0)
                    .put("sort", "none");
            numbers.put(name + "|count", new double[] {1, 1, 1, 1, 1});
        }
        numbers.put("访问编号|count", new double[] {1, 1, 1, 1, 1});
        // As good as the key, and still not the one to take: it is about people.
        numbers.put("操作人编号|count", numbers.get("记录数*"));
        numbers.put("id|count", numbers.get("记录数*"));
        log = new Data(log.id(), log.name(), fields, log.profile(), null);
        reads = 0;
        String bars = id("每日访问次数");
        edit(bars, "\"average\":true");
        assertThat(outline.item(bars).measures().get(0).field()).isEqualTo("id");
        // All candidates in one question, the axis in another: people wait for the answer.
        assertThat(reads).isEqualTo(2);
    }

    private void setBack() {
        try {
            setUp();
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    // ---- targets ----

    @Test
    void aTargetStandsOnlyAtANumberTheUserSaid() {
        String bars = id("每日访问次数");
        said = "加一条目标线";
        refuses(bars, "\"targets\":[{\"value\":1500}]", "用户没有提到 1,500", "目标是多少");
        refuses(bars, "\"targets\":[{\"name\":\"目标\"}]", "目标是多少");

        said = "目标一千五";
        var r = edit(bars, "\"targets\":[{\"value\":1500,\"name\":\"日目标\"}]");
        assertThat(r.changed()).containsExactly("「每日访问次数」：加目标线「日目标 1,500」");
        JsonNode line = view(bars).at("/senior/assistLineCfg/assistLine/0");
        assertThat(line.path("field").asText()).isEqualTo("0");
        assertThat(line.path("value").asText()).isEqualTo("1500");
        // It lies within the numbers, so the scale stays automatic.
        assertThat(view(bars).at("/customStyle/yAxis/axisValue/auto").asBoolean()).isTrue();

        // What is on the chart already need not be said again.
        said = "再加一条 900 的底线";
        edit(
                bars,
                "\"targets\":[{\"value\":1500,\"name\":\"日目标\"},{\"value\":900,\"name\":\"底线\"}]");
        assertThat(outline.item(bars).reading().targets()).hasSize(2);
        said = "再加 100 的";
        refuses(
                bars,
                "\"targets\":[{\"value\":1500},{\"value\":900},{\"value\":100}]",
                "最多 2 条目标线");

        // By clicking, people type the number themselves.
        said = null;
        edit(bars, "\"targets\":[{\"value\":777}]");
        edit(bars, "\"targets\":[]");
        assertThat(view(bars).at("/senior/assistLineCfg/enable").asBoolean()).isFalse();
    }

    @Test
    void theScaleMakesRoomForATargetAndGoesBackWithoutIt() {
        said = null;
        String bars = id("每日访问次数");
        var r = edit(bars, "\"targets\":[{\"value\":5000}]");
        assertThat(outline.item(bars).reading().axis()).isEqualTo(axis(0, 6000));
        assertThat(r.outline().notes()).anyMatch(n -> n.contains("纵轴放宽到 0 到 6,000"));
        edit(bars, "\"targets\":[]");
        // Nothing asked for the wider scale but the line.
        assertThat(outline.item(bars).reading().axis()).isNull();

        // Bounds people set are widened, never narrowed.
        edit(bars, "\"axis\":{\"min\":0,\"max\":2000}");
        edit(bars, "\"targets\":[{\"value\":3000}]");
        assertThat(outline.item(bars).reading().axis().max().intValue()).isGreaterThan(3000);
        edit(bars, "\"axis\":{\"min\":0,\"max\":9000}");
        assertThat(outline.item(bars).reading().axis()).isEqualTo(axis(0, 9000));
    }

    @Test
    void severalWishesAreJudgedOneByOne() {
        said = "范围 100 到 2000，标最高最低，加平均线和目标线";
        String bars = id("部门访问前 10");
        var r =
                edit(
                        bars,
                        "\"axis\":{\"min\":100,\"max\":2000},\"extremes\":true,\"average\":true,"
                                + "\"targets\":[{\"value\":1500}]");
        assertThat(r.changed()).hasSize(1);
        assertThat(r.changed().get(0)).contains("标出最高和最低", "加平均线").doesNotContain("纵轴");
        assertThat(r.refused()).hasSize(2);
        assertThat(r.refused()).anyMatch(f -> f.contains("整个消失"));
        assertThat(r.refused()).anyMatch(f -> f.contains("用户没有提到 1,500"));
        assertThat(outline.item(bars).reading().axis()).isNull();
        assertThat(outline.item(bars).reading().targets()).isEmpty();
    }

    // ---- two axes ----

    @Test
    void twoMeasuresGetAnAxisEach() {
        String both = id("次数和人数");
        var r = edit(both, "\"type\":\"chart-mix\"");
        assertThat(r.changed().get(0)).contains("柱线组合图");
        JsonNode v = view(both);
        assertThat(v.path("type").asText()).isEqualTo("chart-mix");
        assertThat(v.path("yAxis")).hasSize(1);
        assertThat(v.path("yAxisExt")).hasSize(1);
        assertThat(v.at("/yAxis/0/chartShowName").asText()).isEqualTo("访问次数");
        assertThat(v.at("/yAxisExt/0/chartShowName").asText()).isEqualTo("使用人数（右轴）");
        assertThat(v.at("/customStyle/legend/show").asBoolean()).isTrue();
        assertThat(v.at("/customAttr/basicStyle/subColors/0").asText()).isNotBlank();
        // Elsewhere it is one list of measures under their own names.
        assertThat(DataEaseReading.shape(v).measures())
                .extracting(Measure::label)
                .containsExactly("访问次数", "使用人数");

        said = "右轴 0 到 500，目标 400";
        edit(
                both,
                "\"axisRight\":{\"min\":0,\"max\":500},\"average\":[\"使用人数\"],"
                        + "\"targets\":[{\"value\":400,\"axis\":\"right\"}]");
        v = view(both);
        assertThat(v.at("/customStyle/yAxisExt/axisValue/max").asInt()).isEqualTo(500);
        assertThat(v.at("/customStyle/yAxis/axisValue/auto").asBoolean()).isTrue();
        for (JsonNode l : v.at("/senior/assistLineCfg/assistLine"))
            assertThat(l.path("yAxisType").asText()).isEqualTo("right");
        assertThat(DataEaseReading.read(v))
                .usingRecursiveComparison()
                .ignoringFields("decimals", "decimalsRight")
                .isEqualTo(outline.item(both).reading());
        refuses(both, "\"extremes\":true", "柱线组合图标不出最高和最低点");

        // Back to one axis: what belonged to the right one goes, with a word.
        r = edit(both, "\"type\":\"line\"");
        assertThat(view(both).path("yAxisExt")).isEmpty();
        assertThat(view(both).path("yAxis")).hasSize(2);
        assertThat(view(both).at("/yAxis/1/chartShowName").asText()).isEqualTo("使用人数");
        assertThat(outline.item(both).reading().axisRight()).isNull();
        assertThat(outline.item(both).reading().targets()).isEmpty();
        assertThat(r.outline().notes()).anyMatch(n -> n.contains("右轴的目标线"));
    }

    @Test
    void twoAxesNeedDatesAndExactlyTwoMeasures() {
        refuses(id("部门访问前 10"), "\"type\":\"chart-mix\"", "只能用在按时间画的图上");
        refuses(id("每日访问次数"), "\"type\":\"chart-mix\"", "正好要 2 个指标");
        refuses(
                id("次数和人数"),
                "\"type\":\"chart-mix\",\"measures\":[{\"field\":\"访问编号\",\"agg\":\"count\"},"
                        + "{\"field\":\"用户编号\",\"agg\":\"count_distinct\"},{\"field\":\"时长\"}]",
                "最多左右两个轴");
    }

    @Test
    void theTwoAnswersOfADualAxisChartBecomeOne() throws Exception {
        JsonNode data =
                json.readTree(
                        """
                        {"left":{"fields":[{"id":"1","dataeaseName":"d"},{"id":"2","dataeaseName":"m"}],
                                 "tableRow":[{"d":"2026-12-01","m":5},{"d":"2026-12-03","m":7}],
                                 "dynamicAssistLines":[{"fieldId":"2","summary":"avg","value":"6.0"}]},
                         "right":{"fields":[{"id":"1","dataeaseName":"d"},{"id":"3","dataeaseName":"m"}],
                                 "tableRow":[{"d":"2026-12-01","m":1},{"d":"2026-12-02","m":2}]}}
                        """);
        JsonNode one = DataEaseDualAxis.merged(data);
        assertThat(one.path("fields")).hasSize(3);
        assertThat(one.path("tableRow")).hasSize(3);
        assertThat(one.path("tableRow").toString())
                .isEqualTo(
                        "[{\"d\":\"2026-12-01\",\"left_m\":5,\"right_m\":1},"
                                + "{\"d\":\"2026-12-02\",\"right_m\":2},"
                                + "{\"d\":\"2026-12-03\",\"left_m\":7}]");
        assertThat(DataEaseReading.answered(data)).containsEntry("2|avg", 6.0);
    }

    // ---- what people did in the editor ----

    @Test
    void linesOfOthersAreLeftAlone() throws Exception {
        String bars = id("部门访问前 10");
        edit(bars, "\"average\":true");
        ObjectNode view = view(bars).deepCopy();
        String measure = view.at("/yAxis/0/id").asText();
        ArrayNode lines = (ArrayNode) view.at("/senior/assistLineCfg/assistLine");
        ((ObjectNode) lines.get(0)).put("color", "#123456").put("name", "我的平均");
        lines.addObject()
                .put("name", "峰值")
                .put("field", "1")
                .put("fieldId", measure)
                .put("summary", "max")
                .put("color", "#ff0000");
        lines.addObject()
                .put("name", "去年")
                .put("field", "0")
                .put("value", "900")
                .put("color", "#00ff00");
        DataEaseDashboardSpec.Reading now = DataEaseReading.read(view);
        assertThat(now.average()).containsExactly("访问次数");
        assertThat(now.targets()).extracting(t -> t.value().intValue()).containsExactly(900);

        String before = lines.toString();
        DataEaseReading.write(view, now, DataEaseTheme.LIGHT);
        JsonNode after = view.at("/senior/assistLineCfg/assistLine");
        assertThat(after).hasSize(3);
        for (JsonNode l : json.readTree(before)) {
            boolean kept = false;
            for (JsonNode a : after)
                kept |=
                        a.path("name").equals(l.path("name"))
                                && a.path("color").equals(l.path("color"));
            assertThat(kept).as(l.toString()).isTrue();
        }
        // Another look changes the platform's own colours only.
        DataEaseTheme.DARK.paintChart(view, json.createObjectNode(), DataEaseTheme.DARK.palette());
        assertThat(view.at("/senior/assistLineCfg/assistLine").toString())
                .contains("#123456", "#ff0000", "#00ff00");
    }

    @Test
    void aLineSomebodySwitchedOffIsNoLine() {
        String bars = id("部门访问前 10");
        edit(bars, "\"average\":true");
        ObjectNode view = view(bars).deepCopy();
        ((ObjectNode) view.at("/senior/assistLineCfg")).put("enable", false);
        assertThat(DataEaseReading.read(view).average()).isEmpty();
        DataEaseReading.write(view, DataEaseReading.read(view), DataEaseTheme.LIGHT);
        assertThat(view.at("/senior/assistLineCfg/assistLine")).hasSize(1);
    }

    // ---- numbers ----

    @Test
    void roundNumbersHoldWhatTheyShould() {
        assertThat(DataEaseReading.above(1857)).isEqualByComparingTo("2000");
        assertThat(DataEaseReading.above(2000)).isEqualByComparingTo("2000");
        assertThat(DataEaseReading.above(0.034)).isEqualByComparingTo("0.04");
        assertThat(DataEaseReading.above(-15)).isEqualByComparingTo("-15");
        assertThat(DataEaseReading.below(95)).isEqualByComparingTo("80");
        assertThat(DataEaseReading.below(-21)).isEqualByComparingTo("-25");
        for (int max : new int[] {100, 500, 1200, 2000, 2500, 3000, 6000, 8000, 700}) {
            int parts = DataEaseReading.parts(BigDecimal.ZERO, BigDecimal.valueOf(max));
            assertThat(parts).as("0.." + max).isBetween(3, 8);
            assertThat(max % parts).as("0.." + max + " / " + parts).isZero();
        }
    }

    @Test
    void numbersAreRecognisedHoweverTheyAreWritten() {
        Map<String, String> same = new LinkedHashMap<>();
        same.put("目标 1500", "1500");
        same.put("目标是1,500次", "1500");
        same.put("目标一千五", "1500");
        same.put("一千五百", "1500");
        same.put("目标 1.5 万", "15000");
        same.put("目标50万", "500000");
        same.put("一万二", "12000");
        same.put("一点五亿", "150000000");
        same.put("达到 80%", "80");
        same.put("达到80%", "0.8");
        same.put("三百五十", "350");
        same.put("两千零五", "2005");
        same.put("目标十", "10");
        same.put("目标二十", "20");
        same.put("12.5", "12.5");
        same.put("2k", "2000");
        same.forEach(
                (text, n) ->
                        assertThat(DataEaseSaid.says(text, new BigDecimal(n)))
                                .as(text + " 说了 " + n)
                                .isTrue());
        for (String text : List.of("加一条目标线", "目标 15000", "目标 150", "", "把第一张图加条线"))
            assertThat(DataEaseSaid.says(text, new BigDecimal("1500"))).as(text).isFalse();
        assertThat(DataEaseSaid.says("加一条目标线", BigDecimal.ONE)).isFalse();
        assertThat(DataEaseSaid.says("加两条线", new BigDecimal(2))).isFalse();
        assertThat(DataEaseSaid.says("第一张图按百分比", new BigDecimal(100))).isFalse();
    }
}
