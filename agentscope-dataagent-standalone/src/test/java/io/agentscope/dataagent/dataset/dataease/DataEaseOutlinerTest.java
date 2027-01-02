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
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Sort;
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
                        List.of(new DateField("操作时间", DateRole.BUSINESS, false)),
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
                                new DateField("创建时间", DateRole.CREATED, false),
                                new DateField("入库时间", DateRole.LOADED, false)),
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
                new DataEaseDatasetProfile(id, name, true, dates, List.of(), categories));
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
        return propose("用指标卡", scope, text);
    }

    private DataEaseOutliner.Result propose(String said, Scope scope, String text) {
        var r =
                outliner()
                        .reading(null, said)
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

    /** A page whose user asked for all users there are. */
    private void page() {
        propose(
                "用指标卡，用户看累计总数",
                Scope.PAGE,
                """
                {"title":"平台使用情况","charts":[
                 {"dataset":"平台操作日志","type":"indicator","title":"操作次数","measures":[{"field":"记录数*"}]},
                 {"dataset":"平台操作日志","type":"area","title":"每日操作次数","dimensions":["操作时间"],"measures":[{"field":"记录数*"}]},
                 {"dataset":"平台操作日志","type":"bar-horizontal","title":"模块操作次数前 10","dimensions":["模块名称"],"measures":[{"field":"记录数*"}],"limit":10},
                 {"dataset":"用户维表","type":"indicator","title":"用户总数","measures":[{"field":"用户ID_copy"}],"dateFilter":false},
                 {"dataset":"用户维表","type":"pie-donut","title":"用户类型占比","dimensions":["用户类型"],"measures":[{"field":"记录数*"}],"dateFilter":false},
                 {"dataset":"部门表","type":"pie-donut","title":"区域占比","dimensions":["区域"],"measures":[{"field":"记录数*"}]}]}
                """);
    }

    // ---- when the date filter applies ----

    private static State state(String dataset, DateField... dates) {
        return DataEaseDateLink.of(
                        new DataEaseDatasetProfile(
                                "1", dataset, true, List.of(dates), List.of(), Map.of()),
                        null)
                .state();
    }

    @Test
    void onlyADatasetWithADateFieldCanFollowTheDateFilterAndNotEveryOneShould() {
        assertThat(state("平台操作日志", new DateField("操作时间", DateRole.BUSINESS, false)))
                .isEqualTo(State.LINKABLE);
        assertThat(state("用户维表", new DateField("创建时间", DateRole.CREATED, false)))
                .isEqualTo(State.CREATED_ONLY);
        // The rows of a log were created when the thing happened.
        assertThat(state("问答日志", new DateField("创建时间", DateRole.CREATED, false)))
                .isEqualTo(State.LINKABLE);
        assertThat(state("收入汇总", new DateField("账期", DateRole.BUSINESS, true)))
                .isEqualTo(State.MONTHLY);
        assertThat(state("部门表")).isEqualTo(State.NO_DATE_FIELD);
    }

    @Test
    void anOutlineSavedWhenStandstillsWereCheckedCanStillBeRead() throws Exception {
        // Saved outlines carry the old state; it is worked out anew from the fields anyway.
        assertThat(json.readValue("\"STALE\"", State.class)).isEqualTo(State.LINKABLE);
    }

    @Test
    void aDateStoredAsTextSaysWhatToDoAboutIt() {
        var link =
                DataEaseDateLink.of(
                        new DataEaseDatasetProfile(
                                "1", "收入", true, List.of(), List.of("统计日期"), Map.of()),
                        null);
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
    void aProposalLinksLogsAndKeepsTheTotalsAskedFor() {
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

    /** Counting a whole dataset is only done for somebody who wants to know. */
    @Test
    void whatNobodyAskedForStaysWithinThePagesDays() {
        String text =
                """
                {"charts":[
                 {"dataset":"用户维表","type":"indicator","title":"用户总数","measures":[{"field":"用户ID_copy"}]%s},
                 {"dataset":"平台操作日志","type":"line","title":"每月操作次数","dimensions":["操作时间"],"measures":[{"field":"记录数*"}],"granularity":"month","dateFilter":false}]}
                """;
        propose("看看用得怎么样，用指标卡", Scope.PAGE, text.formatted(""));
        assertThat(chart("新增用户数").dateFilter()).isTrue();
        assertThat(chart("每日操作次数").dateFilter()).isTrue();
        assertThat(chart("每日操作次数").granularity()).isEqualTo("day");
        assertThat(outline.notes()).anyMatch(n -> n.contains("改为按天看") && n.contains("需要时直接说"));

        outline = outliner().blank();
        propose("看看用得怎么样，用指标卡", Scope.PAGE, text.formatted(",\"dateFilter\":false"));
        assertThat(chart("新增用户数").dateFilter()).isTrue();
        assertThat(outline.notes()).anyMatch(n -> n.contains("没有点名要全部数据"));

        outline = outliner().blank();
        propose("用户一共有多少，操作次数按月看", Scope.PAGE, text.formatted(",\"dateFilter\":false"));
        assertThat(chart("用户总数（累计）").dateFilter()).isFalse();
        assertThat(chart("每月操作次数").granularity()).isEqualTo("month");
        assertThat(outline.charts()).noneMatch(Item::dateFilter);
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
        Item ranked = chart("模块排行前 10");
        assertThat(ranked.type()).isEqualTo("bar-horizontal");
        assertThat(ranked.limit()).isEqualTo(10);
        assertThat(chart("平均耗时前 10").measures().get(0).agg()).isEqualTo("avg");
        // The sample shows four kinds, which does not say there are no more.
        assertThat(chart("操作类型前 10").limit()).isEqualTo(10);
        assertThat(outline.notes()).hasSize(2).anyMatch(n -> n.contains("样例里就有 17 种"));
    }

    @Test
    void aRankingIsCutOffWhateverTheSampleShowsAndItsTitleSaysSo() {
        // Three regions in the sample may be two hundred in the dataset.
        propose(
                Scope.PAGE,
                """
                {"charts":[
                 {"dataset":"部门表","type":"bar","title":"区域前 10","dimensions":["区域"],"measures":[{"field":"记录数*"}],"limit":10},
                 {"dataset":"部门表","type":"bar-horizontal","title":"各区域部门数","dimensions":["区域"],"measures":[{"field":"记录数*"}]},
                 {"dataset":"部门表","type":"bar","title":"部门最多的区域","dimensions":["区域"],"measures":[{"field":"记录数*"}],"limit":5},
                 {"dataset":"部门表","type":"bar","title":"全部区域","dimensions":["区域"],"measures":[{"field":"记录数*"}],"limit":0}]}
                """);
        assertThat(chart("区域前 10").limit()).isEqualTo(10);
        assertThat(chart("部门最多的区域前 5").limit()).isEqualTo(5);
        assertThat(chart("各区域部门数前 10").limit()).isEqualTo(10);
        assertThat(chart("全部区域").limit()).isNull();
        assertThat(outline.notes()).isEmpty();
    }

    /** Twenty rows that nobody asked for look like all there are. */
    @Test
    void aDetailTableIsOnlyCutOffByPeople() {
        String table =
                """
                {"charts":[{"dataset":"平台操作日志","type":"table-info","title":"操作明细","dimensions":["操作时间","模块名称"],"limit":20}]}
                """;
        propose(Scope.PAGE, table);
        assertThat(chart("操作明细").limit()).isNull();
        // Whoever opens it sees what happened last, not the oldest day.
        assertThat(chart("操作明细").sort()).isEqualTo(new Sort("操作时间", "desc"));
        for (String said : List.of("看看近 30 天的操作明细，加一条 1500 的目标线", "部门前 10，再加操作明细")) {
            outline = outliner().blank();
            propose(said, Scope.PAGE, table);
            assertThat(chart("操作明细").limit()).as(said).isNull();
        }
        for (String said : List.of("操作明细只看 20 条", "列出最近二十条操作", "操作明细，前 20")) {
            outline = outliner().blank();
            propose(said, Scope.PAGE, table);
            assertThat(chart("操作明细").limit()).as(said).isEqualTo(20);
        }
        String id = chart("操作明细").id();
        var hundred =
                DataEaseSpecReader.read(
                        json,
                        "{\"update\":[{\"id\":\"%s\",\"limit\":100}]}".formatted(id),
                        DataEaseOutlineEdit.class);
        assertThat(outliner().apply(outline, hundred, Scope.PAGE).outline().item(id).limit())
                .isEqualTo(100);
        assertThatThrownBy(
                        () ->
                                outliner()
                                        .reading(null, "明细表按时间排一下")
                                        .apply(outline, hundred, Scope.PAGE))
                .hasMessageContaining("没有任何改动");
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
        propose("看看每月的操作次数", Scope.PAGE, monthly.formatted(""));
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
        assertThat(outline.item(ranked.id()).title()).isEqualTo("各操作类型平台操作次数前 10");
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
        assertThat(outline.item(ranked).title()).isEqualTo("各操作类型平台操作次数前 10");
        edit("{\"update\":[{\"id\":\"%s\",\"title\":\"大家在做什么\"}]}".formatted(ranked));
        edit("{\"update\":[{\"id\":\"%s\",\"type\":\"pie-donut\"}]}".formatted(ranked));
        assertThat(outline.item(ranked).title()).isEqualTo("大家在做什么");
    }

    /** The name people gave a table is about its rows; another column does not make it wrong. */
    @Test
    void anotherColumnLeavesTheNameSomeoneGave() {
        page();
        String id = chart("模块操作次数前 10").id();
        edit(
                """
                {"update":[{"id":"%s","type":"table-normal","title":"用得最多的模块"}]}
                """
                        .formatted(id));
        String columns =
                """
                {"update":[{"id":"%s","measures":[%s]}]}
                """;
        String times = "{\"field\":\"记录数*\",\"agg\":\"count\",\"label\":\"操作次数\"}";
        String people = "{\"field\":\"操作人_copy\",\"agg\":\"count_distinct\",\"label\":\"使用人数\"}";
        edit(columns.formatted(id, times + "," + people));
        assertThat(outline.item(id).measures()).hasSize(2);
        assertThat(outline.item(id).title()).isEqualTo("用得最多的模块");
        edit(columns.formatted(id, times));
        assertThat(outline.item(id).title()).isEqualTo("用得最多的模块");
        // Ranked by something else, the name may say what is no longer true.
        edit(columns.formatted(id, people));
        assertThat(outline.item(id).title()).isEqualTo("模块汇总");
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
                                DataEaseRuleOutline.of(List.of(log, users, depts), null),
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
        assertThat(outline.of("2"))
                .filteredOn(Item::kpi)
                .isNotEmpty()
                .allMatch(i -> i.dateFilter() && i.title().startsWith("新增"));
        // Without a date there is only everything.
        assertThat(outline.of("3")).noneMatch(Item::dateFilter);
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
    void aDatasetThatAnswersSlowlyGetsTheTwoMostTellingCharts() {
        var charts =
                DataEaseRuleOutline.of(List.of(log, depts), List.of(log, depts), null, "1"::equals)
                        .charts();
        assertThat(charts)
                .filteredOn(a -> "1".equals(a.dataset()))
                .extracting(DataEaseOutlineEdit.Add::type)
                .containsExactly("indicator-trend", "area");
        assertThat(charts)
                .filteredOn(a -> "3".equals(a.dataset()))
                .isEqualTo(
                        DataEaseRuleOutline.of(List.of(log, depts), null).charts().stream()
                                .filter(a -> "3".equals(a.dataset()))
                                .toList());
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
        totals =
                new Data(
                        totals.id(),
                        totals.name(),
                        totals.fields(),
                        new DataEaseDatasetProfile(
                                "9",
                                totals.name(),
                                true,
                                List.of(),
                                List.of(),
                                categories("租户名称", 6),
                                List.of(),
                                true));
        var charts = DataEaseRuleOutline.charts(totals, 2, false);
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
                                DataEaseRuleOutline.of(List.of(totals), null),
                                Scope.PAGE,
                                DataEaseOutline.RULES)
                        .outline();
        assertThat(titled.charts())
                .extracting(Item::title)
                .containsExactly("仪表盘数量", "访问量", "各租户仪表盘数量占比", "各租户访问量前 10");
        // A log of the same name has many rows for each value and is counted.
        Data visits =
                new Data(
                        "9",
                        "访问量",
                        totals.fields(),
                        new DataEaseDatasetProfile(
                                "9", "访问量", true, List.of(), List.of(), Map.of("租户名称", 6)));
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
                                DataEaseRuleOutline.of(List.of(people), null),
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
    void aDurationKeptAsTextIsNoGroup() throws Exception {
        Data tasks =
                data(
                        "8",
                        "任务执行记录",
                        2000L,
                        List.of(),
                        categories("耗时", 20, "项目名称", 12),
                        """
                        {"dimensionList":[
                          {"id":"81","name":"耗时","groupType":"d","deType":0},
                          {"id":"82","name":"项目名称","groupType":"d","deType":0}],
                         "quotaList":[{"id":"-1","name":"记录数*","groupType":"q","deType":2,"summary":"count"}]}
                        """);
        assertThat(DataEaseRuleOutline.charts(tasks, 2, true))
                .filteredOn(a -> a.type().startsWith("bar"))
                .extracting(DataEaseOutlineEdit.Add::dimensions)
                .containsExactly(List.of("项目名称"));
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
        assertThat(outline.palette()).isEqualTo("follow");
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

    // ---- values nobody can list completely ----

    /** Values of the last thirty days: there may be others in older rows. */
    private DataEaseOutliner recent(String... values) {
        var known =
                new DataEaseFilterRules.Values() {
                    @Override
                    public List<String> of(String field) {
                        return List.of(values);
                    }

                    @Override
                    public List<String> like(String field, String text) {
                        return List.of(values).stream().filter(v -> v.contains(text)).toList();
                    }

                    @Override
                    public List<String> top(
                            String field,
                            DataEaseDashboardSpec.Measure by,
                            List<Filter> filter,
                            int count) {
                        return null;
                    }
                };
        Data d = new Data(log.id(), log.name(), log.fields(), log.profile(), known);
        return new DataEaseOutliner(json, builder, List.of(d, users, depts), TODAY);
    }

    @Test
    void aValueNotSeenLatelyIsTakenFromPeopleButNotFromTheAssistant() {
        page();
        var only =
                DataEaseSpecReader.read(
                        json,
                        "{\"update\":[{\"id\":\"%s\",\"filter\":[{\"field\":\"操作类型\",\"op\":\"in\",\"values\":[\"归档\"]}]}]}"
                                .formatted(chart("模块操作次数前 10").id()),
                        DataEaseOutlineEdit.class);

        var typed = recent("登录", "导出").apply(outline, only, Scope.PAGE);
        assertThat(typed.outline().item(chart("模块操作次数前 10").id()).filter())
                .containsExactly(new Filter("操作类型", "in", List.of("归档")));
        assertThat(typed.outline().notes().toString() + typed.changed())
                .contains("没能确认「操作类型」里有没有「归档」");

        assertThatThrownBy(
                        () ->
                                recent("登录", "导出")
                                        .reading(null, "只看归档的")
                                        .apply(outline, only, Scope.PAGE))
                .hasMessageContaining("近 30 天的「操作类型」里没有「归档」")
                .hasMessageContaining("登录、导出")
                .hasMessageContaining("请用户在这张图的“只看”里自己填");
    }

    // ---- titles that list what a condition leaves out ----

    @Test
    void aTitleThatListsKindsNamesOnlyThoseThatAreLeft() {
        var only = List.of(new Filter("用户类型", "in", List.of("外协")));
        var known = List.of("正式", "外协", "实习", "外协驻场");
        for (String[] t :
                new String[][] {
                    {"正式与外协人数", "外协人数"},
                    {"每日新增外协、正式和实习人数", "每日新增外协人数"},
                    {"各部门外协 / 正式人数前 10（新增）", "各部门外协人数前 10（新增）"},
                    // Nothing to tell apart, or no list at all.
                    {"外协与费用", "外协与费用"},
                    {"正式与实习人数", "正式与实习人数"},
                    {"各部门人数", "各部门人数"},
                    {"正式与外协驻场人数", "正式与外协驻场人数"},
                })
            assertThat(DataEaseWords.narrowed(t[0], only, f -> known)).as(t[0]).isEqualTo(t[1]);
        var without = List.of(new Filter("用户类型", "not_in", List.of("实习")));
        assertThat(DataEaseWords.narrowed("正式、外协与实习人数", without, f -> known)).isEqualTo("正式、外协人数");
        // Values that could not be read are no reason to guess.
        assertThat(DataEaseWords.narrowed("正式与外协人数", only, f -> null)).isEqualTo("正式与外协人数");
        assertThat(
                        DataEaseWords.narrowed(
                                "各部门人数",
                                only,
                                f -> {
                                    throw new AssertionError("nothing to look up");
                                }))
                .isEqualTo("各部门人数");
    }

    @Test
    void onePageAboutOneKindIsCalledSo() {
        var rules = recent("登录", "导出");
        String a = log.id();
        List<Filter> none = List.of();
        var login = List.of(new Filter("操作类型", "in", List.of("登录")));
        var export = List.of(new Filter("操作类型", "in", List.of("导出")));
        var both = covered(a, none, none);
        assertThat(rules.pageTitle("登录与导出情况", both, covered(a, login, login))).isEqualTo("登录情况");
        // One chart still shows both.
        assertThat(rules.pageTitle("登录与导出情况", both, covered(a, login, none))).isEqualTo("登录与导出情况");
        // The last chart about both is taken away.
        assertThat(rules.pageTitle("登录与导出情况", covered(a, login, none), covered(a, login)))
                .isEqualTo("登录情况");
        assertThat(rules.pageTitle("登录情况", covered(a, login), covered(a, export)))
                .isEqualTo("导出情况");
        // What to call it with both again is not for the platform to make up.
        assertThat(rules.pageTitle("登录情况", covered(a, login, login), both)).isEqualTo("登录情况");
        assertThat(DataEaseOutliner.tooNarrow("登录情况", covered(a, login, login), both))
                .contains("各图不再只看「操作类型」为登录", "「登录情况」没有跟着改");
        assertThat(DataEaseOutliner.tooNarrow("使用概况", covered(a, login, login), both)).isNull();
        assertThat(
                        DataEaseOutliner.tooNarrow(
                                "登录情况", covered(a, login, login), covered(a, login, none)))
                .isNull();
        // Somebody called it so although that was settled before.
        assertThat(rules.pageTitle("登录与导出情况", covered(a, login), covered(a, login, login)))
                .isEqualTo("登录与导出情况");
    }

    @Test
    void anOutlineMadeAnewAboutOneKindLosesTheOtherInItsName() {
        String wish =
                """
                {%s"charts":[{"dataset":"平台操作日志","type":"bar","title":"登录与导出次数前 5",
                 "dimensions":["模块名称"],"measures":[{"field":"记录数*"}],"limit":5%s}]}\
                """;
        var first = read(wish.formatted("\"title\":\"登录与导出情况\",", ""));
        outline = recent("登录", "导出").propose(outline, first, Scope.PAGE, "model").outline();
        assertThat(outline.title()).isEqualTo("登录与导出情况");
        var login = ",\"filter\":[{\"field\":\"操作类型\",\"op\":\"in\",\"values\":[\"登录\"]}]";
        var again = read(wish.formatted("\"replace\":[\"*\"],", login));
        var r = recent("登录", "导出").propose(outline, again, Scope.PAGE, "model");
        assertThat(r.outline().title()).isEqualTo("登录情况");
        assertThat(r.changed()).contains("看板名称改为「登录情况」");
        assertThat(r.outline().charts().get(0).title()).isEqualTo("登录次数前 5");
        // A name given along with it is kept.
        var called = read(wish.formatted("\"title\":\"登录与导出对照\",\"replace\":[\"*\"],", login));
        assertThat(
                        recent("登录", "导出")
                                .propose(outline, called, Scope.PAGE, "model")
                                .outline()
                                .title())
                .isEqualTo("登录与导出对照");
    }

    @Test
    void anOldTitleWrittenOutAgainStillFollowsTheCondition() {
        outline =
                recent("登录", "导出")
                        .propose(
                                outline,
                                read(
                                        """
                                        {"charts":[{"dataset":"平台操作日志","type":"bar","title":"登录与导出次数前 5",
                                         "dimensions":["模块名称"],"measures":[{"field":"记录数*"}],"limit":5}]}\
                                        """),
                                Scope.PAGE,
                                "model")
                        .outline();
        String id = outline.charts().get(0).id();
        String only =
                """
                {"update":[{"id":"%s","title":"%s","filter":[{"field":"操作类型","op":"in","values":["登录"]}]}]}\
                """;
        for (String[] t : new String[][] {{"登录与导出次数前 5", "登录次数前 5"}, {"登录与导出对照", "登录与导出对照"}})
            assertThat(
                            recent("登录", "导出")
                                    .apply(
                                            outline,
                                            DataEaseSpecReader.read(
                                                    json,
                                                    only.formatted(id, t[0]),
                                                    DataEaseOutlineEdit.class),
                                            Scope.PAGE)
                                    .outline()
                                    .item(id)
                                    .title())
                    .isEqualTo(t[1]);
    }

    private DataEaseOutlineEdit.Proposal read(String text) {
        return DataEaseSpecReader.read(json, text, DataEaseOutlineEdit.Proposal.class);
    }

    @SafeVarargs
    private static List<DataEaseOutliner.Covered> covered(String dataset, List<Filter>... filters) {
        return java.util.Arrays.stream(filters)
                .map(f -> new DataEaseOutliner.Covered(dataset, f))
                .toList();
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
        assertThat(DataEaseWords.howMany("一共有多少", true)).isEqualTo("新增了多少");
        assertThat(DataEaseWords.howMany("新增了多少", false)).isEqualTo("一共有多少");
        assertThat(DataEaseWords.howMany("哪个部门人最多", true)).isEqualTo("哪个部门人最多");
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

    // ---- colours ----

    @Test
    void aChartOfTheOutlineKeepsItsOwnColoursUntilTheyAreTakenOff() {
        propose(
                Scope.PAGE,
                "{\"charts\":[{\"dataset\":\"平台操作日志\",\"type\":\"bar-horizontal\",\"title\":\"模块操作次数\",\"dimensions\":[\"模块名称\"],\"measures\":[{\"field\":\"记录数*\"}]}]}");
        String id = outline.charts().get(0).id();
        var green = edit("{\"update\":[{\"id\":\"" + id + "\",\"color\":\"绿色\"}]}");
        assertThat(green.changed()).singleElement().asString().endsWith("：颜色换成绿色");
        assertThat(outline.item(id).paint().color()).isEqualTo("#2E9B5B");
        assertThat(outline.spec().charts().get(0).paint()).isEqualTo(outline.item(id).paint());
        var dark = edit("{\"theme\":\"dark\",\"palette\":\"forest\"}");
        assertThat(dark.changed()).containsExactly("整页外观换成深色", "整页配色换成森林");
        assertThat(dark.outline().notes()).contains("有 1 张图单独换过颜色，没有跟着变");
        assertThat(outline.spec().palette()).isEqualTo("forest");
        edit(
                "{\"update\":[{\"id\":\""
                        + id
                        + "\",\"series\":\"操作类型\",\"colorOf\":{\"登录\":\"红色\"}}]}");
        assertThat(outline.item(id).paint().parts()).containsEntry("登录", "#E0524D");
        // Without the split there is nothing left to colour.
        edit("{\"update\":[{\"id\":\"" + id + "\",\"series\":\"\"}]}");
        assertThat(outline.item(id).paint().parts()).isEmpty();
        edit("{\"update\":[{\"id\":\"" + id + "\",\"color\":\"\"}]}");
        assertThat(outline.item(id).paint()).isNull();
    }
}
