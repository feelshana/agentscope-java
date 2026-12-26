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
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.ToIntFunction;

/**
 * The rows of a stored page. When a chart comes or goes, its row fills the page again and what
 * lies below moves as one piece, so no hole stays behind; other rows keep their shape and nothing
 * but position and size ever changes. It only works on clean rows, i.e. components standing side
 * by side with one height: anything people arranged differently is left as it is.
 */
final class DataEaseRows {
    /** Rank of anything that is not a chart, see {@link DataEaseDashboardDesigner#rank(String)}. */
    static final int OTHER = -1;

    private static final int KPI = 0;
    private static final int TABLE = 3;
    private static final int GRID = DataEaseDashboardDesigner.GRID;

    private final ArrayNode components;
    private final ToIntFunction<JsonNode> rank;
    private final Predicate<JsonNode> needsWidth;
    private final Function<JsonNode, Cells> cells;

    /**
     * What a key figure takes: a card is one cell, a chart of several figures one for each.
     *
     * @param count cells side by side
     * @param height rows of the page it needs, by the cells on its whole line
     */
    record Cells(int count, java.util.function.IntUnaryOperator height) {}

    /**
     * @param components the page's own components, edited in place
     * @param rank reading order of a component within its section, OTHER when it is no chart
     * @param needsWidth charts that would become hard to read if they gave up half of their row
     * @param cells room a KPI card or an indicator trend needs
     */
    DataEaseRows(
            ArrayNode components,
            ToIntFunction<JsonNode> rank,
            Predicate<JsonNode> needsWidth,
            Function<JsonNode, Cells> cells) {
        this.components = components;
        this.rank = rank;
        this.needsWidth = needsWidth;
        this.cells = cells;
    }

    /**
     * Closes the hole of a component that was just taken out.
     *
     * @return false when its row was not a clean one; the hole stays
     */
    boolean close(ObjectNode gone) {
        List<ObjectNode> rest = band(y(gone), height(gone));
        if (rest == null) return false;
        if (rest.isEmpty()) {
            shift(end(gone), -height(gone));
            return true;
        }
        List<ObjectNode> whole = new ArrayList<>(rest);
        whole.add(gone);
        if (!flush(whole)) return false;
        whole.sort(Comparator.comparingInt(DataEaseRows::x));
        if (!isCards(whole)) {
            fill(rest);
            return true;
        }
        List<List<ObjectNode>> group = cardRows(whole);
        Integer own = own(group);
        int before = group.stream().mapToInt(r -> height(r.get(0))).sum();
        List<ObjectNode> cards = new ArrayList<>();
        for (List<ObjectNode> row : group) for (ObjectNode c : row) if (c != gone) cards.add(c);
        deal(cards, y(group.get(0).get(0)), before, own);
        return true;
    }

    /**
     * Gives a key figure that has more or fewer cells now the room it needs, together with the ones
     * around it. Nothing moves where it does not stand in an even row of key figures.
     *
     * @param was what it took before
     */
    void resized(ObjectNode chart, Cells was) {
        Cells now = cells.apply(chart);
        if (now.count() == was.count()
                && now.height().applyAsInt(now.count()) == was.height().applyAsInt(was.count()))
            return;
        List<ObjectNode> row = band(y(chart), height(chart));
        earlier = chart;
        earlierCells = was;
        List<List<ObjectNode>> group;
        Integer own;
        try {
            if (row == null || !isCards(row)) return;
            group = cardRows(row);
            own = own(group);
        } finally {
            earlier = null;
        }
        int before = group.stream().mapToInt(r -> height(r.get(0))).sum();
        List<ObjectNode> cards = new ArrayList<>();
        group.forEach(cards::addAll);
        deal(cards, y(group.get(0).get(0)), before, own);
    }

    private ObjectNode earlier;
    private Cells earlierCells;

    private Cells cells(JsonNode c) {
        return c == earlier ? earlierCells : cells.apply(c);
    }

    /**
     * Finds a place for a new chart between two lines of the page: a hole beside charts of its
     * kind, half of the last chart that has a row to itself, the row of KPI cards, or a row of its
     * own after the charts that read before it.
     *
     * @return false when the page is not arranged in rows there; nothing has changed then
     */
    boolean place(ObjectNode chart, int width, int height, int from, int to) {
        int mine = rank.applyAsInt(chart);
        List<List<ObjectNode>> rows = rows(from, to);
        // Arranged by hand: moving things around there would undo what people did.
        if (!rows.stream().allMatch(this::clean)) return false;
        if (mine == KPI || mine != TABLE && width <= GRID / 2) {
            List<List<ObjectNode>> alike = rows.stream().filter(r -> sameKind(r, mine)).toList();
            for (List<ObjectNode> row : alike)
                if ((mine != KPI || height <= height(row.get(0))) && intoHole(row, chart, width))
                    return true;
            if (!alike.isEmpty() && beside(alike.get(alike.size() - 1), chart, width, height))
                return true;
        }
        int top = from;
        boolean leading = true;
        for (List<ObjectNode> row : rows) {
            int kind = row.stream().mapToInt(rank).max().orElse(OTHER);
            if (kind != OTHER) leading = false;
            if (kind == OTHER ? leading : kind <= mine)
                top = row.stream().mapToInt(DataEaseRows::end).max().orElse(top);
        }
        return insert(chart, top, height);
    }

    /** Opens a row across the page at this line. */
    boolean insert(ObjectNode component, int top, int height) {
        for (JsonNode c : components) if (y(c) < top && end(c) > top) return false;
        shift(top, height);
        set(component, 1, top, GRID, height);
        return true;
    }

    /** Whether anything stands, even partly, between two lines. */
    boolean occupied(int from, int to) {
        for (JsonNode c : components) if (y(c) < to && end(c) > from) return true;
        return false;
    }

    private boolean sameKind(List<ObjectNode> row, int mine) {
        for (ObjectNode c : row) {
            int kind = rank.applyAsInt(c);
            if (kind == OTHER || kind == TABLE || (kind == KPI) != (mine == KPI)) return false;
        }
        return true;
    }

    private static boolean intoHole(List<ObjectNode> row, ObjectNode chart, int width) {
        int x = 1;
        int hole = 0;
        int at = 0;
        for (ObjectNode c : row) {
            if (x(c) - x > hole) {
                hole = x(c) - x;
                at = x;
            }
            x = Math.max(x, x(c) + width(c));
        }
        if (GRID + 1 - x > hole) {
            hole = GRID + 1 - x;
            at = x;
        }
        // Two thirds of the usual width still read well.
        if (hole * 3 < width * 2) return false;
        set(chart, at, y(row.get(0)), hole, height(row.get(0)));
        return true;
    }

    private boolean beside(List<ObjectNode> row, ObjectNode chart, int width, int height) {
        if (!flush(row)) return false;
        boolean kpi = rank.applyAsInt(chart) == KPI;
        if (!kpi && (row.size() > 1 || needsWidth.test(row.get(0)))) return false;
        int top = y(row.get(0));
        int tall = height(row.get(0));
        if (kpi) {
            List<List<ObjectNode>> group = cardRows(row);
            Integer own = own(group);
            int before = group.stream().mapToInt(r -> height(r.get(0))).sum();
            List<ObjectNode> cards = new ArrayList<>();
            group.forEach(cards::addAll);
            cards.add(chart);
            deal(
                    cards,
                    y(group.get(0).get(0)),
                    before,
                    own == null ? null : Integer.valueOf(Math.max(own, height)));
            return true;
        }
        if (height > tall) {
            shift(top + tall, height - tall);
            tall = height;
            for (ObjectNode c : row) c.put("sizeY", tall);
        }
        set(row.get(0), 1, top, GRID - width, tall);
        set(chart, GRID - width + 1, top, width, tall);
        return true;
    }

    // ---- KPI cards ----

    /** This row of KPI cards with the even ones directly above and below it, top to bottom. */
    private List<List<ObjectNode>> cardRows(List<ObjectNode> row) {
        List<List<ObjectNode>> out = new ArrayList<>(List.of(row));
        if (!isEven(row)) return out;
        while (true) {
            int top = y(out.get(0).get(0));
            List<ObjectNode> above = touching(c -> end(c) == top);
            if (above == null || !isCards(above)) break;
            out.add(0, above);
        }
        while (true) {
            int end = end(out.get(out.size() - 1).get(0));
            List<ObjectNode> below = touching(c -> y(c) == end);
            if (below == null || !isCards(below)) break;
            out.add(below);
        }
        return out;
    }

    /** The clean row a component of this kind stands in, null without one. */
    private List<ObjectNode> touching(Predicate<JsonNode> kind) {
        for (JsonNode c : components) if (kind.test(c)) return band(y(c), height(c));
        return null;
    }

    /** The height people gave to rows of key figures; null when it is what the figures need. */
    private Integer own(List<List<ObjectNode>> rows) {
        for (List<ObjectNode> row : rows)
            if (height(row.get(0)) != tallest(row)) return height(row.get(0));
        return null;
    }

    private int tallest(List<ObjectNode> row) {
        int across = row.stream().mapToInt(c -> cells(c).count()).sum();
        return row.stream().mapToInt(c -> cells(c).height().applyAsInt(across)).max().orElse(0);
    }

    private boolean isCards(List<ObjectNode> row) {
        return !row.isEmpty()
                && row.stream().allMatch(c -> rank.applyAsInt(c) == KPI)
                && flush(row)
                && isEven(row);
    }

    /**
     * Spreads key figures over as few rows as they need, each about as full as the others.
     *
     * @param before rows of the page they took so far, starting at top
     * @param own height people gave them, null for what they need
     */
    private void deal(List<ObjectNode> cards, int top, int before, Integer own) {
        List<List<ObjectNode>> lines = new ArrayList<>();
        int from = 0;
        for (int size :
                DataEaseDashboardDesigner.lines(
                        cards.stream().mapToInt(c -> cells(c).count()).toArray())) {
            lines.add(cards.subList(from, from + size));
            from += size;
        }
        int after = 0;
        for (List<ObjectNode> line : lines) after += own != null ? own : tallest(line);
        shift(top + before, after - before);
        for (List<ObjectNode> line : lines) {
            int tall = own != null ? own : tallest(line);
            for (ObjectNode c : line) set(c, 1, top, GRID, tall);
            even(line);
            top += tall;
        }
    }

    // ---- rows ----

    /** Components that start between two lines, by the line they start on. */
    private List<List<ObjectNode>> rows(int from, int to) {
        Map<Integer, List<ObjectNode>> out = new TreeMap<>();
        for (JsonNode c : components)
            if (c instanceof ObjectNode o && y(o) >= from && y(o) < to)
                out.computeIfAbsent(y(o), k -> new ArrayList<>()).add(o);
        out.values().forEach(r -> r.sort(Comparator.comparingInt(DataEaseRows::x)));
        return new ArrayList<>(out.values());
    }

    private boolean clean(List<ObjectNode> row) {
        return band(y(row.get(0)), height(row.get(0))) != null;
    }

    /** The components filling exactly this band; null when others reach into it. */
    private List<ObjectNode> band(int top, int height) {
        List<ObjectNode> out = new ArrayList<>();
        for (JsonNode n : components) {
            if (!(n instanceof ObjectNode c) || end(c) <= top || y(c) >= top + height) continue;
            if (y(c) != top || height(c) != height) return null;
            out.add(c);
        }
        out.sort(Comparator.comparingInt(DataEaseRows::x));
        return out;
    }

    /** Side by side from the left edge to the right one. */
    private static boolean flush(List<ObjectNode> row) {
        int x = 1;
        for (ObjectNode c :
                row.stream().sorted(Comparator.comparingInt(DataEaseRows::x)).toList()) {
            if (x(c) != x) return false;
            x += width(c);
        }
        return x == GRID + 1;
    }

    /** Widens a row to the full page: evenly when it was even, else keeping its proportions. */
    private void fill(List<ObjectNode> row) {
        if (isEven(row)) {
            even(row);
            return;
        }
        int total = row.stream().mapToInt(DataEaseRows::width).sum();
        int x = 1;
        int seen = 0;
        for (ObjectNode c : row) {
            seen += width(c);
            int next = 1 + seen * GRID / total;
            c.put("x", x);
            c.put("sizeX", next - x);
            x = next;
        }
    }

    /** Whether everything in a row, cell by cell, is equally wide. */
    private boolean isEven(List<ObjectNode> row) {
        double min = Double.MAX_VALUE;
        double max = 0;
        for (ObjectNode c : row) {
            double each = (double) width(c) / cells(c).count();
            min = Math.min(min, each);
            max = Math.max(max, each);
        }
        return max - min <= 2;
    }

    private void even(List<ObjectNode> row) {
        int[] x =
                DataEaseDashboardDesigner.edges(
                        row.stream().mapToInt(c -> cells(c).count()).toArray());
        for (int i = 0; i < row.size(); i++) {
            row.get(i).put("x", 1 + x[i]);
            row.get(i).put("sizeX", x[i + 1] - x[i]);
        }
    }

    private void shift(int from, int by) {
        for (JsonNode c : components)
            if (c instanceof ObjectNode o && y(o) >= from) o.put("y", y(o) + by);
    }

    private static void set(ObjectNode c, int x, int y, int w, int h) {
        c.put("x", x);
        c.put("y", y);
        c.put("sizeX", w);
        c.put("sizeY", h);
    }

    private static int x(JsonNode c) {
        return c.path("x").asInt();
    }

    private static int y(JsonNode c) {
        return c.path("y").asInt();
    }

    private static int width(JsonNode c) {
        return c.path("sizeX").asInt();
    }

    private static int height(JsonNode c) {
        return c.path("sizeY").asInt();
    }

    private static int end(JsonNode c) {
        return y(c) + height(c);
    }
}
