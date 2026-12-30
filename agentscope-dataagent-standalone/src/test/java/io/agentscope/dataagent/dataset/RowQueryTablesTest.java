package io.agentscope.dataagent.dataset;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** spec165 P2: several tables answered by the user's words do not read each other's questions. */
class RowQueryTablesTest {
    @TempDir Path published;

    @BeforeEach
    void publish() throws Exception {
        table(
                "active",
                """
                model: active
                scenario:
                  subject: 各产品活跃用户数
                  business: {name: 各产品, synonyms: [甲视频, 乙音乐, 丙悦看]}
                  audience: {name: 活跃用户, synonyms: [日活]}
                  time: {column: day, grain: day, format: yyyymmdd}
                  measures:
                    - {column: cnt, name: users, label: 活跃用户数, default: true}
                  scope:
                    - {column: channel, name: channel_dim, label: 渠道一级, total: 全部, default: 全部}
                calibers:
                  - {name: 甲视频大屏, where: {product: 甲视频, pid1: 大屏}}
                lookup: {totals: [全部], defaults: {product: 甲视频}}
                """,
                List.of("product", "pid1", "channel"),
                List.of(
                        r("20261205", "100", "甲视频", "全部", "全部"),
                        r("20261205", "40", "甲视频", "大屏", "全部"),
                        r("20261205", "30", "甲视频", "全部", "运营类"),
                        r("20261205", "7", "乙音乐", "全部", "全部"),
                        r("20261205", "1", "乙音乐", "12530音乐台", "全部")));
        table("play_d", play("day", "yyyymmdd", "播放用户", "体育用户"), PLAY, play("20261206"));
        table("play_m", play("month", "yyyymm", "播放用户", "体育用户"), PLAY, play("202611"));
        table("best_m", play("month", "yyyymm", "高质量播放用户", "指数用户"), PLAY, play("202611"));
        table(
                "member",
                """
                model: member
                scenario:
                  subject: 会员人数
                  audience: {name: 会员}
                  time: {column: day, grain: day, format: yyyymmdd}
                  routes:
                    - {ask: [会员活跃], measures: [cnt]}
                  measures:
                    - {column: cnt, name: users, label: 在订会员数, default: true}
                  scope:
                    - {column: screen, name: screen_dim, label: 平台, total: 全部, default: 全部}
                lookup: {totals: [全部]}
                """,
                List.of("screen"),
                List.of(r("20261205", "80", "全部"), r("20261205", "9", "大屏")));
        write(
                "models/kpi/metadata.yml",
                """
                name: kpi
                columns:
                  - {name: day, type: VARCHAR}
                  - {name: item, type: VARCHAR}
                  - {name: cnt, type: BIGINT}
                """);
        write(
                "calibers/kpi.yml",
                """
                model: kpi
                scenario:
                  subject: 考核指标
                  time: {column: day, grain: month, format: yyyymm}
                  measures:
                    - {column: cnt, name: val, label: 指标值, default: true}
                calibers:
                  - {name: 乙音乐大屏（电视）总播放时长, where: {item: a}}
                """);
        assertThat(CaliberCompiler.sync(published)).isEmpty();
    }

    private static final List<String> PLAY = List.of("kind", "topic");

    private static String play(String grain, String format, String audience, String also) {
        return """
        model: %%s
        scenario:
          subject: %s数
          business: {name: 甲视频}
          audience: {name: %s, synonyms: [%s]}
          time: {column: day, grain: %s, format: %s}
          measures:
            - {column: cnt, name: users, label: %s数, default: true}
          scope:
            - {column: kind, name: kind_dim, label: 播放类型, total: 全部, default: 全部}
            - {column: topic, name: topic_dim, label: 内容分类, total: 全部, default: 全部}
        lookup: {totals: [全部]}
        """
                .formatted(audience, audience, also, grain, format, audience);
    }

    private static List<NameCatalog.Row> play(String day) {
        return List.of(
                r(day, "90", "全部", "全部"),
                r(day, "20", "直播", "全部"),
                r(day, "50", "全部", "体育"),
                r(day, "4", "全部", "直播"),
                r(day, "15", "直播", "体育"));
    }

    private static NameCatalog.Row r(String day, String cnt, String... dims) {
        return new NameCatalog.Row(day, Arrays.asList(dims), List.of(cnt));
    }

    private void write(String path, String text) throws Exception {
        Path p = published.resolve(path);
        Files.createDirectories(p.getParent());
        Files.writeString(p, text);
    }

    private void table(String model, String yaml, List<String> columns, List<NameCatalog.Row> rows)
            throws Exception {
        StringBuilder m = new StringBuilder("name: " + model + "\ncolumns:\n");
        m.append("  - {name: day, type: VARCHAR}\n  - {name: cnt, type: BIGINT}\n");
        columns.forEach(c -> m.append("  - {name: ").append(c).append(", type: VARCHAR}\n"));
        write("models/" + model + "/metadata.yml", m.toString());
        String text = yaml.replace("%s", model);
        String path = "calibers/" + model + ".yml";
        write(path, text);
        CaliberList list = CaliberList.parse(path, text).list();
        assertThat(list).isNotNull();
        assertThat(CaliberRows.dimensions(list, DimensionDictionary.EMPTY))
                .extracting(CaliberRows.Dimension::column)
                .containsExactlyElementsOf(columns);
        RowCatalogs.store(
                published, path, RowCatalogs.catalog(list, DimensionDictionary.EMPTY, rows), rows);
    }

    private CaliberQueryGate.PreparedQuery ask(String table, String question, String... filters) {
        return CaliberQueryGate.prepare(
                published,
                Map.of(
                        "cube",
                        table + "_metrics",
                        "measures",
                        List.of("users"),
                        "filters",
                        new ArrayList<>(List.of(filters))),
                LocalDate.of(2026, 12, 7),
                new RowQuery.Asked(question, List.of(), Set.of()),
                (a, b) -> {});
    }

    private static List<String> filters(CaliberQueryGate.PreparedQuery q) {
        assertThat(q.refusal()).isNull();
        return CaliberList.texts(q.args().get("filters"));
    }

    @Test
    void everyTableIsDescribedForTheModelToChooseFrom() throws Exception {
        assertThat(CaliberContext.catalog(published))
                .contains("## active_metrics", "## play_m_metrics", "## member_metrics")
                .contains("按月", "常见问法：会员活跃", "open_table")
                .doesNotContain("period:eq:")
                // A table without lookup is there too, with its own way to be read.
                .contains("## kpi_metrics（考核指标，按月）\n- 查法：query_cube，按口径名查", "乙音乐大屏（电视）总播放时长");
        for (String t : List.of("active", "play_d", "play_m", "best_m", "member"))
            Files.delete(published.resolve("calibers/" + t + ".yml"));
        assertThat(CaliberContext.catalog(published))
                .contains("## kpi_metrics")
                .doesNotContain("member_metrics", "业务叫法");
    }

    /**
     * spec168: the stable prompt stays small and the same for one published version, carries no
     * SQL-era instructions, and a table card holds what the query needs without SQL expressions.
     */
    @Test
    void theCatalogIsSmallStableAndCardsHoldTheDetails() {
        String catalog = CaliberContext.catalog(published);
        assertThat(catalog).isEqualTo(CaliberContext.catalog(published));
        assertThat(catalog)
                .doesNotContain(
                        "dry_run",
                        "describe_model",
                        "check_query_dimension",
                        "get_instructions",
                        "wren://mdl",
                        "当前时间",
                        "用户的话对应到哪些数据");
        int tables = CaliberCompiler.compiledLists(published).size();
        assertThat(catalog.length()).isLessThan(CATALOG_FIXED + CATALOG_PER_TABLE * tables);

        String card = CaliberContext.table(published, "member_metrics");
        assertThat(card)
                .contains("# member_metrics", "## 查询写法", "## 名称清单", "大屏")
                .doesNotContain("filters 中各写一条")
                .doesNotContain("CASE WHEN", "用户的话对应到哪些数据");
        assertThat(card.length()).isLessThan(CARD_BUDGET);
        // Any of the table's names reaches the same card; an unknown name reaches none.
        assertThat(CaliberContext.table(published, "kpi")).contains("乙音乐大屏（电视）总播放时长");
        assertThat(CaliberContext.table(published, "orders")).isNull();
    }

    /** spec168: name search gives literal neighbours only, and says so when there are none. */
    @Test
    void namesAreFoundByTheirWordingNotByMeaning() {
        assertThat(CaliberContext.find(published, "active_metrics", List.of("12530", "乙音")))
                .contains("「12530」：12530音乐台", "「乙音」：乙音乐");
        assertThat(CaliberContext.find(published, "active_metrics", List.of("台球")))
                .contains("「台球」：这张表里没有相近的名称");
        assertThat(CaliberContext.find(published, "orders", List.of("x"))).isNull();
    }

    private static final int CATALOG_FIXED = 5_000;
    private static final int CATALOG_PER_TABLE = 1_500;
    private static final int CARD_BUDGET = 8_000;

    @Test
    void wrensOwnTimeRangeIsReadAsPeriods() {
        assertThat(timed("active", "period:day:20261205,20261205").args())
                .doesNotContainKeys("time_dimension", "dimensions")
                .containsEntry("filters", List.of("period:eq:20261205"));
        assertThat(timed("active", "period:day:2026-12-05,2026-12-06").args())
                .containsEntry("filters", List.of("period:eq:20261205"));
        var several = timed("active", "period:day:2026-12-01,2026-12-05");
        assertThat(several.args())
                .containsEntry("filters", List.of("period:gte:20261201", "period:lte:20261204"))
                .containsEntry("dimensions", List.of("period"));
        assertThat(several.note()).contains("20261201 至 20261204");
        for (String month :
                List.of("202611,202611", "202611,202612", "2026-11-01,2026-12-01", "202611"))
            assertThat(timed("play_m", "period:month:" + month).args())
                    .as(month)
                    .containsEntry("filters", List.of("period:eq:202611"));
        // Unreadable, or a table without lookup: untouched.
        assertThat(timed("active", "period:day:上周,今天").args()).containsKey("time_dimension");
        assertThat(timed("kpi", "period:month:202611,202611").args()).containsKey("time_dimension");
    }

    private CaliberQueryGate.Timed timed(String table, String time) {
        return CaliberQueryGate.timeAsPeriod(
                published, Map.of("cube", table + "_metrics", "time_dimension", time));
    }

    @Test
    void namesThatNeverMeetAreTwoObjects() {
        String q = "甲视频和乙音乐活跃用户各有多少";
        for (String name : List.of("甲视频", "乙音乐")) {
            // spec171: the other object is reported as unused; the model asks it separately.
            var one = ask("active", q, "value:eq:" + name);
            assertThat(filters(one)).contains("product_dim:eq:" + name);
            assertThat(String.join("", one.notes())).doesNotContain("没有对应到");
        }
        // spec171: leaving 直播 out is the model's reading; the row read is what it wrote.
        assertThat(filters(ask("play_d", "直播和体育播放用户有多少", "value:eq:体育")))
                .contains("topic_dim:eq:体育", "kind_dim:eq:全部");
    }

    @Test
    void aQuestionAboutTwoTablesIsAskedOfEach() {
        String q = "大屏活跃用户有多少，大屏会员有多少";
        // spec170: the other table's stretch has to be accounted for, as another query.
        // spec171 (ADR0176): the platform does not read the question word by word.
        assertThat(ask("active", q, "value:eq:大屏").refusal()).isNull();
        assertThat(filters(ask("active", q, "value:eq:大屏", "rest:in:大屏会员")))
                .contains("pid1_dim:eq:大屏");
        assertThat(filters(ask("member", q, "value:eq:大屏", "rest:in:大屏活跃用户")))
                .contains("screen_dim:eq:大屏");
        assertThat(filters(ask("active", "活跃用户有多少，大屏会员有多少", "rest:in:大屏会员")))
                .contains("product_dim:eq:甲视频");
        // spec171: the other table's word is the model's to read; the query stands.
        assertThat(ask("active", "大屏会员活跃用户有多少", "value:eq:大屏").refusal()).isNull();
    }

    @Test
    void anotherTablesIndicatorMayBeLeftToItsOwnQuery() {
        String q = "大屏会员在订数和活跃用户数分别是多少";
        var left = ask("active", q, "value:eq:大屏", "rest:in:会员在订数");
        assertThat(filters(left)).contains("pid1_dim:eq:大屏");
    }

    @Test
    void wordsOfSpeechAreTheModelsToJudge() {
        var said = ask("active", "咱家大屏活跃用户有多少", "value:eq:大屏");
        assertThat(said.refusal()).isNull();
        assertThat(String.join("", said.notes())).doesNotContain("咱家");
        var q = ask("active", "咱家大屏活跃用户有多少", "value:eq:大屏", "ignore:in:咱家");
        assertThat(filters(q)).contains("pid1_dim:eq:大屏");
        assertThat(String.join("", q.notes())).contains("「咱家」", "未使用");
    }

    @Test
    void aWordTheUserDidNotSayIsRefused() {
        // spec170: a mention is checked against the user's text only, not read for its meaning.
        assertThat(ask("active", "活跃用户有多少", "term:eq:甲视频大屏").refusal()).contains("不在用户的原话里");
        assertThat(ask("active", "大屏活跃用户有多少", "term:eq:甲视频大屏").refusal()).contains("不在用户的原话里");
    }

    @Test
    void aProductNamedByTheUserIsNeverReadAsTheDefaultOne() {
        assertThat(filters(ask("active", "活跃用户有多少"))).contains("product_dim:eq:甲视频");
        assertThat(filters(ask("active", "乙音乐活跃用户有多少", "value:eq:乙音乐")))
                .contains("product_dim:eq:乙音乐");
        // A value the model writes is checked exactly; what it leaves out is its own reading.
        assertThat(ask("active", "丙悦看活跃用户有多少", "value:eq:丙悦看").refusal()).contains("「丙悦看」");
    }

    @Test
    void aDateIsNotShortForANameAndHasToBeInThePeriod() {
        assertThat(filters(ask("active", "12月5日大屏活跃用户", "value:eq:大屏", "period:eq:20261205")))
                .contains("pid1_dim:eq:大屏", "period:eq:20261205");
        assertThat(
                        filters(
                                ask(
                                        "active",
                                        "12月5日大屏活跃用户",
                                        "value:eq:12月5日=20261205",
                                        "value:eq:大屏",
                                        "period:eq:20261205")))
                .contains("pid1_dim:eq:大屏");
        assertThat(ask("active", "12月4日大屏活跃用户", "value:eq:大屏").refusal())
                .contains("「12月4日」", "period");
        assertThat(filters(ask("active", "最近大屏活跃用户", "value:eq:大屏")))
                .contains("period:eq:20261205");
    }

    @Test
    void theDailyAndMonthlyTwinsBothAnswer() {
        // Twins do not send the question to each other.
        assertThat(filters(ask("play_m", "直播播放用户", "value:eq:直播"))).contains("kind_dim:eq:直播");
        assertThat(filters(ask("play_d", "直播播放用户", "value:eq:直播"))).contains("kind_dim:eq:直播");
    }

    @Test
    void aNameInsideASubjectWordLimitsTheData() {
        assertThat(filters(ask("play_m", "体育用户有多少", "value:eq:体育"))).contains("topic_dim:eq:体育");
        assertThat(filters(ask("best_m", "高质量直播播放用户", "value:eq:直播"))).contains("kind_dim:eq:直播");
    }

    @Test
    void theColumnTheModelNamesTellsTwoPlacesApart() {
        assertThat(ask("play_m", "直播播放用户有多少", "value:eq:直播").companions()).hasSize(1);
        // spec170: the platform does not read the question for the column; the model writes it.
        assertThat(ask("play_m", "播放类型是直播的播放用户", "value:eq:直播").companions()).hasSize(1);
        for (String question : List.of("播放类型是直播的播放用户", "直播播放用户有多少")) {
            var placed = placed(question, "直播", "kind");
            assertThat(filters(placed)).contains("kind_dim:eq:直播", "topic_dim:eq:全部");
            assertThat(placed.companions()).isEmpty();
        }
        assertThat(placed("直播播放用户有多少", "直播", "channel").refusal()).contains("本表没有维度", "channel");
    }

    private CaliberQueryGate.PreparedQuery placed(String question, String value, String column) {
        Map<String, Object> item = new java.util.HashMap<>();
        item.put("mention", value);
        item.put("value", value);
        item.put("column", column);
        return CaliberQueryGate.prepare(
                published,
                Map.of(
                        "cube", "play_m_metrics",
                        "measures", List.of("users"),
                        "scope", List.of(item)),
                LocalDate.of(2026, 12, 7),
                new RowQuery.Asked(question, List.of(), Set.of()),
                (a, b) -> {});
    }

    @Test
    void aLevelIsCalledEitherWayRound() {
        for (String q : List.of("活跃用户按渠道看", "各一级渠道活跃用户", "活跃用户按渠道一级看"))
            assertThat(ask("active", q).refusal()).as(q).isNull();
    }

    @Test
    void anIndicatorOfAnotherTableIsNotAnsweredHere() {
        assertThat(ask("active", "10月乙音乐大屏总播放时长", "value:eq:大屏", "none:eq:总播放时长").refusal())
                .contains("kpi_metrics", "乙音乐大屏（电视）总播放时长");
    }

    @Test
    void aWordThisTableKnowsDoesNotSendTheQuestionElsewhere() throws Exception {
        // Another table calls one of its indicators by the product's name alone.
        String kpi = java.nio.file.Files.readString(published.resolve("calibers/kpi.yml"));
        write(
                "calibers/kpi.yml",
                kpi.replace(
                        "  - {name: 乙音乐大屏（电视）总播放时长, where: {item: a}}",
                        "  - {name: 乙音乐大屏（电视）总播放时长, where: {item: a}}\n"
                                + "  - {name: 甲视频全场景活跃, synonyms: [甲视频会员], where: {item: b}}"));
        assertThat(CaliberCompiler.sync(published)).isEmpty();
        String refusal = ask("member", "甲视频会员里的台球会员人数", "value:eq:台球会员=台球").refusal();
        // The real reason reaches the model: the name is not in this table.
        assertThat(refusal).contains(RowChoices.ABSENT, "台球").doesNotContain("kpi_metrics");
    }
}
