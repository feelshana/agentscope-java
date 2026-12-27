package io.agentscope.dataagent.dataset.dataease;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.agentscope.dataagent.dataset.DatasetException;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardService.DatasetRef;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Filter;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Measure;
import io.agentscope.dataagent.dataset.dataease.DataEaseDatasetProfile.DateField;
import io.agentscope.dataagent.dataset.dataease.DataEaseFieldRules.DateRole;
import io.agentscope.dataagent.dataset.dataease.DataEaseOutline.Item;
import io.agentscope.dataagent.dataset.dataease.DataEaseOutliner.Data;
import io.agentscope.dataagent.dataset.dataease.DataEaseOutliner.Scope;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Conditions, splits and comparisons of one chart, in the outline and on the dashboard. */
class DataEaseChartOptionsTest {
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 25);

    private final ObjectMapper json = new ObjectMapper();
    private final DataEaseCanvasBuilder builder =
            new DataEaseCanvasBuilder(
                    new ObjectMapper(), "dataease/defaults-selfreport-20261219.json");
    private Data log;
    private Data bills;
    private DataEaseOutline outline;

    /** What was asked for the largest groups, with the conditions that applied. */
    private final List<Map.Entry<String, List<Filter>>> ranked = new java.util.ArrayList<>();

    private final Map<String, List<String>> values =
            Map.of(
                    "用户类型", List.of("自有", "外协人员", "实习"),
                    "部门", List.of("市场部", "市场一部", "技术部", "财务部"),
                    "姓名", List.of("张三", "李四"),
                    "页面",
                            java.util.stream.IntStream.rangeClosed(1, 40)
                                    .mapToObj(n -> "页面" + n)
                                    .toList());

    @BeforeEach
    void setUp() throws Exception {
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
                                  {"id":"14","name":"姓名","groupType":"d","deType":0,"sort":"none"},
                                  {"id":"15","name":"页面","groupType":"d","deType":0,"sort":"none"}],
                                 "quotaList":[
                                  {"id":"16","name":"时长","groupType":"q","deType":2,"summary":"sum","sort":"none"},
                                  {"id":"-1","name":"记录数*","groupType":"q","deType":2,"summary":"count","sort":"none"}]}
                                """),
                        new DataEaseDatasetProfile(
                                "1",
                                "访问日志",
                                true,
                                List.of(new DateField("访问时间", DateRole.BUSINESS, false)),
                                List.of(),
                                categories("部门", 4, "用户类型", 3, "页面", 21)),
                        new DataEaseFilterRules.Values() {
                            @Override
                            public List<String> of(String field) {
                                return values.get(field);
                            }

                            @Override
                            public List<String> like(String field, String text) {
                                return values.getOrDefault(field, List.of()).stream()
                                        .filter(v -> v.contains(text))
                                        .toList();
                            }

                            @Override
                            public List<String> top(
                                    String field, Measure by, List<Filter> filter, int count) {
                                ranked.add(Map.entry(field, filter));
                                return values.containsKey(field)
                                        ? values.get(field).stream().limit(count).toList()
                                        : null;
                            }
                        });
        bills =
                new Data(
                        "2",
                        "收入汇总",
                        json.readTree(
                                """
                                {"dimensionList":[
                                  {"id":"21","name":"账期","groupType":"d","deType":1,"dateStyle":"y_M_d","sort":"none"}],
                                 "quotaList":[
                                  {"id":"22","name":"收入","groupType":"q","deType":3,"summary":"sum","sort":"none"},
                                  {"id":"-1","name":"记录数*","groupType":"q","deType":2,"summary":"count","sort":"none"}]}
                                """),
                        new DataEaseDatasetProfile(
                                "2",
                                "收入汇总",
                                true,
                                List.of(new DateField("账期", DateRole.BUSINESS, true)),
                                List.of(),
                                Map.of()));
        outline = outliner().blank();
        outline =
                outliner()
                        .reading(null, "访问次数用指标卡")
                        .propose(
                                outline,
                                read(
                                        """
                                        {"title":"访问","charts":[
                                         {"dataset":"访问日志","type":"indicator","title":"访问次数","measures":[{"field":"记录数*"}]},
                                         {"dataset":"访问日志","type":"line","title":"每日访问次数","dimensions":["访问时间"],"measures":[{"field":"记录数*","label":"访问次数"}]},
                                         {"dataset":"访问日志","type":"bar","title":"各部门访问次数","dimensions":["部门"],"measures":[{"field":"记录数*","label":"访问次数"}],"limit":0},
                                         {"dataset":"访问日志","type":"bar-horizontal","title":"热门页面前 10","dimensions":["页面"],"measures":[{"field":"记录数*"}],"limit":10}]}
                                        """,
                                        DataEaseOutlineEdit.Proposal.class),
                                Scope.PAGE,
                                DataEaseOutline.MODEL)
                        .outline();
        assertThat(outline.notes()).isEmpty();
    }

    private static Map<String, Integer> categories(Object... pairs) {
        Map<String, Integer> out = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2)
            out.put((String) pairs[i], (Integer) pairs[i + 1]);
        return out;
    }

    private <T> T read(String text, Class<T> type) {
        return DataEaseSpecReader.read(json, text, type);
    }

    private DataEaseOutliner outliner() {
        return new DataEaseOutliner(json, builder, List.of(log, bills), TODAY);
    }

    private Item chart(String title) {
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
                                                        .toList()));
    }

    private String id(String title) {
        return chart(title).id();
    }

    private DataEaseOutliner.Result edit(String text, Object... args) {
        var r =
                outliner()
                        .apply(
                                outline,
                                read(text.formatted(args), DataEaseOutlineEdit.class),
                                Scope.PAGE);
        outline = r.outline();
        return r;
    }

    /** What the assistant may not do, while people clicking are only told. */
    private void refusesTheAssistant(String message, String text, Object... args) {
        assertThatThrownBy(
                        () ->
                                outliner()
                                        .reading(null, "只看一部分")
                                        .apply(
                                                outline,
                                                read(
                                                        text.formatted(args),
                                                        DataEaseOutlineEdit.class),
                                                Scope.PAGE))
                .as(text)
                .isInstanceOf(DatasetException.class)
                .hasMessageContaining(message)
                .hasMessageNotContaining("李四");
    }

    private void refuses(String message, String text, Object... args) {
        DataEaseOutline before = outline;
        assertThatThrownBy(() -> edit(text, args))
                .as(text)
                .isInstanceOf(DatasetException.class)
                .hasMessageContaining(message);
        assertThat(outline).isSameAs(before);
    }

    /** The outline as the page it becomes, the way both the preview and the dashboard draw it. */
    private JsonNode view(String title) {
        return page().path("canvasViewInfo").elements().hasNext()
                ? find(page().path("canvasViewInfo"), title)
                : null;
    }

    private static JsonNode find(JsonNode views, String title) {
        for (JsonNode v : views) if (title.equals(v.path("title").asText())) return v;
        throw new AssertionError("没有图表 " + title);
    }

    private JsonNode page() {
        return new DataEasePreview(
                        json, builder, java.time.Clock.system(DataEaseDashboardDesigner.ZONE))
                .page(
                        outline,
                        List.of(
                                new DataEaseCanvasBuilder.Source("1", "访问日志", log.fields()),
                                new DataEaseCanvasBuilder.Source("2", "收入汇总", bills.fields())));
    }

    private static List<String> conditions(JsonNode view) {
        List<String> out = new java.util.ArrayList<>();
        for (JsonNode i : view.path("customFilter").path("items"))
            out.add(
                    i.path("fieldId").asText()
                            + " "
                            + ("enum".equals(i.path("filterType").asText())
                                    ? i.path("enumValue")
                                    : i.path("term").asText()
                                            + " "
                                            + i.path("value").asText()
                                            + i.path("dynamicTimeSetting")
                                                    .path("relativeToCurrent")
                                                    .asText("")));
        return out;
    }

    // ---- conditions ----

    @Test
    void aConditionUsesTheValueInTheDataAndShowsInTheTitle() {
        String card = id("访问次数");
        var r =
                edit(
                        "{\"update\":[{\"id\":\"%s\",\"filter\":[{\"field\":\"用户类型\",\"values\":[\"外协\"]}]}]}",
                        card);
        Item now = outline.item(card);
        assertThat(now.filter()).containsExactly(new Filter("用户类型", "in", List.of("外协人员")));
        assertThat(now.title()).isEqualTo("访问次数（外协人员）");
        assertThat(r.outline().notes()).anyMatch(n -> n.contains("按「外协人员」筛选"));
        assertThat(conditions(view(now.title()))).containsExactly("13 [\"外协人员\"]");
        assertThat(now.dateFilter()).isTrue();

        // Another value takes the old one's place, and taking it off restores the title.
        edit(
                "{\"update\":[{\"id\":\"%s\",\"filter\":[{\"field\":\"用户类型\",\"values\":[\"自有\",\"实习\"]}]}]}",
                card);
        assertThat(outline.item(card).title()).isEqualTo("访问次数（自有、实习）");
        edit("{\"update\":[{\"id\":\"%s\",\"filter\":[]}]}", card);
        assertThat(outline.item(card).title()).isEqualTo("访问次数");
        assertThat(DataEaseChartFilter.filtered(view("访问次数"))).isFalse();
    }

    @Test
    void aConditionThatWouldLeaveTheChartEmptyIsRefusedWithWhatThereIs() {
        String bars = id("各部门访问次数");
        refusesTheAssistant(
                "没有「兼职」，近期有的是：自有、外协人员、实习",
                "{\"update\":[{\"id\":\"%s\",\"filter\":[{\"field\":\"用户类型\",\"values\":[\"兼职\"]}]}]}",
                bars);
        // Two departments could be meant.
        refusesTheAssistant(
                "没有「市场」",
                "{\"update\":[{\"id\":\"%s\",\"filter\":[{\"field\":\"部门\",\"values\":[\"市场\"]}]}]}",
                bars);
        refuses(
                "不能按统计结果筛",
                "{\"update\":[{\"id\":\"%s\",\"filter\":[{\"field\":\"记录数*\",\"op\":\"gt\",\"values\":[\"5\"]}]}]}",
                bars);
        refuses(
                "不能比较大小",
                "{\"update\":[{\"id\":\"%s\",\"filter\":[{\"field\":\"部门\",\"op\":\"gt\",\"values\":[\"5\"]}]}]}",
                bars);
        edit(
                "{\"update\":[{\"id\":\"%s\",\"filter\":[{\"field\":\"时长\",\"op\":\">\",\"values\":[\"5\"]}]}]}",
                bars);
        assertThat(conditions(view(outline.item(bars).title()))).containsExactly("16 gt 5");
    }

    @Test
    void peopleAreNeitherListedNorGuessed() {
        String card = id("访问次数");
        refusesTheAssistant(
                "没有「张」，请核对后再试",
                "{\"update\":[{\"id\":\"%s\",\"filter\":[{\"field\":\"姓名\",\"values\":[\"张\"]}]}]}",
                card);
        edit(
                "{\"update\":[{\"id\":\"%s\",\"filter\":[{\"field\":\"姓名\",\"values\":[\"张三\"]}]}]}",
                card);
        var shown = DataEaseFilterRules.hidden(outline.item(card).filter());
        assertThat(shown.get(0).values()).containsExactly("***");
        // Written back as shown, the condition stays what it is.
        edit(
                "{\"update\":[{\"id\":\"%s\",\"filter\":[{\"field\":\"姓名\",\"values\":[\"***\"]},{\"field\":\"用户类型\",\"values\":[\"自有\"]}]}]}",
                card);
        assertThat(outline.item(card).filter().get(0).values()).containsExactly("张三");
    }

    @Test
    void aChartsOwnDaysReplaceThePagesFilter() {
        String card = id("访问次数");
        edit(
                "{\"update\":[{\"id\":\"%s\",\"filter\":[{\"field\":\"访问时间\",\"op\":\"recent\",\"values\":[\"近7天\"]}]}]}",
                card);
        Item now = outline.item(card);
        assertThat(now.dateFilter()).isFalse();
        assertThat(now.title()).isEqualTo("访问次数（近 7 天）");
        assertThat(conditions(view(now.title())))
                .containsExactly("11 ge custom", "11 le yesterday");
        // Following the page again drops the chart's own days.
        edit("{\"update\":[{\"id\":\"%s\",\"dateFilter\":true}]}", card);
        assertThat(outline.item(card).filter()).isEmpty();
        assertThat(outline.item(card).title()).isEqualTo("访问次数");

        for (String days : List.of("90", "3 month", "lastMonth"))
            refuses(
                    "近 7 天和近 30 天",
                    "{\"update\":[{\"id\":\"%s\",\"filter\":[{\"field\":\"访问时间\",\"op\":\"recent\",\"values\":[\"%s\"]}]}]}",
                    card,
                    days);
        refuses(
                "近 7 天和近 30 天",
                "{\"update\":[{\"id\":\"%s\",\"filter\":[{\"field\":\"访问时间\",\"op\":\"ge\",\"values\":[\"2026-01-01\"]}]}]}",
                card);
        refuses(
                "一张图只能有一个时间范围",
                "{\"update\":[{\"id\":\"%s\",\"dateFilter\":true,\"filter\":[{\"field\":\"访问时间\",\"op\":\"recent\",\"values\":[\"7\"]}]}]}",
                card);
    }

    @Test
    void whatIsWrittenIsReadBackTheSame() {
        Map<String, JsonNode> byName = log.byName();
        Map<String, JsonNode> byId = new HashMap<>();
        byName.values().forEach(f -> byId.put(f.path("id").asText(), f));
        for (List<Filter> wanted :
                List.of(
                        List.of(new Filter("部门", "in", List.of("市场部", "技术部"))),
                        List.of(new Filter("部门", "in", List.of("a,b"))),
                        List.of(new Filter("部门", "in", List.of("a,b", "c"))),
                        List.of(new Filter("部门", "not_in", List.of("市场部", "技术部"))),
                        List.of(new Filter("部门", "not_in", List.of("市场部"))),
                        List.of(new Filter("部门", "contains", List.of("市场"))),
                        List.of(new Filter("部门", "not_empty", List.of())),
                        List.of(
                                new Filter("时长", "ge", List.of("5")),
                                new Filter("时长", "lt", List.of("9"))),
                        List.of(new Filter("时长", "in", List.of("5", "6"))),
                        List.of(
                                new Filter("访问时间", "recent", List.of("30")),
                                new Filter("用户类型", "in", List.of("自有"))))) {
            ObjectNode view = json.createObjectNode();
            view.set(
                    "customFilter",
                    new DataEaseChartFilter(json)
                            .write(wanted, byName, json.createObjectNode(), null));
            var back = DataEaseChartFilter.read(view, byId::get);
            assertThat(back.filters()).isEqualTo(wanted);
            assertThat(back.other()).isFalse();
        }
    }

    // ---- split ----

    @Test
    void barsAndLinesCanBeSplitByAnotherCategory() {
        String bars = id("各部门访问次数");
        edit("{\"update\":[{\"id\":\"%s\",\"series\":\"用户类型\"}]}", bars);
        Item now = outline.item(bars);
        assertThat(now.type()).isEqualTo("bar-stack");
        assertThat(now.series()).isEqualTo("用户类型");
        JsonNode view = view(now.title());
        assertThat(view.at("/extStack/0/name").asText()).isEqualTo("用户类型");
        assertThat(view.at("/customStyle/legend/show").asBoolean()).isTrue();
        assertThat(view.at("/customAttr/label/show").asBoolean()).isFalse();

        edit("{\"update\":[{\"id\":\"%s\",\"type\":\"bar-group\"}]}", bars);
        assertThat(view(outline.item(bars).title()).at("/xAxisExt/0/name").asText())
                .isEqualTo("用户类型");
        edit("{\"update\":[{\"id\":\"%s\",\"series\":\"\"}]}", bars);
        assertThat(outline.item(bars).type()).isEqualTo("bar");
        assertThat(outline.item(bars).series()).isNull();

        String line = id("每日访问次数");
        edit("{\"update\":[{\"id\":\"%s\",\"series\":\"用户类型\"}]}", line);
        assertThat(outline.item(line).type()).isEqualTo("line");
        assertThat(view(outline.item(line).title()).at("/xAxisExt/0/name").asText())
                .isEqualTo("用户类型");
        edit("{\"update\":[{\"id\":\"%s\",\"type\":\"area\"}]}", line);
        assertThat(outline.item(line).type()).isEqualTo("area-stack");
    }

    @Test
    void aSplitThatWouldMisleadOrCannotBeReadIsRefused() {
        String bars = id("各部门访问次数");
        String ranking = id("热门页面前 10");
        refuses("已经是分组字段", "{\"update\":[{\"id\":\"%s\",\"series\":\"部门\"}]}", bars);
        refuses("超过 8 个分类", "{\"update\":[{\"id\":\"%s\",\"series\":\"页面\"}]}", bars);
        refuses("是日期", "{\"update\":[{\"id\":\"%s\",\"series\":\"访问时间\"}]}", bars);
        refuses("要写 series", "{\"update\":[{\"id\":\"%s\",\"type\":\"bar-stack\"}]}", bars);
        refuses("不能再按字段拆分", "{\"update\":[{\"id\":\"%s\",\"series\":\"用户类型\"}]}", id("访问次数"));
    }

    @Test
    void theFirstFewOfASplitChartAreTheOnesLargestNow() {
        String bars = id("各部门访问次数");
        var r = edit("{\"update\":[{\"id\":\"%s\",\"series\":\"用户类型\",\"limit\":2}]}", bars);
        Item now = outline.item(bars);
        assertThat(now.limit()).isNull();
        assertThat(now.filter()).containsExactly(new Filter("部门", "in", List.of("市场部", "市场一部")));
        assertThat(now.title()).contains("市场部、市场一部");
        assertThat(r.outline().notes()).anyMatch(n -> n.contains("最多的 2 个") && n.contains("固定"));
        // Asked within the period the page shows.
        assertThat(ranked.get(0).getValue())
                .containsExactly(new Filter("访问时间", "recent", List.of("30")));

        // More than those picked before: all of them compete again. Fewer: the best of those.
        edit("{\"update\":[{\"id\":\"%s\",\"limit\":3}]}", bars);
        assertThat(outline.item(bars).filter().get(0).values()).hasSize(3);
        assertThat(ranked.get(1).getValue()).noneMatch(f -> f.field().equals("部门"));
        edit("{\"update\":[{\"id\":\"%s\",\"limit\":1}]}", bars);
        assertThat(outline.item(bars).filter().get(0).values()).containsExactly("市场部");
        assertThat(ranked.get(2).getValue()).anyMatch(f -> f.field().equals("部门"));

        // Other conditions stay as they are.
        edit(
                "{\"update\":[{\"id\":\"%s\",\"filter\":[{\"field\":\"页面\",\"op\":\"in\",\"values\":[\"页面1\"]}],\"limit\":2}]}",
                bars);
        assertThat(outline.item(bars).filter())
                .extracting(Filter::field)
                .containsExactly("页面", "部门");
    }

    @Test
    void sharesOfASingleKindAreQuestioned() {
        String bars = id("各部门访问次数");
        edit("{\"update\":[{\"id\":\"%s\",\"type\":\"pie-donut\"}]}", bars);
        String one =
                "{\"update\":[{\"id\":\"%s\",\"filter\":[{\"field\":\"部门\",\"op\":\"in\",\"values\":[\"市场部\"]}]}]}";
        assertThat(edit(one, bars).outline().notes()).anyMatch(n -> n.contains("总是 100%"));
        String two = one.replace("[\"市场部\"]", "[\"市场部\",\"市场一部\"]").replace("\\", "");
        assertThat(edit(two, bars).outline().notes()).noneMatch(n -> n.contains("总是 100%"));
    }

    @Test
    void tooManyGroupsToSplitShowTheTenLargest() {
        String ranking = id("热门页面前 10");
        edit("{\"update\":[{\"id\":\"%s\",\"series\":\"用户类型\"}]}", ranking);
        Item now = outline.item(ranking);
        assertThat(now.type()).isEqualTo("bar-stack-horizontal");
        assertThat(now.limit()).isNull();
        assertThat(now.filter()).hasSize(1);
        assertThat(now.filter().get(0).values()).hasSize(10);
        assertThat(now.title()).isEqualTo("热门页面（10 个页面）");
        // Grouped by something else, the ten pages still apply: that is said, not hidden.
        var r = edit("{\"update\":[{\"id\":\"%s\",\"dimensions\":[\"部门\"]}]}", ranking);
        assertThat(r.outline().notes()).anyMatch(n -> n.contains("仍然只看「页面」的 10 个取值"));
    }

    @Test
    void aProposalWithAnImpossibleSplitKeepsTheChart() {
        outline = outliner().blank();
        var r =
                outliner()
                        .propose(
                                outline,
                                read(
                                        "{\"charts\":[{\"dataset\":\"访问日志\",\"type\":\"bar-stack\",\"title\":\"各部门访问\",\"dimensions\":[\"部门\"],\"series\":\"页面\",\"measures\":[{\"field\":\"记录数*\"}]}]}",
                                        DataEaseOutlineEdit.Proposal.class),
                                Scope.PAGE,
                                DataEaseOutline.MODEL);
        Item only = r.outline().charts().get(0);
        assertThat(only.type()).isEqualTo("bar");
        assertThat(only.series()).isNull();
        assertThat(r.outline().notes()).anyMatch(n -> n.contains("没有拆分"));
    }

    // ---- comparison ----

    @Test
    void aComparisonIsDrawnByMonthWithoutTheOneUnderWay() {
        edit(
                "{\"add\":[{\"dataset\":\"访问日志\",\"type\":\"bar\",\"title\":\"访问次数月环比\",\"dimensions\":[\"访问时间\"],\"measures\":[{\"field\":\"记录数*\",\"compare\":\"mom\"}]}]}");
        Item now = chart("访问次数月环比");
        assertThat(now.granularity()).isEqualTo("month");
        // Thirty days have no month to compare with.
        assertThat(now.dateFilter()).isFalse();
        JsonNode view = view(now.title());
        assertThat(view.at("/yAxis/0/compareCalc/type").asText()).isEqualTo("month_mom");
        assertThat(view.at("/yAxis/0/compareCalc/field").asText()).isEqualTo("11");
        assertThat(view.at("/yAxis/0/formatterCfg/type").asText()).isEqualTo("percent");
        assertThat(view.at("/yAxis/0/chartShowName").asText()).contains("环比");
        assertThat(view.at("/customStyle/yAxis/axisLabelFormatter/type").asText())
                .isEqualTo("percent");
        assertThat(conditions(view)).containsExactly("11 le lastMonth");
        // The condition that leaves out the month under way is not one people set.
        Map<String, JsonNode> byId = new HashMap<>();
        log.byName().values().forEach(f -> byId.put(f.path("id").asText(), f));
        var back = DataEaseChartFilter.read(view, byId::get);
        assertThat(back.filters()).isEmpty();
        assertThat(back.other()).isFalse();
    }

    @Test
    void aComparisonThatCannotBeComputedIsRefused() {
        refuses(
                "指标卡",
                "{\"update\":[{\"id\":\"%s\",\"measures\":[{\"field\":\"记录数*\",\"compare\":\"mom\"}]}]}",
                id("访问次数"));
        refuses(
                "须是日期",
                "{\"update\":[{\"id\":\"%s\",\"measures\":[{\"field\":\"记录数*\",\"compare\":\"mom\"}]}]}",
                id("各部门访问次数"));
        refuses(
                "不支持按周和按季",
                "{\"update\":[{\"id\":\"%s\",\"granularity\":\"week\",\"measures\":[{\"field\":\"记录数*\",\"compare\":\"mom\"}]}]}",
                id("每日访问次数"));
        refuses(
                "只能放这 1 个指标",
                "{\"update\":[{\"id\":\"%s\",\"measures\":[{\"field\":\"时长\"},{\"field\":\"记录数*\",\"compare\":\"mom\"}]}]}",
                id("每日访问次数"));
    }

    // ---- weeks, quarters and monthly data ----

    @Test
    void datesCanBeGroupedByWeekAndQuarter() {
        String line = id("每日访问次数");
        edit("{\"update\":[{\"id\":\"%s\",\"granularity\":\"week\"}]}", line);
        assertThat(outline.item(line).title()).isEqualTo("每周访问次数");
        assertThat(outline.item(line).dateFilter()).isTrue();
        edit("{\"update\":[{\"id\":\"%s\",\"granularity\":\"quarter\"}]}", line);
        assertThat(outline.item(line).title()).startsWith("每季");
        assertThat(outline.item(line).dateFilter()).isFalse();
    }

    @Test
    void monthlyDataShowsAllItsMonthsWhateverThePageFilterSays() {
        edit(
                "{\"add\":[{\"dataset\":\"收入汇总\",\"type\":\"line\",\"title\":\"收入走势\",\"dimensions\":[\"账期\"],\"measures\":[{\"field\":\"收入\"}]}]}");
        Item now = outline.charts().stream().filter(i -> i.dataset().equals("2")).findFirst().get();
        assertThat(now.granularity()).isEqualTo("month");
        assertThat(now.dateFilter()).isFalse();
        refuses("每月只有一条数据", "{\"update\":[{\"id\":\"%s\",\"granularity\":\"day\"}]}", now.id());
        // A page of monthly data alone has no filter by days.
        assertThat(
                        new DataEaseOutliner(json, builder, List.of(bills), TODAY)
                                .blank()
                                .dateFilter()
                                .enabled())
                .isFalse();
    }

    // ---- the same on the finished dashboard ----

    private DataEaseCanvasEditor.Result change(ObjectNode dashboard, String text, Object... args) {
        return new DataEaseCanvasEditor(
                        json,
                        builder,
                        List.of(new DatasetRef("1", "访问日志"), new DatasetRef("2", "收入汇总")),
                        id -> "1".equals(id) ? log.fields() : bills.fields())
                .apply(
                        read(text.formatted(args), DataEaseDashboardEdit.class),
                        null,
                        null,
                        "800",
                        dashboard);
    }

    @Test
    void theDashboardTakesTheSameSettingsAndKeepsTheOthers() {
        ObjectNode dashboard = page().deepCopy();
        dashboard.put("canvasStyleData", "{}");
        JsonNode views = dashboard.path("canvasViewInfo");
        String bars = find(views, "各部门访问次数").path("id").asText();
        String line = find(views, "每日访问次数").path("id").asText();
        var r =
                change(
                        dashboard,
                        "{\"update\":[{\"id\":\"%s\",\"type\":\"bar-stack\",\"series\":\"用户类型\",\"filter\":[{\"field\":\"部门\",\"op\":\"in\",\"values\":[\"技术部\"]}]}]}",
                        bars);
        JsonNode now = r.canvas().canvasViewInfo();
        assertThat(now.at("/" + bars + "/type").asText()).isEqualTo("bar-stack");
        assertThat(now.at("/" + bars + "/extStack/0/name").asText()).isEqualTo("用户类型");
        assertThat(conditions(now.path(bars))).containsExactly("12 [\"技术部\"]");
        assertThat(now.path(line)).isEqualTo(views.path(line));
        assertThat(r.changed()).singleElement().asString().contains("用户类型", "只看", "技术部");

        r =
                change(
                        dashboard,
                        "{\"update\":[{\"id\":\"%s\",\"granularity\":\"month\",\"measures\":[{\"field\":\"记录数*\",\"compare\":\"yoy\"}]}]}",
                        line);
        now = r.canvas().canvasViewInfo();
        assertThat(now.at("/" + line + "/yAxis/0/compareCalc/type").asText()).isEqualTo("year_yoy");
        assertThat(conditions(now.path(line))).containsExactly("11 le lastMonth");

        // Back to days: the cut follows, and back to plain numbers it goes.
        ObjectNode second = dashboard.deepCopy();
        second.set("canvasViewInfo", now);
        now =
                change(second, "{\"update\":[{\"id\":\"%s\",\"granularity\":\"day\"}]}", line)
                        .canvas()
                        .canvasViewInfo();
        assertThat(conditions(now.path(line))).containsExactly("11 le yesterday");
        now =
                change(
                                second,
                                "{\"update\":[{\"id\":\"%s\",\"measures\":[{\"field\":\"记录数*\"}]}]}",
                                line)
                        .canvas()
                        .canvasViewInfo();
        assertThat(DataEaseChartFilter.filtered(now.path(line))).isFalse();
        assertThat(DataEaseCompare.any(now.path(line).path("yAxis"))).isFalse();
    }

    @Test
    void conditionsSomebodySetInTheEditorAreNotOverwritten() {
        ObjectNode dashboard = page().deepCopy();
        dashboard.put("canvasStyleData", "{}");
        ObjectNode view = (ObjectNode) find(dashboard.path("canvasViewInfo"), "各部门访问次数");
        ObjectNode tree = view.putObject("customFilter").put("logic", "or");
        for (String v : List.of("市场部", "技术部"))
            tree.withArray("items")
                    .addObject()
                    .put("type", "item")
                    .put("fieldId", "12")
                    .put("filterType", "logic")
                    .put("term", "like")
                    .put("value", v);
        String bars = view.path("id").asText();
        assertThatThrownBy(
                        () ->
                                change(
                                        dashboard,
                                        "{\"update\":[{\"id\":\"%s\",\"filter\":[]}]}",
                                        bars))
                .hasMessageContaining("读不懂的过滤条件");
        JsonNode kept = view.path("customFilter").deepCopy();
        var r = change(dashboard, "{\"update\":[{\"id\":\"%s\",\"title\":\"部门\"}]}", bars);
        assertThat(r.canvas().canvasViewInfo().path(bars).path("customFilter")).isEqualTo(kept);
    }
}
