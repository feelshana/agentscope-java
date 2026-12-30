package io.agentscope.dataagent.dataset;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.dataagent.web.persistence.jpa.DatasetEntity;
import io.agentscope.dataagent.web.persistence.jpa.DatasetGroupEntity;
import io.agentscope.dataagent.web.persistence.jpa.DatasetRepository;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Caliber lists of a knowledge base for the modeling page (spec149 P1): which tables a business
 * document declares, whether their list is missing or older than the documents, and each row
 * with its provenance, conflicts and a check that its values exist. Requires MANAGE.
 */
@Service
public class CaliberService {
    private static final Logger log = LoggerFactory.getLogger(CaliberService.class);
    static final String VALUES_FILE = ".platform/caliber-values.json";
    static final int VALUE_LIMIT = 500;
    private static final int REFRESH_THREADS = 4;
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final ObjectMapper EDIT_YAML =
            new ObjectMapper(
                    new com.fasterxml.jackson.dataformat.yaml.YAMLFactory()
                            .disable(
                                    com.fasterxml.jackson.dataformat.yaml.YAMLGenerator.Feature
                                            .WRITE_DOC_START_MARKER)
                            .enable(
                                    com.fasterxml.jackson.dataformat.yaml.YAMLGenerator.Feature
                                            .MINIMIZE_QUOTES));
    private static final int MAX_EDIT_TEXT = 500;
    private static final int MAX_EDIT_VALUES = 50;

    private final DatasetGroupService groups;
    private final MdlWorkspaceService workspace;
    private final DatasetRepository datasets;
    private final TableProvisioner provisioner;
    private final MdlPublishService publisher;
    // spec149 P7-4: reads the full distinct values of an associated (external) table.
    private final DatasetService datasetService;
    private final Executor refreshExecutor;
    private final ExecutorService ownedRefreshPool;
    private final ConcurrentHashMap<String, InFlightVerify> verifyingGroups =
            new ConcurrentHashMap<>();

    private record InFlightVerify(
            String listPath, String selectionKey, CompletableFuture<List<Check>> future) {}

    public CaliberService(
            DatasetGroupService groups,
            MdlWorkspaceService workspace,
            DatasetRepository datasets,
            TableProvisioner provisioner,
            MdlPublishService publisher) {
        this(groups, workspace, datasets, provisioner, publisher, null, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public CaliberService(
            DatasetGroupService groups,
            MdlWorkspaceService workspace,
            DatasetRepository datasets,
            TableProvisioner provisioner,
            MdlPublishService publisher,
            DatasetService datasetService) {
        this(groups, workspace, datasets, provisioner, publisher, datasetService, null);
    }

    CaliberService(
            DatasetGroupService groups,
            MdlWorkspaceService workspace,
            DatasetRepository datasets,
            TableProvisioner provisioner,
            MdlPublishService publisher,
            DatasetService datasetService,
            Executor refreshExecutor) {
        this.groups = groups;
        this.workspace = workspace;
        this.datasets = datasets;
        this.provisioner = provisioner;
        this.publisher = publisher;
        this.datasetService = datasetService;
        if (refreshExecutor != null) {
            this.refreshExecutor = refreshExecutor;
            this.ownedRefreshPool = null;
        } else {
            AtomicInteger seq = new AtomicInteger(1);
            this.ownedRefreshPool =
                    Executors.newFixedThreadPool(
                            REFRESH_THREADS,
                            r -> {
                                Thread t = new Thread(r, "caliber-values-" + seq.getAndIncrement());
                                t.setDaemon(true);
                                return t;
                            });
            this.refreshExecutor = this.ownedRefreshPool;
        }
    }

    @PreDestroy
    void shutdownRefreshPool() {
        if (ownedRefreshPool != null) {
            ownedRefreshPool.shutdownNow();
        }
    }

    /** {@code kind}: missing in the table, recent range, or sample, respectively. */
    public record ValueIssue(String column, String value, String kind) {}

    public record Row(
            String name,
            String group,
            String condition,
            Map<String, List<String>> where,
            List<String> synonyms,
            String note,
            String pending,
            String combine,
            CaliberSources.RowSource source,
            List<ValueIssue> valueIssues,
            // spec149 P2: REVIEW_PENDING, VERIFY_PENDING, PROBLEM or PASSED (CaliberReviews).
            String review,
            String reviewedBy,
            String verifiedBy,
            // spec149 P7-4: a caliber's own unit; shown and edited on the review page.
            String unit,
            // The measure column the caliber reports (value.measure); null: the default measure.
            String measure) {}

    /**
     * {@code status}: DRAFTABLE (documents, no list), OUTDATED (a document changed or was added
     * since the list was drafted), CURRENT, MANUAL (a list no document declares), or NO_DOCUMENT
     * (a caliber knowledge base's table with neither a list nor a declaring document, spec153).
     */
    public record Table(
            String model,
            String listPath,
            String subject,
            String status,
            List<String> documents,
            List<String> changedDocuments,
            String viewName,
            String cubeName,
            List<String> errors,
            List<Row> rows,
            List<CaliberSources.Conflict> conflicts,
            boolean scenarioReviewed,
            // Whether the draft list ships on the next publish (CaliberReviews#publishable).
            boolean publishable,
            // NONE: never published, query uses the base model; CURRENT: the published list equals
            // the draft; OLDER: query still uses an earlier published version of the list.
            String published,
            String viewYaml,
            String cubeYaml,
            List<String> ruleWarnings,
            // spec149 P5: business, audience, measures and scope, reviewed with the scenario.
            CaliberList.Scenario scenario,
            List<ValueIssue> scopeIssues,
            // spec153 P1.5: the columns the list uses, for the row edit form.
            List<Column> columns,
            // spec156: question-route conflicts; they block publishing.
            List<String> routeIssues,
            // spec157: rule or glossary lines spelling out row conditions (blocking) and names
            // they quote that no list or model has (hint). Knowledge-base wide, the same on every
            // table.
            List<String> ruleConditions,
            List<String> ruleReferences,
            // spec160: CALIBER (a caliber list, or none yet) or DETAIL (a detail declaration, or a
            // table its document declares as one). A DETAIL table's listPath is details/<name>.yml
            // and its one row is the declaration.
            String kind,
            // spec165: set when the table is answered by the user's own words; null otherwise.
            CaliberList.Lookup lookup,
            // spec180: what the data says about the table's type; null for a ref_sql model.
            Mix mix) {
        Table withMix(Mix value) {
            return new Table(
                    model,
                    listPath,
                    subject,
                    status,
                    documents,
                    changedDocuments,
                    viewName,
                    cubeName,
                    errors,
                    rows,
                    conflicts,
                    scenarioReviewed,
                    publishable,
                    published,
                    viewYaml,
                    cubeYaml,
                    ruleWarnings,
                    scenario,
                    scopeIssues,
                    columns,
                    routeIssues,
                    ruleConditions,
                    ruleReferences,
                    kind,
                    lookup,
                    value);
        }
    }

    /**
     * spec180: {@code status} is MIXED, PLAIN or UNKNOWN ({@link TableMix}). {@code suggest}: the
     * data is mixed but the draft is not answered by value combinations and nobody chose to keep
     * it that way ({@code kept}).
     */
    public record Mix(
            String status,
            String period,
            List<TableMix.Column> columns,
            boolean kept,
            boolean suggest) {}

    public static final String KIND_CALIBER = "CALIBER";
    public static final String KIND_DETAIL = "DETAIL";

    /**
     * A column a list uses: its display name from the model and the values the platform counted
     * ({@code null} when not counted, e.g. too many values or only a sample is known).
     */
    public record Column(String name, String label, List<String> values) {}

    /**
     * spec153 P1.5: a person's edit of one caliber from the review page. The name cannot change;
     * blank texts are removed from the list.
     */
    public record RowEdit(
            String group,
            List<String> synonyms,
            Map<String, List<String>> where,
            String unit,
            String note,
            String pending,
            // Rows of several values add up (combine: sum); only a person confirms it (P7-1).
            boolean combine,
            // The measure column this caliber reports (value.measure); blank keeps the default.
            String measure) {
        public RowEdit(
                String group,
                List<String> synonyms,
                Map<String, List<String>> where,
                String unit,
                String note,
                String pending,
                boolean combine) {
            this(group, synonyms, where, unit, note, pending, combine, null);
        }
    }

    public List<Table> overview(String userId, String groupId) {
        long start = System.nanoTime();
        boolean caliberKb = groups.getGroup(userId, groupId).isCaliberMode();
        long lockRequested = System.nanoTime();
        record LockedSnapshot(long startedAt, Snapshot snapshot) {}
        LockedSnapshot read =
                workspace.withWorkspaceLock(
                        groupId,
                        () -> new LockedSnapshot(System.nanoTime(), snapshot(groupId, caliberKb)));
        long snapshotDone = System.nanoTime();
        Snapshot snapshot = read.snapshot();
        // Value lookups may query the dataset database; never hold the workspace lock for them.
        Map<String, ValueEvidence> values = values(groupId, snapshot);
        long valuesDone = System.nanoTime();
        List<Table> out = new ArrayList<>();
        for (String model : snapshot.models())
            out.add(withMix(snapshot, table(snapshot, model, values.get(model))));
        long done = System.nanoTime();
        long elapsed = TimeUnit.NANOSECONDS.toMillis(done - start);
        if (elapsed >= 3_000) {
            log.warn(
                    "[caliber-read] group={} elapsedMs={} accessMs={} lockWaitMs={}"
                            + " snapshotMs={} valuesMs={} assembleMs={}",
                    groupId,
                    elapsed,
                    TimeUnit.NANOSECONDS.toMillis(lockRequested - start),
                    TimeUnit.NANOSECONDS.toMillis(read.startedAt() - lockRequested),
                    TimeUnit.NANOSECONDS.toMillis(snapshotDone - read.startedAt()),
                    TimeUnit.NANOSECONDS.toMillis(valuesDone - snapshotDone),
                    TimeUnit.NANOSECONDS.toMillis(done - valuesDone));
        }
        return out;
    }

    /** {@code version}: the published version; {@code text}: empty when nothing is published. */
    public record QueryCatalog(int version, String text) {}

    /** The table catalog a question is answered with, exactly as the model reads it. */
    public QueryCatalog queryCatalog(String userId, String groupId) {
        DatasetGroupEntity group = groups.getGroup(userId, groupId);
        String text = group.isCaliberMode() ? CaliberContext.catalog(published(groupId)) : "";
        return new QueryCatalog(group.getMdlVersion(), text);
    }

    /** What {@code open_table} tells the model about one table of the catalog. */
    public String queryTable(String userId, String groupId, String name) {
        DatasetGroupEntity group = groups.getGroup(userId, groupId);
        String text = group.isCaliberMode() ? CaliberContext.table(published(groupId), name) : null;
        if (text == null) throw new DatasetException("已发布的选表目录里没有「" + name + "」", 404);
        return text;
    }

    private Path published(String groupId) {
        return workspace.workspaceRoot(groupId).getParent().resolve("published");
    }

    // ------------------------------------------------------------------ snapshot

    private record Snapshot(
            Path root,
            List<String> models,
            Map<String, String> listPathByModel,
            Map<String, CaliberCompiler.Compiled> compiled,
            Map<String, Map<String, String>> documentsByModel,
            CaliberSources.State sources,
            Map<String, String> datasetByModel,
            Map<String, CaliberValues> cachedValues,
            Map<String, CaliberReviews.ListReview> reviews,
            Map<String, List<String>> ruleWarnings,
            Map<String, List<String>> routeIssues,
            List<String> ruleConditions,
            List<String> ruleReferences,
            Map<String, String> draftLists,
            Map<String, String> publishedLists,
            // spec160: detail declarations by lower-cased model, and the models documents
            // declare as detail tables.
            Map<String, String> detailPathByModel,
            Map<String, String> draftDetails,
            Map<String, String> publishedDetails,
            Set<String> documentDetails,
            // spec180: findings by lower-cased model; UNKNOWN when the table was not read.
            Map<String, TableMix> mixes) {}

    private Snapshot snapshot(String groupId, boolean allTables) {
        Path root = workspace.workspaceRoot(groupId);
        Map<String, String> listPathByModel = new LinkedHashMap<>();
        Map<String, CaliberCompiler.Compiled> compiled = new LinkedHashMap<>();
        Set<String> models = new LinkedHashSet<>();
        for (Map.Entry<String, String> list : CaliberCompiler.lists(root).entrySet()) {
            // A removed table's list stays on disk but is not a table of this knowledge base.
            if (CaliberCompiler.dormantModel(root, list.getValue()) != null) continue;
            CaliberCompiler.Compiled c =
                    CaliberCompiler.compile(root, list.getKey(), list.getValue());
            String model =
                    c.list() != null ? c.list().model() : modelOf(list.getKey(), list.getValue());
            if (model == null) model = list.getKey();
            listPathByModel.put(model.toLowerCase(Locale.ROOT), list.getKey());
            compiled.put(list.getKey(), c);
            models.add(model);
        }
        Map<String, String> draftDetails = DetailDeclaration.declarations(root);
        Map<String, String> detailPathByModel = new LinkedHashMap<>();
        for (Map.Entry<String, String> d : draftDetails.entrySet()) {
            if (CaliberCompiler.dormantModel(root, d.getValue()) != null) continue;
            DetailDeclaration.Parsed parsed = DetailDeclaration.parse(d.getKey(), d.getValue());
            String model = parsed.declaration() == null ? d.getKey() : parsed.declaration().model();
            detailPathByModel.put(model.toLowerCase(Locale.ROOT), d.getKey());
            if (models.stream().noneMatch(model::equalsIgnoreCase)) models.add(model);
        }
        Map<String, Map<String, String>> documentsByModel =
                new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (String model : modelNames(root)) {
            Map<String, String> docs = BusinessDocumentService.documentsFor(root, model);
            if (docs.isEmpty()) {
                // spec153: in a caliber knowledge base every table needs a list before release
                // (ADR0156), so a table without a document is listed as waiting for one instead
                // of being hidden. ref_sql models are not tables.
                boolean listed = models.stream().anyMatch(m -> m.equalsIgnoreCase(model));
                if (allTables
                        && !listed
                        && !Files.exists(
                                root.resolve("models").resolve(model).resolve("ref_sql.sql")))
                    models.add(model);
                continue;
            }
            documentsByModel.put(model, docs);
            models.add(model);
        }
        Map<String, TableMix> mixes = mixes(groupId);
        return new Snapshot(
                root,
                List.copyOf(models),
                listPathByModel,
                compiled,
                documentsByModel,
                CaliberSources.read(root),
                datasetMapping(root),
                readValues(root),
                CaliberReviews.read(root),
                ruleWarnings(root, allTables),
                CaliberCompiler.routeConflicts(root),
                allTables ? CaliberCompiler.ruleConditions(root) : List.of(),
                allTables ? CaliberCompiler.ruleReferences(root) : List.of(),
                CaliberCompiler.lists(root),
                CaliberCompiler.lists(root.getParent().resolve("published")),
                detailPathByModel,
                draftDetails,
                DetailDeclaration.declarations(root.getParent().resolve("published")),
                documentDetails(root, mixes),
                mixes);
    }

    /** Tables a document declares object statistics tables and the data does not contradict. */
    private static Set<String> documentDetails(Path root, Map<String, TableMix> mixes) {
        Set<String> out =
                new LinkedHashSet<>(BusinessDocumentService.detailModels(root, modelNames(root)));
        out.removeIf(
                m -> mixes.containsKey(m) && mixes.get(m).isMixed() && !TableMix.kept(root, m));
        return out;
    }

    private Map<String, TableMix> mixes(String groupId) {
        if (datasets == null) return Map.of();
        return TableMix.byModel(workspace.workspaceRoot(groupId), datasets.findByGroupId(groupId));
    }

    /** spec180: reads the type of every table not read before, e.g. those added earlier. */
    public List<Table> detectMix(String userId, String groupId) {
        groups.getGroup(userId, groupId);
        List<String> failed = new ArrayList<>();
        for (DatasetEntity d : datasets.findByGroupId(groupId))
            if (d.getTableName() != null
                    && TableMix.stored(d.getSampleSummaryJson()) == null
                    && TableMix.UNKNOWN.equals(datasetService.detectMix(userId, d).status()))
                failed.add(d.getTableName());
        if (!failed.isEmpty()) log.warn("[table-mix] group={} unreadable={}", groupId, failed);
        return overview(userId, groupId);
    }

    /**
     * spec180: a person answers a mixed table by its value combinations: an object statistics
     * declaration becomes a caliber list, an existing list gets its lookup. The result has to be
     * reviewed and verified before it ships.
     */
    public Table combine(String userId, String groupId, String listPath) {
        groups.getGroup(userId, groupId);
        String path =
                workspace.withWorkspaceLock(
                        groupId,
                        () -> {
                            // Re-check after waiting for the lock: access may have been revoked.
                            groups.getGroup(userId, groupId);
                            Path root = workspace.workspaceRoot(groupId);
                            Map<String, TableMix> found = mixes(groupId);
                            String next = listPath;
                            String model;
                            if (DetailDeclaration.isPath(listPath)) {
                                String yaml = DetailDeclaration.declarations(root).get(listPath);
                                if (yaml == null)
                                    throw new DatasetException("明细声明不存在：" + listPath, 404);
                                DetailDeclaration d =
                                        DetailDeclaration.parse(listPath, yaml).declaration();
                                if (d == null) throw new DatasetException("明细声明有问题，先修正", 409);
                                model = d.model();
                                next =
                                        TableMixDraft.convert(
                                                root, listPath, d, mixed(found, model));
                                // The list says what the declaration said, so no document is new.
                                CaliberSources.drafted(
                                        root,
                                        next,
                                        BusinessDocumentService.documentsFor(root, model));
                                DraftChangeLog.record(
                                        root, listPath, ModelingTurnPurpose.EDIT, userId);
                            } else {
                                CaliberList list = requireList(root, listPath);
                                model = list.model();
                                if (list.lookup() == null)
                                    TableMixDraft.open(root, listPath, mixed(found, model));
                            }
                            TableMix.keep(root, model, false);
                            CaliberCompiler.sync(root);
                            DraftChangeLog.record(root, next, ModelingTurnPurpose.EDIT, userId);
                            return next;
                        });
        groups.markMdlDirty(userId, groupId);
        return tableOf(userId, groupId, path);
    }

    private static TableMix mixed(Map<String, TableMix> found, String model) {
        TableMix mix = found.get(model.toLowerCase(Locale.ROOT));
        if (mix == null || !mix.isMixed())
            throw new DatasetException("这张表没有发现汇总值与明细混在同一列，不能改为组合表", 409);
        return mix;
    }

    /** spec180: a person keeps a mixed table as it is, or takes that back. */
    public Table keepMix(String userId, String groupId, String listPath, boolean keep) {
        groups.getGroup(userId, groupId);
        Table table = tableOf(userId, groupId, listPath);
        workspace.withWorkspaceLock(
                groupId,
                () -> {
                    groups.getGroup(userId, groupId);
                    TableMix.keep(workspace.workspaceRoot(groupId), table.model(), keep);
                    return null;
                });
        return tableOf(userId, groupId, listPath);
    }

    private static Map<String, List<String>> ruleWarnings(Path root, boolean caliberKb) {
        Map<String, List<String>> out = new TreeMap<>();
        for (MdlTypes.MdlIssue issue : CaliberCompiler.ruleWarnings(root)) {
            // spec157: in a caliber knowledge base these are blocking rule conditions instead.
            if (caliberKb && issue.message().contains("疑似口径漏进规则")) continue;
            int at = issue.message().lastIndexOf("口径清单 ");
            String list = at < 0 ? "" : issue.message().substring(at + "口径清单 ".length()).strip();
            out.computeIfAbsent(list, k -> new ArrayList<>()).add(issue.message());
        }
        return out;
    }

    private static String modelOf(String path, String yaml) {
        CaliberList.Parsed parsed = CaliberList.parse(path, yaml);
        return parsed.list() == null ? null : parsed.list().model();
    }

    private static List<String> modelNames(Path root) {
        Path dir = root.resolve("models");
        if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) return List.of();
        try (Stream<Path> dirs = Files.list(dir)) {
            return dirs.filter(Files::isDirectory)
                    .filter(d -> Files.isRegularFile(d.resolve("metadata.yml")))
                    .map(d -> d.getFileName().toString())
                    .sorted()
                    .toList();
        } catch (IOException e) {
            throw new DatasetException("读取模型列表失败：" + e.getMessage(), e);
        }
    }

    static Map<String, String> datasetMapping(Path root) {
        Path file = root.resolve(".platform/datasets.json");
        Map<String, String> out = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        if (!Files.isRegularFile(file)) return out;
        try {
            Map<String, String> byDataset =
                    JSON.readValue(file.toFile(), new TypeReference<Map<String, String>>() {});
            byDataset.forEach((dataset, model) -> out.put(model, dataset));
        } catch (IOException e) {
            // A missing mapping only disables value checks.
        }
        return out;
    }

    // ------------------------------------------------------------------ table

    private Table table(Snapshot s, String model, ValueEvidence values) {
        String listPath = s.listPathByModel().get(model.toLowerCase(Locale.ROOT));
        Map<String, String> docs = s.documentsByModel().getOrDefault(model, Map.of());
        String detailPath = s.detailPathByModel().get(model.toLowerCase(Locale.ROOT));
        if (listPath == null && detailPath != null) return detailTable(s, model, detailPath, docs);
        if (listPath == null)
            return new Table(
                    model,
                    null,
                    null,
                    docs.isEmpty() ? "NO_DOCUMENT" : "DRAFTABLE",
                    List.copyOf(docs.keySet()),
                    List.of(),
                    null,
                    null,
                    List.of(),
                    List.of(),
                    List.of(),
                    false,
                    false,
                    "NONE",
                    null,
                    null,
                    List.of(),
                    null,
                    List.of(),
                    List.of(),
                    List.of(),
                    s.ruleConditions(),
                    s.ruleReferences(),
                    s.documentDetails().contains(model.toLowerCase(Locale.ROOT))
                            ? KIND_DETAIL
                            : KIND_CALIBER,
                    null,
                    null);
        Map<String, String> drafted = s.sources().documents().getOrDefault(listPath, Map.of());
        List<String> changed = new ArrayList<>();
        docs.forEach(
                (name, hash) -> {
                    if (!hash.equals(drafted.get(name))) changed.add(name);
                });
        String status = docs.isEmpty() ? "MANUAL" : changed.isEmpty() ? "CURRENT" : "OUTDATED";
        CaliberCompiler.Compiled compiled = s.compiled().get(listPath);
        CaliberList list = compiled.list();
        Map<String, CaliberSources.RowSource> sources =
                s.sources().rows().getOrDefault(listPath, Map.of());
        CaliberReviews.ListReview review = s.reviews().get(listPath);
        List<Row> rows = new ArrayList<>();
        if (list != null)
            for (CaliberList.Caliber c : list.calibers()) {
                CaliberReviews.RowReview r = review == null ? null : review.rows().get(c.name());
                rows.add(
                        new Row(
                                c.name(),
                                c.group(),
                                CaliberCompiler.condition(list, c),
                                c.where(),
                                c.synonyms(),
                                c.note(),
                                c.pending(),
                                c.combine(),
                                sources.get(c.name()),
                                valueIssues(list, c, values),
                                CaliberReviews.rowStatus(review, c),
                                r == null ? null : r.reviewedBy(),
                                r == null ? null : r.verifiedBy(),
                                c.unit(),
                                c.value() == null ? null : c.value().measure()));
            }
        List<CaliberSources.Conflict> conflicts =
                s.sources().conflicts().stream().filter(c -> c.list().equals(listPath)).toList();
        return new Table(
                model,
                listPath,
                list == null ? null : list.scenario().subject(),
                status,
                List.copyOf(docs.keySet()),
                changed,
                list == null ? null : list.viewName(),
                list == null ? null : list.cubeName(),
                compiled.errors(),
                rows,
                conflicts,
                list != null && CaliberReviews.scenarioReviewed(review, list),
                list != null
                        && compiled.ok()
                        && CaliberReviews.publishable(review, list, conflicts),
                publishedState(s, listPath),
                compiled.view(),
                compiled.cube(),
                s.ruleWarnings().getOrDefault(listPath, List.of()),
                list == null ? null : list.scenario(),
                list == null ? List.of() : scopeIssues(list, values),
                list == null ? List.of() : columns(s.root(), list, values),
                s.routeIssues().getOrDefault(listPath, List.of()),
                s.ruleConditions(),
                s.ruleReferences(),
                KIND_CALIBER,
                list == null ? null : list.lookup(),
                null);
    }

    /** spec180: the table with its type finding; read from the stored sample, never queried. */
    private static Table withMix(Snapshot s, Table t) {
        TableMix found = s.mixes().get(t.model().toLowerCase(Locale.ROOT));
        if (found == null) return t;
        boolean kept = TableMix.kept(s.root(), t.model());
        TableMix left = found;
        if (KIND_DETAIL.equals(t.kind()) && !t.rows().isEmpty())
            left = found.without(t.rows().get(0).where().keySet());
        else if (t.scenario() != null) left = found.without(t.scenario().fixedScope().keySet());
        return t.withMix(
                new Mix(
                        left.status(),
                        left.period(),
                        left.columns(),
                        kept,
                        left.isMixed() && !kept && t.listPath() != null && t.lookup() == null));
    }

    /**
     * spec160: a detail table on the caliber page. Its declaration is reviewed and verified as
     * one item; the generated entry View is shown read-only. Documents are not hashed per draft,
     * so an updated document shows no OUTDATED state: the person asks the assistant to update.
     */
    private Table detailTable(Snapshot s, String model, String path, Map<String, String> docs) {
        String yaml = s.draftDetails().get(path);
        DetailDeclaration.Compiled compiled = DetailDeclaration.compile(s.root(), path, yaml);
        DetailDeclaration d = compiled.declaration();
        CaliberReviews.ListReview review = s.reviews().get(path);
        CaliberReviews.RowReview r =
                review == null ? null : review.rows().get(DetailDeclaration.ITEM);
        String status = DetailDeclaration.status(review, yaml);
        List<Row> rows = new ArrayList<>();
        if (d != null) {
            Map<String, List<String>> where = new LinkedHashMap<>();
            d.fixed().forEach((k, v) -> where.put(k, List.of(v)));
            List<String> notes = new ArrayList<>();
            if (d.description() != null) notes.add(d.description());
            notes.add("可用列：" + String.join("、", d.columns()));
            for (DetailDeclaration.Route route : d.routes())
                notes.add(
                        "问题路由："
                                + String.join("、", route.ask())
                                + (route.note() == null ? "" : "（" + route.note() + "）"));
            rows.add(
                    new Row(
                            DetailDeclaration.ITEM,
                            null,
                            DetailDeclaration.summary(d),
                            where,
                            List.of(),
                            String.join("\n", notes),
                            null,
                            null,
                            null,
                            List.of(),
                            status,
                            r == null ? null : r.reviewedBy(),
                            r == null ? null : r.verifiedBy(),
                            null,
                            null));
        }
        String published = s.publishedDetails().get(path);
        return new Table(
                model,
                path,
                d == null ? null : d.subject(),
                docs.isEmpty() ? "MANUAL" : "CURRENT",
                List.copyOf(docs.keySet()),
                List.of(),
                d == null ? null : d.entry(),
                null,
                compiled.errors(),
                rows,
                List.of(),
                true,
                compiled.ok() && CaliberReviews.PASSED.equals(status),
                published == null ? "NONE" : published.equals(yaml) ? "CURRENT" : "OLDER",
                compiled.view(),
                null,
                List.of(),
                null,
                List.of(),
                List.of(),
                List.of(),
                s.ruleConditions(),
                s.ruleReferences(),
                KIND_DETAIL,
                null,
                null);
    }

    /** Columns the list uses, in list order, with display names and counted values. */
    private static List<Column> columns(Path root, CaliberList list, ValueEvidence values) {
        Map<String, String> labels = displayNames(root, list.model());
        List<Column> out = new ArrayList<>();
        for (String column : referencedColumns(list)) {
            List<String> known =
                    values == null || "sample".equals(values.kind())
                            ? null
                            : values.columns().get(column.toLowerCase(Locale.ROOT));
            out.add(
                    new Column(
                            column,
                            labels.get(column.toLowerCase(Locale.ROOT)),
                            known == null ? null : List.copyOf(known)));
        }
        return out;
    }

    /** Lower-cased column name to the model's display name; empty when unreadable. */
    static Map<String, String> displayNames(Path root, String model) {
        Map<String, String> out = new TreeMap<>();
        if (model == null) return out;
        Path file = root.resolve("models").resolve(model).resolve("metadata.yml");
        if (!Files.isRegularFile(file)) return out;
        try {
            com.fasterxml.jackson.databind.JsonNode doc = EDIT_YAML.readTree(file.toFile());
            for (com.fasterxml.jackson.databind.JsonNode column : doc.path("columns")) {
                String name = column.path("name").asText("");
                String label = column.path("properties").path("displayName").asText("").strip();
                if (!name.isEmpty() && !label.isEmpty())
                    out.put(name.toLowerCase(Locale.ROOT), label);
            }
        } catch (IOException | RuntimeException e) {
            // Labels are a convenience; the form falls back to column names.
        }
        return out;
    }

    private static String publishedState(Snapshot s, String listPath) {
        String published = s.publishedLists().get(listPath);
        if (published == null) return "NONE";
        return published.equals(s.draftLists().get(listPath)) ? "CURRENT" : "OLDER";
    }

    // ------------------------------------------------------------------ review and verification

    /** One generated verification question for a caliber and how the draft expands it. */
    /**
     * {@code segment} is this caliber's part of the generated View: the SQL over the physical
     * model with every condition, which is what the reviewer must judge; {@code expanded} is the
     * Cube query over the View that question answering will run.
     */
    public record Check(
            String caliber,
            String question,
            String query,
            String segment,
            String expanded,
            String error) {}

    /**
     * A person confirms the scenario and/or rows as shown: each conclusion binds to the current
     * content, so a later edit of a row voids only that row. Conflicting rows cannot be passed.
     */
    public Table review(
            String userId,
            String groupId,
            String listPath,
            boolean scenario,
            List<String> calibers) {
        groups.getGroup(userId, groupId);
        if (DetailDeclaration.isPath(listPath)) return reviewDetail(userId, groupId, listPath);
        workspace.withWorkspaceLock(
                groupId,
                () -> {
                    // Re-check after waiting for the lock: access may have been revoked meanwhile.
                    groups.getGroup(userId, groupId);
                    Path root = workspace.workspaceRoot(groupId);
                    CaliberList list = requireList(root, listPath);
                    Set<String> conflicted = conflicted(root, listPath);
                    Map<String, CaliberReviews.ListReview> all = CaliberReviews.read(root);
                    CaliberReviews.ListReview old =
                            all.getOrDefault(listPath, CaliberReviews.ListReview.empty());
                    String at = java.time.Instant.now().toString();
                    Map<String, CaliberReviews.RowReview> rows = new TreeMap<>(old.rows());
                    for (String name : calibers == null ? List.<String>of() : calibers) {
                        CaliberList.Caliber c = requireCaliber(list, name);
                        if (conflicted.contains(name))
                            throw new DatasetException("口径「" + name + "」有待处理的冲突，先选择保留哪个版本再核查", 409);
                        CaliberReviews.RowReview r =
                                rows.getOrDefault(name, CaliberReviews.RowReview.empty());
                        rows.put(
                                name,
                                new CaliberReviews.RowReview(
                                        CaliberSources.hash(c),
                                        userId,
                                        at,
                                        r.verifiedHash(),
                                        r.verifiedBy(),
                                        r.verifiedAt(),
                                        r.problemHash()));
                    }
                    all.put(
                            listPath,
                            new CaliberReviews.ListReview(
                                    scenario
                                            ? CaliberReviews.scenarioHash(list)
                                            : old.scenarioHash(),
                                    scenario ? userId : old.scenarioReviewedBy(),
                                    scenario ? at : old.scenarioReviewedAt(),
                                    rows,
                                    old.lastRun()));
                    CaliberReviews.write(root, all);
                    return null;
                });
        return tableOf(userId, groupId, listPath);
    }

    /**
     * Generates one question per reviewed, not yet verified caliber (or the named ones) and
     * expands it on the draft with {@code cube query --sql-only} plus EXPLAIN; nothing is
     * executed (ADR0132). Only cases that expanded can be judged.
     */
    public List<Check> verify(
            String userId, String groupId, String listPath, List<String> calibers) {
        groups.getGroup(userId, groupId);
        if (DetailDeclaration.isPath(listPath)) return verifyDetail(userId, groupId, listPath);
        String selectionKey =
                calibers == null || calibers.isEmpty()
                        ? "*"
                        : calibers.stream()
                                .sorted()
                                .collect(java.util.stream.Collectors.joining("\u0000"));
        InFlightVerify own = new InFlightVerify(listPath, selectionKey, new CompletableFuture<>());
        InFlightVerify existing = verifyingGroups.putIfAbsent(groupId, own);
        if (existing != null) {
            if (!java.util.Objects.equals(existing.listPath(), listPath)
                    || !existing.selectionKey().equals(selectionKey)) {
                throw new DatasetException("当前分析主题正在验证口径，请稍候", 409);
            }
            try {
                List<Check> result = existing.future().join();
                groups.getGroup(userId, groupId);
                return result;
            } catch (java.util.concurrent.CompletionException e) {
                if (e.getCause() instanceof RuntimeException re) throw re;
                throw new DatasetException("口径验证失败：" + e.getMessage(), e);
            }
        }
        try {
            List<Check> result = runVerify(userId, groupId, listPath, calibers);
            own.future().complete(result);
            return result;
        } catch (RuntimeException | Error t) {
            own.future().completeExceptionally(t);
            throw t;
        } finally {
            verifyingGroups.remove(groupId, own);
        }
    }

    private record VerificationRevision(String modelHash, long modelingRevision) {
        String receipt(String rowHash) {
            return rowHash + ":" + modelHash + ":" + modelingRevision;
        }
    }

    private VerificationRevision verificationRevision(String userId, String groupId, Path root) {
        long revision = groups.getGroup(userId, groupId).getModelingRevision();
        return new VerificationRevision(MdlQuestionStore.semanticModelHash(root), revision);
    }

    private List<Check> runVerify(
            String userId, String groupId, String listPath, List<String> calibers) {
        record Case(
                String caliber, String hash, String question, String segment, List<String> args) {}
        record Input(VerificationRevision revision, List<Case> cases) {}
        Input input =
                workspace.withWorkspaceLock(
                        groupId,
                        () -> {
                            Path root = workspace.workspaceRoot(groupId);
                            VerificationRevision revision =
                                    verificationRevision(userId, groupId, root);
                            CaliberList list = requireList(root, listPath);
                            CaliberReviews.ListReview review =
                                    CaliberReviews.read(root).get(listPath);
                            List<Case> out = new ArrayList<>();
                            for (CaliberList.Caliber c : list.calibers()) {
                                String status = CaliberReviews.rowStatus(review, c);
                                boolean wanted =
                                        calibers == null || calibers.isEmpty()
                                                ? !CaliberReviews.PASSED.equals(status)
                                                        && !CaliberReviews.REVIEW_PENDING.equals(
                                                                status)
                                                : calibers.contains(c.name());
                                if (!wanted) continue;
                                if (CaliberReviews.REVIEW_PENDING.equals(status))
                                    throw new DatasetException(
                                            "口径「" + c.name() + "」尚未核查，先核查再验证", 409);
                                out.add(
                                        new Case(
                                                c.name(),
                                                CaliberSources.hash(c),
                                                question(list, c),
                                                CaliberCompiler.segment(
                                                        list,
                                                        c,
                                                        CaliberCompiler.modelColumns(
                                                                root, list.model())),
                                                query(list, c)));
                            }
                            return new Input(revision, out);
                        });
        List<Case> cases = input.cases();
        if (cases.isEmpty()) return List.of();
        List<MdlPublishService.DraftPlan> plans =
                publisher.planDraftCubeQueries(
                        groupId,
                        cases.stream().map(Case::args).toList(),
                        input.revision().modelHash());
        List<Check> checks = new ArrayList<>();
        Map<String, String> ran = new TreeMap<>();
        for (int i = 0; i < cases.size(); i++) {
            Case c = cases.get(i);
            MdlPublishService.DraftPlan plan = plans.get(i);
            checks.add(
                    new Check(
                            c.caliber(),
                            c.question(),
                            plan.sql(),
                            c.segment(),
                            plan.expanded(),
                            plan.error()));
            if (plan.error() == null) ran.put(c.caliber(), input.revision().receipt(c.hash()));
        }
        workspace.withWorkspaceLock(
                groupId,
                () -> {
                    Path root = workspace.workspaceRoot(groupId);
                    if (!input.revision().equals(verificationRevision(userId, groupId, root))) {
                        throw new DatasetException("验证期间口径草稿已更新，请重新展开验证问题", 409);
                    }
                    Map<String, CaliberReviews.ListReview> all = CaliberReviews.read(root);
                    CaliberReviews.ListReview old =
                            all.getOrDefault(listPath, CaliberReviews.ListReview.empty());
                    all.put(
                            listPath,
                            new CaliberReviews.ListReview(
                                    old.scenarioHash(),
                                    old.scenarioReviewedBy(),
                                    old.scenarioReviewedAt(),
                                    old.rows(),
                                    ran));
                    CaliberReviews.write(root, all);
                    return null;
                });
        return checks;
    }

    /**
     * Records a person's verdict ({@code EXPECTED} or {@code PROBLEM}) for cases of the latest
     * run whose caliber has not changed since; anything else is refused.
     */
    public Table verdict(
            String userId, String groupId, String listPath, Map<String, String> verdicts) {
        groups.getGroup(userId, groupId);
        if (DetailDeclaration.isPath(listPath))
            return verdictDetail(userId, groupId, listPath, verdicts);
        workspace.withWorkspaceLock(
                groupId,
                () -> {
                    Path root = workspace.workspaceRoot(groupId);
                    VerificationRevision revision = verificationRevision(userId, groupId, root);
                    CaliberList list = requireList(root, listPath);
                    Map<String, CaliberReviews.ListReview> all = CaliberReviews.read(root);
                    CaliberReviews.ListReview old = all.get(listPath);
                    if (old == null) throw new DatasetException("请先运行问题验证", 409);
                    String at = java.time.Instant.now().toString();
                    Map<String, CaliberReviews.RowReview> rows = new TreeMap<>(old.rows());
                    for (Map.Entry<String, String> v :
                            (verdicts == null ? Map.<String, String>of() : verdicts).entrySet()) {
                        CaliberList.Caliber c = requireCaliber(list, v.getKey());
                        String hash = CaliberSources.hash(c);
                        if (!revision.receipt(hash).equals(old.lastRun().get(c.name())))
                            throw new DatasetException(
                                    "口径「" + c.name() + "」的验证结果已过期或未生成，请重新展开验证问题", 409);
                        CaliberReviews.RowReview r =
                                rows.getOrDefault(c.name(), CaliberReviews.RowReview.empty());
                        boolean expected = "EXPECTED".equals(v.getValue());
                        if (!expected && !"PROBLEM".equals(v.getValue()))
                            throw new DatasetException("判定只能是 EXPECTED 或 PROBLEM", 400);
                        rows.put(
                                c.name(),
                                new CaliberReviews.RowReview(
                                        r.reviewedHash(),
                                        r.reviewedBy(),
                                        r.reviewedAt(),
                                        expected ? hash : null,
                                        expected ? userId : null,
                                        expected ? at : null,
                                        expected ? null : hash));
                    }
                    all.put(
                            listPath,
                            new CaliberReviews.ListReview(
                                    old.scenarioHash(),
                                    old.scenarioReviewedBy(),
                                    old.scenarioReviewedAt(),
                                    rows,
                                    old.lastRun()));
                    CaliberReviews.write(root, all);
                    return null;
                });
        return tableOf(userId, groupId, listPath);
    }

    /**
     * spec153 P1.5: a person edits one existing caliber from the review page. The whole list is
     * compiled before anything is written; the row is recorded as a manual edit (later document
     * drafts keep it and report a conflict instead), and its review and verification lapse because
     * its content hash changes. Conflicting rows are refused: the person chooses a version first.
     */
    public Table edit(String userId, String groupId, String listPath, String name, RowEdit edit) {
        groups.getGroup(userId, groupId);
        if (DetailDeclaration.isPath(listPath))
            throw new DatasetException("明细声明不能在这里逐项编辑，请让助手按文档或你的说明修改", 400);
        if (edit == null) throw new DatasetException("缺少修改内容", 400);
        workspace.withWorkspaceLock(
                groupId,
                () -> {
                    // Re-check after waiting for the lock: access may have been revoked meanwhile.
                    groups.getGroup(userId, groupId);
                    Path root = workspace.workspaceRoot(groupId);
                    CaliberList list = requireList(root, listPath);
                    requireCaliber(list, name);
                    if (conflicted(root, listPath).contains(name))
                        throw new DatasetException("口径「" + name + "」有待处理的冲突，先选择保留哪个版本再修改", 409);
                    String before = CaliberCompiler.lists(root).get(listPath);
                    String after = edited(before, name, edit);
                    CaliberCompiler.Compiled compiled =
                            CaliberCompiler.compile(root, listPath, after);
                    if (!compiled.ok())
                        throw new DatasetException(
                                "未保存：" + String.join("；", compiled.errors()), 400);
                    String refused =
                            CaliberSources.apply(
                                    root,
                                    listPath,
                                    before,
                                    after,
                                    CaliberSources.EDIT,
                                    userId,
                                    BusinessDocumentService.documentsFor(root, list.model()));
                    if (refused != null) throw new DatasetException(refused, 409);
                    try {
                        Files.writeString(root.resolve(listPath), after, StandardCharsets.UTF_8);
                    } catch (IOException e) {
                        throw new DatasetException("保存口径清单失败：" + e.getMessage(), e);
                    }
                    CaliberCompiler.sync(root);
                    DraftChangeLog.record(root, listPath, ModelingTurnPurpose.EDIT, userId);
                    return null;
                });
        groups.markMdlDirty(userId, groupId);
        return tableOf(userId, groupId, listPath);
    }

    /**
     * A person settles a conflict on the caliber page: {@code keep} is {@code document} (the
     * document's version replaces the caliber, or removes it when the document dropped it) or
     * {@code current} (the person's version stays). The document's version is compiled and
     * checked like any other change; its review and verification lapse with its new content.
     */
    public Table resolveConflict(
            String userId, String groupId, String listPath, String caliber, String keep) {
        groups.getGroup(userId, groupId);
        boolean document = "document".equals(keep);
        if (!document && !"current".equals(keep))
            throw new DatasetException("请选择保留文档版本（document）或当前版本（current）", 400);
        workspace.withWorkspaceLock(
                groupId,
                () -> {
                    // Re-check after waiting for the lock: access may have been revoked meanwhile.
                    groups.getGroup(userId, groupId);
                    Path root = workspace.workspaceRoot(groupId);
                    CaliberList list = requireList(root, listPath);
                    CaliberSources.Conflict conflict =
                            CaliberSources.read(root).conflicts().stream()
                                    .filter(
                                            c ->
                                                    c.list().equals(listPath)
                                                            && c.caliber().equals(caliber))
                                    .findFirst()
                                    .orElseThrow(
                                            () ->
                                                    new DatasetException(
                                                            "口径「" + caliber + "」没有待处理的冲突", 404));
                    if (!document) {
                        CaliberSources.settle(root, listPath, caliber, false, null, null, userId);
                        DraftChangeLog.record(root, listPath, ModelingTurnPurpose.EDIT, userId);
                        return null;
                    }
                    String before = CaliberCompiler.lists(root).get(listPath);
                    String after = withDocumentVersion(before, caliber, conflict.proposed());
                    CaliberCompiler.Compiled compiled =
                            CaliberCompiler.compile(root, listPath, after);
                    if (!compiled.ok())
                        throw new DatasetException(
                                "文档版本不能直接采用：" + String.join("；", compiled.errors()), 400);
                    List<String> problems =
                            rowProblems(compiled.list(), DimensionDictionary.read(root, listPath));
                    if (!problems.isEmpty())
                        throw new DatasetException("文档版本不能直接采用：" + String.join("；", problems), 400);
                    String orphaned = orphanedMains(root, listPath, compiled.list());
                    if (orphaned != null) throw new DatasetException("文档版本不能直接采用：" + orphaned, 400);
                    try {
                        Files.writeString(root.resolve(listPath), after, StandardCharsets.UTF_8);
                    } catch (IOException e) {
                        throw new DatasetException("保存口径清单失败：" + e.getMessage(), e);
                    }
                    String hash =
                            compiled.list().calibers().stream()
                                    .filter(c -> c.name().equals(caliber))
                                    .findFirst()
                                    .map(CaliberSources::hash)
                                    .orElse(null);
                    CaliberSources.settle(
                            root, listPath, caliber, true, hash, conflict.document(), userId);
                    CaliberCompiler.sync(root);
                    DraftChangeLog.record(root, listPath, ModelingTurnPurpose.EDIT, userId);
                    return null;
                });
        if (document) groups.markMdlDirty(userId, groupId);
        return tableOf(userId, groupId, listPath);
    }

    /** The list YAML with one caliber replaced by a document's version, or removed (null). */
    static String withDocumentVersion(String yaml, String name, Map<String, Object> proposed) {
        com.fasterxml.jackson.databind.node.ObjectNode root;
        try {
            root = (com.fasterxml.jackson.databind.node.ObjectNode) EDIT_YAML.readTree(yaml);
        } catch (IOException | ClassCastException e) {
            throw new DatasetException("读取口径清单失败：" + e.getMessage(), 409);
        }
        com.fasterxml.jackson.databind.node.ArrayNode rows = root.withArray("calibers");
        int at = -1;
        for (int i = 0; i < rows.size(); i++)
            if (name.equals(rows.get(i).path("name").asText(null))) at = i;
        if (proposed == null) {
            if (at >= 0) rows.remove(at);
        } else {
            com.fasterxml.jackson.databind.JsonNode row =
                    EDIT_YAML.valueToTree(CaliberSources.yamlRow(proposed));
            if (at >= 0) rows.set(at, row);
            else rows.add(row);
        }
        try {
            return EDIT_YAML.writeValueAsString(root);
        } catch (IOException e) {
            throw new DatasetException("生成口径清单失败：" + e.getMessage(), e);
        }
    }

    /** The list YAML with one caliber's editable fields replaced; other content is kept. */
    static String edited(String yaml, String name, RowEdit edit) {
        com.fasterxml.jackson.databind.node.ObjectNode root;
        try {
            root = (com.fasterxml.jackson.databind.node.ObjectNode) EDIT_YAML.readTree(yaml);
        } catch (IOException | ClassCastException e) {
            throw new DatasetException("读取口径清单失败：" + e.getMessage(), 409);
        }
        com.fasterxml.jackson.databind.node.ObjectNode row = null;
        for (com.fasterxml.jackson.databind.JsonNode node : root.path("calibers"))
            if (node.isObject() && name.equals(node.path("name").asText(null)))
                row = (com.fasterxml.jackson.databind.node.ObjectNode) node;
        if (row == null && CaliberList.WHOLE_TABLE.equals(name))
            throw new DatasetException("本表不分口径，没有可编辑的口径条件；要改指标或范围请改表说明", 409);
        if (row == null) throw new DatasetException("口径不存在：" + name, 404);
        applyRow(row, edit);
        try {
            return EDIT_YAML.writeValueAsString(root);
        } catch (IOException e) {
            throw new DatasetException("生成口径清单失败：" + e.getMessage(), e);
        }
    }

    /** Writes a person's fields into one caliber node; blank texts are removed. */
    private static void applyRow(com.fasterxml.jackson.databind.node.ObjectNode row, RowEdit edit) {
        if (edit == null) throw new DatasetException("缺少口径内容", 400);
        Map<String, List<String>> where = new LinkedHashMap<>();
        if (edit.where() != null)
            for (Map.Entry<String, List<String>> e : edit.where().entrySet()) {
                String column = e.getKey() == null ? "" : e.getKey().strip();
                List<String> values = texts(e.getValue(), "取值");
                if (column.isEmpty() || values.isEmpty())
                    throw new DatasetException("每个条件都要选择列并至少填一个取值", 400);
                if (values.size() > MAX_EDIT_VALUES)
                    throw new DatasetException("每个条件最多 " + MAX_EDIT_VALUES + " 个取值", 400);
                where.put(column, values);
            }
        if (where.isEmpty()) throw new DatasetException("口径至少要有一个取数条件", 400);
        com.fasterxml.jackson.databind.node.ObjectNode conditions = row.objectNode();
        for (Map.Entry<String, List<String>> e : where.entrySet()) {
            if (e.getValue().size() == 1) {
                conditions.put(e.getKey(), e.getValue().get(0));
            } else {
                com.fasterxml.jackson.databind.node.ArrayNode array = conditions.arrayNode();
                e.getValue().forEach(array::add);
                conditions.set(e.getKey(), array);
            }
        }
        row.set("where", conditions);
        List<String> synonyms = texts(edit.synonyms(), "说法");
        if (synonyms.isEmpty()) {
            row.remove("synonyms");
        } else {
            com.fasterxml.jackson.databind.node.ArrayNode array = row.arrayNode();
            synonyms.forEach(array::add);
            row.set("synonyms", array);
        }
        text(row, "group", edit.group());
        text(row, "unit", edit.unit());
        text(row, "note", edit.note());
        text(row, "pending", edit.pending());
        if (edit.combine()) row.put("combine", "sum");
        else row.remove("combine");
        String measure = edit.measure() == null ? "" : edit.measure().strip();
        com.fasterxml.jackson.databind.JsonNode value = row.get("value");
        if (!measure.isEmpty()) {
            com.fasterxml.jackson.databind.node.ObjectNode v =
                    value instanceof com.fasterxml.jackson.databind.node.ObjectNode o
                            ? o
                            : row.putObject("value");
            v.put("measure", measure);
        } else if (value != null && value.size() == 1 && value.has("measure")) {
            // Only the page set this value; clearing the column returns to the default measure.
            row.remove("value");
        }
    }

    /** The model's column names in file order; empty when the model is unknown. */
    static Set<String> modelColumnNames(Path root, String model) {
        CaliberCompiler.ModelColumns columns = CaliberCompiler.modelColumns(root, model);
        return columns == null ? Set.of() : new LinkedHashSet<>(columns.types().keySet());
    }

    /**
     * spec163 A4: one change from the caliber page — create ({@code original} null), update or
     * rename ({@code original} the current name), or delete.
     */
    public record RowChange(String original, String name, RowEdit row, boolean delete) {}

    static final int MAX_ROW_CHANGES = 200;
    static final int MAX_NAME_LENGTH = 60;

    /**
     * The list YAML with its lookup replaced, or removed when {@code lookup} is null. Null defaults
     * keep the saved ones: they are set on the dimensions page.
     */
    static String withLookup(String yaml, CaliberList.Lookup lookup) {
        try {
            var root = (com.fasterxml.jackson.databind.node.ObjectNode) EDIT_YAML.readTree(yaml);
            var kept = root.path("lookup").get("defaults");
            root.remove("lookup");
            if (lookup != null) {
                Map<String, Object> out = new LinkedHashMap<>();
                if (lookup.totals() != null) out.put("totals", lookup.totals());
                if (lookup.defaults() == null && kept != null) out.put("defaults", kept);
                if (lookup.defaults() != null && !lookup.defaults().isEmpty())
                    out.put("defaults", lookup.defaults());
                if (lookup.words() != null && !lookup.words().isEmpty())
                    out.put("words", lookup.words());
                if (lookup.read() != null) out.put("read", lookup.read());
                root.set("lookup", EDIT_YAML.valueToTree(out));
            }
            return EDIT_YAML.writeValueAsString(root);
        } catch (IOException | ClassCastException e) {
            throw new DatasetException("读取口径清单失败：" + e.getMessage(), 409);
        }
    }

    /**
     * spec165: a person switches a table to answering by the user's own words, changes its
     * confirmed wordings, or (with a null lookup) switches it back to its calibers. A draft until
     * the knowledge base is published.
     */
    public Table saveLookup(
            String userId, String groupId, String listPath, CaliberList.Lookup lookup) {
        groups.getGroup(userId, groupId);
        workspace.withWorkspaceLock(
                groupId,
                () -> {
                    // Re-check after waiting for the lock: access may have been revoked meanwhile.
                    groups.getGroup(userId, groupId);
                    Path root = workspace.workspaceRoot(groupId);
                    requireList(root, listPath);
                    String after = withLookup(CaliberCompiler.lists(root).get(listPath), lookup);
                    CaliberCompiler.Compiled compiled =
                            CaliberCompiler.compile(root, listPath, after);
                    if (!compiled.ok())
                        throw new DatasetException(
                                "未保存：" + String.join("；", compiled.errors()), 400);
                    try {
                        Files.writeString(root.resolve(listPath), after, StandardCharsets.UTF_8);
                    } catch (IOException e) {
                        throw new DatasetException("保存口径清单失败：" + e.getMessage(), e);
                    }
                    stampReviewed(root, listPath, compiled.list(), Set.of(), true, userId);
                    // spec180: turning it off is the person's decision about a mixed table.
                    TableMix.keep(root, compiled.list().model(), lookup == null);
                    CaliberCompiler.sync(root);
                    DraftChangeLog.record(root, listPath, ModelingTurnPurpose.EDIT, userId);
                    return null;
                });
        groups.markMdlDirty(userId, groupId);
        return tableOf(userId, groupId, listPath);
    }

    /** The list YAML with the page's changes applied; other content is kept. */
    static String changed(String yaml, List<RowChange> changes, String unrestricted) {
        com.fasterxml.jackson.databind.node.ObjectNode root;
        try {
            root = (com.fasterxml.jackson.databind.node.ObjectNode) EDIT_YAML.readTree(yaml);
        } catch (IOException | ClassCastException e) {
            throw new DatasetException("读取口径清单失败：" + e.getMessage(), 409);
        }
        com.fasterxml.jackson.databind.node.ArrayNode rows =
                root.path("calibers") instanceof com.fasterxml.jackson.databind.node.ArrayNode a
                        ? a
                        : root.arrayNode();
        boolean usesUnrestricted = false;
        for (RowChange change : changes) {
            if (change == null) throw new DatasetException("缺少口径内容", 400);
            int at = indexOf(rows, change.original());
            if (change.delete()) {
                if (at < 0) throw new DatasetException("口径不存在：" + change.original(), 404);
                rows.remove(at);
                continue;
            }
            String name = change.name() == null ? "" : change.name().strip();
            if (name.isEmpty()) throw new DatasetException("口径名称不能为空", 400);
            if (name.length() > MAX_NAME_LENGTH)
                throw new DatasetException("口径名称最多 " + MAX_NAME_LENGTH + " 个字", 400);
            if (CaliberList.WHOLE_TABLE.equals(name))
                throw new DatasetException("「" + name + "」是平台保留名称，请换一个口径名", 400);
            if (change.original() != null && at < 0)
                throw new DatasetException("口径不存在：" + change.original(), 404);
            int same = indexOf(rows, name);
            if (same >= 0 && same != at) throw new DatasetException("已有同名口径「" + name + "」", 409);
            com.fasterxml.jackson.databind.node.ObjectNode row;
            if (at >= 0) {
                row = (com.fasterxml.jackson.databind.node.ObjectNode) rows.get(at);
            } else {
                row = rows.addObject();
            }
            row.put("name", name);
            applyRow(row, change.row());
            for (List<String> values : change.row().where().values())
                if (values.contains(unrestricted)) usesUnrestricted = true;
        }
        if (rows.isEmpty()) root.remove("calibers");
        else root.set("calibers", rows);
        // "不限" in a condition only means "no condition" when the list declares it.
        if (usesUnrestricted && !root.has("conventions")) {
            com.fasterxml.jackson.databind.node.ObjectNode conventions = root.objectNode();
            conventions.put("unrestricted", unrestricted);
            root.set("conventions", conventions);
        }
        try {
            return EDIT_YAML.writeValueAsString(root);
        } catch (IOException e) {
            throw new DatasetException("生成口径清单失败：" + e.getMessage(), e);
        }
    }

    private static int indexOf(com.fasterxml.jackson.databind.node.ArrayNode rows, String name) {
        if (name == null) return -1;
        for (int i = 0; i < rows.size(); i++)
            if (name.equals(rows.get(i).path("name").asText(null))) return i;
        return -1;
    }

    /**
     * spec163 A4: what makes a page-configured list ambiguous for questions — a caliber name or
     * synonym used twice, two calibers with the same conditions, or clashes with value aliases.
     */
    static List<String> rowProblems(CaliberList list, DimensionDictionary dict) {
        List<String> problems = new ArrayList<>();
        if (list.wholeTable()) return problems;
        Map<String, String> words = new LinkedHashMap<>();
        for (CaliberList.Caliber c : list.calibers()) {
            List<String> own = new ArrayList<>();
            own.add(c.name());
            own.addAll(c.synonyms());
            for (String w : new LinkedHashSet<>(own)) {
                String key = DimensionDictionary.normalize(w);
                String other = words.putIfAbsent(key, c.name());
                if (other != null && !other.equals(c.name()))
                    problems.add("说法「" + w + "」同时指口径「" + other + "」和「" + c.name() + "」");
            }
        }
        problems.addAll(list.twinProblems());
        problems.addAll(DimensionProbe.crossCheck(list, dict));
        return problems;
    }

    /**
     * spec163 A4: a person creates, changes, renames, deletes or batch-creates calibers on the
     * caliber page. The whole list is compiled and checked before anything is written; rows the
     * person saved count as reviewed by them and still need verification.
     */
    public Table saveRows(String userId, String groupId, String listPath, List<RowChange> changes) {
        groups.getGroup(userId, groupId);
        if (DetailDeclaration.isPath(listPath)) throw new DatasetException("明细声明没有口径，请在文档中修改", 400);
        if (changes == null || changes.isEmpty()) throw new DatasetException("没有要保存的口径", 400);
        if (changes.size() > MAX_ROW_CHANGES)
            throw new DatasetException("一次最多保存 " + MAX_ROW_CHANGES + " 个口径", 400);
        workspace.withWorkspaceLock(
                groupId,
                () -> {
                    // Re-check after waiting for the lock: access may have been revoked meanwhile.
                    groups.getGroup(userId, groupId);
                    Path root = workspace.workspaceRoot(groupId);
                    CaliberList list = requireList(root, listPath);
                    Set<String> conflicted = conflicted(root, listPath);
                    for (RowChange change : changes)
                        if (change != null
                                && change.original() != null
                                && conflicted.contains(change.original()))
                            throw new DatasetException(
                                    "口径「" + change.original() + "」有待处理的冲突，先选择保留哪个版本再修改", 409);
                    String before = CaliberCompiler.lists(root).get(listPath);
                    String after = changed(before, changes, list.unrestricted());
                    CaliberCompiler.Compiled compiled =
                            CaliberCompiler.compile(root, listPath, after);
                    if (!compiled.ok())
                        throw new DatasetException(
                                "未保存：" + String.join("；", compiled.errors()), 400);
                    List<String> problems =
                            rowProblems(compiled.list(), DimensionDictionary.read(root, listPath));
                    if (!problems.isEmpty())
                        throw new DatasetException("未保存：" + String.join("；", problems), 400);
                    String orphaned = orphanedMains(root, listPath, compiled.list());
                    if (orphaned != null) throw new DatasetException("未保存：" + orphaned, 400);
                    String refused =
                            CaliberSources.apply(
                                    root,
                                    listPath,
                                    before,
                                    after,
                                    CaliberSources.EDIT,
                                    userId,
                                    BusinessDocumentService.documentsFor(root, list.model()));
                    if (refused != null) throw new DatasetException(refused, 409);
                    try {
                        Files.writeString(root.resolve(listPath), after, StandardCharsets.UTF_8);
                    } catch (IOException e) {
                        throw new DatasetException("保存口径清单失败：" + e.getMessage(), e);
                    }
                    Set<String> saved = new LinkedHashSet<>();
                    for (RowChange change : changes)
                        if (change != null && !change.delete()) saved.add(change.name().strip());
                    stampReviewed(root, listPath, compiled.list(), saved, false, userId);
                    CaliberCompiler.sync(root);
                    DraftChangeLog.record(root, listPath, ModelingTurnPurpose.EDIT, userId);
                    return null;
                });
        groups.markMdlDirty(userId, groupId);
        return tableOf(userId, groupId, listPath);
    }

    /**
     * Refuses a save that removes or renames a caliber deduction items hang under: the assessment
     * results could no longer be generated. Returns the message, or null when nothing breaks.
     */
    static String orphanedMains(Path root, String listPath, CaliberList after) {
        Map<String, CaliberList> lists = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : CaliberCompiler.lists(root).entrySet()) {
            CaliberCompiler.Compiled c = CaliberCompiler.compile(root, e.getKey(), e.getValue());
            if (c.ok()) lists.put(e.getKey(), c.list());
        }
        Map<String, List<String>> before = missingMains(lists);
        lists.put(listPath, after);
        Map<String, List<String>> now = missingMains(lists);
        List<String> broken = new ArrayList<>();
        now.forEach(
                (main, deductions) -> {
                    if (!before.containsKey(main))
                        broken.add(
                                "口径「"
                                        + main
                                        + "」是考核主指标，扣分项「"
                                        + String.join("、", deductions)
                                        + "」挂在它下面，删除、改名或去掉考核设置会让考核结果无法生成");
                });
        if (broken.isEmpty()) return null;
        return String.join("；", broken) + "。如果只是近期没有数据，请到“维度”里勾选该取值的“保留”";
    }

    /** Main names deduction items point at that no assessed caliber or offline item carries. */
    private static Map<String, List<String>> missingMains(Map<String, CaliberList> lists) {
        Set<String> assessed = new HashSet<>();
        Map<String, List<String>> wanted = new LinkedHashMap<>();
        for (CaliberList list : lists.values()) {
            for (CaliberList.Caliber c : list.calibers()) {
                if (c.assess() == null) continue;
                assessed.add(c.name());
                if (c.assess().main() != null)
                    wanted.computeIfAbsent(c.assess().main(), k -> new ArrayList<>()).add(c.name());
            }
            for (CaliberList.Offline o : list.offline()) {
                assessed.add(o.name());
                if (o.main() != null)
                    wanted.computeIfAbsent(o.main(), k -> new ArrayList<>()).add(o.name());
            }
        }
        wanted.keySet().removeAll(assessed);
        return wanted;
    }

    /**
     * Records the rows (and optionally the table description) a person just saved on the page as
     * reviewed by them; a verification stays only when the row is unchanged. Reviews of rows that
     * no longer exist are dropped.
     */
    static void stampReviewed(
            Path root,
            String listPath,
            CaliberList list,
            Set<String> rows,
            boolean scenario,
            String userId) {
        Map<String, CaliberReviews.ListReview> all = CaliberReviews.read(root);
        CaliberReviews.ListReview old =
                all.getOrDefault(listPath, CaliberReviews.ListReview.empty());
        String at = java.time.Instant.now().toString();
        Map<String, CaliberReviews.RowReview> next = new TreeMap<>();
        for (CaliberList.Caliber c : list.calibers()) {
            CaliberReviews.RowReview r = old.rows().get(c.name());
            String hash = CaliberSources.hash(c);
            if (rows.contains(c.name())) {
                boolean same = r != null && hash.equals(r.verifiedHash());
                next.put(
                        c.name(),
                        new CaliberReviews.RowReview(
                                hash,
                                userId,
                                at,
                                same ? r.verifiedHash() : null,
                                same ? r.verifiedBy() : null,
                                same ? r.verifiedAt() : null,
                                r != null && hash.equals(r.problemHash())
                                        ? r.problemHash()
                                        : null));
            } else if (r != null) next.put(c.name(), r);
        }
        all.put(
                listPath,
                new CaliberReviews.ListReview(
                        scenario ? CaliberReviews.scenarioHash(list) : old.scenarioHash(),
                        scenario ? userId : old.scenarioReviewedBy(),
                        scenario ? at : old.scenarioReviewedAt(),
                        next,
                        old.lastRun()));
        CaliberReviews.write(root, all);
    }

    private static void text(
            com.fasterxml.jackson.databind.node.ObjectNode row, String field, String value) {
        String v = value == null ? "" : value.strip();
        if (v.length() > MAX_EDIT_TEXT)
            throw new DatasetException(field + " 不能超过 " + MAX_EDIT_TEXT + " 字", 400);
        if (v.isEmpty()) row.remove(field);
        else row.put(field, v);
    }

    private static List<String> texts(List<String> values, String what) {
        Set<String> out = new LinkedHashSet<>();
        for (String value : values == null ? List.<String>of() : values) {
            String v = value == null ? "" : value.strip();
            if (v.isEmpty()) continue;
            if (v.length() > 200) throw new DatasetException(what + "不能超过 200 字：" + v, 400);
            out.add(v);
        }
        return List.copyOf(out);
    }

    // ------------------------------------------------------------------ spec160 detail
    // declarations

    private static String requireDetail(Path root, String path) {
        String yaml = DetailDeclaration.declarations(root).get(path);
        if (yaml == null) throw new DatasetException("明细声明不存在：" + path, 404);
        DetailDeclaration.Compiled compiled = DetailDeclaration.compile(root, path, yaml);
        if (!compiled.ok())
            throw new DatasetException("明细声明有问题，先修正：" + String.join("；", compiled.errors()), 409);
        return yaml;
    }

    private static CaliberReviews.ListReview detailReview(
            CaliberReviews.ListReview old,
            CaliberReviews.RowReview row,
            Map<String, String> lastRun) {
        Map<String, CaliberReviews.RowReview> rows = new TreeMap<>();
        if (row != null) rows.put(DetailDeclaration.ITEM, row);
        return new CaliberReviews.ListReview(
                old == null ? null : old.scenarioHash(),
                old == null ? null : old.scenarioReviewedBy(),
                old == null ? null : old.scenarioReviewedAt(),
                rows,
                lastRun == null ? new TreeMap<>() : new TreeMap<>(lastRun));
    }

    /** A person confirms the declaration as shown; the conclusion binds to its content. */
    private Table reviewDetail(String userId, String groupId, String path) {
        workspace.withWorkspaceLock(
                groupId,
                () -> {
                    groups.getGroup(userId, groupId);
                    Path root = workspace.workspaceRoot(groupId);
                    String hash = DetailDeclaration.hash(requireDetail(root, path));
                    Map<String, CaliberReviews.ListReview> all = CaliberReviews.read(root);
                    CaliberReviews.ListReview old = all.get(path);
                    CaliberReviews.RowReview r =
                            old == null ? null : old.rows().get(DetailDeclaration.ITEM);
                    if (r == null) r = CaliberReviews.RowReview.empty();
                    all.put(
                            path,
                            detailReview(
                                    old,
                                    new CaliberReviews.RowReview(
                                            hash,
                                            userId,
                                            java.time.Instant.now().toString(),
                                            r.verifiedHash(),
                                            r.verifiedBy(),
                                            r.verifiedAt(),
                                            r.problemHash()),
                                    old == null ? null : old.lastRun()));
                    CaliberReviews.write(root, all);
                    return null;
                });
        return tableOf(userId, groupId, path);
    }

    /**
     * Plans one sample question over the entry on the draft (official dry-plan, then EXPLAIN);
     * nothing is executed. The person judges the expanded SQL.
     */
    private List<Check> verifyDetail(String userId, String groupId, String path) {
        record Case(String hash, String question, String sql, String statement) {}
        Case c =
                workspace.withWorkspaceLock(
                        groupId,
                        () -> {
                            Path root = workspace.workspaceRoot(groupId);
                            String yaml = requireDetail(root, path);
                            String status =
                                    DetailDeclaration.status(
                                            CaliberReviews.read(root).get(path), yaml);
                            if (CaliberReviews.REVIEW_PENDING.equals(status))
                                throw new DatasetException("明细声明尚未核查，先核查再验证", 409);
                            DetailDeclaration d = DetailDeclaration.parse(path, yaml).declaration();
                            java.time.LocalDate today = java.time.LocalDate.now();
                            return new Case(
                                    DetailDeclaration.hash(yaml),
                                    DetailDeclaration.sampleQuestion(d, today),
                                    DetailDeclaration.sampleSql(d, today),
                                    DetailDeclaration.statement(d));
                        });
        MdlPublishService.DraftPlan plan = publisher.planDraft(groupId, List.of(c.sql())).get(0);
        workspace.withWorkspaceLock(
                groupId,
                () -> {
                    groups.getGroup(userId, groupId);
                    Path root = workspace.workspaceRoot(groupId);
                    Map<String, CaliberReviews.ListReview> all = CaliberReviews.read(root);
                    CaliberReviews.ListReview old = all.get(path);
                    all.put(
                            path,
                            detailReview(
                                    old,
                                    old == null ? null : old.rows().get(DetailDeclaration.ITEM),
                                    plan.error() == null
                                            ? Map.of(DetailDeclaration.ITEM, c.hash())
                                            : Map.of()));
                    CaliberReviews.write(root, all);
                    return null;
                });
        return List.of(
                new Check(
                        DetailDeclaration.ITEM,
                        c.question(),
                        plan.sql(),
                        c.statement(),
                        plan.expanded(),
                        plan.error()));
    }

    private Table verdictDetail(
            String userId, String groupId, String path, Map<String, String> verdicts) {
        String verdict = verdicts == null ? null : verdicts.get(DetailDeclaration.ITEM);
        if (verdict == null) throw new DatasetException("缺少明细声明的验证判定", 400);
        boolean expected = "EXPECTED".equals(verdict);
        if (!expected && !"PROBLEM".equals(verdict))
            throw new DatasetException("判定只能是 EXPECTED 或 PROBLEM", 400);
        workspace.withWorkspaceLock(
                groupId,
                () -> {
                    groups.getGroup(userId, groupId);
                    Path root = workspace.workspaceRoot(groupId);
                    String hash = DetailDeclaration.hash(requireDetail(root, path));
                    Map<String, CaliberReviews.ListReview> all = CaliberReviews.read(root);
                    CaliberReviews.ListReview old = all.get(path);
                    if (old == null || !hash.equals(old.lastRun().get(DetailDeclaration.ITEM)))
                        throw new DatasetException("明细声明没有本次可判定的验证结果，或验证后已被修改，请重新验证", 409);
                    CaliberReviews.RowReview r = old.rows().get(DetailDeclaration.ITEM);
                    if (r == null) r = CaliberReviews.RowReview.empty();
                    String at = java.time.Instant.now().toString();
                    all.put(
                            path,
                            detailReview(
                                    old,
                                    new CaliberReviews.RowReview(
                                            r.reviewedHash(),
                                            r.reviewedBy(),
                                            r.reviewedAt(),
                                            expected ? hash : null,
                                            expected ? userId : null,
                                            expected ? at : null,
                                            expected ? null : hash),
                                    old.lastRun()));
                    CaliberReviews.write(root, all);
                    return null;
                });
        return tableOf(userId, groupId, path);
    }

    private Table tableOf(String userId, String groupId, String listPath) {
        return overview(userId, groupId).stream()
                .filter(t -> listPath.equals(t.listPath()))
                .findFirst()
                .orElseThrow(() -> new DatasetException("口径清单不存在：" + listPath, 404));
    }

    /** The question shown to the reviewer, in business words. */
    static String question(CaliberList list, CaliberList.Caliber c) {
        CaliberList.Measure m = checkedMeasure(list);
        String label = m.label() == null ? m.column() : m.label();
        String period =
                list.scenario().time() == null
                        ? ""
                        : "month".equals(list.scenario().time().grain()) ? "各月" : "各日";
        String scope =
                list.scenario().scope().stream()
                        .map(d -> CaliberCompiler.label(d) + d.defaultValue())
                        .collect(java.util.stream.Collectors.joining("、"));
        String subject = list.wholeTable() ? "" : c.name();
        String head = subject + period;
        return (head.isEmpty() ? "" : head + "的")
                + label
                + (scope.isEmpty() ? "" : "（" + scope + "）");
    }

    /** The default measure, else the first: what a question naming only the audience reads. */
    private static CaliberList.Measure checkedMeasure(CaliberList list) {
        CaliberList.Measure primary = list.scenario().defaultMeasure();
        return primary != null ? primary : list.scenario().measures().get(0);
    }

    /**
     * The Cube query for a caliber question: one caliber, the default measure, by period, with
     * every scope dimension at its default (spec149 P5), as the gate requires of a real query.
     */
    static List<String> query(CaliberList list, CaliberList.Caliber c) {
        List<String> args = new ArrayList<>();
        args.add("--cube");
        args.add(list.cubeName());
        args.add("--measures");
        args.add(checkedMeasure(list).name());
        for (String filter : CaliberCompiler.defaultFilters(list)) {
            args.add("--filter");
            args.add(filter);
        }
        args.add("--dimensions");
        if (list.lookup() != null) {
            args.add(CaliberCompiler.PERIOD);
            for (String filter : CaliberRows.checkFilters(list, c)) {
                args.add("--filter");
                args.add(filter);
            }
            return args;
        }
        args.add(list.scenario().time() == null ? "caliber" : "caliber," + CaliberCompiler.PERIOD);
        args.add("--filter");
        args.add("caliber:in:" + c.name());
        return args;
    }

    private static CaliberList requireList(Path root, String listPath) {
        if (listPath == null || !listPath.matches("calibers/[a-z0-9_-]{1,64}\\.yml"))
            throw new DatasetException("口径清单路径无效", 400);
        String yaml = CaliberCompiler.lists(root).get(listPath);
        if (yaml == null) throw new DatasetException("口径清单不存在：" + listPath, 404);
        CaliberCompiler.Compiled compiled = CaliberCompiler.compile(root, listPath, yaml);
        if (!compiled.ok())
            throw new DatasetException("口径清单有问题，先修正：" + String.join("；", compiled.errors()), 409);
        return compiled.list();
    }

    private static CaliberList.Caliber requireCaliber(CaliberList list, String name) {
        return list.calibers().stream()
                .filter(c -> c.name().equals(name))
                .findFirst()
                .orElseThrow(() -> new DatasetException("口径不存在：" + name, 404));
    }

    private static Set<String> conflicted(Path root, String listPath) {
        Set<String> out = new LinkedHashSet<>();
        for (CaliberSources.Conflict c : CaliberSources.read(root).conflicts())
            if (c.list().equals(listPath)) out.add(c.caliber());
        return out;
    }

    /** Values written in a caliber (and the fixed scope) that the table is not known to contain. */
    private static List<ValueIssue> valueIssues(
            CaliberList list, CaliberList.Caliber c, ValueEvidence values) {
        if (values == null || values.kind() == null) return List.of();
        Map<String, List<String>> conditions = new LinkedHashMap<>();
        list.scenario().fixedScope().forEach((k, v) -> conditions.put(k, List.of(v)));
        conditions.putAll(c.where());
        List<ValueIssue> out = new ArrayList<>();
        for (Map.Entry<String, List<String>> e : conditions.entrySet()) {
            List<String> known = values.columns().get(e.getKey().toLowerCase(Locale.ROOT));
            if (known == null) continue;
            for (String value : e.getValue()) {
                if (value.equals(list.unrestricted()) || known.contains(value)) continue;
                out.add(new ValueIssue(e.getKey(), value, values.kind()));
            }
        }
        return out;
    }

    /** spec149 P5: scope defaults, totals and listed values the table is not known to contain. */
    private static List<ValueIssue> scopeIssues(CaliberList list, ValueEvidence values) {
        if (values == null || values.kind() == null) return List.of();
        List<ValueIssue> out = new ArrayList<>();
        for (CaliberList.Scope d : list.scenario().scope()) {
            List<String> known = values.columns().get(d.column().toLowerCase(Locale.ROOT));
            if (known == null) continue;
            Set<String> written = new LinkedHashSet<>();
            if (d.total() != null) written.add(d.total());
            if (d.defaultValue() != null) written.add(d.defaultValue());
            written.addAll(d.values());
            for (String value : written)
                if (!known.contains(value))
                    out.add(new ValueIssue(d.column(), value, values.kind()));
        }
        return out;
    }

    // ------------------------------------------------------------------ values

    /** A null kind allows cached candidates to be shown without claiming absence. */
    private record ValueEvidence(Map<String, List<String>> columns, String kind) {}

    /** External entries also store the checked scope and expire as source data can change. */
    record CaliberValues(
            String stamp,
            Map<String, List<String>> columns,
            String kind,
            long checkedAtMs,
            DatasetService.TimeWindow timeWindow,
            // Lower-case column to why it could not be read; null in files written before.
            Map<String, String> failures,
            // spec164: lower-case column to the day (or month) it was sampled on.
            Map<String, String> days) {
        CaliberValues(
                String stamp,
                Map<String, List<String>> columns,
                String kind,
                long checkedAtMs,
                DatasetService.TimeWindow timeWindow) {
            this(stamp, columns, kind, checkedAtMs, timeWindow, null, null);
        }

        CaliberValues(
                String stamp,
                Map<String, List<String>> columns,
                String kind,
                long checkedAtMs,
                DatasetService.TimeWindow timeWindow,
                Map<String, String> failures) {
            this(stamp, columns, kind, checkedAtMs, timeWindow, failures, null);
        }
    }

    /**
     * Caliber scope values are stable, so each referenced column is read once: only columns the
     * cache does not hold yet are queried, never on a timer or a metadata change. With a time
     * column the query is limited to the latest period, so no table is scanned in full.
     */
    private Map<String, ValueEvidence> values(String groupId, Snapshot s) {
        Map<String, ValueEvidence> out = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        if (datasets == null) return out;
        Map<String, DatasetEntity> byId = new LinkedHashMap<>();
        for (DatasetEntity d : datasets.findByGroupId(groupId)) byId.put(d.getId(), d);
        Map<String, CaliberValues> updated = new LinkedHashMap<>();
        for (Map.Entry<String, CaliberCompiler.Compiled> entry : s.compiled().entrySet()) {
            CaliberList list = entry.getValue().list();
            if (list == null) continue;
            // spec163 A3: time, detail and region columns are not profiled.
            Set<String> profiled =
                    DimensionProbe.profiled(
                            list,
                            DimensionDictionary.read(s.root(), entry.getKey()),
                            modelColumnNames(s.root(), list.model()));
            DatasetEntity dataset = byId.get(s.datasetByModel().get(list.model()));
            if (dataset == null) continue;
            CaliberValues cached =
                    updated.containsKey(dataset.getId())
                            ? updated.get(dataset.getId())
                            : s.cachedValues().get(dataset.getId());
            Map<String, List<String>> known =
                    cached != null && cached.columns() != null
                            ? new TreeMap<>(cached.columns())
                            : new TreeMap<>();
            Set<String> missing = new LinkedHashSet<>();
            for (String column : profiled)
                if (!known.containsKey(column.toLowerCase(Locale.ROOT))) missing.add(column);
            CaliberList.Time time = list.scenario().time();
            DatasetService.TimeWindow window =
                    time == null
                            ? null
                            : new DatasetService.TimeWindow(
                                    time.column(), time.grain(), time.format());
            String kind = cached == null ? null : cached.kind();
            if ("datasource".equals(dataset.getOrigin())) {
                if (datasetService == null) {
                    putSampleValues(out, list.model(), dataset);
                    continue;
                }
                // spec164: external tables are sampled only when a person asks, column by column.
                Map<String, List<String>> usable = usableValues(known);
                if (kind != null && !usable.isEmpty()) {
                    out.put(list.model(), new ValueEvidence(usable, kind));
                } else {
                    putSampleValues(out, list.model(), dataset);
                }
                continue;
            }
            if (!missing.isEmpty()) {
                String fetchedKind = "missing";
                Map<String, String> failures = null;
                if (datasetService != null) {
                    DatasetService.DistinctValues fetched =
                            datasetService.readDistinctValues(
                                    dataset, missing, VALUE_LIMIT, window);
                    if (fetched != null) {
                        fetched.columns().forEach(known::put);
                        if (fetched.recent()) fetchedKind = "recent";
                        if (fetched.failures() != null && !fetched.failures().isEmpty())
                            failures = fetched.failures();
                    }
                } else {
                    for (String column : missing)
                        // High-cardinality or unreadable columns are remembered as "not checked".
                        known.put(
                                column.toLowerCase(Locale.ROOT),
                                provisioner.distinctValues(
                                        dataset.getTableName(), column, VALUE_LIMIT));
                }
                kind = mergeKind(kind, fetchedKind);
                updated.put(
                        dataset.getId(),
                        new CaliberValues(
                                valueStamp(dataset),
                                known,
                                kind,
                                System.currentTimeMillis(),
                                window,
                                failures));
            }
            out.put(
                    list.model(),
                    new ValueEvidence(usableValues(known), kind == null ? "missing" : kind));
        }
        if (!updated.isEmpty()) persistValues(groupId, updated);
        return out;
    }

    /** "recent" (latest period only) is the weaker claim and wins over a full-table read. */
    private static String mergeKind(String a, String b) {
        if ("recent".equals(a) || "recent".equals(b)) return "recent";
        return b != null ? b : a;
    }

    private static String valueStamp(DatasetEntity dataset) {
        return dataset.getRowCount() + "@" + dataset.getUpdatedAt();
    }

    private static Map<String, List<String>> usableValues(Map<String, List<String>> known) {
        Map<String, List<String>> usable = new TreeMap<>();
        known.forEach(
                (k, v) -> {
                    if (v != null) usable.put(k, v);
                });
        return usable;
    }

    private static void putSampleValues(
            Map<String, ValueEvidence> out, String model, DatasetEntity dataset) {
        Map<String, List<String>> sampled = sampleValues(dataset);
        if (!sampled.isEmpty()) out.put(model, new ValueEvidence(sampled, "sample"));
    }

    private void persistValues(String groupId, Map<String, CaliberValues> updated) {
        workspace.withWorkspaceLock(
                groupId,
                () -> {
                    Path root = workspace.workspaceRoot(groupId);
                    if (!Files.isDirectory(root)) return null;
                    Map<String, CaliberValues> all = new TreeMap<>(readValues(root));
                    updated.forEach((id, v) -> all.merge(id, v, CaliberService::mergeValues));
                    writeValues(root, all);
                    return null;
                });
    }

    /** Adds newly read columns to a cached entry; columns read before are kept as they were. */
    private static CaliberValues mergeValues(CaliberValues before, CaliberValues added) {
        Map<String, List<String>> columns = new TreeMap<>();
        if (before.columns() != null) columns.putAll(before.columns());
        if (added.columns() != null) added.columns().forEach((k, v) -> columns.putIfAbsent(k, v));
        Map<String, String> failures = new TreeMap<>();
        if (before.failures() != null) failures.putAll(before.failures());
        if (added.failures() != null)
            added.failures()
                    .forEach(
                            (k, v) -> {
                                if (before.columns() == null || !before.columns().containsKey(k))
                                    failures.putIfAbsent(k, v);
                            });
        Map<String, String> days = new TreeMap<>();
        if (before.days() != null) days.putAll(before.days());
        if (added.days() != null) added.days().forEach(days::putIfAbsent);
        return new CaliberValues(
                added.stamp(),
                columns,
                mergeKind(before.kind(), added.kind()),
                added.checkedAtMs(),
                added.timeWindow(),
                failures.isEmpty() ? null : failures,
                days.isEmpty() ? null : days);
    }

    /** External tables: only values seen in the platform's sample, never a new query (ADR0135). */
    private static Map<String, List<String>> sampleValues(DatasetEntity dataset) {
        Map<String, List<String>> out = new TreeMap<>();
        if (dataset.getSampleSummaryJson() == null) return out;
        try {
            DatasetSampling.Summary summary =
                    DatasetSampling.decode(dataset.getSampleSummaryJson());
            if (summary == null || summary.columns() == null) return out;
            for (DatasetSampling.ColumnSample c : summary.columns())
                if (!c.skipped() && c.values() != null && !c.valuesTruncated())
                    out.put(c.name().toLowerCase(Locale.ROOT), c.values());
        } catch (RuntimeException e) {
            // An unreadable sample only disables the check.
        }
        return out;
    }

    private static Set<String> referencedColumns(CaliberList list) {
        Set<String> columns = new LinkedHashSet<>(list.scenario().fixedScope().keySet());
        list.scenario().scope().forEach(d -> columns.add(d.column()));
        for (CaliberList.Caliber c : list.calibers()) columns.addAll(c.where().keySet());
        return columns;
    }

    /**
     * spec163 A3: the profiled values of a model's table recorded in the draft workspace (lower-case
     * column to values; a column over the limit or unread maps to null). Empty when the table was
     * never profiled or only a sample is known.
     */
    /**
     * 2026-12-12: columns read without usable values, with why: a recorded failure, or null when
     * the column had more values than the limit.
     */
    static Map<String, String> unreadColumns(Path draftRoot, String model) {
        String dataset = datasetMapping(draftRoot).get(model);
        CaliberValues values = dataset == null ? null : readValues(draftRoot).get(dataset);
        if (values == null || values.columns() == null || "sample".equals(values.kind()))
            return Map.of();
        Map<String, String> out = new TreeMap<>();
        values.columns()
                .forEach(
                        (k, v) -> {
                            if (v == null)
                                out.put(
                                        k,
                                        values.failures() == null
                                                ? null
                                                : values.failures().get(k));
                        });
        return out;
    }

    static Map<String, List<String>> profile(Path draftRoot, String model) {
        String dataset = datasetMapping(draftRoot).get(model);
        CaliberValues values = dataset == null ? null : readValues(draftRoot).get(dataset);
        if (values == null || values.columns() == null || "sample".equals(values.kind()))
            return Map.of();
        return usableValues(values.columns());
    }

    /** spec164: the day each sampled column was read on, by lower-case column. */
    static Map<String, String> sampledDays(Path draftRoot, String model) {
        String dataset = datasetMapping(draftRoot).get(model);
        CaliberValues values = dataset == null ? null : readValues(draftRoot).get(dataset);
        return values == null || values.days() == null ? Map.of() : values.days();
    }

    /**
     * spec164: reads one column's values on a single day (the day before yesterday, or the
     * latest month) when a person asks, replacing what was recorded for it. Requires MANAGE;
     * the database is read outside the workspace lock and access is checked again before saving.
     */
    public void sampleColumn(String userId, String groupId, String listPath, String column) {
        groups.getGroup(userId, groupId);
        Path root = workspace.workspaceRoot(groupId);
        CaliberList list = requireList(root, listPath);
        if (column == null
                || !column.matches("[A-Za-z0-9_]{1,128}")
                || !modelColumnNames(root, list.model()).stream()
                        .anyMatch(column::equalsIgnoreCase))
            throw new DatasetException("列 " + column + " 不是本表的列", 400);
        if (list.scenario().time() != null
                && column.equalsIgnoreCase(list.scenario().time().column()))
            throw new DatasetException("时间列不采样", 400);
        DatasetEntity dataset = datasetOf(groupId, root, list);
        if (dataset == null) throw new DatasetException("找不到本表对应的数据集，无法采样", 400);
        String key = column.toLowerCase(Locale.ROOT);
        DatasetService.DistinctValues read =
                datasetService == null
                        ? null
                        : datasetService.readDistinctValues(
                                dataset, List.of(column), VALUE_LIMIT, window(list));
        List<String> sampled = read == null ? null : read.columns().get(key);
        List<String> values =
                sampled != null && read.day() != null
                        ? withRecentValues(
                                root, listPath, list, dataset, column, sampled, read.day())
                        : sampled;
        String failure =
                read == null
                        ? "连接数据源失败，详见服务日志"
                        : read.failures() == null ? null : read.failures().get(key);
        String day = read == null ? null : read.day();
        workspace.withWorkspaceLock(
                groupId,
                () -> {
                    groups.getGroup(userId, groupId);
                    Map<String, CaliberValues> all = new TreeMap<>(readValues(root));
                    CaliberValues before = all.get(dataset.getId());
                    Map<String, List<String>> columns = new TreeMap<>();
                    Map<String, String> failures = new TreeMap<>();
                    Map<String, String> days = new TreeMap<>();
                    if (before != null && !"sample".equals(before.kind())) {
                        if (before.columns() != null) columns.putAll(before.columns());
                        if (before.failures() != null) failures.putAll(before.failures());
                        if (before.days() != null) days.putAll(before.days());
                    }
                    columns.put(key, values);
                    failures.remove(key);
                    days.remove(key);
                    if (values == null && failure != null) failures.put(key, failure);
                    if (day != null) days.put(key, day);
                    all.put(
                            dataset.getId(),
                            new CaliberValues(
                                    valueStamp(dataset),
                                    columns,
                                    read != null && read.recent() ? "recent" : "missing",
                                    System.currentTimeMillis(),
                                    window(list),
                                    failures.isEmpty() ? null : failures,
                                    days.isEmpty() ? null : days));
                    writeValues(root, all);
                    return null;
                });
    }

    /**
     * Daily and monthly lists are sampled on one day (month); a value the list or the dimension
     * settings already use but that had no rows that day (a product reporting only on some days)
     * is confirmed over the recent periods instead, so publishing does not flag a real value.
     * Only values already written are looked up; the sample itself stays one day.
     */
    private List<String> withRecentValues(
            Path root,
            String listPath,
            CaliberList list,
            DatasetEntity dataset,
            String column,
            List<String> values,
            String day) {
        Map<String, List<String>> profile = Map.of(column.toLowerCase(Locale.ROOT), values);
        Set<String> written = new LinkedHashSet<>();
        for (DimensionProbe.Missing m :
                DimensionProbe.missing(list, DimensionDictionary.read(root, listPath), profile))
            if (m.column().equalsIgnoreCase(column)) written.add(m.value());
        if (written.isEmpty()) return values;
        CaliberList.Time time = list.scenario().time();
        int periods = time != null && "month".equals(time.grain()) ? RECENT_MONTHS : RECENT_DAYS;
        Set<String> found =
                datasetService.recentValues(dataset, column, written, window(list), day, periods);
        if (found == null || found.isEmpty()) return values;
        List<String> out = new ArrayList<>(values);
        for (String v : found) if (!out.contains(v)) out.add(v);
        return out;
    }

    /** Periods a value the list already uses is confirmed over when the sampled day lacks it. */
    static final int RECENT_DAYS = 31;

    static final int RECENT_MONTHS = 3;

    /**
     * spec164: the value combinations of a hierarchy (upper column first) on the same single day
     * as column sampling. Null when they cannot be read; the caller runs on a blocking scheduler.
     */
    DatasetService.Combos hierarchyCombos(String groupId, CaliberList list, List<String> columns) {
        if (datasets == null || datasetService == null) return null;
        Path root = workspace.workspaceRoot(groupId);
        DatasetEntity dataset = datasetOf(groupId, root, list);
        if (dataset == null) return null;
        return datasetService.distinctCombos(
                dataset, columns, defaultConditions(list, columns), COMBO_LIMIT, window(list));
    }

    /**
     * spec164: hierarchy combinations are read under the default caliber — the list's first
     * caliber (usually the overall one) — the fixed scope, and every scope dimension outside the
     * hierarchy at its default value; "unrestricted" conditions and whole-table lists add no
     * caliber condition.
     */
    static Map<String, List<String>> defaultConditions(CaliberList list, List<String> hierarchy) {
        Map<String, List<String>> out = new java.util.LinkedHashMap<>();
        list.scenario().fixedScope().forEach((column, value) -> out.put(column, List.of(value)));
        for (CaliberList.Scope s : list.scenario().scope()) {
            boolean inHierarchy = hierarchy.stream().anyMatch(s.column()::equalsIgnoreCase);
            String value = s.defaultValue() != null ? s.defaultValue() : s.total();
            if (!inHierarchy && value != null) out.put(s.column(), List.of(value));
        }
        if (!list.wholeTable() && !list.calibers().isEmpty())
            list.calibers()
                    .get(0)
                    .where()
                    .forEach(
                            (column, values) -> {
                                List<String> kept =
                                        values.stream()
                                                .filter(v -> !v.equals(list.unrestricted()))
                                                .toList();
                                if (!kept.isEmpty()) out.put(column, kept);
                            });
        return out;
    }

    /** spec164: a hierarchy with more combinations than this is not recorded. */
    static final int COMBO_LIMIT = 5000;

    private DatasetEntity datasetOf(String groupId, Path root, CaliberList list) {
        if (datasets == null) return null;
        String datasetId = datasetMapping(root).get(list.model());
        if (datasetId == null) return null;
        return datasets.findByGroupId(groupId).stream()
                .filter(d -> datasetId.equals(d.getId()))
                .findFirst()
                .orElse(null);
    }

    private static DatasetService.TimeWindow window(CaliberList list) {
        CaliberList.Time time = list.scenario().time();
        return time == null
                ? null
                : new DatasetService.TimeWindow(time.column(), time.grain(), time.format());
    }

    private static Map<String, CaliberValues> readValues(Path root) {
        Path file = root.resolve(VALUES_FILE);
        if (!Files.isRegularFile(file)) return Map.of();
        try {
            return JSON.readValue(
                    file.toFile(), new TypeReference<Map<String, CaliberValues>>() {});
        } catch (IOException e) {
            return Map.of();
        }
    }

    private static void writeValues(Path root, Map<String, CaliberValues> values) {
        Path file = root.resolve(VALUES_FILE);
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, JSON.writeValueAsString(values), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new DatasetException("保存口径取值缓存失败：" + e.getMessage(), e);
        }
    }
}
