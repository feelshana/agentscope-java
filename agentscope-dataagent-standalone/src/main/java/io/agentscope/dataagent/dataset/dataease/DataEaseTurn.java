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

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Server-bound DataEase dashboard conversation, put into the runtime context by the chat layer.
 *
 * @param chartId the chart the user picked on the page; this turn may change nothing else. Null
 *     when no chart is picked.
 */
public record DataEaseTurn(String conversationId, String chartId) {
    /** Written by the studio page (utils/dataeaseAssist#scoped) before the user's words. */
    private static final Pattern PICKED =
            Pattern.compile("^【只改图表「.+?」（图表ID ([0-9A-Za-z_-]+)），其余保持不变】");

    public DataEaseTurn(String conversationId) {
        this(conversationId, null);
    }

    public static DataEaseTurn of(String conversationId, String message) {
        Matcher m = PICKED.matcher(message == null ? "" : message);
        return new DataEaseTurn(conversationId, m.find() ? m.group(1) : null);
    }
}
