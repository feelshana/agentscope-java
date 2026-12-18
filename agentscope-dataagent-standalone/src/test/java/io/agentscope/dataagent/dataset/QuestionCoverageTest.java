package io.agentscope.dataagent.dataset;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** spec170: what the query leaves of the user's words, by text only. */
class QuestionCoverageTest {

    private static QuestionCoverage.Gaps gaps(
            String question, List<String> written, List<String> quoted, boolean dated) {
        return QuestionCoverage.of(question, written, quoted, dated, Set.of("自主付费"), List.of());
    }

    @Test
    void wordsOfAskingNeedNoAccount() {
        assertThat(gaps("黄金会员有多少人？", List.of("黄金会员"), List.of(), false).none()).isTrue();
        assertThat(gaps("请问会员一共是多少", List.of("会员"), List.of(), false).none()).isTrue();
    }

    @Test
    void aWordOfItsOwnIsLeft() {
        assertThat(gaps("台球会员有多少", List.of("会员"), List.of(), false).words()).containsExactly("台球");
        // Two single fillers are not a filler: 个人 is a word.
        assertThat(gaps("个人会员有多少", List.of("会员"), List.of(), false).words()).containsExactly("个人");
        assertThat(gaps("会员有多少，活跃有多少", List.of("会员"), List.of(), false).words())
                .containsExactly("活跃");
    }

    @Test
    void aStretchRunningIntoANameIsThatName() {
        assertThat(gaps("大屏自主付费用户有多少", List.of("大屏", "付费用户"), List.of(), false).words())
                .containsExactly("自主付费");
    }

    @Test
    void theModelsOwnTextsAccountForWhatTheyQuote() {
        assertThat(gaps("大屏会员达到峰值又下降的原因", List.of("大屏", "会员"), List.of("峰值后下降的原因"), false).none())
                .isTrue();
        assertThat(gaps("台球会员有多少", List.of("会员"), List.of("台球只是语气"), false).none()).isTrue();
    }

    @Test
    void aDateNeedsThePeriod() {
        var undated = gaps("12月5日黄金会员有多少", List.of("黄金会员"), List.of(), false);
        assertThat(undated.dates()).containsExactly("12月5日");
        assertThat(undated.words()).isEmpty();
        assertThat(gaps("12月5日黄金会员有多少", List.of("黄金会员"), List.of(), true).none()).isTrue();
        // Words of time naming no date go with the default period.
        assertThat(gaps("最近黄金会员有多少", List.of("黄金会员"), List.of(), false).none()).isTrue();
    }

    @Test
    void aMentionInsideATablesWordKeepsItWhole() {
        assertThat(
                        QuestionCoverage.of(
                                        "高质量直播播放用户",
                                        List.of("高质量播放用户", "直播"),
                                        List.of(),
                                        false,
                                        Set.of(),
                                        List.of("直播"))
                                .none())
                .isTrue();
    }
}
