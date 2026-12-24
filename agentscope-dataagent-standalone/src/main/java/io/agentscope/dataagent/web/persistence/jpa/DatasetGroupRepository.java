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

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;

/** Spring Data repository for {@link DatasetGroupEntity}. */
public interface DatasetGroupRepository extends JpaRepository<DatasetGroupEntity, String> {
    String TOPIC_FILTERS =
            """
              and (:search = '' or lower(g.name) like concat('%', :search, '%')
                   or lower(g.description) like concat('%', :search, '%'))
              and (:excludeExamples = false or coalesce(g.exampleKnowledgeBase, false) = false)
              and (:activeOnly = false or g.mdlState is null or g.mdlState <> 'DELETING')
              and (:publishedOnly = false or (
                   g.mdlVersion > 0 and (g.mdlState is null or g.mdlState <> 'DELETING')
                   and coalesce(g.modelingRevision, 0) <= coalesce(g.publishedModelingRevision, 0)
                   and exists (select d.id from DatasetEntity d where d.groupId = g.id)))
            """;

    String PERSONAL_ACCESS =
            """
            g.ownerId = :userId or (:manageOnly = false and g.publicQuery = true) or exists
              (select m.id from KnowledgeBaseGrantEntity m where m.groupId = g.id and m.userId = :userId
               and (:manageOnly = false or m.role = 'MANAGE'))
            """;

    /** Reads the current group row under the transaction's write lock. */
    @org.springframework.data.jpa.repository.Lock(
            jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("select g from DatasetGroupEntity g where g.id = :id")
    java.util.Optional<DatasetGroupEntity> lockById(
            @org.springframework.data.repository.query.Param("id") String id);

    @Modifying
    @Transactional(timeout = 2)
    @Query("update DatasetGroupEntity g set g.chatCount = g.chatCount + 1 where g.id = :id")
    int incrementChatCount(@org.springframework.data.repository.query.Param("id") String id);

    /** Failure bookkeeping never merges stale metadata or modeling revisions. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Transactional
    @Query(
            "update DatasetGroupEntity g set g.mdlState = case when g.mdlVersion > 0 then"
                + " 'PUBLISHED' else 'FAILED' end, g.mdlLastError = :error, g.updatedAt = :at where"
                + " g.id = :id")
    int recordPublicationFailure(
            @org.springframework.data.repository.query.Param("id") String id,
            @org.springframework.data.repository.query.Param("error") String error,
            @org.springframework.data.repository.query.Param("at") java.time.Instant at);

    /** Commits only publication fields; concurrent metadata/revision changes are not overwritten. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Transactional
    @Query(
            "update DatasetGroupEntity g set g.mdlState = 'PUBLISHED', g.mdlVersion = :next,"
                + " g.mdlPublishedAt = :at, g.mdlLastError = null, g.updatedAt = :at,"
                + " g.publishedModelingRevision = case when coalesce(g.publishedModelingRevision,"
                + " 0) <= :revision then :revision else g.publishedModelingRevision end where g.id"
                + " = :id and g.mdlVersion = :previous")
    int commitPublication(
            @org.springframework.data.repository.query.Param("id") String id,
            @org.springframework.data.repository.query.Param("previous") int previous,
            @org.springframework.data.repository.query.Param("next") int next,
            @org.springframework.data.repository.query.Param("at") java.time.Instant at,
            @org.springframework.data.repository.query.Param("revision") long revision);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Transactional
    @Query(
            "update DatasetGroupEntity g set g.modelingRevision = coalesce(g.modelingRevision, 0) +"
                    + " 1, g.mdlState = 'DIRTY' where g.id = :id")
    void requireModeling(String id);

    /**
     * A semantic draft changed: publishing is due, but the published snapshot stays valid, so the
     * modeling revision (which stops querying) is left alone (ADR0128).
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Transactional
    @Query("update DatasetGroupEntity g set g.mdlState = 'DIRTY' where g.id = :id")
    void markDraftChanged(String id);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Transactional
    @Query(
            "update DatasetGroupEntity g set g.publishedModelingRevision = :revision where g.id ="
                    + " :id and coalesce(g.publishedModelingRevision, 0) <= :revision")
    void coverModelingRevision(String id, long revision);

    /**
     * spec098: stores a generated question without touching the rest of the row, unless the
     * modeler edited the current one.
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Transactional
    @Query(
            "update DatasetGroupEntity g set g.recommendedQuestion = :question where g.id = :id"
                    + " and (g.recommendedQuestionManual is null or g.recommendedQuestionManual ="
                    + " false)")
    void updateRecommendedQuestion(String id, String question);

    /** spec098: the modeler's own question ({@code manual}) or a fresh generated one. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Transactional
    @Query(
            "update DatasetGroupEntity g set g.recommendedQuestion = :question,"
                    + " g.recommendedQuestionManual = :manual where g.id = :id")
    void saveRecommendedQuestion(String id, String question, boolean manual);

    @Query("select g from DatasetGroupEntity g where 1 = 1 " + TOPIC_FILTERS)
    org.springframework.data.domain.Page<DatasetGroupEntity> findAdminTopics(
            String search,
            boolean publishedOnly,
            boolean activeOnly,
            boolean excludeExamples,
            org.springframework.data.domain.Pageable pageable);

    @Query("select g from DatasetGroupEntity g where (" + PERSONAL_ACCESS + ") " + TOPIC_FILTERS)
    org.springframework.data.domain.Page<DatasetGroupEntity> findPersonalTopics(
            String userId,
            boolean manageOnly,
            String search,
            boolean publishedOnly,
            boolean activeOnly,
            boolean excludeExamples,
            org.springframework.data.domain.Pageable pageable);

    @Query(
            "select g from DatasetGroupEntity g where ("
                    + PERSONAL_ACCESS
                    + " or g.id in :iamTopicIds) "
                    + TOPIC_FILTERS)
    org.springframework.data.domain.Page<DatasetGroupEntity> findPersonalAndIamTopics(
            String userId,
            boolean manageOnly,
            String search,
            boolean publishedOnly,
            boolean activeOnly,
            boolean excludeExamples,
            List<String> iamTopicIds,
            org.springframework.data.domain.Pageable pageable);

    default org.springframework.data.domain.Page<DatasetGroupEntity> findAccessible(
            String userId,
            boolean admin,
            boolean manageOnly,
            String search,
            boolean publishedOnly,
            boolean activeOnly,
            boolean excludeExamples,
            org.springframework.data.domain.Pageable pageable) {
        if (admin)
            return findAdminTopics(search, publishedOnly, activeOnly, excludeExamples, pageable);
        return findPersonalTopics(
                userId, manageOnly, search, publishedOnly, activeOnly, excludeExamples, pageable);
    }

    default org.springframework.data.domain.Page<DatasetGroupEntity> findAccessible(
            String userId,
            boolean admin,
            boolean manageOnly,
            String search,
            boolean publishedOnly,
            boolean activeOnly,
            org.springframework.data.domain.Pageable pageable) {
        return findAccessible(
                userId, admin, manageOnly, search, publishedOnly, activeOnly, false, pageable);
    }

    default org.springframework.data.domain.Page<DatasetGroupEntity> findAccessible(
            String userId,
            boolean admin,
            boolean manageOnly,
            String search,
            boolean publishedOnly,
            org.springframework.data.domain.Pageable pageable) {
        return findAccessible(userId, admin, manageOnly, search, publishedOnly, false, pageable);
    }

    @Modifying(flushAutomatically = true)
    @Query(
            """
            update DatasetGroupEntity g set g.exampleKnowledgeBase = true
            where g.id = :id and g.exampleKnowledgeBase is null
              and not exists (select d.id from DatasetEntity d where d.groupId = g.id)
            """)
    int markExampleOnFirstImport(String id);

    @Modifying
    @Query(
            """
            update DatasetGroupEntity g set g.exampleKnowledgeBase = :example,
                g.adminQueryPin = case when :example = true then null else g.adminQueryPin end
            where g.id = :id
            """)
    void setExampleKnowledgeBase(String id, boolean example);

    @Query(
            """
            select g from DatasetGroupEntity g where g.adminQueryPin is not null
              and coalesce(g.exampleKnowledgeBase, false) = false
              and g.mdlVersion > 0 and (g.mdlState is null or g.mdlState <> 'DELETING')
              and coalesce(g.modelingRevision, 0) <= coalesce(g.publishedModelingRevision, 0)
              and exists (select d.id from DatasetEntity d where d.groupId = g.id)
            """)
    Optional<DatasetGroupEntity> findQueryableAdminPin();

    @Modifying
    @Query(
            "update DatasetGroupEntity g set g.adminQueryPin = null where g.adminQueryPin is not"
                    + " null and g.id <> :id")
    void clearOtherAdminQueryPins(String id);

    @Modifying
    @Query("update DatasetGroupEntity g set g.adminQueryPin = null where g.id = :id")
    void clearAdminQueryPin(String id);

    @Modifying
    @Query(
            """
            update DatasetGroupEntity g set g.adminQueryPin = :slot
            where g.id = :id and coalesce(g.exampleKnowledgeBase, false) = false
            """)
    int setAdminQueryPin(String id, byte slot);

    @org.springframework.data.jpa.repository.Lock(
            jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("select g from DatasetGroupEntity g where g.id = :id")
    Optional<DatasetGroupEntity> findByIdForUpdate(String id);

    List<DatasetGroupEntity> findByOwnerIdOrderByCreatedAtDesc(String ownerId);

    Optional<DatasetGroupEntity> findByOwnerIdAndName(String ownerId, String name);

    /**
     * One-shot startup backfill for rows created before the specs/010 M1 mdl_* columns existed:
     * {@code ddl-auto=update} adds the columns but leaves them NULL on legacy rows, and hydrating
     * SQL NULL into the primitive {@code mdlVersion} field throws JpaSystemException on every
     * group load. Native SQL on purpose — loading the affected rows through JPA is exactly what
     * fails.
     */
    @Modifying
    @Transactional
    @Query(
            value =
                    "UPDATE dataagent_dataset_group SET mdl_version = 0, mdl_state = 'NONE'"
                            + " WHERE mdl_version IS NULL OR mdl_state IS NULL",
            nativeQuery = true)
    void backfillMdlDefaults();
}
