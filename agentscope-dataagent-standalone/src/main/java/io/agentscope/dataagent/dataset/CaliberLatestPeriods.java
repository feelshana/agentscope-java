package io.agentscope.dataagent.dataset;

import io.agentscope.dataagent.web.persistence.jpa.DatasetEntity;
import java.time.Clock;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * spec160 §17: the newest period a caliber table holds, so a caliber query that named no time is
 * answered for a concrete recent range (the last month of data) instead of a date the model
 * guesses from today. Read by the platform with the requesting user's QUERY access; cached
 * briefly because tables are refreshed at most a few times a day.
 */
@Component
public class CaliberLatestPeriods {

    static final long TTL_MILLIS = 10 * 60_000L;

    private final DatasetService datasets;
    private final MdlSeeder seeder;
    private final Clock clock;
    private final Map<String, Cached> cache = new ConcurrentHashMap<>();

    private record Cached(String value, long at) {}

    @Autowired
    public CaliberLatestPeriods(DatasetService datasets, MdlSeeder seeder) {
        this(datasets, seeder, Clock.systemUTC());
    }

    CaliberLatestPeriods(DatasetService datasets, MdlSeeder seeder, Clock clock) {
        this.datasets = Objects.requireNonNull(datasets);
        this.seeder = seeder;
        this.clock = clock;
    }

    /**
     * The newest value of {@code column} in the table behind {@code model}, or null when the
     * table is not in the group, the user cannot query it, or the value cannot be read.
     */
    public String latest(String userId, String groupId, String model, String column) {
        if (groupId == null || model == null || column == null) return null;
        DatasetEntity entity = datasetFor(userId, groupId, model);
        if (entity == null) return null;
        String key = groupId + "|" + entity.getId() + "|" + column.toLowerCase(Locale.ROOT);
        long now = clock.millis();
        Cached hit = cache.get(key);
        if (hit != null && now - hit.at() < TTL_MILLIS) return hit.value();
        String value = datasets.latestValue(entity, column);
        if (value != null) cache.put(key, new Cached(value, now));
        return value;
    }

    private DatasetEntity datasetFor(String userId, String groupId, String model) {
        java.util.List<DatasetEntity> all;
        try {
            all = datasets.listReadableForGroup(userId, groupId);
        } catch (RuntimeException e) {
            return null;
        }
        for (DatasetEntity e : all) {
            String dir = seeder == null ? null : seeder.modelDir(groupId, e.getId());
            if (model.equals(dir)) return e;
        }
        for (DatasetEntity e : all) if (model.equalsIgnoreCase(e.getTableName())) return e;
        return null;
    }
}
