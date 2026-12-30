package io.agentscope.dataagent.web.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.yaml.snakeyaml.Yaml;

/** MobileWork refuses a package whose header is not valid YAML or breaks its limits. */
class McpSkillControllerTest {
    private static final String NAME =
            McpSkillController.name("5a0e2712-6af2-4a05-99dd-88590de2430d");

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                "会员、播放与考核。",
                "口径: 日活 # 月活\n---\nname: other\n\"引号\" 'x' {{name}} [a] & *b",
            })
    void anyTopicTextKeepsTheHeaderValid(String description) {
        Map<String, Object> header =
                header(McpSkillController.document(NAME, "总部: 分析\n#1", description));
        assertThat(header).containsOnlyKeys("name", "description");
        assertThat(header.get("name")).isEqualTo("askdata-5a0e");
        assertThat((String) header.get("description"))
                .startsWith("总部： 分析 ＃1问数。")
                .doesNotContain("{{");
    }

    @Test
    void theLongestTopicStaysWithinTheLimitsOfMobileWork() {
        String document = McpSkillController.document(NAME, "主".repeat(100), "说明".repeat(500));
        assertThat((String) header(document).get("description")).hasSizeLessThanOrEqualTo(1024);
        assertThat(NAME).matches("[a-z0-9]+(-[a-z0-9]+)*").hasSizeLessThanOrEqualTo(64);
        assertThat(McpSkillController.document(NAME, "主题", null)).doesNotContain("范围：", "{{");
        assertThat(McpSkillController.document(NAME, "主题", "会员。")).contains("范围：会员。凡是");
    }

    private static Map<String, Object> header(String document) {
        assertThat(document).startsWith("---\n");
        return new Yaml().load(document.substring(4, document.indexOf("\n---\n", 4)));
    }
}
