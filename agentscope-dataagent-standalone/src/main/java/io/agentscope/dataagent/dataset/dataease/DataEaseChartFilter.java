package io.agentscope.dataagent.dataset.dataease;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Filter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * A chart's own conditions in the form the editor's filter dialog keeps them ({@code
 * customFilter}), so that people can go on editing them there. What people built there and this
 * cannot put into words is left alone.
 */
final class DataEaseChartFilter {
    static final String IN = "in";
    static final String NOT_IN = "not_in";
    static final String CONTAINS = "contains";
    static final String NOT_CONTAINS = "not_contains";
    static final String NOT_EMPTY = "not_empty";
    static final String RECENT = "recent";

    /** The date ranges on offer, in days up to yesterday; for the page's filter as well. */
    static final List<Integer> DAYS = List.of(7, 30);

    static final String DAYS_ONLY = "日期范围只支持近 7 天和近 30 天（都截至昨天）";

    /** Editor names of the periods that end one, by the unit the editor files them under. */
    private static final Map<String, String> MOVING =
            Map.of("yesterday", "date", "lastMonth", "month", "lastYear", "year");

    /**
     * @param other whether there is more than these, made by people in the editor
     */
    record Stored(List<Filter> filters, boolean other) {}

    private final ObjectMapper json;

    DataEaseChartFilter(ObjectMapper json) {
        this.json = json;
    }

    static boolean dated(JsonNode field) {
        return field != null && field.path("deType").asInt() == 1;
    }

    static boolean numeric(JsonNode field) {
        int type = field == null ? 0 : field.path("deType").asInt();
        return type == 2 || type == 3 || type == 4;
    }

    // ---- writing ----

    /**
     * @param over the last finished period when the chart must end there, else null
     */
    ObjectNode write(
            List<Filter> filters, Map<String, JsonNode> byName, JsonNode date, String over) {
        ObjectNode out = json.createObjectNode();
        if (filters.isEmpty() && over == null) return out;
        out.put("logic", "and");
        ArrayNode items = out.putArray("items");
        for (Filter f : filters) add(items, f, DataEaseCanvasBuilder.field(byName, f.field()));
        if (over != null) items.add(moving(date.path("id").asText(), "le", over));
        return out;
    }

    private void add(ArrayNode items, Filter f, JsonNode field) {
        String id = field.path("id").asText();
        List<String> values = f.values() == null ? List.of() : f.values();
        switch (f.op()) {
            case IN -> {
                boolean listed =
                        !numeric(field)
                                // The editor joins the picked values with commas.
                                && values.stream().noneMatch(v -> v.contains(","));
                if (listed) {
                    ObjectNode item = item(id, "", "");
                    item.put("filterType", "enum");
                    ArrayNode picked = item.putArray("enumValue");
                    values.forEach(picked::add);
                    items.add(item);
                } else if (values.size() == 1) items.add(item(id, "eq", values.get(0)));
                else {
                    ArrayNode any = tree(items, "or");
                    for (String v : values) any.add(item(id, "eq", v));
                }
            }
            case NOT_IN -> {
                // SQL drops rows without a value from "not equal"; nobody asked for that.
                ArrayNode any = tree(items, "or");
                any.add(item(id, "null", ""));
                if (values.size() == 1) any.add(item(id, "not_eq", values.get(0)));
                else {
                    ArrayNode all = tree(any, "and");
                    for (String v : values) all.add(item(id, "not_eq", v));
                }
            }
            case CONTAINS -> items.add(item(id, "like", values.get(0)));
            case NOT_CONTAINS -> {
                ArrayNode any = tree(items, "or");
                any.add(item(id, "null", ""));
                any.add(item(id, "not like", values.get(0)));
            }
            case NOT_EMPTY ->
                    items.add(
                            item(
                                    id,
                                    dated(field) || numeric(field) ? "not_null" : "not_empty",
                                    ""));
            case RECENT -> {
                items.add(back(id, Integer.parseInt(values.get(0))));
                items.add(moving(id, "le", "yesterday"));
            }
            default -> items.add(item(id, f.op(), values.get(0)));
        }
    }

    private static ArrayNode tree(ArrayNode parent, String logic) {
        ObjectNode t = parent.addObject();
        t.put("type", "tree");
        t.putArray("enumValue");
        for (String key : List.of("fieldId", "filterType", "term", "value", "timeValue"))
            t.put(key, "");
        t.put("timeType", "year");
        t.put("filterTypeTime", "dateValue");
        t.putObject("dynamicTimeSetting");
        ObjectNode sub = t.putObject("subTree");
        sub.put("logic", logic);
        return sub.putArray("items");
    }

    private ObjectNode item(String fieldId, String term, String value) {
        ObjectNode i = json.createObjectNode();
        i.put("type", "item");
        i.put("fieldId", fieldId);
        i.put("filterType", "logic");
        i.put("term", term);
        i.put("value", value);
        i.putArray("enumValue");
        i.put("timeType", "year");
        i.put("timeValue", value);
        i.put("filterTypeTime", "dateValue");
        ObjectNode moving = i.putObject("dynamicTimeSetting");
        for (String key :
                List.of(
                        "relativeToCurrent",
                        "timeGranularity",
                        "timeNum",
                        "relativeToCurrentType",
                        "around",
                        "arbitraryTime")) moving.putNull(key);
        i.putNull("subTree");
        return i;
    }

    private ObjectNode moving(String fieldId, String term, String word) {
        ObjectNode i = item(fieldId, term, "");
        i.put("filterTypeTime", "dynamicDate");
        ObjectNode m = (ObjectNode) i.path("dynamicTimeSetting");
        m.put("relativeToCurrent", word);
        m.put("timeGranularity", MOVING.get(word));
        m.put("timeNum", 0);
        m.put("relativeToCurrentType", "year");
        m.put("around", "f");
        return i;
    }

    /** From so many days before today on. */
    private ObjectNode back(String fieldId, int days) {
        ObjectNode i = moving(fieldId, "ge", "yesterday");
        ObjectNode m = (ObjectNode) i.path("dynamicTimeSetting");
        m.put("relativeToCurrent", "custom");
        m.put("timeNum", days);
        m.put("relativeToCurrentType", "date");
        return i;
    }

    // ---- reading ----

    static boolean empty(JsonNode customFilter) {
        return items(customFilter).isEmpty();
    }

    private static JsonNode items(JsonNode customFilter) {
        // DataEase stores "none" as null logic and items; charts from version 1 have a list.
        return customFilter.isArray() ? customFilter : customFilter.path("items");
    }

    /**
     * @param fields the dataset's fields by id; one that is gone makes its condition unreadable
     */
    static Stored read(JsonNode view, Function<String, JsonNode> fields) {
        JsonNode custom = view.path("customFilter");
        List<JsonNode> items = own(view);
        if (items.isEmpty()) return new Stored(List.of(), false);
        if (custom.isArray() || "or".equals(custom.path("logic").asText()) && items.size() > 1)
            return new Stored(List.of(), true);
        List<Filter> out = new ArrayList<>();
        boolean other = false;
        for (int k = 0; k < items.size(); k++) {
            JsonNode i = items.get(k);
            JsonNode next = k + 1 < items.size() ? items.get(k + 1) : null;
            Filter recent = recent(i, next, fields);
            if (recent != null) {
                out.add(recent);
                k++;
                continue;
            }
            Filter f = "tree".equals(i.path("type").asText()) ? tree(i, fields) : item(i, fields);
            if (f == null) other = true;
            else merge(out, f);
        }
        return new Stored(List.copyOf(out), other);
    }

    /** Two "not equal" in a row are one condition with two values. */
    private static void merge(List<Filter> all, Filter f) {
        Filter last = all.isEmpty() ? null : all.get(all.size() - 1);
        if (last == null
                || !NOT_IN.equals(f.op())
                || !NOT_IN.equals(last.op())
                || !last.field().equals(f.field())) {
            all.add(f);
            return;
        }
        List<String> values = new ArrayList<>(last.values());
        values.addAll(f.values());
        all.set(all.size() - 1, new Filter(f.field(), NOT_IN, List.copyOf(values)));
    }

    /** The conditions without the one the platform adds so that a chart ends with a finished period. */
    private static List<JsonNode> own(JsonNode view) {
        String over =
                DataEaseCompare.over(
                        view.path("type").asText(), view.path("xAxis"), view.path("yAxis"));
        String date = view.path("xAxis").path(0).path("id").asText();
        List<JsonNode> out = new ArrayList<>();
        for (JsonNode i : items(view.path("customFilter")))
            if (over == null || !cut(i, date, over)) out.add(i);
        return out;
    }

    private static boolean cut(JsonNode i, String date, String word) {
        return "le".equals(i.path("term").asText())
                && date.equals(i.path("fieldId").asText())
                && word.equals(movingWord(i));
    }

    /** Whether people see a condition on this chart, their own or one asked for. */
    static boolean filtered(JsonNode view) {
        return !own(view).isEmpty();
    }

    /**
     * Keeps every condition but the platform's own, which follows how the chart groups its dates
     * now.
     *
     * @param had the chart before the change
     * @param type what it is now
     */
    ObjectNode recut(JsonNode had, String type, JsonNode dimensions, JsonNode measures) {
        String over = DataEaseCompare.over(type, dimensions, measures);
        List<JsonNode> own = own(had);
        ObjectNode out = json.createObjectNode();
        if (own.isEmpty() && over == null) return out;
        String logic = had.path("customFilter").path("logic").asText("and");
        out.put("logic", "and");
        ArrayNode items = out.putArray("items");
        ArrayNode kept = "or".equals(logic) && own.size() > 1 ? tree(items, "or") : items;
        own.forEach(i -> kept.add(i.deepCopy()));
        if (over != null) items.add(moving(dimensions.path(0).path("id").asText(), "le", over));
        return out;
    }

    private static String movingWord(JsonNode i) {
        return "dynamicDate".equals(i.path("filterTypeTime").asText())
                ? i.path("dynamicTimeSetting").path("relativeToCurrent").asText()
                : null;
    }

    /** The pair of conditions {@link #add} writes for the last days. */
    private static Filter recent(JsonNode i, JsonNode next, Function<String, JsonNode> fields) {
        JsonNode m = i.path("dynamicTimeSetting");
        int days = m.path("timeNum").asInt();
        boolean ours =
                "ge".equals(i.path("term").asText())
                        && "custom".equals(movingWord(i))
                        && "f".equals(m.path("around").asText())
                        && "date".equals(m.path("timeGranularity").asText())
                        && "date".equals(m.path("relativeToCurrentType").asText())
                        && DAYS.contains(days)
                        && next != null
                        && cut(next, i.path("fieldId").asText(), "yesterday");
        JsonNode field = ours ? fields.apply(i.path("fieldId").asText()) : null;
        return field == null
                ? null
                : new Filter(field.path("name").asText(), RECENT, List.of(String.valueOf(days)));
    }

    private static Filter item(JsonNode i, Function<String, JsonNode> fields) {
        JsonNode field = fields.apply(i.path("fieldId").asText());
        if (field == null) return null;
        String name = field.path("name").asText();
        if ("enum".equals(i.path("filterType").asText())) {
            List<String> values = new ArrayList<>();
            i.path("enumValue").forEach(v -> values.add(v.asText()));
            return values.isEmpty() ? null : new Filter(name, IN, List.copyOf(values));
        }
        String term = i.path("term").asText();
        if ("not_empty".equals(term) || "not_null".equals(term))
            return new Filter(name, NOT_EMPTY, List.of());
        String value = i.path("value").asText("");
        // Dates other than the last days are the editor's business.
        if (value.isEmpty() || dated(field) || movingWord(i) != null) return null;
        return switch (term) {
            case "eq" -> new Filter(name, IN, List.of(value));
            case "not_eq" -> new Filter(name, NOT_IN, List.of(value));
            case "like" -> new Filter(name, CONTAINS, List.of(value));
            case "not like" -> new Filter(name, NOT_CONTAINS, List.of(value));
            case "gt", "ge", "lt", "le" -> new Filter(name, term, List.of(value));
            default -> null;
        };
    }

    /** The groups {@link #add} writes: one of several values, or none of them. */
    private static Filter tree(JsonNode t, Function<String, JsonNode> fields) {
        JsonNode sub = t.path("subTree");
        List<JsonNode> parts = new ArrayList<>();
        sub.path("items").forEach(parts::add);
        if (!"or".equals(sub.path("logic").asText()) || parts.size() < 2) return null;
        String field = parts.get(0).path("fieldId").asText();
        if ("null".equals(parts.get(0).path("term").asText())) {
            if (parts.size() != 2) return null;
            JsonNode rest = parts.get(1);
            if (!"tree".equals(rest.path("type").asText())) {
                Filter f = field.equals(rest.path("fieldId").asText()) ? item(rest, fields) : null;
                return f != null && List.of(NOT_IN, NOT_CONTAINS).contains(f.op()) ? f : null;
            }
            if (!"and".equals(rest.path("subTree").path("logic").asText())) return null;
            parts.clear();
            rest.path("subTree").path("items").forEach(parts::add);
            return same(parts, field, NOT_IN, fields);
        }
        return same(parts, field, IN, fields);
    }

    private static Filter same(
            List<JsonNode> parts, String field, String op, Function<String, JsonNode> fields) {
        List<String> values = new ArrayList<>();
        String name = null;
        for (JsonNode p : parts) {
            if (!field.equals(p.path("fieldId").asText())) return null;
            Filter f = item(p, fields);
            if (f == null || !op.equals(f.op())) return null;
            name = f.field();
            values.addAll(f.values());
        }
        return name == null ? null : new Filter(name, op, List.copyOf(values));
    }
}
