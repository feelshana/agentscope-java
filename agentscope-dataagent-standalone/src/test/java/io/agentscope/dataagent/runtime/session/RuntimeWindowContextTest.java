package io.agentscope.dataagent.runtime.session;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.dataagent.dataset.FactQueryWindowPolicy;
import io.agentscope.dataagent.dataset.SqlWindowGate;
import io.agentscope.dataagent.dataset.WrenQueryAccess;
import io.agentscope.dataagent.web.config.DataAgentConfig;
import io.agentscope.dataagent.web.persistence.jpa.DatasetGroupEntity;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import org.junit.jupiter.api.Test;

class RuntimeWindowContextTest {
    @Test
    void serviceTimeRefreshesAcrossMidnightUsingTheSameZone() {
        var access = mock(WrenQueryAccess.class);
        var clock = mock(Clock.class);
        when(clock.getZone()).thenReturn(ZoneId.of("Asia/Shanghai"));
        when(clock.instant())
                .thenReturn(Instant.parse("2026-10-20T15:59:59Z"))
                .thenReturn(Instant.parse("2026-10-20T16:00:01Z"));
        var context = RuntimeContext.builder().userId("alice").build();
        when(access.visible(context)).thenReturn(List.of());
        var middleware = new WrenQueryContextMiddleware(access, null, clock);
        assertThat(middleware.onSystemPrompt(null, context, "base").block())
                .contains("当前时间：2026-10-20T23:59:59+08:00", "当前日期：2026-10-20", "服务时区：Asia/Shanghai")
                // No knowledge base selected: ask the user to pick one, never work around it.
                .contains("本轮未选择知识库", "不要用 run_python");
        assertThat(middleware.onSystemPrompt(null, context, "base").block())
                .contains("当前时间：2026-10-21T00:00:01+08:00", "当前日期：2026-10-21", "服务时区：Asia/Shanghai")
                .doesNotContain("当前日期：2026-10-20");
    }

    @Test
    void officialWorkflowPromptIsPassedThroughVerbatimAndNeverBlocksTheTurn() {
        var access = mock(WrenQueryAccess.class);
        var policy = mock(FactQueryWindowPolicy.class);
        var gateway = mock(io.agentscope.dataagent.runtime.wren.WrenQueryGateway.class);
        var ctx = RuntimeContext.builder().userId("alice").build();
        var group = new DatasetGroupEntity("g", "owner", "uploads", "");
        when(access.visible(ctx)).thenReturn(List.of(group));
        when(policy.rules("g")).thenReturn(List.of());
        String official =
                "Follow this workflow to answer a data question:\n1. Read the `wren://mdl`";
        when(gateway.workflowPrompt("g")).thenReturn(official);
        String mdl = "{\"models\":[{\"name\":\"orders\"}],\"views\":[]}";
        when(gateway.mdlResource("g")).thenReturn(mdl);

        assertThat(
                        new WrenQueryContextMiddleware(access, policy, p -> null, gateway)
                                .onSystemPrompt(null, ctx, "base")
                                .block())
                .contains("wren_workflow 原文", official, "资源 wren://mdl", mdl)
                // 2026-11-03 log: the official step 2 was skipped because the prompt made
                // get_instructions optional.
                .contains("第一次进入实际分析前，必须先调用一次官方 get_instructions")
                .doesNotContain("不必每个问题重新 load_skill、get_instructions");

        when(gateway.workflowPrompt("g")).thenThrow(new RuntimeException("instance down"));
        when(gateway.mdlResource("g")).thenThrow(new RuntimeException("instance down"));
        assertThat(
                        new WrenQueryContextMiddleware(access, policy, p -> null, gateway)
                                .onSystemPrompt(null, ctx, "base")
                                .block())
                .contains("已授权 Wren 知识库")
                .doesNotContain("wren_workflow 原文", "资源 wren://mdl");
    }

    @Test
    void dateFirstRuleAppearsOnlyForRegisteredLimitedTables() {
        String none = WrenQueryContextMiddleware.dateRules(List.of());
        assertThat(none)
                .contains("没有登记受限事实表", "不因此追问", "按当前年份理解")
                .doesNotContain("缺少日期先询问", "直接询问日期范围");
        String limited = WrenQueryContextMiddleware.dateRules(List.of("订单", "订单", "支付"));
        assertThat(limited)
                .contains("缺少日期先询问", "受限事实表：订单、支付", "直接询问日期范围", "不再确认", "不提出拆分成多次查询")
                .doesNotContain("订单、订单");

        var access = mock(WrenQueryAccess.class);
        var policy = mock(FactQueryWindowPolicy.class);
        var ctx = RuntimeContext.builder().userId("alice").build();
        var group = new DatasetGroupEntity("g", "owner", "uploads", "");
        when(access.visible(ctx)).thenReturn(List.of(group));
        when(policy.rules("g")).thenReturn(List.of());
        assertThat(
                        new WrenQueryContextMiddleware(access, policy)
                                .onSystemPrompt(null, ctx, "base")
                                .block())
                .contains("没有登记受限事实表")
                .doesNotContain("缺少日期先询问");
    }

    @Test
    void queryingUsesOnlyVisibleDatabasePolicyAndRefreshesWithoutPublishing() {
        var access = mock(WrenQueryAccess.class);
        var policy = mock(FactQueryWindowPolicy.class);
        var ctx = RuntimeContext.builder().userId("alice").build();
        var group = new DatasetGroupEntity("g", "owner", "shared", "");
        group.setMdlVersion(1);
        when(access.visible(ctx)).thenReturn(List.of(group));
        when(policy.rules("g"))
                .thenReturn(List.of(new SqlWindowGate.Rule("订单", List.of("日期"), 31)))
                .thenReturn(List.of(new SqlWindowGate.Rule("订单", List.of("日期"), 90)));
        var middleware = new WrenQueryContextMiddleware(access, policy);
        assertThat(middleware.onSystemPrompt(null, ctx, "base").block())
                .contains("maxWindowDays\":31", "数据库策略是当前平台窗口唯一来源");
        assertThat(middleware.onSystemPrompt(null, ctx, "base").block())
                .contains("maxWindowDays\":90")
                .doesNotContain("maxWindowDays\":31");
        when(access.visible(ctx)).thenReturn(List.of());
        org.mockito.Mockito.clearInvocations(policy);
        middleware.onSystemPrompt(null, ctx, "base").block();
        verifyNoInteractions(policy);
    }

    @Test
    void queryContextGivesTheTimeConditionFromThePublishedColumnFormat(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path published) throws Exception {
        java.nio.file.Files.writeString(
                published.resolve("wren_project.yml"), "data_source: mysql\n");
        var model = published.resolve("models/report_visit/metadata.yml");
        java.nio.file.Files.createDirectories(model.getParent());
        java.nio.file.Files.writeString(
                model,
                "name: report_visit\n"
                        + "columns:\n"
                        + "- name: visit_time\n"
                        + "  type: VARCHAR\n"
                        + "properties:\n"
                        + "  temporal_columns:\n"
                        + "  - column: visit_time\n"
                        + "    format: uuuu/M/d H:mm\n");
        var access = mock(WrenQueryAccess.class);
        var policy = mock(FactQueryWindowPolicy.class);
        var ctx = RuntimeContext.builder().userId("alice").build();
        var group = new DatasetGroupEntity("g", "owner", "红海", "");
        when(access.visible(ctx)).thenReturn(List.of(group));
        when(policy.rules("g"))
                .thenReturn(
                        List.of(new SqlWindowGate.Rule("report_visit", List.of("visit_time"), 31)));
        assertThat(
                        new WrenQueryContextMiddleware(access, policy, id -> published)
                                .onSystemPrompt(null, ctx, "base")
                                .block())
                .contains("时间条件写法", "STR_TO_DATE(visit_time, '%Y/%c/%e %k:%i') >=");
    }

    @Test
    void modelingPromptSeparatesOperationalWindowsAndBusinessDefinitions() {
        assertThat(DataAgentConfig.MODELING_SCRIPT)
                .contains("具体天数和 maxWindowDays 禁止写进", "保留真正的业务时间口径");
        // SQL-writing rules are sent on the turns that write SQL (trial questions and chat).
        assertThat(ModelingTurnRules.forPurpose("question"))
                .contains("自选符合各表时间配置的近期有限范围", "逐项核对名称、已确认口径与 SQL 过滤一致", "不擅自新增业务条件");
        assertThat(DataAgentConfig.QUERY_EFFICIENCY_RULES).contains("不能要求修改MDL", "不得伪称已经调用工具门禁");
    }

    /** 2026-10-26: query step narration drifted to English; every model call ends with the rule. */
    @Test
    void everyQueryModelCallEndsWithTheChineseOnlyReminder() {
        var middleware =
                new WrenQueryContextMiddleware(
                        org.mockito.Mockito.mock(
                                io.agentscope.dataagent.dataset.WrenQueryAccess.class));
        var sent =
                new java.util.concurrent.atomic.AtomicReference<
                        io.agentscope.core.middleware.ModelCallInput>();
        var question =
                io.agentscope.core.message.Msg.builder()
                        .role(io.agentscope.core.message.MsgRole.USER)
                        .textContent("10月访问最多的报表")
                        .build();
        middleware
                .onModelCall(
                        null,
                        null,
                        new io.agentscope.core.middleware.ModelCallInput(
                                java.util.List.of(question), java.util.List.of(), null, null),
                        input -> {
                            sent.set(input);
                            return reactor.core.publisher.Flux.empty();
                        })
                .blockLast();
        var messages = sent.get().messages();
        assertThat(messages).hasSize(2);
        assertThat(messages.get(0)).isSameAs(question);
        assertThat(messages.get(1).getTextContent()).contains("只用简体中文", "不输出任何英文句子");
    }

    /**
     * spec168 (ADR0171): a caliber knowledge base gets the rules and table catalog as a prompt
     * that stays byte-identical within a day, without the MDL, the official workflow or the
     * SQL execution rules; the date goes to the tail of every model call.
     */
    @Test
    void aCaliberKnowledgeBaseGetsAStablePromptAndADatedTail(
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
        var access = mock(WrenQueryAccess.class);
        var policy = mock(FactQueryWindowPolicy.class);
        var gateway = mock(io.agentscope.dataagent.runtime.wren.WrenQueryGateway.class);
        var clock = mock(Clock.class);
        when(clock.getZone()).thenReturn(ZoneId.of("Asia/Shanghai"));
        when(clock.instant())
                .thenReturn(Instant.parse("2026-12-17T01:00:01Z"))
                .thenReturn(Instant.parse("2026-12-17T01:07:42Z"));
        var ctx = RuntimeContext.builder().userId("alice").build();
        var group = new DatasetGroupEntity("g", "owner", "总部", "");
        group.setMdlVersion(3);
        group.setKnowledgeMode(DatasetGroupEntity.MODE_CALIBER);
        when(access.visible(ctx)).thenReturn(List.of(group));
        when(policy.rules("g")).thenReturn(List.of());
        var middleware =
                new WrenQueryContextMiddleware(access, policy, clock, id -> published, gateway)
                        .withLayeredContext(true);
        String base = DataAgentConfig.QUERY_EFFICIENCY_RULES + "\n角色说明";

        String first = middleware.onSystemPrompt(null, ctx, base).block();
        assertThat(first)
                .contains("# 口径问数：怎么查", "open_table", "active_metrics", "已发布版本=3", "角色说明")
                .doesNotContain("# 问数执行边界", "当前时间：", "wren://mdl", "wren_workflow");
        assertThat(middleware.onSystemPrompt(null, ctx, base).block()).isEqualTo(first);
        verifyNoInteractions(gateway);

        var sent =
                new java.util.concurrent.atomic.AtomicReference<
                        io.agentscope.core.middleware.ModelCallInput>();
        middleware
                .onModelCall(
                        null,
                        ctx,
                        new io.agentscope.core.middleware.ModelCallInput(
                                List.of(), List.of(), null, null),
                        input -> {
                            sent.set(input);
                            return reactor.core.publisher.Flux.empty();
                        })
                .blockLast();
        assertThat(sent.get().messages().get(0).getTextContent())
                .contains("当前日期：2026-12-17（服务时区 Asia/Shanghai）", "只用简体中文");

        // An ordinary knowledge base keeps its usual context.
        group.setKnowledgeMode(null);
        assertThat(middleware.onSystemPrompt(null, ctx, base).block())
                .contains("# 问数执行边界", "当前时间：")
                .doesNotContain("# 口径问数：怎么查");
    }
}
