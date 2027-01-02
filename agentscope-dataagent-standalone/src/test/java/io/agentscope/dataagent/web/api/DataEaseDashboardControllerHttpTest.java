package io.agentscope.dataagent.web.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.agentscope.dataagent.dataset.DatasetException;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardEdit;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardService;
import io.agentscope.dataagent.dataset.dataease.DataEaseOutlineEdit;
import io.agentscope.dataagent.dataset.dataease.DataEaseOutlineService;
import io.agentscope.dataagent.dataset.dataease.DataEaseProperties;
import io.agentscope.dataagent.dataset.dataease.SelfReportSignedOutException;
import io.agentscope.dataagent.web.share.AgentAccessGuard;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;

/** The bodies the page really sends, read by the server's own JSON settings. */
class DataEaseDashboardControllerHttpTest {
    private final DataEaseOutlineService outlines = mock(DataEaseOutlineService.class);
    private final WebTestClient http =
            WebTestClient.bindToController(
                            new DataEaseDashboardController(
                                    mock(DataEaseDashboardService.class),
                                    outlines,
                                    mock(AgentAccessGuard.class),
                                    new DataEaseProperties()))
                    .webFilter(
                            (exchange, chain) ->
                                    chain.filter(
                                            exchange.mutate()
                                                    .principal(
                                                            Mono.just(
                                                                    new UsernamePasswordAuthenticationToken(
                                                                            "alice", "",
                                                                            List.of())))
                                                    .build()))
                    .build();

    private WebTestClient.ResponseSpec send(
            org.springframework.http.HttpMethod method, String path, String body) {
        return http.method(method)
                .uri("/api/dataease/sessions/c1" + path)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(body)
                .exchange();
    }

    private WebTestClient.ResponseSpec patch(String body) {
        return send(org.springframework.http.HttpMethod.PATCH, "/outline", body);
    }

    @Test
    void anEditNamesOnlyWhatChanges() {
        patch("{\"version\":7,\"edit\":{\"update\":[{\"id\":\"c3\",\"limit\":5}]}}")
                .expectStatus()
                .isOk();
        var edit = ArgumentCaptor.forClass(DataEaseOutlineEdit.class);
        verify(outlines).patch(eq("alice"), eq("c1"), eq(7), edit.capture());
        assertThat(edit.getValue().update().get(0).limit()).isEqualTo(5);
        assertThat(edit.getValue().update().get(0).dateFilter()).isNull();
        assertThat(edit.getValue().add()).isNull();
    }

    @Test
    void undoStartAndBuildComeWithoutTheOtherFields() {
        patch("{\"version\":8,\"undo\":true}").expectStatus().isOk();
        verify(outlines).undo("alice", "c1", 8);
        var post = org.springframework.http.HttpMethod.POST;
        send(post, "/outline", "{\"mode\":\"empty\"}").expectStatus().isOk();
        verify(outlines).start("alice", "c1", "empty", null);
        send(post, "/build", "{\"version\":9}").expectStatus().isOk();
        verify(outlines).build("alice", "c1", 9, null, null);
        send(post, "/edits", "{\"swap\":[[\"1\",\"2\"]]}").expectStatus().isOk();
        verify(outlines).edit(eq("alice"), eq("c1"), any(DataEaseDashboardEdit.class));
    }

    @Test
    void aMissingVersionIsSaidAndAConflictKeepsItsStatus() {
        patch("{\"edit\":{\"title\":\"x\"}}").expectStatus().isBadRequest();
        verifyNoInteractions(outlines);
        when(outlines.patch(any(), any(), eq(1), any()))
                .thenThrow(new DatasetException("大纲刚刚在别处改过", 409));
        patch("{\"version\":1,\"edit\":{\"title\":\"x\"}}").expectStatus().isEqualTo(409);
    }

    /** 401 would make the page drop the platform's own login, and the draft with it. */
    @Test
    void anExpiredSelfReportLoginIsNoExpiredPlatformLogin() {
        when(outlines.patch(any(), any(), eq(2), any()))
                .thenThrow(new SelfReportSignedOutException("自助报表登录已过期"));
        patch("{\"version\":2,\"edit\":{\"title\":\"x\"}}")
                .expectStatus()
                .isEqualTo(424)
                .expectBody()
                .jsonPath("$.code")
                .isEqualTo("SELF_REPORT_SIGNED_OUT")
                .jsonPath("$.message")
                .isEqualTo("自助报表登录已过期");
    }
}
