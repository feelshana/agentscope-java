/*
 * Copyright 2024-2026 the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.agentscope.dataagent.dataset.dataease;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.dataagent.dataset.DatasetException;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Filter;
import io.agentscope.dataagent.dataset.dataease.DataEaseDatasetProfile.DateField;
import io.agentscope.dataagent.dataset.dataease.DataEaseDateLink.State;
import io.agentscope.dataagent.dataset.dataease.DataEaseFieldRules.DateRole;
import io.agentscope.dataagent.dataset.dataease.DataEaseOutline.Item;
import io.agentscope.dataagent.dataset.dataease.DataEaseOutliner.Data;
import io.agentscope.dataagent.dataset.dataease.DataEaseOutliner.Scope;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** What may be in an outline, who may change what, and when a date filter applies (spec176 §3). */
class DataEaseOutlinerTest {
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 25);

    private final ObjectMapper json = new ObjectMapper();
    private final DataEaseCanvasBuilder builder =
            new DataEaseCanvasBuilder(
                    new ObjectMapper(), "dataease/defaults-selfreport-20261219.json");
    private Data log;
    private Data users;
    private Data depts;
    private DataEaseOutline outline;

    @BeforeEach
    void threeKindsOfDatasets() throws Exception {
        log =
                data(
                        "1",
                        "平台操作日志",
                        5000L,
                        List.of(
                                new DateField(
                                        "操作时间",
                                        DateRole.BUSINESS,
                                        "2026-01-02",
                                        "2026-12-24",
                                        false)),
                        categories("模块名称", 17, "操作类型", 4),
                        """
                        {"dimensionList":[
                          {"id":"11","name":"操作时间","groupType":"d","deType":1},
                          {"id":"12","name":"模块名称","groupType":"d","deType":0},
                          {"id":"13","name":"操作类型","groupType":"d","deType":0}],
                         "quotaList":[
                          {"id":"14","name":"操作人_copy","groupType":"q","deType":0,"summary":"count_distinct"},
                          {"id":"15","name":"耗时占比","groupType":"q","deType":3,"summary":"sum"},
                          {"id":"16","name":"订单编号","groupType":"q","deType":2,"summary":"sum"},
                          {"id":"-1","name":"记录数*","groupType":"q","deType":2,"summary":"count"}]}
                        """);
        users =
                data(
                        "2",
                        "用户维表",
                        2023L,
                        List.of(
                                new DateField(
                                        "创建时间",
                                        DateRole.CREATED,
                                        "2024-01-01",
                                        "2026-12-20",
                                        false),
                                new DateField("入库时间", DateRole.LOADED, null, "2026-12-24", false)),
                        categories("部门", 30, "用户类型", 3),
                        """
                        {"dimensionList":[
                          {"id":"21","name":"创建时间","groupType":"d","deType":1},
                          {"id":"24","name":"入库时间","groupType":"d","deType":1},
                          {"id":"22","name":"部门","groupType":"d","deType":0},
                          {"id":"23","name":"用户类型","groupType":"d","deType":0}],
                         "quotaList":[
                          {"id":"25","name":"用户ID_copy","groupType":"q","deType":0,"summary":"count_distinct"},
                          {"id":"-1","name":"记录数*","groupType":"q","deType":2,"summary":"count"}]}
                        """);
        depts =
                data(
                        "3",
                        "部门表",
                        12L,
                        List.of(),
                        categories("区域", 3),
                        """
                        {"dimensionList":[{"id":"31","name":"区域","groupType":"d","deType":0}],
                         "quotaList":[{"id":"-1","name":"记录数*","groupType":"q","deType":2,"summary":"count"}]}
                        """);
        outline = outliner().blank();
    }

    private Data data(
            String id,
            String name,
            Long rows,
            List<DateField> dates,
            Map<String, Integer> categories,
            String fields)
            throws Exception {
        JsonNode f = json.readTree(fields);
        return new Data(
                id,
                name,
                f,
                new DataEaseDatasetProfile(id, name, true, rows, dates, List.of(), categories));
    }

    private static Map<String, Integer> categories(Object... pairs) {
        Map<String, Integer> out = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2)
            out.put((String) pairs[i], (Integer) pairs[i + 1]);
        return out;
    }

    private DataEaseOutliner outliner() {
        return new DataEaseOutliner(json, builder, List.of(log, users, depts), TODAY);
    }

    private DataEaseOutliner.Result edit(Scope scope, String text) {
        var r =
                outliner()
                        .apply(
                                outline,
                                DataEaseSpecReader.read(json, text, DataEaseOutlineEdit.class),
                                scope);
        outline = r.outline();
        return r;
    }

    private DataEaseOutliner.Result edit(String text) {
        return edit(Scope.PAGE, text);
    }

    /** With cards asked for in so many words; what becomes of them otherwise has its own test. */
    private DataEaseOutliner.Result propose(Scope scope, String text) {
        var r =
                outliner()
                        .reading(null, "用指标卡")
                        .propose(
                                outline,
                                DataEaseSpecReader.read(
                                        json, text, DataEaseOutlineEdit.Proposal.class),
                                scope,
                                DataEaseOutline.MODEL);
        outline = r.outline();
        return r;
    }

    private void refuses(String message, String text) {
        refuses(Scope.PAGE, message, text);
    }

    private void refuses(Scope scope, String message, String text) {
        DataEaseOutline before = outline;
        assertThatThrownBy(() -> edit(scope, text))
                .as(text)
                .isInstanceOf(DatasetException.class)
                .hasMessageContaining(message);
        assertThat(outline).isSameAs(before);
    }

    private Item chart(String title) {
        return outline.charts().stream()
                .filter(i -> i.title().equals(title))
                .findFirst()
                .orElseThrow(
                        () ->
                                new AssertionError(
                                        title
                                                + " 不在 "
                                                + outline.charts().stream()
                                                        .map(Item::title)
                                                        .toList()));
    }

    private void page() {
        propose(
                Scope.PAGE,
                """
                {"title":"平台使用情况","charts":[
                 {"dataset":"平台操作日志","type":"indicator","title":"操作次数","measures":[{"field":"记录数*"}]},
                 {"dataset":"平台操作日志","type":"area","title":"每日操作次数","dimensions":["操作时间"],"measures":[{"field":"记录数*"}]},
                 {"dataset":"平台操作日志","type":"bar-horizontal","title":"模块操作次数前 10","dimensions":["模块名称"],"measures":[{"field":"记录数*"}],"limit":10},
                 {"dataset":"用户维表","type":"indicator","title":"用户总数","measures":[{"field":"用户ID_copy"}]},
                 {"dataset":"用户维表","type":"pie-donut","title":"用户类型占比","dimensions":["用户类型"],"measures":[{"field":"记录数*"}]},
                 {"dataset":"部门表","type":"pie-donut","title":"区域占比","dimensions":["区域"],"measures":[{"field":"记录数*"}]}]}
                """);
    }

    // ---- when the date filter applies ----

    private static State state(String dataset, DateField... dates) {
        return DataEaseDateLink.of(
                        new DataEaseDatasetProfile(
                                "1", dataset, true, 1L, List.of(dates), List.of(), Map.of()),
                        null,
                        TODAY)
                .state();
    }

    @Test
    void onlyADatasetWithADateFieldCanFollowTheDateFilterAndNotEveryOneShould() {
        assertThat(
                        state(
                                "平台操作日志",
                                new DateField(
                                        "操作时间", DateRole.BUSINESS, null, "2026-12-24", false)))
                .isEqualTo(State.LINKABLE);
        assertThat(
                        state(
                                "用户维表",
                                new DateField("创建时间", DateRole.CREATED, null, "2026-12-24", false)))
                .isEqualTo(State.CREATED_ONLY);
        // The rows of a log were created when the thing happened.
        assertThat(
                        state(
                                "问答日志",
                                new DateField("创建时间", DateRole.CREATED, null, "2026-12-24", false)))
                .isEqualTo(State.LINKABLE);
        assertThat(
                        state(
                                "平台操作日志",
                                new DateField(
                                        "操作时间", DateRole.BUSINESS, null, "2026-10-01", false)))
                .isEqualTo(State.STALE);
        assertThat(state("收入汇总", new DateField("账期", DateRole.BUSINESS, null, "2026-11-01", true)))
                .isEqualTo(State.MONTHLY);
        // Monthly data arrives late: 55 days are not a standstill, half a year is.
        assertThat(state("收入汇总", new DateField("账期", DateRole.BUSINESS, null, "2026-06-01", true)))
                .isEqualTo(State.STALE);
        assertThat(state("部门表")).isEqualTo(State.NO_DATE_FIELD);
        // Not checked yet: linkable, and corrected once the answer is there.
        assertThat(state("平台操作日志", new DateField("操作时间", DateRole.BUSINESS, null, null, false)))
                .isEqualTo(State.LINKABLE);
    }

    @Test
    void aDateStoredAsTextSaysWhatToDoAboutIt() {
        var link =
                DataEaseDateLink.of(
                        new DataEaseDatasetProfile(
                                "1", "收入", true, 1L, List.of(), List.of("统计日期"), Map.of()),
                        null,
                        TODAY);
        assertThat(link.linkable()).isFalse();
        assertThat(link.reason()).contains("「统计日期」存成了文本", "改成日期类型");
    }

    @Test
    void theBlankOutlineHasABlockPerDatasetAndADateFilterWhenOneHasDates() {
        assertThat(outline.datasets())
                .extracting(DataEaseOutline.Part::section, DataEaseOutline.Part::dateField)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("平台操作日志", "操作时间"),
                        org.assertj.core.groups.Tuple.tuple("用户", "创建时间"),
                        org.assertj.core.groups.Tuple.tuple("部门", null));
        assertThat(outline.charts()).isEmpty();
        assertThat(outline.dateFilter()).isEqualTo(DataEaseOutline.Period.DEFAULT);
        assertThat(
                        new DataEaseOutliner(json, builder, List.of(depts), TODAY)
                                .blank()
                                .dateFilter()
                                .enabled())
                .isFalse();
    }

    @Test
    void aProposalLinksLogsAndKeepsListTotals() {
        page();
        assertThat(chart("操作次数").dateFilter()).isTrue();
        assertThat(chart("每日操作次数").granularity()).isEqualTo("day");
        assertThat(chart("用户总数（累计）").dateFilter()).isFalse();
        assertThat(chart("区域占比").dateFilter()).isFalse();
        // Only what follows the filter is told to the page builder, and the page says the rest.
        var spec = outline.spec();
        assertThat(spec.dateFilter().fields()).containsOnly(Map.entry("1", "操作时间"));
        assertThat(spec.subtitle()).contains("不随日期变化：用户、部门").contains("近 30 天");
    }

    @Test
    void linkingAListTurnsTheTotalIntoWhatIsNewAndBack() {
        page();
        String id = chart("用户总数（累计）").id();
        var on = edit("{\"update\":[{\"id\":\"%s\",\"dateFilter\":true}]}".formatted(id));
        assertThat(outline.item(id).title()).isEqualTo("新增用户数");
        assertThat(on.changed()).singleElement().asString().contains("标题改为「新增用户数」");
        assertThat(outline.spec().dateFilter().fields()).containsEntry("2", "创建时间");

        edit("{\"update\":[{\"id\":\"%s\",\"dateFilter\":false}]}".formatted(id));
        assertThat(outline.item(id).title()).isEqualTo("用户总数（累计）");
    }

    @Test
    void aWholeBlockIsLinkedOrNotAndOnlyWithADateField() {
        page();
        edit("{\"datasets\":[{\"dataset\":\"平台操作日志\",\"linked\":false}]}");
        assertThat(outline.of("1")).noneMatch(Item::dateFilter);
        // Everything there is, by month: a year of single days would be unreadable.
        assertThat(chart("每月操作次数").granularity()).isEqualTo("month");
        assertThat(outline.filtered()).isFalse();
        assertThat(outline.spec().dateFilter()).isNull();
        edit("{\"datasets\":[{\"dataset\":\"平台操作日志\",\"linked\":true}]}");
        assertThat(chart("每日操作次数").granularity()).isEqualTo("day");

        refuses("没有日期字段，不能关联日期筛选", "{\"datasets\":[{\"dataset\":\"部门表\",\"linked\":true}]}");
        refuses(
                "没有日期字段，不能关联日期筛选",
                "{\"update\":[{\"id\":\"%s\",\"dateFilter\":true}]}".formatted(chart("区域占比").id()));
        refuses(
                "没有日期字段，不能画趋势",
                "{\"add\":[{\"dataset\":\"部门表\",\"type\":\"line\",\"title\":\"走势\",\"dimensions\":[\"区域\"],\"measures\":[{\"field\":\"记录数*\"}]}]}");
    }

    @Test
    void anotherDateFieldMustBeADateAndTakesTheTrendAlong() {
        propose(
                Scope.PAGE,
                "{\"charts\":[{\"dataset\":\"用户维表\",\"type\":\"line\",\"title\":\"每月新增用户\",\"dimensions\":[\"创建时间\"],\"measures\":[{\"field\":\"记录数*\"}],\"dateFilter\":true}]}");
        edit("{\"datasets\":[{\"dataset\":\"用户维表\",\"dateField\":\"入库时间\"}]}");
        assertThat(outline.charts().get(0).dimensions()).containsExactly("入库时间");
        assertThat(outline.part("2").dateField()).isEqualTo("入库时间");
        refuses("不是日期类型的字段", "{\"datasets\":[{\"dataset\":\"用户维表\",\"dateField\":\"部门\"}]}");
        refuses("没有字段「生日」", "{\"datasets\":[{\"dataset\":\"用户维表\",\"dateField\":\"生日\"}]}");
    }

    // ---- proposing ----

    @Test
    void aProposalLeavesOutWhatCannotBeDrawnAndSaysWhy() {
        var r =
                propose(
                        Scope.PAGE,
                        """
                        {"charts":[
                         {"dataset":"平台操作日志","type":"indicator","title":"操作次数","measures":[{"field":"记录数*"}]},
                         {"dataset":"平台操作日志","type":"bar","title":"编号合计","dimensions":["模块名称"],"measures":[{"field":"订单编号","agg":"sum"}]},
                         {"dataset":"平台操作日志","type":"bar","title":"跨表","dimensions":["部门"],"measures":[{"field":"记录数*"}]},
                         {"dataset":"不存在","type":"indicator","title":"无","measures":[{"field":"记录数*"}]}]}
                        """);
        assertThat(outline.charts()).extracting(Item::title).containsExactly("操作次数");
        assertThat(r.refused())
                .hasSize(3)
                .anyMatch(x -> x.contains("「编号合计」") && x.contains("count_distinct"))
                .anyMatch(x -> x.contains("「跨表」") && x.contains("一张图只能用一个数据集"))
                .anyMatch(x -> x.contains("没有选数据集「不存在」"));
        assertThat(outline.origin()).isEqualTo(DataEaseOutline.MODEL);
    }

    @Test
    void aProposalIsCorrectedWhereTheRightThingIsPlain() {
        propose(
                Scope.PAGE,
                """
                {"charts":[
                 {"dataset":"平台操作日志","type":"pie-donut","title":"模块占比","dimensions":["模块名称"],"measures":[{"field":"记录数*"}]},
                 {"dataset":"平台操作日志","type":"bar","title":"平均耗时","dimensions":["操作类型"],"measures":[{"field":"耗时占比","agg":"sum"}]},
                 {"dataset":"平台操作日志","type":"bar","title":"操作类型前 10","dimensions":["操作类型"],"measures":[{"field":"记录数*"}],"limit":10}]}
                """);
        Item ranked = chart("模块排行");
        assertThat(ranked.type()).isEqualTo("bar-horizontal");
        assertThat(ranked.limit()).isEqualTo(10);
        assertThat(chart("平均耗时").measures().get(0).agg()).isEqualTo("avg");
        // Four values are not a top ten.
        assertThat(chart("操作类型").limit()).isNull();
        assertThat(outline.notes()).hasSize(3).contains("「操作类型」一共只有 4 项，已全部显示");
    }

    /** Seen with a real model: right in what was meant, wrong in how it was written. */
    @Test
    void smallSlipsOfAProposalAreReadAsMeant() {
        propose(
                Scope.PAGE,
                """
                {"datasets":[],"charts":[
                 {"dataset":"用户维表","section":"人员构成","type":"bar","title":"近 30 天各部门用户","dimensions":["部门"],
                  "measures":[{"field":"部门","agg":"count_distinct","label":"部门数"}],"sort":{"field":"部门数","order":"desc"},"dateFilter":true},
                 {"dataset":"平台操作日志","type":"line","title":"近30天每日使用人数","dimensions":"操作时间","measures":[{"field":"操作人_copy","label":"使用人数"}]}]}
                """);
        assertThat(outline.part("2").section()).isEqualTo("人员构成");
        assertThat(outline.of("2").get(0).sort().field()).isEqualTo("部门");
        // The period can be changed on the page at any time.
        assertThat(outline.charts()).extracting(Item::title).noneMatch(t -> t.contains("30"));
        refusesProposal(
                "只能写 true 或 false",
                "{\"charts\":[{\"dataset\":\"部门表\",\"type\":\"indicator\",\"title\":\"x\",\"measures\":[{\"field\":\"记录数*\"}],\"dateFilter\":{\"recent\":7}}]}");
    }

    private void refusesProposal(String message, String text) {
        assertThatThrownBy(() -> propose(Scope.PAGE, text))
                .isInstanceOf(DatasetException.class)
                .hasMessageContaining(message);
    }

    /** Thirty days are one or two months: such a trend would be a dot or a line. */
    @Test
    void aMonthlyTrendDoesNotFollowAShortPeriod() {
        String monthly =
                "{%s\"charts\":[{\"dataset\":\"平台操作日志\",\"type\":\"line\",\"title\":\"每月操作次数\",\"dimensions\":[\"操作时间\"],\"measures\":[{\"field\":\"记录数*\"}],\"granularity\":\"month\",\"dateFilter\":true}]}";
        propose(Scope.PAGE, monthly.formatted(""));
        assertThat(outline.charts().get(0).dateFilter()).isFalse();
        assertThat(outline.notes()).anyMatch(n -> n.contains("不随日期筛选变化"));

        // Only the last 7 or 30 days are on offer: the page is kept, the period is not.
        outline = outliner().blank();
        propose(
                Scope.PAGE,
                monthly.formatted("\"dateFilter\":{\"recent\":12,\"unit\":\"month\"},"));
        assertThat(outline.charts()).hasSize(1);
        assertThat(outline.dateFilter().recent()).isEqualTo(30);
        assertThat(outline.notes()).anyMatch(n -> n.contains("近 7 天和近 30 天"));
        refuses("近 7 天和近 30 天", "{\"dateFilter\":{\"recent\":90}}");
        refuses("近 7 天和近 30 天", "{\"dateFilter\":{\"recent\":7,\"includeToday\":true}}");
        edit("{\"dateFilter\":{\"recent\":7}}");
        assertThat(outline.dateFilter().recent()).isEqualTo(7);
    }

    @Test
    void groupingByANumberIsPointedOut() throws Exception {
        log =
                data(
                        "1",
                        "访问日志",
                        10L,
                        List.of(),
                        categories(),
                        """
                        {"dimensionList":[{"id":"11","name":"仪表盘ID","groupType":"d","deType":0}],
                         "quotaList":[{"id":"-1","name":"记录数*","groupType":"q","deType":2,"summary":"count"}]}
                        """);
        outline = outliner().blank();
        propose(
                Scope.PAGE,
                "{\"charts\":[{\"dataset\":\"访问日志\",\"type\":\"bar\",\"title\":\"热门\",\"dimensions\":[\"仪表盘ID\"],\"measures\":[{\"field\":\"记录数*\"}]}]}");
        assertThat(outline.notes()).anyMatch(n -> n.contains("只显示编号"));
    }

    @Test
    void aProposalFillsEmptyBlocksOnlyUnlessAskedToReplace() {
        page();
        List<Item> before = outline.charts();
        String again =
                "{%s\"charts\":[{\"dataset\":\"部门表\",\"type\":\"indicator\",\"title\":\"部门数\",\"measures\":[{\"field\":\"记录数*\"}]}]}";
        assertThatThrownBy(() -> propose(Scope.PAGE, again.formatted("")))
                .hasMessageContaining("已经有图，原来的图没有动");
        assertThat(outline.charts()).isEqualTo(before);

        propose(Scope.PAGE, again.formatted("\"replace\":[\"部门表\"],"));
        assertThat(outline.of("3")).extracting(Item::title).containsExactly("部门数");
        assertThat(outline.of("1"))
                .isEqualTo(before.stream().filter(i -> i.dataset().equals("1")).toList());
    }

    @Test
    void aProposalStopsWhereThePageIsFull() {
        String card =
                "{\"dataset\":\"平台操作日志\",\"type\":\"indicator\",\"title\":\"次数%d\",\"measures\":[{\"field\":\"记录数*\"}]}";
        StringBuilder many = new StringBuilder();
        for (int i = 0; i < 9; i++) many.append(i == 0 ? "" : ",").append(card.formatted(i));
        var r = propose(Scope.PAGE, "{\"charts\":[" + many + "]}");
        assertThat(outline.charts()).hasSize(6);
        assertThat(r.refused()).hasSize(3).allMatch(x -> x.contains("一个数据集最多放 6 张图"));
    }

    // ---- editing ----

    @Test
    void anEditIsAllOrNothing() {
        page();
        String id = chart("操作次数").id();
        refuses(
                "大纲没有改动",
                "{\"update\":[{\"id\":\"%s\",\"title\":\"次数\"}],\"remove\":[\"c99\"]}"
                        .formatted(id));
        assertThat(outline.item(id).title()).isEqualTo("操作次数");
        refuses("没有任何改动", "{\"update\":[{\"id\":\"%s\",\"title\":\"操作次数\"}]}".formatted(id));
        refuses(
                "又改又删",
                "{\"update\":[{\"id\":\"%s\",\"title\":\"x\"}],\"remove\":[\"%s\"]}"
                        .formatted(id, id));
    }

    @Test
    void changingOneChartLeavesTheOthersAndKeepsItsTitleTrue() {
        page();
        List<Item> before = outline.charts();
        Item ranked = chart("模块操作次数前 10");
        edit("{\"update\":[{\"id\":\"%s\",\"limit\":5}]}".formatted(ranked.id()));
        assertThat(outline.item(ranked.id()).title()).isEqualTo("模块操作次数前 5");
        edit("{\"update\":[{\"id\":\"%s\",\"dimensions\":[\"操作类型\"]}]}".formatted(ranked.id()));
        assertThat(outline.item(ranked.id()).title()).isEqualTo("各操作类型平台操作次数");
        edit("{\"update\":[{\"id\":\"%s\",\"type\":\"line\"}]}".formatted(ranked.id()));
        assertThat(outline.item(ranked.id()).dimensions()).containsExactly("操作时间");
        assertThat(outline.charts().stream().filter(i -> !i.id().equals(ranked.id())).toList())
                .isEqualTo(before.stream().filter(i -> !i.id().equals(ranked.id())).toList());
    }

    @Test
    void thePlatformsOwnTitleFollowsAnotherChartTypeAndSomeonesOwnStays() {
        page();
        String ranked = chart("模块操作次数前 10").id();
        edit("{\"update\":[{\"id\":\"%s\",\"dimensions\":[\"操作类型\"]}]}".formatted(ranked));
        edit("{\"update\":[{\"id\":\"%s\",\"type\":\"pie-donut\"}]}".formatted(ranked));
        assertThat(outline.item(ranked).title()).isEqualTo("操作类型占比");
        edit("{\"update\":[{\"id\":\"%s\",\"type\":\"bar\"}]}".formatted(ranked));
        assertThat(outline.item(ranked).title()).isEqualTo("各操作类型平台操作次数");
        edit("{\"update\":[{\"id\":\"%s\",\"title\":\"大家在做什么\"}]}".formatted(ranked));
        edit("{\"update\":[{\"id\":\"%s\",\"type\":\"pie-donut\"}]}".formatted(ranked));
        assertThat(outline.item(ranked).title()).isEqualTo("大家在做什么");
    }

    @Test
    void whatWouldMisleadIsRefusedNotDrawn() {
        page();
        String ranked = chart("模块操作次数前 10").id();
        refuses(
                "环形图看不清",
                "{\"update\":[{\"id\":\"%s\",\"type\":\"pie-donut\"}]}".formatted(ranked));
        refuses(
                "请用平均",
                "{\"update\":[{\"id\":\"%s\",\"measures\":[{\"field\":\"耗时占比\",\"agg\":\"sum\"}]}]}"
                        .formatted(ranked));
        refuses(
                "不能只显示前几个",
                "{\"update\":[{\"id\":\"%s\",\"limit\":5}]}".formatted(chart("每日操作次数").id()));
        refuses(
                "趋势图要按日期画",
                "{\"update\":[{\"id\":\"%s\",\"dimensions\":[\"模块名称\"]}]}"
                        .formatted(chart("每日操作次数").id()));
        refuses(
                "指标卡和指标趋势图统一放在页面最上方",
                "{\"swap\":[[\"%s\",\"%s\"]]}".formatted(ranked, chart("操作次数").id()));
    }

    @Test
    void whatCannotBeDoneIsNamedNotIgnored() {
        page();
        String ranked = chart("模块操作次数前 10").id();
        refuses(
                "写在图的 filter 里",
                "{\"update\":[{\"id\":\"%s\",\"filters\":[{\"field\":\"操作类型\",\"value\":\"登录\"}]}]}"
                        .formatted(ranked));
        refuses("环比", "{\"update\":[{\"id\":\"%s\",\"compare\":\"mom\"}]}".formatted(ranked));
        refuses(
                "hour",
                "{\"update\":[{\"id\":\"%s\",\"granularity\":\"hour\"}]}"
                        .formatted(chart("每日操作次数").id()));
        refuses(
                "双轴只能用在按时间画的图上",
                "{\"update\":[{\"id\":\"%s\",\"type\":\"chart-mix\"}]}".formatted(ranked));
    }

    @Test
    void aTurnLimitedToADatasetOrAChartTouchesNothingElse() {
        page();
        Scope dataset = new Scope("1", null);
        refuses(dataset, "本轮只针对数据集「平台操作日志」", "{\"remove\":[\"%s\"]}".formatted(chart("区域占比").id()));
        refuses(dataset, "本轮只针对数据集", "{\"title\":\"新名\"}");
        refuses(
                dataset,
                "本轮只针对数据集",
                "{\"add\":[{\"dataset\":\"部门表\",\"type\":\"indicator\",\"title\":\"部门数\",\"measures\":[{\"field\":\"记录数*\"}]}]}");
        // Left out, the dataset is the one being talked about.
        edit(
                dataset,
                "{\"add\":[{\"type\":\"indicator\",\"title\":\"使用人数\",\"measures\":[{\"field\":\"操作人_copy\"}]}]}");
        assertThat(chart("使用人数").dataset()).isEqualTo("1");

        Scope one = new Scope(null, chart("区域占比").id());
        refuses(one, "只针对「区域占比」", "{\"remove\":[\"%s\"]}".formatted(chart("操作次数").id()));
        refuses(one, "只针对「区域占比」", "{\"dateFilter\":{\"recent\":7}}");
        edit(one, "{\"update\":[{\"id\":\"%s\",\"type\":\"pie\"}]}".formatted(one.chartId()));
        assertThat(outline.item(one.chartId()).type()).isEqualTo("pie");
        assertThatThrownBy(
                        () ->
                                propose(
                                        dataset,
                                        "{\"replace\":[\"*\"],\"charts\":[{\"type\":\"indicator\",\"title\":\"x\",\"measures\":[{\"field\":\"记录数*\"}]}]}"))
                .hasMessageContaining("本轮只针对数据集");
    }

    @Test
    void addingAndRemovingDatasetsKeepsTheChartsOfTheOthers() {
        page();
        var fewer = new DataEaseOutliner(json, builder, List.of(log, depts), TODAY).fit(outline);
        assertThat(fewer.datasets()).extracting(DataEaseOutline.Part::id).containsExactly("1", "3");
        assertThat(fewer.of("1")).isEqualTo(outline.of("1"));
        var back = outliner().fit(fewer);
        assertThat(back.of("2")).isEmpty();
        assertThat(back.part("2").dateField()).isEqualTo("创建时间");
    }

    // ---- without the model ----

    @Test
    void theOutlineByRulesUsesFieldTypesAlone() {
        var made =
                outliner()
                        .propose(
                                outline,
                                DataEaseRuleOutline.of(List.of(log, users, depts), null, TODAY),
                                Scope.PAGE,
                                DataEaseOutline.RULES);
        outline = made.outline();
        assertThat(made.refused()).isEmpty();
        assertThat(outline.origin()).isEqualTo(DataEaseOutline.RULES);
        for (Data d : List.of(log, users, depts))
            assertThat(outline.of(d.id())).as(d.name()).isNotEmpty();
        assertThat(outline.of("1"))
                .extracting(Item::type)
                .contains("indicator-trend", "area", "bar-horizontal", "pie-donut");
        assertThat(chart("每日平台操作次数").dateFilter()).isTrue();
        assertThat(chart("各模块平台操作次数前 10").limit()).isEqualTo(10);
        assertThat(outline.of("2")).filteredOn(Item::kpi).allMatch(i -> !i.dateFilter());
        // An order number is never added up.
        assertThat(outline.charts())
                .flatExtracting(Item::measures)
                .extracting(DataEaseDashboardSpec.Measure::field)
                .doesNotContain("订单编号");
        // The page can really be built from it.
        var sources =
                List.of(log, users, depts).stream()
                        .map(d -> new DataEaseCanvasBuilder.Source(d.id(), d.name(), d.fields()))
                        .toList();
        assertThat(builder.build(outline.spec(), sources, null).chartIds())
                .hasSize(outline.charts().size());
    }

    @Test
    void totalsPerCategoryAreAddedUpInsteadOfCountingTheirRows() throws Exception {
        Data totals =
                data(
                        "9",
                        "已发布仪表盘数量及访问量",
                        6L,
                        List.of(),
                        categories("租户名称", 6),
                        """
                        {"dimensionList":[{"id":"91","name":"租户名称","groupType":"d","deType":0}],
                         "quotaList":[
                          {"id":"92","name":"仪表盘数量","groupType":"q","deType":2,"summary":"sum"},
                          {"id":"93","name":"访问量","groupType":"q","deType":3,"summary":"sum"},
                          {"id":"-1","name":"记录数*","groupType":"q","deType":2,"summary":"count"}]}
                        """);
        var charts = DataEaseRuleOutline.charts(totals, TODAY, 2, false);
        assertThat(charts)
                .flatExtracting(DataEaseOutlineEdit.Add::measures)
                .extracting(DataEaseDashboardSpec.Measure::field)
                .containsExactly("仪表盘数量", "访问量", "仪表盘数量", "访问量");
        assertThat(charts)
                .extracting(DataEaseOutlineEdit.Add::type)
                .containsExactly("indicator", "indicator", "pie-donut", "bar-horizontal");
        var titled =
                new DataEaseOutliner(json, builder, List.of(totals), TODAY)
                        .propose(
                                new DataEaseOutliner(json, builder, List.of(totals), TODAY).blank(),
                                DataEaseRuleOutline.of(List.of(totals), null, TODAY),
                                Scope.PAGE,
                                DataEaseOutline.RULES)
                        .outline();
        assertThat(titled.charts())
                .extracting(Item::title)
                .containsExactly("仪表盘数量", "访问量", "各租户仪表盘数量占比", "各租户访问量");
        // A log of the same name has many rows for each value and is counted.
        Data visits =
                new Data(
                        "9",
                        "访问量",
                        totals.fields(),
                        new DataEaseDatasetProfile(
                                "9", "访问量", true, 900L, List.of(), List.of(), Map.of("租户名称", 6)));
        assertThat(DataEaseRuleOutline.main(visits).field()).isEqualTo("记录数*");
    }

    @Test
    void suggestionsGoBeyondWhatAFirstOutlineShows() throws Exception {
        Data people =
                data(
                        "8",
                        "用户维表",
                        2000L,
                        List.of(),
                        categories("jg_name", 10, "zw", 21, "bm_name", 21, "type", 2),
                        """
                        {"dimensionList":[
                          {"id":"81","name":"jg_name","groupType":"d","deType":0},
                          {"id":"82","name":"zw","groupType":"d","deType":0},
                          {"id":"83","name":"bm_name","groupType":"d","deType":0},
                          {"id":"84","name":"type","groupType":"d","deType":0}],
                         "quotaList":[{"id":"-1","name":"记录数*","groupType":"q","deType":2,"summary":"count"}]}
                        """);
        var outliner = new DataEaseOutliner(json, builder, List.of(people), TODAY);
        outline =
                outliner.propose(
                                outliner.blank(),
                                DataEaseRuleOutline.of(List.of(people), null, TODAY),
                                Scope.PAGE,
                                DataEaseOutline.RULES)
                        .outline();
        assertThat(outline.charts()).extracting(Item::title).contains("各 zw 的用户数前 10", "type 占比");
        assertThat(
                        new DataEaseOutliner(json, builder, List.of(people), TODAY)
                                .suggest(outline, "8"))
                .extracting(DataEaseOutliner.Suggestion::title)
                .containsExactly("各 bm_name 的用户数前 10", "用户维表明细");
    }

    @Test
    void suggestionsAreChartsThatAreNotThereYet() {
        page();
        var suggested = outliner().suggest(outline, "1");
        assertThat(suggested).isNotEmpty().hasSizeLessThanOrEqualTo(3);
        int before = outline.charts().size();
        for (var s : suggested) {
            assertThat(outline.charts()).noneMatch(i -> i.title().equals(s.title()));
            outline =
                    outliner()
                            .apply(
                                    outline,
                                    new DataEaseOutlineEdit(
                                            null,
                                            null,
                                            null,
                                            null,
                                            null,
                                            null,
                                            List.of(s.add()),
                                            null,
                                            null),
                                    Scope.PAGE)
                            .outline();
        }
        // The key figures take the place of the card that showed one of them.
        assertThat(suggested).extracting(s -> s.add().type()).contains("indicator-trend");
        assertThat(outline.charts()).hasSize(before + suggested.size() - 1);

        // Drawn as something else a chart still tells the same.
        Item trend =
                outline.of("1").stream()
                        .filter(i -> "area".equals(i.type()))
                        .findFirst()
                        .orElseThrow();
        outline =
                outliner()
                        .apply(
                                outline,
                                DataEaseSpecReader.read(
                                        json,
                                        "{\"update\":[{\"id\":\""
                                                + trend.id()
                                                + "\",\"type\":\"bar\"}]}",
                                        DataEaseOutlineEdit.class),
                                Scope.PAGE)
                        .outline();
        assertThat(outliner().suggest(outline, "1"))
                .noneMatch(s -> s.title().equals(trend.title()));

        // Nor is it another chart once its rows are counted by a number that is never empty.
        outline =
                outliner()
                        .apply(
                                outline,
                                DataEaseSpecReader.read(
                                        json,
                                        "{\"update\":[{\"id\":\""
                                                + trend.id()
                                                + "\",\"title\":\"走势\",\"measures\":[{\"field\":\"订单编号\",\"agg\":\"count\"}]}]}",
                                        DataEaseOutlineEdit.class),
                                Scope.PAGE)
                        .outline();
        assertThat(outliner().suggest(outline, "1"))
                .noneMatch(s -> s.add().dimensions().equals(List.of("操作时间")));
    }

    // ---- the page's look and layout ----

    @Test
    void anOutlineCarriesTheLookAndTheLayoutOfThePage() {
        DataEaseOutline outline = outliner().blank();
        assertThat(outline.theme()).isEqualTo("light");
        assertThat(outline.layout()).isEqualTo("overview");
        var edit =
                DataEaseSpecReader.read(
                        json,
                        "{\"theme\":\"深色\",\"layout\":\"ranking\"}",
                        DataEaseOutlineEdit.class);
        var done = outliner().apply(outline, edit, Scope.PAGE);
        assertThat(done.outline().theme()).isEqualTo("dark");
        assertThat(done.outline().layout()).isEqualTo("ranking");
        assertThat(done.changed()).containsExactly("整页外观换成深色", "整页版式换成排名");
        assertThat(done.outline().numbered(5, 4).theme()).isEqualTo("dark");
        assertThat(done.outline().status(DataEaseOutline.Status.BUILT).layout())
                .isEqualTo("ranking");
        assertThatThrownBy(() -> outliner().apply(done.outline(), edit, Scope.PAGE))
                .hasMessageContaining("没有任何改动");
        String one = outline.datasets().get(0).id();
        assertThatThrownBy(() -> outliner().apply(outline, edit, new Scope(one, null)))
                .hasMessageContaining("本轮只针对数据集");
        var unknown =
                DataEaseSpecReader.read(json, "{\"theme\":\"红色\"}", DataEaseOutlineEdit.class);
        assertThatThrownBy(() -> outliner().apply(outline, unknown, Scope.PAGE))
                .hasMessageContaining("没有外观「红色」")
                .hasMessageContaining("大纲没有改动");
    }

    // ---- words and field names ----

    @Test
    void fieldNamesTellWhatMayBeAddedUp() {
        for (String id : List.of("用户ID", "订单编号", "user_id", "手机号", "身份证号"))
            assertThat(DataEaseFieldRules.identifier(id)).as(id).isTrue();
        for (String ratio : List.of("转化率", "耗时占比", "单价"))
            assertThat(DataEaseFieldRules.ratio(ratio)).as(ratio).isTrue();
        for (String amount : List.of("访问次数", "销售额", "收入"))
            assertThat(DataEaseFieldRules.additive(amount)).as(amount).isTrue();
        for (String code : List.of("订单编号", "转化率", "状态码"))
            assertThat(DataEaseFieldRules.additive(code)).as(code).isFalse();
        assertThat(DataEaseFieldRules.dateRole("入库时间")).isEqualTo(DateRole.LOADED);
        assertThat(DataEaseFieldRules.dateRole("created_at")).isEqualTo(DateRole.CREATED);
        assertThat(DataEaseFieldRules.dateRole("服务日期")).isEqualTo(DateRole.BUSINESS);
    }

    @Test
    void titlesStayTrueWhenTheChartChanges() {
        assertThat(DataEaseWords.added("用户总数（累计）", true)).isEqualTo("新增用户数");
        assertThat(DataEaseWords.regrouped("每日访问次数", "month")).isEqualTo("每月访问次数");
        assertThat(DataEaseWords.limited("部门 Top 10", 5)).isEqualTo("部门 Top 5");
        assertThat(DataEaseWords.limited("模块操作次数前 10", null)).isEqualTo("模块操作次数");
        assertThat(DataEaseWords.limited("部门人数", 5)).isEqualTo("部门人数");
        // A title that already counts what it shows is not told again, and stays true.
        var ten = List.of(new Filter("bm_name", "in", names(10)));
        var five = List.of(new Filter("bm_name", "in", names(5)));
        for (String said : List.of("人数最多的 10 个部门", "部门人数前 10", "部门 Top 10", "10个部门的人数"))
            assertThat(DataEaseWords.filtered(said, ten)).isEqualTo(said);
        assertThat(DataEaseWords.filtered("部门人数", ten)).isEqualTo("部门人数（其中 10 个）");
        assertThat(DataEaseWords.filtered("近 10 天各部门人数", ten)).endsWith("（其中 10 个）");
        assertThat(DataEaseWords.filtered("人数最多的 110 个部门", ten)).endsWith("（其中 10 个）");
        assertThat(DataEaseWords.recounted("2026 年人数最多的 10 个部门", ten, five))
                .isEqualTo("2026 年人数最多的 5 个部门");
        assertThat(DataEaseWords.recounted("部门人数前 10", ten, five)).isEqualTo("部门人数前 5");
        assertThat(DataEaseWords.recounted("部门人数", ten, five)).isNull();
    }

    private static List<String> names(int n) {
        return java.util.stream.IntStream.range(0, n).mapToObj(i -> "很长的部门名称" + i).toList();
    }
}
