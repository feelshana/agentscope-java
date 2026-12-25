package io.agentscope.dataagent.web.persistence.jpa;

import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;

public interface DataEaseRevisionRepository
        extends JpaRepository<DataEaseRevisionEntity, DataEaseRevisionEntity.Key> {

    Optional<DataEaseRevisionEntity> findFirstByConversationOrderByVersionDesc(String conversation);

    /** The newest version's number and note without its definition, which can be large. */
    @Query(
            "select r.version, r.summary from DataEaseRevisionEntity r where r.conversation = ?1"
                    + " order by r.version desc")
    java.util.List<Object[]> notes(String conversation);

    @Modifying
    @Transactional
    @Query("delete from DataEaseRevisionEntity r where r.conversation = ?1 and r.version < ?2")
    void deleteOlder(String conversation, int version);

    @Modifying
    @Transactional
    @Query("delete from DataEaseRevisionEntity r where r.conversation = ?1 and r.version = ?2")
    void deleteVersion(String conversation, int version);
}
