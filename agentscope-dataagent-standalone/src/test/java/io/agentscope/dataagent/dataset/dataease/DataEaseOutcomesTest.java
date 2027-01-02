package io.agentscope.dataagent.dataset.dataease;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.agentscope.dataagent.dataset.DatasetException;
import io.agentscope.dataagent.dataset.dataease.DataEaseCanvasBuilder.Source;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** What the assistant is told about a chart's data, and reads nobody waits for to the end. */
class DataEaseOutcomesTest {
    private static Map<String, Object> read(List<?>... rows) {
        return Map.of(
                "columns",
                List.of(
                        Map.of("label", "日期", "role", "dimension"),
                        Map.of("label", "访问次数", "role", "measure"),
                        Map.of("label", "使用人数", "role", "measure")),
                "rows",
                List.of(rows));
    }

    private static List<Object> row(Object... cells) {
        return Arrays.asList(cells);
    }

    @Test
    void aReadIsSaidInWordsThatNameTheReason() {
        assertThat(DataEaseOutcomes.say(read(row("1", 5, 2), row("2", 0, 0)))).isEqualTo("有数据，2 行");
        assertThat(DataEaseOutcomes.say(read(row("1", 5, 0), row("2", 6, 0))))
                .isEqualTo("有数据，2 行，但「使用人数」全是 0");
        assertThat(DataEaseOutcomes.say(read(row("1", 5, null)))).contains("「使用人数」全是空的");
        assertThat(DataEaseOutcomes.say(read())).isEqualTo("没有数据");
        assertThat(DataEaseOutcomes.say(read(row("1", null, null)))).isEqualTo("没有数据");
        assertThat(DataEaseOutcomes.say(Map.of("error", "自助报表响应超时，请稍后重试")))
                .startsWith("取数超时")
                .contains("和日期、字段、图的设置都无关");
        assertThat(DataEaseOutcomes.say(Map.of("error", "字段不存在"))).isEqualTo("取数失败：字段不存在");

        Map<String, Object> young = new java.util.HashMap<>(read(row("1", 5, 2)));
        young.put(
                "cells",
                List.of(
                        Map.of(
                                "compares",
                                List.of(
                                        Map.of("kind", "day_mom", "points", new Object[] {0.1}),
                                        Map.of("kind", "year_yoy", "points", new Object[1])))));
        assertThat(DataEaseOutcomes.say(young)).isEqualTo("有数据，1 行，但「年同比」是空的：还没有更早的数据可以对比");
    }

    // ---- waiting only so long ----

    private final ObjectMapper json = new ObjectMapper();
    private final DataEaseCanvasBuilder builder =
            new DataEaseCanvasBuilder(json, "dataease/defaults-selfreport-20261219.json");
    private final DataEasePreview preview =
            new DataEasePreview(
                    json,
                    builder,
                    Clock.fixed(Instant.parse("2026-12-26T04:00:00Z"), ZoneOffset.UTC));

    private ObjectNode page() throws Exception {
        JsonNode fields =
                json.readTree(
                        """
                        {"dimensionList":[{"id":"1","name":"部门","dataeaseName":"f_1","groupType":"d","deType":0,"summary":"count","sort":"none"}],
                         "quotaList":[{"id":"-1","name":"记录数*","dataeaseName":"*","groupType":"q","deType":2,"summary":"count","sort":"none"}]}
                        """);
        var canvas =
                builder.build(
                        DataEaseSpecReader.read(
                                json,
                                """
                                {"title":"t","charts":[{"type":"bar","title":"部门","dimensions":["部门"],"measures":[{"field":"记录数*","agg":"count"}]}]}
                                """,
                                DataEaseDashboardSpec.class),
                        List.of(new Source("900", "日志", fields)),
                        null);
        ObjectNode dv = json.createObjectNode().put("id", "outline").put("name", "t");
        dv.put("componentData", canvas.componentData());
        dv.put("canvasStyleData", canvas.canvasStyleData());
        dv.set("canvasViewInfo", canvas.canvasViewInfo());
        return dv;
    }

    private JsonNode answer() {
        try {
            return json.readTree(
                    """
                    {"data":{"fields":[{"id":"1","name":"部门","dataeaseName":"f_1"},{"id":"-1","name":"记录数*","dataeaseName":"n"}],
                             "tableRow":[{"f_1":"甲","n":3}]}}
                    """);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** DataEase answers without rows now and then; that is not taken for "no data" at once. */
    @Test
    void anEmptyAnswerIsAskedForOnceMoreAndNotKept() throws Exception {
        ObjectNode dv = page();
        String id = dv.path("canvasViewInfo").fieldNames().next();
        ObjectNode none = (ObjectNode) answer();
        ((ObjectNode) none.path("data")).putArray("tableRow");
        AtomicInteger asked = new AtomicInteger();
        Map<String, Object> read =
                preview.data(
                        "alice",
                        dv,
                        id,
                        (DataEaseDashboardRenderer.Range) null,
                        request -> asked.incrementAndGet() == 1 ? none : answer());
        assertThat((List<?>) read.get("rows")).hasSize(1);
        assertThat(asked).hasValue(2);
        assertThat(preview.outcome("alice", dv, id)).contains("有数据");

        // Where there really is nothing, the next one to ask some seconds later looks again.
        java.util.concurrent.atomic.AtomicReference<Instant> now =
                new java.util.concurrent.atomic.AtomicReference<>(
                        Instant.parse("2026-12-26T04:00:00Z"));
        DataEasePreview later =
                new DataEasePreview(
                        json,
                        builder,
                        new Clock() {
                            @Override
                            public java.time.ZoneId getZone() {
                                return ZoneOffset.UTC;
                            }

                            @Override
                            public Clock withZone(java.time.ZoneId zone) {
                                return Clock.fixed(now.get(), zone);
                            }

                            @Override
                            public Instant instant() {
                                return now.get();
                            }
                        });
        asked.set(0);
        Function<JsonNode, JsonNode> empty =
                request -> {
                    asked.incrementAndGet();
                    return none;
                };
        for (int i = 0; i < 3; i++)
            later.data("alice", dv, id, (DataEaseDashboardRenderer.Range) null, empty);
        assertThat(asked).as("the charts of one page share it").hasValue(2);
        assertThat(later.outcome("alice", dv, id)).isEqualTo("没有数据");
        now.set(now.get().plusSeconds(11));
        later.data("alice", dv, id, (DataEaseDashboardRenderer.Range) null, empty);
        assertThat(asked).hasValue(4);
    }

    @Test
    @Timeout(20)
    void aReadGoesOnWhenNobodyWaitsAndThePageJoinsIt() throws Exception {
        ObjectNode dv = page();
        String id = dv.path("canvasViewInfo").fieldNames().next();
        CountDownLatch slow = new CountDownLatch(1);
        AtomicInteger asked = new AtomicInteger();
        Function<JsonNode, JsonNode> fetch =
                request -> {
                    asked.incrementAndGet();
                    try {
                        slow.await(15, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        throw new IllegalStateException(e);
                    }
                    return answer();
                };
        assertThat(preview.outcome("alice", dv, id)).isNull();
        assertThat(preview.data("alice", dv, id, fetch, Duration.ofMillis(50)))
                .containsEntry("error", DataEasePreview.LATE);
        assertThat(preview.outcome("alice", dv, id)).startsWith("还在取数");
        assertThat(preview.outcome("bob", dv, id)).isNull();

        slow.countDown();
        assertThat(preview.data("alice", dv, id, null, fetch)).containsKey("rows");
        assertThat(asked).hasValue(1);
        assertThat(preview.outcome("alice", dv, id)).isEqualTo("有数据，1 行");
    }

    @Test
    void aTimedOutReadIsMarkedForThePageAndTriedAgainWhenAsked() throws Exception {
        ObjectNode dv = page();
        String id = dv.path("canvasViewInfo").fieldNames().next();
        Map<String, Object> late =
                preview.data(
                        "alice",
                        dv,
                        id,
                        null,
                        request -> {
                            throw new DatasetException("自助报表响应超时，请稍后重试", 502);
                        });
        assertThat(late).containsEntry("late", true).containsKey("error");
        assertThat(preview.outcome("alice", dv, id)).startsWith("取数超时");
        Map<String, Object> failed =
                preview.data(
                        "alice",
                        dv,
                        id,
                        null,
                        request -> {
                            throw new DatasetException("字段不存在", 502);
                        });
        assertThat(failed).containsEntry("error", "字段不存在").doesNotContainKey("late");
        assertThat(preview.data("alice", dv, id, null, request -> answer())).containsKey("rows");
    }
}
