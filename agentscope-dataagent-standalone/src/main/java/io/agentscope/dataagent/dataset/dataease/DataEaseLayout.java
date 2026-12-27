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
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.agentscope.dataagent.dataset.DatasetException;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardDesigner.Item;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * How the charts of each block are arranged. A layout only says which chart leads; where a block
 * has no chart of that kind it falls back to plain rows, so no place is ever left empty.
 */
enum DataEaseLayout {
    /** Plain rows, two charts side by side. */
    OVERVIEW("overview", "总览"),
    /** The first trend of every block across the page and taller. */
    TREND("trend", "趋势"),
    /** The first ranking of every block down the left half, two other charts stacked beside it. */
    RANKING("ranking", "排名");

    private static final int GRID = DataEaseDashboardDesigner.GRID;
    private static final int HALF = GRID / 2;

    /** How much taller a leading trend is. */
    private static final int TALLER = 4;

    private final String id;
    private final String label;

    DataEaseLayout(String id, String label) {
        this.id = id;
        this.label = label;
    }

    String id() {
        return id;
    }

    String label() {
        return label;
    }

    static DataEaseLayout named(String wanted) {
        if (wanted == null || wanted.isBlank()) return OVERVIEW;
        String w = wanted.trim();
        for (DataEaseLayout l : values())
            if (l.id.equalsIgnoreCase(w) || l.label.equals(w)) return l;
        throw new DatasetException(
                "没有版式「"
                        + w
                        + "」，layout 可选："
                        + String.join(
                                "、",
                                Stream.of(values()).map(l -> l.id + "（" + l.label + "）").toList())
                        + "；单独移动或缩放某张图请让用户在自助报表里拖动",
                400);
    }

    /**
     * Gives the charts of one block their places from line y on.
     *
     * @param items in reading order
     * @return the first line below them
     */
    int place(List<Item> items, int y) {
        Item lead = this == OVERVIEW ? null : lead(items);
        if (lead == null) return DataEaseDashboardDesigner.placeRows(items, y);
        List<Item> cards = items.stream().filter(i -> rank(i) == 0).toList();
        // A single key figure takes a place beside the lead, not a line of its own.
        boolean single = DataEaseDashboardDesigner.alone(cards);
        List<Item> rest = new ArrayList<>(items);
        rest.removeAll(cards);
        rest.remove(lead);
        if (!single) y = DataEaseDashboardDesigner.placeRows(cards, y);
        if (this == TREND) {
            int height = lead.height() + TALLER;
            if (single) DataEaseDashboardDesigner.beside(cards.get(0), lead, y, height);
            else put(lead, 1, y, GRID, height);
            y += height;
        } else {
            List<Item> beside =
                    Stream.concat(
                                    single ? cards.stream() : Stream.empty(),
                                    rest.stream().filter(i -> rank(i) != 3))
                            .limit(2)
                            .toList();
            rest.removeAll(beside);
            int height = beside.stream().mapToInt(Item::height).sum();
            if (beside.size() == 1) height = Math.max(height, lead.height());
            put(lead, 1, y, HALF, height);
            int top = y;
            for (Item i : beside) {
                int h = beside.size() == 1 ? height : i.height();
                put(i, HALF + 1, top, GRID - HALF, h);
                top += h;
            }
            y += height;
        }
        return DataEaseDashboardDesigner.placeRows(rest, y);
    }

    /** The chart a block is arranged around; null when it has none, or nothing to put beside it. */
    private Item lead(List<Item> items) {
        for (Item i : items)
            if (this == TREND ? rank(i) == 1 : ranking(i)) {
                boolean alone =
                        items.stream().noneMatch(o -> o != i && (rank(o) == 1 || rank(o) == 2));
                return this == RANKING && alone ? null : i;
            }
        return null;
    }

    private static int rank(Item i) {
        return DataEaseDashboardDesigner.rank(i);
    }

    /** Bars of categories; bars over time are no ranking. */
    private static boolean ranking(Item i) {
        if (i.type().endsWith("-horizontal")) return true;
        return i.type().startsWith("bar")
                && i.fresh() != null
                && i.fresh().at("/xAxis/0/deType").asInt() != 1;
    }

    private static void put(Item i, int x, int y, int w, int h) {
        DataEaseDashboardDesigner.place(i, x, y, w, h);
    }

    // ---- stored pages ----

    /** The layout a stored page is in; null when people arranged it themselves. */
    static DataEaseLayout of(DataEasePage page) {
        for (DataEaseLayout l : values()) if (l.fits(page)) return l;
        return null;
    }

    private boolean fits(DataEasePage page) {
        List<int[]> before = places(page);
        apply(page);
        List<int[]> after = places(page);
        boolean same = true;
        int k = 0;
        for (JsonNode c : page.components()) {
            int[] was = before.get(k);
            same &= java.util.Arrays.equals(was, after.get(k++));
            set((ObjectNode) c, was);
        }
        return same;
    }

    private static List<int[]> places(DataEasePage page) {
        List<int[]> out = new ArrayList<>();
        for (JsonNode c : page.components())
            out.add(
                    new int[] {
                        c.path("x").asInt(),
                        c.path("y").asInt(),
                        c.path("sizeX").asInt(),
                        c.path("sizeY").asInt()
                    });
        return out;
    }

    private static void set(ObjectNode c, int[] at) {
        c.put("x", at[0]).put("y", at[1]).put("sizeX", at[2]).put("sizeY", at[3]);
    }

    /**
     * Arranges a stored page anew, block by block. Nothing but places changes: headings keep their
     * order, and texts and other things people put between charts stay in their block, above the
     * charts when they were above them, else below.
     */
    void apply(DataEasePage page) {
        List<ObjectNode> all = new ArrayList<>();
        for (JsonNode c : page.components()) all.add((ObjectNode) c);
        all.sort(
                Comparator.comparingInt((ObjectNode c) -> y(c))
                        .thenComparingInt(c -> c.path("x").asInt()));
        List<ObjectNode> headings = all.stream().filter(DataEasePage::isHeading).toList();
        List<ObjectNode> top = new ArrayList<>();
        List<List<ObjectNode>> blocks = new ArrayList<>();
        for (ObjectNode c : all) {
            if (headings.contains(c)) blocks.add(new ArrayList<>(List.of(c)));
            else if (!blocks.isEmpty()) blocks.get(blocks.size() - 1).add(c);
            else top.add(c);
        }
        // What stands before the first heading: title and filter keep their place.
        int y = 1;
        List<ObjectNode> loose = new ArrayList<>();
        for (ObjectNode c : top)
            if (page.isChart(c)) loose.add(c);
            else if (loose.isEmpty()) y = Math.max(y, y(c) + c.path("sizeY").asInt());
            else loose.add(c);
        if (!loose.isEmpty()) y = block(page, loose, y);
        for (List<ObjectNode> b : blocks) {
            ObjectNode heading = b.get(0);
            heading.put("y", y);
            y = block(page, b.subList(1, b.size()), y + heading.path("sizeY").asInt());
        }
    }

    private int block(DataEasePage page, List<ObjectNode> members, int y) {
        List<Item> charts = new ArrayList<>();
        List<ObjectNode> above = new ArrayList<>();
        List<ObjectNode> below = new ArrayList<>();
        for (ObjectNode c : members)
            if (page.isChart(c)) charts.add(item(page, c));
            else (charts.isEmpty() ? above : below).add(c);
        charts.sort(Comparator.comparingInt(DataEaseLayout::rank));
        y = keep(above, y);
        y = place(charts, y);
        return keep(below, y);
    }

    private static Item item(DataEasePage page, ObjectNode c) {
        ObjectNode view = (ObjectNode) page.views().get(c.path("id").asText());
        String type = view.path("type").asText();
        Integer limit =
                DataEaseCanvasEditor.limited(view)
                        ? Integer.valueOf(view.path("resultCount").asInt())
                        : null;
        int[] size = DataEaseDashboardDesigner.preferredSize(view, limit, null, null);
        return new Item(
                c,
                view,
                type,
                c.path("id").asText(),
                view.path("tableId").asText(),
                "",
                size[0],
                size[1],
                false);
    }

    /** Moves things up or down together; those side by side stay side by side. */
    private static int keep(List<ObjectNode> parts, int y) {
        int from = 0;
        int end = 0;
        int next = y;
        for (ObjectNode c : parts) {
            if (y(c) >= end) {
                from = y(c);
                y = next;
            }
            end = Math.max(end, y(c) + c.path("sizeY").asInt());
            int at = y + y(c) - from;
            c.put("y", at);
            next = Math.max(next, at + c.path("sizeY").asInt());
        }
        return next;
    }

    private static int y(JsonNode c) {
        return c.path("y").asInt();
    }
}
