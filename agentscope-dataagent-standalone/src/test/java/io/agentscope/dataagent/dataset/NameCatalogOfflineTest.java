package io.agentscope.dataagent.dataset;

import static org.assertj.core.api.Assertions.assertThat;

import io.agentscope.dataagent.dataset.NameCatalog.Cell;
import io.agentscope.dataagent.dataset.NameCatalog.Kind;
import io.agentscope.dataagent.dataset.NameCatalog.Location;
import io.agentscope.dataagent.dataset.NameCatalog.Pin;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * spec165 P0, opt-in and read-only: checks the catalog on the tables of a published caliber
 * project. {@code DATAAGENT_CATALOG_PROJECT} is the published directory, {@code _URL}/{@code
 * _USER}/{@code _PASSWORD} the local MySQL holding its tables, {@code _TOTALS} the summary values,
 * and {@code _QUESTIONS} an optional file of tab-separated lines: {@code word table text
 * column=value;...}, {@code default table column value} and {@code ask table question
 * expected-value-SQL}, where the SQL is NONE, SEVERAL or UNKNOWN when no number is right.
 */
@EnabledIfEnvironmentVariable(named = "DATAAGENT_CATALOG_PROJECT", matches = ".+")
@EnabledIfEnvironmentVariable(
        named = "DATAAGENT_CATALOG_URL",
        matches = "jdbc:mysql://(127\\.0\\.0\\.1|localhost):.*")
@Tag("external")
class NameCatalogOfflineTest {

    private record Loaded(
            CaliberList list, NameCatalog catalog, NameCatalog latest, long millis, int rows) {}

    private final Map<String, Loaded> tables = new TreeMap<>();
    private final Set<String> totals =
            Set.of(System.getenv().getOrDefault("DATAAGENT_CATALOG_TOTALS", "全部").split(","));

    @Test
    void everyCombinationCaliberAndQuestionLeadsToItsOwnRow() throws Exception {
        Path project = Path.of(System.getenv("DATAAGENT_CATALOG_PROJECT"));
        List<String> wrong = new ArrayList<>();
        try (Connection c =
                DriverManager.getConnection(
                        System.getenv("DATAAGENT_CATALOG_URL"),
                        System.getenv("DATAAGENT_CATALOG_USER"),
                        System.getenv("DATAAGENT_CATALOG_PASSWORD"))) {
            c.setReadOnly(true);
            List<Path> lists;
            try (var s = Files.list(project.resolve(CaliberList.DIRECTORY))) {
                lists = s.filter(p -> p.toString().endsWith(".yml")).sorted().toList();
            }
            for (Path p : lists) {
                CaliberList list =
                        CaliberList.parse(p.getFileName().toString(), Files.readString(p)).list();
                assertThat(list).as(p.toString()).isNotNull();
                DimensionDictionary dict =
                        DimensionDictionary.read(project, "calibers/" + p.getFileName());
                tables.put(list.model(), load(c, list, dict));
            }
            for (Map.Entry<String, Loaded> t : tables.entrySet()) {
                cells(t.getKey(), t.getValue(), wrong);
                latestOnly(t.getKey(), t.getValue(), wrong);
                calibers(t.getKey(), t.getValue());
            }
            String questions = System.getenv("DATAAGENT_CATALOG_QUESTIONS");
            if (questions != null) ask(c, Files.readAllLines(Path.of(questions)), wrong);
        }
        assertThat(wrong).isEmpty();
    }

    private Loaded load(Connection c, CaliberList list, DimensionDictionary dict)
            throws SQLException {
        Set<String> dims = new LinkedHashSet<>();
        list.calibers().forEach(x -> dims.addAll(x.conditionColumns()));
        list.scenario().scope().forEach(s -> dims.add(s.column()));
        dims.addAll(list.scenario().fixedScope().keySet());
        dict.columns()
                .forEach(
                        (name, col) -> {
                            if (DimensionDictionary.ROLE_CONDITION.equals(col.role()))
                                dims.add(name);
                        });
        List<String> measures =
                list.scenario().measures().stream()
                        .map(CaliberList.Measure::column)
                        .distinct()
                        .toList();
        dims.removeAll(measures);
        dims.remove(list.scenario().time().column());
        List<String> names = List.copyOf(dims);
        Map<String, Set<String>> total = new LinkedHashMap<>();
        for (String d : names) total.put(d, totals);
        List<NameCatalog.Row> rows = new ArrayList<>();
        long start = System.nanoTime();
        List<String> columns = new ArrayList<>(List.of(list.scenario().time().column()));
        columns.addAll(names);
        columns.addAll(measures);
        try (var st = c.createStatement();
                var rs =
                        st.executeQuery(
                                "SELECT `"
                                        + String.join("`, `", columns)
                                        + "` FROM `"
                                        + list.model()
                                        + "`")) {
            while (rs.next()) {
                List<String> v = new ArrayList<>();
                for (int i = 1; i <= columns.size(); i++) v.add(rs.getString(i));
                rows.add(
                        new NameCatalog.Row(
                                v.get(0),
                                v.subList(1, 1 + names.size()),
                                v.subList(1 + names.size(), v.size())));
            }
        }
        NameCatalog catalog = NameCatalog.of(new NameCatalog.Shape(names, total, measures), rows);
        long millis = (System.nanoTime() - start) / 1_000_000;
        String last =
                rows.stream().map(NameCatalog.Row::period).max(String::compareTo).orElseThrow();
        NameCatalog latest =
                NameCatalog.of(
                        new NameCatalog.Shape(names, total, measures),
                        rows.stream().filter(x -> last.equals(x.period())).toList());
        return new Loaded(list, catalog, latest, millis, rows.size());
    }

    /** Naming everything a row sets leads to it, to candidates holding it, or to its upper name. */
    private static void cells(String table, Loaded t, List<String> wrong) {
        int one = 0;
        int several = 0;
        int upper = 0;
        int repeated = 0;
        long start = System.nanoTime();
        for (Cell cell : t.catalog().cells()) {
            Set<String> said = new LinkedHashSet<>();
            cell.pins().forEach(p -> said.add(p.value()));
            Location l =
                    t.catalog().locate(said.stream().map(v -> new Pin(null, v)).toList(), Map.of());
            if (l.cells().contains(cell)) {
                if (l.kind() == Kind.ONE) one++;
                else several++;
            } else if (!l.cells().isEmpty()
                    && l.cells().stream()
                            .allMatch(
                                    x ->
                                            x.pins().size() <= cell.pins().size()
                                                    && said.equals(values(x)))) {
                if (l.cells().stream().anyMatch(x -> t.catalog().sameNumbers(x, cell))) repeated++;
                else upper++;
            } else wrong.add(table + " " + cell + " -> " + l);
        }
        System.out.printf(
                "CATALOG %s rows=%d cells=%d one=%d several=%d repeated=%d upper=%d conflicts=%d"
                        + " read=%dms locate=%dms names=%s%n",
                table,
                t.rows(),
                t.catalog().size(),
                one,
                several,
                repeated,
                upper,
                t.catalog().conflicts().size(),
                t.millis(),
                (System.nanoTime() - start) / 1_000_000,
                t.catalog().ambiguities(Map.of()).stream()
                        .map(NameCatalog.Ambiguity::name)
                        .toList());
        t.catalog().conflicts().stream()
                .limit(3)
                .forEach(x -> System.out.println("  CONFLICT " + x));
    }

    /** A catalog of the latest period alone may miss a name, but never leads to another row. */
    private static void latestOnly(String table, Loaded t, List<String> wrong) {
        int same = 0;
        List<String> less = new ArrayList<>();
        Set<String> names = t.latest().names().keySet();
        for (String name : names) {
            List<Pin> pin = List.of(new Pin(null, name));
            Location day = t.latest().locate(pin, Map.of());
            Location all = t.catalog().locate(pin, Map.of());
            if (day.equals(all)) same++;
            else if (all.cells().containsAll(day.cells())) {
                less.add(name);
                if (day.kind() == Kind.ONE) {
                    System.out.println("  LOOKS SINGLE " + table + " " + name);
                    all.cells().forEach(x -> System.out.println("    " + x));
                }
            } else wrong.add(table + " latest period only: " + name + " " + day + " / " + all);
        }
        Set<String> missing = new LinkedHashSet<>(t.catalog().names().keySet());
        missing.removeAll(names);
        System.out.printf(
                "LATEST %s names=%d same=%d fewer=%s missing=%s%n",
                table, names.size(), same, less, missing);
    }

    private static Set<String> values(Cell c) {
        Set<String> out = new LinkedHashSet<>();
        c.pins().forEach(p -> out.add(p.value()));
        return out;
    }

    /** Each caliber's conditions lead to one of the rows it reads today. */
    private void calibers(String table, Loaded t) {
        if (t.list().wholeTable()) return;
        int same = 0;
        for (CaliberList.Caliber c : t.list().calibers()) {
            List<Pin> pins = new ArrayList<>();
            c.where()
                    .forEach(
                            (col, v) -> {
                                if (v.size() == 1
                                        && !totals.contains(v.get(0))
                                        && !CaliberList.DEFAULT_UNRESTRICTED.equals(v.get(0)))
                                    pins.add(new Pin(col, v.get(0)));
                            });
            Location l = t.catalog().locate(pins, Map.of());
            if (l.kind() == Kind.ONE && c.whereByPeriod().isEmpty() && !c.combined()) same++;
            else System.out.println("  CALIBER " + table + " " + c.name() + " " + l);
        }
        System.out.printf("CALIBERS %s total=%d one=%d%n", table, t.list().calibers().size(), same);
    }

    private void ask(Connection c, List<String> lines, List<String> wrong) throws SQLException {
        Map<String, Map<String, List<Pin>>> confirmed = new LinkedHashMap<>();
        Map<String, Map<String, String>> defaults = new LinkedHashMap<>();
        for (String line : lines) {
            String[] p = line.split("\t", -1);
            if ("word".equals(p[0])) {
                List<Pin> pins = new ArrayList<>();
                for (String s : p[3].split(";"))
                    if (!s.isBlank()) pins.add(new Pin(s.split("=", 2)[0], s.split("=", 2)[1]));
                confirmed.computeIfAbsent(p[1], k -> new LinkedHashMap<>()).put(p[2], pins);
            } else if ("default".equals(p[0]))
                defaults.computeIfAbsent(p[1], k -> new LinkedHashMap<>()).put(p[2], p[3]);
        }
        Map<String, Integer> count = new TreeMap<>();
        for (String line : lines) {
            String[] p = line.split("\t", -1);
            if (!"ask".equals(p[0])) continue;
            NameCatalog catalog = tables.get(p[1]).catalog();
            QuestionWords.Reading r =
                    new QuestionWords(
                                    catalog.names().keySet(),
                                    confirmed.getOrDefault(p[1], Map.of()))
                            .read(p[2]);
            String got;
            Location l = null;
            if (!r.complete()) got = "UNKNOWN";
            else {
                l = catalog.locate(r.conditions(), defaults.getOrDefault(p[1], Map.of()));
                got =
                        l.kind() == Kind.ONE
                                ? value(c, tables.get(p[1]), l.cells().get(0))
                                : l.kind().name();
            }
            String expected = p[3].startsWith("SELECT") ? single(c, p[3]) : p[3];
            boolean ok = got.equals(expected);
            boolean number = !Set.of("UNKNOWN", "NONE", "SEVERAL").contains(got);
            count.merge(ok ? "ok" : number ? "WRONG NUMBER" : "no answer", 1, Integer::sum);
            System.out.printf(
                    "ASK %s %s -> %s%s %s%n",
                    ok ? "ok" : "DIFF",
                    p[2],
                    got,
                    ok ? "" : " expected " + expected,
                    l == null ? r.unexplained() : l.cells());
            if (!ok && number) wrong.add(p[2] + " -> " + got + " expected " + expected);
        }
        System.out.println("ASKED " + count);
    }

    /** The default measure of a cell on its table's latest period, with every column written. */
    private String value(Connection c, Loaded t, Cell cell) throws SQLException {
        Set<String> dims = new LinkedHashSet<>();
        t.list().calibers().forEach(x -> dims.addAll(x.conditionColumns()));
        t.list().scenario().scope().forEach(s -> dims.add(s.column()));
        StringBuilder where = new StringBuilder();
        for (String d : dims) {
            String v = cell.value(d);
            if (v != null) where.append(" AND `" + d + "` = '" + v.replace("'", "''") + "'");
            else if (hasTotal(c, t.list().model(), d))
                where.append(" AND `" + d + "` IN ('" + String.join("','", totals) + "')");
        }
        CaliberList.Measure m = t.list().scenario().defaultMeasure();
        String time = t.list().scenario().time().column();
        return single(
                c,
                "SELECT `"
                        + (m == null ? t.list().scenario().measures().get(0) : m).column()
                        + "` FROM `"
                        + t.list().model()
                        + "` WHERE `"
                        + time
                        + "` = (SELECT MAX(`"
                        + time
                        + "`) FROM `"
                        + t.list().model()
                        + "`)"
                        + where);
    }

    private boolean hasTotal(Connection c, String table, String column) throws SQLException {
        return !"0"
                .equals(
                        single(
                                c,
                                "SELECT COUNT(*) FROM `"
                                        + table
                                        + "` WHERE `"
                                        + column
                                        + "` IN ('"
                                        + String.join("','", totals)
                                        + "')"));
    }

    private static String single(Connection c, String sql) throws SQLException {
        Set<String> out = new TreeSet<>();
        try (var st = c.createStatement();
                var rs = st.executeQuery(sql)) {
            while (rs.next()) {
                String v = rs.getString(1);
                out.add(
                        v == null
                                ? "null"
                                : new BigDecimal(v).stripTrailingZeros().toPlainString());
            }
        }
        return out.size() == 1 ? out.iterator().next() : "rows " + out;
    }
}
