/*
 * Copyright 2024-2026 the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.agentscope.dataagent.dataset.dataease;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.agentscope.dataagent.dataset.DatasetException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns a saved DataEase dashboard into what its view page shows: the layout, the text, the date
 * range of the query component and each chart's data, read with the same {@code
 * /chartData/getData} request the view page sends. Lets the platform show the finished dashboard
 * where an iframe of DataEase cannot sign in (third-party storage is partitioned).
 */
public final class DataEaseDashboardRenderer {

    /** DataEase dashboards lay components out on a 72-column grid. */
    static final int COLUMNS = 72;

    /** Rows returned per chart; tables show this many, charts never need more. */
    static final int MAX_ROWS = 500;

    /** Rows of a detail table shown on our own page. */
    private static final int PREVIEW_ROWS = 50;

    private static final Set<String> CHART_FIELDS =
            Set.of(
                    "xAxis",
                    "xAxisExt",
                    "yAxis",
                    "yAxisExt",
                    "extBubble",
                    "extLabel",
                    "extStack",
                    "extTooltip",
                    "extColor");
    private static final Pattern TAG = Pattern.compile("<[^>]+>");
    private static final Pattern BREAK = Pattern.compile("(?i)<(br|/p|/div|/h[1-6]|/li)[^>]*>");
    private static final Pattern FONT = Pattern.compile("font-size:\\s*(\\d+)px");

    /** The date range the charts are read with. */
    public record Range(LocalDate from, LocalDate to) {}

    private final ObjectMapper json;
    private final Clock clock;

    public DataEaseDashboardRenderer(ObjectMapper json, Clock clock) {
        this.json = json;
        this.clock = clock;
    }

    /**
     * @param dv findById result of the dashboard
     * @param asked range the viewer picked, or null for the query component's default
     * @param fetch sends one getData request (already carrying the user's DataEase login)
     * @param executor runs the chart reads in parallel; null returns the layout only, each chart
     *     marked pending for {@link #chartData}
     */
    public Map<String, Object> render(
            JsonNode dv, Range asked, Function<JsonNode, JsonNode> fetch, Executor executor) {
        List<JsonNode> components = new ArrayList<>();
        for (JsonNode c : read(dv.path("componentData").asText("[]"))) components.add(c);
        JsonNode views = dv.path("canvasViewInfo");
        JsonNode style = read(dv.path("canvasStyleData").asText("{}"));

        JsonNode query = null;
        for (JsonNode c : components)
            if ("VQuery".equals(c.path("innerType").asText()) && query == null) query = c;
        JsonNode condition = query == null ? null : query.path("propValue").path(0);
        Range range = condition == null ? null : asked != null ? asked : defaultRange(condition);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", dv.path("id").asText());
        out.put("name", dv.path("name").asText());
        out.put("columns", COLUMNS);
        out.put("background", background(style));
        DataEaseTheme theme = DataEaseTheme.of(style);
        // Null: people gave the page colours of their own.
        out.put("theme", theme == null ? null : theme.id());
        DataEaseTheme look = DataEaseTheme.near(style);
        out.put("dark", look == DataEaseTheme.DARK);
        out.put("look", look.colors());
        out.put("palette", DataEasePalette.of(DataEaseLook.chartColors(style)).id());
        if (range != null) {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("from", range.from().toString());
            r.put("to", range.to().toString());
            r.put(
                    "unit",
                    "month".equals(condition.path("timeGranularity").asText()) ? "month" : "date");
            r.put("label", condition.path("name").asText("时间范围"));
            out.put("range", r);
        } else out.put("range", null);

        List<Map<String, Object>> blocks = new ArrayList<>();
        Map<Map<String, Object>, CompletableFuture<Map<String, Object>>> pending =
                new LinkedHashMap<>();
        for (JsonNode c : components) {
            Map<String, Object> b = new LinkedHashMap<>();
            String id = c.path("id").asText();
            b.put("id", id);
            b.put("x", Math.max(1, c.path("x").asInt(1)));
            b.put("y", Math.max(1, c.path("y").asInt(1)));
            b.put("w", Math.max(1, c.path("sizeX").asInt(COLUMNS)));
            b.put("h", Math.max(1, c.path("sizeY").asInt(4)));
            String inner = c.path("innerType").asText();
            JsonNode view = views.path(id);
            DataEaseDashboardSpec.Paint own = DataEasePaint.read(view, style);
            if (own != null) b.put("paint", own);
            if ("VQuery".equals(inner)) {
                b.put("kind", "query");
                b.put("background", c.at("/commonBackground/backgroundColor").asText());
            } else if ("rich-text".equals(inner)
                    || "rich-text".equals(view.path("type").asText())) {
                b.put("kind", "text");
                JsonNode box = c.path("commonBackground");
                if (box.path("backgroundColorSelect").asBoolean())
                    b.put("background", box.path("backgroundColor").asText());
                text(c.path("propValue").path("textValue").asText(""), b);
            } else if (view.isObject()
                    && !view.path("tableId").isNull()
                    && !view.path("tableId").asText().isBlank()) {
                b.put("kind", "chart");
                if (executor == null) {
                    Map<String, Object> meta = meta(view);
                    meta.put("pending", true);
                    // The same key later means the same answer: it need not be asked again.
                    meta.put("key", question(request(view, condition, query, range)));
                    b.put("chart", meta);
                    blocks.add(b);
                    continue;
                }
                JsonNode request = request(view, condition, query, range);
                pending.put(
                        b,
                        CompletableFuture.supplyAsync(() -> chart(view, fetch, request), executor));
            } else {
                b.put("kind", "other");
                b.put("title", view.path("title").asText(c.path("name").asText("")));
            }
            blocks.add(b);
        }
        pending.forEach((b, f) -> b.put("chart", f.join()));
        blocks.sort(
                (a, z) ->
                        (int) a.get("y") != (int) z.get("y")
                                ? Integer.compare((int) a.get("y"), (int) z.get("y"))
                                : Integer.compare((int) a.get("x"), (int) z.get("x")));
        out.put("blocks", blocks);
        return out;
    }

    /** What self-report writes into every chart it stores, which says no more than leaving it out. */
    private static final Map<String, String> PLAIN =
            Map.of(
                    "chartType", "private",
                    "dataFrom", "dataset",
                    "datasetMode", "0",
                    "stylePriority", "panel",
                    "totalItems", "0",
                    "totalPage", "0");

    /** What tells a chart's own copy of a field from the field itself. */
    private static final List<String> COPIED =
            List.of(
                    "id",
                    "chartId",
                    "originName",
                    "dataeaseName",
                    "fieldShortName",
                    "description",
                    "datasetGroupId",
                    "datasetTableId",
                    "datasourceId",
                    "groupType",
                    "extField");

    /**
     * What decides a chart's data: its request without names, looks and made-up ids. A chart asks
     * the same before and after self-report has stored it, so the numbers of the preview hold for
     * the finished dashboard.
     */
    static String question(JsonNode request) {
        boolean trend = DataEaseIndicatorTrend.is(request);
        // Its comparisons are part of what is asked, though they are kept with its looks.
        ObjectNode o = trend ? DataEaseIndicatorTrend.lines(request) : request.deepCopy();
        if (trend) o.put("asked", DataEaseIndicatorTrend.TYPE);
        if (trend && DataEaseIndicatorTrend.summary(request)) o.put("total", true);
        // How its numbers are written makes no other numbers of them.
        for (String slot : List.of("yAxis", "yAxisExt"))
            for (JsonNode f : o.path(slot))
                if (f instanceof ObjectNode field) field.remove("formatterCfg");
        o.remove(List.of("id", "title", "sceneId", "customAttr", "customStyle"));
        // Lines at an average are worked out with the data; names, colours and targets are not.
        if (o.path("senior") instanceof ObjectNode senior && senior.has("assistLineCfg"))
            senior.set("assistLineCfg", DataEaseReading.asked(request));
        for (JsonNode f : o.path("chartExtRequest").path("filter"))
            if (f instanceof ObjectNode filter) filter.remove("componentId");
        PLAIN.forEach(
                (k, plain) -> {
                    if (plain.equals(o.path(k).asText())) o.remove(k);
                });
        for (String slot : List.of("yAxis", "yAxisExt"))
            for (JsonNode f : o.path(slot)) if (f instanceof ObjectNode field) uncopied(field);
        StringBuilder text = new StringBuilder();
        write(o, text);
        try {
            byte[] hash =
                    java.security.MessageDigest.getInstance("SHA-256")
                            .digest(text.toString().getBytes(StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(hash, 0, 16);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A dimension is counted through a copy of it once it is stored: the same is counted. */
    private static void uncopied(ObjectNode field) {
        if (!DataEaseCountedFields.countsDimension(field)) return;
        // Encoded once by DataEase when it was stored and once more for the request.
        String of = DataEaseCountedFields.plain(DataEaseCountedFields.source(field));
        if (field.hasNonNull("chartShowName"))
            field.put(
                    "chartShowName",
                    field.path("chartShowName").asText().replace(field.path("id").asText(), of));
        field.remove(COPIED);
        field.put("of", of);
    }

    /**
     * The same text for the same request, in whatever order its parts come. What is empty or false
     * says nothing; elements of lists stay, as an empty value can be asked for.
     */
    private static void write(JsonNode node, StringBuilder out) {
        if (node instanceof ObjectNode o) {
            java.util.TreeMap<String, String> parts = new java.util.TreeMap<>();
            o.fields()
                    .forEachRemaining(
                            e -> {
                                StringBuilder part = new StringBuilder();
                                write(e.getValue(), part);
                                if (!NOTHING.contains(part.toString()))
                                    parts.put(e.getKey(), part.toString());
                            });
            out.append('{');
            parts.forEach((k, v) -> out.append(k).append(':').append(v).append(','));
            out.append('}');
        } else if (node.isArray()) {
            out.append('[');
            for (JsonNode child : node) {
                write(child, out);
                out.append(',');
            }
            out.append(']');
        } else if (node.isNull()) out.append("null");
        else out.append(com.fasterxml.jackson.databind.node.TextNode.valueOf(node.asText()));
    }

    private static final java.util.Set<String> NOTHING =
            java.util.Set.of("null", "{}", "[]", "\"\"", "\"false\"");

    /** One chart of the dashboard, read with the same date filter {@link #render} would use. */
    public Map<String, Object> chartData(
            JsonNode dv, String viewId, Range asked, Function<JsonNode, JsonNode> fetch) {
        return chart(dv.path("canvasViewInfo").path(viewId), fetch, request(dv, viewId, asked));
    }

    /** The key of a chart's answer, without asking for it. */
    String key(JsonNode dv, String viewId, Range asked) {
        return question(request(dv, viewId, asked));
    }

    private JsonNode request(JsonNode dv, String viewId, Range asked) {
        JsonNode query = null;
        for (JsonNode c : read(dv.path("componentData").asText("[]")))
            if ("VQuery".equals(c.path("innerType").asText()) && query == null) query = c;
        JsonNode condition = query == null ? null : query.path("propValue").path(0);
        Range range = condition == null ? null : asked != null ? asked : defaultRange(condition);
        JsonNode view = dv.path("canvasViewInfo").path(viewId);
        if (!view.isObject()
                || view.path("tableId").isNull()
                || view.path("tableId").asText().isBlank())
            throw new DatasetException("仪表盘里没有这个图表", 404);
        return request(view, condition, query, range);
    }

    /** The range the editor shows by default: dynamic ranges move with today, fixed ones stay. */
    Range defaultRange(JsonNode condition) {
        LocalDate today = LocalDate.now(clock.withZone(DataEaseDashboardDesigner.ZONE));
        boolean month = "month".equals(condition.path("timeGranularity").asText());
        if ("dynamic".equals(condition.path("timeType").asText())) {
            String preset = condition.path("relativeToCurrentRange").asText("custom");
            if (!"custom".equals(preset) && DataEaseDashboardDesigner.PRESETS.containsKey(preset)) {
                LocalDate[] r = DataEaseDashboardDesigner.presetRange(preset, today);
                return new Range(r[0], r[1]);
            }
            int n = Math.max(0, condition.path("timeNum").asInt(0));
            int end = Math.max(0, condition.path("timeNumRange").asInt(0));
            if (month) {
                LocalDate last = today.minusMonths(end);
                return new Range(
                        today.minusMonths(n).withDayOfMonth(1),
                        last.withDayOfMonth(last.lengthOfMonth()));
            }
            return new Range(today.minusDays(n), today.minusDays(end));
        }
        JsonNode value = condition.path("defaultValue");
        if (value.isArray() && value.size() == 2) {
            LocalDate from = local(value.get(0).asText());
            LocalDate to = local(value.get(1).asText());
            if (from != null && to != null) return new Range(from, to);
        }
        return new Range(today.minusDays(29), today);
    }

    /** The getData body the view page sends: the view plus the query component's filter. */
    JsonNode request(JsonNode view, JsonNode condition, JsonNode query, Range range) {
        ObjectNode v = view.deepCopy();
        v.remove("data");
        for (String key : CHART_FIELDS)
            for (JsonNode f : v.path(key))
                if (f.path("extField").asInt() == 2 && f instanceof ObjectNode o)
                    o.put(
                            "originName",
                            Base64.getEncoder()
                                    .encodeToString(
                                            f.path("originName")
                                                    .asText("")
                                                    .getBytes(StandardCharsets.UTF_8)));
        ObjectNode ext = v.putObject("chartExtRequest");
        ArrayNode filter = ext.putArray("filter");
        String fieldId =
                condition == null
                        ? ""
                        : condition
                                .path("checkedFieldsMap")
                                .path(view.path("id").asText())
                                .asText("");
        if (range != null && !fieldId.isBlank()) {
            ObjectNode f = filter.addObject();
            f.put("componentId", query.path("id").asText());
            f.put("fieldId", fieldId);
            f.put("operator", "between");
            ArrayNode value = f.putArray("value");
            value.add(Long.toString(millis(range.from(), LocalTime.MIN)));
            value.add(Long.toString(millis(range.to(), LocalTime.of(23, 59, 59))));
            f.putArray("parameters");
            f.put("isTree", false);
        }
        ext.putArray("linkageFilters");
        ext.putArray("outerParamsFilters");
        ext.putArray("webParamsFilters");
        ext.putArray("drill");
        ext.put("resultMode", "all");
        ext.put("resultCount", 1000);
        if ("table-info".equals(view.path("type").asText())) {
            ext.put("goPage", 1);
            ext.put("pageSize", PREVIEW_ROWS);
            // Paging makes DataEase count every row first; the first ones are enough to look at.
            if (v.at("/customAttr/basicStyle") instanceof ObjectNode basic)
                basic.put("tablePageMode", "pull");
            boolean limited = "custom".equals(v.path("resultMode").asText());
            v.put("resultMode", "custom");
            v.put(
                    "resultCount",
                    limited
                            ? Math.min(PREVIEW_ROWS, v.path("resultCount").asInt(PREVIEW_ROWS))
                            : PREVIEW_ROWS);
        }
        return v;
    }

    private static void written(Map<String, Object> column, JsonNode format) {
        column.remove("percent");
        column.remove("places");
        if (format == null) return;
        String type = format.path("type").asText();
        if ("percent".equals(type)) column.put("percent", format.path("decimalCount").asInt(2));
        else if ("value".equals(type) && format.path("unit").asInt(1) == 1)
            column.put("places", format.path("decimalCount").asInt(2));
    }

    /** How each of a chart's measures is written, in their order. */
    static List<Map<String, Object>> formats(JsonNode view) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (JsonNode f : DataEaseDualAxis.measures(view)) {
            Map<String, Object> one = new LinkedHashMap<>();
            written(one, f.path("formatterCfg"));
            out.add(one);
        }
        return out;
    }

    /** An answer's columns with the formats a chart has now: they may have changed since. */
    static List<Map<String, Object>> written(List<?> columns, JsonNode view) {
        List<JsonNode> measures = new ArrayList<>();
        for (JsonNode f : DataEaseDualAxis.measures(view)) measures.add(f.path("formatterCfg"));
        List<Map<String, Object>> out = new ArrayList<>();
        int m = 0;
        for (Object c : columns) {
            Map<String, Object> column = new LinkedHashMap<>();
            ((Map<?, ?>) c).forEach((k, v) -> column.put(String.valueOf(k), v));
            if ("measure".equals(column.get("role")) && m < measures.size())
                written(column, measures.get(m++));
            out.add(column);
        }
        return out;
    }

    /** One chart: its kind, title, columns (dimensions first) and rows, or the read error. */
    Map<String, Object> chart(JsonNode view, Function<JsonNode, JsonNode> fetch, JsonNode request) {
        Map<String, Object> out = meta(view);
        try {
            if (DataEaseIndicatorTrend.is(view)) {
                cells(view, fetch, request, out);
                return out;
            }
            JsonNode result = fetch.apply(request);
            JsonNode data = result.path("data");
            Map<String, Object> averages = DataEaseReading.answered(data);
            if (!averages.isEmpty()) out.put("lineValues", averages);
            boolean dual = DataEaseDualAxis.is(view);
            if (dual) data = DataEaseDualAxis.merged(data);
            Map<String, String> roles = new HashMap<>();
            for (JsonNode f : view.path("xAxis")) roles.put(f.path("id").asText(), "dimension");
            for (JsonNode f : view.path("xAxisExt")) roles.put(f.path("id").asText(), "dimension");
            JsonNode split = DataEaseSeries.of(view);
            if (split != null) roles.put(split.path("id").asText(), "series");
            Map<String, JsonNode> formats = new HashMap<>();
            for (JsonNode f : DataEaseDualAxis.measures(view))
                formats.put(f.path("id").asText(), f.path("formatterCfg"));
            List<Map<String, Object>> columns = new ArrayList<>();
            List<String> keys = new ArrayList<>();
            List<JsonNode> fields = new ArrayList<>();
            data.path("fields").forEach(fields::add);
            // Groups, then parts, then numbers, whichever way they come back.
            List<String> order = List.of("dimension", "series", "measure");
            fields.sort(
                    Comparator.comparingInt(
                            f ->
                                    order.indexOf(
                                            roles.getOrDefault(f.path("id").asText(), "measure"))));
            for (JsonNode f : fields) {
                Map<String, Object> col = new LinkedHashMap<>();
                String label = f.path("chartShowName").asText("");
                label = label.isBlank() ? f.path("name").asText() : label;
                col.put("label", dual ? DataEaseDualAxis.plain(label) : label);
                String role = roles.getOrDefault(f.path("id").asText(), "measure");
                col.put("role", role);
                if ("measure".equals(role)) written(col, formats.get(f.path("id").asText()));
                columns.add(col);
                keys.add(f.path("dataeaseName").asText());
            }
            List<List<Object>> rows = new ArrayList<>();
            for (JsonNode r : data.path("tableRow")) {
                if (rows.size() >= MAX_ROWS) break;
                List<Object> row = new ArrayList<>();
                for (int c = 0; c < keys.size(); c++) {
                    JsonNode v = r.path(keys.get(c));
                    row.add("measure".equals(columns.get(c).get("role")) ? measured(v) : value(v));
                }
                rows.add(row);
            }
            out.put("columns", columns);
            out.put("rows", rows);
            // How many there are is not asked; only that there may be more than is shown.
            boolean plain = "table-info".equals(view.path("type").asText());
            if (rows.size() >= (plain ? PREVIEW_ROWS : MAX_ROWS)) out.put("cut", true);
        } catch (DatasetException e) {
            out.put("error", e.getMessage());
            if (DataEaseClient.timedOut(e.getMessage())) out.put("late", true);
        } catch (RuntimeException e) {
            out.put("error", "图表数据读取失败");
        }
        return out;
    }

    /** Key of the numbers of an indicator trend that did not come back. */
    static final String MISSING = "missing";

    /** An indicator trend: its lines, and its totals when the big numbers are totals. */
    private static void cells(
            JsonNode view,
            Function<JsonNode, JsonNode> fetch,
            JsonNode request,
            Map<String, Object> out) {
        JsonNode lines = answered(fetch.apply(DataEaseIndicatorTrend.lines(request)));
        JsonNode sums = DataEaseIndicatorTrend.totals(request);
        JsonNode totals = sums == null ? null : answered(fetch.apply(sums));
        List<String> missing = DataEaseIndicatorTrend.missing(view, lines);
        if (!missing.isEmpty()) out.put(MISSING, missing);
        if (!missing.isEmpty())
            throw new DatasetException(
                    "自助报表没有返回「" + String.join("、", missing) + "」的数据，显示出来会和别的指标串在一起", 502);
        DataEaseIndicatorTrend.answer(view, lines, totals, out);
    }

    /** DataEase answers "nothing" instead of an error when it cannot make sense of a field. */
    private static JsonNode answered(JsonNode result) {
        if (result.path("data").isObject()) return result.path("data");
        throw new DatasetException("自助报表没有返回数据，可能是图里的字段已经失效", 502);
    }

    /** What a chart is, before its data: id, kind, title, reading aids and its own colours. */
    Map<String, Object> meta(JsonNode view) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("viewId", view.path("id").asText());
        out.put("type", view.path("type").asText());
        out.put("title", view.path("title").asText(""));
        JsonNode colors =
                read(view.path("customAttr").asText("{}")).path("basicStyle").path("colors");
        if (view.path("customAttr").isObject())
            colors = view.path("customAttr").path("basicStyle").path("colors");
        if (colors.isArray() && !colors.isEmpty()) {
            List<String> list = new ArrayList<>();
            colors.forEach(c -> list.add(c.asText()));
            out.put("colors", list);
        }
        Map<String, String> parts = new LinkedHashMap<>();
        for (JsonNode one : view.at("/customAttr/basicStyle/seriesColor"))
            parts.put(one.path("name").asText(one.path("id").asText()), one.path("color").asText());
        if (!parts.isEmpty()) out.put("partColors", parts);
        if ("indicator".equals(view.path("type").asText())) {
            String number = view.at("/customAttr/indicator/color").asText("");
            if (!number.isBlank()) out.put("numberColor", number);
        }
        if (DataEaseDualAxis.is(view)) {
            String right = view.at("/customAttr/basicStyle/subColors/0").asText("");
            if (!right.isBlank()) out.put("rightColor", right);
        }
        if (DataEaseIndicatorTrend.is(view)) out.put("trend", DataEaseIndicatorTrend.drawn(view));
        List<Double> widths = DataEaseColumns.drawn(view);
        if (widths != null) out.put("widths", widths);
        JsonNode attr = view.path("customAttr");
        if (attr.isTextual()) attr = read(attr.asText("{}"));
        if (attr.path("label").path("show").asBoolean(false) && DataEaseReading.numbers(view))
            out.put("labels", true);
        JsonNode basic = attr.path("basicStyle");
        String type = view.path("type").asText();
        if (type.startsWith("bar") || DataEaseDualAxis.is(type))
            out.put("barWidth", basic.path("columnWidthRatio").asInt(50));
        if (type.endsWith("-horizontal")) {
            JsonNode custom = view.path("customStyle");
            if (custom.isTextual()) custom = read(custom.asText("{}"));
            out.put("scale", custom.at("/xAxis/axisLabel/show").asBoolean(true));
        }
        if (type.startsWith("pie"))
            out.put(
                    "ring",
                    List.of(
                            basic.path("radius").asInt(80),
                            type.contains("donut") ? basic.path("innerRadius").asInt(60) : 0));
        DataEaseReading.drawn(view, out);
        return out;
    }

    /** Text of a rich-text block with its largest font size and alignment. */
    private static void text(String html, Map<String, Object> block) {
        String plain = BREAK.matcher(html).replaceAll("\n");
        plain = TAG.matcher(plain).replaceAll("");
        plain =
                plain.replace("&nbsp;", " ")
                        .replace("&lt;", "<")
                        .replace("&gt;", ">")
                        .replace("&quot;", "\"")
                        .replace("&#39;", "'")
                        .replace("&amp;", "&")
                        .replaceAll("[ \\t]+", " ")
                        .replaceAll("\\n\\s*\\n+", "\n")
                        .strip();
        int size = 14;
        Matcher m = FONT.matcher(html);
        while (m.find()) size = Math.max(size, Integer.parseInt(m.group(1)));
        block.put("text", plain);
        block.put("fontSize", Math.min(size, 48));
        block.put("bold", html.contains("bold") || html.contains("<strong") || size >= 18);
        block.put("align", html.contains("text-align: center") ? "center" : "left");
    }

    private static Object value(JsonNode v) {
        if (v == null || v.isMissingNode() || v.isNull()) return null;
        return v.isNumber() ? number(v.decimalValue()) : v.asText();
    }

    /** DataEase counts a text field in text: "1140" is a number all the same. */
    private static Object measured(JsonNode v) {
        if (!v.isTextual()) return value(v);
        try {
            return number(new java.math.BigDecimal(v.asText().strip()));
        } catch (NumberFormatException e) {
            return v.asText();
        }
    }

    private static Object number(java.math.BigDecimal d) {
        if (d.signum() == 0 || d.stripTrailingZeros().scale() <= 0) return d.longValue();
        return d.doubleValue();
    }

    private static String background(JsonNode style) {
        String color = DataEaseTheme.background(style);
        return color.isBlank() ? "rgba(240, 242, 245, 1)" : color;
    }

    private static long millis(LocalDate day, LocalTime time) {
        return day.atTime(time).atZone(DataEaseDashboardDesigner.ZONE).toInstant().toEpochMilli();
    }

    private static LocalDate local(String iso) {
        try {
            return OffsetDateTime.parse(iso)
                    .atZoneSameInstant(DataEaseDashboardDesigner.ZONE)
                    .toLocalDate();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private JsonNode read(String text) {
        try {
            JsonNode n = json.readTree(text == null || text.isBlank() ? "null" : text);
            return n == null ? json.nullNode() : n;
        } catch (Exception e) {
            return json.nullNode();
        }
    }
}
