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

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.dataagent.dataset.parser.ColumnSchema;
import io.agentscope.dataagent.dataset.parser.FileParser;
import io.agentscope.dataagent.dataset.parser.SchemaGenerationService;
import io.agentscope.dataagent.tools.data.DataSource;
import io.agentscope.dataagent.tools.data.InMemoryDataSourceRegistry;
import io.agentscope.dataagent.web.persistence.jpa.DatasetEntity;
import io.agentscope.dataagent.web.persistence.jpa.DatasetGroupEntity;
import io.agentscope.dataagent.web.persistence.jpa.DatasetGroupRepository;
import io.agentscope.dataagent.web.persistence.jpa.DatasetKnowledgeEntity;
import io.agentscope.dataagent.web.persistence.jpa.DatasetKnowledgeRepository;
import io.agentscope.dataagent.web.persistence.jpa.DatasetRelationEntity;
import io.agentscope.dataagent.web.persistence.jpa.DatasetRelationRepository;
import io.agentscope.dataagent.web.persistence.jpa.DatasetRepository;
import io.agentscope.dataagent.web.persistence.jpa.ExternalDataSourceEntity;
import io.agentscope.dataagent.web.persistence.jpa.ExternalDataSourceRepository;
import io.agentscope.dataagent.web.persistence.jpa.SemanticBusinessRuleRepository;
import io.agentscope.dataagent.web.persistence.jpa.SemanticViewRepository;
import jakarta.annotation.PostConstruct;
import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Orchestrates the dataset lifecycle: parse an uploaded file, materialise it as a table in its own
 * MySQL schema, persist metadata, and expose it to agents as a {@link DataSource}. Also rebuilds
 * the in-memory registry from persisted metadata on startup so datasets survive restarts.
 */
@Service
public class DatasetService implements DatasetContextProvider {
    private KnowledgeBaseAccessService access;

    private KnowledgeBaseOperations operations;

    private DatasetMetadataDraftSync metadataDraftSync;
    private ExternalDataSourceAccess sourceAccess;
    private DatasetDeletionCleanup deletionCleanup;

    private TransactionTemplate transactions;

    private <T> T inTransaction(Supplier<T> action) {
        return transactions == null ? action.get() : transactions.execute(status -> action.get());
    }

    private static final Logger log = LoggerFactory.getLogger(DatasetService.class);
    private static final Pattern SAFE_IDENTIFIER = Pattern.compile("^[a-zA-Z0-9_]+$");

    private final DatasetRepository repository;
    private final DatasetGroupRepository groupRepository;
    private final DatasetKnowledgeRepository knowledgeRepository;
    private final SemanticViewRepository semanticViews;
    private final SemanticBusinessRuleRepository semanticBusinessRules;
    private final ExternalDataSourceRepository externalSources;
    private final DataSourceIntrospector introspector;
    private final DatasetRelationRepository relationRepository;
    private final InMemoryDataSourceRegistry registry;
    private final TableProvisioner provisioner;
    private final List<FileParser> parsers;
    private final DatasetStoreProperties props;
    private final ObjectMapper mapper;
    private final DatasetImportService importService;
    private final SchemaGenerationService schemaGeneration;
    private final MdlWorkspaceReader workspaceReader;

    public DatasetService(
            DatasetRepository repository,
            DatasetGroupRepository groupRepository,
            DatasetKnowledgeRepository knowledgeRepository,
            SemanticViewRepository semanticViews,
            SemanticBusinessRuleRepository semanticBusinessRules,
            ExternalDataSourceRepository externalSources,
            DataSourceIntrospector introspector,
            DatasetRelationRepository relationRepository,
            InMemoryDataSourceRegistry registry,
            TableProvisioner provisioner,
            List<FileParser> parsers,
            DatasetStoreProperties props,
            ObjectMapper mapper,
            DatasetImportService importService,
            SchemaGenerationService schemaGeneration,
            MdlWorkspaceReader workspaceReader) {
        this.repository = repository;
        this.groupRepository = groupRepository;
        this.knowledgeRepository = knowledgeRepository;
        this.semanticViews = semanticViews;
        this.semanticBusinessRules = semanticBusinessRules;
        this.externalSources = externalSources;
        this.introspector = introspector;
        this.relationRepository = relationRepository;
        this.registry = registry;
        this.provisioner = provisioner;
        this.parsers = parsers;
        this.props = props;
        this.mapper = mapper;
        this.importService = importService;
        this.schemaGeneration = schemaGeneration;
        this.workspaceReader = workspaceReader;
    }

    @PostConstruct
    void rebuildRegistry() {
        List<DatasetEntity> all = repository.findAll();
        all.stream()
                .filter(dataset -> activeGroup(dataset.getGroupId()))
                .forEach(
                        e -> {
                            try {
                                registry.add(toDataSource(e));
                            } catch (DatasetException ex) {
                                log.warn(
                                        "Dataset {} not registered: {}",
                                        e.getId(),
                                        ex.getMessage());
                            }
                        });
        log.info(
                "DatasetService: re-registered {} persisted dataset(s) into the registry",
                all.size());
    }

    public void requireUploadAccess(String userId, String groupId) {
        DatasetGroupEntity group = access.requireManage(userId, groupId);
        validateUploadSourceCombination(repository.findByGroupId(group.getId()));
    }

    @Transactional
    public DatasetEntity ingest(
            String ownerId,
            String groupId,
            String name,
            String description,
            InputStream data,
            String fileName) {
        if (name == null || name.isBlank()) {
            throw new DatasetException("Dataset name must not be blank");
        }
        DatasetGroupEntity group = access.requireManage(ownerId, groupId);
        ownerId = group.getOwnerId();
        var existingDatasets = repository.findByGroupId(group.getId());
        validateUploadSourceCombination(existingDatasets);
        repository
                .findByOwnerIdAndGroupIdAndName(ownerId, group.getId(), name.trim())
                .ifPresent(
                        e -> {
                            throw new DatasetException("Dataset name already exists: " + name, 409);
                        });
        // Validate file type
        String lower = fileName != null ? fileName.toLowerCase() : "";
        if (!lower.endsWith(".xlsx") && !lower.endsWith(".xls") && !lower.endsWith(".csv")) {
            throw new DatasetException(
                    "Unsupported file type: " + fileName + " (expected .xlsx / .xls / .csv)");
        }

        boolean bundledExample = false;
        if (!group.hasExampleClassification()
                && existingDatasets.isEmpty()
                && lower.endsWith(".xlsx")) {
            var buffered = new BufferedInputStream(data);
            try {
                bundledExample = DemoDataService.matchesSample(buffered);
            } catch (IOException e) {
                throw new DatasetException("读取上传文件失败", e);
            }
            data = buffered;
        }

        String id = UUID.randomUUID().toString();
        if (operations != null)
            operations.recordImportedTable(
                    groupId, TableProvisioner.buildTableName(ownerId, id, name));

        // Use EasyExcel streaming import with AI schema generation
        DatasetImportService.ImportResult importResult;
        try {
            importResult =
                    importService.importFileForGroup(groupId, ownerId, id, name, data, fileName);
        } catch (RuntimeException e) {
            throw DatasetImportService.importFailure(e);
        }

        if (importResult.totalRows() == 0) {
            throw new DatasetException("No data rows found in " + fileName);
        }

        String tableName = importResult.tableName();
        boolean transactional = TransactionSynchronizationManager.isSynchronizationActive();
        Runnable cleanup =
                () -> {
                    registry.remove(id);
                    importService.cleanupFailedImport(groupId, tableName);
                };
        if (transactional)
            TransactionSynchronizationManager.registerSynchronization(
                    new TransactionSynchronization() {
                        @Override
                        public void afterCompletion(int status) {
                            if (status != STATUS_COMMITTED)
                                try {
                                    cleanup.run();
                                } catch (RuntimeException failure) {
                                    log.error("导入事务回滚，临时表待清理：{}", tableName, failure);
                                }
                        }
                    });
        try {

            // Build description: prefer user input, then AI-generated table description
            String finalDesc;
            if (description != null && !description.isBlank()) {
                finalDesc = description.trim();
            } else if (importResult.tableDescription() != null
                    && !importResult.tableDescription().isBlank()) {
                finalDesc = importResult.tableDescription();
            } else {
                finalDesc = name.trim();
            }

            DatasetEntity entity = new DatasetEntity();
            // spec093: new tables wait for the modeler to choose their columns.
            entity.setFieldScreeningConfirmed(false);
            entity.setId(id);
            entity.setOwnerId(ownerId);
            entity.setGroupId(group.getId());
            entity.setName(name.trim());
            entity.setSchemaName(provisioner.databaseName());
            entity.setTableName(tableName);
            entity.setDescription(finalDesc);
            entity.setColumnSchemaJson(
                    writeJson(
                            withDateRanges(
                                    importResult.columns(),
                                    column ->
                                            provisioner.dateRange(tableName, "`" + column + "`"))));
            entity.setRowCount(importResult.totalRows());
            if (importResult.sampling() != null)
                entity.setSampleSummaryJson(
                        DatasetSampling.encode(
                                withValues(
                                        entity,
                                        DatasetSampling.withMix(
                                                importResult.sampling(),
                                                tableMix(
                                                        entity,
                                                        TableMix.timeOf(
                                                                importResult.sampling(),
                                                                lowerTypes(importResult.columns())),
                                                        Map.of())))));
            entity.setSourceFileName(fileName);
            entity.setCreatedAt(Instant.now());
            entity.setUpdatedAt(Instant.now());
            if (bundledExample) groupRepository.markExampleOnFirstImport(group.getId());
            repository.save(entity);
            registry.add(toDataSource(entity));
            markMdlDirty(group.getId());
            log.info(
                    "DatasetService: ingested dataset '{}' ({} rows) for owner {} as {}.{}",
                    entity.getName(),
                    entity.getRowCount(),
                    ownerId,
                    entity.getSchemaName(),
                    tableName);
            return entity;
        } catch (RuntimeException failure) {
            if (!transactional)
                try {
                    cleanup.run();
                } catch (RuntimeException cleanupFailure) {
                    cleanupFailure.addSuppressed(failure);
                    throw new DatasetException("导入失败，临时表待清理：" + tableName, cleanupFailure);
                }
            throw failure;
        }
    }

    /**
     * ADR0135: the span of every date column is measured once, directly on the dataset database,
     * when the file is uploaded and kept in the column description, so modeling never queries the
     * table for it. A column whose range cannot be read keeps its description unchanged.
     */
    static List<ColumnSchema> withDateRanges(
            List<ColumnSchema> columns, java.util.function.Function<String, String[]> rangeOf) {
        List<ColumnSchema> out = new ArrayList<>();
        for (ColumnSchema column : columns) {
            String type = column.sqlType() == null ? "" : column.sqlType().toUpperCase();
            String[] range =
                    (type.startsWith("DATE") || type.startsWith("TIMESTAMP"))
                                    && column.name() != null
                                    && column.name().matches("[A-Za-z0-9_]+")
                            ? rangeOf.apply(column.name())
                            : null;
            if (range == null) {
                out.add(column);
                continue;
            }
            String base = column.description() == null ? "" : column.description().strip();
            String span = range[0].equals(range[1]) ? range[0] : range[0] + " 至 " + range[1];
            out.add(
                    column.withDescription(
                            (base.isEmpty() ? "" : base + "。") + "上传数据覆盖 " + span + "（平台上传时统计）",
                            column.descriptionSource()));
        }
        return out;
    }

    @Transactional
    public void delete(String ownerId, String datasetId) {
        DatasetEntity entity = get(ownerId, datasetId);
        deleteEntity(entity);
        log.info("DatasetService: deleted dataset {} for owner {}", datasetId, ownerId);
    }

    /** Removes a dataset; drops the physical table only for uploaded (copied) datasets. */
    @Transactional
    public void deleteEntity(DatasetEntity entity) {
        boolean transactional = TransactionSynchronizationManager.isSynchronizationActive();
        if (transactional) {
            if (deletionCleanup == null) throw new DatasetException("删除清理服务未就绪", 503);
            var intent = deletionCleanup.prepare(entity);
            TransactionSynchronizationManager.registerSynchronization(
                    new TransactionSynchronization() {
                        @Override
                        public void afterCommit() {
                            deletionCleanup.complete(intent);
                        }

                        @Override
                        public void afterCompletion(int status) {
                            if (status != STATUS_COMMITTED) deletionCleanup.cancel(intent);
                        }
                    });
        }
        repository.delete(entity);
        markMdlDirty(entity.getGroupId());
        if (!transactional) {
            registry.remove(entity.getId());
            if (!"datasource".equals(entity.getOrigin()))
                provisioner.dropTableStrict(entity.getTableName());
        }
    }

    /**
     * Associates existing tables of a user-configured external database into a knowledge base as
     * read-only datasets (no data copy). Column metadata comes from JDBC introspection; when the
     * source has sampling enabled, low-cardinality columns get sample values merged into their
     * description to help the agent.
     *
     * <p>External JDBC introspection and sampling run outside any platform DB transaction so
     * HikariCP connections are never held open during slow external database I/O; permissions and
     * source locks are re-verified inside the short write transaction before persisting.
     */
    public List<DatasetEntity> associateTables(
            String ownerId,
            String groupId,
            String dataSourceId,
            String schema,
            List<String> tables,
            boolean sampling) {
        List<String> requestedTables = tables == null ? List.of() : new ArrayList<>(tables);
        ExternalDataSourceEntity preDs =
                sourceAccess != null
                        ? sourceAccess.requireUse(ownerId, dataSourceId)
                        : ownedOrDemoSource(ownerId, dataSourceId, schema, requestedTables);
        DatasetGroupEntity preGroup = access.requireManage(ownerId, groupId);
        ExternalDataSourceAccess.requireActive(preDs);
        if (DemoDataService.isBuiltin(preDs)
                && (!DemoDataService.SCHEMA.equals(schema)
                        || !DemoDataService.TABLE_NAMES.containsAll(requestedTables)))
            throw new DatasetException("演示数据源仅允许关联内置示例表", 404);
        validateExternalSourceCombination(groupId, preDs);
        List<AssociatedTableMetadata> prepared =
                prepareAssociatedTables(
                        preGroup.getOwnerId(),
                        groupId,
                        preDs,
                        schema,
                        requestedTables,
                        sampling && preDs.isSampling());
        return inTransaction(
                () -> {
                    ExternalDataSourceEntity ds =
                            sourceAccess != null
                                    ? sourceAccess.lock(dataSourceId)
                                    : ownedOrDemoSource(
                                            ownerId, dataSourceId, schema, requestedTables);
                    // Lock both rows before the first consistent read. Two associations of
                    // distinct sources also have to serialize on the group's source constraint.
                    if (transactions != null) {
                        groupRepository
                                .lockById(groupId)
                                .orElseThrow(() -> new DatasetException("知识库不存在或未授权", 404));
                    }
                    if (sourceAccess != null) sourceAccess.requireUseLocked(ownerId, ds);
                    DatasetGroupEntity group = access.requireManage(ownerId, groupId);
                    requireUnchangedSource(preDs, ds);
                    String groupOwner = group.getOwnerId();
                    validateExternalSourceCombination(groupId, ds);
                    for (String table : requestedTables) {
                        requireDatasetNameAvailable(groupOwner, groupId, table);
                    }
                    List<DatasetEntity> created = new ArrayList<>();
                    List<DataSource> registrations = new ArrayList<>();
                    for (AssociatedTableMetadata metadata : prepared) {
                        DatasetEntity e = new DatasetEntity();
                        // spec093: new tables wait for the modeler to choose their columns.
                        e.setFieldScreeningConfirmed(false);
                        e.setId(UUID.randomUUID().toString());
                        e.setOwnerId(groupOwner);
                        e.setGroupId(groupId);
                        e.setName(metadata.table());
                        e.setOrigin("datasource");
                        e.setExternalDataSourceId(ds.getId());
                        e.setSchemaName(schema);
                        e.setTableName(metadata.table());
                        e.setDescription(metadata.description());
                        e.setColumnSchemaJson(writeJson(metadata.columns()));
                        e.setRowCount(0);
                        e.setSampleSummaryJson(DatasetSampling.encode(metadata.sampling()));
                        e.setSourceFileName(ds.getName() + "/" + schema + "." + metadata.table());
                        e.setCreatedAt(Instant.now());
                        e.setUpdatedAt(Instant.now());
                        created.add(e);
                        registrations.add(toDataSource(e));
                    }
                    created.forEach(repository::save);
                    markMdlDirty(groupId);
                    Runnable publishRegistrations =
                            () -> {
                                registrations.forEach(registry::add);
                                log.info(
                                        "DatasetService: associated {} table(s) from datasource {}"
                                                + " into group {} for owner {}",
                                        created.size(),
                                        dataSourceId,
                                        groupId,
                                        groupOwner);
                            };
                    if (TransactionSynchronizationManager.isSynchronizationActive()) {
                        TransactionSynchronizationManager.registerSynchronization(
                                new TransactionSynchronization() {
                                    @Override
                                    public void afterCommit() {
                                        publishRegistrations.run();
                                    }
                                });
                    } else {
                        publishRegistrations.run();
                    }
                    return created;
                });
    }

    private ExternalDataSourceEntity ownedOrDemoSource(
            String ownerId, String dataSourceId, String schema, List<String> tables) {
        return externalSources
                .findById(dataSourceId)
                .filter(
                        d ->
                                d.getOwnerId().equals(ownerId)
                                        || (DemoDataService.isCurrentBuiltin(d)
                                                && DemoDataService.SCHEMA.equals(schema)
                                                && DemoDataService.TABLE_NAMES.containsAll(tables)))
                .orElseThrow(
                        () -> new DatasetException("Data source not found: " + dataSourceId, 404));
    }

    private static void requireUnchangedSource(
            ExternalDataSourceEntity previous, ExternalDataSourceEntity current) {
        ExternalDataSourceAccess.requireActive(current);
        if (!Objects.equals(previous.getUpdatedAt(), current.getUpdatedAt())
                || !Objects.equals(previous.getKind(), current.getKind())
                || !Objects.equals(previous.getJdbcUrl(), current.getJdbcUrl())
                || !Objects.equals(previous.getUsername(), current.getUsername())
                || !Objects.equals(previous.getPassword(), current.getPassword())
                || previous.isSampling() != current.isSampling()) {
            throw new DatasetException("读取期间数据源配置已变更，请重试", 409);
        }
    }

    private void requireDatasetNameAvailable(String ownerId, String groupId, String table) {
        if (repository.findByOwnerIdAndGroupIdAndName(ownerId, groupId, table).isPresent()) {
            throw new DatasetException("Dataset name already exists: " + table, 409);
        }
    }

    private List<AssociatedTableMetadata> prepareAssociatedTables(
            String ownerId,
            String groupId,
            ExternalDataSourceEntity source,
            String schema,
            List<String> tables,
            boolean sampling) {
        if (tables == null || tables.isEmpty()) {
            throw new DatasetException("请至少选择一张外部数据表");
        }
        try {
            validateIdentifier(schema, "schema");
        } catch (IllegalArgumentException e) {
            throw new DatasetException(e.getMessage());
        }

        Set<String> uniqueTables = new HashSet<>();
        for (String table : tables) {
            try {
                validateIdentifier(table, "table");
            } catch (IllegalArgumentException e) {
                throw new DatasetException(e.getMessage());
            }
            if (!uniqueTables.add(table)) {
                throw new DatasetException("不能重复关联同一张外部数据表: " + table, 409);
            }
            requireDatasetNameAvailable(ownerId, groupId, table);
        }

        List<AssociatedTableMetadata> prepared = new ArrayList<>();
        for (String table : tables) {
            List<DataSourceIntrospector.ColumnInfo> columns =
                    introspector.listColumns(source, schema, table);
            if (columns.isEmpty()) {
                throw new DatasetException("外部数据表不存在或没有可读取字段: " + schema + "." + table);
            }
            List<String> columnNames = new ArrayList<>();
            List<String> columnTypes = new ArrayList<>();
            Map<String, String> jdbcComments = new LinkedHashMap<>();
            DatasetSampling.Summary sample =
                    withMix(
                            source,
                            schema,
                            table,
                            columns,
                            DatasetSampling.read(
                                    introspector, source, schema, table, columns, sampling));
            Map<String, List<String>> columnSamples = DatasetSampling.examples(sample);
            for (DataSourceIntrospector.ColumnInfo column : columns) {
                columnNames.add(column.name());
                columnTypes.add(column.type());
                if (column.description() != null && !column.description().isBlank()) {
                    jdbcComments.put(column.name(), column.description());
                }
            }
            String tableComment = introspector.getTableComment(source, schema, table);
            SchemaGenerationService.SchemaResult schemaResult =
                    schemaGeneration.generateSchema(
                            columnNames, columnSamples, jdbcComments, tableComment);
            if (schemaResult.columns().size() != columnNames.size()) {
                throw new DatasetException("外部数据表字段描述生成不完整: " + schema + "." + table);
            }
            List<ColumnSchema> schemaColumns = new ArrayList<>();
            for (int i = 0; i < columnNames.size(); i++) {
                schemaColumns.add(
                        new ColumnSchema(
                                columnNames.get(i),
                                columnNames.get(i),
                                columnTypes.get(i),
                                true,
                                // Sample values live in the sampling summary; repeating them here
                                // only made the assistant rewrite every description.
                                schemaResult.columns().get(i).description(),
                                schemaResult.columns().get(i).displayName()));
            }
            String tableDescription = schemaResult.tableDescription();
            if (tableDescription == null || tableDescription.isBlank()) {
                tableDescription =
                        tableComment != null && !tableComment.isBlank() ? tableComment : table;
            }
            prepared.add(
                    new AssociatedTableMetadata(
                            table,
                            List.copyOf(schemaColumns),
                            tableDescription,
                            DatasetSampling.withRole(sample, schemaResult.tableRole(), false)));
        }
        return List.copyOf(prepared);
    }

    private record AssociatedTableMetadata(
            String table,
            List<ColumnSchema> columns,
            String description,
            DatasetSampling.Summary sampling) {}

    private void validateUploadSourceCombination(List<DatasetEntity> existingDatasets) {
        boolean hasExternal =
                existingDatasets.stream()
                        .anyMatch(dataset -> "datasource".equals(dataset.getOrigin()));
        if (hasExternal) {
            throw new DatasetException("此库通过数据源接入。上传文件需在未关联数据源的知识库中进行。");
        }
    }

    private void validateExternalSourceCombination(
            String groupId, ExternalDataSourceEntity source) {
        if (!"mysql".equalsIgnoreCase(source.getKind())) {
            throw new DatasetException("当前仅支持将 MySQL 外部数据源表关联到 Wren 知识库");
        }
        for (DatasetEntity existing : repository.findByGroupId(groupId)) {
            if (!"datasource".equals(existing.getOrigin())) {
                throw new DatasetException("此库已包含上传数据集。关联数据表需在未上传文件的知识库中进行。");
            }
            if (!source.getId().equals(existing.getExternalDataSourceId())) {
                throw new DatasetException("一个知识库只能关联同一个外部数据源的表");
            }
        }
    }

    public List<DatasetEntity> listByOwner(String ownerId) {
        List<String> ids =
                access.visible(ownerId, null).stream()
                        .filter(
                                g ->
                                        access.role(ownerId, g)
                                                == KnowledgeBaseAccessService.Role.MANAGE)
                        .map(DatasetGroupEntity::getId)
                        .toList();
        return ids.isEmpty() ? List.of() : repository.findByGroupIdInOrderByCreatedAtDesc(ids);
    }

    public List<DatasetEntity> listReadableForGroup(String userId, String groupId) {
        access.requireQuery(userId, groupId);
        return repository.findByGroupId(groupId);
    }

    public DatasetEntity getReadable(String actor, String datasetId) {
        var entity =
                repository
                        .findById(datasetId)
                        .orElseThrow(() -> new DatasetException("数据集不存在或未授权", 404));
        access.requireQuery(actor, entity.getGroupId());
        return entity;
    }

    public Preview previewForBrowsing(String actor, String datasetId, int limit) {
        var entity = getReadable(actor, datasetId);
        var group = access.requireQuery(actor, entity.getGroupId());
        boolean manager = access.role(actor, group) == KnowledgeBaseAccessService.Role.MANAGE;
        var result = previewEntity(entity, manager ? limit : 20);
        access.requireQuery(actor, entity.getGroupId());
        return result;
    }

    public List<DatasetEntity> listForGroup(String userId, String groupId) {
        access.requireManage(userId, groupId);
        return repository.findByGroupId(groupId);
    }

    private boolean activeGroup(String groupId) {
        return groupId == null
                || groupId.isBlank()
                || operations == null
                || !operations.deletionPending(groupId);
    }

    public DatasetEntity get(String ownerId, String datasetId) {
        DatasetEntity dataset =
                repository
                        .findById(datasetId)
                        .orElseThrow(() -> new DatasetException("数据集不存在或未授权", 404));
        access.requireManage(ownerId, dataset.getGroupId());
        return dataset;
    }

    /**
     * Human/agent-readable summary of the selected datasets, injected into the chat context so the
     * model knows which physical tables back the user's selection.
     */
    public String buildScopeContext(String ownerId, List<String> datasetIds) {
        if (datasetIds == null || datasetIds.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (String id : datasetIds) {
            repository
                    .findById(id)
                    .filter(e -> e.getOwnerId().equals(ownerId))
                    .ifPresent(
                            e -> {
                                sb.append("- ")
                                        .append(e.getName())
                                        .append(" (table: ")
                                        .append(e.getTableName())
                                        .append(", dataSourceId: ")
                                        .append(e.getId())
                                        .append("): ");
                                for (ColumnSchema c : readColumns(e)) {
                                    sb.append(c.name())
                                            .append('(')
                                            .append(c.originalName())
                                            .append(' ')
                                            .append(c.sqlType())
                                            .append(") ");
                                }
                                if (e.getDescription() != null && !e.getDescription().isBlank()) {
                                    sb.append("— ").append(e.getDescription());
                                }
                                sb.append('\n');
                            });
        }
        return sb.toString();
    }

    public List<ColumnSchema> readColumns(DatasetEntity entity) {
        try {
            return mapper.readValue(
                    entity.getColumnSchemaJson(), new TypeReference<List<ColumnSchema>>() {});
        } catch (Exception e) {
            throw new DatasetException(
                    "Failed to parse column schema JSON for dataset "
                            + entity.getId()
                            + ": "
                            + e.getMessage(),
                    e);
        }
    }

    public record Preview(List<ColumnSchema> columns, List<List<String>> rows) {}

    public record ColumnDescUpdate(String name, String description, String displayName) {
        public ColumnDescUpdate(String name, String description) {
            this(name, description, null);
        }
    }

    public DatasetEntity refreshSample(String ownerId, String datasetId) {
        DatasetEntity pre = get(ownerId, datasetId);
        if (!"datasource".equals(pre.getOrigin())) throw new DatasetException("仅外部表支持刷新样本");
        var source =
                externalSources
                        .findById(pre.getExternalDataSourceId())
                        .orElseThrow(() -> new DatasetException("数据源不存在", 404));
        ExternalDataSourceAccess.requireActive(source);
        if (!source.isSampling()) throw new DatasetException("数据源已关闭采样，请先启用采样");
        // Perform external JDBC introspection and sampling outside any platform DB transaction.
        var columns = introspector.listColumns(source, pre.getSchemaName(), pre.getTableName());
        if (columns.isEmpty()) throw new DatasetException("外部表不存在或没有可读取字段");
        var sampled =
                DatasetSampling.read(
                        introspector,
                        source,
                        pre.getSchemaName(),
                        pre.getTableName(),
                        columns,
                        true);
        if (!"SUCCESS".equals(sampled.status()))
            throw new DatasetException("样本采集失败，已保留上次成功摘要", 503);
        var profiled = withMix(source, pre.getSchemaName(), pre.getTableName(), columns, sampled);
        return inTransaction(
                () -> {
                    var currentSource =
                            sourceAccess != null
                                    ? sourceAccess.lock(pre.getExternalDataSourceId())
                                    : externalSources
                                            .findById(pre.getExternalDataSourceId())
                                            .orElseThrow(() -> new DatasetException("数据源不存在", 404));
                    DatasetEntity entity =
                            repository
                                    .lockById(datasetId)
                                    .orElseThrow(() -> new DatasetException("数据集不存在", 404));
                    access.requireManage(ownerId, entity.getGroupId());
                    requireUnchangedSource(source, currentSource);
                    if (!"datasource".equals(entity.getOrigin())
                            || !Objects.equals(
                                    pre.getExternalDataSourceId(), entity.getExternalDataSourceId())
                            || !Objects.equals(pre.getSchemaName(), entity.getSchemaName())
                            || !Objects.equals(pre.getTableName(), entity.getTableName())) {
                        throw new DatasetException("读取期间数据集关联已变更，请重试", 409);
                    }
                    var previous = DatasetSampling.decode(entity.getSampleSummaryJson());
                    var initial = DatasetSampling.decode(pre.getSampleSummaryJson());
                    if (!Objects.equals(
                            initial == null ? null : initial.sampledAt(),
                            previous == null ? null : previous.sampledAt())) {
                        throw new DatasetException("读取期间样本已更新，请重新刷新", 409);
                    }
                    var summary =
                            DatasetSampling.withRole(
                                    profiled,
                                    DatasetSampling.role(previous),
                                    previous != null && previous.tableRoleConfirmed());
                    entity.setSampleSummaryJson(DatasetSampling.encode(summary));
                    entity.setUpdatedAt(Instant.now());
                    repository.save(entity);
                    // Sampling alone leaves the published schema valid; observed schema drift does
                    // not.
                    if (sameSampleSchema(readColumns(entity), columns))
                        markDraftChanged(entity.getGroupId());
                    else markMdlDirty(entity.getGroupId());
                    return entity;
                });
    }

    /** spec177: the sample with whether the table mixes summary and detail rows. */
    private DatasetSampling.Summary withMix(
            ExternalDataSourceEntity source,
            String schema,
            String table,
            List<DataSourceIntrospector.ColumnInfo> columns,
            DatasetSampling.Summary sample) {
        if (!"SUCCESS".equals(sample.status())) return sample;
        Map<String, String> types = TableMix.types(columns);
        Map<String, String> lower = new HashMap<>();
        types.forEach((c, t) -> lower.put(c.toLowerCase(java.util.Locale.ROOT), t));
        String quote = "postgresql".equalsIgnoreCase(source.getKind()) ? "\"" : "`";
        String name = quote + schema + quote + "." + quote + table + quote;
        CaliberList.Time time = TableMix.timeOf(sample, lower);
        java.time.LocalDate today = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai"));
        TableMix mix;
        ColumnValues values = null;
        try (java.sql.Connection c = introspector.open(source)) {
            mix = TableMix.read(c, name, quote, types, time, Map.of(), today);
            values = columnValues(c, name, quote, types, sample, time, today);
        } catch (java.sql.SQLException | RuntimeException e) {
            log.warn("Summary values of {}.{} unavailable: {}", schema, table, e.getMessage());
            mix = null;
        }
        return DatasetSampling.withValues(
                DatasetSampling.withMix(sample, mix == null ? TableMix.unknown() : mix), values);
    }

    /** spec178: the values help write conditions, so a failure never fails the sample. */
    private static ColumnValues columnValues(
            java.sql.Connection c,
            String table,
            String quote,
            Map<String, String> types,
            DatasetSampling.Summary sample,
            CaliberList.Time time,
            java.time.LocalDate today) {
        try {
            return ColumnValues.read(c, table, quote, types, sample, time, today);
        } catch (java.sql.SQLException | RuntimeException e) {
            log.warn("Column values of {} unavailable: {}", table, e.getMessage());
            return null;
        }
    }

    /** The sample of an uploaded table with the values of its text columns. */
    private DatasetSampling.Summary withValues(
            DatasetEntity entity, DatasetSampling.Summary sample) {
        return DatasetSampling.withValues(sample, columnValues(entity, sample));
    }

    /** The values of a table's text columns, read now; null when they cannot be read. */
    ColumnValues columnValues(DatasetEntity entity, DatasetSampling.Summary sample) {
        if (!"SUCCESS".equals(sample.status())) return null;
        Map<String, String> types = new LinkedHashMap<>();
        for (ColumnSchema c : readColumns(entity))
            if (c.name() != null) types.put(c.name(), c.sqlType());
        try (java.sql.Connection c = openFor(entity)) {
            return columnValues(
                    c,
                    qualifiedTable(entity),
                    quoteOf(entity),
                    types,
                    sample,
                    TableMix.timeOf(sample, lowerTypes(readColumns(entity))),
                    java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai")));
        } catch (java.sql.SQLException | RuntimeException e) {
            log.warn("Column values of {} unavailable: {}", entity.getTableName(), e.getMessage());
            return null;
        }
    }

    private static Map<String, String> lowerTypes(List<ColumnSchema> columns) {
        Map<String, String> out = new HashMap<>();
        for (ColumnSchema c : columns)
            if (c.name() != null) out.put(c.name().toLowerCase(java.util.Locale.ROOT), c.sqlType());
        return out;
    }

    /**
     * spec177: whether the table mixes summary and detail rows, read now. {@code time} null reads
     * the whole table; {@code fixed} limits it to the rows a declaration keeps. Status UNKNOWN
     * when it cannot be read.
     */
    TableMix tableMix(DatasetEntity entity, CaliberList.Time time, Map<String, String> fixed) {
        Map<String, String> types = new LinkedHashMap<>();
        for (ColumnSchema c : readColumns(entity))
            if (c.name() != null) types.put(c.name(), c.sqlType());
        try (java.sql.Connection c = openFor(entity)) {
            TableMix mix =
                    TableMix.read(
                            c,
                            qualifiedTable(entity),
                            quoteOf(entity),
                            types,
                            time,
                            fixed,
                            java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai")));
            return mix == null ? TableMix.unknown() : mix;
        } catch (java.sql.SQLException | RuntimeException e) {
            log.warn("Summary values of {} unavailable: {}", entity.getTableName(), e.getMessage());
            return TableMix.unknown();
        }
    }

    /**
     * spec177: reads and stores the finding of a table associated before it was detected. Nothing
     * else of the sample changes, so the draft is not marked.
     */
    TableMix detectMix(String actor, DatasetEntity dataset) {
        access.requireManage(actor, dataset.getGroupId());
        DatasetSampling.Summary sample = DatasetSampling.decode(dataset.getSampleSummaryJson());
        if (sample == null || !"SUCCESS".equals(sample.status())) return TableMix.unknown();
        TableMix mix =
                tableMix(
                        dataset,
                        TableMix.timeOf(sample, lowerTypes(readColumns(dataset))),
                        Map.of());
        if (TableMix.UNKNOWN.equals(mix.status())) return mix;
        return inTransaction(
                () -> {
                    DatasetEntity entity =
                            repository
                                    .lockById(dataset.getId())
                                    .orElseThrow(() -> new DatasetException("数据集不存在", 404));
                    // Re-check after the read: access may have been revoked meanwhile.
                    access.requireManage(actor, entity.getGroupId());
                    DatasetSampling.Summary latest =
                            DatasetSampling.decode(entity.getSampleSummaryJson());
                    if (latest != null) {
                        entity.setSampleSummaryJson(
                                DatasetSampling.encode(DatasetSampling.withMix(latest, mix)));
                        repository.save(entity);
                    }
                    return mix;
                });
    }

    private static boolean sameSampleSchema(
            List<ColumnSchema> stored, List<DataSourceIntrospector.ColumnInfo> observed) {
        if (stored.isEmpty() || stored.size() != observed.size()) return false;
        Map<String, String> types = new HashMap<>();
        for (var column : observed) types.put(column.name(), column.type());
        return stored.stream()
                .allMatch(
                        column ->
                                column.sqlType() != null
                                        && column.sqlType()
                                                .equalsIgnoreCase(types.get(column.name())));
    }

    /** Read-only sample of the dataset's physical table for the detail page. */
    public Preview preview(String ownerId, String datasetId, int limit) {
        DatasetEntity entity = get(ownerId, datasetId);
        return previewEntity(entity, limit);
    }

    public Preview previewReadable(String actor, String groupId, String datasetId) {
        access.requireQuery(actor, groupId);
        var entity =
                repository
                        .findById(datasetId)
                        .filter(d -> groupId.equals(d.getGroupId()))
                        .orElseThrow(() -> new DatasetException("数据集不存在或未授权", 404));
        var result = previewEntity(entity, 20);
        access.requireQuery(actor, groupId);
        return result;
    }

    private static final int PREVIEW_QUERY_TIMEOUT_SECONDS = 15;
    private static final int PROFILE_QUERY_TIMEOUT_SECONDS = 15;
    private static final int PROFILE_EXTERNAL_SAMPLE_LIMIT = 100_000;

    private Preview previewEntity(DatasetEntity entity, int limit) {
        int n = limit <= 0 ? 20 : Math.min(limit, 100);
        List<List<String>> rows = new ArrayList<>();
        String sql = "SELECT * FROM " + qualifiedTable(entity) + " LIMIT " + n;
        try (java.sql.Connection c = openFor(entity);
                java.sql.Statement st = c.createStatement()) {
            st.setQueryTimeout(PREVIEW_QUERY_TIMEOUT_SECONDS);
            try (java.sql.ResultSet rs = st.executeQuery(sql)) {
                int cols = rs.getMetaData().getColumnCount();
                while (rs.next()) {
                    List<String> row = new ArrayList<>(cols);
                    for (int i = 1; i <= cols; i++) {
                        row.add(rs.getString(i));
                    }
                    rows.add(row);
                }
            }
        } catch (java.sql.SQLException e) {
            throw new DatasetException(
                    "Failed to preview " + entity.getTableName() + ": " + e.getMessage(), e);
        }
        return new Preview(readColumns(entity), rows);
    }

    /**
     * Total / distinct-non-null value counts of one physical column ({@code [total, distinct]}),
     * used by the semantic-modeling joinType probe: a unique end is the "one" side of the join.
     * The column must exist on the dataset's schema — anything else is rejected before it can
     * reach the SQL text.
     *
     * <p>Fast path: if the stored sample already proves the column is non-unique ({@code
     * observedDistinct < sampledRows}), return that directly without hitting the database. For
     * external tables, cap the scan to {@value #PROFILE_EXTERNAL_SAMPLE_LIMIT} rows with a
     * {@value #PROFILE_QUERY_TIMEOUT_SECONDS}s query timeout so multi-million-row tables are never
     * full-scanned.
     */
    public long[] columnProfile(String ownerId, String datasetId, String column) {
        DatasetEntity entity = get(ownerId, datasetId);
        boolean known = readColumns(entity).stream().anyMatch(c -> c.name().equals(column));
        if (!known) {
            throw new DatasetException(
                    "Unknown column " + column + " on dataset " + datasetId, 400);
        }
        long[] fromSample = nonUniqueProfileFromSample(entity, column);
        if (fromSample != null) {
            return fromSample;
        }
        boolean external = "datasource".equals(entity.getOrigin());
        ExternalDataSourceEntity ext = external ? resolveExternal(entity) : null;
        String quote = ext != null && "postgresql".equalsIgnoreCase(ext.getKind()) ? "\"" : "`";
        String col = quote + column + quote;
        String table = qualifiedTable(entity);
        String sql =
                external
                        ? "SELECT COUNT(*), COUNT(DISTINCT "
                                + col
                                + ") FROM (SELECT "
                                + col
                                + " FROM "
                                + table
                                + " LIMIT "
                                + PROFILE_EXTERNAL_SAMPLE_LIMIT
                                + ") _da_prof"
                        : "SELECT COUNT(*), COUNT(DISTINCT " + col + ") FROM " + table;
        try (java.sql.Connection c = openFor(entity);
                java.sql.Statement st = c.createStatement()) {
            st.setQueryTimeout(PROFILE_QUERY_TIMEOUT_SECONDS);
            try (java.sql.ResultSet rs = st.executeQuery(sql)) {
                if (rs.next()) {
                    return new long[] {rs.getLong(1), rs.getLong(2)};
                }
            }
            return new long[] {0, 0};
        } catch (java.sql.SQLException e) {
            throw new DatasetException(
                    "Failed to profile "
                            + entity.getTableName()
                            + "."
                            + column
                            + ": "
                            + e.getMessage(),
                    e);
        }
    }

    static long[] nonUniqueProfileFromSample(DatasetEntity entity, String column) {
        if (entity == null || entity.getSampleSummaryJson() == null || column == null) return null;
        try {
            DatasetSampling.Summary summary = DatasetSampling.decode(entity.getSampleSummaryJson());
            if (summary == null || summary.sampledRows() <= 0 || summary.columns() == null)
                return null;
            for (DatasetSampling.ColumnSample c : summary.columns()) {
                if (!c.skipped()
                        && column.equalsIgnoreCase(c.name())
                        && c.observedDistinct() < summary.sampledRows()) {
                    return new long[] {summary.sampledRows(), c.observedDistinct()};
                }
            }
        } catch (RuntimeException ignored) {
            // Fall back to DB probe.
        }
        return null;
    }

    /**
     * Optional time-column hint (matching {@link CaliberList.Time}) used to limit distinct-value
     * reads to the table's latest period (a monthly table) or latest 7 days (a daily table)
     * instead of scanning the full table.
     */
    public record TimeWindow(String column, String grain, String format) {}

    /** Daily tables are profiled on one day: the day before yesterday, or up to this many days older. */
    static final int PROFILE_DAYS = DefaultPeriods.DAYS;

    private static final java.time.format.DateTimeFormatter FMT_YYYYMM =
            java.time.format.DateTimeFormatter.ofPattern("yyyyMM");
    private static final java.time.format.DateTimeFormatter FMT_YYYYMMDD =
            java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd");

    /**
     * spec149 P7-4: every distinct value of one column of an associated table, read by the
     * platform (not the modeling assistant) so caliber value checks no longer rest on a sample.
     * Returns null when the column has more than {@code limit} values or cannot be read.
     */
    public java.util.List<String> distinctValues(DatasetEntity entity, String column, int limit) {
        if (column == null) return null;
        java.util.Map<String, java.util.List<String>> result =
                distinctValues(entity, java.util.List.of(column), limit, null);
        return result == null ? null : result.get(column.toLowerCase(java.util.Locale.ROOT));
    }

    /**
     * Batch variant of {@link #distinctValues(DatasetEntity, String, int)}: parses table metadata
     * and opens a single JDBC connection per table to query all requested columns.
     */
    public java.util.Map<String, java.util.List<String>> distinctValues(
            DatasetEntity entity, java.util.Collection<String> columns, int limit) {
        return distinctValues(entity, columns, limit, null);
    }

    /**
     * Batch variant with optional {@link TimeWindow} pruning. When {@code timeWindow} is provided
     * and the table's latest period can be read, each {@code SELECT DISTINCT} is restricted to that
     * latest period to avoid full-table scans on multi-million-row tables. Returns {@code null}
     * on connection-level failure so callers can skip poisoning caches on transient outages.
     */
    public java.util.Map<String, java.util.List<String>> distinctValues(
            DatasetEntity entity,
            java.util.Collection<String> columns,
            int limit,
            TimeWindow timeWindow) {
        DistinctValues result = readDistinctValues(entity, columns, limit, timeWindow);
        return result == null ? null : result.columns();
    }

    /** Whether the returned distinct values were limited to the latest period. */
    /** {@code day}: the one day (or month) read, as the time column stores it; null when unknown. */
    record DistinctValues(
            Map<String, List<String>> columns,
            boolean recent,
            Map<String, String> failures,
            String day) {
        DistinctValues(Map<String, List<String>> columns, boolean recent) {
            this(columns, recent, Map.of(), null);
        }

        DistinctValues(
                Map<String, List<String>> columns, boolean recent, Map<String, String> failures) {
            this(columns, recent, failures, null);
        }
    }

    /** spec164: one person-triggered read takes at most this long. */
    static final int SAMPLE_TIMEOUT_SECONDS = 120;

    /** The day or month a single-period predicate reads, e.g. {@code 20261211}. */
    static String dayOf(String predicate) {
        if (predicate == null) return null;
        java.util.regex.Matcher m =
                java.util.regex.Pattern.compile("(\\d{4}-\\d{2}-\\d{2}|\\d{8}|\\d{6})")
                        .matcher(predicate);
        return m.find() ? m.group(1) : null;
    }

    DistinctValues readDistinctValues(
            DatasetEntity entity,
            java.util.Collection<String> columns,
            int limit,
            TimeWindow timeWindow) {
        java.util.Map<String, java.util.List<String>> out = new java.util.LinkedHashMap<>();
        if (entity == null || columns == null || columns.isEmpty() || limit < 1)
            return new DistinctValues(out, false);
        java.util.Map<String, ColumnSchema> schemaByCol = new java.util.HashMap<>();
        for (ColumnSchema c : readColumns(entity)) {
            if (c.name() != null) schemaByCol.put(c.name().toLowerCase(java.util.Locale.ROOT), c);
        }
        java.util.List<String> validColumns = new java.util.ArrayList<>();
        java.util.Map<String, String> failures = new java.util.TreeMap<>();
        for (String column : columns) {
            if (column == null) continue;
            String key = column.toLowerCase(java.util.Locale.ROOT);
            if (!column.matches("[A-Za-z0-9_]{1,128}") || !schemaByCol.containsKey(key)) {
                // Otherwise the page would read a silent null as "too many values".
                out.put(key, null);
                failures.put(key, "数据集的字段信息里没有这一列，先在数据集中刷新字段后再重新采样");
            } else if (!out.containsKey(key)) {
                out.put(key, null);
                validColumns.add(column);
            }
        }
        if (validColumns.isEmpty()) return new DistinctValues(out, false, failures);
        ExternalDataSourceEntity ext =
                "datasource".equals(entity.getOrigin()) ? resolveExternal(entity) : null;
        String quote = ext != null && "postgresql".equalsIgnoreCase(ext.getKind()) ? "\"" : "`";
        String table = qualifiedTable(entity);
        try (java.sql.Connection c = openFor(entity)) {
            String timePredicate =
                    resolveTimeWindowPredicate(c, table, quote, timeWindow, schemaByCol);
            for (String column : validColumns) {
                String key = column.toLowerCase(java.util.Locale.ROOT);
                String col = quote + column + quote;
                String sql =
                        "SELECT DISTINCT "
                                + col
                                + " FROM "
                                + table
                                + " WHERE "
                                + (timePredicate != null ? timePredicate + " AND " : "")
                                + col
                                + " IS NOT NULL LIMIT "
                                + (limit + 1);
                try (java.sql.Statement st = c.createStatement()) {
                    st.setQueryTimeout(SAMPLE_TIMEOUT_SECONDS);
                    java.util.List<String> values = new java.util.ArrayList<>();
                    try (java.sql.ResultSet rs = st.executeQuery(sql)) {
                        while (rs.next()) values.add(rs.getString(1));
                    }
                    out.put(key, values.size() > limit ? null : values);
                } catch (java.sql.SQLException | RuntimeException e) {
                    log.warn(
                            "Values of {}.{} unavailable: {}",
                            entity.getTableName(),
                            column,
                            e.getMessage());
                    out.put(key, null);
                    failures.put(key, readFailure(e, timePredicate == null));
                }
            }
            return new DistinctValues(out, timePredicate != null, failures, dayOf(timePredicate));
        } catch (java.sql.SQLException | RuntimeException e) {
            log.warn(
                    "Connection for distinct values of {} unavailable: {}",
                    entity.getTableName(),
                    e.getMessage());
            return null;
        }
    }

    /**
     * 2026-12-12: why a column could not be profiled, shown on the dimensions page instead of
     * leaving it as "not sampled" forever.
     */
    static String readFailure(Exception e, boolean wholeTable) {
        String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        if (message.length() > 120) message = message.substring(0, 120) + "…";
        boolean timeout =
                e instanceof java.sql.SQLTimeoutException
                        || message.toLowerCase(java.util.Locale.ROOT).contains("timeout")
                        || message.contains("超时");
        String scope = wholeTable ? "（未读到采样日期，按全表读取）" : "（单日采样）";
        return (timeout ? "读取超时" : "读取失败") + scope + "：" + message;
    }

    /**
     * spec164: the distinct value combinations of a hierarchy's columns (upper level first) on
     * the same single day as value sampling. Null when a column is unknown, there are more than
     * {@code limit} combinations, or the table cannot be read.
     */
    public Combos distinctCombos(
            DatasetEntity entity, List<String> columns, int limit, TimeWindow timeWindow) {
        return distinctCombos(entity, columns, Map.of(), limit, timeWindow);
    }

    /**
     * spec164: the combinations under {@code where} (column → allowed values, e.g. the default
     * caliber's conditions), so combinations seen only under other calibers are left out.
     */
    public Combos distinctCombos(
            DatasetEntity entity,
            List<String> columns,
            Map<String, List<String>> where,
            int limit,
            TimeWindow timeWindow) {
        if (entity == null || columns == null || columns.size() < 2 || limit < 1) return null;
        java.util.Map<String, ColumnSchema> schemaByCol = new java.util.HashMap<>();
        for (ColumnSchema c : readColumns(entity))
            if (c.name() != null) schemaByCol.put(c.name().toLowerCase(java.util.Locale.ROOT), c);
        for (String column : columns)
            if (column == null
                    || !column.matches("[A-Za-z0-9_]{1,128}")
                    || !schemaByCol.containsKey(column.toLowerCase(java.util.Locale.ROOT)))
                return null;
        Map<String, List<String>> conditions = where == null ? Map.of() : where;
        for (String column : conditions.keySet())
            if (column == null
                    || !column.matches("[A-Za-z0-9_]{1,128}")
                    || !schemaByCol.containsKey(column.toLowerCase(java.util.Locale.ROOT)))
                return null;
        ExternalDataSourceEntity ext =
                "datasource".equals(entity.getOrigin()) ? resolveExternal(entity) : null;
        String quote = ext != null && "postgresql".equalsIgnoreCase(ext.getKind()) ? "\"" : "`";
        String table = qualifiedTable(entity);
        List<String> quoted = columns.stream().map(c -> quote + c + quote).toList();
        List<String> filters = new ArrayList<>();
        List<String> params = new ArrayList<>();
        conditions.forEach(
                (column, values) -> {
                    if (values == null || values.isEmpty()) return;
                    filters.add(
                            quote
                                    + column
                                    + quote
                                    + " IN ("
                                    + String.join(
                                            ", ", java.util.Collections.nCopies(values.size(), "?"))
                                    + ")");
                    params.addAll(values);
                });
        try (java.sql.Connection c = openFor(entity)) {
            String timePredicate =
                    resolveTimeWindowPredicate(c, table, quote, timeWindow, schemaByCol);
            String sql =
                    "SELECT DISTINCT "
                            + String.join(", ", quoted)
                            + " FROM "
                            + table
                            + " WHERE "
                            + (timePredicate != null ? timePredicate + " AND " : "")
                            + String.join(
                                    " AND ",
                                    java.util.stream.Stream.concat(
                                                    quoted.stream().map(q -> q + " IS NOT NULL"),
                                                    filters.stream())
                                            .toList())
                            + " LIMIT "
                            + (limit + 1);
            List<List<String>> rows = new ArrayList<>();
            try (java.sql.PreparedStatement st = c.prepareStatement(sql)) {
                st.setQueryTimeout(SAMPLE_TIMEOUT_SECONDS);
                for (int k = 0; k < params.size(); k++) st.setString(k + 1, params.get(k));
                try (java.sql.ResultSet rs = st.executeQuery()) {
                    while (rs.next()) {
                        if (rows.size() >= limit) return null;
                        List<String> row = new ArrayList<>();
                        for (int k = 1; k <= columns.size(); k++) row.add(rs.getString(k));
                        rows.add(row);
                    }
                }
            }
            return new Combos(rows, dayOf(timePredicate));
        } catch (java.sql.SQLException | RuntimeException e) {
            log.warn(
                    "Value combinations of {}.{} unavailable: {}",
                    entity.getTableName(),
                    columns,
                    e.getMessage());
            return null;
        }
    }

    /**
     * spec165: the rows of one period of a large external table: the day before yesterday of a
     * daily table, last month of a monthly one, or the nearest earlier period that has rows. Null
     * as in {@link #rows}, empty when none of the periods has rows.
     */
    List<List<String>> recentRows(
            DatasetEntity entity,
            List<String> columns,
            Map<String, String> where,
            CaliberList.Time time,
            java.time.LocalDate today,
            int limit) {
        String type =
                readColumns(entity).stream()
                        .filter(c -> time.column().equalsIgnoreCase(c.name()))
                        .map(ColumnSchema::sqlType)
                        .findFirst()
                        .orElse(null);
        for (String period : recentPeriods(time, quoteOf(entity), today, type)) {
            List<List<String>> rows = rows(entity, columns, where, period, limit, false);
            if (rows == null || !rows.isEmpty()) return rows;
        }
        return List.of();
    }

    /**
     * The values of an object statistics table's text columns in one period, chosen as in {@link
     * #recentRows}. Only distinct values are read, never whole rows. Null when the table cannot
     * be read; {@code period} is null when none of the periods has rows.
     */
    DetailValues detailValues(
            DatasetEntity entity,
            DetailDeclaration d,
            List<String> columns,
            java.time.LocalDate today) {
        CaliberList.Time time =
                new CaliberList.Time(
                        d.time().column(),
                        "yyyymm".equals(d.time().format()) ? "month" : "day",
                        d.time().format());
        String type =
                readColumns(entity).stream()
                        .filter(c -> time.column().equalsIgnoreCase(c.name()))
                        .map(ColumnSchema::sqlType)
                        .findFirst()
                        .orElse(null);
        for (String period : recentPeriods(time, quoteOf(entity), today, type)) {
            List<List<String>> any =
                    rows(entity, List.of(time.column()), d.fixed(), period, 100_000, true);
            if (any == null) return null;
            if (any.isEmpty()) continue;
            List<String> listed = new ArrayList<>();
            List<String> wide = new ArrayList<>();
            Map<String, List<List<String>>> single = new java.util.LinkedHashMap<>();
            for (String c : columns) {
                List<List<String>> values =
                        rows(entity, List.of(c), d.fixed(), period, DetailValues.MAX_VALUES, true);
                if (values == null) wide.add(c);
                else {
                    listed.add(c);
                    single.put(c, values);
                }
            }
            List<List<String>> combos =
                    listed.isEmpty()
                            ? List.of()
                            : rows(entity, listed, d.fixed(), period, DetailValues.MAX_ROWS, true);
            if (combos == null) {
                // Too many combinations: keep the first column only, the rest are searched.
                wide.addAll(listed.subList(1, listed.size()));
                listed = List.of(listed.get(0));
                combos = single.get(listed.get(0));
            }
            List<List<String>> named =
                    combos.stream()
                            .map(r -> r.stream().map(v -> v == null || v.isBlank() ? "（空）" : v))
                            .map(java.util.stream.Stream::toList)
                            .toList();
            return new DetailValues(
                    any.get(0).get(0), List.copyOf(listed), DetailValues.sorted(named), wide);
        }
        return new DetailValues(null, List.of(), List.of(), List.of());
    }

    /** Conditions selecting one period each, newest first. */
    static List<String> recentPeriods(
            CaliberList.Time time, String quote, java.time.LocalDate today, String sqlType) {
        String column = quote + time.column() + quote;
        List<String> out = new ArrayList<>();
        if (!"month".equals(time.grain())) {
            TimeWindow window = new TimeWindow(time.column(), time.grain(), time.format());
            for (java.time.LocalDate day : profileDays(today)) {
                String p = dayPredicate(column, day, window, sqlType);
                if (p != null) out.add(p);
            }
            return out;
        }
        for (java.time.LocalDate first : DefaultPeriods.candidates("month", today)) {
            if ("yyyymm".equals(time.format()))
                out.add(column + " = '" + CaliberCompiler.periodValue(time, first) + "'");
            else
                out.add(
                        column
                                + " >= '"
                                + CaliberCompiler.periodValue(time, first)
                                + "' AND "
                                + column
                                + " <= '"
                                + lastDay(time, first)
                                + "'");
        }
        return out;
    }

    private static String lastDay(CaliberList.Time time, java.time.LocalDate first) {
        java.time.LocalDate last = first.withDayOfMonth(first.lengthOfMonth());
        return "yyyymmdd".equals(time.format()) ? last.format(FMT_YYYYMMDD) : last.toString();
    }

    private String quoteOf(DatasetEntity entity) {
        return "datasource".equals(entity.getOrigin())
                        && "postgresql".equalsIgnoreCase(resolveExternal(entity).getKind())
                ? "\""
                : "`";
    }

    List<List<String>> rows(
            DatasetEntity entity, List<String> columns, Map<String, String> where, int limit) {
        return rows(entity, columns, where, null, limit, false);
    }

    /**
     * spec165: the given columns of every row under {@code where} and {@code period}, as text,
     * for the name catalog of a summary table. Null when a column is unknown, the table cannot be read, or it has more
     * than {@code limit} rows.
     */
    private List<List<String>> rows(
            DatasetEntity entity,
            List<String> columns,
            Map<String, String> where,
            String period,
            int limit,
            boolean distinct) {
        Set<String> known = new java.util.HashSet<>();
        for (ColumnSchema c : readColumns(entity))
            if (c.name() != null) known.add(c.name().toLowerCase(java.util.Locale.ROOT));
        List<String> used = new ArrayList<>(columns);
        used.addAll(where.keySet());
        for (String c : used)
            if (!c.matches("[A-Za-z0-9_]{1,128}")
                    || !known.contains(c.toLowerCase(java.util.Locale.ROOT))) return null;
        String quote = quoteOf(entity);
        List<String> filters = new ArrayList<>();
        if (period != null) filters.add(period);
        where.keySet().forEach(c -> filters.add(quote + c + quote + " = ?"));
        String sql =
                (distinct ? "SELECT DISTINCT " : "SELECT ")
                        + String.join(", ", columns.stream().map(c -> quote + c + quote).toList())
                        + " FROM "
                        + qualifiedTable(entity)
                        + (filters.isEmpty() ? "" : " WHERE " + String.join(" AND ", filters))
                        + " LIMIT "
                        + (limit + 1L);
        try (java.sql.Connection c = openFor(entity);
                java.sql.PreparedStatement st = c.prepareStatement(sql)) {
            st.setQueryTimeout(ROWS_TIMEOUT_SECONDS);
            int at = 1;
            for (String v : where.values()) st.setString(at++, v);
            List<List<String>> out = new ArrayList<>();
            try (java.sql.ResultSet rs = st.executeQuery()) {
                while (rs.next()) {
                    if (out.size() >= limit) return null;
                    String[] row = new String[columns.size()];
                    for (int i = 0; i < row.length; i++) row[i] = rs.getString(i + 1);
                    out.add(java.util.Arrays.asList(row));
                }
            }
            return out;
        } catch (java.sql.SQLException | RuntimeException e) {
            log.warn("Rows of {} unavailable: {}", entity.getTableName(), e.getMessage());
            return null;
        }
    }

    private static final int ROWS_TIMEOUT_SECONDS = 120;

    /** Rows of a hierarchy's value combinations and the day they were read on. */
    public record Combos(List<List<String>> rows, String day) {}

    /**
     * Which of {@code candidates} the column holds in the {@code periods} periods ending at {@code
     * day} (the sampled day or month, as {@link #dayOf} gives it). A single-day sample misses a
     * value that only had data on other recent days (a product with no rows that day); this
     * targeted read confirms the values a caliber uses without a multi-day DISTINCT over the
     * whole column. Null when it cannot be read.
     */
    public java.util.Set<String> recentValues(
            DatasetEntity entity,
            String column,
            java.util.Collection<String> candidates,
            TimeWindow timeWindow,
            String day,
            int periods) {
        if (entity == null
                || column == null
                || !column.matches("[A-Za-z0-9_]{1,128}")
                || candidates == null
                || candidates.isEmpty()
                || periods < 1) return null;
        java.util.Map<String, ColumnSchema> schemaByCol = new java.util.HashMap<>();
        for (ColumnSchema c : readColumns(entity))
            if (c.name() != null) schemaByCol.put(c.name().toLowerCase(java.util.Locale.ROOT), c);
        if (!schemaByCol.containsKey(column.toLowerCase(java.util.Locale.ROOT))) return null;
        ExternalDataSourceEntity ext =
                "datasource".equals(entity.getOrigin()) ? resolveExternal(entity) : null;
        String quote = ext != null && "postgresql".equalsIgnoreCase(ext.getKind()) ? "\"" : "`";
        String range = null;
        if (timeWindow != null
                && timeWindow.column() != null
                && timeWindow.column().matches("[A-Za-z0-9_]{1,128}")) {
            ColumnSchema timeSchema =
                    schemaByCol.get(timeWindow.column().toLowerCase(java.util.Locale.ROOT));
            if (timeSchema == null) return null;
            range =
                    rangePredicate(
                            quote + timeWindow.column() + quote,
                            day,
                            timeWindow,
                            timeSchema.sqlType(),
                            periods);
            if (range == null) return null;
        }
        List<String> values = new ArrayList<>(new java.util.LinkedHashSet<>(candidates));
        String col = quote + column + quote;
        String sql =
                "SELECT DISTINCT "
                        + col
                        + " FROM "
                        + qualifiedTable(entity)
                        + " WHERE "
                        + (range != null ? range + " AND " : "")
                        + col
                        + " IN ("
                        + String.join(", ", java.util.Collections.nCopies(values.size(), "?"))
                        + ")";
        try (java.sql.Connection c = openFor(entity);
                java.sql.PreparedStatement st = c.prepareStatement(sql)) {
            st.setQueryTimeout(SAMPLE_TIMEOUT_SECONDS);
            for (int k = 0; k < values.size(); k++) st.setString(k + 1, values.get(k));
            java.util.Set<String> out = new java.util.LinkedHashSet<>();
            try (java.sql.ResultSet rs = st.executeQuery()) {
                while (rs.next()) if (rs.getString(1) != null) out.add(rs.getString(1));
            }
            return out;
        } catch (java.sql.SQLException | RuntimeException e) {
            log.warn(
                    "Recent values of {}.{} unavailable: {}",
                    entity.getTableName(),
                    column,
                    e.getMessage());
            return null;
        }
    }

    /**
     * {@code periods} periods ending at {@code day}: days for {@code yyyymmdd} and {@code date}
     * columns, months for {@code yyyymm}. Null when the day does not match the format.
     */
    static String rangePredicate(
            String quotedTimeCol, String day, TimeWindow timeWindow, String sqlType, int periods) {
        if (day == null || timeWindow == null || timeWindow.format() == null) return null;
        String from;
        String to;
        try {
            switch (timeWindow.format().toLowerCase(java.util.Locale.ROOT)) {
                case "yyyymm" -> {
                    if (!day.matches("\\d{6}")) return null;
                    java.time.YearMonth end = java.time.YearMonth.parse(day, FMT_YYYYMM);
                    from = end.minusMonths(periods - 1L).format(FMT_YYYYMM);
                    to = end.format(FMT_YYYYMM);
                }
                case "yyyymmdd" -> {
                    if (!day.matches("\\d{8}")) return null;
                    java.time.LocalDate end = java.time.LocalDate.parse(day, FMT_YYYYMMDD);
                    from = end.minusDays(periods - 1L).format(FMT_YYYYMMDD);
                    to = end.format(FMT_YYYYMMDD);
                }
                case "date" -> {
                    java.time.LocalDate end = java.time.LocalDate.parse(day);
                    return quotedTimeCol
                            + " >= '"
                            + end.minusDays(periods - 1L)
                            + "' AND "
                            + quotedTimeCol
                            + " < '"
                            + end.plusDays(1)
                            + "'";
                }
                default -> {
                    return null;
                }
            }
        } catch (RuntimeException e) {
            return null;
        }
        boolean numeric =
                sqlType != null
                        && sqlType.toUpperCase(java.util.Locale.ROOT)
                                .matches(".*(INT|DECIMAL|NUMERIC|NUMBER).*");
        String q = numeric ? "" : "'";
        return quotedTimeCol
                + " >= "
                + q
                + from
                + q
                + " AND "
                + quotedTimeCol
                + " <= "
                + q
                + to
                + q;
    }

    private String resolveTimeWindowPredicate(
            java.sql.Connection c,
            String table,
            String quote,
            TimeWindow timeWindow,
            java.util.Map<String, ColumnSchema> schemaByCol) {
        if (timeWindow == null
                || timeWindow.column() == null
                || !timeWindow.column().matches("[A-Za-z0-9_]{1,128}")) return null;
        ColumnSchema colSchema =
                schemaByCol.get(timeWindow.column().toLowerCase(java.util.Locale.ROOT));
        if (colSchema == null) return null;
        String timeCol = quote + timeWindow.column() + quote;
        // Daily tables: read one day, the day before yesterday, found by cheap single-day probes
        // instead of MAX() over a large table.
        String day = probeRecentDay(c, table, timeCol, timeWindow, colSchema.sqlType());
        if (day != null) return day;
        String maxSql =
                "SELECT MAX(" + timeCol + ") FROM " + table + " WHERE " + timeCol + " IS NOT NULL";
        String maxValue = null;
        try (java.sql.Statement st = c.createStatement()) {
            st.setQueryTimeout(15);
            try (java.sql.ResultSet rs = st.executeQuery(maxSql)) {
                if (rs.next()) maxValue = rs.getString(1);
            }
        } catch (java.sql.SQLException | RuntimeException e) {
            log.warn(
                    "Time window MAX({}) unavailable on {}: {}",
                    timeWindow.column(),
                    table,
                    e.getMessage());
            return null;
        }
        String predicate =
                buildTimeWindowPredicate(timeCol, maxValue, timeWindow, colSchema.sqlType());
        if (predicate == null)
            log.warn(
                    "Time window on {} skipped: MAX({}) = '{}' does not match format {}",
                    table,
                    timeWindow.column(),
                    maxValue,
                    timeWindow.format());
        return predicate;
    }

    /** Days tried for daily tables, newest first: the day before yesterday, then older ones. */
    static java.util.List<java.time.LocalDate> profileDays(java.time.LocalDate today) {
        return DefaultPeriods.candidates("day", today);
    }

    /** {@code col = <day>} for a daily window, quoted unless the column is numeric. */
    static String dayPredicate(
            String quotedTimeCol, java.time.LocalDate day, TimeWindow timeWindow, String sqlType) {
        if (timeWindow == null || timeWindow.format() == null) return null;
        String format = timeWindow.format().toLowerCase(java.util.Locale.ROOT);
        if ("date".equals(format))
            // A range, so DATETIME columns match too.
            return quotedTimeCol
                    + " >= '"
                    + day
                    + "' AND "
                    + quotedTimeCol
                    + " < '"
                    + day.plusDays(1)
                    + "'";
        String value = "yyyymmdd".equals(format) ? day.format(FMT_YYYYMMDD) : null;
        if (value == null) return null;
        boolean numeric =
                sqlType != null
                        && sqlType.toUpperCase(java.util.Locale.ROOT)
                                .matches(".*(INT|DECIMAL|NUMERIC|NUMBER).*")
                        && value.matches("\\d+");
        return quotedTimeCol + " = " + (numeric ? value : "'" + value + "'");
    }

    private String probeRecentDay(
            java.sql.Connection c,
            String table,
            String timeCol,
            TimeWindow timeWindow,
            String sqlType) {
        java.time.LocalDate today = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai"));
        for (java.time.LocalDate day : profileDays(today)) {
            String predicate = dayPredicate(timeCol, day, timeWindow, sqlType);
            if (predicate == null) return null;
            try (java.sql.Statement st = c.createStatement()) {
                st.setQueryTimeout(15);
                try (java.sql.ResultSet rs =
                        st.executeQuery(
                                "SELECT 1 FROM " + table + " WHERE " + predicate + " LIMIT 1")) {
                    if (rs.next()) return predicate;
                }
            } catch (java.sql.SQLException | RuntimeException e) {
                log.warn("Profile day {} on {} unavailable: {}", day, table, e.getMessage());
                return null;
            }
        }
        log.warn(
                "No data on {} in the {} days before yesterday; falling back to MAX",
                table,
                PROFILE_DAYS);
        return null;
    }

    /**
     * Restricts a distinct-value read to the latest period only: {@code yyyymm} and {@code
     * yyyymmdd} columns equal the newest value, {@code date} columns cover its day. Caliber
     * scope values are the same in every period, so one period is enough. Null when the newest
     * value does not match the format.
     */
    static String buildTimeWindowPredicate(
            String quotedTimeCol, String maxValue, TimeWindow timeWindow, String sqlType) {
        if (maxValue == null || timeWindow == null || timeWindow.format() == null) return null;
        String raw = maxValue.trim();
        if (raw.isEmpty()) return null;
        String bound;
        String op = " = ";
        try {
            switch (timeWindow.format().toLowerCase(java.util.Locale.ROOT)) {
                case "yyyymm" -> {
                    if (!raw.matches("\\d{6}")) return null;
                    bound = java.time.YearMonth.parse(raw, FMT_YYYYMM).format(FMT_YYYYMM);
                }
                case "yyyymmdd" -> {
                    if (!raw.matches("\\d{8}")) return null;
                    // spec164: daily tables are sampled on one day only.
                    bound = java.time.LocalDate.parse(raw, FMT_YYYYMMDD).format(FMT_YYYYMMDD);
                }
                case "date" -> {
                    String datePart = raw.length() >= 10 ? raw.substring(0, 10) : raw;
                    java.time.LocalDate day = java.time.LocalDate.parse(datePart);
                    return quotedTimeCol
                            + " >= '"
                            + day
                            + "' AND "
                            + quotedTimeCol
                            + " < '"
                            + day.plusDays(1)
                            + "'";
                }
                default -> {
                    return null;
                }
            }
        } catch (RuntimeException e) {
            return null;
        }
        boolean numeric =
                sqlType != null
                        && sqlType.toUpperCase(java.util.Locale.ROOT)
                                .matches(".*(INT|DECIMAL|NUMERIC|NUMBER).*")
                        && bound.matches("\\d+");
        return quotedTimeCol + op + (numeric ? bound : "'" + bound + "'");
    }

    /** Updates the dataset description and refreshes the metadata used by the agent. */
    @Transactional
    public DatasetEntity updateDescription(String ownerId, String datasetId, String description) {
        DatasetEntity entity = get(ownerId, datasetId);
        if (description == null) {
            throw new DatasetException("Dataset description is required", 400);
        }
        java.util.function.Supplier<DatasetEntity> save =
                () -> {
                    entity.setDescription(description.trim());
                    entity.setUpdatedAt(Instant.now());
                    repository.save(entity);
                    registry.add(toDataSource(entity));
                    markDraftChanged(entity.getGroupId());
                    return entity;
                };
        return metadataDraftSync == null
                ? save.get()
                : metadataDraftSync.update(ownerId, entity, description, List.of(), save);
    }

    /**
     * spec172: the BI report shown with answers read from this table; both blank clears it. It is
     * not part of the model, so neither the draft nor the published version changes.
     */
    @Transactional
    public DatasetEntity updateReport(
            String userId, String datasetId, String reportName, String reportId) {
        DatasetEntity entity = get(userId, datasetId);
        String name = reportName == null ? "" : reportName.strip();
        String id = reportId == null ? "" : reportId.strip();
        if (name.isEmpty() != id.isEmpty())
            throw new DatasetException("报表名称和报表 ID 需要同时填写，或同时清空", 400);
        if (name.length() > 200 || name.chars().anyMatch(Character::isISOControl))
            throw new DatasetException("报表名称不能超过 200 字，且不能包含换行", 400);
        if (!id.isEmpty() && !id.matches("[A-Za-z0-9_-]{1,64}"))
            throw new DatasetException("报表 ID 只能包含字母、数字、下划线和短横线，最长 64 位", 400);
        entity.setReport(name.isEmpty() ? null : name, id.isEmpty() ? null : id);
        return repository.save(entity);
    }

    /** Updates column business descriptions and re-registers the source so the agent sees them. */
    @Transactional
    public DatasetEntity updateColumnDescriptions(
            String ownerId, String datasetId, List<ColumnDescUpdate> updates) {
        DatasetEntity entity = get(ownerId, datasetId);
        if (updates == null
                || updates.stream()
                        .anyMatch(
                                u ->
                                        u == null
                                                || u.name() == null
                                                || (u.description() != null
                                                        && u.description().length() > 10000)
                                                || (u.displayName() != null
                                                        && u.displayName().length() > 191)))
            throw new DatasetException("请检查字段更新列表", 400);
        java.util.function.Supplier<DatasetEntity> save =
                () -> {
                    List<ColumnSchema> cols = new ArrayList<>(readColumns(entity));
                    if (updates.size() > cols.size()) {
                        throw new DatasetException("请检查字段更新列表", 400);
                    }
                    for (ColumnDescUpdate u : updates) {
                        if (cols.stream().noneMatch(c -> c.name().equals(u.name()))) {
                            throw new DatasetException("请检查字段名、显示名或说明长度", 400);
                        }
                        for (int i = 0; i < cols.size(); i++) {
                            ColumnSchema c = cols.get(i);
                            if (c.name().equals(u.name())) {
                                var updated =
                                        c.withDescription(
                                                u.description(), ColumnSchema.SOURCE_USER);
                                if (u.displayName() != null)
                                    updated = updated.withDisplayName(u.displayName().strip());
                                cols.set(i, updated);
                            }
                        }
                    }
                    entity.setColumnSchemaJson(writeJson(cols));
                    entity.setUpdatedAt(Instant.now());
                    repository.save(entity);
                    registry.add(toDataSource(entity));
                    markDraftChanged(entity.getGroupId());
                    return entity;
                };
        return metadataDraftSync == null
                ? save.get()
                : metadataDraftSync.update(ownerId, entity, null, updates, save);
    }

    private String writeJson(List<?> columns) {
        try {
            return mapper.writeValueAsString(columns);
        } catch (Exception e) {
            throw new DatasetException("Failed to serialize column schema: " + e.getMessage(), e);
        }
    }

    private DataSource toDataSource(DatasetEntity e) {
        Map<String, String> properties = new LinkedHashMap<>();
        ExternalDataSourceEntity external = resolveExternal(e);
        if (external != null) {
            properties.put(
                    "jdbcUrl", withSchema(introspector.validatedUrl(external), e.getSchemaName()));
            properties.put("username", external.getUsername());
            properties.put("password", external.getPassword());
            properties.put("externalDataSourceId", external.getId());
        } else {
            properties.put("jdbcUrl", props.url());
            properties.put("username", props.username());
            properties.put("password", props.password());
        }
        properties.put("ownerId", e.getOwnerId());
        properties.put("tableName", e.getTableName());
        properties.put("datasetId", e.getId());
        if (e.getGroupId() != null) {
            properties.put("groupId", e.getGroupId());
        }
        // Keep schema metadata available for baseline MDL assembly and modeling views.
        if (e.getColumnSchemaJson() != null && !e.getColumnSchemaJson().isBlank()) {
            properties.put("columnSchemaJson", e.getColumnSchemaJson());
        }
        // Description contains generated or manually edited table metadata (for SystemPrompt).
        String desc =
                (e.getDescription() == null || e.getDescription().isBlank())
                        ? "User-uploaded dataset '" + e.getName() + "'"
                        : e.getDescription();
        return new DataSource(
                e.getId(), e.getName(), desc, "jdbc", null, List.of("user-dataset"), properties);
    }

    private ExternalDataSourceEntity resolveExternal(DatasetEntity e) {
        if (!"datasource".equals(e.getOrigin()) || e.getExternalDataSourceId() == null) {
            return null;
        }
        var source =
                externalSources
                        .findById(e.getExternalDataSourceId())
                        .orElseThrow(() -> new DatasetException("关联数据源不存在，请联系管理员检查", 409));
        ExternalDataSourceAccess.requireActive(source);
        return source;
    }

    /** Replaces the database segment of a jdbc url with the given schema. */
    private static String withSchema(String jdbcUrl, String schema) {
        int qi = jdbcUrl.indexOf('?');
        String head = qi >= 0 ? jdbcUrl.substring(0, qi) : jdbcUrl;
        String params = qi >= 0 ? jdbcUrl.substring(qi) : "";
        int schemeEnd = head.indexOf("//");
        int slash = schemeEnd >= 0 ? head.indexOf('/', schemeEnd + 2) : -1;
        String authority = slash >= 0 ? head.substring(0, slash) : head;
        return authority + "/" + schema + params;
    }

    private java.sql.Connection openFor(DatasetEntity e) throws java.sql.SQLException {
        ExternalDataSourceEntity external = resolveExternal(e);
        java.sql.Connection c;
        if (external != null) {
            c = introspector.open(external);
        } else {
            c =
                    java.sql.DriverManager.getConnection(
                            props.url(), props.username(), props.password());
        }
        c.setReadOnly(true);
        return c;
    }

    private String qualifiedTable(DatasetEntity e) {
        if ("datasource".equals(e.getOrigin())) {
            ExternalDataSourceEntity external = resolveExternal(e);
            String q =
                    external != null && "postgresql".equalsIgnoreCase(external.getKind())
                            ? "\""
                            : "`";
            validateIdentifier(e.getSchemaName(), "schema");
            validateIdentifier(e.getTableName(), "table");
            return q + e.getSchemaName() + q + "." + q + e.getTableName() + q;
        }
        validateIdentifier(e.getTableName(), "table");
        return "`" + e.getTableName() + "`";
    }

    private static void validateIdentifier(String name, String label) {
        if (name == null || !SAFE_IDENTIFIER.matcher(name).matches()) {
            throw new IllegalArgumentException("非法" + label + "标识符: " + name);
        }
    }

    @Override
    public List<String> authorizedGroupIds(String userId, List<String> selected) {
        return access.visible(userId, selected == null ? List.of() : selected).stream()
                .map(DatasetGroupEntity::getId)
                .toList();
    }

    @Override
    public String semanticViewsText(java.util.List<String> onlyGroups) {
        // specs/019 §7: views live as workspace files now. Without an explicit group boundary we
        // render nothing, so another tenant's workspace can never leak into the prompt.
        if (onlyGroups == null || onlyGroups.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (String gid : new java.util.LinkedHashSet<>(onlyGroups)) {
            if (gid == null || gid.isBlank()) {
                continue;
            }
            for (MdlWorkspaceReader.WorkspaceView v : workspaceReader.read(gid).views()) {
                if (sb.length() > 0) {
                    sb.append('\n');
                }
                sb.append(v.name());
                if (v.description() != null && !v.description().isBlank()) {
                    sb.append("：").append(v.description().replace("\n", " "));
                }
                // specs/020: the statement itself is the best schema hint (upstream _describe_view
                // parity) — it shows the output columns so the model never needs describe on a
                // view.
                String statement = flattenStatement(v.sql());
                if (!statement.isEmpty()) {
                    sb.append("\n  SQL: ").append(statement);
                }
            }
        }
        return sb.toString();
    }

    /** Prompt statement line cap per view (upstream _view_record keeps a 200-char prefix). */
    private static final int MAX_VIEW_STATEMENT_CHARS = 400;

    /**
     * Folds a view statement onto one prompt-safe line and caps its length (specs/020): newlines
     * would break the one-entry-per-line catalog layout, and over-long statements would crowd
     * out the rest of [KNOWLEDGE_BASE_OVERVIEW].
     */
    static String flattenStatement(String sql) {
        if (sql == null || sql.isBlank()) {
            return "";
        }
        String flat = sql.replaceAll("\\s+", " ").trim();
        return flat.length() <= MAX_VIEW_STATEMENT_CHARS
                ? flat
                : flat.substring(0, MAX_VIEW_STATEMENT_CHARS) + "…";
    }

    @Override
    public String semanticBusinessRulesText(String ownerId, java.util.List<String> onlyGroups) {
        if (ownerId == null || ownerId.isBlank()) {
            return "";
        }
        // specs/019 §7: business rules live as knowledge/rules/*.md inside each workspace; every
        // candidate group is owner-checked before its rule files are read.
        List<DatasetGroupEntity> groups =
                access.visible(ownerId, onlyGroups == null ? List.of() : onlyGroups);
        StringBuilder sb = new StringBuilder();
        for (DatasetGroupEntity g : groups) {
            if (!activeGroup(g.getId())) continue;
            String text = workspaceReader.readKnowledgeRules(g.getId());
            if (text.isBlank()) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append('\n');
            }
            sb.append("【").append(g.getName()).append("】\n").append(text);
        }
        return sb.toString();
    }

    @Override
    public String relationsFor(String ownerId, String table) {
        return relationsFor(ownerId, table, null);
    }

    @Override
    public String relationsFor(String ownerId, String table, java.util.List<String> onlyGroups) {
        if (table == null || table.isBlank()) {
            return "";
        }
        java.util.Set<String> want =
                onlyGroups == null || onlyGroups.isEmpty()
                        ? null
                        : new java.util.HashSet<>(onlyGroups);
        List<String> visibleIds = authorizedGroupIds(ownerId, onlyGroups);
        List<DatasetEntity> mine =
                visibleIds.isEmpty()
                        ? List.of()
                        : repository.findByGroupIdInOrderByCreatedAtDesc(visibleIds);
        Map<String, DatasetEntity> byId = new HashMap<>();
        Set<String> matchIds = new HashSet<>();
        Set<String> groupIds = new HashSet<>();
        for (DatasetEntity d : mine) {
            if (want != null && (d.getGroupId() == null || !want.contains(d.getGroupId()))) {
                continue;
            }
            byId.put(d.getId(), d);
            if (d.getGroupId() != null) {
                groupIds.add(d.getGroupId());
            }
            if (d.getName().equalsIgnoreCase(table)
                    || d.getTableName().equalsIgnoreCase(table)
                    || d.getId().equals(table)) {
                matchIds.add(d.getId());
            }
        }
        if (matchIds.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (String gid : groupIds) {
            if (want != null && !want.contains(gid)) {
                continue;
            }
            for (DatasetRelationEntity r : relationRepository.findByGroupId(gid)) {
                boolean touches =
                        matchIds.contains(r.getSourceDatasetId())
                                || matchIds.contains(r.getTargetDatasetId());
                if (!touches) {
                    continue;
                }
                DatasetEntity a = byId.get(r.getSourceDatasetId());
                DatasetEntity b = byId.get(r.getTargetDatasetId());
                if (a == null || b == null) {
                    continue;
                }
                sb.append(a.getTableName());
                if (r.getSourceColumn() != null) {
                    sb.append('.').append(r.getSourceColumn());
                }
                sb.append(" ↔ ").append(b.getTableName());
                if (r.getTargetColumn() != null) {
                    sb.append('.').append(r.getTargetColumn());
                }
                sb.append("  (")
                        .append(r.getRelationType())
                        .append(", conf=")
                        .append(String.format("%.1f", r.getConfidence()))
                        .append(")\n");
                if (r.getSourceColumn() != null && r.getTargetColumn() != null) {
                    sb.append("  建议 JOIN: JOIN ")
                            .append(b.getTableName())
                            .append(" ON ")
                            .append(a.getTableName())
                            .append('.')
                            .append(r.getSourceColumn())
                            .append(" = ")
                            .append(b.getTableName())
                            .append('.')
                            .append(r.getTargetColumn())
                            .append('\n');
                }
            }
        }
        return sb.toString();
    }

    /** Persisted structured relation edges for a knowledge base (used by the graph tab). */
    public List<DatasetRelationEntity> relationsForGroup(String groupId) {
        return relationRepository.findByGroupId(groupId);
    }

    @Transactional
    public void saveKnowledge(String groupId, String content) {
        DatasetKnowledgeEntity entity =
                knowledgeRepository
                        .findById(groupId)
                        .map(
                                e -> {
                                    e.setContent(content);
                                    e.setUpdatedAt(Instant.now());
                                    return e;
                                })
                        .orElseGet(() -> new DatasetKnowledgeEntity(groupId, content));
        knowledgeRepository.save(entity);
        markDraftChanged(groupId);
        log.info("DatasetService: saved relationship knowledge for group {}", groupId);
    }

    /** Requires publication after dataset membership or physical schema changes. */
    void markMdlDirty(String groupId) {
        if (groupId == null || groupId.isBlank()) {
            return;
        }
        groupRepository.requireModeling(groupId);
    }

    /** Records an unpublished semantic edit; querying keeps using the published snapshot. */
    void markDraftChanged(String groupId) {
        if (groupId == null || groupId.isBlank()) {
            return;
        }
        groupRepository.markDraftChanged(groupId);
    }

    public String knowledgeText(String groupId) {
        return knowledgeRepository
                .findById(groupId)
                .map(DatasetKnowledgeEntity::getContent)
                .orElse("");
    }

    /** ISO timestamp of the knowledge doc's last update, or null when none uploaded. */
    public String knowledgeUpdatedAt(String groupId) {
        return knowledgeRepository
                .findById(groupId)
                .map(DatasetKnowledgeEntity::getUpdatedAt)
                .map(Object::toString)
                .orElse(null);
    }

    @Override
    public String relationshipsText(String ownerId) {
        return relationshipsText(ownerId, null);
    }

    @Override
    public String relationshipsText(String ownerId, java.util.List<String> onlyGroups) {
        if (ownerId == null) {
            return "";
        }
        java.util.Set<String> want =
                onlyGroups == null || onlyGroups.isEmpty()
                        ? null
                        : new java.util.HashSet<>(onlyGroups);
        StringBuilder sb = new StringBuilder();
        for (DatasetGroupEntity g :
                access.visible(ownerId, onlyGroups == null ? List.of() : onlyGroups)) {
            if (!activeGroup(g.getId())) continue;
            if (want != null && !want.contains(g.getId())) {
                continue;
            }
            String content = knowledgeText(g.getId());
            if (content != null && !content.isBlank()) {
                if (sb.length() > 0) {
                    sb.append('\n');
                }
                sb.append("### ").append(g.getName()).append('\n');
                // Append ~100-char summary so the LLM can quickly gauge scope
                String desc = g.getDescription();
                String summary =
                        (desc != null && !desc.isBlank())
                                ? desc
                                : content.length() <= 100
                                        ? content.strip()
                                        : content.substring(0, 100).strip() + "…";
                sb.append("摘要：").append(summary).append('\n');
                sb.append(content);
            }
        }
        return sb.toString();
    }

    @org.springframework.beans.factory.annotation.Autowired
    public DatasetService(
            DatasetRepository repository,
            DatasetGroupRepository groupRepository,
            DatasetKnowledgeRepository knowledgeRepository,
            SemanticViewRepository semanticViews,
            SemanticBusinessRuleRepository semanticBusinessRules,
            ExternalDataSourceRepository externalSources,
            DataSourceIntrospector introspector,
            DatasetRelationRepository relationRepository,
            InMemoryDataSourceRegistry registry,
            TableProvisioner provisioner,
            List<FileParser> parsers,
            DatasetStoreProperties props,
            ObjectMapper mapper,
            DatasetImportService importService,
            SchemaGenerationService schemaGeneration,
            MdlWorkspaceReader workspaceReader,
            KnowledgeBaseAccessService access,
            KnowledgeBaseOperations operations,
            DatasetMetadataDraftSync metadataDraftSync,
            ExternalDataSourceAccess sourceAccess,
            DatasetDeletionCleanup deletionCleanup,
            PlatformTransactionManager transactionManager) {
        this(
                repository,
                groupRepository,
                knowledgeRepository,
                semanticViews,
                semanticBusinessRules,
                externalSources,
                introspector,
                relationRepository,
                registry,
                provisioner,
                parsers,
                props,
                mapper,
                importService,
                schemaGeneration,
                workspaceReader);
        this.access = access;
        this.operations = operations;
        this.metadataDraftSync = metadataDraftSync;
        this.sourceAccess = sourceAccess;
        this.deletionCleanup = deletionCleanup;
        this.transactions =
                transactionManager == null ? null : new TransactionTemplate(transactionManager);
    }

    public DatasetService(
            DatasetRepository repository,
            DatasetGroupRepository groupRepository,
            DatasetKnowledgeRepository knowledgeRepository,
            SemanticViewRepository semanticViews,
            SemanticBusinessRuleRepository semanticBusinessRules,
            ExternalDataSourceRepository externalSources,
            DataSourceIntrospector introspector,
            DatasetRelationRepository relationRepository,
            InMemoryDataSourceRegistry registry,
            TableProvisioner provisioner,
            List<FileParser> parsers,
            DatasetStoreProperties props,
            ObjectMapper mapper,
            DatasetImportService importService,
            SchemaGenerationService schemaGeneration,
            MdlWorkspaceReader workspaceReader,
            KnowledgeBaseAccessService access,
            KnowledgeBaseOperations operations,
            DatasetMetadataDraftSync metadataDraftSync) {
        this(
                repository,
                groupRepository,
                knowledgeRepository,
                semanticViews,
                semanticBusinessRules,
                externalSources,
                introspector,
                relationRepository,
                registry,
                provisioner,
                parsers,
                props,
                mapper,
                importService,
                schemaGeneration,
                workspaceReader,
                access,
                operations,
                metadataDraftSync,
                null,
                null,
                null);
    }
}
