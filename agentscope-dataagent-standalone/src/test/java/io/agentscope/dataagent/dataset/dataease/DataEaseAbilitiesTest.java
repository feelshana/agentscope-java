package io.agentscope.dataagent.dataset.dataease;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.dataagent.dataset.dataease.DataEaseAbilities.Ability;
import io.agentscope.dataagent.dataset.dataease.DataEaseAbilities.Ask;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Measure;
import io.agentscope.dataagent.dataset.dataease.DataEaseDatasetProfile.DateField;
import io.agentscope.dataagent.dataset.dataease.DataEaseFieldRules.DateRole;
import io.agentscope.dataagent.dataset.dataease.DataEaseOutline.Item;
import io.agentscope.dataagent.dataset.dataease.DataEaseOutliner.Data;
import io.agentscope.dataagent.dataset.dataease.DataEaseOutliner.Scope;
import io.agentscope.dataagent.tools.data.DataEaseDashboardToolkit;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** What people can say: every sentence that is offered works, and the others say why not. */
class DataEaseAbilitiesTest {
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 25);

    private final ObjectMapper json = new ObjectMapper();
    private final DataEaseCanvasBuilder builder =
            new DataEaseCanvasBuilder(
                    new ObjectMapper(), "dataease/defaults-selfreport-20261219.json");
    private List<Data> data;
    private DataEaseOutline outline;
    private Set<String> unread = Set.of();
    private boolean unreachable;

    @BeforeEach
    void aLogAndAListWithoutDates() throws Exception {
        Data log =
                new Data(
                        "1",
                        "访问日志",
                        json.readTree(
                                """
                                {"dimensionList":[
                                  {"id":"11","name":"访问时间","groupType":"d","deType":1,"dateStyle":"y_M_d","sort":"none"},
                                  {"id":"12","name":"部门","groupType":"d","deType":0,"sort":"none"},
                                  {"id":"13","name":"用户类型","groupType":"d","deType":0,"sort":"none"},
                                  {"id":"14","name":"系统版本","groupType":"d","deType":0,"sort":"none"},
                                  {"id":"15","name":"访问编号","groupType":"d","deType":0,"sort":"none"},
                                  {"id":"17","name":"用户编号","groupType":"d","deType":0,"sort":"none"}],
                                 "quotaList":[
                                  {"id":"16","name":"时长","groupType":"q","deType":3,"summary":"sum","sort":"none"},
                                  {"id":"-1","name":"记录数*","groupType":"q","deType":2,"summary":"count","sort":"none"}]}
                                """),
                        new DataEaseDatasetProfile(
                                "1",
                                "访问日志",
                                true,
                                5000L,
                                List.of(
                                        new DateField(
                                                "访问时间",
                                                DateRole.BUSINESS,
                                                "2025-01-02",
                                                "2026-12-24",
                                                false)),
                                List.of(),
                                new LinkedHashMap<>(
                                        Map.of("部门", 21, "用户类型", 3, "系统版本", 1, "访问编号", 4))),
                        null);
        Data list =
                new Data(
                        "2",
                        "报表清单",
                        json.readTree(
                                """
                                {"dimensionList":[{"id":"21","name":"报表类型","groupType":"d","deType":0,"sort":"none"}],
                                 "quotaList":[{"id":"-1","name":"记录数*","groupType":"q","deType":2,"summary":"count","sort":"none"}]}
                                """),
                        new DataEaseDatasetProfile(
                                "2",
                                "报表清单",
                                true,
                                90L,
                                List.of(),
                                List.of(),
                                new LinkedHashMap<>(Map.of("报表类型", 4))),
                        null);
        data = List.of(log, list);
        outline =
                rules().propose(
                                rules().blank(),
                                DataEaseSpecReader.read(
                                        json,
                                        """
                                        {"title":"访问","charts":[
                                         {"dataset":"访问日志","type":"bar","title":"次数和人数","dimensions":["访问时间"],"measures":[{"field":"访问编号","agg":"count","label":"访问次数"},{"field":"用户编号","agg":"count_distinct","label":"使用人数"}]},
                                         {"dataset":"访问日志","type":"line","title":"每日访问次数","dimensions":["访问时间"],"measures":[{"field":"记录数*","label":"访问次数"}]},
                                         {"dataset":"访问日志","type":"bar","title":"部门访问次数","dimensions":["部门"],"measures":[{"field":"访问编号","agg":"count","label":"访问次数"}]},
                                         {"dataset":"访问日志","type":"bar-stack","title":"每日各类访问","dimensions":["访问时间"],"series":"用户类型","measures":[{"field":"访问编号","agg":"count"}]},
                                         {"dataset":"访问日志","type":"indicator","title":"总时长","measures":[{"field":"时长","agg":"sum"}]},
                                         {"dataset":"报表清单","type":"pie-donut","title":"类型占比","dimensions":["报表类型"],"measures":[{"field":"记录数*"}]},
                                         {"dataset":"报表清单","type":"table-normal","title":"类型汇总","dimensions":["报表类型"],"measures":[{"field":"记录数*"}]}]}
                                        """,
                                        DataEaseOutlineEdit.Proposal.class),
                                Scope.PAGE,
                                DataEaseOutline.MODEL)
                        .outline();
        assertThat(outline.charts()).hasSize(7);
    }

    private DataEaseOutliner rules() {
        return new DataEaseOutliner(json, builder, data, TODAY).reading(this::answer, null);
    }

    /** Visits are thirty times the visitors, whatever they are grouped by. */
    private Map<String, Object> answer(DataEaseOutline o, String id) {
        if (unreachable) return Map.of("error", "DataEase 超时");
        List<Map<String, Object>> columns = new ArrayList<>();
        columns.add(Map.of("label", "组", "role", "dimension"));
        List<Measure> measures = o.item(id).measures();
        for (Measure m : measures) columns.add(Map.of("label", m.field(), "role", "measure"));
        List<List<Object>> rows = new ArrayList<>();
        for (int g = 1; g < 6; g++) {
            List<Object> row = new ArrayList<>(List.of("第" + g + "组"));
            for (Measure m : measures) row.add(m.field().equals("用户编号") ? 10 * g : 300 * g);
            rows.add(row);
        }
        return Map.of("columns", columns, "rows", rows);
    }

    private List<Ask> asks(Scope scope) {
        return new DataEaseAbilities(
                        json,
                        new DataEaseAbilities.Page(outline, "简洁白", "总览", unread),
                        data,
                        TODAY,
                        this::rules,
                        this::answer)
                .asks(scope);
    }

    private Item chart(String title) {
        return outline.charts().stream()
                .filter(i -> i.title().equals(title))
                .findFirst()
                .orElseThrow();
    }

    private List<Ask> about(String title) {
        return asks(new Scope(null, chart(title).id()));
    }

    private static List<String> top(List<Ask> all) {
        return DataEaseAbilities.recommended(all).stream().map(Ask::say).toList();
    }

    private static Ask saying(List<Ask> all, String say) {
        return all.stream()
                .filter(a -> a.say().equals(say))
                .findFirst()
                .orElseThrow(
                        () ->
                                new AssertionError(
                                        say + " 不在 " + all.stream().map(Ask::say).toList()));
    }

    private DataEaseOutline say(Ask a) throws Exception {
        var edit =
                DataEaseSpecReader.read(
                        json, json.writeValueAsString(a.edit()), DataEaseOutlineEdit.class);
        var r = rules().apply(outline, edit, Scope.PAGE);
        assertThat(r.refused()).as(a.say()).isEmpty();
        assertThat(r.changed()).as(a.say()).isNotEmpty();
        return r.outline();
    }

    @Test
    void everySentenceEitherWorksOrHasAGapOrSaysWhyNot() throws Exception {
        List<Scope> scopes =
                new ArrayList<>(List.of(Scope.PAGE, new Scope("1", null), new Scope("2", null)));
        for (Item i : outline.charts()) scopes.add(new Scope(null, i.id()));
        for (Scope scope : scopes) {
            List<Ask> all = asks(scope);
            assertThat(all).extracting(Ask::say).doesNotHaveDuplicates();
            for (Ask a : all) {
                if (a.why() != null) {
                    assertThat(a.edit()).as(a.say()).isNull();
                    assertThat(a.why()).as(a.say()).isNotBlank().doesNotContain("（试）", "大纲没有改动");
                } else if (a.edit() == null) assertThat(a.say()).contains(DataEaseAbilities.SLOT);
                else {
                    assertThat(a.say()).doesNotContain(DataEaseAbilities.SLOT);
                    say(a);
                }
            }
        }
    }

    @Test
    void whatIsMissingMostComesFirst() throws Exception {
        // Two numbers far apart, many groups, a trend with nothing to compare it to.
        assertThat(top(about("次数和人数"))).first().isEqualTo("把「使用人数」放到右轴");
        String groups =
                outline.of("1").stream().filter(i -> i.limit() != null).toList().get(0).id();
        outline = say(saying(asks(new Scope(null, groups)), "全部显示"));
        assertThat(top(asks(new Scope(null, groups)))).first().isEqualTo("只看前 10 名");
        List<Ask> trend = about("每日访问次数");
        assertThat(top(trend)).hasSize(3).contains("加平均线");

        // Done is done: it is not offered again, taking it back is.
        String id = chart("每日访问次数").id();
        outline = say(saying(trend, "加平均线"));
        List<Ask> next = asks(new Scope(null, id));
        assertThat(next).extracting(Ask::say).contains("去掉平均线").doesNotContain("加平均线");
        assertThat(top(next)).hasSize(3).contains("标出最高和最低点");
    }

    @Test
    void recommendationsAreOfDifferentKindsAndNeverNameIdentifiers() {
        List<Scope> scopes = new ArrayList<>(List.of(Scope.PAGE));
        for (Item i : outline.charts()) scopes.add(new Scope(null, i.id()));
        for (Scope scope : scopes) {
            List<Ask> top = DataEaseAbilities.recommended(asks(scope));
            assertThat(top).as(scope.toString()).hasSizeBetween(2, 3);
            assertThat(top).extracting(Ask::why).containsOnlyNulls();
            assertThat(new HashSet<>(top.stream().map(Ask::ability).toList())).hasSameSizeAs(top);
        }
        // A field with one value or an identifier is no choice, however few values it has.
        for (Scope scope : scopes)
            assertThat(asks(scope))
                    .extracting(Ask::say)
                    .noneMatch(s -> s.contains("系统版本") || s.contains("「访问编号」"));
    }

    @Test
    void whatAChartCannotHaveComesLastAndWithAReason() {
        List<Ask> donut = about("类型占比");
        assertThat(saying(donut, "加平均线").why()).contains("没有坐标轴");
        assertThat(saying(donut, "这张图只看近 7 天").why()).contains("日期字段");
        assertThat(saying(donut, "改成按周看").why()).contains("没有按时间画");
        assertThat(saying(about("部门访问次数"), "再加一个指标 ___，放到右轴").why()).contains("按时间画");
        assertThat(saying(about("每日各类访问"), "加平均线").why()).contains("拆分");
        // Of a kind, those that work stand first.
        List<Boolean> usable =
                donut.stream()
                        .filter(a -> a.ability().kind == DataEaseAbilities.Kind.CHART)
                        .map(a -> a.why() == null)
                        .toList();
        assertThat(usable.lastIndexOf(true)).isLessThan(usable.indexOf(false));
        assertThat(DataEaseAbilities.aids(data.get(1), chart("类型占比")).values())
                .doesNotContainNull();
        assertThat(DataEaseAbilities.aids(data.get(0), chart("次数和人数")))
                .containsEntry("dual", null)
                .containsEntry("average", null);
    }

    @Test
    void aChartOnTwoAxesIsTalkedAboutByAxis() throws Exception {
        String id = chart("次数和人数").id();
        outline = say(saying(about("次数和人数"), "把「使用人数」放到右轴"));
        assertThat(outline.item(id).type()).isEqualTo("chart-mix");
        List<Ask> all = asks(new Scope(null, id));
        assertThat(all)
                .extracting(Ask::say)
                .contains("左轴最大值设为 ___", "右轴最大值设为 ___", "不要双轴，共用一个纵轴", "给「使用人数」加平均线")
                .doesNotContain("换成折线图");
        assertThat(saying(all, "标出最高和最低点").why()).contains("双轴图");
        // The second average joins the first one.
        outline = say(saying(all, "给「使用人数」加平均线"));
        outline = say(saying(asks(new Scope(null, id)), "给「访问次数」加平均线"));
        assertThat(outline.item(id).reading().average()).containsExactlyInAnyOrder("使用人数", "访问次数");
    }

    @Test
    void anUnreadableChartIsStillTalkedAbout() {
        unreachable = true;
        List<Ask> all = about("次数和人数");
        assertThat(saying(all, "把「使用人数」放到右轴").why()).isNull();
        unreachable = false;
        unread = Set.of(chart("部门访问次数").id());
        assertThat(saying(about("部门访问次数"), "只看「用户类型」是 ___ 的").why()).contains("自助报表");
    }

    /** One list for the instructions, the page and the refusals. */
    @Test
    void theAssistantIsToldTheSame() throws Exception {
        String prompt = DataEaseDashboardToolkit.PROMPT;
        assertThat(prompt)
                .doesNotContain("{{")
                .contains("chart-mix", "\"targets\"", "\"extremes\"");
        for (var l : DataEaseAbilities.LIMITS) {
            assertThat(prompt).contains(l.what());
            if (l.where() != null) assertThat(prompt).contains(l.where());
        }
        String limits = DataEaseAbilities.limitsPrompt();
        for (Ability a : Ability.values()) assertThat(limits).doesNotContain("- " + a.label + "。");
        assertThat(DataEaseAbilities.now()).contains("平均线", "目标线", "双轴", "单图筛选");
        // The example of every reading aid is read the way it is written.
        for (JsonNode example :
                List.of(
                        json.readTree(
                                "{\"axis\":{\"min\":0,\"max\":2000},\"extremes\":true,\"average\":[\"使用人数\"]}"),
                        json.readTree(
                                "{\"targets\":[{\"value\":1500,\"name\":\"目标\",\"axis\":\"right\"}]}"),
                        json.readTree("{\"axis\":{},\"axisRight\":{\"max\":5}}")))
            DataEaseSpecReader.read(
                    json,
                    "{\"update\":["
                            + example.toString().replaceFirst("\\{", "{\"id\":\"c1\",")
                            + "]}",
                    DataEaseOutlineEdit.class);
    }
}
