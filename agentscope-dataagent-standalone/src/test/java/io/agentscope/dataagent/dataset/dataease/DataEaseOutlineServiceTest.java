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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.tool.Tool;
import io.agentscope.dataagent.dataset.DatasetException;
import io.agentscope.dataagent.dataset.KnowledgeBaseAccessService;
import io.agentscope.dataagent.dataset.dataease.DataEaseOutline.Item;
import io.agentscope.dataagent.dataset.dataease.DataEaseOutline.Status;
import io.agentscope.dataagent.dataset.dataease.DataEaseOutlineService.View;
import io.agentscope.dataagent.tools.data.DataEaseDashboardToolkit;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** From picking datasets to a dashboard and changing it, against a pretend self-report server. */
class DataEaseOutlineServiceTest {
    private static final Clock CLOCK =
            Clock.fixed(Instant.parse("2026-12-25T03:00:00Z"), ZoneOffset.UTC);

    private final ObjectMapper json = new ObjectMapper();
    private DataEaseProperties properties;
    private Server client;
    private Login login;
    private DataEaseDashboardService dashboards;
    private DataEaseOutlineStore store;
    private DataEaseOutlineService outlines;
    private DataEaseDashboardToolkit tools;

    /** Datasets 900 (a log) and 902 (a list of users); 903 belongs to bob only. */
    private final class Login extends SelfReportClient {
        Login() {
            super(properties, json);
        }

        @Override
        public void deleteDashboard(SelfReportIdentity identity, String dashboardId) {
            client.stored = null;
        }

        @Override
        JsonNode post(SelfReportIdentity identity, String path, Object body) {
            return json.createObjectNode().set("rows", json.createArrayNode());
        }

        @Override
        JsonNode get(SelfReportIdentity identity, String path) {
            if (identity == null || !identity.present())
                throw new DatasetException("请先登录自助报表", 401);
            boolean bob = identity.biSession().contains("bob");
            try {
                if (path.equals("/rest/auth/operator/get"))
                    return json.readTree(
                            "{\"id\":\"%s\",\"name\":\"某人\",\"orgId\":\"58\"}"
                                    .formatted(bob ? "2" : "1"));
                if (path.startsWith("/rest/directory/"))
                    return json.readTree("[{\"id\":\"dir-1\",\"name\":\"默认目录\"}]");
                if (path.equals("/rest/dataease/model/listForSelectToBi"))
                    return json.readTree(
                            bob
                                    ? "[{\"id\":\"903\",\"name\":\"别人的表\",\"editable\":true}]"
                                    : "[{\"id\":\"900\",\"name\":\"平台操作日志\",\"editable\":true},{\"id\":\"902\",\"name\":\"用户维表\",\"editable\":true},{\"id\":\"904\",\"name\":\"接口调用记录\",\"editable\":true}]");
            } catch (java.io.IOException e) {
                throw new IllegalStateException(e);
            }
            return json.getNodeFactory().textNode("校验通过");
        }
    }

    private final class Server extends DataEaseClient {
        final List<String> calls = new java.util.concurrent.CopyOnWriteArrayList<>();
        final List<String> tokens = new java.util.concurrent.CopyOnWriteArrayList<>();
        final List<JsonNode> queries = new java.util.concurrent.CopyOnWriteArrayList<>();
        volatile ObjectNode stored;
        volatile boolean deleted;
        volatile boolean noData;
        volatile boolean blankFirst;

        /** Rows of a sample that is only a part of the dataset; 0 for the two rows there are. */
        volatile int sampled;

        /** How many groups a chart by a category turns out to have. */
        volatile int groups = 3;

        /** Values of the category instead of made-up ones: the sample's, and a chart's. */
        volatile List<String> kinds;

        volatile List<String> drawn;

        volatile boolean dataFails;

        /** Somebody gave the fields of dataset 904 Chinese names. */
        volatile boolean renamed;

        /** While set, charts with comparisons get no answer. */
        volatile CountDownLatch hold;

        /** Dataset whose queries never come back in time. */
        volatile String tooSlow;

        /** Dataset that took long the last time somebody asked. */
        volatile String tookLong;

        @Override
        boolean slow(String datasetId) {
            return datasetId.equals(tookLong);
        }

        /** Dataset fields that nobody fills in: every number about them is zero. */
        volatile String unused;

        volatile boolean publishFails;
        volatile String saveFails;

        /** A dashboard name that is in use already. */
        volatile String taken;

        /** Steps that were reported while a dashboard was made. */
        final java.util.Set<String> stages = java.util.concurrent.ConcurrentHashMap.newKeySet();

        volatile boolean changedMeanwhile;
        volatile long firstFieldsTakeMillis;

        /** Whether the log says who did something. */
        volatile boolean people;

        Server() {
            super(properties, json);
        }

        long count(String path) {
            return calls.stream().filter(path::equals).count();
        }

        final Map<String, JsonNode> bodies = new java.util.concurrent.ConcurrentHashMap<>();

        JsonNode last(String path) {
            return bodies.get(path);
        }

        @Override
        JsonNode post(String path, Object body) {
            JsonNode node = json.valueToTree(body);
            calls.add(path);
            bodies.put(path, node);
            tokens.add(String.valueOf(DataEaseClient.borrowedToken()));
            if (outlines != null && outlines.making("alice", "c1").get("stage") != null)
                stages.add(String.valueOf(outlines.making("alice", "c1").get("stage")));
            try {
                if (path.startsWith("/chart/listByDQ/900") && firstFieldsTakeMillis > 0)
                    Thread.sleep(firstFieldsTakeMillis);
                if (path.startsWith("/chart/listByDQ/900") && people)
                    return json.readTree(
                            """
                            {"dimensionList":[
                              {"id":"11","name":"操作时间","groupType":"d","deType":1,"summary":"count","sort":"none","extField":0},
                              {"id":"13","name":"操作人ID","groupType":"d","deType":0,"summary":"count","sort":"none","extField":0}],
                             "quotaList":[{"id":"-1","name":"记录数*","groupType":"q","deType":2,"summary":"count","sort":"none","extField":1}]}
                            """);
                if (path.startsWith("/chart/listByDQ/900"))
                    return json.readTree(
                            """
                            {"dimensionList":[
                              {"id":"11","name":"操作时间","groupType":"d","deType":1,"summary":"count","sort":"none","extField":0},
                              {"id":"12","name":"模块名称","groupType":"d","deType":0,"summary":"count","sort":"none","extField":0}],
                             "quotaList":[{"id":"-1","name":"记录数*","groupType":"q","deType":2,"summary":"count","sort":"none","extField":1}]}
                            """);
                if (path.startsWith("/chart/listByDQ/902"))
                    return json.readTree(
                            """
                            {"dimensionList":[
                              {"id":"21","name":"创建时间","groupType":"d","deType":1,"summary":"count","sort":"none","extField":0},
                              {"id":"22","name":"用户类型","groupType":"d","deType":0,"summary":"count","sort":"none","extField":0},
                              {"id":"23","name":"手机号","groupType":"d","deType":0,"summary":"count","sort":"none","extField":0}],
                             "quotaList":[{"id":"-1","name":"记录数*","groupType":"q","deType":2,"summary":"count","sort":"none","extField":1}]}
                            """);
                if (path.startsWith("/chart/listByDQ/904"))
                    return json.readTree(
                            """
                            {"dimensionList":[
                              {"id":"41","name":"调用时间","groupType":"d","deType":1,"summary":"count","sort":"none","extField":0},
                              {"id":"42","name":"%s","groupType":"d","deType":0,"summary":"count","sort":"none","extField":0},
                              {"id":"43","name":"接口id","groupType":"d","deType":0,"summary":"count","sort":"none","extField":0}],
                             "quotaList":[{"id":"44","name":"%s","groupType":"q","deType":2,"summary":"sum","sort":"none","extField":0},
                              {"id":"-1","name":"记录数*","groupType":"q","deType":2,"summary":"count","sort":"none","extField":1}]}
                            """
                                    .formatted(
                                            renamed ? "调用状态" : "call_status",
                                            renamed ? "耗时" : "cost_ms"));
                return switch (path) {
                    case "/datasetTree/tree" -> json.createArrayNode();
                    case "/datasetTree/details/900", "/datasetTree/details/902" ->
                            json.createObjectNode().put("id", path.substring(path.length() - 3));
                    case "/datasetData/previewData" ->
                            sampled > 0
                                    ? sample(sampled)
                                    : json.readTree(
                                            blankFirst
                                                    ? """
                                                    {"data":{"fields":[{"name":"用户类型","dataeaseName":"f_t"}],
                                                     "data":[{"f_t":""},{"f_t":""},{"f_t":"外协"}]}}
                                                    """
                                                    : """
                                                    {"data":{"fields":[{"name":"用户类型","dataeaseName":"f_t"},{"name":"手机号","dataeaseName":"f_p"}],
                                                     "data":[{"f_t":"正式","f_p":"13800000000"},{"f_t":"外协","f_p":"13900000000"}]}}
                                                    """);
                    case "/chartData/getData" -> {
                        queries.add(node);
                        if (dataFails) throw new DatasetException("DataEase 超时", 504);
                        CountDownLatch until = hold;
                        if (until != null && node.toString().contains("__compare__"))
                            until.await(20, TimeUnit.SECONDS);
                        if (node.path("tableId").asText().equals(tooSlow))
                            throw new DatasetException("自助报表响应超时，请稍后重试", 502);
                        yield answer(node);
                    }
                    case "/dataVisualization/nameCheck" -> {
                        if (node.path("name").asText().equals(taken))
                            throw new DatasetException("DataEase 失败：名称已经存在", 400);
                        yield json.nullNode();
                    }
                    case "/dataVisualization/saveCanvas" -> {
                        if (saveFails != null) throw new DatasetException(saveFails, 502);
                        deleted = false;
                        stored = node.deepCopy();
                        stored.put("id", "555").put("pid", "0").put("status", 1);
                        stored.put("contentId", "v1");
                        yield json.getNodeFactory().textNode("555");
                    }
                    case "/dataVisualization/updateCanvas" -> {
                        for (String f :
                                List.of("name", "canvasStyleData", "componentData", "contentId"))
                            if (node.has(f)) stored.set(f, node.get(f));
                        // Like DataEase: stores the charts it is sent and leaves the others;
                        // publishing drops those that are no longer on the canvas.
                        var views =
                                (com.fasterxml.jackson.databind.node.ObjectNode)
                                        stored.path("canvasViewInfo");
                        node.path("canvasViewInfo")
                                .fields()
                                .forEachRemaining(v -> views.set(v.getKey(), v.getValue()));
                        List<String> ids = new ArrayList<>();
                        views.fieldNames().forEachRemaining(ids::add);
                        String canvas = stored.path("componentData").asText();
                        ids.stream().filter(v -> !canvas.contains(v)).forEach(views::remove);
                        yield json.nullNode();
                    }
                    case "/dataVisualization/updatePublishStatus" -> {
                        if (publishFails) throw new DatasetException("DataEase 忙", 502);
                        yield json.nullNode();
                    }
                    case "/dataVisualization/findById" -> {
                        if (deleted) throw new DatasetException("DataEase 失败：资源不存在或已经被删除...", 502);
                        yield stored;
                    }
                    case "/dataVisualization/checkCanvasChange" -> {
                        boolean other =
                                changedMeanwhile
                                        || !node.path("contentId").equals(stored.path("contentId"));
                        changedMeanwhile = false;
                        yield json.getNodeFactory().textNode(other ? "Repeat" : "Success");
                    }
                    default -> json.nullNode();
                };
            } catch (DatasetException e) {
                throw e;
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }

        private JsonNode sample(int n) {
            ObjectNode out = json.createObjectNode();
            ObjectNode data = out.putObject("data");
            data.putArray("fields").addObject().put("name", "用户类型").put("dataeaseName", "f_t");
            ArrayNode rows = data.putArray("data");
            List<String> of = kinds == null ? List.of("正式", "外协") : kinds;
            for (int i = 0; i < n; i++) rows.addObject().put("f_t", of.get(i % of.size()));
            return out;
        }

        /** Fields whose line DataEase leaves out without saying so. */
        volatile String leftOut;

        /** What an indicator trend asks for: a point per day for every measure and comparison. */
        private JsonNode lines(JsonNode view, ObjectNode out) {
            ArrayNode points = ((ObjectNode) out.path("data")).putArray("data");
            for (JsonNode one : view.path("yAxis")) {
                if (one.path("chartShowName").asText().equals(leftOut)) continue;
                boolean compared = one.path("chartShowName").asText().startsWith("__compare__");
                boolean share = one.path("name").asText().endsWith("率");
                for (int i = 24; i > 4; i--) {
                    ObjectNode p = points.addObject();
                    boolean weekend = i % 7 == 5 || i % 7 == 6;
                    p.put("name", "2026-12-%02d".formatted(i));
                    boolean zero = one.path("name").asText().equals(unused);
                    p.put(
                            "value",
                            zero ? 0 : compared ? 0.125 : share ? 0.9 : weekend ? 10 : 100 + i);
                    p.put("category", one.path("chartShowName").asText());
                    p.putArray("quotaList").addObject().put("id", one.path("id").asText());
                }
            }
            return out;
        }

        /** Rows by what is asked: a day per date, three kinds, or one number. */
        private JsonNode answer(JsonNode view) {
            ObjectNode out = json.createObjectNode();
            ObjectNode data = out.putObject("data");
            ArrayNode fields = data.putArray("fields");
            ArrayNode rows = data.putArray("tableRow");
            JsonNode x = view.path("xAxis");
            for (JsonNode f : List.of(x, view.path("yAxis")))
                for (JsonNode one : f)
                    fields.addObject()
                            .put("id", one.path("id").asText())
                            .put("name", one.path("name").asText())
                            .put("dataeaseName", "f" + one.path("id").asText());
            if (noData) return out;
            boolean date = x.path(0).path("deType").asInt() == 1;
            if (view.path("yAxis").findValuesAsText("chartShowName").stream()
                    .anyMatch(n -> n.startsWith("__compare__"))) return lines(view, out);
            int n = x.isEmpty() ? 1 : date ? 2 : drawn != null ? drawn.size() : groups;
            // Asked for its first day, the log goes back to the beginning of the year.
            boolean first = date && "asc".equals(x.path(0).path("sort").asText());
            for (int i = 0; i < n; i++) {
                ObjectNode row = rows.addObject();
                for (JsonNode one : x)
                    row.put(
                            "f" + one.path("id").asText(),
                            first
                                    ? "2026-01-0" + (2 + i)
                                    : date
                                            ? "2026-12-" + (24 - i)
                                            : i == 0 && blankFirst
                                                    ? ""
                                                    : drawn != null ? drawn.get(i) : "类别" + i);
                for (JsonNode one : view.path("yAxis"))
                    row.put(
                            "f" + one.path("id").asText(),
                            one.path("name").asText().equals(unused) ? 0 : 42 + i);
            }
            return out;
        }
    }

    @BeforeEach
    void twoPeopleInOneProject() {
        properties = new DataEaseProperties();
        properties.setEnabled(true);
        properties.setSaveMode("selfreport");
        properties.setDirectoryId("dir-1");
        properties.setTemplates("dataease/defaults-selfreport-20261219.json");
        properties.setOutlineWaitSeconds(5);
        client = new Server();
        login = new Login();
        store = new DataEaseOutlineStore.InMemory();
        var builder = new DataEaseCanvasBuilder(json, properties);
        dashboards =
                new DataEaseDashboardService(
                        client, builder, mock(KnowledgeBaseAccessService.class), json, login);
        outlines = new DataEaseOutlineService(dashboards, client, builder, store, json, CLOCK);
        tools = new DataEaseDashboardToolkit(dashboards, outlines, json);
        dashboards.remember("alice", new SelfReportIdentity("bi-alice", "de-alice"));
        dashboards.remember("bob", new SelfReportIdentity("bi-bob", "de-bob"));
        dashboards.bind("alice", "c1", List.of("900", "902"));
    }

    private RuntimeContext turn(String user, DataEaseTurn turn) {
        return RuntimeContext.builder()
                .userId(user)
                .sessionId("s")
                .put(DataEaseTurn.class, turn)
                .build();
    }

    private RuntimeContext turn() {
        return turn("alice", new DataEaseTurn("c1"));
    }

    private View rules() {
        return settled(outlines.start("alice", "c1", "rules", null));
    }

    /** What the page has a moment later, when the numbers were looked at. */
    private View settled(View v) {
        return outlines.check("alice", "c1", v.outline().version());
    }

    private DataEaseOutlineEdit edit(String text) {
        return DataEaseSpecReader.read(json, text, DataEaseOutlineEdit.class);
    }

    private static Item titled(View v, String title) {
        return v.outline().charts().stream()
                .filter(i -> i.title().equals(title))
                .findFirst()
                .orElseThrow();
    }

    private static Item first(View v, String type) {
        return v.outline().charts().stream()
                .filter(i -> i.type().equals(type))
                .findFirst()
                .orElseThrow();
    }

    private static void sees(String message, Runnable action) {
        assertThatThrownBy(action::run)
                .isInstanceOf(DatasetException.class)
                .hasMessageContaining(message);
    }

    private static int status(Runnable action) {
        try {
            action.run();
            return 200;
        } catch (DatasetException e) {
            return e.status();
        }
    }

    // ---- groups that follow one another ----

    @Test
    void aScaleIsShownInItsOrderAlsoWithWhatTheSampleDidNotShow() {
        List<String> all = List.of("0-1s", "1-2s", "2-5s", ">5s");
        client.sampled = 100;
        client.kinds = List.of(">5s", "0-1s", "1-2s");
        client.drawn = List.of("2-5s", "0-1s", ">5s", "1-2s");
        View v = rules();
        Item bar = by(v, "用户类型");
        assertThat(bar.type()).isEqualTo("bar");
        assertThat(bar.sort().inSequence()).isTrue();
        v = sorted(v, bar.id(), "记录数*", "desc");
        assertThat(v.outline().item(bar.id()).sort().order()).isEqualTo("desc");
        v = sorted(v, bar.id(), "用户类型", "sequence");
        assertThat(v.outline().item(bar.id()).sort().values()).isEqualTo(all);

        // On the dashboard it is the editor's own sort, and is read back as what it means.
        outlines.build("alice", "c1", v.outline().version());
        Item built = by(outlines.outline("alice", "c1"), "用户类型");
        assertThat(built.sort().inSequence()).isTrue();
        assertThat(built.sort().values()).isEqualTo(all);
        String id = built.viewId();
        assertThat(client.stored.path("canvasViewInfo").path(id).at("/xAxis/0/sort").asText())
                .isEqualTo("custom_sort");
        // The platform's own order is not spelled out to the assistant.
        assertThat(outlines.context("alice", new DataEaseTurn("c1")))
                .contains("sequence")
                .doesNotContain("\"values\"");

        // Only the first few: they have to be the largest, not whichever come first.
        outlines.edit("alice", "c1", change("{\"update\":[{\"id\":\"%s\",\"limit\":2}]}", id));
        JsonNode view = client.stored.path("canvasViewInfo").path(id);
        assertThat(view.path("resultCount").asInt()).isEqualTo(2);
        assertThat(view.at("/xAxis/0/sort").asText()).isEqualTo("none");
        assertThat(view.at("/yAxis/0/sort").asText()).isEqualTo("desc");
    }

    private static Item by(View v, String group) {
        return v.outline().charts().stream()
                .filter(i -> i.dimensions().contains(group))
                .findFirst()
                .orElseThrow();
    }

    private View sorted(View v, String id, String field, String order) {
        return settled(
                outlines.patch(
                        "alice",
                        "c1",
                        v.outline().version(),
                        edit(
                                "{\"update\":[{\"id\":\"%s\",\"sort\":{\"field\":\"%s\",\"order\":\"%s\"}}]}"
                                        .formatted(id, field, order))));
    }

    // ---- before there is a dashboard ----

    @Test
    void startsEmptyThenRulesFillOnlyWhatIsStillEmpty() {
        assertThat(outlines.outline("alice", "c1").outline()).isNull();
        View empty = outlines.start("alice", "c1", "empty", null);
        assertThat(empty.outline().version()).isEqualTo(1);
        assertThat(empty.outline().charts()).isEmpty();
        assertThat(empty.blocks()).hasSize(2);

        View one = outlines.start("alice", "c1", "rules", "902");
        assertThat(one.outline().of("902")).isNotEmpty();
        assertThat(one.outline().of("900")).isEmpty();
        View all = rules();
        assertThat(all.outline().of("902")).isEqualTo(one.outline().of("902"));
        assertThat(all.outline().of("900")).extracting(Item::type).contains("area");
        // Nothing left to fill: the same outline, not a new version.
        assertThat(rules().outline().version()).isEqualTo(all.outline().version());
        assertThat(client.calls)
                .doesNotContain("/dataVisualization/saveCanvas", "/dataVisualization/updateCanvas");
    }

    @Test
    void theCheckReadsFieldsAndASampleAndCountsNothing() throws Exception {
        // Both are looked at below, and either may be the last to be read.
        for (String id : List.of("900", "902"))
            for (int i = 0; i < 500; i++) {
                if (Boolean.TRUE.equals(outlines.profile("alice", id).get("complete"))) break;
                Thread.sleep(10);
            }
        assertThat(client.calls)
                .contains("/datasetData/previewData")
                .doesNotContain("/chartData/getData");
        Map<String, Object> log = outlines.profile("alice", "900");
        assertThat(log)
                .containsEntry("complete", true)
                .containsEntry("dateState", DataEaseDateLink.State.LINKABLE)
                .containsEntry("dateField", "操作时间")
                .doesNotContainKeys("rows", "latest", "slow");
        assertThat(outlines.profile("alice", "902"))
                .containsEntry("dateState", DataEaseDateLink.State.CREATED_ONLY);
        // People see what the fields are, with one value each, before they choose the dataset.
        assertThat(log.get("fields").toString())
                .contains("name=操作时间, type=日期", "name=模块名称, type=文本")
                .doesNotContain("记录数*");
        assertThat(outlines.profile("alice", "902").get("fields").toString())
                .contains("name=用户类型, type=文本, example=");
    }

    // ---- the first version ----

    @Test
    void theFirstVersionGetsAShortBriefAndLaterTurnsTheWholeSituation() {
        DataEaseTurn turn = new DataEaseTurn("c1", null, null, "看看");
        assertThat(outlines.first("alice", turn)).isTrue();
        assertThat(outlines.first("alice", new DataEaseTurn("c1", "c3", null, "看看"))).isFalse();
        assertThat(outlines.brief("alice", turn))
                .contains("「平台操作日志」", "「用户维表」", "分组：")
                .doesNotContain("现有的图", "现在能做");
        assertThat(outlines.brief("alice", new DataEaseTurn("c1", null, "902", "看看")))
                .doesNotContain("「平台操作日志」");
        rules();
        assertThat(outlines.first("alice", turn)).isFalse();
    }

    @Test
    void afterTwoRefusalsTheAssistantIsToldToStop() {
        String bad =
                "{\"charts\":[{\"dataset\":\"平台操作日志\",\"title\":\"x\",\"dimensions\":[\"没有这个\"],\"measures\":[{\"field\":\"记录数*\"}]}]}";
        RuntimeContext turn = turn("alice", new DataEaseTurn("c1", null, null, "看看"));
        assertThat(tools.propose(turn, bad)).startsWith("error:").doesNotContain("不要再提交");
        assertThat(tools.propose(turn, bad)).contains("已经试了 2 次，不要再提交");
        // Another question starts over.
        assertThat(tools.propose(turn("alice", new DataEaseTurn("c1", null, null, "再看看")), bad))
                .doesNotContain("不要再提交");
    }

    // ---- only datasets whose fields have Chinese names ----

    @Test
    void theListTellsWhichDatasetsCannotBePickedFromTheirFieldNamesAlone() {
        client.calls.clear();
        assertThat(outlines.names("alice", List.of("904", "902"), false).toString())
                .isEqualTo("[{id=904, foreign=[call_status, cost_ms]}, {id=902, foreign=[]}]");
        assertThat(client.calls)
                .contains("/chart/listByDQ/904/-1")
                .doesNotContain("/datasetData/previewData", "/chartData/getData");
        // Scrolling back asks nothing anew, people who renamed the fields do.
        outlines.names("alice", List.of("904"), false);
        assertThat(client.count("/chart/listByDQ/904/-1")).isEqualTo(1);
        client.renamed = true;
        assertThat(outlines.names("alice", List.of("904"), true).toString())
                .isEqualTo("[{id=904, foreign=[]}]");
        sees("没有这个数据集", () -> outlines.names("alice", List.of("903"), false));
        sees(
                "一次最多核对",
                () ->
                        outlines.names(
                                "alice",
                                java.util.stream.IntStream.range(0, 21)
                                        .mapToObj(String::valueOf)
                                        .toList(),
                                false));
        assertThat(outlines.names("alice", null, false)).isEmpty();
    }

    @Test
    void aDatasetThatAnswersSlowlyIsMarkedAndGetsFewerChartsNobodyAskedFor() {
        var turn = new DataEaseTurn("c1", null, null, "按这些数据集拟一份大纲。");
        assertThat(outlines.brief("alice", turn)).doesNotContain("取数很慢");
        client.tookLong = "900";
        assertThat(outlines.names("alice", List.of("900", "902"), false).toString())
                .isEqualTo("[{id=900, foreign=[], slow=true}, {id=902, foreign=[]}]");
        assertThat(outlines.profile("alice", "900")).containsEntry("slow", true);
        assertThat(outlines.profile("alice", "902")).doesNotContainKey("slow");
        assertThat(outlines.brief("alice", turn))
                .containsOnlyOnce("取数很慢")
                .contains("只写 2 张图；问到的照写");
        var made = rules().outline();
        assertThat(made.of("900")).hasSize(2);
    }

    @Test
    void aDatasetWithOtherFieldNamesCannotBePickedByAnyWay() {
        sees(
                "「接口调用记录」有 2 个字段不是中文名：call_status、cost_ms",
                () -> outlines.bind("alice", "c3", List.of("900", "904"), null));
        assertThat(dashboards.session("alice", "c3")).isNull();
        // The names may have been read before somebody changed them.
        client.renamed = true;
        assertThat(outlines.bind("alice", "c3", List.of("900", "904"), null).datasets()).hasSize(2);
    }

    @Test
    void whatADraftHasUsedSoFarStaysUsable() {
        dashboards.bind("alice", "c4", List.of("904"));
        assertThat(outlines.bind("alice", "c4", List.of("904", "900"), null).datasets()).hasSize(2);
        // Taken out, it is a new choice like any other.
        outlines.bind("alice", "c4", List.of("900"), null);
        sees("不是中文名", () -> outlines.bind("alice", "c4", List.of("900", "904"), null));
    }

    @Test
    void aDatasetSaysWhatCouldBeAskedAboutIt() {
        assertThat(outlines.profile("alice", "900").get("asks").toString()).contains("每天的平台操作次数");
        assertThat(outlines.profile("alice", "904"))
                .containsEntry("foreign", List.of("call_status", "cost_ms"));
        assertThat(outlines.profile("alice", "904").get("fields").toString())
                .contains("name=cost_ms, type=整数, number=true");
    }

    @Test
    void aMostlyEmptyFieldIsMarkedAndNotPickedByRules() {
        client.blankFirst = true;
        View v = rules();
        assertThat(v.outline().of("902"))
                .isNotEmpty()
                .noneMatch(i -> i.dimensions().contains("用户类型") && !i.type().startsWith("table"));
        assertThat(v.blocks().get(1).get("dimensions").toString())
                .contains("name=用户类型, date=false, values=1, sparse=true");
        assertThat(outlines.context("alice", new DataEaseTurn("c1", null, "902")))
                .contains("多数行为空");
    }

    @Test
    void aFailingCheckOnlyLeavesAnswersOpen() {
        client.dataFails = true;
        View v = rules();
        assertThat(v.outline().charts()).isNotEmpty();
        assertThat(outlines.context("alice", new DataEaseTurn("c1"))).contains("「平台操作日志」");
    }

    @Test
    void aChangeNeedsTheVersionTheUserWasLookingAt() {
        View v = rules();
        int seen = v.outline().version();
        String id = v.outline().charts().get(0).id();
        View next =
                outlines.patch("alice", "c1", seen, edit("{\"remove\":[\"%s\"]}".formatted(id)));
        assertThat(next.outline().version()).isEqualTo(seen + 1);
        assertThat(status(() -> outlines.patch("alice", "c1", seen, edit("{\"title\":\"旧\"}"))))
                .isEqualTo(409);
        assertThat(status(() -> outlines.build("alice", "c1", seen))).isEqualTo(409);

        View back = outlines.undo("alice", "c1", seen + 1);
        assertThat(back.outline().charts()).isEqualTo(v.outline().charts());
        assertThat(back.outline().version()).isEqualTo(seen + 2);
        // Undo goes on to the step before, not back and forth.
        assertThat(outlines.undo("alice", "c1", seen + 2).outline().charts()).isEmpty();
    }

    @Test
    void theLastTwentyVersionsAreKept() {
        View v = rules();
        for (int i = 0; i < 25; i++)
            v =
                    outlines.patch(
                            "alice",
                            "c1",
                            v.outline().version(),
                            edit("{\"title\":\"第%d版\"}".formatted(i)));
        assertThat(store.version("alice", "c1", 1)).isNull();
        assertThat(store.version("alice", "c1", v.outline().version() - 19)).isNotNull();
    }

    // ---- slow datasets, and figures that say nothing ----

    /** Its charts are drawn up all the same, as they were written. */
    @Test
    void aSlowDatasetStillGetsItsCharts() {
        List<Item> quick = rules().outline().of("900");
        dashboards.bind("alice", "c2", List.of("900", "902"));
        client.tooSlow = "900";
        View v = outlines.start("alice", "c2", "rules", null);
        assertThat(v.outline().of("900")).extracting(Item::title).isNotEmpty();
        assertThat(v.outline().of("900")).hasSameSizeAs(quick);
    }

    /**
     * How many rows a dataset has is nobody's business here: choosing datasets and drawing up an
     * outline count nothing but what a chart shows, and that within the page's days.
     */
    @Test
    void anOutlineIsMadeWithoutCountingADataset() {
        View v = rules();
        outlines.values("alice", "902", "用户类型");
        outlines.context("alice", new DataEaseTurn("c1"));
        assertThat(v.outline().charts()).isNotEmpty().allMatch(Item::dateFilter);
        for (JsonNode q : client.queries) {
            boolean counts = !q.path("yAxis").isEmpty();
            boolean within = !q.at("/chartExtRequest/filter").isEmpty();
            assertThat(!counts || within).as(q.toString()).isTrue();
            assertThat(q.at("/customAttr/basicStyle/tablePageMode").asText())
                    .as("a paged table counts its rows")
                    .isNotEqualTo(q.path("type").asText().startsWith("table") ? "page" : "");
        }
    }

    /** The sample cannot tell how many groups there are; the chart's own numbers do. */
    @Test
    void aPieThatTurnsOutToHaveTooManyPartsBecomesARanking() {
        client.sampled = 100;
        client.groups = 14;
        View v = rules();
        assertThat(v.outline().charts()).noneMatch(i -> i.type().startsWith("pie"));
        Item ranked =
                v.outline().charts().stream()
                        .filter(i -> i.dimensions().contains("用户类型"))
                        .findFirst()
                        .orElseThrow();
        assertThat(ranked.type()).isEqualTo("bar-horizontal");
        assertThat(ranked.title()).doesNotContain("占比").contains("前 10");
        assertThat(ranked.limit()).isEqualTo(10);
        assertThat(v.outline().notes())
                .anyMatch(n -> n.contains("改用条形图") && n.contains("「用户类型」有 14 种"));
    }

    /** Six in the sample may be two hundred: only the chart's own numbers say how many there are. */
    @Test
    void aRankingOnlyClaimsToBeTheFirstTenWhenThereAreMore() {
        client.sampled = 6;
        client.groups = 210;
        assertThat(rules().outline().charts())
                .filteredOn(i -> i.type().startsWith("bar"))
                .isNotEmpty()
                .allMatch(i -> i.limit() == 10 && i.title().contains("前 10"));
    }

    /** The limit stays all the same, as next month there may be more. */
    @Test
    void aRankingOfAllThereAreDoesNotSayFirstTen() {
        client.sampled = 6;
        client.groups = 8;
        assertThat(rules().outline().charts())
                .filteredOn(i -> i.type().startsWith("bar"))
                .isNotEmpty()
                .allMatch(i -> i.limit() == 10 && !i.title().contains("前 10"));
    }

    @Test
    void aPieOfAFewPartsStaysOne() {
        client.sampled = 100;
        assertThat(rules().outline().charts()).anyMatch(i -> i.type().startsWith("pie"));
    }

    @Test
    void theAssistantIsToldHowEachChartsReadEnded() {
        View v = rules();
        String id = first(v, "area").id();
        assertThat(outlines.context("alice", new DataEaseTurn("c1"))).doesNotContain("取数超时");
        client.tooSlow = "900";
        assertThat(outlines.chartData("alice", "c1", id, null, null)).containsEntry("late", true);
        assertThat(outlines.context("alice", new DataEaseTurn("c1")))
                .contains("取数超时：数据集查询太慢", "和日期、字段、图的设置都无关");
        client.tooSlow = null;
        outlines.chartData("alice", "c1", id, null, null);
        assertThat(outlines.context("alice", new DataEaseTurn("c1")))
                .doesNotContain("取数超时")
                .contains("有数据，2 行");
    }

    @Test
    void afterwardsTheAssistantIsToldTheSame() {
        View v = rules();
        outlines.build("alice", "c1", v.outline().version());
        String id = null;
        for (JsonNode view : client.stored.path("canvasViewInfo"))
            if (view.path("type").asText().equals("area")
                    && view.path("tableId").asText().equals("900")) id = view.path("id").asText();
        client.tooSlow = "900";
        assertThat(dashboards.chartData("alice", "c1", id, null, null)).containsKey("error");
        assertThat(outlines.context("alice", new DataEaseTurn("c1"))).contains("取数超时：数据集查询太慢");
    }

    @Test
    void aFigureThatIsAlwaysZeroIsLeftOutOfANewPageButNotWhenAskedFor() throws Exception {
        client.unused = "操作人ID";
        client.people = true;
        View v = rules();
        Item top = first(v, "indicator-trend");
        assertThat(top.measures()).extracting(m -> m.field()).containsExactly("记录数*");
        assertThat(v.outline().notes()).anyMatch(n -> n.contains("全是 0") && n.contains("没有放进"));

        // Somebody adds it by hand: it stays, with a word about it.
        View changed =
                outlines.patch(
                        "alice",
                        "c1",
                        v.outline().version(),
                        edit(
                                """
                                {"update":[{"id":"%s","measures":[{"field":"记录数*","agg":"count"},{"field":"操作人ID","agg":"count_distinct"}]}]}
                                """
                                        .formatted(top.id())));
        changed = settled(changed);
        assertThat(changed.outline().item(top.id()).measures()).hasSize(2);
        assertThat(changed.outline().notes()).anyMatch(n -> n.contains("全是 0，字段可能没有填"));
    }

    /** People see the charts first; what the numbers tell about them comes after. */
    @Test
    void anOutlineIsThereBeforeItsNumbersAre() throws Exception {
        client.unused = "操作人ID";
        client.people = true;
        client.hold = new CountDownLatch(1);
        View shown = outlines.start("alice", "c1", "rules", null);
        assertThat(first(shown, "indicator-trend").measures()).hasSize(2);
        assertThat(shown.outline().notes()).noneMatch(n -> n.contains("全是 0"));
        // Nobody has to wait for the look before going on.
        String area = first(shown, "area").id();
        View renamed =
                outlines.patch(
                        "alice",
                        "c1",
                        shown.outline().version(),
                        edit("{\"update\":[{\"id\":\"%s\",\"title\":\"走势\"}]}".formatted(area)));
        client.hold.countDown();
        // The page asks about what it has; an older version is no longer looked at.
        assertThat(settled(shown).outline()).isEqualTo(renamed.outline());
        View seen = settled(renamed);
        assertThat(seen.outline().version()).isEqualTo(renamed.outline().version() + 1);
        assertThat(first(seen, "indicator-trend").measures())
                .extracting(m -> m.field())
                .containsExactly("记录数*");
        assertThat(seen.outline().item(area).title()).isEqualTo("走势");
        assertThat(settled(seen).outline()).isEqualTo(seen.outline());

        // A click on the version before the look still counts, and undo skips what the look did.
        View again =
                outlines.patch(
                        "alice",
                        "c1",
                        renamed.outline().version(),
                        edit("{\"update\":[{\"id\":\"%s\",\"title\":\"变化\"}]}".formatted(area)));
        assertThat(again.outline().item(area).title()).isEqualTo("变化");
        View back = outlines.undo("alice", "c1", again.outline().version());
        assertThat(back.outline().item(area).title()).isEqualTo("走势");
        assertThat(
                        outlines.undo("alice", "c1", back.outline().version())
                                .outline()
                                .item(area)
                                .title())
                .isNotEqualTo("走势");
        // Somebody else's conversation is nobody's to look at.
        sees("对话", () -> outlines.check("bob", "c1", back.outline().version()));
    }

    /** Whether there is anything to compare with is only known once the numbers are there. */
    @Test
    void aComparisonThatCouldNotBeCheckedYetIsSaid() throws Exception {
        View v = rules();
        Item top = first(v, "indicator-trend");
        client.tooSlow = "900";
        View changed =
                outlines.patch(
                        "alice",
                        "c1",
                        v.outline().version(),
                        edit(
                                "{\"update\":[{\"id\":\"%s\",\"compares\":[\"day_mom\",\"year_yoy\"]}]}"
                                        .formatted(top.id())));
        changed = settled(changed);
        assertThat(changed.outline().item(top.id()).trend().compares())
                .containsExactly("day_mom", "year_yoy");
        assertThat(changed.outline().notes())
                .anyMatch(n -> n.contains("年同比还没有核对") && !n.contains("日环比"));
    }

    /** In every kind of chart, on the outline and on the dashboard; clicking is not held up. */
    @Test
    void theAssistantIsToldWhenAFigureItAddsIsAlwaysZero() throws Exception {
        client.unused = "操作人ID";
        client.people = true;
        View v = rules();
        String id = first(v, "area").id();
        String add =
                """
                {"update":[{"id":"%s","measures":[{"field":"记录数*","agg":"count"},{"field":"操作人ID","agg":"count_distinct","label":"使用人数"}]}]}
                """;
        DataEaseTurn said = new DataEaseTurn("c1", null, null, "加上使用人数");
        var told = tools.editOutline(turn("alice", said), add.formatted(id));
        // The chart is on the page before anybody knows what its numbers are.
        assertThat(told.toString()).contains("使用人数").doesNotContain("全是 0");
        assertThat(settled(outlines.outline("alice", "c1")).outline().notes())
                .anyMatch(n -> n.contains("使用人数全是 0，字段可能没有填"));

        outlines.patch(
                "alice",
                "c1",
                outlines.outline("alice", "c1").outline().version(),
                edit(
                        "{\"update\":[{\"id\":\"%s\",\"measures\":[{\"field\":\"记录数*\",\"agg\":\"count\"}]}]}"
                                .formatted(id)));
        outlines.build("alice", "c1", outlines.outline("alice", "c1").outline().version());
        String view = null;
        for (JsonNode one : client.stored.path("canvasViewInfo"))
            if (one.path("type").asText().equals("area")
                    && one.path("tableId").asText().equals("900")) view = one.path("id").asText();
        told = tools.edit(turn("alice", said), add.formatted(view));
        assertThat(told.toString()).contains("使用人数全是 0，字段可能没有填");
    }

    // ---- preview ----

    @Test
    @SuppressWarnings("unchecked")
    void thePreviewShowsTheOutlinesChartsWithRealDataAndSavesNothing() {
        View v = rules();
        Map<String, Object> page = outlines.render("alice", "c1", null, null);
        List<Map<String, Object>> charts =
                ((List<Map<String, Object>>) page.get("blocks"))
                        .stream()
                                .map(b -> (Map<String, Object>) b.get("chart"))
                                .filter(Objects::nonNull)
                                .toList();
        assertThat(charts)
                .extracting(c -> c.get("viewId"))
                .containsExactlyInAnyOrderElementsOf(
                        v.outline().charts().stream().map(i -> (Object) i.id()).toList());
        // The key figures were looked at already, to see how their numbers are written, and so were
        // the comparisons, for the number of their groups.
        assertThat(charts)
                .allMatch(
                        c ->
                                List.of("area", "indicator").contains(c.get("type"))
                                        == Boolean.TRUE.equals(c.get("pending")));

        String id = first(v, "area").id();
        client.queries.clear();
        Map<String, Object> data = outlines.chartData("alice", "c1", id, null, null);
        assertThat((List<?>) data.get("rows")).isNotEmpty();
        // DataEase only answers for numeric chart ids.
        assertThat(client.queries)
                .singleElement()
                .satisfies(q -> assertThat(q.path("id").asText()).matches("\\d+"));

        // A new title asks nothing again; the data comes with the layout.
        outlines.patch(
                "alice",
                "c1",
                v.outline().version(),
                edit("{\"update\":[{\"id\":\"%s\",\"title\":\"换个名字\"}]}".formatted(id)));
        outlines.chartData("alice", "c1", id, null, null);
        assertThat(client.queries).hasSize(1);
        assertThat(client.count("/dataVisualization/saveCanvas")).isZero();
        assertThat(status(() -> outlines.chartData("alice", "c1", "c99", null, null)))
                .isEqualTo(404);
    }

    @Test
    void aFailedReadIsTriedAgain() {
        View v = rules();
        String id = first(v, "area").id();
        client.dataFails = true;
        assertThat(outlines.chartData("alice", "c1", id, null, null)).containsKey("error");
        client.dataFails = false;
        assertThat(outlines.chartData("alice", "c1", id, null, null)).doesNotContainKey("error");
    }

    // ---- making the dashboard ----

    @Test
    void theDashboardIsWhatThePreviewShowed() throws Exception {
        View v = rules();
        Map<String, Object> preview = outlines.render("alice", "c1", null, null);
        var built = outlines.build("alice", "c1", v.outline().version());
        assertThat(built.dashboardId()).isEqualTo("555");
        assertThat(built.problems()).isEmpty();

        DataEaseOutline done = outlines.outline("alice", "c1").outline();
        assertThat(done.status()).isEqualTo(Status.BUILT);
        for (Item i : done.charts()) {
            JsonNode view = client.stored.path("canvasViewInfo").path(i.viewId());
            assertThat(view.path("title").asText()).isEqualTo(i.title());
            assertThat(view.path("type").asText()).isEqualTo(i.type());
            assertThat(view.path("tableId").asText()).isEqualTo(i.dataset());
        }
        Map<String, Object> page = dashboards.render("alice", "c1", null, null, false);
        assertThat(places(page)).isEqualTo(places(preview));
    }

    /** The dashboard is there: whether its comparisons come back whole is found out meanwhile. */
    @Test
    void nobodyWaitsForTheCheckOfAFinishedDashboard() throws Exception {
        View v = rules();
        client.hold = new CountDownLatch(1);
        client.leftOut = "__compare__month_yoy__-1";
        var built = outlines.build("alice", "c1", v.outline().version());
        assertThat(built.dashboardId()).isEqualTo("555");
        assertThat(built.checking()).isTrue();
        assertThat(built.problems()).isEmpty();
        assertThat(outlines.making("alice", "c1"))
                .containsEntry("stage", null)
                .containsEntry("checking", true)
                .containsEntry("problems", List.of());
        // Nobody else learns about it.
        assertThat(outlines.making("bob", "c1")).containsEntry("checking", false);
        // Changes need not wait for it either.
        String table = first(outlines.outline("alice", "c1"), "area").viewId();
        outlines.edit("alice", "c1", change("{\"remove\":[\"%s\"]}", table));

        client.hold.countDown();
        for (int i = 0; i < 200 && checking(); i++) Thread.sleep(50);
        assertThat(checking()).isFalse();
        assertThat(outlines.making("alice", "c1").get("problems"))
                .asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.list(String.class))
                .singleElement()
                .asString()
                .contains("没有取到数", "可能显示错位");
        outlines.delete("alice", "c1");
        assertThat(outlines.making("alice", "c1")).containsEntry("problems", List.of());
    }

    private boolean checking() {
        return Boolean.TRUE.equals(outlines.making("alice", "c1").get("checking"));
    }

    /** Numbers read for the preview hold for the dashboard, and a change concerns its own chart. */
    @Test
    void onlyAChangedChartAsksForItsDataAgain() {
        // Both have to mean the same day by "the last 30 days".
        outlines =
                new DataEaseOutlineService(
                        dashboards,
                        client,
                        new DataEaseCanvasBuilder(json, properties),
                        store,
                        json);
        client.sampled = 6;
        client.groups = 210;
        View v = rules();
        var preview = keys(outlines.render("alice", "c1", null, null));
        String area = first(v, "area").id();
        outlines.chartData("alice", "c1", area, null, null);
        outlines.build("alice", "c1", v.outline().version());
        var before = keys(dashboards.render("alice", "c1", null, null, false));
        assertThat(before.values()).containsExactlyInAnyOrderElementsOf(preview.values());
        // The page does not read them again, so the assistant knows them from the preview.
        assertThat(outlines.context("alice", new DataEaseTurn("c1"))).contains("有数据，2 行");

        String bar = first(outlines.outline("alice", "c1"), "bar-horizontal").viewId();
        outlines.edit("alice", "c1", change("{\"update\":[{\"id\":\"%s\",\"limit\":5}]}", bar));
        var after = keys(dashboards.render("alice", "c1", null, null, false));
        assertThat(after.keySet()).isEqualTo(before.keySet());
        assertThat(after.keySet().stream().filter(k -> !after.get(k).equals(before.get(k))))
                .containsExactly(bar);
        dashboards.undo("alice", "c1");
        assertThat(keys(dashboards.render("alice", "c1", null, null, false))).isEqualTo(before);
    }

    /** The page shows a change while it is being saved, and nothing is written for that. */
    @Test
    void aChangeIsShownBeforeItIsSaved() throws Exception {
        client.sampled = 6;
        View v = rules();
        outlines.build("alice", "c1", v.outline().version());
        View built = outlines.outline("alice", "c1");
        String area = first(built, "area").viewId();
        String bar =
                built.outline().charts().stream()
                        .filter(i -> i.dimensions().contains("用户类型"))
                        .findFirst()
                        .orElseThrow()
                        .viewId();
        JsonNode before = client.stored.deepCopy();
        int asked = client.queries.size();
        Map<String, Object> shown =
                trial(
                        "{\"update\":[{\"id\":\"%s\",\"limit\":5,\"type\":\"bar-horizontal\"}]}",
                        bar);
        Map<?, ?> changed = chart(shown, bar);
        assertThat(changed.get("type")).isEqualTo("bar-horizontal");
        assertThat((List<?>) changed.get("rows")).isNotEmpty();
        assertThat(changed.containsKey("pending")).isFalse();
        // The others keep the numbers the page has.
        assertThat(chart(shown, area).get("same")).isEqualTo(true);
        // Once to settle the change and once to draw it.
        int drawn = client.queries.size();
        assertThat(drawn).isBetween(asked + 1, asked + 2);
        assertThat(client.stored).isEqualTo(before);

        // Another look asks for nothing at all.
        shown = trial("{\"update\":[{\"id\":\"%s\",\"color\":\"红色\",\"places\":1}]}", area);
        assertThat(chart(shown, area).get("same")).isEqualTo(true);
        assertThat(chart(shown, area).get("formats").toString()).contains("places=1");
        assertThat(client.queries.size()).isEqualTo(drawn);
        assertThat(client.stored).isEqualTo(before);

        // What cannot be done is refused here as well, and others have no page to try it on.
        sees("不在当前仪表盘中", () -> trial("{\"update\":[{\"id\":\"nope\",\"type\":\"line\"}]}"));
        sees(
                "对话",
                () ->
                        outlines.trial(
                                "bob", "c1", "{\"title\":\"x\"}", null, null, null, null, null));
    }

    private Map<String, Object> trial(String text, Object... args) {
        return outlines.trial("alice", "c1", text.formatted(args), null, null, null, null, null);
    }

    private static Map<?, ?> chart(Map<String, Object> page, String id) {
        return ((List<?>) page.get("blocks"))
                .stream()
                        .map(b -> ((Map<?, ?>) b).get("chart"))
                        .filter(c -> c instanceof Map<?, ?> m && id.equals(m.get("viewId")))
                        .map(c -> (Map<?, ?>) c)
                        .findFirst()
                        .orElseThrow();
    }

    @SuppressWarnings("unchecked")
    private static Map<Object, Object> keys(Map<String, Object> page) {
        Map<Object, Object> out = new LinkedHashMap<>();
        for (Map<String, Object> b : (List<Map<String, Object>>) page.get("blocks"))
            if (b.get("chart") instanceof Map<?, ?> c) out.put(c.get("viewId"), c.get("key"));
        return out;
    }

    @SuppressWarnings("unchecked")
    private static List<List<Object>> places(Map<String, Object> page) {
        return ((List<Map<String, Object>>) page.get("blocks"))
                .stream()
                        .map(
                                b ->
                                        Arrays.asList(
                                                b.get("kind"),
                                                b.get("x"),
                                                b.get("y"),
                                                b.get("w"),
                                                b.get("h")))
                        .toList();
    }

    @Test
    void askingTwiceMakesOneDashboard() throws Exception {
        int version = rules().outline().version();
        CountDownLatch go = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var a =
                    pool.submit(
                            () -> {
                                go.await();
                                return outlines.build("alice", "c1", version);
                            });
            var b =
                    pool.submit(
                            () -> {
                                go.await();
                                return outlines.build("alice", "c1", version);
                            });
            go.countDown();
            assertThat(a.get(30, TimeUnit.SECONDS).dashboardId())
                    .isEqualTo(b.get(30, TimeUnit.SECONDS).dashboardId());
        } finally {
            pool.shutdownNow();
        }
        assertThat(client.count("/dataVisualization/saveCanvas")).isEqualTo(1);
    }

    @Test
    void aBuildThatDidNotFinishIsFinishedOnTheSameDashboard() {
        int version = rules().outline().version();
        client.publishFails = true;
        assertThatThrownBy(() -> outlines.build("alice", "c1", version))
                .isInstanceOf(DatasetException.class)
                .hasMessageContaining("已经保存到自助报表，但没有发布成功：DataEase 忙。再点一次会接着做");
        assertThat(outlines.making("alice", "c1")).containsEntry("stage", null);
        client.publishFails = false;
        assertThat(outlines.build("alice", "c1", version).dashboardId()).isEqualTo("555");
        assertThat(client.count("/dataVisualization/saveCanvas")).isEqualTo(1);
        assertThat(outlines.outline("alice", "c1").outline().status()).isEqualTo(Status.BUILT);
    }

    /** Name and directory are settled when people publish, not when they pick datasets. */
    @Test
    void theNameAndTheDirectoryAreChosenOnPublishing() {
        int version = rules().outline().version();
        client.taken = "平台使用";
        assertThat(dashboards.naming("alice", "c1", " 平台使用 "))
                .containsEntry("name", "平台使用")
                .containsEntry("savedAs", "平台使用（2）");
        assertThat(dashboards.naming("alice", "c1", "别的名字")).containsEntry("savedAs", "别的名字");
        sees("请填写仪表盘名称", () -> dashboards.naming("alice", "c1", " "));
        sees("没有这个目录", () -> outlines.build("alice", "c1", version, "平台使用", "dir-9"));
        assertThat(client.count("/dataVisualization/saveCanvas")).isZero();

        var made = outlines.build("alice", "c1", version, "平台使用", "dir-1");
        assertThat(made.dashboardName()).isEqualTo("平台使用（2）");
        assertThat(dashboards.session("alice", "c1").directoryName()).isEqualTo("默认目录");
        assertThat(client.last("/dataVisualization/saveCanvas").at("/parentIds/0").asText())
                .isEqualTo("dir-1");
        assertThat(outlines.outline("alice", "c1").outline().title()).isEqualTo("平台使用");
        // The check reads what a background read may have fetched already, so it is not always
        // seen.
        assertThat(client.stages).contains("save", "publish");
        assertThat(outlines.making("alice", "c1")).containsEntry("stage", null);
    }

    @Test
    void aSaveThatIsRefusedSaysThatNothingWasWritten() {
        int version = rules().outline().version();
        client.saveFails = "DataEase 失败：数据库忙";
        sees("还没有写入自助报表：DataEase 失败：数据库忙", () -> outlines.build("alice", "c1", version));
        // No answer in time says nothing about what was written.
        client.saveFails = "自助报表响应超时，请稍后重试";
        sees("不确定有没有存进去", () -> outlines.build("alice", "c1", version));
        client.saveFails = null;
        assertThat(outlines.build("alice", "c1", version).problems()).isEmpty();
    }

    @Test
    void anEmptyOutlineMakesNoDashboard() {
        View v = outlines.start("alice", "c1", "empty", null);
        sees("还没有图", () -> outlines.build("alice", "c1", v.outline().version()));
        assertThat(client.count("/dataVisualization/saveCanvas")).isZero();
    }

    @Test
    void aDashboardDeletedInSelfReportCanBeMadeAgainFromTheOutline() {
        int version = rules().outline().version();
        outlines.build("alice", "c1", version);
        client.deleted = true;
        View v = outlines.patch("alice", "c1", version, edit("{\"title\":\"再来一张\"}"));
        assertThat(v.outline().status()).isEqualTo(Status.DRAFT);
        assertThat(v.built()).isFalse();
        outlines.build("alice", "c1", v.outline().version());
        assertThat(client.count("/dataVisualization/saveCanvas")).isEqualTo(2);
        assertThat(client.stored.path("name").asText()).isEqualTo("再来一张");
    }

    @Test
    void startingAgainAfterTheDashboardWasDeletedOpensTheSameOutline() {
        View before = rules();
        outlines.build("alice", "c1", before.outline().version());
        client.deleted = true;
        View v = outlines.start("alice", "c1", "empty", null);
        assertThat(v.built()).isFalse();
        assertThat(v.outline().charts()).hasSameSizeAs(before.outline().charts());
        // It stays open when the page is loaded again.
        assertThat(outlines.outline("alice", "c1").built()).isFalse();
        assertThat(outlines.outline("alice", "c1").outline().version())
                .isEqualTo(v.outline().version());
    }

    // ---- afterwards ----

    @Test
    void aDashboardFromBeforeThereWereOutlinesStillOpensAndChanges() {
        View v = rules();
        outlines.build("alice", "c1", v.outline().version());
        String chart = outlines.outline("alice", "c1").outline().charts().get(0).viewId();
        store.delete("alice", "c1");

        View old = outlines.outline("alice", "c1");
        assertThat(old.built()).isTrue();
        assertThat(old.outline()).isNull();
        var edited =
                outlines.edit(
                        "alice",
                        "c1",
                        DataEaseSpecReader.read(
                                json,
                                "{\"update\":[{\"id\":\"%s\",\"title\":\"新标题\"}]}".formatted(chart),
                                DataEaseDashboardEdit.class));
        assertThat(edited.changed()).singleElement().asString().contains("标题改为「新标题」");
        dashboards.undo("alice", "c1");
        assertThat(client.stored.path("canvasViewInfo").path(chart).path("title").asText())
                .isNotEqualTo("新标题");
    }

    @Test
    void afterwardsOnlyTheNamedChartOfTheDashboardChanges() {
        View v = rules();
        outlines.build("alice", "c1", v.outline().version());
        DataEaseOutline done = outlines.outline("alice", "c1").outline();
        Item total = done.of("902").stream().filter(Item::kpi).findFirst().orElseThrow();
        ObjectNode before = client.stored.deepCopy();
        sees(
                "现在修改的是仪表盘本身",
                () -> outlines.patch("alice", "c1", done.version(), edit("{\"title\":\"x\"}")));

        // The total becomes what is new, in name as well: the outline's rules still hold.
        var edited =
                outlines.edit(
                        "alice",
                        "c1",
                        DataEaseSpecReader.read(
                                json,
                                "{\"update\":[{\"id\":\"%s\",\"dateFilter\":true}]}"
                                        .formatted(total.viewId()),
                                DataEaseDashboardEdit.class));
        assertThat(edited.changed()).isNotEmpty();
        assertThat(client.stored.path("canvasViewInfo").path(total.viewId()).path("title").asText())
                .isEqualTo("新增用户数");
        for (Item i : done.charts())
            if (!i.id().equals(total.id()))
                assertThat(client.stored.path("canvasViewInfo").path(i.viewId()))
                        .isEqualTo(before.path("canvasViewInfo").path(i.viewId()));
        // What would mislead is refused here too, and nothing is saved.
        ObjectNode saved = client.stored.deepCopy();
        Item trend =
                done.of("900").stream()
                        .filter(i -> "area".equals(i.type()))
                        .findFirst()
                        .orElseThrow();
        sees(
                "不能只显示前几个",
                () ->
                        outlines.edit(
                                "alice",
                                "c1",
                                DataEaseSpecReader.read(
                                        json,
                                        "{\"update\":[{\"id\":\"%s\",\"limit\":5}]}"
                                                .formatted(trend.viewId()),
                                        DataEaseDashboardEdit.class)));
        assertThat(client.stored).isEqualTo(saved);
    }

    /** "只看外协": neither the page nor a chart goes on promising the others. */
    @Test
    void titlesFollowWhatTheWholeDashboardIsAboutNow() throws Exception {
        dashboards.bind("alice", "c2", List.of("902"));
        View v = outlines.start("alice", "c2", "empty", null);
        v =
                outlines.patch(
                        "alice",
                        "c2",
                        v.outline().version(),
                        edit(
                                """
                                {"title":"正式与外协人员概况","add":[
                                 {"dataset":"用户维表","type":"line","title":"每日新增正式与外协人数","dimensions":["创建时间"],"granularity":"day",
                                  "measures":[{"field":"记录数*","agg":"count"}]},
                                 {"dataset":"用户维表","type":"bar","title":"每周正式与外协人数","dimensions":["创建时间"],"granularity":"week",
                                  "measures":[{"field":"记录数*","agg":"count"}]}]}\
                                """));
        outlines.build("alice", "c2", v.outline().version());
        List<Item> charts = outlines.outline("alice", "c2").outline().charts();
        String one = charts.get(0).viewId();
        String two = charts.get(1).viewId();
        String only = "\"filter\":[{\"field\":\"用户类型\",\"op\":\"in\",\"values\":[\"外协\"]}]";

        outlines.edit("alice", "c2", change("{\"update\":[{\"id\":\"%s\",%s}]}", one, only));
        assertThat(client.stored.path("name").asText()).isEqualTo("正式与外协人员概况");
        assertThat(client.stored.at("/canvasViewInfo/" + one + "/title").asText())
                .startsWith("每日新增外协人数")
                .doesNotContain("正式");
        assertThat(client.stored.at("/canvasViewInfo/" + two + "/title").asText())
                .contains("正式与外协人数");

        var done =
                outlines.edit(
                        "alice", "c2", change("{\"update\":[{\"id\":\"%s\",%s}]}", two, only));
        assertThat(client.stored.path("name").asText()).isEqualTo("外协人员概况");
        assertThat(client.stored.path("componentData").asText())
                .contains("外协人员概况")
                .doesNotContain("正式与外协人员概况");
        assertThat(done.changed().toString()).contains("「外协人员概况」");

        String all = "\"filter\":[]";
        var wide =
                outlines.edit(
                        "alice",
                        "c2",
                        change(
                                "{\"update\":[{\"id\":\"%s\",%s},{\"id\":\"%s\",%s}]}",
                                one, all, two, all));
        assertThat(client.stored.path("name").asText()).isEqualTo("外协人员概况");
        assertThat(wide.notes().toString()).contains("页面标题「外协人员概况」没有跟着改");
        dashboards.undo("alice", "c2");
        sees(
                "写在最外层的 title",
                () ->
                        outlines.edit(
                                "alice",
                                "c2",
                                change(
                                        "{\"update\":[{\"id\":\"%s\",\"title\":\"x\"}]}",
                                        titleCard())));

        dashboards.undo("alice", "c2");
        assertThat(client.stored.path("name").asText()).isEqualTo("正式与外协人员概况");
    }

    private String titleCard() {
        for (var p : DataEasePage.of(json, client.stored).placed().values())
            if (DataEasePage.isTitleCard(p.component())) return p.component().path("id").asText();
        throw new AssertionError("no title");
    }

    /** Reading aids go to the chart that was named; what people set in the editor meanwhile stays. */
    @Test
    void readingAidsChangeOneChartAndKeepWhatTheEditorHas() throws Exception {
        outlines.build("alice", "c1", rules().outline().version());
        DataEaseOutline done = outlines.outline("alice", "c1").outline();
        String trend = titled(outlines.outline("alice", "c1"), "每日平台操作次数").viewId();
        ObjectNode before = client.stored.deepCopy();
        RuntimeContext said =
                turn("alice", new DataEaseTurn("c1", trend, null, "加一条目标线 50，纵轴最大 100，再标出最高最低"));
        JsonNode did =
                json.readTree(
                        tools.edit(
                                said,
                                "{\"update\":[{\"id\":\"%s\",\"targets\":[{\"value\":50}],\"axis\":{\"max\":100},\"extremes\":true}]}"
                                        .formatted(trend)));
        assertThat(did.path("changed").toString()).contains("目标线", "100", "最高");
        JsonNode view = client.stored.path("canvasViewInfo").path(trend);
        assertThat(view.path("customStyle").path("yAxis").path("axisValue").path("max").asInt())
                .isEqualTo(100);
        ObjectNode line =
                (ObjectNode) view.path("senior").path("assistLineCfg").path("assistLine").path(0);
        assertThat(line.path("value").asInt()).isEqualTo(50);
        for (Item i : done.charts())
            if (!i.viewId().equals(trend))
                assertThat(client.stored.path("canvasViewInfo").path(i.viewId()))
                        .isEqualTo(before.path("canvasViewInfo").path(i.viewId()));
        assertThat(client.stored.path("componentData")).isEqualTo(before.path("componentData"));

        // Somebody moves the target in the editor; the next change here leaves it there.
        line.put("value", "60");
        client.stored.put("contentId", "v2");
        assertThat(
                        tools.edit(
                                turn("alice", new DataEaseTurn("c1", trend, null, "标题改成操作走势")),
                                "{\"update\":[{\"id\":\"%s\",\"title\":\"操作走势\"}]}"
                                        .formatted(trend)))
                .contains("操作走势");
        JsonNode after = client.stored.path("canvasViewInfo").path(trend).path("senior");
        assertThat(after.path("assistLineCfg").path("assistLine").path(0).path("value").asInt())
                .isEqualTo(60);
        assertThat(outlines.context("alice", new DataEaseTurn("c1"))).contains("\"value\":60");
    }

    private DataEaseDashboardEdit change(String text, Object... args) {
        return DataEaseSpecReader.read(json, text.formatted(args), DataEaseDashboardEdit.class);
    }

    /** What the editor has of a chart that no words here can say stays as it is. */
    @Test
    void theKeyFiguresChangeAloneAndKeepWhatTheEditorHas() throws Exception {
        View v = rules();
        Item draft = first(v, "indicator-trend");
        assertThat(draft.trend().compares()).containsExactly("day_mom", "month_yoy");
        // Weekends have a tenth of a working day: said to the user and behind the name.
        assertThat(v.outline().notes()).filteredOn(n -> n.contains("周末")).hasSize(1);
        assertThat(draft.trend().notes().get("记录数*")).contains("周末");
        Map<String, Object> data = outlines.chartData("alice", "c1", draft.id(), null, null);
        assertThat((List<?>) data.get("rows")).hasSize(20);
        assertThat(json.valueToTree(data).at("/cells/0/compares")).hasSize(2);

        assertThat(outlines.build("alice", "c1", v.outline().version()).problems()).isEmpty();
        DataEaseOutline done = outlines.outline("alice", "c1").outline();
        String id = first(outlines.outline("alice", "c1"), "indicator-trend").viewId();
        // Somebody writes an explanation of their own and takes the lines' grid off.
        ObjectNode own =
                (ObjectNode)
                        client.stored
                                .path("canvasViewInfo")
                                .path(id)
                                .at("/customAttr/indicatorTrend");
        ((ObjectNode) own.at("/indicatorContent/remarks")).put("-1", "含测试账号");
        ((ObjectNode) own.path("layout")).put("separatorMode", "none");
        client.stored.put("contentId", "v2");
        ObjectNode before = client.stored.deepCopy();

        var edited =
                outlines.edit(
                        "alice",
                        "c1",
                        change("{\"update\":[{\"id\":\"%s\",\"value\":\"total\"}]}", id));
        assertThat(edited.changed()).singleElement().asString().contains("合计", "去掉对比");
        JsonNode view = client.stored.path("canvasViewInfo").path(id);
        assertThat(view.at("/customAttr/indicatorTrend/valueMode").asText()).isEqualTo("summary");
        assertThat(view.at("/customAttr/indicatorTrend/layout/separatorMode").asText())
                .isEqualTo("none");
        assertThat(view.at("/customAttr/indicatorTrend/indicatorContent/remarks/-1").asText())
                .isEqualTo("含测试账号");
        for (Item i : done.charts())
            if (!i.viewId().equals(id))
                assertThat(client.stored.path("canvasViewInfo").path(i.viewId()))
                        .isEqualTo(before.path("canvasViewInfo").path(i.viewId()));
        // Nothing moved: the page only calls the chart by its new title.
        assertThat(client.stored.path("componentData").asText())
                .isEqualTo(
                        before.path("componentData")
                                .asText()
                                .replace("平台操作次数（最新一天）", "平台操作次数（所选时间合计）"));

        dashboards.undo("alice", "c1");
        assertThat(client.stored.path("canvasViewInfo")).isEqualTo(before.path("canvasViewInfo"));
        assertThat(client.stored.path("componentData")).isEqualTo(before.path("componentData"));
    }

    /** The editor lets people put a total next to comparisons; a new title is no reason to undo it. */
    @Test
    void aTotalChosenInTheEditorStaysWhenSomethingElseChanges() {
        outlines.build("alice", "c1", rules().outline().version());
        String id = first(outlines.outline("alice", "c1"), "indicator-trend").viewId();
        ObjectNode view = (ObjectNode) client.stored.path("canvasViewInfo").path(id);
        ((ObjectNode) view.at("/customAttr/indicatorTrend")).put("valueMode", "summary");
        client.stored.put("contentId", "v2");
        JsonNode settings = view.at("/customAttr/indicatorTrend").deepCopy();
        var edited =
                outlines.edit(
                        "alice",
                        "c1",
                        change("{\"update\":[{\"id\":\"%s\",\"title\":\"访问情况\"}]}", id));
        assertThat(edited.changed()).singleElement().asString().doesNotContain("对比");
        JsonNode after = client.stored.path("canvasViewInfo").path(id);
        assertThat(after.path("title").asText()).startsWith("访问情况");
        assertThat(after.at("/customAttr/indicatorTrend")).isEqualTo(settings);
        // Asked about the comparisons themselves, the two still do not go together.
        sees(
                "看合计",
                () ->
                        outlines.edit(
                                "alice",
                                "c1",
                                change(
                                        "{\"update\":[{\"id\":\"%s\",\"compares\":[\"day_mom\"]}]}",
                                        id)));
    }

    /** One line short, the self-report shows the neighbours' numbers and no error. */
    @Test
    void keyFiguresThatDoNotComeBackWholeAreTakenBack() {
        View v = rules();
        outlines.build("alice", "c1", v.outline().version());
        String id = first(outlines.outline("alice", "c1"), "indicator-trend").viewId();
        outlines.edit("alice", "c1", change("{\"update\":[{\"id\":\"%s\",\"compares\":[]}]}", id));
        ObjectNode before = client.stored.deepCopy();
        client.leftOut = "__compare__month_yoy__-1";
        sees(
                "已经撤回",
                () ->
                        outlines.edit(
                                "alice",
                                "c1",
                                change(
                                        "{\"update\":[{\"id\":\"%s\",\"compares\":[\"day_mom\",\"month_yoy\"]}]}",
                                        id)));
        assertThat(client.stored.path("canvasViewInfo")).isEqualTo(before.path("canvasViewInfo"));
        client.leftOut = null;
        outlines.edit(
                "alice",
                "c1",
                change(
                        "{\"update\":[{\"id\":\"%s\",\"compares\":[\"day_mom\",\"month_yoy\"]}]}",
                        id));
        assertThat(client.stored.path("canvasViewInfo"))
                .isNotEqualTo(before.path("canvasViewInfo"));
    }

    /** Cards and the chart that replaces them trade places on the finished page as well. */
    @Test
    void onTheDashboardKeyFiguresBecomeCardsAndCardsKeyFigures() {
        View v = rules();
        outlines.build("alice", "c1", v.outline().version());
        String id = first(outlines.outline("alice", "c1"), "indicator-trend").viewId();
        int charts = client.stored.path("canvasViewInfo").size();
        outlines.edit(
                "alice", "c1", change("{\"update\":[{\"id\":\"%s\",\"type\":\"indicator\"}]}", id));
        assertThat(types()).doesNotContain("indicator-trend").hasSize(charts);
        assertThat(
                        client.stored
                                .path("canvasViewInfo")
                                .path(id)
                                .path("customAttr")
                                .has("indicatorTrend"))
                .isFalse();
        var edited =
                outlines.edit(
                        "alice",
                        "c1",
                        change(
                                "{\"add\":[{\"type\":\"indicator-trend\",\"dataset\":\"平台操作日志\"}]}"));
        assertThat(types()).contains("indicator-trend").hasSize(charts);
        assertThat(edited.removed()).hasSize(1);
        // The other dataset's card is not part of it.
        assertThat(types().stream().filter("indicator"::equals)).hasSize(1);
        // Nor can a number of a dataset the page does not have be put on it.
        sees(
                "别人的表",
                () ->
                        outlines.edit(
                                "alice",
                                "c1",
                                change(
                                        "{\"add\":[{\"type\":\"indicator-trend\",\"dataset\":\"别人的表\"}]}")));
    }

    private List<String> types() {
        List<String> out = new ArrayList<>();
        client.stored.path("canvasViewInfo").forEach(c -> out.add(c.path("type").asText()));
        return out;
    }

    /** What the page offers can be done, in the outline and on the dashboard made from it. */
    @Test
    void everythingOfferedWorksInBothStages() throws Exception {
        rules();
        int tried = 0;
        for (boolean built : new boolean[] {false, true}) {
            if (built)
                outlines.build("alice", "c1", outlines.outline("alice", "c1").outline().version());
            List<String> about = new ArrayList<>();
            about.add(null);
            for (Item i : outlines.outline("alice", "c1").outline().charts())
                about.add(built ? i.viewId() : i.id());
            for (String chart : about)
                for (JsonNode ask :
                        json.valueToTree(outlines.asks("alice", "c1", chart, null)).path("all")) {
                    if (!ask.has("edit")) continue;
                    tried++;
                    String edit = ask.path("edit").toString();
                    if (built) {
                        ObjectNode before = client.stored.deepCopy();
                        DataEaseDashboardService.Edited done;
                        try {
                            done =
                                    outlines.edit(
                                            "alice",
                                            "c1",
                                            DataEaseSpecReader.read(
                                                    json, edit, DataEaseDashboardEdit.class));
                        } catch (DatasetException e) {
                            throw new AssertionError(ask + " → " + e.getMessage(), e);
                        }
                        assertThat(done.refused()).as(ask.toString()).isEmpty();
                        assertThat(client.stored).as(ask.toString()).isNotEqualTo(before);
                        dashboards.undo("alice", "c1");
                    } else {
                        int version = outlines.outline("alice", "c1").outline().version();
                        View v = outlines.patch("alice", "c1", version, edit(edit));
                        assertThat(v.changed()).as(ask.toString()).isNotEmpty();
                        assertThat(v.refused()).as(ask.toString()).isEmpty();
                        outlines.undo("alice", "c1", v.outline().version());
                    }
                }
        }
        assertThat(tried).isGreaterThan(60);
    }

    @Test
    void whatCanBeAskedIsForTheOwnerOnly() {
        rules();
        assertThat(status(() -> outlines.asks("bob", "c1", null, null))).isEqualTo(404);
        assertThat(status(() -> outlines.asks("alice", "c1", null, "903"))).isEqualTo(400);
        assertThat(outlines.asks("alice", "c1", "gone", null)).containsEntry("all", List.of());
    }

    /** The number of a target is the user's to say, also over several turns. */
    @Test
    void aTargetNobodyNamedIsNotDrawn() throws Exception {
        outlines.build("alice", "c1", rules().outline().version());
        String trend = titled(outlines.outline("alice", "c1"), "每日平台操作次数").viewId();
        ObjectNode before = client.stored.deepCopy();
        String made =
                "{\"update\":[{\"id\":\"%s\",\"targets\":[{\"value\":45}]}]}".formatted(trend);
        DataEaseTurn asked = new DataEaseTurn("c1", trend, null, "加一条目标线");
        assertThat(tools.edit(turn("alice", asked), made)).startsWith("error:").contains("目标");
        assertThat(client.stored).isEqualTo(before);
        DataEaseTurn answered = new DataEaseTurn("c1", trend, null, "45").after(asked);
        assertThat(tools.edit(turn("alice", answered), made)).contains("目标线");
    }

    // ---- the assistant ----

    @Test
    void theAssistantHasNoToolThatMakesADashboard() {
        List<String> names =
                Arrays.stream(DataEaseDashboardToolkit.class.getDeclaredMethods())
                        .map(m -> m.getAnnotation(Tool.class))
                        .filter(Objects::nonNull)
                        .map(Tool::name)
                        .toList();
        assertThat(names)
                .containsExactlyInAnyOrder(
                        "de_dataset_fields",
                        "de_propose_outline",
                        "de_edit_outline",
                        "de_current_dashboard",
                        "de_edit_dashboard");
        for (String name : names)
            assertThat(DataEaseDashboardToolkit.PROMPT)
                    .contains(
                            Set.of("de_dataset_fields", "de_current_dashboard").contains(name)
                                    ? "本轮情况"
                                    : name);
        assertThat(DataEaseDashboardToolkit.PROMPT).doesNotContain("de_save_dashboard");
    }

    /** The page's texts and filters come with the turn, so nothing has to be read first. */
    @Test
    void afterwardsTheSituationHasEverythingOnThePage() {
        outlines.build("alice", "c1", rules().outline().version());
        String now = outlines.context("alice", new DataEaseTurn("c1"));
        assertThat(now).contains("仪表盘已经生成", "页面上的文字、筛选等其他组件");
        assertThat(now).contains("\"kind\":\"标题\"", "\"kind\":\"筛选\"");
    }

    /** A chart that counts people keeps doing so when somebody edits it in DataEase. */
    @Test
    void aCountedDimensionIsSavedAsTheChartsOwnMeasure() throws Exception {
        tools.propose(
                turn(),
                "{\"charts\":[{\"dataset\":\"平台操作日志\",\"type\":\"line\",\"title\":\"每日用到的模块数\",\"dimensions\":[\"操作时间\"],\"measures\":[{\"field\":\"模块名称\",\"agg\":\"count_distinct\"}]}]}");
        View v = outlines.outline("alice", "c1");
        assertThat(client.count("/datasetField/save")).isZero();
        outlines.build("alice", "c1", v.outline().version());
        assertThat(client.count("/datasetField/save")).isEqualTo(1);
    }

    private static final String PROPOSAL =
            """
            {"title":"平台使用","charts":[
             {"dataset":"平台操作日志","type":"indicator","title":"操作次数","measures":[{"field":"记录数*"}]},
             {"dataset":"用户维表","type":"pie-donut","title":"用户类型占比","dimensions":["用户类型"],"measures":[{"field":"记录数*"}]},
             {"dataset":"用户维表","type":"bar","title":"外协率","dimensions":["岗位"],"measures":[{"field":"记录数*"}]}]}
            """;

    @Test
    void eachStageHasItsOwnTools() throws Exception {
        assertThat(tools.edit(turn(), "{\"title\":\"x\"}")).startsWith("error: 还没有生成仪表盘");
        JsonNode proposed = json.readTree(tools.propose(turn(), PROPOSAL));
        assertThat(proposed.path("charts")).hasSize(2);
        assertThat(proposed.path("refused").toString()).contains("外协率", "岗位");
        assertThat(proposed.path("saved").asText()).contains("还没有生成仪表盘");
        assertThat(client.count("/dataVisualization/saveCanvas")).isZero();

        View v = outlines.outline("alice", "c1");
        assertThat(v.outline().origin()).isEqualTo(DataEaseOutline.MODEL);
        outlines.build("alice", "c1", v.outline().version());
        assertThat(tools.propose(turn(), PROPOSAL)).startsWith("error: 仪表盘已经生成");
        assertThat(tools.editOutline(turn(), "{\"audience\":\"领导\"}")).startsWith("error: 仪表盘已经生成");
        assertThat(tools.edit(turn(), "{\"title\":\"新名\"}")).contains("新名");
    }

    /** Seen with a real model: right after building it goes on with the outline's tool and ids. */
    @Test
    void theOutlinesWordsAreTakenForTheDashboardOnceThereIsOne() throws Exception {
        DataEaseOutline o = rules().outline();
        outlines.build("alice", "c1", o.version());
        Item trend = titled(outlines.outline("alice", "c1"), "每日平台操作次数");
        String said =
                tools.editOutline(
                        turn(),
                        "{\"update\":[{\"id\":\"%s\",\"title\":\"操作走势\",\"question\":\"x\"}]}"
                                .formatted(trend.id()));
        assertThat(said).contains("操作走势").doesNotContain("error");
        assertThat(client.stored.path("canvasViewInfo").path(trend.viewId()).path("title").asText())
                .isEqualTo("操作走势");
        // Still nothing outside of what the turn is about.
        RuntimeContext limited = turn("alice", new DataEaseTurn("c1", null, "902"));
        assertThat(tools.editOutline(limited, "{\"remove\":[\"%s\"]}".formatted(trend.id())))
                .startsWith("error:");
    }

    @Test
    void aDraftIsListedByItsOutlinesTitle() {
        DataEaseOutline o = rules().outline();
        assertThat(outlines.conversations("alice"))
                .singleElement()
                .satisfies(
                        c -> {
                            assertThat(c.get("dashboardId")).isNull();
                            assertThat(c.get("draftName")).isEqualTo(o.title());
                            // What its small picture is drawn from.
                            assertThat((List<?>) c.get("types"))
                                    .isEqualTo(
                                            o.charts().stream()
                                                    .map(DataEaseOutline.Item::type)
                                                    .limit(8)
                                                    .toList());
                        });
        outlines.build("alice", "c1", o.version());
        assertThat(outlines.conversations("alice").get(0))
                .containsEntry("dashboardName", o.title())
                .containsKey("types")
                .doesNotContainKey("draftName");
        assertThat(outlines.conversations("bob")).isEmpty();
    }

    /** The version read at the start of a turn is changed, unless somebody was faster. */
    @Test
    void aChangeStartsFromWhatTheTurnHasReadUnlessItIsOutdated() {
        outlines.build("alice", "c1", rules().outline().version());
        Item trend = titled(outlines.outline("alice", "c1"), "每日平台操作次数");
        outlines.context("alice", new DataEaseTurn("c1"));
        long before = client.count("/dataVisualization/findById");
        String edit = "{\"update\":[{\"id\":\"%s\",\"title\":\"%s\"}]}";
        assertThat(tools.edit(turn(), edit.formatted(trend.viewId(), "走势")))
                .doesNotContain("error");
        // Only the changed chart is stored again; the dashboard keeps all of them.
        JsonNode sent = client.last("/dataVisualization/updateCanvas").path("canvasViewInfo");
        assertThat(sent).hasSize(1);
        assertThat(sent.has(trend.viewId())).isTrue();
        assertThat(client.stored.path("canvasViewInfo").size()).isGreaterThan(5);
        // One read, for the page and the next turn, after the save; none for the change itself.
        outlines.context("alice", new DataEaseTurn("c1"));
        assertThat(client.count("/dataVisualization/findById")).isEqualTo(before + 1);

        client.changedMeanwhile = true;
        assertThat(tools.edit(turn(), edit.formatted(trend.viewId(), "新走势")))
                .doesNotContain("error");
        outlines.context("alice", new DataEaseTurn("c1"));
        assertThat(client.count("/dataVisualization/findById")).isEqualTo(before + 3);
        assertThat(client.stored.path("canvasViewInfo").path(trend.viewId()).path("title").asText())
                .isEqualTo("新走势");
    }

    /** The long ids of a dashboard's charts are easily copied wrong from earlier turns. */
    @Test
    void theAssistantCallsTheChosenChartThis() {
        outlines.build("alice", "c1", rules().outline().version());
        String trend = titled(outlines.outline("alice", "c1"), "每日平台操作次数").viewId();
        DataEaseTurn picked = new DataEaseTurn("c1", trend, null, "标题改成走势");
        assertThat(outlines.context("alice", picked)).contains("id 写 \"this\"");
        String edit = "{\"update\":[{\"id\":\"this\",\"title\":\"走势\"}]}";

        Map<String, Object> shown =
                outlines.trial("alice", "c1", edit, trend, null, "标题改成走势", null, null);
        assertThat(chart(shown, trend).get("title")).isEqualTo("走势");
        assertThat(tools.edit(turn("alice", picked), edit)).doesNotContain("error");
        assertThat(client.stored.path("canvasViewInfo").path(trend).path("title").asText())
                .isEqualTo("走势");
        // Without a chosen chart there is nothing it could mean.
        assertThat(tools.edit(turn(), edit)).startsWith("error");
    }

    /** A page that opens asks for its outline and its layout at once. */
    @Test
    void anOpeningPageReadsItsDashboardOnce() {
        outlines.build("alice", "c1", rules().outline().version());
        // Nothing is known of it, as after a restart.
        dashboards.render("alice", "c1", null, null, false);
        client.deleted = true;
        sees("已在自助报表中删除", () -> dashboards.render("alice", "c1", null, null, false));
        client.deleted = false;
        long before = client.count("/dataVisualization/findById");
        outlines.outline("alice", "c1");
        dashboards.render("alice", "c1", null, null, false);
        assertThat(client.count("/dataVisualization/findById")).isEqualTo(before + 1);
        // Coming back later shows what is there by then.
        dashboards.render("alice", "c1", null, null, false);
        assertThat(client.count("/dataVisualization/findById")).isEqualTo(before + 2);
    }

    @Test
    void aTurnLimitedToADatasetKeepsToItInBothStages() {
        rules();
        RuntimeContext limited = turn("alice", new DataEaseTurn("c1", null, "900"));
        DataEaseOutline o = outlines.outline("alice", "c1").outline();
        String other = o.of("902").get(0).id();
        assertThat(tools.editOutline(limited, "{\"remove\":[\"%s\"]}".formatted(other)))
                .startsWith("error: 本轮只针对数据集「平台操作日志」");
        outlines.build("alice", "c1", o.version());
        String made = outlines.outline("alice", "c1").outline().of("902").get(0).viewId();
        assertThat(tools.edit(limited, "{\"remove\":[\"%s\"]}".formatted(made)))
                .startsWith("error:");
        assertThat(tools.editOutline(turn("alice", new DataEaseTurn("c1", null, "777")), "{}"))
                .startsWith("error: 本轮限定的数据集不在本对话里");
    }

    @Test
    void theSituationTellsStageScopeAndFieldsButNoPersonalData() {
        rules();
        String drafting = outlines.context("alice", new DataEaseTurn("c1", null, "902"));
        assertThat(drafting)
                .contains("阶段：定大纲", "只针对数据集「用户维表」", "创建时间", "用户类型", "，默认关联", "新增的")
                .doesNotContain("13800000000", "13900000000", "de-alice", "bi-alice");
        // Only the dataset being talked about is described.
        assertThat(drafting.substring(drafting.indexOf("### 数据集"), drafting.indexOf("### 现有的图")))
                .doesNotContain("平台操作日志");
        outlines.build("alice", "c1", outlines.outline("alice", "c1").outline().version());
        assertThat(outlines.context("alice", new DataEaseTurn("c1")))
                .contains("阶段：仪表盘已经生成", "de_edit_dashboard", "本轮范围：整个页面");
    }

    @Test
    void moreSamplesForTheAssistantComeFromTheCheckAlreadyDone() {
        rules();
        long previews = client.count("/datasetData/previewData");
        long fields = client.count("/chart/listByDQ/900/-1");

        assertThat(tools.fields(turn()))
                .contains("用户类型", "正式", "模块名称")
                .doesNotContain("13800000000", "13900000000");
        assertThat(client.count("/datasetData/previewData")).isEqualTo(previews);
        assertThat(client.count("/chart/listByDQ/900/-1")).isEqualTo(fields);
        assertThat(tools.fields(turn("bob", new DataEaseTurn("c1")))).startsWith("error:");
    }

    /** Opening a saved outline waits for the fields of all its datasets, so these go first. */
    @Test
    void fieldsOfEveryDatasetAreReadBeforeAnySample() {
        properties.setProfileConcurrency(1);
        client.firstFieldsTakeMillis = 300;
        outlines =
                new DataEaseOutlineService(
                        dashboards,
                        client,
                        new DataEaseCanvasBuilder(json, properties),
                        store,
                        json,
                        CLOCK);

        outlines.start("alice", "c1", "rules", null);

        assertThat(client.calls.indexOf("/chart/listByDQ/902/-1"))
                .isPositive()
                .isLessThan(client.calls.indexOf("/datasetData/previewData"));
    }

    // ---- other people's work ----

    @Test
    void someoneElsesConversationCannotBeReadOrChanged() {
        View v = rules();
        int version = v.outline().version();
        String chart = v.outline().charts().get(0).id();
        for (Runnable use :
                List.<Runnable>of(
                        () -> outlines.outline("bob", "c1"),
                        () -> outlines.start("bob", "c1", "rules", null),
                        () -> outlines.patch("bob", "c1", version, edit("{\"title\":\"x\"}")),
                        () -> outlines.undo("bob", "c1", version),
                        () -> outlines.render("bob", "c1", null, null),
                        () -> outlines.chartData("bob", "c1", chart, null, null),
                        () -> outlines.build("bob", "c1", version),
                        () ->
                                outlines.edit(
                                        "bob",
                                        "c1",
                                        DataEaseSpecReader.read(
                                                json,
                                                "{\"title\":\"x\"}",
                                                DataEaseDashboardEdit.class)),
                        () -> outlines.context("bob", new DataEaseTurn("c1"))))
            assertThatThrownBy(use::run).isInstanceOf(DatasetException.class);
        assertThat(tools.propose(turn("bob", new DataEaseTurn("c1")), PROPOSAL))
                .startsWith("error:");
        assertThat(client.count("/dataVisualization/saveCanvas")).isZero();
        assertThat(outlines.outline("alice", "c1").outline()).isEqualTo(v.outline());
        // Nor can someone check a dataset that is not theirs to pick.
        sees("没有这个数据集", () -> outlines.profile("bob", "900"));
        // Deleting takes nothing from its owner either.
        outlines.delete("bob", "c1");
        assertThat(outlines.outline("alice", "c1").outline()).isEqualTo(v.outline());
    }

    @Test
    void checksAndPreviewsAreNotSharedBetweenPeopleOrLogins() {
        View v = rules();
        String id = v.outline().charts().get(0).id();
        outlines.chartData("alice", "c1", id, null, null);
        client.queries.clear();
        client.tokens.clear();
        outlines.chartData("alice", "c1", id, null, null);
        assertThat(client.queries).isEmpty();
        // Another login of the same person may see other rows.
        dashboards.remember("alice", new SelfReportIdentity("bi-alice-2", "de-alice-2"));
        outlines.chartData("alice", "c1", id, null, null);
        assertThat(client.queries).isNotEmpty();
        assertThat(client.tokens).containsOnly("de-alice-2");
    }

    @Test
    void deletingTheConversationForgetsTheOutline() {
        rules();
        outlines.delete("alice", "c1");
        assertThat(store.latest("alice", "c1")).isNull();
        assertThatThrownBy(() -> outlines.outline("alice", "c1"))
                .isInstanceOf(DatasetException.class);
    }
}
