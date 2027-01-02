package io.agentscope.dataagent.dataset.dataease;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.agentscope.dataagent.web.persistence.jpa.DataEaseRevisionEntity;
import io.agentscope.dataagent.web.persistence.jpa.DataEaseRevisionRepository;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import org.springframework.stereotype.Component;

/** Keeps earlier dashboard versions in the platform database, so a restart loses no undo step. */
@Component
public class JpaDataEaseRevisionStore implements DataEaseRevisionStore {

    private static final int MAX_NAME = 200;
    private static final int MAX_SUMMARY = 500;

    private final DataEaseRevisionRepository repository;
    private final ObjectMapper json;

    public JpaDataEaseRevisionStore(DataEaseRevisionRepository repository, ObjectMapper json) {
        this.repository = repository;
        this.json = json;
    }

    private static String key(String userId, String conversationId) {
        return userId + ":" + conversationId;
    }

    @Override
    public void push(String userId, String conversationId, Revision r) {
        String key = key(userId, conversationId);
        List<Object[]> known = repository.notes(key);
        int version = known.isEmpty() ? 1 : ((Number) known.get(0)[0]).intValue() + 1;
        repository.saveAndFlush(
                new DataEaseRevisionEntity(
                        key,
                        version,
                        cut(r.name() == null ? "" : r.name(), MAX_NAME),
                        cut(r.summary(), MAX_SUMMARY),
                        pack(r)));
        if (version > KEPT) repository.deleteOlder(key, version - KEPT + 1);
    }

    @Override
    public Revision peek(String userId, String conversationId) {
        return repository
                .findFirstByConversationOrderByVersionDesc(key(userId, conversationId))
                .map(this::unpack)
                .orElse(null);
    }

    @Override
    public void pop(String userId, String conversationId) {
        String key = key(userId, conversationId);
        List<Object[]> known = repository.notes(key);
        if (!known.isEmpty()) repository.deleteVersion(key, ((Number) known.get(0)[0]).intValue());
    }

    @Override
    public void written(String userId, String conversationId, String contentId) {
        repository
                .findFirstByConversationOrderByVersionDesc(key(userId, conversationId))
                .ifPresent(
                        e ->
                                repository.saveAndFlush(
                                        new DataEaseRevisionEntity(
                                                e.getConversation(),
                                                e.getVersion(),
                                                e.getName(),
                                                e.getSummary(),
                                                pack(unpack(e).written(contentId)))));
    }

    @Override
    public Steps steps(String userId, String conversationId) {
        List<Object[]> known = repository.notes(key(userId, conversationId));
        return known.isEmpty() ? Steps.NONE : new Steps(known.size(), (String) known.get(0)[1]);
    }

    @Override
    public void delete(String userId, String conversationId) {
        repository.deleteOlder(key(userId, conversationId), Integer.MAX_VALUE);
    }

    private static String cut(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max);
    }

    /** Definitions repeat the same settings chart after chart: gzip makes them a tenth. */
    private byte[] pack(Revision r) {
        ObjectNode all = json.createObjectNode();
        all.put("canvasStyleData", r.canvasStyleData());
        all.put("componentData", r.componentData());
        all.set("views", r.views());
        if (r.written() != null) all.put("written", r.written());
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (GZIPOutputStream zip = new GZIPOutputStream(out)) {
            zip.write(json.writeValueAsBytes(all));
        } catch (IOException e) {
            throw new IllegalStateException("cannot store DataEase revision", e);
        }
        return out.toByteArray();
    }

    private Revision unpack(DataEaseRevisionEntity e) {
        try (GZIPInputStream zip =
                new GZIPInputStream(new ByteArrayInputStream(e.getDefinition()))) {
            JsonNode all = json.readTree(zip.readAllBytes());
            return new Revision(
                    e.getName(),
                    e.getSummary(),
                    all.path("canvasStyleData").asText("{}"),
                    all.path("componentData").asText("[]"),
                    all.path("views") instanceof ObjectNode views ? views : json.createObjectNode(),
                    all.path("written").asText(null));
        } catch (IOException ex) {
            throw new IllegalStateException("cannot read DataEase revision", ex);
        }
    }
}
