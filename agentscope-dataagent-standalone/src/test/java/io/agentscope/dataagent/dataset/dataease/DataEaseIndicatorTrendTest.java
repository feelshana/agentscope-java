package io.agentscope.dataagent.dataset.dataease;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.agentscope.dataagent.dataset.DatasetException;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Measure;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Trend;
import io.agentscope.dataagent.dataset.dataease.DataEaseDatasetProfile.DateField;
import io.agentscope.dataagent.dataset.dataease.DataEaseFieldRules.DateRole;
import io.agentscope.dataagent.dataset.dataease.DataEaseOutline.Item;
import io.agentscope.dataagent.dataset.dataease.DataEaseOutliner.Data;
import io.agentscope.dataagent.dataset.dataease.DataEaseOutliner.Scope;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Key figures with their trend and comparisons: what is recommended, changed and refused. */
class DataEaseIndicatorTrendTest {
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 25);

    private final ObjectMapper json = new ObjectMapper();
    private final DataEaseCanvasBuilder builder =
            new DataEaseCanvasBuilder(
                    new ObjectMapper(), "dataease/defaults-selfreport-20261219.json");
    private Data tasks;
    private Data users;
    private Data income;
    private List<Data> chosen;
    private DataEaseOutline outline;

    private static String formula(String name, int type, String text) {
        return "{\"id\":\"%d\",\"name\":\"%s\",\"groupType\":\"q\",\"deType\":%d,\"extField\":2,\"agg\":true,\"summary\":\"\",\"sort\":\"none\",\"originName\":\"%s\"}"
                .formatted(
                        100 + Math.abs(name.hashCode() % 800),
                        name,
                        type,
                        Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8)));
    }

    @BeforeEach
    void setUp() throws Exception {
        tasks =
                data(
                        "1",
                        "任务执行日志",
                        List.of(new DateField("开始时间", DateRole.BUSINESS, false)),
                        "{\"dimensionList\":[{\"id\":\"11\",\"name\":\"开始时间\",\"groupType\":\"d\",\"deType\":1,\"dateStyle\":\"y_M_d\",\"sort\":\"none\"},"
                            + "{\"id\":\"12\",\"name\":\"类型\",\"groupType\":\"d\",\"deType\":0,\"sort\":\"none\"},"
                            + "{\"id\":\"13\",\"name\":\"操作人ID\",\"groupType\":\"d\",\"deType\":0,\"sort\":\"none\"}],"
                            + "\"quotaList\":["
                            + "{\"id\":\"14\",\"name\":\"执行时长\",\"groupType\":\"q\",\"deType\":2,\"summary\":\"sum\",\"sort\":\"none\"},"
                                + formula("用户数", 2, "count(distinct [13])")
                                + ","
                                + formula("任务数量", 2, "COUNT( [12] )")
                                + ","
                                + formula("人均任务数量", 3, "[1]/[2]")
                                + ","
                                + formula("最近时间", 2, "max(hour([11]))")
                                + ","
                                + formula("排名", 2, "rank() over(order by [14])")
                                + ","
                                + formula("说明", 0, "max([12])")
                                + ","
                                + formula(
                                        "成功率",
                                        3,
                                        "sum(CASE WHEN [12]='success' THEN 1 ELSE 0 END)/count(1)")
                                + ",{\"id\":\"-1\",\"name\":\"记录数*\",\"groupType\":\"q\",\"deType\":2,\"summary\":\"count\",\"sort\":\"none\"}]}");
        users =
                data(
                        "2",
                        "用户维表",
                        List.of(new DateField("创建时间", DateRole.CREATED, false)),
                        "{\"dimensionList\":[{\"id\":\"21\",\"name\":\"创建时间\",\"groupType\":\"d\",\"deType\":1,\"dateStyle\":\"y_M_d\",\"sort\":\"none\"}],"
                            + "\"quotaList\":[{\"id\":\"-1\",\"name\":\"记录数*\",\"groupType\":\"q\",\"deType\":2,\"summary\":\"count\",\"sort\":\"none\"}]}");
        income =
                data(
                        "3",
                        "收入汇总",
                        List.of(new DateField("账期", DateRole.BUSINESS, true)),
                        "{\"dimensionList\":[{\"id\":\"31\",\"name\":\"账期\",\"groupType\":\"d\",\"deType\":1,\"dateStyle\":\"y_M_d\",\"sort\":\"none\"}],"
                            + "\"quotaList\":[{\"id\":\"32\",\"name\":\"收入\",\"groupType\":\"q\",\"deType\":3,\"summary\":\"sum\",\"sort\":\"none\"},"
                            + "{\"id\":\"33\",\"name\":\"成本\",\"groupType\":\"q\",\"deType\":3,\"summary\":\"sum\",\"sort\":\"none\"},"
                            + "{\"id\":\"-1\",\"name\":\"记录数*\",\"groupType\":\"q\",\"deType\":2,\"summary\":\"count\",\"sort\":\"none\"}]}");
        choose(tasks, users, income);
    }

    private void choose(Data... all) {
        chosen = List.of(all);
        outline = outliner().blank();
    }

    private Data data(String id, String name, List<DateField> dates, String fields)
            throws Exception {
        return new Data(
                id,
                name,
                json.readTree(fields),
                new DataEaseDatasetProfile(id, name, true, dates, List.of(), Map.of()));
    }

    private DataEaseOutliner outliner() {
        return new DataEaseOutliner(json, builder, chosen, TODAY);
    }

    private void rules() {
        outline =
                outliner()
                        .propose(
                                outline,
                                DataEaseRuleOutline.of(chosen, null),
                                Scope.PAGE,
                                DataEaseOutline.RULES)
                        .outline();
    }

    private DataEaseOutliner.Result propose(String said, String charts) {
        var r =
                outliner()
                        .reading(null, said)
                        .propose(
                                outline,
                                DataEaseSpecReader.read(
                                        json,
                                        "{\"charts\":[" + charts + "]}",
                                        DataEaseOutlineEdit.Proposal.class),
                                Scope.PAGE,
                                DataEaseOutline.MODEL);
        outline = r.outline();
        return r;
    }

    private DataEaseOutliner.Result edit(Scope scope, String text, Object... args) {
        var r =
                outliner()
                        .apply(
                                outline,
                                DataEaseSpecReader.read(
                                        json, text.formatted(args), DataEaseOutlineEdit.class),
                                scope);
        outline = r.outline();
        return r;
    }

    private DataEaseOutliner.Result edit(String text, Object... args) {
        return edit(Scope.PAGE, text, args);
    }

    private void refuses(String message, String text, Object... args) {
        DataEaseOutline before = outline;
        assertThatThrownBy(() -> edit(text, args))
                .as(text)
                .isInstanceOf(DatasetException.class)
                .hasMessageContaining(message);
        assertThat(outline).isSameAs(before);
    }

    private Item trend(String dataset) {
        return outline.of(dataset).stream()
                .filter(i -> i.trend() != null)
                .findFirst()
                .orElseThrow();
    }

    private static List<String> fields(Item i) {
        return i.measures().stream().map(Measure::field).toList();
    }

    private JsonNode page() {
        return new DataEasePreview(
                        json, builder, java.time.Clock.system(DataEaseDashboardDesigner.ZONE))
                .page(
                        outline,
                        chosen.stream()
                                .map(
                                        d ->
                                                new DataEaseCanvasBuilder.Source(
                                                        d.id(), d.name(), d.fields()))
                                .toList());
    }

    private JsonNode component(String id) throws Exception {
        for (JsonNode c : json.readTree(page().path("componentData").asText()))
            if (id.equals(c.path("id").asText())) return c;
        throw new AssertionError(id);
    }

    // ---- what a first outline shows ----

    @Test
    void theFirstNumbersAreHowManyWhoAndWhatTheOwnerWorkedOut() {
        // The owner's own names for the row count and the people, then the rate before the rest.
        assertThat(DataEaseRuleOutline.figures(tasks, 4))
                .extracting(Measure::field)
                .containsExactly("任务数量", "用户数", "成功率", "人均任务数量");
        assertThat(DataEaseRuleOutline.figures(tasks, 6))
                .extracting(Measure::field)
                .containsExactly("任务数量", "用户数", "成功率", "人均任务数量", "执行时长");
        assertThat(DataEaseRuleOutline.figures(tasks, 1))
                .extracting(Measure::field)
                .containsExactly("任务数量");
    }

    /** A dataset with nothing but its owner's formulas, in the order somebody made them. */
    @Test
    void formulasAloneComeInTheSameOrderAndAnAverageIsNoShare() throws Exception {
        Data only =
                data(
                        "4",
                        "任务分析",
                        List.of(new DateField("开始时间", DateRole.BUSINESS, false)),
                        "{\"dimensionList\":[{\"id\":\"41\",\"name\":\"开始时间\",\"groupType\":\"d\",\"deType\":1,\"dateStyle\":\"y_M_d\",\"sort\":\"none\"}],"
                            + "\"quotaList\":["
                                + formula("用户数", 2, "count(distinct [42])")
                                + ","
                                + formula("任务数量", 2, "count([43])")
                                + ","
                                + formula("人均任务数量", 2, "[1]/[2]")
                                + ","
                                + formula("平均任务时长", 2, "sum([44])/count(1)")
                                + ","
                                + formula("成功率", 3, "sum([45])/count(1)")
                                + ",{\"id\":\"-1\",\"name\":\"记录数*\",\"groupType\":\"q\",\"deType\":2,\"summary\":\"count\",\"sort\":\"none\"}]}");
        assertThat(DataEaseRuleOutline.figures(only, 4))
                .extracting(Measure::field)
                .containsExactly("任务数量", "用户数", "成功率", "平均任务时长");
        choose(only);
        rules();
        List<List<Object>> rows = new ArrayList<>();
        for (int day = 1; day <= 24; day++)
            rows.add(List.of("2026-12-%02d".formatted(day), 100, 50, 0.9, 1222));
        // Points of a percentage are explained where there are percentages only.
        assertThat(DataEaseIndicatorTrend.looks(trend("4"), Map.of("rows", rows)).notes())
                .containsOnlyKeys("成功率");
    }

    private static final String OPEN = "按这些数据集拟一份大纲。";
    private static final String BY_TYPE =
            "{\"dataset\":\"任务执行日志\",\"type\":\"bar\",\"dimensions\":[\"类型\"],\"measures\":[{\"field\":\"记录数*\",\"agg\":\"count\"}]%s}";
    private static final String NEW_USERS =
            "{\"dataset\":\"用户维表\",\"type\":\"area\",\"dimensions\":[\"创建时间\"],\"measures\":[{\"field\":\"记录数*\",\"agg\":\"count\"}]}";

    @Test
    void dailyDataStartsWithItsOwnKeyFiguresWhenNobodySaidWhatToSee() {
        choose(tasks);
        propose(OPEN, BY_TYPE.formatted(""));
        // Whatever chart types were written: the charts' number first, then the dataset's own.
        assertThat(outline.charts())
                .extracting(Item::type)
                .containsExactly(DataEaseIndicatorTrend.TYPE, "bar");
        assertThat(fields(trend("1"))).startsWith("记录数*").contains("用户数", "成功率");
        assertThat(fields(trend("1"))).doesNotContain("任务数量");

        // Daily data nobody has added to lately are daily data all the same.
        var hints =
                new DataEaseDatasetProfile.Hints(List.of(), List.of(), List.of(), Map.of(), true);
        choose(new Data(tasks.id(), tasks.name(), tasks.fields(), tasks.profile().with(hints)));
        propose(OPEN, BY_TYPE.formatted(""));
        assertThat(trend("1").dateFilter()).isFalse();

        for (String said : List.of("拟一份大纲，不要指标趋势图", "拟一份大纲，用指标卡")) {
            choose(tasks);
            propose(said, BY_TYPE.formatted("").replace("\"type\":\"bar\",", ""));
            assertThat(outline.charts()).as(said).noneMatch(i -> i.trend() != null);
        }
    }

    @Test
    void chartsOfOneKindAreSummedUpForThatKindOnly() {
        choose(tasks);
        String only = ",\"filter\":[{\"field\":\"类型\",\"op\":\"in\",\"values\":[\"定时\"]}]";
        propose("只看定时的任务", BY_TYPE.formatted(only).replace("\"type\":\"bar\",", ""));
        assertThat(trend("1").filter()).isEqualTo(outline.charts().get(1).filter()).isNotEmpty();
        assertThat(trend("1").title()).contains("定时");
    }

    @Test
    void aListIsFollowedByItsNewOnesOnlyWhereNothingElseIsKeptByDay() throws Exception {
        choose(users);
        propose(OPEN, NEW_USERS);
        assertThat(fields(trend("2"))).containsExactly("记录数*");
        assertThat(trend("2").title()).startsWith("新增");
        // Made anew about something else, the page keeps what it had on top.
        var again =
                outliner()
                        .reading(null, "重新生成，换成每天的")
                        .propose(
                                outline,
                                DataEaseSpecReader.read(
                                        json,
                                        "{\"replace\":[\"*\"],\"charts\":[" + NEW_USERS + "]}",
                                        DataEaseOutlineEdit.Proposal.class),
                                Scope.PAGE,
                                DataEaseOutline.MODEL);
        assertThat(again.outline().charts()).anyMatch(i -> i.trend() != null);

        // What it keeps of each thing did not come about on the day the thing was made.
        Data pages =
                data(
                        "4",
                        "页面_清单_相关信息",
                        users.profile().dates(),
                        users.fields()
                                .toString()
                                .replace(
                                        "\"quotaList\":[",
                                        "\"quotaList\":[{\"id\":\"41\",\"name\":\"访问次数\",\"groupType\":\"q\",\"deType\":2,\"summary\":\"sum\",\"sort\":\"none\"},"));
        choose(pages);
        propose(
                OPEN,
                NEW_USERS
                        .replace("用户维表", "页面_清单_相关信息")
                        .replace("记录数*", "访问次数")
                        .replace("count", "sum"));
        assertThat(fields(trend("4"))).containsExactly("记录数*");
        assertThat(trend("4").title()).startsWith("新增数量");
        choose(pages);
        rules();
        assertThat(fields(trend("4"))).containsExactly("记录数*");

        choose(users);
        propose("每天新增多少用户", NEW_USERS.replace("\"type\":\"area\",", ""));
        assertThat(outline.charts()).noneMatch(i -> i.trend() != null);

        choose(users, tasks);
        propose(OPEN, NEW_USERS + "," + BY_TYPE.formatted(""));
        assertThat(outline.charts())
                .filteredOn(i -> i.trend() != null)
                .extracting(Item::dataset)
                .containsExactly("1");

        // The same by field types alone, when the assistant gave nothing.
        choose(users);
        rules();
        assertThat(trend("2").title()).startsWith("新增");
        assertThat(outline.of("2")).noneMatch(Item::kpi).anyMatch(i -> i.type().equals("area"));
    }

    @Test
    void theOutlineRecommendsOneForWhatIsKeptUpToDateAndCardsForLists() {
        rules();
        Item daily = trend("1");
        assertThat(fields(daily)).containsExactly("任务数量", "用户数", "成功率");
        assertThat(daily.dimensions()).containsExactly("开始时间");
        assertThat(daily.granularity()).isEqualTo("day");
        assertThat(daily.dateFilter()).isTrue();
        assertThat(daily.title()).endsWith("核心指标（最新一天）");
        // There is no year before the first one.
        assertThat(daily.trend().compares()).containsExactly("day_mom", "month_yoy");
        Item monthly = trend("3");
        assertThat(monthly.granularity()).isEqualTo("month");
        assertThat(monthly.dateFilter()).isFalse();
        assertThat(monthly.title()).endsWith("（最新一个月）");
        assertThat(monthly.trend().compares()).containsExactly("month_mom", "year_yoy");
        assertThat(outline.of("2")).noneMatch(i -> i.trend() != null).anyMatch(Item::kpi);
        assertThat(outline.of("1")).noneMatch(Item::kpi).anyMatch(i -> i.type().equals("area"));
    }

    @Test
    void thePageHoldsEightNumbersHoweverManyDatasetsThereAre() throws Exception {
        List<Data> many = new ArrayList<>();
        for (int n = 1; n <= 10; n++)
            many.add(data("" + n, "任务日志" + n, tasks.profile().dates(), tasks.fields().toString()));
        chosen = many;
        outline = outliner().blank();
        rules();
        assertThat(outline.charts().stream().mapToInt(Item::cells).sum()).isEqualTo(8);
        // Every line of them is filled from edge to edge, and as high as its neighbours.
        Map<Integer, List<JsonNode>> lines = new LinkedHashMap<>();
        for (Item i : outline.charts())
            if (i.key()) {
                JsonNode c = component(i.id());
                lines.computeIfAbsent(c.path("y").asInt(), y -> new ArrayList<>()).add(c);
            }
        assertThat(lines).hasSize(2);
        for (List<JsonNode> line : lines.values()) {
            assertThat(line).hasSize(4);
            assertThat(line.stream().mapToInt(c -> c.path("sizeX").asInt()).sum())
                    .isEqualTo(DataEaseDashboardDesigner.GRID);
            assertThat(line).extracting(c -> c.path("sizeY").asInt()).containsOnly(10);
        }
    }

    /** Plain numbers do not stand between the lines, whatever order the datasets are in. */
    @Test
    void trendsStandBeforeCardsAndALineOfCardsIsLower() throws Exception {
        List<Data> many = new ArrayList<>();
        for (int n = 1; n <= 8; n++) {
            Data like = n % 2 == 0 ? tasks : users;
            many.add(
                    data(
                            "" + n,
                            like.name() + n,
                            like.profile().dates(),
                            like.fields().toString()));
        }
        chosen = many;
        outline = outliner().blank();
        rules();
        Set<Integer> trends = new java.util.TreeSet<>();
        Set<Integer> cards = new java.util.TreeSet<>();
        for (Item i : outline.charts())
            if (i.key()) {
                JsonNode c = component(i.id());
                (i.trend() != null ? trends : cards).add(c.path("y").asInt());
                assertThat(c.path("sizeY").asInt()).isEqualTo(i.trend() != null ? 10 : 6);
            }
        assertThat(trends).hasSize(1);
        assertThat(cards).containsExactly(trends.iterator().next() + 10);
    }

    @Test
    void cardsOfAProposalBecomeOneUnlessCardsWereAskedFor() {
        String cards =
                "{\"dataset\":\"任务执行日志\",\"type\":\"indicator\",\"title\":\"执行次数\",\"measures\":[{\"field\":\"记录数*\"}]},"
                    + "{\"dataset\":\"任务执行日志\",\"type\":\"indicator\",\"title\":\"执行人数\",\"measures\":[{\"field\":\"操作人ID\",\"agg\":\"count_distinct\"}]},"
                    + "{\"dataset\":\"用户维表\",\"type\":\"indicator\",\"title\":\"用户总数\",\"measures\":[{\"field\":\"记录数*\"}]}";
        propose("看看使用情况", cards);
        Item trend = trend("1");
        assertThat(trend.measures()).extracting(Measure::label).startsWith("执行次数", "执行人数");
        assertThat(fields(trend)).hasSize(3).contains("成功率");
        assertThat(outline.of("1")).hasSize(1);
        assertThat(outline.of("2")).singleElement().matches(Item::kpi);
        assertThat(outline.notes()).anyMatch(n -> n.contains("代替了 2 张指标卡"));

        outline = outliner().blank();
        propose("用指标卡显示执行次数", cards);
        assertThat(outline.charts()).hasSize(3).allMatch(Item::kpi);
    }

    // ---- what it becomes on the page ----

    @Test
    void theCellsAreDrawnWithTheEditorsOwnSettingsAndReadBackTheSame() throws Exception {
        choose(tasks);
        rules();
        Item i = trend("1");
        ObjectNode view = (ObjectNode) page().path("canvasViewInfo").path(i.id());
        assertThat(view.path("type").asText()).isEqualTo("indicator-trend");
        assertThat(view.path("render").asText()).isEqualTo("custom");
        assertThat(view.path("xAxis")).hasSize(1);
        assertThat(view.path("yAxis")).hasSize(4);
        JsonNode settings = view.at("/customAttr/indicatorTrend");
        assertThat(settings.path("valueMode").asText()).isEqualTo("latest");
        for (JsonNode f : view.path("yAxis"))
            assertThat(
                            settings.at("/subIndicator/perQuota")
                                    .path(f.path("id").asText())
                                    .path("compares"))
                    .extracting(JsonNode::asText)
                    .containsExactly("day_mom", "month_yoy");
        // Today is not over yet: whatever the page's date says, it ends yesterday.
        assertThat(view.path("customFilter").toString()).contains("yesterday");
        assertThat(DataEaseIndicatorTrend.read(view)).isEqualTo(i.trend());
        JsonNode c = component(i.id());
        assertThat(c.path("innerType").asText()).isEqualTo("indicator-trend");
        assertThat(c.path("sizeX").asInt()).isEqualTo(DataEaseDashboardDesigner.GRID);
    }

    /** Five cells leave no room for two comparisons side by side; one below the other needs more. */
    @Test
    void fiveNumbersOnALineAreTallerThanFour() throws Exception {
        choose(tasks);
        rules();
        assertThat(component(trend("1").id()).path("sizeY").asInt()).isEqualTo(10);
        edit(
                "{\"update\":[{\"id\":\"%s\",\"measures\":[{\"field\":\"任务数量\"},{\"field\":\"用户数\"},{\"field\":\"成功率\"},{\"field\":\"人均任务数量\"},{\"field\":\"执行时长\"}]}]}",
                trend("1").id());
        String id = trend("1").id();
        assertThat(
                        page().path("canvasViewInfo")
                                .path(id)
                                .at("/customAttr/indicatorTrend/subIndicator/arrangement")
                                .asText())
                .isEqualTo("vertical");
        assertThat(component(id).path("sizeY").asInt()).isEqualTo(12);
        // Taller only when the whole line is that full, whoever stands on it.
        JsonNode view = page().path("canvasViewInfo").path(id);
        assertThat(DataEaseDashboardDesigner.cellsHeight(view, 4)).isEqualTo(10);
        JsonNode card = json.createObjectNode().put("type", "indicator");
        assertThat(DataEaseDashboardDesigner.cellsHeight(card, 5)).isEqualTo(6);
    }

    @Test
    void sixNumbersStandInTwoLinesOfThree() throws Exception {
        choose(tasks);
        rules();
        edit(
                "{\"update\":[{\"id\":\"%s\",\"measures\":[{\"field\":\"任务数量\"},{\"field\":\"用户数\"},{\"field\":\"成功率\"},{\"field\":\"人均任务数量\"},{\"field\":\"执行时长\"},{\"field\":\"记录数*\"}]}]}",
                trend("1").id());
        Item i = trend("1");
        assertThat(
                        page().path("canvasViewInfo")
                                .path(i.id())
                                .at("/customAttr/indicatorTrend/layout/perRow")
                                .asInt())
                .isEqualTo(3);
        assertThat(component(i.id()).path("sizeY").asInt()).isEqualTo(18);
        refuses(
                "最多放 6 个指标",
                "{\"update\":[{\"id\":\"%s\",\"measures\":[{\"field\":\"任务数量\"},{\"field\":\"用户数\"},{\"field\":\"成功率\"},{\"field\":\"人均任务数量\"},{\"field\":\"执行时长\"},{\"field\":\"记录数*\"},{\"field\":\"操作人ID\"}]}]}",
                i.id());
    }

    // ---- changing it ----

    @Test
    void theBigNumberIsTheLastDayOrTheTotalButNeverATotalWithAComparison() {
        choose(tasks);
        rules();
        String id = trend("1").id();
        var r = edit("{\"update\":[{\"id\":\"%s\",\"value\":\"total\"}]}", id);
        assertThat(trend("1").trend()).isEqualTo(new Trend("total", List.of()));
        assertThat(trend("1").title()).isEqualTo("核心指标（所选时间合计）");
        assertThat(r.changed()).anyMatch(c -> c.contains("大数改为所选时间的合计") && c.contains("去掉对比"));
        refuses("合计", "{\"update\":[{\"id\":\"%s\",\"compares\":[\"day_mom\"]}]}", id);
        edit("{\"update\":[{\"id\":\"%s\",\"value\":\"latest\",\"compares\":[\"日环比\"]}]}", id);
        assertThat(trend("1").trend().compares()).containsExactly("day_mom");
        assertThat(trend("1").title()).isEqualTo("核心指标（最新一天）");
    }

    @Test
    void comparisonsFollowTheDatesAndTheLengthOfTheHistory() {
        choose(tasks);
        rules();
        String id = trend("1").id();
        refuses("没有周同比", "{\"update\":[{\"id\":\"%s\",\"compares\":[\"week_yoy\"]}]}", id);
        refuses("算不出按周和按季", "{\"update\":[{\"id\":\"%s\",\"granularity\":\"week\"}]}", id);
        edit("{\"update\":[{\"id\":\"%s\",\"compares\":[]}]}", id);
        assertThat(trend("1").trend().compares()).isEmpty();
        edit("{\"update\":[{\"id\":\"%s\",\"compares\":[\"环比\",\"同比\"]}]}", id);
        assertThat(trend("1").trend().compares()).containsExactly("day_mom", "month_yoy");

        // By month there are other comparisons, and too few points for the page's thirty days.
        edit("{\"update\":[{\"id\":\"%s\",\"granularity\":\"month\"}]}", id);
        assertThat(trend("1").trend().compares()).containsExactly("month_mom", "year_yoy");
        assertThat(trend("1").title()).isEqualTo("核心指标（最新一个月）");
        assertThat(trend("1").dateFilter()).isFalse();
        edit("{\"update\":[{\"id\":\"%s\",\"granularity\":\"day\"}]}", id);
        assertThat(trend("1").trend().compares()).containsExactly("day_mom", "month_yoy");
        assertThat(trend("1").dateFilter()).isTrue();
    }

    @Test
    void whatItCannotHaveIsRefusedWithWhatCanBeDoneInstead() {
        choose(tasks);
        rules();
        String id = trend("1").id();
        for (String aid :
                List.of(
                        "\"average\":[\"任务数量\"]",
                        "\"extremes\":true",
                        "\"targets\":[{\"value\":100}]",
                        "\"axis\":{\"min\":0,\"max\":100}")) {
            DataEaseOutline before = outline;
            String why;
            try {
                why = String.join("", edit("{\"update\":[{\"id\":\"%s\",%s}]}", id, aid).refused());
                assertThat(trend("1")).isEqualTo(before.item(id));
            } catch (DatasetException e) {
                why = e.getMessage();
            }
            outline = before;
            assertThat(why).as(aid).contains("小走势线没有刻度").contains("趋势图");
        }
        refuses("没有排序", "{\"update\":[{\"id\":\"%s\",\"sort\":{\"field\":\"任务数量\"}}]}", id);
        refuses(
                "环比",
                "{\"update\":[{\"id\":\"%s\",\"measures\":[{\"field\":\"任务数量\",\"compare\":\"mom\"}]}]}",
                id);
        String area =
                outline.charts().stream()
                        .filter(i -> i.type().equals("area"))
                        .findFirst()
                        .orElseThrow()
                        .id();
        refuses("只用于指标趋势图", "{\"update\":[{\"id\":\"%s\",\"value\":\"total\"}]}", area);
    }

    @Test
    void cardsBecomeOneAndItBecomesCardsAgain() {
        choose(tasks);
        propose(
                "用指标卡",
                "{\"dataset\":\"任务执行日志\",\"type\":\"indicator\",\"title\":\"执行次数\",\"measures\":[{\"field\":\"记录数*\"}]},"
                    + "{\"dataset\":\"任务执行日志\",\"type\":\"indicator\",\"title\":\"执行人数\",\"measures\":[{\"field\":\"操作人ID\",\"agg\":\"count_distinct\"}]},"
                    + "{\"dataset\":\"任务执行日志\",\"type\":\"area\",\"title\":\"每日执行次数\",\"dimensions\":[\"开始时间\"],\"measures\":[{\"field\":\"记录数*\"}]}");
        Item area = outline.charts().get(2);
        var r = edit("{\"add\":[{\"type\":\"indicator-trend\",\"dataset\":\"任务执行日志\"}]}");
        assertThat(r.changed()).anyMatch(c -> c.contains("代替了 2 张指标卡"));
        assertThat(outline.charts()).hasSize(2).contains(area).noneMatch(Item::kpi);
        assertThat(trend("1").measures()).extracting(Measure::label).startsWith("执行次数", "执行人数");

        // On one chart only there is no place for the other cards.
        String id = trend("1").id();
        assertThatThrownBy(
                        () ->
                                edit(
                                        new Scope(null, id),
                                        "{\"update\":[{\"id\":\"%s\",\"type\":\"indicator\"}]}",
                                        id))
                .hasMessageContaining("切到整个页面");
        int numbers = trend("1").measures().size();
        edit("{\"update\":[{\"id\":\"%s\",\"type\":\"indicator\"}]}", id);
        assertThat(outline.charts()).filteredOn(Item::kpi).hasSize(numbers);
        assertThat(outline.charts()).contains(area);
        assertThat(outline.charts().get(0).title()).isEqualTo("执行次数");
    }

    @Test
    void aSingleCardCanTurnIntoOneAndAConditionShowsInItsTitle() {
        choose(tasks);
        propose(
                "用指标卡",
                "{\"dataset\":\"任务执行日志\",\"type\":\"indicator\",\"title\":\"执行次数\",\"measures\":[{\"field\":\"记录数*\"}]}");
        String id = outline.charts().get(0).id();
        edit(
                new Scope(null, id),
                "{\"update\":[{\"id\":\"%s\",\"type\":\"indicator-trend\"}]}",
                id);
        assertThat(fields(trend("1"))).containsExactly("记录数*");
        assertThat(trend("1").title()).isEqualTo("执行次数（最新一天）");
        edit(
                "{\"update\":[{\"id\":\"%s\",\"filter\":[{\"field\":\"类型\",\"values\":[\"外部\"]}]}]}",
                id);
        assertThat(trend("1").title()).contains("外部").contains("最新一天");
        edit("{\"update\":[{\"id\":\"%s\",\"filter\":[]}]}", id);
        assertThat(trend("1").title()).isEqualTo("执行次数（最新一天）");
    }

    @Test
    void aDatasetThatIsNotFollowedOrOnlyListsCannotHaveATrendWithoutDates() throws Exception {
        Data plain =
                data(
                        "9",
                        "部门表",
                        List.of(),
                        "{\"dimensionList\":[{\"id\":\"91\",\"name\":\"区域\",\"groupType\":\"d\",\"deType\":0}],\"quotaList\":[{\"id\":\"-1\",\"name\":\"记录数*\",\"groupType\":\"q\",\"deType\":2,\"summary\":\"count\"}]}");
        choose(plain, users);
        refuses("日期", "{\"add\":[{\"type\":\"indicator-trend\",\"dataset\":\"部门表\"}]}");
        // A list counted by the day is about who is new.
        edit("{\"add\":[{\"type\":\"indicator-trend\",\"dataset\":\"用户维表\"}]}");
        assertThat(trend("2").title()).contains("新增");
    }

    // ---- its data ----

    @Test
    void comparisonsAreAskedForInTheSameRequestAndReadByName() throws Exception {
        choose(tasks);
        rules();
        JsonNode view = page().path("canvasViewInfo").path(trend("1").id());
        ObjectNode ask = DataEaseIndicatorTrend.lines(view);
        assertThat(ask.path("type").asText()).isEqualTo("line");
        assertThat(ask.path("yAxis")).hasSize(4 * 3);
        assertThat(ask.at("/yAxis/4/compareCalc/type").asText()).isEqualTo("day_mom");
        assertThat(DataEaseIndicatorTrend.totals(view)).isNull();

        ObjectNode answer = json.createObjectNode();
        var points = answer.putArray("data");
        for (JsonNode f : ask.path("yAxis"))
            for (int day = 5; day <= 24; day++) {
                ObjectNode p = points.addObject();
                p.put("name", "2026-12-%02d".formatted(day));
                p.put("value", day == 24 ? 1 : 100 + day);
                p.put("category", f.path("chartShowName").asText());
                p.putArray("quotaList").addObject().put("id", f.path("id").asText());
            }
        assertThat(DataEaseIndicatorTrend.missing(view, answer)).isEmpty();
        Map<String, Object> out = new LinkedHashMap<>();
        DataEaseIndicatorTrend.answer(view, answer, null, out);
        assertThat((List<?>) out.get("rows")).hasSize(20);
        Map<?, ?> cell = (Map<?, ?>) ((List<?>) out.get("cells")).get(0);
        assertThat((List<?>) cell.get("compares")).hasSize(2);
        // A last day far below all others is probably still being loaded.
        assertThat(cell.get("late")).isEqualTo(true);

        // One line that stays out would put the others under the wrong name.
        for (int n = points.size() - 1; n >= 0; n--)
            if (points.get(n).path("category").asText().startsWith("__compare__month_yoy")
                    && points.get(n).at("/quotaList/0/id").equals(view.at("/yAxis/1/id")))
                points.remove(n);
        assertThat(DataEaseIndicatorTrend.missing(view, answer)).containsExactly("用户数");
    }

    @Test
    void sharesAreWrittenInPercentAndWeekendsExplained() {
        choose(tasks);
        rules();
        Item i = trend("1");
        List<List<Object>> rows = new ArrayList<>();
        for (int day = 1; day <= 24; day++) {
            boolean weekend = LocalDate.of(2026, 12, day).getDayOfWeek().getValue() > 5;
            rows.add(List.of("2026-12-%02d".formatted(day), weekend ? 5 : 100, 50, 0.9, 2));
        }
        var looks = DataEaseIndicatorTrend.looks(i, Map.of("rows", rows));
        assertThat(looks.percent()).containsExactly("成功率");
        assertThat(looks.uneven()).containsExactly("任务数量");
        assertThat(looks.notes()).containsOnlyKeys("任务数量", "成功率");
        // 90 is no share, whatever its name says.
        rows.add(List.of("2026-12-25", 100, 50, 90, 2));
        assertThat(DataEaseIndicatorTrend.looks(i, Map.of("rows", rows)).percent()).isEmpty();
    }
}
