package io.agentscope.dataagent.dataset;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * spec181 (ADR0186): the one rule for a question without a date. A daily table is read for the
 * day before yesterday, a monthly one for last month; when that period has no rows yet, for the
 * newest earlier one that has. Only a question about a trend reads a run of periods up to it.
 */
public final class DefaultPeriods {
    /** Daily data arrives a day late, so the day before yesterday is the newest settled one. */
    static final int DAY_LAG = 2;

    /** How many days, or months, are tried before giving up. */
    static final int DAYS = 7;

    static final int MONTHS = 3;

    /** The run a trend reads, ending at the default period. */
    static final int RUN_DAYS = 30;

    static final int RUN_MONTHS = 12;

    private DefaultPeriods() {}

    static boolean monthly(String grain) {
        return "month".equals(grain);
    }

    /** The default period; a month is its first day. */
    static LocalDate expected(String grain, LocalDate today) {
        return candidates(grain, today).get(0);
    }

    static String expected(CaliberList.Time time, LocalDate today) {
        return CaliberCompiler.periodValue(time, expected(time.grain(), today));
    }

    /** The periods to try, newest first; a month is its first day. */
    static List<LocalDate> candidates(String grain, LocalDate today) {
        List<LocalDate> out = new ArrayList<>();
        if (monthly(grain))
            for (int back = 1; back <= MONTHS; back++)
                out.add(today.withDayOfMonth(1).minusMonths(back));
        else for (int back = 0; back < DAYS; back++) out.add(today.minusDays(DAY_LAG + back));
        return out;
    }

    /** The first period of the run a trend reads up to {@code last}. */
    static LocalDate runStart(String grain, LocalDate last) {
        return monthly(grain)
                ? last.withDayOfMonth(1).minusMonths(RUN_MONTHS - 1L)
                : last.minusDays(RUN_DAYS - 1L);
    }

    /** The rule with today's dates, for the part of the prompt that changes daily. */
    public static String describe(LocalDate today) {
        LocalDate month = expected("month", today);
        return "用户没说日期时：日表查前日 "
                + expected("day", today)
                + "，月表查上月 "
                + month.getYear()
                + " 年 "
                + month.getMonthValue()
                + " 月。";
    }
}
