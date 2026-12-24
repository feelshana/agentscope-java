package io.agentscope.dataagent.web.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.dataagent.dataset.DashboardService;
import io.agentscope.dataagent.dataset.DatasetException;
import io.agentscope.dataagent.tools.data.DashboardQueryService;
import io.agentscope.dataagent.web.session.DashboardDeletionService;
import io.agentscope.dataagent.web.share.AgentAccessGuard;
import io.agentscope.dataagent.web.share.AgentAclService.Tier;
import java.util.List;
import java.util.concurrent.Callable;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/** Authenticated asset APIs; generated code is returned as JSON, never executable same-origin HTML. */
@RestController
@RequestMapping("/api/dashboards")
public class DashboardController {
    private final DashboardService dashboards;
    private final DashboardQueryService queries;
    private final AgentAccessGuard guard;
    private final DashboardDeletionService deletion;
    private final io.agentscope.dataagent.web.persistence.jpa.UserEntityRepository users;
    private static final ObjectMapper JSON = new ObjectMapper();

    public DashboardController(
            DashboardService dashboards,
            DashboardQueryService queries,
            AgentAccessGuard guard,
            DashboardDeletionService deletion,
            io.agentscope.dataagent.web.persistence.jpa.UserEntityRepository users) {
        this.dashboards = dashboards;
        this.queries = queries;
        this.guard = guard;
        this.deletion = deletion;
        this.users = users;
    }

    public record Create(String groupId, String title, String description) {}

    public record Publish(String revision) {}

    public record Restore(String revision, String targetRevision) {}

    public record Metadata(String title, String description, String expectedUpdatedAt) {}

    public record Query(boolean draft, String revision, String sql) {}

    private <T> Mono<T> authorized(Authentication auth, Callable<T> action) {
        return Mono.fromCallable(
                        () -> {
                            guard.require(
                                    (String) auth.getPrincipal(),
                                    DashboardService.AGENT_ID,
                                    Tier.RUN);
                            return action.call();
                        })
                .subscribeOn(Schedulers.boundedElastic())
                .onErrorMap(
                        DatasetException.class,
                        e ->
                                new org.springframework.web.server.ResponseStatusException(
                                        org.springframework.http.HttpStatus.valueOf(e.status()),
                                        e.getMessage(),
                                        e));
    }

    public record LibraryItem(
            @com.fasterxml.jackson.annotation.JsonUnwrapped DashboardService.View dashboard,
            String creatorName) {}

    @GetMapping
    public Mono<List<LibraryItem>> list(Authentication auth) {
        return authorized(
                auth,
                () -> {
                    var visible = dashboards.list((String) auth.getPrincipal());
                    var names = new java.util.HashMap<String, String>();
                    users.findAllById(
                                    visible.stream()
                                            .map(DashboardService.View::creatorId)
                                            .filter(java.util.Objects::nonNull)
                                            .distinct()
                                            .toList())
                            .forEach(
                                    user ->
                                            names.put(
                                                    user.getUserId(),
                                                    user.getDisplayName() == null
                                                                    || user.getDisplayName()
                                                                            .isBlank()
                                                            ? user.getUsername()
                                                            : user.getDisplayName()));
                    return visible.stream()
                            .map(
                                    item ->
                                            new LibraryItem(
                                                    item,
                                                    names.getOrDefault(item.creatorId(), "已移除用户")))
                            .toList();
                });
    }

    @PostMapping
    public Mono<DashboardService.View> create(Authentication auth, @RequestBody Create body) {
        return authorized(
                auth,
                () ->
                        dashboards.create(
                                (String) auth.getPrincipal(),
                                body.groupId(),
                                body.title(),
                                body.description()));
    }

    public record Detail(
            @com.fasterxml.jackson.annotation.JsonUnwrapped DashboardService.View dashboard,
            String lastEditorName,
            String editedAt,
            boolean resetContext,
            String undoRevision) {}

    @GetMapping("/{id}")
    public Mono<Detail> get(
            Authentication auth,
            @PathVariable String id,
            @RequestParam(defaultValue = "false") boolean draft) {
        return authorized(
                auth,
                () -> {
                    var view = dashboards.get((String) auth.getPrincipal(), id, draft);
                    var edit = view.fileCheck() == null ? null : view.fileCheck().edit();
                    if (edit == null) return new Detail(view, null, null, false, null);
                    String name =
                            users.findById(edit.user())
                                    .map(
                                            user ->
                                                    user.getDisplayName() == null
                                                                    || user.getDisplayName()
                                                                            .isBlank()
                                                            ? user.getUsername()
                                                            : user.getDisplayName())
                                    .orElse("已移除用户");
                    return new Detail(view, name, edit.time(), edit.reset(), edit.undoRevision());
                });
    }

    @PatchMapping("/{id}")
    public Mono<DashboardService.View> updateMetadata(
            Authentication auth, @PathVariable String id, @RequestBody Metadata body) {
        return authorized(
                auth,
                () ->
                        dashboards.updateMetadata(
                                (String) auth.getPrincipal(),
                                id,
                                body.title(),
                                body.description(),
                                body.expectedUpdatedAt()));
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(org.springframework.http.HttpStatus.NO_CONTENT)
    public Mono<Void> delete(Authentication auth, @PathVariable String id) {
        return authorized(
                auth,
                () -> {
                    deletion.delete((String) auth.getPrincipal(), id);
                    return null;
                });
    }

    public record CopyDraft(String revision, String title) {}

    @PostMapping("/{id}/sync-model")
    public Mono<DashboardService.View> syncModel(
            Authentication auth, @PathVariable String id, @RequestBody Publish body) {
        return authorized(
                auth,
                () ->
                        dashboards.syncModel(
                                (String) auth.getPrincipal(),
                                id,
                                body.revision(),
                                () -> deletion.requireIdle(id)));
    }

    @PostMapping("/{id}/duplicate")
    public Mono<DashboardService.View> duplicate(
            Authentication auth, @PathVariable String id, @RequestBody CopyDraft body) {
        return authorized(
                auth,
                () ->
                        dashboards.duplicate(
                                (String) auth.getPrincipal(),
                                id,
                                body.revision(),
                                body.title(),
                                () -> deletion.requireIdle(id)));
    }

    @PostMapping("/{id}/restore-published")
    public Mono<DashboardService.View> restorePublished(
            Authentication auth, @PathVariable String id, @RequestBody Restore body) {
        return authorized(
                auth,
                () ->
                        dashboards.restorePublished(
                                (String) auth.getPrincipal(),
                                id,
                                body.revision(),
                                body.targetRevision(),
                                () -> deletion.requireIdle(id)));
    }

    @PostMapping("/{id}/checkpoint")
    public Mono<DashboardService.Checkpoint> checkpoint(
            Authentication auth, @PathVariable String id, @RequestBody Publish body) {
        return authorized(
                auth,
                () ->
                        dashboards.checkpoint(
                                (String) auth.getPrincipal(),
                                id,
                                body.revision(),
                                () -> deletion.requireIdle(id)));
    }

    @PostMapping("/{id}/restore")
    public Mono<DashboardService.View> restore(
            Authentication auth, @PathVariable String id, @RequestBody Restore body) {
        return authorized(
                auth,
                () ->
                        dashboards.restore(
                                (String) auth.getPrincipal(),
                                id,
                                body.revision(),
                                body.targetRevision(),
                                () -> deletion.requireIdle(id)));
    }

    @PostMapping("/{id}/publish")
    public Mono<DashboardService.View> publish(
            Authentication auth, @PathVariable String id, @RequestBody Publish body) {
        return authorized(
                auth, () -> dashboards.publish((String) auth.getPrincipal(), id, body.revision()));
    }

    @PostMapping("/{id}/check")
    public Mono<DashboardService.View> check(
            Authentication auth, @PathVariable String id, @RequestBody Publish body) {
        return authorized(
                auth,
                () ->
                        dashboards.checkIdleDraft(
                                (String) auth.getPrincipal(),
                                id,
                                body.revision(),
                                () -> deletion.requireIdle(id)));
    }

    @PostMapping("/{id}/query")
    public Mono<java.util.Map<String, Object>> query(
            Authentication auth, @PathVariable String id, @RequestBody Query body) {
        return authorized(
                auth,
                () -> {
                    String result =
                            queries.query(
                                    (String) auth.getPrincipal(),
                                    id,
                                    body.draft(),
                                    body.revision(),
                                    body.sql());
                    var normalized = DashboardQueryService.normalize(result, false);
                    // Boot 4 uses Jackson 3 on HTTP; never expose a Jackson 2 tree as a POJO.
                    return JSON.convertValue(
                            normalized,
                            new com.fasterxml.jackson.core.type.TypeReference<
                                    java.util.Map<String, Object>>() {});
                });
    }
}
