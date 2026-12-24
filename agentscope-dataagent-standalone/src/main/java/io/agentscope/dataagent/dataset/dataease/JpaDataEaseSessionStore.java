package io.agentscope.dataagent.dataset.dataease;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.dataagent.web.persistence.jpa.DataEaseConversationEntity;
import io.agentscope.dataagent.web.persistence.jpa.DataEaseConversationRepository;
import java.io.IOException;
import java.util.List;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;

/** Keeps "dashboard from datasets" conversations in the platform database. */
@Component
public class JpaDataEaseSessionStore implements DataEaseSessionStore {
    private static final TypeReference<List<DataEaseDashboardService.DatasetRef>> REFS =
            new TypeReference<>() {};

    private final DataEaseConversationRepository repository;
    private final ObjectMapper json;

    public JpaDataEaseSessionStore(DataEaseConversationRepository repository, ObjectMapper json) {
        this.repository = repository;
        this.json = json;
    }

    private static String key(String userId, String conversationId) {
        return userId + ":" + conversationId;
    }

    @Override
    public DataEaseDashboardService.Session get(String userId, String conversationId) {
        return repository.findById(key(userId, conversationId)).map(this::session).orElse(null);
    }

    @Override
    public void put(String userId, DataEaseDashboardService.Session session) {
        String id = key(userId, session.conversationId());
        DataEaseConversationEntity entity =
                repository
                        .findById(id)
                        .orElseGet(
                                () ->
                                        new DataEaseConversationEntity(
                                                id, userId, session.conversationId()));
        try {
            entity.update(
                    json.writeValueAsString(session.datasets()),
                    session.dashboardId(),
                    session.dashboardName(),
                    session.editUrl());
            entity.place(session.orgId(), session.directoryId(), session.directoryName());
        } catch (IOException e) {
            throw new IllegalStateException("cannot store DataEase conversation", e);
        }
        repository.save(entity);
    }

    @Override
    public void delete(String userId, String conversationId) {
        repository.deleteById(key(userId, conversationId));
    }

    @Override
    public List<Entry> list(String userId, int limit) {
        return repository
                .findByUserIdOrderByUpdatedAtDesc(userId, PageRequest.of(0, limit))
                .stream()
                .map(e -> new Entry(session(e), e.getUpdatedAt()))
                .toList();
    }

    private DataEaseDashboardService.Session session(DataEaseConversationEntity e) {
        List<DataEaseDashboardService.DatasetRef> refs;
        try {
            refs = json.readValue(e.getDatasetsJson(), REFS);
        } catch (IOException ex) {
            refs = List.of();
        }
        return new DataEaseDashboardService.Session(
                e.getConversationId(),
                refs,
                e.getDashboardId(),
                e.getDashboardName(),
                e.getEditUrl(),
                e.getOrgId(),
                e.getDirectoryId(),
                e.getDirectoryName());
    }
}
