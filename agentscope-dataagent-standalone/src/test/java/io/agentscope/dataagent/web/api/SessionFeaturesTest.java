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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.agentscope.dataagent.dataset.DatasetGroupService;
import io.agentscope.dataagent.dataset.KnowledgeBaseAccessService;
import io.agentscope.dataagent.runtime.DataAgentBootstrap;
import io.agentscope.dataagent.runtime.gateway.HarnessGateway;
import io.agentscope.dataagent.runtime.session.SessionAgentManager;
import io.agentscope.dataagent.runtime.session.SessionEntry;
import io.agentscope.dataagent.runtime.session.SessionStore;
import io.agentscope.dataagent.web.catalog.AgentCatalogService;
import io.agentscope.dataagent.web.persistence.jpa.DatasetGroupEntity;
import io.agentscope.dataagent.web.persistence.jpa.DatasetGroupRepository;
import io.agentscope.dataagent.web.persistence.jpa.SavedQueryEntity;
import io.agentscope.dataagent.web.persistence.jpa.SavedQueryRepository;
import io.agentscope.dataagent.web.persistence.jpa.SessionHistoryRepository;
import io.agentscope.dataagent.web.persistence.jpa.SessionMessageRepository;
import io.agentscope.dataagent.web.persistence.jpa.SessionRegistryEntity;
import io.agentscope.dataagent.web.persistence.jpa.SessionRegistryRepository;
import io.agentscope.dataagent.web.persistence.jpa.UserEntity;
import io.agentscope.dataagent.web.persistence.jpa.UserEntityRepository;
import io.agentscope.dataagent.web.session.SessionDeletionService;
import io.agentscope.dataagent.web.session.SessionHistoryService;
import io.agentscope.dataagent.web.share.AgentAccessGuard;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.web.server.ResponseStatusException;

@SpringBootTest(
        classes = AdminHistoryHttpTest.App.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.datasource.url=jdbc:h2:mem:history_features;DB_CLOSE_DELAY=-1",
            "spring.datasource.driver-class-name=org.h2.Driver",
            "spring.datasource.username=sa",
            "spring.datasource.password=",
            "spring.jpa.hibernate.ddl-auto=create-drop",
            "spring.sql.init.mode=never",
            "dataagent.artifacts.directory=target/history-test-artifacts",
            "dataagent.jwt.secret=local-test-secret-at-least-thirty-two-bytes"
        })
@Tag("integration")
class SessionFeaturesTest {
    @Autowired UserEntityRepository users;
    @Autowired SessionRegistryRepository registry;
    @Autowired SessionHistoryRepository history;
    @Autowired SessionMessageRepository messages;
    @Autowired SavedQueryRepository saved;
    @Autowired PlatformTransactionManager tm;
    @TempDir Path files;
    final String agent = "data-agent";
    final UsernamePasswordAuthenticationToken auth =
            new UsernamePasswordAuthenticationToken("alice", null);
    final SessionAgentManager manager = mock(SessionAgentManager.class);
    final SessionDeletionService deletion = mock(SessionDeletionService.class);
    SessionHistoryService worker;
    SessionController api;
    SavedQueryController favorites;
    final DatasetGroupRepository groups = mock(DatasetGroupRepository.class);
    final DatasetGroupService groupService = mock(DatasetGroupService.class);
    final KnowledgeBaseAccessService access = mock(KnowledgeBaseAccessService.class);

    @BeforeEach
    void setup() {
        saved.deleteAll();
        messages.deleteAll();
        history.deleteAll();
        registry.deleteAll();
        users.deleteAll();
        users.save(new UserEntity("alice", "alice", "unused", "user"));
        users.save(new UserEntity("bob", "bob", "unused", "user"));
        var boot = mock(DataAgentBootstrap.class);
        var gateway = mock(HarnessGateway.class);
        when(boot.gateway()).thenReturn(gateway);
        when(gateway.sessionAgentManager()).thenReturn(manager);
        var catalog = mock(AgentCatalogService.class);
        when(catalog.peekGatewayAgentId("alice", agent)).thenReturn(agent);
        var guard = mock(AgentAccessGuard.class);
        worker = new SessionHistoryService(boot, registry, history, messages, tm);
        api = new SessionController(boot, null, catalog, worker, history, null, deletion, guard);
        favorites =
                new SavedQueryController(
                        saved, history, worker, api, groups, groupService, access, guard, tm);
    }

    @Test
    void resolvesOnlyRequestedVisibleTopicsInOneBatch() {
        var ids = List.of("older", "hidden", "deleted", "removed");
        var allowed = new DatasetGroupEntity("older", "bob", "Shared", "");
        allowed.setKnowledgeMode("CALIBER");
        var hidden = new DatasetGroupEntity("hidden", "bob", "Hidden", "");
        var deleted = new DatasetGroupEntity("deleted", "alice", "Deleting", "");
        var page = List.of(allowed, hidden, deleted);
        when(groups.findAllById(ids)).thenReturn(page);
        when(access.roles("alice", page))
                .thenReturn(
                        java.util.Map.of(
                                "older",
                                KnowledgeBaseAccessService.Role.QUERY,
                                "deleted",
                                KnowledgeBaseAccessService.Role.MANAGE));
        when(groupService.deletionPending("deleted")).thenReturn(true);
        var result =
                favorites
                        .topics(List.of("older", "hidden", "deleted", "removed", "older"), auth)
                        .block();
        assertThat(result)
                .containsExactly(
                        new SavedQueryController.Topic("older", "Shared", true, "CALIBER"));
        verify(groups).findAllById(ids);
        verify(access).roles("alice", page);
        assertThatThrownBy(
                        () ->
                                favorites
                                        .topics(java.util.Collections.nCopies(10, "older"), auth)
                                        .block())
                .isInstanceOf(ResponseStatusException.class);
    }

    @AfterEach
    void stop() {
        worker.stop();
    }

    SessionEntry session(String key, String owner) {
        var row = new SessionRegistryEntity();
        row.setSessionKey(key);
        row.setSessionId(key);
        row.setKind("main");
        row.setUserId(owner);
        row.setAgentId(agent);
        row.setGateKey("web|g:" + key + "|x:agentId=" + agent);
        row.setLastActivityMs(1000);
        row.setSessionFilePath(files.resolve(key + ".log.jsonl").toString());
        registry.save(row);
        var entry = SessionStore.StoredEntry.fromEntity(row).toSessionEntry();
        when(manager.getSession(key)).thenReturn(Optional.of(entry));
        return entry;
    }

    @Test
    void titleSurvivesReindexAndPagingMatchesOldTitles() throws Exception {
        var entry = session("old", "alice");
        for (int i = 0; i < 22; i++) session("recent" + i, "alice");
        worker.updateMetadata(entry, agent, "手工标题%", false);
        Files.writeString(
                Path.of(entry.sessionFilePath()),
                """
                {"type":"message","id":"q","role":"USER","content":"first","timestamp":1}
                """);
        worker.refresh("old");
        var h = history.findById("old").orElseThrow();
        assertThat(h.title).isEqualTo("first");
        assertThat(h.effectiveTitle()).isEqualTo("手工标题%");
        assertThat(api.inbox(agent, 20, false, null, "标题%", auth).block().items()).hasSize(1);
        var pin = session("pin", "alice");
        worker.updateMetadata(pin, agent, null, true);
        var first = api.inbox(agent, 20, false, null, "", auth).block();
        assertThat(first.pinnedItems()).extracting("sessionKey").containsExactly("pin");
        assertThat(first.items()).hasSize(20);
        var second = api.inbox(agent, 20, false, first.nextCursor(), "", auth).block();
        assertThat(second.pinnedItems()).isNullOrEmpty();
        assertThat(second.items()).hasSize(3);
        var keys = new java.util.ArrayList<String>();
        first.items().forEach(i -> keys.add(i.sessionKey()));
        second.items().forEach(i -> keys.add(i.sessionKey()));
        assertThat(keys).doesNotHaveDuplicates().contains("old").doesNotContain("pin");
    }

    @Test
    void concurrentLastPinAndRetention() {
        for (int i = 0; i < 9; i++)
            worker.updateMetadata(session("s" + i, "alice"), agent, null, true);
        var candidates = List.of(session("a", "alice"), session("b", "alice"));
        var statuses =
                candidates.parallelStream()
                        .map(
                                entry -> {
                                    try {
                                        worker.updateMetadata(entry, agent, null, true);
                                        return 200;
                                    } catch (ResponseStatusException ex) {
                                        return ex.getStatusCode().value();
                                    }
                                })
                        .toList();
        assertThat(statuses).containsExactlyInAnyOrder(200, 400);
        var expired =
                registry.findRetentionCandidates(
                        System.currentTimeMillis() - 90L * 86400000, PageRequest.of(0, 100));
        assertThat(expired).hasSize(1);
        assertThat(expired.get(0).getSessionKey()).isIn("a", "b");
    }

    @Test
    void partialBatch() throws Exception {
        var good = session("ok", "alice");
        var busy = session("running", "alice");
        var other = session("other", "bob");
        doThrow(new SessionDeletionService.SessionBusyException("running"))
                .when(deletion)
                .delete(busy);
        var res =
                api.batchDelete(
                                agent,
                                new SessionController.BatchDeleteRequest(
                                        List.of("ok", "running", "other", "ok")),
                                auth)
                        .block();
        assertThat(res.deleted()).containsExactly("ok");
        assertThat(res.failed()).extracting("key").containsExactly("running", "other");
        verify(deletion).delete(good);
        verify(deletion, never()).delete(other);
    }

    @Test
    void savedQuestionsStayPrivateAndSurviveHistoryRemoval() throws Exception {
        var entry = session("chat", "alice");
        Files.writeString(
                Path.of(entry.sessionFilePath()),
                """
                {"type":"message","id":"q","role":"USER","content":"first","timestamp":1}
                {"type":"message","id":"a1","role":"ASSISTANT","content":"answer","timestamp":2}
                {"type":"message","id":"a2","role":"ASSISTANT","content":"another","timestamp":3}
                """);
        var req =
                new SavedQueryController.Request(
                        agent, null, "问", "revoked", "旧主题", "chat", "a1", false);
        assertThatThrownBy(
                        () ->
                                favorites
                                        .create(
                                                new SavedQueryController.Request(
                                                        agent, null, "问", null, null, "chat", "q",
                                                        false),
                                                auth)
                                        .block())
                .isInstanceOf(ResponseStatusException.class);
        var results =
                reactor.core.publisher.Flux.merge(
                                favorites.create(req, auth), favorites.create(req, auth))
                        .collectList()
                        .block();
        assertThat(results).hasSize(2);
        var first = results.get(0).getBody();
        assertThat(first.groupId()).isEqualTo("revoked");
        assertThat(first.groupName()).isEqualTo("旧主题");
        assertThatThrownBy(
                        () ->
                                favorites
                                        .edit(
                                                first.id(),
                                                new SavedQueryController.Request(
                                                        agent, "标题", "问", "another", "其他", null,
                                                        null, false),
                                                auth)
                                        .block())
                .isInstanceOf(ResponseStatusException.class);
        assertThat(results.get(1).getBody().id()).isEqualTo(first.id());
        assertThat(favorites.create(req, auth).block().getBody().id()).isEqualTo(first.id());
        assertThat(saved.count()).isOne();
        var bob = new UsernamePasswordAuthenticationToken("bob", null);
        var update =
                new SavedQueryController.Request(agent, "标题", "新问题", null, null, null, null, false);
        assertThatThrownBy(() -> favorites.edit(first.id(), update, bob).block())
                .isInstanceOf(ResponseStatusException.class);
        favorites.delete(first.id(), bob).block();
        var edited = favorites.edit(first.id(), update, auth).block();
        assertThat(edited.title()).isEqualTo("标题");
        assertThat(edited.question()).isEqualTo("新问题");
        favorites.use(first.id(), auth).block();
        saved.saveAll(
                IntStream.range(1, 200)
                        .mapToObj(
                                i -> {
                                    var row = new SavedQueryEntity();
                                    row.id = "id" + i;
                                    row.userId = "alice";
                                    row.agentId = agent;
                                    row.title = "t";
                                    row.question = "q";
                                    row.sourceAnswerId = "answer" + i;
                                    return row;
                                })
                        .toList());
        assertThatThrownBy(
                        () ->
                                favorites
                                        .create(
                                                new SavedQueryController.Request(
                                                        agent, null, "第二问", null, null, "chat",
                                                        "a2", false),
                                                auth)
                                        .block())
                .isInstanceOfSatisfying(
                        ResponseStatusException.class,
                        ex -> assertThat(ex.getStatusCode().value()).isEqualTo(400));
        registry.deleteAll();
        assertThat(favorites.list(agent, auth).block())
                .hasSize(200)
                .first()
                .extracting("id")
                .isEqualTo(first.id());
        favorites.delete(first.id(), auth).block();
        assertThat(saved.count()).isEqualTo(199);
    }
}
