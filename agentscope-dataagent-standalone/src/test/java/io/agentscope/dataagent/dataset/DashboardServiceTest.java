package io.agentscope.dataagent.dataset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.dataagent.web.persistence.jpa.DatasetGroupEntity;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DashboardServiceTest {
    @TempDir Path home;
    private final KnowledgeBaseAccessService access = mock(KnowledgeBaseAccessService.class);
    private final WrenQueryAccess query = mock(WrenQueryAccess.class);
    private final WrenPublishedProject projects = mock(WrenPublishedProject.class);
    private final WrenCli cli = mock(WrenCli.class);
    private final DatasetGroupEntity group = new DatasetGroupEntity("group", "alice", "销售", "");
    private final List<List<String>> commands = new ArrayList<>();
    private DashboardService service;
    private WrenProperties props;
    private static final String FIRST =
            "<html><body><script>dataagent.query('SELECT 1')</script>第一版</body></html>";

    @BeforeEach
    void setup() throws Exception {
        group.setMdlVersion(1);
        when(query.resolve(any(), eq("group"))).thenReturn(group);
        when(access.requireQuery("alice", "group")).thenReturn(group);
        when(access.requireQuery("bob", "group")).thenReturn(group);
        when(access.role("alice", group)).thenReturn(KnowledgeBaseAccessService.Role.MANAGE);
        when(access.role("bob", group)).thenReturn(KnowledgeBaseAccessService.Role.QUERY);
        when(access.requireManage("alice", "group")).thenReturn(group);
        when(access.requireManage("bob", "group"))
                .thenThrow(new DatasetException("需要知识库管理权限", 403));
        Path published = home.resolve("published");
        Files.createDirectories(published.resolve("target"));
        Files.writeString(published.resolve("target/mdl.json"), "{\"models\":[]}");
        Files.writeString(published.resolve("wren_project.yml"), "name: test\n");
        when(projects.publishedRoot("group")).thenReturn(published);
        when(projects.locked(eq("group"), any()))
                .thenAnswer(call -> ((Supplier<?>) call.getArgument(1)).get());
        when(cli.run(any(), any(), anyList()))
                .thenAnswer(
                        call -> {
                            commands.add(List.copyOf(call.getArgument(2)));
                            return new WrenCli.Result(0, "official success");
                        });
        props = new WrenProperties("wren", home.resolve("mdl").toString(), "test", "mysql", 10);
        service = new DashboardService(props, access, query, projects, cli);
    }

    private RuntimeContext context(String user, String id) {
        var c = DashboardService.context(user, "group");
        c.put(DashboardTurn.class, new DashboardTurn(id));
        return c;
    }

    private void write(String id, String html) {
        service.withWorkspace(
                context("alice", id),
                w -> {
                    try {
                        Files.writeString(service.file(w, "apps/dashboard/index.html", true), html);
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                    return null;
                });
    }

    @Test
    void undoRestoresVerifiedPageAfterRestartWithoutChangingPublishedVersionOrMetadata() {
        var board = service.create("alice", "group", "销售");
        write(board.id(), FIRST);
        service.genbi(context("alice", board.id()), "verify", null);
        var before = service.get("alice", board.id(), true);
        service.publish("alice", board.id(), before.revision());
        var saved = service.checkpoint("alice", board.id(), before.revision(), () -> {});
        write(board.id(), FIRST.replace("第一版", "改动后"));
        var changed = service.get("alice", board.id(), true);
        service.updateMetadata("alice", board.id(), "修改后的名称", "说明", changed.updatedAt());
        var restarted = new DashboardService(props, access, query, projects, cli);
        var restored =
                restarted.restore(
                        "alice", board.id(), changed.revision(), saved.revision(), () -> {});
        assertThat(restored.html()).isEqualTo(FIRST);
        assertThat(restored.verified()).isTrue();
        assertThat(restored.title()).isEqualTo("修改后的名称");
        assertThat(restored.description()).isEqualTo("说明");
        assertThat(restored.publishedRevision()).isEqualTo(before.revision());
        assertThat(restarted.get("bob", board.id(), false).html()).isEqualTo(FIRST);
    }

    @Test
    void undoRejectsStaleWritersUnauthorizedUsersAndActiveAgentBeforeTouchingFiles() {
        var board = service.create("alice", "group", "销售");
        var empty = service.checkpoint("alice", board.id(), board.revision(), () -> {});
        write(board.id(), FIRST);
        var changed = service.get("alice", board.id(), true);
        assertThatThrownBy(
                        () -> service.checkpoint("alice", board.id(), empty.revision(), () -> {}))
                .hasMessageContaining("已变化");
        assertThatThrownBy(
                        () ->
                                service.restore(
                                        "alice",
                                        board.id(),
                                        empty.revision(),
                                        empty.revision(),
                                        () -> {}))
                .hasMessageContaining("已变化");
        assertThatThrownBy(
                        () ->
                                service.restore(
                                        "bob",
                                        board.id(),
                                        changed.revision(),
                                        empty.revision(),
                                        () -> {}))
                .hasMessageContaining("草稿");
        assertThatThrownBy(
                        () ->
                                service.restore(
                                        "alice",
                                        board.id(),
                                        changed.revision(),
                                        empty.revision(),
                                        () -> {
                                            throw new DatasetException("仍在生成", 409);
                                        }))
                .hasMessageContaining("仍在生成");
        when(query.resolve(any(), eq("group"))).thenThrow(new DatasetException("权限已撤销", 403));
        assertThatThrownBy(
                        () ->
                                service.restore(
                                        "alice",
                                        board.id(),
                                        changed.revision(),
                                        empty.revision(),
                                        () -> {}))
                .hasMessageContaining("权限已撤销");
        when(query.resolve(any(), eq("group"))).thenReturn(group);
        assertThat(service.get("alice", board.id(), true).html()).isEqualTo(FIRST);
        var restored =
                service.restore(
                        "alice", board.id(), changed.revision(), empty.revision(), () -> {});
        assertThat(restored.html()).isEmpty();
        assertThat(restored.verified()).isFalse();
    }

    @Test
    void undoHistoryIsBoundedAndRejectsCorruptOrIncompatibleSnapshots() throws Exception {
        var board = service.create("alice", "group", "销售");
        for (int i = 0; i < 12; i++) {
            write(board.id(), FIRST + i);
            service.checkpoint(
                    "alice",
                    board.id(),
                    service.get("alice", board.id(), true).revision(),
                    () -> {});
        }
        Path history =
                props.mdlRoot().resolve("dashboards").resolve(board.id()).resolve("draft-history");
        try (var files = Files.list(history)) {
            assertThat(files.filter(p -> p.toString().endsWith(".html")).count()).isEqualTo(10);
        }
        var current = service.get("alice", board.id(), true);
        Files.writeString(history.resolve(current.revision() + ".html"), "corrupt");
        assertThatThrownBy(
                        () ->
                                service.restore(
                                        "alice",
                                        board.id(),
                                        current.revision(),
                                        current.revision(),
                                        () -> {}))
                .hasMessageContaining("不一致");
        service.checkpoint("alice", board.id(), current.revision(), () -> {});
        group.setMdlVersion(2);
        assertThat(
                        service.restore(
                                        "alice",
                                        board.id(),
                                        current.revision(),
                                        current.revision(),
                                        () -> {})
                                .fileCheck()
                                .status())
                .isEqualTo("MODEL_CHANGED");
        assertThat(service.get("alice", board.id(), true).html()).isEqualTo(current.html());
        assertThatThrownBy(
                        () ->
                                service.restore(
                                        "alice",
                                        board.id(),
                                        current.revision(),
                                        "../../secret",
                                        () -> {}))
                .hasMessageContaining("不存在");
        service.delete("alice", board.id(), () -> {}, path -> {});
        assertThat(Files.exists(history)).isFalse();
    }

    @Test
    void syncReplacesBothModelsAndInvalidatesHistoryWithoutChangingLivePage() throws Exception {
        Path pub = home.resolve("published");
        Files.createDirectories(pub.resolve("models"));
        Files.writeString(pub.resolve("models/old.yml"), "old");
        var board = service.create("alice", "group", "old");
        String id = board.id();
        write(id, FIRST);
        String rev = service.get("alice", id, true).revision();
        service.publish("alice", id, rev);
        service.checkpoint("alice", id, rev, () -> {});
        write(id, FIRST + "draft");
        var draft = service.get("alice", id, true);
        group.setMdlVersion(2);
        Files.delete(pub.resolve("models/old.yml"));
        Files.delete(pub.resolve("target/mdl.json"));
        assertThatThrownBy(() -> service.syncModel("alice", id, draft.revision(), () -> {}))
                .hasMessageContaining("尚无");
        assertThat(service.get("alice", id, true).html()).isEqualTo(FIRST + "draft");
        Files.writeString(pub.resolve("target/mdl.json"), "new");
        assertThatThrownBy(() -> service.syncModel("bob", id, draft.revision(), () -> {}))
                .hasMessageContaining("无法访问");
        assertThatThrownBy(() -> service.duplicate("alice", id, rev, "copy", () -> {}))
                .hasMessageContaining("变化");
        var copy = service.duplicate("alice", id, draft.revision(), "copy", () -> {});
        assertThat(copy.publishedRevision()).isNull();
        assertThat(copy.html()).isEqualTo(draft.html());
        var synced = service.syncModel("alice", id, draft.revision(), () -> {});
        assertThat(synced.verified()).isFalse();
        Path root = home.resolve("mdl/dashboards").resolve(id);
        assertThat(root.resolve("project/models/old.yml")).doesNotExist();
        assertThat(root.resolve("project/apps/dashboard/mdl.json")).hasContent("new");
        assertThat(root.resolve("project/target/mdl.json")).hasContent("new");
        assertThat(root.resolve("draft-history/" + rev + ".verified")).doesNotExist();
        var restored = service.restorePublished("alice", id, draft.revision(), rev, () -> {});
        assertThat(restored.html()).isEqualTo(FIRST);
        assertThat(restored.fileCheck().edit().reset()).isTrue();
        assertThat(restored.verified()).isFalse();
        assertThat(service.restore("alice", id, rev, draft.revision(), () -> {}).html())
                .isEqualTo(draft.html());
        assertThat(service.get("alice", id, false).html()).isEqualTo(FIRST);
    }

    @Test
    void trialUsesLiveGatesAndRechecksScopeEvenWithCachedSamples() {
        var board = service.create("alice", "group", "trial");
        var gateway = mock(io.agentscope.dataagent.runtime.wren.WrenQueryGateway.class);
        var windows = mock(FactQueryWindowPolicy.class);
        var queries =
                new io.agentscope.dataagent.tools.data.DashboardQueryService(
                        service, query, gateway, windows);
        var context = context("alice", board.id());
        String sql = "SELECT x FROM sales";
        var args = java.util.Map.<String, Object>of("sql", sql, "limit", 5);
        when(gateway.callAuthorized(eq("group"), eq("run_sql"), eq(args), any()))
                .thenAnswer(
                        call -> {
                            ((Runnable) call.getArgument(3)).run();
                            return new io.agentscope.dataagent.runtime.wren.WrenQueryGateway
                                    .WrenCallResult(true, "{\"columns\":[\"x\"],\"rows\":[[12]]}");
                        });
        assertThat(queries.sample(context, sql)).contains("12");
        assertThat(queries.sample(context, sql)).contains("12");
        org.mockito.Mockito.verify(gateway)
                .callAuthorized(eq("group"), eq("run_sql"), eq(args), any());
        org.mockito.Mockito.verify(windows, org.mockito.Mockito.times(2))
                .requireAllowed(any(), eq("group"), eq(sql), eq("run_sql"));
        assertThatThrownBy(() -> queries.sample(context("bob", board.id()), sql))
                .hasMessageContaining("无法访问");
        assertThatThrownBy(() -> queries.sample(context, "DELETE FROM sales"))
                .isInstanceOf(DatasetException.class);
        group.setMdlVersion(2);
        assertThatThrownBy(() -> queries.sample(context, sql)).hasMessageContaining("同步");
    }

    @Test
    void standaloneCheckRequiresDraftAccessAndCannotApproveAChangedPage() throws Exception {
        var board = service.create("alice", "group", "销售");
        write(board.id(), FIRST);
        var before = service.get("alice", board.id(), true);
        assertThatThrownBy(
                        () ->
                                service.checkIdleDraft(
                                        "bob", board.id(), before.revision(), () -> {}))
                .hasMessageContaining("草稿");
        when(cli.run(any(), any(), eq(List.of("genbi", "verify", "dashboard"))))
                .thenAnswer(
                        call -> {
                            Path project = call.getArgument(0);
                            Files.writeString(
                                    project.resolve("apps/dashboard/index.html"),
                                    FIRST.replace("第一版", "并发改动"));
                            return new WrenCli.Result(0, "ok");
                        });
        assertThatThrownBy(
                        () ->
                                service.checkIdleDraft(
                                        "alice", board.id(), before.revision(), () -> {}))
                .hasMessageContaining("检查期间草稿已变化");
        var latest = service.get("alice", board.id(), true);
        assertThat(latest.fileCheck().status()).isEqualTo("STALE");
        assertThat(latest.verified()).isFalse();
        assertThat(latest.publishedRevision()).isNull();
    }

    @Test
    void helperBasedPageCanUseScopedQueriesWithoutTheLegacyQueryLiteral() {
        var board = service.create("alice", "group", "销售");
        write(
                board.id(),
                "<html><script>dataagent.panel({load:({query})=>query('SELECT"
                        + " 1')})</script></html>");
        assertThat(service.genbi(context("alice", board.id()), "verify", null)).contains("文件检查");
        assertThat(service.get("alice", board.id(), true).verified()).isTrue();
    }

    @Test
    void privateDraftPublishesAnImmutableRevisionAndSurvivesRestart() {
        var draft = service.create("alice", "group", "销售概览");
        assertThat(service.list("bob")).isEmpty();
        assertThatThrownBy(() -> service.get("bob", draft.id(), true)).hasMessageContaining("草稿");
        write(draft.id(), FIRST);
        var before = service.get("alice", draft.id(), true);
        service.genbi(context("alice", draft.id()), "build", "生成销售概览");
        service.genbi(context("alice", draft.id()), "verify", null);
        assertThat(service.get("alice", draft.id(), true).verified()).isTrue();
        service.publish("alice", draft.id(), before.revision());
        assertThat(service.get("bob", draft.id(), false).html()).isEqualTo(FIRST);
        write(draft.id(), FIRST.replace("第一版", "第二版"));
        assertThat(service.get("alice", draft.id(), true).verified()).isFalse();
        assertThat(service.get("bob", draft.id(), false).html()).isEqualTo(FIRST);
        assertThatThrownBy(() -> service.publish("alice", draft.id(), before.revision()))
                .hasMessageContaining("草稿已变化");
        var restarted = new DashboardService(props, access, query, projects, cli);
        assertThat(restarted.get("bob", draft.id(), false).html()).isEqualTo(FIRST);
        assertThat(commands)
                .contains(
                        List.of(
                                "genbi",
                                "build",
                                "dashboard",
                                "--prompt",
                                "生成销售概览",
                                "--data-mode",
                                "live"),
                        List.of("genbi", "verify", "dashboard"));
    }

    @Test
    void libraryOwnershipDoesNotConfuseKnowledgeManagersWithCreators() {
        var own = service.create("bob", "group", "成员创建的看板");
        assertThat(own.owned()).isTrue();
        assertThat(own.canPublish()).isFalse();
        var ownerList = service.list("bob");
        assertThat(ownerList).hasSize(1);
        assertThat(ownerList.get(0).owned()).isTrue();
        assertThat(ownerList.get(0).html()).isNull();
        var managerList = service.list("alice");
        assertThat(managerList).hasSize(1);
        assertThat(managerList.get(0).owned()).isFalse();
        assertThat(managerList.get(0).canEdit()).isTrue();
        assertThat(managerList.get(0).canPublish()).isTrue();
    }

    @Test
    void deleteRemovesAllRevisionsAndProjectButNeverOtherAssets() throws Exception {
        var board = service.create("alice", "group", "删除验收");
        var other = service.create("alice", "group", "保留");
        write(board.id(), FIRST);
        service.genbi(context("alice", board.id()), "verify", null);
        service.publish("alice", board.id(), service.get("alice", board.id(), true).revision());
        Path directory = props.mdlRoot().resolve("dashboards").resolve(board.id());
        Files.writeString(directory.resolve("leftover.tmp"), "private");
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        assertThatThrownBy(
                        () ->
                                service.delete(
                                        "bob", board.id(), () -> {}, p -> calls.incrementAndGet()))
                .hasMessageContaining("无法删除");
        assertThat(calls.get()).isZero();
        service.delete("alice", board.id(), () -> {}, p -> calls.incrementAndGet());
        assertThat(calls.get()).isEqualTo(1);
        assertThat(directory).doesNotExist();
        assertThat(service.get("alice", other.id(), true).id()).isEqualTo(other.id());
        assertThat(home.resolve("published/target/mdl.json")).exists();
    }

    @Test
    void incompleteDeletionBlocksAllWorkAndSurvivesRestartForRetry() {
        var board = service.create("alice", "group", "待清理");
        write(board.id(), FIRST);
        assertThatThrownBy(
                        () ->
                                service.delete(
                                        "alice",
                                        board.id(),
                                        () -> {},
                                        p -> {
                                            throw new DatasetException("附件存储不可用", 503);
                                        }))
                .hasMessageContaining("不可用");
        assertThat(service.list("alice").get(0).deletionPending()).isTrue();
        assertThatThrownBy(() -> service.get("alice", board.id(), true))
                .hasMessageContaining("正在清理");
        assertThatThrownBy(() -> service.genbi(context("alice", board.id()), "build", "生成"))
                .hasMessageContaining("正在清理");
        assertThatThrownBy(() -> service.publish("alice", board.id(), "old"))
                .hasMessageContaining("正在清理");
        assertThatThrownBy(() -> service.queryGroup("alice", board.id(), true, "old"))
                .hasMessageContaining("正在清理");
        var restarted = new DashboardService(props, access, query, projects, cli);
        restarted.delete("alice", board.id(), () -> {}, p -> {});
        assertThat(restarted.list("alice")).isEmpty();
    }

    @Test
    void activeOrRevokedDeletionNeverCreatesATombstone() {
        var board = service.create("alice", "group", "保留");
        assertThatThrownBy(
                        () ->
                                service.delete(
                                        "alice",
                                        board.id(),
                                        () -> {
                                            throw new DatasetException("仍在生成", 409);
                                        },
                                        p -> {}))
                .hasMessageContaining("仍在生成");
        assertThat(service.get("alice", board.id(), true).deletionPending()).isFalse();
        assertThatThrownBy(
                        () ->
                                service.delete(
                                        "alice",
                                        board.id(),
                                        () -> {
                                            when(access.requireQuery("alice", "group"))
                                                    .thenThrow(new DatasetException("未授权", 404));
                                        },
                                        p -> {}))
                .hasMessageContaining("未授权");
        assertThat(
                        props.mdlRoot()
                                .resolve("dashboards")
                                .resolve(board.id())
                                .resolve("deleting.flag"))
                .doesNotExist();
    }

    @Test
    void deletionRejectsLinkedChildrenBeforeAnyCleanup() throws Exception {
        var board = service.create("alice", "group", "路径安全");
        Path outside = Files.createDirectories(home.resolve("outside"));
        Files.writeString(outside.resolve("keep.txt"), "keep");
        Path link = props.mdlRoot().resolve("dashboards").resolve(board.id()).resolve("redirect");
        try {
            Files.createSymbolicLink(link, outside);
        } catch (java.io.IOException | UnsupportedOperationException e) {
            org.junit.jupiter.api.Assumptions.abort("Symbolic links unavailable on this host");
        }
        var cleaned = new java.util.concurrent.atomic.AtomicBoolean();
        assertThatThrownBy(
                        () -> service.delete("alice", board.id(), () -> {}, p -> cleaned.set(true)))
                .hasMessageContaining("符号链接");
        assertThat(cleaned.get()).isFalse();
        assertThat(outside.resolve("keep.txt")).hasContent("keep");
    }

    @Test
    void invocationCannotSelectAnotherScopeOrWriteOutsideTheSingleHtml() {
        var draft = service.create("alice", "group", null);
        var c = context("alice", draft.id());
        c.put(DatasetScope.class, new DatasetScope("alice", List.of("other")));
        assertThatThrownBy(() -> service.genbi(c, "build", "看板")).hasMessageContaining("不匹配");
        assertThatThrownBy(() -> service.genbi(RuntimeContext.empty(), "build", "看板"))
                .hasMessageContaining("工作台");
        for (String path :
                List.of(
                        "../asset.json",
                        "/C:/secret",
                        "apps/dashboard/../../asset.json",
                        "target/mdl.json",
                        ".wren/apps.yml",
                        "apps/dashboard/mdl.json"))
            assertThatThrownBy(
                            () ->
                                    service.withWorkspace(
                                            context("alice", draft.id()),
                                            w -> service.file(w, path, true)))
                    .isInstanceOf(DatasetException.class);
        assertThatThrownBy(() -> service.genbi(context("alice", draft.id()), "deploy", "看板"))
                .hasMessageContaining("仅开放");
        assertThatThrownBy(() -> service.genbi(context("alice", draft.id()), "verify", null))
                .hasMessageContaining("完整 HTML");
    }

    @Test
    void queryAndPublicationRecheckRevokedRightsAndOldRevisions() {
        var draft = service.create("bob", "group", "成员草稿");
        assertThatThrownBy(() -> service.publish("bob", draft.id(), "unknown"))
                .hasMessageContaining("管理权限");
        write(draft.id(), FIRST);
        var revision = service.get("alice", draft.id(), true).revision();
        doAnswer(
                        call -> {
                            List<String> args = call.getArgument(2);
                            if (args.equals(List.of("genbi", "verify", "dashboard")))
                                when(access.requireManage("alice", "group"))
                                        .thenThrow(new DatasetException("权限已撤销", 403));
                            return new WrenCli.Result(0, "ok");
                        })
                .when(cli)
                .run(any(), any(), anyList());
        assertThatThrownBy(() -> service.publish("alice", draft.id(), revision))
                .hasMessageContaining("撤销");
        assertThat(service.get("alice", draft.id(), true).publishedRevision()).isNull();
        when(access.requireQuery("bob", "group")).thenThrow(new DatasetException("未授权", 404));
        assertThatThrownBy(() -> service.queryGroup("bob", draft.id(), true, revision))
                .hasMessageContaining("未授权");
        assertThat(service.list("bob")).isEmpty();
    }

    @Test
    void officialVerificationFailureAndChangedModelNeverPublish() {
        var draft = service.create("alice", "group", "看板");
        write(draft.id(), FIRST);
        String rev = service.get("alice", draft.id(), true).revision();
        when(cli.run(any(), any(), anyList()))
                .thenReturn(new WrenCli.Result(1, "secret scan rejected"));
        assertThatThrownBy(() -> service.publish("alice", draft.id(), rev))
                .hasMessageContaining("secret scan rejected");
        assertThat(service.get("alice", draft.id(), true).publishedRevision()).isNull();
        group.setMdlVersion(2);
        assertThatThrownBy(() -> service.genbi(context("alice", draft.id()), "verify", null))
                .hasMessageContaining("新模型");
    }

    @Test
    void metadataPersistsIndependentlyAndSurvivesPublishingAndRestart() throws Exception {
        var board = service.create("alice", "group", "经营");
        assertThat(board.createdAt()).isEqualTo(board.updatedAt());
        write(board.id(), FIRST);
        service.genbi(context("alice", board.id()), "verify", null);
        var published =
                service.publish(
                        "alice", board.id(), service.get("alice", board.id(), true).revision());
        byte[] html =
                Files.readAllBytes(
                        props.mdlRoot()
                                .resolve("dashboards")
                                .resolve(board.id())
                                .resolve("project/apps/dashboard/index.html"));
        int calls = commands.size();
        var edited =
                service.updateMetadata(
                        "alice", board.id(), " 区域经营 ", "  给区域负责人每周查看  ", published.updatedAt());
        assertThat(edited.title()).isEqualTo("区域经营");
        assertThat(edited.description()).isEqualTo("给区域负责人每周查看");
        assertThat(edited.createdAt()).isEqualTo(board.createdAt());
        assertThat(edited.revision()).isEqualTo(published.revision());
        assertThat(edited.publishedRevision()).isEqualTo(published.publishedRevision());
        assertThat(edited.verified()).isTrue();
        assertThat(commands).hasSize(calls);
        assertThat(
                        Files.readAllBytes(
                                props.mdlRoot()
                                        .resolve("dashboards")
                                        .resolve(board.id())
                                        .resolve("project/apps/dashboard/index.html")))
                .isEqualTo(html);
        var restart = new DashboardService(props, access, query, projects, cli);
        assertThat(restart.get("bob", board.id(), false).title()).isEqualTo("区域经营");
        assertThat(restart.get("bob", board.id(), false).description()).isEqualTo("给区域负责人每周查看");
        assertThat(restart.get("alice", board.id(), true).updatedAt())
                .isEqualTo(edited.updatedAt());
        var noop =
                restart.updateMetadata(
                        "alice",
                        board.id(),
                        edited.title(),
                        edited.description(),
                        edited.updatedAt());
        assertThat(noop.updatedAt()).isEqualTo(edited.updatedAt());
        write(board.id(), FIRST.replace("第一版", "第二版"));
        var next =
                restart.publish(
                        "alice", board.id(), restart.get("alice", board.id(), true).revision());
        assertThat(next.description()).isEqualTo(edited.description());
        assertThat(next.createdAt()).isEqualTo(board.createdAt());
    }

    @Test
    void legacyMetadataHasUnknownCreationTimeAndRemainsCompatible() throws Exception {
        var board = service.create("alice", "group", "旧看板");
        Path file = props.mdlRoot().resolve("dashboards").resolve(board.id()).resolve("asset.json");
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        var tree =
                (com.fasterxml.jackson.databind.node.ObjectNode)
                        json.readTree(Files.readString(file));
        tree.remove("description");
        tree.remove("createdAt");
        Files.writeString(file, tree.toString());
        var legacy = service.get("alice", board.id(), true);
        assertThat(legacy.createdAt()).isNull();
        var edited =
                service.updateMetadata("alice", board.id(), "旧看板新名称", null, legacy.updatedAt());
        assertThat(edited.createdAt()).isNull();
        assertThat(edited.description()).isEmpty();
        assertThat(service.list("alice").get(0).title()).isEqualTo("旧看板新名称");
    }

    @Test
    void metadataRejectsStaleWritesInvalidFieldsAndReadOnlyOrRevokedAccess() {
        var board = service.create("alice", "group", "原名称");
        assertThatThrownBy(
                        () ->
                                service.updateMetadata(
                                        "bob", board.id(), "盗改", "", board.updatedAt()))
                .hasMessageContaining("无法编辑");
        assertThatThrownBy(
                        () ->
                                service.updateMetadata(
                                        "alice", board.id(), "", "", board.updatedAt()))
                .hasMessageContaining("名称");
        assertThatThrownBy(
                        () ->
                                service.updateMetadata(
                                        "alice", board.id(), "x".repeat(81), "", board.updatedAt()))
                .hasMessageContaining("80");
        assertThatThrownBy(
                        () ->
                                service.updateMetadata(
                                        "alice", board.id(), "多行\n名称", "", board.updatedAt()))
                .hasMessageContaining("控制字符");
        assertThatThrownBy(
                        () ->
                                service.updateMetadata(
                                        "alice",
                                        board.id(),
                                        "名称",
                                        "x".repeat(501),
                                        board.updatedAt()))
                .hasMessageContaining("500");
        var next = service.updateMetadata("alice", board.id(), "新名称", "说明", board.updatedAt());
        assertThatThrownBy(
                        () ->
                                service.updateMetadata(
                                        "alice", board.id(), "覆盖", "", board.updatedAt()))
                .hasMessageContaining("已变化");
        assertThatThrownBy(() -> service.updateMetadata("alice", board.id(), "覆盖", "", null))
                .hasMessageContaining("已变化");
        when(access.requireQuery("alice", "group")).thenThrow(new DatasetException("权限撤销", 404));
        assertThatThrownBy(
                        () ->
                                service.updateMetadata(
                                        "alice", board.id(), "覆盖", "", next.updatedAt()))
                .hasMessageContaining("撤销");
    }

    @Test
    void sharedCreatorAndManagerMayEditButRecheckBeforeCommit() throws Exception {
        var board = service.create("bob", "group", "成员创建");
        var owned = service.updateMetadata("bob", board.id(), "成员改名", "说明", board.updatedAt());
        var managed = service.updateMetadata("alice", board.id(), "管理者改名", "说明", owned.updatedAt());
        when(access.requireQuery("alice", "group"))
                .thenReturn(group)
                .thenThrow(new DatasetException("权限撤销", 404));
        assertThatThrownBy(
                        () ->
                                service.updateMetadata(
                                        "alice", board.id(), "不应保存", "", managed.updatedAt()))
                .hasMessageContaining("撤销");
        assertThat(service.get("bob", board.id(), true).title()).isEqualTo("管理者改名");
        Files.writeString(
                props.mdlRoot().resolve("dashboards").resolve(board.id()).resolve("deleting.flag"),
                "pending");
        assertThatThrownBy(
                        () ->
                                service.updateMetadata(
                                        "bob", board.id(), "清理中改名", "", managed.updatedAt()))
                .hasMessageContaining("清理");
    }

    @Test
    void creationStoresDescriptionAndAllowsIndependentSameNamedAssets() {
        var first = service.create("alice", "group", "销售概览", " 每周区域分析 ");
        var second = service.create("alice", "group", "销售概览", null);
        assertThat(first.id()).isNotEqualTo(second.id());
        assertThat(first.title()).isEqualTo(second.title());
        assertThat(first.description()).isEqualTo("每周区域分析");
        assertThat(second.description()).isEmpty();
        var restart = new DashboardService(props, access, query, projects, cli);
        assertThat(restart.get("alice", first.id(), true).description()).isEqualTo("每周区域分析");
        assertThat(restart.list("alice")).hasSize(2);
    }

    @Test
    void invalidCreationFieldsNeverLeaveAnAssetDirectory() {
        assertThatThrownBy(() -> service.create("alice", "group", "名称", "x".repeat(501)))
                .hasMessageContaining("500");
        assertThatThrownBy(() -> service.create("alice", "group", " ", ""))
                .hasMessageContaining("名称");
        assertThatThrownBy(() -> service.create("alice", "group", "x".repeat(81), ""))
                .hasMessageContaining("80");
        assertThatThrownBy(() -> service.create("alice", "group", "多行\n名称", ""))
                .hasMessageContaining("控制字符");
        assertThat(Files.exists(props.mdlRoot().resolve("dashboards"))).isFalse();
    }
}
