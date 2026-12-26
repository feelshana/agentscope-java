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
import java.util.concurrent.ConcurrentHashMap;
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

    private final ObjectMapper json;
    private final DataEaseCanvasBuilder builder;
    private final DataEaseDashboardRenderer renderer;
    private final Clock clock;
    private final Map<String, Answer> answers = new ConcurrentHashMap<>();

    DataEasePreview(ObjectMapper json, DataEaseCanvasBuilder builder, Clock clock) {
        this.json = json;
        this.builder = builder;
        this.renderer = new DataEaseDashboardRenderer(json, clock);
        this.clock = clock;
    }

    /** What a read brings, as opposed to how the chart is drawn. */
    private static final List<String> ANSWER = List.of("columns", "rows", "total", "lineValues");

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
        Instant now = clock.instant();
        CompletableFuture<Map<String, Object>> mine = new CompletableFuture<>();
        Answer answer =
                answers.compute(
                        key,
                        (k, had) ->
                                had != null && had.at().plus(KEEP).isAfter(now)
                                        ? had
                                        : new Answer(mine, now));
        if (answer.data() == mine) {
            if (answers.size() > MOST)
                answers.values().removeIf(a -> !a.at().plus(KEEP).isAfter(now));
            try {
                Map<String, Object> read = renderer.chartData(dv, id, asked, numbered(fetch));
                // A failed read is worth trying again at once.
                if (read.get("error") != null) answers.remove(key, answer);
                mine.complete(read);
            } catch (RuntimeException e) {
                answers.remove(key, answer);
                mine.completeExceptionally(e);
                throw e;
            }
        }
        // The same numbers may be drawn in another way now: only the answer itself is reused.
        Map<String, Object> read = answer.data().join();
        Map<String, Object> out = renderer.meta(dv.path("canvasViewInfo").path(id));
        for (String part : ANSWER) if (read.containsKey(part)) out.put(part, read.get(part));
        if (read.containsKey("error")) out.put("error", read.get("error"));
        out.put("viewId", id);
        out.put("key", key.substring(key.lastIndexOf('|') + 1));
        return out;
    }

    /** DataEase expects numeric chart ids, also for a chart it has never stored. */
    private static Function<JsonNode, JsonNode> numbered(Function<JsonNode, JsonNode> fetch) {
        return request -> {
            ((ObjectNode) request).put("id", DataEaseCanvasBuilder.nextId());
            return fetch.apply(request);
        };
    }

    /** Rows a chart of the outline was last seen with, null when it has not been read lately. */
    Integer rows(String owner, ObjectNode dv, String id) {
        Map<String, Object> known = known(key(owner, dv, id, null));
        return known == null || !(known.get("rows") instanceof List<?> rows) ? null : rows.size();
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
        String[] key = new String[1];
        renderer.chartData(
                dv,
                id,
                asked,
                r -> {
                    key[0] = DataEaseDashboardRenderer.question(r);
                    return json.createObjectNode();
                });
        return owner + "|" + key[0];
    }
}
