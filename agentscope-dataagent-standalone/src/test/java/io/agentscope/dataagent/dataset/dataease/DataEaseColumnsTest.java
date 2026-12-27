package io.agentscope.dataagent.dataset.dataease;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.agentscope.dataagent.dataset.dataease.DataEaseCanvasBuilder.Source;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardService.DatasetRef;
import java.util.List;
import org.junit.jupiter.api.Test;

/** One long text must not push the numbers of a table off its card. */
class DataEaseColumnsTest {
    private static final String TEMPLATES = "dataease/defaults-selfreport-20261219.json";
    private final ObjectMapper json = new ObjectMapper();
    private final DataEaseCanvasBuilder builder = new DataEaseCanvasBuilder(json, TEMPLATES);

    private JsonNode fields() {
        ObjectNode out = json.createObjectNode();
        ArrayNode dims = out.putArray("dimensionList");
        for (int i = 1; i <= 9; i++) dims.add(field(String.valueOf(i), "列" + i, "d", 0));
        ArrayNode quotas = out.putArray("quotaList");
        quotas.add(field("-1", "记录数*", "q", 2).put("dataeaseName", "*"));
        quotas.add(field("20", "时长", "q", 2));
        return out;
    }

    private ObjectNode field(String id, String name, String group, int type) {
        return json.createObjectNode()
                .put("id", id)
                .put("name", name)
                .put("dataeaseName", "f_" + id)
                .put("groupType", group)
                .put("deType", type)
                .put("summary", "count")
                .put("sort", "none");
    }

    private ObjectNode table(String type, String dimensions, String measures) {
        var canvas =
                builder.build(
                        DataEaseSpecReader.read(
                                json,
                                """
                                {"title":"t","charts":[{"type":"%s","title":"表","dimensions":%s,"measures":%s}]}
                                """
                                        .formatted(type, dimensions, measures),
                                DataEaseDashboardSpec.class),
                        List.of(new Source("900", "日志", fields())),
                        "800");
        ObjectNode dv = json.createObjectNode().put("name", "t");
        dv.put("canvasStyleData", canvas.canvasStyleData());
        dv.put("componentData", canvas.componentData());
        dv.set("canvasViewInfo", canvas.canvasViewInfo());
        return dv;
    }

    private static ObjectNode only(JsonNode dv) {
        return (ObjectNode) dv.path("canvasViewInfo").elements().next();
    }

    private ObjectNode edit(ObjectNode dv, String change) {
        var r =
                new DataEaseCanvasEditor(
                                json, builder, List.of(new DatasetRef("900", "日志")), d -> fields())
                        .apply(
                                DataEaseSpecReader.read(
                                        json,
                                        "{\"update\":[{\"id\":\"%s\",%s}]}"
                                                .formatted(only(dv).path("id").asText(), change),
                                        DataEaseDashboardEdit.class),
                                null,
                                null,
                                "800",
                                dv);
        return (ObjectNode) r.canvas().canvasViewInfo().elements().next();
    }

    private static final String COUNT = "[{\"field\":\"记录数*\",\"agg\":\"count\"}]";
    private static final String BOTH =
            "[{\"field\":\"记录数*\",\"agg\":\"count\"},{\"field\":\"时长\",\"agg\":\"sum\"}]";

    @Test
    void everyColumnOfANewTableHasItsShareInTheEditorsOwnSetting() {
        ObjectNode view = only(table("table-normal", "[\"列1\"]", COUNT));
        JsonNode style = view.at("/customAttr/basicStyle");
        assertThat(style.path("tableColumnMode").asText()).isEqualTo("field");
        assertThat(style.path("tableFieldWidth")).hasSize(2);
        assertThat(style.at("/tableFieldWidth/0/fieldId").asText()).isEqualTo("f_1");
        assertThat(style.at("/tableFieldWidth/0/name").asText()).isEqualTo("列1");
        assertThat(style.at("/tableFieldWidth/1/fieldId").asText()).isEqualTo("*");
        assertThat(DataEaseColumns.drawn(view)).containsExactly(80.0, 20.0);
        assertThat(DataEaseColumns.fitted(view)).isTrue();
    }

    @Test
    void theSharesFillTheTableUntilThereAreTooManyColumns() {
        assertThat(DataEaseColumns.drawn(only(table("table-info", "[\"列1\",\"列2\",\"列3\"]", "[]"))))
                .containsExactly(33.33, 33.33, 33.34);
        assertThat(
                        DataEaseColumns.drawn(
                                only(
                                        table(
                                                "table-info",
                                                "[\"列1\",\"列2\",\"列3\",\"列4\",\"列5\",\"列6\",\"列7\",\"列8\",\"列9\"]",
                                                "[]"))))
                .hasSize(9)
                .containsOnly(12.0);
        // A chart that is no table keeps the setting the editor starts with.
        ObjectNode bars = only(table("bar", "[\"列1\"]", COUNT));
        assertThat(bars.at("/customAttr/basicStyle/tableColumnMode").asText())
                .isNotEqualTo("field");
        assertThat(DataEaseColumns.drawn(bars)).isNull();
    }

    @Test
    void newColumnsGetTheirShareAndWidthsSetByHandStay() {
        ObjectNode dv = table("table-normal", "[\"列1\"]", COUNT);
        assertThat(DataEaseColumns.drawn(edit(dv, "\"measures\":" + BOTH)))
                .containsExactly(60.0, 20.0, 20.0);

        // Somebody has made the text narrower in the editor.
        ((ObjectNode) only(dv).at("/customAttr/basicStyle/tableFieldWidth/0")).put("width", 55);
        assertThat(DataEaseColumns.drawn(edit(dv, "\"limit\":5"))).containsExactly(55.0, 20.0);
        assertThat(DataEaseColumns.drawn(edit(dv, "\"measures\":" + BOTH)))
                .containsExactly(55.0, 20.0, 10.0);

        // Or has the texts decide: from the platform's own tables of before this is told apart by
        // the list of columns the editor leaves behind.
        ObjectNode style = (ObjectNode) only(dv).at("/customAttr/basicStyle");
        style.put("tableColumnMode", "adapt");
        assertThat(DataEaseColumns.drawn(edit(dv, "\"measures\":" + BOTH))).isNull();
        style.putArray("tableFieldWidth");
        assertThat(DataEaseColumns.drawn(edit(dv, "\"title\":\"新标题\""))).isNull();
        assertThat(DataEaseColumns.drawn(edit(dv, "\"measures\":" + BOTH)))
                .containsExactly(60.0, 20.0, 20.0);
    }

    @Test
    void aChartThatBecomesATableOrStopsBeingOneFollows() {
        ObjectNode bars = table("bar", "[\"列1\"]", COUNT);
        assertThat(DataEaseColumns.drawn(edit(bars, "\"type\":\"table-normal\"")))
                .containsExactly(80.0, 20.0);
        ObjectNode table = table("table-normal", "[\"列1\"]", COUNT);
        JsonNode style = edit(table, "\"type\":\"bar\"").at("/customAttr/basicStyle");
        assertThat(style.path("tableColumnMode").asText()).isEqualTo("adapt");
        assertThat(style.path("tableFieldWidth")).isEmpty();
    }

    /** A column that counts a dimension gets another name when it is saved. */
    @Test
    void theWidthFollowsAMeasureThatIsReplacedWhenSaving() {
        ObjectNode view =
                only(
                        table(
                                "table-normal",
                                "[\"列1\"]",
                                "[{\"field\":\"列2\",\"agg\":\"count_distinct\"}]"));
        assertThat(view.at("/customAttr/basicStyle/tableFieldWidth/1/fieldId").asText())
                .isEqualTo("f_2");
        ObjectNode views = json.createObjectNode();
        views.set(view.path("id").asText(), view);
        List<ObjectNode> added = new java.util.ArrayList<>();
        new DataEaseCountedFields(
                        json,
                        new DataEaseClient(new DataEaseProperties(), json) {
                            @Override
                            public JsonNode chartFields(String datasetId, String chartId) {
                                ObjectNode out = json.createObjectNode();
                                ArrayNode quotas = out.putArray("quotaList");
                                for (ObjectNode f : added)
                                    quotas.add(f.deepCopy().put("dataeaseName", "f_own"));
                                return out;
                            }

                            @Override
                            public void addChartField(ObjectNode field) {
                                added.add(field);
                            }
                        })
                .settle(views, json.createObjectNode());
        assertThat(view.at("/yAxis/0/dataeaseName").asText()).isEqualTo("f_own");
        assertThat(view.at("/customAttr/basicStyle/tableFieldWidth/1/fieldId").asText())
                .isEqualTo("f_own");
        assertThat(DataEaseColumns.drawn(view)).containsExactly(80.0, 20.0);
    }
}
