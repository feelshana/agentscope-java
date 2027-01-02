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
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Chart;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Measure;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Trend;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Expands a {@link DataEaseDashboardSpec} into DataEase canvas JSON. Each new chart starts from the
 * component and view DataEase itself creates for that chart type (exported from the 2.10.15
 * frontend by scripts/dataease/export-defaults.mjs), so the editor opens it like a hand-made one.
 */
@Component
public class DataEaseCanvasBuilder {
    static final String DEFAULTS = "dataease/defaults-v2.10.15.json";
    static final int GRID_COLUMNS = 72;
    static final Set<String> AGGREGATIONS =
            Set.of("sum", "avg", "max", "min", "count", "count_distinct");
    private static final Set<String> AXIS_CHARTS =
            Set.of(
                    "bar",
                    "bar-horizontal",
                    "line",
                    "area",
                    "bar-stack",
                    "bar-group",
                    "bar-stack-horizontal",
                    "area-stack");
    private static final Set<String> PIE_CHARTS = Set.of("pie", "pie-donut");
    private static final AtomicLong SEQUENCE = new AtomicLong();

    /** Canvas save payload parts plus a readable summary for the assistant. */
    public record Canvas(
            String canvasStyleData,
            String componentData,
            ObjectNode canvasViewInfo,
            List<String> chartIds) {}

    /** One dataset of the dashboard with its chart fields ({@code dimensionList}/{@code quotaList}). */
    public record Source(String id, String name, JsonNode fields) {}

    private final ObjectMapper json;
    private final JsonNode defaults;
    private java.time.Clock clock = java.time.Clock.system(DataEaseDashboardDesigner.ZONE);

    /** Fixes "today" for the date filter default (tests). */
    DataEaseCanvasBuilder withClock(java.time.Clock clock) {
        this.clock = clock;
        return this;
    }

    public DataEaseCanvasBuilder(ObjectMapper json) {
        this(json, DEFAULTS);
    }

    @Autowired
    public DataEaseCanvasBuilder(ObjectMapper json, DataEaseProperties properties) {
        this(json, properties.getTemplates());
    }

    /**
     * @param templates classpath resource with one template per chart type, exported from the
     *     target DataEase editor (open-source source or a customized live editor)
     */
    public DataEaseCanvasBuilder(ObjectMapper json, String templates) {
        this.json = json;
        String resource = templates == null || templates.isBlank() ? DEFAULTS : templates;
        try (InputStream in = getClass().getClassLoader().getResourceAsStream(resource)) {
            if (in == null) throw new IllegalStateException("缺少 " + resource);
            this.defaults = json.readTree(in);
        } catch (IOException e) {
            throw new IllegalStateException("无法读取 " + resource, e);
        }
        ObjectNode types = (ObjectNode) defaults.path("types");
        for (String split : SPLIT_TYPES)
            if (!types.has(split) && types.has(DataEaseSeries.plain(split)))
                types.set(split, split(types.path(DataEaseSeries.plain(split)).deepCopy(), split));
        if (!types.has(DataEaseDualAxis.TYPE) && types.has("bar"))
            types.set(
                    DataEaseDualAxis.TYPE, DataEaseDualAxis.template(types.path("bar").deepCopy()));
        if (!types.has(DataEaseIndicatorTrend.TYPE) && types.has("indicator"))
            types.set(
                    DataEaseIndicatorTrend.TYPE,
                    DataEaseIndicatorTrend.template(types.path("indicator").deepCopy()));
    }

    private static final List<String> SPLIT_TYPES =
            List.of("bar-stack", "bar-group", "bar-stack-horizontal", "area-stack");

    /** The editor starts a split chart from the same settings as the plain one. */
    private static JsonNode split(JsonNode template, String type) {
        ((ObjectNode) template.path("view")).put("type", type);
        ObjectNode component = (ObjectNode) template.path("component");
        component.put("innerType", type);
        if (component.has("icon")) component.put("icon", type);
        return template;
    }

    public Set<String> chartTypes() {
        Set<String> types = new java.util.LinkedHashSet<>();
        defaults.path("types").fieldNames().forEachRemaining(types::add);
        return types;
    }

    public Canvas build(
            DataEaseDashboardSpec spec, String datasetId, String dashboardId, JsonNode fields) {
        return build(spec, datasetId, null, dashboardId, fields);
    }

    public Canvas build(
            DataEaseDashboardSpec spec,
            String datasetId,
            String datasetName,
            String dashboardId,
            JsonNode fields) {
        return build(spec, List.of(new Source(datasetId, datasetName, fields)), dashboardId);
    }

    /**
     * Expands the assistant's description into a full page: title card and date filter, section
     * headings, charts laid out in flush rows with one visual style (DataEaseDashboardDesigner).
     * With several datasets every chart names its dataset; KPI cards share one overview block,
     * each dataset's trend and comparison charts get a block of their own, tables come last.
     */
    public Canvas build(DataEaseDashboardSpec spec, List<Source> sources, String dashboardId) {
        if (spec == null || spec.charts() == null || spec.charts().isEmpty())
            throw new DatasetException("仪表盘至少需要一个图表", 400);
        if (sources == null || sources.isEmpty()) throw new DatasetException("没有数据集", 400);
        Map<String, Map<String, JsonNode>> fieldsOf = new LinkedHashMap<>();
        for (Source s : sources) fieldsOf.put(s.id(), fieldsByName(s.fields()));
        boolean multi = sources.size() > 1;

        ObjectNode views = json.createObjectNode();
        List<String> ids = new ArrayList<>();
        List<DataEaseDashboardDesigner.Item> items = new ArrayList<>();
        Map<String, DataEaseDashboardSpec.Paint> paints = new LinkedHashMap<>();
        boolean dragIds = dragIds();
        for (Chart chart : spec.charts()) {
            if (chart == null) continue;
            boolean filtered = !Boolean.FALSE.equals(chart.dateFilter());
            Source source = source(chart.dataset(), sources);
            Drawn drawn = draw(chart, source, fieldsOf.get(source.id()), dashboardId);
            String type = drawn.type();
            int[] size =
                    DataEaseDashboardDesigner.preferredSize(
                            drawn.view(), chart.limit(), chart.width(), chart.height());
            String section =
                    chart.section() != null && !chart.section().isBlank()
                            ? chart.section().trim()
                            : DataEaseDashboardDesigner.autoSection(
                                    type, dateFirst(drawn.view()), multi ? source.name() : null);
            items.add(
                    new DataEaseDashboardDesigner.Item(
                            drawn.component(),
                            drawn.view(),
                            type,
                            drawn.id(),
                            source.id(),
                            section,
                            size[0],
                            size[1],
                            filtered));
            views.set(drawn.id(), drawn.view());
            ids.add(drawn.id());
            if (chart.paint() != null) paints.put(drawn.id(), chart.paint());
        }

        DataEaseDashboardDesigner designer = designer();
        int dragId = 0;
        for (DataEaseDashboardDesigner.Item item : items)
            if (dragIds) item.component().put("_dragId", ++dragId);
        String firstName = sources.get(0).name();
        String title =
                spec.title() == null || spec.title().isBlank()
                        ? (firstName == null ? "仪表盘" : firstName + " 仪表盘")
                        : spec.title().trim();
        List<DataEaseDashboardDesigner.Source> designed = new ArrayList<>();
        for (Source src : sources)
            designed.add(
                    new DataEaseDashboardDesigner.Source(
                            src.id(), src.name(), fieldsOf.get(src.id())));
        DataEaseDashboardDesigner.Page page =
                designer.compose(
                        items,
                        title,
                        spec.subtitle(),
                        spec.dateFilter(),
                        designed,
                        DataEaseLayout.named(spec.layout()),
                        dashboardId,
                        dragId);
        views.setAll(page.extraViews());

        ObjectNode canvasStyle =
                DataEaseDashboardDesigner.canvasStyle(defaults.path("canvasStyle"));
        DataEasePage drawn = DataEasePage.over(page.components(), views);
        DataEaseLook look = DataEaseLook.named(spec.theme(), spec.palette());
        paint(look, drawn, canvasStyle, dashboardId, false);
        paints.forEach((id, p) -> DataEasePaint.write((ObjectNode) views.get(id), null, p, look));
        // One date range needs no button: without it the charts follow as soon as it is picked.
        for (JsonNode c : page.components())
            if (DataEasePage.isFilter(c)
                    && views.at("/" + c.path("id").asText() + "/customStyle/component")
                            instanceof ObjectNode style) style.putArray("btnList");
        return new Canvas(canvasStyle.toString(), page.components().toString(), views, ids);
    }

    // ---- looks ----

    /**
     * Gives the whole page a look, what stands inside tabs and groups included.
     *
     * @param keep leaves colours alone that somebody gave to a single chart
     * @return how many charts kept theirs
     */
    int paint(
            DataEaseLook look,
            DataEasePage page,
            ObjectNode canvasStyle,
            String dashboardId,
            boolean keep) {
        DataEaseTheme theme = look.theme();
        JsonNode before = canvasStyle.deepCopy();
        int kept = 0;
        theme.paintCanvas(canvasStyle, look.colors());
        for (DataEasePage.Placed p : page.placed().values()) {
            ObjectNode c = p.component();
            if (DataEasePage.isText(c)) theme.paintText(c, DataEasePage.isTitleCard(c));
            else if (DataEasePage.isFilter(c))
                theme.paintQuery(
                        queryView(page.views(), c, dashboardId),
                        c,
                        p.container() == null && page.inHeader(c));
            else if (DataEasePage.isContainer(c)) theme.paintContainer(c);
            else if (page.isChart(c)
                    && page.views().path(c.path("id").asText()) instanceof ObjectNode view) {
                if (!keep) paint(look, view, c);
                else if (DataEasePaint.keeping(view, before, look, () -> paint(look, view, c)))
                    kept++;
            }
        }
        return kept;
    }

    void paint(DataEaseLook look, JsonNode view, ObjectNode component) {
        if (view instanceof ObjectNode v) look.theme().paintChart(v, component, look.colors());
    }

    /** The view that holds a filter's colours, made when the page has none yet. */
    private ObjectNode queryView(ObjectNode views, ObjectNode component, String dashboardId) {
        String id = component.path("id").asText();
        if (views.get(id) instanceof ObjectNode had && had.at("/customStyle/component").isObject())
            return had;
        ObjectNode view =
                views.get(id) instanceof ObjectNode had
                        ? had
                        : defaults.at("/layout/rich-text/view").isObject()
                                ? defaults.at("/layout/rich-text/view").deepCopy()
                                : json.createObjectNode();
        view.put("id", id);
        view.put("title", "查询组件");
        view.put("type", "VQuery");
        view.put("render", "antv");
        // Like our texts: without a dataset the editor asks for no data.
        view.put("dataFrom", "dataset");
        view.putNull("tableId");
        if (dashboardId != null) view.put("sceneId", dashboardId);
        ObjectNode style =
                (view.get("customStyle") instanceof ObjectNode o
                                ? o
                                : view.putObject("customStyle"))
                        .putObject("component");
        style.put("show", true);
        style.put("titleShow", false);
        style.put("title", "");
        style.put("titleLayout", "left");
        style.put("layout", "horizontal");
        style.put("labelShow", true);
        style.put("fontSize", "14");
        style.put("fontSizeBtn", "14");
        for (String plain : List.of("fontWeight", "fontStyle", "fontWeightBtn", "fontStyleBtn"))
            style.put(plain, "");
        style.putArray("btnList").add("sure");
        style.put("borderWidth", 1);
        style.put("placeholderShow", true);
        style.put("placeholderSize", 14);
        style.put("nameboxSpacing", 8);
        style.put("queryConditionWidth", 227);
        style.put("queryConditionSpacing", 16);
        style.put("queryConditionHeight", 32);
        views.set(id, view);
        return view;
    }

    /** A chart expanded from its description, not placed on the page yet. */
    record Drawn(String id, String type, ObjectNode view, ObjectNode component) {}

    /** Expands one chart description into its native view and component. */
    Drawn draw(Chart chart, Source source, Map<String, JsonNode> byName, String dashboardId) {
        String type = chart.type() == null ? "" : chart.type().trim();
        JsonNode template = template(type);
        String id = nextId();
        String title = chart.title() == null || chart.title().isBlank() ? type : chart.title();
        ObjectNode view = template.path("view").deepCopy();
        view.put("id", id);
        view.put("title", title);
        view.put("tableId", source.id());
        if (dashboardId != null) view.put("sceneId", dashboardId);
        axes(view, type, chart, byName);
        if (chart.limit() != null) limit(view, chart.limit());
        ObjectNode component = template.path("component").deepCopy();
        component.put("id", id);
        component.put("name", title);
        component.put("label", title);
        // "prepare" is a freshly dropped chart without a dataset; the editor only renders
        // the chart area (and requests data) once the component is "ready".
        component.put("state", "ready");
        component.remove("_dragId"); // numbered by the page it goes onto
        DataEaseDashboardDesigner.style(view, component, type, groups(chart.limit(), chart.sort()));
        DataEaseDashboardDesigner.setLegend(view, type);
        DataEaseDashboardDesigner.labelFormats(view, type);
        DataEaseFormats.spread(view);
        if (DataEaseColumns.table(view)) DataEaseColumns.fit(view);
        if (chart.reading() != null)
            DataEaseReading.write(view, chart.reading(), DataEaseTheme.LIGHT);
        if (DataEaseIndicatorTrend.is(type)) {
            DataEaseIndicatorTrend.write(view, null, trend(chart));
            DataEaseIndicatorTrend.lines(view);
        }
        return new Drawn(id, type, view, component);
    }

    /** What the cells show when nobody said: the last period with its usual comparisons. */
    private static Trend trend(Chart chart) {
        return chart.trend() != null
                ? chart.trend()
                : new Trend(
                        DataEaseIndicatorTrend.LATEST,
                        DataEaseIndicatorTrend.usual(chart.granularity()));
    }

    /** Template of a chart type; refuses types the platform cannot make. */
    JsonNode template(String type) {
        JsonNode template = defaults.path("types").path(type);
        if (template.isMissingNode())
            throw new DatasetException(
                    "不支持的图表类型 " + type + "，可选：" + String.join("、", chartTypes()), 400);
        return template;
    }

    /** Whether the target editor numbers components with _dragId (customized editors). */
    boolean dragIds() {
        for (JsonNode t : defaults.path("types"))
            if (t.path("component").has("_dragId")) return true;
        return false;
    }

    DataEaseDashboardDesigner designer() {
        return new DataEaseDashboardDesigner(json, defaults.path("layout"), clock, dragIds());
    }

    static void limit(ObjectNode view, int limit) {
        if (limit < 1 || limit > 10000) throw new DatasetException("limit 须在 1 到 10000 之间", 400);
        view.put("resultMode", "custom");
        view.put("resultCount", limit);
    }

    /** The dataset a chart reads: named by name or id; may be omitted with one dataset. */
    static Source source(String wanted, List<Source> sources) {
        if (wanted == null || wanted.isBlank()) {
            if (sources.size() == 1) return sources.get(0);
            throw new DatasetException("选了多个数据集，每个图表须写 dataset，可选：" + names(sources), 400);
        }
        String w = wanted.trim();
        for (Source s : sources) if (w.equals(s.id()) || w.equals(s.name())) return s;
        throw new DatasetException("没有数据集「" + w + "」，可选：" + names(sources), 400);
    }

    private static String names(List<Source> sources) {
        return String.join("、", sources.stream().map(Source::name).toList());
    }

    /** Fields of several datasets as one list, for checks that only look at field types. */
    public static JsonNode mergedFields(ObjectMapper json, List<Source> sources) {
        ObjectNode out = json.createObjectNode();
        ArrayNode dims = out.putArray("dimensionList");
        ArrayNode quotas = out.putArray("quotaList");
        for (Source s : sources) {
            s.fields().path("dimensionList").forEach(dims::add);
            s.fields().path("quotaList").forEach(quotas::add);
        }
        return out;
    }

    /** Whether a chart's first dimension is a date (trend charts group by it). */
    static boolean dateFirst(JsonNode view) {
        JsonNode x = view.path("xAxis");
        return x.isArray() && !x.isEmpty() && x.get(0).path("deType").asInt() == 1;
    }

    private void axes(ObjectNode view, String type, Chart chart, Map<String, JsonNode> byName) {
        List<String> dims = chart.dimensions() == null ? List.of() : chart.dimensions();
        List<Measure> measures = chart.measures() == null ? List.of() : chart.measures();
        ArrayNode x = json.createArrayNode();
        ArrayNode y = json.createArrayNode();
        if ("table-info".equals(type)) {
            for (String name : dims) x.add(field(byName, name).deepCopy());
            for (Measure m : measures) x.add(field(byName, m.field()).deepCopy());
        } else {
            for (String name : dims) x.add(dimension(byName, name));
            for (Measure m : measures) y.add(measure(byName, m, type));
        }
        String label = "图表「" + (chart.title() == null ? type : chart.title()) + "」";
        checkShape(type, x, y, label);
        granularity(x, chart.granularity(), type, label);
        DataEaseCompare.settle(x, y, label);
        refuseMislabelled(label, chart.title(), measures, x, y);
        order(x, y, chart.sort(), chart.limit() != null);
        view.set("xAxis", x);
        DataEaseDualAxis.put(view, type, y);
        boolean split = chart.series() != null && !chart.series().isBlank();
        checkSplit(type, split, x, y, limited(chart.limit()), label);
        if (split) series(view, type, dimension(byName, chart.series()));
        String over = DataEaseCompare.over(type, x, y);
        if (chart.filter() != null && !chart.filter().isEmpty() || over != null)
            view.set(
                    "customFilter",
                    new DataEaseChartFilter(json)
                            .write(
                                    chart.filter() == null ? List.of() : chart.filter(),
                                    byName,
                                    x.path(0),
                                    over));
    }

    private static boolean limited(Integer limit) {
        return limit != null && limit > 0;
    }

    /** What a chart can be split by, and what a split chart cannot do as well. */
    static void checkSplit(
            String type, boolean split, ArrayNode x, ArrayNode y, boolean limited, String label) {
        if (!split) {
            require(!DataEaseSeries.needed(type), label + "是堆叠或分组图，须写 series（按哪个字段拆分）");
            return;
        }
        require(DataEaseSeries.possible(type), label + "这种图不能再按字段拆分，可用柱状图、条形图、折线图或面积图");
        require(y.size() == 1, label + "按字段拆分时只能有 1 个指标");
        require(!limited, label + "按字段拆分后不能只显示前几个：自助报表按拆分后的行数截取，会漏掉一部分");
        require(!DataEaseCompare.any(y), label + "不能一边拆分一边看环比或同比");
    }

    /** Puts the field a chart is split by where its type keeps it. */
    static void series(ObjectNode view, String type, ObjectNode field) {
        field.put("sort", "none");
        view.putArray(DataEaseSeries.slot(type)).add(field);
    }

    /** How many dimensions and measures each chart type takes. */
    static void checkShape(String type, ArrayNode x, ArrayNode y, String label) {
        if (AXIS_CHARTS.contains(type)) {
            require(x.size() == 1, label + "需要且只能有 1 个维度");
            require(y.size() >= 1, label + "至少需要 1 个指标");
            require(
                    y.size() == 1 || !DataEaseCompare.any(y),
                    label + "看环比或同比时只能放这 1 个指标：百分比和原值差得太远，画在一起看不清；请另加一张图");
        } else if (DataEaseDualAxis.is(type)) {
            require(
                    x.size() == 1 && x.get(0).path("deType").asInt() == 1,
                    label + "是柱线组合图，需要且只能有 1 个日期维度");
            require(y.size() == 2, label + "是柱线组合图，正好要 2 个指标：第一个用左轴，第二个用右轴");
        } else if (PIE_CHARTS.contains(type)) {
            require(x.size() == 1 && y.size() == 1, label + "需要 1 个维度和 1 个指标");
        } else if ("indicator".equals(type)) {
            require(x.isEmpty() && y.size() == 1, label + "只能有 1 个指标，不能有维度");
        } else if (DataEaseIndicatorTrend.is(type)) {
            require(
                    x.size() == 1 && x.get(0).path("deType").asInt() == 1,
                    label + "是指标趋势图，需要且只能有 1 个日期维度");
            require(!y.isEmpty(), label + "是指标趋势图，至少要 1 个指标");
            require(
                    y.size() <= DataEaseIndicatorTrend.MEASURES,
                    label + "最多放 " + DataEaseIndicatorTrend.MEASURES + " 个指标，再多每格就太窄；请另加一张");
            require(
                    !DataEaseCompare.any(y),
                    label
                            + "的环比、同比写在图的 compares 里，不写在指标里，如"
                            + " \"compares\":[\"day_mom\",\"month_yoy\"]");
            Set<String> ids = new java.util.HashSet<>();
            for (JsonNode f : y)
                require(
                        ids.add(f.path("id").asText()),
                        label
                                + "里「"
                                + f.path("name").asText()
                                + "」只能放一次：自助报表按字段区分每一格，同一个字段的两种算法会串在一起");
            require(DataEaseCompare.over(type, x, y) != null, DataEaseIndicatorTrend.coarse());
        } else if ("table-normal".equals(type)) {
            require(x.size() >= 1 && y.size() >= 1, label + "需要至少 1 个维度和 1 个指标");
            Map<String, Boolean> compared = new java.util.HashMap<>();
            for (JsonNode f : y) {
                String id = f.path("id").asText();
                boolean compares = DataEaseCompare.of(f) != null;
                Boolean had = compared.put(id, compares);
                require(
                        had == null || !had && !compares,
                        label
                                + "里「"
                                + f.path("name").asText()
                                + "」不能同时显示原值和环比：自助报表的表格里同一个字段只能出现一次；请另加一张环比图");
            }
        } else if ("table-info".equals(type)) {
            require(!x.isEmpty(), "明细表至少需要一列");
        }
    }

    private static final List<String> COMPARING = List.of("环比", "同比", "增长率");

    /**
     * A chart called 环比 that shows the plain value misleads: refuse unless it compares or a field
     * says so.
     */
    static void refuseMislabelled(
            String label, String title, List<Measure> measures, ArrayNode x, ArrayNode y) {
        List<String> names = new ArrayList<>();
        if (title != null) names.add(title);
        for (Measure m : measures) if (m != null && m.label() != null) names.add(m.label());
        for (String word : COMPARING) {
            if (names.stream().noneMatch(n -> n.contains(word))) continue;
            for (JsonNode f : (Iterable<JsonNode>) () -> concat(x, y)) {
                if (f.path("name").asText().contains(word)) return;
                if (DataEaseCompare.called(f, word)) return;
            }
            throw new DatasetException(
                    label
                            + "的标题或显示名写了“"
                            + word
                            + "”，但图上显示的是原值。要看环比或同比，请在指标里写 compare（mom 环比、yoy 同比），图要按日、按月或按年画；"
                            + "要在数字下面看对比，请用指标趋势图 indicator-trend",
                    400);
        }
    }

    /** How many groups a chart will show at most, null when nobody can say. */
    static Integer groups(Integer limit, DataEaseDashboardSpec.Sort sort) {
        if (limit != null && limit > 0) return limit;
        return sort == null || sort.values().isEmpty() ? null : (Integer) sort.values().size();
    }

    /** Sorts by the named field; "Top N" without an order ranks by the first measure. */
    static void order(ArrayNode x, ArrayNode y, DataEaseDashboardSpec.Sort sort, boolean limited) {
        if (sort != null && sort.field() != null) {
            if (sort.inSequence()) {
                sequence(x, y, sort, limited);
                return;
            }
            String order = sort.order() == null ? "desc" : sort.order();
            if (!Set.of("asc", "desc").contains(order))
                throw new DatasetException("排序方向只能是 desc、asc 或 sequence（按先后）", 400);
            JsonNode by = shown(x, y, sort.field().trim());
            for (JsonNode f : (Iterable<JsonNode>) () -> concat(x, y))
                if (f == by) sorted((ObjectNode) f, order);
                else if (sorted(f)) sorted((ObjectNode) f, "none");
            return;
        }
        if (!limited || y.isEmpty() || (!x.isEmpty() && x.get(0).path("deType").asInt() == 1))
            return;
        for (JsonNode f : (Iterable<JsonNode>) () -> concat(x, y)) if (sorted(f)) return;
        // "Top N" without an order returns arbitrary rows; rank by the first measure.
        ((ObjectNode) y.get(0)).put("sort", "desc");
    }

    /**
     * The editor's own "custom sort": it is applied to the rows that came back, so together with
     * "the first five" it would put five arbitrary groups in order.
     */
    private static void sequence(
            ArrayNode x, ArrayNode y, DataEaseDashboardSpec.Sort sort, boolean limited) {
        if (limited) throw new DatasetException("按先后排列时不能只显示前几个", 400);
        String wanted = sort.field().trim();
        ObjectNode by = null;
        for (JsonNode f : x)
            if (by == null && wanted.equals(f.path("name").asText())) by = (ObjectNode) f;
        if (by == null) throw new DatasetException("按先后排列只能用图上的分组字段，图上没有「" + wanted + "」", 400);
        boolean had = CUSTOM.equals(by.path("sort").asText());
        if (sort.values().isEmpty() && !had)
            throw new DatasetException("按「" + wanted + "」先后排列要在 values 里按顺序写出取值", 400);
        for (JsonNode f : (Iterable<JsonNode>) () -> concat(x, y))
            if (f != by && sorted(f)) sorted((ObjectNode) f, "none");
        by.put("sort", CUSTOM);
        if (sort.values().isEmpty()) return;
        ArrayNode values = by.putArray("customSort");
        sort.values().forEach(values::add);
    }

    private static void sorted(ObjectNode field, String order) {
        if (CUSTOM.equals(field.path("sort").asText())) field.putArray("customSort");
        field.put("sort", order);
    }

    /** What the self-report calls an order written out value by value. */
    static final String CUSTOM = "custom_sort";

    /** The field on the chart a sort means: by its name, else by what the chart calls it. */
    private static JsonNode shown(ArrayNode x, ArrayNode y, String wanted) {
        List<java.util.function.Function<JsonNode, String>> names =
                List.of(
                        f -> f.path("name").asText(),
                        f -> f.path("chartShowName").asText(""),
                        f -> DataEaseFieldRules.plain(f.path("name").asText()));
        for (var name : names)
            for (ArrayNode axis : List.of(y, x))
                for (JsonNode f : axis) if (wanted.equals(name.apply(f))) return f;
        List<String> known = new ArrayList<>();
        concat(x, y).forEachRemaining(f -> known.add(f.path("name").asText()));
        throw new DatasetException(
                "图上没有「" + wanted + "」，排序字段只能写图上已用的：" + String.join("、", known), 400);
    }

    static boolean sorted(JsonNode field) {
        return Set.of("asc", "desc", CUSTOM).contains(field.path("sort").asText());
    }

    private static java.util.Iterator<JsonNode> concat(ArrayNode a, ArrayNode b) {
        List<JsonNode> all = new ArrayList<>();
        a.forEach(all::add);
        b.forEach(all::add);
        return all.iterator();
    }

    private static final Map<String, String> DATE_STYLES =
            Map.of("day", "y_M_d", "week", "y_W", "month", "y_M", "quarter", "y_Q", "year", "y");

    /** Sets the DataEase date grouping of the date dimension; refuses it on a chart without one. */
    static void granularity(ArrayNode x, String granularity, String type, String label) {
        if (granularity == null || granularity.isBlank()) return;
        String style = DATE_STYLES.get(granularity.trim().toLowerCase(Locale.ROOT));
        if (style == null)
            throw new DatasetException(
                    "granularity 只能是 day、week、month、quarter 或 year，不支持按“"
                            + granularity.trim()
                            + "”分组",
                    400);
        boolean dated = false;
        if (!"table-info".equals(type))
            for (JsonNode f : x)
                if (f.path("deType").asInt() == 1) {
                    ((ObjectNode) f).put("dateStyle", style);
                    dated = true;
                }
        require(dated, label + "没有日期维度，不能设 granularity");
    }

    /** The spec's name of a DataEase date grouping, the stored code when it has none. */
    static String granularityOf(String dateStyle) {
        for (Map.Entry<String, String> e : DATE_STYLES.entrySet())
            if (e.getValue().equals(dateStyle)) return e.getKey();
        return dateStyle;
    }

    ObjectNode dimension(Map<String, JsonNode> byName, String name) {
        JsonNode f = field(byName, name);
        if (!"d".equals(f.path("groupType").asText()))
            throw new DatasetException("字段「" + name + "」是指标，不能作维度", 400);
        return f.deepCopy();
    }

    ObjectNode measure(Map<String, JsonNode> byName, Measure m, String type) {
        if (m == null || m.field() == null) throw new DatasetException("指标缺少字段名", 400);
        JsonNode f = countable(byName, m.field());
        boolean group = !quota(f);
        ObjectNode copy = f.deepCopy();
        String compare = DataEaseCompare.named(m.compare());
        if (compare != null) requireComparable(type, m.field());
        if (!group && copy.path("agg").asBoolean(false)) { // calculated: summary ""
            DataEaseCompare.set(copy, compare);
            if (compare != null || m.label() != null && !m.label().isBlank())
                copy.put("chartShowName", showName(m, ""));
            DataEaseFormats.fit(copy, m);
            return copy;
        }
        String agg =
                m.agg() == null || m.agg().isBlank()
                        ? quota(field(byName, m.field()))
                                ? copy.path("summary").asText("sum")
                                : "count_distinct"
                        : m.agg().trim().toLowerCase(Locale.ROOT);
        if (!AGGREGATIONS.contains(agg))
            throw new DatasetException("不支持的聚合 " + agg + "，可选：" + AGGREGATIONS, 400);
        if ("-1".equals(copy.path("id").asText()) && !"count".equals(agg))
            throw new DatasetException("「记录数*」只能用 count；按某字段去重计数需要该字段在数据集中是指标", 400);
        int deType = copy.path("deType").asInt();
        if (group && deType == 1)
            throw new DatasetException("「" + m.field() + "」是日期字段，不能作指标；计数请用「记录数*」", 400);
        if (group && !COUNTS.contains(agg))
            throw new DatasetException(
                    "「" + m.field() + "」是分组字段，只能数有多少个（count_distinct）或多少条（count），不能求和、平均或取最大最小",
                    400);
        boolean numeric = deType == 2 || deType == 3;
        if (!numeric && !COUNTS.contains(agg))
            throw new DatasetException("字段「" + m.field() + "」不是数值，只能 count 或 count_distinct", 400);
        copy.put("summary", agg);
        copy.put("chartShowName", showName(m, agg));
        DataEaseCompare.set(copy, compare);
        DataEaseFormats.fit(copy, m);
        return copy;
    }

    /** Where DataEase computes a comparison that people can rely on. */
    private static void requireComparable(String type, String field) {
        if ("indicator".equals(type))
            throw new DatasetException(
                    "指标卡做不到「" + field + "」的环比或同比：自助报表只会拿还没过完的当月去比，数会偏低；请改用指标趋势图，数字下面就有对比", 400);
        if (!Set.of("bar", "line", "area", "table-normal").contains(type))
            throw new DatasetException("环比、同比只能用在按日期画的柱状图、折线图、面积图或汇总表上", 400);
    }

    private static final Set<String> COUNTS = Set.of("count", "count_distinct");

    static boolean quota(JsonNode field) {
        return "q".equals(field.path("groupType").asText());
    }

    /**
     * The field a measure reads: a quota as it is; a dimension through the "_copy" quota people
     * made of it for counting, else the dimension itself, which can only be counted.
     */
    static JsonNode countable(Map<String, JsonNode> byName, String name) {
        JsonNode f = field(byName, name);
        if (quota(f)) return f;
        JsonNode copy = byName.get(name.trim() + "_copy");
        return copy != null && quota(copy) ? copy : f;
    }

    /** Name in legends, tooltips and headers: the assistant's label, else a readable default. */
    static String showName(Measure m, String agg) {
        if (m.label() != null && !m.label().isBlank()) return m.label().trim();
        String compare = DataEaseCompare.named(m.compare());
        if (compare != null)
            return showName(new Measure(m.field(), m.agg(), null), agg)
                    + DataEaseCompare.word(compare);
        String name = m.field().trim();
        if (name.endsWith("*")) name = name.substring(0, name.length() - 1);
        if (!name.endsWith("_copy") && !"count_distinct".equals(agg)) return name;
        String base =
                name.endsWith("_copy") ? name.substring(0, name.length() - "_copy".length()) : name;
        return "count_distinct".equals(agg) ? base + "（去重计数）" : base + "（计数）";
    }

    static JsonNode field(Map<String, JsonNode> byName, String name) {
        JsonNode f = name == null ? null : byName.get(name.trim());
        if (f == null) {
            List<String> near = nearest(name == null ? "" : name.trim(), byName.keySet());
            throw new DatasetException(
                    "数据集里没有字段「"
                            + name
                            + "」"
                            + (near.isEmpty() ? "" : "，最接近的是：" + String.join("、", near))
                            + "；字段名须照 de_dataset_fields 返回的原样填写"
                            + (byName.size() <= 15
                                    ? "，全部字段：" + String.join("、", byName.keySet())
                                    : ""),
                    400);
        }
        return f;
    }

    /** Up to three field names sharing the most characters with the wrong name. */
    static List<String> nearest(String wanted, java.util.Collection<String> names) {
        Set<Integer> chars = new java.util.HashSet<>();
        wanted.codePoints().forEach(chars::add);
        record Score(String name, long common) {}
        return names.stream()
                .map(n -> new Score(n, n.codePoints().distinct().filter(chars::contains).count()))
                .filter(s -> s.common() > 0)
                .sorted(java.util.Comparator.comparingLong(Score::common).reversed())
                .limit(3)
                .map(Score::name)
                .collect(Collectors.toList());
    }

    /**
     * Design advice that does not block saving (soft constraints in the sense of Draco): returned
     * with the save result so the assistant can fix or explain it at that moment.
     */
    public static List<String> advise(DataEaseDashboardSpec spec, JsonNode fields) {
        List<String> out = new ArrayList<>();
        if (spec == null || spec.charts() == null) return out;
        Map<String, JsonNode> byName = fieldsByName(fields);
        int drawn = 0;
        for (Chart c : spec.charts()) {
            if (c == null) continue;
            drawn++;
            String type = c.type() == null ? "" : c.type();
            String label = "「" + (c.title() == null ? type : c.title()) + "」";
            List<String> dims = c.dimensions() == null ? List.of() : c.dimensions();
            if (PIE_CHARTS.contains(type) && (c.limit() == null || c.limit() > 8))
                out.add(label + "是饼图，类别多于 8 个时难以辨认：设 limit≤8，或改用条形图");
            if (Set.of("line", "area", "area-stack").contains(type) && !dims.isEmpty()) {
                JsonNode d = byName.get(dims.get(0));
                if (d != null && d.path("deType").asInt() != 1)
                    out.add(label + "是趋势图，但维度「" + dims.get(0) + "」不是日期：比较类别请用柱状图");
            }
            if ("table-info".equals(type)) {
                int cols = dims.size() + (c.measures() == null ? 0 : c.measures().size());
                if (cols > 12) out.add(label + "明细表有 " + cols + " 列，超过 12 列难以阅读：只留关键列");
            }
        }
        if (drawn > 12) out.add("一页放了 " + drawn + " 个图表，超过 12 个会显得拥挤：拆成重点图表或明细表");
        return out;
    }

    /** Axis lists whose calculated fields DataEase base64-decodes on updateCanvas. */
    private static final List<String> FIELD_LISTS =
            List.of(
                    "xAxis",
                    "xAxisExt",
                    "yAxis",
                    "yAxisExt",
                    "extStack",
                    "extBubble",
                    "extLabel",
                    "extTooltip",
                    "extColor");

    /**
     * findById returns calculated-field expressions in plain text, while updateCanvas expects them
     * base64 encoded (as listByDQ hands them out). Re-encode before views are written back.
     */
    static void encodeCalcFields(JsonNode dashboard) {
        if (dashboard == null) return;
        for (JsonNode view : dashboard.path("canvasViewInfo"))
            for (String list : FIELD_LISTS)
                for (JsonNode f : view.path(list))
                    if (f.isObject()
                            && f.path("extField").asInt() == 2
                            && f.hasNonNull("originName"))
                        ((ObjectNode) f)
                                .put(
                                        "originName",
                                        java.util.Base64.getEncoder()
                                                .encodeToString(
                                                        f.path("originName")
                                                                .asText()
                                                                .getBytes(
                                                                        java.nio.charset
                                                                                .StandardCharsets
                                                                                .UTF_8)));
    }

    /** Takes {@link #encodeCalcFields} back where a field is the one the stored page has. */
    static void decodeCalcFields(JsonNode dashboard, JsonNode stored) {
        dashboard
                .path("canvasViewInfo")
                .fields()
                .forEachRemaining(
                        v -> {
                            JsonNode was = stored.path("canvasViewInfo").path(v.getKey());
                            Map<String, String> plain = new java.util.HashMap<>();
                            for (String list : FIELD_LISTS)
                                for (JsonNode f : was.path(list))
                                    if (f.path("extField").asInt() == 2)
                                        plain.put(
                                                f.path("id").asText(),
                                                f.path("originName").asText());
                            for (String list : FIELD_LISTS)
                                for (JsonNode f : v.getValue().path(list))
                                    if (f instanceof ObjectNode o
                                            && plain.containsKey(f.path("id").asText()))
                                        o.put("originName", plain.get(f.path("id").asText()));
                        });
    }

    static Map<String, JsonNode> fieldsByName(JsonNode fields) {
        Map<String, JsonNode> out = new LinkedHashMap<>();
        for (String list : List.of("dimensionList", "quotaList"))
            for (JsonNode f : fields.path(list)) out.putIfAbsent(f.path("name").asText(), f);
        return out;
    }

    /** Readable field list for the assistant: name, role and value type. */
    public static List<Map<String, Object>> describeFields(JsonNode fields) {
        return fieldsByName(fields).values().stream()
                .map(
                        f -> {
                            Map<String, Object> m = new LinkedHashMap<>();
                            m.put("name", f.path("name").asText());
                            m.put("role", "d".equals(f.path("groupType").asText()) ? "维度" : "指标");
                            m.put("type", deType(f.path("deType").asInt()));
                            if (f.path("deType").asInt() == 1
                                    && "d".equals(f.path("groupType").asText()))
                                m.put("默认分组", dateStyle(f.path("dateStyle").asText("y_M_d")));
                            if (f.path("agg").asBoolean(false)) m.put("aggregated", true);
                            return m;
                        })
                .collect(Collectors.toList());
    }

    private static String dateStyle(String style) {
        return switch (style) {
            case "y" -> "按年";
            case "y_M" -> "按月";
            case "y_Q" -> "按季";
            case "y_W" -> "按周";
            case "y_M_d" -> "按天";
            default -> "按时间点（" + style + "）";
        };
    }

    private static String deType(int value) {
        return switch (value) {
            case 0 -> "文本";
            case 1 -> "日期";
            case 2 -> "整数";
            case 3 -> "小数";
            case 4 -> "布尔";
            case 5 -> "地理";
            default -> "其他";
        };
    }

    private static void require(boolean ok, String message) {
        if (!ok) throw new DatasetException(message, 400);
    }

    /** Snowflake-shaped numeric id, the format DataEase's editor gives new components. */
    static String nextId() {
        long millis = System.currentTimeMillis() - 1288834974657L;
        return Long.toString((millis << 22) | (SEQUENCE.incrementAndGet() & 0x3FFFFF));
    }
}
