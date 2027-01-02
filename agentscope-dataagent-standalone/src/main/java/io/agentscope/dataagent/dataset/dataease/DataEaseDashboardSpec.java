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

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.math.BigDecimal;
import java.util.List;

/**
 * A whole dashboard in compact form, made from an outline; the platform expands it into the full
 * DataEase canvas (header, date filter, sections and charts). Field names are dataset field display
 * names.
 *
 * @param subtitle line under the title; omitted, the platform writes the data source and period
 * @param dateFilter date range query component linked to every chart that has the field
 * @param theme look of the page, light when omitted
 * @param layout how each section is arranged, plain rows when omitted
 * @param palette colours of all charts, those of the look when omitted
 */
public record DataEaseDashboardSpec(
        String title,
        String subtitle,
        DateFilter dateFilter,
        List<Chart> charts,
        String theme,
        String layout,
        String palette) {

    public DataEaseDashboardSpec(String title, List<Chart> charts) {
        this(title, null, null, charts);
    }

    public DataEaseDashboardSpec(
            String title, String subtitle, DateFilter dateFilter, List<Chart> charts) {
        this(title, subtitle, dateFilter, charts, null, null, null);
    }

    /**
     * Default period of the date filter: either recent (last N days/months), a preset of the
     * DataEase editor, or a fixed from/to (yyyy-MM-dd).
     *
     * @param field date field used for every dataset that has a date field of this name
     * @param fields per dataset (name or id) date field, for datasets whose date fields differ
     * @param includeToday whether "recent n days" ends today; by default it ends yesterday, the
     *     last day with complete data
     */
    public record DateFilter(
            String field,
            java.util.Map<String, String> fields,
            Integer recent,
            Boolean includeToday,
            String unit,
            String preset,
            String from,
            String to) {}

    public record Chart(
            String type,
            String title,
            List<String> dimensions,
            List<Measure> measures,
            Sort sort,
            Integer limit,
            Integer width,
            Integer height,
            /* Date dimension grouping: day, week, month, quarter or year. */
            String granularity,
            /* Section heading the chart sits under; omitted, sections follow the chart kind. */
            String section,
            /* false: the date filter does not apply (e.g. an all-time total). */
            Boolean dateFilter,
            /* Dataset name or id; required when the conversation has several datasets. */
            String dataset,
            /* Category field that splits every bar or line into one part per value. */
            String series,
            /* Conditions of this chart alone, all of which must hold. */
            List<Filter> filter,
            /* Axis bounds, marked points and lines; null for none. */
            Reading reading,
            /* What the cells of an indicator trend show; null for other charts. */
            Trend trend,
            /* Colours of this chart alone; null when it goes with the page. */
            Paint paint) {
        public Chart(
                String type,
                String title,
                List<String> dimensions,
                List<Measure> measures,
                Sort sort,
                Integer limit,
                Integer width,
                Integer height,
                String granularity,
                String section,
                Boolean dateFilter,
                String dataset,
                String series,
                List<Filter> filter,
                Reading reading,
                Trend trend) {
            this(
                    type,
                    title,
                    dimensions,
                    measures,
                    sort,
                    limit,
                    width,
                    height,
                    granularity,
                    section,
                    dateFilter,
                    dataset,
                    series,
                    filter,
                    reading,
                    trend,
                    null);
        }

        public Chart(
                String type,
                String title,
                List<String> dimensions,
                List<Measure> measures,
                Sort sort,
                Integer limit,
                Integer width,
                Integer height,
                String granularity,
                String section,
                Boolean dateFilter,
                String dataset,
                String series,
                List<Filter> filter,
                Reading reading) {
            this(
                    type,
                    title,
                    dimensions,
                    measures,
                    sort,
                    limit,
                    width,
                    height,
                    granularity,
                    section,
                    dateFilter,
                    dataset,
                    series,
                    filter,
                    reading,
                    null);
        }

        public Chart(
                String type,
                String title,
                List<String> dimensions,
                List<Measure> measures,
                Sort sort,
                Integer limit,
                Integer width,
                Integer height,
                String granularity,
                String section,
                Boolean dateFilter,
                String dataset,
                String series,
                List<Filter> filter) {
            this(
                    type,
                    title,
                    dimensions,
                    measures,
                    sort,
                    limit,
                    width,
                    height,
                    granularity,
                    section,
                    dateFilter,
                    dataset,
                    series,
                    filter,
                    null);
        }

        public Chart(
                String type,
                String title,
                List<String> dimensions,
                List<Measure> measures,
                Sort sort,
                Integer limit,
                Integer width,
                Integer height,
                String granularity,
                String section,
                Boolean dateFilter,
                String dataset) {
            this(
                    type,
                    title,
                    dimensions,
                    measures,
                    sort,
                    limit,
                    width,
                    height,
                    granularity,
                    section,
                    dateFilter,
                    dataset,
                    null,
                    null,
                    null);
        }
    }

    /**
     * Colours one chart has for itself.
     *
     * @param color a colour like {@code #2E9B5B} or the id of a {@link DataEasePalette}; null when
     *     only some parts differ from the page
     * @param parts colours of single measures or field values, by name
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Paint(
            @JsonInclude(JsonInclude.Include.NON_NULL) String color,
            @JsonInclude(JsonInclude.Include.NON_EMPTY) java.util.Map<String, String> parts) {
        public Paint {
            parts =
                    parts == null
                            ? java.util.Map.of()
                            : java.util.Collections.unmodifiableMap(
                                    new java.util.LinkedHashMap<>(parts));
        }
    }

    /**
     * @param label name shown in legends, tooltips and table headers instead of the field name
     * @param compare null for the value itself; {@code mom}: its change against the period before,
     *     {@code yoy}: against the same period a year earlier, both in percent
     * @param percent true for a share between 0 and 1 that is written in percent, else null; the
     *     platform sets it from the numbers themselves
     */
    public record Measure(
            String field,
            String agg,
            String label,
            String compare,
            @JsonInclude(JsonInclude.Include.NON_NULL) Boolean percent) {
        public Measure {
            percent = Boolean.TRUE.equals(percent) ? true : null;
        }

        public Measure(String field, String agg, String label, String compare) {
            this(field, agg, label, compare, null);
        }

        public Measure(String field, String agg, String label) {
            this(field, agg, label, null, null);
        }

        Measure percent(boolean value) {
            return new Measure(field, agg, label, compare, value);
        }
    }

    /**
     * What the cells of an indicator trend show.
     *
     * @param value {@code latest}: the last finished period; {@code total}: all chosen dates
     * @param compares comparisons under every number, e.g. {@code day_mom}; none with a total
     * @param notes explanations behind a measure's name, by field; written by the platform
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Trend(
            String value,
            List<String> compares,
            @JsonInclude(JsonInclude.Include.NON_EMPTY) java.util.Map<String, String> notes) {
        public Trend {
            compares = compares == null ? List.of() : List.copyOf(compares);
            notes = notes == null ? java.util.Map.of() : java.util.Map.copyOf(notes);
        }

        public Trend(String value, List<String> compares) {
            this(value, compares, null);
        }

        /** Whether the cells show the same, whatever the notes say. */
        boolean same(Trend o) {
            return o != null && value.equals(o.value) && compares.equals(o.compares);
        }
    }

    /**
     * One condition on the rows a chart counts, before they are counted.
     *
     * @param op in (default), not_in, contains, not_contains, not_empty; gt, ge, lt, le for
     *     numbers; recent for dates
     * @param values for recent the number of days up to yesterday: 7 or 30
     */
    public record Filter(
            String field,
            String op,
            @JsonAlias("value") @JsonFormat(with = JsonFormat.Feature.ACCEPT_SINGLE_VALUE_AS_ARRAY)
                    List<String> values) {}

    /**
     * What a chart's groups or a table's rows are put in order by.
     *
     * @param order desc, asc, or {@link #SEQUENCE}: the groups one after the other as their own
     *     meaning has it, like "0-1s", "1-2s", "&gt;5s"
     * @param values for a sequence the groups in their order; what is missing comes last
     */
    public record Sort(
            String field,
            String order,
            @JsonInclude(JsonInclude.Include.NON_EMPTY) List<String> values) {
        public static final String SEQUENCE = "sequence";

        public Sort {
            values =
                    values == null
                            ? List.of()
                            : values.stream().filter(v -> v != null && !v.isBlank()).toList();
        }

        public Sort(String field, String order) {
            this(field, order, null);
        }

        boolean inSequence() {
            return SEQUENCE.equals(order);
        }
    }

    /** Where a value axis starts and ends; without either, the chart finds its own scale. */
    public record Axis(BigDecimal min, BigDecimal max) {
        public Axis {
            min = plain(min);
            max = plain(max);
        }

        boolean automatic() {
            return min == null && max == null;
        }
    }

    /**
     * A line at a number people named.
     *
     * @param axis left, or right on a chart with two value axes
     */
    public record Target(BigDecimal value, String name, String axis) {
        public Target {
            value = plain(value);
        }
    }

    /**
     * What helps people to read a chart.
     *
     * @param axis bounds of the value axis, null when the chart finds its own scale
     * @param axisRight the same for the right one
     * @param extremes marks the highest and the lowest point
     * @param average measures with a line at their average, by the name the chart shows
     * @param decimals places the value axis is written with, null for as many as there are; the
     *     platform sets it so that an average does not end in a dozen digits
     * @param numbers whether every bar or point says its number, null for what is usual for the
     *     type
     * @param places decimals of the chart's numbers, null for as many as the platform finds right
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Reading(
            Axis axis,
            Axis axisRight,
            boolean extremes,
            List<String> average,
            List<Target> targets,
            Integer decimals,
            Integer decimalsRight,
            @JsonInclude(JsonInclude.Include.NON_NULL) Boolean numbers,
            @JsonInclude(JsonInclude.Include.NON_NULL) Integer places) {
        static final Reading NONE =
                new Reading(null, null, false, null, null, null, null, null, null);

        public Reading(
                Axis axis,
                Axis axisRight,
                boolean extremes,
                List<String> average,
                List<Target> targets,
                Integer decimals,
                Integer decimalsRight) {
            this(axis, axisRight, extremes, average, targets, decimals, decimalsRight, null, null);
        }

        public Reading {
            axis = axis == null || axis.automatic() ? null : axis;
            axisRight = axisRight == null || axisRight.automatic() ? null : axisRight;
            average = average == null ? List.of() : List.copyOf(average);
            targets = targets == null ? List.of() : List.copyOf(targets);
        }

        static Reading of(Reading r) {
            return r == null ? NONE : r;
        }

        boolean lines() {
            return !average.isEmpty() || !targets.isEmpty();
        }
    }

    /** 2000 however it was written: 2E+3, 2000.0. */
    private static BigDecimal plain(BigDecimal n) {
        if (n == null) return null;
        BigDecimal s = n.stripTrailingZeros();
        return s.scale() < 0 ? s.setScale(0) : s;
    }
}
