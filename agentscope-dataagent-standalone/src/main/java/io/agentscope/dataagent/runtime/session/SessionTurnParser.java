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
package io.agentscope.dataagent.runtime.session;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Parses the JSONL session transcript produced by HarnessAgent into structured turn entries.
 *
 * <p>Each line of the JSONL file is a JSON object with at minimum the fields:
 *
 * <pre>{@code
 * {"type":"message","id":"…","timestamp":…,"role":"USER|ASSISTANT|TOOL","content":"…"}
 * }</pre>
 *
 * <p>Tool-use lines additionally carry {@code toolName}, {@code toolInput}, and (for results)
 * {@code toolResult} fields.
 */
public final class SessionTurnParser {

    private static final Logger log = LoggerFactory.getLogger(SessionTurnParser.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private SessionTurnParser() {}

    /** Framework-generated context is retained for inference, never shown as user input. */
    public static boolean isInternalMessage(String id) {
        return id != null
                && (id.equals("__compaction_summary__")
                        || id.startsWith("__compaction_summary__:"));
    }

    /**
     * Parses a JSONL string into a list of {@link TurnEntry} objects.
     *
     * @param jsonl the full JSONL content of a session transcript (may be blank)
     * @return ordered list of turns; never null
     */
    public static List<TurnEntry> parse(String jsonl) {
        List<TurnEntry> turns = new ArrayList<>();
        if (jsonl == null || jsonl.isBlank()) return turns;

        for (String line : jsonl.split("\n")) {
            line = line.strip();
            if (line.isEmpty()) continue;
            try {
                JsonNode node = MAPPER.readTree(line);
                String type = text(node, "type");
                String id = text(node, "id");
                String parentId = text(node, "parentId");
                double ts = node.path("timestamp").asDouble(0);
                long timestampMs = (long) (ts * 1000);

                // Harness writes tool invocations as type=tool_use / type=tool_result lines
                // (no role field; payload in name/input/output). Map them to TOOL turns so the
                // UI can rebuild tool blocks and charts from history.
                if ("tool_use".equals(type)) {
                    turns.add(
                            new TurnEntry(
                                    id,
                                    parentId,
                                    "TOOL",
                                    null,
                                    timestampMs,
                                    text(node, "name"),
                                    node.has("input") ? node.get("input").toString() : null,
                                    null,
                                    text(node, "toolCallId")));
                    continue;
                }
                if ("tool_result".equals(type)) {
                    String output = node.has("output") ? jsonText(node.get("output")) : null;
                    turns.add(
                            new TurnEntry(
                                    id,
                                    parentId,
                                    "TOOL",
                                    null,
                                    timestampMs,
                                    text(node, "name"),
                                    null,
                                    output,
                                    text(node, "toolCallId")));
                    continue;
                }

                if (!"message".equals(type)) continue;

                String role = text(node, "role");
                String content = text(node, "content");
                if (isInternalMessage(id) || "__compaction_summary__".equals(text(node, "name")))
                    continue;

                String toolName = text(node, "toolName");
                String toolInput = node.has("toolInput") ? node.get("toolInput").toString() : null;
                String toolResult = node.has("toolResult") ? node.get("toolResult").asText() : null;
                boolean limited =
                        "ASSISTANT".equals(role)
                                && "MAX_ITERATIONS".equals(text(node, "stopReason"));
                int maxIters = node.path("maxIters").asInt(0);

                turns.add(
                        new TurnEntry(
                                id,
                                parentId,
                                role,
                                content,
                                timestampMs,
                                toolName,
                                toolInput,
                                toolResult,
                                null,
                                null,
                                limited ? "MAX_ITERATIONS" : null,
                                limited && maxIters > 0 ? maxIters : null));
            } catch (Exception e) {
                log.debug("Skipping unparseable session line: {}", e.getMessage());
            }
        }
        return turns;
    }

    private static String text(JsonNode node, String field) {
        JsonNode v = node.path(field);
        return v.isMissingNode() || v.isNull() ? null : v.asText();
    }

    /** Unwraps the JSON string envelope used by persisted harness tool results. */
    private static String jsonText(JsonNode value) {
        if (value == null || value.isNull()) return null;
        String result = value.isTextual() ? value.asText() : value.toString();
        for (int i = 0; i < 2; i++) {
            if (result == null || result.isBlank()) break;
            try {
                JsonNode decoded = MAPPER.readTree(result);
                if (!decoded.isTextual()) break;
                result = decoded.asText();
            } catch (Exception ignored) {
                break;
            }
        }
        return result;
    }

    /**
     * A single parsed entry from a session JSONL transcript.
     *
     * @param id entry id
     * @param parentId parent entry id (for threading)
     * @param role {@code USER}, {@code ASSISTANT}, or {@code TOOL}
     * @param content text content of the message (null for pure tool-call entries)
     * @param timestampMs epoch milliseconds
     * @param toolName name of the tool invoked (null for non-tool entries)
     * @param toolInput JSON string of the tool invocation arguments (null if not applicable)
     * @param toolResult JSON string of the tool result (null if not applicable)
     * @param stopReason explicit assistant stop marker, absent on older transcripts
     * @param maxIters observed iteration limit of a partial reply, if known
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record TurnEntry(
            String id,
            String parentId,
            String role,
            String content,
            long timestampMs,
            String toolName,
            String toolInput,
            String toolResult,
            String toolCallId,
            ConversationScopeRegistry.Selection knowledgeScope,
            String stopReason,
            Integer maxIters) {
        public TurnEntry(
                String id,
                String parentId,
                String role,
                String content,
                long timestampMs,
                String toolName,
                String toolInput,
                String toolResult,
                String toolCallId,
                ConversationScopeRegistry.Selection knowledgeScope) {
            this(
                    id,
                    parentId,
                    role,
                    content,
                    timestampMs,
                    toolName,
                    toolInput,
                    toolResult,
                    toolCallId,
                    knowledgeScope,
                    null,
                    null);
        }

        public TurnEntry(
                String id,
                String parentId,
                String role,
                String content,
                long timestampMs,
                String toolName,
                String toolInput,
                String toolResult,
                String toolCallId) {
            this(
                    id,
                    parentId,
                    role,
                    content,
                    timestampMs,
                    toolName,
                    toolInput,
                    toolResult,
                    toolCallId,
                    null);
        }

        public TurnEntry(
                String id,
                String parentId,
                String role,
                String content,
                long timestampMs,
                String toolName,
                String toolInput,
                String toolResult) {
            this(
                    id,
                    parentId,
                    role,
                    content,
                    timestampMs,
                    toolName,
                    toolInput,
                    toolResult,
                    null,
                    null);
        }
    }
}
