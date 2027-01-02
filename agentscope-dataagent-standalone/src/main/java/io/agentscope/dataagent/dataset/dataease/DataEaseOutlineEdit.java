package io.agentscope.dataagent.dataset.dataease;

import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Axis;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.DateFilter;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Filter;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Measure;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Sort;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Target;
import io.agentscope.dataagent.dataset.dataease.DataEaseReading.Wanted;
import java.util.List;
import java.util.Map;

/**
 * A change to an outline, from a click or from the assistant. It says the same things in the same
 * words as a {@link DataEaseDashboardEdit}, plus what only an outline has; whatever it leaves out
 * stays as it is.
 *
 * @param swap pairs of charts that trade places
 * @param dateFilter default period of the page's date filter
 * @param dateFilterOn whether the page has a date filter at all
 * @param datasets changes to a dataset's block
 * @param theme new look of the whole page
 * @param layout new arrangement of the whole page
 * @param palette new colours of all charts
 */
public record DataEaseOutlineEdit(
        String title,
        String audience,
        DateFilter dateFilter,
        Boolean dateFilterOn,
        List<Block> datasets,
        List<Update> update,
        List<Add> add,
        List<String> remove,
        List<List<String>> swap,
        String theme,
        String layout,
        String palette) {

    public DataEaseOutlineEdit(
            String title,
            String audience,
            DateFilter dateFilter,
            Boolean dateFilterOn,
            List<Block> datasets,
            List<Update> update,
            List<Add> add,
            List<String> remove,
            List<List<String>> swap) {
        this(
                title,
                audience,
                dateFilter,
                dateFilterOn,
                datasets,
                update,
                add,
                remove,
                swap,
                null,
                null,
                null);
    }

    /**
     * The same change for the dashboard made from an outline, whose charts have other ids there.
     * Null when it changes what only an outline has.
     */
    DataEaseDashboardEdit forDashboard(DataEaseOutline made) {
        if (audience != null || dateFilterOn != null || datasets != null && !datasets.isEmpty())
            return null;
        java.util.function.UnaryOperator<String> id =
                old -> {
                    DataEaseOutline.Item i = old == null ? null : made.item(old);
                    return i == null || i.viewId() == null ? old : i.viewId();
                };
        return new DataEaseDashboardEdit(
                each(
                        update,
                        u ->
                                new DataEaseDashboardEdit.Update(
                                        id.apply(u.id()),
                                        u.type(),
                                        u.title(),
                                        null,
                                        u.dimensions(),
                                        u.measures(),
                                        u.sort(),
                                        u.limit(),
                                        u.granularity(),
                                        u.dateFilter(),
                                        null,
                                        u.series(),
                                        u.filter(),
                                        u.axis(),
                                        u.axisRight(),
                                        u.extremes(),
                                        u.average(),
                                        u.targets(),
                                        u.value(),
                                        u.compares(),
                                        u.color(),
                                        u.colorOf(),
                                        u.numbers(),
                                        u.places(),
                                        null,
                                        null)),
                each(add, Add::forDashboard),
                each(remove, id),
                each(swap, pair -> each(pair, id)),
                title,
                null,
                dateFilter,
                theme,
                layout,
                palette);
    }

    private static <A, B> List<B> each(List<A> all, java.util.function.Function<A, B> change) {
        return all == null
                ? null
                : all.stream().map(x -> x == null ? null : change.apply(x)).toList();
    }

    /**
     * @param dataset name or id
     * @param section new heading
     * @param dateField date field to filter its charts by
     * @param linked puts all its charts under the date filter, or takes them all off
     */
    public record Block(String dataset, String section, String dateField, Boolean linked) {}

    /** Changes to one chart: a property left out keeps its current setting. */
    public record Update(
            String id,
            String type,
            String title,
            String question,
            List<String> dimensions,
            List<Measure> measures,
            Sort sort,
            /* 0 shows everything again. */
            Integer limit,
            String granularity,
            Boolean dateFilter,
            /* Field to split by; empty puts the parts together again. */
            String series,
            /* All conditions of this chart; an empty list takes them off. */
            List<Filter> filter,
            /* Bounds of the value axis; {} lets the chart find its own again. */
            Axis axis,
            Axis axisRight,
            Boolean extremes,
            /* Every measure to draw an average of; an empty list takes the lines off. */
            List<String> average,
            /* Every target line; an empty list takes them off. */
            List<Target> targets,
            /* Indicator trend: latest or total. */
            String value,
            /* Its comparisons, for all measures; an empty list takes them off. */
            List<String> compares,
            /* One colour or a set of colours for this chart alone; empty goes with the page again. */
            String color,
            /* Colours for some of its measures or field values, by name; empty for the usual one. */
            Map<String, String> colorOf,
            /* Whether every bar or point says its number; null for what is usual for the type. */
            Boolean numbers,
            /* Decimals of its numbers, -1 for as many as the platform finds right. */
            Integer places) {
        Wanted reading() {
            return new Wanted(axis, axisRight, extremes, average, targets, numbers, places);
        }

        public Update(
                String id,
                String type,
                String title,
                String question,
                List<String> dimensions,
                List<Measure> measures,
                Sort sort,
                Integer limit,
                String granularity,
                Boolean dateFilter,
                String series,
                List<Filter> filter) {
            this(
                    id,
                    type,
                    title,
                    question,
                    dimensions,
                    measures,
                    sort,
                    limit,
                    granularity,
                    dateFilter,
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
                    null);
        }

        public Update(
                String id,
                String type,
                String title,
                String question,
                List<String> dimensions,
                List<Measure> measures,
                Sort sort,
                Integer limit,
                String granularity,
                Boolean dateFilter) {
            this(
                    id,
                    type,
                    title,
                    question,
                    dimensions,
                    measures,
                    sort,
                    limit,
                    granularity,
                    dateFilter,
                    null,
                    null);
        }
    }

    /**
     * @param section the heading the chart was meant for; an outline has one per dataset, so it
     *     only names the dataset's block when nothing else does
     */
    public record Add(
            String type,
            String title,
            String question,
            String dataset,
            List<String> dimensions,
            List<Measure> measures,
            Sort sort,
            Integer limit,
            String granularity,
            Boolean dateFilter,
            String section,
            String series,
            List<Filter> filter,
            Axis axis,
            Axis axisRight,
            Boolean extremes,
            List<String> average,
            List<Target> targets,
            String value,
            List<String> compares,
            String color,
            Map<String, String> colorOf,
            /* Whether every bar or point says its number; null for what is usual for the type. */
            Boolean numbers,
            /* Decimals of its numbers, -1 for as many as the platform finds right. */
            Integer places) {
        Wanted reading() {
            return new Wanted(axis, axisRight, extremes, average, targets, numbers, places);
        }

        /** The same chart of some of the rows only. */
        Add only(List<Filter> rows) {
            return new Add(
                    type,
                    title,
                    question,
                    dataset,
                    dimensions,
                    measures,
                    sort,
                    limit,
                    granularity,
                    dateFilter,
                    section,
                    series,
                    rows,
                    axis,
                    axisRight,
                    extremes,
                    average,
                    targets,
                    value,
                    compares,
                    color,
                    colorOf,
                    numbers,
                    places);
        }

        /** The same chart for the dashboard made from an outline. */
        DataEaseDashboardEdit.Add forDashboard() {
            return new DataEaseDashboardEdit.Add(
                    type,
                    title,
                    dataset,
                    dimensions,
                    measures,
                    sort,
                    limit,
                    granularity,
                    null,
                    null,
                    section,
                    dateFilter,
                    null,
                    series,
                    filter,
                    axis,
                    axisRight,
                    extremes,
                    average,
                    targets,
                    value,
                    compares,
                    color,
                    colorOf,
                    numbers,
                    places,
                    null,
                    null);
        }

        public Add(
                String type,
                String title,
                String question,
                String dataset,
                List<String> dimensions,
                List<Measure> measures,
                Sort sort,
                Integer limit,
                String granularity,
                Boolean dateFilter) {
            this(
                    type,
                    title,
                    question,
                    dataset,
                    dimensions,
                    measures,
                    sort,
                    limit,
                    granularity,
                    dateFilter,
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
                    null,
                    null);
        }
    }

    /**
     * A set of charts for the whole page or for some datasets, as the assistant proposes it.
     *
     * @param replace datasets whose present charts give way, "*" for all; the others keep theirs
     */
    public record Proposal(
            String title,
            String audience,
            DateFilter dateFilter,
            List<Block> datasets,
            List<Add> charts,
            List<String> replace,
            String theme,
            String layout,
            String palette) {}
}
