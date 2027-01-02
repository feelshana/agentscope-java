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

/**
 * Server-bound DataEase dashboard conversation, put into the runtime context by the chat layer.
 *
 * @param chartId the chart the user limited this turn to; it may change nothing else. Null when no
 *     chart is picked.
 * @param datasetId the dataset the user limited this turn to, null for the whole page
 * @param said the user's own words lately: a target line may only stand at a number in them. Null
 *     for a change made by clicking, where people type the number themselves.
 */
public record DataEaseTurn(String conversationId, String chartId, String datasetId, String said) {
    /** Enough for the question before this one: "加一条目标线" - "1500". */
    private static final int KEPT = 2000;

    public DataEaseTurn {
        chartId = blank(chartId) ? null : chartId.trim();
        datasetId = blank(datasetId) || chartId != null ? null : datasetId.trim();
    }

    /**
     * A change as the assistant wrote it, with the chosen chart where it says "this". The ids of a
     * dashboard's charts are long and alike, and an earlier one is easily copied from the talk.
     */
    String named(String edit) {
        return edit == null || chartId == null || !chartId.matches("[\\w-]+")
                ? edit
                : edit.replace("\"this\"", '"' + chartId + '"');
    }

    public DataEaseTurn(String conversationId, String chartId, String datasetId) {
        this(conversationId, chartId, datasetId, null);
    }

    public DataEaseTurn(String conversationId) {
        this(conversationId, null, null, null);
    }

    /** This turn with what was said in the ones before it. */
    public DataEaseTurn after(DataEaseTurn earlier) {
        if (earlier == null || blank(earlier.said()) || said == null) return this;
        String all = earlier.said() + "\n" + said;
        return new DataEaseTurn(
                conversationId,
                chartId,
                datasetId,
                all.substring(Math.max(0, all.length() - KEPT)));
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
