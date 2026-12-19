package io.agentscope.dataagent.tools.data;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * spec171 P2 (ADR0176): runs the model's SQL over this turn's results in an embedded DuckDB.
 * Each call opens an empty in-memory database, loads only the result tables the SQL names, then
 * runs one read-only statement. External access (files, network, extensions) is switched off and
 * the configuration locked before any table is loaded, so the SQL can reach nothing but the
 * results; memory, threads, time and rows are bounded. Computing never fetches data.
 */
public final class ComputeEngine {

    static final Duration TIMEOUT = Duration.ofSeconds(10);

    /** Time for the engine to start; the first start extracts and loads its native library. */
    static final Duration STARTUP = Duration.ofSeconds(30);

    static final int MAX_RESULT_ROWS = ResultTables.MAX_ROWS;
    private static final String MEMORY = "256MB";

    /** Statements other than one query, and table functions that read outside the results. */
    private static final Pattern FORBIDDEN =
            Pattern.compile(
                    "(?is)\\b(attach|detach|copy|install|load|pragma|set|reset|create|insert|update"
                            + "|delete|drop|alter|export|import|call|checkpoint|vacuum|use"
                            + "|read_csv\\w*|read_parquet|read_json\\w*|read_text|read_blob"
                            + "|parquet_scan|glob|sniff_csv|getenv|current_setting)\\b");

    private static final ExecutorService RUNNER =
            Executors.newCachedThreadPool(
                    r -> {
                        Thread t = new Thread(r, "compute-duckdb");
                        t.setDaemon(true);
                        return t;
                    });

    private static final Logger log = LoggerFactory.getLogger(ComputeEngine.class);

    /**
     * Why the embedded engine cannot run on this host, or null. A native library that fails to load
     * throws a {@link LinkageError}, which Reactor treats as JVM-fatal and never delivers to the
     * tool call, so the call would hang; it is turned into a refusal here and remembered.
     */
    private static volatile String unavailable;

    static final String UNAVAILABLE =
            "计算环境不可用（平台的计算组件在本机无法加载），本轮不要再调用 compute：需要的数字直接用查询结果里的值作答，"
                    + "差值、占比等无法由平台算出的数不要自己心算，说明未做进一步计算。";

    private ComputeEngine() {}

    /** Why computing is unavailable on this host, or null when it may run. */
    public static String unavailable() {
        return unavailable;
    }

    /** Opens the in-memory engine; a library that cannot load becomes a refusal, not a hang. */
    static Connection open(Callable<Connection> opener) throws ComputeException {
        if (unavailable != null) throw new ComputeException(UNAVAILABLE);
        try {
            return opener.call();
        } catch (LinkageError e) {
            unavailable = String.valueOf(e);
            log.error("compute engine unavailable on this host; compute is withdrawn", e);
            throw new ComputeException(UNAVAILABLE);
        } catch (Exception e) {
            throw new ComputeException("计算环境启动失败：" + e.getMessage());
        }
    }

    /** Test hook: forgets an earlier load failure. */
    static void resetAvailability() {
        unavailable = null;
    }

    /** A computed result. */
    public record Result(List<String> columns, List<List<Object>> rows, boolean truncated) {}

    /** A computation the platform refuses or cannot finish; the message is for the model. */
    public static final class ComputeException extends Exception {
        public ComputeException(String message) {
            super(message);
        }
    }

    /** The refusal for SQL that is not one read-only query, or null when it may run. */
    static String check(String sql) {
        if (sql == null || sql.isBlank()) return "请在 sql 里写一条 SELECT 查询。";
        String s = stripComments(sql).strip();
        while (s.endsWith(";")) s = s.substring(0, s.length() - 1).strip();
        if (s.contains(";")) return "compute 每次只执行一条 SELECT 查询，不要用分号写多条语句。";
        String head = s.toLowerCase(Locale.ROOT);
        if (!head.startsWith("select") && !head.startsWith("with") && !head.startsWith("("))
            return "compute 只执行 SELECT（可以用 WITH），不能建表、写入或修改设置。";
        var m = FORBIDDEN.matcher(withoutLiterals(s));
        if (m.find())
            return "compute 不能使用「" + m.group(1) + "」：只能对本轮结果表（q1、c1 等）写 SELECT，不能读文件、联网或修改设置。";
        return null;
    }

    /** Runs {@code sql} over {@code inputs}; every input is loaded as a table of its name. */
    public static Result run(String sql, List<ResultTables.Table> inputs) throws ComputeException {
        return run(sql, inputs, () -> DriverManager.getConnection("jdbc:duckdb:"), STARTUP);
    }

    /**
     * Runs the whole computation, opening the engine included, on a worker under one limit: a
     * native library that blocks while loading, or fails with an error Reactor would swallow, still
     * answers the tool call within {@code startup} plus {@link #TIMEOUT}.
     */
    static Result run(
            String sql,
            List<ResultTables.Table> inputs,
            Callable<Connection> opener,
            Duration startup)
            throws ComputeException {
        String refused = check(sql);
        if (refused != null) throw new ComputeException(refused);
        if (unavailable != null) throw new ComputeException(UNAVAILABLE);
        String query = stripComments(sql).strip();
        while (query.endsWith(";")) query = query.substring(0, query.length() - 1).strip();
        String q = query;
        AtomicBoolean opened = new AtomicBoolean();
        AtomicReference<Statement> current = new AtomicReference<>();
        Future<Result> running = RUNNER.submit(() -> execute(q, inputs, opener, opened, current));
        try {
            return running.get(
                    startup.plus(TIMEOUT).toMillis(), java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            Statement st = current.get();
            if (st != null) {
                try {
                    st.cancel();
                } catch (SQLException ignored) {
                    // The worker closes the connection either way.
                }
            }
            running.cancel(true);
            if (!opened.get()) {
                unavailable = "engine did not start within " + startup;
                log.error("compute engine did not start within {}; compute is withdrawn", startup);
                throw new ComputeException(UNAVAILABLE);
            }
            throw new ComputeException(
                    "计算超过 " + TIMEOUT.toSeconds() + " 秒被中止：请减少参与计算的行，或先在取数时按需要的维度分组。");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            running.cancel(true);
            throw new ComputeException("计算被中断。");
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof ComputeException refusal) throw refusal;
            if (cause instanceof LinkageError broken) {
                unavailable = String.valueOf(broken);
                log.error("compute engine unavailable on this host; compute is withdrawn", broken);
                throw new ComputeException(UNAVAILABLE);
            }
            throw new ComputeException(
                    "计算 SQL 出错："
                            + brief(cause == null ? e.getMessage() : cause.getMessage())
                            + tables(inputs));
        }
    }

    private static Result execute(
            String query,
            List<ResultTables.Table> inputs,
            Callable<Connection> opener,
            AtomicBoolean opened,
            AtomicReference<Statement> current)
            throws ComputeException, SQLException {
        Connection conn = open(opener);
        opened.set(true);
        try (conn) {
            try (Statement st = conn.createStatement()) {
                st.execute("SET autoinstall_known_extensions = false");
                st.execute("SET autoload_known_extensions = false");
                st.execute("SET enable_external_access = false");
                st.execute("SET threads = 1");
                st.execute("SET memory_limit = '" + MEMORY + "'");
                st.execute("SET lock_configuration = true");
            }
            for (ResultTables.Table t : inputs) load(conn, t);
            Statement st = conn.createStatement();
            current.set(st);
            return read(st, query);
        }
    }

    private static Result read(Statement st, String query) throws SQLException {
        try (st;
                ResultSet rs = st.executeQuery(query)) {
            ResultSetMetaData meta = rs.getMetaData();
            List<String> columns = new ArrayList<>();
            for (int i = 1; i <= meta.getColumnCount(); i++) columns.add(meta.getColumnLabel(i));
            List<List<Object>> rows = new ArrayList<>();
            boolean truncated = false;
            while (rs.next()) {
                if (rows.size() >= MAX_RESULT_ROWS) {
                    truncated = true;
                    break;
                }
                List<Object> row = new ArrayList<>(columns.size());
                for (int i = 1; i <= columns.size(); i++) row.add(plain(rs.getObject(i)));
                rows.add(Collections.unmodifiableList(row));
            }
            return new Result(columns, rows, truncated);
        }
    }

    private static void load(Connection conn, ResultTables.Table t) throws SQLException {
        List<String> types = new ArrayList<>();
        for (int i = 0; i < t.columns().size(); i++) types.add(type(t.rows(), i));
        StringBuilder ddl = new StringBuilder("CREATE TABLE ").append(quote(t.name())).append(" (");
        for (int i = 0; i < t.columns().size(); i++) {
            if (i > 0) ddl.append(", ");
            ddl.append(quote(t.columns().get(i))).append(' ').append(types.get(i));
        }
        try (Statement st = conn.createStatement()) {
            st.execute(ddl.append(')').toString());
        }
        if (t.rows().isEmpty() || t.columns().isEmpty()) return;
        String marks = String.join(", ", Collections.nCopies(t.columns().size(), "?"));
        try (PreparedStatement ps =
                conn.prepareStatement(
                        "INSERT INTO " + quote(t.name()) + " VALUES (" + marks + ")")) {
            for (List<Object> row : t.rows()) {
                for (int i = 0; i < t.columns().size(); i++) {
                    Object v = i < row.size() ? row.get(i) : null;
                    String type = types.get(i);
                    if (v == null) ps.setNull(i + 1, java.sql.Types.NULL);
                    else if ("BIGINT".equals(type)) ps.setLong(i + 1, ((Number) v).longValue());
                    else if ("DOUBLE".equals(type)) ps.setDouble(i + 1, ((Number) v).doubleValue());
                    else ps.setString(i + 1, String.valueOf(v));
                }
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    /** BIGINT when every value is a whole number, DOUBLE when every value is a number. */
    static String type(List<List<Object>> rows, int column) {
        boolean any = false;
        boolean whole = true;
        for (List<Object> row : rows) {
            Object v = column < row.size() ? row.get(column) : null;
            if (v == null) continue;
            if (!(v instanceof Number n)) return "VARCHAR";
            any = true;
            if (!(n instanceof Long || n instanceof Integer || n instanceof Short)) whole = false;
        }
        return !any ? "VARCHAR" : whole ? "BIGINT" : "DOUBLE";
    }

    static String quote(String identifier) {
        return '"' + identifier.replace("\"", "\"\"") + '"';
    }

    private static Object plain(Object v) {
        if (v == null || v instanceof Long || v instanceof Double || v instanceof String) return v;
        if (v instanceof Integer || v instanceof Short || v instanceof Byte)
            return ((Number) v).longValue();
        if (v instanceof Float f) return f.doubleValue();
        if (v instanceof BigInteger b) return b.bitLength() < 64 ? b.longValue() : b.doubleValue();
        if (v instanceof BigDecimal d)
            return d.scale() <= 0 && d.abs().compareTo(BigDecimal.valueOf(Long.MAX_VALUE)) < 0
                    ? d.longValue()
                    : d.doubleValue();
        if (v instanceof Number n) return n.doubleValue();
        if (v instanceof Boolean) return v;
        return String.valueOf(v);
    }

    private static String tables(List<ResultTables.Table> inputs) {
        if (inputs.isEmpty()) return "";
        StringBuilder out = new StringBuilder(" 可用的表：");
        for (int i = 0; i < inputs.size(); i++) {
            ResultTables.Table t = inputs.get(i);
            if (i > 0) out.append("；");
            out.append(t.name()).append("（").append(String.join("、", t.columns())).append("）");
        }
        return out.append("。列名含中文或特殊字符时用双引号括起来。").toString();
    }

    private static String brief(String message) {
        if (message == null) return "未知错误。";
        String m = message.replaceAll("\\s+", " ").strip();
        return m.length() > 300 ? m.substring(0, 300) + "…" : m;
    }

    private static String stripComments(String sql) {
        return sql.replaceAll("(?s)/\\*.*?\\*/", " ").replaceAll("--[^\\n]*", " ");
    }

    /** The SQL with quoted literals and identifiers blanked, so words inside them are not read. */
    private static String withoutLiterals(String sql) {
        return sql.replaceAll("'(?:[^']|'')*'", "''").replaceAll("\"(?:[^\"]|\"\")*\"", "\"\"");
    }
}
