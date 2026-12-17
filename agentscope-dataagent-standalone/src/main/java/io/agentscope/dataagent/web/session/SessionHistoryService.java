/*
 * Copyright 2024-2026 the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.agentscope.dataagent.web.session;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.dataagent.runtime.DataAgentBootstrap;
import io.agentscope.dataagent.runtime.session.ConversationScopeRegistry;
import io.agentscope.dataagent.runtime.session.SessionEntry;
import io.agentscope.dataagent.runtime.session.SessionTurnParser;
import io.agentscope.dataagent.web.persistence.jpa.SessionHistoryEntity;
import io.agentscope.dataagent.web.persistence.jpa.SessionHistoryRepository;
import io.agentscope.dataagent.web.persistence.jpa.SessionMessageEntity;
import io.agentscope.dataagent.web.persistence.jpa.SessionMessageRepository;
import io.agentscope.dataagent.web.persistence.jpa.SessionRegistryRepository;
import jakarta.annotation.PreDestroy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

/**
 * Durable display history projected from the engine's append-only local transcript.
 * The engine's own context/checkpoint remains intact for resuming turns.
 * HTTP inbox requests never scan files or contact Docker.
 */
@Service
public class SessionHistoryService {
    private ConversationScopeRegistry conversationScopes;
    private ConversationHistoryTitles businessTitles;

    private final Set<String> reindexedInternalMessages = ConcurrentHashMap.newKeySet();
    private static final Logger log = LoggerFactory.getLogger(SessionHistoryService.class);
    private final DataAgentBootstrap bootstrap;
    private final SessionRegistryRepository registry;
    private final SessionHistoryRepository histories;
    private final SessionMessageRepository messages;
    private final TransactionTemplate tx;
    private final ObjectMapper mapper = new ObjectMapper();
    private final Set<String> dirty = ConcurrentHashMap.newKeySet();
    private final ScheduledExecutorService worker =
            Executors.newSingleThreadScheduledExecutor(
                    r -> {
                        Thread t = new Thread(r, "session-history-index");
                        t.setDaemon(true);
                        return t;
                    });
    private int backfillPage;
    private final Object[] locks =
            java.util.stream.IntStream.range(0, 64).mapToObj(i -> new Object()).toArray();

    private Object lock(String key) {
        return locks[Math.floorMod(key.hashCode(), locks.length)];
    }

    public SessionHistoryService(
            DataAgentBootstrap bootstrap,
            SessionRegistryRepository registry,
            SessionHistoryRepository histories,
            SessionMessageRepository messages,
            PlatformTransactionManager transactionManager) {
        this.bootstrap = bootstrap;
        this.registry = registry;
        this.histories = histories;
        this.messages = messages;
        this.tx = new TransactionTemplate(transactionManager);
    }

    @EventListener(ApplicationReadyEvent.class)
    public void start() {
        bootstrap.gateway().setHistoryObserver(dirty::add);
        bootstrap.gateway().setHistoryFlusher(this::refresh);
        worker.scheduleWithFixedDelay(this::indexBatch, 0, 1, TimeUnit.SECONDS);
    }

    private void indexBatch() {
        try {
            for (var m : messages.findByMessageRoleIsNull(PageRequest.of(0, 100))) {
                try {
                    var turn = mapper.readValue(m.payload, SessionTurnParser.TurnEntry.class);
                    m.project(turn.role(), turn.content());
                } catch (Exception invalid) {
                    m.project(null, null);
                    log.warn("Unreadable legacy history message {}", m.id);
                }
                tx.executeWithoutResult(
                        status ->
                                messages.projectLegacy(m.id, m.payload, m.messageRole, m.userText));
            }
            // Bounded legacy backfill / crash recovery. Stat files; parse only when changed.
            var page =
                    registry.findAll(
                            PageRequest.of(
                                    backfillPage,
                                    20,
                                    org.springframework.data.domain.Sort.by("sessionKey")));
            for (var s : page) dirty.add(s.getSessionKey());
            backfillPage = page.hasNext() ? backfillPage + 1 : 0;
            int count = 0;
            for (String key : dirty) {
                if (count++ >= 40) break;
                dirty.remove(key);
                try {
                    refresh(key);
                } catch (Exception e) {
                    log.warn("History indexing failed for {}", key, e);
                }
            }
        } catch (Exception e) {
            log.warn("History indexing batch failed", e);
        }
    }

    /** Serialized with deletion/reset so indexing cannot resurrect a removed transcript. */
    public void refresh(String key) {
        synchronized (lock(key)) {
            refreshLocked(key);
        }
    }

    private void refreshLocked(String key) {
        var source = registry.findById(key).orElse(null);
        if (source == null) return;
        SessionEntry entry =
                io.agentscope.dataagent.runtime.session.SessionStore.StoredEntry.fromEntity(source)
                        .toSessionEntry();
        String businessTitle = businessTitles == null ? null : businessTitles.title(entry);
        if (businessTitle != null) {
            tx.executeWithoutResult(
                    status -> {
                        if (!registry.existsById(key)) return;
                        var saved = histories.findById(key).orElse(null);
                        if (saved != null && !Objects.equals(saved.title, businessTitle)) {
                            saved.title = businessTitle;
                            if (saved.customTitle == null) saved.titleSource = "BUSINESS";
                            histories.save(saved);
                        }
                    });
        }
        Path path = transcript(entry);
        if (path == null)
            return; // A lost runtime file must never erase already saved display history.
        try {
            long stamp = Files.getLastModifiedTime(path).toMillis();
            long size = Files.size(path);
            var previous = histories.findById(key).orElse(null);
            if (previous != null
                    && Objects.equals(previous.sessionId, entry.sessionId())
                    && previous.fileStamp == stamp
                    && previous.fileSize == size
                    && path.toString().equals(previous.sourcePath)
                    && reindexedInternalMessages.contains(key)) return;
            if (previous != null
                    && Objects.equals(previous.sessionId, entry.sessionId())
                    && previous.sourcePath != null
                    && previous.sourcePath.endsWith(".log.jsonl")
                    && !path.toString().endsWith(".log.jsonl")) return;
            String content = Files.readString(path, StandardCharsets.UTF_8);
            var parsed = SessionTurnParser.parse(content);
            var turns =
                    conversationScopes == null
                            ? parsed
                            : conversationScopes.enrichTurns(entry.userId(), parsed);
            // A concurrent append or partial last line is retried by the next batch.
            if (Files.size(path) != size || Files.getLastModifiedTime(path).toMillis() != stamp)
                return;
            tx.executeWithoutResult(
                    status -> {
                        if (!registry.existsById(key)) return;
                        SessionHistoryEntity h =
                                previous != null ? previous : new SessionHistoryEntity();
                        if (previous != null
                                && (!Objects.equals(previous.sessionId, entry.sessionId())
                                        || (previous.sourcePath != null
                                                && !previous.sourcePath.endsWith(".log.jsonl")
                                                && path.toString().endsWith(".log.jsonl")))) {
                            messages.deleteBySessionKey(key);
                            messages.flush();
                            h.title = null;
                            h.preview = null;
                            h.messageCount = 0;
                        }
                        var old = new ArrayList<>(messages.findBySessionKeyOrderByPositionAsc(key));
                        var internal =
                                old.stream().filter(row -> internalPayload(row.payload)).toList();
                        if (!internal.isEmpty()) {
                            messages.deleteAll(internal);
                            messages.flush();
                            old.removeAll(internal);
                        }
                        Map<String, SessionMessageEntity> byId = new HashMap<>();
                        int nextPosition = 0;
                        for (var m : old) {
                            byId.put(m.id, m);
                            nextPosition = Math.max(nextPosition, m.position + 1);
                        }
                        List<SessionMessageEntity> changed = new ArrayList<>();
                        long activity = entry.lastActivityMs();
                        for (int i = 0; i < turns.size(); i++) {
                            var turn = turns.get(i);
                            activity = Math.max(activity, turn.timestampMs());
                            String payload;
                            try {
                                payload = mapper.writeValueAsString(turn);
                            } catch (Exception e) {
                                throw new IllegalStateException(e);
                            }
                            // Stable identities keep compaction or a shorter context fallback from
                            // overwriting earlier display messages at the same ordinal.
                            String kind =
                                    turn.toolResult() != null
                                            ? "result"
                                            : turn.toolInput() != null ? "call" : turn.role();
                            String identity =
                                    turn.id() != null
                                            ? turn.id()
                                            : "legacy:" + i + ":" + turn.timestampMs();
                            String id = messageKey(entry, kind, identity);
                            var m = byId.get(id);
                            if (m != null && payload.equals(m.payload)) continue;
                            if (m == null) {
                                m = new SessionMessageEntity();
                                m.id = id;
                                m.sessionKey = key;
                                m.position = nextPosition++;
                            }
                            m.payload = payload;
                            m.project(turn.role(), turn.content());
                            byId.put(id, m);
                            changed.add(m);
                        }
                        messages.saveAll(changed);
                        int titlePosition = Integer.MAX_VALUE;
                        int previewPosition = -1;
                        for (var m : byId.values()) {
                            SessionTurnParser.TurnEntry turn;
                            try {
                                turn =
                                        mapper.readValue(
                                                m.payload, SessionTurnParser.TurnEntry.class);
                            } catch (Exception e) {
                                throw new IllegalStateException(e);
                            }
                            if (turn.content() == null || turn.content().isBlank()) continue;
                            if ("USER".equalsIgnoreCase(turn.role())
                                    && m.position < titlePosition) {
                                h.title = shorten(turn.content().replaceAll("\\s+", " "), 40);
                                titlePosition = m.position;
                            }
                            if (m.position > previewPosition) {
                                h.preview = shorten(turn.content(), 200);
                                previewPosition = m.position;
                            }
                        }
                        if (businessTitle != null) h.title = businessTitle;
                        if (h.customTitle == null)
                            h.titleSource = businessTitle == null ? "FIRST_TURN" : "BUSINESS";
                        h.sessionKey = key;
                        h.sessionId = entry.sessionId();
                        h.activityMs = Math.max(h.activityMs, activity);
                        h.fileStamp = stamp;
                        h.fileSize = size;
                        h.sourcePath = path.toString();
                        h.messageCount = byId.size();
                        histories.save(h);
                    });
            reindexedInternalMessages.add(key);
        } catch (java.io.IOException e) {
            throw new IllegalStateException("Cannot read local transcript", e);
        }
    }

    public Path transcript(SessionEntry entry) {
        // Resolve through the correct user namespace, without accessing the sandbox filesystem.
        String gateway = segment(entry.gateKey(), "|x:agentId=");
        var agent = gateway == null ? null : bootstrap.gateway().findAgent(gateway);
        if (agent != null && agent.getWorkspaceManager() != null) {
            RuntimeContext rc = RuntimeContext.builder().userId(entry.userId()).build();
            if (conversationScopes != null) {
                String conversation = segment(entry.gateKey(), "|g:");
                if (conversation == null) conversation = segment(entry.gateKey(), "|t:");
                var selected = conversationScopes.get(entry.userId(), conversation);
                if (selected != null)
                    rc.put(
                            io.agentscope.dataagent.dataset.DatasetScope.class,
                            new io.agentscope.dataagent.dataset.DatasetScope(
                                    entry.userId(), selected));
            }
            var wm = agent.getWorkspaceManager();
            Path log = wm.resolveSessionLogFile(rc, agent.getName(), entry.sessionId());
            if (Files.isRegularFile(log)) return log;
            Path ctx = wm.resolveSessionContextFile(rc, agent.getName(), entry.sessionId());
            if (Files.isRegularFile(ctx)) return ctx;
        }
        if (entry.sessionFilePath() == null) return null;
        Path file = Path.of(entry.sessionFilePath());
        if (Files.isRegularFile(file)) return file;
        return null;
    }

    private boolean internalPayload(String payload) {
        try {
            return SessionTurnParser.isInternalMessage(
                    mapper.readTree(payload).path("id").asText());
        } catch (Exception ignored) {
            return false;
        }
    }

    private static String messageKey(SessionEntry entry, String kind, String identity) {
        return UUID.nameUUIDFromBytes(
                        (entry.sessionKey()
                                        + "\n"
                                        + entry.sessionId()
                                        + "\n"
                                        + kind
                                        + "\n"
                                        + identity)
                                .getBytes(StandardCharsets.UTF_8))
                .toString();
    }

    public void requireAnswer(SessionEntry entry, String answer) {
        String id = messageKey(entry, "ASSISTANT", answer);
        if (messages.existsById(id)) return;
        refresh(entry.sessionKey());
        if (!messages.existsById(id)
                && !messages.existsById(messageKey(entry, "assistant", answer)))
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "回答尚未保存或已删除，请刷新后重试");
    }

    public SessionHistoryEntity updateMetadata(
            SessionEntry entry, String agent, String title, Boolean pinned) {
        String key = entry.sessionKey();
        if (title == null && pinned == null
                || title != null && (title.isBlank() || title.strip().length() > 160))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "标题须为 1 到 160 个字符");
        synchronized (lock(key)) {
            return tx.execute(
                    status -> {
                        if (Boolean.TRUE.equals(pinned))
                            histories
                                    .lockOwner(entry.userId())
                                    .orElseThrow(
                                            () ->
                                                    new ResponseStatusException(
                                                            HttpStatus.NOT_FOUND));
                        var source =
                                registry.findById(key)
                                        .orElseThrow(
                                                () ->
                                                        new ResponseStatusException(
                                                                HttpStatus.NOT_FOUND));
                        if (!Objects.equals(source.getSessionId(), entry.sessionId())
                                || !Objects.equals(source.getUserId(), entry.userId()))
                            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
                        var h =
                                histories
                                        .findById(key)
                                        .orElseGet(
                                                () -> {
                                                    var fresh = new SessionHistoryEntity();
                                                    fresh.sessionKey = key;
                                                    fresh.sessionId = entry.sessionId();
                                                    fresh.activityMs = entry.lastActivityMs();
                                                    return fresh;
                                                });
                        if (title != null) {
                            h.customTitle = title.strip();
                            h.titleSource = "MANUAL";
                        }
                        if (pinned != null && pinned != h.isPinned()) {
                            if (pinned && histories.countPinned(entry.userId(), agent) >= 10)
                                throw new ResponseStatusException(
                                        HttpStatus.BAD_REQUEST, "最多置顶 10 个会话，请先取消其他置顶");
                            h.pinned = pinned;
                            h.pinnedAtMs = pinned ? System.currentTimeMillis() : null;
                        }
                        return histories.save(h);
                    });
        }
    }

    public record MessagePage(
            List<SessionTurnParser.TurnEntry> items,
            Integer nextBefore,
            boolean hasMore,
            SessionMeta meta) {}

    public record SessionMeta(String title, boolean pinned, boolean customTitled) {}

    public MessagePage page(String key, Integer before, int limit) {
        int take = Math.max(1, Math.min(limit, 100));
        var rows =
                messages.findBySessionKeyAndPositionLessThanOrderByPositionDesc(
                        key,
                        before == null ? Integer.MAX_VALUE : before,
                        PageRequest.of(0, take + 1));
        boolean more = rows.size() > take;
        if (more) rows = new ArrayList<>(rows.subList(0, take));
        Integer next = rows.isEmpty() ? null : rows.get(rows.size() - 1).position;
        List<SessionTurnParser.TurnEntry> result = new ArrayList<>();
        for (var row : rows) {
            try {
                if (!internalPayload(row.payload))
                    result.add(mapper.readValue(row.payload, SessionTurnParser.TurnEntry.class));
            } catch (Exception e) {
                throw new IllegalStateException("Invalid stored message", e);
            }
        }
        Collections.reverse(result);
        var meta =
                before != null
                        ? null
                        : histories
                                .findById(key)
                                .map(
                                        h ->
                                                new SessionMeta(
                                                        h.effectiveTitle(),
                                                        h.isPinned(),
                                                        h.customTitle != null))
                                .orElse(null);
        return new MessagePage(result, more ? next : null, more, meta);
    }

    public List<SessionTurnParser.TurnEntry> all(String key) {
        List<SessionTurnParser.TurnEntry> result = new ArrayList<>();
        for (var row : messages.findBySessionKeyOrderByPositionAsc(key)) {
            try {
                if (!internalPayload(row.payload))
                    result.add(mapper.readValue(row.payload, SessionTurnParser.TurnEntry.class));
            } catch (Exception e) {
                throw new IllegalStateException("Invalid stored message", e);
            }
        }
        return result;
    }

    public void clearExpired(String key, long cutoff, Runnable removeRuntime) {
        synchronized (lock(key)) {
            var current = registry.findById(key);
            if (current.isEmpty()
                    || current.get().getLastActivityMs() >= cutoff
                    || histories.findById(key).map(SessionHistoryEntity::isPinned).orElse(false))
                throw new SessionDeletionService.SessionBusyException(key);
            clearLocked(key, removeRuntime);
        }
    }

    public void clear(String key, Runnable removeRuntime) {
        synchronized (lock(key)) {
            clearLocked(key, removeRuntime);
        }
    }

    private void clearLocked(String key, Runnable removeRuntime) {
        removeRuntime.run();
        tx.executeWithoutResult(
                status -> {
                    messages.deleteBySessionKey(key);
                    histories.deleteById(key);
                });
        dirty.remove(key);
    }

    public static String segment(String value, String prefix) {
        if (value == null) return null;
        int start = value.indexOf(prefix);
        if (start < 0) return null;
        start += prefix.length();
        int end = value.indexOf('|', start);
        return value.substring(start, end < 0 ? value.length() : end);
    }

    private static String shorten(String value, int max) {
        value = value.strip();
        return value.length() > max ? value.substring(0, max) + "…" : value;
    }

    @PreDestroy
    public void stop() {
        worker.shutdownNow();
    }

    public SessionHistoryService(
            DataAgentBootstrap bootstrap,
            SessionRegistryRepository registry,
            SessionHistoryRepository histories,
            SessionMessageRepository messages,
            PlatformTransactionManager transactionManager,
            ConversationScopeRegistry conversationScopes) {
        this(bootstrap, registry, histories, messages, transactionManager);
        this.conversationScopes = conversationScopes;
    }

    @org.springframework.beans.factory.annotation.Autowired
    public SessionHistoryService(
            DataAgentBootstrap bootstrap,
            SessionRegistryRepository registry,
            SessionHistoryRepository histories,
            SessionMessageRepository messages,
            PlatformTransactionManager transactionManager,
            ConversationScopeRegistry conversationScopes,
            java.util.Optional<ConversationHistoryTitles> businessTitles) {
        this(bootstrap, registry, histories, messages, transactionManager, conversationScopes);
        this.businessTitles = businessTitles.orElse(null);
    }
}
