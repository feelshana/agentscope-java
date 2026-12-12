package io.agentscope.dataagent.dataset;

import com.fasterxml.jackson.databind.JsonNode;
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
import org.springframework.stereotype.Service;

/**
 * spec163 A4: the "dimensions" tab of the caliber page. Every column of a table that can be a
 * dimension is listed with its role (caliber condition, scope dimension or not used), display
 * name, user wordings, total and default (scope), upper dimension, and the values the platform
 * sampled over the latest 7 days with the aliases people gave them. Values come only from
 * sampling and aliases only from this page. Saving writes the draft {@code dimensions/<name>.yml}
 * and the list's {@code scenario.scope}, regenerates the Cube and takes effect on publish.
 * Requires MANAGE, like the caliber page.
 */
@Service
public class DimensionDictionaryService {

    public static final String ROLE_SCOPE = "scope";
    public static final String ROLE_UNSET = "unset";

    private static final ObjectMapper YAML =
            new ObjectMapper(
                    new YAMLFactory()
                            .disable(YAMLGenerator.Feature.WRITE_DOC_START_MARKER)
                            .enable(YAMLGenerator.Feature.MINIMIZE_QUOTES));

    /** One value of a column: where it is used, whether recent data has it, what people say. */
    public record Value(
            String value,
            boolean total,
            List<String> writtenIn,
            // null: the column was not profiled (or has too many values); otherwise found or not.
            Boolean inData,
            List<String> aliases,
            String description,
            String parent,
            boolean hidden,
            boolean keep) {}

    public record Column(
            String column,
            String label,
            // scope, condition, off or unset.
            String role,
            String scopeName,
            String total,
            String defaultValue,
            // null when profiled; otherwise why not (time, detail, region, set by a person).
            String skipReason,
            // PROFILED, TOO_MANY (over 500 values), PENDING (not read yet) or SKIPPED.
            String profile,
            List<String> words,
            String parent,
            String probe,
            // Calibers whose conditions use this column.
            List<String> usedBy,
            List<Value> values) {}

    public record View(
            String listPath,
            String dictionaryPath,
            String model,
            String unrestricted,
            List<Column> columns) {}

    /** A value as the page sends it back. */
    public record ValueSetting(
            String value,
            List<String> aliases,
            String description,
            String parent,
            boolean hidden,
            boolean keep) {}

    /** A column as the page sends it back. */
    public record ColumnSetting(
            String column,
            String role,
            String label,
            List<String> words,
            String total,
            String defaultValue,
            String parent,
            String probe,
            List<ValueSetting> values) {}

    private final DatasetGroupService groups;
    private final MdlWorkspaceService workspace;
    private final CaliberService calibers;

    public DimensionDictionaryService(
            DatasetGroupService groups, MdlWorkspaceService workspace, CaliberService calibers) {
        this.groups = groups;
        this.workspace = workspace;
        this.calibers = calibers;
    }

    public View view(String userId, String groupId, String listPath) {
        groups.getGroup(userId, groupId);
        Path root = workspace.workspaceRoot(groupId);
        CaliberList list = requireList(root, listPath);
        return view(root, listPath, list, DimensionDictionary.read(root, listPath));
    }

    static View view(Path root, String listPath, CaliberList list, DimensionDictionary dict) {
        Map<String, List<String>> profile = CaliberService.profile(root, list.model());
        Map<String, String> labels = CaliberService.displayNames(root, list.model());
        Set<String> modelColumns = CaliberService.modelColumnNames(root, list.model());
        List<Column> columns = new ArrayList<>();
        for (String column : DimensionProbe.candidates(list, dict, modelColumns)) {
            CaliberList.Scope scope = scopeOf(list, column);
            DimensionDictionary.Column entry = dict.column(column);
            List<String> usedBy = usedBy(list, column);
            String role =
                    scope != null
                            ? ROLE_SCOPE
                            : entry != null && entry.role() != null
                                    ? entry.role()
                                    : !usedBy.isEmpty()
                                                    || list.scenario()
                                                            .fixedScope()
                                                            .containsKey(column)
                                            ? DimensionDictionary.ROLE_CONDITION
                                            : ROLE_UNSET;
            String skip =
                    DimensionDictionary.ROLE_OFF.equals(role)
                            ? "已设为不使用"
                            : DimensionProbe.skipReason(list, column, dict);
            String key = column.toLowerCase(Locale.ROOT);
            List<String> known = skip == null ? profile.get(key) : null;
            String status =
                    skip != null
                            ? "SKIPPED"
                            : known != null
                                    ? "PROFILED"
                                    : profile.containsKey(key) ? "TOO_MANY" : "PENDING";
            Map<String, Set<String>> written = writtenValues(list, column);
            if (entry != null)
                entry.values()
                        .keySet()
                        .forEach(
                                v ->
                                        written.computeIfAbsent(v, k -> new LinkedHashSet<>())
                                                .add("已登记别名"));
            Set<String> all = new LinkedHashSet<>(written.keySet());
            if (known != null) for (String v : known) if (v != null) all.add(v);
            List<Value> values = new ArrayList<>();
            for (String v : all) {
                DimensionDictionary.Value e = entry == null ? null : entry.values().get(v);
                values.add(
                        new Value(
                                v,
                                scope != null && v.equals(scope.total()),
                                List.copyOf(written.getOrDefault(v, Set.of())),
                                known == null ? null : known.contains(v),
                                e == null ? List.of() : e.aliases(),
                                e == null ? null : e.description(),
                                e == null ? null : e.parent(),
                                e != null && e.hidden(),
                                e != null && e.keep()));
            }
            String label =
                    scope != null
                            ? CaliberCompiler.label(scope)
                            : entry != null && entry.label() != null
                                    ? entry.label()
                                    : labels.getOrDefault(key, column);
            columns.add(
                    new Column(
                            column,
                            label,
                            role,
                            scope == null ? null : scope.name(),
                            scope == null ? null : scope.total(),
                            scope == null ? null : scope.defaultValue(),
                            skip,
                            status,
                            entry == null ? List.of() : entry.words(),
                            entry == null ? null : entry.parent(),
                            entry == null ? "auto" : entry.probe().name().toLowerCase(Locale.ROOT),
                            usedBy,
                            values));
        }
        return new View(
                listPath,
                DimensionDictionary.pathFor(listPath),
                list.model(),
                list.unrestricted(),
                columns);
    }

    /**
     * Saves the page's settings for all columns at once: scope columns go to the list's {@code
     * scenario.scope} (existing descriptions and names kept), everything else to the dictionary.
     * The list must still compile and the dictionary must agree with it; a person saving the scope
     * on the page counts as reviewing the table description when it was reviewed before.
     */
    public View save(String userId, String groupId, String listPath, List<ColumnSetting> body) {
        groups.getGroup(userId, groupId);
        if (body == null) throw new DatasetException("缺少维度设置", 400);
        String path = DimensionDictionary.pathFor(listPath);
        if (path == null) throw new DatasetException("口径清单路径不正确：" + listPath, 400);
        // Data reads happen before taking the lock; the settings are re-checked inside it.
        if (calibers != null) {
            CaliberList current = requireList(workspace.workspaceRoot(groupId), listPath);
            body =
                    withInferredParents(
                            body,
                            (child, parent) ->
                                    calibers.valuePairs(groupId, current, child, parent));
        }
        List<ColumnSetting> settings = body;
        workspace.withWorkspaceLock(
                groupId,
                () -> {
                    // Re-check after waiting for the lock: access may have been revoked meanwhile.
                    groups.getGroup(userId, groupId);
                    Path root = workspace.workspaceRoot(groupId);
                    CaliberList list = requireList(root, listPath);
                    Set<String> known = new java.util.TreeSet<>(String.CASE_INSENSITIVE_ORDER);
                    known.addAll(
                            DimensionProbe.candidates(
                                    list,
                                    DimensionDictionary.read(root, listPath),
                                    CaliberService.modelColumnNames(root, list.model())));
                    for (ColumnSetting c : settings)
                        if (c == null || c.column() == null || !known.contains(c.column()))
                            throw new DatasetException(
                                    "列 " + (c == null ? null : c.column()) + " 不是本表可用的维度列", 400);
                    DimensionDictionary dict = dictionaryOf(settings);
                    String before = CaliberCompiler.lists(root).get(listPath);
                    String after = withScope(before, list, settings);
                    CaliberCompiler.Compiled compiled =
                            CaliberCompiler.compile(root, listPath, after);
                    if (!compiled.ok())
                        throw new DatasetException(
                                "未保存：" + String.join("；", compiled.errors()), 400);
                    List<String> errors = new ArrayList<>(dict.conflicts());
                    errors.addAll(DimensionProbe.crossCheck(compiled.list(), dict));
                    if (!errors.isEmpty())
                        throw new DatasetException("未保存：" + String.join("；", errors), 400);
                    boolean wasReviewed =
                            CaliberReviews.scenarioReviewed(
                                    CaliberReviews.read(root)
                                            .getOrDefault(
                                                    listPath, CaliberReviews.ListReview.empty()),
                                    list);
                    Path file = root.resolve(path);
                    try {
                        if (!after.equals(before))
                            Files.writeString(
                                    root.resolve(listPath), after, StandardCharsets.UTF_8);
                        if (dict.columns().isEmpty()) Files.deleteIfExists(file);
                        else {
                            Files.createDirectories(file.getParent());
                            Files.writeString(file, dict.toYaml(), StandardCharsets.UTF_8);
                        }
                    } catch (IOException e) {
                        throw new DatasetException("保存维度设置失败：" + e.getMessage(), e);
                    }
                    if (wasReviewed && !after.equals(before))
                        CaliberService.stampReviewed(
                                root, listPath, compiled.list(), Set.of(), true, userId);
                    CaliberCompiler.sync(root);
                    DraftChangeLog.record(root, path, ModelingTurnPurpose.EDIT, userId);
                    return null;
                });
        groups.markMdlDirty(userId, groupId);
        return view(userId, groupId, listPath);
    }

    /** Samples the list's table again (latest 7 days) and returns the refreshed tab. */
    public View reprofile(String userId, String groupId, String listPath) {
        calibers.reprofile(userId, groupId, listPath);
        // The caliber overview reads columns not recorded yet; external tables refresh in the
        // background and show up on the next visit.
        calibers.overview(userId, groupId);
        return view(userId, groupId, listPath);
    }

    /**
     * spec163 A4: for each scope column with a parent column, the values whose parent value is not
     * set get the one parent value they appear with in recent data (summary values aside). A value
     * seen with several parent values, or a column whose pairs cannot be read, is left to a person.
     */
    static List<ColumnSetting> withInferredParents(
            List<ColumnSetting> body,
            java.util.function.BiFunction<String, String, Map<String, Set<String>>> pairs) {
        Map<String, ColumnSetting> byColumn =
                new java.util.TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (ColumnSetting c : body)
            if (c != null && c.column() != null) byColumn.put(c.column(), c);
        List<ColumnSetting> out = new ArrayList<>();
        for (ColumnSetting c : body) {
            ColumnSetting up = c == null || isBlank(c.parent()) ? null : byColumn.get(c.parent());
            if (up == null || !ROLE_SCOPE.equals(c.role()) || !ROLE_SCOPE.equals(up.role())) {
                out.add(c);
                continue;
            }
            Map<String, Set<String>> found = pairs.apply(c.column(), up.column());
            if (found == null || found.isEmpty()) {
                out.add(c);
                continue;
            }
            Map<String, ValueSetting> values = new LinkedHashMap<>();
            if (c.values() != null)
                for (ValueSetting v : c.values())
                    if (v != null && v.value() != null) values.put(v.value(), v);
            inferParents(found, c.total(), up.total())
                    .parents()
                    .forEach(
                            (value, parent) -> {
                                ValueSetting v = values.get(value);
                                if (v == null)
                                    values.put(
                                            value,
                                            new ValueSetting(
                                                    value, List.of(), null, parent, false, false));
                                else if (isBlank(v.parent()))
                                    values.put(
                                            value,
                                            new ValueSetting(
                                                    value,
                                                    v.aliases(),
                                                    v.description(),
                                                    parent,
                                                    v.hidden(),
                                                    v.keep()));
                            });
            out.add(
                    new ColumnSetting(
                            c.column(),
                            c.role(),
                            c.label(),
                            c.words(),
                            c.total(),
                            c.defaultValue(),
                            c.parent(),
                            c.probe(),
                            new ArrayList<>(values.values())));
        }
        return out;
    }

    /** Parent values read from data: each value's single parent, and the values seen with several. */
    public record InferredParents(Map<String, String> parents, List<String> ambiguous) {}

    /**
     * spec163 A4: the parent value of each value of {@code child}, read from the list's recent data
     * (the profiling window), for the page to fill in as soon as a parent column is picked.
     */
    public InferredParents parents(
            String userId,
            String groupId,
            String listPath,
            String child,
            String parent,
            String childTotal,
            String parentTotal) {
        groups.getGroup(userId, groupId);
        if (isBlank(child) || isBlank(parent) || child.equalsIgnoreCase(parent))
            throw new DatasetException("请选择不同的列和上级列", 400);
        CaliberList list = requireList(workspace.workspaceRoot(groupId), listPath);
        Map<String, Set<String>> found =
                calibers == null ? null : calibers.valuePairs(groupId, list, child, parent);
        if (found == null) return new InferredParents(Map.of(), List.of());
        return inferParents(found, childTotal, parentTotal);
    }

    /** Keeps each value's one parent value; summary values on either side do not count. */
    static InferredParents inferParents(
            Map<String, Set<String>> found, String childTotal, String parentTotal) {
        Map<String, String> parents = new java.util.TreeMap<>();
        List<String> ambiguous = new ArrayList<>();
        found.forEach(
                (value, seen) -> {
                    if (value == null || value.equals(childTotal) || seen == null) return;
                    Set<String> real = new java.util.TreeSet<>(seen);
                    if (parentTotal != null) real.remove(parentTotal);
                    if (real.size() == 1) parents.put(value, real.iterator().next());
                    else if (real.size() > 1) ambiguous.add(value);
                });
        java.util.Collections.sort(ambiguous);
        return new InferredParents(parents, ambiguous);
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    /** The dictionary for the page's settings; scope columns keep only their wordings and values. */
    static DimensionDictionary dictionaryOf(List<ColumnSetting> body) {
        Map<String, DimensionDictionary.Column> columns = new LinkedHashMap<>();
        for (ColumnSetting c : body) {
            String role = c.role() == null ? ROLE_UNSET : c.role();
            if (!Set.of(ROLE_SCOPE, ROLE_UNSET, DimensionDictionary.ROLE_CONDITION).contains(role)
                    && !DimensionDictionary.ROLE_OFF.equals(role))
                throw new DatasetException("列 " + c.column() + " 的角色不正确：" + role, 400);
            DimensionDictionary.Probe probe;
            try {
                probe =
                        c.probe() == null
                                ? DimensionDictionary.Probe.AUTO
                                : DimensionDictionary.Probe.valueOf(
                                        c.probe().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                throw new DatasetException("列 " + c.column() + " 的探查设置不正确", 400);
            }
            Map<String, DimensionDictionary.Value> values = new LinkedHashMap<>();
            if (c.values() != null)
                for (ValueSetting v : c.values()) {
                    if (v == null || v.value() == null) continue;
                    DimensionDictionary.Value value =
                            new DimensionDictionary.Value(
                                    trimmed(v.aliases()),
                                    v.description(),
                                    v.parent(),
                                    v.hidden(),
                                    v.keep());
                    boolean written =
                            !value.aliases().isEmpty()
                                    || value.description() != null
                                    || value.parent() != null
                                    || value.hidden()
                                    || value.keep();
                    if (written) values.put(v.value(), value);
                }
            String dictRole = ROLE_SCOPE.equals(role) || ROLE_UNSET.equals(role) ? null : role;
            String label = ROLE_SCOPE.equals(role) ? null : c.label();
            DimensionDictionary.Column column =
                    new DimensionDictionary.Column(
                            trimmed(c.words()), c.parent(), probe, values, dictRole, label);
            boolean empty =
                    column.words().isEmpty()
                            && column.parent() == null
                            && column.probe() == DimensionDictionary.Probe.AUTO
                            && column.values().isEmpty()
                            && column.role() == null
                            && column.label() == null;
            if (!empty) columns.put(c.column(), column);
        }
        return new DimensionDictionary(columns);
    }

    /** The list YAML with {@code scenario.scope} replaced by the page's scope columns. */
    static String withScope(String yaml, CaliberList list, List<ColumnSetting> body) {
        ObjectNode root;
        try {
            root = (ObjectNode) YAML.readTree(yaml);
        } catch (IOException | ClassCastException e) {
            throw new DatasetException("读取口径清单失败：" + e.getMessage(), 409);
        }
        if (!(root.get("scenario") instanceof ObjectNode scenario))
            throw new DatasetException("口径清单缺少表说明 scenario", 409);
        Map<String, JsonNode> previous = new LinkedHashMap<>();
        if (scenario.get("scope") instanceof ArrayNode old)
            for (JsonNode node : old)
                previous.put(node.path("column").asText("").toLowerCase(Locale.ROOT), node);
        Set<String> names = new LinkedHashSet<>();
        for (CaliberList.Scope s : list.scenario().scope()) names.add(s.name());
        ArrayNode scope = scenario.arrayNode();
        for (ColumnSetting c : body) {
            if (!ROLE_SCOPE.equals(c.role())) continue;
            String total = blank(c.total());
            String fallback = blank(c.defaultValue());
            if (total == null) throw new DatasetException("统计范围 " + c.column() + " 要选择汇总值", 400);
            JsonNode old = previous.get(c.column().toLowerCase(Locale.ROOT));
            ObjectNode node = old instanceof ObjectNode o ? o.deepCopy() : scenario.objectNode();
            node.put("column", c.column());
            if (!node.hasNonNull("name")) node.put("name", dimensionName(c.column(), names));
            String label = blank(c.label());
            if (label != null) node.put("label", label);
            node.put("total", total);
            node.put("default", fallback == null ? total : fallback);
            // spec163 A4: values come from sampling, no longer from the list.
            node.remove("values");
            scope.add(node);
        }
        if (scope.isEmpty()) scenario.remove("scope");
        else scenario.set("scope", scope);
        try {
            return YAML.writeValueAsString(root);
        } catch (IOException e) {
            throw new DatasetException("生成口径清单失败：" + e.getMessage(), e);
        }
    }

    /** A Cube dimension name for a new scope column: lower-case, not the column name, unique. */
    static String dimensionName(String column, Set<String> taken) {
        String base = column.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_]", "_") + "_dim";
        String name = base;
        for (int i = 2; taken.contains(name); i++) name = base + i;
        taken.add(name);
        return name;
    }

    private static List<String> usedBy(CaliberList list, String column) {
        List<String> out = new ArrayList<>();
        if (list.wholeTable()) return out;
        for (CaliberList.Caliber c : list.calibers())
            for (String col : c.where().keySet())
                if (col.equalsIgnoreCase(column)) out.add(c.name());
        return out;
    }

    private static Map<String, Set<String>> writtenValues(CaliberList list, String column) {
        Map<String, Set<String>> out = new LinkedHashMap<>();
        String fixed = list.scenario().fixedScope().get(column);
        if (fixed != null) out.computeIfAbsent(fixed, k -> new LinkedHashSet<>()).add("固定范围");
        CaliberList.Scope scope = scopeOf(list, column);
        if (scope != null) {
            if (scope.total() != null)
                out.computeIfAbsent(scope.total(), k -> new LinkedHashSet<>()).add("汇总值");
            if (scope.defaultValue() != null && !scope.defaultValue().equals(scope.total()))
                out.computeIfAbsent(scope.defaultValue(), k -> new LinkedHashSet<>()).add("默认值");
        }
        for (CaliberList.Caliber c : list.calibers())
            c.where()
                    .forEach(
                            (col, values) -> {
                                if (!col.equalsIgnoreCase(column)) return;
                                for (String v : values)
                                    if (!v.equals(list.unrestricted()))
                                        out.computeIfAbsent(v, k -> new LinkedHashSet<>())
                                                .add("口径「" + c.name() + "」");
                            });
        return out;
    }

    private static CaliberList.Scope scopeOf(CaliberList list, String column) {
        for (CaliberList.Scope d : list.scenario().scope())
            if (d.column().equalsIgnoreCase(column)) return d;
        return null;
    }

    private static List<String> trimmed(List<String> texts) {
        List<String> out = new ArrayList<>();
        if (texts != null)
            for (String t : texts) {
                String b = blank(t);
                if (b != null) out.add(b);
            }
        return out;
    }

    private static String blank(String text) {
        return text == null || text.isBlank() ? null : text.strip();
    }

    private static CaliberList requireList(Path root, String listPath) {
        if (listPath == null || !listPath.matches("calibers/[a-z0-9_-]{1,64}\\.yml"))
            throw new DatasetException("口径清单路径不正确：" + listPath, 400);
        String yaml = CaliberCompiler.lists(root).get(listPath);
        if (yaml == null) throw new DatasetException("口径清单不存在：" + listPath, 404);
        CaliberList.Parsed parsed = CaliberList.parse(listPath, yaml);
        if (!parsed.ok())
            throw new DatasetException("口径清单有错误，先修正：" + String.join("；", parsed.errors()), 400);
        return parsed.list();
    }
}
