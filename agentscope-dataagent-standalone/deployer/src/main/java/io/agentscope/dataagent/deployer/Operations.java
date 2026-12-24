package io.agentscope.dataagent.deployer;

import static io.agentscope.dataagent.deployer.ReleaseServer.*;
import static io.agentscope.dataagent.deployer.Settings.*;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;

final class Operations {
    private final Settings cfg;
    private final Host host;
    private final Journal journal;
    private final Source source;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Map<String, ObjectNode> previews = new HashMap<>();
    private volatile boolean busy;
    private boolean comparing;
    private final ExecutorService comparisons = Executors.newSingleThreadExecutor();
    private volatile ObjectNode lastBranches;
    private volatile CompletableFuture<ObjectNode> listing;

    // One read-only refresh for all operators. It never queues behind a fetch or a deployment.
    private synchronized void refreshBranches() {
        if (listing != null && !listing.isDone()) return;
        var result = new CompletableFuture<ObjectNode>();
        listing = result;
        var thread =
                new Thread(
                        () -> {
                            try {
                                var names = source.branches(true);
                                lastBranches = names;
                                result.complete(names);
                            } catch (Exception e) {
                                LOG.warning(
                                        "Branch refresh failed: " + e.getClass().getSimpleName());
                                result.complete(
                                        JSON.createObjectNode()
                                                .put(
                                                        "error",
                                                        e instanceof Host.GitFailure
                                                                ? e.getMessage()
                                                                : "刷新失败，请检查发布仓库配置"));
                            }
                        },
                        "branch-refresh");
        thread.setDaemon(true);
        thread.start();
    }

    ObjectNode branches(ObjectNode in) throws Exception {
        boolean refresh = in.path("refresh").asBoolean();
        if (refresh) refreshBranches();
        if (refresh || in.path("poll").asBoolean()) {
            var current = listing;
            if (current == null) throw new Failure(409, "刷新已中断，请重新刷新分支");
            return current.getNow(JSON.createObjectNode().put("refreshing", true)).deepCopy();
        }
        // An empty request from earlier versions of the application also takes this local path.
        var cached = lastBranches;
        return cached != null ? cached.deepCopy() : source.branches(false);
    }

    Operations(Settings cfg, Host host) throws IOException {
        this.cfg = cfg;
        this.host = host;
        source = new Source(cfg, host);
        journal = new Journal(cfg);
    }

    ObjectNode history(ObjectNode in) throws IOException {
        return journal.list(in);
    }

    ObjectNode status() throws Exception {
        Host.App app = null;
        try {
            app = host.app();
        } catch (Exception ex) {
            var latest = journal.latest();
            if (latest == null || !"RUNNING".equals(latest.path("Result").asText()))
                throw new Failure(503, "未能确认正式容器及版本，请检查宿主机");
        }
        var result = JSON.createObjectNode();
        result.set("app", app == null ? JSON.createObjectNode() : JSON.valueToTree(app));
        result.set("latest", journal.latest());
        result.set("current", app == null ? null : journal.current(app));
        return result.put("write", cfg.Write()).put("busy", busy);
    }

    private static boolean valid(ObjectNode p, String id) {
        return p != null
                && id.equals(p.path("ID").asText())
                && Instant.now().isBefore(Instant.parse(p.path("Expires").asText()));
    }

    private void idle() {
        if (busy) throw new Failure(409, "正在发布，请稍后再试");
    }

    synchronized ObjectNode preview(String user, ObjectNode in) {
        String previous = in.path("preview").asText(), branch = in.path("branch").asText();
        if (!previous.isEmpty()) {
            var p = previews.get(user);
            if (!valid(p, previous)) throw new Failure(409, "版本检查已过期，请重新检查");
            return p.deepCopy();
        }
        if (!cfg.allows(branch)) throw new Failure(422, "分支未开放");
        if (comparing) throw new Failure(409, "正在检查分支，请稍后再试");
        var p =
                JSON.createObjectNode()
                        .put("ID", id())
                        .put("Branch", branch)
                        .put("Ready", false)
                        // Cover the full fetch timeout plus local comparison and polling.
                        .put("Expires", Instant.now().plusSeconds(900).toString());
        previews.put(user, p);
        comparing = true;
        comparisons.execute(
                () -> {
                    var next = p.deepCopy();
                    try {
                        source.compare(next);
                    } catch (Exception e) {
                        next.put("Approved", false)
                                .put(
                                        "Error",
                                        e instanceof Host.GitFailure
                                                ? e.getMessage()
                                                : "版本比较失败，请检查远端、专用工作区及当前镜像提交是否完整");
                        LOG.warning("Comparison failed: " + e.getClass().getSimpleName());
                    } finally {
                        next.put("Ready", true)
                                .put("Expires", Instant.now().plusSeconds(300).toString());
                        synchronized (this) {
                            previews.put(user, next);
                            comparing = false;
                        }
                    }
                });
        return p.deepCopy();
    }

    private void space() throws IOException {
        for (var path : List.of(cfg.Repo(), cfg.Base(), cfg.State(), cfg.Build(), cfg.DockerRoot()))
            if (Files.getFileStore(path).getUsableSpace() >> 20 < cfg.MinFreeMiB())
                throw new Failure(422, "磁盘空间不足，请先在 66 核实");
    }

    synchronized ObjectNode submit(String user, ObjectNode in) throws Exception {
        String key = in.path("key").asText(),
                action = in.path("action").asText(),
                image = in.path("image").asText(),
                previous = in.path("previous").asText(),
                preview = in.path("preview").asText();
        if (!cfg.Write()
                || !key.matches(ID)
                || !action.matches("DEPLOY|RESTART|ROLLBACK")
                || !image.matches(IMAGE)
                || !in.path("confirm").isBoolean()
                || !in.path("confirm").asBoolean()
                || (!action.equals("DEPLOY") && !preview.isEmpty())
                || (!action.equals("ROLLBACK") && !previous.isEmpty()))
            throw new Failure(422, "请检查操作及确认信息");
        var existing = journal.find(key);
        if (existing != null) {
            if (existing.path("User").asText().equals(user)
                    && existing.path("Action").asText().equals(action)
                    && existing.path("Preview").asText().equals(preview)
                    && existing.path("Before").asText().equals(image)
                    && existing.path("Previous").asText().equals(previous)) return existing;
            throw new Failure(409, "任务编号已使用");
        }
        idle();
        var p = previews.get(user);
        boolean deploy = action.equals("DEPLOY");
        if (deploy
                && (!valid(p, preview)
                        || !p.path("Approved").asBoolean()
                        || !p.path("Ready").asBoolean()
                        || !p.path("Error").asText().isEmpty()
                        || (p.path("Risk").asBoolean()
                                && !(in.path("ack").isBoolean() && in.path("ack").asBoolean()))
                        || !image.equals(p.path("Image").asText())))
            throw new Failure(409, "比较已失效或目标未批准");
        String branch = deploy ? p.path("Branch").asText() : "";
        var proc = host.lock(key, action, branch, image, previous);
        try {
            var app = host.app();
            if (!app.Image().equals(image) || (deploy && !"healthy".equals(app.Health())))
                throw new Failure(409, "服务状态或版本已变化，请刷新");
            String revision = app.Revision();
            if (deploy) {
                space();
                revision = p.path("Target").asText();
            }
            if (action.equals("ROLLBACK")) {
                if (previous.isEmpty() || !previous.equals(app.Previous()))
                    throw new Failure(409, "上一健康版本无法确认");
                revision = app.PreviousRevision();
            }
            var t =
                    JSON.createObjectNode()
                            .put("ID", key)
                            .put("User", user)
                            .put("Action", action)
                            .put("Branch", branch)
                            .put("Revision", revision)
                            .put("Preview", preview)
                            .put("Before", image)
                            .put("Previous", previous)
                            .put("After", "")
                            .put("Actual", "")
                            .put("Phase", "environment")
                            .put("Result", "RUNNING")
                            .put("Start", Instant.now().toString())
                            .put("End", "");
            journal.start(t);
            busy = true;
            worker.execute(() -> execute(proc, t.deepCopy()));
            return t;
        } catch (Exception ex) {
            proc.close();
            throw ex;
        }
    }

    private void execute(Host.Release proc, ObjectNode t) {
        String id = t.path("ID").asText(),
                action = t.path("Action").asText(),
                revision = t.path("Revision").asText(),
                before = t.path("Before").asText();
        t.put("Phase", "source-update").put("Result", "FAILED");
        try (proc) {
            String head = source.prepare(action, t.path("Branch").asText(), revision);
            t.put("Result", "UNKNOWN");
            int exit = proc.execute(head);
            var fields = journal.update(t);
            var app = host.app();
            t.put("After", app.Image()).put("Actual", app.Revision());
            boolean original = app.Image().equals(before), healthy = "healthy".equals(app.Health());
            if (exit == 0 && healthy && revision.equals(app.Revision())) {
                if ("SKIPPED".equals(fields.get("status")) && original) {
                    t.put("Result", "SKIPPED");
                    return;
                }
                String expected =
                        switch (action) {
                            case "RESTART" -> before;
                            case "ROLLBACK" -> t.path("Previous").asText();
                            default ->
                                    Host.env(
                                                    cfg.Base(),
                                                    "logs/releases/web-" + id + "/build-result.env")
                                            .get("imageId");
                        };
                if ("SUCCESS".equals(fields.get("status")) && app.Image().equals(expected)) {
                    t.put("Result", "SUCCESS");
                    return;
                }
            }
            if (original && healthy)
                t.put(
                        "Result",
                        "upgrade-failed".equals(t.path("Phase").asText())
                                ? "ORIGINAL_HEALTHY"
                                : "FAILED");
        } catch (Exception e) {
            LOG.warning("Task " + id + " failed: " + e.getClass().getSimpleName());
        } finally {
            t.put("End", Instant.now().toString());
            try {
                journal.finish(t);
            } catch (IOException e) {
                LOG.severe("Cannot record task " + id);
            } finally {
                busy = false;
            }
        }
    }
}
