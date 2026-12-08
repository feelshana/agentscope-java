package io.agentscope.dataagent.dataset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.agentscope.dataagent.web.persistence.jpa.DatasetEntity;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;

/** spec160 §17: the newest period of a caliber table, read with the user's access and cached. */
class CaliberLatestPeriodsTest {

    private static DatasetEntity dataset(String id, String table) {
        DatasetEntity e = new DatasetEntity();
        e.setId(id);
        e.setGroupId("g");
        e.setTableName(table);
        return e;
    }

    @Test
    void readsTheModelsTableOnceWithinTheCacheWindow() {
        DatasetService datasets = mock(DatasetService.class);
        MdlSeeder seeder = mock(MdlSeeder.class);
        DatasetEntity active = dataset("d1", "active_src");
        when(datasets.listReadableForGroup("u", "g")).thenReturn(List.of(active));
        when(seeder.modelDir("g", "d1")).thenReturn("active");
        when(datasets.latestValue(active, "period_id")).thenReturn("20261205");
        CaliberLatestPeriods periods =
                new CaliberLatestPeriods(
                        datasets, seeder, Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));
        assertThat(periods.latest("u", "g", "active", "period_id")).isEqualTo("20261205");
        assertThat(periods.latest("u", "g", "active", "period_id")).isEqualTo("20261205");
        verify(datasets, times(1)).latestValue(active, "period_id");
        // An unknown model reads nothing.
        assertThat(periods.latest("u", "g", "other", "period_id")).isNull();
    }

    @Test
    void aUserWithoutQueryAccessGetsNothing() {
        DatasetService datasets = mock(DatasetService.class);
        when(datasets.listReadableForGroup(anyString(), anyString()))
                .thenThrow(new DatasetException("无权访问", 403));
        CaliberLatestPeriods periods = new CaliberLatestPeriods(datasets, null);
        assertThat(periods.latest("intruder", "g", "active", "period_id")).isNull();
        verify(datasets, never()).latestValue(any(), anyString());
    }
}
