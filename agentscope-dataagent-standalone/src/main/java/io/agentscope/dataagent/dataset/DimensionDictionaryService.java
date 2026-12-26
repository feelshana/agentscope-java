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
 * sampled on a single day (spec164: a person samples each column; upper columns form hierarchies
 * whose value combinations the platform samples) with the aliases people gave them. Values come
 * only from sampling and aliases only from this page. Saving writes the draft {@code dimensions/<name>.yml}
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
            // PROFILED, TOO_MANY (over 500 values), FAILED (read failed; skipReason says why),
            // PENDING (not read yet) or SKIPPED.
            String profile,
            List<String> words,
            String parent,
            String probe,
            // Calibers whose conditions use this column.
            List<String> usedBy,
            List<Value> values,
            // spec164: the day (or month) the values were sampled on; null when not sampled.
            String sampledOn) {}

    /**
     * spec164: one hierarchy as the page shows it. {@code crossLevel}: values on more than one
     * level (read at the highest); {@code sameNameOnly}: values whose only lower value has the
     * same name (skipped when drilling down); {@code multiParent}: values under several upper
     * values (listed apart).
     */
    public record ChainView(
            List<String> columns,
            List<String> labels,
            String day,
            List<List<String>> rows,
            List<String> crossLevel,
            List<String> sameNameOnly,
            List<String> multiParent) {}

    public record View(
            String listPath,
            String dictionaryPath,
            String model,
            String unrestricted,
            List<Column> columns,
            List<ChainView> chains) {}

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
        Map<String, String> unread = CaliberService.unreadColumns(root, list.model());
        Map<String, String> days = CaliberService.sampledDays(root, list.model());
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
            // spec164: people sample columns one by one; only unused columns are not sampled.
            String skip = DimensionDictionary.ROLE_OFF.equals(role) ? "已设为不使用" : null;
            String key = column.toLowerCase(Locale.ROOT);
            List<String> known = skip == null ? profile.get(key) : null;
            String status =
                    skip != null
                            ? "SKIPPED"
                            : known != null
                                    ? "PROFILED"
                                    : !unread.containsKey(key)
                                            ? "PENDING"
                                            : unread.get(key) == null ? "TOO_MANY" : "FAILED";
            if ("FAILED".equals(status)) skip = unread.get(key);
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
                                scope != null
                                        ? v.equals(scope.total())
                                        : list.lookup() != null
                                                && list.lookup().totals().contains(v),
                                List.copyOf(written.getOrDefault(v, Set.of())),
                                known == null ? null : known.contains(v),
                                e == null ? List.of() : e.aliases(),
                                e == null ? null : e.description(),
                                null,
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
                            defaultOf(list, scope, column),
                            skip,
                            status,
                            entry == null ? List.of() : entry.words(),
                            entry == null ? null : entry.parent(),
                            entry == null ? "auto" : entry.probe().name().toLowerCase(Locale.ROOT),
                            usedBy,
                            values,
                            days.get(key)));
        }
        return new View(
                listPath,
                DimensionDictionary.pathFor(listPath),
                list.model(),
                list.unrestricted(),
                columns,
                chainViews(list, dict, columns));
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
        // spec164: hierarchies whose columns changed are sampled before taking the lock.
        CaliberList current = requireList(workspace.workspaceRoot(groupId), listPath);
        DimensionDictionary stored =
                DimensionDictionary.read(workspace.workspaceRoot(groupId), listPath);
        List<DimensionDictionary.Chain> chains = new ArrayList<>();
        for (List<String> columns : chainColumns(body)) {
            DimensionDictionary.Chain kept = sameChain(stored, columns);
            chains.add(kept != null ? kept : sampleChain(groupId, current, columns));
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
                    DimensionDictionary dict =
                            withSampled(
                                    dictionaryOf(settings).withChains(chains),
                                    DimensionDictionary.read(root, listPath));
                    String before = CaliberCompiler.lists(root).get(listPath);
                    String after = withScope(before, list, settings);
                    CaliberCompiler.Compiled compiled =
                            CaliberCompiler.compile(root, listPath, after, dict);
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

    /** spec164: samples one column on a single day and returns the refreshed tab. */
    public View sample(String userId, String groupId, String listPath, String column) {
        calibers.sampleColumn(userId, groupId, listPath, column);
        Path root = workspace.workspaceRoot(groupId);
        String path = DimensionDictionary.pathFor(listPath);
        // The values go into the draft settings too, so they are published and the query side
        // can list and check them.
        workspace.withWorkspaceLock(
                groupId,
                () -> {
                    groups.getGroup(userId, groupId);
                    CaliberList list = requireList(root, listPath);
                    String key = column.toLowerCase(Locale.ROOT);
                    List<String> values = CaliberService.profile(root, list.model()).get(key);
                    String day = CaliberService.sampledDays(root, list.model()).get(key);
                    DimensionDictionary latest = DimensionDictionary.read(root, listPath);
                    if (values == null && latest.sampled(column) == null) return null;
                    try {
                        Files.createDirectories(root.resolve(path).getParent());
                        Files.writeString(
                                root.resolve(path),
                                latest.withSampled(column, values, day).toYaml(),
                                StandardCharsets.UTF_8);
                    } catch (IOException e) {
                        throw new DatasetException("保存采样取值失败：" + e.getMessage(), e);
                    }
                    DraftChangeLog.record(root, path, ModelingTurnPurpose.EDIT, userId);
                    return null;
                });
        groups.markMdlDirty(userId, groupId);
        return view(userId, groupId, listPath);
    }

    /** The page's settings keep the sampled values already recorded for each column. */
    static DimensionDictionary withSampled(DimensionDictionary next, DimensionDictionary stored) {
        DimensionDictionary out = next;
        for (Map.Entry<String, DimensionDictionary.Column> e : stored.columns().entrySet())
            if (e.getValue().sampled() != null)
                out = out.withSampled(e.getKey(), e.getValue().sampled(), e.getValue().sampledOn());
        return out;
    }

    /** spec164: samples every saved hierarchy again and records the new combinations. */
    public View resampleChains(String userId, String groupId, String listPath) {
        groups.getGroup(userId, groupId);
        Path root = workspace.workspaceRoot(groupId);
        CaliberList list = requireList(root, listPath);
        DimensionDictionary stored = DimensionDictionary.read(root, listPath);
        List<DimensionDictionary.Chain> chains = new ArrayList<>();
        for (DimensionDictionary.Chain c : stored.chains())
            chains.add(sampleChain(groupId, list, c.columns()));
        String path = DimensionDictionary.pathFor(listPath);
        workspace.withWorkspaceLock(
                groupId,
                () -> {
                    groups.getGroup(userId, groupId);
                    DimensionDictionary latest = DimensionDictionary.read(root, listPath);
                    // Keep only hierarchies still set while the read ran.
                    List<DimensionDictionary.Chain> next = new ArrayList<>();
                    for (DimensionDictionary.Chain c : chains)
                        if (sameChain(latest, c.columns()) != null) next.add(c);
                    try {
                        Files.writeString(
                                root.resolve(path),
                                latest.withChains(next).toYaml(),
                                StandardCharsets.UTF_8);
                    } catch (IOException e) {
                        throw new DatasetException("保存层级组合失败：" + e.getMessage(), e);
                    }
                    DraftChangeLog.record(root, path, ModelingTurnPurpose.EDIT, userId);
                    return null;
                });
        groups.markMdlDirty(userId, groupId);
        return view(userId, groupId, listPath);
    }

    private DimensionDictionary.Chain sampleChain(
            String groupId, CaliberList list, List<String> columns) {
        DatasetService.Combos combos =
                calibers == null ? null : calibers.hierarchyCombos(groupId, list, columns);
        if (combos == null)
            throw new DatasetException(
                    "未保存：层级 " + String.join(" → ", columns) + " 的取值组合读取失败（超时、组合过多或连接失败），详见服务日志",
                    400);
        return new DimensionDictionary.Chain(columns, combos.day(), combos.rows());
    }

    private static DimensionDictionary.Chain sameChain(
            DimensionDictionary dict, List<String> columns) {
        for (DimensionDictionary.Chain c : dict.chains())
            if (c.columns().size() == columns.size()) {
                boolean same = true;
                for (int i = 0; i < columns.size(); i++)
                    same &= c.columns().get(i).equalsIgnoreCase(columns.get(i));
                if (same) return c;
            }
        return null;
    }

    /**
     * spec164: the hierarchies the page's upper columns form, upper column first: one per lowest
     * scope column that has an upper column.
     */
    static List<List<String>> chainColumns(List<ColumnSetting> body) {
        Map<String, String> parent = new java.util.TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        Set<String> scope = new java.util.TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for (ColumnSetting c : body)
            if (c != null && c.column() != null && ROLE_SCOPE.equals(c.role()))
                scope.add(c.column());
        for (ColumnSetting c : body)
            if (c != null
                    && scope.contains(c.column())
                    && !isBlank(c.parent())
                    && scope.contains(c.parent())) parent.put(c.column(), c.parent());
        Set<String> uppers = new java.util.TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        uppers.addAll(parent.values());
        List<List<String>> out = new ArrayList<>();
        for (String leaf : parent.keySet()) {
            if (uppers.contains(leaf)) continue;
            List<String> chain = new ArrayList<>();
            Set<String> seen = new java.util.TreeSet<>(String.CASE_INSENSITIVE_ORDER);
            for (String c = leaf; c != null && seen.add(c); c = parent.get(c)) chain.add(0, c);
            if (chain.size() >= 2) out.add(chain);
        }
        return out;
    }

    /** spec164: each hierarchy with the values the page marks. */
    static List<ChainView> chainViews(
            CaliberList list, DimensionDictionary dict, List<Column> columns) {
        Map<String, Column> byName = new java.util.TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (Column c : columns) byName.put(c.column(), c);
        List<ChainView> out = new ArrayList<>();
        for (DimensionDictionary.Chain chain : dict.chains()) {
            List<String> labels = new ArrayList<>();
            for (String col : chain.columns()) {
                Column c = byName.get(col);
                labels.add(c == null ? col : c.label());
            }
            Shape shape = shape(chain, totals(list, chain));
            out.add(
                    new ChainView(
                            chain.columns(),
                            labels,
                            chain.day(),
                            chain.rows(),
                            shape.crossLevel(),
                            shape.sameNameOnly(),
                            shape.multiParent()));
        }
        return out;
    }

    /** The summary value of each column of a hierarchy, null where not a scope column. */
    static List<String> totals(CaliberList list, DimensionDictionary.Chain chain) {
        List<String> totals = new ArrayList<>();
        for (String col : chain.columns()) {
            CaliberList.Scope s = scopeOf(list, col);
            totals.add(s == null ? null : s.total());
        }
        return totals;
    }

    /** What a hierarchy's combinations say about its values; summary values never count. */
    record Shape(List<String> crossLevel, List<String> sameNameOnly, List<String> multiParent) {}

    static Shape shape(DimensionDictionary.Chain chain, List<String> totals) {
        int n = chain.columns().size();
        List<Set<String>> levels = new ArrayList<>();
        for (int i = 0; i < n; i++) levels.add(new java.util.TreeSet<>());
        Map<String, Set<String>> children = new java.util.TreeMap<>();
        Map<String, Set<String>> parents = new java.util.TreeMap<>();
        for (List<String> row : chain.rows()) {
            for (int i = 0; i < n; i++) {
                String v = row.get(i);
                if (v == null || v.equals(totals.get(i))) continue;
                levels.get(i).add(v);
                if (i + 1 < n) {
                    String down = row.get(i + 1);
                    if (down != null && !down.equals(totals.get(i + 1)))
                        children.computeIfAbsent(i + "\u0000" + v, k -> new java.util.TreeSet<>())
                                .add(down);
                }
                if (i > 0) {
                    String up = row.get(i - 1);
                    if (up != null && !up.equals(totals.get(i - 1)))
                        parents.computeIfAbsent(i + "\u0000" + v, k -> new java.util.TreeSet<>())
                                .add(up);
                }
            }
        }
        // A value repeated only as its own same-name lower value is not on two levels.
        Set<String> cross = new java.util.TreeSet<>();
        for (List<String> row : chain.rows())
            for (int j = 1; j < n; j++) {
                String v = row.get(j);
                if (v == null || v.equals(totals.get(j)) || v.equals(row.get(j - 1))) continue;
                for (int i = 0; i < j; i++) if (levels.get(i).contains(v)) cross.add(v);
            }
        Set<String> same = new java.util.TreeSet<>();
        children.forEach(
                (k, down) -> {
                    String v = k.substring(k.indexOf('\u0000') + 1);
                    if (down.size() == 1 && down.contains(v)) same.add(v);
                });
        Set<String> multi = new java.util.TreeSet<>();
        parents.forEach(
                (k, up) -> {
                    if (up.size() > 1) multi.add(k.substring(k.indexOf('\u0000') + 1));
                });
        return new Shape(List.copyOf(cross), List.copyOf(same), List.copyOf(multi));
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
                                    // spec164: upper values come from the hierarchy combinations.
                                    null,
                                    v.hidden(),
                                    v.keep());
                    boolean written =
                            !value.aliases().isEmpty()
                                    || value.description() != null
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
        if (root.get("lookup") instanceof ObjectNode lookup) withDefaults(lookup, list, body);
        try {
            return YAML.writeValueAsString(root);
        } catch (IOException e) {
            throw new DatasetException("生成口径清单失败：" + e.getMessage(), e);
        }
    }

    /**
     * What a column means when the question does not say. A table answered by value combinations
     * reads its lookup defaults only, for scope columns too, and otherwise the summary value.
     */
    static String defaultOf(CaliberList list, CaliberList.Scope scope, String column) {
        if (list.lookup() == null) return scope == null ? null : scope.defaultValue();
        for (Map.Entry<String, String> e : list.lookup().defaults().entrySet())
            if (e.getKey().equalsIgnoreCase(column)) return e.getValue();
        return scope == null ? null : scope.total();
    }

    /** The lookup defaults as the page set them; a summary value needs none. */
    private static void withDefaults(
            ObjectNode lookup, CaliberList list, List<ColumnSetting> body) {
        ObjectNode defaults =
                lookup.get("defaults") instanceof ObjectNode o ? o : lookup.objectNode();
        for (ColumnSetting c : body) {
            boolean scope = ROLE_SCOPE.equals(c.role());
            String value = blank(c.defaultValue());
            boolean total =
                    value != null
                            && (scope
                                    ? value.equals(blank(c.total()))
                                    : list.lookup().totals().contains(value));
            boolean usable = scope || DimensionDictionary.ROLE_CONDITION.equals(c.role());
            String key = c.column();
            for (String k : list.lookup().defaults().keySet())
                if (k.equalsIgnoreCase(c.column())) key = k;
            if (value == null || total || !usable) defaults.remove(key);
            else defaults.put(key, value);
        }
        if (defaults.isEmpty()) lookup.remove("defaults");
        else lookup.set("defaults", defaults);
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
        if (list.lookup() != null)
            list.lookup()
                    .defaults()
                    .forEach(
                            (col, v) -> {
                                if (col.equalsIgnoreCase(column))
                                    out.computeIfAbsent(v, k -> new LinkedHashSet<>()).add("默认值");
                            });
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
