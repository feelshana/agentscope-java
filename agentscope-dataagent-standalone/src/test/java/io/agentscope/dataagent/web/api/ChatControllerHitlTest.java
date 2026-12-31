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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.ReActAgent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentResultEvent;
import io.agentscope.core.event.ExceedMaxItersEvent;
import io.agentscope.core.event.RequireUserConfirmEvent;
import io.agentscope.core.event.TextBlockDeltaEvent;
import io.agentscope.core.event.ToolResultEndEvent;
import io.agentscope.core.event.ToolResultTextDeltaEvent;
import io.agentscope.core.message.GenerateReason;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.ToolCallState;
import io.agentscope.core.message.ToolResultState;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.middleware.ActingInput;
import io.agentscope.core.model.Model;
import io.agentscope.core.state.AgentState;
import io.agentscope.dataagent.dataset.DashboardTurn;
import io.agentscope.dataagent.dataset.DatasetException;
import io.agentscope.dataagent.dataset.DatasetGroupService;
import io.agentscope.dataagent.dataset.ModelingTurnPurpose;
import io.agentscope.dataagent.runtime.DataAgentBootstrap;
import io.agentscope.dataagent.runtime.gateway.HarnessGateway;
import io.agentscope.dataagent.runtime.session.ConversationScopeRegistry;
import io.agentscope.dataagent.runtime.session.SessionAgentManager;
import io.agentscope.dataagent.runtime.session.SessionEntry;
import io.agentscope.dataagent.runtime.session.SessionKind;
import io.agentscope.dataagent.tools.data.ModelingToolkitRegistrar;
import io.agentscope.dataagent.tools.data.WebSearchTool;
import io.agentscope.dataagent.web.audit.AgentActivityStore;
import io.agentscope.dataagent.web.catalog.AgentCatalogService;
import io.agentscope.dataagent.web.identity.IdentityLinkStore;
import io.agentscope.dataagent.web.persistence.jpa.DatasetGroupEntity;
import io.agentscope.dataagent.web.share.AgentAccessGuard;
import io.agentscope.dataagent.web.toolbus.ToolEventBus;
import io.agentscope.dataagent.web.toolbus.ToolNotificationMiddleware;
import io.agentscope.dataagent.web.usage.UsageStore;
import io.agentscope.harness.agent.HarnessAgent;
import io.agentscope.harness.agent.gateway.MsgContext;
import io.agentscope.harness.agent.gateway.channel.RouteResult;
import io.agentscope.harness.agent.gateway.channel.chatui.ChatUiChannel;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.security.core.Authentication;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Flux;

class ChatControllerHitlTest {

    private static final String MODELING_AGENT_ID = ModelingToolkitRegistrar.MODELING_AGENT_ID;

    private final Authentication authentication = mock(Authentication.class);
    private final AgentAccessGuard guard = mock(AgentAccessGuard.class);
    private final ObjectProvider<Model> modelProvider = mock(ObjectProvider.class);
    private final ConversationScopeRegistry conversationScopes =
            mock(ConversationScopeRegistry.class);
    private final DatasetGroupService groupService = mock(DatasetGroupService.class);
    private final ChatUiChannel channel = mock(ChatUiChannel.class);
    private final ToolEventBus toolBus = mock(ToolEventBus.class);
    private final HarnessGateway gateway = mock(HarnessGateway.class);
    private final SessionAgentManager sessions = mock(SessionAgentManager.class);
    private final AgentCatalogService catalogService = mock(AgentCatalogService.class);
    private ChatController controller;

    @BeforeEach
    void setUp() {
        DataAgentBootstrap bootstrap = mock(DataAgentBootstrap.class);
        when(bootstrap.gateway()).thenReturn(gateway);
        when(gateway.sessionAgentManager()).thenReturn(sessions);
        when(authentication.getPrincipal()).thenReturn("alice");
        when(modelProvider.getIfAvailable()).thenReturn(mock(Model.class));
        // Mockito defaults collection results to empty; the real registry returns null if unbound.
        when(conversationScopes.get(anyString(), anyString())).thenReturn(null);
        when(groupService.getGroup(anyString(), anyString()))
                .thenReturn(new DatasetGroupEntity("g1", "alice", "KB", null));

        controller =
                new ChatController(
                        channel,
                        bootstrap,
                        catalogService,
                        mock(IdentityLinkStore.class),
                        mock(UsageStore.class),
                        toolBus,
                        guard,
                        mock(AgentActivityStore.class),
                        modelProvider,
                        conversationScopes,
                        groupService);
    }

    @Test
    void queryStreamUsesTheNativeLimitOnlyForACompletedSummary() throws Exception {
        when(toolBus.subscribeRequest(anyString())).thenReturn(Flux.empty());
        var reply = Msg.builder().role(MsgRole.ASSISTANT).textContent("MAX_ITERATIONS").build();
        var exceeded = new ExceedMaxItersEvent("", 7, 7);
        var summary = new AgentResultEvent(reply.withGenerateReason(GenerateReason.MAX_ITERATIONS));
        var ordinary = new AgentResultEvent(reply);
        when(channel.dispatchStream(any()))
                .thenReturn(Flux.just(exceeded, summary))
                .thenReturn(Flux.just(ordinary))
                .thenReturn(Flux.just(summary))
                .thenReturn(Flux.just(exceeded, ordinary))
                .thenReturn(
                        Flux.concat(
                                Flux.just(exceeded), Flux.error(new RuntimeException("error"))));
        var limited = endOfQuery();
        assertThat(limited.path("type").asText()).isEqualTo("done");
        assertThat(limited.path("stopReason").asText()).isEqualTo("MAX_ITERATIONS");
        assertThat(limited.path("maxIters").asInt()).isEqualTo(7);
        var normal = endOfQuery();
        assertThat(normal.path("type").asText()).isEqualTo("done");
        assertThat(normal.has("stopReason")).isFalse();
        assertThat(normal.has("maxIters")).isFalse();
        var noCount = endOfQuery();
        assertThat(noCount.path("stopReason").asText()).isEqualTo("MAX_ITERATIONS");
        assertThat(noCount.has("maxIters")).isFalse();
        assertThat(endOfQuery().path("type").asText()).isEqualTo("error");
        assertThat(endOfQuery().path("type").asText()).isEqualTo("error");
    }

    private JsonNode endOfQuery() throws Exception {
        var req = new ChatController.ChatRequest("问数", "test", List.of());
        var last =
                controller.stream("data-agent", req, authentication)
                        .blockLast(java.time.Duration.ofSeconds(5));
        return new ObjectMapper().readTree(last.data());
    }

    @Test
    void queryLimitHandlingDoesNotChangeOtherAgentStreams() throws Exception {
        when(toolBus.subscribeRequest(anyString())).thenReturn(Flux.empty());
        when(channel.dispatchStream(any()))
                .thenReturn(Flux.just(new ExceedMaxItersEvent("", 7, 7)));
        var req = new ChatController.ChatRequest("其他问题", "test", List.of());
        var last =
                controller.stream("other-agent", req, authentication)
                        .blockLast(java.time.Duration.ofSeconds(5));
        var json = new ObjectMapper().readTree(last.data());
        assertThat(json.path("type").asText()).isEqualTo("done");
        assertThat(json.has("stopReason")).isFalse();
        assertThat(json.has("maxIters")).isFalse();
    }

    @Test
    void dashboardToolFramesExposeNativeStateWithoutWrappingTheResult() throws Exception {
        var json = new ObjectMapper();
        var bus = new ToolEventBus();
        var middleware = new ToolNotificationMiddleware(bus);
        var frames = new ArrayList<ServerSentEvent<String>>();
        var subscription = bus.events().map(controller::toToolFrame).subscribe(frames::add);
        try {
            var ctx = RuntimeContext.builder().sessionId("s").build();
            var tool = new ToolUseBlock("id", "read_file", Map.of("path", "draft"));
            var input = new ActingInput(List.of(tool));
            for (var state : ToolResultState.values()) {
                ctx.put(DashboardTurn.class, new DashboardTurn("board"));
                middleware
                        .onActing(
                                null,
                                ctx,
                                input,
                                ignored ->
                                        Flux.just(
                                                new ToolResultTextDeltaEvent(
                                                        "r", "id", "read_file", "内容"),
                                                new ToolResultEndEvent(
                                                        "r", "id", "read_file", state)))
                        .blockLast();
                assertThat(frames).hasSize(2);
                var call = json.readTree(frames.get(0).data());
                assertThat(call.has("toolState")).isFalse();
                assertThat(call.get("toolInput").asText()).isEqualTo("{\"path\":\"draft\"}");
                var result = json.readTree(frames.get(1).data());
                assertThat(result.get("type").asText()).isEqualTo("tool_result");
                assertThat(result.get("toolResult").asText()).isEqualTo("内容");
                assertThat(result.get("toolState").asText()).isEqualTo(state.name());
                frames.clear();
            }
            ctx.put(DashboardTurn.class, null);
            var error = new ToolResultEndEvent("r", "id", "read_file", ToolResultState.ERROR);
            middleware.onActing(null, ctx, input, ignored -> Flux.just(error)).blockLast();
            assertThat(json.readTree(frames.get(1).data()).has("toolState")).isFalse();
            var old = ToolEventBus.ToolEvent.toolResult("s", "read", "id", "old", "req", "run");
            var legacy = json.readTree(controller.toToolFrame(old).data());
            assertThat(legacy.get("toolResult").asText()).isEqualTo("old");
            assertThat(legacy.has("toolState")).isFalse();
        } finally {
            subscription.dispose();
        }
    }

    @Test
    void streamingEntryBindsConfirmedAnalysisAndClearsItOnTheNextOrdinaryTurn() {
        when(modelProvider.getIfAvailable()).thenReturn(null);
        var capture =
                org.mockito.ArgumentCaptor.forClass(
                        io.agentscope.dataagent.tools.data.AnalysisTurn.class);
        var confirmed =
                new ChatController.ChatRequest(
                        "未来七天趋势",
                        "conversation",
                        List.of("g1"),
                        false,
                        null,
                        "forecast",
                        Map.of("horizon", 7, "metric", "次数"));
        controller.stream("data-agent", confirmed, authentication)
                .collectList()
                .block(java.time.Duration.ofSeconds(5));
        verify(conversationScopes).putAnalysis(eq("alice"), eq("conversation"), capture.capture());
        assertThat(capture.getValue().method()).isEqualTo("forecast");
        assertThat(capture.getValue().confirmedParams()).contains("horizon", "7", "次数");
        controller.stream(
                        "data-agent",
                        new ChatController.ChatRequest(
                                "普通问题", "conversation", List.of("g1"), false),
                        authentication)
                .collectList()
                .block(java.time.Duration.ofSeconds(5));
        verify(conversationScopes).putAnalysis("alice", "conversation", null);
    }

    @Test
    void aDashboardRequestCarriesWhatItMayChangeAndOnlyForThatAssistant() {
        String agent = io.agentscope.dataagent.dataset.dataease.DataEaseDashboardService.AGENT_ID;
        var limited =
                new ChatController.ChatRequest(
                        "换成饼图",
                        "c1",
                        List.of(),
                        false,
                        null,
                        null,
                        null,
                        null,
                        null,
                        new ChatController.ChatRequest.DashboardScope("c3", "900"));
        assertThat(ChatController.dashboardTurn(agent, "c1", limited))
                .isEqualTo(
                        new io.agentscope.dataagent.dataset.dataease.DataEaseTurn(
                                "c1", "c3", null, "换成饼图"));
        assertThat(
                        ChatController.dashboardTurn(
                                agent, "c1", new ChatController.ChatRequest("改", "c1", List.of())))
                .isEqualTo(
                        new io.agentscope.dataagent.dataset.dataease.DataEaseTurn(
                                "c1", null, null, "改"));
        assertThat(ChatController.dashboardTurn("data-agent", "c1", limited)).isNull();
    }

    @Test
    void webSearchPermissionIsBoundToTheQueryRequestAndDoesNotCarryOver() {
        when(toolBus.subscribeRequest(anyString())).thenReturn(Flux.empty());
        var seen = new java.util.ArrayList<Boolean>();
        when(channel.dispatchStream(any()))
                .thenAnswer(
                        invocation -> {
                            io.agentscope.harness.agent.gateway.channel.InboundMessage inbound =
                                    invocation.getArgument(0);
                            seen.add(WebSearchTool.allowed(inbound.runtimeContext()));
                            return Flux.just(new TextBlockDeltaEvent("reply", "block", "answer"));
                        });
        var enabled =
                new ChatController.ChatRequest(
                        "联网查公开资料", "same-session", List.of(), false, null, null, null, true);
        controller.stream("data-agent", enabled, authentication)
                .collectList()
                .block(java.time.Duration.ofSeconds(5));
        var ordinary = new ChatController.ChatRequest("普通问题", "same-session", List.of());
        controller.stream("data-agent", ordinary, authentication)
                .collectList()
                .block(java.time.Duration.ofSeconds(5));
        assertThat(seen).containsExactly(true, false);
    }

    @Test
    void dashboardStreamCarriesTheAdmittedGenerationToNativeToolContext() {
        var boards = mock(io.agentscope.dataagent.dataset.DashboardService.class);
        var asset = mock(io.agentscope.dataagent.dataset.DashboardService.Asset.class);
        when(asset.groupId()).thenReturn("g1");
        when(boards.requireDraft("alice", "board")).thenReturn(asset);
        controller.configureDashboards(boards);
        when(toolBus.subscribeRequest(anyString())).thenReturn(Flux.empty());
        when(channel.dispatchStream(any()))
                .thenReturn(Flux.just(new TextBlockDeltaEvent("reply", "block", "answer")));
        var bound = new io.agentscope.dataagent.dataset.DashboardTurn("board", "generation");
        controller.stream(
                        "dashboard-agent",
                        new ChatController.ChatRequest("改为折线", "board", List.of("g1"), false),
                        authentication)
                .contextWrite(
                        ctx -> ctx.put(io.agentscope.dataagent.dataset.DashboardTurn.class, bound))
                .collectList()
                .block(java.time.Duration.ofSeconds(5));
        var request =
                org.mockito.ArgumentCaptor.forClass(
                        io.agentscope.harness.agent.gateway.channel.InboundMessage.class);
        verify(channel).dispatchStream(request.capture());
        assertThat(
                        request.getValue()
                                .runtimeContext()
                                .get(io.agentscope.dataagent.dataset.DashboardTurn.class))
                .isSameAs(bound);
    }

    @Test
    void streamingDoneEchoesTheInboundRequestId() throws Exception {
        when(toolBus.subscribeRequest(anyString())).thenReturn(Flux.empty());
        when(channel.dispatchStream(any()))
                .thenReturn(Flux.just(new TextBlockDeltaEvent("reply", "block", "answer")));
        var frames =
                controller.stream(
                                "data-agent",
                                new ChatController.ChatRequest(
                                        "普通问题", "conversation", List.of(), false),
                                authentication)
                        .collectList()
                        .block(java.time.Duration.ofSeconds(5));

        var request =
                org.mockito.ArgumentCaptor.forClass(
                        io.agentscope.harness.agent.gateway.channel.InboundMessage.class);
        verify(channel).dispatchStream(request.capture());
        String requestId =
                request.getValue().runtimeContext().get(ToolEventBus.REQUEST_ID_CONTEXT_KEY);
        assertThat(requestId).isNotBlank();
        var reply =
                frames.stream()
                        .filter(
                                frame ->
                                        "token".equals(frame.event())
                                                || "done".equals(frame.event()))
                        .toList();
        assertThat(reply).extracting(ServerSentEvent::event).containsExactly("token", "done");
        var done = new ObjectMapper().readTree(reply.get(1).data());
        assertThat(done.path("requestId").asText()).isEqualTo(requestId);
        assertThat(done.path("sessionKey").asText()).isEqualTo("conversation");
    }

    @Test
    void ordinaryChatDoesNotExpandToUserKnowledgeBases() {
        assertThat(controller.resolveGroupScope("alice", "data-agent", "plain", null, false))
                .isEmpty();
        verify(groupService).queryGroups("alice", List.of());
        verify(groupService, never()).listGroups(anyString());
    }

    @Test
    void unauthorizedSendCannotConsumeQuestionCapacity() {
        var capacity = mock(io.agentscope.dataagent.web.chat.ChatCapacity.class);
        org.springframework.test.util.ReflectionTestUtils.setField(
                controller, "chatCapacity", capacity);
        when(guard.require(
                        "alice",
                        "data-agent",
                        io.agentscope.dataagent.web.share.AgentAclService.Tier.RUN))
                .thenThrow(new ResponseStatusException(HttpStatus.FORBIDDEN));
        reactor.test.StepVerifier.create(
                        controller.send(
                                "data-agent",
                                new ChatController.ChatRequest(
                                        "问题", "conversation", List.of(), false),
                                authentication))
                .expectErrorSatisfies(
                        error ->
                                assertThat(error)
                                        .isInstanceOfSatisfying(
                                                ResponseStatusException.class,
                                                status ->
                                                        assertThat(status.getStatusCode())
                                                                .isEqualTo(HttpStatus.FORBIDDEN)))
                .verify();
        org.mockito.Mockito.verifyNoInteractions(capacity);
    }

    @Test
    void normalChatAcceptsOneGroupAndRejectsMultipleGroups() {
        when(groupService.queryGroups("alice", List.of("g1")))
                .thenReturn(List.of(new DatasetGroupEntity("g1", "bob", "共享库", null)));
        assertThat(
                        controller.resolveGroupScope(
                                "alice", "data-agent", "single", List.of("g1", "g1"), false))
                .containsExactly("g1");
        assertThatThrownBy(
                        () ->
                                controller.resolveGroupScope(
                                        "alice", "data-agent", "multi", List.of("g1", "g2"), false))
                .isInstanceOf(DatasetException.class)
                .hasMessageContaining("单知识库");
        verify(groupService, never()).getGroup(anyString(), anyString());
    }

    @Test
    void allGroupsIsRejectedWithoutExpandingAuthorization() {
        assertThatThrownBy(
                        () ->
                                controller.resolveGroupScope(
                                        "alice", "data-agent", "all", null, true))
                .isInstanceOf(DatasetException.class);
        assertThatThrownBy(
                        () ->
                                controller.resolveGroupScope(
                                        "alice", "data-agent", "all", List.of("g1"), true))
                .isInstanceOf(DatasetException.class);
        verify(groupService, never()).listGroups(anyString());
    }

    @Test
    void continuationPreservesOneLibraryAndRequiresReselectionForOldMultiScopes() {
        when(conversationScopes.get("alice", "single")).thenReturn(List.of("g1"));
        when(conversationScopes.get("alice", "old-multi")).thenReturn(List.of("g2", "g1"));
        when(groupService.queryGroups("alice", List.of("g1")))
                .thenReturn(List.of(new DatasetGroupEntity("g1", "alice", "一", null)));
        assertThat(controller.resolveGroupScope("alice", "data-agent", "single", null, false))
                .containsExactly("g1");
        assertThatThrownBy(
                        () ->
                                controller.resolveGroupScope(
                                        "alice", "data-agent", "old-multi", null, false))
                .isInstanceOf(DatasetException.class)
                .hasMessageContaining("重新选择");
        assertThat(
                        controller.resolveGroupScope(
                                "alice", "data-agent", "old-multi", List.of(), false))
                .isEmpty();
    }

    @Test
    void plainConversationCanSelectKnowledgeBasesAndRevokedSelectionFails() {
        when(conversationScopes.get("alice", "plain")).thenReturn(List.of());
        when(groupService.queryGroups("alice", List.of("g1")))
                .thenReturn(List.of(new DatasetGroupEntity("g1", "alice", "KB", null)));
        assertThat(
                        controller.resolveGroupScope(
                                "alice", "data-agent", "plain", List.of("g1"), false))
                .containsExactly("g1");
        when(groupService.queryGroups("alice", List.of("g1")))
                .thenThrow(new DatasetException("知识库不存在或未授权", 404));
        assertThatThrownBy(
                        () ->
                                controller.resolveGroupScope(
                                        "alice", "data-agent", "new", List.of("g1"), false))
                .isInstanceOf(DatasetException.class);
    }

    @Test
    void scopeIsNotSavedUntilTurnAcceptanceAndRevocationBeforeAcceptanceIsRejected() {
        var g1 = new DatasetGroupEntity("g1", "alice", "销售库", null);
        when(groupService.queryGroups("alice", List.of("g1"))).thenReturn(List.of(g1));
        when(catalogService.resolveGatewayAgentId("alice", "data-agent")).thenReturn("data-agent");
        Msg message = Msg.builder().role(MsgRole.USER).textContent("问题").build();
        var preparation =
                new io.agentscope.dataagent.web.chat.ChatTurnPreparation(
                        conversationScopes, groupService, catalogService);
        var inbound =
                preparation.buildInbound(
                        "alice",
                        "data-agent",
                        List.of(message),
                        "conv",
                        List.of("g1"),
                        false,
                        "req",
                        ignored -> {});
        verify(conversationScopes, never()).putSelection(anyString(), anyString(), any());
        verify(groupService, never()).recordAcceptedQuestion(anyString());
        inbound.runtimeContext().get(io.agentscope.dataagent.dataset.ChatTurnScope.class).accept();
        verify(conversationScopes).putSelection(eq("alice"), eq("conv"), any());
        verify(conversationScopes).putSelection(eq("alice"), eq("turn:" + message.getId()), any());
        var queued =
                preparation.buildInbound(
                        "alice",
                        "data-agent",
                        ChatController.shapeInboundMessages("追问"),
                        "conv",
                        List.of("g1"),
                        false,
                        "queued",
                        ignored -> {});
        when(groupService.queryGroups("alice", List.of("g1")))
                .thenThrow(new DatasetException("已撤权", 404));
        assertThatThrownBy(
                        () ->
                                queued.runtimeContext()
                                        .get(io.agentscope.dataagent.dataset.ChatTurnScope.class)
                                        .accept())
                .isInstanceOf(DatasetException.class);
        verify(conversationScopes, org.mockito.Mockito.times(1))
                .putSelection(eq("alice"), eq("conv"), any());
        verify(groupService).recordAcceptedQuestion("g1");
    }

    @Test
    void countsEachAcceptedQuestionOnceIncludingFollowUpsButNotPlainChatOrConfirmations() {
        var preparation =
                new io.agentscope.dataagent.web.chat.ChatTurnPreparation(
                        conversationScopes, groupService, catalogService);
        when(groupService.queryGroups("alice", List.of("g1")))
                .thenReturn(List.of(new DatasetGroupEntity("g1", "alice", "KB", null)));
        when(catalogService.resolveGatewayAgentId("alice", "data-agent")).thenReturn("data-agent");
        var scope = io.agentscope.dataagent.dataset.ChatTurnScope.class;
        for (String question : List.of("本月销量", "上个月呢")) {
            var turn =
                    preparation
                            .buildInbound(
                                    "alice",
                                    "data-agent",
                                    ChatController.shapeInboundMessages(question),
                                    "conv",
                                    List.of("g1"),
                                    false,
                                    null,
                                    ignored -> {})
                            .runtimeContext()
                            .get(scope);
            turn.accept();
            turn.accept();
        }
        preparation
                .buildInbound(
                        "alice",
                        "data-agent",
                        ChatController.shapeInboundMessages("你好"),
                        "plain",
                        List.of(),
                        false,
                        null,
                        ignored -> {})
                .runtimeContext()
                .get(scope)
                .accept();
        var confirmation =
                Msg.builder()
                        .role(MsgRole.USER)
                        .textContent("[confirm]")
                        .metadata(java.util.Map.of(Msg.METADATA_CONFIRM_RESULTS, List.of()))
                        .build();
        preparation
                .buildInbound(
                        "alice",
                        "data-agent",
                        List.of(confirmation),
                        "conv",
                        List.of("g1"),
                        false,
                        null,
                        ignored -> {})
                .runtimeContext()
                .get(scope)
                .accept();
        verify(groupService, org.mockito.Mockito.times(2)).recordAcceptedQuestion("g1");
    }

    @Test
    void explicitSingleSelectionStillRechecksRevocationEachTurn() {
        var g1 = new DatasetGroupEntity("g1", "alice", "一", null);
        when(groupService.queryGroups("alice", List.of("g1")))
                .thenReturn(List.of(g1))
                .thenThrow(new DatasetException("已撤权", 404));
        assertThat(controller.resolveGroupScope("alice", "data-agent", "one", List.of("g1"), false))
                .containsExactly("g1");
        assertThatThrownBy(
                        () ->
                                controller.resolveGroupScope(
                                        "alice", "data-agent", "one", List.of("g1"), false))
                .isInstanceOf(DatasetException.class);
        verify(groupService, never()).listGroups(anyString());
    }

    @Test
    void modelingConversationStillCannotSwitchItsKnowledgeBase() {
        when(conversationScopes.get("alice", "model")).thenReturn(List.of("g1"));
        assertThatThrownBy(
                        () ->
                                controller.resolveGroupScope(
                                        "alice", MODELING_AGENT_ID, "model", List.of("g2"), false))
                .isInstanceOf(DatasetException.class);
    }

    @Test
    void acceptsExistingTrialAndAssetQuestionIdFormatsOnlyForScopedCoachTurns() {
        var trial = ModelingTurnPurpose.request("coach", "q-mikgsh5a-1");
        var asset = ModelingTurnPurpose.request("coach", "q-asset-mikgsh5a-2");
        assertThat(trial.questionId()).isEqualTo("q-mikgsh5a-1");
        assertThat(asset.proposalQuestions(java.util.List.of("other")))
                .containsExactly("q-asset-mikgsh5a-2");
        assertThatThrownBy(() -> ModelingTurnPurpose.request("question", "q-mikgsh5a-1"))
                .isInstanceOf(DatasetException.class);
        assertThatThrownBy(() -> ModelingTurnPurpose.request("coach", "../q-mikgsh5a-1"))
                .isInstanceOf(DatasetException.class);
    }

    @Test
    void scopedQuestionContextBelongsToItsTurnWhileAnotherTurnIsPrepared() {
        var preparation =
                new io.agentscope.dataagent.web.chat.ChatTurnPreparation(
                        conversationScopes, groupService, catalogService);
        var agent = MODELING_AGENT_ID;
        when(groupService.queryGroups("alice", List.of("g1")))
                .thenReturn(List.of(new DatasetGroupEntity("g1", "alice", "KB", null)));
        when(catalogService.resolveGatewayAgentId("alice", agent)).thenReturn(agent);
        var message = Msg.builder().role(MsgRole.USER).textContent("修正这道题的条件").build();
        var scoped =
                io.agentscope.dataagent.dataset.ModelingTurnPurpose.request("coach", "q-coach-one");
        var ordinary = io.agentscope.dataagent.dataset.ModelingTurnPurpose.request(null, null);
        var first =
                preparation.buildInbound(
                        "alice",
                        agent,
                        List.of(message),
                        "conv",
                        List.of("g1"),
                        false,
                        "first",
                        ignored -> {},
                        scoped);
        var second =
                preparation.buildInbound(
                        "alice",
                        agent,
                        List.of(message),
                        "conv",
                        List.of("g1"),
                        false,
                        "second",
                        ignored -> {},
                        ordinary);
        var type = io.agentscope.dataagent.dataset.ModelingTurnPurpose.class;
        assertThat(first.runtimeContext().get(type)).isEqualTo(scoped);
        assertThat(second.runtimeContext().get(type)).isNull();
        verify(conversationScopes, never()).putModelingTurn(anyString(), anyString(), any());
        first.runtimeContext().get(io.agentscope.dataagent.dataset.ChatTurnScope.class).accept();
        verify(conversationScopes).putModelingTurn("alice", "conv", scoped);
        second.runtimeContext().get(io.agentscope.dataagent.dataset.ChatTurnScope.class).accept();
        verify(conversationScopes).putModelingTurn("alice", "conv", ordinary);
        verify(groupService, never()).recordAcceptedQuestion(anyString());
    }

    @Test
    void modelingRejectsNoneMultipleAndAllButAllowsOneManagedGroup() {
        for (List<String> ids : List.of(List.<String>of(), List.of("g1", "g2"))) {
            assertThatThrownBy(
                            () ->
                                    controller.resolveGroupScope(
                                            "alice", MODELING_AGENT_ID, "model", ids, false))
                    .isInstanceOf(DatasetException.class);
        }
        assertThatThrownBy(
                        () ->
                                controller.resolveGroupScope(
                                        "alice", MODELING_AGENT_ID, "model", null, true))
                .isInstanceOf(DatasetException.class);
        when(groupService.queryGroups("alice", List.of("g1")))
                .thenReturn(List.of(new DatasetGroupEntity("g1", "alice", "KB", null)));
        assertThat(
                        controller.resolveGroupScope(
                                "alice", MODELING_AGENT_ID, "model", List.of("g1"), false))
                .containsExactly("g1");
        verify(groupService).getGroup("alice", "g1");
    }

    @Test
    void confirmationEventIsExposedAsHitlRequestFrame() throws Exception {
        ToolUseBlock tool =
                ToolUseBlock.builder()
                        .id("call-1")
                        .name("decide_relation")
                        .input(Map.of("relation_id", "r1", "action", "CONFIRM"))
                        .state(ToolCallState.ASKING)
                        .build();

        ServerSentEvent<String> frame =
                controller
                        .toAgentFrame(new RequireUserConfirmEvent("reply-1", List.of(tool)))
                        .block();
        JsonNode payload = new ObjectMapper().readTree(frame.data());

        assertThat(frame.event()).isEqualTo("hitl_request");
        assertThat(payload.path("type").asText()).isEqualTo("hitl_request");
        assertThat(payload.path("replyId").asText()).isEqualTo("reply-1");
        assertThat(payload.path("toolCalls").get(0).path("id").asText()).isEqualTo("call-1");
        assertThat(payload.path("toolCalls").get(0).path("name").asText())
                .isEqualTo("decide_relation");
        assertThat(payload.path("toolCalls").get(0).path("input").path("relation_id").asText())
                .isEqualTo("r1");
    }

    /** The first piece of a call may be empty, and the ones after it need not name the tool. */
    @Test
    void chartsOfAnOutlineAreAnnouncedWhileItIsWritten() throws Exception {
        var outline =
                new io.agentscope.dataagent.dataset.dataease.DataEaseOutlineProgress(
                        new ObjectMapper());
        var start =
                new io.agentscope.core.event.ToolCallStartEvent(
                        "r", "call-1", "de_propose_outline");
        assertThat(controller.toAgentFrame(start, outline).collectList().block()).isEmpty();
        assertThat(
                        controller
                                .toAgentFrame(
                                        new io.agentscope.core.event.ModelCallStartEvent("r"),
                                        outline)
                                .blockFirst()
                                .data())
                .contains("thinking");
        var piece =
                new io.agentscope.core.event.ToolCallDeltaEvent(
                        "r",
                        "call-1",
                        "__fragment__",
                        "{\"outline\":{\"charts\":[{\"type\":\"line\",\"title\":\"趋势\",\"dataset\":\"日志\"}");
        var frames = controller.toAgentFrame(piece, outline).collectList().block();
        assertThat(frames).hasSize(1);
        assertThat(frames.get(0).event()).isEqualTo("tool_progress");
        JsonNode payload = new ObjectMapper().readTree(frames.get(0).data());
        assertThat(payload.path("type").asText()).isEqualTo("tool_progress");
        assertThat(payload.path("toolCallId").asText()).isEqualTo("call-1");
        assertThat(payload.path("chart").path("title").asText()).isEqualTo("趋势");
        // Other assistants' calls stay as quiet as before.
        assertThat(controller.toAgentFrame(piece, null).collectList().block()).isEmpty();
    }

    @Test
    void currentSessionRestoresPersistedAskingTool() {
        RouteResult route = mock(RouteResult.class);
        MsgContext context = mock(MsgContext.class);
        when(channel.previewRoute(any())).thenReturn(route);
        when(route.context()).thenReturn(context);
        when(context.canonicalKey()).thenReturn("gate-1");
        when(gateway.findMainSessionKey("alice", "gate-1")).thenReturn("storage-key");
        when(sessions.getSession("storage-key"))
                .thenReturn(
                        java.util.Optional.of(
                                new SessionEntry(
                                        "storage-key",
                                        "modeling-gateway",
                                        "runtime-session",
                                        null,
                                        SessionKind.MAIN,
                                        null,
                                        0,
                                        1L,
                                        1L,
                                        null,
                                        null,
                                        "gate-1",
                                        "alice")));
        when(catalogService.resolveGatewayAgentId("alice", MODELING_AGENT_ID))
                .thenReturn("modeling-gateway");

        ToolUseBlock tool =
                ToolUseBlock.builder()
                        .id("call-pending")
                        .name("decide_relation")
                        .input(Map.of("relation_id", "r1", "action", "CONFIRM"))
                        .state(ToolCallState.ASKING)
                        .build();
        AgentState state =
                AgentState.builder()
                        .sessionId("runtime-session")
                        .replyId("reply-pending")
                        .addMessage(Msg.builder().role(MsgRole.ASSISTANT).content(tool).build())
                        .build();
        HarnessAgent agent = mock(HarnessAgent.class);
        ReActAgent delegate = mock(ReActAgent.class);
        when(gateway.findAgent("modeling-gateway")).thenReturn(agent);
        when(agent.getDelegate()).thenReturn(delegate);
        when(delegate.getAgentState("alice", "runtime-session")).thenReturn(state);

        ChatController.CurrentSessionResponse response =
                controller.currentSession(MODELING_AGENT_ID, "modeling-g1", authentication).block();

        assertThat(response).isNotNull();
        assertThat(response.sessionKey()).isEqualTo("modeling-g1");
        assertThat(response.exists()).isTrue();
        assertThat(response.pendingReplyId()).isEqualTo("reply-pending");
        assertThat(response.pendingToolCalls())
                .singleElement()
                .satisfies(
                        call -> {
                            assertThat(call.get("id")).isEqualTo("call-pending");
                            assertThat(call.get("name")).isEqualTo("decide_relation");
                            assertThat(call.get("input")).isEqualTo(tool.getInput());
                        });
        state.contextMutable()
                .add(
                        Msg.builder()
                                .role(MsgRole.TOOL)
                                .content(
                                        io.agentscope.core.message.ToolResultBlock.text(
                                                        "Permission denied by user")
                                                .withIdAndName(tool.getId(), tool.getName())
                                                .withState(
                                                        io.agentscope.core.message.ToolResultState
                                                                .DENIED))
                                .build());
        ChatController.CurrentSessionResponse resolved =
                controller.currentSession(MODELING_AGENT_ID, "modeling-g1", authentication).block();
        assertThat(resolved.pendingReplyId()).isNull();
        assertThat(resolved.pendingToolCalls()).isEmpty();
    }

    @Test
    void confirmationRejectsNullGroupIdAsBadRequest() {
        ChatController.ModelingConfirmRequest request =
                new ChatController.ModelingConfirmRequest(
                        "modeling-g1",
                        Arrays.asList("g1", null),
                        "reply-1",
                        "call-1",
                        "decide_relation",
                        true,
                        null);

        assertThatThrownBy(
                        () ->
                                controller.confirmModeling(
                                        MODELING_AGENT_ID, request, authentication))
                .isInstanceOfSatisfying(
                        ResponseStatusException.class,
                        ex -> assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
    }

    @Test
    void confirmationRejectsOversizedFeedbackAndFeedbackOnApproval() {
        for (ChatController.ModelingConfirmRequest request :
                List.of(
                        new ChatController.ModelingConfirmRequest(
                                "modeling-g1",
                                List.of("g1"),
                                "reply-1",
                                "call-1",
                                "write_file",
                                false,
                                null,
                                "x".repeat(4001)),
                        new ChatController.ModelingConfirmRequest(
                                "modeling-g1",
                                List.of("g1"),
                                "reply-1",
                                "call-1",
                                "write_file",
                                true,
                                null,
                                "请修正"))) {
            assertThatThrownBy(
                            () ->
                                    controller.confirmModeling(
                                            MODELING_AGENT_ID, request, authentication))
                    .isInstanceOfSatisfying(
                            ResponseStatusException.class,
                            ex -> assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
        }
    }

    @Test
    void confirmationRejectsChangedKnowledgeBaseScope() {
        when(conversationScopes.get("alice", "modeling-g1")).thenReturn(List.of("g1"));
        ChatController.ModelingConfirmRequest request =
                new ChatController.ModelingConfirmRequest(
                        "modeling-g1",
                        List.of("g2"),
                        "reply-1",
                        "call-1",
                        "decide_relation",
                        true,
                        null);

        assertThatThrownBy(
                        () ->
                                controller.confirmModeling(
                                        MODELING_AGENT_ID, request, authentication))
                .isInstanceOfSatisfying(
                        ResponseStatusException.class,
                        ex -> assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
    }
}
