package io.agentscope.dataagent.dataset;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * spec181: places the hand-written rules where they are needed. A section naming tables says two
 * things: which table to choose, needed before a table is opened, and how to read those tables,
 * needed only then. The first stays in the system prompt, the second comes with
 * {@code open_table}. A section naming no table applies to everything and stays whole. This
 * decides only where a line is shown; no line is dropped or changed.
 */
final class TableRules {
    private final String shared;
    private final Map<String, String> byTable;

    private TableRules(String shared, Map<String, String> byTable) {
        this.shared = shared;
        this.byTable = byTable;
    }

    /** What the system prompt keeps. */
    String shared() {
        return shared;
    }

    /** The lines shown with a table, by any of its names; empty when it has none. */
    String of(String table) {
        return byTable.getOrDefault(table.toLowerCase(Locale.ROOT), "");
    }

    static TableRules read(Path published, String rules) {
        // Every name of a table leads to the same key.
        Map<String, Set<String>> tables = new LinkedHashMap<>();
        for (CaliberList l : CaliberCompiler.compiledLists(published))
            names(tables, l.cubeName(), l.model(), l.viewName());
        for (DetailDeclaration d : DetailDeclaration.compiled(published).values())
            names(tables, d.entry(), d.model());
        return split(tables, rules);
    }

    private static void names(Map<String, Set<String>> tables, String... names) {
        Set<String> all = new LinkedHashSet<>();
        for (String n : names) all.add(n.toLowerCase(Locale.ROOT));
        all.forEach(n -> tables.put(n, all));
    }

    static TableRules split(Map<String, Set<String>> tables, String rules) {
        StringBuilder shared = new StringBuilder();
        Map<String, String> byTable = new LinkedHashMap<>();
        List<String> section = new ArrayList<>();
        for (String line : (rules + "\n#").split("\n", -1)) {
            if (line.startsWith("#") && !section.isEmpty()) {
                place(tables, section, shared, byTable);
                section.clear();
            }
            section.add(line);
        }
        return new TableRules(shared.toString().strip(), byTable);
    }

    private static void place(
            Map<String, Set<String>> tables,
            List<String> section,
            StringBuilder shared,
            Map<String, String> byTable) {
        Set<String> named = new LinkedHashSet<>();
        section.forEach(l -> named.addAll(named(tables, l)));
        List<String> kept = new ArrayList<>();
        StringBuilder moved = new StringBuilder();
        boolean bullet = false;
        boolean movedBullet = false;
        for (String line : section) {
            // A bullet's following lines go where the bullet went.
            if (line.startsWith("- ")) {
                bullet = true;
                movedBullet = !named.isEmpty() && !choosing(tables, line);
            } else if (line.isBlank() || line.startsWith("#")) bullet = false;
            if (bullet && movedBullet) moved.append(line).append('\n');
            else kept.add(line);
        }
        shared.append(String.join("\n", kept)).append('\n');
        if (moved.isEmpty()) return;
        for (String table : named)
            byTable.merge(table, moved.toString(), (a, b) -> a.contains(b) ? a : a + b);
    }

    /** Whether a line helps to choose a table or says what no table holds. */
    private static boolean choosing(Map<String, Set<String>> tables, String line) {
        return !named(tables, line).isEmpty() || line.contains("查") || line.contains("平台没有");
    }

    private static Set<String> named(Map<String, Set<String>> tables, String line) {
        Set<String> out = new LinkedHashSet<>();
        // Whole identifiers only: x_m is not named by x_m_metrics.
        for (String word : line.toLowerCase(Locale.ROOT).split("[^a-z0-9_]+"))
            if (tables.containsKey(word)) out.addAll(tables.get(word));
        return out;
    }
}
