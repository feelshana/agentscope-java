package io.agentscope.dataagent.dataset.dataease;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.dataagent.dataset.DatasetException;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardService.DatasetRef;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardService.Edited;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardService.Session;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Filter;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Measure;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Reading;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Sort;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Trend;
import io.agentscope.dataagent.dataset.dataease.DataEaseOutline.Item;
import io.agentscope.dataagent.dataset.dataease.DataEaseOutline.Part;
import io.agentscope.dataagent.dataset.dataease.DataEaseOutline.Status;
import io.agentscope.dataagent.dataset.dataease.DataEaseOutliner.Data;
import io.agentscope.dataagent.dataset.dataease.DataEaseOutliner.Scope;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiFunction;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * The stage before a dashboard exists: check the datasets, agree on an outline while looking at
 * real data, and make the dashboard once the user asks for it (ADR0184). Afterwards the dashboard
 * itself is what counts and the outline is only a record.
 */
@Service
public class DataEaseOutlineService {
    private static final Logger log = LoggerFactory.getLogger(DataEaseOutlineService.class);

    private final DataEaseDashboardService dashboards;
    private final DataEaseClient client;
    private final DataEaseCanvasBuilder builder;
    private final DataEaseOutlineStore store;
    private final ObjectMapper json;
    private final Clock clock;
    private final DataEaseProfiles profiles;
    private final DataEasePreview preview;

    @Autowired
    public DataEaseOutlineService(
            DataEaseDashboardService dashboards,
            DataEaseClient client,
            DataEaseCanvasBuilder builder,
            DataEaseOutlineStore store,
            ObjectMapper json) {
        this(
                dashboards,
                client,
                builder,
                store,
                json,
                Clock.system(DataEaseDashboardDesigner.ZONE));
    }

    DataEaseOutlineService(
            DataEaseDashboardService dashboards,
            DataEaseClient client,
            DataEaseCanvasBuilder builder,
            DataEaseOutlineStore store,
            ObjectMapper json,
            Clock clock) {
        this.dashboards = dashboards;
        this.client = client;
        this.builder = builder;
        this.store = store;
        this.json = json;
        this.clock = clock;
        this.profiles = new DataEaseProfiles(client, builder, json, dashboards::asUser, clock);
        this.preview = new DataEasePreview(json, builder, clock);
        dashboards.fieldsFrom(
                (userId, ref) -> profiles.fields(dashboards.dataOwner(userId), userId, ref));
    }

    /**
     * @param outline null while the conversation has none
     * @param built whether the conversation has a dashboard, which then is what counts
     * @param blocks what is known about each dataset and what can be chosen from it
     * @param changed what the last change did, one line each
     * @param refused what was left out and why
     */
    public record View(
            DataEaseOutline outline,
            boolean built,
            List<Map<String, Object>> blocks,
            List<String> changed,
            List<String> refused) {}

    /** @param problems differences found when the dashboard was read back */
    public record Built(String dashboardId, String dashboardName, List<String> problems) {}

    // ---- dataset checks ----

    /** What is known about a dataset so far; asking starts the check. */
    public Map<String, Object> profile(String userId, String datasetId) {
        DatasetRef ref = dashboards.dataset(userId, datasetId);
        String owner = dashboards.dataOwner(userId);
        return facts(
                new Data(
                        ref.id(),
                        ref.name(),
                        profiles.fields(owner, userId, ref),
                        profiles.profile(owner, userId, ref)),
                null);
    }

    /** What a text field holds, most frequent first, for people choosing a condition. */
    public Map<String, Object> values(String userId, String datasetId, String field) {
        DatasetRef ref = dashboards.dataset(userId, datasetId);
        String owner = dashboards.dataOwner(userId);
        JsonNode f =
                DataEaseCanvasBuilder.fieldsByName(profiles.fields(owner, userId, ref)).get(field);
        if (f == null) throw new DatasetException("数据集里没有这个字段", 404);
        if (!"d".equals(f.path("groupType").asText()) || f.path("deType").asInt() == 1)
            throw new DatasetException("只有文本类的分组字段可以选取值", 400);
        var found = profiles.values(owner, userId, ref).of(field);
        if (found == null) throw new DatasetException("没有读到「" + field + "」的取值，请稍后再试", 502);
        return Map.of("values", found.values(), "complete", found.complete());
    }

    /** Every field of the conversation's datasets with sample values, for the assistant. */
    public Map<String, Object> fields(RuntimeContext context) {
        String owner = dashboards.dataOwner(context.getUserId());
        return dashboards.fields(context, (userId, ref) -> profiles.sampled(owner, userId, ref));
    }

    private Map<String, Object> facts(Data d, String dateField) {
        DataEaseDatasetProfile p = d.profile();
        DataEaseDateLink link = DataEaseDateLink.of(p, dateField, today());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", d.id());
        out.put("name", d.name());
        out.put("complete", p.complete());
        out.put("rows", p.rows());
        out.put("dates", p.dates());
        out.put("dateState", link.state());
        out.put("dateField", link.field());
        out.put("latest", link.latest());
        out.put("reason", link.reason());
        return out;
    }

    private LocalDate today() {
        return LocalDate.now(clock.withZone(DataEaseDashboardDesigner.ZONE));
    }

    // ---- a first look at the numbers ----

    /**
     * Looks at the numbers of new and changed indicator trends: shares are written in percent, and
     * a cell whose comparison is easily misread gets an explanation. The page asks for the same
     * data right after, so the read is not an extra one.
     */
    private DataEaseOutline looked(
            String userId, List<Data> data, DataEaseOutline before, DataEaseOutline after) {
        List<Item> open =
                after.charts().stream().filter(i -> unseen(before.item(i.id()), i)).toList();
        if (open.isEmpty()) return after;
        Map<String, List<String>> uneven = new java.util.concurrent.ConcurrentHashMap<>();
        List<Item> seen =
                dashboards.each(
                        userId,
                        open,
                        i -> looked(userId, data, after, before.item(i.id()), i, uneven));
        List<String> notes = new ArrayList<>(after.notes());
        notes.addAll(weekends(open, uneven));
        List<Item> charts = new ArrayList<>(after.charts());
        for (int n = 0; n < open.size(); n++) charts.set(charts.indexOf(open.get(n)), seen.get(n));
        return after.charts(charts).notes(notes);
    }

    /** Said once for a change, however many charts it holds for. */
    private static List<String> weekends(List<Item> charts, Map<String, List<String>> uneven) {
        List<Item> falling = charts.stream().filter(i -> uneven.containsKey(i.id())).toList();
        if (falling.isEmpty()) return List.of();
        String which =
                falling.stream()
                        .limit(2)
                        .map(i -> "「" + i.title() + "」")
                        .collect(java.util.stream.Collectors.joining());
        which +=
                falling.size() == 1
                        ? "的" + String.join("、", uneven.get(falling.get(0).id()))
                        : falling.size() == 2 ? "" : "等 " + falling.size() + " 张指标趋势图";
        return List.of(which + "周末比工作日少很多，周末和周一的日环比起伏大是正常的，名称旁的问号里写了说明");
    }

    private static boolean unseen(Item old, Item now) {
        if (now.trend() == null) return false;
        return old == null
                || old.trend() == null
                || !old.trend().compares().equals(now.trend().compares())
                || !old.measures().equals(now.measures())
                || !old.filter().equals(now.filter())
                || !Objects.equals(old.granularity(), now.granularity())
                || old.dateFilter() != now.dateFilter();
    }

    private Item looked(
            String userId,
            List<Data> data,
            DataEaseOutline page,
            Item old,
            Item now,
            Map<String, List<String>> falling) {
        Map<String, Object> read;
        try {
            read = reader(userId, data).apply(page.charts(List.of(now)), now.id());
        } catch (DatasetException e) {
            read = Map.of("error", e.getMessage());
        }
        // The page says itself what went wrong; the numbers are written plainly until then.
        if (read.get("error") != null) return now;
        var looks = DataEaseIndicatorTrend.looks(now, read);
        Trend was = old == null ? null : old.trend();
        List<String> uneven =
                looks.uneven().stream()
                        .filter(
                                name ->
                                        was == null
                                                || !was.notes()
                                                        .containsValue(
                                                                DataEaseIndicatorTrend.UNEVEN))
                        .toList();
        if (!uneven.isEmpty()) falling.put(now.id(), uneven);
        List<String> had =
                was == null ? List.of() : old.measures().stream().map(Measure::field).toList();
        return now.with(
                s -> {
                    // How people have a number written in the editor stays.
                    s.measures =
                            now.measures().stream()
                                    .map(
                                            m ->
                                                    had.contains(m.field())
                                                            ? m
                                                            : m.percent(
                                                                    looks.percent()
                                                                            .contains(m.field())))
                                    .toList();
                    s.trend = new Trend(now.trend().value(), now.trend().compares(), looks.notes());
                });
    }

    // ---- the outline ----

    private Session session(String userId, String conversationId) {
        return dashboards.bound(userId, conversationId);
    }

    private List<Data> data(String userId, Session session) {
        String owner = dashboards.dataOwner(userId);
        // Start every check before waiting for the first one's fields.
        profiles.await(owner, userId, session.datasets(), Duration.ZERO);
        List<Data> out = new ArrayList<>();
        for (DatasetRef ref : session.datasets())
            out.add(
                    new Data(
                            ref.id(),
                            ref.name(),
                            profiles.fields(owner, userId, ref),
                            profiles.profile(owner, userId, ref),
                            profiles.values(owner, userId, ref)));
        return out;
    }

    private DataEaseOutliner outliner(List<Data> data) {
        return new DataEaseOutliner(json, builder, data, today());
    }

    /**
     * The outline's rules for one change, able to read what its charts show now.
     *
     * @param said the user's own words, null when the change was made by clicking
     */
    private DataEaseOutliner outliner(String userId, List<Data> data, String said) {
        return outliner(data).reading(reader(userId, data), said);
    }

    /** Reads one chart of an outline; the same question again is answered from memory. */
    private BiFunction<DataEaseOutline, String, Map<String, Object>> reader(
            String userId, List<Data> data) {
        String owner = dashboards.dataOwner(userId);
        return (o, id) ->
                preview.data(
                        owner,
                        preview.page(o, sources(data)),
                        id,
                        null,
                        request -> dashboards.asUser(userId, () -> client.chartData(request)));
    }

    private static List<DataEaseCanvasBuilder.Source> sources(List<Data> data) {
        return data.stream()
                .map(d -> new DataEaseCanvasBuilder.Source(d.id(), d.name(), d.fields()))
                .toList();
    }

    /** The conversation's outline, or none yet, with what can be chosen for each dataset. */
    public View outline(String userId, String conversationId) {
        Session session = session(userId, conversationId);
        List<Data> data = data(userId, session);
        return view(session, data, latest(userId, session, data), List.of(), List.of());
    }

    private DataEaseOutline latest(String userId, Session session, List<Data> data) {
        DataEaseOutline o = store.latest(userId, session.conversationId());
        return o == null || o.status() == Status.BUILT ? o : outliner(data).fit(o);
    }

    private View view(
            Session session,
            List<Data> data,
            DataEaseOutline outline,
            List<String> changed,
            List<String> refused) {
        boolean built = built(session, outline);
        List<Map<String, Object>> blocks = new ArrayList<>();
        for (Data d : data) {
            Part part = outline == null ? null : outline.part(d.id());
            Map<String, Object> b = facts(d, part == null ? null : part.dateField());
            List<Map<String, Object>> dimensions = new ArrayList<>();
            List<Map<String, Object>> measures = new ArrayList<>();
            d.byName()
                    .forEach(
                            (name, f) -> {
                                Map<String, Object> m = new LinkedHashMap<>();
                                m.put("name", name);
                                if ("q".equals(f.path("groupType").asText())) {
                                    int type = f.path("deType").asInt();
                                    m.put("agg", DataEaseOutliner.usualAgg(name, f));
                                    m.put("number", type == 2 || type == 3);
                                    m.put("id", DataEaseFieldRules.identifier(name));
                                    m.put("ratio", DataEaseFieldRules.ratio(name));
                                    m.put("fixed", f.path("agg").asBoolean(false));
                                    measures.add(m);
                                } else {
                                    m.put("date", f.path("deType").asInt() == 1);
                                    m.put("values", d.profile().categories().get(name));
                                    m.put("sparse", d.profile().sparse().contains(name));
                                    dimensions.add(m);
                                }
                            });
            b.put("dimensions", dimensions);
            b.put("measures", measures);
            b.put(
                    "suggestions",
                    outline == null || built ? List.of() : outliner(data).suggest(outline, d.id()));
            blocks.add(b);
        }
        return new View(outline, built, blocks, changed, refused);
    }

    /**
     * Whether the dashboard is what counts now. Older conversations have one without an outline; an
     * outline that is open although there was a dashboard means that one was deleted.
     */
    private static boolean built(Session session, DataEaseOutline o) {
        return session.dashboardId() != null && (o == null || o.status() == Status.BUILT);
    }

    /** An attempt to make the dashboard began and did not get to its end. */
    private static boolean unfinished(DataEaseOutline o) {
        return o != null && o.status() == Status.CONFIRMED;
    }

    /**
     * Starts an outline.
     *
     * @param mode {@code empty}: an empty block per dataset; {@code rules}: blocks without charts
     *     are filled from field types alone, for when the model cannot do it
     * @param datasetId with rules, the only block to fill, null for all
     */
    public View start(String userId, String conversationId, String mode, String datasetId) {
        boolean rules = "rules".equals(mode);
        if (!rules && !"empty".equals(mode))
            throw new DatasetException("mode 只能是 empty 或 rules", 400);
        Session session = session(userId, conversationId);
        if (rules)
            profiles.await(dashboards.dataOwner(userId), userId, session.datasets(), patience());
        return dashboards.exclusively(
                userId,
                conversationId,
                () -> {
                    List<Data> data = data(userId, session);
                    DataEaseOutline o = draft(userId, session, data);
                    if (o.status() == Status.BUILT) {
                        // Its dashboard was deleted in self-report: the outline is open again.
                        o = o.numbered(o.version() + 1, null);
                        if (!store.add(userId, conversationId, o)) throw conflict();
                    }
                    List<Data> open = new ArrayList<>();
                    for (Data d : data)
                        if (o.of(d.id()).isEmpty()
                                && (datasetId == null || datasetId.equals(d.id()))) open.add(d);
                    if (!rules || open.isEmpty())
                        return view(session, data, o, List.of(), List.of());
                    var made =
                            outliner(data)
                                    .propose(
                                            o,
                                            DataEaseRuleOutline.of(open, null, today()),
                                            Scope.PAGE,
                                            DataEaseOutline.RULES);
                    return view(
                            session,
                            data,
                            save(userId, session, o, looked(userId, data, o, made.outline())),
                            made.changed(),
                            made.refused());
                });
    }

    private Duration patience() {
        return Duration.ofSeconds(client.properties().getOutlineWaitSeconds());
    }

    /** The outline to change, made on first use; refused once there is a dashboard. */
    private DataEaseOutline draft(String userId, Session session, List<Data> data) {
        DataEaseOutline o = latest(userId, session, data);
        String id = session.dashboardId();
        if (id != null) {
            if (unfinished(o)) throw new DatasetException("上次生成没有完成，请先再点一次“生成仪表盘”", 409);
            if (!gone(userId, id)) throw new DatasetException("仪表盘已经生成，现在修改的是仪表盘本身，不再改大纲", 409);
            // Deleted in self-report: back to the outline, with the datasets chosen now.
            if (o != null) o = outliner(data).fit(o);
        }
        if (o != null) return o;
        DataEaseOutline blank = outliner(data).blank().numbered(1, null);
        if (!store.add(userId, session.conversationId(), blank)) throw conflict();
        return blank;
    }

    private boolean gone(String userId, String dashboardId) {
        try {
            dashboards.stored(userId, dashboardId);
            return false;
        } catch (DatasetException e) {
            if (e.status() == 410) return true;
            throw e;
        }
    }

    private static DatasetException conflict() {
        return new DatasetException("大纲刚刚在别处改过，已经换成最新的，请看一下再改", 409);
    }

    private DataEaseOutline save(
            String userId, Session session, DataEaseOutline before, DataEaseOutline after) {
        DataEaseOutline next = after.numbered(before.version() + 1, before.version());
        if (!store.add(userId, session.conversationId(), next)) throw conflict();
        return next;
    }

    /** A change made by clicking, on the version the user was looking at. */
    public View patch(String userId, String conversationId, int version, DataEaseOutlineEdit edit) {
        return dashboards.exclusively(
                userId,
                conversationId,
                () -> {
                    Session session = session(userId, conversationId);
                    List<Data> data = data(userId, session);
                    DataEaseOutline o = draft(userId, session, data);
                    if (o.version() != version) throw conflict();
                    var done = outliner(userId, data, null).apply(o, edit, Scope.PAGE);
                    return view(
                            session,
                            data,
                            save(userId, session, o, looked(userId, data, o, done.outline())),
                            done.changed(),
                            done.refused());
                });
    }

    /** Takes back the last change; the step itself becomes a new version. */
    public View undo(String userId, String conversationId, int version) {
        return dashboards.exclusively(
                userId,
                conversationId,
                () -> {
                    Session session = session(userId, conversationId);
                    List<Data> data = data(userId, session);
                    DataEaseOutline o = draft(userId, session, data);
                    if (o.version() != version) throw conflict();
                    DataEaseOutline earlier =
                            o.undoTo() == null
                                    ? null
                                    : store.version(userId, conversationId, o.undoTo());
                    if (earlier == null) throw new DatasetException("没有可以撤销的修改", 400);
                    // Ids stay unique even for charts that were added and taken back.
                    DataEaseOutline back =
                            new DataEaseOutline(
                                    o.version() + 1,
                                    earlier.undoTo(),
                                    Status.DRAFT,
                                    earlier.origin(),
                                    o.lastId(),
                                    earlier.title(),
                                    earlier.audience(),
                                    earlier.dateFilter(),
                                    earlier.theme(),
                                    earlier.layout(),
                                    earlier.datasets(),
                                    earlier.charts(),
                                    earlier.notes());
                    if (!store.add(userId, conversationId, back)) throw conflict();
                    return view(
                            session, data, outliner(data).fit(back), List.of("已撤销上一步"), List.of());
                });
    }

    // ---- preview ----

    /** The page this outline would become; charts not read yet are marked pending. */
    public Map<String, Object> render(
            String userId, String conversationId, String from, String to) {
        Session session = session(userId, conversationId);
        List<Data> data = data(userId, session);
        DataEaseOutline o = existing(userId, session, data);
        if (o.charts().isEmpty()) {
            Map<String, Object> empty = new LinkedHashMap<>();
            empty.put("id", "outline");
            empty.put("name", o.title());
            empty.put("version", o.version());
            empty.put("blocks", List.of());
            return empty;
        }
        Map<String, Object> page =
                preview.layout(
                        dashboards.dataOwner(userId),
                        preview.page(o, sources(data)),
                        DataEaseDashboardService.range(from, to));
        page.put("version", o.version());
        return page;
    }

    public Map<String, Object> chartData(
            String userId, String conversationId, String chartId, String from, String to) {
        Session session = session(userId, conversationId);
        List<Data> data = data(userId, session);
        DataEaseOutline o = existing(userId, session, data);
        if (o.item(chartId) == null) throw new DatasetException("大纲里没有这张图", 404);
        return preview.data(
                dashboards.dataOwner(userId),
                preview.page(o, sources(data)),
                chartId,
                DataEaseDashboardService.range(from, to),
                request -> dashboards.asUser(userId, () -> client.chartData(request)));
    }

    private DataEaseOutline existing(String userId, Session session, List<Data> data) {
        DataEaseOutline o = latest(userId, session, data);
        if (o == null) throw new DatasetException("这个对话还没有大纲", 404);
        return o;
    }

    // ---- making the dashboard ----

    /**
     * Makes the dashboard from the version the user was looking at, without asking the model
     * again. A conversation gets one dashboard: asking twice returns the same one.
     */
    public Built build(String userId, String conversationId, int version) {
        return dashboards.exclusively(
                userId,
                conversationId,
                () -> {
                    Session session = session(userId, conversationId);
                    List<Data> data = data(userId, session);
                    DataEaseOutline o = existing(userId, session, data);
                    boolean finish = unfinished(o) && session.dashboardId() != null;
                    if (session.dashboardId() != null
                            && !finish
                            && !gone(userId, session.dashboardId()))
                        return new Built(session.dashboardId(), session.dashboardName(), List.of());
                    if (o.version() != version) throw conflict();
                    if (o.charts().isEmpty()) throw new DatasetException("大纲里还没有图，先加一张再生成", 400);
                    store.update(userId, conversationId, o.status(Status.CONFIRMED));
                    var saved = dashboards.create(userId, conversationId, o.spec(), finish);
                    List<Item> made = new ArrayList<>();
                    List<Item> drawn = o.drawn();
                    for (Item i : o.charts())
                        made.add(i.built(saved.chartIds().get(drawn.indexOf(i))));
                    DataEaseOutline done = o.charts(made).status(Status.BUILT);
                    store.update(userId, conversationId, done);
                    List<String> problems =
                            new ArrayList<>(differences(userId, saved.dashboardId(), done));
                    if (done.charts().stream().anyMatch(i -> i.trend() != null))
                        for (String lost :
                                dashboards.incomplete(userId, conversationId, id -> true))
                            problems.add(lost + "没有取到数，那张图可能显示错位，请把它从图里去掉");
                    if (!problems.isEmpty())
                        log.warn(
                                "DataEase dashboard {} differs from its outline: {}",
                                saved.dashboardId(),
                                problems);
                    return new Built(saved.dashboardId(), saved.dashboardName(), problems);
                });
    }

    /** Reads the dashboard back and compares it with what the user agreed to. */
    private List<String> differences(String userId, String dashboardId, DataEaseOutline o) {
        DataEasePage page;
        try {
            page = DataEasePage.of(json, dashboards.stored(userId, dashboardId));
        } catch (DatasetException e) {
            return List.of("仪表盘已经保存，但没能读回来核对：" + e.getMessage());
        }
        List<String> out = new ArrayList<>();
        for (Item i : o.charts()) {
            JsonNode view = page.views().path(i.viewId());
            if (!view.isObject() || !page.placed().containsKey(i.viewId()))
                out.add("「" + i.title() + "」没有保存下来");
            else if (!i.dataset().equals(view.path("tableId").asText()))
                out.add("「" + i.title() + "」用的数据集不对");
            else if (o.filtered() && !Objects.equals(i.dateFilter(), page.dateFiltered(i.viewId())))
                out.add("「" + i.title() + "」的日期关联和大纲不一致");
        }
        return out;
    }

    /** Forgets the outline together with the conversation. */
    public void delete(String userId, String conversationId) {
        dashboards.delete(userId, conversationId);
        store.delete(userId, conversationId);
    }

    // ---- changing the finished dashboard ----

    /** A change made by clicking on the finished dashboard; saved and published at once. */
    public Edited edit(String userId, String conversationId, DataEaseDashboardEdit edit) {
        Session session = session(userId, conversationId);
        return edit(userId, session, new DataEaseTurn(conversationId), edit);
    }

    private Edited edit(
            String userId, Session session, DataEaseTurn turn, DataEaseDashboardEdit edit) {
        if (edit == null) throw new DatasetException("没有写要改什么", 400);
        String conversationId = session.conversationId();
        if (session.dashboardId() == null)
            throw new DatasetException("还没有生成仪表盘：现在只能改大纲，用户点击“生成仪表盘”后才能改仪表盘", 400);
        boolean plain =
                list(edit.update()).stream().noneMatch(DataEaseOutlineService::meaningful)
                        && list(edit.add()).isEmpty();
        if (plain)
            return dashboards.edit(userId, conversationId, turn.chartId(), turn.datasetId(), edit);
        List<Data> data = data(userId, session);
        Set<String> had = new HashSet<>();
        Set<String> touched = new HashSet<>();
        return dashboards.exclusively(
                userId,
                conversationId,
                () -> {
                    Edited done =
                            dashboards.edit(
                                    userId,
                                    conversationId,
                                    turn.chartId(),
                                    turn.datasetId(),
                                    now -> {
                                        var checked = checked(userId, data, now, turn, edit);
                                        had.clear();
                                        touched.clear();
                                        for (Map<String, Object> c : now.charts())
                                            had.add(String.valueOf(c.get("id")));
                                        for (var u : list(checked.edit().update()))
                                            if (u != null && u.trend() != null) touched.add(u.id());
                                        for (var a : list(checked.edit().add()))
                                            if (a != null && a.trend() != null) touched.add("");
                                        return checked;
                                    });
                    if (touched.isEmpty()) return done;
                    List<String> lost =
                            dashboards.incomplete(
                                    userId,
                                    conversationId,
                                    id -> touched.contains(id) || !had.contains(id));
                    if (lost.isEmpty()) return done;
                    dashboards.undo(userId, conversationId);
                    throw new DatasetException(
                            "保存后自助报表没有返回"
                                    + String.join("；", lost)
                                    + "，图上的数字会串位，所以已经撤回，仪表盘和改之前一样；请换一个指标或对比再试",
                            502);
                });
    }

    /**
     * Puts new charts and changed settings through the outline's rules, so that a total does not
     * silently turn into "new this month" just because the dashboard exists already. Only what the
     * change names, and what must follow from it, goes on to the dashboard.
     */
    private DataEaseDashboardService.Checked checked(
            String userId,
            List<Data> data,
            DataEaseDashboardService.Present present,
            DataEaseTurn turn,
            DataEaseDashboardEdit edit) {
        List<DataEaseDashboardEdit.Update> updates = list(edit.update());
        List<DataEaseDashboardEdit.Add> adds = list(edit.add());
        Set<String> notes = new LinkedHashSet<>();
        Set<String> refused = new LinkedHashSet<>();
        DataEaseOutline page =
                asOutline(
                        data,
                        present,
                        edit.dateFilter() != null ? edit.dateFilter() : present.period());
        Set<String> own = unread(present);
        List<DataEaseDashboardEdit.Update> outUpdates = new ArrayList<>();
        List<DataEaseDashboardEdit.Add> outAdds = new ArrayList<>();
        List<String> outRemove = new ArrayList<>(list(edit.remove()));
        for (DataEaseDashboardEdit.Update u : updates) {
            Item old = u == null || u.id() == null ? null : page.item(u.id());
            if (u != null && DataEaseOutliner.manyCards(old, u.type(), u.measures())) {
                // One card has one number: the first takes the chart's place.
                if (turn.chartId() != null)
                    throw new DatasetException(DataEaseOutliner.onlyOne(old), 400);
                List<Measure> all = u.measures() == null ? old.measures() : u.measures();
                u = u.only(all.get(0));
                List<Filter> filter = u.filter();
                Item first = filter == null ? old : old.with(s -> s.filter = filter);
                for (Measure m : all.subList(1, all.size()))
                    outAdds.add(
                            checked(
                                    userId,
                                    data,
                                    outliner(userId, data, turn.said()),
                                    page,
                                    DataEaseOutliner.card(first, m).forDashboard(),
                                    turn.datasetId(),
                                    notes,
                                    refused));
            }
            boolean mine = turn.chartId() == null || u != null && turn.chartId().equals(u.id());
            outUpdates.add(
                    old == null || !mine || !meaningful(u)
                            ? u
                            : checked(
                                    userId,
                                    data,
                                    outliner(userId, data, turn.said()).unread(own),
                                    page,
                                    old,
                                    u,
                                    notes,
                                    refused));
        }
        for (DataEaseDashboardEdit.Add a : adds) {
            DataEaseDashboardEdit.Add out =
                    a == null || turn.chartId() != null
                            ? a
                            : checked(
                                    userId,
                                    data,
                                    outliner(userId, data, turn.said()),
                                    page,
                                    a,
                                    turn.datasetId(),
                                    notes,
                                    refused);
            outAdds.add(out);
            if (out == null || out.trend() == null) continue;
            List<Item> cards = gathered(data, page, out);
            for (Item card : cards) if (!outRemove.contains(card.id())) outRemove.add(card.id());
            if (!cards.isEmpty())
                notes.add("「" + out.title() + "」" + DataEaseOutliner.gathered(cards));
        }
        boolean slicesKnown =
                outAdds.stream()
                                .allMatch(
                                        a ->
                                                a == null
                                                        || slicesKnown(
                                                                data,
                                                                a.dataset(),
                                                                a.type(),
                                                                a.dimensions()))
                        && outUpdates.stream()
                                .filter(u -> u != null && u.id() != null)
                                .filter(u -> page.item(u.id()) != null)
                                .allMatch(
                                        u -> {
                                            Item old = page.item(u.id());
                                            return slicesKnown(
                                                    data,
                                                    old.dataset(),
                                                    u.type() == null ? old.type() : u.type(),
                                                    u.dimensions() == null
                                                            ? old.dimensions()
                                                            : u.dimensions());
                                        });
        return new DataEaseDashboardService.Checked(
                new DataEaseDashboardEdit(
                        outUpdates,
                        outAdds,
                        outRemove.isEmpty() ? null : outRemove,
                        edit.swap(),
                        edit.title(),
                        edit.subtitle(),
                        edit.dateFilter(),
                        edit.theme(),
                        edit.layout()),
                List.copyOf(notes),
                List.copyOf(refused),
                slicesKnown);
    }

    /** The finished dashboard in the outline's words, without the charts the platform cannot make. */
    private DataEaseOutline asOutline(
            List<Data> data,
            DataEaseDashboardService.Present present,
            DataEaseDashboardSpec.DateFilter period) {
        List<Item> charts = new ArrayList<>();
        for (Map<String, Object> facts : present.charts()) {
            Item i = item(facts);
            if (i != null && data.stream().anyMatch(d -> d.id().equals(i.dataset()))) charts.add(i);
        }
        return outliner(data).blank().charts(charts).period(period);
    }

    /** Cards of the page that a new indicator trend says as well. */
    private List<Item> gathered(
            List<Data> data, DataEaseOutline page, DataEaseDashboardEdit.Add trend) {
        Item i =
                new Item(
                        "new",
                        trend.dataset(),
                        trend.type(),
                        trend.title(),
                        null,
                        trend.dimensions(),
                        trend.measures(),
                        null,
                        null,
                        trend.granularity(),
                        true,
                        null,
                        null,
                        null,
                        trend.filter(),
                        null,
                        trend.trend());
        return outliner(data).absorbed(page, i);
    }

    /** Charts with conditions somebody set in the editor and the platform cannot read. */
    private static Set<String> unread(DataEaseDashboardService.Present present) {
        Set<String> out = new HashSet<>();
        for (Map<String, Object> facts : present.charts())
            if (facts.containsKey("note")) out.add(String.valueOf(facts.get("id")));
        return out;
    }

    /**
     * What people can say about the page, one of its datasets or one of its charts: a few sentences
     * worth saying now, and all of them with the reason for those that do not fit.
     */
    public Map<String, Object> asks(
            String userId, String conversationId, String chartId, String datasetId) {
        Session session = session(userId, conversationId);
        DataEaseTurn turn = new DataEaseTurn(conversationId, chartId, datasetId);
        Scope scope = scope(turn, session);
        List<Data> data = data(userId, session);
        DataEaseOutline o = latest(userId, session, data);
        DataEaseAbilities.Page page;
        if (built(session, o)) {
            var present = dashboards.present(userId, session);
            page =
                    new DataEaseAbilities.Page(
                            asOutline(data, present, present.period()),
                            present.theme(),
                            present.layout(),
                            unread(present));
        } else {
            DataEaseOutline now = o == null ? outliner(data).blank() : o;
            page =
                    new DataEaseAbilities.Page(
                            now,
                            DataEaseTheme.named(now.theme()).label(),
                            DataEaseLayout.named(now.layout()).label(),
                            Set.of());
        }
        Item item = scope.chartId() == null ? null : page.outline().item(scope.chartId());
        Map<String, Object> out = new LinkedHashMap<>();
        if (scope.chartId() != null && item == null) {
            // Made in the editor with something the platform does not know.
            out.put("recommended", List.of());
            out.put("all", List.of());
            return out;
        }
        List<DataEaseAbilities.Ask> all =
                new DataEaseAbilities(
                                json,
                                page,
                                data,
                                today(),
                                () -> outliner(userId, data, null).unread(page.unread()),
                                reader(userId, data))
                        .asks(scope);
        out.put("recommended", DataEaseAbilities.recommended(all).stream().map(this::ask).toList());
        out.put("all", all.stream().map(this::ask).toList());
        if (item != null)
            for (Data d : data)
                if (d.id().equals(item.dataset())) {
                    out.put("aids", DataEaseAbilities.aids(d, item));
                    if (item.trend() != null)
                        out.put("cells", DataEaseAbilities.cells(d, item, today()));
                }
        return out;
    }

    /** What an assistant may once have refused and can do now. */
    public static String newlyPossible() {
        return DataEaseAbilities.now();
    }

    /** The reading aids and the limits as the assistant is told about them. */
    public static String readingPrompt() {
        return DataEaseAbilities.READING_PROMPT;
    }

    public static String limitsPrompt() {
        return DataEaseAbilities.limitsPrompt();
    }

    private Map<String, Object> ask(DataEaseAbilities.Ask a) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ability", a.ability().name().toLowerCase(java.util.Locale.ROOT));
        out.put("kind", a.ability().kind.label);
        out.put("say", a.say());
        if (a.edit() != null) out.put("edit", a.edit());
        if (a.why() != null) out.put("why", a.why());
        return out;
    }

    /** Whether a chart is no pie, or one whose number of slices the dataset's check has found. */
    private static boolean slicesKnown(
            List<Data> data, String dataset, String type, List<String> dimensions) {
        if (type == null || !type.startsWith("pie") || list(dimensions).isEmpty()) return true;
        return data.stream()
                .filter(d -> d.id().equals(dataset) || d.name().equals(dataset))
                .anyMatch(d -> d.profile().categories().get(dimensions.get(0)) != null);
    }

    private static boolean meaningful(DataEaseDashboardEdit.Update u) {
        return u != null
                && (u.type() != null
                        || u.dimensions() != null
                        || u.measures() != null
                        || u.limit() != null
                        || u.granularity() != null
                        || u.dateFilter() != null
                        || u.series() != null
                        || u.filter() != null
                        || u.value() != null
                        || u.compares() != null
                        || u.reading().any());
    }

    private DataEaseDashboardEdit.Update checked(
            String userId,
            List<Data> data,
            DataEaseOutliner rules,
            DataEaseOutline page,
            Item old,
            DataEaseDashboardEdit.Update u,
            Set<String> notes,
            Set<String> refused) {
        var change =
                new DataEaseOutlineEdit.Update(
                        old.id(),
                        u.type(),
                        u.title(),
                        null,
                        u.dimensions(),
                        u.measures(),
                        u.sort(),
                        u.limit(),
                        u.granularity(),
                        u.dateFilter(),
                        u.series(),
                        u.filter(),
                        u.axis(),
                        u.axisRight(),
                        u.extremes(),
                        u.average(),
                        u.targets(),
                        u.value(),
                        u.compares());
        DataEaseOutline after;
        try {
            after =
                    rules.refusing("没有保存")
                            .apply(
                                    page,
                                    new DataEaseOutlineEdit(
                                            null,
                                            null,
                                            null,
                                            null,
                                            null,
                                            List.of(change),
                                            null,
                                            null,
                                            null),
                                    Scope.PAGE)
                            .outline();
        } catch (DatasetException e) {
            // Nothing new in it: the dashboard's own check says so in its words.
            if (e.getMessage().contains("没有任何改动")) return u;
            throw e;
        }
        Item next = after.item(old.id());
        notes.addAll(after.notes());
        refused.addAll(rules.refusals());
        if (unseen(old, next)) {
            Map<String, List<String>> uneven = new HashMap<>();
            next = looked(userId, data, page, old, next, uneven);
            notes.addAll(weekends(List.of(next), uneven));
        }
        Trend trend = next.trend();
        // The count of a field in place of the plain row count, for the sake of an average line.
        boolean recounted = rules.recounted(old.id());
        boolean converted = !next.type().equals(old.type());
        boolean regrouped = !next.dimensions().equals(old.dimensions());
        // A trend chart's dates and comparisons were settled together.
        if (trend != null && trend.equals(old.trend()) && next.measures().equals(old.measures()))
            trend = null;
        return new DataEaseDashboardEdit.Update(
                u.id(),
                converted ? next.type() : null,
                next.title().equals(old.title()) ? u.title() : next.title(),
                u.dataset(),
                u.dimensions() != null || regrouped || converted ? next.dimensions() : null,
                u.measures() != null || converted || recounted ? next.measures() : null,
                u.sort() != null || (regrouped || converted || recounted) && next.sort() != null
                        ? next.sort()
                        : null,
                Objects.equals(next.limit(), old.limit())
                        ? null
                        : next.limit() == null ? Integer.valueOf(0) : next.limit(),
                Objects.equals(next.granularity(), old.granularity()) ? null : next.granularity(),
                u.dateFilter() != null || next.dateFilter() == old.dateFilter()
                        ? u.dateFilter()
                        : (Boolean) next.dateFilter(),
                u.dateField(),
                Objects.equals(next.series(), old.series())
                        ? null
                        : next.series() == null ? "" : next.series(),
                u.filter() != null || !next.filter().equals(old.filter()) ? next.filter() : null,
                u.axis(),
                u.axisRight(),
                u.extremes(),
                u.average(),
                u.targets(),
                u.value(),
                u.compares(),
                old.reading().equals(Reading.NONE) && next.reading().equals(Reading.NONE)
                        ? null
                        : next.reading(),
                trend);
    }

    private DataEaseDashboardEdit.Add checked(
            String userId,
            List<Data> data,
            DataEaseOutliner rules,
            DataEaseOutline page,
            DataEaseDashboardEdit.Add a,
            String datasetId,
            Set<String> notes,
            Set<String> refused) {
        Item i =
                rules.draft(
                        page,
                        new DataEaseOutlineEdit.Add(
                                a.type(),
                                a.title(),
                                null,
                                a.dataset() == null || a.dataset().isBlank()
                                        ? datasetId
                                        : a.dataset(),
                                a.dimensions(),
                                a.measures(),
                                a.sort(),
                                a.limit(),
                                a.granularity(),
                                a.dateFilter(),
                                null,
                                a.series(),
                                a.filter(),
                                a.axis(),
                                a.axisRight(),
                                a.extremes(),
                                a.average(),
                                a.targets(),
                                a.value(),
                                a.compares()));
        notes.addAll(rules.notes());
        refused.addAll(rules.refusals());
        if (unseen(null, i)) {
            Map<String, List<String>> uneven = new HashMap<>();
            i = looked(userId, data, page, null, i, uneven);
            notes.addAll(weekends(List.of(i), uneven));
        }
        return new DataEaseDashboardEdit.Add(
                i.type(),
                i.title(),
                i.dataset(),
                i.dimensions(),
                i.measures(),
                i.sort(),
                i.limit(),
                i.granularity(),
                a.width(),
                a.height(),
                a.section(),
                // Left open, the page puts it under its filter if it has one.
                i.dateFilter() ? a.dateFilter() : Boolean.FALSE,
                a.dateField(),
                i.series(),
                i.filter(),
                a.axis(),
                a.axisRight(),
                a.extremes(),
                a.average(),
                a.targets(),
                a.value(),
                a.compares(),
                i.reading(),
                i.trend());
    }

    /** A chart of the dashboard in the outline's words, null for one the platform cannot make. */
    @SuppressWarnings("unchecked")
    private Item item(Map<String, Object> facts) {
        String type = String.valueOf(facts.get("type"));
        if (!builder.chartTypes().contains(type)) return null;
        List<Measure> measures = new ArrayList<>();
        for (Map<String, Object> m : (List<Map<String, Object>>) facts.get("measures"))
            measures.add(
                    new Measure(
                            String.valueOf(m.get("field")),
                            text(m.get("agg")),
                            text(m.get("label")),
                            text(m.get("compare")),
                            Boolean.TRUE.equals(m.get("percent"))));
        Map<String, Object> sort = (Map<String, Object>) facts.get("sort");
        return new Item(
                String.valueOf(facts.get("id")),
                String.valueOf(facts.get("datasetId")),
                type,
                String.valueOf(facts.get("title")),
                null,
                (List<String>) facts.get("dimensions"),
                measures,
                sort == null ? null : new Sort(text(sort.get("field")), text(sort.get("order"))),
                (Integer) facts.get("limit"),
                text(facts.get("granularity")),
                Boolean.TRUE.equals(facts.get("dateFilter")),
                null,
                null,
                text(facts.get("series")),
                (List<Filter>) facts.get("filter"),
                (Reading) facts.get(DataEaseDashboardService.READING),
                (Trend) facts.get(DataEaseDashboardService.TREND));
    }

    private static String text(Object value) {
        return value == null || value.toString().isBlank() ? null : value.toString();
    }

    private static <T> List<T> list(List<T> values) {
        return values == null ? List.of() : values;
    }

    // ---- assistant ----

    private Scope scope(DataEaseTurn turn, Session session) {
        if (turn.datasetId() != null
                && session.datasets().stream().noneMatch(d -> d.id().equals(turn.datasetId())))
            throw new DatasetException("本轮限定的数据集不在本对话里，请让用户重新选择范围", 400);
        return new Scope(turn.datasetId(), turn.chartId());
    }

    /** Writes the charts of the whole page or of some datasets; the others keep theirs. */
    public Map<String, Object> propose(RuntimeContext context, String proposalJson) {
        Session session = dashboards.turn(context);
        String userId = context.getUserId();
        DataEaseTurn turn = context.get(DataEaseTurn.class);
        Scope scope = scope(turn, session);
        var proposal =
                DataEaseSpecReader.read(json, proposalJson, DataEaseOutlineEdit.Proposal.class);
        return dashboards.exclusively(
                userId,
                session.conversationId(),
                () -> {
                    List<Data> data = data(userId, session);
                    DataEaseOutline o = draft(userId, session, data);
                    var made =
                            outliner(userId, data, words(turn))
                                    .propose(o, proposal, scope, DataEaseOutline.MODEL);
                    DataEaseOutline seen = looked(userId, data, o, made.outline());
                    return report(save(userId, session, o, seen), made);
                });
    }

    /** Adds, changes or removes charts of the outline. */
    public Object editOutline(RuntimeContext context, String editJson) {
        Session session = dashboards.turn(context);
        String userId = context.getUserId();
        DataEaseTurn turn = context.get(DataEaseTurn.class);
        Scope scope = scope(turn, session);
        var edit = DataEaseSpecReader.read(json, editJson, DataEaseOutlineEdit.class);
        if (session.dashboardId() != null) {
            // After a long talk about the outline the assistant may reach for this tool once more.
            // The words are the same for the dashboard, so take them for that.
            DataEaseOutline made = store.latest(userId, session.conversationId());
            DataEaseDashboardEdit same =
                    made == null || unfinished(made) ? null : edit.forDashboard(made);
            if (same != null) {
                try {
                    return edit(userId, session, spoken(turn), same);
                } catch (DatasetException e) {
                    // Deleted in self-report: it is the outline's turn again.
                    if (e.status() != 410) throw e;
                }
            }
        }
        return dashboards.exclusively(
                userId,
                session.conversationId(),
                () -> {
                    List<Data> data = data(userId, session);
                    DataEaseOutline o = draft(userId, session, data);
                    var done = outliner(userId, data, words(turn)).apply(o, edit, scope);
                    DataEaseOutline seen = looked(userId, data, o, done.outline());
                    return report(save(userId, session, o, seen), done);
                });
    }

    /** What the user said; for the assistant's changes never "nobody has to have said it". */
    private static String words(DataEaseTurn turn) {
        return turn.said() == null ? "" : turn.said();
    }

    private static DataEaseTurn spoken(DataEaseTurn turn) {
        return new DataEaseTurn(
                turn.conversationId(), turn.chartId(), turn.datasetId(), words(turn));
    }

    /** The user's dashboard conversations; one without a dashboard goes by its outline's title. */
    public List<Map<String, Object>> conversations(String userId) {
        List<Map<String, Object>> all = dashboards.conversations(userId);
        for (Map<String, Object> row : all) {
            if (row.get("dashboardId") != null) continue;
            DataEaseOutline draft = store.latest(userId, (String) row.get("conversationId"));
            if (draft != null) row.put("draftName", draft.title());
        }
        return all;
    }

    /** Changes the finished dashboard; refused while there is none. */
    public Edited editDashboard(RuntimeContext context, String editJson) {
        Session session = dashboards.turn(context);
        DataEaseTurn turn = context.get(DataEaseTurn.class);
        scope(turn, session);
        return edit(
                context.getUserId(),
                session,
                spoken(turn),
                DataEaseSpecReader.read(json, editJson, DataEaseDashboardEdit.class));
    }

    private Map<String, Object> report(DataEaseOutline o, DataEaseOutliner.Result r) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("saved", "大纲已更新；还没有生成仪表盘，用户点击“生成仪表盘”后才会生成");
        out.put("changed", r.changed());
        if (!r.refused().isEmpty()) out.put("refused", r.refused());
        if (!o.notes().isEmpty()) out.put("corrected", o.notes());
        out.put("charts", charts(o, id -> null));
        return out;
    }

    private static List<Map<String, Object>> charts(
            DataEaseOutline o, java.util.function.Function<String, String> check) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Item i : o.drawn()) {
            Map<String, Object> c = new LinkedHashMap<>();
            c.put("id", i.id());
            c.put("dataset", o.part(i.dataset()).name());
            c.put("type", i.type());
            c.put("title", i.title());
            if (i.question() != null) c.put("question", i.question());
            c.put("dimensions", i.dimensions());
            c.put("measures", i.measures());
            if (i.series() != null) c.put("series", i.series());
            if (!i.filter().isEmpty()) c.put("filter", DataEaseFilterRules.hidden(i.filter()));
            if (i.sort() != null) c.put("sort", i.sort());
            if (i.limit() != null) c.put("limit", i.limit());
            if (i.granularity() != null) c.put("granularity", i.granularity());
            c.put("dateFilter", i.dateFilter());
            if (i.trend() != null) {
                c.put("value", i.trend().value());
                c.put("compares", i.trend().compares());
            }
            DataEaseReading.describe(i.reading(), c);
            String seen = check.apply(i.id());
            if (seen != null) c.put("数据", seen);
            out.add(c);
        }
        return out;
    }

    /**
     * What the assistant needs to know at the start of a turn: the stage, what it may touch, the
     * datasets and the present charts. It holds counts and field names, and examples only for
     * fields that are not about people.
     */
    public String context(String userId, DataEaseTurn turn) {
        Session session = session(userId, turn.conversationId());
        String owner = dashboards.dataOwner(userId);
        DataEaseOutline stored = store.latest(userId, turn.conversationId());
        boolean drafting = !built(session, stored);
        if (drafting) profiles.await(owner, userId, session.datasets(), patience());
        List<Data> data = data(userId, session);
        DataEaseOutline o = latest(userId, session, data);
        StringBuilder out = new StringBuilder();
        out.append("\n\n## 本轮情况（平台提供，今天是 ").append(today()).append("）\n");
        List<Map<String, Object>> charts;
        List<Map<String, Object>> others = List.of();
        if (!drafting) {
            out.append(
                    "阶段：仪表盘已经生成，只能用 de_edit_dashboard 修改，保存后立即发布；"
                            + "大纲工具不能再用，之前的图 id（c1、c2 这类）已失效，请用下面列出的 id。\n");
            charts = new ArrayList<>();
            Map<String, Object> now = dashboards.facts(userId, session);
            others = maps(now.get("pageParts"));
            out.append("外观：")
                    .append(now.get("theme"))
                    .append("；版式：")
                    .append(now.get("layout"))
                    .append('\n');
            for (Map<String, Object> facts : maps(now.get("charts"))) {
                Map<String, Object> c = new LinkedHashMap<>(facts);
                c.remove("position");
                c.remove("datasetId");
                charts.add(c);
            }
        } else {
            out.append("阶段：定大纲，还没有生成仪表盘。只能用 de_propose_outline 和 de_edit_outline 改大纲；")
                    .append("生成只能由用户点击页面右上角的“生成仪表盘”。\n");
            ObjectNode dv =
                    o == null || o.charts().isEmpty() ? null : preview.page(o, sources(data));
            charts =
                    o == null
                            ? List.of()
                            : charts(
                                    o,
                                    id -> {
                                        Integer rows = preview.rows(owner, dv, id);
                                        return rows == null
                                                ? null
                                                : rows == 0 ? "没有数据" : "有数据，" + rows + " 行";
                                    });
        }
        out.append("本轮范围：").append(scopeText(turn, session, charts)).append('\n');
        // Next to the question: the assistant tends to repeat what it said earlier in the
        // conversation, also after the platform has learned to do it.
        out.append("现在能做：")
                .append(DataEaseAbilities.now())
                .append("。之前的对话里如果说过这些做不到，那是旧情况，本轮直接照做。\n");
        if (drafting && o != null) {
            out.append("看板名称：").append(o.title());
            if (o.audience() != null) out.append("；给谁看：").append(o.audience());
            out.append("；日期筛选：")
                    .append(
                            o.dateFilter().enabled()
                                    ? "默认"
                                            + DataEaseDashboardDesigner.periodText(
                                                    o.dateFilter().filter(null))
                                    : "不放")
                    .append("；外观：")
                    .append(DataEaseTheme.named(o.theme()).label())
                    .append("；版式：")
                    .append(DataEaseLayout.named(o.layout()).label())
                    .append('\n');
        }
        out.append("\n### 数据集\n");
        for (Data d : data)
            if (turn.datasetId() == null || turn.datasetId().equals(d.id()))
                describe(
                        out,
                        d,
                        profiles.preview(owner, userId, refOf(session, d.id())),
                        o,
                        field -> profiles.seen(owner, userId, refOf(session, d.id()), field));
        out.append("\n### 现有的图\n");
        if (charts.isEmpty()) out.append("还没有图。\n");
        for (Map<String, Object> c : charts) out.append(text(json, c)).append('\n');
        if (!others.isEmpty()) out.append("\n### 页面上的文字、筛选等其他组件\n");
        for (Map<String, Object> c : others) out.append(text(json, c)).append('\n');
        return out.toString();
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> maps(Object value) {
        return value == null ? List.of() : (List<Map<String, Object>>) value;
    }

    private static DatasetRef refOf(Session session, String id) {
        return session.datasets().stream().filter(r -> r.id().equals(id)).findFirst().orElseThrow();
    }

    private static String text(ObjectMapper json, Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            return String.valueOf(value);
        }
    }

    private static String scopeText(
            DataEaseTurn turn, Session session, List<Map<String, Object>> charts) {
        if (turn.chartId() != null) {
            for (Map<String, Object> c : charts)
                if (turn.chartId().equals(c.get("id")))
                    return "只针对「" + c.get("title") + "」（id " + turn.chartId() + "）这一张图，改其他图或整页会被拒绝";
            return "只针对一张图，但它已经不在页面上了，请让用户重新选择";
        }
        if (turn.datasetId() != null)
            for (DatasetRef d : session.datasets())
                if (d.id().equals(turn.datasetId()))
                    return "只针对数据集「" + d.name() + "」，改其他数据集的图或整页设置会被拒绝";
        return "整个页面";
    }

    /** Categories with no more values than this are told in full, to filter or split by. */
    private static final int TOLD = 12;

    /** One dataset: what the check found and the fields to choose from. */
    private void describe(
            StringBuilder out,
            Data d,
            JsonNode sample,
            DataEaseOutline o,
            java.util.function.Function<String, List<String>> seen) {
        DataEaseDatasetProfile p = d.profile();
        Part part = o == null ? null : o.part(d.id());
        DataEaseDateLink link =
                DataEaseDateLink.of(p, part == null ? null : part.dateField(), today());
        out.append("- 「").append(d.name()).append("」：");
        out.append(p.rows() == null ? "行数未知" : p.rows() + " 行");
        if (link.linkable()) {
            out.append("；日期筛选用「").append(link.field()).append("」");
            var date = p.date(link.field());
            if (date.earliest() != null || date.latest() != null)
                out.append("（")
                        .append(date.earliest() == null ? "?" : date.earliest())
                        .append(" 至 ")
                        .append(date.latest() == null ? "?" : date.latest())
                        .append("）");
        }
        out.append(link.linkedByDefault() ? "，默认关联" : "；默认不关联日期筛选：" + link.reason()).append('\n');
        List<String> dates = new ArrayList<>();
        List<String> dimensions = new ArrayList<>();
        List<String> measures = new ArrayList<>();
        for (Map<String, Object> f : DataEaseDatasetProfiler.fields(d.fields(), sample)) {
            String name = String.valueOf(f.get("name"));
            JsonNode field = d.byName().get(name);
            if (field == null) continue;
            if ("q".equals(field.path("groupType").asText())) {
                boolean done = field.path("agg").asBoolean(false);
                measures.add(
                        name + "（" + (done ? "已算好" : DataEaseOutliner.usualAgg(name, field)) + "）");
                continue;
            }
            if (field.path("deType").asInt() == 1) {
                dates.add(name);
                continue;
            }
            String values = p.valuesText(name);
            List<String> about = new ArrayList<>();
            if (values != null) about.add(values + "取值");
            if (p.sparse().contains(name)) about.add("多数行为空，不适合分组");
            boolean person = DataEaseFieldRules.person(name);
            boolean number = DataEaseFieldRules.identifier(name);
            boolean hidden = person || number;
            if (person) about.add(number ? "人员编号" : "人员信息");
            else if (number) about.add("编号");
            List<String> all = hidden ? null : seen.apply(name);
            if (all != null && !all.isEmpty() && all.size() <= TOLD)
                about.add("全部取值：" + String.join("、", all));
            else if (!hidden && f.get("样例") instanceof List<?> examples && !examples.isEmpty())
                about.add("如 " + String.join("、", examples.stream().map(String::valueOf).toList()));
            dimensions.add(about.isEmpty() ? name : name + "（" + String.join("，", about) + "）");
        }
        out.append("  - 日期：").append(dates.isEmpty() ? "无" : String.join("、", dates)).append('\n');
        out.append("  - 分组：")
                .append(dimensions.isEmpty() ? "无" : String.join("、", dimensions))
                .append('\n');
        out.append("  - 指标（括号里是默认算法，“已算好”的不用写 agg）：")
                .append(measures.isEmpty() ? "无" : String.join("、", measures))
                .append('\n');
    }
}
