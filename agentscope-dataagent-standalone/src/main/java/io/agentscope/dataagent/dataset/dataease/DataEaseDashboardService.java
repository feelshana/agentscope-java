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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
     * @param removed what a rebuilt page no longer has, to be told to the user
     * @param advice design suggestions that did not block the save, for the assistant to act on
     */
    public record Saved(
            String dashboardId,
            String dashboardName,
            @JsonIgnore String editUrl,
            List<String> chartIds,
            List<String> removed,
            List<String> advice) {}

    /** What an edit did, item by item; everything not listed is exactly as before. */
    public record Edited(
            String dashboardId,
            String dashboardName,
            List<String> changed,
            List<String> added,
            List<String> removed,
            List<String> notes,
            List<String> advice) {}

    private final DataEaseClient client;
    private final DataEaseCanvasBuilder builder;
    private final KnowledgeBaseAccessService access;
    private final ObjectMapper json;
    private final DataEaseSessionStore sessions;
    private final Map<String, Object> locks = new ConcurrentHashMap<>();

    /** How many earlier versions each conversation can step back through. */
    private static final int UNDO_DEPTH = 10;

    /** Earlier versions of each conversation's dashboard, newest last. */
    private final Map<String, java.util.Deque<Snapshot>> history = new ConcurrentHashMap<>();

    /** A saved version of the page, as findById returned it before a change. */
    record Snapshot(String name, String canvasStyleData, String componentData, ObjectNode views) {}

    private final SelfReportClient selfReport;

    /** Latest self-report login per platform user, refreshed by every page request. */
    private final Map<String, SelfReportIdentity> identities = new ConcurrentHashMap<>();

    public DataEaseDashboardService(
            DataEaseClient client,
            DataEaseCanvasBuilder builder,
            KnowledgeBaseAccessService access,
            ObjectMapper json) {
        this(client, builder, access, json, null, new DataEaseSessionStore.InMemory());
    }

    public DataEaseDashboardService(
            DataEaseClient client,
            DataEaseCanvasBuilder builder,
            KnowledgeBaseAccessService access,
            ObjectMapper json,
            SelfReportClient selfReport) {
        this(client, builder, access, json, selfReport, new DataEaseSessionStore.InMemory());
    }

    @org.springframework.beans.factory.annotation.Autowired
    public DataEaseDashboardService(
            DataEaseClient client,
            DataEaseCanvasBuilder builder,
            KnowledgeBaseAccessService access,
            ObjectMapper json,
            SelfReportClient selfReport,
            DataEaseSessionStore sessions) {
        this.sessions = sessions;
        this.client = client;
        this.builder = builder;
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

    /** How long a dashboard definition read for the page is reused; saves and undo clear it. */
    private static final java.time.Duration DEFINITION_TTL = java.time.Duration.ofMinutes(2);

    private record Definition(JsonNode dv, java.time.Instant at) {}

    /** Definitions read for the page, per user and dashboard (findById is slow in DataEase). */
    private final Map<String, Definition> definitions = new ConcurrentHashMap<>();

    /**
     * The conversation's dashboard as its view page shows it: layout, text, date range and, when
     * {@code withData}, each chart's data. {@code from}/{@code to} replace the date component's
     * default when given. Without data each chart is marked pending for {@link #chartData}.
     */
    public Map<String, Object> render(
            String userId, String conversationId, String from, String to, boolean withData) {
        Session session = drawn(userId, conversationId);
        DataEaseDashboardRenderer.Range asked = range(from, to);
        JsonNode dv = definition(userId, session.dashboardId());
        Map<String, Object> page =
                renderer.render(
                        dv,
                        asked,
                        request -> asUser(userId, () -> client.chartData(request)),
                        withData ? DATAEASE_READS : null);
        page.put("editUrl", session.editUrl());
        page.put("undoable", undoable(userId, conversationId));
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
        return renderer.chartData(
                dv, viewId, asked, request -> asUser(userId, () -> client.chartData(request)));
    }

    private Session drawn(String userId, String conversationId) {
        Session session = owned(userId, conversationId);
        if (session == null) throw new DatasetException("本对话还没有选择 DataEase 数据集", 404);
        if (session.dashboardId() == null) throw new DatasetException("这个对话还没有生成仪表盘", 404);
        return session;
    }

    private static DataEaseDashboardRenderer.Range range(String from, String to) {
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
        String key = userId + ":" + dashboardId;
        Definition cached = definitions.get(key);
        java.time.Instant now = java.time.Instant.now();
        if (cached != null && cached.at().plus(DEFINITION_TTL).isAfter(now)) return cached.dv();
        JsonNode dv = asUser(userId, () -> findOrGone(dashboardId));
        definitions.put(key, new Definition(dv, now));
        return dv;
    }

    static final String GONE = "这个仪表盘已在自助报表中删除，在对话里再说一次需求即可重新生成";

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

    /** Null when the dashboard was deleted in self-report, so the next save creates a new one. */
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
        if (session.dashboardId() != null)
            definitions.keySet().removeIf(k -> k.endsWith(":" + session.dashboardId()));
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
        SelfReportClient.User user = requireAllowed(userId);
        // Shown while picking only; binding re-checks the live list, so a revoked dataset still
        // fails there.
        DataEaseClient.Dataset dataset =
                memo(
                                "datasets:" + userId + ":" + (user == null ? "" : user.orgId()),
                                java.time.Duration.ofMinutes(2),
                                () -> availableDatasets(userId))
                        .stream()
                        .filter(d -> d.id().equals(datasetId))
                        .findFirst()
                        .orElseThrow(() -> new DatasetException("DataEase 中没有这个数据集", 404));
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
            SelfReportClient.Directory dir =
                    projectDirectories(userId, user).stream()
                            .filter(d -> d.id().equals(directoryId))
                            .findFirst()
                            .orElseThrow(() -> new DatasetException("当前项目里没有这个目录，请重新选择", 400));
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

    /**
     * The charts on this conversation's dashboard (id, type, title), in page order, so people
     * can pick one to change; plus how many earlier versions can be restored.
     */
    public Map<String, Object> charts(String userId, String conversationId) {
        Session session = owned(userId, conversationId);
        if (session == null) throw new DatasetException("本对话还没有选择 DataEase 数据集", 404);
        return asUser(
                userId,
                () -> {
                    Map<String, Object> page = currentDashboard(session);
                    Map<String, Object> out = new LinkedHashMap<>();
                    List<Map<String, Object>> charts = new ArrayList<>();
                    Object listed = page.get("charts");
                    if (listed instanceof List<?> list)
                        for (Object o : list)
                            if (o instanceof Map<?, ?> m) {
                                Map<String, Object> c = new LinkedHashMap<>();
                                c.put("id", m.get("id"));
                                c.put("type", m.get("type"));
                                c.put("title", m.get("title"));
                                charts.add(c);
                            }
                    out.put("charts", charts);
                    out.put("undoable", undoable(userId, conversationId));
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
            history.remove(key);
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
    public Map<String, Object> fields(RuntimeContext context) {
        Session session = turn(context);
        String userId = context.getUserId();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("样本说明", "样例与样本统计来自各数据集预览的前 100 行，只反映取值格式，不代表全量分布");
        out.put("数据集", eachDataset(userId, session, ref -> datasetFacts(userId, session, ref)));
        return out;
    }

    private Map<String, Object> datasetFacts(String userId, Session session, DatasetRef ref) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("dataset", ref.name());
        JsonNode fields = client.chartFields(ref.id());
        JsonNode preview = null;
        try {
            preview = client.previewData(ref.id());
        } catch (DatasetException e) {
            d.put("样本", "预览失败，只有字段定义：" + e.getMessage());
        }
        d.put("字段", DataEaseDatasetProfiler.fields(fields, preview));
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
        List<java.util.concurrent.CompletableFuture<T>> reads =
                session.datasets().stream()
                        .map(
                                ref ->
                                        java.util.concurrent.CompletableFuture.supplyAsync(
                                                () -> asUser(userId, () -> read.apply(ref)),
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
        return asUser(context.getUserId(), () -> currentDashboard(session));
    }

    private Map<String, Object> currentDashboard(Session session) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("datasets", session.datasets().stream().map(DatasetRef::name).toList());
        if (session.dashboardId() == null) {
            out.put("dashboard", null);
            return out;
        }
        JsonNode dv = findIfPresent(session.dashboardId());
        if (dv == null) {
            out.put("dashboard", null);
            out.put("note", "上一版仪表盘已被用户在自助报表中删除，保存时会新建一个");
            return out;
        }
        out.put("dashboard", dv.path("name").asText(session.dashboardName()));
        DataEasePage page = DataEasePage.of(json, dv);
        Map<String, String> names = new java.util.HashMap<>();
        for (DatasetRef d : session.datasets()) names.put(d.id(), d.name());
        List<Map<String, Object>> charts = new ArrayList<>();
        List<Map<String, Object>> parts = new ArrayList<>();
        for (DataEasePage.Placed p : page.placed().values()) {
            ObjectNode c = p.component();
            if (page.isChart(c)) charts.add(chartFacts(page, p, names));
            else parts.add(partFacts(page, p));
        }
        out.put("charts", charts);
        out.put("pageParts", parts);
        return out;
    }

    /** One chart in the words of the spec, so a change can be written against what is there. */
    private static Map<String, Object> chartFacts(
            DataEasePage page, DataEasePage.Placed placed, Map<String, String> datasetNames) {
        ObjectNode c = placed.component();
        String id = c.path("id").asText();
        JsonNode view = page.views().path(id);
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", id);
        item.put("type", view.path("type").asText(c.path("innerType").asText()));
        item.put("title", page.title(c));
        String dataset = view.path("tableId").asText();
        item.put("dataset", datasetNames.getOrDefault(dataset, "本对话没有选的数据集"));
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
        for (JsonNode f : view.path("yAxis")) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("field", f.path("name").asText());
            m.put("agg", f.path("summary").asText());
            if (f.hasNonNull("chartShowName") && !f.path("chartShowName").asText().isBlank())
                m.put("label", f.path("chartShowName").asText());
            measures.add(m);
        }
        item.put("measures", measures);
        for (String axis : List.of("xAxis", "yAxis"))
            for (JsonNode f : view.path(axis))
                if (DataEaseCanvasBuilder.sorted(f))
                    item.putIfAbsent(
                            "sort",
                            Map.of(
                                    "field", f.path("name").asText(),
                                    "order", f.path("sort").asText()));
        if ("custom".equals(view.path("resultMode").asText()))
            item.put("limit", view.path("resultCount").asInt());
        Boolean dated = page.dateFiltered(id);
        if (dated != null) item.put("dateFilter", dated);
        if (!view.path("customFilter").isEmpty()) item.put("note", "人在编辑器里给这张图加了过滤条件，修改时原样保留");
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
        }
        return item;
    }

    public Saved save(RuntimeContext context, String specJson) {
        turn(context);
        return asUser(context.getUserId(), () -> saveAs(context, specJson));
    }

    /**
     * Changes only the charts and page parts the edit names. The rest of the stored dashboard,
     * manual changes included, is written back as it was read.
     */
    public Edited edit(RuntimeContext context, String editJson) {
        turn(context);
        return asUser(context.getUserId(), () -> editAs(context, editJson));
    }

    private Edited editAs(RuntimeContext context, String editJson) {
        DataEaseDashboardEdit edit =
                DataEaseSpecReader.read(json, editJson, DataEaseDashboardEdit.class);
        String userId = context.getUserId();
        String key = key(userId, turn(context).conversationId());
        synchronized (locks.computeIfAbsent(key, k -> new Object())) {
            Session session = turn(context);
            String id = session.dashboardId();
            JsonNode existing = id == null ? null : findIfPresent(id);
            if (existing == null)
                throw new DatasetException("本对话还没有仪表盘，请用 de_save_dashboard 生成", 400);
            DataEaseCanvasBuilder.encodeCalcFields(existing);
            DataEaseCanvasEditor.Result result =
                    new DataEaseCanvasEditor(json, builder, session.datasets(), client::chartFields)
                            .apply(edit, context.get(DataEaseTurn.class).chartId(), id, existing);
            String name = existing.path("name").asText(session.dashboardName());
            if (result.title() != null && !result.title().equals(name)) {
                requireShort(result.title());
                name = uniqueName(result.title(), folder(existing), id);
            }
            replace(userId, key, session, id, name, existing, result.canvas());
            return new Edited(
                    id,
                    name,
                    result.changed(),
                    result.added(),
                    result.removed(),
                    result.notes(),
                    result.advice());
        }
    }

    private static void requireShort(String name) {
        if (name.length() > 60) throw new DatasetException("仪表盘名称不能超过 60 个字", 400);
    }

    private long folder(JsonNode existing) {
        long configured = client.properties().getFolderId();
        return existing == null ? configured : existing.path("pid").asLong(configured);
    }

    /**
     * Laying an existing page out anew touches everything on it, so it must be asked for, and
     * every chart and text on the page must be kept or given up by name: one left out by mistake
     * is never lost silently.
     *
     * @return what the new page no longer has
     */
    private List<String> requireRebuild(
            DataEaseDashboardSpec spec, DataEaseTurn turn, JsonNode existing) {
        if (turn.chartId() != null)
            throw new DatasetException(
                    "用户选中了图表（id "
                            + turn.chartId()
                            + "），本轮只能用 de_edit_dashboard 改这一张；要整页重排，请让用户先取消选中",
                    400);
        if (!Boolean.TRUE.equals(spec.rebuild()))
            throw new DatasetException(
                    "已经有仪表盘了：修改请用 de_edit_dashboard，只写要改的图表，其余原样保留。"
                            + "只有用户明确要求整页重新生成、重新排版或重新分区时，才写 \"rebuild\":true 再保存",
                    400);
        DataEasePage page = DataEasePage.of(json, existing);
        Set<String> kept = new java.util.HashSet<>();
        if (spec.charts() != null)
            for (DataEaseDashboardSpec.Chart c : spec.charts())
                if (c != null && c.keep() != null) kept.add(c.keep().trim());
        List<String> drop = spec.drop() == null ? List.of() : spec.drop();
        List<String> lost = new ArrayList<>();
        List<String> open = new ArrayList<>();
        for (JsonNode c : page.components()) {
            String id = c.path("id").asText();
            if (kept.contains(id) && !DataEasePage.isContainer(c)) continue;
            boolean filter = DataEasePage.isFilter(c);
            // The title card, section headings and the date filter are written again.
            if (DataEasePage.isTitleCard(c) || DataEasePage.isHeading(c)) continue;
            if (filter && spec.dateFilter() != null) continue;
            String title = filter ? "日期筛选" : page.title(c);
            if (drop.contains("*") || drop.contains(id)) lost.add(title);
            else if (DataEasePage.isContainer(c))
                throw new DatasetException(
                        "页面上有组合或标签页「" + title + "」，整页重排会打乱里面的内容，本次没有保存；请让用户在自助报表里调整版面", 400);
            else open.add("「" + title + "」(" + id + ")");
        }
        if (!open.isEmpty())
            throw new DatasetException(
                    "整页重排时，现有内容都要说明去留，还没有说明的："
                            + String.join("、", open)
                            + "。保留的在 charts 里写 {\"keep\":\"id\"}，用户同意不要的写进 \"drop\":[\"id\"]，全部不要写"
                            + " \"drop\":[\"*\"]；日期筛选写 dateFilter 即为保留",
                    400);
        return lost;
    }

    private Saved saveAs(RuntimeContext context, String specJson) {
        DataEaseDashboardSpec spec =
                DataEaseSpecReader.read(json, specJson, DataEaseDashboardSpec.class);
        String key = key(context.getUserId(), turn(context).conversationId());
        synchronized (locks.computeIfAbsent(key, k -> new Object())) {
            Session session = turn(context);
            String id = session.dashboardId();
            JsonNode existing = id == null ? null : findIfPresent(id);
            if (existing == null && id != null) {
                // Deleted in self-report: start a new dashboard; old undo steps belong to it.
                id = null;
                history.remove(key);
            }
            List<String> lost =
                    existing == null
                            ? List.of()
                            : requireRebuild(spec, context.get(DataEaseTurn.class), existing);
            List<DataEaseCanvasBuilder.Source> sources =
                    eachDataset(
                            context.getUserId(),
                            session,
                            ref ->
                                    new DataEaseCanvasBuilder.Source(
                                            ref.id(), ref.name(), client.chartFields(ref.id())));
            JsonNode fields = DataEaseCanvasBuilder.mergedFields(json, sources);
            DataEaseCanvasBuilder.encodeCalcFields(existing);
            String requested =
                    spec.title() != null && !spec.title().isBlank()
                            ? spec.title().trim()
                            : existing != null
                                    ? existing.path("name").asText(session.dashboardName())
                                    : String.join(
                                                    "、",
                                                    session.datasets().stream()
                                                            .map(DatasetRef::name)
                                                            .toList())
                                            + " 仪表盘";
            requireShort(requested);
            // Validate the whole spec before anything is written, so a rejected spec never
            // leaves an empty dashboard behind in DataEase.
            DataEaseCanvasBuilder.Canvas canvas = builder.build(spec, sources, id, existing);
            String name = uniqueName(requested, folder(existing), id);
            id = replace(context.getUserId(), key, session, id, name, existing, canvas);
            return new Saved(
                    id,
                    name,
                    editUrl(id),
                    canvas.chartIds(),
                    lost,
                    DataEaseCanvasBuilder.advise(spec, fields));
        }
    }

    /** Writes a new version and keeps the previous one for undo. */
    private String replace(
            String userId,
            String key,
            Session session,
            String id,
            String name,
            JsonNode existing,
            DataEaseCanvasBuilder.Canvas canvas) {
        remember(key, existing);
        try {
            return write(userId, key, session, id, name, existing, canvas);
        } catch (DatasetException e) {
            // Someone else saved meanwhile and nothing was written: there is nothing to undo.
            if (e.status() == 409 && history.containsKey(key)) history.get(key).pollLast();
            throw e;
        }
    }

    /** Writes a finished canvas to DataEase and binds the conversation to it. */
    private String write(
            String userId,
            String key,
            Session session,
            String id,
            String name,
            JsonNode existing,
            DataEaseCanvasBuilder.Canvas canvas) {
        if (client.properties().selfReport()) {
            id = saveSelfReport(userId, key, session, id, name, existing, canvas);
            store(userId, session.withDashboard(id, name, editUrl(id)));
            return id;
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
        return id;
    }

    private void remember(String key, JsonNode existing) {
        if (existing == null || !existing.path("componentData").isTextual()) return;
        java.util.Deque<Snapshot> stack =
                history.computeIfAbsent(
                        key, k -> new java.util.concurrent.ConcurrentLinkedDeque<>());
        stack.addLast(
                new Snapshot(
                        existing.path("name").asText(),
                        existing.path("canvasStyleData").asText("{}"),
                        existing.path("componentData").asText("[]"),
                        existing.path("canvasViewInfo").isObject()
                                ? ((ObjectNode) existing.path("canvasViewInfo")).deepCopy()
                                : json.createObjectNode()));
        while (stack.size() > UNDO_DEPTH) stack.pollFirst();
    }

    /** How many earlier versions of this conversation's dashboard can be restored. */
    public int undoable(String userId, String conversationId) {
        java.util.Deque<Snapshot> stack = history.get(key(userId, conversationId));
        return stack == null ? 0 : stack.size();
    }

    /**
     * Puts back the version before the last change, the same way a change is saved (self-report
     * update and publish, or a DataEase update), so people see the earlier page again.
     */
    public Session undo(String userId, String conversationId) {
        owned(userId, conversationId);
        String key = key(userId, conversationId);
        return asUser(
                userId,
                () -> {
                    synchronized (locks.computeIfAbsent(key, k -> new Object())) {
                        Session session = sessions.get(userId, conversationId);
                        if (session == null || session.dashboardId() == null)
                            throw new DatasetException("这个对话还没有生成仪表盘", 400);
                        java.util.Deque<Snapshot> stack = history.get(key);
                        Snapshot snap = stack == null ? null : stack.peekLast();
                        if (snap == null) throw new DatasetException("没有可撤销的修改", 400);
                        String id = session.dashboardId();
                        JsonNode existing = findOrGone(id);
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
                        write(userId, key, session, id, name, existing, canvas);
                        stack.pollLast();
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
    private String saveSelfReport(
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
                throw new DatasetException("还没有选择保存目录：请新建对话，在选择数据时选好保存到自助报表的哪个目录", 400);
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
            id = client.createDashboard(body);
            // Bind at once: a failing publish below is retried as an update of this dashboard.
            store(userId, session.withDashboard(id, name, editUrl(id)));
        } else {
            // People may have taken this user's permission away in self-report meanwhile.
            if (identity != null && identity.present()) selfReport.requireManage(identity, id);
            ObjectNode check = selfReportRequest(id, name, existing);
            check.put("contentId", existing.path("contentId").asText(""));
            client.checkCanvasChange(check);
            client.updateDashboard(body);
        }
        // Every view is active, rich-text headings included, as the editor sends on publish.
        List<String> viewIds = new ArrayList<>();
        canvas.canvasViewInfo().fieldNames().forEachRemaining(viewIds::add);
        client.publishDashboard(id, name, viewIds);
        return id;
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

    private Session turn(RuntimeContext context) {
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
            throw new DatasetException("请先登录自助报表，再从自助报表进入对话建仪表盘", 401);
        return identity;
    }

    /** DataEase calls use the DataEase token of the self-report login when there is one. */
    private <T> T asUser(String userId, java.util.function.Supplier<T> action) {
        SelfReportIdentity identity = userId == null ? null : identities.get(userId);
        return client.as(identity == null ? null : identity.deToken(), action);
    }

    private static String key(String userId, String conversationId) {
        return userId + "|" + conversationId;
    }
}
