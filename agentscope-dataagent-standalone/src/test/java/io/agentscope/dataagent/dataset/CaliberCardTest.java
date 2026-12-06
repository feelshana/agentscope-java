package io.agentscope.dataagent.dataset;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** spec158 C: the caliber card of a query names what was read, from the published list. */
class CaliberCardTest {

    @TempDir Path published;

    private void publish() throws Exception {
        Files.createDirectories(published.resolve("models/kpi_m"));
        Files.writeString(
                published.resolve("models/kpi_m/metadata.yml"),
                "name: kpi_m\n"
                        + "columns:\n"
                        + "  - {name: monthid, type: VARCHAR}\n"
                        + "  - {name: index_name, type: VARCHAR}\n"
                        + "  - {name: prov, type: VARCHAR}\n"
                        + "  - {name: index_value, type: DOUBLE}\n",
                StandardCharsets.UTF_8);
        Files.createDirectories(published.resolve("calibers"));
        Files.writeString(
                published.resolve("calibers/kpi.yml"),
                """
                model: kpi_m
                name: kpi
                scenario:
                  subject: 考核指标
                  time: {column: monthid, grain: month, format: yyyymm}
                  measures:
                    - {column: index_value, name: kpi_amount, label: 指标值, default: true}
                  scope:
                    - {column: prov, name: province, label: 省份, total: 全国, default: 全国}
                calibers:
                  - name: 日均总Token数
                    where: {index_name: 日均总Token数（万）}
                    unit: 万
                    note: 考核目标：40亿；考核方式：Q4月均与目标比较
                    source: {document: 考核指标口径.md}
                  - {name: 智能体导流用户数, where: {index_name: 智能体导流用户数}, unit: 个}
                """,
                StandardCharsets.UTF_8);
        CaliberCompiler.sync(published);
    }

    @Test
    void namesTheFilteredCaliberWithItsConditionUnitNoteSourcePeriodAndScope() throws Exception {
        publish();
        Map<String, Object> card =
                CaliberQueryGate.card(
                        published,
                        Map.of(
                                "cube", "kpi_metrics",
                                "measures", List.of("kpi_amount"),
                                "filters",
                                        List.of(
                                                "caliber:in:日均总Token数",
                                                "period:gte:202607",
                                                "period:lte:202610",
                                                "province:eq:全国")),
                        "{\"columns\":[\"kpi_amount\"],\"rows\":[[284089.04]]}");

        assertThat(card).containsEntry("subject", "考核指标").containsEntry("list", "calibers/kpi.yml");
        assertThat(card.get("measures")).isEqualTo(List.of("指标值"));
        assertThat(card.get("period")).isEqualTo("≥ 202607，≤ 202610");
        assertThat(card.get("scopes")).isEqualTo(List.of(Map.of("label", "省份", "value", "全国")));
        @SuppressWarnings("unchecked")
        var calibers = (List<Map<String, Object>>) card.get("calibers");
        assertThat(calibers).hasSize(1);
        assertThat(calibers.get(0))
                .containsEntry("name", "日均总Token数")
                .containsEntry("condition", "index_name=日均总Token数（万）")
                .containsEntry("unit", "万")
                .containsEntry("note", "考核目标：40亿；考核方式：Q4月均与目标比较")
                .containsEntry("document", "考核指标口径.md");
    }

    @Test
    void aGroupedQueryListsTheCalibersOfItsRows() throws Exception {
        publish();
        Map<String, Object> card =
                CaliberQueryGate.card(
                        published,
                        Map.of(
                                "cube", "kpi_metrics",
                                "measures", List.of("kpi_amount"),
                                "dimensions", List.of("caliber", "period"),
                                "filters", List.of("period:eq:202610", "province:eq:全国")),
                        "{\"columns\":[\"caliber\",\"period\",\"kpi_amount\"],"
                            + "\"rows\":[[\"日均总Token数\",\"202610\",1],[\"智能体导流用户数\",\"202610\",2]]}");
        @SuppressWarnings("unchecked")
        var calibers = (List<Map<String, Object>>) card.get("calibers");
        assertThat(calibers)
                .extracting(c -> c.get("name"))
                .containsExactly("日均总Token数", "智能体导流用户数");
        assertThat(card.get("period")).isEqualTo("202610，分组列出");
    }

    @Test
    void otherCubesHaveNoCard() throws Exception {
        publish();
        assertThat(CaliberQueryGate.card(published, Map.of("cube", "orders"), "{}")).isNull();
        assertThat(CaliberQueryGate.card(published, Map.of("cube", "../x"), "{}")).isNull();
    }
}
