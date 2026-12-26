package io.agentscope.dataagent.dataset;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** spec149 P4: caliber Cubes refuse queries that would add overlapping calibers or guess names. */
class CaliberQueryGateTest {
    @TempDir Path published;

    @BeforeEach
    void publish() throws Exception {
        write(
                "models/vip_m/metadata.yml",
                "name: vip_m\n"
                        + "columns:\n"
                        + "  - {name: cnt_zd, type: BIGINT}\n"
                        + "  - {name: vip_type_6, type: VARCHAR}\n");
        write(
                "calibers/vip.yml",
                """
                model: vip_m
                name: vip
                scenario:
                  subject: 会员规模
                  use_for: [会员数]
                  not_for: [收入]
                  measures:
                    - {column: cnt_zd, name: members}
                calibers:
                  - {name: 体育会员, where: {vip_type_6: 全部}}
                  - {name: 足球通, synonyms: [足球通会员], where: {vip_type_6: 足球通会员}}
                  - {name: 篮球通, where: {vip_type_6: 篮球通会员}}
                """);
        assertThat(CaliberCompiler.sync(published)).isEmpty();
        write("cubes/manual/metadata.yml", "name: manual\nbase_object: vip_m\n");
    }

    @Test
    void namedOrGroupedCaliberQueriesPass() {
        assertThat(CaliberQueryGate.check(published, args(List.of("caliber:in:足球通"), List.of())))
                .isNull();
        assertThat(
                        CaliberQueryGate.check(
                                published, args(List.of("caliber:in:足球通,篮球通"), List.of("caliber"))))
                .isNull();
        assertThat(CaliberQueryGate.check(published, args(List.of(), List.of("caliber")))).isNull();
        assertThat(
                        CaliberQueryGate.check(
                                published, Map.of("cube", "manual", "measures", List.of("x"))))
                .isNull();
    }

    /** spec171: a table of named calibers takes scope; each value is an exact caliber name. */
    @Test
    void aScopeOnACaliberTableBecomesTheCaliberFilter() {
        // The 2026-12-18 eval case: the right filter plus a note that sets nothing still runs.
        Map<String, Object> noted =
                new java.util.HashMap<>(args(List.of("caliber:eq:足球通"), List.of()));
        noted.put("analysis", "单点取值");
        noted.put("assumptions", "按足球通统计");
        noted.put("scope", List.of());
        var plain = CaliberQueryGate.prepare(published, noted, null, (e, g) -> {});
        assertThat(plain.refusal()).isNull();
        assertThat(plain.args()).doesNotContainKeys("analysis", "assumptions", "scope");
        assertThat(CaliberList.texts(plain.args().get("filters"))).contains("caliber:eq:足球通");
        // A name, or a synonym of it, becomes the caliber filter.
        for (String value : List.of("足球通", "足球通会员")) {
            Map<String, Object> scoped = new java.util.HashMap<>(args(List.of(), List.of()));
            scoped.put("scope", List.of(Map.of("mention", value, "value", value)));
            var q = CaliberQueryGate.prepare(published, scoped, null, (e, g) -> {});
            assertThat(q.refusal()).as(value).isNull();
            assertThat(CaliberList.texts(q.args().get("filters")))
                    .containsExactly("caliber:eq:足球通");
        }
        // Two names are read side by side, grouped by caliber.
        Map<String, Object> two = new java.util.HashMap<>(args(List.of(), List.of()));
        two.put(
                "scope",
                List.of(
                        Map.of("mention", "足球通", "value", "足球通"),
                        Map.of("mention", "篮球通", "value", "篮球通")));
        var both = CaliberQueryGate.prepare(published, two, null, (e, g) -> {});
        assertThat(both.refusal()).isNull();
        assertThat(CaliberList.texts(both.args().get("filters"))).contains("caliber:in:足球通,篮球通");
        assertThat(CaliberList.texts(both.args().get("dimensions"))).contains("caliber");
        // Not a name of the table: refused with the names near it, never read as another.
        Map<String, Object> near = new java.util.HashMap<>(args(List.of(), List.of()));
        near.put("scope", List.of(Map.of("mention", "篮球", "value", "篮球")));
        assertThat(CaliberQueryGate.prepare(published, near, null, (e, g) -> {}).refusal())
                .contains("本表没有口径「篮球」", "篮球通");
        // groupBy means this table's dimensions; a name it does not have lists those it has.
        Map<String, Object> split = new java.util.HashMap<>(args(List.of(), List.of()));
        split.put("groupBy", List.of("口径", "日期"));
        assertThat(
                        CaliberList.texts(
                                CaliberQueryGate.prepare(published, split, null, (e, g) -> {})
                                        .args()
                                        .get("dimensions")))
                .contains("caliber", "period");
        Map<String, Object> grouped = new java.util.HashMap<>(args(List.of(), List.of()));
        grouped.put("groupBy", List.of("省份"));
        assertThat(CaliberQueryGate.prepare(published, grouped, null, (e, g) -> {}).refusal())
                .contains("「省份」不是本表的维度", "caliber（口径）", "period（日期）");
    }

    @Test
    void addingAcrossCalibersIsRefused() {
        assertThat(CaliberQueryGate.check(published, args(List.of(), List.of())))
                .contains("不能跨口径相加", "caliber:in:口径名", "体育会员、足球通、篮球通");
        assertThat(
                        CaliberQueryGate.check(
                                published, args(List.of("caliber:not_in:足球通"), List.of())))
                .contains("不能用 not_in");
    }

    @Test
    void unknownNamesAreRefusedWithTheNearestCalibersAndAnAskFirstRule() {
        assertThat(CaliberQueryGate.check(published, args(List.of("caliber:in:足球会员"), List.of())))
                .contains("没有口径 足球会员", "可能对应：足球通、体育会员", "先向用户确认");
        assertThat(CaliberQueryGate.check(published, args(List.of("caliber:in:足球通会员"), List.of())))
                .contains("「足球通会员」是口径「足球通」的说法");
        assertThat(CaliberQueryGate.check(published, args(List.of("caliber:in:橄榄"), List.of())))
                .contains("没有相近的口径");
    }

    @Test
    void generatedSelectionRulesFollowTheListsAndRefuseHandEdits() throws Exception {
        Path rules = published.resolve(CaliberCompiler.RULES_FILE);
        assertThat(Files.readString(rules))
                .contains(
                        "## Canonical tables",
                        "| 未写 | 未写 | 会员规模 | vip_metrics |",
                        "| 收入 |",
                        "先向用户确认");
        assertThat(CaliberCompiler.check(published)).isEmpty();
        Files.writeString(rules, "改过了");
        assertThat(CaliberCompiler.check(published))
                .anyMatch(i -> i.message().contains(CaliberCompiler.RULES_FILE));
        Files.delete(published.resolve("calibers/vip.yml"));
        CaliberCompiler.sync(published);
        assertThat(rules).doesNotExist();
    }

    /** spec159: the assessment Cube is read per caliber; empty values mean "no data". */
    @Test
    void assessmentCubeIsReadPerCaliberAndKeepsNoDataRows() throws Exception {
        write(
                "calibers/vip.yml",
                """
                model: vip_m
                name: vip
                scenario:
                  subject: 会员规模
                  time: {column: monthid, grain: month, format: yyyymm}
                  measures:
                    - {column: cnt_zd, name: members}
                calibers:
                  - name: 足球通
                    where: {vip_type_6: 足球通会员}
                    value: {measure: cnt_zd, stored: monthly, unit: 万户, scale: 0.0001}
                    assess: {owner: 视频, item: 规模, role: main, method: avg, window: {from: 202610, to: 202612}, target: 1, op: ">="}
                """);
        write(
                "models/vip_m/metadata.yml",
                """
                name: vip_m
                columns:
                  - {name: monthid, type: VARCHAR}
                  - {name: cnt_zd, type: BIGINT}
                  - {name: vip_type_6, type: VARCHAR}
                """);
        assertThat(CaliberCompiler.sync(published)).isEmpty();
        String cube = CaliberAssessment.CUBE;
        assertThat(CaliberQueryGate.assessmentCube(published, cube)).isTrue();
        assertThat(CaliberQueryGate.assessmentCube(published, "vip_metrics")).isFalse();

        Map<String, Object> perOwner =
                Map.of(
                        "cube", cube,
                        "measures", List.of("actual_value", "target_value"),
                        "filters", List.of("owner:eq:视频"),
                        "dimensions", List.of("item"));
        assertThat(CaliberQueryGate.check(published, perOwner)).contains("dimensions 中加入 caliber");
        assertThat(
                        CaliberQueryGate.check(
                                published,
                                Map.of(
                                        "cube", cube,
                                        "measures", List.of("actual_value"),
                                        "dimensions", List.of("caliber", "state"))))
                .isNull();
        assertThat(
                        CaliberQueryGate.check(
                                published,
                                Map.of(
                                        "cube", cube,
                                        "measures", List.of("not_met_count"),
                                        "dimensions", List.of("owner"))))
                .isNull();
        // A caliber without data has an empty value; its state says so, nothing is refused.
        assertThat(
                        CaliberQueryGate.checkResult(
                                published,
                                Map.of("cube", cube, "measures", List.of("actual_value")),
                                "{\"columns\":[\"caliber\",\"actual_value\"],\"rows\":[[\"足球通\",null]]}"))
                .isNull();
        assertThat(CaliberQueryGate.assessmentNote("{\"rows\":[[1]]}")).contains("不要换算");
        assertThat(CaliberQueryGate.checkSql(published, "select * from assessment_view"))
                .contains("assessment_results");
    }

    @Test
    void defaultPeriodUsesServerDateAndPreservesColumnFormat() {
        var today = LocalDate.of(2026, 1, 10);
        var day = new CaliberList.Time("period_id", "day", "yyyymmdd");
        var month = new CaliberList.Time("period_id", "month", "yyyymm");
        var date = new CaliberList.Time("dayid", "day", "date");
        var monthDate = new CaliberList.Time("month_start", "month", "date");
        assertThat(CaliberQueryGate.defaultPeriod(day, today, null, false).to())
                .isEqualTo("20260108");
        assertThat(CaliberQueryGate.defaultPeriod(month, today, null, false).to())
                .isEqualTo("202512");
        assertThat(CaliberQueryGate.defaultPeriod(date, today, null, false).to())
                .isEqualTo("2026-01-08");
        assertThat(CaliberQueryGate.defaultPeriod(monthDate, today, null, false).to())
                .isEqualTo("2025-12-01");
    }

    /** spec160 §17: summary sentences quote the platform's per-state counts. */
    @Test
    void assessmentNoteCountsStatesOfTheReturnedRows() {
        String payload =
                "{\"columns\":[\"caliber\",\"state\"],\"rows\":[[\"a\",\"已达标\"],[\"b\",\"进行中·暂未达标\"],[\"c\",\"进行中·暂未达标\"],[\"d\",\"已达标\"],[\"e\",\"平台无数据\"]]}";
        assertThat(CaliberQueryGate.assessmentNote(payload))
                .contains("已达标 2 项", "进行中·暂未达标 2 项", "平台无数据 1 项", "5 行统计", "不要自己数");
        assertThat(CaliberQueryGate.stateCounts("{\"rows\":[[1]]}")).isEmpty();
    }

    /** spec160 §17: tables read through a list or a detail declaration are not asked a date. */
    @Test
    void governedModelsAreTheListAndDetailModels() {
        assertThat(CaliberCompiler.governedModels(published)).contains("vip_m");
        assertThat(CaliberCompiler.governedModels(null)).isEmpty();
    }

    /**
     * A list without calibers is one statistic: no caliber is required or offered, the scope
     * dimensions still need a value, and the reviewer's question names no caliber.
     */
    @Test
    void listWithoutCalibersReadsTheWholeTableByScope() throws Exception {
        write(
                "models/hq_m/metadata.yml",
                "name: hq_m\n"
                        + "columns:\n"
                        + "  - {name: uv, type: BIGINT}\n"
                        + "  - {name: play_type, type: VARCHAR}\n");
        write(
                "calibers/hq.yml",
                """
                model: hq_m
                name: hq
                scenario:
                  subject: 高质量播放
                  measures:
                    - {column: uv, name: hq_users, label: 高质量播放用户数, default: true}
                  scope:
                    - {column: play_type, name: play_type_dim, label: 播放类型, total: 全部, default: 全部}
                """);
        assertThat(CaliberCompiler.sync(published)).isEmpty();
        CaliberList list =
                CaliberList.parse("hq.yml", Files.readString(published.resolve("calibers/hq.yml")))
                        .list();
        assertThat(list.wholeTable()).isTrue();
        assertThat(CaliberList.parse("x.yml", "model: m\nname: x\ncalibers: 3\n").errors())
                .anyMatch(e -> e.contains("calibers 应为口径列表"));

        Map<String, Object> bare =
                Map.of("cube", "hq_metrics", "measures", List.of("hq_users"), "filters", List.of());
        // spec163 A3: an unmentioned scope dimension takes its default in this query.
        assertThat(CaliberQueryGate.check(published, bare)).isNull();
        assertThat(
                        CaliberList.texts(
                                CaliberQueryGate.prepare(published, bare, null, (e, g) -> {})
                                        .args()
                                        .get("filters")))
                .containsExactly("play_type_dim:eq:全部");
        Map<String, Object> scoped =
                Map.of(
                        "cube",
                        "hq_metrics",
                        "measures",
                        List.of("hq_users"),
                        "filters",
                        List.of("play_type_dim:eq:全部"));
        assertThat(CaliberQueryGate.check(published, scoped)).isNull();

        String cube = Files.readString(published.resolve("cubes/hq_metrics/metadata.yml"));
        assertThat(cube).contains("本表不分口径").doesNotContain("必须按 caliber 筛选");
        assertThat(CaliberService.question(list, list.calibers().get(0)))
                .isEqualTo("高质量播放用户数（播放类型全部）");
    }

    private static Map<String, Object> args(List<String> filters, List<String> dimensions) {
        return Map.of(
                "cube",
                "vip_metrics",
                "measures",
                List.of("members"),
                "filters",
                filters,
                "dimensions",
                dimensions);
    }

    private void write(String relative, String content) throws Exception {
        Path file = published.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }
}
