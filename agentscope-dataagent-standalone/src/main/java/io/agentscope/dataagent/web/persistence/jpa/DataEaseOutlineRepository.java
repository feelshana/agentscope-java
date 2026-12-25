package io.agentscope.dataagent.web.persistence.jpa;

import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;

public interface DataEaseOutlineRepository
        extends JpaRepository<DataEaseOutlineEntity, DataEaseOutlineEntity.Key> {
    Optional<DataEaseOutlineEntity> findFirstByConversationOrderByVersionDesc(String conversation);

    @Modifying
    @Transactional
    @Query("delete from DataEaseOutlineEntity o where o.conversation = ?1 and o.version < ?2")
    void deleteOlder(String conversation, int version);
}
