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
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Facts the assistant uses to pick charts for a dataset when the user only says "make some
 * charts". Nothing here scans the whole dataset: the sample is DataEase's own 100-row preview, and
 * usage comes from charts people already built on the same dataset. The model decides; the
 * platform only reports what it saw.
 */
public final class DataEaseDatasetProfiler {
    private static final int EXAMPLES = 3;
    private static final int EXAMPLE_CHARS = 24;
    private static final int REFERENCE_CHARTS = 20;

    private static final Pattern PHONE =
            Pattern.compile("(?<!\\d)(1[3-9]\\d)\\d{4}(\\d{4})(?!\\d)");
    private static final Pattern ID_CARD =
            Pattern.compile(
                    "(?<!\\d)(\\d{3})\\d{3}(?:19|20)\\d{2}(?:0[1-9]|1[0-2])(?:0[1-9]|[12]\\d|3[01])\\d{2}(\\d[\\dXx])(?![\\dXx])");
    private static final Pattern EMAIL =
            Pattern.compile("([\\w.+-])[\\w.+-]*@([\\w-]+(?:\\.[\\w-]+)+)");

    private DataEaseDatasetProfiler() {}

    /**
     * Examples only show the assistant what a value looks like, so phone numbers, identity cards
     * and mail addresses keep their shape without naming anyone.
     */
    static String masked(String value) {
        String out = ID_CARD.matcher(value).replaceAll("$1*************$2");
        out = PHONE.matcher(out).replaceAll("$1****$2");
        return EMAIL.matcher(out).replaceAll("$1***@$2");
    }

    /**
     * Describes each chart field with what the preview sample shows.
     *
     * @param fields /chart/listByDQ result (dimensionList, quotaList)
     * @param preview /datasetData/previewData result; null when the preview was unavailable
     */
    public static List<Map<String, Object>> fields(JsonNode fields, JsonNode preview) {
        Map<String, String> columnByName = new HashMap<>();
        JsonNode previewData = preview == null ? null : preview.path("data");
        if (previewData != null)
            for (JsonNode f : previewData.path("fields"))
                columnByName.put(f.path("name").asText(), f.path("dataeaseName").asText());
        JsonNode rows = previewData == null ? null : previewData.path("data");
        int sampled = rows == null || !rows.isArray() ? 0 : rows.size();

        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> described : DataEaseCanvasBuilder.describeFields(fields)) {
            Map<String, Object> m = new LinkedHashMap<>(described);
            String column = columnByName.get(String.valueOf(m.get("name")));
            if (column != null && sampled > 0)
                m.putAll(sample(rows, column, sampled, m.get("type")));
            out.add(m);
        }
        return out;
    }

    /** Rows of the preview sample; 0 when there is none. */
    static int rows(JsonNode preview) {
        return preview == null ? 0 : preview.path("data").path("data").size();
    }

    /** Whether the sample has a column for the field, whatever is in it. */
    static boolean shown(JsonNode preview, String field) {
        return column(preview, field) != null;
    }

    /** What the sample's rows hold for a field, row by row, without the empty ones. */
    static List<String> values(JsonNode preview, String field) {
        String column = column(preview, field);
        List<String> out = new ArrayList<>();
        if (column == null) return out;
        for (JsonNode row : preview.path("data").path("data")) {
            JsonNode v = row.get(column);
            if (v != null && !v.isNull() && !v.asText().isBlank()) out.add(v.asText());
        }
        return out;
    }

    private static String column(JsonNode preview, String field) {
        if (preview != null)
            for (JsonNode f : preview.path("data").path("fields"))
                if (f.path("name").asText().equals(field)) return f.path("dataeaseName").asText();
        return null;
    }

    private static Map<String, Object> sample(
            JsonNode rows, String column, int sampled, Object type) {
        List<String> values = new ArrayList<>();
        for (JsonNode row : rows) {
            JsonNode v = row.get(column);
            if (v != null && !v.isNull() && !v.asText().isBlank()) values.add(v.asText());
        }
        Set<String> distinct = new LinkedHashSet<>(values);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("样本空值", sampled - values.size());
        m.put("样本不同值", distinct.size());
        List<String> examples = new ArrayList<>();
        for (String v : distinct) {
            if (examples.size() == EXAMPLES) break;
            String shown = masked(v);
            examples.add(
                    shown.length() > EXAMPLE_CHARS
                            ? shown.substring(0, EXAMPLE_CHARS) + "…"
                            : shown);
        }
        m.put("样例", examples);
        if ("日期".equals(type) && !values.isEmpty()) {
            List<String> sorted = new ArrayList<>(distinct);
            sorted.sort(String::compareTo);
            m.put("样本最早", sorted.get(0));
            m.put("样本最晚", sorted.get(sorted.size() - 1));
            m.put("含时分", values.stream().anyMatch(v -> v.matches(".*\\d{1,2}:\\d{2}.*")));
        }
        return m;
    }

    /**
     * Charts people already built on this dataset, as type, title, dimensions and measures with
     * their aggregation: the strongest hint of the measures the business actually uses.
     *
     * @param dashboard DataEase findById result
     */
    public static List<Map<String, Object>> usage(
            JsonNode dashboard, String datasetId, List<Map<String, Object>> into) {
        String dashboardName = dashboard.path("name").asText();
        for (JsonNode view : dashboard.path("canvasViewInfo")) {
            if (into.size() >= REFERENCE_CHARTS) break;
            if (!datasetId.equals(view.path("tableId").asText())) continue;
            String type = view.path("type").asText();
            if (type.isBlank() || "rich-text".equals(type) || "VQuery".equals(type)) continue;
            List<String> dims = new ArrayList<>();
            view.path("xAxis").forEach(f -> dims.add(f.path("name").asText()));
            view.path("xAxisExt").forEach(f -> dims.add(f.path("name").asText()));
            List<String> measures = new ArrayList<>();
            view.path("yAxis")
                    .forEach(
                            f -> {
                                String summary = f.path("summary").asText();
                                measures.add(
                                        summary.isBlank()
                                                ? f.path("name").asText()
                                                : f.path("name").asText() + ":" + summary);
                            });
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("仪表盘", dashboardName);
            m.put("图表", view.path("title").asText());
            m.put("type", type);
            if (!dims.isEmpty()) m.put("dimensions", dims);
            if (!measures.isEmpty()) m.put("measures", measures);
            if (DataEaseCanvasEditor.limited(view))
                m.put("limit", view.path("resultCount").asInt());
            into.add(m);
        }
        return into;
    }
}
