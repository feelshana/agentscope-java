package io.agentscope.dataagent.web.session;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.dataagent.dataset.DashboardGeneration;
import io.agentscope.dataagent.dataset.DashboardPanelScope;
import io.agentscope.dataagent.dataset.DashboardService;
import io.agentscope.dataagent.dataset.DashboardTurn;
import io.agentscope.dataagent.dataset.DatasetException;
import io.agentscope.dataagent.dataset.WrenProjectAccess;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiFunction;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;
import reactor.core.scheduler.Schedulers;

/** Owns the native stream subscription, not an agent loop. Browser polling never starts execution. */
@Service
public class DashboardGenerationService {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String DIAGNOSTICS = "\n\n[DataAgent看板诊断v1]\n";
    private final DashboardService dashboards;
    private final DashboardDeletionService deletion;
    private final Map<String, Live> live = new ConcurrentHashMap<>();
    private volatile boolean shuttingDown;

    public record Request(
            String requestId,
            String revision,
            String message,
            String parentRunId,
            String panelId,
            Boolean readOnly) {
        public Request(String requestId, String revision, String message, String parentRunId) {
            this(requestId, revision, message, parentRunId, null, false);
        }

        public Request(
                String requestId,
                String revision,
                String message,
                String parentRunId,
                String panelId) {
            this(requestId, revision, message, parentRunId, panelId, false);
        }
    }

    public record View(
            String id,
            String status,
            String phase,
            String startedAt,
            String finishedAt,
            String baseRevision,
            String checkpointRevision,
            String resultRevision,
            int autoAttempt,
            String message,
            String answer,
            String error,
            String panelId,
            String retryMessage,
            boolean readOnly,
            boolean panelScopeBlocked) {}

    private static final class Live {
        final Path file;
        final Sinks.One<Boolean> stop = Sinks.one();
        DashboardGeneration record;
        final String original;
        final DashboardTurn turn;
        final String priorUndo;
        final Set<String> failedChecks = new HashSet<>();
        boolean doneFrame, stopped, nextAnswer, finishing, writeAttempted, writeFailed, genbiFailed;
        long lastSaved;

        Live(Path file, DashboardGeneration record, String id, String html, String priorUndo) {
            this.priorUndo = priorUndo;
            this.original = record.panelId() == null || record.readOnly() ? null : html;
            this.turn =
                    new DashboardTurn(
                            id, record.id(), html != null && !html.isBlank(), record.readOnly());
            this.file = file;
            this.record = record;
        }
    }

    public DashboardGenerationService(
            DashboardService dashboards, DashboardDeletionService deletion) {
        this.dashboards = dashboards;
        this.deletion = deletion;
    }

    public View current(String user, String id) {
        return snapshot(user, id).task();
    }

    public record Snapshot(View task, boolean busyElsewhere, boolean checkingFile) {}

    public Snapshot snapshot(String user, String id) {
        return dashboards.withGeneration(
                user,
                id,
                workspace -> {
                    Live running = live.get(id);
                    DashboardGeneration record = null;
                    boolean busyElsewhere = false;
                    if (running != null)
                        synchronized (running) {
                            if (user.equals(running.record.userId())) record = running.record;
                            else busyElsewhere = running.record.active();
                        }
                    if (record == null) record = ownRecord(workspace.file(), user);
                    if (record == null || !user.equals(record.userId()))
                        return new Snapshot(null, busyElsewhere, dashboards.checkingDraft(id));
                    record = reconcile(workspace.file(), record, user, id);
                    if (running != null
                            && user.equals(running.record.userId())
                            && running.record.id().equals(record.id())
                            && !record.active())
                        synchronized (running) {
                            try {
                                saveCurrent(running.file, record);
                                live.remove(id, running);
                            } catch (RuntimeException ignored) {
                                /* Keep terminal status visible until persistence recovers. */
                            }
                        }
                    return new Snapshot(view(record), busyElsewhere, dashboards.checkingDraft(id));
                });
    }

    /** Admission and initial journal write share the asset lock, including idempotency. */
    public View start(
            String user,
            String id,
            Request request,
            BiFunction<String, String, Flux<String>> execution) {
        if (request == null
                || request.requestId() == null
                || !request.requestId().matches("[a-fA-F0-9-]{36}")
                || request.message() == null
                || request.message().isBlank()
                || request.message().length() > 16000)
            throw new DatasetException("请提供有效的生成请求，需求最多16000字", 400);
        String target = panelTarget(request.panelId(), request.message());
        final Live[] admitted = new Live[1];
        final String[] group = new String[1];
        View response =
                dashboards.withGeneration(
                        user,
                        id,
                        workspace -> {
                            var previous = read(workspace.file());
                            if (previous != null)
                                previous = reconcile(workspace.file(), previous, user, id);
                            var own = ownRecord(workspace.file(), user);
                            if (own != null && own.id().equals(request.requestId()))
                                return view(own);
                            if (previous != null
                                    && previous.id().equals(request.requestId())
                                    && previous.userId().equals(user)) return view(previous);
                            if (previous != null && previous.active())
                                throw new DatasetException("此看板正在生成，请等待当前任务完成", 409);
                            dashboards.requireCheckIdle(id);
                            deletion.requireIdle(id);
                            var current = dashboards.get(user, id, true);
                            if (current.fileCheck() != null
                                    && "MODEL_CHANGED".equals(current.fileCheck().status()))
                                throw new DatasetException("请先同步最新模型", 409);
                            if (!current.revision().equals(request.revision()))
                                throw new DatasetException("草稿已变化，请刷新后再生成", 409);
                            String panelId = target;
                            boolean readOnly = Boolean.TRUE.equals(request.readOnly());
                            if (readOnly && (panelId == null || request.parentRunId() != null))
                                throw new DatasetException("只读检查需选择目标面板，且不可用于自动修复", 400);
                            String priorUndo = undoFor(own, current.revision());
                            int attempt = 0;
                            String checkpoint;
                            if (request.parentRunId() != null) {
                                if (previous == null
                                        || !previous.id().equals(request.parentRunId())
                                        || !previous.userId().equals(user)
                                        || !"SUCCEEDED".equals(previous.status())
                                        || previous.readOnly()
                                        || previous.baseRevision().equals(previous.resultRevision())
                                        || previous.autoAttempt() != 0
                                        || !current.revision().equals(previous.resultRevision()))
                                    throw new DatasetException("本轮自动修复已结束，请手动提出新的修改", 409);
                                String prior = panelTarget(previous.panelId(), previous.message());
                                if (panelId != null && !panelId.equals(prior))
                                    throw new DatasetException("自动修复不可更改目标面板", 409);
                                panelId = prior;
                                attempt = 1;
                                checkpoint = previous.checkpointRevision();
                            } else {
                                if (panelId != null)
                                    DashboardPanelScope.validate(
                                            current.html(), current.html(), panelId);
                                // Until a normal turn finishes we need its own rollback point.
                                checkpoint =
                                        readOnly
                                                ? priorUndo
                                                : dashboards
                                                        .checkpoint(
                                                                user,
                                                                id,
                                                                current.revision(),
                                                                () -> deletion.requireIdle(id))
                                                        .revision();
                            }
                            var record =
                                    new DashboardGeneration(
                                            request.requestId(),
                                            user,
                                            dashboards.generationProcess(),
                                            "QUEUED",
                                            "等待开始",
                                            Instant.now().toString(),
                                            null,
                                            current.revision(),
                                            checkpoint,
                                            null,
                                            attempt,
                                            request.message(),
                                            "",
                                            null,
                                            panelId,
                                            attempt == 1 ? previous.message() : null,
                                            readOnly,
                                            false);
                            write(workspace.file(), record);
                            var running =
                                    new Live(
                                            workspace.file(),
                                            record,
                                            id,
                                            current.html(),
                                            priorUndo);
                            live.put(id, running);
                            admitted[0] = running;
                            group[0] = workspace.asset().groupId();
                            return view(record);
                        });
        if (admitted[0] != null) {
            Live running = admitted[0];
            Flux.defer(() -> execution.apply(group[0], running.record.message()))
                    .contextWrite(ctx -> ctx.put(DashboardTurn.class, running.turn))
                    .subscribeOn(Schedulers.boundedElastic())
                    .publishOn(Schedulers.boundedElastic())
                    .takeUntilOther(running.stop.asMono())
                    .subscribe(
                            data -> event(running, data),
                            error -> finish(user, id, running, error),
                            () -> finish(user, id, running, null));
        }
        return response;
    }

    private static String undoFor(DashboardGeneration previous, String revision) {
        return previous != null
                        && revision.equals(previous.resultRevision())
                        && previous.checkpointRevision() != null
                ? previous.checkpointRevision()
                : revision;
    }

    // Older clients encode the selected panel only in the final preview diagnostics.
    private static String panelTarget(String explicit, String message) {
        int offset = message.lastIndexOf(DIAGNOSTICS);
        if (offset >= 0) {
            try {
                var target =
                        JSON.readTree(message.substring(offset + DIAGNOSTICS.length()))
                                .path("target");
                if (!target.isMissingNode() && !target.isNull()) {
                    String id = target.path("id").asText("");
                    if (explicit != null && !explicit.equals(id))
                        throw new DatasetException("目标面板不一致，请重新选择", 409);
                    explicit = id;
                }
            } catch (IOException e) {
                throw new DatasetException("面板诊断不完整，请刷新后重新选择", 400);
            }
        }
        if (explicit != null && !explicit.matches("[a-zA-Z0-9_-]{1,80}"))
            throw new DatasetException("无效的目标面板，请重新选择", 400);
        return explicit;
    }

    public View stop(String user, String id, String requestId) {
        Live running =
                dashboards.withGeneration(
                        user,
                        id,
                        workspace -> {
                            var record = read(workspace.file());
                            if (record == null || !user.equals(record.userId()))
                                throw new DatasetException("任务不存在", 404);
                            if (!record.id().equals(requestId))
                                throw new DatasetException("任务已变化，请刷新", 409);
                            return live.get(id);
                        });
        if (running != null) {
            synchronized (running) {
                if (running.finishing || "CHECKING".equals(running.record.status()))
                    throw new DatasetException("生成已结束，正在完成草稿文件检查", 409);
                running.stopped = true;
            }
            running.stop.tryEmitValue(true);
        }
        return current(user, id);
    }

    private void event(Live running, String data) {
        if (data == null) return;
        synchronized (running) {
            if (!running.record.active()) return;
            try {
                JsonNode event = JSON.readTree(data);
                String type = event.path("type").asText();
                var record = running.record;
                String phase = record.phase(), answer = record.answer(), error = record.error();
                if ("token".equals(type)) {
                    if (running.nextAnswer) {
                        answer = "";
                        running.nextAnswer = false;
                    }
                    answer += event.path("data").asText("");
                    if (answer.length() > 64000) answer = answer.substring(0, 64000);
                } else if ("capacity".equals(type))
                    phase = limit(event.path("message").asText("正在等待执行名额…"), 100);
                else if ("tool_call".equals(type) || "tool_result".equals(type)) {
                    boolean call = "tool_call".equals(type);
                    String tool = event.path("toolName").asText();
                    boolean write = tool.equals("write_file") || tool.equals("edit_file");
                    boolean genbi = tool.equals("wren_genbi");
                    if (record.readOnly() && (write || genbi)) error = "只读检查已阻止修改，请重新检查";
                    if (write) running.writeAttempted = true;
                    if (call) {
                        running.nextAnswer = true;
                        if (genbi && !verificationOnly(event)) running.writeAttempted = true;
                        phase =
                                record.readOnly()
                                        ? "正在检查面板"
                                        : write ? "编写或修改页面" : genbi ? "处理看板工程" : "检查数据与查询";
                    } else {
                        // FilesystemTool also returns plain-text errors with a successful
                        // transport.
                        String result = event.path("toolResult").asText("");
                        boolean failed =
                                !"SUCCESS".equals(event.path("toolState").asText("SUCCESS"))
                                        || result.startsWith("Error:")
                                        || result.startsWith("[ERROR]");
                        if (write) running.writeFailed = failed;
                        if (genbi) running.genbiFailed = failed;
                        if ("read_file".equals(tool)
                                || "open_dashboard_model".equals(tool)
                                || "test_dashboard_sql".equals(tool)) {
                            // Only a successful retry of the same check clears its failure.
                            if (failed) running.failedChecks.add(tool);
                            else running.failedChecks.remove(tool);
                        }
                    }
                } else if ("error".equals(type))
                    error = limit(event.path("error").asText("生成失败，请重试"), 500);
                else if ("done".equals(type)) running.doneFrame = true;
                running.record = record.progress("RUNNING", phase, answer, error, null, null);
                long now = System.currentTimeMillis();
                if (!"token".equals(type) || now - running.lastSaved > 1000) {
                    saveCurrent(running.file, running.record);
                    running.lastSaved = now;
                }
            } catch (IOException e) {
                throw new DatasetException("读取任务进度失败", e);
            }
        }
    }

    private static boolean verificationOnly(JsonNode event) throws IOException {
        JsonNode input = event.path("toolInput");
        if (input.isTextual()) input = JSON.readTree(input.asText());
        return input != null && "verify".equals(input.path("action").asText());
    }

    private static void validateResult(
            Live running, DashboardGeneration task, String revision, String html) {
        if (running.turn.lastPanelRejection() instanceof DashboardPanelScope.ScopeViolation blocked)
            throw blocked;
        if (revision.equals(task.baseRevision())) {
            if (running.writeAttempted
                    || running.turn.lastPanelRejection() != null
                    || task.autoAttempt() > 0)
                throw new DatasetException(
                        task.panelId() == null
                                ? "已尝试修改，但草稿未发生变化，请检查修改要求或重试。"
                                : "目标面板未发生变化，请检查修改要求后重试。",
                        409);
            if (running.failedChecks.contains("open_dashboard_model"))
                throw new DatasetException("加载业务模型失败，请重试", 409);
            if (running.failedChecks.contains("test_dashboard_sql"))
                throw new DatasetException("看板 SQL 试查失败，请核对查询后重试", 409);
            if (running.failedChecks.contains("read_file"))
                throw new DatasetException("读取看板失败，请重新检查", 409);
            if (running.nextAnswer || task.answer().isBlank())
                throw new DatasetException("未收到最终回答，请重试", 409);
        } else {
            if (task.readOnly()) throw new DatasetException("检查期间草稿发生变化，请刷新后重试", 409);
            if (task.panelId() != null)
                DashboardPanelScope.validate(running.original, html, task.panelId());
        }
        if (running.writeFailed || running.genbiFailed || running.turn.lastPanelRejection() != null)
            throw new DatasetException("看板工具执行失败，请检查修改要求后重试。", 409);
    }

    private void finish(String user, String id, Live running, Throwable failure) {
        // A middleware error may arrive as a generic stream error or without a done frame.
        if (running.turn.panelStop() != null) failure = running.turn.panelStop();
        String revision = null;
        boolean checking = false;
        try {
            var draft = dashboards.get(user, id, true);
            revision = draft.revision();
            synchronized (running) {
                var task = running.record;
                if (!task.active()) return;
                running.finishing = true;
                if (failure == null
                        && task.error() == null
                        && running.doneFrame
                        && !running.stopped
                        && !shuttingDown) {
                    validateResult(running, task, revision, draft.html());
                    checking = !draft.verified() && !revision.equals(task.baseRevision());
                }
                if (checking) {
                    running.record =
                            task.progress(
                                    "CHECKING", "正在检查草稿文件", task.answer(), null, null, revision);
                    saveCurrent(running.file, running.record);
                }
            }
            if (checking
                    && !dashboards
                            .checkGeneratedDraft(user, id, revision, running.record.id())
                            .verified()) throw new DatasetException("当前草稿尚未通过文件检查，请查看草稿状态", 409);
        } catch (RuntimeException e) {
            if (failure == null) failure = e;
        }
        DashboardGeneration task;
        boolean stopped;
        synchronized (running) {
            if (!running.record.active()) return;
            running.finishing = true;
            task = running.record;
            stopped = running.stopped;
        }
        String error = failure == null ? task.error() : limit(failure.getMessage(), 500);
        String status =
                shuttingDown
                        ? "INTERRUPTED"
                        : stopped
                                ? "CANCELLED"
                                : error != null || !running.doneFrame
                                        ? (checking ? "CHECK_FAILED" : "FAILED")
                                        : "SUCCEEDED";
        if ("FAILED".equals(status) && error == null) error = "执行连接结束，本轮未完成，请查看草稿后重试";
        if ("INTERRUPTED".equals(status)) error = "服务已停止，本轮生成中断，请查看当前草稿后重试。";
        if (!"SUCCEEDED".equals(status)) {
            error = explain(error, status);
            // Do not nest the run monitor around asset locks: polling takes them in reverse order.
            if (task.readOnly()) {
                if (task.baseRevision().equals(revision)) error += " 草稿未变化。";
            } else if (revision != null
                    && !DashboardService.emptyRevision(task.checkpointRevision())
                    && !revision.equals(task.checkpointRevision())) {
                try {
                    revision =
                            dashboards.recoverGeneration(user, id, task.id(), revision).revision();
                    error += " 已恢复到本轮修改前的草稿。";
                } catch (RuntimeException recoveryFailure) {
                    error += " 未能自动恢复，请检查当前草稿并按需撤销。";
                }
            } else if (revision != null && revision.equals(task.checkpointRevision())) {
                error += " 草稿未变化。";
            }
        }
        synchronized (running) {
            boolean scopeBlocked =
                    failure instanceof DashboardPanelScope.ScopeViolation
                            && "FAILED".equals(status)
                            && task.panelId() != null
                            && !task.readOnly()
                            && task.autoAttempt() == 0
                            && task.baseRevision().equals(revision);
            String phase =
                    switch (status) {
                        case "INTERRUPTED" -> "服务重启，本轮已中断";
                        case "CANCELLED" -> "本轮已停止";
                        case "CHECK_FAILED" -> "草稿文件检查未通过";
                        case "SUCCEEDED" ->
                                task.readOnly()
                                        ? "检查完成，草稿未变化"
                                        : !running.record.baseRevision().equals(revision)
                                                ? "草稿已通过文件检查"
                                                : "本轮对话已结束，草稿未修改";
                        default -> scopeBlocked ? "局部修改受限" : task.readOnly() ? "面板检查失败" : "本轮生成失败";
                    };
            running.record =
                    running.record.progress(
                            status,
                            phase,
                            running.record.answer(),
                            error,
                            Instant.now().toString(),
                            revision,
                            task.autoAttempt() == 0 && task.baseRevision().equals(revision)
                                    ? running.priorUndo
                                    : task.checkpointRevision(),
                            scopeBlocked);
            try {
                saveCurrent(running.file, running.record);
                live.remove(id, running);
            } catch (RuntimeException persistFailure) {
                running.record =
                        running.record.progress(
                                "FAILED",
                                "任务状态保存失败",
                                running.record.answer(),
                                "任务已结束，但状态保存失败。请先查看草稿，稍后重新读取任务。",
                                Instant.now().toString(),
                                revision);
            }
        }
    }

    private static String explain(String error, String status) {
        if (error == null) return "本轮已停止。";
        String lower = error.toLowerCase(java.util.Locale.ROOT);
        if ("CHECK_FAILED".equals(status)) return "文件检查失败。" + error;
        if (lower.contains("timeout") || lower.contains("timed out") || error.contains("超时"))
            return "请求超时，本轮未完成。请稍后重试或缩小修改范围。";
        if (error.contains("截断")
                || error.contains("输出达到长度上限")
                || lower.contains("finish_reason=length")) return "模型输出已达长度上限，工具参数被截断。请缩小修改范围后重试。";
        if (error.contains("工具参数") || lower.contains("tool argument"))
            return "模型返回的工具参数不完整，操作未完成。请重试。";
        return error;
    }

    private DashboardGeneration reconcile(
            Path file, DashboardGeneration record, String user, String id) {
        if (record.active() && !dashboards.generationProcess().equals(record.processId())) {
            String revision = null;
            try {
                revision = dashboards.get(user, id, true).revision();
            } catch (DatasetException ignored) {
                // An unreadable draft must not keep an abandoned task active.
            }
            String undo = record.checkpointRevision();
            if (record.autoAttempt() == 0 && record.baseRevision().equals(revision))
                undo = undoFor(read(historyFile(file, record.userId())), revision);
            record =
                    record.progress(
                            "INTERRUPTED",
                            "服务重启，本轮已中断",
                            record.answer(),
                            "服务已重启，请查看当前草稿后重试。",
                            Instant.now().toString(),
                            revision,
                            undo,
                            false);
            saveCurrent(file, record);
        }
        return record;
    }

    private static DashboardGeneration read(Path file) {
        WrenProjectAccess.assertNoLinks(file);
        if (!Files.isRegularFile(file)) return null;
        try {
            if (Files.size(file) > DashboardService.MAX_HTML_BYTES)
                throw new DatasetException("生成任务记录过大", 409);
            return JSON.readValue(Files.readString(file), DashboardGeneration.class);
        } catch (IOException e) {
            throw new DatasetException("读取任务记录失败", e);
        }
    }

    private static DashboardGeneration ownRecord(Path file, String user) {
        var record = read(file);
        return record != null && user.equals(record.userId())
                ? record
                : read(historyFile(file, user));
    }

    private static Path historyFile(Path file, String user) {
        try {
            String key =
                    java.util.HexFormat.of()
                            .formatHex(
                                    java.security.MessageDigest.getInstance("SHA-256")
                                            .digest(
                                                    user.getBytes(
                                                            java.nio.charset.StandardCharsets
                                                                    .UTF_8)));
            return file.resolveSibling("generation-" + key + ".json");
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void saveCurrent(Path file, DashboardGeneration record) {
        write(file, record);
        if (!record.active()) write(historyFile(file, record.userId()), record);
    }

    private static void write(Path file, DashboardGeneration record) {
        WrenProjectAccess.assertNoLinks(file);
        Path temporary = file.resolveSibling(file.getFileName() + ".tmp");
        WrenProjectAccess.assertNoLinks(temporary);
        try {
            if (!Files.isDirectory(file.getParent()))
                throw new DatasetException("看板已删除，无法更新任务", 404);
            Files.writeString(temporary, JSON.writeValueAsString(record));
            try {
                Files.move(
                        temporary,
                        file,
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (java.nio.file.AtomicMoveNotSupportedException e) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            throw new DatasetException("保存任务状态失败", e);
        }
    }

    private static View view(DashboardGeneration record) {
        return new View(
                record.id(),
                record.status(),
                record.phase(),
                record.startedAt(),
                record.finishedAt(),
                record.baseRevision(),
                record.checkpointRevision(),
                record.resultRevision(),
                record.autoAttempt(),
                record.message(),
                record.answer(),
                record.error(),
                record.panelId(),
                record.retryMessage(),
                record.readOnly(),
                record.panelScopeBlocked());
    }

    private static String limit(String text, int size) {
        return text == null ? "生成失败，请重试" : text.substring(0, Math.min(text.length(), size));
    }

    @PreDestroy
    void close() {
        shuttingDown = true;
        for (Live running : live.values()) running.stop.tryEmitValue(true);
    }
}
