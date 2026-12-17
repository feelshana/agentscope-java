package io.agentscope.dataagent.dataset;

import static org.assertj.core.api.Assertions.assertThat;

import io.agentscope.dataagent.dataset.NameCatalog.Pin;
import io.agentscope.dataagent.dataset.QuestionWords.Basis;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** spec165: every word of a question needs a basis. */
class QuestionWordsTest {

    private final QuestionWords words =
            new QuestionWords(
                    Set.of("视频（大屏）", "视频（小屏）", "端内渠道", "足球", "足球通会员", "三方支付", "三方直充", "APP"),
                    Map.of(
                            "自主付费", List.of(new Pin("channel", "端内渠道")),
                            "会员", List.of(),
                            "用户", List.of()));

    private List<String> values(String question) {
        return words.read(question).conditions().stream().map(Pin::value).toList();
    }

    @Test
    void readsConfirmedWordingsNamesAndBracketedParts() {
        QuestionWords.Reading r = words.read("大屏自主付费用户有多少？");
        assertThat(r.complete()).isTrue();
        assertThat(r.conditions())
                .containsExactly(new Pin(null, "视频（大屏）"), new Pin("channel", "端内渠道"));
        assertThat(r.words())
                .extracting(QuestionWords.Word::basis)
                .containsExactly(Basis.PART, Basis.CONFIRMED, Basis.CONFIRMED);
    }

    @Test
    void theLongestNameWins() {
        assertThat(values("足球通会员有多少")).containsExactly("足球通会员");
        assertThat(values("足球会员有多少")).containsExactly("足球");
    }

    @Test
    void theStartOfASingleNameCountsButNotOfSeveral() {
        assertThat(values("端内会员")).containsExactly("端内渠道");
        assertThat(words.read("三方会员").unexplained()).containsExactly("三方");
    }

    @Test
    void aWordWithoutBasisIsReported() {
        QuestionWords.Reading r = words.read("大屏自费用户有多少");
        assertThat(r.complete()).isFalse();
        assertThat(r.unexplained()).containsExactly("自费");
    }

    @Test
    void caseWidthAndSpacesDoNotMatter() {
        assertThat(values("ａｐｐ 会员")).containsExactly("APP");
        assertThat(values("视频(大屏)会员")).containsExactly("视频（大屏）");
    }
}
