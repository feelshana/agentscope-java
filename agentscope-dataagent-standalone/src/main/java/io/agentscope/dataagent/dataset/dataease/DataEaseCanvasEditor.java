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

    private static final Pattern STRONG = Pattern.compile("(<strong>)([^<]*)(</strong>)");
    private static final Pattern LAST_LINE = Pattern.compile("(>)([^<>]+)(</span>\\s*</p>\\s*)$");

    private final ObjectMapper json;
    private final DataEaseCanvasBuilder builder;
    private final List<Source> datasets;
    private final Function<String, JsonNode> fields;
    private final Map<String, Source> loaded = new HashMap<>();

    private DataEasePage page;
    private final List<String> changed = new ArrayList<>();
    private final List<String> added = new ArrayList<>();
    private final List<String> removed = new ArrayList<>();
    private final List<String> notes = new ArrayList<>();
    private final List<String> advice = new ArrayList<>();
    private final List<String> chartIds = new ArrayList<>();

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
     */
    Result apply(DataEaseDashboardEdit edit, String only, String dashboardId, JsonNode existing) {
        page = DataEasePage.of(json, existing);
        JsonNode componentsBefore = page.components().deepCopy();
        JsonNode viewsBefore = page.views().deepCopy();
        if (only != null) requireOnly(edit, only);
        requireOnce(edit);

        for (Update u : list(edit.update())) update(u);
        for (List<String> pair : list(edit.swap())) swap(pair);
        for (String id : list(edit.remove())) remove(id);
        add(list(edit.add()), dashboardId);
        if (edit.dateFilter() != null) period(edit.dateFilter());
        String name = existing.path("name").asText();
        String title = blank(edit.title()) ? null : edit.title().trim();
        if (title != null) title(title, name);
        if (edit.subtitle() != null) subtitle(edit.subtitle().trim());

        if (page.components().equals(componentsBefore)
                && page.views().equals(viewsBefore)
                && (title == null || title.equals(name)))
            throw new DatasetException("这次描述和当前仪表盘一致，没有任何改动，未保存", 400);
        if (page.placed().values().stream().noneMatch(p -> onPage(p) && isChart(p)))
            throw new DatasetException("至少要保留一张图；要删除整个仪表盘，请让用户在仪表盘列表里删除", 400);
        return new Result(
                new DataEaseCanvasBuilder.Canvas(
                        existing.path("canvasStyleData").asText("{}"),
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

    // ---- what may be touched ----

    private void requireOnly(DataEaseDashboardEdit edit, String only) {
        DataEasePage.Placed picked = page.placed().get(only);
        if (picked == null) throw new DatasetException("用户选中的图表已不在仪表盘中，请让用户重新选择", 409);
        boolean others =
                list(edit.update()).stream().anyMatch(u -> u != null && !only.equals(u.id()))
                        || list(edit.remove()).stream().anyMatch(id -> !only.equals(id))
                        || !list(edit.add()).isEmpty()
                        || !list(edit.swap()).isEmpty()
                        || edit.title() != null
                        || edit.subtitle() != null
                        || edit.dateFilter() != null;
        if (others)
            throw new DatasetException(
                    "用户选中了图表「"
                            + page.title(picked.component())
                            + "」（id "
                            + only
                            + "），本轮只能用 update 或 remove 改这一张，本次没有保存；要改别的内容，请让用户先取消选中",
                    400);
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

    private void update(Update u) {
        DataEasePage.Placed p = placed(u.id());
        ObjectNode component = p.component();
        String before = page.title(component);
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
        ArrayNode y = array(view, "yAxis");
        JsonNode measuresBefore = y.deepCopy();
        if (refielded) {
            ArrayNode[] axes = axes(u, view, type, x, y, label);
            x = axes[0];
            y = axes[1];
            if (u.dimensions() != null) what.add("table-info".equals(type) ? "列" : "维度");
            if (u.measures() != null) what.add("指标");
        }
        if (converted || refielded) DataEaseCanvasBuilder.checkShape(type, x, y, label);
        DataEaseCanvasBuilder.refuseMislabelled(label, u.title(), list(u.measures()), x, y);
        if (!blank(u.granularity())) {
            DataEaseCanvasBuilder.granularity(x, u.granularity(), type, label);
            what.add("日期分组");
        }
        if (u.sort() != null) {
            if (blank(u.sort().field())) throw new DatasetException("sort 要写 field", 400);
            view.putArray("sortPriority");
            what.add("排序");
        }
        if (u.sort() != null || u.limit() != null || refielded)
            DataEaseCanvasBuilder.order(x, y, u.sort(), u.limit() != null || limited(view));
        if (converted) {
            convert(view, component, from, type, u.limit());
            what.add("类型");
        }
        view.set("xAxis", x);
        view.set("yAxis", y);
        if (refielded) dropStaleFields(view, x, y, measuresBefore);
        if (u.limit() != null) {
            DataEaseCanvasBuilder.limit(view, u.limit());
            what.add("条数");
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
        changed.add(
                "「"
                        + before
                        + "」"
                        + (now.equals(before) ? "" : "→「" + now + "」")
                        + "："
                        + String.join("、", what));
        chartIds.add(id);
        if (converted || refielded || u.limit() != null)
            advise(view, view.path("tableId").asText());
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
        String had = kept.path("summary").asText();
        if (!blank(m.agg()) && !m.agg().trim().equalsIgnoreCase(had)) {
            ObjectNode fresh = builder.measure(byName(datasetId, label), m, type);
            copy.set("summary", fresh.path("summary"));
            // A name people chose stays; the platform's default follows the aggregation.
            String shown = kept.path("chartShowName").asText("");
            Measure plain = new Measure(m.field(), null, null);
            if (shown.isEmpty() || shown.equals(DataEaseCanvasBuilder.showName(plain, had)))
                copy.set("chartShowName", fresh.path("chartShowName"));
        }
        if (!blank(m.label())) copy.put("chartShowName", m.label().trim());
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

    private static boolean limited(JsonNode view) {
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
        DataEaseDashboardDesigner.style(view, template.path("component").deepCopy(), type, limit);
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
        page.views().remove(key);
        for (ObjectNode cond : page.conditions()) forget(cond, key);
        if (DataEasePage.isFilter(c)) replacePeriod(null);
        removed.add(title);
        if (p.container() == null && notes.stream().noneMatch(n -> n.startsWith("删除后")))
            notes.add("删除后原位置留空，其他图表没有移动；可在自助报表里拖动补位");
    }

    private void add(List<Add> charts, String dashboardId) {
        if (charts.isEmpty()) return;
        int drag = page.maxDragId();
        int bottom = page.bottom();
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
            if (builder.dragIds()) drawn.component().put("_dragId", ++drag);
            page.components().add(drawn.component());
            page.views().set(drawn.id(), drawn.view());
            for (ObjectNode cond : page.dateConditions()) uncover(cond, drawn.id());
            if (a.dateFilter() != null || !blank(a.dateField()))
                cover(drawn.id(), drawn.view(), a.dateFilter(), a.dateField(), "图表「" + title + "」");
            else coverByDefault(drawn.id(), drawn.view(), source, title);
            int[] size =
                    DataEaseDashboardDesigner.preferredSize(
                            drawn.type(), a.limit(), a.width(), a.height());
            items.add(
                    new DataEaseDashboardDesigner.Item(
                            drawn.component(),
                            drawn.type(),
                            drawn.id(),
                            source.id(),
                            "",
                            size[0],
                            size[1],
                            false));
            added.add(title);
            chartIds.add(drawn.id());
            advise(drawn.view(), source.id());
        }
        DataEaseDashboardDesigner.placeRows(items, bottom);
        notes.add("新增的图放在页面末尾，原有内容没有移动");
    }

    private void title(String title, String dashboardName) {
        changed.add("仪表盘名称 → 「" + title + "」");
        String safe = Matcher.quoteReplacement(DataEaseDashboardDesigner.escape(title));
        ObjectNode card = titleCard();
        if (card != null) {
            Matcher strong = STRONG.matcher(DataEasePage.html(card));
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
        List<ObjectNode> dates = page.dateConditions();
        if (dates.isEmpty())
            throw new DatasetException("页面上没有日期范围筛选，不能改默认时间范围；请让用户在自助报表里添加查询组件", 400);
        if (dates.size() > 1)
            throw new DatasetException("页面上有 " + dates.size() + " 个日期范围筛选，请让用户在自助报表里修改", 400);
        ObjectNode cond = dates.get(0);
        String was = DataEaseDashboardDesigner.periodOf(cond);
        builder.designer().period(cond, filter);
        if (filter.unit() != null || filter.recent() != null) {
            boolean month = "month".equalsIgnoreCase(filter.unit());
            cond.put("timeGranularity", month ? "month" : "date");
            cond.put("timeGranularityMultiple", month ? "monthrange" : "daterange");
        }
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
        Source source = loaded.get(datasetId);
        List<String> dims = new ArrayList<>();
        view.path("xAxis").forEach(f -> dims.add(f.path("name").asText()));
        List<Measure> measures = new ArrayList<>();
        view.path("yAxis")
                .forEach(f -> measures.add(new Measure(f.path("name").asText(), null, null)));
        Chart chart =
                new Chart(
                        null,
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
