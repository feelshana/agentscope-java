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
import io.agentscope.dataagent.dataset.DatasetException;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Self-report (sdar) permission calls made as the signed-in self-report user. DataEase itself is
 * entered as one shared administrator, so who may see a dataset or change a dashboard is decided
 * only here. Every call forwards the user's easyBiSession cookie; replies are HTTP 200 with the
 * outcome in rspcode/success.
 */
@Component
public class SelfReportClient {
    private static final Logger log = LoggerFactory.getLogger(SelfReportClient.class);

    /** The self-report user behind a session; orgId is the project selected in self-report. */
    public record User(String id, String name, String orgId) {}

    public record Dataset(String id, String name, boolean editable) {}

    private final DataEaseProperties properties;
    private final ObjectMapper json;
    private volatile HttpClient http;

    public SelfReportClient(DataEaseProperties properties, ObjectMapper json) {
        this.properties = properties;
        this.json = json;
    }

    public User currentUser(SelfReportIdentity identity) {
        JsonNode data = get(identity, "/rest/auth/operator/get");
        String id = data.path("id").asText("");
        if (id.isBlank()) throw new DatasetException("自助报表没有返回当前用户", 502);
        return new User(id, data.path("name").asText(""), data.path("orgId").asText(""));
    }

    /** Datasets the user may pick in the current self-report project; ids are DataEase ids. */
    public List<Dataset> datasets(SelfReportIdentity identity) {
        List<Dataset> out = new ArrayList<>();
        for (JsonNode d : get(identity, "/rest/dataease/model/listForSelectToBi"))
            out.add(
                    new Dataset(
                            d.path("id").asText(),
                            d.path("name").asText(),
                            d.path("editable").asBoolean(false)));
        return out;
    }

    /** A dashboard directory of the current project; path joins the names from the top. */
    public record Directory(String id, String name, String path) {}

    /**
     * Dashboard directories of the user's current self-report project, in tree order. Each
     * project has its own tree, so a directory id from another project is never offered.
     */
    public List<Directory> directories(SelfReportIdentity identity) {
        List<Directory> out = new ArrayList<>();
        collect(get(identity, "/rest/directory/listDirectoryWithOutLeaf?objType=1"), "", out);
        return out;
    }

    private static void collect(JsonNode nodes, String parent, List<Directory> out) {
        for (JsonNode n : nodes) {
            String id = n.path("id").asText("");
            if (id.isBlank()) continue;
            String name = n.path("name").asText("");
            String path = parent.isEmpty() ? name : parent + " / " + name;
            out.add(new Directory(id, name, path));
            collect(n.path("children"), path, out);
        }
    }

    /** A self-report dashboard that reads the dataset; published ones come first. */
    public record DashboardRef(String id, String name, boolean published) {}

    /** Dashboards in the user's project built on the dataset, from the self-report list. */
    public List<DashboardRef> dashboardsUsing(SelfReportIdentity identity, String datasetId) {
        JsonNode rows =
                post(
                                identity,
                                "/rest/dashboard/list",
                                java.util.Map.of("currentPage", 1, "numberPerPage", 200))
                        .path("rows");
        List<DashboardRef> out = new ArrayList<>();
        for (JsonNode r : rows) {
            boolean uses = false;
            for (JsonNode m : r.path("modelList"))
                if (datasetId.equals(m.path("id").asText())) uses = true;
            if (uses)
                out.add(
                        new DashboardRef(
                                r.path("id").asText(),
                                r.path("name").asText(),
                                "已发布".equals(r.path("stateName").asText())));
        }
        out.sort((a, b) -> Boolean.compare(b.published(), a.published()));
        return out;
    }

    /** Throws unless the user may manage (edit) the dashboard. */
    public void requireManage(SelfReportIdentity identity, String dashboardId) {
        get(
                identity,
                "/rest/dashboard/checkManagePermission/"
                        + URLEncoder.encode(dashboardId, StandardCharsets.UTF_8));
    }

    /**
     * Deletes the dashboard the way the self-report dashboard list does (captured 2026-12-23): a
     * POST without a body. Self-report removes its catalogue entry and the DataEase dashboard.
     */
    public void deleteDashboard(SelfReportIdentity identity, String dashboardId) {
        send(
                identity,
                "/rest/dashboard/delete/" + URLEncoder.encode(dashboardId, StandardCharsets.UTF_8),
                HttpRequest.BodyPublishers.noBody(),
                "POST");
    }

    JsonNode post(SelfReportIdentity identity, String path, Object body) {
        String payload;
        try {
            payload = json.writeValueAsString(body);
        } catch (IOException e) {
            throw new DatasetException("自助报表请求序列化失败", 500);
        }
        return send(identity, path, HttpRequest.BodyPublishers.ofString(payload), "POST");
    }

    JsonNode get(SelfReportIdentity identity, String path) {
        return send(identity, path, HttpRequest.BodyPublishers.noBody(), "GET");
    }

    private JsonNode send(
            SelfReportIdentity identity,
            String path,
            HttpRequest.BodyPublisher body,
            String method) {
        if (identity == null || !identity.present())
            throw new SelfReportSignedOutException(SelfReportSignedOutException.MISSING);
        String root = properties.getSdarUrl();
        if (root == null || root.isBlank())
            throw new DatasetException("未配置自助报表地址（dataagent.dataease.sdar-url）", 503);
        if (root.endsWith("/")) root = root.substring(0, root.length() - 1);
        HttpRequest request =
                HttpRequest.newBuilder(URI.create(root + path))
                        .timeout(Duration.ofSeconds(30))
                        .header("Accept", "application/json")
                        .header("Content-Type", "application/json")
                        .header(
                                "Cookie",
                                properties.getBiSessionCookie() + "=" + identity.biSession())
                        .method(method, body)
                        .build();
        HttpResponse<String> response;
        long started = System.nanoTime();
        try {
            response = http().send(request, HttpResponse.BodyHandlers.ofString());
            log.debug("Self-report {} took {} ms", path, (System.nanoTime() - started) / 1_000_000);
        } catch (IOException e) {
            throw DataEaseClient.unreachable("自助报表", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new DatasetException("自助报表接口调用被中断", 502);
        }
        return unwrap(response);
    }

    JsonNode unwrap(HttpResponse<String> response) {
        if (response.statusCode() / 100 != 2)
            throw new DatasetException("自助报表返回 HTTP " + response.statusCode(), 502);
        JsonNode node;
        try {
            node = json.readTree(response.body());
        } catch (IOException e) {
            throw new SelfReportSignedOutException(SelfReportSignedOutException.EXPIRED);
        }
        int code = node.path("rspcode").asInt(-1);
        if (code == 401)
            throw new SelfReportSignedOutException(SelfReportSignedOutException.EXPIRED);
        if (code != 200 || !node.path("success").asBoolean(false)) {
            String desc = node.path("desc").asText("未知错误");
            throw new DatasetException("自助报表拒绝：" + desc, code == 403 ? 403 : 400);
        }
        return node.path("data");
    }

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
}
