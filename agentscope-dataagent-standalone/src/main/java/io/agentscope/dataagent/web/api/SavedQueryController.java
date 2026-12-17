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
package io.agentscope.dataagent.web.api;

import io.agentscope.dataagent.dataset.DatasetGroupService;
import io.agentscope.dataagent.dataset.KnowledgeBaseAccessService;
import io.agentscope.dataagent.web.persistence.jpa.DatasetGroupRepository;
import io.agentscope.dataagent.web.persistence.jpa.SavedQueryEntity;
import io.agentscope.dataagent.web.persistence.jpa.SavedQueryRepository;
import io.agentscope.dataagent.web.persistence.jpa.SessionHistoryRepository;
import io.agentscope.dataagent.web.session.SessionHistoryService;
import io.agentscope.dataagent.web.share.AgentAccessGuard;
import io.agentscope.dataagent.web.share.AgentAclService.Tier;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

@RestController
@RequestMapping("/api/saved-queries")
public class SavedQueryController {
    private final SavedQueryRepository saved;
    private final SessionHistoryRepository histories;
    private final SessionHistoryService history;
    private final SessionController sessions;
    private final DatasetGroupRepository groups;
    private final DatasetGroupService groupService;
    private final KnowledgeBaseAccessService access;
    private final AgentAccessGuard guard;
    private final TransactionTemplate tx;

    public SavedQueryController(
            SavedQueryRepository saved,
            SessionHistoryRepository histories,
            SessionHistoryService history,
            SessionController sessions,
            DatasetGroupRepository groups,
            DatasetGroupService groupService,
            KnowledgeBaseAccessService access,
            AgentAccessGuard guard,
            PlatformTransactionManager tm) {
        this.saved = saved;
        this.histories = histories;
        this.history = history;
        this.sessions = sessions;
        this.groups = groups;
        this.groupService = groupService;
        this.access = access;
        this.guard = guard;
        tx = new TransactionTemplate(tm);
    }

    public record Request(
            String agentId,
            String title,
            String question,
            String groupId,
            String groupName,
            String sourceSessionKey,
            String sourceAnswerId,
            Boolean needsSelection) {}

    public record Item(
            String id,
            String agentId,
            String title,
            String question,
            String groupId,
            String groupName,
            String sourceSessionKey,
            String sourceAnswerId,
            long createdAtMs,
            long updatedAtMs,
            long lastUsedAtMs,
            boolean needsSelection) {
        static Item of(SavedQueryEntity e) {
            return new Item(
                    e.id,
                    e.agentId,
                    e.title,
                    e.question,
                    e.groupId,
                    e.groupName,
                    e.sourceSessionKey,
                    e.sourceAnswerId,
                    e.createdAtMs,
                    e.updatedAtMs,
                    e.lastUsedAtMs,
                    Boolean.TRUE.equals(e.needsSelection));
        }
    }

    public record Topic(String id, String name, boolean shared, String mode) {}

    private static ResponseStatusException invalid(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }

    private static String checked(String value, int max, String field) {
        if (value == null || value.isBlank() || value.strip().length() > max)
            throw invalid(field + "须为 1 到 " + max + " 个字符");
        return value.strip();
    }

    private static String title(String question) {
        String text = question.replaceAll("\\s+", " ");
        int end = Math.min(160, text.length());
        if (Character.isHighSurrogate(text.charAt(end - 1))) end--;
        return text.substring(0, end);
    }

    private <T> Mono<T> run(String user, String agent, Callable<T> work) {
        return Mono.fromCallable(
                        () -> {
                            guard.require(user, agent, Tier.RUN);
                            return work.call();
                        })
                .subscribeOn(Schedulers.boundedElastic());
    }

    @GetMapping
    public Mono<List<Item>> list(
            @RequestParam(defaultValue = "data-agent") String agentId, Authentication auth) {
        String user = (String) auth.getPrincipal();
        return run(
                user,
                agentId,
                () ->
                        saved
                                .findByUserIdAndAgentIdOrderByLastUsedAtMsDescIdDesc(
                                        user, agentId, PageRequest.of(0, 200))
                                .stream()
                                .map(Item::of)
                                .toList());
    }

    @PostMapping("/topics")
    public Mono<List<Topic>> topics(@RequestBody List<String> ids, Authentication auth) {
        String user = (String) auth.getPrincipal();
        return run(
                user,
                "data-agent",
                () -> {
                    if (ids.size() > 9
                            || ids.stream()
                                    .anyMatch(
                                            id -> id == null || id.isBlank() || id.length() > 128))
                        throw invalid("一次最多核对 9 个主题");
                    return available(user, ids.stream().distinct().toList());
                });
    }

    private List<Topic> available(String user, List<String> ids) {
        var page = groups.findAllById(ids);
        var roles = access.roles(user, page);
        return page.stream()
                .filter(
                        g ->
                                roles.containsKey(g.getId())
                                        && !groupService.deletionPending(g.getId())
                                        && !"DELETING".equals(g.getMdlState()))
                .map(
                        g ->
                                new Topic(
                                        g.getId(),
                                        g.getName(),
                                        !user.equals(g.getOwnerId()),
                                        g.getKnowledgeMode()))
                .toList();
    }

    private void setTopic(SavedQueryEntity row, Request req, boolean allowSnapshot) {
        row.groupId = req.groupId() == null ? null : checked(req.groupId(), 128, "分析主题");
        row.groupName = null;
        if (row.groupId == null) return;
        var topic = available(row.userId, List.of(row.groupId)).stream().findFirst();
        if (topic.isPresent()) {
            row.groupName = topic.get().name();
        } else if (!allowSnapshot) {
            throw invalid("原分析主题已不可用，请重新选择");
        } else if (req.groupName() != null && !req.groupName().isBlank()) {
            // An old answer may outlive its topic. Only retain the user's display label.
            row.groupName = checked(req.groupName(), 160, "原分析主题名称");
        }
    }

    private void lock(String user) {
        histories
                .lockOwner(user)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    @PostMapping
    public Mono<ResponseEntity<Item>> create(@RequestBody Request req, Authentication auth) {
        String user = (String) auth.getPrincipal();
        String agent = req.agentId() == null ? "data-agent" : checked(req.agentId(), 64, "助手");
        return run(
                user,
                agent,
                () -> {
                    String answer = checked(req.sourceAnswerId(), 128, "来源回答");
                    String question = checked(req.question(), 4000, "问题");
                    var existing =
                            saved.findByUserIdAndAgentIdAndSourceAnswerId(user, agent, answer);
                    if (existing.isPresent()) return ResponseEntity.ok(Item.of(existing.get()));
                    var source =
                            sessions.requireMain(
                                    agent, checked(req.sourceSessionKey(), 255, "来源会话"), user);
                    history.requireAnswer(source, answer);
                    var row = new SavedQueryEntity();
                    row.id = UUID.randomUUID().toString();
                    row.agentId = agent;
                    row.userId = user;
                    row.sourceSessionKey = source.sessionKey();
                    row.sourceAnswerId = answer;
                    row.question = question;
                    row.title =
                            req.title() == null || req.title().isBlank()
                                    ? title(question)
                                    : checked(req.title(), 160, "名称");
                    setTopic(row, req, true);
                    row.needsSelection =
                            row.groupId == null && Boolean.TRUE.equals(req.needsSelection());
                    return tx.execute(
                            status -> {
                                lock(user);
                                var duplicate =
                                        saved.findByUserIdAndAgentIdAndSourceAnswerId(
                                                user, agent, answer);
                                if (duplicate.isPresent())
                                    return ResponseEntity.ok(Item.of(duplicate.get()));
                                if (saved.countByUserIdAndAgentId(user, agent) >= 200)
                                    throw invalid("最多收藏 200 条常用查询，请先清理部分收藏");
                                row.createdAtMs =
                                        row.updatedAtMs =
                                                row.lastUsedAtMs = System.currentTimeMillis();
                                return ResponseEntity.status(HttpStatus.CREATED)
                                        .body(Item.of(saved.save(row)));
                            });
                });
    }

    @PatchMapping("/{id}")
    public Mono<Item> edit(@PathVariable String id, @RequestBody Request req, Authentication auth) {
        String user = (String) auth.getPrincipal();
        return run(
                user,
                "data-agent",
                () ->
                        tx.execute(
                                status -> {
                                    lock(user);
                                    var row =
                                            saved.findByIdAndUserId(id, user)
                                                    .orElseThrow(
                                                            () ->
                                                                    new ResponseStatusException(
                                                                            HttpStatus.NOT_FOUND));
                                    row.title = checked(req.title(), 160, "名称");
                                    if (req.question() != null) {
                                        row.question = checked(req.question(), 4000, "问题");
                                        if (!Objects.equals(req.groupId(), row.groupId))
                                            setTopic(row, req, false);
                                        row.needsSelection =
                                                row.groupId == null
                                                        && Boolean.TRUE.equals(
                                                                req.needsSelection());
                                    }
                                    row.updatedAtMs = System.currentTimeMillis();
                                    return Item.of(saved.save(row));
                                }));
    }

    @PostMapping("/{id}/use")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public Mono<Void> use(@PathVariable String id, Authentication auth) {
        String user = (String) auth.getPrincipal();
        return run(
                        user,
                        "data-agent",
                        () ->
                                tx.execute(
                                        status -> {
                                            lock(user);
                                            if (saved.touch(id, user, System.currentTimeMillis())
                                                    == 0)
                                                throw new ResponseStatusException(
                                                        HttpStatus.NOT_FOUND);
                                            return true;
                                        }))
                .then();
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public Mono<Void> delete(@PathVariable String id, Authentication auth) {
        String user = (String) auth.getPrincipal();
        return run(
                        user,
                        "data-agent",
                        () -> {
                            tx.executeWithoutResult(
                                    status -> {
                                        lock(user);
                                        saved.findByIdAndUserId(id, user).ifPresent(saved::delete);
                                    });
                            return true;
                        })
                .then();
    }
}
