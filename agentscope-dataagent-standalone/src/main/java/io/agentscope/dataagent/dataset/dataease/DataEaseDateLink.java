package io.agentscope.dataagent.dataset.dataease;

import com.fasterxml.jackson.annotation.JsonIgnore;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;

/**
 * Whether the page's date filter can and by default does cover a dataset's charts. Only a date
 * field of the dataset can carry the filter; what the platform cannot tell stays linked, as a
 * chart without data shows at once while a wrongly filtered total does not.
 *
 * @param field date field the filter uses, null when the dataset has none
 * @param reason what people should know about it, null when there is nothing special
 */
public record DataEaseDateLink(State state, String field, String latest, String reason) {
    /** Days without new data after which a dataset counts as stopped: the default window. */
    static final int STALE_DAYS = 30;

    private static final int STALE_MONTHLY_DAYS = 100;

    public enum State {
        LINKABLE,
        /** A list of things that exist: totals mean "so far", filtered they mean "new". */
        CREATED_ONLY,
        STALE,
        MONTHLY,
        NO_DATE_FIELD
    }

    @JsonIgnore
    boolean linkable() {
        return state != State.NO_DATE_FIELD;
    }

    @JsonIgnore
    boolean linkedByDefault() {
        return state == State.LINKABLE;
    }

    /**
     * @param chosen the date field people picked, null for the best one
     */
    static DataEaseDateLink of(DataEaseDatasetProfile profile, String chosen, LocalDate today) {
        if (profile.dates().isEmpty())
            return new DataEaseDateLink(
                    State.NO_DATE_FIELD,
                    null,
                    null,
                    profile.textDates().isEmpty()
                            ? "没有日期字段，不能关联日期筛选"
                            : "「" + profile.textDates().get(0) + "」存成了文本，先在自助报表里把它改成日期类型，才能关联日期筛选");
        DataEaseDatasetProfile.DateField date = chosen == null ? null : profile.date(chosen);
        if (date == null) date = profile.dates().get(0);
        String field = date.field();
        String latest = date.latest();
        boolean list =
                date.role() != DataEaseFieldRules.DateRole.BUSINESS
                        && !DataEaseFieldRules.events(profile.name());
        if (list)
            return new DataEaseDateLink(
                    State.CREATED_ONLY,
                    field,
                    latest,
                    date.role() == DataEaseFieldRules.DateRole.CREATED
                            ? "看的是累计总数；关联后变成所选时间内新增的"
                            : "看的是全部数据；关联后只统计「" + field + "」在所选时间内的");
        LocalDate last = day(latest);
        if (last != null
                && last.isBefore(today.minusDays(date.monthly() ? STALE_MONTHLY_DAYS : STALE_DAYS)))
            return new DataEaseDateLink(
                    State.STALE, field, latest, "数据只到 " + latest + "，关联后可能没有数据");
        if (date.monthly())
            return new DataEaseDateLink(State.MONTHLY, field, latest, "按月汇总的数据，按天筛选没有意义");
        return new DataEaseDateLink(State.LINKABLE, field, latest, null);
    }

    static LocalDate day(String text) {
        try {
            return text == null ? null : LocalDate.parse(text);
        } catch (DateTimeParseException e) {
            return null;
        }
    }
}
