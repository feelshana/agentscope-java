package io.agentscope.dataagent.dataset;

import static org.assertj.core.api.Assertions.assertThat;

import io.agentscope.dataagent.dataset.NameCatalog.Cell;
import io.agentscope.dataagent.dataset.NameCatalog.Kind;
import io.agentscope.dataagent.dataset.NameCatalog.Pin;
import io.agentscope.dataagent.dataset.NameCatalog.Row;
import io.agentscope.dataagent.dataset.NameCatalog.Shape;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** spec165: locating the one existing row a question means. */
class NameCatalogTest {

    private static final Set<String> ALL = Set.of("全部");

    /** screen | class 1 | class 2 | class 3 | channel. */
    private static NameCatalog members(Row... more) {
        List<Row> rows =
                new ArrayList<>(
                        List.of(
                                row("100", "全部", "全部", "全部", "全部", "全部"),
                                row("30", "大屏", "全部", "全部", "全部", "全部"),
                                row("12", "大屏", "全部", "全部", "全部", "自营"),
                                row("40", "全部", "全部", "全部", "全部", "自营"),
                                row("60", "全部", "标准", "全部", "全部", "全部"),
                                row("50", "全部", "标准", "黄金", "全部", "全部"),
                                row("50", "全部", "标准", "黄金", "黄金", "全部"),
                                row("5", "全部", "标准", "黄金", "全部", "自营"),
                                row("20", "全部", "赛事", "全部", "全部", "全部"),
                                row("9", "全部", "赛事", "球类", "全部", "全部"),
                                row("8", "全部", "赛事", "球类", "足球", "全部"),
                                row("3", "全部", "公网", "全部", "全部", "全部"),
                                row("2", "全部", "公网", "标准", "全部", "全部"),
                                row("1", "全部", "公网", "足球", "全部", "全部")));
        rows.addAll(Arrays.asList(more));
        return NameCatalog.of(
                new Shape(
                        List.of("screen", "c1", "c2", "c3", "channel"),
                        Map.of("screen", ALL, "c1", ALL, "c2", ALL, "c3", ALL, "channel", ALL),
                        List.of("users")),
                rows);
    }

    private static Row row(String users, String... dims) {
        return new Row("20261205", Arrays.asList(dims), Arrays.asList(users));
    }

    private static List<Pin> words(String... names) {
        return Arrays.stream(names).map(n -> new Pin(null, n)).toList();
    }

    private static Cell one(NameCatalog.Location l) {
        assertThat(l.kind()).isEqualTo(Kind.ONE);
        return l.cells().get(0);
    }

    @Test
    void conditionsFromSeveralColumnsLeadToTheRowWithNothingMore() {
        assertThat(one(members().locate(words("大屏", "自营"), Map.of())).pins())
                .containsExactly(new Pin("screen", "大屏"), new Pin("channel", "自营"));
    }

    @Test
    void noConditionIsTheTotalRow() {
        assertThat(one(members().locate(List.of(), Map.of())).pins()).isEmpty();
    }

    @Test
    void upperLevelsAreTakenFromTheRowWithoutConfiguration() {
        assertThat(one(members().locate(words("黄金"), Map.of())).pins())
                .containsExactly(new Pin("c1", "标准"), new Pin("c2", "黄金"));
    }

    @Test
    void aNameRepeatedOnALowerLevelMeansTheUpperOne() {
        assertThat(one(members().locate(words("标准"), Map.of())).pins())
                .containsExactly(new Pin("c1", "标准"));
    }

    @Test
    void aNameUnderUnrelatedParentsIsNeverPicked() {
        NameCatalog.Location l = members().locate(words("足球"), Map.of());
        assertThat(l.kind()).isEqualTo(Kind.SEVERAL);
        assertThat(l.cells()).hasSize(2);
        assertThat(members().ambiguities(Map.of()))
                .extracting(NameCatalog.Ambiguity::name)
                .containsExactly("足球");
    }

    @Test
    void namingTheParentSettlesIt() {
        assertThat(one(members().locate(words("公网", "足球"), Map.of())).value("c2")).isEqualTo("足球");
    }

    @Test
    void aCombinationTheTableLacksIsNotReplacedByANearOne() {
        assertThat(members().locate(words("大屏", "黄金"), Map.of()).kind()).isEqualTo(Kind.NONE);
        assertThat(members().locate(words("没有的"), Map.of()).kind()).isEqualTo(Kind.NONE);
    }

    @Test
    void oneWordInTwoIndependentColumnsIsLeftToPeople() {
        NameCatalog c =
                NameCatalog.of(
                        new Shape(
                                List.of("play", "content"),
                                Map.of("play", ALL, "content", ALL),
                                List.of("uv")),
                        List.of(
                                row("9", "全部", "全部"),
                                row("5", "直播", "全部"),
                                row("2", "全部", "直播"),
                                row("4", "直播", "体育")));
        assertThat(c.locate(words("直播"), Map.of()).cells()).hasSize(2);
        assertThat(one(c.locate(List.of(new Pin("play", "直播")), Map.of())).pins())
                .containsExactly(new Pin("play", "直播"));
    }

    private static NameCatalog products() {
        return NameCatalog.of(
                new Shape(
                        List.of("product", "screen", "app"),
                        Map.of("product", ALL, "screen", ALL, "app", ALL),
                        List.of("users")),
                List.of(
                        row("9", "视频", "全部", "全部"),
                        row("3", "视频", "大屏", "全部"),
                        row("8", "游戏", "全部", "全部"),
                        row("7", "游戏", "大屏", "全部"),
                        row("6", "游戏", "小屏", "游戏客户端")));
    }

    @Test
    void theDefaultAppliesUnlessTheQuestionNamesAnother() {
        Map<String, String> video = Map.of("product", "视频");
        // The larger number belongs to the other product and must not win.
        assertThat(one(products().locate(words("大屏"), video)).value("product")).isEqualTo("视频");
        assertThat(one(products().locate(words("游戏", "大屏"), video)).value("product"))
                .isEqualTo("游戏");
        assertThat(one(products().locate(words("游戏客户端"), video)).value("product")).isEqualTo("游戏");
        assertThat(products().locate(words("大屏"), Map.of()).kind()).isEqualTo(Kind.SEVERAL);
    }

    @Test
    void differentNumbersInOneCellAreReportedPerMeasureAndPeriod() {
        NameCatalog c = members(row("41", "全部", "全部", "全部", "全部", "自营"));
        assertThat(c.conflicts())
                .singleElement()
                .satisfies(
                        x -> {
                            assertThat(x.cell().pins()).containsExactly(new Pin("channel", "自营"));
                            assertThat(x.period()).isEqualTo("20261205");
                            assertThat(x.measure()).isEqualTo("users");
                            assertThat(x.values()).containsExactly("40", "41");
                        });
        assertThat(members(row("40.0", "全部", "全部", "全部", "全部", "自营")).conflicts()).isEmpty();
    }

    @Test
    void aColumnWithOneValueIsTheTablesScope() {
        NameCatalog c =
                NameCatalog.of(
                        new Shape(
                                List.of("app", "area"), Map.of("area", Set.of("全国")), List.of("u")),
                        List.of(row("9", "视频APP", "全国"), row("1", "视频APP", "浙江")));
        assertThat(one(c.locate(words("视频APP", "浙江"), Map.of())).pins())
                .containsExactly(new Pin("area", "浙江"));
        assertThat(c.names()).containsKeys("视频APP", "浙江").doesNotContainKey("全国");
    }
}
