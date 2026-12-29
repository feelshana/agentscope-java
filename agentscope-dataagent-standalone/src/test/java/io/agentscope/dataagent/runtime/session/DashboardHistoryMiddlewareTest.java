package io.agentscope.dataagent.runtime.session;

import static org.assertj.core.api.Assertions.assertThat;

import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.ToolResultBlock;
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
        assertThat(out.get(1).getId()).isEqualTo(old.getId());
        assertThat(out.get(1).getTextContent()).isEqualTo("分省看活跃");
        assertThat(out.subList(2, 6)).containsExactly(current, call, result, reminder);
        assertThat(old.getTextContent()).contains("old", "失败");
        assertThat(transcript.get(6).getContentBlocks(ToolResultBlock.class)).hasSize(1);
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
        assertThat(sent(context, later))
                .extracting(Msg::getTextContent)
                .containsExactly("提示", "保留原布局", "用蓝色还是红色？", "第二个");
    }

    @Test
    void capsOlderRequestsAndDropsRepeatedRetriesAndStaleCode() {
        List<Msg> messages = new ArrayList<>();
        for (int i = 0; i < 20; i++) messages.add(user("需求" + i));
        messages.add(user("重试"));
        messages.add(text(MsgRole.ASSISTANT, "<html><script>broken"));
        messages.add(user("重试" + MARKER + "{\"revision\":\"new\"}"));
        assertThat(sent(context, messages))
                .extracting(Msg::getTextContent)
                .containsExactly(
                        "需求14",
                        "需求15",
                        "需求16",
                        "需求17",
                        "需求18",
                        "需求19",
                        messages.get(messages.size() - 1).getTextContent());
        Msg latest = user("保持指标" + MARKER + "原文");
        Msg current = user("大".repeat(14_000));
        assertThat(sent(context, List.of(user("大".repeat(13_000)), latest, current)))
                .extracting(Msg::getTextContent)
                .containsExactly(latest.getTextContent(), current.getTextContent());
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
