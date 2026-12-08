package io.agentscope.dataagent.dataset;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;
import org.junit.jupiter.api.Test;

/** spec149 P7-3: a document draft copies its documents and uses every column they name. */
class CaliberDocumentCheckTest {

    private static final String DOC =
            """
            适用模型：`vip_m`
            | 列名 | 指标名 | 用户常见说法 |
            | `cnt_zd` | 主动订购数 | 会员数 |
            全国、全渠道的范围对应 `province_name='全国'`、`channel_type='全部'`。
            业务：咪咕视频。统计对象：会员。
            """;

    private static final Set<String> COLUMNS =
            Set.of("cnt_zd", "province_name", "channel_type", "vip_type_6", "period_id");

    private static CaliberList list(String measure, String scope) {
        return CaliberList.parse(
                        "calibers/vip.yml",
                        """
                        model: vip_m
                        name: vip
                        scenario:
                          subject: 会员
                          business: 咪咕视频
                          audience: 会员
                          time: {column: period_id, grain: month, format: yyyymm}
                          measures:
                            - %s
                          scope:
                        %s
                        calibers:
                          - {name: 足球通, where: {vip_type_6: 足球通会员}}
                        """
                                .formatted(measure, scope))
                .list();
    }

    @Test
    void aDraftThatCopiesTheDocumentPasses() {
        var copied =
                list(
                        "{column: cnt_zd, name: members, label: 主动订购数, synonyms: [会员数]}",
                        "    - {column: province_name, name: province, total: 全国, default: 全国}\n"
                                + "    - {column: channel_type, name: channel, total: 全部, default:"
                                + " 全部}");
        assertThat(CaliberDocumentCheck.problems(copied, DOC, COLUMNS)).isEmpty();
    }

    /** A caliber copied from the document keeps its name; a stale one is caught. */
    @Test
    void documentCalibersMustBeNamedInTheDocument() {
        String yaml =
                """
                model: vip_m
                name: vip
                scenario:
                  subject: 会员
                  measures:
                    - {column: cnt_zd, name: members, label: 主动订购数}
                  scope:
                    - {column: province_name, name: province, total: 全国, default: 全国}
                    - {column: channel_type, name: channel, total: 全部, default: 全部}
                calibers:
                  - {name: %s, where: {vip_type_6: 足球通会员}, source: {document: 会员.md}}
                """;
        String doc = DOC + "| 足球通 | 足球通会员 |\n";
        var stale = CaliberList.parse("calibers/vip.yml", yaml.formatted("篮球通")).list();
        assertThat(CaliberDocumentCheck.problems(stale, doc, COLUMNS))
                .anyMatch(p -> p.contains("口径名「篮球通」"));
        var copied = CaliberList.parse("calibers/vip.yml", yaml.formatted("足球通")).list();
        assertThat(CaliberDocumentCheck.problems(copied, doc, COLUMNS)).isEmpty();
        assertThat(CaliberDocumentCheck.named("足球通-省内", doc)).isTrue();
        // A sentence that merely mentions the name is not the caliber table.
        assertThat(CaliberDocumentCheck.named("足球通", "足球通的会员数")).isFalse();
    }

    @Test
    void inventedWordsAndDroppedColumnsAreReported() {
        var invented =
                list(
                        "{column: cnt_zd, name: members, label: 总订单数, unit: 笔, synonyms: [用户规模]}",
                        "    - {column: province_name, name: province, total: 全国, default: 全国}");
        assertThat(CaliberDocumentCheck.problems(invented, DOC, COLUMNS))
                .anyMatch(
                        p ->
                                p.contains("label「总订单数」")
                                        && p.contains("unit「笔」")
                                        && p.contains("说法「用户规模」"))
                .anyMatch(
                        p ->
                                p.contains("channel_type")
                                        && p.contains("没有出现在口径条件、scope 或 fixed_scope 中"));
        // A label equal to the column is how an undefined metric is written, so it passes.
        var undefined =
                list(
                        "{column: cnt_zd, name: members, label: cnt_zd}",
                        "    - {column: province_name, name: province, total: 全国, default: 全国}\n"
                                + "    - {column: channel_type, name: channel, total: 全部, default:"
                                + " 全部}");
        assertThat(CaliberDocumentCheck.problems(undefined, DOC, COLUMNS)).isEmpty();
    }

    private static final String KPI_DOC =
            """
            适用模型：`kpi_m`
            | 口径名 | 主体 | 考核项 | 角色 | 对应主指标 | 取数条件 | 按账期分段条件 | 指标列 | 存储形态 | 展示单位 | 换算系数 | 考核方式 | 考核区间 | 目标 | 方向 |
            | 游戏付费活跃 | 咪咕互娱 | 付费活跃规模 | 主指标 | | `index_name`=游戏付费活跃 | 202601–202607：`product_type`=咪咕快游；202608–202612：`product_type`=咪咕游戏 | `index_d` | 每期独立值 | 万户 | 0.0001 | 区间平均 | 202610–202612 | 1590 | 不低于 |
            """;

    private static final Set<String> KPI_COLUMNS =
            Set.of("monthid", "index_name", "product_type", "index_d");

    private static CaliberList kpi(String assess) {
        return CaliberList.parse(
                        "calibers/kpi.yml",
                        """
                        model: kpi_m
                        name: kpi
                        scenario:
                          subject: 考核
                          time: {column: monthid, grain: month, format: yyyymm}
                          measures:
                            - {column: index_d, name: index_value, label: index_d}
                        calibers:
                          - name: 游戏付费活跃
                            where: {index_name: 游戏付费活跃}
                            where_by_period:
                              - {from: '202601', to: '202607', where: {product_type: 咪咕快游}}
                              - {from: '202608', to: '202612', where: {product_type: 咪咕游戏}}
                            value: {measure: index_d, stored: monthly, unit: 万户, scale: 0.0001}
                            assess: %s
                        """
                                .formatted(assess))
                .list();
    }

    @Test
    void assessmentCellsAreCopiedFromTheDocument() {
        var copied =
                kpi(
                        "{owner: 咪咕互娱, item: 付费活跃规模, role: main, method: avg, window: {from:"
                                + " '202610', to: '202612'}, target: 1590.0, op: '>='}");
        // Segment columns count as used condition columns; enum words are not text-checked.
        assertThat(CaliberDocumentCheck.problems(copied, KPI_DOC, KPI_COLUMNS)).isEmpty();
        var invented =
                kpi(
                        "{owner: 咪咕游戏公司, item: 付费活跃规模, role: main, method: avg, window: {from:"
                                + " '202609', to: '202612'}, target: 1600, op: '>='}");
        assertThat(CaliberDocumentCheck.problems(invented, KPI_DOC, KPI_COLUMNS))
                .singleElement()
                .satisfies(
                        p ->
                                assertThat(p)
                                        .contains(
                                                "考核主体「咪咕游戏公司」",
                                                "目标「1600」",
                                                "考核区间「202609」",
                                                "逐格照抄文档考核表"));
    }
}
