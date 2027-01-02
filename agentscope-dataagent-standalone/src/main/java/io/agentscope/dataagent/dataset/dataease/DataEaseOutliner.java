package io.agentscope.dataagent.dataset.dataease;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.dataagent.dataset.DatasetException;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.DateFilter;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Filter;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Measure;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Paint;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Reading;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Sort;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Trend;
import io.agentscope.dataagent.dataset.dataease.DataEaseOutline.Item;
import io.agentscope.dataagent.dataset.dataease.DataEaseOutline.Part;
import io.agentscope.dataagent.dataset.dataease.DataEaseOutline.Period;
import io.agentscope.dataagent.dataset.dataease.DataEaseOutlineEdit.Add;
import io.agentscope.dataagent.dataset.dataease.DataEaseOutlineEdit.Block;
import io.agentscope.dataagent.dataset.dataease.DataEaseOutlineEdit.Proposal;
import io.agentscope.dataagent.dataset.dataease.DataEaseOutlineEdit.Update;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.UnaryOperator;

/**
 * Applies changes to an outline. Whoever asks, a click or the model, the same rules hold: a chart
 * that DataEase could not draw or that would show a wrong number never gets into the outline.
 *
 * <p>An edit is all or nothing. A proposal, which nobody has looked at yet, is corrected where the
 * right thing is obvious and leaves out the charts that cannot be made, saying why.
 */
final class DataEaseOutliner {
    /** Numbers the top of a page has room for, whether on cards or in an indicator trend. */
    static final int FIGURES = 8;

    static final int CHARTS = 12;
    static final int PER_DATASET = 5;
    static final int PIE_VALUES = 6;
    static final int RANKED = 10;

    /** Far more than a page can show; stops runaway input. */
    private static final int MOST = 40;

    private static final int LONG_SPAN_DAYS = 120;
    private static final Set<String> TRENDS = Set.of("line", "area", "area-stack");
    private static final Set<String> PIES = Set.of("pie", "pie-donut");
    private static final Set<String> BARS =
            Set.of("bar", "bar-horizontal", "bar-stack", "bar-group", "bar-stack-horizontal");

    /**
     * A dataset with what is known about it.
     *
     * @param values looks up what a field holds; null when nothing can be looked up
     */
    record Data(
            String id,
            String name,
            JsonNode fields,
            DataEaseDatasetProfile profile,
            DataEaseFilterRules.Values values) {
        Data(String id, String name, JsonNode fields, DataEaseDatasetProfile profile) {
            this(id, name, fields, profile, null);
        }

        Map<String, JsonNode> byName() {
            return DataEaseCanvasBuilder.fieldsByName(fields);
        }

        boolean date(String field) {
            JsonNode f = field == null ? null : byName().get(field);
            return f != null
                    && f.path("deType").asInt() == 1
                    && "d".equals(f.path("groupType").asText("d"));
        }
    }

    /**
     * What this change may touch.
     *
     * @param datasetId only this dataset's block, null for no such limit
     * @param chartId only this chart, null for no such limit
     */
    record Scope(String datasetId, String chartId) {
        static final Scope PAGE = new Scope(null, null);
    }

    /**
     * @param changed what is different now, one line each
     * @param refused charts that were left out and why
     */
    record Result(DataEaseOutline outline, List<String> changed, List<String> refused) {}

    private final ObjectMapper json;
    private final DataEaseCanvasBuilder builder;
    private final Map<String, Data> data = new LinkedHashMap<>();
    private final LocalDate today;

    // The outline being changed.
    private DataEaseOutline before;
    private String title;
    private String audience;
    private String origin;
    private Period period;
    private String theme;
    private String layout;
    private String palette;
    private int lastId;
    private final Map<String, Part> parts = new LinkedHashMap<>();
    private List<Item> items = new ArrayList<>();
    private final Set<String> changed = new LinkedHashSet<>();
    private final Set<String> notes = new LinkedHashSet<>();

    /** Reading aids that were asked for and not drawn, while the rest of the change was made. */
    private final Set<String> refusals = new LinkedHashSet<>();

    /** Charts whose plain row count became the count of a field, which shows the same number. */
    private final Set<String> recounted = new HashSet<>();

    private BiFunction<DataEaseOutline, String, Map<String, Object>> reader;
    private String said;

    /**
     * @param reader reads one chart of an outline as it would be drawn
     * @param said the user's own words, null when the change was made by clicking
     */
    DataEaseOutliner reading(
            BiFunction<DataEaseOutline, String, Map<String, Object>> reader, String said) {
        this.reader = reader;
        this.said = said;
        return this;
    }

    /** Charts with conditions the platform cannot read: it does not know what they show. */
    DataEaseOutliner unread(Set<String> ids) {
        var usual = reader;
        reader =
                (o, id) ->
                        ids.contains(id)
                                ? Map.of("error", "有人在自助报表里给它设了平台读不懂的过滤条件")
                                : usual.apply(o, id);
        return this;
    }

    /** Whether the chart now counts a field instead of plain rows. */
    boolean recounted(String id) {
        return recounted.contains(id);
    }

    /** What a refusal says about the state things are in. */
    private String untouched = "大纲没有改动";

    DataEaseOutliner refusing(String untouched) {
        this.untouched = untouched;
        return this;
    }

    DataEaseOutliner(
            ObjectMapper json, DataEaseCanvasBuilder builder, List<Data> data, LocalDate today) {
        this.json = json;
        this.builder = builder;
        this.today = today;
        for (Data d : data) this.data.put(d.id(), d);
    }

    // ---- starting ----

    /** An outline without charts: every dataset has its empty block. */
    DataEaseOutline blank() {
        List<Part> all = new ArrayList<>();
        boolean dated = false;
        for (Data d : data.values()) {
            DataEaseDateLink link = DataEaseDateLink.of(d.profile(), null);
            all.add(new Part(d.id(), d.name(), section(d.name()), link.field(), link.state()));
            // A filter by days has nothing to offer months.
            dated |=
                    link.linkedByDefault()
                            || link.linkable()
                                    && DataEaseRuleOutline.counting(d, DataEaseRuleOutline.main(d));
        }
        return new DataEaseOutline(
                0,
                null,
                DataEaseOutline.Status.DRAFT,
                DataEaseOutline.MANUAL,
                0,
                defaultTitle(),
                null,
                Period.DEFAULT.on(dated),
                null,
                null,
                null,
                all,
                List.of(),
                List.of());
    }

    /** The outline for the datasets chosen now: new ones get an empty block, the others go. */
    DataEaseOutline fit(DataEaseOutline o) {
        Set<String> had = new HashSet<>();
        for (Part p : o.datasets()) had.add(p.id());
        if (had.equals(data.keySet())) return o;
        List<Part> now =
                new ArrayList<>(
                        o.datasets().stream().filter(p -> data.containsKey(p.id())).toList());
        for (Part p : blank().datasets()) if (!had.contains(p.id())) now.add(p);
        boolean dated = now.stream().anyMatch(p -> p.dateField() != null);
        boolean wasDated = o.datasets().stream().anyMatch(p -> p.dateField() != null);
        return new DataEaseOutline(
                o.version(),
                o.undoTo(),
                o.status(),
                o.origin(),
                o.lastId(),
                o.title(),
                o.audience(),
                o.dateFilter().on(dated && (o.dateFilter().enabled() || !wasDated)),
                o.theme(),
                o.layout(),
                o.palette(),
                now,
                o.charts().stream().filter(i -> data.containsKey(i.dataset())).toList(),
                o.notes());
    }

    /** A chart that would fit a dataset and is not in the outline yet. */
    record Suggestion(String title, Add add) {}

    /** Up to three charts to add with one click, by the same rules as an outline by rules. */
    List<Suggestion> suggest(DataEaseOutline outline, String datasetId) {
        load(outline);
        List<Suggestion> out = new ArrayList<>();
        Set<String> shapes = new HashSet<>();
        for (Item i : of(datasetId)) shapes.add(shape(i));
        for (Add a : DataEaseRuleOutline.charts(data.get(datasetId), 2, true)) {
            if (out.size() == 3) break;
            try {
                Item i = item(a, Scope.PAGE, true);
                if (shapes.add(shape(i))) out.add(new Suggestion(i.title(), a));
            } catch (DatasetException e) {
                // Not every field that looks right by name can be drawn.
            }
        }
        return out;
    }

    /** What a chart tells: the same numbers as bars instead of a line are no other chart. */
    private static String shape(Item i) {
        // One indicator trend tells a dataset's key figures, whichever they are.
        if (i.trend() != null) return i.type();
        String kind =
                "indicator".equals(i.type()) || i.type().startsWith("table") ? i.type() : "chart";
        // Rows counted by a field that is never empty are still the rows: see countedLike.
        List<Measure> told =
                i.measures().stream()
                        .map(
                                m ->
                                        "count".equals(m.agg())
                                                ? new Measure(
                                                        DataEaseProfiles.ROWS,
                                                        m.agg(),
                                                        null,
                                                        m.compare())
                                                : m)
                        .toList();
        return kind + i.dimensions() + i.series() + i.filter() + counted(told);
    }

    /** What was corrected or left to know since the outline was loaded. */
    List<String> notes() {
        return List.copyOf(notes);
    }

    /** One chart checked and filled in, for a dashboard that exists already. */
    Item draft(DataEaseOutline page, Add a) {
        load(page);
        return item(a, Scope.PAGE, false);
    }

    private String defaultTitle() {
        String first = data.values().iterator().next().name();
        String t = section(first) + (data.size() > 1 ? "等 " + data.size() + " 个数据集" : "") + "看板";
        return t.length() > 60 ? t.substring(0, 60) : t;
    }

    /** A dataset's heading on the page: its name without the technical tail. */
    private static String section(String dataset) {
        String s = dataset.replaceAll("[_\\-\\s]*(数据集|维表|表)$", "").trim();
        if (s.isEmpty()) s = dataset.trim();
        return s.length() > 30 ? s.substring(0, 30) : s;
    }

    // ---- editing: all or nothing ----

    Result apply(DataEaseOutline outline, DataEaseOutlineEdit edit, Scope scope) {
        if (edit == null) throw new DatasetException("没有写要改什么", 400);
        load(outline);
        requireScope(edit, scope);
        try {
            if (edit.title() != null) title(edit.title());
            if (edit.audience() != null) audience(edit.audience());
            if (edit.dateFilter() != null) period(edit.dateFilter());
            if (edit.dateFilterOn() != null) filterOn(edit.dateFilterOn());
            if (edit.theme() != null) theme(edit.theme());
            if (edit.palette() != null) palette(edit.palette());
            if (edit.theme() != null || edit.palette() != null) unfollowed();
            if (edit.layout() != null) layout(edit.layout());
            for (Block b : list(edit.datasets())) block(b);
            Set<String> seen = new HashSet<>();
            for (Update u : list(edit.update())) {
                if (u == null || u.id() == null) throw new DatasetException("update 缺少图的 id", 400);
                if (!seen.add(u.id())) throw new DatasetException("同一张图在 update 里出现了两次", 400);
                if (manyCards(item(u.id()), u.type(), u.measures())) cards(u, scope);
                else update(u);
            }
            for (String id : list(edit.remove())) {
                if (seen.contains(id)) throw new DatasetException("同一张图不能又改又删", 400);
                remove(id);
            }
            for (List<String> pair : list(edit.swap())) swap(pair);
            for (Add a : list(edit.add())) {
                if (items.size() >= MOST) throw new DatasetException("大纲最多放 " + MOST + " 张图", 400);
                Item item = item(a, scope, false);
                List<Item> cards = absorbed(item, items);
                items.add(cards.isEmpty() ? items.size() : items.indexOf(cards.get(0)), item);
                items.removeAll(cards);
                changed.add("加了「" + item.title() + "」" + (cards.isEmpty() ? "" : gathered(cards)));
                String block = parts.get(item.dataset()).section();
                if (!blankText(a.section()) && !a.section().trim().equals(block))
                    notes.add("区块按数据集分，「" + item.title() + "」放在「" + block + "」里");
            }
        } catch (DatasetException e) {
            throw new DatasetException(e.getMessage() + "（" + untouched + "）", e.status());
        }
        if (changed.isEmpty() && !refusals.isEmpty())
            throw new DatasetException(String.join("；", refusals) + "（" + untouched + "）", 400);
        if (changed.isEmpty()) throw new DatasetException("这次描述和当前大纲一致，没有任何改动", 400);
        if (edit.title() == null && Scope.PAGE.equals(scope)) followCharts();
        crowded();
        return new Result(outline(), List.copyOf(changed), refusals());
    }

    /** The rows a chart shows: those of a dataset that meet its conditions. */
    record Covered(String dataset, List<Filter> filter) {}

    static List<Covered> covered(List<Item> charts) {
        return charts.stream().map(i -> new Covered(i.dataset(), i.filter())).toList();
    }

    /**
     * The page's title once all its charts are about fewer things: "正式与外协人员概况" is "外协人员概况" when
     * every chart shows 外协 only. The same title when that did not change or it does not list them.
     */
    String pageTitle(String title, List<Covered> was, List<Covered> now) {
        List<Filter> had = shared(was);
        String out = title;
        for (Filter f : shared(now)) {
            if (had.stream().anyMatch(h -> same(h, f))) continue;
            String next = out;
            for (String id : now.stream().map(Covered::dataset).distinct().toList())
                next = kindsLeft(data.get(id), next, List.of(f));
            if (next.equals(out))
                // From one kind to another: the title named the first.
                for (Filter h : had) {
                    String from = DataEaseWords.only(List.of(h));
                    String to = DataEaseWords.only(List.of(f));
                    if (h.field().equals(f.field())
                            && h.op().equals(f.op())
                            && !from.isEmpty()
                            && !to.isEmpty()
                            && !out.contains(to)) next = out.replace(from, to);
                }
            out = next;
        }
        return out.length() > 60 ? title : out;
    }

    private void followCharts() {
        String now = pageTitle(title, covered(before.charts()), covered(items));
        if (!now.equals(title)) title(now);
        else {
            String left = tooNarrow(title, covered(before.charts()), covered(items));
            if (left != null) notes.add(left);
        }
    }

    /**
     * What to know when no chart is about one kind alone any more and the title still names it: what
     * to call the page instead is for people or the assistant to say. Null otherwise.
     */
    static String tooNarrow(String title, List<Covered> was, List<Covered> now) {
        for (Filter h : shared(was))
            if (DataEaseChartFilter.IN.equals(h.op())
                    && !now.isEmpty()
                    && shared(now).stream().noneMatch(f -> f.field().equals(h.field()))
                    && now.stream().noneMatch(c -> has(c, h))
                    && h.values().stream().allMatch(title::contains))
                return "各图不再只看"
                        + DataEaseWords.conditions(List.of(h))
                        + "，页面标题「"
                        + title
                        + "」没有跟着改；不合适时请再用最外层的 title 改";
        return null;
    }

    /** The conditions that every chart has. */
    private static List<Filter> shared(List<Covered> charts) {
        if (charts.isEmpty()) return List.of();
        return charts.get(0).filter().stream()
                .filter(f -> charts.stream().allMatch(c -> has(c, f)))
                .toList();
    }

    private static boolean has(Covered chart, Filter f) {
        return chart.filter().stream().anyMatch(o -> same(o, f));
    }

    private static boolean same(Filter a, Filter b) {
        return a.field().equals(b.field())
                && a.op().equals(b.op())
                && Set.copyOf(a.values()).equals(Set.copyOf(b.values()));
    }

    /** A title without the kinds its conditions leave out. */
    private static String kindsLeft(Data d, String title, List<Filter> filters) {
        return title == null || d == null || d.values() == null
                ? title
                : DataEaseWords.narrowed(title, filters, d.values()::of);
    }

    /** What was asked for and could not be drawn, one line each. */
    List<String> refusals() {
        return List.copyOf(refusals);
    }

    private void requireScope(DataEaseOutlineEdit e, Scope scope) {
        boolean page =
                e.title() != null
                        || e.audience() != null
                        || e.dateFilter() != null
                        || e.dateFilterOn() != null
                        || e.theme() != null
                        || e.palette() != null
                        || e.layout() != null;
        List<String> touched = new ArrayList<>(list(e.remove()));
        for (Update u : list(e.update())) if (u != null) touched.add(u.id());
        if (scope.chartId() != null) {
            Item only = item(scope.chartId());
            if (only == null) throw new DatasetException("选中的图已不在大纲里，请重新选择", 409);
            if (page
                    || touched.stream().anyMatch(id -> !scope.chartId().equals(id))
                    || !list(e.add()).isEmpty()
                    || !list(e.swap()).isEmpty()
                    || !list(e.datasets()).isEmpty())
                throw new DatasetException(
                        "本轮只针对「"
                                + only.title()
                                + "」（id "
                                + only.id()
                                + "）这一张图，大纲没有改动；要改别的内容，请让用户切换输入框左上角的范围",
                        400);
            return;
        }
        if (scope.datasetId() == null) return;
        for (List<String> pair : list(e.swap())) if (pair != null) touched.addAll(pair);
        boolean others =
                page
                        || touched.stream()
                                .map(this::item)
                                .anyMatch(i -> i != null && !i.dataset().equals(scope.datasetId()))
                        || list(e.add()).stream()
                                .anyMatch(
                                        a ->
                                                a != null
                                                        && !blankText(a.dataset())
                                                        && !dataset(a.dataset())
                                                                .id()
                                                                .equals(scope.datasetId()))
                        || list(e.datasets()).stream()
                                .anyMatch(
                                        b ->
                                                b != null
                                                        && !dataset(b.dataset())
                                                                .id()
                                                                .equals(scope.datasetId()));
        if (others) throw outOfScope(scope);
    }

    private DatasetException outOfScope(Scope scope) {
        return new DatasetException(
                "本轮只针对数据集「"
                        + data.get(scope.datasetId()).name()
                        + "」，不能改其他数据集的图或整个页面，大纲没有改动；要改别的内容，请让用户切换输入框左上角的范围",
                400);
    }

    // ---- proposing: what cannot be made is left out ----

    Result propose(DataEaseOutline outline, Proposal p, Scope scope, String origin) {
        if (p == null || list(p.charts()).isEmpty())
            throw new DatasetException("至少要写一张图（charts）", 400);
        load(outline);
        if (scope.chartId() != null)
            throw new DatasetException("本轮只针对一张图，请用 de_edit_outline 改这一张", 400);
        Set<String> replace = new HashSet<>();
        boolean all = false;
        for (String r : list(p.replace())) {
            if ("*".equals(r)) all = true;
            else replace.add(dataset(r).id());
        }
        if (scope.datasetId() != null) {
            boolean others =
                    all && data.size() > 1
                            || replace.stream().anyMatch(r -> !r.equals(scope.datasetId()))
                            || list(p.charts()).stream()
                                    .anyMatch(
                                            a ->
                                                    a != null
                                                            && !blankText(a.dataset())
                                                            && !dataset(a.dataset())
                                                                    .id()
                                                                    .equals(scope.datasetId()));
            if (others) throw outOfScope(scope);
        }
        boolean fresh = items.isEmpty() || all;
        if (fresh && scope.datasetId() == null) {
            if (!blankText(p.title())) title(p.title());
            if (!blankText(p.audience())) audience(p.audience());
            if (p.dateFilter() != null)
                try {
                    period(p.dateFilter());
                } catch (DatasetException e) {
                    // One setting is no reason to throw a whole page away.
                    notes.add(
                            "没有按所写的默认时间设置，仍为"
                                    + DataEaseDashboardDesigner.periodText(period.filter(null))
                                    + "："
                                    + DataEaseChartFilter.DAYS_ONLY);
                }
            for (Runnable look :
                    List.<Runnable>of(
                            () -> {
                                if (!blankText(p.theme())) theme(p.theme());
                            },
                            () -> {
                                if (!blankText(p.palette())) palette(p.palette());
                            },
                            () -> {
                                if (!blankText(p.layout())) layout(p.layout());
                            }))
                try {
                    look.run();
                } catch (DatasetException e) {
                    notes.add(e.getMessage());
                }
        }
        Set<String> refused = new LinkedHashSet<>();
        for (Block b : list(p.datasets())) {
            if (b == null) continue;
            Data d = dataset(b.dataset());
            boolean open = all || replace.contains(d.id()) || of(d.id()).isEmpty();
            boolean inScope = scope.datasetId() == null || scope.datasetId().equals(d.id());
            // A block that keeps its charts keeps its settings too.
            if (!open || !inScope) continue;
            try {
                block(new Block(b.dataset(), b.section(), b.dateField(), null));
            } catch (DatasetException e) {
                refused.add("数据集「" + d.name() + "」：" + e.getMessage());
            }
        }

        headings(p, scope, replace, all);

        Map<String, List<Item>> made = new LinkedHashMap<>();
        List<Add> wishes = new ArrayList<>();
        for (Add a : list(p.charts())) wishes.addAll(typed(a, scope));
        for (Add a : wishes) {
            String label = a == null || blankText(a.title()) ? "一张没有标题的图" : "「" + a.title() + "」";
            try {
                if (a == null) throw new DatasetException("内容是空的", 400);
                Data d = dataset(blankText(a.dataset()) ? scope.datasetId() : a.dataset());
                if (!all && !replace.contains(d.id()) && !of(d.id()).isEmpty())
                    throw new DatasetException(
                            "数据集「"
                                    + d.name()
                                    + "」已经有图，原来的图没有动；要整组重做请写 replace，只加图请用 de_edit_outline",
                            400);
                made.computeIfAbsent(d.id(), k -> new ArrayList<>()).add(item(a, scope, true));
            } catch (DatasetException e) {
                refused.add(label + "：" + e.getMessage());
            }
        }
        made.values().removeIf(List::isEmpty);
        if (made.isEmpty())
            throw new DatasetException("没有一张图可以用，大纲没有改动。" + String.join("；", refused), 400);
        List<Data> filling = data.values().stream().filter(d -> made.containsKey(d.id())).toList();
        String growing = DataEaseRuleOutline.growing(data.values(), filling, this::link);
        made.replaceAll((id, all0) -> topped(data.get(id), all0, scope, id.equals(growing)));
        made.replaceAll((id, all0) -> figured(data.get(id), all0, scope));
        int figures = 0;
        int charts = 0;
        List<Item> kept = new ArrayList<>();
        for (Item i : items) {
            if (made.containsKey(i.dataset())) continue;
            kept.add(i);
            figures += i.cells();
            if (!i.key()) charts++;
        }
        int wanted =
                figures + made.values().stream().flatMap(List::stream).mapToInt(Item::cells).sum();
        if (wanted > FIGURES) {
            int most = DataEaseRuleOutline.most(data.size());
            made.replaceAll((id, all0) -> all0.stream().map(i -> narrowed(i, most)).toList());
        }
        int total = kept.size();
        // Datasets may share a heading; they are one block on the page.
        Map<String, Integer> filled = new LinkedHashMap<>();
        for (var e : made.entrySet()) {
            boolean had = !of(e.getKey()).isEmpty();
            int count = 0;
            int own = 0;
            for (Item i : e.getValue()) {
                String full = null;
                if (i.trend() != null && figures < FIGURES) i = narrowed(i, FIGURES - figures);
                // The trend of the key figures sums up the others instead of being one of them.
                if (own >= PER_DATASET + 1 && i.trend() == null)
                    full = "一个数据集最多放 " + (PER_DATASET + 1) + " 张图";
                else if (figures + i.cells() > FIGURES) full = "页面最上方最多放 " + FIGURES + " 个指标";
                else if (!i.key() && charts >= CHARTS) full = "整页最多 " + CHARTS + " 张图（不含最上方的指标）";
                if (full != null) {
                    refused.add("「" + i.title() + "」：" + full);
                    continue;
                }
                kept.add(i);
                if (i.trend() == null) own++;
                count++;
                figures += i.cells();
                if (!i.key()) charts++;
            }
            filled.merge(
                    (had ? "重做了" : "填好了") + "「" + parts.get(e.getKey()).section() + "」",
                    count,
                    Integer::sum);
        }
        filled.forEach((what, count) -> changed.add(what + "，" + count + " 张图"));
        if (kept.size() == total)
            throw new DatasetException("图太多，放不下了，大纲没有改动。" + String.join("；", refused), 400);
        items = kept;
        // Made anew under the old name.
        if (Scope.PAGE.equals(scope) && title.equals(before.title())) followCharts();
        this.origin = origin;
        return new Result(outline(), List.copyOf(changed), List.copyOf(refused));
    }

    /** Whether the proposal left it to the platform which charts to draw. */
    private boolean free;

    /** A wish with the dataset's own field names, as the charts that show it. */
    private List<Add> typed(Add a, Scope scope) {
        if (a == null) return java.util.Collections.singletonList(null);
        Data d;
        try {
            d = dataset(blankText(a.dataset()) ? scope.datasetId() : a.dataset());
        } catch (DatasetException e) {
            // Said with the other refusals, one chart at a time.
            return List.of(a);
        }
        free |= blankText(a.type());
        return DataEaseDrafting.typed(d, DataEaseDrafting.named(d, a));
    }

    /**
     * The numbers the charts below are about, side by side on top of the page.
     *
     * @param growing whether this list of things stands in for a dataset kept by day: it gets one of
     *     how many are new, when nobody said what to look at or when it had one before
     */
    private List<Item> topped(Data d, List<Item> made, Scope scope, boolean growing) {
        boolean follows = DataEaseRuleOutline.trending(d, link(d));
        boolean open =
                unasked()
                        || before.charts().stream()
                                .anyMatch(i -> i.trend() != null && i.dataset().equals(d.id()));
        if (!(follows && free || (follows || growing) && open)) return made;
        if (made.stream().anyMatch(i -> i.trend() != null)) return made;
        if (said != null && (CARDS.matcher(said).find() || UNWANTED.matcher(said).find()))
            return made;
        // "Only these": what all the charts leave out is left out on top as well.
        List<Filter> common = shared(covered(made));
        if (DataEaseFilterRules.dated(common)) return made;
        List<Measure> measures =
                DataEaseDrafting.figures(
                        made.stream()
                                .filter(i -> i.filter().size() == common.size())
                                .map(i -> i.with(s -> s.filter = List.of()))
                                .toList(),
                        4);
        measures = !follows ? additions(d, measures) : unasked() ? filled(d, measures) : measures;
        if (measures.isEmpty()) return made;
        try {
            Item trend =
                    item(
                            new Add(
                                            DataEaseIndicatorTrend.TYPE,
                                            null,
                                            follows ? "最近怎么样，和之前比呢" : "最近新增了多少，和之前比呢",
                                            d.id(),
                                            null,
                                            measures,
                                            null,
                                            null,
                                            null,
                                            null)
                                    .only(common),
                            scope,
                            true);
            List<Item> out = new ArrayList<>(made);
            out.removeAll(absorbed(trend, made));
            out.add(0, trend);
            return out;
        } catch (DatasetException e) {
            // The charts are right as they are.
            return made;
        }
    }

    /**
     * What is worth following day by day in a list of things: how many are new. An amount it keeps
     * of each, such as how often it was opened, did not come about on the day it was made.
     */
    private static List<Measure> additions(Data d, List<Measure> measures) {
        List<Measure> counted =
                measures.stream().filter(m -> DataEaseRuleOutline.counting(d, m)).toList();
        return counted.isEmpty() ? DataEaseRuleOutline.additions(d) : counted;
    }

    /** The numbers of the charts, then the dataset's own key figures as far as there is room. */
    private List<Measure> filled(Data d, List<Measure> measures) {
        List<Measure> out = new ArrayList<>(measures);
        int most = DataEaseRuleOutline.most(data.size());
        boolean monthly = link(d).state() == DataEaseDateLink.State.MONTHLY;
        for (Measure m : DataEaseRuleOutline.figures(d, DataEaseIndicatorTrend.MEASURES)) {
            if (out.size() >= most) break;
            if (monthly && DataEaseRuleOutline.counting(d, m)) continue;
            // Tasks by their number are the rows once more; the people who ran them are not.
            var what = DataEaseRuleOutline.counted(d, m);
            if (out.stream()
                    .noneMatch(
                            o ->
                                    o.field().equals(m.field())
                                            || what != null
                                                    && what == DataEaseRuleOutline.counted(d, o)))
                out.add(m);
        }
        return out;
    }

    /** Whether people left it to the platform what to look at. */
    private boolean unasked() {
        return !blankText(said) && ANYTHING.matcher(said).matches();
    }

    /** "按这些数据集拟一份大纲。" and the like, with nothing in it about what to see. */
    private static final java.util.regex.Pattern ANYTHING =
            java.util.regex.Pattern.compile(
                    "(?:按|用|根据|基于|这些|这个|我|选的|选好的|数据集|数据|请|帮|自动|重新|再|直接|随便|来|拟|生成|做|出|写"
                            + "|一份|一个|一张|一版|一下|大纲|仪表盘|看板|吧|[\\s，。,.!！])*");

    private static final java.util.regex.Pattern UNWANTED =
            java.util.regex.Pattern.compile("(不要|不用|不需要|去掉|去除|删掉|删除|别放|取消).{0,8}趋势图");

    // ---- key figures ----

    /**
     * What a proposal shows of a dataset on top of the page. Cards that only say how many become
     * one indicator trend where the dataset is kept up to date, unless people asked for cards.
     */
    private List<Item> figured(Data d, List<Item> made, Scope scope) {
        List<Item> out = new ArrayList<>(made);
        for (Item i : made)
            if (i.trend() != null) {
                out.removeAll(absorbed(i, made));
                return out;
            }
        if (said != null && CARDS.matcher(said).find()) return out;
        if (!DataEaseRuleOutline.trending(d, link(d))) return out;
        List<Item> cards = made.stream().filter(this::plainCard).toList();
        if (cards.isEmpty()) return out;
        List<Measure> measures = new ArrayList<>();
        Set<String> fields = new HashSet<>();
        for (Item c : cards)
            if (measures.size() < DataEaseIndicatorTrend.MEASURES
                    && fields.add(c.measures().get(0).field())) measures.add(figure(d, c));
        int most = Math.max(measures.size(), DataEaseRuleOutline.most(data.size()));
        for (Measure m : DataEaseRuleOutline.formulas(d))
            if (measures.size() < most && fields.add(m.field())) measures.add(m);
        try {
            Item trend =
                    item(
                            new Add(
                                    DataEaseIndicatorTrend.TYPE,
                                    null,
                                    cards.get(0).question(),
                                    d.id(),
                                    null,
                                    measures,
                                    null,
                                    null,
                                    null,
                                    null),
                            scope,
                            true);
            List<Item> gone = absorbed(trend, made);
            out.add(out.indexOf(cards.get(0)), trend);
            out.removeAll(gone);
            notes.add("「" + trend.title() + "」" + gathered(gone) + "，带走势和对比");
        } catch (DatasetException e) {
            // The cards are right as they are.
        }
        return out;
    }

    private static final java.util.regex.Pattern CARDS =
            java.util.regex.Pattern.compile("(指标|数字|统计|数据)卡|卡片");

    /** A card over the page's dates, or the one kind of card a monthly dataset has. */
    private boolean plainCard(Item i) {
        return i.kpi()
                && i.filter().isEmpty()
                && (i.dateFilter()
                        || link(data.get(i.dataset())).state() == DataEaseDateLink.State.MONTHLY);
    }

    /** The same for a chart that is about to join a finished dashboard. */
    List<Item> absorbed(DataEaseOutline page, Item trend) {
        load(page);
        return absorbed(trend, items);
    }

    /** Cards that say what an indicator trend of the same dataset says as well. */
    List<Item> absorbed(Item trend, List<Item> among) {
        if (trend.trend() == null || !trend.filter().isEmpty()) return List.of();
        return among.stream()
                .filter(i -> i.dataset().equals(trend.dataset()) && plainCard(i))
                .filter(
                        i ->
                                counted(trend.measures())
                                        .contains(counted(i.measures().subList(0, 1)).get(0)))
                .toList();
    }

    static String gathered(List<Item> cards) {
        return "代替了 " + cards.size() + " 张指标卡";
    }

    /** The first few cells of an indicator trend; any other chart as it is. */
    private Item narrowed(Item i, int most) {
        if (i.trend() == null || i.measures().size() <= most) return i;
        boolean own = plainlyTitled(data.get(i.dataset()), i);
        Item now = i.with(s -> s.measures = i.measures().subList(0, most));
        return own ? retitled(data.get(i.dataset()), now) : now;
    }

    /** Whether a change of type turns the cells of an indicator trend into cards of their own. */
    static boolean manyCards(Item old, String type, List<Measure> measures) {
        return old != null
                && old.trend() != null
                && !blankText(type)
                && "indicator".equals(type.trim())
                && (measures == null ? old.measures() : measures).size() > 1;
    }

    static String onlyOne(Item old) {
        return "「"
                + old.title()
                + "」有 "
                + old.measures().size()
                + " 个指标，换成指标卡要变成 "
                + old.measures().size()
                + " 张卡；本轮只针对这一张图，不能另加图，请让用户把输入框左上角的范围切到整个页面再说一次";
    }

    /** The first card takes the chart's place, the others come right behind it. */
    private void cards(Update u, Scope scope) {
        Item old = item(u.id());
        if (scope.chartId() != null) throw new DatasetException(onlyOne(old), 400);
        List<Measure> all = u.measures() == null ? old.measures() : list(u.measures());
        update(
                new Update(
                        u.id(),
                        u.type(),
                        u.title(),
                        u.question(),
                        List.of(),
                        all.subList(0, 1),
                        null,
                        null,
                        null,
                        u.dateFilter(),
                        null,
                        u.filter()));
        Item first = item(u.id());
        int at = items.indexOf(first);
        for (Measure m : all.subList(1, all.size())) {
            Item card = item(card(first, m), scope, false);
            items.add(++at, card);
            changed.add("加了「" + card.title() + "」");
        }
    }

    /** A card next to another one, over the same rows. */
    static Add card(Item first, Measure m) {
        return new Add(
                "indicator",
                null,
                null,
                first.dataset(),
                List.of(),
                List.of(m),
                null,
                null,
                null,
                DataEaseFilterRules.dated(first.filter()) ? null : first.dateFilter(),
                null,
                null,
                first.filter(),
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null);
    }

    /** The number of a card, under the name somebody gave the card. */
    private Measure figure(Data d, Item card) {
        Measure m = card.measures().get(0);
        String usual = DataEaseWords.measure(new Measure(m.field(), m.agg(), null), d.name());
        boolean named = !blankText(m.label()) && !usual.equals(m.label());
        if (named || plainlyTitled(d, card)) return m;
        String name =
                DataEaseWords.withoutPeriod(
                        DataEaseWords.unfiltered(card.title(), card.filter()), List.of());
        return name.isBlank() || name.length() > 12
                ? m
                : new Measure(m.field(), m.agg(), name, m.compare(), m.percent());
    }

    /** What an indicator trend shows when nobody said: the cards there are, then the usual ones. */
    private List<Measure> figures(Data d) {
        List<Measure> out = new ArrayList<>();
        Set<String> fields = new HashSet<>();
        for (Item i : of(d.id()))
            if (plainCard(i) && fields.add(i.measures().get(0).field())) out.add(figure(d, i));
        int most = Math.max(out.size(), DataEaseRuleOutline.most(data.size()));
        for (Measure m : DataEaseRuleOutline.figures(d, most))
            if (out.size() < most && fields.add(m.field())) out.add(m);
        return out.subList(0, Math.min(out.size(), DataEaseIndicatorTrend.MEASURES));
    }

    /** Settles what the cells show once the chart itself is settled. */
    private Item celled(
            Data d,
            Item i,
            String value,
            List<String> compares,
            Trend was,
            boolean regrouped,
            boolean correct) {
        if (i.trend() == null) {
            if (value != null || compares != null)
                throw new DatasetException(
                        "value 和 compares 只用于指标趋势图 indicator-trend；折线图和柱状图的环比、同比写在指标的 compare 里",
                        400);
            return i;
        }
        List<String> usual = DataEaseIndicatorTrend.usual(i.granularity());
        Trend t;
        try {
            t =
                    DataEaseIndicatorTrend.settle(
                            value, compares, was, i.granularity(), regrouped, usual);
        } catch (DatasetException e) {
            if (!correct) throw e;
            notes.add(
                    (i.title() == null ? "指标趋势图" : "「" + i.title() + "」")
                            + "的对比按默认："
                            + e.getMessage());
            boolean total = DataEaseIndicatorTrend.TOTAL.equals(value);
            t =
                    DataEaseIndicatorTrend.settle(
                            total ? value : null, null, was, i.granularity(), regrouped, usual);
        }
        Trend now = t;
        return i.with(s -> s.trend = now);
    }

    /** Whole days for what is kept up to date by day, else what a trend line would show. */
    private String cellDays(Data d, Item i) {
        return link(d).state() == DataEaseDateLink.State.LINKABLE
                ? "day"
                : granularity(d, i, i.dateFilter());
    }

    /** A title that says which dates the big numbers stand for. */
    private String coveredTitle(Data d, Item i, String title) {
        String plain =
                DataEaseIndicatorTrend.withoutCovers(DataEaseWords.unfiltered(title, i.filter()));
        // Counted by the day they were created, a list's rows are always the new ones.
        if (link(d).fresh() && !plain.contains("新增"))
            plain = i.measures().size() == 1 ? "新增" + plain : plain + "（新增）";
        DataEaseIndicatorTrend.Within within =
                DataEaseFilterRules.dated(i.filter())
                        ? DataEaseIndicatorTrend.Within.OWN
                        : i.dateFilter() && period.enabled()
                                ? DataEaseIndicatorTrend.Within.PAGE
                                : DataEaseIndicatorTrend.Within.ALL;
        String covers = DataEaseIndicatorTrend.covers(i.trend(), i.granularity(), within);
        return DataEaseWords.filtered(DataEaseIndicatorTrend.withCovers(plain, covers), i.filter());
    }

    /** The platform's own name for a chart, before anything is said about its rows. */
    private String named(Data d, Item i) {
        if (i.trend() == null || i.measures().size() == 1)
            return DataEaseWords.title(i, d.name(), dateFirst(d, i));
        String section = data.size() > 1 ? parts.get(d.id()).section() : "";
        return section + (section.endsWith("指标") ? "" : "核心指标");
    }

    /** Block names written on the charts instead of the datasets. */
    private void headings(Proposal p, Scope scope, Set<String> replace, boolean all) {
        Set<String> named = new HashSet<>();
        for (Block b : list(p.datasets()))
            if (b != null && !blankText(b.section())) named.add(dataset(b.dataset()).id());
        for (Add a : list(p.charts())) {
            if (a == null || blankText(a.section()) || a.section().trim().length() > 30) continue;
            String wanted = blankText(a.dataset()) ? scope.datasetId() : a.dataset();
            Data d =
                    data.values().stream()
                            .filter(x -> x.id().equals(wanted) || x.name().equals(wanted))
                            .findFirst()
                            .orElse(null);
            if (d == null || !all && !replace.contains(d.id()) && !of(d.id()).isEmpty()) continue;
            if (named.add(d.id())) block(new Block(d.id(), a.section(), null, null));
        }
    }

    // ---- the page ----

    private void title(String wanted) {
        DataEaseDashboardService.requireShort(wanted);
        if (wanted.trim().equals(title)) return;
        title = wanted.trim();
        changed.add("看板名称改为「" + title + "」");
    }

    private void audience(String wanted) {
        String a = wanted.trim();
        if (a.length() > 60) throw new DatasetException("“给谁看”最多 60 个字", 400);
        if (a.equals(audience == null ? "" : audience)) return;
        audience = a.isEmpty() ? null : a;
        changed.add(a.isEmpty() ? "清空了“给谁看”" : "给谁看改为“" + a + "”");
    }

    private void period(DateFilter wanted) {
        if (wanted.field() != null || (wanted.fields() != null && !wanted.fields().isEmpty()))
            throw new DatasetException("用哪个日期字段请写在 datasets 的 dateField 里", 400);
        DataEaseDashboardDesigner.requireDays(wanted);
        Period p = new Period(period.enabled(), wanted.recent(), null, "day", null, null, null);
        String text = DataEaseDashboardDesigner.periodText(p.filter(null));
        if (text.equals(DataEaseDashboardDesigner.periodText(period.filter(null)))) return;
        period = p;
        changed.add("默认时间改为" + text);
    }

    private void filterOn(boolean on) {
        if (on && parts.values().stream().allMatch(p -> p.dateField() == null))
            throw new DatasetException("所选数据集都没有日期字段，不能放日期筛选", 400);
        if (on == period.enabled()) return;
        period = period.on(on);
        for (Item i : List.copyOf(items))
            if (i.trend() != null) put(i.titled(coveredTitle(data.get(i.dataset()), i, i.title())));
        changed.add(on ? "页面放上日期筛选" : "页面不放日期筛选，图表显示全部数据");
    }

    private void theme(String wanted) {
        DataEaseTheme t = DataEaseTheme.named(wanted);
        if (t.id().equals(theme)) return;
        theme = t.id();
        changed.add("整页外观换成" + t.label());
    }

    private void palette(String wanted) {
        DataEasePalette p = DataEasePalette.named(wanted);
        if (p.id().equals(palette)) return;
        palette = p.id();
        changed.add("整页配色换成" + p.label());
    }

    /** Says which charts a new look leaves as they are. */
    private void unfollowed() {
        int own = (int) items.stream().filter(i -> i.paint() != null).count();
        if (own > 0) notes.add(DataEasePaint.kept(own));
    }

    private void layout(String wanted) {
        DataEaseLayout l = DataEaseLayout.named(wanted);
        if (l.id().equals(layout)) return;
        layout = l.id();
        changed.add("整页版式换成" + l.label());
    }

    // ---- a dataset's block ----

    private void block(Block b) {
        if (b == null) return;
        Data d = dataset(b.dataset());
        Part part = parts.get(d.id());
        if (b.section() != null) {
            String s = b.section().trim();
            if (s.isEmpty() || s.length() > 30) throw new DatasetException("区块名须为 1 到 30 个字", 400);
            if (!s.equals(part.section())) {
                changed.add("「" + part.section() + "」区块改名为「" + s + "」");
                part = new Part(part.id(), part.name(), s, part.dateField(), part.dateState());
                parts.put(d.id(), part);
            }
        }
        if (!blankText(b.dateField()) && !b.dateField().trim().equals(part.dateField()))
            dateField(d, part, b.dateField().trim());
        if (b.linked() != null) {
            if (b.linked()) requireLinkable(d);
            for (Item i : of(d.id())) if (i.dateFilter() != b.linked()) relink(d, i, b.linked());
        }
    }

    private void dateField(Data d, Part part, String field) {
        if (!d.date(field)) {
            DataEaseDateLink link = link(d);
            String why =
                    d.byName().containsKey(field)
                            ? "「" + field + "」不是日期类型的字段"
                            : "数据集「" + d.name() + "」没有字段「" + field + "」";
            throw new DatasetException(
                    why
                            + (link.linkable()
                                    ? "，可选：" + String.join("、", DataEaseProfiles.dates(d.fields()))
                                    : "；" + link.reason()),
                    400);
        }
        String old = part.dateField();
        parts.put(
                d.id(), new Part(part.id(), part.name(), part.section(), field, part.dateState()));
        changed.add("「" + part.section() + "」按「" + field + "」筛选日期");
        for (Item i : of(d.id())) {
            Item now = i;
            // A trend drawn over one date but filtered by another would show odd gaps.
            if (dateFirst(d, i) && i.dimensions().get(0).equals(old)) {
                List<String> dims = new ArrayList<>(i.dimensions());
                dims.set(0, field);
                Sort sort =
                        i.sort() != null && i.sort().field().equals(old)
                                ? new Sort(field, i.sort().order())
                                : i.sort();
                now =
                        i.with(
                                s -> {
                                    s.dimensions = dims;
                                    s.sort = sort;
                                });
            }
            if (now.dateFilter() && now.unlinkedTitle() == null) {
                String t = linkedTitle(d, now, now.title());
                if (!t.equals(now.title())) now = now.linked(true, t, now.title());
            }
            put(now);
        }
    }

    private DataEaseDateLink link(Data d) {
        Part p = parts.get(d.id());
        return DataEaseDateLink.of(d.profile(), p == null ? null : p.dateField());
    }

    private void requireLinkable(Data d) {
        DataEaseDateLink link = link(d);
        if (!link.linkable())
            throw new DatasetException("数据集「" + d.name() + "」" + link.reason(), 400);
    }

    // ---- date filter and what the title must say ----

    private void relink(Data d, Item chart, boolean on) {
        if (on) requireLinkable(d);
        Item i = chart;
        if (on && DataEaseFilterRules.dated(chart.filter()))
            // One time range at a time: from now on the page's.
            i =
                    refiltered(
                            d,
                            chart,
                            chart.with(
                                    s -> s.filter = DataEaseFilterRules.undated(chart.filter())));
        String granularity = i.granularity();
        String title;
        String unlinked = null;
        if (i.trend() != null) {
            if (on && tooShort(granularity))
                throw new DatasetException(
                        "「" + i.title() + "」不能随页面日期变化：" + fewPoints(granularity) + "，看不出走势也没法对比",
                        400);
            Item now = i.with(s -> s.dateFilter = on);
            now = now.titled(coveredTitle(d, now, now.title()));
            put(now);
            changed.add("「" + chart.title() + "」" + (on ? "随日期筛选变化" : "不随日期筛选变化"));
            return;
        }
        if (on) {
            title = linkedTitle(d, i, i.title());
            if (!title.equals(i.title())) unlinked = i.title();
        } else {
            title = i.unlinkedTitle() != null ? i.unlinkedTitle() : i.title();
        }
        if (dateFirst(d, i)) {
            granularity = granularity(d, i, on);
            title = DataEaseWords.regrouped(title, granularity);
        }
        if (!on && i.unlinkedTitle() == null) title = unlinkedTitle(d, i, title);
        String grouped = granularity;
        put(i.linked(on, title, unlinked).with(s -> s.granularity = grouped));
        changed.add(
                "「"
                        + chart.title()
                        + "」"
                        + (on ? "随日期筛选变化" : "不随日期筛选变化")
                        + (title.equals(chart.title()) ? "" : "，标题改为「" + title + "」"));
    }

    /** A list filtered by its creation date shows what is new, not the total. */
    private String linkedTitle(Data d, Item i, String title) {
        if (i.trend() != null) return coveredTitle(d, i, title);
        return around(
                i,
                title,
                t ->
                        link(d).fresh()
                                ? DataEaseWords.added(t, i.kpi())
                                : DataEaseWords.withoutTotal(t));
    }

    /** Changes a title but for what it says about the chart's own conditions, which stays last. */
    private static String around(Item i, String title, UnaryOperator<String> change) {
        String plain = DataEaseWords.unfiltered(title, i.filter());
        String now = change.apply(plain);
        return plain.equals(title) ? now : DataEaseWords.filtered(now, i.filter());
    }

    /** A number that ignores the date filter says so. */
    private String unlinkedTitle(Data d, Item i, String title) {
        return DataEaseFilterRules.dated(i.filter())
                ? title
                : around(i, title, t -> wholeTitle(d, i, t));
    }

    private String wholeTitle(Data d, Item i, String title) {
        DataEaseDateLink link = link(d);
        if (DataEaseWords.saysRange(title) || dateFirst(d, i) || "table-info".equals(i.type()))
            return title;
        boolean adds =
                !i.measures().isEmpty()
                        && Set.of("sum", "count", "count_distinct")
                                .contains(String.valueOf(i.measures().get(0).agg()));
        return i.kpi() && adds && link.linkable() ? title.replaceFirst("^新增", "") + "（累计）" : title;
    }

    // ---- charts ----

    private Item item(Add a, Scope scope, boolean correct) {
        if (a == null) throw new DatasetException("add 里有一张空的图", 400);
        Data d = dataset(blankText(a.dataset()) ? scope.datasetId() : a.dataset());
        DataEaseDateLink link = link(d);
        if (Boolean.TRUE.equals(a.dateFilter())) requireLinkable(d);
        String type = blankText(a.type()) ? "" : a.type().trim();
        builder.template(type);
        boolean trend = DataEaseIndicatorTrend.is(type);
        List<String> dims = trimmed(a.dimensions());
        List<Measure> measures = given(a.measures(), List.of());
        String called = blankText(a.title()) ? "有一张图" : "「" + a.title().trim() + "」";
        DataEaseDatasetProfile.Hints hints = d.profile().hints();
        if (correct) {
            java.util.function.Consumer<String> say = n -> notes.add(called + n);
            measures =
                    measures.stream().map(m -> DataEaseDrafting.reckoned(d, m, said, say)).toList();
            // Of an amount there is on a day, the days must not be added up.
            boolean daily = trend || !dims.isEmpty() && d.date(dims.get(0));
            if (!daily
                    && (link.state() == DataEaseDateLink.State.LINKABLE
                            || link.state() == DataEaseDateLink.State.MONTHLY))
                measures = measures.stream().map(m -> DataEaseDrafting.averaged(m, say)).toList();
            alone(hints, type, dims);
        }
        if (trend) {
            requireTrend(d);
            if (dims.isEmpty()) dims = List.of(link.field());
            if (measures.isEmpty()) measures = figures(d);
            // Comparisons belong to the chart; written on a measure they would replace its value.
            else if (correct && compares(measures)) measures = uncompared(measures);
        }
        // Amounts kept by month are few rows; counting goes through all there are.
        boolean counts =
                (measures.isEmpty() ? List.of(DataEaseRuleOutline.main(d)) : measures)
                        .stream().anyMatch(m -> DataEaseRuleOutline.counting(d, m));
        boolean usual = link.linkedByDefault() || link.linkable() && counts;
        boolean linked = a.dateFilter() == null ? usual : a.dateFilter();
        List<Filter> filter =
                new DataEaseFilterRules(d, notes::add, said == null)
                        .settle(list(a.filter()), List.of());
        if (correct && linked && !usual) {
            linked = false;
            notes.add("「" + section(d.name()) + "」没有关联日期筛选：" + link.reason());
        }
        boolean idle = correct && hints.idle() && linked;
        if (idle) {
            linked = false;
            notes.add("「" + section(d.name()) + "」近 30 天没有数据，它的图显示全部时间");
        }
        // "How many in all, and who has most": both are about everything there is.
        if (correct
                && free
                && !trend
                && a.dateFilter() == null
                && altogether()
                && (dims.isEmpty() || !d.date(dims.get(0)))) linked = false;
        // Whatever nobody asked for stays within the page's days.
        boolean within = correct && usual && !asked() && !hints.idle();
        if (within && !linked && !DataEaseFilterRules.dated(filter)) {
            linked = true;
            notes.add(called + "改为随日期筛选变化：没有点名要全部数据时，只统计默认时间内的");
        }
        if (DataEaseFilterRules.dated(filter)) {
            if (!correct) requireOneRange(a.dateFilter());
            linked = false;
        }
        String granularity = a.granularity();
        String title = blankText(a.title()) ? null : a.title().trim();
        if (within && (tooShort(granularity) || compares(measures))) {
            granularity = null;
            if (title != null) title = DataEaseWords.regrouped(title, "day");
            measures = uncompared(measures);
            notes.add(called + "改为按天看：按月、按年或看环比要统计全部数据，需要时直接说");
        }
        boolean months = link.state() == DataEaseDateLink.State.MONTHLY;
        if (within && months && counts && (trend || !dims.isEmpty() && d.date(dims.get(0)))) {
            List<Measure> amounts =
                    measures.stream().filter(m -> !DataEaseRuleOutline.counting(d, m)).toList();
            if (amounts.isEmpty())
                throw new DatasetException("「" + d.name() + "」每月一条，按月计数要统计全部数据；需要时请直接说要看每个月的", 400);
            measures = amounts;
            linked = false;
            notes.add(called + "没有放计数类的指标：「" + d.name() + "」每月一条，按月计数要统计全部数据");
        }
        // A change needs whole periods to look at, not the days of one month.
        if (blankText(granularity) && compares(measures)) granularity = "month";
        boolean few =
                linked && (correct || trend || a.dateFilter() == null) && tooShort(granularity);
        if (few) linked = false;
        Item i =
                new Item(
                        "c" + (++lastId),
                        d.id(),
                        type,
                        title,
                        blankText(a.question()) ? null : a.question().trim(),
                        dims,
                        measures,
                        a.sort(),
                        a.limit(),
                        granularity,
                        linked,
                        null,
                        null,
                        blankText(a.series()) ? null : a.series().trim(),
                        filter,
                        Reading.NONE,
                        null,
                        null);
        if (!trend && a.dimensions() == null && a.measures() == null) i = started(d, i);
        i = i.with(s -> s.limit = rows(type, a.limit(), correct));
        Sort steps = inOrder(d, i);
        // "The first ten" is written by habit; of a scale it leaves out some steps and not others.
        Sort wanted = asked(d, i.sort(), i.dimensions(), correct);
        i = i.with(s -> s.sort = wanted);
        boolean whole =
                i.limit() != null
                        && (wanted != null ? wanted.inSequence() : steps != null)
                        && !best(correct);
        if (whole) i = i.with(s -> s.limit = null);
        // Steps somebody wrote down themselves are all wanted, like those the platform knows.
        boolean ranked =
                i.limit() == null && steps == null && (wanted == null || !wanted.inSequence());
        if (i.sort() == null && "table-info".equals(type)) {
            Sort newest = newest(d, i.dimensions());
            i = i.with(s -> s.sort = newest);
        }
        i = settle(d, i, correct, true);
        i = celled(d, i, a.value(), a.compares(), null, false, correct);
        // Twenty bars tell less than the ten that matter; 0 asks for all of them. The few groups a
        // sample shows may be a fraction of what there is, so they are no reason to do without.
        boolean compares =
                i.series() == null
                        && BARS.contains(i.type())
                        && !dateFirst(d, i)
                        && !i.dimensions().isEmpty();
        if (compares
                && ranked
                && i.limit() == null
                && DataEaseFilterRules.left(filter, i.dimensions().get(0)) == null)
            i = i.with(s -> s.limit = RANKED);
        if (i.title() == null) i = i.titled(named(d, i));
        // Whoever looks at the dashboard cannot see otherwise that there is more.
        else if (compares && i.limit() != null)
            i = i.titled(DataEaseWords.ranked(i.title(), i.limit()));
        else if (whole) i = i.titled(DataEaseWords.limited(i.title(), null));
        // The page's period can change at any time, and without the filter a chart shows all there
        // is.
        i = i.titled(DataEaseWords.withoutPeriod(i.title(), used(i)));
        i = i.titled(DataEaseWords.filtered(kindsLeft(d, i.title(), i.filter()), i.filter()));
        if (few && dateFirst(d, i))
            notes.add("「" + i.title() + "」不随日期筛选变化，显示全部数据：" + fewPoints(i.granularity()));
        if (correct && !i.dimensions().isEmpty() && !"table-info".equals(i.type())) {
            String by = i.dimensions().get(0);
            if (DataEaseFieldRules.identifier(by))
                notes.add("「" + i.title() + "」按编号「" + by + "」分组，图上只显示编号，看不出是哪一个");
        }
        i = entitled(d, i, i.title());
        Set<String> before = Set.copyOf(refusals);
        i = aided(d, null, i, a.reading());
        if (correct) {
            // The chart itself is there; that a line is missing is something to know, no failure.
            notes.addAll(refusals.stream().filter(r -> !before.contains(r)).toList());
            refusals.retainAll(before);
        }
        return asking(d, colored(d, i, null, a.color(), a.colorOf(), correct));
    }

    // ---- colours ----

    private static DataEasePaint.Shape painted(Item i) {
        return new DataEasePaint.Shape(
                i.type(),
                i.series() != null || DataEaseSeries.needed(i.type()),
                i.measures().stream()
                        .map(m -> new Measure(m.field(), m.agg(), DataEaseReading.key(m)))
                        .toList());
    }

    private Item colored(
            Data d, Item i, Paint had, String color, Map<String, String> of, boolean correct) {
        String by =
                i.series() != null
                        ? i.series()
                        : i.dimensions().isEmpty() ? null : i.dimensions().get(0);
        Paint now;
        try {
            now = DataEasePaint.settle(had, color, of, painted(i), v -> value(d, by, v));
        } catch (DatasetException e) {
            if (!correct)
                throw new DatasetException("「" + i.title() + "」" + e.getMessage(), e.status());
            notes.add("「" + i.title() + "」颜色没有换：" + e.getMessage());
            return i;
        }
        return java.util.Objects.equals(now, i.paint()) ? i : i.with(s -> s.paint = now);
    }

    /** The field value people mean; a colour for one there is not would do nothing. */
    private static String value(Data d, String field, String wanted) {
        List<String> found = field == null || d.values() == null ? null : d.values().of(field);
        if (found == null || found.isEmpty() || found.contains(wanted)) return wanted;
        List<String> near =
                found.stream().filter(v -> v.contains(wanted) || wanted.contains(v)).toList();
        if (near.size() == 1) return near.get(0);
        throw new DatasetException(
                "「"
                        + field
                        + "」里没有「"
                        + wanted
                        + "」，近期有："
                        + String.join("、", found.subList(0, Math.min(12, found.size()))),
                400);
    }

    // ---- reading aids ----

    static DataEaseReading.Shape shape(Data d, Item i) {
        boolean dated = dateFirst(d, i);
        return new DataEaseReading.Shape(
                i.type(),
                i.series() != null || DataEaseSeries.needed(i.type()),
                dated,
                dated ? i.granularity() : null,
                i.limit(),
                i.measures());
    }

    /** Whether two versions of a chart show the same numbers under the same names. */
    private static boolean sameNumbers(Item a, Item b) {
        return a.type().equals(b.type())
                && a.dimensions().equals(b.dimensions())
                && a.measures().equals(b.measures())
                && a.dateFilter() == b.dateFilter()
                && a.filter().equals(b.filter())
                && java.util.Objects.equals(a.limit(), b.limit())
                && java.util.Objects.equals(a.granularity(), b.granularity())
                && java.util.Objects.equals(a.series(), b.series());
    }

    /** Lines, marks and bounds: those asked for, and what is left of those there were. */
    private Item aided(Data d, Item old, Item now, DataEaseReading.Wanted wanted) {
        Reading had = old == null ? Reading.NONE : old.reading();
        if (!wanted.any() && (had.equals(Reading.NONE) || sameNumbers(old, now))) return now;
        DataEaseReading rules =
                new DataEaseReading(shape(d, now), reader == null ? null : () -> read(now), said);
        Reading r =
                old == null
                        ? had
                        : rules.carry(
                                had, shape(d, old), old.dimensions(), now.dimensions(), wanted);
        r = rules.apply(r, wanted);
        List<Measure> measures = new ArrayList<>(now.measures());
        List<String> average = new ArrayList<>();
        Sort sort = now.sort();
        for (String name : r.average()) {
            int at = DataEaseReading.position(measures, name);
            if (at < 0) continue;
            Measure m = measures.get(at);
            JsonNode field = d.byName().get(m.field());
            if (field != null && field.path("agg").asBoolean(false)) {
                rules.failed.add("「" + m.field() + "」是算好的汇总字段，自助报表画不出它的平均线");
                continue;
            }
            if (DataEaseProfiles.ROWS.equals(m.field())) {
                Measure same = countedLike(d, now, m);
                if (same == null) {
                    rules.failed.add(
                            "没有加平均线：自助报表画不出“记录数”的平均线，数据集「" + d.name() + "」里也没有找到和它相等的编号可以改数");
                    continue;
                }
                if (sort != null && sort.field().equals(m.field()))
                    sort = new Sort(same.field(), sort.order());
                measures.set(at, same);
                m = same;
                recounted.add(now.id());
            }
            average.add(DataEaseReading.key(m));
        }
        Item counted = now;
        if (recounted.contains(now.id())) {
            Sort by = sort;
            counted =
                    now.with(
                            s -> {
                                s.measures = List.copyOf(measures);
                                s.sort = by;
                            });
        }
        r =
                rules.finish(
                        had,
                        new Reading(
                                r.axis(),
                                r.axisRight(),
                                r.extremes(),
                                average,
                                r.targets(),
                                null,
                                null,
                                r.numbers(),
                                r.places()));
        String title = "「" + now.title() + "」";
        for (String n : rules.notes) notes.add(title + n);
        for (String f : rules.failed) refusals.add(title + f);
        Reading settled = r;
        return counted.with(s -> s.reading = settled);
    }

    /** The chart's present numbers, without the aids themselves. */
    private Map<String, Object> read(Item i) {
        Item plain = i.with(s -> s.reading = Reading.NONE);
        return reader.apply(outline().charts(List.of(plain)), i.id());
    }

    /** Fields compared with the row count, all in one query. */
    private static final int TRIED = 5;

    /**
     * DataEase draws no average of its built-in row count, but it does for the count of a field.
     * An identifier that is never empty counts the same; whether it does is checked group by group.
     */
    private Measure countedLike(Data d, Item i, Measure rows) {
        if (reader == null) return null;
        List<String> tried =
                d.byName().entrySet().stream()
                        .filter(
                                e ->
                                        DataEaseFieldRules.identifier(e.getKey())
                                                && !d.profile().sparse().contains(e.getKey())
                                                && e.getValue().path("deType").asInt() != 1
                                                && !e.getValue().path("agg").asBoolean(false))
                        .map(Map.Entry::getKey)
                        // The table's own key is the one that is never empty; the others point
                        // to something a row may do without. One about people comes last: a phone
                        // number is only counted here, but anything else will do as well.
                        .sorted(
                                Comparator.comparing((String n) -> DataEaseFieldRules.person(n))
                                        .thenComparing(n -> !"id".equalsIgnoreCase(n.trim())))
                        .limit(TRIED)
                        .toList();
        String same = tried.isEmpty() ? null : equal(i, rows, tried);
        if (same == null) return null;
        String label = rows.label();
        return new Measure(
                same, "count", blankText(label) ? DataEaseFieldRules.plain(rows.field()) : label);
    }

    /** The first field counted like the rows in every group; null when none is. */
    private String equal(Item i, Measure rows, List<String> fields) {
        List<Measure> asked = new ArrayList<>();
        asked.add(new Measure(rows.field(), rows.agg(), "行数"));
        for (String f : fields) asked.add(new Measure(f, "count", "计数" + asked.size()));
        Item probe =
                i.with(
                        s -> {
                            s.type = "bar";
                            s.measures = List.copyOf(asked);
                            s.series = null;
                            s.sort = null;
                            s.limit = null;
                            s.reading = Reading.NONE;
                        });
        Map<String, Object> read = reader.apply(outline().charts(List.of(probe)), i.id());
        if (read == null || read.get("error") != null) return null;
        if (!(read.get("rows") instanceof List<?> groups) || groups.isEmpty()) return null;
        for (int f = 0; f < fields.size(); f++) {
            int back = fields.size() - f;
            if (groups.stream().allMatch(g -> sameCount(g, fields.size() + 1, back)))
                return fields.get(f);
        }
        return null;
    }

    /** Whether the row count, {@code first} from the end, equals the count {@code other} from it. */
    private static boolean sameCount(Object group, int first, int other) {
        return group instanceof List<?> row
                && row.size() >= first
                && row.get(row.size() - first) instanceof Number n
                && row.get(row.size() - other) instanceof Number m
                && Double.compare(n.doubleValue(), m.doubleValue()) == 0;
    }

    private static void requireOneRange(Boolean dateFilter) {
        if (Boolean.TRUE.equals(dateFilter))
            throw new DatasetException("一张图只能有一个时间范围：要么随页面的日期筛选变化，要么自己固定近 7 天或近 30 天", 400);
    }

    private static List<String> used(Item i) {
        List<String> out = new ArrayList<>(i.dimensions());
        for (Measure m : i.measures()) out.add(m.field());
        return out;
    }

    private static boolean compares(List<Measure> measures) {
        return measures.stream().anyMatch(m -> m != null && !blankText(m.compare()));
    }

    /** A trend by month over the last 30 days is two points; that is no trend. */
    private boolean tooShort(String granularity) {
        if (granularity == null || !period.enabled()) return false;
        LocalDate[] r = DataEaseDashboardDesigner.range(period.filter(null), today);
        return switch (granularity.trim().toLowerCase(java.util.Locale.ROOT)) {
            case "week" -> ChronoUnit.DAYS.between(r[0], r[1]) < 14;
            case "month" ->
                    ChronoUnit.MONTHS.between(r[0].withDayOfMonth(1), r[1].withDayOfMonth(1)) < 2;
            case "quarter" -> ChronoUnit.MONTHS.between(r[0], r[1]) < 6;
            case "year" -> r[1].getYear() - r[0].getYear() < 2;
            default -> false;
        };
    }

    private String fewPoints(String granularity) {
        return DataEaseDashboardDesigner.periodText(period.filter(null))
                + "按"
                + DataEaseWords.every(granularity).substring(1)
                + "看只有一两个点";
    }

    /** A chart of which only the type is known yet: the dataset's main number, sensibly grouped. */
    private Item started(Data d, Item i) {
        Item plain =
                i.with(
                        s -> {
                            s.type = "";
                            s.dimensions = List.of();
                            s.measures = List.of(DataEaseRuleOutline.main(d));
                        });
        return retyped(d, plain, i.type(), false);
    }

    private void update(Update u) {
        Item old = item(u.id());
        if (old == null)
            throw new DatasetException(
                    "大纲里没有 id 为 " + u.id() + " 的图，现有：" + String.join("、", ids()), 400);
        Data d = data.get(old.dataset());
        List<Filter> filter =
                u.filter() == null
                        ? old.filter()
                        : new DataEaseFilterRules(d, notes::add, said == null)
                                .settle(u.filter(), old.filter());
        String series = series(u, old);
        String type = type(u, old, series);
        Item now = type.equals(old.type()) ? old : retyped(d, old, type, u.dimensions() != null);
        List<String> dims = u.dimensions() == null ? now.dimensions() : trimmed(u.dimensions());
        List<Measure> measures =
                u.measures() == null ? now.measures() : given(u.measures(), old.measures());
        boolean regrouped = !dims.equals(old.dimensions());
        String granularity = blankText(u.granularity()) ? now.granularity() : u.granularity();
        if (!dims.isEmpty() && !d.date(dims.get(0)) && blankText(u.granularity()))
            granularity = null;
        Sort sort = u.sort() != null ? u.sort() : now.sort();
        if (u.sort() == null && sort != null && !uses(dims, measures, sort.field())) sort = null;
        Integer first = rows(type, u.limit(), false);
        Integer limit = first == null ? now.limit() : first == 0 ? null : first;
        boolean some = first != null && first > 0;
        Sort steps =
                regrouped && !"table-info".equals(type) ? d.profile().inOrder(first(dims)) : null;
        if (u.sort() == null && steps != null) sort = null;
        if (u.sort() != null) sort = asked(d, sort, dims, false);
        if (!"table-info".equals(type) && inOrder(d, dims, sort)) {
            // The self-report takes the first rows before it puts them in order.
            if (some && u.sort() != null) {
                if (sort.inSequence()) throw new DatasetException(EITHER, 400);
            } else if (some) {
                sort = null;
                notes.add("「" + old.title() + "」改为按数值从大到小：只显示前几个时要按数值挑，不能再按先后排");
            } else if (sort.inSequence()) limit = null;
        }
        if (first == null && steps != null && u.sort() == null) limit = null;
        else if (first == null && regrouped && !"table-info".equals(type)) {
            // "前 10" belonged to the old grouping, and so did "all of them".
            limit =
                    !dims.isEmpty() && BARS.contains(type) && !inOrder(d, dims, sort)
                            ? RANKED
                            : null;
        }
        if (u.limit() == null && !blankText(u.series())) limit = null;
        boolean ownTime = DataEaseFilterRules.dated(filter);
        if (u.filter() != null && ownTime) requireOneRange(u.dateFilter());
        boolean linked = old.dateFilter();
        if (u.dateFilter() == null && ownTime != DataEaseFilterRules.dated(old.filter())) {
            // One time range at a time: the chart's own, or the page's.
            linked = !ownTime && link(d).linkedByDefault() && period.enabled();
            if (dateFirst(d, now) && blankText(u.granularity())) granularity = null;
        }
        Settled wanted =
                new Settled(type, dims, measures, sort, limit, granularity, linked, series, filter);
        now =
                old.with(
                        s -> {
                            wanted.into(s);
                            if (u.question() != null) s.question = u.question().trim();
                        });
        boolean retyped = !type.equals(old.type());
        boolean resplit = !java.util.Objects.equals(series, old.series());
        now = settle(d, now, false, regrouped || retyped || resplit || u.granularity() != null);
        boolean trend = now.trend() != null;
        boolean redated = !java.util.Objects.equals(now.granularity(), old.granularity());
        now = celled(d, now, u.value(), u.compares(), old.trend(), redated, false);
        if (trend && redated && u.dateFilter() == null) {
            boolean few = tooShort(now.granularity());
            if (now.dateFilter() && few) {
                notes.add("「" + old.title() + "」改为不随日期筛选变化，显示全部数据：" + fewPoints(now.granularity()));
                now = now.with(s -> s.dateFilter = false);
            } else if (!old.dateFilter()
                    && !few
                    && old.trend() != null
                    && period.enabled()
                    && link(d).linkedByDefault()
                    && tooShort(old.granularity())) now = now.with(s -> s.dateFilter = true);
        }
        boolean counts = !sameMeasures(now.measures(), old.measures());
        if (regrouped && !old.dimensions().isEmpty() && u.filter() == null) {
            Integer left = DataEaseFilterRules.left(now.filter(), old.dimensions().get(0));
            if (left != null)
                notes.add(
                        "「"
                                + old.title()
                                + "」换了分组，仍然只看「"
                                + old.dimensions().get(0)
                                + "」的 "
                                + left
                                + " 个取值");
        }
        // Slices of one kind add up to 100% whatever the numbers are.
        if (now.type().startsWith("pie") && (u.filter() != null || regrouped || retyped)) {
            Integer left = DataEaseFilterRules.left(now.filter(), now.dimensions().get(0));
            if (left != null && left == 1)
                notes.add("「" + old.title() + "」只剩一类，占比总是 100%；可以删掉它，或者去掉这张图的筛选");
        }
        if (u.title() != null) {
            String t = u.title().trim();
            if (t.isEmpty() || t.length() > 60) throw new DatasetException("图的标题须为 1 到 60 个字", 400);
            now = now.linked(now.dateFilter(), t, null);
            if (trend) now = now.titled(coveredTitle(d, now, t));
            // The old title written out once more is no wish to keep what it no longer shows.
            if (t.equals(old.title()) && !now.filter().equals(old.filter()))
                now = refiltered(d, old, now);
        } else if (trend && old.trend() != null) {
            // Another measure more or less leaves a name for all of them as it is.
            now = counts && plainlyTitled(d, old) ? retitled(d, now) : refiltered(d, old, now);
        } else if (regrouped
                || counts && !stillNamed(old, now)
                || (counts || retyped || resplit) && plainlyTitled(d, old)) {
            // The old title named what the chart no longer shows: other groups, another number, or
            // a share where there are bars now.
            now = retitled(d, now);
        } else {
            String t = now.title();
            if (dateFirst(d, now) && !String.valueOf(now.granularity()).equals(old.granularity()))
                t = DataEaseWords.regrouped(t, now.granularity());
            if (!java.util.Objects.equals(now.limit(), old.limit()))
                // Three bars under "every department" read as if there were three.
                t =
                        old.limit() == null && now.type().startsWith("bar") && now.limit() != null
                                ? DataEaseWords.ranked(t, now.limit())
                                : DataEaseWords.limited(t, now.limit());
            now = now.titled(t);
            if (!now.filter().equals(old.filter())) now = refiltered(d, old, now);
        }
        if (u.dateFilter() == null
                && now.dateFilter()
                && dateFirst(d, now)
                && !now.granularity().equals(old.granularity())
                && tooShort(now.granularity())) {
            notes.add("「" + now.title() + "」改为不随日期筛选变化，显示全部数据：" + fewPoints(now.granularity()));
            now = now.linked(false, now.title(), null);
        }
        if (u.question() == null && !now.filter().equals(old.filter())) {
            String asked = kindsLeft(d, now.question(), now.filter());
            now = now.with(s -> s.question = asked);
        }
        now = aided(d, old, now, u.reading());
        Paint left =
                DataEasePaint.carried(
                        old.paint(), painted(old), painted(now), regrouped || resplit);
        now = colored(d, now, left, u.color(), u.colorOf(), false);
        if (!now.equals(old)) {
            put(now);
            changed.add(difference(d, old, now));
        }
        if (u.dateFilter() != null && u.dateFilter() != old.dateFilter())
            relink(d, now, u.dateFilter());
    }

    /** What an update asks for, before the rules have seen it. */
    private record Settled(
            String type,
            List<String> dimensions,
            List<Measure> measures,
            Sort sort,
            Integer limit,
            String granularity,
            boolean dateFilter,
            String series,
            List<Filter> filter) {
        void into(DataEaseOutline.Settings s) {
            s.type = type;
            s.dimensions = dimensions;
            s.measures = measures;
            s.sort = sort;
            s.limit = limit;
            s.granularity = granularity;
            s.dateFilter = dateFilter;
            s.series = series;
            s.filter = filter;
        }
    }

    /** The field a chart is split by after a change; types that cannot be split lose it. */
    private static String series(Update u, Item old) {
        if (u.series() != null) return u.series().isBlank() ? null : u.series().trim();
        if (old.series() == null || blankText(u.type()) || u.type().trim().equals(old.type()))
            return old.series();
        String type = u.type().trim();
        // From stacked bars to "bars": nobody means stacked ones.
        boolean plain = DataEaseSeries.plain(old.type()).equals(type);
        return plain || !DataEaseSeries.possible(type) ? null : old.series();
    }

    private static String type(Update u, Item old, String series) {
        String type = blankText(u.type()) ? old.type() : u.type().trim();
        if (series == null) return blankText(u.type()) ? DataEaseSeries.plain(type) : type;
        return DataEaseSeries.possible(type) ? DataEaseSeries.split(type) : type;
    }

    /** Whether a chart shows a stretch of time, the page's or its own, and not all there is. */
    private static boolean ranged(Item i) {
        return i.dateFilter() || DataEaseFilterRules.dated(i.filter());
    }

    /** The platform's own title for a chart as it is now. */
    private Item retitled(Data d, Item i) {
        String t = DataEaseWords.filtered(named(d, i), i.filter());
        return entitled(d, i, t);
    }

    /** A title that says what a chart counts: all there is, or what is new in some time. */
    private Item entitled(Data d, Item i, String title) {
        if (i.trend() != null) return i.linked(i.dateFilter(), coveredTitle(d, i, title), null);
        if (!ranged(i)) return i.linked(false, unlinkedTitle(d, i, title), null);
        String shown = linkedTitle(d, i, title);
        if (shown.equals(title)) return i.linked(i.dateFilter(), title, null);
        Item whole = i.with(s -> s.filter = DataEaseFilterRules.undated(i.filter()));
        String plain = reworded(title, i.filter(), whole.filter());
        return i.linked(
                i.dateFilter(), shown, plain == null ? null : unlinkedTitle(d, whole, plain));
    }

    /** Titles say which rows a chart covers; new conditions change those words and no others. */
    private Item refiltered(Data d, Item old, Item now) {
        String shown =
                reworded(kindsLeft(d, now.title(), now.filter()), old.filter(), now.filter());
        if (shown == null) return retitled(d, now);
        if (now.trend() != null) return entitled(d, now, shown);
        if (ranged(now) && !ranged(old)) return entitled(d, now, shown);
        String whole =
                now.unlinkedTitle() == null
                        ? null
                        : reworded(
                                kindsLeft(d, now.unlinkedTitle(), now.filter()),
                                DataEaseFilterRules.undated(old.filter()),
                                DataEaseFilterRules.undated(now.filter()));
        if (!ranged(now) && ranged(old))
            return now.linked(false, whole != null ? whole : unlinkedTitle(d, now, shown), null);
        return now.linked(now.dateFilter(), shown, whole);
    }

    /** A title for other conditions; null when what it said about the old ones cannot be told. */
    private static String reworded(String title, List<Filter> was, List<Filter> now) {
        String plain = DataEaseWords.unfiltered(title, was);
        String from = DataEaseWords.only(was);
        if (plain.equals(title) && !from.isEmpty() && DataEaseWords.says(title, was)) {
            String counted = DataEaseWords.recounted(title, was, now);
            if (counted != null) return DataEaseWords.filtered(counted, now);
            String to = DataEaseWords.only(now);
            if (to.isEmpty() || !title.contains(from)) return null;
            plain = title.replace(from, to);
        }
        return DataEaseWords.filtered(plain, now);
    }

    /** Whether the title is the platform's own, so that it may follow the chart. */
    private boolean plainlyTitled(Data d, Item i) {
        String own = DataEaseWords.filtered(named(d, i), i.filter());
        if (i.trend() != null) own = coveredTitle(d, i, own);
        return own.equals(i.title()) || own.equals(i.unlinkedTitle());
    }

    /**
     * Whether a title people gave still fits after the measures changed: one more line or column
     * takes nothing away from it. A table is named for its rows and what they are ranked by.
     */
    private static boolean stillNamed(Item old, Item now) {
        List<String> was = counted(old.measures());
        if (was.isEmpty()) return true;
        List<String> kept = counted(now.measures());
        return "table-normal".equals(now.type())
                ? kept.contains(was.get(0))
                : kept.containsAll(was);
    }

    private static boolean sameMeasures(List<Measure> a, List<Measure> b) {
        return counted(a).equals(counted(b));
    }

    private static List<String> counted(List<Measure> measures) {
        return measures.stream().map(m -> m.field() + "|" + m.agg() + "|" + m.compare()).toList();
    }

    private String difference(Data d, Item old, Item now) {
        List<String> parts = new ArrayList<>();
        if (!old.type().equals(now.type())) parts.add(DataEaseWords.turnedInto(now.type()));
        if (!old.dimensions().equals(now.dimensions()))
            parts.add(DataEaseWords.groupedBy(now.type(), now.dimensions()));
        if (!old.measures().equals(now.measures()) && !recounted.contains(now.id()))
            parts.add(
                    DataEaseWords.measuring(
                            now.measures().stream()
                                    .map(m -> DataEaseWords.measure(m, d.name()))
                                    .toList()));
        if (!java.util.Objects.equals(old.series(), now.series()))
            parts.add(now.series() == null ? "不再拆分" : "按「" + now.series() + "」拆分");
        if (!old.filter().equals(now.filter()))
            parts.add(
                    now.filter().isEmpty()
                            ? "去掉筛选条件"
                            : "只看" + DataEaseWords.conditions(now.filter()));
        if (!java.util.Objects.equals(old.limit(), now.limit()))
            parts.add(DataEaseWords.showing(now.limit()));
        if (!java.util.Objects.equals(old.granularity(), now.granularity())
                && now.granularity() != null)
            parts.add(DataEaseWords.every(now.granularity()) + "一个点");
        if (!java.util.Objects.equals(old.sort(), now.sort()) && !recounted.contains(now.id()))
            parts.add(DataEaseWords.sorted(now, d));
        if (now.trend() != null)
            parts.addAll(DataEaseIndicatorTrend.said(old.trend(), now.trend()));
        parts.addAll(
                DataEaseReading.said(old.reading(), now.reading(), shape(d, old), shape(d, now)));
        if (!java.util.Objects.equals(old.paint(), now.paint()))
            parts.addAll(DataEasePaint.said(old.paint(), now.paint()));
        if (old.dateFilter() != now.dateFilter())
            parts.add(now.dateFilter() ? "随日期筛选变化" : "不随日期筛选变化");
        if (!old.title().equals(now.title())) parts.add("标题改为「" + now.title() + "」");
        if (!java.util.Objects.equals(old.question(), now.question())) parts.add("更新了说明文字");
        return "「" + old.title() + "」：" + String.join("、", parts);
    }

    /** A new type with the settings it needs, when the change does not spell them out. */
    private Item retyped(Data d, Item i, String type, boolean dimensionsGiven) {
        List<String> dims = i.dimensions();
        List<Measure> measures = i.measures();
        Integer limit = i.limit();
        String granularity = i.granularity();
        if (DataEaseIndicatorTrend.is(type)) {
            requireTrend(d);
            if (measures.isEmpty()) measures = figures(d);
            else if (i.kpi() && measures.size() == 1) measures = List.of(figure(d, i));
            if (compares(measures)) measures = uncompared(measures);
            if (!dimensionsGiven) dims = List.of(dateFirst(d, i) ? dims.get(0) : link(d).field());
            if (!dateFirst(d, i) || DataEaseIndicatorTrend.possible(granularity).isEmpty())
                granularity = null;
            limit = null;
        } else if (!dimensionsGiven) {
            boolean dated = dateFirst(d, i);
            if (DataEaseDualAxis.is(type) && !dated && !dims.isEmpty()) {
                requireDual(d, i, type);
            } else if ("indicator".equals(type)) {
                dims = List.of();
            } else if (TRENDS.contains(type) || DataEaseDualAxis.is(type)) {
                if (!dated) {
                    requireTrend(d);
                    dims = List.of(link(d).field());
                    limit = null;
                }
            } else if ("table-info".equals(type)) {
                dims = columns(d);
                measures = List.of();
            } else if ("table-normal".equals(type) && i.series() != null) {
                dims = List.of(dims.get(0), i.series());
            } else if (dims.isEmpty()
                    || (dated
                            && !"bar".equals(DataEaseSeries.plain(type))
                            && !type.startsWith("table"))) {
                String category = category(d, PIES.contains(type));
                dims = List.of(category);
                granularity = null;
            } else if ("table-info".equals(i.type())) {
                dims = List.of(category(d, false));
            }
        }
        if ("indicator".equals(type)) {
            limit = null;
            granularity = null;
        }
        if (measures.isEmpty() && !"table-info".equals(type))
            measures = List.of(new Measure(DataEaseProfiles.ROWS, "count", null));
        if (("indicator".equals(type) || PIES.contains(type)) && measures.size() > 1)
            measures = measures.subList(0, 1);
        if (compares(measures) && !dateFirst(d, dims, type)) {
            measures =
                    measures.stream()
                            .map(m -> new Measure(m.field(), m.agg(), plainLabel(m)))
                            .toList();
            notes.add("换成的图不按日期画，不再显示环比或同比，改为显示原值");
        }
        // The first ten groups are not the first ten rows.
        if ("table-info".equals(i.type()) || "table-info".equals(type)) limit = null;
        Settled now =
                new Settled(
                        type,
                        dims,
                        measures,
                        DataEaseIndicatorTrend.is(type)
                                ? null
                                : "table-info".equals(type) ? newest(d, dims) : i.sort(),
                        limit,
                        granularity,
                        i.dateFilter(),
                        DataEaseSeries.possible(type) ? i.series() : null,
                        i.filter());
        return i.with(now::into);
    }

    /** The values themselves instead of their change. */
    private static List<Measure> uncompared(List<Measure> measures) {
        return measures.stream()
                .map(m -> new Measure(m.field(), m.agg(), plainLabel(m), null, m.percent()))
                .toList();
    }

    /** Measures as they are asked for; how they are written is not for the asking. */
    private static List<Measure> given(List<Measure> wanted, List<Measure> had) {
        return list(wanted).stream()
                .map(
                        m ->
                                m == null
                                        ? null
                                        : m.percent(
                                                had.stream()
                                                        .anyMatch(
                                                                h ->
                                                                        h.percent() != null
                                                                                && h.field()
                                                                                        .equals(
                                                                                                m
                                                                                                        .field()))))
                .toList();
    }

    private static String plainLabel(Measure m) {
        return m.compare() == null || m.label() == null
                ? m.label()
                : m.label().replaceAll("(环比|同比)$", "");
    }

    private String category(Data d, boolean few) {
        for (var e : d.profile().categories().entrySet())
            if (!few || e.getValue() >= 2 && e.getValue() <= PIE_VALUES) return e.getKey();
        if (few)
            throw new DatasetException(
                    "数据集「" + d.name() + "」没有不超过 " + PIE_VALUES + " 个分类的字段，画不成环形图", 400);
        List<String> known = DataEaseProfiles.categoryFields(d.fields(), null);
        if (known.isEmpty()) throw new DatasetException("数据集「" + d.name() + "」没有适合分组的字段", 400);
        return known.get(0);
    }

    /** A detail table's first columns: when, then what. */
    static List<String> columns(Data d) {
        List<String> out =
                new ArrayList<>(DataEaseProfiles.dates(d.fields()).stream().limit(1).toList());
        for (String c : d.profile().categories().keySet()) if (out.size() < 6) out.add(c);
        for (String c : DataEaseProfiles.categoryFields(d.fields(), null))
            if (out.size() < 6 && !out.contains(c)) out.add(c);
        return out;
    }

    private void requireTrend(Data d) {
        DataEaseDateLink link = link(d);
        if (!link.linkable())
            throw new DatasetException(
                    "数据集「" + d.name() + "」" + link.reason().replace("关联日期筛选", "画趋势或关联日期筛选"), 400);
    }

    /**
     * Fills in what was left out and refuses, or corrects, what would mislead.
     *
     * @param regrouped whether the chart type or its grouping is new: one people already have is
     *     not questioned again when something else changes
     */
    private Item settle(Data d, Item i, boolean correct, boolean regrouped) {
        String type = i.type();
        builder.template(type);
        requireOwnFields(d, i);
        List<Measure> measures = new ArrayList<>();
        for (Measure m : i.measures()) measures.add(aggregated(d, m, correct));
        List<String> dims = i.dimensions();
        Integer limit = i.limit();
        String granularity = i.granularity();
        Sort sort = i.sort();
        String title = i.title();
        String series = i.series();
        List<Filter> filter = i.filter();

        boolean dated = !dims.isEmpty() && !"table-info".equals(type) && d.date(dims.get(0));
        if (DataEaseDualAxis.is(type)) requireDual(d, i, type);
        boolean cells = DataEaseIndicatorTrend.is(type);
        if (cells && !dated) {
            requireTrend(d);
            throw new DatasetException("指标趋势图要按日期画，分组请用日期字段「" + link(d).field() + "」", 400);
        }
        if (cells && sort != null) {
            if (!correct)
                throw new DatasetException("指标趋势图固定显示最新一期，没有排序；想调整指标的先后，请按想要的顺序重写 measures", 400);
            sort = null;
        }
        if (TRENDS.contains(type) && !dated) {
            requireTrend(d);
            throw new DatasetException(
                    "趋势图要按日期画，分组请用日期字段「" + link(d).field() + "」；比较类别请用柱状图或条形图", 400);
        }
        if (dated) {
            if (limit != null) {
                if (!correct) throw new DatasetException("按日期画的图不能只显示前几个，请改时间范围", 400);
                limit = null;
            }
            if (granularity == null)
                granularity = cells ? cellDays(d, i) : granularity(d, i, i.dateFilter());
            granularity = granularity.trim().toLowerCase(java.util.Locale.ROOT);
            if (cells && Set.of("week", "quarter").contains(granularity)) {
                if (!correct) throw new DatasetException(DataEaseIndicatorTrend.coarse(), 400);
                notes.add(DataEaseIndicatorTrend.coarse());
                granularity = "week".equals(granularity) ? "day" : "month";
            }
            if (link(d).state() == DataEaseDateLink.State.MONTHLY
                    && Set.of("day", "week").contains(granularity)) {
                String why =
                        "「"
                                + d.name()
                                + "」每月只有一条数据，不能按"
                                + DataEaseWords.every(granularity).substring(1)
                                + "看";
                if (!correct && regrouped) throw new DatasetException(why, 400);
                if (correct) {
                    notes.add((title == null ? "有一张图" : "「" + title + "」") + "改为按月：" + why);
                    granularity = "month";
                }
            }
        }
        // A pie somebody asks for is checked against the data; in a whole page the look at its
        // numbers right after does that.
        Integer values =
                dims.isEmpty() || dated
                        ? null
                        : regrouped && !correct && PIES.contains(type)
                                ? values(d, filter, dims.get(0), PIE_VALUES)
                                : d.profile().categories().get(dims.get(0));
        if (regrouped && PIES.contains(type) && values != null && values > PIE_VALUES) {
            String many =
                    "「"
                            + dims.get(0)
                            + "」"
                            + (correct ? "样例里就有 " : "至少有 ")
                            + (values >= DataEaseDatasetProfile.MANY
                                    ? (DataEaseDatasetProfile.MANY - 1) + " 种以上"
                                    : values + " 种");
            boolean steps =
                    sort == null && limit == null && d.profile().inOrder(dims.get(0)) != null;
            String instead = steps ? "柱状图" : "条形图";
            if (!correct) throw new DatasetException(many + "，环形图看不清，请改用" + instead, 400);
            type = steps ? "bar" : "bar-horizontal";
            limit = steps ? null : (Integer) RANKED;
            if (title != null)
                title =
                        steps
                                ? title.replace("占比", "分布")
                                : DataEaseWords.ranked(DataEaseWords.ranking(title), RANKED);
            notes.add(
                    (title == null ? "有一张图" : "「" + title + "」")
                            + "改用"
                            + instead
                            + "："
                            + many
                            + "，环形图看不清");
        }
        if (limit != null && limit == 0) limit = null;
        if (series != null || DataEaseSeries.needed(type)) {
            if (series != null) type = splitType(type);
            String why = unsplittable(d, filter, series, type, dims, measures, regrouped);
            if (why == null && !dated && !dims.isEmpty()) {
                Integer groups =
                        regrouped ? values(d, filter, dims.get(0), DataEaseSeries.GROUPS) : null;
                Integer wanted =
                        limit != null
                                ? limit
                                : groups != null && groups > DataEaseSeries.GROUPS
                                        ? (Integer) RANKED
                                        : null;
                if (wanted != null) {
                    String name =
                            title == null ? "有一张图" : "「" + DataEaseWords.limited(title, null) + "」";
                    filter = largest(d, i, dims.get(0), measures.get(0), wanted, name);
                    if (title != null) title = DataEaseWords.limited(title, null);
                }
                limit = null;
            }
            if (why != null) {
                if (!correct) throw new DatasetException(why, 400);
                notes.add((title == null ? "有一张图" : "「" + title + "」") + "没有拆分：" + why);
                series = null;
                type = DataEaseSeries.plain(type);
            }
        }
        if (sort != null)
            sort =
                    sort.inSequence()
                            ? sequence(d, sort, type, dims, title, correct)
                            : sorted(sort, dims, measures, title, correct);
        if (sort != null && sort.inSequence() && limit != null) {
            if (!correct) throw new DatasetException(EITHER, 400);
            limit = null;
        }
        if (sort != null && DataEaseDualAxis.is(type) && !dims.contains(sort.field())) {
            notes.add((title == null ? "柱线组合图" : "「" + title + "」") + "按日期先后排列：自助报表的柱线组合图不能按数值排序");
            sort = null;
        }
        if (sort == null
                && !measures.isEmpty()
                && !dated
                && (BARS.contains(type) || PIES.contains(type) || "table-normal".equals(type)))
            sort = usual(d, dims, measures, limit);
        Settled now =
                new Settled(
                        type,
                        List.copyOf(dims),
                        List.copyOf(measures),
                        sort,
                        limit,
                        granularity,
                        i.dateFilter(),
                        series,
                        filter);
        String called = title;
        Item out =
                i.with(
                        s -> {
                            now.into(s);
                            s.title = called;
                        });
        // Everything else the editor would refuse: unknown fields, shapes, aggregations.
        builder.draw(
                out.chart(null),
                new DataEaseCanvasBuilder.Source(d.id(), d.name(), d.fields()),
                d.byName(),
                null);
        return out;
    }

    /** Two value axes only over time, one measure on each. */
    private static void requireDual(Data d, Item i, String type) {
        String no =
                DataEaseReading.unable(
                        DataEaseReading.Aid.DUAL, shape(d, i.with(s -> s.type = type)));
        if (no != null) throw new DatasetException(no, 400);
    }

    private static String splitType(String type) {
        return DataEaseSeries.possible(type) ? DataEaseSeries.split(type) : type;
    }

    /** Why a chart cannot be split the way it is asked for; null when it can. */
    private String unsplittable(
            Data d,
            List<Filter> filter,
            String series,
            String type,
            List<String> dims,
            List<Measure> measures,
            boolean fresh) {
        if (series == null) return "堆叠图和分组图要写 series，说明每根柱子按哪个字段拆分";
        if (!DataEaseSeries.possible(type))
            return "这种图不能再按字段拆分，可以用柱状图、条形图、折线图、面积图，汇总表请把字段加到 dimensions 里";
        DataEaseCanvasBuilder.field(d.byName(), series);
        if (dims.contains(series)) return "「" + series + "」已经是分组字段，拆分要用另一个字段";
        if (d.date(series)) return "「" + series + "」是日期，拆分要用分类字段，按日期看请把它放在 dimensions 里";
        if (measures.size() > 1) return "按字段拆分时只能有 1 个指标";
        if (compares(measures)) return "不能一边拆分一边看环比或同比";
        if (!fresh) return null;
        Integer parts = values(d, filter, series, DataEaseSeries.PARTS);
        if (parts != null && parts > DataEaseSeries.PARTS)
            return "「" + series + "」超过 " + DataEaseSeries.PARTS + " 个分类，拆开看不清；可以先只看其中几个，或换一个分类少的字段";
        return null;
    }

    /**
     * DataEase cuts a split chart by rows, not by bars, so "the first ten" becomes a condition on
     * the ten that are largest now.
     */
    private List<Filter> largest(
            Data d, Item i, String group, Measure by, int wanted, String title) {
        int count = Math.min(wanted, DataEaseSeries.GROUPS);
        List<Filter> others = new ArrayList<>();
        List<Filter> among = new ArrayList<>();
        for (Filter f : i.filter()) {
            boolean picked = group.equals(f.field()) && DataEaseChartFilter.IN.equals(f.op());
            if (!picked) others.add(f);
            // Fewer of the ones picked before; asked for more than those, look at all again.
            if (!picked || f.values().size() > count) among.add(f);
        }
        if (i.dateFilter() && link(d).field() != null && period.recent() != null)
            among.add(
                    new Filter(
                            link(d).field(),
                            DataEaseChartFilter.RECENT,
                            List.of(String.valueOf(period.recent()))));
        List<String> top = d.values() == null ? null : d.values().top(group, by, among, count);
        if (top == null || top.isEmpty())
            throw new DatasetException("没能读到「" + group + "」里最多的几个，拆分后不能直接只显示前几个，请稍后再试", 400);
        notes.add(
                title
                        + "只看现在「"
                        + DataEaseWords.measure(by, d.name())
                        + "」最多的 "
                        + top.size()
                        + " 个「"
                        + group
                        + "」：拆分后名单是固定的，以后排名变了不会自动更换");
        others.add(new Filter(group, DataEaseChartFilter.IN, top));
        return List.copyOf(others);
    }

    /**
     * How many values of a field a chart will show; null when nobody can say.
     *
     * @param enough the most a chart can take: a sample with more than these settles it, anything
     *     less is looked up
     */
    private static Integer values(Data d, List<Filter> filter, String field, int enough) {
        Integer left = DataEaseFilterRules.left(filter, field);
        if (left != null) return left;
        Integer seen = d.profile().categories().get(field);
        if (seen != null && seen > enough) return seen;
        var found = d.values() == null ? null : d.values().of(field);
        if (found == null) return seen;
        return Math.max(seen == null ? 0 : seen, found.size());
    }

    /**
     * How many rows a chart may show. A detail table without all its rows looks complete, so only
     * people cut it off: by clicking, or by saying how many they want.
     */
    private Integer rows(String type, Integer limit, boolean correct) {
        if (!"table-info".equals(type) || limit == null || limit == 0) return limit;
        boolean clicked = said == null && !correct;
        return clicked || said != null && ROWS.matcher(said).find() ? limit : null;
    }

    private static final java.util.regex.Pattern ROWS =
            java.util.regex.Pattern.compile(
                    "(\\d+|[二两三五十百千][一二三四五六七八九十百千]*)\\s*(条|行|笔)(?!.{0,6}线)"
                            + "|明细.{0,8}前\\s*\\d+|前\\s*\\d+.{0,4}明细");

    /** A category that has had one value only would be drawn as a single bar. */
    private void alone(DataEaseDatasetProfile.Hints hints, String type, List<String> dims) {
        if (dims.size() != 1 || "table-info".equals(type)) return;
        String by = dims.get(0);
        String only = hints.single().get(by);
        if (only == null || said != null && said.contains(DataEaseFieldRules.subject(by))) return;
        throw new DatasetException("「" + by + "」近期只有一个取值「" + only + "」，分组看不出什么；换一个字段", 400);
    }

    /** Whether the words are about everything there is, and about no time as well. */
    private boolean altogether() {
        return said != null && ALTOGETHER.matcher(said).find() && !LATELY.matcher(said).find();
    }

    private static final java.util.regex.Pattern ALTOGETHER =
            java.util.regex.Pattern.compile("累计|总数|总量|总人数|总共|一共|总计|历史|至今|以来");
    private static final java.util.regex.Pattern LATELY =
            java.util.regex.Pattern.compile("最近|近\\s*[\\d一二两三七]|每天|每日|今天|昨天|本周|上周");

    /** Whether the user's own words ask for more than the page's days. */
    private boolean asked() {
        return said != null && WHOLE.matcher(said).find();
    }

    private static final java.util.regex.Pattern WHOLE =
            java.util.regex.Pattern.compile(
                    "累计|总数|总量|总人数|总共|一共|总计|全部|历史|至今|以来|不限|不随|环比|同比"
                            + "|(按|每个?|逐|分|各)(月|季|年)|月度|季度|年度|[今去前全半]年|近.{0,3}[月年]|[上本]个?[月季]");

    /**
     * Rows load as people scroll, in whatever order the database has them; a list that starts with
     * the oldest day looks as if nothing newer were there.
     */
    private static Sort newest(Data d, List<String> columns) {
        return columns.stream()
                .filter(d::date)
                .findFirst()
                .map(c -> new Sort(c, "desc"))
                .orElse(null);
    }

    private static final String EITHER = "按先后排列和只显示前几个只能选一样：自助报表先取前几行再排，留下的会是不确定的几个";

    /** Groups that follow one another stay in their order; others go by size. */
    private static Sort usual(Data d, List<String> dims, List<Measure> measures, Integer limit) {
        Sort steps = limit == null ? d.profile().inOrder(first(dims)) : null;
        return steps != null ? steps : new Sort(measures.get(0).field().trim(), "desc");
    }

    private static String first(List<String> dims) {
        return dims.isEmpty() ? "" : dims.get(0);
    }

    /** The order the groups of a new chart have by themselves; null when they have none. */
    private static Sort inOrder(Data d, Item i) {
        return "table-info".equals(i.type()) || i.dimensions().isEmpty()
                ? null
                : d.profile().inOrder(i.dimensions().get(0));
    }

    /** Whether "the first few" is meant: clicked, or in the user's own words. */
    private boolean best(boolean correct) {
        return said == null ? !correct : BEST.matcher(said).find();
    }

    private static final java.util.regex.Pattern BEST =
            java.util.regex.Pattern.compile(
                    "(?i)前\\s*[\\d一二两三四五六七八九十几]|top\\s*\\d|最(多|高|大|长|慢|久|少|低|短|快)的");

    /**
     * The groups one after the other: as somebody wrote them, else as their values tell.
     *
     * @return null when the chart is in that order anyway
     */
    private Sort sequence(
            Data d, Sort sort, String type, List<String> dims, String title, boolean correct) {
        String field = blankText(sort.field()) ? first(dims) : sort.field().trim();
        String why = null;
        if (!dims.contains(field) || "table-info".equals(type))
            why =
                    dims.isEmpty() || "table-info".equals(type)
                            ? "这张图没有分组，不能按先后排列"
                            : "按先后排列只能用图上的分组字段：" + String.join("、", dims);
        else if (d.date(field)) return null;
        else if (sort.values().isEmpty()) {
            Sort own = d.profile().inOrder(field);
            if (own != null) return own;
            why = "看不出「" + field + "」的取值谁先谁后；请在 sort 的 values 里按顺序写出取值";
        }
        if (why == null) return new Sort(field, Sort.SEQUENCE, sort.values());
        if (!correct) throw new DatasetException(why, 400);
        notes.add((title == null ? "有一张图" : "「" + title + "」") + "没有按先后排列：" + why);
        return null;
    }

    /** Whether a chart's groups are in their own order, written out or as text. */
    static boolean inOrder(Data d, List<String> dims, Sort sort) {
        return sort != null
                && !dims.isEmpty()
                && (sort.inSequence() || sort.equals(d.profile().inOrder(dims.get(0))));
    }

    /**
     * An order somebody writes out, with the values as the dataset has them: one it does not have
     * would be passed over in silence.
     */
    private Sort asked(Data d, Sort sort, List<String> dims, boolean correct) {
        if (sort == null || !sort.inSequence() || sort.values().isEmpty()) return sort;
        String field = blankText(sort.field()) ? first(dims) : sort.field().trim();
        List<String> wanted = sort.values();
        if (!dims.contains(field) || wanted.equals(d.profile().steps().get(field))) return sort;
        List<String> found = d.values() == null ? null : d.values().of(field);
        if (found == null || found.isEmpty()) return sort;
        List<String> out = new ArrayList<>();
        List<String> none = new ArrayList<>();
        for (String w : wanted) {
            String same =
                    found.stream()
                            .filter(v -> squeezed(v).equals(squeezed(w)))
                            .findFirst()
                            .orElse(null);
            if (same == null) none.add(w);
            else if (!out.contains(same)) out.add(same);
        }
        if (out.isEmpty() && !correct)
            throw new DatasetException(
                    "「"
                            + field
                            + "」里没有「"
                            + String.join("、", none)
                            + "」"
                            + (DataEaseFieldRules.person(field)
                                    ? ""
                                    : "，近期有："
                                            + String.join("、", found.stream().limit(12).toList())),
                    400);
        if (!none.isEmpty()) notes.add("近期的数据里没有「" + String.join("、", none) + "」，排序时没有放进去");
        return out.isEmpty() ? null : new Sort(field, Sort.SEQUENCE, out);
    }

    private static String squeezed(String value) {
        return value.replaceAll("[\\s　]+", "").toLowerCase(java.util.Locale.ROOT);
    }

    /**
     * Adds the groups a chart turned out to have to an order told from the sample. An order somebody
     * wrote stays as it is.
     */
    static Item completed(Item i, Map<String, Object> read) {
        if (!open(i) || !(read.get("rows") instanceof List<?> rows)) return i;
        List<String> known = i.sort().values();
        Set<String> all = new LinkedHashSet<>(known);
        int at = i.dimensions().indexOf(i.sort().field());
        for (Object row : rows)
            if (row instanceof List<?> cells
                    && at >= 0
                    && at < cells.size()
                    && cells.get(at) != null) all.add(String.valueOf(cells.get(at)));
        List<String> ordered = DataEaseSteps.ordered(all);
        if (ordered == null || ordered.equals(known)) return i;
        return i.with(s -> s.sort = new Sort(i.sort().field(), Sort.SEQUENCE, ordered));
    }

    /** Whether a chart's order is the platform's own and may lack a group. */
    static boolean open(Item i) {
        return i.sort() != null
                && i.sort().inSequence()
                && i.sort().values().equals(DataEaseSteps.ordered(i.sort().values()));
    }

    /** A sort by the field's own name; people and the model also use what the chart calls it. */
    private Sort sorted(
            Sort sort, List<String> dims, List<Measure> measures, String title, boolean correct) {
        String wanted = sort.field() == null ? "" : sort.field().trim();
        String field = null;
        if (wanted.isEmpty()) field = measures.isEmpty() ? null : measures.get(0).field();
        for (Measure m : measures)
            if (field == null && (wanted.equals(m.field()) || wanted.equals(m.label())))
                field = m.field();
        if (field == null && dims.contains(wanted)) field = wanted;
        String plain = DataEaseFieldRules.plain(wanted);
        for (Measure m : measures)
            if (field == null && plain.equals(DataEaseFieldRules.plain(m.field())))
                field = m.field();
        if (field != null) return new Sort(field, sort.order());
        List<String> known = new ArrayList<>(dims);
        for (Measure m : measures) known.add(m.field());
        String why = "图上没有「" + wanted + "」，排序字段只能写图上已用的：" + String.join("、", known);
        if (!correct) throw new DatasetException(why, 400);
        notes.add((title == null ? "有一张图" : "「" + title + "」") + "按默认方式排序：" + why);
        return null;
    }

    private void requireOwnFields(Data d, Item i) {
        Set<String> wanted = new LinkedHashSet<>(i.dimensions());
        for (Measure m : i.measures())
            if (m != null && m.field() != null) wanted.add(m.field().trim());
        Map<String, JsonNode> own = d.byName();
        for (String name : wanted) {
            if (own.containsKey(name)) continue;
            for (Data other : data.values())
                if (other != d && other.byName().containsKey(name))
                    throw new DatasetException(
                            "字段「"
                                    + name
                                    + "」在数据集「"
                                    + other.name()
                                    + "」里，不在「"
                                    + d.name()
                                    + "」里；一张图只能用一个数据集，需要跨表请先在自助报表里建关联数据集",
                            400);
        }
    }

    /** Numbers that only identify something are counted; rates are averaged, never added up. */
    private Measure aggregated(Data d, Measure m, boolean correct) {
        if (m == null || blankText(m.field())) throw new DatasetException("指标缺少字段名", 400);
        String name = m.field().trim();
        JsonNode f = d.byName().get(name);
        if (f != null) {
            f = DataEaseCanvasBuilder.countable(d.byName(), name);
            name = f.path("name").asText();
        }
        String compare = DataEaseCompare.named(m.compare());
        if (f == null || f.path("agg").asBoolean(false))
            return new Measure(name, m.agg(), compared(m.label(), compare), compare, m.percent());
        String agg = blankText(m.agg()) ? null : m.agg().trim().toLowerCase(java.util.Locale.ROOT);
        String usual = usualAgg(name, f);
        if (agg == null) agg = usual;
        else if (Set.of("sum", "avg").contains(agg) && DataEaseFieldRules.identifier(name))
            throw new DatasetException(
                    "「" + name + "」是编号一类的字段，求和或平均没有意义；要数有多少个，请用 count_distinct", 400);
        else if ("sum".equals(agg) && DataEaseFieldRules.ratio(name)) {
            if (!correct) throw new DatasetException("「" + name + "」是比率或单价，相加没有意义，请用平均", 400);
            agg = "avg";
            notes.add("「" + name + "」是比率或单价，改用平均");
        }
        String label = m.label();
        if (blankText(label)
                && (DataEaseProfiles.ROWS.equals(name) || "count_distinct".equals(agg)))
            label = DataEaseWords.measure(new Measure(name, agg, null, compare), d.name());
        boolean percent =
                m.percent() != null
                        || compare == null
                                && Set.of("avg", "max", "min").contains(agg)
                                && d.profile().hints().fractions().contains(name);
        return new Measure(name, agg, compared(label, compare), compare, percent);
    }

    /** A percentage of change must not go by the name of the number itself. */
    private static String compared(String label, String compare) {
        return compare == null || blankText(label) || label.matches(".*(环比|同比|增长|变化|涨跌).*")
                ? label
                : label.trim() + DataEaseCompare.word(compare);
    }

    /** How a measure is counted when nobody says. */
    static String usualAgg(String name, JsonNode field) {
        int type = field.path("deType").asInt();
        if (DataEaseProfiles.ROWS.equals(name)) return "count";
        if (type != 2 && type != 3
                || !DataEaseCanvasBuilder.quota(field)
                || DataEaseFieldRules.identifier(name)) return "count_distinct";
        return DataEaseFieldRules.ratio(name) ? "avg" : "sum";
    }

    /** Days when the page shows weeks; months when it shows everything there is. */
    private String granularity(Data d, Item i, boolean linked) {
        DataEaseDateLink link = link(d);
        if (link.state() == DataEaseDateLink.State.MONTHLY) return "month";
        if (DataEaseFilterRules.dated(i.filter())) return "day";
        if (linked && period.enabled()) {
            LocalDate[] r = DataEaseDashboardDesigner.range(period.filter(null), today);
            return ChronoUnit.DAYS.between(r[0], r[1]) > LONG_SPAN_DAYS ? "month" : "day";
        }
        // Nobody knows how far back it all goes, and days over years are only noise.
        return "month";
    }

    private static boolean dateFirst(Data d, Item i) {
        return dateFirst(d, i.dimensions(), i.type());
    }

    private static boolean dateFirst(Data d, List<String> dimensions, String type) {
        return !dimensions.isEmpty() && !"table-info".equals(type) && d.date(dimensions.get(0));
    }

    private void remove(String id) {
        Item i = item(id);
        if (i == null) throw new DatasetException("大纲里没有 id 为 " + id + " 的图", 400);
        items.remove(i);
        changed.add("删了「" + i.title() + "」");
    }

    private void swap(List<String> pair) {
        if (pair == null || pair.size() != 2 || pair.get(0).equals(pair.get(1)))
            throw new DatasetException("swap 的每一项须是两张图的 id", 400);
        Item a = item(pair.get(0));
        Item b = item(pair.get(1));
        if (a == null || b == null) throw new DatasetException("要对调的图不在大纲里", 400);
        if (a.key() != b.key() || !a.key() && !a.dataset().equals(b.dataset()))
            throw new DatasetException("只能在同一个区块里调换位置；指标卡和指标趋势图统一放在页面最上方", 400);
        int x = items.indexOf(a);
        int y = items.indexOf(b);
        items.set(x, b);
        items.set(y, a);
        changed.add("「" + a.title() + "」和「" + b.title() + "」对调了位置");
    }

    // ---- bookkeeping ----

    private void load(DataEaseOutline o) {
        before = o;
        title = o.title();
        audience = o.audience();
        origin = o.origin();
        period = o.dateFilter();
        theme = o.theme();
        layout = o.layout();
        palette = o.palette();
        lastId = o.lastId();
        refusals.clear();
        recounted.clear();
        parts.clear();
        for (Part p : o.datasets()) parts.put(p.id(), p);
        items = new ArrayList<>(o.charts());
        changed.clear();
        notes.clear();
    }

    private void crowded() {
        int figures = items.stream().mapToInt(Item::cells).sum();
        long charts = items.stream().filter(i -> !i.key()).count();
        if (figures > FIGURES) notes.add("页面最上方有 " + figures + " 个指标，超过 " + FIGURES + " 个不容易看出重点");
        if (charts > CHARTS) notes.add("图有 " + charts + " 张，超过 " + CHARTS + " 张页面会很长");
    }

    private DataEaseOutline outline() {
        List<Part> now = new ArrayList<>();
        for (Part p : parts.values()) {
            DataEaseDateLink link = link(data.get(p.id()));
            now.add(new Part(p.id(), p.name(), p.section(), link.field(), link.state()));
        }
        return new DataEaseOutline(
                before.version(),
                before.undoTo(),
                before.status(),
                origin,
                lastId,
                title,
                audience,
                period,
                theme,
                layout,
                palette,
                now,
                List.copyOf(items),
                List.copyOf(notes));
    }

    private void put(Item changed) {
        Data d = data.get(changed.dataset());
        Item now = d == null ? changed : asking(d, changed);
        for (int k = 0; k < items.size(); k++)
            if (items.get(k).id().equals(now.id())) items.set(k, now);
    }

    /** The platform's own question goes with the title: new rows in some time, or all there are. */
    private Item asking(Data d, Item i) {
        String asked = DataEaseWords.howMany(i.question(), ranged(i) && link(d).fresh());
        return java.util.Objects.equals(asked, i.question()) ? i : i.with(s -> s.question = asked);
    }

    private Item item(String id) {
        for (Item i : items) if (i.id().equals(id)) return i;
        return null;
    }

    private List<Item> of(String dataset) {
        return items.stream().filter(i -> i.dataset().equals(dataset)).toList();
    }

    private List<String> ids() {
        return items.stream().map(i -> i.id() + "「" + i.title() + "」").toList();
    }

    private Data dataset(String wanted) {
        if (blankText(wanted)) {
            if (data.size() == 1) return data.values().iterator().next();
            throw new DatasetException("有多个数据集，每张图须写 dataset，可选：" + names(), 400);
        }
        String w = wanted.trim();
        for (Data d : data.values()) if (w.equals(d.id()) || w.equals(d.name())) return d;
        String bare = DataEaseFieldRules.bare(w);
        List<Data> near =
                data.values().stream()
                        .filter(d -> DataEaseFieldRules.bare(d.name()).equals(bare))
                        .toList();
        if (near.size() == 1 && !bare.isEmpty()) return near.get(0);
        throw new DatasetException("没有选数据集「" + w + "」，可选：" + names(), 400);
    }

    private String names() {
        return String.join("、", data.values().stream().map(Data::name).toList());
    }

    private static boolean uses(List<String> dims, List<Measure> measures, String field) {
        return dims.contains(field)
                || measures.stream().anyMatch(m -> m != null && field.equals(m.field()));
    }

    private static List<String> trimmed(List<String> names) {
        return list(names).stream().filter(n -> !blankText(n)).map(String::trim).toList();
    }

    private static <T> List<T> list(List<T> values) {
        return values == null ? List.of() : values;
    }

    private static boolean blankText(String s) {
        return s == null || s.isBlank();
    }
}
