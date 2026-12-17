package io.agentscope.dataagent.dataset;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** spec160 (ADR0161): detail declarations, their generated entry and the publish checks. */
public class DetailDeclarationTest {
    @TempDir Path home;

    public static final String PLAY_MODEL =
            """
            name: rpt_play
            table_reference: {schema: hhweb, table: rpt_play}
            columns:
              - {name: dayid, type: DATE}
              - {name: province_name, type: VARCHAR}
              - {name: play_type, type: VARCHAR}
              - {name: scene_type_five, type: VARCHAR}
              - {name: pid, type: VARCHAR}
              - {name: pname, type: VARCHAR}
              - {name: vv, type: BIGINT}
              - {name: vvuv, type: BIGINT}
            """;

    public static final String PLAY =
            """
            model: rpt_play
            entry: play_detail
            subject: 内容播放
            description: 按日、按场景统计每个剧集壳的播放
            fixed:
              province_name: 全国
              play_type: 整体
            columns: [dayid, scene_type_five, pid, pname, vv, vvuv]
            time: {column: dayid, format: date, latest_lag_days: 2}
            grain: [dayid, scene_type_five, pid]
            scope:
              - {column: scene_type_five, default: 咪咕视频APP}
            non_additive: [vvuv]
            routes:
              - {ask: [剧集播放, 哪些内容播放降了], note: 活跃“咪咕视频APP”对应 scene_type_five='咪咕视频APP'}
            """;

    public static final String ACTIVE_MODEL =
            "name: active\n"
                    + "columns:\n"
                    + "  - {name: cnt, type: BIGINT}\n"
                    + "  - {name: scene, type: VARCHAR}\n";
    public static final String ACTIVE =
            """
            model: active
            name: active
            scenario:
              subject: 活跃用户
              measures:
                - {column: cnt, name: users}
            calibers:
              - {name: 咪咕视频APP, where: {scene: 咪咕视频APP}}
            """;

    @Test
    void parsesAndGeneratesAnEntryWithTheFixedConditionsWrittenIn() throws Exception {
        write(home, "models/rpt_play/metadata.yml", PLAY_MODEL);
        DetailDeclaration.Compiled c = DetailDeclaration.compile(home, "details/play.yml", PLAY);

        assertThat(c.errors()).isEmpty();
        assertThat(c.viewPath()).isEqualTo("views/play_detail/metadata.yml");
        assertThat(DetailDeclaration.statement(c.declaration()))
                .isEqualTo(
                        "SELECT dayid, scene_type_five, pid, pname, vv, vvuv\n"
                                + "FROM rpt_play\n"
                                + "WHERE province_name = '全国'\n"
                                + "  AND play_type = '整体'");
        assertThat(c.view()).contains("generated_by: details/play.yml", "name: play_detail");
        assertThat(DetailDeclaration.latest(c.declaration().time(), LocalDate.of(2026, 12, 8)))
                .isEqualTo("2026-12-06");
        assertThat(DetailDeclaration.sampleSql(c.declaration(), LocalDate.of(2026, 12, 8)))
                .isEqualTo(
                        "SELECT dayid, scene_type_five, pid, pname, vv, vvuv FROM play_detail WHERE"
                                + " scene_type_five = '咪咕视频APP' AND dayid = '2026-12-06' LIMIT 20");
    }

    @Test
    void theGeneratedEntryTakesTheDeclaredTimeColumnForTheTimeGate() throws Exception {
        // 2026-12-14: without it the gate called the entry unconfigured and refused every query.
        write(home, "models/rpt_play/metadata.yml", PLAY_MODEL);
        write(home, "details/play.yml", PLAY);
        assertThat(AssetReviewStore.detailTimeColumns(home))
                .isEqualTo(java.util.Map.of("play_detail", java.util.List.of("dayid")));
    }

    @Test
    void rejectsDeclarationsThatDoNotHoldTogether() throws Exception {
        write(home, "models/rpt_play/metadata.yml", PLAY_MODEL);
        String broken =
                PLAY.replace("grain: [dayid, scene_type_five, pid]", "grain: [dayid, nope]")
                                .replace("columns: [dayid,", "columns: [province_name, dayid,")
                        + "extra: 1\n";
        var parsed = DetailDeclaration.parse("details/play.yml", broken);
        assertThat(parsed.errors())
                .anySatisfy(e -> assertThat(e).contains("grain 中的 nope 不在 columns 中"))
                .anySatisfy(e -> assertThat(e).contains("固定条件列 province_name 不要再列进 columns"))
                .anySatisfy(e -> assertThat(e).contains("不认识 extra"));
        assertThat(
                        DetailDeclaration.compile(
                                        home,
                                        "details/play.yml",
                                        PLAY.replace("pname, vv", "pname, missing_col, vv"))
                                .errors())
                .anySatisfy(e -> assertThat(e).contains("列 missing_col 不在模型 rpt_play 中"));
        assertThat(DetailDeclaration.parse("details/play.yml", "model: rpt_play\n").errors())
                .anySatisfy(e -> assertThat(e).contains("subject"))
                .anySatisfy(e -> assertThat(e).contains("time"));
    }

    @Test
    void syncGeneratesTheEntryAndTheSelectionRulesListBothKinds() throws Exception {
        write(home, "models/rpt_play/metadata.yml", PLAY_MODEL);
        write(home, "models/active/metadata.yml", ACTIVE_MODEL);
        write(home, "calibers/active.yml", ACTIVE);
        write(home, "details/play.yml", PLAY);

        assertThat(CaliberCompiler.sync(home)).isEmpty();

        assertThat(home.resolve("views/play_detail/metadata.yml")).exists();
        assertThat(CaliberCompiler.check(home)).isEmpty();
        String rules = Files.readString(home.resolve(CaliberCompiler.RULES_FILE));
        assertThat(rules)
                .contains("## 对象统计表", "| 内容播放 | play_detail |", "scene_type_five（没说时取 咪咕视频APP）")
                .contains("剧集播放、哪些内容播放降了 | 内容播放（对象统计表，run_sql 查 play_detail）")
                .contains("汇总指标表只用 query_cube；对象统计表只对它的查询入口（play_detail）用 run_sql")
                .doesNotContain("任何问题都只用 query_cube");

        // Hand edits of the entry are caught; deleting the declaration removes it.
        write(
                home,
                "views/play_detail/metadata.yml",
                Files.readString(home.resolve("views/play_detail/metadata.yml"))
                        .replace("整体", "x"));
        assertThat(CaliberCompiler.check(home))
                .anySatisfy(i -> assertThat(i.message()).contains("与明细声明 details/play.yml 不一致"));
        Files.delete(home.resolve("details/play.yml"));
        CaliberCompiler.sync(home);
        assertThat(home.resolve("views/play_detail")).doesNotExist();
    }

    @Test
    void ruleConditionGuardCoversTheDeclarationsColumns() throws Exception {
        write(home, "models/rpt_play/metadata.yml", PLAY_MODEL);
        write(home, "details/play.yml", PLAY);
        assertThat(CaliberCompiler.conditionLines(home, "问剧集时 scene_type_five = '咪咕视频APP'"))
                .hasSize(1);
        assertThat(CaliberCompiler.conditionLines(home, "问剧集时用 `play_detail` 按名称模糊匹配")).isEmpty();
    }

    @Test
    void coverageNeedsACaliberTableAndOneKindPerTable() throws Exception {
        write(home, "models/rpt_play/metadata.yml", PLAY_MODEL);
        write(home, "details/play.yml", PLAY);
        CaliberCompiler.sync(home);
        assertThat(CaliberReviews.coverage(home))
                .anySatisfy(i -> assertThat(i.message()).contains("至少要有一张汇总指标表"));

        write(home, "models/active/metadata.yml", ACTIVE_MODEL);
        write(home, "calibers/active.yml", ACTIVE);
        CaliberCompiler.sync(home);
        assertThat(CaliberReviews.coverage(home)).isEmpty();

        write(
                home,
                "calibers/play.yml",
                "model: rpt_play\nname: play\nscenario:\n  subject: 播放\n  measures:\n"
                        + "    - {column: vv, name: plays}\ncalibers:\n"
                        + "  - {name: 全部, where: {play_type: 整体}}\n");
        assertThat(CaliberReviews.coverage(home))
                .anySatisfy(i -> assertThat(i.message()).contains("同时有口径清单和明细声明"));
    }

    @Test
    void anUnverifiedDeclarationBlocksTheReleaseAndAVerifiedOneShips() throws Exception {
        Path draft = home.resolve("draft");
        Path staging = home.resolve("staging");
        Path published = home.resolve("published");
        for (Path p : new Path[] {draft, staging, published}) {
            write(p, "models/rpt_play/metadata.yml", PLAY_MODEL);
            Files.createDirectories(p);
        }
        for (Path p : new Path[] {draft, staging}) {
            write(p, "details/play.yml", PLAY);
            CaliberCompiler.sync(p);
        }

        var blocked = CaliberReviews.stage(draft, staging, published, true);
        assertThat(blocked)
                .anySatisfy(i -> assertThat(i.message()).contains("明细声明 details/play.yml", "待核查"));
        assertThat(staging.resolve("details/play.yml")).doesNotExist();
        assertThat(staging.resolve("views/play_detail")).doesNotExist();

        // Reviewed and verified on the current content: it ships.
        String hash = DetailDeclaration.hash(PLAY);
        Map<String, CaliberReviews.ListReview> reviews = new TreeMap<>();
        Map<String, CaliberReviews.RowReview> rows = new TreeMap<>();
        rows.put(
                DetailDeclaration.ITEM,
                new CaliberReviews.RowReview(hash, "u", "t", hash, "u", "t", null));
        reviews.put(
                "details/play.yml",
                new CaliberReviews.ListReview(null, null, null, rows, new TreeMap<>()));
        CaliberReviews.write(draft, reviews);
        write(staging, "details/play.yml", PLAY);
        CaliberCompiler.sync(staging);

        assertThat(CaliberReviews.stage(draft, staging, published, true)).isEmpty();
        assertThat(staging.resolve("views/play_detail/metadata.yml")).exists();
        assertThat(DetailDeclaration.status(reviews.get("details/play.yml"), PLAY + "# edited\n"))
                .isEqualTo(CaliberReviews.REVIEW_PENDING);
    }

    public static void write(Path root, String relative, String content) throws Exception {
        Path file = root.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }
}
