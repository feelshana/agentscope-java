package io.agentscope.dataagent.runtime.session;

import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.middleware.ModelCallInput;
import io.agentscope.dataagent.dataset.DatasetException;
import io.agentscope.dataagent.dataset.dataease.DataEaseOutlineService;
import io.agentscope.dataagent.dataset.dataease.DataEaseTurn;
import io.agentscope.dataagent.tools.data.DataEaseDashboardToolkit;
import io.agentscope.harness.agent.middleware.HarnessRuntimeMiddleware;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * Tells the DataEase dashboard assistant where things stand: the stage, what this turn may change,
 * the datasets with what their check found, and the charts there are. With that at hand it can
 * usually write an outline in one call instead of reading fields first.
 */
public final class DataEaseContextMiddleware implements HarnessRuntimeMiddleware {
    private static final Logger log = LoggerFactory.getLogger(DataEaseContextMiddleware.class);
    static final String REMINDER =
            "\n\n（平台附注，不是用户说的，不要提到它：能不能做、图现在是什么样，都只看系统提示，不看前面的对话。"
                    + DataEaseOutlineService.newlyPossible()
                    + "，这些现在都能做；前面说过做不到的，这次直接调用工具去做。"
                    + "用户可能在页面上改过或撤销过，前面说改好了的，系统提示里不是那样就再改一次。）";

    private final Supplier<DataEaseOutlineService> outlines;

    public DataEaseContextMiddleware(Supplier<DataEaseOutlineService> outlines) {
        this.outlines = outlines;
    }

    @Override
    public Mono<String> onSystemPrompt(Agent agent, RuntimeContext context, String currentPrompt) {
        String base = currentPrompt == null ? "" : currentPrompt;
        DataEaseTurn turn = context == null ? null : context.get(DataEaseTurn.class);
        if (turn == null) return Mono.just(base);
        return Mono.fromCallable(() -> told(base, context.getUserId(), turn))
                .subscribeOn(Schedulers.boundedElastic());
    }

    /**
     * What the assistant once said it cannot do outweighs the system prompt in a long conversation,
     * so the words it answers now carry a reminder. Only the model sees it: neither the stored
     * conversation nor the page does.
     */
    @Override
    public Flux<AgentEvent> onModelCall(
            Agent agent,
            RuntimeContext context,
            ModelCallInput input,
            Function<ModelCallInput, Flux<AgentEvent>> next) {
        if (context == null || context.get(DataEaseTurn.class) == null) return next.apply(input);
        List<Msg> messages = new ArrayList<>(input.messages());
        for (int i = messages.size() - 1; i >= 0; i--) {
            Msg message = messages.get(i);
            if (message.getRole() != MsgRole.USER) continue;
            // The first words of a conversation have no earlier answers to be misled by.
            if (messages.subList(0, i).stream().noneMatch(m -> m.getRole() == MsgRole.ASSISTANT))
                return next.apply(input);
            List<ContentBlock> content = new ArrayList<>(message.getContent());
            content.add(TextBlock.builder().text(REMINDER).build());
            messages.set(i, message.withContent(content));
            return next.apply(
                    new ModelCallInput(messages, input.tools(), input.options(), input.model()));
        }
        return next.apply(input);
    }

    /**
     * For the first version of a page the rules about changing one only take attention and time, so
     * a short set of its own takes their place.
     */
    private String told(String base, String userId, DataEaseTurn turn) {
        String rules = DataEaseDashboardToolkit.PROMPT.strip();
        if (base.contains(rules) && first(userId, turn))
            try {
                return base.replace(rules, DataEaseDashboardToolkit.DRAFT.strip())
                        + outlines.get().brief(userId, turn);
            } catch (RuntimeException e) {
                log.warn("The short brief failed, going on with the full one", e);
            }
        return base + situation(userId, turn);
    }

    private boolean first(String userId, DataEaseTurn turn) {
        try {
            return outlines.get().first(userId, turn);
        } catch (RuntimeException e) {
            return false;
        }
    }

    private String situation(String userId, DataEaseTurn turn) {
        try {
            return outlines.get().context(userId, turn);
        } catch (DatasetException e) {
            return "\n\n## 本轮情况\n平台没能读到：" + e.getMessage() + "。把这个原因告诉用户，不要猜测字段。\n";
        } catch (RuntimeException e) {
            log.warn("Reading the DataEase dashboard situation failed", e);
            return "\n\n## 本轮情况\n平台暂时读不到数据集和图表，请用工具读取；读不到就请用户稍后再试。\n";
        }
    }
}
