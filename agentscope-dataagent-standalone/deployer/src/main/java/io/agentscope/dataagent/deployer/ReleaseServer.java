package io.agentscope.dataagent.deployer;

import static io.agentscope.dataagent.deployer.Settings.JSON;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.*;
import java.io.*;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.logging.*;

public final class ReleaseServer {
    static final Logger LOG = Logger.getLogger("release");

    static final class Failure extends RuntimeException {
        final int status;

        Failure(int status, String reason) {
            super(reason);
            this.status = status;
        }
    }

    private final Settings config;
    private final byte[] secret;
    private final Semaphore slots = new Semaphore(6);
    private final Operations ops;
    private final LogReader logs;

    ReleaseServer(Settings config) throws IOException {
        this.config = config;
        String key = Files.readString(config.SecretFile()).strip();
        if (!key.matches("[0-9a-f]{64}")) throw new IOException("Invalid service key");
        secret = key.getBytes(StandardCharsets.US_ASCII);
        var host = new Host(config);
        ops = new Operations(config, host);
        logs = new LogReader(config, host);
    }

    static String id() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    private String verify(Headers headers) {
        String user = headers.getFirst("X-Operator");
        String supplied = headers.getFirst("X-Release-Secret");
        if (user == null
                || !config.Users().contains(user)
                || supplied == null
                || !MessageDigest.isEqual(secret, supplied.getBytes(StandardCharsets.US_ASCII)))
            throw new Failure(403, "未获发布授权");
        return user;
    }

    private static void send(HttpExchange exchange, int status, Object body) throws IOException {
        byte[] bytes = JSON.writeValueAsBytes(body);
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            if (!slots.tryAcquire()) {
                send(exchange, 429, Map.of("message", "发布服务忙，请稍后再试"));
                return;
            }
            try {
                String user = verify(exchange.getRequestHeaders());
                var bytes = exchange.getRequestBody().readNBytes(8193);
                if (!exchange.getRequestMethod().equals("POST") || bytes.length > 8192)
                    throw new Failure(400, "无效请求");
                JsonNode body;
                try {
                    body = JSON.readTree(bytes);
                } catch (IOException bad) {
                    throw new Failure(400, "请求格式无效");
                }
                if (!(body instanceof ObjectNode request)) throw new Failure(400, "需要 JSON 对象");
                var route = exchange.getRequestURI().getPath();
                switch (route) {
                    case "/branches" -> send(exchange, 200, ops.branches(request));
                    case "/status" -> send(exchange, 200, ops.status());
                    case "/preview" -> {
                        var p = ops.preview(user, request);
                        send(exchange, request.path("preview").asText().isEmpty() ? 202 : 200, p);
                    }
                    case "/tasks" -> send(exchange, 202, ops.submit(user, request));
                    case "/history" -> send(exchange, 200, ops.history(request));
                    case "/logs" -> send(exchange, 200, logs.read(request));
                    default -> throw new Failure(404, "未知操作");
                }
            } catch (Failure e) {
                send(exchange, e.status, Map.of("message", e.getMessage()));
            } catch (Exception e) {
                LOG.warning("Request failed: " + e.getClass().getSimpleName());
                if (exchange.getResponseCode() == -1)
                    send(exchange, 503, Map.of("message", "读取或执行失败，请核实发布程序和服务状态"));
            } finally {
                slots.release();
            }
        }
    }

    private void serve() throws Exception {
        var server = HttpServer.create(config.address(), 16);
        server.createContext("/", this::handle);
        server.setExecutor(
                new ThreadPoolExecutor(
                        8,
                        8,
                        0L,
                        TimeUnit.SECONDS,
                        new ArrayBlockingQueue<>(16),
                        new ThreadPoolExecutor.AbortPolicy()));
        server.start();
        LOG.info("Release service started");
        new CountDownLatch(1).await();
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 1) throw new IllegalArgumentException("Expected config.json");
        var cfg = JSON.readValue(Path.of(args[0]).toFile(), Settings.class);
        Files.createDirectories(cfg.State());
        try (var file =
                        FileChannel.open(
                                cfg.State().resolve("worker.lock"),
                                StandardOpenOption.CREATE,
                                StandardOpenOption.WRITE,
                                LinkOption.NOFOLLOW_LINKS);
                var lock = file.tryLock()) {
            if (lock == null) throw new IllegalStateException("Release worker already running");
            var log =
                    new FileHandler(
                            cfg.State().resolve("worker-%g.log").toString(), 5 << 20, 3, true);
            log.setFormatter(new SimpleFormatter());
            LOG.setUseParentHandlers(false);
            LOG.addHandler(log);
            new ReleaseServer(cfg).serve();
        }
    }
}
