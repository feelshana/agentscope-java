package io.agentscope.dataagent.web.api;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/** spec172: the report address binds from the shipped configuration, '#' and '?' included. */
class ReportLinkControllerTest {
    private final ApplicationContextRunner app =
            new ApplicationContextRunner()
                    .withInitializer(new ConfigDataApplicationContextInitializer())
                    .withBean(ReportLinkController.class);

    @Test
    void theShippedAddressIsUsedUnlessTheDeploymentChangesIt() {
        app.run(
                c ->
                        assertThat(c.getBean(ReportLinkController.class).reportLink().urlPrefix())
                                .isEqualTo("https://dc.migu.cn/sdar/#/reportView?id="));
        app.withPropertyValues("dataagent.report.url-prefix=")
                .run(
                        c ->
                                assertThat(
                                                c.getBean(ReportLinkController.class)
                                                        .reportLink()
                                                        .urlPrefix())
                                        .isEmpty());
    }
}
