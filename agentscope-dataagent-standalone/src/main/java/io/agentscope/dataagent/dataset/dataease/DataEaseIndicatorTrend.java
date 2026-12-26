package io.agentscope.dataagent.dataset.dataease;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.agentscope.dataagent.dataset.DatasetException;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Trend;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The self-report's own "indicator trend" chart: one cell per measure with its latest value, how
 * it compares with earlier periods and a small line below. All of its settings are native, so
 * people keep changing them in the editor.
 *
 * <p>The editor finds a cell's comparisons by measure id and splits the answer by position. A
 * measure DataEase silently drops therefore shifts every cell behind it, which is why {@link
 * #missing} exists.
 */
final class DataEaseIndicatorTrend {
    static final String TYPE = "indicator-trend";

    /** Big number: the last finished period, or everything within the chosen dates. */
    static final String LATEST = "latest";

    static final String TOTAL = "total";

    static final int MEASURES = 6;
    static final int COMPARES = 2;

    /** Rows of the page one line of cells takes. */
    static final int HEIGHT = 10;

    private static final int SECOND_LINE = 8;

    /** Cells narrower than this many columns write their comparisons below each other. */
    private static final int NARROW = 16;

    /** More rows of the page a line of cells takes when its comparisons stand below each other. */
    private static final int BELOW = 2;

    /** Days before the last one it is held against. */
    private static final int LATE_DAYS = 14;

    private static final String SETTINGS = "/customAttr/indicatorTrend";
    private static final String COMPARE = "__compare__";

    private static final Map<String, String> NAMES = new LinkedHashMap<>();
    private static final Map<String, List<String>> POSSIBLE =
            Map.of(
                    "day", List.of("day_mom", "month_yoy", "year_yoy"),
                    "month", List.of("month_mom", "year_yoy"),
                    "year", List.of("year_mom"));

    static {
        NAMES.put("day_mom", "日环比");
        NAMES.put("month_mom", "月环比");
        NAMES.put("year_mom", "年环比");
        NAMES.put("month_yoy", "月同比");
        NAMES.put("year_yoy", "年同比");
    }

    private DataEaseIndicatorTrend() {}

    static boolean is(String type) {
        return TYPE.equals(type);
    }

    static boolean is(JsonNode view) {
        return is(view.path("type").asText());
    }

    // ---- what can be asked for ----

    static String name(String compare) {
        return NAMES.getOrDefault(compare, compare);
    }

    /** Comparisons DataEase works out for dates grouped this way; none for weeks and quarters. */
    static List<String> possible(String granularity) {
        return POSSIBLE.getOrDefault(granularity == null ? "day" : granularity, List.of());
    }

    /**
     * The comparisons a chart starts with: those its data goes back far enough for.
     *
     * @param earliest first day with data, null while unknown
     * @param today the day the dashboard is made
     */
    static List<String> usual(String granularity, LocalDate earliest, LocalDate today) {
        return possible(granularity).stream()
                .filter(c -> covered(c, earliest, today))
                .limit(COMPARES)
                .toList();
    }

    /** Whether there is data from the period a comparison looks back to. */
    static boolean covered(String compare, LocalDate earliest, LocalDate today) {
        if (earliest == null) return true;
        LocalDate back =
                switch (compare) {
                    case "day_mom" -> today.minusDays(2);
                    case "month_yoy" -> today.minusDays(1).minusMonths(1);
                    case "month_mom" -> today.withDayOfMonth(1).minusMonths(2);
                    case "year_yoy" -> today.minusDays(1).minusYears(1);
                    default -> today.withDayOfYear(1).minusYears(2);
                };
        // A month or a year counts once its first day does not lie before the data by much.
        return "month_mom".equals(compare) || "year_mom".equals(compare)
                ? earliest.isBefore(back.plusMonths("month_mom".equals(compare) ? 1 : 12))
                : !earliest.isAfter(back);
    }

    /** What the big number shows, by any word people or the assistant use for it. */
    static String value(String wanted) {
        if (wanted == null || wanted.isBlank()) return LATEST;
        return switch (wanted.trim().toLowerCase(Locale.ROOT)) {
            case LATEST, "last", "最新", "最新一天", "最新一个月", "最新一年" -> LATEST;
            case TOTAL, "summary", "sum", "合计", "所选时间合计" -> TOTAL;
            default -> throw refused("value 只能是 latest（最新一期）或 total（所选时间合计）");
        };
    }

    /** A comparison by its name; "环比" and "同比" alone mean the usual one for these dates. */
    static String compare(String wanted, String granularity) {
        String w = wanted == null ? "" : wanted.trim().toLowerCase(Locale.ROOT);
        List<String> can = possible(granularity);
        if (can.isEmpty()) throw refused(coarse());
        for (Map.Entry<String, String> e : NAMES.entrySet())
            if (w.equals(e.getKey()) || w.equals(e.getValue())) {
                if (can.contains(e.getKey())) return e.getKey();
                throw refused(unit(granularity) + "看的指标趋势图没有" + e.getValue() + "，可选：" + names(can));
            }
        if (w.equals("mom") || w.equals("环比")) return can.get(0);
        if (w.equals("yoy") || w.equals("同比")) {
            if (can.size() > 1) return can.get(1);
            throw refused("按年看只有年环比，它就是和上一年比");
        }
        if (w.contains("week") || w.contains("周"))
            throw refused("自助报表没有周同比，做不到；" + unit(granularity) + "可选：" + names(can));
        throw refused("没有对比方式「" + wanted + "」，" + unit(granularity) + "可选：" + names(can));
    }

    /** The dates of a stored chart in the words of the spec. */
    static String granularity(JsonNode dimensions) {
        return switch (dimensions.path(0).path("dateStyle").asText("y_M_d")) {
            case "y_M_d" -> "day";
            case "y_M" -> "month";
            case "y" -> "year";
            case "y_Q" -> "quarter";
            default -> "week";
        };
    }

    /**
     * What the cells show after a change.
     *
     * @param value latest or total as asked for, null to keep
     * @param compares comparisons as asked for, null to keep, an empty list for none
     * @param was null for a new chart
     * @param regrouped whether the dates are grouped in another way now
     * @param usual comparisons this chart starts with
     */
    static Trend settle(
            String value,
            List<String> compares,
            Trend was,
            String granularity,
            boolean regrouped,
            List<String> usual) {
        if (possible(granularity).isEmpty()) throw refused(coarse());
        // A change about something else leaves alone what people set in the editor, a total next
        // to comparisons included.
        if (value == null && compares == null && was != null && !regrouped) return was;
        String shows = value == null && was != null ? was.value() : value(value);
        boolean asked = compares != null && !compares.isEmpty();
        if (TOTAL.equals(shows)) {
            if (asked)
                throw refused(
                        "大数看合计时不能同时放环比、同比：自助报表的对比只算最后一期，写在合计旁边会让人误以为合计在涨跌；要看对比请把 value 写成"
                                + " latest");
            return new Trend(TOTAL, List.of(), was == null ? null : was.notes());
        }
        java.util.Map<String, String> notes = was == null ? null : was.notes();
        if (compares != null) {
            List<String> out = new ArrayList<>();
            for (String c : compares) {
                String one = compare(c, granularity);
                if (!out.contains(one)) out.add(one);
            }
            if (out.size() > COMPARES)
                throw refused("每个指标最多放 " + COMPARES + " 个对比，再多就看不清了；请从" + names(out) + "里选两个");
            return new Trend(shows, out, notes);
        }
        if (was == null || TOTAL.equals(was.value())) return new Trend(shows, usual, notes);
        if (regrouped) return new Trend(shows, was.compares().isEmpty() ? List.of() : usual, notes);
        return new Trend(shows, was.compares(), notes);
    }

    /** The difference in words, for the report after a change. */
    static List<String> said(Trend was, Trend now) {
        List<String> out = new ArrayList<>();
        if (was == null) return out;
        if (!was.value().equals(now.value()))
            out.add(TOTAL.equals(now.value()) ? "大数改为所选时间的合计" : "大数改为最新一期");
        if (!was.compares().equals(now.compares()))
            out.add(
                    now.compares().isEmpty()
                            ? TOTAL.equals(now.value()) ? "去掉对比" : "不再显示对比"
                            : "对比改为" + names(now.compares()));
        return out;
    }

    static String names(List<String> compares) {
        return String.join("、", compares.stream().map(DataEaseIndicatorTrend::name).toList());
    }

    static String coarse() {
        return "指标趋势图只能按天、按月或按年看，自助报表算不出按周和按季的对比；想按周看走势可以另加一张折线图";
    }

    private static String unit(String granularity) {
        return switch (granularity == null ? "day" : granularity) {
            case "month" -> "按月";
            case "year" -> "按年";
            default -> "按天";
        };
    }

    /** Refuses a comparison the dataset has no earlier period for. */
    static void requireCovered(List<String> compares, LocalDate earliest, LocalDate today) {
        for (String c : compares)
            if (!covered(c, earliest, today))
                throw refused("数据从 " + earliest + " 才开始，还没有可以对比的" + before(c) + "，算不出" + name(c));
    }

    private static String before(String compare) {
        return switch (compare) {
            case "day_mom" -> "前一天";
            case "month_yoy" -> "上个月同一天";
            case "month_mom" -> "上一个整月";
            case "year_yoy" -> "去年同期";
            default -> "上一年";
        };
    }

    /**
     * What the title says about the big number, so that one day is never read as the whole.
     *
     * @param within the stretch of time a total covers
     */
    static String covers(Trend t, String granularity, Within within) {
        if (TOTAL.equals(t.value())) return within.total;
        return switch (granularity == null ? "day" : granularity) {
            case "month" -> "最新一个月";
            case "year" -> "最新一年";
            default -> "最新一天";
        };
    }

    /** What decides which dates a chart shows. */
    enum Within {
        PAGE("所选时间合计"),
        ALL("全部时间合计"),
        /** Its own condition, which the title names already. */
        OWN("合计");

        private final String total;

        Within(String total) {
            this.total = total;
        }
    }

    private static final List<String> COVERS =
            List.of("最新一天", "最新一个月", "最新一年", "所选时间合计", "全部时间合计", "合计");

    static String withCovers(String title, String covers) {
        String plain = withoutCovers(title);
        return plain.endsWith("）")
                ? plain.substring(0, plain.length() - 1) + "，" + covers + "）"
                : plain + "（" + covers + "）";
    }

    static String withoutCovers(String title) {
        String out = title;
        for (String c : COVERS)
            out =
                    out.replace("（" + c + "）", "")
                            .replace("（" + c + "，", "（")
                            .replace("，" + c + "）", "）");
        return out.trim();
    }

    // ---- what its numbers call for ----

    static final String UNEVEN = "周末比工作日少很多，周末和周一的日环比起伏大是正常的";
    static final String RELATIVE = "对比是相对变化：从 80% 到 90% 显示 12.50%，不是多了 10 个百分点";

    /**
     * @param percent measures whose values are shares between 0 and 1
     * @param uneven names of the cells that fall at weekends
     * @param notes the words behind a cell's question mark, by field
     */
    record Looks(Set<String> percent, List<String> uneven, Map<String, String> notes) {}

    /**
     * What to say about the numbers a chart shows.
     *
     * @param read columns and rows as {@link #answer} puts them
     */
    static Looks looks(DataEaseOutline.Item i, Map<String, Object> read) {
        Set<String> percent = new HashSet<>();
        List<String> uneven = new ArrayList<>();
        Map<String, String> notes = new LinkedHashMap<>();
        List<?> rows = read.get("rows") instanceof List<?> l ? l : List.of();
        List<String> compares = i.trend() == null ? List.of() : i.trend().compares();
        for (int m = 0; m < i.measures().size(); m++) {
            DataEaseDashboardSpec.Measure measure = i.measures().get(m);
            List<Double> values = new ArrayList<>();
            double[] sum = new double[2];
            int[] days = new int[2];
            for (Object r : rows) {
                if (!(r instanceof List<?> row) || row.size() <= m + 1) continue;
                if (!(row.get(m + 1) instanceof Number n)) continue;
                values.add(n.doubleValue());
                LocalDate day = DataEaseDateLink.day(String.valueOf(row.get(0)));
                if (day == null) continue;
                int weekend = day.getDayOfWeek().getValue() > 5 ? 1 : 0;
                sum[weekend] += n.doubleValue();
                days[weekend]++;
            }
            boolean ratio = DataEaseFieldRules.ratio(measure.field());
            if (ratio && !values.isEmpty() && values.stream().allMatch(v -> v >= 0 && v <= 1))
                percent.add(measure.field());
            boolean falls =
                    "day".equals(i.granularity())
                            && compares.contains("day_mom")
                            && days[0] >= 5
                            && days[1] >= 2
                            && sum[1] / days[1] * 2 < sum[0] / days[0];
            if (falls) {
                uneven.add(DataEaseReading.key(measure));
                notes.put(measure.field(), UNEVEN);
            } else if (percent.contains(measure.field()) && !compares.isEmpty())
                notes.put(measure.field(), RELATIVE);
        }
        return new Looks(percent, uneven, notes);
    }

    /** Whether the last day looks as if its data were still coming in. */
    private static boolean late(List<Double> values) {
        int last = values.size() - 1;
        if (last < LATE_DAYS / 2 || values.get(last) == null) return false;
        double least = Double.MAX_VALUE;
        int seen = 0;
        for (int i = Math.max(0, last - LATE_DAYS); i < last; i++)
            if (values.get(i) != null) {
                least = Math.min(least, values.get(i));
                seen++;
            }
        return seen >= LATE_DAYS / 2 && values.get(last) * 2 < least;
    }

    // ---- DataEase's own settings ----

    /** The editor starts this chart from the same settings as an indicator card, plus its own. */
    static JsonNode template(JsonNode card) {
        ((ObjectNode) card.path("view")).put("type", TYPE);
        ObjectNode component = (ObjectNode) card.path("component");
        component.put("innerType", TYPE);
        if (component.has("icon")) component.put("icon", TYPE);
        for (String key : List.of("name", "label"))
            if (component.has(key)) component.put(key, "指标趋势图");
        ((ObjectNode) card.at("/view/customAttr")).set("indicatorTrend", settings());
        return card;
    }

    private static ObjectNode settings() {
        ObjectNode out = JsonNodeFactory.instance.objectNode();
        out.put("chartType", "small-trend-vertical");
        out.put("trendEnabled", true);
        out.put("valueMode", "latest");
        ObjectNode layout = out.putObject("layout");
        layout.put("quickLayout", 0);
        layout.put("perRow", 4);
        layout.put("separatorMode", "line");
        layout.put("separatorColor", DataEaseTheme.LIGHT.separator());
        layout.put("blockBackgroundColor", "rgba(31, 35, 41, 0.05)");
        ObjectNode content = out.putObject("indicatorContent");
        content.put("mainSubLayout", "vertical");
        content.put("nameValuePosition", "top-bottom");
        content.put("contentPosition", "left");
        content.put("contentAlign", "left");
        content.put("rowSpacing", 4);
        content.put("showName", true);
        content.putObject("remarks");
        ObjectNode font = content.putObject("fontSetting");
        font.put("enable", false);
        font(font, "name", 12, false);
        font(font, "value", 26, true);
        ObjectNode sub = out.putObject("subIndicator");
        sub.put("enable", true);
        sub.put("arrangement", "horizontal");
        sub.put("layoutMode", "average");
        sub.putNull("perRow");
        sub.put("spacing", 16);
        sub.put("mainSpacing", 4);
        sub.put("fontEnable", false);
        font(sub, "name", 12, false);
        font(sub, "value", 12, false);
        sub.put("nameValuePosition", "left-right");
        sub.put("nameValueAlign", "compact");
        sub.put("showName", true);
        sub.put("showSeparator", false);
        sub.put("separatorColor", DataEaseTheme.LIGHT.separator());
        sub.put("showBackground", false);
        sub.put("backgroundColor", "rgba(31, 35, 41, 0.05)");
        sub.putObject("perQuota");
        ObjectNode label = out.putObject("trendLabel");
        label.put("show", false);
        label.put("showAll", false);
        label.put("allowOverlap", false);
        label.put("fontSize", 12);
        label.put("color", "");
        label.put("isBolder", false);
        label.put("isItalic", false);
        return out;
    }

    private static void font(ObjectNode at, String what, int size, boolean bold) {
        at.put(what + "FontSize", size);
        at.put(what + "Bold", bold);
        at.put(what + "Italic", false);
    }

    /** A stored chart's settings in the platform's words. */
    static Trend read(JsonNode view) {
        if (!is(view)) return null;
        JsonNode s = view.at(SETTINGS);
        List<String> compares = new ArrayList<>();
        if (s.at("/subIndicator/enable").asBoolean(true))
            // What the first cell compares with stands for all; the platform never mixes them.
            for (JsonNode f : view.path("yAxis")) {
                for (JsonNode c : compares(s, f.path("id").asText())) compares.add(c.asText());
                if (!compares.isEmpty()) break;
            }
        Map<String, String> notes = new LinkedHashMap<>();
        for (JsonNode f : view.path("yAxis")) {
            String text = note(s.at("/indicatorContent/remarks").path(f.path("id").asText()));
            if (ours(text)) notes.put(f.path("name").asText(), text);
        }
        return new Trend(
                "summary".equals(s.path("valueMode").asText()) ? TOTAL : LATEST, compares, notes);
    }

    private static JsonNode compares(JsonNode settings, String measure) {
        return settings.path("subIndicator").path("perQuota").path(measure).path("compares");
    }

    /**
     * Stores what the cells show. Measures that were there keep comparisons people gave them in
     * the editor unless the change is about comparisons.
     *
     * @param was the settings before, null for a new chart
     */
    static void write(ObjectNode view, Trend was, Trend now) {
        if (!(view.at(SETTINGS) instanceof ObjectNode s)) return;
        s.put("valueMode", TOTAL.equals(now.value()) ? "summary" : "latest");
        ObjectNode sub =
                s.get("subIndicator") instanceof ObjectNode o ? o : s.putObject("subIndicator");
        boolean same = was != null && was.compares().equals(now.compares());
        JsonNode had = sub.path("perQuota").deepCopy();
        ObjectNode each = sub.putObject("perQuota");
        Set<String> ids = new HashSet<>();
        for (JsonNode f : view.path("yAxis")) {
            String id = f.path("id").asText();
            ids.add(id);
            if (same && had.has(id)) {
                each.set(id, had.get(id));
                continue;
            }
            if (now.compares().isEmpty()) continue;
            ArrayNode list = each.putObject(id).putArray("compares");
            now.compares().forEach(list::add);
        }
        if (!now.compares().isEmpty()) sub.put("enable", true);
        if (s.at("/indicatorContent/remarks") instanceof ObjectNode remarks) {
            List<String> gone = new ArrayList<>();
            remarks.fieldNames().forEachRemaining(gone::add);
            gone.removeAll(ids);
            remarks.remove(gone);
        }
        remark(view, now.notes());
    }

    /** The words behind a cell's question mark. */
    private static void remark(ObjectNode view, Map<String, String> byField) {
        if (!(view.at(SETTINGS + "/indicatorContent/remarks") instanceof ObjectNode remarks))
            return;
        for (JsonNode f : view.path("yAxis")) {
            String text = byField.get(f.path("name").asText());
            String id = f.path("id").asText();
            String had = note(remarks.path(id));
            // What people wrote themselves stays.
            if (!had.isBlank() && !ours(had)) continue;
            if (text != null) remarks.put(id, text);
            else remarks.remove(id);
        }
    }

    private static boolean ours(String remark) {
        return UNEVEN.equals(remark) || RELATIVE.equals(remark);
    }

    private static String note(JsonNode remark) {
        return remark.isObject() ? remark.path("text").asText("") : remark.asText("");
    }

    /** The settings that name a measure by id, for a measure that got another one. */
    static void follow(JsonNode view, String from, String to) {
        for (String at : List.of("/subIndicator/perQuota", "/indicatorContent/remarks"))
            if (view.at(SETTINGS + at) instanceof ObjectNode o && o.has(from))
                o.set(to, o.remove(from));
    }

    /** Cells next to each other as the page draws them, 1 for any other chart. */
    static int cells(JsonNode view) {
        if (!is(view)) return 1;
        int perRow = view.at(SETTINGS + "/layout/perRow").asInt(4);
        return Math.max(1, Math.min(perRow, view.path("yAxis").size()));
    }

    /**
     * Rows of the page the chart needs.
     *
     * @param across cells on the whole line of the page, those of its neighbours included
     */
    static int height(JsonNode view, int across) {
        int lines = Math.max(1, (view.path("yAxis").size() + cells(view) - 1) / cells(view));
        int height = HEIGHT + SECOND_LINE * (lines - 1);
        return narrow(DataEaseDashboardDesigner.GRID, across) ? height + BELOW * lines : height;
    }

    private static boolean narrow(int width, int cells) {
        return width < NARROW * cells;
    }

    /** One line up to five cells, two lines of three for six. */
    static void lines(ObjectNode view) {
        int n = view.path("yAxis").size();
        if (view.at(SETTINGS + "/layout") instanceof ObjectNode layout)
            // Four is what the editor starts with, also for fewer cells.
            layout.put("perRow", n > 5 ? (n + 1) / 2 : Math.max(4, n));
    }

    /** Comparisons go below each other where a cell has no room for two of them. */
    static void fit(ObjectNode view, JsonNode component) {
        if (!(view.at(SETTINGS + "/subIndicator") instanceof ObjectNode sub)) return;
        int width = component.path("sizeX").asInt(DataEaseDashboardDesigner.GRID);
        sub.put("arrangement", narrow(width, cells(view)) ? "vertical" : "horizontal");
    }

    // ---- reading its data ----

    /**
     * The request behind the cells, as the self-report's page sends it: a line per measure and one
     * per comparison.
     */
    static ObjectNode lines(JsonNode request) {
        ObjectNode out = bare(request);
        ArrayNode y = request.path("yAxis").deepCopy();
        JsonNode date = request.path("xAxis").path(0).path("id");
        for (JsonNode f : request.path("yAxis"))
            for (JsonNode c : compares(request.at(SETTINGS), f.path("id").asText())) {
                if (!NAMES.containsKey(c.asText())) continue;
                ObjectNode compared = f.deepCopy();
                compared.put("chartShowName", key(c.asText(), f.path("id").asText()));
                ObjectNode calc = compared.putObject("compareCalc");
                calc.put("type", c.asText());
                calc.set("field", date);
                calc.put("resultData", "percent");
                y.add(compared);
            }
        out.set("yAxis", y);
        out.put("type", "line");
        out.put("render", "antv");
        return out;
    }

    /** The second request of a chart that shows totals; null for any other. */
    static ObjectNode totals(JsonNode request) {
        if (!summary(request)) return null;
        ObjectNode out = bare(request);
        out.putArray("xAxis");
        out.set("yAxis", request.path("yAxis").deepCopy());
        out.put("type", "indicator");
        out.put("render", "custom");
        return out;
    }

    static boolean summary(JsonNode view) {
        return "summary".equals(view.at(SETTINGS + "/valueMode").asText());
    }

    private static ObjectNode bare(JsonNode request) {
        ObjectNode out = request.deepCopy();
        for (String slot : List.of("xAxisExt", "yAxisExt", "extBubble", "extLabel", "extTooltip"))
            out.putArray(slot);
        return out;
    }

    private static String key(String compare, String measure) {
        return COMPARE + compare + "__" + measure;
    }

    /**
     * Puts the answers into the chart's columns and rows, by measure and not by position.
     *
     * @param lines data of {@link #lines}
     * @param totals data of {@link #totals}, null without one
     */
    static void answer(JsonNode view, JsonNode lines, JsonNode totals, Map<String, Object> out) {
        Map<String, Map<String, Object>> byLine = new LinkedHashMap<>();
        List<String> dates = new ArrayList<>();
        for (JsonNode p : lines.path("data")) {
            String date = p.path("name").asText();
            if (dates.isEmpty() || !dates.get(dates.size() - 1).equals(date))
                if (!dates.contains(date)) dates.add(date);
            byLine.computeIfAbsent(line(p), k -> new LinkedHashMap<>())
                    .put(date, p.path("value").isNumber() ? p.path("value").doubleValue() : null);
        }
        List<Map<String, Object>> columns = new ArrayList<>();
        Map<String, Object> date = new LinkedHashMap<>();
        date.put("label", view.at("/xAxis/0/name").asText());
        date.put("role", "dimension");
        columns.add(date);
        List<Map<String, Object>> cells = new ArrayList<>();
        List<Map<String, Object>> values = new ArrayList<>();
        int at = 0;
        for (JsonNode f : view.path("yAxis")) {
            String id = f.path("id").asText();
            String label = f.path("chartShowName").asText("");
            Map<String, Object> column = new LinkedHashMap<>();
            column.put("label", label.isBlank() ? f.path("name").asText() : label);
            column.put("role", "measure");
            columns.add(column);
            values.add(byLine.getOrDefault(id, Map.of()));
            Map<String, Object> cell = new LinkedHashMap<>();
            List<Map<String, Object>> compares = new ArrayList<>();
            for (JsonNode c : compares(view.at(SETTINGS), id)) {
                if (!NAMES.containsKey(c.asText())) continue;
                Map<String, Object> compared = byLine.getOrDefault(key(c.asText(), id), Map.of());
                Map<String, Object> one = new LinkedHashMap<>();
                one.put("kind", c.asText());
                one.put("label", name(c.asText()));
                one.put("points", dates.stream().map(compared::get).toList().toArray());
                compares.add(one);
            }
            cell.put("compares", compares);
            boolean days = "day".equals(granularity(view.path("xAxis")));
            Map<String, Object> own = values.get(at);
            if (days && late(dates.stream().map(day -> (Double) own.get(day)).toList()))
                cell.put("late", true);
            if (totals != null) {
                JsonNode sum = totals.path("series").path(at).path("data").path(0);
                cell.put("total", sum.isNumber() ? sum.doubleValue() : null);
            }
            cells.add(cell);
            at++;
        }
        List<List<Object>> rows = new ArrayList<>();
        for (String d : dates) {
            List<Object> row = new ArrayList<>();
            row.add(d);
            for (Map<String, Object> v : values) row.add(v.get(d));
            rows.add(row);
        }
        out.put("columns", columns);
        out.put("rows", rows);
        out.put("total", (long) rows.size());
        out.put("cells", cells);
    }

    /** Which line a point belongs to: the measure's id, or the key of one of its comparisons. */
    private static String line(JsonNode point) {
        String category = point.path("category").asText("");
        return category.startsWith(COMPARE) ? category : point.at("/quotaList/0/id").asText();
    }

    /**
     * Measures whose line did not come back although others did: the editor would show their
     * neighbours' numbers under their names.
     */
    static List<String> missing(JsonNode view, JsonNode lines) {
        if (lines.path("data").isEmpty()) return Collections.emptyList();
        Set<String> came = new HashSet<>();
        for (JsonNode p : lines.path("data")) came.add(line(p));
        List<String> out = new ArrayList<>();
        for (JsonNode f : view.path("yAxis")) {
            String id = f.path("id").asText();
            boolean whole = came.contains(id);
            for (JsonNode c : compares(view.at(SETTINGS), id))
                whole &= !NAMES.containsKey(c.asText()) || came.contains(key(c.asText(), id));
            if (!whole) {
                String label = f.path("chartShowName").asText("");
                out.add(label.isBlank() ? f.path("name").asText() : label);
            }
        }
        return out;
    }

    /** What a page needs to draw the cells besides their data. */
    static Map<String, Object> drawn(JsonNode view) {
        Map<String, Object> out = new LinkedHashMap<>();
        JsonNode s = view.at(SETTINGS);
        out.put("value", summary(view) ? TOTAL : LATEST);
        out.put("perRow", Math.max(1, s.at("/layout/perRow").asInt(4)));
        out.put("stacked", "vertical".equals(s.at("/subIndicator/arrangement").asText()));
        out.put(
                "separator",
                "line".equals(s.at("/layout/separatorMode").asText("line"))
                        ? s.at("/layout/separatorColor").asText("")
                        : "");
        List<String> notes = new ArrayList<>();
        List<Integer> percent = new ArrayList<>();
        for (JsonNode f : view.path("yAxis")) {
            notes.add(note(s.at("/indicatorContent/remarks").path(f.path("id").asText())));
            JsonNode format = f.path("formatterCfg");
            percent.add(
                    "percent".equals(format.path("type").asText())
                            ? (Integer) format.path("decimalCount").asInt(2)
                            : null);
        }
        out.put("notes", notes);
        out.put("percent", percent);
        return out;
    }

    private static DatasetException refused(String why) {
        return new DatasetException(why, 400);
    }
}
