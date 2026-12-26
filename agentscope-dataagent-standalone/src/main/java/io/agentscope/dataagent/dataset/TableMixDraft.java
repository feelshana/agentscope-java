package io.agentscope.dataagent.dataset;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import com.fasterxml.jackson.dataformat.yaml.YAMLGenerator;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * spec173: draft files of a table that mixes summary and detail rows. The platform fills in what
 * the data decides (summary values, the columns telling rows apart); names, descriptions and
 * measures stay as documents or people wrote them. Callers hold the workspace lock.
 */
public final class TableMixDraft {
    private static final ObjectMapper YAML =
            new ObjectMapper(
                    new YAMLFactory()
                            .disable(YAMLGenerator.Feature.WRITE_DOC_START_MARKER)
                            .enable(YAMLGenerator.Feature.MINIMIZE_QUOTES));

    /** Keys and record times: they repeat a name column or differ on every row. */
    private static final Pattern NOT_A_DIMENSION =
            Pattern.compile(
                    "(.*_)?(id|code)|(.*_)?(modify|update|create|insert|load|etl)(_?(time|date|at))?");

    private TableMixDraft() {}

    /**
     * Turns a whole-table list into one answered by value combinations, when a person has not set
     * it up yet. Returns whether the list changed.
     */
    public static boolean fill(Path root, String listPath, TableMix mix) {
        if (mix == null || !mix.isMixed()) return false;
        String yaml = CaliberCompiler.lists(root).get(listPath);
        if (yaml == null) return false;
        CaliberList list = CaliberList.parse(listPath, yaml).list();
        if (list == null || list.lookup() != null || !list.wholeTable()) return false;
        apply(root, listPath, yaml, list, mix, dimensions(root, list), false);
        return true;
    }

    /** The list as people ask for it on the page: existing calibers keep working. */
    static void open(Path root, String listPath, TableMix mix) {
        String yaml = CaliberCompiler.lists(root).get(listPath);
        CaliberList list = CaliberList.parse(listPath, yaml).list();
        List<String> columns =
                list.wholeTable()
                        ? dimensions(root, list)
                        : mix.columns().stream().map(TableMix.Column::column).toList();
        apply(root, listPath, yaml, list, mix, columns, true);
    }

    private static void apply(
            Path root,
            String listPath,
            String yaml,
            CaliberList list,
            TableMix mix,
            List<String> columns,
            boolean byPerson) {
        String after =
                CaliberService.withLookup(
                        yaml, new CaliberList.Lookup(mix.totals(), Map.of(), List.of(), null));
        write(root, listPath, after, list, columns, byPerson);
    }

    /**
     * The caliber list replacing an object statistics declaration, written next to its dimension
     * settings; the declaration file is removed. Returns the new list's path.
     */
    static String convert(Path root, String detailPath, DetailDeclaration d, TableMix mix) {
        String listPath =
                CaliberList.DIRECTORY + detailPath.substring(DetailDeclaration.DIRECTORY.length());
        if (Files.exists(root.resolve(listPath)))
            throw new DatasetException("已有同名口径清单 " + listPath + "，请先处理后再改", 409);
        String yaml = list(root, d, mix);
        CaliberList.Parsed parsed = CaliberList.parse(listPath, yaml);
        if (!parsed.ok())
            throw new DatasetException("未改动：" + String.join("；", parsed.errors()), 409);
        Path detail = root.resolve(detailPath);
        try {
            String before = Files.readString(detail, StandardCharsets.UTF_8);
            Files.delete(detail);
            try {
                Map<String, String> types = types(root, d.model());
                List<String> columns = new ArrayList<>();
                for (String c : d.columns())
                    if (dimension(c, types.get(c.toLowerCase(Locale.ROOT)), parsed.list()))
                        columns.add(c);
                write(root, listPath, yaml, parsed.list(), columns, true);
            } catch (RuntimeException e) {
                Files.writeString(detail, before, StandardCharsets.UTF_8);
                throw e;
            }
        } catch (IOException e) {
            throw new DatasetException("改写表类型失败：" + e.getMessage(), e);
        }
        return listPath;
    }

    private static String list(Path root, DetailDeclaration d, TableMix mix) {
        Map<String, String> types = types(root, d.model());
        Map<String, String> labels = CaliberService.displayNames(root, d.model());
        ObjectNode out = YAML.createObjectNode();
        out.put("model", d.model());
        out.put("name", d.model().matches("[A-Za-z_][A-Za-z0-9_]{0,63}") ? d.model() : d.entry());
        ObjectNode scenario = out.putObject("scenario");
        scenario.put("subject", d.subject());
        // Sentences on how to query the SQL entry no longer apply.
        String description =
                d.description() == null
                        ? ""
                        : d.description().replaceAll("[^。；，]*SQL[^。；]*[。；]?", "").strip();
        if (!description.isEmpty()) scenario.put("description", description);
        ObjectNode time = scenario.putObject("time");
        time.put("column", d.time().column());
        time.put("grain", "yyyymm".equals(d.time().format()) ? "month" : "day");
        time.put("format", d.time().format());
        ArrayNode measures = scenario.putArray("measures");
        List<String> names = new ArrayList<>();
        for (String c : d.columns()) {
            if (c.equalsIgnoreCase(d.time().column())) continue;
            if (!TableMix.number(types.get(c.toLowerCase(Locale.ROOT)))
                    && d.nonAdditive().stream().noneMatch(c::equalsIgnoreCase)) continue;
            ObjectNode m = measures.addObject();
            m.put("column", c).put("name", c + "_value");
            m.put("label", labels.getOrDefault(c.toLowerCase(Locale.ROOT), c));
            if (names.isEmpty()) m.put("default", true);
            names.add(c + "_value");
        }
        if (names.isEmpty()) throw new DatasetException("明细声明中没有数值列，不能改为维度组合表；请先补上指标列", 409);
        if (!d.fixed().isEmpty()) scenario.set("fixed_scope", YAML.valueToTree(d.fixed()));
        ArrayNode routes = scenario.putArray("routes");
        for (DetailDeclaration.Route r : d.routes()) {
            ObjectNode route = routes.addObject();
            route.set("ask", YAML.valueToTree(r.ask()));
            route.putArray("measures").add(names.get(0));
            if (r.note() != null) route.put("note", r.note());
        }
        if (routes.isEmpty()) scenario.remove("routes");
        Map<String, String> defaults = new LinkedHashMap<>();
        for (DetailDeclaration.Scope s : d.scope())
            if (s.defaultValue() != null
                    && !mix.totals().contains(s.defaultValue())
                    && TableMix.text(types.get(s.column().toLowerCase(Locale.ROOT))))
                defaults.put(s.column(), s.defaultValue());
        try {
            return CaliberService.withLookup(
                    YAML.writeValueAsString(out),
                    new CaliberList.Lookup(mix.totals(), defaults, List.of(), null));
        } catch (IOException e) {
            throw new DatasetException("生成口径清单失败：" + e.getMessage(), e);
        }
    }

    /** Writes both files, or neither when the result does not compile. */
    private static void write(
            Path root,
            String listPath,
            String yaml,
            CaliberList list,
            List<String> columns,
            boolean byPerson) {
        String dimensionPath = DimensionDictionary.pathFor(listPath);
        Path listFile = root.resolve(listPath);
        Path dimensionFile = root.resolve(dimensionPath);
        try {
            byte[] listBefore = Files.exists(listFile) ? Files.readAllBytes(listFile) : null;
            byte[] dimensionBefore =
                    Files.exists(dimensionFile) ? Files.readAllBytes(dimensionFile) : null;
            Files.createDirectories(listFile.getParent());
            Files.createDirectories(dimensionFile.getParent());
            Files.writeString(
                    dimensionFile,
                    settings(root, listPath, list, columns, byPerson).toYaml(),
                    StandardCharsets.UTF_8);
            CaliberCompiler.Compiled compiled = CaliberCompiler.compile(root, listPath, yaml);
            if (compiled.ok()) {
                Files.writeString(listFile, yaml, StandardCharsets.UTF_8);
                return;
            }
            restore(dimensionFile, dimensionBefore);
            restore(listFile, listBefore);
            throw new DatasetException("未改动：" + String.join("；", compiled.errors()), 409);
        } catch (IOException e) {
            throw new DatasetException("写入维度组合表设置失败：" + e.getMessage(), e);
        }
    }

    private static void restore(Path file, byte[] before) throws IOException {
        if (before == null) Files.deleteIfExists(file);
        else Files.write(file, before);
    }

    /** Columns become conditions; a role a person chose is only replaced by a person's action. */
    private static DimensionDictionary settings(
            Path root, String listPath, CaliberList list, List<String> columns, boolean byPerson) {
        DimensionDictionary before = DimensionDictionary.read(root, listPath);
        Map<String, String> labels = CaliberService.displayNames(root, list.model());
        Map<String, DimensionDictionary.Column> out = new LinkedHashMap<>(before.columns());
        Set<String> scoped = new LinkedHashSet<>();
        list.scenario().scope().forEach(s -> scoped.add(s.column().toLowerCase(Locale.ROOT)));
        for (String column : columns) {
            if (scoped.contains(column.toLowerCase(Locale.ROOT))) continue;
            String key = column;
            for (String k : out.keySet()) if (k.equalsIgnoreCase(column)) key = k;
            DimensionDictionary.Column c = out.get(key);
            if (c != null && c.role() != null && !byPerson) continue;
            String label = c == null ? null : c.label();
            if (label == null) label = labels.get(column.toLowerCase(Locale.ROOT));
            out.put(
                    key,
                    c == null
                            ? new DimensionDictionary.Column(
                                    List.of(),
                                    null,
                                    null,
                                    Map.of(),
                                    DimensionDictionary.ROLE_CONDITION,
                                    label)
                            : new DimensionDictionary.Column(
                                    c.words(),
                                    c.parent(),
                                    c.probe(),
                                    c.values(),
                                    DimensionDictionary.ROLE_CONDITION,
                                    label,
                                    c.sampled(),
                                    c.sampledOn()));
        }
        return new DimensionDictionary(out, before.chains());
    }

    /** Text columns of the model that may tell rows apart, in model order. */
    private static List<String> dimensions(Path root, CaliberList list) {
        List<String> out = new ArrayList<>();
        types(root, list.model())
                .forEach(
                        (c, t) -> {
                            if (dimension(c, t, list)) out.add(c);
                        });
        return out;
    }

    private static boolean dimension(String column, String type, CaliberList list) {
        CaliberList.Scenario s = list.scenario();
        return TableMix.text(type)
                && !NOT_A_DIMENSION.matcher(column.toLowerCase(Locale.ROOT)).matches()
                && (s.time() == null || !column.equalsIgnoreCase(s.time().column()))
                && s.measures().stream().noneMatch(m -> column.equalsIgnoreCase(m.column()))
                && s.fixedScope().keySet().stream().noneMatch(column::equalsIgnoreCase);
    }

    private static Map<String, String> types(Path root, String model) {
        CaliberCompiler.ModelColumns columns = CaliberCompiler.modelColumns(root, model);
        return columns == null ? Map.of() : columns.types();
    }
}
