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

import java.util.List;

/**
 * The compact dashboard description the assistant writes; the platform expands it into the full
 * DataEase canvas (header, date filter, sections and charts). Field names are dataset field display
 * names.
 *
 * @param subtitle line under the title; omitted, the platform writes the data source and period
 * @param dateFilter date range query component linked to every chart that has the field
 * @param rebuild must be true to lay out an existing dashboard anew; other changes are a {@link
 *     DataEaseDashboardEdit}
 * @param drop with rebuild, ids of existing components to give up, or "*" for all that are not kept
 */
public record DataEaseDashboardSpec(
        String title,
        String subtitle,
        DateFilter dateFilter,
        List<Chart> charts,
        Boolean rebuild,
        List<String> drop) {

    public DataEaseDashboardSpec(String title, List<Chart> charts) {
        this(title, null, null, charts, null, null);
    }

    /**
     * Default period of the date filter: either recent (last N days/months, today included), a
     * preset of the DataEase editor, or a fixed from/to (yyyy-MM-dd).
     */
    /**
     * @param field date field used for every dataset that has a date field of this name
     * @param fields per dataset (name or id) date field, for datasets whose date fields differ
     */
    public record DateFilter(
            String field,
            java.util.Map<String, String> fields,
            Integer recent,
            String unit,
            String preset,
            String from,
            String to) {}

    public record Chart(
            /* Existing chart id: kept exactly as it is in DataEase, including manual edits. */
            String keep,
            String type,
            String title,
            List<String> dimensions,
            List<Measure> measures,
            Sort sort,
            Integer limit,
            Integer width,
            Integer height,
            /* Date dimension grouping: day, month or year; omitted keeps the field default. */
            String granularity,
            /* Section heading the chart sits under; omitted, sections follow the chart kind. */
            String section,
            /* false: the date filter does not apply (e.g. an all-time total). */
            Boolean dateFilter,
            /* Dataset name or id; required when the conversation has several datasets. */
            String dataset) {}

    /** label: name shown in legends, tooltips and table headers instead of the field name. */
    public record Measure(String field, String agg, String label) {}

    public record Sort(String field, String order) {}
}
