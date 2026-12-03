package io.agentscope.dataagent.tools.data;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.StringValue;
import net.sf.jsqlparser.expression.operators.conditional.AndExpression;
import net.sf.jsqlparser.expression.operators.relational.EqualsTo;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.select.PlainSelect;

/** Builds one bounded diagnostic from the actual failed call, never from model-written SQL. */
final class QueryDimensionProbe {
    static final int LIMIT = 20;

    record Probe(Map<String, Object> args, String requestedValue) {}

    private QueryDimensionProbe() {}

    static Probe cube(Map<String, Object> original, String dimension) {
        if (!(original.get("filters") instanceof List<?> filters)
                || filters.stream().anyMatch(value -> !(value instanceof String))
                || filters.stream().filter(value -> ((String) value).startsWith("period:")).count()
                        != 1
                || filters.stream().noneMatch(value -> ((String) value).matches("period:eq:[^,]+"))
                || filters.stream().filter(value -> ((String) value).startsWith("caliber:")).count()
                        != 1
                || filters.stream()
                        .noneMatch(value -> ((String) value).matches("caliber:(?:eq|in):[^,]+"))
                || original.get("offset") != null
                || original.get("time_dimension") != null
                || Boolean.TRUE.equals(original.get("sql_only"))) return null;
        String prefix = dimension + ":";
        List<?> targets =
                filters.stream().filter(value -> ((String) value).startsWith(prefix)).toList();
        if (targets.size() != 1) return null;
        String[] parts = ((String) targets.get(0)).split(":", 3);
        if (parts.length != 3
                || !(parts[1].equals("eq") || parts[1].equals("in"))
                || parts[2].isBlank()
                || parts[2].contains(",")) return null;
        var args = new LinkedHashMap<>(original);
        args.put(
                "filters",
                filters.stream().filter(value -> !value.equals(targets.get(0))).toList());
        var dimensions = new ArrayList<>();
        if (original.get("dimensions") instanceof List<?> old) dimensions.addAll(old);
        if (!dimensions.contains(dimension)) dimensions.add(dimension);
        args.put("dimensions", dimensions);
        args.put("limit", LIMIT + 1);
        return new Probe(args, parts[2]);
    }

    static Probe sql(Map<String, Object> original, String dimension) {
        if (!(original.get("sql") instanceof String sql)
                || original.get("offset") != null
                || dimension.matches(
                        "(?i)(?:.*_)?(?:date|time|year|month|day|period|dt|日期|时间|账期)(?:_.*)?"))
            return null;
        try {
            if (!(CCJSqlParserUtil.parse(sql) instanceof PlainSelect select)
                    || !(select.getFromItem() instanceof Table table)
                    || select.getWithItemsList() != null
                    || select.getJoins() != null
                    || select.getHaving() != null
                    || select.getQualify() != null
                    || select.getOffset() != null
                    || select.getTop() != null
                    || select.getFetch() != null
                    || select.getLimitBy() != null
                    || (select.getLimit() != null && select.getLimit().getOffset() != null)
                    || select.getWhere() == null) return null;
            List<Expression> predicates = new ArrayList<>();
            conjuncts(select.getWhere(), predicates);
            List<EqualsTo> target =
                    predicates.stream()
                            .filter(EqualsTo.class::isInstance)
                            .map(EqualsTo.class::cast)
                            .filter(
                                    eq ->
                                            eq.getLeftExpression() instanceof Column col
                                                    && unquote(col.getColumnName())
                                                            .equalsIgnoreCase(dimension)
                                                    && eq.getRightExpression()
                                                            instanceof StringValue value
                                                    && !value.getValue().isBlank()
                                                    && !value.getValue()
                                                            .matches(
                                                                    "\\d{4}(?:[-/年]?\\d{1,2}(?:[-/月]?\\d{1,2})?)?(?:[年月日"
                                                                        + " T].*)?"))
                            .toList();
            if (target.size() != 1 || predicates.size() < 2) return null;
            EqualsTo removed = target.get(0);
            predicates.remove(removed);
            String where =
                    String.join(" AND ", predicates.stream().map(p -> "(" + p + ")").toList());
            String probe =
                    "SELECT DISTINCT "
                            + removed.getLeftExpression()
                            + " AS probe_value FROM "
                            + table
                            + " WHERE "
                            + where
                            + " LIMIT "
                            + (LIMIT + 1);
            return new Probe(
                    Map.of("sql", probe, "limit", LIMIT + 1),
                    ((StringValue) removed.getRightExpression()).getValue());
        } catch (net.sf.jsqlparser.JSQLParserException e) {
            return null;
        }
    }

    private static String unquote(String identifier) {
        return identifier.replace("`", "").replace("\"", "");
    }

    private static void conjuncts(Expression expression, List<Expression> result) {
        if (expression instanceof AndExpression and) {
            conjuncts(and.getLeftExpression(), result);
            conjuncts(and.getRightExpression(), result);
        } else result.add(expression);
    }
}
