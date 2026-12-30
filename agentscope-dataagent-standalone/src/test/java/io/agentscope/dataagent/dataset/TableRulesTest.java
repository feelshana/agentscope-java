package io.agentscope.dataagent.dataset;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** spec181: where each hand-written rule is shown. */
class TableRulesTest {
    private static final Set<String> CHANNEL = Set.of("channel_m", "channel_m_metrics");
    private static final Map<String, Set<String>> TABLES =
            Map.of(
                    "channel_m", CHANNEL,
                    "channel_m_metrics", CHANNEL,
                    "scene", Set.of("scene"));
    private static final String RULES =
            """
            # 规则

            ## 双计
            - 双计人数不能相加。

            ## 分渠道、分场景
            - 问分渠道查 channel_m_metrics，问分场景查 scene。
            - 账期写 6 位年月。
              例如 202611。
            - 平台没有分地市的数据。
            - 问会员时查会员表。

            ## 单表
            - 适用于 channel_m。
            - 各项不能相加。
            """;

    @Test
    void choosingStaysAndUsageGoesWithTheTable() {
        TableRules rules = TableRules.split(TABLES, RULES);
        assertThat(rules.shared())
                .contains("双计人数不能相加", "查 channel_m_metrics", "平台没有分地市", "查会员表", "适用于 channel_m")
                .doesNotContain("6 位年月", "例如 202611", "各项不能相加");
        assertThat(rules.of("SCENE")).contains("6 位年月", "例如 202611").doesNotContain("各项不能相加");
        assertThat(rules.of("channel_m"))
                .contains("6 位年月", "各项不能相加")
                .isEqualTo(rules.of("channel_m_metrics"));
        assertThat(rules.of("other")).isEmpty();
    }

    @Test
    void noLineIsLost() {
        TableRules rules = TableRules.split(TABLES, RULES);
        String all = rules.shared() + rules.of("channel_m") + rules.of("scene");
        assertThat(RULES.lines().filter(l -> !l.isBlank())).allMatch(all::contains);
    }
}
