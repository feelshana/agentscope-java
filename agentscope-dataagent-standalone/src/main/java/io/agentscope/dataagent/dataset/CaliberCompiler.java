package io.agentscope.dataagent.dataset;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import com.fasterxml.jackson.dataformat.yaml.YAMLGenerator;
import io.agentscope.dataagent.dataset.MdlTypes.MdlIssue;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;

/**
 * Turns caliber lists into the View and Cube the official engine reads (spec149). Generated files
 * carry {@code properties.generated_by} naming their list; they are rewritten from the list and
 * never edited by hand, so a list change is the only way to change a caliber. Pure file I/O on a
 * workspace root: callers hold the workspace lock.
 */
public final class CaliberCompiler {
    public static final String GENERATED_BY = "generated_by";
    static final String CALIBER_INFO = "caliber_info";

    /** spec159: the detail Cube's measure and dimension of a caliber's converted value. */
    static final String VALUE_MEASURE = "unit_value";

    static final String VALUE_UNIT = "value_unit";

    /** The fixed lead of a target written in a caliber note. */
    public static final String TARGET_MARK = "考核目标：";

    static final Set<String> VIEW_COLUMNS =
            Set.of(
                    "caliber_name",
                    "caliber_group",
                    "caliber_condition",
                    "caliber_note",
                    "caliber_period",
                    "period_date",
                    "caliber_value",
                    "caliber_unit",
                    "unit_value",
                    "value_unit");
    private static final ObjectMapper READER = new ObjectMapper(new YAMLFactory());
    private static final ObjectMapper WRITER =
            new ObjectMapper(
                    YAMLFactory.builder()
                            .enable(YAMLGenerator.Feature.MINIMIZE_QUOTES)
                            .enable(YAMLGenerator.Feature.LITERAL_BLOCK_STYLE)
                            .disable(YAMLGenerator.Feature.WRITE_DOC_START_MARKER)
                            .build());

    private CaliberCompiler() {}

    /** Model columns by lower-cased name, with their declared type (may be empty). */
    public record ModelColumns(String model, Map<String, String> types) {}

    /** The two generated files, or why the list cannot be compiled against its model. */
    public record Compiled(
            CaliberList list,
            String viewPath,
            String view,
            String cubePath,
            String cube,
            List<String> errors) {
        public boolean ok() {
            return errors.isEmpty();
        }
    }

    public static Compiled compile(CaliberList list, String listPath, ModelColumns columns) {
        return compile(list, listPath, columns, DimensionDictionary.EMPTY);
    }

    /** spec163 A3: with the list's value dictionary, whose aliases the Cube description names. */
    public static Compiled compile(
            CaliberList list, String listPath, ModelColumns columns, DimensionDictionary dict) {
        List<String> errors = new ArrayList<>();
        if (columns == null) {
            errors.add("模型 " + list.model() + " 不存在，请先完成该表的基础建模");
            return new Compiled(list, null, null, null, null, errors);
        }
        CaliberList.Scenario s = list.scenario();
        requireColumn(columns, s.time() == null ? null : s.time().column(), "时间列", errors);
        for (CaliberList.Measure m : s.measures()) {
            requireColumn(columns, m.column(), "度量列", errors);
            if (VIEW_COLUMNS.contains(m.name().toLowerCase(Locale.ROOT)))
                errors.add("度量名 " + m.name() + " 与生成视图的列名冲突，请换一个名字");
        }
        s.fixedScope().keySet().forEach(c -> requireColumn(columns, c, "固定范围列", errors));
        for (CaliberList.Scope d : s.scope()) {
            requireColumn(columns, d.column(), "范围列", errors);
            for (CaliberList.Caliber c : list.calibers())
                if (c.conditionColumns().stream().anyMatch(d.column()::equalsIgnoreCase))
                    errors.add("口径「" + c.name() + "」的条件列 " + d.column() + " 已是范围维度，口径中不要再写");
        }
        for (CaliberList.Caliber c : list.calibers()) {
            Map<String, List<String>> all = new LinkedHashMap<>(c.where());
            for (CaliberList.PeriodWhere p : c.whereByPeriod())
                p.where()
                        .forEach((k, v) -> all.merge(k, v, (a, b) -> a.size() >= b.size() ? a : b));
            for (Map.Entry<String, List<String>> w : all.entrySet()) {
                requireColumn(columns, w.getKey(), "口径「" + c.name() + "」的条件列", errors);
                // Pre-aggregated rows of several candidates add up; that must be a decision.
                if (w.getValue().size() > 1 && !"sum".equalsIgnoreCase(c.combine()))
                    errors.add(
                            "口径「"
                                    + c.name()
                                    + "」的 "
                                    + w.getKey()
                                    + " 写了多个取值，查询时会把这些行的数值相加；业务确认可以相加时写 combine: sum，否则拆成多个口径");
                if (w.getValue().size() > 1 && w.getValue().contains(list.unrestricted()))
                    errors.add(
                            "口径「"
                                    + c.name()
                                    + "」的 "
                                    + w.getKey()
                                    + " 既写了多个取值又写了"
                                    + list.unrestricted());
            }
        }
        if (!errors.isEmpty())
            return new Compiled(list, null, null, null, null, List.copyOf(errors));

        boolean rows = list.lookup() != null;
        if (rows) {
            errors.addAll(CaliberRows.problems(list, columns, dict));
            if (!errors.isEmpty())
                return new Compiled(list, null, null, null, null, List.copyOf(errors));
        }
        String viewPath = "views/" + list.viewName() + "/metadata.yml";
        String cubePath = "cubes/" + list.cubeName() + "/metadata.yml";
        return new Compiled(
                list,
                viewPath,
                write(
                        rows
                                ? CaliberRows.view(list, listPath, dict)
                                : view(list, listPath, columns)),
                cubePath,
                write(
                        rows
                                ? CaliberRows.cube(list, listPath, columns, dict)
                                : cube(list, listPath, columns, dict)),
                List.of());
    }

    // ------------------------------------------------------------------ rendering

    private static Map<String, Object> view(
            CaliberList list, String listPath, ModelColumns columns) {
        List<String> parts = new ArrayList<>();
        for (CaliberList.Caliber c : list.calibers()) parts.add(select(list, c, columns));
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("displayName", list.scenario().subject() + "口径");
        props.put(
                "description",
                "由口径清单 "
                        + listPath
                        + " 生成，每个口径每个时间一行：caliber_name 为口径名，caliber_group 为所属体系，"
                        + "caliber_condition 为取数条件，caliber_note 为说明与待确认事项。不同口径之间可能互相包含，人数不能相加。");
        props.put(GENERATED_BY, listPath);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("name", list.viewName());
        out.put("statement", String.join("\nUNION ALL\n", parts) + "\n");
        out.put("properties", props);
        return out;
    }

    /** One caliber's SELECT of the generated View, exactly as it is written into the View. */
    public static String segment(CaliberList list, CaliberList.Caliber c, ModelColumns columns) {
        return select(list, c, columns);
    }

    private static String select(CaliberList list, CaliberList.Caliber c, ModelColumns columns) {
        CaliberList.Scenario s = list.scenario();
        StringBuilder sql = new StringBuilder("SELECT ");
        sql.append(literal(c.name())).append(" AS caliber_name, ");
        sql.append(literal(c.group() == null ? "" : c.group())).append(" AS caliber_group, ");
        sql.append(literal(condition(list, c))).append(" AS caliber_condition, ");
        sql.append(literal(note(c))).append(" AS caliber_note");
        // 2026-11-28: the period column is passed through unchanged; a converted date would wrap
        // the column in casts and the database could no longer use its index.
        if (s.time() != null)
            sql.append(", ").append(quote(s.time().column())).append(" AS ").append(PERIOD_COLUMN);
        for (CaliberList.Scope d : s.scope())
            sql.append(", ").append(quote(d.column())).append(" AS ").append(quote(d.column()));
        // A caliber whose document adds several values (combine: sum) is summed here, so the View
        // still holds one row per caliber, period and scope and the Cube never adds rows itself.
        boolean combined = c.combined();
        for (CaliberList.Measure m : s.measures()) {
            String value = measureValue(m.column(), columns);
            sql.append(", ")
                    .append(combined ? "SUM(" + value + ")" : value)
                    .append(" AS ")
                    .append(quote(m.column()));
        }
        // spec159: the value in the caliber's display unit, only when some caliber declares one,
        // so a list without values compiles exactly as before.
        if (hasValues(list)) {
            if (c.value() == null) {
                sql.append(", CAST(NULL AS DECIMAL(38, 6)) AS caliber_value, '' AS caliber_unit");
            } else {
                String value = scaledValue(list, c, columns);
                // A fixed scale keeps float noise (1072.4370000000001) out of the answer.
                sql.append(", CAST(")
                        .append(combined ? "SUM(" + value + ")" : value)
                        .append(" AS DECIMAL(38, 6)) AS caliber_value, ")
                        .append(literal(c.value().unit() == null ? "" : c.value().unit()))
                        .append(" AS caliber_unit");
            }
        }
        sql.append("\nFROM ").append(quote(list.model()));
        List<String> where = filters(list, c, columns);
        if (!where.isEmpty()) sql.append("\nWHERE ").append(String.join("\n  AND ", where));
        if (combined) {
            List<String> keys = new ArrayList<>();
            if (s.time() != null) keys.add(quote(s.time().column()));
            for (CaliberList.Scope d : s.scope()) keys.add(quote(d.column()));
            if (!keys.isEmpty()) sql.append("\nGROUP BY ").append(String.join(", ", keys));
        }
        return sql.toString();
    }

    /**
     * WHERE terms of a caliber: the fixed scope, its conditions and, when its conditions change
     * with the period, one {@code (period BETWEEN a AND b AND …) OR …} term. The period column is
     * compared raw so its index stays usable.
     */
    static List<String> filters(CaliberList list, CaliberList.Caliber c, ModelColumns columns) {
        List<String> where = new ArrayList<>();
        Map<String, List<String>> merged = new LinkedHashMap<>();
        list.scenario().fixedScope().forEach((k, v) -> merged.put(k, List.of(v)));
        merged.putAll(c.where());
        where.addAll(terms(list, merged));
        if (!c.whereByPeriod().isEmpty()) {
            CaliberList.Time t = list.scenario().time();
            List<String> segments = new ArrayList<>();
            for (CaliberList.PeriodWhere p : c.whereByPeriod()) {
                List<String> parts = new ArrayList<>();
                parts.add(
                        quote(t.column())
                                + " BETWEEN "
                                + periodLiteral(t, columns, p.from())
                                + " AND "
                                + periodLiteral(t, columns, p.to()));
                parts.addAll(terms(list, p.where()));
                segments.add("(" + String.join(" AND ", parts) + ")");
            }
            where.add("(" + String.join(" OR ", segments) + ")");
        }
        return where;
    }

    private static List<String> terms(CaliberList list, Map<String, List<String>> conditions) {
        List<String> where = new ArrayList<>();
        for (Map.Entry<String, List<String>> e : conditions.entrySet()) {
            List<String> values = e.getValue();
            if (values.size() == 1 && values.get(0).equals(list.unrestricted())) continue;
            where.add(
                    values.size() == 1
                            ? quote(e.getKey()) + " = " + literal(values.get(0))
                            : quote(e.getKey())
                                    + " IN ("
                                    + String.join(
                                            ", ",
                                            values.stream().map(CaliberCompiler::literal).toList())
                                    + ")");
        }
        return where;
    }

    /** A period value as SQL: bare for an integer column, quoted otherwise. */
    static String periodLiteral(CaliberList.Time t, ModelColumns columns, String value) {
        return "BIGINT".equals(periodType(t, columns)) && value.matches("\\d+")
                ? value
                : literal(value);
    }

    static boolean hasValues(CaliberList list) {
        return list.calibers().stream().anyMatch(c -> c.value() != null);
    }

    /** The stored measure times the value's scale, e.g. {@code index_d * 0.0001}. */
    static String scaledValue(CaliberList list, CaliberList.Caliber c, ModelColumns columns) {
        CaliberList.Measure m = CaliberList.measure(list.scenario(), c.value().measure());
        String value = measureValue(m.column(), columns);
        BigDecimal scale = c.value().scale();
        BigDecimal divisor = c.value().divisor();
        if (scale.compareTo(BigDecimal.ONE) != 0)
            value += " * " + scale.stripTrailingZeros().toPlainString();
        if (divisor.compareTo(BigDecimal.ONE) != 0)
            value += " / " + divisor.stripTrailingZeros().toPlainString();
        return value;
    }

    /**
     * 2026-12-06: key-value tables often store the measure as text ("284089.04"); the Cube
     * declares measures numeric, so a text column is converted in the View (blank becomes null).
     * Only measure columns are converted; the period and condition columns stay raw for indexes.
     */
    static String measureValue(String column, ModelColumns columns) {
        String type =
                columns == null
                        ? ""
                        : columns.types()
                                .getOrDefault(column.toLowerCase(Locale.ROOT), "")
                                .toUpperCase(Locale.ROOT);
        return isText(type)
                ? "CAST(NULLIF(TRIM(" + quote(column) + "), '') AS DECIMAL(38, 6))"
                : quote(column);
    }

    private static boolean isText(String type) {
        return type.contains("CHAR") || type.contains("TEXT") || type.contains("STRING");
    }

    /** Readable condition text for reviewers and the model, e.g. "vip_type_3=体育赛事；vip_type_2 不限". */
    static String condition(CaliberList list, CaliberList.Caliber c) {
        List<String> parts = new ArrayList<>();
        for (Map.Entry<String, List<String>> e : c.where().entrySet()) {
            List<String> v = e.getValue();
            parts.add(
                    v.size() == 1 && v.get(0).equals(list.unrestricted())
                            ? e.getKey() + " " + list.unrestricted()
                            : e.getKey() + "=" + String.join("或", v));
        }
        for (CaliberList.PeriodWhere p : c.whereByPeriod()) {
            List<String> seg = new ArrayList<>();
            for (Map.Entry<String, List<String>> e : p.where().entrySet())
                seg.add(e.getKey() + "=" + String.join("或", e.getValue()));
            parts.add(
                    "账期 "
                            + p.from()
                            + "–"
                            + p.to()
                            + (seg.isEmpty() ? "" : "：" + String.join("，", seg)));
        }
        return String.join("；", parts);
    }

    private static String note(CaliberList.Caliber c) {
        List<String> parts = new ArrayList<>();
        if (c.note() != null) parts.add(c.note());
        if ("sum".equalsIgnoreCase(c.combine()))
            for (Map.Entry<String, List<String>> w : c.where().entrySet())
                if (w.getValue().size() > 1)
                    parts.add(
                            "数值为 " + w.getKey() + " 取 " + String.join("、", w.getValue()) + " 各行相加");
        if (c.unit() != null) parts.add("单位：" + c.unit());
        if (c.pending() != null) parts.add("待业务确认：" + c.pending());
        return String.join("；", parts);
    }

    /** The Cube dimension and View column of the period; filtered by the source's raw values. */
    public static final String PERIOD = "period";

    static final String PERIOD_COLUMN = "caliber_period";

    /** A period value as the source column stores it, e.g. 202610, 20261001 or 2026-10-01. */
    static String periodValue(CaliberList.Time t, java.time.LocalDate day) {
        return switch (t.format()) {
            case "yyyymm" -> String.format("%04d%02d", day.getYear(), day.getMonthValue());
            case "yyyymmdd" ->
                    String.format(
                            "%04d%02d%02d",
                            day.getYear(), day.getMonthValue(), day.getDayOfMonth());
            default -> ("month".equals(t.grain()) ? day.withDayOfMonth(1) : day).toString();
        };
    }

    /** Whether a filter value is written the way the source column stores periods. */
    static boolean periodValueMatches(CaliberList.Time t, String value) {
        return switch (t.format()) {
            case "yyyymm" -> value.matches("\\d{6}");
            case "yyyymmdd" -> value.matches("\\d{8}");
            default -> value.matches("\\d{4}-\\d{2}-\\d{2}");
        };
    }

    static String periodType(CaliberList.Time t, ModelColumns columns) {
        if ("date".equals(t.format())) return "DATE";
        String type =
                columns.types()
                        .getOrDefault(t.column().toLowerCase(Locale.ROOT), "")
                        .toUpperCase(Locale.ROOT);
        return type.contains("INT") ? "BIGINT" : "VARCHAR";
    }

    private static final java.time.LocalDate SAMPLE = java.time.LocalDate.of(2026, 10, 1);

    /** "period:eq:202610" style filters selecting one period, as the description shows them. */
    static String periodFilterExample(CaliberList.Time t) {
        return PERIOD + ":eq:" + periodValue(t, SAMPLE);
    }

    static String monthToDateFilters(CaliberList.Time t) {
        return PERIOD
                + ":gte:"
                + periodValue(t, SAMPLE)
                + " 与 "
                + PERIOD
                + ":lte:"
                + periodValue(t, SAMPLE.withDayOfMonth(SAMPLE.lengthOfMonth()));
    }

    static String periodDescription(CaliberList.Time t) {
        return periodDescription(t, "dimensions 中加入 period");
    }

    /** How to filter the period; {@code listed} is how this table's queries split by it. */
    static String periodDescription(CaliberList.Time t, String listed) {
        boolean month = "month".equals(t.grain());
        String one = periodValue(t, SAMPLE);
        String unit = month ? "月" : "日";
        String many =
                month
                        ? PERIOD
                                + ":in:"
                                + periodValue(t, SAMPLE.minusMonths(2))
                                + ","
                                + periodValue(t, SAMPLE.minusMonths(1))
                                + ","
                                + one
                        : PERIOD
                                + ":gte:"
                                + one
                                + " 与 "
                                + PERIOD
                                + ":lte:"
                                + periodValue(t, SAMPLE.plusDays(6));
        return (month ? "账期月份" : "统计日期")
                + "，按来源列 "
                + t.column()
                + " 的原值筛选，取值形如 "
                + one
                + "（"
                + (month ? "2026 年 10 月" : "2026-10-01")
                + "），不是日期区间，不用 time_dimension。查一个"
                + unit
                + "在 filters 中写 "
                + PERIOD
                + ":eq:"
                + one
                + "；查多个"
                + unit
                + "写 "
                + many
                + "，并在 "
                + listed
                + " 逐"
                + unit
                + "列出，不能把多"
                + unit
                + "的值相加。";
    }

    /** How a measure reads one row; a list without calibers has no caliber to choose. */
    private static String oneRow(CaliberList list) {
        return list.wholeTable()
                ? "。统计结果已预先算好，每个结果只取一行：本表不分口径，不用筛选 caliber；范围维度说了取值就筛选、说“按××”就分组，没说的由平台取默认值，时间用"
                        + " period 筛选单个周期或按 period 分组，不能把多天、多月或汇总行与明细行相加；对应多行时返回空。"
                : "。统计结果已预先算好，每个结果只取一行：必须按 caliber 筛选单个口径或按 caliber 分组，时间用"
                        + " period 筛选单个周期或按 period 分组，不能把多个口径、多天或多月相加；对应多行时返回空。";
    }

    private static Map<String, Object> cube(
            CaliberList list, String listPath, ModelColumns columns, DimensionDictionary dict) {
        CaliberList.Scenario s = list.scenario();
        List<Map<String, Object>> measures = new ArrayList<>();
        for (CaliberList.Measure m : s.measures()) {
            String type = columns.types().getOrDefault(m.column().toLowerCase(Locale.ROOT), "");
            String label = m.label() == null ? m.column() : m.label();
            measures.add(
                    member(
                            m.name(),
                            single(m.column()),
                            type.toUpperCase(Locale.ROOT).contains("INT") ? "BIGINT" : "DOUBLE",
                            label
                                    + (m.description() == null ? "" : "：" + m.description())
                                    + (m.synonyms().isEmpty()
                                            ? ""
                                            : "。常见说法：" + String.join("、", m.synonyms()))
                                    + (m.isDefault() ? "。默认指标：用户只说统计对象、没说具体指标时用它" : "")
                                    + (m.unit() == null
                                            ? ""
                                            : "。单位：" + m.unit() + "，返回值已是该单位，不要再换算")
                                    + caliberUnits(list)
                                    + targets(list)
                                    + (CaliberList.Measure.MONTH_TO_DATE.equals(m.period())
                                            ? "。月累计值：按月问时按日查询该月（filters 写 "
                                                    + monthToDateFilters(s.time())
                                                    + "，dimensions 加入"
                                                    + " period），取返回的最后一天的值；最后一天不是月末时注明截至该日，不要相加"
                                            : "")
                                    + oneRow(list)));
        }
        if (hasValues(list))
            measures.add(
                    member(
                            VALUE_MEASURE,
                            single("caliber_value"),
                            "DOUBLE",
                            "口径值：口径声明了所取指标与展示单位时，已由平台换算为该单位（单位见 "
                                    + VALUE_UNIT
                                    + "），直接引用，不要再换算；未声明的口径为空，改用对应的指标。"
                                    + "统计结果已预先算好，每个结果只取一行：必须按 caliber 筛选单个口径或按 caliber 分组，时间用"
                                    + " period 筛选单个周期或按 period 分组，不能把多个口径、多天或多月相加。"));
        List<Map<String, Object>> dimensions = new ArrayList<>();
        dimensions.add(
                member(
                        "caliber",
                        "caliber_name",
                        "VARCHAR",
                        list.wholeTable()
                                ? "本表不分口径，只有一个取值“" + CaliberList.WHOLE_TABLE + "”，查询时不用筛选或分组。"
                                : "口径名，取值："
                                        + String.join(
                                                "、",
                                                list.calibers().stream()
                                                        .map(
                                                                c ->
                                                                        c.unit() == null
                                                                                ? c.name()
                                                                                : c.name() + "（单位："
                                                                                        + c.unit()
                                                                                        + "）")
                                                        .toList())
                                        + "。"
                                        + synonyms(list)));
        dimensions.add(
                member(
                        "caliber_system",
                        "caliber_group",
                        "VARCHAR",
                        "口径所属体系，只用于展示和筛选，不能按它把不同口径相加。"));
        dimensions.add(member("caliber_rule", "caliber_condition", "VARCHAR", "该口径的取数条件说明。"));
        dimensions.add(
                member(
                        CALIBER_INFO,
                        "caliber_note",
                        "VARCHAR",
                        "该口径的说明、考核目标、考核方式与单位，每个口径只有一个取值；需要核对单位、说明或和目标比较时加入" + " dimensions。"));
        if (hasValues(list))
            dimensions.add(
                    member(
                            VALUE_UNIT,
                            "caliber_unit",
                            "VARCHAR",
                            "口径值 " + VALUE_MEASURE + " 的单位。"));
        for (CaliberList.Scope d : s.scope()) dimensions.add(scopeMember(d, list, dict));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("name", list.cubeName());
        out.put("base_object", list.viewName());
        out.put("measures", measures);
        out.put("dimensions", dimensions);
        // 2026-11-28: the period is a plain dimension over the source column's own values, not a
        // time dimension. A caliber table is never rolled up to a coarser grain, and filtering
        // the raw value lets the database use the column's index.
        if (s.time() != null)
            dimensions.add(
                    member(
                            PERIOD,
                            PERIOD_COLUMN,
                            periodType(s.time(), columns),
                            periodDescription(s.time())));
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("description", cubeDescription(list));
        props.put("non_additive_dimension", "caliber");
        props.put(GENERATED_BY, listPath);
        out.put("properties", props);
        return out;
    }

    /**
     * 2026-11-25 (spec149 P7): rows of a caliber table are finished statistics, so a measure is
     * the value of exactly one row; when a query leaves a dimension open and several rows meet, it
     * is null instead of their sum, and {@link CaliberQueryGate#checkResult} explains it.
     */
    static String single(String column) {
        return "CASE WHEN COUNT(*) = 1 THEN MAX(" + quote(column) + ") END";
    }

    private static Map<String, Object> scopeMember(
            CaliberList.Scope d, CaliberList list, DimensionDictionary dict) {
        DimensionDictionary.Column written = dict.column(d.column());
        CaliberList.Scope upper = upperScope(list, dict, d);
        List<String> values = describedValues(d, dict);
        StringBuilder text =
                new StringBuilder(label(d))
                        .append("（来源列 ")
                        .append(d.column())
                        .append("）")
                        .append(d.description() == null ? "" : "：" + d.description())
                        .append(
                                d.synonyms().isEmpty()
                                        ? ""
                                        : "。常见说法：" + String.join("、", d.synonyms()));
        if (written != null && !written.words().isEmpty())
            text.append("。用户说“").append(String.join("”“", written.words())).append("”时指本维度");
        if (upper != null)
            text.append("。上级维度是").append(label(upper)).append(" ").append(upper.name());
        text.append(d.total() == null ? "" : "；" + d.total() + " 为汇总行，与明细行同时存在，不能相加")
                .append("。用户说了取值或别名时在 filters 中用取值原文筛选（如 ")
                .append(d.name())
                .append(":eq:取值）；说“按")
                .append(label(d))
                .append("”时在 dimensions 中加入 ")
                .append(d.name())
                .append("，平台会排除汇总行")
                .append(upper == null ? "" : "并一并按上级维度分组")
                .append("；用户没说时不用写，平台按 ")
                .append(d.defaultValue())
                .append(" 取。");
        if (!values.isEmpty()) {
            List<String> shown = new ArrayList<>();
            for (String v : values) {
                DimensionDictionary.Value e = dict.value(d.column(), v);
                if (e != null && e.hidden()) continue;
                List<String> notes = new ArrayList<>();
                List<String> aliases =
                        e == null
                                ? List.of()
                                : e.aliases().stream().filter(a -> !a.equals(v)).toList();
                if (!aliases.isEmpty()) notes.add("也叫" + String.join("、", aliases));
                if (e != null && e.parent() != null && upper != null) notes.add("属于" + e.parent());
                shown.add(notes.isEmpty() ? v : v + "（" + String.join("；", notes) + "）");
            }
            boolean listed = !d.values().isEmpty() || dict.sampled(d.column()) != null;
            text.append(listed ? "可选取值：" : "已登记说法的取值：")
                    .append(String.join("、", shown))
                    .append("。别名不能直接写进 filters，要换成取值原文。");
        }
        DimensionDictionary.Chain chain = dict.chainOf(d.column());
        if (chain != null && chain.level(d.column()) < chain.columns().size() - 1) {
            // spec164: values whose only lower value has the same name end a drill-down.
            int level = chain.level(d.column());
            DimensionDictionaryService.Shape shape =
                    DimensionDictionaryService.shape(
                            chain, DimensionDictionaryService.totals(list, chain));
            List<String> here = new ArrayList<>();
            for (List<String> row : chain.rows())
                if (shape.sameNameOnly().contains(row.get(level)) && !here.contains(row.get(level)))
                    here.add(row.get(level));
            if (!here.isEmpty())
                text.append("这些取值下级只有同名取值，归因下钻到此为止：").append(String.join("、", here)).append("。");
        }
        return member(d.name(), d.column(), "VARCHAR", text.toString());
    }

    /**
     * The values a scope dimension is checked against: an older list's own value list plus the
     * values with registered aliases. Lists saved on the dimensions page (spec163 A4) have no value
     * list, so only the aliased values are known and nothing is checked against them.
     */
    static List<String> scopeValues(CaliberList.Scope d, DimensionDictionary dict) {
        List<String> sampled = dict.sampled(d.column());
        if (d.values().isEmpty() && sampled == null) return List.of();
        java.util.LinkedHashSet<String> out = new java.util.LinkedHashSet<>(d.values());
        // spec164: values sampled on the page are published with the dimension settings.
        if (sampled != null) out.addAll(sampled);
        out.addAll(dict.values(d.column()));
        return List.copyOf(out);
    }

    /** The values the Cube description lists: the older value list, else the aliased values. */
    static List<String> describedValues(CaliberList.Scope d, DimensionDictionary dict) {
        List<String> listed = scopeValues(d, dict);
        if (listed.isEmpty()) return dict.values(d.column());
        if (listed.size() <= LISTED_VALUES) return listed;
        // Too many to list: the aliased values only; the gate still checks every value.
        return dict.values(d.column());
    }

    /** spec164: a scope dimension with more values than this lists only its aliased values. */
    static final int LISTED_VALUES = 100;

    /**
     * spec164: the values of each scope dimension for the query index, summary and hidden values
     * left out, so the model maps what the user says (a short form, a typo) to the value itself.
     */
    static String scopeValueLines(CaliberList list, DimensionDictionary dict) {
        StringBuilder out = new StringBuilder();
        for (CaliberList.Scope d : list.scenario().scope()) {
            List<String> shown = new ArrayList<>();
            for (String v : describedValues(d, dict)) {
                if (v.equals(d.total())) continue;
                DimensionDictionary.Value e = dict.value(d.column(), v);
                if (e != null && e.hidden()) continue;
                shown.add(e == null ? v : withSynonyms(v, e.aliases()));
            }
            if (shown.isEmpty()) continue;
            out.append("- ")
                    .append(list.cubeName())
                    .append(" 的")
                    .append(label(d))
                    .append("（")
                    .append(d.name())
                    .append("，汇总值 ")
                    .append(d.total() == null ? "无" : d.total())
                    .append("）：")
                    .append(cell(String.join("、", shown)))
                    .append("\n");
        }
        return out.toString();
    }

    /** spec163 A3: the scope dimension the dictionary names as {@code d}'s upper column. */
    static CaliberList.Scope upperScope(
            CaliberList list, DimensionDictionary dict, CaliberList.Scope d) {
        DimensionDictionary.Column written = dict.column(d.column());
        if (written == null || written.parent() == null) return null;
        for (CaliberList.Scope x : list.scenario().scope())
            if (x.column().equalsIgnoreCase(written.parent()) && x != d) return x;
        return null;
    }

    static String label(CaliberList.Scope d) {
        return d.label() == null ? d.name() : d.label();
    }

    /** "province:eq:全国" for every scope dimension, the filters a query takes by default. */
    public static List<String> defaultFilters(CaliberList list) {
        return list.scenario().scope().stream()
                .map(d -> d.name() + ":eq:" + d.defaultValue())
                .toList();
    }

    private static String cubeDescription(CaliberList list) {
        CaliberList.Scenario s = list.scenario();
        StringBuilder d = new StringBuilder(s.subject()).append("。");
        if (s.business() != null || s.audience() != null)
            d.append("业务：")
                    .append(s.business() == null ? "未写" : String.join("、", s.business().all()))
                    .append("；统计对象：")
                    .append(s.audience() == null ? "未写" : String.join("、", s.audience().all()))
                    .append("。");
        if (s.description() != null) d.append(s.description()).append("。");
        if (!s.useFor().isEmpty()) d.append("适用：").append(String.join("、", s.useFor())).append("。");
        if (!s.notFor().isEmpty())
            d.append("不适用：").append(String.join("、", s.notFor())).append("。");
        if (!s.fixedScope().isEmpty()) {
            List<String> scope = new ArrayList<>();
            s.fixedScope().forEach((k, v) -> scope.add(k + "=" + v));
            d.append("已固定范围：").append(String.join("；", scope)).append("。");
        }
        if (!s.scope().isEmpty())
            d.append("范围维度（用户说了取值就筛选，说“按××”就分组，没说的由平台按默认值取）：")
                    .append(
                            String.join(
                                    "；",
                                    s.scope().stream()
                                            .map(
                                                    x ->
                                                            label(x)
                                                                    + " "
                                                                    + x.name()
                                                                    + " 默认 "
                                                                    + x.defaultValue())
                                            .toList()))
                    .append("。");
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
                    .append(r.calibers().isEmpty() ? "" : "，口径 " + String.join("、", r.calibers()))
                    .append(r.note() == null ? "" : "；" + r.note())
                    .append("。");
        d.append("每个口径每个")
                .append(s.time() == null ? "统计单元" : "month".equals(s.time().grain()) ? "月" : "日")
                .append("一行；查询时必须按 caliber 筛选单个口径或按 caliber 分组，不同口径之间可能互相包含，不能相加。");
        return d.toString();
    }

    /**
     * 2026-12-05: units differ per caliber in one table (万, 户, 款), so a measure-level unit cannot
     * describe them; each value is stored in its caliber's unit and must be shown as is.
     */
    private static String caliberUnits(CaliberList list) {
        boolean any = list.calibers().stream().anyMatch(c -> c.unit() != null);
        return any
                ? "。各口径的数值已按该口径的单位存储（单位见 caliber 取值后的括号，或 caliber_info），" + "展示时直接加上该单位，不要再换算或除以一万"
                : "";
    }

    /**
     * 2026-12-05 (user decision): targets come from documents and are compared over a period the
     * document sets (e.g. the last four months' average). They are written in the caliber note
     * ("考核目标：…；考核方式：…") and the model computes the comparison from the returned rows,
     * instead of a compiled derived caliber.
     */
    private static String targets(CaliberList list) {
        List<String> names =
                list.calibers().stream()
                        .filter(c -> c.note() != null && c.note().contains(TARGET_MARK))
                        .map(c -> "「" + c.name() + "」")
                        .toList();
        if (names.isEmpty()) return "";
        return "。口径"
                + String.join("", names)
                + "的说明写了考核目标和考核方式：和目标比较时先在 dimensions 中加入 caliber_info 读出考核方式，"
                + "按考核方式一次查出所需的各期（period 用 gte、lte 筛选并在 dimensions 中加入 period），"
                + "用 compute 对查询结果按同一口径各期取平均并计算完成率，回答列出各期数值、平均值、目标和完成率；"
                + "返回的期数少于考核方式要求时说明数据不足，不用已有期数代替，也不要拿单期值和目标比较";
    }

    private static String synonyms(CaliberList list) {
        List<String> parts = new ArrayList<>();
        for (CaliberList.Caliber c : list.calibers())
            if (!c.synonyms().isEmpty())
                parts.add(String.join("、", c.synonyms()) + " 指 " + c.name());
        return parts.isEmpty() ? "" : "常见说法：" + String.join("；", parts) + "。";
    }

    static Map<String, Object> member(
            String name, String expression, String type, String description) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", name);
        m.put("expression", expression);
        m.put("type", type);
        m.put("properties", Map.of("description", description));
        return m;
    }

    // ------------------------------------------------------------------ workspace sync

    /**
     * The compiled MDL without the views generated from caliber lists: their SQL repeats every
     * caliber, cannot be queried by the assistant, and is what makes the document long. Null when
     * there is nothing to leave out.
     */
    public static String withoutGenerated(String mdl, Path published) {
        Set<String> generated = new java.util.HashSet<>(Set.of(CaliberAssessment.VIEW));
        compiledLists(published).forEach(l -> generated.add(l.viewName()));
        if (generated.size() == 1) return null;
        try {
            var json = new com.fasterxml.jackson.databind.ObjectMapper();
            var root = json.readTree(mdl);
            if (!(root.path("views") instanceof com.fasterxml.jackson.databind.node.ArrayNode all))
                return null;
            int before = all.size();
            for (int i = all.size() - 1; i >= 0; i--) {
                if (generated.contains(all.get(i).path("name").asText())) all.remove(i);
            }
            return all.size() == before ? null : json.writeValueAsString(root);
        } catch (IOException e) {
            return null;
        }
    }

    /** Lists under {@code calibers/}, keyed by workspace-relative path, sorted for stable output. */
    public static Map<String, String> lists(Path root) {
        Map<String, String> out = new TreeMap<>();
        Path dir = root.resolve(CaliberList.DIRECTORY);
        if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) return out;
        try (Stream<Path> files = Files.list(dir)) {
            for (Path f : files.filter(p -> p.getFileName().toString().endsWith(".yml")).toList())
                out.put(
                        CaliberList.DIRECTORY + "/" + f.getFileName(),
                        Files.readString(f, StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new DatasetException("读取口径清单失败：" + e.getMessage(), e);
        }
        return out;
    }

    /**
     * spec160 §17: models read through a published caliber list or detail declaration, lower
     * case. Their default time comes from the list or declaration, so a missing date is not asked.
     */
    public static java.util.Set<String> governedModels(Path published) {
        java.util.Set<String> out = new java.util.HashSet<>();
        if (published == null) return out;
        try {
            for (Map.Entry<String, String> e : lists(published).entrySet()) {
                CaliberList.Parsed parsed = CaliberList.parse(e.getKey(), e.getValue());
                if (parsed.ok()) out.add(parsed.list().model().toLowerCase(Locale.ROOT));
            }
            for (DetailDeclaration d : DetailDeclaration.compiled(published).values())
                out.add(d.model().toLowerCase(Locale.ROOT));
        } catch (RuntimeException e) {
            return out;
        }
        return out;
    }

    /** Columns of {@code models/<model>/metadata.yml}, or null when the model does not exist. */
    public static ModelColumns modelColumns(Path root, String model) {
        Path file = root.resolve("models").resolve(model).resolve("metadata.yml");
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return null;
        try {
            Map<String, Object> parsed =
                    CaliberList.map(READER.readValue(file.toFile(), Object.class));
            Map<String, String> types = new LinkedHashMap<>();
            if (parsed != null && parsed.get("columns") instanceof List<?> cols)
                for (Object col : cols) {
                    Map<String, Object> c = CaliberList.map(col);
                    String name = c == null ? null : CaliberList.text(c.get("name"));
                    if (name != null) {
                        String type = CaliberList.text(c.get("type"));
                        types.put(name.toLowerCase(Locale.ROOT), type == null ? "" : type);
                    }
                }
            return new ModelColumns(model, types);
        } catch (IOException e) {
            return null;
        }
    }

    /** Parses and compiles one list against the workspace's models. */
    public static Compiled compile(Path root, String listPath, String yaml) {
        return compile(root, listPath, yaml, DimensionDictionary.read(root, listPath));
    }

    /** With dimension settings that are saved together with the list. */
    static Compiled compile(Path root, String listPath, String yaml, DimensionDictionary dict) {
        CaliberList.Parsed parsed = CaliberList.parse(listPath, yaml);
        if (!parsed.ok()) return new Compiled(null, null, null, null, null, parsed.errors());
        return compile(parsed.list(), listPath, modelColumns(root, parsed.list().model()), dict);
    }

    /**
     * Regenerates every list's View and Cube and removes generated files whose list is gone.
     * Lists that do not compile keep their previous generated files; {@link #check} reports them.
     */
    public static List<MdlIssue> sync(Path root) {
        List<MdlIssue> issues = new ArrayList<>();
        Map<String, String> expected = new LinkedHashMap<>();
        List<CaliberAssessment.Source> sources = new ArrayList<>();
        for (Map.Entry<String, String> list : lists(root).entrySet()) {
            // A removed table's list generates nothing, so its stale View and Cube are deleted.
            String dormant = dormantModel(root, list.getValue());
            if (dormant != null) {
                issues.add(
                        new MdlIssue("warning", dormantWarning(list.getKey(), dormant), "local"));
                continue;
            }
            Compiled compiled = compile(root, list.getKey(), list.getValue());
            if (compiled.ok())
                sources.add(
                        new CaliberAssessment.Source(
                                list.getKey(),
                                compiled.list(),
                                modelColumns(root, compiled.list().model())));
            if (!compiled.ok()) {
                compiled.errors()
                        .forEach(
                                e ->
                                        issues.add(
                                                new MdlIssue(
                                                        "error",
                                                        list.getKey() + "：" + e,
                                                        "local")));
                generatedFrom(root, list.getKey()).forEach(p -> expected.put(p, null));
                continue;
            }
            expected.put(compiled.viewPath(), compiled.view());
            expected.put(compiled.cubePath(), compiled.cube());
        }
        // spec160: each detail declaration generates its query entry View.
        for (Map.Entry<String, String> d : DetailDeclaration.declarations(root).entrySet()) {
            String dormant = dormantModel(root, d.getValue());
            if (dormant != null) {
                issues.add(new MdlIssue("warning", dormantWarning(d.getKey(), dormant), "local"));
                continue;
            }
            DetailDeclaration.Compiled compiled =
                    DetailDeclaration.compile(root, d.getKey(), d.getValue());
            if (!compiled.ok()) {
                compiled.errors()
                        .forEach(
                                e ->
                                        issues.add(
                                                new MdlIssue(
                                                        "error", d.getKey() + "：" + e, "local")));
                generatedFrom(root, d.getKey()).forEach(p -> expected.put(p, null));
                continue;
            }
            expected.put(compiled.viewPath(), compiled.view());
        }
        // spec159: the knowledge base's assessment rows; a failing one keeps its previous files.
        CaliberAssessment.Result assessment = CaliberAssessment.compile(sources);
        if (!assessment.ok()) {
            assessment.errors().forEach(e -> issues.add(new MdlIssue("error", e, "local")));
            expected.put(CaliberAssessment.VIEW_PATH, null);
            expected.put(CaliberAssessment.CUBE_PATH, null);
        } else if (!assessment.empty()) {
            expected.put(CaliberAssessment.VIEW_PATH, assessment.view());
            expected.put(CaliberAssessment.CUBE_PATH, assessment.cube());
        }
        try {
            for (String path : generated(root).keySet())
                if (!expected.containsKey(path)) deleteGenerated(root, path);
            for (Map.Entry<String, String> e : expected.entrySet()) {
                if (e.getValue() == null) continue;
                Path file = root.resolve(e.getKey());
                String existing =
                        Files.isRegularFile(file)
                                ? Files.readString(file, StandardCharsets.UTF_8)
                                : null;
                if (existing != null && !isGenerated(existing)) {
                    issues.add(
                            new MdlIssue(
                                    "error",
                                    e.getKey()
                                            + " 已存在且不是由口径清单或明细声明生成的文件，请给口径清单换一个 name 或给明细声明换一个"
                                            + " entry",
                                    "local"));
                    continue;
                }
                if (e.getValue().equals(existing)) continue;
                Files.createDirectories(file.getParent());
                Files.writeString(file, e.getValue(), StandardCharsets.UTF_8);
            }
        } catch (IOException ex) {
            throw new DatasetException("生成口径视图与指标失败：" + ex.getMessage(), ex);
        }
        writeRules(root);
        return issues;
    }

    /**
     * Regenerates the caliber Views and Cubes and reports whether a generated file changed. A
     * compiler upgrade changes what a list compiles to; without this, an existing knowledge base
     * would fail the publish check ("与口径清单不一致") until someone edited one of its lists.
     */
    public static boolean refresh(Path root) {
        if (!Files.isDirectory(root)) return false;
        Map<String, String> before = generated(root);
        if (before.isEmpty()
                && lists(root).isEmpty()
                && DetailDeclaration.declarations(root).isEmpty()) return false;
        sync(root);
        return !before.equals(generated(root));
    }

    /** spec149 P4: the generated selection rules, read through the official instructions. */
    public static final String RULES_FILE = "knowledge/rules/calibers.md";

    /**
     * spec149 P5 / spec156: the selection index over every compiling list, read first through the
     * official instructions. It answers only "which table": question routes, then one row per
     * table with what tells tables apart (business, audience, measure and caliber wordings, what
     * it does not answer). How to query a chosen table (measure meanings, scope defaults, period
     * values) stays in its Cube, which the query gate enforces. Returns null when there is no list.
     */
    static String rules(Path root) {
        List<CaliberList> lists = compiledLists(root);
        Map<String, DetailDeclaration> details = DetailDeclaration.compiled(root);
        if (lists.isEmpty() && details.isEmpty()) return null;
        StringBuilder out =
                new StringBuilder("# 口径指标\n\n")
                        .append(
                                details.isEmpty()
                                        ? "<!-- 由 calibers/ 下的口径清单生成，请修改口径清单而不是本文件。 -->\n\n"
                                        : "<!-- 由 calibers/ 下的口径清单和 details/"
                                                + " 下的明细声明生成，请修改清单或声明而不是本文件。 -->\n\n");
        List<String> routes = new ArrayList<>();
        for (CaliberList list : lists)
            for (CaliberList.Route r : list.scenario().routes())
                routes.add(
                        "| "
                                + cell(String.join("、", r.ask()))
                                + " | "
                                + cell(list.scenario().subject())
                                + "（"
                                + list.cubeName()
                                + "） | "
                                + cell(routeMeasures(list, r))
                                + " | "
                                + cell(
                                        r.calibers().isEmpty()
                                                ? "按用户说的口径"
                                                : String.join("、", r.calibers()))
                                + " | "
                                + cell(r.note() == null ? "" : r.note())
                                + " |");
        // spec160: a detail table's routes name its query entry, read with run_sql.
        for (DetailDeclaration d : details.values())
            for (DetailDeclaration.Route r : d.routes())
                routes.add(
                        "| "
                                + cell(String.join("、", r.ask()))
                                + " | "
                                + cell(d.subject())
                                + "（对象统计表，run_sql 查 "
                                + d.entry()
                                + "） | 按问题选列 | — | "
                                + cell(r.note() == null ? "" : r.note())
                                + " |");
        if (!routes.isEmpty())
            out.append("## 问题路由\n\n")
                    .append("用户的问题用到下列说法时，按该行选表、取指标（多个指标一次查询、并列展示），优先于下方总表：\n\n")
                    .append("| 用户问法 | 查哪张表 | 指标 | 口径 | 说明 |\n")
                    .append("|---|---|---|---|---|\n")
                    .append(String.join("\n", routes))
                    .append("\n\n");
        if (!lists.isEmpty())
            out.append("## Canonical tables\n\n")
                    .append("没有命中问题路由时，按“业务 × 统计对象”和指标、口径的说法选表；选中后按该指标（Cube）的说明取数：\n\n")
                    .append("| 业务 | 统计对象 | 表 | 指标（Cube） | 粒度 | 指标及说法 | 默认指标 | 口径及说法 | 不适用 |\n")
                    .append("|---|---|---|---|---|---|---|---|---|\n");
        Set<String> models = new java.util.LinkedHashSet<>();
        for (CaliberList list : lists) {
            CaliberList.Scenario s = list.scenario();
            models.add(list.model());
            models.add(list.viewName());
            CaliberList.Measure primary = s.defaultMeasure();
            out.append("| ")
                    .append(cell(s.business() == null ? "未写" : keyText(s.business())))
                    .append(" | ")
                    .append(cell(s.audience() == null ? "未写" : keyText(s.audience())))
                    .append(" | ")
                    .append(cell(s.subject()))
                    .append(" | ")
                    .append(list.cubeName())
                    .append(" | ")
                    .append(s.time() == null ? "—" : "month".equals(s.time().grain()) ? "月" : "日")
                    .append(" | ")
                    .append(cell(measureWords(s)))
                    .append(" | ")
                    .append(primary == null ? "无，先问" : cell(measureText(primary)))
                    .append(" | ")
                    .append(cell(caliberWords(list)))
                    .append(" | ")
                    .append(s.notFor().isEmpty() ? "—" : cell(String.join("；", s.notFor())))
                    .append(" |\n");
        }
        StringBuilder valueLines = new StringBuilder();
        for (Map.Entry<String, String> entry : lists(root).entrySet()) {
            Compiled compiled = compile(root, entry.getKey(), entry.getValue());
            if (compiled.ok() && compiled.list().lookup() == null)
                valueLines.append(
                        scopeValueLines(
                                compiled.list(), DimensionDictionary.read(root, entry.getKey())));
        }
        if (!valueLines.isEmpty())
            out.append("\n## 统计范围取值\n\n")
                    .append(
                            "filters"
                                + " 里的范围取值必须是下列原值。用户的词与原值字面不同、意思相同（如全称与简称、错字）时，你判断对应哪个原值并在回答中写明；能对应多个原值时先问用户；只是相关、同类或所属大类的不算对应，说明没有这个取值，不要编造。\n\n")
                    .append(valueLines);
        if (!details.isEmpty()) out.append(detailRules(root, details.values()));
        boolean assessed =
                lists.stream()
                        .anyMatch(
                                l ->
                                        !l.offline().isEmpty()
                                                || l.calibers().stream()
                                                        .anyMatch(c -> c.assess() != null));
        if (assessed) {
            models.add(CaliberAssessment.VIEW);
            out.append(assessmentRules());
        }
        out.append("\n## 通用规则\n\n")
                .append(selectionRules(lists))
                .append(answerRules(root, lists, details, models));
        return out.toString();
    }

    /** How the index picks a table; the layered query context words this step itself. */
    static String selectionRules(List<CaliberList> lists) {
        return new StringBuilder()
                .append("- 先看“问题路由”：用户的说法命中时按该行选表和指标；命中多行、或与问题明显不符时，先向用户确认。\n")
                .append("- knowledge/rules/ 下其他文件（如 general.md）是人写的业务规则，同样适用；与本索引不一致时先向用户确认。\n")
                .append(
                        "- 没有命中时按总表选表：业务、统计对象、指标说法、口径说法共同确定一张表；对应多张表时先问是哪一个（问法只说到几张表共有的词、对得上多张表的统计对象也算），不要各查一遍并列作答；总表里没有这类业务、统计对象或指标时，说明当前没有这类数据，不用其他表凑数，也不用“不适用”所列的表回答。\n")
                .append("- 选中表后用 open_table 读这张表的说明，口径、范围、时间的写法以说明为准，平台会检查并在写错时给出正确写法。\n")
                .append(
                        lists.stream().anyMatch(l -> l.lookup() != null)
                                ? "- 按清单选名称取数的指标（"
                                        + String.join(
                                                "、",
                                                lists.stream()
                                                        .filter(l -> l.lookup() != null)
                                                        .map(CaliberList::cubeName)
                                                        .toList())
                                        + "）：业务叫法和维度值、写法见该表说明；"
                                        + "限定词对不上口径时也要按说明的写法查询，由平台给出结论。"
                                        + "\n"
                                : "")
                .toString();
    }

    /** Rules on measures, time, adding up and calculation that hold whichever table is read. */
    static String answerRules(
            Path root,
            List<CaliberList> lists,
            Map<String, DetailDeclaration> details,
            Set<String> models) {
        return new StringBuilder()
                .append("- 指标：用户只说统计对象、没说具体指标时用默认指标；默认指标为“无，先问”时先问；指标标注“待业务确认”时，回答中如实说明含义未确认。\n")
                .append(
                        "- 时间：用户明确指定时间时，按表里 period 的原值格式写筛选；没说时间时按“日期理解”里的默认日期规则，query_cube 省略"
                                + " period 筛选，由平台补上。\n")
                .append("- 不同口径之间可能互相包含，多天、多月的结果也不能相加或平均；用户要合计、一共时，分别列出各项数值并说明不能相加，不给出合计。\n")
                .append(
                        "- 计算：差值、增幅、环比、同比、占比、倍数等要在查询结果上再算的数，先用 query_cube"
                                + " 取齐所需各期、各项的原值（可以分几次查，每次结果登记为 q1、q2……），再调用 compute"
                                + " 对这些结果表写 SQL 计算；回答中的计算结果只来自 compute"
                                + " 的结果，并写明算法（如“(本期−上期)÷上期”）。不心算、不手算，也不用 run_sql 代算；compute"
                                + " 计算失败时，只列出各项原值并说明暂时无法计算。合计仍按上一条处理。\n")
                .append(
                        !details.isEmpty() && allModelsCovered(root, lists)
                                ? "- 汇总指标表只用 query_cube；对象统计表只对它的查询入口（"
                                        + String.join(
                                                "、",
                                                details.values().stream()
                                                        .map(DetailDeclaration::entry)
                                                        .toList())
                                        + "）用 run_sql，不对原表、汇总指标表或口径视图写 SQL。\n"
                                : allModelsCovered(root, lists)
                                        ? "- 本知识库每张表都按口径取数，任何问题都只用 query_cube，不用 run_sql。\n"
                                        : "- 以上指标覆盖的问题只用 query_cube，不要对这些表或生成的口径视图（"
                                                + String.join("、", models)
                                                + "）用 run_sql；其他问题照常用 run_sql。\n")
                .toString();
    }

    /** What the assessment result Cube answers and how its numbers are quoted. */
    static String assessmentRules() {
        return new StringBuilder()
                .append("\n## 考核结果\n\n")
                .append("- 考核完成情况、是否达标、完成率、哪些产品或考核项危险等问题，先查考核结果指标 ")
                .append(CaliberAssessment.CUBE)
                .append("：完成值、目标、单位、达标状态和已到账期数都已由平台按口径清单声明的考核方式算好，一次查询即可，写法见该指标说明。\n")
                .append(
                        "- 回答直接引用返回的数值、单位和状态，不要换算、相加、平均，也不要自己判断是否达标；各主体的达标状态分布按 owner、state 分组查"
                                + " item_count，全部主体合计只按 state 分组查"
                                + " item_count，不要取明细后自己数，也不要数返回的行数；需要逐期明细时再查对应表的指标。\n")
                .append(
                        "- 只问某一账期（如“11月”）某个口径的数值、没问考核完成、达标或完成率时，查该口径所在表的指标取这一期的值，不用考核结果的区间完成值代替；两者都问时分别列出。\n")
                .append(
                        "- 主指标与扣分项绑定：按 main_group"
                                + " 归组，每个主指标后紧跟它的全部扣分项；只问某一项或只列未达标项时，也列出同组的主指标和扣分项及其状态。\n")
                .append(
                        "- 状态为“平台无数据”的口径，注明该指标数据不来源于平台、完成情况需业务另行提供，目标照引"
                                + " target_text；回答中不是本轮平台查询返回的数字（如业务文档、用户提供的数字），也要注明来源。\n")
                .append(
                        "- 还差多少才能达标，用 compute 对考核结果的 actual_value、target_value"
                                + " 求差并写明是平台计算，不要心算或估算。\n")
                .append(
                        "- 问未达标、变化的原因或建议时可以分析：依据同组主指标和扣分项的状态、相关指标的逐期走势（需要时另查对应表的指标），结论写明是基于数据的推断、需业务验证，不写成确定的归因；本轮提供联网搜索时可补充公开资料并注明来源。\n")
                .toString();
    }

    /**
     * spec160: the detail tables of the index. Each row names the query entry and the
     * declaration's hard constraints, which the run_sql gate enforces; wordings and answer
     * requirements stay in the hand-written rules.
     */
    static String detailRules(Path root, java.util.Collection<DetailDeclaration> details) {
        StringBuilder out =
                new StringBuilder("\n## 对象统计表\n\n")
                        .append("下列表按明细查询：只对“查询入口”用 run_sql，固定条件已写在入口里，不用再加，也不要对原表写 SQL。\n\n")
                        .append("| 主题 | 查询入口 | 一行代表 | 可用列 | 必须筛选或分组 | 不可相加 | 时间列 | 没说日期时 |\n")
                        .append("|---|---|---|---|---|---|---|---|\n");
        for (DetailDeclaration d : details) {
            Map<String, String> labels = CaliberService.displayNames(root, d.model());
            List<String> columns = new ArrayList<>();
            for (String c : d.columns()) {
                String label = labels.get(c.toLowerCase(Locale.ROOT));
                columns.add(label == null ? c : c + "（" + label + "）");
            }
            List<String> scope = new ArrayList<>();
            for (DetailDeclaration.Scope sc : d.scope())
                scope.add(
                        sc.column()
                                + (sc.defaultValue() == null
                                        ? "（没说时逐个列出）"
                                        : "（没说时取 " + sc.defaultValue() + "）"));
            DetailDeclaration.Time t = d.time();
            out.append("| ")
                    .append(cell(d.subject()))
                    .append(" | ")
                    .append(d.entry())
                    .append(" | ")
                    .append(cell(String.join(" × ", d.grain())))
                    .append(" | ")
                    .append(cell(String.join("、", columns)))
                    .append(" | ")
                    .append(scope.isEmpty() ? "—" : cell(String.join("、", scope)))
                    .append(" | ")
                    .append(
                            d.nonAdditive().isEmpty()
                                    ? "—"
                                    : cell(String.join("、", d.nonAdditive())))
                    .append(" | ")
                    .append(t.column())
                    .append("（")
                    .append("date".equals(t.format()) ? "日期，写法 '2026-10-01'" : t.format())
                    .append("） | ")
                    .append("取" + DetailDeclaration.latestText(t))
                    .append(" |\n");
        }
        out.append(
                        "\n"
                                + "- SQL 必须带时间列条件；“必须筛选或分组”的列要写条件、按它分组或写进 SELECT"
                                + " 逐行列出；用户没说时按默认值取，没有默认值时逐个列出，并在回答中说明。\n")
                .append("- 不可相加的列不能跨日期、跨范围或跨行 SUM、AVG；多天、多范围时分别列出，不给合计。\n")
                .append("- 平台在执行前检查以上要求，写错时会给出正确写法。\n");
        return out.toString();
    }

    /** "order_count（cnt_zd，默认）、…" for a route; an empty list falls back to the table's own. */
    private static String routeMeasures(CaliberList list, CaliberList.Route r) {
        if (r.measures().isEmpty()) {
            CaliberList.Measure primary = list.scenario().defaultMeasure();
            return primary == null ? "按问题选指标，对应多个时先问" : measureText(primary) + "（默认指标）";
        }
        List<String> out = new ArrayList<>();
        for (String name : r.measures())
            list.scenario().measures().stream()
                    .filter(m -> m.name().equals(name))
                    .findFirst()
                    .ifPresent(
                            m ->
                                    out.add(
                                            m.name()
                                                    + "（"
                                                    + (m.label() == null ? m.column() : m.label())
                                                    + (m.isDefault() ? "，默认" : "")
                                                    + "）"));
        return String.join("、", out);
    }

    /** "order_count（cnt_zd）" or "dau（活跃用户数）": the Cube name the query uses, then its label. */
    private static String measureText(CaliberList.Measure m) {
        return m.name() + "（" + (m.label() == null ? m.column() : m.label()) + "）";
    }

    /** Every measure with its wordings, marking ones whose meaning awaits the business. */
    static String measureWords(CaliberList.Scenario s) {
        List<String> out = new ArrayList<>();
        for (CaliberList.Measure m : s.measures()) {
            StringBuilder t = new StringBuilder(measureText(m));
            if (!m.synonyms().isEmpty()) t.append("：").append(String.join("、", m.synonyms()));
            if (m.description() != null && m.description().contains("待业务确认")) t.append("（含义待确认）");
            out.add(t.toString());
        }
        return String.join("；", out);
    }

    /** Caliber names with their wordings, grouped by system when a list has several. */
    /** A name and its other wordings; a wording equal to the name is not repeated. */
    static String withSynonyms(String name, List<String> synonyms) {
        List<String> others = synonyms.stream().filter(w -> !w.equals(name)).distinct().toList();
        return others.isEmpty() ? name : name + "（也叫" + String.join("、", others) + "）";
    }

    static String caliberWords(CaliberList list) {
        if (list.wholeTable()) return "不分口径（整表一个统计，按范围取值）";
        Map<String, List<String>> groups = new LinkedHashMap<>();
        for (CaliberList.Caliber c : list.calibers())
            groups.computeIfAbsent(c.group() == null ? "" : c.group(), k -> new ArrayList<>())
                    .add(withSynonyms(c.name(), c.synonyms()));
        if (list.lookup() != null) {
            List<String> all = new ArrayList<>();
            groups.values().forEach(all::addAll);
            list.lookup().words().forEach(w -> all.add(String.join("、", w.say())));
            return String.join("、", all) + "；以及表里的其他分类、渠道等名称（见该表说明，直接用原词查）";
        }
        if (groups.size() == 1) return String.join("、", groups.values().iterator().next());
        List<String> out = new ArrayList<>();
        groups.forEach(
                (g, names) -> out.add((g.isEmpty() ? "其他" : g) + "：" + String.join("、", names)));
        return String.join("；", out);
    }

    /**
     * spec149 P7-2: whether every table model has a list, as in a caliber knowledge base. Then
     * the rules say run_sql is never used, instead of sending other questions to it.
     */
    private static boolean allModelsCovered(Path root, List<CaliberList> lists) {
        Set<String> covered = new java.util.HashSet<>();
        for (CaliberList l : lists) covered.add(l.model().toLowerCase(Locale.ROOT));
        covered.addAll(DetailDeclaration.declaredModels(root));
        Path models = root.resolve("models");
        if (!Files.isDirectory(models, LinkOption.NOFOLLOW_LINKS)) return false;
        try (java.util.stream.Stream<Path> dirs = Files.list(models)) {
            return dirs.filter(d -> Files.isRegularFile(d.resolve("metadata.yml")))
                    .filter(d -> !Files.exists(d.resolve("ref_sql.sql")))
                    .allMatch(
                            d ->
                                    covered.contains(
                                            d.getFileName().toString().toLowerCase(Locale.ROOT)));
        } catch (IOException e) {
            return false;
        }
    }

    private static String keyText(CaliberList.Key key) {
        return key.synonyms().isEmpty()
                ? key.name()
                : key.name() + "（" + String.join("、", key.synonyms()) + "）";
    }

    private static String cell(String text) {
        return text.replace("|", "／").replace("\n", " ");
    }

    /** Lists that compile against their model, in path order. */
    public static List<CaliberList> compiledLists(Path root) {
        List<CaliberList> out = new ArrayList<>();
        for (Map.Entry<String, String> entry : lists(root).entrySet()) {
            Compiled compiled = compile(root, entry.getKey(), entry.getValue());
            if (compiled.ok()) out.add(compiled.list());
        }
        return out;
    }

    /**
     * spec149 P5: tables are chosen by business x audience, so two lists answering the same pair
     * at the same grain, a pair a list leaves out while several lists exist, or a selection word
     * that is also another table's caliber name would make the choice a guess.
     */
    public static List<MdlIssue> indexWarnings(Path root) {
        List<MdlIssue> issues = new ArrayList<>();
        List<CaliberList> lists = compiledLists(root);
        if (lists.size() < 2) return issues;
        for (CaliberList list : lists)
            if (list.scenario().business() == null || list.scenario().audience() == null)
                issues.add(
                        new MdlIssue(
                                "warning",
                                "口径清单 "
                                        + list.name()
                                        + " 没写 scenario.business 或 scenario.audience；多张表时问数靠这两项选表",
                                "calibers"));
        for (int i = 0; i < lists.size(); i++)
            for (int j = i + 1; j < lists.size(); j++) {
                CaliberList a = lists.get(i);
                CaliberList b = lists.get(j);
                if (overlaps(a.scenario().business(), b.scenario().business())
                        && overlaps(a.scenario().audience(), b.scenario().audience())
                        && java.util.Objects.equals(grain(a), grain(b)))
                    issues.add(
                            new MdlIssue(
                                    "warning",
                                    "口径清单 "
                                            + a.name()
                                            + " 与 "
                                            + b.name()
                                            + " 的业务和统计对象相同（时间粒度也相同），问数无法区分；请在其中一张的 scenario"
                                            + " 中写明区别或改用不同说法",
                                    "calibers"));
            }
        for (CaliberList a : lists)
            for (CaliberList b : lists) {
                if (a == b) continue;
                Set<String> words = new java.util.LinkedHashSet<>();
                if (a.scenario().business() != null) words.addAll(a.scenario().business().all());
                if (a.scenario().audience() != null) words.addAll(a.scenario().audience().all());
                for (CaliberList.Caliber c : b.calibers())
                    for (String w : words)
                        if (c.name().equals(w) || c.synonyms().contains(w))
                            issues.add(
                                    new MdlIssue(
                                            "warning",
                                            "口径清单 "
                                                    + a.name()
                                                    + " 的选表说法「"
                                                    + w
                                                    + "」也是 "
                                                    + b.name()
                                                    + " 的口径「"
                                                    + c.name()
                                                    + "」，问数可能选错表",
                                            "calibers"));
            }
        return issues;
    }

    /**
     * spec156: a question route is the platform's own answer to "which table", so a wording routed
     * to two tables, twice in one table, or to a table that lists it as not answered would make
     * the answer a guess. Problems are keyed by list path; publishing is blocked by {@link #check}.
     */
    public static Map<String, List<String>> routeConflicts(Path root) {
        Map<String, List<String>> out = new TreeMap<>();
        Map<String, List<String>> owners = new LinkedHashMap<>();
        Map<String, CaliberList> byPath = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : lists(root).entrySet()) {
            Compiled compiled = compile(root, entry.getKey(), entry.getValue());
            if (compiled.ok()) byPath.put(entry.getKey(), compiled.list());
        }
        for (Map.Entry<String, CaliberList> e : byPath.entrySet()) {
            CaliberList.Scenario s = e.getValue().scenario();
            Set<String> seen = new java.util.HashSet<>();
            for (CaliberList.Route r : s.routes())
                for (String ask : r.ask()) {
                    String key = ask.strip().toLowerCase(Locale.ROOT);
                    if (!seen.add(key))
                        out.computeIfAbsent(e.getKey(), k -> new ArrayList<>())
                                .add("问法「" + ask + "」在本表的问题路由里写了不止一次，请合并为一条");
                    owners.computeIfAbsent(key, k -> new ArrayList<>()).add(e.getKey());
                    for (String not : s.notFor())
                        if (not.contains(ask.strip()))
                            out.computeIfAbsent(e.getKey(), k -> new ArrayList<>())
                                    .add("问法「" + ask + "」路由到本表，但本表“不适用”写着“" + not + "”；请确认后删改其中一处");
                }
        }
        for (Map.Entry<String, List<String>> o : owners.entrySet()) {
            List<String> paths = o.getValue().stream().distinct().toList();
            if (paths.size() < 2) continue;
            for (String path : paths)
                out.computeIfAbsent(path, k -> new ArrayList<>())
                        .add(
                                "问法「"
                                        + o.getKey()
                                        + "」同时路由到多张表（"
                                        + String.join(
                                                "、",
                                                paths.stream()
                                                        .map(
                                                                x ->
                                                                        byPath.get(x)
                                                                                .scenario()
                                                                                .subject())
                                                        .toList())
                                        + "），问数无法确定查哪张；请只保留在一张表");
        }
        return out;
    }

    private static boolean overlaps(CaliberList.Key a, CaliberList.Key b) {
        if (a == null || b == null) return false;
        for (String x : a.all()) for (String y : b.all()) if (x.equalsIgnoreCase(y)) return true;
        return false;
    }

    private static String grain(CaliberList list) {
        return list.scenario().time() == null ? null : list.scenario().time().grain();
    }

    /**
     * spec159: writes or removes the assessment View and Cube so they match the lists under
     * {@code root}, e.g. after held-back lists were restored in a publish staging copy. Leaves
     * them as they are when the assessment does not compile; {@link #check} reports that.
     */
    public static void writeAssessment(Path root) {
        List<CaliberAssessment.Source> sources = new ArrayList<>();
        for (Map.Entry<String, String> list : lists(root).entrySet()) {
            Compiled compiled = compile(root, list.getKey(), list.getValue());
            if (compiled.ok())
                sources.add(
                        new CaliberAssessment.Source(
                                list.getKey(),
                                compiled.list(),
                                modelColumns(root, compiled.list().model())));
        }
        CaliberAssessment.Result assessment = CaliberAssessment.compile(sources);
        if (!assessment.ok()) return;
        try {
            for (String[] file :
                    List.of(
                            new String[] {CaliberAssessment.VIEW_PATH, assessment.view()},
                            new String[] {CaliberAssessment.CUBE_PATH, assessment.cube()})) {
                Path path = root.resolve(file[0]);
                String existing =
                        Files.isRegularFile(path)
                                ? Files.readString(path, StandardCharsets.UTF_8)
                                : null;
                if (existing != null && !isGenerated(existing)) continue;
                if (file[1] == null) {
                    if (existing != null) deleteGenerated(root, file[0]);
                    continue;
                }
                if (file[1].equals(existing)) continue;
                Files.createDirectories(path.getParent());
                Files.writeString(path, file[1], StandardCharsets.UTF_8);
            }
        } catch (IOException e) {
            throw new DatasetException("生成考核结果视图失败：" + e.getMessage(), e);
        }
    }

    /** Writes or removes {@link #RULES_FILE} so it matches the lists. */
    public static void writeRules(Path root) {
        Path file = root.resolve(RULES_FILE);
        String text = rules(root);
        try {
            if (text == null) {
                Files.deleteIfExists(file);
                return;
            }
            if (Files.isRegularFile(file)
                    && text.equals(Files.readString(file, StandardCharsets.UTF_8))) return;
            Files.createDirectories(file.getParent());
            Files.writeString(file, text, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new DatasetException("生成口径选表规则失败：" + e.getMessage(), e);
        }
    }

    /** Publish gate: every list compiles and its generated files are exactly what it produces. */
    public static List<MdlIssue> check(Path root) {
        List<MdlIssue> issues = new ArrayList<>();
        routeConflicts(root)
                .forEach(
                        (path, problems) ->
                                problems.forEach(
                                        p ->
                                                issues.add(
                                                        new MdlIssue(
                                                                "error",
                                                                path + "：" + p,
                                                                "calibers"))));
        Map<String, String> generated = generated(root);
        Map<String, String> owners = new LinkedHashMap<>();
        List<CaliberAssessment.Source> sources = new ArrayList<>();
        for (Map.Entry<String, String> list : lists(root).entrySet()) {
            if (dormantModel(root, list.getValue()) != null) continue;
            Compiled compiled = compile(root, list.getKey(), list.getValue());
            if (compiled.ok())
                sources.add(
                        new CaliberAssessment.Source(
                                list.getKey(),
                                compiled.list(),
                                modelColumns(root, compiled.list().model())));
            if (!compiled.ok()) {
                compiled.errors()
                        .forEach(
                                e ->
                                        issues.add(
                                                new MdlIssue(
                                                        "error",
                                                        list.getKey() + "：" + e,
                                                        "local")));
                continue;
            }
            for (String[] file :
                    List.of(
                            new String[] {compiled.viewPath(), compiled.view()},
                            new String[] {compiled.cubePath(), compiled.cube()})) {
                owners.put(file[0], list.getKey());
                if (!file[1].equals(generated.get(file[0])))
                    issues.add(
                            new MdlIssue(
                                    "error",
                                    file[0] + " 与口径清单 " + list.getKey() + " 不一致，请修改口径清单而不是生成文件",
                                    "local"));
            }
        }
        for (Map.Entry<String, String> d : DetailDeclaration.declarations(root).entrySet()) {
            if (dormantModel(root, d.getValue()) != null) continue;
            DetailDeclaration.Compiled compiled =
                    DetailDeclaration.compile(root, d.getKey(), d.getValue());
            if (!compiled.ok()) {
                compiled.errors()
                        .forEach(
                                e ->
                                        issues.add(
                                                new MdlIssue(
                                                        "error", d.getKey() + "：" + e, "local")));
                continue;
            }
            owners.put(compiled.viewPath(), d.getKey());
            if (!compiled.view().equals(generated.get(compiled.viewPath())))
                issues.add(
                        new MdlIssue(
                                "error",
                                compiled.viewPath()
                                        + " 与明细声明 "
                                        + d.getKey()
                                        + " 不一致，请修改明细声明而不是生成文件",
                                "local"));
        }
        CaliberAssessment.Result assessment = CaliberAssessment.compile(sources);
        if (!assessment.ok()) {
            assessment.errors().forEach(e -> issues.add(new MdlIssue("error", e, "local")));
            // The lists still declare an assessment; its files wait for the errors above to be
            // fixed rather than being reported as left over from a deleted list.
            owners.put(CaliberAssessment.VIEW_PATH, CaliberAssessment.OWNER);
            owners.put(CaliberAssessment.CUBE_PATH, CaliberAssessment.OWNER);
        } else if (!assessment.empty())
            for (String[] file :
                    List.of(
                            new String[] {CaliberAssessment.VIEW_PATH, assessment.view()},
                            new String[] {CaliberAssessment.CUBE_PATH, assessment.cube()})) {
                owners.put(file[0], CaliberAssessment.OWNER);
                if (!file[1].equals(generated.get(file[0])))
                    issues.add(
                            new MdlIssue(
                                    "error", file[0] + " 与口径清单的考核声明不一致，请修改口径清单而不是生成文件", "local"));
            }
        for (String path : generated.keySet())
            if (!owners.containsKey(path) && generatedOwnerMissing(root, generated.get(path)))
                issues.add(new MdlIssue("error", path + " 由已删除的口径清单生成，请重新生成", "local"));
        String rules = rules(root);
        Path rulesFile = root.resolve(RULES_FILE);
        try {
            String current =
                    Files.isRegularFile(rulesFile)
                            ? Files.readString(rulesFile, StandardCharsets.UTF_8)
                            : null;
            if (!java.util.Objects.equals(rules, current))
                issues.add(new MdlIssue("error", RULES_FILE + " 与口径清单不一致，请修改口径清单而不是该文件", "local"));
        } catch (IOException e) {
            issues.add(new MdlIssue("error", "读取 " + RULES_FILE + " 失败", "local"));
        }
        return issues;
    }

    /**
     * spec149: a caliber's conditions live only in its list. A business-rule line that names a
     * caliber and spells out a condition on one of the list's columns is probably a duplicate
     * left behind (or a caliber written into rules instead of the list); it is reported as a
     * warning, never rewritten by the platform.
     */
    /**
     * 2026-12-03: a caliber added in chat named only one of the six levels its siblings all set,
     * so it met summary and detail rows at once. A caliber leaving out a column every other
     * caliber of the list conditions on is a hint (writing the "unrestricted" word makes the
     * choice explicit); it never blocks, since a list may mean it.
     */
    static List<String> conditionGaps(CaliberList list) {
        List<String> out = new ArrayList<>();
        if (list.calibers().size() < 2) return out;
        for (CaliberList.Caliber c : list.calibers()) {
            Set<String> shared = null;
            for (CaliberList.Caliber other : list.calibers()) {
                if (other == c) continue;
                Set<String> cols = new java.util.LinkedHashSet<>();
                other.where().keySet().forEach(k -> cols.add(k.toLowerCase(Locale.ROOT)));
                if (shared == null) shared = cols;
                else shared.retainAll(cols);
            }
            if (shared == null) continue;
            Set<String> own = new java.util.HashSet<>();
            c.where().keySet().forEach(k -> own.add(k.toLowerCase(Locale.ROOT)));
            List<String> missing = shared.stream().filter(k -> !own.contains(k)).toList();
            if (!missing.isEmpty())
                out.add(
                        "口径「"
                                + c.name()
                                + "」没有写 "
                                + String.join("、", missing)
                                + " 的条件（同表其他口径都写了），查询可能同时命中汇总行和明细行；不加条件请写“"
                                + list.unrestricted()
                                + "”");
        }
        return out;
    }

    public static List<MdlIssue> ruleWarnings(Path root) {
        List<MdlIssue> issues = new ArrayList<>(indexWarnings(root));
        Map<String, String> rules = new TreeMap<>();
        Path dir = root.resolve("knowledge/rules");
        if (Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
            try (Stream<Path> files = Files.list(dir)) {
                for (Path f :
                        files.filter(p -> p.toString().endsWith(".md"))
                                .filter(p -> !p.getFileName().toString().equals("calibers.md"))
                                .sorted()
                                .toList())
                    rules.put(
                            "knowledge/rules/" + f.getFileName(),
                            Files.readString(f, StandardCharsets.UTF_8));
            } catch (IOException e) {
                return issues;
            }
        }
        for (Map.Entry<String, String> list : lists(root).entrySet()) {
            CaliberList.Parsed parsed = CaliberList.parse(list.getKey(), list.getValue());
            if (parsed.list() == null) continue;
            conditionGaps(parsed.list())
                    .forEach(
                            g ->
                                    issues.add(
                                            new MdlIssue(
                                                    "warning",
                                                    g + "；口径清单 " + list.getKey(),
                                                    "calibers")));
            java.util.Set<String> columns = new java.util.LinkedHashSet<>();
            parsed.list().calibers().forEach(c -> columns.addAll(c.where().keySet()));
            if (columns.isEmpty()) continue;
            java.util.regex.Pattern condition =
                    java.util.regex.Pattern.compile(
                            "(?i)\\b("
                                    + String.join(
                                            "|",
                                            columns.stream()
                                                    .map(java.util.regex.Pattern::quote)
                                                    .toList())
                                    + ")\\s*(=|IN\\s*\\()");
            for (Map.Entry<String, String> rule : rules.entrySet())
                for (String line : rule.getValue().split("\\R")) {
                    if (!condition.matcher(line).find()) continue;
                    String named =
                            parsed.list().calibers().stream()
                                    .map(CaliberList.Caliber::name)
                                    .filter(line::contains)
                                    .findFirst()
                                    .orElse(null);
                    String excerpt =
                            line.strip().length() > 80
                                    ? line.strip().substring(0, 80) + "…"
                                    : line.strip();
                    issues.add(
                            new MdlIssue(
                                    "warning",
                                    rule.getKey()
                                            + " 中疑似口径漏进规则"
                                            + (named == null ? "" : "（与口径「" + named + "」重复）")
                                            + "：“"
                                            + excerpt
                                            + "”；取数条件应只写在口径清单 "
                                            + list.getKey(),
                                    "calibers"));
                }
        }
        return issues;
    }

    /** spec157: knowledge files people and the assistant write; the generated index is not one. */
    static final java.util.regex.Pattern KNOWLEDGE_FILE =
            java.util.regex.Pattern.compile("knowledge/(rules|glossary)/[^/]+\\.md");

    /** spec157: whether a workspace path is a rule or glossary file written by hand. */
    public static boolean isKnowledgeFile(String relative) {
        String path = relative.replace('\\', '/');
        return KNOWLEDGE_FILE.matcher(path).matches() && !path.equals(RULES_FILE);
    }

    /** Columns a list selects rows by: conditions, scope, fixed scope and the period column. */
    private static Set<String> conditionColumns(CaliberList list) {
        Set<String> out = new java.util.LinkedHashSet<>();
        list.calibers().forEach(c -> out.addAll(c.where().keySet()));
        list.scenario().scope().forEach(d -> out.add(d.column()));
        out.addAll(list.scenario().fixedScope().keySet());
        if (list.scenario().time() != null) out.add(list.scenario().time().column());
        return out;
    }

    /**
     * spec157 (ADR0158): lines of a rule or glossary text that spell out a row condition ("列 =
     * 取值", "列 IN (…)", also with backticks) on a column the caliber lists select rows by.
     * Conditions belong only to the lists.
     */
    public static List<String> conditionLines(Path root, String text) {
        if (text == null || text.isBlank()) return List.of();
        Set<String> columns = new java.util.LinkedHashSet<>();
        for (Map.Entry<String, String> list : lists(root).entrySet()) {
            CaliberList.Parsed parsed = CaliberList.parse(list.getKey(), list.getValue());
            if (parsed.list() != null) columns.addAll(conditionColumns(parsed.list()));
        }
        // spec160: a detail declaration's fixed conditions and scope are hard constraints too.
        for (Map.Entry<String, String> d : DetailDeclaration.declarations(root).entrySet()) {
            DetailDeclaration.Parsed parsed = DetailDeclaration.parse(d.getKey(), d.getValue());
            if (parsed.declaration() == null) continue;
            columns.addAll(parsed.declaration().fixed().keySet());
            parsed.declaration().scope().forEach(sc -> columns.add(sc.column()));
        }
        if (columns.isEmpty()) return List.of();
        java.util.regex.Pattern condition =
                java.util.regex.Pattern.compile(
                        "(?i)(?<![\\p{L}\\p{N}_])`?("
                                + String.join(
                                        "|",
                                        columns.stream()
                                                .map(java.util.regex.Pattern::quote)
                                                .toList())
                                + ")`?\\s*(=|IN\\s*\\()");
        List<String> out = new ArrayList<>();
        for (String line : text.split("\\R"))
            if (condition.matcher(line).find()) out.add(line.strip());
        return out;
    }

    /** Condition lines {@code after} adds to {@code before}; old ones are reported at publish. */
    public static List<String> newConditionLines(Path root, String before, String after) {
        Set<String> old = new java.util.HashSet<>(conditionLines(root, before));
        return conditionLines(root, after).stream().filter(l -> !old.contains(l)).toList();
    }

    /** Hand-written rule and glossary files by workspace path, in path order. */
    private static Map<String, String> knowledgeFiles(Path root) {
        Map<String, String> out = new TreeMap<>();
        for (String dir : List.of("knowledge/rules", "knowledge/glossary")) {
            Path d = root.resolve(dir);
            if (!Files.isDirectory(d, LinkOption.NOFOLLOW_LINKS)) continue;
            try (Stream<Path> files = Files.list(d)) {
                for (Path f : files.filter(x -> x.toString().endsWith(".md")).sorted().toList()) {
                    String path = dir + "/" + f.getFileName();
                    if (isKnowledgeFile(path))
                        out.put(path, Files.readString(f, StandardCharsets.UTF_8));
                }
            } catch (IOException e) {
                // A file that cannot be read is reported by the official validation.
            }
        }
        return out;
    }

    /** spec157: rule and glossary lines that spell out a row condition; they block publishing. */
    public static List<String> ruleConditions(Path root) {
        List<String> out = new ArrayList<>();
        for (Map.Entry<String, String> f : knowledgeFiles(root).entrySet())
            for (String line : conditionLines(root, f.getValue()))
                out.add(
                        f.getKey()
                                + " 写了取数条件：“"
                                + (line.length() > 80 ? line.substring(0, 80) + "…" : line)
                                + "”；取数条件只写口径清单，规则里只写口径名和说法");
        return out;
    }

    private static final Set<String> TOOL_WORDS =
            Set.of(
                    "query_cube",
                    "run_sql",
                    "get_instructions",
                    "describe_cube",
                    "recall_queries",
                    "dry_run",
                    "filters",
                    "dimensions",
                    "measures",
                    "time_dimension",
                    "caliber",
                    "caliber_system",
                    "caliber_rule",
                    "period");

    /**
     * spec157: names a rule or glossary file quotes that no caliber list or model has: a
     * backticked identifier (measure, Cube, dimension, column) or 口径「…」. A renamed or misspelt
     * name is shown as a hint, never blocking.
     */
    public static List<String> ruleReferences(Path root) {
        List<CaliberList> lists = compiledLists(root);
        if (lists.isEmpty()) return List.of();
        Set<String> known = new java.util.HashSet<>(TOOL_WORDS);
        Set<String> calibers = new java.util.HashSet<>();
        for (CaliberList l : lists) {
            known.add(l.model().toLowerCase(Locale.ROOT));
            known.add(l.cubeName().toLowerCase(Locale.ROOT));
            known.add(l.viewName().toLowerCase(Locale.ROOT));
            for (CaliberList.Measure m : l.scenario().measures()) {
                known.add(m.name().toLowerCase(Locale.ROOT));
                known.add(m.column().toLowerCase(Locale.ROOT));
            }
            for (CaliberList.Scope d : l.scenario().scope())
                known.add(d.name().toLowerCase(Locale.ROOT));
            conditionColumns(l).forEach(c -> known.add(c.toLowerCase(Locale.ROOT)));
            for (CaliberList.Caliber c : l.calibers()) {
                calibers.add(c.name());
                calibers.addAll(c.synonyms());
            }
        }
        for (DetailDeclaration d : DetailDeclaration.compiled(root).values()) {
            known.add(d.entry().toLowerCase(Locale.ROOT));
            d.columns().forEach(c -> known.add(c.toLowerCase(Locale.ROOT)));
        }
        Path models = root.resolve("models");
        if (Files.isDirectory(models, LinkOption.NOFOLLOW_LINKS))
            try (Stream<Path> dirs = Files.list(models)) {
                for (Path d : dirs.toList()) {
                    known.add(d.getFileName().toString().toLowerCase(Locale.ROOT));
                    ModelColumns cols = modelColumns(root, d.getFileName().toString());
                    if (cols != null) known.addAll(cols.types().keySet());
                }
            } catch (IOException e) {
                // Unreadable models only weaken the hint.
            }
        java.util.regex.Pattern quoted =
                java.util.regex.Pattern.compile("`([A-Za-z_][A-Za-z0-9_]*)`");
        java.util.regex.Pattern caliber = java.util.regex.Pattern.compile("口径「([^」]+)」");
        List<String> out = new ArrayList<>();
        for (Map.Entry<String, String> f : knowledgeFiles(root).entrySet()) {
            Set<String> missing = new java.util.LinkedHashSet<>();
            var m = quoted.matcher(f.getValue());
            while (m.find())
                if (!known.contains(m.group(1).toLowerCase(Locale.ROOT)))
                    missing.add("`" + m.group(1) + "`");
            var c = caliber.matcher(f.getValue());
            while (c.find())
                if (!calibers.contains(c.group(1))) missing.add("口径「" + c.group(1) + "」");
            if (!missing.isEmpty())
                out.add(f.getKey() + " 引用的 " + String.join("、", missing) + " 不在口径清单或模型中，可能已改名或写错");
        }
        return out;
    }

    /** Whether a workspace path is a file generated from a caliber list (never hand-edited). */
    public static boolean isGeneratedPath(Path root, String relative) {
        String lower = relative.replace('\\', '/').toLowerCase(Locale.ROOT);
        if (!lower.matches("(views|cubes)/[^/]+(/.*)?")) return false;
        String dir =
                relative.replace('\\', '/').split("/")[0]
                        + "/"
                        + relative.replace('\\', '/').split("/")[1];
        Path meta = root.resolve(dir).resolve("metadata.yml");
        try {
            return Files.isRegularFile(meta)
                    && isGenerated(Files.readString(meta, StandardCharsets.UTF_8));
        } catch (IOException e) {
            return false;
        }
    }

    static boolean isGenerated(String content) {
        try {
            Map<String, Object> parsed = CaliberList.map(READER.readValue(content, Object.class));
            Map<String, Object> props =
                    parsed == null ? null : CaliberList.map(parsed.get("properties"));
            return props != null && CaliberList.text(props.get(GENERATED_BY)) != null;
        } catch (IOException e) {
            return false;
        }
    }

    /**
     * The model a caliber list or detail declaration names when that model is gone from a
     * workspace that has models, i.e. its table was removed from the knowledge base; null
     * otherwise. Such a file is kept for when the table comes back, but generates nothing and is
     * not published.
     */
    public static String dormantModel(Path root, String yaml) {
        Path models = root.resolve("models");
        if (!Files.isDirectory(models, LinkOption.NOFOLLOW_LINKS)) return null;
        String model;
        try {
            Map<String, Object> parsed = CaliberList.map(READER.readValue(yaml, Object.class));
            model = parsed == null ? null : CaliberList.text(parsed.get("model"));
        } catch (IOException | RuntimeException e) {
            return null;
        }
        if (model == null || !model.matches("[A-Za-z0-9_]+")) return null;
        return Files.isDirectory(models.resolve(model), LinkOption.NOFOLLOW_LINKS) ? null : model;
    }

    static String dormantWarning(String path, String model) {
        return path + " 对应的表 " + model + " 已不在知识库中：这份文件保留在草稿里，但不生成查询视图和指标、不发布；把该表加回知识库后自动恢复";
    }

    /**
     * Removes, from a publish staging copy, the caliber lists and detail declarations whose table
     * left the knowledge base, together with the Views and Cubes they generated. Returns one
     * warning per removed file.
     */
    public static List<MdlIssue> dropDormant(Path root) {
        List<MdlIssue> issues = new ArrayList<>();
        Map<String, String> files = new TreeMap<>(lists(root));
        files.putAll(DetailDeclaration.declarations(root));
        try {
            for (Map.Entry<String, String> e : files.entrySet()) {
                String model = dormantModel(root, e.getValue());
                if (model == null) continue;
                for (String g : generatedFrom(root, e.getKey())) deleteGenerated(root, g);
                Files.deleteIfExists(root.resolve(e.getKey()));
                issues.add(new MdlIssue("warning", dormantWarning(e.getKey(), model), "calibers"));
            }
        } catch (IOException ex) {
            throw new DatasetException("整理已移出知识库的口径清单失败：" + ex.getMessage(), ex);
        }
        return issues;
    }

    /** Generated metadata files by workspace-relative path. */
    static Map<String, String> generated(Path root) {
        Map<String, String> out = new TreeMap<>();
        for (String kind : List.of("views", "cubes")) {
            Path dir = root.resolve(kind);
            if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) continue;
            try (Stream<Path> dirs = Files.list(dir)) {
                for (Path d : dirs.filter(Files::isDirectory).toList()) {
                    Path meta = d.resolve("metadata.yml");
                    if (!Files.isRegularFile(meta)) continue;
                    String content = Files.readString(meta, StandardCharsets.UTF_8);
                    if (isGenerated(content))
                        out.put(kind + "/" + d.getFileName() + "/metadata.yml", content);
                }
            } catch (IOException e) {
                throw new DatasetException("读取生成文件失败：" + e.getMessage(), e);
            }
        }
        return out;
    }

    private static List<String> generatedFrom(Path root, String listPath) {
        List<String> out = new ArrayList<>();
        generated(root)
                .forEach(
                        (path, content) -> {
                            if (listPath.equals(owner(content))) out.add(path);
                        });
        return out;
    }

    private static boolean generatedOwnerMissing(Path root, String content) {
        String owner = owner(content);
        return owner == null || !Files.isRegularFile(root.resolve(owner));
    }

    private static String owner(String content) {
        try {
            Map<String, Object> parsed = CaliberList.map(READER.readValue(content, Object.class));
            Map<String, Object> props =
                    parsed == null ? null : CaliberList.map(parsed.get("properties"));
            return props == null ? null : CaliberList.text(props.get(GENERATED_BY));
        } catch (IOException e) {
            return null;
        }
    }

    private static void deleteGenerated(Path root, String metadataPath) throws IOException {
        Path dir = root.resolve(metadataPath).getParent();
        try (Stream<Path> files = Files.list(dir)) {
            for (Path f : files.toList()) Files.deleteIfExists(f);
        }
        Files.deleteIfExists(dir);
    }

    // ------------------------------------------------------------------ helpers

    private static void requireColumn(
            ModelColumns columns, String column, String role, List<String> errors) {
        if (column != null && !columns.types().containsKey(column.toLowerCase(Locale.ROOT)))
            errors.add(role + " " + column + " 不在模型 " + columns.model() + " 中");
    }

    static String literal(String value) {
        return "'" + value.replace("'", "''") + "'";
    }

    /**
     * Identifiers are written bare: Wren 0.18 turns double-quoted names inside a view statement
     * into string literals for MySQL ({@code "a" = 'x'} became {@code 'a' = 'x'}, always false).
     * {@link CaliberList#IDENTIFIER} already limits names to letters, digits and underscores.
     */
    static String quote(String identifier) {
        if (!CaliberList.IDENTIFIER.matcher(identifier).matches())
            throw new DatasetException("口径清单中的名称不是合法标识符：" + identifier, 400);
        return identifier;
    }

    static String writeYaml(Map<String, Object> value) {
        return write(value);
    }

    static String periodTypeOf(CaliberList.Time t, ModelColumns columns) {
        return periodType(t, columns);
    }

    private static String write(Map<String, Object> value) {
        try {
            return WRITER.writeValueAsString(value);
        } catch (IOException e) {
            throw new DatasetException("生成口径文件失败：" + e.getMessage(), e);
        }
    }
}
