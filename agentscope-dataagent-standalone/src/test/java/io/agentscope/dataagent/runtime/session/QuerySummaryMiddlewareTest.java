package io.agentscope.dataagent.runtime.session;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.ReActAgent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentResultEvent;
import io.agentscope.core.event.ExceedMaxItersEvent;
import io.agentscope.core.message.GenerateReason;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.Model;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.Toolkit;
import io.agentscope.harness.agent.middleware.TranscriptMiddleware;
import io.agentscope.harness.agent.workspace.WorkspaceManager;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import reactor.core.publisher.Flux;

class QuerySummaryMiddlewareTest {
    public static class Tools {
        @Tool(name = "lookup", description = "查询测试数据")
        public String lookup() {
            return "3";
        }
    }

    @Test
    void nativeLimitRestrictsOnlyTheSummaryAndSurvivesHistoryProjection(@TempDir Path root)
            throws Exception {
        var model = mock(Model.class);
        var toolkit = new Toolkit();
        toolkit.registerTool(new Tools());
        var requests = new ArrayList<List<Msg>>();
        var toolCounts = new ArrayList<Integer>();
        when(model.getModelName()).thenReturn("local-test");
        when(model.stream(anyList(), anyList(), any()))
                .thenAnswer(
                        call -> {
                            requests.add(List.copyOf(call.getArgument(0)));
                            toolCounts.add(call.<List<?>>getArgument(1).size());
                            var result =
                                    requests.size() == 1
                                            ? ToolUseBlock.builder()
                                                    .id("t")
                                                    .name("lookup")
                                                    .input(Map.of())
                                                    .build()
                                            : TextBlock.builder().text("已获得部分结果").build();
                            return Flux.just(
                                    ChatResponse.builder().content(List.of(result)).build());
                        });
        var context = RuntimeContext.builder().sessionId("case").build();
        try (var workspace = new WorkspaceManager(root)) {
            var agent =
                    ReActAgent.builder()
                            .name("query")
                            .toolkit(toolkit)
                            .model(model)
                            .middleware(new QuerySummaryMiddleware())
                            .middleware(new TranscriptMiddleware(workspace))
                            .maxIters(1)
                            .build();
            var user = Msg.builder().role(MsgRole.USER).textContent("MAX_ITERATIONS").build();
            var events =
                    agent.streamEvents(List.of(user), context)
                            .collectList()
                            .block(Duration.ofSeconds(10));
            assertThat(events)
                    .anyMatch(
                            e -> e instanceof ExceedMaxItersEvent limit && limit.getMaxIters() == 1)
                    .anyMatch(
                            e ->
                                    e instanceof AgentResultEvent r
                                            && r.getResult().getGenerateReason()
                                                    == GenerateReason.MAX_ITERATIONS);
        }
        assertThat(requests).hasSize(2);
        assertThat(requests.get(0))
                .noneMatch(m -> QuerySummaryMiddleware.SUMMARY.equals(m.getTextContent()));
        assertThat(requests.get(1))
                .anyMatch(m -> QuerySummaryMiddleware.SUMMARY.equals(m.getTextContent()));
        assertThat(toolCounts.get(0)).isPositive();
        assertThat(toolCounts.get(1)).isZero();
        assertThat(context.get(ExceedMaxItersEvent.class)).isNull();
        var turns =
                SessionTurnParser.parse(
                        Files.readString(root.resolve("agents/query/sessions/case.jsonl")));
        assertThat(turns).filteredOn(t -> t.stopReason() != null).hasSize(1);
        var last = turns.get(turns.size() - 1);
        assertThat(last.stopReason()).isEqualTo("MAX_ITERATIONS");
        assertThat(last.maxIters()).isEqualTo(1);
        var json = new ObjectMapper();
        assertThat(json.readValue(json.writeValueAsString(last), SessionTurnParser.TurnEntry.class))
                .isEqualTo(last);
    }
}
