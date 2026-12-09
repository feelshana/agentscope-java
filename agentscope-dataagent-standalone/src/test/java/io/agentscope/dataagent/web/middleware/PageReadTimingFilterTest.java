package io.agentscope.dataagent.web.middleware;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.HikariPoolMXBean;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.reactive.HandlerMapping;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;

class PageReadTimingFilterTest {
    private final Logger logger = (Logger) LoggerFactory.getLogger(PageReadTimingFilter.class);
    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
    private final AtomicLong time = new AtomicLong();

    @SuppressWarnings("unchecked")
    private final ObjectProvider<DataSource> dataSources = mock(ObjectProvider.class);

    private final PageReadTimingFilter filter = new PageReadTimingFilter(dataSources, time::get);

    @BeforeEach
    void captureLogs() {
        logs.start();
        logger.addAppender(logs);
    }

    @AfterEach
    void detachLogs() {
        logger.detachAppender(logs);
        logs.stop();
    }

    @Test
    void slowApiIncludesPoolCountsAndRouteWithoutQueryParameters() {
        var hikari = mock(HikariDataSource.class);
        var pool = mock(HikariPoolMXBean.class);
        when(dataSources.getIfUnique()).thenReturn(hikari);
        when(hikari.getHikariPoolMXBean()).thenReturn(pool);
        when(pool.getActiveConnections()).thenReturn(10);
        when(pool.getThreadsAwaitingConnection()).thenReturn(5);
        when(pool.getTotalConnections()).thenReturn(10);
        var exchange =
                MockServerWebExchange.from(
                        MockServerHttpRequest.get("/api/dataset-groups/actual/calibers?q=private"));
        exchange.getAttributes()
                .put(
                        HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE,
                        "/api/dataset-groups/{id}/calibers");

        filter.filter(exchange, request -> completedAfter(3_500)).block();

        assertThat(logs.list)
                .singleElement()
                .satisfies(
                        event ->
                                assertThat(event.getFormattedMessage())
                                        .contains(
                                                "method=GET",
                                                "route=/api/dataset-groups/{id}/calibers",
                                                "elapsedMs=3500",
                                                "status=200",
                                                "outcome=complete",
                                                "poolActive=10",
                                                "poolIdle=0",
                                                "poolWaiting=5",
                                                "poolTotal=10")
                                        .doesNotContain("private", "actual"));
    }

    @Test
    void exceptionsAreLoggedWithStatusAndStillReachTheWebExceptionHandler() {
        var exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/api/other"));
        var failure = new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "private reason");

        assertThatThrownBy(
                        () ->
                                filter.filter(
                                                exchange,
                                                request -> {
                                                    time.addAndGet(TimeUnit.SECONDS.toNanos(4));
                                                    return Mono.error(failure);
                                                })
                                        .block())
                .isSameAs(failure);

        assertThat(logs.list)
                .singleElement()
                .satisfies(
                        event ->
                                assertThat(event.getFormattedMessage())
                                        .contains("status=503", "outcome=error", "poolActive=null")
                                        .doesNotContain("private reason"));
    }

    @Test
    void fastRequestsAndStreamingResponsesDoNotInspectThePool() {
        var fast = MockServerWebExchange.from(MockServerHttpRequest.get("/api/other"));
        var chat =
                MockServerWebExchange.from(MockServerHttpRequest.post("/api/agents/a/chat/stream"));
        var ndjson = MockServerWebExchange.from(MockServerHttpRequest.get("/api/stream"));
        ndjson.getResponse().getHeaders().setContentType(MediaType.APPLICATION_NDJSON);

        filter.filter(fast, request -> completedAfter(400)).block();
        filter.filter(chat, request -> completedAfter(4_000)).block();
        filter.filter(ndjson, request -> completedAfter(4_000)).block();

        assertThat(logs.list).isEmpty();
        verifyNoInteractions(dataSources);
    }

    @Test
    void existingPageReadsKeepTheirOneSecondThreshold() {
        var exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/api/dataset-groups"));

        filter.filter(exchange, request -> completedAfter(1_500)).block();

        assertThat(logs.list)
                .singleElement()
                .satisfies(
                        event ->
                                assertThat(event.getFormattedMessage()).contains("elapsedMs=1500"));
    }

    @Test
    void slowCancellationHasNoInventedResponseStatus() {
        var exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/api/other"));
        var pending = filter.filter(exchange, request -> Mono.never()).subscribe();
        time.addAndGet(TimeUnit.SECONDS.toNanos(4));
        pending.dispose();

        assertThat(logs.list)
                .singleElement()
                .satisfies(
                        event ->
                                assertThat(event.getFormattedMessage())
                                        .contains(
                                                "elapsedMs=4000", "status=null", "outcome=cancel"));
    }

    private Mono<Void> completedAfter(long millis) {
        time.addAndGet(TimeUnit.MILLISECONDS.toNanos(millis));
        return Mono.empty();
    }
}
