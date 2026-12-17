package io.agentscope.dataagent.web.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.agentscope.dataagent.dataset.AnswerQueryMemory;
import io.agentscope.dataagent.dataset.DatasetException;
import io.agentscope.dataagent.runtime.session.SessionEntry;
import io.agentscope.dataagent.web.session.SessionHistoryService;
import io.agentscope.dataagent.web.share.AgentAccessGuard;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.web.server.ResponseStatusException;

class AnswerFeedbackControllerTest {
    private final SessionController sessions = mock(SessionController.class);
    private final SessionHistoryService history = mock(SessionHistoryService.class);
    private final AnswerQueryMemory memory = mock(AnswerQueryMemory.class);
    private final AnswerFeedbackController controller =
            new AnswerFeedbackController(mock(AgentAccessGuard.class), sessions, history, memory);

    @Test
    void anotherUsersSessionIsRejectedBeforeReadingOrSavingQueries() {
        when(sessions.requireOwnedSession("data-agent", "foreign", "bob"))
                .thenThrow(new ResponseStatusException(HttpStatus.FORBIDDEN));
        var auth = new UsernamePasswordAuthenticationToken("bob", "unused");
        assertThrows(
                ResponseStatusException.class,
                () ->
                        controller
                                .feedback(
                                        "data-agent",
                                        "foreign",
                                        "answer",
                                        new AnswerFeedbackController.Request("UP"),
                                        auth)
                                .block());
        assertThrows(
                ResponseStatusException.class,
                () -> controller.status("data-agent", "foreign", "answer", auth).block());
        assertThrows(
                ResponseStatusException.class,
                () -> controller.statuses("data-agent", "foreign", List.of("a"), auth).block());
        verifyNoInteractions(history, memory);
    }

    @Test
    void batchReadsOneSnapshotForTheOwnedSessionWithoutLoadingMessages() {
        var auth = new UsernamePasswordAuthenticationToken("alice", "unused");
        var entry = mock(SessionEntry.class);
        when(entry.sessionKey()).thenReturn("canonical");
        when(sessions.requireOwnedSession("data-agent", "alias", "alice")).thenReturn(entry);
        var result = Map.of("a", new AnswerQueryMemory.Result("UP", 1, "已赞", "SAVED"));
        when(memory.statuses("alice", "canonical", List.of("a", "b"))).thenReturn(result);
        assertEquals(
                result,
                controller.statuses("data-agent", "alias", List.of("a", "b", "a"), auth).block());
        verify(memory).statuses("alice", "canonical", List.of("a", "b"));
        verifyNoInteractions(history);
    }

    @Test
    void invalidBatchesDoNotReadFeedback() {
        var auth = new UsernamePasswordAuthenticationToken("alice", "unused");
        for (var ids :
                List.of(List.<String>of(), List.of(" "), java.util.Collections.nCopies(51, "a"))) {
            assertThrows(
                    DatasetException.class,
                    () -> controller.statuses("data-agent", "s", ids, auth).block());
        }
        verifyNoInteractions(sessions, history, memory);
    }

    @Test
    void modelingAgentCannotWriteAnswerFeedback() {
        var auth = new UsernamePasswordAuthenticationToken("alice", "unused");
        assertThrows(
                DatasetException.class,
                () ->
                        controller
                                .feedback(
                                        "modeling-agent",
                                        "s",
                                        "a",
                                        new AnswerFeedbackController.Request("UP"),
                                        auth)
                                .block());
        verifyNoInteractions(sessions, history, memory);
    }
}
