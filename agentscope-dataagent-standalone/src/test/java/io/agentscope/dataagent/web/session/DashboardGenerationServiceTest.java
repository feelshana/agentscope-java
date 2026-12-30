package io.agentscope.dataagent.web.session;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.dataagent.dataset.DashboardGeneration;
import io.agentscope.dataagent.dataset.DashboardService;
import io.agentscope.dataagent.dataset.DashboardTurn;
import io.agentscope.dataagent.dataset.KnowledgeBaseAccessService;
import io.agentscope.dataagent.dataset.WrenCli;
import io.agentscope.dataagent.dataset.WrenProperties;
import io.agentscope.dataagent.dataset.WrenPublishedProject;
import io.agentscope.dataagent.dataset.WrenQueryAccess;
import io.agentscope.dataagent.tools.data.DashboardFilesystem;
import io.agentscope.dataagent.web.persistence.jpa.DatasetGroupEntity;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;

class DashboardGenerationServiceTest {
    @Test
    void nativeAsyncEventsNeverRunJournalCompletionOnANonBlockingThread() throws Exception {
        var observed = new java.util.concurrent.atomic.AtomicReference<Boolean>();
        var emitted = new java.util.concurrent.atomic.AtomicBoolean();
        var watched = org.mockito.Mockito.spy(dashboards);
        org.mockito.Mockito.doAnswer(
                        call -> {
                            if (emitted.get())
                                observed.set(
                                        reactor.core.scheduler.Schedulers.isInNonBlockingThread());
                            return call.callRealMethod();
                        })
                .when(watched)
                .get("alice", board, true);
        service = new DashboardGenerationService(watched, deletion);
        service.start(
                "alice",
                board,
                request(null),
                (g, m) ->
                        Flux.just("{\"type\":\"done\"}")
                                .publishOn(reactor.core.scheduler.Schedulers.parallel())
                                .doOnNext(ignored -> emitted.set(true)));
        awaitTerminal();
        assertThat(observed.get()).isFalse();
    }

    @Test
    void anotherManagerStartingLaterDoesNotEraseTheOriginalUsersTerminalStatus() throws Exception {
        var first = request(null);
        service.start("alice", board, first, (g, m) -> Flux.just(ANSWER, DONE));
        awaitTerminal();
        var next = request(null);
        service.start("bob", board, next, (g, m) -> Flux.just(ANSWER, DONE));
        for (int i = 0; i < 100 && !"SUCCEEDED".equals(service.current("bob", board).status()); i++)
            Thread.sleep(10);
        assertThat(service.current("alice", board).id()).isEqualTo(first.requestId());
        assertThat(service.current("bob", board).id()).isEqualTo(next.requestId());
        assertThat(
                        service.start(
                                        "alice",
                                        board,
                                        first,
                                        (g, m) -> {
                                            throw new AssertionError("duplicate execution");
                                        })
                                .id())
                .isEqualTo(first.requestId());
    }

    @TempDir Path home;
    DashboardService dashboards;
    DashboardGenerationService service;
    DashboardDeletionService deletion = mock(DashboardDeletionService.class);
    WrenCli cli = mock(WrenCli.class);
    String board;

    @BeforeEach
    void setup() throws Exception {
        var access = mock(KnowledgeBaseAccessService.class);
        var query = mock(WrenQueryAccess.class);
        var projects = mock(WrenPublishedProject.class);
        var group = new DatasetGroupEntity("g", "alice", "销售", "");
        group.setMdlVersion(1);
        when(access.requireQuery(any(), eq("g"))).thenReturn(group);
        when(access.role(any(), eq(group))).thenReturn(KnowledgeBaseAccessService.Role.MANAGE);
        when(query.resolve(any(), eq("g"))).thenReturn(group);
        Path published = home.resolve("published");
        Files.createDirectories(published.resolve("target"));
        Files.writeString(published.resolve("target/mdl.json"), "{\"models\":[]}");
        Files.writeString(published.resolve("wren_project.yml"), "name: test\n");
        when(projects.publishedRoot("g")).thenReturn(published);
        when(projects.locked(eq("g"), any()))
                .thenAnswer(call -> ((Supplier<?>) call.getArgument(1)).get());
        when(cli.run(any(), any(), anyList())).thenReturn(new WrenCli.Result(0, "ok"));
        dashboards =
                new DashboardService(
                        new WrenProperties(
                                "wren", home.resolve("mdl").toString(), "test", "mysql", 10),
                        access,
                        query,
                        projects,
                        cli);
        board = dashboards.create("alice", "g", "看板").id();
        service = new DashboardGenerationService(dashboards, deletion);
    }

    @AfterEach
    void close() {
        service.close();
    }

    DashboardGenerationService.Request request(String parent) {
        return new DashboardGenerationService.Request(
                UUID.randomUUID().toString(),
                dashboards.get("alice", board, true).revision(),
                "生成看板",
                parent);
    }

    DashboardGenerationService.View awaitTerminal() throws Exception {
        for (int i = 0; i < 200; i++) {
            var view = service.current("alice", board);
            if (view != null
                    && !java.util.List.of("RUNNING", "QUEUED", "CHECKING").contains(view.status()))
                return view;
            Thread.sleep(10);
        }
        throw new AssertionError("task did not terminate");
    }

    @Test
    void changedPageWithoutToolVerificationIsCheckedAfterDoneAndProgressRemainsReadable()
            throws Exception {
        var entered = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        when(cli.run(any(), any(), eq(java.util.List.of("genbi", "verify", "dashboard"))))
                .thenAnswer(
                        call -> {
                            entered.countDown();
                            if (!release.await(5, java.util.concurrent.TimeUnit.SECONDS))
                                throw new AssertionError("check timed out");
                            return new WrenCli.Result(0, "ok");
                        });
        var source = Sinks.many().unicast().<String>onBackpressureBuffer();
        var task = service.start("alice", board, request(null), (g, m) -> source.asFlux());
        Files.writeString(
                home.resolve("mdl/dashboards")
                        .resolve(board)
                        .resolve("project/apps/dashboard/index.html"),
                "<html>dataagent.query()</html>");
        source.tryEmitNext("{\"type\":\"done\"}");
        source.tryEmitComplete();
        try {
            assertThat(entered.await(2, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            assertThat(service.current("alice", board).status()).isEqualTo("CHECKING");
            var draft = dashboards.get("alice", board, true);
            assertThat(draft.fileCheck().status()).isEqualTo("CHECKING");
            assertThat(
                            dashboards
                                    .checkIdleDraft("alice", board, draft.revision(), () -> {})
                                    .fileCheck()
                                    .status())
                    .isEqualTo("CHECKING");
            assertThatThrownBy(() -> service.stop("alice", board, task.id()))
                    .hasMessageContaining("文件检查");
            assertThatThrownBy(() -> dashboards.publish("alice", board, draft.revision()))
                    .hasMessageContaining("检查");
        } finally {
            release.countDown();
        }
        assertThat(awaitTerminal().status()).isEqualTo("SUCCEEDED");
        var draft = dashboards.get("alice", board, true);
        assertThat(draft.verified()).isTrue();
        assertThat(draft.publishedRevision()).isNull();
        org.mockito.Mockito.verify(cli)
                .run(any(), any(), eq(java.util.List.of("genbi", "verify", "dashboard")));
    }

    @Test
    void failedCheckPreservesDraftAndCanBeRetriedWithoutGeneratingOrPublishing() throws Exception {
        var verifyArgs = java.util.List.of("genbi", "verify", "dashboard");
        when(cli.run(any(), any(), eq(verifyArgs)))
                .thenReturn(new WrenCli.Result(1, "文件格式错误"), new WrenCli.Result(0, "ok"));
        var source = Sinks.many().unicast().<String>onBackpressureBuffer();
        var initial = request(null);
        service.start("alice", board, initial, (g, m) -> source.asFlux());
        Path page =
                home.resolve("mdl/dashboards")
                        .resolve(board)
                        .resolve("project/apps/dashboard/index.html");
        Files.writeString(page, "<html>dataagent.query()</html>");
        source.tryEmitNext("{\"type\":\"done\"}");
        source.tryEmitComplete();
        assertThat(awaitTerminal().status()).isEqualTo("CHECK_FAILED");
        var draft = dashboards.get("alice", board, true);
        assertThat(draft.fileCheck().error()).contains("文件格式错误");
        assertThatThrownBy(
                        () ->
                                dashboards.checkIdleDraft(
                                        "alice", board, initial.revision(), () -> {}))
                .hasMessageContaining("已变化");
        assertThat(dashboards.checkIdleDraft("alice", board, draft.revision(), () -> {}).verified())
                .isTrue();
        assertThat(dashboards.get("alice", board, true).publishedRevision()).isNull();
        Files.writeString(page, "<html>dataagent.query() updated</html>");
        assertThat(dashboards.get("alice", board, true).fileCheck().status()).isEqualTo("STALE");
    }

    @Test
    void onlyTheFinalHtmlRevisionCanSatisfyTheCompletionCheck() throws Exception {
        var path =
                home.resolve("mdl/dashboards")
                        .resolve(board)
                        .resolve("project/apps/dashboard/index.html");
        var verifyArgs = java.util.List.of("genbi", "verify", "dashboard");
        for (int round = 1; round <= 2; round++) {
            var source = Sinks.many().unicast().<String>onBackpressureBuffer();
            var task = service.start("alice", board, request(null), (g, m) -> source.asFlux());
            var context = DashboardService.context("alice", "g");
            context.put(
                    io.agentscope.dataagent.dataset.DashboardTurn.class,
                    new io.agentscope.dataagent.dataset.DashboardTurn(board, task.id()));
            Files.writeString(path, "<html>dataagent.query() " + round + "</html>");
            dashboards.genbi(context, "verify", null);
            if (round == 2) Files.writeString(path, "<html>dataagent.query() final</html>");
            source.tryEmitNext("{\"type\":\"done\"}");
            source.tryEmitComplete();
            assertThat(awaitTerminal().status()).isEqualTo("SUCCEEDED");
            assertThat(dashboards.get("alice", board, true).verified()).isTrue();
            org.mockito.Mockito.verify(cli, org.mockito.Mockito.times(round == 1 ? 1 : 3))
                    .run(any(), any(), eq(verifyArgs));
        }
    }

    @Test
    void idempotencyAndReadingNeverResubmitExecutionAndAnotherUserCannotReadMessages()
            throws Exception {
        var source = Sinks.many().unicast().<String>onBackpressureBuffer();
        var calls = new AtomicInteger();
        var body = request(null);
        service.start(
                "alice",
                board,
                body,
                (group, message) -> {
                    calls.incrementAndGet();
                    return source.asFlux();
                });
        for (int i = 0; i < 100 && calls.get() == 0; i++) Thread.sleep(10);
        assertThat(
                        service.start(
                                        "alice",
                                        board,
                                        body,
                                        (g, m) -> {
                                            throw new AssertionError();
                                        })
                                .id())
                .isEqualTo(body.requestId());
        for (int i = 0; i < 3; i++)
            assertThat(service.current("alice", board).id()).isEqualTo(body.requestId());
        assertThat(service.current("bob", board)).isNull();
        assertThat(service.snapshot("bob", board).busyElsewhere()).isTrue();
        assertThatThrownBy(() -> service.stop("bob", board, body.requestId()))
                .hasMessageContaining("不存在");
        assertThatThrownBy(() -> service.start("bob", board, request(null), (g, m) -> Flux.empty()))
                .hasMessageContaining("正在生成");
        assertThat(calls).hasValue(1);
        source.tryEmitNext("{\"type\":\"token\",\"data\":\"已完成\"}");
        source.tryEmitNext("{\"type\":\"done\"}");
        source.tryEmitComplete();
        assertThat(awaitTerminal().status()).isEqualTo("SUCCEEDED");
        assertThat(service.current("alice", board).answer()).isEqualTo("已完成");
        assertThat(service.snapshot("bob", board).busyElsewhere()).isFalse();
        org.mockito.Mockito.verifyNoInteractions(cli);
    }

    @Test
    void explicitStopCancelsTheNativeStreamAndActiveTaskBlocksAssetOperations() throws Exception {
        var source = Sinks.many().unicast().<String>onBackpressureBuffer();
        var cancelled = new java.util.concurrent.CountDownLatch(1);
        var body = request(null);
        service.start(
                "alice", board, body, (g, m) -> source.asFlux().doOnCancel(cancelled::countDown));
        assertThatThrownBy(() -> dashboards.delete("alice", board, () -> {}, p -> {}))
                .hasMessageContaining("仍在生成");
        assertThatThrownBy(
                        () ->
                                dashboards.restore(
                                        "alice", board, body.revision(), body.revision(), () -> {}))
                .hasMessageContaining("仍在生成");
        service.stop("alice", board, body.requestId());
        assertThat(awaitTerminal().status()).isEqualTo("CANCELLED");
        // Cancellation can precede the deferred native subscribe entirely.
        assertThat(source.currentSubscriberCount()).isZero();
        dashboards.delete("alice", board, () -> {}, p -> {});
        assertThat(Files.exists(home.resolve("mdl/dashboards").resolve(board))).isFalse();
    }

    @Test
    void nativeErrorOrIncompleteStreamNeverBecomesSuccessAndStaleRequestDoesNotStart()
            throws Exception {
        service.start(
                "alice",
                board,
                request(null),
                (g, m) -> Flux.just("{\"type\":\"error\",\"error\":\"需要日期范围\"}"));
        assertThat(awaitTerminal().status()).isEqualTo("FAILED");
        assertThat(service.current("alice", board).error()).contains("日期");
        service.start(
                "alice",
                board,
                request(null),
                (g, m) -> Flux.just("{\"type\":\"token\",\"data\":\"partial\"}"));
        assertThat(awaitTerminal().status()).isEqualTo("FAILED");
        var stale =
                new DashboardGenerationService.Request(
                        UUID.randomUUID().toString(), "stale", "生成", null);
        assertThatThrownBy(
                        () ->
                                service.start(
                                        "alice",
                                        board,
                                        stale,
                                        (g, m) -> {
                                            throw new AssertionError();
                                        }))
                .hasMessageContaining("已变化");
    }

    @Test
    void persistedOrphanIsInterruptedAfterRestartWithoutExecutingAnything() {
        var before = dashboards.get("alice", board, true);
        dashboards.withGeneration(
                "alice",
                board,
                w -> {
                    try {
                        Files.writeString(
                                w.file(),
                                new ObjectMapper()
                                        .writeValueAsString(
                                                new DashboardGeneration(
                                                        UUID.randomUUID().toString(),
                                                        "alice",
                                                        "old-process",
                                                        "RUNNING",
                                                        "检查数据",
                                                        Instant.now().toString(),
                                                        null,
                                                        before.revision(),
                                                        before.revision(),
                                                        null,
                                                        0,
                                                        "生成",
                                                        "部分回复",
                                                        null,
                                                        null,
                                                        null,
                                                        false,
                                                        false)));
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                    return null;
                });
        var recovered = service.current("alice", board);
        assertThat(recovered.status()).isEqualTo("INTERRUPTED");
        assertThat(recovered.resultRevision())
                .isEqualTo(dashboards.get("alice", board, true).revision());
        assertThat(service.current("alice", board).answer()).isEqualTo("部分回复");
    }

    private static final String BOARD_HTML =
            "<html><script>dataagent.panel({id:'pv',title:'省份',render(){draw(1)}});"
                    + "dataagent.panel({id:'other',render(){draw(2)}});</script></html>";

    private Path seedPage() throws Exception {
        return seedPage(BOARD_HTML);
    }

    private Path seedPage(String html) throws Exception {
        Path page =
                home.resolve("mdl/dashboards")
                        .resolve(board)
                        .resolve("project/apps/dashboard/index.html");
        Files.writeString(page, html);
        var base = dashboards.get("alice", board, true);
        dashboards.checkIdleDraft("alice", board, base.revision(), () -> {});
        return page;
    }

    private static final String ANSWER = "{\"type\":\"token\",\"data\":\"已完成\"}";
    private static final String DONE = "{\"type\":\"done\"}";
    private static final String EDIT = "{\"type\":\"tool_call\",\"toolName\":\"edit_file\"}";

    private DashboardGenerationService.Request inspect(String panel, String message) {
        var req = request(null);
        return new DashboardGenerationService.Request(
                req.requestId(), req.revision(), message, null, panel, true);
    }

    private DashboardGenerationService.Request target(String panel) {
        return target(panel, "只改省份");
    }

    private DashboardGenerationService.Request target(String panel, String text) {
        var req = request(null);
        return new DashboardGenerationService.Request(
                req.requestId(), req.revision(), text, null, panel);
    }

    @Test
    void inspectionIsBoundToTheRealTurnAndRejectsAllDraftMutationWithoutTakingACheckpoint()
            throws Exception {
        Path page = seedPage();
        String message =
                "本轮只读检查选中的省份分布面板。请读当前面板配置，仅回答面板 ID、当前标题和是否为分省展示，"
                        + "不修改、不写入任何文件，不查询数据，不发布。"
                        + "\n\n[DataAgent看板诊断v1]\n{\"target\":{\"id\":\"pv\",\"title\":\"修改标题\"}}";
        var source = Sinks.many().unicast().<String>onBackpressureBuffer();
        var turn = new java.util.concurrent.CompletableFuture<DashboardTurn>();
        var task =
                service.start(
                        "alice",
                        board,
                        inspect(null, message),
                        (g, m) ->
                                Flux.deferContextual(
                                        ctx -> {
                                            turn.complete(ctx.get(DashboardTurn.class));
                                            return source.asFlux();
                                        }));
        assertThat(task.readOnly()).isTrue();
        assertThat(task.panelId()).isEqualTo("pv");
        var bound = turn.get(3, java.util.concurrent.TimeUnit.SECONDS);
        assertThat(bound.dashboardId()).isEqualTo(board);
        assertThat(bound.existingDraft()).isTrue();
        assertThat(bound.readOnly()).isTrue();
        var context = DashboardService.context("alice", "g");
        context.put(DashboardTurn.class, bound);
        var fs = new DashboardFilesystem(dashboards);
        String path = "apps/dashboard/index.html";
        assertThat(fs.read(context, path, 0, 0).fileData().content())
                .contains("省份")
                .doesNotContain("other");
        // A caller cannot clear the journal's read-only guard by supplying a different turn flag.
        context.put(DashboardTurn.class, new DashboardTurn(board, task.id()));
        assertThat(fs.edit(context, path, "省份", "越界修改", false).error()).contains("仅检查");
        assertThat(fs.write(context, path, "越界写入").error()).contains("仅检查");
        for (String command : java.util.List.of("build", "verify"))
            assertThatThrownBy(() -> dashboards.genbi(context, command, "生成"))
                    .hasMessageContaining("仅检查");
        source.tryEmitNext("{\"type\":\"tool_call\",\"toolName\":\"read_file\"}");
        source.tryEmitNext(
                "{\"type\":\"tool_result\",\"toolName\":\"read_file\",\"toolResult\":\"省份\"}");
        source.tryEmitNext("{\"type\":\"token\",\"data\":\"pv，省份，分省展示\"}");
        source.tryEmitNext("{\"type\":\"done\"}");
        source.tryEmitComplete();
        var inspected = awaitTerminal();
        assertThat(inspected.status()).isEqualTo("SUCCEEDED");
        assertThat(inspected.phase()).isEqualTo("检查完成，草稿未变化");
        assertThat(inspected.answer()).isEqualTo("pv，省份，分省展示");
        assertThat(inspected.error()).isNull();
        assertThat(inspected.resultRevision()).isEqualTo(task.baseRevision());
        assertThat(Files.readString(page)).isEqualTo(BOARD_HTML);
        assertThat(dashboards.get("alice", board, true).verified()).isTrue();
        assertThat(home.resolve("mdl/dashboards").resolve(board).resolve("draft-history"))
                .doesNotExist();
        assertThatThrownBy(
                        () ->
                                service.start(
                                        "alice", board, request(task.id()), (g, m) -> Flux.empty()))
                .hasMessageContaining("自动修复已结束");
    }

    @Test
    void inspectionPreservesLastUndoAndDoesNotBlockTheNextEdit() throws Exception {
        Path page = seedPage();
        var inspect = "只检查省份联动，先不要改";
        var answer = "{\"type\":\"token\",\"data\":\"已核对\"}";
        service.start(
                "alice",
                board,
                inspect("pv", inspect),
                (g, m) -> Flux.just(answer, "{\"type\":\"done\"}"));
        assertThat(awaitTerminal().status()).isEqualTo("SUCCEEDED");
        var source = Sinks.many().unicast().<String>onBackpressureBuffer();
        var edit =
                service.start(
                        "alice", board, target("pv", "只改标题，保留其他内容"), (g, m) -> source.asFlux());
        assertThat(edit.readOnly()).isFalse();
        var ctx = DashboardService.context("alice", "g");
        ctx.put(DashboardTurn.class, new DashboardTurn(board, edit.id()));
        assertThat(
                        new DashboardFilesystem(dashboards)
                                .edit(ctx, "apps/dashboard/index.html", "省份", "新标题", false)
                                .isSuccess())
                .isTrue();
        source.tryEmitNext("{\"type\":\"done\"}");
        source.tryEmitComplete();
        var edited = awaitTerminal();
        assertThat(edited.status()).isEqualTo("SUCCEEDED");
        service.start(
                "alice",
                board,
                inspect("pv", "只读检查，不修改、不写入任何文件"),
                (g, m) -> Flux.just(answer, "{\"type\":\"done\"}"));
        var inspected = awaitTerminal();
        assertThat(inspected.status()).isEqualTo("SUCCEEDED");
        assertThat(inspected.readOnly()).isTrue();
        assertThat(inspected.resultRevision()).isEqualTo(edited.resultRevision());
        assertThat(inspected.checkpointRevision()).isEqualTo(edit.baseRevision());
        service.start(
                "alice",
                board,
                inspect("pv", "请检查标题，不修改代码"),
                (g, m) -> Flux.just("{\"type\":\"error\",\"error\":\"请求超时\"}"));
        var failed = awaitTerminal();
        assertThat(failed.status()).isEqualTo("FAILED");
        assertThat(failed.readOnly()).isTrue();
        assertThat(failed.error()).contains("超时", "草稿未变化").doesNotContain("已恢复");
        assertThat(failed.resultRevision()).isEqualTo(edited.resultRevision());
        assertThat(failed.checkpointRevision()).isEqualTo(edit.baseRevision());
        assertThat(Files.readString(page)).contains("新标题");
        dashboards.restore(
                "alice", board, failed.resultRevision(), failed.checkpointRevision(), () -> {});
        assertThat(Files.readString(page)).isEqualTo(BOARD_HTML);
    }

    @Test
    void ordinaryTextNeverGrantsOrRemovesToolsAndNoWriteIsConversation() throws Exception {
        seedPage();
        for (String text :
                java.util.List.of(
                        "这个图的数据准吗？",
                        "这里包含未知省份吗？",
                        "看一下这个图，柱子太密了处理下",
                        "帮我看看这个面板按什么维度展示的？",
                        "这个指标的口径是什么？",
                        "只读检查新增用户趋势，给出修改建议，不修改草稿。",
                        "帮我看一下这个面板的最后更新时间。",
                        "请只读检查，告诉我怎么改成折线图，先不要改。",
                        "看看这里有没有问题，不要修改任何内容。",
                        "只读检查选中的面板。请说明当前标题、展示方式和筛选条件，不修改草稿。")) {
            var task =
                    service.start(
                            "alice",
                            board,
                            target("pv", text),
                            (g, m) ->
                                    Flux.just(
                                            "{\"type\":\"token\",\"data\":\"省份分布\"}",
                                            "{\"type\":\"done\"}"));
            assertThat(task.readOnly()).as(text).isFalse();
            var reply = awaitTerminal();
            assertThat(reply.status()).isEqualTo("SUCCEEDED");
            assertThat(reply.phase()).isEqualTo("本轮对话已结束，草稿未修改");
            assertThat(reply.resultRevision()).isEqualTo(reply.baseRevision());
        }
    }

    @Test
    void attemptedWritesThatDoNotLandFailRegardlessOfWordingOrDiagnostics() throws Exception {
        seedPage();
        for (String text :
                java.util.List.of(
                        "把标题改为「只读检查」",
                        "仅修改颜色，其他面板不修改",
                        "只检查省份，然后把标题改为各省用户",
                        "帮我看看为什么没有数据，并修复",
                        "告诉我怎么改成折线图，然后直接改好",
                        "看看这个面板，优化一下颜色",
                        "请在标题后加一个问号，看看效果",
                        "看看能不能把省份作为筛选维度，展示每日趋势折线图",
                        "是否能把省份作为筛选维度",
                        "能否把省份作为筛选项，改成按日趋势图？",
                        "蓝色折线变紫色\n\n"
                                + "[DataAgent看板诊断v1]\n"
                                + "{\"target\":{\"id\":\"pv\",\"title\":\"只读检查\"}}")) {
            var task =
                    service.start(
                            "alice",
                            board,
                            target("pv", text),
                            (g, m) -> Flux.just(EDIT, ANSWER, DONE));
            assertThat(task.readOnly()).as(text).isFalse();
            var result = awaitTerminal();
            assertThat(result.status()).isEqualTo("FAILED");
            assertThat(result.error()).contains("目标面板未发生变化");
        }
    }

    @Test
    void clarificationOrClaimOfSuccessCannotOverwriteUndoOrTriggerRepair() throws Exception {
        Path page = seedPage();
        var source = Sinks.many().unicast().<String>onBackpressureBuffer();
        var edit =
                service.start(
                        "alice", board, target("pv", "看一下这个图，柱子太密了处理下"), (g, m) -> source.asFlux());
        assertThat(edit.readOnly()).isFalse();
        Files.writeString(page, BOARD_HTML.replace("draw(1)", "draw(3)"));
        source.tryEmitNext(EDIT);
        source.tryEmitNext(ANSWER);
        source.tryEmitNext(DONE);
        source.tryEmitComplete();
        var edited = awaitTerminal();
        assertThat(edited.status()).isEqualTo("SUCCEEDED");
        for (String reply : java.util.List.of("请问要看哪几个月？", "已经保存好了", "涉及共享筛选，请取消面板选择。")) {
            var run =
                    service.start(
                            "alice",
                            board,
                            target("pv", "请改成按月汇总"),
                            (g, m) ->
                                    Flux.just(
                                            "{\"type\":\"token\",\"data\":\"" + reply + "\"}",
                                            DONE));
            var result = awaitTerminal();
            assertThat(result.status()).isEqualTo("SUCCEEDED");
            assertThat(result.phase()).isEqualTo("本轮对话已结束，草稿未修改");
            assertThat(result.answer()).isEqualTo(reply);
            assertThat(result.checkpointRevision()).isEqualTo(edit.baseRevision());
            assertThat(result.resultRevision()).isEqualTo(edited.resultRevision());
            assertThatThrownBy(
                            () ->
                                    service.start(
                                            "alice",
                                            board,
                                            request(run.id()),
                                            (g, m) -> Flux.empty()))
                    .hasMessageContaining("自动修复已结束");
        }
        service.start("alice", board, target("pv"), (g, m) -> Flux.just(EDIT, ANSWER, DONE));
        var failed = awaitTerminal();
        assertThat(failed.status()).isEqualTo("FAILED");
        assertThat(failed.checkpointRevision()).isEqualTo(edit.baseRevision());
        assertThat(failed.resultRevision()).isEqualTo(edited.resultRevision());
        dashboards.restore(
                "alice", board, failed.resultRevision(), failed.checkpointRevision(), () -> {});
        assertThat(Files.readString(page)).isEqualTo(BOARD_HTML);
    }

    @Test
    void ordinaryNoWriteTurnsRequireFinalAnswerAndSuccessfulTools() throws Exception {
        seedPage();
        assertThatThrownBy(
                        () ->
                                service.start(
                                        "alice",
                                        board,
                                        inspect(null, "说明一下"),
                                        (g, m) -> Flux.empty()))
                .hasMessageContaining("选择目标面板");
        for (var events :
                java.util.List.of(
                        Flux.just(DONE),
                        Flux.just(
                                ANSWER,
                                "{\"type\":\"tool_call\",\"toolName\":\"read_file\"}",
                                DONE),
                        Flux.just(
                                "{\"type\":\"tool_result\",\"toolName\":\"read_file\",\"toolState\":\"DENIED\"}",
                                ANSWER,
                                DONE),
                        Flux.just(
                                "{\"type\":\"tool_call\",\"toolName\":\"write_file\"}",
                                ANSWER,
                                DONE),
                        Flux.just(
                                "{\"type\":\"tool_call\",\"toolName\":\"wren_genbi\",\"toolInput\":\"{\\\"action\\\":\\\"build\\\"}\"}",
                                ANSWER,
                                DONE),
                        Flux.just(
                                "{\"type\":\"tool_result\",\"toolName\":\"wren_genbi\",\"toolState\":\"ERROR\"}",
                                ANSWER,
                                DONE))) {
            service.start("alice", board, request(null), (g, m) -> events);
            assertThat(awaitTerminal().status()).isEqualTo("FAILED");
        }
        service.start(
                "alice",
                board,
                request(null),
                (g, m) ->
                        Flux.just(
                                "{\"type\":\"tool_call\",\"toolName\":\"wren_genbi\",\"toolInput\":{\"action\":\"verify\"}}",
                                "{\"type\":\"tool_result\",\"toolName\":\"wren_genbi\",\"toolState\":\"SUCCESS\"}",
                                ANSWER,
                                DONE));
        assertThat(awaitTerminal().phase()).isEqualTo("本轮对话已结束，草稿未修改");
    }

    @Test
    void failedModelAndSqlChecksMustRecoverIndependentlyBeforeReportingCompletion()
            throws Exception {
        seedPage();
        String model =
                "{\"type\":\"tool_result\",\"toolName\":\"open_dashboard_model\",\"toolState\":\"DENIED\"}";
        String sql =
                "{\"type\":\"tool_result\",\"toolName\":\"test_dashboard_sql\",\"toolState\":\"ERROR\"}";
        String okModel = model.replace("DENIED", "SUCCESS");
        String okSql = sql.replace("ERROR", "SUCCESS");
        service.start(
                "alice",
                board,
                inspect("pv", "检查取数"),
                (g, m) -> Flux.just(model, okSql, ANSWER, DONE));
        var failed = awaitTerminal();
        assertThat(failed.status()).isEqualTo("FAILED");
        assertThat(failed.error()).contains("业务模型");
        service.start(
                "alice",
                board,
                target("pv", "这个图的数据准吗？"),
                (g, m) -> Flux.just(sql, okModel, ANSWER, DONE));
        var query = awaitTerminal();
        assertThat(query.status()).isEqualTo("FAILED");
        assertThat(query.error()).contains("试查失败");
        service.start(
                "alice",
                board,
                inspect("pv", "检查取数"),
                (g, m) -> Flux.just(model, okModel, sql, okSql, ANSWER, DONE));
        assertThat(awaitTerminal().phase()).isEqualTo("检查完成，草稿未变化");
    }

    @Test
    void unfinishedEditAfterPartialWriteRollsBackButSuccessfulRetryCanFinish() throws Exception {
        Path page = seedPage();
        for (boolean retry : java.util.List.of(false, true)) {
            var source = Sinks.many().unicast().<String>onBackpressureBuffer();
            service.start("alice", board, target("pv"), (g, m) -> source.asFlux());
            Files.writeString(page, BOARD_HTML.replace("draw(1)", "draw(3)"));
            source.tryEmitNext(EDIT);
            source.tryEmitNext(
                    "{\"type\":\"tool_result\",\"toolName\":\"edit_file\",\"toolState\":\"DENIED\"}");
            source.tryEmitNext(
                    "{\"type\":\"tool_result\",\"toolName\":\"read_file\",\"toolState\":\"SUCCESS\"}");
            if (retry) {
                source.tryEmitNext(EDIT);
                source.tryEmitNext(
                        "{\"type\":\"tool_result\",\"toolName\":\"edit_file\",\"toolState\":\"SUCCESS\"}");
            }
            source.tryEmitNext(ANSWER);
            source.tryEmitNext(DONE);
            source.tryEmitComplete();
            var task = awaitTerminal();
            assertThat(task.status()).isEqualTo(retry ? "SUCCEEDED" : "FAILED");
            assertThat(Files.readString(page))
                    .isEqualTo(retry ? BOARD_HTML.replace("draw(1)", "draw(3)") : BOARD_HTML);
        }
    }

    @Test
    void inspectionDoesNotMaskMissingAnswersAndToolOrStreamFailures() throws Exception {
        seedPage();
        for (var events :
                java.util.List.of(
                        Flux.just("{\"type\":\"done\"}"),
                        Flux.just("{\"type\":\"error\",\"error\":\"请求超时\"}", "{\"type\":\"done\"}"),
                        Flux.just("{\"type\":\"token\",\"data\":\"中途断开\"}"),
                        Flux.just(
                                "{\"type\":\"tool_call\",\"toolName\":\"edit_file\"}",
                                "{\"type\":\"token\",\"data\":\"已检查\"}",
                                "{\"type\":\"done\"}"),
                        Flux.just(
                                "{\"type\":\"tool_result\",\"toolName\":\"read_file\",\"toolResult\":\"Error:"
                                    + " 未找到\"}",
                                "{\"type\":\"token\",\"data\":\"读取失败\"}",
                                "{\"type\":\"done\"}"))) {
            var task =
                    service.start("alice", board, inspect("pv", "本轮只读核对，禁止写入"), (g, m) -> events);
            assertThat(task.readOnly()).isTrue();
            var result = awaitTerminal();
            assertThat(result.status()).isEqualTo("FAILED");
            assertThat(result.error()).contains("草稿未变化").doesNotContain("目标面板未发生变化");
        }
    }

    @Test
    void localProvinceTrendCanReadTheSharedQueryButOnlyReplaceItsOwnLoadAndRender()
            throws Exception {
        String shared = "const SQL_UA_PROVINCE = 'SELECT province, dau FROM daily';";
        String load = "async ctx=>ctx.query(SQL_UA_PROVINCE)";
        String render = "(res,el)=>drawBars(el,res.rows)";
        String original =
                """
                <html><div id="ua_province"></div><script>
                %s
                const NATIONAL = 'SELECT national_dau FROM daily';
                dataagent.panel({id:'ua_trend',title:'全国趋势',load:ctx=>ctx.query(NATIONAL)});
                dataagent.panel({id:'ua_province',title:'省份活跃分布',kind:'chart',
                  load:%s,render:%s});
                </script></html>
                """
                        .formatted(shared, load, render);
        Path page = seedPage(original);
        var source = Sinks.many().unicast().<String>onBackpressureBuffer();
        var demand = target("ua_province", "能不能把省份作为筛选维度，展示的仍然是每天的趋势折线图？这样我能方便的了解每个省份的趋势。");
        var task = service.start("alice", board, demand, (g, m) -> source.asFlux());
        var context = DashboardService.context("alice", "g");
        var turn = new DashboardTurn(board, task.id(), true, false);
        context.put(DashboardTurn.class, turn);
        var fs = new DashboardFilesystem(dashboards);
        String path = "apps/dashboard/index.html";
        for (int i = 0; i < 2; i++) {
            assertThat(fs.read(context, path, 0, 1).fileData().content()).contains("offset=1");
            assertThat(turn.repeatedPanelRead()).isFalse();
        }
        String first = fs.read(context, path, 0, 0).fileData().content();
        assertThat(first).contains(shared, load, render).doesNotContain("national_dau", "ua_trend");
        turn.requestModel();
        assertThat(fs.read(context, path, 0, 200).fileData().content())
                .contains("已读取")
                .doesNotContain(shared, load);
        assertThat(turn.repeatedPanelRead()).isTrue();
        assertThat(fs.edit(context, path, shared, "", false).isSuccess()).isFalse();
        assertThat(turn.repeatedPanelRead()).isFalse();
        assertThat(fs.read(context, path, 0, 0).fileData().content()).isEqualTo(first);
        String query = "async ctx=>ctx.query('SELECT province, day, dau FROM daily')";
        String line =
                "(res,el)=>{const s=document.createElement('select'); el.append(s);"
                        + "s.onchange=()=>drawLine(el,res.rows,s.value);}";
        assertThat(fs.edit(context, path, load, query, false).isSuccess()).isTrue();
        assertThat(fs.read(context, path, 0, 0).fileData().content())
                .contains(query)
                .doesNotContain(shared);
        assertThat(fs.edit(context, path, render, line, false).isSuccess()).isTrue();
        source.tryEmitNext(EDIT);
        source.tryEmitNext(ANSWER);
        source.tryEmitNext(DONE);
        source.tryEmitComplete();
        var result = awaitTerminal();
        assertThat(result.status()).as(result.error()).isEqualTo("SUCCEEDED");
        assertThat(Files.readString(page))
                .isEqualTo(original.replace(load, query).replace(render, line));
    }

    private io.agentscope.core.agent.RuntimeContext startPanelEdit(Sinks.Many<String> source)
            throws Exception {
        var bound = new java.util.concurrent.CompletableFuture<DashboardTurn>();
        service.start(
                "alice",
                board,
                target("pv"),
                (g, m) ->
                        Flux.deferContextual(
                                ctx -> {
                                    bound.complete(ctx.get(DashboardTurn.class));
                                    return source.asFlux();
                                }));
        var context = DashboardService.context("alice", "g");
        context.put(DashboardTurn.class, bound.get(3, java.util.concurrent.TimeUnit.SECONDS));
        return context;
    }

    @Test
    void scopeRefusalStopsRetriesAndRestoresEarlierChangesInTheTurn() throws Exception {
        var page = seedPage();
        var fs = new DashboardFilesystem(dashboards);
        String path = "apps/dashboard/index.html";
        String outside = "document.getElementById('other').remove()";
        for (String followUp : java.util.List.of("answer", "repeat", "read", "miss")) {
            var source = Sinks.many().unicast().<String>onBackpressureBuffer();
            var context = startPanelEdit(source);
            var turn = context.get(DashboardTurn.class);
            assertThat(fs.edit(context, path, "省份", "临时标题", false).isSuccess()).isTrue();
            assertThat(fs.edit(context, path, "draw(1)", outside, false).isSuccess()).isFalse();
            assertThat(turn.panelStop()).isNull();
            assertThat(fs.read(context, path, 0, 0).fileData().content()).contains("临时标题");
            if ("answer".equals(followUp)) {
                source.tryEmitNext(ANSWER);
                source.tryEmitNext(DONE);
                source.tryEmitComplete();
            } else {
                if ("read".equals(followUp)) {
                    assertThat(fs.read(context, path, 0, 0).fileData().content()).contains("已读取");
                    assertThat(fs.read(context, path, 0, 0).error()).contains("目标面板");
                } else {
                    String match = "miss".equals(followUp) ? "typo" : "draw(1)";
                    assertThat(fs.edit(context, path, match, outside, false).isSuccess()).isFalse();
                }
                assertThat(turn.panelStop()).isNotNull();
                assertThat(fs.edit(context, path, "临时标题", "迟到", false).isSuccess()).isFalse();
                source.tryEmitError(new IllegalStateException("transport wrapped the failure"));
            }
            var failed = awaitTerminal();
            assertThat(failed.status()).isEqualTo("FAILED");
            assertThat(failed.panelScopeBlocked()).isTrue();
            assertThat(failed.error()).contains("目标面板", "已恢复");
            assertThat(failed.resultRevision()).isEqualTo(failed.baseRevision());
            assertThat(Files.readString(page)).isEqualTo(BOARD_HTML);
            assertThat(service.current("alice", board).panelScopeBlocked()).isTrue();
        }
        var source = Sinks.many().unicast().<String>onBackpressureBuffer();
        var context = startPanelEdit(source);
        assertThat(fs.edit(context, path, "draw(1)", outside, false).isSuccess()).isFalse();
        assertThat(fs.edit(context, path, "draw(1)", "draw(3)", false).isSuccess()).isTrue();
        source.tryEmitNext(EDIT);
        source.tryEmitNext(ANSWER);
        source.tryEmitNext(DONE);
        source.tryEmitComplete();
        var success = awaitTerminal();
        assertThat(success.status()).as(success.error()).isEqualTo("SUCCEEDED");
        assertThat(success.panelScopeBlocked()).isFalse();
        assertThat(Files.readString(page)).isEqualTo(BOARD_HTML.replace("draw(1)", "draw(3)"));
    }

    @Test
    void textMismatchAndTimeoutDoNotOfferPageScope() throws Exception {
        seedPage();
        var fs = new DashboardFilesystem(dashboards);
        String path = "apps/dashboard/index.html";
        for (boolean timeout : java.util.List.of(true, false)) {
            var source = Sinks.many().unicast().<String>onBackpressureBuffer();
            var context = startPanelEdit(source);
            if (timeout) {
                fs.edit(context, path, "draw(1)", "window.close()", false);
                source.tryEmitError(new IllegalStateException("timeout"));
            } else {
                fs.edit(context, path, "typo", "changed", false);
                fs.edit(context, path, "typo", "changed", false);
                assertThat(context.get(DashboardTurn.class).panelStop()).isNotNull();
                source.tryEmitNext(EDIT);
                source.tryEmitNext(ANSWER);
                source.tryEmitNext(DONE);
                source.tryEmitComplete();
            }
            var failed = awaitTerminal();
            assertThat(failed.status()).isEqualTo("FAILED");
            assertThat(failed.panelScopeBlocked()).isFalse();
            assertThat(failed.error()).contains(timeout ? "超时" : "未能唯一匹配");
        }
    }

    @Test
    void legacyPanelTurnScopesNativeEditsAndRestoresLastVerifiedDraftOnSpillover()
            throws Exception {
        String original =
                """
                <html><div id="ua_trend"></div><div id="ua_province"></div><script>
                var PANELS = [
                  {id:'ua_trend',title:'日活跃用户趋势',kind:'metric',
                   load:async function(){return '趋势';},render:function(v,el){
                     var hint=document.getElementById('ua_trend_hint');
                     renderChart(el,{color:['#2563eb','#16a34a','#f59e0b']});
                   }},
                  {id:'ua_province',title:'省份活跃分布',kind:'metric',
                   load:async function(){return '分布';},render:function(v,el){el.textContent=v;}}
                ];
                var PANEL_HANDLES = {};
                async function init() {
                  await dataagent.registerPanels(PANELS.map(function(p){return {id:p.id,title:p.title};}));
                  PANELS.forEach(function(p){
                    var el = document.getElementById(p.id);
                    PANEL_HANDLES[p.id] = dataagent.panel({
                      id:p.id,title:p.title,element:el,kind:p.kind,load:p.load,render:p.render
                    });
                  });
                }
                init();
                </script></html>
                """;
        Path page = seedPage(original);
        var source = Sinks.many().unicast().<String>onBackpressureBuffer();
        var task = service.start("alice", board, target("ua_province"), (g, m) -> source.asFlux());
        assertThat(task.panelId()).isEqualTo("ua_province");
        var context = DashboardService.context("alice", "g");
        context.put(DashboardTurn.class, new DashboardTurn(board, task.id()));
        var fs = new DashboardFilesystem(dashboards);
        String path = "apps/dashboard/index.html";
        assertThat(fs.read(context, path, 0, 0).fileData().content())
                .contains("省份活跃分布")
                .doesNotContain("日活跃用户趋势", "PANEL_HANDLES");
        assertThat(fs.edit(context, path, "日活跃用户趋势", "跨面板", false).isSuccess()).isFalse();
        assertThat(fs.edit(context, path, "省份活跃分布", "各省活跃用户分布", false).isSuccess()).isTrue();
        source.tryEmitNext("{\"type\":\"done\"}");
        source.tryEmitComplete();
        var success = awaitTerminal();
        assertThat(success.status()).isEqualTo("SUCCEEDED");
        String updated = original.replace("省份活跃分布", "各省活跃用户分布");
        assertThat(Files.readString(page)).isEqualTo(updated);
        assertThat(dashboards.get("alice", board, true).verified()).isTrue();

        var trend = Sinks.many().unicast().<String>onBackpressureBuffer();
        var colorTask = service.start("alice", board, target("ua_trend"), (g, m) -> trend.asFlux());
        context.put(DashboardTurn.class, new DashboardTurn(board, colorTask.id()));
        assertThat(fs.edit(context, path, "ua_trend_hint", "ua_province", false).isSuccess())
                .isFalse();
        assertThat(fs.edit(context, path, "#2563eb", "#7856D8", false).isSuccess()).isTrue();
        trend.tryEmitNext("{\"type\":\"done\"}");
        trend.tryEmitComplete();
        var changed = awaitTerminal();
        assertThat(changed.status()).isEqualTo("SUCCEEDED");
        updated = updated.replace("#2563eb", "#7856D8");
        assertThat(Files.readString(page)).isEqualTo(updated);

        // Simulate an out-of-scope write that bypassed the native editing tool.
        var second = Sinks.many().unicast().<String>onBackpressureBuffer();
        service.start("alice", board, target("ua_province"), (g, m) -> second.asFlux());
        Files.writeString(page, updated.replace("日活跃用户趋势", "跨面板"));
        second.tryEmitNext("{\"type\":\"done\"}");
        second.tryEmitComplete();
        var failure = awaitTerminal();
        assertThat(failure.status()).isEqualTo("FAILED");
        assertThat(failure.resultRevision()).isEqualTo(changed.resultRevision());
        assertThat(Files.readString(page)).isEqualTo(updated);
        var draft = dashboards.get("alice", board, true);
        assertThat(draft.verified()).isTrue();
        assertThat(draft.publishedRevision()).isNull();
    }

    @Test
    void timeoutLengthAndInvalidToolCallsRollBackEarlierWritesAndKeepVerifiedReceipt()
            throws Exception {
        Path page = seedPage();
        for (String message :
                java.util.List.of(
                        "Model request timeout after PT1M",
                        "模型输出达到长度上限，工具参数被截断",
                        "工具参数不是有效 JSON")) {
            var source = Sinks.many().unicast().<String>onBackpressureBuffer();
            var task = service.start("alice", board, target("pv"), (g, m) -> source.asFlux());
            assertThat(task.panelId()).isEqualTo("pv");
            Files.writeString(page, BOARD_HTML.replace("draw(1)", "draw(3)"));
            source.tryEmitNext("{\"type\":\"error\",\"error\":\"" + message + "\"}");
            source.tryEmitComplete();
            var result = awaitTerminal();
            assertThat(result.status()).isEqualTo("FAILED");
            assertThat(result.error())
                    .contains(
                            "已恢复",
                            message.startsWith("Model")
                                    ? "超时"
                                    : message.contains("截断") ? "截断" : "工具参数");
            assertThat(result.resultRevision()).isEqualTo(task.checkpointRevision());
            assertThat(Files.readString(page)).isEqualTo(BOARD_HTML);
            assertThat(dashboards.get("alice", board, true).verified()).isTrue();
        }
    }

    @Test
    void failedFileCheckRestoresExistingPageAndNewerRevisionsAreNeverOverwritten()
            throws Exception {
        Path page = seedPage();
        var source = Sinks.many().unicast().<String>onBackpressureBuffer();
        var task = service.start("alice", board, request(null), (g, m) -> source.asFlux());
        Files.writeString(page, "<html>broken");
        assertThatThrownBy(
                        () ->
                                dashboards.recoverGeneration(
                                        "alice", board, task.id(), task.baseRevision()))
                .hasMessageContaining("已变化");
        assertThat(Files.readString(page)).contains("broken");
        source.tryEmitNext("{\"type\":\"done\"}");
        source.tryEmitComplete();
        var result = awaitTerminal();
        assertThat(result.status()).isEqualTo("CHECK_FAILED");
        assertThat(result.error()).contains("文件检查失败", "已恢复");
        assertThat(Files.readString(page)).isEqualTo(BOARD_HTML);
        assertThat(dashboards.get("alice", board, true).verified()).isTrue();
        assertThatThrownBy(
                        () ->
                                dashboards.recoverGeneration(
                                        "alice", board, task.id(), task.baseRevision()))
                .hasMessageContaining("任务已变化");
    }

    @Test
    void oldClientDiagnosticStillRestrictsThePanel() throws Exception {
        seedPage();
        var original = request(null);
        String text = "改为折线图\n\n[DataAgent看板诊断v1]\n{\"target\":{\"id\":\"pv\"}}";
        assertThatThrownBy(
                        () ->
                                service.start(
                                        "alice",
                                        board,
                                        new DashboardGenerationService.Request(
                                                original.requestId(),
                                                original.revision(),
                                                text,
                                                null,
                                                "other"),
                                        (g, m) -> Flux.empty()))
                .hasMessageContaining("不一致");
        var task =
                service.start(
                        "alice",
                        board,
                        new DashboardGenerationService.Request(
                                original.requestId(), original.revision(), text, null),
                        (g, m) -> Flux.empty());
        assertThat(task.panelId()).isEqualTo("pv");
        awaitTerminal();
    }

    @Test
    void panelTargetCannotEscapeOnCompletionOrAutomaticRepair() throws Exception {
        Path page = seedPage();
        assertThatThrownBy(
                        () ->
                                service.start(
                                        "alice", board, target("missing"), (g, m) -> Flux.empty()))
                .isInstanceOf(io.agentscope.dataagent.dataset.DatasetException.class);
        var source = Sinks.many().unicast().<String>onBackpressureBuffer();
        var task = service.start("alice", board, target("pv"), (g, m) -> source.asFlux());
        var context = DashboardService.context("alice", "g");
        context.put(
                io.agentscope.dataagent.dataset.DashboardTurn.class,
                new io.agentscope.dataagent.dataset.DashboardTurn(board, task.id()));
        assertThat(dashboards.withWorkspace(context, DashboardService.Workspace::panelId))
                .isEqualTo("pv");
        Files.writeString(page, BOARD_HTML.replace("draw(1)", "draw(3)"));
        source.tryEmitNext("{\"type\":\"done\"}");
        source.tryEmitComplete();
        assertThat(awaitTerminal().status()).isEqualTo("SUCCEEDED");
        assertThatThrownBy(() -> dashboards.withWorkspace(context, w -> w.root()))
                .hasMessageContaining("生成任务");
        var repair = Sinks.many().unicast().<String>onBackpressureBuffer();
        var second = service.start("alice", board, request(task.id()), (g, m) -> repair.asFlux());
        assertThat(second.panelId()).isEqualTo("pv");
        assertThat(second.retryMessage()).isEqualTo(task.message());
        var late = DashboardService.context("alice", "g");
        late.put(
                io.agentscope.dataagent.dataset.DashboardTurn.class,
                new io.agentscope.dataagent.dataset.DashboardTurn(board, task.id()));
        assertThatThrownBy(() -> dashboards.withWorkspace(late, w -> w.root()))
                .hasMessageContaining("生成任务");
        Files.writeString(page, BOARD_HTML.replace("draw(2)", "draw(9)"));
        repair.tryEmitNext("{\"type\":\"done\"}");
        repair.tryEmitComplete();
        var result = awaitTerminal();
        assertThat(result.status()).isEqualTo("FAILED");
        assertThat(result.error()).contains("已恢复");
        assertThat(Files.readString(page)).isEqualTo(BOARD_HTML);
    }

    @Test
    void automaticRepairIsBoundedAndInheritsTheOriginalCheckpoint() throws Exception {
        Path page = seedPage();
        var source = Sinks.many().unicast().<String>onBackpressureBuffer();
        service.start("alice", board, request(null), (g, m) -> source.asFlux());
        Files.writeString(page, BOARD_HTML.replace("draw(1)", "draw(3)"));
        source.tryEmitNext(DONE);
        source.tryEmitComplete();
        var first = awaitTerminal();
        var repair = request(first.id());
        var fix = Sinks.many().unicast().<String>onBackpressureBuffer();
        service.start("alice", board, repair, (g, m) -> fix.asFlux());
        Files.writeString(page, BOARD_HTML.replace("draw(1)", "draw(4)"));
        fix.tryEmitNext(DONE);
        fix.tryEmitComplete();
        var second = awaitTerminal();
        assertThat(second.status()).isEqualTo("SUCCEEDED");
        assertThat(second.autoAttempt()).isEqualTo(1);
        assertThat(second.checkpointRevision()).isEqualTo(first.checkpointRevision());
        assertThatThrownBy(
                        () ->
                                service.start(
                                        "alice",
                                        board,
                                        request(second.id()),
                                        (g, m) -> Flux.empty()))
                .hasMessageContaining("自动修复已结束");
    }
}
