package io.agentscope.dataagent.web.persistence.jpa;

import java.time.Instant;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface AccessTokenRepository extends JpaRepository<AccessTokenEntity, String> {
    Optional<AccessTokenEntity> findByTokenHash(String tokenHash);

    @Modifying
    @Query("update AccessTokenEntity t set t.expiresAt=:until where t.userId=:user")
    int extend(String user, Instant until);

    /** Matches the digest, so a call made with a replaced token never marks the new one as used. */
    @Modifying
    @Query("update AccessTokenEntity t set t.lastUsedAt=:now where t.tokenHash=:hash")
    int touch(String hash, Instant now);

    @Modifying
    @Query("delete from AccessTokenEntity t where t.userId=:user")
    int revoke(String user);
}
