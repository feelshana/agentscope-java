package io.agentscope.dataagent.dataset;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** spec178: every kind of table reads the same default date. */
class DefaultPeriodsTest {
    private static final CaliberList.Time DAY = new CaliberList.Time("d", "day", "yyyymmdd");
    private static final CaliberList.Time MONTH = new CaliberList.Time("m", "month", "yyyymm");

    @ParameterizedTest
    @CsvSource({
        "2026-12-26, 20261224, 202611",
        "2026-12-01, 20261129, 202611",
        "2026-12-31, 20261229, 202611",
        "2027-01-01, 20261230, 202612",
        "2027-01-31, 20270129, 202612",
        "2026-03-01, 20260227, 202602",
        "2028-03-01, 20280228, 202802",
        "2026-05-01, 20260429, 202604"
    })
    void allTablesReadTheDayBeforeYesterdayOrLastMonth(LocalDate today, String day, String month) {
        assertThat(CaliberQueryGate.defaultPeriod(DAY, today, null, false).to()).isEqualTo(day);
        assertThat(CaliberQueryGate.defaultPeriod(MONTH, today, null, false).to()).isEqualTo(month);
        assertThat(RowQuery.probedPeriods(DAY, today).get(0)).isEqualTo(day);
        assertThat(RowQuery.probedPeriods(MONTH, today).get(0)).isEqualTo(month);
        // 31 days before 1 December is in October; a month is counted as a month.
        assertThat(DetailDeclaration.latest(new DetailDeclaration.Time("m", "yyyymm", 31), today))
                .isEqualTo(month);
        assertThat(DetailDeclaration.latest(new DetailDeclaration.Time("d", "yyyymmdd", 0), today))
                .isEqualTo(day);
    }

    @Test
    void aDocumentedLagOfADailyTableIsKept() {
        var yesterday = new DetailDeclaration.Time("d", "yyyymmdd", 1);
        assertThat(DetailDeclaration.latest(yesterday, LocalDate.of(2026, 12, 26)))
                .isEqualTo("20261225");
        assertThat(DetailDeclaration.latestText(yesterday)).isEqualTo("1 天前");
    }

    @Test
    void anEarlierPeriodStandsInAndSaysSo() {
        var today = LocalDate.of(2026, 12, 26);
        var p = CaliberQueryGate.defaultPeriod(DAY, today, "20261222", false);
        assertThat(p.from()).isEqualTo("20261222");
        assertThat(p.notice()).contains("前日（20261224）暂无数据", "20261222");
        assertThat(CaliberQueryGate.defaultPeriod(DAY, today, "20261224", false).notice())
                .contains("已按前日（20261224）")
                .doesNotContain("暂无数据");
    }

    @Test
    void onlyATrendReadsARunOfPeriods() {
        var today = LocalDate.of(2026, 12, 26);
        var days = CaliberQueryGate.defaultPeriod(DAY, today, null, true);
        assertThat(days.from()).isEqualTo("20261125");
        assertThat(days.to()).isEqualTo("20261224");
        assertThat(days.notice()).contains("不取平均");
        var months = CaliberQueryGate.defaultPeriod(MONTH, today, null, true);
        assertThat(months.from()).isEqualTo("202512");
        assertThat(months.to()).isEqualTo("202611");
    }
}
