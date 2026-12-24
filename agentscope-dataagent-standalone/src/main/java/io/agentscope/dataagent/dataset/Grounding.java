package io.agentscope.dataagent.dataset;

import java.util.List;

/**
 * spec170 (ADR0173): where each condition of a caliber query came from, kept with the receipt so
 * the answer's sources can show how the user's words became the query. Facts only; nothing here
 * is judged again.
 */
public record Grounding(
        String table,
        List<Condition> conditions,
        List<String> unused,
        String catalogPeriod,
        String period,
        String periodBasis) {

    public Grounding {
        conditions = conditions == null ? List.of() : List.copyOf(conditions);
        unused = unused == null ? List.of() : List.copyOf(unused);
    }

    /** Who set a condition. */
    public enum Source {
        /** The user's word is the value itself. */
        USER("用户原词"),
        /** A wording or alias people configured for the value. */
        ALIAS("别名"),
        /** The model matched the user's word to a value written differently. */
        MODEL("模型理解"),
        /** An upper level the name catalog adds to a named value. */
        UPPER("平台补全的上级"),
        /** The table's configured default value. */
        DEFAULT("表默认值"),
        /** Another value a configured wording or caliber name brings with the one named. */
        WORDING("业务叫法带出"),
        /** A dimension nobody limited: the table's summary row of it. */
        SUMMARY("汇总"),
        /** A dimension the query lists its values by. */
        GROUPED("按此分组");

        private final String label;

        Source(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    /**
     * One condition: the user's word (null when the platform added it), the column's label, the
     * value written and who set it.
     */
    public record Condition(String word, String column, String value, String source) {}

    /**
     * spec171: the period as people read it: one value, several joined by "、", or a range "起至止";
     * never a filter operator.
     */
    public static String periodText(List<String> filters) {
        List<String> values = new java.util.ArrayList<>();
        String from = null;
        String to = null;
        for (String f : filters) {
            String[] p = f.split(":", 3);
            if (p.length < 3) continue;
            switch (p[1]) {
                case "gte", "gt" -> from = p[2];
                case "lte", "lt" -> to = p[2];
                default -> {
                    for (String v : p[2].split(",")) if (!v.isBlank()) values.add(v.strip());
                }
            }
        }
        if (from != null || to != null)
            values.add((from == null ? "" : from) + "至" + (to == null ? "" : to));
        return String.join("、", values);
    }

    /** Period basis labels. */
    public static final String PERIOD_ASKED = "用户指定";

    public static final String PERIOD_DEFAULT = "默认账期（平台规则）";
    public static final String PERIOD_SAMPLED = "默认账期（发布时采样期）";
}
