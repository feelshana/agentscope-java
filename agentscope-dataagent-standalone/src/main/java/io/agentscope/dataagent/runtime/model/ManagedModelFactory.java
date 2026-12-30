package io.agentscope.dataagent.runtime.model;

import io.agentscope.core.model.ExecutionConfig;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import io.agentscope.core.model.transport.HttpTransportConfig;
import io.agentscope.core.model.transport.HttpVersion;
import io.agentscope.core.model.transport.JdkHttpTransport;
import io.agentscope.dataagent.runtime.observability.ModelUsageFormatter;
import io.agentscope.extensions.model.openai.OpenAIChatModel;
import io.agentscope.extensions.model.openai.formatter.OpenAIChatFormatter;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/** Uses the native compatible client and provider-specific request defaults. */
@Component
public class ManagedModelFactory {
    public Model create(ModelServiceRegistry.Profile profile) {
        return create(profile, new ModelUsageFormatter());
    }

    Model create(ModelServiceRegistry.Profile profile, OpenAIChatFormatter formatter) {
        var timeout = Duration.ofSeconds(profile.timeoutSeconds());
        var transport =
                JdkHttpTransport.builder()
                        .config(
                                HttpTransportConfig.builder()
                                        .httpVersion(HttpVersion.HTTP_1_1)
                                        .connectTimeout(
                                                Duration.ofSeconds(
                                                        Math.min(15, profile.timeoutSeconds())))
                                        .responseTimeout(timeout)
                                        .readTimeout(timeout)
                                        .streamIdleTimeout(timeout)
                                        .build())
                        .build();
        return OpenAIChatModel.builder()
                .formatter(formatter)
                .httpTransport(transport)
                .apiKey(profile.apiKey())
                .baseUrl(profile.baseUrl())
                .modelName(profile.modelName())
                .stream(profile.stream())
                .generateOptions(connectionOptions(profile))
                .build();
    }

    static GenerateOptions connectionOptions(ModelServiceRegistry.Profile profile) {
        var timeout = Duration.ofSeconds(profile.timeoutSeconds());
        var options =
                GenerateOptions.builder()
                        .apiKey(profile.apiKey())
                        .baseUrl(profile.baseUrl())
                        .modelName(profile.modelName())
                        .stream(profile.stream())
                        .temperature(profile.temperature())
                        .endpointPath(profile.endpointPath())
                        .executionConfig(
                                ExecutionConfig.builder().timeout(timeout).maxAttempts(1).build());
        var format = thinkingFormat(profile);
        if (format == ModelServiceRegistry.ThinkingFormat.QWEN) {
            options.additionalBodyParam("enable_thinking", false);
        } else if (format == ModelServiceRegistry.ThinkingFormat.DEEPSEEK) {
            options.additionalBodyParam("thinking", Map.of("type", "disabled"));
        }
        return options.build();
    }

    static ModelServiceRegistry.ThinkingFormat thinkingFormat(
            ModelServiceRegistry.Profile profile) {
        if (!profile.disableThinking()) return null;
        if (profile.provider() == ModelServiceRegistry.Provider.QWEN)
            return ModelServiceRegistry.ThinkingFormat.QWEN;
        if (profile.provider() == ModelServiceRegistry.Provider.DEEPSEEK)
            return ModelServiceRegistry.ThinkingFormat.DEEPSEEK;
        // Old OPENAI profiles had an inert checkbox, including already active revisions.
        if (profile.thinkingFormat() != ModelServiceRegistry.ThinkingFormat.AUTO)
            return profile.thinkingFormat();
        String name = profile.modelName().toLowerCase(Locale.ROOT);
        boolean deepSeek = name.contains("deepseek");
        boolean qwen = name.contains("qwen");
        if (deepSeek == qwen)
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "无法从模型名称确定思考参数格式，请指定 DeepSeek 或千问，或取消关闭思考。");
        return deepSeek
                ? ModelServiceRegistry.ThinkingFormat.DEEPSEEK
                : ModelServiceRegistry.ThinkingFormat.QWEN;
    }
}
