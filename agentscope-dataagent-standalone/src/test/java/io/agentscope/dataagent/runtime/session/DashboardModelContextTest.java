package io.agentscope.dataagent.runtime.session;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.middleware.ModelCallInput;
import io.agentscope.core.model.ToolSchema;
import io.agentscope.core.tool.Toolkit;
import io.agentscope.core.util.CallTiming;
import io.agentscope.dataagent.dataset.DashboardService;
import io.agentscope.dataagent.dataset.DashboardTurn;
import io.agentscope.dataagent.dataset.DatasetException;
import io.agentscope.dataagent.dataset.MdlCatalog;
import io.agentscope.dataagent.dataset.WrenPublishedProject;
import io.agentscope.dataagent.dataset.WrenQueryAccess;
import io.agentscope.dataagent.runtime.wren.WrenQueryGateway;
import io.agentscope.dataagent.tools.data.DashboardFilesystem;
import io.agentscope.dataagent.tools.data.DashboardQueryService;
import io.agentscope.dataagent.tools.data.DashboardToolkit;
import io.agentscope.dataagent.web.persistence.jpa.DatasetGroupEntity;
import io.agentscope.harness.agent.tool.FilesystemTool;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;

class DashboardModelContextTest {
    private final WrenQueryAccess access = mock(WrenQueryAccess.class);
    private final WrenQueryGateway gateway = mock(WrenQueryGateway.class);
    private final WrenQueryContextMiddleware prompts =
            new WrenQueryContextMiddleware(access, null, null, gateway);
    private final WrenScopedToolkitMiddleware tools =
            new WrenScopedToolkitMiddleware(
                    access, gateway, mock(WrenPublishedProject.class), mock(MdlCatalog.class));
    private final DashboardService boards = mock(DashboardService.class);
    private final DashboardToolkit dashboard =
            new DashboardToolkit(boards, mock(DashboardQueryService.class));
    private final Toolkit toolkit = new Toolkit();
    private final Map<String, Map<String, Integer>> counts = new HashMap<>();

    @BeforeEach
    void setup() {
        var group = new DatasetGroupEntity("g", "owner", "示例主题", "");
        group.setMdlVersion(2);
        when(access.resolve(any(), eq("g"))).thenReturn(group);
        when(gateway.workflowPrompt("g")).thenReturn("示例取数规则");
        when(gateway.mdlResource("g")).thenReturn("模型字段".repeat(18000));
        toolkit.registerTool(new FilesystemTool(new DashboardFilesystem(boards)));
        toolkit.registerTool(dashboard);
        WrenToolForwarder.registerAll(toolkit);
    }

    private RuntimeContext turn(boolean existing, boolean readOnly) {
        var context = DashboardService.context("viewer", "g");
        context.put(DashboardTurn.class, new DashboardTurn("board", "run", existing, readOnly));
        context.put(
                CallTiming.Observer.class,
                (phase, start, status, measures) -> {
                    if (phase.equals("dashboard.context")) counts.put(status, measures);
                });
        return context;
    }

    private ModelCallInput call(RuntimeContext context, String system) {
        var input =
                new ModelCallInput(
                        List.of(
                                Msg.builder().role(MsgRole.SYSTEM).textContent(system).build(),
                                Msg.builder().role(MsgRole.USER).textContent("看看这个面板").build()),
                        toolkit.getToolSchemas(),
                        null,
                        null);
        var captured = new AtomicReference<ModelCallInput>();
        tools.onModelCall(
                        null,
                        context,
                        input,
                        scoped ->
                                prompts.onModelCall(
                                        null,
                                        context,
                                        scoped,
                                        request -> {
                                            captured.set(request);
                                            return Flux.empty();
                                        }))
                .blockLast();
        return captured.get();
    }

    @Test
    void existingDraftDefersDiscoveryAndLargeModelUntilRequestedOncePerTurn() {
        var context = turn(true, false);
        String brief = prompts.onSystemPrompt(null, context, "看板").block();
        assertThat(brief).contains("示例主题", "open_dashboard_model").hasSizeLessThan(1500);
        assertThat(counts.get("DEFERRED"))
                .containsEntry("mdlChars", 0)
                .containsEntry("workflowChars", 0);
        assertThat(call(context, brief).tools())
                .extracting(ToolSchema::getName)
                .contains("open_dashboard_model", "edit_file", "read_file")
                .doesNotContain("test_dashboard_sql", "run_sql", "get_instructions");
        verifyNoInteractions(gateway);

        // Use an already registered scoped toolset to isolate prompt loading from MCP transport.
        WrenScopedToolkitMiddleware.attach(context, new Toolkit());
        assertThat(dashboard.openModel(context)).doesNotContain("模型字段");
        for (int i = 0; i < 2; i++) {
            var expanded = call(context, brief);
            assertThat(expanded.tools())
                    .extracting(ToolSchema::getName)
                    .contains("test_dashboard_sql")
                    .doesNotContain("open_dashboard_model");
            assertThat(expanded.messages())
                    .filteredOn(
                            m ->
                                    m.getTextContent().contains("示例取数规则")
                                            && m.getTextContent().contains("模型字段"))
                    .hasSize(1)
                    .allMatch(m -> m.getRole() == MsgRole.SYSTEM);
        }
        verify(gateway).mdlResource("g");
        verify(gateway).workflowPrompt("g");
        assertThat(counts.get("ON_DEMAND").get("mdlChars")).isGreaterThanOrEqualTo(72000);
        var next = turn(true, true);
        var nextBrief = prompts.onSystemPrompt(null, next, "看板").block();
        var inspection = call(next, nextBrief);
        assertThat(inspection.tools())
                .extracting(ToolSchema::getName)
                .contains("read_file")
                .doesNotContain("edit_file", "write_file", "wren_genbi");
        assertThat(inspection.messages()).noneMatch(m -> m.getTextContent().contains("模型字段"));
    }

    @Test
    void repeatedPanelReadsHideOnlyTheReaderUntilAnEditOrANewTurn() {
        var context = turn(true, false);
        var state = context.get(DashboardTurn.class);
        assertThat(state.recordPanelRead("本轮完整片段")).isFalse();
        assertThat(state.recordPanelRead("本轮完整片段")).isTrue();
        assertThat(call(context, "看板").tools())
                .extracting(ToolSchema::getName)
                .contains("open_dashboard_model", "edit_file")
                .doesNotContain("read_file");
        WrenScopedToolkitMiddleware.attach(context, new Toolkit());
        dashboard.openModel(context);
        assertThat(call(context, "看板").tools())
                .extracting(ToolSchema::getName)
                .contains("test_dashboard_sql", "edit_file")
                .doesNotContain("read_file");
        assertThat(call(turn(true, false), "看板").tools())
                .extracting(ToolSchema::getName)
                .contains("read_file");
        state.resetPanelRead();
        assertThat(call(context, "看板").tools())
                .extracting(ToolSchema::getName)
                .contains("read_file");
    }

    @Test
    void aThirdIdenticalReadStopsTheTurnBeforeAnotherModelCall() {
        for (boolean loaded : List.of(false, true)) {
            var context = turn(true, false);
            var state = context.get(DashboardTurn.class);
            if (loaded) {
                WrenScopedToolkitMiddleware.attach(context, new Toolkit());
                dashboard.openModel(context);
            }
            state.recordPanelRead("same");
            state.recordPanelRead("same");
            assertThatThrownBy(() -> state.recordPanelRead("same"))
                    .isInstanceOf(DatasetException.class);
            assertThatThrownBy(() -> call(context, "看板")).hasMessageContaining("多次读取");
        }
        verifyNoInteractions(gateway);
    }

    @Test
    void newDashboardKeepsTheCompleteModelAndNeedsNoExtraToolStep() {
        var context = turn(false, false);
        var prompt = prompts.onSystemPrompt(null, context, "新建").block();
        assertThat(prompt).contains("示例取数规则", "模型字段");
        WrenScopedToolkitMiddleware.attach(context, new Toolkit());
        assertThat(call(context, prompt).tools())
                .extracting(ToolSchema::getName)
                .contains("test_dashboard_sql", "write_file", "wren_genbi")
                .doesNotContain("open_dashboard_model");
        assertThat(counts.get("CREATE").get("mdlChars")).isGreaterThanOrEqualTo(72000);
    }

    @Test
    void loadingAfterRevocationAndMissingScopeBothFailBeforeReadingTheModel() {
        var context = turn(true, false);
        var brief = prompts.onSystemPrompt(null, context, "看板").block();
        dashboard.openModel(context);
        when(access.resolve(context, "g")).thenThrow(new DatasetException("已撤权", 403));
        WrenScopedToolkitMiddleware.attach(context, new Toolkit());
        assertThatThrownBy(() -> call(context, brief)).hasMessageContaining("已撤权");
        var missing =
                RuntimeContext.builder()
                        .put(DashboardTurn.class, new DashboardTurn("board", "run", true, false))
                        .build();
        assertThatThrownBy(() -> prompts.onSystemPrompt(null, missing, "看板").block())
                .hasMessageContaining("已授权");
        verifyNoInteractions(gateway);
    }
}
