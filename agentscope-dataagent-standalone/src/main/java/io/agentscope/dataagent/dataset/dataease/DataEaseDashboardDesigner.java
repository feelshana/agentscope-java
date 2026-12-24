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
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.agentscope.dataagent.dataset.DatasetException;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.DateFilter;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.IsoFields;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Turns generated charts into a finished dashboard page: a title card with the date filter beside
 * it, section headings, rows that always fill the 72-column grid with equal heights, and one
 * consistent visual style (white rounded cards, dark titles, large KPI numbers, readable tables).
 * Every piece is a native component (rich text, VQuery, chart) so people keep editing it in the
 * DataEase editor.
 */
final class DataEaseDashboardDesigner {
    static final int GRID = DataEaseCanvasBuilder.GRID_COLUMNS;
    static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private static final String TEXT = "#1F2329";
    private static final String MUTED = "#8F959E";
    private static final String ACCENT = "#3370FF";
    private static final String CANVAS_BACKGROUND = "rgba(240, 242, 245, 1)";
    private static final int HEADER_HEIGHT = 4;
    private static final int SECTION_HEIGHT = 2;
    private static final int FILTER_WIDTH = 24;

    static final String KPI = "核心指标";
    static final String TREND = "趋势";
    static final String COMPARE = "对比与分布";
    static final String DETAIL = "明细";
    private static final List<String> SECTION_ORDER = List.of(KPI, TREND, COMPARE, DETAIL);

    /** Editor presets of the date range query (relativeToCurrentRange). */
    static final Map<String, String> PRESETS = new LinkedHashMap<>();

    static {
        PRESETS.put("today", "今天");
        PRESETS.put("yesterday", "昨天");
        PRESETS.put("LastThreeDays", "最近 3 天");
        PRESETS.put("thisWeek", "本周");
        PRESETS.put("thisMonth", "本月");
        PRESETS.put("lastMonth", "上月");
        PRESETS.put("monthBeginning", "本月初至今");
        PRESETS.put("monthToYesterday", "本月初至昨天");
        PRESETS.put("thisQuarter", "本季度");
        PRESETS.put("LastThreeMonths", "最近 3 个月");
        PRESETS.put("LastSixMonths", "最近 6 个月");
        PRESETS.put("LastTwelveMonths", "最近 12 个月");
        PRESETS.put("thisYear", "今年");
        PRESETS.put("yearBeginning", "今年初至今");
        PRESETS.put("YearToThisMonth", "今年初至本月");
        PRESETS.put("lastYear", "去年");
    }

    /** A chart ready to be placed: its component, its view id and layout preferences. */
    record Item(
            ObjectNode component,
            String type,
            String viewId,
            String tableId,
            String section,
            int width,
            int height,
            boolean filtered) {}

    /** A dataset of the page: id, display name and chart fields by name. */
    record Source(String id, String name, Map<String, JsonNode> byName) {}

    /** What the page adds around the charts. */
    record Page(ArrayNode components, ObjectNode extraViews) {}

    private final ObjectMapper json;
    private final JsonNode layout;
    private final Clock clock;
    private final boolean dragIds;

    /**
     * @param dragIds whether the editor numbers components with _dragId (customized editors)
     */
    DataEaseDashboardDesigner(ObjectMapper json, JsonNode layout, Clock clock, boolean dragIds) {
        this.json = json;
        this.layout = layout == null ? json.missingNode() : layout;
        this.clock = clock;
        this.dragIds = dragIds;
    }

    boolean hasLayoutTemplates() {
        return layout.path("rich-text").isObject() && layout.path("VQuery").isObject();
    }

    // ---- sections and sizes ----

    /**
     * Section a chart falls under when the assistant did not name one. With several datasets
     * (datasetName given) KPI cards and tables stay shared, other charts group by dataset.
     */
    static String autoSection(String type, boolean dateDimension, String datasetName) {
        if ("indicator".equals(type)) return KPI;
        if (type.startsWith("table")) return DETAIL;
        if (datasetName != null) return datasetName;
        if (Set.of("line", "area").contains(type) || ("bar".equals(type) && dateDimension))
            return TREND;
        return COMPARE;
    }

    /** Preferred size on the 72-column grid; rows are evened out later. */
    static int[] preferredSize(String type, Integer limit, Integer width, Integer height) {
        int w;
        int h;
        switch (type) {
            case "indicator" -> {
                w = 18;
                h = 6;
            }
            case "table-info" -> {
                w = GRID;
                h = 16;
            }
            case "table-normal" -> {
                w = GRID;
                h = 14;
            }
            case "bar-horizontal" -> {
                w = GRID / 2;
                h = limit != null && limit > 10 ? 16 : 12;
            }
            default -> {
                w = GRID / 2;
                h = 12;
            }
        }
        if (width != null) w = Math.max(6, Math.min(GRID, width));
        if (height != null) h = Math.max(4, Math.min(60, height));
        return new int[] {w, h};
    }

    // ---- page ----

    /**
     * Lays out the page. Components get x/y/sizeX/sizeY; the header, date filter and section
     * headings are added as rich text and VQuery components with their views in extraViews.
     */
    Page compose(
            List<Item> items,
            String title,
            String subtitle,
            DateFilter dateFilter,
            List<Source> sources,
            String dashboardId,
            int firstDragId) {
        ArrayNode out = json.createArrayNode();
        ObjectNode views = json.createObjectNode();
        int[] dragId = {firstDragId};
        boolean decorated = hasLayoutTemplates();
        if (dateFilter != null && !decorated)
            throw new DatasetException("当前 DataEase 模板没有查询组件，不能设置 dateFilter", 400);

        int y = 1;
        Map<String, JsonNode> dateFields =
                dateFilter == null ? Map.of() : dateFields(sources, dateFilter);
        if (decorated) {
            String sub =
                    subtitle != null && !subtitle.isBlank()
                            ? subtitle.trim()
                            : defaultSubtitle(
                                    String.join(
                                            "、",
                                            sources.stream()
                                                    .map(Source::name)
                                                    .filter(n -> n != null && !n.isBlank())
                                                    .toList()),
                                    dateFilter);
            int titleWidth = dateFilter == null ? GRID : GRID - FILTER_WIDTH;
            ObjectNode header =
                    richText(
                            titleHtml(title, sub),
                            "标题",
                            1,
                            y,
                            titleWidth,
                            HEADER_HEIGHT,
                            true,
                            dashboardId,
                            views,
                            ++dragId[0]);
            out.add(header);
            if (dateFilter != null) {
                out.add(
                        query(
                                dateFilter,
                                dateFields,
                                items,
                                1 + titleWidth,
                                y,
                                FILTER_WIDTH,
                                HEADER_HEIGHT,
                                ++dragId[0]));
            }
            y += HEADER_HEIGHT;
        }

        List<String> order = sectionOrder(items, sources.stream().map(Source::name).toList());
        boolean headings = decorated && order.size() > 1 && items.size() >= 4;
        for (String section : order) {
            List<Item> inSection =
                    items.stream()
                            .filter(i -> section.equals(i.section()))
                            .sorted(
                                    java.util.Comparator.comparingInt(
                                            DataEaseDashboardDesigner::rank))
                            .toList();
            if (headings) {
                out.add(
                        richText(
                                sectionHtml(section),
                                section,
                                1,
                                y,
                                GRID,
                                SECTION_HEIGHT,
                                false,
                                dashboardId,
                                views,
                                ++dragId[0]));
                y += SECTION_HEIGHT;
            }
            y = placeRows(inSection, y);
            for (Item item : inSection) out.add(item.component());
        }
        return new Page(out, views);
    }

    /**
     * Sections in reading order: overview KPIs, trends, comparisons, one block per dataset (in
     * the order they were chosen), details last. Sections the assistant named itself keep the
     * order in which charts first name them.
     */
    static List<String> sectionOrder(List<Item> items, List<String> datasetNames) {
        List<String> named = new ArrayList<>();
        for (Item i : items) if (!named.contains(i.section())) named.add(i.section());
        List<String> canonical = new ArrayList<>(SECTION_ORDER.subList(0, 3));
        for (String n : datasetNames) if (n != null && !canonical.contains(n)) canonical.add(n);
        canonical.add(DETAIL);
        if (canonical.containsAll(named))
            return canonical.stream().filter(named::contains).toList();
        return named;
    }

    /** Within a section: KPI cards, then trends, then comparisons, then tables. */
    static int rank(Item item) {
        String t = item.type();
        if ("indicator".equals(t)) return 0;
        if (t.startsWith("table")) return 3;
        if (Set.of("line", "area").contains(t)) return 1;
        return 2;
    }

    /**
     * Greedy rows: a row closes when the next chart does not fit; leftover columns are spread over
     * the row's charts so every row is flush with both edges, and all charts in a row share the
     * tallest height. KPI cards in one section split the width evenly (up to four per row).
     */
    static int placeRows(List<Item> items, int y) {
        long kpis = items.stream().filter(i -> "indicator".equals(i.type())).count();
        int kpiPerRow = kpis <= 4 ? (int) Math.max(kpis, 1) : kpis <= 6 ? 3 : 4;
        List<Item> row = new ArrayList<>();
        int used = 0;
        List<int[]> rowWidths = new ArrayList<>();
        for (Item item : items) {
            int w = "indicator".equals(item.type()) ? GRID / kpiPerRow : item.width();
            if (used + w > GRID && !row.isEmpty()) {
                y = closeRow(row, rowWidths, y);
                row.clear();
                rowWidths.clear();
                used = 0;
            }
            row.add(item);
            rowWidths.add(new int[] {w});
            used += w;
        }
        if (!row.isEmpty()) y = closeRow(row, rowWidths, y);
        return y;
    }

    private static int closeRow(List<Item> row, List<int[]> widths, int y) {
        int used = widths.stream().mapToInt(w -> w[0]).sum();
        int extra = GRID - used;
        int share = extra / row.size();
        int remainder = extra - share * row.size();
        int height = row.stream().mapToInt(Item::height).max().orElse(12);
        int x = 1;
        for (int i = 0; i < row.size(); i++) {
            int w = widths.get(i)[0] + share + (i == row.size() - 1 ? remainder : 0);
            ObjectNode c = row.get(i).component();
            c.put("x", x);
            c.put("y", y);
            c.put("sizeX", w);
            c.put("sizeY", height);
            x += w;
        }
        return y + height;
    }

    // ---- rich text ----

    private ObjectNode richText(
            String html,
            String name,
            int x,
            int y,
            int w,
            int h,
            boolean card,
            String dashboardId,
            ObjectNode views,
            int dragId) {
        String id = DataEaseCanvasBuilder.nextId();
        ObjectNode c = layout.path("rich-text").path("component").deepCopy();
        c.put("id", id);
        c.put("name", name);
        c.put("label", name);
        ((ObjectNode) c.path("propValue")).put("textValue", html);
        c.put("x", x);
        c.put("y", y);
        c.put("sizeX", w);
        c.put("sizeY", h);
        if (dragIds) c.put("_dragId", dragId);
        if (card) card(c);
        else transparent(c);
        ObjectNode view = layout.path("rich-text").path("view").deepCopy();
        view.put("id", id);
        view.put("title", name);
        // Static text: with dataFrom "template" the editor asks getData for a dataset-less view
        // and shows a data error in place of the text; "dataset" with no tableId skips the query.
        view.put("dataFrom", "dataset");
        view.putNull("tableId");
        if (dashboardId != null) view.put("sceneId", dashboardId);
        views.set(id, view);
        return c;
    }

    static String titleHtml(String title, String subtitle) {
        return "<p style=\"line-height: 1.6;\"><span style=\"color: "
                + TEXT
                + "; font-size: 22px; letter-spacing: 1px;\"><strong>"
                + escape(title)
                + "</strong></span></p>"
                + (subtitle == null || subtitle.isBlank()
                        ? ""
                        : "<p style=\"line-height: 1.6;\"><span style=\"color: "
                                + MUTED
                                + "; font-size: 13px;\">"
                                + escape(subtitle)
                                + "</span></p>");
    }

    static String sectionHtml(String section) {
        return "<p style=\"line-height: 1.6;\"><span style=\"color: "
                + ACCENT
                + "; font-size: 16px;\">▍</span><span style=\"color: "
                + TEXT
                + "; font-size: 16px;\"><strong>"
                + escape(section)
                + "</strong></span></p>";
    }

    String defaultSubtitle(String datasetName, DateFilter filter) {
        List<String> parts = new ArrayList<>();
        if (datasetName != null && !datasetName.isBlank()) parts.add("数据来源：" + datasetName);
        if (filter != null) parts.add("默认统计周期：" + periodText(filter) + "，可在右侧调整");
        return String.join("　｜　", parts);
    }

    static String periodText(DateFilter f) {
        if (f.preset() != null && !f.preset().isBlank())
            return PRESETS.getOrDefault(f.preset().trim(), f.preset().trim());
        if (f.recent() != null) return "近 " + f.recent() + ("month".equals(unit(f)) ? " 个月" : " 天");
        return f.from() + " 至 " + f.to();
    }

    static String escape(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;");
    }

    // ---- date filter ----

    /** Entries a condition keeps for every chart besides checkedFieldsMap. */
    static final List<String> PER_VIEW =
            List.of(
                    "checkedFieldsMapArr",
                    "checkedFieldsMapArrNum",
                    "parametersArr",
                    "checkedFieldsMapStart",
                    "checkedFieldsMapStartNum",
                    "checkedFieldsMapEnd",
                    "checkedFieldsMapEndNum");

    private static String unit(DateFilter f) {
        String u = f.unit() == null ? "day" : f.unit().trim().toLowerCase(Locale.ROOT);
        if (!Set.of("day", "month").contains(u))
            throw new DatasetException("dateFilter.unit 只能是 day 或 month", 400);
        return u;
    }

    /**
     * Date field per dataset id. A dataset named in {@code fields} must have that date field; the
     * shared {@code field} applies to every dataset that has a date field of that name. Datasets
     * without one stay unfiltered, but at least one must be linked.
     */
    static Map<String, JsonNode> dateFields(List<Source> sources, DateFilter f) {
        Map<String, JsonNode> out = new LinkedHashMap<>();
        List<String> options = new ArrayList<>();
        for (Source s : sources) {
            List<String> dates = new ArrayList<>();
            s.byName()
                    .forEach(
                            (name, field) -> {
                                if (field.path("deType").asInt() == 1) dates.add(name);
                            });
            options.add(
                    (sources.size() > 1 ? "「" + s.name() + "」" : "")
                            + (dates.isEmpty() ? "没有日期字段" : String.join("、", dates)));
            String wanted = null;
            boolean explicit = false;
            if (f.fields() != null) {
                wanted = f.fields().get(s.name());
                if (wanted == null) wanted = f.fields().get(s.id());
                explicit = wanted != null;
            }
            if (wanted == null) wanted = f.field();
            JsonNode field = wanted == null ? null : s.byName().get(wanted.trim());
            boolean isDate = field != null && field.path("deType").asInt() == 1;
            if (isDate) out.put(s.id(), field);
            else if (explicit || (sources.size() == 1 && wanted != null))
                throw new DatasetException(
                        "日期筛选字段「"
                                + wanted
                                + "」不是"
                                + (sources.size() > 1 ? "数据集「" + s.name() + "」" : "数据集")
                                + "的日期字段，可选："
                                + options.get(options.size() - 1),
                        400);
        }
        if (out.isEmpty())
            throw new DatasetException(
                    "dateFilter 没有对上任何日期字段，可选：" + String.join("；", options), 400);
        return out;
    }

    private ObjectNode query(
            DateFilter filter,
            Map<String, JsonNode> dateFields,
            List<Item> items,
            int x,
            int y,
            int w,
            int h,
            int dragId) {
        String unit = unit(filter);
        ObjectNode c = layout.path("VQuery").path("component").deepCopy();
        String id = DataEaseCanvasBuilder.nextId();
        c.put("id", id);
        c.put("name", "查询组件");
        c.put("label", "查询组件");
        c.put("x", x);
        c.put("y", y);
        c.put("sizeX", w);
        c.put("sizeY", h);
        if (dragIds) c.put("_dragId", dragId);
        card(c);

        ObjectNode cond = layout.path("VQuery").path("condition").deepCopy();
        cond.put("id", DataEaseCanvasBuilder.nextId());
        cond.put("name", "时间范围");
        cond.put("displayType", "7");
        cond.put("multiple", true);
        cond.put("visible", true);
        cond.put("required", false);
        cond.put("defaultValueCheck", true);
        cond.put("timeGranularity", "month".equals(unit) ? "month" : "date");
        cond.put("timeGranularityMultiple", "month".equals(unit) ? "monthrange" : "daterange");
        period(cond, filter);

        ArrayNode checked = json.createArrayNode();
        ObjectNode map = json.createObjectNode();
        Map<String, ObjectNode> maps = new LinkedHashMap<>();
        for (String key : PER_VIEW) maps.put(key, json.createObjectNode());
        for (Item item : items) {
            if ("rich-text".equals(item.type())) continue;
            JsonNode field = dateFields.get(item.tableId());
            boolean linked = item.filtered() && field != null;
            map.put(item.viewId(), linked ? field.path("id").asText() : "");
            if (linked) checked.add(item.viewId());
            for (Map.Entry<String, ObjectNode> e : maps.entrySet()) {
                if (e.getKey().contains("Start") || e.getKey().contains("End"))
                    e.getValue().put(item.viewId(), "");
                else e.getValue().putArray(item.viewId());
            }
        }
        if (checked.isEmpty()) throw new DatasetException("没有图表可以关联日期筛选", 400);
        cond.set("checkedFields", checked);
        cond.set("checkedFieldsMap", map);
        maps.forEach(cond::set);
        ArrayNode tree = cond.putArray("treeCheckedList");
        ObjectNode treeItem = tree.addObject();
        treeItem.set("checkedFields", checked.deepCopy());
        treeItem.set("checkedFieldsMap", map.deepCopy());

        ArrayNode prop = json.createArrayNode();
        prop.add(cond);
        c.set("propValue", prop);
        return c;
    }

    /** Sets the default period of a date range condition; which charts it covers is untouched. */
    void period(ObjectNode cond, DateFilter filter) {
        String unit = unit(filter);
        LocalDate today = LocalDate.now(clock.withZone(ZONE));
        LocalDate[] range;
        cond.put("relativeToCurrent", "custom");
        cond.put("relativeToCurrentRange", "custom");
        if (filter.preset() != null && !filter.preset().isBlank()) {
            String preset = filter.preset().trim();
            if (!PRESETS.containsKey(preset))
                throw new DatasetException(
                        "dateFilter.preset 可选：" + String.join("、", PRESETS.keySet()), 400);
            cond.put("timeType", "dynamic");
            cond.put("relativeToCurrentRange", preset);
            range = presetRange(preset, today);
        } else if (filter.recent() != null) {
            int n = filter.recent();
            if (n < 1 || n > 3660)
                throw new DatasetException("dateFilter.recent 须在 1 到 3660 之间", 400);
            String type = "month".equals(unit) ? "month" : "date";
            cond.put("timeType", "dynamic");
            cond.put("timeNum", n - 1);
            cond.put("relativeToCurrentType", type);
            cond.put("around", "f");
            cond.put("timeNumRange", 0);
            cond.put("relativeToCurrentTypeRange", type);
            cond.put("aroundRange", "f");
            range =
                    "month".equals(unit)
                            ? new LocalDate[] {
                                today.minusMonths(n - 1L).withDayOfMonth(1),
                                today.withDayOfMonth(today.lengthOfMonth())
                            }
                            : new LocalDate[] {today.minusDays(n - 1L), today};
        } else if (filter.from() != null && filter.to() != null) {
            try {
                range =
                        new LocalDate[] {
                            LocalDate.parse(filter.from()), LocalDate.parse(filter.to())
                        };
            } catch (DateTimeParseException e) {
                throw new DatasetException("dateFilter.from/to 须是 yyyy-MM-dd", 400);
            }
            if (range[0].isAfter(range[1]))
                throw new DatasetException("dateFilter.from 不能晚于 to", 400);
            cond.put("timeType", "fixed");
        } else {
            throw new DatasetException("dateFilter 需要 recent、preset 或 from/to 之一", 400);
        }
        ArrayNode value = json.createArrayNode();
        value.add(iso(range[0].atStartOfDay()));
        value.add(iso(range[1].atTime(LocalTime.of(23, 59, 59))));
        cond.set("defaultValue", value);
        cond.set("selectValue", value.deepCopy());
    }

    /** What a stored date range condition defaults to, in the words the page uses. */
    static String periodOf(JsonNode cond) {
        JsonNode value = cond.path("defaultValue");
        if (!cond.path("defaultValueCheck").asBoolean(true) || value.isEmpty()) return "不限";
        if ("dynamic".equals(cond.path("timeType").asText())) {
            String preset = cond.path("relativeToCurrentRange").asText("custom");
            if (!"custom".equals(preset)) return PRESETS.getOrDefault(preset, preset);
            if (cond.path("timeNumRange").asInt() == 0 && "f".equals(cond.path("around").asText()))
                return "近 "
                        + (cond.path("timeNum").asInt() + 1)
                        + ("month".equals(cond.path("relativeToCurrentType").asText())
                                ? " 个月"
                                : " 天");
            return "自定义动态范围";
        }
        List<String> days = new ArrayList<>();
        for (JsonNode v : value)
            days.add(
                    v.isNumber()
                            ? java.time.Instant.ofEpochMilli(v.asLong())
                                    .atZone(ZONE)
                                    .toLocalDate()
                                    .toString()
                            : day(v.asText()));
        return String.join(" 至 ", days);
    }

    private static String day(String instant) {
        try {
            return java.time.Instant.parse(instant).atZone(ZONE).toLocalDate().toString();
        } catch (DateTimeParseException e) {
            return instant;
        }
    }

    /** The editor stores the picked range as UTC instants of Beijing local times. */
    private static String iso(LocalDateTime local) {
        return local.atZone(ZONE)
                .toInstant()
                .atZone(ZoneId.of("UTC"))
                .format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.000'Z'"));
    }

    /** Mirrors the editor's getCustomRange so the stored default matches what it shows. */
    static LocalDate[] presetRange(String preset, LocalDate today) {
        LocalDate monthStart = today.withDayOfMonth(1);
        LocalDate yearStart = today.withDayOfYear(1);
        return switch (preset) {
            case "today" -> new LocalDate[] {today, today};
            case "yesterday" -> new LocalDate[] {today.minusDays(1), today.minusDays(1)};
            case "LastThreeDays" -> new LocalDate[] {today.minusDays(2), today};
            case "thisWeek" ->
                    new LocalDate[] {today.with(DayOfWeek.MONDAY), today.with(DayOfWeek.SUNDAY)};
            case "thisMonth" ->
                    new LocalDate[] {monthStart, today.withDayOfMonth(today.lengthOfMonth())};
            case "lastMonth" -> {
                LocalDate last = monthStart.minusMonths(1);
                yield new LocalDate[] {last, last.withDayOfMonth(last.lengthOfMonth())};
            }
            case "monthBeginning" -> new LocalDate[] {monthStart, today};
            case "monthToYesterday" -> new LocalDate[] {monthStart, today.minusDays(1)};
            case "thisQuarter" -> {
                LocalDate start = today.with(IsoFields.DAY_OF_QUARTER, 1);
                yield new LocalDate[] {start, start.plusMonths(3).minusDays(1)};
            }
            case "LastThreeMonths" -> new LocalDate[] {monthStart.minusMonths(3), today};
            case "LastSixMonths" -> new LocalDate[] {monthStart.minusMonths(6), today};
            case "LastTwelveMonths" -> new LocalDate[] {monthStart.minusMonths(12), today};
            case "thisYear" -> new LocalDate[] {yearStart, yearStart.plusYears(1).minusDays(1)};
            case "yearBeginning" -> new LocalDate[] {yearStart, today};
            case "YearToThisMonth" ->
                    new LocalDate[] {yearStart, today.withDayOfMonth(today.lengthOfMonth())};
            case "lastYear" -> new LocalDate[] {yearStart.minusYears(1), yearStart.minusDays(1)};
            default -> throw new DatasetException("不支持的 preset " + preset, 400);
        };
    }

    // ---- visual style ----

    private static ObjectNode obj(ObjectNode parent, String key) {
        JsonNode child = parent.get(key);
        return child instanceof ObjectNode o ? o : parent.putObject(key);
    }

    /** White rounded card, the same for charts, the title and the filter. */
    static void card(ObjectNode component) {
        ObjectNode bg = obj(component, "commonBackground");
        bg.put("backgroundColorSelect", true);
        bg.put("backgroundImageEnable", false);
        bg.put("backgroundType", "innerImage");
        bg.putNull("outerImage");
        bg.put("backgroundColor", "rgba(255, 255, 255, 1)");
        ObjectNode padding = bg.putObject("innerPadding");
        padding.put("mode", "uniform");
        for (String side : List.of("top", "right", "bottom", "left")) padding.put(side, 12);
        ObjectNode radius = bg.putObject("borderRadius");
        radius.put("mode", "uniform");
        for (String corner : List.of("topLeft", "topRight", "bottomLeft", "bottomRight"))
            radius.put(corner, 8);
    }

    private static void transparent(ObjectNode component) {
        ObjectNode bg = obj(component, "commonBackground");
        bg.put("backgroundColorSelect", false);
        bg.put("backgroundImageEnable", false);
        bg.putNull("outerImage");
        ObjectNode padding = bg.putObject("innerPadding");
        padding.put("mode", "uniform");
        padding.put("top", 4);
        padding.put("right", 4);
        padding.put("bottom", 0);
        padding.put("left", 4);
    }

    /** Page background of a new dashboard; an existing one keeps what people chose. */
    static String canvasStyle(JsonNode template) {
        ObjectNode style = template.deepCopy();
        style.put("backgroundColor", CANVAS_BACKGROUND);
        style.put("backgroundColorSelect", true);
        style.put("backgroundType", "backgroundColor");
        return style.toString();
    }

    /**
     * Readable defaults for one generated chart: dark 14px titles, large KPI numbers with the
     * label in the title, data labels where bars are few, light zebra tables, thousands
     * separators. Values stay editable in the editor's style panel.
     */
    static void style(ObjectNode view, ObjectNode component, String type, Integer limit) {
        card(component);
        ObjectNode text = obj(obj(view, "customStyle"), "text");
        text.put("show", true);
        text.put("fontSize", 14);
        text.put("color", TEXT);
        text.put("isBolder", true);
        text.put("hPosition", "left");

        ObjectNode attr = obj(view, "customAttr");
        ObjectNode basic = obj(attr, "basicStyle");
        ObjectNode label = obj(attr, "label");
        switch (type) {
            case "indicator" -> {
                ObjectNode value = obj(attr, "indicator");
                value.put("fontSize", 32);
                value.put("color", TEXT);
                value.put("isBolder", true);
                value.put("hPosition", "center");
                value.put("vPosition", "center");
                value.put("suffixColor", MUTED);
                value.put("suffixFontSize", 14);
                value.put("suffixIsBolder", false);
                obj(attr, "indicatorName").put("show", false);
            }
            case "line", "area" -> {
                basic.put("lineSmooth", true);
                basic.put("lineWidth", 2);
                basic.put("lineSymbolSize", 4);
                basic.put("gradient", true);
                label.put("show", false);
            }
            case "bar", "bar-horizontal" -> {
                boolean few = limit != null && limit <= 12;
                label.put("show", few || "bar-horizontal".equals(type));
                label.put("position", "bar-horizontal".equals(type) ? "right" : "top");
                basic.put("columnWidthRatio", "bar-horizontal".equals(type) ? 60 : 50);
            }
            case "pie", "pie-donut" -> {
                label.put("show", true);
                label.put("position", "outer");
            }
            case "table-info", "table-normal" -> {
                basic.put("tableBorderColor", "#EBEDF0");
                basic.put("tablePageSize", 10);
                basic.put("tableColumnMode", "adapt");
                ObjectNode header = obj(attr, "tableHeader");
                header.put("tableHeaderBgColor", "#F5F6F7");
                header.put("tableHeaderFontColor", TEXT);
                header.put("tableTitleFontSize", 13);
                header.put("tableTitleHeight", 36);
                ObjectNode cell = obj(attr, "tableCell");
                cell.put("tableFontColor", TEXT);
                cell.put("tableItemFontSize", 13);
                cell.put("tableItemHeight", 36);
                cell.put("tableItemBgColor", "#FFFFFF");
                cell.put("enableTableCrossBG", true);
                cell.put("tableItemSubBgColor", "#F9FAFB");
                cell.put("showVerticalBorder", false);
                if ("table-info".equals(type)) cell.put("tableItemAlign", "left");
            }
            default -> {}
        }
        for (String axis : List.of("yAxis", "yAxisExt"))
            for (JsonNode f : view.path(axis)) {
                if (f.isObject()) formatter((ObjectNode) f);
            }
    }

    /** Thousands separators for a measure the platform puts on a chart. */
    static void formatter(ObjectNode measure) {
        ObjectNode fmt = obj(measure, "formatterCfg");
        if (!fmt.has("type")) fmt.put("type", "auto");
        fmt.put("thousandSeparator", true);
    }
}
