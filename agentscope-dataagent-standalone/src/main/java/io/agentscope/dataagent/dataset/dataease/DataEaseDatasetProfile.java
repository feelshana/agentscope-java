package io.agentscope.dataagent.dataset.dataease;

import java.util.List;
import java.util.Map;

/**
 * What quick queries found out about a dataset. Everything the queries have not answered (yet) is
 * null or missing: unknown never reads as zero.
 *
 * @param complete whether every query has answered, failed or timed out
 * @param dates the date fields, best choice first
 * @param textDates text fields holding dates, which cannot carry the date filter
 * @param categories number of values per category field, {@link #MANY} for more than twenty;
 *     mostly empty fields come last
 * @param sparse category fields that are empty in more than half of the rows
 */
public record DataEaseDatasetProfile(
        String id,
        String name,
        boolean complete,
        Long rows,
        List<DateField> dates,
        List<String> textDates,
        Map<String, Integer> categories,
        List<String> sparse) {

    DataEaseDatasetProfile(
            String id,
            String name,
            boolean complete,
            Long rows,
            List<DateField> dates,
            List<String> textDates,
            Map<String, Integer> categories) {
        this(id, name, complete, rows, dates, textDates, categories, List.of());
    }

    /** Counting stops here: beyond twenty values the exact number changes nothing. */
    static final int MANY = 21;

    /**
     * @param earliest first and latest day with data (yyyy-MM-dd), null while unknown
     * @param monthly whether the latest values all fall on the first of a month
     */
    public record DateField(
            String field,
            DataEaseFieldRules.DateRole role,
            String earliest,
            String latest,
            boolean monthly) {}

    DateField date(String field) {
        for (DateField d : dates) if (d.field().equals(field)) return d;
        return null;
    }

    /** "23 个" or "20 个以上"; null while unknown. */
    String valuesText(String field) {
        Integer n = categories.get(field);
        return n == null ? null : n >= MANY ? (MANY - 1) + " 个以上" : n + " 个";
    }
}
