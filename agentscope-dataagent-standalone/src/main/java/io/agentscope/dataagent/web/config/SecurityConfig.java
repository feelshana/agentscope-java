/*
 * Copyright 2024-2026 the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.agentscope.dataagent.web.config;

import io.agentscope.dataagent.web.auth.AccessTokenService;
import io.agentscope.dataagent.web.auth.JwtService;
import io.agentscope.dataagent.web.auth.UserStore;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.web.reactive.EnableWebFluxSecurity;
import org.springframework.security.config.web.server.SecurityWebFiltersOrder;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.ReactiveSecurityContextHolder;
import org.springframework.security.web.server.SecurityWebFilterChain;
import org.springframework.security.web.server.authentication.HttpStatusServerEntryPoint;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.reactive.CorsConfigurationSource;
import org.springframework.web.cors.reactive.UrlBasedCorsConfigurationSource;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * WebFlux Security configuration for the agentscope-dataagent web application.
 *
 * <ul>
 *   <li>{@code POST /api/auth/login} — public (no token required)
 *   <li>{@code /api/mcp/{groupId}} — requires an access token (ADR0187), nothing else opens it
 *   <li>{@code /api/**} — requires authenticated user
 *   <li>{@code /**} — public (serves React SPA static files)
 * </ul>
 *
 * <p>JWT validation is performed by the {@link JwtAuthFilter} which is registered before the
 * security filter chain. CORS is configured to allow the Vite dev server ({@code
 * http://localhost:5173}) in addition to same-origin requests.
 */
@Configuration
@EnableWebFluxSecurity
public class SecurityConfig {

    @org.springframework.beans.factory.annotation.Value("${dataagent.cors.allowed-origins:*}")
    private List<String> allowedOrigins = List.of("*");

    @Bean
    public SecurityWebFilterChain securityWebFilterChain(
            ServerHttpSecurity http,
            JwtService jwtService,
            ObjectProvider<UserStore> users,
            ObjectProvider<AccessTokenService> accessTokens) {
        return http.csrf(ServerHttpSecurity.CsrfSpec::disable)
                .headers(
                        headers ->
                                headers.frameOptions(
                                        frame ->
                                                frame.mode(
                                                        org.springframework.security.web.server
                                                                .header
                                                                .XFrameOptionsServerHttpHeadersWriter
                                                                .Mode.SAMEORIGIN)))
                .cors(cors -> cors.configurationSource(corsConfigurationSource()))
                .authorizeExchange(
                        auth ->
                                auth.pathMatchers(HttpMethod.GET, "/api/auth/options")
                                        .permitAll()
                                        .pathMatchers(
                                                HttpMethod.POST,
                                                "/api/auth/login",
                                                "/api/auth/bi-login",
                                                "/api/auth/bi-account-login")
                                        .permitAll()
                                        .pathMatchers("/actuator/health", "/actuator/info")
                                        .permitAll()
                                        .pathMatchers("/api/webhook/**")
                                        .permitAll()
                                        .pathMatchers(
                                                "/api/scheduled-tasks", "/api/scheduled-tasks/**")
                                        .denyAll()
                                        .pathMatchers("/api/mcp/**")
                                        .hasAuthority(AccessTokenService.AUTHORITY)
                                        .pathMatchers("/api/**")
                                        .authenticated()
                                        .anyExchange()
                                        .permitAll())
                .exceptionHandling(
                        ex ->
                                ex.authenticationEntryPoint(
                                        new HttpStatusServerEntryPoint(HttpStatus.UNAUTHORIZED)))
                .addFilterBefore(
                        new JwtAuthFilter(jwtService, users),
                        SecurityWebFiltersOrder.AUTHENTICATION)
                .addFilterBefore(
                        new AccessTokenFilter(accessTokens), SecurityWebFiltersOrder.AUTHENTICATION)
                .build();
    }

    @Bean
    public CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration config = new CorsConfiguration();
        config.setAllowedOriginPatterns(allowedOrigins);
        config.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        config.setAllowedHeaders(List.of("*"));
        config.setAllowCredentials(true);
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", config);
        return source;
    }

    /**
     * Recognises access tokens on the MCP address only, so everywhere else such a token is simply an
     * invalid credential. The identity carries no role, whatever roles its user has.
     */
    static class AccessTokenFilter implements WebFilter {
        private static final PathPattern ADDRESS =
                PathPatternParser.defaultInstance.parse("/api/mcp/{groupId}");

        private final ObjectProvider<AccessTokenService> tokens;

        AccessTokenFilter(ObjectProvider<AccessTokenService> tokens) {
            this.tokens = tokens;
        }

        @Override
        public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
            String header = exchange.getRequest().getHeaders().getFirst("Authorization");
            AccessTokenService service = tokens.getIfAvailable();
            if (service == null
                    || header == null
                    || !header.startsWith("Bearer ")
                    || !ADDRESS.matches(exchange.getRequest().getPath().pathWithinApplication()))
                return chain.filter(exchange);
            return Mono.fromCallable(() -> service.authenticate(header.substring(7).trim()))
                    .subscribeOn(Schedulers.boundedElastic())
                    .flatMap(
                            found -> {
                                if (found.isEmpty()) return chain.filter(exchange);
                                var auth =
                                        new UsernamePasswordAuthenticationToken(
                                                found.get().userId(),
                                                null,
                                                List.of(
                                                        new SimpleGrantedAuthority(
                                                                AccessTokenService.AUTHORITY)));
                                auth.setDetails(found.get());
                                return chain.filter(exchange)
                                        .contextWrite(
                                                ReactiveSecurityContextHolder.withAuthentication(
                                                        auth));
                            });
        }
    }

    /** WebFilter that extracts and validates the JWT Bearer token from each request. */
    static class JwtAuthFilter implements WebFilter {

        private static final Logger log = LoggerFactory.getLogger(JwtAuthFilter.class);

        private final JwtService jwtService;
        private final ObjectProvider<UserStore> users;

        JwtAuthFilter(JwtService jwtService, ObjectProvider<UserStore> users) {
            this.jwtService = jwtService;
            this.users = users;
        }

        @Override
        public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
            String path = exchange.getRequest().getPath().value();
            if (path.startsWith("/api/auth/") || path.startsWith("/api/admin/")) {
                exchange.getResponse().getHeaders().setCacheControl("no-store");
            }
            String header = exchange.getRequest().getHeaders().getFirst("Authorization");
            String token = null;
            if (header != null && header.startsWith("Bearer ")) {
                token = header.substring(7);
            } else if (!path.startsWith("/api/artifacts/")
                    && !path.startsWith("/api/admin/deployment/")) {
                // Legacy endpoints only; durable attachments require Authorization.
                // Fallback: read token from query parameter (for <img src> etc.)
                String qp = exchange.getRequest().getQueryParams().getFirst("token");
                if (qp != null && !qp.isBlank()) {
                    token = qp;
                }
            }
            if (token == null) {
                return chain.filter(exchange);
            }
            try {
                Claims claims = jwtService.parse(token);
                String userId = jwtService.extractUserId(claims);
                List<String> roles = jwtService.extractRoles(claims);
                if (path.startsWith("/api/")
                        && roles.stream().anyMatch("admin"::equalsIgnoreCase)) {
                    return Mono.fromCallable(
                                    () -> {
                                        UserStore store = users.getIfAvailable();
                                        return store != null
                                                && store.findById(userId)
                                                        .map(
                                                                u ->
                                                                        u.roles().stream()
                                                                                .anyMatch(
                                                                                        "admin"
                                                                                                ::equalsIgnoreCase))
                                                        .orElse(false);
                                    })
                            .subscribeOn(Schedulers.boundedElastic())
                            .flatMap(
                                    currentAdmin ->
                                            authenticated(
                                                    exchange,
                                                    chain,
                                                    userId,
                                                    currentAdmin
                                                            ? roles
                                                            : roles.stream()
                                                                    .filter(
                                                                            r ->
                                                                                    !"admin"
                                                                                            .equalsIgnoreCase(
                                                                                                    r))
                                                                    .toList()));
                }
                return authenticated(exchange, chain, userId, roles);
            } catch (JwtException e) {
                log.debug("JWT validation failed: {}", e.getMessage());
                return chain.filter(exchange);
            }
        }

        private static Mono<Void> authenticated(
                ServerWebExchange exchange,
                WebFilterChain chain,
                String userId,
                List<String> roles) {
            var authorities =
                    roles.stream()
                            .map(
                                    r ->
                                            new SimpleGrantedAuthority(
                                                    "ROLE_" + r.toUpperCase(java.util.Locale.ROOT)))
                            .toList();
            var auth = new UsernamePasswordAuthenticationToken(userId, null, authorities);
            return chain.filter(exchange)
                    .contextWrite(ReactiveSecurityContextHolder.withAuthentication(auth));
        }
    }
}
