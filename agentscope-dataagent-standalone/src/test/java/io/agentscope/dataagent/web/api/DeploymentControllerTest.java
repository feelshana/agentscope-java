package io.agentscope.dataagent.web.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.sun.net.httpserver.HttpServer;
import io.agentscope.dataagent.web.auth.UserStore;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.security.core.Authentication;

class DeploymentControllerTest {
    @Test
    void disabledOrInvalidProxyCannotForward() {
        var users = mock(UserStore.class);
        for (String names : new String[] {"", "alice,bob,eve"}) {
            var c = new DeploymentController(users, names, "http://example.invalid:18090", "");
            assertEquals(false, c.access(null).block().get("enabled"));
            assertEquals(403, c.invoke(null, "tasks", "{}").block().getStatusCode().value());
            assertEquals(400, c.invoke(null, "../tasks", "{}").block().getStatusCode().value());
            assertEquals(
                    400,
                    c.invoke(null, "status", "x".repeat(8193)).block().getStatusCode().value());
        }
        verifyNoInteractions(users);
    }

    @Test
    void usesStoredLoginWhitelistAndInternalSecret(@TempDir Path dir) throws Exception {
        var auth = mock(Authentication.class);
        when(auth.isAuthenticated()).thenReturn(true);
        when(auth.getName()).thenReturn("uid");
        var users = mock(UserStore.class);
        String key = "d".repeat(64);
        var secret = Files.writeString(dir.resolve("secret"), key);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(
                "/status",
                ex -> {
                    var headers = ex.getRequestHeaders();
                    boolean valid =
                            "alice".equals(headers.getFirst("X-Operator"))
                                    && key.equals(headers.getFirst("X-Release-Secret"));
                    ex.sendResponseHeaders(valid ? 200 : 403, -1);
                    ex.close();
                });
        server.start();
        try {
            String endpoint = "http://127.0.0.1:" + server.getAddress().getPort();
            var c = new DeploymentController(users, "eve,bob,alice", endpoint, secret.toString());
            when(users.findById("uid"))
                    .thenReturn(
                            Optional.of(new UserStore.UserRecord("uid", "alice", "", List.of())));
            assertEquals(true, c.access(auth).block().get("enabled"));
            assertEquals(200, c.invoke(auth, "status", "{}").block().getStatusCode().value());
            when(users.findById("uid"))
                    .thenReturn(
                            Optional.of(
                                    new UserStore.UserRecord(
                                            "uid", "other", "", List.of("admin"))));
            assertEquals(false, c.access(auth).block().get("enabled"));
            assertEquals(403, c.invoke(auth, "status", "{}").block().getStatusCode().value());
        } finally {
            server.stop(0);
        }
    }
}
