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
                                    : "[{\"id\":\"900\",\"name\":\"平台操作日志\",\"editable\":true},{\"id\":\"902\",\"name\":\"用户维表\",\"editable\":true}]");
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
        volatile boolean dataFails;
        volatile boolean publishFails;
        volatile boolean changedMeanwhile;
        volatile long firstFieldsTakeMillis;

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
            try {
                if (path.startsWith("/chart/listByDQ/900") && firstFieldsTakeMillis > 0)
                    Thread.sleep(firstFieldsTakeMillis);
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
                return switch (path) {
                    case "/datasetTree/tree" -> json.createArrayNode();
                    case "/datasetTree/details/900", "/datasetTree/details/902" ->
                            json.createObjectNode().put("id", path.substring(path.length() - 3));
                    case "/datasetData/previewData" ->
                            json.readTree(
                                    """
                                    {"data":{"fields":[{"name":"用户类型","dataeaseName":"f_t"},{"name":"手机号","dataeaseName":"f_p"}],
                                     "data":[{"f_t":"正式","f_p":"13800000000"},{"f_t":"外协","f_p":"13900000000"}]}}
                                    """);
                    case "/chartData/getData" -> {
                        queries.add(node);
                        if (dataFails) throw new DatasetException("DataEase 超时", 504);
                        yield answer(node);
                    }
                    case "/dataVisualization/saveCanvas" -> {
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
                    p.put("value", compared ? 0.125 : share ? 0.9 : weekend ? 10 : 100 + i);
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
            int n = x.isEmpty() ? 1 : date ? 2 : 3;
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
                                            : i == 0 && blankFirst ? "" : "类别" + i);
                for (JsonNode one : view.path("yAxis"))
                    row.put("f" + one.path("id").asText(), 42 + i);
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
        return outlines.start("alice", "c1", "rules", null);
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
    void theCheckFindsRowsDatesAndKinds() {
        rules();
        Map<String, Object> log = outlines.profile("alice", "900");
        assertThat(log)
                .containsEntry("complete", true)
                .containsEntry("rows", 42L)
                .containsEntry("dateState", DataEaseDateLink.State.LINKABLE)
                .containsEntry("dateField", "操作时间")
                .containsEntry("latest", "2026-12-24");
        assertThat(outlines.profile("alice", "902"))
                .containsEntry("dateState", DataEaseDateLink.State.CREATED_ONLY);
    }

    @Test
    void aMostlyEmptyFieldIsMarkedAndNotPickedByRules() {
        client.blankFirst = true;
        View v = rules();
        assertThat(v.outline().of("902"))
                .isNotEmpty()
                .noneMatch(i -> i.dimensions().contains("用户类型") && !i.type().startsWith("table"));
        assertThat(v.blocks().get(1).get("dimensions").toString())
                .contains("name=用户类型, date=false, values=3, sparse=true");
        assertThat(outlines.context("alice", new DataEaseTurn("c1", null, "902")))
                .contains("多数行为空");
    }

    @Test
    void aFailingCheckOnlyLeavesAnswersOpen() {
        client.dataFails = true;
        View v = rules();
        assertThat(v.outline().charts()).isNotEmpty();
        assertThat(outlines.profile("alice", "900")).containsEntry("rows", null);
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
        // Only the key figures were looked at already, to see how their numbers are written.
        assertThat(charts)
                .allMatch(
                        c ->
                                "indicator-trend".equals(c.get("type"))
                                        != Boolean.TRUE.equals(c.get("pending")));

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
                .isInstanceOf(DatasetException.class);
        client.publishFails = false;
        assertThat(outlines.build("alice", "c1", version).dashboardId()).isEqualTo("555");
        assertThat(client.count("/dataVisualization/saveCanvas")).isEqualTo(1);
        assertThat(outlines.outline("alice", "c1").outline().status()).isEqualTo(Status.BUILT);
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
                        });
        outlines.build("alice", "c1", o.version());
        assertThat(outlines.conversations("alice").get(0))
                .containsEntry("dashboardName", o.title())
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
                .contains("阶段：定大纲", "只针对数据集「用户维表」", "创建时间", "用户类型", "默认不关联日期筛选")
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
