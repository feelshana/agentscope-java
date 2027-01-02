package io.agentscope.dataagent.dataset;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * spec149 P4: checks a {@code query_cube} call on a Cube generated from a caliber list before it
 * runs. Calibers overlap (a parent includes its children), so a query must filter one or more
 * calibers by name or group by caliber, and every name must be a caliber of the list. A refusal
 * returns the reason and the nearest calibers to the model. The only parameter completion is a
 * missing period on a timed caliber query. Cubes not generated from a list are not checked here.
 */
public final class CaliberQueryGate {
    private static final ObjectMapper YAML = new ObjectMapper(new YAMLFactory());
    private static final Set<String> SELECTING = Set.of("in", "eq");

    private CaliberQueryGate() {}

    public record RegistrationGap(String dimension, String label, String value, boolean caliber) {}

    /**
     * The period the platform filled in. {@code expected}: the one the rule asks for (spec181),
     * which differs from {@code to} when it had no rows; {@code sampled}: no recent period had.
     */
    public record DefaultPeriod(
            String grain, String from, String to, boolean sampled, String expected) {
        public DefaultPeriod(String grain, String from, String to, boolean sampled) {
            this(grain, from, to, sampled, null);
        }

        public DefaultPeriod(String grain, String from, String to) {
            this(grain, from, to, false);
        }

        DefaultPeriod expecting(String period) {
            return new DefaultPeriod(grain, from, to, sampled, period);
        }

        public String notice() {
            String rule = DefaultPeriods.monthly(grain) ? "上月" : "前日";
            String basis;
            if (expected == null) basis = "平台已按最新一期（" + to + "）查询";
            else if (expected.equals(to)) basis = "平台已按" + rule + "（" + to + "）查询";
            else basis = rule + "（" + expected + "）暂无数据，平台用的是最近有数据的一期（" + to + "）";
            return "用户没说日期，"
                    + basis
                    + (sampled ? "，它是知识库发布时的采样期，近几期都没有查到数据" : "")
                    + (from.equals(to)
                            ? "。"
                            : "，并列出截至这一期的走势（" + from + " 至 " + to + "）；用户只问一个数时以最后一期为准，不取平均、不合计。")
                    + "回答开头写明所用日期。";
        }
    }

    /** spec165: a query shown together with the main one: a total, or another place of a name. */
    public record Companion(String label, Map<String, Object> args) {}

    /**
     * A checked query. {@code notes} tell the model what the platform changed in this query (such
     * as an alias read as its value) so the answer can say so. {@code grounding}: where each condition came from (spec170).
     */
    public record PreparedQuery(
            Map<String, Object> args,
            DefaultPeriod defaultPeriod,
            String refusal,
            List<String> notes,
            List<Companion> companions,
            Grounding grounding) {
        public PreparedQuery {
            notes = notes == null ? List.of() : List.copyOf(notes);
            companions = companions == null ? List.of() : List.copyOf(companions);
        }

        public PreparedQuery(
                Map<String, Object> args,
                DefaultPeriod defaultPeriod,
                String refusal,
                List<String> notes,
                List<Companion> companions) {
            this(args, defaultPeriod, refusal, notes, companions, null);
        }

        public PreparedQuery(
                Map<String, Object> args,
                DefaultPeriod defaultPeriod,
                String refusal,
                List<String> notes) {
            this(args, defaultPeriod, refusal, notes, List.of());
        }

        public PreparedQuery(
                Map<String, Object> args, DefaultPeriod defaultPeriod, String refusal) {
            this(args, defaultPeriod, refusal, List.of());
        }
    }

    /** Checks a query that already has all its intended conditions, such as a scope probe. */
    public static String check(Path published, Map<String, Object> args) {
        return check(published, args, gap -> {});
    }

    public static String check(
            Path published, Map<String, Object> args, Consumer<RegistrationGap> onRegistrationGap) {
        return prepare(published, args, null, (effective, gap) -> onRegistrationGap.accept(gap))
                .refusal();
    }

    /** Completes a missing period before checking the query that will actually be executed. */
    public static PreparedQuery prepare(
            Path published,
            Map<String, Object> args,
            LocalDate today,
            BiConsumer<Map<String, Object>, RegistrationGap> onRegistrationGap) {
        return prepare(published, args, today, RowQuery.Asked.NOTHING, onRegistrationGap);
    }

    /** A plan read on a table of named calibers: the official query, or why it cannot stand. */
    record Scoped(Map<String, Object> args, String refusal) {}

    /**
     * spec171 (ADR0176): a table of named calibers takes the same scope as a lookup table. Each
     * value must be one of its caliber names or their synonyms, exactly; it becomes the caliber
     * filter the table needs. Keys that set no condition (analysis, assumptions, separate, an
     * empty scope or groupBy) are dropped; the query itself is not rewritten.
     */
    static Scoped scoped(
            Map<String, Object> args, CaliberList list, RowQuery.Asked asked, String dimension) {
        Map<String, Object> out = new LinkedHashMap<>(PlanArgs.strip(args));
        Object grouping = args.get(PlanArgs.GROUP_BY);
        List<String> groups =
                grouping instanceof String one ? List.of(one) : CaliberList.texts(grouping);
        if (!groups.isEmpty()) {
            // The model writes every table's grouping the same way; here it means dimensions.
            List<String> dims = new ArrayList<>(CaliberList.texts(out.get("dimensions")));
            for (String g : groups) {
                String name = groupName(list, dimension, g);
                if (name == null)
                    return new Scoped(
                            out,
                            "「"
                                    + g
                                    + "」不是本表的维度。可以分组的维度："
                                    + String.join(
                                            "、",
                                            java.util.stream.Stream.concat(
                                                            java.util.stream.Stream.of(
                                                                    dimension + "（口径）",
                                                                    CaliberCompiler.PERIOD
                                                                            + "（日期）"),
                                                            list.scenario().scope().stream()
                                                                    .map(
                                                                            s ->
                                                                                    s.name()
                                                                                            + "（"
                                                                                            + CaliberCompiler
                                                                                                    .label(
                                                                                                            s)
                                                                                            + "）"))
                                                    .toList())
                                    + "。");
                if (!dims.contains(name)) dims.add(name);
            }
            out.put("dimensions", dims);
        }
        Object raw = args.get(PlanArgs.SCOPE);
        if (raw != null && !(raw instanceof List<?>))
            return new Scoped(out, "scope 要写成数组，每项是 {mention: 用户原词, value: 口径名}。");
        Map<String, String> byName = new LinkedHashMap<>();
        for (CaliberList.Caliber c : list.calibers()) {
            if (c.name() == null) continue;
            byName.put(c.name(), c.name());
            for (String w : c.synonyms()) byName.putIfAbsent(w, c.name());
        }
        List<String> chosen = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        for (Object o : raw == null ? List.of() : (List<?>) raw) {
            if (!(o instanceof Map<?, ?> m))
                return new Scoped(out, "scope 的每一项写成 {mention: 用户原词, value: 口径名}，不要写成字符串。");
            String value = CaliberList.text(m.get("value"));
            String mention = CaliberList.text(m.get("mention"));
            if (value == null || value.isBlank())
                return new Scoped(out, "scope 的每一项都要写 value：本表的口径名，见本表说明。");
            value = value.strip();
            if (mention == null || mention.isBlank()) mention = value;
            if (asked != null
                    && asked.question() != null
                    && !asked.now(mention)
                    && !asked.before(mention))
                return new Scoped(
                        out, "「" + mention + "」不在用户的原话里。mention 照抄用户原话里的词，value 写它对应的口径名。");
            List<String> alternatives =
                    java.util.Arrays.stream(value.split("\\|")).map(String::strip).toList();
            if (alternatives.size() > 1)
                return new Scoped(
                        out,
                        "「"
                                + mention
                                + "」可能是 "
                                + String.join("、", alternatives)
                                + "，含义不同，请列给用户选择，用户选定后再查。");
            String name = byName.get(value);
            if (name == null) missing.add(value);
            else if (!chosen.contains(name)) chosen.add(name);
        }
        if (!missing.isEmpty()) {
            List<String> near =
                    byName.values().stream()
                            .distinct()
                            .filter(
                                    n ->
                                            missing.stream()
                                                    .anyMatch(
                                                            w ->
                                                                    w.length() >= 2
                                                                            && (n.contains(w)
                                                                                    || w.contains(
                                                                                            n))))
                            .limit(MAX_NAMED)
                            .toList();
            return new Scoped(
                    out,
                    "本表没有口径「"
                            + String.join("」「", missing)
                            + "」，value 要照抄本表的口径名。"
                            + (near.isEmpty()
                                    ? "口径名见本表说明，也可以用 find_names 查。"
                                    : "本表相关的口径名：" + String.join("、", near) + "。")
                            + "意思相同时写那个口径名并在 assumptions 说明；没有对应口径时如实告诉用户，不拿相近的数代替。");
        }
        if (chosen.isEmpty()) return new Scoped(out, null);
        List<String> filters = new ArrayList<>();
        for (String f : CaliberList.texts(out.get("filters")))
            if (!f.startsWith(dimension + ":")) filters.add(f);
        filters.add(
                chosen.size() == 1
                        ? dimension + ":eq:" + chosen.get(0)
                        : dimension + ":in:" + String.join(",", chosen));
        out.put("filters", filters);
        if (chosen.size() > 1) {
            List<String> dims = new ArrayList<>(CaliberList.texts(out.get("dimensions")));
            if (!dims.contains(dimension)) dims.add(dimension);
            out.put("dimensions", dims);
        }
        return new Scoped(out, null);
    }

    /** The dimension of a table of named calibers a groupBy entry means, or null. */
    private static String groupName(CaliberList list, String dimension, String group) {
        String w = group == null ? "" : group.strip();
        if (PlanArgs.period(w)) return CaliberCompiler.PERIOD;
        if (w.equalsIgnoreCase(dimension) || w.equals("口径") || w.equals("指标")) return dimension;
        for (CaliberList.Scope s : list.scenario().scope())
            for (String name :
                    java.util.Arrays.asList(s.name(), s.column(), CaliberCompiler.label(s)))
                if (name != null && name.equalsIgnoreCase(w)) return s.name();
        return null;
    }

    /** At most this many caliber names are listed in a refusal. */
    private static final int MAX_NAMED = 10;

    /** spec165: {@code asked} lets a table answered by the user's words check them. */
    public static PreparedQuery prepare(
            Path published,
            Map<String, Object> args,
            LocalDate today,
            RowQuery.Asked asked,
            BiConsumer<Map<String, Object>, RegistrationGap> onRegistrationGap) {
        String cube = CaliberList.text(args == null ? null : args.get("cube"));
        if (published == null || cube == null || !cube.matches("[A-Za-z0-9_]{1,128}"))
            return new PreparedQuery(args, null, null);
        Map<String, Object> meta =
                read(published.resolve("cubes").resolve(cube).resolve("metadata.yml"));
        Map<String, Object> props = meta == null ? null : CaliberList.map(meta.get("properties"));
        String listPath =
                props == null ? null : CaliberList.text(props.get(CaliberCompiler.GENERATED_BY));
        CaliberList planList = listPath == null ? null : list(published, listPath);
        if (PlanArgs.planned(args) && (planList == null || planList.lookup() == null)) {
            if (planList == null) {
                // A cube of no caliber list takes only the official keys.
                if (!CaliberList.texts(args.get(PlanArgs.SCOPE)).isEmpty()
                        || !CaliberList.texts(args.get(PlanArgs.GROUP_BY)).isEmpty())
                    return new PreparedQuery(
                            PlanArgs.strip(args),
                            null,
                            "这个指标没有名称清单，不用 scope、groupBy：条件写 filters（维度名:eq:取值），分组写 dimensions。");
                args = PlanArgs.strip(args);
            } else {
                String caliberColumn = CaliberList.text(props.get("non_additive_dimension"));
                Scoped scoped =
                        scoped(
                                args,
                                planList,
                                asked,
                                caliberColumn == null ? "caliber" : caliberColumn);
                if (scoped.refusal() != null)
                    return new PreparedQuery(scoped.args(), null, scoped.refusal());
                args = scoped.args();
            }
        }
        if (listPath == null) return new PreparedQuery(args, null, null);
        if (CaliberAssessment.OWNER.equals(listPath))
            return new PreparedQuery(args, null, assessment(cube, args));
        String dimension = CaliberList.text(props.get("non_additive_dimension"));
        if (dimension == null) dimension = "caliber";
        CaliberList list = list(published, listPath);
        if (list == null) return new PreparedQuery(args, null, null);
        DimensionDictionary dict = DimensionDictionary.read(published, listPath);
        args = mergePeriods(args);
        if (list.lookup() != null) {
            // The grouping is written in the plan and translated later, so it is read here too.
            String time =
                    hasPeriodFilter(args)
                            ? time(
                                    cube,
                                    list,
                                    PlanArgs.grouped(args, CaliberRows.dimensions(list, dict)))
                            : null;
            if (time != null) return new PreparedQuery(args, null, time);
            PreparedQuery q = RowQuery.prepare(published, listPath, list, dict, args, asked);
            return q.defaultPeriod() == null || today == null
                    ? q
                    : new PreparedQuery(
                            q.args(),
                            q.defaultPeriod()
                                    .expecting(
                                            DefaultPeriods.expected(list.scenario().time(), today)),
                            q.refusal(),
                            q.notes(),
                            q.companions(),
                            q.grounding());
        }
        if (CaliberList.texts(args.get("filters")).stream()
                .anyMatch(f -> f.matches("(?s)(term|value|none|said):.*")))
            return new PreparedQuery(
                    args,
                    null,
                    "本指标不用 term、value、none 的写法：口径写 caliber:eq:口径名，统计范围写 维度名:eq:取值，见本指标说明。");
        CaliberList.Time time = list.scenario().time();
        DefaultPeriod period =
                today != null && time != null && !hasPeriodFilter(args)
                        ? defaultPeriod(
                                time,
                                today,
                                asked == null ? null : asked.latest(),
                                CaliberList.texts(args.get("dimensions"))
                                        .contains(CaliberCompiler.PERIOD))
                        : null;
        Map<String, Object> dated = period == null ? args : withDefaultPeriod(args, period);
        List<String> notes = new ArrayList<>();
        Map<String, Object> effective =
                relocate(list, dict, resolveAliases(list, dict, dated, notes));
        String refusal =
                validate(
                        cube,
                        dimension,
                        list,
                        dict,
                        effective,
                        gap -> onRegistrationGap.accept(effective, gap));
        if (refusal != null) return new PreparedQuery(effective, period, refusal, notes);
        return new PreparedQuery(completeScope(list, dict, effective), period, null, notes);
    }

    /**
     * A value people registered as an alias is read as the value itself in this query (the
     * person's page settings are the source; the model need not retry), with a note for the
     * answer.
     */
    static Map<String, Object> resolveAliases(
            CaliberList list,
            DimensionDictionary dict,
            Map<String, Object> args,
            List<String> notes) {
        if (args == null) return args;
        List<String> filters = CaliberList.texts(args.get("filters"));
        List<String> out = new ArrayList<>();
        boolean changed = false;
        for (String filter : filters) {
            String[] p = filter.split(":", 3);
            CaliberList.Scope d =
                    p.length == 3 && SELECTING.contains(p[1]) ? scopeByName(list, p[0]) : null;
            if (d == null) {
                out.add(filter);
                continue;
            }
            List<String> values = new ArrayList<>();
            for (String raw : p[2].split(",")) {
                String v = raw.strip();
                if (v.isEmpty()) continue;
                boolean known =
                        CaliberCompiler.scopeValues(d, dict).contains(v)
                                || dict.values(d.column()).contains(v);
                String named = known ? null : dict.valueOfAlias(d.column(), v);
                if (named == null) values.add(v);
                else {
                    values.add(named);
                    changed = true;
                    notes.add(
                            "「"
                                    + v
                                    + "」是"
                                    + CaliberCompiler.label(d)
                                    + "取值「"
                                    + named
                                    + "」的别名，平台已按「"
                                    + named
                                    + "」查询；回答时说明「"
                                    + v
                                    + "」按「"
                                    + named
                                    + "」计算。");
                }
            }
            out.add(p[0] + ":" + p[1] + ":" + String.join(",", values));
        }
        if (!changed) return args;
        Map<String, Object> next = new LinkedHashMap<>(args);
        next.put("filters", out);
        return next;
    }

    private static String validate(
            String cube,
            String dimension,
            CaliberList list,
            DimensionDictionary dict,
            Map<String, Object> args,
            Consumer<RegistrationGap> onRegistrationGap) {
        String time = time(cube, list, args);
        if (time != null) return time;

        // A list without calibers is one statistic: only its scope dimensions need a value.
        if (list.wholeTable()) return scope(cube, list, dict, args, onRegistrationGap);
        boolean grouped = CaliberList.texts(args.get("dimensions")).contains(dimension);
        List<String> named = new ArrayList<>();
        for (String filter : CaliberList.texts(args.get("filters"))) {
            String[] parts = filter.split(":", 3);
            if (parts.length < 2 || !parts[0].equals(dimension)) continue;
            if (!SELECTING.contains(parts[1]) || parts.length < 3)
                return "指标 "
                        + cube
                        + " 的口径之间有包含关系，不能用 "
                        + parts[1]
                        + " 组合多个口径；请用 "
                        + dimension
                        + ":in:口径名 筛选，或在 dimensions 中加入 "
                        + dimension
                        + " 分别列出。";
            for (String value : parts[2].split(",")) if (!value.isBlank()) named.add(value.strip());
        }
        if (named.isEmpty() && !grouped)
            return "指标 "
                    + cube
                    + " 的口径之间有包含关系（例如父口径包含子口径），人数不能跨口径相加。请在 filters 中用 "
                    + dimension
                    + ":in:口径名 指定口径，或在 dimensions 中加入 "
                    + dimension
                    + " 按口径分别列出。可用口径："
                    + String.join("、", names(list))
                    + "。";
        String scope = scope(cube, list, dict, args, onRegistrationGap);
        if (scope != null) return scope;
        List<String> unknown = new ArrayList<>();
        List<String> hints = new ArrayList<>();
        for (String value : named) {
            if (names(list).contains(value)) continue;
            unknown.add(value);
            CaliberList.Caliber owner =
                    list.calibers().stream()
                            .filter(c -> c.synonyms().contains(value))
                            .findFirst()
                            .orElse(null);
            if (owner != null) hints.add("「" + value + "」是口径「" + owner.name() + "」的说法");
            else {
                List<String> near = nearest(list, value);
                hints.add(
                        "「"
                                + value
                                + "」"
                                + (near.isEmpty() ? "没有相近的口径" : "可能对应：" + String.join("、", near)));
            }
        }
        if (unknown.isEmpty()) return null;
        if (named.size() == 1
                && list.calibers().stream().noneMatch(c -> c.synonyms().contains(named.get(0))))
            onRegistrationGap.accept(new RegistrationGap(dimension, "口径", named.get(0), true));
        return "指标 "
                + cube
                + " 中没有口径 "
                + String.join("、", unknown)
                + "。"
                + String.join("；", hints)
                + "。筛选必须使用口径名原文；用户的说法可能对应多个口径或对不上任何口径时，先向用户确认是哪个口径，不要自行选择；确认知识库缺少该口径或登记名有误需补充时，调用"
                + " suggest_modeling_update 展示维护引导卡片，不要编造页面菜单路径。";
    }

    /** spec181: the default period, or the run up to it when the query is grouped by period. */
    static DefaultPeriod defaultPeriod(
            CaliberList.Time time, LocalDate today, String latest, boolean byPeriod) {
        String expected = DefaultPeriods.expected(time, today);
        String to = latest == null ? expected : latest;
        LocalDate last = byPeriod ? CaliberList.Periods.parse(time, to) : null;
        String from =
                last == null
                        ? to
                        : CaliberCompiler.periodValue(
                                time, DefaultPeriods.runStart(time.grain(), last));
        return new DefaultPeriod(time.grain(), from, to, false, expected);
    }

    private static boolean isPeriodFilter(String filter) {
        return CaliberCompiler.PERIOD.equals(filter.split(":", 2)[0].strip());
    }

    private static boolean hasPeriodFilter(Map<String, Object> args) {
        return CaliberList.texts(args.get("filters")).stream()
                .anyMatch(CaliberQueryGate::isPeriodFilter);
    }

    private static Map<String, Object> withDefaultPeriod(
            Map<String, Object> args, DefaultPeriod period) {
        Map<String, Object> effective = new LinkedHashMap<>(args);
        if (period.from().equals(period.to())) {
            append(effective, "filters", "period:eq:" + period.to());
        } else {
            append(
                    effective,
                    "filters",
                    "period:gte:" + period.from(),
                    "period:lte:" + period.to());
        }
        return effective;
    }

    private static void append(Map<String, Object> args, String key, String... additions) {
        Object original = args.get(key);
        List<Object> values = new ArrayList<>();
        if (original instanceof List<?> entries) values.addAll(entries);
        else if (original != null) values.add(original);
        values.addAll(List.of(additions));
        args.put(key, values);
    }

    /**
     * spec159: the assessment Cube has one row per caliber, so a completion value, target or rate
     * is read per caliber; counts of unmet items may be grouped by any column.
     */
    private static String assessment(String cube, Map<String, Object> args) {
        List<String> measures = new ArrayList<>();
        for (String m : CaliberList.texts(args.get("measures")))
            for (String part : m.split(",")) if (!part.isBlank()) measures.add(part.strip());
        if (measures.stream().noneMatch(CaliberAssessment.ROW_MEASURES::contains)) return null;
        if (CaliberList.texts(args.get("dimensions")).contains("caliber")) return null;
        for (String filter : CaliberList.texts(args.get("filters"))) {
            String[] parts = filter.split(":", 3);
            if (parts.length == 3
                    && parts[0].equals("caliber")
                    && SELECTING.contains(parts[1])
                    && !parts[2].contains(",")) return null;
        }
        return "指标 "
                + cube
                + " 每个考核口径一行，actual_value、target_value、completion_rate 要按口径读取：请在 dimensions 中加入"
                + " caliber（可同时加入 item、item_role、main、unit、state 等），或用 caliber:eq:口径名"
                + " 筛选单个口径。看各主体的达标状态分布时 dimensions 写 owner、state，measures 写 item_count，全部主体合计时"
                + " dimensions 只写 state；只要未达标、无数据的合计时用 not_met_count、no_data_count 并按 owner 分组。";
    }

    /** spec159: whether a Cube is the knowledge base's generated assessment Cube. */
    public static boolean assessmentCube(Path published, Object cubeArgument) {
        String cube = CaliberList.text(cubeArgument);
        if (published == null || cube == null || !cube.matches("[A-Za-z0-9_]{1,128}")) return false;
        Map<String, Object> meta =
                read(published.resolve("cubes").resolve(cube).resolve("metadata.yml"));
        Map<String, Object> props = meta == null ? null : CaliberList.map(meta.get("properties"));
        return props != null
                && CaliberAssessment.OWNER.equals(
                        CaliberList.text(props.get(CaliberCompiler.GENERATED_BY)));
    }

    /** spec159: what the model is told with an assessment result, instead of {@link #noSumNote}. */
    public static String assessmentNote(String payload) {
        if (payload == null || payload.isBlank()) return "";
        return "\n\n"
                   + "**考核结果说明（平台）：**"
                   + " 以上完成值、目标、单位和达标状态（state）都已由平台按口径清单声明的考核方式算好，回答直接引用，不要换算单位、相加、平均或自行判断是否达标；present_periods"
                   + " 少于 window_periods 时注明已到几期、截至哪一期。主指标与扣分项按 main_group 一起列出；state"
                   + " 为“平台无数据”时注明该指标数据不来源于平台、完成情况需业务另行提供，目标照引 target_text。"
                + stateCounts(payload);
    }

    /**
     * spec160 §17: the model miscounted states in a summary sentence (2026-12-08: "2 项暂未达标"
     * beside a table with 3), so the platform counts the returned rows by state.
     */
    static String stateCounts(String payload) {
        List<String> states = rowValues(payload, "state");
        if (states.isEmpty()) return "";
        Map<String, Integer> counts = new java.util.LinkedHashMap<>();
        for (String s : states) counts.merge(s, 1, Integer::sum);
        List<String> parts = new ArrayList<>();
        counts.forEach((state, n) -> parts.add(state + " " + n + " 项"));
        return "\n**各状态项数（平台按上表 "
                + states.size()
                + " 行统计）：** "
                + String.join("，", parts)
                + "。结论里说几项达标、几项未达标时直接引用这里的数字，不要自己数。";
    }

    /**
     * spec149 P5: summary and detail rows of a scope dimension coexist, so each one is filtered to
     * values or grouped; listed values are the only ones allowed.
     */
    private static String scope(
            String cube,
            CaliberList list,
            DimensionDictionary dict,
            Map<String, Object> args,
            java.util.function.Consumer<RegistrationGap> onRegistrationGap) {
        if (list.scenario().scope().isEmpty()) return null;
        List<String> filters = CaliberList.texts(args.get("filters"));
        for (CaliberList.Scope d : list.scenario().scope()) {
            List<String> values = new ArrayList<>();
            for (String filter : filters) {
                String[] parts = filter.split(":", 3);
                if (parts.length < 2 || !parts[0].equals(d.name())) continue;
                if (!SELECTING.contains(parts[1]) || parts.length < 3)
                    return "指标 "
                            + cube
                            + " 的"
                            + CaliberCompiler.label(d)
                            + "有汇总值和明细值，不能用 "
                            + parts[1]
                            + " 组合；请用 "
                            + d.name()
                            + ":eq:取值 筛选，或在 dimensions 中加入 "
                            + d.name()
                            + " 分别列出。";
                for (String v : parts[2].split(",")) if (!v.isBlank()) values.add(v.strip());
            }
            List<String> allowed = CaliberCompiler.scopeValues(d, dict);
            for (String v : values) {
                if (allowed.contains(v) || dict.values(d.column()).contains(v)) continue;
                // spec163 A3: an alias names a value; the query must carry the value itself.
                String named = dict.valueOfAlias(d.column(), v);
                // A value registered under another scope dimension (e.g. a level-2 value written
                // on level 3) would silently match nothing: point at the right dimension instead.
                if (named == null) {
                    CaliberList.Scope owner = otherScopeOf(list, dict, d, v);
                    if (owner != null)
                        return "指标 "
                                + cube
                                + " 的「"
                                + v
                                + "」是"
                                + CaliberCompiler.label(owner)
                                + "的取值，不是"
                                + CaliberCompiler.label(d)
                                + "的取值；请在 filters 中写 "
                                + owner.name()
                                + ":eq:"
                                + v
                                + "，不要写在 "
                                + d.name()
                                + " 上。";
                }
                // spec163 A4: values come from sampling, which the published project does not
                // carry; without an older value list only aliases are checked here.
                if (named == null && allowed.isEmpty()) continue;
                if (named != null)
                    return "指标 "
                            + cube
                            + " 的"
                            + CaliberCompiler.label(d)
                            + "中「"
                            + v
                            + "」是取值「"
                            + named
                            + "」的别名，请在 filters 中写 "
                            + d.name()
                            + ":eq:"
                            + named
                            + "，回答时说明「"
                            + v
                            + "」按「"
                            + named
                            + "」计算。";
                if (values.size() == 1)
                    onRegistrationGap.accept(
                            new RegistrationGap(d.name(), CaliberCompiler.label(d), v, false));
                List<String> near = nearestValues(allowed, v);
                return "指标 "
                        + cube
                        + " 的"
                        + CaliberCompiler.label(d)
                        + "没有取值「"
                        + v
                        + "」。"
                        + (near.isEmpty()
                                ? "可选取值：" + String.join("、", allowed)
                                : "可能对应：" + String.join("、", near))
                        + "。请用取值原文。若一个明确的业务取值未登记，可调用 check_query_dimension 核查该范围维度的实际数据后再判断。";
            }
        }
        return null;
    }

    /**
     * For an empty result of a caliber Cube: when several scope dimensions were grouped (upper
     * dimensions implied by a lower one aside), their detail rows may not exist together, so the
     * model is told to group only what the user asked for. Null when it does not apply.
     */
    public static String emptyScopeNote(Path published, Map<String, Object> args) {
        String cube = CaliberList.text(args == null ? null : args.get("cube"));
        if (published == null || cube == null || !cube.matches("[A-Za-z0-9_]{1,128}")) return null;
        Map<String, Object> meta =
                read(published.resolve("cubes").resolve(cube).resolve("metadata.yml"));
        Map<String, Object> props = meta == null ? null : CaliberList.map(meta.get("properties"));
        String listPath =
                props == null ? null : CaliberList.text(props.get(CaliberCompiler.GENERATED_BY));
        if (listPath == null || CaliberAssessment.OWNER.equals(listPath)) return null;
        CaliberList list = list(published, listPath);
        if (list == null || list.lookup() != null) return null;
        DimensionDictionary dict = DimensionDictionary.read(published, listPath);
        List<String> dimensions = CaliberList.texts(args.get("dimensions"));
        List<String> filters = CaliberList.texts(args.get("filters"));
        Set<String> implied = new java.util.HashSet<>();
        for (CaliberList.Scope d : list.scenario().scope()) {
            boolean used = dimensions.contains(d.name()) || !values(filters, d.name()).isEmpty();
            CaliberList.Scope upper = CaliberCompiler.upperScope(list, dict, d);
            if (used && upper != null) implied.add(upper.name());
        }
        List<String> grouped = new ArrayList<>();
        for (CaliberList.Scope d : list.scenario().scope())
            if (dimensions.contains(d.name()) && !implied.contains(d.name()))
                grouped.add(CaliberCompiler.label(d));
        if (grouped.size() < 2) return null;
        return "本次同时按"
                + String.join("、", grouped)
                + "分组；这些范围维度的明细行不一定同时存在。用户没说“按××”的维度不要放进 dimensions"
                + "（不写时平台按默认值取），只保留用户要求的分组后重查。";
    }

    /**
     * 2026-12-12 (user decision): attribution on a caliber table is asked level by level. A result
     * grouped by scope dimensions holds no total and its groups overlap, so the note says how to
     * get a total and, from the person's parent settings, which lower dimension to split next.
     */
    public static String groupedScopeNote(Path published, Map<String, Object> args) {
        String cube = CaliberList.text(args == null ? null : args.get("cube"));
        if (published == null || cube == null || !cube.matches("[A-Za-z0-9_]{1,128}")) return null;
        Map<String, Object> meta =
                read(published.resolve("cubes").resolve(cube).resolve("metadata.yml"));
        Map<String, Object> props = meta == null ? null : CaliberList.map(meta.get("properties"));
        String listPath =
                props == null ? null : CaliberList.text(props.get(CaliberCompiler.GENERATED_BY));
        if (listPath == null || CaliberAssessment.OWNER.equals(listPath)) return null;
        CaliberList list = list(published, listPath);
        if (list == null) return null;
        DimensionDictionary dict = DimensionDictionary.read(published, listPath);
        List<String> dimensions = CaliberList.texts(args.get("dimensions"));
        if (list.lookup() != null)
            return CaliberRows.dimensions(list, dict).stream()
                            .noneMatch(d -> dimensions.contains(d.name()))
                    ? null
                    : "\n\n"
                            + "**分组结果说明（平台）：** 各组人数可能重叠，不能相加；总数以同时返回的“不拆分的总数”为准。要继续找原因，选变化大的取值，在"
                            + " scope 里加一项 {mention: 取值, value: 取值}，保留原来的各项，再按下一级维度 groupBy。";
        List<CaliberList.Scope> grouped = new ArrayList<>();
        for (CaliberList.Scope d : list.scenario().scope())
            if (dimensions.contains(d.name())) grouped.add(d);
        if (grouped.isEmpty()) return null;
        List<String> labels = new ArrayList<>();
        for (CaliberList.Scope d : grouped) labels.add(CaliberCompiler.label(d));
        StringBuilder note =
                new StringBuilder("\n\n**分组结果说明（平台）：** 本次按")
                        .append(String.join("、", labels))
                        .append("分组，结果不含总数；各组人数可能重叠，不能相加，也不能用各组相加代替总数或总变化。")
                        .append("比较变化时逐项对比同一取值在各期的数值。用户要总数、总变化或贡献占比时，另查一次不按这些维度分组的结果，用它的数。");
        List<String> next = new ArrayList<>();
        for (CaliberList.Scope d : grouped)
            for (CaliberList.Scope lower : list.scenario().scope()) {
                CaliberList.Scope upper = CaliberCompiler.upperScope(list, dict, lower);
                if (upper != null
                        && upper.name().equals(d.name())
                        && !dimensions.contains(lower.name()))
                    next.add(
                            "在 filters 中写 "
                                    + d.name()
                                    + ":eq:取值，dimensions 加 "
                                    + lower.name()
                                    + "（"
                                    + CaliberCompiler.label(lower)
                                    + "）");
            }
        if (!next.isEmpty())
            note.append("要继续找原因，固定变化大的取值再按下一级拆：").append(String.join("；", next)).append("。");
        return note.toString();
    }

    /**
     * The adjacent scope dimension a value belongs to by the person's parent settings: an upper
     * value some of this dimension's values point at, or a lower value pointing at a value here.
     * A value this dimension itself registers, or one that is also its own upper value (the same
     * name on both levels), is never redirected; without parent settings nothing is.
     */
    private static CaliberList.Scope otherScopeOf(
            CaliberList list, DimensionDictionary dict, CaliberList.Scope self, String value) {
        if (dict.values(self.column()).contains(value)) return null;
        CaliberList.Scope upper = CaliberCompiler.upperScope(list, dict, self);
        if (upper != null && !value.equals(upper.total()))
            for (String v : dict.values(self.column())) {
                DimensionDictionary.Value e = dict.value(self.column(), v);
                if (e != null && value.equals(e.parent())) return upper;
            }
        for (CaliberList.Scope lower : list.scenario().scope()) {
            if (lower == self || CaliberCompiler.upperScope(list, dict, lower) != self) continue;
            DimensionDictionary.Value e = dict.value(lower.column(), value);
            if (e == null || e.parent() == null || value.equals(e.parent())) continue;
            boolean alsoUpper = false;
            for (String v : dict.values(lower.column())) {
                DimensionDictionary.Value o = dict.value(lower.column(), v);
                if (o != null && value.equals(o.parent())) alsoUpper = true;
            }
            if (!alsoUpper) return lower;
        }
        return null;
    }

    /**
     * spec163 A3: completes the scope of a checked query in this query only (like the default
     * period, ADR0163). A dimension the query neither filters nor groups takes its default; a
     * grouped one leaves out its summary rows; grouping a lower dimension groups its upper one
     * too, and filtering lower detail values reads every upper level from the data: its
     * non-summary rows, grouped, so the answer says which upper value a value sits under.
     */
    static Map<String, Object> completeScope(
            CaliberList list, DimensionDictionary dict, Map<String, Object> args) {
        List<CaliberList.Scope> scope = list.scenario().scope();
        if (scope.isEmpty()) return args;
        Map<String, Object> effective = new LinkedHashMap<>(args);
        List<String> dimensions = new ArrayList<>(CaliberList.texts(args.get("dimensions")));
        List<String> filters = new ArrayList<>(CaliberList.texts(args.get("filters")));
        List<String> added = new ArrayList<>();
        List<String> addedDimensions = new ArrayList<>();
        java.util.Set<String> settled = new java.util.HashSet<>();
        // What each dimension ends up with, including what is added below, so the completion
        // climbs every level: level 3 pins level 2, which in turn pins level 1.
        Map<String, List<String>> chosen = new java.util.HashMap<>();
        java.util.Set<String> grouped = new java.util.HashSet<>();
        java.util.Set<String> detailOnly = new java.util.HashSet<>();
        java.util.ArrayDeque<CaliberList.Scope> pending = new java.util.ArrayDeque<>();
        for (CaliberList.Scope d : scope) {
            chosen.put(d.name(), values(filters, d.name()));
            if (dimensions.contains(d.name())) grouped.add(d.name());
            if (grouped.contains(d.name()) || !chosen.get(d.name()).isEmpty()) {
                settled.add(d.name());
                pending.add(d);
            }
            if (chosen.get(d.name()).isEmpty() && grouped.contains(d.name()) && d.total() != null)
                added.add(d.name() + ":not_in:" + d.total());
        }
        while (!pending.isEmpty()) {
            CaliberList.Scope d = pending.poll();
            CaliberList.Scope upper = CaliberCompiler.upperScope(list, dict, d);
            if (upper == null || settled.contains(upper.name())) continue;
            List<String> picked = chosen.get(d.name());
            boolean detailValues =
                    !picked.isEmpty() && (d.total() == null || !picked.contains(d.total()));
            List<String> pins = detailValues ? chainUppers(list, dict, d, picked) : null;
            if (pins != null) {
                // spec164: one known path above these values: every upper level takes its value.
                List<String> columns = dict.chainOf(d.column()).columns();
                for (int i = 0; i < pins.size(); i++) {
                    CaliberList.Scope s = scopeOfColumn(list, columns.get(i));
                    if (s == null || settled.contains(s.name())) continue;
                    added.add(s.name() + ":eq:" + pins.get(i));
                    chosen.put(s.name(), List.of(pins.get(i)));
                    settled.add(s.name());
                }
                continue;
            }
            if (detailValues || grouped.contains(d.name())) {
                // A detail value only has rows under detail values of every upper level, so the
                // upper level is read from the data (non-summary rows, grouped) rather than from
                // per-value parent settings: a value under two parents comes back as two labelled
                // rows instead of an empty result.
                if (!dimensions.contains(upper.name()) && !addedDimensions.contains(upper.name()))
                    addedDimensions.add(upper.name());
                grouped.add(upper.name());
                if (upper.total() != null) added.add(upper.name() + ":not_in:" + upper.total());
            } else if (grouped.contains(d.name())) {
                addedDimensions.add(upper.name());
                grouped.add(upper.name());
                if (upper.total() != null) added.add(upper.name() + ":not_in:" + upper.total());
            } else if (detailOnly.contains(d.name())) {
                if (upper.total() != null) added.add(upper.name() + ":not_in:" + upper.total());
                detailOnly.add(upper.name());
            } else continue;
            settled.add(upper.name());
            pending.add(upper);
        }
        // spec164: below a level that is grouped or holds a detail value, every lower level of
        // its hierarchy takes its summary value.
        for (DimensionDictionary.Chain chain : dict.chains()) {
            int deepest = -1;
            for (int i = 0; i < chain.columns().size(); i++) {
                CaliberList.Scope s = scopeOfColumn(list, chain.columns().get(i));
                if (s == null) continue;
                List<String> picked = chosen.getOrDefault(s.name(), List.of());
                boolean detail =
                        grouped.contains(s.name())
                                || (!picked.isEmpty()
                                        && (s.total() == null || !picked.contains(s.total())));
                if (detail) deepest = i;
            }
            for (int i = deepest + 1; deepest >= 0 && i < chain.columns().size(); i++) {
                CaliberList.Scope s = scopeOfColumn(list, chain.columns().get(i));
                if (s == null || settled.contains(s.name()) || s.total() == null) continue;
                added.add(s.name() + ":eq:" + s.total());
                settled.add(s.name());
            }
        }
        for (CaliberList.Scope d : scope)
            if (!settled.contains(d.name()) && d.defaultValue() != null)
                added.add(d.name() + ":eq:" + d.defaultValue());
        if (added.isEmpty() && addedDimensions.isEmpty()) return args;
        if (!added.isEmpty()) append(effective, "filters", added.toArray(String[]::new));
        if (!addedDimensions.isEmpty())
            append(effective, "dimensions", addedDimensions.toArray(String[]::new));
        return effective;
    }

    /**
     * spec164: the one upper path (upper level first) above detail values of {@code d} in its
     * hierarchy's combinations; null when the hierarchy is unknown, a value is not in it, or the
     * values sit under different paths (then the upper levels are read from the data, grouped).
     */
    static List<String> chainUppers(
            CaliberList list, DimensionDictionary dict, CaliberList.Scope d, List<String> picked) {
        DimensionDictionary.Chain chain = dict.chainOf(d.column());
        if (chain == null) return null;
        int level = chain.level(d.column());
        if (level <= 0) return null;
        List<String> totals = new ArrayList<>();
        for (String col : chain.columns()) {
            CaliberList.Scope s = scopeOfColumn(list, col);
            totals.add(s == null ? null : s.total());
        }
        java.util.Set<List<String>> paths = new java.util.LinkedHashSet<>();
        for (String v : picked) {
            boolean found = false;
            for (List<String> row : chain.rows()) {
                if (!v.equals(row.get(level))) continue;
                List<String> path = row.subList(0, level);
                boolean detail = true;
                for (int i = 0; i < level; i++)
                    if (path.get(i) == null || path.get(i).equals(totals.get(i))) detail = false;
                if (!detail) continue;
                paths.add(List.copyOf(path));
                found = true;
            }
            if (!found) return null;
        }
        return paths.size() == 1 ? paths.iterator().next() : null;
    }

    /**
     * spec164: a detail value written on a level of a hierarchy is read at the highest level the
     * combinations hold it on (e.g. 赠送 on level 3 is read as level 1, lower levels summary), and
     * one written on a level that never holds it moves to the level that does.
     */
    static Map<String, Object> relocate(
            CaliberList list, DimensionDictionary dict, Map<String, Object> args) {
        if (dict.chains().isEmpty() || args == null) return args;
        List<String> filters = CaliberList.texts(args.get("filters"));
        List<String> out = new ArrayList<>();
        boolean changed = false;
        for (String filter : filters) {
            String[] p = filter.split(":", 3);
            CaliberList.Scope d =
                    p.length == 3 && "eq".equals(p[1]) ? scopeByName(list, p[0]) : null;
            DimensionDictionary.Chain chain = d == null ? null : dict.chainOf(d.column());
            String value = d == null ? null : p[2].strip();
            if (chain == null
                    || value.equals(d.total())
                    || upperFiltered(list, chain, d, filters)) {
                // A value asked under a named upper value (e.g. 三方支付 → 赠送) stays where it is.
                out.add(filter);
                continue;
            }
            int highest = -1;
            for (List<String> row : chain.rows())
                for (int i = 0; i < row.size(); i++)
                    if (value.equals(row.get(i)) && (highest < 0 || i < highest)) highest = i;
            CaliberList.Scope target =
                    highest < 0 ? null : scopeOfColumn(list, chain.columns().get(highest));
            if (target == null || target == d) {
                out.add(filter);
                continue;
            }
            out.add(target.name() + ":eq:" + value);
            changed = true;
        }
        if (!changed) return args;
        Map<String, Object> next = new LinkedHashMap<>(args);
        next.put("filters", out);
        return next;
    }

    private static boolean upperFiltered(
            CaliberList list,
            DimensionDictionary.Chain chain,
            CaliberList.Scope d,
            List<String> filters) {
        for (int i = 0; i < chain.level(d.column()); i++) {
            CaliberList.Scope s = scopeOfColumn(list, chain.columns().get(i));
            if (s == null) continue;
            List<String> picked = values(filters, s.name());
            if (!picked.isEmpty() && (s.total() == null || !picked.contains(s.total())))
                return true;
        }
        return false;
    }

    private static CaliberList.Scope scopeOfColumn(CaliberList list, String column) {
        for (CaliberList.Scope s : list.scenario().scope())
            if (s.column().equalsIgnoreCase(column)) return s;
        return null;
    }

    private static CaliberList.Scope scopeByName(CaliberList list, String name) {
        for (CaliberList.Scope s : list.scenario().scope()) if (s.name().equals(name)) return s;
        return null;
    }

    private static final Set<String> PERIOD_OPERATORS =
            Set.of("eq", "in", "gte", "gt", "lte", "lt");

    /**
     * spec149 P7: each row is a finished statistic of one day or one month. 2026-11-28: the
     * period is a plain dimension over the source column's raw values (so the database can use
     * its index), filtered to one period or grouped by period; there is no time dimension to
     * roll up, and values must be written the way the column stores them.
     */
    private static String time(String cube, CaliberList list, Map<String, Object> args) {
        CaliberList.Time t = list.scenario().time();
        if (t == null) return null;
        String unit = "month".equals(t.grain()) ? "月" : "日";
        // The parameter this table's card tells the model to split by.
        String split = list.lookup() != null ? PlanArgs.GROUP_BY : "dimensions";
        String example = CaliberCompiler.periodFilterExample(t);
        String sample = example.substring(example.lastIndexOf(':') + 1);
        String spec = args.get("time_dimension") instanceof String s ? s.strip() : "";
        if (!spec.isEmpty())
            return "指标 "
                    + cube
                    + " 没有 time_dimension：时间是普通维度 period，按表里的原值筛选，例如 filters 中写 "
                    + example
                    + "；问多个"
                    + unit
                    + "时在 "
                    + split
                    + " 中加入 period 逐"
                    + unit
                    + "列出。";
        boolean grouped =
                CaliberList.texts(args.get("dimensions")).contains(CaliberCompiler.PERIOD);
        boolean filtered = false;
        boolean several = false;
        for (String filter : CaliberList.texts(args.get("filters"))) {
            String[] parts = filter.split(":", 3);
            if (!isPeriodFilter(filter)) continue;
            String op = parts.length < 2 ? "" : parts[1].strip().toLowerCase(java.util.Locale.ROOT);
            if (!PERIOD_OPERATORS.contains(op) || parts.length < 3)
                return "指标 "
                        + cube
                        + " 的 period 只能用 eq、in 或 gte/gt/lte/lt 按原值筛选，例如 "
                        + example
                        + "。";
            List<String> values = new ArrayList<>();
            for (String v : parts[2].split(",")) if (!v.isBlank()) values.add(v.strip());
            if (values.isEmpty()) return "指标 " + cube + " 的 period 筛选值不能为空，例如 " + example + "。";
            for (String v : values)
                if (!CaliberCompiler.periodValueMatches(t, v))
                    return "指标 "
                            + cube
                            + " 的 period 按来源列 "
                            + t.column()
                            + " 的原值筛选，取值形如 "
                            + sample
                            + "，不能写「"
                            + v
                            + "」；例如 "
                            + example
                            + "。";
            filtered = true;
            if (!"eq".equals(op) && !("in".equals(op) && values.size() == 1)) several = true;
        }
        if (!filtered) return "指标 " + cube + " 必须在 filters 中指定 period，例如 " + example + "。";
        if (several && !grouped)
            return "指标 "
                    + cube
                    + " 的每行是某一"
                    + unit
                    + "预先算好的统计结果，筛选了多个"
                    + unit
                    + "时必须在 "
                    + split
                    + " 中加入 period 逐"
                    + unit
                    + "列出，不能把多"
                    + unit
                    + "的值相加。问一段时间就按"
                    + unit
                    + "逐个列出；问月活等跨周期的数，读文档定义的那一"
                    + unit
                    + "（如月末）的值，文档没定义时先问用户，不要相加或平均；口径说明（caliber_info）写了考核方式（如近4个月月均）时，"
                    + "按 period 分组查出各期后用 compute 按考核方式取平均。";
        return null;
    }

    /**
     * spec149 P7: whether a Cube was generated from a caliber list. Its rows are finished
     * statistics of different calibers, periods or scopes, so they are never totalled.
     */
    public static boolean generatedCube(Path published, Object cubeArgument) {
        String cube = CaliberList.text(cubeArgument);
        if (published == null || cube == null || !cube.matches("[A-Za-z0-9_]{1,128}")) return false;
        Map<String, Object> meta =
                read(published.resolve("cubes").resolve(cube).resolve("metadata.yml"));
        Map<String, Object> props = meta == null ? null : CaliberList.map(meta.get("properties"));
        return props != null && CaliberList.text(props.get(CaliberCompiler.GENERATED_BY)) != null;
    }

    /** Only published scope dimensions can be probed; the period and caliber stay fixed. */
    public static CaliberList.Scope scopeDimension(
            Path published, Object cubeArgument, String dimension) {
        String cube = CaliberList.text(cubeArgument);
        if (published == null || cube == null || !cube.matches("[A-Za-z0-9_]{1,128}")) return null;
        var meta = read(published.resolve("cubes").resolve(cube).resolve("metadata.yml"));
        var props = meta == null ? null : CaliberList.map(meta.get("properties"));
        String path =
                props == null ? null : CaliberList.text(props.get(CaliberCompiler.GENERATED_BY));
        var list = path == null ? null : list(published, path);
        return list == null || list.lookup() != null
                ? null
                : list.scenario().scope().stream()
                        .filter(scope -> scope.name().equals(dimension))
                        .findFirst()
                        .orElse(null);
    }

    /**
     * 2026-11-25 (user decision): results of different calibers are never added, not even when
     * the user asks for a total (the model added 篮球通 and 足球通 by itself). A result with several
     * rows carries this note; one row needs none.
     */
    public static String noSumNote(String payload) {
        if (payload == null) return "";
        try {
            com.fasterxml.jackson.databind.JsonNode rows =
                    new ObjectMapper().readTree(payload.strip()).path("rows");
            if (!rows.isArray() || rows.size() < 2) return "";
        } catch (IOException | RuntimeException e) {
            return "";
        }
        return "\n\n**口径结果说明（平台）：** 以上各行是不同口径、不同时间或不同范围预先算好的统计结果，"
                + "口径之间可能重叠或包含，任何情况下都不能相加。用户要求合计、加起来、一共时，分别列出各行数值，"
                + "说明这些人数不能相加（同一用户可能同时属于多个口径），不要给出合计，也不要用 compute 相加。"
                + "例外：口径说明写了考核方式（如近4个月月均）时，可以用 compute 对同一口径的各期取平均，再与考核目标比较。";
    }

    /**
     * spec149 P7: a generated measure is null when one result meets several rows (some dimension
     * was left open) or the row has no value. Such a result is refused instead of shown, since the
     * model would otherwise report it as missing data. Returns the refusal, or null.
     */
    public static String checkResult(Path published, Map<String, Object> args, String payload) {
        String cube = CaliberList.text(args == null ? null : args.get("cube"));
        if (cube == null || !cube.matches("[A-Za-z0-9_]{1,128}") || payload == null) return null;
        Map<String, Object> meta =
                read(published.resolve("cubes").resolve(cube).resolve("metadata.yml"));
        Map<String, Object> props = meta == null ? null : CaliberList.map(meta.get("properties"));
        if (props == null || CaliberList.text(props.get(CaliberCompiler.GENERATED_BY)) == null)
            return null;
        // spec159: an empty completion value is a caliber without data, reported by its state.
        if (CaliberAssessment.OWNER.equals(
                CaliberList.text(props.get(CaliberCompiler.GENERATED_BY)))) return null;
        List<String> measures = new ArrayList<>();
        for (String m : CaliberList.texts(args.get("measures")))
            for (String part : m.split(",")) if (!part.isBlank()) measures.add(part.strip());
        if (measures.isEmpty()) return null;
        try {
            com.fasterxml.jackson.databind.JsonNode root =
                    new ObjectMapper().readTree(payload.strip());
            com.fasterxml.jackson.databind.JsonNode rows = root.path("rows");
            if (!rows.isArray()) return null;
            List<String> columns = new ArrayList<>();
            for (com.fasterxml.jackson.databind.JsonNode c : root.path("columns"))
                columns.add(c.isTextual() ? c.asText() : c.path("name").asText());
            int empty = 0;
            for (com.fasterxml.jackson.databind.JsonNode row : rows)
                for (String m : measures) {
                    com.fasterxml.jackson.databind.JsonNode v =
                            row.isArray() ? row.path(columns.indexOf(m)) : row.path(m);
                    if (columns.contains(m) || row.isObject())
                        if (v.isMissingNode() || v.isNull()) empty++;
                }
            if (empty == 0) return null;
            return "指标 "
                    + cube
                    + " 有 "
                    + empty
                    + " 个结果为空：每个结果只能对应一行统计数据，为空说明对应了多行（有维度没定下来：口径、每个范围维度和 period"
                    + " 都要筛选单值或分组），或该行本身没有值。请检查后重新查询，不要把空值当作 0，也不要改用相加的方式。";
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /** The most calibers one card lists; a grouped query over a long list shows the first ones. */
    static final int CARD_LIMIT = 20;

    /**
     * spec158 C: what a query on a generated caliber Cube read, for the card shown with the
     * answer: each caliber's condition, unit, note (with the assessment target) and source, plus
     * the period and scope values of the call. Read from the published list the query ran on, so
     * a caller sees only calibers of a knowledge base it may already query. Null for other Cubes.
     */
    public static Map<String, Object> card(
            Path published, Map<String, Object> args, String payload) {
        String cube = CaliberList.text(args == null ? null : args.get("cube"));
        if (published == null || cube == null || !cube.matches("[A-Za-z0-9_]{1,128}")) return null;
        Map<String, Object> meta =
                read(published.resolve("cubes").resolve(cube).resolve("metadata.yml"));
        Map<String, Object> props = meta == null ? null : CaliberList.map(meta.get("properties"));
        String listPath =
                props == null ? null : CaliberList.text(props.get(CaliberCompiler.GENERATED_BY));
        CaliberList list = listPath == null ? null : list(published, listPath);
        if (list == null) return null;
        List<String> filters = CaliberList.texts(args.get("filters"));
        List<String> dimensions = CaliberList.texts(args.get("dimensions"));
        LinkedHashSet<String> names = new LinkedHashSet<>(values(filters, "caliber"));
        if (names.isEmpty() || dimensions.contains("caliber"))
            names.addAll(rowValues(payload, "caliber"));
        Map<String, CaliberList.Caliber> byName = new java.util.LinkedHashMap<>();
        for (CaliberList.Caliber c : list.calibers()) byName.put(c.name(), c);
        List<Map<String, Object>> calibers = new ArrayList<>();
        List<CaliberRows.Dimension> rowDimensions =
                list.lookup() == null
                        ? List.of()
                        : CaliberRows.dimensions(
                                list, DimensionDictionary.read(published, listPath));
        if (list.lookup() != null) {
            List<String> picked = new ArrayList<>();
            List<String> condition = new ArrayList<>();
            for (CaliberRows.Dimension d : rowDimensions) {
                if (dimensions.contains(d.name())) continue;
                List<String> values = new ArrayList<>(values(filters, d.name()));
                values.removeAll(d.totals());
                if (values.isEmpty()) continue;
                picked.addAll(values);
                condition.add(d.label() + "=" + String.join("、", values));
            }
            calibers.add(
                    Map.of(
                            "name",
                            picked.isEmpty()
                                    ? "整体"
                                    : String.join(" · ", new LinkedHashSet<>(picked)),
                            "condition",
                            condition.isEmpty()
                                    ? "各维度取汇总"
                                    : String.join("；", condition) + "；其余取汇总"));
        }
        for (String name : names) {
            CaliberList.Caliber c = byName.get(name);
            if (c == null) continue;
            if (calibers.size() == CARD_LIMIT) break;
            Map<String, Object> m = new java.util.LinkedHashMap<>();
            m.put("name", c.name());
            put(m, "system", c.group());
            put(m, "condition", CaliberCompiler.condition(list, c));
            put(m, "unit", unit(list, c));
            put(m, "note", c.note());
            put(m, "pending", c.pending());
            put(m, "document", document(list, c));
            calibers.add(m);
        }
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        String subject = list.scenario().subject();
        out.put("subject", subject == null || subject.isBlank() ? list.model() : subject);
        out.put("list", listPath);
        List<String> measures = new ArrayList<>();
        for (String m : CaliberList.texts(args.get("measures")))
            for (String part : m.split(","))
                for (CaliberList.Measure x : list.scenario().measures())
                    if (x.name().equals(part.strip()))
                        measures.add(
                                (x.label() == null ? x.column() : x.label())
                                        + (x.unit() == null ? "" : "（" + x.unit() + "）"));
        if (!measures.isEmpty()) out.put("measures", measures);
        out.put("calibers", calibers);
        if (names.size() > calibers.size()) out.put("more", names.size() - calibers.size());
        if (list.scenario().time() != null) {
            String period = selection(filters, dimensions, CaliberCompiler.PERIOD);
            if (period != null) out.put("period", period);
        }
        List<Map<String, String>> scopes = new ArrayList<>();
        for (CaliberRows.Dimension d : rowDimensions)
            if (dimensions.contains(d.name()))
                scopes.add(Map.of("label", d.label(), "value", "分组列出"));
        for (CaliberList.Scope d : list.scenario().scope()) {
            if (list.lookup() != null) break;
            String value = selection(filters, dimensions, d.name());
            if (value != null)
                scopes.add(Map.of("label", CaliberCompiler.label(d), "value", value));
        }
        if (!scopes.isEmpty()) out.put("scopes", scopes);
        return out;
    }

    /** Readable filter of one dimension, e.g. "202610", "≥ 202607、≤ 202610" or "分组列出". */
    private static String selection(
            List<String> filters, List<String> dimensions, String dimension) {
        List<String> parts = new ArrayList<>();
        for (String filter : filters) {
            String[] p = filter.split(":", 3);
            if (p.length < 3 || !p[0].equals(dimension)) continue;
            String op =
                    switch (p[1]) {
                        case "gte" -> "≥ ";
                        case "gt" -> "> ";
                        case "lte" -> "≤ ";
                        case "lt" -> "< ";
                        case "eq", "in" -> "";
                        default -> p[1] + " ";
                    };
            parts.add(op + String.join("、", p[2].split(",")));
        }
        if (dimensions.contains(dimension)) parts.add("分组列出");
        return parts.isEmpty() ? null : String.join("，", parts);
    }

    static List<String> values(List<String> filters, String dimension) {
        List<String> out = new ArrayList<>();
        for (String filter : filters) {
            String[] p = filter.split(":", 3);
            if (p.length == 3 && p[0].equals(dimension) && SELECTING.contains(p[1]))
                for (String v : p[2].split(",")) if (!v.isBlank()) out.add(v.strip());
        }
        return out;
    }

    static List<String> rowValues(String payload, String column) {
        List<String> out = new ArrayList<>();
        if (payload == null) return out;
        try {
            com.fasterxml.jackson.databind.JsonNode root =
                    new ObjectMapper().readTree(payload.strip());
            List<String> columns = new ArrayList<>();
            for (com.fasterxml.jackson.databind.JsonNode c : root.path("columns"))
                columns.add(c.isTextual() ? c.asText() : c.path("name").asText());
            int at = columns.indexOf(column);
            for (com.fasterxml.jackson.databind.JsonNode row : root.path("rows")) {
                com.fasterxml.jackson.databind.JsonNode v =
                        row.isArray() ? row.path(at) : row.path(column);
                if (v.isValueNode() && !v.isNull()) out.add(v.asText());
            }
        } catch (IOException | RuntimeException e) {
            return out;
        }
        return out;
    }

    private static String unit(CaliberList list, CaliberList.Caliber c) {
        if (c.unit() != null) return c.unit();
        List<String> units =
                list.scenario().measures().stream()
                        .map(CaliberList.Measure::unit)
                        .filter(java.util.Objects::nonNull)
                        .distinct()
                        .toList();
        return units.isEmpty() ? null : String.join("、", units);
    }

    private static String document(CaliberList list, CaliberList.Caliber c) {
        String declared = c.source() == null ? null : CaliberList.text(c.source().get("document"));
        if (declared != null) return declared;
        return list.documents().size() == 1 ? list.documents().keySet().iterator().next() : null;
    }

    private static void put(Map<String, Object> m, String key, String value) {
        if (value != null && !value.isBlank()) m.put(key, value);
    }

    private static List<String> nearestValues(List<String> values, String value) {
        record Scored(String value, int score) {}
        return values.stream()
                .map(v -> new Scored(v, common(v, value) + prefix(v, value)))
                .filter(s -> common(s.value(), value) >= Math.min(2, value.length()))
                .sorted(Comparator.comparingInt(Scored::score).reversed())
                .limit(5)
                .map(Scored::value)
                .toList();
    }

    /**
     * spec149 P5: a table with a published caliber list is read through its Cube; a raw SQL query
     * on it would rebuild the six-level conditions by guessing. Returns the refusal, or null.
     */
    public static String checkSql(Path published, String sql) {
        if (sql == null || published == null) return null;
        // The source table and the generated View both carry overlapping calibers and summary
        // rows; only the Cube's query gate keeps them apart.
        Map<String, String> cubes = new java.util.LinkedHashMap<>();
        for (Map.Entry<String, String> entry : CaliberCompiler.lists(published).entrySet()) {
            CaliberList.Parsed parsed = CaliberList.parse(entry.getKey(), entry.getValue());
            if (!parsed.ok()) continue;
            cubes.put(parsed.list().model(), parsed.list().cubeName());
            cubes.put(parsed.list().viewName(), parsed.list().cubeName());
        }
        if (Files.isRegularFile(published.resolve(CaliberAssessment.VIEW_PATH)))
            cubes.put(CaliberAssessment.VIEW, CaliberAssessment.CUBE);
        if (cubes.isEmpty()) return null;
        String code = stripLiterals(sql);
        for (Map.Entry<String, String> e : cubes.entrySet()) {
            java.util.regex.Pattern table =
                    java.util.regex.Pattern.compile(
                            "(?i)(?<![\\p{L}\\p{N}_])"
                                    + java.util.regex.Pattern.quote(e.getKey())
                                    + "(?![\\p{L}\\p{N}_])");
            if (table.matcher(code).find())
                return "表 "
                        + e.getKey()
                        + " 属于已发布的口径清单，请用指标 "
                        + e.getValue()
                        + " 的 query_cube 按口径名取数，不要对原表写 SQL 拼取数条件；清单里没有用户要的口径或范围时，告诉用户并给出最接近的口径。";
        }
        return null;
    }

    /** SQL with string literals and comments blanked, so only identifiers are matched. */
    static String stripLiterals(String sql) {
        StringBuilder out = new StringBuilder(sql.length());
        int i = 0;
        while (i < sql.length()) {
            char c = sql.charAt(i);
            if (c == '\'') {
                int j = i + 1;
                while (j < sql.length()) {
                    if (sql.charAt(j) == '\'' && j + 1 < sql.length() && sql.charAt(j + 1) == '\'')
                        j += 2;
                    else if (sql.charAt(j) == '\'') break;
                    else j++;
                }
                out.append(' ');
                i = j + 1;
            } else if (c == '-' && i + 1 < sql.length() && sql.charAt(i + 1) == '-') {
                int j = sql.indexOf('\n', i);
                i = j < 0 ? sql.length() : j;
            } else if (c == '/' && i + 1 < sql.length() && sql.charAt(i + 1) == '*') {
                int j = sql.indexOf("*/", i + 2);
                i = j < 0 ? sql.length() : j + 2;
            } else if (c == '"' || c == '`') {
                out.append(' ');
                i++;
            } else {
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }

    private static List<String> names(CaliberList list) {
        return list.calibers().stream().map(CaliberList.Caliber::name).toList();
    }

    /**
     * Calibers sharing a run of at least two characters with the user's wording, closest first.
     * A shared beginning weighs extra: in "足球会员" the subject is "足球", while "会员" is a
     * generic suffix many calibers share.
     */
    static List<String> nearest(CaliberList list, String value) {
        record Scored(String name, int score) {}
        List<Scored> scored = new ArrayList<>();
        for (CaliberList.Caliber c : list.calibers()) {
            int overlap = common(c.name(), value);
            int score = overlap + prefix(c.name(), value);
            for (String s : c.synonyms()) {
                overlap = Math.max(overlap, common(s, value));
                score = Math.max(score, common(s, value) + prefix(s, value));
            }
            if (overlap >= 2) scored.add(new Scored(c.name(), score));
        }
        Set<String> out = new LinkedHashSet<>();
        scored.stream()
                .sorted(Comparator.comparingInt(Scored::score).reversed())
                .limit(5)
                .forEach(s -> out.add(s.name()));
        return List.copyOf(out);
    }

    private static int prefix(String a, String b) {
        int n = 0;
        while (n < a.length() && n < b.length() && a.charAt(n) == b.charAt(n)) n++;
        return n;
    }

    /** Length of the longest common substring. */
    private static int common(String a, String b) {
        int best = 0;
        int[] prev = new int[b.length() + 1];
        for (int i = 1; i <= a.length(); i++) {
            int[] cur = new int[b.length() + 1];
            for (int j = 1; j <= b.length(); j++)
                if (a.charAt(i - 1) == b.charAt(j - 1)) {
                    cur[j] = prev[j - 1] + 1;
                    best = Math.max(best, cur[j]);
                }
            prev = cur;
        }
        return best;
    }

    /** Several {@code period:eq} filters can never hold at once; they mean each of the periods. */
    static Map<String, Object> mergePeriods(Map<String, Object> args) {
        String eq = CaliberCompiler.PERIOD + ":eq:";
        List<String> filters = CaliberList.texts(args.get("filters"));
        Set<String> periods = new LinkedHashSet<>();
        for (String f : filters) if (f.startsWith(eq)) periods.add(f.substring(eq.length()));
        if (periods.size() < 2) return args;
        List<String> kept = new ArrayList<>(filters);
        kept.removeIf(f -> f.startsWith(eq));
        kept.add(CaliberCompiler.PERIOD + ":in:" + String.join(",", periods));
        Map<String, Object> out = new LinkedHashMap<>(args);
        out.put("filters", kept);
        List<String> dimensions = new ArrayList<>(CaliberList.texts(args.get("dimensions")));
        if (!dimensions.contains(CaliberCompiler.PERIOD)) dimensions.add(CaliberCompiler.PERIOD);
        out.put("dimensions", dimensions);
        return out;
    }

    /** A query with its time written as {@code period}; {@code note} says which periods it reads. */
    public record Timed(Map<String, Object> args, String note) {}

    /**
     * spec166: Wren's own way to write time, {@code time_dimension: name:granularity:start,end},
     * on a table with lookup, whose time is the plain dimension {@code period}. The end is
     * exclusive as in Wren; one value, or twice the same, is that period. Anything it cannot read
     * is left for the checks that follow.
     */
    public static Timed timeAsPeriod(Path published, Map<String, Object> args) {
        String spec = args == null ? null : CaliberList.text(args.get("time_dimension"));
        if (spec == null || spec.isBlank()) return new Timed(args, null);
        String path = listPath(published, CaliberList.text(args.get("cube")));
        CaliberList list = path == null ? null : list(published, path);
        if (list == null || list.lookup() == null) return new Timed(args, null);
        CaliberList.Time t = list.scenario().time();
        String[] parts = spec.strip().split(":", 3);
        Map<String, Object> out = new LinkedHashMap<>(args);
        out.remove("time_dimension");
        boolean several = parts.length < 3;
        String note = null;
        if (parts.length == 3 && !hasPeriodFilter(args)) {
            String[] range = parts[2].split(",", -1);
            LocalDate from = day(range[0]);
            LocalDate to = range.length == 1 ? from : range.length == 2 ? day(range[1]) : null;
            if (from == null || to == null || to.isBefore(from)) return new Timed(args, null);
            LocalDate last = to.equals(from) ? to : to.minusDays(1);
            String first = CaliberCompiler.periodValue(t, from);
            String end = CaliberCompiler.periodValue(t, last);
            List<String> filters = new ArrayList<>(CaliberList.texts(args.get("filters")));
            several = !first.equals(end);
            if (several) {
                filters.add(CaliberCompiler.PERIOD + ":gte:" + first);
                filters.add(CaliberCompiler.PERIOD + ":lte:" + end);
                note = "time_dimension 的结束时间不包含在内，本次取的是 " + first + " 至 " + end + "（两端都含）。";
            } else filters.add(CaliberCompiler.PERIOD + ":eq:" + first);
            out.put("filters", filters);
        }
        if (several) {
            List<String> dimensions = new ArrayList<>(CaliberList.texts(args.get("dimensions")));
            if (!dimensions.contains(CaliberCompiler.PERIOD))
                dimensions.add(CaliberCompiler.PERIOD);
            out.put("dimensions", dimensions);
        }
        return new Timed(out, note);
    }

    /**
     * A caliber's display unit belongs to its converted value: next to the stored one, minutes
     * were reported as 万小时. A query asking for the unit therefore reads the
     * converted value, when every caliber has one.
     */
    public static Map<String, Object> valueWithUnit(Path published, Map<String, Object> args) {
        if (args == null
                || !CaliberList.texts(args.get("dimensions")).contains(CaliberCompiler.VALUE_UNIT))
            return args;
        String path = listPath(published, CaliberList.text(args.get("cube")));
        CaliberList list = path == null ? null : list(published, path);
        if (list == null
                || list.calibers().isEmpty()
                || list.calibers().stream().anyMatch(c -> c.value() == null)) return args;
        List<String> raw =
                list.scenario().measures().stream().map(CaliberList.Measure::name).toList();
        List<String> measures = new ArrayList<>(CaliberList.texts(args.get("measures")));
        if (!measures.removeIf(raw::contains)) return args;
        if (!measures.contains(CaliberCompiler.VALUE_MEASURE))
            measures.add(0, CaliberCompiler.VALUE_MEASURE);
        Map<String, Object> out = new LinkedHashMap<>(args);
        out.put("measures", measures);
        return out;
    }

    /** A day written as 2026-12-05, 20261205, 2026-12 or 202612, or null. */
    private static LocalDate day(String text) {
        String digits = text.strip().replaceAll("[T ].*$", "").replace("-", "");
        try {
            if (digits.matches("\\d{6}")) digits += "01";
            return digits.matches("\\d{8}")
                    ? LocalDate.parse(digits, java.time.format.DateTimeFormatter.BASIC_ISO_DATE)
                    : null;
        } catch (java.time.DateTimeException e) {
            return null;
        }
    }

    /** The list a Cube was generated from, or null. */
    static String listPath(Path published, String cube) {
        if (published == null || cube == null || !cube.matches("[A-Za-z0-9_]{1,128}")) return null;
        Map<String, Object> meta =
                read(published.resolve("cubes").resolve(cube).resolve("metadata.yml"));
        Map<String, Object> props = meta == null ? null : CaliberList.map(meta.get("properties"));
        return props == null ? null : CaliberList.text(props.get(CaliberCompiler.GENERATED_BY));
    }

    static CaliberList list(Path published, String listPath) {
        if (!listPath.matches("calibers/[a-z0-9_-]{1,64}\\.yml")) return null;
        Path file = published.resolve(listPath);
        try {
            if (!Files.isRegularFile(file)) return null;
            return CaliberList.parse(listPath, Files.readString(file, StandardCharsets.UTF_8))
                    .list();
        } catch (IOException e) {
            return null;
        }
    }

    static Map<String, Object> read(Path file) {
        try {
            return Files.isRegularFile(file)
                    ? CaliberList.map(YAML.readValue(file.toFile(), Object.class))
                    : null;
        } catch (IOException e) {
            return null;
        }
    }
}
