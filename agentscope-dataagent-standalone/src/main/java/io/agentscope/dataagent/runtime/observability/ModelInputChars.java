package io.agentscope.dataagent.runtime.observability;

import io.agentscope.core.message.HintBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ThinkingBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.middleware.AgentInput;
import io.agentscope.core.model.ToolSchema;
import io.agentscope.harness.agent.memory.compaction.ConversationCompactor;
import java.util.List;
import java.util.Map;

/**
 * Disjoint UTF-16 text lengths at the model boundary, before provider formatting. These exclude
 * message metadata, media and wire encoding overhead. Only the counters survive subscription.
 */
record ModelInputChars(
        long system, long history, long user, long assistant, long toolResult, long toolSchema) {
    static String userMessageId(AgentInput input) {
        try {
            if (input == null || input.msgs() == null) return null;
            for (Msg msg : input.msgs()) {
                if (isUser(msg)) return msg.getId();
            }
        } catch (RuntimeException ignored) {
            // The final model input still supplies a fallback boundary.
        }
        return null;
    }

    private static boolean isUser(Msg msg) {
        return msg != null
                && msg.getRole() == MsgRole.USER
                && !ConversationCompactor.SUMMARY_MSG_NAME.equals(msg.getName())
                && (msg.getMetadata() == null
                        || !Boolean.TRUE.equals(msg.getMetadata().get(Msg.METADATA_SYNTHETIC)));
    }

    private static int boundary(List<Msg> messages, String userMsgId) {
        // A final-answer reminder can itself be a USER message after the current tool results.
        int fallback = messages.size();
        for (int i = messages.size() - 1; i >= 0; i--) {
            Msg msg = messages.get(i);
            if (userMsgId != null && userMsgId.equals(msg.getId())) return i;
            if (fallback == messages.size() && isUser(msg)) fallback = i;
        }
        return fallback;
    }

    static ModelInputChars measure(List<Msg> messages, List<ToolSchema> tools, String userMsgId) {
        if (messages == null) return null;
        long system = 0, history = 0, user = 0, assistant = 0, result = 0, schema = 0;
        int start = boundary(messages, userMsgId);
        for (int i = 0; i < messages.size(); i++) {
            Msg msg = messages.get(i);
            long size = chars(msg.getContent(), 0);
            if (msg.getRole() == MsgRole.SYSTEM) system += size;
            else if (i < start) history += size;
            else if (msg.getRole() == MsgRole.USER) user += size;
            else if (msg.getRole() == MsgRole.TOOL) result += size;
            else assistant += size;
        }
        if (tools != null) {
            for (ToolSchema tool : tools) {
                schema += chars(tool.getName(), 0);
                schema += chars(tool.getDescription(), 0);
                schema += chars(tool.getParameters(), 0);
            }
        }
        return new ModelInputChars(system, history, user, assistant, result, schema);
    }

    // Count string keys and values directly. Never serialize prompts or arbitrary metadata.
    private static long chars(Object value, int depth) {
        if (value == null || depth > 24) return 0;
        if (value instanceof String s) return s.length();
        if (value instanceof TextBlock t) return t.getText().length();
        if (value instanceof HintBlock h) return h.getHint().length();
        if (value instanceof ThinkingBlock t) return t.getThinking().length();
        if (value instanceof ToolResultBlock r) return chars(r.getOutput(), depth + 1);
        if (value instanceof ToolUseBlock t) {
            String raw = t.getContent();
            return chars(t.getName(), depth + 1)
                    + (raw == null || raw.isEmpty()
                            ? chars(t.getInput(), depth + 1)
                            : raw.length());
        }
        long size = 0;
        if (value instanceof Map<?, ?> map) {
            for (var entry : map.entrySet()) {
                if (entry.getKey() instanceof String key) size += key.length();
                size += chars(entry.getValue(), depth + 1);
            }
        } else if (value instanceof List<?> list) {
            for (Object item : list) size += chars(item, depth + 1);
        }
        return size;
    }
}
