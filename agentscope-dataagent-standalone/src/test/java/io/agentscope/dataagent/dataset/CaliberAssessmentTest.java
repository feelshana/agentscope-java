package io.agentscope.dataagent.dataset;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * spec159: period-split conditions, converted values and the assessment View. The generated SQL
 * is run on H2 (MySQL mode) so statuses and aggregates are checked against data, not text.
 */
class CaliberAssessmentTest {
    @TempDir Path root;

    static final String LIST =
            """
            model: kpi_m
            name: kpi
            scenario:
              subject: 考核月表
              time: {column: monthid, grain: month, format: yyyymm}
              measures:
                - {column: val, name: kpi_value, label: 指标值}
              scope:
                - {column: province, name: area, default: 全国}
            calibers:
              - name: 付费活跃
                where: {index_name: A}
                value: {measure: val, stored: monthly, unit: 万户, scale: 0.0001}
                assess: {owner: 视频, item: 付费活跃, role: main, method: avg, window: {from: 202610, to: 202612}, target: 9, op: ">="}
              - name: 播时用户
                where: {index_name: A2}
                value: {measure: val, stored: monthly, unit: 万户, scale: 0.0001}
                assess: {owner: 视频, item: 付费活跃, role: deduction, main: 付费活跃, method: avg, window: {from: 202610, to: 202612}, target: 30, op: ">="}
              - name: 游戏付费
                where: {index_name: G}
                where_by_period:
                  - {from: 202601, to: 202607, where: {product: 快游}}
                  - {from: 202608, to: 202612, where: {product: 游戏}}
                value: {measure: val, stored: monthly, unit: 万户, scale: 0.0001}
                assess: {owner: 互娱, item: 付费活跃, role: main, method: avg, window: {from: 202601, to: 202612}, target: 5, op: ">="}
              - name: 自制时长
                where: {index_name: S}
                value: {measure: val, stored: monthly, unit: 万小时, scale: 0.0001}
                assess: {owner: 音乐, item: 时长, role: main, method: sum, window: {from: 202601, to: 202612}, target: 50, op: ">="}
              - name: 3D时长
                where: {index_name: D}
                value: {measure: val, stored: ytd_cumulative, unit: 万小时, scale: 0.1}
                assess: {owner: 新空, item: 3D, role: main, method: sum, window: {from: 202601, to: 202612}, target: 20, op: ">="}
              - name: 卡顿率
                where: {index_name: K}
                value: {measure: val, stored: monthly, unit: "%", scale: 100}
                assess: {owner: 视频, item: 质量, role: main, method: latest, window: {from: 202601, to: 202606}, target: 2, op: "<="}
              - name: 峰值
                where: {index_name: P}
                value: {measure: val, stored: monthly, unit: 万, scale: 1}
                assess: {owner: 音乐, item: 峰值, role: main, method: any_reach, window: {from: 202601, to: 202612}, target: 100, op: ">="}
              - name: 健身精品
                where: {index_name: 不存在}
                value: {measure: val, stored: ytd_cumulative, unit: 款, scale: 1}
                assess: {owner: 互娱, item: 科创, role: main, method: latest, window: {from: 202601, to: 202612}, target: 2, op: ">="}
              - name: 明细口径
                where: {index_name: A}
            """;

    /** 2026-12-06: items not sourced from the platform, bound to their mains. */
    static final String OFFLINE =
            """
            offline:
              - {name: 爆款数量, owner: 视频, item: 付费活跃, role: deduction, main: 付费活跃, target: 5部}
              - {name: 创新功能, owner: 视频, item: 科创, role: main, target: 10个}
              - {name: 彩铃功能, owner: 视频, item: 科创, role: deduction, main: 创新功能, target: 其中视频彩铃不少于3个}
            """;

    @BeforeEach
    void model() throws Exception {
        write(
                "models/kpi_m/metadata.yml",
                """
                name: kpi_m
                columns:
                  - {name: monthid, type: VARCHAR}
                  - {name: index_name, type: VARCHAR}
                  - {name: product, type: VARCHAR}
                  - {name: province, type: VARCHAR}
                  - {name: val, type: VARCHAR}
                """);
    }

    @Test
    void periodSegmentsBecomeOneOrTermAndValuesAreConverted() {
        var compiled = CaliberCompiler.compile(root, "calibers/kpi.yml", LIST);

        assertThat(compiled.errors()).isEmpty();
        assertThat(compiled.view())
                .contains(
                        "((monthid BETWEEN '202601' AND '202607' AND product = '快游') OR"
                                + " (monthid BETWEEN '202608' AND '202612' AND product = '游戏'))")
                .contains(
                        "CAST(CAST(NULLIF(TRIM(val), '') AS DECIMAL(38, 6)) * 0.0001 AS DECIMAL(38,"
                                + " 6)) AS caliber_value, '万户' AS caliber_unit")
                // A caliber without a value still has the columns, so the union lines up.
                .contains("CAST(NULL AS DECIMAL(38, 6)) AS caliber_value, '' AS caliber_unit");
        assertThat(compiled.cube())
                .contains("name: unit_value", "MAX(caliber_value)", "name: value_unit");
        // Minutes to 万小时 has no finite decimal, so a scale may be a fraction.
        assertThat(
                        CaliberCompiler.compile(
                                        root,
                                        "calibers/kpi.yml",
                                        LIST.replace("scale: 0.1}", "scale: 1/600000}"))
                                .view())
                .contains("AS DECIMAL(38, 6)) / 600000 AS DECIMAL(38, 6)) AS caliber_value");
        assertThat(errors(LIST.replace("scale: 0.1}", "scale: 1/0}")))
                .anyMatch(e -> e.contains("value.scale"));
        CaliberList list = CaliberList.parse("calibers/kpi.yml", LIST).list();
        assertThat(CaliberCompiler.condition(list, list.calibers().get(2)))
                .isEqualTo("index_name=G；账期 202601–202607：product=快游；账期 202608–202612：product=游戏");
    }

    @Test
    void theDisplayUnitComesWithTheConvertedValue() throws Exception {
        String yaml =
                """
                model: kpi_m
                name: kpi
                scenario:
                  subject: 考核月表
                  time: {column: monthid, grain: month, format: yyyymm}
                  measures:
                    - {column: val, name: kpi_value}
                calibers:
                  - name: 播放时长
                    where: {index_name: A}
                    value: {measure: val, stored: monthly, unit: 万小时, scale: 1/600000}
                """;
        write("calibers/kpi.yml", yaml);
        assertThat(CaliberCompiler.sync(root)).isEmpty();
        java.util.Map<String, Object> args =
                java.util.Map.of(
                        "cube",
                        "kpi_metrics",
                        "measures",
                        List.of("kpi_value"),
                        "dimensions",
                        List.of("caliber", "value_unit"));
        assertThat(CaliberQueryGate.valueWithUnit(root, args).get("measures"))
                .isEqualTo(List.of("unit_value"));
        // Without the unit the stored value is what was asked for.
        var stored = new java.util.HashMap<>(args);
        stored.put("dimensions", List.of("caliber"));
        assertThat(CaliberQueryGate.valueWithUnit(root, stored)).isEqualTo(stored);
    }

    @Test
    void listsWithoutValuesCompileAsBefore() {
        String plain =
                """
                model: kpi_m
                name: kpi
                scenario:
                  subject: 考核月表
                  time: {column: monthid, grain: month, format: yyyymm}
                  measures:
                    - {column: val, name: kpi_value}
                calibers:
                  - {name: 明细口径, where: {index_name: A}}
                """;
        var compiled = CaliberCompiler.compile(root, "calibers/kpi.yml", plain);
        assertThat(compiled.view()).doesNotContain("caliber_value", "caliber_unit", "BETWEEN");
        assertThat(compiled.cube()).doesNotContain("unit_value", "value_unit");
    }

    @Test
    void structuredFieldsAreChecked() {
        assertThat(
                        errors(
                                LIST.replace(
                                        "from: 202608, to: 202612, where: {product: 游戏}",
                                        "from: 202607, to: 202612, where: {product: 游戏}")))
                .anyMatch(e -> e.contains("重叠"));
        assertThat(
                        errors(
                                LIST.replace(
                                        "from: 202608, to: 202612, where: {product: 游戏}",
                                        "from: 202609, to: 202612, where: {product: 游戏}")))
                .anyMatch(e -> e.contains("空档"));
        assertThat(errors(LIST.replace("from: 202601, to: 202607", "from: 2026-01, to: 202607")))
                .anyMatch(e -> e.contains("账期列格式"));
        assertThat(
                        errors(
                                LIST.replace(
                                        "measure: val, stored: monthly, unit: 万小时",
                                        "measure: nope, stored: monthly, unit: 万小时")))
                .anyMatch(e -> e.contains("value.measure nope"));
        assertThat(errors(LIST.replace("role: deduction, main: 付费活跃,", "role: deduction,")))
                .anyMatch(e -> e.contains("main 要写对应主指标"));
        assertThat(errors(LIST.replace("method: any_reach", "method: median")))
                .anyMatch(e -> e.contains("method 只能写"));
        assertThat(errors(LIST.replace("op: \"<=\"", "op: \"<\"")))
                .anyMatch(e -> e.contains("op 只能写"));
        assertThat(
                        errors(
                                LIST.replace(
                                        "stored: ytd_cumulative, unit: 万小时, scale: 0.1}\n"
                                                + "    assess: {owner: 新空, item: 3D, role: main,"
                                                + " method: sum",
                                        "stored: ytd_cumulative, unit: 万小时, scale: 0.1}\n"
                                                + "    assess: {owner: 新空, item: 3D, role: main,"
                                                + " method: avg")))
                .anyMatch(e -> e.contains("不能按 avg"));
        assertThat(
                        errors(
                                LIST.replace(
                                        "stored: monthly, unit: 万, scale: 1",
                                        "stored: daily, unit: 万, scale: 1")))
                .anyMatch(e -> e.contains("value.stored"));
        assertThat(
                        errors(
                                LIST.replace(
                                        "    value: {measure: val, stored: monthly, unit: 万, scale:"
                                                + " 1}\n",
                                        "")))
                .anyMatch(e -> e.contains("写了 assess，还要写 value"));
        assertThat(
                        errors(
                                LIST.replace(
                                        "where: {index_name: G}",
                                        "where: {index_name: G, product: 快游}")))
                .anyMatch(e -> e.contains("同时写在 where 和 where_by_period"));
        // Period segments alone are enough conditions.
        assertThat(errors(LIST.replace("    where: {index_name: G}\n", ""))).isEmpty();
    }

    @Test
    void deductionItemsNameAnAssessedMainIndicator() throws Exception {
        write("calibers/kpi.yml", LIST.replace("main: 付费活跃,", "main: 不存在,"));
        assertThat(CaliberCompiler.sync(root))
                .anyMatch(i -> i.message().contains("扣分项「播时用户」的 main「不存在」"));
        assertThat(Files.exists(root.resolve(CaliberAssessment.VIEW_PATH))).isFalse();
    }

    @Test
    void offlineItemsAreCheckedLikeAssessedCalibers() throws Exception {
        assertThat(CaliberList.parse("calibers/kpi.yml", LIST + OFFLINE).errors()).isEmpty();
        assertThat(
                        CaliberList.parse(
                                        "calibers/kpi.yml",
                                        LIST
                                                + OFFLINE.replace("target: 10个", "")
                                                + "  - {name: 付费活跃, owner: 视频, item: x, role: main,"
                                                + " target: 1}\n")
                                .errors())
                .anyMatch(e -> e.contains("「创新功能」 缺少 target"))
                .anyMatch(e -> e.contains("口径名重复：付费活跃"));
        write("calibers/kpi.yml", LIST + OFFLINE.replace("main: 创新功能", "main: 爆款数量"));
        assertThat(CaliberCompiler.sync(root))
                .anyMatch(i -> i.message().contains("扣分项「彩铃功能」的 main「爆款数量」本身不是主指标"));
        // Copied from the document like assessed calibers.
        CaliberList list = CaliberList.parse("calibers/kpi.yml", LIST + OFFLINE).list();
        assertThat(CaliberDocumentCheck.problems(list, LIST + "5部 10个", java.util.Set.of()))
                .anyMatch(p -> p.contains("线下考核项「彩铃功能」的目标「其中视频彩铃不少于3个」"));
        // 2026-12-06: rows the document registers for this table must all be written.
        String table =
                """
                | 口径名 | 主体 | 考核项 | 角色 | 对应主指标 | 目标 | 登记表 |
                |---|---|---|---|---|---|---|
                | 爆款数量 | 视频 | 付费活跃 | 扣分项 | 付费活跃 | 5部 | `kpi_m` |
                | 新功能 | 视频 | 科创 | 主指标 |  | 10个 | kpi_m |
                | 别表项 | 视频 | 科创 | 主指标 |  | 1个 | other_m |
                """;
        assertThat(CaliberDocumentCheck.offlineRows(table, "kpi_m")).containsExactly("爆款数量", "新功能");
        assertThat(CaliberDocumentCheck.problems(list, LIST + OFFLINE + table, java.util.Set.of()))
                .anyMatch(p -> p.contains("没有写进 offline：新功能") && !p.contains("爆款数量"));
        // 2026-12-14: a draft copied every offline row into one table; rows registered in
        // another table do not belong in this list.
        String elsewhere = table + "| 彩铃功能 | 视频 | 科创 | 扣分项 | 创新功能 | 3个 | other_m |\n";
        assertThat(
                        CaliberDocumentCheck.problems(
                                list, LIST + OFFLINE + elsewhere, java.util.Set.of()))
                .anyMatch(p -> p.contains("登记在其他表") && p.contains("彩铃功能（登记表 other_m）"));
    }

    @Test
    void syncWritesTheAssessmentFilesAndRemovesThemWithTheLastAssessment() throws Exception {
        write("calibers/kpi.yml", LIST);
        assertThat(CaliberCompiler.sync(root)).isEmpty();
        String view = Files.readString(root.resolve(CaliberAssessment.VIEW_PATH));
        String cube = Files.readString(root.resolve(CaliberAssessment.CUBE_PATH));
        assertThat(view)
                .contains("generated_by: calibers\n", "name: assessment_view")
                .doesNotContain("||");
        assertThat(cube)
                .contains("base_object: assessment_view", "name: state", "expression: a_status")
                .contains("non_additive_dimension: caliber");
        assertThat(CaliberCompiler.check(root)).isEmpty();
        assertThat(Files.readString(root.resolve(CaliberCompiler.RULES_FILE)))
                .contains("## 考核结果", "assessment_results")
                // Causes and advice may be inferred, but must be marked as inference.
                .contains("基于数据的推断、需业务验证")
                // A gap is computed by the platform; a state distribution is one grouped query.
                .contains(
                        "用 compute 对考核结果的 actual_value、target_value 求差",
                        "按 owner、state 分组查 item_count",
                        "全部主体合计只按 state 分组查 item_count")
                .doesNotContain("如实说明目前不支持")
                // 2026-12-14: "11月付费活跃用户规模" asks for that month, not the interval result.
                .contains("不用考核结果的区间完成值代替")
                .doesNotContain("原因分析）如实说明目前不支持");
        assertThat(cube).contains("写明是推断、需业务验证");
        assertThat(CaliberAssessment.cubeDescription())
                .contains(
                        "dimensions 加入 owner、state，measures 用 item_count",
                        "不要用 compute 按状态计数",
                        "全部主体合计的状态分布 dimensions 只写 state",
                        "不要数返回的行数")
                .contains("actual_value − target_value")
                .doesNotContain("如实说明不支持");

        // A hand edit is reported; the platform owns these files.
        write(CaliberAssessment.CUBE_PATH, cube.replace("目标值", "目标"));
        assertThat(CaliberCompiler.check(root)).anyMatch(i -> i.message().contains("考核声明不一致"));

        write("calibers/kpi.yml", LIST.replaceAll("(?m)^    assess: .*\\n", ""));
        assertThat(CaliberCompiler.sync(root)).isEmpty();
        assertThat(Files.exists(root.resolve(CaliberAssessment.VIEW_PATH))).isFalse();
        assertThat(Files.exists(root.resolve(CaliberAssessment.CUBE_PATH))).isFalse();
        assertThat(CaliberCompiler.check(root)).isEmpty();
    }

    @Test
    void assessmentFieldsChangeTheReviewedHash() {
        CaliberList before = CaliberList.parse("calibers/kpi.yml", LIST).list();
        CaliberList after =
                CaliberList.parse("calibers/kpi.yml", LIST.replace("target: 9,", "target: 10,"))
                        .list();
        assertThat(CaliberSources.hash(after.calibers().get(0)))
                .isNotEqualTo(CaliberSources.hash(before.calibers().get(0)));
        assertThat(CaliberSources.hash(after.calibers().get(8)))
                .isEqualTo(CaliberSources.hash(before.calibers().get(8)));
    }

    /** Acceptance 7: both directions, four methods, both stored forms and incomplete windows. */
    @Test
    void generatedSqlComputesValuesAndStatusesOnData() throws Exception {
        write("calibers/kpi.yml", LIST + OFFLINE);
        assertThat(CaliberCompiler.sync(root)).isEmpty();
        Map<String, Object> view =
                CaliberList.map(
                        new com.fasterxml.jackson.databind.ObjectMapper(
                                        new com.fasterxml.jackson.dataformat.yaml.YAMLFactory())
                                .readValue(
                                        root.resolve(CaliberAssessment.VIEW_PATH).toFile(),
                                        Object.class));
        String statement = (String) view.get("statement");

        try (Connection db =
                        DriverManager.getConnection(
                                "jdbc:h2:mem:assess;MODE=MySQL;DATABASE_TO_LOWER=TRUE");
                Statement st = db.createStatement()) {
            st.execute(
                    "CREATE TABLE kpi_m (monthid VARCHAR(6), index_name VARCHAR(20),"
                            + " product VARCHAR(20), province VARCHAR(20), val VARCHAR(20))");
            for (int m = 1; m <= 11; m++) {
                String month = String.format("2026%02d", m);
                // 付费活跃: 10 万户 a month (stored in 户), and a province row that must not count.
                insert(st, month, "A", "", "全国", "100000");
                insert(st, month, "A", "", "江苏", "900000");
                insert(st, month, "A2", "", "全国", "200000");
                // The product value is renamed from 202608.
                insert(st, month, "G", m <= 7 ? "快游" : "游戏", "全国", m <= 7 ? "40000" : "80000");
                insert(st, month, "G", m <= 7 ? "游戏" : "快游", "全国", "990000");
                insert(st, month, "S", "", "全国", "60000");
                insert(st, month, "D", "", "全国", String.valueOf(m * 20));
                insert(st, month, "K", "", "全国", String.valueOf(m <= 5 ? "0.01" : "0.03"));
                insert(st, month, "P", "", "全国", m == 4 ? "120" : "50");
            }
            Map<String, Map<String, Object>> rows = new LinkedHashMap<>();
            try (ResultSet rs = st.executeQuery(statement)) {
                while (rs.next()) {
                    Map<String, Object> r = new LinkedHashMap<>();
                    for (String c :
                            List.of(
                                    "a_actual",
                                    "a_status",
                                    "a_present",
                                    "a_available",
                                    "a_window_periods",
                                    "a_last_period",
                                    "a_completion",
                                    "a_item_role",
                                    "a_main",
                                    "a_main_group",
                                    "a_target_text",
                                    "a_method",
                                    "a_unit")) r.put(c, rs.getObject(c));
                    rows.put(rs.getString("a_caliber"), r);
                }
            }
            assertThat(rows).hasSize(11);
            // Offline items: listed with their mains, never any data, target as written.
            assertThat(rows.get("爆款数量").get("a_status")).isEqualTo("平台无数据");
            assertThat(rows.get("爆款数量").get("a_main_group")).isEqualTo("付费活跃");
            assertThat(rows.get("爆款数量").get("a_target_text")).isEqualTo("5部");
            assertThat(rows.get("爆款数量").get("a_actual")).isNull();
            assertThat(rows.get("创新功能").get("a_item_role")).isEqualTo("主指标");
            assertThat(rows.get("彩铃功能").get("a_main_group")).isEqualTo("创新功能");
            assertThat(rows.get("彩铃功能").get("a_method")).isEqualTo("不由平台统计（线下填报）");
            assertThat(rows.get("付费活跃").get("a_target_text")).isEqualTo("9万户");
            // avg over Q4 with two of three months in: 10 万户 against >= 9.
            assertRow(rows.get("付费活跃"), "10", "进行中·暂达标", 2, 2, 3);
            assertThat(rows.get("付费活跃").get("a_item_role")).isEqualTo("主指标");
            assertRow(rows.get("播时用户"), "20", "进行中·暂未达标", 2, 2, 3);
            assertThat(rows.get("播时用户").get("a_main")).isEqualTo("付费活跃");
            // A deduction is grouped under its main; a main is its own group.
            assertThat(rows.get("播时用户").get("a_main_group")).isEqualTo("付费活跃");
            assertThat(rows.get("付费活跃").get("a_main_group")).isEqualTo("付费活跃");
            // (7 x 4 + 4 x 8) / 11 万户; every month found under its period's product name.
            assertThat(decimal(rows.get("游戏付费").get("a_actual")))
                    .isEqualByComparingTo(
                            new BigDecimal("60")
                                    .divide(
                                            new BigDecimal("11"),
                                            6,
                                            java.math.RoundingMode.HALF_UP));
            assertThat(((Number) rows.get("游戏付费").get("a_present")).intValue()).isEqualTo(11);
            // Monthly values add up: 11 x 6 = 66 >= 50 before the year ends.
            assertRow(rows.get("自制时长"), "66", "已达标", 11, 11, 12);
            // A year-to-date value is read from its latest month: 220 x 0.1 = 22.
            assertRow(rows.get("3D时长"), "22", "已达标", 11, 11, 12);
            assertThat(rows.get("3D时长").get("a_last_period")).isEqualTo("202611");
            // latest with <=: June is 3% against <= 2% over a finished window.
            assertRow(rows.get("卡顿率"), "3", "未达标", 6, 6, 6);
            assertThat(rows.get("卡顿率").get("a_completion")).isNull();
            assertThat(rows.get("卡顿率").get("a_unit")).isEqualTo("%");
            // any_reach: April reached 120.
            assertRow(rows.get("峰值"), "120", "已达标", 11, 11, 12);
            // Never a row in the table: the data is not sourced from the platform.
            assertThat(rows.get("健身精品").get("a_status")).isEqualTo("平台无数据");
            assertThat(rows.get("健身精品").get("a_actual")).isNull();
            // A row outside the window only: the platform has the data, the window has none.
            insert(st, "202512", "不存在", "", "全国", "1");
            try (ResultSet rs = st.executeQuery(statement)) {
                while (rs.next())
                    if ("健身精品".equals(rs.getString("a_caliber")))
                        assertThat(rs.getString("a_status")).isEqualTo("无数据");
            }
            assertThat(decimal(rows.get("付费活跃").get("a_completion")))
                    .isGreaterThan(new BigDecimal("1.1"));
        }
    }

    private static void assertRow(
            Map<String, Object> row,
            String actual,
            String status,
            int present,
            int available,
            int window) {
        assertThat(decimal(row.get("a_actual"))).isEqualByComparingTo(new BigDecimal(actual));
        assertThat(row.get("a_status")).isEqualTo(status);
        assertThat(((Number) row.get("a_present")).intValue()).isEqualTo(present);
        assertThat(((Number) row.get("a_available")).intValue()).isEqualTo(available);
        assertThat(((Number) row.get("a_window_periods")).intValue()).isEqualTo(window);
    }

    private static BigDecimal decimal(Object value) {
        return new BigDecimal(String.valueOf(value));
    }

    private static void insert(
            Statement st, String month, String index, String product, String province, String val)
            throws Exception {
        st.execute(
                "INSERT INTO kpi_m VALUES ('"
                        + month
                        + "', '"
                        + index
                        + "', '"
                        + product
                        + "', '"
                        + province
                        + "', '"
                        + val
                        + "')");
    }

    private static List<String> errors(String yaml) {
        return CaliberList.parse("calibers/kpi.yml", yaml).errors();
    }

    private void write(String relative, String content) throws Exception {
        Path file = root.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }
}
