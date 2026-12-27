package io.agentscope.dataagent.dataset.dataease;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonIgnore;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;

/**
 * Whether the page's date filter can and by default does cover a dataset's charts. Only a date
 * field of the dataset can carry the filter; whatever can carry it does so by
 * default, as a chart over everything makes DataEase count the whole dataset; whether there are
 * recent data at all shows as soon as the first chart is drawn.
 *
 * @param field date field the filter uses, null when the dataset has none
 * @param reason what people should know about it, null when there is nothing special
 */
public record DataEaseDateLink(State state, String field, String reason) {
    public enum State {
        /** Outlines from when the platform still looked up the latest day may say STALE. */
        @JsonAlias("STALE")
        LINKABLE,
        /** A list of things that exist: totals mean "so far", filtered they mean "new". */
        CREATED_ONLY,
        MONTHLY,
        NO_DATE_FIELD
    }

    @JsonIgnore
    boolean linkable() {
        return state != State.NO_DATE_FIELD;
    }

    @JsonIgnore
    boolean linkedByDefault() {
        return state == State.LINKABLE || state == State.CREATED_ONLY;
    }

    /** Whether the rows of a period are the ones that were added in it. */
    @JsonIgnore
    boolean fresh() {
        return state == State.CREATED_ONLY
                && DataEaseFieldRules.dateRole(field) == DataEaseFieldRules.DateRole.CREATED;
    }

    /**
     * @param chosen the date field people picked, null for the best one
     */
    static DataEaseDateLink of(DataEaseDatasetProfile profile, String chosen) {
        if (profile.dates().isEmpty())
            return new DataEaseDateLink(
                    State.NO_DATE_FIELD,
                    null,
                    profile.textDates().isEmpty()
                            ? "没有日期字段，不能关联日期筛选"
                            : "「" + profile.textDates().get(0) + "」存成了文本，先在自助报表里把它改成日期类型，才能关联日期筛选");
        DataEaseDatasetProfile.DateField date = chosen == null ? null : profile.date(chosen);
        if (date == null) date = profile.dates().get(0);
        String field = date.field();
        boolean list =
                date.role() != DataEaseFieldRules.DateRole.BUSINESS
                        && !DataEaseFieldRules.events(profile.name());
        if (list)
            return new DataEaseDateLink(
                    State.CREATED_ONLY,
                    field,
                    date.role() == DataEaseFieldRules.DateRole.CREATED
                            ? "看的是所选时间内新增的；想看全部，可以取消关联"
                            : "只统计「" + field + "」在所选时间内的；想看全部，可以取消关联");
        if (date.monthly()) return new DataEaseDateLink(State.MONTHLY, field, "按月汇总的数据，按天筛选没有意义");
        return new DataEaseDateLink(State.LINKABLE, field, null);
    }

    static LocalDate day(String text) {
        try {
            return text == null ? null : LocalDate.parse(text);
        } catch (DateTimeParseException e) {
            return null;
        }
    }
}
