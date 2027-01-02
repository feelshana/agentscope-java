package io.agentscope.dataagent.dataset.dataease;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.dataagent.dataset.DatasetException;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Measure;
import io.agentscope.dataagent.dataset.dataease.DataEaseDatasetProfile.DateField;
import io.agentscope.dataagent.dataset.dataease.DataEaseDatasetProfile.Hints;
import io.agentscope.dataagent.dataset.dataease.DataEaseFieldRules.DateRole;
import io.agentscope.dataagent.dataset.dataease.DataEaseOutline.Item;
import io.agentscope.dataagent.dataset.dataease.DataEaseOutliner.Data;
import io.agentscope.dataagent.dataset.dataease.DataEaseOutliner.Scope;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** A wish names fields; which chart shows it and how its numbers add up is the platform's (spec187). */
class DataEaseDraftingTest {
    private static final LocalDate TODAY = LocalDate.of(2027, 1, 1);

    private final ObjectMapper json = new ObjectMapper();
    private final DataEaseCanvasBuilder builder =
            new DataEaseCanvasBuilder(
                    new ObjectMapper(), "dataease/defaults-selfreport-20261219.json");

    /** Bookings of meeting rooms, one row for each room and day. */
    private Data rooms(Hints hints) throws Exception {
        return new Data(
                "1",
                "会议室预订（测试）",
                json.readTree(
                        """
                        {"dimensionList":[
                          {"id":"1","name":"预订日期","groupType":"d","deType":1},
                          {"id":"2","name":"会议室名称","groupType":"d","deType":0},
                          {"id":"3","name":"楼层","groupType":"d","deType":0},
                          {"id":"4","name":"状态","groupType":"d","deType":0},
                          {"id":"5","name":"统计月份","groupType":"d","deType":0},
                          {"id":"6","name":"达标率文本","groupType":"d","deType":0},
                          {"id":"7","name":"预订人手机号","groupType":"d","deType":0},
                          {"id":"8","name":"预订人账号","groupType":"d","deType":0},
                          {"id":"9","name":"会议室ID","groupType":"d","deType":0}],
                         "quotaList":[
                          {"id":"10","name":"预订次数","groupType":"q","deType":2,"summary":"sum"},
                          {"id":"11","name":"使用时长(小时)","groupType":"q","deType":3,"summary":"sum"},
                          {"id":"12","name":"使用率","groupType":"q","deType":3,"summary":"sum"},
                          {"id":"13","name":"设备库存","groupType":"q","deType":2,"summary":"sum"},
                          {"id":"-1","name":"记录数*","groupType":"q","deType":2,"summary":"count"}]}
                        """),
                new DataEaseDatasetProfile(
                                "1",
                                "会议室预订（测试）",
                                true,
                                List.of(new DateField("预订日期", DateRole.BUSINESS, false)),
                                List.of("统计月份"),
                                Map.of("会议室名称", 17, "楼层", 4, "状态", 1),
                                List.of(),
                                false)
                        .with(hints));
    }

    private static final Hints SUMMED =
            new Hints(List.of(), List.of("达标率文本"), List.of("预订次数"), Map.of("状态", "有效"), false);

    private DataEaseOutliner.Result propose(Data d, String said, String charts) {
        DataEaseOutliner outliner = new DataEaseOutliner(json, builder, List.of(d), TODAY);
        return outliner.reading(null, said)
                .propose(
                        outliner.blank().numbered(1, null),
                        DataEaseSpecReader.read(
                                json,
                                "{\"charts\":[" + charts + "]}",
                                DataEaseOutlineEdit.Proposal.class),
                        Scope.PAGE,
                        DataEaseOutline.MODEL);
    }

    private List<Item> below(DataEaseOutliner.Result r) {
        return r.outline().charts().stream().filter(i -> i.trend() == null).toList();
    }

    private String type(String chart) throws Exception {
        return below(propose(rooms(SUMMED), "看看", chart)).get(0).type();
    }

    @Test
    void theContentDecidesTheKindOfChart() throws Exception {
        String bookings = "\"measures\":[{\"field\":\"预订次数\",\"agg\":\"sum\"}]";
        assertThat(type("{\"title\":\"每天\",\"dimensions\":[\"预订日期\"]," + bookings + "}"))
                .isEqualTo("area");
        assertThat(
                        type(
                                "{\"title\":\"每天\",\"dimensions\":[\"预订日期\"],\"series\":\"楼层\","
                                        + bookings
                                        + "}"))
                .isEqualTo("line");
        assertThat(type("{\"title\":\"谁多\",\"dimensions\":[\"会议室名称\"]," + bookings + "}"))
                .isEqualTo("bar-horizontal");
        assertThat(type("{\"title\":\"各层\",\"dimensions\":[\"楼层\"]," + bookings + "}"))
                .isEqualTo("pie-donut");
        // The smallest or the largest is asked for: a ring does not tell.
        assertThat(
                        type(
                                "{\"title\":\"哪层少\",\"dimensions\":[\"楼层\"],\"sort\":{\"field\":\"预订次数\",\"order\":\"asc\"},"
                                        + bookings
                                        + "}"))
                .isEqualTo("bar-horizontal");
        assertThat(type("{\"title\":\"各月\",\"dimensions\":[\"统计月份\"]," + bookings + "}"))
                .isEqualTo("table-normal");
        assertThat(type("{\"title\":\"明细\",\"dimensions\":[\"会议室名称\",\"达标率文本\"]}"))
                .isEqualTo("table-info");
        // People who name a chart get it.
        assertThat(
                        type(
                                "{\"title\":\"谁多\",\"type\":\"bar\",\"dimensions\":[\"会议室名称\"],"
                                        + bookings
                                        + "}"))
                .isEqualTo("bar");
    }

    @Test
    void anAmountAndAShareOverTimeGetAnAxisEach() throws Exception {
        Item i =
                below(
                                propose(
                                        rooms(SUMMED),
                                        "看看",
                                        """
                                        {"title":"次数和使用率","dimensions":["预订日期"],"measures":[
                                          {"field":"使用率","agg":"avg"},{"field":"预订次数","agg":"sum"}]}\
                                        """))
                        .get(0);
        assertThat(i.type()).isEqualTo(DataEaseDualAxis.TYPE);
        assertThat(i.measures()).extracting(Measure::field).containsExactly("预订次数", "使用率");
        // Between things there is no line to draw: a table keeps both readable.
        assertThat(
                        type(
                                """
                                {"title":"次数和使用率","dimensions":["会议室名称"],"measures":[
                                  {"field":"使用率","agg":"avg"},{"field":"预订次数","agg":"sum"}]}\
                                """))
                .isEqualTo("table-normal");
    }

    @Test
    void theNumbersOfTheChartsAreSummedUpOnTopOnce() throws Exception {
        var r =
                propose(
                        rooms(SUMMED),
                        "每天多少次，哪间最忙",
                        """
                        {"title":"每天预订","dimensions":["预订日期"],"measures":[{"field":"预订次数","agg":"sum"}]},
                        {"title":"最忙的会议室","dimensions":["会议室名称"],"measures":[{"field":"预订次数","agg":"sum"}]}\
                        """);
        assertThat(r.outline().charts())
                .extracting(Item::type)
                .containsExactly(DataEaseIndicatorTrend.TYPE, "area", "bar-horizontal");
        assertThat(r.outline().charts().get(0).measures())
                .extracting(Measure::field)
                .containsExactly("预订次数");
    }

    @Test
    void rowsThatStandForManyAreNotCounted() throws Exception {
        String rows =
                "{\"title\":\"最忙的会议室\",\"dimensions\":[\"会议室名称\"],\"measures\":[{\"field\":\"记录数*\",\"agg\":\"count\",\"label\":\"预订次数\"}]}";
        var r = propose(rooms(SUMMED), "哪间最忙", rows);
        assertThat(below(r).get(0).measures().get(0))
                .extracting(Measure::field, Measure::agg, Measure::label)
                .containsExactly("预订次数", "sum", "预订次数");
        assertThat(r.outline().notes()).anyMatch(n -> n.contains("每行已经是合计"));
        // Whoever asks for rows gets rows, and so does a log of single events.
        assertThat(below(propose(rooms(SUMMED), "一共有多少条", rows)).get(0).measures().get(0).field())
                .isEqualTo("记录数*");
        assertThat(below(propose(rooms(Hints.NONE), "哪间最忙", rows)).get(0).measures().get(0).field())
                .isEqualTo("记录数*");
    }

    @Test
    void whatThereIsOnADayIsNotAddedUpOverDays() throws Exception {
        assertThat(
                        below(
                                        propose(
                                                rooms(SUMMED),
                                                "看看",
                                                "{\"title\":\"库存\",\"dimensions\":[\"会议室名称\"],\"measures\":[{\"field\":\"设备库存\",\"agg\":\"sum\"}]}"))
                                .get(0)
                                .measures()
                                .get(0)
                                .agg())
                .isEqualTo("avg");
        assertThat(
                        below(
                                        propose(
                                                rooms(SUMMED),
                                                "看看",
                                                "{\"title\":\"库存\",\"dimensions\":[\"预订日期\"],\"measures\":[{\"field\":\"设备库存\",\"agg\":\"sum\"}]}"))
                                .get(0)
                                .measures()
                                .get(0)
                                .agg())
                .isEqualTo("sum");
    }

    @Test
    void peopleAndThingsAreToldApartByTheirOwnNumber() throws Exception {
        Measure people =
                DataEaseDrafting.reckoned(
                        rooms(SUMMED), new Measure("预订人手机号", "count_distinct", "人数"), "", n -> {});
        assertThat(people.field()).isEqualTo("预订人账号");
        Measure things =
                DataEaseDrafting.reckoned(
                        rooms(SUMMED), new Measure("会议室名称", "count_distinct", "间数"), "", n -> {});
        assertThat(things.field()).isEqualTo("会议室ID");
        // The account is always 0: nothing is left to tell people apart by.
        Hints empty = new Hints(List.of("预订人账号"), List.of(), List.of(), Map.of(), false);
        assertThatThrownBy(
                        () ->
                                DataEaseDrafting.reckoned(
                                        rooms(empty),
                                        new Measure("预订人手机号", "count_distinct", null),
                                        "",
                                        n -> {}))
                .isInstanceOf(DatasetException.class)
                .hasMessageContaining("联系方式");
        assertThatThrownBy(
                        () ->
                                DataEaseDrafting.reckoned(
                                        rooms(empty),
                                        new Measure("预订人账号", "count_distinct", null),
                                        "",
                                        n -> {}))
                .hasMessageContaining("没有填值");
    }

    @Test
    void whatIsTurnedDownSaysWhyAndLeavesTheRest() throws Exception {
        String good =
                "{\"title\":\"每天预订\",\"dimensions\":[\"预订日期\"],\"measures\":[{\"field\":\"预订次数\",\"agg\":\"sum\"}]}";
        String share =
                "{\"title\":\"达标率\",\"dimensions\":[\"预订日期\"],\"measures\":[{\"field\":\"达标率文本\",\"agg\":\"avg\"}]}";
        String single =
                "{\"title\":\"各种结果\",\"dimensions\":[\"状态\"],\"measures\":[{\"field\":\"预订次数\",\"agg\":\"sum\"}]}";
        var r = propose(rooms(SUMMED), "看看", good + "," + share + "," + single);
        assertThat(below(r)).extracting(Item::title).containsExactly("每天预订");
        assertThat(r.refused())
                .anyMatch(x -> x.contains("达标率") && x.contains("文字形式的百分比"))
                .anyMatch(x -> x.contains("各种结果") && x.contains("只有一个取值「有效」"));
        // Every chart refused is no page that is too full.
        assertThatThrownBy(() -> propose(rooms(SUMMED), "看看", share + "," + single))
                .hasMessageContaining("文字形式的百分比")
                .hasMessageContaining("只有一个取值")
                .hasMessageNotContaining("图太多");
        // Named by the user, the one value is what they want to see.
        assertThat(below(propose(rooms(SUMMED), "看看各状态多少", single))).hasSize(1);
    }

    @Test
    void aFieldNameWithoutItsBracketsIsStillThatField() throws Exception {
        var r =
                propose(
                        rooms(SUMMED),
                        "看看",
                        "{\"dataset\":\"会议室预订测试\",\"title\":\"时长\",\"dimensions\":[\"会议室"
                            + " 名称\"],\"measures\":[{\"field\":\"使用时长（小时）\",\"agg\":\"avg\"}]}");
        assertThat(below(r).get(0).measures().get(0).field()).isEqualTo("使用时长(小时)");
        assertThat(below(r).get(0).dimensions()).containsExactly("会议室名称");
    }

    @Test
    void aDatasetWithoutAnythingLatelyShowsAllThereIs() throws Exception {
        Hints idle = new Hints(List.of(), List.of(), List.of(), Map.of(), true);
        var r =
                propose(
                        rooms(idle),
                        "看看",
                        "{\"title\":\"每天预订\",\"dimensions\":[\"预订日期\"],\"measures\":[{\"field\":\"预订次数\",\"agg\":\"sum\"}]}");
        assertThat(r.outline().charts()).hasSize(1);
        assertThat(r.outline().charts().get(0).dateFilter()).isFalse();
        assertThat(r.outline().notes()).anyMatch(n -> n.contains("近 30 天没有数据"));
    }

    @Test
    void howManyInAllIsAboutAllThereIs() throws Exception {
        String wish =
                "{\"title\":\"最忙的会议室\",\"dimensions\":[\"会议室名称\"],\"measures\":[{\"field\":\"预订次数\",\"agg\":\"sum\"}]}";
        assertThat(below(propose(rooms(SUMMED), "累计哪间预订最多", wish)).get(0).dateFilter()).isFalse();
        assertThat(below(propose(rooms(SUMMED), "最近累计哪间预订最多", wish)).get(0).dateFilter()).isTrue();
        assertThat(below(propose(rooms(SUMMED), "哪间预订最多", wish)).get(0).dateFilter()).isTrue();
    }

    /** A rate kept as 0.87 is read as 87%, on the axis of its own as well. */
    @Test
    void aRateBetweenNoneAndOneIsWrittenInPercent() throws Exception {
        Data d =
                rooms(
                        new Hints(
                                List.of(),
                                List.of(),
                                List.of("预订次数"),
                                Map.of(),
                                false,
                                List.of("使用率")));
        var r =
                propose(
                        d,
                        "每天预订多少、使用率怎么样",
                        """
                        {"title":"每天预订和使用率","dimensions":["预订日期"],
                         "measures":[{"field":"预订次数","agg":"sum"},{"field":"使用率","agg":"avg"}]}
                        """);
        Item both = below(r).get(0);
        assertThat(both.type()).isEqualTo("chart-mix");
        assertThat(both.measures()).extracting(Measure::percent).containsExactly(null, true);
        var v =
                new DataEasePreview(
                                json,
                                builder,
                                java.time.Clock.system(DataEaseDashboardDesigner.ZONE))
                        .page(
                                r.outline(),
                                List.of(
                                        new DataEaseCanvasBuilder.Source(
                                                "1", d.name(), d.fields())))
                        .path("canvasViewInfo")
                        .path(both.id());
        assertThat(v.at("/yAxisExt/0/formatterCfg/type").asText()).isEqualTo("percent");
        assertThat(v.at("/customStyle/yAxisExt/axisLabelFormatter/type").asText())
                .isEqualTo("percent");
        assertThat(v.at("/customStyle/yAxis/axisLabelFormatter/type").asText())
                .isNotEqualTo("percent");
        assertThat(v.at("/customAttr/tooltip/seriesTooltipFormatter")).hasSize(2);
    }

    @Test
    void onlyRealPartsOfOneCountAsARate() {
        assertThat(DataEaseFormats.fractions(List.of("0.2", "1", "0"))).isTrue();
        assertThat(DataEaseFormats.fractions(List.of("0", "1", "1"))).isFalse();
        assertThat(DataEaseFormats.fractions(List.of("0", "0"))).isFalse();
        assertThat(DataEaseFormats.fractions(List.of("0.2", "12"))).isFalse();
        assertThat(DataEaseFormats.fractions(List.of("0.2", "高"))).isFalse();
        assertThat(DataEaseFormats.fractions(List.of())).isFalse();
    }

    @Test
    void onlyNumbersThatCanHaveDigitsAfterThePointGetThem() {
        assertThat(List.of("次数", "活跃人数", "日活", "访问量", "新增用户数", "数量"))
                .allMatch(DataEaseFieldRules::whole);
        assertThat(List.of("已用容量TB", "销售额", "平均人数", "健康指数", "时长（分钟）", "综合分数"))
                .noneMatch(DataEaseFieldRules::whole);
    }
}
