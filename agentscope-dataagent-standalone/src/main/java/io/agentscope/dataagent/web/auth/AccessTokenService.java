package io.agentscope.dataagent.web.auth;

import io.agentscope.dataagent.web.persistence.jpa.AccessTokenEntity;
import io.agentscope.dataagent.web.persistence.jpa.AccessTokenRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Access tokens for external AI clients (ADR0187). A token only opens the MCP question address,
 * carries no role, and can be renewed, replaced or revoked by its user. Sign-in tokens are separate.
 */
@Service
public class AccessTokenService {
    /** The only authority an access token grants. */
    public static final String AUTHORITY = "SCOPE_ask";

    static final Duration LIFETIME = Duration.ofDays(30);
    private static final String PREFIX = "dak_";
    private static final int SECRET_BYTES = 32;
    private static final Logger log = LoggerFactory.getLogger(AccessTokenService.class);

    private final AccessTokenRepository tokens;
    private final UserStore users;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    public record Status(
            Instant createdAt, Instant expiresAt, Instant lastUsedAt, boolean expired) {}

    /** The plain token appears here once and is never stored or logged. */
    public record Issued(String token, Status status) {
        @Override
        public String toString() {
            return "Issued[status=" + status + "]";
        }
    }

    /** Who a presented token belongs to; an expired one may connect but not ask. */
    public record Grant(String userId, String tokenHash, Instant expiresAt, boolean expired) {}

    @Autowired
    public AccessTokenService(AccessTokenRepository tokens, UserStore users) {
        this(tokens, users, Clock.systemUTC());
    }

    AccessTokenService(AccessTokenRepository tokens, UserStore users, Clock clock) {
        this.tokens = tokens;
        this.users = users;
        this.clock = clock;
    }

    /** Creates the user's token, or replaces it: the previous one stops working at once. */
    public Issued issue(String userId) {
        byte[] secret = new byte[SECRET_BYTES];
        random.nextBytes(secret);
        String token = PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
        Instant now = now();
        var saved =
                tokens.save(new AccessTokenEntity(userId, hash(token), now, now.plus(LIFETIME)));
        log.info("Access token issued: user={}", userId);
        return new Issued(token, status(saved));
    }

    public Optional<Status> status(String userId) {
        return tokens.findById(userId).map(this::status);
    }

    /** Counts from now, also after expiry, so the client's configuration never has to change. */
    @Transactional
    public Optional<Status> renew(String userId) {
        if (tokens.extend(userId, now().plus(LIFETIME)) == 0) return Optional.empty();
        log.info("Access token renewed: user={}", userId);
        return status(userId);
    }

    @Transactional
    public void revoke(String userId) {
        if (tokens.revoke(userId) > 0) log.info("Access token revoked: user={}", userId);
    }

    /** Empty when the token is unknown, replaced or revoked, or its user no longer exists. */
    public Optional<Grant> authenticate(String token) {
        if (token == null || !token.startsWith(PREFIX)) return Optional.empty();
        return tokens.findByTokenHash(hash(token))
                .filter(found -> users.findById(found.getUserId()).isPresent())
                .map(
                        found ->
                                new Grant(
                                        found.getUserId(),
                                        found.getTokenHash(),
                                        found.getExpiresAt(),
                                        expired(found)));
    }

    @Transactional
    public void markUsed(Grant grant) {
        tokens.touch(grant.tokenHash(), now());
    }

    /** True in the last days before expiry, when an answer should mention it. */
    public boolean expiresSoon(Grant grant) {
        return grant.expiresAt().isBefore(now().plus(Duration.ofDays(3)));
    }

    private Status status(AccessTokenEntity token) {
        return new Status(
                token.getCreatedAt(), token.getExpiresAt(), token.getLastUsedAt(), expired(token));
    }

    private boolean expired(AccessTokenEntity token) {
        return !now().isBefore(token.getExpiresAt());
    }

    /** The database keeps microseconds. */
    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    private static String hash(String token) {
        try {
            return HexFormat.of()
                    .formatHex(
                            MessageDigest.getInstance("SHA-256")
                                    .digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
