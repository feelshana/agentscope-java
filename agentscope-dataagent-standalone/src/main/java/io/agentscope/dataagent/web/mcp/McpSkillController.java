package io.agentscope.dataagent.web.mcp;

import io.agentscope.dataagent.dataset.DatasetException;
import io.agentscope.dataagent.dataset.KnowledgeBaseAccessService;
import io.agentscope.dataagent.web.persistence.jpa.DatasetGroupEntity;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * The skill package a MobileWork user uploads once per topic (spec184): when to ask the topic's
 * tool and how to pass its answer on. It holds no token and no data.
 */
@RestController
public class McpSkillController {
    private static final int MAX_ABOUT = 300;

    private final KnowledgeBaseAccessService access;

    public McpSkillController(KnowledgeBaseAccessService access) {
        this.access = access;
    }

    @GetMapping("/api/mcp-skill/{groupId}")
    public Mono<ResponseEntity<byte[]>> download(
            @PathVariable String groupId, Authentication auth) {
        String user = (String) auth.getPrincipal();
        return Mono.fromCallable(() -> topic(user, groupId))
                .subscribeOn(Schedulers.boundedElastic())
                .map(
                        topic -> {
                            String name = name(topic.getId());
                            return ResponseEntity.ok()
                                    .contentType(MediaType.parseMediaType("application/zip"))
                                    .cacheControl(CacheControl.noStore())
                                    .header(
                                            HttpHeaders.CONTENT_DISPOSITION,
                                            "attachment; filename=\"" + name + ".zip\"")
                                    .body(
                                            zip(
                                                    name + "/SKILL.md",
                                                    document(
                                                            name,
                                                            topic.getName(),
                                                            topic.getDescription())));
                        });
    }

    private DatasetGroupEntity topic(String user, String groupId) {
        try {
            var group = access.requireQuery(user, groupId);
            if (group.getMdlVersion() >= 1) return group;
        } catch (DatasetException exception) {
            // Answered like an unpublished topic, so a stranger cannot tell them apart.
        }
        throw new ResponseStatusException(HttpStatus.NOT_FOUND, McpController.UNAVAILABLE);
    }

    /** The page gives the tool the same name, so users look for one name in both menus. */
    static String name(String topicId) {
        return "askdata-" + topicId.substring(0, Math.min(4, topicId.length()));
    }

    static String document(String name, String topic, String description) {
        String about = plain(description);
        if (about.length() > MAX_ABOUT) about = about.substring(0, MAX_ABOUT) + "…";
        if (!about.isEmpty()) about = "范围：" + about.replaceFirst("[。；，…]+$", "") + "。";
        return template()
                .replace("{{name}}", name)
                .replace("{{topic}}", plain(topic))
                .replace("{{about}}", about);
    }

    /** Topic owners write these texts; one line without YAML syntax keeps the file header valid. */
    private static String plain(String text) {
        return text == null
                ? ""
                : text.replaceAll("[\\s\\p{Cntrl}]+", " ")
                        .replace(':', '：')
                        .replace('#', '＃')
                        .replace("{{", "")
                        .strip();
    }

    private static String template() {
        try {
            return new ClassPathResource("mobilework/SKILL.md")
                    .getContentAsString(StandardCharsets.UTF_8)
                    .replace("\r\n", "\n");
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    private static byte[] zip(String path, String text) {
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes, StandardCharsets.UTF_8)) {
            zip.putNextEntry(new ZipEntry(path));
            zip.write(text.getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
        return bytes.toByteArray();
    }
}
