package io.agentscope.dataagent.dataset.dataease;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.agentscope.dataagent.dataset.DatasetException;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Measure;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Paint;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * Colours of a single chart. They are kept in DataEase's own settings, a list of colours and one
 * colour each for what people picked, so the editor shows them and can change them. A chart without
 * any goes with the page.
 */
final class DataEasePaint {
    /** Everyday names, each a colour that can be seen on a white card and on a dark one. */
    private static final Map<String, String> INKS = new LinkedHashMap<>();

    static {
        INKS.put("蓝色", "#3D7BF7");
        INKS.put("青色", "#17B3A6");
        INKS.put("绿色", "#2E9B5B");
        INKS.put("黄色", "#D9A21B");
        INKS.put("橙色", "#E58A2B");
        INKS.put("红色", "#E0524D");
        INKS.put("粉色", "#D65C99");
        INKS.put("紫色", "#8064E8");
        INKS.put("棕色", "#A0693A");
        INKS.put("灰色", "#76839B");
    }

    /** The same in English, which models fall back to. */
    private static final Map<String, String> ENGLISH =
            Map.ofEntries(
                    Map.entry("blue", "蓝色"),
                    Map.entry("cyan", "青色"),
                    Map.entry("teal", "青色"),
                    Map.entry("green", "绿色"),
                    Map.entry("yellow", "黄色"),
                    Map.entry("orange", "橙色"),
                    Map.entry("red", "红色"),
                    Map.entry("pink", "粉色"),
                    Map.entry("purple", "紫色"),
                    Map.entry("brown", "棕色"),
                    Map.entry("gray", "灰色"),
                    Map.entry("grey", "灰色"));

    private DataEasePaint() {}

    static Map<String, String> inks() {
        return java.util.Collections.unmodifiableMap(INKS);
    }

    /**
     * What decides which colours a chart has.
     *
     * @param split whether every bar or line is split by a second field
     */
    record Shape(String type, boolean split, List<Measure> measures) {
        private boolean table() {
            return type.startsWith("table");
        }

        private boolean pie() {
            return type.startsWith("pie");
        }

        /** Whether its colours stand for values of a field instead of numbers. */
        boolean valued() {
            return split || pie();
        }

        private boolean one() {
            return !valued() && (DataEaseIndicatorTrend.is(type) || measures.size() < 2);
        }
    }

    // ---- what is asked for ----

    /**
     * The colours a chart has after a change.
     *
     * @param color one colour, a set of colours, or empty to go with the page again; null for as is
     * @param of a colour for some of its parts, empty for the usual one; null for as they are
     * @param value the field value people mean by a name; it refuses what there is not
     */
    static Paint settle(
            Paint had,
            String color,
            Map<String, String> of,
            Shape s,
            Function<String, String> value) {
        if (color == null && of == null) return had;
        if (s.table()) throw refused("表格没有图形颜色，不能单独换；想换表格的颜色可以换整页外观");
        String whole = had == null ? null : had.color();
        Map<String, String> parts = new LinkedHashMap<>(had == null ? Map.of() : had.parts());
        if (color != null) {
            parts.clear();
            DataEasePalette set =
                    color.isBlank() ? DataEasePalette.FOLLOW : DataEasePalette.known(color);
            if (set == DataEasePalette.FOLLOW) whole = null;
            else if (set != null) {
                if ("indicator".equals(s.type())) throw refused("指标卡只有一个数字，color 写一种颜色，如 绿色");
                whole = set.id();
            } else {
                String ink = ink(color);
                if (!s.one())
                    throw refused(
                            "这张图有多种颜色，要说明把哪一类换成"
                                    + name(ink)
                                    + "：写 colorOf，如 {\"名称\":\""
                                    + name(ink)
                                    + "\"}；用户没说是哪一类时先问，不要自己挑");
                whole = ink;
            }
        }
        for (Map.Entry<String, String> e :
                (of == null ? Map.<String, String>of() : of).entrySet()) {
            String part = e.getKey() == null ? "" : e.getKey().trim();
            String ink = e.getValue() == null || e.getValue().isBlank() ? null : ink(e.getValue());
            if (part.isEmpty()) throw refused("colorOf 要写明是哪一类");
            if (!s.valued()) {
                int at = DataEaseReading.position(s.measures(), part);
                if (at < 0)
                    throw refused(
                            "图上没有「"
                                    + part
                                    + "」，能单独换颜色的有："
                                    + String.join(
                                            "、",
                                            s.measures().stream()
                                                    .map(DataEaseReading::key)
                                                    .toList()));
                if (s.one()) {
                    whole = ink;
                    continue;
                }
                part = DataEaseReading.key(s.measures().get(at));
            } else part = value.apply(part);
            if (ink == null) parts.remove(part);
            else parts.put(part, ink);
        }
        return whole == null && parts.isEmpty() ? null : new Paint(whole, parts);
    }

    /** The colours that still mean something after a chart shows other things. */
    static Paint carried(Paint had, Shape was, Shape now, boolean regrouped) {
        if (had == null || now.table()) return null;
        boolean set = DataEasePalette.known(had.color()) != null;
        String whole = "indicator".equals(now.type()) && set ? null : had.color();
        Map<String, String> parts = new LinkedHashMap<>();
        if (!now.one() && was.valued() == now.valued() && !(now.valued() && regrouped))
            had.parts()
                    .forEach(
                            (name, ink) -> {
                                if (now.valued()
                                        || DataEaseReading.position(now.measures(), name) >= 0)
                                    parts.put(name, ink);
                            });
        return whole == null && parts.isEmpty() ? null : new Paint(whole, parts);
    }

    private static String ink(String wanted) {
        String w = wanted.trim();
        w = ENGLISH.getOrDefault(w.toLowerCase(java.util.Locale.ROOT), w);
        if (w.matches("#[0-9a-fA-F]{6}")) return w.toUpperCase(java.util.Locale.ROOT);
        if (w.matches("#[0-9a-fA-F]{3}"))
            return w.replaceAll("([0-9a-fA-F])", "$1$1").toUpperCase(java.util.Locale.ROOT);
        String plain = w.replaceAll("^(深|暗|浅|淡|亮)", "").replaceAll("色$", "") + "色";
        String ink = INKS.get(plain);
        if (ink == null)
            throw refused(
                    "没有「" + w + "」这种颜色，可以写：" + String.join("、", INKS.keySet()) + "，或者 #RRGGBB");
        if (w.matches("^(深|暗).*")) return mixed(ink, 0, 0.28);
        return w.matches("^(浅|淡|亮).*") ? mixed(ink, 255, 0.3) : ink;
    }

    private static String mixed(String ink, int with, double share) {
        int[] c = DataEaseTheme.rgb(ink);
        StringBuilder out = new StringBuilder("#");
        for (int part : c)
            out.append(String.format("%02X", Math.round(part * (1 - share) + with * share)));
        return out.toString();
    }

    /** What people call a colour; the code itself when it has no everyday name. */
    static String name(String ink) {
        for (Map.Entry<String, String> e : INKS.entrySet()) {
            if (e.getValue().equalsIgnoreCase(ink)) return e.getKey();
            if (mixed(e.getValue(), 0, 0.28).equalsIgnoreCase(ink)) return "深" + e.getKey();
            if (mixed(e.getValue(), 255, 0.3).equalsIgnoreCase(ink)) return "浅" + e.getKey();
        }
        return ink;
    }

    /** What a change did, in the words of the page. */
    static List<String> said(Paint was, Paint now) {
        List<String> out = new ArrayList<>();
        String from = was == null ? null : was.color();
        String to = now == null ? null : now.color();
        Map<String, String> before = was == null ? Map.of() : was.parts();
        Map<String, String> after = now == null ? Map.of() : now.parts();
        if (now == null && was != null && (from != null || before.size() > 1))
            return List.of("颜色跟随整页");
        if (!java.util.Objects.equals(from, to)) {
            DataEasePalette set = DataEasePalette.known(to);
            out.add(to == null ? "颜色跟随整页" : set != null ? "配色换成" + set.label() : "颜色换成" + name(to));
        }
        after.forEach(
                (part, ink) -> {
                    if (!ink.equalsIgnoreCase(before.get(part)))
                        out.add("「" + part + "」换成" + name(ink));
                });
        if (java.util.Objects.equals(from, to))
            before.keySet().stream()
                    .filter(part -> !after.containsKey(part))
                    .forEach(part -> out.add("「" + part + "」恢复原来的颜色"));
        return out;
    }

    private static DatasetException refused(String why) {
        return new DatasetException(why, 400);
    }

    // ---- DataEase's settings ----

    static Shape shape(JsonNode view) {
        return new Shape(
                view.path("type").asText(), DataEaseSeries.of(view) != null, measures(view));
    }

    private static List<Measure> measures(JsonNode view) {
        List<Measure> out = new ArrayList<>();
        for (JsonNode f : DataEaseDualAxis.measures(view))
            out.add(
                    new Measure(
                            f.path("name").asText(),
                            f.path("summary").asText(),
                            f.path("chartShowName").asText(null)));
        return out;
    }

    /** A chart's own colours; null when it goes with the page. */
    static Paint read(JsonNode view, JsonNode canvasStyle) {
        JsonNode basic = view.at("/customAttr/basicStyle");
        Map<String, String> parts = new LinkedHashMap<>();
        List<Measure> measures = measures(view);
        JsonNode left = view.path("yAxis");
        JsonNode right = view.path("yAxisExt");
        boolean valued = shape(view).valued();
        for (JsonNode one : basic.path("seriesColor")) {
            String id = one.path("id").asText();
            int at = valued ? -1 : at(left, id);
            if (valued) parts.put(id, hex(one.path("color").asText()));
            else if (at >= 0)
                parts.put(DataEaseReading.key(measures.get(at)), hex(one.path("color").asText()));
        }
        boolean dual = DataEaseDualAxis.is(view);
        if (dual && measures.size() == 2)
            for (JsonNode one : basic.path("subSeriesColor"))
                if (at(right, one.path("id").asText()) >= 0)
                    parts.put(
                            DataEaseReading.key(measures.get(1)), hex(one.path("color").asText()));
        String whole = null;
        if ("indicator".equals(view.path("type").asText())) {
            String now = view.at("/customAttr/indicator/color").asText("");
            if (!now.isBlank() && !worded(now)) whole = hex(now);
        } else if (!follows(basic.path("colors"), canvasStyle)) {
            DataEasePalette set = DataEasePalette.of(basic.path("colors"));
            whole = set != DataEasePalette.FOLLOW ? set.id() : hex(basic.at("/colors/0").asText());
        }
        return whole == null && parts.isEmpty() ? null : new Paint(whole, parts);
    }

    /** Whether the colours are the page's, or those every page had before it could have others. */
    private static boolean follows(JsonNode colors, JsonNode canvasStyle) {
        if (!colors.isArray() || colors.isEmpty()) return true;
        if (same(colors, DataEaseLook.chartColors(canvasStyle))) return true;
        for (DataEaseTheme t : DataEaseTheme.values()) if (same(colors, t.palette())) return true;
        return same(colors, DataEaseLook.near(canvasStyle).colors());
    }

    private static boolean same(JsonNode colors, JsonNode others) {
        List<String> list = new ArrayList<>();
        others.forEach(c -> list.add(c.asText()));
        return same(colors, list);
    }

    private static boolean same(JsonNode colors, List<String> others) {
        if (colors.size() != others.size()) return false;
        for (int i = 0; i < colors.size(); i++)
            if (!java.util.Arrays.equals(
                    DataEaseTheme.rgb(colors.get(i).asText()), DataEaseTheme.rgb(others.get(i))))
                return false;
        return true;
    }

    /** Whether a number has the colour words have on some look. */
    private static boolean worded(String color) {
        int[] is = DataEaseTheme.rgb(color);
        for (DataEaseTheme t : DataEaseTheme.values())
            if (java.util.Arrays.equals(is, DataEaseTheme.rgb(t.colors().text()))) return true;
        return is == null;
    }

    private static int at(JsonNode axis, String id) {
        for (int i = 0; i < axis.size(); i++)
            if (id.equals(axis.get(i).path("id").asText())) return i;
        return -1;
    }

    private static String hex(String color) {
        int[] c = DataEaseTheme.rgb(color);
        return c == null ? color : String.format("#%02X%02X%02X", c[0], c[1], c[2]);
    }

    /**
     * Puts colours on a chart that had others, or none.
     *
     * @param was what {@link #read} says about it now; what is the same in both stays as it is
     */
    static void write(ObjectNode view, Paint was, Paint now, DataEaseLook look) {
        if (!(view.at("/customAttr/basicStyle") instanceof ObjectNode basic)) return;
        String from = was == null ? null : was.color();
        String to = now == null ? null : now.color();
        if (!java.util.Objects.equals(from, to)) whole(view, basic, to, look);
        Map<String, String> parts = now == null ? Map.of() : now.parts();
        // Entries for things the chart no longer shows would come back with them.
        boolean stale =
                parts.isEmpty()
                        && (!basic.path("seriesColor").isEmpty()
                                || !basic.path("subSeriesColor").isEmpty());
        if (!stale && parts.equals(was == null ? Map.of() : was.parts())) return;
        List<Measure> measures = measures(view);
        boolean dual = DataEaseDualAxis.is(view);
        boolean valued = shape(view).valued();
        ArrayNode left = basic.putArray("seriesColor");
        if (dual) {
            basic.putArray("subSeriesColor");
            basic.putArray("subColors").add(look.theme().colors().right());
        }
        parts.forEach(
                (part, ink) -> {
                    if (valued) {
                        entry(left, part, part, ink);
                        return;
                    }
                    int at = DataEaseReading.position(measures, part);
                    if (at < 0) return;
                    if (dual && at == 1) {
                        // The line has a list of its own, which the editor reads by its field.
                        basic.putArray("subColors").add(ink);
                        entry(basic.putArray("subSeriesColor"), id(view, "yAxisExt", 0), part, ink);
                    } else entry(left, id(view, "yAxis", at), part, ink);
                });
    }

    private static String id(JsonNode view, String axis, int at) {
        return view.path(axis).path(at).path("id").asText();
    }

    private static void entry(ArrayNode list, String id, String name, String ink) {
        list.addObject().put("id", id).put("name", name).put("color", ink);
    }

    private static void whole(ObjectNode view, ObjectNode basic, String color, DataEaseLook look) {
        if ("indicator".equals(view.path("type").asText())) {
            if (view.at("/customAttr/indicator") instanceof ObjectNode number)
                number.put("color", color == null ? look.theme().colors().text() : color);
            return;
        }
        DataEasePalette set = DataEasePalette.known(color);
        List<String> colors =
                new ArrayList<>(set == null ? look.colors() : set.colors(look.theme()));
        if (color != null && set == null) {
            colors.removeIf(c -> c.equalsIgnoreCase(color));
            colors.add(0, color);
        }
        ArrayNode list = basic.putArray("colors");
        colors.forEach(list::add);
    }

    /** Gives a chart the colours of the page. */
    static void follow(ObjectNode view, DataEaseLook look) {
        if (view.at("/customAttr/basicStyle") instanceof ObjectNode basic
                && !"indicator".equals(view.path("type").asText())) whole(view, basic, null, look);
    }

    static String kept(int charts) {
        return "有 " + charts + " 张图单独换过颜色，没有跟着变";
    }

    private static final List<String> KEPT =
            List.of("colors", "seriesColor", "subColors", "subSeriesColor");

    /** Gives a chart another look; colours somebody gave it alone stay. */
    static boolean keeping(
            ObjectNode view, JsonNode canvasStyle, DataEaseLook next, Runnable painting) {
        Paint own = read(view, canvasStyle);
        JsonNode had = view.at("/customAttr/basicStyle").deepCopy();
        JsonNode number = view.at("/customAttr/indicator/color");
        painting.run();
        if (own == null || !(view.at("/customAttr/basicStyle") instanceof ObjectNode basic))
            return false;
        if ("indicator".equals(view.path("type").asText())) {
            ((ObjectNode) view.at("/customAttr/indicator")).set("color", number);
            return true;
        }
        boolean right = had.path("subSeriesColor").size() > 0;
        for (String key : KEPT)
            if (had.has(key) && (right || !key.equals("subColors"))) basic.set(key, had.get(key));
        DataEasePalette set = DataEasePalette.known(own.color());
        // A set has colours of its own for a dark card.
        if (set != null) whole(view, basic, own.color(), next);
        else if (own.color() == null) whole(view, basic, null, next);
        return true;
    }
}
