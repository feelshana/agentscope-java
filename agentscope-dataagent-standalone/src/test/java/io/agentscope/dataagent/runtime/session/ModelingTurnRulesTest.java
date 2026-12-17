package io.agentscope.dataagent.runtime.session;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ModelingTurnRulesTest {

    /**
     * 2026-12-11: a chat turn asked to change the "统计对象" rewrote scenario.subject instead of
     * audience. Chat and confirm turns name the field of each table-description item.
     */
    @Test
    void caliberChatAndConfirmTurnsMapTableDescriptionItemsToTheirFields() {
        for (String rules :
                new String[] {
                    ModelingTurnRules.CALIBER_KB_CHAT, ModelingTurnRules.CALIBER_KB_CONFIRM
                })
            assertThat(rules)
                    .contains(
                            "统计对象→audience",
                            "每个说法单独一项",
                            "这张表回答什么→subject（一句话，不写成统计对象）",
                            "默认指标→该指标的 default: true");
    }

    /**
     * 2026-12-14: a document said "问‘会员活跃’时同时展示在订会员数和在订会员数（当月APP活跃）", but
     * the drafting template had no routes, so the answer picked another measure.
     */
    @Test
    void caliberDraftingCopiesQuestionRoutesFromTheDocument() {
        assertThat(ModelingTurnRules.CALIBER)
                .contains("routes:", "measures: [指标英文名（上面 measures 的 name）]");
    }
}
