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

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.agentscope.dataagent.dataset.DatasetException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Gives a chart that counts a dimension ("how many different users") a measure of its own. DataEase
 * answers such a chart as it is, but its editor drops dimensions from the measure slot as soon as
 * somebody edits the chart. People get there by copying the field inside the chart and turning the
 * copy into a measure; this does the same, so the dataset itself is not changed.
 */
final class DataEaseCountedFields {
    private static final Logger log = LoggerFactory.getLogger(DataEaseCountedFields.class);
    private static final int CALCULATED = 2;

    private final ObjectMapper json;
    private final DataEaseClient client;

    DataEaseCountedFields(ObjectMapper json, DataEaseClient client) {
        this.json = json;
        this.client = client;
    }

    /**
     * Replaces the dimensions in the charts' measure slots.
     *
     * @param views charts about to be saved, by id
     * @param saved charts that are stored already and may have such fields from before
     */
    void settle(ObjectNode views, JsonNode saved) {
        for (JsonNode view : views)
            for (String axis : List.of("yAxis", "yAxisExt")) {
                if (!(view.path(axis) instanceof ArrayNode measures)) continue;
                boolean any = false;
                for (JsonNode f : measures) any |= counted(f);
                if (!any) continue;
                try {
                    settle(view, measures, saved.has(view.path("id").asText()));
                } catch (DatasetException e) {
                    // The chart shows the right number all the same.
                    log.warn(
                            "DataEase chart {} keeps counting a dimension: {}",
                            view.path("id").asText(),
                            e.getMessage());
                }
            }
    }

    private static boolean counted(JsonNode field) {
        return field.isObject() && "d".equals(field.path("groupType").asText());
    }

    /** Whether a measure counts a dimension, through a copy the chart has of it or not yet. */
    static boolean countsDimension(JsonNode field) {
        return counted(field)
                || field.path("extField").asInt() == CALCULATED
                        && !field.path("chartId").asText("").isBlank()
                        && !field.path("chartId").isNull();
    }

    private void settle(JsonNode view, ArrayNode measures, boolean stored) {
        String chart = view.path("id").asText();
        String dataset = view.path("tableId").asText();
        Map<String, JsonNode> own = stored ? own(dataset, chart) : new LinkedHashMap<>();
        boolean added = false;
        for (JsonNode f : measures) {
            if (!counted(f) || own.containsKey(source(f))) continue;
            client.addChartField(copy(f, dataset, chart));
            own.put(source(f), f);
            added = true;
        }
        if (added) own = own(dataset, chart);
        boolean fitted = DataEaseColumns.fitted(view);
        for (int i = 0; i < measures.size(); i++) {
            JsonNode f = measures.get(i);
            JsonNode mine = counted(f) ? own.get(source(f)) : null;
            if (mine == null) continue;
            // The field's identity comes from the copy, everything about its looks from the chart.
            ObjectNode now = mine.deepCopy();
            f.fields()
                    .forEachRemaining(
                            e -> {
                                if (!mine.has(e.getKey())) now.set(e.getKey(), e.getValue());
                            });
            for (String kept : List.of("summary", "sort", "chartShowName", "formatterCfg"))
                if (f.has(kept)) now.set(kept, f.get(kept));
            measures.set(i, now);
            follow(view, f.path("id").asText(), now);
        }
        // The width of a column goes by the name DataEase gave the field.
        if (fitted && view instanceof ObjectNode table) DataEaseColumns.fit(table);
    }

    /** Lines and labels of the chart name their measure by id, so they move to the copy as well. */
    private static void follow(JsonNode view, String from, ObjectNode measure) {
        String to = measure.path("id").asText();
        DataEaseIndicatorTrend.follow(view, from, to);
        for (JsonNode l : view.at("/senior/assistLineCfg/assistLine"))
            if (l instanceof ObjectNode line && from.equals(line.path("fieldId").asText())) {
                line.put("fieldId", to);
                line.set("curField", measure.deepCopy());
            }
        for (String part : List.of("label/seriesLabelFormatter", "tooltip/seriesTooltipFormatter"))
            for (JsonNode s : view.at("/customAttr/" + part)) {
                if (!(s instanceof ObjectNode series) || !from.equals(series.path("id").asText()))
                    continue;
                if (series.has("seriesId"))
                    series.put("seriesId", series.path("seriesId").asText().replace(from, to));
                series.put("id", to);
            }
    }

    /** What a copy of this field is made from, as DataEase writes it. */
    static String source(JsonNode field) {
        return field.path("extField").asInt() == CALCULATED
                ? plain(field.path("originName").asText())
                : "[" + field.path("id").asText() + "]";
    }

    /** The chart's own measures by what they are made from. */
    private Map<String, JsonNode> own(String dataset, String chart) {
        Map<String, JsonNode> out = new LinkedHashMap<>();
        for (JsonNode f : client.chartFields(dataset, chart).path("quotaList"))
            if (chart.equals(f.path("chartId").asText())
                    && f.path("extField").asInt() == CALCULATED)
                out.putIfAbsent(plain(f.path("originName").asText()), f);
        return out;
    }

    private ObjectNode copy(JsonNode field, String dataset, String chart) {
        ObjectNode f = json.createObjectNode();
        // Without an id of ours DataEase names the column before it has one.
        f.put("id", DataEaseCanvasBuilder.nextId());
        f.put("chartId", chart);
        f.put("datasetGroupId", dataset);
        f.put("name", field.path("name").asText());
        f.put("originName", source(field));
        f.put("groupType", "q");
        f.put("extField", CALCULATED);
        f.set("type", field.path("type"));
        f.set("deType", field.path("deType"));
        f.set("deExtractType", field.path("deType"));
        f.put("checked", true);
        f.putNull("dataeaseName");
        f.putNull("lastSyncTime");
        return f;
    }

    /** Expressions of calculated fields travel base64 encoded. */
    static String plain(String expression) {
        try {
            return new String(Base64.getDecoder().decode(expression), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return expression;
        }
    }
}
