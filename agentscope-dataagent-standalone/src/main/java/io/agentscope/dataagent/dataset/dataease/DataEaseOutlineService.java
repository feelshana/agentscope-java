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
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiFunction;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import reactor.core.scheduler.Schedulers;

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
        this.preview = new DataEasePreview(json, builder, clock, dashboards.outcomes());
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

    /**
     * @param problems differences found when the dashboard was read back
     * @param checking whether its indicator trends are still being checked; {@link #making} has
     *     what comes of it
     */
    public record Built(
            String dashboardId, String dashboardName, List<String> problems, boolean checking) {}

    /** What the checks of finished dashboards found, by person and conversation. */
    private final Map<String, CompletableFuture<List<String>>> checks = new ConcurrentHashMap<>();

    private static final int CHECKS = 200;

    /** Charts of a page that its small picture is drawn from. */
    private static final int PICTURED = 8;

    // ---- dataset checks ----

    /** What is known about a dataset so far; asking starts the check. */
    public Map<String, Object> profile(String userId, String datasetId) {
        DatasetRef ref = dashboards.dataset(userId, datasetId);
        String owner = dashboards.dataOwner(userId);
        JsonNode fields = profiles.fields(owner, userId, ref);
        Data data = new Data(ref.id(), ref.name(), fields, profiles.profile(owner, userId, ref));
        Map<String, Object> out = facts(data, null);
        List<Map<String, Object>> shown = new ArrayList<>();
        for (Map<String, Object> f :
                DataEaseDatasetProfiler.fields(fields, profiles.preview(owner, userId, ref))) {
            String name = String.valueOf(f.get("name"));
            // DataEase's own count of rows is no field of the dataset.
            if (ROWS.equals(name)) continue;
            Map<String, Object> field = new LinkedHashMap<>();
            field.put("name", name);
            field.put("type", f.get("type"));
            if (f.get("样例") instanceof List<?> examples && !examples.isEmpty())
                field.put("example", examples.get(0));
            field.put("number", "指标".equals(f.get("role")));
            shown.add(field);
        }
        out.put("fields", shown);
        out.put("foreign", DataEaseProfiles.foreign(fields));
        out.put("asks", asks(data));
        return out;
    }

    private static final int ASKS = 3;

    /** What people could ask about a dataset, as they would say it. */
    private static List<String> asks(Data d) {
        List<String> out = new ArrayList<>();
        for (DataEaseOutlineEdit.Add a : DataEaseRuleOutline.charts(d, 0, false)) {
            if (out.size() == ASKS) break;
            if (a.measures() == null || a.dimensions().isEmpty()) continue;
            String what = DataEaseWords.measure(a.measures().get(0), d.name());
            String by = DataEaseFieldRules.subject(a.dimensions().get(0));
            out.add(
                    switch (a.type()) {
                        case "area" -> (months(d, a) ? "每月" : "每天") + "的" + what;
                        case "bar-horizontal" -> "哪些" + by + "的" + what + "最多";
                        default -> "各" + by + "的" + what;
                    });
        }
        return out;
    }

    private static boolean months(Data d, DataEaseOutlineEdit.Add a) {
        var date = d.profile().date(a.dimensions().get(0));
        return date != null && date.monthly();
    }

    /** Datasets a conversation starts with or goes up to. */
    static final int DATASETS = 5;

    /** Datasets whose field names are looked at in one request. */
    private static final int LISTED = 20;

    /**
     * Which of these datasets can be picked: those whose fields all have Chinese names. Reads names
     * only; one that cannot be read comes back without an answer.
     *
     * @param again for somebody who has just renamed the fields
     */
    public List<Map<String, Object>> names(String userId, List<String> datasetIds, boolean again) {
        if (datasetIds == null || datasetIds.isEmpty()) return List.of();
        if (datasetIds.size() > LISTED)
            throw new DatasetException("一次最多核对 " + LISTED + " 个数据集", 400);
        String owner = dashboards.dataOwner(userId);
        Map<DatasetRef, CompletableFuture<JsonNode>> asked = new LinkedHashMap<>();
        for (String id : new java.util.LinkedHashSet<>(datasetIds)) {
            DatasetRef ref = dashboards.dataset(userId, id);
            asked.put(ref, profiles.listed(owner, userId, ref, again));
        }
        List<Map<String, Object>> out = new ArrayList<>();
        asked.forEach(
                (ref, fields) -> {
                    Map<String, Object> one = new LinkedHashMap<>();
                    one.put("id", ref.id());
                    one.put("foreign", foreign(fields));
                    if (client.slow(ref.id())) one.put("slow", true);
                    out.add(one);
                });
        return out;
    }

    /** Null when the fields could not be read; a login that is over is said as such. */
    private static List<String> foreign(CompletableFuture<JsonNode> fields) {
        try {
            return DataEaseProfiles.foreign(fields.join());
        } catch (java.util.concurrent.CompletionException e) {
            if (e.getCause() instanceof SelfReportSignedOutException over) throw over;
            return null;
        }
    }

    /**
     * Binds datasets to a conversation. Charts take their names from the fields, so a dataset newly
     * picked needs Chinese ones; what a draft or dashboard has used so far stays usable.
     */
    public DataEaseDashboardService.Session bind(
            String userId, String conversationId, List<String> datasetIds, String directoryId) {
        List<String> wanted =
                datasetIds == null
                        ? List.of()
                        : datasetIds.stream()
                                .filter(i -> i != null && !i.isBlank())
                                .distinct()
                                .toList();
        DataEaseDashboardService.Session had = dashboards.session(userId, conversationId);
        List<String> before =
                had == null || had.datasets() == null
                        ? List.of()
                        : had.datasets().stream().map(DatasetRef::id).toList();
        List<String> added = wanted.stream().filter(i -> !before.contains(i)).toList();
        if (!added.isEmpty() && wanted.size() > DATASETS)
            throw new DatasetException("一次最多选 " + DATASETS + " 个数据集", 400);
        String owner = dashboards.dataOwner(userId);
        for (String id : added) {
            DatasetRef ref = dashboards.dataset(userId, id);
            List<String> foreign = foreign(profiles.listed(owner, userId, ref, false));
            // Somebody may have renamed them since they were read.
            if (foreign == null || !foreign.isEmpty())
                foreign = foreign(profiles.listed(owner, userId, ref, true));
            if (foreign == null)
                throw new DatasetException("没有读到数据集「" + ref.name() + "」的字段，请稍后再试", 502);
            if (!foreign.isEmpty())
                throw new DatasetException(
                        "数据集「"
                                + ref.name()
                                + "」有 "
                                + foreign.size()
                                + " 个字段不是中文名："
                                + String.join("、", foreign.stream().limit(5).toList())
                                + (foreign.size() > 5 ? " 等" : "")
                                + "。请先在自助报表的数据集里改成中文名，再来选",
                        400);
        }
        DataEaseDashboardService.Session bound =
                dashboards.bind(userId, conversationId, wanted, directoryId);
        if (bound.dashboardId() == null)
            for (DatasetRef ref : bound.datasets()) profiles.prepare(owner, userId, ref);
        return bound;
    }

    /** What a text field held lately, the usual values first, for people choosing a condition. */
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
        return Map.of("values", found);
    }

    /** Every field of the conversation's datasets with sample values, for the assistant. */
    public Map<String, Object> fields(RuntimeContext context) {
        String owner = dashboards.dataOwner(context.getUserId());
        return dashboards.fields(context, (userId, ref) -> profiles.sampled(owner, userId, ref));
    }

    private Map<String, Object> facts(Data d, String dateField) {
        DataEaseDatasetProfile p = d.profile();
        DataEaseDateLink link = DataEaseDateLink.of(p, dateField);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", d.id());
        out.put("name", d.name());
        out.put("complete", p.complete());
        out.put("dates", p.dates());
        out.put("dateState", link.state());
        out.put("dateField", link.field());
        out.put("reason", link.reason());
        if (client.slow(d.id())) out.put("slow", true);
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
    /**
     * @param said what the user asked for when the whole page was written; figures that are nothing
     *     but zero are then left out unless the words name them. Null for single changes, which
     *     are done as they were asked for.
     */
    private DataEaseOutline looked(
            String userId,
            List<Data> data,
            DataEaseOutline before,
            DataEaseOutline after,
            String said) {
        Due due = due(data, before, after, said);
        if (due.none()) return after;
        List<Item> open = due.open();
        List<Item> grouped = due.grouped();
        List<Item> stepped = due.stepped();
        Map<String, List<String>> uneven = new LinkedHashMap<>();
        List<String> idle = new ArrayList<>();
        // All reads start before the first one is waited for, and share the time there is.
        ahead(userId, data, after, due);
        var reader = reader(userId, data, CHECK);
        List<Item> charts = new ArrayList<>(after.charts());
        for (Item i : open)
            charts.set(
                    charts.indexOf(i),
                    looked(read(reader, after, i), before.item(i.id()), i, uneven, said, idle));
        List<String> notes = new ArrayList<>(after.notes());
        notes.addAll(weekends(open, uneven));
        notes.addAll(idle);
        DataEaseOutline seen = after.charts(charts);
        for (Item i : grouped)
            seen = sized(data, seen, i, read(reader, after, i), notes, said != null);
        for (Item i : stepped) {
            Item now = seen.item(i.id());
            Item full = DataEaseOutliner.completed(now, read(reader, after, i));
            if (full != now)
                seen = seen.charts(seen.charts().stream().map(c -> c == now ? full : c).toList());
        }
        return seen.notes(notes);
    }

    /** Charts whose numbers decide something: by what has to be settled. */
    private record Due(List<Item> open, List<Item> grouped, List<Item> stepped) {
        boolean none() {
            return open.isEmpty() && grouped.isEmpty() && stepped.isEmpty();
        }
    }

    private static Due due(
            List<Data> data, DataEaseOutline before, DataEaseOutline after, String said) {
        return new Due(
                after.charts().stream().filter(i -> unseen(before.item(i.id()), i)).toList(),
                after.charts().stream()
                        .filter(i -> regrouped(before.item(i.id()), i) && unsized(data, i))
                        .filter(i -> said != null || doubtful(data, i))
                        .toList(),
                after.charts().stream().filter(i -> resorted(before.item(i.id()), i)).toList());
    }

    private void ahead(String userId, List<Data> data, DataEaseOutline page, Due due) {
        var ahead = reader(userId, data, Duration.ZERO);
        Set<Item> all = new LinkedHashSet<>(due.open());
        all.addAll(due.grouped());
        all.addAll(due.stepped());
        for (Item i : all) read(ahead, page, i);
    }

    /**
     * A change whose numbers nobody has looked at yet.
     *
     * @param said see {@link #looked}
     * @param spoken whether the assistant changed it: it cannot see that a number is always zero
     */
    private record Stage(
            DataEaseOutline before, DataEaseOutline after, String said, boolean spoken) {}

    /** What is still to be looked at in the newest version of a conversation's outline. */
    private record Unseen(int version, List<Stage> stages) {}

    private final Map<String, Unseen> unseen = new ConcurrentHashMap<>();

    /** The newest version that only differs from the one before it in what a look has settled. */
    private record Settled(int from, int to) {}

    private final Map<String, Settled> settled = new ConcurrentHashMap<>();

    /**
     * Saves a change and leaves the look at its numbers for {@link #check}: people see the charts
     * seconds earlier, and the page asks for the same numbers anyway.
     */
    private DataEaseOutline show(
            String userId,
            Session session,
            List<Data> data,
            DataEaseOutline before,
            DataEaseOutline after,
            String said,
            boolean spoken) {
        DataEaseOutline saved = save(userId, session, before, after);
        String key = userId + "|" + session.conversationId();
        Due due = due(data, before, saved, said);
        if (unseen.size() > 500) unseen.clear();
        unseen.compute(
                key,
                (k, had) -> {
                    List<Stage> all = new ArrayList<>();
                    if (had != null && had.version() == before.version()) all.addAll(had.stages());
                    if (spoken || !due.none()) all.add(new Stage(before, saved, said, spoken));
                    return all.isEmpty() ? null : new Unseen(saved.version(), all);
                });
        if (!due.none()) ahead(userId, data, saved, due);
        return saved;
    }

    /**
     * Looks at the numbers of the version on the page and settles what follows from them. Nobody
     * is kept from changing the outline meanwhile; what was changed then is not touched.
     */
    public View check(String userId, String conversationId, int version) {
        Session session = session(userId, conversationId);
        List<Data> data = data(userId, session);
        String key = userId + "|" + conversationId;
        Unseen due = unseen.get(key);
        DataEaseOutline o = latest(userId, session, data);
        if (o == null || due == null || due.version() != version || o.version() != version)
            return view(session, data, o, List.of(), List.of());
        DataEaseOutline seen = o;
        for (Stage s : due.stages()) {
            DataEaseOutline now = seen;
            // A chart that was changed after this stage is looked at with the later one.
            List<Item> had =
                    now.charts().stream()
                            .map(
                                    i ->
                                            i.equals(s.after().item(i.id()))
                                                    ? s.before().item(i.id())
                                                    : i)
                            .filter(Objects::nonNull)
                            .toList();
            DataEaseOutline before = s.before().charts(had);
            seen = looked(userId, data, before, now, s.said());
            if (!s.spoken()) continue;
            Glance glance = new Glance(userId, data, CHECK);
            List<String> notes = new ArrayList<>(seen.notes());
            for (Item i : seen.charts()) {
                String silent = glance.silent(seen, before.item(i.id()), i);
                if (silent != null) notes.add(silent);
            }
            seen = seen.notes(notes);
        }
        DataEaseOutline after = seen;
        return dashboards.exclusively(
                userId,
                conversationId,
                () -> {
                    DataEaseOutline now = latest(userId, session, data);
                    if (now == null || now.version() != version || now.status() != Status.DRAFT)
                        return view(session, data, now, List.of(), List.of());
                    unseen.remove(key, due);
                    if (after.charts().equals(now.charts()) && after.notes().equals(now.notes()))
                        return view(session, data, now, List.of(), List.of());
                    // Undo goes back to what was there before the change, not to half of it.
                    DataEaseOutline next = after.numbered(version + 1, now.undoTo());
                    if (!store.add(userId, conversationId, next)) throw conflict();
                    settled.put(key, new Settled(version, next.version()));
                    return view(session, data, next, List.of(), List.of());
                });
    }

    /** Refuses a change to a version that is not the newest, unless only a look came between. */
    private void requireCurrent(
            String userId, String conversationId, DataEaseOutline o, int version) {
        if (o.version() == version) return;
        Settled last = settled.get(userId + "|" + conversationId);
        if (last == null || last.from() != version || last.to() != o.version()) throw conflict();
    }

    /** Whether a chart's groups were newly put in the platform's order, or there may be others. */
    private static boolean resorted(Item had, Item now) {
        return DataEaseOutliner.open(now)
                && (had == null
                        || !now.sort().equals(had.sort())
                        || !now.filter().equals(had.filter())
                        || now.dateFilter() != had.dateFilter());
    }

    private static boolean regrouped(Item had, Item now) {
        return had == null || !had.dimensions().equals(now.dimensions());
    }

    /** Whether a chart cut off after ten may well have fewer groups than that. */
    private static boolean doubtful(List<Data> data, Item i) {
        Integer seen =
                data.stream()
                        .filter(d -> d.id().equals(i.dataset()))
                        .findFirst()
                        .map(d -> d.profile().categories().get(i.dimensions().get(0)))
                        .orElse(null);
        return i.limit() != null && seen != null && seen < i.limit();
    }

    /** Whether a chart compares groups of which only the sample's are known. */
    private static boolean unsized(List<Data> data, Item i) {
        if (i.dimensions().isEmpty() || i.series() != null) return false;
        if (!i.type().startsWith("pie") && !i.type().startsWith("bar")) return false;
        String by = i.dimensions().get(0);
        return DataEaseFilterRules.left(i.filter(), by) == null
                && data.stream().filter(d -> d.id().equals(i.dataset())).noneMatch(d -> d.date(by));
    }

    /**
     * Fits a chart to the groups it turned out to have: a pie of too many becomes a ranking, a
     * ranking shows the ten that matter, and one of fewer does not claim to be the first ten. It
     * keeps its limit all the same, as another period may have more of them.
     *
     * @param written whether the whole page was just written; a single chart stays as asked for
     */
    private DataEaseOutline sized(
            List<Data> data,
            DataEaseOutline page,
            Item i,
            Map<String, Object> read,
            List<String> notes,
            boolean written) {
        if (read.get("error") != null || !(read.get("rows") instanceof List<?> rows)) return page;
        int groups = rows.size();
        boolean pie = i.type().startsWith("pie");
        // Steps of a scale belong together, as long as there is room for them.
        boolean steps =
                groups <= DataEaseSeries.GROUPS
                        && data.stream()
                                .filter(d -> d.id().equals(i.dataset()))
                                .anyMatch(
                                        d -> DataEaseOutliner.inOrder(d, i.dimensions(), i.sort()));
        if (groups == 0) return page;
        if (!pie && i.limit() != null)
            return groups < i.limit()
                    ? titled(page, i.id(), DataEaseWords.limited(i.title(), null))
                    : page;
        if (!written || groups <= (pie ? DataEaseOutliner.PIE_VALUES : DataEaseOutliner.RANKED))
            return page;
        if (steps && !pie) return page;
        var change =
                new DataEaseOutlineEdit.Update(
                        i.id(),
                        pie ? steps ? "bar" : "bar-horizontal" : null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        steps ? null : (Integer) DataEaseOutliner.RANKED,
                        null,
                        null,
                        null,
                        null);
        try {
            var edit =
                    new DataEaseOutlineEdit(
                            null, null, null, null, null, List.of(change), null, null, null);
            DataEaseOutline now = outliner(data).apply(page, edit, Scope.PAGE).outline();
            String title = now.item(i.id()).title();
            if (pie) title = steps ? title.replace("占比", "分布") : DataEaseWords.ranking(title);
            now =
                    titled(
                            now,
                            i.id(),
                            groups > DataEaseOutliner.RANKED && !steps
                                    ? DataEaseWords.ranked(title, DataEaseOutliner.RANKED)
                                    : DataEaseWords.limited(title, null));
            if (pie)
                notes.add(
                        "「"
                                + i.title()
                                + (steps ? "」改用柱状图：「" : "」改用条形图：「")
                                + i.dimensions().get(0)
                                + "」有 "
                                + groups
                                + " 种，环形图看不清");
            return now;
        } catch (DatasetException e) {
            // It is drawn as it was written.
            return page;
        }
    }

    private static DataEaseOutline titled(DataEaseOutline page, String id, String title) {
        return page.charts(
                page.charts().stream().map(i -> i.id().equals(id) ? i.titled(title) : i).toList());
    }

    /** How long a change waits for the numbers of its indicator trends; they only polish it. */
    private static final Duration LOOK = Duration.ofSeconds(6);

    /** How long a check against a chart's present numbers may take; without them it is refused. */
    private static final Duration CHECK = Duration.ofSeconds(20);

    /** How long suggestions wait for numbers; without them they are only less to the point. */
    private static final Duration HINT = Duration.ofSeconds(4);

    private static Map<String, Object> read(
            BiFunction<DataEaseOutline, String, Map<String, Object>> reader,
            DataEaseOutline page,
            Item i) {
        try {
            return reader.apply(page.charts(List.of(i)), i.id());
        } catch (DatasetException e) {
            return Map.of("error", String.valueOf(e.getMessage()));
        }
    }

    /** Readers for the charts of one change, which share the time it waits for their numbers. */
    private final class Glance {
        private final BiFunction<DataEaseOutline, String, Map<String, Object>> trends;
        private final BiFunction<DataEaseOutline, String, Map<String, Object>> others;

        /** @param hint how long to wait before a number may go unnoticed, null not to look */
        private Glance(String userId, List<Data> data, Duration hint) {
            this.trends = reader(userId, data, LOOK);
            this.others = hint == null ? null : reader(userId, data, hint);
        }

        /** Polishes an indicator trend, and says when a figure that was asked for is always zero. */
        Item at(DataEaseOutline page, Item old, Item now, Set<String> notes) {
            if (unseen(old, now)) {
                Map<String, List<String>> uneven = new HashMap<>();
                List<String> idle = new ArrayList<>();
                Item seen = looked(read(trends, page, now), old, now, uneven, null, idle);
                notes.addAll(weekends(List.of(seen), uneven));
                notes.addAll(idle);
                return seen;
            }
            String silent = silent(page, old, now);
            if (silent != null) notes.add(silent);
            return resorted(old, now)
                    ? DataEaseOutliner.completed(now, read(trends, page, now))
                    : now;
        }

        /** What a chart shows that did not show this before; null when there are numbers. */
        String silent(DataEaseOutline page, Item old, Item now) {
            if (others == null || now.trend() != null) return null;
            List<String> had =
                    old == null ? List.of() : old.measures().stream().map(Measure::field).toList();
            // The row count is only zero where there are no rows, which the page says itself.
            if (now.measures().stream()
                    .allMatch(m -> had.contains(m.field()) || ROWS.equals(m.field()))) return null;
            List<Boolean> flat = DataEaseOutcomes.flat(read(others, page, now));
            List<String> zero = new ArrayList<>();
            for (int m = 0; m < Math.min(flat.size(), now.measures().size()); m++)
                if (Boolean.TRUE.equals(flat.get(m))
                        && !had.contains(now.measures().get(m).field()))
                    zero.add(DataEaseReading.key(now.measures().get(m)));
            return zero.isEmpty()
                    ? null
                    : "「" + now.title() + "」的" + String.join("、", zero) + "全是 0，字段可能没有填";
        }
    }

    private static final String ROWS = "记录数*";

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
            Map<String, Object> read,
            Item old,
            Item now,
            Map<String, List<String>> falling,
            String said,
            List<String> idle) {
        Trend was = old == null ? null : old.trend();
        // The page says itself what went wrong; the numbers are written plainly until then.
        if (read.get("error") != null) {
            List<String> open =
                    now.trend().compares().stream()
                            .filter(c -> was != null && !was.compares().contains(c))
                            .toList();
            if (said == null && !open.isEmpty())
                idle.add(
                        "「"
                                + now.title()
                                + "」的"
                                + DataEaseIndicatorTrend.names(open)
                                + "还没有核对：图取到数后，没有更早的数据时会是空的");
            return now;
        }
        var looks = DataEaseIndicatorTrend.looks(now, read);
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
        List<Measure> shown = working(now, read, said, had, idle);
        List<String> none = DataEaseIndicatorTrend.without(now, read);
        if (!none.isEmpty() && (was == null || !was.compares().equals(now.trend().compares())))
            idle.add(
                    "「"
                            + now.title()
                            + "」"
                            + (said == null ? "的" : "没有放")
                            + DataEaseIndicatorTrend.names(none)
                            + (said == null ? "是空的：" : "：")
                            + "还没有更早的数据可以对比");
        List<String> compares =
                now.trend().compares().stream()
                        .filter(c -> said == null || !none.contains(c))
                        .toList();
        Map<String, String> explained = new LinkedHashMap<>(looks.notes());
        explained.keySet().retainAll(shown.stream().map(Measure::field).toList());
        return now.with(
                s -> {
                    // How people have a number written in the editor stays.
                    s.measures =
                            shown.stream()
                                    .map(
                                            m ->
                                                    had.contains(m.field())
                                                            ? m
                                                            : m.percent(
                                                                    looks.percent()
                                                                            .contains(m.field())))
                                    .toList();
                    s.trend = new Trend(now.trend().value(), compares, explained);
                });
    }

    /**
     * The figures worth their place. One that is zero every day usually counts a field nobody
     * fills in; at the top of a page it reads as "nobody uses this".
     */
    private static List<Measure> working(
            Item now, Map<String, Object> read, String said, List<String> had, List<String> idle) {
        List<Boolean> flat = DataEaseOutcomes.flat(read);
        List<Measure> kept = new ArrayList<>();
        List<String> left = new ArrayList<>();
        List<String> asked = new ArrayList<>();
        for (int m = 0; m < now.measures().size(); m++) {
            Measure measure = now.measures().get(m);
            String name = DataEaseReading.key(measure);
            if (m >= flat.size() || flat.get(m) == null) kept.add(measure);
            else if (said == null || said.contains(name) || said.contains(measure.field())) {
                kept.add(measure);
                // Said once, when it comes.
                if (!had.contains(measure.field())) asked.add(name);
            } else left.add(name);
        }
        if (kept.isEmpty()) {
            kept.addAll(now.measures());
            asked.addAll(left);
            left.clear();
        }
        if (!left.isEmpty())
            idle.add(
                    "「"
                            + String.join("、", left)
                            + "」在默认时间里全是 0，多半是字段没有填，没有放进「"
                            + now.title()
                            + "」");
        if (!asked.isEmpty())
            idle.add("「" + now.title() + "」的" + String.join("、", asked) + "在默认时间里全是 0，字段可能没有填");
        return kept;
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
        return outliner(data).reading(reader(userId, data, CHECK), said);
    }

    /**
     * Reads one chart of an outline; the same question again is answered from memory.
     *
     * @param patience for all reads through this reader together, from now on. A slow dataset
     *     takes a minute to fail, and nothing here is worth keeping people waiting that long.
     */
    private BiFunction<DataEaseOutline, String, Map<String, Object>> reader(
            String userId, List<Data> data, Duration patience) {
        String owner = dashboards.dataOwner(userId);
        long until = System.nanoTime() + patience.toNanos();
        return (o, id) ->
                preview.data(
                        owner,
                        preview.page(o, sources(data)),
                        id,
                        request -> dashboards.asUser(userId, () -> client.chartData(request)),
                        Duration.ofNanos(Math.max(0, until - System.nanoTime())));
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
                                    Sort steps = d.profile().inOrder(name);
                                    if (steps != null) m.put("steps", steps.values());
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
                                            DataEaseRuleOutline.of(data, open, null, client::slow),
                                            Scope.PAGE,
                                            DataEaseOutline.RULES);
                    return view(
                            session,
                            data,
                            show(userId, session, data, o, made.outline(), "", false),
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
            if (unfinished(o)) throw new DatasetException("上次生成没有完成，请先再点一次“保存到自助报表”", 409);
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
                    requireCurrent(userId, conversationId, o, version);
                    var done = outliner(userId, data, null).apply(o, edit, Scope.PAGE);
                    return view(
                            session,
                            data,
                            show(userId, session, data, o, done.outline(), null, false),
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
                    requireCurrent(userId, conversationId, o, version);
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
                                    earlier.palette(),
                                    earlier.datasets(),
                                    earlier.charts(),
                                    earlier.notes());
                    if (!store.add(userId, conversationId, back)) throw conflict();
                    return view(
                            session, data, outliner(data).fit(back), List.of("已撤销上一步"), List.of());
                });
    }

    /** The looks and colours to choose from, as they are drawn, so the page can show them at once. */
    public static Map<String, Object> looks() {
        List<Map<String, Object>> themes = new ArrayList<>();
        for (DataEaseTheme t : DataEaseTheme.values())
            themes.add(
                    Map.of(
                            "id", t.id(),
                            "label", t.label(),
                            "dark", t == DataEaseTheme.DARK,
                            "look", t.colors(),
                            "colors", t.palette()));
        List<Map<String, Object>> palettes = new ArrayList<>();
        for (DataEasePalette p : DataEasePalette.values()) {
            if (p == DataEasePalette.FOLLOW) continue;
            Map<String, Object> colors = new LinkedHashMap<>();
            for (DataEaseTheme t : DataEaseTheme.values()) colors.put(t.id(), p.colors(t));
            palettes.add(Map.of("id", p.id(), "label", p.label(), "colors", colors));
        }
        List<Map<String, String>> inks = new ArrayList<>();
        DataEasePaint.inks().forEach((name, ink) -> inks.add(Map.of("label", name, "color", ink)));
        return Map.of("themes", themes, "palettes", palettes, "inks", inks);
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
        return build(userId, conversationId, version, null, null);
    }

    /**
     * @param name what people called it when they confirmed; null keeps the outline's title
     * @param directoryId where it is filed; null keeps the one chosen before
     */
    public Built build(
            String userId, String conversationId, int version, String name, String directoryId) {
        // What a look at the numbers settles belongs on the dashboard as well.
        Unseen due = unseen.get(userId + "|" + conversationId);
        if (due != null && due.version() == version) check(userId, conversationId, version);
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
                        return new Built(
                                session.dashboardId(), session.dashboardName(), List.of(), false);
                    requireCurrent(userId, conversationId, o, version);
                    if (o.charts().isEmpty()) throw new DatasetException("大纲里还没有图，先加一张再生成", 400);
                    if (name != null && !name.isBlank()) {
                        DataEaseDashboardService.requireShort(name.trim());
                        o = o.named(name.trim());
                    }
                    dashboards.file(userId, conversationId, directoryId);
                    store.update(userId, conversationId, o.status(Status.CONFIRMED));
                    dashboards.making(userId, conversationId, DataEaseDashboardService.SAVING);
                    try {
                        return made(userId, conversationId, o, finish);
                    } catch (DatasetException e) {
                        throw stopped(userId, conversationId, o, e);
                    } finally {
                        dashboards.making(userId, conversationId, null);
                    }
                });
    }

    /**
     * How far the dashboard has come that is being made; the stage is null when none is. Once it
     * is made, whether it is still being checked and what was found.
     */
    public Map<String, Object> making(String userId, String conversationId) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("stage", dashboards.making(userId, conversationId));
        var check = checks.get(userId + "|" + conversationId);
        boolean open = check != null && !check.isDone();
        out.put("checking", open);
        out.put("problems", check == null || open ? List.of() : check.join());
        return out;
    }

    /** Says at which step it stopped, as that decides what people find in self-report now. */
    private DatasetException stopped(
            String userId, String conversationId, DataEaseOutline o, DatasetException e) {
        String stage = dashboards.making(userId, conversationId);
        String why = String.valueOf(e.getMessage()).replaceAll("[。.]+$", "");
        if (DataEaseDashboardService.PUBLISHING.equals(stage))
            return new DatasetException(
                    "已经保存到自助报表，但没有发布成功：" + why + "。再点一次会接着做，不会多出一张", e.status());
        if (!DataEaseDashboardService.SAVING.equals(stage) || e.status() < 500) return e;
        // Nobody answered, which does not say that nothing was written.
        if (DataEaseClient.timedOut(why) && session(userId, conversationId).dashboardId() == null)
            return new DatasetException(
                    "保存时自助报表没有及时回应，不确定有没有存进去：请先到自助报表里看看有没有「" + o.title() + "」，没有再点一次", e.status());
        return new DatasetException("还没有写入自助报表：" + why + "。可以再点一次", e.status());
    }

    private Built made(String userId, String conversationId, DataEaseOutline o, boolean finish) {
        var saved = dashboards.create(userId, conversationId, o.spec(), finish);
        dashboards.making(userId, conversationId, DataEaseDashboardService.CHECKING);
        List<Item> made = new ArrayList<>();
        List<Item> drawn = o.drawn();
        for (Item i : o.charts()) made.add(i.built(saved.chartIds().get(drawn.indexOf(i))));
        DataEaseOutline done = o.charts(made).status(Status.BUILT);
        store.update(userId, conversationId, done);
        List<String> problems;
        boolean checking = false;
        try {
            JsonNode stored = dashboards.dashboard(userId, conversationId);
            problems = differences(stored, done);
            if (done.charts().stream().anyMatch(i -> i.trend() != null)) {
                check(userId, conversationId, saved.dashboardId(), stored);
                checking = true;
            }
        } catch (DatasetException e) {
            problems = List.of("仪表盘已经保存，但没能读回来核对：" + e.getMessage());
        }
        if (!problems.isEmpty())
            log.warn(
                    "DataEase dashboard {} differs from its outline: {}",
                    saved.dashboardId(),
                    problems);
        return new Built(saved.dashboardId(), saved.dashboardName(), problems, checking);
    }

    /**
     * Asks self-report for the numbers of the indicator trends just as they were stored. The
     * dashboard is finished without it, and with slow datasets this takes longer than making it:
     * nobody waits for it.
     */
    private void check(String userId, String conversationId, String dashboardId, JsonNode stored) {
        if (checks.size() > CHECKS) checks.values().removeIf(CompletableFuture::isDone);
        checks.put(
                userId + "|" + conversationId,
                CompletableFuture.supplyAsync(
                        () -> {
                            List<String> out = new ArrayList<>();
                            try {
                                for (String lost :
                                        dashboards.incomplete(userId, stored, id -> true))
                                    out.add(lost + "没有取到数，那张图可能显示错位，请把它从图里去掉");
                            } catch (RuntimeException e) {
                                log.warn("DataEase dashboard {} was not checked", dashboardId, e);
                                out.add("指标趋势图没能核对，请打开仪表盘看一眼数字是否正常");
                            }
                            if (!out.isEmpty())
                                log.warn(
                                        "DataEase dashboard {} lacks numbers: {}",
                                        dashboardId,
                                        out);
                            return out;
                        },
                        Schedulers.boundedElastic()::schedule));
    }

    /** Compares the dashboard as it was stored with what the user agreed to. */
    private List<String> differences(JsonNode stored, DataEaseOutline o) {
        DataEasePage page = DataEasePage.of(json, stored);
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
        checks.remove(userId + "|" + conversationId);
        dashboards.delete(userId, conversationId);
        store.delete(userId, conversationId);
    }

    // ---- changing the finished dashboard ----

    /** A change made by clicking on the finished dashboard; saved and published at once. */
    public Edited edit(String userId, String conversationId, DataEaseDashboardEdit edit) {
        Session session = session(userId, conversationId);
        return edit(userId, session, new DataEaseTurn(conversationId), edit);
    }

    /**
     * What a change is going to look like, without saving it: the page shows it while the change is
     * being saved.
     *
     * @param edit as the page or the assistant writes it
     * @param said the user's words when the change is the assistant's, else null
     */
    public Map<String, Object> trial(
            String userId,
            String conversationId,
            String edit,
            String chartId,
            String datasetId,
            String said,
            String from,
            String to) {
        if (edit == null || edit.isBlank()) throw new DatasetException("没有写要改什么", 400);
        Session session = session(userId, conversationId);
        DataEaseTurn turn = new DataEaseTurn(conversationId, chartId, datasetId, said);
        var change = DataEaseSpecReader.read(json, turn.named(edit), DataEaseDashboardEdit.class);
        List<Data> data = plain(change) ? List.of() : data(userId, session);
        return dashboards.trial(
                userId,
                conversationId,
                chartId,
                datasetId,
                DataEaseDashboardService.range(from, to),
                now ->
                        data.isEmpty()
                                ? new DataEaseDashboardService.Checked(
                                        change, List.of(), List.of(), false)
                                : checked(userId, data, now, turn, change));
    }

    /** Whether a change is about the page or a title only, which needs no look at the datasets. */
    private static boolean plain(DataEaseDashboardEdit edit) {
        return list(edit.update()).stream().noneMatch(DataEaseOutlineService::meaningful)
                && list(edit.add()).isEmpty();
    }

    private Edited edit(
            String userId, Session session, DataEaseTurn turn, DataEaseDashboardEdit edit) {
        if (edit == null) throw new DatasetException("没有写要改什么", 400);
        String conversationId = session.conversationId();
        if (session.dashboardId() == null)
            throw new DatasetException("还没有生成仪表盘：现在只能改大纲，用户点击“保存到自助报表”后才能改仪表盘", 400);
        if (plain(edit))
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
                                    dashboards.dashboard(userId, conversationId),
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
        Glance glance = new Glance(userId, data, turn.said() == null ? null : HINT);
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
                                    glance,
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
                                    glance,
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
                                    glance,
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
                        edit.title() == null && turn.chartId() == null && turn.datasetId() == null
                                ? followed(
                                        data, present, page, outUpdates, outAdds, outRemove, notes)
                                : edit.title(),
                        edit.subtitle(),
                        edit.dateFilter(),
                        edit.theme(),
                        edit.layout(),
                        edit.palette()),
                List.copyOf(notes),
                List.copyOf(refused),
                slicesKnown);
    }

    /** The page's title when it has to follow what all the charts are about now, else null. */
    private String followed(
            List<Data> data,
            DataEaseDashboardService.Present present,
            DataEaseOutline page,
            List<DataEaseDashboardEdit.Update> updates,
            List<DataEaseDashboardEdit.Add> adds,
            List<String> removed,
            Set<String> notes) {
        // A chart or condition from the editor that the platform cannot read may be about the rest.
        if (present.title() == null
                || page.charts().size() != present.charts().size()
                || !unread(present).isEmpty()) return null;
        List<DataEaseOutliner.Covered> now = new ArrayList<>();
        for (Item i : page.charts()) {
            if (removed.contains(i.id())) continue;
            List<Filter> filter = i.filter();
            for (DataEaseDashboardEdit.Update u : updates)
                if (u != null && i.id().equals(u.id()) && u.filter() != null) filter = u.filter();
            now.add(new DataEaseOutliner.Covered(i.dataset(), filter));
        }
        for (DataEaseDashboardEdit.Add a : adds)
            if (a != null)
                now.add(
                        new DataEaseOutliner.Covered(
                                a.dataset(), a.filter() == null ? List.of() : a.filter()));
        List<DataEaseOutliner.Covered> was = DataEaseOutliner.covered(page.charts());
        String title = outliner(data).pageTitle(present.title(), was, now);
        if (!title.equals(present.title())) return title;
        String left = DataEaseOutliner.tooNarrow(title, was, now);
        if (left != null) notes.add(left);
        return null;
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
                        trend.trend(),
                        null);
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
                            present.palette(),
                            unread(present));
        } else {
            DataEaseOutline now = o == null ? outliner(data).blank() : o;
            page =
                    new DataEaseAbilities.Page(
                            now,
                            DataEaseTheme.named(now.theme()).label(),
                            DataEaseLayout.named(now.layout()).label(),
                            DataEasePalette.named(now.palette()).label(),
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
        var hints = reader(userId, data, HINT);
        List<DataEaseAbilities.Ask> all =
                new DataEaseAbilities(
                                json,
                                page,
                                data,
                                today(),
                                () -> outliner(data).reading(hints, null).unread(page.unread()),
                                hints)
                        .asks(scope);
        out.put("recommended", DataEaseAbilities.recommended(all).stream().map(this::ask).toList());
        out.put("all", all.stream().map(this::ask).toList());
        if (item != null)
            for (Data d : data)
                if (d.id().equals(item.dataset())) {
                    out.put("aids", DataEaseAbilities.aids(d, item));
                    if (item.trend() != null) out.put("cells", DataEaseAbilities.cellChoices(item));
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
                        || u.color() != null
                        || u.colorOf() != null
                        || u.reading().any());
    }

    private DataEaseDashboardEdit.Update checked(
            Glance glance,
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
                        u.compares(),
                        u.color(),
                        u.colorOf(),
                        u.numbers(),
                        u.places());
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
        next = glance.at(page, old, next, notes);
        Trend trend = next.trend();
        // The count of a field in place of the plain row count, for the sake of an average line.
        boolean recounted = rules.recounted(old.id());
        boolean converted = !next.type().equals(old.type());
        boolean regrouped = !next.dimensions().equals(old.dimensions());
        // Only the first few of a scale: they are ranked by their numbers from then on.
        boolean reordered =
                old.sort() != null && old.sort().inSequence() && !old.sort().equals(next.sort());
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
                u.sort() != null
                                || (regrouped || converted || recounted || reordered)
                                        && next.sort() != null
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
                u.color(),
                u.colorOf() == null ? null : named(u.colorOf(), next),
                u.numbers(),
                u.places(),
                old.reading().equals(Reading.NONE) && next.reading().equals(Reading.NONE)
                        ? null
                        : next.reading(),
                trend);
    }

    /** Colours by the names the rules have found for what people said. */
    private static Map<String, String> named(Map<String, String> wanted, Item next) {
        Map<String, String> parts = next.paint() == null ? Map.of() : next.paint().parts();
        Map<String, String> out = new LinkedHashMap<>();
        wanted.forEach(
                (name, ink) -> {
                    String real =
                            parts.containsKey(name.trim())
                                    ? name.trim()
                                    : parts.keySet().stream()
                                            .filter(
                                                    p ->
                                                            p.contains(name.trim())
                                                                    || name.contains(p))
                                            .findFirst()
                                            .orElse(name);
                    out.put(real, ink);
                });
        return out;
    }

    private DataEaseDashboardEdit.Add checked(
            Glance glance,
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
                                a.compares(),
                                a.color(),
                                a.colorOf(),
                                a.numbers(),
                                a.places()));
        notes.addAll(rules.notes());
        refused.addAll(rules.refusals());
        i = glance.at(page, null, i, notes);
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
                a.color(),
                i.paint() == null || i.paint().parts().isEmpty() ? a.colorOf() : i.paint().parts(),
                a.numbers(),
                a.places(),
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
        return new Item(
                String.valueOf(facts.get("id")),
                String.valueOf(facts.get("datasetId")),
                type,
                String.valueOf(facts.get("title")),
                null,
                (List<String>) facts.get("dimensions"),
                measures,
                (Sort) facts.get(DataEaseDashboardService.SORTED),
                (Integer) facts.get("limit"),
                text(facts.get("granularity")),
                Boolean.TRUE.equals(facts.get("dateFilter")),
                null,
                null,
                text(facts.get("series")),
                (List<Filter>) facts.get("filter"),
                (Reading) facts.get(DataEaseDashboardService.READING),
                (Trend) facts.get(DataEaseDashboardService.TREND),
                (DataEaseDashboardSpec.Paint) facts.get(DataEaseDashboardService.PAINT));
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
                    DataEaseOutliner.Result made;
                    try {
                        made =
                                outliner(userId, data, words(turn))
                                        .propose(o, proposal, scope, DataEaseOutline.MODEL);
                    } catch (DatasetException e) {
                        throw tried(userId, turn, e);
                    }
                    tries.remove(userId + "|" + turn.conversationId());
                    DataEaseOutline shown =
                            show(userId, session, data, o, made.outline(), words(turn), false);
                    return report(userId, data, shown, made);
                });
    }

    /** How often a proposal for the same words was turned down. */
    private record Tries(String said, int count) {}

    private final Map<String, Tries> tries = new ConcurrentHashMap<>();

    private static final int TRIES = 2;

    /** Once the reasons have been given twice, trying again only keeps people waiting. */
    private DatasetException tried(String userId, DataEaseTurn turn, DatasetException e) {
        if (tries.size() > 500) tries.clear();
        Tries now =
                tries.merge(
                        userId + "|" + turn.conversationId(),
                        new Tries(words(turn), 1),
                        (had, one) ->
                                had.said().equals(one.said())
                                        ? new Tries(one.said(), had.count() + 1)
                                        : one);
        return now.count() < TRIES
                ? e
                : new DatasetException(
                        e.getMessage() + " 已经试了 " + now.count() + " 次，不要再提交，把上面的原因告诉用户。",
                        e.status());
    }

    /** Adds, changes or removes charts of the outline. */
    public Object editOutline(RuntimeContext context, String editJson) {
        Session session = dashboards.turn(context);
        String userId = context.getUserId();
        DataEaseTurn turn = context.get(DataEaseTurn.class);
        Scope scope = scope(turn, session);
        var edit = DataEaseSpecReader.read(json, turn.named(editJson), DataEaseOutlineEdit.class);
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
                    DataEaseOutline shown =
                            show(userId, session, data, o, done.outline(), null, true);
                    return report(userId, data, shown, done);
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
            DataEaseOutline o = store.latest(userId, (String) row.get("conversationId"));
            if (o == null) continue;
            if (row.get("dashboardId") == null) row.put("draftName", o.title());
            // Enough for a small picture of the page; what was changed later need not show in it.
            row.put("types", o.charts().stream().map(Item::type).limit(PICTURED).toList());
            row.put("theme", o.theme());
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
                DataEaseSpecReader.read(json, turn.named(editJson), DataEaseDashboardEdit.class));
    }

    private Map<String, Object> report(
            String userId, List<Data> data, DataEaseOutline o, DataEaseOutliner.Result r) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("saved", "大纲已更新；还没有生成仪表盘，用户点击“保存到自助报表”后才会生成");
        out.put("changed", r.changed());
        if (!r.refused().isEmpty()) out.put("refused", r.refused());
        if (!o.notes().isEmpty()) out.put("corrected", o.notes());
        out.put("charts", charts(o, outcomes(dashboards.dataOwner(userId), data, o)));
        return out;
    }

    /** How the last read of each chart ended, for the assistant. */
    private java.util.function.Function<String, String> outcomes(
            String owner, List<Data> data, DataEaseOutline o) {
        ObjectNode dv = o.charts().isEmpty() ? null : preview.page(o, sources(data));
        return id -> preview.outcome(owner, dv, id);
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
            if (i.sort() != null)
                c.put(
                        "sort",
                        // The platform's own order needs no list, and names are not for telling.
                        DataEaseOutliner.open(i) || DataEaseFieldRules.person(i.sort().field())
                                ? new Sort(i.sort().field(), i.sort().order())
                                : i.sort());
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
                    "阶段：仪表盘已经生成，只能用 de_edit_dashboard 修改，保存后立即生效；"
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
                    .append("生成只能由用户点击页面右上角的“保存到自助报表”。\n");
            charts = o == null ? List.of() : charts(o, outcomes(owner, data, o));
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

    /** Whether the page is still empty and this turn is about the whole of it. */
    public boolean first(String userId, DataEaseTurn turn) {
        if (turn.chartId() != null) return false;
        Session session = session(userId, turn.conversationId());
        if (session.dashboardId() != null) return false;
        DataEaseOutline o = store.latest(userId, turn.conversationId());
        return o == null || o.charts().isEmpty();
    }

    /** What the assistant needs for a first version: the datasets and how their numbers add up. */
    public String brief(String userId, DataEaseTurn turn) {
        Session session = session(userId, turn.conversationId());
        String owner = dashboards.dataOwner(userId);
        profiles.await(owner, userId, session.datasets(), patience());
        StringBuilder out = new StringBuilder("\n\n## 数据集（平台提供，今天是 ").append(today()).append("）\n");
        for (Data d : data(userId, session)) {
            if (turn.datasetId() != null && !turn.datasetId().equals(d.id())) continue;
            DatasetRef ref = refOf(session, d.id());
            describe(
                    out,
                    d,
                    profiles.preview(owner, userId, ref),
                    null,
                    field -> profiles.seen(owner, userId, ref, field));
            reckoning(out, d);
            if (client.slow(d.id()))
                out.append("  - 取数很慢（最近超过 30 秒）：用户没说想看什么时，这个数据集只写 ")
                        .append(DataEaseRuleOutline.SLOW)
                        .append(" 张图；问到的照写\n");
        }
        return out.toString();
    }

    /** How the numbers of a dataset have to be reckoned, as far as its fields and sample tell. */
    private static void reckoning(StringBuilder out, Data d) {
        DataEaseDatasetProfile.Hints hints = d.profile().hints();
        if (!hints.blank().isEmpty())
            out.append("  - 没有填值、不能用的字段：").append(String.join("、", hints.blank())).append('\n');
        List<String> shares = new ArrayList<>();
        for (String x : hints.shares()) {
            // "成功率文本" next to a number of the same name: the number can be reckoned with.
            String number =
                    d.byName().values().stream()
                            .filter(f -> "q".equals(f.path("groupType").asText()))
                            .map(f -> f.path("name").asText())
                            .filter(x::startsWith)
                            .findFirst()
                            .orElse(null);
            if (number == null) shares.add(x);
            else
                out.append("  - 数法：不要用「")
                        .append(x)
                        .append("」，改用「")
                        .append(number)
                        .append("」，是同一个数，能排序、能取平均\n");
        }
        if (!shares.isEmpty())
            out.append("  - 数法：")
                    .append(quoted(shares))
                    .append("是文字形式的百分比，不能计算、不能画走势；要看时写一张明细表：不写 measures，dimensions 写日期或名称再加这些字段\n");
        if (hints.idle()) out.append("  - 近 30 天没有数据：平台会自动改看全部时间，不用写 dateFilter，在回复里提一句\n");
        hints.single()
                .forEach(
                        (field, value) ->
                                out.append("  - 「")
                                        .append(field)
                                        .append("」近期只有一个取值「")
                                        .append(value)
                                        .append("」，不要按它分组\n"));
        List<String> tallies = new ArrayList<>();
        List<String> stocks = new ArrayList<>();
        List<String> flags = new ArrayList<>();
        for (JsonNode f : d.byName().values()) {
            String name = f.path("name").asText();
            if (!"q".equals(f.path("groupType").asText()) || f.path("agg").asBoolean(false))
                continue;
            if (DataEaseFieldRules.tally(name)) tallies.add(name);
            if (DataEaseFieldRules.stock(name)) stocks.add(name);
            if (DataEaseFieldRules.flag(name)) flags.add(name);
        }
        if (!tallies.isEmpty())
            out.append("  - 数法：每行已经带着数量")
                    .append(quoted(tallies))
                    .append("，问次数、用量时对它求和；记录数* 只是行数，不是次数\n");
        if (!stocks.isEmpty())
            out.append("  - 数法：")
                    .append(quoted(stocks))
                    .append("是每天一份的存量，跨天相加会重复；按对象比较用 avg，按天看用 sum\n");
        if (!flags.isEmpty())
            out.append("  - 数法：")
                    .append(quoted(flags))
                    .append(
                            "是 0/1，不能分组；想看是和否各多少，写两张图，各加一个 filter：是"
                                    + " {\"op\":\"ge\",\"values\":[\"1\"]}，否"
                                    + " {\"op\":\"le\",\"values\":[\"0\"]}\n");
    }

    private static String quoted(List<String> names) {
        return "「" + String.join("」「", names) + "」";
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
                    return "只针对「" + c.get("title") + "」这一张图，id 写 \"this\"；改其他图或整页会被拒绝";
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
        DataEaseDateLink link = DataEaseDateLink.of(p, part == null ? null : part.dateField());
        out.append("- 「").append(d.name()).append("」：");
        if (link.linkable()) out.append("日期筛选用「").append(link.field()).append("」");
        out.append(link.linkedByDefault() ? "，默认关联" : (link.linkable() ? "；" : "") + "默认不关联日期筛选")
                .append(link.reason() == null ? "" : "：" + link.reason())
                .append('\n');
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
            if (values != null) about.add(values);
            if (p.sparse().contains(name)) about.add("多数行为空，不适合分组");
            if (p.inOrder(name) != null) about.add("有先后顺序");
            boolean person = DataEaseFieldRules.person(name);
            boolean number = DataEaseFieldRules.identifier(name);
            boolean hidden = person || number;
            if (person) about.add(number ? "人员编号" : "人员信息");
            else if (number) about.add("编号");
            List<String> all = hidden ? null : seen.apply(name);
            if (all != null && !all.isEmpty() && all.size() <= TOLD)
                about.add("样例里有：" + String.join("、", all));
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
