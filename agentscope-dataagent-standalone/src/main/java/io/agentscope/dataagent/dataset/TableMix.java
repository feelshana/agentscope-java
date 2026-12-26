package io.agentscope.dataagent.dataset;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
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
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * spec173: whether a table holds summary rows next to detail rows, read from its data. A column is
 * mixed when one period holds both a summary value (全部, 全国) and another value; a table with a
 * mixed column is answered from its value combinations, never as an object statistics table.
 *
 * @param period the period read, as the time column stores it; null when the whole table was read
 */
public record TableMix(String status, String period, List<Column> columns) {
    public static final String MIXED = "MIXED";
    public static final String PLAIN = "PLAIN";

    /** Not read: sampling is off, the read failed or the table has no rows. Never means PLAIN. */
    public static final String UNKNOWN = "UNKNOWN";

    /** A mixed column and the summary values it holds. */
    public record Column(String column, List<String> totals) {}

    /**
     * Whole values that mean "not split by this column". Matched as the entire value, so a name
     * containing one of them (大屏3D用户规模(总计)) stays an ordinary value.
     */
    static final List<String> TOTALS = List.of("全部", "整体", "总体", "全国", "剔重汇总", "汇总", "合计", "总计");

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String KEPT_FILE = ".platform/table-mix-kept.json";
    private static final int TIMEOUT_SECONDS = 60;
    private static final Pattern MONTH = Pattern.compile("20\\d{2}(0[1-9]|1[0-2])");
    private static final Pattern TIME_NAME =
            Pattern.compile("(period|date|day|month|dt|stat|time|账期|日期|月份)");
    private static final Pattern RECORD_TIME =
            Pattern.compile(
                    "^(modify|modified|update|updated|create|created|insert|load|etl|gmt).*");

    public TableMix {
        columns = columns == null ? List.of() : List.copyOf(columns);
    }

    public static TableMix unknown() {
        return new TableMix(UNKNOWN, null, List.of());
    }

    @JsonIgnore
    public boolean isMixed() {
        return MIXED.equals(status);
    }

    /** Every summary value found, for the table's {@code lookup.totals}. */
    List<String> totals() {
        Set<String> out = new LinkedHashSet<>();
        columns.forEach(c -> out.addAll(c.totals()));
        return List.copyOf(out);
    }

    /** The same finding without the columns a declaration fixes to one value. */
    public TableMix without(Set<String> fixed) {
        List<Column> left =
                columns.stream()
                        .filter(c -> fixed.stream().noneMatch(c.column()::equalsIgnoreCase))
                        .toList();
        return isMixed() && left.isEmpty() ? new TableMix(PLAIN, period, left) : withColumns(left);
    }

    private TableMix withColumns(List<Column> next) {
        return new TableMix(status, period, next);
    }

    /** 列（汇总值）, for messages. */
    public String describe() {
        return String.join(
                "、",
                columns.stream()
                        .map(c -> c.column() + "（汇总值“" + String.join("”“", c.totals()) + "”）")
                        .toList());
    }

    // ------------------------------------------------------------------ reading

    static boolean text(String type) {
        return type != null && type.toUpperCase(Locale.ROOT).matches(".*(CHAR|TEXT|STRING).*");
    }

    static boolean number(String type) {
        return type != null
                && type.toUpperCase(Locale.ROOT)
                        .matches(".*(INT|DECIMAL|NUMERIC|NUMBER|DOUBLE|FLOAT|REAL).*");
    }

    /** The column rows are dated by, from sampled values; null when none is recognised. */
    static CaliberList.Time timeOf(DatasetSampling.Summary sample, Map<String, String> types) {
        if (sample == null || sample.columns() == null) return null;
        CaliberList.Time other = null;
        for (DatasetSampling.ColumnSample c : sample.columns()) {
            String name = c.name().toLowerCase(Locale.ROOT);
            if (RECORD_TIME.matcher(name).matches()) continue;
            CaliberList.Time time = null;
            List<String> values =
                    c.values() == null
                            ? List.of()
                            : c.values().stream().filter(v -> v != null && !v.isBlank()).toList();
            if (!values.isEmpty()
                    && values.stream().allMatch(v -> MONTH.matcher(v.strip()).matches()))
                time = new CaliberList.Time(c.name(), "month", "yyyymm");
            else if ("uuuuMMdd".equals(c.dateFormat()))
                time = new CaliberList.Time(c.name(), "day", "yyyymmdd");
            else if ("NATIVE".equals(c.dateFormat()) || "uuuu-MM-dd".equals(c.dateFormat()))
                time = new CaliberList.Time(c.name(), "day", "date");
            if (time == null) continue;
            if (TIME_NAME.matcher(name).find()) return time;
            // An ordinary number may look like a month; only a text column counts without a name.
            if (other == null && !number(types.get(name))) other = time;
        }
        return other;
    }

    /**
     * Reads one period: the newest of {@code periods} that has rows, else the newest the table
     * holds. One scan flags every text column; only flagged columns are read again for their
     * summary values. Null when the table cannot be read or holds no rows.
     */
    static TableMix read(
            Connection connection,
            String table,
            String quote,
            Map<String, String> types,
            CaliberList.Time time,
            Map<String, String> fixed,
            LocalDate today)
            throws SQLException {
        List<String> columns = new ArrayList<>();
        types.forEach(
                (c, type) -> {
                    if (text(type)
                            && c.matches("[A-Za-z0-9_]{1,128}")
                            && (time == null || !c.equalsIgnoreCase(time.column()))
                            && fixed.keySet().stream().noneMatch(c::equalsIgnoreCase))
                        columns.add(c);
                });
        List<String> where = new ArrayList<>();
        for (Map.Entry<String, String> f : fixed.entrySet()) {
            if (!f.getKey().matches("[A-Za-z0-9_]{1,128}")) return null;
            where.add(quote + f.getKey() + quote + " = " + literal(f.getValue()));
        }
        try (Statement st = connection.createStatement()) {
            st.setQueryTimeout(TIMEOUT_SECONDS);
            String period = null;
            if (time != null) {
                String filter = period(st, table, quote, types, time, where, today);
                if (filter == null) return null;
                where.add(filter);
                period = DatasetService.dayOf(filter);
            }
            String from =
                    " FROM "
                            + table
                            + (where.isEmpty() ? "" : " WHERE " + String.join(" AND ", where));
            String totals = String.join(", ", TOTALS.stream().map(TableMix::literal).toList());
            StringBuilder flags = new StringBuilder("SELECT COUNT(*)");
            for (String c : columns) {
                String v = "TRIM(" + quote + c + quote + ")";
                flags.append(", MAX(CASE WHEN ").append(v).append(" IN (").append(totals);
                flags.append(") THEN 1 ELSE 0 END), MAX(CASE WHEN ").append(v);
                flags.append(" <> '' AND ").append(v).append(" NOT IN (").append(totals);
                flags.append(") THEN 1 ELSE 0 END)");
            }
            List<String> mixed = new ArrayList<>();
            try (ResultSet rs = st.executeQuery(flags + from)) {
                if (!rs.next() || rs.getLong(1) == 0) return null;
                for (int i = 0; i < columns.size(); i++)
                    if (rs.getInt(2 + 2 * i) == 1 && rs.getInt(3 + 2 * i) == 1)
                        mixed.add(columns.get(i));
            }
            List<Column> out = new ArrayList<>();
            for (String c : mixed) {
                String v = "TRIM(" + quote + c + quote + ")";
                Set<String> found = new TreeSet<>();
                try (ResultSet rs =
                        st.executeQuery(
                                "SELECT DISTINCT "
                                        + v
                                        + from
                                        + (where.isEmpty() ? " WHERE " : " AND ")
                                        + v
                                        + " IN ("
                                        + totals
                                        + ")")) {
                    while (rs.next()) found.add(rs.getString(1));
                }
                out.add(new Column(c, List.copyOf(found)));
            }
            return new TableMix(out.isEmpty() ? PLAIN : MIXED, period, out);
        }
    }

    private static String period(
            Statement st,
            String table,
            String quote,
            Map<String, String> types,
            CaliberList.Time time,
            List<String> where,
            LocalDate today)
            throws SQLException {
        String type = null;
        for (Map.Entry<String, String> e : types.entrySet())
            if (e.getKey().equalsIgnoreCase(time.column())) type = e.getValue();
        String and = where.isEmpty() ? "" : " AND " + String.join(" AND ", where);
        for (String p : DatasetService.recentPeriods(time, quote, today, type))
            try (ResultSet rs =
                    st.executeQuery("SELECT 1 FROM " + table + " WHERE " + p + and + " LIMIT 1")) {
                if (rs.next()) return p;
            }
        // Older data, e.g. an uploaded history file: read its newest period.
        String column = quote + time.column() + quote;
        String last;
        try (ResultSet rs =
                st.executeQuery(
                        "SELECT MAX("
                                + column
                                + ") FROM "
                                + table
                                + (where.isEmpty()
                                        ? ""
                                        : " WHERE " + String.join(" AND ", where)))) {
            last = rs.next() ? rs.getString(1) : null;
        }
        if (last == null) return null;
        if ("date".equals(time.format())) {
            if (!last.matches("\\d{4}-\\d{2}-\\d{2}.*")) return null;
            return DatasetService.dayPredicate(
                    column,
                    LocalDate.parse(last.substring(0, 10)),
                    new DatasetService.TimeWindow(time.column(), "day", "date"),
                    type);
        }
        return last.matches("\\d{6}|\\d{8}") ? column + " = '" + last + "'" : null;
    }

    private static String literal(String value) {
        return "'" + value.replace("\\", "\\\\").replace("'", "''") + "'";
    }

    // ------------------------------------------------------------------ a person's decision

    /** Models a person chose to keep as they are although the data is mixed (lower-cased). */
    static Set<String> kept(Path workspace) {
        Path file = workspace.resolve(KEPT_FILE);
        if (!Files.isRegularFile(file)) return Set.of();
        try {
            Set<String> out = new TreeSet<>();
            for (String m : JSON.readValue(file.toFile(), String[].class))
                out.add(m.toLowerCase(Locale.ROOT));
            return out;
        } catch (IOException e) {
            return Set.of();
        }
    }

    static boolean kept(Path workspace, String model) {
        return kept(workspace).contains(model.toLowerCase(Locale.ROOT));
    }

    static void keep(Path workspace, String model, boolean keep) {
        Set<String> all = new TreeSet<>(kept(workspace));
        String key = model.toLowerCase(Locale.ROOT);
        if (keep ? !all.add(key) : !all.remove(key)) return;
        try {
            Path file = workspace.resolve(KEPT_FILE);
            Files.createDirectories(file.getParent());
            Files.writeString(file, JSON.writeValueAsString(all), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new DatasetException("保存表类型设置失败：" + e.getMessage(), e);
        }
    }

    /**
     * The findings by lower-cased model name; UNKNOWN for a table not read. A model may be named
     * differently from its table, so the draft's dataset mapping decides first.
     */
    static Map<String, TableMix> byModel(
            Path workspace,
            List<io.agentscope.dataagent.web.persistence.jpa.DatasetEntity> datasets) {
        Map<String, String> models = new LinkedHashMap<>();
        CaliberService.datasetMapping(workspace).forEach((model, id) -> models.put(id, model));
        Map<String, TableMix> out = new LinkedHashMap<>();
        for (var d : datasets) {
            String model = models.getOrDefault(d.getId(), d.getTableName());
            if (model == null) continue;
            TableMix mix = stored(d.getSampleSummaryJson());
            out.put(model.toLowerCase(Locale.ROOT), mix == null ? unknown() : mix);
        }
        return out;
    }

    /** The stored finding of a table, or null when it has not been read. */
    static TableMix stored(String sampleSummaryJson) {
        DatasetSampling.Summary s = DatasetSampling.decode(sampleSummaryJson);
        return s == null || s.mix() == null || Objects.equals(UNKNOWN, s.mix().status())
                ? null
                : s.mix();
    }

    static Map<String, String> types(List<DataSourceIntrospector.ColumnInfo> columns) {
        Map<String, String> out = new LinkedHashMap<>();
        columns.forEach(c -> out.put(c.name(), c.type()));
        return out;
    }
}
