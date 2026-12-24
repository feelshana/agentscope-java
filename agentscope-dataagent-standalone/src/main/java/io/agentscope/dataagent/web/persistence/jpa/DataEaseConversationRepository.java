package io.agentscope.dataagent.web.persistence.jpa;

import java.util.List;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface DataEaseConversationRepository
        extends JpaRepository<DataEaseConversationEntity, String> {
    List<DataEaseConversationEntity> findByUserIdOrderByUpdatedAtDesc(String userId, Pageable page);
}
