package io.agentscope.dataagent.dataset.dataease;

import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

/** Outlines of "dashboard from datasets" conversations, version by version, per user. */
public interface DataEaseOutlineStore {
    /** Versions kept per conversation, for undo. */
    int KEPT = 20;

    /** The newest version, null when the conversation has no outline. */
    DataEaseOutline latest(String userId, String conversationId);

    /** One version, null when it is gone. */
    DataEaseOutline version(String userId, String conversationId, int version);

    /** Adds a version; false when that number is taken, i.e. someone else saved first. */
    boolean add(String userId, String conversationId, DataEaseOutline outline);

    /** Writes over a version that exists: its status or the ids of the finished charts. */
    void update(String userId, String conversationId, DataEaseOutline outline);

    void delete(String userId, String conversationId);

    /** Keeps outlines until the process ends: tests and setups without a database. */
    final class InMemory implements DataEaseOutlineStore {
        private final Map<String, TreeMap<Integer, DataEaseOutline>> all =
                new ConcurrentHashMap<>();

        private TreeMap<Integer, DataEaseOutline> of(String userId, String conversationId) {
            return all.computeIfAbsent(userId + ":" + conversationId, k -> new TreeMap<>());
        }

        @Override
        public synchronized DataEaseOutline latest(String userId, String conversationId) {
            var last = of(userId, conversationId).lastEntry();
            return last == null ? null : last.getValue();
        }

        @Override
        public synchronized DataEaseOutline version(
                String userId, String conversationId, int version) {
            return of(userId, conversationId).get(version);
        }

        @Override
        public synchronized boolean add(
                String userId, String conversationId, DataEaseOutline outline) {
            var versions = of(userId, conversationId);
            if (versions.putIfAbsent(outline.version(), outline) != null) return false;
            while (versions.size() > KEPT) versions.pollFirstEntry();
            return true;
        }

        @Override
        public synchronized void update(
                String userId, String conversationId, DataEaseOutline outline) {
            of(userId, conversationId).put(outline.version(), outline);
        }

        @Override
        public synchronized void delete(String userId, String conversationId) {
            all.remove(userId + ":" + conversationId);
        }
    }
}
