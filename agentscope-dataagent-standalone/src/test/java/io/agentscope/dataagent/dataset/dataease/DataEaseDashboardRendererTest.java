/*
 * Copyright 2024-2026 the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.agentscope.dataagent.dataset.dataease;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.agentscope.dataagent.dataset.DatasetException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

class DataEaseDashboardRendererTest {

    private final ObjectMapper json = new ObjectMapper();

    /** 2026-12-20 10:00 in Beijing. */
    private final Clock clock =
            Clock.fixed(Instant.parse("2026-12-20T02:00:00Z"), ZoneId.of("UTC"));

    private final DataEaseDashboardRenderer renderer = new DataEaseDashboardRenderer(json, clock);

    private ObjectNode dashboard(ObjectNode condition) throws Exception {
        ArrayNode components = json.createArrayNode();
        components.add(
                component("t1", "rich-text", 1, 1, 48, 4)
                        .set(
                                "propValue",
                                json.createObjectNode()
                                        .put(
                                                "textValue",
                                                "<p style=\"text-align: center\"><span"
                                                        + " style=\"font-size:"
                                                        + " 24px\">平台使用&amp;情况</span></p>")));
        ObjectNode q = component("q1", "VQuery", 49, 1, 24, 4);
        q.putArray("propValue").add(condition);
        components.add(q);
        components.add(component("v2", "area", 1, 9, 36, 12));
        components.add(component("v1", "indicator", 1, 5, 36, 4));
        components.add(component("v3", "table-normal", 37, 9, 36, 12));

        ObjectNode views = json.createObjectNode();
        views.set(
                "t1",
                json.createObjectNode()
                        .put("id", "t1")
                        .put("type", "rich-text")
                        .putNull("tableId"));
        views.set("v1", view("v1", "indicator", "访问次数", List.of()));
        views.set("v2", view("v2", "area", "每日访问", List.of("d1")));
        ObjectNode v3 = view("v3", "table-normal", "项目汇总", List.of("p1"));
        ((ObjectNode) v3.path("yAxis").get(0)).put("extField", 2).put("originName", "COUNT(x)");
        views.set("v3", v3);

        ObjectNode dv = json.createObjectNode();
        dv.put("id", "100");
        dv.put("name", "平台使用情况");
        dv.put("componentData", json.writeValueAsString(components));
        dv.put("canvasStyleData", "{\"backgroundColor\":\"#f5f6f7\"}");
        dv.set("canvasViewInfo", views);
        return dv;
    }

    private ObjectNode component(String id, String inner, int x, int y, int w, int h) {
        ObjectNode c = json.createObjectNode();
        c.put("id", id);
        c.put("component", "VQuery".equals(inner) ? "VQuery" : "UserView");
        c.put("innerType", inner);
        c.put("x", x).put("y", y).put("sizeX", w).put("sizeY", h);
        return c;
    }

    private ObjectNode view(String id, String type, String title, List<String> dims) {
        ObjectNode v = json.createObjectNode();
        v.put("id", id).put("type", type).put("title", title).put("tableId", "ds1");
        ArrayNode x = v.putArray("xAxis");
        dims.forEach(d -> x.addObject().put("id", d).put("name", "维度" + d));
        v.putArray("yAxis").addObject().put("id", "m1").put("name", "记录数*");
        v.set("data", json.createObjectNode().put("stale", true));
        return v;
    }

    private ObjectNode dynamic(int timeNum) {
        ObjectNode c = json.createObjectNode();
        c.put("name", "时间范围");
        c.put("timeType", "dynamic");
        c.put("timeNum", timeNum);
        c.put("relativeToCurrentRange", "custom");
        c.put("timeGranularity", "date");
        ObjectNode map = c.putObject("checkedFieldsMap");
        map.put("v1", "f_date");
        map.put("v2", "f_date");
        map.put("v3", "");
        return c;
    }

    /** Answers getData like DataEase: fields plus tableRow keyed by dataeaseName. */
    private JsonNode answer(JsonNode request) {
        ObjectNode result = json.createObjectNode();
        ObjectNode data = result.putObject("data");
        ArrayNode fields = data.putArray("fields");
        ArrayNode rows = data.putArray("tableRow");
        String id = request.path("id").asText();
        if ("v1".equals(id)) {
            fields.addObject()
                    .put("id", "m1")
                    .put("name", "记录数*")
                    .put("chartShowName", "访问次数")
                    .put("dataeaseName", "*");
            rows.addObject().put("*", 731616.0);
        } else if ("v2".equals(id)) {
            fields.addObject().put("id", "d1").put("name", "操作时间").put("dataeaseName", "f_a");
            fields.addObject().put("id", "m1").put("name", "记录数*").put("dataeaseName", "*");
            rows.addObject().put("f_a", "2026-12-19").put("*", 3310.0);
            rows.addObject().put("f_a", "2026-12-20").put("*", 3392.0);
        } else throw new DatasetException("DataEase /chartData/getData 失败：数据集已删除", 502);
        result.put("totalItems", rows.size());
        return result;
    }

    @Test
    void readsEveryChartWithTheDateComponentsDefaultRangeLikeTheViewPage() throws Exception {
        Map<String, JsonNode> sent = new ConcurrentHashMap<>();
        Function<JsonNode, JsonNode> fetch =
                r -> {
                    sent.put(r.path("id").asText(), r);
                    return answer(r);
                };

        Map<String, Object> page =
                renderer.render(dashboard(dynamic(29)), null, fetch, Runnable::run);

        assertThat(page)
                .containsEntry("name", "平台使用情况")
                .containsEntry("columns", 72)
                .containsEntry("background", "#f5f6f7");
        assertThat(page.get("range"))
                .isEqualTo(
                        Map.of(
                                "from",
                                "2026-11-21",
                                "to",
                                "2026-12-20",
                                "unit",
                                "date",
                                "label",
                                "时间范围"));

        JsonNode filter = sent.get("v2").path("chartExtRequest").path("filter");
        assertThat(filter).hasSize(1);
        assertThat(filter.get(0).path("fieldId").asText()).isEqualTo("f_date");
        assertThat(filter.get(0).path("componentId").asText()).isEqualTo("q1");
        assertThat(filter.get(0).path("operator").asText()).isEqualTo("between");
        // Beijing 2026-11-21 00:00:00 .. 2026-12-20 23:59:59
        assertThat(filter.get(0).path("value").get(0).asText()).isEqualTo("1795190400000");
        assertThat(filter.get(0).path("value").get(1).asText()).isEqualTo("1797782399000");
        assertThat(sent.get("v2").has("data"))
                .as("the stale stored data is not sent back")
                .isFalse();
        assertThat(sent.get("v3").path("chartExtRequest").path("filter"))
                .as("unlinked chart")
                .isEmpty();
        assertThat(sent.get("v3").path("yAxis").get(0).path("originName").asText())
                .as("calculated fields are sent base64 encoded like the view page")
                .isEqualTo("Q09VTlQoeCk=");

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> blocks = (List<Map<String, Object>>) page.get("blocks");
        assertThat(blocks)
                .extracting(b -> b.get("id"))
                .containsExactly("t1", "q1", "v1", "v2", "v3");
        Map<String, Object> title = blocks.get(0);
        assertThat(title)
                .containsEntry("kind", "text")
                .containsEntry("text", "平台使用&情况")
                .containsEntry("fontSize", 24)
                .containsEntry("align", "center");
        assertThat(blocks.get(1)).containsEntry("kind", "query");

        @SuppressWarnings("unchecked")
        Map<String, Object> kpi = (Map<String, Object>) blocks.get(2).get("chart");
        assertThat(kpi).containsEntry("type", "indicator").containsEntry("title", "访问次数");
        assertThat(kpi.get("columns"))
                .isEqualTo(List.of(Map.of("label", "访问次数", "role", "measure")));
        assertThat(kpi.get("rows")).isEqualTo(List.of(List.of(731616L)));

        @SuppressWarnings("unchecked")
        Map<String, Object> trend = (Map<String, Object>) blocks.get(3).get("chart");
        assertThat(trend.get("columns"))
                .isEqualTo(
                        List.of(
                                Map.of("label", "操作时间", "role", "dimension"),
                                Map.of("label", "记录数*", "role", "measure")));
        assertThat(trend.get("rows"))
                .isEqualTo(List.of(List.of("2026-12-19", 3310L), List.of("2026-12-20", 3392L)));

        @SuppressWarnings("unchecked")
        Map<String, Object> broken = (Map<String, Object>) blocks.get(4).get("chart");
        assertThat(broken).containsKey("error").doesNotContainKey("rows");
        assertThat((String) broken.get("error")).contains("数据集已删除");
    }

    @Test
    void aPickedRangeReplacesTheDefaultAndFixedRangesStayPut() throws Exception {
        Map<String, JsonNode> sent = new ConcurrentHashMap<>();
        Function<JsonNode, JsonNode> fetch =
                r -> {
                    sent.put(r.path("id").asText(), r);
                    return answer(r);
                };
        var picked =
                new DataEaseDashboardRenderer.Range(
                        LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 7));
        Map<String, Object> page =
                renderer.render(dashboard(dynamic(29)), picked, fetch, Runnable::run);
        assertThat(((Map<?, ?>) page.get("range")).get("from")).isEqualTo("2026-12-01");
        assertThat(
                        sent.get("v1")
                                .path("chartExtRequest")
                                .path("filter")
                                .get(0)
                                .path("value")
                                .get(1)
                                .asText())
                .isEqualTo(
                        Long.toString(
                                LocalDate.of(2026, 12, 7)
                                        .atTime(23, 59, 59)
                                        .atZone(ZoneId.of("Asia/Shanghai"))
                                        .toInstant()
                                        .toEpochMilli()));

        ObjectNode fixed = dynamic(0);
        fixed.put("timeType", "fixed");
        fixed.putArray("defaultValue")
                .add("2026-10-31T16:00:00.000Z")
                .add("2026-11-30T15:59:59.000Z");
        assertThat(renderer.defaultRange(fixed))
                .isEqualTo(
                        new DataEaseDashboardRenderer.Range(
                                LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30)));

        ObjectNode months = dynamic(2);
        months.put("timeGranularity", "month");
        assertThat(renderer.defaultRange(months))
                .isEqualTo(
                        new DataEaseDashboardRenderer.Range(
                                LocalDate.of(2026, 10, 1), LocalDate.of(2026, 12, 31)));

        ObjectNode preset = dynamic(0);
        preset.put("relativeToCurrentRange", "lastMonth");
        assertThat(renderer.defaultRange(preset))
                .isEqualTo(
                        new DataEaseDashboardRenderer.Range(
                                LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30)));
    }

    @Test
    void aDashboardWithoutADateComponentIsReadUnfiltered() throws Exception {
        ObjectNode dv = dashboard(dynamic(29));
        ArrayNode components = (ArrayNode) json.readTree(dv.path("componentData").asText());
        components.remove(1);
        dv.put("componentData", json.writeValueAsString(components));
        Map<String, JsonNode> sent = new ConcurrentHashMap<>();
        Map<String, Object> page =
                renderer.render(
                        dv,
                        null,
                        r -> {
                            sent.put(r.path("id").asText(), r);
                            return answer(r);
                        },
                        Runnable::run);
        assertThat(page.get("range")).isNull();
        assertThat(sent.get("v2").path("chartExtRequest").path("filter")).isEmpty();
    }

    /** What the preview has read must not be read once more for the finished dashboard. */
    @Test
    void aStoredChartAsksWhatItAskedBefore() throws Exception {
        JsonNode draft =
                json.readTree(
                        """
                        {"id":"c1","title":"各部门人数","tableId":"900","type":"bar","render":"antv",
                         "resultMode":"custom","resultCount":10,"plugin":{"isPlugin":false},
                         "xAxis":[{"id":"12","name":"部门","groupType":"d","deType":0,"summary":"count","sort":"none"}],
                         "yAxis":[{"id":"13","name":"工号","groupType":"d","deType":0,"extField":0,"summary":"count_distinct","sort":"desc","chartShowName":"人数","dataeaseName":"f_13"}],
                         "customFilter":{"logic":"and","items":[{"fieldId":"14","filterType":"enum","enumValue":["","自有"]}]},
                         "chartExtRequest":{"filter":[{"componentId":"q0","fieldId":"11","operator":"between","value":["1","2"],"isTree":false}]}}
                        """);
        JsonNode stored =
                json.readTree(
                        """
                        {"id":"777","title":"各部门人数","tableId":"900","type":"bar","render":"antv","sceneId":"555",
                         "resultMode":"custom","resultCount":10,"chartType":"private","dataFrom":"dataset","datasetMode":0,
                         "stylePriority":"panel","totalItems":0,"totalPage":0,"isPlugin":false,"drillFields":[],"viewFields":null,
                         "xAxis":[{"id":"12","name":"部门","groupType":"d","deType":0,"summary":"count","sort":"none","description":null}],
                         "yAxis":[{"id":"9901","chartId":"777","name":"工号","groupType":"q","deType":0,"extField":2,"originName":"%s","summary":"count_distinct","sort":"desc","chartShowName":"人数","dataeaseName":"f_9901","datasetGroupId":"900"}],
                         "customFilter":{"logic":"and","items":[{"fieldId":"14","filterType":"enum","enumValue":["","自有"]}]},
                         "chartExtRequest":{"filter":[{"componentId":"q9","fieldId":"11","operator":"between","value":["1","2"],"isTree":false}]}}
                        """
                                .formatted(encoded(encoded("[13]"))));
        String asked = DataEaseDashboardRenderer.question(draft);
        assertThat(DataEaseDashboardRenderer.question(stored)).isEqualTo(asked);
        // Neither request is changed by asking.
        assertThat(stored.path("chartType").asText()).isEqualTo("private");

        Map<String, String> others = new java.util.LinkedHashMap<>();
        others.put("\"resultCount\":10", "\"resultCount\":5");
        others.put("\"type\":\"bar\"", "\"type\":\"pie\"");
        others.put("\"summary\":\"count_distinct\"", "\"summary\":\"count\"");
        others.put("\"sort\":\"desc\"", "\"sort\":\"asc\"");
        others.put("\"id\":\"12\"", "\"id\":\"15\"");
        others.put("[\"\",\"自有\"]", "[\"自有\"]");
        others.put("[\"1\",\"2\"]", "[\"1\",\"3\"]");
        others.put("\"dataFrom\":\"dataset\"", "\"dataFrom\":\"template\"");
        others.put("\"tableId\":\"900\"", "\"tableId\":\"901\"");
        String text = stored.toString();
        others.forEach(
                (from, to) -> {
                    assertThat(text).contains(from);
                    try {
                        assertThat(
                                        DataEaseDashboardRenderer.question(
                                                json.readTree(text.replace(from, to))))
                                .as(to)
                                .isNotEqualTo(asked);
                    } catch (java.io.IOException e) {
                        throw new java.io.UncheckedIOException(e);
                    }
                });
        // Another field counted the same way.
        String copy = stored.at("/yAxis/0/originName").asText();
        String other = encoded(encoded("[16]"));
        assertThat(DataEaseDashboardRenderer.question(json.readTree(text.replace(copy, other))))
                .isNotEqualTo(asked);
    }

    private static String encoded(String text) {
        return java.util.Base64.getEncoder().encodeToString(text.getBytes());
    }

    @Test
    void layoutOnlyMarksChartsPendingAndChartDataReadsOneWithTheSameFilter() throws Exception {
        Map<String, JsonNode> sent = new ConcurrentHashMap<>();
        Function<JsonNode, JsonNode> fetch =
                r -> {
                    sent.put(r.path("id").asText(), r);
                    return answer(r);
                };
        ObjectNode dv = dashboard(dynamic(29));
        Map<String, Object> page = renderer.render(dv, null, fetch, null);
        assertThat(sent).isEmpty();
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> blocks = (List<Map<String, Object>>) page.get("blocks");
        @SuppressWarnings("unchecked")
        Map<String, Object> pending = (Map<String, Object>) blocks.get(3).get("chart");
        assertThat(pending)
                .containsAllEntriesOf(
                        Map.of("viewId", "v2", "type", "area", "title", "每日访问", "pending", true))
                .hasSize(5);

        Map<String, Object> trend = renderer.chartData(dv, "v2", null, fetch);
        // The key stands for exactly this request.
        assertThat(pending.get("key"))
                .isEqualTo(DataEaseDashboardRenderer.question(sent.get("v2")));
        assertThat(trend.get("rows"))
                .isEqualTo(List.of(List.of("2026-12-19", 3310L), List.of("2026-12-20", 3392L)));
        assertThat(
                        sent.get("v2")
                                .path("chartExtRequest")
                                .path("filter")
                                .get(0)
                                .path("value")
                                .get(0)
                                .asText())
                .isEqualTo("1795190400000");
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> renderer.chartData(dv, "t1", null, fetch))
                .isInstanceOf(DatasetException.class);
    }

    @Test
    void countsOfTextFieldsComeBackAsTextAndAreNumbersAllTheSame() throws Exception {
        Function<JsonNode, JsonNode> fetch =
                r -> {
                    JsonNode result = answer(r);
                    ArrayNode rows = (ArrayNode) result.at("/data/tableRow");
                    ((ObjectNode) rows.get(0)).put("*", "1140");
                    ((ObjectNode) rows.get(1)).put("*", "0.25").put("f_a", "2026");
                    rows.addObject().put("f_a", "2026-12-21").put("*", "未知");
                    return result;
                };
        // The group stays the text it is, whatever it looks like.
        assertThat(renderer.chartData(dashboard(dynamic(29)), "v2", null, fetch).get("rows"))
                .isEqualTo(
                        List.of(
                                List.of("2026-12-19", 1140L),
                                List.of("2026", 0.25),
                                List.of("2026-12-21", "未知")));
    }

    @Test
    void aTableOfRowsIsReadWithoutHavingItsRowsCounted() throws Exception {
        ObjectNode table = view("v2", "table-info", "访问明细", List.of("d1"));
        ((ObjectNode) table.putObject("customAttr"))
                .putObject("basicStyle")
                .put("tablePageMode", "page");
        ObjectNode dv = dashboard(dynamic(29));
        ((ObjectNode) dv.path("canvasViewInfo")).set("v2", table);
        List<JsonNode> sent = new java.util.concurrent.CopyOnWriteArrayList<>();
        ObjectNode many = json.createObjectNode();
        ObjectNode data = many.putObject("data");
        data.putArray("fields")
                .addObject()
                .put("id", "d1")
                .put("name", "操作时间")
                .put("dataeaseName", "f_a");
        ArrayNode rows = data.putArray("tableRow");
        for (int i = 0; i < 50; i++) rows.addObject().put("f_a", "2026-12-" + i);
        many.put("totalItems", 0);

        Map<String, Object> chart =
                renderer.chartData(
                        dv,
                        "v2",
                        null,
                        r -> {
                            sent.add(r);
                            return many;
                        });

        assertThat(sent).hasSize(1);
        // Pages make DataEase count the whole dataset for the number of pages.
        assertThat(sent.get(0).at("/customAttr/basicStyle/tablePageMode").asText())
                .isEqualTo("pull");
        assertThat(sent.get(0).path("resultMode").asText()).isEqualTo("custom");
        assertThat(sent.get(0).path("resultCount").asInt()).isEqualTo(50);
        assertThat(chart).containsEntry("cut", true).doesNotContainKey("total");
        assertThat(table.at("/customAttr/basicStyle/tablePageMode").asText())
                .as("the dashboard itself is not touched")
                .isEqualTo("page");
    }
}
