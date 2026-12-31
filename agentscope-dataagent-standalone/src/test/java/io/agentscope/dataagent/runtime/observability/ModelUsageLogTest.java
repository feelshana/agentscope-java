package io.agentscope.dataagent.runtime.observability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.ToolResultMessage;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.middleware.AgentInput;
import io.agentscope.core.middleware.ModelCallInput;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import io.agentscope.core.model.ToolSchema;
import io.agentscope.dataagent.runtime.context.InvocationContextKeys;
import io.agentscope.dataagent.runtime.model.ModelServiceRegistry;
import io.agentscope.dataagent.runtime.model.SwitchingModel;
import io.agentscope.extensions.model.openai.dto.OpenAIResponse;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import reactor.core.publisher.Flux;

class ModelUsageLogTest {
    private final ObjectMapper json = new ObjectMapper();
    private final ModelUsageFormatter formatter = new ModelUsageFormatter();
    private final Logger logger = (Logger) LoggerFactory.getLogger("EXECUTION_TIMING");
    private final LinkedBlockingQueue<String> rows = new LinkedBlockingQueue<>();
    private final AppenderBase<ILoggingEvent> recorder =
            new AppenderBase<>() {
                @Override
                protected void append(ILoggingEvent event) {
                    String row = event.getFormattedMessage();
                    if (row.contains("\"phase\":\"model.usage\"")) rows.add(row);
                }
            };

    @BeforeEach
    void attach() {
        recorder.start();
        logger.addAppender(recorder);
    }

    @AfterEach
    void detach() {
        logger.detachAppender(recorder);
        recorder.stop();
    }

    private ChatResponse parse(String data) throws Exception {
        return formatter.parseResponse(json.readValue(data, OpenAIResponse.class), Instant.now());
    }

    private JsonNode result() throws Exception {
        String row = rows.poll(3, TimeUnit.SECONDS);
        assertThat(row).isNotNull().doesNotContain("fixture-secret", "reasoning_content", "SELECT");
        return json.readTree(row);
    }

    @Test
    void streamingCallCorrelatesLateCumulativeUsageWithThePinnedModel() throws Exception {
        ChatResponse first =
                parse(
                        """
                        {"object":"chat.completion.chunk","choices":[{"index":0,
                        "delta":{"reasoning_content":"fixture-secret"}}],
                        "usage":{"prompt_tokens":21,"completion_tokens":1}}
                        """);
        ChatResponse finish =
                parse(
                        """
                        {"object":"chat.completion.chunk","choices":[{"index":0,
                        "finish_reason":"tool_calls","delta":{}}]}
                        """);
        ChatResponse last =
                parse(
                        """
                        {"object":"chat.completion.chunk","choices":[],
                        "usage":{"completion_tokens":35,"completion_tokens_details":{"reasoning_tokens":11}}}
                        """);
        var model = mock(Model.class);
        when(model.stream(any(), any(), any())).thenReturn(Flux.just(first, finish, last));
        var registry = mock(ModelServiceRegistry.class);
        var config = GenerateOptions.builder().apiKey("fixture-secret").stream(true).build();
        when(registry.capture(any()))
                .thenReturn(
                        new ModelServiceRegistry.Snapshot(
                                "svc", 5, "fixture-secret", model, config));
        var switching = new SwitchingModel(registry, model);
        var ctx =
                RuntimeContext.builder()
                        .userId("fixture-secret")
                        .sessionId("s1")
                        .put(InvocationContextKeys.REQUEST_ID, "req1")
                        .put(InvocationContextKeys.AGENT_ID, "dashboard-agent")
                        .build();
        var options = GenerateOptions.builder().maxTokens(32768).build();
        var request = Msg.builder().role(MsgRole.USER).textContent("改标题").build();
        var messages =
                List.of(
                        Msg.builder().role(MsgRole.SYSTEM).textContent("规则").build(),
                        Msg.builder().role(MsgRole.USER).textContent("旧").build(),
                        new ToolResultMessage("past", "read_file", "历史结果"),
                        Msg.builder()
                                .role(MsgRole.ASSISTANT)
                                .metadata(Map.of(Msg.METADATA_SYNTHETIC, true))
                                .textContent("引用")
                                .build(),
                        request,
                        Msg.builder()
                                .role(MsgRole.ASSISTANT)
                                .content(new ToolUseBlock("one", "edit", Map.of("k", "值")))
                                .build(),
                        new ToolResultMessage("one", "edit", "SELECT fixture-secret"),
                        Msg.builder().role(MsgRole.USER).textContent("提醒").build(),
                        Msg.builder().role(MsgRole.SYSTEM).textContent("中文").build());
        var tool =
                ToolSchema.builder()
                        .name("edit")
                        .description("编辑")
                        .parameters(Map.of("enum", List.of("甲", "乙")))
                        .build();
        var in = new ModelCallInput(messages, List.of(tool), options, switching);
        var timing = new ExecutionTimingMiddleware();
        timing.onAgent(
                        null,
                        ctx,
                        new AgentInput(List.of(request)),
                        ignored ->
                                timing.onModelCall(
                                        null,
                                        ctx,
                                        in,
                                        i ->
                                                i.model().stream(
                                                                i.messages(),
                                                                i.tools(),
                                                                i.options())
                                                        .thenMany(Flux.<AgentEvent>empty())))
                .blockLast();
        var record = result();
        assertThat(record.path("traceId").asText()).isNotEmpty();
        assertThat(record.path("requestId").asText()).isEqualTo("req1");
        assertThat(record.path("callId").asText()).isEqualTo("model-1");
        assertThat(record.path("agentId").asText()).isEqualTo("dashboard-agent");
        assertThat(record.path("modelServiceId").asText()).isEqualTo("svc");
        assertThat(record.path("modelRevision").asLong()).isEqualTo(5);
        assertThat(record.path("maxOutputTokens").asInt()).isEqualTo(32768);
        assertThat(record.path("inputTokens").asInt()).isEqualTo(21);
        assertThat(record.get("contextChars"))
                .isEqualTo(
                        json.readTree(
                                """
                                {"system":4,"history":7,"user":5,"assistant":6,"toolResult":21,"toolSchema":12}
                                """));
        assertThat(record.path("outputTokens").asInt()).isEqualTo(35);
        assertThat(record.path("reasoningTokens").asInt()).isEqualTo(11);
        assertThat(record.path("thinkingReceived").asBoolean()).isTrue();
        assertThat(record.path("finishReason").asText()).isEqualTo("tool_calls");
        assertThat(record.path("firstChunkMs").asLong(-1))
                .isBetween(0L, record.path("durationMs").asLong());
        assertThat(record.path("status").asText()).isEqualTo("ON_COMPLETE");
        assertThat(rows).isEmpty();
    }

    @Test
    void directNonStreamingCallKeepsZeroSeparateFromMissingAndDropsUntrustedReasons()
            throws Exception {
        var withZero =
                parse(
                        """
                        {"object":"chat.completion","choices":[{"index":0,
                        "message":{"role":"assistant","content":"SELECT fixture-secret"},
                        "finish_reason":"stop"}],
                        "usage":{"completion_tokens":6,"completion_tokens_details":{"reasoning_tokens":0}}}
                        """);
        var missing =
                parse(
                        """
                        {"object":"chat.completion","choices":[{"index":0,
                        "message":{"role":"assistant","content":"fixture-secret"},
                        "finish_reason":"fixture-secret"}]}
                        """);
        var model = mock(Model.class);
        when(model.stream(any(), any(), any()))
                .thenReturn(Flux.just(withZero))
                .thenReturn(Flux.just(missing));
        var registry = mock(ModelServiceRegistry.class);
        when(registry.capture(any()))
                .thenReturn(new ModelServiceRegistry.Snapshot(null, 0, "startup", model, null));
        var helper = SwitchingModel.forCall(new SwitchingModel(registry, model), null);
        var messages = new ArrayList<Msg>();
        messages.add(Msg.builder().role(MsgRole.USER).textContent("A").build());
        var source = helper.stream(messages, List.of(), null);
        assertThat(source.blockLast()).isSameAs(withZero);
        messages.add(Msg.builder().role(MsgRole.USER).textContent("问答").build());
        assertThat(source.blockLast()).isSameAs(missing);
        var one = result();
        var two = result();
        assertThat(one.path("contextChars").path("user").asInt()).isEqualTo(1);
        assertThat(two.path("contextChars").path("history").asInt()).isEqualTo(1);
        assertThat(two.path("contextChars").path("user").asInt()).isEqualTo(2);
        assertThat(one.get("inputTokens").isNull()).isTrue();
        assertThat(one.get("outputTokens").asInt()).isEqualTo(6);
        assertThat(one.get("reasoningTokens").asInt(-1)).isZero();
        assertThat(one.get("finishReason").asText()).isEqualTo("stop");
        assertThat(two.get("finishReason").asText()).isEqualTo("other");
        assertThat(two.get("reasoningTokens").isNull()).isTrue();
        assertThat(two.get("outputTokens").isNull()).isTrue();
        assertThat(two.get("agentId").isNull()).isTrue();
        assertThat(one.get("callId")).isNotEqualTo(two.get("callId"));
        assertThat(rows).isEmpty();
    }

    @Test
    void unavailableInputMetadataDoesNotSuppressUsageOrBreakTheStream() throws Exception {
        var unreadable = mock(Msg.class);
        when(unreadable.getContent()).thenThrow(new IllegalStateException("fixture-secret"));
        var chunk = ChatResponse.builder().finishReason("stop").build();
        var stream =
                ModelUsageLog.observe(
                        null, "svc", 3, null, List.of(unreadable), null, () -> Flux.just(chunk));
        assertThat(stream.blockLast()).isSameAs(chunk);
        var row = result();
        assertThat(row.get("contextChars").isNull()).isTrue();
        assertThat(row.get("finishReason").asText()).isEqualTo("stop");
    }

    @Test
    void cancellationAndSynchronousErrorsHaveExactlyOneTerminalRecordEach() throws Exception {
        var original = new IllegalStateException("fixture-secret");
        var failure =
                ModelUsageLog.observe(
                        null,
                        "svc",
                        3,
                        null,
                        () -> {
                            throw original;
                        });
        assertThatThrownBy(failure::blockLast).isSameAs(original);
        var failed = result();
        assertThat(failed.path("status").asText()).isEqualTo("ON_ERROR");
        assertThat(failed.path("errorKind").asText()).isEqualTo("other");
        assertThat(failed.get("firstChunkMs").isNull()).isTrue();
        var timeout = new java.net.http.HttpTimeoutException("fixture-secret");
        var wrapped = new IllegalStateException(timeout);
        var timedOut = ModelUsageLog.observe(null, "svc", 3, null, () -> Flux.error(wrapped));
        assertThatThrownBy(timedOut::blockLast).isSameAs(wrapped);
        assertThat(result().path("errorKind").asText()).isEqualTo("timeout");
        var chunk = ChatResponse.builder().finishReason("length").build();
        ModelUsageLog.observe(null, "svc", 4, null, () -> Flux.just(chunk).concatWith(Flux.never()))
                .take(1)
                .blockLast();
        var cancelled = result();
        assertThat(cancelled.path("status").asText()).isEqualTo("CANCEL");
        assertThat(cancelled.path("finishReason").asText()).isEqualTo("length");
        assertThat(cancelled.get("reasoningTokens").isNull()).isTrue();
        assertThat(rows).isEmpty();
    }
}
