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

import io.agentscope.dataagent.dataset.BaselineMdlService;
import io.agentscope.dataagent.dataset.DatasetException;
import io.agentscope.dataagent.dataset.DatasetGroupService;
import io.agentscope.dataagent.dataset.DatasetService;
import io.agentscope.dataagent.dataset.DocEnhanceService;
import io.agentscope.dataagent.dataset.GraphDto;
import io.agentscope.dataagent.dataset.parser.DocxDescriptionExtractor;
import io.agentscope.dataagent.web.persistence.jpa.DatasetEntity;
import io.agentscope.dataagent.web.persistence.jpa.DatasetGroupEntity;
import io.agentscope.dataagent.web.persistence.jpa.DatasetRelationEntity;
import io.agentscope.dataagent.web.persistence.jpa.UserEntity;
import io.agentscope.dataagent.web.persistence.jpa.UserEntityRepository;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.codec.multipart.FilePart;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * Knowledge-base (KB) CRUD: named per-user containers grouping datasets. The relationship document
 * was folded into the modeling page as the "语义文档" upload (specs/028). Uploading saves source
 * material; the modeling agent performs enrichment using official Wren skills (ADR 0068).
 */
@RestController
@RequestMapping("/api/dataset-groups")
public class DatasetGroupController {

    private static final Logger log = LoggerFactory.getLogger(DatasetGroupController.class);
    private static final int MAX_KNOWLEDGE_CHARS = 20000;

    private final DatasetGroupService groupService;
    private final DatasetService datasetService;
    private final DocEnhanceService docEnhanceService;
    private final BaselineMdlService baselineMdlService;
    private final UserEntityRepository userRepository;

    @org.springframework.beans.factory.annotation.Value(
            "${dataagent.knowledge-graph.enabled:false}")
    private boolean knowledgeGraphEnabled;

    public DatasetGroupController(
            DatasetGroupService groupService,
            DatasetService datasetService,
            DocEnhanceService docEnhanceService,
            BaselineMdlService baselineMdlService,
            UserEntityRepository userRepository) {
        this.groupService = groupService;
        this.datasetService = datasetService;
        this.docEnhanceService = docEnhanceService;
        this.baselineMdlService = baselineMdlService;
        this.userRepository = userRepository;
    }

    public record GroupVO(
            String id,
            String name,
            String description,
            int datasetCount,
            long chatCount,
            int publishedVersion,
            String createdAt,
            String ownerUsername,
            boolean deletionPending,
            String role,
            boolean canManage,
            boolean canQuery,
            boolean example,
            // spec149 P7-2: NORMAL or CALIBER, fixed at creation.
            String mode) {}

    public record GroupPage(List<GroupVO> items, long total, int page, int size) {}

    /** Metadata only, for selected chat chips; does not grant access to the detail endpoint. */
    @GetMapping("/cards")
    public Mono<List<GroupVO>> cards(
            Authentication auth,
            @org.springframework.web.bind.annotation.RequestParam List<String> ids) {
        return Mono.fromCallable(
                        () -> {
                            if (ids.size() > 100)
                                throw new DatasetException("最多查询 100 个知识库卡片", 400);
                            String actor = (String) auth.getPrincipal();
                            return listVO(actor, groupService.queryGroups(actor, ids));
                        })
                .subscribeOn(Schedulers.boundedElastic())
                .onErrorMap(this::toStatus);
    }

    public record CreateGroupRequest(String name, String description, String mode) {
        public CreateGroupRequest(String name, String description) {
            this(name, description, null);
        }
    }

    public record UpdateGroupRequest(String name, String description) {}

    public record GroupDetailVO(
            GroupVO group,
            List<DatasetController.DatasetVO> datasets,
            String knowledge,
            int publishedVersion) {
        public GroupDetailVO(
                GroupVO group, List<DatasetController.DatasetVO> datasets, String knowledge) {
            this(group, datasets, knowledge, 0);
        }
    }

    @PostMapping
    public Mono<GroupVO> create(@RequestBody CreateGroupRequest req, Authentication auth) {
        String userId = (String) auth.getPrincipal();
        return Mono.fromCallable(
                        () ->
                                toVO(
                                        groupService.createGroup(
                                                userId, req.name(), req.description(), req.mode()),
                                        0))
                .subscribeOn(Schedulers.boundedElastic())
                .onErrorMap(this::toStatus);
    }

    @GetMapping
    public Mono<List<GroupVO>> list(Authentication auth) {
        String userId = (String) auth.getPrincipal();
        return Mono.fromCallable(
                        () -> {
                            return listVO(userId, groupService.listGroups(userId));
                        })
                .subscribeOn(Schedulers.boundedElastic())
                .onErrorMap(this::toStatus);
    }

    /** Explicit paged contract; the old array endpoint remains for existing clients. */
    @GetMapping("/page")
    public Mono<GroupPage> page(
            Authentication auth,
            @org.springframework.web.bind.annotation.RequestParam(defaultValue = "0") int page,
            @org.springframework.web.bind.annotation.RequestParam(defaultValue = "20") int size,
            @org.springframework.web.bind.annotation.RequestParam(defaultValue = "") String search,
            @org.springframework.web.bind.annotation.RequestParam(defaultValue = "date")
                    String sort,
            @org.springframework.web.bind.annotation.RequestParam(defaultValue = "false")
                    boolean manageOnly,
            @org.springframework.web.bind.annotation.RequestParam(defaultValue = "false")
                    boolean activeOnly,
            @org.springframework.web.bind.annotation.RequestParam(defaultValue = "GENERAL")
                    io.agentscope.dataagent.dataset.KnowledgeBaseAccessService.Listing listing,
            @org.springframework.web.bind.annotation.RequestParam(defaultValue = "false")
                    boolean includeExamples) {
        String userId = (String) auth.getPrincipal();
        return Mono.fromCallable(
                        () -> {
                            var result =
                                    groupService.pageGroups(
                                            userId,
                                            page,
                                            size,
                                            search,
                                            sort,
                                            manageOnly,
                                            activeOnly,
                                            listing,
                                            includeExamples);
                            return new GroupPage(
                                    listVO(userId, result.getContent()),
                                    result.getTotalElements(),
                                    page,
                                    size);
                        })
                .subscribeOn(Schedulers.boundedElastic())
                .onErrorMap(this::toStatus);
    }

    private List<GroupVO> listVO(String actor, List<DatasetGroupEntity> groups) {
        Map<String, String> names = new LinkedHashMap<>();
        userRepository
                .findAllById(
                        groups.stream().map(DatasetGroupEntity::getOwnerId).distinct().toList())
                .forEach(u -> names.put(u.getUserId(), u.getUsername()));
        var counts = groupService.datasetCounts(groups);
        var roles = groupService.roles(actor, groups);
        return groups.stream()
                .map(
                        g ->
                                toVO(
                                        g,
                                        counts.getOrDefault(g.getId(), 0L).intValue(),
                                        names.get(g.getOwnerId()),
                                        roles.get(g.getId())))
                .toList();
    }

    @GetMapping("/{id}")
    public Mono<GroupDetailVO> detail(@PathVariable String id, Authentication auth) {
        String userId = (String) auth.getPrincipal();
        return Mono.fromCallable(
                        () -> {
                            DatasetGroupEntity group = groupService.queryGroup(userId, id);
                            var role =
                                    groupService.roles(userId, List.of(group)).get(group.getId());
                            boolean manager =
                                    role
                                            == io.agentscope.dataagent.dataset
                                                    .KnowledgeBaseAccessService.Role.MANAGE;
                            var datasets = datasetService.listReadableForGroup(userId, id);
                            return new GroupDetailVO(
                                    toVO(
                                            group,
                                            datasets.size(),
                                            userRepository
                                                    .findById(group.getOwnerId())
                                                    .map(UserEntity::getUsername)
                                                    .orElse(null),
                                            role),
                                    datasets.stream()
                                            .map(
                                                    d ->
                                                            DatasetController.toVOStatic(
                                                                    d,
                                                                    datasetService.readColumns(d)))
                                            .toList(),
                                    manager ? datasetService.knowledgeText(id) : "",
                                    group.getMdlVersion());
                        })
                .subscribeOn(Schedulers.boundedElastic())
                .onErrorMap(this::toStatus);
    }

    @PutMapping("/{id}")
    public Mono<GroupVO> update(
            @PathVariable String id, @RequestBody UpdateGroupRequest req, Authentication auth) {
        String userId = (String) auth.getPrincipal();
        return Mono.fromCallable(
                        () ->
                                toVO(
                                        groupService.updateGroup(
                                                userId, id, req.name(), req.description()),
                                        (int) groupService.countDatasets(userId, id)))
                .subscribeOn(Schedulers.boundedElastic())
                .onErrorMap(this::toStatus);
    }

    @DeleteMapping("/{id}")
    public Mono<ResponseEntity<Void>> delete(@PathVariable String id, Authentication auth) {
        String userId = (String) auth.getPrincipal();
        return Mono.fromRunnable(() -> groupService.deleteGroup(userId, id))
                .subscribeOn(Schedulers.boundedElastic())
                .onErrorMap(this::toStatus)
                .then(Mono.just(ResponseEntity.noContent().<Void>build()));
    }

    @PutMapping(value = "/{id}/knowledge", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Mono<Map<String, String>> uploadKnowledge(
            @PathVariable String id, @RequestPart("file") FilePart file, Authentication auth) {
        String userId = (String) auth.getPrincipal();
        return toBytes(file)
                .flatMap(
                        bytes ->
                                Mono.fromCallable(
                                                () -> {
                                                    groupService.getGroup(userId, id);
                                                    String text =
                                                            extractText(file.filename(), bytes);
                                                    datasetService.saveKnowledge(id, text);
                                                    return Map.of("content", text);
                                                })
                                        .subscribeOn(Schedulers.boundedElastic()))
                .doOnError(
                        e ->
                                log.warn(
                                        "KB knowledge upload failed for {}: {}",
                                        userId,
                                        e.getMessage(),
                                        e))
                .onErrorMap(this::toStatus);
    }

    @GetMapping("/{id}/knowledge")
    public Mono<Map<String, String>> getKnowledge(@PathVariable String id, Authentication auth) {
        String userId = (String) auth.getPrincipal();
        return Mono.fromCallable(
                        () -> {
                            groupService.getGroup(userId, id);
                            Map<String, String> out = new java.util.HashMap<>();
                            out.put("content", datasetService.knowledgeText(id));
                            out.put("updatedAt", datasetService.knowledgeUpdatedAt(id));
                            return out;
                        })
                .subscribeOn(Schedulers.boundedElastic())
                .onErrorMap(this::toStatus);
    }

    /**
     * Table-relationship graph for the KB "知识图谱" tab: nodes mirror the KB's datasets with
     * their live column schemas; edges come solely from persisted relations (LLM-suggested,
     * doc-derived or manual — rule-based schema inference retired, ADR 0046), each carrying an
     * origin badge and confidence.
     */
    @GetMapping("/{id}/graph")
    public Mono<GraphDto> graph(@PathVariable String id, Authentication auth) {
        if (!knowledgeGraphEnabled) {
            return Mono.error(new ResponseStatusException(HttpStatus.NOT_FOUND, "知识图谱暂未开放"));
        }
        String userId = (String) auth.getPrincipal();
        return Mono.fromCallable(
                        () ->
                                mergePersistedRelations(
                                        graphNodes(userId, id),
                                        datasetService.relationsForGroup(id)))
                .subscribeOn(Schedulers.boundedElastic())
                .onErrorMap(this::toStatus);
    }

    private GraphDto graphNodes(String userId, String groupId) {
        List<GraphDto.Node> nodes = new ArrayList<>();
        for (DatasetEntity d : groupService.listDatasets(userId, groupId)) {
            List<GraphDto.Field> fields =
                    datasetService.readColumns(d).stream()
                            .map(c -> new GraphDto.Field(c.name(), c.sqlType(), c.description()))
                            .toList();
            nodes.add(
                    new GraphDto.Node(
                            d.getId(),
                            d.getName(),
                            "table",
                            fields,
                            d.getOrigin() == null ? "upload" : d.getOrigin()));
        }
        return new GraphDto(nodes, List.of());
    }

    private static GraphDto mergePersistedRelations(
            GraphDto base, List<DatasetRelationEntity> relations) {
        if (relations.isEmpty()) {
            return base;
        }
        Map<String, GraphDto.Edge> byPair = new LinkedHashMap<>();
        for (GraphDto.Edge e : base.edges()) {
            byPair.put(pairKey(e.source(), e.target()), e);
        }
        for (DatasetRelationEntity r : relations) {
            String label =
                    (r.getSourceColumn() != null && r.getTargetColumn() != null)
                            ? r.getSourceColumn() + " = " + r.getTargetColumn()
                            : r.getRelationType();
            GraphDto.Edge e =
                    new GraphDto.Edge(
                            r.getId(),
                            r.getSourceDatasetId(),
                            r.getTargetDatasetId(),
                            r.getRelationType(),
                            r.getConfidence(),
                            label,
                            r.getOrigin() == null ? "inferred" : r.getOrigin());
            String key = pairKey(e.source(), e.target());
            GraphDto.Edge existing = byPair.get(key);
            // Persisted (doc/inferred) relations win ties; otherwise keep higher confidence.
            if (existing == null || e.confidence() >= existing.confidence()) {
                byPair.put(key, e);
            }
        }
        return new GraphDto(base.nodes(), List.copyOf(byPair.values()));
    }

    private static String pairKey(String a, String b) {
        return a.compareTo(b) <= 0 ? a + "|" + b : b + "|" + a;
    }

    /**
     * Associates existing tables of an external data source into this KB as read-only datasets.
     * The page associates one table per request to show sampling progress, with {@code publish}
     * false, then sends an empty table list with {@code publish} true to rebuild the base MDL once.
     */
    @PostMapping("/{id}/associate")
    public Mono<List<DatasetController.DatasetVO>> associate(
            @PathVariable String id, @RequestBody AssociateRequest req, Authentication auth) {
        String userId = (String) auth.getPrincipal();
        return Mono.fromCallable(
                        () -> {
                            boolean publish = req.publish() == null || req.publish();
                            if (req.tables() == null || req.tables().isEmpty()) {
                                if (!publish) throw new DatasetException("请选择至少一张表", 400);
                                baselineMdlService.publishAfterDatasetChange(userId, id);
                                return List.<DatasetController.DatasetVO>of();
                            }
                            List<DatasetEntity> datasets =
                                    datasetService.associateTables(
                                            userId,
                                            id,
                                            req.dataSourceId(),
                                            req.schema(),
                                            req.tables(),
                                            req.sampling() == null || req.sampling());
                            if (publish) baselineMdlService.publishAfterDatasetChange(userId, id);
                            return datasets.stream()
                                    .map(
                                            d ->
                                                    DatasetController.toVOStatic(
                                                            d, datasetService.readColumns(d)))
                                    .toList();
                        })
                .subscribeOn(Schedulers.boundedElastic())
                .onErrorMap(this::toStatus);
    }

    public record AssociateRequest(
            String dataSourceId,
            String schema,
            List<String> tables,
            Boolean sampling,
            Boolean publish) {}

    private GroupVO toVO(DatasetGroupEntity g, int datasetCount) {
        return toVO(
                g,
                datasetCount,
                userRepository.findById(g.getOwnerId()).map(UserEntity::getUsername).orElse(null));
    }

    private GroupVO toVO(DatasetGroupEntity g, int datasetCount, String ownerUsername) {
        return toVO(
                g,
                datasetCount,
                ownerUsername,
                io.agentscope.dataagent.dataset.KnowledgeBaseAccessService.Role.MANAGE);
    }

    private GroupVO toVO(
            DatasetGroupEntity g,
            int datasetCount,
            String ownerUsername,
            io.agentscope.dataagent.dataset.KnowledgeBaseAccessService.Role role) {
        return new GroupVO(
                g.getId(),
                g.getName(),
                g.getDescription(),
                datasetCount,
                g.getChatCount(),
                g.getMdlVersion(),
                g.getCreatedAt() == null ? null : g.getCreatedAt().toString(),
                ownerUsername == null ? "已移除用户" : ownerUsername,
                groupService.deletionPending(g.getId()),
                role == null ? null : role.name(),
                role == io.agentscope.dataagent.dataset.KnowledgeBaseAccessService.Role.MANAGE,
                role != null && !groupService.deletionPending(g.getId()),
                g.isExampleKnowledgeBase(),
                g.getKnowledgeMode());
    }

    private String extractText(String fileName, byte[] bytes) throws java.io.IOException {
        if (fileName != null && fileName.toLowerCase().endsWith(".docx")) {
            return DocxDescriptionExtractor.extract(
                    new ByteArrayInputStream(bytes), MAX_KNOWLEDGE_CHARS);
        }
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private Mono<byte[]> toBytes(FilePart part) {
        return DataBufferUtils.join(part.content())
                .map(
                        db -> {
                            byte[] bytes = new byte[db.readableByteCount()];
                            db.read(bytes);
                            DataBufferUtils.release(db);
                            return bytes;
                        });
    }

    private Throwable toStatus(Throwable t) {
        if (t instanceof DatasetException de) {
            return new ResponseStatusException(
                    HttpStatus.valueOf(de.status()), de.getMessage(), de);
        }
        return t;
    }
}
