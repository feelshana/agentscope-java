package io.agentscope.dataagent.dataset;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * spec155: question routes in a caliber list send a wording to one table and its measures. They
 * are rendered first in the selection rules and in the Cube, conflicting routes block publishing,
 * and drafted routes copy their documents.
 */
class CaliberRoutesTest {
    @TempDir Path root;

    static final String ROUTES =
            """
              routes:
                - ask: [会员活跃, 会员活跃度, 会员入端]
                  measures: [cnt_zd, order_count_all_scene]
                  note: 两项并列展示，不相加
            """;

    static final String VIP =
            CaliberSelectionTest.VIP
                    .replace(
                            "    - {column: cnt_xz, name: new_members, label: 新增数}\n",
                            "    - {column: cnt_xz, name: new_members, label: 新增数}\n"
                                    + "    - {column: cnt_zd_qcj, name: order_count_all_scene,"
                                    + " label: cnt_zd_qcj, description: 含义文档未定义，待业务确认}\n")
                    .replace("  not_for: [活跃用户]\n", "  not_for: [活跃用户]\n" + ROUTES)
                    .replace(
                            "- {name: 篮球通, where: {vip_type_6: 篮球通会员}}",
                            "- {name: 篮球通, where: {vip_type_6: 篮球通会员}, synonyms: [NBA会员]}");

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
                  - {name: cnt_zd_qcj, type: BIGINT}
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

    @Test
    void routesResolveMeasuresByNameOrColumnAndRejectUnknownNames() {
        var parsed = CaliberList.parse("calibers/vip.yml", VIP);
        assertThat(parsed.errors()).isEmpty();
        var route = parsed.list().scenario().routes().get(0);
        assertThat(route.ask()).containsExactly("会员活跃", "会员活跃度", "会员入端");
        // A column resolves to the measure's name, which the Cube query uses.
        assertThat(route.measures()).containsExactly("members", "order_count_all_scene");

        assertThat(
                        CaliberList.parse(
                                        "calibers/vip.yml",
                                        VIP.replace(
                                                "measures: [cnt_zd, order_count_all_scene]",
                                                "measures: [默认指标]\n      calibers: [NBA通]"))
                                .errors())
                .anyMatch(e -> e.contains("指标「默认指标」不在本清单的 measures 中") && e.contains("写成具体的指标名"))
                .anyMatch(e -> e.contains("口径「NBA通」不在本清单的 calibers 中") && e.contains("篮球通、足球通"));
        assertThat(
                        CaliberList.parse(
                                        "calibers/vip.yml",
                                        VIP.replace("- ask: [会员活跃, 会员活跃度, 会员入端]", "- note: 缺问法"))
                                .errors())
                .anyMatch(e -> e.contains("缺少 ask"));
        // A caliber is named by its wording too.
        assertThat(
                        CaliberList.parse(
                                        "calibers/vip.yml",
                                        VIP.replace("note: 两项并列展示，不相加", "calibers: [NBA会员]"))
                                .list()
                                .scenario()
                                .routes()
                                .get(0)
                                .calibers())
                .containsExactly("篮球通");
    }

    @Test
    void routesComeFirstInTheSelectionRulesAndInTheCube() throws Exception {
        write("calibers/vip.yml", VIP);
        write("calibers/active.yml", CaliberSelectionTest.ACTIVE);
        assertThat(CaliberCompiler.sync(root)).isEmpty();
        String rules = Files.readString(root.resolve(CaliberCompiler.RULES_FILE));
        assertThat(rules.indexOf("## 问题路由")).isLessThan(rules.indexOf("## Canonical tables"));
        assertThat(rules)
                .contains(
                        "| 会员活跃、会员活跃度、会员入端 | 咪咕视频会员规模（vip_metrics） |"
                                + " members（主动订购数，默认）、order_count_all_scene（cnt_zd_qcj） |"
                                + " 按用户说的口径 | 两项并列展示，不相加 |")
                .contains("order_count_all_scene（cnt_zd_qcj）（含义待确认）")
                .contains("篮球通（也叫NBA会员）、足球通")
                .contains("先看“问题路由”");
        assertThat(
                        CaliberCompiler.compile(root, "calibers/vip.yml", VIP)
                                .cube()
                                .replaceAll("\\s+", " "))
                .contains("问题路由：用户说“会员活跃”“会员活跃度”“会员入端”时一次查询并列展示 members、order_count_all_scene");
        assertThat(CaliberCompiler.check(root)).isEmpty();
    }

    @Test
    void conflictingRoutesBlockPublishing() throws Exception {
        write("calibers/vip.yml", VIP.replace("not_for: [活跃用户]", "not_for: [活跃用户, 会员活跃等非规模问题]"));
        write(
                "calibers/active.yml",
                CaliberSelectionTest.ACTIVE.replace(
                        "calibers:",
                        "  routes:\n    - {ask: [会员入端], measures: [dau_total]}\n"
                                + "    - {ask: [日活趋势], measures: [dau]}\n"
                                + "    - {ask: [日活趋势]}\ncalibers:"));
        CaliberCompiler.sync(root);
        var conflicts = CaliberCompiler.routeConflicts(root);
        assertThat(conflicts.get("calibers/vip.yml"))
                .anyMatch(p -> p.contains("问法「会员活跃」路由到本表，但本表“不适用”写着“会员活跃等非规模问题”"))
                .anyMatch(p -> p.contains("问法「会员入端」同时路由到多张表"));
        assertThat(conflicts.get("calibers/active.yml"))
                .anyMatch(p -> p.contains("同时路由到多张表（咪咕视频活跃用户、咪咕视频会员规模）"))
                .anyMatch(p -> p.contains("问法「日活趋势」在本表的问题路由里写了不止一次"));
        assertThat(CaliberCompiler.check(root))
                .anyMatch(i -> i.severity().equals("error") && i.message().contains("同时路由到多张表"));
    }

    @Test
    void routesChangeTheScenarioHashOnlyWhenWritten() {
        var without = CaliberList.parse("calibers/vip.yml", CaliberSelectionTest.VIP).list();
        var with =
                CaliberList.parse(
                                "calibers/vip.yml",
                                CaliberSelectionTest.VIP.replace(
                                        "  not_for: [活跃用户]\n",
                                        "  not_for: [活跃用户]\n  routes:\n    - {ask: [会员入端]}\n"))
                        .list();
        assertThat(CaliberReviews.scenarioHash(with))
                .isNotEqualTo(CaliberReviews.scenarioHash(without));
        assertThat(CaliberReviews.scenarioHash(without))
                .isEqualTo(
                        CaliberReviews.scenarioHash(
                                CaliberList.parse(
                                                "calibers/vip.yml",
                                                CaliberSelectionTest.VIP.replace(
                                                        "  not_for: [活跃用户]\n",
                                                        "  not_for: [活跃用户]\n  routes: []\n"))
                                        .list()));
    }

    @Test
    void draftedRoutesCopyTheirDocuments() {
        var list = CaliberList.parse("calibers/vip.yml", VIP).list();
        String doc = "适用模型：`vip_m`。主动订购数，会员数、用户数。业务：咪咕视频、视频。统计对象：会员、会员数、订购用户。新增数。";
        assertThat(CaliberDocumentCheck.problems(list, doc, Set.of()))
                .anyMatch(p -> p.contains("问题路由的问法「会员入端」"));
        assertThat(CaliberDocumentCheck.problems(list, doc + "问会员活跃、会员活跃度、会员入端时……", Set.of()))
                .noneMatch(p -> p.contains("问题路由"));
    }

    /** 2026-12-03: a caliber leaving out a column every sibling conditions on is a hint. */
    @Test
    void aCaliberMissingAColumnItsSiblingsUseIsHinted() throws Exception {
        String gap =
                CaliberSelectionTest.VIP.replace(
                        "  - {name: 足球通, where: {vip_type_6: 足球通会员}}",
                        "  - {name: 足球通, where: {vip_type_6: 足球通会员}}\n"
                                + "  - {name: 篮球会员, where: {province_name: 全国}}");
        var list = CaliberList.parse("calibers/vip.yml", gap).list();
        assertThat(CaliberCompiler.conditionGaps(list))
                .singleElement()
                .satisfies(m -> assertThat(m).contains("口径「篮球会员」没有写 vip_type_6 的条件", "不加条件请写“不限”"));
        assertThat(
                        CaliberCompiler.conditionGaps(
                                CaliberList.parse("calibers/vip.yml", CaliberSelectionTest.VIP)
                                        .list()))
                .isEmpty();
        write("calibers/vip.yml", gap.replace("province_name: 全国", "vip_type_6: 不限"));
        assertThat(CaliberCompiler.ruleWarnings(root)).noneMatch(i -> i.message().contains("没有写"));
    }

    private void write(String relative, String content) throws Exception {
        Path file = root.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }
}
