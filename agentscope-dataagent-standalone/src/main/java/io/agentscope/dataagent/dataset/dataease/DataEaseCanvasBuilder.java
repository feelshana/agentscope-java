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
    private static final Set<String> AXIS_CHARTS = Set.of("bar", "bar-horizontal", "line", "area");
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
    }

    public Set<String> chartTypes() {
        Set<String> types = new java.util.LinkedHashSet<>();
        defaults.path("types").fieldNames().forEachRemaining(types::add);
        return types;
    }

    public Canvas build(
            DataEaseDashboardSpec spec,
            String datasetId,
            String dashboardId,
            JsonNode fields,
            JsonNode existing) {
        return build(spec, datasetId, null, dashboardId, fields, existing);
    }

    public Canvas build(
            DataEaseDashboardSpec spec,
            String datasetId,
            String datasetName,
            String dashboardId,
            JsonNode fields,
            JsonNode existing) {
        return build(
                spec, List.of(new Source(datasetId, datasetName, fields)), dashboardId, existing);
    }

    /**
     * Expands the assistant's description into a full page: title card and date filter, section
     * headings, charts laid out in flush rows with one visual style (DataEaseDashboardDesigner).
     * With several datasets every chart names its dataset; KPI cards share one overview block,
     * each dataset's trend and comparison charts get a block of their own, tables come last.
     *
     * @param existing the current draft from findById, or null for a new dashboard
     */
    public Canvas build(
            DataEaseDashboardSpec spec,
            List<Source> sources,
            String dashboardId,
            JsonNode existing) {
        if (spec == null || spec.charts() == null || spec.charts().isEmpty())
            throw new DatasetException("仪表盘至少需要一个图表", 400);
        if (sources == null || sources.isEmpty()) throw new DatasetException("没有数据集", 400);
        Map<String, Map<String, JsonNode>> fieldsOf = new LinkedHashMap<>();
        for (Source s : sources) fieldsOf.put(s.id(), fieldsByName(s.fields()));
        boolean multi = sources.size() > 1;
        boolean hasExisting = existing != null && !existing.isMissingNode() && !existing.isNull();
        DataEasePage old = hasExisting ? DataEasePage.of(json, existing) : null;

        ObjectNode views = json.createObjectNode();
        List<String> ids = new ArrayList<>();
        List<DataEaseDashboardDesigner.Item> items = new ArrayList<>();
        boolean dragIds = dragIds();
        for (Chart chart : spec.charts()) {
            if (chart == null) continue;
            boolean filtered = !Boolean.FALSE.equals(chart.dateFilter());
            if (chart.keep() != null && !chart.keep().isBlank()) {
                DataEasePage.Placed placed =
                        old == null ? null : old.placed().get(chart.keep().trim());
                if (placed == null || placed.container() != null)
                    throw new DatasetException("要保留的图表 " + chart.keep() + " 不在当前仪表盘中", 400);
                ObjectNode component = placed.component();
                String type = component.path("innerType").asText();
                boolean text = DataEasePage.isText(component);
                if (DataEasePage.isFilter(component)
                        || DataEasePage.isTitleCard(component)
                        || DataEasePage.isHeading(component))
                    throw new DatasetException(
                            "标题、区块标题和日期筛选不能 keep，它们由 title、subtitle、dateFilter 每次重新生成", 400);
                // What the description does not say stays as it is on the page: an all-time total
                // must not fall under the date filter, nor a chart leave its section.
                if (text) filtered = false;
                else if (chart.dateFilter() == null)
                    filtered = !Boolean.FALSE.equals(old.dateFiltered(chart.keep()));
                JsonNode view = old.views().path(chart.keep());
                if (view.isObject()) views.set(chart.keep(), view);
                int[] size =
                        DataEaseDashboardDesigner.preferredSize(
                                type,
                                chart.limit(),
                                chart.width() != null
                                        ? chart.width()
                                        : text
                                                ? (Integer) GRID_COLUMNS
                                                : component.path("sizeX").asInt(GRID_COLUMNS / 2),
                                chart.height() != null
                                        ? chart.height()
                                        : component.path("sizeY").asInt(12));
                String tableId = view.path("tableId").asText(sources.get(0).id());
                Source keptSource =
                        sources.stream()
                                .filter(src -> src.id().equals(tableId))
                                .findFirst()
                                .orElse(sources.get(0));
                String section = chart.section();
                if (section == null || section.isBlank()) section = old.section(component);
                if (section == null || section.isBlank())
                    section =
                            DataEaseDashboardDesigner.autoSection(
                                    type, dateFirst(view), multi ? keptSource.name() : null);
                section = section.trim();
                items.add(
                        new DataEaseDashboardDesigner.Item(
                                component,
                                type,
                                chart.keep(),
                                tableId,
                                section,
                                size[0],
                                size[1],
                                filtered));
                ids.add(chart.keep());
                continue;
            }
            Source source = source(chart.dataset(), sources);
            Drawn drawn = draw(chart, source, fieldsOf.get(source.id()), dashboardId);
            String type = drawn.type();
            int[] size =
                    DataEaseDashboardDesigner.preferredSize(
                            type, chart.limit(), chart.width(), chart.height());
            String section =
                    chart.section() != null && !chart.section().isBlank()
                            ? chart.section().trim()
                            : DataEaseDashboardDesigner.autoSection(
                                    type, dateFirst(drawn.view()), multi ? source.name() : null);
            items.add(
                    new DataEaseDashboardDesigner.Item(
                            drawn.component(),
                            type,
                            drawn.id(),
                            source.id(),
                            section,
                            size[0],
                            size[1],
                            filtered));
            views.set(drawn.id(), drawn.view());
            ids.add(drawn.id());
        }

        DataEaseDashboardDesigner designer = designer();
        int dragId = 0;
        for (DataEaseDashboardDesigner.Item item : items)
            dragId = Math.max(dragId, item.component().path("_dragId").asInt(0));
        // Number the new charts after the kept ones, then the page parts after them.
        for (DataEaseDashboardDesigner.Item item : items)
            if (dragIds && !item.component().has("_dragId"))
                item.component().put("_dragId", ++dragId);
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
                        dashboardId,
                        dragId);
        views.setAll(page.extraViews());

        String canvasStyle =
                hasExisting && existing.path("canvasStyleData").isTextual()
                        ? existing.path("canvasStyleData").asText()
                        : DataEaseDashboardDesigner.canvasStyle(defaults.path("canvasStyle"));
        return new Canvas(canvasStyle, page.components().toString(), views, ids);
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
        component.remove("_dragId"); // numbered after the charts already on the page
        DataEaseDashboardDesigner.style(view, component, type, chart.limit());
        return new Drawn(id, type, view, component);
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
    private static boolean dateFirst(JsonNode view) {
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
        refuseMislabelled(label, chart.title(), measures, x, y);
        granularity(x, chart.granularity(), type, label);
        order(x, y, chart.sort(), chart.limit() != null);
        view.set("xAxis", x);
        view.set("yAxis", y);
    }

    /** How many dimensions and measures each chart type takes. */
    static void checkShape(String type, ArrayNode x, ArrayNode y, String label) {
        if (AXIS_CHARTS.contains(type)) {
            require(x.size() == 1, label + "需要且只能有 1 个维度");
            require(y.size() >= 1, label + "至少需要 1 个指标");
        } else if (PIE_CHARTS.contains(type)) {
            require(x.size() == 1 && y.size() == 1, label + "需要 1 个维度和 1 个指标");
        } else if ("indicator".equals(type)) {
            require(x.isEmpty() && y.size() == 1, label + "只能有 1 个指标，不能有维度");
        } else if ("table-normal".equals(type)) {
            require(x.size() >= 1 && y.size() >= 1, label + "需要至少 1 个维度和 1 个指标");
        } else if ("table-info".equals(type)) {
            require(!x.isEmpty(), "明细表至少需要一列");
        }
    }

    private static final List<String> UNSUPPORTED_MEASURES = List.of("环比", "同比", "增长率");

    /** A chart called 环比 that shows the plain value misleads: refuse unless a field says so. */
    static void refuseMislabelled(
            String label, String title, List<Measure> measures, ArrayNode x, ArrayNode y) {
        List<String> names = new ArrayList<>();
        if (title != null) names.add(title);
        for (Measure m : measures) if (m != null && m.label() != null) names.add(m.label());
        for (String word : UNSUPPORTED_MEASURES) {
            if (names.stream().noneMatch(n -> n.contains(word))) continue;
            for (JsonNode f : (Iterable<JsonNode>) () -> concat(x, y))
                if (f.path("name").asText().contains(word)) return;
            throw new DatasetException(
                    label
                            + "的标题或显示名写了“"
                            + word
                            + "”，但平台不能计算"
                            + word
                            + "，所用字段里也没有；本次没有保存。不要用原值顶替，请告诉用户平台做不到，可在自助报表里打开仪表盘手动设置",
                    400);
        }
    }

    /** Sorts by the named field; "Top N" without an order ranks by the first measure. */
    static void order(ArrayNode x, ArrayNode y, DataEaseDashboardSpec.Sort sort, boolean limited) {
        if (sort != null && sort.field() != null) {
            String order = sort.order() == null ? "desc" : sort.order();
            if (!Set.of("asc", "desc").contains(order))
                throw new DatasetException("排序方向只能是 asc 或 desc", 400);
            boolean found = false;
            for (JsonNode f : (Iterable<JsonNode>) () -> concat(x, y)) {
                boolean wanted = sort.field().equals(f.path("name").asText());
                if (wanted) ((ObjectNode) f).put("sort", order);
                else if (sorted(f)) ((ObjectNode) f).put("sort", "none");
                found |= wanted;
            }
            if (!found) throw new DatasetException("排序字段须是本图表已用的字段", 400);
            return;
        }
        if (!limited || y.isEmpty() || (!x.isEmpty() && x.get(0).path("deType").asInt() == 1))
            return;
        for (JsonNode f : (Iterable<JsonNode>) () -> concat(x, y)) if (sorted(f)) return;
        // "Top N" without an order returns arbitrary rows; rank by the first measure.
        ((ObjectNode) y.get(0)).put("sort", "desc");
    }

    static boolean sorted(JsonNode field) {
        return Set.of("asc", "desc").contains(field.path("sort").asText());
    }

    private static java.util.Iterator<JsonNode> concat(ArrayNode a, ArrayNode b) {
        List<JsonNode> all = new ArrayList<>();
        a.forEach(all::add);
        b.forEach(all::add);
        return all.iterator();
    }

    private static final Map<String, String> DATE_STYLES =
            Map.of("day", "y_M_d", "month", "y_M", "year", "y");

    /** Sets the DataEase date grouping of the date dimension; refuses it on a chart without one. */
    static void granularity(ArrayNode x, String granularity, String type, String label) {
        if (granularity == null || granularity.isBlank()) return;
        String style = DATE_STYLES.get(granularity.trim().toLowerCase(Locale.ROOT));
        if (style == null)
            throw new DatasetException(
                    "granularity 只能是 day、month 或 year，不支持按“" + granularity.trim() + "”分组", 400);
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
        JsonNode f = field(byName, m.field());
        if (!"q".equals(f.path("groupType").asText())) {
            // The editor counts a dimension through its "_copy" quota; point the assistant there.
            String copyName = m.field().trim() + "_copy";
            if (byName.containsKey(copyName)
                    && "q".equals(byName.get(copyName).path("groupType").asText()))
                throw new DatasetException(
                        "字段「" + m.field() + "」是维度，不能作指标；按它计数或去重计数请用指标「" + copyName + "」", 400);
            throw new DatasetException("字段「" + m.field() + "」是维度，不能作指标；计数请用「记录数*」", 400);
        }
        ObjectNode copy = f.deepCopy();
        if (copy.path("agg").asBoolean(false)) return copy; // aggregate calc field: summary ""
        String agg =
                m.agg() == null || m.agg().isBlank()
                        ? copy.path("summary").asText("sum")
                        : m.agg().trim().toLowerCase(Locale.ROOT);
        if (!AGGREGATIONS.contains(agg))
            throw new DatasetException("不支持的聚合 " + agg + "，可选：" + AGGREGATIONS, 400);
        if ("-1".equals(copy.path("id").asText()) && !"count".equals(agg))
            throw new DatasetException("「记录数*」只能用 count；按某字段去重计数需要该字段在数据集中是指标", 400);
        int deType = copy.path("deType").asInt();
        boolean numeric = deType == 2 || deType == 3;
        if (!numeric && !Set.of("count", "count_distinct").contains(agg))
            throw new DatasetException("字段「" + m.field() + "」不是数值，只能 count 或 count_distinct", 400);
        copy.put("summary", agg);
        copy.put("chartShowName", showName(m, agg));
        return copy;
    }

    /** Name in legends, tooltips and headers: the assistant's label, else a readable default. */
    static String showName(Measure m, String agg) {
        if (m.label() != null && !m.label().isBlank()) return m.label().trim();
        String name = m.field().trim();
        if (name.endsWith("*")) name = name.substring(0, name.length() - 1);
        if (!name.endsWith("_copy")) return name;
        String base = name.substring(0, name.length() - "_copy".length());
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
            if (c == null || c.keep() != null) continue;
            drawn++;
            String type = c.type() == null ? "" : c.type();
            String label = "「" + (c.title() == null ? type : c.title()) + "」";
            List<String> dims = c.dimensions() == null ? List.of() : c.dimensions();
            if (PIE_CHARTS.contains(type) && (c.limit() == null || c.limit() > 8))
                out.add(label + "是饼图，类别多于 8 个时难以辨认：设 limit≤8，或改用条形图");
            if (Set.of("line", "area").contains(type) && !dims.isEmpty()) {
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
            case "y_M", "y_Q" -> "按月";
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
