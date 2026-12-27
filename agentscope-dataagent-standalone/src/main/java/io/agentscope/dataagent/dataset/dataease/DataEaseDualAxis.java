package io.agentscope.dataagent.dataset.dataease;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A chart with bars on the left value axis and a line on the right one, which DataEase calls {@code
 * chart-mix}. Everywhere else a chart's measures are one list; only its view keeps the second one
 * apart, and its legend says which axis that one is read on.
 */
final class DataEaseDualAxis {
    static final String TYPE = "chart-mix";

    /** Part of the line's name, so that the legend tells which axis it belongs to. */
    private static final String MARK = "（右轴）";

    private DataEaseDualAxis() {}

    static boolean is(String type) {
        return TYPE.equals(type);
    }

    static boolean is(JsonNode view) {
        return is(view.path("type").asText());
    }

    /** What a measure is called without the mark of its axis. */
    static String plain(String name) {
        return name != null && name.endsWith(MARK)
                ? name.substring(0, name.length() - MARK.length())
                : name;
    }

    /** A chart's measures in order, the right one last and under its own name. */
    static ArrayNode measures(JsonNode view) {
        ArrayNode out =
                view.path("yAxis") instanceof ArrayNode a
                        ? a.deepCopy()
                        : JsonNodeFactory.instance.arrayNode();
        if (!is(view)) return out;
        for (JsonNode f : view.path("yAxisExt")) {
            ObjectNode copy = f.deepCopy();
            if (copy.hasNonNull("chartShowName"))
                copy.put("chartShowName", plain(copy.path("chartShowName").asText()));
            out.add(copy);
        }
        return out;
    }

    /** Stores a chart's measures where its type keeps them. */
    static void put(ObjectNode view, String type, ArrayNode measures) {
        if (!is(type)) {
            view.set("yAxis", measures);
            return;
        }
        ArrayNode left = view.putArray("yAxis");
        ArrayNode right = view.putArray("yAxisExt");
        for (int i = 0; i < measures.size(); i++) {
            ObjectNode m = (ObjectNode) measures.get(i);
            // Both queries behind this chart come back by date; a sort by number has no effect.
            m.put("sort", "none");
            if (i == 0) {
                left.add(m);
                continue;
            }
            String name = m.path("chartShowName").asText("");
            if (name.isBlank()) name = DataEaseFieldRules.plain(m.path("name").asText());
            m.put("chartShowName", plain(name) + MARK);
            right.add(m);
        }
    }

    /**
     * A dual axis chart comes back as two answers, one per axis; this puts them side by side: the
     * group, the left measure, the right measure.
     */
    static ObjectNode merged(JsonNode data) {
        ObjectNode out = JsonNodeFactory.instance.objectNode();
        ArrayNode fields = out.putArray("fields");
        Map<String, ObjectNode> rows = new LinkedHashMap<>();
        String first = null;
        boolean late = false;
        for (String side : List.of("left", "right")) {
            JsonNode group = data.path(side).path("fields").path(0);
            JsonNode measure = data.path(side).path("fields").path(1);
            if (!measure.isObject()) continue;
            boolean second = first != null;
            if (!second) {
                first = group.path("dataeaseName").asText();
                fields.add(group.deepCopy());
            }
            String from = measure.path("dataeaseName").asText();
            // The same field may be on both sides, counted in two ways.
            String to = side + "_" + from;
            fields.add(((ObjectNode) measure.deepCopy()).put("dataeaseName", to));
            for (JsonNode r : data.path(side).path("tableRow")) {
                JsonNode at = r.path(group.path("dataeaseName").asText());
                ObjectNode row = rows.get(at.asText());
                if (row == null) {
                    row = JsonNodeFactory.instance.objectNode();
                    row.set(first, at);
                    rows.put(at.asText(), row);
                    late |= second;
                }
                row.set(to, r.path(from));
            }
        }
        List<String> order = new ArrayList<>(rows.keySet());
        // Dates only one side has go where they belong.
        if (late) Collections.sort(order);
        ArrayNode all = out.putArray("tableRow");
        for (String at : order) all.add(rows.get(at));
        return out;
    }

    /**
     * The template of this type: the editor starts it from the same settings as a bar chart, plus
     * colours for the line.
     */
    static JsonNode template(JsonNode bar) {
        ((ObjectNode) bar.path("view")).put("type", TYPE);
        ObjectNode component = (ObjectNode) bar.path("component");
        component.put("innerType", TYPE);
        if (component.has("icon")) component.put("icon", TYPE);
        if (bar.at("/view/customAttr/basicStyle") instanceof ObjectNode basic) {
            basic.put("subAlpha", 100);
            basic.put("subColorScheme", "fast");
            basic.putArray("subSeriesColor");
            basic.putArray("subColors").add(DataEaseTheme.LIGHT.colors().right());
        }
        if (bar.at("/view/customStyle/yAxisExt") instanceof ObjectNode right) {
            if (!right.has("nameShow")) right.put("nameShow", false);
            if (right.get("axisLabel") instanceof ObjectNode label && !label.has("lengthLimit"))
                label.put("lengthLimit", 10);
        }
        ((ObjectNode) bar.path("view")).putArray("yAxisExt");
        return bar;
    }
}
