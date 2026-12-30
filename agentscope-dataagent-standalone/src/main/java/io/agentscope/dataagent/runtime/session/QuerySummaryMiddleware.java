package io.agentscope.dataagent.runtime.session;

import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.ExceedMaxItersEvent;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.middleware.AgentInput;
import io.agentscope.core.middleware.ModelCallInput;
import io.agentscope.harness.agent.middleware.HarnessRuntimeMiddleware;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import reactor.core.publisher.Flux;

/** Keep the query agent's native end-of-budget summary grounded in this turn's receipts. */
public final class QuerySummaryMiddleware implements HarnessRuntimeMiddleware {
    static final String SUMMARY =
            "本轮分析已达到执行轮次上限。请直接用简体中文总结，不再调用工具。"
                    + "先列出能确认的未完成事项和原因，再汇总已有结果并注明来源。"
                    + "只依据本轮查询和计算实际返回的口径、维度与数据。查看表结构不代表已取数，"
                    + "同名工具后来成功不代表原任务已完成。对截断结果说明限制，不据此推断全量。"
                    + "无法核实的事项明确写为待核实，不猜测缺项、完成比例或中断原因。";

    @Override
    public Flux<AgentEvent> onAgent(
            Agent agent,
            RuntimeContext context,
            AgentInput input,
            Function<AgentInput, Flux<AgentEvent>> next) {
        return next.apply(input)
                .doOnNext(
                        event -> {
                            if (event instanceof ExceedMaxItersEvent limit)
                                context.put(ExceedMaxItersEvent.class, limit);
                        })
                .doFinally(signal -> context.put(ExceedMaxItersEvent.class, null));
    }

    @Override
    public Flux<AgentEvent> onModelCall(
            Agent agent,
            RuntimeContext context,
            ModelCallInput input,
            Function<ModelCallInput, Flux<AgentEvent>> next) {
        if (context.get(ExceedMaxItersEvent.class) == null) return next.apply(input);
        var messages = new ArrayList<>(input.messages());
        messages.add(Msg.builder().role(MsgRole.SYSTEM).textContent(SUMMARY).build());
        // Earlier middleware can add scoped Wren tools even to a tool-free summary call.
        return next.apply(new ModelCallInput(messages, List.of(), input.options(), input.model()));
    }
}
