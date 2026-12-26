package io.agentscope.dataagent.dataset;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.sf.jsqlparser.JSQLParserException;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.select.FromItem;
import net.sf.jsqlparser.statement.select.Join;
import net.sf.jsqlparser.statement.select.ParenthesedFromItem;
import net.sf.jsqlparser.statement.select.ParenthesedSelect;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.statement.select.SetOperationList;
import net.sf.jsqlparser.statement.select.WithItem;
import net.sf.jsqlparser.util.TablesNamesFinder;

/**
 * spec160 (ADR0161): {@code run_sql} in a caliber knowledge base. Caliber tables are read only
 * through their Cubes; a detail table only through its generated query entry, and the SQL must
 * keep the declaration's hard constraints: a time condition, every scope column filtered or
 * grouped, and no SUM/AVG of a non-additive column across rows of its grain. SQL that cannot be
 * parsed is refused, never let through. Returns the refusal for the model, or null.
 */
public final class DetailQueryGate {
    /** The refusal when the knowledge base has no published detail table (ADR0156 behaviour). */
    public static final String CALIBER_ONLY =
            "这是口径问数知识库，只能用 query_cube 按口径取数，不能用"
                    + " run_sql。按选表规则选指标（Cube）、按口径名筛选；清单里没有用户要的口径或范围时，告诉用户并给出最接近的口径。";

    private static final Pattern AGGREGATE =
            Pattern.compile("(?i)(?<![\\p{L}\\p{N}_])(sum|avg)\\s*\\(");
    private static final Pattern OR =
            Pattern.compile("(?i)(?<![\\p{L}\\p{N}_])or(?![\\p{L}\\p{N}_])");

    private DetailQueryGate() {}

    /** spec178: a point query on a table's query entry for one period. */
    public record Probe(String period, String sql) {}

    /**
     * The point queries finding the newest period of the one query entry the SQL reads, newest
     * first; empty when it reads none or several.
     */
    public static List<Probe> latestProbes(Path published, String sql, java.time.LocalDate today) {
        if (published == null || sql == null) return List.of();
        Set<String> tables;
        try {
            tables = new TablesNamesFinder().getTables(CCJSqlParserUtil.parse(sql));
        } catch (JSQLParserException | RuntimeException e) {
            return List.of();
        }
        List<DetailDeclaration> used =
                DetailDeclaration.compiled(published).values().stream()
                        .filter(
                                d ->
                                        tables.stream()
                                                .anyMatch(t -> bare(t).equalsIgnoreCase(d.entry())))
                        .toList();
        if (used.size() != 1) return List.of();
        DetailDeclaration d = used.get(0);
        return probes(
                d.entry(),
                new CaliberList.Time(
                        d.time().column(),
                        "yyyymm".equals(d.time().format()) ? "month" : "day",
                        d.time().format()),
                today);
    }

    static List<Probe> probes(String table, CaliberList.Time time, java.time.LocalDate today) {
        return RowQuery.probedPeriods(time, today).stream()
                .map(p -> probe(table, time.column(), p))
                .toList();
    }

    static Probe probe(String table, String column, String period) {
        return new Probe(
                period,
                "SELECT "
                        + column
                        + " FROM "
                        + table
                        + " WHERE "
                        + column
                        + " = '"
                        + period
                        + "' LIMIT 1");
    }

    public static String check(Path published, String sql) {
        Map<String, DetailDeclaration> details =
                published == null ? Map.of() : DetailDeclaration.compiled(published);
        if (details.isEmpty()) return CALIBER_ONLY;
        Map<String, DetailDeclaration> byEntry = new LinkedHashMap<>();
        Map<String, DetailDeclaration> byModel = new LinkedHashMap<>();
        for (DetailDeclaration d : details.values()) {
            byEntry.put(d.entry().toLowerCase(Locale.ROOT), d);
            byModel.put(d.model().toLowerCase(Locale.ROOT), d);
        }
        String entries =
                String.join("、", byEntry.values().stream().map(DetailDeclaration::entry).toList());
        Statement statement;
        try {
            statement = CCJSqlParserUtil.parse(sql);
        } catch (JSQLParserException | RuntimeException e) {
            return "这条 SQL 平台无法解析，不能执行。对象统计表请写一条普通的 SELECT 查询入口（" + entries + "），不要用方言专有语法。";
        }
        if (!(statement instanceof Select select)) return "只能执行 SELECT 查询。";
        Set<String> tables;
        try {
            tables = new TablesNamesFinder().getTables(statement);
        } catch (RuntimeException e) {
            return "这条 SQL 平台无法识别引用了哪些表，不能执行。请改写成对查询入口（" + entries + "）的普通 SELECT。";
        }
        if (tables.isEmpty()) return "run_sql 只能查询对象统计表的查询入口（" + entries + "）。";
        Set<DetailDeclaration> used = new LinkedHashSet<>();
        for (String table : tables) {
            String name = bare(table);
            DetailDeclaration entry = byEntry.get(name);
            if (entry != null) {
                used.add(entry);
                continue;
            }
            DetailDeclaration source = byModel.get(name);
            if (source != null)
                return "表 "
                        + source.model()
                        + " 是对象统计表的原表，请改查它的查询入口 "
                        + source.entry()
                        + "：固定条件已写在入口里，不用再加。";
            return "这是口径问数知识库：汇总指标表只能用 query_cube 按口径和范围取数，"
                    + name
                    + " 不能用 run_sql；run_sql 只能查对象统计表的查询入口（"
                    + entries
                    + "）。";
        }
        List<PlainSelect> selects = new ArrayList<>();
        collect(select, selects);
        StringBuilder where = new StringBuilder();
        StringBuilder grouped = new StringBuilder();
        for (PlainSelect p : selects) {
            if (p.getWhere() != null) where.append(' ').append(p.getWhere());
            if (p.getGroupBy() != null) grouped.append(' ').append(p.getGroupBy());
            // Listed next to each row, a range is as visible as a group.
            if (p.getSelectItems() != null) grouped.append(' ').append(p.getSelectItems());
        }
        String whereCode = CaliberQueryGate.stripLiterals(where.toString());
        String groupCode = CaliberQueryGate.stripLiterals(grouped.toString());
        String period = wrongPeriod(used, statement.toString());
        if (period != null) return period;
        for (DetailDeclaration d : used) {
            DetailDeclaration.Time t = d.time();
            if (!mentions(whereCode, t.column()))
                return "查询 "
                        + d.entry()
                        + " 必须带时间条件 "
                        + t.column()
                        + "，例如 WHERE "
                        + t.column()
                        + " = '"
                        + DetailDeclaration.latest(t, java.time.LocalDate.now())
                        + "'（用户没说日期时就用这个"
                        + DetailDeclaration.latestText(t)
                        + "日期）。";
            for (DetailDeclaration.Scope s : d.scope())
                if (!mentions(whereCode, s.column()) && !mentions(groupCode, s.column()))
                    return "查询 "
                            + d.entry()
                            + " 必须筛选或按 "
                            + s.column()
                            + " 分组"
                            + (s.defaultValue() == null
                                    ? "；用户没说时把它写进 SELECT 逐个列出，取值超过 6 个时先问。"
                                    : "；用户没说时写 WHERE "
                                            + s.column()
                                            + " = '"
                                            + s.defaultValue()
                                            + "'，并在回答中说明。");
            if (d.nonAdditive().isEmpty()) continue;
            for (PlainSelect p : selects) {
                String refused = nonAdditive(d, p);
                if (refused != null) return refused;
            }
        }
        return null;
    }

    /**
     * A text period compared with a literal of another length matches the wrong rows or none (a
     * yyyymm column against '20261001'), and an empty result then reads as "no data".
     */
    private static String wrongPeriod(Set<DetailDeclaration> used, String sql) {
        for (DetailDeclaration d : used) {
            DetailDeclaration.Time t = d.time();
            List<String> formats =
                    used.stream()
                            .map(DetailDeclaration::time)
                            .filter(o -> o.column().equalsIgnoreCase(t.column()))
                            .map(DetailDeclaration.Time::format)
                            .toList();
            // A real date column takes several spellings; the database checks those.
            if (formats.contains("date")) continue;
            for (String literal : periodLiterals(sql, t.column()))
                if (formats.stream().noneMatch(f -> isPeriod(f, literal)))
                    return "时间条件写法不对："
                            + t.column()
                            + " 的格式是 "
                            + t.format()
                            + "，例如 '"
                            + DetailDeclaration.latest(t, java.time.LocalDate.now())
                            + "'，不能写 '"
                            + literal
                            + "'。请按这个格式改写全部时间条件后重新查询，不要据此回答没有数据。";
        }
        return null;
    }

    private static boolean isPeriod(String format, String literal) {
        String month = "\\d{4}(0[1-9]|1[0-2])";
        return literal.matches("yyyymm".equals(format) ? month : month + "(0[1-9]|[12]\\d|3[01])");
    }

    /** Literals compared with the column by an operator, BETWEEN or IN. */
    private static List<String> periodLiterals(String sql, String column) {
        String literal = "'[^']*'|\\d+";
        Matcher m =
                Pattern.compile(
                                "(?i)(?<![\\p{L}\\p{N}_])[`\"]?"
                                        + Pattern.quote(column)
                                        + "[`\"]?\\s*(?:(?:=|<>|!=|>=|<=|>|<)\\s*("
                                        + literal
                                        + ")|(?:NOT\\s+)?BETWEEN\\s+("
                                        + literal
                                        + ")\\s+AND\\s+("
                                        + literal
                                        + ")|(?:NOT\\s+)?IN\\s*\\(([^()]*)\\))")
                        .matcher(sql);
        Pattern one = Pattern.compile(literal);
        List<String> out = new ArrayList<>();
        while (m.find())
            for (int g = 1; g <= m.groupCount(); g++) {
                if (m.group(g) == null) continue;
                Matcher v = one.matcher(m.group(g));
                while (v.find()) out.add(v.group().replace("'", ""));
            }
        return out;
    }

    /**
     * A SUM or AVG over a non-additive column adds rows of different days, scopes or items unless
     * the select groups by (or pins with {@code col = value}) every grain column.
     */
    private static String nonAdditive(DetailDeclaration d, PlainSelect p) {
        StringBuilder text = new StringBuilder();
        if (p.getSelectItems() != null) p.getSelectItems().forEach(i -> text.append(' ').append(i));
        if (p.getHaving() != null) text.append(' ').append(p.getHaving());
        if (p.getOrderByElements() != null)
            p.getOrderByElements().forEach(o -> text.append(' ').append(o));
        String code = CaliberQueryGate.stripLiterals(text.toString());
        List<String> summed = new ArrayList<>();
        for (String argument : aggregated(code))
            for (String column : d.nonAdditive())
                if (mentions(argument, column) && !summed.contains(column)) summed.add(column);
        if (summed.isEmpty()) return null;
        String groupCode =
                p.getGroupBy() == null
                        ? ""
                        : CaliberQueryGate.stripLiterals(p.getGroupBy().toString());
        String whereRaw = p.getWhere() == null ? "" : p.getWhere().toString();
        boolean plainWhere = !OR.matcher(CaliberQueryGate.stripLiterals(whereRaw)).find();
        List<String> loose = new ArrayList<>();
        for (String g : d.grain())
            if (!mentions(groupCode, g) && !(plainWhere && pinned(whereRaw, g))) loose.add(g);
        if (loose.isEmpty()) return null;
        return String.join("、", summed)
                + " 不可相加：不能跨 "
                + String.join("、", loose)
                + " 做 SUM 或 AVG。多天、多范围或多个内容时分别列出，不给合计；要把两天并排时用 MAX(CASE WHEN "
                + d.time().column()
                + " = … THEN "
                + summed.get(0)
                + " END)。";
    }

    /** Arguments of every SUM(…) and AVG(…), with nested parentheses kept. */
    static List<String> aggregated(String code) {
        List<String> out = new ArrayList<>();
        Matcher m = AGGREGATE.matcher(code);
        while (m.find()) {
            int depth = 1;
            int i = m.end();
            int start = i;
            while (i < code.length() && depth > 0) {
                char c = code.charAt(i);
                if (c == '(') depth++;
                else if (c == ')') depth--;
                i++;
            }
            out.add(code.substring(start, Math.max(start, i - 1)));
        }
        return out;
    }

    private static boolean pinned(String where, String column) {
        return Pattern.compile(
                        "(?i)(?<![\\p{L}\\p{N}_])[`\"]?"
                                + Pattern.quote(column)
                                + "[`\"]?\\s*=\\s*('[^']*'|-?\\d+)")
                .matcher(where)
                .find();
    }

    static boolean mentions(String code, String column) {
        return Pattern.compile(
                        "(?i)(?<![\\p{L}\\p{N}_])" + Pattern.quote(column) + "(?![\\p{L}\\p{N}_])")
                .matcher(code)
                .find();
    }

    /** "db.`play_detail`" → "play_detail". */
    static String bare(String table) {
        String name = table;
        int dot = name.lastIndexOf('.');
        if (dot >= 0) name = name.substring(dot + 1);
        return name.replace("`", "").replace("\"", "").strip().toLowerCase(Locale.ROOT);
    }

    private static void collect(Select s, List<PlainSelect> out) {
        if (s == null) return;
        if (s.getWithItemsList() != null)
            for (WithItem<?> w : s.getWithItemsList()) collect(w.getSelect(), out);
        if (s instanceof PlainSelect p) {
            out.add(p);
            from(p.getFromItem(), out);
            if (p.getJoins() != null) for (Join j : p.getJoins()) from(j.getFromItem(), out);
        } else if (s instanceof SetOperationList l) {
            for (Select x : l.getSelects()) collect(x, out);
        } else if (s instanceof ParenthesedSelect ps) {
            collect(ps.getSelect(), out);
        }
    }

    private static void from(FromItem f, List<PlainSelect> out) {
        if (f instanceof Select s) collect(s, out);
        else if (f instanceof ParenthesedFromItem pf) {
            from(pf.getFromItem(), out);
            if (pf.getJoins() != null) for (Join j : pf.getJoins()) from(j.getFromItem(), out);
        }
    }
}
