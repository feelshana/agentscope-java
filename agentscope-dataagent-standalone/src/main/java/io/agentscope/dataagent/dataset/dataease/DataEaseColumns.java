package io.agentscope.dataagent.dataset.dataease;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Column widths of a table. Left to itself DataEase makes each column as wide as its longest text,
 * and one long sentence pushes the numbers off the card. The widths are the editor's own "custom
 * column width", a share of the table for every column, so people can still change them there.
 */
final class DataEaseColumns {
    /** With more columns than this the table scrolls sideways instead of getting narrower. */
    private static final int FIT = 8;

    /** Share of a column in a table that scrolls. */
    private static final double SCROLLING = 12;

    /** A number needs no more than this, however few columns there are. */
    private static final double NUMBER = 20;

    /** What DataEase takes for a column nobody gave a width. */
    private static final double UNSET = 10;

    private static final String BY_COLUMN = "field";
    private static final String BY_TEXT = "adapt";

    private DataEaseColumns() {}

    static boolean table(JsonNode view) {
        String type = view.path("type").asText();
        return "table-normal".equals(type) || "table-info".equals(type);
    }

    /** Shares every column its width; a chart that is no table gets the usual setting back. */
    static void fit(ObjectNode view) {
        if (!(view.at("/customAttr/basicStyle") instanceof ObjectNode style)) return;
        ArrayNode widths = style.putArray("tableFieldWidth");
        List<JsonNode> columns = columns(view);
        if (!table(view) || columns.isEmpty()) {
            style.put("tableColumnMode", BY_TEXT);
            return;
        }
        style.put("tableColumnMode", BY_COLUMN);
        List<Double> shares = shares(view);
        for (int c = 0; c < columns.size(); c++) {
            ObjectNode width = widths.addObject();
            width.set("fieldId", columns.get(c).path("dataeaseName"));
            width.put("name", columns.get(c).path("name").asText());
            width.put("width", shares.get(c));
        }
    }

    /** Whether the widths are the ones {@link #fit} gives, so that nobody has chosen others. */
    static boolean fitted(JsonNode view) {
        JsonNode style = view.at("/customAttr/basicStyle");
        JsonNode widths = style.path("tableFieldWidth");
        List<JsonNode> columns = columns(view);
        if (!table(view)
                || !BY_COLUMN.equals(style.path("tableColumnMode").asText())
                || widths.size() != columns.size()) return false;
        List<Double> shares = shares(view);
        for (int c = 0; c < columns.size(); c++)
            if (!widths.path(c)
                            .path("fieldId")
                            .asText()
                            .equals(columns.get(c).path("dataeaseName").asText())
                    || Math.abs(widths.path(c).path("width").asDouble() - shares.get(c)) > 0.01)
                return false;
        return true;
    }

    /** Whether nobody has looked at the widths yet: the editor lists the columns when they do. */
    static boolean untouched(JsonNode view) {
        JsonNode style = view.at("/customAttr/basicStyle");
        return BY_TEXT.equals(style.path("tableColumnMode").asText(BY_TEXT))
                && style.path("tableFieldWidth").isEmpty();
    }

    /** The share of every column as the editor draws it; null when the texts decide. */
    static List<Double> drawn(JsonNode view) {
        JsonNode style = view.at("/customAttr/basicStyle");
        if (!table(view) || !BY_COLUMN.equals(style.path("tableColumnMode").asText())) return null;
        Map<String, Double> set = new HashMap<>();
        for (JsonNode w : style.path("tableFieldWidth"))
            set.put(w.path("fieldId").asText(), w.path("width").asDouble(UNSET));
        List<JsonNode> columns = columns(view);
        List<Double> out = new ArrayList<>();
        for (JsonNode c : columns)
            out.add(
                    set.isEmpty()
                            ? Double.valueOf(100.0 / columns.size())
                            : set.getOrDefault(c.path("dataeaseName").asText(), UNSET));
        return out;
    }

    private static List<JsonNode> columns(JsonNode view) {
        List<JsonNode> out = new ArrayList<>();
        view.path("xAxis").forEach(out::add);
        if ("table-normal".equals(view.path("type").asText())) view.path("yAxis").forEach(out::add);
        return out;
    }

    private static List<Double> shares(JsonNode view) {
        int all = columns(view).size();
        int groups = view.path("xAxis").size();
        int numbers = all - groups;
        List<Double> out = new ArrayList<>();
        double number = Math.min(NUMBER, 100.0 / all);
        double group = groups == 0 ? 0 : (100 - number * numbers) / groups;
        if (groups == 0) number = 100.0 / all;
        double left = 100;
        for (int c = 0; c < all; c++) {
            double share = all > FIT ? SCROLLING : c < groups ? group : number;
            share = Math.round(share * 100) / 100.0;
            // The shares must add up to exactly the whole, or DataEase leaves a gap at the end.
            if (all <= FIT && c == all - 1) share = Math.round(left * 100) / 100.0;
            left -= share;
            out.add(share);
        }
        return out;
    }
}
