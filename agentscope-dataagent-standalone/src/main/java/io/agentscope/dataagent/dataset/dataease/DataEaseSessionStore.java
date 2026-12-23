package io.agentscope.dataagent.dataset.dataease;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Where "dashboard from datasets" conversations are kept, so a user can reopen them after a
 * restart and see which datasets and dashboard each one used.
 */
public interface DataEaseSessionStore {

    /** A stored conversation and when it last changed. */
    record Entry(DataEaseDashboardService.Session session, Instant updatedAt) {}

    DataEaseDashboardService.Session get(String userId, String conversationId);

    void put(String userId, DataEaseDashboardService.Session session);

    /** Forgets the user's conversation; nothing happens when there is none. */
    void delete(String userId, String conversationId);

    /** The user's conversations, most recently changed first. */
    List<Entry> list(String userId, int limit);

    /** Process-local store for tests and setups without a database. */
    final class InMemory implements DataEaseSessionStore {
        private final Map<String, Entry> entries = new ConcurrentHashMap<>();

        private static String key(String userId, String conversationId) {
            return userId + "\u0000" + conversationId;
        }

        @Override
        public DataEaseDashboardService.Session get(String userId, String conversationId) {
            Entry e = entries.get(key(userId, conversationId));
            return e == null ? null : e.session();
        }

        @Override
        public void put(String userId, DataEaseDashboardService.Session session) {
            entries.put(key(userId, session.conversationId()), new Entry(session, Instant.now()));
        }

        @Override
        public void delete(String userId, String conversationId) {
            entries.remove(key(userId, conversationId));
        }

        @Override
        public List<Entry> list(String userId, int limit) {
            String prefix = userId + "\u0000";
            return entries.entrySet().stream()
                    .filter(e -> e.getKey().startsWith(prefix))
                    .map(Map.Entry::getValue)
                    .sorted(Comparator.comparing(Entry::updatedAt).reversed())
                    .limit(limit)
                    .toList();
        }
    }
}
