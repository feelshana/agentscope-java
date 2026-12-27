package io.agentscope.dataagent.dataset;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * spec160 (ADR0161): a detail table of a caliber knowledge base. People declare a table as a
 * detail table (document line "明细表：`表名`"); its declaration {@code details/<name>.yml} holds
 * the hard constraints copied from the document: fixed conditions, default scope, grain,
 * non-additive columns and the time column. The platform compiles it into a generated View (the
 * query entry, {@code run_sql} only reads it) whose statement writes the fixed conditions in, so
 * no query can skip them. Pure parsing and rendering; callers hold the workspace lock.
 */
public record DetailDeclaration(
        String model,
        String entry,
        String subject,
        String description,
        Map<String, String> fixed,
        List<String> columns,
        Time time,
        List<String> grain,
        List<Scope> scope,
        List<String> nonAdditive,
        List<Route> routes) {

    public static final String DIRECTORY = "details";

    /** The one review item of a declaration on the caliber page. */
    public static final String ITEM = "明细声明";

    /** Row limit of the verification question; the plan reads no rows. */
    static final int SAMPLE_LIMIT = 20;

    private static final Pattern ASCII_IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z0-9_]{0,63}");
    private static final Pattern PATH = Pattern.compile("details/[a-z0-9_-]{1,64}\\.yml");
    private static final Set<String> ROOT_KEYS =
            Set.of(
                    "model",
                    "entry",
                    "subject",
                    "description",
                    "fixed",
                    "columns",
                    "time",
                    "grain",
                    "scope",
                    "non_additive",
                    "routes");
    private static final Set<String> FORMATS = Set.of("date", "yyyymmdd", "yyyymm");
    private static final ObjectMapper YAML = new ObjectMapper(new YAMLFactory());

    /** {@code format}: date (a DATE column), yyyymmdd or yyyymm (text periods). */
    public record Time(String column, String format, int latestLagDays) {}

    /** A column every query must filter on or group by; {@code defaultValue} when unnamed. */
    public record Scope(String column, String defaultValue) {}

    /** Wordings that send a question to this table, and a note shown beside them. */
    public record Route(List<String> ask, String note) {}

    public record Parsed(DetailDeclaration declaration, List<String> errors) {
        public boolean ok() {
            return declaration != null && errors.isEmpty();
        }
    }

    /** The generated entry View, or why the declaration does not compile against its model. */
    public record Compiled(
            DetailDeclaration declaration, String viewPath, String view, List<String> errors) {
        public boolean ok() {
            return errors.isEmpty();
        }
    }

    public static boolean isPath(String relative) {
        return relative != null && PATH.matcher(relative.replace('\\', '/')).matches();
    }

    // ------------------------------------------------------------------ parsing

    public static Parsed parse(String fileName, String yaml) {
        List<String> errors = new ArrayList<>();
        Map<String, Object> root;
        try {
            root = CaliberList.map(YAML.readValue(yaml == null ? "" : yaml, Object.class));
        } catch (IOException e) {
            String m = e.getMessage() == null ? "" : e.getMessage();
            int nl = m.indexOf('\n');
            return new Parsed(
                    null, List.of(fileName + " 不是合法的 YAML：" + (nl < 0 ? m : m.substring(0, nl))));
        }
        if (root == null) return new Parsed(null, List.of(fileName + " 必须是一个 YAML 对象"));
        for (String key : root.keySet())
            if (!ROOT_KEYS.contains(key))
                errors.add(
                        "明细声明顶层不认识 "
                                + key
                                + "，只能写 "
                                + String.join("、", new java.util.TreeSet<>(ROOT_KEYS)));

        String model = CaliberList.text(root.get("model"));
        if (model == null || !CaliberList.IDENTIFIER.matcher(model).matches())
            errors.add("model 必须写成对应的模型名");
        String entry = CaliberList.text(root.get("entry"));
        if (entry == null && model != null && ASCII_IDENTIFIER.matcher(model + "_detail").matches())
            entry = model + "_detail";
        if (entry == null || !ASCII_IDENTIFIER.matcher(entry).matches())
            errors.add("entry（查询入口名）只能用字母、数字和下划线；模型名含中文时请另写 entry");
        else if (entry.equalsIgnoreCase(model)) errors.add("entry 不能与模型同名");
        String subject = CaliberList.text(root.get("subject"));
        if (subject == null) errors.add("subject 必须写这张表的业务主题，例如“内容播放”");

        Map<String, String> fixed = new LinkedHashMap<>();
        Object fixedValue = root.get("fixed");
        if (fixedValue != null && CaliberList.map(fixedValue) == null)
            errors.add("fixed 必须写成“列名: 取值”");
        Map<String, Object> fixedMap = CaliberList.map(fixedValue);
        if (fixedMap != null)
            fixedMap.forEach(
                    (k, v) -> {
                        String value = CaliberList.text(v);
                        if (!CaliberList.IDENTIFIER.matcher(k).matches()
                                || value == null
                                || v instanceof List<?>
                                || v instanceof Map<?, ?>)
                            errors.add("fixed 的 " + k + " 必须是一个列名对应一个取值");
                        else fixed.put(k, value);
                    });

        List<String> columns = identifiers(root.get("columns"), "columns", errors);
        if (columns.isEmpty()) errors.add("columns 必须列出入口提供的列");
        Set<String> columnSet = lower(columns);

        Time time = null;
        Map<String, Object> timeMap = CaliberList.map(root.get("time"));
        if (timeMap == null) errors.add("time 必须写时间列：column、format（date、yyyymmdd 或 yyyymm）");
        else {
            String column = CaliberList.text(timeMap.get("column"));
            String format = CaliberList.text(timeMap.get("format"));
            int lag = 0;
            Object lagValue = timeMap.get("latest_lag_days");
            if (lagValue != null) {
                try {
                    lag = Integer.parseInt(String.valueOf(lagValue).strip());
                } catch (NumberFormatException e) {
                    lag = -1;
                }
                if (lag < 0 || lag > 31) errors.add("time.latest_lag_days 必须是 0 到 31 的整数");
            }
            if (column == null || !columnSet.contains(column.toLowerCase(Locale.ROOT)))
                errors.add("time.column 必须是 columns 中的列");
            if (format == null || !FORMATS.contains(format))
                errors.add("time.format 只能是 date、yyyymmdd 或 yyyymm");
            time = new Time(column, format, Math.max(lag, 0));
        }

        List<String> grain = identifiers(root.get("grain"), "grain", errors);
        if (grain.isEmpty()) errors.add("grain 必须写一行的唯一粒度（列名）");
        subset(grain, columnSet, "grain", errors);

        List<Scope> scope = new ArrayList<>();
        if (root.get("scope") != null && !(root.get("scope") instanceof List<?>))
            errors.add("scope 必须是列表");
        if (root.get("scope") instanceof List<?> items)
            for (Object item : items) {
                Map<String, Object> m = CaliberList.map(item);
                String column = m == null ? null : CaliberList.text(m.get("column"));
                if (column == null || !columnSet.contains(column.toLowerCase(Locale.ROOT))) {
                    errors.add("scope 的每一项必须写 columns 中的 column");
                    continue;
                }
                scope.add(new Scope(column, CaliberList.text(m.get("default"))));
            }

        List<String> nonAdditive = identifiers(root.get("non_additive"), "non_additive", errors);
        subset(nonAdditive, columnSet, "non_additive", errors);

        List<Route> routes = new ArrayList<>();
        if (root.get("routes") instanceof List<?> items)
            for (Object item : items) {
                Map<String, Object> m = CaliberList.map(item);
                List<String> ask = m == null ? List.of() : CaliberList.texts(m.get("ask"));
                if (ask.isEmpty()) {
                    errors.add("routes 的每一项必须写 ask（用户问法）");
                    continue;
                }
                routes.add(new Route(ask, CaliberList.text(m.get("note"))));
            }
        else if (root.get("routes") != null) errors.add("routes 必须是列表");

        for (String column : fixed.keySet())
            if (columnSet.contains(column.toLowerCase(Locale.ROOT)))
                errors.add("固定条件列 " + column + " 不要再列进 columns：入口只按固定取值读它");

        if (model == null || entry == null || subject == null || time == null)
            return new Parsed(null, List.copyOf(errors));
        return new Parsed(
                new DetailDeclaration(
                        model,
                        entry,
                        subject,
                        CaliberList.text(root.get("description")),
                        java.util.Collections.unmodifiableMap(fixed),
                        List.copyOf(columns),
                        time,
                        List.copyOf(grain),
                        List.copyOf(scope),
                        List.copyOf(nonAdditive),
                        List.copyOf(routes)),
                List.copyOf(errors));
    }

    private static List<String> identifiers(Object value, String field, List<String> errors) {
        if (value != null && !(value instanceof List<?>)) {
            errors.add(field + " 必须是列名列表");
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (String name : CaliberList.texts(value)) {
            if (!CaliberList.IDENTIFIER.matcher(name).matches())
                errors.add(field + " 中的 " + name + " 不是列名");
            else if (out.stream().noneMatch(name::equalsIgnoreCase)) out.add(name);
        }
        return out;
    }

    private static void subset(
            List<String> names, Set<String> columns, String field, List<String> errors) {
        for (String name : names)
            if (!columns.contains(name.toLowerCase(Locale.ROOT)))
                errors.add(field + " 中的 " + name + " 不在 columns 中");
    }

    private static Set<String> lower(List<String> names) {
        Set<String> out = new LinkedHashSet<>();
        for (String n : names) out.add(n.toLowerCase(Locale.ROOT));
        return out;
    }

    // ------------------------------------------------------------------ compilation

    public String viewPath() {
        return "views/" + entry + "/metadata.yml";
    }

    public static Compiled compile(Path root, String path, String yaml) {
        Parsed parsed = parse(path, yaml);
        if (!parsed.ok()) return new Compiled(parsed.declaration(), null, null, parsed.errors());
        return compile(
                parsed.declaration(),
                path,
                CaliberCompiler.modelColumns(root, parsed.declaration().model()));
    }

    public static Compiled compile(
            DetailDeclaration d, String path, CaliberCompiler.ModelColumns columns) {
        List<String> errors = new ArrayList<>();
        if (columns == null) {
            errors.add("模型 " + d.model() + " 不存在，请先完成该表的基础建模");
            return new Compiled(d, null, null, errors);
        }
        for (String c : d.columns())
            if (!columns.types().containsKey(c.toLowerCase(Locale.ROOT)))
                errors.add("列 " + c + " 不在模型 " + d.model() + " 中");
        for (String c : d.fixed().keySet())
            if (!columns.types().containsKey(c.toLowerCase(Locale.ROOT)))
                errors.add("固定条件列 " + c + " 不在模型 " + d.model() + " 中");
        if (!errors.isEmpty()) return new Compiled(d, null, null, List.copyOf(errors));
        return new Compiled(d, d.viewPath(), CaliberCompiler.writeYaml(view(d, path)), List.of());
    }

    private static Map<String, Object> view(DetailDeclaration d, String path) {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("displayName", d.subject() + "明细");
        props.put(
                "description",
                "由明细声明 "
                        + path
                        + " 生成的查询入口：已写死固定条件，一行是 "
                        + String.join(" × ", d.grain())
                        + "。"
                        + (d.description() == null ? "" : d.description()));
        props.put(CaliberCompiler.GENERATED_BY, path);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("name", d.entry());
        out.put("statement", statement(d) + "\n");
        out.put("properties", props);
        return out;
    }

    /** The entry's SELECT over the model: the declared columns, the fixed conditions written in. */
    public static String statement(DetailDeclaration d) {
        StringBuilder sql = new StringBuilder("SELECT ");
        sql.append(String.join(", ", d.columns().stream().map(CaliberCompiler::quote).toList()));
        sql.append("\nFROM ").append(CaliberCompiler.quote(d.model()));
        List<String> where = new ArrayList<>();
        d.fixed()
                .forEach(
                        (k, v) ->
                                where.add(
                                        CaliberCompiler.quote(k)
                                                + " = "
                                                + CaliberCompiler.literal(v)));
        if (!where.isEmpty()) sql.append("\nWHERE ").append(String.join("\n  AND ", where));
        return sql.toString();
    }

    /** A daily table's lag: the one the document states, else the platform's (spec181). */
    private static int lag(Time t) {
        return t.latestLagDays() == 0 ? DefaultPeriods.DAY_LAG : t.latestLagDays();
    }

    /** What the default date of a table is called. */
    static String latestText(Time t) {
        if ("yyyymm".equals(t.format())) return "上月";
        return lag(t) == DefaultPeriods.DAY_LAG ? "前日" : lag(t) + " 天前";
    }

    /** The date a question without one means, in the column's format. */
    public static String latest(Time t, LocalDate today) {
        LocalDate day =
                "yyyymm".equals(t.format())
                        ? DefaultPeriods.expected("month", today)
                        : today.minusDays(lag(t));
        return switch (t.format()) {
            case "yyyymmdd" -> day.format(DateTimeFormatter.BASIC_ISO_DATE);
            case "yyyymm" -> day.format(DateTimeFormatter.ofPattern("yyyyMM"));
            default -> day.toString();
        };
    }

    /** spec160: the verification question, planned and EXPLAINed on the draft, never run. */
    public static String sampleQuestion(DetailDeclaration d, LocalDate today) {
        List<String> parts = new ArrayList<>();
        for (Scope s : d.scope()) if (s.defaultValue() != null) parts.add(s.defaultValue());
        return d.subject()
                + "："
                + (parts.isEmpty() ? "" : String.join("、", parts) + "，")
                + latest(d.time(), today)
                + " 的明细（前 "
                + SAMPLE_LIMIT
                + " 行）";
    }

    public static String sampleSql(DetailDeclaration d, LocalDate today) {
        List<String> where = new ArrayList<>();
        for (Scope s : d.scope())
            if (s.defaultValue() != null)
                where.add(
                        CaliberCompiler.quote(s.column())
                                + " = "
                                + CaliberCompiler.literal(s.defaultValue()));
        where.add(
                CaliberCompiler.quote(d.time().column())
                        + " = "
                        + CaliberCompiler.literal(latest(d.time(), today)));
        return "SELECT "
                + String.join(", ", d.columns())
                + " FROM "
                + d.entry()
                + " WHERE "
                + String.join(" AND ", where)
                + " LIMIT "
                + SAMPLE_LIMIT;
    }

    /** What the review page shows as the declaration's conditions, in one line. */
    public static String summary(DetailDeclaration d) {
        List<String> out = new ArrayList<>();
        out.add("一行：" + String.join(" × ", d.grain()));
        for (Scope s : d.scope())
            out.add(
                    "必须筛选或分组 "
                            + s.column()
                            + (s.defaultValue() == null ? "" : "（没说时取 " + s.defaultValue() + "）"));
        if (!d.nonAdditive().isEmpty()) out.add("不可相加：" + String.join("、", d.nonAdditive()));
        out.add(
                "时间列 "
                        + d.time().column()
                        + "（"
                        + d.time().format()
                        + "），没说日期时取 "
                        + latestText(d.time()));
        return String.join("；", out);
    }

    // ------------------------------------------------------------------ workspace

    /** Declarations under {@code details/}, keyed by workspace-relative path. */
    public static Map<String, String> declarations(Path root) {
        Map<String, String> out = new TreeMap<>();
        Path dir = root.resolve(DIRECTORY);
        if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) return out;
        try (Stream<Path> files = Files.list(dir)) {
            for (Path f : files.filter(p -> p.getFileName().toString().endsWith(".yml")).toList())
                out.put(
                        DIRECTORY + "/" + f.getFileName(),
                        Files.readString(f, StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new DatasetException("读取明细声明失败：" + e.getMessage(), e);
        }
        return out;
    }

    /** Declarations that compile against their model, by path. */
    public static Map<String, DetailDeclaration> compiled(Path root) {
        Map<String, DetailDeclaration> out = new TreeMap<>();
        for (Map.Entry<String, String> e : declarations(root).entrySet()) {
            Compiled c = compile(root, e.getKey(), e.getValue());
            if (c.ok()) out.put(e.getKey(), c.declaration());
        }
        return out;
    }

    /** Lower-cased models some parsable declaration names. */
    public static Set<String> declaredModels(Path root) {
        Set<String> out = new LinkedHashSet<>();
        for (Map.Entry<String, String> e : declarations(root).entrySet()) {
            Parsed p = parse(e.getKey(), e.getValue());
            if (p.declaration() != null) out.add(p.declaration().model().toLowerCase(Locale.ROOT));
        }
        return out;
    }

    // ------------------------------------------------------------------ review

    /** A declaration's content hash: any change voids its review and verification. */
    public static String hash(String yaml) {
        return CaliberSources.sha(yaml == null ? "" : yaml);
    }

    public static String status(CaliberReviews.ListReview review, String yaml) {
        String hash = hash(yaml);
        CaliberReviews.RowReview r = review == null ? null : review.rows().get(ITEM);
        if (r == null || !hash.equals(r.reviewedHash())) return CaliberReviews.REVIEW_PENDING;
        if (hash.equals(r.verifiedHash())) return CaliberReviews.PASSED;
        if (hash.equals(r.problemHash())) return CaliberReviews.PROBLEM;
        return CaliberReviews.VERIFY_PENDING;
    }
}
