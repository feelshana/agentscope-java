package io.agentscope.dataagent.dataset;

import static org.assertj.core.api.Assertions.assertThat;

import io.agentscope.dataagent.dataset.MdlTypes.MdlIssue;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** spec163 A3: value dictionary, query completion, probe classification and publish checks. */
class DimensionDictionaryTest {
    private static final String PAY_LIST =
            """
            model: vip_d
            name: vip
            scenario:
              subject: 会员
              measures:
                - {column: cnt, name: members}
              scope:
                - {column: pay1, name: pay1_dim, total: 全部, default: 全部}
                - {column: pay2, name: pay2_dim, total: 全部, default: 全部}
                - {column: pay3, name: pay3_dim, total: 全部, default: 全部}
                - {column: channel, name: channel_dim, total: 全部, default: 全部}
            calibers:
              - name: 会员
                where: {vip: 全部}
            """;

    /** The sampled member table's shape: a total at each level, 赠送 on two levels, same-name children. */
    private static final String PAY_DICT =
            """
            columns:
              pay2: {parent: pay1}
              pay3: {parent: pay2}
            chains:
              - columns: [pay1, pay2, pay3]
                day: '20261211'
                rows:
                  - [全部, 全部, 全部]
                  - [话费支付, 全部, 全部]
                  - [话费支付, 话费直充, 全部]
                  - [话费支付, 话费直充, 权益平台直充]
                  - [话费支付, 话费直充, 公网MDN直充]
                  - [三方支付, 全部, 全部]
                  - [三方支付, 赠送, 全部]
                  - [赠送, 全部, 全部]
                  - [话费, 全部, 全部]
                  - [话费, 话费, 全部]
                  - [话费, 话费, 话费]
            """;

    @Test
    void chainsRoundTripAndComeFromUpperColumns() {
        DimensionDictionary dict = DimensionDictionary.parse(PAY_DICT).dictionary();
        assertThat(dict.chains()).hasSize(1);
        assertThat(dict.chainOf("PAY3").columns()).containsExactly("pay1", "pay2", "pay3");
        assertThat(dict.chainOf("channel")).isNull();
        assertThat(DimensionDictionary.parse(dict.toYaml()).dictionary()).isEqualTo(dict);
        assertThat(DimensionDictionary.parse("chains: [{columns: [a], rows: []}]").errors())
                .anyMatch(e -> e.contains("至少两列"));

        var setting =
                (java.util.function.BiFunction<
                                String, String, DimensionDictionaryService.ColumnSetting>)
                        (column, parent) ->
                                new DimensionDictionaryService.ColumnSetting(
                                        column,
                                        DimensionDictionaryService.ROLE_SCOPE,
                                        null,
                                        List.of(),
                                        "全部",
                                        "全部",
                                        parent,
                                        null,
                                        List.of());
        assertThat(
                        DimensionDictionaryService.chainColumns(
                                List.of(
                                        setting.apply("pay3", "pay2"),
                                        setting.apply("pay1", null),
                                        setting.apply("pay2", "pay1"),
                                        setting.apply("channel", null))))
                .containsExactly(List.of("pay1", "pay2", "pay3"));
    }

    @Test
    void hierarchyCombinationsAreReadUnderTheFirstCaliberAndOtherDefaults() {
        CaliberList list =
                CaliberList.parse(
                                "calibers/vip.yml",
                                PAY_LIST.replace(
                                        "    where: {vip: 全部}",
                                        "    where: {vip: 全部, vip2: 不限}\n"
                                                + "  - name: 大屏\n"
                                                + "    where: {vip: 大屏}"))
                        .list();
        // Other scope dimensions take their default; the hierarchy's own columns stay open.
        assertThat(CaliberService.defaultConditions(list, List.of("pay1", "pay2", "pay3")))
                .isEqualTo(Map.of("channel", List.of("全部"), "vip", List.of("全部")));
    }

    @Test
    void chainShapeMarksCrossLevelSameNameAndSeveralUppers() {
        DimensionDictionary dict = DimensionDictionary.parse(PAY_DICT).dictionary();
        var shape =
                DimensionDictionaryService.shape(dict.chains().get(0), List.of("全部", "全部", "全部"));
        // 话费 → 话费 → 话费 is a same-name chain, not a value on two levels.
        assertThat(shape.crossLevel()).containsExactly("赠送");
        assertThat(shape.sameNameOnly()).containsExactly("话费");
        assertThat(shape.multiParent()).isEmpty();
    }

    @Test
    void completionPinsUpperValuesFromTheChainAndSetsLowerLevelsToTotal() {
        CaliberList list = CaliberList.parse("calibers/vip.yml", PAY_LIST).list();
        DimensionDictionary dict = DimensionDictionary.parse(PAY_DICT).dictionary();
        // A level-3 value pins level 2 and level 1 to concrete values; nothing is grouped.
        Map<String, Object> leaf =
                CaliberQueryGate.completeScope(
                        list,
                        dict,
                        args(List.of("caliber:eq:会员", "pay3_dim:eq:权益平台直充"), List.of()));
        assertThat(CaliberList.texts(leaf.get("filters")))
                .contains("pay2_dim:eq:话费直充", "pay1_dim:eq:话费支付", "channel_dim:eq:全部");
        assertThat(CaliberList.texts(leaf.get("dimensions"))).isEmpty();
        // A level-1 value: lower levels take the summary value.
        Map<String, Object> top =
                CaliberQueryGate.completeScope(
                        list, dict, args(List.of("caliber:eq:会员", "pay1_dim:eq:话费支付"), List.of()));
        assertThat(CaliberList.texts(top.get("filters")))
                .contains("pay2_dim:eq:全部", "pay3_dim:eq:全部");
        // Drilling: level 1 fixed, grouped by level 2 → level 3 is the summary value.
        Map<String, Object> drill =
                CaliberQueryGate.completeScope(
                        list,
                        dict,
                        args(List.of("caliber:eq:会员", "pay1_dim:eq:话费支付"), List.of("pay2_dim")));
        assertThat(CaliberList.texts(drill.get("filters")))
                .contains("pay2_dim:not_in:全部", "pay3_dim:eq:全部")
                .doesNotContain("pay1_dim:not_in:全部");
        // A value missing from the combinations falls back to reading the upper levels grouped.
        Map<String, Object> unknown =
                CaliberQueryGate.completeScope(
                        list, dict, args(List.of("caliber:eq:会员", "pay3_dim:eq:新方式"), List.of()));
        assertThat(CaliberList.texts(unknown.get("filters")))
                .contains("pay2_dim:not_in:全部", "pay1_dim:not_in:全部");
        assertThat(CaliberList.texts(unknown.get("dimensions")))
                .containsExactly("pay2_dim", "pay1_dim");
    }

    @Test
    void aValueOnSeveralLevelsIsReadAtTheHighestUnlessItsUpperIsNamed() {
        CaliberList list = CaliberList.parse("calibers/vip.yml", PAY_LIST).list();
        DimensionDictionary dict = DimensionDictionary.parse(PAY_DICT).dictionary();
        Map<String, Object> moved =
                CaliberQueryGate.relocate(
                        list, dict, args(List.of("caliber:eq:会员", "pay2_dim:eq:赠送"), List.of()));
        assertThat(CaliberList.texts(moved.get("filters")))
                .contains("pay1_dim:eq:赠送")
                .doesNotContain("pay2_dim:eq:赠送");
        Map<String, Object> completed = CaliberQueryGate.completeScope(list, dict, moved);
        assertThat(CaliberList.texts(completed.get("filters")))
                .contains("pay2_dim:eq:全部", "pay3_dim:eq:全部");
        // 三方支付 → 赠送 stays on level 2.
        Map<String, Object> named =
                args(List.of("caliber:eq:会员", "pay1_dim:eq:三方支付", "pay2_dim:eq:赠送"), List.of());
        assertThat(CaliberQueryGate.relocate(list, dict, named)).isSameAs(named);
    }

    @TempDir Path root;

    private static final String LIST =
            """
            model: active_d
            name: active
            scenario:
              subject: 活跃用户
              time: {column: period_id, grain: day, format: yyyymmdd}
              measures:
                - {column: dau, name: dau_users, label: 活跃用户数, default: true}
              scope:
                - {column: user_type, name: user_type_dim, label: 用户类型, total: 总体, default: 总体, values: [总体, 手机用户]}
                - {column: channel_level1, name: channel_one, label: 渠道一级, total: 全部, default: 全部}
                - {column: channel_level2, name: channel_two, label: 渠道二级, total: 全部, default: 全部}
                - {column: province_name, name: province, label: 省份, total: 全国, default: 全国}
            calibers:
              - name: 咪咕视频APP
                where: {product: 咪咕视频APP}
                synonyms: [视频APP]
            """;

    private static final String DICT =
            """
            columns:
              channel_level1:
                words: [一级渠道]
                values:
                  省专渠道: {aliases: [省专]}
                  公域渠道: {}
              channel_level2:
                parent: channel_level1
                words: [渠道, 二级渠道]
                values:
                  省侧渠道: {aliases: [省测], parent: 省专渠道}
                  掌厅: {parent: 省专渠道}
                  抖音: {parent: 公域渠道, hidden: true}
            """;

    @Test
    void dictionaryRejectsDuplicateAliasesAndWordings() {
        DimensionDictionary.Parsed ok = DimensionDictionary.parse(DICT);
        assertThat(ok.errors()).isEmpty();
        assertThat(ok.dictionary().valueOfAlias("channel_level2", "省测")).isEqualTo("省侧渠道");
        assertThat(DimensionDictionary.parse(ok.dictionary().toYaml()).dictionary())
                .isEqualTo(ok.dictionary());

        String clash =
                """
                columns:
                  a:
                    words: [渠道]
                    values:
                      x: {aliases: [甲]}
                      y: {aliases: [甲, x]}
                  b:
                    words: [渠道]
                """;
        assertThat(DimensionDictionary.parse(clash).errors())
                .anyMatch(e -> e.contains("别名「甲」同时登记"))
                .anyMatch(e -> e.contains("别名「x」是列 a 的另一个取值"))
                .anyMatch(e -> e.contains("说法「渠道」同时指列 a 和 b"));
        assertThat(DimensionDictionary.parse("columns: {a: {probe: maybe}}").errors())
                .anyMatch(e -> e.contains("probe 只能写"));
    }

    @Test
    void cubeDescriptionListsValuesWithAliasesUppersAndWordings() throws Exception {
        published();
        String cube = Files.readString(root.resolve("cubes/active_metrics/metadata.yml"));
        assertThat(cube)
                .contains("省侧渠道（也叫省测；属于省专渠道）")
                .contains("用户说“渠道”“二级渠道”时指本维度")
                .contains("上级维度是渠道一级")
                .contains("别名不能直接写进 filters")
                .doesNotContain("抖音");
    }

    @Test
    void anAliasInFiltersIsReadAsItsValueWithANote() throws Exception {
        published();
        var prepared =
                CaliberQueryGate.prepare(
                        root,
                        args(List.of("caliber:eq:咪咕视频APP", "channel_two:eq:省测"), List.of()),
                        null,
                        (effective, gap) -> {});
        assertThat(prepared.refusal()).isNull();
        assertThat(CaliberList.texts(prepared.args().get("filters")))
                .contains("channel_two:eq:省侧渠道")
                .doesNotContain("channel_two:eq:省测");
        assertThat(prepared.notes())
                .singleElement()
                .satisfies(n -> assertThat(n).contains("「省测」").contains("「省侧渠道」"));
    }

    @Test
    void sampledValuesArePublishedListedAndChecked() {
        CaliberList list = CaliberList.parse("calibers/vip.yml", PAY_LIST).list();
        DimensionDictionary dict =
                DimensionDictionary.parse(PAY_DICT)
                        .dictionary()
                        .withSampled("channel", List.of("全部", "省专渠道", "运营类渠道"), "20261211");
        // Sampled values survive the file and other settings are kept.
        DimensionDictionary read = DimensionDictionary.parse(dict.toYaml()).dictionary();
        assertThat(read.sampled("channel")).containsExactly("全部", "省专渠道", "运营类渠道");
        assertThat(read.column("channel").sampledOn()).isEqualTo("20261211");
        assertThat(read.chains()).hasSize(1);
        CaliberList.Scope channel = list.scenario().scope().get(3);
        assertThat(CaliberCompiler.scopeValues(channel, read)).contains("省专渠道", "运营类渠道");
        // The query index lists them without the summary value.
        assertThat(CaliberCompiler.scopeValueLines(list, read))
                .contains("channel_dim")
                .contains("省专渠道、运营类渠道")
                .doesNotContain("：全部");
        // A value outside the sample is refused with the nearest values.
        Map<String, Object> wrong = args(List.of("caliber:eq:会员", "channel_dim:eq:省专"), List.of());
        assertThat(CaliberQueryGate.resolveAliases(list, read, wrong, new java.util.ArrayList<>()))
                .isSameAs(wrong);
        // The page's save keeps sampled values it does not carry.
        assertThat(
                        DimensionDictionaryService.withSampled(DimensionDictionary.EMPTY, read)
                                .sampled("channel"))
                .containsExactly("全部", "省专渠道", "运营类渠道");
    }

    @Test
    void aValueWrittenOnTheWrongLevelIsRefusedWithTheRightDimension() throws Exception {
        published();
        String refusal =
                CaliberQueryGate.check(
                        root,
                        args(List.of("caliber:eq:咪咕视频APP", "channel_two:eq:省专渠道"), List.of()));
        assertThat(refusal).contains("「省专渠道」是渠道一级的取值").contains("channel_one:eq:省专渠道");
        assertThat(
                        CaliberQueryGate.check(
                                root,
                                args(
                                        List.of("caliber:eq:咪咕视频APP", "channel_one:eq:省专渠道"),
                                        List.of())))
                .isNull();
        // A lower value written on the upper level points down; an unrelated value passes.
        assertThat(
                        CaliberQueryGate.check(
                                root,
                                args(
                                        List.of("caliber:eq:咪咕视频APP", "channel_one:eq:掌厅"),
                                        List.of())))
                .contains("「掌厅」是渠道二级的取值");
        assertThat(
                        CaliberQueryGate.check(
                                root,
                                args(
                                        List.of("caliber:eq:咪咕视频APP", "channel_two:eq:新渠道"),
                                        List.of())))
                .isNull();
    }

    @Test
    void anEmptyResultGroupedBySeveralScopesTellsTheModelToGroupOnlyWhatWasAsked()
            throws Exception {
        published();
        assertThat(
                        CaliberQueryGate.emptyScopeNote(
                                root,
                                args(
                                        List.of("caliber:eq:咪咕视频APP", "channel_two:eq:掌厅"),
                                        List.of("channel_one", "province", "user_type_dim"))))
                .contains("用户类型、省份")
                .doesNotContain("渠道一级");
        assertThat(
                        CaliberQueryGate.emptyScopeNote(
                                root,
                                args(
                                        List.of("caliber:eq:咪咕视频APP"),
                                        List.of("channel_two", "channel_one"))))
                .isNull();
    }

    @Test
    void unmentionedDimensionsTakeDefaultsAndGroupingLeavesOutTotals() throws Exception {
        published();
        Map<String, Object> grouped =
                prepared(args(List.of("caliber:eq:咪咕视频APP"), List.of("channel_one")));
        assertThat(CaliberList.texts(grouped.get("filters")))
                .contains(
                        "channel_one:not_in:全部",
                        "channel_two:eq:全部",
                        "user_type_dim:eq:总体",
                        "province:eq:全国");
        assertThat(CaliberList.texts(grouped.get("dimensions"))).containsExactly("channel_one");
    }

    @Test
    void groupingALowerDimensionGroupsItsUpperOne() throws Exception {
        published();
        Map<String, Object> grouped =
                prepared(args(List.of("caliber:eq:咪咕视频APP"), List.of("channel_two")));
        assertThat(CaliberList.texts(grouped.get("filters")))
                .contains("channel_two:not_in:全部", "channel_one:not_in:全部")
                .doesNotContain("channel_one:eq:全部");
        assertThat(CaliberList.texts(grouped.get("dimensions")))
                .containsExactly("channel_two", "channel_one");

        // Filtering the upper value keeps it and groups the lower values without totals.
        Map<String, Object> within =
                prepared(
                        args(
                                List.of("caliber:eq:咪咕视频APP", "channel_one:eq:省专渠道"),
                                List.of("channel_two")));
        assertThat(CaliberList.texts(within.get("filters")))
                .contains("channel_one:eq:省专渠道", "channel_two:not_in:全部")
                .doesNotContain("channel_one:not_in:全部");
        assertThat(CaliberList.texts(within.get("dimensions"))).containsExactly("channel_two");
    }

    @Test
    void aLowerValueAloneReadsItsUpperLevelFromTheData() throws Exception {
        published();
        Map<String, Object> one =
                prepared(args(List.of("caliber:eq:咪咕视频APP", "channel_two:eq:省侧渠道"), List.of()));
        // The upper value is read from the data: non-summary rows, grouped by the upper level.
        assertThat(CaliberList.texts(one.get("filters")))
                .contains("channel_one:not_in:全部")
                .doesNotContain("channel_one:eq:全部");
        assertThat(CaliberList.texts(one.get("dimensions"))).contains("channel_one");
        // Two lower values with different upper values pin the upper one to its non-summary rows.
        Map<String, Object> two =
                prepared(
                        args(
                                List.of("caliber:eq:咪咕视频APP", "channel_two:in:省侧渠道,抖音"),
                                List.of("channel_two")));
        assertThat(CaliberList.texts(two.get("filters"))).contains("channel_one:not_in:全部");
    }

    @Test
    void groupedResultsSayHowToGetATotalAndWhereToSplitNext() throws Exception {
        published();
        String upper =
                CaliberQueryGate.groupedScopeNote(
                        root,
                        prepared(args(List.of("caliber:eq:咪咕视频APP"), List.of("channel_one"))));
        assertThat(upper)
                .contains("按渠道一级分组", "不能相加", "另查一次不按这些维度分组")
                .contains("channel_one:eq:取值，dimensions 加 channel_two（渠道二级）");
        String lowest =
                CaliberQueryGate.groupedScopeNote(
                        root,
                        prepared(args(List.of("caliber:eq:咪咕视频APP"), List.of("channel_two"))));
        assertThat(lowest).contains("渠道二级", "渠道一级").doesNotContain("下一级拆");
        assertThat(
                        CaliberQueryGate.groupedScopeNote(
                                root, prepared(args(List.of("caliber:eq:咪咕视频APP"), List.of()))))
                .isNull();
    }

    @Test
    void completionClimbsEveryLevelForFiltersAndGrouping() {
        CaliberList list =
                CaliberList.parse(
                                "calibers/vip.yml",
                                """
                                model: vip_d
                                name: vip
                                scenario:
                                  subject: 会员
                                  measures:
                                    - {column: cnt, name: members}
                                  scope:
                                    - {column: pay1, name: pay1_dim, total: 全部, default: 全部}
                                    - {column: pay2, name: pay2_dim, total: 全部, default: 全部}
                                    - {column: pay3, name: pay3_dim, total: 全部, default: 全部}
                                calibers:
                                  - name: 会员
                                    where: {vip: 全部}
                                """)
                        .list();
        DimensionDictionary dict =
                DimensionDictionary.parse(
                                """
                                columns:
                                  pay2:
                                    parent: pay1
                                    values:
                                      话费直充: {parent: 话费支付}
                                  pay3:
                                    parent: pay2
                                    values:
                                      权益平台直充: {parent: 话费直充}
                                """)
                        .dictionary();
        Map<String, Object> filtered =
                CaliberQueryGate.completeScope(
                        list,
                        dict,
                        args(List.of("caliber:eq:会员", "pay3_dim:eq:权益平台直充"), List.of()));
        // Upper levels come from the data, not from parent settings: non-summary rows, grouped.
        assertThat(CaliberList.texts(filtered.get("filters")))
                .contains("pay3_dim:eq:权益平台直充", "pay2_dim:not_in:全部", "pay1_dim:not_in:全部")
                .doesNotContain("pay1_dim:eq:全部", "pay2_dim:eq:全部");
        assertThat(CaliberList.texts(filtered.get("dimensions")))
                .containsExactly("pay2_dim", "pay1_dim");
        // A value under two parents (赠送), with no parent value set: still two labelled rows.
        Map<String, Object> twoParents =
                CaliberQueryGate.completeScope(
                        list, dict, args(List.of("caliber:eq:会员", "pay2_dim:eq:赠送"), List.of()));
        assertThat(CaliberList.texts(twoParents.get("filters")))
                .contains("pay1_dim:not_in:全部", "pay3_dim:eq:全部");
        assertThat(CaliberList.texts(twoParents.get("dimensions"))).containsExactly("pay1_dim");
        // Asking for a level's summary keeps the defaults of the others.
        Map<String, Object> summary =
                CaliberQueryGate.completeScope(
                        list, dict, args(List.of("caliber:eq:会员", "pay2_dim:eq:全部"), List.of()));
        assertThat(CaliberList.texts(summary.get("filters")))
                .contains("pay1_dim:eq:全部", "pay3_dim:eq:全部");
        assertThat(CaliberList.texts(summary.get("dimensions"))).isEmpty();
        Map<String, Object> grouped =
                CaliberQueryGate.completeScope(
                        list, dict, args(List.of("caliber:eq:会员"), List.of("pay3_dim")));
        assertThat(CaliberList.texts(grouped.get("dimensions")))
                .containsExactly("pay3_dim", "pay2_dim", "pay1_dim");
        assertThat(CaliberList.texts(grouped.get("filters")))
                .contains("pay3_dim:not_in:全部", "pay2_dim:not_in:全部", "pay1_dim:not_in:全部")
                .doesNotContain("pay1_dim:eq:全部");
    }

    @Test
    void probeSkipsTimeDetailAndRegionColumnsUnlessAPersonSaysSo() {
        CaliberList list = CaliberList.parse("calibers/active.yml", LIST).list();
        assertThat(DimensionProbe.skipReason(list, "period_id", null)).isEqualTo("时间列");
        assertThat(DimensionProbe.skipReason(list, "province_name", null)).isEqualTo("地域维度");
        assertThat(DimensionProbe.skipReason(list, "program_id", null)).isEqualTo("明细维度");
        assertThat(DimensionProbe.skipReason(list, "channel_level2", null)).isNull();
        assertThat(DimensionProbe.skipReason(list, "scene_name", null)).isNull();
        DimensionDictionary on =
                DimensionDictionary.parse(
                                "columns: {province_name: {probe: on}, product: {probe: off}}")
                        .dictionary();
        assertThat(DimensionProbe.skipReason(list, "province_name", on)).isNull();
        assertThat(DimensionProbe.skipReason(list, "product", on)).isEqualTo("已设置不探查");
        assertThat(DimensionProbe.profiled(list, null))
                .containsExactly("user_type", "channel_level1", "channel_level2", "product");
    }

    @Test
    void writtenValuesMissingFromTheProfileBlockUnlessKept() {
        CaliberList list = CaliberList.parse("calibers/active.yml", LIST).list();
        DimensionDictionary dict = DimensionDictionary.parse(DICT).dictionary();
        Map<String, List<String>> profile =
                Map.of(
                        "channel_level1", List.of("全部", "省专渠道", "公域渠道"),
                        "channel_level2", List.of("全部", "省侧渠道", "其他发展渠道"),
                        "user_type", List.of("总体", "手机用户"),
                        "product", List.of("咪咕视频APP"));
        assertThat(DimensionProbe.missing(list, dict, profile))
                .extracting(DimensionProbe.Missing::value)
                .containsExactly("掌厅");
        assertThat(
                        DimensionProbe.unwritten(
                                list, dict, "channel_level2", profile.get("channel_level2")))
                .containsExactly("其他发展渠道");
        DimensionDictionary kept =
                DimensionDictionary.parse(
                                DICT.replace(
                                        "掌厅: {parent: 省专渠道}", "掌厅: {parent: 省专渠道, keep: true}"))
                        .dictionary();
        assertThat(DimensionProbe.missing(list, kept, profile)).isEmpty();
        // Region columns are not checked even when values are recorded.
        assertThat(DimensionProbe.missing(list, kept, Map.of("province_name", List.of("浙江"))))
                .isEmpty();
    }

    @Test
    void aListShippingAsPublishedCountsAsUnchanged(@TempDir Path other) throws Exception {
        write("calibers/active.yml", LIST);
        Path pub = other.resolve("published");
        Files.createDirectories(pub.resolve("calibers"));
        Files.writeString(pub.resolve("calibers/active.yml"), LIST, StandardCharsets.UTF_8);
        assertThat(
                        DimensionProbe.unchangedSincePublished(
                                root, pub, "calibers/active.yml", "dimensions/active.yml"))
                .isTrue();
        // New dimension settings, or a changed list, make it a change to check strictly.
        write("dimensions/active.yml", DICT);
        assertThat(
                        DimensionProbe.unchangedSincePublished(
                                root, pub, "calibers/active.yml", "dimensions/active.yml"))
                .isFalse();
        Files.createDirectories(pub.resolve("dimensions"));
        Files.writeString(pub.resolve("dimensions/active.yml"), DICT, StandardCharsets.UTF_8);
        write("calibers/active.yml", LIST.replace("视频APP]", "视频APP, APP]"));
        assertThat(
                        DimensionProbe.unchangedSincePublished(
                                root, pub, "calibers/active.yml", "dimensions/active.yml"))
                .isFalse();
        assertThat(
                        DimensionProbe.unchangedSincePublished(
                                root, null, "calibers/active.yml", "dimensions/active.yml"))
                .isFalse();
    }

    @Test
    void stagingRefusesDictionaryConflictsAndDropsOrphans() throws Exception {
        published();
        write("calibers/active.yml", LIST);
        write("dimensions/active.yml", DICT.replace("aliases: [省专]", "aliases: [视频APP]"));
        write("dimensions/gone.yml", "columns: {}\n");
        List<MdlIssue> issues = DimensionProbe.stageIssues(root, root);
        assertThat(issues)
                .anyMatch(i -> i.severity().equals("error") && i.message().contains("和口径名或口径说法相同"))
                .anyMatch(i -> i.severity().equals("warning") && i.message().contains("gone.yml"));
        assertThat(root.resolve("dimensions/gone.yml")).doesNotExist();

        write("dimensions/active.yml", "columns: {nowhere: {values: {x: {}}}}\n");
        assertThat(DimensionProbe.stageIssues(root, root))
                .anyMatch(i -> i.message().contains("nowhere") && i.message().contains("不是模型"));
    }

    @Test
    void pageViewTellsFailedAndTooManyReadsFromNotYetRead() throws Exception {
        published();
        write(".platform/datasets.json", "{\"ds1\": \"active_d\"}");
        write(
                ".platform/caliber-values.json",
                """
                {"ds1": {"stamp": "1@x", "kind": "recent", "checkedAtMs": 1,
                  "columns": {"channel_level1": ["全部", "省专渠道"], "channel_level2": null,
                              "user_type": null},
                  "failures": {"channel_level2": "读取超时（单日采样）：Query timeout"}}}
                """);
        CaliberList list = CaliberList.parse("calibers/active.yml", LIST).list();
        Map<String, DimensionDictionaryService.Column> byName = new java.util.HashMap<>();
        for (DimensionDictionaryService.Column c :
                DimensionDictionaryService.view(
                                root,
                                "calibers/active.yml",
                                list,
                                DimensionDictionary.read(root, "calibers/active.yml"))
                        .columns()) byName.put(c.column(), c);
        assertThat(byName.get("channel_level1").profile()).isEqualTo("PROFILED");
        assertThat(byName.get("channel_level2").profile()).isEqualTo("FAILED");
        assertThat(byName.get("channel_level2").skipReason()).contains("读取超时");
        assertThat(byName.get("user_type").profile()).isEqualTo("TOO_MANY");
        assertThat(
                        DatasetService.readFailure(
                                new java.sql.SQLTimeoutException("Query timed out"), false))
                .startsWith("读取超时（单日采样）");
        // Daily tables are sampled on one day: the day before yesterday first, then older days.
        assertThat(DatasetService.profileDays(java.time.LocalDate.of(2026, 12, 13)))
                .first()
                .isEqualTo(java.time.LocalDate.of(2026, 12, 11));
        // The name catalog reads the day before yesterday, or last month of a monthly table.
        var today = java.time.LocalDate.of(2026, 12, 16);
        assertThat(
                        DatasetService.recentPeriods(
                                new CaliberList.Time("period_id", "day", "yyyymmdd"),
                                "`",
                                today,
                                "VARCHAR"))
                .hasSize(7)
                .first()
                .isEqualTo("`period_id` = '20261214'");
        assertThat(
                        DatasetService.recentPeriods(
                                new CaliberList.Time("period_id", "month", "yyyymm"),
                                "`",
                                java.time.LocalDate.of(2026, 1, 16),
                                "VARCHAR"))
                .startsWith("`period_id` = '202512'");
        assertThat(
                        DatasetService.recentPeriods(
                                new CaliberList.Time("d", "month", "date"), "`", today, "DATE"))
                .startsWith("`d` >= '2026-11-01' AND `d` <= '2026-11-30'");
        DatasetService.TimeWindow daily =
                new DatasetService.TimeWindow("period_id", "day", "yyyymmdd");
        assertThat(
                        DatasetService.dayPredicate(
                                "`period_id`",
                                java.time.LocalDate.of(2026, 12, 11),
                                daily,
                                "VARCHAR"))
                .isEqualTo("`period_id` = '20261211'");
        assertThat(
                        DatasetService.dayPredicate(
                                "`period_id`", java.time.LocalDate.of(2026, 12, 11), daily, "INT"))
                .isEqualTo("`period_id` = 20261211");
        assertThat(
                        DatasetService.dayPredicate(
                                "`m`",
                                java.time.LocalDate.of(2026, 12, 11),
                                new DatasetService.TimeWindow("m", "month", "yyyymm"),
                                "VARCHAR"))
                .isNull();
        assertThat(DatasetService.readFailure(new java.sql.SQLException("denied"), true))
                .startsWith("读取失败（未读到采样日期，按全表读取）");
    }

    @Test
    void pageViewShowsWrittenValuesAliasesAndWhyAColumnIsNotProfiled() throws Exception {
        published();
        CaliberList list = CaliberList.parse("calibers/active.yml", LIST).list();
        DimensionDictionaryService.View view =
                DimensionDictionaryService.view(
                        root,
                        "calibers/active.yml",
                        list,
                        DimensionDictionary.read(root, "calibers/active.yml"));
        assertThat(view.dictionaryPath()).isEqualTo("dimensions/active.yml");
        DimensionDictionaryService.Column two =
                view.columns().stream()
                        .filter(c -> c.column().equals("channel_level2"))
                        .findFirst()
                        .orElseThrow();
        assertThat(two.words()).containsExactly("渠道", "二级渠道");
        assertThat(two.parent()).isEqualTo("channel_level1");
        assertThat(two.profile()).isEqualTo("PENDING");
        assertThat(two.values())
                .anySatisfy(
                        v -> {
                            assertThat(v.value()).isEqualTo("省侧渠道");
                            assertThat(v.aliases()).containsExactly("省测");
                            // spec164: upper values come from hierarchy combinations.
                            assertThat(v.parent()).isNull();
                            assertThat(v.writtenIn()).contains("已登记别名");
                        })
                .anySatisfy(
                        v -> {
                            assertThat(v.value()).isEqualTo("全部");
                            assertThat(v.total()).isTrue();
                        });
        DimensionDictionaryService.Column province =
                view.columns().stream()
                        .filter(c -> c.column().equals("province_name"))
                        .findFirst()
                        .orElseThrow();
        // spec164: a person decides what to sample; only unused columns are not sampled.
        assertThat(province.profile()).isEqualTo("PENDING");
        assertThat(province.skipReason()).isNull();
        assertThat(view.columns())
                .anyMatch(c -> c.column().equals("product") && c.scopeName() == null);
    }

    // ------------------------------------------------------------------ helpers

    private void published() throws Exception {
        write(
                "models/active_d/metadata.yml",
                """
                name: active_d
                columns:
                  - {name: dau, type: BIGINT}
                  - {name: period_id, type: VARCHAR}
                  - {name: user_type, type: VARCHAR}
                  - {name: channel_level1, type: VARCHAR}
                  - {name: channel_level2, type: VARCHAR}
                  - {name: province_name, type: VARCHAR}
                  - {name: product, type: VARCHAR}
                """);
        write("calibers/active.yml", LIST);
        write("dimensions/active.yml", DICT);
        assertThat(CaliberCompiler.sync(root)).isEmpty();
    }

    private Map<String, Object> prepared(Map<String, Object> args) {
        CaliberQueryGate.PreparedQuery p = CaliberQueryGate.prepare(root, args, null, (e, g) -> {});
        assertThat(p.refusal()).isNull();
        return p.args();
    }

    private static Map<String, Object> args(List<String> filters, List<String> dimensions) {
        return Map.of(
                "cube",
                "active_metrics",
                "measures",
                List.of("dau_users"),
                "filters",
                java.util.stream.Stream.concat(Stream.of("period:eq:20261201"), filters.stream())
                        .toList(),
                "dimensions",
                dimensions);
    }

    private void write(String relative, String content) throws Exception {
        Path file = root.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }
}
