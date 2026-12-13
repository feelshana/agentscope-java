package io.agentscope.dataagent.dataset;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import com.fasterxml.jackson.dataformat.yaml.YAMLGenerator;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * spec163 A3: the value dictionary of one caliber list, at {@code dimensions/<name>.yml} next to
 * {@code calibers/<name>.yml}. Per source column it keeps what people say about the column (its
 * wordings, upper column, whether its values are profiled) and about each value (aliases, a
 * description, the upper value, whether the query assistant sees it, and whether it is kept
 * although recent data lacks it). Values come from documents and the page; the platform's profile
 * only checks and completes them. Written by the caliber drafting turn and the page, published
 * with the project.
 */
public record DimensionDictionary(Map<String, Column> columns, List<Chain> chains) {

    /**
     * spec164: one hierarchy (upper column first) and its value combinations on the day it was
     * sampled. Written by the platform when a person sets upper columns on the page.
     */
    public record Chain(List<String> columns, String day, List<List<String>> rows) {
        public Chain {
            columns = columns == null ? List.of() : List.copyOf(columns);
            rows = rows == null ? List.of() : rows.stream().map(r -> List.copyOf(r)).toList();
        }

        /** Index of a column in this chain, or -1. */
        public int level(String column) {
            for (int i = 0; i < columns.size(); i++)
                if (columns.get(i).equalsIgnoreCase(column)) return i;
            return -1;
        }
    }

    public DimensionDictionary(Map<String, Column> columns) {
        this(columns, List.of());
    }

    public static final String DIRECTORY = "dimensions";

    /** Whether a column's values are profiled: decided by the platform, or set by a person. */
    public enum Probe {
        AUTO,
        ON,
        OFF
    }

    /** What people wrote about one value. */
    public record Value(
            List<String> aliases, String description, String parent, boolean hidden, boolean keep) {
        public Value {
            aliases = aliases == null ? List.of() : List.copyOf(new LinkedHashSet<>(aliases));
            description = blankToNull(description);
            parent = blankToNull(parent);
        }
    }

    /** spec163 A4: a column the caliber form offers as a condition, or one a person left out. */
    public static final String ROLE_CONDITION = "condition";

    public static final String ROLE_OFF = "off";

    /**
     * What people wrote about one column and its values. {@code role} is {@link #ROLE_CONDITION},
     * {@link #ROLE_OFF} or null; a scope dimension is declared in the caliber list itself.
     */
    public record Column(
            List<String> words,
            String parent,
            Probe probe,
            Map<String, Value> values,
            String role,
            String label,
            // spec164: the values the platform sampled (null: not sampled) and their day.
            List<String> sampled,
            String sampledOn) {
        public Column {
            sampled = sampled == null ? null : List.copyOf(new LinkedHashSet<>(sampled));
            sampledOn = blankToNull(sampledOn);
            words = words == null ? List.of() : List.copyOf(new LinkedHashSet<>(words));
            parent = blankToNull(parent);
            probe = probe == null ? Probe.AUTO : probe;
            values =
                    values == null
                            ? Map.of()
                            : Collections.unmodifiableMap(new LinkedHashMap<>(values));
            role = blankToNull(role);
            label = blankToNull(label);
        }

        public Column(List<String> words, String parent, Probe probe, Map<String, Value> values) {
            this(words, parent, probe, values, null, null);
        }

        public Column(
                List<String> words,
                String parent,
                Probe probe,
                Map<String, Value> values,
                String role,
                String label) {
            this(words, parent, probe, values, role, label, null, null);
        }

        /** The same settings with these sampled values. */
        public Column withSampled(List<String> values, String day) {
            return new Column(words, parent, probe, this.values, role, label, values, day);
        }
    }

    /** A parsed file, or why it cannot be used. */
    public record Parsed(DimensionDictionary dictionary, List<String> errors) {}

    private static final ObjectMapper YAML =
            new ObjectMapper(
                    new YAMLFactory()
                            .disable(YAMLGenerator.Feature.WRITE_DOC_START_MARKER)
                            .enable(YAMLGenerator.Feature.MINIMIZE_QUOTES));
    private static final Set<String> COLUMN_KEYS =
            Set.of("words", "parent", "probe", "values", "role", "label", "sampled", "sampled_on");
    private static final Set<String> VALUE_KEYS =
            Set.of("aliases", "description", "parent", "hidden", "keep");
    private static final String COLUMN_PATTERN = "[A-Za-z0-9_]{1,128}";

    public static final DimensionDictionary EMPTY = new DimensionDictionary(Map.of());

    public DimensionDictionary {
        columns =
                columns == null
                        ? Map.of()
                        : Collections.unmodifiableMap(new LinkedHashMap<>(columns));
        chains = chains == null ? List.of() : List.copyOf(chains);
    }

    /** The same settings with these hierarchy combinations. */
    public DimensionDictionary withChains(List<Chain> next) {
        return new DimensionDictionary(columns, next);
    }

    /** The hierarchy a column belongs to, or null. */
    public Chain chainOf(String column) {
        for (Chain c : chains) if (c.level(column) >= 0) return c;
        return null;
    }

    /** The dictionary path of a caliber list, e.g. calibers/vip.yml → dimensions/vip.yml. */
    public static String pathFor(String listPath) {
        if (listPath == null || !listPath.matches("calibers/[a-z0-9_-]{1,64}\\.yml")) return null;
        return DIRECTORY + listPath.substring(CaliberList.DIRECTORY.length());
    }

    /** Reads the dictionary next to a list under {@code root}; empty when absent or unusable. */
    public static DimensionDictionary read(Path root, String listPath) {
        String path = pathFor(listPath);
        if (root == null || path == null) return EMPTY;
        Path file = root.resolve(path);
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return EMPTY;
        try {
            Parsed p = parse(Files.readString(file, StandardCharsets.UTF_8));
            return p.dictionary() == null || !p.errors().isEmpty() ? EMPTY : p.dictionary();
        } catch (IOException e) {
            return EMPTY;
        }
    }

    public static Parsed parse(String yaml) {
        List<String> errors = new ArrayList<>();
        Object root;
        try {
            root = YAML.readValue(yaml == null ? "" : yaml, Object.class);
        } catch (IOException e) {
            return new Parsed(null, List.of("维度设置不是有效的 YAML：" + e.getMessage()));
        }
        if (root == null) return new Parsed(EMPTY, errors);
        Map<String, Object> top = CaliberList.map(root);
        if (top == null)
            return new Parsed(null, List.of("维度设置写成 columns: {列名: {values: {取值: {}}}}"));
        for (String k : top.keySet())
            if (!"columns".equals(k) && !"chains".equals(k))
                errors.add("维度设置只写 columns 和 chains，不认识：" + k);
        List<Chain> chains = new ArrayList<>();
        if (top.get("chains") instanceof List<?> rawChains)
            for (Object raw : rawChains) {
                Map<String, Object> m = CaliberList.map(raw);
                if (m == null) {
                    errors.add("chains 写成 [{columns: [上级列, 下级列], day: 采样日, rows: [[取值, 取值]]}]");
                    continue;
                }
                List<String> cols = CaliberList.texts(m.get("columns"));
                List<List<String>> rows = new ArrayList<>();
                if (m.get("rows") instanceof List<?> rawRows)
                    for (Object r : rawRows)
                        if (r instanceof List<?> cells && cells.size() == cols.size())
                            rows.add(cells.stream().map(String::valueOf).toList());
                if (cols.size() < 2 || cols.stream().anyMatch(c -> !c.matches(COLUMN_PATTERN)))
                    errors.add("chains 的 columns 至少两列且列名合法：" + cols);
                else chains.add(new Chain(cols, CaliberList.text(m.get("day")), rows));
            }
        else if (top.get("chains") != null)
            errors.add("chains 写成 [{columns: [上级列, 下级列], day: 采样日, rows: [[取值, 取值]]}]");
        Map<String, Column> columns = new LinkedHashMap<>();
        Object rawColumns = top.get("columns");
        Map<String, Object> cols = CaliberList.map(rawColumns);
        if (rawColumns != null && cols == null)
            errors.add(
                    "columns 写成 {列名: {words: [说法], parent: 上级列, values: {取值: {aliases: [别名]}}}}");
        if (cols != null) cols.forEach((name, raw) -> column(name, raw, columns, errors));
        DimensionDictionary dict = new DimensionDictionary(columns, chains);
        errors.addAll(dict.conflicts());
        return new Parsed(dict, errors);
    }

    private static void column(
            String name, Object raw, Map<String, Column> out, List<String> errors) {
        if (!name.matches(COLUMN_PATTERN)) {
            errors.add("列名不合法：" + name);
            return;
        }
        Map<String, Object> m = CaliberList.map(raw);
        if (raw != null && m == null) {
            errors.add("列 " + name + " 写成 {words: [说法], parent: 上级列, values: {取值: {}}}");
            return;
        }
        if (m == null) m = Map.of();
        for (String k : m.keySet())
            if (!COLUMN_KEYS.contains(k)) errors.add("列 " + name + " 不认识：" + k);
        String parent = CaliberList.text(m.get("parent"));
        if (parent != null && (!parent.matches(COLUMN_PATTERN) || parent.equalsIgnoreCase(name)))
            errors.add("列 " + name + " 的上级列不合法：" + parent);
        Probe probe = Probe.AUTO;
        // YAML 1.1 reads a bare on/off as a boolean.
        Object rawProbe = m.get("probe");
        String p = rawProbe instanceof Boolean b ? (b ? "on" : "off") : CaliberList.text(rawProbe);
        if (p != null) {
            try {
                probe = Probe.valueOf(p.toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                errors.add("列 " + name + " 的 probe 只能写 auto、on 或 off");
            }
        }
        Map<String, Value> values = new LinkedHashMap<>();
        Object rawValues = m.get("values");
        Map<String, Object> vs = CaliberList.map(rawValues);
        if (rawValues != null && vs == null)
            errors.add("列 " + name + " 的 values 写成 {取值: {aliases: [别名], parent: 上级取值}}");
        if (vs != null)
            vs.forEach(
                    (value, rv) -> {
                        Map<String, Object> e = CaliberList.map(rv);
                        if (rv != null && e == null) {
                            errors.add("列 " + name + " 的取值「" + value + "」写成 {aliases: [别名]}");
                            return;
                        }
                        if (e == null) e = Map.of();
                        for (String k : e.keySet())
                            if (!VALUE_KEYS.contains(k))
                                errors.add("列 " + name + " 的取值「" + value + "」不认识：" + k);
                        values.put(
                                value,
                                new Value(
                                        CaliberList.texts(e.get("aliases")),
                                        CaliberList.text(e.get("description")),
                                        CaliberList.text(e.get("parent")),
                                        flag(e.get("hidden")),
                                        flag(e.get("keep"))));
                    });
        String role = CaliberList.text(m.get("role"));
        if (role != null && !role.equals(ROLE_CONDITION) && !role.equals(ROLE_OFF))
            errors.add("列 " + name + " 的 role 只能写 condition 或 off（统计范围写在口径清单的 scope 中）");
        out.put(
                name,
                new Column(
                        CaliberList.texts(m.get("words")),
                        parent,
                        probe,
                        values,
                        role,
                        CaliberList.text(m.get("label")),
                        m.get("sampled") instanceof List<?>
                                ? CaliberList.texts(m.get("sampled"))
                                : null,
                        CaliberList.text(m.get("sampled_on"))));
    }

    /** spec164: the same dictionary with one column's sampled values (other settings kept). */
    public DimensionDictionary withSampled(String column, List<String> values, String day) {
        Map<String, Column> next = new LinkedHashMap<>();
        boolean found = false;
        for (Map.Entry<String, Column> e : columns.entrySet())
            if (e.getKey().equalsIgnoreCase(column)) {
                next.put(e.getKey(), e.getValue().withSampled(values, day));
                found = true;
            } else next.put(e.getKey(), e.getValue());
        if (!found)
            next.put(
                    column,
                    new Column(List.of(), null, Probe.AUTO, Map.of(), null, null, values, day));
        return new DimensionDictionary(next, chains);
    }

    /** spec164: the sampled values of a column, or null when it was not sampled. */
    public List<String> sampled(String column) {
        Column c = column(column);
        return c == null ? null : c.sampled();
    }

    /**
     * Within one table an alias or wording names one thing: an alias is not another value of its
     * column nor registered twice, and a wording names one column.
     */
    List<String> conflicts() {
        List<String> errors = new ArrayList<>();
        Map<String, String> aliasOwner = new LinkedHashMap<>();
        Map<String, String> wordOwner = new LinkedHashMap<>();
        columns.forEach(
                (column, c) -> {
                    for (String w : c.words()) {
                        String prev = wordOwner.putIfAbsent(normalize(w), column);
                        if (prev != null && !prev.equals(column))
                            errors.add("说法「" + w + "」同时指列 " + prev + " 和 " + column);
                    }
                    c.values()
                            .forEach(
                                    (value, v) -> {
                                        for (String a : v.aliases()) {
                                            if (c.values().containsKey(a) && !a.equals(value))
                                                errors.add("别名「" + a + "」是列 " + column + " 的另一个取值");
                                            String at = column + " 的「" + value + "」";
                                            String prev = aliasOwner.putIfAbsent(normalize(a), at);
                                            if (prev != null && !prev.equals(at))
                                                errors.add(
                                                        "别名「" + a + "」同时登记在 " + prev + " 和 " + at);
                                        }
                                    });
                });
        return errors;
    }

    public String toYaml() {
        Map<String, Object> cols = new LinkedHashMap<>();
        columns.forEach(
                (column, c) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    if (c.role() != null) m.put("role", c.role());
                    if (c.label() != null) m.put("label", c.label());
                    if (!c.words().isEmpty()) m.put("words", c.words());
                    if (c.parent() != null) m.put("parent", c.parent());
                    if (c.probe() != Probe.AUTO)
                        m.put("probe", c.probe().name().toLowerCase(Locale.ROOT));
                    Map<String, Object> vs = new LinkedHashMap<>();
                    c.values()
                            .forEach(
                                    (value, v) -> {
                                        Map<String, Object> e = new LinkedHashMap<>();
                                        if (!v.aliases().isEmpty()) e.put("aliases", v.aliases());
                                        if (v.description() != null)
                                            e.put("description", v.description());
                                        if (v.parent() != null) e.put("parent", v.parent());
                                        if (v.hidden()) e.put("hidden", true);
                                        if (v.keep()) e.put("keep", true);
                                        vs.put(value, e);
                                    });
                    if (!vs.isEmpty()) m.put("values", vs);
                    if (c.sampled() != null) {
                        m.put("sampled", c.sampled());
                        if (c.sampledOn() != null) m.put("sampled_on", c.sampledOn());
                    }
                    cols.put(column, m);
                });
        try {
            Map<String, Object> top = new LinkedHashMap<>();
            top.put("columns", cols);
            if (!chains.isEmpty()) {
                List<Map<String, Object>> cs = new ArrayList<>();
                for (Chain c : chains) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("columns", c.columns());
                    if (c.day() != null) m.put("day", c.day());
                    m.put("rows", c.rows());
                    cs.add(m);
                }
                top.put("chains", cs);
            }
            return "# 维度设置：各列的用途、显示名、说法、上级列和取值别名、说明（只在口径页的“维度”中由人配置）；"
                    + "chains 是平台按上级列采样的层级取值组合\n"
                    + YAML.writeValueAsString(top);
        } catch (IOException e) {
            throw new DatasetException("维度设置写出失败", e);
        }
    }

    /** The column entry, matched case-insensitively. */
    public Column column(String column) {
        if (column == null) return null;
        for (Map.Entry<String, Column> e : columns.entrySet())
            if (e.getKey().equalsIgnoreCase(column)) return e.getValue();
        return null;
    }

    public Value value(String column, String value) {
        Column c = column(column);
        return c == null ? null : c.values().get(value);
    }

    /** The value an alias names in a column, or null. */
    public String valueOfAlias(String column, String alias) {
        Column c = column(column);
        if (c == null || alias == null) return null;
        String w = normalize(alias);
        for (Map.Entry<String, Value> e : c.values().entrySet())
            for (String a : e.getValue().aliases()) if (normalize(a).equals(w)) return e.getKey();
        return null;
    }

    /** Values written for a column, hidden ones included. */
    public List<String> values(String column) {
        Column c = column(column);
        return c == null ? List.of() : List.copyOf(c.values().keySet());
    }

    /** Case and whitespace-insensitive text used to compare aliases and wordings. */
    static String normalize(String text) {
        return text == null ? "" : text.replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
    }

    private static boolean flag(Object v) {
        return Boolean.TRUE.equals(v) || "true".equalsIgnoreCase(CaliberList.text(v));
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }
}
