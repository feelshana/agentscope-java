package io.agentscope.dataagent.runtime.observability;

import io.agentscope.core.model.ChatResponse;
import io.agentscope.extensions.model.openai.dto.OpenAIResponse;
import io.agentscope.extensions.model.openai.dto.OpenAIUsage;
import io.agentscope.extensions.model.openai.formatter.OpenAIChatFormatter;
import java.time.Instant;

/** Preserve nullable provider counts without adding anything to message or session metadata. */
public final class ModelUsageFormatter extends OpenAIChatFormatter {
    @Override
    public ChatResponse parseResponse(OpenAIResponse response, Instant startTime) {
        ChatResponse parsed = super.parseResponse(response, startTime);
        return parsed == null || response.getUsage() == null
                ? parsed
                : new Reported(parsed, response.getUsage());
    }

    // ChatUsage collapses absent counters to zero and drops reasoning tokens. Keep only
    // the reported numbers on this chunk. The formatter is shared across subscriptions.
    static final class Reported extends ChatResponse {
        final Integer input;
        final Integer output;
        final Integer reasoning;

        Reported(ChatResponse chunk, OpenAIUsage usage) {
            super(
                    chunk.getId(),
                    chunk.getContent(),
                    chunk.getUsage(),
                    chunk.getMetadata(),
                    chunk.getFinishReason());
            input = usage.getPromptTokens();
            output = usage.getCompletionTokens();
            var details = usage.getCompletionTokensDetails();
            reasoning = details == null ? null : details.getReasoningTokens();
        }
    }
}
