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

/**
 * Calibers grouped under a product's name: the user naming that product asks for its rows, never
 * for the whole table (咪咕视频活跃用户趋势 read as 4 companies, 2026-12-21).
 */
class RowQueryGroupTest {
    private static final String LIST = "calibers/active.yml";
    private static final String YAML =
            """
            model: active
            scenario:
              subject: 咪咕各产品分场景的活跃用户规模
              business: {name: 咪咕各产品, synonyms: [咪咕视频, 咪咕音乐]}
              audience: {name: 活跃用户, synonyms: [日活]}
              time: {column: day, grain: day, format: yyyymmdd}
              measures:
                - {column: cnt, name: active_user_cnt, label: 活跃用户数, default: true}
            calibers:
              - {name: 咪咕视频全场景, group: 全场景, where: {company: 咪咕视讯, product: 咪咕视频, screen: 全部}}
              - {name: 咪咕音乐全场景, group: 全场景, where: {company: 咪咕音乐, product: 咪咕音乐, screen: 全部}}
              - {name: 咪咕视频小屏, group: 咪咕视频, where: {company: 咪咕视讯, product: 咪咕视频, screen: 小屏}}
              - {name: 咪咕音乐小屏, group: 咪咕音乐, where: {company: 咪咕音乐, product: 咪咕音乐, screen: 小屏}}
            lookup:
              totals: [全部]
            """;

    @TempDir Path published;

    @BeforeEach
    void publish() throws Exception {
        write(
                "models/active/metadata.yml",
                """
                name: active
                columns:
                  - {name: day, type: VARCHAR}
                  - {name: company, type: VARCHAR}
                  - {name: product, type: VARCHAR}
                  - {name: screen, type: VARCHAR}
                  - {name: cnt, type: BIGINT}
                """);
        write(LIST, YAML);
        assertThat(CaliberCompiler.sync(published)).isEmpty();
        CaliberList list = CaliberList.parse(LIST, YAML).list();
        List<NameCatalog.Row> rows = new ArrayList<>();
        // Each company has its own total; no row covers all companies.
        for (String day : List.of("20261216", "20261217")) {
            rows.add(row(day, "2582", "咪咕视讯", "全部", "全部"));
            rows.add(row(day, "2000", "咪咕视讯", "咪咕视频", "全部"));
            rows.add(row(day, "1500", "咪咕视讯", "咪咕视频", "小屏"));
            rows.add(row(day, "1392", "咪咕音乐", "全部", "全部"));
            rows.add(row(day, "1282", "咪咕音乐", "咪咕音乐", "全部"));
            rows.add(row(day, "900", "咪咕音乐", "咪咕音乐", "小屏"));
        }
        RowCatalogs.store(
                published, LIST, RowCatalogs.catalog(list, DimensionDictionary.EMPTY, rows), rows);
    }

    @Test
    void aProductNamingAGroupStillPicksItsRows() {
        for (String value : List.of("咪咕视频", "咪咕视频全场景")) {
            var q = ask("咪咕视频活跃用户趋势", scope("咪咕视频", value));
            assertThat(q.refusal()).isNull();
            assertThat(q.companions()).isEmpty();
            assertThat(CaliberList.texts(q.args().get("filters")))
                    .contains("company_dim:eq:咪咕视讯", "product_dim:eq:咪咕视频", "screen_dim:eq:全部");
            assertThat(String.join("", q.notes())).doesNotContain("「整体」");
        }
    }

    private CaliberQueryGate.PreparedQuery ask(String question, Map<String, Object> args) {
        return CaliberQueryGate.prepare(
                published,
                args,
                LocalDate.of(2026, 12, 18),
                new RowQuery.Asked(question, List.of(), Set.of()),
                (a, gap) -> {});
    }

    private static Map<String, Object> scope(String mention, String value) {
        Map<String, Object> item = new HashMap<>();
        item.put("mention", mention);
        item.put("value", value);
        Map<String, Object> out = new HashMap<>();
        out.put("cube", "active_metrics");
        out.put("measures", List.of("active_user_cnt"));
        out.put("filters", List.of());
        out.put("dimensions", List.of());
        out.put("scope", List.of(item));
        out.put("groupBy", List.of("period"));
        return out;
    }

    private static NameCatalog.Row row(String day, String cnt, String... dims) {
        return new NameCatalog.Row(day, Arrays.asList(dims), List.of(cnt));
    }

    private void write(String path, String text) throws Exception {
        Path file = published.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, text, StandardCharsets.UTF_8);
    }
}
