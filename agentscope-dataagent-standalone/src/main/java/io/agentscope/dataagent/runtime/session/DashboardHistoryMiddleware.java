package io.agentscope.dataagent.runtime.session;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.middleware.AgentInput;
import io.agentscope.core.middleware.ModelCallInput;
import io.agentscope.dataagent.dataset.DashboardTurn;
import io.agentscope.harness.agent.memory.compaction.ConversationCompactor;
import io.agentscope.harness.agent.middleware.HarnessRuntimeMiddleware;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import reactor.core.publisher.Flux;

/** Only the model sees this history. The live draft and the native transcript stay untouched. */
public final class DashboardHistoryMiddleware implements HarnessRuntimeMiddleware {
    private static final String DIAGNOSTICS = "\n\n[DataAgent看板诊断v1]\n";
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int MAX_REQUESTS = 6;
    private static final int MAX_REQUEST_CHARS = 12_000;

    private record Start(String id) {}

    private record Request(String text, boolean reset) {}

    @Override
    public Flux<AgentEvent> onAgent(
            Agent agent,
            RuntimeContext context,
            AgentInput input,
            Function<AgentInput, Flux<AgentEvent>> next) {
        if (context == null
                || context.get(DashboardTurn.class) == null
                || input == null
                || input.msgs() == null) return next.apply(input);
        // A reminder or a final-answer request can also have role USER within a tool loop.
        input.msgs().stream()
                .filter(DashboardHistoryMiddleware::isRequest)
                .findFirst()
                .ifPresent(m -> context.put(Start.class, new Start(m.getId())));
        return next.apply(input).doFinally(signal -> context.put(Start.class, null));
    }

    @Override
    public Flux<AgentEvent> onModelCall(
            Agent agent,
            RuntimeContext context,
            ModelCallInput input,
            Function<ModelCallInput, Flux<AgentEvent>> next) {
        if (context == null || context.get(DashboardTurn.class) == null) return next.apply(input);
        List<Msg> messages = input.messages();
        Start start = context.get(Start.class);
        for (int i = messages.size() - 1; i >= 0; i--) {
            Msg m = messages.get(i);
            if (start == null ? isRequest(m) : start.id().equals(m.getId())) {
                return next.apply(
                        new ModelCallInput(
                                project(messages, i),
                                input.tools(),
                                input.options(),
                                input.model()));
            }
        }
        // If native compaction moved the boundary, never cut into a live tool sequence.
        return next.apply(input);
    }

    private static List<Msg> project(List<Msg> messages, int start) {
        Request current = request(messages.get(start));
        Set<String> seen = new HashSet<>();
        seen.add(current.text());
        int remaining = MAX_REQUEST_CHARS;
        boolean reset = current.reset();
        List<Msg> out = new ArrayList<>();
        for (int i = start - 1; i >= 0; i--) {
            Msg m = messages.get(i);
            if (m.getRole() == MsgRole.SYSTEM) {
                out.add(m);
            } else if (!reset && isRequest(m) && seen.size() <= MAX_REQUESTS) {
                Request prior = request(m);
                reset = prior.reset();
                String text = prior.text();
                if (!text.isBlank()
                        && !text.startsWith("【自动修复一次】")
                        && text.length() <= remaining
                        && seen.add(text)) {
                    remaining -= text.length();
                    out.add(plain(m, text));
                }
            } else if (!reset
                    && i == start - 1
                    && m.getRole() == MsgRole.ASSISTANT
                    && !m.hasContentBlocks(ToolUseBlock.class)) {
                // Preserve a short clarification so "the second option" still makes sense.
                String text = m.getTextContent();
                if (!text.isBlank()
                        && text.length() <= 1_000
                        && !text.contains("<")
                        && !text.contains("~~~")
                        && !text.contains("```")) out.add(plain(m, text));
            }
        }
        Collections.reverse(out);
        // Previous tool calls AND results (including stale HTML) are absent. Current tool calls,
        // diagnostics, results and reminders pass through together, without any size limit.
        out.addAll(messages.subList(start, messages.size()));
        return out;
    }

    private static boolean isRequest(Msg m) {
        return m.getRole() == MsgRole.USER
                && !ConversationCompactor.SUMMARY_MSG_NAME.equals(m.getName())
                && (m.getMetadata() == null
                        || !Boolean.TRUE.equals(m.getMetadata().get(Msg.METADATA_SYNTHETIC)));
    }

    private static Msg plain(Msg m, String text) {
        return m.withContent(List.of(TextBlock.builder().text(text).build()));
    }

    private static Request request(Msg m) {
        String text = m.getTextContent();
        int index = text.lastIndexOf(DIAGNOSTICS);
        if (index >= 0) {
            try {
                JsonNode data = JSON.readTree(text.substring(index + DIAGNOSTICS.length()));
                boolean reset = data.path("resetContext").booleanValue();
                if (reset || data.has("target") || data.has("revision"))
                    return new Request(text.substring(0, index).strip(), reset);
            } catch (JsonProcessingException ignored) {
                // The marker can appear literally in a user's own request.
            }
        }
        return new Request(text.strip(), false);
    }
}
