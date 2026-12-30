package io.agentscope.dataagent.dataset;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * spec149 P5: tables are chosen by business x audience, a question naming only the audience uses
 * the default measure, and scope dimensions (province, channel) stay columns that every query
 * filters or groups.
 */
class CaliberSelectionTest {
    @TempDir Path root;

    static final String VIP =
            """
            model: vip_m
            name: vip
            scenario:
              subject: 咪咕视频会员规模
              business: {name: 咪咕视频, synonyms: [视频]}
              audience: {name: 会员, synonyms: [会员数, 订购用户]}
              time: {column: period_id, grain: month, format: yyyymm}
              measures:
                - {column: cnt_zd, name: members, label: 主动订购数, synonyms: [会员数, 用户数], default: true}
                - {column: cnt_xz, name: new_members, label: 新增数}
              scope:
                - {column: province_name, name: province, label: 省份, total: 全国, default: 全国, values: [全国, 浙江, 广东]}
                - {column: channel_type, name: channel, label: 渠道, total: 全部, default: 全部}
              fixed_scope: {pay_type1: 全部}
              use_for: [会员数]
              not_for: [活跃用户]
            calibers:
              - {name: 篮球通, where: {vip_type_6: 篮球通会员}}
              - {name: 足球通, where: {vip_type_6: 足球通会员}}
            """;

    static final String ACTIVE =
            """
            model: active_d
            name: active
            scenario:
              subject: 咪咕视频活跃用户
              business: 咪咕视频
              audience: {name: 活跃用户, synonyms: [日活]}
              time: {column: stat_date, grain: day, format: yyyymmdd}
              measures:
                - {column: dau, name: dau_total, label: 日活跃用户数, default: true}
            calibers:
              - {name: 全部用户, where: {user_type: 全部}}
            """;

    @BeforeEach
    void models() throws Exception {
        write(
                "models/vip_m/metadata.yml",
                """
                name: vip_m
                columns:
                  - {name: period_id, type: INTEGER}
                  - {name: cnt_zd, type: BIGINT}
                  - {name: cnt_xz, type: BIGINT}
                  - {name: province_name, type: VARCHAR}
                  - {name: channel_type, type: VARCHAR}
                  - {name: pay_type1, type: VARCHAR}
                  - {name: vip_type_6, type: VARCHAR}
                """);
        write(
                "models/active_d/metadata.yml",
                """
                name: active_d
                columns:
                  - {name: stat_date, type: INTEGER}
                  - {name: dau, type: BIGINT}
                  - {name: user_type, type: VARCHAR}
                """);
    }

    /**
     * A key-value table stores the measure as text; the View converts it to a number (blank
     * becomes null) and sums the converted value when calibers combine, while condition and
     * period columns stay raw. Numeric measure columns are left as they are.
     */
    @Test
    void textMeasureColumnsAreConvertedToNumbers() throws Exception {
        write(
                "models/kpi_m/metadata.yml",
                """
                name: kpi_m
                columns:
                  - {name: period_id, type: VARCHAR}
                  - {name: kpi_name, type: VARCHAR}
                  - {name: kpi_value, type: varchar(64)}
                """);
        String kpi =
                """
                model: kpi_m
                name: kpi
                scenario:
                  subject: 考核指标
                  time: {column: period_id, grain: month, format: yyyymm}
                  measures:
                    - {column: kpi_value, name: kpi_amount, label: 指标值, default: true}
                calibers:
                  - {name: 日均总Token数, where: {kpi_name: 日均总Token数}, unit: 万}
                  - {name: 内容量合计, where: {kpi_name: [内容量A, 内容量B]}, combine: sum, unit: 款}
                """;
        var compiled = CaliberCompiler.compile(root, "calibers/kpi.yml", kpi);
        assertThat(compiled.errors()).isEmpty();
        String cast = "CAST(NULLIF(TRIM(kpi_value), '') AS DECIMAL(38, 6))";
        assertThat(compiled.view())
                .contains(cast + " AS kpi_value", "SUM(" + cast + ") AS kpi_value")
                .contains("period_id AS caliber_period", "kpi_name = '日均总Token数'")
                .doesNotContain("CAST(NULLIF(TRIM(period_id)", "CAST(NULLIF(TRIM(kpi_name)");

        var numeric = CaliberCompiler.compile(root, "calibers/active.yml", ACTIVE);
        assertThat(numeric.view()).contains("dau AS dau").doesNotContain("CAST(");
    }

    @Test
    void scopeDimensionsStayColumnsAndBecomeCubeDimensions() {
        var compiled = CaliberCompiler.compile(root, "calibers/vip.yml", VIP);
        assertThat(compiled.errors()).isEmpty();
        assertThat(compiled.view())
                .contains("province_name AS province_name", "channel_type AS channel_type")
                .contains("pay_type1 = '全部'")
                .doesNotContain("province_name = ", "channel_type = ");
        assertThat(compiled.cube().replaceAll("\\s+", " "))
                .contains("name: province", "expression: province_name")
                .contains("全国 为汇总行", "province:eq:取值", "可选取值：全国、浙江、广东")
                // spec163 A3: unmentioned dimensions are completed by the platform.
                .contains("name: channel", "平台按 全部 取")
                .contains("默认指标：用户只说统计对象", "常见说法：会员数、用户数")
                .contains("业务：咪咕视频、视频；统计对象：会员、会员数、订购用户");
        assertThat(CaliberCompiler.defaultFilters(compiled.list()))
                .containsExactly("province:eq:全国", "channel:eq:全部");
    }

    @Test
    void badScopeAndDefaultsAreReported() {
        String bad =
                VIP.replace("name: province,", "name: province_name,")
                        .replace(", default: 全部}", "}")
                        .replace(
                                "name: new_members, label: 新增数}",
                                "name: new_members, default: true}")
                        .replace("fixed_scope: {pay_type1: 全部}", "fixed_scope: {channel_type: 全部}")
                        .replace("values: [全国, 浙江, 广东]", "values: [浙江]");
        assertThat(CaliberList.parse("calibers/vip.yml", bad).errors())
                .anyMatch(e -> e.contains("name 不能与列名相同"))
                .anyMatch(e -> e.contains("要写 default"))
                .anyMatch(e -> e.contains("只能有一个 default"))
                .anyMatch(e -> e.contains("不能同时写在 fixed_scope 和 scope"))
                .anyMatch(e -> e.contains("default 不在 values"));
        var onScope =
                CaliberCompiler.compile(
                        root,
                        "calibers/vip.yml",
                        VIP.replace(
                                "{vip_type_6: 篮球通会员}", "{vip_type_6: 篮球通会员, channel_type: 公网}"));
        assertThat(onScope.errors()).anyMatch(e -> e.contains("已是范围维度"));
    }

    @Test
    void selectionIndexListsBusinessAudienceDefaultsAndForbidsRawSql() throws Exception {
        write("calibers/vip.yml", VIP);
        write("calibers/active.yml", ACTIVE);
        assertThat(CaliberCompiler.sync(root)).isEmpty();
        String rules = Files.readString(root.resolve(CaliberCompiler.RULES_FILE));
        // spec156: the index tells tables apart; how to query one stays in its Cube.
        assertThat(rules)
                .contains(
                        "| 咪咕视频（视频） | 会员（会员数、订购用户） | 咪咕视频会员规模 | vip_metrics | 月 |"
                                + " members（主动订购数）：会员数、用户数；new_members（新增数） |"
                                + " members（主动订购数） | 篮球通、足球通 | 活跃用户 |")
                .contains("| 咪咕视频 | 活跃用户（日活） | 咪咕视频活跃用户 | active_metrics | 日 |")
                .contains("对应多张表时先问是哪一个", "不要各查一遍并列作答", "说明当前没有这类数据", "分别列出各项数值并说明不能相加，不给出合计")
                .contains("任何问题都只用 query_cube，不用 run_sql")
                // 2026-12-14: differences and growth were sometimes computed in the answer text;
                // they come from run_python over the query_cube data files.
                .contains("再调用 compute 对这些结果表写 SQL 计算", "不心算、不手算，也不用 run_sql 代算")
                .doesNotContain("province:eq:全国", "time_dimension", "## 问题路由");
        assertThat(CaliberCompiler.check(root)).isEmpty();
        assertThat(CaliberCompiler.indexWarnings(root)).isEmpty();
    }

    @Test
    void indistinguishableTablesAndCollidingWordsAreWarned() throws Exception {
        write("calibers/vip.yml", VIP);
        write(
                "calibers/active.yml",
                ACTIVE.replace("audience: {name: 活跃用户, synonyms: [日活]}", "audience: 订购用户")
                        .replace("grain: day, format: yyyymmdd", "grain: month, format: yyyymm")
                        .replace("{name: 全部用户,", "{name: 视频,"));
        CaliberCompiler.sync(root);
        assertThat(CaliberCompiler.ruleWarnings(root))
                .anyMatch(i -> i.message().contains("业务和统计对象相同"))
                .anyMatch(i -> i.message().contains("选表说法「视频」也是 active 的口径「视频」"));
        write("calibers/active.yml", ACTIVE.replace("  business: 咪咕视频\n", ""));
        CaliberCompiler.sync(root);
        assertThat(CaliberCompiler.indexWarnings(root))
                .anyMatch(i -> i.message().contains("没写 scenario.business"));
    }

    @Test
    void queriesFilterOrGroupEveryScopeDimensionWithListedValues() throws Exception {
        write("calibers/vip.yml", VIP);
        CaliberCompiler.sync(root);
        List<String> scope = List.of("province:eq:全国", "channel:eq:全部");
        // spec163 A3: a dimension left out is no longer refused; prepare fills its default.
        Map<String, Object> partial = args(List.of("caliber:in:篮球通", "province:eq:浙江"), List.of());
        assertThat(CaliberQueryGate.check(root, partial)).isNull();
        CaliberQueryGate.PreparedQuery prepared =
                CaliberQueryGate.prepare(root, partial, null, (e, g) -> {});
        assertThat(prepared.refusal()).isNull();
        assertThat((List<Object>) prepared.args().get("filters"))
                .contains("province:eq:浙江", "channel:eq:全部")
                .doesNotContain("province:eq:全国");
        assertThat(CaliberQueryGate.check(root, args(concat("caliber:in:篮球通", scope), List.of())))
                .isNull();
        assertThat(
                        CaliberQueryGate.check(
                                root,
                                args(
                                        List.of("caliber:in:篮球通", "channel:eq:全部"),
                                        List.of("province"))))
                .isNull();
        assertThat(
                        CaliberQueryGate.check(
                                root,
                                args(
                                        List.of(
                                                "caliber:in:篮球通",
                                                "province:eq:浙江省",
                                                "channel:eq:全部"),
                                        List.of())))
                .contains("没有取值「浙江省」", "可能对应：浙江");
        assertThat(
                        CaliberQueryGate.check(
                                root,
                                args(
                                        List.of(
                                                "caliber:in:篮球通",
                                                "province:not_in:全国",
                                                "channel:eq:全部"),
                                        List.of())))
                .contains("不能用 not_in");
        // Channel lists no values, so any channel is left to the engine.
        assertThat(
                        CaliberQueryGate.check(
                                root,
                                args(
                                        List.of(
                                                "caliber:in:篮球通",
                                                "province:eq:浙江",
                                                "channel:eq:渠道1"),
                                        List.of())))
                .isNull();
    }

    @Test
    void rawSqlOnACaliberTableOrItsGeneratedViewIsRefusedButOtherTablesAreNot() throws Exception {
        assertThat(CaliberQueryGate.checkSql(root, "SELECT * FROM vip_m")).isNull();
        write("calibers/vip.yml", VIP);
        CaliberCompiler.sync(root);
        assertThat(
                        CaliberQueryGate.checkSql(
                                root, "SELECT SUM(cnt_zd) FROM `vip_m` WHERE vip_type_6 = '足球'"))
                .contains("请用指标 vip_metrics 的 query_cube");
        assertThat(CaliberQueryGate.checkSql(root, "select * from VIP_M")).isNotNull();
        // The generated View holds overlapping calibers and summary rows as well.
        assertThat(CaliberQueryGate.checkSql(root, "SELECT caliber_name FROM vip_caliber"))
                .contains("vip_caliber", "请用指标 vip_metrics 的 query_cube");
        assertThat(CaliberQueryGate.checkSql(root, "SELECT * FROM vip_caliber_extra")).isNull();
        assertThat(CaliberQueryGate.checkSql(root, "SELECT 'vip_m' AS t FROM orders -- vip_m"))
                .isNull();
        assertThat(CaliberQueryGate.checkSql(root, "SELECT * FROM orders /* vip_m */")).isNull();
    }

    /**
     * Units differ per caliber in one table (a value stored in 万 next to one stored in 户), so each
     * caliber names its own unit in the Cube and the measure says values are shown as stored;
     * otherwise a value already in 万 was divided by ten thousand again.
     */
    @Test
    void mixedCaliberUnitsReachTheCube() throws Exception {
        String mixed =
                ACTIVE.replace(
                        "- {name: 全部用户, where: {user_type: 全部}}",
                        "- {name: 全部用户, where: {user_type: 全部}, unit: 万}\n"
                                + "  - {name: 新用户, where: {user_type: 新用户}, unit: 户}\n"
                                + "  - {name: 老用户, where: {user_type: 老用户}}");
        var compiled = CaliberCompiler.compile(root, "calibers/active.yml", mixed);
        assertThat(compiled.errors()).isEmpty();
        assertThat(compiled.cube())
                .contains(
                        "全部用户（单位：万）",
                        "新用户（单位：户）",
                        "、老用户。",
                        "已按该口径的单位存储",
                        "不要再换算",
                        "name: caliber_info",
                        "expression: caliber_note");

        var plain = CaliberCompiler.compile(root, "calibers/active.yml", ACTIVE);
        assertThat(plain.cube()).doesNotContain("已按该口径的单位存储").contains("name: caliber_info");
    }

    /**
     * A compiler upgrade changes what an unchanged list compiles to. Refreshing rewrites the stale
     * generated Cube (so publishing does not fail with "与口径清单不一致") and reports the change
     * once; a knowledge base without lists is left alone.
     */
    @Test
    void refreshRegeneratesAssetsLeftByAnOlderCompiler() throws Exception {
        assertThat(CaliberCompiler.refresh(root)).isFalse();
        write("calibers/active.yml", ACTIVE);
        CaliberCompiler.sync(root);
        var compiled = CaliberCompiler.compile(root, "calibers/active.yml", ACTIVE);
        java.nio.file.Path cube = root.resolve(compiled.cubePath());
        java.nio.file.Files.writeString(
                cube,
                compiled.cube().replace("name: caliber_info", "name: caliber_old"),
                java.nio.charset.StandardCharsets.UTF_8);
        assertThat(CaliberCompiler.check(root))
                .anyMatch(i -> i.message().contains("与口径清单 calibers/active.yml 不一致"));

        assertThat(CaliberCompiler.refresh(root)).isTrue();
        assertThat(java.nio.file.Files.readString(cube, java.nio.charset.StandardCharsets.UTF_8))
                .isEqualTo(compiled.cube());
        assertThat(CaliberCompiler.check(root)).noneMatch(i -> i.message().contains("不一致"));
        assertThat(CaliberCompiler.refresh(root)).isFalse();
    }

    /**
     * A target written in a caliber note (from documents) is compared by the query assistant: the
     * Cube tells it to read the assessment method, fetch the periods in one query and average
     * them with run_python, and to report missing periods instead of comparing a single month.
     */
    @Test
    void targetInCaliberNoteTellsHowToCompare() throws Exception {
        String withTarget =
                ACTIVE.replace(
                        "- {name: 全部用户, where: {user_type: 全部}}",
                        "- {name: 全部用户, where: {user_type: 全部}, unit: 万, note:"
                                + " 考核目标：30万；考核方式：近4个月月均与目标比较；出处：考核办法第3条}");
        var compiled = CaliberCompiler.compile(root, "calibers/active.yml", withTarget);
        assertThat(compiled.errors()).isEmpty();
        assertThat(compiled.cube())
                .contains("口径「全部用户」的说明写了考核目标和考核方式", "compute 对查询结果按同一口径各期取平均", "说明数据不足");
        assertThat(compiled.view()).contains("考核目标：30万；考核方式：近4个月月均与目标比较");

        var plain = CaliberCompiler.compile(root, "calibers/active.yml", ACTIVE);
        assertThat(plain.cube()).doesNotContain("考核目标和考核方式");
    }

    /**
     * A chat change may not leave a caliber without a unit (its own, or every measure's); a
     * caliber that already had none is left to the reviewer, so older lists still save.
     */
    @Test
    void chatChangesNeedUnitsOnlyForCalibersTheyTouch() {
        CaliberList before = CaliberList.parse("active.yml", ACTIVE).list();
        String added =
                ACTIVE.replace(
                        "- {name: 全部用户, where: {user_type: 全部}}",
                        "- {name: 全部用户, where: {user_type: 全部}}\n"
                                + "  - {name: 白银会员, where: {user_type: 白银}}\n"
                                + "  - {name: 黄金会员, where: {user_type: 黄金}, unit: 人}");
        CaliberList after = CaliberList.parse("active.yml", added).list();
        assertThat(CaliberList.missingUnits(before, after)).containsExactly("白银会员");
        assertThat(CaliberList.missingUnits(null, after)).contains("全部用户", "白银会员");

        CaliberList measured =
                CaliberList.parse(
                                "active.yml",
                                added.replace("default: true}", "default: true, unit: 人}"))
                        .list();
        assertThat(CaliberList.missingUnits(null, measured)).isEmpty();
    }

    /**
     * spec149 P7-4: units travel with measures and calibers, a month-to-date measure is read
     * from the month's last day, and scope values listing only the summary are refused.
     */
    @Test
    void unitsMonthToDateAndSummaryOnlyValues() throws Exception {
        String mtd =
                ACTIVE.replace(
                                "default: true}",
                                "default: true, unit: 人}\n"
                                    + "    - {column: dau, name: mau_total, label: 月累计活跃, period:"
                                    + " month_to_date}")
                        .replace(
                                "- {name: 全部用户, where: {user_type: 全部}}",
                                "- {name: 全部用户, where: {user_type: 全部}, unit: 人}");
        var compiled = CaliberCompiler.compile(root, "calibers/active.yml", mtd);
        assertThat(compiled.errors()).isEmpty();
        assertThat(compiled.cube()).contains("单位：人", "月累计值：按月问时按日查询该月", "取返回的最后一天的值");
        assertThat(compiled.view()).contains("单位：人");
        write("calibers/active.yml", mtd);
        CaliberCompiler.sync(root);
        // spec156: month-to-date reading and units live in the Cube, not in the selection index.
        assertThat(CaliberCompiler.rules(root))
                .contains("mau_total（月累计活跃）")
                .doesNotContain("按月问时按日查询该月");

        // A month table has no days to read the month from.
        assertThat(
                        CaliberCompiler.compile(
                                        root,
                                        "calibers/vip.yml",
                                        VIP.replace(
                                                "{column: cnt_zd, name: members",
                                                "{column: cnt_zd, period: month_to_date, name:"
                                                        + " members"))
                                .errors())
                .anyMatch(e -> e.contains("month_to_date 只用于按日统计的表"));
        assertThat(
                        CaliberCompiler.compile(
                                        root,
                                        "calibers/vip.yml",
                                        VIP.replace(
                                                "{column: cnt_zd, name: members",
                                                "{column: cnt_zd, period: week, name: members"))
                                .errors())
                .anyMatch(e -> e.contains("period 只能写 month_to_date"));
        // values with only the summary value would refuse "浙江" at query time.
        assertThat(
                        CaliberCompiler.compile(
                                        root,
                                        "calibers/vip.yml",
                                        VIP.replace("values: [全国, 浙江, 广东]", "values: [全国]"))
                                .errors())
                .anyMatch(e -> e.contains("values 只写了汇总值"));
    }

    /**
     * spec149 P7-2: in a caliber knowledge base each table needs a list before publishing, and
     * once all have one the rules send no question to run_sql. ref_sql models are not tables.
     */
    @Test
    void caliberKnowledgeBasesNeedAListForEveryTable() throws Exception {
        write("calibers/vip.yml", VIP);
        write("models/derived/metadata.yml", "name: derived\ncolumns: []\n");
        write("models/derived/ref_sql.sql", "SELECT 1");
        write("raw/docs/活跃.md", "适用模型：`active_daily`\n");
        CaliberCompiler.sync(root);
        assertThat(CaliberReviews.coverage(root))
                .singleElement()
                .satisfies(
                        i -> {
                            assertThat(i.severity()).isEqualTo("error");
                            assertThat(i.message())
                                    .contains("每张表都要有口径清单", "active_d 还没有")
                                    .contains("文档《活跃.md》写的适用模型 active_daily 不是本知识库的表")
                                    .doesNotContain("vip_m", "derived");
                        });
        assertThat(CaliberCompiler.rules(root)).contains("其他问题照常用 run_sql");

        write("calibers/active.yml", ACTIVE);
        CaliberCompiler.sync(root);
        assertThat(CaliberReviews.coverage(root)).isEmpty();
        assertThat(CaliberCompiler.rules(root))
                .contains("任何问题都只用 query_cube，不用 run_sql")
                .doesNotContain("其他问题照常用 run_sql");
    }

    /**
     * spec149 P7: rows are finished statistics. A day table is grouped by day, never summed into
     * weeks or months, and a result that met several rows (empty measure) is refused.
     */
    @Test
    void finishedStatisticsAreReadOneRowPerResultAtTheTableGrain() throws Exception {
        write("calibers/active.yml", ACTIVE);
        CaliberCompiler.sync(root);
        java.util.function.BiFunction<List<String>, List<String>, Map<String, Object>> query =
                (periods, dimensions) -> {
                    Map<String, Object> a = new java.util.LinkedHashMap<>();
                    a.put("cube", "active_metrics");
                    a.put("measures", List.of("dau_total"));
                    a.put("filters", concat("caliber:in:全部用户", periods));
                    a.put("dimensions", dimensions);
                    return a;
                };
        // 2026-11-28: the period is filtered by the column's raw value (index-friendly).
        assertThat(CaliberQueryGate.check(root, query.apply(List.of(), List.of())))
                .contains("必须在 filters 中指定 period", "period:eq:20261001");
        var today = LocalDate.of(2026, 12, 10);
        var unfiltered = query.apply(List.of(), List.of());
        var daily = CaliberQueryGate.prepare(root, unfiltered, today, (args, gap) -> {});
        assertThat(daily.refusal()).isNull();
        assertThat(daily.args())
                .containsEntry("filters", List.of("caliber:in:全部用户", "period:eq:20261208"))
                .containsEntry("dimensions", List.of());
        assertThat(unfiltered)
                .containsEntry("filters", List.of("caliber:in:全部用户"))
                .containsEntry("dimensions", List.of());
        var grouped =
                CaliberQueryGate.prepare(
                        root, query.apply(List.of(), List.of("period")), today, (args, gap) -> {});
        // Only a question grouped by period reads a run of days.
        assertThat(grouped.args())
                .containsEntry(
                        "filters",
                        List.of("caliber:in:全部用户", "period:gte:20261109", "period:lte:20261208"))
                .containsEntry("dimensions", List.of("period"));
        var explicit = query.apply(List.of("period:eq:20261001"), List.of());
        var prepared = CaliberQueryGate.prepare(root, explicit, today, (args, gap) -> {});
        assertThat(prepared.refusal()).isNull();
        assertThat(prepared.args()).isSameAs(explicit);
        assertThat(prepared.defaultPeriod()).isNull();
        var invalid =
                CaliberQueryGate.prepare(
                        root,
                        query.apply(List.of("period:eq:"), List.of()),
                        today,
                        (args, gap) -> {});
        assertThat(invalid.refusal()).contains("筛选值不能为空");
        assertThat(invalid.defaultPeriod()).isNull();
        Map<String, Object> old = query.apply(List.of(), List.of());
        old.put("time_dimension", "period:day:2026-10-01,2026-10-02");
        assertThat(CaliberQueryGate.check(root, old))
                .contains("没有 time_dimension", "period:eq:20261001");
        assertThat(
                        CaliberQueryGate.check(
                                root, query.apply(List.of("period:eq:2026-10-01"), List.of())))
                .contains("取值形如 20261001", "不能写「2026-10-01」");
        assertThat(
                        CaliberQueryGate.check(
                                root, query.apply(List.of("period:contains:202610"), List.of())))
                .contains("只能用 eq、in 或 gte/gt/lte/lt");
        assertThat(
                        CaliberQueryGate.check(
                                root,
                                query.apply(
                                        List.of("period:gte:20261001", "period:lte:20261007"),
                                        List.of())))
                .contains("dimensions 中加入 period", "多日的值相加", "文档没定义时先问用户");
        assertThat(
                        CaliberQueryGate.check(
                                root, query.apply(List.of("period:eq:20261001"), List.of())))
                .isNull();
        // A week asked for is listed day by day: seven results, each one row.
        assertThat(
                        CaliberQueryGate.check(
                                root,
                                query.apply(
                                        List.of("period:gte:20261001", "period:lte:20261007"),
                                        List.of("period"))))
                .isNull();

        Map<String, Object> week =
                query.apply(
                        List.of("period:gte:20261001", "period:lte:20261007"), List.of("period"));
        assertThat(
                        CaliberQueryGate.checkResult(
                                root,
                                week,
                                "{\"columns\":[\"period__day\",\"dau_total\"],\"rows\":[[\"2026-10-01\",120],[\"2026-10-02\",118]]}"))
                .isNull();
        assertThat(
                        CaliberQueryGate.checkResult(
                                root,
                                week,
                                "{\"columns\":[\"period__day\",\"dau_total\"],\"rows\":[[\"2026-10-01\",null],[\"2026-10-02\",118]]}"))
                .contains("1 个结果为空", "对应了多行", "不要把空值当作 0");
        // Object rows (uncompacted) and an empty result (no data) are handled alike.
        assertThat(
                        CaliberQueryGate.checkResult(
                                root,
                                week,
                                "{\"rows\":[{\"period__day\":\"2026-10-01\",\"dau_total\":null}]}"))
                .contains("1 个结果为空");
        assertThat(CaliberQueryGate.checkResult(root, week, "{\"columns\":[],\"rows\":[]}"))
                .isNull();
        // Cubes not generated from a list are not checked.
        Map<String, Object> other = new java.util.LinkedHashMap<>(week);
        other.put("cube", "hand_written");
        assertThat(
                        CaliberQueryGate.checkResult(
                                root, other, "{\"columns\":[\"dau_total\"],\"rows\":[[null]]}"))
                .isNull();
        assertThat(CaliberCompiler.rules(root))
                .contains("多天、多月的结果也不能相加或平均")
                .doesNotContain("time_dimension");
        // spec156: how the period is written stays in the Cube.
        assertThat(CaliberCompiler.compile(root, "calibers/active.yml", ACTIVE).cube())
                .contains("period:eq:20261001");
    }

    @Test
    void verificationQueriesReadTheDefaultMeasureAtDefaultScope() {
        CaliberList list = CaliberList.parse("calibers/vip.yml", VIP).list();
        CaliberList.Caliber basketball = list.calibers().get(0);
        assertThat(CaliberService.query(list, basketball))
                .containsSubsequence("--measures", "members")
                .containsSubsequence("--dimensions", "caliber,period")
                .doesNotContain("--time-dimension")
                .containsSubsequence("--filter", "province:eq:全国")
                .containsSubsequence("--filter", "channel:eq:全部")
                .containsSubsequence("--filter", "caliber:in:篮球通");
        assertThat(CaliberService.question(list, basketball)).isEqualTo("篮球通各月的主动订购数（省份全国、渠道全部）");
        assertThat(
                        CaliberQueryGate.check(
                                root,
                                Map.of(
                                        "cube",
                                        "vip_metrics",
                                        "measures",
                                        List.of("members"),
                                        "filters",
                                        List.of(
                                                "province:eq:全国",
                                                "channel:eq:全部",
                                                "caliber:in:篮球通"))))
                .isNull();
    }

    /** Lists written before P5 keep the hash their reviewers signed. */
    @Test
    void scenarioHashOfAListWithoutP5FieldsIsUnchanged() throws Exception {
        String old =
                """
                model: vip_m
                name: vip
                scenario:
                  subject: 会员规模
                  time: {column: period_id, grain: month, format: yyyymm}
                  measures:
                    - {column: cnt_zd, name: members, label: 会员数}
                  fixed_scope: {province_name: 全国}
                  use_for: [会员数]
                calibers:
                  - {name: 足球通, where: {vip_type_6: 足球通会员}}
                """;
        CaliberList list = CaliberList.parse("calibers/vip.yml", old).list();
        record OldMeasure(String column, String name, String label, String description) {}
        record OldScenario(
                String subject,
                String description,
                CaliberList.Time time,
                List<OldMeasure> measures,
                Map<String, String> fixedScope,
                List<String> useFor,
                List<String> notFor) {}
        var s = list.scenario();
        Map<String, Object> before = new LinkedHashMap<>();
        before.put("model", list.model());
        before.put("name", list.name());
        before.put(
                "scenario",
                new OldScenario(
                        s.subject(),
                        s.description(),
                        s.time(),
                        s.measures().stream()
                                .map(
                                        m ->
                                                new OldMeasure(
                                                        m.column(),
                                                        m.name(),
                                                        m.label(),
                                                        m.description()))
                                .toList(),
                        s.fixedScope(),
                        s.useFor(),
                        s.notFor()));
        before.put("unrestricted", list.unrestricted());
        assertThat(CaliberReviews.scenarioHash(list))
                .isEqualTo(CaliberSources.sha(new ObjectMapper().writeValueAsString(before)));
        assertThat(CaliberReviews.scenarioHash(CaliberList.parse("v", VIP).list()))
                .isNotEqualTo(CaliberReviews.scenarioHash(list));
    }

    private static List<String> concat(String first, List<String> rest) {
        List<String> out = new java.util.ArrayList<>(List.of(first));
        out.addAll(rest);
        return out;
    }

    private static Map<String, Object> args(List<String> filters, List<String> dimensions) {
        return Map.of(
                "cube",
                "vip_metrics",
                "measures",
                List.of("members"),
                "filters",
                concat("period:eq:202610", filters),
                "dimensions",
                dimensions);
    }

    private void write(String relative, String content) throws Exception {
        Path file = root.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }
}
