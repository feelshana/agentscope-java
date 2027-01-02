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

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Axis;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Chart;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.DateFilter;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Filter;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Measure;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Reading;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Sort;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Target;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Trend;
import io.agentscope.dataagent.dataset.dataease.DataEaseReading.Wanted;
import java.util.List;
import java.util.Map;

/**
 * A change to an existing dashboard. It names only what changes; the platform leaves every chart,
 * text, filter and position it does not name exactly as it is in DataEase.
 *
 * @param remove component ids: charts, texts or the date filter
 * @param swap pairs of component ids that trade places
 * @param dateFilter new default period of the page's date filter
 * @param theme new look of the whole page
 * @param layout arranges the whole page anew; the only way charts nobody named change their order
 * @param palette new colours of all charts but those that have some of their own
 */
public record DataEaseDashboardEdit(
        List<Update> update,
        List<Add> add,
        List<String> remove,
        List<List<String>> swap,
        String title,
        String subtitle,
        DateFilter dateFilter,
        String theme,
        String layout,
        String palette) {

    /**
     * Changes to one chart: a property left out keeps its current setting. The question a chart
     * answers belongs to the outline; a dashboard has no place for it.
     */
    @JsonIgnoreProperties("question")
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
            String dateField,
            /* Field to split by; empty puts the parts together again. */
            String series,
            /* All conditions of this chart; an empty list takes them off. */
            List<Filter> filter,
            /* Bounds of the value axis; {} lets the chart find its own again. */
            Axis axis,
            Axis axisRight,
            Boolean extremes,
            List<String> average,
            List<Target> targets,
            /* Indicator trend: latest or total, and the comparisons under every number. */
            String value,
            List<String> compares,
            /* One colour or a set of colours for this chart alone; empty goes with the page again. */
            String color,
            /* Colours for some of its measures or field values, by name; empty for the usual one. */
            Map<String, String> colorOf,
            /* Whether every bar or point says its number; null for what is usual for the type. */
            Boolean numbers,
            /* Decimals of its numbers, -1 for as many as the platform finds right. */
            Integer places,
            /* What the rules made of the reading aids, for the whole chart; nobody else writes it. */
            @JsonIgnore Reading settled,
            /* The same for the cells of an indicator trend. */
            @JsonIgnore Trend trend) {
        Wanted reading() {
            return new Wanted(axis, axisRight, extremes, average, targets, numbers, places);
        }

        /** The same change to a card, which has room for this number only. */
        Update only(Measure one) {
            return new Update(
                    id,
                    type,
                    title,
                    dataset,
                    List.of(),
                    List.of(one),
                    null,
                    null,
                    null,
                    dateFilter,
                    dateField,
                    null,
                    filter,
                    axis,
                    axisRight,
                    extremes,
                    average,
                    targets,
                    null,
                    null,
                    null,
                    null,
                    numbers,
                    places,
                    null,
                    null);
        }

        public Update(
                String id,
                String type,
                String title,
                String dataset,
                List<String> dimensions,
                List<Measure> measures,
                Sort sort,
                Integer limit,
                String granularity,
                Boolean dateFilter,
                String dateField,
                String series,
                List<Filter> filter) {
            this(
                    id,
                    type,
                    title,
                    dataset,
                    dimensions,
                    measures,
                    sort,
                    limit,
                    granularity,
                    dateFilter,
                    dateField,
                    series,
                    filter,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null);
        }
    }

    /**
     * A new chart. It goes into the section of similar charts; the rest only moves over for it.
     *
     * @param section heading it belongs under; one that is not on the page yet is added
     */
    @JsonIgnoreProperties("question")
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
            String section,
            Boolean dateFilter,
            String dateField,
            String series,
            List<Filter> filter,
            Axis axis,
            Axis axisRight,
            Boolean extremes,
            List<String> average,
            List<Target> targets,
            /* Indicator trend: latest or total, and the comparisons under every number. */
            String value,
            List<String> compares,
            /* One colour or a set of colours for this chart alone; empty goes with the page again. */
            String color,
            /* Colours for some of its measures or field values, by name; empty for the usual one. */
            Map<String, String> colorOf,
            /* Whether every bar or point says its number; null for what is usual for the type. */
            Boolean numbers,
            /* Decimals of its numbers, -1 for as many as the platform finds right. */
            Integer places,
            /* What the rules made of the reading aids, for the whole chart; nobody else writes it. */
            @JsonIgnore Reading settled,
            /* The same for the cells of an indicator trend. */
            @JsonIgnore Trend trend) {
        Wanted reading() {
            return new Wanted(axis, axisRight, extremes, average, targets, numbers, places);
        }

        Chart chart() {
            return new Chart(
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
                    dataset,
                    series,
                    filter,
                    settled,
                    trend);
        }
    }
}
