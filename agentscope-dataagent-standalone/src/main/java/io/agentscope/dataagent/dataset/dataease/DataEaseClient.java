/*
 * Copyright 2024-2026 the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.agentscope.dataagent.dataset.dataease;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.agentscope.dataagent.dataset.DatasetException;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Minimal DataEase 2.10 REST client: password login, dataset tree, chart fields and canvas save.
 * Blocking; callers off the event loop only.
 */
@Component
public class DataEaseClient {
    private static final Logger log = LoggerFactory.getLogger(DataEaseClient.class);
    static final String API = "/de2api";
    private static final String PK_SEPARATOR =
            Base64.getUrlEncoder()
                    .encodeToString("-pk_separator-".getBytes(StandardCharsets.UTF_8));

    /** A dataset leaf in the DataEase tree, with its folder path for disambiguation. */
    public record Dataset(String id, String name, String path) {}

    private final DataEaseProperties properties;
    private final ObjectMapper json;
    private volatile HttpClient http;
    private volatile String token;

    public DataEaseClient(DataEaseProperties properties, ObjectMapper json) {
        this.properties = properties;
        this.json = json;
    }

    /** Created on first call, so building the client never opens sockets. */
    private HttpClient http() {
        HttpClient client = http;
        if (client == null) {
            synchronized (this) {
                if (http == null)
                    http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
                client = http;
            }
        }
        return client;
    }

    public DataEaseProperties properties() {
        return properties;
    }

    public void requireEnabled() {
        if (!properties.isEnabled()) throw new DatasetException("未启用 DataEase 对接", 503);
    }

    public List<Dataset> datasets() {
        JsonNode tree = post("/datasetTree/tree", Map.of("busiFlag", "dataset"));
        List<Dataset> out = new ArrayList<>();
        collect(tree, "", out);
        return out;
    }

    private static void collect(JsonNode nodes, String prefix, List<Dataset> out) {
        if (nodes == null || !nodes.isArray()) return;
        for (JsonNode node : nodes) {
            String name = node.path("name").asText("");
            if (node.path("leaf").asBoolean(false)) {
                out.add(new Dataset(node.path("id").asText(), name, prefix));
            } else {
                // DataEase wraps the tree in a synthetic root named "root" with id 0.
                String path =
                        "0".equals(node.path("id").asText())
                                ? prefix
                                : prefix.isEmpty() ? name : prefix + "/" + name;
                collect(node.path("children"), path, out);
            }
        }
    }

    /**
     * Fields exactly as the chart editor receives them (ChartViewFieldDTO with chart defaults),
     * keyed dimensionList / quotaList.
     */
    public JsonNode chartFields(String datasetId) {
        return post("/chart/listByDQ/" + datasetId + "/-1", json.createObjectNode());
    }

    /** The same with the fields that belong to one chart only. */
    public JsonNode chartFields(String datasetId, String chartId) {
        return post("/chart/listByDQ/" + datasetId + "/" + chartId, json.createObjectNode());
    }

    /** Adds a field to one chart, as the editor does when people copy a field there. */
    public void addChartField(ObjectNode field) {
        post("/datasetField/save", field);
    }

    /** Creates an empty unpublished dashboard and returns its id. */
    public String createDashboard(ObjectNode request) {
        return post("/dataVisualization/saveCanvas", request).asText();
    }

    public void updateDashboard(ObjectNode request) {
        post("/dataVisualization/updateCanvas", request);
    }

    /** Deletes the dashboard as the DataEase resource tree does; for setups without self-report. */
    public void deleteDashboard(String id) {
        post("/dataVisualization/deleteLogic/" + id + "/dashboard", Map.of());
    }

    /**
     * Publishes the saved canvas, as the editor does right after every save; activeViewIds are the
     * charts still on the canvas.
     */
    public void publishDashboard(String id, String name, List<String> activeViewIds) {
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("id", id);
        body.put("name", name);
        body.put("type", "dashboard");
        body.put("mobileLayout", false);
        body.put("status", 1);
        body.put("activeViewIds", activeViewIds);
        post("/dataVisualization/updatePublishStatus", body);
    }

    /**
     * Editor-side concurrency check before updateCanvas: fails when the dashboard changed since
     * contentId was read.
     */
    public void checkCanvasChange(ObjectNode request) {
        // A dashboard saved by someone else since is answered with "Repeat", not with an error.
        if ("Repeat".equals(post("/dataVisualization/checkCanvasChange", request).asText()))
            throw new DatasetException("仪表盘刚刚被别人改过，本次没有保存，以免覆盖；请重新读取当前仪表盘后再改", 409);
    }

    /** Whether another dashboard in the folder already uses the name (DataEase rejects saves). */
    public boolean dashboardNameTaken(String name, long folderId, String selfId) {
        Map<String, Object> body = new java.util.HashMap<>();
        body.put("opt", selfId == null ? "new" : "edit");
        if (selfId != null) body.put("id", selfId);
        body.put("pid", folderId);
        body.put("name", name);
        body.put("nodeType", "leaf");
        body.put("type", "dashboard");
        try {
            post("/dataVisualization/nameCheck", body);
            return false;
        } catch (DatasetException e) {
            if (e.getMessage() != null && e.getMessage().contains("名称已经存在")) return true;
            throw e;
        }
    }

    /**
     * DataEase's own dataset preview: the first 100 rows, the same limited query the dataset page
     * runs. Never used to scan the whole dataset.
     */
    public JsonNode previewData(String datasetId) {
        JsonNode details = post("/datasetTree/details/" + datasetId, Map.of());
        return post("/datasetData/previewData", details);
    }

    /**
     * One chart's data, the same aggregated request the dashboard view page sends; detail tables
     * are paged by the request itself.
     */
    public JsonNode chartData(JsonNode view) {
        long started = System.nanoTime();
        try {
            return post("/chartData/getData", view);
        } finally {
            pace.read(view.path("tableId").asText(), Duration.ofNanos(System.nanoTime() - started));
        }
    }

    private final DataEasePace pace = new DataEasePace(java.time.Clock.systemUTC());

    /** Whether a chart of this dataset took long lately. */
    boolean slow(String datasetId) {
        return pace.slow(datasetId);
    }

    /** Published version of a dashboard, as viewers see it. */
    public JsonNode findPublished(String id) {
        return post(
                "/dataVisualization/findById",
                Map.of(
                        "id",
                        id,
                        "busiFlag",
                        "dashboard",
                        "resourceTable",
                        "core",
                        "source",
                        "main"));
    }

    /** Draft (snapshot) view of a dashboard, including edits made in the DataEase editor. */
    public JsonNode findDashboard(String id) {
        return post(
                "/dataVisualization/findById",
                Map.of(
                        "id", id,
                        "busiFlag", "dashboard",
                        "resourceTable", "snapshot",
                        "source", "main-edit"));
    }

    /** DataEase token borrowed from the self-report login for the calls made inside {@link #as}. */
    private static final ThreadLocal<String> BORROWED = new ThreadLocal<>();

    /**
     * Runs DataEase calls with the token the self-report login already holds instead of the
     * service account; a blank token keeps the service account.
     */
    public <T> T as(String deToken, java.util.function.Supplier<T> action) {
        if (deToken == null || deToken.isBlank()) return action.get();
        String previous = BORROWED.get();
        BORROWED.set(deToken);
        try {
            return action.get();
        } finally {
            if (previous == null) BORROWED.remove();
            else BORROWED.set(previous);
        }
    }

    /** Token in effect for the current thread's DataEase calls, null for the service account. */
    static String borrowedToken() {
        return BORROWED.get();
    }

    /** Longest wait of the calls made inside {@link #within}; null keeps the usual limit. */
    private static final ThreadLocal<Duration> PATIENCE = new ThreadLocal<>();

    /** Runs calls that are worth waiting for only so long, e.g. a check nobody depends on. */
    <T> T within(Duration limit, java.util.function.Supplier<T> action) {
        Duration previous = PATIENCE.get();
        PATIENCE.set(limit);
        try {
            return action.get();
        } finally {
            if (previous == null) PATIENCE.remove();
            else PATIENCE.set(previous);
        }
    }

    private static final String TIMED_OUT = "响应超时";

    /** Whether these words, possibly passed on by a chart, say that nothing came back in time. */
    static boolean timedOut(String message) {
        return message != null && message.contains(TIMED_OUT);
    }

    /** A failed call in words a page can show; whether the other side answered decides the advice. */
    static DatasetException unreachable(String system, IOException e) {
        if (e instanceof java.net.http.HttpConnectTimeoutException
                || e instanceof java.net.ConnectException
                || e instanceof java.net.UnknownHostException)
            return new DatasetException("连不上" + system + "，请检查网络后重试", 502);
        if (e instanceof java.net.http.HttpTimeoutException)
            return new DatasetException(system + TIMED_OUT + "，请稍后重试", 502);
        return new DatasetException(system + "接口调用失败：" + e.getMessage(), 502);
    }

    JsonNode post(String path, Object body) {
        requireEnabled();
        try {
            return send(path, body, true);
        } catch (IOException e) {
            throw unreachable(properties.selfReport() ? "自助报表" : "DataEase", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new DatasetException("DataEase 接口调用被中断", 502);
        }
    }

    private JsonNode send(String path, Object body, boolean retry)
            throws IOException, InterruptedException {
        String borrowed = BORROWED.get();
        String current = borrowed != null ? borrowed : token == null ? login() : token;
        Duration patience = PATIENCE.get();
        HttpRequest request =
                HttpRequest.newBuilder(URI.create(root() + API + path))
                        .timeout(patience == null ? Duration.ofSeconds(60) : patience)
                        .header("Content-Type", "application/json")
                        .header("X-DE-TOKEN", current)
                        .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)))
                        .build();
        long started = System.nanoTime();
        HttpResponse<String> response = http().send(request, HttpResponse.BodyHandlers.ofString());
        log.debug("DataEase {} took {} ms", path, (System.nanoTime() - started) / 1_000_000);
        if (response.statusCode() == 401 && borrowed != null)
            throw new SelfReportSignedOutException(SelfReportSignedOutException.EXPIRED);
        if (response.statusCode() == 401 && retry) {
            token = null;
            return send(path, body, false);
        }
        return unwrap(path, response);
    }

    private JsonNode unwrap(String path, HttpResponse<String> response) throws IOException {
        if (response.statusCode() / 100 != 2) {
            String msg = "";
            try {
                JsonNode body = json.readTree(response.body());
                if (body != null && body.hasNonNull("msg")) msg = "：" + body.path("msg").asText();
            } catch (IOException ignored) {
                // Non-JSON error page: the status code alone is reported.
            }
            throw new DatasetException(
                    "DataEase " + path + " 返回 HTTP " + response.statusCode() + msg, 502);
        }
        JsonNode node = json.readTree(response.body());
        if (node != null && node.has("code") && node.path("code").asInt(-1) != 0)
            throw new DatasetException(
                    "DataEase " + path + " 失败：" + node.path("msg").asText("未知错误"), 502);
        return node != null && node.has("code") ? node.path("data") : node;
    }

    private synchronized String login() throws IOException, InterruptedException {
        if (token != null) return token;
        HttpResponse<String> keyResponse =
                http().send(
                                HttpRequest.newBuilder(URI.create(root() + API + "/dekey"))
                                        .timeout(Duration.ofSeconds(20))
                                        .GET()
                                        .build(),
                                HttpResponse.BodyHandlers.ofString());
        JsonNode key = unwrap("/dekey", keyResponse);
        PublicKey publicKey = publicKey(key.isTextual() ? key.asText() : keyResponse.body());
        Map<String, String> credentials =
                Map.of(
                        "name", rsa(properties.getUsername(), publicKey),
                        "pwd", rsa(properties.getPassword(), publicKey));
        HttpResponse<String> loginResponse =
                http().send(
                                HttpRequest.newBuilder(
                                                URI.create(root() + API + "/login/localLogin"))
                                        .timeout(Duration.ofSeconds(20))
                                        .header("Content-Type", "application/json")
                                        .POST(
                                                HttpRequest.BodyPublishers.ofString(
                                                        json.writeValueAsString(credentials)))
                                        .build(),
                                HttpResponse.BodyHandlers.ofString());
        String value = unwrap("/login/localLogin", loginResponse).path("token").asText("");
        if (value.isBlank()) throw new DatasetException("DataEase 登录失败：未返回令牌", 502);
        token = value;
        return value;
    }

    /** Decodes the /dekey payload: AES-CBC(public key) + base64url("-pk_separator-") + aesKey. */
    static PublicKey publicKey(String dekey) {
        int at = dekey.indexOf(PK_SEPARATOR);
        if (at < 0) throw new DatasetException("DataEase 公钥格式无法识别", 502);
        try {
            String aesKey = dekey.substring(at + PK_SEPARATOR.length());
            Cipher aes = Cipher.getInstance("AES/CBC/PKCS5Padding");
            aes.init(
                    Cipher.DECRYPT_MODE,
                    new SecretKeySpec(aesKey.getBytes(StandardCharsets.UTF_8), "AES"),
                    new IvParameterSpec("0000000000000000".getBytes(StandardCharsets.UTF_8)));
            String pem =
                    new String(
                            aes.doFinal(Base64.getDecoder().decode(dekey.substring(0, at))),
                            StandardCharsets.UTF_8);
            String base64 = pem.replaceAll("-----[A-Z ]+-----", "").replaceAll("\\s", "");
            return KeyFactory.getInstance("RSA")
                    .generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(base64)));
        } catch (DatasetException e) {
            throw e;
        } catch (Exception e) {
            throw new DatasetException("DataEase 公钥解析失败：" + e.getMessage(), 502);
        }
    }

    static String rsa(String value, PublicKey key) {
        try {
            Cipher cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding");
            cipher.init(Cipher.ENCRYPT_MODE, key);
            return Base64.getEncoder()
                    .encodeToString(cipher.doFinal(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new DatasetException("DataEase 登录加密失败：" + e.getMessage(), 502);
        }
    }

    private String root() {
        String base = properties.getBaseUrl();
        return base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
    }
}
