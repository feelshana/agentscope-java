package io.agentscope.dataagent.web.api;

import io.agentscope.dataagent.web.auth.UserStore;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Semaphore;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/** Fixed operation proxy. Only configured release accounts can reach the private worker. */
@RestController
@RequestMapping("/api/admin/deployment")
public class DeploymentController {
    private static final Set<String> METHODS =
            Set.of("branches", "status", "preview", "tasks", "history", "logs");
    private final String secret;
    private final UserStore users;
    private final Set<String> accounts;
    private final HttpClient client;
    private final URI endpoint;
    private final Semaphore slots = new Semaphore(6);

    public DeploymentController(
            UserStore users,
            @Value("${DATAAGENT_RELEASE_USERS:}") String names,
            @Value("${DATAAGENT_RELEASE_URL:}") String url,
            @Value("${DATAAGENT_RELEASE_SECRET_FILE:}") String secretFile) {
        this.users = users;
        accounts =
                Arrays.stream(names.split(","))
                        .map(String::trim)
                        .filter(n -> !n.isEmpty())
                        .collect(Collectors.toUnmodifiableSet());
        String key = "";
        URI target = null;
        HttpClient transport = null;
        if (!accounts.isEmpty()
                && !secretFile.isBlank()
                && accounts.stream().allMatch(n -> n.matches("[a-zA-Z0-9_.@-]{1,96}"))) {
            try {
                target = URI.create(url);
                if (!"http".equals(target.getScheme())
                        || !Set.of("dataagent-deployer", "127.0.0.1").contains(target.getHost())
                        || target.getPort() < 1024
                        || target.getUserInfo() != null
                        || target.getQuery() != null
                        || target.getFragment() != null
                        || !target.getPath().isEmpty()) throw new IllegalArgumentException();
                key = Files.readString(Path.of(secretFile)).strip();
                if (!key.matches("[0-9a-f]{64}")) throw new IllegalArgumentException();
                transport =
                        HttpClient.newBuilder()
                                .proxy(HttpClient.Builder.NO_PROXY)
                                .connectTimeout(Duration.ofSeconds(3))
                                .build();
            } catch (Exception invalid) {
                org.slf4j.LoggerFactory.getLogger(DeploymentController.class)
                        .warn("Deployment proxy disabled: check private endpoint and service key");
            }
        }
        secret = key;
        client = transport;
        endpoint = target;
    }

    private Mono<String> operator(Authentication auth) {
        if (client == null || auth == null || !auth.isAuthenticated()) return Mono.empty();
        return Mono.fromCallable(
                        () ->
                                users.findById(auth.getName())
                                        .map(UserStore.UserRecord::username)
                                        .filter(accounts::contains)
                                        .orElse(null))
                .subscribeOn(Schedulers.boundedElastic());
    }

    @GetMapping("/access")
    public Mono<Map<String, Object>> access(Authentication auth) {
        return operator(auth)
                .map(user -> Map.<String, Object>of("enabled", true))
                .defaultIfEmpty(Map.of("enabled", false));
    }

    @PostMapping(
            value = "/{action}",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public Mono<ResponseEntity<String>> invoke(
            Authentication auth, @PathVariable String action, @RequestBody String body) {
        if (!METHODS.contains(action) || body.length() > 8192)
            return Mono.just(ResponseEntity.badRequest().build());
        return operator(auth)
                .flatMap(user -> forward(action, user, body))
                .defaultIfEmpty(ResponseEntity.status(403).body("{\"message\":\"无发布权限\"}"));
    }

    private Mono<ResponseEntity<String>> forward(String action, String user, String body) {
        var request =
                HttpRequest.newBuilder(endpoint.resolve("/" + action))
                        .header("X-Operator", user)
                        .header("X-Release-Secret", secret)
                        .header("Content-Type", "application/json")
                        .timeout(Duration.ofSeconds(action.equals("branches") ? 40 : 15))
                        .POST(HttpRequest.BodyPublishers.ofString(body))
                        .build();
        if (!slots.tryAcquire())
            return Mono.just(ResponseEntity.status(429).body("{\"message\":\"发布服务繁忙\"}"));
        return Mono.defer(
                        () ->
                                Mono.fromFuture(
                                        client.sendAsync(
                                                request, HttpResponse.BodyHandlers.ofString())))
                .map(
                        r ->
                                ResponseEntity.status(r.statusCode())
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .body(r.body()))
                .onErrorReturn(
                        ResponseEntity.status(503).body("{\"message\":\"无法连接发布服务，请核实任务状态\"}"))
                .doFinally(signal -> slots.release());
    }
}
