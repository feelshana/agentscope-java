package io.agentscope.dataagent.dataset;

import static org.assertj.core.api.Assertions.assertThat;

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

/** spec177: an object without a summary row (咪咕视频包月) is listed part by part, not asked about. */
class RowQueryPartsTest {
    private static final String LIST = "calibers/freq.yml";
    private static final String YAML =
            """
            model: freq
            scenario:
              subject: 付费用户分频率
              time: {column: period_id, grain: month, format: yyyymm}
              measures:
                - {column: uv, name: users, label: 用户数, default: true}
            lookup:
              totals: [全部]
              defaults: {index_name: 付费活跃用户}
            """;

    @TempDir java.nio.file.Path published;

    @BeforeEach
    void publish() throws Exception {
        DetailDeclarationTest.write(
                published,
                "models/freq/metadata.yml",
                """
                name: freq
                columns:
                  - {name: period_id, type: VARCHAR}
                  - {name: client_name, type: VARCHAR}
                  - {name: index_name, type: VARCHAR}
                  - {name: lvl1, type: VARCHAR}
                  - {name: lvl2, type: VARCHAR}
                  - {name: uv, type: BIGINT}
                """);
        DetailDeclarationTest.write(published, LIST, YAML);
        DetailDeclarationTest.write(
                published,
                "dimensions/freq.yml",
                "columns:\n  client_name: {role: condition}\n  index_name: {role: condition}\n"
                        + "  lvl1: {role: condition}\n  lvl2: {role: condition}\n");
        assertThat(CaliberCompiler.sync(published)).isEmpty();
        CaliberList list = CaliberList.parse(LIST, YAML).list();
        List<NameCatalog.Row> rows = new ArrayList<>();
        for (String index : List.of("付费活跃用户", "付费活跃播时用户")) {
            rows.add(row("19001578", "咪咕快游", index, "包月", "全部"));
            rows.add(row("11944223", "咪咕快游", index, "包月", "存量包月"));
            rows.add(row("8516429", "咪咕快游", index, "包月", "新增包月"));
            rows.add(row("22202", "咪咕快游", index, "点播", "全部"));
            rows.add(row("21061626", "咪咕视频", index, "包月", "存量包月"));
            rows.add(row("1656997", "咪咕视频", index, "包月", "新增包月"));
            rows.add(row("3200729", "咪咕视频", index, "点播", "全部"));
        }
        DimensionDictionary dict = DimensionDictionary.read(published, LIST);
        RowCatalogs.store(published, LIST, RowCatalogs.catalog(list, dict, rows), rows);
    }

    private static NameCatalog.Row row(String uv, String... dims) {
        return new NameCatalog.Row("202611", Arrays.asList(dims), List.of(uv));
    }

    private CaliberQueryGate.PreparedQuery ask(String question, List<String> by, String... words) {
        List<Map<String, Object>> scope = new ArrayList<>();
        for (String w : words) scope.add(new HashMap<>(Map.of("mention", w, "value", w)));
        Map<String, Object> args = new HashMap<>();
        args.put("cube", "freq_metrics");
        args.put("measures", List.of("users"));
        args.put("filters", List.of());
        args.put("dimensions", List.of());
        args.put("scope", scope);
        args.put("groupBy", by);
        return CaliberQueryGate.prepare(
                published,
                args,
                LocalDate.of(2026, 12, 26),
                new RowQuery.Asked(question, List.of(), Set.of()),
                (a, gap) -> {});
    }

    private static List<String> filters(Map<String, Object> args) {
        return CaliberList.texts(args.get("filters"));
    }

    @Test
    void aSummaryRowAnswersWhenThereIsOne() {
        var q = ask("咪咕快游包月有多少", List.of(), "咪咕快游", "包月");
        assertThat(q.refusal()).isNull();
        assertThat(filters(q.args())).contains("lvl1_dim:eq:包月", "lvl2_dim:eq:全部");
        assertThat(q.companions()).isEmpty();
    }

    @Test
    void partsAreListedWithoutAskingWhenThereIsNone() {
        var q = ask("咪咕视频包月有多少", List.of(), "咪咕视频", "包月");
        assertThat(q.refusal()).isNull();
        assertThat(filters(q.args())).contains("lvl2_dim:in:存量包月,新增包月");
        assertThat(CaliberList.texts(q.args().get("dimensions"))).containsExactly("lvl2_dim");
        assertThat(String.join("", q.notes()))
                .contains("没有总数行", "不能相加")
                .doesNotContain("请用户说明指哪一个");
    }

    @Test
    void splittingByTheUpperLevelKeepsEveryPart() {
        for (List<String> by : List.of(List.of("lvl1"), List.of("lvl1", "lvl2"))) {
            var q = ask("咪咕视频包月和点播各多少", by, "咪咕视频");
            assertThat(q.refusal()).isNull();
            assertThat(filters(q.args())).contains("lvl1_dim:in:点播,包月", "lvl2_dim:in:全部,存量包月,新增包月");
            assertThat(CaliberList.texts(q.args().get("dimensions")))
                    .containsExactly("lvl1_dim", "lvl2_dim");
        }
        // With summary rows the upper level alone is split into them.
        var whole = ask("咪咕快游包月和点播各多少", List.of("lvl1"), "咪咕快游");
        assertThat(whole.refusal()).isNull();
        assertThat(filters(whole.args())).contains("lvl1_dim:in:包月,点播", "lvl2_dim:eq:全部");
    }

    /** spec178: products with and without a summary row are read by one query each, not asked. */
    @Test
    void everyProductIsListedAtTheLevelItHas() {
        var q = ask("包月的多还是单点的多", List.of("client_name", "lvl1"));
        assertThat(q.refusal()).isNull();
        assertThat(filters(q.args())).contains("lvl2_dim:eq:全部", "index_name_dim:eq:付费活跃用户");
        assertThat(q.companions()).hasSize(1);
        assertThat(filters(q.companions().get(0).args()))
                .contains("client_name_dim:eq:咪咕视频", "lvl1_dim:eq:包月", "lvl2_dim:in:存量包月,新增包月");
    }

    /** The two columns are always set together, so the data does not say which is the upper one. */
    @Test
    void aNameUnderTwoUppersIsAskedAboutEvenWithoutAKnownOrder(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path other) throws Exception {
        LookupFixture.publish(other);
        Map<String, Object> args = new HashMap<>();
        args.put("cube", "vip_metrics");
        args.put("measures", List.of("members"));
        args.put("filters", List.of("said:in:足球"));
        var q =
                CaliberQueryGate.prepare(
                        other,
                        args,
                        LocalDate.of(2026, 12, 11),
                        new RowQuery.Asked("足球会员有多少", List.of(), Set.of()),
                        (a, gap) -> {});
        assertThat(q.companions()).hasSize(1);
        assertThat(String.join("", q.notes())).contains("含义不同").doesNotContain("没有总数行");
    }

    @Test
    void namesMeaningDifferentThingsAreStillAskedAbout() {
        // 存量包月 without a product exists for two products: neither is a part of the other.
        var q = ask("存量包月有多少", List.of(), "存量包月");
        assertThat(String.join("", q.notes())).contains("含义不同");
    }
}
