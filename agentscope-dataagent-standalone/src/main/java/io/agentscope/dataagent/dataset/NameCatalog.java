package io.agentscope.dataagent.dataset;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * spec165: which names a summary table holds and which value combinations really exist, read from
 * its rows. It locates the one existing row a question means: among the combinations carrying every
 * condition, the one with no further condition. Numbers are kept only as fingerprints to recognise
 * a node repeated on a lower level; an answer always queries the number again.
 */
public final class NameCatalog {

    /**
     * A table's dimension columns, the summary values of each column, and its measure columns, in
     * the order {@link Row} gives them. A column without summary values has none declared.
     */
    public record Shape(
            List<String> dimensions, Map<String, Set<String>> totals, List<String> measures) {
        public Shape {
            dimensions = List.copyOf(dimensions);
            totals = Map.copyOf(totals);
            measures = List.copyOf(measures);
        }

        private int index(String column) {
            for (int i = 0; i < dimensions.size(); i++)
                if (dimensions.get(i).equalsIgnoreCase(column)) return i;
            return -1;
        }
    }

    /** One table row; a null dimension or measure is a database NULL. */
    public record Row(String period, List<String> dimensions, List<String> measures) {}

    /** A column holding a value. */
    public record Pin(String column, String value) {}

    /** A combination: the columns it sets, in table order; every other column is a summary. */
    public record Cell(List<Pin> pins) {
        public Cell {
            pins = List.copyOf(pins);
        }

        public String value(String column) {
            for (Pin p : pins) if (p.column().equalsIgnoreCase(column)) return p.value();
            return null;
        }
    }

    public enum Kind {
        ONE,
        SEVERAL,
        NONE
    }

    /** Where a question's conditions lead; {@code SEVERAL} cells are never added up. */
    public record Location(Kind kind, List<Cell> cells) {}

    /** One combination holding different numbers of one measure in the same period. */
    public record Conflict(Cell cell, String period, String measure, List<String> values) {}

    /** A name that stands for several unrelated combinations until a person picks its default. */
    public record Ambiguity(String name, List<Cell> cells) {}

    private record Entry(String[] values, Set<String> distinct, String fingerprint) {}

    private final Shape shape;
    private final List<Entry> entries;
    private final Map<String, List<Entry>> byValue = new LinkedHashMap<>();
    private final Map<String, Set<String>> constants;
    private final List<Conflict> conflicts;
    private final boolean[][] under;
    private final Map<String, Set<String>> summaries;

    private NameCatalog(
            Shape shape,
            List<Entry> entries,
            Map<String, Set<String>> constants,
            Map<String, Set<String>> summaries,
            List<Conflict> conflicts) {
        this.summaries = summaries;
        this.shape = shape;
        this.entries = entries;
        this.constants = constants;
        this.conflicts = List.copyOf(conflicts);
        for (Entry e : entries)
            for (String v : e.distinct()) byValue.computeIfAbsent(v, k -> new ArrayList<>()).add(e);
        this.under = nesting(shape.dimensions().size(), entries);
    }

    /** Reads the rows once; their order does not matter. */
    public static NameCatalog of(Shape shape, Iterable<Row> rows) {
        int n = shape.dimensions().size();
        List<Set<String>> seen = new ArrayList<>();
        for (int i = 0; i < n; i++) seen.add(new LinkedHashSet<>());
        // combination -> period -> measure -> distinct numbers
        Map<List<String>, Map<String, List<Set<String>>>> cells = new LinkedHashMap<>();
        for (Row row : rows) {
            if (row.dimensions().size() != n || row.measures().size() != shape.measures().size())
                throw new IllegalArgumentException("行的列数与表结构不一致");
            List<String> key = new ArrayList<>(n);
            for (int i = 0; i < n; i++) {
                String v = row.dimensions().get(i);
                v = v == null ? "" : v.strip();
                seen.get(i).add(v);
                key.add(total(shape, i, v) ? null : v);
            }
            List<Set<String>> numbers =
                    cells.computeIfAbsent(key, k -> new TreeMap<>())
                            .computeIfAbsent(
                                    row.period(),
                                    k -> {
                                        List<Set<String>> s = new ArrayList<>();
                                        for (int i = 0; i < shape.measures().size(); i++)
                                            s.add(new java.util.TreeSet<>());
                                        return s;
                                    });
            for (int i = 0; i < numbers.size(); i++)
                numbers.get(i).add(number(row.measures().get(i)));
        }
        // A column with a single value says what the table covers; it never tells rows apart.
        Map<String, Set<String>> constants = new LinkedHashMap<>();
        for (int i = 0; i < n; i++)
            if (seen.get(i).size() == 1) constants.put(shape.dimensions().get(i), seen.get(i));
        List<Entry> entries = new ArrayList<>();
        List<Conflict> conflicts = new ArrayList<>();
        cells.forEach(
                (key, periods) -> {
                    String[] values = key.toArray(String[]::new);
                    for (int i = 0; i < n; i++)
                        if (constants.containsKey(shape.dimensions().get(i))) values[i] = null;
                    Set<String> distinct = new LinkedHashSet<>();
                    for (String v : values) if (v != null) distinct.add(v);
                    Entry e = new Entry(values, distinct, periods.toString());
                    entries.add(e);
                    periods.forEach(
                            (period, numbers) -> {
                                for (int i = 0; i < numbers.size(); i++)
                                    if (numbers.get(i).size() > 1)
                                        conflicts.add(
                                                new Conflict(
                                                        cell(shape, e),
                                                        period,
                                                        shape.measures().get(i),
                                                        List.copyOf(numbers.get(i))));
                            });
                });
        Map<String, Set<String>> summaries = new LinkedHashMap<>();
        for (int i = 0; i < n; i++)
            for (String v : seen.get(i))
                if (total(shape, i, v))
                    summaries
                            .computeIfAbsent(shape.dimensions().get(i), k -> new LinkedHashSet<>())
                            .add(v);
        return new NameCatalog(shape, entries, constants, summaries, conflicts);
    }

    /** Whether the column holds summary rows, so a value in it can be part of a whole. */
    boolean hasTotal(String column) {
        return !summaries.getOrDefault(column, Set.of()).isEmpty();
    }

    /** Everything but the numbers, as published next to the Cube. */
    ObjectNode toJson(ObjectMapper json) {
        ObjectNode out = json.createObjectNode();
        out.set("dimensions", json.valueToTree(shape.dimensions()));
        out.set("measures", json.valueToTree(shape.measures()));
        out.set("constants", json.valueToTree(constants));
        out.set("summaries", json.valueToTree(summaries));
        // Equal numbers only matter as "the same or not", so each distinct set becomes a number.
        Map<String, Integer> groups = new LinkedHashMap<>();
        ArrayNode rows = out.putArray("cells");
        Map<Cell, Integer> at = new LinkedHashMap<>();
        for (Entry e : entries) {
            at.put(cell(shape, e), rows.size());
            ArrayNode row = rows.addArray();
            row.add(groups.computeIfAbsent(e.fingerprint(), k -> groups.size()));
            for (String v : e.values()) row.add(v);
        }
        ArrayNode clashes = out.putArray("conflicts");
        for (Conflict c : conflicts)
            clashes.addObject()
                    .put("cell", at.get(c.cell()))
                    .put("period", c.period())
                    .put("measure", c.measure());
        return out;
    }

    static NameCatalog fromJson(JsonNode in) {
        List<String> dimensions = strings(in.path("dimensions"));
        Map<String, Set<String>> summaries = sets(in.path("summaries"));
        Shape shape = new Shape(dimensions, summaries, strings(in.path("measures")));
        List<Entry> entries = new ArrayList<>();
        for (JsonNode row : in.path("cells")) {
            if (row.size() != dimensions.size() + 1)
                throw new IllegalArgumentException("名称目录的列数不一致");
            String[] values = new String[dimensions.size()];
            Set<String> distinct = new LinkedHashSet<>();
            for (int i = 0; i < values.length; i++)
                if (!row.get(i + 1).isNull()) distinct.add(values[i] = row.get(i + 1).asText());
            entries.add(new Entry(values, distinct, row.get(0).asText()));
        }
        List<Conflict> conflicts = new ArrayList<>();
        for (JsonNode c : in.path("conflicts"))
            conflicts.add(
                    new Conflict(
                            cell(shape, entries.get(c.path("cell").asInt())),
                            c.path("period").asText(),
                            c.path("measure").asText(),
                            List.of()));
        return new NameCatalog(shape, entries, sets(in.path("constants")), summaries, conflicts);
    }

    private static List<String> strings(JsonNode in) {
        List<String> out = new ArrayList<>();
        in.forEach(v -> out.add(v.asText()));
        return out;
    }

    private static Map<String, Set<String>> sets(JsonNode in) {
        Map<String, Set<String>> out = new LinkedHashMap<>();
        in.properties()
                .forEach(e -> out.put(e.getKey(), new LinkedHashSet<>(strings(e.getValue()))));
        return out;
    }

    /** The values a row of this combination holds in a column, as the table writes them. */
    public List<String> written(Cell cell, String column) {
        String v = cell.value(column);
        if (v != null) return List.of(v);
        Set<String> fixed = constants.get(column);
        return List.copyOf(fixed != null ? fixed : summaries.getOrDefault(column, Set.of()));
    }

    /** Columns a name appears in. */
    public Set<String> columnsOf(Pin pin) {
        return pin.column() == null ? columnsOf(pin.value()) : Set.of(pin.column());
    }

    /**
     * The rows splitting the located object by columns: one location per existing combination of
     * their detail values. A row limited by anything else than the object and the columns' own
     * upper levels counts a smaller scope and is left out.
     */
    public List<Cell> split(
            Collection<Pin> conditions, Map<String, String> defaults, List<String> columns) {
        Set<List<Pin>> values = new LinkedHashSet<>();
        for (Entry e : entries) {
            List<Pin> by = new ArrayList<>();
            for (String c : columns) {
                int i = shape.index(c);
                if (i >= 0 && e.values()[i] != null) by.add(new Pin(c, e.values()[i]));
            }
            if (by.size() == columns.size()
                    && conditions.stream().allMatch(p -> constant(p) || matches(e, p)))
                values.add(by);
        }
        List<Cell> whole = locate(conditions, defaults).cells();
        Set<String> free = new LinkedHashSet<>();
        for (String c : shape.dimensions())
            if (columns.stream().anyMatch(g -> g.equalsIgnoreCase(c) || isUpper(c, g))) free.add(c);
        Set<Cell> out = new LinkedHashSet<>();
        for (List<Pin> by : values) {
            List<Pin> pins = new ArrayList<>(conditions);
            pins.addAll(by);
            for (Cell cell : locate(pins, defaults).cells())
                if (whole.stream().anyMatch(w -> sameScope(w, cell, free))) out.add(cell);
        }
        return List.copyOf(out);
    }

    /** Whether {@code upper} is always set where {@code column} is: a level above it. */
    private boolean isUpper(String upper, String column) {
        int u = shape.index(upper);
        int c = shape.index(column);
        boolean seen = false;
        for (Entry e : entries) {
            if (c < 0 || e.values()[c] == null) continue;
            if (e.values()[u] == null) return false;
            seen = true;
        }
        return seen;
    }

    private boolean sameScope(Cell whole, Cell part, Set<String> free) {
        for (String c : shape.dimensions())
            if (!free.contains(c) && !java.util.Objects.equals(whole.value(c), part.value(c)))
                return false;
        return true;
    }

    public int size() {
        return entries.size();
    }

    public List<Cell> cells() {
        return entries.stream().map(e -> cell(shape, e)).toList();
    }

    public List<Conflict> conflicts() {
        return conflicts;
    }

    /** Whether two combinations hold the same numbers in every period read. */
    boolean sameNumbers(Cell a, Cell b) {
        String x = fingerprint(a);
        return x != null && x.equals(fingerprint(b));
    }

    private String fingerprint(Cell c) {
        for (Entry e : entries) if (cell(shape, e).equals(c)) return e.fingerprint();
        return null;
    }

    /** Every value a person can name, with the columns it appears in. */
    public Map<String, Set<String>> names() {
        Map<String, Set<String>> out = new LinkedHashMap<>();
        for (Entry e : entries)
            for (int i = 0; i < e.values().length; i++)
                if (e.values()[i] != null && !e.values()[i].isEmpty())
                    out.computeIfAbsent(e.values()[i], k -> new LinkedHashSet<>())
                            .add(shape.dimensions().get(i));
        constants.forEach(
                (column, values) -> {
                    for (String v : values)
                        if (!v.isEmpty() && !total(shape, shape.index(column), v))
                            out.computeIfAbsent(v, k -> new LinkedHashSet<>()).add(column);
                });
        return out;
    }

    /**
     * Locates the row that carries every condition and nothing more.
     *
     * @param conditions one entry per word of the question; a pin without a column matches the
     *     value in any column
     * @param defaults what the table means when the question does not say (column to value). Given
     *     up for a question whose conditions exist only outside them
     */
    public Location locate(Collection<Pin> conditions, Map<String, String> defaults) {
        List<Pin> asked = new ArrayList<>();
        for (Pin p : new LinkedHashSet<>(conditions)) if (!constant(p)) asked.add(p);
        List<Pin> assumed = new ArrayList<>(asked);
        for (Map.Entry<String, String> d : defaults.entrySet()) {
            boolean named =
                    asked.stream()
                            .anyMatch(
                                    p ->
                                            p.column() == null
                                                    ? columnsOf(p.value()).contains(d.getKey())
                                                    : p.column().equalsIgnoreCase(d.getKey()));
            Pin pin = new Pin(d.getKey(), d.getValue());
            if (!named && !constant(pin)) assumed.add(pin);
        }
        Location found = locate(assumed);
        return found.kind() == Kind.NONE && assumed.size() > asked.size() ? locate(asked) : found;
    }

    /** Names that still stand for several combinations under the table's defaults. */
    public List<Ambiguity> ambiguities(Map<String, String> defaults) {
        List<Ambiguity> out = new ArrayList<>();
        for (String name : byValue.keySet()) {
            if (name.isEmpty()) continue;
            Location l = locate(List.of(new Pin(null, name)), defaults);
            if (l.kind() == Kind.SEVERAL) out.add(new Ambiguity(name, l.cells()));
        }
        return out;
    }

    private Location locate(List<Pin> pins) {
        List<Entry> found = new ArrayList<>();
        for (Entry e : candidates(pins))
            if (pins.stream().allMatch(p -> matches(e, p))) found.add(e);
        // Fewest conditions first, so a kept row can only be beaten by one already kept.
        found.sort(Comparator.comparingInt(NameCatalog::conditions));
        List<Entry> kept = new ArrayList<>();
        for (Entry e : found) if (kept.stream().noneMatch(k -> covers(k, e))) kept.add(e);
        List<Entry> out = new ArrayList<>();
        for (Entry e : kept)
            if (kept.stream().noneMatch(k -> k != e && standsFor(k, e, pins, kept))) out.add(e);
        return new Location(
                out.isEmpty() ? Kind.NONE : out.size() == 1 ? Kind.ONE : Kind.SEVERAL,
                out.stream().map(e -> cell(shape, e)).toList());
    }

    private Collection<Entry> candidates(List<Pin> pins) {
        Collection<Entry> best = entries;
        for (Pin p : pins) {
            List<Entry> of = byValue.getOrDefault(p.value(), List.of());
            if (of.size() < best.size()) best = of;
        }
        return best;
    }

    private boolean matches(Entry e, Pin p) {
        if (p.column() == null) return e.distinct().contains(p.value());
        int i = shape.index(p.column());
        return i >= 0 && p.value().equals(e.values()[i]);
    }

    private boolean constant(Pin p) {
        for (Map.Entry<String, Set<String>> c : constants.entrySet())
            if ((p.column() == null || p.column().equalsIgnoreCase(c.getKey()))
                    && c.getValue().contains(p.value())
                    && (p.column() != null || !byValue.containsKey(p.value()))) return true;
        return false;
    }

    private Set<String> columnsOf(String value) {
        Set<String> out = new LinkedHashSet<>();
        for (Entry e : byValue.getOrDefault(value, List.of()))
            for (int i = 0; i < e.values().length; i++)
                if (value.equals(e.values()[i])) out.add(shape.dimensions().get(i));
        return out;
    }

    private static int conditions(Entry e) {
        int n = 0;
        for (String v : e.values()) if (v != null) n++;
        return n;
    }

    /** Whether {@code b} only adds conditions to {@code a}. */
    private static boolean covers(Entry a, Entry b) {
        for (int i = 0; i < a.values().length; i++)
            if (a.values()[i] != null && !a.values()[i].equals(b.values()[i])) return false;
        return true;
    }

    /**
     * Whether {@code a} is what people mean by the name although {@code b} carries it too: the same
     * name on an upper level of one hierarchy, with no qualifier {@code b} lacks. Two columns that
     * are not levels of one hierarchy (a play type and a content class) never stand for each other.
     */
    private boolean standsFor(Entry a, Entry b, List<Pin> pins, List<Entry> kept) {
        if (!b.distinct().containsAll(a.distinct())) return false;
        boolean fewer = a.distinct().size() < b.distinct().size();
        if (!fewer) {
            // The same names on other levels: one object only when every number agrees.
            if (!a.fingerprint().equals(b.fingerprint())) return false;
            if (kept.indexOf(a) > kept.indexOf(b)) return false;
        }
        for (Pin p : pins) {
            if (p.column() != null) continue;
            int x = first(a, p.value());
            int y = first(b, p.value());
            if (x != y && !under[y][x] && !under[x][y]) return false;
        }
        return true;
    }

    private static int first(Entry e, String value) {
        return Arrays.asList(e.values()).indexOf(value);
    }

    /** {@code [lower][upper]}: the lower column is never set unless the upper one is. */
    private static boolean[][] nesting(int n, List<Entry> entries) {
        boolean[][] out = new boolean[n][n];
        for (int lower = 0; lower < n; lower++)
            for (int upper = 0; upper < n; upper++) {
                if (lower == upper) continue;
                boolean used = false;
                boolean nested = true;
                for (Entry e : entries)
                    if (e.values()[lower] != null) {
                        used = true;
                        if (e.values()[upper] == null) {
                            nested = false;
                            break;
                        }
                    }
                out[lower][upper] = used && nested;
            }
        return out;
    }

    private static Cell cell(Shape shape, Entry e) {
        List<Pin> pins = new ArrayList<>();
        for (int i = 0; i < e.values().length; i++)
            if (e.values()[i] != null) pins.add(new Pin(shape.dimensions().get(i), e.values()[i]));
        return new Cell(pins);
    }

    private static boolean total(Shape shape, int column, String value) {
        return shape.totals()
                .getOrDefault(shape.dimensions().get(column), Set.of())
                .contains(value);
    }

    /** The same number written differently ({@code 1}, {@code 1.0}) is one number. */
    private static String number(String raw) {
        if (raw == null || raw.isBlank()) return "";
        try {
            return new BigDecimal(raw.strip()).stripTrailingZeros().toPlainString();
        } catch (NumberFormatException e) {
            return raw.strip();
        }
    }
}
