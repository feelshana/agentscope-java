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
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.web.util.HtmlUtils;

/**
 * A stored dashboard as people left it: every component (those inside tabs and groups included),
 * the section each chart sits under and which charts the date filter covers.
 */
final class DataEasePage {
    /** Marks the section headings the platform writes. */
    private static final String HEADING_MARK = "▍";

    /** Component name of the title card the platform writes. */
    static final String TITLE_CARD = "标题";

    /** The title in that card. */
    static final Pattern STRONG = Pattern.compile("(<strong>)([^<]*)(</strong>)");

    /** What a dashboard's name has behind it when there was one of that name already. */
    private static final Pattern NUMBERED = Pattern.compile("（\\d+）$");

    /**
     * @param parent the array holding the component, so it can be taken out
     * @param container name of the tab or group around it, null on the page itself
     */
    record Placed(ObjectNode component, ArrayNode parent, String container) {}

    private final ArrayNode components;
    private final ObjectNode views;
    private final Map<String, Placed> placed = new LinkedHashMap<>();

    private DataEasePage(ArrayNode components, ObjectNode views) {
        this.components = components;
        this.views = views;
        collect(components, null);
    }

    /** Works on copies: the stored dashboard stays as it was read, e.g. for undo. */
    static DataEasePage of(ObjectMapper json, JsonNode dashboard) {
        JsonNode parsed;
        try {
            String text = dashboard.path("componentData").asText("[]");
            parsed = json.readTree(text.isBlank() ? "[]" : text);
        } catch (IOException e) {
            throw new DatasetException("当前仪表盘组件数据无法解析", 502);
        }
        JsonNode views = dashboard.path("canvasViewInfo");
        return new DataEasePage(
                parsed instanceof ArrayNode a ? a : json.createArrayNode(),
                views instanceof ObjectNode o ? o.deepCopy() : json.createObjectNode());
    }

    /** The page being worked on, with whatever has been added to it. */
    static DataEasePage over(ArrayNode components, ObjectNode views) {
        return new DataEasePage(components, views);
    }

    private void collect(JsonNode list, String container) {
        if (!(list instanceof ArrayNode array)) return;
        for (JsonNode node : array) {
            if (!(node instanceof ObjectNode c)) continue;
            placed.put(c.path("id").asText(), new Placed(c, array, container));
            String name = c.path("name").asText(c.path("component").asText());
            if ("Group".equals(c.path("component").asText())) collect(c.path("propValue"), name);
            else if ("DeTabs".equals(c.path("component").asText()))
                for (JsonNode tab : c.path("propValue"))
                    collect(tab.path("componentData"), name + "/" + tab.path("title").asText());
        }
    }

    ArrayNode components() {
        return components;
    }

    ObjectNode views() {
        return views;
    }

    Map<String, Placed> placed() {
        return placed;
    }

    static boolean isFilter(JsonNode component) {
        return "VQuery".equals(component.path("component").asText());
    }

    static boolean isText(JsonNode component) {
        return "rich-text".equals(component.path("innerType").asText());
    }

    static boolean isContainer(JsonNode component) {
        String kind = component.path("component").asText();
        return "Group".equals(kind) || "DeTabs".equals(kind);
    }

    static boolean isHeading(JsonNode component) {
        return isText(component) && html(component).contains(HEADING_MARK);
    }

    static boolean isTitleCard(JsonNode component) {
        return isText(component) && TITLE_CARD.equals(component.path("name").asText());
    }

    /**
     * The title on the page; null without one or when it is not the dashboard's name. A name that was
     * taken already has a number behind it that the page does not show.
     */
    String title(String name) {
        for (JsonNode c : components) {
            if (!isTitleCard(c)) continue;
            String shown = heading(c);
            boolean named =
                    shown.equals(name) || shown.equals(NUMBERED.matcher(name).replaceFirst(""));
            return shown.isEmpty() || !named ? null : shown;
        }
        return null;
    }

    /** The title in the title card, without the line under it; empty when it was written anew. */
    static String heading(JsonNode titleCard) {
        Matcher strong = STRONG.matcher(html(titleCard));
        return strong.find() ? HtmlUtils.htmlUnescape(strong.group(2)).trim() : "";
    }

    /** Whether it stands beside the title, in the same bar. */
    boolean inHeader(JsonNode component) {
        for (JsonNode c : components)
            if (isTitleCard(c)) return c.path("y").asInt() == component.path("y").asInt();
        return false;
    }

    boolean isChart(JsonNode component) {
        // DataEase keeps the colours of a filter in a view too.
        return !isText(component)
                && !isFilter(component)
                && views.path(component.path("id").asText()).isObject();
    }

    static String html(JsonNode component) {
        return component.path("propValue").path("textValue").asText();
    }

    static String text(JsonNode component) {
        return html(component)
                .replaceAll("<[^>]+>", " ")
                .replaceAll("&nbsp;|" + HEADING_MARK, " ")
                .replaceAll("\\s+", " ")
                .trim();
    }

    /** What people call the component: chart title, the words of a text, else its name. */
    String title(JsonNode component) {
        if (isText(component)) return text(component);
        String name = component.path("name").asText(component.path("component").asText());
        return views.path(component.path("id").asText()).path("title").asText(name);
    }

    /** The section heading above a chart on the page, null without one. */
    String section(JsonNode component) {
        int y = component.path("y").asInt();
        ObjectNode above = null;
        for (JsonNode c : components)
            if (isHeading(c)
                    && c.path("y").asInt() <= y
                    && (above == null || c.path("y").asInt() > above.path("y").asInt()))
                above = (ObjectNode) c;
        return above == null ? null : text(above);
    }

    /** First free row under everything on the page. */
    int bottom() {
        int bottom = 1;
        for (JsonNode c : components)
            bottom = Math.max(bottom, c.path("y").asInt() + c.path("sizeY").asInt());
        return bottom;
    }

    int maxDragId() {
        int max = 0;
        for (Placed p : placed.values())
            max = Math.max(max, p.component().path("_dragId").asInt(0));
        return max;
    }

    /** Conditions of every query component on the page, whoever made them. */
    List<ObjectNode> conditions() {
        List<ObjectNode> out = new ArrayList<>();
        for (Placed p : placed.values())
            if (isFilter(p.component()))
                for (JsonNode cond : p.component().path("propValue"))
                    if (cond instanceof ObjectNode o) out.add(o);
        return out;
    }

    /** Date range conditions only (display type 7), the kind the platform makes and edits. */
    List<ObjectNode> dateConditions() {
        return conditions().stream()
                .filter(c -> "7".equals(c.path("displayType").asText()))
                .toList();
    }

    /** Whether a date filter covers the chart; null when the page has no date filter. */
    Boolean dateFiltered(String viewId) {
        List<ObjectNode> dates = dateConditions();
        if (dates.isEmpty()) return null;
        for (ObjectNode cond : dates)
            for (JsonNode id : cond.path("checkedFields"))
                if (viewId.equals(id.asText())) return true;
        return false;
    }
}
