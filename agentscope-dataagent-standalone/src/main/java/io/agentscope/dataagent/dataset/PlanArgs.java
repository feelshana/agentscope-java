package io.agentscope.dataagent.dataset;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * spec169 (ADR0172): the structured plan of a {@code query_cube} call on a table with lookup.
 * The model writes which of the user's words means which listed name ({@code scope}), how to
 * split ({@code groupBy}), what it is analysing and what it assumed; the platform translates
 * the plan into the choice filters {@link RowQuery} already checks and leaves the rest of the
 * query to it. Analysis words never become conditions, so they need no basis in the table.
 */
final class PlanArgs {
    static final String SCOPE = "scope";
    static final String GROUP_BY = "groupBy";
    static final String ANALYSIS = "analysis";
    static final String ASSUMPTIONS = "assumptions";
    static final String SEPARATE = "separate";
    static final Set<String> KEYS = Set.of(SCOPE, GROUP_BY, ANALYSIS, ASSUMPTIONS, SEPARATE);

    private PlanArgs() {}

    /** One word of the user, the listed name it means and, optionally, the dimension holding it. */
    record Item(String mention, String column, String value) {}

    /** The translated query; {@code refusal} when the plan itself cannot be read. */
    record Plan(
            Map<String, Object> args,
            List<Item> scope,
            String analysis,
            String assumptions,
            String refusal) {}

    /** Whether the call is written as a plan. */
    static boolean planned(Map<String, Object> args) {
        return args != null && KEYS.stream().anyMatch(args::containsKey);
    }

    /** The query without the plan's own keys, for tables that do not take a plan. */
    static Map<String, Object> strip(Map<String, Object> args) {
        Map<String, Object> out = new LinkedHashMap<>(args);
        KEYS.forEach(out::remove);
        return out;
    }

    /** Translates scope into choice filters and groupBy into the table's dimensions. */
    static Plan read(Map<String, Object> args, List<CaliberRows.Dimension> dimensions) {
        Map<String, Object> out = strip(args);
        List<String> filters = new ArrayList<>(CaliberList.texts(args.get("filters")));
        List<Item> items = new ArrayList<>();
        Object raw = args.get(SCOPE);
        if (raw != null && !(raw instanceof List<?>))
            return refused(out, "scope 要写成数组，每项是 {mention: 用户原词, value: 清单名称, column: 维度（可省略）}。");
        for (Object o : raw == null ? List.of() : (List<?>) raw) {
            if (!(o instanceof Map<?, ?> m))
                return refused(out, "scope 的每一项写成 {mention: 用户原词, value: 清单名称}，不要写成字符串。");
            List<String> values = values(m.get("value"));
            String mention = text(m.get("mention"));
            String column = text(m.get("column"));
            if (values.isEmpty())
                return refused(
                        out,
                        "scope 的每一项都要写 value：本表“业务叫法”或“名称清单”里的原值，可以用 find_names 查。"
                                + (mention == null ? "" : "「" + mention + "」缺少 value。"));
            if (mention == null) mention = values.get(0);
            if (column != null) {
                CaliberRows.Dimension d = dimension(dimensions, column);
                if (d == null)
                    return refused(
                            out,
                            "本表没有维度「"
                                    + column
                                    + "」。可写的维度："
                                    + labels(dimensions)
                                    + "；不确定时省略 column，由平台按取值确定。");
                column = d.column();
            }
            items.add(new Item(mention, column, String.join("|", values)));
            filters.add(RowChoices.VALUE + ":eq:" + mention + "=" + String.join("|", values));
        }
        for (String other : CaliberList.texts(args.get(SEPARATE)))
            if (!other.isBlank()) filters.add(RowQuery.REST + ":in:" + other.strip());
        out.put("filters", filters);
        Object grouping = args.get(GROUP_BY);
        if (grouping != null) {
            List<String> dims = new ArrayList<>(CaliberList.texts(args.get("dimensions")));
            for (String g :
                    grouping instanceof List<?>
                            ? CaliberList.texts(grouping)
                            : List.of(String.valueOf(grouping))) {
                String name = groupName(dimensions, g);
                if (name == null) return refused(out, unknownGroup(dimensions, g));
                if (!dims.contains(name)) dims.add(name);
            }
            out.put("dimensions", dims);
        }
        return new Plan(out, items, text(args.get(ANALYSIS)), text(args.get(ASSUMPTIONS)), null);
    }

    /**
     * What the answer must carry about the plan itself. An assumption about a word the platform
     * read as a person configured it no longer holds, so it is not passed on.
     */
    static List<String> notes(Plan plan, Set<String> configured) {
        List<String> out = new ArrayList<>();
        if (plan.assumptions() != null
                && configured.stream().noneMatch(plan.assumptions()::contains))
            out.add("你做的取数假设：" + plan.assumptions() + "。回答开头用一句话告诉用户，让他能马上看出是否对上。");
        if (plan.analysis() != null)
            out.add("分析要求「" + plan.analysis() + "」只说明要做什么分析，没有参与筛选；结论只能来自返回的数值。");
        return out;
    }

    /**
     * The scope's columns pinned onto the conditions: a name standing in several dimensions is
     * read in the one the model named. Null refusal when every named column holds its name.
     */
    static String pin(
            List<Item> scope,
            NameCatalog catalog,
            List<CaliberRows.Dimension> dimensions,
            List<NameCatalog.Pin> pins) {
        for (Item item : scope) {
            if (item.column() == null || item.value().contains("|")) continue;
            String v = QuestionWords.normalize(item.value());
            for (int i = 0; i < pins.size(); i++) {
                NameCatalog.Pin p = pins.get(i);
                if (p.column() != null || !QuestionWords.normalize(p.value()).equals(v)) continue;
                Set<String> held = catalog.columnsOf(p);
                String at =
                        held.stream()
                                .filter(c -> c.equalsIgnoreCase(item.column()))
                                .findFirst()
                                .orElse(null);
                if (at == null)
                    return "「"
                            + item.value()
                            + "」不在维度「"
                            + label(dimensions, item.column())
                            + "」里，它在："
                            + String.join(
                                    "、", held.stream().map(c -> label(dimensions, c)).toList())
                            + "。请改正 column，或省略 column 由平台按取值确定。";
                pins.set(i, new NameCatalog.Pin(at, p.value()));
            }
        }
        return null;
    }

    /** The extra properties a lookup table's {@code query_cube} takes, as JSON schema. */
    static Map<String, Object> schema() {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("type", "object");
        item.put(
                "properties",
                Map.of(
                        "mention",
                        Map.of("type", "string", "description", "用户原话里的词，照抄"),
                        "value",
                        Map.of(
                                "type",
                                "string",
                                "description",
                                "它对应的本表原值，必须照抄：业务叫法、名称清单里的名称，或按口径取数的表的口径名；可能是几个之一时写"
                                        + " 名称A|名称B，平台会请用户选"),
                        "column",
                        Map.of("type", "string", "description", "取值所在的维度，可省略；同一个名称出现在几个维度时写明")));
        item.put("required", List.of("mention", "value"));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put(
                SCOPE,
                Map.of(
                        "type",
                        "array",
                        "items",
                        item,
                        "description",
                        "用它限定统计范围（有名称清单或口径清单的指标）：用户每个限定范围的词写一项；用户没限定对象时不写"));
        out.put(
                GROUP_BY,
                Map.of(
                        "type",
                        "array",
                        "items",
                        Map.of("type", "string"),
                        "description",
                        "按哪些维度拆开（维度名或中文名）；看走势写 period"));
        out.put(
                ANALYSIS,
                Map.of("type", "string", "description", "分析意图，如 趋势、峰值、对比、占比、原因；不参与筛选，没有时省略"));
        out.put(
                ASSUMPTIONS,
                Map.of(
                        "type",
                        "string",
                        "description",
                        "你替用户做的对应或选择（如“话费付费按话费支付统计”），平台会要求回答写明；没有时省略"));
        out.put(
                SEPARATE,
                Map.of(
                        "type",
                        "array",
                        "items",
                        Map.of("type", "string"),
                        "description",
                        "原话里属于另一次查询的对象词（如并列比较时的其他对象），本次不用；没有时省略"));
        return out;
    }

    /** Whether a grouping means the period. */
    static boolean period(String w) {
        return w.equalsIgnoreCase(CaliberCompiler.PERIOD)
                || Set.of("日期", "时间", "账期", "日", "月").contains(w);
    }

    /**
     * The query as the period check reads it: the plan's grouping stands in dimensions, each
     * under the table's own name. A name the table does not have is left for {@link #read}.
     */
    static Map<String, Object> grouped(
            Map<String, Object> args, List<CaliberRows.Dimension> dimensions) {
        Object grouping = args.get(GROUP_BY);
        List<String> asked = new ArrayList<>(CaliberList.texts(args.get("dimensions")));
        if (grouping instanceof List<?>) asked.addAll(CaliberList.texts(grouping));
        else if (grouping != null) asked.add(String.valueOf(grouping));
        List<String> names = new ArrayList<>();
        for (String g : asked) {
            String name = groupName(dimensions, g);
            if (!names.contains(name == null ? g : name)) names.add(name == null ? g : name);
        }
        Map<String, Object> out = new LinkedHashMap<>(args);
        out.put("dimensions", names);
        return out;
    }

    /** What to say about a grouping the table cannot be split by. */
    static String unknownGroup(List<CaliberRows.Dimension> dimensions, String g) {
        return "「" + g + "」不是本表的维度。拆开看写在 groupBy，可分组的维度：" + labels(dimensions) + "；按日期看走势写 period。";
    }

    /** The table's own name of the dimension a grouping means, or null. */
    static String groupName(List<CaliberRows.Dimension> dimensions, String g) {
        String w = g == null ? "" : g.strip();
        if (period(w)) return CaliberCompiler.PERIOD;
        CaliberRows.Dimension d = dimension(dimensions, w);
        return d == null ? null : d.name();
    }

    private static CaliberRows.Dimension dimension(
            List<CaliberRows.Dimension> dimensions, String w) {
        String key = QuestionWords.normalize(w).toLowerCase(Locale.ROOT);
        for (CaliberRows.Dimension d : dimensions)
            for (String name : List.of(d.column(), d.name(), d.label()))
                if (name != null
                        && QuestionWords.normalize(name).toLowerCase(Locale.ROOT).equals(key))
                    return d;
        return null;
    }

    private static String label(List<CaliberRows.Dimension> dimensions, String column) {
        return dimensions.stream()
                .filter(d -> d.column().equalsIgnoreCase(column))
                .map(CaliberRows.Dimension::label)
                .findFirst()
                .orElse(column);
    }

    private static String labels(List<CaliberRows.Dimension> dimensions) {
        return String.join(
                "、", dimensions.stream().map(CaliberRows.Dimension::label).distinct().toList());
    }

    private static List<String> values(Object raw) {
        List<String> out = new ArrayList<>();
        for (String v :
                raw instanceof List<?>
                        ? CaliberList.texts(raw)
                        : raw == null ? List.<String>of() : List.of(String.valueOf(raw)))
            for (String part : v.split("[|｜]")) if (!part.isBlank()) out.add(part.strip());
        return out;
    }

    private static String text(Object raw) {
        return raw == null || String.valueOf(raw).isBlank() ? null : String.valueOf(raw).strip();
    }

    private static Plan refused(Map<String, Object> args, String refusal) {
        return new Plan(args, List.of(), null, null, refusal);
    }
}
