package io.agentscope.dataagent.web.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardService;
import io.agentscope.dataagent.dataset.dataease.DataEaseOutlineService;
import io.agentscope.dataagent.dataset.dataease.DataEaseProperties;
import io.agentscope.dataagent.web.share.AgentAccessGuard;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpCookie;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;

class DataEaseDashboardControllerIdentityTest {

    private DataEaseDashboardController controller(DataEaseProperties properties) {
        return new DataEaseDashboardController(
                mock(DataEaseDashboardService.class),
                mock(DataEaseOutlineService.class),
                mock(AgentAccessGuard.class),
                properties);
    }

    private static DataEaseProperties selfReport() {
        DataEaseProperties p = new DataEaseProperties();
        p.setSaveMode("selfreport");
        p.setDevBiSession("dev-session");
        p.setDevDeToken("dev-token");
        return p;
    }

    @Test
    void sharedDomainRequestUsesTheBrowsersCookieAndPageToken() {
        var exchange =
                MockServerWebExchange.from(
                        MockServerHttpRequest.get("/api/dataease/status")
                                .cookie(new HttpCookie("easyBiSession", "real-session"))
                                .header("X-DE-TOKEN", "page-token"));

        var identity = controller(selfReport()).identity(exchange);

        assertThat(identity.biSession()).isEqualTo("real-session");
        assertThat(identity.deToken()).isEqualTo("page-token");
        assertThat(identity.toString()).doesNotContain("real-session", "page-token");
    }

    @Test
    void localPageWithoutCookieFallsBackToDevelopmentLogin() {
        var exchange =
                MockServerWebExchange.from(MockServerHttpRequest.get("/api/dataease/status"));

        var identity = controller(selfReport()).identity(exchange);

        assertThat(identity.biSession()).isEqualTo("dev-session");
        assertThat(identity.deToken()).isEqualTo("dev-token");
    }

    @Test
    void standardModeTakesNoSelfReportLogin() {
        var exchange =
                MockServerWebExchange.from(
                        MockServerHttpRequest.get("/x")
                                .cookie(new HttpCookie("easyBiSession", "real-session")));
        assertThat(controller(new DataEaseProperties()).identity(exchange)).isNull();
    }
}
