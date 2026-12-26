package io.agentscope.dataagent.dataset;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.sf.jsqlparser.JSQLParserException;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.util.TablesNamesFinder;

/**
 * spec178 (ADR0186): the values a table's text columns hold, for knowledge bases without caliber
 * lists. The platform reads them with the sample, a release ships them next to the models, and the
 * model reads them before it writes a condition. They are facts of what was read, never a
 * complete domain, and which value a word means stays the model's decision.
 *
 * @param period the one period read, as the time column stores it; null when rows were read
 *     without a period
 * @param time the period column of a statistics table, whose every period is a whole result; null
 *     for a table of single records
 */
public record ColumnValues(String period, CaliberList.Time time, List<Column> columns) {
    /** One text column: its values, or why they are not listed. */
    public record Column(String name, List<String> values, String note) {
        public Column {
            values = values == null ? List.of() : List.copyOf(values);
        }
    }

    public ColumnValues {
        columns = columns == null ? List.of() : List.copyOf(columns);
    }

    static final int MAX_VALUES = 200;
    static final int MAX_COLUMNS = 40;

    /** Longer values are texts, not names to filter by. */
    static final int MAX_LENGTH = 60;

    /** Rows read of a table without periods. */
    static final int MAX_ROWS = 100_000;

    /** Up to this many values are written with the table; more are searched. */
    static final int LISTED = 20;

    /** What the tables' values may take of the prompt. */
    static final int PROMPT_CHARS = 12_000;

    private static final int TIMEOUT_SECONDS = 60;
    private static final ObjectMapper JSON = new ObjectMapper();

    /** Columns naming one person, device or record: their values are not names to choose from. */
    private static final Pattern IDENTIFIER =
            Pattern.compile(
                    "(^|_)(id|ids|uid|uuid|guid|no|sn|code|phone|mobile|msisdn|tel|email|mail|imei|imsi|openid|idcard|address|addr|ip|url|token|remark|comment|content|desc|description)$");

    // ------------------------------------------------------------------ reading

    /**
     * The values of the text columns worth listing: of one period of a statistics table, else of
     * a bounded number of rows. A column that cannot be read says so; null when none can.
     */
    static ColumnValues read(
            Connection connection,
            String table,
            String quote,
            Map<String, String> types,
            DatasetSampling.Summary sample,
            CaliberList.Time time,
            LocalDate today)
            throws SQLException {
        Map<String, DatasetSampling.ColumnSample> sampled = new LinkedHashMap<>();
        sample.columns().forEach(c -> sampled.put(c.name().toLowerCase(Locale.ROOT), c));
        CaliberList.Time stat = statistics(sample, types, time) ? time : null;
        List<String> names = new ArrayList<>();
        types.forEach(
                (name, type) -> {
                    if (names.size() < MAX_COLUMNS
                            && TableMix.text(type)
                            && name.matches("[A-Za-z0-9_]{1,128}")
                            && (time == null || !name.equalsIgnoreCase(time.column()))
                            && listable(name, sampled.get(name.toLowerCase(Locale.ROOT)), sample))
                        names.add(name);
                });
        try (Statement st = connection.createStatement()) {
            st.setQueryTimeout(TIMEOUT_SECONDS);
            String from = table;
            String where = " WHERE ";
            String period = null;
            if (stat != null) {
                String filter = TableMix.period(st, table, quote, types, stat, List.of(), today);
                if (filter == null) return null;
                period = DatasetService.dayOf(filter);
                where = " WHERE " + filter + " AND ";
            }
            List<Column> out = new ArrayList<>();
            for (String name : names) {
                String col = quote + name + quote;
                if (stat == null)
                    from = "(SELECT " + col + " FROM " + table + " LIMIT " + MAX_ROWS + ") sampled";
                out.add(column(st, name, col, from, where));
            }
            return new ColumnValues(period, stat, out.stream().filter(c -> c != null).toList());
        }
    }

    /** One column; null when it holds nothing to list. */
    private static Column column(Statement st, String name, String col, String from, String where) {
        Set<String> values = new LinkedHashSet<>();
        try (ResultSet rs =
                st.executeQuery(
                        "SELECT DISTINCT "
                                + col
                                + " FROM "
                                + from
                                + where
                                + col
                                + " IS NOT NULL LIMIT "
                                + (MAX_VALUES + 1))) {
            while (rs.next()) {
                String v = rs.getString(1);
                if (v == null || v.isBlank()) continue;
                if (v.length() > MAX_LENGTH) return null;
                values.add(v);
            }
        } catch (SQLException | RuntimeException e) {
            return new Column(name, List.of(), "读取失败或超时，取值未知");
        }
        if (values.isEmpty()) return null;
        if (values.size() > MAX_VALUES)
            return new Column(name, List.of(), "取值超过 " + MAX_VALUES + " 个，未逐个列出");
        return new Column(name, values.stream().sorted().toList(), null);
    }

    private static boolean listable(
            String name, DatasetSampling.ColumnSample c, DatasetSampling.Summary sample) {
        String n = name.toLowerCase(Locale.ROOT);
        return !IDENTIFIER.matcher(n).find()
                && !unique(c, sample)
                && (c == null || c.values().stream().noneMatch(v -> v.length() > MAX_LENGTH));
    }

    /** Whether nearly every sampled row has its own value. */
    private static boolean unique(DatasetSampling.ColumnSample c, DatasetSampling.Summary sample) {
        int rows = sample.sampledRows() - (c == null ? 0 : c.nullCount());
        return c != null && rows >= 50 && c.observedDistinct() >= rows * 0.8;
    }

    /**
     * Whether every period of the table is a finished result: it is dated by day or month, not by
     * the moment something happened, and no column names single records.
     */
    static boolean statistics(
            DatasetSampling.Summary sample, Map<String, String> types, CaliberList.Time time) {
        if (time == null) return false;
        for (Map.Entry<String, String> e : types.entrySet())
            if (e.getKey().equalsIgnoreCase(time.column())
                    && e.getValue() != null
                    && e.getValue().toUpperCase(Locale.ROOT).matches(".*(DATETIME|TIMESTAMP).*"))
                return false;
        return sample.columns().stream()
                .filter(c -> !c.name().equalsIgnoreCase(time.column()))
                .noneMatch(
                        c ->
                                IDENTIFIER.matcher(c.name().toLowerCase(Locale.ROOT)).find()
                                        && unique(c, sample));
    }

    // ------------------------------------------------------------------ published snapshot

    private static final String PREFIX = "values.";

    /** The values without the columns the model leaves out. */
    ColumnValues only(Set<String> modelColumns) {
        return new ColumnValues(
                period,
                time != null && contains(modelColumns, time.column()) ? time : null,
                columns.stream().filter(c -> contains(modelColumns, c.name())).toList());
    }

    static void store(Path target, String model, ColumnValues values) {
        if (!model.matches("[^/\\\\:*?\"<>|]{1,200}") || model.startsWith(".")) return;
        try {
            Path dir = target.resolve(RowCatalogs.DIRECTORY);
            Files.createDirectories(dir);
            JSON.writeValue(dir.resolve(PREFIX + model + ".json").toFile(), values);
        } catch (IOException e) {
            throw new DatasetException("写入维度取值失败：" + e.getMessage(), e);
        }
    }

    /** The shipped values by model name; empty before the first release that has any. */
    public static Map<String, ColumnValues> load(Path published) {
        Map<String, ColumnValues> out = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        Path dir = published == null ? null : published.resolve(RowCatalogs.DIRECTORY);
        if (dir == null || !Files.isDirectory(dir)) return out;
        try (var files = Files.newDirectoryStream(dir, PREFIX + "*.json")) {
            for (Path f : files) {
                String name = f.getFileName().toString();
                out.put(
                        name.substring(PREFIX.length(), name.length() - ".json".length()),
                        JSON.readValue(f.toFile(), ColumnValues.class));
            }
        } catch (IOException e) {
            throw new DatasetException("读取维度取值失败：" + e.getMessage(), e);
        }
        return out;
    }

    // ------------------------------------------------------------------ for the model

    /**
     * What the prompt says of each table: its values and, for a statistics table, the period a
     * question without a date reads. {@code dated}: tables whose missing date is asked for.
     */
    public static String describe(Path published, LocalDate today, Set<String> dated) {
        Map<String, ColumnValues> all = load(published);
        if (all.isEmpty()) return "";
        StringBuilder out =
                new StringBuilder(
                        """

                        # 各表的维度取值与默认日期

                        下面是平台读到的实际取值，写条件时照抄原值。用户的词与原值字面不同、意思相同（全称与简称、错字、口语叫法）时，由你判断对应哪个原值，并在回答中写明；可能是几个之一且会影响结果时先问。没列全的列用 find_names 查。取值只来自读取的那一期或部分数据，没列出的值不代表不存在：用户明确说了某个值时，仍按原话查一次。
                        """);
        boolean large = ModelDirectory.describe(published) != null;
        if (large) out.append("这里只写有默认日期的表，各列取值见 describe_model 的返回。\n");
        StringBuilder values = new StringBuilder();
        for (Map.Entry<String, ColumnValues> e : all.entrySet()) {
            ColumnValues v = e.getValue();
            boolean defaulted = v.time() != null && !contains(dated, e.getKey());
            if (large && !defaulted) continue;
            values.append("\n## ").append(e.getKey());
            if (v.period() != null) values.append("（取值读自 ").append(v.period()).append('）');
            values.append('\n');
            if (defaulted) values.append(v.defaultPeriod(today));
            else if (!contains(dated, e.getKey())) values.append(NO_DEFAULT);
            if (!large) v.columns(values, PROMPT_CHARS);
        }
        return out.append(values).toString();
    }

    /** What {@code describe_model} adds in a large knowledge base; empty when nothing shipped. */
    public static String describeTable(
            Path published, String table, LocalDate today, Set<String> dated) {
        ColumnValues v = table == null ? null : load(published).get(table.strip());
        if (v == null || ModelDirectory.describe(published) == null) return "";
        StringBuilder out = new StringBuilder("\n\n**实际取值（平台");
        out.append(v.period() == null ? "" : "，读自 " + v.period()).append("）：**\n");
        if (!contains(dated, table.strip()))
            out.append(v.time() == null ? NO_DEFAULT : v.defaultPeriod(today));
        v.columns(out, PROMPT_CHARS);
        return out.toString();
    }

    private static final String NO_DEFAULT = "- 没有默认日期：用户没说日期时不加日期条件。\n";

    private static boolean contains(Set<String> names, String name) {
        return names.stream().anyMatch(name::equalsIgnoreCase);
    }

    private String defaultPeriod(LocalDate today) {
        return "- 统计表，每一期都是完整结果，不能把几期加在一起。时间列 "
                + time.column()
                + (DefaultPeriods.monthly(time.grain()) ? "（月）" : "（日）")
                + "；用户没说日期时写 "
                + time.column()
                + " = '"
                + DefaultPeriods.expected(time, today)
                + "'\n";
    }

    private void columns(StringBuilder out, int limit) {
        for (Column c : columns) {
            out.append("- ").append(c.name()).append("：");
            if (c.note() != null) out.append(c.note());
            else if (c.values().size() <= LISTED && out.length() < limit)
                out.append(String.join("、", c.values().stream().map(ColumnValues::line).toList()));
            else out.append("共 ").append(c.values().size()).append(" 个取值，用 find_names 查");
            out.append('\n');
        }
    }

    private static String line(String value) {
        return value.replaceAll("\\s+", " ");
    }

    /** What {@code find_names} returns for a table, or null when it has no shipped values. */
    public static String find(Path published, String table, List<String> words) {
        ColumnValues v = table == null ? null : load(published).get(table.strip());
        return v == null ? null : CaliberContext.found(v.pool(null), words);
    }

    /** Each value with the columns holding it; only {@code column}'s when it is given. */
    private Map<String, String> pool(String column) {
        Map<String, String> out = new LinkedHashMap<>();
        for (Column c : columns)
            if (column == null || c.name().equalsIgnoreCase(column))
                for (String value : c.values()) out.merge(value, c.name(), (a, b) -> a + "、" + b);
        return out;
    }

    /** The shipped tables the SQL reads, by the name it writes. */
    private static Map<String, ColumnValues> read(Path published, String sql) {
        Map<String, ColumnValues> all = load(published);
        Map<String, ColumnValues> out = new LinkedHashMap<>();
        if (all.isEmpty() || sql == null) return out;
        try {
            for (Object found : new TablesNamesFinder().getTables(CCJSqlParserUtil.parse(sql))) {
                String name = String.valueOf(found);
                ColumnValues v = all.get(DetailQueryGate.bare(name));
                if (v != null) out.put(name, v);
            }
        } catch (JSQLParserException | RuntimeException e) {
            return Map.of();
        }
        return out;
    }

    /**
     * Refuses a query on a statistics table that never mentions its period: it would add whole
     * results of several periods. Null when the query stands or cannot be parsed.
     */
    public static String check(Path published, String sql, LocalDate today, Set<String> dated) {
        for (Map.Entry<String, ColumnValues> e : read(published, sql).entrySet()) {
            CaliberList.Time time = e.getValue().time();
            String table = DetailQueryGate.bare(e.getKey());
            if (time == null
                    || dated.stream().anyMatch(table::equalsIgnoreCase)
                    || DetailQueryGate.mentions(CaliberQueryGate.stripLiterals(sql), time.column()))
                continue;
            return "「"
                    + table
                    + "」是统计表，每一期都是完整结果，不写时间会把各期加在一起。用户没说日期时写 "
                    + time.column()
                    + " = '"
                    + DefaultPeriods.expected(time, today)
                    + "'；用户要看走势时按 "
                    + time.column()
                    + " 分组，并限定起止。";
        }
        return null;
    }

    /** The point queries finding the newest period of the one statistics table the SQL reads. */
    public static List<DetailQueryGate.Probe> latestProbes(
            Path published, String sql, LocalDate today) {
        List<Map.Entry<String, ColumnValues>> used =
                read(published, sql).entrySet().stream()
                        .filter(e -> e.getValue().time() != null)
                        .toList();
        if (used.size() != 1) return List.of();
        CaliberList.Time time = used.get(0).getValue().time();
        List<DetailQueryGate.Probe> out =
                new ArrayList<>(DetailQueryGate.probes(used.get(0).getKey(), time, today));
        // History that stopped earlier: the period the values were read from.
        String sampled = used.get(0).getValue().period();
        if (sampled != null && out.stream().noneMatch(p -> p.period().equals(sampled)))
            out.add(DetailQueryGate.probe(used.get(0).getKey(), time.column(), sampled));
        return out;
    }

    private static final Pattern CONDITION =
            Pattern.compile(
                    "([\\p{L}\\p{N}_.\"`]+)\\s*(?:=|(?i:like)|(?i:in)\\s*\\()\\s*('(?:[^']|'')*'(?:\\s*,\\s*'(?:[^']|'')*')*)");
    private static final Pattern LITERAL = Pattern.compile("'((?:[^']|'')*)'");

    /**
     * For a query that found nothing: the written values the read columns do not hold, with the
     * near ones they do. Null when every written value is known.
     */
    public static String nearValues(Path published, String sql) {
        List<String> out = new ArrayList<>();
        for (ColumnValues v : read(published, sql).values()) {
            Matcher m = CONDITION.matcher(sql);
            while (m.find()) {
                String column = m.group(1).replaceAll("[\"`]", "");
                column = column.substring(column.lastIndexOf('.') + 1);
                Map<String, String> pool = v.pool(column);
                if (pool.isEmpty()) continue;
                Matcher literal = LITERAL.matcher(m.group(2));
                while (literal.find()) {
                    String written = literal.group(1).replace("''", "'").replace("%", "");
                    if (written.isBlank() || pool.containsKey(written)) continue;
                    List<String> near =
                            CaliberContext.search(pool, written).stream()
                                    .map(CaliberContext.Found::name)
                                    .toList();
                    out.add(
                            "「"
                                    + written
                                    + "」不在 "
                                    + column
                                    + " 已读到的取值里"
                                    + (near.isEmpty()
                                            ? pool.size() <= LISTED
                                                    ? "，这一列有：" + String.join("、", pool.keySet())
                                                    : "，可用 find_names 查"
                                            : "，相近的有：" + String.join("、", near)));
                }
            }
        }
        return out.isEmpty()
                ? null
                : String.join("；", new LinkedHashSet<>(out))
                        + "。是否同一个意思由你判断，对应得上就用原值重查一次并在回答中写明，对应不上就如实说没有。";
    }

    @JsonIgnore
    boolean isEmpty() {
        return time == null && columns.isEmpty();
    }
}
