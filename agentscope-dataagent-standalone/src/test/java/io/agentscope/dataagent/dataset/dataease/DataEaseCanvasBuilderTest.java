package io.agentscope.dataagent.dataset.dataease;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.dataagent.dataset.DatasetException;
import java.util.List;
import org.junit.jupiter.api.Test;

class DataEaseCanvasBuilderTest {
    private final ObjectMapper json = new ObjectMapper();
    private final DataEaseCanvasBuilder builder = new DataEaseCanvasBuilder(json);

    /** Shape of /chart/listByDQ: ChartViewFieldDTO with chart defaults. */
    private JsonNode fields() throws Exception {
        return json.readTree(
                """
                {"dimensionList":[
                  {"id":"11","name":"区域","groupType":"d","deType":0,"summary":"count","sort":"none","extField":0},
                  {"id":"12","name":"日期","groupType":"d","deType":1,"summary":"count","sort":"none","extField":0}],
                 "quotaList":[
                  {"id":"21","name":"销售额","groupType":"q","deType":3,"summary":"sum","sort":"none","extField":0},
                  {"id":"22","name":"客户名","groupType":"q","deType":0,"summary":"count","sort":"none","extField":0},
                  {"id":"-1","name":"记录数*","groupType":"q","deType":2,"summary":"count","sort":"none","extField":1}]}
                """);
    }

    private DataEaseDashboardSpec spec(String text) throws Exception {
        return json.readValue(text, DataEaseDashboardSpec.class);
    }

    @Test
    void buildsNativeComponentsAndViewsFromTemplates() throws Exception {
        var canvas =
                builder.build(
                        spec(
                                """
                                {"title":"销售","charts":[
                                 {"type":"indicator","title":"销售总额","measures":[{"field":"销售额","agg":"sum"}]},
                                 {"type":"bar","title":"各区域销售额","dimensions":["区域"],
                                  "measures":[{"field":"销售额","agg":"avg"}],"sort":{"field":"销售额","order":"desc"},"limit":10},
                                 {"type":"pie","title":"占比","dimensions":["区域"],"measures":[{"field":"记录数*","agg":"count"}]},
                                 {"type":"table-info","title":"明细","dimensions":["区域","日期"],"measures":[{"field":"销售额"}]}]}
                                """),
                        "900",
                        "800",
                        fields());

        JsonNode components = json.readTree(canvas.componentData());
        assertThat(components).hasSize(4);
        assertThat(canvas.chartIds()).hasSize(4).doesNotHaveDuplicates();
        JsonNode bar = components.get(1);
        assertThat(bar.path("component").asText()).isEqualTo("UserView");
        assertThat(bar.path("innerType").asText()).isEqualTo("bar");
        assertThat(bar.path("name").asText()).isEqualTo("各区域销售额");
        assertThat(bar.path("id").isTextual()).isTrue();
        assertThat(bar.path("state").asText()).isEqualTo("ready");

        JsonNode view = canvas.canvasViewInfo().path(bar.path("id").asText());
        assertThat(view.path("type").asText()).isEqualTo("bar");
        assertThat(view.path("tableId").asText()).isEqualTo("900");
        assertThat(view.path("sceneId").asText()).isEqualTo("800");
        assertThat(view.path("resultCount").asInt()).isEqualTo(10);
        assertThat(view.path("xAxis").get(0).path("name").asText()).isEqualTo("区域");
        assertThat(view.path("yAxis").get(0).path("summary").asText()).isEqualTo("avg");
        assertThat(view.path("yAxis").get(0).path("sort").asText()).isEqualTo("desc");
        // The page style: dark 14px titles on white rounded cards.
        assertThat(view.path("customStyle").path("text").path("color").asText())
                .isEqualTo("#1F2329");
        assertThat(view.path("customStyle").path("text").path("fontSize").asInt()).isEqualTo(14);
        assertThat(view.path("senior").path("functionCfg").path("emptyDataStrategy").asText())
                .isEqualTo("ignoreData");

        JsonNode indicator = canvas.canvasViewInfo().path(components.get(0).path("id").asText());
        assertThat(indicator.path("render").asText()).isEqualTo("custom");
        assertThat(indicator.path("xAxis")).isEmpty();
        JsonNode table = canvas.canvasViewInfo().path(components.get(3).path("id").asText());
        assertThat(table.path("xAxis")).hasSize(3);
        assertThat(table.path("yAxis")).isEmpty();
        assertThat(
                        json.readTree(canvas.canvasStyleData())
                                .path("dashboard")
                                .path("themeColor")
                                .asText())
                .isEqualTo("light");
    }

    @Test
    void packsChartsLeftToRightOnTheGrid() throws Exception {
        var canvas =
                builder.build(
                        spec(
                                """
                                {"charts":[
                                 {"type":"indicator","measures":[{"field":"销售额"}]},
                                 {"type":"indicator","measures":[{"field":"销售额"}]},
                                 {"type":"indicator","measures":[{"field":"销售额"}]},
                                 {"type":"indicator","measures":[{"field":"销售额"}]},
                                 {"type":"line","dimensions":["日期"],"measures":[{"field":"销售额"}]},
                                 {"type":"line","dimensions":["日期"],"measures":[{"field":"销售额"}]},
                                 {"type":"table-normal","dimensions":["区域"],"measures":[{"field":"销售额"}]}]}
                                """),
                        "900",
                        "800",
                        fields());
        JsonNode c = json.readTree(canvas.componentData());
        // Open-source templates have no layout components: KPI row, trend row, then the table.
        assertThat(c.get(3).path("x").asInt()).isEqualTo(55);
        assertThat(c.get(3).path("y").asInt()).isEqualTo(1);
        assertThat(c.get(3).path("sizeY").asInt()).isEqualTo(6);
        assertThat(c.get(4).path("x").asInt()).isEqualTo(1);
        assertThat(c.get(4).path("y").asInt()).isEqualTo(7);
        assertThat(c.get(5).path("x").asInt()).isEqualTo(37);
        assertThat(c.get(6).path("y").asInt()).isEqualTo(19);
        assertThat(c.get(6).path("sizeX").asInt()).isEqualTo(72);
    }

    @Test
    void reEncodesCalculatedFieldsReadBackFromDataEase() throws Exception {
        JsonNode dv =
                json.readTree(
                        "{\"canvasViewInfo\":{\"1\":{\"yAxis\":["
                                + "{\"extField\":2,\"originName\":\"[a]*[b]\"},"
                                + "{\"extField\":0,\"originName\":\"amount\"}]}}}");
        DataEaseCanvasBuilder.encodeCalcFields(dv);
        JsonNode y = dv.path("canvasViewInfo").path("1").path("yAxis");
        assertThat(y.get(0).path("originName").asText())
                .isEqualTo(java.util.Base64.getEncoder().encodeToString("[a]*[b]".getBytes()));
        assertThat(y.get(1).path("originName").asText()).isEqualTo("amount");
    }

    @Test
    void rejectsWhatTheDataEaseEditorWouldReject() throws Exception {
        JsonNode fields = fields();
        assertThatThrownBy(
                        () ->
                                builder.build(
                                        spec(
                                                "{\"charts\":[{\"type\":\"bar\",\"dimensions\":[\"省份\"],\"measures\":[{\"field\":\"销售额\"}]}]}"),
                                        "9",
                                        null,
                                        fields))
                .isInstanceOf(DatasetException.class)
                .hasMessageContaining("没有字段「省份」")
                .hasMessageContaining("区域");
        assertThatThrownBy(
                        () ->
                                builder.build(
                                        spec(
                                                "{\"charts\":[{\"type\":\"bar\",\"dimensions\":[\"区域\"],\"measures\":[{\"field\":\"区域\",\"agg\":\"sum\"}]}]}"),
                                        "9",
                                        null,
                                        fields))
                .hasMessageContaining("只能数有多少个");
        assertThatThrownBy(
                        () ->
                                builder.build(
                                        spec(
                                                "{\"charts\":[{\"type\":\"bar\",\"dimensions\":[\"区域\"],\"measures\":[{\"field\":\"日期\",\"agg\":\"count\"}]}]}"),
                                        "9",
                                        null,
                                        fields))
                .hasMessageContaining("记录数*");
        assertThatThrownBy(
                        () ->
                                builder.build(
                                        spec(
                                                "{\"charts\":[{\"type\":\"bar\",\"dimensions\":[\"区域\"],\"measures\":[{\"field\":\"客户名\",\"agg\":\"sum\"}]}]}"),
                                        "9",
                                        null,
                                        fields))
                .hasMessageContaining("不是数值");
        assertThatThrownBy(
                        () ->
                                builder.build(
                                        spec(
                                                "{\"charts\":[{\"type\":\"indicator\",\"dimensions\":[\"区域\"],\"measures\":[{\"field\":\"销售额\"}]}]}"),
                                        "9",
                                        null,
                                        fields))
                .hasMessageContaining("不能有维度");
        assertThatThrownBy(
                        () ->
                                builder.build(
                                        spec("{\"charts\":[{\"type\":\"radar\"}]}"),
                                        "9",
                                        null,
                                        fields))
                .hasMessageContaining("不支持的图表类型");
        assertThatThrownBy(
                        () ->
                                builder.build(
                                        spec(
                                                "{\"charts\":[{\"type\":\"indicator\",\"measures\":[{\"field\":\"记录数*\",\"agg\":\"count_distinct\"}]}]}"),
                                        "9",
                                        null,
                                        fields))
                .hasMessageContaining("只能用 count");
    }

    @Test
    void wrongFieldNamesComeBackWithTheNearestRealOnes() {
        assertThat(
                        DataEaseCanvasBuilder.nearest(
                                "操作人数", List.of("操作人", "操作人_copy", "页面URL", "模块名称")))
                .containsExactly("操作人", "操作人_copy");
    }

    @Test
    void adviceFlagsDesignsThatReadBadlyWithoutBlockingTheSave() throws Exception {
        List<String> advice =
                DataEaseCanvasBuilder.advise(
                        spec(
                                """
                                {"charts":[
                                 {"type":"pie","title":"区域占比","dimensions":["区域"],"measures":[{"field":"销售额"}]},
                                 {"type":"bar","title":"前十","dimensions":["区域"],"measures":[{"field":"销售额"}],"limit":10},
                                 {"type":"line","title":"区域走势","dimensions":["区域"],"measures":[{"field":"销售额"}]},
                                 {"type":"line","title":"日走势","dimensions":["日期"],"measures":[{"field":"销售额"}]}]}
                                """),
                        fields());
        // A "Top N" without an order is ranked automatically now, so it is no longer advice.
        assertThat(advice).hasSize(2);
        assertThat(advice.get(0)).contains("区域占比", "limit≤8");
        assertThat(advice.get(1)).contains("区域走势", "不是日期");
    }

    @Test
    void dateDimensionsGroupByTheRequestedGranularity() throws Exception {
        var canvas =
                builder.build(
                        spec(
                                "{\"charts\":[{\"type\":\"line\",\"dimensions\":[\"日期\"],\"granularity\":\"month\",\"measures\":[{\"field\":\"销售额\"}]}]}"),
                        "9",
                        null,
                        fields());
        JsonNode view = canvas.canvasViewInfo().elements().next();
        assertThat(view.path("xAxis").get(0).path("dateStyle").asText()).isEqualTo("y_M");
        assertThat(DataEaseCanvasBuilder.describeFields(fields()))
                .filteredOn(m -> "日期".equals(m.get("name")))
                .singleElement()
                .satisfies(m -> assertThat(m).containsEntry("默认分组", "按天"));
        for (var style : java.util.Map.of("week", "y_W", "quarter", "y_Q").entrySet())
            assertThat(
                            builder.build(
                                            spec(
                                                    "{\"charts\":[{\"type\":\"line\",\"dimensions\":[\"日期\"],\"granularity\":\""
                                                            + style.getKey()
                                                            + "\",\"measures\":[{\"field\":\"销售额\"}]}]}"),
                                            "9",
                                            null,
                                            fields())
                                    .canvasViewInfo()
                                    .elements()
                                    .next()
                                    .at("/xAxis/0/dateStyle")
                                    .asText())
                    .isEqualTo(style.getValue());
        assertThatThrownBy(
                        () ->
                                builder.build(
                                        spec(
                                                "{\"charts\":[{\"type\":\"line\",\"dimensions\":[\"日期\"],\"granularity\":\"hour\",\"measures\":[{\"field\":\"销售额\"}]}]}"),
                                        "9",
                                        null,
                                        fields()))
                .hasMessageContaining("granularity");
    }

    /** The self-report usage board counts users with a text "_copy" quota in indicator cards. */
    @Test
    void anyFieldCanBeCountedAndOneWithACopyIsCountedThroughIt() throws Exception {
        JsonNode fields =
                json.readTree(
                        """
                        {"dimensionList":[
                          {"id":"11","name":"操作人","groupType":"d","deType":0,"summary":"count","sort":"none","extField":0},
                          {"id":"12","name":"操作人ID","groupType":"d","deType":0,"summary":"count","sort":"none","extField":0}],
                         "quotaList":[
                          {"id":"22","name":"操作人_copy","groupType":"q","deType":0,"summary":"count","sort":"none","extField":0}]}
                        """);
        var canvas =
                builder.build(
                        spec(
                                "{\"charts\":[{\"type\":\"indicator\",\"title\":\"访问用户数\",\"measures\":[{\"field\":\"操作人_copy\",\"agg\":\"count_distinct\"}]}]}"),
                        "9",
                        null,
                        fields);
        JsonNode view = canvas.canvasViewInfo().elements().next();
        assertThat(view.path("yAxis").get(0).path("summary").asText()).isEqualTo("count_distinct");

        String counting =
                "{\"charts\":[{\"type\":\"indicator\",\"measures\":[{\"field\":\"%s\"%s}]}]}";
        for (String agg : List.of("", ",\"agg\":\"count_distinct\"")) {
            JsonNode through =
                    builder.build(spec(counting.formatted("操作人", agg)), "9", null, fields)
                            .canvasViewInfo()
                            .elements()
                            .next()
                            .path("yAxis")
                            .get(0);
            assertThat(through.path("id").asText()).isEqualTo("22");
            assertThat(through.path("summary").asText()).isEqualTo("count_distinct");
            JsonNode itself =
                    builder.build(spec(counting.formatted("操作人ID", agg)), "9", null, fields)
                            .canvasViewInfo()
                            .elements()
                            .next()
                            .path("yAxis")
                            .get(0);
            assertThat(itself.path("id").asText()).isEqualTo("12");
            assertThat(itself.path("summary").asText()).isEqualTo("count_distinct");
        }
    }

    @Test
    void groupsInTheirOwnOrderAreTheEditorsCustomSort() throws Exception {
        String chart =
                "{\"charts\":[{\"type\":\"bar\",\"dimensions\":[\"区域\"],\"measures\":[{\"field\":\"销售额\"}]%s,\"sort\":{\"field\":\"%s\",\"order\":\"sequence\"%s}}]}";
        String values = ",\"values\":[\"华东\",\"华北\",\"华南\"]";
        JsonNode view =
                builder.build(spec(chart.formatted("", "区域", values)), "9", null, fields())
                        .canvasViewInfo()
                        .elements()
                        .next();
        assertThat(view.at("/xAxis/0/sort").asText()).isEqualTo("custom_sort");
        assertThat(view.at("/xAxis/0/customSort").toString()).isEqualTo("[\"华东\",\"华北\",\"华南\"]");
        assertThat(view.at("/yAxis/0/sort").asText()).isEqualTo("none");
        assertThat(view.at("/customAttr/label/show").asBoolean()).as("few bars").isTrue();

        for (var wrong :
                java.util.Map.of(
                                "不能只显示前几个", chart.formatted(",\"limit\":5", "区域", values),
                                "只能用图上的分组字段", chart.formatted("", "销售额", values),
                                "values 里按顺序写出取值", chart.formatted("", "区域", ""))
                        .entrySet())
            assertThatThrownBy(() -> builder.build(spec(wrong.getValue()), "9", null, fields()))
                    .hasMessageContaining(wrong.getKey());
    }

    @Test
    void aSortMayNameWhatTheChartShows() throws Exception {
        String ranked =
                "{\"charts\":[{\"type\":\"bar\",\"dimensions\":[\"区域\"],\"measures\":[{\"field\":\"销售额\",\"label\":\"成交金额\"}],\"sort\":{\"field\":\"%s\",\"order\":\"desc\"}}]}";
        for (String by : List.of("销售额", "成交金额")) {
            JsonNode view =
                    builder.build(spec(ranked.formatted(by)), "9", null, fields())
                            .canvasViewInfo()
                            .elements()
                            .next();
            assertThat(view.path("yAxis").get(0).path("sort").asText()).as(by).isEqualTo("desc");
        }
        assertThatThrownBy(() -> builder.build(spec(ranked.formatted("利润")), "9", null, fields()))
                .hasMessageContaining("排序字段只能写图上已用的")
                .hasMessageContaining("销售额");
    }

    @Test
    void selfReportTemplatesKeepCustomizedEditorFields() throws Exception {
        var online = new DataEaseCanvasBuilder(json, "dataease/defaults-selfreport-20261219.json");
        assertThat(online.chartTypes()).containsAll(builder.chartTypes());
        String text =
                """
                {"title":"销售","charts":[
                 {"type":"indicator","title":"销售总额","measures":[{"field":"销售额","agg":"sum"}]},
                 {"type":"line","title":"趋势","dimensions":["日期"],"measures":[{"field":"销售额","agg":"sum"}]},
                 {"type":"table-normal","title":"汇总","dimensions":["区域"],"measures":[{"field":"销售额","agg":"sum"}]}]}
                """;
        var canvas = online.build(spec(text), "900", "800", fields());

        JsonNode all = json.readTree(canvas.componentData());
        // Title card first (no date filter: full width), then the three charts.
        assertThat(all).hasSize(4);
        assertThat(all.get(0).path("innerType").asText()).isEqualTo("rich-text");
        assertThat(all.get(0).path("sizeX").asInt()).isEqualTo(72);
        assertThat(all.get(0).path("propValue").path("textValue").asText()).contains("销售");
        assertThat(all.get(0).path("_dragId").asInt()).isEqualTo(4);
        List<JsonNode> components = new java.util.ArrayList<>();
        for (int i = 1; i < 4; i++) components.add(all.get(i));
        for (int i = 0; i < 3; i++) {
            assertThat(components.get(i).path("_dragId").asInt()).isEqualTo(i + 1);
            JsonNode view = canvas.canvasViewInfo().path(components.get(i).path("id").asText());
            // Sections the self-report editor adds on top of open-source 2.10.15.
            assertThat(view.path("senior").path("aiInterpretationCfg").isObject()).isTrue();
            assertThat(view.path("senior").path("threshold").has("trendEnable")).isTrue();
            assertThat(view.path("tableId").asText()).isEqualTo("900");
        }
        assertThat(canvas.canvasViewInfo().toString()).doesNotContain("\"id\":\"template\"");
    }

    private DataEaseCanvasBuilder selfReport() {
        return new DataEaseCanvasBuilder(json, "dataease/defaults-selfreport-20261219.json")
                .withClock(
                        java.time.Clock.fixed(
                                java.time.Instant.parse("2026-12-19T04:00:00Z"),
                                java.time.ZoneId.of("UTC")));
    }

    private static final String FULL_PAGE =
            """
            {"title":"销售看板","dateFilter":{"field":"日期","recent":30},"charts":[
             {"type":"indicator","title":"销售总额","measures":[{"field":"销售额","label":"销售额"}]},
             {"type":"indicator","title":"历史累计","measures":[{"field":"销售额"}],"dateFilter":false},
             {"type":"indicator","title":"均价","measures":[{"field":"销售额","agg":"avg"}]},
             {"type":"line","title":"每日销售","dimensions":["日期"],"measures":[{"field":"销售额"}],"granularity":"day"},
             {"type":"bar-horizontal","title":"区域排行","dimensions":["区域"],"measures":[{"field":"销售额"}],"limit":10},
             {"type":"pie-donut","title":"区域占比","dimensions":["区域"],"measures":[{"field":"销售额"}],"limit":6},
             {"type":"table-info","title":"明细","dimensions":["区域","日期"],"measures":[{"field":"销售额"}]}]}
            """;

    @Test
    void composesTitleDateFilterSectionsAndFlushRows() throws Exception {
        var canvas = selfReport().build(spec(FULL_PAGE), "900", "销售日报", "800", fields());
        JsonNode all = json.readTree(canvas.componentData());

        JsonNode title = all.get(0);
        assertThat(title.path("innerType").asText()).isEqualTo("rich-text");
        assertThat(title.path("x").asInt()).isEqualTo(1);
        assertThat(title.path("sizeX").asInt()).isEqualTo(50);
        assertThat(title.path("propValue").path("textValue").asText())
                .contains("销售看板", "数据来源：销售日报", "近 30 天（截至昨天）");
        assertThat(canvas.canvasViewInfo().path(title.path("id").asText()).path("type").asText())
                .isEqualTo("rich-text");

        JsonNode query = all.get(1);
        assertThat(query.path("component").asText()).isEqualTo("VQuery");
        assertThat(query.path("x").asInt()).isEqualTo(51);
        assertThat(query.path("sizeX").asInt()).isEqualTo(22);
        JsonNode cond = query.path("propValue").get(0);
        assertThat(cond.path("displayType").asText()).isEqualTo("7");
        assertThat(cond.path("timeGranularityMultiple").asText()).isEqualTo("daterange");
        assertThat(cond.path("timeType").asText()).isEqualTo("dynamic");
        assertThat(cond.path("timeNum").asInt()).isEqualTo(30);
        assertThat(cond.path("around").asText()).isEqualTo("f");
        assertThat(cond.path("timeNumRange").asInt()).isEqualTo(1);
        assertThat(cond.path("aroundRange").asText()).isEqualTo("f");
        // 30 days ending yesterday, 2026-11-19 00:00 to 2026-12-18 23:59:59 Beijing time, as UTC.
        assertThat(cond.path("defaultValue").get(0).asText()).isEqualTo("2026-11-18T16:00:00.000Z");
        assertThat(cond.path("defaultValue").get(1).asText()).isEqualTo("2026-12-18T15:59:59.000Z");
        // Linked to every chart except the all-time total, on the date field's id.
        assertThat(cond.path("checkedFields")).hasSize(6);
        assertThat(cond.path("checkedFieldsMap").size()).isEqualTo(7);
        String anyLinked = cond.path("checkedFields").get(0).asText();
        assertThat(cond.path("checkedFieldsMap").path(anyLinked).asText()).isEqualTo("12");
        assertThat(cond.path("treeCheckedList").get(0).path("checkedFields")).hasSize(6);

        List<String> headings = new java.util.ArrayList<>();
        for (JsonNode c : all)
            if ("rich-text".equals(c.path("innerType").asText()) && c != title)
                headings.add(c.path("propValue").path("textValue").asText());
        assertThat(headings).hasSize(4);
        assertThat(headings.get(0)).contains("核心指标");
        assertThat(headings.get(3)).contains("明细");

        // Every row fills the 72 columns and its charts share one height.
        java.util.Map<Integer, int[]> rows = new java.util.TreeMap<>();
        for (JsonNode c : all) {
            int[] r = rows.computeIfAbsent(c.path("y").asInt(), k -> new int[] {0, -1});
            r[0] += c.path("sizeX").asInt();
            if (r[1] >= 0) assertThat(c.path("sizeY").asInt()).isEqualTo(r[1]);
            r[1] = c.path("sizeY").asInt();
        }
        rows.values().forEach(r -> assertThat(r[0]).isEqualTo(72));
        assertThat(canvas.chartIds()).hasSize(7);
        assertThat(json.readTree(canvas.canvasStyleData()).path("backgroundColor").asText())
                .isEqualTo("rgba(240, 242, 245, 1)");
    }

    @Test
    void chartsGetOneReadableStyle() throws Exception {
        var canvas = selfReport().build(spec(FULL_PAGE), "900", "销售日报", "800", fields());
        JsonNode all = json.readTree(canvas.componentData());
        JsonNode kpiView = null, barView = null, tableView = null;
        for (JsonNode c : all) {
            JsonNode v = canvas.canvasViewInfo().path(c.path("id").asText());
            switch (v.path("type").asText()) {
                case "indicator" -> kpiView = kpiView == null ? v : kpiView;
                case "bar-horizontal" -> barView = v;
                case "table-info" -> tableView = v;
                default -> {}
            }
            if (!"VQuery".equals(c.path("component").asText())
                    && !"rich-text".equals(c.path("innerType").asText()))
                assertThat(c.path("commonBackground").path("borderRadius").path("topLeft").asInt())
                        .isEqualTo(8);
        }
        assertThat(kpiView.path("customAttr").path("indicator").path("fontSize").asInt())
                .isEqualTo(32);
        assertThat(kpiView.path("customAttr").path("indicatorName").path("show").asBoolean())
                .isFalse();
        assertThat(kpiView.path("yAxis").get(0).path("chartShowName").asText()).isEqualTo("销售额");
        assertThat(
                        kpiView.path("yAxis")
                                .get(0)
                                .path("formatterCfg")
                                .path("thousandSeparator")
                                .asBoolean())
                .isTrue();
        // Merged, twenty rows of one day show their date once, somewhere below the visible rows.
        assertThat(tableView.at("/customAttr/tableCell/mergeCells"))
                .isEqualTo(json.getNodeFactory().booleanNode(false));
        assertThat(barView.path("customAttr").path("label").path("show").asBoolean()).isTrue();
        assertThat(barView.path("yAxis").get(0).path("sort").asText()).isEqualTo("desc");
        assertThat(
                        tableView
                                .path("customAttr")
                                .path("tableCell")
                                .path("enableTableCrossBG")
                                .asBoolean())
                .isTrue();
        assertThat(tableView.path("customAttr").path("basicStyle").path("tablePageSize").asInt())
                .isEqualTo(10);
    }

    @Test
    void dateFilterPresetsFixedRangesAndMonthsMatchTheEditor() throws Exception {
        String base =
                """
                {"dateFilter":%s,"charts":[
                 {"type":"line","dimensions":["日期"],"measures":[{"field":"销售额"}]}]}
                """;
        JsonNode cond =
                condition(
                        selfReport()
                                .build(
                                        spec(
                                                base.formatted(
                                                        "{\"field\":\"日期\",\"preset\":\"lastMonth\"}")),
                                        "900",
                                        null,
                                        "800",
                                        fields()));
        assertThat(cond.path("relativeToCurrentRange").asText()).isEqualTo("lastMonth");
        assertThat(cond.path("defaultValue").get(0).asText()).isEqualTo("2026-10-31T16:00:00.000Z");
        assertThat(cond.path("defaultValue").get(1).asText()).isEqualTo("2026-11-30T15:59:59.000Z");

        cond =
                condition(
                        selfReport()
                                .build(
                                        spec(
                                                base.formatted(
                                                        "{\"field\":\"日期\",\"from\":\"2026-09-01\",\"to\":\"2026-09-30\"}")),
                                        "900",
                                        null,
                                        "800",
                                        fields()));
        assertThat(cond.path("timeType").asText()).isEqualTo("fixed");
        assertThat(cond.path("defaultValue").get(0).asText()).isEqualTo("2026-08-31T16:00:00.000Z");

        cond =
                condition(
                        selfReport()
                                .build(
                                        spec(
                                                base.formatted(
                                                        "{\"field\":\"日期\",\"recent\":12,\"unit\":\"month\"}")),
                                        "900",
                                        null,
                                        "800",
                                        fields()));
        assertThat(cond.path("timeGranularityMultiple").asText()).isEqualTo("monthrange");
        assertThat(cond.path("relativeToCurrentType").asText()).isEqualTo("month");
        assertThat(cond.path("timeNum").asInt()).isEqualTo(11);
        assertThat(cond.path("timeNumRange").asInt()).isZero();

        cond =
                condition(
                        selfReport()
                                .build(
                                        spec(
                                                base.formatted(
                                                        "{\"field\":\"日期\",\"recent\":7,\"includeToday\":true}")),
                                        "900",
                                        null,
                                        "800",
                                        fields()));
        assertThat(cond.path("timeNum").asInt()).isEqualTo(6);
        assertThat(cond.path("timeNumRange").asInt()).isZero();
        assertThat(cond.path("defaultValue").get(1).asText()).isEqualTo("2026-12-19T15:59:59.000Z");
    }

    @Test
    void theDateFilterFitsOnOneLineAndNeedsNoButton() throws Exception {
        var canvas = selfReport().build(spec(FULL_PAGE), "900", "销售日报", "800", fields());
        JsonNode query = json.readTree(canvas.componentData()).get(1);
        // The box is twice this wide; with label and gaps it must fit its part of 1366px.
        int box = 2 * query.at("/propValue/0/queryConditionWidth").asInt();
        assertThat(box)
                .isBetween(220, 1366 * query.path("sizeX").asInt() / 72 - 5 - 24 - 8 - 64 - 16);
        JsonNode padding = query.at("/commonBackground/innerPadding");
        assertThat(padding.path("mode").asText()).isEqualTo("per_edge");
        assertThat(padding.path("left").asInt()).isEqualTo(12);
        // Its own space, the control and the padding fit the card in a window 600px high.
        assertThat(query.path("sizeY").asInt()).isEqualTo(4);
        assertThat(16 + 5 + 32 + 5 + 4 + padding.path("top").asInt())
                .isLessThanOrEqualTo(4 * 600 / 36);
        assertThat(padding.path("bottom").asInt()).isZero();
        // Without a button the charts follow as soon as dates are picked.
        JsonNode style =
                canvas.canvasViewInfo()
                        .path(query.path("id").asText())
                        .at("/customStyle/component");
        assertThat(style.path("btnList").isArray()).isTrue();
        assertThat(style.path("btnList")).isEmpty();
        assertThat(style.path("labelShow").asBoolean()).isTrue();
    }

    @Test
    void chartsComeWithFlatColoursAndCleanShapes() throws Exception {
        var canvas =
                selfReport()
                        .build(
                                spec(
                                        """
                                        {"title":"t","charts":[
                                         {"type":"bar","title":"柱","dimensions":["区域"],"measures":[{"field":"销售额"}]},
                                         {"type":"bar-horizontal","title":"排行","dimensions":["区域"],"measures":[{"field":"销售额"}]},
                                         {"type":"bar-stack","title":"堆叠","dimensions":["日期"],"series":"区域","measures":[{"field":"销售额"}]},
                                         {"type":"pie-donut","title":"环","dimensions":["区域"],"measures":[{"field":"销售额"}],"limit":6}]}
                                        """),
                                "900",
                                "销售日报",
                                "800",
                                fields());
        java.util.Map<String, JsonNode> views = new java.util.HashMap<>();
        for (JsonNode v : canvas.canvasViewInfo()) views.put(v.path("title").asText(), v);
        for (String title : List.of("柱", "排行", "堆叠")) {
            JsonNode basic = views.get(title).at("/customAttr/basicStyle");
            assertThat(basic.path("gradient").asBoolean(true)).isFalse();
            assertThat(basic.path("radiusColumnBar").asText())
                    .isEqualTo("堆叠".equals(title) ? "rightAngle" : "topRoundAngle");
            assertThat(basic.path("columnBarRightAngleRadius").asInt()).isEqualTo(4);
        }
        // Every bar of a ranking says its number: no scale, and no rules through the bars.
        JsonNode axes = views.get("排行").path("customStyle");
        assertThat(axes.at("/yAxis/splitLine/show").asBoolean(true)).isFalse();
        assertThat(axes.at("/xAxis/splitLine/show").asBoolean(true)).isFalse();
        assertThat(axes.at("/xAxis/axisLabel/show").asBoolean(true)).isFalse();
        assertThat(axes.at("/xAxis/show").asBoolean()).isTrue();
        assertThat(axes.at("/yAxis/axisLabel/show").asBoolean()).isTrue();
        assertThat(views.get("柱").at("/customStyle/yAxis/splitLine/show").asBoolean()).isTrue();
        JsonNode ring = views.get("环").at("/customAttr/basicStyle");
        assertThat(ring.path("innerRadius").asInt()).isLessThan(70);
        assertThat(ring.path("radius").asInt()).isLessThan(80);
        JsonNode legend = views.get("堆叠").at("/customStyle/legend");
        assertThat(legend.path("show").asBoolean()).isTrue();
        assertThat(legend.path("vPosition").asText()).isEqualTo("top");
        assertThat(legend.path("hPosition").asText()).isEqualTo("right");
        // Every look brings its own colours, the plain one too.
        assertThat(views.get("柱").at("/customAttr/basicStyle/colors"))
                .isEqualTo(views.get("环").at("/customAttr/basicStyle/colors"));
        assertThat(views.get("柱").at("/customAttr/basicStyle/colors").toString())
                .doesNotContain("#04CFD9");
    }

    @Test
    void datesAreAngledOnlyWhereTheyWouldTouch() throws Exception {
        String page =
                """
                {"charts":[
                 {"type":"line","title":"日一","dimensions":["日期"],"measures":[{"field":"销售额"}],"granularity":"day"},
                 {"type":"area","title":"日三","dimensions":["日期"],"measures":[{"field":"销售额"}],"granularity":"day"},
                 {"type":"bar","title":"日二","dimensions":["日期"],"measures":[{"field":"销售额"}],"granularity":"day"},
                 {"type":"bar","title":"月","dimensions":["日期"],"measures":[{"field":"销售额"}],"granularity":"month"},
                 {"type":"bar","title":"区域","dimensions":["区域"],"measures":[{"field":"销售额"}]},
                 {"type":"line","title":"整行","dimensions":["日期"],"measures":[{"field":"销售额"}],"granularity":"day","width":72}]}
                """;
        var canvas = selfReport().build(spec(page), "900", "销售日报", "800", fields());
        java.util.Map<String, Integer> angle = new java.util.HashMap<>();
        for (JsonNode v : canvas.canvasViewInfo())
            angle.put(
                    v.path("title").asText(), v.at("/customStyle/xAxis/axisLabel/rotate").asInt());
        assertThat(angle)
                .containsEntry("日一", -30)
                .containsEntry("日二", -30)
                .containsEntry("日三", -30)
                .containsEntry("月", -30)
                .containsEntry("区域", 0)
                .containsEntry("整行", 0);
    }

    @Test
    void legendsNameSeveralMeasuresAndLabelsHaveSeparators() throws Exception {
        String page =
                """
                {"charts":[
                 {"type":"bar-horizontal","title":"一个指标","dimensions":["区域"],"measures":[{"field":"销售额"}],"limit":10},
                 {"type":"line","title":"两个指标","dimensions":["日期"],"measures":[{"field":"销售额"},{"field":"记录数*","agg":"count"}]},
                 {"type":"pie-donut","title":"占比","dimensions":["区域"],"measures":[{"field":"销售额"}],"limit":6}]}
                """;
        var canvas = selfReport().build(spec(page), "900", "销售日报", "800", fields());
        java.util.Map<String, JsonNode> views = new java.util.HashMap<>();
        for (JsonNode v : canvas.canvasViewInfo()) views.put(v.path("title").asText(), v);
        assertThat(views.get("一个指标").at("/customStyle/legend/show").asBoolean()).isFalse();
        assertThat(views.get("两个指标").at("/customStyle/legend/show").asBoolean()).isTrue();
        assertThat(views.get("占比").at("/customStyle/legend/show").asBoolean())
                .as("slices are named in the labels, as in the editor's own pie")
                .isFalse();
        JsonNode bar = views.get("一个指标");
        JsonNode label = bar.at("/customAttr/label/seriesLabelFormatter/0");
        assertThat(label.path("id")).isEqualTo(bar.at("/yAxis/0/id"));
        assertThat(label.path("show").asBoolean()).isTrue();
        assertThat(label.at("/formatterCfg/thousandSeparator").asBoolean()).isTrue();
        assertThat(label.at("/formatterCfg/type").asText())
                .as("an amount with a point would print every digit it has")
                .isEqualTo("value");
        assertThat(label.at("/formatterCfg/decimalCount").asInt()).isEqualTo(2);
    }

    @Test
    void fiveKpiCardsShareOneRowAndManyDatasetsAreCounted() throws Exception {
        StringBuilder cards = new StringBuilder();
        for (int i = 1; i <= 5; i++)
            cards.append(i > 1 ? "," : "")
                    .append("{\"type\":\"indicator\",\"title\":\"指标")
                    .append(i)
                    .append("\",\"measures\":[{\"field\":\"销售额\"}]}");
        var canvas =
                selfReport()
                        .build(
                                spec("{\"charts\":[" + cards + "]}"),
                                "900",
                                "销售日报",
                                "800",
                                fields());
        List<Integer> widths = new java.util.ArrayList<>();
        java.util.Set<Integer> lines = new java.util.HashSet<>();
        for (JsonNode c : json.readTree(canvas.componentData()))
            if (canvas.chartIds().contains(c.path("id").asText())) {
                widths.add(c.path("sizeX").asInt());
                lines.add(c.path("y").asInt());
            }
        assertThat(lines).hasSize(1);
        assertThat(widths).containsExactly(15, 15, 14, 14, 14);
        assertThat(DataEaseDashboardDesigner.sourceText(List.of("甲", "乙", "丙"))).isEqualTo("甲、乙、丙");
        assertThat(DataEaseDashboardDesigner.sourceText(List.of("甲", "乙", "丙", "丁")))
                .isEqualTo("共 4 个数据集");
        // Long names would push the period out of the header.
        assertThat(
                        DataEaseDashboardDesigner.sourceText(
                                List.of("仪表盘访问明细", "分析云用户维表", "已发布仪表盘数量及访问量")))
                .isEqualTo("共 3 个数据集");
        assertThat(DataEaseDashboardDesigner.sourceText(List.of("名字特别特别特别特别长的一个业务数据集")))
                .startsWith("名字");
    }

    @Test
    void dateFilterNeedsADateFieldAndALinkableChart() throws Exception {
        assertThatThrownBy(
                        () ->
                                selfReport()
                                        .build(
                                                spec(
                                                        """
                                                        {"dateFilter":{"field":"区域","recent":7},"charts":[
                                                         {"type":"line","dimensions":["日期"],"measures":[{"field":"销售额"}]}]}
                                                        """),
                                                "900",
                                                null,
                                                "800",
                                                fields()))
                .isInstanceOf(DatasetException.class)
                .hasMessageContaining("可选：日期");
        assertThatThrownBy(
                        () ->
                                builder.build(
                                        spec(
                                                """
                                                {"dateFilter":{"field":"日期","recent":7},"charts":[
                                                 {"type":"line","dimensions":["日期"],"measures":[{"field":"销售额"}]}]}
                                                """),
                                        "900",
                                        "800",
                                        fields()))
                .isInstanceOf(DatasetException.class)
                .hasMessageContaining("没有查询组件");
    }

    private JsonNode condition(DataEaseCanvasBuilder.Canvas canvas) throws Exception {
        for (JsonNode c : json.readTree(canvas.componentData()))
            if ("VQuery".equals(c.path("component").asText())) return c.path("propValue").get(0);
        throw new AssertionError("no query component");
    }
}
