package io.agentscope.dataagent.runtime.observability;

import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.ThinkingBlock;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.ToolSchema;
import io.agentscope.dataagent.runtime.context.InvocationContextKeys;
import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;
import reactor.core.publisher.Flux;
import reactor.core.publisher.SignalType;

/** One terminal record per actual model subscription, including calls outside the agent loop. */
public final class ModelUsageLog {
    public record Call(RuntimeContext context, String id, String userMsgId) {
        public Call(RuntimeContext context, String id) {
            this(context, id, null);
        }
    }

    private final long start = System.nanoTime();
    private final ModelInputChars contextChars;
    private volatile Long firstChunkMs;
    private volatile Integer input;
    private volatile Integer output;
    private volatile Integer reasoning;
    private volatile boolean thinking;
    private volatile String finish;
    private volatile String errorKind;

    private ModelUsageLog(Call call, List<Msg> messages, List<ToolSchema> tools) {
        ModelInputChars counts = null;
        try {
            counts =
                    ModelInputChars.measure(
                            messages, tools, call == null ? null : call.userMsgId());
        } catch (RuntimeException ignored) {
            // Unavailable input metadata must not change the call or hide provider usage.
        }
        contextChars = counts;
    }

    public static Flux<ChatResponse> observe(
            Call call,
            String serviceId,
            long revision,
            GenerateOptions options,
            Supplier<Flux<ChatResponse>> source) {
        return observe(call, serviceId, revision, options, null, null, source);
    }

    public static Flux<ChatResponse> observe(
            Call call,
            String serviceId,
            long revision,
            GenerateOptions options,
            List<Msg> messages,
            List<ToolSchema> tools,
            Supplier<Flux<ChatResponse>> source) {
        return Flux.defer(
                () -> {
                    ModelUsageLog log = new ModelUsageLog(call, messages, tools);
                    return Flux.defer(source)
                            .doOnNext(log::chunk)
                            .doOnError(log::failed)
                            .doFinally(s -> log.end(call, serviceId, revision, options, s));
                });
    }

    private void chunk(ChatResponse chunk) {
        try {
            if (firstChunkMs == null) firstChunkMs = (System.nanoTime() - start) / 1_000_000;
            if (chunk.getFinishReason() != null) finish = reason(chunk.getFinishReason());
            // Providers can report cumulative usage repeatedly, including after the finish chunk.
            if (chunk instanceof ModelUsageFormatter.Reported reported) {
                if (reported.input != null) input = reported.input;
                if (reported.output != null) output = reported.output;
                if (reported.reasoning != null) reasoning = reported.reasoning;
            } else if (chunk.getUsage() != null) {
                input = chunk.getUsage().getInputTokens();
                output = chunk.getUsage().getOutputTokens();
            }
            if (!thinking && chunk.getContent() != null) {
                for (var block : chunk.getContent()) {
                    if (block instanceof ThinkingBlock t && !t.getThinking().isBlank()) {
                        thinking = true;
                        break;
                    }
                }
            }
        } catch (RuntimeException ignored) {
            // Optional telemetry must not affect the stream.
        }
    }

    private void failed(Throwable error) {
        errorKind = "other";
        // Inspect only exception types. Providers may echo sensitive data in their messages.
        try {
            for (int i = 0; i < 12 && error != null; i++, error = error.getCause()) {
                if (error instanceof TimeoutException
                        || error instanceof HttpTimeoutException
                        || error instanceof SocketTimeoutException) {
                    errorKind = "timeout";
                    return;
                }
            }
        } catch (RuntimeException ignored) {
            // Always propagate the provider's original error.
        }
    }

    static String reason(String raw) {
        if (raw == null) return null;
        return switch (raw) {
            case "stop",
                    "length",
                    "tool_calls",
                    "function_call",
                    "content_filter",
                    "error",
                    "insufficient_system_resource",
                    "end_turn",
                    "max_tokens",
                    "tool_use" ->
                    raw;
            default -> "other";
        };
    }

    private void end(
            Call call,
            String serviceId,
            long revision,
            GenerateOptions options,
            SignalType signal) {
        try {
            String id =
                    call != null && call.id() != null ? call.id() : "direct-" + UUID.randomUUID();
            RuntimeContext ctx = call == null ? null : call.context();
            Map<String, Object> fields = new LinkedHashMap<>();
            fields.put("agentId", ctx == null ? null : ctx.get(InvocationContextKeys.AGENT_ID));
            fields.put("modelServiceId", serviceId);
            fields.put("modelRevision", revision);
            fields.put("maxOutputTokens", options == null ? null : options.getMaxTokens());
            fields.put("inputTokens", input);
            fields.put("contextChars", contextChars);
            fields.put("outputTokens", output);
            fields.put("reasoningTokens", reasoning);
            fields.put("thinkingReceived", thinking);
            fields.put("firstChunkMs", firstChunkMs);
            fields.put("finishReason", finish);
            fields.put("errorKind", errorKind);
            ExecutionTimingMiddleware.record(ctx, "model.usage", id, start, signal.name(), fields);
        } catch (RuntimeException ignored) {
            // Do not retain provider errors or user content.
        }
    }
}
