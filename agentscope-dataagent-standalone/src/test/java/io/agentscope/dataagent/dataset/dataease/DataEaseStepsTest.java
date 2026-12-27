package io.agentscope.dataagent.dataset.dataease;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.dataagent.dataset.DatasetException;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Sort;
import io.agentscope.dataagent.dataset.dataease.DataEaseOutline.Item;
import io.agentscope.dataagent.dataset.dataease.DataEaseOutliner.Data;
import io.agentscope.dataagent.dataset.dataease.DataEaseOutliner.Scope;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Groups that follow one another are shown in that order (spec179 §15). */
class DataEaseStepsTest {
    private static final List<String> SECONDS = List.of("0-1s", "1-2s", "2-5s", ">5s");

    private final ObjectMapper json = new ObjectMapper();
    private Data loads;
    private DataEaseOutline outline;

    @BeforeEach
    void loadsByHowLongTheyTook() throws Exception {
        var fields =
                json.readTree(
                        """
                        {"dimensionList":[
                          {"id":"11","name":"耗时区间","groupType":"d","deType":0},
                          {"id":"12","name":"页面","groupType":"d","deType":0},
                          {"id":"13","name":"状态","groupType":"d","deType":0}],
                         "quotaList":[
                          {"id":"14","name":"人数","groupType":"q","deType":2,"summary":"sum"},
                          {"id":"-1","name":"记录数*","groupType":"q","deType":2,"summary":"count"}]}
                        """);
        var profile =
                new DataEaseDatasetProfile(
                        "1",
                        "加载记录",
                        true,
                        List.of(),
                        List.of(),
                        Map.of("耗时区间", 4, "页面", 12, "状态", 3),
                        List.of(),
                        false,
                        Map.of("耗时区间", SECONDS));
        loads = new Data("1", "加载记录", fields, profile);
        outline = outliner().blank();
    }

    private DataEaseOutliner outliner() {
        return new DataEaseOutliner(
                json,
                new DataEaseCanvasBuilder(json, "dataease/defaults-selfreport-20261219.json"),
                List.of(loads),
                LocalDate.of(2026, 12, 25));
    }

    private DataEaseOutliner.Result propose(String said, String chart) {
        var r =
                outliner()
                        .reading(null, said)
                        .propose(
                                outline,
                                DataEaseSpecReader.read(
                                        json,
                                        "{\"title\":\"加载\",\"charts\":[" + chart + "]}",
                                        DataEaseOutlineEdit.Proposal.class),
                                Scope.PAGE,
                                DataEaseOutline.MODEL);
        outline = r.outline();
        return r;
    }

    private DataEaseOutliner.Result change(String settings) {
        var r =
                outliner()
                        .apply(
                                outline,
                                DataEaseSpecReader.read(
                                        json,
                                        "{\"update\":[{\"id\":\"%s\",%s}]}"
                                                .formatted(only().id(), settings),
                                        DataEaseOutlineEdit.class),
                                Scope.PAGE);
        outline = r.outline();
        return r;
    }

    private void refuses(String message, String settings) {
        assertThatThrownBy(() -> change(settings))
                .as(settings)
                .isInstanceOf(DatasetException.class)
                .hasMessageContaining(message);
    }

    private Item only() {
        assertThat(outline.charts()).hasSize(1);
        return outline.charts().get(0);
    }

    private static String bar(String group, String more) {
        return """
        {"dataset":"加载记录","type":"bar","title":"各%s的加载次数","dimensions":["%s"],"measures":[{"field":"记录数*"}]%s}
        """
                .formatted(group, group, more);
    }

    @Test
    void theOrderIsToldFromTheValues() {
        for (List<String> steps :
                List.of(
                        SECONDS,
                        List.of("500ms以内", "500ms-1s", "1-3s", "3s以上"),
                        List.of("小于1分钟", "1-30分钟", "30分钟-2小时", "2小时以上"),
                        List.of("18岁以下", "18~25岁", "26~35岁", "36岁及以上"),
                        List.of("0-1000", "1000-5000", "5000-1万", "1-5万", "5万+"),
                        List.of("[0,10)", "[10,20)", "[20,+∞)"),
                        List.of("0", "1-5", "6-10", "10以上"),
                        List.of("周一", "周二", "周五", "周日"),
                        List.of("1,000以下", "1,000-9,999", "10,000以上", "未知"))) {
            List<String> mixed = new java.util.ArrayList<>(steps);
            java.util.Collections.reverse(mixed);
            assertThat(DataEaseSteps.ordered(mixed)).isEqualTo(steps);
        }
    }

    @Test
    void whatHasNoOrderOfItsOwnIsLeftAlone() {
        for (List<String> values :
                List.of(
                        List.of("正式", "外协"),
                        List.of("1", "2", "3"),
                        List.of("2026-01", "2026-02", "2026-12"),
                        List.of("2026-12-01", "2026-12-02"),
                        List.of("0-1s"),
                        List.of("0-1s", "1-2s", "很慢"),
                        List.of("5-3", "9-1"),
                        List.of("A-1", "B-2"),
                        List.<String>of()))
            assertThat(DataEaseSteps.ordered(values)).as("%s", values).isNull();
    }

    @Test
    void aScaleIsShownInItsOrderAndWhole() {
        propose("看看加载耗时", bar("耗时区间", ",\"limit\":10"));
        assertThat(only().sort()).isEqualTo(new Sort("耗时区间", Sort.SEQUENCE, SECONDS));
        assertThat(only().limit()).as("written by habit").isNull();
        assertThat(only().title()).doesNotContain("前");

        outline = outliner().blank();
        propose("看看页面", bar("页面", ""));
        assertThat(only().sort()).isEqualTo(new Sort("记录数*", "desc"));
        assertThat(only().limit()).isEqualTo(DataEaseOutliner.RANKED);
    }

    @Test
    void theFirstFewOfAScaleAreRankedByTheirNumbers() {
        propose("加载次数最多的前 2 段", bar("耗时区间", ",\"limit\":2"));
        assertThat(only().limit()).isEqualTo(2);
        assertThat(only().title()).contains("前 2");
        assertThat(only().sort()).isEqualTo(new Sort("记录数*", "desc"));

        // And back: all of them, one after the other.
        var r = change("\"sort\":{\"field\":\"耗时区间\",\"order\":\"sequence\"}");
        assertThat(only().limit()).isNull();
        assertThat(only().title()).doesNotContain("前 2");
        assertThat(only().sort().values()).isEqualTo(SECONDS);
        assertThat(r.changed().toString()).contains("按「耗时区间」的先后排列");

        r = change("\"limit\":3");
        assertThat(only().limit()).isEqualTo(3);
        assertThat(only().title()).contains("前 3");
        assertThat(only().sort()).isEqualTo(new Sort("记录数*", "desc"));
        assertThat(r.outline().notes().toString()).contains("只显示前几个时要按数值挑");
        refuses("只能选一样", "\"limit\":3,\"sort\":{\"field\":\"耗时区间\",\"order\":\"sequence\"}");
    }

    @Test
    void anotherGroupBringsItsOwnOrder() {
        propose("看看页面", bar("页面", ""));
        change("\"dimensions\":[\"耗时区间\"]");
        assertThat(only().sort().inSequence()).isTrue();
        assertThat(only().limit()).isNull();
        change("\"dimensions\":[\"页面\"]");
        assertThat(only().sort()).isEqualTo(new Sort("记录数*", "desc"));
    }

    @Test
    void aDateKeptAsTextIsInOrderWhileThereAreFew() throws Exception {
        var fields =
                json.readTree(
                        """
                        {"dimensionList":[{"id":"11","name":"月份","groupType":"d","deType":0},{"id":"12","name":"日","groupType":"d","deType":0}],
                         "quotaList":[{"id":"-1","name":"记录数*","groupType":"q","deType":2,"summary":"count"}]}
                        """);
        var profile =
                new DataEaseDatasetProfile(
                        "1",
                        "加载记录",
                        true,
                        List.of(),
                        List.of("月份", "日"),
                        Map.of("月份", 12, "日", 90));
        loads = new Data("1", "加载记录", fields, profile);
        propose("看看每月", bar("月份", ""));
        assertThat(only().sort()).isEqualTo(new Sort("月份", "asc"));
        assertThat(only().limit()).isNull();

        outline = outliner().blank();
        propose("看看每天", bar("日", ""));
        assertThat(only().sort()).isEqualTo(new Sort("记录数*", "desc"));
        assertThat(only().limit()).isEqualTo(DataEaseOutliner.RANKED);

        // A table keeps the number of rows somebody chose, whatever else is changed.
        outline = outliner().blank();
        propose(
                "只要前 50 条明细",
                """
                {"dataset":"加载记录","type":"table-info","title":"明细","dimensions":["月份","日"],"sort":{"field":"月份","order":"asc"}}
                """);
        change("\"limit\":50");
        change("\"title\":\"加载明细\"");
        assertThat(only().limit()).isEqualTo(50);
        assertThat(only().sort()).isEqualTo(new Sort("月份", "asc"));
    }

    @Test
    void anOrderNobodyCanTellHasToBeWrittenOut() {
        propose("看看状态", bar("状态", ""));
        refuses("看不出「状态」的取值谁先谁后", "\"sort\":{\"field\":\"状态\",\"order\":\"sequence\"}");
        refuses(
                "按先后排列只能用图上的分组字段",
                "\"sort\":{\"field\":\"页面\",\"order\":\"sequence\",\"values\":[\"首页\"]}");
        change(
                "\"sort\":{\"field\":\"状态\",\"order\":\"sequence\",\"values\":[\"未开始\",\"进行中\",\"已完成\"]}");
        assertThat(only().sort().values()).containsExactly("未开始", "进行中", "已完成");
        assertThat(DataEaseOutliner.open(only())).as("somebody's own order").isFalse();
    }

    @Test
    void whatTheSampleDidNotShowJoinsTheScaleOnceItIsRead() {
        propose("看看加载耗时", bar("耗时区间", ""));
        Item had = only();
        var rows = List.of(List.of("5-10s", 3), List.of("0-1s", 9), List.of(">5s", 1));
        Item full = DataEaseOutliner.completed(had, Map.of("rows", rows));
        assertThat(full.sort().values()).containsExactly("0-1s", "1-2s", "2-5s", "5-10s", ">5s");
        assertThat(DataEaseOutliner.completed(full, Map.of("rows", rows))).isSameAs(full);
        assertThat(DataEaseOutliner.completed(had, Map.of("error", "超时"))).isSameAs(had);

        var r =
                change(
                        "\"sort\":{\"field\":\"耗时区间\",\"order\":\"sequence\",\"values\":[\">5s\",\"0-1s\"]}");
        assertThat(r.changed().toString()).contains("按指定的顺序排列「耗时区间」");
        assertThat(DataEaseOutliner.completed(only(), Map.of("rows", rows))).isSameAs(only());
    }

    @Test
    void thePlatformsOwnOutlineDrawsAScaleAsBars() {
        outline =
                outliner()
                        .propose(
                                outline,
                                DataEaseRuleOutline.of(List.of(loads), null),
                                Scope.PAGE,
                                DataEaseOutline.RULES)
                        .outline();
        assertThat(outline.charts())
                .filteredOn(i -> i.dimensions().contains("耗时区间"))
                .singleElement()
                .satisfies(
                        i -> {
                            assertThat(i.type()).isEqualTo("bar");
                            assertThat(i.sort().values()).isEqualTo(SECONDS);
                        });
    }
}
