package io.agentscope.dataagent.dataset;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.dataagent.dataset.NameCatalog.Cell;
import io.agentscope.dataagent.dataset.NameCatalog.Location;
import io.agentscope.dataagent.dataset.NameCatalog.Pin;
import io.agentscope.dataagent.dataset.NameCatalog.Row;
import io.agentscope.dataagent.dataset.NameCatalog.Shape;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** spec170: a column crossing the others is stored apart without changing any answer. */
class NameCatalogFactoredTest {

    private static final Set<String> ALL = Set.of("全部");
    private static final Shape SHAPE =
            new Shape(
                    List.of("screen", "c1", "c2", "c3", "province"),
                    Map.of(
                            "screen",
                            ALL,
                            "c1",
                            ALL,
                            "c2",
                            ALL,
                            "c3",
                            ALL,
                            "province",
                            Set.of("全国")),
                    List.of("users"));
    private static final List<String> PROVINCES = List.of("全国", "北京", "上海", "广东", "四川");

    /** Every combination for the whole country and each province, with a few exceptions. */
    private static List<Row> rows() {
        String[][] combos = {
            {"100", "全部", "全部", "全部", "全部"},
            {"30", "大屏", "全部", "全部", "全部"},
            {"60", "全部", "标准", "全部", "全部"},
            {"50", "全部", "标准", "黄金", "全部"},
            {"50", "全部", "标准", "黄金", "黄金"},
            {"20", "全部", "赛事", "全部", "全部"},
            {"9", "全部", "赛事", "球类", "全部"},
            {"8", "全部", "赛事", "球类", "足球"},
            {"2", "全部", "公网", "标准", "全部"},
            {"1", "全部", "公网", "足球", "全部"},
            {"6", "大屏", "标准", "黄金", "全部"},
            {"7", "小屏", "北京", "全部", "全部"}
        };
        List<Row> out = new ArrayList<>();
        for (String[] c : combos)
            for (int p = 0; p < PROVINCES.size(); p++) {
                // 公网 only for the country; 小屏·北京 only in two provinces, never as a whole.
                if (c[2].equals("公网") && p > 0) continue;
                if (c[2].equals("北京") && (p == 0 || p > 2)) continue;
                int users = Integer.parseInt(c[0]) * (p + 1);
                out.add(
                        new Row(
                                "20261205",
                                List.of(c[1], c[2], c[3], c[4], PROVINCES.get(p)),
                                List.of(String.valueOf(users))));
            }
        return out;
    }

    @Test
    void theCrossingColumnIsStoredApart() {
        NameCatalog apart = NameCatalog.of(SHAPE, rows(), true);
        NameCatalog whole = NameCatalog.of(SHAPE, rows(), false);
        assertThat(apart.factoredColumn()).isEqualTo("province");
        assertThat(whole.factoredColumn()).isNull();
        assertThat(apart.size()).isEqualTo(whole.size());
        assertThat(new HashSet<>(apart.cells())).isEqualTo(new HashSet<>(whole.cells()));
    }

    @Test
    void everyAnswerIsTheSameAsWithoutStoringApart() throws Exception {
        NameCatalog whole = NameCatalog.of(SHAPE, rows(), false);
        NameCatalog apart = NameCatalog.of(SHAPE, rows(), true);
        NameCatalog reloaded =
                NameCatalog.fromJson(
                        new ObjectMapper()
                                .readTree(
                                        new ObjectMapper()
                                                .writeValueAsString(
                                                        apart.toJson(new ObjectMapper()))));
        assertThat(reloaded.factoredColumn()).isEqualTo("province");
        assertThat(apart.names()).isEqualTo(whole.names());
        assertThat(reloaded.names()).isEqualTo(whole.names());
        List<String> names = new ArrayList<>(whole.names().keySet());
        List<List<Pin>> asks = new ArrayList<>();
        asks.add(List.of());
        for (String a : names) {
            asks.add(List.of(new Pin(null, a)));
            for (String b : names) if (!a.equals(b)) asks.add(words(a, b));
        }
        for (String p : PROVINCES.subList(1, PROVINCES.size())) {
            asks.add(List.of(new Pin("province", p), new Pin(null, "黄金")));
            asks.add(List.of(new Pin("province", p)));
        }
        for (Map<String, String> defaults :
                List.of(Map.<String, String>of(), Map.of("screen", "大屏")))
            for (List<Pin> ask : asks) {
                assertSame(whole.locate(ask, defaults), apart.locate(ask, defaults), ask);
                assertSame(whole.locate(ask, defaults), reloaded.locate(ask, defaults), ask);
                for (List<String> by : List.of(List.of("province"), List.of("c1"))) {
                    assertThat(new HashSet<>(apart.split(ask, defaults, by)))
                            .as("split %s by %s", ask, by)
                            .isEqualTo(new HashSet<>(whole.split(ask, defaults, by)));
                }
            }
        assertThat(apart.ambiguities(Map.of()).size())
                .isEqualTo(whole.ambiguities(Map.of()).size());
        Cell cell = whole.locate(words("黄金"), Map.of()).cells().get(0);
        for (String column : SHAPE.dimensions())
            assertThat(apart.written(cell, column)).isEqualTo(whole.written(cell, column));
    }

    @Test
    void aTableWithoutACrossingColumnKeepsOneCellPerCombination() {
        List<Row> rows = new ArrayList<>();
        for (Row r : rows())
            if (r.dimensions().get(4).equals("全国") || r.dimensions().get(1).equals("北京"))
                rows.add(r);
        assertThat(NameCatalog.of(SHAPE, rows, true).factoredColumn()).isNull();
    }

    @Test
    void theFirstFormatIsStillRead() throws Exception {
        String v1 =
                """
                {"dimensions":["screen","c1"],"measures":["users"],"constants":{},
                 "summaries":{"screen":["全部"],"c1":["全部"]},
                 "cells":[[0,null,null],[1,"大屏",null],[2,null,"标准"],[3,"大屏","标准"]],
                 "conflicts":[{"cell":1,"period":"20261205","measure":"users"}]}
                """;
        NameCatalog old = NameCatalog.fromJson(new ObjectMapper().readTree(v1));
        assertThat(old.size()).isEqualTo(4);
        assertThat(old.conflicts()).hasSize(1);
        assertThat(old.locate(words("大屏"), Map.of()).cells().get(0).pins())
                .containsExactly(new Pin("screen", "大屏"));
        assertThat(old.names()).containsKeys("大屏", "标准");
    }

    @Test
    void namesAreComputedOnce() {
        NameCatalog apart = NameCatalog.of(SHAPE, rows(), true);
        assertThat(apart.names()).isSameAs(apart.names());
    }

    private static void assertSame(Location expected, Location actual, List<Pin> ask) {
        assertThat(actual.kind()).as("kind of %s", ask).isEqualTo(expected.kind());
        assertThat(new HashSet<>(actual.cells()))
                .as("cells of %s", ask)
                .isEqualTo(new HashSet<>(expected.cells()));
    }

    private static List<Pin> words(String... names) {
        return Arrays.stream(names).map(n -> new Pin(null, n)).toList();
    }
}
