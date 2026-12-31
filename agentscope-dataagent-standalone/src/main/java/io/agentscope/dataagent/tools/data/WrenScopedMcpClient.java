package io.agentscope.dataagent.tools.data;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.tool.mcp.McpClientWrapper;
import io.agentscope.dataagent.dataset.CaliberQueryGate;
import io.agentscope.dataagent.dataset.ColumnValues;
import io.agentscope.dataagent.dataset.DatasetException;
import io.agentscope.dataagent.dataset.FactQueryWindowPolicy;
import io.agentscope.dataagent.dataset.MdlCatalog;
import io.agentscope.dataagent.dataset.WrenPublishedProject;
import io.agentscope.dataagent.dataset.WrenQueryAccess;
import io.agentscope.dataagent.runtime.wren.WrenQueryGateway;
import io.modelcontextprotocol.spec.McpSchema;
import java.time.Clock;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/** Invocation-owned MCP adapter. Never register this client on a shared agent toolkit. */
public final class WrenScopedMcpClient extends McpClientWrapper {
    private static final Logger log = LoggerFactory.getLogger(WrenScopedMcpClient.class);
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Set<String> DATA_QUERIES = Set.of("run_sql", "query_cube");

    /** The official query's own ceiling; analysis turns always ask for all of it. */
    static final int ANALYSIS_QUERY_LIMIT = 10000;

    /** Analysis results above this reach the model as a summary, never smaller queries. */
    static final int ANALYSIS_INLINE_ROWS = 500;

    private static final int ANALYSIS_SAMPLE_ROWS = 5;

    /** A cut-off result would silently misattribute, so it never becomes an analysis input. */
    private static final String ANALYSIS_TRUNCATED_NOTE =
            "\n*(结果超过 "
                    + ANALYSIS_QUERY_LIMIT
                    + " 行已被截断，不完整的数据不能用于分析，未生成数据文件。"
                    + "请减少维度或缩小时间范围后重新取数，不要用这份结果计算。)*\n";

    public static final Set<String> READ_TOOLS =
            Set.of(
                    "run_sql",
                    "query_cube",
                    "dry_run",
                    "dry_plan",
                    "get_mdl",
                    "list_models",
                    "describe_model",
                    "get_data_source",
                    "list_cubes",
                    "describe_cube",
                    "list_functions",
                    "get_instructions",
                    "recall_queries",
                    "get_context",
                    "describe_schema",
                    "list_stored_queries",
                    "list_knowledge",
                    io.agentscope.dataagent.dataset.CaliberContext.OPEN_TABLE,
                    io.agentscope.dataagent.dataset.CaliberContext.FIND_NAMES,
                    ComputeTool.NAME,
                    PlaybookRun.OPEN,
                    PlaybookRun.STEP);

    /**
     * spec168 (ADR0171): the official tools a caliber knowledge base offers the model. Table
     * descriptions come from {@code open_table} and examples are recalled by the platform, so
     * the official reading tools are not offered.
     */
    public static final Set<String> CALIBER_TOOLS = Set.of("query_cube", "run_sql");

    /** The platform tools answered from the published snapshot, never forwarded to Wren. */
    static final Set<String> LOCAL_TOOLS =
            Set.of(
                    io.agentscope.dataagent.dataset.CaliberContext.OPEN_TABLE,
                    io.agentscope.dataagent.dataset.CaliberContext.FIND_NAMES,
                    ComputeTool.NAME,
                    PlaybookRun.OPEN,
                    PlaybookRun.STEP);

    private final RuntimeContext context;
    private final String groupId;
    private final WrenQueryAccess access;
    private final WrenQueryGateway gateway;
    private final WrenPublishedProject projects;
    private final FactQueryWindowPolicy windowPolicy;
    private final Clock clock;
    private volatile boolean closed;
    private QueryDataFiles dataFiles;
    private QueryCheck pendingCheck;
    private String maintenanceEvidence;
    private int evidenceVersion;
    private boolean dimensionChecked;

    /** The turn's question and what the user wrote earlier in the conversation. */
    public record UserQuestion(String text, List<String> earlier) {
        public UserQuestion(String text) {
            this(text, List.of());
        }
    }

    private record QueryCheck(
            int version,
            String tool,
            Map<String, Object> args,
            CaliberQueryGate.RegistrationGap gap) {}

    /** Attaches the CSV handoff for {@code run_python}; without it results carry no data file. */
    public WrenScopedMcpClient withDataFiles(QueryDataFiles files) {
        this.dataFiles = files;
        return this;
    }

    private io.agentscope.dataagent.dataset.RelatedReports reports;

    /** spec172: receipts also name the source tables read and their related BI reports. */
    public WrenScopedMcpClient withReports(io.agentscope.dataagent.dataset.RelatedReports value) {
        this.reports = value;
        return this;
    }

    private record SuccessfulQuery(Map<String, Object> receipt, String payload) {}

    private final Map<String, SuccessfulQuery> successfulQueries = new java.util.HashMap<>();

    public WrenScopedMcpClient(
            RuntimeContext context,
            String groupId,
            WrenQueryAccess access,
            WrenQueryGateway gateway,
            WrenPublishedProject projects,
            MdlCatalog mdlCatalog,
            FactQueryWindowPolicy windowPolicy) {
        this(context, groupId, access, gateway, projects, windowPolicy, Clock.systemDefaultZone());
    }

    WrenScopedMcpClient(
            RuntimeContext context,
            String groupId,
            WrenQueryAccess access,
            WrenQueryGateway gateway,
            WrenPublishedProject projects,
            FactQueryWindowPolicy windowPolicy,
            Clock clock) {
        super("wren-" + Objects.requireNonNull(groupId));
        this.context = Objects.requireNonNull(context);
        this.groupId = groupId;
        this.access = Objects.requireNonNull(access);
        this.gateway = Objects.requireNonNull(gateway);
        this.projects = Objects.requireNonNull(projects);
        this.windowPolicy = windowPolicy;
        this.clock = Objects.requireNonNull(clock);
    }

    public WrenScopedMcpClient(
            RuntimeContext context,
            String groupId,
            WrenQueryAccess access,
            WrenQueryGateway gateway,
            WrenPublishedProject projects,
            MdlCatalog mdlCatalog) {
        this(context, groupId, access, gateway, projects, mdlCatalog, null);
    }

    /** Compatibility constructor for unit fixtures without a published catalog. */
    public WrenScopedMcpClient(
            RuntimeContext context,
            String groupId,
            WrenQueryAccess access,
            WrenQueryGateway gateway,
            WrenPublishedProject projects) {
        this(
                context,
                groupId,
                access,
                gateway,
                projects,
                new MdlCatalog(new io.agentscope.dataagent.dataset.WrenProperties()),
                null);
    }

    private <T> T measured(String phase, java.util.function.Supplier<T> action) {
        long started = System.nanoTime();
        try {
            T result = action.get();
            io.agentscope.dataagent.runtime.observability.ExecutionTimingMiddleware.record(
                    context, phase, "", started, "SUCCESS");
            return result;
        } catch (RuntimeException failure) {
            io.agentscope.dataagent.runtime.observability.ExecutionTimingMiddleware.record(
                    context, phase, "", started, "ERROR");
            throw failure;
        }
    }

    private boolean layeredContext;

    /** spec168: lets a caliber knowledge base be read through the layered context. */
    public WrenScopedMcpClient withLayeredContext(boolean on) {
        this.layeredContext = on;
        return this;
    }

    /** spec168: whether this knowledge base is read through the layered caliber context. */
    private boolean layered() {
        return layeredContext
                && projects != null
                && access.resolve(context, groupId).isCaliberMode();
    }

    /**
     * spec168: the confirmed questions similar to this turn's question, recalled by the platform
     * once per turn for a layered caliber knowledge base; null when none matched or recall is not
     * offered. A failing recall never stops the turn.
     */
    public String recalled(String question) {
        if (question == null || question.isBlank() || !layered()) return null;
        try {
            McpSchema.CallToolResult result =
                    callTool("recall_queries", Map.of("question", question)).block();
            if (result == null || Boolean.TRUE.equals(result.isError())) return null;
            StringBuilder text = new StringBuilder();
            for (McpSchema.Content c : result.content())
                if (c instanceof McpSchema.TextContent t) text.append(t.text());
            String body = text.toString().strip();
            if (body.isEmpty() || body.replaceAll("\\s", "").contains("\"matches\":[]"))
                return null;
            return body.length() > RECALLED_CHARS ? body.substring(0, RECALLED_CHARS) + "…" : body;
        } catch (RuntimeException e) {
            log.warn("platform recall skipped: {}", e.getMessage());
            return null;
        }
    }

    /** Recalled examples kept in the tail of a model call. */
    static final int RECALLED_CHARS = 3000;

    private static List<McpSchema.Tool> localTools() {
        List<McpSchema.Tool> out = new java.util.ArrayList<>(platformReadTools());
        if (ComputeEngine.unavailable() == null) out.add(ComputeTool.schema());
        return out;
    }

    /** spec181: the value search of a knowledge base without caliber lists. */
    private static McpSchema.Tool valueSearch() {
        return new McpSchema.Tool(
                io.agentscope.dataagent.dataset.CaliberContext.FIND_NAMES,
                null,
                "在一张表已读到的维度取值里查与用户的词字面相近的原值，返回候选及其所在列。取值没有全部列出、或用户的词与列出的原值不一致时使用；只给候选，是否同一个意思由你判断。",
                new McpSchema.JsonSchema(
                        "object",
                        Map.of(
                                "table",
                                Map.of("type", "string", "description", "“各表的维度取值”里的表名"),
                                "words",
                                Map.of(
                                        "type",
                                        "array",
                                        "items",
                                        Map.of("type", "string"),
                                        "description",
                                        "用户说的词，照抄原文")),
                        List.of("table", "words"),
                        false,
                        null,
                        null),
                null,
                null,
                null);
    }

    /** Tables whose missing date is asked for rather than defaulted. */
    private java.util.Set<String> datedTables() {
        java.util.Set<String> out = new java.util.HashSet<>();
        if (windowPolicy != null) windowPolicy.rules(groupId).forEach(r -> out.add(r.table()));
        return out;
    }

    private static List<McpSchema.Tool> platformReadTools() {
        Map<String, Object> table =
                Map.of("type", "string", "description", "表目录里的表名（指标名、查询入口或 assessment_results）");
        return List.of(
                new McpSchema.Tool(
                        io.agentscope.dataagent.dataset.CaliberContext.OPEN_TABLE,
                        null,
                        "读取一张表的说明：指标、口径、维度、名称清单、时间写法和查询写法。选中表后、第一次查询这张表之前调用；同一会话读过的表不用再读。",
                        new McpSchema.JsonSchema(
                                "object",
                                Map.of("table", table),
                                List.of("table"),
                                false,
                                null,
                                null),
                        null,
                        null,
                        null),
                new McpSchema.Tool(
                        io.agentscope.dataagent.dataset.CaliberContext.FIND_NAMES,
                        null,
                        "在一张表的口径、业务叫法、名称清单和范围取值里查与用户的词字面相近的名称，返回候选及其所在维度。只给候选，是否同一个意思由你判断。",
                        new McpSchema.JsonSchema(
                                "object",
                                Map.of(
                                        "table",
                                        table,
                                        "words",
                                        Map.of(
                                                "type",
                                                "array",
                                                "items",
                                                Map.of("type", "string"),
                                                "description",
                                                "用户说的词，照抄原文")),
                                List.of("table", "words"),
                                false,
                                null,
                                null),
                        null,
                        null,
                        null));
    }

    /**
     * spec169: a caliber knowledge base's {@code query_cube} also takes the structured plan; the
     * platform translates it before the official call, so Wren never sees these keys.
     */
    static McpSchema.Tool withPlan(McpSchema.Tool tool) {
        if (!"query_cube".equals(tool.name()) || tool.inputSchema() == null) return tool;
        McpSchema.JsonSchema s = tool.inputSchema();
        Map<String, Object> properties =
                new java.util.LinkedHashMap<>(s.properties() == null ? Map.of() : s.properties());
        // The official members carry no description; next to described plan keys the model
        // left cube out of its first call, so the two it always needs are described and required.
        properties.put("cube", Map.of("type", "string", "description", "必填：表目录里的表名（指标名），每次查询都要写"));
        properties.put(
                "measures",
                Map.of(
                        "type",
                        "array",
                        "items",
                        Map.of("type", "string"),
                        "description",
                        "必填：要取的指标，至少一个"));
        properties.putAll(io.agentscope.dataagent.dataset.CaliberContext.planProperties());
        List<String> required = new java.util.ArrayList<>(List.of("cube", "measures"));
        if (s.required() != null)
            s.required().stream().filter(r -> !required.contains(r)).forEach(required::add);
        return new McpSchema.Tool(
                tool.name(),
                tool.title(),
                tool.description(),
                new McpSchema.JsonSchema(
                        s.type(),
                        properties,
                        required,
                        s.additionalProperties(),
                        s.defs(),
                        s.definitions()),
                tool.outputSchema(),
                tool.annotations(),
                tool.meta());
    }

    /** Answers {@code open_table} and {@code find_names} from the published snapshot. */
    /**
     * spec171 P2: this turn's results, q1, q2 for queries and c1, c2 for computations. The client
     * lives for one turn, so the tables do too.
     */
    private final ResultTables results = new ResultTables();

    ResultTables results() {
        return results;
    }

    private McpSchema.CallToolResult compute(Map<String, Object> arguments) {
        if (!layered()) throw new DatasetException("当前知识库不提供 " + ComputeTool.NAME, 400);
        String text;
        try {
            text = ComputeTool.call(arguments, results);
        } catch (ComputeEngine.ComputeException e) {
            throw new DatasetException(e.getMessage(), 400);
        } catch (LinkageError e) {
            // Reactor would rethrow this as JVM-fatal and the tool call would never answer.
            log.error("compute failed to link", e);
            throw new DatasetException(ComputeEngine.UNAVAILABLE, 503);
        }
        return McpSchema.CallToolResult.builder()
                .content(List.of(new McpSchema.TextContent(text)))
                .isError(false)
                .build();
    }

    /**
     * spec171 P2: a query result as a table, with the dimensions the query fixed added as constant
     * columns, so a later JOIN or comparison sees the whole coordinate of each row.
     */
    static ResultTables.Parsed withCoordinates(
            ResultTables.Parsed parsed, io.agentscope.dataagent.dataset.Grounding grounding) {
        if (grounding == null) return parsed;
        List<String> columns = new java.util.ArrayList<>(parsed.columns());
        List<String> values = new java.util.ArrayList<>();
        for (io.agentscope.dataagent.dataset.Grounding.Condition c : grounding.conditions()) {
            if (c.column() == null
                    || c.value() == null
                    || io.agentscope.dataagent.dataset.Grounding.Source.GROUPED
                            .label()
                            .equals(c.source())
                    || columns.contains(c.column())) continue;
            columns.add(c.column());
            values.add(c.value());
        }
        if (values.isEmpty()) return parsed;
        List<List<Object>> rows = new java.util.ArrayList<>();
        for (List<Object> row : parsed.rows()) {
            List<Object> out = new java.util.ArrayList<>(row);
            out.addAll(values);
            rows.add(java.util.Collections.unmodifiableList(out));
        }
        return new ResultTables.Parsed(columns, rows);
    }

    /** spec171 P3: the checklist of the playbooks opened this turn. */
    private final PlaybookRun playbooks = new PlaybookRun();

    /** Steps of opened playbooks still unrecorded, for the tail of the next model call. */
    public String playbookReminder() {
        return playbooks.reminder();
    }

    private McpSchema.CallToolResult playbook(String tool, Map<String, Object> arguments) {
        if (!layered()) throw new DatasetException("当前知识库不提供 " + tool, 400);
        Map<String, Object> args = arguments == null ? Map.of() : arguments;
        String text =
                PlaybookRun.OPEN.equals(tool)
                        ? playbooks.open(projects.publishedRoot(groupId), args)
                        : playbooks.step(args, results);
        return McpSchema.CallToolResult.builder()
                .content(List.of(new McpSchema.TextContent(text)))
                .isError(false)
                .build();
    }

    private McpSchema.CallToolResult local(String tool, Map<String, Object> arguments) {
        boolean layered = layered();
        if (!layered
                && (projects == null
                        || access.resolve(context, groupId).isCaliberMode()
                        || !io.agentscope.dataagent.dataset.CaliberContext.FIND_NAMES.equals(tool)))
            throw new DatasetException("当前知识库不提供 " + tool, 400);
        java.nio.file.Path root = projects.publishedRoot(groupId);
        Object table = arguments == null ? null : arguments.get("table");
        if (!(table instanceof String name) || name.isBlank())
            throw new DatasetException("请在 table 里写表目录中的表名", 400);
        String text;
        if (io.agentscope.dataagent.dataset.CaliberContext.OPEN_TABLE.equals(tool))
            text = io.agentscope.dataagent.dataset.CaliberContext.table(root, name);
        else {
            Object raw = arguments.get("words");
            List<String> words =
                    raw instanceof List<?> l
                            ? l.stream().map(String::valueOf).toList()
                            : raw == null ? List.of() : List.of(String.valueOf(raw));
            text =
                    layered
                            ? io.agentscope.dataagent.dataset.CaliberContext.find(root, name, words)
                            : ColumnValues.find(root, name, words);
        }
        if (text == null) throw new DatasetException("表目录里没有「" + name + "」，请用表目录中的表名", 400);
        return McpSchema.CallToolResult.builder()
                .content(List.of(new McpSchema.TextContent(text)))
                .isError(false)
                .build();
    }

    private void authorize() {
        if (closed) throw new DatasetException("本轮 Wren 工具已关闭", 409);
        access.resolve(context, groupId);
    }

    @Override
    public Mono<Void> initialize() {
        return listTools().doOnSuccess(ignored -> initialized = true).then();
    }

    @Override
    public Mono<List<McpSchema.Tool>> listTools() {
        return Mono.fromCallable(
                        () -> {
                            authorize();
                            boolean layered = layered();
                            List<McpSchema.Tool> tools =
                                    new java.util.ArrayList<>(
                                            gateway
                                                    .listToolsAuthorized(groupId, this::authorize)
                                                    .stream()
                                                    .filter(
                                                            tool ->
                                                                    layered
                                                                            ? CALIBER_TOOLS
                                                                                    .contains(
                                                                                            tool
                                                                                                    .name())
                                                                            : READ_TOOLS.contains(
                                                                                            tool
                                                                                                    .name())
                                                                                    && !LOCAL_TOOLS
                                                                                            .contains(
                                                                                                    tool
                                                                                                            .name()))
                                                    .toList());
                            if (layered) {
                                tools.replaceAll(WrenScopedMcpClient::withPlan);
                                tools.addAll(localTools());
                                // spec171 P3: playbook tools only where playbooks exist.
                                if (!io.agentscope.dataagent.dataset.Playbooks.read(
                                                projects.publishedRoot(groupId))
                                        .isEmpty()) {
                                    tools.add(PlaybookRun.openSchema());
                                    tools.add(PlaybookRun.stepSchema());
                                }
                            } else if (projects != null
                                    && !access.resolve(context, groupId).isCaliberMode()
                                    && !ColumnValues.load(projects.publishedRoot(groupId))
                                            .isEmpty()) tools.add(valueSearch());
                            // Discovery is re-authorized; cached definitions are not an
                            // authorization decision.
                            cachedTools.clear();
                            tools.forEach(tool -> cachedTools.put(tool.name(), tool));
                            return tools;
                        })
                .subscribeOn(Schedulers.boundedElastic());
    }

    @Override
    public Mono<McpSchema.CallToolResult> callTool(String tool, Map<String, Object> arguments) {
        return callTool(tool, arguments, Map.of());
    }

    @Override
    public Mono<McpSchema.CallToolResult> callTool(
            String tool, Map<String, Object> arguments, Map<String, Object> meta) {
        return Mono.fromCallable(
                        () -> {
                            measured(
                                    "tool.authorization",
                                    () -> {
                                        authorize();
                                        return null;
                                    });
                            if (!READ_TOOLS.contains(tool))
                                throw new DatasetException("问数仅开放只读官方工具；样例写入需要最终答案点赞", 403);
                            if (ComputeTool.NAME.equals(tool)) return compute(arguments);
                            if (PlaybookRun.OPEN.equals(tool) || PlaybookRun.STEP.equals(tool))
                                return playbook(tool, arguments);
                            if (LOCAL_TOOLS.contains(tool)) return local(tool, arguments);
                            // spec102: an analysis turn queries only after the user confirmed
                            // the parameter card.
                            AnalysisTurn analysis = context.get(AnalysisTurn.class);
                            if (analysis != null
                                    && !analysis.confirmed()
                                    && Set.of("run_sql", "query_cube").contains(tool))
                                throw new DatasetException(
                                        "本轮为《"
                                                + analysis.name()
                                                + "》参数确认，用户确认参数前不执行查询；请调用 propose_analysis"
                                                + " 提交预填参数后结束本轮。",
                                        409);
                            if (measured(
                                            "tool.discovery",
                                            () ->
                                                    gateway.listToolsAuthorized(
                                                            groupId, this::authorize))
                                    .stream()
                                    .noneMatch(schema -> tool.equals(schema.name())))
                                throw new DatasetException("当前工程未提供该官方工具，请刷新工具定义", 400);
                            Map<String, Object> args =
                                    arguments == null
                                            ? Map.of()
                                            : new java.util.LinkedHashMap<>(arguments);
                            boolean query = DATA_QUERIES.contains(tool);
                            if (query) clearEvidence();
                            if (Set.of("run_sql", "dry_run", "dry_plan").contains(tool)) {
                                if (!(args.get("sql") instanceof String sql))
                                    throw new DatasetException("官方 sql 参数不能为空", 400);
                                OfficialWrenToolkit.requireReadOnly(sql);
                                validateQueryBoundary(tool, sql);
                                // spec149 P5: tables with a published caliber list are read
                                // through their Cube, never by rebuilding conditions in SQL.
                                // spec149 P7-2 (ADR0156): a caliber knowledge base is read only
                                // through its caliber Cubes; raw SQL would rebuild conditions.
                                // spec160 (ADR0161): except the query entry of a detail table,
                                // under its declaration's hard constraints.
                                if ("run_sql".equals(tool)
                                        && access.resolve(context, groupId).isCaliberMode()) {
                                    String refused =
                                            projects == null
                                                    ? io.agentscope.dataagent.dataset
                                                            .DetailQueryGate.CALIBER_ONLY
                                                    : io.agentscope.dataagent.dataset
                                                            .DetailQueryGate.check(
                                                            projects.publishedRoot(groupId), sql);
                                    if (refused != null) throw new DatasetException(refused, 400);
                                }
                                if ("run_sql".equals(tool) && projects != null) {
                                    String refused =
                                            io.agentscope.dataagent.dataset.CaliberQueryGate
                                                    .checkSql(projects.publishedRoot(groupId), sql);
                                    if (refused == null
                                            && !access.resolve(context, groupId).isCaliberMode())
                                        refused =
                                                ColumnValues.check(
                                                        projects.publishedRoot(groupId),
                                                        sql,
                                                        LocalDate.now(clock),
                                                        datedTables());
                                    if (refused != null) throw new DatasetException(refused, 400);
                                }
                            }
                            CaliberQueryGate.DefaultPeriod defaultPeriod = null;
                            io.agentscope.dataagent.dataset.Grounding grounding = null;
                            List<String> scopeNotes = List.of();
                            List<CaliberQueryGate.Companion> companions = List.of();
                            if ("query_cube".equals(tool)) {
                                if (layered()
                                        && (!(args.get("cube") instanceof String cube)
                                                || cube.isBlank()))
                                    throw new DatasetException(
                                            "query_cube 缺少 cube：写表目录里的表名，measures 至少写一个指标；scope"
                                                    + " 等其余参数保持不变后重查。",
                                            400);
                                var timed =
                                        CaliberQueryGate.timeAsPeriod(
                                                projects.publishedRoot(groupId), args);
                                args =
                                        CaliberQueryGate.valueWithUnit(
                                                projects.publishedRoot(groupId), timed.args());
                                // Wren's time range end is exclusive.
                                String emptyRange = CubeTimeRangeCheck.check(args);
                                if (emptyRange != null) throw new DatasetException(emptyRange, 400);
                                int version = access.resolve(context, groupId).getMdlVersion();
                                var prepared =
                                        CaliberQueryGate.prepare(
                                                projects.publishedRoot(groupId),
                                                args,
                                                LocalDate.now(clock),
                                                asked(analysis != null, args),
                                                (effective, gap) ->
                                                        recordGap(version, effective, gap));
                                // spec171 (ADR0176): a refusal states a fact of this query only;
                                // the same query always meets the same answer, and parallel
                                // queries cannot change each other's.
                                if (prepared.refusal() != null)
                                    throw new DatasetException(prepared.refusal(), 400);
                                args = prepared.args();
                                grounding = prepared.grounding();
                                defaultPeriod = prepared.defaultPeriod();
                                scopeNotes = new java.util.ArrayList<>(prepared.notes());
                                if (timed.note() != null) scopeNotes.add(timed.note());
                                companions = prepared.companions();
                            }
                            // Analysis scripts need the whole result, so the row limit is not
                            // left to the model's guess.
                            if (analysis != null && "run_sql".equals(tool))
                                args.put("limit", ANALYSIS_QUERY_LIMIT);

                            if (Set.of("recall_queries", "get_context").contains(tool))
                                measured(
                                        "index.prepare",
                                        () ->
                                                projects.indexed(
                                                        context.getUserId(), groupId, context));
                            // Client metadata is not trusted for user/project selection and is
                            // never forwarded.
                            synchronized (successfulQueries) {
                                authorize();
                                int version = access.resolve(context, groupId).getMdlVersion();
                                String cacheKey =
                                        version
                                                + ":"
                                                + tool
                                                + ":"
                                                + JSON.writeValueAsString(
                                                        new java.util.TreeMap<>(args))
                                                + (companions.isEmpty()
                                                        ? ""
                                                        : JSON.writeValueAsString(companions));
                                if (query && successfulQueries.containsKey(cacheKey)) {
                                    var cached = successfulQueries.get(cacheKey);
                                    if (emptyQueries.contains(cacheKey))
                                        pendingCheck = new QueryCheck(version, tool, args, null);
                                    return queryResponse(
                                            cached, defaultPeriod, scopeNotes, grounding);
                                }
                                Failure failed = failures.get(failureKey(tool, arguments));
                                if (failed != null && failed.count() >= MAX_SAME_FAILURES)
                                    return error(failed.text() + stop(failed.count(), true));
                                long started = System.nanoTime();
                                WrenQueryGateway.WrenCallResult result =
                                        gateway.callAuthorized(
                                                groupId, tool, args, this::authorize);
                                io.agentscope.dataagent.runtime.observability
                                        .ExecutionTimingMiddleware.record(
                                        context,
                                        "wren." + tool,
                                        "",
                                        started,
                                        result.ok() ? "SUCCESS" : "ERROR");
                                // spec149 P7: a caliber measure is one row's value; an empty one
                                // means several rows met, so the result is refused, not cached.
                                if ("query_cube".equals(tool) && result.ok() && projects != null) {
                                    String refused =
                                            io.agentscope.dataagent.dataset.CaliberQueryGate
                                                    .checkResult(
                                                            projects.publishedRoot(groupId),
                                                            args,
                                                            compactRows(result.payload()));
                                    if (refused != null && !hasRows(args, result.payload()))
                                        // spec181: no row in this period, not several rows.
                                        result = new WrenQueryGateway.WrenCallResult(true, NO_ROWS);
                                    else if (refused != null)
                                        throw new DatasetException(refused, 400);
                                }
                                String payload =
                                        query && result.ok()
                                                ? compactRows(result.payload())
                                                : result.payload();
                                if (query
                                        && result.ok()
                                        && analysis == null
                                        && emptyRows(payload)) {
                                    emptyQueries.add(cacheKey);
                                    if (grounding != null)
                                        // spec170: the name catalog already holds this row, so
                                        // only the period can be empty.
                                        payload +=
                                                "\n\n**取数核查（平台）：** 名称目录确认这个组合存在，但查询的账期（"
                                                        + grounding.period()
                                                        + "）没有这一行数据，不是人数为 0。不要调用"
                                                        + " check_query_dimension 核实取值。";
                                    else {
                                        pendingCheck = new QueryCheck(version, tool, args, null);
                                        payload +=
                                                "\n\n"
                                                    + "**取数核查（平台）：** 本次筛选没有返回记录。若一个明确的范围值需要核实，可调用"
                                                    + " check_query_dimension，保留本次账期、指标及其余条件。空结果本身不构成口径配置问题。";
                                    }
                                    String grouped =
                                            "query_cube".equals(tool) && projects != null
                                                    ? io.agentscope.dataagent.dataset
                                                            .CaliberQueryGate.emptyScopeNote(
                                                            projects.publishedRoot(groupId), args)
                                                    : null;
                                    if (grouped != null) payload += grouped;
                                    String latest =
                                            projects == null
                                                    ? null
                                                    : "query_cube".equals(tool)
                                                            ? latest(args, false)
                                                            : latestOfEntry(args.get("sql"));
                                    if (latest != null)
                                        payload +=
                                                "\n\n**数据日期（平台）：** 本表最新一期是 "
                                                        + latest
                                                        + "。用户没说日期，或说的是“最近”“近几天”“昨天”这类相对时间时，以最新一期为准重查一次，"
                                                        + "并说明数据截至哪一期；用户指定了具体日期时，如实说明这一期没有数据。";
                                }
                                if ("describe_model".equals(tool)
                                        && result.ok()
                                        && projects != null
                                        && layeredContext
                                        && !access.resolve(context, groupId).isCaliberMode())
                                    payload +=
                                            ColumnValues.describeTable(
                                                    projects.publishedRoot(groupId),
                                                    String.valueOf(args.get("name")),
                                                    LocalDate.now(clock),
                                                    datedTables());
                                if ("run_sql".equals(tool)
                                        && result.ok()
                                        && analysis == null
                                        && projects != null
                                        && nothingFound(payload)
                                        && !access.resolve(context, groupId).isCaliberMode()) {
                                    String near =
                                            ColumnValues.nearValues(
                                                    projects.publishedRoot(groupId),
                                                    String.valueOf(args.get("sql")));
                                    if (near != null) payload += "\n\n**取值核对（平台）：** " + near;
                                }
                                boolean partial =
                                        analysis != null
                                                && query
                                                && result.ok()
                                                && truncated(result.payload());
                                if (analysis != null && query && result.ok())
                                    payload = summarizeForAnalysis(payload);
                                // spec096: hand the rows to run_python as a session CSV; the
                                // note is best-effort and never turns a successful query into
                                // an error.
                                if (partial) payload += ANALYSIS_TRUNCATED_NOTE;
                                else if (query && result.ok() && dataFiles != null)
                                    payload +=
                                            dataFiles.note(
                                                    context,
                                                    result.payload(),
                                                    analysis != null || !layered());
                                // spec149 P7: rows of a caliber Cube are finished statistics of
                                // different calibers or periods; a platform total would invite
                                // adding them, so none is offered.
                                boolean finished =
                                        "query_cube".equals(tool)
                                                && projects != null
                                                && io.agentscope.dataagent.dataset.CaliberQueryGate
                                                        .generatedCube(
                                                                projects.publishedRoot(groupId),
                                                                args.get("cube"));
                                // spec171 P2: every result of a layered knowledge base is a
                                // table the compute tool can read.
                                if (!partial && query && result.ok() && layered()) {
                                    ResultTables.Parsed parsed =
                                            ResultTables.parse(compactRows(result.payload()));
                                    if (parsed != null && !parsed.rows().isEmpty()) {
                                        parsed = withCoordinates(parsed, grounding);
                                        Object source = args.getOrDefault("cube", args.get("sql"));
                                        ResultTables.Table registered =
                                                results.addQuery(
                                                        parsed.columns(),
                                                        parsed.rows(),
                                                        tool + ":" + source,
                                                        finished || grounding != null);
                                        payload += ComputeTool.registered(registered);
                                    }
                                }
                                if (!partial && query && result.ok() && !finished)
                                    payload +=
                                            columnTotals(
                                                    compactRows(result.payload()),
                                                    String.valueOf(args.getOrDefault("sql", "")));
                                if (finished && result.ok())
                                    payload +=
                                            io.agentscope.dataagent.dataset.CaliberQueryGate
                                                            .assessmentCube(
                                                                    projects.publishedRoot(groupId),
                                                                    args.get("cube"))
                                                    ? io.agentscope.dataagent.dataset
                                                            .CaliberQueryGate.assessmentNote(
                                                            compactRows(result.payload()))
                                                    : io.agentscope.dataagent.dataset
                                                            .CaliberQueryGate.noSumNote(
                                                            compactRows(result.payload()));
                                String groupedNote =
                                        finished
                                                        && result.ok()
                                                        && !emptyRows(compactRows(result.payload()))
                                                ? io.agentscope.dataagent.dataset.CaliberQueryGate
                                                        .groupedScopeNote(
                                                                projects.publishedRoot(groupId),
                                                                args)
                                                : null;
                                if (groupedNote != null) payload += groupedNote;
                                String covered =
                                        "query_cube".equals(tool)
                                                        && result.ok()
                                                        && projects != null
                                                        && !emptyRows(compactRows(result.payload()))
                                                        // Later than the default period only: an
                                                        // earlier one that returned rows is there.
                                                        && io.agentscope.dataagent.dataset.RowQuery
                                                                .afterDefault(
                                                                        projects.publishedRoot(
                                                                                groupId),
                                                                        args,
                                                                        LocalDate.now(clock))
                                                ? io.agentscope.dataagent.dataset.RowQuery
                                                        .beyondLatest(args, latest(args, false))
                                                : null;
                                if (covered != null) payload += covered;
                                List<Map<String, Object>> companionReceipts =
                                        new java.util.ArrayList<>();
                                if (finished && result.ok()) {
                                    remember(compactRows(result.payload()));
                                    for (var companion : companions) {
                                        var done = companion(companion);
                                        payload += done.text();
                                        companionReceipts.add(done.receipt());
                                    }
                                }
                                if (result.ok() && query) {
                                    Map<String, Object> receipt = new LinkedHashMap<>();
                                    receipt.put("groupId", groupId);
                                    receipt.put("tool", tool);
                                    receipt.put("sql", args.getOrDefault("sql", ""));
                                    receipt.put("limit", args.getOrDefault("limit", 1000));
                                    // Analysis answers are feedback only, never recalled examples.
                                    receipt.put(
                                            "queryType",
                                            analysis != null ? "ANALYSIS" : "BUSINESS");
                                    // spec158 C: the calibers this query read, shown as a card.
                                    if (finished) {
                                        Map<String, Object> card =
                                                io.agentscope.dataagent.dataset.CaliberQueryGate
                                                        .card(
                                                                projects.publishedRoot(groupId),
                                                                args,
                                                                compactRows(result.payload()));
                                        if (card != null) {
                                            card.put("version", version);
                                            receipt.put("caliber", card);
                                        }
                                        // spec170: each query shown with this one has its own
                                        // rows, so a number can point at it.
                                        if (!companionReceipts.isEmpty())
                                            receipt.put("companions", companionReceipts);
                                        receipt.put("args", args);
                                    }
                                    if (reports != null)
                                        reports.describe(
                                                receipt,
                                                groupId,
                                                projects.publishedRoot(groupId),
                                                tool,
                                                args,
                                                compactRows(result.payload()));
                                    var executed = new SuccessfulQuery(receipt, payload);
                                    successfulQueries.put(cacheKey, executed);
                                    return queryResponse(
                                            executed, defaultPeriod, scopeNotes, grounding);
                                }
                                if (query)
                                    return error(
                                            payload
                                                    + stop(
                                                            failed(tool, arguments, payload),
                                                            false));
                                return McpSchema.CallToolResult.builder()
                                        .content(List.of(new McpSchema.TextContent(payload)))
                                        .isError(!result.ok())
                                        .build();
                            }
                        })
                .onErrorMap(
                        DatasetException.class,
                        e -> {
                            // Only refusals of the query itself; access is judged anew each time.
                            if (e.status() != 400 || !DATA_QUERIES.contains(tool)) return e;
                            // Counted apart: a refused query may stand later in the turn, once a
                            // result showed the name it uses.
                            String note =
                                    stop(
                                            failed("refused " + tool, arguments, e.getMessage()),
                                            false);
                            return note.isEmpty()
                                    ? e
                                    : new DatasetException(e.getMessage() + note, 400, e);
                        })
                .subscribeOn(Schedulers.boundedElastic());
    }

    /** One retry covers a passing fault; the same query is then no longer sent this turn. */
    private static final int MAX_SAME_FAILURES = 2;

    /** How often a query failed exactly as written, and what it last met. */
    private record Failure(int count, String text) {}

    /**
     * Failed and refused data queries of this turn by what the model wrote. It concerns that very query only:
     * any other query, and what a refusal says about this one, stay as they are (ADR0176).
     */
    private final Map<String, Failure> failures = new java.util.concurrent.ConcurrentHashMap<>();

    private int failed(String tool, Map<String, Object> arguments, String text) {
        return failures.merge(
                        failureKey(tool, arguments),
                        new Failure(1, text),
                        (old, now) -> new Failure(old.count() + 1, now.text()))
                .count();
    }

    private static String failureKey(String tool, Map<String, Object> arguments) {
        try {
            return tool
                    + ":"
                    + JSON.writeValueAsString(
                            new java.util.TreeMap<>(arguments == null ? Map.of() : arguments));
        } catch (JsonProcessingException e) {
            return tool + ":" + arguments;
        }
    }

    private static String stop(int count, boolean skipped) {
        if (count < MAX_SAME_FAILURES) return "";
        return "\n\n**重复查询（平台）：** 完全相同的查询本轮已经失败 "
                + count
                + " 次"
                + (skipped ? "，这次没有再执行" : "")
                + "。不要原样重试：按上面的原因改参数；改不了时，用已经查到的数据回答，并写明哪一部分没有查到。";
    }

    private static McpSchema.CallToolResult error(String text) {
        return McpSchema.CallToolResult.builder()
                .content(List.of(new McpSchema.TextContent(text)))
                .isError(true)
                .build();
    }

    private static McpSchema.CallToolResult queryResponse(
            SuccessfulQuery query,
            CaliberQueryGate.DefaultPeriod defaultPeriod,
            List<String> scopeNotes,
            io.agentscope.dataagent.dataset.Grounding grounding)
            throws JsonProcessingException {
        Map<String, Object> receipt = query.receipt();
        String payload = query.payload();
        if (grounding != null) {
            // spec170: how the user's words became this query, for the answer's sources.
            receipt = new LinkedHashMap<>(receipt);
            receipt.put("grounding", grounding);
        }
        if (scopeNotes != null && !scopeNotes.isEmpty())
            payload += "\n\n**取值说明（平台）：** " + String.join("", scopeNotes);
        if (defaultPeriod != null) {
            // The same rows can satisfy an implicit or explicit period within this turn.
            receipt = new LinkedHashMap<>(receipt);
            receipt.put("defaultPeriod", defaultPeriod);
            payload += "\n\n**默认查询时间（平台）：** " + defaultPeriod.notice();
        }
        return McpSchema.CallToolResult.builder()
                .content(
                        List.of(
                                new McpSchema.TextContent(
                                        "[WREN_QUERY_RECEIPT]"
                                                + JSON.writeValueAsString(receipt)
                                                + "\n"
                                                + payload)))
                .isError(false)
                .build();
    }

    private final Set<String> emptyQueries = new java.util.HashSet<>();

    /** Names earlier results of this turn showed; a drill-down picks one of them. */
    private final Set<String> shownNames = new java.util.LinkedHashSet<>();

    private static final int MAX_SHOWN_NAMES = 2000;

    /**
     * spec165: what the user's words are checked against. An analysis turn runs a confirmed
     * template whose text is not the user's question, so only the passed words are checked.
     */
    private io.agentscope.dataagent.dataset.RowQuery.Asked asked(
            boolean analysis, Map<String, Object> args) {
        var question = context.get(UserQuestion.class);
        String latest = latest(args, true);
        if (question == null || analysis)
            return new io.agentscope.dataagent.dataset.RowQuery.Asked(
                    null, List.of(), Set.of(), latest);
        synchronized (successfulQueries) {
            return new io.agentscope.dataagent.dataset.RowQuery.Asked(
                    question.text(), question.earlier(), Set.copyOf(shownNames), latest);
        }
    }

    /**
     * spec170: the newest period of a table with lookup, found by point queries from the day
     * before yesterday (or last month) backwards, stopping at the first with data; a large table
     * is never sorted by period. Null when the query does not need it or no probe found data.
     */
    private String latest(Map<String, Object> args, boolean unlessDated) {
        var probes =
                io.agentscope.dataagent.dataset.RowQuery.latestProbes(
                        projects.publishedRoot(groupId), args, unlessDated, LocalDate.now(clock));
        if (probes.isEmpty()) return null;
        String cube = String.valueOf(args.get("cube"));
        if (latestPeriods.containsKey(cube)) return latestPeriods.get(cube).orElse(null);
        String found = null;
        for (Map<String, Object> probe : probes) {
            var result = gateway.callAuthorized(groupId, "query_cube", probe, this::authorize);
            if (!result.ok()) break;
            try {
                var out = JSON.readTree(compactRows(result.payload()));
                if (out.path("rows").size() > 0) {
                    found = io.agentscope.dataagent.dataset.RowQuery.probedPeriod(probe);
                    break;
                }
            } catch (JsonProcessingException e) {
                break;
            }
        }
        latestPeriods.put(cube, java.util.Optional.ofNullable(found));
        return found;
    }

    /**
     * spec181: the newest period of the object statistics table the SQL reads, by point queries
     * on its query entry; null when it reads none, or no recent period has rows.
     */
    private String latestOfEntry(Object sql) {
        if (!(sql instanceof String text)) return null;
        java.nio.file.Path root = projects.publishedRoot(groupId);
        LocalDate today = LocalDate.now(clock);
        for (var probe :
                access.resolve(context, groupId).isCaliberMode()
                        ? io.agentscope.dataagent.dataset.DetailQueryGate.latestProbes(
                                root, text, today)
                        : ColumnValues.latestProbes(root, text, today)) {
            var result =
                    gateway.callAuthorized(
                            groupId, "run_sql", Map.of("sql", probe.sql()), this::authorize);
            if (!result.ok()) return null;
            if (!emptyRows(compactRows(result.payload()))) return probe.period();
        }
        return null;
    }

    /** Whether a query matched nothing: no row, or one row of nulls and zeros. */
    private static boolean nothingFound(String payload) {
        try {
            var rows = JSON.readTree(rowsOf(payload)).path("rows");
            if (!rows.isArray() || rows.size() > 1) return false;
            for (var row : rows)
                for (var value : row)
                    if (!value.isNull() && !(value.isNumber() && value.asDouble() == 0))
                        return false;
            return true;
        } catch (JsonProcessingException e) {
            return false;
        }
    }

    /** The result without the platform notes after it. */
    private static String rowsOf(String payload) {
        int notes = payload.indexOf("\n\n**");
        return notes < 0 ? payload : payload.substring(0, notes);
    }

    private static final String NO_ROWS = "{\"columns\":[],\"rows\":[],\"row_count\":0}";

    /**
     * Whether rows stand behind a result without values. An aggregate over nothing is one row of
     * nulls; the same conditions grouped by period return no group then. Only an ungrouped result
     * needs the check.
     */
    private boolean hasRows(Map<String, Object> args, String payload) {
        if (args.get("dimensions") instanceof List<?> dims && !dims.isEmpty()) return true;
        if (!(args.get("filters") instanceof List<?> filters)
                || filters.stream().noneMatch(f -> String.valueOf(f).startsWith("period:")))
            return true;
        try {
            var rows = JSON.readTree(compactRows(payload)).path("rows");
            if (rows.size() != 1) return true;
            for (var value : rows.get(0)) if (!value.isNull()) return true;
        } catch (JsonProcessingException e) {
            return true;
        }
        Map<String, Object> grouped = new LinkedHashMap<>(args);
        grouped.put("dimensions", List.of("period"));
        grouped.remove("order_by");
        var result = gateway.callAuthorized(groupId, "query_cube", grouped, this::authorize);
        return !result.ok() || !emptyRows(compactRows(result.payload()));
    }

    private final Map<String, java.util.Optional<String>> latestPeriods =
            new java.util.concurrent.ConcurrentHashMap<>();

    /** Runs a query shown with the main one; access is checked again before it. */
    private record CompanionResult(String text, Map<String, Object> receipt) {}

    private CompanionResult companion(CaliberQueryGate.Companion companion) {
        var result =
                gateway.callAuthorized(groupId, "query_cube", companion.args(), this::authorize);
        String body;
        Map<String, Object> receipt = new LinkedHashMap<>();
        receipt.put("label", companion.label());
        receipt.put("args", companion.args());
        if (!result.ok()) body = "查询失败，本项没有结果，回答时如实说明。";
        else {
            String rows = compactRows(result.payload());
            String refused =
                    CaliberQueryGate.checkResult(
                            projects.publishedRoot(groupId), companion.args(), rows);
            boolean none = emptyRows(rows) || refused != null && !hasRows(companion.args(), rows);
            body = none ? "这一期没有这一行数据。" : refused != null ? refused : rows;
            if (refused == null && !emptyRows(rows))
                try {
                    var parsed = JSON.readTree(rows);
                    receipt.put("columns", parsed.path("columns"));
                    receipt.put("rows", parsed.path("rows"));
                } catch (JsonProcessingException e) {
                    // Rows that are not JSON stay in the text only.
                }
        }
        return new CompanionResult("\n\n**" + companion.label() + "（平台同时查询）：**\n" + body, receipt);
    }

    private void remember(String payload) {
        try {
            for (var row : JSON.readTree(payload).path("rows"))
                for (var value : row)
                    if (value.isTextual() && shownNames.size() < MAX_SHOWN_NAMES)
                        shownNames.add(value.asText());
        } catch (JsonProcessingException e) {
            // A result that is not rows shows no names.
        }
    }

    private void clearEvidence() {
        synchronized (successfulQueries) {
            pendingCheck = null;
            maintenanceEvidence = null;
        }
    }

    private void recordGap(
            int version, Map<String, Object> args, CaliberQueryGate.RegistrationGap gap) {
        synchronized (successfulQueries) {
            if (gap.caliber() && explicitlyRequested(gap.value())) {
                maintenanceEvidence = "已核对发布版本。所选指标的口径清单未登记「" + gap.value() + "」。";
                evidenceVersion = version;
            } else if (!gap.caliber())
                pendingCheck = new QueryCheck(version, "query_cube", args, gap);
        }
    }

    private boolean explicitlyRequested(String value) {
        var question = context.get(UserQuestion.class);
        return question != null
                && question.text()
                        .toLowerCase(java.util.Locale.ROOT)
                        .contains(value.toLowerCase(java.util.Locale.ROOT));
    }

    String maintenanceEvidence(String selectedGroup) {
        synchronized (successfulQueries) {
            if (!groupId.equals(selectedGroup) || maintenanceEvidence == null || closed)
                return null;
            return access.resolve(context, groupId).getMdlVersion() == evidenceVersion
                    ? maintenanceEvidence
                    : null;
        }
    }

    String checkDimension(String dimension)
            throws com.fasterxml.jackson.core.JsonProcessingException {
        synchronized (successfulQueries) {
            authorize();
            if (context.get(AnalysisTurn.class) != null || pendingCheck == null || dimensionChecked)
                return "当前没有可核查的空结果或未登记取值，或本轮已经完成核查。请按现有证据说明限制。";
            if (dimension == null || !dimension.matches("[\\p{L}_][\\p{L}\\p{N}_]{0,127}"))
                return "请指定原查询中需要核查的一个范围维度。";
            var check = pendingCheck;
            if (access.resolve(context, groupId).getMdlVersion() != check.version())
                return "知识库已经发布新版本，请重新提出查询。";
            if (check.gap() != null && !check.gap().dimension().equals(dimension))
                return "请核查被校验拦截的那个范围维度。";

            boolean cube = check.tool().equals("query_cube");
            var root = projects.publishedRoot(groupId);
            var scope =
                    cube
                            ? CaliberQueryGate.scopeDimension(
                                    root, check.args().get("cube"), dimension)
                            : null;
            if (cube && scope == null) return "该维度不支持在原范围内核查。";
            var probe =
                    cube
                            ? QueryDimensionProbe.cube(check.args(), dimension)
                            : QueryDimensionProbe.sql(check.args(), dimension);
            if (probe == null) return "原查询无法安全保留其余条件进行核查。请说明当前查无记录。";
            if (cube) {
                String refusal = CaliberQueryGate.check(root, probe.args());
                if (refusal != null) return "核查仍需满足原口径的筛选要求。";
            } else {
                String sql = (String) probe.args().get("sql");
                OfficialWrenToolkit.requireReadOnly(sql);
                if ((access.resolve(context, groupId).isCaliberMode()
                                && io.agentscope.dataagent.dataset.DetailQueryGate.check(root, sql)
                                        != null)
                        || CaliberQueryGate.checkSql(root, sql) != null) return "这个知识库需用口径指标核查。";
                validateQueryBoundary("run_sql", sql);
            }
            dimensionChecked = true;
            var result =
                    gateway.callAuthorized(
                            groupId,
                            check.tool(),
                            probe.args(),
                            () -> {
                                authorize();
                                if (access.resolve(context, groupId).getMdlVersion()
                                        != check.version())
                                    throw new DatasetException("知识库已发布新版本，本次核查已停止", 409);
                            });
            if (!result.ok()) return "范围取值核查未成功，当前无法判断空结果的原因。";
            return observedValues(
                    check,
                    dimension,
                    probe.requestedValue(),
                    cube ? dimension : "probe_value",
                    result.payload());
        }
    }

    private String observedValues(
            QueryCheck check,
            String dimension,
            String requested,
            String resultColumn,
            String payload)
            throws com.fasterxml.jackson.core.JsonProcessingException {
        var root = JSON.readTree(compactRows(payload));
        if (root == null || !root.path("rows").isArray()) return "核查结果无法确认实际取值。";
        var rows = root.path("rows");
        int index = -1;
        var columns = root.path("columns");
        for (int i = 0; i < columns.size(); i++) {
            var col = columns.get(i);
            if (resultColumn.equalsIgnoreCase(
                    col.isTextual() ? col.asText() : col.path("name").asText())) index = i;
        }
        if (index < 0) return "核查结果没有返回所查的维度。";
        var values = new java.util.LinkedHashSet<String>();
        boolean complete =
                rows.size() <= QueryDimensionProbe.LIMIT && !root.path("truncated").asBoolean();
        for (int i = 0; i < Math.min(rows.size(), QueryDimensionProbe.LIMIT); i++) {
            var row = rows.get(i);
            var value = row.get(index);
            if (value != null && (value.isTextual() || value.isNumber()))
                values.add(value.asText());
        }
        boolean matched = values.contains(requested);
        boolean gapConfirmed =
                matched
                        && check.gap() != null
                        && requested.equals(check.gap().value())
                        && explicitlyRequested(requested);
        if (gapConfirmed) {
            var gap = check.gap();
            maintenanceEvidence =
                    "已在保留原账期和其他条件的查询中查到「" + gap.value() + "」，当前发布口径的「" + gap.label() + "」可选值尚未登记它。";
            evidenceVersion = check.version();
        }
        return JSON.writeValueAsString(
                Map.of(
                        "dimension",
                        dimension,
                        "requested_value",
                        requested,
                        "observed_values",
                        values,
                        "coverage_complete",
                        complete,
                        "requested_value_observed",
                        matched,
                        "configuration_gap_confirmed",
                        gapConfirmed,
                        "message",
                        "结果仅反映原查询其他条件下的范围取值。只在取值明确等价时可以用实际取值重查。汇总行不能代替用户要求的明细。"));
    }

    private static boolean emptyRows(String payload) {
        if (payload == null) return false;
        try {
            var root = JSON.readTree(payload);
            return root != null
                    && root.path("rows").isArray()
                    && root.path("rows").isEmpty()
                    && root.path("row_count").asInt(0) == 0
                    && !root.path("truncated").asBoolean();
        } catch (com.fasterxml.jackson.core.JsonProcessingException ignored) {
            return false;
        }
    }

    /**
     * Large analysis results stay out of the conversation: scripts read the whole data file, and
     * the model only needs the shape of the result. Small ones arrive whole.
     */
    static String summarizeForAnalysis(String payload) {
        try {
            com.fasterxml.jackson.databind.JsonNode root = JSON.readTree(payload);
            com.fasterxml.jackson.databind.JsonNode rows = root.path("rows");
            if (!root.isObject() || !rows.isArray() || rows.size() <= ANALYSIS_INLINE_ROWS)
                return payload;
            com.fasterxml.jackson.databind.node.ArrayNode sample = JSON.createArrayNode();
            for (int i = 0; i < ANALYSIS_SAMPLE_ROWS; i++) sample.add(rows.get(i));
            com.fasterxml.jackson.databind.node.ObjectNode summary =
                    ((com.fasterxml.jackson.databind.node.ObjectNode) root).deepCopy();
            summary.set("rows", sample);
            summary.put("row_count", rows.size());
            summary.put(
                    "note",
                    "结果共 "
                            + rows.size()
                            + " 行，这里只显示前 "
                            + ANALYSIS_SAMPLE_ROWS
                            + " 行，完整数据在下方数据文件中，由脚本读取计算。");
            return JSON.writeValueAsString(summary);
        } catch (Exception e) {
            return payload;
        }
    }

    /**
     * Sums every all-numeric column of a complete multi-row result, so an answer quoting a total
     * copies it instead of adding rows in prose (2026-11-02/03 logs: 98,806 written as 93,806, and
     * 98,819 as 98,941, despite the prompt forbidding hand totals). Truncated, single-row and
     * non-tabular results get nothing. Columns the SQL computes as distinct counts, averages,
     * extremes or ratios are left out (2026-11-03: daily distinct visitors were totalled as 2673).
     */
    static String columnTotals(String payload) {
        return columnTotals(payload, null);
    }

    static String columnTotals(String payload, String sql) {
        java.util.Set<String> skipped = nonAdditiveColumns(sql);
        try {
            com.fasterxml.jackson.databind.JsonNode root = JSON.readTree(payload);
            com.fasterxml.jackson.databind.JsonNode rows = root.path("rows");
            com.fasterxml.jackson.databind.JsonNode columns = root.path("columns");
            if (!root.isObject()
                    || root.path("truncated").asBoolean(false)
                    || !rows.isArray()
                    || rows.size() < 2
                    || !columns.isArray()) return "";
            List<String> totals = new java.util.ArrayList<>();
            for (int i = 0; i < columns.size(); i++) {
                if (skipped.contains(columns.get(i).asText().toLowerCase(java.util.Locale.ROOT)))
                    continue;
                java.math.BigDecimal sum = java.math.BigDecimal.ZERO;
                boolean numeric = true;
                int values = 0;
                for (com.fasterxml.jackson.databind.JsonNode row : rows) {
                    com.fasterxml.jackson.databind.JsonNode cell = row.path(i);
                    if (cell.isNull() || cell.isMissingNode()) continue;
                    if (!cell.isNumber()) {
                        numeric = false;
                        break;
                    }
                    sum = sum.add(cell.decimalValue());
                    values++;
                }
                if (numeric && values > 0)
                    totals.add(
                            columns.get(i).asText()
                                    + "="
                                    + sum.stripTrailingZeros().toPlainString());
            }
            if (totals.isEmpty()) return "";
            return "\n**返回行逐列合计（平台按本次返回的 "
                    + rows.size()
                    + " 行计算）：** "
                    + String.join("，", totals)
                    + "\n只有计数、金额等可相加的列才能引用此合计；去重数、比率、平均值、编号、年份等列相加没有意义。"
                    + "答案中的合计只能引用这里或聚合 SQL 返回的数值，不要自己相加。\n";
        } catch (Exception e) {
            return "";
        }
    }

    private static final java.util.regex.Pattern NON_ADDITIVE =
            java.util.regex.Pattern.compile(
                    "(?is).*(count\\s*\\(\\s*distinct\\b|\\b(avg|min|max|stddev\\w*|variance)\\s*\\(|/).*");
    private static final java.util.regex.Pattern ALIAS =
            java.util.regex.Pattern.compile(
                    "(?is)^(.*?)\\s+(?:as\\s+)?[`\"]?([\\p{L}\\p{N}_]+)[`\"]?\\s*$");

    /**
     * Lower-cased output names of the outermost SELECT whose expression is a distinct count, an
     * average, an extreme or a ratio, which do not add up across rows. Unparseable SQL yields none.
     */
    static java.util.Set<String> nonAdditiveColumns(String sql) {
        java.util.Set<String> out = new java.util.HashSet<>();
        if (sql == null || sql.isBlank()) return out;
        String text = sql.replaceAll("(?s)/\\*.*?\\*/|--[^\\r\\n]*", " ");
        String lower = text.toLowerCase(java.util.Locale.ROOT);
        int depth = 0, select = -1, from = -1;
        boolean quoted = false;
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            if (c == '\'') quoted = !quoted;
            if (quoted) continue;
            if (c == '(') depth++;
            else if (c == ')') depth--;
            else if (depth == 0 && word(lower, i, "select")) {
                select = i + 6;
                from = -1;
            } else if (depth == 0 && select >= 0 && from < 0 && word(lower, i, "from")) from = i;
        }
        if (select < 0 || from < 0) return out;
        String list = text.substring(select, from);
        depth = 0;
        int start = 0;
        quoted = false;
        for (int i = 0; i <= list.length(); i++) {
            char c = i < list.length() ? list.charAt(i) : ',';
            if (c == '\'') quoted = !quoted;
            if (quoted) continue;
            if (c == '(') depth++;
            else if (c == ')') depth--;
            else if (c == ',' && depth == 0) {
                java.util.regex.Matcher item = ALIAS.matcher(list.substring(start, i).strip());
                if (item.matches() && NON_ADDITIVE.matcher(item.group(1)).matches())
                    out.add(item.group(2).toLowerCase(java.util.Locale.ROOT));
                start = i + 1;
            }
        }
        return out;
    }

    private static boolean word(String text, int at, String word) {
        if (!text.startsWith(word, at)) return false;
        boolean before = at == 0 || !Character.isLetterOrDigit(text.charAt(at - 1));
        int end = at + word.length();
        boolean after = end >= text.length() || !Character.isLetterOrDigit(text.charAt(end));
        return before && after;
    }

    private static boolean truncated(String payload) {
        try {
            return JSON.readTree(payload).path("truncated").asBoolean(false);
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Rewrites a query result's object rows as arrays in column order, without indentation. The
     * values and row count are unchanged; only repeated keys and whitespace go, which were most of
     * what the model read. Anything that is not a plain {@code {columns, rows}} object is kept.
     */
    static String compactRows(String payload) {
        if (payload == null || !payload.stripLeading().startsWith("{")) return payload;
        try {
            com.fasterxml.jackson.databind.JsonNode root =
                    JSON.reader()
                            .with(
                                    com.fasterxml.jackson.databind.DeserializationFeature
                                            .FAIL_ON_TRAILING_TOKENS)
                            .readTree(payload);
            com.fasterxml.jackson.databind.JsonNode rows = root.path("rows");
            if (!root.isObject() || !rows.isArray() || rows.isEmpty()) return payload;
            List<String> columns = new java.util.ArrayList<>();
            for (com.fasterxml.jackson.databind.JsonNode column : root.path("columns"))
                columns.add(column.isTextual() ? column.asText() : column.path("name").asText());
            if (columns.isEmpty()) rows.get(0).fieldNames().forEachRemaining(columns::add);
            com.fasterxml.jackson.databind.node.ArrayNode arrays = JSON.createArrayNode();
            for (com.fasterxml.jackson.databind.JsonNode row : rows) {
                if (!row.isObject()) return payload;
                com.fasterxml.jackson.databind.node.ArrayNode values = arrays.addArray();
                for (String column : columns) values.add(row.get(column));
            }
            com.fasterxml.jackson.databind.node.ObjectNode compact =
                    ((com.fasterxml.jackson.databind.node.ObjectNode) root).deepCopy();
            compact.set("columns", JSON.valueToTree(columns));
            compact.set("rows", arrays);
            return JSON.writeValueAsString(compact);
        } catch (Exception e) {
            // A result followed by a free-text note is not plain JSON; keep it as returned.
            return payload;
        }
    }

    private void validateQueryBoundary(String tool, String sql) {
        if (windowPolicy != null) windowPolicy.requireAllowed(context, groupId, sql, tool);
    }

    @Override
    public void close() {
        closed = true;
        initialized = false;
        cachedTools.clear();
        // The shared engine lifecycle belongs to WrenInstanceRegistry, not this invocation.
    }
}
