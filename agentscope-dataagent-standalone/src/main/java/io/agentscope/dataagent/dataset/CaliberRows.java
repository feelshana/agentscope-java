package io.agentscope.dataagent.dataset;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * spec165: what a caliber list with {@code lookup} compiles to. The View keeps every row of the
 * table in one SELECT, the Cube's dimensions are the table's own columns, and the list's calibers
 * become confirmed wordings. Which row a question reads is decided by {@link RowQuery}.
 */
public final class CaliberRows {

    private CaliberRows() {}

    /** A dimension column of the table and the Cube member reading it. */
    record Dimension(String column, String name, String label, Set<String> totals) {}

    /** Condition columns (calibers and the dimension page), then scope columns. */
    static List<Dimension> dimensions(CaliberList list, DimensionDictionary dict) {
        Map<String, Dimension> out = new LinkedHashMap<>();
        Set<String> fixed = new LinkedHashSet<>();
        list.scenario().fixedScope().keySet().forEach(c -> fixed.add(lower(c)));
        Set<String> totals = new LinkedHashSet<>(list.lookup().totals());
        Set<String> conditions = new LinkedHashSet<>();
        dict.columns()
                .forEach(
                        (column, c) -> {
                            if (DimensionDictionary.ROLE_CONDITION.equals(c.role()))
                                conditions.add(column);
                        });
        list.calibers().forEach(c -> conditions.addAll(c.conditionColumns()));
        Set<String> scoped = new LinkedHashSet<>();
        list.scenario().scope().forEach(s -> scoped.add(lower(s.column())));
        for (String column : conditions) {
            if (fixed.contains(lower(column)) || scoped.contains(lower(column))) continue;
            DimensionDictionary.Column c = dict.columns().get(column);
            String label = c == null || c.label() == null ? column : c.label();
            out.putIfAbsent(lower(column), new Dimension(column, column + "_dim", label, totals));
        }
        for (CaliberList.Scope s : list.scenario().scope())
            if (!fixed.contains(lower(s.column())))
                out.put(
                        lower(s.column()),
                        new Dimension(
                                s.column(),
                                s.name(),
                                CaliberCompiler.label(s),
                                s.total() == null ? totals : Set.of(s.total())));
        return List.copyOf(out.values());
    }

    /** Why the list cannot be answered by words; its calibers keep working without lookup. */
    static List<String> problems(
            CaliberList list, CaliberCompiler.ModelColumns columns, DimensionDictionary dict) {
        List<String> out = new ArrayList<>();
        if (list.scenario().time() == null) out.add("按原词取数的表要有账期列");
        for (CaliberList.Caliber c : list.calibers()) {
            if (c.combined() || !c.whereByPeriod().isEmpty())
                out.add("口径「" + c.name() + "」要相加多行或按账期换条件，暂不能按原词取数");
            if (c.value() != null || c.assess() != null)
                out.add("口径「" + c.name() + "」登记了展示单位或考核设置，这张表暂不能按原词取数");
        }
        if (!list.offline().isEmpty()) out.add("登记了考核项的表暂不能按原词取数");
        List<Dimension> dimensions = dimensions(list, dict);
        Set<String> known = new LinkedHashSet<>();
        Set<String> names = new LinkedHashSet<>(Set.of(CaliberCompiler.PERIOD));
        list.scenario().measures().forEach(m -> names.add(lower(m.name())));
        for (Dimension d : dimensions) {
            known.add(lower(d.column()));
            if (!columns.types().containsKey(lower(d.column())))
                out.add("条件列 " + d.column() + " 不在模型 " + list.model() + " 中");
            if (!names.add(lower(d.name()))) out.add("维度名 " + d.name() + " 重复");
        }
        Set<String> written = new LinkedHashSet<>(list.lookup().defaults().keySet());
        list.lookup().words().forEach(w -> written.addAll(w.where().keySet()));
        for (String column : written)
            if (!known.contains(lower(column))) out.add("lookup 中的列 " + column + " 不是本表的条件列或统计范围列");
        return out;
    }

    static Map<String, Object> view(CaliberList list, String listPath, DimensionDictionary dict) {
        CaliberList.Scenario s = list.scenario();
        Set<String> columns = new LinkedHashSet<>();
        dimensions(list, dict).forEach(d -> columns.add(d.column()));
        s.measures().forEach(m -> columns.add(m.column()));
        StringBuilder sql = new StringBuilder("SELECT ");
        sql.append(CaliberCompiler.quote(s.time().column()))
                .append(" AS ")
                .append(CaliberCompiler.PERIOD_COLUMN);
        for (String c : columns)
            sql.append(", ")
                    .append(CaliberCompiler.quote(c))
                    .append(" AS ")
                    .append(CaliberCompiler.quote(c));
        sql.append("\nFROM ").append(CaliberCompiler.quote(list.model()));
        List<String> where = new ArrayList<>();
        s.fixedScope()
                .forEach(
                        (c, v) ->
                                where.add(
                                        CaliberCompiler.quote(c)
                                                + " = "
                                                + CaliberCompiler.literal(v)));
        if (!where.isEmpty()) sql.append("\nWHERE ").append(String.join("\n  AND ", where));
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("displayName", s.subject() + "明细组合");
        props.put(
                "description",
                "由口径清单 " + listPath + " 生成，保留来源表的全部行（汇总行与明细行同时存在，不能相加），取哪一行由平台按用户原词确定。");
        props.put(CaliberCompiler.GENERATED_BY, listPath);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("name", list.viewName());
        out.put("statement", sql + "\n");
        out.put("properties", props);
        return out;
    }

    /** How a query on a lookup table lists several periods. */
    private static final String SPLIT_BY_PERIOD = "groupBy 写 period";

    static Map<String, Object> cube(
            CaliberList list,
            String listPath,
            CaliberCompiler.ModelColumns columns,
            DimensionDictionary dict) {
        CaliberList.Scenario s = list.scenario();
        List<Map<String, Object>> measures = new ArrayList<>();
        for (CaliberList.Measure m : s.measures()) {
            String type = columns.types().getOrDefault(lower(m.column()), "");
            measures.add(
                    CaliberCompiler.member(
                            m.name(),
                            CaliberCompiler.single(m.column()),
                            type.toUpperCase(Locale.ROOT).contains("INT") ? "BIGINT" : "DOUBLE",
                            (m.label() == null ? m.column() : m.label())
                                    + (m.description() == null ? "" : "：" + m.description())
                                    + (m.synonyms().isEmpty()
                                            ? ""
                                            : "。常见说法：" + String.join("、", m.synonyms()))
                                    + (m.isDefault() ? "。默认指标：用户只说统计对象、没说具体指标时用它" : "")
                                    + (m.unit() == null
                                            ? ""
                                            : "。单位：" + m.unit() + "，返回值已是该单位，不要再换算")
                                    + (CaliberList.Measure.MONTH_TO_DATE.equals(m.period())
                                            ? "。月累计值：按月问时按日查询该月（filters 写 "
                                                    + CaliberCompiler.monthToDateFilters(s.time())
                                                    + "，groupBy 写"
                                                    + " period），取返回的最后一天的值；最后一天不是月末时注明截至该日，不要相加"
                                            : "")
                                    + "。每个结果只取一行，不同对象、不同日期的值不能相加。"));
        }
        List<Map<String, Object>> dimensions = new ArrayList<>();
        for (Dimension d : dimensions(list, dict))
            dimensions.add(
                    CaliberCompiler.member(
                            d.name(),
                            d.column(),
                            "VARCHAR",
                            d.label() + "（来源列 " + d.column() + "）。按它拆开看时写进 groupBy；限定取值写进 scope。"));
        dimensions.add(
                CaliberCompiler.member(
                        CaliberCompiler.PERIOD,
                        CaliberCompiler.PERIOD_COLUMN,
                        CaliberCompiler.periodType(s.time(), columns),
                        CaliberCompiler.periodDescription(s.time(), SPLIT_BY_PERIOD)));
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("description", description(list));
        props.put(CaliberCompiler.GENERATED_BY, listPath);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("name", list.cubeName());
        out.put("base_object", list.viewName());
        out.put("measures", measures);
        out.put("dimensions", dimensions);
        out.put("properties", props);
        return out;
    }

    private static String description(CaliberList list) {
        CaliberList.Scenario s = list.scenario();
        StringBuilder d = new StringBuilder(s.subject()).append("。");
        if (s.description() != null) d.append(s.description()).append("。");
        if (!s.useFor().isEmpty()) d.append("适用：").append(String.join("、", s.useFor())).append("。");
        if (!s.notFor().isEmpty())
            d.append("不适用：").append(String.join("、", s.notFor())).append("。");
        CaliberList.Measure primary = s.defaultMeasure();
        if (primary != null)
            d.append("默认指标：")
                    .append(primary.name())
                    .append("（")
                    .append(primary.label() == null ? primary.column() : primary.label())
                    .append("）。");
        for (CaliberList.Route r : s.routes())
            d.append("问题路由：用户说“")
                    .append(String.join("”“", r.ask()))
                    .append("”时")
                    .append(
                            r.measures().isEmpty()
                                    ? "用本表"
                                    : "一次查询并列展示 " + String.join("、", r.measures()))
                    .append(r.note() == null ? "" : "；" + r.note())
                    .append("。");
        return d.append("取数写法见本表说明的“查询写法”。").toString();
    }

    /**
     * The description {@code open_table} gives of a lookup table, read from its list and
     * dimension settings: what it counts, its measures, the dimensions it splits by and its
     * period. Each thing is said once and in the one way queries are written (scope, groupBy).
     */
    static String guide(CaliberList list, DimensionDictionary dict) {
        CaliberList.Scenario s = list.scenario();
        String about = s.description() == null ? "" : s.description();
        StringBuilder out = new StringBuilder(s.subject()).append("。").append(about).append('\n');
        if (!s.useFor().isEmpty())
            out.append("- 适用：").append(String.join("、", s.useFor())).append('\n');
        if (!s.notFor().isEmpty())
            out.append("- 不适用：").append(String.join("、", s.notFor())).append('\n');
        for (CaliberList.Route r : s.routes()) {
            out.append("- 用户说“").append(String.join("”“", r.ask())).append("”时");
            out.append(
                    r.measures().isEmpty() ? "用本表" : "一次查询并列展示 " + String.join("、", r.measures()));
            if (r.note() != null && !r.note().isBlank() && !about.contains(r.note()))
                out.append("；").append(r.note());
            out.append('\n');
        }
        out.append("\n## 指标（measures）\n");
        boolean monthly = false;
        Set<String> units = new LinkedHashSet<>();
        s.measures().forEach(m -> units.add(m.unit() == null ? "" : m.unit()));
        boolean oneUnit = units.size() == 1 && !units.contains("");
        for (CaliberList.Measure m : s.measures()) {
            boolean toDate = CaliberList.Measure.MONTH_TO_DATE.equals(m.period());
            monthly |= toDate;
            out.append("- ")
                    .append(m.name())
                    .append("：")
                    .append(m.label() == null ? m.column() : m.label());
            if (m.isDefault()) out.append("（默认：没说具体指标时用它）");
            if (toDate) out.append("（月累计）");
            if (m.description() != null) out.append("：").append(m.description());
            if (!m.synonyms().isEmpty())
                out.append("。常见说法：").append(String.join("、", m.synonyms()));
            if (m.unit() != null && !oneUnit) out.append("。单位：").append(m.unit());
            out.append('\n');
        }
        if (!units.equals(Set.of("")))
            out.append(oneUnit ? "单位都是" + units.iterator().next() + "，" : "写了单位的指标，")
                    .append("返回值已是该单位，不要再换算。\n");
        out.append("每个结果只取一行，不同对象、不同日期的值不能相加。\n");
        if (monthly)
            out.append("标“月累计”的指标按月问时：filters 写 ")
                    .append(CaliberCompiler.monthToDateFilters(s.time()))
                    .append("，groupBy 写 period，取返回的最后一天的值；最后一天不是月末时注明截至该日。\n");
        List<String> labels = dimensions(list, dict).stream().map(Dimension::label).toList();
        if (!labels.isEmpty())
            out.append("\n## 可以拆开看的维度（groupBy）\n").append(String.join("、", labels)).append("\n");
        out.append("\n## 时间（period）\n")
                .append(CaliberCompiler.periodDescription(s.time(), SPLIT_BY_PERIOD))
                .append('\n')
                .append(unsaidPeriod(s.time()));
        return out.toString();
    }

    /** What a query does when the user gave no date; the platform fills it in. */
    private static String unsaidPeriod(CaliberList.Time t) {
        boolean month = "month".equals(t.grain());
        return "用户没说日期时不写 period，由平台取"
                + (month ? "上月" : "前日")
                + "；“情况”“分析”不算说了日期，不要自己选一段时间。只有问走势、"
                + (month ? "逐月" : "每天")
                + "或变化时 groupBy 才写 period，同样不写 period 条件，由平台取最近 "
                + (month ? "12 个月" : "30 天")
                + "。\n";
    }

    // ------------------------------------------------------------------ what the model chooses
    // from

    /**
     * Columns that are levels of one thing: linked as upper columns, or numbered alike
     * ({@code type_1}, {@code type_2}).
     */
    static String family(DimensionDictionary dict, String column) {
        String at = column;
        Set<String> seen = new LinkedHashSet<>();
        while (seen.add(lower(at))) {
            String now = at;
            String up =
                    dict.columns().entrySet().stream()
                            .filter(e -> e.getKey().equalsIgnoreCase(now))
                            .map(e -> e.getValue().parent())
                            .filter(java.util.Objects::nonNull)
                            .findFirst()
                            .orElse(null);
            if (up == null) break;
            at = up;
        }
        // pid1_2022 and scene_type_two only show in their labels that they are levels.
        String top = at;
        String label =
                dict.columns().entrySet().stream()
                        .filter(e -> e.getKey().equalsIgnoreCase(top))
                        .map(e -> e.getValue().label())
                        .filter(java.util.Objects::nonNull)
                        .findFirst()
                        .orElse("");
        String kind = LEVEL.matcher(label).replaceAll("");
        if (!kind.equals(label) && kind.length() >= 2) return "label:" + kind;
        String stem = lower(at).replaceAll("[_]?\\d+$", "");
        return stem.isEmpty() ? lower(at) : stem;
    }

    /** What a table counts and can answer, for the model to choose the table by. */
    static void card(StringBuilder out, CaliberList list, DimensionDictionary dict) {
        CaliberList.Scenario s = list.scenario();
        String grain = s.time() == null ? "" : "month".equals(s.time().grain()) ? "，按月" : "，按日";
        out.append("\n## ").append(list.cubeName()).append("（").append(s.subject());
        // The subject usually says the grain already.
        if (!grain.isEmpty() && !s.subject().contains(grain.substring(1))) out.append(grain);
        out.append("）\n");
        if (list.lookup() == null) out.append("- 查法：query_cube，按口径名查\n");
        if (s.business() != null)
            out.append("- 业务：")
                    .append(String.join("、", new LinkedHashSet<>(s.business().all())))
                    .append('\n');
        if (s.audience() != null)
            out.append("- 统计对象：")
                    .append(String.join("、", new LinkedHashSet<>(s.audience().all())))
                    .append('\n');
        // spec181: what the numbers are called; their names to query are in the description.
        out.append("- 指标：")
                .append(
                        String.join(
                                "；", s.measures().stream().map(CaliberRows::measureLabel).toList()))
                .append('\n');
        for (CaliberList.Route r : s.routes())
            out.append("- 常见问法：").append(String.join("、", r.ask())).append('\n');
        // Which splits a table has decides whether it can answer; levels count as one.
        List<String> splits =
                (list.lookup() == null
                                ? s.scope().stream().map(CaliberCompiler::label)
                                : dimensions(list, dict).stream().map(Dimension::label))
                        .map(l -> LEVEL.matcher(l).replaceAll(""))
                        .distinct()
                        .toList();
        if (!splits.isEmpty()) out.append("- 可按：").append(String.join("、", splits)).append('\n');
        if (!s.notFor().isEmpty())
            out.append("- 不含：").append(String.join("；", s.notFor())).append('\n');
    }

    /** A measure's label with the wordings that say more than the label does. */
    private static String measureLabel(CaliberList.Measure m) {
        String label = m.label() == null ? m.name() : m.label();
        String bare = bare(label);
        List<String> more =
                m.synonyms().stream()
                        .filter(w -> !bare.contains(bare(w)) && !bare(w).contains(bare))
                        .distinct()
                        .toList();
        return more.isEmpty() ? label : label + "（" + String.join("、", more) + "）";
    }

    /** 活跃用户数, 活跃用户 and 活跃数 name one thing when only 数 or 用户 differs. */
    private static String bare(String name) {
        String text = name.replaceAll("[（(].*?[）)]", "").replaceAll("用户数|人数|用户|数$", "");
        return text.isEmpty() ? name : text;
    }

    // ------------------------------------------------------------------ wordings

    /** What each caliber name, synonym, value alias and confirmed wording means. */
    static Map<String, List<NameCatalog.Pin>> wordings(CaliberList list, DimensionDictionary dict) {
        Map<String, List<NameCatalog.Pin>> out = new LinkedHashMap<>();
        CaliberList.Scenario s = list.scenario();
        subject(s).forEach(w -> out.put(w, List.of()));
        for (Dimension d : dimensions(list, dict)) {
            called(d, dict).forEach(w -> out.put(w, List.of()));
            for (String v : dict.values(d.column())) {
                DimensionDictionary.Value value = dict.value(d.column(), v);
                if (value != null)
                    for (String alias : value.aliases())
                        out.put(alias, List.of(new NameCatalog.Pin(d.column(), v)));
            }
        }
        for (CaliberList.Scope x : s.scope()) x.synonyms().forEach(w -> out.put(w, List.of()));
        for (CaliberList.Caliber c : list.calibers()) {
            List<NameCatalog.Pin> pins = pins(list, dict, c);
            out.put(c.name(), pins);
            c.synonyms().forEach(w -> out.put(w, pins));
        }
        for (CaliberList.Wording w : list.lookup().words()) {
            List<NameCatalog.Pin> pins = new ArrayList<>();
            w.where().forEach((column, v) -> pins.add(new NameCatalog.Pin(column, v)));
            w.say().forEach(x -> out.put(x, pins));
        }
        return out;
    }

    private static final java.util.regex.Pattern LEVEL =
            java.util.regex.Pattern.compile("[一二三四五六七八九]级");

    /** What people call a dimension when they ask to see the data by it. */
    static Set<String> called(Dimension d, DimensionDictionary dict) {
        Set<String> out = new LinkedHashSet<>();
        out.add(d.label());
        // "支付一级" is asked for as 支付方式 or 支付类型; the bare stem stays unexplained.
        String stem = d.label().replaceAll("[一二三四五六七八九]级|方式|类型|类别|分类", "");
        if (stem.length() >= 2)
            for (String kind : List.of("方式", "类型", "类别", "分类")) out.add(stem + kind);
        // 渠道一级 and 一级渠道 are one thing, and 按渠道 asks for the split without saying a level.
        java.util.regex.Matcher level = LEVEL.matcher(d.label());
        String kind = LEVEL.matcher(d.label()).replaceAll("");
        if (level.find() && kind.length() >= 2) {
            out.add(level.group() + kind);
            out.add(kind + level.group());
        }
        // With the whole word too, so 按支付 does not cut 按支付方式 short.
        if (kind.length() >= 2) {
            out.add(d.label());
            List<String> words = new ArrayList<>(out);
            words.add(kind);
            for (String ask : SPLIT_BY) for (String w : words) out.add(ask + w);
        }
        DimensionDictionary.Column c = dict.columns().get(d.column());
        if (c != null) out.addAll(c.words());
        return out;
    }

    static final List<String> SPLIT_BY = List.of("按", "各", "分", "每个", "各个");

    /** A caliber's detail conditions; its summary values say "nothing more". */
    static List<NameCatalog.Pin> pins(
            CaliberList list, DimensionDictionary dict, CaliberList.Caliber c) {
        Map<String, Set<String>> totals = new LinkedHashMap<>();
        dimensions(list, dict).forEach(d -> totals.put(lower(d.column()), d.totals()));
        List<NameCatalog.Pin> out = new ArrayList<>();
        c.where()
                .forEach(
                        (column, values) -> {
                            for (String v : values)
                                if (!v.equals(list.unrestricted())
                                        && !totals.getOrDefault(lower(column), Set.of())
                                                .contains(v))
                                    out.add(new NameCatalog.Pin(column, v));
                        });
        return out;
    }

    /** A table's own vocabulary: business, audience, measure wordings and what they add to it. */
    static Set<String> subject(CaliberList.Scenario s) {
        return subject(s, true);
    }

    /**
     * @param pieces also what is left of a wording without the audience. A piece explains a word
     *     but does not make the table its owner: 会员活跃 leaves 活跃, which is another table's.
     */
    static Set<String> subject(CaliberList.Scenario s, boolean pieces) {
        Set<String> out = new LinkedHashSet<>();
        List<String> audience = new ArrayList<>(List.of("用户", "人数"));
        if (s.audience() != null) audience.addAll(s.audience().all());
        if (s.business() != null) out.addAll(s.business().all());
        out.addAll(audience);
        // 活跃用户 is also written 活跃 alone, and 高质量活跃 before 留存率.
        for (String a : List.copyOf(audience)) {
            String core = a.replaceAll("(?:用户数|用户|人数)$", "");
            if (core.length() >= 2 && !core.equals(a)) {
                audience.add(core);
                out.add(core);
            }
        }
        audience.sort(Comparator.comparingInt(String::length).reversed());
        List<Set<String>> sources = new ArrayList<>();
        for (CaliberList.Measure m : s.measures()) {
            Set<String> words = new LinkedHashSet<>(m.synonyms());
            if (m.label() != null) words.add(m.label());
            sources.add(words);
        }
        s.routes().forEach(r -> sources.add(new LinkedHashSet<>(r.ask())));
        for (Set<String> words : sources) {
            for (String w : words) {
                out.add(w);
                if (!pieces) continue;
                // "当日新增会员数（APP活跃）" also explains 当日新增 and APP活跃 on their own.
                String rest = w;
                for (String a : audience) rest = rest.replace(a, " ");
                for (String piece : rest.split("[\\s()（）、/]+"))
                    if (piece.length() >= 2) out.add(piece);
            }
        }
        return out;
    }

    /** The exact-row filters verification plans for one caliber. */
    static List<String> checkFilters(CaliberList list, CaliberList.Caliber c) {
        Map<String, String> names = new LinkedHashMap<>();
        list.scenario().scope().forEach(s -> names.put(lower(s.column()), s.name()));
        List<String> out = new ArrayList<>();
        c.where()
                .forEach(
                        (column, values) -> {
                            if (!values.contains(list.unrestricted()))
                                out.add(
                                        names.getOrDefault(lower(column), column + "_dim")
                                                + ":in:"
                                                + String.join(",", values));
                        });
        return out;
    }

    static String lower(String column) {
        return column.toLowerCase(Locale.ROOT);
    }
}
