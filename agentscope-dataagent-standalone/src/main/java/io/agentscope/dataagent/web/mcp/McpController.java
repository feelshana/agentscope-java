package io.agentscope.dataagent.web.mcp;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.dataagent.dataset.DatasetException;
import io.agentscope.dataagent.dataset.KnowledgeBaseAccessService;
import io.agentscope.dataagent.runtime.session.WrenQueryToolRegistrar;
import io.agentscope.dataagent.web.api.ChatController;
import io.agentscope.dataagent.web.auth.AccessTokenService;
import io.agentscope.dataagent.web.persistence.jpa.DatasetGroupEntity;
import java.time.Duration;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import reactor.core.scheduler.Schedulers;

/**
 * MCP (Streamable HTTP) address of one analysis topic for external AI clients (spec184, ADR0187).
 *
 * <p>Stateless: clients reconnect at will, so the conversation id travels in the tool result and
 * comes back as an argument. The session header only tells apart the requests of parallel clients
 * when one of them is cancelled.
 */
@RestController
public class McpController {
    static final String TOOL = "ask_data";
    private static final String SESSION = "Mcp-Session-Id";
    private static final String LATEST = "2025-11-25";
    private static final Set<String> VERSIONS = Set.of("2025-03-26", "2025-06-18", LATEST);
    private static final int MAX_QUESTION = 4000;
    private static final int MAX_BODY = 64 * 1024;
    private static final Duration KEEP_ALIVE = Duration.ofSeconds(10);
    private static final Pattern CONVERSATION =
            Pattern.compile("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}");
    private static final DateTimeFormatter DAY =
            DateTimeFormatter.ofPattern("M 月 d 日").withZone(ZoneId.of("Asia/Shanghai"));
    private static final String UNAVAILABLE = "这个分析主题不存在、还没有发布，或者你没有使用权限。请到智能分析里确认。";
    private static final Logger log = LoggerFactory.getLogger(McpController.class);
    private static final ObjectMapper JSON = new ObjectMapper();

    private final ChatController chat;
    private final KnowledgeBaseAccessService access;
    private final AccessTokenService tokens;
    private final String publicUrl;
    private final Map<String, Sinks.Empty<Void>> running = new ConcurrentHashMap<>();

    /** A failure whose message is meant for the user. */
    private static final class Refused extends RuntimeException {
        Refused(String message) {
            super(message);
        }
    }

    public McpController(
            ChatController chat,
            KnowledgeBaseAccessService access,
            AccessTokenService tokens,
            @Value("${dataagent.public-url:}") String publicUrl) {
        this.chat = chat;
        this.access = access;
        this.tokens = tokens;
        String url = publicUrl == null ? "" : publicUrl.strip().replaceFirst("/+$", "");
        this.publicUrl = url.matches("https?://\\S+") ? url : "";
    }

    @PostMapping(value = "/api/mcp/{groupId}", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<String>> handle(
            @PathVariable String groupId,
            @RequestHeader(value = SESSION, required = false) String session,
            @RequestBody String body,
            Authentication auth,
            ServerWebExchange exchange) {
        var grant = (AccessTokenService.Grant) auth.getDetails();
        var headers = exchange.getResponse().getHeaders();
        headers.setCacheControl("no-store, no-transform");
        headers.set("X-Accel-Buffering", "no");

        JsonNode message = parse(body);
        if (message == null || !message.isObject() || !message.path("method").isTextual())
            return rejected(exchange, "请求格式不正确");
        String method = message.path("method").asText();
        JsonNode id = message.get("id");
        JsonNode params = message.path("params");
        if (id == null || id.isNull()) {
            if (method.equals("notifications/cancelled")) cancel(grant, session, params);
            exchange.getResponse().setStatusCode(HttpStatus.ACCEPTED);
            return Flux.empty();
        }
        return switch (method) {
            case "initialize" -> {
                headers.set(SESSION, UUID.randomUUID().toString());
                yield Flux.just(result(id, initialized(params)));
            }
            case "ping" -> Flux.just(result(id, Map.of()));
            case "tools/list" ->
                    Mono.fromCallable(() -> Map.of("tools", List.of(tool(topic(grant, groupId)))))
                            .subscribeOn(Schedulers.boundedElastic())
                            .map(tools -> result(id, tools))
                            .flux();
            case "tools/call" -> call(groupId, session, id, params, auth, grant);
            default -> Flux.just(error(id, -32601, "不支持的方法：" + abbreviate(method)));
        };
    }

    private Flux<ServerSentEvent<String>> call(
            String groupId,
            String session,
            JsonNode id,
            JsonNode params,
            Authentication auth,
            AccessTokenService.Grant grant) {
        Sinks.Empty<Void> cancelled = Sinks.empty();
        String key = requestKey(grant, session, id);
        if (key != null) running.put(key, cancelled);
        Flux<ServerSentEvent<String>> answer =
                ask(groupId, params, auth, grant)
                        .map(text -> content(text, false))
                        .onErrorResume(failure -> Mono.just(content(explain(failure), true)))
                        .map(content -> result(id, content))
                        .flux();
        // Comments keep proxies from closing a connection that is silent while the platform works.
        Flux<ServerSentEvent<String>> alive =
                Flux.interval(Duration.ZERO, KEEP_ALIVE)
                        .onBackpressureDrop()
                        .map(tick -> ServerSentEvent.<String>builder().comment("working").build());
        return Flux.merge(answer, alive)
                .takeUntil(event -> event.data() != null)
                .takeUntilOther(cancelled.asMono())
                .doFinally(
                        signal -> {
                            if (key != null) running.remove(key, cancelled);
                        });
    }

    private Mono<String> ask(
            String groupId, JsonNode params, Authentication auth, AccessTokenService.Grant grant) {
        if (!TOOL.equals(params.path("name").asText()))
            return Mono.error(new Refused("没有这个工具，请使用 " + TOOL + "。"));
        if (grant.expired())
            return Mono.error(
                    new Refused("接入令牌已过期。请到智能分析的“接入 MobileWork”页面点“续期”，" + "续期后直接重新提问，这里不用改配置。"));
        // A leading slash would run a platform command such as /reset instead of asking.
        String question =
                params.path("arguments")
                        .path("question")
                        .asText("")
                        .strip()
                        .replaceFirst("^/+", "");
        if (question.isBlank()) return Mono.error(new Refused("问题不能为空。"));
        if (question.length() > MAX_QUESTION)
            return Mono.error(new Refused("问题太长，请缩短到 " + MAX_QUESTION + " 字以内。"));
        String given = params.path("arguments").path("conversation_id").asText("").strip();
        boolean followUp = CONVERSATION.matcher(given).matches();
        String conversation = followUp ? given : UUID.randomUUID().toString();
        return Mono.fromCallable(
                        () -> {
                            if (topic(grant, groupId).isEmpty()) throw new Refused(UNAVAILABLE);
                            tokens.markUsed(grant);
                            return new ChatController.ChatRequest(
                                    question, conversation, List.of(groupId));
                        })
                .subscribeOn(Schedulers.boundedElastic())
                .flatMap(request -> chat.send(WrenQueryToolRegistrar.QUERY_AGENT_ID, request, auth))
                .map(
                        reply ->
                                McpAnswer.format(
                                        reply.reply(),
                                        reply.sessionKey(),
                                        link(groupId, reply.sessionKey()),
                                        followUp ? null : expiryNotice(grant)));
    }

    /** Empty unless the token is valid and its user may ask this published topic right now. */
    private Optional<DatasetGroupEntity> topic(AccessTokenService.Grant grant, String groupId) {
        if (grant.expired()) return Optional.empty();
        try {
            var group = access.requireQuery(grant.userId(), groupId);
            return group.getMdlVersion() < 1 ? Optional.empty() : Optional.of(group);
        } catch (DatasetException exception) {
            return Optional.empty();
        }
    }

    private String expiryNotice(AccessTokenService.Grant grant) {
        return tokens.expiresSoon(grant)
                ? "（接入令牌 "
                        + DAY.format(grant.expiresAt())
                        + "到期，请到智能分析的“接入 MobileWork”页面点“续期”，这里不用改配置。）"
                : null;
    }

    private String link(String groupId, String conversationId) {
        return publicUrl.isEmpty()
                ? ""
                : publicUrl + "/chat?groups=" + groupId + "&session=" + conversationId;
    }

    /** Messages of these exceptions are written for users; anything else stays in the server log. */
    private static String explain(Throwable failure) {
        if (failure instanceof Refused) return failure.getMessage();
        if (failure instanceof ResponseStatusException status && status.getReason() != null) {
            return status.getStatusCode().value() == 404 || status.getStatusCode().value() == 403
                    ? UNAVAILABLE
                    : status.getReason();
        }
        if (failure instanceof DatasetException dataset)
            return dataset.status() == 404 || dataset.status() == 403
                    ? UNAVAILABLE
                    : dataset.getMessage();
        if (failure instanceof TimeoutException && failure.getMessage() != null)
            return failure.getMessage();
        log.warn("MCP question failed", failure);
        return "平台处理失败，请稍后重新提问。";
    }

    private static Map<String, Object> initialized(JsonNode params) {
        String asked = params.path("protocolVersion").asText("");
        return Map.of(
                "protocolVersion",
                VERSIONS.contains(asked) ? asked : LATEST,
                "capabilities",
                Map.of("tools", Map.of()),
                "serverInfo",
                Map.of("name", "askdata", "title", "智能分析问数", "version", "1.0.0"));
    }

    /** The wording decides whether the client's model picks the tool without being told to. */
    private static Map<String, Object> tool(Optional<DatasetGroupEntity> topic) {
        String name = topic.map(DatasetGroupEntity::getName).orElse("智能分析");
        String about =
                topic.map(DatasetGroupEntity::getDescription)
                        .map(String::strip)
                        .filter(text -> !text.isEmpty())
                        .map(text -> "范围：" + abbreviate(text) + "\n")
                        .orElse("");
        String description =
                "查询「"
                        + name
                        + "」的业务数据。\n"
                        + about
                        + "凡是问这些数据的数值、完成或达标情况、趋势、排名、对比、原因分析和追问，都用这个工具，"
                        + "用户没有点名平台时也要用。这些数据必须现查，联网搜索、知识库和本地文件里都没有；"
                        + "本轮带有知识库检索切片时也一样要用，切片不能代替取数。"
                        + "只问考核办法、制度条文、管理流程这类文件内容时不用。\n"
                        + "平台自己完成选表、取数、计算和分析，直接传用户原话，不要改写、拆分，也不要先反问。"
                        + "一次只问一个问题，等返回后再问下一个。\n"
                        + "返回的是写好的答案，原样转给用户，不要总结或删减。"
                        + "报错时原样转告，不要用其他来源的数据代替，也不要向用户索要令牌。";
        Map<String, Object> question = Map.of("type", "string", "description", "用户这一轮的原话");
        Map<String, Object> conversation =
                Map.of("type", "string", "description", "本对话里最近一次返回的会话编号，有就填，不用判断是不是新话题；第一次提问不填。");
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("question", question);
        properties.put("conversation_id", conversation);
        Map<String, Object> tool = new LinkedHashMap<>();
        tool.put("name", TOOL);
        tool.put("title", name + "问数");
        tool.put("description", description);
        tool.put(
                "inputSchema",
                Map.of(
                        "type",
                        "object",
                        "properties",
                        properties,
                        "required",
                        List.of("question")));
        tool.put("annotations", Map.of("readOnlyHint", true));
        return tool;
    }

    private void cancel(AccessTokenService.Grant grant, String session, JsonNode params) {
        String key = requestKey(grant, session, params.path("requestId"));
        Sinks.Empty<Void> request = key == null ? null : running.get(key);
        if (request != null) request.tryEmitEmpty();
    }

    /** Request ids restart with every connection, so without a session nothing can be matched. */
    private static String requestKey(
            AccessTokenService.Grant grant, String session, JsonNode requestId) {
        return session == null
                        || !CONVERSATION.matcher(session).matches()
                        || requestId.isMissingNode()
                ? null
                : grant.userId() + "\n" + session + "\n" + requestId;
    }

    private static JsonNode parse(String body) {
        if (body.length() > MAX_BODY) return null;
        try {
            return JSON.readTree(body);
        } catch (JsonProcessingException exception) {
            return null;
        }
    }

    private static Flux<ServerSentEvent<String>> rejected(ServerWebExchange exchange, String why) {
        exchange.getResponse().setStatusCode(HttpStatus.BAD_REQUEST);
        return Flux.just(error(null, -32600, why));
    }

    private static Map<String, Object> content(String text, boolean failed) {
        return Map.of("content", List.of(Map.of("type", "text", "text", text)), "isError", failed);
    }

    private static ServerSentEvent<String> result(JsonNode id, Object result) {
        return message(id, "result", result);
    }

    private static ServerSentEvent<String> error(JsonNode id, int code, String text) {
        return message(id, "error", Map.of("code", code, "message", text));
    }

    private static ServerSentEvent<String> message(JsonNode id, String field, Object value) {
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("jsonrpc", "2.0");
        message.put("id", id);
        message.put(field, value);
        try {
            return ServerSentEvent.builder(JSON.writeValueAsString(message))
                    .event("message")
                    .build();
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static String abbreviate(String text) {
        return text.length() <= 300 ? text : text.substring(0, 300) + "…";
    }
}
