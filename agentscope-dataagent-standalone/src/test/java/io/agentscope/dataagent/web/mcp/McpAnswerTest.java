package io.agentscope.dataagent.web.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class McpAnswerTest {
    private static final String LINK = "https://data.example.com/chat?groups=g&session=s";

    private static String table(int rows) {
        return "| 指标 | 完成率 |\n|---|---|\n"
                + IntStream.range(0, rows)
                        .mapToObj(i -> "| 咪咕视频第" + i + "项考核指标 | " + i + "% |")
                        .collect(Collectors.joining("\n"));
    }

    @Test
    void shortAnswersPassWholeWithTheirSizeAndConversation() {
        String text = McpAnswer.format("**结论**\n\n" + table(3), "s", LINK, null);
        assertThat(text).startsWith("**结论**\n\n" + table(3));
        assertThat(text).contains("1 张表格、3 行数据", "会话编号：s").doesNotContain(LINK, "没有被截断");
    }

    @Test
    void chartsKeepTheirTitlesAndPointToThePlatform() {
        String text = McpAnswer.format("趋势如下。\n\n![会员$1](chart://c-1)", "s", LINK, null);
        assertThat(text)
                .contains("（图表「会员$1」请在智能分析中查看）", "](" + LINK + ")")
                .doesNotContain("chart://");
    }

    @Test
    void longAnswersKeepWholeTablesAndNameWhatIsLeftOut() {
        String answer =
                "结论：达标 5 项。\n\n### 已达标（5 项）\n\n"
                        + table(5)
                        + "\n\n### 暂达标（80 项）\n\n暂达标明细：\n\n"
                        + table(80)
                        + "\n\n### 说明\n\n数据截至 12 月 28 日。";
        String text = McpAnswer.format(answer, "s", LINK, "（提醒）");
        String shown = text.substring(0, text.indexOf("\n\n---\n（以下"));
        assertThat(shown)
                .startsWith("结论：达标 5 项。\n\n### 已达标（5 项）\n\n" + table(5))
                .contains("暂达标明细： 80 行、其余说明。", "](" + LINK + ")")
                .doesNotContain("### 暂达标", "### 说明")
                .endsWith("（提醒）");
        assertThat(text).contains("1 张表格、5 行数据", "没有被截断");
    }

    @Test
    void oneHugeTableAndAnUnknownAddressStillTellTheUserWhereToLook() {
        String text = McpAnswer.format("### 全部\n\n" + table(200), "s", "", null);
        assertThat(text).startsWith("下面这些没有放在这里：全部 200 行。请到智能分析的历史会话里查看。");
        assertThat(McpAnswer.format(null, "s", "", null)).startsWith("平台没有返回答案");
    }
}
