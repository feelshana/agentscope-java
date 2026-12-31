package io.agentscope.dataagent.runtime.model;

import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ThinkingBlock;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import io.agentscope.core.model.ToolChoice;
import io.agentscope.core.model.ToolSchema;
import io.agentscope.dataagent.runtime.model.ModelServiceRegistry.Profile;
import io.agentscope.dataagent.runtime.model.ModelServiceRegistry.TestResult;
import io.agentscope.extensions.model.openai.dto.OpenAIResponse;
import io.agentscope.extensions.model.openai.formatter.OpenAIChatFormatter;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeoutException;
import reactor.core.publisher.Mono;

/** One formatter per probe. Only counts and flags survive the native response parser. */
final class ModelServiceProbe extends OpenAIChatFormatter {
    private final Metrics text = new Metrics();
    private final Metrics tool = new Metrics();
    private volatile Metrics current = text;

    @Override
    public ChatResponse parseResponse(OpenAIResponse response, Instant startTime) {
        var usage = response.getUsage();
        if (usage != null) {
            if (usage.getPromptTokens() != null) current.input = usage.getPromptTokens();
            if (usage.getCompletionTokens() != null) current.output = usage.getCompletionTokens();
            var details = usage.getCompletionTokensDetails();
            if (details != null && details.getReasoningTokens() != null)
                current.reasoning = details.getReasoningTokens();
        }
        return super.parseResponse(response, startTime);
    }

    Mono<TestResult> run(ManagedModelFactory factory, Profile profile, Integer limit) {
        long start = System.nanoTime();
        return Mono.defer(
                        () -> {
                            Model model = factory.create(profile, this);
                            var textRequest =
                                    Msg.builder()
                                            .role(MsgRole.USER)
                                            .textContent("这是一条无业务数据的连接测试，请只回复OK。")
                                            .build();
                            return model.stream(
                                            List.of(textRequest),
                                            List.of(),
                                            GenerateOptions.builder()
                                                    .maxTokens(limit == null ? 256 : limit)
                                                    .build())
                                    .doOnNext(response -> text.observe(response, limit != null))
                                    .then(
                                            Mono.defer(
                                                    () -> {
                                                        if (!text.valid)
                                                            return Mono.error(
                                                                    new InvalidResponse());
                                                        if (limit != null)
                                                            return Mono.just(
                                                                    "短请求返回成功，不能证明实际可输出该长度。");
                                                        current = tool;
                                                        return probeTool(model);
                                                    }));
                        })
                .timeout(Duration.ofSeconds(profile.timeoutSeconds() * (limit == null ? 2L : 1L)))
                .map(message -> result(profile, start, limit, true, message))
                .onErrorResume(
                        error ->
                                Mono.just(
                                        result(
                                                profile,
                                                start,
                                                limit,
                                                false,
                                                failureMessage(error))));
    }

    private static String failureMessage(Throwable error) {
        if (error instanceof TimeoutException) return "测试超时，请检查网络和超时配置。";
        if (error instanceof ShortProbeLimit) return "短测达到流式分片保护上限，无法确认参数支持情况，请检查思考配置后重试。";
        if (error instanceof TruncatedResponse) return "测试回复达到输出上限被截断，请检查思考配置后重试。";
        if (error instanceof InvalidResponse) return "未收到预期的短回复或工具调用，请检查模型兼容性。";
        return "请求失败，请检查地址、凭据、网络、超时和参数支持情况。";
    }

    private Mono<String> probeTool(Model model) {
        var schema =
                ToolSchema.builder()
                        .name("connection_probe")
                        .description("无业务数据的连接测试，仅返回空对象，不执行任何操作。")
                        .parameters(
                                Map.of(
                                        "type",
                                        "object",
                                        "properties",
                                        Map.of(),
                                        "additionalProperties",
                                        false))
                        .build();
        var message =
                Msg.builder()
                        .role(MsgRole.USER)
                        .textContent("这是连接测试。请调用connection_probe工具，参数为空对象，不输出其他内容。")
                        .build();
        return model.stream(
                        List.of(message),
                        List.of(schema),
                        GenerateOptions.builder()
                                .maxTokens(512)
                                .toolChoice(new ToolChoice.Auto())
                                .build())
                .doOnNext(response -> tool.observe(response, false))
                .then(
                        Mono.fromSupplier(
                                () -> {
                                    if (!tool.called) throw new InvalidResponse();
                                    return "连接与工具调用检查通过。";
                                }));
    }

    private TestResult result(
            Profile profile, long start, Integer limit, boolean success, String message) {
        var format = ManagedModelFactory.thinkingFormat(profile);
        String parameter =
                format == null
                        ? "未指定思考参数"
                        : format == ModelServiceRegistry.ThinkingFormat.QWEN
                                ? "请求 enable_thinking=false"
                                : "请求 thinking.type=disabled";
        String report =
                (limit == null ? "" : "max_tokens=" + limit + " · ")
                        + message
                        + " "
                        + parameter
                        + "。"
                        + text.summary("文本")
                        + (current == tool ? tool.summary("工具") : "");
        return new TestResult(
                success,
                profile.revision(),
                Instant.now().toString(),
                Math.max(0, (System.nanoTime() - start) / 1_000_000),
                report);
    }

    private static final class Metrics {
        Integer input;
        Integer output;
        Integer reasoning;
        boolean thinking;
        boolean valid;
        boolean called;
        int chunks;

        void observe(ChatResponse response, boolean shortProbe) {
            if (shortProbe && ++chunks > 128) throw new ShortProbeLimit();
            for (var block : response.getContent()) {
                if (block instanceof ThinkingBlock t && !t.getThinking().isBlank()) thinking = true;
                if (block instanceof TextBlock t && t.getText() != null && !t.getText().isBlank())
                    valid = true;
                if (block instanceof ToolUseBlock t && "connection_probe".equals(t.getName()))
                    called = true;
            }
            if ("length".equals(response.getFinishReason())) throw new TruncatedResponse();
        }

        String summary(String label) {
            String counts =
                    (input == null ? "" : "输入 " + input + " token，")
                            + (output == null ? "" : "输出 " + output + " token，");
            String evidence = reasoning == null ? "" : "推理 " + reasoning + " token，";
            String status =
                    thinking
                            ? "收到了推理内容"
                            : reasoning == null
                                    ? "缺少推理用量，无法确认是否关闭思考"
                                    : reasoning > 0 ? "检测到推理" : "本次上报无推理消耗";
            return " " + label + "请求 · " + counts + evidence + status + "。";
        }
    }

    private static final class InvalidResponse extends RuntimeException {}

    private static final class ShortProbeLimit extends RuntimeException {}

    private static final class TruncatedResponse extends RuntimeException {}
}
