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
import com.fasterxml.jackson.databind.exc.MismatchedInputException;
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
                            .with(DeserializationFeature.ACCEPT_SINGLE_VALUE_AS_ARRAY)
                            .readValue(text == null ? "" : text);
        } catch (UnrecognizedPropertyException e) {
            throw new DatasetException(refusal(e), 400);
        } catch (MismatchedInputException e) {
            if (e.getPath().isEmpty()) throw new DatasetException("仪表盘描述须是一个 JSON 对象，格式见系统提示", 400);
            throw new DatasetException(
                    "「" + where(e) + "」的写法不对，" + expected(e) + "；本次没有保存，请改正后重试", 400);
        } catch (JsonProcessingException e) {
            throw new DatasetException("仪表盘描述不是合法 JSON：" + e.getOriginalMessage(), 400);
        }
        if (value == null) throw new DatasetException("仪表盘描述为空", 400);
        return value;
    }

    /** The place in the description, like charts[2].dateFilter. */
    private static String where(JsonMappingException e) {
        StringBuilder out = new StringBuilder();
        for (JsonMappingException.Reference r : e.getPath())
            if (r.getFieldName() == null) out.append('[').append(r.getIndex()).append(']');
            else out.append(out.isEmpty() ? "" : ".").append(r.getFieldName());
        return out.toString();
    }

    private static String expected(MismatchedInputException e) {
        Class<?> type = e.getTargetType();
        if (type == Boolean.class)
            return where(e).endsWith("dateFilter")
                    ? "这里只能写 true 或 false（是否随页面的日期筛选变化）；默认时间写在最外层的 dateFilter"
                    : "这里只能写 true 或 false";
        if (type == Integer.class) return "这里要写整数";
        if (type == String.class) return "这里要写一段文字";
        if (type == DataEaseDashboardSpec.Filter.class)
            return "条件要写成 {\"field\":\"字段名\",\"op\":\"in\",\"values\":[\"取值\"]}";
        if (type != null && Collection.class.isAssignableFrom(type)) return "这里要写数组 [ ]";
        return "这里要写对象 { }";
    }

    private static String refusal(UnrecognizedPropertyException e) {
        String name = e.getPropertyName();
        String reason = reason(name.toLowerCase(Locale.ROOT));
        String path =
                e.getPath().stream()
                        .map(JsonMappingException.Reference::getFieldName)
                        .filter(java.util.Objects::nonNull)
                        .collect(Collectors.joining("."));
        String elsewhere = elsewhere(name.toLowerCase(Locale.ROOT));
        if (elsewhere != null) return "没有「" + path + "」这个设置：" + elsewhere + "；本次没有保存，请改正后重试";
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

    /** Where something the platform does under another name is written; null for the rest. */
    private static String elsewhere(String name) {
        if (contains(name, "filter", "where", "condition"))
            return "只看一部分数据写在图的 filter 里，如 \"filter\":[{\"field\":\"字段名\",\"values\":[\"取值\"]}]";
        if (contains(name, "compare", "yoy", "mom", "growth", "同比", "环比"))
            return "环比、同比写在指标里，如 {\"field\":\"指标\",\"compare\":\"mom\"}，图按日、按月或按年画";
        if (contains(name, "stack", "group", "series", "breakdown", "color_by", "colorby"))
            return "再按一个字段拆分写 series（字段名），图用 bar-stack、bar-group、line 等类型";
        return null;
    }

    /** Why a commonly requested setting is refused; null for names nobody would ask for. */
    private static String reason(String name) {
        if (contains(name, "having")) return "不能按统计结果筛选，要看最高的几个请用 limit";
        if (contains(name, "ratio", "percent")) return "不能现算比率；看构成用环形图，看涨跌用指标里的 compare";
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
