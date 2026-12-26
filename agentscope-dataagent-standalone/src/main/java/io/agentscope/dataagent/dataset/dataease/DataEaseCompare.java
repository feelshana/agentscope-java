package io.agentscope.dataagent.dataset.dataease;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.agentscope.dataagent.dataset.DatasetException;
import java.util.Locale;
import java.util.Map;

/**
 * A measure shown as its change against an earlier period, computed by DataEase itself ({@code
 * compareCalc}). It needs a chart drawn over time: a KPI card would compare the month under way
 * with a whole one.
 */
final class DataEaseCompare {
    static final String BEFORE = "mom";
    static final String YEAR = "yoy";

    /** The calculation by how the dates are grouped; DataEase has none for weeks and quarters. */
    private static final Map<String, Map<String, String>> KINDS =
            Map.of(
                    "y_M_d", Map.of(BEFORE, "day_mom", YEAR, "year_yoy"),
                    "y_M", Map.of(BEFORE, "month_mom", YEAR, "year_yoy"),
                    "y", Map.of(BEFORE, "year_mom", YEAR, "year_mom"));

    /** The last period that is over, by how the dates are grouped. */
    private static final Map<String, String> OVER =
            Map.of("y_M_d", "yesterday", "y_M", "lastMonth", "y", "lastYear");

    private DataEaseCompare() {}

    /** The spec's name of a comparison, null for none; people also write the words themselves. */
    static String named(String wanted) {
        if (wanted == null || wanted.isBlank()) return null;
        return switch (wanted.trim().toLowerCase(Locale.ROOT)) {
            case BEFORE, "环比" -> BEFORE;
            case YEAR, "同比" -> YEAR;
            case "none" -> null;
            default -> throw new DatasetException("compare 只能是 mom（比上一期）或 yoy（比去年同期），或者不写", 400);
        };
    }

    static String word(String compare) {
        return YEAR.equals(compare) ? "同比" : "环比";
    }

    /** What a stored measure compares with, null when it shows a value or something else. */
    static String of(JsonNode measure) {
        String type = measure.path("compareCalc").path("type").asText("");
        if (type.equals(BEFORE) || type.endsWith("_mom")) return BEFORE;
        return type.equals(YEAR) || type.endsWith("_yoy") ? YEAR : null;
    }

    /** Whether a measure may be called 环比, 同比 or 增长率; by year the first two are the same. */
    static boolean called(JsonNode measure, String word) {
        String compare = of(measure);
        return compare != null
                && ("增长率".equals(word)
                        || word.equals(word(compare))
                        || "year_mom".equals(measure.path("compareCalc").path("type").asText()));
    }

    static boolean any(JsonNode measures) {
        for (JsonNode m : measures) if (of(m) != null) return true;
        return false;
    }

    /** Marks a measure; {@link #settle} fills in what depends on the chart's dates. */
    static void set(ObjectNode measure, String compare) {
        boolean had = of(measure) != null;
        if (compare == null && !had) return;
        ObjectNode calc = measure.putObject("compareCalc");
        calc.put("type", compare == null ? "none" : compare);
        calc.put("resultData", "percent");
        calc.putNull("field");
        calc.put("offsetDays", 0);
        calc.putNull("custom");
        ObjectNode format = measure.putObject("formatterCfg");
        format.put("type", compare == null ? "auto" : "percent");
        format.put("unitLanguage", "ch");
        format.put("unit", 1);
        format.put("suffix", "");
        format.put("decimalCount", compare == null ? 2 : 1);
        format.put("thousandSeparator", true);
    }

    /** Points every comparison at the chart's date, for the way that date is grouped now. */
    static void settle(JsonNode dimensions, JsonNode measures, String label) {
        if (!any(measures)) return;
        JsonNode date = dimensions.path(0);
        if (date.path("deType").asInt() != 1)
            throw new DatasetException(label + "要比较环比或同比，第一个维度须是日期", 400);
        Map<String, String> kinds = KINDS.get(date.path("dateStyle").asText("y_M_d"));
        if (kinds == null)
            throw new DatasetException(label + "的环比、同比只能按日、按月或按年计算，自助报表不支持按周和按季", 400);
        for (JsonNode m : measures) {
            String compare = of(m);
            if (compare == null) continue;
            ObjectNode calc = (ObjectNode) m.path("compareCalc");
            calc.put("type", kinds.get(compare));
            calc.set("field", date.path("id"));
        }
    }

    /**
     * The word for the last finished period of a chart that must not show the present one: it has a
     * comparison, or its big numbers are those of the last period. Null for any other.
     */
    static String over(String type, JsonNode dimensions, JsonNode measures) {
        return DataEaseIndicatorTrend.is(type) || any(measures)
                ? OVER.get(dimensions.path(0).path("dateStyle").asText("y_M_d"))
                : null;
    }

    /** The value axis of a chart that shows nothing but changes counts in percent. */
    static void axis(ObjectNode view) {
        JsonNode format = view.path("customStyle").path("yAxis").path("axisLabelFormatter");
        if (!(format instanceof ObjectNode o)) return;
        boolean all = !view.path("yAxis").isEmpty();
        for (JsonNode m : view.path("yAxis")) all &= of(m) != null;
        boolean percent = "percent".equals(o.path("type").asText());
        if (all == percent) return;
        o.put("type", all ? "percent" : "auto");
        o.put("decimalCount", all ? 0 : 2);
    }
}
