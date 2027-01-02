package io.agentscope.dataagent.dataset.dataease;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Which datasets answer slowly, from the chart reads that happen anyway; nothing is asked to find
 * out. Known to this process only: after a restart the next slow read tells it again.
 */
final class DataEasePace {
    /** Long enough for people to wonder whether anything is happening. */
    static final Duration SLOW = Duration.ofSeconds(30);

    private static final Duration KEEP = Duration.ofDays(1);

    private final Clock clock;
    private final Map<String, Instant> slow = new ConcurrentHashMap<>();

    DataEasePace(Clock clock) {
        this.clock = clock;
    }

    /**
     * @param took until the numbers came, or until nobody waited any longer. A quick read does not
     *     make up for a slow one: another chart of the same dataset may simply ask for less.
     */
    void read(String datasetId, Duration took) {
        if (datasetId == null || datasetId.isBlank() || took.compareTo(SLOW) < 0) return;
        Instant now = clock.instant();
        slow.values().removeIf(at -> !at.plus(KEEP).isAfter(now));
        slow.put(datasetId, now);
    }

    boolean slow(String datasetId) {
        Instant at = datasetId == null ? null : slow.get(datasetId);
        return at != null && at.plus(KEEP).isAfter(clock.instant());
    }
}
