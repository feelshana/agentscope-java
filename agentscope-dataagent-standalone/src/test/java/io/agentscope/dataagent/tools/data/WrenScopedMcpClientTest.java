package io.agentscope.dataagent.tools.data;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.tool.ToolCallParam;
import io.agentscope.core.tool.Toolkit;
import io.agentscope.dataagent.dataset.DatasetException;
import io.agentscope.dataagent.dataset.DatasetGroupService;
import io.agentscope.dataagent.dataset.DatasetScope;
import io.agentscope.dataagent.dataset.WrenPublishedProject;
import io.agentscope.dataagent.dataset.WrenQueryAccess;
import io.agentscope.dataagent.runtime.session.ConversationScopeRegistry;
import io.agentscope.dataagent.runtime.wren.WrenQueryGateway;
import io.agentscope.dataagent.web.persistence.jpa.DatasetGroupEntity;
import io.modelcontextprotocol.spec.McpSchema;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class WrenScopedMcpClientTest {
    @Test
    void emptySqlProbesOneDimensionAndKeepsOtherConditions() throws Exception {
        grant("alice", "a");
        var client = client("alice", "a");
        var original =
                Map.<String, Object>of(
                        "sql",
                        "SELECT SUM(amount) FROM orders WHERE period = '20261127' AND region = '浙江'"
                                + " AND city = '杭州'");
        var expected =
                Map.<String, Object>of(
                        "sql",
                        "SELECT DISTINCT city AS probe_value FROM orders WHERE (period ="
                                + " '20261127') AND (region = '浙江') LIMIT 21",
                        "limit",
                        21);
        when(gateway.call("a", "run_sql", original))
                .thenReturn(
                        new WrenQueryGateway.WrenCallResult(
                                true, "{\"columns\":[\"amount\"],\"rows\":[],\"row_count\":0}"));
        when(gateway.call("a", "run_sql", expected))
                .thenReturn(
                        new WrenQueryGateway.WrenCallResult(
                                true, "{\"columns\":[\"probe_value\"],\"rows\":[[\"全省\"]]}"));
        assertThat(client.checkDimension("city")).contains("没有可核查");
        assertThat(
                        ((McpSchema.TextContent)
                                        client.callTool("run_sql", original)
                                                .block()
                                                .content()
                                                .get(0))
                                .text())
                .contains("check_query_dimension");
        assertThat(client.checkDimension("period")).contains("无法安全");
        assertThat(client.checkDimension("city"))
                .contains("全省", "\"configuration_gap_confirmed\":false");
        assertThat(client.checkDimension("city")).contains("已经完成");
        assertThat(client.maintenanceEvidence("a")).isNull();
        verify(gateway).call("a", "run_sql", expected);
    }

    @Test
    void cubeProbeFindsRealUnregisteredValueWithoutRemovingOtherScopeFilters(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path published) throws Exception {
        grant("alice", "a");
        var cubeTool =
                new McpSchema.Tool(
                        "query_cube",
                        null,
                        "指标查询",
                        new McpSchema.JsonSchema("object", Map.of(), List.of(), false, null, null),
                        null,
                        null,
                        null);
        doReturn(List.of(cubeTool)).when(gateway).listTools("a");
        java.nio.file.Files.createDirectories(published.resolve("models/activity"));
        java.nio.file.Files.createDirectories(published.resolve("calibers"));
        java.nio.file.Files.writeString(
                published.resolve("models/activity/metadata.yml"),
                """
                name: activity
                columns:
                  - {name: product, type: VARCHAR}
                  - {name: province_name, type: VARCHAR}
                  - {name: city_name, type: VARCHAR}
                  - {name: period_id, type: VARCHAR}
                  - {name: active, type: BIGINT}
                """);
        java.nio.file.Files.writeString(
                published.resolve("calibers/activity.yml"),
                """
                model: activity
                name: activity
                scenario:
                  subject: 活跃用户
                  time: {column: period_id, grain: day, format: yyyyMMdd}
                  measures:
                    - {column: active, name: users}
                  scope:
                    - {column: province_name, name: province, total: 全国, default: 全国}
                    - {column: city_name, name: city, total: 全省, default: 全省, values: [全省, 宁波]}
                calibers:
                  - {name: App, where: {product: App}}
                """);
        io.agentscope.dataagent.dataset.CaliberCompiler.sync(published);
        when(projects.publishedRoot("a")).thenReturn(published);
        var ctx =
                RuntimeContext.builder()
                        .userId("alice")
                        .put(DatasetScope.class, new DatasetScope("alice", List.of("a")))
                        .put(
                                WrenScopedMcpClient.UserQuestion.class,
                                new WrenScopedMcpClient.UserQuestion("杭州的 App 活跃"))
                        .build();
        var client = new WrenScopedMcpClient(ctx, "a", access, gateway, projects);
        var filters = List.of("period:eq:20261127", "province:eq:浙江", "caliber:eq:App");
        var originalFilters = new java.util.ArrayList<>(filters);
        originalFilters.add("city:eq:杭州");
        var original =
                Map.<String, Object>of(
                        "cube",
                        "activity_metrics",
                        "measures",
                        List.of("users"),
                        "filters",
                        originalFilters);
        var expected =
                Map.<String, Object>of(
                        "cube",
                        "activity_metrics",
                        "measures",
                        List.of("users"),
                        "filters",
                        filters,
                        "dimensions",
                        List.of("city"),
                        "limit",
                        21);
        when(gateway.call("a", "query_cube", expected))
                .thenReturn(
                        new WrenQueryGateway.WrenCallResult(
                                true,
                                "{\"columns\":[\"city\",\"users\"],\"rows\":[[\"杭州\",5],[\"全省\",10]]}"));
        assertThatThrownBy(() -> client.callTool("query_cube", original).block())
                .hasMessageContaining("杭州");
        assertThat(client.maintenanceEvidence("a")).isNull();
        assertThat(client.checkDimension("city")).contains("\"configuration_gap_confirmed\":true");
        assertThat(client.maintenanceEvidence("a")).contains("杭州", "未登记");
        assertThat(client.maintenanceEvidence("other")).isNull();
        verify(gateway, never()).call("a", "query_cube", original);
        verify(gateway).call("a", "query_cube", expected);
    }

    /** spec165: the newest day is read now, and each place of a name is its own checked query. */
    @Test
    void userWordsReadTheLatestDayAndEveryPlaceOfAName(@TempDir Path published) throws Exception {
        var client = lookupClient(published, "足球会员有多少");
        doAnswer(
                        invocation -> {
                            Map<String, Object> args = invocation.getArgument(2);
                            boolean latest = args.get("limit") != null;
                            boolean first = args.toString().contains("赛事");
                            return new WrenQueryGateway.WrenCallResult(
                                    true,
                                    latest
                                            ? "{\"columns\":[\"period\",\"members\"],\"rows\":[[\"20261209\",11]]}"
                                            : "{\"columns\":[\"members\"],\"rows\":[["
                                                    + (first ? 6 : 2)
                                                    + "]]}");
                        })
                .when(gateway)
                .call(eq("a"), eq("query_cube"), anyMap());
        String text = text(client.callTool("query_cube", footballQuery()).block());
        assertThat(text).contains("[[6]]", "[[2]]", "第 2 处", "不相加", "20261209");
        // spec170: the receipt says where the conditions came from, and the other place has its
        // own rows a number can point at.
        var receipt =
                new com.fasterxml.jackson.databind.ObjectMapper()
                        .readTree(
                                text.lines()
                                        .findFirst()
                                        .orElseThrow()
                                        .substring("[WREN_QUERY_RECEIPT]".length()));
        assertThat(receipt.path("grounding").path("table").asText()).isEqualTo("vip_metrics");
        assertThat(receipt.path("grounding").path("conditions").toString()).contains("足球", "用户原词");
        assertThat(receipt.path("companions").get(0).path("label").asText()).contains("第 2 处");
        assertThat(receipt.path("companions").get(0).path("rows").toString()).isEqualTo("[[2]]");
        verify(gateway, org.mockito.Mockito.times(3))
                .callAuthorized(eq("a"), eq("query_cube"), anyMap(), any());
    }

    @Test
    void accessRevokedBetweenPlacesStopsTheRest(@TempDir Path published) throws Exception {
        var client = lookupClient(published, "足球会员有多少");
        doAnswer(
                        invocation -> {
                            Map<String, Object> args = invocation.getArgument(2);
                            if (args.get("limit") == null)
                                org.mockito.Mockito.doThrow(new DatasetException("数据源已停用", 409))
                                        .when(sources)
                                        .requireBindingsActive("a");
                            return new WrenQueryGateway.WrenCallResult(
                                    true, "{\"columns\":[\"members\"],\"rows\":[[6]]}");
                        })
                .when(gateway)
                .call(eq("a"), eq("query_cube"), anyMap());
        assertThatThrownBy(() -> client.callTool("query_cube", footballQuery()).block())
                .hasMessageContaining("停用");
    }

    private static Map<String, Object> footballQuery() {
        return Map.of(
                "cube", "vip_metrics",
                "measures", List.of("members"),
                "filters", List.of("said:in:足球"));
    }

    private static Map<String, Object> screenQuery() {
        return Map.of(
                "cube", "vip_metrics",
                "measures", List.of("members"),
                "filters", List.of());
    }

    private WrenScopedMcpClient lookupClient(Path published, String question) throws Exception {
        grant("alice", "a");
        io.agentscope.dataagent.dataset.LookupFixture.publish(published);
        when(projects.publishedRoot("a")).thenReturn(published);
        doReturn(
                        List.of(
                                new McpSchema.Tool(
                                        "query_cube",
                                        null,
                                        "指标查询",
                                        new McpSchema.JsonSchema(
                                                "object", Map.of(), List.of(), false, null, null),
                                        null,
                                        null,
                                        null)))
                .when(gateway)
                .listTools("a");
        return new WrenScopedMcpClient(
                RuntimeContext.builder()
                        .userId("alice")
                        .put(DatasetScope.class, new DatasetScope("alice", List.of("a")))
                        .put(
                                WrenScopedMcpClient.UserQuestion.class,
                                new WrenScopedMcpClient.UserQuestion(question))
                        .build(),
                "a",
                access,
                gateway,
                projects,
                null,
                Clock.fixed(Instant.parse("2026-12-11T04:00:00Z"), ZoneId.of("Asia/Shanghai")));
    }

    /** spec170: the newest day is probed from the day before yesterday back, never sorted. */
    @Test
    void theLatestDayIsProbedBackwardsAndStopsAtTheFirstWithData(@TempDir Path published)
            throws Exception {
        var client = lookupClient(published, "会员有多少");
        java.util.List<Map<String, Object>> probes = new java.util.ArrayList<>();
        doAnswer(
                        invocation -> {
                            Map<String, Object> args = invocation.getArgument(2);
                            boolean probe = args.get("limit") != null;
                            if (probe) probes.add(args);
                            boolean hit = !probe || args.toString().contains("period:eq:20261207");
                            return new WrenQueryGateway.WrenCallResult(
                                    true,
                                    hit
                                            ? "{\"columns\":[\"period\",\"members\"],\"rows\":[[\"20261207\",3]]}"
                                            : "{\"columns\":[\"period\",\"members\"],\"rows\":[]}");
                        })
                .when(gateway)
                .call(eq("a"), eq("query_cube"), anyMap());
        String text = text(client.callTool("query_cube", screenQuery()).block());
        assertThat(probes)
                .extracting(io.agentscope.dataagent.dataset.RowQuery::probedPeriod)
                .containsExactly("20261209", "20261208", "20261207");
        assertThat(probes).allSatisfy(p -> assertThat(p).doesNotContainKey("order_by"));
        assertThat(text).contains("20261207");
        client.callTool("query_cube", screenQuery()).block();
        assertThat(probes).hasSize(3);
    }

    @Test
    void disabledSourceIsCheckedBeforeCachedQueryCanBeReturned() {
        grant("alice", "a");
        var client = client("alice", "a");
        var args = Map.<String, Object>of("sql", "SELECT 1");
        when(gateway.call("a", "run_sql", args))
                .thenReturn(new WrenQueryGateway.WrenCallResult(true, "{\"rows\":[[1]]}"));
        assertThat(client.callTool("run_sql", args).block().isError()).isFalse();
        org.mockito.Mockito.doThrow(new DatasetException("数据源已停用", 409))
                .when(sources)
                .requireBindingsActive("a");
        assertThatThrownBy(() -> client.callTool("run_sql", args).block())
                .hasMessageContaining("停用");
        verify(gateway, org.mockito.Mockito.times(1)).call("a", "run_sql", args);
    }

    @Test
    void sourceDisabledWhileQueuedCannotReachSql() {
        grant("alice", "a");
        doAnswer(
                        invocation -> {
                            org.mockito.Mockito.doThrow(new DatasetException("数据源已停用", 409))
                                    .when(sources)
                                    .requireBindingsActive("a");
                            invocation.<Runnable>getArgument(3).run();
                            throw new AssertionError("SQL must not run after disable");
                        })
                .when(gateway)
                .callAuthorized(eq("a"), eq("run_sql"), anyMap(), any());
        assertThatThrownBy(
                        () ->
                                client("alice", "a")
                                        .callTool("run_sql", Map.of("sql", "SELECT 1"))
                                        .block())
                .hasMessageContaining("停用");
        verify(gateway, never()).call(anyString(), anyString(), anyMap());
    }

    @Test
    void databaseWindowRefusalPreventsMcpExecutionWithoutReadingMdl() {
        grant("alice", "a");
        var ctx =
                RuntimeContext.builder()
                        .userId("alice")
                        .put(DatasetScope.class, new DatasetScope("alice", List.of("a")))
                        .build();
        var catalog = mock(io.agentscope.dataagent.dataset.MdlCatalog.class);
        var policy = mock(io.agentscope.dataagent.dataset.FactQueryWindowPolicy.class);
        org.mockito.Mockito.doThrow(new DatasetException("SQL_TIME_WINDOW_REJECTED", 422))
                .when(policy)
                .requireAllowed(ctx, "a", "SELECT SUM(o.amount) FROM orders o", "run_sql");
        var client = new WrenScopedMcpClient(ctx, "a", access, gateway, projects, catalog, policy);
        assertThatThrownBy(
                        () ->
                                client.callTool(
                                                "run_sql",
                                                Map.of("sql", "SELECT SUM(o.amount) FROM orders o"))
                                        .block())
                .hasMessageContaining("SQL_TIME_WINDOW_REJECTED");
        verify(gateway, never()).call(anyString(), anyString(), anyMap());
        org.mockito.Mockito.verifyNoInteractions(catalog);
    }

    @Test
    void duplicateSuccessfulQueryPreservesExecutionReceiptAndStillChecksAccess() throws Exception {
        grant("alice", "a");
        var client = client("alice", "a");
        var args = Map.<String, Object>of("sql", "SELECT 1");
        when(gateway.call("a", "run_sql", args))
                .thenReturn(new WrenQueryGateway.WrenCallResult(true, "{\"rows\":[[1]]}"));
        var first = client.callTool("run_sql", args).block();
        var second = client.callTool("run_sql", args).block();
        String firstText = ((McpSchema.TextContent) first.content().get(0)).text();
        assertThat(((McpSchema.TextContent) second.content().get(0)).text()).isEqualTo(firstText);
        var receipt =
                new com.fasterxml.jackson.databind.ObjectMapper()
                        .readTree(
                                firstText.substring(
                                        "[WREN_QUERY_RECEIPT]".length(), firstText.indexOf('\n')));
        assertThat(receipt.path("groupId").asText()).isEqualTo("a");
        assertThat(receipt.path("tool").asText()).isEqualTo("run_sql");
        assertThat(receipt.path("sql").asText()).isEqualTo("SELECT 1");
        assertThat(receipt.has("modelVersion")).isFalse();
        verify(gateway, org.mockito.Mockito.times(1)).call("a", "run_sql", args);
        when(groups.queryGroups("alice", List.of("a"))).thenReturn(List.of());
        assertThatThrownBy(() -> client.callTool("run_sql", args).block())
                .isInstanceOf(DatasetException.class);
    }

    /** spec149 P7-2: a caliber knowledge base never runs raw SQL, whatever the table. */
    @Test
    void caliberKnowledgeBasesRefuseRunSql() {
        var entity = new DatasetGroupEntity("a", "alice", "a", "");
        entity.setMdlVersion(1);
        entity.setKnowledgeMode(DatasetGroupEntity.MODE_CALIBER);
        when(groups.queryGroups("alice", List.of("a"))).thenReturn(List.of(entity));
        doReturn(List.of(sqlTool)).when(gateway).listTools("a");
        var client = client("alice", "a");
        assertThatThrownBy(() -> client.callTool("run_sql", Map.of("sql", "SELECT 1")).block())
                .hasMessageContaining("口径问数知识库，只能用 query_cube");
        verify(gateway, never()).call(anyString(), anyString(), anyMap());
    }

    /**
     * spec160 (ADR0161): with a published detail table, run_sql reaches only its entry, keeps
     * refusing caliber tables, and a revoked user is refused before the query runs.
     */
    @Test
    void caliberKnowledgeBasesRunSqlOnlyOnDetailEntries(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path published) throws Exception {
        io.agentscope.dataagent.dataset.DetailDeclarationTest.write(
                published,
                "models/rpt_play/metadata.yml",
                io.agentscope.dataagent.dataset.DetailDeclarationTest.PLAY_MODEL);
        io.agentscope.dataagent.dataset.DetailDeclarationTest.write(
                published,
                "models/active/metadata.yml",
                io.agentscope.dataagent.dataset.DetailDeclarationTest.ACTIVE_MODEL);
        io.agentscope.dataagent.dataset.DetailDeclarationTest.write(
                published,
                "calibers/active.yml",
                io.agentscope.dataagent.dataset.DetailDeclarationTest.ACTIVE);
        io.agentscope.dataagent.dataset.DetailDeclarationTest.write(
                published,
                "details/play.yml",
                io.agentscope.dataagent.dataset.DetailDeclarationTest.PLAY);
        io.agentscope.dataagent.dataset.CaliberCompiler.sync(published);
        when(projects.publishedRoot("a")).thenReturn(published);
        var entity = new DatasetGroupEntity("a", "alice", "a", "");
        entity.setMdlVersion(1);
        entity.setKnowledgeMode(DatasetGroupEntity.MODE_CALIBER);
        when(groups.queryGroups("alice", List.of("a"))).thenReturn(List.of(entity));
        doReturn(List.of(sqlTool)).when(gateway).listTools("a");
        var client = client("alice", "a");
        String sql =
                "SELECT pid, SUM(vv) FROM play_detail WHERE dayid = '2026-12-06'"
                        + " AND scene_type_five = '咪咕视频APP' GROUP BY pid";
        var args = Map.<String, Object>of("sql", sql);
        when(gateway.call("a", "run_sql", args))
                .thenReturn(new WrenQueryGateway.WrenCallResult(true, "{\"rows\":[[\"1\",2]]}"));

        assertThat(client.callTool("run_sql", args).block().isError()).isFalse();
        assertThatThrownBy(
                        () ->
                                client.callTool("run_sql", Map.of("sql", "SELECT cnt FROM active"))
                                        .block())
                .hasMessageContaining("汇总指标表只能用 query_cube");
        assertThatThrownBy(
                        () ->
                                client.callTool(
                                                "run_sql",
                                                Map.of(
                                                        "sql",
                                                        "SELECT * FROM rpt_play WHERE dayid ="
                                                                + " '2026-12-06'"))
                                        .block())
                .hasMessageContaining("对象统计表的原表");
        // Another user without QUERY on the knowledge base sees nothing.
        when(groups.queryGroups("bob", List.of("a"))).thenReturn(List.of());
        assertThatThrownBy(() -> client("bob", "a").callTool("run_sql", args).block())
                .isInstanceOf(DatasetException.class);
        // Revoked: refused before the query runs again.
        when(groups.queryGroups("alice", List.of("a"))).thenReturn(List.of());
        assertThatThrownBy(
                        () ->
                                client.callTool("run_sql", Map.of("sql", sql + " ORDER BY 2 DESC"))
                                        .block())
                .isInstanceOf(DatasetException.class);
        verify(gateway, org.mockito.Mockito.times(1)).call(anyString(), anyString(), anyMap());
    }

    /**
     * spec168 (ADR0171): a caliber knowledge base offers table cards and name search in place of
     * the official reading tools; both answer from the published snapshot only for a user who
     * may query it now, and never reach Wren.
     */
    @Test
    void caliberKnowledgeBasesOfferTableCardsInsteadOfOfficialReadingTools(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path published) throws Exception {
        io.agentscope.dataagent.dataset.DetailDeclarationTest.write(
                published,
                "models/active/metadata.yml",
                io.agentscope.dataagent.dataset.DetailDeclarationTest.ACTIVE_MODEL);
        io.agentscope.dataagent.dataset.DetailDeclarationTest.write(
                published,
                "calibers/active.yml",
                io.agentscope.dataagent.dataset.DetailDeclarationTest.ACTIVE);
        io.agentscope.dataagent.dataset.CaliberCompiler.sync(published);
        when(projects.publishedRoot("a")).thenReturn(published);
        var entity = new DatasetGroupEntity("a", "alice", "a", "");
        entity.setMdlVersion(1);
        entity.setKnowledgeMode(DatasetGroupEntity.MODE_CALIBER);
        when(groups.queryGroups("alice", List.of("a"))).thenReturn(List.of(entity));
        McpSchema.Tool cube = named("query_cube");
        doReturn(List.of(sqlTool, cube, named("get_instructions"), named("recall_queries")))
                .when(gateway)
                .listTools("a");
        var client = client("alice", "a").withLayeredContext(true);

        assertThat(client.listTools().block().stream().map(McpSchema.Tool::name))
                .containsExactlyInAnyOrder(
                        "run_sql", "query_cube", "open_table", "find_names", "compute");
        String card =
                text(client.callTool("open_table", Map.of("table", "active_metrics")).block());
        assertThat(card).contains("# active_metrics", "咪咕视频APP");
        assertThat(
                        text(
                                client.callTool(
                                                "find_names",
                                                Map.of(
                                                        "table",
                                                        "active_metrics",
                                                        "words",
                                                        List.of("视频APP")))
                                        .block()))
                .contains("「视频APP」：咪咕视频APP（口径）");
        assertThatThrownBy(() -> client.callTool("open_table", Map.of("table", "orders")).block())
                .hasMessageContaining("表目录里没有「orders」");
        // Another user without QUERY sees nothing, not even the table card.
        when(groups.queryGroups("bob", List.of("a"))).thenReturn(List.of());
        assertThatThrownBy(
                        () ->
                                client("bob", "a")
                                        .withLayeredContext(true)
                                        .callTool("open_table", Map.of("table", "active_metrics"))
                                        .block())
                .isInstanceOf(DatasetException.class);
        // Revoked while queued: refused on the next call.
        when(groups.queryGroups("alice", List.of("a"))).thenReturn(List.of());
        assertThatThrownBy(
                        () ->
                                client.callTool("open_table", Map.of("table", "active_metrics"))
                                        .block())
                .isInstanceOf(DatasetException.class);
        verify(gateway, never()).call(anyString(), anyString(), anyMap());
    }

    /** spec168: an ordinary knowledge base keeps the official tools and has no table cards. */
    @Test
    void ordinaryKnowledgeBasesHaveNoTableCards() {
        grant("alice", "a");
        doReturn(List.of(sqlTool, named("get_instructions"))).when(gateway).listTools("a");
        var client = client("alice", "a").withLayeredContext(true);
        assertThat(client.listTools().block().stream().map(McpSchema.Tool::name))
                .containsExactlyInAnyOrder("run_sql", "get_instructions");
        assertThatThrownBy(() -> client.callTool("open_table", Map.of("table", "orders")).block())
                .hasMessageContaining("当前知识库不提供 open_table");
    }

    /** spec181: values are searched within the QUERY permission, checked on every call. */
    @Test
    void ordinaryKnowledgeBasesSearchTheirShippedValues(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path published) throws Exception {
        grant("alice", "a");
        doReturn(List.of(named("run_sql"))).when(gateway).listTools("a");
        when(projects.publishedRoot("a")).thenReturn(published);
        var client = client("alice", "a");
        assertThat(client.listTools().block())
                .extracting(McpSchema.Tool::name)
                .doesNotContain("find_names");
        java.nio.file.Files.createDirectories(published.resolve("name-catalogs"));
        java.nio.file.Files.writeString(
                published.resolve("name-catalogs/values.sales.json"),
                """
                {"period":"202611","time":{"column":"period","grain":"month","format":"yyyymm"},
                 "columns":[{"name":"area","values":["华东","华南"]}]}
                """);
        assertThat(client.listTools().block())
                .extracting(McpSchema.Tool::name)
                .contains("find_names")
                .doesNotContain("open_table");
        Map<String, Object> words = Map.of("table", "sales", "words", List.of("华东区"));
        assertThat(text(client.callTool("find_names", words).block())).contains("华东（area）");

        // A total of nothing names the values that exist.
        Map<String, Object> sum =
                Map.of("sql", "SELECT SUM(uv) uv FROM sales WHERE period='202611' AND area='华东区'");
        when(gateway.call("a", "run_sql", sum))
                .thenReturn(
                        new WrenQueryGateway.WrenCallResult(
                                true, "{\"columns\":[\"uv\"],\"rows\":[[null]]}"));
        assertThat(text(client.callTool("run_sql", sum).block())).contains("取值核对", "「华东区」");
        assertThatThrownBy(
                        () ->
                                client.callTool(
                                                "run_sql",
                                                Map.of("sql", "SELECT SUM(uv) FROM sales"))
                                        .block())
                .hasMessageContaining("统计表")
                .hasMessageContaining("period = '");

        // Others never see the values, and neither does the user once access is gone.
        assertThatThrownBy(() -> client("bob", "a").callTool("find_names", words).block())
                .isInstanceOf(DatasetException.class);
        when(groups.queryGroups("alice", List.of("a"))).thenReturn(List.of());
        assertThatThrownBy(() -> client.callTool("find_names", words).block())
                .isInstanceOf(DatasetException.class);
    }

    private static McpSchema.Tool named(String name) {
        return new McpSchema.Tool(
                name,
                null,
                name,
                new McpSchema.JsonSchema("object", Map.of(), List.of(), false, null, null),
                null,
                null,
                null);
    }

    private static String text(McpSchema.CallToolResult result) {
        return ((McpSchema.TextContent) result.content().get(0)).text();
    }

    @Test
    void failedQueriesAreNotCached() {
        grant("alice", "a");
        var client = client("alice", "a");
        var args = Map.<String, Object>of("sql", "SELECT 1");
        when(gateway.call("a", "run_sql", args))
                .thenReturn(
                        new WrenQueryGateway.WrenCallResult(false, "error"),
                        new WrenQueryGateway.WrenCallResult(true, "{\"rows\":[[1]]}"));
        assertThat(client.callTool("run_sql", args).block().isError()).isTrue();
        assertThat(client.callTool("run_sql", args).block().isError()).isFalse();
        verify(gateway, org.mockito.Mockito.times(2)).call("a", "run_sql", args);
    }

    /** One retry covers a passing fault; the same failing query is then no longer sent. */
    @Test
    void theSameFailingQueryIsNotSentAThirdTime() {
        grant("alice", "a");
        var client = client("alice", "a");
        var args = Map.<String, Object>of("sql", "SELECT 1");
        when(gateway.call(eq("a"), eq("run_sql"), anyMap()))
                .thenReturn(new WrenQueryGateway.WrenCallResult(false, "Unknown dimension 'x'"));
        assertThat(text(client.callTool("run_sql", args).block()))
                .isEqualTo("Unknown dimension 'x'");
        assertThat(text(client.callTool("run_sql", args).block()))
                .contains("Unknown dimension 'x'", "已经失败 2 次");
        var third = client.callTool("run_sql", args).block();
        assertThat(third.isError()).isTrue();
        assertThat(text(third)).contains("Unknown dimension 'x'", "没有再执行");
        verify(gateway, org.mockito.Mockito.times(2)).call("a", "run_sql", args);
        // Another query is not affected, and access is still checked first.
        client.callTool("run_sql", Map.of("sql", "SELECT 2")).block();
        verify(gateway).call("a", "run_sql", Map.of("sql", "SELECT 2"));
        when(groups.queryGroups("alice", List.of("a"))).thenReturn(List.of());
        assertThatThrownBy(() -> client.callTool("run_sql", args).block())
                .isInstanceOf(DatasetException.class);
    }

    /** A refusal keeps its reason; repeated unchanged, it also says to stop. */
    @Test
    void theSameRefusedQueryIsToldToStop(@TempDir Path published) throws Exception {
        var client = lookupClient(published, "会员有多少");
        Map<String, Object> args =
                Map.of(
                        "cube", "vip_metrics",
                        "measures", List.of("members"),
                        "filters", List.of("period:gte:20261201", "period:lte:20261205"));
        assertThatThrownBy(() -> client.callTool("query_cube", args).block())
                .hasMessageContaining("groupBy 中加入 period")
                .hasMessageNotContaining("已经失败");
        assertThatThrownBy(() -> client.callTool("query_cube", args).block())
                .hasMessageContaining("groupBy 中加入 period")
                .hasMessageContaining("已经失败 2 次");
        verify(gateway, never()).call(eq("a"), eq("query_cube"), anyMap());
    }

    /** A name first refused is accepted, and run, once a result of the turn showed it. */
    @Test
    void aQueryRefusedTwiceStillRunsWhenItLaterStands(@TempDir Path published) throws Exception {
        var client = lookupClient(published, "会员有多少");
        when(gateway.call(eq("a"), eq("query_cube"), anyMap()))
                .thenReturn(
                        new WrenQueryGateway.WrenCallResult(
                                true,
                                "{\"columns\":[\"kind_dim\",\"members\"],\"rows\":[[\"足球\",6]]}"));
        for (int i = 0; i < 2; i++)
            assertThatThrownBy(() -> client.callTool("query_cube", footballQuery()).block())
                    .isInstanceOf(DatasetException.class);
        client.callTool("query_cube", screenQuery()).block();
        assertThat(client.callTool("query_cube", footballQuery()).block().isError()).isFalse();
    }

    private final DatasetGroupService groups = mock(DatasetGroupService.class);
    private final io.agentscope.dataagent.dataset.ExternalDataSourceAccess sources =
            mock(io.agentscope.dataagent.dataset.ExternalDataSourceAccess.class);
    private final WrenQueryAccess access =
            new WrenQueryAccess(groups, new ConversationScopeRegistry(), sources);
    private final WrenQueryGateway gateway = mock(WrenQueryGateway.class, CALLS_REAL_METHODS);
    private final WrenPublishedProject projects = mock(WrenPublishedProject.class);
    private final McpSchema.Tool sqlTool =
            new McpSchema.Tool(
                    "run_sql",
                    null,
                    "执行官方只读查询",
                    new McpSchema.JsonSchema(
                            "object",
                            Map.of("sql", Map.of("type", "string")),
                            List.of("sql"),
                            false,
                            null,
                            null),
                    null,
                    null,
                    null);

    private WrenScopedMcpClient client(String user, String group) {
        RuntimeContext context = mock(RuntimeContext.class);
        when(context.getUserId()).thenReturn(user);
        when(context.get(DatasetScope.class)).thenReturn(new DatasetScope(user, List.of(group)));
        return new WrenScopedMcpClient(context, group, access, gateway, projects);
    }

    private void grant(String user, String group) {
        var entity = new DatasetGroupEntity(group, user, group, "");
        entity.setMdlVersion(1);
        when(groups.queryGroups(user, List.of(group))).thenReturn(List.of(entity));
        doReturn(List.of(sqlTool)).when(gateway).listTools(group);
    }

    /** spec169: query_cube takes the structured plan; the official properties stay as they are. */
    @Test
    void theCaliberQueryTakesTheStructuredPlan() {
        var cube =
                new McpSchema.Tool(
                        "query_cube",
                        null,
                        "官方 Cube 查询",
                        new McpSchema.JsonSchema(
                                "object",
                                Map.of("cube", Map.of("type", "string")),
                                List.of("cube"),
                                false,
                                null,
                                null),
                        null,
                        null,
                        null);
        var planned = WrenScopedMcpClient.withPlan(cube);
        assertThat(planned.inputSchema().properties())
                .containsKeys("cube", "scope", "groupBy", "analysis", "assumptions", "separate");
        assertThat(planned.inputSchema().required()).containsExactly("cube", "measures");
        assertThat(planned.inputSchema().properties().get("cube").toString()).contains("必填");
        assertThat(WrenScopedMcpClient.withPlan(sqlTool)).isSameAs(sqlTool);
    }

    @Test
    void nativeRegistrationExposesOfficialSchemaAndExecutesWithoutEnvelope() {
        grant("alice", "a");
        var client = client("alice", "a");
        var toolkit = new Toolkit();
        toolkit.registerMcpClient(client).block();
        assertThat(toolkit.getToolSchemas()).hasSize(1);
        assertThat(toolkit.getToolSchemas().get(0).getName()).isEqualTo("run_sql");
        assertThat(toolkit.getToolSchemas().get(0).getParameters())
                .containsEntry("required", List.of("sql"));
        var args = Map.<String, Object>of("sql", "SELECT 1 LIMIT 1");
        when(gateway.call("a", "run_sql", args))
                .thenReturn(new WrenQueryGateway.WrenCallResult(true, "{\"rows\":[[1]]}"));
        var result =
                toolkit.callTool(
                                ToolCallParam.builder()
                                        .toolUseBlock(
                                                ToolUseBlock.builder()
                                                        .id("q1")
                                                        .name("run_sql")
                                                        .content("{\"sql\":\"SELECT 1 LIMIT 1\"}")
                                                        .input(args)
                                                        .build())
                                        .input(args)
                                        .build())
                        .block();
        assertThat(result).isNotNull();
        verify(gateway).call("a", "run_sql", args);
    }

    @ParameterizedTest
    @ValueSource(strings = {"day", "month"})
    void defaultsMissingPeriodInOneWrenCallAndReportsItOnlyWhenApplied(
            String grain, @TempDir Path published) throws Exception {
        grant("alice", "a");
        var cubeTool =
                new McpSchema.Tool(
                        "query_cube",
                        null,
                        "指标查询",
                        new McpSchema.JsonSchema("object", Map.of(), List.of(), false, null, null),
                        null,
                        null,
                        null);
        doReturn(List.of(cubeTool)).when(gateway).listTools("a");
        Files.createDirectories(published.resolve("models/activity"));
        Files.writeString(
                published.resolve("models/activity/metadata.yml"),
                """
                name: activity
                columns:
                  - {name: product, type: VARCHAR}
                  - {name: period_id, type: VARCHAR}
                  - {name: active, type: BIGINT}
                """);
        boolean daily = grain.equals("day");
        Files.createDirectories(published.resolve("calibers"));
        Files.writeString(
                published.resolve("calibers/activity.yml"),
                """
                model: activity
                name: activity
                scenario:
                  subject: 活跃用户
                  time: {column: period_id, grain: %s, format: %s}
                  measures:
                    - {column: active, name: users}
                calibers:
                  - {name: App, where: {product: App}}
                """
                        .formatted(grain, daily ? "yyyyMMdd" : "yyyyMM"));
        io.agentscope.dataagent.dataset.CaliberCompiler.sync(published);
        when(projects.publishedRoot("a")).thenReturn(published);
        var context =
                RuntimeContext.builder()
                        .userId("alice")
                        .put(DatasetScope.class, new DatasetScope("alice", List.of("a")))
                        .build();
        var clock = Clock.fixed(Instant.parse("2026-12-09T17:00:00Z"), ZoneId.of("Asia/Shanghai"));
        var client = new WrenScopedMcpClient(context, "a", access, gateway, projects, null, clock);
        var original =
                Map.<String, Object>of(
                        "cube",
                        "activity_metrics",
                        "measures",
                        List.of("users"),
                        "filters",
                        List.of("caliber:eq:App"));
        var expected = new LinkedHashMap<>(original);
        String from = daily ? "20261208" : "202611";
        String to = from;
        expected.put("filters", List.of("caliber:eq:App", "period:eq:" + from));
        when(gateway.call(eq("a"), eq("query_cube"), anyMap()))
                .thenReturn(
                        new WrenQueryGateway.WrenCallResult(
                                true, "{\"columns\":[\"users\"],\"rows\":[[8]]}"));

        var result = client.callTool("query_cube", original).block();
        assertThat(result.isError()).isFalse();
        String content = ((McpSchema.TextContent) result.content().get(0)).text();
        var receipt =
                new ObjectMapper()
                        .readTree(
                                content.lines()
                                        .findFirst()
                                        .orElseThrow()
                                        .substring("[WREN_QUERY_RECEIPT]".length()));
        assertThat(receipt.path("defaultPeriod").path("grain").asText()).isEqualTo(grain);
        assertThat(receipt.path("defaultPeriod").path("from").asText()).isEqualTo(from);
        assertThat(receipt.path("defaultPeriod").path("to").asText()).isEqualTo(to);
        assertThat(content).contains(daily ? "前日（20261208）" : "上月（202611）");

        var explicit = client.callTool("query_cube", expected).block();
        String explicitContent = ((McpSchema.TextContent) explicit.content().get(0)).text();
        assertThat(explicitContent)
                .contains("[WREN_QUERY_RECEIPT]")
                .doesNotContain("defaultPeriod", "用户没说日期");
        // One point query finds the newest period, then the question itself runs once.
        verify(gateway, org.mockito.Mockito.times(2)).call(eq("a"), eq("query_cube"), anyMap());
        verify(gateway).call("a", "query_cube", expected);

        // spec181: a period without rows is an aggregate over nothing, not several rows.
        var none = new LinkedHashMap<>(original);
        none.put(
                "filters",
                List.of("caliber:eq:App", "period:eq:" + (daily ? "20261209" : "202612")));
        stubRegrouped(none, "[]");
        var empty = client.callTool("query_cube", none).block();
        assertThat(((McpSchema.TextContent) empty.content().get(0)).text())
                .contains("没有返回记录", "本表最新一期是 " + from)
                .doesNotContain("对应了多行");
        // Rows are there but no single value: still refused.
        var several = new LinkedHashMap<>(none);
        several.put("limit", 5);
        stubRegrouped(several, "[[null,\"x\"]]");
        assertThatThrownBy(() -> client.callTool("query_cube", several).block())
                .hasMessageContaining("对应了多行");
    }

    /** The query answers one row of nulls; grouped by period it answers {@code rows}. */
    private void stubRegrouped(Map<String, Object> query, String rows) {
        var grouped = new LinkedHashMap<>(query);
        grouped.put("dimensions", List.of("period"));
        when(gateway.call("a", "query_cube", query))
                .thenReturn(
                        new WrenQueryGateway.WrenCallResult(
                                true, "{\"columns\":[\"users\"],\"rows\":[[null]]}"));
        when(gateway.call("a", "query_cube", grouped))
                .thenReturn(
                        new WrenQueryGateway.WrenCallResult(
                                true,
                                "{\"columns\":[\"users\",\"period\"],\"rows\":" + rows + "}"));
    }

    /** spec149 P4: a caliber Cube query that would add calibers or guess a name never runs. */
    @Test
    void caliberCubeQueriesAreCheckedBeforeExecution(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path published) throws Exception {
        grant("alice", "a");
        var cubeTool =
                new McpSchema.Tool(
                        "query_cube",
                        null,
                        "指标查询",
                        new McpSchema.JsonSchema("object", Map.of(), List.of(), false, null, null),
                        null,
                        null,
                        null);
        doReturn(List.of(sqlTool, cubeTool)).when(gateway).listTools("a");
        java.nio.file.Files.createDirectories(published.resolve("models/vip_m"));
        java.nio.file.Files.writeString(
                published.resolve("models/vip_m/metadata.yml"),
                "name: vip_m\n"
                        + "columns:\n"
                        + "  - {name: cnt_zd, type: BIGINT}\n"
                        + "  - {name: vip_type_6, type: VARCHAR}\n");
        java.nio.file.Files.createDirectories(published.resolve("calibers"));
        java.nio.file.Files.writeString(
                published.resolve("calibers/vip.yml"),
                "model: vip_m\n"
                        + "name: vip\n"
                        + "scenario:\n"
                        + "  subject: 会员规模\n"
                        + "  measures:\n"
                        + "    - {column: cnt_zd, name: members}\n"
                        + "calibers:\n"
                        + "  - {name: 足球通, where: {vip_type_6: 足球通会员}}\n");
        io.agentscope.dataagent.dataset.CaliberCompiler.sync(published);
        when(projects.publishedRoot("a")).thenReturn(published);
        var client = client("alice", "a");

        assertThatThrownBy(
                        () ->
                                client.callTool(
                                                "query_cube",
                                                Map.of(
                                                        "cube",
                                                        "vip_metrics",
                                                        "measures",
                                                        List.of("members")))
                                        .block())
                .hasMessageContaining("不能跨口径相加");
        assertThatThrownBy(
                        () ->
                                client.callTool(
                                                "query_cube",
                                                Map.of(
                                                        "cube",
                                                        "vip_metrics",
                                                        "measures",
                                                        List.of("members"),
                                                        "filters",
                                                        List.of("caliber:in:足球会员")))
                                        .block())
                .hasMessageContaining("可能对应：足球通");
        assertThatThrownBy(
                        () ->
                                client.callTool(
                                                "query_cube",
                                                Map.of(
                                                        "cube",
                                                        "vip_metrics",
                                                        "measures",
                                                        List.of("members"),
                                                        "filters",
                                                        List.of("caliber:in:足球通"),
                                                        "time_dimension",
                                                        "period:month:2026-10-01,2026-10-01"))
                                        .block())
                .hasMessageContaining("period:month:2026-10-01,2026-11-01");
        // spec149 P5: the raw table of a published caliber list is read through its Cube.
        assertThatThrownBy(
                        () ->
                                client.callTool(
                                                "run_sql",
                                                Map.of(
                                                        "sql",
                                                        "SELECT SUM(cnt_zd) FROM vip_m WHERE"
                                                                + " vip_type_6 = '足球'"))
                                        .block())
                .hasMessageContaining("请用指标 vip_metrics 的 query_cube");
        verify(gateway, never()).call(anyString(), anyString(), anyMap());

        var ok =
                Map.<String, Object>of(
                        "cube",
                        "vip_metrics",
                        "measures",
                        List.of("members"),
                        "filters",
                        List.of("caliber:in:足球通"));
        when(gateway.call("a", "query_cube", ok))
                .thenReturn(new WrenQueryGateway.WrenCallResult(true, "{\"rows\":[[1]]}"));
        assertThat(client.callTool("query_cube", ok).block().isError()).isFalse();

        // spec149 P7: an empty measure means one result met several rows; it is refused and
        // not cached, so a corrected retry still reaches Wren.
        var open = new java.util.LinkedHashMap<String, Object>(ok);
        open.put("limit", 10);
        when(gateway.call("a", "query_cube", open))
                .thenReturn(
                        new WrenQueryGateway.WrenCallResult(
                                true, "{\"columns\":[\"members\"],\"rows\":[{\"members\":null}]}"));
        assertThatThrownBy(() -> client.callTool("query_cube", open).block())
                .hasMessageContaining("1 个结果为空");
        assertThatThrownBy(() -> client.callTool("query_cube", open).block())
                .hasMessageContaining("1 个结果为空");
        verify(gateway, org.mockito.Mockito.times(2)).call("a", "query_cube", open);

        // 2026-11-25: rows of a caliber Cube are never totalled by the platform (the model
        // quoted such a total as "篮球通和足球通合计").
        var two = new java.util.LinkedHashMap<String, Object>(ok);
        two.put("limit", 20);
        when(gateway.call("a", "query_cube", two))
                .thenReturn(
                        new WrenQueryGateway.WrenCallResult(
                                true,
                                "{\"columns\":[\"caliber\",\"members\"],\"rows\":[[\"足球通\",10],[\"篮球通\",3]],"
                                    + "\"row_count\":2,\"truncated\":false}"));
        String text =
                client.callTool("query_cube", two).block().content().stream()
                        .map(c -> ((McpSchema.TextContent) c).text())
                        .collect(java.util.stream.Collectors.joining());
        assertThat(text).contains("足球通").doesNotContain("逐列合计");
        // spec158 C: the receipt names the calibers read, for the card shown with the answer.
        assertThat(text)
                .contains("\"caliber\":{\"subject\":\"会员规模\"")
                .contains("\"condition\":\"vip_type_6=足球通会员\"")
                .doesNotContain("\"name\":\"篮球通\"");
        // The user decided calibers are never added, even on request.
        assertThat(text).contains("任何情况下都不能相加", "不要给出合计");
        assertThat(io.agentscope.dataagent.dataset.CaliberQueryGate.noSumNote("{\"rows\":[[1]]}"))
                .isEmpty();
    }

    @Test
    void foreignScopeCannotDiscoverAndRevocationInvalidatesExistingClient() {
        grant("alice", "a");
        when(groups.queryGroups("bob", List.of("a"))).thenReturn(List.of());
        assertThatThrownBy(() -> client("bob", "a").listTools().block())
                .isInstanceOf(DatasetException.class);
        var client = client("alice", "a");
        client.initialize().block();
        when(groups.queryGroups("alice", List.of("a"))).thenReturn(List.of());
        assertThatThrownBy(() -> client.callTool("run_sql", Map.of("sql", "SELECT 1")).block())
                .isInstanceOf(DatasetException.class);
        verify(gateway, never()).call(anyString(), anyString(), anyMap());
    }

    @Test
    void queuedCallRechecksRevocationBeforeExecution() {
        grant("alice", "a");
        doAnswer(
                        invocation -> {
                            when(groups.queryGroups("alice", List.of("a"))).thenReturn(List.of());
                            invocation.<Runnable>getArgument(3).run();
                            throw new AssertionError("Revoked call reached execution");
                        })
                .when(gateway)
                .callAuthorized(eq("a"), eq("run_sql"), anyMap(), any());
        assertThatThrownBy(
                        () ->
                                client("alice", "a")
                                        .callTool("run_sql", Map.of("sql", "SELECT 1"))
                                        .block())
                .isInstanceOf(DatasetException.class);
    }

    @Test
    void queuedQueryCannotRunAfterAnotherDatasetRequiresModeling() {
        grant("alice", "a");
        doAnswer(
                        invocation -> {
                            var pending = new DatasetGroupEntity("a", "alice", "a", "");
                            pending.setMdlVersion(1);
                            org.springframework.test.util.ReflectionTestUtils.setField(
                                    pending, "modelingRevision", 1L);
                            when(groups.queryGroups("alice", List.of("a")))
                                    .thenReturn(List.of(pending));
                            invocation.<Runnable>getArgument(3).run();
                            throw new AssertionError("Unpublished data reached execution");
                        })
                .when(gateway)
                .callAuthorized(eq("a"), eq("run_sql"), anyMap(), any());
        assertThatThrownBy(
                        () ->
                                client("alice", "a")
                                        .callTool("run_sql", Map.of("sql", "SELECT 1"))
                                        .block())
                .isInstanceOf(DatasetException.class)
                .hasMessageContaining("发布");
    }

    @Test
    void writeToolsAndMutatingSqlAreDeniedAndCloseDoesNotStopSharedEngine() {
        grant("alice", "a");
        var write =
                new McpSchema.Tool(
                        "store_query", null, "write", sqlTool.inputSchema(), null, null, null);
        doReturn(List.of(sqlTool, write)).when(gateway).listTools("a");
        var client = client("alice", "a");
        assertThat(client.listTools().block()).containsExactly(sqlTool);
        assertThatThrownBy(() -> client.callTool("store_query", Map.of()).block())
                .isInstanceOf(DatasetException.class);
        assertThatThrownBy(
                        () ->
                                client.callTool("run_sql", Map.of("sql", "DELETE FROM orders"))
                                        .block())
                .isInstanceOf(RuntimeException.class);
        client.close();
        assertThatThrownBy(() -> client.listTools().block()).isInstanceOf(DatasetException.class);
        verify(gateway, never()).invalidate(anyString());
        verify(gateway, never()).call(anyString(), anyString(), anyMap());
    }

    @Test
    void separateClientsKeepProjectBindingsAndPreserveOfficialErrors() {
        grant("alice", "a");
        grant("bob", "b");
        when(gateway.call(eq("a"), eq("run_sql"), anyMap()))
                .thenReturn(new WrenQueryGateway.WrenCallResult(true, "A"));
        when(gateway.call(eq("b"), eq("run_sql"), anyMap()))
                .thenReturn(new WrenQueryGateway.WrenCallResult(false, "B error"));
        var results =
                reactor.core.publisher.Mono.zip(
                                client("alice", "a")
                                        .callTool(
                                                "run_sql",
                                                Map.of("sql", "SELECT 1"),
                                                Map.of("group_id", "b")),
                                client("bob", "b").callTool("run_sql", Map.of("sql", "SELECT 2")))
                        .block();
        assertThat(results.getT1().isError()).isFalse();
        assertThat(results.getT2().isError()).isTrue();
        assertThat(((McpSchema.TextContent) results.getT1().content().get(0)).text())
                .contains("\"groupId\":\"a\"", "A");
        assertThat(((McpSchema.TextContent) results.getT2().content().get(0)).text())
                .isEqualTo("B error");
    }

    /** spec102: no query before the user confirms the card; analysis receipts are not examples. */
    @Test
    void analysisTurnsQueryOnlyAfterConfirmationAndAreReceiptedAsAnalysis() {
        grant("alice", "a");
        var args = Map.<String, Object>of("sql", "SELECT 1");
        when(gateway.call("a", "run_sql", Map.of("sql", "SELECT 1", "limit", 10000)))
                .thenReturn(new WrenQueryGateway.WrenCallResult(true, "{\"rows\":[[1]]}"));

        RuntimeContext pending = mock(RuntimeContext.class);
        when(pending.getUserId()).thenReturn("alice");
        when(pending.get(DatasetScope.class)).thenReturn(new DatasetScope("alice", List.of("a")));
        when(pending.get(AnalysisTurn.class)).thenReturn(new AnalysisTurn("attribution", null));
        var refused = new WrenScopedMcpClient(pending, "a", access, gateway, projects);
        assertThatThrownBy(() -> refused.callTool("run_sql", args).block())
                .isInstanceOf(DatasetException.class)
                .hasMessageContaining("用户确认参数前不执行查询");
        verify(gateway, never()).call("a", "run_sql", Map.of("sql", "SELECT 1", "limit", 10000));

        RuntimeContext confirmed = mock(RuntimeContext.class);
        when(confirmed.getUserId()).thenReturn("alice");
        when(confirmed.get(DatasetScope.class)).thenReturn(new DatasetScope("alice", List.of("a")));
        when(confirmed.get(AnalysisTurn.class))
                .thenReturn(new AnalysisTurn("attribution", "{\"metric\":\"x\"}"));
        String text =
                ((McpSchema.TextContent)
                                new WrenScopedMcpClient(confirmed, "a", access, gateway, projects)
                                        .callTool("run_sql", args)
                                        .block()
                                        .content()
                                        .get(0))
                        .text();
        assertThat(text).contains("\"queryType\":\"ANALYSIS\"");
        when(gateway.call("a", "run_sql", Map.of("sql", "SELECT 2")))
                .thenReturn(new WrenQueryGateway.WrenCallResult(true, "{\"rows\":[[2]]}"));
        assertThat(
                        ((McpSchema.TextContent)
                                        client("alice", "a")
                                                .callTool("run_sql", Map.of("sql", "SELECT 2"))
                                                .block()
                                                .content()
                                                .get(0))
                                .text())
                .doesNotContain("ANALYSIS");
    }

    private WrenScopedMcpClient analysisClient(
            io.agentscope.harness.agent.filesystem.sandbox.AbstractSandboxFilesystem fs) {
        grant("alice", "a");
        RuntimeContext context = mock(RuntimeContext.class);
        when(context.getUserId()).thenReturn("alice");
        when(context.getSessionId()).thenReturn("s-1");
        when(context.get(DatasetScope.class)).thenReturn(new DatasetScope("alice", List.of("a")));
        when(context.get(AnalysisTurn.class))
                .thenReturn(new AnalysisTurn("attribution", "{\"metric\":\"x\"}"));
        return new WrenScopedMcpClient(context, "a", access, gateway, projects)
                .withDataFiles(new QueryDataFiles(fs, null));
    }

    private io.agentscope.harness.agent.filesystem.sandbox.AbstractSandboxFilesystem acceptingFs() {
        var fs =
                mock(
                        io.agentscope.harness.agent.filesystem.sandbox.AbstractSandboxFilesystem
                                .class);
        when(fs.uploadFiles(any(), any()))
                .thenReturn(
                        List.of(
                                io.agentscope.harness.agent.filesystem.model.FileUploadResponse
                                        .success("uploaded")));
        return fs;
    }

    private static String rows(int count, boolean truncated) {
        StringBuilder rows = new StringBuilder();
        for (int i = 0; i < count; i++)
            rows.append(i == 0 ? "" : ",").append("{\"项目\":\"p" + i + "\"}");
        return "{\"columns\":[\"项目\"],\"rows\":["
                + rows
                + "],\"row_count\":"
                + count
                + ",\"truncated\":"
                + truncated
                + "}";
    }

    private String run(WrenScopedMcpClient client, String sql, String result) {
        when(gateway.call("a", "run_sql", Map.of("sql", sql, "limit", 10000)))
                .thenReturn(new WrenQueryGateway.WrenCallResult(true, result));
        return ((McpSchema.TextContent)
                        client.callTool("run_sql", Map.of("sql", sql, "limit", 1000))
                                .block()
                                .content()
                                .get(0))
                .text();
    }

    /** The model's own limit is replaced: 2026-10-31 it guessed 1000, then 2000, of 3806 rows. */
    @Test
    void analysisQueriesAlwaysAskForTheFullLimit() {
        var client = analysisClient(acceptingFs());
        assertThat(run(client, "SELECT 1", rows(3, false))).contains("\"limit\":10000");
    }

    @Test
    void largeAnalysisResultsReachTheModelAsASummaryAndTheFileStaysComplete() {
        var fs = acceptingFs();
        List<String> files = new java.util.ArrayList<>();
        when(fs.uploadFiles(any(), any()))
                .thenAnswer(
                        invocation -> {
                            for (Object entry : (List<?>) invocation.getArgument(1)) {
                                @SuppressWarnings("unchecked")
                                Map.Entry<String, byte[]> file = (Map.Entry<String, byte[]>) entry;
                                files.add(
                                        new String(
                                                file.getValue(),
                                                java.nio.charset.StandardCharsets.UTF_8));
                            }
                            return List.of(
                                    io.agentscope.harness.agent.filesystem.model.FileUploadResponse
                                            .success("uploaded"));
                        });
        String text = run(analysisClient(fs), "SELECT 2", rows(501, false));
        assertThat(text)
                .contains("\"row_count\":501", "p4", "**数据文件：** data/", "只显示前 5 行")
                .doesNotContain("p5");
        assertThat(files).singleElement().satisfies(csv -> assertThat(csv).contains("p500"));
    }

    @Test
    void smallAnalysisResultsReachTheModelWhole() {
        String text = run(analysisClient(acceptingFs()), "SELECT 3", rows(500, false));
        assertThat(text).contains("p499", "**数据文件：** data/").doesNotContain("只显示前");
    }

    /** A cut-off result must not become script input, or attribution is silently wrong. */
    @Test
    void truncatedAnalysisResultsProduceNoDataFile() {
        var fs = acceptingFs();
        String text = run(analysisClient(fs), "SELECT 4", rows(10000, true));
        assertThat(text).contains("已被截断", "未生成数据文件").doesNotContain("**数据文件：**");
        verify(fs, never()).uploadFiles(any(), any());
    }

    @Test
    void ordinaryQueriesKeepWhatTheModelAskedForAndAllRows() {
        grant("alice", "a");
        var args = Map.<String, Object>of("sql", "SELECT 5", "limit", 1000);
        when(gateway.call("a", "run_sql", args))
                .thenReturn(new WrenQueryGateway.WrenCallResult(true, rows(600, true)));
        String text =
                ((McpSchema.TextContent)
                                client("alice", "a")
                                        .callTool("run_sql", args)
                                        .block()
                                        .content()
                                        .get(0))
                        .text();
        assertThat(text).contains("p599").doesNotContain("已被截断", "只显示前");
    }

    /** spec096: official query rows reach run_python as a session CSV; the receipt stays first. */
    @Test
    void successfulQueryHandsRowsToPythonAsADataFile() {
        grant("alice", "a");
        var fs =
                mock(
                        io.agentscope.harness.agent.filesystem.sandbox.AbstractSandboxFilesystem
                                .class);
        List<String> paths = new java.util.ArrayList<>();
        List<String> contents = new java.util.ArrayList<>();
        when(fs.uploadFiles(any(), any()))
                .thenAnswer(
                        invocation -> {
                            for (Object entry : (List<?>) invocation.getArgument(1)) {
                                @SuppressWarnings("unchecked")
                                Map.Entry<String, byte[]> file = (Map.Entry<String, byte[]>) entry;
                                paths.add(file.getKey());
                                contents.add(
                                        new String(
                                                file.getValue(),
                                                java.nio.charset.StandardCharsets.UTF_8));
                            }
                            return List.of(
                                    io.agentscope.harness.agent.filesystem.model.FileUploadResponse
                                            .success("uploaded"));
                        });
        RuntimeContext context = mock(RuntimeContext.class);
        when(context.getUserId()).thenReturn("alice");
        when(context.getSessionId()).thenReturn("s-1");
        when(context.get(DatasetScope.class)).thenReturn(new DatasetScope("alice", List.of("a")));
        var client =
                new WrenScopedMcpClient(context, "a", access, gateway, projects)
                        .withDataFiles(new QueryDataFiles(fs, null));
        var args = Map.<String, Object>of("sql", "SELECT 部门, 次数 FROM t");
        when(gateway.call("a", "run_sql", args))
                .thenReturn(
                        new WrenQueryGateway.WrenCallResult(
                                true,
                                "{\"columns\":[\"部门\",\"次数\"],\"rows\":[{\"部门\":\"市场,经营部\",\"次数\":3}]}"));

        String first =
                ((McpSchema.TextContent) client.callTool("run_sql", args).block().content().get(0))
                        .text();
        assertThat(first).startsWith("[WREN_QUERY_RECEIPT]").contains("**数据文件：** data/");
        assertThat(paths).singleElement().asString().startsWith("/workspace/runpython/s-1/data/");
        assertThat(contents).containsExactly("部门,次数\n\"市场,经营部\",3\n");
        // A repeated identical query is served from the cache and still names the file.
        String second =
                ((McpSchema.TextContent) client.callTool("run_sql", args).block().content().get(0))
                        .text();
        assertThat(second).isEqualTo(first).contains("**数据文件：** data/");

        var failed = Map.<String, Object>of("sql", "SELECT 2");
        when(gateway.call("a", "run_sql", failed))
                .thenReturn(new WrenQueryGateway.WrenCallResult(false, "boom"));
        assertThat(
                        ((McpSchema.TextContent)
                                        client.callTool("run_sql", failed).block().content().get(0))
                                .text())
                .doesNotContain("数据文件");
    }

    /** spec172: the reports are read once per query; a repeated query keeps the same receipt. */
    @Test
    void receiptsNameTheReportsOfTheTablesRead() {
        grant("alice", "a");
        var args = Map.<String, Object>of("sql", "SELECT 7");
        when(gateway.call("a", "run_sql", args))
                .thenReturn(new WrenQueryGateway.WrenCallResult(true, "{\"rows\":[[7]]}"));
        var reports = mock(io.agentscope.dataagent.dataset.RelatedReports.class);
        org.mockito.Mockito.doAnswer(
                        call -> {
                            Map<String, Object> receipt = call.getArgument(0);
                            receipt.put("sources", List.of(Map.of("table", "t", "reportId", "r1")));
                            return null;
                        })
                .when(reports)
                .describe(any(), any(), any(), any(), any(), any());
        var client = client("alice", "a").withReports(reports);
        for (int i = 0; i < 2; i++)
            assertThat(
                            ((McpSchema.TextContent)
                                            client.callTool("run_sql", args)
                                                    .block()
                                                    .content()
                                                    .get(0))
                                    .text())
                    .contains("\"reportId\":\"r1\"");
        verify(reports, org.mockito.Mockito.times(1))
                .describe(any(), any(), any(), any(), any(), any());
    }

    @Test
    void queryRowsReachTheModelAsCompactArraysWithTheSameValues() {
        String official =
                """
                {
                  "columns": ["department", "user_count"],
                  "rows": [
                    {"department": "市场经营部", "user_count": 12},
                    {"department": null, "user_count": 1}
                  ],
                  "row_count": 2,
                  "truncated": false
                }\
                """;
        assertThat(WrenScopedMcpClient.compactRows(official))
                .isEqualTo(
                        "{\"columns\":[\"department\",\"user_count\"],"
                                + "\"rows\":[[\"市场经营部\",12],[null,1]],"
                                + "\"row_count\":2,\"truncated\":false}");
        assertThat(WrenScopedMcpClient.compactRows("{\"rows\": []}")).isEqualTo("{\"rows\": []}");
        assertThat(WrenScopedMcpClient.compactRows("{\"rows\":[{\"a\":1}]}\n备注")).endsWith("备注");
        assertThat(WrenScopedMcpClient.compactRows("error: x")).isEqualTo("error: x");
    }

    /** 2026-11-03 log: 18 daily counts summing to 98819 were added up in prose as 98941. */
    @Test
    void distinctCountsAveragesAndRatiosAreNotTotalled() {
        // 2026-11-03 log: daily distinct visitors were summed into a meaningless 2673.
        String daily =
                "{\"columns\":[\"访问日期\",\"访问人数\",\"访问次数\",\"人均\",\"占比\"],"
                    + "\"rows\":[[\"2026-10-01\",521,900,1.7,0.4],[\"2026-10-02\",512,800,1.6,0.6]],"
                    + "\"truncated\":false}";
        String sql =
                "SELECT DATE_FORMAT(visit_time, '%Y-%m-%d') AS 访问日期,"
                        + " COUNT(DISTINCT user_account) AS 访问人数, COUNT(*) AS `访问次数`,"
                        + " AVG(n) 人均, SUM(a) / SUM(b) AS 占比"
                        + " FROM (SELECT * FROM t WHERE x IN (SELECT y FROM u)) s GROUP BY 1";
        assertThat(WrenScopedMcpClient.nonAdditiveColumns(sql))
                .containsExactlyInAnyOrder("访问人数", "人均", "占比");
        assertThat(WrenScopedMcpClient.columnTotals(daily, sql))
                .contains("访问次数=1700")
                .doesNotContain("访问人数=", "人均=", "占比=");
        // The outermost select of a CTE query decides; unparseable SQL removes nothing.
        assertThat(
                        WrenScopedMcpClient.nonAdditiveColumns(
                                "WITH d AS (SELECT AVG(x) AS a FROM t) SELECT day, COUNT(*) AS n"
                                        + " FROM d"))
                .isEmpty();
        assertThat(WrenScopedMcpClient.nonAdditiveColumns("not sql")).isEmpty();
    }

    @Test
    void completeMultiRowResultsCarryPlatformColumnTotals() {
        String daily =
                "{\"columns\":[\"日期\",\"访问次数\",\"占比\"],"
                        + "\"rows\":[[\"2026-09-20\",1732,0.5],[\"2026-09-21\",7536,null],"
                        + "[\"2026-09-22\",644,0.25]],\"row_count\":3,\"truncated\":false}";
        assertThat(WrenScopedMcpClient.columnTotals(daily))
                .contains("按本次返回的 3 行计算", "访问次数=9912", "占比=0.75", "不要自己相加")
                .doesNotContain("日期=");
        // Truncated, single-row and non-tabular results get no totals.
        assertThat(
                        WrenScopedMcpClient.columnTotals(
                                daily.replace("\"truncated\":false", "\"truncated\":true")))
                .isEmpty();
        assertThat(
                        WrenScopedMcpClient.columnTotals(
                                "{\"columns\":[\"n\"],\"rows\":[[98819]],\"truncated\":false}"))
                .isEmpty();
        assertThat(WrenScopedMcpClient.columnTotals("error: x")).isEmpty();
    }
}
