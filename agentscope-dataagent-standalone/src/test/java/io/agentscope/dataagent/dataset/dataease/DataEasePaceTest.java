package io.agentscope.dataagent.dataset.dataease;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class DataEasePaceTest {
    private Instant now = Instant.parse("2030-01-01T00:00:00Z");
    private final DataEasePace pace =
            new DataEasePace(
                    new Clock() {
                        @Override
                        public ZoneId getZone() {
                            return ZoneOffset.UTC;
                        }

                        @Override
                        public Clock withZone(ZoneId zone) {
                            return this;
                        }

                        @Override
                        public Instant instant() {
                            return now;
                        }
                    });

    @Test
    void onlyAReadOfHalfAMinuteMakesADatasetSlow() {
        pace.read("1", Duration.ofMillis(29_999));
        pace.read("2", Duration.ofSeconds(30));
        pace.read("", Duration.ofSeconds(60));
        pace.read(null, Duration.ofSeconds(60));
        assertThat(pace.slow("1")).isFalse();
        assertThat(pace.slow("2")).isTrue();
        assertThat(pace.slow("")).isFalse();
        assertThat(pace.slow(null)).isFalse();
    }

    @Test
    void aQuickChartDoesNotMakeUpForASlowOneButTimeDoes() {
        pace.read("1", Duration.ofSeconds(45));
        pace.read("1", Duration.ofSeconds(1));
        now = now.plus(Duration.ofHours(23));
        assertThat(pace.slow("1")).isTrue();
        now = now.plus(Duration.ofHours(1));
        assertThat(pace.slow("1")).isFalse();
    }
}
