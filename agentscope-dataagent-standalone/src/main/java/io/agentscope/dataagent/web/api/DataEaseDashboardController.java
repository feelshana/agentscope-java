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
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardEdit;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardService;
import io.agentscope.dataagent.dataset.dataease.DataEaseOutlineEdit;
import io.agentscope.dataagent.dataset.dataease.DataEaseOutlineService;
import io.agentscope.dataagent.dataset.dataease.DataEaseProperties;
import io.agentscope.dataagent.dataset.dataease.DataEaseTouchedException;
import io.agentscope.dataagent.dataset.dataease.SelfReportIdentity;
import io.agentscope.dataagent.dataset.dataease.SelfReportSignedOutException;
import io.agentscope.dataagent.web.share.AgentAccessGuard;
import io.agentscope.dataagent.web.share.AgentAclService.Tier;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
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

/**
 * Dashboards from DataEase datasets: picking datasets, the outline with its preview, making the
 * dashboard, and changing it afterwards.
 */
@RestController
@RequestMapping("/api/dataease")
public class DataEaseDashboardController {
    private final DataEaseDashboardService dashboards;
    private final DataEaseOutlineService outlines;
    private final AgentAccessGuard guard;
    private final DataEaseProperties properties;

    public DataEaseDashboardController(
            DataEaseDashboardService dashboards,
            DataEaseOutlineService outlines,
            AgentAccessGuard guard,
            DataEaseProperties properties) {
        this.dashboards = dashboards;
        this.outlines = outlines;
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
     * datasetIds: the chosen datasets; datasetId alone is the single-dataset form. directoryId:
     * the self-report directory to file the dashboard into; usually chosen later, with the name.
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
                        e ->
                                e instanceof DatasetException
                                        && !(e instanceof SelfReportSignedOutException)
                                        && !(e instanceof DataEaseTouchedException),
                        e ->
                                new ResponseStatusException(
                                        HttpStatus.valueOf(((DatasetException) e).status()),
                                        e.getMessage(),
                                        e));
    }

    /** Told apart from every other refusal: the page keeps what it has and offers to try again. */
    @ExceptionHandler(SelfReportSignedOutException.class)
    ResponseEntity<Map<String, Object>> signedOut(SelfReportSignedOutException e) {
        return ResponseEntity.status(e.status())
                .body(
                        Map.of(
                                "status", e.status(),
                                "code", SelfReportSignedOutException.CODE,
                                "message", e.getMessage()));
    }

    /** The page asks whether the work done in the editor may go. */
    @ExceptionHandler(DataEaseTouchedException.class)
    ResponseEntity<Map<String, Object>> touched(DataEaseTouchedException e) {
        return ResponseEntity.status(e.status())
                .body(
                        Map.of(
                                "status", e.status(),
                                "code", DataEaseTouchedException.CODE,
                                "message", e.getMessage()));
    }

    /** Looks of a page and colours of its charts to choose from. */
    @GetMapping("/looks")
    public Map<String, Object> looks() {
        return DataEaseOutlineService.looks();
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

    /** @param again reads the names anew, after somebody renamed fields in self-report */
    public record Names(List<String> ids, Boolean again) {}

    /** Which of the listed datasets have Chinese field names only; reads names, never data. */
    @PostMapping("/datasets/names")
    public Mono<List<Map<String, Object>>> names(
            Authentication auth, ServerWebExchange exchange, @RequestBody Names body) {
        return run(
                auth,
                exchange,
                () ->
                        outlines.names(
                                (String) auth.getPrincipal(),
                                body.ids(),
                                Boolean.TRUE.equals(body.again())));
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
                        outlines.bind(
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

    /** What is known about a dataset so far; the first call starts the check. */
    @GetMapping("/datasets/{datasetId}/profile")
    public Mono<Map<String, Object>> profile(
            Authentication auth, ServerWebExchange exchange, @PathVariable String datasetId) {
        return run(auth, exchange, () -> outlines.profile((String) auth.getPrincipal(), datasetId));
    }

    /** What a text field holds, to choose a chart's conditions from. */
    @GetMapping("/datasets/{datasetId}/values")
    public Mono<Map<String, Object>> values(
            Authentication auth,
            ServerWebExchange exchange,
            @PathVariable String datasetId,
            @RequestParam String field) {
        return run(
                auth,
                exchange,
                () -> outlines.values((String) auth.getPrincipal(), datasetId, field));
    }

    /** What people can say about the page, a dataset or a chart, and why the rest does not fit. */
    @GetMapping("/sessions/{conversationId}/asks")
    public Mono<Map<String, Object>> asks(
            Authentication auth,
            ServerWebExchange exchange,
            @PathVariable String conversationId,
            @RequestParam(required = false) String chartId,
            @RequestParam(required = false) String datasetId) {
        return run(
                auth,
                exchange,
                () ->
                        outlines.asks(
                                (String) auth.getPrincipal(), conversationId, chartId, datasetId));
    }

    @GetMapping("/sessions/{conversationId}/outline")
    public Mono<DataEaseOutlineService.View> outline(
            Authentication auth, ServerWebExchange exchange, @PathVariable String conversationId) {
        return run(
                auth,
                exchange,
                () -> outlines.outline((String) auth.getPrincipal(), conversationId));
    }

    /**
     * @param mode empty: one empty block per dataset; rules: fill the empty ones without the model
     * @param datasetId with rules, the only block to fill
     */
    public record Start(String mode, String datasetId) {}

    @PostMapping("/sessions/{conversationId}/outline")
    public Mono<DataEaseOutlineService.View> startOutline(
            Authentication auth,
            ServerWebExchange exchange,
            @PathVariable String conversationId,
            @RequestBody Start body) {
        return run(
                auth,
                exchange,
                () ->
                        outlines.start(
                                (String) auth.getPrincipal(),
                                conversationId,
                                body.mode(),
                                body.datasetId()));
    }

    /**
     * @param version the outline version the user was looking at
     * @param edit what to change; null with undo
     * @param undo takes back the last change instead
     */
    public record OutlineChange(Integer version, DataEaseOutlineEdit edit, Boolean undo) {}

    @PatchMapping("/sessions/{conversationId}/outline")
    public Mono<DataEaseOutlineService.View> changeOutline(
            Authentication auth,
            ServerWebExchange exchange,
            @PathVariable String conversationId,
            @RequestBody OutlineChange body) {
        String userId = (String) auth.getPrincipal();
        return run(
                auth,
                exchange,
                () ->
                        Boolean.TRUE.equals(body.undo())
                                ? outlines.undo(userId, conversationId, version(body.version()))
                                : outlines.patch(
                                        userId,
                                        conversationId,
                                        version(body.version()),
                                        body.edit()));
    }

    /** Looks at the numbers of a version the page shows already; it may settle a few things. */
    @PostMapping("/sessions/{conversationId}/outline/check")
    public Mono<DataEaseOutlineService.View> checkOutline(
            Authentication auth,
            ServerWebExchange exchange,
            @PathVariable String conversationId,
            @RequestParam Integer version) {
        return run(
                auth,
                exchange,
                () -> outlines.check((String) auth.getPrincipal(), conversationId, version));
    }

    @GetMapping("/sessions/{conversationId}/outline/render")
    public Mono<Map<String, Object>> renderOutline(
            Authentication auth,
            ServerWebExchange exchange,
            @PathVariable String conversationId,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to) {
        return run(
                auth,
                exchange,
                () -> outlines.render((String) auth.getPrincipal(), conversationId, from, to));
    }

    @GetMapping("/sessions/{conversationId}/outline/charts/{chartId}/data")
    public Mono<Map<String, Object>> outlineChartData(
            Authentication auth,
            ServerWebExchange exchange,
            @PathVariable String conversationId,
            @PathVariable String chartId,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to) {
        return run(
                auth,
                exchange,
                () ->
                        outlines.chartData(
                                (String) auth.getPrincipal(), conversationId, chartId, from, to));
    }

    /**
     * @param version the outline version the user agreed to
     * @param name what they called it when they confirmed; null keeps the outline's title
     * @param directoryId where to file it; null keeps the directory chosen before
     */
    public record Build(Integer version, String name, String directoryId) {}

    /** Boxed above: a request without it must be answered with what is missing. */
    private static int version(Integer version) {
        if (version == null) throw new DatasetException("缺少大纲版本，请刷新页面后再试", 400);
        return version;
    }

    @PostMapping("/sessions/{conversationId}/build")
    public Mono<DataEaseOutlineService.Built> build(
            Authentication auth,
            ServerWebExchange exchange,
            @PathVariable String conversationId,
            @RequestBody Build body) {
        return run(
                auth,
                exchange,
                () ->
                        outlines.build(
                                (String) auth.getPrincipal(),
                                conversationId,
                                version(body.version()),
                                body.name(),
                                body.directoryId()));
    }

    /** Which step the dashboard being made is at. */
    @GetMapping("/sessions/{conversationId}/build")
    public Mono<Map<String, Object>> making(
            Authentication auth, ServerWebExchange exchange, @PathVariable String conversationId) {
        return run(
                auth,
                exchange,
                () -> outlines.making((String) auth.getPrincipal(), conversationId));
    }

    /** What a dashboard of this name would be saved as, as names must differ. */
    @GetMapping("/sessions/{conversationId}/naming")
    public Mono<Map<String, Object>> naming(
            Authentication auth,
            ServerWebExchange exchange,
            @PathVariable String conversationId,
            @RequestParam String name) {
        return run(
                auth,
                exchange,
                () -> dashboards.naming((String) auth.getPrincipal(), conversationId, name));
    }

    /** A change made by clicking on the finished dashboard; the rest of it stays as it is. */
    @PostMapping("/sessions/{conversationId}/edits")
    public Mono<DataEaseDashboardService.Edited> edit(
            Authentication auth,
            ServerWebExchange exchange,
            @PathVariable String conversationId,
            @RequestBody DataEaseDashboardEdit body) {
        return run(
                auth,
                exchange,
                () -> outlines.edit((String) auth.getPrincipal(), conversationId, body));
    }

    /**
     * @param edit what is going to be changed, as text: the assistant's own is passed on as it is
     * @param chartId the chart the assistant is limited to
     * @param said the user's words, null for a change made by clicking
     */
    public record Trial(
            String edit, String chartId, String datasetId, String said, String from, String to) {}

    /** The page as a change will leave it, shown while the change is being saved. */
    @PostMapping("/sessions/{conversationId}/trial")
    public Mono<Map<String, Object>> trial(
            Authentication auth,
            ServerWebExchange exchange,
            @PathVariable String conversationId,
            @RequestBody Trial body) {
        return run(
                auth,
                exchange,
                () ->
                        outlines.trial(
                                (String) auth.getPrincipal(),
                                conversationId,
                                body.edit(),
                                body.chartId(),
                                body.datasetId(),
                                body.said(),
                                body.from(),
                                body.to()));
    }

    @PostMapping("/sessions/{conversationId}/undo")
    public Mono<DataEaseDashboardService.Session> undo(
            Authentication auth,
            ServerWebExchange exchange,
            @PathVariable String conversationId,
            @RequestParam(required = false, defaultValue = "false") boolean overwrite) {
        return run(
                auth,
                exchange,
                () -> dashboards.undo((String) auth.getPrincipal(), conversationId, overwrite));
    }

    @GetMapping("/sessions")
    public Mono<List<Map<String, Object>>> conversations(
            Authentication auth, ServerWebExchange exchange) {
        return run(auth, exchange, () -> outlines.conversations((String) auth.getPrincipal()));
    }

    @DeleteMapping("/sessions/{conversationId}")
    public Mono<ResponseEntity<Void>> delete(
            Authentication auth, ServerWebExchange exchange, @PathVariable String conversationId) {
        return run(
                auth,
                exchange,
                () -> {
                    outlines.delete((String) auth.getPrincipal(), conversationId);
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
