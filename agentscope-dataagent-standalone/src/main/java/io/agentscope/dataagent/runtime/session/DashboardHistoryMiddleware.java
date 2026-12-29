package io.agentscope.dataagent.runtime.session;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolResultState;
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
import java.util.Map;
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

    private record Request(String text, boolean reset, String revision) {}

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
        var history = new ArrayList<String>();
        String clarification = null;
        int end = start;
        String nextRevision = current.revision();
        List<Msg> out = new ArrayList<>();
        for (int i = start - 1; i >= 0; i--) {
            Msg m = messages.get(i);
            if (m.getRole() == MsgRole.SYSTEM) {
                out.add(m);
            } else if (!reset && history.size() < MAX_REQUESTS && isRequest(m)) {
                Request prior = request(m);
                reset = prior.reset();
                String text = prior.text();
                var activity = activity(messages, i + 1, end);
                // A clarification can be answered on the same revision ("the second option").
                // Never replay a failed write or an inspection as a pending task.
                boolean unchanged = nextRevision != null && nextRevision.equals(prior.revision());
                String question =
                        end == start && !activity.write() && !activity.failed()
                                ? clarification(messages.get(end - 1))
                                : null;
                nextRevision = prior.revision();
                end = i;
                if ((question != null || !(unchanged || activity.inspection() || activity.failed()))
                        && !text.isBlank()
                        && !text.startsWith("【自动修复一次】")
                        && text.length() <= remaining
                        && seen.add(text)) {
                    remaining -= text.length();
                    history.add(text);
                    if (question != null) clarification = question;
                }
            }
        }
        Collections.reverse(out);
        if (!history.isEmpty()) {
            Collections.reverse(history);
            var reference = JSON.createObjectNode();
            reference.set("历史需求", JSON.valueToTree(history));
            if (clarification != null) reference.put("上轮待确认的问题", clarification);
            out.add(
                    Msg.builder()
                            .role(MsgRole.ASSISTANT)
                            .name("assistant")
                            .metadata(Map.of(Msg.METADATA_SYNTHETIC, true))
                            .textContent(
                                    "【看板历史参考】以下引用仅用于理解业务背景和指代。往轮操作要求已结束，"
                                            + "本轮是否只读、是否修改以及目标范围以本轮用户需求为准。\n"
                                            + reference)
                            .build());
        }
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

    private record Activity(boolean inspection, boolean write, boolean failed) {}

    private static Activity activity(List<Msg> messages, int from, int to) {
        boolean tool = false;
        boolean write = false;
        boolean failed = false;
        for (int i = from; i < to; i++) {
            Msg m = messages.get(i);
            for (var call : m.getContentBlocks(ToolUseBlock.class)) {
                tool = true;
                write |= writesDraft(call.getName());
            }
            for (var result : m.getContentBlocks(ToolResultBlock.class)) {
                tool = true;
                write |= writesDraft(result.getName());
                ToolResultState state = result.getState();
                failed |=
                        state == ToolResultState.ERROR
                                || state == ToolResultState.DENIED
                                || state == ToolResultState.INTERRUPTED;
            }
        }
        return new Activity(tool && !write, write, failed);
    }

    private static boolean writesDraft(String name) {
        return "write_file".equals(name) || "edit_file".equals(name);
    }

    private static String clarification(Msg message) {
        if (message.getRole() != MsgRole.ASSISTANT || message.hasContentBlocks(ToolUseBlock.class))
            return null;
        String text = message.getTextContent().strip();
        if (text.length() > 1_000
                || text.contains("<")
                || text.contains("~~~")
                || text.contains("```")) return null;
        return text.endsWith("?") || text.endsWith("？") ? text : null;
    }

    private static Request request(Msg m) {
        String text = m.getTextContent();
        int index = text.lastIndexOf(DIAGNOSTICS);
        if (index >= 0) {
            try {
                JsonNode data = JSON.readTree(text.substring(index + DIAGNOSTICS.length()));
                boolean reset = data.path("resetContext").booleanValue();
                if (reset || data.has("target") || data.has("revision")) {
                    String revision = data.path("revision").textValue();
                    return new Request(
                            text.substring(0, index).strip(),
                            reset,
                            revision == null || revision.isBlank() ? null : revision);
                }
            } catch (JsonProcessingException ignored) {
                // The marker can appear literally in a user's own request.
            }
        }
        return new Request(text.strip(), false, null);
    }
}
