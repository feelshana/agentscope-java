package io.agentscope.dataagent.dataset;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A caliber list changed in chat shows each changed caliber in the turn's modeling result. */
class DraftCaliberItemsTest {

    private static final String LIST =
            """
            model: kpi_m
            name: kpi
            scenario:
              subject: 考核指标
              time: {column: monthid, grain: month, format: yyyymm}
              measures:
                - {column: index_value, name: kpi_amount, label: 指标值, default: true}
            calibers:
              - {name: 日均总Token数, where: {index_name: 日均总Token数（万）}}
              - {name: 智能体导流用户数, where: {index_name: 智能体导流用户数}, unit: 个}
              - {name: 推荐转化率, where: {index_name: 推荐转化率}, unit: '%'}
            """;

    @TempDir Path root;

    private Map<String, DraftItemService.Item> items(String before, String after) {
        return DraftItemService.caliberItems(
                        root, "calibers/kpi.yml", before, after, List.of("CHAT"))
                .stream()
                .collect(Collectors.toMap(DraftItemService.Item::title, i -> i));
    }

    @Test
    void changedCalibersShowBeforeAfterAndTheGeneratedCubeValue() {
        String after =
                LIST.replace(
                                "where: {index_name: 日均总Token数（万）}}",
                                "where: {index_name: 日均总Token数（万）}, unit: 万, note:"
                                        + " 考核目标：40亿；考核方式：Q4月均与目标比较}")
                        .replace(
                                "  - {name: 推荐转化率, where: {index_name: 推荐转化率}, unit: '%'}\n",
                                "  - {name: 白银会员, where: {index_name: 白银会员数}, unit: 人}\n");
        var items = items(LIST, after);

        var token = items.get("日均总Token数");
        assertThat(token.category()).isEqualTo("CALIBER");
        assertThat(token.kind()).isEqualTo("MODIFIED");
        assertThat(token.fields())
                .contains(new DraftItemService.Field("单位", null, "万"))
                .anyMatch(f -> f.name().equals("说明") && f.after().contains("考核目标：40亿"))
                .noneMatch(f -> f.name().equals("条件"));
        assertThat(token.text()).contains("Cube 口径取值「日均总Token数（单位：万）」", "重新核查");

        assertThat(items.get("白银会员").kind()).isEqualTo("ADDED");
        assertThat(items.get("推荐转化率").kind()).isEqualTo("REMOVED");
        assertThat(items).doesNotContainKey("智能体导流用户数");
        assertThat(items.values()).allMatch(i -> !i.editable() && !i.deletable());
    }

    @Test
    void aRenameKeepsOneItemAndNamesRulesStillUsingTheOldName() throws Exception {
        Path rules = root.resolve("knowledge/rules");
        Files.createDirectories(rules);
        Files.writeString(
                rules.resolve("general.md"),
                "## Canonical tables\n\n- 问科创成效时列出口径「推荐转化率」\n",
                StandardCharsets.UTF_8);
        var items = items(LIST, LIST.replace("name: 推荐转化率,", "name: 推荐转化率（双计）,"));

        assertThat(items).hasSize(1);
        var renamed = items.get("推荐转化率（双计）");
        assertThat(renamed.kind()).isEqualTo("MODIFIED");
        assertThat(renamed.fields().get(0))
                .isEqualTo(new DraftItemService.Field("口径名", "推荐转化率", "推荐转化率（双计）"));
        assertThat(renamed.text()).contains("仍提到「推荐转化率」的规则：rules/general.md");
    }

    @Test
    void tableLevelChangesAreOneItem() {
        var items =
                items(
                        LIST,
                        LIST.replace(
                                "label: 指标值, default: true}",
                                "label: 指标值, default: true, unit: 个}"));
        // Calibers without their own unit now show the measure unit as well.
        assertThat(items.get("表说明").fields())
                .anyMatch(f -> f.name().equals("指标") && f.after().contains("单位 个"));
        assertThat(items.get("日均总Token数").fields())
                .contains(new DraftItemService.Field("单位", null, "个"));
    }
}
