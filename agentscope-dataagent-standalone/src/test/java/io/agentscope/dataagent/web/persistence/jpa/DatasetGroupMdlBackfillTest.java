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
package io.agentscope.dataagent.web.persistence.jpa;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.agentscope.dataagent.dataset.DatasetException;
import io.agentscope.dataagent.dataset.IamGroupAuthorization;
import io.agentscope.dataagent.dataset.KnowledgeBaseAccessService;
import io.agentscope.dataagent.dataset.KnowledgeBaseAccessService.Listing;
import io.agentscope.dataagent.dataset.KnowledgeBaseOperations;
import io.agentscope.dataagent.dataset.MdlCatalog;
import io.agentscope.dataagent.dataset.PublicKnowledgeBaseService;
import io.agentscope.dataagent.web.auth.UserStore;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.jpa.JpaSystemException;
import org.springframework.test.context.TestPropertySource;

/**
 * Locks the legacy-row compatibility contract of the specs/010 M1 {@code mdl_*} columns: groups
 * created before the columns existed carry SQL NULL in {@code mdl_version} (ddl-auto=update adds
 * columns but never backfills them), and hydrating NULL into the primitive {@code mdlVersion}
 * field throws JpaSystemException on every load — the knowledge-base list endpoint fails with
 * 500. {@code backfillMdlDefaults}, invoked first thing in {@code
 * DatasetGroupService#assignOrphans} at startup, must make those rows loadable again.
 */
@DataJpaTest
@TestPropertySource(properties = {"spring.sql.init.mode=never"})
@Tag("integration")
class DatasetGroupMdlBackfillTest {

    @Autowired private DatasetGroupRepository repository;
    @Autowired private DatasetRepository datasets;
    @Autowired private KnowledgeBaseGrantRepository grants;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private EntityManager entityManager;

    /**
     * Inserts a row exactly as a pre-M1 schema left it: NULL mdl_state and NULL mdl_version. The
     * ALTER is needed because create-drop DDL maps the primitive int column as NOT NULL, while
     * ddl-auto=update on an existing table adds it nullable.
     */
    private void insertLegacyRow(String id) {
        jdbcTemplate.execute(
                "ALTER TABLE dataagent_dataset_group ALTER COLUMN mdl_version SET NULL");
        jdbcTemplate.update(
                "INSERT INTO dataagent_dataset_group"
                        + " (group_id, owner_id, name, created_at, updated_at, mdl_state,"
                        + " mdl_version) VALUES (?, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP,"
                        + " NULL, NULL)",
                id,
                "legacy-owner",
                "Legacy KB");
    }

    @Test
    void nullMdlVersionBreaksEntityLoad() {
        insertLegacyRow("legacy-null");

        // The guarded regression: primitive int field + SQL NULL column = JpaSystemException.
        assertThatThrownBy(() -> repository.findById("legacy-null"))
                .isInstanceOf(JpaSystemException.class);
    }

    @Test
    void backfillRestoresLegacyRows() {
        insertLegacyRow("legacy-backfill");

        repository.backfillMdlDefaults();

        DatasetGroupEntity reloaded = repository.findById("legacy-backfill").orElseThrow();
        assertThat(reloaded.getMdlVersion()).isZero();
        assertThat(reloaded.getMdlState()).isEqualTo("NONE");
    }

    @Test
    void newestQueryableCandidatesIncludeSharedAndPublicButSkipDraftsAndPrivateGroups() {
        saveCandidate("owned", "reader", 1, 1, true);
        saveCandidate("public", "other", 2, 1, true).setPublicQuery(true);
        saveCandidate("granted", "other", 3, 1, true);
        var grant = new KnowledgeBaseGrantEntity("granted", "reader");
        grant.grant("QUERY", "other");
        grants.save(grant);
        saveCandidate("private", "other", 4, 1, true);
        saveCandidate("draft", "reader", 5, 0, true);
        saveCandidate("empty", "reader", 6, 1, false);
        saveCandidate("deleting", "reader", 7, 1, true).setMdlState("DELETING");
        saveCandidate("changed-data", "reader", 8, 1, true);
        repository.requireModeling("changed-data");
        repository.markDraftChanged("granted");

        var ordering = Sort.by("createdAt").descending().and(Sort.by("id"));
        var candidates =
                repository.findAccessible(
                        "reader", false, false, "", true, PageRequest.of(0, 20, ordering));
        assertThat(candidates.getContent())
                .extracting(DatasetGroupEntity::getId)
                .containsExactly("granted", "public", "owned");
    }

    @Test
    void modelingListPaginatesAfterSearchAccessAndDeletionFilters() {
        for (int i = 1; i <= 12; i++) saveCandidate("sales-" + i, "reader", i, 0, false);
        saveCandidate("sales-private", "other", 13, 0, false);
        saveCandidate("sales-deleting", "reader", 14, 0, false).setMdlState("DELETING");
        saveCandidate("stock", "reader", 15, 0, false);

        var ordering = Sort.by("createdAt").descending().and(Sort.by("id"));
        var first =
                repository.findAccessible(
                        "reader",
                        false,
                        false,
                        "sales",
                        false,
                        true,
                        PageRequest.of(0, 10, ordering));
        var second =
                repository.findAccessible(
                        "reader",
                        false,
                        false,
                        "sales",
                        false,
                        true,
                        PageRequest.of(1, 10, ordering));

        assertThat(first.getTotalElements()).isEqualTo(12);
        assertThat(first.getContent()).hasSize(10);
        assertThat(first.getContent().get(0).getId()).isEqualTo("sales-12");
        assertThat(second.getContent())
                .extracting(DatasetGroupEntity::getId)
                .containsExactly("sales-2", "sales-1");
    }

    @Test
    void automaticExampleClassificationRequiresAnEmptyGroupAndRespectsManualChoice() {
        saveCandidate("sample", "reader", 1, 0, false);
        saveCandidate("business", "reader", 2, 0, true);
        saveCandidate("manual", "reader", 3, 0, false);
        repository.flush();
        repository.setExampleKnowledgeBase("manual", false);

        assertThat(repository.markExampleOnFirstImport("sample")).isOne();
        assertThat(repository.markExampleOnFirstImport("sample")).isZero();
        assertThat(repository.markExampleOnFirstImport("business")).isZero();
        assertThat(repository.markExampleOnFirstImport("manual")).isZero();
        entityManager.clear();
        assertThat(repository.findById("sample").orElseThrow().isExampleKnowledgeBase()).isTrue();
        var manual = repository.findById("manual").orElseThrow();
        assertThat(manual.hasExampleClassification()).isTrue();
        assertThat(manual.isExampleKnowledgeBase()).isFalse();
    }

    @Test
    void visitsSurviveMetadataEditsAndOrderOnlyVisibleTopicsBeforePaging() {
        var popular = saveCandidate("popular", "reader", 1, 1, false);
        popular.setUpdatedAt(Instant.ofEpochSecond(5));
        saveCandidate("new", "reader", 4, 1, false);
        saveCandidate("tie-b", "reader", 3, 1, false);
        saveCandidate("tie-a", "reader", 3, 1, false);
        saveCandidate("hidden", "other", 6, 1, false);
        repository.flush();
        entityManager.clear();
        assertThat(popular.getChatCount()).isZero();
        for (String id : List.of("popular", "popular", "hidden", "hidden"))
            assertThat(repository.incrementChatCount(id)).isOne();
        assertThat(repository.findById("popular").orElseThrow().getUpdatedAt())
                .isEqualTo(Instant.ofEpochSecond(5));
        entityManager.clear();
        popular.setDescription("changed");
        repository.saveAndFlush(popular);
        entityManager.clear();
        assertThat(repository.findById("popular").orElseThrow().getChatCount()).isEqualTo(2);

        var users = mock(UserStore.class);
        when(users.findById("reader"))
                .thenReturn(
                        Optional.of(
                                new UserStore.UserRecord("reader", "reader", "", List.of("user"))));
        var access =
                new KnowledgeBaseAccessService(
                        repository,
                        grants,
                        users,
                        mock(KnowledgeBaseOperations.class),
                        mock(IamGroupAuthorization.class));
        var first = access.page("reader", 0, 2, "", "visits", false, false, Listing.LIBRARY, false);
        assertThat(first.getTotalElements()).isEqualTo(4);
        assertThat(first.getContent())
                .extracting(DatasetGroupEntity::getId)
                .containsExactly("popular", "new");
        assertThat(
                        access.page(
                                        "reader",
                                        1,
                                        2,
                                        "",
                                        "visits",
                                        false,
                                        false,
                                        Listing.LIBRARY,
                                        false)
                                .getContent())
                .extracting(DatasetGroupEntity::getId)
                .containsExactly("tie-a", "tie-b");
        assertThat(
                        access.page(
                                        "reader",
                                        0,
                                        1,
                                        "",
                                        "date",
                                        false,
                                        false,
                                        Listing.LIBRARY,
                                        false)
                                .getContent())
                .extracting(DatasetGroupEntity::getId)
                .containsExactly("new");
    }

    @Test
    void administratorDiscoveryFiltersExamplesAndAppliesPinBeforePaginationOnlyInChat() {
        saveCandidate("pin", "reader", 4, 1, true).setUpdatedAt(Instant.ofEpochSecond(1));
        var recent = saveCandidate("recent", "reader", 1, 1, true);
        recent.setUpdatedAt(Instant.ofEpochSecond(3));
        recent.setPublicQuery(true);
        saveCandidate("example", "reader", 2, 1, true).setUpdatedAt(Instant.ofEpochSecond(4));
        saveCandidate("draft", "reader", 3, 0, false).setUpdatedAt(Instant.ofEpochSecond(2));
        repository.flush();
        repository.setExampleKnowledgeBase("example", true);
        entityManager.clear();

        var users = mock(UserStore.class);
        when(users.findById("admin"))
                .thenReturn(
                        Optional.of(
                                new UserStore.UserRecord("admin", "admin", "", List.of("admin"))));
        when(users.findById("reader"))
                .thenReturn(
                        Optional.of(
                                new UserStore.UserRecord("reader", "reader", "", List.of("user"))));
        var access =
                new KnowledgeBaseAccessService(
                        repository,
                        grants,
                        users,
                        mock(KnowledgeBaseOperations.class),
                        mock(IamGroupAuthorization.class));
        var catalog = mock(MdlCatalog.class);
        var mdl = Optional.of(mock(MdlCatalog.GroupMdl.class));
        when(catalog.load("pin")).thenReturn(mdl);
        when(catalog.load("recent")).thenReturn(mdl);
        var settings = new PublicKnowledgeBaseService(access, repository, entityManager, catalog);
        assertThatThrownBy(() -> settings.setExample("reader", "example", false))
                .isInstanceOfSatisfying(
                        DatasetException.class, e -> assertThat(e.status()).isEqualTo(403));
        assertThatThrownBy(() -> settings.setPinned("admin", "example", true))
                .isInstanceOfSatisfying(
                        DatasetException.class, e -> assertThat(e.status()).isEqualTo(409));
        assertThatThrownBy(() -> settings.setPinned("admin", "draft", true))
                .isInstanceOfSatisfying(
                        DatasetException.class, e -> assertThat(e.status()).isEqualTo(409));
        settings.setPinned("admin", "pin", true);
        entityManager.clear();

        var first = access.page("admin", 0, 1, "", "date", false, false, Listing.CHAT, true);
        assertThat(first.getTotalElements()).isEqualTo(3);
        assertThat(first.getContent()).extracting(DatasetGroupEntity::getId).containsExactly("pin");
        assertThat(
                        access.page("admin", 1, 1, "", "date", false, false, Listing.CHAT, false)
                                .getContent())
                .extracting(DatasetGroupEntity::getId)
                .containsExactly("recent");
        assertThat(
                        access.page(
                                        "admin",
                                        0,
                                        20,
                                        "recent",
                                        "date",
                                        false,
                                        false,
                                        Listing.CHAT,
                                        false)
                                .getContent())
                .extracting(DatasetGroupEntity::getId)
                .containsExactly("recent");
        assertThat(
                        access.page(
                                        "admin",
                                        0,
                                        20,
                                        "example",
                                        "date",
                                        false,
                                        false,
                                        Listing.CHAT,
                                        false)
                                .getContent())
                .isEmpty();
        assertThat(access.publishedPage("admin", 0).getContent())
                .extracting(DatasetGroupEntity::getId)
                .containsExactly("pin", "recent");
        assertThat(access.publishedPage("reader", 0).getContent())
                .extracting(DatasetGroupEntity::getId)
                .containsExactly("pin", "example", "recent");
        when(users.findById("viewer"))
                .thenReturn(
                        Optional.of(
                                new UserStore.UserRecord("viewer", "viewer", "", List.of("user"))));
        assertThat(access.publishedPage("viewer", 0).getContent())
                .extracting(DatasetGroupEntity::getId)
                .containsExactly("recent");
        var grant = new KnowledgeBaseGrantEntity("pin", "viewer");
        grant.grant("QUERY", "reader");
        grants.save(grant);
        assertThat(access.publishedPage("viewer", 0).getContent())
                .extracting(DatasetGroupEntity::getId)
                .containsExactly("pin", "recent");
        grants.delete(grant);
        assertThat(access.publishedPage("viewer", 0).getContent())
                .extracting(DatasetGroupEntity::getId)
                .containsExactly("recent");
        assertThat(
                        access.page("reader", 0, 20, "", "date", false, false, Listing.CHAT, false)
                                .getContent())
                .extracting(DatasetGroupEntity::getId)
                .containsExactly("example", "recent", "draft", "pin");
        assertThat(
                        access.page(
                                        "admin",
                                        0,
                                        20,
                                        "example",
                                        "date",
                                        false,
                                        false,
                                        Listing.LIBRARY,
                                        false)
                                .getContent())
                .isEmpty();
        for (var viewer : List.of("admin", "reader")) {
            assertThat(
                            access.page(
                                            viewer,
                                            0,
                                            20,
                                            "example",
                                            "date",
                                            false,
                                            false,
                                            Listing.LIBRARY,
                                            viewer.equals("admin"))
                                    .getContent())
                    .extracting(DatasetGroupEntity::getId)
                    .containsExactly("example");
            assertThat(access.requireQuery(viewer, "example").getId()).isEqualTo("example");
        }

        settings.setPinned("admin", "recent", true);
        entityManager.clear();
        assertThat(repository.findQueryableAdminPin())
                .get()
                .extracting(DatasetGroupEntity::getId)
                .isEqualTo("recent");
        assertThat(repository.findById("pin").orElseThrow().isAdminQueryPinned()).isFalse();
        settings.setExample("admin", "recent", true);
        entityManager.clear();
        assertThat(repository.findQueryableAdminPin()).isEmpty();
        assertThat(repository.findById("recent").orElseThrow().isAdminQueryPinned()).isFalse();
        settings.setExample("admin", "recent", false);
        entityManager.clear();
        assertThat(access.publishedPage("admin", 0).getContent())
                .extracting(DatasetGroupEntity::getId)
                .containsExactly("recent", "pin");
    }

    private DatasetGroupEntity saveCandidate(
            String id, String owner, int created, int version, boolean hasDataset) {
        var group = new DatasetGroupEntity(id, owner, id, "");
        group.setCreatedAt(Instant.ofEpochSecond(created));
        group.setMdlVersion(version);
        if (hasDataset) {
            var dataset = new DatasetEntity();
            dataset.setId(id);
            dataset.setGroupId(id);
            dataset.setOwnerId(owner);
            dataset.setName(id);
            dataset.setSchemaName("test");
            dataset.setTableName(id);
            datasets.save(dataset);
        }
        return repository.save(group);
    }
}
