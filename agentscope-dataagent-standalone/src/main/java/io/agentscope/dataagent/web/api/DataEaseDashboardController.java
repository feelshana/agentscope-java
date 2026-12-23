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
package io.agentscope.dataagent.web.api;

import io.agentscope.dataagent.dataset.DatasetException;
import io.agentscope.dataagent.dataset.dataease.DataEaseClient;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardService;
import io.agentscope.dataagent.dataset.dataease.DataEaseProperties;
import io.agentscope.dataagent.dataset.dataease.SelfReportIdentity;
import io.agentscope.dataagent.web.share.AgentAccessGuard;
import io.agentscope.dataagent.web.share.AgentAclService.Tier;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/** DataEase dashboard demo: status, dataset picker and conversation binding. */
@RestController
@RequestMapping("/api/dataease")
public class DataEaseDashboardController {
    private final DataEaseDashboardService dashboards;
    private final AgentAccessGuard guard;
    private final DataEaseProperties properties;

    public DataEaseDashboardController(
            DataEaseDashboardService dashboards,
            AgentAccessGuard guard,
            DataEaseProperties properties) {
        this.dashboards = dashboards;
        this.guard = guard;
        this.properties = properties;
    }

    /**
     * The self-report login: on the shared domain the browser sends the easyBiSession cookie and
     * the page adds the DataEase token it holds; a local development page gets neither and falls
     * back to the developer's environment settings.
     */
    SelfReportIdentity identity(ServerWebExchange exchange) {
        if (exchange == null || !properties.selfReport()) return null;
        var cookie = exchange.getRequest().getCookies().getFirst(properties.getBiSessionCookie());
        String session = cookie == null ? null : cookie.getValue();
        String token = exchange.getRequest().getHeaders().getFirst("X-DE-TOKEN");
        if (session == null || session.isBlank()) {
            session = properties.getDevBiSession();
            if (token == null || token.isBlank()) token = properties.getDevDeToken();
        }
        return new SelfReportIdentity(session, token);
    }

    /**
     * datasetIds: one to three datasets; datasetId alone is the single-dataset form. directoryId:
     * the self-report directory the first save files the dashboard into.
     */
    public record Bind(String datasetId, List<String> datasetIds, String directoryId) {
        List<String> ids() {
            if (datasetIds != null && !datasetIds.isEmpty()) return datasetIds;
            return datasetId == null ? null : List.of(datasetId);
        }
    }

    private <T> Mono<T> run(Authentication auth, ServerWebExchange exchange, Callable<T> action) {
        SelfReportIdentity identity = identity(exchange);
        return Mono.fromCallable(
                        () -> {
                            guard.require(
                                    (String) auth.getPrincipal(),
                                    DataEaseDashboardService.AGENT_ID,
                                    Tier.RUN);
                            dashboards.remember((String) auth.getPrincipal(), identity);
                            return action.call();
                        })
                .subscribeOn(Schedulers.boundedElastic())
                .onErrorMap(
                        DatasetException.class,
                        e ->
                                new ResponseStatusException(
                                        HttpStatus.valueOf(e.status()), e.getMessage(), e));
    }

    @GetMapping("/status")
    public Mono<Map<String, Object>> status(Authentication auth, ServerWebExchange exchange) {
        return run(auth, exchange, () -> dashboards.status((String) auth.getPrincipal()));
    }

    @GetMapping("/datasets")
    public Mono<List<DataEaseClient.Dataset>> datasets(
            Authentication auth, ServerWebExchange exchange) {
        return run(auth, exchange, () -> dashboards.datasets((String) auth.getPrincipal()));
    }

    @GetMapping("/directories")
    public Mono<Map<String, Object>> directories(Authentication auth, ServerWebExchange exchange) {
        return run(auth, exchange, () -> dashboards.directories((String) auth.getPrincipal()));
    }

    @GetMapping("/datasets/{datasetId}/summary")
    public Mono<Map<String, Object>> summary(
            Authentication auth, ServerWebExchange exchange, @PathVariable String datasetId) {
        return run(
                auth, exchange, () -> dashboards.summary((String) auth.getPrincipal(), datasetId));
    }

    @PostMapping("/sessions/{conversationId}")
    public Mono<DataEaseDashboardService.Session> bind(
            Authentication auth,
            ServerWebExchange exchange,
            @PathVariable String conversationId,
            @RequestBody Bind body) {
        return run(
                auth,
                exchange,
                () ->
                        dashboards.bind(
                                (String) auth.getPrincipal(),
                                conversationId,
                                body == null ? null : body.ids(),
                                body == null ? null : body.directoryId()));
    }

    @GetMapping("/sessions/{conversationId}/charts")
    public Mono<Map<String, Object>> charts(
            Authentication auth, ServerWebExchange exchange, @PathVariable String conversationId) {
        return run(
                auth,
                exchange,
                () -> dashboards.charts((String) auth.getPrincipal(), conversationId));
    }

    @GetMapping("/sessions/{conversationId}/render")
    public Mono<Map<String, Object>> render(
            Authentication auth,
            ServerWebExchange exchange,
            @PathVariable String conversationId,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(defaultValue = "true") boolean data) {
        return run(
                auth,
                exchange,
                () ->
                        dashboards.render(
                                (String) auth.getPrincipal(), conversationId, from, to, data));
    }

    @GetMapping("/sessions/{conversationId}/charts/{viewId}/data")
    public Mono<Map<String, Object>> chartData(
            Authentication auth,
            ServerWebExchange exchange,
            @PathVariable String conversationId,
            @PathVariable String viewId,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to) {
        return run(
                auth,
                exchange,
                () ->
                        dashboards.chartData(
                                (String) auth.getPrincipal(), conversationId, viewId, from, to));
    }

    @PostMapping("/sessions/{conversationId}/undo")
    public Mono<DataEaseDashboardService.Session> undo(
            Authentication auth, ServerWebExchange exchange, @PathVariable String conversationId) {
        return run(
                auth,
                exchange,
                () -> dashboards.undo((String) auth.getPrincipal(), conversationId));
    }

    @GetMapping("/sessions")
    public Mono<List<Map<String, Object>>> conversations(
            Authentication auth, ServerWebExchange exchange) {
        return run(auth, exchange, () -> dashboards.conversations((String) auth.getPrincipal()));
    }

    @DeleteMapping("/sessions/{conversationId}")
    public Mono<ResponseEntity<Void>> delete(
            Authentication auth, ServerWebExchange exchange, @PathVariable String conversationId) {
        return run(
                auth,
                exchange,
                () -> {
                    dashboards.delete((String) auth.getPrincipal(), conversationId);
                    return ResponseEntity.noContent().<Void>build();
                });
    }

    @GetMapping("/sessions/{conversationId}")
    public Mono<ResponseEntity<DataEaseDashboardService.Session>> session(
            Authentication auth, ServerWebExchange exchange, @PathVariable String conversationId) {
        return run(
                auth,
                exchange,
                () -> {
                    var session = dashboards.session((String) auth.getPrincipal(), conversationId);
                    return session == null
                            ? ResponseEntity.noContent().<DataEaseDashboardService.Session>build()
                            : ResponseEntity.ok(session);
                });
    }
}
