package io.agentscope.dataagent.runtime.session;

import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.middleware.AgentInput;
import io.agentscope.core.tool.Toolkit;
import io.agentscope.dataagent.dataset.DashboardTurn;
import io.agentscope.dataagent.dataset.DatasetScope;
import io.agentscope.dataagent.dataset.FactQueryWindowPolicy;
import io.agentscope.dataagent.dataset.MdlCatalog;
import io.agentscope.dataagent.dataset.WrenPublishedProject;
import io.agentscope.dataagent.dataset.WrenQueryAccess;
import io.agentscope.dataagent.runtime.observability.ExecutionTimingMiddleware;
import io.agentscope.dataagent.runtime.wren.WrenQueryGateway;
import io.agentscope.dataagent.tools.data.WebSearchTool;
import io.agentscope.dataagent.tools.data.WrenScopedMcpClient;
import io.agentscope.harness.agent.middleware.HarnessRuntimeMiddleware;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * Creates an invocation-scoped toolkit holding the official Wren MCP tools of the selected
 * knowledge base, using only the framework's public middleware contract.
 *
 * <p>The query agent and its toolkit serve every user, so the shared toolkit never receives a
 * project-bound MCP client. Instead: the model call's tool list is rewritten here (shared tools
 * plus this invocation's official schemas), and the shared toolkit carries {@link
 * WrenToolForwarder} stand-ins that hand each execution to the scoped toolkit kept in the
 * RuntimeContext.
 */
public final class WrenScopedToolkitMiddleware implements HarnessRuntimeMiddleware {
    private static final String SEARCH_AVAILABLE =
            "本轮用户已允许联网，当前 web_search 工具可用，与是否选中知识库无关。"
                    + "若本轮明确要求查找公开资料或询问最新新闻，请调用 web_search；已有本轮搜索结果时根据结果回答。"
                    + "历史回复中关于联网不可用的说法不适用于本轮。搜索词只写公开信息。";
    private static final String SEARCH_UNAVAILABLE =
            "本轮用户已允许联网，但当前服务未提供 web_search。需要公开资料时，说明当前联网搜索暂不可用。";
    private static final String SEARCH_DISABLED = "本轮联网搜索未开启。用户需要公开资料时，可在当前对话开启联网搜索后再发送。";
    private final WrenQueryAccess access;
    private final WrenQueryGateway gateway;
    private final WrenPublishedProject projects;
    private final MdlCatalog mdlCatalog;
    private final FactQueryWindowPolicy windowPolicy;
    private io.agentscope.dataagent.tools.data.QueryDataFiles dataFiles;

    private boolean layeredContext;

    /** spec168: caliber knowledge bases get table cards and platform recall. */
    public WrenScopedToolkitMiddleware withLayeredContext(boolean on) {
        this.layeredContext = on;
        return this;
    }

    private io.agentscope.dataagent.dataset.RelatedReports reports;

    /** spec172: query receipts name the source tables and their related BI reports. */
    public WrenScopedToolkitMiddleware withReports(
            io.agentscope.dataagent.dataset.RelatedReports value) {
        this.reports = value;
        return this;
    }

    /** spec096: official query results also hand their rows to {@code run_python} as a CSV. */
    public WrenScopedToolkitMiddleware withDataFiles(
            io.agentscope.dataagent.tools.data.QueryDataFiles files) {
        this.dataFiles = files;
        return this;
    }

    public WrenScopedToolkitMiddleware(
            WrenQueryAccess access,
            WrenQueryGateway gateway,
            WrenPublishedProject projects,
            MdlCatalog mdlCatalog,
            FactQueryWindowPolicy windowPolicy) {
        this.access = access;
        this.gateway = gateway;
        this.projects = projects;
        this.mdlCatalog = mdlCatalog;
        this.windowPolicy = windowPolicy;
    }

    public WrenScopedToolkitMiddleware(
            WrenQueryAccess access,
            WrenQueryGateway gateway,
            WrenPublishedProject projects,
            MdlCatalog mdlCatalog) {
        this(access, gateway, projects, mdlCatalog, null);
    }

    @Override
    public int order() {
        return 90;
    }

    @Override
    public Flux<io.agentscope.core.event.AgentEvent> onAgent(
            Agent agent,
            RuntimeContext context,
            AgentInput input,
            java.util.function.Function<AgentInput, Flux<io.agentscope.core.event.AgentEvent>>
                    next) {
        if (input != null && input.msgs() != null)
            input.msgs().stream()
                    .filter(msg -> msg.getRole() == MsgRole.USER && msg.getTextContent() != null)
                    .reduce((earlier, latest) -> latest)
                    .ifPresent(
                            msg ->
                                    context.put(
                                            WrenScopedMcpClient.UserQuestion.class,
                                            new WrenScopedMcpClient.UserQuestion(
                                                    msg.getTextContent())));
        return next.apply(input)
                .doFinally(
                        signal -> {
                            context.put(WrenScopedMcpClient.UserQuestion.class, null);
                            context.put(Recalled.class, null);
                            Scoped scoped = context.get(Scoped.class);
                            if (scoped != null) {
                                context.put(Scoped.class, null);
                                context.put(WrenScopedMcpClient.class, null);
                                if (scoped.client() != null) scoped.client().close();
                            }
                        });
    }

    @Override
    public Flux<io.agentscope.core.event.AgentEvent> onModelCall(
            Agent agent,
            RuntimeContext context,
            io.agentscope.core.middleware.ModelCallInput input,
            java.util.function.Function<
                            io.agentscope.core.middleware.ModelCallInput,
                            Flux<io.agentscope.core.event.AgentEvent>>
                    next) {
        DashboardTurn turn = context.get(DashboardTurn.class);
        // A model may still request a tool omitted from the schema. Stop before another call.
        if (turn != null && turn.panelStop() != null) return Flux.error(turn.panelStop());
        if (turn != null && turn.modelDeferred())
            return next.apply(withTools(input, null, context));
        Scoped existing = context.get(Scoped.class);
        if (existing != null) return next.apply(withTools(input, existing, context));
        rememberEarlier(context, input);
        long start = System.nanoTime();
        return Mono.fromCallable(
                        () -> java.util.Optional.ofNullable(createScopedToolkit(agent, context)))
                .subscribeOn(Schedulers.boundedElastic())
                .flatMapMany(
                        optional -> {
                            if (optional.isEmpty())
                                return next.apply(withTools(input, null, context));
                            Scoped scoped = optional.get();
                            context.put(Scoped.class, scoped);
                            var question = context.get(WrenScopedMcpClient.UserQuestion.class);
                            String recalled =
                                    scoped.client() == null || question == null
                                            ? null
                                            : scoped.client().recalled(question.text());
                            context.put(
                                    Recalled.class,
                                    recalled == null ? null : new Recalled(recalled));
                            context.put(WrenScopedMcpClient.class, scoped.client());
                            ExecutionTimingMiddleware.record(
                                    context, "wren.registration", "", start, "SUCCESS");
                            return next.apply(withTools(input, scoped, context));
                        });
    }

    /**
     * spec165: a follow-up such as "那小屏呢" keeps the words of earlier questions, so the query
     * check also sees what the user wrote before this turn.
     */
    private static void rememberEarlier(
            RuntimeContext context, io.agentscope.core.middleware.ModelCallInput input) {
        var question = context.get(WrenScopedMcpClient.UserQuestion.class);
        if (question == null || input.messages() == null) return;
        java.util.List<String> earlier =
                input.messages().stream()
                        .filter(m -> m.getRole() == MsgRole.USER && m.getTextContent() != null)
                        .map(Msg::getTextContent)
                        .filter(text -> !text.equals(question.text()))
                        .toList();
        context.put(
                WrenScopedMcpClient.UserQuestion.class,
                new WrenScopedMcpClient.UserQuestion(question.text(), earlier));
    }

    /**
     * Shared tools without the stand-ins, plus the selected knowledge base's official schemas.
     * With no knowledge base selected the official tools are simply not offered.
     */
    private io.agentscope.core.middleware.ModelCallInput withTools(
            io.agentscope.core.middleware.ModelCallInput input,
            Scoped scoped,
            RuntimeContext context) {
        long start = System.nanoTime();
        boolean allowWebSearch = WebSearchTool.allowed(context);
        DashboardTurn turn = context == null ? null : context.get(DashboardTurn.class);
        java.util.List<io.agentscope.core.model.ToolSchema> tools = new java.util.ArrayList<>();
        if (input.tools() != null)
            for (var tool : input.tools())
                if (available(turn, tool.getName())
                        && !WrenScopedMcpClient.READ_TOOLS.contains(tool.getName())
                        && !"web_fetch".equals(tool.getName())
                        && (allowWebSearch || !WebSearchTool.NAME.equals(tool.getName())))
                    tools.add(tool);
        if (scoped != null) tools.addAll(scoped.toolkit().getToolSchemas());
        var messages = input.messages();
        String searchHint = null;
        if (allowWebSearch) {
            boolean offered =
                    tools.stream().anyMatch(tool -> WebSearchTool.NAME.equals(tool.getName()));
            ExecutionTimingMiddleware.record(
                    context, "web_search.scope", "", start, offered ? "OFFERED" : "UNAVAILABLE");
            searchHint = offered ? SEARCH_AVAILABLE : SEARCH_UNAVAILABLE;
        } else if (input.tools() != null
                && input.tools().stream()
                        .anyMatch(tool -> WebSearchTool.NAME.equals(tool.getName()))) {
            searchHint = SEARCH_DISABLED;
        }
        Recalled recalled = context == null ? null : context.get(Recalled.class);
        if (recalled != null)
            searchHint =
                    (searchHint == null ? "" : searchHint + "\n\n")
                            + "# 相似的已确认问答（平台按本轮问题召回，只作选表和写法参考，数字以本轮查询为准）\n"
                            + recalled.text();
        // spec171 P3: steps of an opened playbook not yet recorded stay in front of the model.
        String steps =
                scoped == null || scoped.client() == null
                        ? null
                        : scoped.client().playbookReminder();
        if (steps != null) searchHint = (searchHint == null ? "" : searchHint + "\n\n") + steps;
        if (searchHint != null) {
            messages = new java.util.ArrayList<>(messages);
            messages.add(Msg.builder().role(MsgRole.SYSTEM).textContent(searchHint).build());
        }
        return new io.agentscope.core.middleware.ModelCallInput(
                messages, tools, input.options(), input.model());
    }

    private static boolean available(DashboardTurn turn, String name) {
        if (turn == null) return true;
        return switch (name) {
            case "read_file" -> !turn.repeatedPanelRead();
            case "open_dashboard_model" -> turn.modelDeferred();
            case "test_dashboard_sql" -> !turn.modelDeferred();
            case "edit_file", "write_file", "wren_genbi" -> !turn.readOnly();
            default -> true;
        };
    }

    /** Binds a scoped toolkit without an MCP client; tests of the forwarding path only. */
    static void attach(RuntimeContext context, Toolkit toolkit) {
        context.put(Scoped.class, new Scoped(toolkit, null));
    }

    /** The invocation's scoped toolkit, or null when no knowledge base is bound this turn. */
    public static Toolkit scopedToolkit(RuntimeContext context) {
        Scoped scoped = context == null ? null : context.get(Scoped.class);
        return scoped == null ? null : scoped.toolkit();
    }

    private Scoped createScopedToolkit(Agent agent, RuntimeContext context) {
        DatasetScope scope = context != null ? context.get(DatasetScope.class) : null;
        if (scope == null || !scope.hasGroupFilter() || scope.groupIds().isEmpty()) return null;
        if (scope.groupIds().size() != 1) {
            throw new IllegalArgumentException("原生 Wren 工具一次只能绑定一个知识库，请先选择一个知识库");
        }
        String groupId = scope.groupIds().get(0);
        access.resolve(context, groupId);
        WrenScopedMcpClient client =
                new WrenScopedMcpClient(
                                context,
                                groupId,
                                access,
                                gateway,
                                projects,
                                mdlCatalog,
                                windowPolicy)
                        .withDataFiles(dataFiles)
                        .withReports(reports)
                        .withLayeredContext(layeredContext);
        // Only the official tools: the shared tools stay on the agent's own toolkit.
        Toolkit toolkit = new Toolkit();
        toolkit.registerMcpClient(client).block();
        return new Scoped(toolkit, client);
    }

    private record Scoped(Toolkit toolkit, WrenScopedMcpClient client) {}

    /** spec168: the platform's recall for this turn, kept in the tail of each model call. */
    private record Recalled(String text) {}
}
