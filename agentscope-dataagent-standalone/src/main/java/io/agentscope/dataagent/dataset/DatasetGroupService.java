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
package io.agentscope.dataagent.dataset;

import io.agentscope.dataagent.tools.data.InMemoryDataSourceRegistry;
import io.agentscope.dataagent.web.persistence.jpa.DatasetEntity;
import io.agentscope.dataagent.web.persistence.jpa.DatasetGroupEntity;
import io.agentscope.dataagent.web.persistence.jpa.DatasetGroupRepository;
import io.agentscope.dataagent.web.persistence.jpa.DatasetKnowledgeRepository;
import io.agentscope.dataagent.web.persistence.jpa.DatasetRepository;
import jakarta.annotation.PostConstruct;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Knowledge-base (KB) lifecycle: create/list/get/delete per-user groups that containerise
 * datasets and one relationship document each. Deleting a group cascades to its datasets (physical
 * tables dropped, registry entries removed) and its knowledge document.
 */
@Service
public class DatasetGroupService {

    private KnowledgeBaseAccessService access;

    private static final Logger log = LoggerFactory.getLogger(DatasetGroupService.class);
    private static final Pattern NAME = Pattern.compile("^[\\u4e00-\\u9fa5A-Za-z0-9_-]{1,100}$");
    public static final String DEFAULT_GROUP_NAME = "默认知识库";

    private final DatasetGroupRepository groupRepository;
    private final DatasetRepository datasetRepository;
    private final DatasetKnowledgeRepository knowledgeRepository;
    private final TableProvisioner provisioner;
    private final InMemoryDataSourceRegistry registry;
    private final DatasetService datasetService;
    private final MdlPublishService mdlPublishService;

    private KnowledgeBaseDeletionService deletionService;

    private KnowledgeBaseOperations operations;

    public DatasetGroupService(
            DatasetGroupRepository groupRepository,
            DatasetRepository datasetRepository,
            DatasetKnowledgeRepository knowledgeRepository,
            TableProvisioner provisioner,
            InMemoryDataSourceRegistry registry,
            DatasetService datasetService,
            MdlPublishService mdlPublishService) {
        this.groupRepository = groupRepository;
        this.datasetRepository = datasetRepository;
        this.knowledgeRepository = knowledgeRepository;
        this.provisioner = provisioner;
        this.registry = registry;
        this.datasetService = datasetService;
        this.mdlPublishService = mdlPublishService;
    }

    /**
     * Pre-group legacy datasets (groupId null) are folded into a per-owner default KB. Runs the
     * mdl backfill first: rows created before the specs/010 M1 mdl_* columns carry SQL NULL in
     * {@code mdl_version}, and hydrating NULL into the primitive int field breaks every group
     * load — including the {@code ensureDefaultGroupId} call below.
     */
    @PostConstruct
    void assignOrphans() {
        groupRepository.backfillMdlDefaults();
        List<DatasetEntity> orphans =
                datasetRepository.findAll().stream()
                        .filter(d -> d.getGroupId() == null || d.getGroupId().isBlank())
                        .toList();
        if (orphans.isEmpty()) {
            return;
        }
        Map<String, String> defaultGroupByOwner = new HashMap<>();
        for (DatasetEntity d : orphans) {
            d.setGroupId(
                    defaultGroupByOwner.computeIfAbsent(
                            d.getOwnerId(), this::ensureDefaultGroupId));
        }
        datasetRepository.saveAll(orphans);
        log.info(
                "DatasetGroupService: assigned {} orphan dataset(s) to default KBs",
                orphans.size());
    }

    @Transactional
    public DatasetGroupEntity createGroup(String ownerId, String name, String description) {
        return createGroup(ownerId, name, description, DatasetGroupEntity.MODE_NORMAL);
    }

    /**
     * spec149 P7-2 (ADR0156): the mode is chosen here and never changed afterwards, so ordinary
     * SQL tables and caliber tables are never mixed in one knowledge base.
     */
    @Transactional
    public DatasetGroupEntity createGroup(
            String ownerId, String name, String description, String mode) {
        String chosen = mode == null || mode.isBlank() ? DatasetGroupEntity.MODE_NORMAL : mode;
        if (!DatasetGroupEntity.MODE_NORMAL.equals(chosen)
                && !DatasetGroupEntity.MODE_CALIBER.equals(chosen))
            throw new DatasetException("知识库类型只能是普通问数（NORMAL）或口径问数（CALIBER）");
        access.requireUser(ownerId);
        if (name == null || !NAME.matcher(name.trim()).matches()) {
            throw new DatasetException(
                    "KB name must be 1-100 chars of Chinese/letters/digits/'-'/'_'");
        }
        if (description != null && description.length() > 1000) {
            throw new DatasetException("KB description must not exceed 1000 chars");
        }
        groupRepository
                .findByOwnerIdAndName(ownerId, name.trim())
                .ifPresent(
                        g -> {
                            throw new DatasetException("KB name already exists: " + name, 409);
                        });
        DatasetGroupEntity group =
                new DatasetGroupEntity(
                        UUID.randomUUID().toString(),
                        ownerId,
                        name.trim(),
                        description == null ? null : description.trim());
        group.setKnowledgeMode(chosen);
        return groupRepository.save(group);
    }

    public List<DatasetGroupEntity> listGroups(String ownerId) {
        return access.visible(ownerId, null);
    }

    public List<DatasetGroupEntity> queryGroups(String userId, List<String> selected) {
        return access.visible(userId, selected == null ? List.of() : selected);
    }

    public DatasetGroupEntity queryGroup(String userId, String groupId) {
        return access.requireQuery(userId, groupId);
    }

    public org.springframework.data.domain.Page<DatasetGroupEntity> pageGroups(
            String userId,
            int page,
            int size,
            String search,
            String sort,
            boolean manageOnly,
            boolean activeOnly,
            KnowledgeBaseAccessService.Listing listing,
            boolean includeExamples) {
        return access.page(
                userId, page, size, search, sort, manageOnly, activeOnly, listing, includeExamples);
    }

    public Map<String, KnowledgeBaseAccessService.Role> roles(
            String userId, List<DatasetGroupEntity> groups) {
        return access.roles(userId, groups);
    }

    public Map<String, Long> datasetCounts(List<DatasetGroupEntity> groups) {
        Map<String, Long> counts = new HashMap<>();
        if (!groups.isEmpty())
            datasetRepository
                    .countForGroups(groups.stream().map(DatasetGroupEntity::getId).toList())
                    .forEach(c -> counts.put(c.getGroupId(), c.getTotal()));
        return counts;
    }

    public boolean deletionPending(String groupId) {
        return operations != null && operations.deletionPending(groupId);
    }

    public DatasetGroupEntity getGroup(String ownerId, String groupId) {
        return access.requireManage(ownerId, groupId);
    }

    /** Rename only a group owned by the caller; the group ID and its datasets stay unchanged. */
    @Transactional
    public DatasetGroupEntity updateGroup(
            String ownerId, String groupId, String name, String description) {
        DatasetGroupEntity group = getGroup(ownerId, groupId);
        if (name == null || !NAME.matcher(name.trim()).matches()) {
            throw new DatasetException(
                    "KB name must be 1-100 chars of Chinese/letters/digits/'-'/'_'");
        }
        if (description != null && description.length() > 1000) {
            throw new DatasetException("KB description must not exceed 1000 chars");
        }
        String newName = name.trim();
        if (!newName.equals(group.getName())) {
            groupRepository
                    .findByOwnerIdAndName(group.getOwnerId(), newName)
                    .ifPresent(
                            existing -> {
                                if (!existing.getId().equals(groupId)) {
                                    throw new DatasetException(
                                            "KB name already exists: " + newName, 409);
                                }
                            });
        }
        group.setName(newName);
        group.setDescription(description == null ? null : description.trim());
        group.setUpdatedAt(Instant.now());
        return groupRepository.save(group);
    }

    public List<DatasetEntity> listDatasets(String ownerId, String groupId) {
        DatasetGroupEntity group = getGroup(ownerId, groupId);
        return datasetRepository.findByGroupId(groupId).stream()
                .filter(d -> d.getOwnerId().equals(group.getOwnerId()))
                .toList();
    }

    public long countDatasets(String ownerId, String groupId) {
        access.requireQuery(ownerId, groupId);
        return datasetRepository.countByGroupId(groupId);
    }

    /** Best-effort popularity signal for an already authorized turn. */
    public void recordAcceptedQuestion(String groupId) {
        try {
            groupRepository.incrementChatCount(groupId);
        } catch (RuntimeException ex) {
            log.warn("Failed to count accepted question for group {}", groupId, ex);
        }
    }

    public void deleteGroup(String ownerId, String groupId) {
        deletionService.delete(
                access.requireManageForDeletion(ownerId, groupId).getOwnerId(), groupId);
    }

    /**
     * Flags a published KB as DIRTY when a semantic-modeling change (relation / cube edit) makes
     * the published MDL stale; the old snapshot keeps serving until republish (specs/010 M2).
     */
    @Transactional
    public void markMdlDirty(String ownerId, String groupId) {
        getGroup(ownerId, groupId);
        datasetService.markDraftChanged(groupId);
    }

    private String ensureDefaultGroupId(String ownerId) {
        return groupRepository
                .findByOwnerIdAndName(ownerId, DEFAULT_GROUP_NAME)
                .map(DatasetGroupEntity::getId)
                .orElseGet(
                        () ->
                                groupRepository
                                        .save(
                                                new DatasetGroupEntity(
                                                        UUID.randomUUID().toString(),
                                                        ownerId,
                                                        DEFAULT_GROUP_NAME,
                                                        "自动创建的默认知识库"))
                                        .getId());
    }

    @org.springframework.beans.factory.annotation.Autowired
    public DatasetGroupService(
            DatasetGroupRepository groupRepository,
            DatasetRepository datasetRepository,
            DatasetKnowledgeRepository knowledgeRepository,
            TableProvisioner provisioner,
            InMemoryDataSourceRegistry registry,
            DatasetService datasetService,
            MdlPublishService mdlPublishService,
            KnowledgeBaseAccessService access,
            @org.springframework.context.annotation.Lazy
                    KnowledgeBaseDeletionService deletionService,
            KnowledgeBaseOperations operations) {
        this(
                groupRepository,
                datasetRepository,
                knowledgeRepository,
                provisioner,
                registry,
                datasetService,
                mdlPublishService);
        this.access = access;
        this.deletionService = deletionService;
        this.operations = operations;
    }
}
