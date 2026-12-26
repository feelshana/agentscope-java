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

    /** One combination as the algorithms see it, built on demand from a {@link Base}. */
    private record Entry(String[] values, Set<String> distinct, String fingerprint) {}

    /**
     * spec170: a combination of every column but the factored one, with the values that column
     * takes there ({@code null}: its summary) and their fingerprints in the same order. Without a
     * factored column each base is one combination.
     */
    private record Base(String[] values, String[] xs, String[] prints) {}

    /** Version of the published JSON; version 1 had one cell per combination. */
    static final int FORMAT = 2;

    /** A column is stored apart only when that leaves at most a quarter of the combinations. */
    private static final int MIN_SHRINK = 4;

    /** ... and its values come in few distinct sets, as a province column crossing the rest. */
    private static final int MAX_VALUE_SETS = 64;

    private static final String[] WHOLE = {null};

    private final Shape shape;
    private final List<Base> bases;
    private final int factored;
    private final int size;
    private final Map<String, List<Base>> byValue = new LinkedHashMap<>();
    private final Map<String, List<Base>> byFactored = new LinkedHashMap<>();
    private final Map<String, Set<String>> constants;
    private final List<Conflict> conflicts;
    private final boolean[][] under;
    private final Map<String, Set<String>> summaries;
    private volatile Map<String, Set<String>> names;

    private NameCatalog(
            Shape shape,
            List<Base> bases,
            int factored,
            Map<String, Set<String>> constants,
            Map<String, Set<String>> summaries,
            List<Conflict> conflicts) {
        this.summaries = summaries;
        this.shape = shape;
        this.bases = bases;
        this.factored = factored;
        this.constants = constants;
        this.conflicts = List.copyOf(conflicts);
        int count = 0;
        for (Base b : bases) {
            Set<String> own = new LinkedHashSet<>();
            for (String v : b.values()) if (v != null) own.add(v);
            for (String v : own) byValue.computeIfAbsent(v, k -> new ArrayList<>()).add(b);
            for (String x : b.xs())
                if (x != null) byFactored.computeIfAbsent(x, k -> new ArrayList<>()).add(b);
            count += b.xs().length;
        }
        this.size = count;
        this.under = nesting(shape.dimensions().size());
    }

    /** Columns holding one value only: what the table covers. */
    public Map<String, Set<String>> constants() {
        return java.util.Collections.unmodifiableMap(constants);
    }

    /** The column stored apart, or null. */
    String factoredColumn() {
        return factored < 0 ? null : shape.dimensions().get(factored);
    }

    private Entry entry(Base b, int i) {
        String[] values = b.values();
        String x = b.xs()[i];
        if (factored >= 0 && x != null) {
            values = values.clone();
            values[factored] = x;
        }
        Set<String> distinct = new LinkedHashSet<>();
        for (String v : values) if (v != null) distinct.add(v);
        return new Entry(values, distinct, b.prints()[i]);
    }

    private void forEachEntry(java.util.function.Consumer<Entry> action) {
        for (Base b : bases) for (int i = 0; i < b.xs().length; i++) action.accept(entry(b, i));
    }

    /** Reads the rows once; their order does not matter. */
    public static NameCatalog of(Shape shape, Iterable<Row> rows) {
        return of(shape, rows, true);
    }

    /** {@code factor}: whether a column crossing the others may be stored apart (spec170). */
    static NameCatalog of(Shape shape, Iterable<Row> rows, boolean factor) {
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
        // Equal numbers only matter as "the same or not": each distinct set becomes a number.
        Map<String, String> prints = new java.util.HashMap<>();
        cells.forEach(
                (key, periods) -> {
                    String[] values = key.toArray(String[]::new);
                    for (int i = 0; i < n; i++)
                        if (constants.containsKey(shape.dimensions().get(i))) values[i] = null;
                    Set<String> distinct = new LinkedHashSet<>();
                    for (String v : values) if (v != null) distinct.add(v);
                    String print = periods.toString();
                    Entry e =
                            new Entry(
                                    values,
                                    distinct,
                                    prints.computeIfAbsent(
                                            print, k -> String.valueOf(prints.size())));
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
        int column = factor ? factorable(entries, n) : -1;
        return new NameCatalog(
                shape, bases(entries, column), column, constants, summaries, conflicts);
    }

    /**
     * The column best stored apart: one whose values combine with the other columns in few distinct
     * sets, leaving at most a quarter of the combinations. -1 when none does.
     */
    private static int factorable(List<Entry> entries, int n) {
        int best = -1;
        int fewest = entries.size() / MIN_SHRINK + 1;
        for (int i = 0; i < n; i++) {
            Map<List<String>, Set<String>> sets = new java.util.HashMap<>();
            for (Entry e : entries) {
                String[] rest = e.values().clone();
                rest[i] = null;
                sets.computeIfAbsent(Arrays.asList(rest), k -> new java.util.HashSet<>())
                        .add(e.values()[i]);
            }
            if (sets.size() >= fewest) continue;
            if (new java.util.HashSet<>(sets.values()).size() > MAX_VALUE_SETS) continue;
            best = i;
            fewest = sets.size();
        }
        return best;
    }

    /** The combinations grouped by every column but {@code column}, in the order first seen. */
    private static List<Base> bases(List<Entry> entries, int column) {
        List<Base> out = new ArrayList<>();
        if (column < 0) {
            for (Entry e : entries)
                out.add(new Base(e.values(), WHOLE, new String[] {e.fingerprint()}));
            return out;
        }
        Map<List<String>, TreeMap<String, String>> grouped = new LinkedHashMap<>();
        Map<List<String>, String> wholes = new java.util.HashMap<>();
        for (Entry e : entries) {
            String[] rest = e.values().clone();
            String x = rest[column];
            rest[column] = null;
            List<String> key = Arrays.asList(rest);
            TreeMap<String, String> xs = grouped.computeIfAbsent(key, k -> new TreeMap<>());
            if (x == null) wholes.put(key, e.fingerprint());
            else xs.put(x, e.fingerprint());
        }
        Map<List<String>, String[]> shared = new java.util.HashMap<>();
        grouped.forEach(
                (key, xs) -> {
                    List<String> values = new ArrayList<>();
                    List<String> prints = new ArrayList<>();
                    if (wholes.containsKey(key)) {
                        values.add(null);
                        prints.add(wholes.get(key));
                    }
                    xs.forEach(
                            (x, print) -> {
                                values.add(x);
                                prints.add(print);
                            });
                    String[] set = shared.computeIfAbsent(values, v -> v.toArray(String[]::new));
                    out.add(
                            new Base(
                                    key.toArray(String[]::new),
                                    set,
                                    prints.toArray(String[]::new)));
                });
        return out;
    }

    /** Whether the column holds summary rows, so a value in it can be part of a whole. */
    boolean hasTotal(String column) {
        return !summaries.getOrDefault(column, Set.of()).isEmpty();
    }

    /** Everything but the numbers, as published next to the Cube. */
    ObjectNode toJson(ObjectMapper json) {
        ObjectNode out = json.createObjectNode();
        out.put("version", FORMAT);
        out.set("dimensions", json.valueToTree(shape.dimensions()));
        out.set("measures", json.valueToTree(shape.measures()));
        out.set("constants", json.valueToTree(constants));
        out.set("summaries", json.valueToTree(summaries));
        if (factored >= 0) out.put("factored", shape.dimensions().get(factored));
        ArrayNode sets = out.putArray("valueSets");
        Map<String[], Integer> setIds = new java.util.IdentityHashMap<>();
        ArrayNode rows = out.putArray("cells");
        for (Base b : bases) {
            Integer id = setIds.get(b.xs());
            if (id == null) {
                id = setIds.size();
                setIds.put(b.xs(), id);
                ArrayNode set = sets.addArray();
                for (String x : b.xs()) set.add(x);
            }
            ArrayNode row = rows.addArray();
            row.add(id);
            ArrayNode prints = row.addArray();
            for (String p : b.prints()) prints.add(Integer.parseInt(p));
            for (String v : b.values()) row.add(v);
        }
        ArrayNode clashes = out.putArray("conflicts");
        for (Conflict c : conflicts) {
            ObjectNode clash = clashes.addObject();
            ArrayNode pins = clash.putArray("pins");
            for (Pin p : c.cell().pins()) pins.addArray().add(p.column()).add(p.value());
            clash.put("period", c.period()).put("measure", c.measure());
        }
        return out;
    }

    static NameCatalog fromJson(JsonNode in) {
        List<String> dimensions = strings(in.path("dimensions"));
        Map<String, Set<String>> summaries = sets(in.path("summaries"));
        Shape shape = new Shape(dimensions, summaries, strings(in.path("measures")));
        Map<String, String> pool = new java.util.HashMap<>();
        List<Base> bases = new ArrayList<>();
        List<Conflict> conflicts = new ArrayList<>();
        int factored = -1;
        if (in.path("version").asInt(1) >= 2) {
            if (in.hasNonNull("factored")) {
                factored = dimensions.indexOf(in.path("factored").asText());
                if (factored < 0) throw new IllegalArgumentException("名称目录的单独存储列不在维度中");
            }
            List<String[]> sets = new ArrayList<>();
            for (JsonNode set : in.path("valueSets")) {
                String[] xs = new String[set.size()];
                for (int i = 0; i < xs.length; i++)
                    xs[i] = set.get(i).isNull() ? null : intern(pool, set.get(i).asText());
                sets.add(xs);
            }
            for (JsonNode row : in.path("cells")) {
                if (row.size() != dimensions.size() + 2)
                    throw new IllegalArgumentException("名称目录的列数不一致");
                String[] xs = sets.get(row.get(0).asInt());
                JsonNode printed = row.get(1);
                if (printed.size() != xs.length)
                    throw new IllegalArgumentException("名称目录的取值集合与指纹数不一致");
                String[] prints = new String[xs.length];
                for (int i = 0; i < prints.length; i++)
                    prints[i] = intern(pool, printed.get(i).asText());
                bases.add(new Base(values(row, 2, dimensions.size(), pool), xs, prints));
            }
            for (JsonNode c : in.path("conflicts")) {
                List<Pin> pins = new ArrayList<>();
                for (JsonNode p : c.path("pins"))
                    pins.add(new Pin(p.get(0).asText(), p.get(1).asText()));
                conflicts.add(
                        new Conflict(
                                new Cell(pins),
                                c.path("period").asText(),
                                c.path("measure").asText(),
                                List.of()));
            }
        } else {
            for (JsonNode row : in.path("cells")) {
                if (row.size() != dimensions.size() + 1)
                    throw new IllegalArgumentException("名称目录的列数不一致");
                bases.add(
                        new Base(
                                values(row, 1, dimensions.size(), pool),
                                WHOLE,
                                new String[] {intern(pool, row.get(0).asText())}));
            }
            for (JsonNode c : in.path("conflicts")) {
                Base b = bases.get(c.path("cell").asInt());
                conflicts.add(
                        new Conflict(
                                cell(shape, new Entry(b.values(), Set.of(), b.prints()[0])),
                                c.path("period").asText(),
                                c.path("measure").asText(),
                                List.of()));
            }
        }
        return new NameCatalog(
                shape, bases, factored, sets(in.path("constants")), summaries, conflicts);
    }

    private static String[] values(JsonNode row, int from, int n, Map<String, String> pool) {
        String[] out = new String[n];
        for (int i = 0; i < n; i++)
            if (!row.get(from + i).isNull()) out[i] = intern(pool, row.get(from + i).asText());
        return out;
    }

    private static String intern(Map<String, String> pool, String value) {
        return pool.computeIfAbsent(value, v -> v);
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
        forEachEntry(
                e -> {
                    List<Pin> by = new ArrayList<>();
                    for (String c : columns) {
                        int i = shape.index(c);
                        if (i >= 0 && e.values()[i] != null) by.add(new Pin(c, e.values()[i]));
                    }
                    if (by.size() == columns.size()
                            && conditions.stream().allMatch(p -> constant(p) || matches(e, p)))
                        values.add(by);
                });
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

    /**
     * spec173: the columns whose values list one object's parts because the table has no summary
     * row for it (咪咕视频 包月 exists only as 存量 and 新增), or null when the cells mean
     * different things and a person has to choose. {@code grouped} are the columns the question
     * splits by; cells of one group may only differ in columns that hold summary rows elsewhere
     * and are no upper level of a named value (足球 under 赛事 and under 公网 are two things).
     */
    Set<String> parts(List<Cell> cells, List<String> grouped, Collection<Pin> pins) {
        Set<String> out = new LinkedHashSet<>();
        for (String c : shape.dimensions())
            if (grouped.stream().anyMatch(c::equalsIgnoreCase)
                    && cells.stream().map(x -> String.valueOf(x.value(c))).distinct().count() > 1)
                out.add(c);
        Map<List<String>, List<Cell>> groups = new LinkedHashMap<>();
        for (Cell cell : cells)
            groups.computeIfAbsent(
                            grouped.stream().map(g -> String.valueOf(cell.value(g))).toList(),
                            k -> new ArrayList<>())
                    .add(cell);
        for (List<Cell> group : groups.values())
            for (String c : shape.dimensions()) {
                if (group.stream().map(x -> String.valueOf(x.value(c))).distinct().count() < 2)
                    continue;
                if (!hasTotal(c) || group.stream().anyMatch(x -> x.value(c) == null)) return null;
                if (group.stream().anyMatch(x -> aboveNamed(x, c, pins))) return null;
                out.add(c);
            }
        return out;
    }

    /** Two columns always set together have no known order, so either one counts as the upper. */
    private boolean aboveNamed(Cell cell, String column, Collection<Pin> pins) {
        for (Pin held : cell.pins())
            if (isUpper(column, held.column())
                    && pins.stream()
                            .anyMatch(
                                    p ->
                                            p.value().equals(held.value())
                                                    && (p.column() == null
                                                            || p.column()
                                                                    .equalsIgnoreCase(
                                                                            held.column()))))
                return true;
        return false;
    }

    /** Whether filtering each column by the cells' values reads exactly these cells. */
    boolean exact(List<Cell> cells) {
        List<Set<String>> values = new ArrayList<>();
        for (String c : shape.dimensions()) {
            Set<String> own = new java.util.HashSet<>();
            cells.forEach(x -> own.add(x.value(c)));
            values.add(own);
        }
        int[] count = {0};
        forEachEntry(
                e -> {
                    for (int i = 0; i < values.size(); i++)
                        if (!values.get(i).contains(e.values()[i])) return;
                    count[0]++;
                });
        return count[0] == cells.size();
    }

    /** Whether {@code part} only adds conditions to {@code whole}. */
    static boolean within(Cell whole, Cell part) {
        return whole.pins().stream().allMatch(p -> p.value().equals(part.value(p.column())));
    }

    /** Whether {@code upper} is always set where {@code column} is: a level above it. */
    private boolean isUpper(String upper, String column) {
        int u = shape.index(upper);
        int c = shape.index(column);
        return u >= 0 && c >= 0 && u != c && under[c][u];
    }

    private boolean sameScope(Cell whole, Cell part, Set<String> free) {
        for (String c : shape.dimensions())
            if (!free.contains(c) && !java.util.Objects.equals(whole.value(c), part.value(c)))
                return false;
        return true;
    }

    /** The number of combinations, counting each value of a factored column. */
    public int size() {
        return size;
    }

    public List<Cell> cells() {
        List<Cell> out = new ArrayList<>(size);
        forEachEntry(e -> out.add(cell(shape, e)));
        return out;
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
        for (Base b : bases)
            for (int i = 0; i < b.xs().length; i++) {
                Entry e = entry(b, i);
                if (cell(shape, e).equals(c)) return e.fingerprint();
            }
        return null;
    }

    /** Every value a person can name, with the columns it appears in; computed once. */
    public Map<String, Set<String>> names() {
        Map<String, Set<String>> out = names;
        if (out != null) return out;
        Map<String, Set<String>> built = new LinkedHashMap<>();
        for (Base b : bases)
            for (int i = 0; i < b.values().length; i++)
                if (b.values()[i] != null && !b.values()[i].isEmpty())
                    built.computeIfAbsent(b.values()[i], k -> new LinkedHashSet<>())
                            .add(shape.dimensions().get(i));
        if (factored >= 0)
            for (String x : byFactored.keySet())
                if (!x.isEmpty())
                    built.computeIfAbsent(x, k -> new LinkedHashSet<>())
                            .add(shape.dimensions().get(factored));
        constants.forEach(
                (column, values) -> {
                    for (String v : values)
                        if (!v.isEmpty() && !total(shape, shape.index(column), v))
                            built.computeIfAbsent(v, k -> new LinkedHashSet<>()).add(column);
                });
        Map<String, Set<String>> frozen = new LinkedHashMap<>();
        built.forEach((k, v) -> frozen.put(k, java.util.Collections.unmodifiableSet(v)));
        out = java.util.Collections.unmodifiableMap(frozen);
        names = out;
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
        Set<String> all = new LinkedHashSet<>(byValue.keySet());
        all.addAll(byFactored.keySet());
        for (String name : all) {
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

    /**
     * The combinations that may carry every pin. A base holding the factored column's summary
     * stands for its other values unless a pin names them: those only add a condition to it.
     */
    private List<Entry> candidates(List<Pin> pins) {
        Collection<Base> best = bases;
        Set<String> pinned = new java.util.HashSet<>();
        for (Pin p : pins) {
            boolean apart =
                    factored >= 0
                            && (p.column() == null
                                    ? byFactored.containsKey(p.value())
                                    : p.column()
                                            .equalsIgnoreCase(shape.dimensions().get(factored)));
            if (apart) pinned.add(p.value());
            List<Base> own = byValue.getOrDefault(p.value(), List.of());
            List<Base> of;
            if (p.column() != null)
                of = apart ? byFactored.getOrDefault(p.value(), List.of()) : own;
            else if (!apart) of = own;
            else of = own.isEmpty() ? byFactored.get(p.value()) : null;
            if (of != null && of.size() < best.size()) best = of;
        }
        List<Entry> out = new ArrayList<>();
        for (Base b : best) {
            boolean whole = b.xs()[0] == null;
            for (int i = 0; i < b.xs().length; i++) {
                String x = b.xs()[i];
                if (!whole || x == null || pinned.contains(x)) out.add(entry(b, i));
            }
        }
        return out;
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
                    && (p.column() != null
                            || !byValue.containsKey(p.value())
                                    && !byFactored.containsKey(p.value()))) return true;
        return false;
    }

    private Set<String> columnsOf(String value) {
        Set<String> out = new LinkedHashSet<>();
        for (Base b : byValue.getOrDefault(value, List.of()))
            for (int i = 0; i < b.values().length; i++)
                if (value.equals(b.values()[i])) out.add(shape.dimensions().get(i));
        if (byFactored.containsKey(value)) out.add(shape.dimensions().get(factored));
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
    private boolean[][] nesting(int n) {
        boolean[] used = new boolean[n];
        boolean[][] broken = new boolean[n][n];
        forEachEntry(
                e -> {
                    for (int lower = 0; lower < n; lower++) {
                        if (e.values()[lower] == null) continue;
                        used[lower] = true;
                        for (int upper = 0; upper < n; upper++)
                            if (upper != lower && e.values()[upper] == null)
                                broken[lower][upper] = true;
                    }
                });
        boolean[][] out = new boolean[n][n];
        for (int lower = 0; lower < n; lower++)
            for (int upper = 0; upper < n; upper++)
                out[lower][upper] = lower != upper && used[lower] && !broken[lower][upper];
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
