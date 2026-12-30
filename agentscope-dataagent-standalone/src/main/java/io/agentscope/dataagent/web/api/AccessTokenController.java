package io.agentscope.dataagent.web.api;

import io.agentscope.dataagent.web.auth.AccessTokenService;
import java.time.Instant;
import java.util.function.Supplier;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/** The signed-in user's own access token for external AI clients (spec184). */
@RestController
@RequestMapping("/api/access-token")
public class AccessTokenController {
    private final AccessTokenService tokens;

    public AccessTokenController(AccessTokenService tokens) {
        this.tokens = tokens;
    }

    /** {@code token} is present only in the response that created it. */
    public record View(
            boolean exists,
            String token,
            Instant createdAt,
            Instant expiresAt,
            Instant lastUsedAt,
            boolean expired) {
        static final View NONE = new View(false, null, null, null, null, false);

        static View of(String token, AccessTokenService.Status status) {
            return new View(
                    true,
                    token,
                    status.createdAt(),
                    status.expiresAt(),
                    status.lastUsedAt(),
                    status.expired());
        }

        @Override
        public String toString() {
            return "View[exists=" + exists + ", expiresAt=" + expiresAt + "]";
        }
    }

    @GetMapping
    public Mono<ResponseEntity<View>> status(Authentication auth) {
        return run(
                () ->
                        tokens.status(user(auth))
                                .map(status -> View.of(null, status))
                                .orElse(View.NONE));
    }

    @PostMapping
    public Mono<ResponseEntity<View>> issue(Authentication auth) {
        return run(
                () -> {
                    var issued = tokens.issue(user(auth));
                    return View.of(issued.token(), issued.status());
                });
    }

    @PostMapping("/renew")
    public Mono<ResponseEntity<View>> renew(Authentication auth) {
        return run(
                () ->
                        tokens.renew(user(auth))
                                .map(status -> View.of(null, status))
                                .orElseThrow(
                                        () ->
                                                new ResponseStatusException(
                                                        HttpStatus.NOT_FOUND, "还没有接入令牌，请先生成")));
    }

    @DeleteMapping
    public Mono<ResponseEntity<View>> revoke(Authentication auth) {
        return run(
                () -> {
                    tokens.revoke(user(auth));
                    return View.NONE;
                });
    }

    private static String user(Authentication auth) {
        return (String) auth.getPrincipal();
    }

    private static Mono<ResponseEntity<View>> run(Supplier<View> action) {
        return Mono.fromSupplier(action)
                .map(view -> ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(view))
                .subscribeOn(Schedulers.boundedElastic());
    }
}
