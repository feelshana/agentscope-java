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
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.agentscope.dataagent.dataset.DatasetException;
import io.agentscope.dataagent.dataset.dataease.DataEaseCanvasBuilder.Source;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardService.DatasetRef;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** Looks change colours, layouts change places; neither touches what a chart shows. */
class DataEaseLookTest {
    private static final String CHARTS =
            """
            [{"type":"indicator","title":"用户总数","measures":[{"field":"记录数*","agg":"count"}],"dateFilter":false,"section":"核心指标"},
             {"type":"line","title":"每日新增","dimensions":["创建时间"],"measures":[{"field":"记录数*","agg":"count"}],"granularity":"day","section":"用户"},
             {"type":"area","title":"每月新增","dimensions":["创建时间"],"measures":[{"field":"记录数*","agg":"count"}],"granularity":"month","section":"用户"},
             {"type":"bar-horizontal","title":"部门排行","dimensions":["部门"],"measures":[{"field":"记录数*","agg":"count"}],"limit":10,"section":"用户"},
             {"type":"pie-donut","title":"用户类型占比","dimensions":["用户类型"],"measures":[{"field":"记录数*","agg":"count"}],"section":"用户"},
             {"type":"table-normal","title":"部门明细","dimensions":["部门"],"measures":[{"field":"记录数*","agg":"count"}],"section":"明细"}]
            """;

    private final ObjectMapper json = new ObjectMapper();
    private DataEaseCanvasBuilder builder;
    private JsonNode fields;

    @BeforeEach
    void setUp() throws Exception {
        builder =
                new DataEaseCanvasBuilder(json, "dataease/defaults-selfreport-20261219.json")
                        .withClock(
                                Clock.fixed(Instant.parse("2026-12-25T03:00:00Z"), ZoneOffset.UTC));
        fields =
                json.readTree(
                        """
                        {"dimensionList":[
                          {"id":"1","name":"部门","groupType":"d","deType":0,"summary":"count","sort":"none"},
                          {"id":"2","name":"用户类型","groupType":"d","deType":0,"summary":"count","sort":"none"},
                          {"id":"3","name":"创建时间","groupType":"d","deType":1,"summary":"count","sort":"none","dateStyle":"y_M_d"}],
                         "quotaList":[{"id":"-1","name":"记录数*","groupType":"q","deType":2,"summary":"count","sort":"none"}]}
                        """);
    }

    private ObjectNode page(String look) {
        DataEaseCanvasBuilder.Canvas canvas =
                builder.build(
                        DataEaseSpecReader.read(
                                json,
                                "{\"title\":\"用户构成\",\"dateFilter\":{\"fields\":{\"用户维表\":\"创建时间\"},\"recent\":30},"
                                        + look
                                        + "\"charts\":"
                                        + CHARTS
                                        + "}",
                                DataEaseDashboardSpec.class),
                        List.of(new Source("900", "用户维表", fields)),
                        "800");
        ObjectNode out = json.createObjectNode();
        out.put("name", "用户构成");
        out.put("canvasStyleData", canvas.canvasStyleData());
        out.put("componentData", canvas.componentData());
        out.set("canvasViewInfo", canvas.canvasViewInfo());
        return out;
    }

    private DataEaseCanvasEditor.Result edit(ObjectNode page, String text, String only) {
        return new DataEaseCanvasEditor(
                        json, builder, List.of(new DatasetRef("900", "用户维表")), id -> fields)
                .apply(
                        DataEaseSpecReader.read(json, text, DataEaseDashboardEdit.class),
                        only,
                        null,
                        "800",
                        page);
    }

    private ObjectNode saved(ObjectNode page, DataEaseCanvasEditor.Result r) {
        ObjectNode out = page.deepCopy();
        out.put("canvasStyleData", r.canvas().canvasStyleData());
        out.put("componentData", r.canvas().componentData());
        out.set("canvasViewInfo", r.canvas().canvasViewInfo());
        return out;
    }

    private JsonNode read(ObjectNode page, String part) {
        try {
            return json.readTree(page.path(part).asText());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private ObjectNode component(ObjectNode page, String name) {
        for (JsonNode c : read(page, "componentData"))
            if (name.equals(c.path("name").asText())) return (ObjectNode) c;
        throw new AssertionError("没有组件 " + name);
    }

    private static JsonNode view(ObjectNode page, String title) {
        for (JsonNode v : page.path("canvasViewInfo"))
            if (title.equals(v.path("title").asText())) return v;
        throw new AssertionError("没有图表 " + title);
    }

    private static String id(ObjectNode page, String title) {
        return view(page, title).path("id").asText();
    }

    /** Where each chart stands: x, y, width, height. */
    private Map<String, List<Integer>> places(ObjectNode page) {
        Map<String, List<Integer>> out = new LinkedHashMap<>();
        for (JsonNode c : read(page, "componentData"))
            out.put(
                    c.path("name").asText(),
                    List.of(
                            c.path("x").asInt(),
                            c.path("y").asInt(),
                            c.path("sizeX").asInt(),
                            c.path("sizeY").asInt()));
        return out;
    }

    /** Everything about a chart but its colours. */
    private static JsonNode meaning(JsonNode view) {
        ObjectNode v = view.deepCopy();
        v.remove(List.of("customAttr", "customStyle", "senior", "id", "sceneId"));
        return v;
    }

    // ---- colours of a single chart ----

    private static List<String> colors(JsonNode view) {
        List<String> out = new java.util.ArrayList<>();
        view.at("/customAttr/basicStyle/colors").forEach(c -> out.add(c.asText()));
        return out;
    }

    private ObjectNode painted(ObjectNode page, String title, String color) {
        return saved(
                page,
                edit(
                        page,
                        "{\"update\":[{\"id\":\"" + id(page, title) + "\"," + color + "}]}",
                        null));
    }

    /** Charts whose stored settings differ. */
    private static List<String> changed(ObjectNode a, ObjectNode b) {
        List<String> out = new java.util.ArrayList<>();
        for (JsonNode v : a.path("canvasViewInfo"))
            if (!v.equals(b.path("canvasViewInfo").path(v.path("id").asText())))
                out.add(v.path("title").asText());
        return out;
    }

    @Test
    void oneChartTakesAColourAndNothingElseChanges() {
        ObjectNode page = page("");
        ObjectNode green = painted(page, "部门排行", "\"color\":\"绿色\"");
        assertThat(changed(page, green)).containsExactly("部门排行");
        assertThat(colors(view(green, "部门排行")).get(0)).isEqualTo("#2E9B5B");
        assertThat(meaning(view(green, "部门排行"))).isEqualTo(meaning(view(page, "部门排行")));
        // Back to the page's colours it is what it was.
        assertThat(painted(green, "部门排行", "\"color\":\"\"")).isEqualTo(page);
        // A card's colour is the one of its number.
        ObjectNode card = painted(page, "用户总数", "\"color\":\"深红色\"");
        assertThat(view(card, "用户总数").at("/customAttr/indicator/color").asText())
                .isEqualTo("#A13B37");
        assertThat(
                        edit(
                                        page,
                                        "{\"update\":[{\"id\":\""
                                                + id(page, "用户总数")
                                                + "\",\"color\":\"green\"}]}",
                                        null)
                                .changed())
                .containsExactly("「用户总数」：颜色换成绿色");
    }

    @Test
    void oneKindOfSeveralTakesAColourTheEditorUnderstands() {
        ObjectNode page = page("");
        ObjectNode one = painted(page, "用户类型占比", "\"colorOf\":{\"外协\":\"红色\"}");
        assertThat(view(one, "用户类型占比").at("/customAttr/basicStyle/seriesColor").toString())
                .isEqualTo("[{\"id\":\"外协\",\"name\":\"外协\",\"color\":\"#E0524D\"}]");
        assertThat(colors(view(one, "用户类型占比"))).isEqualTo(colors(view(page, "用户类型占比")));
        ObjectNode two = painted(one, "用户类型占比", "\"colorOf\":{\"自有\":\"#123456\"}");
        assertThat(view(two, "用户类型占比").at("/customAttr/basicStyle/seriesColor")).hasSize(2);
        assertThat(painted(one, "用户类型占比", "\"colorOf\":{\"外协\":\"\"}")).isEqualTo(page);
        // Which of them is meant has to be said.
        assertThatThrownBy(() -> painted(page, "用户类型占比", "\"color\":\"红色\""))
                .hasMessageContaining("有多种颜色")
                .hasMessageContaining("先问");
        assertThatThrownBy(() -> painted(page, "部门明细", "\"color\":\"红色\""))
                .hasMessageContaining("表格没有图形颜色");
    }

    @Test
    void measuresAreColouredByTheirFieldAndTheRightAxisByItsOwnList() {
        ObjectNode page = page("");
        String two =
                "\"measures\":[{\"field\":\"记录数*\",\"agg\":\"count\",\"label\":\"人数\"},{\"field\":\"部门\",\"agg\":\"count_distinct\",\"label\":\"部门数\"}]";
        ObjectNode lines = painted(page, "每日新增", two + ",\"colorOf\":{\"部门数\":\"橙色\"}");
        JsonNode line = view(lines, "每日新增");
        assertThat(line.at("/customAttr/basicStyle/seriesColor/0/id").asText())
                .isEqualTo(line.at("/yAxis/1/id").asText());
        ObjectNode dual =
                painted(
                        page,
                        "每日新增",
                        "\"type\":\"chart-mix\"," + two + ",\"colorOf\":{\"部门数\":\"橙色\"}");
        JsonNode mixed = view(dual, "每日新增").at("/customAttr/basicStyle");
        assertThat(mixed.at("/subColors/0").asText()).isEqualTo("#E58A2B");
        assertThat(mixed.at("/subSeriesColor/0/color").asText()).isEqualTo("#E58A2B");
        assertThat(mixed.path("seriesColor")).isEmpty();
    }

    @Test
    void aChartWithColoursOfItsOwnDoesNotFollowThePage() {
        ObjectNode page = painted(page(""), "部门排行", "\"color\":\"绿色\"");
        page = painted(page, "每月新增", "\"color\":\"森林\"");
        var r = edit(page, "{\"theme\":\"dark\",\"palette\":\"violet\"}", null);
        ObjectNode dark = saved(page, r);
        assertThat(r.notes()).contains("有 2 张图单独换过颜色，没有跟着变");
        assertThat(colors(view(dark, "部门排行"))).isEqualTo(colors(view(page, "部门排行")));
        assertThat(colors(view(dark, "每月新增")))
                .isEqualTo(DataEasePalette.FOREST.colors(DataEaseTheme.DARK));
        assertThat(colors(view(dark, "每日新增")))
                .isEqualTo(DataEasePalette.VIOLET.colors(DataEaseTheme.DARK));
        // Words on the card follow the page all the same.
        assertThat(view(dark, "部门排行").at("/customStyle/text/color").asText())
                .isEqualTo(DataEaseTheme.DARK.colors().text());
        // Other colours alone leave the look as it is, and it can be told later on.
        ObjectNode warm = saved(dark, edit(dark, "{\"palette\":\"暖阳\"}", null));
        assertThat(DataEaseTheme.of(read(warm, "canvasStyleData"))).isEqualTo(DataEaseTheme.DARK);
        assertThat(DataEaseLook.near(read(warm, "canvasStyleData")).palette())
                .isEqualTo(DataEasePalette.WARM);
        assertThat(saved(warm, edit(warm, "{\"palette\":\"violet\"}", null))).isEqualTo(dark);
    }

    @Test
    void aNewPageHasTheColoursItsOutlineAsksFor() {
        ObjectNode forest = page("\"palette\":\"forest\",");
        assertThat(colors(view(forest, "每日新增")).get(0)).isEqualTo("#1E8E6A");
        assertThat(DataEasePaint.read(view(forest, "每日新增"), read(forest, "canvasStyleData")))
                .isNull();
        assertThat(edit(forest, "{\"theme\":\"dark\"}", null).changed())
                .containsExactly("整页外观：简洁白 → 深色");
    }

    @Test
    void coloursOutliveAnotherKindOfChartAsFarAsTheyMeanSomething() {
        ObjectNode page = painted(page(""), "部门排行", "\"color\":\"绿色\"");
        ObjectNode bar = painted(page, "部门排行", "\"type\":\"bar\"");
        assertThat(colors(view(bar, "部门排行")).get(0)).isEqualTo("#2E9B5B");
        ObjectNode pie = painted(page(""), "用户类型占比", "\"colorOf\":{\"外协\":\"红色\"}");
        ObjectNode other = painted(pie, "用户类型占比", "\"type\":\"bar-horizontal\"");
        assertThat(view(other, "用户类型占比").at("/customAttr/basicStyle/seriesColor")).isEmpty();
    }

    // ---- looks ----

    @ParameterizedTest
    @EnumSource(DataEaseTheme.class)
    void everyWordOnThePageCanBeRead(DataEaseTheme theme) {
        ObjectNode page = page("\"theme\":\"" + theme.id() + "\",");
        assertThat(DataEaseTheme.of(read(page, "canvasStyleData"))).isEqualTo(theme);
        for (String title : List.of("每日新增", "部门排行", "用户类型占比", "部门明细")) {
            JsonNode v = view(page, title);
            String card = component(page, title).at("/commonBackground/backgroundColor").asText();
            for (String at :
                    List.of(
                            "/customStyle/text/color",
                            "/customStyle/legend/color",
                            "/customStyle/xAxis/axisLabel/color",
                            "/customAttr/label/color"))
                assertThat(DataEaseTheme.readable(v.at(at).asText(), card))
                        .as(theme + " " + title + " " + at)
                        .isTrue();
            assertThat(
                            DataEaseTheme.readable(
                                    v.at("/customAttr/tooltip/color").asText(),
                                    v.at("/customAttr/tooltip/backgroundColor").asText()))
                    .isTrue();
            assertThat(v.at("/customAttr/basicStyle/colors")).hasSize(9);
        }
        JsonNode table = view(page, "部门明细");
        for (String under : List.of("tableItemBgColor", "tableItemSubBgColor"))
            assertThat(
                            DataEaseTheme.readable(
                                    table.at("/customAttr/tableCell/tableFontColor").asText(),
                                    table.at("/customAttr/tableCell/" + under).asText()))
                    .isTrue();
        DataEaseTheme.Colors c = theme.colors();
        assertThat(DataEaseTheme.readable(c.title(), c.header())).isTrue();
        assertThat(DataEaseTheme.readable(c.inputText(), c.input())).isTrue();
        assertThat(DataEaseTheme.readable("#FFFFFF", c.button())).isTrue();
        assertThat(DataEaseTheme.readable(c.text(), c.page())).isTrue();
        assertThat(component(page, "标题").at("/propValue/textValue").asText()).contains(c.title());
    }

    @Test
    void aLookChangesNothingButColours() {
        ObjectNode light = page("");
        ObjectNode dark = saved(light, edit(light, "{\"theme\":\"深色\"}", null));
        assertThat(places(dark)).isEqualTo(places(light));
        for (JsonNode v : light.path("canvasViewInfo"))
            assertThat(meaning(dark.at("/canvasViewInfo/" + v.path("id").asText())))
                    .isEqualTo(meaning(v));
        assertThat(component(dark, "查询组件").path("propValue"))
                .isEqualTo(component(light, "查询组件").path("propValue"));
        // DataEase keeps the colours of a filter in a view of its own.
        JsonNode query = dark.at("/canvasViewInfo/" + component(dark, "查询组件").path("id").asText());
        assertThat(query.path("type").asText()).isEqualTo("VQuery");
        assertThat(query.at("/customStyle/component/btnList").isArray()).isTrue();
        assertThat(query.at("/customStyle/component/btnList")).isEmpty();
        assertThat(query.path("tableId").isNull()).isTrue();
        assertThat(read(dark, "canvasStyleData").at("/dashboard/themeColor").asText())
                .isEqualTo("dark");

        // And back: every chart is what it was.
        ObjectNode back = saved(dark, edit(dark, "{\"theme\":\"light\"}", null));
        for (String title : List.of("用户总数", "每日新增", "每月新增", "部门排行", "用户类型占比", "部门明细")) {
            assertThat(view(back, title)).as(title).isEqualTo(view(light, title));
            assertThat(component(back, title)).isEqualTo(component(light, title));
        }
        assertThat(component(back, "标题")).isEqualTo(component(light, "标题"));
        assertThat(read(back, "canvasStyleData").path("backgroundColor"))
                .isEqualTo(read(light, "canvasStyleData").path("backgroundColor"));
    }

    /** Charts of a repainted or rearranged page need not be read again; a changed one must be. */
    @Test
    void theSameQuestionIsRecognisedAfterAChangeOfLooks() {
        ObjectNode page = page("");
        Map<String, Object> before = keys(page);
        ObjectNode next =
                saved(page, edit(page, "{\"theme\":\"blue\",\"layout\":\"ranking\"}", null));
        assertThat(keys(next)).isEqualTo(before);
        String ranking = id(page, "部门排行");
        ObjectNode fewer =
                saved(
                        page,
                        edit(
                                page,
                                "{\"update\":[{\"id\":\"" + ranking + "\",\"limit\":5}]}",
                                null));
        Map<String, Object> after = keys(fewer);
        assertThat(after.remove(ranking)).isNotEqualTo(before.remove(ranking));
        assertThat(after).isEqualTo(before);
    }

    private Map<String, Object> keys(ObjectNode page) {
        Map<String, Object> rendered =
                new DataEaseDashboardRenderer(
                                json,
                                Clock.fixed(Instant.parse("2026-12-25T03:00:00Z"), ZoneOffset.UTC))
                        .render(page, null, null, null);
        Map<String, Object> out = new LinkedHashMap<>();
        for (Object b : (List<?>) rendered.get("blocks"))
            if (((Map<?, ?>) b).get("chart") instanceof Map<?, ?> chart)
                out.put(String.valueOf(chart.get("viewId")), chart.get("key"));
        assertThat(out).hasSize(6).doesNotContainValue(null);
        return out;
    }

    @Test
    void wordsPeopleColouredStayAsLongAsTheyCanBeRead() {
        ObjectNode page = page("");
        ArrayNode components = (ArrayNode) read(page, "componentData");
        note(components, "a", "<p><span style=\"color: #F53F3F;\">重点</span></p>");
        note(components, "b", "<p><span style=\"color: #1a1a1a;\">说明</span></p>");
        note(components, "c", "<p>没有写颜色</p>");
        page.put("componentData", components.toString());
        ObjectNode dark = saved(page, edit(page, "{\"theme\":\"dark\"}", null));
        assertThat(component(dark, "a").at("/propValue/textValue").asText()).contains("#F53F3F");
        String text = DataEaseTheme.DARK.colors().text();
        assertThat(component(dark, "b").at("/propValue/textValue").asText())
                .contains(text)
                .doesNotContain("#1a1a1a");
        assertThat(component(dark, "c").at("/propValue/textValue").asText())
                .contains(text, "没有写颜色");
    }

    private static void note(ArrayNode components, String name, String html) {
        ObjectNode c = components.addObject();
        c.put("id", name).put("component", "UserView").put("innerType", "rich-text");
        c.put("name", name).put("x", 1).put("y", 200).put("sizeX", 72).put("sizeY", 3);
        c.putObject("propValue").put("textValue", html);
    }

    @Test
    void newAndConvertedChartsTakeTheLookOfThePage() {
        ObjectNode dark = page("\"theme\":\"dark\",");
        ObjectNode next =
                saved(
                        dark,
                        edit(
                                dark,
                                "{\"add\":[{\"type\":\"bar\",\"title\":\"各类型人数\",\"dimensions\":[\"用户类型\"],\"measures\":[{\"field\":\"记录数*\",\"agg\":\"count\"}],\"section\":\"对比\"}],"
                                    + "\"update\":[{\"id\":\""
                                        + id(dark, "用户类型占比")
                                        + "\",\"type\":\"bar\"}]}",
                                null));
        String card = component(dark, "部门排行").at("/commonBackground/backgroundColor").asText();
        for (String title : List.of("各类型人数", "用户类型占比")) {
            assertThat(component(next, title).at("/commonBackground/backgroundColor").asText())
                    .isEqualTo(card);
            assertThat(view(next, title).at("/customAttr/basicStyle/colors"))
                    .isEqualTo(view(dark, "部门排行").at("/customAttr/basicStyle/colors"));
            assertThat(view(next, title).at("/customStyle/text/color").asText())
                    .isEqualTo(DataEaseTheme.DARK.colors().text());
        }
        assertThat(component(next, "对比").at("/propValue/textValue").asText())
                .contains(DataEaseTheme.DARK.colors().text());
    }

    @Test
    void looksAndLayoutsBelongToTheWholePage() {
        ObjectNode page = page("");
        String one = id(page, "部门排行");
        for (String part : List.of("\"theme\":\"dark\"", "\"layout\":\"trend\""))
            assertThatThrownBy(() -> edit(page, "{" + part + "}", one))
                    .isInstanceOf(DatasetException.class)
                    .hasMessageContaining("取消选中");
        assertThatThrownBy(() -> edit(page, "{\"theme\":\"赛博朋克\"}", null))
                .hasMessageContaining("light（简洁白）、blue（商务蓝）、dark（深色）");
        assertThatThrownBy(() -> edit(page, "{\"layout\":\"瀑布流\"}", null))
                .hasMessageContaining("overview（总览）、trend（趋势）、ranking（排名）");
        assertThatThrownBy(() -> edit(page, "{\"theme\":\"light\",\"layout\":\"overview\"}", null))
                .hasMessageContaining("没有任何改动");
    }

    @Test
    void thePreviewKnowsTheSizesTheDashboardDrawsWith() {
        ObjectNode page = page("");
        DataEaseDashboardRenderer renderer = new DataEaseDashboardRenderer(json, Clock.systemUTC());
        Map<String, Object> ring = renderer.meta(view(page, "用户类型占比"));
        JsonNode basic = view(page, "用户类型占比").at("/customAttr/basicStyle");
        assertThat(ring.get("ring"))
                .isEqualTo(
                        List.of(basic.path("radius").asInt(), basic.path("innerRadius").asInt()));
        assertThat(ring).doesNotContainKey("barWidth");
        Map<String, Object> bars = renderer.meta(view(page, "部门排行"));
        assertThat(bars.get("barWidth"))
                .isEqualTo(
                        view(page, "部门排行").at("/customAttr/basicStyle/columnWidthRatio").asInt());
        assertThat(bars).doesNotContainKey("ring").containsEntry("scale", false);
    }

    // ---- layouts ----

    @ParameterizedTest
    @EnumSource(DataEaseLayout.class)
    void aLayoutFillsThePageAndIsRecognised(DataEaseLayout layout) {
        ObjectNode page = page("\"layout\":\"" + layout.id() + "\",");
        assertFull(page);
        assertThat(DataEaseLayout.of(DataEasePage.of(json, page))).isEqualTo(layout);
        ObjectNode plain = page("");
        if (layout == DataEaseLayout.OVERVIEW) return;
        // Asked for later, it gives the same page.
        assertThat(places(saved(plain, edit(plain, "{\"layout\":\"" + layout.id() + "\"}", null))))
                .isEqualTo(places(page));
        assertThat(places(saved(page, edit(page, "{\"layout\":\"总览\"}", null))))
                .isEqualTo(places(plain));
    }

    @Test
    void theLeadingChartStandsOut() {
        Map<String, List<Integer>> trend = places(page("\"layout\":\"trend\","));
        // The only key figure stands beside it instead of on a line of its own.
        assertThat(trend.get("每日新增").get(2)).isEqualTo(72 - trend.get("用户总数").get(2));
        assertThat(trend.get("用户总数").get(3)).isEqualTo(trend.get("每日新增").get(3));
        assertThat(trend.get("每日新增").get(3)).isGreaterThan(trend.get("每月新增").get(3));
        Map<String, List<Integer>> ranking = places(page("\"layout\":\"ranking\","));
        assertThat(ranking.get("部门排行").get(3))
                .isEqualTo(ranking.get("用户总数").get(3) + ranking.get("每日新增").get(3));
        assertThat(ranking.get("用户总数").get(0)).isEqualTo(37);
        assertThat(ranking.get("每日新增").get(1))
                .isEqualTo(ranking.get("用户总数").get(1) + ranking.get("用户总数").get(3));
    }

    @ParameterizedTest
    @EnumSource(DataEaseLayout.class)
    void chartsComeAndGoWithoutHoles(DataEaseLayout layout) {
        for (String gone : List.of("每日新增", "每月新增", "部门排行", "用户类型占比", "部门明细")) {
            ObjectNode page = page("\"layout\":\"" + layout.id() + "\",");
            ObjectNode next =
                    saved(page, edit(page, "{\"remove\":[\"" + id(page, gone) + "\"]}", null));
            assertFull(next);
            ObjectNode again =
                    saved(
                            next,
                            edit(
                                    next,
                                    "{\"add\":[{\"type\":\"bar\",\"title\":\"各类型人数\",\"dimensions\":[\"用户类型\"],\"measures\":[{\"field\":\"记录数*\",\"agg\":\"count\"}],\"section\":\"用户\"}]}",
                                    null));
            assertFull(again);
            if (layout != DataEaseLayout.OVERVIEW)
                assertThat(DataEaseLayout.of(DataEasePage.of(json, again)))
                        .as(layout + " without " + gone)
                        .isNotNull();
        }
    }

    @Test
    void aPageArrangedByHandIsOnlyRearrangedWhenAsked() {
        ObjectNode page = page("");
        ArrayNode components = (ArrayNode) read(page, "componentData");
        for (JsonNode c : components)
            if ("每日新增".equals(c.path("name").asText())) ((ObjectNode) c).put("sizeX", 30);
        ObjectNode heading = null;
        for (JsonNode c : components)
            if ("明细".equals(c.path("name").asText())) heading = (ObjectNode) c;
        note(components, "口径说明", "<p>不含已注销用户</p>");
        ((ObjectNode) components.get(components.size() - 1))
                .put("y", heading.path("y").asInt() + heading.path("sizeY").asInt())
                .put("sizeY", 0);
        page.put("componentData", components.toString());
        assertThat(DataEaseLayout.of(DataEasePage.of(json, page))).isNull();
        Map<String, List<Integer>> before = places(page);
        ObjectNode renamed =
                saved(
                        page,
                        edit(
                                page,
                                "{\"update\":[{\"id\":\""
                                        + id(page, "部门排行")
                                        + "\",\"title\":\"部门人数\"}]}",
                                null));
        assertThat(new ArrayList<>(places(renamed).values()))
                .isEqualTo(new ArrayList<>(before.values()));
        var asked = edit(page, "{\"layout\":\"trend\"}", null);
        assertThat(asked.changed()).anyMatch(c -> c.contains("自定义 → 趋势"));
        assertThat(component(saved(page, asked), "口径说明").at("/propValue/textValue").asText())
                .contains("不含已注销用户");
    }

    /** No overlaps, nothing off the page and no empty cell between the first line and the last. */
    private void assertFull(ObjectNode page) {
        Map<String, List<Integer>> places = places(page);
        int bottom = places.values().stream().mapToInt(p -> p.get(1) + p.get(3)).max().orElse(1);
        int[][] cells = new int[bottom][73];
        places.forEach(
                (name, p) -> {
                    for (int y = p.get(1); y < p.get(1) + p.get(3); y++)
                        for (int x = p.get(0); x < p.get(0) + p.get(2); x++) cells[y][x]++;
                });
        for (int y = 1; y < bottom; y++)
            for (int x = 1; x <= 72; x++)
                assertThat(cells[y][x]).as("第 " + y + " 行第 " + x + " 列 " + places).isEqualTo(1);
    }
}
