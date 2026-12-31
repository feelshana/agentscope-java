package io.agentscope.dataagent.dataset;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The calls of "音乐行为活跃情况分析" that were refused until the turn ran out of steps. */
class PlanPeriodRangeTest {
    private static final String LIST = "calibers/music_scene.yml";
    private static final String YAML =
            """
            model: music_scene
            scenario:
              subject: 行为活跃用户数
              audience: {name: 行为活跃用户}
              time: {column: day, grain: day, format: yyyymmdd}
              measures:
                - {column: uv, name: music_day_behavior_uv, label: 当日行为活跃用户数, default: true}
              scope:
                - {column: scene_1, name: scene_1_dim, label: 场景一级分类, total: 整体, default: 整体}
                - {column: scene_2, name: scene_2_dim, label: 场景二级分类, total: 整体, default: 整体}
            lookup: {totals: [整体]}
            """;

    @TempDir Path published;

    @BeforeEach
    void publish() throws Exception {
        Files.createDirectories(published.resolve("models/music_scene"));
        Files.createDirectories(published.resolve("calibers"));
        Files.writeString(
                published.resolve("models/music_scene/metadata.yml"),
                """
                name: music_scene
                columns:
                  - {name: day, type: VARCHAR}
                  - {name: scene_1, type: VARCHAR}
                  - {name: scene_2, type: VARCHAR}
                  - {name: uv, type: BIGINT}
                """);
        Files.writeString(published.resolve(LIST), YAML);
        assertThat(CaliberCompiler.sync(published)).isEmpty();
        CaliberList list = CaliberList.parse(LIST, YAML).list();
        List<NameCatalog.Row> rows = new ArrayList<>();
        for (String day : List.of("20261228", "20261229")) {
            rows.add(new NameCatalog.Row(day, List.of("整体", "整体"), List.of("11669455")));
            rows.add(new NameCatalog.Row(day, List.of("手机APP", "整体"), List.of("10562399")));
            rows.add(new NameCatalog.Row(day, List.of("智能硬件", "整体"), List.of("1010545")));
        }
        RowCatalogs.store(
                published, LIST, RowCatalogs.catalog(list, DimensionDictionary.EMPTY, rows), rows);
    }

    @Test
    void novemberByDay() {
        var q = ask(Map.of("groupBy", List.of("period"), "analysis", "趋势"));
        assertThat(q.refusal()).isNull();
        assertThat(CaliberList.texts(q.args().get("dimensions"))).containsExactly("period");
        assertThat(CaliberList.texts(q.args().get("filters")))
                .contains("period:gte:20261101", "period:lte:20261130", "scene_1_dim:eq:整体");
    }

    @Test
    void novemberByDayAndSceneHoweverTheSplitIsWritten() {
        List<String> split = List.of("period", "场景一级分类");
        for (Map<String, Object> plan :
                List.<Map<String, Object>>of(
                        Map.of("groupBy", split, "analysis", "对比"),
                        Map.of("groupBy", split, "dimensions", split, "analysis", "对比"),
                        Map.of("dimensions", split))) {
            var q = ask(plan);
            assertThat(q.refusal()).isNull();
            assertThat(CaliberList.texts(q.args().get("dimensions")))
                    .containsExactlyInAnyOrder("period", "scene_1_dim");
            assertThat(q.args()).doesNotContainKeys("groupBy", "analysis");
        }
    }

    @Test
    void novemberBySceneAloneStaysRefusedAndSaysWhatToAdd() {
        assertThat(ask(Map.of("groupBy", List.of("场景一级分类"), "analysis", "对比")).refusal())
                .contains("groupBy 中加入 period")
                .doesNotContain("dimensions");
    }

    private CaliberQueryGate.PreparedQuery ask(Map<String, Object> plan) {
        Map<String, Object> args = new LinkedHashMap<>(plan);
        args.put("cube", "music_scene_metrics");
        args.put("measures", List.of("music_day_behavior_uv"));
        args.put("filters", List.of("period:gte:20261101", "period:lte:20261130"));
        return CaliberQueryGate.prepare(
                published,
                args,
                LocalDate.of(2026, 12, 31),
                new RowQuery.Asked("音乐行为活跃情况分析", List.of(), Set.of()),
                (a, gap) -> {});
    }
}
