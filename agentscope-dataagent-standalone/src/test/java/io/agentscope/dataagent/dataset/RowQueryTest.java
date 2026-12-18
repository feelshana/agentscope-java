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
                .contains("screen_dim", "channel_dim", "term:eq:", "value:eq:")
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
        assertThat(q.defaultPeriod().notice()).contains("最新一天（20261205）");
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
        assertThat(ask("大屏自费用户有多少", said("大屏")).refusal()).contains("「自费」", "不给数", "端内渠道");
        assertThat(ask("大屏自费用户有多少", said("大屏,自费")).refusal()).contains("「自费」");
        // The model may judge that a word limits nothing; the answer then has to own up to it.
        var ignored = ask("大屏自费用户有多少", args(List.of("said:in:大屏", "ignore:in:自费"), List.of()));
        assertThat(ignored.refusal()).isNull();
        assertThat(String.join("", ignored.notes())).contains("「自费」没有参与取数", "必须说明");
        // Nor can it be exchanged for one the table knows.
        assertThat(ask("大屏用户有多少", said("大屏,自主付费")).refusal()).contains("不在用户的原话里");
        assertThat(ask("个人会员有多少", args(List.of(), List.of())).refusal()).contains("「个人」");
    }

    @Test
    void aWordLeftOutIsAskedFor() {
        assertThat(ask("大屏自主付费用户有多少", said("大屏")).refusal()).contains("「自主付费」", "没有写进");
        // A word of the same phrase cannot be put off to another query.
        assertThat(
                        ask("大屏自主付费用户有多少", args(List.of("said:in:大屏", "rest:in:自主付费"), List.of()))
                                .refusal())
                .contains("「自主付费」");
        // Two objects of one column are two queries.
        var both = ask("大屏和小屏会员一共多少", said("大屏"));
        assertThat(both.refusal()).isNull();
        assertThat(String.join("", both.notes())).contains("「小屏」是另外的对象", "不相加");
        var other =
                ask("黄金会员有多少，省侧渠道有多少", args(List.of("said:in:黄金会员", "rest:in:省侧渠道"), List.of()));
        assertThat(other.refusal()).isNull();
        assertThat(String.join("", other.notes())).contains("「省侧渠道」是另外的对象");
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
                .contains("没有把「黄金会员」按渠道拆开的数据");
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
        var probe = RowQuery.latestQuery(published, said("大屏"), true);
        assertThat(CaliberList.texts(probe.get("filters")))
                .contains("screen_dim:eq:全部", "channel_dim:eq:全部");
        assertThat(probe)
                .containsEntry("limit", 1)
                .containsEntry("order_by", List.of("period:desc"));
        assertThat(
                        RowQuery.latestQuery(
                                published, args(List.of("period:eq:20261204"), List.of()), true))
                .isNull();
        var q = prepare(said("大屏"), new RowQuery.Asked("大屏会员有多少", List.of(), Set.of(), "20261210"));
        assertThat(filters(q)).contains("period:eq:20261210");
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
        assertThat(kpi("省侧渠道付费用户有多少", "音乐付费规模").refusal()).contains("「省侧渠道」", "vip_metrics");
        // The choice of table stands when it knows the words or the other cannot explain them all.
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
        assertThat(choose("大屏自主付费用户有多少", "value:eq:大屏").refusal()).contains("「自主付费」", "term:eq:原词");
    }

    @Test
    void whatTheTextSettlesIsNotTheModelsChoice() {
        // A configured wording and a written-out name stand, however the model wrote them.
        for (String f :
                List.of("value:eq:自主付费=省侧渠道", "term:eq:自主付费=黄金会员", "none:eq:自主付费", "term:eq:自主付费"))
            assertThat(filters(choose("自主付费用户有多少", f))).contains("channel_dim:eq:端内渠道");
        assertThat(filters(choose("大屏用户有多少", "value:eq:大屏=小屏"))).contains("screen_dim:eq:大屏");
        for (String f : List.of("value:eq:省侧", "value:eq:省侧渠道", "none:eq:省侧"))
            assertThat(filters(choose("省侧会员有多少", f))).contains("channel_dim:eq:省侧渠道");
        // Part of a configured wording means the whole wording.
        assertThat(filters(choose("黄金会员有多少", "value:eq:黄金")))
                .contains("c2_dim:eq:黄金", "c1_dim:eq:标准");
    }

    @Test
    void aSubjectWordWrittenAsAConditionSetsNone() {
        for (String f : List.of("none:eq:付费用户", "term:eq:付费用户"))
            assertThat(filters(choose("大屏付费用户有多少", "value:eq:大屏", f)))
                    .isEqualTo(filters(choose("大屏付费用户有多少", "value:eq:大屏")));
        assertThat(filters(choose("大屏付费用户有多少", "value:eq:大屏付费"))).contains("screen_dim:eq:大屏");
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
        for (String f : List.of("term:eq:电视端会员", "value:eq:电视端=大屏", "none:eq:电视端"))
            assertThat(choose("电视端会员有多少", f).refusal()).as(f).isNotNull();
        assertThat(ask("电视端会员有多少", args(List.of(), List.of())).refusal()).contains("「电视端」");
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
        assertThat(filters(choose(q, "value:eq:大屏"))).contains("screen_dim:eq:大屏");
        assertThat(filters(choose(q, "value:eq:省侧"))).contains("channel_dim:eq:省侧渠道");
        // Both in one query would read what they share.
        assertThat(choose(q, "value:eq:大屏", "value:eq:省侧").refusal()).contains("单独查一次");
        assertThat(choose("大屏省侧会员有多少", "value:eq:大屏", "value:eq:省侧").refusal()).isNull();
        // 大屏 may limit both, so leaving it out still has to be said.
        assertThat(choose("大屏自主付费会员和黄金会员各有多少", "term:eq:黄金会员").refusal()).contains("rest:in:");
        assertThat(choose("大屏和省侧会员有多少", "value:eq:大屏").refusal()).contains("「省侧」");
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
                .contains("省侧渠道｜公域渠道", "足球", "value:eq:原词=名称")
                .doesNotContain("全部｜", "全部会员", " > ");
    }

    @Test
    void columnConditionsAreNotAccepted() {
        assertThat(ask("大屏会员", args(List.of("screen_dim:eq:大屏"), List.of())).refusal())
                .contains("不接受列条件", "value:eq:");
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
}
