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
package io.agentscope.dataagent.web.middleware;

import com.zaxxer.hikari.HikariDataSource;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.ErrorResponse;
import org.springframework.web.reactive.HandlerMapping;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

/** Measures non-streaming API requests separately from browser connection queueing. */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class PageReadTimingFilter implements WebFilter {
    private static final Logger log = LoggerFactory.getLogger(PageReadTimingFilter.class);
    private static final Pattern CHAT_STREAM =
            Pattern.compile("/api/agents/[^/]+/chat/(stream|confirm)");
    private static final long SLOW_API_MS = 3_000;
    private static final long SLOW_PAGE_READ_MS = 1_000;

    private final ObjectProvider<DataSource> dataSources;
    private final LongSupplier nanoTime;

    @Autowired
    public PageReadTimingFilter(ObjectProvider<DataSource> dataSources) {
        this(dataSources, System::nanoTime);
    }

    PageReadTimingFilter(ObjectProvider<DataSource> dataSources, LongSupplier nanoTime) {
        this.dataSources = dataSources;
        this.nanoTime = nanoTime;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        String path = exchange.getRequest().getPath().pathWithinApplication().value();
        if (!path.startsWith("/api/")
                || (exchange.getRequest().getMethod() == HttpMethod.POST
                        && CHAT_STREAM.matcher(path).matches())) {
            return chain.filter(exchange);
        }
        return Mono.defer(
                () -> {
                    long start = nanoTime.getAsLong();
                    return Mono.defer(() -> chain.filter(exchange))
                            .doOnSuccess(
                                    ignored -> logSlow(exchange, path, start, "complete", null))
                            .doOnError(error -> logSlow(exchange, path, start, "error", error))
                            .doOnCancel(() -> logSlow(exchange, path, start, "cancel", null));
                });
    }

    private void logSlow(
            ServerWebExchange exchange, String path, long start, String outcome, Throwable error) {
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(nanoTime.getAsLong() - start);
        boolean pageRead =
                path.equals("/api/dataset-groups")
                        || (path.startsWith("/api/agents/") && path.endsWith("/workspace/files"));
        if (elapsedMs < (pageRead ? SLOW_PAGE_READ_MS : SLOW_API_MS)) return;
        MediaType contentType = exchange.getResponse().getHeaders().getContentType();
        if (contentType != null
                && (MediaType.TEXT_EVENT_STREAM.isCompatibleWith(contentType)
                        || MediaType.APPLICATION_NDJSON.isCompatibleWith(contentType))) return;

        var responseStatus = exchange.getResponse().getStatusCode();
        Integer status = responseStatus == null ? null : responseStatus.value();
        if (status == null && error instanceof ErrorResponse response) {
            status = response.getStatusCode().value();
        } else if (status == null && error != null) {
            status = 500;
        } else if (status == null && outcome.equals("complete")) {
            status = 200;
        }
        Object route = exchange.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        var pool =
                dataSources.getIfUnique() instanceof HikariDataSource hikari
                        ? hikari.getHikariPoolMXBean()
                        : null;
        log.warn(
                "[api-slow] requestId={} method={} route={} elapsedMs={} status={} outcome={}"
                        + " poolActive={} poolIdle={} poolWaiting={} poolTotal={}",
                exchange.getRequest().getId(),
                exchange.getRequest().getMethod(),
                route == null ? path : route,
                elapsedMs,
                status,
                outcome,
                pool == null ? null : pool.getActiveConnections(),
                pool == null ? null : pool.getIdleConnections(),
                pool == null ? null : pool.getThreadsAwaitingConnection(),
                pool == null ? null : pool.getTotalConnections());
    }
}
