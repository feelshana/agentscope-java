package io.agentscope.dataagent.dataset.dataease;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;

/**
 * Shows an outline as the dashboard it would become: the same canvas a build would save, kept in
 * memory only, with real data read through DataEase's own chart query. Answers are kept for five
 * minutes, per user because rows people may see differ; a chart's name or place does not matter.
 */
final class DataEasePreview {
    private static final Duration KEEP = Duration.ofMinutes(5);
    private static final int MOST = 1000;

    private record Answer(CompletableFuture<Map<String, Object>> data, Instant at) {}

    /**
     * An answer without rows is not kept for long: DataEase gives one now and then where there are
     * numbers a moment later. Until then the charts of a page need not ask again.
     */
    private static final Duration EMPTY = Duration.ofSeconds(10);

    /** An empty answer that took no longer than this is asked for once more before it is believed. */
    private static final Duration QUICK = Duration.ofSeconds(5);

    private final ObjectMapper json;
    private final DataEaseCanvasBuilder builder;
    private final DataEaseDashboardRenderer renderer;
    private final Clock clock;
    private final Map<String, Answer> answers = new ConcurrentHashMap<>();
    private final DataEaseOutcomes outcomes;

    /**
     * Reads that nobody waits for to the end. None of them queues: a page asking for the same chart
     * joins the read, and must not stand in line behind other people's slow datasets.
     */
    private static final Executor BEHIND =
            new ThreadPoolExecutor(
                    0,
                    24,
                    30,
                    TimeUnit.SECONDS,
                    new SynchronousQueue<>(),
                    r -> {
                        Thread t = new Thread(r, "dataease-look");
                        t.setDaemon(true);
                        return t;
                    });

    DataEasePreview(ObjectMapper json, DataEaseCanvasBuilder builder, Clock clock) {
        this(json, builder, clock, new DataEaseOutcomes(clock));
    }

    DataEasePreview(
            ObjectMapper json,
            DataEaseCanvasBuilder builder,
            Clock clock,
            DataEaseOutcomes outcomes) {
        this.json = json;
        this.builder = builder;
        this.renderer = new DataEaseDashboardRenderer(json, clock);
        this.clock = clock;
        this.outcomes = outcomes;
    }

    /** What a read brings, as opposed to how the chart is drawn. */
    private static final List<String> ANSWER =
            List.of("columns", "rows", "cut", "lineValues", "cells");

    /** The canvas under the outline's own chart ids, so a chart stays the same one on the page. */
    ObjectNode page(DataEaseOutline outline, List<DataEaseCanvasBuilder.Source> sources) {
        DataEaseCanvasBuilder.Canvas canvas = builder.build(outline.spec(), sources, null);
        String components = canvas.componentData();
        List<DataEaseOutline.Item> drawn = outline.drawn();
        ObjectNode views = canvas.canvasViewInfo();
        for (int i = 0; i < drawn.size(); i++) {
            String made = canvas.chartIds().get(i);
            String id = drawn.get(i).id();
            components = components.replace("\"" + made + "\"", "\"" + id + "\"");
            ObjectNode view = (ObjectNode) views.remove(made);
            view.put("id", id);
            views.set(id, view);
        }
        ObjectNode dv = json.createObjectNode();
        dv.put("id", "outline");
        dv.put("name", outline.title());
        dv.put("componentData", components);
        dv.put("canvasStyleData", canvas.canvasStyleData());
        dv.set("canvasViewInfo", views);
        return dv;
    }

    /**
     * The layout; charts already read come with their data, the others are marked pending. Each
     * chart carries the key of its answer, so the page knows which ones a change affects.
     */
    Map<String, Object> layout(String owner, ObjectNode dv, DataEaseDashboardRenderer.Range asked) {
        Map<String, Object> page = renderer.render(dv, asked, null, null);
        for (Object b : (List<?>) page.get("blocks")) {
            if (!(b instanceof Map<?, ?> block)) continue;
            @SuppressWarnings("unchecked")
            Map<String, Object> chart = (Map<String, Object>) block.get("chart");
            if (chart == null) continue;
            String id = String.valueOf(chart.get("viewId"));
            String key = key(owner, dv, id, asked);
            chart.put("key", key.substring(key.lastIndexOf('|') + 1));
            Map<String, Object> known = known(key);
            if (known == null) continue;
            chart.remove("pending");
            for (String part : ANSWER)
                if (known.containsKey(part)) chart.put(part, known.get(part));
            written(chart, dv, id);
        }
        return page;
    }

    /** One chart's data; the same question asked twice at once is sent once. */
    Map<String, Object> data(
            String owner,
            ObjectNode dv,
            String id,
            DataEaseDashboardRenderer.Range asked,
            Function<JsonNode, JsonNode> fetch) {
        String key = key(owner, dv, id, asked);
        try {
            return drawn(dv, id, key, ask(key, dv, id, asked, fetch, Runnable::run).join());
        } catch (CompletionException e) {
            throw e.getCause() instanceof RuntimeException cause ? cause : e;
        }
    }

    /**
     * The same for the default period, waited for only so long. The read itself goes on, and the
     * page that asks for the chart next finds it under way or done.
     *
     * @return the data, or an error when it did not come in time
     */
    Map<String, Object> data(
            String owner,
            ObjectNode dv,
            String id,
            Function<JsonNode, JsonNode> fetch,
            Duration patience) {
        String key = key(owner, dv, id, null);
        try {
            var read =
                    ask(key, dv, id, null, fetch, BEHIND)
                            .get(Math.max(0, patience.toMillis()), TimeUnit.MILLISECONDS);
            return drawn(dv, id, key, read);
        } catch (TimeoutException e) {
            return Map.of("error", LATE);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Map.of("error", LATE);
        } catch (ExecutionException e) {
            throw e.getCause() instanceof RuntimeException cause
                    ? cause
                    : new IllegalStateException(e.getCause());
        }
    }

    /** Why there are no numbers when somebody did not wait for them. */
    static final String LATE = "自助报表还没有返回这张图的数据";

    /** The answer to a question, asked now unless it was asked in the last minutes. */
    private CompletableFuture<Map<String, Object>> ask(
            String key,
            ObjectNode dv,
            String id,
            DataEaseDashboardRenderer.Range asked,
            Function<JsonNode, JsonNode> fetch,
            Executor on) {
        Instant now = clock.instant();
        CompletableFuture<Map<String, Object>> mine = new CompletableFuture<>();
        Answer answer =
                answers.compute(
                        key,
                        (k, had) ->
                                had != null && had.at().plus(KEEP).isAfter(now)
                                        ? had
                                        : new Answer(mine, now));
        if (answer.data() != mine) return answer.data();
        if (answers.size() > MOST) answers.values().removeIf(a -> !a.at().plus(KEEP).isAfter(now));
        outcomes.started(key);
        try {
            on.execute(
                    () -> {
                        try {
                            Map<String, Object> read =
                                    renderer.chartData(dv, id, asked, numbered(fetch));
                            if (DataEaseOutcomes.empty(read)
                                    && now.plus(QUICK).isAfter(clock.instant()))
                                read = renderer.chartData(dv, id, asked, numbered(fetch));
                            // A failed read is worth trying again at once.
                            if (read.get("error") != null) answers.remove(key, answer);
                            else if (DataEaseOutcomes.empty(read))
                                answers.replace(
                                        key,
                                        answer,
                                        new Answer(mine, clock.instant().minus(KEEP).plus(EMPTY)));
                            outcomes.ended(key, read);
                            mine.complete(read);
                        } catch (RuntimeException e) {
                            answers.remove(key, answer);
                            outcomes.ended(key, null);
                            mine.completeExceptionally(e);
                        }
                    });
        } catch (RejectedExecutionException e) {
            answers.remove(key, answer);
            outcomes.ended(key, null);
            mine.complete(Map.of("error", LATE));
        }
        return mine;
    }

    /** The same numbers may be drawn in another way now: only the answer itself is reused. */
    private Map<String, Object> drawn(
            ObjectNode dv, String id, String key, Map<String, Object> read) {
        Map<String, Object> out = renderer.meta(dv.path("canvasViewInfo").path(id));
        for (String part : ANSWER) if (read.containsKey(part)) out.put(part, read.get(part));
        for (String part : List.of("error", "late"))
            if (read.containsKey(part)) out.put(part, read.get(part));
        written(out, dv, id);
        out.put("viewId", id);
        out.put("key", key.substring(key.lastIndexOf('|') + 1));
        return out;
    }

    private static void written(Map<String, Object> chart, ObjectNode dv, String id) {
        JsonNode view = dv.path("canvasViewInfo").path(id);
        if (chart.get("columns") instanceof List<?> columns && !DataEaseIndicatorTrend.is(view))
            chart.put("columns", DataEaseDashboardRenderer.written(columns, view));
    }

    /** DataEase expects numeric chart ids, also for a chart it has never stored. */
    private static Function<JsonNode, JsonNode> numbered(Function<JsonNode, JsonNode> fetch) {
        return request -> {
            ((ObjectNode) request).put("id", DataEaseCanvasBuilder.nextId());
            return fetch.apply(request);
        };
    }

    /** How the last read of a chart ended, in words; null when nobody has read it lately. */
    String outcome(String owner, ObjectNode dv, String id) {
        return outcomes.of(key(owner, dv, id, null));
    }

    private Map<String, Object> known(String key) {
        Answer a = answers.get(key);
        if (a == null
                || !a.data().isDone()
                || a.data().isCompletedExceptionally()
                || !a.at().plus(KEEP).isAfter(clock.instant())) return null;
        Map<String, Object> data = a.data().join();
        return data.get("error") == null ? data : null;
    }

    /** Answers are kept per person: a dataset may show different rows to each. */
    private String key(
            String owner, ObjectNode dv, String id, DataEaseDashboardRenderer.Range asked) {
        return owner + "|" + renderer.key(dv, id, asked);
    }
}
