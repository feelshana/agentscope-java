package io.agentscope.dataagent.dataset.dataease;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Map;
import java.util.Set;

/**
 * Charts whose bars or lines are split by a second category. DataEase has a chart type of its own
 * for most of them; each looks like the plain type it is made from.
 */
final class DataEaseSeries {
    /** More parts than this cannot be told apart by colour. */
    static final int PARTS = 8;

    /** Split bars cannot be cut to the first few, so there must not be too many to begin with. */
    static final int GROUPS = 30;

    /** Split type by the plain type it looks like. */
    static final Map<String, String> PLAIN =
            Map.of(
                    "bar-stack", "bar",
                    "bar-group", "bar",
                    "bar-stack-horizontal", "bar-horizontal",
                    "area-stack", "area");

    private static final Map<String, String> SPLIT =
            Map.of(
                    "bar", "bar-stack",
                    "bar-horizontal", "bar-stack-horizontal",
                    "area", "area-stack",
                    "line", "line");
    private static final Set<String> IN_EXTENSION = Set.of("line", "bar-group");

    private DataEaseSeries() {}

    /** The plain type a chart type looks like: itself, unless it exists only to be split. */
    static String plain(String type) {
        return PLAIN.getOrDefault(type, type);
    }

    /** Whether a type makes sense only with something to split by. */
    static boolean needed(String type) {
        return PLAIN.containsKey(type);
    }

    static boolean possible(String type) {
        return needed(type) || SPLIT.containsKey(type);
    }

    /** The type that shows a plain chart split up. */
    static String split(String type) {
        return needed(type) ? type : SPLIT.get(type);
    }

    /** Where a view keeps the field it is split by. */
    static String slot(String type) {
        return IN_EXTENSION.contains(type) ? "xAxisExt" : "extStack";
    }

    /** The field a stored chart is split by; null without one. */
    static JsonNode of(JsonNode view) {
        String type = view.path("type").asText();
        if (!possible(type)) return null;
        JsonNode field = view.path(slot(type)).path(0);
        return field.isObject() ? field : null;
    }
}
