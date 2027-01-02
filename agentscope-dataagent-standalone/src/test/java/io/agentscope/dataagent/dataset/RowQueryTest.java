package io.agentscope.dataagent.dataset;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** spec165 P1: a query on a table with lookup is filled in from the user's words only. */
class RowQueryTest {
    private static final String LIST = "calibers/vip.yml";
    private static final String YAML =
            """
            model: vip
            scenario:
              subject: 会员人数
              audience: {name: 会员, synonyms: [付费用户, 会员数]}
              time: {column: day, grain: day, format: yyyymmdd}
              routes:
                - {ask: [会员活跃], measures: [cnt]}
              measures:
                - {column: cnt, name: members, label: 在订会员数, default: true}
                - {column: fresh, name: fresh_members, label: 当日新增会员数}
              scope:
                - {column: channel, name: channel_dim, label: 渠道, total: 全部, default: 全部}
            calibers:
              - {name: 黄金会员, where: {screen: 全部, c1: 标准, c2: 黄金}}
              - {name: 全部会员, where: {screen: 全部, c1: 全部, c2: 全部}}
            """;
    private static final String LOOKUP =
            """
            lookup:
              totals: [全部]
              words:
                - say: [自主付费, 端内]
                  where: {channel: 端内渠道}
            """;
    @TempDir Path published;
    private CaliberList list;

    @BeforeEach
    void publish() throws Exception {
        write(
                "models/vip/metadata.yml",
                """
                name: vip
                columns:
                  - {name: day, type: VARCHAR}
                  - {name: screen, type: VARCHAR}
                  - {name: c1, type: VARCHAR}
                  - {name: c2, type: VARCHAR}
                  - {name: channel, type: VARCHAR}
                  - {name: cnt, type: BIGINT}
                  - {name: fresh, type: BIGINT}
                """);
        write(LIST, YAML + LOOKUP);
        assertThat(CaliberCompiler.sync(published)).isEmpty();
        list = CaliberList.parse(LIST, YAML + LOOKUP).list();
        List<NameCatalog.Row> rows = rows();
        RowCatalogs.store(
                published, LIST, RowCatalogs.catalog(list, DimensionDictionary.EMPTY, rows), rows);
    }

    /** Columns in catalog order: screen, c1, c2, channel. */
    private static List<NameCatalog.Row> rows() {
        List<NameCatalog.Row> rows = new ArrayList<>();
        for (String day : List.of("20261204", "20261205")) {
            rows.add(row(day, "100", "全部", "全部", "全部", "全部"));
            rows.add(row(day, "30", "大屏", "全部", "全部", "全部"));
            rows.add(row(day, "60", "小屏", "全部", "全部", "全部"));
            rows.add(row(day, "12", "大屏", "全部", "全部", "端内渠道"));
            rows.add(row(day, "18", "大屏", "全部", "全部", "省侧渠道"));
            rows.add(row(day, "50", "小屏", "全部", "全部", "端内渠道"));
            rows.add(row(day, "62", "全部", "全部", "全部", "端内渠道"));
            rows.add(row(day, "38", "全部", "全部", "全部", "省侧渠道"));
            rows.add(row(day, "70", "全部", "标准", "全部", "全部"));
            rows.add(row(day, "3", "大屏", "全部", "全部", "公域渠道"));
            rows.add(row(day, "40", "全部", "标准", "黄金", "全部"));
            rows.add(row(day, "9", "全部", "赛事", "足球", "全部"));
            rows.add(row(day, "2", "全部", "公网", "足球", "全部"));
        }
        return rows;
    }

    private static NameCatalog.Row row(String day, String cnt, String... dims) {
        return new NameCatalog.Row(day, Arrays.asList(dims), List.of(cnt, "1"));
    }

    @Test
    void theViewKeepsEveryRowAndTheCubeReadsRealColumns() {
        CaliberCompiler.Compiled c = CaliberCompiler.compile(published, LIST, YAML + LOOKUP);
        assertThat(c.errors()).isEmpty();
        assertThat(c.view()).doesNotContain("UNION", "WHERE", "黄金").contains("caliber_period");
        assertThat(c.cube())
                .contains("screen_dim", "channel_dim", "scope", "groupBy")
                .doesNotContain("caliber_name");
        // Without lookup the list compiles to its calibers, so the switch can be undone.
        assertThat(CaliberCompiler.compile(published, LIST, YAML).view()).contains("UNION ALL");
        assertThat(CaliberService.withLookup(YAML + LOOKUP, null)).doesNotContain("lookup");
    }

    @Test
    void theIndexSendsUnlistedWordsToTheQuery() throws Exception {
        assertThat(Files.readString(published.resolve("knowledge/rules/calibers.md")))
                .contains("自主付费、端内", "见该表说明", "由平台给出结论");
    }

    @Test
    void wordsBecomeTheConditionsOfOneRowOnTheLatestDay() {
        var q = ask("大屏自主付费用户有多少", said("大屏,自主付费"));
        assertThat(q.refusal()).isNull();
        assertThat(filters(q))
                .containsExactlyInAnyOrder(
                        "period:eq:20261205",
                        "screen_dim:eq:大屏",
                        "c1_dim:eq:全部",
                        "c2_dim:eq:全部",
                        "channel_dim:eq:端内渠道");
        assertThat(q.defaultPeriod().notice()).contains("20261205", "采样期");
        assertThat(String.join("", q.notes())).contains("统计范围", "渠道=端内渠道");
        // The phrase may be copied whole.
        assertThat(filters(ask("大屏自主付费用户有多少", said("大屏自主付费用户")))).isEqualTo(filters(q));
        // Confirmed calibers keep their names.
        assertThat(filters(ask("黄金会员有多少", said("黄金会员"))))
                .contains("c1_dim:eq:标准", "c2_dim:eq:黄金", "screen_dim:eq:全部");
        assertThat(filters(ask("会员有多少", args(List.of(), List.of()))))
                .contains("screen_dim:eq:全部", "channel_dim:eq:全部");
    }

    /** "咪咕视频会员活跃" style: a routed wording still reads when a longer name takes its start. */
    @Test
    void aRoutedWordingReadsInPieces() {
        assertThat(ask("黄金会员活跃情况", said("黄金会员活跃")).refusal()).isNull();
    }

    @Test
    void wordsWithoutABasisGetNoNumber() {
        // spec171: a word the table has no value for is the model's to judge; the number comes
        // with the fact that nothing in the query reads it.
        assertThat(hinted(ask("大屏自费用户有多少", said("大屏")))).doesNotContain("自费");
        // Writing it as a condition is a fact the table refutes: no number.
        assertThat(ask("大屏自费用户有多少", said("大屏,自费")).refusal()).contains("「自费」", "没有依据");
        // The model may judge that a word limits nothing; the answer then has to own up to it.
        var ignored = ask("大屏自费用户有多少", args(List.of("said:in:大屏", "ignore:in:自费"), List.of()));
        assertThat(ignored.refusal()).isNull();
        assertThat(String.join("", ignored.notes())).contains("「自费」", "未使用");
        // Nor can it be exchanged for one the table knows.
        assertThat(ask("大屏用户有多少", said("大屏,自主付费")).refusal()).contains("不在用户的原话里");
        assertThat(hinted(ask("个人会员有多少", args(List.of(), List.of())))).doesNotContain("个人");
    }

    @Test
    void aWordLeftOutIsAskedFor() {
        // spec170: the stretch is reported as the name it runs into, 自主 of 自主付费.
        // spec171: a value of this table the query leaves at its summary counts another scope.
        // spec171 (ADR0176): the platform does not read the question word by word.
        assertThat(ask("大屏自主付费用户有多少", said("大屏")).refusal()).isNull();
        // What the model puts off to another query is its own judgement (ADR0173).
        assertThat(
                        ask("大屏自主付费用户有多少", args(List.of("said:in:大屏", "rest:in:自主付费"), List.of()))
                                .refusal())
                .isNull();
        // spec171: 小屏 left out is the model's reading; only its own "ignore" is said as unused.
        var both = ask("大屏和小屏会员一共多少", said("大屏"));
        assertThat(both.refusal()).isNull();
        assertThat(String.join("", both.notes())).doesNotContain("小屏");
        var declared = ask("大屏和小屏会员一共多少", args(List.of("said:in:大屏", "ignore:in:小屏"), List.of()));
        assertThat(String.join("", declared.notes())).contains("「小屏」", "未使用");
        // Stateless: the same query meets the same answer.
        assertThat(ask("大屏和小屏会员一共多少", said("大屏")).notes()).isEqualTo(both.notes());
        var other =
                ask("黄金会员有多少，省侧渠道有多少", args(List.of("said:in:黄金会员", "rest:in:省侧渠道"), List.of()));
        assertThat(other.refusal()).isNull();
    }

    @Test
    void aMissingCombinationSaysWhatCanBeAsked() {
        assertThat(ask("大屏黄金会员有多少", said("大屏,黄金会员")).refusal())
                .contains("没有同时满足", "去掉「大屏」可查", "去掉「黄金会员」可查");
    }

    @Test
    void aNameInSeveralPlacesIsListedNotChosen() {
        var q = ask("足球会员有多少", said("足球"));
        assertThat(q.refusal()).isNull();
        assertThat(q.companions()).hasSize(1);
        assertThat(String.join("", q.notes())).contains("2 处", "不相加");
        assertThat(filters(q)).contains("c1_dim:eq:赛事");
        assertThat(CaliberList.texts(q.companions().get(0).args().get("filters")))
                .contains("c1_dim:eq:公网", "c2_dim:eq:足球");
    }

    @Test
    void groupingLeavesOutSummariesAndBringsTheTotal() {
        var q = ask("大屏会员按渠道看", args(List.of("said:in:大屏"), List.of("channel_dim")));
        assertThat(q.refusal()).isNull();
        assertThat(filters(q))
                .contains("screen_dim:eq:大屏", "channel_dim:in:端内渠道,省侧渠道,公域渠道", "c1_dim:eq:全部");
        assertThat(CaliberList.texts(q.args().get("dimensions"))).containsExactly("channel_dim");
        assertThat(CaliberList.texts(q.companions().get(0).args().get("filters")))
                .contains("screen_dim:eq:大屏", "channel_dim:eq:全部");
        assertThat(ask("大屏会员按渠道类型看", args(List.of("said:in:大屏"), List.of("channel_dim"))).refusal())
                .isNull();
        assertThat(ask("黄金会员按渠道看", args(List.of("said:in:黄金会员"), List.of("channel_dim"))).refusal())
                .contains("没有把「黄金会员」按渠道拆开的数据", "去掉分组可以查总数")
                // spec171 P3: the refusal says what the object can be split by instead.
                .containsAnyOf("它在本表里能按", "不能按任何维度拆开");
        assertThat(
                        ask(
                                        "大屏会员有多少",
                                        args(
                                                List.of("said:in:大屏"),
                                                List.of("channel_dim", "c2_dim")))
                                .refusal())
                .contains("同时按", "可以按渠道拆开");
    }

    /** 公域渠道 exists only within 大屏, so it is no part of the overall split by channel. */
    @Test
    void aGroupOfASmallerScopeIsLeftOutOfTheSplit() {
        assertThat(filters(ask("会员按渠道看", args(List.of(), List.of("channel_dim")))))
                .contains("channel_dim:in:端内渠道,省侧渠道", "screen_dim:eq:全部");
        // An upper level comes with the level below it.
        assertThat(filters(ask("会员按二级看", args(List.of("ignore:in:二级"), List.of("c2_dim")))))
                .anyMatch(x -> x.startsWith("c1_dim:in:"));
    }

    @Test
    void aTrendReadsTheRecentRunAndAGivenPeriodIsKept() {
        var q = ask("大屏会员走势", args(List.of("said:in:大屏"), List.of("period")));
        assertThat(filters(q)).contains("period:gte:20261106", "period:lte:20261205");
        assertThat(ask("最近几天大屏会员走势怎么样", args(List.of("said:in:大屏"), List.of("period"))).refusal())
                .isNull();
        assertThat(
                        filters(
                                ask(
                                        "12月4日大屏会员",
                                        args(
                                                List.of("said:in:大屏", "period:eq:20261204"),
                                                List.of()))))
                .contains("period:eq:20261204")
                .doesNotContain("period:eq:20261205");
    }

    @Test
    void twoDaysWrittenAsTwoConditionsAreBothRead() {
        var q =
                ask(
                        "12月4日和12月5日大屏会员对比",
                        args(
                                List.of("said:in:大屏", "period:eq:20261204", "period:eq:20261205"),
                                List.of()));
        assertThat(filters(q)).contains("period:in:20261204,20261205");
        assertThat(CaliberList.texts(q.args().get("dimensions"))).contains("period");
    }

    @Test
    void aFollowUpKeepsEarlierWordsAndADrillDownMayPickAShownName() {
        var earlier = new RowQuery.Asked("那小屏呢", List.of("大屏自主付费用户有多少"), Set.of());
        var q = prepare(said("小屏,自主付费"), earlier);
        assertThat(q.refusal()).isNull();
        assertThat(String.join("", q.notes())).contains("沿用上文");
        assertThat(
                        prepare(
                                        said("省侧渠道"),
                                        new RowQuery.Asked("会员为什么减少", List.of(), Set.of("省侧渠道")))
                                .refusal())
                .isNull();
    }

    @Test
    void newDaysAfterAReleaseAreTheLatestPeriod() {
        var probes =
                RowQuery.latestProbes(
                        published, said("大屏"), true, java.time.LocalDate.of(2026, 12, 11));
        assertThat(probes).hasSize(DefaultPeriods.DAYS);
        assertThat(CaliberList.texts(probes.get(0).get("filters")))
                .startsWith("period:eq:20261209")
                .contains("screen_dim:eq:全部", "channel_dim:eq:全部");
        assertThat(CaliberList.texts(probes.get(6).get("filters")))
                .startsWith("period:eq:20261203");
        assertThat(probes.get(0)).containsEntry("limit", 1).doesNotContainKey("order_by");
        assertThat(
                        RowQuery.latestProbes(
                                published,
                                args(List.of("period:eq:20261204"), List.of()),
                                true,
                                java.time.LocalDate.of(2026, 12, 11)))
                .isEmpty();
        var q = prepare(said("大屏"), new RowQuery.Asked("大屏会员有多少", List.of(), Set.of(), "20261210"));
        assertThat(filters(q)).contains("period:eq:20261210");
        assertThat(q.defaultPeriod().sampled()).isFalse();
        var sampled = prepare(said("大屏"), new RowQuery.Asked("大屏会员有多少", List.of(), Set.of()));
        assertThat(sampled.defaultPeriod().sampled()).isTrue();
        assertThat(sampled.defaultPeriod().notice()).contains("采样期");
    }

    /** spec181: 整体 only says "not limited", so a table without that name still answers. */
    @Test
    void anOverallValueSetsNoCondition() {
        var limited = prepare(plan("整体"), RowQuery.Asked.NOTHING);
        assertThat(limited.refusal()).isNull();
        assertThat(filters(limited)).contains("screen_dim:eq:全部");
        // 全国 is a place: a table that does not hold it cannot answer for it.
        assertThat(prepare(plan("全国"), RowQuery.Asked.NOTHING).refusal()).contains("都没有");
    }

    private static Map<String, Object> plan(String value) {
        Map<String, Object> out = new java.util.LinkedHashMap<>(args(List.of(), List.of()));
        out.put("scope", List.of(Map.of("mention", value, "value", value)));
        return out;
    }

    @Test
    void anotherTableCannotAnswerWithANearName() throws Exception {
        write(
                "models/kpi/metadata.yml",
                """
                name: kpi
                columns:
                  - {name: month, type: VARCHAR}
                  - {name: item, type: VARCHAR}
                  - {name: v, type: DOUBLE}
                """);
        write(
                "calibers/kpi.yml",
                """
                model: kpi
                scenario:
                  subject: 考核
                  time: {column: month, grain: month, format: yyyymm}
                  measures:
                    - {column: v, name: val, label: 指标值, default: true}
                calibers:
                  - {name: 音乐付费规模, where: {item: 音乐付费}}
                  - {name: 大屏规模, where: {item: 大屏}}
                """);
        assertThat(CaliberCompiler.sync(published)).isEmpty();
        // spec170 (ADR0173): the model chooses the table; another table is not read for it.
        assertThat(kpi("省侧渠道付费用户有多少", "音乐付费规模").refusal()).isNull();
        assertThat(kpi("大屏用户有多少", "大屏规模").refusal()).isNull();
        assertThat(kpi("音乐付费规模是多少", "音乐付费规模").refusal()).isNull();
        assertThat(kpi("省侧渠道会员数和音乐付费规模", "音乐付费规模").refusal()).isNull();
    }

    private CaliberQueryGate.PreparedQuery kpi(String question, String caliber) {
        Map<String, Object> a = args(List.of("caliber:eq:" + caliber), List.of("caliber"));
        a.put("cube", "kpi_metrics");
        a.put("measures", List.of("val"));
        return ask(question, a);
    }

    private CaliberQueryGate.PreparedQuery choose(String question, String... filters) {
        return ask(question, args(List.of(filters), List.of()));
    }

    @Test
    void aChosenNameOrWordingReadsTheSameRowAsTheWords() {
        assertThat(filters(choose("省侧会员有多少", "value:eq:省侧=省侧渠道")))
                .isEqualTo(filters(ask("省侧会员有多少", said("省侧"))));
        assertThat(filters(choose("大屏自主付费用户有多少", "value:eq:大屏", "term:eq:自主付费")))
                .contains("screen_dim:eq:大屏", "channel_dim:eq:端内渠道");
        assertThat(choose("大屏自主付费用户有多少", "value:eq:大屏").refusal()).isNull();
    }

    /** spec170: the model's choice is used as written and said; only facts are checked. */
    @Test
    void theModelsChoiceIsUsedAndSaid() {
        for (String f : List.of("none:eq:自主付费", "term:eq:自主付费"))
            assertThat(filters(choose("自主付费用户有多少", f))).contains("channel_dim:eq:端内渠道");
        var mapped = choose("大屏用户有多少", "value:eq:大屏=小屏");
        assertThat(filters(mapped)).contains("screen_dim:eq:小屏");
        assertThat(String.join("", mapped.notes())).contains("「大屏」按清单名称「小屏」取数");
        assertThat(filters(choose("省侧会员有多少", "value:eq:省侧=省侧渠道"))).contains("channel_dim:eq:省侧渠道");
        // A value that is no name of the table is refused with the names near it.
        assertThat(choose("省侧会员有多少", "value:eq:省侧").refusal()).contains("「省侧」", "省侧渠道");
        // Part of a configured wording means the whole wording.
        assertThat(filters(choose("黄金会员有多少", "value:eq:黄金")))
                .contains("c2_dim:eq:黄金", "c1_dim:eq:标准");
    }

    /** spec171: the five defects of the 17-question run of 2026-12-16, one assertion each. */
    @Test
    void theFiveDefectsOfTheStepsRunStayFixed() {
        // 1. Values the query groups by are what it lists: neither gaps nor unused.
        var grouped = ask("大屏会员端内渠道和省侧渠道各多少", args(List.of("said:in:大屏"), List.of("channel_dim")));
        assertThat(grouped.refusal()).isNull();
        assertThat(String.join("", grouped.notes())).doesNotContain("未使用", "没有对应到", "不在本表");
        assertThat(grouped.grounding().conditions())
                .extracting(Grounding.Condition::source)
                .contains(Grounding.Source.GROUPED.label());
        // 2. A value a wording brings with it is not the user's word; untouched dimensions are
        // the summary.
        var gold = ask("黄金会员有多少", said("黄金会员"));
        assertThat(gold.grounding().conditions())
                .extracting(Grounding.Condition::value, Grounding.Condition::source)
                .contains(
                        org.assertj.core.groups.Tuple.tuple("标准", Grounding.Source.WORDING.label()))
                .doesNotContain(
                        org.assertj.core.groups.Tuple.tuple("标准", Grounding.Source.USER.label()));
        assertThat(gold.grounding().conditions())
                .extracting(Grounding.Condition::source)
                .contains(Grounding.Source.SUMMARY.label());
        // 3. The period reads as a date, never as a filter operator.
        var dated =
                ask("12月5日黄金会员有多少", args(List.of("value:eq:黄金", "period:eq:20261205"), List.of()));
        assertThat(dated.grounding().period()).isEqualTo("20261205");
        assertThat(Grounding.periodText(List.of("period:in:20261204,20261205")))
                .isEqualTo("20261204、20261205");
        assertThat(Grounding.periodText(List.of("period:gte:20261201", "period:lte:20261205")))
                .isEqualTo("20261201至20261205");
        // 4. Words of speech around the subject never stop the query.
        assertThat(ask("大屏会员数比较高吗", said("大屏")).refusal()).isNull();
        // 5. Stateless: the same refused query gets the same answer, without escalation.
        var absent = plan(List.of(item("超屏", "超屏", null)), List.of());
        var once = ask("超屏会员有多少", absent).refusal();
        assertThat(once).isNotNull();
        assertThat(ask("超屏会员有多少", absent).refusal()).isEqualTo(once).doesNotContain("同样的问题已经出现");
    }

    /** spec170: each condition says where it came from, for the answer's sources. */
    @Test
    void everyConditionRecordsItsSource() {
        var gold = choose("黄金会员有多少", "value:eq:黄金");
        assertThat(gold.grounding().conditions())
                .extracting(Grounding.Condition::value, Grounding.Condition::source)
                .contains(
                        org.assertj.core.groups.Tuple.tuple("黄金", "用户原词"),
                        org.assertj.core.groups.Tuple.tuple("标准", "平台补全的上级"));
        assertThat(gold.grounding().periodBasis()).isEqualTo(Grounding.PERIOD_SAMPLED);
        assertThat(gold.grounding().table()).isEqualTo("vip_metrics");
        var read = choose("省侧会员有多少", "value:eq:省侧=省侧渠道");
        assertThat(read.grounding().conditions())
                .extracting(Grounding.Condition::word, Grounding.Condition::source)
                .contains(org.assertj.core.groups.Tuple.tuple("省侧", "模型理解"));
        var dated =
                ask("12月5日黄金会员有多少", args(List.of("value:eq:黄金", "period:eq:20261205"), List.of()));
        assertThat(dated.grounding().period()).isEqualTo("20261205");
        assertThat(dated.grounding().periodBasis()).isEqualTo(Grounding.PERIOD_ASKED);
        var latest =
                prepare(
                        args(List.of("value:eq:黄金"), List.of()),
                        new RowQuery.Asked("黄金会员有多少", List.of(), Set.of(), "20261210"));
        assertThat(latest.grounding().period()).isEqualTo("20261210");
        assertThat(latest.grounding().periodBasis()).isEqualTo(Grounding.PERIOD_DEFAULT);
        // Only what the model itself declares unused is recorded as unused.
        var unused = ask("台球会员有多少", args(List.of("ignore:in:台球"), List.of()));
        assertThat(unused.grounding().unused()).containsExactly("台球");
    }

    @Test
    void aSubjectWordWrittenAsAConditionSetsNone() {
        for (String f : List.of("none:eq:付费用户", "term:eq:付费用户"))
            assertThat(filters(choose("大屏付费用户有多少", "value:eq:大屏", f)))
                    .isEqualTo(filters(choose("大屏付费用户有多少", "value:eq:大屏")));
        // A value the table does not have is refused, with the names near it.
        assertThat(choose("大屏付费用户有多少", "value:eq:大屏付费").refusal()).contains("「大屏付费」", "不给数");
    }

    @Test
    void anotherTablesWordInFrontOfTheSubjectIsNotDropped() throws Exception {
        write(
                "models/kpi/metadata.yml",
                """
                name: kpi
                columns:
                  - {name: month, type: VARCHAR}
                  - {name: item, type: VARCHAR}
                  - {name: v, type: DOUBLE}
                """);
        write(
                "calibers/kpi.yml",
                """
                model: kpi
                scenario:
                  subject: 考核
                  time: {column: month, grain: month, format: yyyymm}
                  measures:
                    - {column: v, name: val, label: 指标值, default: true}
                calibers:
                  - {name: 电视端, where: {item: 电视}}
                """);
        assertThat(CaliberCompiler.sync(published)).isEmpty();
        for (String f : List.of("term:eq:电视端会员", "none:eq:电视端"))
            assertThat(choose("电视端会员有多少", f).refusal()).as(f).isNotNull();
        assertThat(choose("电视端会员有多少", "none:eq:电视端").refusal()).contains("kpi_metrics 的口径");
        // spec170: the model's reading of another table's word as a value here is its own; it is
        // used and has to be said.
        var read = choose("电视端会员有多少", "value:eq:电视端=大屏");
        assertThat(read.refusal()).isNull();
        assertThat(String.join("", read.notes())).contains("「电视端」按清单名称「大屏」取数");
        // spec171: words the model does not use are its own reading; the query stands.
        assertThat(hinted(ask("电视端会员有多少", args(List.of(), List.of())))).doesNotContain("电视端");
        assertThat(ask("电视端会员有多少", plan(List.of(), List.of())).refusal()).isNull();
    }

    @Test
    void anAbbreviationNeedsOneNameAndNoSubjectWord() {
        QuestionWords words =
                new QuestionWords(Set.of("权益平台直充", "三方直充", "足球", "足球通会员"), Map.of("会员", List.of()));
        assertThat(words.read("权益直充会员有多少").conditions())
                .containsExactly(new NameCatalog.Pin(null, "权益平台直充"));
        assertThat(words.read("足球会员有多少").conditions())
                .doesNotContain(new NameCatalog.Pin(null, "足球通会员"));
    }

    @Test
    void objectsListedSideBySideAreAskedOneByOne() {
        String q = "大屏会员和省侧会员各有多少";
        // Each object is its own query; the other one is reported as not used.
        assertThat(choose(q, "value:eq:大屏").refusal()).isNull();
        assertThat(filters(ask(q, args(List.of("value:eq:大屏"), List.of()))))
                .contains("screen_dim:eq:大屏");
        assertThat(filters(choose(q, "value:eq:省侧=省侧渠道", "rest:in:大屏")))
                .contains("channel_dim:eq:省侧渠道");
        // spec170: writing both in one query is the model's reading; it is not judged again.
        assertThat(choose("大屏省侧会员有多少", "value:eq:大屏", "value:eq:省侧=省侧渠道").refusal()).isNull();
        // spec171: what the model leaves out is its reading, not checked against the question.
        assertThat(choose("大屏自主付费会员和黄金会员各有多少", "term:eq:黄金会员").refusal()).isNull();
        assertThat(choose("大屏和省侧会员有多少", "value:eq:大屏").refusal()).isNull();
    }

    @Test
    void aNameChosenByMeaningIsUsedAndSaid() {
        for (String q : List.of("省专会员有多少", "省测会员有多少")) {
            String word = q.substring(0, 2);
            var chosen = choose(q, "value:eq:" + word + "=省侧渠道");
            assertThat(chosen.refusal()).isNull();
            assertThat(String.join("", chosen.notes()))
                    .contains("「" + word + "」按清单名称「省侧渠道」取数", word + "按省侧渠道统计");
        }
        // A name the list does not have is still refused, whatever the model meant.
        assertThat(choose("海外会员有多少", "value:eq:海外=海外会员").refusal()).contains(RowChoices.ABSENT);
        // Several names for one word: the model is not sure, so the user chooses.
        assertThat(choose("手机会员有多少", "value:eq:手机=小屏|大屏").refusal()).contains("中的哪一个");
        // The user has answered since, so the word is now in an earlier message.
        var confirmed =
                prepare(
                        args(List.of("value:eq:省专=省侧渠道"), List.of()),
                        new RowQuery.Asked("对，就是它", List.of("省专会员有多少"), Set.of()));
        assertThat(confirmed.refusal()).isNull();
        assertThat(filters(confirmed)).contains("channel_dim:eq:省侧渠道");
    }

    @Test
    void aConfiguredWordingWinsOverTheValueTheModelWrote() {
        // 足球会员 answered as 足球 in two of six live runs although a person had configured it.
        var q =
                ask(
                        "黄金会员有多少",
                        Map.of(
                                "cube",
                                "vip_metrics",
                                "measures",
                                List.of("members"),
                                "scope",
                                List.of(Map.of("mention", "黄金会员", "value", "足球")),
                                "assumptions",
                                "黄金会员按足球统计"));
        assertThat(q.refusal()).isNull();
        assertThat(filters(q)).contains("c1_dim:eq:标准", "c2_dim:eq:黄金");
        assertThat(String.join("", q.notes()))
                .contains("「黄金会员」是知识库里人配置的业务叫法", "没有用你写的「足球」")
                .doesNotContain("你做的取数假设", "按清单名称「足球」取数");
        // Several values for a configured word do not send the user a question either.
        assertThat(choose("黄金会员有多少", "value:eq:黄金会员=足球|标准").refusal()).isNull();
        assertThat(filters(choose("黄金会员有多少", "value:eq:黄金会员=足球|标准"))).contains("c2_dim:eq:黄金");
        // The same meaning written another way is not reported as a correction.
        assertThat(String.join("", choose("端内会员有多少", "value:eq:端内=端内渠道").notes()))
                .doesNotContain("没有用你写的");
        var lowest = choose("黄金会员有多少", "value:eq:黄金会员=黄金");
        assertThat(filters(lowest)).contains("c1_dim:eq:标准", "c2_dim:eq:黄金");
        assertThat(String.join("", lowest.notes())).doesNotContain("没有用你写的");
        // The user narrowed an earlier word now, so what the model writes for it stands.
        var narrowed =
                prepare(
                        args(List.of("value:eq:黄金会员=标准"), List.of()),
                        new RowQuery.Asked("我指的是标准", List.of("黄金会员有多少"), Set.of()));
        assertThat(narrowed.refusal()).isNull();
        assertThat(filters(narrowed)).contains("c1_dim:eq:标准", "c2_dim:eq:全部");
    }

    @Test
    void theCardSaysEachThingOnceAndInOneWay() {
        String card = CaliberContext.table(published, "vip_metrics");
        assertThat(card)
                .contains("- members：在订会员数（默认：没说具体指标时用它）", "## 可以拆开看的维度（groupBy）")
                .contains("period:eq:20261001", "groupBy 写 period")
                .contains("没说日期时不写 period，由平台取前日", "不算说了日期")
                .doesNotContain("dimensions", "不能写进 filters", "来源列 c1");
        assertThat(card.split("每个结果只取一行", -1)).hasSize(2);
        assertThat(card.split("只说统计对象|没说具体指标", -1)).hasSize(2);
    }

    @Test
    void whatIsNotListedGetsNoNumber() {
        assertThat(choose("大屏自费用户有多少", "value:eq:大屏", "none:eq:自费").refusal())
                .contains("「自费」", "不给数");
        assertThat(choose("电视会员有多少", "value:eq:电视=电视机").refusal()).contains("「电视」", "不给数");
        assertThat(choose("会员有多少", "value:eq:大屏").refusal()).contains("不在用户的原话里");
    }

    @Test
    void aRowLimitedByAnUnnamedDimensionIsNotTheAnswer() {
        assertThat(choose("公域会员有多少", "value:eq:公域=公域渠道").refusal()).contains("没有查数", "只有", "=大屏");
        assertThat(choose("大屏公域会员有多少", "value:eq:大屏", "value:eq:公域=公域渠道").refusal()).isNull();
        // The upper level of a named value is part of it.
        assertThat(choose("黄金会员有多少", "term:eq:黄金会员").refusal()).isNull();
    }

    @Test
    void theListNamesEachWordingOnceWithoutItsPath() {
        assertThat(CaliberContext.catalog(published))
                .contains("## vip_metrics", "统计对象：会员、付费用户、会员数")
                .contains("业务叫法：黄金会员｜自主付费（也叫端内）")
                .doesNotContain("省侧渠道");
        assertThat(CaliberContext.table(published, "vip_metrics"))
                .contains("## 业务叫法（人配置的，优先）\n黄金会员｜自主付费（也叫端内）")
                .contains("省侧渠道｜公域渠道", "足球", "{mention: 用户原词, value: 本表原值}")
                .doesNotContain("全部｜", "全部会员", " > ");
    }

    @Test
    void columnConditionsAreNotAccepted() {
        assertThat(ask("大屏会员", args(List.of("screen_dim:eq:大屏"), List.of())).refusal())
                .contains("不接受列条件", "scope");
        assertThat(
                        ask("大屏会员", args(List.of("said:in:大屏", "period:eq:2026-12-05"), List.of()))
                                .refusal())
                .contains("原值");
    }

    @Test
    void aReleaseIsCheckedAgainstTheCalibers() {
        List<NameCatalog.Row> rows = new ArrayList<>(rows());
        assertThat(check(rows)).noneMatch(i -> "error".equals(i.severity()));
        assertThat(check(rows)).anyMatch(i -> i.message().contains("足球"));
        // A dimension nobody registered shows as clashing numbers of one combination.
        rows.addAll(
                rows().stream()
                        .map(
                                r ->
                                        new NameCatalog.Row(
                                                r.period(), r.dimensions(), List.of("7", "1")))
                        .toList());
        assertThat(check(rows))
                .anyMatch(i -> "error".equals(i.severity()) && i.message().contains("没登记"));
    }

    @Test
    void anExternalTableGivesItsNamesFromOnePeriod() {
        var table = new io.agentscope.dataagent.web.persistence.jpa.DatasetEntity();
        table.setTableName("vip");
        table.setOrigin("datasource");
        var repository =
                org.mockito.Mockito.mock(
                        io.agentscope.dataagent.web.persistence.jpa.DatasetRepository.class);
        org.mockito.Mockito.when(repository.findByGroupId("g")).thenReturn(List.of(table));
        List<List<String>> day =
                rows().stream()
                        .filter(r -> r.period().equals("20261204"))
                        .map(
                                r -> {
                                    List<String> v = new ArrayList<>(List.of(r.period()));
                                    v.addAll(r.dimensions());
                                    v.addAll(r.measures());
                                    return v;
                                })
                        .toList();
        // Only the one-period read is answered: reading the whole table would fail the release.
        DatasetService datasets =
                org.mockito.Mockito.mock(
                        DatasetService.class,
                        call -> "recentRows".equals(call.getMethod().getName()) ? day : null);
        assertThat(new RowCatalogs(datasets, repository).write("g", published, published))
                .noneMatch(i -> "error".equals(i.severity()));
        RowCatalogs.Loaded loaded = RowCatalogs.load(published, LIST);
        assertThat(loaded.first()).isEqualTo("20261204").isEqualTo(loaded.last());
        // A name of other days only is said to be checked against that day.
        assertThat(ask("海外会员有多少", args(List.of("none:eq:海外"), List.of())).refusal())
                .contains("20261204 这一期的数据核对");
    }

    private List<io.agentscope.dataagent.dataset.MdlTypes.MdlIssue> check(
            List<NameCatalog.Row> rows) {
        return RowCatalogs.check(
                LIST,
                list,
                DimensionDictionary.EMPTY,
                RowCatalogs.catalog(list, DimensionDictionary.EMPTY, rows));
    }

    @Test
    void theAssistantCannotChangeTheLookup() {
        CaliberList before = CaliberList.parse(LIST, YAML).list();
        assertThat(CaliberPageParts.agentViolation(before, list)).isNotNull();
        assertThat(CaliberReviews.scenarioHash(before))
                .isNotEqualTo(CaliberReviews.scenarioHash(list));
    }

    // ------------------------------------------------------------------ spec169 plan

    @Test
    void aPlanReadsLikeTheWordsItNames() {
        var q =
                ask(
                        "大屏自主付费用户有多少",
                        plan(
                                List.of(item("大屏", "大屏", null), item("自主付费", "自主付费", null)),
                                List.of()));
        assertThat(q.refusal()).isNull();
        assertThat(filters(q)).isEqualTo(filters(ask("大屏自主付费用户有多少", said("大屏,自主付费"))));
        assertThat(q.args()).doesNotContainKeys("scope", "groupBy", "analysis", "assumptions");
    }

    /** groupBy is how these tables split, so a run of days grouped by it is listed day by day. */
    @Test
    void aRunOfDaysGroupedByThePlanIsAccepted() {
        for (String period : List.of("period", "日期")) {
            var q = ask("会员11月情况分析", range(List.of(), List.of(period)));
            assertThat(q.refusal()).isNull();
            assertThat(filters(q)).contains("period:gte:20261201", "period:lte:20261205");
            assertThat(CaliberList.texts(q.args().get("dimensions"))).containsExactly("period");
        }
        var split = ask("会员各渠道每天", range(List.of(), List.of("period", "渠道")));
        assertThat(split.refusal()).isNull();
        assertThat(CaliberList.texts(split.args().get("dimensions")))
                .containsExactlyInAnyOrder("period", "channel_dim");
    }

    /** A dimension's own words work in dimensions too, alone or repeated from groupBy. */
    @Test
    void dimensionsTakeTheWordsGroupByTakes() {
        for (List<String> groupBy : List.of(List.<String>of(), List.of("period", "渠道"))) {
            var q = ask("会员各渠道每天", range(List.of("period", "渠道"), groupBy));
            assertThat(q.refusal()).isNull();
            assertThat(CaliberList.texts(q.args().get("dimensions")))
                    .containsExactlyInAnyOrder("period", "channel_dim");
        }
        assertThat(ask("会员各城市每天", range(List.of("period", "城市"), List.of())).refusal())
                .contains("「城市」不是本表的维度", "渠道", "groupBy");
    }

    /** Several days without the period stay refused, in the words the table's card uses. */
    @Test
    void aRunOfDaysSplitWithoutThePeriodIsToldToGroupByIt() {
        assertThat(ask("会员各渠道", range(List.of(), List.of("渠道"))).refusal())
                .contains("groupBy 中加入 period", "多日的值相加")
                .doesNotContain("dimensions");
    }

    private static Map<String, Object> range(List<String> dimensions, List<String> groupBy) {
        Map<String, Object> out =
                args(List.of("period:gte:20261201", "period:lte:20261205"), dimensions);
        if (!groupBy.isEmpty()) out.put("groupBy", groupBy);
        return out;
    }

    /** The screenshot case: analysis words limit nothing and need no basis in the table. */
    @Test
    void analysisWordsOfAPlanAreNotReadAsConditions() {
        Map<String, Object> args = plan(List.of(item("大屏", "大屏", null)), List.of("period"));
        args.put("analysis", "峰值后下降的原因");
        var q = ask("大屏会员达到峰值又下降的原因分析", args);
        assertThat(q.refusal()).isNull();
        assertThat(filters(q)).contains("screen_dim:eq:大屏");
        assertThat(CaliberList.texts(q.args().get("dimensions"))).contains("period");
        assertThat(String.join("", q.notes())).contains("峰值", "只说明要做什么分析");
    }

    @Test
    void theModelsReadingOfAWordIsUsedAndShown() {
        Map<String, Object> args = plan(List.of(item("小屏幕", "小屏", null)), List.of());
        args.put("assumptions", "小屏幕按小屏统计");
        var q = ask("小屏幕会员有多少", args);
        assertThat(q.refusal()).isNull();
        assertThat(filters(q)).contains("screen_dim:eq:小屏", "channel_dim:eq:全部");
        assertThat(String.join("", q.notes())).contains("小屏幕按小屏统计", "回答开头");
    }

    @Test
    void aPlanIsCheckedAgainstTheTable() {
        // A value the table does not have.
        assertThat(ask("超屏会员有多少", plan(List.of(item("超屏", "超屏", null)), List.of())).refusal())
                .contains(RowChoices.ABSENT);
        // A mention the user did not say.
        assertThat(ask("会员有多少", plan(List.of(item("大屏", "大屏", null)), List.of())).refusal())
                .contains("不在用户的原话里");
        // A value placed in a dimension that does not hold it.
        assertThat(ask("大屏会员有多少", plan(List.of(item("大屏", "大屏", "channel")), List.of())).refusal())
                .contains("不在维度");
        assertThat(ask("大屏会员有多少", plan(List.of(item("大屏", "大屏", "screen")), List.of())).refusal())
                .isNull();
        assertThat(ask("会员有多少", plan(List.of(), List.of("颜色"))).refusal()).contains("不是本表的维度");
        // A known name of the question left out of the plan is still caught.
        assertThat(ask("大屏黄金会员有多少", plan(List.of(item("大屏", "大屏", null)), List.of())).refusal())
                .isNull();
        // A value that is not exact is refused with the table's exact values.
        assertThat(ask("超屏会员有多少", plan(List.of(item("超屏", "超屏", null)), List.of())).refusal())
                .contains("本表可选的值有", "大屏、小屏");
    }

    /** 台球会员: a word in front of the subject is put to the model once, never silently dropped. */
    @Test
    void aWordLimitingTheSubjectMustBeAccountedFor() {
        assertThat(hinted(ask("台球会员有多少", plan(List.of(), List.of())))).doesNotContain("台球");
        Map<String, Object> said = plan(List.of(), List.of());
        said.put("analysis", "台球只是语气");
        assertThat(ask("台球会员有多少", said).refusal()).isNull();
        // Analysis words elsewhere in the question are not asked about.
        assertThat(ask("会员最近达到峰值了吗", plan(List.of(), List.of())).refusal()).isNull();
    }

    @Test
    void aPlanGroupsByTheDimensionsChineseName() {
        var q = ask("会员按渠道看", plan(List.of(), List.of("渠道")));
        assertThat(q.refusal()).isNull();
        assertThat(CaliberList.texts(q.args().get("dimensions"))).contains("channel_dim");
    }

    @Test
    void namesAndDimensionsAreFoundTogether() {
        assertThat(CaliberContext.find(published, "vip_metrics", List.of("渠道", "端内渠道")))
                .contains("「渠道」：", "维度名", "groupBy", "端内渠道（");
    }

    private static Map<String, Object> plan(List<Map<String, Object>> scope, List<String> groupBy) {
        Map<String, Object> out = args(List.of(), List.of());
        out.put("scope", scope);
        if (!groupBy.isEmpty()) out.put("groupBy", groupBy);
        return out;
    }

    private static Map<String, Object> item(String mention, String value, String column) {
        Map<String, Object> out = new HashMap<>();
        out.put("mention", mention);
        out.put("value", value);
        if (column != null) out.put("column", column);
        return out;
    }

    private CaliberQueryGate.PreparedQuery ask(String question, Map<String, Object> args) {
        return prepare(args, new RowQuery.Asked(question, List.of(), Set.of()));
    }

    private CaliberQueryGate.PreparedQuery prepare(Map<String, Object> args, RowQuery.Asked asked) {
        return CaliberQueryGate.prepare(
                published, args, LocalDate.of(2026, 12, 15), asked, (a, gap) -> {});
    }

    private static Map<String, Object> said(String words) {
        return args(List.of("said:in:" + words), List.of());
    }

    private static Map<String, Object> args(List<String> filters, List<String> dimensions) {
        Map<String, Object> out = new HashMap<>();
        out.put("cube", "vip_metrics");
        out.put("measures", List.of("members"));
        out.put("filters", filters);
        out.put("dimensions", dimensions);
        return out;
    }

    private static List<String> filters(CaliberQueryGate.PreparedQuery q) {
        return CaliberList.texts(q.args().get("filters"));
    }

    private void write(String path, String text) throws Exception {
        Path file = published.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, text, StandardCharsets.UTF_8);
    }

    /** spec171: a query that stands, with the platform's hint about the user's words. */
    private static String hinted(CaliberQueryGate.PreparedQuery q) {
        assertThat(q.refusal()).isNull();
        return String.join("", q.notes());
    }
}
