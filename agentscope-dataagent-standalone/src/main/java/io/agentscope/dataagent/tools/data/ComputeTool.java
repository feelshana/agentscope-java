package io.agentscope.dataagent.tools.data;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.modelcontextprotocol.spec.McpSchema;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * spec171 P2 (ADR0176): the {@code compute} tool. Fetching stays controlled (the official query
 * tools under the platform's fact checks); computing is open: the model writes standard SQL over
 * this turn's result tables, and every computed table is registered and cited like a query.
 */
public final class ComputeTool {

    public static final String NAME = "compute";

    /** Rows of a computed result returned to the model; the full result stays registered. */
    static final int SHOWN_ROWS = 200;

    /** Values that mark a summary row in a result column. */
    private static final Set<String> SUMMARY = Set.of("全部", "合计", "汇总", "总计");

    private static final ObjectMapper JSON = new ObjectMapper();

    private ComputeTool() {}

    public static McpSchema.Tool schema() {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put(
                "sql",
                Map.of(
                        "type",
                        "string",
                        "description",
                        "一条 SELECT（可用 WITH、窗口函数、JOIN），FROM 写本轮结果表名 q1、c1 等；列名含中文或特殊字符时用双引号"));
        props.put("purpose", Map.of("type", "string", "description", "这一步算什么，一句话，如“各渠道日活环比”"));
        return new McpSchema.Tool(
                NAME,
                null,
                "对本轮查询结果计算：差值、环比、同比、占比、排名、累计、跨表对比等，用标准 SQL（DuckDB 语法）写。"
                        + "每次查询的结果自动登记为 q1、q2……，计算结果登记为 c1、c2……，可以继续引用。"
                        + "只能读这些结果表，不能取数，也不能把数字直接写进 SQL 代替结果表；需要的原值先用查询工具查出来。"
                        + "回答中的计算值引用对应的 c 表。",
                new McpSchema.JsonSchema("object", props, List.of("sql"), false, null, null),
                null,
                null,
                null);
    }

    /** Runs one computation and registers its result; the text is what the model reads. */
    public static String call(Map<String, Object> arguments, ResultTables results)
            throws ComputeEngine.ComputeException {
        Object raw = arguments == null ? null : arguments.get("sql");
        String sql = raw == null ? null : String.valueOf(raw);
        String refused = ComputeEngine.check(sql);
        if (refused != null) throw new ComputeEngine.ComputeException(refused);
        List<ResultTables.Table> inputs = results.named(sql);
        if (inputs.isEmpty())
            throw new ComputeEngine.ComputeException(
                    results.all().isEmpty()
                            ? "本轮还没有查询结果。先用查询工具取数，结果会登记为 q1、q2，再用 compute 计算。"
                            : "compute 只能对本轮结果表计算，FROM 里写结果表名。" + list(results.all()));
        ComputeEngine.Result r = ComputeEngine.run(sql, inputs);
        boolean finished = inputs.stream().anyMatch(ResultTables.Table::finished);
        ResultTables.Table t = results.addComputed(r.columns(), r.rows(), sql.strip(), finished);
        return render(t, inputs, sql, text(arguments.get("purpose")), r.truncated());
    }

    static String render(
            ResultTables.Table t,
            List<ResultTables.Table> inputs,
            String sql,
            String purpose,
            boolean truncated) {
        Map<String, Object> receipt = new LinkedHashMap<>();
        receipt.put("tool", NAME);
        receipt.put("name", t.name());
        if (purpose != null) receipt.put("purpose", purpose);
        receipt.put("sql", sql.strip());
        receipt.put("inputs", inputs.stream().map(ResultTables.Table::name).toList());
        receipt.put("rowCount", t.rows().size());
        List<List<Object>> shown =
                t.rows().size() > SHOWN_ROWS ? t.rows().subList(0, SHOWN_ROWS) : t.rows();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("columns", t.columns());
        body.put("rows", shown);
        body.put("row_count", t.rows().size());
        body.put("truncated", truncated || shown.size() < t.rows().size());
        StringBuilder out = new StringBuilder();
        try {
            out.append("[COMPUTE_RECEIPT]")
                    .append(JSON.writeValueAsString(receipt))
                    .append('\n')
                    .append(JSON.writeValueAsString(body))
                    .append('\n');
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        out.append("\n**结果表（平台）：** ")
                .append(t.name())
                .append("（")
                .append(t.rows().size())
                .append(" 行 × ")
                .append(t.columns().size())
                .append(" 列），由 ")
                .append(String.join("、", inputs.stream().map(ResultTables.Table::name).toList()))
                .append(" 计算。后续计算可以 FROM ")
                .append(t.name())
                .append("；回答中这些计算值引用 ")
                .append(t.name())
                .append("，并写明算法。");
        if (shown.size() < t.rows().size())
            out.append("这里只列出前 ")
                    .append(SHOWN_ROWS)
                    .append(" 行，完整结果在 ")
                    .append(t.name())
                    .append("。");
        if (truncated) out.append("结果超过行数上限，已截断：请在 SQL 里先筛选或聚合。");
        for (String r : reminders(sql, inputs)) out.append("\n**提醒（平台）：** ").append(r);
        return out.toString();
    }

    /**
     * Semantic reminders, like a linter: they never block. Adding statistics read from caliber
     * results, and aggregating over a column that holds summary rows, are the two ways a correct
     * fetch still gives a wrong number.
     */
    static List<String> reminders(String sql, List<ResultTables.Table> inputs) {
        List<String> out = new ArrayList<>();
        String s = sql.toLowerCase(Locale.ROOT).replaceAll("\\s+", "");
        boolean sums = s.contains("sum(");
        boolean aggregates = sums || s.contains("avg(") || s.contains("count(");
        if (sums && inputs.stream().anyMatch(ResultTables.Table::finished))
            out.add("口径结果里的人数是去重统计，不同口径、不同范围的行相加通常不成立；只有同一口径按可以相加的维度拆开的各行才能相加，" + "相加时在回答中说明依据。");
        if (aggregates)
            for (ResultTables.Table t : inputs)
                for (int i = 0; i < t.columns().size(); i++) {
                    String summary = summaryValue(t, i);
                    if (summary != null && !sql.contains(summary)) {
                        out.add(
                                t.name()
                                        + " 的「"
                                        + t.columns().get(i)
                                        + "」列含汇总值「"
                                        + summary
                                        + "」，聚合前先排除这一行，或直接用它作为总数。");
                        break;
                    }
                }
        String typed = typedNumber(sql);
        if (typed != null)
            out.add(
                    "SQL 里直接写了数字 "
                            + typed
                            + "：参与计算的原值要从结果表引用（如子查询 SELECT … FROM q1），不要抄写数字；需要的值不在结果表里时先查询。");
        return out;
    }

    /** A number of five or more digits written into the SQL, other than a yyyymmdd period. */
    static String typedNumber(String sql) {
        String bare =
                sql.replaceAll("'(?:[^']|'')*'", "''").replaceAll("\"(?:[^\"]|\"\")*\"", "\"\"");
        var m =
                java.util.regex.Pattern.compile("(?<![\\w.])(\\d{5,}(?:\\.\\d+)?)(?![\\w.])")
                        .matcher(bare);
        while (m.find())
            if (!m.group(1).matches("(19|20)\\d{2}(0[1-9]|1[0-2])(\\d{2})?")) return m.group(1);
        return null;
    }

    private static String summaryValue(ResultTables.Table t, int column) {
        for (List<Object> row : t.rows()) {
            Object v = column < row.size() ? row.get(column) : null;
            if (v instanceof String text && SUMMARY.contains(text.strip())) return text.strip();
        }
        return null;
    }

    /** The note appended to a query result once it is registered. */
    public static String registered(ResultTables.Table t) {
        StringBuilder out =
                new StringBuilder("\n\n**结果表（平台）：** ")
                        .append(t.name())
                        .append("（")
                        .append(t.rows().size())
                        .append(" 行，列：")
                        .append(String.join("、", t.columns()))
                        .append("）。需要差值、环比、占比、排名等计算时，用 compute 对 ")
                        .append(t.name())
                        .append(" 写 SQL，不要心算；回答中的原值引用 ")
                        .append(t.name())
                        .append("。");
        if (t.truncated()) out.append("结果超过 ").append(ResultTables.MAX_ROWS).append(" 行，只登记了前面部分。");
        return out.toString();
    }

    private static String list(List<ResultTables.Table> tables) {
        StringBuilder out = new StringBuilder("本轮结果表：");
        for (int i = 0; i < tables.size(); i++) {
            ResultTables.Table t = tables.get(i);
            if (i > 0) out.append("；");
            out.append(t.name()).append("（").append(String.join("、", t.columns())).append("）");
        }
        return out.append("。").toString();
    }

    private static String text(Object v) {
        if (v == null) return null;
        String s = String.valueOf(v).strip();
        return s.isEmpty() ? null : s;
    }
}
