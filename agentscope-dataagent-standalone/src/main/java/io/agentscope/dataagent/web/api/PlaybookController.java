package io.agentscope.dataagent.web.api;

import io.agentscope.dataagent.dataset.DatasetException;
import io.agentscope.dataagent.dataset.KnowledgeBaseAccessService;
import io.agentscope.dataagent.dataset.MdlWorkspaceService;
import io.agentscope.dataagent.dataset.PlaybookCheck;
import io.agentscope.dataagent.dataset.Playbooks;
import io.agentscope.dataagent.dataset.WrenPublishedProject;
import java.nio.file.Path;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * spec171 P3: the draft's analysis playbooks with the platform's check against the published
 * tables, for the modeling page. Read-only: playbooks are written from the user's words in the
 * modeling chat. Requires MANAGE, like the draft it reads.
 */
@RestController
@RequestMapping("/api/dataset-groups/{groupId}/playbooks")
public class PlaybookController {
    private final KnowledgeBaseAccessService access;
    private final MdlWorkspaceService workspace;
    private final WrenPublishedProject projects;

    public PlaybookController(
            KnowledgeBaseAccessService access,
            MdlWorkspaceService workspace,
            WrenPublishedProject projects) {
        this.access = access;
        this.workspace = workspace;
        this.projects = projects;
    }

    /** One playbook of the draft; {@code published} says whether questions use it already. */
    public record Item(
            String title,
            String applies,
            String conclusion,
            boolean published,
            List<PlaybookCheck.StepResult> steps,
            List<String> findings) {}

    @GetMapping
    public Mono<List<Item>> list(@PathVariable String groupId, Authentication auth) {
        String user = (String) auth.getPrincipal();
        return Mono.fromCallable(
                        () -> {
                            access.requireManage(user, groupId);
                            Path published = projects.publishedRoot(groupId);
                            List<Playbooks.Playbook> live = Playbooks.read(published);
                            return Playbooks.read(workspace.workspaceRoot(groupId)).stream()
                                    .map(
                                            p -> {
                                                PlaybookCheck.Result r =
                                                        PlaybookCheck.check(published, p);
                                                Playbooks.Playbook same =
                                                        Playbooks.find(live, p.title());
                                                return new Item(
                                                        p.title(),
                                                        p.applies(),
                                                        p.conclusion(),
                                                        same != null
                                                                && same.text().equals(p.text()),
                                                        r.steps(),
                                                        r.findings());
                                            })
                                    .toList();
                        })
                .subscribeOn(Schedulers.boundedElastic())
                .onErrorMap(
                        DatasetException.class,
                        e ->
                                new ResponseStatusException(
                                        HttpStatus.valueOf(e.status()), e.getMessage(), e));
    }
}
