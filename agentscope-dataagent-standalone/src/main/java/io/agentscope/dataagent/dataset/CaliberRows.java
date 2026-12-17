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
                                                    + "，dimensions 加入"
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
                            d.label()
                                    + "（来源列 "
                                    + d.column()
                                    + "）。只用于分组：用户要按它拆开看时放进 dimensions，平台排除汇总行并另给总数；不能写进 filters。"));
        dimensions.add(
                CaliberCompiler.member(
                        CaliberCompiler.PERIOD,
                        CaliberCompiler.PERIOD_COLUMN,
                        CaliberCompiler.periodType(s.time(), columns),
                        CaliberCompiler.periodDescription(s.time())));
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
        return d.append("取数写法：用户的每个限定词在 filters 中各写一条，业务叫法写 term:eq:原词，")
                .append("维度值写 value:eq:原词=维度值，清单里都没有写 none:eq:原词；清单见系统提示“用户的话对应到哪些数据”。")
                .append("不写列条件，平台核对后确定唯一一行并填好其余条件。用户没有限定对象时不写。")
                .append("比较几个对象时每个对象各查一次；用户按维度拆开看时把该维度放进 dimensions，同一维度有多级、没说哪一级时只放最上一级。")
                .append("追问时把上文仍然有效的限定词一起写上。")
                .append("没说时间时不写 period，平台取最新一期；问走势时只把 period 放进 dimensions。")
                .toString();
    }

    // ------------------------------------------------------------------ what the model chooses
    // from

    /** More names than this in one group are not listed; the model passes the user's word. */
    private static final int MAX_LISTED = 200;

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

    /**
     * The wordings and names of every table with lookup, for the model to choose from. A name that
     * is already a configured wording is listed only there, and levels are left out: the platform
     * finds the place. Empty when no table has lookup.
     */
    public static String choices(java.nio.file.Path published) {
        StringBuilder out = new StringBuilder();
        String term = null;
        String value = null;
        for (Map.Entry<String, String> e : CaliberCompiler.lists(published).entrySet()) {
            CaliberList list = CaliberList.parse(e.getKey(), e.getValue()).list();
            if (list == null || list.lookup() == null) continue;
            RowCatalogs.Loaded loaded = RowCatalogs.load(published, e.getKey());
            if (loaded == null) continue;
            DimensionDictionary dict = DimensionDictionary.read(published, e.getKey());
            CaliberList.Scenario s = list.scenario();
            card(out, list);
            Set<String> covered = new LinkedHashSet<>();
            List<String> terms = new ArrayList<>();
            for (CaliberList.Caliber c : list.calibers()) {
                if (pins(list, dict, c).isEmpty()) continue;
                covered.add(QuestionWords.normalize(c.name()));
                c.synonyms().forEach(w -> covered.add(QuestionWords.normalize(w)));
                terms.add(withAliases(c.name(), c.synonyms()));
                if (term == null) term = c.synonyms().isEmpty() ? c.name() : c.synonyms().get(0);
            }
            for (CaliberList.Wording w : list.lookup().words()) {
                w.say().forEach(x -> covered.add(QuestionWords.normalize(x)));
                terms.add(withAliases(w.say().get(0), w.say().subList(1, w.say().size())));
            }
            if (!terms.isEmpty())
                out.append("- 业务叫法（人配置的，优先）：").append(String.join("｜", terms)).append('\n');
            Map<String, Set<String>> labels = new LinkedHashMap<>();
            Map<String, Set<String>> names = new LinkedHashMap<>();
            Map<String, Set<String>> held = loaded.catalog().names();
            for (Dimension d : dimensions(list, dict)) {
                String family = family(dict, d.column());
                labels.computeIfAbsent(family, f -> new LinkedHashSet<>())
                        .add(d.label().replaceAll("[一二三四五六七八九]级", ""));
                Set<String> into = names.computeIfAbsent(family, f -> new LinkedHashSet<>());
                for (Map.Entry<String, Set<String>> n : held.entrySet()) {
                    if (!n.getValue().contains(d.column())
                            || covered.contains(QuestionWords.normalize(n.getKey()))) continue;
                    DimensionDictionary.Value v = dict.value(d.column(), n.getKey());
                    into.add(withAliases(n.getKey(), v == null ? List.of() : v.aliases()));
                    if (value == null) value = n.getKey();
                }
            }
            names.forEach(
                    (family, values) -> {
                        if (values.isEmpty()) return;
                        out.append("- 维度值·")
                                .append(String.join("、", labels.get(family)))
                                .append("：");
                        if (values.size() > MAX_LISTED) out.append("取值较多未列出，写 value:eq:原词，由平台查找");
                        else out.append(String.join("｜", values));
                        out.append('\n');
                    });
        }
        if (out.isEmpty()) return "";
        others(published, out);
        return """

        # 用户的话对应到哪些数据

        下面是全部可查的表。先弄清用户问的是几件事、每件事统计的是什么，再自己判断查哪张表；一句话涉及几张表就分别查。
        几张表都说得通而含义不同时，请用户选；哪张表都不统计用户问的内容时直接说明，不拿相近的数代替。

        写着“按原词查”的表，用 query_cube 时只需说明用户的词是什么意思，具体取哪一行由平台确定，不写列名：
        - 是“业务叫法”里的：%s
        - 是“维度值”里的，或是它的简称、错字、相近说法：value:eq:原词=维度值%s；可能是几个之一时写 value:eq:原词=名称1|名称2
        - 清单里没有对应的：none:eq:原词
        - 只是口语或展示要求、不限定数据的：ignore:in:词；属于同一句话里另一个问题的：rest:in:词
        原词照抄用户说的完整的词；业务和统计对象只用来选表，不写进 filters。一次查询对应一个对象，写上限定它的全部词。
        清单没有列出全部组合，所以某个词有没有数据以查询结果为准，不要没查就回答“没有”。
        用户的词和清单名称字面不同、意思相同（如全称与简称、错字）时，你判断对应哪个名称，写 value:eq:原词=清单名称，回答写明“原词按清单名称统计”；两个名称都可能是同一个意思时写 value:eq:原词=名称A|名称B，平台会请用户选。只是相关、同类或所属大类的名称不算对应，按清单里没有处理。
        平台查到几处含义不同的数时都列给用户；平台要求先问用户时不给数字。
        """
                        .formatted(
                                term == null ? "term:eq:原词" : "term:eq:原词（如 term:eq:" + term + "）",
                                value == null ? "" : "（原词就是维度值时可省略等号，如 value:eq:" + value + "）")
                + out;
    }

    /** What a table counts and can answer, for the model to choose the table by. */
    private static void card(StringBuilder out, CaliberList list) {
        CaliberList.Scenario s = list.scenario();
        out.append("\n## ")
                .append(list.cubeName())
                .append("（")
                .append(s.subject())
                .append("）\n- 查法：query_cube，")
                .append(list.lookup() == null ? "按口径名查，写法见该指标说明" : "按原词查")
                .append('\n');
        if (s.business() != null)
            out.append("- 业务：")
                    .append(String.join("、", new LinkedHashSet<>(s.business().all())))
                    .append('\n');
        if (s.audience() != null)
            out.append("- 统计对象：")
                    .append(String.join("、", new LinkedHashSet<>(s.audience().all())))
                    .append('\n');
        if (s.time() != null)
            out.append("- 时间：")
                    .append("month".equals(s.time().grain()) ? "按月" : "按日")
                    .append("，")
                    .append(CaliberCompiler.periodFilterExample(s.time()))
                    .append('\n');
        out.append("- 指标：").append(CaliberCompiler.measureWords(s)).append('\n');
        for (CaliberList.Route r : s.routes()) {
            out.append("- 常见问法：").append(String.join("、", r.ask()));
            if (!r.measures().isEmpty()) out.append(" → ").append(String.join("、", r.measures()));
            if (!r.calibers().isEmpty()) out.append("，口径 ").append(String.join("、", r.calibers()));
            if (r.note() != null && !r.note().isBlank())
                out.append("（").append(r.note()).append("）");
            out.append('\n');
        }
        if (!s.notFor().isEmpty())
            out.append("- 不含：").append(String.join("；", s.notFor())).append('\n');
    }

    /** The tables read another way: by caliber, by assessment result, by SQL on an entry view. */
    private static void others(java.nio.file.Path published, StringBuilder out) {
        boolean assessed = false;
        for (Map.Entry<String, String> e : CaliberCompiler.lists(published).entrySet()) {
            CaliberList list = CaliberList.parse(e.getKey(), e.getValue()).list();
            if (list == null) continue;
            assessed |=
                    !list.offline().isEmpty()
                            || list.calibers().stream().anyMatch(c -> c.assess() != null);
            if (list.lookup() != null && RowCatalogs.load(published, e.getKey()) != null) continue;
            card(out, list);
            out.append("- 口径：").append(CaliberCompiler.caliberWords(list)).append('\n');
        }
        if (assessed)
            out.append("\n## ")
                    .append(CaliberAssessment.CUBE)
                    .append("（考核结果）\n- 查法：query_cube，写法见该指标说明\n")
                    .append("- 统计对象：考核项的完成值、目标、完成率、是否达标；只问某一期的数值时查该口径所在的表\n");
        Map<String, DetailDeclaration> details = DetailDeclaration.compiled(published);
        if (!details.isEmpty()) {
            out.append(CaliberCompiler.detailRules(published, details.values()));
            for (DetailDeclaration d : details.values())
                for (DetailDeclaration.Route r : d.routes())
                    out.append("- 常见问法：")
                            .append(String.join("、", r.ask()))
                            .append(" → ")
                            .append(d.entry())
                            .append('\n');
        }
    }

    private static String withAliases(String name, List<String> aliases) {
        List<String> others = aliases.stream().filter(a -> !a.equals(name)).toList();
        return others.isEmpty() ? name : name + "（也叫 " + String.join("、", others) + "）";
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
