package io.agentscope.dataagent.dataset.dataease;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.dataagent.web.persistence.jpa.DataEaseOutlineEntity;
import io.agentscope.dataagent.web.persistence.jpa.DataEaseOutlineRepository;
import java.io.IOException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;

/** Keeps outlines in the platform database, so closing the page loses nothing. */
@Component
public class JpaDataEaseOutlineStore implements DataEaseOutlineStore {
    private final DataEaseOutlineRepository repository;
    private final ObjectMapper json;

    public JpaDataEaseOutlineStore(DataEaseOutlineRepository repository, ObjectMapper json) {
        this.repository = repository;
        this.json = json;
    }

    private static String key(String userId, String conversationId) {
        return userId + ":" + conversationId;
    }

    @Override
    public DataEaseOutline latest(String userId, String conversationId) {
        return repository
                .findFirstByConversationOrderByVersionDesc(key(userId, conversationId))
                .map(this::read)
                .orElse(null);
    }

    @Override
    public DataEaseOutline version(String userId, String conversationId, int version) {
        return repository
                .findById(new DataEaseOutlineEntity.Key(key(userId, conversationId), version))
                .map(this::read)
                .orElse(null);
    }

    @Override
    public boolean add(String userId, String conversationId, DataEaseOutline outline) {
        String key = key(userId, conversationId);
        try {
            repository.saveAndFlush(
                    new DataEaseOutlineEntity(
                            key, outline.version(), outline.status().name(), write(outline)));
        } catch (DataIntegrityViolationException e) {
            return false;
        }
        if (outline.version() > KEPT) repository.deleteOlder(key, outline.version() - KEPT + 1);
        return true;
    }

    @Override
    public void update(String userId, String conversationId, DataEaseOutline outline) {
        repository
                .findById(
                        new DataEaseOutlineEntity.Key(
                                key(userId, conversationId), outline.version()))
                .ifPresent(
                        e -> {
                            e.update(outline.status().name(), write(outline));
                            repository.save(e);
                        });
    }

    @Override
    public void delete(String userId, String conversationId) {
        repository.deleteOlder(key(userId, conversationId), Integer.MAX_VALUE);
    }

    private String write(DataEaseOutline outline) {
        try {
            return json.writeValueAsString(outline);
        } catch (IOException e) {
            throw new IllegalStateException("cannot store DataEase outline", e);
        }
    }

    private DataEaseOutline read(DataEaseOutlineEntity e) {
        try {
            return json.readValue(e.getOutline(), DataEaseOutline.class);
        } catch (IOException ex) {
            throw new IllegalStateException("cannot read DataEase outline", ex);
        }
    }
}
