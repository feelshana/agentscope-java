package io.agentscope.dataagent.runtime.session;

import static org.assertj.core.api.Assertions.assertThat;

import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolResultState;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.middleware.AgentInput;
import io.agentscope.core.middleware.ModelCallInput;
import io.agentscope.dataagent.dataset.DashboardTurn;
import io.agentscope.harness.agent.memory.compaction.ConversationCompactor;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;

class DashboardHistoryMiddlewareTest {
    private static final String MARKER = "\n\n[DataAgent看板诊断v1]\n";
    private final DashboardHistoryMiddleware middleware = new DashboardHistoryMiddleware();
    private final RuntimeContext context =
            RuntimeContext.builder().put(DashboardTurn.class, new DashboardTurn("board")).build();

    @Test
    void removesOldToolPairsAndAbortedWritesOnlyFromTheModelInput() {
        String html = "<html>" + "x".repeat(80_000);
        Msg system = text(MsgRole.SYSTEM, "规则");
        Msg old = user("分省看活跃" + MARKER + "{\"revision\":\"old\",\"issues\":[\"失败\"]}");
        Msg current = user("按日看趋势" + MARKER + "{\"revision\":\"new\",\"target\":{\"id\":\"p1\"}}");
        Msg call = tool("read_file", "live", "index.html");
        Msg result = result("read_file", "live", html);
        Msg reminder = user("请给出最终回复");
        List<Msg> transcript =
                List.of(
                        system,
                        user("分省看活跃"),
                        tool("write_file", "1", html),
                        result("write_file", "1", "done"),
                        user("【自动修复一次】修复失败图表"),
                        tool("read_file", "2", "index.html"),
                        result("read_file", "2", html),
                        old,
                        tool("edit_file", "3", html),
                        result("edit_file", "3", "失败"),
                        tool("write_file", "4", html),
                        current,
                        call,
                        result,
                        reminder);
        List<Msg> out = new ArrayList<>();
        middleware
                .onAgent(
                        null,
                        context,
                        new AgentInput(List.of(current)),
                        agentInput -> {
                            out.addAll(sent(context, transcript));
                            return Flux.empty();
                        })
                .blockLast();
        assertThat(out).hasSize(6);
        assertThat(out.get(0)).isSameAs(system);
        assertThat(out.get(1).getRole()).isEqualTo(MsgRole.ASSISTANT);
        assertThat(out.get(1).getMetadata()).containsEntry(Msg.METADATA_SYNTHETIC, true);
        assertThat(out.get(1).getTextContent()).endsWith("{\"历史需求\":[\"分省看活跃\"]}");
        assertThat(out.subList(2, 6)).containsExactly(current, call, result, reminder);
        assertThat(old.getTextContent()).contains("old", "失败");
        assertThat(transcript.get(6).getContentBlocks(ToolResultBlock.class)).hasSize(1);
    }

    @Test
    void completedInspectionAndItsReplyDoNotOverrideAnEditOnTheSamePanel() {
        String diagnostic = MARKER + "{\"revision\":\"abc\",\"target\":{\"id\":\"ua_province\"}}";
        Msg inspection = user("只读检查，不修改、不写入任何文件" + diagnostic);
        Msg reply = text(MsgRole.ASSISTANT, "只核对面板，未写入。");
        Msg current = user("把标题改为各省活跃用户分布" + diagnostic);
        Msg live = tool("edit_file", "current", "各省活跃用户分布");
        Msg done = result("edit_file", "current", "成功");
        var transcript =
                List.of(
                        inspection,
                        tool("read_file", "old", "index.html"),
                        result("read_file", "old", "源码"),
                        reply,
                        current,
                        live,
                        done);
        assertThat(sent(context, transcript)).containsExactly(current, live, done);
        assertThat(inspection.getTextContent()).contains("只读检查", MARKER);
        assertThat(reply.getTextContent()).contains("未写入");
    }

    @Test
    void oldFailuresAndInspectionWithoutDiagnosticsNeverAuthorizeOrBlockCurrentReadOnlyTurn() {
        Msg failure =
                Msg.builder()
                        .role(MsgRole.TOOL)
                        .content(
                                ToolResultBlock.builder()
                                        .id("failed")
                                        .name("edit_file")
                                        .state(ToolResultState.ERROR)
                                        .build())
                        .build();
        Msg current = user("本轮只读核对，禁止写入" + MARKER + "{\"revision\":\"r\"}");
        Msg read = tool("read_file", "new", "index.html");
        var transcript =
                List.of(
                        user("Inspect only, don't write"),
                        tool("read_file", "a", "file"),
                        result("read_file", "a", "旧源码"),
                        user("请马上保存草稿"),
                        tool("edit_file", "failed", "旧代码"),
                        failure,
                        text(MsgRole.ASSISTANT, "未能写入，是否重做整页？"),
                        current,
                        read);
        assertThat(sent(context, transcript)).containsExactly(current, read);
    }

    @Test
    void comparesAdjacentRevisionsAndRetainsOnlyBusinessContextAcrossMultipleTurns() {
        String first = MARKER + "{\"revision\":\"first\"}";
        String second = MARKER + "{\"revision\":\"second\"}";
        Msg edit = user("省份筛选保留，日活按天展示" + first);
        Msg current = user("只改日活线颜色" + second);
        var out =
                sent(
                        context,
                        List.of(
                                user("请仅分析" + first),
                                text(MsgRole.ASSISTANT, "已核对"),
                                edit,
                                tool("edit_file", "ok", "old source"),
                                result("edit_file", "ok", "ok"),
                                user("作废操作" + second),
                                text(MsgRole.ASSISTANT, "无法安全写入。"),
                                current));
        assertThat(out).hasSize(2);
        assertThat(out.get(0).getTextContent())
                .contains("省份筛选保留，日活按天展示")
                .doesNotContain("请仅分析", "作废操作", "无法安全写入", "old source", MARKER);
        assertThat(out.get(1)).isSameAs(current);
    }

    @Test
    void restoredDraftIgnoresDiscardedWorkAlsoOnSubsequentTurns() {
        Msg reset = user("保留原布局" + MARKER + "{\"resetContext\":true}");
        Msg rules = text(MsgRole.SYSTEM, "提示");
        List<Msg> earlier = List.of(rules, user("改布局"), text(MsgRole.ASSISTANT, "好的"), reset);
        assertThat(sent(context, earlier)).containsExactly(rules, reset);
        List<Msg> later = new ArrayList<>(earlier);
        later.add(text(MsgRole.ASSISTANT, "用蓝色还是红色？"));
        later.add(user("第二个"));
        var out = sent(context, later);
        assertThat(out).hasSize(3);
        assertThat(out.get(0)).isSameAs(rules);
        assertThat(out.get(1).getTextContent())
                .contains("保留原布局", "用蓝色还是红色？")
                .doesNotContain("改布局", "好的", MARKER);
        assertThat(out.get(2).getTextContent()).isEqualTo("第二个");
    }

    @Test
    void capsOlderRequestsAndDropsRepeatedRetriesAndStaleCode() {
        List<Msg> messages = new ArrayList<>();
        for (int i = 0; i < 20; i++) messages.add(user("需求" + i));
        messages.add(user("重试"));
        messages.add(text(MsgRole.ASSISTANT, "<html><script>broken"));
        messages.add(user("重试" + MARKER + "{\"revision\":\"new\"}"));
        var out = sent(context, messages);
        assertThat(out).hasSize(2);
        assertThat(out.get(0).getTextContent())
                .endsWith("{\"历史需求\":[\"需求14\",\"需求15\",\"需求16\",\"需求17\",\"需求18\",\"需求19\"]}");
        assertThat(out.get(1)).isSameAs(messages.get(messages.size() - 1));
        Msg latest = user("保持指标" + MARKER + "原文");
        Msg current = user("大".repeat(14_000));
        var limited = sent(context, List.of(user("大".repeat(13_000)), latest, current));
        assertThat(limited).hasSize(2);
        assertThat(limited.get(0).getTextContent()).contains("保持指标", "原文").doesNotContain("大");
        assertThat(limited.get(1)).isSameAs(current);
    }

    @Test
    void syntheticUserMessagesNeverActAsTheTurnBoundary() {
        Msg summary =
                Msg.builder()
                        .role(MsgRole.USER)
                        .name(ConversationCompactor.SUMMARY_MSG_NAME)
                        .textContent("旧摘要")
                        .build();
        Msg current = user("保留省份筛选");
        Msg call = tool("read_file", "id", "index.html");
        Msg result = result("read_file", "id", "panel");
        Msg reminder =
                Msg.builder()
                        .role(MsgRole.USER)
                        .metadata(Map.of(Msg.METADATA_SYNTHETIC, true))
                        .textContent("系统提醒")
                        .build();
        assertThat(sent(context, List.of(summary, current, call, result, reminder)))
                .containsExactly(current, call, result, reminder);
    }

    @Test
    void leavesOtherAgentsAndUncertainLiveBoundariesAlone() {
        List<Msg> messages =
                List.of(
                        user("旧"),
                        tool("read_file", "r", "a"),
                        result("read_file", "r", "html"),
                        user("新"));
        assertThat(sent(RuntimeContext.builder().build(), messages)).isEqualTo(messages);
        middleware
                .onAgent(
                        null,
                        context,
                        new AgentInput(List.of(user("未找到"))),
                        input -> {
                            assertThat(sent(context, messages)).isEqualTo(messages);
                            return Flux.empty();
                        })
                .blockLast();
    }

    private List<Msg> sent(RuntimeContext turn, List<Msg> messages) {
        List<Msg> out = new ArrayList<>();
        middleware
                .onModelCall(
                        null,
                        turn,
                        new ModelCallInput(messages, null, null, null),
                        input -> {
                            out.addAll(input.messages());
                            return Flux.empty();
                        })
                .blockLast();
        return out;
    }

    private static Msg user(String text) {
        return text(MsgRole.USER, text);
    }

    private static Msg text(MsgRole role, String text) {
        return Msg.builder().name("x").role(role).textContent(text).build();
    }

    private static Msg tool(String name, String id, String content) {
        return Msg.builder()
                .role(MsgRole.ASSISTANT)
                .content(
                        ToolUseBlock.builder()
                                .name(name)
                                .id(id)
                                .input(Map.of("content", content))
                                .build())
                .build();
    }

    private static Msg result(String name, String id, String payload) {
        return Msg.builder()
                .role(MsgRole.TOOL)
                .content(ToolResultBlock.text(payload).withIdAndName(id, name))
                .build();
    }
}
