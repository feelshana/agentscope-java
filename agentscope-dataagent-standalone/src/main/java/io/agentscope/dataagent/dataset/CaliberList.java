package io.agentscope.dataagent.dataset;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import java.io.IOException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * One table's caliber list (spec149): the usage scenario and the named calibers, each a fixed set
 * of conditions over the table's columns. It is the single source of truth for the generated
 * caliber View and Cube; the parser only checks structure, column existence is checked by the
 * compiler against the model.
 */
public record CaliberList(
        String model,
        String name,
        Scenario scenario,
        String unrestricted,
        List<Caliber> calibers,
        Map<String, String> documents,
        // 2026-12-06: assessment items the platform has no data for, bound to their mains.
        List<Offline> offline,
        // spec165: set when questions on this table are located by the user's own words.
        Lookup lookup) {

    /** A wording people confirmed: each of {@code say} means the conditions of {@code where}. */
    public record Wording(List<String> say, Map<String, String> where) {}

    /**
     * spec165: the table's switch to locating rows by the user's words. Written by a person only;
     * removing it returns the table to its calibers.
     *
     * @param totals summary values of the condition columns
     * @param defaults what the table means when the question does not say (column to value)
     * @param read {@code full} reads the whole table for the name catalog; null leaves it to the
     *     table's source
     */
    public record Lookup(
            List<String> totals, Map<String, String> defaults, List<Wording> words, String read) {
        public static final String FULL = "full";
    }

    public static final String DIRECTORY = "calibers";

    /**
     * Calibers whose conditions are identical read the same rows, so they are only distinct when
     * each reports its own measure column ({@code value.measure}), e.g. a duration and a share of
     * one product. A caliber without a value reports the list's default measure.
     */
    public List<String> twinProblems() {
        List<String> out = new ArrayList<>();
        Map<Map<String, List<String>>, List<Caliber>> byWhere = new LinkedHashMap<>();
        for (Caliber c : calibers)
            byWhere.computeIfAbsent(new java.util.TreeMap<>(c.where()), k -> new ArrayList<>())
                    .add(c);
        boolean severalMeasures = scenario.measures().size() > 1;
        Measure fallback = scenario.defaultMeasure();
        for (List<Caliber> twins : byWhere.values())
            for (int i = 1; i < twins.size(); i++)
                for (int j = 0; j < i; j++) {
                    Caliber a = twins.get(j);
                    Caliber b = twins.get(i);
                    String ma = measureOf(a, fallback);
                    String mb = measureOf(b, fallback);
                    if (ma != null && mb != null && !ma.equalsIgnoreCase(mb)) continue;
                    out.add(
                            "口径「"
                                    + b.name()
                                    + "」与「"
                                    + a.name()
                                    + "」的条件完全相同"
                                    + (severalMeasures
                                            ? "，且取同一指标列；条件相同的口径要取不同的指标列：编辑口径时选择“指标列”"
                                            : ""));
                    break;
                }
        return out;
    }

    private static String measureOf(Caliber c, Measure fallback) {
        if (c.value() != null) return c.value().measure();
        return fallback == null ? null : fallback.column();
    }

    /** Whether the list writes no calibers, so the whole table is one statistic. */
    public boolean wholeTable() {
        return calibers.size() == 1
                && WHOLE_TABLE.equals(calibers.get(0).name())
                && calibers.get(0).where().isEmpty();
    }

    static final String DEFAULT_UNRESTRICTED = "不限";

    /**
     * 2026-12-08: the name of the one implicit caliber of a list that writes no calibers — a
     * summary table whose rows differ only by period and scope (summary vs. detail values), with
     * no columns that must be fixed together. The whole table is one statistic.
     */
    public static final String WHOLE_TABLE = "整表";

    static final Pattern IDENTIFIER = Pattern.compile("[\\p{L}_][\\p{L}\\p{N}_]{0,63}");
    private static final Pattern ASCII_IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z0-9_]{0,63}");
    private static final Set<String> FORMATS = Set.of("yyyymm", "yyyymmdd", "date");
    private static final Set<String> GRAINS = Set.of("day", "month");
    private static final ObjectMapper YAML = new ObjectMapper(new YAMLFactory());

    /**
     * spec149 P5: a measure's wordings, and whether it answers a question that names only the
     * table's audience ("会员数"). At most one measure of a list is the default.
     */
    public record Measure(
            String column,
            String name,
            String label,
            String description,
            List<String> synonyms,
            boolean isDefault,
            // spec149 P7-4: shown with every value; omitted when the document gives none.
            String unit,
            // spec149 P7-4: "month_to_date" when a day's row holds the month so far, so a month
            // is read from its last day; null when a row holds only its own period.
            String period) {
        public static final String MONTH_TO_DATE = "month_to_date";

        public Measure(
                String column,
                String name,
                String label,
                String description,
                List<String> synonyms,
                boolean isDefault) {
            this(column, name, label, description, synonyms, isDefault, null, null);
        }
    }

    /** spec149 P5: a table selection key (business or audience) and its wordings. */
    public record Key(String name, List<String> synonyms) {
        public List<String> all() {
            List<String> out = new ArrayList<>();
            out.add(name);
            out.addAll(synonyms);
            return out;
        }
    }

    /**
     * spec149 P5: a scope dimension (province, channel, payment) kept as a column of the generated
     * View and a dimension of the Cube. Summary rows ({@code total}) and detail rows coexist, so a
     * query must pick values or group by it; {@code defaultValue} is used when the user names
     * none. {@code values}, when listed, are the only values a query may filter on.
     */
    public record Scope(
            String column,
            String name,
            String label,
            String total,
            String defaultValue,
            List<String> values,
            String description,
            List<String> synonyms) {
        public Scope {
            values = values == null ? List.of() : List.copyOf(values);
            synonyms = synonyms == null ? List.of() : List.copyOf(synonyms);
        }

        public Scope(
                String column,
                String name,
                String label,
                String total,
                String defaultValue,
                List<String> values) {
            this(column, name, label, total, defaultValue, values, null, List.of());
        }
    }

    public record Time(String column, String grain, String format) {}

    /**
     * spec156: a question route of the table. When the user's question uses one of {@code ask},
     * the selection rules send it to this table, reading {@code measures} (measure names, shown
     * side by side) and, when given, {@code calibers}. Written from documents or from the user's
     * own words in chat; the platform renders it, it never routes a query itself.
     */
    public record Route(
            List<String> ask, List<String> measures, List<String> calibers, String note) {}

    public record Scenario(
            String subject,
            String description,
            Time time,
            List<Measure> measures,
            Map<String, String> fixedScope,
            List<String> useFor,
            List<String> notFor,
            Key business,
            Key audience,
            List<Scope> scope,
            // spec156: question routes, rendered first in the selection rules.
            List<Route> routes) {
        public Scenario(
                String subject,
                String description,
                Time time,
                List<Measure> measures,
                Map<String, String> fixedScope,
                List<String> useFor,
                List<String> notFor,
                Key business,
                Key audience,
                List<Scope> scope) {
            this(
                    subject,
                    description,
                    time,
                    measures,
                    fixedScope,
                    useFor,
                    notFor,
                    business,
                    audience,
                    scope,
                    List.of());
        }

        public Measure defaultMeasure() {
            return measures.stream().filter(Measure::isDefault).findFirst().orElse(null);
        }
    }

    /**
     * 2026-12-06 (user decision): an assessment item that is not sourced from the platform (filled
     * in offline). It has no conditions or value; it is listed in the assessment results with its
     * main so an answer names it and says where its data comes from. {@code target} is the
     * document's wording, e.g. 5部 or 5省突破、收入500万.
     */
    public record Offline(
            String name, String owner, String item, String role, String main, String target) {}

    /** {@code where} maps a column to one value or several candidates (IN). */
    public record Caliber(
            String name,
            String group,
            Map<String, List<String>> where,
            List<String> synonyms,
            String note,
            String pending,
            // "sum" when a person confirmed that rows of several candidate values add up.
            String combine,
            Map<String, Object> source,
            Map<String, Object> conflict,
            // spec149 P7-4: a caliber's own unit, e.g. one key-value KPI per caliber.
            String unit,
            // spec159: conditions that change with the period, e.g. a renamed product value.
            List<PeriodWhere> whereByPeriod,
            // spec159: the measure this caliber reports, converted to its display unit.
            Value value,
            // spec159: how the caliber is assessed against a target; null when it is not.
            Assess assess) {
        public Caliber {
            whereByPeriod = whereByPeriod == null ? List.of() : List.copyOf(whereByPeriod);
        }

        public Caliber(
                String name,
                String group,
                Map<String, List<String>> where,
                List<String> synonyms,
                String note,
                String pending,
                String combine,
                Map<String, Object> source,
                Map<String, Object> conflict,
                String unit) {
            this(
                    name, group, where, synonyms, note, pending, combine, source, conflict, unit,
                    List.of(), null, null);
        }

        public Caliber(
                String name,
                String group,
                Map<String, List<String>> where,
                List<String> synonyms,
                String note,
                String pending,
                String combine,
                Map<String, Object> source,
                Map<String, Object> conflict) {
            this(name, group, where, synonyms, note, pending, combine, source, conflict, null);
        }

        /** Every condition column, the common ones and those of each period segment. */
        public Set<String> conditionColumns() {
            Set<String> out = new LinkedHashSet<>(where.keySet());
            for (PeriodWhere p : whereByPeriod) out.addAll(p.where().keySet());
            return out;
        }

        /** Whether some condition lists several values whose rows are added (combine: sum). */
        public boolean combined() {
            if (where.values().stream().anyMatch(v -> v.size() > 1)) return true;
            for (PeriodWhere p : whereByPeriod)
                if (p.where().values().stream().anyMatch(v -> v.size() > 1)) return true;
            return false;
        }
    }

    /**
     * spec159: conditions applying from {@code from} to {@code to} (inclusive, written as the
     * period column stores them). Segments of one caliber are ordered, do not overlap and leave no
     * gap, so a renamed value is read under its old name before and its new name after.
     */
    public record PeriodWhere(String from, String to, Map<String, List<String>> where) {}

    /**
     * spec159: the value a caliber reports. {@code measure} is a measure column of the list;
     * {@code stored} says whether each period holds its own value ({@code monthly}) or the year so
     * far ({@code ytd_cumulative}); the stored value times {@code scale} and divided by {@code
     * divisor} is in {@code unit}. A scale is written as a number ({@code 0.0001}) or a fraction
     * ({@code 1/600000}, minutes to 万小时), since some conversions have no finite decimal.
     */
    public record Value(
            String measure, String stored, String unit, BigDecimal scale, BigDecimal divisor) {
        public static final String MONTHLY = "monthly";
        public static final String YTD_CUMULATIVE = "ytd_cumulative";

        public Value(String measure, String stored, String unit, BigDecimal scale) {
            this(measure, stored, unit, scale, BigDecimal.ONE);
        }

        /** The scale as written back: {@code 0.0001} or {@code 1/600000}. */
        public String scaleText() {
            String head = scale.stripTrailingZeros().toPlainString();
            return divisor.compareTo(BigDecimal.ONE) == 0
                    ? head
                    : head + "/" + divisor.stripTrailingZeros().toPlainString();
        }
    }

    /**
     * spec159: a caliber assessed against a target, copied from the assessment document. The
     * compiler turns it into SQL; the model never computes it. {@code main} names the main
     * indicator a deduction item belongs to.
     */
    public record Assess(
            String owner,
            String item,
            String role,
            String main,
            String method,
            String from,
            String to,
            BigDecimal target,
            String op) {
        public static final String MAIN = "main";
        public static final String DEDUCTION = "deduction";
        public static final Set<String> METHODS = Set.of("avg", "sum", "latest", "any_reach");
        public static final Set<String> OPS = Set.of(">=", "<=");
    }

    /** The parsed list, or the problems that make it unusable (Chinese, shown to the assistant). */
    public record Parsed(CaliberList list, List<String> errors) {
        public boolean ok() {
            return list != null && errors.isEmpty();
        }
    }

    /** Base name of the generated View ({@code <name>_caliber}) and Cube ({@code <name>_metrics}). */
    public String viewName() {
        return name + "_caliber";
    }

    public String cubeName() {
        return name + "_metrics";
    }

    public static Parsed parse(String fileName, String yaml) {
        List<String> errors = new ArrayList<>();
        Map<String, Object> root;
        try {
            Object value = YAML.readValue(yaml == null ? "" : yaml, Object.class);
            root = map(value);
        } catch (IOException e) {
            return new Parsed(null, List.of(fileName + " 不是合法的 YAML：" + firstLine(e.getMessage())));
        }
        if (root == null) return new Parsed(null, List.of(fileName + " 必须是一个 YAML 对象"));
        unknown(root, ROOT_KEYS, "清单顶层", errors);

        String model = text(root.get("model"));
        if (model == null || !IDENTIFIER.matcher(model).matches()) errors.add("model 必须写成对应的模型名");
        String name = text(root.get("name"));
        if (name == null) name = model;
        if (name != null && !ASCII_IDENTIFIER.matcher(name).matches())
            errors.add("name 只能用字母、数字和下划线（用于生成 <name>_caliber 与 <name>_metrics）；模型名含中文时请另写 name");

        Map<String, Object> scenarioMap = map(root.get("scenario"));
        Scenario scenario = null;
        if (scenarioMap == null) {
            errors.add("缺少 scenario（表说明）");
        } else {
            scenario = scenario(scenarioMap, errors);
        }

        Map<String, Object> conventions = map(root.get("conventions"));
        if (conventions != null) unknown(conventions, CONVENTION_KEYS, "conventions", errors);
        String unrestricted =
                conventions == null || text(conventions.get("unrestricted")) == null
                        ? DEFAULT_UNRESTRICTED
                        : text(conventions.get("unrestricted"));

        List<Caliber> calibers = new ArrayList<>();
        Set<String> names = new LinkedHashSet<>();
        Object rawCalibers = root.get("calibers");
        if (rawCalibers == null || rawCalibers instanceof List<?> none && none.isEmpty()) {
            // A table without calibers is one statistic: an implicit caliber with no condition.
            calibers.add(
                    new Caliber(
                            WHOLE_TABLE, null, Map.of(), List.of(), null, null, null, null, null));
        } else if (!(rawCalibers instanceof List<?> rows)) {
            errors.add("calibers 应为口径列表；表不分口径时不写 calibers");
        } else {
            for (int i = 0; i < rows.size(); i++) {
                Caliber caliber = caliber(rows.get(i), i + 1, errors);
                if (caliber == null) continue;
                if (!names.add(caliber.name().toLowerCase(Locale.ROOT)))
                    errors.add("口径名重复：" + caliber.name());
                calibers.add(caliber);
            }
        }

        if (scenario != null && !scenario.routes().isEmpty())
            scenario = withRoutes(scenario, routes(scenario, calibers, errors));
        periods(scenario, calibers, errors);

        Map<String, String> documents = new LinkedHashMap<>();
        Map<String, Object> docs = map(root.get("documents"));
        if (docs != null) docs.forEach((k, v) -> documents.put(k, text(v)));

        List<Offline> offline = offline(root.get("offline"), names, errors);
        CaliberList list =
                new CaliberList(
                        model,
                        name,
                        scenario,
                        unrestricted,
                        List.copyOf(calibers),
                        documents,
                        offline,
                        lookup(root.get("lookup"), errors));
        return new Parsed(errors.isEmpty() ? list : null, List.copyOf(errors));
    }

    private static final List<String> LOOKUP_KEYS = List.of("totals", "defaults", "words", "read");
    private static final List<String> WORDING_KEYS = List.of("say", "where");

    private static Lookup lookup(Object raw, List<String> errors) {
        if (raw == null) return null;
        Map<String, Object> m = map(raw);
        if (m == null) {
            errors.add("lookup 应写成 {totals, defaults, words, read}");
            return null;
        }
        unknown(m, LOOKUP_KEYS, "lookup", errors);
        String read = text(m.get("read"));
        if (read != null && !Lookup.FULL.equals(read)) errors.add("lookup.read 只能写 full");
        List<Wording> words = new ArrayList<>();
        Map<String, Map<String, String>> seen = new LinkedHashMap<>();
        if (m.get("words") instanceof List<?> rows)
            for (Object row : rows) {
                Map<String, Object> w = map(row);
                List<String> say = w == null ? List.of() : texts(w.get("say"));
                if (say.isEmpty()) {
                    errors.add("lookup.words 的每一项都要写 say（业务叫法）");
                    continue;
                }
                unknown(w, WORDING_KEYS, "业务叫法「" + say.get(0) + "」", errors);
                Map<String, String> where = pairs(w.get("where"));
                for (String s : say) {
                    Map<String, String> other = seen.putIfAbsent(QuestionWords.normalize(s), where);
                    if (other != null && !other.equals(where))
                        errors.add("业务叫法「" + s + "」写了两种不同的条件");
                }
                words.add(new Wording(say, where));
            }
        return new Lookup(texts(m.get("totals")), pairs(m.get("defaults")), words, read);
    }

    private static Map<String, String> pairs(Object raw) {
        Map<String, String> out = new LinkedHashMap<>();
        Map<String, Object> m = map(raw);
        if (m != null)
            m.forEach(
                    (k, v) -> {
                        if (text(v) != null) out.put(k, text(v));
                    });
        return out;
    }

    private static Scenario scenario(Map<String, Object> m, List<String> errors) {
        unknown(m, SCENARIO_KEYS, "scenario", errors);
        String subject = text(m.get("subject"));
        if (subject == null) errors.add("scenario.subject（这张表回答什么，不是统计对象）不能为空");
        Time time = null;
        Map<String, Object> t = map(m.get("time"));
        if (t != null) {
            unknown(t, TIME_KEYS, "scenario.time", errors);
            String column = text(t.get("column"));
            String grain = lower(text(t.get("grain")));
            String format = lower(text(t.get("format")));
            if (column == null || !IDENTIFIER.matcher(column).matches())
                errors.add("scenario.time.column 必须是时间列名");
            if (grain == null || !GRAINS.contains(grain))
                errors.add("scenario.time.grain 只能是 day 或 month");
            if (format == null || !FORMATS.contains(format))
                errors.add("scenario.time.format 只能是 yyyymm、yyyymmdd 或 date");
            time = new Time(column, grain, format);
        }
        List<Measure> measures = new ArrayList<>();
        if (!(m.get("measures") instanceof List<?> rows) || rows.isEmpty()) {
            errors.add("scenario.measures 至少要有一个度量");
        } else {
            Set<String> seen = new LinkedHashSet<>();
            for (Object row : rows) {
                Map<String, Object> r = map(row);
                String column = r == null ? null : text(r.get("column"));
                String name = r == null ? null : text(r.get("name"));
                if (column == null || !IDENTIFIER.matcher(column).matches()) {
                    errors.add("scenario.measures 的每项都要写 column（度量列名）");
                    continue;
                }
                if (name == null || !ASCII_IDENTIFIER.matcher(name).matches()) {
                    errors.add("度量 " + column + " 的 name 只能用字母、数字和下划线");
                    continue;
                }
                unknown(r, MEASURE_KEYS, "度量 " + column, errors);
                if (name.equalsIgnoreCase(column))
                    errors.add(
                            "度量 "
                                    + column
                                    + " 的 name 不能与列名相同（Wren 会报循环依赖），例如写成 "
                                    + column
                                    + "_total");
                if (!seen.add(name.toLowerCase(Locale.ROOT))) errors.add("度量名重复：" + name);
                measures.add(
                        new Measure(
                                column,
                                name,
                                text(r.get("label")),
                                text(r.get("description")),
                                texts(r.get("synonyms")),
                                Boolean.TRUE.equals(r.get("default"))
                                        || "true".equalsIgnoreCase(text(r.get("default"))),
                                text(r.get("unit")),
                                period(text(r.get("period")), column, errors)));
            }
        }
        Map<String, String> fixedScope = new LinkedHashMap<>();
        Map<String, Object> fixed = map(m.get("fixed_scope"));
        if (fixed != null)
            fixed.forEach(
                    (column, value) -> {
                        if (!IDENTIFIER.matcher(column).matches() || text(value) == null)
                            errors.add("scenario.fixed_scope 的每项写成 列名: 取值");
                        else fixedScope.put(column, text(value));
                    });
        if ((time == null || !"day".equals(time.grain()))
                && measures.stream().anyMatch(x -> Measure.MONTH_TO_DATE.equals(x.period())))
            errors.add("period: month_to_date 只用于按日统计的表（scenario.time.grain 为 day）");
        if (measures.stream().filter(Measure::isDefault).count() > 1)
            errors.add("scenario.measures 中只能有一个 default: true 的默认指标");
        List<Scope> scope = scope(m.get("scope"), fixedScope, measures, errors);
        List<Route> routes = rawRoutes(m.get("routes"), errors);
        return new Scenario(
                subject,
                text(m.get("description")),
                time,
                List.copyOf(measures),
                fixedScope,
                texts(m.get("use_for")),
                texts(m.get("not_for")),
                key(m.get("business"), "scenario.business", errors),
                key(m.get("audience"), "scenario.audience", errors),
                scope,
                routes);
    }

    private static final List<String> ROUTE_KEYS = List.of("ask", "measures", "calibers", "note");

    /** Routes as written; names are resolved once the calibers are parsed. */
    private static List<Route> rawRoutes(Object value, List<String> errors) {
        if (value == null) return List.of();
        if (!(value instanceof List<?> rows)) {
            errors.add("scenario.routes 写成列表，每项包含 ask（用户问法）、measures（指标名）、calibers（口径名）、note（说明）");
            return List.of();
        }
        List<Route> out = new ArrayList<>();
        for (int i = 0; i < rows.size(); i++) {
            Map<String, Object> r = map(rows.get(i));
            String where = "scenario.routes 第 " + (i + 1) + " 项";
            if (r == null) {
                errors.add(where + " 要写成对象，包含 ask、measures、calibers、note");
                continue;
            }
            unknown(r, ROUTE_KEYS, where, errors);
            List<String> ask = texts(r.get("ask"));
            if (ask.isEmpty()) {
                errors.add(where + " 缺少 ask（用户问法原话，可写多个）");
                continue;
            }
            out.add(
                    new Route(
                            ask,
                            texts(r.get("measures")),
                            texts(r.get("calibers")),
                            text(r.get("note"))));
        }
        return List.copyOf(out);
    }

    /**
     * Resolves route references: a measure by name or column, a caliber by name or wording. An
     * unknown name is an error listing the names the list has, never dropped.
     */
    private static List<Route> routes(Scenario s, List<Caliber> calibers, List<String> errors) {
        List<Route> out = new ArrayList<>();
        for (int i = 0; i < s.routes().size(); i++) {
            Route r = s.routes().get(i);
            String where = "scenario.routes 第 " + (i + 1) + " 项（" + String.join("、", r.ask()) + "）";
            List<String> measures = new ArrayList<>();
            for (String name : r.measures()) {
                Measure m =
                        s.measures().stream()
                                .filter(
                                        x ->
                                                x.name().equalsIgnoreCase(name)
                                                        || x.column().equalsIgnoreCase(name))
                                .findFirst()
                                .orElse(null);
                if (m == null)
                    errors.add(
                            where
                                    + " 的指标「"
                                    + name
                                    + "」不在本清单的 measures 中；可用指标："
                                    + String.join(
                                            "、", s.measures().stream().map(Measure::name).toList())
                                    + "。“默认指标”要写成具体的指标名，没有默认指标时先问用户");
                else if (!measures.contains(m.name())) measures.add(m.name());
            }
            List<String> named = new ArrayList<>();
            for (String name : r.calibers()) {
                Caliber c =
                        calibers.stream()
                                .filter(x -> x.name().equals(name) || x.synonyms().contains(name))
                                .findFirst()
                                .orElse(null);
                if (c == null)
                    errors.add(
                            where
                                    + " 的口径「"
                                    + name
                                    + "」不在本清单的 calibers 中；可用口径："
                                    + String.join(
                                            "、", calibers.stream().map(Caliber::name).toList()));
                else if (!named.contains(c.name())) named.add(c.name());
            }
            out.add(new Route(r.ask(), List.copyOf(measures), List.copyOf(named), r.note()));
        }
        return List.copyOf(out);
    }

    private static Scenario withRoutes(Scenario s, List<Route> routes) {
        return new Scenario(
                s.subject(),
                s.description(),
                s.time(),
                s.measures(),
                s.fixedScope(),
                s.useFor(),
                s.notFor(),
                s.business(),
                s.audience(),
                s.scope(),
                routes);
    }

    /** Names the generated View and Cube already use; scope dimensions must not take them. */
    static final Set<String> RESERVED_MEMBERS =
            Set.of(
                    "caliber",
                    "caliber_system",
                    "caliber_rule",
                    "caliber_info",
                    "caliber_name",
                    "caliber_group",
                    "caliber_condition",
                    "caliber_note",
                    "caliber_period",
                    "period",
                    "period_date",
                    "unit_value",
                    "value_unit",
                    "caliber_value",
                    "caliber_unit");

    private static List<Scope> scope(
            Object value, Map<String, String> fixed, List<Measure> measures, List<String> errors) {
        if (value == null) return List.of();
        if (!(value instanceof List<?> rows)) {
            errors.add("scenario.scope 写成列表，每项包含 column、name、default");
            return List.of();
        }
        Set<String> names = new LinkedHashSet<>();
        Set<String> columns = new LinkedHashSet<>();
        measures.forEach(x -> names.add(x.name().toLowerCase(Locale.ROOT)));
        List<Scope> out = new ArrayList<>();
        for (Object row : rows) {
            Map<String, Object> r = map(row);
            String column = r == null ? null : text(r.get("column"));
            String name = r == null ? null : text(r.get("name"));
            if (column == null || !IDENTIFIER.matcher(column).matches()) {
                errors.add("scenario.scope 的每项都要写 column（范围列名）");
                continue;
            }
            if (name == null || !ASCII_IDENTIFIER.matcher(name).matches()) {
                errors.add("范围列 " + column + " 的 name 只能用字母、数字和下划线");
                continue;
            }
            unknown(r, SCOPE_KEYS, "范围列 " + column, errors);
            if (name.equalsIgnoreCase(column))
                errors.add("范围列 " + column + " 的 name 不能与列名相同（Wren 会报循环依赖），例如写成 province");
            if (RESERVED_MEMBERS.contains(name.toLowerCase(Locale.ROOT))
                    || !names.add(name.toLowerCase(Locale.ROOT)))
                errors.add("范围维度名 " + name + " 与度量或生成的列重名，请换一个名字");
            if (!columns.add(column.toLowerCase(Locale.ROOT))) errors.add("范围列重复：" + column);
            if (fixed.keySet().stream().anyMatch(column::equalsIgnoreCase))
                errors.add("列 " + column + " 不能同时写在 fixed_scope 和 scope 中");
            String defaultValue = text(r.get("default"));
            if (defaultValue == null)
                errors.add(
                        "范围列 "
                                + column
                                + " 要写 default（用户没指定时取的值）；文档没写时写汇总值，并在 scenario.description"
                                + " 末尾以“待业务确认：”注明");
            List<String> values = texts(r.get("values"));
            if (defaultValue != null && !values.isEmpty() && !values.contains(defaultValue))
                errors.add("范围列 " + column + " 的 default 不在 values 中");
            // spec149 P7-4: values listing only the summary would refuse every detail value
            // ("浙江") at query time; without listed detail values nothing is written.
            String total = text(r.get("total"));
            if (!values.isEmpty()
                    && values.stream().allMatch(v -> v.equals(total) || v.equals(defaultValue)))
                errors.add("范围列 " + column + " 的 values 只写了汇总值，问数时会拒绝所有明细取值；文档没有列出明细取值时不写 values");
            out.add(
                    new Scope(
                            column,
                            name,
                            text(r.get("label")),
                            text(r.get("total")),
                            defaultValue,
                            values,
                            text(r.get("description")),
                            texts(r.get("synonyms"))));
        }
        return List.copyOf(out);
    }

    private static Key key(Object value, String field, List<String> errors) {
        if (value == null) return null;
        if (value instanceof Map<?, ?>) {
            Map<String, Object> m = map(value);
            unknown(m, KEY_KEYS, field, errors);
            String name = text(m.get("name"));
            if (name == null) {
                errors.add(field + " 写成 名称，或 {name: 名称, synonyms: [说法]}");
                return null;
            }
            return new Key(name, texts(m.get("synonyms")));
        }
        String name = text(value);
        return name == null ? null : new Key(name, List.of());
    }

    /**
     * 2026-12-05 (user decision): every value is shown in its caliber's unit, so a chat change may
     * not leave a caliber without one (its own unit, or every measure's unit). Calibers that had
     * no unit before the change are left to the reviewer, so an older list still saves. Returns
     * the names of calibers the change leaves without a unit.
     */
    public static List<String> missingUnits(CaliberList before, CaliberList after) {
        if (after == null) return List.of();
        Set<String> already = new java.util.HashSet<>();
        if (before != null)
            for (Caliber c : before.calibers()) if (!before.hasUnit(c)) already.add(c.name());
        List<String> out = new ArrayList<>();
        for (Caliber c : after.calibers())
            if (!after.hasUnit(c) && !already.contains(c.name())) out.add(c.name());
        return out;
    }

    /** Whether a caliber's values have a unit: its own, or every measure's. */
    public boolean hasUnit(Caliber c) {
        if (c.unit() != null) return true;
        List<Measure> measures = scenario().measures();
        return !measures.isEmpty() && measures.stream().allMatch(m -> m.unit() != null);
    }

    private static Caliber caliber(Object row, int index, List<String> errors) {
        Map<String, Object> r = map(row);
        String name = r == null ? null : text(r.get("name"));
        if (name == null) {
            errors.add("第 " + index + " 个口径缺少 name");
            return null;
        }
        if (name.contains("'") || name.contains(",") || name.length() > 80) {
            errors.add("口径名不能含单引号或英文逗号且不超过 80 字：" + name);
            return null;
        }
        unknown(r, CALIBER_KEYS, "口径「" + name + "」", errors);
        List<PeriodWhere> segments = periodWheres(r.get("where_by_period"), name, errors);
        Map<String, Object> w = map(r.get("where"));
        Map<String, List<String>> where = new LinkedHashMap<>();
        if ((w == null || w.isEmpty()) && segments.isEmpty()) {
            errors.add("口径「" + name + "」缺少 where（取数条件）");
        } else if (w != null) {
            where = conditions(w, name, errors);
        }
        for (PeriodWhere p : segments)
            for (String column : p.where().keySet())
                if (where.keySet().stream().anyMatch(column::equalsIgnoreCase))
                    errors.add(
                            "口径「"
                                    + name
                                    + "」的条件列 "
                                    + column
                                    + " 同时写在 where 和 where_by_period 中；按账期变化的条件只写在各段里");
        Value value = value(r.get("value"), name, errors);
        Assess assess = assess(r.get("assess"), name, errors);
        if (assess != null && value == null)
            errors.add("口径「" + name + "」写了 assess，还要写 value（考核取哪个指标、单位与换算）");
        if (assess != null && value != null && (value.stored() == null || value.unit() == null))
            errors.add(
                    "口径「"
                            + name
                            + "」写了 assess，value 还要写 stored（monthly 或 ytd_cumulative）和 unit（展示单位）");
        return new Caliber(
                name,
                text(r.get("group")),
                where,
                texts(r.get("synonyms")),
                text(r.get("note")),
                text(r.get("pending")),
                text(r.get("combine")),
                map(r.get("source")),
                map(r.get("conflict")),
                text(r.get("unit")),
                segments,
                value,
                assess);
    }

    private static Map<String, List<String>> conditions(
            Map<String, Object> w, String name, List<String> errors) {
        Map<String, List<String>> where = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : w.entrySet()) {
            List<String> values = texts(e.getValue());
            if (!IDENTIFIER.matcher(e.getKey()).matches() || values.isEmpty())
                errors.add("口径「" + name + "」的条件写成 列名: 取值 或 列名: [取值1, 取值2]");
            else where.put(e.getKey(), values);
        }
        return where;
    }

    private static final List<String> SEGMENT_KEYS = List.of("from", "to", "where");
    private static final List<String> VALUE_KEYS = List.of("measure", "stored", "unit", "scale");
    private static final List<String> ASSESS_KEYS =
            List.of("owner", "item", "role", "main", "method", "window", "target", "op");
    private static final List<String> WINDOW_KEYS = List.of("from", "to");

    private static List<PeriodWhere> periodWheres(Object value, String name, List<String> errors) {
        if (value == null) return List.of();
        if (!(value instanceof List<?> rows) || rows.isEmpty()) {
            errors.add("口径「" + name + "」的 where_by_period 写成列表，每段 {from, to, where}");
            return List.of();
        }
        List<PeriodWhere> out = new ArrayList<>();
        for (Object row : rows) {
            Map<String, Object> m = map(row);
            if (m == null) {
                errors.add("口径「" + name + "」的 where_by_period 每段写成 {from, to, where}");
                continue;
            }
            unknown(m, SEGMENT_KEYS, "口径「" + name + "」的 where_by_period", errors);
            String from = text(m.get("from"));
            String to = text(m.get("to"));
            if (from == null || to == null) {
                errors.add("口径「" + name + "」的 where_by_period 每段都要写 from 和 to（账期原值）");
                continue;
            }
            Map<String, Object> w = map(m.get("where"));
            out.add(new PeriodWhere(from, to, w == null ? Map.of() : conditions(w, name, errors)));
        }
        return out;
    }

    private static Value value(Object raw, String name, List<String> errors) {
        if (raw == null) return null;
        Map<String, Object> m = map(raw);
        if (m == null) {
            errors.add("口径「" + name + "」的 value 写成 {measure, stored, unit, scale}");
            return null;
        }
        unknown(m, VALUE_KEYS, "口径「" + name + "」的 value", errors);
        String measure = text(m.get("measure"));
        String stored = text(m.get("stored"));
        String unit = text(m.get("unit"));
        if (measure == null) errors.add("口径「" + name + "」的 value 缺少 measure（所取指标列）");
        // A caliber may name only its measure column (chosen on the page); the stored form and
        // display unit come with assessment settings, which require them (see checkAssess).
        if (stored != null && !Value.MONTHLY.equals(stored) && !Value.YTD_CUMULATIVE.equals(stored))
            errors.add(
                    "口径「"
                            + name
                            + "」的 value.stored 只能写 monthly（每期独立值）或"
                            + " ytd_cumulative（年内累计值），按业务文档照抄，文档没写时写 pending");
        BigDecimal scale = BigDecimal.ONE;
        BigDecimal divisor = BigDecimal.ONE;
        if (m.get("scale") != null) {
            String text = text(m.get("scale"));
            int slash = text == null ? -1 : text.indexOf('/');
            scale = number(slash < 0 ? text : text.substring(0, slash).strip());
            if (slash >= 0) divisor = number(text.substring(slash + 1).strip());
            if (scale == null || scale.signum() <= 0 || divisor == null || divisor.signum() <= 0) {
                errors.add(
                        "口径「"
                                + name
                                + "」的 value.scale 写成正数（如 0.0001）或分数（如 1/600000），存储值乘以它得到展示单位的值");
                scale = BigDecimal.ONE;
                divisor = BigDecimal.ONE;
            }
        }
        return new Value(measure, stored, unit, scale, divisor);
    }

    private static Assess assess(Object raw, String name, List<String> errors) {
        if (raw == null) return null;
        Map<String, Object> m = map(raw);
        String where = "口径「" + name + "」的 assess";
        if (m == null) {
            errors.add(where + " 写成 {owner, item, role, main, method, window, target, op}");
            return null;
        }
        unknown(m, ASSESS_KEYS, where, errors);
        String owner = text(m.get("owner"));
        String item = text(m.get("item"));
        String role = text(m.get("role"));
        String main = text(m.get("main"));
        String method = text(m.get("method"));
        String op = text(m.get("op"));
        if (owner == null || item == null) errors.add(where + " 缺少 owner（考核主体）或 item（考核项）");
        if (!Assess.MAIN.equals(role) && !Assess.DEDUCTION.equals(role))
            errors.add(where + ".role 只能写 main（主指标）或 deduction（扣分项）");
        if (Assess.DEDUCTION.equals(role) && main == null)
            errors.add(where + " 是扣分项，main 要写对应主指标的口径名");
        if (Assess.MAIN.equals(role) && main != null) errors.add(where + " 是主指标，不写 main");
        if (method == null || !Assess.METHODS.contains(method))
            errors.add(where + ".method 只能写 avg（区间平均）、sum（区间求和）、latest（取最新一期）、any_reach（区间内任一期达到）");
        if (op == null || !Assess.OPS.contains(op))
            errors.add(where + ".op 只能写 \">=\"（不低于）或 \"<=\"（不高于）");
        BigDecimal target = number(m.get("target"));
        if (target == null) errors.add(where + ".target 要写目标数值（展示单位下的数值）");
        Map<String, Object> window = map(m.get("window"));
        String from = window == null ? null : text(window.get("from"));
        String to = window == null ? null : text(window.get("to"));
        if (window != null) unknown(window, WINDOW_KEYS, where + ".window", errors);
        if (from == null || to == null) errors.add(where + ".window 写成 {from, to}（考核区间起止账期原值）");
        return new Assess(owner, item, role, main, method, from, to, target, op);
    }

    private static final List<String> OFFLINE_KEYS =
            List.of("name", "owner", "item", "role", "main", "target");

    /** Offline items; their names share the calibers' name space. */
    private static List<Offline> offline(Object value, Set<String> names, List<String> errors) {
        if (value == null) return List.of();
        String hint = "offline 写成列表，每项 {name, owner, item, role, main, target}（不由平台统计的考核项）";
        if (!(value instanceof List<?> rows)) {
            errors.add(hint);
            return List.of();
        }
        List<Offline> out = new ArrayList<>();
        for (Object row : rows) {
            Map<String, Object> m = map(row);
            String name = m == null ? null : text(m.get("name"));
            if (name == null) {
                errors.add(hint);
                continue;
            }
            String where = "线下考核项「" + name + "」";
            unknown(m, OFFLINE_KEYS, where, errors);
            if (name.contains("'") || name.contains(",") || name.length() > 80)
                errors.add("口径名不能含单引号或英文逗号且不超过 80 字：" + name);
            if (!names.add(name.toLowerCase(Locale.ROOT))) errors.add("口径名重复：" + name);
            String owner = text(m.get("owner"));
            String item = text(m.get("item"));
            String role = text(m.get("role"));
            String main = text(m.get("main"));
            String target = text(m.get("target"));
            if (owner == null || item == null) errors.add(where + " 缺少 owner（考核主体）或 item（考核项）");
            if (!Assess.MAIN.equals(role) && !Assess.DEDUCTION.equals(role))
                errors.add(where + " 的 role 只能写 main（主指标）或 deduction（扣分项）");
            if (Assess.DEDUCTION.equals(role) && main == null)
                errors.add(where + " 是扣分项，main 要写对应主指标的口径名");
            if (Assess.MAIN.equals(role) && main != null) errors.add(where + " 是主指标，不写 main");
            if (target == null) errors.add(where + " 缺少 target（照抄文档的目标原文）");
            out.add(new Offline(name, owner, item, role, main, target));
        }
        return List.copyOf(out);
    }

    private static BigDecimal number(Object value) {
        String t = text(value);
        if (t == null) return null;
        try {
            return new BigDecimal(t);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * spec159: checks that need the table's period format and measures: segment and window
     * values, segment order and coverage, the value's measure, and the stored form with the
     * assessment method.
     */
    private static void periods(Scenario s, List<Caliber> calibers, List<String> errors) {
        for (Caliber c : calibers) {
            boolean structured = !c.whereByPeriod().isEmpty() || c.assess() != null;
            String at = "口径「" + c.name() + "」";
            if (structured && (s == null || s.time() == null)) {
                errors.add(at + "写了 where_by_period 或 assess，表说明需要写 time（账期列与格式）");
                continue;
            }
            if (c.value() != null && s != null && c.value().measure() != null) {
                Measure measure = measure(s, c.value().measure());
                if (measure == null)
                    errors.add(at + "的 value.measure " + c.value().measure() + " 不是本表的度量");
            }
            if (s == null || s.time() == null) continue;
            Time t = s.time();
            String previous = null;
            for (PeriodWhere p : c.whereByPeriod()) {
                java.time.LocalDate from = Periods.parse(t, p.from());
                java.time.LocalDate to = Periods.parse(t, p.to());
                if (from == null || to == null) {
                    errors.add(
                            at
                                    + "的 where_by_period 起止 "
                                    + p.from()
                                    + "–"
                                    + p.to()
                                    + " 要按账期列格式书写，形如 "
                                    + Periods.example(t));
                    previous = null;
                    continue;
                }
                if (from.isAfter(to))
                    errors.add(at + "的 where_by_period 段 " + p.from() + "–" + p.to() + " 起点晚于终点");
                if (previous != null) {
                    java.time.LocalDate expected = Periods.next(t, Periods.parse(t, previous));
                    if (from.isBefore(expected))
                        errors.add(
                                at + "的 where_by_period 段 " + p.from() + " 起与上一段重叠，各段不能重叠且按时间先后排列");
                    else if (from.isAfter(expected))
                        errors.add(
                                at
                                        + "的 where_by_period 在 "
                                        + previous
                                        + " 与 "
                                        + p.from()
                                        + " 之间有空档，各段要首尾相接");
                }
                previous = p.to();
            }
            Assess a = c.assess();
            if (a == null) continue;
            if (!"month".equals(t.grain()))
                errors.add(at + "的 assess 只支持按月账期的表（time.grain 为 month）");
            java.time.LocalDate from = a.from() == null ? null : Periods.parse(t, a.from());
            java.time.LocalDate to = a.to() == null ? null : Periods.parse(t, a.to());
            if (a.from() != null && a.to() != null) {
                if (from == null || to == null)
                    errors.add(at + "的 assess.window 要按账期列格式书写，形如 " + Periods.example(t));
                else if (from.isAfter(to)) errors.add(at + "的 assess.window 起点晚于终点");
            }
            if (c.value() != null
                    && Value.YTD_CUMULATIVE.equals(c.value().stored())
                    && "avg".equals(a.method()))
                errors.add(at + "的数值是年内累计值（ytd_cumulative），不能按 avg 求区间平均；请核对文档的考核方式");
        }
    }

    /** The measure a value names, by column or by measure name. */
    public static Measure measure(Scenario s, String measure) {
        if (s == null || measure == null) return null;
        for (Measure m : s.measures())
            if (m.column().equalsIgnoreCase(measure) || m.name().equalsIgnoreCase(measure))
                return m;
        return null;
    }

    /** spec159: period values as the period column stores them. */
    static final class Periods {
        private Periods() {}

        static java.time.LocalDate parse(Time t, String value) {
            if (value == null) return null;
            try {
                return switch (t.format()) {
                    case "yyyymm" ->
                            value.matches("\\d{6}")
                                    ? java.time.YearMonth.parse(
                                                    value,
                                                    java.time.format.DateTimeFormatter.ofPattern(
                                                            "uuuuMM"))
                                            .atDay(1)
                                    : null;
                    case "yyyymmdd" ->
                            value.matches("\\d{8}")
                                    ? java.time.LocalDate.parse(
                                            value,
                                            java.time.format.DateTimeFormatter.BASIC_ISO_DATE)
                                    : null;
                    default ->
                            value.matches("\\d{4}-\\d{2}-\\d{2}")
                                    ? java.time.LocalDate.parse(value)
                                    : null;
                };
            } catch (java.time.DateTimeException e) {
                return null;
            }
        }

        static java.time.LocalDate next(Time t, java.time.LocalDate day) {
            return "month".equals(t.grain())
                    ? day.withDayOfMonth(1).plusMonths(1)
                    : day.plusDays(1);
        }

        static String example(Time t) {
            return switch (t.format()) {
                case "yyyymm" -> "202601";
                case "yyyymmdd" -> "20260101";
                default -> "2026-01-01";
            };
        }

        /** Periods from {@code from} to {@code to} inclusive, at the table's grain. */
        static long count(Time t, String from, String to) {
            java.time.LocalDate a = parse(t, from);
            java.time.LocalDate b = parse(t, to);
            if (a == null || b == null || a.isAfter(b)) return 0;
            return "month".equals(t.grain())
                    ? java.time.temporal.ChronoUnit.MONTHS.between(
                                    a.withDayOfMonth(1), b.withDayOfMonth(1))
                            + 1
                    : java.time.temporal.ChronoUnit.DAYS.between(a, b) + 1;
        }
    }

    private static String period(String value, String column, List<String> errors) {
        if (value == null) return null;
        if (Measure.MONTH_TO_DATE.equals(value)) return value;
        errors.add("度量 " + column + " 的 period 只能写 month_to_date（月累计：每月最后一天的值为当月值），其余不写");
        return null;
    }

    // ------------------------------------------------------------------ field names

    // 2026-11-25: unknown fields used to be skipped silently, so a "format" on a scope or a
    // "pending" on a measure looked written but never reached the Cube or the query assistant.
    private static final List<String> ROOT_KEYS =
            List.of(
                    "model",
                    "name",
                    "scenario",
                    "conventions",
                    "calibers",
                    "documents",
                    "offline",
                    "lookup");
    private static final List<String> SCENARIO_KEYS =
            List.of(
                    "subject",
                    "description",
                    "business",
                    "audience",
                    "time",
                    "measures",
                    "scope",
                    "fixed_scope",
                    "use_for",
                    "not_for",
                    "routes");
    private static final List<String> TIME_KEYS = List.of("column", "grain", "format");
    private static final List<String> MEASURE_KEYS =
            List.of(
                    "column",
                    "name",
                    "label",
                    "description",
                    "synonyms",
                    "default",
                    "unit",
                    "period");
    private static final List<String> SCOPE_KEYS =
            List.of(
                    "column",
                    "name",
                    "label",
                    "total",
                    "default",
                    "values",
                    "description",
                    "synonyms");
    private static final List<String> KEY_KEYS = List.of("name", "synonyms");
    private static final List<String> CONVENTION_KEYS = List.of("unrestricted");
    private static final List<String> CALIBER_KEYS =
            List.of(
                    "name",
                    "group",
                    "where",
                    "synonyms",
                    "note",
                    "pending",
                    "combine",
                    "source",
                    "conflict",
                    "unit",
                    "where_by_period",
                    "value",
                    "assess");

    /** Reports fields the list format does not have, so nothing written is dropped unseen. */
    private static void unknown(
            Map<String, Object> m, List<String> allowed, String where, List<String> errors) {
        List<String> extra = m.keySet().stream().filter(k -> !allowed.contains(k)).toList();
        if (extra.isEmpty()) return;
        errors.add(
                where
                        + " 不支持字段 "
                        + String.join("、", extra)
                        + "（可写："
                        + String.join("、", allowed)
                        + "）。待确认事项写在口径的 pending，表级的写在 scenario.description 末尾、以“待业务确认：”开头；"
                        + "范围取值写法等说明写进 scenario.description，指标说明写进度量的 description，口径说明写进 note。");
    }

    // ------------------------------------------------------------------ YAML helpers

    @SuppressWarnings("unchecked")
    static Map<String, Object> map(Object value) {
        if (!(value instanceof Map<?, ?> m)) return null;
        Map<String, Object> out = new LinkedHashMap<>();
        ((Map<Object, Object>) m).forEach((k, v) -> out.put(String.valueOf(k), v));
        return out;
    }

    static String text(Object value) {
        if (value == null) return null;
        String s = String.valueOf(value).strip();
        return s.isEmpty() ? null : s;
    }

    static List<String> texts(Object value) {
        List<String> out = new ArrayList<>();
        if (value instanceof List<?> list) {
            for (Object item : list) if (text(item) != null) out.add(text(item));
        } else if (text(value) != null) {
            out.add(text(value));
        }
        return List.copyOf(out);
    }

    private static String lower(String value) {
        return value == null ? null : value.toLowerCase(Locale.ROOT);
    }

    private static String firstLine(String message) {
        if (message == null) return "";
        int nl = message.indexOf('\n');
        return nl < 0 ? message : message.substring(0, nl);
    }
}
