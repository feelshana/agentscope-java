/*
 * Copyright 2024-2026 the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.agentscope.dataagent.dataset.dataease;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.agentscope.dataagent.dataset.DatasetException;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * The looks a whole page can have. A look is nothing but colours in DataEase's own settings:
 * fields, titles, conditions and positions stay as they are, and people can still change every
 * colour in the editor. The look of a stored page is told by its background, so no mark of ours is
 * left on it.
 */
enum DataEaseTheme {
    LIGHT(
            "light",
            "简洁白",
            new Colors(
                    "rgba(240, 242, 245, 1)",
                    "#FFFFFF",
                    "#FFFFFF",
                    "#1F2329",
                    "#8F959E",
                    "#1F2329",
                    "#63686C",
                    "#8F959E",
                    "#3370FF",
                    "#EAEDF1",
                    "#EBEDF0",
                    "#F5F6F7",
                    "#F9FAFB",
                    "#FFFFFF",
                    "#FFFFFF",
                    "#1F2329",
                    "#BBBFC4",
                    "#3370FF",
                    "rgba(0, 0, 0, 0.15)",
                    "#D9780F",
                    "#C2255C",
                    "#63686C"),
            // Neighbours stay apart for people who cannot tell red from green, and every colour
            // shows on a white card; the editor's own cyan and mint next to it do not.
            List.of(
                    "#3D7BF7", "#17B3A6", "#F2A03D", "#8064E8", "#E8697D", "#4FA8E0", "#7FAE3F",
                    "#76839B", "#C07A3A")),
    BLUE(
            "blue",
            "商务蓝",
            new Colors(
                    "rgba(234, 241, 251, 1)",
                    "#FFFFFF",
                    "#1F4E9C",
                    "#FFFFFF",
                    "#C9D8F2",
                    "#1F2329",
                    "#63686C",
                    "#8F959E",
                    "#1F5FBF",
                    "#E3EAF4",
                    "#E1E9F5",
                    "#EAF1FB",
                    "#F6F9FD",
                    "#FFFFFF",
                    "#FFFFFF",
                    "#1F2329",
                    "#BFD0EA",
                    "#4C8DF6",
                    "rgba(0, 0, 0, 0.15)",
                    "#D9780F",
                    "#C2255C",
                    "#63686C"),
            List.of(
                    "#1F5FBF", "#2BA7B8", "#E8982E", "#6C63C7", "#D9573F", "#5AA6E6", "#8A9A3B",
                    "#6B7A99", "#C9A227")),
    DARK(
            "dark",
            "深色",
            new Colors(
                    "rgba(17, 24, 39, 1)",
                    "#1B2436",
                    "#1B2436",
                    "#E6EBF5",
                    "#8592A8",
                    "#E6EBF5",
                    "#A9B4C8",
                    "#8592A8",
                    "#4C80F0",
                    "#2C384F",
                    "#2C384F",
                    "#243049",
                    "#202B40",
                    "#2A364D",
                    "#243049",
                    "#E6EBF5",
                    "#3C4A66",
                    "#3D6FE0",
                    "rgba(255, 255, 255, 0.2)",
                    "#F2B04A",
                    "#FF7AA8",
                    "#A9B4C8"),
            List.of(
                    "#4C80F0", "#35C2A5", "#F2B04A", "#A58BFA", "#F0716B", "#4FC3F7", "#E27BB1",
                    "#A9B665", "#8E9BB8"));

    /**
     * @param page behind the cards
     * @param header card of the title and of the date filter beside it
     * @param text titles and values on a card
     * @param label axis, legend and data label text
     * @param line axes and grid lines
     * @param edge borders inside tables
     * @param head table header
     * @param stripe every other table row
     * @param tooltip box shown over a chart
     * @param input box of a filter
     * @param right line read on the right value axis
     * @param target line at a number people set, average line at an average
     */
    record Colors(
            String page,
            String card,
            String header,
            String title,
            String subtitle,
            String text,
            String label,
            String muted,
            String accent,
            String line,
            String edge,
            String head,
            String stripe,
            String tooltip,
            String input,
            String inputText,
            String inputBorder,
            String button,
            String scroll,
            String right,
            String target,
            String average) {}

    private static final double READABLE = 3;

    private static final Pattern COLOR =
            Pattern.compile("(?<![-\\w])color:\\s*([^;\"']+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern RGB =
            Pattern.compile(
                    "rgba?\\(\\s*(\\d+)\\s*,\\s*(\\d+)\\s*,\\s*(\\d+)\\s*(?:,\\s*([\\d.]+)\\s*)?\\)");

    private final String id;
    private final String label;
    private final Colors colors;
    private final List<String> palette;

    /** Colours of its charts, in the order they are used. */
    List<String> palette() {
        return palette;
    }

    DataEaseTheme(String id, String label, Colors colors, List<String> palette) {
        this.id = id;
        this.label = label;
        this.colors = colors;
        this.palette = palette;
    }

    String id() {
        return id;
    }

    String label() {
        return label;
    }

    Colors colors() {
        return colors;
    }

    /** Thin lines inside a card; the editor's own grey is glaring on a dark one. */
    String separator() {
        return this == DARK ? "rgba(255, 255, 255, 0.16)" : "#dee0e3";
    }

    /** The look asked for by id or by its Chinese name; light when nothing is asked for. */
    static DataEaseTheme named(String wanted) {
        if (wanted == null || wanted.isBlank()) return LIGHT;
        String w = wanted.trim();
        for (DataEaseTheme t : values())
            if (t.id.equalsIgnoreCase(w) || t.label.equals(w)) return t;
        throw new DatasetException(
                "没有外观「"
                        + w
                        + "」，theme 可选："
                        + String.join(
                                "、",
                                Stream.of(values()).map(t -> t.id + "（" + t.label + "）").toList())
                        + "；想换图的配色写 palette，可选："
                        + DataEasePalette.choices(),
                400);
    }

    /** The look of a stored page; null when people gave it a background of their own. */
    static DataEaseTheme of(JsonNode canvasStyle) {
        int[] page = rgb(background(canvasStyle));
        if (page == null) return null;
        for (DataEaseTheme t : values())
            if (java.util.Arrays.equals(rgb(t.colors.page), page)) return t;
        return null;
    }

    /** The look new charts take on this page: its own, else the one its background is closest to. */
    static DataEaseTheme near(JsonNode canvasStyle) {
        DataEaseTheme own = of(canvasStyle);
        if (own != null) return own;
        int[] page = rgb(background(canvasStyle));
        return page != null && luminance(page) < 0.2 ? DARK : LIGHT;
    }

    static String background(JsonNode canvasStyle) {
        String color = canvasStyle.path("backgroundColor").asText("");
        return color.isBlank() ? canvasStyle.at("/dashboard/backgroundColor").asText("") : color;
    }

    // ---- painting ----

    /** The page behind the cards, and what the editor gives to anything people add later. */
    void paintCanvas(ObjectNode style, List<String> charts) {
        style.put("backgroundColor", colors.page);
        style.put("backgroundColorSelect", true);
        style.put("backgroundType", "backgroundColor");
        if (style.get("dashboard") instanceof ObjectNode d)
            d.put("themeColor", this == DARK ? "dark" : "light");
        if (!(style.get("component") instanceof ObjectNode c)) return;
        set(c, "chartTitle/color", colors.text);
        set(c, "chartCommonStyle/backgroundColor", solid(colors.card));
        palette(c, "chartColor/basicStyle", charts);
        set(c, "chartColor/basicStyle/tableBorderColor", colors.edge);
        set(c, "chartColor/basicStyle/tableScrollBarColor", colors.scroll);
        for (String part : List.of("tableHeader", "tableHeaderCorner", "tableHeaderCol")) {
            set(c, "chartColor/tableHeader/" + part + "BgColor", colors.head);
            set(c, "chartColor/tableHeader/" + part + "FontColor", colors.text);
        }
        set(c, "chartColor/tableCell/tableItemBgColor", colors.card);
        set(c, "chartColor/tableCell/tableItemSubBgColor", colors.stripe);
        set(c, "chartColor/tableCell/tableFontColor", colors.text);
        for (String part : List.of("labelColor", "titleColor", "color"))
            set(c, "filterStyle/" + part, colors.text);
        set(c, "filterStyle/text", colors.inputText);
        set(c, "filterStyle/borderColor", colors.inputBorder);
        set(c, "filterStyle/bgColor", colors.input);
        set(c, "tabStyle/headFontColor", colors.label);
        set(c, "tabStyle/headFontActiveColor", colors.text);
    }

    /**
     * One chart with its card.
     *
     * @param charts the colours charts take on this page
     */
    void paintChart(ObjectNode view, ObjectNode component, List<String> charts) {
        card(component, colors.card);
        String type = view.path("type").asText();
        palette(view, "customAttr/basicStyle", charts);
        set(view, "customAttr/label/color", colors.label);
        for (JsonNode one : view.at("/customAttr/label/seriesLabelFormatter"))
            if (one instanceof ObjectNode o && o.has("color")) o.put("color", colors.label);
        set(view, "customAttr/tooltip/color", colors.label);
        set(view, "customAttr/tooltip/backgroundColor", colors.tooltip);
        set(view, "customStyle/text/color", colors.text);
        set(view, "customStyle/legend/color", colors.label);
        for (String axis : List.of("xAxis", "yAxis", "yAxisExt", "misc")) {
            set(view, "customStyle/" + axis + "/color", colors.label);
            set(view, "customStyle/" + axis + "/axisLabel/color", colors.label);
            set(view, "customStyle/" + axis + "/axisLine/lineStyle/color", colors.line);
            set(view, "customStyle/" + axis + "/splitLine/lineStyle/color", colors.line);
        }
        if (DataEaseDualAxis.is(type)
                && view.at("/customAttr/basicStyle") instanceof ObjectNode b) {
            b.putArray("subColors").add(colors.right);
            if (b.path("subSeriesColor").size() > 0) b.putArray("subSeriesColor");
        }
        for (JsonNode one : view.at("/senior/assistLineCfg/assistLine"))
            if (one instanceof ObjectNode line) {
                int[] is = rgb(line.path("color").asText());
                // A colour people gave a line means something to them.
                for (DataEaseTheme t : values()) {
                    if (is != null && same(is, t.colors.target)) line.put("color", colors.target);
                    if (is != null && same(is, t.colors.average)) line.put("color", colors.average);
                }
            }
        if ("indicator".equals(type)) {
            set(view, "customAttr/indicator/color", colors.text);
            set(view, "customAttr/indicator/suffixColor", colors.muted);
            if (view.at("/customAttr/indicatorName/show").asBoolean())
                set(view, "customAttr/indicatorName/color", colors.label);
        }
        if (DataEaseIndicatorTrend.is(type))
            for (String at : List.of("layout", "subIndicator"))
                if (view.at("/customAttr/indicatorTrend/" + at) instanceof ObjectNode o)
                    for (DataEaseTheme t : values())
                        if (t.separator().equals(o.path("separatorColor").asText()))
                            o.put("separatorColor", separator());
        if (!type.startsWith("table")) return;
        set(view, "customAttr/basicStyle/tableBorderColor", colors.edge);
        set(view, "customAttr/basicStyle/tableScrollBarColor", colors.scroll);
        set(view, "customAttr/tableHeader/tableHeaderBgColor", colors.head);
        set(view, "customAttr/tableHeader/tableHeaderFontColor", colors.text);
        if ("table-pivot".equals(type))
            for (String part : List.of("tableHeaderCorner", "tableHeaderCol")) {
                set(view, "customAttr/tableHeader/" + part + "BgColor", colors.head);
                set(view, "customAttr/tableHeader/" + part + "FontColor", colors.text);
            }
        set(view, "customAttr/tableCell/tableFontColor", colors.text);
        set(view, "customAttr/tableCell/tableItemBgColor", colors.card);
        set(view, "customAttr/tableCell/tableItemSubBgColor", colors.stripe);
    }

    /**
     * A text of the page. Words in one of our colours take the new one; a colour people picked
     * stays as long as it can still be read.
     *
     * @param header whether it is the title card
     */
    void paintText(ObjectNode component, boolean header) {
        ObjectNode bg = component.get("commonBackground") instanceof ObjectNode o ? o : null;
        boolean boxed = bg != null && bg.path("backgroundColorSelect").asBoolean();
        String behind = colors.page;
        if (boxed && (header || ours(bg.path("backgroundColor").asText()))) {
            behind = header ? colors.header : colors.card;
            bg.put("backgroundColor", solid(behind));
        } else if (boxed) behind = bg.path("backgroundColor").asText();
        if (!(component.get("propValue") instanceof ObjectNode prop)) return;
        String html = prop.path("textValue").asText();
        Matcher m = COLOR.matcher(html);
        StringBuilder out = new StringBuilder();
        boolean colored = false;
        while (m.find()) {
            colored = true;
            String next = word(m.group(1).trim(), behind, header);
            m.appendReplacement(out, Matcher.quoteReplacement("color: " + next));
        }
        m.appendTail(out);
        String main = header ? colors.title : colors.text;
        if (!colored && !html.isBlank() && !readable("#000000", behind))
            out = new StringBuilder("<div style=\"color: " + main + ";\">" + html + "</div>");
        if (!html.contentEquals(out)) prop.put("textValue", out.toString());
    }

    private String word(String color, String behind, boolean header) {
        int[] is = rgb(color);
        if (is == null) return color;
        for (DataEaseTheme t : values()) {
            Colors c = t.colors;
            if (header) {
                if (same(is, c.title)) return colors.title;
                if (same(is, c.subtitle)) return colors.subtitle;
            } else {
                if (same(is, c.text)) return colors.text;
                if (same(is, c.muted)) return colors.muted;
                if (same(is, c.accent)) return colors.accent;
            }
        }
        if (readable(color, behind)) return color;
        return header ? colors.title : colors.text;
    }

    /**
     * A query component. DataEase keeps its colours in a view of the same id; pages we made before
     * there were looks have none.
     *
     * @param header whether it stands beside the title
     */
    void paintQuery(ObjectNode view, ObjectNode component, boolean header) {
        card(component, header ? colors.header : colors.card);
        ObjectNode style = at(view, "customStyle/component");
        String label = header ? colors.title : colors.text;
        style.put("labelColor", label);
        style.put("titleColor", label);
        style.put("text", colors.inputText);
        style.put("textColorShow", true);
        style.put("bgColorShow", true);
        style.put("bgColor", colors.input);
        style.put("borderShow", true);
        style.put("borderColor", colors.inputBorder);
        style.put("btnColor", colors.button);
        style.put("labelColorBtn", "#FFFFFF");
    }

    /** Tabs and groups: only the box and the tab names, what is inside is painted by itself. */
    void paintContainer(ObjectNode component) {
        if (ours(component.at("/commonBackground/backgroundColor").asText()))
            card(component, colors.card);
        if (!(component.get("style") instanceof ObjectNode style)) return;
        if (style.has("headFontColor")) style.put("headFontColor", colors.label);
        if (style.has("headFontActiveColor")) style.put("headFontActiveColor", colors.text);
    }

    // ---- helpers ----

    private static void card(ObjectNode component, String color) {
        if (component.get("commonBackground") instanceof ObjectNode bg
                && bg.path("backgroundColorSelect").asBoolean(true))
            bg.put("backgroundColor", solid(color));
    }

    private static void palette(ObjectNode root, String path, List<String> charts) {
        if (!(root.at("/" + path) instanceof ObjectNode basic)) return;
        ArrayNode list = basic.putArray("colors");
        charts.forEach(list::add);
        // Colours given to single series would outlive the change.
        if (basic.path("seriesColor").size() > 0) basic.putArray("seriesColor");
    }

    /** Sets a colour the settings already have; nothing is added that DataEase did not put there. */
    private static void set(ObjectNode root, String path, String color) {
        int cut = path.lastIndexOf('/');
        if (root.at("/" + path.substring(0, cut)) instanceof ObjectNode parent
                && parent.has(path.substring(cut + 1))) parent.put(path.substring(cut + 1), color);
    }

    private static ObjectNode at(ObjectNode root, String path) {
        ObjectNode now = root;
        for (String key : path.split("/"))
            now = now.get(key) instanceof ObjectNode o ? o : now.putObject(key);
        return now;
    }

    private static boolean ours(String color) {
        int[] is = rgb(color);
        if (is == null) return false;
        for (DataEaseTheme t : values())
            if (same(is, t.colors.card) || same(is, t.colors.header)) return true;
        return false;
    }

    private static boolean same(int[] is, String color) {
        return java.util.Arrays.equals(is, rgb(color));
    }

    static String solid(String hex) {
        int[] c = rgb(hex);
        return "rgba(" + c[0] + ", " + c[1] + ", " + c[2] + ", 1)";
    }

    /** Red, green and blue of a colour as DataEase writes them; null for anything else. */
    static int[] rgb(String color) {
        if (color == null) return null;
        String c = color.trim();
        Matcher m = RGB.matcher(c);
        if (m.matches())
            return new int[] {
                Integer.parseInt(m.group(1)),
                Integer.parseInt(m.group(2)),
                Integer.parseInt(m.group(3))
            };
        if (!c.matches("#([0-9a-fA-F]{3}|[0-9a-fA-F]{6}|[0-9a-fA-F]{8})")) return null;
        String hex =
                c.length() == 4
                        ? ""
                                + c.charAt(1)
                                + c.charAt(1)
                                + c.charAt(2)
                                + c.charAt(2)
                                + c.charAt(3)
                                + c.charAt(3)
                        : c.substring(1, 7);
        int v = Integer.parseInt(hex, 16);
        return new int[] {v >> 16, v >> 8 & 255, v & 255};
    }

    static boolean readable(String text, String behind) {
        int[] a = rgb(text);
        int[] b = rgb(behind);
        if (a == null || b == null) return true;
        double x = luminance(a);
        double y = luminance(b);
        return (Math.max(x, y) + 0.05) / (Math.min(x, y) + 0.05) >= READABLE;
    }

    private static double luminance(int[] c) {
        double[] w = {0.2126, 0.7152, 0.0722};
        double sum = 0;
        for (int i = 0; i < 3; i++) {
            double v = c[i] / 255.0;
            sum += w[i] * (v <= 0.04045 ? v / 12.92 : Math.pow((v + 0.055) / 1.055, 2.4));
        }
        return sum;
    }
}
