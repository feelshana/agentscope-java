package io.agentscope.dataagent.dataset.dataease;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import io.agentscope.dataagent.dataset.DatasetException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class SelfReportClientTest {

    @Test
    void anUnreachableSelfReportIsSaidInPlainWords() throws Exception {
        int closed;
        try (var socket = new java.net.ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            closed = socket.getLocalPort();
        }
        DataEaseProperties properties = new DataEaseProperties();
        properties.setSdarUrl("http://127.0.0.1:" + closed + "/sdar");
        SelfReportClient client = new SelfReportClient(properties, new ObjectMapper());
        assertThatThrownBy(() -> client.currentUser(new SelfReportIdentity("session-1", "token-1")))
                .isInstanceOf(DatasetException.class)
                .hasMessage("连不上自助报表，请检查网络后重试");
        assertThat(
                        DataEaseClient.unreachable(
                                "自助报表",
                                new java.net.http.HttpTimeoutException("request timed out")))
                .hasMessage("自助报表响应超时，请稍后重试");
    }

    @Test
    void deleteIsAnEmptyPostWithTheUsersLoginAndARefusalIsReported() throws Exception {
        List<String> requests = new ArrayList<>();
        List<String> replies =
                new ArrayList<>(
                        List.of(
                                "{\"rspcode\":200,\"success\":true,\"data\":null}",
                                "{\"rspcode\":500,\"success\":false,\"desc\":\"无权限\"}"));
        HttpServer server =
                HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext(
                "/",
                exchange -> {
                    int size = exchange.getRequestBody().readAllBytes().length;
                    requests.add(
                            exchange.getRequestMethod()
                                    + " "
                                    + exchange.getRequestURI()
                                    + " "
                                    + size
                                    + " "
                                    + exchange.getRequestHeaders().getFirst("Cookie"));
                    byte[] reply = replies.remove(0).getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(200, reply.length);
                    exchange.getResponseBody().write(reply);
                    exchange.close();
                });
        server.start();
        try {
            DataEaseProperties properties = new DataEaseProperties();
            properties.setSdarUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/sdar");
            SelfReportClient client = new SelfReportClient(properties, new ObjectMapper());
            SelfReportIdentity identity = new SelfReportIdentity("session-1", "token-1");

            client.deleteDashboard(identity, "1333068123334643712");
            assertThatThrownBy(() -> client.deleteDashboard(identity, "2"))
                    .isInstanceOf(DatasetException.class)
                    .hasMessageContaining("无权限");

            assertThat(requests.get(0))
                    .isEqualTo(
                            "POST /sdar/rest/dashboard/delete/1333068123334643712 0 "
                                    + properties.getBiSessionCookie()
                                    + "=session-1");
        } finally {
            server.stop(0);
        }
    }
}
