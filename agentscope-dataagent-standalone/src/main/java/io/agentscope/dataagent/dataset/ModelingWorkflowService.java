package io.agentscope.dataagent.dataset;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Service;

/** Derives the user journey from tenant-owned assets; no independent mutable stage state. */
@Service
public class ModelingWorkflowService {
    private final DatasetGroupService groups;
    private final MdlPublishService publisher;
    private final MdlCatalog catalog;
    private final MdlQuestionStore questions;
    private final ModelingWorkflowStore checks;
    private final MdlWorkspaceService workspace;
    private final MdlSeeder seeder;

    public ModelingWorkflowService(
            DatasetGroupService groups,
            MdlPublishService publisher,
            MdlCatalog catalog,
            MdlQuestionStore questions,
            ModelingWorkflowStore checks,
            MdlWorkspaceService workspace,
            MdlSeeder seeder) {
        this.groups = groups;
        this.publisher = publisher;
        this.catalog = catalog;
        this.questions = questions;
        this.checks = checks;
        this.workspace = workspace;
        this.seeder = seeder;
    }

    public record Action(String type, String label, String message) {}

    public record Blocker(String code, String questionId, String message) {}

    public record Change(String path, String label, String kind) {}

    public record QuestionSummary(
            int total,
            int confirmed,
            int incomplete,
            int needsValidation,
            int awaitingConfirmation) {}

    public record Workflow(
            String groupId,
            String stage,
            String mdlState,
            int publishedVersion,
            boolean queryAvailable,
            boolean draftChanged,
            String engineeringStatus,
            String engineeringCheckedAt,
            QuestionSummary questionSummary,
            List<Change> changedAssets,
            List<Blocker> blockers,
            Action nextAction,
            boolean canPublish,
            List<String> affectedQuestionIds,
            List<String> unpublishedDatasetIds) {}

    public Workflow snapshot(DatasetScope scope, String groupId) {
        if (scope == null || scope.ownerId() == null || scope.ownerId().isBlank())
            throw new DatasetException("无法确定租户上下文", 403);
        if (scope.groupIds() != null && !scope.groupIds().contains(groupId))
            throw new DatasetException("知识库不在当前会话范围内", 403);
        groups.getGroup(scope.ownerId(), groupId);
        return workspace.withWorkspaceLock(groupId, () -> derive(scope, groupId));
    }

    private Workflow derive(DatasetScope scope, String groupId) {
        var group = groups.getGroup(scope.ownerId(), groupId);
        var datasets = groups.listDatasets(scope.ownerId(), groupId);
        boolean hasData = !datasets.isEmpty();
        boolean hasBaseline = hasData && seeder.hasBaselineModels(groupId, datasets);
        var preview = publisher.preview(groupId);
        var published =
                group.getMdlVersion() > 0
                        ? catalog.load(groupId)
                        : Optional.<MdlCatalog.GroupMdl>empty();
        boolean available = hasData && !group.isModelingPending() && published.isPresent();
        var unpublishedDatasets =
                published
                        .filter(mdl -> mdl.version() == group.getMdlVersion())
                        .map(
                                mdl -> {
                                    var covered = mdl.coveredDatasetIds();
                                    return datasets.stream()
                                            .map(dataset -> dataset.getId())
                                            .filter(id -> !covered.contains(id))
                                            .toList();
                                })
                        .orElse(null);
        List<Change> changes = changes(preview);
        var reviews = questions.list(groupId);
        // spec092: confirmations bind to the question; a model changed since confirmation only
        // suggests a re-check and never blocks publication.
        String modelHash = questions.modelHash(workspace.workspaceRoot(groupId));
        // spec112: a confirmation whose dependencies changed (REVIEW) is affected by definition.
        List<String> affected =
                reviews.stream()
                        .filter(
                                r ->
                                        "REVIEW".equals(r.status())
                                                || ("CONFIRMED".equals(r.status())
                                                        && r.validation() != null
                                                        && !modelHash.equals(
                                                                r.validation().modelHash())))
                        .map(r -> r.question().id())
                        .toList();
        List<Blocker> blockers = new ArrayList<>();
        int confirmed = 0, incomplete = 0, needsValidation = 0, awaiting = 0;
        for (var review : reviews) {
            var question = review.question();
            if (review.coverage() != null && !review.coverage().ready()) {
                incomplete++;
                continue;
            }
            // A question awaiting review is still confirmed; `affected` asks for the re-check.
            if ("CONFIRMED".equals(review.status()) || "REVIEW".equals(review.status())) {
                confirmed++;
                continue;
            }
            if (question.definition().isBlank() || question.sql().isBlank()) {
                incomplete++;
            } else if ("EXECUTED".equals(review.status()) && !review.validation().truncated()) {
                awaiting++;
            } else {
                needsValidation++;
            }
        }
        // Question review remains available, but never blocks the modeling journey.
        var check = checks.current(groupId);
        String engineering =
                check == null
                        ? (!preview.changed() && available ? "PASSED" : "NOT_CHECKED")
                        : check.ok() ? "PASSED" : "FAILED";
        if (!hasData) blockers.add(0, new Blocker("DATA_REQUIRED", null, "请先选择数据表或上传数据文件"));
        else if (!hasBaseline)
            blockers.add(0, new Blocker("MODEL_REQUIRED", null, "数据表已关联，仍有表的基础模型待生成。请继续建模准备。"));
        if (hasBaseline && !"PASSED".equals(engineering)) {
            if (check != null && !check.ok()) {
                blockers.add(new Blocker("ENGINEERING_FAILED", null, "模型结构校验未通过，请修正后重新校验"));
                check.issues().stream()
                        .filter(i -> "error".equals(i.severity()))
                        .forEach(
                                i ->
                                        blockers.add(
                                                new Blocker(
                                                        "ENGINEERING_FAILED", null, i.message())));
            } else blockers.add(new Blocker("ENGINEERING_REQUIRED", null, "请校验当前模型结构，再进行结果确认与发布"));
        }
        QuestionSummary summary =
                new QuestionSummary(
                        reviews.size(), confirmed, incomplete, needsValidation, awaiting);
        String stage;
        Action action;
        if (!hasData) {
            stage = "DATA_PREPARATION";
            action = new Action("PREPARE_DATA", "选择表或上传数据", "采样后进入语义建模，完成并发布后才能问数。");
        } else if (!hasBaseline) {
            stage = "DATA_PREPARATION";
            action = new Action("INITIALIZE", "继续建模准备", "系统会为已关联的表补齐基础模型。");
        } else if (!available) {
            stage = "PASSED".equals(engineering) ? "PUBLICATION" : "VALIDATION";
            action = new Action("MODEL", "完成基础语义建模", "可上传业务文档并与助手完善模型，检查并显式发布后开放问数。");
        } else if (!preview.changed()) {
            stage = "COMPLETE";
            action =
                    reviews.isEmpty()
                            ? new Action("MODEL", "完善业务模型（可选）", "基础模型已可问数。可上传业务文档或直接对话完善口径，预设问题可选。")
                            : new Action("QUERY", "开始问数", "当前确认的业务模型已发布，问数使用已发布版本。");
        } else if (!"PASSED".equals(engineering)) {
            stage = "VALIDATION";
            action = new Action("VALIDATE", "检查模型并准备发布", "由助手完成 YAML 校验、编译和查询检查；预设问题验证可选。");
        } else {
            stage = "PUBLICATION";
            action =
                    new Action(
                            "PUBLISH",
                            "查看发布摘要",
                            reviews.isEmpty()
                                    ? "请审阅本次模型变更并发布；添加分析问题可进一步验证业务口径。"
                                    : "模型工程检查已通过，可发布新版本；预设问题不阻碍发布。");
        }
        return new Workflow(
                groupId,
                stage,
                group.getMdlState(),
                group.getMdlVersion(),
                available,
                preview.changed(),
                engineering,
                check == null ? null : check.checkedAt(),
                summary,
                changes,
                blockers,
                action,
                hasBaseline && blockers.isEmpty(),
                affected,
                unpublishedDatasets);
    }

    private static List<Change> changes(MdlTypes.MdlPreview preview) {
        Map<String, String> oldFiles = new LinkedHashMap<>();
        preview.publishedFiles().forEach(f -> oldFiles.put(f.path(), f.content()));
        List<Change> changes = new ArrayList<>();
        for (var file : preview.files()) {
            String old = oldFiles.remove(file.path());
            if (!file.content().equals(old))
                changes.add(
                        new Change(
                                file.path(),
                                label(file.path()),
                                old == null ? "ADDED" : "MODIFIED"));
        }
        oldFiles.keySet().forEach(p -> changes.add(new Change(p, label(p), "REMOVED")));
        return changes;
    }

    private static String label(String path) {
        if (path.startsWith("knowledge/questions/")) return "分析问题：" + name(path);
        if (path.startsWith("knowledge/sql/")) return "确认示例：" + name(path);
        if (path.startsWith("knowledge/rules/")) return "业务口径与规则";
        if (path.startsWith("relationships")) return "数据之间的关联关系";
        if (path.startsWith("cubes/")) return "业务指标：" + path.split("/")[1];
        if (path.startsWith("views/")) return "业务视图：" + path.split("/")[1];
        if (path.startsWith("models/")) return "模型字段与定义：" + path.split("/")[1];
        return "模型工程设置";
    }

    private static String name(String path) {
        return path.substring(path.lastIndexOf('/') + 1).replaceFirst("\\.[^.]+$", "");
    }
}
