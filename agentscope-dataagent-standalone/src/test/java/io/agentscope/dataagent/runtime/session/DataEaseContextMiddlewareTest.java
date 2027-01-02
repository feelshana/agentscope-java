package io.agentscope.dataagent.runtime.session;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.middleware.ModelCallInput;
import io.agentscope.dataagent.dataset.DatasetException;
import io.agentscope.dataagent.dataset.dataease.DataEaseOutlineService;
import io.agentscope.dataagent.dataset.dataease.DataEaseTurn;
import io.agentscope.dataagent.tools.data.DataEaseDashboardToolkit;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;

class DataEaseContextMiddlewareTest {
    private final DataEaseOutlineService outlines = mock(DataEaseOutlineService.class);
    private final DataEaseContextMiddleware middleware =
            new DataEaseContextMiddleware(() -> outlines);
    private final DataEaseTurn turn = new DataEaseTurn("c1", "c3", null);

    private String prompt(RuntimeContext context) {
        return middleware.onSystemPrompt(null, context, "规则").block();
    }

    private RuntimeContext turn() {
        return RuntimeContext.builder().userId("alice").put(DataEaseTurn.class, turn).build();
    }

    @Test
    void theSituationFollowsTheRulesForTheUserAndScopeOfTheTurn() {
        when(outlines.context("alice", turn)).thenReturn("\n本轮范围：一张图");
        assertThat(prompt(turn())).isEqualTo("规则\n本轮范围：一张图");
    }

    @Test
    void theFirstVersionHasRulesOfItsOwn() {
        String rules = "平台说明\n" + DataEaseDashboardToolkit.PROMPT.strip() + "\n其他";
        when(outlines.first("alice", turn)).thenReturn(true);
        when(outlines.brief("alice", turn)).thenReturn("\n数据集情况");
        assertThat(middleware.onSystemPrompt(null, turn(), rules).block())
                .isEqualTo("平台说明\n" + DataEaseDashboardToolkit.DRAFT.strip() + "\n其他\n数据集情况");
        // Whatever goes wrong there, the full rules still do.
        when(outlines.brief("alice", turn)).thenThrow(new IllegalStateException("x"));
        when(outlines.context("alice", turn)).thenReturn("\n本轮情况");
        assertThat(middleware.onSystemPrompt(null, turn(), rules).block())
                .isEqualTo(rules + "\n本轮情况");
    }

    @Test
    void otherTurnsAreLeftAlone() {
        assertThat(prompt(RuntimeContext.builder().userId("alice").build())).isEqualTo("规则");
        verifyNoInteractions(outlines);
    }

    @Test
    void laterWordsCarryAReminderOnlyTheModelSees() {
        List<Msg> talk =
                List.of(
                        said(MsgRole.SYSTEM, "规则"),
                        said(MsgRole.USER, "按周看"),
                        said(MsgRole.ASSISTANT, "做不到"),
                        said(MsgRole.USER, "再试试按周看"));
        List<Msg> sent = sent(turn(), talk);
        assertThat(sent.subList(0, 3)).isEqualTo(talk.subList(0, 3));
        assertThat(sent.get(3).getTextContent())
                .startsWith("再试试按周看")
                .contains(DataEaseContextMiddleware.REMINDER.trim());
        assertThat(talk.get(3).getTextContent()).isEqualTo("再试试按周看");
        // Nothing to be misled by yet, and other assistants are left alone.
        assertThat(sent(turn(), talk.subList(0, 2))).isEqualTo(talk.subList(0, 2));
        assertThat(sent(RuntimeContext.builder().userId("alice").build(), talk)).isEqualTo(talk);
    }

    private static Msg said(MsgRole role, String text) {
        return Msg.builder().name("x").role(role).textContent(text).build();
    }

    private List<Msg> sent(RuntimeContext context, List<Msg> messages) {
        List<Msg> out = new ArrayList<>();
        middleware
                .onModelCall(
                        null,
                        context,
                        new ModelCallInput(messages, null, null, null),
                        input -> {
                            out.addAll(input.messages());
                            return Flux.empty();
                        })
                .blockLast();
        return out;
    }

    @Test
    void aFailureIsToldInsteadOfEndingTheTurn() {
        when(outlines.context("alice", turn)).thenThrow(new DatasetException("登录已过期", 401));
        assertThat(prompt(turn())).startsWith("规则").contains("登录已过期").contains("不要猜测字段");
        org.mockito.Mockito.reset(outlines);
        when(outlines.context("alice", turn)).thenThrow(new IllegalStateException("内部细节"));
        assertThat(prompt(turn())).contains("稍后再试").doesNotContain("内部细节");
    }
}
