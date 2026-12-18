package io.agentscope.dataagent.dataset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.agentscope.dataagent.tools.data.PlaybookRun;
import io.agentscope.dataagent.tools.data.ResultTables;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** spec171 P3: analysis playbooks are parsed, checked against facts and followed step by step. */
class PlaybooksTest {

    static final String PLAYBOOK =
            """
            ## 分析思路：活跃用户变化归因
            适用：问活跃用户为什么变化、变化的原因
            步骤：
            1. 省份：活跃用户数按省份拆，找变化最大的省份
               对到：`active_metrics` 的 `province`
            2. 口径：按口径拆，看哪个口径变化最大
               对到：`active_metrics` 的 `users`、`caliber`
            3. 剧集：变化最大的场景下，播放变化最大的剧集
               对到：`play_detail` 的 `pname`、`vvuv`
            4. 其他：看看还有什么
            结论：场景与剧集只能说明同期关联，不能说成因果

            ## Canonical tables
            - 问活跃时查活跃表
            """;

    @TempDir Path published;

    private void publish() throws Exception {
        DetailDeclarationTest.write(
                published, "models/active/metadata.yml", DetailDeclarationTest.ACTIVE_MODEL);
        DetailDeclarationTest.write(published, "calibers/active.yml", DetailDeclarationTest.ACTIVE);
        DetailDeclarationTest.write(
                published, "models/rpt_play/metadata.yml", DetailDeclarationTest.PLAY_MODEL);
        DetailDeclarationTest.write(published, "details/play.yml", DetailDeclarationTest.PLAY);
        CaliberCompiler.sync(published);
        DetailDeclarationTest.write(published, Playbooks.FILE, PLAYBOOK);
    }

    @Test
    void stepsTheirMappingAndTheConclusionAreParsed() {
        List<Playbooks.Playbook> all = Playbooks.parse(PLAYBOOK);
        assertThat(all).hasSize(1);
        Playbooks.Playbook p = all.get(0);
        assertThat(p.title()).isEqualTo("活跃用户变化归因");
        assertThat(p.applies()).startsWith("问活跃用户为什么变化");
        assertThat(p.conclusion()).contains("不能说成因果");
        assertThat(p.steps()).extracting(Playbooks.Step::number).containsExactly(1, 2, 3, 4);
        assertThat(p.steps().get(0).text()).isEqualTo("省份：活跃用户数按省份拆，找变化最大的省份");
        assertThat(p.steps().get(0).refs()).containsExactly("active_metrics", "province");
        assertThat(p.steps().get(3).refs()).isEmpty();
        assertThat(p.text()).doesNotContain("Canonical tables");
        assertThat(Playbooks.find(all, " 分析思路：「活跃用户变化归因」")).isSameAs(p);
    }

    @Test
    void theCheckReportsFactsOfEachNamedElementAndNeverGuesses() throws Exception {
        publish();
        PlaybookCheck.Result r = PlaybookCheck.check(published, Playbooks.read(published).get(0));
        // A dimension the table does not have is reported, not mapped to something similar.
        assertThat(r.steps().get(0).ok()).isFalse();
        assertThat(r.steps().get(0).findings()).anyMatch(f -> f.contains("没有「province」"));
        assertThat(r.steps().get(1).ok()).isTrue();
        assertThat(r.steps().get(1).mapped())
                .extracting(PlaybookCheck.Mapped::kind)
                .containsExactly("汇总指标表", "指标", "维度");
        // An object statistics table carries what it allows.
        PlaybookCheck.Mapped detail = r.steps().get(2).mapped().get(0);
        assertThat(detail.kind()).isEqualTo("对象统计表");
        assertThat(detail.note())
                .contains("run_sql", "dayid 的日期范围", "scene_type_five", "vvuv 不可相加");
        assertThat(r.steps().get(3).findings()).anyMatch(f -> f.contains("没有写对到"));
        assertThat(r.findings()).anyMatch(f -> f.contains("2 张表") && f.contains("同期关联"));
        assertThat(PlaybookCheck.text(r)).contains("第 1 步", "⚠");
        // Model columns are matched to the members that read them, by the Cube's expressions.
        PlaybookCheck.Result columns =
                PlaybookCheck.check(
                        published,
                        Playbooks.parse("## 分析思路：列\n步骤：\n1. 按场景\n   对到：`active` 的 `cnt`、`scene`\n")
                                .get(0));
        assertThat(columns.steps().get(0).mapped())
                .anySatisfy(
                        m ->
                                assertThat(m)
                                        .extracting(
                                                PlaybookCheck.Mapped::kind,
                                                PlaybookCheck.Mapped::name,
                                                PlaybookCheck.Mapped::note)
                                        .containsExactly("指标", "users", "即列 cnt"));
        assertThat(columns.steps().get(0).findings())
                .anyMatch(f -> f.contains("「scene」是 active_metrics 的列") && f.contains("不能按它拆"));
    }

    @Test
    void theCatalogListsTitlesAndTheRulesLeaveThePlaybookOut() throws Exception {
        publish();
        String catalog = CaliberContext.catalog(published);
        assertThat(catalog).contains("# 分析思路", "「活跃用户变化归因」：问活跃用户为什么变化", "open_playbook");
        assertThat(catalog).doesNotContain("找变化最大的省份");
        assertThat(CaliberContext.humanRules(published)).doesNotContain("分析思路");
    }

    @Test
    void stepsAreRecordedOnlyWithThisTurnsResultsOrAReason() throws Exception {
        publish();
        PlaybookRun run = new PlaybookRun();
        ResultTables results = new ResultTables();
        results.addQuery(List.of("caliber", "users"), List.of(List.of("咪咕视频APP", 1L)), "q", true);
        assertThatThrownBy(
                        () ->
                                run.step(
                                        Map.of(
                                                "title",
                                                "活跃用户变化归因",
                                                "step",
                                                1,
                                                "status",
                                                "skipped",
                                                "note",
                                                "x"),
                                        results))
                .hasMessageContaining("open_playbook");
        String opened = run.open(published, Map.of("title", "活跃用户变化归因"));
        assertThat(opened).contains("1. 省份", "平台核对", "[PLAYBOOK_STEPS]", "\"status\":\"pending\"");
        assertThat(run.reminder()).contains("第 1、2、3、4 步没有记录");

        // A skipped step needs its reason; a done step needs this turn's tables.
        assertThatThrownBy(
                        () ->
                                run.step(
                                        Map.of("title", "活跃用户变化归因", "step", 1, "status", "skipped"),
                                        results))
                .hasMessageContaining("原因");
        assertThatThrownBy(
                        () ->
                                run.step(
                                        Map.of(
                                                "title",
                                                "活跃用户变化归因",
                                                "step",
                                                2,
                                                "status",
                                                "done",
                                                "note",
                                                "涨了"),
                                        results))
                .hasMessageContaining("results");
        assertThatThrownBy(
                        () ->
                                run.step(
                                        Map.of(
                                                "title",
                                                "活跃用户变化归因",
                                                "step",
                                                2,
                                                "status",
                                                "done",
                                                "note",
                                                "涨了",
                                                "results",
                                                List.of("c9")),
                                        results))
                .hasMessageContaining("没有结果表 c9");
        assertThatThrownBy(
                        () ->
                                run.step(
                                        Map.of(
                                                "title",
                                                "活跃用户变化归因",
                                                "step",
                                                9,
                                                "status",
                                                "done",
                                                "note",
                                                "x"),
                                        results))
                .hasMessageContaining("没有第 9 步");

        // Out of order is reminded, not refused.
        String second =
                run.step(
                        Map.of(
                                "title",
                                "活跃用户变化归因",
                                "step",
                                "2",
                                "status",
                                "done",
                                "note",
                                "咪咕视频APP 涨得最多",
                                "results",
                                List.of("Q1")),
                        results);
        assertThat(second).contains("第 1 步还没有记录", "[x] 2. 口径", "[ ] 1. 省份");
        String first =
                run.step(
                        Map.of(
                                "title",
                                "活跃用户变化归因",
                                "step",
                                1,
                                "status",
                                "skipped",
                                "note",
                                "这个切片没有省份拆分"),
                        results);
        assertThat(first).contains("[-] 1. 省份", "这个切片没有省份拆分", "\"status\":\"skipped\"");
        assertThat(run.reminder()).contains("第 3、4 步没有记录");
        run.step(Map.of("title", "活跃用户变化归因", "step", 3, "status", "skipped", "note", "无"), results);
        run.step(Map.of("title", "活跃用户变化归因", "step", 4, "status", "skipped", "note", "无"), results);
        assertThat(run.reminder()).isNull();
        assertThatThrownBy(() -> run.open(published, Map.of("title", "会员变化")))
                .hasMessageContaining("「活跃用户变化归因」");
    }
}
