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
    // A row is 1/36 of the window height: four rows hold the title with its subtitle, and the date
    // filter beside them, from a 600px high window on.
    private static final int HEADER_HEIGHT = 4;
    static final int SECTION_HEIGHT = 2;
    private static final int FILTER_WIDTH = 22;

    /** Width of each half of the date range box; the editor's 227 is wider than the card. */
    private static final int DATE_BOX_WIDTH = 124;

    /** Width of a key figure that stands beside a chart instead of filling a line alone. */
    static final int BESIDE = 18;

    /** Most columns of a table that shares its line with a pie. */
    private static final int SLIM_COLUMNS = 4;

    /** Pies are round: this much width is enough for one and its labels. */
    private static final int PIE_WIDTH = 28;

    /** Rounding of the free end of a bar, in pixels. */
    private static final int BAR_RADIUS = 4;

    /** Most KPI cards in one row. */
    static final int KPIS_PER_ROW = 5;

    /** Dataset names a subtitle still spells out. */
    private static final int NAMED_SOURCES = 3;

    /** Several names longer than this push the period out of the header. */
    private static final int SOURCES_LENGTH = 20;

    /** Days and months on charts narrower than this many columns are written at an angle. */
    private static final int WIDE_CHART = 54;

    private static final int DATE_LABEL_ANGLE = -30;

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

    /**
     * A chart ready to be placed: its component, its view id and layout preferences.
     *
     * @param fresh the view of a chart drawn just now; null for one that keeps its settings
     */
    record Item(
            ObjectNode component,
            ObjectNode fresh,
            String type,
            String viewId,
            String tableId,
            String section,
            int width,
            int height,
            boolean filtered) {
        private Item in(String other) {
            return new Item(
                    component, fresh, type, viewId, tableId, other, width, height, filtered);
        }
    }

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
        if (rank(type) == 0) return KPI;
        if (type.startsWith("table")) return DETAIL;
        if (datasetName != null) return datasetName;
        String plain = DataEaseSeries.plain(type);
        if (Set.of("line", "area", DataEaseDualAxis.TYPE).contains(plain)
                || ("bar".equals(plain) && dateDimension)) return TREND;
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
            case "bar-horizontal", "bar-stack-horizontal" -> {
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

    /** Preferred size of a drawn chart: an indicator trend needs room for each of its cells. */
    static int[] preferredSize(JsonNode view, Integer limit, Integer width, Integer height) {
        int[] size = preferredSize(view.path("type").asText(), limit, width, height);
        if (DataEaseIndicatorTrend.is(view)) {
            if (width == null) size[0] = Math.min(GRID, 18 * DataEaseIndicatorTrend.cells(view));
            if (height == null) size[1] = cellsHeight(view, DataEaseIndicatorTrend.cells(view));
        }
        return size;
    }

    /** Rows of the page a key figure needs on a line with so many cells. */
    static int cellsHeight(JsonNode view, int across) {
        return DataEaseIndicatorTrend.is(view)
                ? DataEaseIndicatorTrend.height(view, across)
                : preferredSize(view.path("type").asText(), null, null, null)[1];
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
            DataEaseLayout arrangement,
            String dashboardId,
            int firstDragId) {
        ArrayNode out = json.createArrayNode();
        ObjectNode views = json.createObjectNode();
        int[] dragId = {firstDragId};
        boolean decorated = hasLayoutTemplates();
        if (dateFilter != null && !decorated)
            throw new DatasetException("当前 DataEase 模板没有查询组件，不能设置 dateFilter", 400);

        items = joined(items, sectionOrder(items, sources.stream().map(Source::name).toList()));
        int y = 1;
        Map<String, JsonNode> dateFields =
                dateFilter == null ? Map.of() : dateFields(sources, dateFilter);
        if (decorated) {
            String sub =
                    subtitle != null && !subtitle.isBlank()
                            ? subtitle.trim()
                            : defaultSubtitle(
                                    sourceText(sources.stream().map(Source::name).toList()),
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
        boolean headings = decorated && order.size() > 1 && items.size() >= HEADED;
        for (String section : order) {
            List<Item> inSection =
                    items.stream()
                            .filter(i -> section.equals(i.section()))
                            .sorted(
                                    java.util.Comparator.comparingInt(
                                            DataEaseDashboardDesigner::rank))
                            .toList();
            if (headings) {
                out.add(heading(section, y, dashboardId, views, ++dragId[0]));
                y += SECTION_HEIGHT;
            }
            y = arrangement.place(inSection, y);
            for (Item item : inSection) {
                if (item.fresh() != null) suit(item.fresh(), item.component());
                out.add(item.component());
            }
        }
        return new Page(out, views);
    }

    /** Charts a page has at least before its sections get headings. */
    private static final int HEADED = 4;

    /** A section heading across the page. */
    ObjectNode heading(String section, int y, String dashboardId, ObjectNode views, int dragId) {
        return richText(
                sectionHtml(section),
                section,
                1,
                y,
                GRID,
                SECTION_HEIGHT,
                false,
                dashboardId,
                views,
                dragId);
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

    /**
     * A section that is only one key figure joins the charts of its own dataset, or else the next
     * ones: a single number on a line of its own leaves the line empty. Under the heading of another
     * dataset it would be read as a number of that one, so there it stays by itself.
     */
    private static List<Item> joined(List<Item> items, List<String> order) {
        for (int i = 0; i + 1 < order.size(); i++) {
            String from = order.get(i);
            List<Item> mine = items.stream().filter(x -> from.equals(x.section())).toList();
            if (!alone(mine)) continue;
            String table = mine.get(0).tableId();
            String own =
                    items.stream()
                            .filter(x -> !from.equals(x.section()) && table.equals(x.tableId()))
                            .filter(x -> rank(x) != 0 && rank(x) != 3)
                            .map(Item::section)
                            .findFirst()
                            .orElse(null);
            if (own == null && items.size() >= HEADED) continue;
            String to = own == null ? order.get(i + 1) : own;
            boolean charts =
                    items.stream()
                            .anyMatch(x -> to.equals(x.section()) && rank(x) != 0 && rank(x) != 3);
            boolean figures = items.stream().anyMatch(x -> to.equals(x.section()) && rank(x) == 0);
            if (!charts || figures) continue;
            return items.stream().map(x -> from.equals(x.section()) ? x.in(to) : x).toList();
        }
        return items;
    }

    /** Whether these are one key figure and nothing else. */
    static boolean alone(List<Item> figures) {
        return figures.size() == 1
                && rank(figures.get(0)) == 0
                && cells(figures.get(0).fresh()) == 1;
    }

    /** Within a section: KPI cards, then trends, then comparisons, then tables. */
    static int rank(Item item) {
        return rank(item.type());
    }

    static int rank(String t) {
        if ("indicator".equals(t) || DataEaseIndicatorTrend.is(t)) return 0;
        if (t.startsWith("table")) return 3;
        if (Set.of("line", "area", "area-stack", DataEaseDualAxis.TYPE).contains(t)) return 1;
        return 2;
    }

    /**
     * Greedy rows: a row closes when the next chart does not fit; leftover columns are spread over
     * the row's charts so every row is flush with both edges, and all charts in a row share the
     * tallest height. KPI cards in one section split the width evenly (up to five per row); a
     * single one stands beside the first chart.
     */
    static int placeRows(List<Item> items, int y) {
        List<Item> figures = items.stream().filter(i -> rank(i) == 0).toList();
        Item first =
                items.stream().filter(i -> rank(i) == 1 || rank(i) == 2).findFirst().orElse(null);
        if (alone(figures) && first != null) {
            y = beside(figures.get(0), first, y, first.height());
            items = items.stream().filter(i -> i != first && i != figures.get(0)).toList();
        }
        if (items.stream().anyMatch(i -> DataEaseIndicatorTrend.is(i.type()))) {
            y = placeCells(items.stream().filter(i -> rank(i) == 0).toList(), y);
            items = items.stream().filter(i -> rank(i) != 0).toList();
        }
        long kpis = items.stream().filter(i -> "indicator".equals(i.type())).count();
        int kpiPerRow = kpis <= KPIS_PER_ROW ? (int) Math.max(kpis, 1) : kpis == 6 ? 3 : 4;
        int[] widths = widths(items);
        int at = 0;
        List<Item> row = new ArrayList<>();
        int used = 0;
        List<int[]> rowWidths = new ArrayList<>();
        for (Item item : items) {
            int w = "indicator".equals(item.type()) ? GRID / kpiPerRow : widths[at];
            at++;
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

    /** One key figure on the left, a chart in the rest of the line. */
    static int beside(Item figure, Item chart, int y, int height) {
        place(figure, 1, y, BESIDE, height);
        place(chart, BESIDE + 1, y, GRID - BESIDE, height);
        return y + height;
    }

    static void place(Item item, int x, int y, int w, int h) {
        item.component().put("x", x).put("y", y).put("sizeX", w).put("sizeY", h);
    }

    /**
     * How wide the charts would like to be. Of an odd number of half-line charts the last one gets
     * a whole line, unless that is a pie: it stays as small as the line is high.
     */
    private static int[] widths(List<Item> items) {
        int[] out = items.stream().mapToInt(Item::width).toArray();
        for (int from = 0; from < out.length; from++) {
            int to = from;
            while (to < out.length && rank(items.get(to)) != 0 && out[to] == GRID / 2) to++;
            int count = to - from;
            if (count == 1 && pie(items.get(from)) && to < out.length && slim(items.get(to))) {
                out[from] = PIE_WIDTH;
                out[to] = GRID - PIE_WIDTH;
            } else if (count > 1 && count % 2 == 1) {
                int whole = -1;
                // Only every other chart starts a line, so only those can have one to themselves.
                for (int i = from; i < to; i += 2) if (!pie(items.get(i))) whole = i;
                if (whole >= 0) out[whole] = GRID;
                else if (count == 3) java.util.Arrays.fill(out, from, to, GRID / 3);
            }
            from = Math.max(from, to);
        }
        return out;
    }

    private static boolean pie(Item item) {
        return item.type().startsWith("pie");
    }

    /** A table of so few columns that it can do with part of a line. */
    private static boolean slim(Item item) {
        JsonNode view = item.fresh();
        return view != null
                && item.type().startsWith("table")
                && item.width() == GRID
                && view.path("xAxis").size() + view.path("yAxis").size() <= SLIM_COLUMNS;
    }

    /**
     * Key figures of which some are indicator trends: every cell of a line is equally wide. The
     * trends come first, so that plain numbers do not stand between their lines.
     */
    private static int placeCells(List<Item> all, int y) {
        List<Item> items =
                all.stream()
                        .sorted(
                                java.util.Comparator.comparing(
                                        i -> !DataEaseIndicatorTrend.is(i.type())))
                        .toList();
        int[] cells = items.stream().mapToInt(i -> cells(i.fresh())).toArray();
        int at = 0;
        for (int size : lines(cells)) {
            List<Item> line = items.subList(at, at + size);
            int[] own = java.util.Arrays.copyOfRange(cells, at, at + size);
            int across = java.util.Arrays.stream(own).sum();
            int height =
                    line.stream()
                            .mapToInt(
                                    i ->
                                            i.fresh() == null
                                                    ? i.height()
                                                    : Math.max(
                                                            i.height(),
                                                            cellsHeight(i.fresh(), across)))
                            .max()
                            .orElse(DataEaseIndicatorTrend.HEIGHT);
            int[] x = edges(own);
            for (int i = 0; i < size; i++) {
                ObjectNode c = line.get(i).component();
                c.put("x", 1 + x[i]);
                c.put("y", y);
                c.put("sizeX", x[i + 1] - x[i]);
                c.put("sizeY", height);
            }
            y += height;
            at += size;
        }
        return y;
    }

    private static int cells(JsonNode view) {
        return view == null ? 1 : DataEaseIndicatorTrend.cells(view);
    }

    /** Where charts of so many cells start on the grid when they share a whole line. */
    static int[] edges(int[] cells) {
        int total = java.util.Arrays.stream(cells).sum();
        int[] out = new int[cells.length + 1];
        int seen = 0;
        for (int i = 0; i < cells.length; i++) {
            seen += cells[i];
            out[i + 1] = seen * GRID / total;
        }
        return out;
    }

    /**
     * Spreads key figures over as few lines as they need, each about as full as the others and
     * without tearing a chart apart.
     *
     * @return how many charts stand on each line
     */
    static List<Integer> lines(int[] cells) {
        int n = cells.length;
        if (n == 0) return List.of();
        // cost[k][i]: how uneven charts i.. are on k lines; the first line takes next[k][i] charts.
        for (int count = 1; ; count++) {
            long[][] cost = new long[count + 1][n + 1];
            int[][] next = new int[count + 1][n + 1];
            for (long[] row : cost) java.util.Arrays.fill(row, Long.MAX_VALUE);
            cost[0][n] = 0;
            for (int k = 1; k <= count; k++)
                for (int i = 0; i < n; i++) {
                    long load = 0;
                    for (int j = i; j < n; j++) {
                        load += cells[j];
                        if (load > KPIS_PER_ROW && j > i) break;
                        if (cost[k - 1][j + 1] == Long.MAX_VALUE) continue;
                        long total = load * load + cost[k - 1][j + 1];
                        // The fuller line comes first.
                        if (total <= cost[k][i]) {
                            cost[k][i] = total;
                            next[k][i] = j + 1 - i;
                        }
                    }
                }
            if (cost[count][0] == Long.MAX_VALUE) continue;
            List<Integer> out = new ArrayList<>();
            for (int k = count, i = 0; k > 0; i += next[k][i], k--) out.add(next[k][i]);
            return out;
        }
    }

    private static int closeRow(List<Item> row, List<int[]> widths, int y) {
        int used = widths.stream().mapToInt(w -> w[0]).sum();
        int extra = GRID - used;
        int share = extra / row.size();
        int remainder = extra - share * row.size();
        int height = row.stream().mapToInt(Item::height).max().orElse(12);
        int x = 1;
        for (int i = 0; i < row.size(); i++) {
            int w = widths.get(i)[0] + share + (i < remainder ? 1 : 0);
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
        if (card) {
            card(c);
            ObjectNode padding = obj(obj(c, "commonBackground"), "innerPadding");
            padding.put("mode", "per_edge");
            padding.put("top", 8);
            padding.put("bottom", 8);
            padding.put("left", 16);
        } else transparent(c);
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
        return "<p style=\"line-height: 1.5;\"><span style=\"color: "
                + TEXT
                + "; font-size: 20px;\"><strong>"
                + escape(title)
                + "</strong></span></p>"
                + (subtitle == null || subtitle.isBlank()
                        ? ""
                        : "<p style=\"line-height: 1.5;\"><span style=\"color: "
                                + MUTED
                                + "; font-size: 12px;\">"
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

    /** Where the numbers come from: the datasets by name, or how many there are. */
    static String sourceText(List<String> names) {
        List<String> known = names.stream().filter(n -> n != null && !n.isBlank()).toList();
        String all = String.join("、", known);
        return known.size() <= 1 || known.size() <= NAMED_SOURCES && all.length() <= SOURCES_LENGTH
                ? all
                : "共 " + known.size() + " 个数据集";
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
        if (f.recent() != null)
            return recentText(
                    f.recent(), "month".equals(unit(f)), Boolean.TRUE.equals(f.includeToday()));
        return f.from() + " 至 " + f.to();
    }

    /** The page's filter starts with one of two periods; readers can still pick any days. */
    static void requireDays(DateFilter f) {
        boolean plain =
                (f.unit() == null || "day".equalsIgnoreCase(f.unit().trim()))
                        && !Boolean.TRUE.equals(f.includeToday())
                        && (f.preset() == null || f.preset().isBlank())
                        && f.from() == null
                        && f.to() == null;
        if (!plain || f.recent() == null || !DataEaseChartFilter.DAYS.contains(f.recent()))
            throw new DatasetException(
                    DataEaseChartFilter.DAYS_ONLY
                            + "，dateFilter 只能写 {\"recent\":7} 或 {\"recent\":30}",
                    400);
    }

    private static String recentText(int n, boolean months, boolean today) {
        return "近 " + n + (months ? " 个月" : today ? " 天（含今天）" : " 天（截至昨天）");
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
        // The query component has its own space above the box; this much more centres it.
        ObjectNode padding = obj(obj(c, "commonBackground"), "innerPadding");
        padding.put("mode", "per_edge");
        padding.put("top", 4);
        padding.put("bottom", 0);

        ObjectNode cond = layout.path("VQuery").path("condition").deepCopy();
        cond.put("id", DataEaseCanvasBuilder.nextId());
        cond.put("name", "时间范围");
        cond.put("displayType", "7");
        cond.put("multiple", true);
        cond.put("visible", true);
        cond.put("required", false);
        cond.put("defaultValueCheck", true);
        cond.put("queryConditionWidth", DATE_BOX_WIDTH);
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
        LocalDate[] range = range(filter, LocalDate.now(clock.withZone(ZONE)));
        cond.put("relativeToCurrent", "custom");
        cond.put("relativeToCurrentRange", "custom");
        if (filter.preset() != null && !filter.preset().isBlank()) {
            cond.put("timeType", "dynamic");
            cond.put("relativeToCurrentRange", filter.preset().trim());
        } else if (filter.recent() != null) {
            int n = filter.recent();
            String type = "month".equals(unit) ? "month" : "date";
            int end = lastDay(filter);
            cond.put("timeType", "dynamic");
            cond.put("timeNum", n - 1 + end);
            cond.put("relativeToCurrentType", type);
            cond.put("around", "f");
            cond.put("timeNumRange", end);
            cond.put("relativeToCurrentTypeRange", type);
            cond.put("aroundRange", "f");
        } else {
            cond.put("timeType", "fixed");
        }
        ArrayNode value = json.createArrayNode();
        value.add(iso(range[0].atStartOfDay()));
        value.add(iso(range[1].atTime(LocalTime.of(23, 59, 59))));
        cond.set("defaultValue", value);
        cond.set("selectValue", value.deepCopy());
    }

    /**
     * Days end yesterday: today is still being loaded and would end every trend in a drop.
     *
     * @return how many days before today a "recent" period ends
     */
    private static int lastDay(DateFilter filter) {
        return "month".equals(unit(filter)) || Boolean.TRUE.equals(filter.includeToday()) ? 0 : 1;
    }

    /** First and last day of a default period, as of today; refuses one the editor cannot hold. */
    static LocalDate[] range(DateFilter filter, LocalDate today) {
        if (filter.preset() != null && !filter.preset().isBlank()) {
            String preset = filter.preset().trim();
            if (!PRESETS.containsKey(preset))
                throw new DatasetException(
                        "dateFilter.preset 可选：" + String.join("、", PRESETS.keySet()), 400);
            return presetRange(preset, today);
        }
        if (filter.recent() != null) {
            int n = filter.recent();
            if (n < 1 || n > 3660)
                throw new DatasetException("dateFilter.recent 须在 1 到 3660 之间", 400);
            if ("month".equals(unit(filter)))
                return new LocalDate[] {
                    today.minusMonths(n - 1L).withDayOfMonth(1),
                    today.withDayOfMonth(today.lengthOfMonth())
                };
            int end = lastDay(filter);
            return new LocalDate[] {today.minusDays(n - 1L + end), today.minusDays(end)};
        }
        if (filter.from() == null || filter.to() == null)
            throw new DatasetException("dateFilter 需要 recent、preset 或 from/to 之一", 400);
        LocalDate[] range;
        try {
            range = new LocalDate[] {LocalDate.parse(filter.from()), LocalDate.parse(filter.to())};
        } catch (DateTimeParseException e) {
            throw new DatasetException("dateFilter.from/to 须是 yyyy-MM-dd", 400);
        }
        if (range[0].isAfter(range[1])) throw new DatasetException("dateFilter.from 不能晚于 to", 400);
        return range;
    }

    /** What a stored date range condition defaults to, in the words the page uses. */
    static String periodOf(JsonNode cond) {
        if (unlimited(cond)) return "不限";
        DateFilter f = filterOf(cond);
        return f == null ? "自定义动态范围" : periodText(f);
    }

    private static boolean unlimited(JsonNode cond) {
        return !cond.path("defaultValueCheck").asBoolean(true)
                || cond.path("defaultValue").isEmpty();
    }

    /** The default period of a stored condition; null without one, or for one only people make. */
    static DateFilter filterOf(JsonNode cond) {
        if (unlimited(cond)) return null;
        if ("dynamic".equals(cond.path("timeType").asText())) {
            String preset = cond.path("relativeToCurrentRange").asText("custom");
            if (!"custom".equals(preset))
                return new DateFilter(null, null, null, null, null, preset, null, null);
            boolean months = "month".equals(cond.path("relativeToCurrentType").asText());
            int from = cond.path("timeNum").asInt();
            int to = cond.path("timeNumRange").asInt();
            String unit = months ? "month" : "day";
            boolean past = "f".equals(cond.path("around").asText());
            if (past && to == 0)
                return new DateFilter(null, null, from + 1, !months, unit, null, null, null);
            if (past && to == 1 && !months && "f".equals(cond.path("aroundRange").asText()))
                return new DateFilter(null, null, from, null, unit, null, null, null);
            return null;
        }
        JsonNode value = cond.path("defaultValue");
        List<String> days = new ArrayList<>();
        for (JsonNode v : value)
            days.add(
                    v.isNumber()
                            ? java.time.Instant.ofEpochMilli(v.asLong())
                                    .atZone(ZONE)
                                    .toLocalDate()
                                    .toString()
                            : day(v.asText()));
        return new DateFilter(
                null, null, null, null, null, null, days.get(0), days.get(days.size() - 1));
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
    static ObjectNode canvasStyle(JsonNode template) {
        ObjectNode style = template.deepCopy();
        style.put("backgroundColor", CANVAS_BACKGROUND);
        style.put("backgroundColorSelect", true);
        style.put("backgroundType", "backgroundColor");
        return style;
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
        // One flat colour per series; a stack keeps square parts, or every part looks like a pill.
        boolean bars = type.startsWith("bar") || DataEaseDualAxis.is(type);
        if (bars) {
            basic.put("gradient", false);
            basic.put("radiusColumnBar", type.contains("-stack") ? "rightAngle" : "topRoundAngle");
            basic.put("columnBarRightAngleRadius", BAR_RADIUS);
        }
        if (type.endsWith("-horizontal")) {
            // The names' own rules would run through the bars; the scale has upright ones, and is
            // left out altogether where every bar already says its number.
            boolean said = "bar-horizontal".equals(type);
            ObjectNode axes = obj(view, "customStyle");
            obj(obj(axes, "yAxis"), "splitLine").put("show", false);
            ObjectNode scale = obj(axes, "xAxis");
            obj(scale, "axisLine").put("show", false);
            obj(scale, "axisLabel").put("show", !said);
            obj(scale, "splitLine").put("show", !said);
        }
        // Above the chart on the right, across from the title: people meet the names first.
        ObjectNode legend = obj(obj(view, "customStyle"), "legend");
        legend.put("hPosition", "right");
        legend.put("vPosition", "top");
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
            case "line", "area", "area-stack" -> {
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
                basic.put("columnWidthRatio", thickness("bar-horizontal".equals(type), limit));
            }
            case DataEaseDualAxis.TYPE -> {
                // Bars and a line on top of each other leave no room for numbers.
                label.put("show", false);
                basic.put("columnWidthRatio", 50);
                basic.put("lineWidth", 2);
                basic.put("lineSymbolSize", 4);
                basic.put("lineSmooth", true);
            }
            case "bar-stack", "bar-group", "bar-stack-horizontal" -> {
                // Numbers on every part of every bar are too many to read.
                label.put("show", false);
                basic.put(
                        "columnWidthRatio", thickness("bar-stack-horizontal".equals(type), limit));
            }
            case "pie", "pie-donut" -> {
                label.put("show", true);
                label.put("position", "outer");
                label.put("reserveDecimalCount", 1);
                // Room for the names around it; the editor's own ring is thin as a wire.
                basic.put("radius", 74);
                basic.put("innerRadius", 62);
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
                if (type.startsWith("table-")) cell.put("tableItemAlign", "left");
                // Merged, a day with twenty rows is one tall cell with the date out of sight.
                cell.put("mergeCells", false);
            }
            default -> {}
        }
        for (String axis : List.of("yAxis", "yAxisExt"))
            for (JsonNode f : view.path(axis)) {
                if (f.isObject()) formatter((ObjectNode) f);
            }
    }

    /** Share of its place a bar fills, in percent: a few bars on a wide card are blocks else. */
    private static int thickness(boolean lying, Integer groups) {
        if (groups != null && groups <= 6) return lying ? 40 : 28;
        return lying ? 60 : 50;
    }

    private static final Set<String> DATE_AXIS =
            Set.of(
                    "line",
                    "area",
                    "bar",
                    "bar-stack",
                    "bar-group",
                    "area-stack",
                    DataEaseDualAxis.TYPE);
    private static final Set<String> SERIES = Set.of("line", "area", "bar", "bar-horizontal");
    private static final Set<String> COARSE_DATES = Set.of("y", "y_Q");
    private static final Set<String> SHORT_DATES = Set.of("y_M", "y_W");

    /**
     * Whether a legend tells people anything: one measure is already named by the title.
     *
     * @return null for charts whose template decides (pies name their slices in the labels)
     */
    static Boolean legend(JsonNode view, String type) {
        if (DataEaseSeries.needed(type) || DataEaseDualAxis.is(type)) return true;
        return SERIES.contains(type)
                ? Boolean.valueOf(
                        view.path("yAxis").size() > 1
                                || !view.path(DataEaseSeries.slot(type)).isEmpty())
                : null;
    }

    static void setLegend(ObjectNode view, String type) {
        Boolean show = legend(view, type);
        if (show != null) obj(obj(view, "customStyle"), "legend").put("show", show.booleanValue());
    }

    /**
     * Number format of the data labels, one entry per measure as the editor's label panel keeps
     * them; without entries the editor prints bare digits.
     */
    static void labelFormats(ObjectNode view, String type) {
        ObjectNode label = obj(obj(view, "customAttr"), "label");
        if (!SERIES.contains(type) || !label.path("show").asBoolean()) return;
        if (!label.path("seriesLabelFormatter").isEmpty()) return;
        ArrayNode formats = label.putArray("seriesLabelFormatter");
        for (JsonNode measure : view.path("yAxis")) {
            ObjectNode one = measure.deepCopy();
            String name = measure.path("chartShowName").asText(measure.path("name").asText());
            one.put("seriesId", measure.path("id").asText());
            one.put("optionLabel", name);
            one.put("optionShowName", name);
            one.put("show", true);
            one.set("color", label.path("color"));
            one.set("fontSize", label.path("fontSize"));
            one.set("position", label.path("position"));
            one.put("showExtremum", false);
            ObjectNode format = one.objectNode();
            if (label.path("labelFormatter") instanceof ObjectNode standard)
                format.setAll(standard);
            if (measure.path("formatterCfg") instanceof ObjectNode own) format.setAll(own);
            format.put("thousandSeparator", true);
            one.set("formatterCfg", format);
            formats.add(one);
        }
    }

    /** What of a chart's look depends on how wide it is. */
    static void suit(ObjectNode view, JsonNode component) {
        angleDates(view, component);
        DataEaseIndicatorTrend.fit(view, component);
    }

    /**
     * Days and months on a narrow chart touch each other, because the editor only hides labels that
     * overlap: they are written at an angle. An angle people chose stays.
     */
    static void angleDates(ObjectNode view, JsonNode component) {
        boolean narrow = component.path("sizeX").asInt(GRID) < WIDE_CHART;
        ObjectNode label = obj(obj(obj(view, "customStyle"), "xAxis"), "axisLabel");
        int angle = label.path("rotate").asInt();
        if (angle != 0 && angle != DATE_LABEL_ANGLE) return;
        label.put("rotate", closeDates(view) && narrow ? DATE_LABEL_ANGLE : 0);
    }

    /**
     * Whether level full dates would touch each other if this chart got narrower. Months are short
     * enough to stay readable at half the width as long as there are not dozens of them.
     */
    static boolean needsWidth(JsonNode view) {
        return closeDates(view)
                && !SHORT_DATES.contains(view.at("/xAxis/0/dateStyle").asText())
                && view.at("/customStyle/xAxis/axisLabel/rotate").asInt() == 0
                && view.at("/customStyle/xAxis/axisLabel/show").asBoolean(true);
    }

    private static boolean closeDates(JsonNode view) {
        JsonNode first = view.path("xAxis").path(0);
        return DATE_AXIS.contains(view.path("type").asText())
                && first.path("deType").asInt() == 1
                && !COARSE_DATES.contains(first.path("dateStyle").asText("y_M_d"));
    }

    /** Thousands separators for a measure the platform puts on a chart. */
    static void formatter(ObjectNode measure) {
        ObjectNode fmt = obj(measure, "formatterCfg");
        if (!fmt.has("type")) fmt.put("type", "auto");
        fmt.put("thousandSeparator", true);
    }
}
