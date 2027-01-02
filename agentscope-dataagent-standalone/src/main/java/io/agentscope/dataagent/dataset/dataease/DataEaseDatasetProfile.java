package io.agentscope.dataagent.dataset.dataease;

import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Sort;
import java.util.List;
import java.util.Map;

/**
 * What the fields and a sample of a dataset tell. Nobody counts the dataset itself: how many rows
 * it has, which days it covers and how many values a field holds in all stay unknown, and a sample
 * is never passed off as the whole.
 *
 * @param complete whether fields and sample have been read, or failed
 * @param dates the date fields, best choice first
 * @param textDates text fields holding dates, which cannot carry the date filter
 * @param categories number of values per category field in the sample, {@link #MANY} for more than
 *     twenty; mostly empty fields come last
 * @param sparse category fields that are empty in more than half of the sample
 * @param summarized whether the dataset holds totals already, one row for each value of a category
 * @param steps fields whose groups follow one another, with those of the sample in their order
 * @param hints how the numbers have to be reckoned
 */
public record DataEaseDatasetProfile(
        String id,
        String name,
        boolean complete,
        List<DateField> dates,
        List<String> textDates,
        Map<String, Integer> categories,
        List<String> sparse,
        boolean summarized,
        Map<String, List<String>> steps,
        Hints hints) {

    /**
     * What the sample and the last thirty days say about using the fields; what nobody could tell is
     * left out.
     *
     * @param blank fields nobody fills in
     * @param shares percentages kept as text, which can be shown but not reckoned with
     * @param tallies numbers of what happened, where a row already stands for many
     * @param single categories that have had one value only lately, with that value
     * @param idle whether nothing at all is dated within the last thirty days
     * @param fractions rates kept as a number between 0 and 1, which people read in percent
     */
    record Hints(
            List<String> blank,
            List<String> shares,
            List<String> tallies,
            Map<String, String> single,
            boolean idle,
            List<String> fractions) {
        static final Hints NONE = new Hints(List.of(), List.of(), List.of(), Map.of(), false);

        Hints(
                List<String> blank,
                List<String> shares,
                List<String> tallies,
                Map<String, String> single,
                boolean idle) {
            this(blank, shares, tallies, single, idle, List.of());
        }
    }

    DataEaseDatasetProfile(
            String id,
            String name,
            boolean complete,
            List<DateField> dates,
            List<String> textDates,
            Map<String, Integer> categories,
            List<String> sparse,
            boolean summarized,
            Map<String, List<String>> steps) {
        this(
                id,
                name,
                complete,
                dates,
                textDates,
                categories,
                sparse,
                summarized,
                steps,
                Hints.NONE);
    }

    DataEaseDatasetProfile with(Hints hints) {
        return new DataEaseDatasetProfile(
                id, name, complete, dates, textDates, categories, sparse, summarized, steps, hints);
    }

    DataEaseDatasetProfile(
            String id,
            String name,
            boolean complete,
            List<DateField> dates,
            List<String> textDates,
            Map<String, Integer> categories) {
        this(id, name, complete, dates, textDates, categories, List.of(), false, Map.of());
    }

    DataEaseDatasetProfile(
            String id,
            String name,
            boolean complete,
            List<DateField> dates,
            List<String> textDates,
            Map<String, Integer> categories,
            List<String> sparse,
            boolean summarized) {
        this(id, name, complete, dates, textDates, categories, sparse, summarized, Map.of());
    }

    /** More steps than this are no longer read one by one. */
    static final int STEPS = 20;

    /**
     * How the groups of a field follow one another; null when they have no order of their own. A
     * date kept as text is in order as it is written, also for the days still to come.
     */
    Sort inOrder(String field) {
        // Hundreds of days would be a crowd of bars; they are ranked like any other group.
        if (categories.getOrDefault(field, 0) > STEPS) return null;
        List<String> known = steps.get(field);
        if (known != null) return new Sort(field, Sort.SEQUENCE, known);
        return textDates.contains(field) ? new Sort(field, "asc") : null;
    }

    /** Counting stops here: beyond twenty values the exact number changes nothing. */
    static final int MANY = 21;

    /**
     * @param monthly whether the days in the sample all are the first of a month
     */
    public record DateField(String field, DataEaseFieldRules.DateRole role, boolean monthly) {}

    DateField date(String field) {
        for (DateField d : dates) if (d.field().equals(field)) return d;
        return null;
    }

    /**
     * "样例里 3 种" or "样例里 20 种以上"; null while unknown. However few rows the sample has, it is
     * never taken for all there are: a dataset may hold back rows of its own accord.
     */
    String valuesText(String field) {
        Integer n = categories.get(field);
        if (n == null) return null;
        return "样例里 " + (n >= MANY ? (MANY - 1) + " 种以上" : n + " 种");
    }
}
