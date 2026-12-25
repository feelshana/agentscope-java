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

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.agentscope.dataagent.dataset.DatasetException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.Test;

/** A counted dimension becomes a measure of its chart, as copying it in the editor would do. */
class DataEaseCountedFieldsTest {
    private final ObjectMapper json = new ObjectMapper();
    private final List<ObjectNode> added = new ArrayList<>();
    private int reads;
    private boolean fails;

    private final DataEaseCountedFields counted =
            new DataEaseCountedFields(
                    json,
                    new DataEaseClient(new DataEaseProperties(), json) {
                        @Override
                        public JsonNode chartFields(String datasetId, String chartId) {
                            reads++;
                            ObjectNode out = json.createObjectNode();
                            ArrayNode quotas = out.putArray("quotaList");
                            quotas.addObject().put("id", "-1").put("name", "记录数*");
                            for (ObjectNode f : added) {
                                if (!chartId.equals(f.path("chartId").asText())) continue;
                                // As DataEase returns it: named, and the expression encoded.
                                ObjectNode back = f.deepCopy();
                                back.put("dataeaseName", "f_" + f.path("id").asText());
                                back.put("originName", encoded(f.path("originName").asText()));
                                quotas.add(back);
                            }
                            return out;
                        }

                        @Override
                        public void addChartField(ObjectNode field) {
                            if (fails) throw new DatasetException("DataEase 忙", 502);
                            added.add(field.deepCopy());
                        }
                    });

    private static String encoded(String expression) {
        return Base64.getEncoder().encodeToString(expression.getBytes(StandardCharsets.UTF_8));
    }

    private ObjectNode views(String chart) throws Exception {
        return (ObjectNode)
                json.readTree(
                        """
                        {"%1$s":{"id":"%1$s","tableId":"900","xAxis":[{"id":"11","name":"操作时间","groupType":"d"}],"yAxis":[
                          {"id":"-1","name":"记录数*","groupType":"q","summary":"count"},
                          {"id":"12","name":"操作人ID","groupType":"d","type":"VARCHAR","deType":0,"extField":0,
                           "originName":"user_id","summary":"count_distinct","sort":"desc","chartShowName":"使用人数"}]}}
                        """
                                .formatted(chart));
    }

    @Test
    void theChartGetsAMeasureOfItsOwnThatLooksTheSame() throws Exception {
        ObjectNode views = views("7");
        counted.settle(views, json.createObjectNode());

        assertThat(added).hasSize(1);
        ObjectNode field = added.get(0);
        assertThat(field.path("id").asText()).isNotBlank();
        assertThat(field.path("chartId").asText()).isEqualTo("7");
        assertThat(field.path("datasetGroupId").asText()).isEqualTo("900");
        assertThat(field.path("originName").asText()).isEqualTo("[12]");
        assertThat(field.path("groupType").asText()).isEqualTo("q");

        JsonNode measures = views.path("7").path("yAxis");
        assertThat(measures.get(0).path("id").asText()).isEqualTo("-1");
        JsonNode now = measures.get(1);
        assertThat(now.path("id")).isEqualTo(field.path("id"));
        assertThat(now.path("groupType").asText()).isEqualTo("q");
        assertThat(now.path("originName").asText()).isEqualTo(encoded("[12]"));
        assertThat(now.path("summary").asText()).isEqualTo("count_distinct");
        assertThat(now.path("sort").asText()).isEqualTo("desc");
        assertThat(now.path("chartShowName").asText()).isEqualTo("使用人数");
        // What the chart is grouped by stays a dimension.
        assertThat(views.path("7").path("xAxis").get(0).path("groupType").asText()).isEqualTo("d");
    }

    @Test
    void aChartThatHasSuchAFieldAlreadyUsesItAgain() throws Exception {
        counted.settle(views("7"), json.createObjectNode());
        ObjectNode again = views("7");
        counted.settle(again, json.createObjectNode().set("7", json.createObjectNode()));
        assertThat(added).hasSize(1);
        assertThat(again.path("7").path("yAxis").get(1).path("id"))
                .isEqualTo(added.get(0).path("id"));
    }

    @Test
    void chartsWithoutACountedDimensionAreNotEvenAskedAbout() throws Exception {
        ObjectNode views = views("7");
        ((ArrayNode) views.path("7").path("yAxis")).remove(1);
        JsonNode before = views.deepCopy();
        counted.settle(views, json.createObjectNode());
        assertThat(views).isEqualTo(before);
        assertThat(reads).isZero();
    }

    @Test
    void aFieldThatCannotBeAddedDoesNotKeepTheDashboardFromBeingSaved() throws Exception {
        fails = true;
        ObjectNode views = views("7");
        JsonNode before = views.deepCopy();
        counted.settle(views, json.createObjectNode());
        assertThat(views).isEqualTo(before);
    }
}
