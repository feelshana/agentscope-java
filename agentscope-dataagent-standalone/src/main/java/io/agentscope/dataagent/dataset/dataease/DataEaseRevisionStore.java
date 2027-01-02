package io.agentscope.dataagent.dataset.dataease;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Finished dashboards as they were before each change made here, per conversation: what "undo"
 * goes back to. One conversation is changed by one thread at a time, so versions need no lock.
 */
public interface DataEaseRevisionStore {

    /** Steps kept per conversation. */
    int KEPT = 20;

    /**
     * One earlier version, as findById returned it.
     *
     * @param summary what the change after it did, null when unknown
     * @param written content id of the page that was saved here after this version, null when
     *     unknown; the page carries another one once somebody saves it in the editor
     */
    record Revision(
            String name,
            String summary,
            String canvasStyleData,
            String componentData,
            ObjectNode views,
            String written) {
        public Revision(
                String name,
                String summary,
                String canvasStyleData,
                String componentData,
                ObjectNode views) {
            this(name, summary, canvasStyleData, componentData, views, null);
        }

        Revision written(String contentId) {
            return new Revision(name, summary, canvasStyleData, componentData, views, contentId);
        }
    }

    /**
     * What can be undone.
     *
     * @param last what the newest change did, null when there is none or it is unknown
     */
    record Steps(int count, String last) {
        static final Steps NONE = new Steps(0, null);
    }

    void push(String userId, String conversationId, Revision revision);

    /** The version before the newest change, null when there is none. */
    Revision peek(String userId, String conversationId);

    /** Forgets the version before the newest change. */
    void pop(String userId, String conversationId);

    /** Keeps the content id of the page as it was saved last, with the newest version. */
    void written(String userId, String conversationId, String contentId);

    Steps steps(String userId, String conversationId);

    void delete(String userId, String conversationId);

    /** Keeps versions until the process ends: tests and setups without a database. */
    final class InMemory implements DataEaseRevisionStore {
        private final Map<String, Deque<Revision>> all = new ConcurrentHashMap<>();

        private Deque<Revision> of(String userId, String conversationId) {
            return all.computeIfAbsent(userId + ":" + conversationId, k -> new ArrayDeque<>());
        }

        @Override
        public synchronized void push(String userId, String conversationId, Revision revision) {
            Deque<Revision> stack = of(userId, conversationId);
            stack.addLast(revision);
            while (stack.size() > KEPT) stack.pollFirst();
        }

        @Override
        public synchronized Revision peek(String userId, String conversationId) {
            return of(userId, conversationId).peekLast();
        }

        @Override
        public synchronized void pop(String userId, String conversationId) {
            of(userId, conversationId).pollLast();
        }

        @Override
        public synchronized void written(String userId, String conversationId, String contentId) {
            Deque<Revision> stack = of(userId, conversationId);
            if (!stack.isEmpty()) stack.addLast(stack.pollLast().written(contentId));
        }

        @Override
        public synchronized Steps steps(String userId, String conversationId) {
            Deque<Revision> stack = of(userId, conversationId);
            return stack.isEmpty()
                    ? Steps.NONE
                    : new Steps(stack.size(), stack.peekLast().summary());
        }

        @Override
        public synchronized void delete(String userId, String conversationId) {
            all.remove(userId + ":" + conversationId);
        }
    }
}
