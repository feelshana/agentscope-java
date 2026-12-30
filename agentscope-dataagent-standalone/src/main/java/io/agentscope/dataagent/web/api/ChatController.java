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
package io.agentscope.dataagent.web.api;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.AgentResultEvent;
import io.agentscope.core.event.ConfirmResult;
import io.agentscope.core.event.ExceedMaxItersEvent;
import io.agentscope.core.event.ModelCallStartEvent;
import io.agentscope.core.event.RequireUserConfirmEvent;
import io.agentscope.core.event.TextBlockDeltaEvent;
import io.agentscope.core.event.ToolCallDeltaEvent;
import io.agentscope.core.event.ToolCallStartEvent;
import io.agentscope.core.message.GenerateReason;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.ToolCallState;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.model.Model;
import io.agentscope.core.state.AgentState;
import io.agentscope.dataagent.dataset.DashboardTurn;
import io.agentscope.dataagent.dataset.DatasetGroupService;
import io.agentscope.dataagent.dataset.DatasetScope;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardService;
import io.agentscope.dataagent.dataset.dataease.DataEaseOutlineProgress;
import io.agentscope.dataagent.runtime.DataAgentBootstrap;
import io.agentscope.dataagent.runtime.gateway.HarnessGateway;
import io.agentscope.dataagent.runtime.session.ConversationScopeRegistry;
import io.agentscope.dataagent.runtime.session.SessionAgentManager;
import io.agentscope.dataagent.runtime.session.SessionEntry;
import io.agentscope.dataagent.runtime.session.WrenQueryToolRegistrar;
import io.agentscope.dataagent.tools.data.ModelingToolkitRegistrar;
import io.agentscope.dataagent.tools.data.WebSearchTool;
import io.agentscope.dataagent.web.audit.ActivityEvent;
import io.agentscope.dataagent.web.audit.AgentActivityStore;
import io.agentscope.dataagent.web.catalog.AgentCatalogService;
import io.agentscope.dataagent.web.catalog.AgentDefinition;
import io.agentscope.dataagent.web.chat.ChatCapacity;
import io.agentscope.dataagent.web.identity.IdentityLinkStore;
import io.agentscope.dataagent.web.middleware.ModelingHitlMiddleware;
import io.agentscope.dataagent.web.share.AgentAccessGuard;
import io.agentscope.dataagent.web.share.AgentAclService.Tier;
import io.agentscope.dataagent.web.toolbus.ToolEventBus;
import io.agentscope.dataagent.web.usage.UsageStore;
import io.agentscope.harness.agent.HarnessAgent;
import io.agentscope.harness.agent.gateway.MsgContext;
import io.agentscope.harness.agent.gateway.channel.InboundMessage;
import io.agentscope.harness.agent.gateway.channel.Peer;
import io.agentscope.harness.agent.gateway.channel.chatui.ChatUiChannel;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;

/**
 * Chat endpoints, scoped to a specific agent.
 *
 * <ul>
 *   <li>{@code POST /api/agents/{agentId}/chat/stream} — SSE stream of {@code token | tool_call |
 *       tool_result | done | error} events.
 *   <li>{@code POST /api/agents/{agentId}/chat/send} — synchronous reply (no streaming).
 * </ul>
 *
 * <p>Each user gets an isolated session per {@code (userId, agentId)} pair (the agent id is part of
 * the {@link MsgContext#canonicalKey()}). Slash commands {@code /new}, {@code /reset},
 * {@code /identity}, and {@code /dock_<channel> <id>} are intercepted before the agent is invoked.
 */
@RestController
@RequestMapping("/api/agents/{agentId}/chat")
public class ChatController {

    private static final Logger log = LoggerFactory.getLogger(ChatController.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final String NO_MODEL_MESSAGE =
            "未配置模型 API key：请设置环境变量 DASHSCOPE_API_KEY（或 DATAAGENT_OPENAI_API_KEY /"
                    + " dataagent.openai.api-key）后重启应用，再发起问数";

    private final ChatUiChannel chatUiChannel;
    private final HarnessGateway gateway;
    private final SessionAgentManager sessionAgentManager;
    private final AgentCatalogService catalogService;
    private final IdentityLinkStore identityLinks;
    private final UsageStore usageStore;
    private final ToolEventBus toolEventBus;
    private final AgentAccessGuard guard;
    private final AgentActivityStore activity;
    private final ObjectProvider<Model> modelProvider;
    private final ConversationScopeRegistry conversationScopes;
    private final DatasetGroupService datasetGroupService;
    private final io.agentscope.dataagent.web.chat.ChatTurnPreparation turnPreparation;

    @org.springframework.beans.factory.annotation.Autowired
    void configureDashboards(io.agentscope.dataagent.dataset.DashboardService dashboards) {
        turnPreparation.setDashboards(dashboards);
    }

    private io.agentscope.dataagent.dataset.KnowledgeBaseOperations knowledgeBaseOperations;

    private ChatCapacity chatCapacity;
    private io.agentscope.dataagent.dataset.ModelingActivity modelingActivity;
    private io.agentscope.dataagent.dataset.FieldScreeningService fieldScreening;
    private io.agentscope.dataagent.web.onboarding.OnboardingService onboarding;

    /**
     * AgentStateStore keys for which we have already recorded a RUN_SESSION event. Each (userId, agentId)
     * pair gets one entry per process lifetime so the activity log shows one row per session, not
     * one per turn.
     */
    private final Set<String> startedSessions = ConcurrentHashMap.newKeySet();

    private final Set<String> consumedConfirmations = ConcurrentHashMap.newKeySet();

    public ChatController(
            ChatUiChannel chatUiChannel,
            DataAgentBootstrap builderBootstrap,
            AgentCatalogService catalogService,
            IdentityLinkStore identityLinks,
            UsageStore usageStore,
            ToolEventBus toolEventBus,
            AgentAccessGuard guard,
            AgentActivityStore activity,
            ObjectProvider<Model> modelProvider,
            ConversationScopeRegistry conversationScopes,
            DatasetGroupService datasetGroupService) {
        this.chatUiChannel = chatUiChannel;
        this.gateway = builderBootstrap.gateway();
        this.sessionAgentManager = gateway.sessionAgentManager();
        this.catalogService = catalogService;
        this.identityLinks = identityLinks;
        this.usageStore = usageStore;
        this.toolEventBus = toolEventBus;
        this.guard = guard;
        this.activity = activity;
        this.modelProvider = modelProvider;
        this.conversationScopes = conversationScopes;
        this.gateway.setConversationScopes(conversationScopes);
        this.datasetGroupService = datasetGroupService;
        this.turnPreparation =
                new io.agentscope.dataagent.web.chat.ChatTurnPreparation(
                        conversationScopes, datasetGroupService, catalogService);
        this.chatCapacity = new ChatCapacity();
    }

    /**
     * Request body for both endpoints.
     *
     * <p>{@code sessionKey} is the caller-supplied conversation id used to address one of multiple
     * ChatGPT-style sessions for the same (userId, agentId) pair. {@code null}/blank requests collapse
     * to the legacy single-session behaviour by deferring to the gateway's deterministic key.
     */
    public record ChatRequest(
            String message,
            String sessionKey,
            java.util.List<String> groupIds,
            Boolean allGroups,
            String purpose,
            String analysis,
            Map<String, Object> analysisParams,
            Boolean webSearch,
            String modelingQuestionId,
            DashboardScope dashboardScope) {

        /** DataEase dashboards: the one chart or dataset this turn may change; null for the page. */
        public record DashboardScope(String chartId, String datasetId) {}

        public ChatRequest(
                String message,
                String sessionKey,
                List<String> groupIds,
                Boolean allGroups,
                String purpose,
                String analysis,
                Map<String, Object> analysisParams,
                Boolean webSearch,
                String modelingQuestionId) {
            this(
                    message,
                    sessionKey,
                    groupIds,
                    allGroups,
                    purpose,
                    analysis,
                    analysisParams,
                    webSearch,
                    modelingQuestionId,
                    null);
        }

        public ChatRequest(
                String message,
                String sessionKey,
                List<String> groupIds,
                Boolean allGroups,
                String purpose,
                String analysis,
                Map<String, Object> analysisParams,
                Boolean webSearch) {
            this(
                    message,
                    sessionKey,
                    groupIds,
                    allGroups,
                    purpose,
                    analysis,
                    analysisParams,
                    webSearch,
                    null);
        }

        public ChatRequest(
                String message,
                String sessionKey,
                List<String> groupIds,
                Boolean allGroups,
                String purpose,
                String analysis,
                Map<String, Object> analysisParams) {
            this(message, sessionKey, groupIds, allGroups, purpose, analysis, analysisParams, null);
        }

        public ChatRequest(String message, String sessionKey, java.util.List<String> groupIds) {
            this(message, sessionKey, groupIds, false, null);
        }

        public ChatRequest(
                String message,
                String sessionKey,
                java.util.List<String> groupIds,
                Boolean allGroups) {
            this(message, sessionKey, groupIds, allGroups, null);
        }

        public ChatRequest(
                String message,
                String sessionKey,
                java.util.List<String> groupIds,
                Boolean allGroups,
                String purpose) {
            this(message, sessionKey, groupIds, allGroups, purpose, null, null);
        }
    }

    /**
     * spec102: the analysis choice of a query request. An unknown method is ignored (ordinary
     * query); confirmed parameters are kept as JSON for the prompt.
     */
    static io.agentscope.dataagent.tools.data.AnalysisTurn analysisTurn(ChatRequest req) {
        String method = io.agentscope.dataagent.tools.data.AnalysisSkills.normalize(req.analysis());
        if (method == null) return null;
        String params = null;
        if (req.analysisParams() != null && !req.analysisParams().isEmpty()) {
            try {
                params =
                        new com.fasterxml.jackson.databind.ObjectMapper()
                                .writeValueAsString(req.analysisParams());
            } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
                params = null;
            }
            if (params != null && params.length() > 4000)
                throw new IllegalArgumentException("分析参数过长");
        }
        return new io.agentscope.dataagent.tools.data.AnalysisTurn(method, params);
    }

    /** What a DataEase dashboard request may change; null for every other assistant. */
    static io.agentscope.dataagent.dataset.dataease.DataEaseTurn dashboardTurn(
            String agentId, String conversation, ChatRequest req) {
        if (!io.agentscope.dataagent.dataset.dataease.DataEaseDashboardService.AGENT_ID.equals(
                agentId)) return null;
        var scope = req.dashboardScope();
        return new io.agentscope.dataagent.dataset.dataease.DataEaseTurn(
                conversation,
                scope == null ? null : scope.chartId(),
                scope == null ? null : scope.datasetId(),
                req.message());
    }

    static final String CALIBER_ATTRIBUTION_REFUSAL =
            "口径问数知识库不使用“指标归因”：请直接提问，例如“按一级渠道看两天的变化”，再对变化大的渠道问“下面按二级渠道看”。";

    /**
     * 2026-12-12 (user decision): caliber tables hold finished statistics, so the row-level
     * attribution skill does not apply; attribution there is asked level by level instead.
     */
    static void rejectCaliberAttribution(
            ChatRequest req,
            io.agentscope.dataagent.tools.data.AnalysisTurn analysis,
            java.util.function.Predicate<String> caliberGroup) {
        if (analysis == null || !"attribution".equals(analysis.method()) || req.groupIds() == null)
            return;
        for (String groupId : req.groupIds())
            if (groupId != null && caliberGroup.test(groupId))
                throw new IllegalArgumentException(CALIBER_ATTRIBUTION_REFUSAL);
    }

    /**
     * spec104: a query with a knowledge base completes "问第一个问题", a confirmed analysis
     * "继续分析". Recorded off the event loop; a failure never affects the chat.
     */
    private void recordOnboarding(
            String userId,
            ChatRequest req,
            io.agentscope.dataagent.tools.data.AnalysisTurn analysis) {
        List<String> milestones = onboardingMilestones(req, analysis);
        if (onboarding == null || milestones.isEmpty()) return;
        Mono.fromRunnable(() -> milestones.forEach(m -> onboarding.record(userId, m)))
                .subscribeOn(reactor.core.scheduler.Schedulers.boundedElastic())
                .doOnError(e -> log.warn("Onboarding milestone not recorded: {}", e.toString()))
                .onErrorResume(e -> Mono.empty())
                .subscribe();
    }

    /** spec104: only a query with a knowledge base counts; analysis only once confirmed. */
    static List<String> onboardingMilestones(
            ChatRequest req, io.agentscope.dataagent.tools.data.AnalysisTurn analysis) {
        boolean scoped =
                Boolean.TRUE.equals(req.allGroups())
                        || (req.groupIds() != null && !req.groupIds().isEmpty());
        if (!scoped) return List.of();
        if (analysis != null && analysis.confirmed())
            return List.of(
                    io.agentscope.dataagent.web.onboarding.OnboardingService.ASK,
                    io.agentscope.dataagent.web.onboarding.OnboardingService.ANALYZE);
        return List.of(io.agentscope.dataagent.web.onboarding.OnboardingService.ASK);
    }

    /** Request body used to resume one native AgentScope modeling confirmation. */
    public record ModelingConfirmRequest(
            String sessionKey,
            java.util.List<String> groupIds,
            String replyId,
            String toolCallId,
            String toolName,
            Boolean confirmed,
            Map<String, Object> toolInput,
            String feedback,
            Boolean confirmBatch) {
        public ModelingConfirmRequest(
                String sessionKey,
                java.util.List<String> groupIds,
                String replyId,
                String toolCallId,
                String toolName,
                Boolean confirmed,
                Map<String, Object> toolInput,
                String feedback) {
            this(
                    sessionKey,
                    groupIds,
                    replyId,
                    toolCallId,
                    toolName,
                    confirmed,
                    toolInput,
                    feedback,
                    false);
        }

        public ModelingConfirmRequest(
                String sessionKey,
                java.util.List<String> groupIds,
                String replyId,
                String toolCallId,
                String toolName,
                Boolean confirmed,
                Map<String, Object> toolInput) {
            this(sessionKey, groupIds, replyId, toolCallId, toolName, confirmed, toolInput, null);
        }
    }

    /** Response for the synchronous endpoint. */
    public record ChatResponse(String reply, String sessionKey) {}

    /**
     * Response for {@link #currentSession}. {@code exists} is {@code true} when a session entry has
     * already been created (i.e. the user has sent at least one message); the frontend uses this to
     * decide whether to fetch turns on mount.
     */
    public record CurrentSessionResponse(
            String sessionKey,
            boolean exists,
            String pendingReplyId,
            List<Map<String, Object>> pendingToolCalls,
            List<String> groupIds,
            boolean allGroups) {}

    /**
     * SSE streaming endpoint. Emits, in order:
     *
     * <ul>
     *   <li>{@code tool_call} — for each tool the agent invokes (real time, via {@link
     *       ToolEventBus})
     *   <li>{@code tool_result} — when the tool finishes executing
     *   <li>{@code token} — text deltas streamed incrementally from the model (one chunk per
     *       {@link TextBlockDeltaEvent})
     *   <li>{@code done} — end of run, carrying the resolved {@code sessionKey}
     *   <li>{@code error} — terminates the run on failure
     * </ul>
     *
     * <p>The frontend consumes these via {@code chat.ts}, parsing the {@code data:} payload as JSON
     * with shape {@code { type, data?, toolName?, toolInput?, toolResult?, toolState?, error?, sessionKey? }}.
     */
    @PostMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<String>> stream(
            @PathVariable String agentId, @RequestBody ChatRequest req, Authentication auth) {
        String conversation = normalizedConversationId(req.sessionKey());
        if (conversation == null) conversation = UUID.randomUUID().toString();
        ChatRequest normalized =
                new ChatRequest(
                        req.message(),
                        conversation,
                        req.groupIds(),
                        req.allGroups(),
                        req.purpose(),
                        req.analysis(),
                        req.analysisParams(),
                        req.webSearch(),
                        req.modelingQuestionId());
        Flux<ServerSentEvent<String>> execution =
                ModelingToolkitRegistrar.MODELING_AGENT_ID.equals(agentId)
                        ? Flux.defer(() -> streamAdmitted(agentId, normalized, auth))
                        : chatCapacity.execute(
                                (String) auth.getPrincipal(),
                                agentId + ":" + conversation,
                                () -> streamAdmitted(agentId, normalized, auth),
                                state ->
                                        sse(
                                                "capacity",
                                                Map.of(
                                                        "type",
                                                        "capacity",
                                                        "state",
                                                        state,
                                                        "message",
                                                        state.equals("queued")
                                                                ? "排队中，正在等待执行名额…"
                                                                : "正在处理你的问题…")));
        final String purposeConversation = conversation;
        return Flux.defer(
                        () -> {
                            guard.require((String) auth.getPrincipal(), agentId, Tier.RUN);
                            if (ModelingToolkitRegistrar.MODELING_AGENT_ID.equals(agentId)) {
                                String purpose =
                                        io.agentscope.dataagent.dataset.ModelingTurnPurpose
                                                .normalize(req.purpose());
                                // spec093: automatic modeling waits for field screening.
                                if (io.agentscope.dataagent.dataset.ModelingTurnPurpose.AUTO.equals(
                                                purpose)
                                        && fieldScreening != null
                                        && req.groupIds() != null)
                                    req.groupIds().forEach(fieldScreening::requireConfirmed);
                                return trackModeling(req.groupIds(), execution);
                            }
                            // spec102: every query request replaces the analysis choice, so it
                            // never carries over into the next turn.
                            var analysis = analysisTurn(req);
                            String caller = (String) auth.getPrincipal();
                            rejectCaliberAttribution(
                                    req,
                                    analysis,
                                    groupId ->
                                            datasetGroupService != null
                                                    && datasetGroupService
                                                            .queryGroup(caller, groupId)
                                                            .isCaliberMode());
                            conversationScopes.putAnalysis(
                                    (String) auth.getPrincipal(), purposeConversation, analysis);
                            conversationScopes.putDashboardTurn(
                                    (String) auth.getPrincipal(),
                                    purposeConversation,
                                    dashboardTurn(agentId, purposeConversation, req));
                            recordOnboarding((String) auth.getPrincipal(), req, analysis);
                            return execution;
                        })
                .onErrorResume(
                        error ->
                                Flux.just(
                                        sse(
                                                "error",
                                                Map.of(
                                                        "type",
                                                        "error",
                                                        "error",
                                                        error.getMessage() == null
                                                                ? "问答失败，请稍后重试"
                                                                : error.getMessage()))))
                .subscribeOn(reactor.core.scheduler.Schedulers.boundedElastic());
    }

    private Flux<ServerSentEvent<String>> streamAdmitted(
            String agentId, ChatRequest req, Authentication auth) {
        String userId = (String) auth.getPrincipal();
        var modelingTurn =
                ModelingToolkitRegistrar.MODELING_AGENT_ID.equals(agentId)
                        ? io.agentscope.dataagent.dataset.ModelingTurnPurpose.request(
                                req.purpose(), req.modelingQuestionId())
                        : null;
        AgentDefinition def = guard.require(userId, agentId, Tier.RUN);
        if (modelProvider.getIfAvailable() == null) {
            return Flux.just(sse("error", Map.of("type", "error", "error", NO_MODEL_MESSAGE)));
        }
        // If the caller did not pin a conversation, mint one server-side so the gateKey stays
        // stable across turns and the FE can persist the URL session.
        String conversationId = normalizedConversationId(req.sessionKey());
        if (conversationId == null) {
            conversationId = UUID.randomUUID().toString();
        }
        final String resolvedConversationId = conversationId;
        recordRunSession(def, agentId, userId, resolvedConversationId);

        // Slash commands short-circuit the agent and produce a synthetic single-token reply.
        CommandResult cmd =
                handleSlashCommand(userId, agentId, req.message(), resolvedConversationId);
        if (cmd != null) {
            Map<String, Object> doneFrame = new LinkedHashMap<>();
            doneFrame.put("type", "done");
            // /new mints a new conversation; everything else keeps the caller's current one.
            doneFrame.put(
                    "sessionKey",
                    cmd.newSessionKey != null ? cmd.newSessionKey : resolvedConversationId);
            return Flux.just(
                    sse("token", Map.of("type", "token", "data", cmd.message)),
                    sse("done", doneFrame));
        }

        DataEaseOutlineProgress outlineProgress = outlineProgress(agentId);
        // A server-generated request ID isolates concurrent streams, including the first turn.
        String requestId = UUID.randomUUID().toString();
        Sinks.One<Boolean> done = Sinks.one();
        Flux<ServerSentEvent<String>> toolEvents =
                toolEventBus
                        .subscribeRequest(requestId)
                        .takeUntilOther(
                                done.asMono().timeout(Duration.ofMinutes(10)).onErrorReturn(false))
                        .map(this::toToolFrame)
                        .onErrorResume(ex -> Flux.empty());

        Map<String, Object> doneFrame = new LinkedHashMap<>();
        doneFrame.put("type", "done");
        // Always echo the conversationId, NOT the storage key — otherwise the FE would persist
        // the storage key and use it as the next turn's conversationId, splintering the session.
        doneFrame.put("sessionKey", resolvedConversationId);
        doneFrame.put("requestId", requestId);

        AtomicLong lastTokenAt = new AtomicLong();
        boolean query = WrenQueryToolRegistrar.QUERY_AGENT_ID.equals(agentId);
        AtomicInteger iterationLimit = new AtomicInteger();
        Sinks.One<ServerSentEvent<String>> scopeFrame = Sinks.one();
        Flux<ServerSentEvent<String>> agentEvents =
                executeChatStream(
                                userId,
                                agentId,
                                req.message(),
                                resolvedConversationId,
                                req.groupIds(),
                                Boolean.TRUE.equals(req.allGroups()),
                                requestId,
                                selection -> {
                                    doneFrame.put("groupIds", selection.groupIds());
                                    doneFrame.put("allGroups", selection.allGroups());
                                    doneFrame.put("knowledgeScope", selection);
                                    scopeFrame.tryEmitValue(
                                            sse(
                                                    "scope",
                                                    Map.of(
                                                            "type",
                                                            "scope",
                                                            "knowledgeScope",
                                                            selection)));
                                })
                        .contextWrite(
                                ctx ->
                                        modelingTurn == null
                                                ? ctx.put(
                                                        WebSearchTool.ALLOWED_CONTEXT_KEY,
                                                        allowsWebSearch(agentId, req))
                                                : ctx.put(
                                                        io.agentscope.dataagent.dataset
                                                                .ModelingTurnPurpose.class,
                                                        modelingTurn))
                        .doFinally(signal -> scopeFrame.tryEmitEmpty())
                        .doOnNext(
                                event -> {
                                    if (query && event instanceof ExceedMaxItersEvent exceeded) {
                                        iterationLimit.set(exceeded.getMaxIters());
                                    }
                                    if (event instanceof AgentResultEvent result
                                            && result.getResult() != null) {
                                        doneFrame.put("answerId", result.getResult().getId());
                                        if (query
                                                && result.getResult().getGenerateReason()
                                                        == GenerateReason.MAX_ITERATIONS) {
                                            doneFrame.put(
                                                    "stopReason",
                                                    GenerateReason.MAX_ITERATIONS.name());
                                            if (iterationLimit.get() > 0)
                                                doneFrame.put("maxIters", iterationLimit.get());
                                        }
                                    }
                                })
                        .flatMap(event -> toAgentFrame(event, outlineProgress))
                        .doOnNext(
                                frame -> {
                                    if ("token".equals(frame.event()))
                                        lastTokenAt.set(System.nanoTime());
                                })
                        .concatWith(
                                Mono.fromSupplier(
                                        () -> {
                                            // A failed summary has no MAX_ITERATIONS result.
                                            if (iterationLimit.get() > 0
                                                    && !doneFrame.containsKey("stopReason"))
                                                throw new IllegalStateException(
                                                        "已达到本次分析的执行轮次上限，未能生成总结。请拆分问题后重试。");
                                            var timingContext =
                                                    RuntimeContext.builder()
                                                            .put(
                                                                    ToolEventBus
                                                                            .REQUEST_ID_CONTEXT_KEY,
                                                                    requestId)
                                                            .build();
                                            long lastToken = lastTokenAt.get();
                                            var frame = sse("done", doneFrame);
                                            io.agentscope.dataagent.runtime.observability
                                                    .ExecutionTimingMiddleware.record(
                                                    timingContext,
                                                    "completion.sse.done",
                                                    "",
                                                    lastToken == 0 ? System.nanoTime() : lastToken,
                                                    lastToken == 0 ? "NO_TOKEN" : "SUCCESS");
                                            return frame;
                                        }))
                        .doOnComplete(() -> done.tryEmitValue(true))
                        .onErrorResume(
                                ex -> {
                                    log.warn(
                                            "Chat stream error: userId={}, agentId={}, error={}",
                                            userId,
                                            agentId,
                                            ex.getMessage());
                                    done.tryEmitValue(false);
                                    return Flux.just(
                                            sse(
                                                    "error",
                                                    Map.of(
                                                            "type",
                                                            "error",
                                                            "error",
                                                            ex.getMessage())));
                                });

        return Flux.merge(toolEvents, scopeFrame.asMono(), agentEvents);
    }

    /** Resumes one paused modeling tool call using AgentScope's native ConfirmResult metadata. */
    @PostMapping(value = "/confirm", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<String>> confirmModeling(
            @PathVariable String agentId,
            @RequestBody ModelingConfirmRequest req,
            Authentication auth) {
        String userId = (String) auth.getPrincipal();
        guard.require(userId, agentId, Tier.RUN);
        if (!ModelingToolkitRegistrar.MODELING_AGENT_ID.equals(agentId)) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "HITL confirmation is only available for modeling-agent");
        }
        if (modelProvider.getIfAvailable() == null) {
            return Flux.just(sse("error", Map.of("type", "error", "error", NO_MODEL_MESSAGE)));
        }
        String conversationId = normalizedConversationId(req.sessionKey());
        String feedback = req.feedback() == null ? "" : req.feedback().trim();
        if (feedback.length() > 4000
                || (!feedback.isEmpty() && !Boolean.FALSE.equals(req.confirmed()))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "修正反馈只能随拒绝提交，且不能超过 4000 个字符");
        }
        if (conversationId == null
                || req.replyId() == null
                || req.replyId().isBlank()
                || req.toolCallId() == null
                || req.toolCallId().isBlank()
                || req.toolName() == null
                || req.toolName().isBlank()
                || req.confirmed() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "确认请求缺少必要字段");
        }
        if (req.groupIds() == null || req.groupIds().isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "确认请求必须绑定知识库");
        }
        if (req.groupIds().stream().anyMatch(groupId -> groupId == null || groupId.isBlank())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "知识库 ID 不能为空");
        }
        List<String> groupIds = List.copyOf(req.groupIds());
        for (String groupId : groupIds) {
            try {
                datasetGroupService.getGroup(userId, groupId);
            } catch (RuntimeException e) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "知识库不存在");
            }
        }
        List<String> originalGroupIds = conversationScopes.get(userId, conversationId);
        if (originalGroupIds == null
                || !Set.copyOf(originalGroupIds).equals(Set.copyOf(groupIds))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "确认请求与原会话知识库范围不一致");
        }

        String gateKey = resolveGateKey(userId, agentId, conversationId);
        String storageKey = findSessionKeyByGate(userId, gateKey);
        if (storageKey == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "没有可恢复的建模会话");
        }
        SessionEntry entry =
                sessionAgentManager
                        .getSession(storageKey)
                        .orElseThrow(
                                () -> new ResponseStatusException(HttpStatus.CONFLICT, "建模会话已失效"));
        String gatewayAgentId = catalogService.resolveGatewayAgentId(userId, agentId);
        HarnessAgent modelingAgent = gateway.findAgent(gatewayAgentId);
        if (modelingAgent == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "建模助手不可用");
        }
        AgentState state = modelingAgent.getDelegate().getAgentState(userId, entry.sessionId());
        if (!req.replyId().equals(state.getReplyId())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "确认请求已过期");
        }
        ToolUseBlock asking = findAskingTool(state, req.toolCallId());
        if (asking == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "工具调用已处理或不存在");
        }
        if (!asking.getName().equals(req.toolName())
                || !ModelingHitlMiddleware.WRITE_TOOL_NAMES.contains(req.toolName())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "工具名称不匹配或不允许确认");
        }

        Map<String, Object> effectiveInput =
                req.toolInput() == null ? asking.getInput() : new LinkedHashMap<>(req.toolInput());
        if (Boolean.TRUE.equals(req.confirmBatch()) && req.toolInput() != null)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "批量授权不能同时修改单个调用参数");
        String confirmationKey = storageKey + ":" + req.replyId();
        if (!consumedConfirmations.add(confirmationKey)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "确认请求正在处理或已处理");
        }
        ToolUseBlock decidedTool =
                ToolUseBlock.builder()
                        .id(asking.getId())
                        .name(asking.getName())
                        .input(effectiveInput)
                        .content(asking.getContent())
                        .metadata(asking.getMetadata())
                        .state(ToolCallState.ASKING)
                        .build();
        List<ConfirmResult> decisions = new java.util.ArrayList<>();
        decisions.add(new ConfirmResult(Boolean.TRUE.equals(req.confirmed()), decidedTool));
        if (Boolean.TRUE.equals(req.confirmBatch())) {
            java.util.Set<String> decidedIds = new java.util.HashSet<>();
            decidedIds.add(asking.getId());
            state.getContext().stream()
                    .flatMap(message -> message.getContent().stream())
                    .filter(ToolUseBlock.class::isInstance)
                    .map(ToolUseBlock.class::cast)
                    .filter(tool -> tool.getState() == ToolCallState.ASKING)
                    .filter(tool -> !tool.getId().equals(asking.getId()))
                    .filter(
                            tool ->
                                    ModelingHitlMiddleware.WRITE_TOOL_NAMES.contains(
                                            tool.getName()))
                    .filter(tool -> findAskingTool(state, tool.getId()) != null)
                    .filter(tool -> decidedIds.add(tool.getId()))
                    .forEach(
                            tool ->
                                    decisions.add(
                                            new ConfirmResult(
                                                    Boolean.TRUE.equals(req.confirmed()), tool)));
        }
        Msg confirmMsg =
                Msg.builder()
                        .name("user")
                        .role(MsgRole.USER)
                        .textContent(
                                Boolean.TRUE.equals(req.confirmed())
                                        ? "[confirm]"
                                        : feedback.isEmpty() ? "[deny]" : feedback)
                        .metadata(Map.of(Msg.METADATA_CONFIRM_RESULTS, decisions))
                        .build();
        String requestId = UUID.randomUUID().toString();
        Sinks.One<Boolean> done = Sinks.one();
        Flux<ServerSentEvent<String>> toolEvents =
                toolEventBus
                        .subscribeRequest(requestId)
                        .takeUntilOther(
                                done.asMono().timeout(Duration.ofMinutes(10)).onErrorReturn(false))
                        .map(this::toToolFrame)
                        .onErrorResume(ex -> Flux.empty());
        Map<String, Object> doneFrame = new LinkedHashMap<>();
        doneFrame.put("type", "done");
        doneFrame.put("sessionKey", conversationId);
        Flux<ServerSentEvent<String>> agentEvents =
                executeChatStream(
                                userId,
                                agentId,
                                List.of(confirmMsg),
                                conversationId,
                                groupIds,
                                false,
                                requestId)
                        .flatMap(this::toAgentFrame)
                        .concatWith(Flux.just(sse("done", doneFrame)))
                        .doOnComplete(() -> done.tryEmitValue(true))
                        .onErrorResume(
                                ex -> {
                                    done.tryEmitValue(false);
                                    return Flux.just(
                                            sse(
                                                    "error",
                                                    Map.of(
                                                            "type",
                                                            "error",
                                                            "error",
                                                            ex.getMessage())));
                                })
                        .doFinally(signal -> consumedConfirmations.remove(confirmationKey));
        return Flux.merge(toolEvents, agentEvents);
    }

    /**
     * Reports whether a session is already registered for the (userId, agentId, conversationId)
     * tuple. The returned {@code sessionKey} field is the caller's own {@code conversationId} (or
     * {@code null} when none was supplied) — never the internal storage key. {@code exists} is
     * {@code true} when the harness has registered a session for this tuple; the FE uses this to
     * decide whether to fetch turns on mount.
     */
    @GetMapping("/session")
    public Mono<CurrentSessionResponse> currentSession(
            @PathVariable String agentId,
            @org.springframework.web.bind.annotation.RequestParam(required = false)
                    String sessionKey,
            Authentication auth) {
        String userId = (String) auth.getPrincipal();
        guard.require(userId, agentId, Tier.RUN);
        String conversationId = normalizedConversationId(sessionKey);
        return Mono.fromCallable(
                        () -> {
                            if (conversationId == null) {
                                return new CurrentSessionResponse(
                                        null, false, null, List.of(), null, false);
                            }
                            String gateKey = resolveGateKey(userId, agentId, conversationId);
                            String storageKey = findSessionKeyByGate(userId, gateKey);
                            if (storageKey == null) {
                                return new CurrentSessionResponse(
                                        conversationId,
                                        false,
                                        null,
                                        List.of(),
                                        conversationScopes.get(userId, conversationId),
                                        isAllSelection(userId, conversationId));
                            }
                            if (!ModelingToolkitRegistrar.MODELING_AGENT_ID.equals(agentId)) {
                                return new CurrentSessionResponse(
                                        conversationId,
                                        true,
                                        null,
                                        List.of(),
                                        conversationScopes.get(userId, conversationId),
                                        isAllSelection(userId, conversationId));
                            }
                            PendingConfirmation pending =
                                    loadPendingConfirmation(userId, agentId, storageKey);
                            return new CurrentSessionResponse(
                                    conversationId,
                                    true,
                                    pending == null ? null : pending.replyId(),
                                    pending == null ? List.of() : pending.toolCalls(),
                                    conversationScopes.get(userId, conversationId),
                                    isAllSelection(userId, conversationId));
                        })
                .subscribeOn(reactor.core.scheduler.Schedulers.boundedElastic());
    }

    /** Synchronous (non-streaming) chat. Blocks until the agent produces a reply. */
    @PostMapping("/send")
    public Mono<ChatResponse> send(
            @PathVariable String agentId, @RequestBody ChatRequest req, Authentication auth) {
        if (req.modelingQuestionId() != null)
            return Mono.error(
                    new ResponseStatusException(
                            org.springframework.http.HttpStatus.BAD_REQUEST, "请在建模对话中处理问数优化题目"));
        String conversation = normalizedConversationId(req.sessionKey());
        if (conversation == null) conversation = UUID.randomUUID().toString();
        ChatRequest normalized =
                new ChatRequest(
                        req.message(),
                        conversation,
                        req.groupIds(),
                        req.allGroups(),
                        req.purpose(),
                        null,
                        null,
                        req.webSearch());
        if (ModelingToolkitRegistrar.MODELING_AGENT_ID.equals(agentId))
            return Mono.defer(() -> sendAdmitted(agentId, normalized, auth))
                    .subscribeOn(reactor.core.scheduler.Schedulers.boundedElastic());
        return Mono.defer(
                        () -> {
                            String userId = (String) auth.getPrincipal();
                            guard.require(userId, agentId, Tier.RUN);
                            // spec102: /send never analyses; drop a choice left by /stream.
                            conversationScopes.putAnalysis(userId, normalized.sessionKey(), null);
                            conversationScopes.putDashboardTurn(
                                    userId,
                                    normalized.sessionKey(),
                                    dashboardTurn(agentId, normalized.sessionKey(), req));
                            return chatCapacity
                                    .execute(
                                            userId,
                                            agentId + ":" + normalized.sessionKey(),
                                            () -> sendAdmitted(agentId, normalized, auth).flux(),
                                            null)
                                    .single();
                        })
                .onErrorMap(
                        ChatCapacity.BusyException.class,
                        error ->
                                new ResponseStatusException(
                                        HttpStatus.TOO_MANY_REQUESTS, error.getMessage(), error))
                .subscribeOn(reactor.core.scheduler.Schedulers.boundedElastic());
    }

    private Mono<ChatResponse> sendAdmitted(String agentId, ChatRequest req, Authentication auth) {
        String userId = (String) auth.getPrincipal();
        AgentDefinition def = guard.require(userId, agentId, Tier.RUN);
        if (modelProvider.getIfAvailable() == null) {
            return Mono.error(
                    new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, NO_MODEL_MESSAGE));
        }
        String conversationId = normalizedConversationId(req.sessionKey());
        if (conversationId == null) {
            conversationId = UUID.randomUUID().toString();
        }
        final String resolvedConversationId = conversationId;
        recordRunSession(def, agentId, userId, resolvedConversationId);
        CommandResult cmd =
                handleSlashCommand(userId, agentId, req.message(), resolvedConversationId);
        if (cmd != null) {
            return Mono.just(
                    new ChatResponse(
                            cmd.message,
                            cmd.newSessionKey != null
                                    ? cmd.newSessionKey
                                    : resolvedConversationId));
        }
        String requestId = UUID.randomUUID().toString();
        return executeChat(
                        userId,
                        agentId,
                        req.message(),
                        resolvedConversationId,
                        req.groupIds(),
                        Boolean.TRUE.equals(req.allGroups()),
                        requestId)
                .contextWrite(
                        ctx ->
                                ctx.put(
                                        WebSearchTool.ALLOWED_CONTEXT_KEY,
                                        allowsWebSearch(agentId, req)))
                .map(
                        reply -> {
                            String text =
                                    reply.getTextContent() != null ? reply.getTextContent() : "";
                            // Echo the conversationId, not the storage key — see stream().
                            return new ChatResponse(text, resolvedConversationId);
                        });
    }

    // -----------------------------------------------------------------
    //  Internal helpers
    // -----------------------------------------------------------------

    /** Follows the dashboard assistant while it writes an outline; null for other agents. */
    private static DataEaseOutlineProgress outlineProgress(String agentId) {
        return DataEaseDashboardService.AGENT_ID.equals(agentId)
                ? new DataEaseOutlineProgress(MAPPER)
                : null;
    }

    Flux<ServerSentEvent<String>> toAgentFrame(AgentEvent event, DataEaseOutlineProgress outline) {
        // The pieces that follow need not repeat the tool's name.
        if (outline != null && event instanceof ToolCallStartEvent start)
            outline.accept(start.getToolCallId(), start.getToolCallName(), "");
        // Until here the datasets were being checked; from here on the assistant is thinking.
        if (outline != null && event instanceof ModelCallStartEvent)
            return Flux.just(
                    sse("tool_progress", Map.of("type", "tool_progress", "stage", "thinking")));
        if (outline == null || !(event instanceof ToolCallDeltaEvent call))
            return toAgentFrame(event).flux();
        List<ServerSentEvent<String>> frames = new ArrayList<>();
        for (Map<String, String> chart :
                outline.accept(call.getToolCallId(), call.getToolCallName(), call.getDelta()))
            frames.add(
                    sse(
                            "tool_progress",
                            Map.of(
                                    "type",
                                    "tool_progress",
                                    "toolCallId",
                                    call.getToolCallId(),
                                    "chart",
                                    chart)));
        return Flux.fromIterable(frames);
    }

    Mono<ServerSentEvent<String>> toAgentFrame(AgentEvent event) {
        if (event instanceof TextBlockDeltaEvent text) {
            return Mono.just(sse("token", Map.of("type", "token", "data", text.getDelta())));
        }
        if (event instanceof RequireUserConfirmEvent hitl) {
            List<Map<String, Object>> calls =
                    hitl.getToolCalls().stream()
                            .map(
                                    tool -> {
                                        Map<String, Object> call = new LinkedHashMap<>();
                                        call.put("id", tool.getId());
                                        call.put("name", tool.getName());
                                        call.put("input", tool.getInput());
                                        return call;
                                    })
                            .toList();
            Map<String, Object> frame = new LinkedHashMap<>();
            frame.put("type", "hitl_request");
            frame.put("replyId", hitl.getReplyId());
            frame.put("toolCalls", calls);
            return Mono.just(sse("hitl_request", frame));
        }
        return Mono.empty();
    }

    private PendingConfirmation loadPendingConfirmation(
            String userId, String agentId, String storageKey) {
        SessionEntry entry = sessionAgentManager.getSession(storageKey).orElse(null);
        if (entry == null) {
            return null;
        }
        String gatewayAgentId = catalogService.resolveGatewayAgentId(userId, agentId);
        HarnessAgent agent = gateway.findAgent(gatewayAgentId);
        if (agent == null) {
            return null;
        }
        AgentState state = agent.getDelegate().getAgentState(userId, entry.sessionId());
        List<ToolUseBlock> asking = findAskingTools(state);
        if (asking.isEmpty()) {
            return null;
        }
        List<Map<String, Object>> calls = asking.stream().map(this::toHitlToolCall).toList();
        return new PendingConfirmation(state.getReplyId(), calls);
    }

    private static ToolUseBlock findAskingTool(AgentState state, String toolCallId) {
        return findAskingTools(state).stream()
                .filter(tool -> Objects.equals(toolCallId, tool.getId()))
                .findFirst()
                .orElse(null);
    }

    private static List<ToolUseBlock> findAskingTools(AgentState state) {
        List<Msg> context = state.getContext();
        Set<String> resolved =
                context.stream()
                        .flatMap(message -> message.getContent().stream())
                        .filter(io.agentscope.core.message.ToolResultBlock.class::isInstance)
                        .map(io.agentscope.core.message.ToolResultBlock.class::cast)
                        .filter(result -> !result.isSuspended())
                        .map(io.agentscope.core.message.ToolResultBlock::getId)
                        .collect(java.util.stream.Collectors.toSet());
        for (int i = context.size() - 1; i >= 0; i--) {
            List<ToolUseBlock> asking =
                    context.get(i).getContent().stream()
                            .filter(ToolUseBlock.class::isInstance)
                            .map(ToolUseBlock.class::cast)
                            .filter(tool -> tool.getState() == ToolCallState.ASKING)
                            .filter(tool -> !resolved.contains(tool.getId()))
                            .toList();
            if (!asking.isEmpty()) {
                return asking;
            }
        }
        return List.of();
    }

    private Map<String, Object> toHitlToolCall(ToolUseBlock tool) {
        Map<String, Object> call = new LinkedHashMap<>();
        call.put("id", tool.getId());
        call.put("name", tool.getName());
        call.put("input", tool.getInput());
        return call;
    }

    private record PendingConfirmation(String replyId, List<Map<String, Object>> toolCalls) {}

    ServerSentEvent<String> toToolFrame(ToolEventBus.ToolEvent e) {
        Map<String, Object> data = new LinkedHashMap<>();
        boolean isResult = "TOOL_RESULT".equalsIgnoreCase(e.eventType());
        data.put("type", isResult ? "tool_result" : "tool_call");
        data.put("toolName", e.toolName());
        if (isResult && e.toolState() != null) data.put("toolState", e.toolState().name());
        if (e.toolCallId() != null) data.put("toolCallId", e.toolCallId());
        if (e.requestId() != null) data.put("requestId", e.requestId());
        if (e.runId() != null) data.put("runId", e.runId());
        data.put("seq", e.seq());
        if (e.parentToolCallId() != null) data.put("parentToolCallId", e.parentToolCallId());
        if (e.data() != null) {
            if (isResult && isPlainResult(e.data())) {
                // Unwrap the single "result" key so toolResult carries plain text — the same
                // shape SessionTurnParser restores from session history, so the frontend needs
                // no special-casing for live vs. restored tool blocks.
                data.put("toolResult", e.data().get("result"));
            } else {
                String payload;
                try {
                    payload = MAPPER.writeValueAsString(e.data());
                } catch (JsonProcessingException ex) {
                    payload = String.valueOf(e.data());
                }
                data.put(isResult ? "toolResult" : "toolInput", payload);
            }
        }
        return sse(isResult ? "tool_result" : "tool_call", data);
    }

    private static boolean isPlainResult(Map<String, Object> data) {
        return data.size() == 1 && data.get("result") instanceof String;
    }

    /**
     * Emits a single {@code RUN_SESSION} event the first time a (userId, agentId, conversationId)
     * tuple starts a chat in this process. Subsequent turns within the same session are silent.
     * Resetting the session via {@code /reset} clears the cached marker so a fresh session is
     * logged again.
     */
    private void recordRunSession(
            AgentDefinition def, String agentId, String userId, String conversationId) {
        if (def == null || def.ownerId() == null) {
            // Globals have no per-agent activity log.
            return;
        }
        // Use the gateKey here as a per-(user, agent, conversation) dedupe id — the real
        // sessionKey may not exist yet on the very first turn.
        String dedupeKey = resolveGateKey(userId, agentId, conversationId);
        if (dedupeKey == null) return;
        if (!startedSessions.add(dedupeKey)) return;
        activity.record(
                def.ownerId(),
                agentId,
                activity.actor(userId),
                ActivityEvent.Action.RUN_SESSION,
                dedupeKey,
                null);
    }

    /** Normalizes a request-supplied {@code sessionKey} into a conversationId, or {@code null}. */
    private static String normalizedConversationId(String key) {
        return (key != null && !key.isBlank()) ? key.trim() : null;
    }

    /**
     * Computes the gateway routing key for a given (userId, agentId, conversationId) tuple. This
     * is the {@link MsgContext#canonicalKey()} the gateway uses to look up (or create) the
     * underlying session — it is <em>not</em> the {@code SessionEntry.sessionKey()} the storage
     * layer uses. Use {@link #findSessionKeyByGate} to translate to the real sessionKey.
     *
     * <p>Uses {@link ChatUiChannel#previewRoute} so the key matches exactly what
     * {@link #executeChat} will produce when it dispatches through the same channel.
     * {@code conversationId} (when non-null) flows through to {@code MsgContext.group} (via
     * {@code InboundMessage.accountId} and {@code DmScope.PER_ACCOUNT_CHANNEL_PEER}), so each
     * ChatGPT-style session yields a distinct gateKey and therefore a distinct underlying session.
     */
    private String resolveGateKey(String userId, String agentId, String conversationId) {
        if (agentId == null || agentId.isBlank()) return null;
        try {
            String gatewayAgentId = catalogService.resolveGatewayAgentId(userId, agentId);
            InboundMessage probe =
                    InboundMessage.builder(ChatUiChannel.CHANNEL_ID, Peer.direct(userId), List.of())
                            .preferredAgentId(gatewayAgentId)
                            .accountId(conversationId)
                            .build();
            return chatUiChannel.previewRoute(probe).context().canonicalKey();
        } catch (Exception e) {
            return null;
        }
    }

    /** Resolves and authorizes the indexed MAIN session for a gateway routing key. */
    private String findSessionKeyByGate(String userId, String gateKey) {
        return gateway.findMainSessionKey(userId, gateKey);
    }

    /**
     * If {@code message} is a recognised slash command, applies the side-effect (e.g. resets the
     * session for this user+agent+conversation tuple) and returns a synthetic confirmation reply.
     * Returns {@code null} for ordinary messages.
     *
     * <p>{@code /new} mints a fresh {@code sessionKey} (returned via {@link CommandResult#newSessionKey})
     * so the frontend can navigate to a new ChatGPT-style session; the previous session remains
     * intact. {@code /reset} clears the conversation history of the <em>current</em> session in
     * place.
     */
    private CommandResult handleSlashCommand(
            String userId, String agentId, String message, String conversationId) {
        if (message == null) return null;
        String m = message.trim();
        if (!m.startsWith("/")) return null;
        String[] parts = m.split("\\s+", 2);
        String cmd = parts[0].toLowerCase();
        String arg = parts.length > 1 ? parts[1].trim() : "";

        switch (cmd) {
            case "/new":
                {
                    // Mint a brand-new session key; the FE picks it up from the SSE `done` event
                    // and navigates to the new conversation.
                    String fresh = UUID.randomUUID().toString();
                    return new CommandResult(
                            "Started a fresh conversation. Your next message opens a new chat.",
                            fresh);
                }
            case "/reset":
                {
                    String gateKey = resolveGateKey(userId, agentId, conversationId);
                    if (gateKey == null) {
                        return new CommandResult("No active session to reset.", null);
                    }
                    String sessionKey = findSessionKeyByGate(userId, gateKey);
                    if (sessionKey == null) {
                        // No session registered yet — there's nothing to clear, which from the
                        // user's perspective is effectively a fresh start. Drop the dedupe
                        // marker so the next real message logs a fresh RUN_SESSION event.
                        startedSessions.remove(gateKey);
                        return new CommandResult(
                                "No active session yet — your next message will start a fresh"
                                        + " conversation.",
                                null);
                    }
                    boolean ok = sessionAgentManager.resetSession(sessionKey);
                    startedSessions.remove(gateKey);
                    return new CommandResult(
                            ok
                                    ? "AgentStateStore reset. Conversation history cleared; the"
                                            + " next message starts a fresh turn."
                                    : "No matching session found for reset.",
                            null);
                }
            case "/identity":
                {
                    Map<String, String> links = identityLinks.linksFor(userId);
                    if (links.isEmpty()) {
                        return new CommandResult(
                                "No identity links yet. Use `/dock_<channel> <externalId>` to add"
                                        + " one — e.g. `/dock_slack U7F9LZK1A`.",
                                null);
                    }
                    StringBuilder sb = new StringBuilder("Your identity links:\n");
                    links.forEach(
                            (ch, id) ->
                                    sb.append("  - ")
                                            .append(ch)
                                            .append(" -> ")
                                            .append(id)
                                            .append('\n'));
                    return new CommandResult(sb.toString(), null);
                }
            default:
                if (cmd.startsWith("/dock_")) {
                    String channel = cmd.substring("/dock_".length());
                    if (channel.isBlank() || arg.isBlank()) {
                        return new CommandResult(
                                "Usage: `/dock_<channel> <externalId>` — e.g."
                                        + " `/dock_slack U7F9LZK1A`.",
                                null);
                    }
                    identityLinks.link(userId, channel, arg);
                    return new CommandResult(
                            "Linked your identity on `" + channel + "` to `" + arg + "`.", null);
                }
                return null;
        }
    }

    /**
     * Internal carrier for slash-command results. {@code newSessionKey} is non-null when the
     * command mints a fresh session (e.g. {@code /new}); the stream/sync endpoints surface it back
     * to the frontend so the URL can be updated.
     */
    private record CommandResult(String message, String newSessionKey) {}

    /**
     * Builds the inbound message list for a chat turn. Deliberately a plain {@link MsgRole#USER}
     * wrapper: the framework's {@code PreCallEvent} validation rejects SYSTEM messages injected
     * into {@code inputMessages}, so per-turn instruction injection is not allowed here. Language
     * and other behavioural policies live in the agent's own prompt material (AGENTS.md, skills,
     * sub-agent definitions) instead of being smuggled through the chat turn.
     */
    static List<Msg> shapeInboundMessages(String message) {
        return List.of(Msg.builder().role(MsgRole.USER).textContent(message).build());
    }

    private boolean isAllSelection(String userId, String conversationId) {
        var selection = conversationScopes.getSelection(userId, conversationId);
        return selection != null && selection.allGroups();
    }

    /** Resolve UI selection only; the existing per-group context, Wren routing and ACL remain. */
    List<String> resolveGroupScope(
            String userId,
            String agentId,
            String conversationId,
            List<String> groupIds,
            boolean allGroups) {
        return turnPreparation.resolveGroupScope(
                userId, agentId, conversationId, groupIds, allGroups);
    }

    /**
     * Synchronous dispatch — returns the final reply as a single {@link Msg}. Used by the
     * {@link #send} endpoint which does not need incremental text streaming.
     */
    private Mono<Msg> executeChat(
            String userId,
            String agentId,
            String message,
            String conversationId,
            java.util.List<String> groupIds,
            boolean allGroups,
            String requestId) {
        long startMs = System.currentTimeMillis();

        final String recordedAgentId = agentId != null ? agentId : "(default)";
        return watchKnowledgeBases(
                        context ->
                                turnPreparation.buildInbound(
                                        userId,
                                        agentId,
                                        shapeInboundMessages(message),
                                        conversationId,
                                        groupIds,
                                        allGroups,
                                        requestId,
                                        ignored -> {},
                                        new io.agentscope.dataagent.dataset.ModelingTurnPurpose(
                                                null)),
                        inbound -> chatUiChannel.dispatch(inbound).flux())
                .singleOrEmpty()
                .doOnSuccess(
                        reply ->
                                usageStore.record(
                                        userId,
                                        recordedAgentId,
                                        System.currentTimeMillis() - startMs));
    }

    /**
     * Streaming dispatch — returns fine-grained {@link AgentEvent}s (including
     * {@link TextBlockDeltaEvent} for incremental text) from
     * {@link ChatUiChannel#dispatchStream}. Used by the {@link #stream} SSE endpoint so the
     * frontend can render tokens as they arrive from the model.
     */
    private Flux<AgentEvent> executeChatStream(
            String userId,
            String agentId,
            String message,
            String conversationId,
            java.util.List<String> groupIds,
            boolean allGroups,
            String requestId) {
        return executeChatStream(
                userId,
                agentId,
                shapeInboundMessages(message),
                conversationId,
                groupIds,
                allGroups,
                requestId);
    }

    private Flux<AgentEvent> executeChatStream(
            String userId,
            String agentId,
            String message,
            String conversationId,
            List<String> groupIds,
            boolean allGroups,
            String requestId,
            java.util.function.Consumer<
                            io.agentscope.dataagent.runtime.session.ConversationScopeRegistry
                                    .Selection>
                    onAccepted) {
        return executeChatStream(
                userId,
                agentId,
                shapeInboundMessages(message),
                conversationId,
                groupIds,
                allGroups,
                requestId,
                onAccepted);
    }

    private Flux<AgentEvent> executeChatStream(
            String userId,
            String agentId,
            List<Msg> messages,
            String conversationId,
            java.util.List<String> groupIds,
            boolean allGroups,
            String requestId) {
        return executeChatStream(
                userId,
                agentId,
                messages,
                conversationId,
                groupIds,
                allGroups,
                requestId,
                ignored -> {});
    }

    private Flux<AgentEvent> executeChatStream(
            String userId,
            String agentId,
            List<Msg> messages,
            String conversationId,
            List<String> groupIds,
            boolean allGroups,
            String requestId,
            java.util.function.Consumer<
                            io.agentscope.dataagent.runtime.session.ConversationScopeRegistry
                                    .Selection>
                    onAccepted) {
        long startMs = System.currentTimeMillis();

        final String recordedAgentId = agentId != null ? agentId : "(default)";
        return watchKnowledgeBases(
                        context ->
                                turnPreparation.buildInbound(
                                        userId,
                                        agentId,
                                        messages,
                                        conversationId,
                                        groupIds,
                                        allGroups,
                                        requestId,
                                        onAccepted,
                                        context.getOrDefault(
                                                io.agentscope.dataagent.dataset.ModelingTurnPurpose
                                                        .class,
                                                null)),
                        chatUiChannel::dispatchStream)
                .doOnComplete(
                        () ->
                                usageStore.record(
                                        userId,
                                        recordedAgentId,
                                        System.currentTimeMillis() - startMs));
    }

    private static boolean allowsWebSearch(String agentId, ChatRequest request) {
        return WrenQueryToolRegistrar.QUERY_AGENT_ID.equals(agentId)
                && Boolean.TRUE.equals(request.webSearch());
    }

    private <T> Flux<T> watchKnowledgeBases(
            java.util.function.Function<reactor.util.context.ContextView, InboundMessage> input,
            java.util.function.Function<InboundMessage, Flux<T>> action) {
        return Flux.deferContextual(
                        reactorContext -> {
                            InboundMessage inbound = input.apply(reactorContext);
                            // Bind the admitted generation before the first tool, including delayed
                            // calls.
                            DashboardTurn bound =
                                    reactorContext.getOrDefault(DashboardTurn.class, null);
                            if (bound != null) {
                                DashboardTurn turn =
                                        inbound.runtimeContext().get(DashboardTurn.class);
                                if (turn == null || !bound.dashboardId().equals(turn.dashboardId()))
                                    throw new IllegalStateException("生成任务与看板不匹配，请刷新后重试");
                                inbound.runtimeContext().put(DashboardTurn.class, bound);
                            }
                            if (Boolean.TRUE.equals(
                                    reactorContext.getOrDefault(
                                            WebSearchTool.ALLOWED_CONTEXT_KEY, false))) {
                                inbound.runtimeContext()
                                        .put(WebSearchTool.ALLOWED_CONTEXT_KEY, true);
                            }
                            if (reactorContext.hasKey(ChatCapacity.Lease.class)) {
                                inbound.runtimeContext()
                                        .put(
                                                ChatCapacity.Lease.class,
                                                reactorContext.get(
                                                        io.agentscope.dataagent.web.chat
                                                                .ChatCapacity.Lease.class));
                            }
                            List<String> selected =
                                    inbound.runtimeContext().get(DatasetScope.class).groupIds();
                            return knowledgeBaseOperations == null
                                    ? action.apply(inbound)
                                    : knowledgeBaseOperations.watch(
                                            selected, () -> action.apply(inbound));
                        })
                .subscribeOn(reactor.core.scheduler.Schedulers.boundedElastic());
    }

    /** ADR0111: publish and revert wait while a modeling turn may still change the draft. */
    private <T> Flux<T> trackModeling(List<String> groupIds, Flux<T> execution) {
        if (modelingActivity == null || groupIds == null || groupIds.isEmpty()) return execution;
        List<String> groups = List.copyOf(groupIds);
        return Flux.defer(
                () -> {
                    groups.forEach(modelingActivity::begin);
                    return execution.doFinally(signal -> groups.forEach(modelingActivity::end));
                });
    }

    private ServerSentEvent<String> sse(String eventType, Object data) {
        String json;
        try {
            json = MAPPER.writeValueAsString(data);
        } catch (JsonProcessingException e) {
            json = "{\"type\":\"" + eventType + "\"}";
        }
        return ServerSentEvent.<String>builder().event(eventType).data(json).build();
    }

    @org.springframework.beans.factory.annotation.Autowired
    public ChatController(
            ChatUiChannel chatUiChannel,
            DataAgentBootstrap builderBootstrap,
            AgentCatalogService catalogService,
            IdentityLinkStore identityLinks,
            UsageStore usageStore,
            ToolEventBus toolEventBus,
            AgentAccessGuard guard,
            AgentActivityStore activity,
            ObjectProvider<Model> modelProvider,
            ConversationScopeRegistry conversationScopes,
            DatasetGroupService datasetGroupService,
            io.agentscope.dataagent.dataset.KnowledgeBaseOperations knowledgeBaseOperations,
            ChatCapacity chatCapacity,
            io.agentscope.dataagent.dataset.ModelingActivity modelingActivity,
            io.agentscope.dataagent.dataset.FieldScreeningService fieldScreening,
            io.agentscope.dataagent.web.onboarding.OnboardingService onboarding) {
        this(
                chatUiChannel,
                builderBootstrap,
                catalogService,
                identityLinks,
                usageStore,
                toolEventBus,
                guard,
                activity,
                modelProvider,
                conversationScopes,
                datasetGroupService,
                knowledgeBaseOperations,
                chatCapacity,
                modelingActivity,
                fieldScreening);
        this.onboarding = onboarding;
    }

    public ChatController(
            ChatUiChannel chatUiChannel,
            DataAgentBootstrap builderBootstrap,
            AgentCatalogService catalogService,
            IdentityLinkStore identityLinks,
            UsageStore usageStore,
            ToolEventBus toolEventBus,
            AgentAccessGuard guard,
            AgentActivityStore activity,
            ObjectProvider<Model> modelProvider,
            ConversationScopeRegistry conversationScopes,
            DatasetGroupService datasetGroupService,
            io.agentscope.dataagent.dataset.KnowledgeBaseOperations knowledgeBaseOperations,
            ChatCapacity chatCapacity,
            io.agentscope.dataagent.dataset.ModelingActivity modelingActivity,
            io.agentscope.dataagent.dataset.FieldScreeningService fieldScreening) {
        this(
                chatUiChannel,
                builderBootstrap,
                catalogService,
                identityLinks,
                usageStore,
                toolEventBus,
                guard,
                activity,
                modelProvider,
                conversationScopes,
                datasetGroupService,
                knowledgeBaseOperations,
                chatCapacity,
                modelingActivity);
        this.fieldScreening = fieldScreening;
    }

    public ChatController(
            ChatUiChannel chatUiChannel,
            DataAgentBootstrap builderBootstrap,
            AgentCatalogService catalogService,
            IdentityLinkStore identityLinks,
            UsageStore usageStore,
            ToolEventBus toolEventBus,
            AgentAccessGuard guard,
            AgentActivityStore activity,
            ObjectProvider<Model> modelProvider,
            ConversationScopeRegistry conversationScopes,
            DatasetGroupService datasetGroupService,
            io.agentscope.dataagent.dataset.KnowledgeBaseOperations knowledgeBaseOperations,
            ChatCapacity chatCapacity,
            io.agentscope.dataagent.dataset.ModelingActivity modelingActivity) {
        this(
                chatUiChannel,
                builderBootstrap,
                catalogService,
                identityLinks,
                usageStore,
                toolEventBus,
                guard,
                activity,
                modelProvider,
                conversationScopes,
                datasetGroupService);
        this.knowledgeBaseOperations = knowledgeBaseOperations;
        this.chatCapacity = chatCapacity;
        this.modelingActivity = modelingActivity;
    }
}
