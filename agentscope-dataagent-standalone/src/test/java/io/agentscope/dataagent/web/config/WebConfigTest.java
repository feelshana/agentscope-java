package io.agentscope.dataagent.web.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.web.reactive.config.EnableWebFlux;

class WebConfigTest {
    @Configuration
    @EnableWebFlux
    static class Web {}

    @Test
    void filesWithAHashAreKeptForGoodAndThePageIsAskedForEveryTime() throws Exception {
        String script =
                Arrays.stream(
                                new PathMatchingResourcePatternResolver()
                                        .getResources("classpath*:/static/assets/*.js"))
                        .findFirst()
                        .orElseThrow()
                        .getFilename();
        try (var context = new AnnotationConfigApplicationContext(Web.class, WebConfig.class)) {
            var client = WebTestClient.bindToApplicationContext(context).build();
            client.get()
                    .uri("/assets/" + script)
                    .exchange()
                    .expectStatus()
                    .isOk()
                    .expectHeader()
                    .value(
                            "Cache-Control",
                            v -> assertThat(v).contains("max-age=31536000", "public", "immutable"));
            for (String page : new String[] {"/", "/dataease-studio", "/chat"})
                client.get()
                        .uri(page)
                        .exchange()
                        .expectStatus()
                        .isOk()
                        .expectHeader()
                        .valueEquals("Cache-Control", "no-cache");
            // A file of an older version is gone: that answer must not be kept.
            client.get()
                    .uri("/assets/index-gone.js")
                    .exchange()
                    .expectStatus()
                    .isNotFound()
                    .expectHeader()
                    .doesNotExist("Cache-Control");
        }
    }
}
