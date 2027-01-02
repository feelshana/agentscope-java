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

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.dataagent.dataset.DatasetException;
import io.agentscope.dataagent.dataset.KnowledgeBaseAccessService;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Filter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Service;

/**
 * Chat-driven DataEase dashboards (demo). A conversation is bound to one existing DataEase dataset;
 * the assistant's spec is expanded into a native, unpublished DataEase dashboard that people keep
 * editing and publish in DataEase. All calls use the configured DataEase service account, so the
 * demo is limited to platform administrators.
 */
@Service
public class DataEaseDashboardService {
    public static final String AGENT_ID = "dataease-dashboard-agent";

    /** Conversation binding; dashboardId is null until the first save. */
    /** A dataset chosen for the conversation. */
    public record DatasetRef(String id, String name) {}

    /**
     * One conversation's binding: the chosen datasets and the dashboard made from them.
     * datasetId/datasetName are the first dataset, for older pages. orgId is the self-report project the conversation belongs to; directoryId/directoryName
     * the project directory a new dashboard is filed into (null in standard mode and for older
     * conversations).
     */
    public record Session(
            String conversationId,
            List<DatasetRef> datasets,
            String dashboardId,
            String dashboardName,
            String editUrl,
            String orgId,
            String directoryId,
            String directoryName) {
        public String datasetId() {
            return datasets.get(0).id();
        }

        public String datasetName() {
            return datasets.get(0).name();
        }

        Session withDashboard(String id, String name, String url) {
            return new Session(
                    conversationId, datasets, id, name, url, orgId, directoryId, directoryName);
        }
    }

    /**
     * @param chartIds ids of the charts in the order they were described; empty when the
     *     conversation already had its dashboard and nothing was written
     */
    public record Saved(
            String dashboardId,
            String dashboardName,
            @JsonIgnore String editUrl,
            List<String> chartIds) {}

    /** What an edit did, item by item; everything not listed is exactly as before. */
    public record Edited(
            String dashboardId,
            String dashboardName,
            List<String> changed,
            List<String> added,
            List<String> removed,
            List<String> notes,
            List<String> advice,
            List<String> refused) {}

    private final DataEaseClient client;
    private final DataEaseCanvasBuilder builder;
    private final DataEaseCountedFields counted;
    private final KnowledgeBaseAccessService access;
    private final ObjectMapper json;
    private final DataEaseSessionStore sessions;
    private final Map<String, Object> locks = new ConcurrentHashMap<>();

    /** Earlier versions of each conversation's dashboard. */
    private final DataEaseRevisionStore revisions;

    private final SelfReportClient selfReport;

    /** Latest self-report login per platform user, refreshed by every page request. */
    private final Map<String, SelfReportIdentity> identities = new ConcurrentHashMap<>();

    public DataEaseDashboardService(
            DataEaseClient client,
            DataEaseCanvasBuilder builder,
            KnowledgeBaseAccessService access,
            ObjectMapper json) {
        this(client, builder, access, json, null);
    }

    public DataEaseDashboardService(
            DataEaseClient client,
            DataEaseCanvasBuilder builder,
            KnowledgeBaseAccessService access,
            ObjectMapper json,
            SelfReportClient selfReport) {
        this(
                client,
                builder,
                access,
                json,
                selfReport,
                new DataEaseSessionStore.InMemory(),
                new DataEaseRevisionStore.InMemory());
    }

    @org.springframework.beans.factory.annotation.Autowired
    public DataEaseDashboardService(
            DataEaseClient client,
            DataEaseCanvasBuilder builder,
            KnowledgeBaseAccessService access,
            ObjectMapper json,
            SelfReportClient selfReport,
            DataEaseSessionStore sessions,
            DataEaseRevisionStore revisions) {
        this.sessions = sessions;
        this.revisions = revisions;
        this.client = client;
        this.builder = builder;
        this.counted = new DataEaseCountedFields(json, client);
        this.access = access;
        this.json = json;
        this.selfReport = selfReport;
        this.renderer = new DataEaseDashboardRenderer(json, java.time.Clock.systemDefaultZone());
    }

    private final DataEaseDashboardRenderer renderer;

    /** Reads charts and dataset fields in parallel; bounded so one page cannot flood DataEase. */
    private static final java.util.concurrent.ExecutorService DATAEASE_READS =
            java.util.concurrent.Executors.newFixedThreadPool(
                    6,
                    r -> {
                        Thread t = new Thread(r, "dataease-read");
                        t.setDaemon(true);
                        return t;
                    });

    private record Timed(Object value, java.time.Instant at) {}

    /** Short-lived answers of slow self-report reads that only inform the picking page. */
    private final Map<String, Timed> memos = new ConcurrentHashMap<>();

    @SuppressWarnings("unchecked")
    private <T> T memo(String key, java.time.Duration ttl, java.util.function.Supplier<T> load) {
        java.time.Instant now = java.time.Instant.now();
        Timed hit = memos.get(key);
        if (hit != null && hit.at().plus(ttl).isAfter(now)) return (T) hit.value();
        T value = load.get();
        memos.put(key, new Timed(value, now));
        return value;
    }

    /**
     * How long a dashboard definition read for the page is reused; saves and undo clear it, and the
     * page reads anew whenever people come back to it. Saving checks that it is still the latest.
     */
    private static final java.time.Duration DEFINITION_TTL = java.time.Duration.ofMinutes(30);

    /**
     * The page asks again right after a save, and for its outline and its layout at once when it
     * opens: one read answers both, if the page has not drawn it yet.
     */
    private static final java.time.Duration JUST_READ = java.time.Duration.ofSeconds(10);

    /**
     * @param dv the definition, or the read of it that is still running
     * @param at when that read started
     * @param ahead not drawn by the page yet: read after a save, or for something else
     */
    private record Definition(
            java.util.concurrent.CompletableFuture<JsonNode> dv,
            java.time.Instant at,
            boolean ahead) {
        Definition drawn() {
            return ahead ? new Definition(dv, at, false) : this;
        }

        boolean within(java.time.Duration age) {
            return at.plus(age).isAfter(java.time.Instant.now());
        }
    }

    /** Definitions by user and dashboard (findById takes DataEase seconds). */
    private final Map<String, Definition> definitions = new ConcurrentHashMap<>();

    /** Saves per dashboard: a read that was overtaken by a save is not kept. */
    private final Map<String, Long> saves = new ConcurrentHashMap<>();

    /**
     * The conversation's dashboard as its view page shows it: layout, text, date range and, when
     * {@code withData}, each chart's data. {@code from}/{@code to} replace the date component's
     * default when given. Without data each chart is marked pending for {@link #chartData}.
     */
    public Map<String, Object> render(
            String userId, String conversationId, String from, String to, boolean withData) {
        Session session = drawn(userId, conversationId);
        DataEaseDashboardRenderer.Range asked = range(from, to);
        // A page asks for the layout when it opens or comes back from the editor: show what is
        // there now, and let the charts that follow use the same definition.
        String key = userId + ":" + session.dashboardId();
        if (!withData)
            definitions.computeIfPresent(
                    key, (k, d) -> d.ahead() && d.within(JUST_READ) ? d.drawn() : null);
        JsonNode dv = definition(userId, session.dashboardId());
        definitions.computeIfPresent(key, (k, d) -> d.drawn());
        Map<String, Object> page =
                renderer.render(
                        dv,
                        asked,
                        request -> asUser(userId, () -> client.chartData(request)),
                        withData ? DATAEASE_READS : null);
        page.put("editUrl", session.editUrl());
        putSteps(page, userId, conversationId);
        // The list beside the page, from the same reading: both change at the same moment.
        if (!withData) {
            page.put("charts", contents(userId, session, dv).get("charts"));
            DataEaseLayout layout = DataEaseLayout.of(DataEasePage.of(json, dv));
            page.put("layout", layout == null ? null : layout.id());
        }
        return page;
    }

    public Map<String, Object> render(
            String userId, String conversationId, String from, String to) {
        return render(userId, conversationId, from, to, true);
    }

    /** One chart of the conversation's dashboard with its data, for pages that load charts one by one. */
    public Map<String, Object> chartData(
            String userId, String conversationId, String viewId, String from, String to) {
        Session session = drawn(userId, conversationId);
        DataEaseDashboardRenderer.Range asked = range(from, to);
        JsonNode dv = definition(userId, session.dashboardId());
        String question = dataOwner(userId) + "|" + renderer.key(dv, viewId, asked);
        outcomes.started(question);
        Map<String, Object> read = null;
        try {
            read =
                    renderer.chartData(
                            dv,
                            viewId,
                            asked,
                            request -> asUser(userId, () -> client.chartData(request)));
            return read;
        } finally {
            outcomes.ended(question, read);
        }
    }

    /**
     * How the page's last read of each chart ended; the assistant cannot see the page. A preview
     * notes it here as well: the finished dashboard goes on showing the numbers read for it.
     */
    private final DataEaseOutcomes outcomes =
            new DataEaseOutcomes(java.time.Clock.systemDefaultZone());

    DataEaseOutcomes outcomes() {
        return outcomes;
    }

    private void addOutcomes(String userId, JsonNode dv, Object charts) {
        if (!(charts instanceof List<?> all)) return;
        for (Object c : all) {
            @SuppressWarnings("unchecked")
            Map<String, Object> chart = (Map<String, Object>) c;
            try {
                String id = String.valueOf(chart.get("id"));
                String known = outcomes.of(dataOwner(userId) + "|" + renderer.key(dv, id, null));
                if (known != null) chart.put("数据", known);
            } catch (DatasetException e) {
                // A chart without a dataset has nothing to read.
            }
        }
    }

    /** The conversation's dashboard as it was stored last. */
    JsonNode dashboard(String userId, String conversationId) {
        return definition(userId, drawn(userId, conversationId).dashboardId());
    }

    /**
     * Numbers the stored indicator trends do not get from DataEase. One that stays out shifts all
     * comparisons after it to the wrong cell, without a word from DataEase.
     *
     * @param which ids of the charts to look at
     */
    List<String> incomplete(
            String userId, JsonNode dv, java.util.function.Predicate<String> which) {
        List<String> ids = new ArrayList<>();
        for (JsonNode view : dv.path("canvasViewInfo"))
            if (DataEaseIndicatorTrend.is(view) && which.test(view.path("id").asText()))
                ids.add(view.path("id").asText());
        List<String> out = new ArrayList<>();
        for (Map<String, Object> read :
                each(
                        userId,
                        ids,
                        id ->
                                renderer.chartData(
                                        dv,
                                        id,
                                        null,
                                        request ->
                                                asUser(userId, () -> client.chartData(request)))))
            if (read.get(DataEaseDashboardRenderer.MISSING) instanceof List<?> missing)
                out.add("「" + read.get("title") + "」的" + String.join("、", texts(missing)));
        return out;
    }

    private static List<String> texts(List<?> all) {
        return all.stream().map(String::valueOf).toList();
    }

    private Session drawn(String userId, String conversationId) {
        Session session = owned(userId, conversationId);
        if (session == null) throw new DatasetException("本对话还没有选择 DataEase 数据集", 404);
        if (session.dashboardId() == null) throw new DatasetException("这个对话还没有生成仪表盘", 404);
        return session;
    }

    static DataEaseDashboardRenderer.Range range(String from, String to) {
        if (from == null || from.isBlank() || to == null || to.isBlank()) return null;
        DataEaseDashboardRenderer.Range range;
        try {
            range =
                    new DataEaseDashboardRenderer.Range(
                            java.time.LocalDate.parse(from), java.time.LocalDate.parse(to));
        } catch (java.time.format.DateTimeParseException e) {
            throw new DatasetException("日期须是 yyyy-MM-dd", 400);
        }
        if (range.from().isAfter(range.to())) throw new DatasetException("开始日期不能晚于结束日期", 400);
        return range;
    }

    private JsonNode definition(String userId, String dashboardId) {
        JsonNode known = known(userId, dashboardId);
        return known != null ? known : read(userId, dashboardId);
    }

    /** What was read of a dashboard in the last minutes; null when nothing was. */
    private JsonNode known(String userId, String dashboardId) {
        String key = userId + ":" + dashboardId;
        Definition cached = definitions.get(key);
        if (cached == null || !cached.within(DEFINITION_TTL)) return null;
        try {
            return cached.dv().join();
        } catch (java.util.concurrent.CompletionException e) {
            definitions.remove(key, cached);
            return null;
        }
    }

    /** Reads a dashboard as it is now and keeps it for what follows. */
    private JsonNode read(String userId, String dashboardId) {
        if (userId == null) return findOrGone(dashboardId);
        String key = userId + ":" + dashboardId;
        Long save = saves.get(dashboardId);
        var reading = new java.util.concurrent.CompletableFuture<JsonNode>();
        Definition mine = new Definition(reading, java.time.Instant.now(), true);
        definitions.values().removeIf(d -> !d.within(DEFINITION_TTL));
        definitions.put(key, mine);
        try {
            JsonNode dv = asUser(userId, () -> findOrGone(dashboardId));
            if (!java.util.Objects.equals(save, saves.get(dashboardId)))
                definitions.computeIfPresent(key, (k, d) -> d.dv() == reading ? null : d);
            reading.complete(dv);
            return dv;
        } catch (RuntimeException e) {
            definitions.computeIfPresent(key, (k, d) -> d.dv() == reading ? null : d);
            reading.completeExceptionally(e);
            throw e;
        }
    }

    /** Starts reading a dashboard that was just saved: the page is about to ask for it. */
    private void readAhead(String userId, String dashboardId) {
        definitions.put(
                userId + ":" + dashboardId,
                new Definition(
                        java.util.concurrent.CompletableFuture.supplyAsync(
                                () -> asUser(userId, () -> findOrGone(dashboardId)),
                                DATAEASE_READS),
                        java.time.Instant.now(),
                        true));
    }

    static final String GONE = "这个仪表盘已在自助报表中删除，可以按大纲重新生成一张";

    /** Reads a dashboard; one deleted in self-report becomes a plain 410 instead of a 502. */
    private JsonNode findOrGone(String id) {
        try {
            return client.findDashboard(id);
        } catch (DatasetException e) {
            String msg = String.valueOf(e.getMessage());
            if (msg.contains("资源不存在") || msg.contains("已经被删除"))
                throw new DatasetException(GONE, 410, e);
            throw e;
        }
    }

    /** Null when the dashboard was deleted in self-report, so it can be made again. */
    private JsonNode findIfPresent(String id) {
        try {
            return findOrGone(id);
        } catch (DatasetException e) {
            if (e.status() == 410) return null;
            throw e;
        }
    }

    /** Stores the session and drops any cached definition of its dashboard, which just changed. */
    private void store(String userId, Session session) {
        sessions.put(userId, session);
        if (session.dashboardId() != null) {
            saves.merge(session.dashboardId(), 1L, Long::sum);
            definitions.keySet().removeIf(k -> k.endsWith(":" + session.dashboardId()));
        }
    }

    /**
     * Records the self-report login a page request arrived with, so the assistant's tool calls in
     * the following turns act as that self-report user. A request without one keeps the last.
     */
    public void remember(String userId, SelfReportIdentity identity) {
        if (userId != null && identity != null && identity.present())
            identities.put(userId, identity);
    }

    public Map<String, Object> status(String userId) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("enabled", client.properties().isEnabled());
        out.put("selfReport", client.properties().selfReport());
        if (client.properties().selfReport()) {
            try {
                SelfReportClient.User user = selfReportUser(userId);
                out.put("allowed", true);
                out.put("user", user.name());
                out.put("projectId", user.orgId());
            } catch (DatasetException e) {
                out.put("allowed", false);
                out.put("reason", e.getMessage());
            }
        } else out.put("allowed", access.isAdmin(userId));
        out.put("editorRoot", client.properties().browserRoot());
        return out;
    }

    public List<DataEaseClient.Dataset> datasets(String userId) {
        requireAllowed(userId);
        return availableDatasets(userId);
    }

    /**
     * What a dataset offers, for the picker: field names by kind and how many dashboards in the
     * user's project already use it. Metadata only; no data is read.
     */
    public Map<String, Object> summary(String userId, String datasetId) {
        DatasetRef dataset = dataset(userId, datasetId);
        return asUser(
                userId,
                () -> {
                    JsonNode fields = client.chartFields(dataset.id());
                    Map<String, Object> out = new LinkedHashMap<>();
                    out.put("id", dataset.id());
                    out.put("name", dataset.name());
                    List<String> dims = new ArrayList<>();
                    List<String> dates = new ArrayList<>();
                    for (JsonNode f : fields.path("dimensionList")) {
                        dims.add(f.path("name").asText());
                        if (f.path("deType").asInt() == 1) dates.add(f.path("name").asText());
                    }
                    List<String> quotas = new ArrayList<>();
                    for (JsonNode f : fields.path("quotaList")) quotas.add(f.path("name").asText());
                    out.put("dimensions", dims);
                    out.put("measures", quotas);
                    out.put("dateFields", dates);
                    SelfReportIdentity identity = identities.get(userId);
                    Integer used = null;
                    if (selfReport != null && identity != null && identity.present()) {
                        try {
                            used =
                                    memo(
                                            "usage:" + userId + ":" + dataset.id(),
                                            java.time.Duration.ofMinutes(5),
                                            () ->
                                                    selfReport
                                                            .dashboardsUsing(identity, dataset.id())
                                                            .size());
                        } catch (DatasetException e) {
                            used = null;
                        }
                    }
                    out.put("dashboards", used);
                    return out;
                });
    }

    /**
     * A dataset the user may pick right now. Shown while picking only; binding re-checks the live
     * list, so a revoked dataset still fails there.
     */
    DatasetRef dataset(String userId, String datasetId) {
        SelfReportClient.User user = requireAllowed(userId);
        return memo(
                        "datasets:" + userId + ":" + (user == null ? "" : user.orgId()),
                        java.time.Duration.ofMinutes(2),
                        () -> availableDatasets(userId))
                .stream()
                .filter(d -> d.id().equals(datasetId))
                .findFirst()
                .map(d -> new DatasetRef(d.id(), d.name()))
                .orElseThrow(() -> new DatasetException("DataEase 中没有这个数据集", 404));
    }

    /** Self-report mode lists what the self-report project lets this user pick. */
    private List<DataEaseClient.Dataset> availableDatasets(String userId) {
        if (!client.properties().selfReport()) return client.datasets();
        return selfReport.datasets(identity(userId)).stream()
                .map(d -> new DataEaseClient.Dataset(d.id(), d.name(), ""))
                .toList();
    }

    public Session bind(String userId, String conversationId, String datasetId) {
        return bind(userId, conversationId, datasetId == null ? null : List.of(datasetId));
    }

    /**
     * Binds the conversation to one to three datasets. Before a dashboard exists the choice can
     * change; afterwards datasets can only be added, since charts already read the bound ones.
     */
    public Session bind(String userId, String conversationId, List<String> datasetIds) {
        return bind(userId, conversationId, datasetIds, null);
    }

    /**
     * directoryId: where the first save files the dashboard, one of {@link #directories}; kept
     * from before when null, and fixed once the dashboard exists.
     */
    public Session bind(
            String userId, String conversationId, List<String> datasetIds, String directoryId) {
        SelfReportClient.User user = requireAllowed(userId);
        if (conversationId == null || conversationId.isBlank() || datasetIds == null)
            throw new DatasetException("缺少会话或数据集", 400);
        List<String> ids =
                datasetIds.stream().filter(i -> i != null && !i.isBlank()).distinct().toList();
        if (ids.isEmpty()) throw new DatasetException("请至少选择一个数据集", 400);
        List<DataEaseClient.Dataset> available = availableDatasets(userId);
        List<DatasetRef> chosen = new ArrayList<>();
        for (String id : ids) {
            DataEaseClient.Dataset dataset =
                    available.stream()
                            .filter(d -> d.id().equals(id))
                            .findFirst()
                            .orElseThrow(() -> new DatasetException("DataEase 中没有这个数据集", 404));
            chosen.add(new DatasetRef(dataset.id(), dataset.name()));
        }
        String key = key(userId, conversationId);
        Session previous = sessions.get(userId, conversationId);
        if (previous != null) sameProject(user, previous);
        String dirId = previous == null ? null : previous.directoryId();
        String dirName = previous == null ? null : previous.directoryName();
        boolean filed = previous != null && previous.dashboardId() != null;
        if (user != null && directoryId != null && !directoryId.isBlank() && !filed) {
            SelfReportClient.Directory dir = directory(userId, user, directoryId);
            dirId = dir.id();
            dirName = dir.path();
        }
        String org =
                previous != null && previous.orgId() != null
                        ? previous.orgId()
                        : user == null ? null : user.orgId();
        if (previous != null && previous.dashboardId() != null) {
            for (DatasetRef old : previous.datasets())
                if (!ids.contains(old.id()))
                    throw new DatasetException(
                            "仪表盘已用到数据集「" + old.name() + "」，只能追加数据集；换数据集请新建对话", 400);
        }
        Session session =
                previous == null
                        ? new Session(
                                conversationId,
                                List.copyOf(chosen),
                                null,
                                null,
                                null,
                                org,
                                dirId,
                                dirName)
                        : new Session(
                                conversationId,
                                List.copyOf(chosen),
                                previous.dashboardId(),
                                previous.dashboardName(),
                                previous.editUrl(),
                                org,
                                dirId,
                                dirName);
        store(userId, session);
        return session;
    }

    private SelfReportClient.Directory directory(
            String userId, SelfReportClient.User user, String directoryId) {
        return projectDirectories(userId, user).stream()
                .filter(d -> d.id().equals(directoryId))
                .findFirst()
                .orElseThrow(() -> new DatasetException("当前项目里没有这个目录，请重新选择", 400));
    }

    /** Where the dashboard will be filed; without effect once it exists. */
    void file(String userId, String conversationId, String directoryId) {
        SelfReportClient.User user = requireAllowed(userId);
        Session session = bound(userId, conversationId);
        if (user == null || directoryId == null || directoryId.isBlank()) return;
        if (session.dashboardId() != null) return;
        SelfReportClient.Directory dir = directory(userId, user, directoryId);
        store(
                userId,
                new Session(
                        conversationId,
                        session.datasets(),
                        null,
                        null,
                        null,
                        session.orgId(),
                        dir.id(),
                        dir.path()));
    }

    /** The name a dashboard would get: the one asked for, or that with a number when it is taken. */
    public Map<String, Object> naming(String userId, String conversationId, String name) {
        Session session = bound(userId, conversationId);
        String wanted = name == null ? "" : name.trim();
        if (wanted.isEmpty()) throw new DatasetException("请填写仪表盘名称", 400);
        requireShort(wanted);
        // A dashboard that was stored but not published is written again under its own id.
        String saved =
                asUser(userId, () -> uniqueName(wanted, folder(null), session.dashboardId()));
        return Map.of("name", wanted, "savedAs", saved);
    }

    // ---- how far a dashboard being made has come ----

    static final String SAVING = "save";
    static final String PUBLISHING = "publish";
    static final String CHECKING = "check";

    private final Map<String, String> making = new java.util.concurrent.ConcurrentHashMap<>();

    void making(String userId, String conversationId, String stage) {
        if (stage == null) making.remove(key(userId, conversationId));
        else making.put(key(userId, conversationId), stage);
    }

    /** The step a dashboard is at while it is made; null when none is being made. */
    String making(String userId, String conversationId) {
        return making.get(key(userId, conversationId));
    }

    /**
     * The charts on this conversation's dashboard with their settings, so people can pick one to
     * change; plus how many earlier versions can be restored.
     */
    public Map<String, Object> charts(String userId, String conversationId) {
        Session session = owned(userId, conversationId);
        if (session == null) throw new DatasetException("本对话还没有选择 DataEase 数据集", 404);
        return asUser(
                userId,
                () -> {
                    Map<String, Object> out = new LinkedHashMap<>();
                    out.put(
                            "charts",
                            currentDashboard(
                                            userId,
                                            session,
                                            () -> definition(userId, session.dashboardId()))
                                    .getOrDefault("charts", List.of()));
                    putSteps(out, userId, conversationId);
                    return out;
                });
    }

    /** The user's dashboard conversations, newest first, for the history list. */
    public List<Map<String, Object>> conversations(String userId) {
        SelfReportClient.User user = requireAllowed(userId);
        List<Map<String, Object>> out = new ArrayList<>();
        for (DataEaseSessionStore.Entry e : sessions.list(userId, 100)) {
            Map<String, Object> row = new LinkedHashMap<>();
            Session s = e.session();
            // Only the current project's: the others' datasets and dashboards are not reachable.
            if (user != null && !user.orgId().equals(s.orgId())) continue;
            row.put("conversationId", s.conversationId());
            row.put("datasets", s.datasets());
            row.put("dashboardId", s.dashboardId());
            row.put("dashboardName", s.dashboardName());
            row.put("editUrl", s.editUrl());
            row.put("directoryName", s.directoryName());
            row.put("updatedAt", e.updatedAt().toEpochMilli());
            out.add(row);
        }
        return out;
    }

    /**
     * Deletes the conversation's dashboard, in self-report too, and then takes the conversation
     * off the user's list. When self-report refuses, the conversation stays so it can be tried
     * again; a dashboard already deleted there only leaves the list. Waits for a running save, so
     * that save cannot put it back.
     */
    public void delete(String userId, String conversationId) {
        String key = key(userId, conversationId);
        synchronized (locks.computeIfAbsent(key, k -> new Object())) {
            Session session = owned(userId, conversationId);
            if (session == null) return;
            String id = session.dashboardId();
            if (id != null) {
                asUser(
                        userId,
                        () -> {
                            if (findIfPresent(id) != null) deleteDashboard(userId, id);
                            return null;
                        });
                definitions.keySet().removeIf(k -> k.endsWith(":" + id));
            }
            sessions.delete(userId, conversationId);
            revisions.delete(userId, conversationId);
        }
    }

    private void deleteDashboard(String userId, String id) {
        if (!client.properties().selfReport()) {
            client.deleteDashboard(id);
            return;
        }
        SelfReportIdentity identity = identities.get(userId);
        // People may have taken this user's permission away in self-report meanwhile.
        selfReport.requireManage(identity, id);
        selfReport.deleteDashboard(identity, id);
    }

    public Session session(String userId, String conversationId) {
        return owned(userId, conversationId);
    }

    // ---- assistant tools ----

    /**
     * Fields with what DataEase's 100-row preview shows, and how people already chart this
     * dataset unless usage hints are turned off. Sample and usage are best effort: when either
     * fails the fields still come back.
     */
    /** A dataset's fields and preview rows; the preview is null when it could not be read. */
    record Sampled(JsonNode fields, JsonNode preview) {}

    /**
     * @param read answers from what the dataset check already holds, so that the assistant does
     *     not wait for the same reads twice
     */
    Map<String, Object> fields(
            RuntimeContext context,
            java.util.function.BiFunction<String, DatasetRef, Sampled> read) {
        Session session = turn(context);
        String userId = context.getUserId();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("样本说明", "样例与样本统计来自各数据集预览的前 100 行，只反映取值格式，不代表全量分布");
        out.put(
                "数据集",
                eachDataset(userId, session, ref -> datasetFacts(userId, session, ref, read)));
        return out;
    }

    private Map<String, Object> datasetFacts(
            String userId,
            Session session,
            DatasetRef ref,
            java.util.function.BiFunction<String, DatasetRef, Sampled> read) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("dataset", ref.name());
        Sampled known = read.apply(userId, ref);
        if (known.preview() == null) d.put("样本", "预览失败，只有字段定义");
        d.put("字段", DataEaseDatasetProfiler.fields(known.fields(), known.preview()));
        int usageDashboards = client.properties().getUsageDashboards();
        if (usageDashboards > 0) d.put("已有图表用法", usage(userId, session, ref.id(), usageDashboards));
        return d;
    }

    /**
     * Reads something from every dataset of the conversation at once, in the chosen order: each
     * read is a slow DataEase call, and a page may use any number of datasets.
     */
    private <T> List<T> eachDataset(
            String userId, Session session, java.util.function.Function<DatasetRef, T> read) {
        return each(userId, session.datasets(), read);
    }

    /** Reads something for each of these at once, answers in the same order. */
    <A, T> List<T> each(String userId, List<A> all, java.util.function.Function<A, T> read) {
        List<java.util.concurrent.CompletableFuture<T>> reads =
                all.stream()
                        .map(
                                one ->
                                        java.util.concurrent.CompletableFuture.supplyAsync(
                                                () -> asUser(userId, () -> read.apply(one)),
                                                DATAEASE_READS))
                        .toList();
        try {
            return reads.stream().map(java.util.concurrent.CompletableFuture::join).toList();
        } catch (java.util.concurrent.CompletionException e) {
            if (e.getCause() instanceof DatasetException cause) throw cause;
            throw e;
        }
    }

    private Object usage(String userId, Session session, String datasetId, int limit) {
        SelfReportIdentity identity = identities.get(userId);
        if (selfReport == null || identity == null || !identity.present()) return List.of();
        try {
            List<Map<String, Object>> charts = new ArrayList<>();
            int read = 0;
            for (SelfReportClient.DashboardRef ref :
                    selfReport.dashboardsUsing(identity, datasetId)) {
                if (read == limit) break;
                if (ref.id().equals(session.dashboardId())) continue;
                JsonNode dv =
                        ref.published()
                                ? client.findPublished(ref.id())
                                : client.findDashboard(ref.id());
                DataEaseDatasetProfiler.usage(dv, datasetId, charts);
                read++;
            }
            return charts;
        } catch (DatasetException e) {
            return "读取已有仪表盘失败：" + e.getMessage();
        }
    }

    public Map<String, Object> current(RuntimeContext context) {
        Session session = turn(context);
        String userId = context.getUserId();
        return forAssistant(
                currentDashboard(userId, session, () -> read(userId, session.dashboardId())));
    }

    /**
     * @param dashboard reads the definition; it fails with 410 when the dashboard is gone
     */
    private Map<String, Object> currentDashboard(
            String userId, Session session, java.util.function.Supplier<JsonNode> dashboard) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("datasets", session.datasets().stream().map(DatasetRef::name).toList());
        if (session.dashboardId() == null) {
            out.put("dashboard", null);
            return out;
        }
        JsonNode dv;
        try {
            dv = dashboard.get();
        } catch (DatasetException e) {
            if (e.status() != 410) throw e;
            out.put("dashboard", null);
            out.put("note", "这个仪表盘已被用户在自助报表中删除，请让用户在页面上重新生成");
            return out;
        }
        out.put("dashboard", dv.path("name").asText(session.dashboardName()));
        out.putAll(contents(userId, session, dv));
        addOutcomes(userId, dv, out.get("charts"));
        return out;
    }

    /** The assistant learns which fields a chart is filtered by, but not the people chosen. */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> forAssistant(Map<String, Object> dashboard) {
        for (Map<String, Object> chart :
                (List<Map<String, Object>>) dashboard.getOrDefault("charts", List.of())) {
            chart.computeIfPresent(
                    "filter", (k, own) -> DataEaseFilterRules.hidden((List<Filter>) own));
            chart.remove(SORTED);
            chart.remove(READING);
            chart.remove(TREND);
            chart.remove(PAINT);
        }
        return dashboard;
    }

    /** Reads a dataset's chart fields; the outline keeps them for a while. */
    interface Fields {
        JsonNode of(String userId, DatasetRef dataset);
    }

    private volatile Fields known = this::readFields;

    private JsonNode readFields(String userId, DatasetRef dataset) {
        return client.chartFields(dataset.id());
    }

    void fieldsFrom(Fields source) {
        known = source;
    }

    /** A field of one of the conversation's datasets by id, read when the first one is asked for. */
    private java.util.function.Function<String, JsonNode> fieldsById(
            String userId, Session session, String datasetId) {
        Map<String, JsonNode> byId = new java.util.HashMap<>();
        return id -> {
            if (byId.isEmpty())
                for (DatasetRef d : session.datasets())
                    if (d.id().equals(datasetId)) {
                        JsonNode all = known.of(userId, d);
                        for (String list : List.of("dimensionList", "quotaList"))
                            for (JsonNode f : all.path(list)) byId.put(f.path("id").asText(), f);
                    }
            return byId.get(id);
        };
    }

    private Map<String, Object> contents(String userId, Session session, JsonNode dv) {
        Map<String, Object> out = new LinkedHashMap<>();
        DataEasePage page = DataEasePage.of(json, dv);
        Map<String, String> names = new java.util.HashMap<>();
        for (DatasetRef d : session.datasets()) names.put(d.id(), d.name());
        List<Map<String, Object>> charts = new ArrayList<>();
        List<Map<String, Object>> parts = new ArrayList<>();
        JsonNode style = canvasStyle(dv);
        for (DataEasePage.Placed p : page.placed().values()) {
            ObjectNode c = p.component();
            if (page.isChart(c)) {
                Map<String, Object> facts =
                        chartFacts(page, p, names, id -> fieldsById(userId, session, id));
                colors(facts, DataEasePaint.read(page.views().path(c.path("id").asText()), style));
                charts.add(facts);
            } else parts.add(partFacts(page, p));
        }
        out.put("charts", charts);
        out.put("pageParts", parts);
        DataEaseTheme theme = DataEaseTheme.of(style);
        DataEaseLayout layout = DataEaseLayout.of(page);
        out.put("theme", theme == null ? "自定义" : theme.label());
        out.put("palette", DataEaseLook.near(style).palette().label());
        out.put("layout", layout == null ? "自定义" : layout.label());
        return out;
    }

    /** A chart's own colours, for the rules and in words the assistant can write as well. */
    private static void colors(Map<String, Object> facts, DataEaseDashboardSpec.Paint own) {
        if (own == null) return;
        facts.put(PAINT, own);
        if (own.color() != null) facts.put("color", DataEasePaint.name(own.color()));
        if (own.parts().isEmpty()) return;
        Map<String, String> parts = new LinkedHashMap<>();
        own.parts().forEach((name, ink) -> parts.put(name, DataEasePaint.name(ink)));
        facts.put("colorOf", parts);
    }

    private JsonNode canvasStyle(JsonNode dv) {
        try {
            return json.readTree(dv.path("canvasStyleData").asText("{}"));
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            return json.createObjectNode();
        }
    }

    /**
     * What {@link #current} says, for the start of a turn; without charts when it is gone. It may be
     * what the page shows, a few minutes old: a save over a newer version is refused and repeated.
     */
    Map<String, Object> facts(String userId, Session session) {
        return forAssistant(
                currentDashboard(userId, session, () -> definition(userId, session.dashboardId())));
    }

    /** One chart in the words of the spec, so a change can be written against what is there. */
    private static Map<String, Object> chartFacts(
            DataEasePage page,
            DataEasePage.Placed placed,
            Map<String, String> datasetNames,
            java.util.function.Function<String, java.util.function.Function<String, JsonNode>>
                    fields) {
        ObjectNode c = placed.component();
        String id = c.path("id").asText();
        JsonNode view = page.views().path(id);
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", id);
        item.put("type", view.path("type").asText(c.path("innerType").asText()));
        item.put("title", page.title(c));
        String dataset = view.path("tableId").asText();
        item.put("dataset", datasetNames.getOrDefault(dataset, "本对话没有选的数据集"));
        item.put("datasetId", dataset);
        List<String> dimensions = new ArrayList<>();
        for (JsonNode f : view.path("xAxis")) {
            dimensions.add(f.path("name").asText());
            if (f.path("deType").asInt() == 1 && f.hasNonNull("dateStyle"))
                item.put(
                        "granularity",
                        DataEaseCanvasBuilder.granularityOf(f.path("dateStyle").asText()));
        }
        item.put("dimensions", dimensions);
        List<Map<String, Object>> measures = new ArrayList<>();
        for (JsonNode f : DataEaseDualAxis.measures(view)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("field", f.path("name").asText());
            m.put("agg", f.path("summary").asText());
            if (f.hasNonNull("chartShowName") && !f.path("chartShowName").asText().isBlank())
                m.put("label", f.path("chartShowName").asText());
            String compare = DataEaseCompare.of(f);
            if (compare != null) m.put("compare", compare);
            else if ("percent".equals(f.path("formatterCfg").path("type").asText()))
                m.put("percent", true);
            measures.add(m);
        }
        item.put("measures", measures);
        JsonNode series = DataEaseSeries.of(view);
        if (series != null) item.put("series", series.path("name").asText());
        for (String axis : List.of("xAxis", "yAxis"))
            for (JsonNode f : view.path(axis))
                if (DataEaseCanvasBuilder.sorted(f) && !item.containsKey(SORTED)) {
                    DataEaseDashboardSpec.Sort sort = sort(f);
                    if (sort.inSequence() && sort.values().isEmpty()) continue;
                    item.put("sort", Map.of("field", sort.field(), "order", sort.order()));
                    item.put(SORTED, sort);
                }
        if (DataEaseCanvasEditor.limited(view)) item.put("limit", view.path("resultCount").asInt());
        DataEaseDashboardSpec.Reading reading = DataEaseReading.read(view);
        DataEaseReading.describe(reading, item);
        item.put(READING, reading);
        DataEaseDashboardSpec.Trend trend = DataEaseIndicatorTrend.read(view);
        if (trend != null) {
            item.put("value", trend.value());
            item.put("compares", trend.compares());
            item.put(TREND, trend);
        }
        Boolean dated = page.dateFiltered(id);
        if (dated != null) item.put("dateFilter", dated);
        if (DataEaseChartFilter.filtered(view)) {
            DataEaseChartFilter.Stored own = DataEaseChartFilter.read(view, fields.apply(dataset));
            if (!own.filters().isEmpty()) item.put("filter", own.filters());
            if (own.other()) item.put("note", "有人在编辑器里给这张图设了平台读不懂的过滤条件，修改时原样保留；这张图的 filter 不能改");
        }
        if (placed.container() != null) item.put("container", placed.container());
        else {
            String section = page.section(c);
            if (section != null) item.put("section", section);
        }
        item.put(
                "position",
                Map.of(
                        "x", c.path("x").asInt(),
                        "y", c.path("y").asInt(),
                        "width", c.path("sizeX").asInt(),
                        "height", c.path("sizeY").asInt()));
        return item;
    }

    private static Map<String, Object> partFacts(DataEasePage page, DataEasePage.Placed placed) {
        ObjectNode c = placed.component();
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", c.path("id").asText());
        if (DataEasePage.isFilter(c)) {
            item.put("kind", "筛选");
            List<String> conditions = new ArrayList<>();
            for (JsonNode cond : c.path("propValue"))
                conditions.add(
                        cond.path("name").asText()
                                + ("7".equals(cond.path("displayType").asText())
                                        ? "，默认" + DataEaseDashboardDesigner.periodOf(cond)
                                        : "")
                                + "，关联 "
                                + cond.path("checkedFields").size()
                                + " 个图表");
            item.put("text", String.join("；", conditions));
        } else {
            item.put(
                    "kind",
                    DataEasePage.isTitleCard(c)
                            ? "标题"
                            : DataEasePage.isHeading(c)
                                    ? "区块标题"
                                    : DataEasePage.isText(c)
                                            ? "文字"
                                            : DataEasePage.isContainer(c) ? "组合或标签页" : "其他组件");
            item.put("text", page.title(c));
            String heading = DataEasePage.isTitleCard(c) ? DataEasePage.heading(c) : "";
            if (!heading.isEmpty()) {
                // In one line the assistant takes the line under the title for a part of it.
                String all = page.title(c);
                item.put("text", heading);
                if (all.startsWith(heading) && all.length() > heading.length())
                    item.put("subtitle", all.substring(heading.length()).trim());
                item.put("change", DataEaseCanvasEditor.TITLE_ONLY);
            }
        }
        return item;
    }

    /**
     * Changes only the charts and page parts the edit names. The rest of the stored dashboard,
     * manual changes included, is written back as it was read.
     *
     * @param chartId the only chart that may change, null for no such limit
     * @param datasetId the only dataset whose charts may change, null for no such limit
     */
    Edited edit(
            String userId,
            String conversationId,
            String chartId,
            String datasetId,
            DataEaseDashboardEdit edit) {
        return edit(
                userId,
                conversationId,
                chartId,
                datasetId,
                now -> new Checked(edit, List.of(), List.of(), false));
    }

    /**
     * What is on the page now, for checking a change against it.
     *
     * @param title the page's title; null when somebody gave the page and the dashboard different
     *     ones, so that neither may follow the charts
     * @param period what the page's date filter opens with, null without one
     */
    record Present(
            String title,
            List<Map<String, Object>> charts,
            DataEaseDashboardSpec.DateFilter period,
            String theme,
            String layout,
            String palette) {}

    /** The finished dashboard as the page shows it, to find out what could be changed next. */
    Present present(String userId, Session session) {
        return present(userId, session, definition(userId, session.dashboardId()));
    }

    /** The order kept with a field of the dashboard, in the platform's words. */
    private static DataEaseDashboardSpec.Sort sort(JsonNode field) {
        String name = field.path("name").asText();
        if (!DataEaseCanvasBuilder.CUSTOM.equals(field.path("sort").asText()))
            return new DataEaseDashboardSpec.Sort(name, field.path("sort").asText());
        List<String> values = new ArrayList<>();
        field.path("customSort").forEach(v -> values.add(v.asText()));
        return new DataEaseDashboardSpec.Sort(name, DataEaseDashboardSpec.Sort.SEQUENCE, values);
    }

    /** Key of a chart's order among its facts, with the values of a sequence. */
    static final String SORTED = "sorted";

    /** Key of a chart's reading aids among its facts, whole and as the rules know them. */
    static final String READING = "reading";

    /** The same for what the cells of an indicator trend show. */
    static final String TREND = "trend";

    /** The same for the colours a chart has for itself. */
    static final String PAINT = "paint";

    /**
     * @param notes what the check changed or people should know
     * @param refused what was asked for and left out, with the reason
     * @param slicesKnown the check knows how many slices a pie gets, so nobody need be warned
     */
    record Checked(
            DataEaseDashboardEdit edit,
            List<String> notes,
            List<String> refused,
            boolean slicesKnown) {}

    /**
     * The same, with the change still to be checked against the charts that are there: both see the
     * one definition that was read.
     */
    Edited edit(
            String userId,
            String conversationId,
            String chartId,
            String datasetId,
            java.util.function.Function<Present, Checked> check) {
        return asUser(
                userId,
                () ->
                        exclusively(
                                userId,
                                conversationId,
                                () -> editAs(userId, conversationId, chartId, datasetId, check)));
    }

    private Edited editAs(
            String userId,
            String conversationId,
            String chartId,
            String datasetId,
            java.util.function.Function<Present, Checked> check) {
        Session session = bound(userId, conversationId);
        String id = session.dashboardId();
        if (id == null) throw new DatasetException("还没有生成仪表盘：现在只能改大纲，用户点击“生成仪表盘”后才能改仪表盘", 400);
        JsonNode known = known(userId, id);
        if (known != null && !known.path("contentId").asText("").isBlank()) {
            JsonNode start = known.deepCopy();
            try {
                return editAs(
                        userId, conversationId, chartId, datasetId, check, session, id, start);
            } catch (DatasetException e) {
                // Changed in DataEase meanwhile, or refused for what may have changed: look again.
                if (e.status() != 409 && (e.status() / 100 != 4 || current(id, known))) throw e;
            }
        }
        return editAs(
                userId,
                conversationId,
                chartId,
                datasetId,
                check,
                session,
                id,
                read(userId, id).deepCopy());
    }

    /** Whether nobody saved the dashboard since this was read. */
    private boolean current(String id, JsonNode known) {
        ObjectNode check = selfReportRequest(id, known.path("name").asText(""), known);
        check.put("contentId", known.path("contentId").asText(""));
        try {
            client.checkCanvasChange(check);
            return true;
        } catch (DatasetException e) {
            return false;
        }
    }

    private Edited editAs(
            String userId,
            String conversationId,
            String chartId,
            String datasetId,
            java.util.function.Function<Present, Checked> check,
            Session session,
            String id,
            JsonNode existing) {
        Checked checked = check.apply(present(userId, session, existing));
        DataEaseCanvasEditor.Result result =
                applied(session, chartId, datasetId, id, existing, checked);
        counted.settle(result.canvas().canvasViewInfo(), existing.path("canvasViewInfo"));
        String name = existing.path("name").asText(session.dashboardName());
        if (result.title() != null && !result.title().equals(name)) {
            requireShort(result.title());
            name = uniqueName(result.title(), folder(existing), id);
        }
        replace(userId, session, id, name, existing, result.canvas(), summary(result));
        List<String> notes = new ArrayList<>(checked.notes());
        notes.addAll(result.notes());
        return new Edited(
                id,
                name,
                result.changed(),
                result.added(),
                result.removed(),
                notes,
                result.advice(),
                checked.refused());
    }

    private DataEaseCanvasEditor.Result applied(
            Session session,
            String chartId,
            String datasetId,
            String id,
            JsonNode existing,
            Checked checked) {
        DataEaseCanvasBuilder.encodeCalcFields(existing);
        DataEaseCanvasEditor editor =
                new DataEaseCanvasEditor(json, builder, session.datasets(), client::chartFields);
        if (checked.slicesKnown()) editor.slicesKnown();
        return editor.apply(checked.edit(), chartId, datasetId, id, existing);
    }

    /**
     * The page as a change is going to leave it, with the numbers of the charts that ask something
     * else from now on. Nothing is written: saving takes ten seconds and more, and people see what
     * they get while it is under way.
     */
    Map<String, Object> trial(
            String userId,
            String conversationId,
            String chartId,
            String datasetId,
            DataEaseDashboardRenderer.Range asked,
            java.util.function.Function<Present, Checked> check) {
        return asUser(
                userId,
                () -> {
                    Session session = drawn(userId, conversationId);
                    String id = session.dashboardId();
                    JsonNode now = definition(userId, id);
                    ObjectNode next = now.deepCopy();
                    Checked checked = check.apply(present(userId, session, next));
                    var canvas = applied(session, chartId, datasetId, id, next, checked).canvas();
                    next.put("componentData", canvas.componentData());
                    next.put("canvasStyleData", canvas.canvasStyleData());
                    next.set("canvasViewInfo", canvas.canvasViewInfo());
                    DataEaseCanvasBuilder.decodeCalcFields(next, now);
                    return tried(userId, session, now, next, asked);
                });
    }

    private Map<String, Object> tried(
            String userId,
            Session session,
            JsonNode now,
            JsonNode next,
            DataEaseDashboardRenderer.Range asked) {
        Map<String, Object> page = renderer.render(next, asked, null, null);
        page.put("editUrl", session.editUrl());
        page.put("charts", contents(userId, session, next).get("charts"));
        DataEaseLayout layout = DataEaseLayout.of(DataEasePage.of(json, next));
        page.put("layout", layout == null ? null : layout.id());
        List<Map<String, Object>> open = new ArrayList<>();
        for (Object b : (List<?>) page.get("blocks")) {
            if (!(b instanceof Map<?, ?> block) || !(block.get("chart") instanceof Map<?, ?> c))
                continue;
            @SuppressWarnings("unchecked")
            Map<String, Object> chart = (Map<String, Object>) c;
            String view = String.valueOf(chart.get("viewId"));
            boolean same =
                    now.path("canvasViewInfo").has(view)
                            && renderer.key(now, view, asked)
                                    .equals(renderer.key(next, view, asked));
            if (same) {
                // The page has the numbers; only how they are written may be new.
                chart.put("same", true);
                chart.put(
                        "formats",
                        DataEaseDashboardRenderer.formats(next.path("canvasViewInfo").path(view)));
            } else open.add(chart);
        }
        each(
                userId,
                open,
                chart -> {
                    chart.remove("pending");
                    chart.putAll(
                            renderer.chartData(
                                    next,
                                    String.valueOf(chart.get("viewId")),
                                    asked,
                                    request -> asUser(userId, () -> client.chartData(request))));
                    return chart;
                });
        return page;
    }

    @SuppressWarnings("unchecked")
    private Present present(String userId, Session session, JsonNode dashboard) {
        List<ObjectNode> dates = DataEasePage.of(json, dashboard).dateConditions();
        Map<String, Object> now = contents(userId, session, dashboard);
        return new Present(
                DataEasePage.of(json, dashboard).title(dashboard.path("name").asText()),
                (List<Map<String, Object>>) now.get("charts"),
                dates.isEmpty() ? null : DataEaseDashboardDesigner.filterOf(dates.get(0)),
                String.valueOf(now.get("theme")),
                String.valueOf(now.get("layout")),
                String.valueOf(now.get("palette")));
    }

    static void requireShort(String name) {
        if (name.length() > 60) throw new DatasetException("仪表盘名称不能超过 60 个字", 400);
    }

    private long folder(JsonNode existing) {
        long configured = client.properties().getFolderId();
        return existing == null ? configured : existing.path("pid").asLong(configured);
    }

    /**
     * Makes the conversation's dashboard. A conversation has one dashboard: when it is there
     * already, that one is returned and nothing is written.
     *
     * @param finish an earlier attempt stored the dashboard but did not get to publishing it, so
     *     what it left behind is written again instead of being taken for finished
     */
    Saved create(String userId, String conversationId, DataEaseDashboardSpec spec, boolean finish) {
        return asUser(
                userId,
                () ->
                        exclusively(
                                userId,
                                conversationId,
                                () -> createAs(userId, conversationId, spec, finish)));
    }

    private Saved createAs(
            String userId, String conversationId, DataEaseDashboardSpec spec, boolean finish) {
        String key = key(userId, conversationId);
        Session session = bound(userId, conversationId);
        String id = session.dashboardId();
        JsonNode existing = id == null ? null : findIfPresent(id);
        if (existing != null && !finish)
            return new Saved(id, session.dashboardName(), editUrl(id), List.of());
        if (existing == null && id != null) {
            // Deleted in self-report: start a new dashboard; old undo steps belong to it.
            id = null;
            revisions.delete(userId, conversationId);
        }
        requireShort(spec.title());
        List<DataEaseCanvasBuilder.Source> sources =
                eachDataset(
                        userId,
                        session,
                        ref ->
                                new DataEaseCanvasBuilder.Source(
                                        ref.id(), ref.name(), client.chartFields(ref.id())));
        // Validate everything before anything is written, so a refused outline never leaves an
        // empty dashboard behind in DataEase.
        DataEaseCanvasBuilder.Canvas canvas = builder.build(spec, sources, id);
        counted.settle(canvas.canvasViewInfo(), json.createObjectNode());
        String name = uniqueName(spec.title().trim(), folder(existing), id);
        id = write(userId, key, session, id, name, existing, canvas).id();
        return new Saved(id, name, editUrl(id), canvas.chartIds());
    }

    /** Writes a new version and keeps the previous one for undo. */
    private void replace(
            String userId,
            Session session,
            String id,
            String name,
            JsonNode existing,
            DataEaseCanvasBuilder.Canvas canvas,
            String summary) {
        String conversationId = session.conversationId();
        boolean kept = existing.path("componentData").isTextual();
        if (kept) revisions.push(userId, conversationId, revision(existing, summary));
        try {
            String content =
                    write(userId, key(userId, conversationId), session, id, name, existing, canvas)
                            .contentId();
            if (kept) revisions.written(userId, conversationId, content);
        } catch (DatasetException e) {
            // Someone else saved meanwhile and nothing was written: there is nothing to undo.
            if (kept && e.status() == 409) revisions.pop(userId, conversationId);
            throw e;
        }
    }

    /** What a change did, in one line: said on the undo button. */
    private static String summary(DataEaseCanvasEditor.Result result) {
        List<String> all = new ArrayList<>(result.changed());
        result.added().forEach(t -> all.add("加了「" + t + "」"));
        result.removed().forEach(t -> all.add("删了「" + t + "」"));
        return all.isEmpty() ? null : String.join("；", all);
    }

    /** @param contentId what DataEase tells this version from later ones by */
    private record Written(String id, String contentId) {}

    /** Writes a finished canvas to DataEase and binds the conversation to it. */
    private Written write(
            String userId,
            String key,
            Session session,
            String id,
            String name,
            JsonNode existing,
            DataEaseCanvasBuilder.Canvas canvas) {
        if (client.properties().selfReport()) {
            Written saved = saveSelfReport(userId, key, session, id, name, existing, canvas);
            store(userId, session.withDashboard(saved.id(), name, editUrl(saved.id())));
            readAhead(userId, saved.id());
            return saved;
        }
        if (id == null) {
            ObjectNode empty = request(null, name);
            empty.put("canvasStyleData", "{}");
            empty.put("componentData", "[]");
            empty.set("canvasViewInfo", json.createObjectNode());
            id = client.createDashboard(empty);
            // Bind at once: a failing update below is retried on this dashboard.
            store(userId, session.withDashboard(id, name, editUrl(id)));
            for (JsonNode view : canvas.canvasViewInfo())
                if (view.isObject()) ((ObjectNode) view).put("sceneId", id);
        }
        ObjectNode update = request(id, name);
        update.put("pid", folder(existing));
        if (existing != null) update.put("status", existing.path("status").asInt(0));
        update.put("canvasStyleData", canvas.canvasStyleData());
        update.put("componentData", canvas.componentData());
        update.set("canvasViewInfo", canvas.canvasViewInfo());
        client.updateDashboard(update);
        store(userId, session.withDashboard(id, name, editUrl(id)));
        return new Written(id, update.path("contentId").asText());
    }

    /** The page as findById returned it before a change. */
    private DataEaseRevisionStore.Revision revision(JsonNode existing, String summary) {
        return new DataEaseRevisionStore.Revision(
                existing.path("name").asText(),
                summary,
                existing.path("canvasStyleData").asText("{}"),
                existing.path("componentData").asText("[]"),
                existing.path("canvasViewInfo") instanceof ObjectNode views
                        ? views.deepCopy()
                        : json.createObjectNode());
    }

    /** How many earlier versions of this conversation's dashboard can be restored. */
    public int undoable(String userId, String conversationId) {
        return revisions.steps(userId, conversationId).count();
    }

    private void putSteps(Map<String, Object> page, String userId, String conversationId) {
        DataEaseRevisionStore.Steps steps = revisions.steps(userId, conversationId);
        page.put("undoable", steps.count());
        if (steps.last() != null) page.put("undoLabel", steps.last());
    }

    /**
     * Puts back the version before the last change, the same way a change is saved (self-report
     * update and publish, or a DataEase update), so people see the earlier page again.
     */
    public Session undo(String userId, String conversationId) {
        return undo(userId, conversationId, false);
    }

    /**
     * @param overwrite go back although somebody saved the page in its editor since; what they made
     *     becomes the version to go back to next
     */
    public Session undo(String userId, String conversationId, boolean overwrite) {
        owned(userId, conversationId);
        String key = key(userId, conversationId);
        return asUser(
                userId,
                () -> {
                    synchronized (locks.computeIfAbsent(key, k -> new Object())) {
                        Session session = sessions.get(userId, conversationId);
                        if (session == null || session.dashboardId() == null)
                            throw new DatasetException("这个对话还没有生成仪表盘", 400);
                        DataEaseRevisionStore.Revision snap =
                                revisions.peek(userId, conversationId);
                        if (snap == null) throw new DatasetException("没有可撤销的修改", 400);
                        String id = session.dashboardId();
                        JsonNode existing = findOrGone(id);
                        boolean touched =
                                snap.written() != null
                                        && !snap.written()
                                                .equals(existing.path("contentId").asText(""));
                        if (touched && !overwrite) throw new DataEaseTouchedException();
                        DataEaseRevisionStore.Revision byHand =
                                touched ? revision(existing, "撤销时去掉了手动改的内容") : null;
                        DataEaseCanvasBuilder.Canvas canvas =
                                new DataEaseCanvasBuilder.Canvas(
                                        snap.canvasStyleData(),
                                        snap.componentData(),
                                        snap.views(),
                                        List.of());
                        String name =
                                snap.name() == null || snap.name().isBlank()
                                        ? session.dashboardName()
                                        : snap.name();
                        String content =
                                write(userId, key, session, id, name, existing, canvas).contentId();
                        revisions.pop(userId, conversationId);
                        // Going back one step further starts from the page saved just now.
                        revisions.written(userId, conversationId, content);
                        if (touched) {
                            revisions.push(userId, conversationId, byHand);
                            revisions.written(userId, conversationId, content);
                        }
                        return session.withDashboard(id, name, editUrl(id));
                    }
                });
    }

    /**
     * Saves the way the self-report editor does (captured 2026-12-19): a new dashboard is one
     * saveCanvas carrying the self-report directory and permissions, which the customized backend
     * files into the self-report catalogue; later saves check for concurrent edits, update the
     * canvas without permission fields (so people's permission changes stay) and publish.
     */
    private Written saveSelfReport(
            String userId,
            String key,
            Session session,
            String id,
            String name,
            JsonNode existing,
            DataEaseCanvasBuilder.Canvas canvas) {
        DataEaseProperties props = client.properties();
        ObjectNode body = selfReportRequest(id, name, existing);
        body.put("canvasStyleData", canvas.canvasStyleData());
        body.put("componentData", canvas.componentData());
        body.set("canvasViewInfo", canvas.canvasViewInfo());
        SelfReportIdentity identity = identities.get(userId);
        if (id == null) {
            // The directory picked for this conversation; the configured one only serves
            // conversations started before directories were picked.
            String directory =
                    session.directoryId() != null && !session.directoryId().isBlank()
                            ? session.directoryId()
                            : props.getDirectoryId();
            if (directory == null || directory.isBlank())
                throw new DatasetException("还没有选择保存目录：请点“保存到自助报表”，在确认框里选好保存到自助报表的哪个目录", 400);
            // The signed-in self-report user owns the new dashboard; configured operators are
            // only for setups without a self-report login.
            List<String> operators =
                    identity != null && identity.present()
                            ? List.of(selfReport.currentUser(identity).id())
                            : props.getOperatorIds();
            if (operators.isEmpty())
                throw new DatasetException("未配置自助报表权限用户（dataagent.dataease.operator-ids）", 503);
            body.putArray("parentIds").add(directory);
            ArrayNode manage = body.putArray("manageOperators");
            ArrayNode view = body.putArray("viewOperators");
            operators.forEach(manage::add);
            operators.forEach(view::add);
            body.putArray("manageGroups");
            body.putArray("viewGroups");
            body.put("assets", "NO");
            body.put("ttl", 0);
            body.put("unit", "min");
            body.put("description", "");
            body.put("status", 0);
            id = onceMore(() -> client.createDashboard(body));
            // Bind at once: a failing publish below is retried as an update of this dashboard.
            store(userId, session.withDashboard(id, name, editUrl(id)));
        } else {
            // People may have taken this user's permission away in self-report meanwhile.
            if (identity != null && identity.present()) selfReport.requireManage(identity, id);
            ObjectNode check = selfReportRequest(id, name, existing);
            check.put("contentId", existing.path("contentId").asText(""));
            client.checkCanvasChange(check);
            body.set("canvasViewInfo", changed(existing, canvas.canvasViewInfo()));
            onceMore(
                    () -> {
                        client.updateDashboard(body);
                        return null;
                    });
        }
        // Every view is active, rich-text headings included, as the editor sends on publish.
        List<String> viewIds = new ArrayList<>();
        canvas.canvasViewInfo().fieldNames().forEachRemaining(viewIds::add);
        String saved = id;
        making.computeIfPresent(key, (k, stage) -> PUBLISHING);
        onceMore(
                () -> {
                    client.publishDashboard(saved, name, viewIds);
                    return null;
                });
        return new Written(saved, body.path("contentId").asText());
    }

    /**
     * The charts a save has to carry. DataEase stores them one by one, about a second each, and
     * leaves those that are not sent as they are; publishing takes all of them over.
     */
    private static ObjectNode changed(JsonNode existing, ObjectNode views) {
        ObjectNode out = views.objectNode();
        views.fields()
                .forEachRemaining(
                        v -> {
                            if (!v.getValue()
                                    .equals(existing.path("canvasViewInfo").path(v.getKey())))
                                out.set(v.getKey(), v.getValue());
                        });
        return out;
    }

    /** The self-report backend can lose a save to a database deadlock; trying again succeeds. */
    private static <T> T onceMore(java.util.function.Supplier<T> save) {
        try {
            return save.get();
        } catch (DatasetException e) {
            String message = String.valueOf(e.getMessage()).toLowerCase(java.util.Locale.ROOT);
            if (!message.contains("deadlock") && !message.contains("死锁")) throw e;
            return save.get();
        }
    }

    private ObjectNode selfReportRequest(String id, String name, JsonNode existing) {
        ObjectNode node = json.createObjectNode();
        node.put("id", id);
        node.put("name", name);
        node.put("type", "dashboard");
        node.put("mobileLayout", false);
        node.put("selfWatermarkStatus", true);
        node.putNull("watermarkInfo");
        node.putNull("optType");
        node.putNull("appData");
        node.put("dataState", "ready");
        node.put("subcategory", 0);
        node.put("weight", existing == null ? 9 : existing.path("weight").asInt(9));
        node.put("status", existing == null ? 0 : existing.path("status").asInt(1));
        node.put("checkVersion", client.properties().getCheckVersion());
        node.put("contentId", DataEaseCanvasBuilder.nextId());
        return node;
    }

    /** DataEase refuses to save a dashboard whose name repeats in its folder: add a number. */
    private String uniqueName(String name, long folder, String selfId) {
        for (int n = 1; n <= 50; n++) {
            String candidate = n == 1 ? name : name + "（" + n + "）";
            if (!client.dashboardNameTaken(candidate, folder, selfId)) return candidate;
        }
        throw new DatasetException("同名仪表盘过多，请换一个名称", 400);
    }

    private ObjectNode request(String id, String name) {
        ObjectNode node = json.createObjectNode();
        if (id != null) node.put("id", id);
        node.put("name", name);
        node.put("pid", client.properties().getFolderId());
        node.put("type", "dashboard");
        node.put("nodeType", "leaf");
        node.put("mobileLayout", false);
        node.put("selfWatermarkStatus", false);
        node.put("contentId", UUID.randomUUID().toString());
        return node;
    }

    String editUrl(String dashboardId) {
        return client.properties().browserRoot() + "/#/dashboard?resourceId=" + dashboardId;
    }

    Session turn(RuntimeContext context) {
        DataEaseTurn turn = context == null ? null : context.get(DataEaseTurn.class);
        if (turn == null) throw new DatasetException("请从 DataEase 仪表盘页面发起对话", 403);
        Session session = owned(context.getUserId(), turn.conversationId());
        if (session == null) throw new DatasetException("本对话还没有选择 DataEase 数据集", 400);
        return session;
    }

    /** Returns the self-report user in self-report mode, null in standard mode. */
    private SelfReportClient.User requireAllowed(String userId) {
        client.requireEnabled();
        if (userId == null) throw new DatasetException("未登录", 401);
        if (client.properties().selfReport()) return selfReportUser(userId);
        if (!access.isAdmin(userId)) throw new DatasetException("DataEase 仪表盘演示仅对平台管理员开放", 403);
        return null;
    }

    static final String OTHER_PROJECT = "这个仪表盘建在自助报表的另一个项目里，请先在自助报表切换到该项目，再刷新本页打开";

    /**
     * The conversation, when it belongs to the self-report project the user is in now. Datasets
     * and dashboards live in one project, so another project's conversation cannot be used.
     */
    private Session owned(String userId, String conversationId) {
        SelfReportClient.User user = requireAllowed(userId);
        Session session = sessions.get(userId, conversationId);
        if (session != null) sameProject(user, session);
        return session;
    }

    private static void sameProject(SelfReportClient.User user, Session session) {
        if (user != null && session.orgId() != null && !session.orgId().equals(user.orgId()))
            throw new DatasetException(OTHER_PROJECT, 409);
    }

    /** The current project's dashboard directories, read at most every five minutes. */
    private List<SelfReportClient.Directory> projectDirectories(
            String userId, SelfReportClient.User user) {
        return memo(
                "dirs:" + userId + ":" + user.orgId(),
                java.time.Duration.ofMinutes(5),
                () -> selfReport.directories(identity(userId)));
    }

    /**
     * Where new dashboards can be filed in the user's current project, and the one to preselect:
     * the directory last chosen in this project, else the configured one when it is here.
     */
    public Map<String, Object> directories(String userId) {
        SelfReportClient.User user = requireAllowed(userId);
        Map<String, Object> out = new LinkedHashMap<>();
        if (user == null) {
            out.put("required", false);
            out.put("directories", List.of());
            out.put("last", null);
            return out;
        }
        List<SelfReportClient.Directory> dirs = projectDirectories(userId, user);
        java.util.Set<String> ids = new java.util.HashSet<>();
        dirs.forEach(d -> ids.add(d.id()));
        String last = null;
        for (DataEaseSessionStore.Entry e : sessions.list(userId, 100)) {
            Session s = e.session();
            if (user.orgId().equals(s.orgId()) && ids.contains(s.directoryId())) {
                last = s.directoryId();
                break;
            }
        }
        if (last == null && ids.contains(client.properties().getDirectoryId()))
            last = client.properties().getDirectoryId();
        out.put("required", true);
        out.put("directories", dirs);
        out.put("last", last);
        return out;
    }

    /** The self-report user behind the platform user's latest self-report login. */
    private SelfReportClient.User selfReportUser(String userId) {
        return selfReport.currentUser(identity(userId));
    }

    private SelfReportIdentity identity(String userId) {
        SelfReportIdentity identity = userId == null ? null : identities.get(userId);
        if (identity == null || !identity.present())
            throw new SelfReportSignedOutException(SelfReportSignedOutException.MISSING);
        return identity;
    }

    /** The conversation with its datasets; one that has none cannot be worked on. */
    Session bound(String userId, String conversationId) {
        Session session = owned(userId, conversationId);
        if (session == null) throw new DatasetException("本对话还没有选择 DataEase 数据集", 404);
        return session;
    }

    /** One change at a time per conversation, whether it comes from the page or the assistant. */
    <T> T exclusively(String userId, String conversationId, java.util.function.Supplier<T> action) {
        synchronized (locks.computeIfAbsent(key(userId, conversationId), k -> new Object())) {
            return action.get();
        }
    }

    /** Whose rows a cached answer shows: the platform user together with the login in use. */
    String dataOwner(String userId) {
        SelfReportIdentity identity = identities.get(userId);
        return userId
                + "#"
                + (identity == null ? "" : Integer.toHexString(identity.biSession().hashCode()));
    }

    /** The dashboard as it is stored now; a deleted one is a 410. */
    JsonNode stored(String userId, String dashboardId) {
        return asUser(userId, () -> findOrGone(dashboardId));
    }

    /** DataEase calls use the DataEase token of the self-report login when there is one. */
    <T> T asUser(String userId, java.util.function.Supplier<T> action) {
        SelfReportIdentity identity = userId == null ? null : identities.get(userId);
        return client.as(identity == null ? null : identity.deToken(), action);
    }

    private static String key(String userId, String conversationId) {
        return userId + "|" + conversationId;
    }
}
