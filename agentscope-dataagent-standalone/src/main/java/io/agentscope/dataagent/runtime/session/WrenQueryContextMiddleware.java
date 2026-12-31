package io.agentscope.dataagent.runtime.session;

import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.middleware.ModelCallInput;
import io.agentscope.core.util.CallTiming;
import io.agentscope.dataagent.dataset.DashboardTurn;
import io.agentscope.dataagent.dataset.DatasetException;
import io.agentscope.dataagent.dataset.DatasetScope;
import io.agentscope.dataagent.dataset.WrenQueryAccess;
import io.agentscope.dataagent.web.persistence.jpa.DatasetGroupEntity;
import io.agentscope.harness.agent.middleware.HarnessRuntimeMiddleware;
import java.time.Clock;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/** Injects authorized project identities; all semantics are obtained from official Wren tools. */
public final class WrenQueryContextMiddleware implements HarnessRuntimeMiddleware {
    private final WrenQueryAccess access;
    private final io.agentscope.dataagent.dataset.FactQueryWindowPolicy windows;
    private final Clock clock;
    private final java.util.function.Function<String, java.nio.file.Path> publishedRoot;
    private final io.agentscope.dataagent.runtime.wren.WrenQueryGateway gateway;

    public WrenQueryContextMiddleware(WrenQueryAccess access) {
        this(access, null);
    }

    public WrenQueryContextMiddleware(
            WrenQueryAccess access, io.agentscope.dataagent.dataset.FactQueryWindowPolicy windows) {
        this(access, windows, Clock.systemDefaultZone(), null);
    }

    /** {@code publishedRoot} locates a group's published snapshot for its time-column formats. */
    public WrenQueryContextMiddleware(
            WrenQueryAccess access,
            io.agentscope.dataagent.dataset.FactQueryWindowPolicy windows,
            java.util.function.Function<String, java.nio.file.Path> publishedRoot) {
        this(access, windows, Clock.systemDefaultZone(), publishedRoot);
    }

    WrenQueryContextMiddleware(
            WrenQueryAccess access,
            io.agentscope.dataagent.dataset.FactQueryWindowPolicy windows,
            Clock clock) {
        this(access, windows, clock, null);
    }

    WrenQueryContextMiddleware(
            WrenQueryAccess access,
            io.agentscope.dataagent.dataset.FactQueryWindowPolicy windows,
            Clock clock,
            java.util.function.Function<String, java.nio.file.Path> publishedRoot) {
        this(access, windows, clock, publishedRoot, null);
    }

    /** {@code gateway} supplies the official {@code wren_workflow} prompt of the selected group. */
    public WrenQueryContextMiddleware(
            WrenQueryAccess access,
            io.agentscope.dataagent.dataset.FactQueryWindowPolicy windows,
            java.util.function.Function<String, java.nio.file.Path> publishedRoot,
            io.agentscope.dataagent.runtime.wren.WrenQueryGateway gateway) {
        this(access, windows, Clock.systemDefaultZone(), publishedRoot, gateway);
    }

    WrenQueryContextMiddleware(
            WrenQueryAccess access,
            io.agentscope.dataagent.dataset.FactQueryWindowPolicy windows,
            Clock clock,
            java.util.function.Function<String, java.nio.file.Path> publishedRoot,
            io.agentscope.dataagent.runtime.wren.WrenQueryGateway gateway) {
        this.access = access;
        this.windows = windows;
        this.clock = clock;
        this.publishedRoot = publishedRoot;
        this.gateway = gateway;
    }

    /** The official MCP workflow prompt, passed through unchanged; never blocks the turn. */
    private String officialWorkflow(
            java.util.List<io.agentscope.dataagent.web.persistence.jpa.DatasetGroupEntity>
                    visible) {
        if (gateway == null || visible.isEmpty()) return "";
        try {
            String id = visible.get(0).getId();
            String text = gateway.workflowPrompt(id);
            return text == null || text.isBlank()
                    ? ""
                    : "\n# 官方问数流程（Wren MCP 服务提供的 wren_workflow 原文）\n" + text + "\n";
        } catch (RuntimeException e) {
            org.slf4j.LoggerFactory.getLogger(WrenQueryContextMiddleware.class)
                    .warn("wren_workflow prompt unavailable: {}", e.getMessage());
            return "";
        }
    }

    /**
     * The official {@code wren://mdl} resource the workflow's first step reads, attached unchanged
     * as an MCP host does; never blocks the turn.
     */
    private String officialMdl(
            java.util.List<io.agentscope.dataagent.web.persistence.jpa.DatasetGroupEntity>
                    visible) {
        if (gateway == null || visible.isEmpty()) return "";
        try {
            String id = visible.get(0).getId();
            String text = gateway.mdlResource(id);
            if (text == null || text.isBlank()) return "";
            var root = publishedRoot == null ? null : publishedRoot.apply(id);
            // spec181: many tables are listed first and read one by one.
            String directory =
                    root == null || !layeredContext || visible.get(0).isCaliberMode()
                            ? null
                            : io.agentscope.dataagent.dataset.ModelDirectory.describe(root);
            if (directory != null) return directory;
            String shorter =
                    root == null
                            ? null
                            : io.agentscope.dataagent.dataset.CaliberCompiler.withoutGenerated(
                                    text, root);
            return shorter == null
                    ? "\n# 资源 wren://mdl（Wren MCP 服务提供的编译后 MDL，内容未改，仅把 \\uXXXX 转义还原为中文）\n"
                            + text
                            + "\n"
                    : "\n# 资源 wren://mdl（编译后 MDL；平台生成的口径视图不能直接查询，已略去）\n" + shorter + "\n";
        } catch (RuntimeException e) {
            org.slf4j.LoggerFactory.getLogger(WrenQueryContextMiddleware.class)
                    .warn("wren://mdl resource unavailable: {}", e.getMessage());
            return "";
        }
    }

    /**
     * Reminder sent as the last message of every query model call. The Chinese-only rule in the
     * system prompt was ignored repeatedly once the English official usage skill filled the
     * context (2026-10-25/26 logs: step narration in English), so it is restated where recency
     * gives it priority.
     */
    static final String LANGUAGE_REMINDER =
            "语言要求：接下来面向用户的所有文字（包括调用工具前后的一句话说明）只用简体中文，不输出任何英文句子；" + "表名、字段名、SQL 可以保留原文。";

    // Per-invocation only. Never persist the MDL as a tool result or replay it next turn.
    private record DashboardModel(Msg message) {}

    @Override
    public Flux<AgentEvent> onModelCall(
            Agent agent,
            RuntimeContext context,
            ModelCallInput input,
            Function<ModelCallInput, Flux<AgentEvent>> next) {
        DashboardTurn turn = context == null ? null : context.get(DashboardTurn.class);
        if (turn != null && turn.existingDraft() && !turn.modelDeferred()) {
            DashboardModel cached = context.get(DashboardModel.class);
            if (cached != null) return forward(context, input, cached, next);
            return fullPrompt(context, "")
                    .flatMapMany(
                            text -> {
                                var model =
                                        new DashboardModel(
                                                Msg.builder()
                                                        .role(MsgRole.SYSTEM)
                                                        .textContent(text)
                                                        .build());
                                context.put(DashboardModel.class, model);
                                return forward(context, input, model, next);
                            });
        }
        return forward(context, input, null, next);
    }

    private static Flux<AgentEvent> forward(
            RuntimeContext context,
            ModelCallInput input,
            DashboardModel model,
            Function<ModelCallInput, Flux<AgentEvent>> next) {
        var messages = new java.util.ArrayList<>(input.messages());
        if (model != null) messages.add(model.message());
        Layered layered = context == null ? null : context.get(Layered.class);
        if (layered != null) messages.replaceAll(WrenQueryContextMiddleware::withoutUsage);
        messages.add(
                Msg.builder()
                        .role(MsgRole.SYSTEM)
                        .textContent(
                                layered == null
                                        ? LANGUAGE_REMINDER
                                        : layered.tail() + "\n" + LANGUAGE_REMINDER)
                        .build());
        return next.apply(
                new ModelCallInput(messages, input.tools(), input.options(), input.model()));
    }

    private static final java.util.regex.Pattern USAGE_SKILL =
            java.util.regex.Pattern.compile(
                    "<skill>\\s*<name>usage</name>.*?</skill>\\s*", java.util.regex.Pattern.DOTALL);

    /**
     * spec181: the official usage skill explains reading the MDL and writing SQL with the wren
     * CLI, none of which a layered knowledge base offers, so its entry is left out.
     */
    static io.agentscope.core.message.Msg withoutUsage(io.agentscope.core.message.Msg message) {
        if (message.getRole() != io.agentscope.core.message.MsgRole.SYSTEM) return message;
        String text = message.getTextContent();
        if (text == null || !text.contains("<name>usage</name>")) return message;
        return message.withContent(
                java.util.List.of(
                        io.agentscope.core.message.TextBlock.builder()
                                .text(USAGE_SKILL.matcher(text).replaceFirst(""))
                                .build()));
    }

    @Override
    public Mono<String> onSystemPrompt(Agent agent, RuntimeContext context, String prompt) {
        DashboardTurn turn = context == null ? null : context.get(DashboardTurn.class);
        if (turn == null || !turn.existingDraft()) return fullPrompt(context, prompt);
        return Mono.fromCallable(
                        () -> {
                            long start = System.nanoTime();
                            context.put(DashboardModel.class, null);
                            context.put(Layered.class, null);
                            var group = dashboardGroup(context);
                            String brief =
                                    serviceTime(clock)
                                            + "\n# 本轮已有看板草稿\n当前仅授权知识库："
                                            + group.getName()
                                            + "，已发布版本="
                                            + group.getMdlVersion()
                                            + "。先 read_file"
                                            + " 查看草稿。仅检查页面、改标题、样式或布局时无需加载业务模型。涉及指标定义、口径、查询逻辑、取数、增加数据筛选或修复"
                                            + " SQL 时，先单独调用一次"
                                            + " open_dashboard_model，随后按本轮加载的已发布业务模型与查询工具操作。不要猜测字段、沿用历史查询结果。\n"
                                            + (turn.readOnly() ? "本轮仅检查并回答，不修改任何文件，不构建或验证。\n" : "");
                            logDashboardContext(context, start, "DEFERRED", brief.length(), 0, 0);
                            return (prompt == null ? "" : prompt) + brief;
                        })
                .subscribeOn(Schedulers.boundedElastic());
    }

    private DatasetGroupEntity dashboardGroup(RuntimeContext context) {
        DatasetScope scope = context.get(DatasetScope.class);
        if (scope == null || !scope.hasGroupFilter() || scope.groupIds().size() != 1)
            throw new DatasetException("看板必须绑定一个已授权的分析主题", 403);
        return access.resolve(context, scope.groupIds().get(0));
    }

    private static void logDashboardContext(
            RuntimeContext context, long start, String status, int total, int workflow, int mdl) {
        CallTiming.record(
                context,
                "dashboard.context",
                start,
                status,
                Map.of("businessChars", total, "workflowChars", workflow, "mdlChars", mdl));
    }

    private Mono<String> fullPrompt(RuntimeContext context, String prompt) {
        return Mono.fromCallable(
                        () -> {
                            long start = System.nanoTime();
                            var turn = context == null ? null : context.get(DashboardTurn.class);
                            if (context != null) context.put(Layered.class, null);
                            String layeredPrompt = layered(context, prompt);
                            if (layeredPrompt != null) return layeredPrompt;
                            StringBuilder text = new StringBuilder(prompt == null ? "" : prompt);
                            text.append(serviceTime(clock));
                            text.append("\n\n# 已授权 Wren 知识库\n");
                            java.util.List<String> limitedTables = new java.util.ArrayList<>();
                            var visible =
                                    turn == null
                                            ? access.visible(context)
                                            : List.of(dashboardGroup(context));
                            if (visible.isEmpty())
                                // 2026-10-22 log: with no knowledge base selected the model tried
                                // the wren CLI through run_python and blamed the sandbox.
                                text.append(
                                        "本轮未选择知识库，没有可查询的数据。用户问到数据时，直接请用户先在问数页面选择一个已发布的知识库；"
                                                + "不要用 run_python、命令行或其它方式自行连接 Wren 或数据库。\n");
                            for (var group : visible) {
                                text.append("- ")
                                        .append(group.getName())
                                        .append("：group_id=")
                                        .append(group.getId())
                                        .append("，已发布版本=")
                                        .append(group.getMdlVersion())
                                        .append("，状态=")
                                        .append(group.getMdlState())
                                        .append('\n');
                                if (windows != null) {
                                    var rules = windows.rules(group.getId());
                                    // spec160 §17: caliber and detail tables carry their own
                                    // default time, so a missing date is not asked for them.
                                    java.util.Set<String> governed =
                                            publishedRoot == null
                                                    ? java.util.Set.of()
                                                    : io.agentscope.dataagent.dataset
                                                            .CaliberCompiler.governedModels(
                                                            publishedRoot.apply(group.getId()));
                                    for (var rule : rules)
                                        if (!governed.contains(
                                                rule.table().toLowerCase(java.util.Locale.ROOT)))
                                            limitedTables.add(rule.table());
                                    if (publishedRoot != null)
                                        text.append(
                                                io.agentscope.dataagent.dataset.TemporalCondition
                                                        .describe(
                                                                publishedRoot.apply(group.getId()),
                                                                rules));
                                    if (publishedRoot != null && !group.isCaliberMode())
                                        text.append(
                                                io.agentscope.dataagent.dataset.ColumnValues
                                                        .describe(
                                                                publishedRoot.apply(group.getId()),
                                                                ZonedDateTime.now(clock)
                                                                        .toLocalDate(),
                                                                new java.util.HashSet<>(
                                                                        limitedTables)));
                                    text.append("当前数据库时间策略（仅运行参考，不写入MDL）：")
                                            .append(
                                                    new com.fasterxml.jackson.databind
                                                                    .ObjectMapper()
                                                            .writeValueAsString(rules))
                                            .append('\n');
                                }
                            }
                            text.append(dateRules(limitedTables));
                            String workflow = officialWorkflow(visible);
                            String mdl = officialMdl(visible);
                            text.append(workflow).append(mdl);
                            text.append(
                                    "数据库策略是当前平台窗口唯一来源，历史MDL或描述中的固定天数不能覆盖它。策略列表为空表示没有登记的受限表，不能凭历史描述推断限制。修改窗口到知识库事实表时间配置，无需修改MDL或重新发布。\n");
                            text.append("字段、业务口径、视图、Cube 与示例按需从官方工具读取；DIRTY 表示草稿未发布，问数仍使用已发布版本。\n");
                            text.append(
                                    """
                                    本轮只能查询当前选中的已授权知识库。未选库时作为普通聊天，不查询历史曾选的库；历史不能扩大本轮查询范围。
                                    多库问题分别按 group_id 调用各库工具并说明来源，不把不同工程模型写入同一 SQL，不猜测关联键。
                                    日期明确或问题不需要日期后，按上面的官方问数流程执行。当前会话中某个知识库第一次进入实际分析前，必须先调用一次官方 get_instructions 读取业务规则（默认过滤、默认使用的表、指标口径），
                                    之后同一知识库、同一发布版本内可复用已读规则；知识库或发布版本变化、或工具报告失效时重新调用。不同知识库的规则不能混用。
                                    上下文已有的技能正文、工具 schema、wren://mdl 与模型字段可以复用，不必每个问题重新 load_skill、describe_model 或列出全部模型/Cube。
                                    进入实际分析的新问题通过官方 recall_queries 召回相关示例，按需调用官方 describe_model 或 describe_cube；不要用旧查询结果替代本次执行。
                                    结果已足够支持答案时直接回答或分析；仅在错误、疑点、缺失证据或用户要求核验时增加诊断查询。
                                    不为凑步骤查询全表统计，也不省略会影响答案正确性的必要验证。
                                    SQL执行成功但结果为空是正常结果，不因无数据而改日期或追加探查。可选探查被时间门禁拒绝时停止本轮SQL尝试，根据已有证据回答或说明限制，不要求用户替探查选择日期。
                                    简单排名问题直接查询所需排名；结果已回答问题时，不额外统计全库总数、名称去重数或反复改写同一聚合。
                                    复杂比较先确定共同的时间窗口、用户粒度和少量核心指标，已有结果足够时收敛回答。连接明细与分层视图时，两侧都应使用一致时间范围；不要把分层视图的时间范围误当成明细表也已过滤。
                                    占比应在过滤分子之前确定完整分母，不把过滤后分组自身作为分母；保留实际数据覆盖和空值，不将局部Top榜推断为全库结论。
                                    分组、计数、求和、占比等基础统计在 SQL 中完成，不在回答中手工汇总多行结果。沙箱不可用时不要重复尝试同类操作；已有数据足够时直接用来展示，确需补充的基础统计才用聚合 SQL 取得，仍无法取得时说明限制，不手工计算。
                                    Top N 或单条结果优先使用官方 query_cube 的 order_by 与 limit；没有合适 Cube 时使用 run_sql 的标准 SQL（可按官方语法使用 LIMIT/OFFSET）。不要把 View（例如 valid_orders）传给 describe_model；View 用 get_mdl/describe_schema，Cube 用 describe_cube。
                                    """);
                            text.append("\n# 采样使用约束\n")
                                    .append(
                                            io.agentscope.dataagent.dataset.DatasetSampleDocuments
                                                    .POLICY)
                                    .append(
                                            "样本与规则仅从当前已发布工程获取，可通过官方 get_instructions"
                                                    + " 读取；不得使用未发布草稿。\n");
                            if (turn != null)
                                logDashboardContext(
                                        context,
                                        start,
                                        turn.existingDraft() ? "ON_DEMAND" : "CREATE",
                                        text.length() - (prompt == null ? 0 : prompt.length()),
                                        workflow.length(),
                                        mdl.length());
                            return text.toString();
                        })
                .subscribeOn(Schedulers.boundedElastic());
    }

    private boolean layeredContext;

    /** spec168: caliber knowledge bases get the layered context instead of the MDL. */
    public WrenQueryContextMiddleware withLayeredContext(boolean on) {
        this.layeredContext = on;
        return this;
    }

    /** spec168: the volatile tail of a layered context, sent last on every model call. */
    record Layered(String tail) {}

    /**
     * spec168 (ADR0171): a caliber knowledge base gets a stable system prompt (rules and the
     * table catalog, the same for one published version) and a volatile tail with the date.
     * Table details are read with {@code open_table}; the MDL and the official workflow are not
     * attached. Returns null when the knowledge base is read the usual way.
     */
    private String layered(RuntimeContext context, String prompt) {
        if (!layeredContext || publishedRoot == null || context == null) return null;
        var visible = access.visible(context);
        if (visible.size() != 1 || !visible.get(0).isCaliberMode()) return null;
        var group = visible.get(0);
        var root = publishedRoot.apply(group.getId());
        String catalog =
                root == null ? "" : io.agentscope.dataagent.dataset.CaliberContext.catalog(root);
        if (catalog.isEmpty()) return null;
        java.util.List<String> limitedTables = new java.util.ArrayList<>();
        if (windows != null) {
            java.util.Set<String> governed =
                    new java.util.HashSet<>(
                            io.agentscope.dataagent.dataset.CaliberCompiler.governedModels(root));
            // A detail table's query entry declares its own default date as well.
            io.agentscope.dataagent.dataset.DetailDeclaration.compiled(root)
                    .values()
                    .forEach(d -> governed.add(d.entry().toLowerCase(java.util.Locale.ROOT)));
            for (var rule : windows.rules(group.getId()))
                if (!governed.contains(rule.table().toLowerCase(java.util.Locale.ROOT)))
                    limitedTables.add(rule.table());
        }
        StringBuilder text =
                new StringBuilder(withoutSection(prompt == null ? "" : prompt, EXECUTION_HEADING));
        text.append("\n\n# 已授权知识库\n- ")
                .append(group.getName())
                .append("：group_id=")
                .append(group.getId())
                .append("，已发布版本=")
                .append(group.getMdlVersion())
                .append("。本轮只查这个知识库，历史曾选的库不能扩大范围。\n");
        if (!limitedTables.isEmpty()) text.append(dateRules(limitedTables));
        text.append(catalog);
        text.append("\n# 采样使用约束\n")
                .append(io.agentscope.dataagent.dataset.DatasetSampleDocuments.POLICY)
                .append('\n');
        context.put(
                Layered.class,
                new Layered(
                        serviceDate(clock)
                                + io.agentscope.dataagent.dataset.DefaultPeriods.describe(
                                        ZonedDateTime.now(clock).toLocalDate())));
        return text.toString();
    }

    /** The heading of the SQL execution rules a caliber knowledge base leaves out. */
    static final String EXECUTION_HEADING = "# 问数执行边界";

    /** The prompt without one top-level section: its heading up to the next top-level one. */
    static String withoutSection(String prompt, String heading) {
        int start = prompt.indexOf(heading + "\n");
        if (start < 0) return prompt;
        int end = prompt.indexOf("\n# ", start + heading.length());
        return end < 0
                ? prompt.substring(0, start)
                : prompt.substring(0, start) + prompt.substring(end + 1);
    }

    /** The date part of the service clock; the day, not the second, so caches survive. */
    static String serviceDate(Clock clock) {
        var now = ZonedDateTime.now(clock);
        return "当前日期："
                + now.toLocalDate()
                + "（服务时区 "
                + now.getZone().getId()
                + "）。用户说“今天”“昨天”“最近”等按这个日期换算。";
    }

    /**
     * Date-first clarification applies only to registered limited fact tables. Emitting it for
     * knowledge bases without any made the model ask for dates (and years) it did not need.
     */
    static String dateRules(java.util.List<String> limitedTables) {
        if (limitedTables.isEmpty())
            return "\n"
                       + "# 受限事实表日期约束\n"
                       + "当前选中知识库没有登记受限事实表：问题未写日期时不因此追问：列出了默认日期的统计表按默认日期查一期，其余表按问题直接分析，并在答案中说明所用数据范围。用户写了月日未写年份时按当前年份理解，不再确认。\n";
        return "\n# 问数最高优先级：受限事实表缺少日期先询问\n受限事实表："
                + String.join("、", new java.util.LinkedHashSet<>(limitedTables))
                + "\n"
                + "分析涉及以上表时，先根据用户问题和已有对话判断是否已提供日期。未提供时直接询问日期范围，本轮不执行分析SQL或日期探查SQL；这一约束优先于自主探索、技能加载和样例召回。禁止为补足用户未提供的日期执行MIN/MAX、日期排序取首尾记录或其它数据探查，也不得自行选一个日期范围代替用户决定。用户已写明月日、月份（如\"10月\"即该月整月）或相对日期即视为已提供日期，未写年份按当前年份理解，不再确认。用户给出的范围超过该表时间策略的最大天数（例如整年）时，本轮不执行分析SQL，直接回复：该表单次查询最多多少天，请给出不超过上限的具体日期范围；不提出拆分成多次查询再汇总的方案。只涉及其它表、结构查询或业务规则解释时不强制询问日期。直接给出面向用户的回复，不输出推理过程。\n";
    }

    /** Service clock block shared by query and modeling contexts; matches the SQL gate's zone. */
    static String serviceTime(Clock clock) {
        var now = ZonedDateTime.now(clock).truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        return "\n\n# 当前服务时间\n当前时间："
                + now.toOffsetDateTime()
                + "\n当前日期："
                + now.toLocalDate()
                + "\n服务时区："
                + now.getZone().getId()
                + '\n';
    }
}
