package io.agentscope.dataagent.deployer;

import static io.agentscope.dataagent.deployer.Settings.*;
import static org.junit.jupiter.api.Assertions.*;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

class ReleaseTest {
    @TempDir Path root;
    private Settings config;
    private LogReader logs;
    private Path questions;

    @BeforeEach
    void setup() throws Exception {
        config = settings(List.of(MAIN, "feature/*"));
        logs = new LogReader(config, new Host(config));
        questions = Files.createDirectory(root.resolve("logs")).resolve("LLM.log");
    }

    private Settings settings(List<String> branches) {
        return new Settings(
                "127.0.0.1:18090",
                root.resolve("secret"),
                root,
                root,
                ".",
                root,
                root,
                root,
                root,
                Set.of("alice", "bob", "carol"),
                branches,
                false,
                1);
    }

    @Test
    void rawPagesRoundTrip() throws Exception {
        String data =
                " \r\n\tselect user, password from example\n\n\tat test\nCaused by: test\n"
                                .repeat(5000)
                        + "🧑汉字".repeat(40000)
                        + "\n  ";
        Files.writeString(questions, data);
        var in = JSON.createObjectNode().put("stream", "question");
        var all = new StringBuilder();
        int count = 0;
        for (; ; ) {
            var result = logs.read(in);
            assertTrue(result.path("available").asBoolean());
            String part = result.path("text").asText();
            assertTrue(part.getBytes(StandardCharsets.UTF_8).length <= LogReader.PAGE);
            all.insert(0, part);
            count++;
            if (result.path("before").asLong() == 0) break;
            in.put("before", result.path("before").asLong())
                    .put("fileKey", result.path("fileKey").asText());
        }
        assertTrue(count >= 3);
        assertEquals(data, all.toString());
        Files.move(questions, root.resolve("old"));
        Files.writeString(questions, "next" + data);
        assertEquals(409, assertThrows(ReleaseServer.Failure.class, () -> logs.read(in)).status);
    }

    @Test
    void fixedFilesOnly() throws Exception {
        var in = JSON.createObjectNode().put("stream", "deploy").put("id", "../../invalid");
        assertThrows(ReleaseServer.Failure.class, () -> logs.read(in));
        in.put("stream", "question");
        assertFalse(logs.read(in).path("available").asBoolean());
        Files.writeString(questions, "");
        assertTrue(logs.read(in).path("available").asBoolean());
    }

    @Test
    @org.junit.jupiter.api.condition.DisabledOnOs(org.junit.jupiter.api.condition.OS.WINDOWS)
    void ignoresSymbolicLinks() throws Exception {
        Files.createSymbolicLink(
                questions, Files.writeString(root.resolve("outside"), "not a log"));
        assertFalse(
                logs.read(JSON.createObjectNode().put("stream", "question"))
                        .path("available")
                        .asBoolean());
    }

    @Test
    void taskAndBuildFiles() throws Exception {
        String id = ReleaseServer.id();
        Path batch = Files.createDirectories(root.resolve("logs/releases/web-" + id));
        Path job = Files.createDirectories(root.resolve("jobs/123456789abc.Abc123"));
        String data = "\t[DEBUG]   raw \r\n\n";
        Files.writeString(batch.resolve("deploy.log"), data);
        Files.writeString(
                batch.resolve("build-result.env"),
                "record=" + root + "/jobs/" + job.getFileName() + "/build-result.txt\n");
        var in = JSON.createObjectNode().put("stream", "deploy").put("id", id);
        assertEquals(data, logs.read(in).path("text").asText());
        for (String stream : List.of("image-build", "build", "image-check")) {
            Files.writeString(job.resolve(stream + ".log"), data);
            assertEquals(data, logs.read(in.put("stream", stream)).path("text").asText());
        }
    }

    @Test
    void failedStartsStayWithTheirOwnWebOrSshBatch() throws Exception {
        var journal = new Journal(config);
        String web = ReleaseServer.id(),
                ssh = "20260101T120000.Abc123",
                now = Instant.now().toString();
        var task =
                JSON.createObjectNode()
                        .put("ID", web)
                        .put("Start", now)
                        .put("End", now)
                        .put("Result", "ORIGINAL_HEALTHY");
        journal.start(task);
        var file =
                Files.createDirectories(root.resolve("logs/releases/web-" + web))
                        .resolve("startup-failed.log");
        var other = Files.createDirectories(root.resolve("logs/releases/" + ssh));
        Files.writeString(other.resolve("status.env"), "status=FAILED\nphase=upgrade-failed\n");
        Files.writeString(other.resolve("startup-failed.log"), "SSH only");
        var request = JSON.createObjectNode().put("stream", "startup").put("id", web);
        assertFalse(journal.latest().has("HasStartupLog"));
        assertFalse(logs.read(request).path("available").asBoolean());
        String raw = "启动失败\n\tat Main\nCaused by: test\n";
        Files.writeString(file, raw);
        assertTrue(journal.latest().path("HasStartupLog").asBoolean());
        var items = journal.list(JSON.createObjectNode()).path("items");
        assertEquals(2, items.size());
        for (var item : items) assertTrue(item.path("HasStartupLog").asBoolean());
        assertEquals(raw, logs.read(request).path("text").asText());
        assertEquals("SSH only", logs.read(request.put("id", ssh)).path("text").asText());
        Files.delete(file);
        assertFalse(journal.latest().has("HasStartupLog"));
        assertThrows(ReleaseServer.Failure.class, () -> logs.read(request.put("id", "../" + ssh)));
    }

    @Test
    void allRemoteBranchesStillRequireValidNamesAndExplicitPoliciesRemainRestricted() {
        var all = settings(List.of("*"));
        assertTrue(all.allows("main"));
        assertTrue(all.allows("codex/architecture-phase1"));
        assertTrue(all.allows("wangchao_dev"));
        assertFalse(settings(List.of(MAIN)).allows("feature/metric-ontology"));
        assertThrows(IllegalArgumentException.class, () -> settings(List.of(MAIN, "*")));
        assertThrows(IllegalArgumentException.class, () -> settings(List.of()));
        for (String bad :
                List.of(
                        "",
                        "HEAD",
                        "*",
                        "--help",
                        ".git",
                        "a/b.lock",
                        "a//b",
                        "../main",
                        "a..b",
                        "a:b",
                        "a;cmd",
                        "a b",
                        "a\nb")) {
            assertFalse(all.allows(bad), bad);
        }
    }

    private Host gitFixture() throws Exception {
        var host = new Host(config);
        host.git("init", "-b", MAIN);
        host.git("remote", "add", "origin", ".");
        host.git(
                "-c",
                "user.name=Test",
                "-c",
                "user.email=test@example.org",
                "-c",
                "commit.gpgsign=false",
                "commit",
                "--allow-empty",
                "-m",
                "fixture");
        host.git("tag", "test-tag");
        host.git("branch", "codex/architecture-phase1");
        host.git("update-ref", "refs/remotes/origin/" + MAIN, "HEAD");
        host.git("symbolic-ref", "refs/remotes/origin/HEAD", "refs/remotes/origin/" + MAIN);
        host.git("update-ref", "refs/remotes/elsewhere/ignored", "HEAD");
        return host;
    }

    @Test
    void openingUsesOnlyTrackingRefsAndManualCheckFetchesAnUnlistedBranch() throws Exception {
        var host = gitFixture();
        var source = new Source(config, host);
        var ops = new Operations(config, host);
        String feature = "feature/not-listed";
        host.git("branch", feature);
        assertEquals(
                JSON.valueToTree(List.of(MAIN)),
                ops.branches(JSON.createObjectNode()).get("branches"));
        assertFalse(Files.exists(root.resolve(".git/FETCH_HEAD")));
        assertEquals(host.git("rev-parse", "HEAD"), source.fetchTarget(feature));
        assertEquals(
                JSON.valueToTree(List.of(MAIN, feature)), source.branches(false).get("branches"));
        assertThrows(IOException.class, () -> source.fetchTarget("codex/architecture-phase1"));
        host.git("branch", "-D", feature);
        var failure = assertThrows(Host.GitFailure.class, () -> source.fetchTarget(feature));
        assertTrue(failure.getMessage().contains("分支不存在"), failure.getMessage());
        assertEquals(
                host.git("rev-parse", "HEAD"),
                host.git("rev-parse", "refs/remotes/origin/" + feature));
    }

    private com.fasterxml.jackson.databind.node.ObjectNode refresh(Operations ops)
            throws Exception {
        var result = ops.branches(JSON.createObjectNode().put("refresh", true));
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (result.path("refreshing").asBoolean()) {
            assertTrue(System.nanoTime() < deadline, "branch refresh did not finish");
            Thread.sleep(20);
            result = ops.branches(JSON.createObjectNode().put("poll", true));
        }
        return result;
    }

    @Test
    void refreshingBranchesReflectsRemoteHeadsWithoutTagsOrExtraFetches() throws Exception {
        var all = settings(List.of("*"));
        var host = gitFixture();
        var ops = new Operations(all, host);
        assertEquals(
                JSON.valueToTree(List.of(MAIN, "codex/architecture-phase1")),
                refresh(ops).get("branches"));
        host.git("branch", "feature/metric-ontology");
        host.git("branch", "-D", "codex/architecture-phase1");
        assertEquals(
                JSON.valueToTree(List.of(MAIN, "feature/metric-ontology")),
                refresh(ops).get("branches"));
        assertEquals(
                JSON.valueToTree(List.of(MAIN)),
                new Source(settings(List.of(MAIN)), host).branches(true).get("branches"));
        host.git("remote", "set-url", "origin", "unavailable");
        assertTrue(refresh(ops).has("error"));
        assertEquals(
                JSON.valueToTree(List.of(MAIN, "feature/metric-ontology")),
                ops.branches(JSON.createObjectNode()).get("branches"));
        assertFalse(Files.exists(root.resolve(".git/FETCH_HEAD")));
    }

    @Test
    void remoteErrorsAreActionableWithoutReturningGitOutput() {
        assertTrue(
                Host.gitFailure("fatal: Authentication failed for https://example")
                        .getMessage()
                        .contains("认证"));
        assertTrue(Host.gitFailure("Could not resolve host: example").getMessage().contains("DNS"));
        assertFalse(Host.gitFailure("fatal: https://example").getMessage().contains("example"));
    }

    @Test
    void branchAndReadOnlyPolicy() throws Exception {
        assertTrue(config.allows(MAIN));
        assertTrue(config.allows("feature/metric-ontology"));
        assertTrue(config.allows("feature/team/fix-1"));
        for (String bad :
                List.of(
                        "feature/",
                        "feature/../main",
                        "feature/a//b",
                        "feature/.git",
                        "feature/a.lock",
                        "feature/a:b",
                        "feature/abc;exit",
                        "other",
                        "--help")) assertFalse(config.allows(bad));
        var ops = new Operations(config, new Host(config));
        assertThrows(
                ReleaseServer.Failure.class, () -> ops.submit("alice", JSON.createObjectNode()));
        assertThrows(
                ReleaseServer.Failure.class,
                () -> ops.preview("alice", JSON.createObjectNode().put("branch", "other")));
    }

    @Test
    void enforcesHistoryBoundsAndMarksInterruptions() throws Exception {
        var list = JSON.createArrayNode();
        var now = Instant.now();
        for (int i = 0; i <= 510; i++)
            list.addObject()
                    .put("ID", "id" + i)
                    .put("Result", i == 0 ? "RUNNING" : "SUCCESS")
                    .put("End", now.minus(Duration.ofDays(i / 6)).toString());
        var file = root.resolve("history.json").toFile();
        JSON.writeValue(file, list);
        var journal = new Journal(config);
        assertEquals("INTERRUPTED", journal.latest().path("Result").asText());
        assertEquals(500, JSON.readTree(file).size());
        var entries = JSON.readTree(file);
        ((com.fasterxml.jackson.databind.node.ObjectNode) entries.get(499))
                .put("End", now.minus(Duration.ofDays(91)).toString());
        JSON.writeValue(file, entries);
        new Journal(config);
        assertEquals(499, JSON.readTree(file).size());
    }
}
