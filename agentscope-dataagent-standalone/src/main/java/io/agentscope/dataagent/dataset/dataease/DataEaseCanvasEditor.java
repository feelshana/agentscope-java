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
import io.agentscope.dataagent.dataset.dataease.DataEaseCanvasBuilder.Source;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardEdit.Add;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardEdit.Update;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Chart;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.DateFilter;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Measure;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Paint;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Reading;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Trend;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Changes a stored dashboard in place: only the components an edit names are touched, charts keep
 * their id (so filters, links and manual styling stay attached), and nothing else moves. Whatever
 * cannot be done is refused before anything is saved.
 */
final class DataEaseCanvasEditor {
    /**
     * @param title new dashboard name, null when unchanged
     * @param changed one line per chart or page part that was changed
     * @param notes consequences worth telling the user
     */
    record Result(
            DataEaseCanvasBuilder.Canvas canvas,
            String title,
            List<String> changed,
            List<String> added,
            List<String> removed,
            List<String> notes,
            List<String> advice) {}

    /** View parts that hold styling, merged when a chart changes its type. */
    private static final List<String> STYLED = List.of("customAttr", "customStyle", "senior");

    /** Field slots only some chart types have; reset when the type changes. */
    private static final List<String> EXTRA_AXES =
            List.of(
                    "xAxisExt",
                    "yAxisExt",
                    "extStack",
                    "extBubble",
                    "extColor",
                    "flowMapStartName",
                    "flowMapEndName");

    /** The period sentence the platform writes in the subtitle. */
    private static final Pattern PERIOD = Pattern.compile("默认统计周期：[^<，]*，可在右侧调整");

    /** How the page's title and the line under it are changed. */
    static final String TITLE_ONLY = "页面标题和副标题可以改：写在最外层的 title 和 subtitle 里，不写在 update 里";

    private static final Pattern LAST_LINE = Pattern.compile("(>)([^<>]+)(</span>\\s*</p>\\s*)$");

    private final ObjectMapper json;
    private final DataEaseCanvasBuilder builder;
    private final List<Source> datasets;
    private final Function<String, JsonNode> fields;
    private final Map<String, Source> loaded = new HashMap<>();

    private DataEasePage page;
    private DataEaseRows rows;

    /** How wide everything was before the edit, by component id. */
    private final Map<String, Integer> widths = new HashMap<>();

    /** Colours and settings of the page itself. */
    private ObjectNode style;

    /** What new and converted charts look like on this page. */
    private DataEaseLook look;

    private final List<String> placedIn = new ArrayList<>();
    private boolean gapClosed;
    private boolean gapLeft;
    private boolean underPage;
    private final List<String> changed = new ArrayList<>();
    private final List<String> added = new ArrayList<>();
    private final List<String> removed = new ArrayList<>();
    private final List<String> notes = new ArrayList<>();
    private final List<String> advice = new ArrayList<>();
    private final List<String> chartIds = new ArrayList<>();
    private boolean slicesKnown;

    /**
     * @param datasets the conversation's datasets; their fields are read only when a change
     *     needs them
     */
    DataEaseCanvasEditor(
            ObjectMapper json,
            DataEaseCanvasBuilder builder,
            List<DataEaseDashboardService.DatasetRef> datasets,
            Function<String, JsonNode> fields) {
        this.json = json;
        this.builder = builder;
        this.datasets = datasets.stream().map(d -> new Source(d.id(), d.name(), null)).toList();
        this.fields = fields;
    }

    /**
     * @param only id of the chart the user picked; anything else in the edit is refused
     * @param dataset id of the dataset the user limited the change to; charts of others and the
     *     page itself are refused
     */
    Result apply(
            DataEaseDashboardEdit edit,
            String only,
            String dataset,
            String dashboardId,
            JsonNode existing) {
        page = DataEasePage.of(json, existing);
        rows =
                new DataEaseRows(
                        page.components(),
                        this::rank,
                        c ->
                                DataEaseDashboardDesigner.needsWidth(
                                        page.views().path(c.path("id").asText())),
                        c -> cells(page.views().path(c.path("id").asText())));
        widths.clear();
        for (JsonNode c : page.components())
            widths.put(c.path("id").asText(), c.path("sizeX").asInt());
        JsonNode componentsBefore = page.components().deepCopy();
        JsonNode viewsBefore = page.views().deepCopy();
        style = canvasStyle(existing);
        look = DataEaseLook.near(style);
        JsonNode styleBefore = style.deepCopy();
        if (only != null) requireOnly(edit, only);
        else if (dataset != null) requireDataset(edit, dataset);
        requireOnce(edit);

        // Places people swapped are theirs from then on: arranging anew would put them back.
        DataEaseLayout had = DataEaseLayout.of(page);
        boolean led = had != null && had != DataEaseLayout.OVERVIEW && list(edit.swap()).isEmpty();
        // Charts come and go in plain rows; a leading chart takes its place again at the end.
        if (led) DataEaseLayout.OVERVIEW.apply(page);
        for (Update u : list(edit.update())) update(u);
        for (List<String> pair : list(edit.swap())) swap(pair);
        Set<String> filled = filledHeadings();
        for (String id : list(edit.remove())) remove(id);
        add(list(edit.add()), dashboardId);
        dropEmptyHeadings(filled);
        if (edit.layout() != null) layout(edit.layout(), had);
        else if (led) arrange(had);
        explainLayout();
        if (edit.dateFilter() != null) period(edit.dateFilter());
        String name = existing.path("name").asText();
        String title = blank(edit.title()) ? null : edit.title().trim();
        if (title != null) title(title, name);
        if (edit.subtitle() != null) subtitle(edit.subtitle().trim());
        if (edit.theme() != null || edit.palette() != null) look(edit, dashboardId);

        if (page.components().equals(componentsBefore)
                && page.views().equals(viewsBefore)
                && style.equals(styleBefore)
                && (title == null || title.equals(name)))
            throw new DatasetException("这次描述和当前仪表盘一致，没有任何改动，未保存", 400);
        if (page.placed().values().stream().noneMatch(p -> onPage(p) && isChart(p)))
            throw new DatasetException("至少要保留一张图；要删除整个仪表盘，请让用户在仪表盘列表里删除", 400);
        return new Result(
                new DataEaseCanvasBuilder.Canvas(
                        style.equals(styleBefore)
                                ? existing.path("canvasStyleData").asText("{}")
                                : style.toString(),
                        page.components().toString(),
                        page.views(),
                        chartIds),
                title,
                changed,
                added,
                removed,
                notes,
                advice);
    }

    /** Somebody has counted the slices of the pies in this edit already. */
    void slicesKnown() {
        slicesKnown = true;
    }

    // ---- what may be touched ----

    private void requireOnly(DataEaseDashboardEdit edit, String only) {
        DataEasePage.Placed picked = page.placed().get(only);
        if (picked == null) throw new DatasetException("用户选中的图表已不在仪表盘中，请让用户重新选择", 409);
        boolean others =
                list(edit.update()).stream().anyMatch(u -> u != null && !only.equals(u.id()))
                        || list(edit.remove()).stream().anyMatch(id -> !only.equals(id))
                        || !list(edit.add()).isEmpty()
                        || !list(edit.swap()).isEmpty()
                        || wholePage(edit);
        if (others)
            throw new DatasetException(
                    "用户选中了图表「"
                            + page.title(picked.component())
                            + "」（id "
                            + only
                            + "），本轮只能用 update 或 remove 改这一张，本次没有保存；要改别的内容，请让用户先取消选中",
                    400);
    }

    private static boolean wholePage(DataEaseDashboardEdit edit) {
        return edit.title() != null
                || edit.subtitle() != null
                || edit.dateFilter() != null
                || edit.theme() != null
                || edit.palette() != null
                || edit.layout() != null;
    }

    private void requireDataset(DataEaseDashboardEdit edit, String dataset) {
        Set<String> charts = new HashSet<>(list(edit.remove()));
        for (Update u : list(edit.update())) if (u != null) charts.add(u.id());
        boolean others =
                charts.stream()
                                .anyMatch(
                                        id ->
                                                id != null
                                                        && !dataset.equals(
                                                                page.views()
                                                                        .path(id)
                                                                        .path("tableId")
                                                                        .asText()))
                        || list(edit.add()).stream()
                                .anyMatch(
                                        a ->
                                                a != null
                                                        && !DataEaseCanvasBuilder.source(
                                                                        a.dataset(), datasets)
                                                                .id()
                                                                .equals(dataset))
                        || !list(edit.swap()).isEmpty()
                        || wholePage(edit);
        if (!others) return;
        String name =
                datasets.stream()
                        .filter(d -> d.id().equals(dataset))
                        .map(Source::name)
                        .findFirst()
                        .orElse(dataset);
        throw new DatasetException(
                "本轮只针对数据集「" + name + "」，不能改其他数据集的图或整个页面，本次没有保存；要改别的内容，请让用户切换范围", 400);
    }

    private static void requireOnce(DataEaseDashboardEdit edit) {
        Set<String> seen = new HashSet<>();
        List<String> ids = new ArrayList<>(list(edit.remove()));
        for (Update u : list(edit.update())) ids.add(u == null ? null : u.id());
        for (String id : ids) {
            if (blank(id)) throw new DatasetException("update 和 remove 都要写图表 id", 400);
            if (!seen.add(id)) throw new DatasetException("图表 " + id + " 在一次修改里出现了两次", 400);
        }
    }

    private DataEasePage.Placed placed(String id) {
        DataEasePage.Placed p = blank(id) ? null : page.placed().get(id.trim());
        if (p == null || !onPage(p))
            throw new DatasetException(
                    "「" + id + "」不在当前仪表盘中，请先用 de_current_dashboard 读取最新的 id", 400);
        return p;
    }

    /** Still there: an earlier step of the same edit may have taken it out. */
    private static boolean onPage(DataEasePage.Placed p) {
        for (JsonNode c : p.parent()) if (c == p.component()) return true;
        return false;
    }

    private boolean isChart(DataEasePage.Placed p) {
        return page.isChart(p.component());
    }

    // ---- change one chart ----

    private static List<String> shown(JsonNode axis) {
        List<String> out = new ArrayList<>();
        for (JsonNode f : axis) {
            String label = f.path("chartShowName").asText("");
            out.add(label.isBlank() ? DataEaseFieldRules.plain(f.path("name").asText()) : label);
        }
        return out;
    }

    private static List<String> counted(JsonNode measures) {
        List<String> out = new ArrayList<>();
        for (JsonNode f : measures)
            out.add(
                    f.path("id").asText()
                            + '|'
                            + f.path("summary").asText()
                            + '|'
                            + DataEaseCompare.of(f)
                            + '|'
                            + f.path("chartShowName").asText(""));
        return out;
    }

    private static String sorting(JsonNode... axes) {
        StringBuilder out = new StringBuilder();
        for (JsonNode axis : axes)
            for (JsonNode f : axis)
                if (DataEaseCanvasBuilder.sorted(f))
                    out.append(f.path("id").asText())
                            .append(f.path("sort").asText())
                            .append(f.path("customSort"))
                            .append(';');
        return out.toString();
    }

    private void update(Update u) {
        DataEasePage.Placed p = placed(u.id());
        ObjectNode component = p.component();
        String before = page.title(component);
        if (DataEasePage.isTitleCard(component)) throw new DatasetException(TITLE_ONLY, 400);
        if (!isChart(p))
            throw new DatasetException("「" + before + "」不是图表，update 只能改图表；文字和图片请让用户在自助报表里改", 400);
        String id = component.path("id").asText();
        ObjectNode view = (ObjectNode) page.views().path(id);
        String label = "图表「" + before + "」";
        requireSameDataset(u, view, label);

        String from = view.path("type").asText(component.path("innerType").asText());
        String type = blank(u.type()) ? from : u.type().trim();
        boolean converted = !type.equals(from);
        boolean refielded = u.dimensions() != null || u.measures() != null;
        boolean known = builder.chartTypes().contains(from);
        if (converted) builder.template(type);
        else if (refielded && !known)
            throw new DatasetException(label + "是平台不支持的类型 " + from + "，不能改它的字段", 400);
        if (converted
                && (!known || "table-info".equals(from))
                && (u.dimensions() == null || u.measures() == null))
            throw new DatasetException(label + "换类型时要写全 dimensions 和 measures", 400);

        List<String> what = new ArrayList<>();
        ArrayNode x = array(view, "xAxis");
        boolean dual = DataEaseDualAxis.is(from);
        ArrayNode y = dual ? DataEaseDualAxis.measures(view) : array(view, "yAxis");
        JsonNode measuresBefore = y.deepCopy();
        DataEaseReading.Shape shapeWas = DataEaseReading.shape(view);
        Reading readingWas = DataEaseReading.read(view);
        List<String> groupsWere = shown(x);
        String daysWere = x.path(0).path("dateStyle").asText();
        String sortWas = sorting(x, y);
        Boolean legendBefore = DataEaseDashboardDesigner.legend(view, from);
        JsonNode had = view.deepCopy();
        Trend trendWas = DataEaseIndicatorTrend.read(view);
        DataEaseRows.Cells cellsWere = cells(view);
        JsonNode splitBefore = DataEaseSeries.of(view);
        Paint paintWas = DataEasePaint.read(view, style);
        DataEasePaint.Shape paintedWas = DataEasePaint.shape(view);
        boolean resplit = u.series() != null || converted;
        boolean refiltered = u.filter() != null;
        if (refiltered && conditions(view).other())
            throw new DatasetException(
                    label + "在自助报表里设了平台读不懂的过滤条件，不能在这里改，本次没有保存；请让用户在自助报表里修改这张图的过滤条件", 400);
        if (refielded) {
            ArrayNode[] axes = axes(u, view, type, x, y, label);
            x = axes[0];
            y = axes[1];
            if (u.dimensions() != null) what.add("table-info".equals(type) ? "列" : "维度");
            if (u.measures() != null) what.add("指标");
        }
        if (converted || refielded) DataEaseCanvasBuilder.checkShape(type, x, y, label);
        if (!blank(u.granularity())) {
            DataEaseCanvasBuilder.granularity(x, u.granularity(), type, label);
            what.add("日期分组");
        }
        Trend trendNow = null;
        if (DataEaseIndicatorTrend.is(type)) {
            trendNow = trend(u, trendWas, daysWere, x);
            if (!trendNow.same(trendWas) && trendWas != null) what.add("大数和对比");
        } else if (u.value() != null || u.compares() != null)
            throw new DatasetException(
                    label + "不是指标趋势图，不能写 value 和 compares；折线图和柱状图的环比、同比写在指标的 compare 里", 400);
        DataEaseCompare.settle(x, y, label);
        DataEaseCanvasBuilder.refuseMislabelled(label, u.title(), list(u.measures()), x, y);
        ObjectNode split = null;
        if (resplit) {
            split = split(u, view, type, splitBefore, label);
            boolean first = u.limit() == null ? limited(view) : u.limit() > 0;
            DataEaseCanvasBuilder.checkSplit(type, split != null, x, y, first, label);
            what.add("拆分");
        }
        if (u.sort() != null) {
            if (blank(u.sort().field())) throw new DatasetException("sort 要写 field", 400);
            view.putArray("sortPriority");
            what.add("排序");
        }
        if (u.sort() != null || u.limit() != null || refielded)
            DataEaseCanvasBuilder.order(
                    x, y, u.sort(), u.limit() == null ? limited(view) : u.limit() > 0);
        if (converted || refielded) DataEaseReading.unset(view);
        if (converted) {
            convert(view, component, from, type, DataEaseCanvasBuilder.groups(u.limit(), u.sort()));
            what.add("类型");
        }
        view.set("xAxis", x);
        if (converted || refielded || u.sort() != null || !dual)
            DataEaseDualAxis.put(view, type, y);
        boolean trend = DataEaseIndicatorTrend.is(type);
        if (trend) {
            DataEaseIndicatorTrend.write(view, converted ? null : trendWas, trendNow);
            if (converted || y.size() != measuresBefore.size()) DataEaseIndicatorTrend.lines(view);
        }
        if (resplit && DataEaseSeries.possible(type)) {
            view.putArray(DataEaseSeries.slot(type));
            if (split != null) DataEaseCanvasBuilder.series(view, type, split);
        }
        if (refielded) dropStaleFields(view, x, y, measuresBefore);
        // Widths somebody has set stay; a new column then gets the editor's usual one.
        if (converted
                || refielded
                        && DataEaseColumns.table(view)
                        && (DataEaseColumns.fitted(had) || DataEaseColumns.untouched(had)))
            DataEaseColumns.fit(view);
        if (converted || refielded || resplit) {
            // A legend people switched on or off themselves stays that way.
            JsonNode shown = view.path("customStyle").path("legend").path("show");
            if (legendBefore == null || shown.asBoolean(true) == legendBefore)
                DataEaseDashboardDesigner.setLegend(view, type);
            DataEaseDashboardDesigner.labelFormats(view, type);
        }
        if (converted || refielded) DataEaseFormats.spread(view);
        boolean ends =
                DataEaseCompare.over(type, x, y) != null
                        || DataEaseCompare.over(from, had.path("xAxis"), measuresBefore) != null;
        if (refiltered) {
            view.set(
                    "customFilter",
                    new DataEaseChartFilter(json)
                            .write(
                                    u.filter(),
                                    u.filter().isEmpty()
                                            ? Map.of()
                                            : byName(view.path("tableId").asText(), label),
                                    x.path(0),
                                    DataEaseCompare.over(type, x, y)));
            what.add("筛选条件");
        } else if (ends)
            view.set("customFilter", new DataEaseChartFilter(json).recut(had, type, x, y));
        if (p.container() == null
                && DataEaseDashboardDesigner.rank(from) == 0
                && DataEaseDashboardDesigner.rank(type) == 0) rows.resized(component, cellsWere);
        if (converted || refielded || !blank(u.granularity()))
            DataEaseDashboardDesigner.suit(view, component);
        if (u.limit() != null) {
            if (u.limit() == 0) {
                // A detail table loads while it is scrolled; without a limit it reads every row.
                boolean rows = "table-info".equals(view.path("type").asText());
                view.put("resultMode", rows ? "custom" : "all");
                view.put("resultCount", 1000);
            } else DataEaseCanvasBuilder.limit(view, u.limit());
            what.add("条数");
        }
        // Last: what a line is called depends on everything above.
        if (u.settled() != null) {
            DataEaseReading.write(view, u.settled(), look.theme());
            if (u.reading().any()) what.add("辅助线和刻度");
        } else if (u.reading().any())
            throw new DatasetException(label + "是平台不认识的图，不能设轴的范围和辅助线，请让用户在自助报表里设", 400);
        else if (converted || refielded || resplit || u.limit() != null || !blank(u.granularity()))
            DataEaseReading.carry(view, readingWas, shapeWas, groupsWere, shown(x), look.theme());
        boolean painted = u.color() != null || u.colorOf() != null;
        if (painted || converted || refielded || resplit) {
            DataEasePaint.Shape shape = DataEasePaint.shape(view);
            boolean regrouped =
                    !shown(x).equals(groupsWere)
                            || !java.util.Objects.equals(splitBefore, DataEaseSeries.of(view));
            Paint paint = DataEasePaint.carried(paintWas, paintedWas, shape, regrouped);
            try {
                paint = DataEasePaint.settle(paint, u.color(), u.colorOf(), shape, v -> v);
            } catch (DatasetException e) {
                throw new DatasetException(label + "：" + e.getMessage(), e.status());
            }
            DataEasePaint.write(view, DataEasePaint.read(view, style), paint, look);
            if (painted) what.add("颜色");
        }
        String now = before;
        if (!blank(u.title())) {
            now = u.title().trim();
            view.put("title", now);
            component.put("name", now);
            component.put("label", now);
            what.add("标题");
        }
        if (u.dateFilter() != null || !blank(u.dateField())) {
            cover(id, view, u.dateFilter(), u.dateField(), label);
            what.add(Boolean.FALSE.equals(u.dateFilter()) ? "不受日期筛选影响" : "受日期筛选影响");
        }
        if (what.isEmpty()) throw new DatasetException(label + "没有写要改什么", 400);
        // What is different now, not what the request listed.
        List<String> said = new ArrayList<>();
        if (converted) said.add(DataEaseWords.turnedInto(type));
        if (!shown(x).equals(groupsWere)) said.add(DataEaseWords.groupedBy(type, shown(x)));
        if (!counted(y).equals(counted(measuresBefore)))
            said.add(DataEaseWords.measuring(shown(y)));
        if (!blank(u.granularity()) && !x.path(0).path("dateStyle").asText().equals(daysWere))
            said.add(DataEaseWords.every(u.granularity().trim()) + "一个点");
        if (resplit) {
            String now2 = split == null ? "" : split.path("name").asText();
            String was2 = splitBefore == null ? "" : splitBefore.path("name").asText();
            if (!now2.equals(was2))
                said.add(split == null ? "不再拆分" : "按「" + DataEaseFieldRules.plain(now2) + "」拆分");
        }
        if (trendNow != null) said.addAll(DataEaseIndicatorTrend.said(trendWas, trendNow));
        if (refiltered)
            said.add(u.filter().isEmpty() ? "去掉筛选条件" : "只看" + DataEaseWords.conditions(u.filter()));
        if (u.limit() != null) said.add(DataEaseWords.showing(u.limit()));
        else if (!converted && !sorting(x, y).equals(sortWas)) said.add("排序");
        said.addAll(
                DataEaseReading.said(
                        readingWas,
                        DataEaseReading.read(view),
                        shapeWas,
                        DataEaseReading.shape(view)));
        if (painted) said.addAll(DataEasePaint.said(paintWas, DataEasePaint.read(view, style)));
        if (!now.equals(before)) said.add("标题改为「" + now + "」");
        if (u.dateFilter() != null || !blank(u.dateField()))
            said.add(Boolean.FALSE.equals(u.dateFilter()) ? "不随日期筛选变化" : "随日期筛选变化");
        changed.add("「" + before + "」：" + String.join("、", said.isEmpty() ? what : said));
        chartIds.add(id);
        if (converted || refielded || u.limit() != null)
            advise(view, view.path("tableId").asText());
    }

    /** What the cells show after the change; the rules have settled it when they ran before. */
    private static Trend trend(Update u, Trend was, String daysWere, JsonNode x) {
        if (u.trend() != null) return u.trend();
        String days = DataEaseIndicatorTrend.granularity(x);
        return DataEaseIndicatorTrend.settle(
                u.value(),
                u.compares(),
                was,
                days,
                !x.path(0).path("dateStyle").asText().equals(daysWere),
                DataEaseIndicatorTrend.usual(days));
    }

    /** What a key figure takes of its line. */
    private static DataEaseRows.Cells cells(JsonNode view) {
        int count = DataEaseIndicatorTrend.cells(view);
        // Worked out now: the chart itself may change before anybody asks.
        int[] heights = new int[DataEaseDashboardDesigner.GRID + 1];
        for (int across = 1; across < heights.length; across++)
            heights[across] = DataEaseDashboardDesigner.cellsHeight(view, across);
        return new DataEaseRows.Cells(count, across -> heights[across]);
    }

    /** A chart's own conditions as the platform can say them. */
    private DataEaseChartFilter.Stored conditions(JsonNode view) {
        if (!DataEaseChartFilter.filtered(view))
            return new DataEaseChartFilter.Stored(List.of(), false);
        Map<String, JsonNode> byId = new HashMap<>();
        for (JsonNode f : byName(view.path("tableId").asText(), "这张图").values())
            byId.put(f.path("id").asText(), f);
        return DataEaseChartFilter.read(view, byId::get);
    }

    /** The field a chart is split by after the change; null for none. */
    private ObjectNode split(Update u, JsonNode view, String type, JsonNode before, String label) {
        if (u.series() == null)
            return before != null && DataEaseSeries.possible(type)
                    ? ((ObjectNode) before).deepCopy()
                    : null;
        if (u.series().isBlank()) return null;
        if (before != null && u.series().trim().equals(before.path("name").asText()))
            return ((ObjectNode) before).deepCopy();
        return builder.dimension(byName(view.path("tableId").asText(), label), u.series());
    }

    private void requireSameDataset(Update u, JsonNode view, String label) {
        if (blank(u.dataset())) return;
        String current = view.path("tableId").asText();
        if (!DataEaseCanvasBuilder.source(u.dataset(), datasets).id().equals(current))
            throw new DatasetException(label + "不能直接换数据集：请用 remove 删掉它，再用 add 新增一张", 400);
    }

    /** New field slots; a field already on the chart keeps its name, format and grouping. */
    private ArrayNode[] axes(
            Update u, JsonNode view, String type, ArrayNode oldX, ArrayNode oldY, String label) {
        String datasetId = view.path("tableId").asText();
        ArrayNode x = json.createArrayNode();
        ArrayNode y = json.createArrayNode();
        if ("table-info".equals(type)) {
            if (u.dimensions() == null)
                throw new DatasetException(label + "是明细表，要显示的列全部写在 dimensions 里", 400);
            List<String> columns = new ArrayList<>(u.dimensions());
            for (Measure m : list(u.measures())) columns.add(m.field());
            for (String name : columns) {
                JsonNode kept = named(oldX, name, null);
                x.add(
                        kept != null
                                ? kept.deepCopy()
                                : DataEaseCanvasBuilder.field(byName(datasetId, label), name)
                                        .deepCopy());
            }
            return new ArrayNode[] {x, y};
        }
        if (u.dimensions() == null) x = oldX;
        else
            for (String name : u.dimensions()) {
                JsonNode kept = named(oldX, name, null);
                x.add(
                        kept != null && "d".equals(kept.path("groupType").asText("d"))
                                ? kept.deepCopy()
                                : builder.dimension(byName(datasetId, label), name));
            }
        if (u.measures() == null) y = oldY;
        else
            for (Measure m : u.measures()) {
                if (m == null || blank(m.field())) throw new DatasetException("指标缺少字段名", 400);
                y.add(measure(m, oldY, type, datasetId, label));
            }
        return new ArrayNode[] {x, y};
    }

    private ObjectNode measure(
            Measure m, ArrayNode old, String type, String datasetId, String label) {
        JsonNode kept = named(old, m.field(), m.agg());
        if (kept == null) {
            ObjectNode fresh = builder.measure(byName(datasetId, label), m, type);
            DataEaseDashboardDesigner.formatter(fresh);
            return fresh;
        }
        ObjectNode copy = kept.deepCopy();
        String compared = DataEaseCompare.of(kept);
        if (!java.util.Objects.equals(compared, DataEaseCompare.named(m.compare()))) {
            ObjectNode fresh = builder.measure(byName(datasetId, label), m, type);
            if (m.compare() == null) DataEaseDashboardDesigner.formatter(fresh);
            fresh.set("sort", kept.path("sort"));
            return fresh;
        }
        String had = kept.path("summary").asText();
        if (!blank(m.agg()) && !m.agg().trim().equalsIgnoreCase(had)) {
            ObjectNode fresh = builder.measure(byName(datasetId, label), m, type);
            copy.set("summary", fresh.path("summary"));
            // A name people chose stays; the platform's default follows the aggregation.
            String shown = kept.path("chartShowName").asText("");
            Measure plain = new Measure(m.field(), null, null, m.compare());
            if (shown.isEmpty() || shown.equals(DataEaseCanvasBuilder.showName(plain, had)))
                copy.set("chartShowName", fresh.path("chartShowName"));
        }
        if (!blank(m.label())) copy.put("chartShowName", m.label().trim());
        DataEaseFormats.refit(copy, had, m);
        return copy;
    }

    /** A field already in the slot, preferring the entry with the wanted aggregation. */
    private static JsonNode named(ArrayNode axis, String name, String agg) {
        JsonNode found = null;
        if (name == null) return null;
        for (JsonNode f : axis) {
            if (!name.trim().equals(f.path("name").asText())) continue;
            if (blank(agg) || agg.trim().equalsIgnoreCase(f.path("summary").asText())) return f;
            if (found == null) found = f;
        }
        return found;
    }

    /** Whether someone asked for the first few only; 1000 is the self-report's own ceiling. */
    static boolean limited(JsonNode view) {
        return "custom".equals(view.path("resultMode").asText())
                && view.path("resultCount").asInt(1000) < 1000;
    }

    /** Settings that name fields no longer on the chart would hide or mislabel the new ones. */
    private static void dropStaleFields(
            ObjectNode view, ArrayNode x, ArrayNode y, JsonNode measuresBefore) {
        Set<String> ids = new HashSet<>();
        x.forEach(f -> ids.add(f.path("id").asText()));
        y.forEach(f -> ids.add(f.path("id").asText()));
        if (view.path("sortPriority") instanceof ArrayNode priority)
            for (int i = priority.size() - 1; i >= 0; i--)
                if (!ids.contains(priority.get(i).path("id").asText())) priority.remove(i);
        if (y.equals(measuresBefore)) return;
        JsonNode attr = view.path("customAttr");
        if (attr.path("tooltip").path("seriesTooltipFormatter") instanceof ArrayNode a)
            a.removeAll();
        if (attr.path("label").path("seriesLabelFormatter") instanceof ArrayNode a) a.removeAll();
    }

    /**
     * Another chart type in the same place: the new type's look, plus whatever people had changed
     * by hand on the old one (its difference from what the platform would have drawn).
     */
    private void convert(
            ObjectNode view, ObjectNode component, String from, String to, Integer limit) {
        Integer had = limited(view) ? Integer.valueOf(view.path("resultCount").asInt()) : null;
        ObjectNode target = styled(to, limit != null ? limit : had);
        ObjectNode base = builder.chartTypes().contains(from) ? styled(from, had) : null;
        for (String part : STYLED) {
            JsonNode next = target.path(part);
            JsonNode mine = view.path(part);
            if (base != null && mine.isObject() && next instanceof ObjectNode o) {
                JsonNode position = o.path("label").path("position").deepCopy();
                carry(base.path(part), mine, o);
                // Where labels can go differs by chart type.
                if (!position.isMissingNode() && o.path("label") instanceof ObjectNode l)
                    l.set("position", position);
            }
            if (!next.isMissingNode()) view.set(part, next);
        }
        // The settings of an indicator trend's cells mean nothing to any other chart.
        if (!DataEaseIndicatorTrend.is(to) && view.path("customAttr") instanceof ObjectNode attr)
            attr.remove("indicatorTrend");
        for (String slot : EXTRA_AXES)
            if (target.has(slot)) view.set(slot, target.get(slot));
            else view.remove(slot);
        for (String key : List.of("render", "isPlugin", "plugin"))
            if (target.has(key)) view.set(key, target.get(key));
        view.put("type", to);
        JsonNode shell = builder.template(to).path("component");
        for (String key : List.of("component", "innerType", "render", "isPlugin"))
            if (shell.has(key)) component.set(key, shell.get(key));
    }

    private ObjectNode styled(String type, Integer limit) {
        JsonNode template = builder.template(type);
        ObjectNode view = template.path("view").deepCopy();
        ObjectNode component = template.path("component").deepCopy();
        DataEaseDashboardDesigner.style(view, component, type, limit);
        builder.paint(look, view, component);
        return view;
    }

    private static void carry(JsonNode base, JsonNode mine, ObjectNode target) {
        for (Map.Entry<String, JsonNode> e : mine.properties()) {
            JsonNode was = base.path(e.getKey());
            JsonNode now = e.getValue();
            if (now.equals(was)) continue;
            if (now.isObject() && target.path(e.getKey()) instanceof ObjectNode o)
                carry(was, now, o);
            else target.set(e.getKey(), now.deepCopy());
        }
    }

    // ---- page parts ----

    private void swap(List<String> pair) {
        if (pair == null || pair.size() != 2 || pair.get(0).equals(pair.get(1)))
            throw new DatasetException("swap 的每一项须是两个不同组件的 id", 400);
        DataEasePage.Placed a = placed(pair.get(0));
        DataEasePage.Placed b = placed(pair.get(1));
        if (a.parent() != b.parent()) throw new DatasetException("这两个组件不在同一个页面或标签页里，不能互换位置", 400);
        for (String key : List.of("x", "y", "sizeX", "sizeY")) {
            JsonNode mine = a.component().path(key);
            a.component().set(key, b.component().path(key));
            b.component().set(key, mine);
        }
        changed.add("「" + page.title(a.component()) + "」与「" + page.title(b.component()) + "」互换位置");
    }

    private void remove(String id) {
        DataEasePage.Placed p = placed(id);
        ObjectNode c = p.component();
        String title = page.title(c);
        if (DataEasePage.isContainer(c))
            throw new DatasetException("「" + title + "」是组合或标签页，里面还有内容，请让用户在自助报表里删除", 400);
        for (int i = p.parent().size() - 1; i >= 0; i--)
            if (p.parent().get(i) == c) p.parent().remove(i);
        String key = c.path("id").asText();
        for (ObjectNode cond : page.conditions()) forget(cond, key);
        if (DataEasePage.isFilter(c)) replacePeriod(null);
        removed.add(title);
        if (p.container() == null) {
            if (rows.close(c)) gapClosed = true;
            else gapLeft = true;
        }
        page.views().remove(key);
    }

    private void add(List<Add> charts, String dashboardId) {
        if (charts.isEmpty()) return;
        int drag = page.maxDragId();
        List<DataEaseDashboardDesigner.Item> items = new ArrayList<>();
        for (Add a : charts) {
            if (a == null) continue;
            Chart chart = a.chart();
            Source source = load(DataEaseCanvasBuilder.source(a.dataset(), datasets));
            DataEaseCanvasBuilder.Drawn drawn =
                    builder.draw(
                            chart,
                            source,
                            DataEaseCanvasBuilder.fieldsByName(source.fields()),
                            dashboardId);
            String title = drawn.view().path("title").asText();
            builder.paint(look, drawn.view(), drawn.component());
            if (a.color() != null || a.colorOf() != null)
                DataEasePaint.write(
                        drawn.view(),
                        null,
                        DataEasePaint.settle(
                                null,
                                a.color(),
                                a.colorOf(),
                                DataEasePaint.shape(drawn.view()),
                                v -> v),
                        look);
            if (builder.dragIds()) drawn.component().put("_dragId", ++drag);
            page.views().set(drawn.id(), drawn.view());
            for (ObjectNode cond : page.dateConditions()) uncover(cond, drawn.id());
            if (a.dateFilter() != null || !blank(a.dateField()))
                cover(drawn.id(), drawn.view(), a.dateFilter(), a.dateField(), "图表「" + title + "」");
            else coverByDefault(drawn.id(), drawn.view(), source, title);
            int[] size =
                    DataEaseDashboardDesigner.preferredSize(
                            drawn.view(), a.limit(), a.width(), a.height());
            int before = page.components().size();
            if (!place(a, drawn, source, size, dashboardId, drag + 1))
                items.add(
                        new DataEaseDashboardDesigner.Item(
                                drawn.component(),
                                drawn.view(),
                                drawn.type(),
                                drawn.id(),
                                source.id(),
                                "",
                                size[0],
                                size[1],
                                false));
            else {
                drag += page.components().size() - before;
                page.components().add(drawn.component());
                DataEaseDashboardDesigner.suit(drawn.view(), drawn.component());
            }
            added.add(title);
            chartIds.add(drawn.id());
            advise(drawn.view(), source.id());
        }
        if (items.isEmpty()) return;
        underPage = true;
        DataEaseDashboardDesigner.placeRows(items, page.bottom());
        for (DataEaseDashboardDesigner.Item item : items) {
            page.components().add(item.component());
            DataEaseDashboardDesigner.suit(item.fresh(), item.component());
        }
    }

    // ---- where charts go ----

    /** A block of the page: from under its heading to the next heading, or the whole page. */
    private record Section(ObjectNode heading, String name, int from, int to) {}

    private int rank(JsonNode component) {
        if (DataEasePage.isContainer(component) || !page.isChart(component))
            return DataEaseRows.OTHER;
        return DataEaseDashboardDesigner.rank(
                page.views().path(component.path("id").asText()).path("type").asText());
    }

    private List<Section> sections() {
        List<ObjectNode> headings = new ArrayList<>();
        for (JsonNode c : page.components())
            if (DataEasePage.isHeading(c)) headings.add((ObjectNode) c);
        if (headings.isEmpty()) return List.of(new Section(null, null, 1, page.bottom()));
        headings.sort(java.util.Comparator.comparingInt(h -> h.path("y").asInt()));
        List<Section> out = new ArrayList<>();
        for (int i = 0; i < headings.size(); i++) {
            ObjectNode h = headings.get(i);
            int next =
                    i + 1 < headings.size() ? headings.get(i + 1).path("y").asInt() : page.bottom();
            int from = h.path("y").asInt() + h.path("sizeY").asInt();
            out.add(new Section(h, DataEasePage.text(h), from, next));
        }
        return out;
    }

    /** Puts a new chart into the section it belongs to, adding the section when it is missing. */
    private boolean place(
            Add a,
            DataEaseCanvasBuilder.Drawn drawn,
            Source source,
            int[] size,
            String dashboardId,
            int dragId) {
        List<Section> sections = sections();
        boolean headed = sections.get(0).heading() != null;
        String name =
                blank(a.section())
                        ? DataEaseDashboardDesigner.autoSection(
                                drawn.type(),
                                DataEaseCanvasBuilder.dateFirst(drawn.view()),
                                datasets.size() > 1 ? source.name() : null)
                        : a.section().trim();
        Section home = headed ? home(sections, name, a, drawn, source) : sections.get(0);
        if (home != null) {
            if (!rows.place(drawn.component(), size[0], size[1], home.from(), home.to()))
                return false;
            if (home.name() != null) placedIn.add(home.name());
            return true;
        }
        int top = page.bottom();
        int mine = DataEaseDashboardDesigner.rank(drawn.type());
        if (mine == 0) top = sections.get(0).heading().path("y").asInt();
        else if (mine < 3)
            for (Section s : sections)
                if (DataEaseDashboardDesigner.DETAIL.equals(s.name()))
                    top = s.heading().path("y").asInt();
        int headingHeight = DataEaseDashboardDesigner.SECTION_HEIGHT;
        if (!rows.insert(drawn.component(), top, headingHeight + size[1])) return false;
        drawn.component().put("y", top + headingHeight).put("sizeY", size[1]);
        ObjectNode heading =
                builder.designer().heading(name, top, dashboardId, page.views(), dragId);
        if (look.theme() != DataEaseTheme.LIGHT) look.theme().paintText(heading, false);
        page.components().add(heading);
        placedIn.add(name);
        return true;
    }

    /** The section of that name, else the one that already holds the most similar charts. */
    private Section home(
            List<Section> sections,
            String name,
            Add a,
            DataEaseCanvasBuilder.Drawn drawn,
            Source source) {
        for (Section s : sections) if (name.equals(s.name())) return s;
        if (!blank(a.section())) return null;
        int mine = DataEaseDashboardDesigner.rank(drawn.type());
        Section best = null;
        int most = 0;
        for (Section s : sections) {
            int score = 0;
            for (JsonNode c : page.components()) {
                int y = c.path("y").asInt();
                int kind = rank(c);
                if (y < s.from() || y >= s.to() || kind == DataEaseRows.OTHER) continue;
                if (mine == 0 || mine == 3) score += kind == mine ? 1 : 0;
                else if (kind != 0
                        && kind != 3
                        && source.id()
                                .equals(
                                        page.views()
                                                .path(c.path("id").asText())
                                                .path("tableId")
                                                .asText())) score += kind == mine ? 3 : 2;
            }
            if (score > most) {
                most = score;
                best = s;
            }
        }
        return best;
    }

    private Set<String> filledHeadings() {
        Set<String> out = new HashSet<>();
        for (Section s : sections())
            if (s.heading() != null && rows.occupied(s.from(), s.to()))
                out.add(s.heading().path("id").asText());
        return out;
    }

    /** A heading goes with the last chart under it. */
    private void dropEmptyHeadings(Set<String> filled) {
        for (int i = 0; i < filled.size(); i++)
            for (Section s : sections()) {
                if (s.heading() == null
                        || !filled.contains(s.heading().path("id").asText())
                        || rows.occupied(s.from(), s.to())) continue;
                ArrayNode all = page.components();
                for (int k = all.size() - 1; k >= 0; k--)
                    if (all.get(k) == s.heading()) all.remove(k);
                page.views().remove(s.heading().path("id").asText());
                rows.close(s.heading());
                notes.add("「" + s.name() + "」下面已经没有内容，区块标题一并去掉了");
                break;
            }
    }

    private void explainLayout() {
        if (!placedIn.isEmpty())
            notes.add(
                    "新增的图放进了"
                            + String.join(
                                    "、",
                                    placedIn.stream().distinct().map(n -> "「" + n + "」").toList())
                            + "区块");
        if (underPage) notes.add("新增的图放在页面末尾：要放的位置不是整齐的行，原有内容没有移动");
        if (gapClosed || (!added.isEmpty() && !underPage))
            notes.add("版面已自动对齐，没有点名的图只调整了位置或大小，设置没有改动");
        if (gapLeft) notes.add("删除后原位置留空：那里不是整齐的行，其他图表没有移动；可在自助报表里拖动补位");
    }

    // ---- the page as a whole ----

    private ObjectNode canvasStyle(JsonNode existing) {
        try {
            JsonNode read = json.readTree(existing.path("canvasStyleData").asText("{}"));
            return read instanceof ObjectNode o ? o : json.createObjectNode();
        } catch (java.io.IOException e) {
            throw new DatasetException("当前仪表盘样式数据无法解析", 502);
        }
    }

    private void look(DataEaseDashboardEdit edit, String dashboardId) {
        DataEaseTheme was = DataEaseTheme.of(style);
        DataEaseLook next =
                new DataEaseLook(
                        edit.theme() == null ? look.theme() : DataEaseTheme.named(edit.theme()),
                        edit.palette() == null
                                ? look.palette()
                                : DataEasePalette.named(edit.palette()));
        boolean themed = edit.theme() != null && next.theme() != was;
        boolean recolored = next.palette() != look.palette();
        if (!themed && !recolored) return;
        // Colours of a page somebody painted in the editor are all changed together.
        boolean keep = was != null || !themed;
        DataEasePage all = DataEasePage.over(page.components(), page.views());
        int kept =
                themed ? builder.paint(next, all, style, dashboardId, keep) : recolored(all, next);
        if (themed)
            changed.add(
                    "整页外观：" + (was == null ? "自定义" : was.label()) + " → " + next.theme().label());
        if (recolored)
            changed.add("整页配色：" + look.palette().label() + " → " + next.palette().label());
        look = next;
        if (kept > 0) notes.add(DataEasePaint.kept(kept));
        if (!keep) notes.add("这页的颜色有人在自助报表里改过，换外观时一起换掉了；不合适可以撤销");
        if (themed && style.path("backgroundImageEnable").asBoolean())
            notes.add("页面的背景图没有动，可以在自助报表里去掉");
    }

    /** Other colours for the charts; cards, words and tables stay as they are. */
    private int recolored(DataEasePage all, DataEaseLook next) {
        int kept = 0;
        for (DataEasePage.Placed p : all.placed().values())
            if (all.isChart(p.component())
                    && page.views().get(p.component().path("id").asText())
                            instanceof ObjectNode view)
                if (DataEasePaint.read(view, style) != null)
                    kept += DataEasePaint.keeping(view, style, next, () -> {}) ? 1 : 0;
                else DataEasePaint.follow(view, next);
        if (style.at("/component/chartColor/basicStyle") instanceof ObjectNode basic) {
            ArrayNode list = basic.putArray("colors");
            next.colors().forEach(list::add);
        }
        return kept;
    }

    private void layout(String wanted, DataEaseLayout had) {
        DataEaseLayout next = DataEaseLayout.named(wanted);
        arrange(next);
        gapClosed = false;
        gapLeft = false;
        underPage = false;
        if (next == had) return;
        changed.add("整页版式：" + (had == null ? "自定义" : had.label()) + " → " + next.label());
        notes.add("整页重新排过，图表和文字都还在");
    }

    private void arrange(DataEaseLayout next) {
        DataEasePage now = DataEasePage.over(page.components(), page.views());
        next.apply(now);
        for (JsonNode c : page.components())
            if (now.isChart(c)) {
                ObjectNode view = (ObjectNode) page.views().get(c.path("id").asText());
                DataEaseDashboardDesigner.angleDates(view, c);
                // How comparisons are written may be people's choice as long as the width stays.
                if (!java.util.Objects.equals(
                        widths.get(c.path("id").asText()), c.path("sizeX").asInt()))
                    DataEaseIndicatorTrend.fit(view, c);
            }
    }

    private void title(String title, String dashboardName) {
        changed.add("仪表盘名称 → 「" + title + "」");
        String safe = Matcher.quoteReplacement(DataEaseDashboardDesigner.escape(title));
        ObjectNode card = titleCard();
        if (card != null) {
            Matcher strong = DataEasePage.STRONG.matcher(DataEasePage.html(card));
            if (strong.find()) {
                html(card, strong.replaceFirst("$1" + safe + "$3"));
                return;
            }
        }
        String old = DataEaseDashboardDesigner.escape(dashboardName);
        for (JsonNode c : page.components())
            if (DataEasePage.isText(c) && !old.isBlank() && DataEasePage.html(c).contains(old)) {
                html((ObjectNode) c, DataEasePage.html(c).replaceFirst(Pattern.quote(old), safe));
                return;
            }
        notes.add("页面上没有找到原来的标题文字，只改了仪表盘名称");
    }

    private void subtitle(String subtitle) {
        ObjectNode card = titleCard();
        String html = card == null ? "" : DataEasePage.html(card);
        Matcher line = LAST_LINE.matcher(html);
        if (html.indexOf("</p>") == html.lastIndexOf("</p>") || !line.find())
            throw new DatasetException("页面上没有平台写的副标题，不能修改；请让用户在自助报表里改这段文字", 400);
        html(
                card,
                line.replaceFirst(
                        "$1"
                                + Matcher.quoteReplacement(
                                        DataEaseDashboardDesigner.escape(subtitle))
                                + "$3"));
        changed.add("副标题");
    }

    private ObjectNode titleCard() {
        for (JsonNode c : page.components()) if (DataEasePage.isTitleCard(c)) return (ObjectNode) c;
        return null;
    }

    private static void html(ObjectNode text, String html) {
        ((ObjectNode) text.path("propValue")).put("textValue", html);
    }

    // ---- date filter ----

    private void period(DateFilter filter) {
        if (!blank(filter.field()) || filter.fields() != null)
            throw new DatasetException(
                    "已有的日期筛选只能改默认时间范围；要换某张图所用的日期字段，在 update 里写"
                            + " \"dateFilter\":true,\"dateField\":\"字段名\"",
                    400);
        DataEaseDashboardDesigner.requireDays(filter);
        List<ObjectNode> dates = page.dateConditions();
        if (dates.isEmpty())
            throw new DatasetException("页面上没有日期范围筛选，不能改默认时间范围；请让用户在自助报表里添加查询组件", 400);
        if (dates.size() > 1)
            throw new DatasetException("页面上有 " + dates.size() + " 个日期范围筛选，请让用户在自助报表里修改", 400);
        ObjectNode cond = dates.get(0);
        String was = DataEaseDashboardDesigner.periodOf(cond);
        builder.designer().period(cond, filter);
        cond.put("timeGranularity", "date");
        cond.put("timeGranularityMultiple", "daterange");
        String now = DataEaseDashboardDesigner.periodText(filter);
        replacePeriod(now);
        changed.add("默认时间范围：" + was + " → " + now);
    }

    /** Keeps the platform's own period sentence true; other words on the page stay. */
    private void replacePeriod(String period) {
        for (JsonNode c : page.components()) {
            if (!DataEasePage.isText(c)) continue;
            String html = DataEasePage.html(c);
            String next =
                    period == null
                            ? html.replaceFirst("(　｜　)?" + PERIOD.pattern(), "")
                            : PERIOD.matcher(html)
                                    .replaceFirst(
                                            Matcher.quoteReplacement(
                                                    "默认统计周期：" + period + "，可在右侧调整"));
            if (!next.equals(html)) html((ObjectNode) c, next);
        }
    }

    private void cover(String id, JsonNode view, Boolean wanted, String dateField, String label) {
        List<ObjectNode> dates = page.dateConditions();
        if (Boolean.FALSE.equals(wanted)) {
            if (!blank(dateField))
                throw new DatasetException(label + "写了 dateFilter:false，就不要写 dateField", 400);
            dates.forEach(cond -> uncover(cond, id));
            return;
        }
        if (dates.size() != 1)
            throw new DatasetException(
                    dates.isEmpty()
                            ? "页面上没有日期范围筛选，" + label + "不能关联；请让用户在自助报表里添加查询组件"
                            : "页面上有多个日期范围筛选，请让用户在自助报表里设置" + label + "的关联",
                    400);
        String datasetId = view.path("tableId").asText();
        List<String> options = new ArrayList<>();
        String field = dateField(dates.get(0), id, view, dateField, options, label);
        if (field == null)
            throw new DatasetException(
                    label
                            + (options.isEmpty()
                                    ? "所用的数据集没有日期字段，不能受日期筛选影响"
                                    : "所用的数据集有多个日期字段（"
                                            + String.join("、", options)
                                            + "），请写 dateField"),
                    400);
        cover(dates.get(0), id, field);
    }

    private void coverByDefault(String id, JsonNode view, Source source, String title) {
        List<ObjectNode> dates = page.dateConditions();
        if (dates.isEmpty()) return;
        if (dates.size() > 1) {
            notes.add("页面上有多个日期筛选，新图「" + title + "」没有关联任何一个");
            return;
        }
        List<String> options = new ArrayList<>();
        String field = dateField(dates.get(0), id, view, null, options, "图表「" + title + "」");
        if (field != null) cover(dates.get(0), id, field);
        else if (options.isEmpty()) notes.add("「" + title + "」的数据集没有日期字段，不受日期筛选影响");
        else
            throw new DatasetException(
                    "数据集「"
                            + source.name()
                            + "」有多个日期字段（"
                            + String.join("、", options)
                            + "），请给图表「"
                            + title
                            + "」写 dateField，或写 dateFilter:false",
                    400);
    }

    /**
     * Which date field the filter uses for a chart: the named one, the one other charts of the
     * same dataset use, the chart's own date dimension, or the dataset's only date field.
     *
     * @param options filled with the dataset's date fields when none of these decides
     */
    private String dateField(
            ObjectNode cond,
            String id,
            JsonNode view,
            String wanted,
            List<String> options,
            String label) {
        String datasetId = view.path("tableId").asText();
        if (!blank(wanted)) {
            JsonNode f = DataEaseCanvasBuilder.field(byName(datasetId, label), wanted);
            if (f.path("deType").asInt() != 1)
                throw new DatasetException("字段「" + wanted + "」不是日期字段", 400);
            return f.path("id").asText();
        }
        Map<String, Integer> used = new LinkedHashMap<>();
        for (Map.Entry<String, JsonNode> e : cond.path("checkedFieldsMap").properties()) {
            String field = e.getValue().asText();
            if (field.isBlank() || e.getKey().equals(id)) continue;
            if (datasetId.equals(page.views().path(e.getKey()).path("tableId").asText()))
                used.merge(field, 1, Integer::sum);
        }
        if (!used.isEmpty())
            return used.entrySet().stream().max(Map.Entry.comparingByValue()).get().getKey();
        for (JsonNode f : view.path("xAxis"))
            if (f.path("deType").asInt() == 1) return f.path("id").asText();
        String only = null;
        for (Map.Entry<String, JsonNode> e : byName(datasetId, label).entrySet())
            if (e.getValue().path("deType").asInt() == 1) {
                options.add(e.getKey());
                only = e.getValue().path("id").asText();
            }
        return options.size() == 1 ? only : null;
    }

    private void cover(ObjectNode cond, String id, String field) {
        uncover(cond, id);
        for (ObjectNode part : parts(cond)) {
            array(part, "checkedFields").add(id);
            object(part, "checkedFieldsMap").put(id, field);
        }
    }

    /** Leaves the chart known to the condition but not covered, as the editor stores it. */
    private void uncover(ObjectNode cond, String id) {
        for (ObjectNode part : parts(cond)) {
            drop(array(part, "checkedFields"), id);
            object(part, "checkedFieldsMap").put(id, "");
        }
        for (String key : DataEaseDashboardDesigner.PER_VIEW) {
            ObjectNode map = object(cond, key);
            if (map.has(id)) continue;
            if (key.contains("Start") || key.contains("End")) map.put(id, "");
            else map.putArray(id);
        }
    }

    private void forget(ObjectNode cond, String id) {
        for (ObjectNode part : parts(cond)) {
            drop(array(part, "checkedFields"), id);
            object(part, "checkedFieldsMap").remove(id);
        }
        for (String key : DataEaseDashboardDesigner.PER_VIEW)
            if (cond.path(key) instanceof ObjectNode map) map.remove(id);
    }

    /** The condition itself and its first tree level, which repeats the same links. */
    private static List<ObjectNode> parts(ObjectNode cond) {
        List<ObjectNode> out = new ArrayList<>(List.of(cond));
        if (cond.path("treeCheckedList").path(0) instanceof ObjectNode tree) out.add(tree);
        return out;
    }

    private static void drop(ArrayNode ids, String id) {
        for (int i = ids.size() - 1; i >= 0; i--) if (id.equals(ids.get(i).asText())) ids.remove(i);
    }

    // ---- helpers ----

    private Source load(Source ref) {
        return loaded.computeIfAbsent(ref.id(), id -> new Source(id, ref.name(), fields.apply(id)));
    }

    private Map<String, JsonNode> byName(String datasetId, String label) {
        for (Source s : datasets)
            if (s.id().equals(datasetId))
                return DataEaseCanvasBuilder.fieldsByName(load(s).fields());
        throw new DatasetException(label + "用的数据集不在本对话里，不能改它的字段；请让用户先在页面上添加这个数据集", 400);
    }

    private void advise(JsonNode view, String datasetId) {
        if (slicesKnown && view.path("type").asText().startsWith("pie")) return;
        Source source = loaded.get(datasetId);
        List<String> dims = new ArrayList<>();
        view.path("xAxis").forEach(f -> dims.add(f.path("name").asText()));
        List<Measure> measures = new ArrayList<>();
        DataEaseDualAxis.measures(view)
                .forEach(f -> measures.add(new Measure(f.path("name").asText(), null, null)));
        Chart chart =
                new Chart(
                        view.path("type").asText(),
                        view.path("title").asText(),
                        dims,
                        measures,
                        null,
                        limited(view) ? Integer.valueOf(view.path("resultCount").asInt()) : null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null);
        advice.addAll(
                DataEaseCanvasBuilder.advise(
                        new DataEaseDashboardSpec(null, List.of(chart)),
                        source == null ? json.createObjectNode() : source.fields()));
    }

    private ArrayNode array(ObjectNode parent, String key) {
        return parent.path(key) instanceof ArrayNode a ? a : parent.putArray(key);
    }

    private ObjectNode object(ObjectNode parent, String key) {
        return parent.path(key) instanceof ObjectNode o ? o : parent.putObject(key);
    }

    private static <T> List<T> list(List<T> values) {
        return values == null ? List.of() : values;
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
