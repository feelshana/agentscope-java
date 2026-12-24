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

import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Chart;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.DateFilter;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Measure;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Sort;
import java.util.List;

/**
 * A change to an existing dashboard. It names only what changes; the platform leaves every chart,
 * text, filter and position it does not name exactly as it is in DataEase.
 *
 * @param remove component ids: charts, texts or the date filter
 * @param swap pairs of component ids that trade places
 * @param dateFilter new default period of the page's date filter
 */
public record DataEaseDashboardEdit(
        List<Update> update,
        List<Add> add,
        List<String> remove,
        List<List<String>> swap,
        String title,
        String subtitle,
        DateFilter dateFilter) {

    /** Changes to one chart: a property left out keeps its current setting. */
    public record Update(
            String id,
            String type,
            String title,
            String dataset,
            List<String> dimensions,
            List<Measure> measures,
            Sort sort,
            Integer limit,
            String granularity,
            /* Whether the page's date filter covers this chart. */
            Boolean dateFilter,
            /* Date field the filter uses for this chart, when the dataset has several. */
            String dateField) {}

    /** A new chart, placed under everything already on the page. */
    public record Add(
            String type,
            String title,
            String dataset,
            List<String> dimensions,
            List<Measure> measures,
            Sort sort,
            Integer limit,
            String granularity,
            Integer width,
            Integer height,
            Boolean dateFilter,
            String dateField) {
        Chart chart() {
            return new Chart(
                    null,
                    type,
                    title,
                    dimensions,
                    measures,
                    sort,
                    limit,
                    width,
                    height,
                    granularity,
                    null,
                    dateFilter,
                    dataset);
        }
    }
}
