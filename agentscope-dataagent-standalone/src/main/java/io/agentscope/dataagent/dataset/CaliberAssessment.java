package io.agentscope.dataagent.dataset;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * spec159 / ADR0159: the knowledge base's assessment View and Cube. Every caliber declaring
 * {@code assess} gets one row: its value aggregated over the assessment window by the declared
 * method, the target, the status and how many periods have arrived. All of it is computed in SQL
 * generated here, so the query assistant only picks rows and explains them.
 *
 * <p>A Wren View cannot read another View (P0), so each row is generated over the caliber's model
 * with the same conditions as its detail segment ({@link CaliberCompiler#filters}).
 */
public final class CaliberAssessment {
    /** The generated_by value of the two files: they belong to all lists together. */
    public static final String OWNER = CaliberList.DIRECTORY;

    /** Lists produce {@code <name>_caliber} and {@code <name>_metrics}; these never collide. */
    public static final String VIEW = "assessment_view";

    public static final String CUBE = "assessment_results";
    public static final String VIEW_PATH = "views/" + VIEW + "/metadata.yml";
    public static final String CUBE_PATH = "cubes/" + CUBE + "/metadata.yml";

    static final String NO_DATA = "无数据";

    /** The caliber never has a row in its table: its data is not sourced from the platform. */
    static final String NOT_IN_PLATFORM = "平台无数据";

    /**
     * Also a running total already past a "not below" target: it cannot fall back, so the user
     * reads it as met rather than in progress (2026-12-06).
     */
    static final String MET = "已达标";

    static final String NOT_MET = "未达标";
    static final String RUNNING_MET = "进行中·暂达标";
    static final String RUNNING_NOT_MET = "进行中·暂未达标";

    /** Measures that read one caliber's row; a query must group or filter by caliber. */
    public static final List<String> ROW_MEASURES =
            List.of("actual_value", "target_value", "completion_rate");

    private CaliberAssessment() {}

    /** A list that compiled, with the model columns it compiled against. */
    public record Source(String listPath, CaliberList list, CaliberCompiler.ModelColumns columns) {}

    /** The two files, both null when no caliber is assessed, or why they cannot be generated. */
    public record Result(String view, String cube, List<String> errors) {
        public boolean ok() {
            return errors.isEmpty();
        }

        public boolean empty() {
            return view == null;
        }
    }

    public static Result compile(List<Source> sources) {
        List<String> errors = new ArrayList<>();
        // Role of every assessed name, platform calibers and offline items alike.
        Map<String, String> roles = new LinkedHashMap<>();
        Map<String, String> mains = new LinkedHashMap<>();
        Map<String, String> where = new LinkedHashMap<>();
        for (Source s : sources) {
            for (CaliberList.Caliber c : s.list().calibers())
                if (c.assess() != null)
                    add(
                            c.name(),
                            c.assess().role(),
                            c.assess().main(),
                            s,
                            where,
                            roles,
                            mains,
                            errors);
            for (CaliberList.Offline o : s.list().offline())
                add(o.name(), o.role(), o.main(), s, where, roles, mains, errors);
        }
        if (roles.isEmpty()) return new Result(null, null, List.of());
        for (Map.Entry<String, String> e : mains.entrySet()) {
            String role = roles.get(e.getValue());
            if (role == null)
                errors.add(
                        "扣分项「"
                                + e.getKey()
                                + "」的 main「"
                                + e.getValue()
                                + "」在知识库中找不到（主指标口径被删除、改名或去掉了考核设置）。请恢复该主指标口径，或把扣分项的 main"
                                + " 改为现有主指标的口径名");
            else if (!CaliberList.Assess.MAIN.equals(role))
                errors.add("扣分项「" + e.getKey() + "」的 main「" + e.getValue() + "」本身不是主指标");
        }
        if (!errors.isEmpty()) return new Result(null, null, List.copyOf(errors));

        List<String> rows = new ArrayList<>();
        for (Source s : sources) {
            for (CaliberList.Caliber c : s.list().calibers())
                if (c.assess() != null) rows.add(row(s, c));
            for (CaliberList.Offline o : s.list().offline()) rows.add(offlineRow(o));
        }
        return new Result(
                CaliberCompiler.writeYaml(view(rows)),
                CaliberCompiler.writeYaml(cube()),
                List.of());
    }

    private static void add(
            String name,
            String role,
            String main,
            Source s,
            Map<String, String> where,
            Map<String, String> roles,
            Map<String, String> mains,
            List<String> errors) {
        String previous = where.put(name, s.listPath());
        if (previous != null)
            errors.add(
                    "考核口径「"
                            + name
                            + "」同时出现在 "
                            + previous
                            + (previous.equals(s.listPath()) ? " 的口径与线下考核项" : " 和 " + s.listPath())
                            + "，考核口径名在知识库内要唯一");
        roles.put(name, role);
        if (CaliberList.Assess.DEDUCTION.equals(role)) mains.put(name, main);
    }

    // ------------------------------------------------------------------ SQL

    private static Map<String, Object> view(List<String> rows) {
        String met =
                "((a.op = '>=' AND a.actual >= a.target) OR (a.op = '<=' AND a.actual <="
                        + " a.target))";
        String status =
                "CASE WHEN a.ever = 0 THEN '"
                        + NOT_IN_PLATFORM
                        + "'\n"
                        + "       WHEN a.present = 0 OR a.actual IS NULL THEN '"
                        + NO_DATA
                        + "'\n"
                        + "       WHEN "
                        + met
                        + " AND a.settle = 'reach' THEN '"
                        + MET
                        + "'\n"
                        + "       WHEN "
                        + met
                        + " AND a.settle = 'grow' AND a.available < a.window_periods THEN '"
                        + MET
                        + "'\n"
                        + "       WHEN a.available < a.window_periods THEN CASE WHEN "
                        + met
                        + " THEN '"
                        + RUNNING_MET
                        + "' ELSE '"
                        + RUNNING_NOT_MET
                        + "' END\n"
                        + "       WHEN "
                        + met
                        + " THEN '"
                        + MET
                        + "' ELSE '"
                        + NOT_MET
                        + "' END";
        String sql =
                "SELECT a.caliber_name AS a_caliber, a.owner AS a_owner, a.item AS a_item,"
                        + " a.item_role AS a_item_role, a.main_caliber AS a_main,"
                        + " a.main_group AS a_main_group, a.unit AS a_unit,"
                        + " a.method AS a_method, a.window_from AS a_window_from,"
                        + " a.window_to AS a_window_to, a.window_periods AS a_window_periods,"
                        + " a.present AS a_present, a.available AS a_available,"
                        + " a.last_period AS a_last_period, a.actual AS a_actual,"
                        + " a.target AS a_target, a.target_text AS a_target_text, a.op AS a_op,\n  "
                        + status
                        + " AS a_status,\n"
                        + "  CASE WHEN a.op = '>=' AND a.target <> 0 THEN a.actual / a.target END"
                        + " AS a_completion\n"
                        + "FROM (\n"
                        + String.join("\nUNION ALL\n", rows)
                        + "\n) a\n";
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("displayName", "考核结果");
        props.put("description", "由口径清单中写了 assess 的口径生成，每个考核口径一行：完成值、目标、状态与账期数都由平台按清单声明的考核方式算好。");
        props.put(CaliberCompiler.GENERATED_BY, OWNER);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("name", VIEW);
        out.put("statement", sql);
        out.put("properties", props);
        return out;
    }

    /** One caliber's row: constants, the aggregate over per-period values, and period counts. */
    static String row(Source source, CaliberList.Caliber c) {
        CaliberList list = source.list();
        CaliberCompiler.ModelColumns columns = source.columns();
        CaliberList.Time t = list.scenario().time();
        CaliberList.Assess a = c.assess();
        String period = CaliberCompiler.quote(t.column());
        String from = CaliberCompiler.periodLiteral(t, columns, a.from());
        String to = CaliberCompiler.periodLiteral(t, columns, a.to());
        String window = period + " BETWEEN " + from + " AND " + to;
        String model = CaliberCompiler.quote(list.model());

        List<String> where = new ArrayList<>(CaliberCompiler.filters(list, c, columns));
        // The assessment reads the default scope (e.g. 全国), so each period has one row.
        for (CaliberList.Scope d : list.scenario().scope())
            where.add(
                    CaliberCompiler.quote(d.column())
                            + " = "
                            + CaliberCompiler.literal(d.defaultValue()));
        // Without the window: a caliber with no row at all is not sourced from the platform.
        String everywhere = String.join(" AND ", where);
        where.add(window);
        String conditions = String.join(" AND ", where);

        String value = CaliberCompiler.scaledValue(list, c, columns);
        String perPeriod =
                c.combined()
                        ? "SUM(" + value + ")"
                        : "CASE WHEN COUNT(*) = 1 THEN MAX(" + value + ") END";
        String latest =
                "MAX(CASE WHEN s.p = (SELECT MAX("
                        + period
                        + ") FROM "
                        + model
                        + " WHERE "
                        + conditions
                        + ") THEN s.v END)";
        boolean ytd = CaliberList.Value.YTD_CUMULATIVE.equals(c.value().stored());
        String aggregate =
                switch (a.method()) {
                    case "avg" -> "AVG(s.v)";
                    case "sum" -> ytd ? latest : "SUM(s.v)";
                    case "latest" -> latest;
                    default -> ">=".equals(a.op()) ? "MAX(s.v)" : "MIN(s.v)";
                };
        String settle =
                "any_reach".equals(a.method())
                        ? "reach"
                        : ">=".equals(a.op()) && "sum".equals(a.method()) ? "grow" : "";
        String lastPeriod =
                "BIGINT".equals(CaliberCompiler.periodTypeOf(t, columns))
                        ? "CAST(MAX(s.p) AS VARCHAR)"
                        : "MAX(s.p)";

        long periods = CaliberList.Periods.count(t, a.from(), a.to());
        StringBuilder sql = new StringBuilder("SELECT ");
        sql.append(CaliberCompiler.literal(c.name())).append(" AS caliber_name, ");
        sql.append(CaliberCompiler.literal(a.owner())).append(" AS owner, ");
        sql.append(CaliberCompiler.literal(a.item())).append(" AS item, ");
        sql.append(CaliberCompiler.literal(roleText(a))).append(" AS item_role, ");
        sql.append(CaliberCompiler.literal(a.main() == null ? "" : a.main()))
                .append(" AS main_caliber, ");
        // A main and its deductions share one group, so an answer lists them together.
        sql.append(CaliberCompiler.literal(a.main() == null ? c.name() : a.main()))
                .append(" AS main_group, ");
        sql.append(CaliberCompiler.literal(c.value().unit())).append(" AS unit, ");
        sql.append(CaliberCompiler.literal(methodText(a, ytd))).append(" AS method, ");
        sql.append(CaliberCompiler.literal(a.from())).append(" AS window_from, ");
        sql.append(CaliberCompiler.literal(a.to())).append(" AS window_to, ");
        sql.append(periods).append(" AS window_periods, ");
        sql.append(decimal(a.target())).append(" AS target, ");
        sql.append(
                        CaliberCompiler.literal(
                                a.target().stripTrailingZeros().toPlainString() + c.value().unit()))
                .append(" AS target_text, ");
        sql.append(CaliberCompiler.literal(a.op())).append(" AS op, ");
        sql.append(CaliberCompiler.literal(settle)).append(" AS settle,\n  ");
        sql.append("CAST(").append(aggregate).append(" AS DECIMAL(38, 6)) AS actual, ");
        sql.append("COUNT(s.v) AS present, ").append(lastPeriod).append(" AS last_period,\n  ");
        sql.append("(SELECT COUNT(*) FROM ")
                .append(model)
                .append(" WHERE ")
                .append(everywhere)
                .append(") AS ever,\n  ");
        sql.append("(SELECT COUNT(DISTINCT ")
                .append(period)
                .append(") FROM ")
                .append(model)
                .append(" WHERE ")
                .append(window)
                .append(") AS available\n");
        sql.append("FROM (SELECT ")
                .append(period)
                .append(" AS p, ")
                .append(perPeriod)
                .append(" AS v\n  FROM ")
                .append(model)
                .append("\n  WHERE ")
                .append(conditions)
                .append("\n  GROUP BY ")
                .append(period)
                .append(") s");
        return sql.toString();
    }

    /**
     * An offline item's row: same columns, no value and never any data ({@code ever = 0}), so its
     * state is 平台无数据 and the target is the document's wording.
     */
    static String offlineRow(CaliberList.Offline o) {
        String none = "CAST(NULL AS DECIMAL(38, 6))";
        return "SELECT "
                + CaliberCompiler.literal(o.name())
                + " AS caliber_name, "
                + CaliberCompiler.literal(o.owner())
                + " AS owner, "
                + CaliberCompiler.literal(o.item())
                + " AS item, "
                + CaliberCompiler.literal(roleText(o.role()))
                + " AS item_role, "
                + CaliberCompiler.literal(o.main() == null ? "" : o.main())
                + " AS main_caliber, "
                + CaliberCompiler.literal(o.main() == null ? o.name() : o.main())
                + " AS main_group, '' AS unit, "
                + CaliberCompiler.literal(OFFLINE_METHOD)
                + " AS method, '' AS window_from, '' AS window_to,"
                + " 0 AS window_periods, "
                + none
                + " AS target, "
                + CaliberCompiler.literal(o.target())
                + " AS target_text, '' AS op, '' AS settle, "
                + none
                + " AS actual, 0 AS present,"
                + " CAST(NULL AS VARCHAR) AS last_period, "
                + "0 AS ever, 0 AS available";
    }

    static final String OFFLINE_METHOD = "不由平台统计（线下填报）";

    static String roleText(CaliberList.Assess a) {
        return roleText(a.role());
    }

    static String roleText(String role) {
        return CaliberList.Assess.MAIN.equals(role) ? "主指标" : "扣分项";
    }

    /** The method as the reader sees it; the stored form decides how a total is read. */
    static String methodText(CaliberList.Assess a, boolean ytd) {
        return switch (a.method()) {
            case "avg" -> "区间平均";
            case "sum" -> ytd ? "区间累计（年内累计值，取最新一期）" : "区间累计（各期相加）";
            case "latest" -> "取最新一期";
            default -> "区间内任一期达到（取最好的一期）";
        };
    }

    private static String decimal(BigDecimal value) {
        return "CAST(" + value.stripTrailingZeros().toPlainString() + " AS DECIMAL(38, 6))";
    }

    // ------------------------------------------------------------------ Cube

    private static Map<String, Object> cube() {
        List<Map<String, Object>> measures = new ArrayList<>();
        measures.add(
                member(
                        "actual_value",
                        "CASE WHEN COUNT(*) = 1 THEN MAX(a_actual) END",
                        "DOUBLE",
                        "完成值，已按口径的单位（unit）换算并按考核方式（method）汇总，直接引用，不要再换算、相加或平均；必须按 caliber"
                                + " 分组或筛选单个口径。"));
        measures.add(
                member(
                        "target_value",
                        "CASE WHEN COUNT(*) = 1 THEN MAX(a_target) END",
                        "DOUBLE",
                        "目标值，单位与完成值相同；必须按 caliber 分组或筛选单个口径。"));
        measures.add(
                member(
                        "completion_rate",
                        "CASE WHEN COUNT(*) = 1 THEN MAX(a_completion) END",
                        "DOUBLE",
                        "完成率＝完成值÷目标（小数，0.85 表示 85%），只对“不低于”（op 为 >=）的目标给出；必须按 caliber 分组或筛选单个口径。"));
        measures.add(
                member(
                        "not_met_count",
                        "SUM(CASE WHEN a_status IN ('"
                                + NOT_MET
                                + "', '"
                                + RUNNING_NOT_MET
                                + "') THEN 1 ELSE 0 END)",
                        "BIGINT",
                        "未达标与进行中·暂未达标的考核项数，可按 owner、item_role 分组比较各主体。"));
        measures.add(
                member(
                        "no_data_count",
                        "SUM(CASE WHEN a_status IN ('"
                                + NO_DATA
                                + "', '"
                                + NOT_IN_PLATFORM
                                + "') THEN 1 ELSE 0 END)",
                        "BIGINT",
                        "无数据与平台无数据的考核项数。"));
        measures.add(member("item_count", "COUNT(*)", "BIGINT", "考核口径数。"));
        List<Map<String, Object>> dimensions = new ArrayList<>();
        dimensions.add(member("owner", "a_owner", "VARCHAR", "考核主体（产品或公司）。"));
        dimensions.add(member("item", "a_item", "VARCHAR", "考核项。"));
        dimensions.add(member("item_role", "a_item_role", "VARCHAR", "主指标或扣分项。"));
        dimensions.add(member("main", "a_main", "VARCHAR", "扣分项对应的主指标口径名；主指标为空。"));
        dimensions.add(
                member(
                        "main_group",
                        "a_main_group",
                        "VARCHAR",
                        "所属主指标：主指标是自己的口径名，扣分项是它对应的主指标口径名；同一 main_group 的主指标和扣分项要一起列出。"));
        dimensions.add(member("caliber", "a_caliber", "VARCHAR", "考核口径名。"));
        dimensions.add(member("unit", "a_unit", "VARCHAR", "完成值与目标的单位。"));
        dimensions.add(member("method", "a_method", "VARCHAR", "考核方式（已由平台按它汇总）。"));
        dimensions.add(member("window_from", "a_window_from", "VARCHAR", "考核区间起始账期。"));
        dimensions.add(member("window_to", "a_window_to", "VARCHAR", "考核区间结束账期。"));
        dimensions.add(
                member(
                        "target_text",
                        "a_target_text",
                        "VARCHAR",
                        "目标原文（含单位）；平台无数据的考核项没有目标数值，只有这一项。"));
        dimensions.add(member("op", "a_op", "VARCHAR", "目标方向：>= 为不低于目标，<= 为不高于目标。"));
        dimensions.add(
                member(
                        "state",
                        "a_status",
                        "VARCHAR",
                        "达标状态，由平台判断：已达标（含区间未结束但累计已超过目标）、未达标、进行中·暂达标、进行中·暂未达标（区间未结束，按已到账期判断）、无数据（考核区间内没有数据）、平台无数据（平台数据中从未有该口径的记录，数据不来源于平台）。"));
        dimensions.add(member("present_periods", "a_present", "BIGINT", "该口径在考核区间内有数据的账期数。"));
        dimensions.add(
                member("available_periods", "a_available", "BIGINT", "数据表在考核区间内已有的账期数（截至最新账期）。"));
        dimensions.add(member("window_periods", "a_window_periods", "BIGINT", "考核区间应有的账期数。"));
        dimensions.add(member("last_period", "a_last_period", "VARCHAR", "该口径在考核区间内最新有数据的账期。"));
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("description", cubeDescription());
        props.put("non_additive_dimension", "caliber");
        props.put(CaliberCompiler.GENERATED_BY, OWNER);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("name", CUBE);
        out.put("base_object", VIEW);
        out.put("measures", measures);
        out.put("dimensions", dimensions);
        out.put("properties", props);
        return out;
    }

    static String cubeDescription() {
        return "考核结果：每个考核口径一行，完成值、目标、达标状态和账期数都由平台按口径清单声明的考核方式算好（取数条件、单位换算、区间平均或累计都已处理）。考核完成情况、是否达标、哪些产品危险等问题先查本指标，一次查询即可：查某主体时"
                   + " filters 写 owner:eq:主体，measures 用"
                   + " actual_value、target_value、completion_rate，dimensions 加入"
                   + " caliber、item、item_role、main、main_group、unit、method、target_text、op、state、present_periods、window_periods、last_period，不按"
                   + " state 过滤；看各主体的达标状态分布时 dimensions 加入 owner、state，measures 用"
                   + " item_count，平台按全部状态分组计数，一次查询即可，不要取逐项明细后自己数，也不要用 compute 按状态计数；全部主体合计的状态分布"
                   + " dimensions 只写 state，平台直接给出各状态的总项数，不要数返回的行数，也不要把各主体的项数相加；只要未达标、无数据的合计时用"
                   + " not_met_count、no_data_count。回答直接引用返回的数值、单位和 state，不要换算、相加、平均，也不要自己判断是否达标；按"
                   + " main_group 归组，每个主指标后紧跟它的全部扣分项，只谈某一项或未达标项时也列出同组的主指标和扣分项；state"
                   + " 为平台无数据时注明该指标数据不来源于平台、完成情况需业务另行提供，目标照引 target_text；present_periods 少于"
                   + " window_periods 时注明已到几期、截至 last_period。还差多少才能达标可以用 compute 对查询结果按"
                   + " actual_value − target_value"
                   + " 计算并写明是平台计算，是否达标、单位换算、区间平均或累计以平台结果为准，不要重算；原因与建议可依据同组指标和逐期走势分析，写明是推断、需业务验证。";
    }

    private static Map<String, Object> member(
            String name, String expression, String type, String description) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", name);
        m.put("expression", expression);
        m.put("type", type);
        m.put("properties", Map.of("description", description));
        return m;
    }
}
