package io.agentscope.dataagent.dataset.dataease;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.agentscope.dataagent.dataset.DatasetException;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Filter;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Measure;
import io.agentscope.dataagent.dataset.dataease.DataEaseOutline.Item;
import io.agentscope.dataagent.dataset.dataease.DataEaseOutliner.Data;
import io.agentscope.dataagent.dataset.dataease.DataEaseOutliner.Scope;
import io.agentscope.dataagent.dataset.dataease.DataEaseReading.Aid;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * What people can ask for, in one place: the assistant's instructions, the sentences the page
 * offers, the reasons why something is greyed out, and the questions the assistant is tested with
 * all come from here. A sentence that needs nothing filled in carries the change it stands for,
 * and that change has been put through the outline's own rules before it is offered: what the page
 * recommends is never refused afterwards.
 */
final class DataEaseAbilities {
    /** Where a sentence stands in the list. */
    enum Kind {
        CHART("图和数据"),
        READING("读数"),
        DATA("筛选和时间"),
        PAGE("整页");

        final String label;

        Kind(String label) {
            this.label = label;
        }
    }

    enum Ability {
        ADD(Kind.CHART, "加图"),
        TYPE(Kind.CHART, "换图的类型"),
        LIMIT(Kind.CHART, "只看前几名"),
        SORT(Kind.CHART, "排序（从大到小、从小到大、按先后）"),
        SPLIT(Kind.CHART, "按第二个字段拆分"),
        CELLS(Kind.CHART, "指标趋势图（核心指标带走势、日环比、月同比）"),
        COMPARE(Kind.CHART, "环比和同比"),
        MEASURE(Kind.CHART, "加指标、换指标"),
        TITLE(Kind.CHART, "改标题"),
        COLOR(Kind.CHART, "换这张图的颜色，或只换其中一类的颜色"),
        AVERAGE(Kind.READING, "平均线"),
        EXTREMES(Kind.READING, "标出最高和最低点"),
        TARGET(Kind.READING, "目标线"),
        AXIS(Kind.READING, "固定坐标轴的最大最小值"),
        DUAL(Kind.READING, "柱线组合图（双轴）"),
        NUMBERS(Kind.READING, "写出每个数值"),
        PLACES(Kind.READING, "保留几位小数"),
        FILTER(Kind.DATA, "单图筛选（只看某些取值）"),
        DAYS(Kind.DATA, "单图固定近 7 天或近 30 天"),
        GRANULARITY(Kind.DATA, "按天、周、月、季、年看"),
        PERIOD(Kind.PAGE, "页面默认时间"),
        THEME(Kind.PAGE, "换整页外观"),
        PALETTE(Kind.PAGE, "换整页配色"),
        LAYOUT(Kind.PAGE, "换版式"),
        NAME(Kind.PAGE, "改仪表盘名称");

        final Kind kind;
        final String label;

        Ability(Kind kind, String label) {
            this.kind = kind;
            this.label = label;
        }
    }

    /** Once refused: an assistant that reads its own old answers has to be told. */
    private static final Set<Ability> NEWER =
            EnumSet.of(
                    Ability.SORT,
                    Ability.SPLIT,
                    Ability.CELLS,
                    Ability.COMPARE,
                    Ability.AVERAGE,
                    Ability.EXTREMES,
                    Ability.TARGET,
                    Ability.AXIS,
                    Ability.DUAL,
                    Ability.NUMBERS,
                    Ability.PLACES,
                    Ability.FILTER,
                    Ability.DAYS,
                    Ability.GRANULARITY,
                    Ability.COLOR,
                    Ability.THEME,
                    Ability.PALETTE,
                    Ability.LAYOUT);

    /**
     * What cannot be done by talking.
     *
     * @param instead what comes closest and can be done, null when nothing does
     * @param where the editor's own setting for it; null when it has none
     */
    record Limit(String what, String instead, String where) {}

    static final List<Limit> LIMITS =
            List.of(
                    new Limit("近 7 天和近 30 天以外的时间范围", "从这两种里选一种", "点页面上的查询组件，改它的默认值"),
                    new Limit("两个指标相除（如人均、转化率）", null, "先在数据集里新建计算字段"),
                    new Limit("占比、累计值", "看构成可以用环形图", "指标下拉菜单里的“快速计算”"),
                    new Limit("按周或按季的环比、同比", "改成按月的环比", null),
                    new Limit("单个数字的指标卡上直接放环比、同比", "换成指标趋势图，数字下面就有", null),
                    new Limit("累计总数的环比、同比", "改看每月新增", null),
                    new Limit("周同比（和上周同一天比）", "看日环比或月同比", null),
                    new Limit("涨跌标红绿", null, "“样式”栏里的“条件样式”"),
                    new Limit("指标趋势图里小走势线上的平均线、目标线、最高最低点和刻度", "加到下面的大趋势图", null),
                    new Limit("一张图里放两个数据集的指标", "每个数据集各一张，并排放", null),
                    new Limit("按统计结果筛选（如只看超过 100 次的部门）", "只看前几名", "图表“数据”栏里的“过滤器”"),
                    new Limit("条件颜色（如低于目标标红）", "加一条目标线", "“高级”栏里的“条件样式设置”"),
                    new Limit("单独改某张图的字体、数字单位和背景", "换整页外观", "“样式”栏"),
                    new Limit("单独移动或缩放某张图", "和旁边的图对调位置，或者换版式", "直接拖动图的边框"),
                    new Limit("改平均线、目标线的颜色和粗细", null, "“高级”栏里的“辅助线设置”"),
                    new Limit("按星期几、按一天中的时段汇总", null, "先在数据集里新建计算字段"),
                    new Limit("漏斗、雷达、词云、地图等没有列出的图", null, "图表的类型选择里直接换"),
                    new Limit("图之间联动、点击跳转", null, "“高级”栏里的“联动设置”“跳转设置”"),
                    new Limit("趋势预测", null, null),
                    new Limit("三个以上的纵轴", "分成几张图", null));

    // ---- what the assistant is told ----

    /** One line for every turn: what can be done, whatever was said about it before. */
    static String now() {
        return NEWER.stream().map(a -> a.label).collect(Collectors.joining("、"));
    }

    static final String READING_PROMPT =
            """
            - 读数：和其他属性一样写在这张图里，一句话提了几项就一起写，平台逐项检查，能做的做，做不到的在 refused 里说明原因。
              "axis":{"min":0,"max":2000} 固定纵轴范围（条形图是横轴），只说了一头就只写一头；"axis":{} 恢复自动。柱状图、面积图、条形图要从 0 开始，范围要包得住现有数据。
              "extremes":true 标出最高和最低点，false 去掉。自助报表里这是同一个开关：用户只说最高或只说最低时照样写 true，并在回复里说明另一个也会标出来；用户明说只要其中一个、不要另一个时做不到，图保持原样。
              "average":["使用人数"] 给这个指标加平均线，[] 去掉。线名由平台写，如“日均”“前 10 平均”。
              "targets":[{"value":1500,"name":"目标"}] 加目标线，最多 2 条；会替换原有的，要保留的一起写上，[] 去掉。
              目标是多少只能用用户说过的数。用户没说数值时不要写 targets，也不要自己估一个，请用户给一个数；这是唯一可以追问的事。
              "numbers":true 在每根柱子、每个点旁写出数值，false 不写；每张图都适用的规则由平台判断。
              "places":0～4 是这张图数值的小数位，-1 恢复自动。比率自动写成百分比，平均值自动保留两位，用户没提就不要写。
              双轴写 "type":"chart-mix"：按日期分组，measures 正好 2 个，第一个用左轴画柱子，第二个用右轴画线。右轴的范围写 "axisRight"，右轴的目标线在 targets 里写 "axis":"right"。
              只在用户说“双轴”“放到右轴”这类话时才用双轴，自己拟大纲时不要用；取消双轴就把 type 改回 line 或 bar。
              refused 里说明了原因的，照实转告，有替代做法就一起说，不要换个数再试。平台说会误导人的设置，不要让用户去自助报表里手动设。
              这种图加不了的，不要自己换图的类型去凑：用户没说换类型就保持原样，只告诉他“换成柱状图就能加”，由他决定。
            """
                    .stripTrailing();

    static String limitsPrompt() {
        return LIMITS.stream()
                .map(
                        l ->
                                "- "
                                        + l.what()
                                        + "。"
                                        + (l.instead() == null ? "" : "可以改为：" + l.instead() + "。")
                                        + (l.where() != null
                                                ? "自助报表的编辑器里能手动设：" + l.where() + "。"
                                                : l.instead() == null ? "自助报表里也没有这个设置。" : ""))
                .collect(Collectors.joining("\n"));
    }

    // ---- what the page offers ----

    /** Marks what people have to fill in. */
    static final String SLOT = "___";

    /**
     * One sentence people can say.
     *
     * @param edit the change it stands for; null when something has to be filled in first, or when
     *     it cannot be done
     * @param why why it cannot be done for this chart; null when it can
     * @param rank the smaller, the more it is missing here; 0 for sentences that are only listed
     */
    record Ask(Ability ability, String say, Map<String, Object> edit, String why, int rank) {}

    /**
     * The page as it is now, in the outline's words also when the dashboard exists.
     *
     * @param unread charts with conditions the platform cannot read
     */
    record Page(
            DataEaseOutline outline,
            String theme,
            String layout,
            String palette,
            Set<String> unread) {}

    private static final int RECOMMENDED = 3;
    private static final int MANY_GROUPS = 15;
    private static final int APART = 10;
    private static final String UNTOUCHED = "试";

    private final ObjectMapper json;
    private final Page page;
    private final DataEaseOutline outline;
    private final Map<String, Data> data = new LinkedHashMap<>();
    private final LocalDate today;
    private final Supplier<DataEaseOutliner> rules;
    private final BiFunction<DataEaseOutline, String, Map<String, Object>> reader;
    private final List<Ask> asks = new ArrayList<>();

    /**
     * @param rules fresh rules for one change, as they apply to a click on the page
     * @param reader reads one chart of an outline as it would be drawn
     */
    DataEaseAbilities(
            ObjectMapper json,
            Page page,
            List<Data> data,
            LocalDate today,
            Supplier<DataEaseOutliner> rules,
            BiFunction<DataEaseOutline, String, Map<String, Object>> reader) {
        this.json = json;
        this.page = page;
        this.outline = page.outline();
        for (Data d : data) this.data.put(d.id(), d);
        this.today = today;
        this.rules = rules;
        this.reader = reader;
    }

    /** Everything to say about the page, a dataset or a chart: usable sentences first. */
    List<Ask> asks(Scope scope) {
        asks.clear();
        Item i = scope.chartId() == null ? null : outline.item(scope.chartId());
        if (i != null) aboutChart(i, data.get(i.dataset()));
        else aboutPage(scope.datasetId());
        aboutLooks(i == null);
        List<Ask> out = new ArrayList<>(asks);
        out.sort(
                Comparator.comparing((Ask a) -> a.ability().kind)
                        .thenComparing(a -> a.why() != null));
        return out;
    }

    /** The few most worth saying: no ability twice, and from different corners if possible. */
    static List<Ask> recommended(List<Ask> all) {
        List<Ask> ranked =
                all.stream()
                        .filter(a -> a.rank() > 0 && a.why() == null)
                        .sorted(Comparator.comparingInt(Ask::rank))
                        .toList();
        List<Ask> out = new ArrayList<>();
        Set<Object> taken = new HashSet<>();
        for (Ask a : ranked)
            if (out.size() < RECOMMENDED && !taken.contains(a.ability().kind)) {
                taken.add(a.ability().kind);
                taken.add(a.ability());
                out.add(a);
            }
        for (Ask a : ranked) if (out.size() < RECOMMENDED && taken.add(a.ability())) out.add(a);
        out.sort(Comparator.comparingInt(Ask::rank));
        return out;
    }

    /** Why a chart cannot have each of the reading aids; null for those it can have. */
    static Map<String, String> aids(Data d, Item i) {
        Map<String, String> out = new LinkedHashMap<>();
        DataEaseReading.Shape shape = DataEaseOutliner.shape(d, i);
        for (Aid aid : Aid.values())
            out.put(
                    aid.name().toLowerCase(java.util.Locale.ROOT),
                    DataEaseReading.unable(aid, shape));
        return out;
    }

    // ---- one chart ----

    private void aboutChart(Item i, Data d) {
        if (d == null) return;
        boolean dated = dated(d, i);
        List<Double> tops = tops(i);
        types(i, d, dated);
        if (i.trend() != null) cells(i);
        else {
            limits(i, d, dated);
            sorts(i, d, dated);
            splits(i, d, dated);
            compares(i, dated);
        }
        if (!i.measures().isEmpty()) {
            slot(Ability.MEASURE, 0, "把指标换成 " + SLOT, null);
            slot(Ability.MEASURE, 0, "再加一个指标 " + SLOT, moreMeasures(i));
        }
        slot(Ability.TITLE, 90, "标题改成 " + SLOT, null);
        colors(i);
        reading(i, d, dated, tops);
        filters(i, d);
        times(i, d);
        granularities(i, d, dated);
    }

    private void colors(Item i) {
        if (i.type().startsWith("table")) {
            refused(Ability.COLOR, "换颜色", "表格没有图形颜色，可以换整页外观");
            return;
        }
        boolean parts =
                i.series() != null
                        || i.type().startsWith("pie")
                        || i.trend() == null && i.measures().size() > 1;
        if (!parts) {
            direct(Ability.COLOR, 0, "换成绿色", update(i, "color", "绿色"));
            direct(Ability.COLOR, 0, "换成橙色", update(i, "color", "橙色"));
        } else {
            direct(Ability.COLOR, 0, "配色换成森林", update(i, "color", DataEasePalette.FOREST.id()));
            if (i.series() == null && !i.type().startsWith("pie"))
                direct(
                        Ability.COLOR,
                        0,
                        "「" + DataEaseReading.key(i.measures().get(0)) + "」换成红色",
                        update(
                                i,
                                "colorOf",
                                Map.of(DataEaseReading.key(i.measures().get(0)), "红色")));
            else slot(Ability.COLOR, 0, "把 " + SLOT + " 换成红色", null);
        }
        if (i.paint() != null) direct(Ability.COLOR, 0, "颜色跟随整页", update(i, "color", ""));
    }

    private static final Map<String, String> TYPES = new LinkedHashMap<>();

    static {
        TYPES.put("line", "折线图");
        TYPES.put("bar", "柱状图");
        TYPES.put("bar-horizontal", "条形图");
        TYPES.put("pie-donut", "环形图");
        TYPES.put("table-normal", "汇总表");
        TYPES.put("indicator", "指标卡");
        TYPES.put(DataEaseIndicatorTrend.TYPE, "指标趋势图");
    }

    private void types(Item i, Data d, boolean dated) {
        String plain = DataEaseSeries.plain(i.type());
        Integer groups = i.dimensions().isEmpty() ? null : groups(d, i.dimensions().get(0));
        TYPES.forEach(
                (type, name) -> {
                    // Sharing one axis again is a sentence of its own, among the reading aids.
                    if (type.equals(plain) || DataEaseDualAxis.is(i.type()) && type.equals("line"))
                        return;
                    int rank = 0;
                    if (DataEaseIndicatorTrend.is(type) && "indicator".equals(plain)) rank = 32;
                    if ("bar".equals(type) && "table-normal".equals(plain)) rank = 40;
                    if ("pie-donut".equals(type)
                            && !dated
                            && plain.startsWith("bar")
                            && i.measures().size() == 1
                            && groups != null
                            && groups <= DataEaseOutliner.PIE_VALUES) rank = 60;
                    direct(Ability.TYPE, rank, "换成" + name, update(i, "type", type));
                });
    }

    private void limits(Item i, Data d, boolean dated) {
        if (i.dimensions().isEmpty() || i.series() != null || "table-info".equals(i.type())) return;
        if (dated) {
            refused(Ability.LIMIT, "只看前 10 名", "按日期画的图不能只看前几名，可以改时间范围");
            return;
        }
        Integer groups = groups(d, i.dimensions().get(0));
        for (int n : List.of(5, 10)) {
            if (Integer.valueOf(n).equals(i.limit())) continue;
            boolean crowded = i.limit() == null && groups != null && groups > MANY_GROUPS;
            direct(
                    Ability.LIMIT,
                    n == 10 && crowded ? 20 : 0,
                    "只看前 " + n + " 名",
                    update(i, "limit", n));
        }
        if (i.limit() != null) direct(Ability.LIMIT, 0, "全部显示", update(i, "limit", 0));
    }

    private void sorts(Item i, Data d, boolean dated) {
        if (dated || i.dimensions().isEmpty()) return;
        if ("table-info".equals(i.type())) {
            i.dimensions().stream()
                    .filter(d::date)
                    .findFirst()
                    .ifPresent(
                            c -> {
                                boolean newest =
                                        i.sort() != null && "desc".equals(i.sort().order());
                                direct(
                                        Ability.SORT,
                                        0,
                                        newest ? "最早的排在前面" : "最新的排在前面",
                                        update(i, "sort", sort(c, newest ? "asc" : "desc")));
                            });
            return;
        }
        if (i.measures().isEmpty()) return;
        String by = i.measures().get(0).field();
        // An order somebody wrote is not the one the groups have by themselves.
        boolean own =
                DataEaseOutliner.inOrder(d, i.dimensions(), i.sort())
                        && (!i.sort().inSequence() || DataEaseOutliner.open(i));
        String group = i.dimensions().get(0);
        // A scale ranked by size is what people stumble over first.
        if (!own && d.profile().inOrder(group) != null)
            direct(
                    Ability.SORT,
                    i.limit() == null ? 15 : 0,
                    "按「" + group + "」的先后排",
                    update(i, "sort", sort(group, DataEaseDashboardSpec.Sort.SEQUENCE)));
        boolean down = !own && i.sort() != null && "desc".equals(i.sort().order());
        if (!down) direct(Ability.SORT, 0, "从大到小排", update(i, "sort", sort(by, "desc")));
        if (own || down) direct(Ability.SORT, 0, "从小到大排", update(i, "sort", sort(by, "asc")));
    }

    private static Map<String, String> sort(String field, String order) {
        return Map.of("field", field, "order", order);
    }

    private void splits(Item i, Data d, boolean dated) {
        if (i.series() != null) {
            direct(Ability.SPLIT, 0, "不按「" + i.series() + "」拆分", update(i, "series", ""));
            return;
        }
        if (!DataEaseSeries.possible(i.type())) return;
        Integer groups = i.dimensions().isEmpty() ? null : groups(d, i.dimensions().get(0));
        boolean few = dated || groups != null && groups <= DataEaseSeries.GROUPS;
        List<String> fields =
                categories(d, 2, DataEaseSeries.PARTS).stream()
                        .filter(f -> !i.dimensions().contains(f))
                        .limit(2)
                        .toList();
        for (String f : fields)
            direct(
                    Ability.SPLIT,
                    few && f.equals(fields.get(0)) ? 50 : 0,
                    "按「" + f + "」拆开看",
                    update(i, "series", f));
        if (fields.isEmpty())
            refused(Ability.SPLIT, "按另一个字段拆开看", "没有不超过 " + DataEaseSeries.PARTS + " 个分类的其他字段");
    }

    /** What the cells of an indicator trend show. */
    private void cells(Item i) {
        var now = i.trend();
        boolean total = DataEaseIndicatorTrend.TOTAL.equals(now.value());
        String latest =
                DataEaseIndicatorTrend.covers(
                        new DataEaseDashboardSpec.Trend(DataEaseIndicatorTrend.LATEST, null),
                        i.granularity(),
                        null);
        if (total)
            direct(
                    Ability.CELLS,
                    15,
                    "大数改看" + latest + "，并显示对比",
                    update(i, "value", DataEaseIndicatorTrend.LATEST));
        else {
            direct(
                    Ability.CELLS,
                    44,
                    "大数改看所选时间的合计",
                    update(i, "value", DataEaseIndicatorTrend.TOTAL));
            for (String c : DataEaseIndicatorTrend.possible(i.granularity())) {
                if (now.compares().contains(c)) continue;
                boolean room = now.compares().size() < DataEaseIndicatorTrend.COMPARES;
                List<String> all = new ArrayList<>(now.compares());
                if (!room) all.remove(all.size() - 1);
                all.add(c);
                direct(
                        Ability.CELLS,
                        now.compares().isEmpty() ? 18 : 0,
                        room
                                ? "加上" + DataEaseIndicatorTrend.name(c)
                                : "对比换成" + DataEaseIndicatorTrend.names(all),
                        update(i, "compares", all));
            }
            if (!now.compares().isEmpty())
                direct(Ability.CELLS, 0, "不要对比", update(i, "compares", List.of()));
        }
        if (i.measures().size() > 1) slot(Ability.MEASURE, 0, "去掉指标 " + SLOT, null);
    }

    /** What the big number and the comparisons can be, for the settings beside the page. */
    static Map<String, Object> cellChoices(Item i) {
        List<Map<String, Object>> compares = new ArrayList<>();
        for (String c : DataEaseIndicatorTrend.possible(i.granularity())) {
            Map<String, Object> one = new LinkedHashMap<>();
            one.put("kind", c);
            one.put("label", DataEaseIndicatorTrend.name(c));
            compares.add(one);
        }
        return Map.of("compares", compares, "most", DataEaseIndicatorTrend.COMPARES);
    }

    private void compares(Item i, boolean dated) {
        if (i.measures().isEmpty() || "indicator".equals(i.type())) return;
        Measure m = i.measures().get(0);
        if (i.measures().stream().anyMatch(x -> x.compare() != null)) {
            List<Object> plain = new ArrayList<>();
            for (Measure x : i.measures()) plain.add(measure(x, null));
            direct(Ability.COMPARE, 0, "改回看原值", update(i, "measures", plain));
        } else if (!dated) refused(Ability.COMPARE, "改看环比", "这张图没有按时间画");
        else
            for (String[] c : new String[][] {{"mom", "改看环比"}, {"yoy", "改看同比"}})
                direct(
                        Ability.COMPARE,
                        "mom".equals(c[0]) && "month".equals(i.granularity()) ? 45 : 0,
                        c[1],
                        update(i, "measures", List.of(measure(m, c[0]))));
    }

    private static String moreMeasures(Item i) {
        if (DataEaseDualAxis.is(i.type())) return "柱线组合图正好放 2 个指标";
        if (i.series() != null) return "按字段拆分的图只能放 1 个指标";
        if (i.trend() != null)
            return i.measures().size() < DataEaseIndicatorTrend.MEASURES
                    ? null
                    : "已经有 " + DataEaseIndicatorTrend.MEASURES + " 个指标，再多就看不清";
        String plain = DataEaseSeries.plain(i.type());
        return Set.of("line", "area", "bar", "bar-horizontal", "table-normal").contains(plain)
                ? null
                : "这种图只能放 1 个指标";
    }

    // ---- reading aids ----

    private void reading(Item i, Data d, boolean dated, List<Double> tops) {
        DataEaseReading.Shape shape = DataEaseOutliner.shape(d, i);
        var had = i.reading();
        boolean bare = had.average().isEmpty() && had.targets().isEmpty();
        // Averages.
        String no = DataEaseReading.unable(Aid.AVERAGE, shape);
        if (no != null) refused(Ability.AVERAGE, "加平均线", no);
        else
            for (Measure m : i.measures()) {
                String key = DataEaseReading.key(m);
                if (had.average().contains(key)) continue;
                List<String> all = new ArrayList<>(shape.dual() ? had.average() : List.of());
                all.add(key);
                direct(
                        Ability.AVERAGE,
                        had.average().isEmpty() ? dated ? 30 : 44 : 0,
                        i.measures().size() == 1 ? "加平均线" : "给「" + key + "」加平均线",
                        update(i, "average", all));
            }
        if (!had.average().isEmpty())
            direct(Ability.AVERAGE, 0, "去掉平均线", update(i, "average", List.of()));
        // The highest and the lowest.
        if (had.extremes()) direct(Ability.EXTREMES, 0, "不标最高和最低点", update(i, "extremes", false));
        else
            option(
                    Ability.EXTREMES,
                    dated ? bare ? 35 : 28 : 0,
                    "标出最高和最低点",
                    update(i, "extremes", true),
                    DataEaseReading.unable(Aid.EXTREMES, shape));
        // Every number, and how long it is.
        boolean written = DataEaseReading.written(had, shape);
        option(
                Ability.NUMBERS,
                0,
                written ? "不写每个数值" : "写出每个数值",
                update(i, "numbers", !written),
                DataEaseReading.unable(Aid.NUMBERS, shape));
        no = DataEaseReading.unable(Aid.PLACES, shape);
        if (no != null) refused(Ability.PLACES, "不要小数", no);
        else {
            for (int places : List.of(0, 1))
                if (had.places() == null || had.places() != places)
                    direct(
                            Ability.PLACES,
                            0,
                            places == 0 ? "不要小数" : "保留 1 位小数",
                            update(i, "places", places));
            if (had.places() != null) direct(Ability.PLACES, 0, "小数位恢复自动", update(i, "places", -1));
        }
        // Targets.
        no = DataEaseReading.unable(Aid.TARGET, shape);
        if (no == null && had.targets().size() >= DataEaseReading.TARGETS)
            no = "已经有 " + had.targets().size() + " 条目标线，再多就看不清";
        slot(
                Ability.TARGET,
                dated && had.targets().isEmpty() ? 48 : 0,
                had.targets().isEmpty() ? "加一条目标线，数值是 " + SLOT : "再加一条目标线，数值是 " + SLOT,
                no);
        if (!had.targets().isEmpty())
            direct(Ability.TARGET, 0, "去掉目标线", update(i, "targets", List.of()));
        // Bounds.
        no = DataEaseReading.unable(Aid.AXIS, shape);
        for (boolean right : shape.dual() ? List.of(false, true) : List.of(false)) {
            String axis = DataEaseReading.axisName(shape, right);
            if (right && no != null) continue;
            slot(Ability.AXIS, 0, axis + "最大值设为 " + SLOT, no);
            if ((right ? had.axisRight() : had.axis()) != null)
                direct(
                        Ability.AXIS,
                        0,
                        axis + "恢复自动",
                        update(i, right ? "axisRight" : "axis", Map.of()));
        }
        dual(i, shape, dated, tops);
    }

    private void dual(Item i, DataEaseReading.Shape shape, boolean dated, List<Double> tops) {
        if (shape.dual()) {
            direct(Ability.DUAL, 0, "不要双轴，共用一个纵轴", update(i, "type", "line"));
            return;
        }
        if (i.measures().size() == 2) {
            boolean apart =
                    tops != null
                            && tops.size() == 2
                            && Math.max(tops.get(0), tops.get(1))
                                    >= APART * Math.max(1e-9, Math.min(tops.get(0), tops.get(1)));
            option(
                    Ability.DUAL,
                    apart ? 10 : 0,
                    "把「" + DataEaseReading.key(i.measures().get(1)) + "」放到右轴",
                    update(i, "type", DataEaseDualAxis.TYPE),
                    DataEaseReading.unable(Aid.DUAL, shape));
            return;
        }
        // With a second measure it would do; anything else in the way is said now.
        List<Measure> two = i.measures().isEmpty() ? List.of() : i.measures();
        if (two.size() == 1) two = List.of(two.get(0), two.get(0));
        slot(
                Ability.DUAL,
                0,
                "再加一个指标 " + SLOT + "，放到右轴",
                DataEaseReading.unable(
                        Aid.DUAL,
                        new DataEaseReading.Shape(
                                shape.type(),
                                shape.split(),
                                dated,
                                shape.granularity(),
                                shape.limit(),
                                two)));
    }

    // ---- conditions and time ----

    private void filters(Item i, Data d) {
        String no = page.unread().contains(i.id()) ? "有人在自助报表里给它设了平台读不懂的过滤条件，请在自助报表里改" : null;
        List<Filter> own = i.filter().stream().filter(f -> !days(f)).toList();
        List<String> fields =
                categories(d, 2, DataEaseDatasetProfile.MANY).stream()
                        .filter(f -> own.stream().noneMatch(x -> x.field().equals(f)))
                        .limit(2)
                        .toList();
        for (String f : fields)
            slot(
                    Ability.FILTER,
                    own.isEmpty() && f.equals(fields.get(0)) ? 42 : 0,
                    "只看「" + f + "」是 " + SLOT + " 的",
                    no);
        if (fields.isEmpty() && own.isEmpty()) slot(Ability.FILTER, 0, "只看 " + SLOT + " 的数据", no);
        if (!own.isEmpty() && no == null)
            direct(
                    Ability.FILTER,
                    0,
                    "去掉筛选条件",
                    update(
                            i,
                            "filter",
                            i.filter().stream().filter(DataEaseAbilities::days).toList()));
    }

    private void times(Item i, Data d) {
        DataEaseDateLink link = link(d);
        if (!link.linkable()) {
            refused(Ability.DAYS, "这张图只看近 7 天", link.reason());
            return;
        }
        List<Object> own = new ArrayList<>(i.filter().stream().filter(f -> !days(f)).toList());
        for (int n : List.of(7, 30)) {
            List<Object> with = new ArrayList<>(own);
            with.add(
                    Map.of(
                            "field",
                            link.field(),
                            "op",
                            "recent",
                            "values",
                            List.of(String.valueOf(n))));
            direct(
                    Ability.DAYS,
                    n == 7 && i.kpi() && i.dateFilter() ? 55 : 0,
                    "这张图只看近 " + n + " 天",
                    update(i, "filter", with));
        }
        if (!i.dateFilter())
            option(
                    Ability.DAYS,
                    0,
                    "这张图跟着页面日期变化",
                    update(i, "dateFilter", true),
                    outline.dateFilter().enabled() ? null : "页面没有放日期筛选");
        else direct(Ability.DAYS, 0, "这张图显示全部时间", update(i, "dateFilter", false));
    }

    private void granularities(Item i, Data d, boolean dated) {
        if (!dated) {
            if (!i.dimensions().isEmpty()) refused(Ability.GRANULARITY, "改成按周看", "这张图没有按时间画");
            return;
        }
        String now = i.granularity() == null ? "day" : i.granularity();
        for (String g : List.of("day", "week", "month", "quarter", "year"))
            if (!g.equals(now))
                direct(
                        Ability.GRANULARITY,
                        g.equals("month") && now.equals("day") && !i.dateFilter() ? 52 : 0,
                        "改成" + DataEaseWords.every(g).replaceFirst("^每", "按") + "看",
                        update(i, "granularity", g));
    }

    // ---- the page ----

    private void aboutPage(String datasetId) {
        List<Data> here =
                data.values().stream()
                        .filter(d -> datasetId == null || d.id().equals(datasetId))
                        .toList();
        int rank = 20;
        for (Data d : here)
            for (DataEaseOutliner.Suggestion s : rules.get().suggest(outline, d.id())) {
                // On a page of many datasets one idea for each is enough.
                direct(
                        Ability.ADD,
                        rank++,
                        "加一张「" + s.title() + "」",
                        Map.of("add", List.of(s.add())));
                if (here.size() > 1) break;
            }
        List<Object> trends = new ArrayList<>();
        for (Data d : here) {
            List<Item> own = outline.of(d.id());
            if (own.stream().anyMatch(i -> i.trend() != null)
                    || own.stream().noneMatch(i -> i.kpi() && i.filter().isEmpty())) continue;
            if (DataEaseRuleOutline.trending(d, link(d)))
                trends.add(Map.of("type", DataEaseIndicatorTrend.TYPE, "dataset", d.id()));
        }
        if (!trends.isEmpty()) direct(Ability.CELLS, 12, "把核心指标换成带走势和对比的", Map.of("add", trends));
        slot(Ability.ADD, 70, "加一张图，看 " + SLOT, null);
        if (datasetId == null && outline.charts().size() > 6)
            slot(Ability.ADD, 0, "精简到 " + SLOT + " 张图", null);
        List<Item> mine =
                outline.charts().stream()
                        .filter(i -> datasetId == null || i.dataset().equals(datasetId))
                        .filter(i -> data.containsKey(i.dataset()))
                        .toList();
        List<Object> marks = new ArrayList<>();
        List<Object> averages = new ArrayList<>();
        for (Item i : mine) {
            Data d = data.get(i.dataset());
            if (!dated(d, i)) continue;
            var shape = DataEaseOutliner.shape(d, i);
            if (!i.reading().extremes() && DataEaseReading.unable(Aid.EXTREMES, shape) == null)
                marks.add(change(i, "extremes", true));
            // The plain row count has to be replaced first, which is looked into chart by chart.
            if (i.reading().average().isEmpty()
                    && DataEaseReading.unable(Aid.AVERAGE, shape) == null
                    && i.measures().stream()
                            .noneMatch(m -> DataEaseProfiles.ROWS.equals(m.field())))
                averages.add(
                        change(i, "average", List.of(DataEaseReading.key(i.measures().get(0)))));
        }
        if (!marks.isEmpty())
            direct(
                    Ability.EXTREMES,
                    30,
                    marks.size() == 1 ? "给趋势图标出最高和最低点" : "给 " + marks.size() + " 张趋势图标出最高和最低点",
                    Map.of("update", marks));
        if (!averages.isEmpty())
            direct(
                    Ability.AVERAGE,
                    40,
                    averages.size() == 1 ? "给趋势图加平均线" : "给 " + averages.size() + " 张趋势图加平均线",
                    Map.of("update", averages));
        here.stream()
                .flatMap(d -> categories(d, 2, DataEaseDatasetProfile.MANY).stream())
                .findFirst()
                .ifPresent(
                        f ->
                                slot(
                                        Ability.FILTER,
                                        mine.isEmpty() ? 0 : 60,
                                        "每张图都只看「" + f + "」是 " + SLOT + " 的",
                                        null));
    }

    /** Settings of the whole page; those to fill in only when the words are about the page. */
    private void aboutLooks(boolean whole) {
        var period = outline.dateFilter();
        for (int n : List.of(7, 30)) {
            boolean now =
                    period.enabled()
                            && Integer.valueOf(n).equals(period.recent())
                            && !"month".equals(period.unit());
            if (now) continue;
            option(
                    Ability.PERIOD,
                    whole ? 35 : 0,
                    "页面默认看近 " + n + " 天",
                    Map.of("dateFilter", Map.of("recent", n)),
                    period.enabled() ? null : "页面没有放日期筛选");
        }
        for (DataEaseTheme t : DataEaseTheme.values())
            if (!t.label().equals(page.theme()))
                direct(
                        Ability.THEME,
                        whole && "blue".equals(t.id()) ? 45 : 0,
                        "外观换成" + t.label(),
                        Map.of("theme", t.id()));
        for (DataEasePalette p : DataEasePalette.values())
            if (!p.label().equals(page.palette()))
                direct(
                        Ability.PALETTE,
                        0,
                        p == DataEasePalette.FOLLOW ? "配色跟随外观" : "整页配色换成" + p.label(),
                        Map.of("palette", p.id()));
        for (DataEaseLayout l : DataEaseLayout.values())
            if (!l.label().equals(page.layout()))
                option(
                        Ability.LAYOUT,
                        0,
                        "换成" + l.label() + "版式",
                        Map.of("layout", l.id()),
                        same(l));
        if (whole) slot(Ability.NAME, 0, "仪表盘名称改成 " + SLOT, null);
    }

    /** Why an arrangement would look like the plain one: no block has a chart to lead it. */
    private String same(DataEaseLayout l) {
        if (l == DataEaseLayout.OVERVIEW) return null;
        for (Data d : data.values()) {
            List<Item> drawn =
                    outline.of(d.id()).stream()
                            .filter(i -> !i.key() && !i.type().startsWith("table"))
                            .toList();
            for (Item i : drawn)
                if (l == DataEaseLayout.TREND
                        ? dated(d, i)
                        : !dated(d, i) && i.type().startsWith("bar") && drawn.size() > 1)
                    return null;
        }
        return l == DataEaseLayout.TREND ? "没有趋势图，换了也一样" : "没有能和别的图并排的条形图，换了也一样";
    }

    // ---- trying ----

    /** A sentence without a gap, offered only after the rules have accepted its change. */
    private void direct(Ability ability, int rank, String say, Map<String, Object> edit) {
        Map<String, Object> plain = plain(edit);
        String why;
        try {
            var result = rules.get().refusing(UNTOUCHED).apply(outline, read(plain), Scope.PAGE);
            why = result.refused().isEmpty() ? null : result.refused().get(0);
        } catch (DatasetException e) {
            // It is like that already: nothing to ask for.
            if (e.getMessage().contains("没有任何改动")) return;
            why = e.getMessage();
        }
        asks.add(
                why == null
                        ? new Ask(ability, say, plain, null, rank)
                        : new Ask(ability, say, null, reason(why), 0));
    }

    private void option(
            Ability ability, int rank, String say, Map<String, Object> edit, String why) {
        if (why == null) direct(ability, rank, say, edit);
        else refused(ability, say, why);
    }

    private void slot(Ability ability, int rank, String say, String why) {
        asks.add(new Ask(ability, say, null, why, why == null ? rank : 0));
    }

    private void refused(Ability ability, String say, String why) {
        asks.add(new Ask(ability, say, null, why == null ? "现在用不了" : why, 0));
    }

    /** The rules' words without the chart's name and what they say about the outline. */
    private String reason(String why) {
        String said = why.replace("（" + UNTOUCHED + "）", "");
        for (Item i : outline.charts())
            if (said.startsWith("「" + i.title() + "」"))
                return said.substring(i.title().length() + 2);
        return said;
    }

    /** As the page sends it back: only what is set. */
    private Map<String, Object> plain(Map<String, Object> edit) {
        JsonNode node = json.valueToTree(edit);
        prune(node);
        return json.convertValue(node, new TypeReference<LinkedHashMap<String, Object>>() {});
    }

    private static void prune(JsonNode node) {
        if (node instanceof ObjectNode o) o.properties().removeIf(e -> e.getValue().isNull());
        for (JsonNode child : node) prune(child);
    }

    private DataEaseOutlineEdit read(Map<String, Object> edit) {
        try {
            return DataEaseSpecReader.read(
                    json, json.writeValueAsString(edit), DataEaseOutlineEdit.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Map<String, Object> change(Item i, String key, Object value) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", i.id());
        out.put(key, value);
        return out;
    }

    private static Map<String, Object> update(Item i, String key, Object value) {
        return Map.of("update", List.of(change(i, key, value)));
    }

    private static Map<String, Object> measure(Measure m, String compare) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("field", m.field());
        out.put("agg", m.agg());
        out.put("compare", compare);
        return out;
    }

    // ---- what a chart shows ----

    private static boolean dated(Data d, Item i) {
        return !i.dimensions().isEmpty()
                && !"table-info".equals(i.type())
                && d.date(i.dimensions().get(0));
    }

    private static boolean days(Filter f) {
        return "recent".equals(f.op());
    }

    private DataEaseDateLink link(Data d) {
        var part = outline.part(d.id());
        return DataEaseDateLink.of(d.profile(), part == null ? null : part.dateField());
    }

    /** Different values of a field in the sample; null while unknown. */
    private static Integer groups(Data d, String field) {
        return d.profile().categories().get(field);
    }

    /** Fields worth choosing values of: no identifiers, no people, not mostly empty. */
    private static List<String> categories(Data d, int least, int most) {
        return d.profile().categories().entrySet().stream()
                .filter(e -> e.getValue() != null && e.getValue() >= least && e.getValue() <= most)
                .map(Map.Entry::getKey)
                .filter(f -> !DataEaseFieldRules.identifier(f) && !DataEaseFieldRules.person(f))
                .filter(f -> !d.profile().sparse().contains(f) && !d.date(f))
                .sorted(Comparator.comparingInt(f -> d.profile().categories().get(f)))
                .toList();
    }

    /** The largest number of each measure on the chart; null when it is not worth a look. */
    private List<Double> tops(Item i) {
        if (i.trend() != null || i.measures().size() != 2 || page.unread().contains(i.id()))
            return null;
        Map<String, Object> chart;
        try {
            chart =
                    reader.apply(
                            outline.charts(
                                    List.of(
                                            i.with(
                                                    s ->
                                                            s.reading =
                                                                    DataEaseDashboardSpec.Reading
                                                                            .NONE))),
                            i.id());
        } catch (RuntimeException e) {
            return null;
        }
        if (chart == null
                || !(chart.get("columns") instanceof List<?> columns)
                || !(chart.get("rows") instanceof List<?> rows)) return null;
        double[] top = new double[columns.size()];
        for (Object r : rows)
            if (r instanceof List<?> row)
                for (int c = 0; c < Math.min(top.length, row.size()); c++)
                    if (row.get(c) instanceof Number n)
                        top[c] = Math.max(top[c], Math.abs(n.doubleValue()));
        List<Double> out = new ArrayList<>();
        for (int c = 0; c < top.length; c++)
            if (columns.get(c) instanceof Map<?, ?> m && "measure".equals(m.get("role")))
                out.add(top[c]);
        return out;
    }
}
