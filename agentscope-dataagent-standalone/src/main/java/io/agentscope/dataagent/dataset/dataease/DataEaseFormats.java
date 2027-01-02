package io.agentscope.dataagent.dataset.dataease;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Measure;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * How the numbers of a chart are written: shares between 0 and 1 in percent, averages and
 * amounts of a fraction with two decimals, or as many as somebody asked for. DataEase keeps a format with every measure, but its
 * axes, labels and tooltips have formats of their own, which are made to say the same here.
 */
final class DataEaseFormats {
    /** Decimals of a share, in percent. */
    private static final int SHARE = 1;

    /** Decimals of an average or a sum of fractions, which has a dozen of them otherwise. */
    private static final int MEAN = 2;

    /** DataEase's type of a number with a point. */
    private static final int DECIMAL = 3;

    private static final Set<String> AMOUNTS = Set.of("sum", "max", "min");

    /** More of them nobody reads. */
    static final int MOST = 4;

    /** Charts whose tooltip names every measure with the format kept for it. */
    private static final Set<String> NAMED =
            Set.of("line", "area", "bar", "bar-horizontal", DataEaseDualAxis.TYPE);

    private static final Set<String> SIDEWAYS = Set.of("bar-horizontal", "bar-stack-horizontal");
    private static final List<String> SLOTS = List.of("yAxis", "yAxisExt");

    private DataEaseFormats() {}

    /** Gives a measure nobody has set a format for the one its numbers need. */
    static void fit(ObjectNode field, Measure m) {
        if (m.compare() != null) return;
        if (m.percent() != null) write(field, "percent", SHARE);
        else if (broken(field, field.path("summary").asText())) write(field, "value", MEAN);
    }

    /** The same for a measure that is counted in another way now; a format people chose stays. */
    static void refit(ObjectNode field, String summaryWas, Measure m) {
        JsonNode f = field.path("formatterCfg");
        boolean ours =
                broken(field, summaryWas)
                        && "value".equals(f.path("type").asText())
                        && f.path("decimalCount").asInt() == MEAN
                        && f.path("unit").asInt(1) == 1;
        if (ours && !broken(field, field.path("summary").asText())) write(field, "auto", MEAN);
        if (!f.isObject() || "auto".equals(field.at("/formatterCfg/type").asText("auto")))
            fit(field, m);
    }

    /**
     * Whether the values of a rate are parts of one. Nothing but 0 and 1 may as well be a flag, and
     * all zeros tell nothing.
     */
    static boolean fractions(List<?> values) {
        boolean between = false;
        for (Object v : values) {
            if (v == null || String.valueOf(v).isBlank()) continue;
            double n;
            try {
                n = Double.parseDouble(String.valueOf(v).trim());
            } catch (NumberFormatException e) {
                return false;
            }
            if (!(n >= 0 && n <= 1)) return false;
            between |= n > 0 && n < 1;
        }
        return between;
    }

    /** Whether a number comes out with more digits after the point than anybody reads. */
    private static boolean broken(JsonNode field, String summary) {
        boolean formula = field.path("agg").asBoolean(false);
        if (!formula && "avg".equals(summary)) return true;
        // People and events come in whole numbers, even when those are kept with a point.
        return field.path("deType").asInt() == DECIMAL
                && (formula || AMOUNTS.contains(summary))
                && !DataEaseFieldRules.whole(field.path("name").asText());
    }

    private static void write(ObjectNode field, String type, int decimals) {
        ObjectNode f = object(field, "formatterCfg");
        f.put("type", type);
        if (!f.has("unit")) f.put("unit", 1);
        if (!f.has("unitLanguage")) f.put("unitLanguage", "ch");
        if (!f.has("suffix")) f.put("suffix", "");
        f.put("decimalCount", decimals);
        f.put("thousandSeparator", true);
    }

    // ---- decimals somebody asked for ----

    /** The decimals people chose for a chart, null when its numbers are written as usual. */
    static Integer places(JsonNode view) {
        for (String slot : SLOTS)
            for (JsonNode f : view.path(slot)) {
                JsonNode format = f.path("formatterCfg");
                String type = format.path("type").asText("auto");
                if ("auto".equals(type)) return null;
                int now = format.path("decimalCount").asInt(MEAN);
                return Integer.valueOf(now).equals(usual(f)) ? null : (Integer) now;
            }
        return null;
    }

    /** The decimals a measure has when nobody chose any; null for as many as its number has. */
    private static Integer usual(JsonNode field) {
        if ("percent".equals(field.at("/formatterCfg/type").asText())) return SHARE;
        return broken(field, field.path("summary").asText()) ? MEAN : null;
    }

    /** Writes all numbers of a chart with so many decimals, null for what is usual. */
    static void places(ObjectNode view, Integer places) {
        for (String slot : SLOTS)
            for (JsonNode f : view.path(slot)) {
                if (!(f instanceof ObjectNode field)) continue;
                Integer usual = usual(field);
                boolean share = "percent".equals(field.at("/formatterCfg/type").asText());
                Integer wanted = places == null ? usual : places;
                write(
                        field,
                        share ? "percent" : wanted == null ? "auto" : "value",
                        wanted == null ? MEAN : wanted);
            }
        spread(view);
    }

    // ---- axes, labels and tooltips ----

    /** Makes everything that repeats a chart's numbers write them the way its measures are. */
    static void spread(ObjectNode view) {
        axis(view, "yAxis");
        axis(view, "yAxisExt");
        boolean plain = true;
        for (String slot : SLOTS)
            for (JsonNode f : view.path(slot))
                plain &= "auto".equals(f.at("/formatterCfg/type").asText("auto"));
        entries(view, view.at("/customAttr/label/seriesLabelFormatter"));
        JsonNode said = view.at("/customAttr/tooltip/seriesTooltipFormatter");
        if (said.isEmpty() && !plain) tooltips(view);
        else entries(view, said);
    }

    /** An axis whose measures are all shares or changes counts in percent. */
    private static void axis(ObjectNode view, String slot) {
        String key =
                "yAxis".equals(slot) && SIDEWAYS.contains(view.path("type").asText())
                        ? "xAxis"
                        : slot;
        if (!(view.path("customStyle").path(key).path("axisLabelFormatter") instanceof ObjectNode o)
                || view.path(slot).isEmpty()) return;
        boolean shares = true;
        boolean changes = true;
        for (JsonNode m : view.path(slot)) {
            shares &= "percent".equals(m.at("/formatterCfg/type").asText());
            changes &= DataEaseCompare.of(m) != null;
        }
        boolean percent = "percent".equals(o.path("type").asText());
        if (shares == percent) return;
        o.put("type", shares ? "percent" : "auto");
        // A change is a matter of whole percents; a share may well be less than one.
        o.put("decimalCount", shares ? changes ? 0 : SHARE : MEAN);
    }

    private static void entries(ObjectNode view, JsonNode entries) {
        if (entries.isEmpty()) return;
        Map<String, JsonNode> formats = new LinkedHashMap<>();
        for (String slot : SLOTS)
            for (JsonNode f : view.path(slot))
                formats.put(f.path("id").asText(), f.path("formatterCfg"));
        for (JsonNode one : entries)
            if (one instanceof ObjectNode o && formats.get(one.path("id").asText()) != null) {
                JsonNode own = formats.get(one.path("id").asText());
                ObjectNode f = object(o, "formatterCfg");
                f.put("type", own.path("type").asText("auto"));
                f.put("decimalCount", own.path("decimalCount").asInt(MEAN));
            }
    }

    /** Without entries of its own the editor's tooltip prints every digit there is. */
    private static void tooltips(ObjectNode view) {
        if (!(view.at("/customAttr/tooltip") instanceof ObjectNode tooltip)) return;
        String type = view.path("type").asText();
        // Of a split chart the entries would call every part by the measure's name.
        if (!NAMED.contains(type) || DataEaseSeries.of(view) != null) {
            JsonNode own = view.at("/yAxis/0/formatterCfg");
            if (!own.isObject()) return;
            ObjectNode f = object(tooltip, "tooltipFormatter");
            f.put("type", own.path("type").asText("auto"));
            f.put("decimalCount", own.path("decimalCount").asInt(MEAN));
            return;
        }
        ArrayNode out = tooltip.putArray("seriesTooltipFormatter");
        for (String slot : SLOTS)
            for (JsonNode measure : view.path(slot)) {
                ObjectNode one = measure.deepCopy();
                String name = measure.path("chartShowName").asText("");
                name = name.isBlank() ? measure.path("name").asText() : name;
                one.put(
                        "seriesId",
                        measure.path("id").asText()
                                + (DataEaseDualAxis.is(type) ? "-" + slot : ""));
                one.put("axisType", slot);
                one.put("optionLabel", name);
                one.put("optionShowName", name);
                one.put("show", true);
                ObjectNode format = object(one, "formatterCfg");
                if (!format.has("type")) format.put("type", "auto");
                if (!format.has("unit")) format.put("unit", 1);
                if (!format.has("suffix")) format.put("suffix", "");
                if (!format.has("decimalCount")) format.put("decimalCount", MEAN);
                format.put("thousandSeparator", true);
                out.add(one);
            }
    }

    private static ObjectNode object(ObjectNode parent, String key) {
        return parent.get(key) instanceof ObjectNode o ? o : parent.putObject(key);
    }
}
