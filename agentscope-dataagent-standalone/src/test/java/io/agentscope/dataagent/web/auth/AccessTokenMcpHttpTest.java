package io.agentscope.dataagent.web.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.dataagent.dataset.DatasetException;
import io.agentscope.dataagent.dataset.IamGroupAuthorization;
import io.agentscope.dataagent.dataset.IamGroupService;
import io.agentscope.dataagent.dataset.KnowledgeBaseAccessService;
import io.agentscope.dataagent.dataset.KnowledgeBaseOperations;
import io.agentscope.dataagent.web.api.AccessTokenController;
import io.agentscope.dataagent.web.api.ChatController;
import io.agentscope.dataagent.web.config.SecurityConfig;
import io.agentscope.dataagent.web.mcp.McpController;
import io.agentscope.dataagent.web.mcp.McpSkillController;
import io.agentscope.dataagent.web.persistence.jpa.AccessTokenRepository;
import io.agentscope.dataagent.web.persistence.jpa.DatasetGroupEntity;
import io.agentscope.dataagent.web.persistence.jpa.DatasetGroupRepository;
import io.agentscope.dataagent.web.persistence.jpa.JpaUserStore;
import io.agentscope.dataagent.web.persistence.jpa.UserEntity;
import io.agentscope.dataagent.web.persistence.jpa.UserEntityRepository;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipInputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.security.core.Authentication;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import reactor.core.publisher.Mono;

/** spec184: what an access token opens, for whom and for how long, over real HTTP. */
@SpringBootTest(
        classes = AccessTokenMcpHttpTest.App.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.datasource.url=jdbc:h2:mem:access_token_mcp;DB_CLOSE_DELAY=-1",
            "spring.jpa.hibernate.ddl-auto=create-drop",
            "spring.sql.init.mode=never",
            "dataagent.jwt.secret=access-token-http-test-secret-at-least-32-bytes",
            "dataagent.public-url=https://data.example.com/app/"
        })
@ActiveProfiles("h2")
@Tag("integration")
@ExtendWith(OutputCaptureExtension.class)
class AccessTokenMcpHttpTest {
    private static final Instant START = Instant.parse("2026-12-30T02:00:00Z");

    static class TestClock extends Clock {
        volatile Instant now = START;

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    @Configuration
    @EnableAutoConfiguration
    @EntityScan(basePackageClasses = UserEntity.class)
    @EnableJpaRepositories(basePackageClasses = UserEntityRepository.class)
    @Import({
        SecurityConfig.class,
        JwtService.class,
        KnowledgeBaseAccessService.class,
        IamGroupAuthorization.class,
        AccessTokenController.class,
        McpController.class,
        McpSkillController.class
    })
    static class App {
        @Bean
        TestClock testClock() {
            return new TestClock();
        }

        @Bean
        AccessTokenService accessTokens(
                AccessTokenRepository tokens, UserStore users, TestClock clock) {
            return new AccessTokenService(tokens, users, clock);
        }

        @Bean
        UserStore users(UserEntityRepository repository) {
            return new JpaUserStore(repository, false);
        }

        @Bean
        IamGroupService iamGroupService() {
            return mock(IamGroupService.class);
        }

        @Bean
        KnowledgeBaseOperations operations() {
            return mock(KnowledgeBaseOperations.class);
        }
    }

    @Value("${local.server.port}")
    int port;

    @Autowired UserStore users;
    @Autowired UserEntityRepository userRows;
    @Autowired AccessTokenRepository rows;
    @Autowired DatasetGroupRepository groups;
    @Autowired JwtService jwt;
    @MockitoBean ChatController chat;
    @Autowired TestClock clock;
    private final ObjectMapper json = new ObjectMapper();
    private final HttpClient client = HttpClient.newHttpClient();

    @BeforeEach
    void answerEveryQuestion() {
        clock.now = START;
        reset(chat);
        when(chat.send(any(), any(), any()))
                .thenAnswer(
                        call -> {
                            ChatController.ChatRequest request = call.getArgument(1);
                            return Mono.just(
                                    new ChatController.ChatResponse(
                                            "在订会员 1.23 亿。", request.sessionKey()));
                        });
    }

    @Test
    void aTokenAsksItsTopicAndOpensNothingElse(CapturedOutput output) throws Exception {
        String user = user("user", "admin");
        String topic = topic(user, "考核主题", 1);
        String token = issue(user);

        JsonNode initialized =
                rpc(topic, token, "initialize", Map.of("protocolVersion", "2025-06-18"));
        assertThat(initialized.at("/result/protocolVersion").asText()).isEqualTo("2025-06-18");
        assertThat(initialized.at("/result/capabilities").has("tools")).isTrue();
        JsonNode tool = rpc(topic, token, "tools/list", Map.of()).at("/result/tools/0");
        assertThat(tool.path("name").asText()).isEqualTo("ask_data");
        assertThat(tool.path("description").asText()).contains("考核主题");
        var answer = ask(topic, token, "会员规模", null);
        assertThat(answer.path("isError").asBoolean()).isFalse();
        assertThat(text(answer)).startsWith("在订会员 1.23 亿。");

        // Even an administrator's token carries no role into the platform.
        var auth = ArgumentCaptor.forClass(Authentication.class);
        var request = ArgumentCaptor.forClass(ChatController.ChatRequest.class);
        verify(chat).send(eq("data-agent"), request.capture(), auth.capture());
        assertThat(auth.getValue().getPrincipal()).isEqualTo(user);
        assertThat(auth.getValue().getAuthorities())
                .extracting(Object::toString)
                .containsExactly("SCOPE_ask");
        assertThat(request.getValue().groupIds()).containsExactly(topic);
        assertThat(request.getValue().message()).isEqualTo("会员规模");

        for (String path :
                List.of(
                        "/api/access-token",
                        "/api/agents/data-agent/sessions/inbox-page",
                        "/api/admin/usage",
                        "/api/mcp/" + topic + "/more"))
            assertThat(send("GET", path, null, token).statusCode()).as(path).isEqualTo(401);
        assertThat(send("GET", "/api/mcp/" + topic, null, token).statusCode()).isEqualTo(405);
        assertThat(send("POST", "/api/mcp/" + topic + "?token=" + token, "{}", null).statusCode())
                .isEqualTo(401);
        assertThat(send("POST", "/api/mcp/" + topic, "{}", null).statusCode()).isEqualTo(401);
        assertThat(send("POST", "/api/mcp/" + topic, "{}", signIn(user)).statusCode())
                .as("a sign-in token does not open the MCP address")
                .isEqualTo(403);
        assertThat(send("POST", "/api/mcp/" + topic, "not json", token).statusCode())
                .isEqualTo(400);

        assertThat(rows.findById(user).orElseThrow().getTokenHash())
                .hasSize(64)
                .doesNotContain(token.substring(4));
        assertThat(send("GET", "/api/access-token", null, signIn(user)).body())
                .contains("\"exists\":true", "\"lastUsedAt\":\"2026-12-30T02:00:00Z\"")
                .doesNotContain(token);
        assertThat(output.getAll()).doesNotContain(token);
    }

    @Test
    void aTokenLastsThirtyDaysAndRenewalKeepsTheClientConfiguration() throws Exception {
        String user = user("user");
        String topic = topic(user, "续期主题", 1);
        String token = issue(user);

        assertThat(text(ask(topic, token, "会员规模", null))).doesNotContain("续期");
        clock.now = START.plus(Duration.ofDays(29));
        var late = ask(topic, token, "会员规模", null);
        assertThat(late.path("isError").asBoolean()).isFalse();
        assertThat(text(late)).contains("接入令牌 1 月 29 日到期");
        assertThat(text(ask(topic, token, "哪些没达标", UUID.randomUUID().toString())))
                .as("a follow-up does not repeat the reminder")
                .doesNotContain("到期");

        clock.now = START.plus(Duration.ofDays(30)).minusSeconds(1);
        assertThat(ask(topic, token, "会员规模", null).path("isError").asBoolean()).isFalse();
        reset(chat);
        clock.now = START.plus(Duration.ofDays(30));
        var expired = ask(topic, token, "会员规模", null);
        assertThat(expired.path("isError").asBoolean()).isTrue();
        assertThat(text(expired)).contains("接入令牌已过期", "续期").doesNotContain("续期主题");
        assertThat(rpc(topic, token, "tools/list", Map.of()).toString())
                .contains("ask_data")
                .doesNotContain("续期主题");
        verify(chat, never()).send(any(), any(), any());

        assertThat(send("POST", "/api/access-token/renew", null, signIn(user)).body())
                .contains("\"expired\":false", "\"token\":null");
        answerNow();
        assertThat(ask(topic, token, "会员规模", null).path("isError").asBoolean()).isFalse();
    }

    @Test
    void replacedRevokedAndOrphanedTokensStopAtOnce() throws Exception {
        String user = user("user");
        String topic = topic(user, "撤销主题", 1);
        String first = issue(user);
        String second = issue(user);
        assertThat(status(topic, first)).isEqualTo(401);
        assertThat(status(topic, second)).isEqualTo(200);

        assertThat(send("DELETE", "/api/access-token", null, signIn(user)).body())
                .contains("\"exists\":false");
        assertThat(status(topic, second)).isEqualTo(401);
        assertThat(send("POST", "/api/access-token/renew", null, signIn(user)).statusCode())
                .isEqualTo(404);

        String third = issue(user);
        assertThat(status(topic, third)).isEqualTo(200);
        userRows.deleteById(user);
        assertThat(status(topic, third)).isEqualTo(401);
    }

    @Test
    void topicsTheUserMayNotAskAreRefusedWithoutNamingThem() throws Exception {
        String owner = user("user");
        String reader = user("user");
        String token = issue(reader);
        String hidden = topic(owner, "别人的主题", 1);
        String draft = topic(reader, "未发布主题", 0);
        String own = topic(reader, "自己的主题", 1);

        String unknown = text(ask(UUID.randomUUID().toString(), token, "会员规模", null));
        for (String topic : List.of(hidden, draft)) {
            var refused = ask(topic, token, "会员规模", null);
            assertThat(refused.path("isError").asBoolean()).isTrue();
            assertThat(text(refused)).isEqualTo(unknown);
            assertThat(rpc(topic, token, "tools/list", Map.of()).toString())
                    .doesNotContain("别人的主题", "未发布主题");
        }
        verify(chat, never()).send(any(), any(), any());

        // Access withdrawn while the question waits in the queue is reported the same way.
        reset(chat);
        when(chat.send(any(), any(), any()))
                .thenReturn(Mono.error(new DatasetException("知识库不存在或未授权", 404)));
        var withdrawn = ask(own, token, "会员规模", null);
        assertThat(withdrawn.path("isError").asBoolean()).isTrue();
        assertThat(text(withdrawn)).isEqualTo(unknown);
        reset(chat);
        when(chat.send(any(), any(), any()))
                .thenReturn(Mono.error(new IllegalStateException("jdbc:mysql://internal")));
        assertThat(text(ask(own, token, "会员规模", null))).doesNotContain("jdbc");
    }

    @Test
    void theSkillPackageIsOnlyForTopicsTheSignedInUserMayAsk() throws Exception {
        String owner = user("user");
        String reader = user("user");
        String own = topic(reader, "自己的主题", 1);
        var response =
                client.send(
                        HttpRequest.newBuilder(
                                        URI.create(
                                                "http://localhost:"
                                                        + port
                                                        + "/api/mcp-skill/"
                                                        + own))
                                .header("Authorization", "Bearer " + signIn(reader))
                                .build(),
                        HttpResponse.BodyHandlers.ofByteArray());
        assertThat(response.statusCode()).isEqualTo(200);
        String name = "askdata-" + own.substring(0, 4);
        assertThat(response.headers().firstValue("Content-Disposition").orElse(""))
                .contains("\"" + name + ".zip\"");
        try (var zip = new ZipInputStream(new ByteArrayInputStream(response.body()))) {
            assertThat(zip.getNextEntry().getName()).isEqualTo(name + "/SKILL.md");
            assertThat(new String(zip.readAllBytes(), StandardCharsets.UTF_8))
                    .startsWith("---\nname: " + name + "\n")
                    .contains("自己的主题")
                    .doesNotContain("{{");
            assertThat(zip.getNextEntry()).isNull();
        }

        String hidden = topic(owner, "别人的主题", 1);
        String draft = topic(reader, "未发布主题", 0);
        for (String topic : List.of(hidden, draft, UUID.randomUUID().toString())) {
            var refused = send("GET", "/api/mcp-skill/" + topic, null, signIn(reader));
            assertThat(refused.statusCode()).isEqualTo(404);
            assertThat(refused.body()).doesNotContain("别人的主题", "未发布主题");
        }
        assertThat(send("GET", "/api/mcp-skill/" + own, null, null).statusCode()).isEqualTo(401);
        assertThat(send("GET", "/api/mcp-skill/" + own, null, issue(reader)).statusCode())
                .as("an access token only asks questions")
                .isEqualTo(401);
    }

    @Test
    void followUpsKeepTheConversationAndCommandsAreNotRun() throws Exception {
        String user = user("user");
        String topic = topic(user, "追问主题", 1);
        String token = issue(user);
        String conversation = UUID.randomUUID().toString();
        ask(topic, token, "哪些没达标", conversation);
        ask(topic, token, "/reset 会员规模", "上一个会话");
        var request = ArgumentCaptor.forClass(ChatController.ChatRequest.class);
        verify(chat, org.mockito.Mockito.times(2)).send(any(), request.capture(), any());
        assertThat(request.getAllValues().get(0).sessionKey()).isEqualTo(conversation);
        assertThat(UUID.fromString(request.getAllValues().get(1).sessionKey()))
                .isNotEqualTo(UUID.fromString(conversation));
        assertThat(request.getAllValues().get(1).message()).isEqualTo("reset 会员规模");
        assertThat(ask(topic, token, " / ", null).path("isError").asBoolean()).isTrue();
    }

    @Test
    void cancellingOrDisconnectingReleasesTheQuestion() throws Exception {
        String user = user("user");
        String topic = topic(user, "取消主题", 1);
        String token = issue(user);
        String session =
                post(topic, token, null, message(0, "initialize", Map.of()))
                        .headers()
                        .firstValue("Mcp-Session-Id")
                        .orElseThrow();
        for (boolean notified : List.of(true, false)) {
            var started = new CountDownLatch(1);
            var released = new CountDownLatch(1);
            reset(chat);
            when(chat.send(any(), any(), any()))
                    .thenReturn(
                            Mono.<ChatController.ChatResponse>never()
                                    .doOnSubscribe(ignored -> started.countDown())
                                    .doOnCancel(released::countDown));
            var response =
                    client.send(
                            build(
                                    topic,
                                    token,
                                    session,
                                    message(7, "tools/call", question("会员规模", null))),
                            HttpResponse.BodyHandlers.ofInputStream());
            InputStream body = response.body();
            // The connection carries bytes before the platform has an answer.
            assertThat(body.read()).isEqualTo(':');
            assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
            if (notified)
                assertThat(
                                post(
                                                topic,
                                                token,
                                                session,
                                                "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/cancelled\",\"params\":{\"requestId\":7}}")
                                        .statusCode())
                        .isEqualTo(202);
            else body.close();
            assertThat(released.await(15, TimeUnit.SECONDS)).as("notified=" + notified).isTrue();
        }
    }

    private void answerNow() {
        when(chat.send(any(), any(), any()))
                .thenReturn(
                        Mono.just(
                                new ChatController.ChatResponse(
                                        "好", UUID.randomUUID().toString())));
    }

    private String user(String... roles) {
        String id = UUID.randomUUID().toString();
        users.createUser(id, "user-" + id, "unused", List.of(roles));
        return id;
    }

    private String topic(String owner, String name, int version) {
        var group = new DatasetGroupEntity(UUID.randomUUID().toString(), owner, name, null);
        group.setMdlVersion(version);
        return groups.save(group).getId();
    }

    private String signIn(String user) {
        return jwt.generate(user, user, List.of("user", "admin"));
    }

    private String issue(String user) throws Exception {
        var response = send("POST", "/api/access-token", null, signIn(user));
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("Cache-Control").orElse("")).contains("no-store");
        String token = json.readTree(response.body()).path("token").asText();
        assertThat(token).startsWith("dak_").hasSizeGreaterThan(40);
        return token;
    }

    private int status(String topic, String token) throws Exception {
        return post(topic, token, null, message(1, "tools/list", Map.of())).statusCode();
    }

    private JsonNode ask(String topic, String token, String question, String conversation)
            throws Exception {
        return rpc(topic, token, "tools/call", question(question, conversation)).path("result");
    }

    private static Map<String, Object> question(String question, String conversation) {
        return Map.of(
                "name",
                "ask_data",
                "arguments",
                conversation == null
                        ? Map.of("question", question)
                        : Map.of("question", question, "conversation_id", conversation));
    }

    private static String text(JsonNode result) {
        return result.at("/content/0/text").asText();
    }

    private String message(int id, String method, Map<String, Object> params) throws Exception {
        return json.writeValueAsString(
                Map.of("jsonrpc", "2.0", "id", id, "method", method, "params", params));
    }

    private JsonNode rpc(String topic, String token, String method, Map<String, Object> params)
            throws Exception {
        var response = post(topic, token, null, message(3, method, params));
        assertThat(response.statusCode()).isEqualTo(200);
        String data =
                response.body()
                        .lines()
                        .filter(line -> line.startsWith("data:"))
                        .findFirst()
                        .orElseThrow();
        JsonNode body = json.readTree(data.substring(5));
        assertThat(body.path("id").asInt()).isEqualTo(3);
        return body;
    }

    private HttpResponse<String> post(String topic, String token, String session, String body)
            throws Exception {
        return client.send(
                build(topic, token, session, body), HttpResponse.BodyHandlers.ofString());
    }

    private HttpRequest build(String topic, String token, String session, String body) {
        var request =
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/mcp/" + topic))
                        .header("Content-Type", "application/json")
                        .header("Accept", "application/json, text/event-stream")
                        .header("Authorization", "Bearer " + token)
                        .POST(HttpRequest.BodyPublishers.ofString(body));
        if (session != null) request.header("Mcp-Session-Id", session);
        return request.build();
    }

    private HttpResponse<String> send(String method, String path, String body, String token)
            throws Exception {
        var request =
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                        .header("Content-Type", "application/json")
                        .header("Accept", "application/json, text/event-stream")
                        .method(
                                method,
                                body == null
                                        ? HttpRequest.BodyPublishers.noBody()
                                        : HttpRequest.BodyPublishers.ofString(body));
        if (token != null) request.header("Authorization", "Bearer " + token);
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }
}
