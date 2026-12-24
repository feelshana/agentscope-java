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

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.exc.UnrecognizedPropertyException;
import io.agentscope.dataagent.dataset.DatasetException;
import java.util.Collection;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Reads the assistant's description strictly: a setting the platform does not know is refused
 * before anything is saved, instead of being dropped and leaving a chart that does not show what
 * was asked for.
 */
final class DataEaseSpecReader {
    private static final String REFUSED =
            "；本次没有保存。不要去掉这项要求后照常保存成近似的图，请告诉用户平台做不到这一项，可在自助报表里打开仪表盘手动设置";

    private DataEaseSpecReader() {}

    static <T> T read(ObjectMapper json, String text, Class<T> type) {
        T value;
        try {
            value =
                    json.readerFor(type)
                            .with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                            .readValue(text == null ? "" : text);
        } catch (UnrecognizedPropertyException e) {
            throw new DatasetException(refusal(e), 400);
        } catch (JsonProcessingException e) {
            throw new DatasetException("仪表盘描述不是合法 JSON：" + e.getOriginalMessage(), 400);
        }
        if (value == null) throw new DatasetException("仪表盘描述为空", 400);
        return value;
    }

    private static String refusal(UnrecognizedPropertyException e) {
        String name = e.getPropertyName();
        String reason = reason(name.toLowerCase(Locale.ROOT));
        String path =
                e.getPath().stream()
                        .map(JsonMappingException.Reference::getFieldName)
                        .filter(java.util.Objects::nonNull)
                        .collect(Collectors.joining("."));
        if (reason != null) return "「" + path + "」不支持：" + reason + REFUSED;
        Collection<Object> known = e.getKnownPropertyIds();
        return "「"
                + path
                + "」不是平台支持的设置"
                + (known == null || known.isEmpty()
                        ? ""
                        : "，这里可写："
                                + known.stream()
                                        .map(String::valueOf)
                                        .sorted()
                                        .collect(Collectors.joining("、")))
                + "。写错了名称就改正后重试；确实是平台没有的能力"
                + REFUSED;
    }

    /** Why a commonly requested setting is refused; null for names nobody would ask for. */
    private static String reason(String name) {
        if (contains(name, "filter", "where", "condition", "having"))
            return "还不能给单个图表加筛选条件（如只看某一类）";
        if (contains(name, "compare", "yoy", "mom", "ratio", "growth", "percent", "同比", "环比"))
            return "还不能计算同比、环比和增长率";
        if (contains(name, "stack", "group", "series", "breakdown", "color_by", "colorby"))
            return "还不能做分组、堆叠图";
        if (contains(name, "axisright", "secondary", "dual", "yaxis2")) return "还不能做双轴、组合图";
        if (Set.of("x", "y", "width", "height", "section", "position", "layout", "after", "before")
                .contains(name)) return "不能单独改位置、大小和分区（两个组件可用 swap 互换位置）";
        if (contains(name, "color", "style", "font", "theme", "label", "legend", "format"))
            return "样式不由对话修改";
        return null;
    }

    private static boolean contains(String name, String... words) {
        for (String w : words) if (name.contains(w)) return true;
        return false;
    }
}
