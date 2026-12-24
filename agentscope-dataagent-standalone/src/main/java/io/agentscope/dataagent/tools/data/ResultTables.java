package io.agentscope.dataagent.tools.data;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * spec171 P2 (ADR0176): the results of one turn, each a table the {@code compute} tool can read.
 * Queries are named q1, q2 and computations c1, c2, in the order they ran; the names are how
 * steps hand data to each other, so the model never copies numbers from one step to the next.
 */
public final class ResultTables {

    /** Oldest tables are dropped beyond this many. */
    static final int MAX_TABLES = 40;

    /** Rows kept per table; the official query ceiling. */
    static final int MAX_ROWS = 10_000;

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Pattern NAME = Pattern.compile("(?i)\\b([qc])(\\d{1,3})\\b");

    /**
     * One registered result. {@code source} says where it came from (the query tool and cube, or
     * the computing SQL); {@code finished} marks statistics read from a caliber Cube, whose rows
     * are deduplicated counts that do not add up across calibers or scopes.
     */
    public record Table(
            String name,
            List<String> columns,
            List<List<Object>> rows,
            String source,
            boolean finished,
            boolean truncated) {}

    private final Map<String, Table> tables = new LinkedHashMap<>();
    private int queries;
    private int computed;

    /** Registers a query result as the next q table. */
    public synchronized Table addQuery(
            List<String> columns, List<List<Object>> rows, String source, boolean finished) {
        return add("q" + ++queries, columns, rows, source, finished);
    }

    /** Registers a computation result as the next c table. */
    public synchronized Table addComputed(
            List<String> columns, List<List<Object>> rows, String source, boolean finished) {
        return add("c" + ++computed, columns, rows, source, finished);
    }

    private Table add(
            String name,
            List<String> columns,
            List<List<Object>> rows,
            String source,
            boolean finished) {
        boolean truncated = rows.size() > MAX_ROWS;
        List<List<Object>> kept =
                truncated ? List.copyOf(rows.subList(0, MAX_ROWS)) : List.copyOf(rows);
        Table t = new Table(name, List.copyOf(columns), kept, source, finished, truncated);
        tables.put(name, t);
        while (tables.size() > MAX_TABLES) tables.remove(tables.keySet().iterator().next());
        return t;
    }

    public synchronized Table get(String name) {
        return name == null ? null : tables.get(name.toLowerCase(java.util.Locale.ROOT));
    }

    public synchronized List<Table> all() {
        return List.copyOf(tables.values());
    }

    /** The registered tables a SQL text names, in the order first named. */
    public synchronized List<Table> named(String sql) {
        List<Table> out = new ArrayList<>();
        if (sql == null) return out;
        Matcher m = NAME.matcher(sql);
        while (m.find()) {
            Table t = tables.get(m.group(1).toLowerCase(java.util.Locale.ROOT) + m.group(2));
            if (t != null && !out.contains(t)) out.add(t);
        }
        return out;
    }

    /**
     * Columns and rows of an official result payload ({@code {"columns": [...], "rows": [...]}},
     * rows as arrays in column order or as objects), or null when it is not tabular.
     */
    public static Parsed parse(String payload) {
        if (payload == null) return null;
        try {
            JsonNode root = JSON.readTree(payload);
            JsonNode cols = root.path("columns");
            JsonNode rows = root.path("rows");
            if (!cols.isArray() || !rows.isArray()) return null;
            List<String> columns = new ArrayList<>();
            for (JsonNode c : cols)
                columns.add(c.isObject() ? c.path("name").asText(c.toString()) : c.asText());
            List<List<Object>> out = new ArrayList<>();
            for (JsonNode row : rows) {
                List<Object> cells = new ArrayList<>(columns.size());
                for (int i = 0; i < columns.size(); i++)
                    cells.add(value(row.isArray() ? row.path(i) : row.path(columns.get(i))));
                out.add(Collections.unmodifiableList(cells));
            }
            return new Parsed(columns, out);
        } catch (Exception e) {
            return null;
        }
    }

    /** A parsed result before registration. */
    public record Parsed(List<String> columns, List<List<Object>> rows) {}

    static Object value(JsonNode n) {
        if (n == null || n.isMissingNode() || n.isNull()) return null;
        if (n.isIntegralNumber() && n.canConvertToLong()) return n.asLong();
        if (n.isNumber()) return n.asDouble();
        if (n.isBoolean()) return n.asBoolean();
        if (n.isTextual()) return n.asText();
        return n.toString();
    }
}
