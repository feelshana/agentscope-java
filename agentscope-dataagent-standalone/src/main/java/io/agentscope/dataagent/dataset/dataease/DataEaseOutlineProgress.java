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
package io.agentscope.dataagent.dataset.dataease;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Names the charts of an outline while the assistant is still writing it: a whole page takes it
 * half a minute, and people should see it grow. Reads the arguments of the tool call piece by piece
 * as the model sends them; one instance follows one turn.
 */
public final class DataEaseOutlineProgress {
    private static final String TOOL = "de_propose_outline";

    /** Longer than any outline that would be accepted. */
    private static final int MOST = 200_000;

    private final ObjectMapper json;
    private String call;
    private Arguments arguments;
    private Charts charts;

    public DataEaseOutlineProgress(ObjectMapper json) {
        this.json = json;
    }

    /**
     * @param toolCallId the call the piece belongs to
     * @param toolName may be missing on every piece but the first
     * @param piece next characters of the call's arguments
     * @return charts that are complete now: type, title and dataset as written
     */
    public List<Map<String, String>> accept(String toolCallId, String toolName, String piece) {
        String id = toolCallId == null ? "" : toolCallId;
        if (TOOL.equals(toolName) && !id.equals(call)) {
            call = id;
            arguments = new Arguments();
            charts = new Charts();
        }
        if (call == null || !id.equals(call) || piece == null) return List.of();
        List<Map<String, String>> out = new ArrayList<>();
        for (int i = 0; i < piece.length(); i++) {
            int c = arguments.next(piece.charAt(i));
            String chart = c < 0 ? null : charts.next((char) c);
            if (chart != null) read(chart, out);
        }
        return out;
    }

    private void read(String chart, List<Map<String, String>> out) {
        try {
            JsonNode node = json.readTree(chart);
            Map<String, String> c = new LinkedHashMap<>();
            for (String key : List.of("type", "title", "dataset"))
                c.put(key, node.path(key).asText(""));
            if (!c.get("title").isBlank()) out.add(c);
        } catch (JsonProcessingException e) {
            // The tool itself says what is wrong with it.
        }
    }

    /** Takes the outline out of the call's arguments, where it is a string inside of JSON. */
    private static final class Arguments {
        private final StringBuilder head = new StringBuilder();
        private boolean text;
        private boolean open;
        private boolean escaped;
        private StringBuilder code;

        /** The next character of the outline, or -1 when this one is not part of it. */
        int next(char c) {
            if (!open) {
                head.append(c);
                int at = head.indexOf("\"outline\"");
                int colon = at < 0 ? -1 : head.indexOf(":", at + 9);
                if (colon < 0 || Character.isWhitespace(c) || head.length() == colon + 1) return -1;
                open = true;
                text = c == '"';
                return text ? -1 : c;
            }
            if (!text) return c;
            if (code != null) {
                code.append(c);
                if (code.length() < 4) return -1;
                String hex = code.toString();
                code = null;
                try {
                    return Integer.parseInt(hex, 16);
                } catch (NumberFormatException e) {
                    return -1;
                }
            }
            if (escaped) {
                escaped = false;
                switch (c) {
                    case 'n':
                        return '\n';
                    case 't':
                        return '\t';
                    case 'r':
                        return '\r';
                    case 'b', 'f':
                        return ' ';
                    case 'u':
                        code = new StringBuilder();
                        return -1;
                    default:
                        return c;
                }
            }
            if (c == '\\') {
                escaped = true;
                return -1;
            }
            return c == '"' ? -1 : c;
        }
    }

    /** Cuts the objects out of the outline's "charts" list. */
    private static final class Charts {
        private final StringBuilder word = new StringBuilder();
        private final StringBuilder chart = new StringBuilder();
        private String key = "";
        private int depth;
        private int seen;
        private boolean listed;
        private boolean inString;
        private boolean escaped;

        String next(char c) {
            if (++seen > MOST) return null;
            boolean inside = listed && depth > 2;
            if (inside) chart.append(c);
            if (inString) {
                if (escaped) escaped = false;
                else if (c == '\\') escaped = true;
                else if (c == '"') inString = false;
                else if (depth == 1) word.append(c);
                return null;
            }
            switch (c) {
                case '"' -> {
                    inString = true;
                    if (depth == 1) word.setLength(0);
                }
                case ':' -> {
                    if (depth == 1) key = word.toString();
                }
                case '{', '[' -> {
                    depth++;
                    if (c == '[' && depth == 2) listed = "charts".equals(key);
                    if (c == '{' && depth == 3 && listed) {
                        chart.setLength(0);
                        chart.append(c);
                    }
                }
                case '}', ']' -> {
                    depth--;
                    if (c == ']' && depth == 1) listed = false;
                    if (c == '}' && depth == 2 && listed) return chart.toString();
                }
                default -> {}
            }
            return null;
        }
    }
}
