package io.agentscope.dataagent.dataset;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * spec171 P3: what a playbook's steps map to in the published knowledge base, like a linter. The
 * mapping itself is written by the modeling assistant from the user's words (the backticked names
 * of each step); the platform only checks those names against the facts it holds: the table and
 * its kind, the measure or dimension and its table, and what each kind of table allows. It never
 * guesses a mapping from the step's wording, and a finding never blocks saving.
 */
public final class PlaybookCheck {

    private static final ObjectMapper YAML = new ObjectMapper(new YAMLFactory());

    private static final java.util.regex.Pattern AGGREGATED =
            java.util.regex.Pattern.compile(
                    "(?i)\\b(?:SUM|MAX|MIN|AVG)\\(\\s*([A-Za-z_][A-Za-z0-9_]*)\\s*\\)");

    /** Key prefix of a measure's column in {@code byColumn}. */
    private static final String MEASURE = "measure:";

    private PlaybookCheck() {}

    /** One mapped name: what it is, where, and a note on what the table allows. */
    public record Mapped(String name, String kind, String table, String label, String note) {}

    /** One step's result. {@code ok} is false when a name is unknown or nothing is mapped. */
    public record StepResult(
            int number, String text, List<Mapped> mapped, List<String> findings, boolean ok) {}

    /** A playbook's result, with findings across steps (such as several tables). */
    public record Result(String title, List<StepResult> steps, List<String> findings) {}

    /** One table of the knowledge base and its members. */
    record Table(
            String name,
            Set<String> aliases,
            String kind,
            String note,
            Map<String, String> measures,
            Map<String, String> dimensions,
            // A model column to the dimension whose expression is that column.
            Map<String, String> byColumn,
            Set<String> columns) {}

    public static Result check(Path published, Playbooks.Playbook playbook) {
        List<Table> tables = tables(published);
        List<StepResult> steps = new ArrayList<>();
        Set<String> used = new LinkedHashSet<>();
        Set<Integer> seen = new LinkedHashSet<>();
        List<String> findings = new ArrayList<>();
        for (Playbooks.Step s : playbook.steps()) {
            if (!seen.add(s.number())) findings.add("第 " + s.number() + " 步的编号重复。");
            List<Mapped> mapped = new ArrayList<>();
            List<String> notes = new ArrayList<>();
            Table current = null;
            for (String ref : s.refs()) {
                Table t = table(tables, ref);
                if (t != null) {
                    current = t;
                    mapped.add(new Mapped(ref, t.kind(), t.name(), null, t.note()));
                    used.add(t.name());
                }
            }
            for (String ref : s.refs()) {
                if (table(tables, ref) != null) continue;
                Mapped m = member(tables, current, ref);
                Table owner = m == null ? columnOwner(tables, current, ref) : null;
                if (owner != null)
                    notes.add(
                            "「"
                                    + ref
                                    + "」是 "
                                    + owner.name()
                                    + " 的列，但这张表的指标（Cube）没有按它的维度，问数时不能按它拆。");
                else if (m == null) notes.add("本知识库已发布的表里没有「" + ref + "」。");
                else {
                    mapped.add(m);
                    used.add(m.table());
                }
            }
            if (s.refs().isEmpty()) notes.add("这一步没有写对到的表、指标或维度：问数时由模型按表说明判断。");
            steps.add(
                    new StepResult(
                            s.number(),
                            s.text(),
                            List.copyOf(mapped),
                            List.copyOf(notes),
                            notes.isEmpty()));
        }
        if (playbook.steps().isEmpty()) findings.add("没有识别到步骤：在“步骤：”下按 1. 2. 3. 逐行写。");
        if (used.size() > 1)
            findings.add(
                    "步骤用到 "
                            + used.size()
                            + " 张表（"
                            + String.join("、", used)
                            + "）：各表分别取数，表之间只能按同一时间对比、说明同期关联，不能说成因果；同一个对象在不同表里的写法可能不同，以各表说明为准。");
        return new Result(playbook.title(), List.copyOf(steps), List.copyOf(findings));
    }

    /** The result as text for the model and the page. */
    public static String text(Result r) {
        StringBuilder out = new StringBuilder("## 平台核对（按已发布的表）\n\n");
        for (StepResult s : r.steps()) {
            out.append("- 第 ").append(s.number()).append(" 步：");
            if (s.mapped().isEmpty()) out.append("未对到");
            for (int i = 0; i < s.mapped().size(); i++) {
                Mapped m = s.mapped().get(i);
                if (i > 0) out.append("；");
                out.append(m.kind()).append(" ").append(m.name());
                if (m.label() != null && !m.label().isEmpty())
                    out.append("（").append(m.label()).append("）");
                if (!m.kind().equals("汇总指标表") && !m.kind().equals("对象统计表"))
                    out.append("，在 ").append(m.table());
                if (m.note() != null) out.append("。").append(m.note());
            }
            for (String f : s.findings()) out.append(" ⚠ ").append(f);
            out.append('\n');
        }
        for (String f : r.findings()) out.append("- ").append(f).append('\n');
        return out.toString();
    }

    private static Table table(List<Table> tables, String ref) {
        String key = ref.toLowerCase(Locale.ROOT);
        for (Table t : tables) if (t.aliases().contains(key)) return t;
        return null;
    }

    /** A measure or dimension, preferring the table the step named. */
    private static Mapped member(List<Table> tables, Table preferred, String ref) {
        List<Table> order = new ArrayList<>();
        if (preferred != null) order.add(preferred);
        for (Table t : tables) if (t != preferred) order.add(t);
        for (Table t : order) {
            if (t.measures().containsKey(ref))
                return new Mapped(ref, "指标", t.name(), t.measures().get(ref), null);
            if (t.dimensions().containsKey(ref))
                return new Mapped(
                        ref,
                        t.kind().equals("对象统计表") ? "列" : "维度",
                        t.name(),
                        t.dimensions().get(ref),
                        null);
            String measure = t.byColumn().get(MEASURE + ref.toLowerCase(Locale.ROOT));
            if (measure != null)
                return new Mapped(measure, "指标", t.name(), t.measures().get(measure), "即列 " + ref);
            String dim = t.byColumn().get(ref.toLowerCase(Locale.ROOT));
            if (dim != null)
                return new Mapped(dim, "维度", t.name(), t.dimensions().get(dim), "即列 " + ref);
        }
        return null;
    }

    /** The table whose model has this column although no dimension reads it. */
    private static Table columnOwner(List<Table> tables, Table preferred, String ref) {
        String key = ref.toLowerCase(Locale.ROOT);
        if (preferred != null && preferred.columns().contains(key)) return preferred;
        for (Table t : tables) if (t.columns().contains(key)) return t;
        return null;
    }

    static List<Table> tables(Path published) {
        List<Table> out = new ArrayList<>();
        if (published == null) return out;
        for (CaliberList list : CaliberCompiler.compiledLists(published)) {
            Set<String> aliases =
                    Set.of(
                            list.cubeName().toLowerCase(Locale.ROOT),
                            list.model().toLowerCase(Locale.ROOT),
                            list.viewName().toLowerCase(Locale.ROOT));
            Map<String, String> measures = new LinkedHashMap<>();
            Map<String, String> dimensions = new LinkedHashMap<>();
            Map<String, String> byColumn = new LinkedHashMap<>();
            members(
                    published.resolve("cubes/" + list.cubeName() + "/metadata.yml"),
                    measures,
                    dimensions,
                    byColumn);
            Set<String> columns = new LinkedHashSet<>();
            CaliberCompiler.ModelColumns model =
                    CaliberCompiler.modelColumns(published, list.model());
            if (model != null)
                model.types().keySet().forEach(c -> columns.add(c.toLowerCase(Locale.ROOT)));
            String note =
                    list.lookup() != null
                            ? "组合表：部分切片在某些维度上只有汇总值，拆不开时平台会说明，照实写明后跳过"
                            : "按口径取数：查询须按口径名筛选或分组";
            String period = period(published, list);
            if (period != null) note += "；" + period;
            out.add(
                    new Table(
                            list.cubeName(),
                            aliases,
                            "汇总指标表",
                            note,
                            measures,
                            dimensions,
                            byColumn,
                            columns));
        }
        for (DetailDeclaration d : DetailDeclaration.compiled(published).values()) {
            Map<String, String> columns = new LinkedHashMap<>();
            for (String c : d.columns()) columns.put(c, null);
            StringBuilder note = new StringBuilder("对象统计表：只用 run_sql 查它的查询入口");
            if (d.time() != null) note.append("，必须写 ").append(d.time().column()).append(" 的日期范围");
            if (!d.scope().isEmpty()) {
                List<String> scoped =
                        d.scope().stream().map(DetailDeclaration.Scope::column).toList();
                note.append("，必须筛选 ").append(String.join("、", scoped));
            }
            if (!d.nonAdditive().isEmpty())
                note.append("，").append(String.join("、", d.nonAdditive())).append(" 不可相加");
            out.add(
                    new Table(
                            d.entry(),
                            Set.of(
                                    d.entry().toLowerCase(Locale.ROOT),
                                    d.model().toLowerCase(Locale.ROOT)),
                            "对象统计表",
                            note.toString(),
                            Map.of(),
                            columns,
                            Map.of(),
                            Set.of()));
        }
        return out;
    }

    /** The sampled period of the table's name catalog; not a check of the data's coverage. */
    private static String period(Path published, CaliberList list) {
        try {
            for (Map.Entry<String, String> e : CaliberCompiler.lists(published).entrySet()) {
                CaliberList parsed = CaliberList.parse(e.getKey(), e.getValue()).list();
                if (parsed == null || !parsed.cubeName().equals(list.cubeName())) continue;
                RowCatalogs.Loaded loaded =
                        list.lookup() == null ? null : RowCatalogs.load(published, e.getKey());
                if (loaded == null || loaded.first() == null) return null;
                return "名称目录采样期 "
                        + loaded.first()
                        + (loaded.last() != null && !loaded.last().equals(loaded.first())
                                ? "～" + loaded.last()
                                : "")
                        + "（实际可查的日期以查询结果为准）";
            }
        } catch (RuntimeException e) {
            return null;
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private static void members(
            Path file,
            Map<String, String> measures,
            Map<String, String> dimensions,
            Map<String, String> byColumn) {
        if (!Files.isRegularFile(file)) return;
        Map<String, Object> cube;
        try {
            cube = YAML.readValue(file.toFile(), Map.class);
        } catch (IOException e) {
            return;
        }
        List<Map<String, Object>> ms = (List<Map<String, Object>>) cube.get("measures");
        put(measures, ms);
        // A measure that aggregates one column reads that column (the generated "MAX(col)").
        if (ms != null)
            for (Map<String, Object> m : ms) {
                if (m.get("name") == null || m.get("expression") == null) continue;
                Set<String> read = new LinkedHashSet<>();
                var agg = AGGREGATED.matcher(m.get("expression").toString());
                while (agg.find()) read.add(agg.group(1).toLowerCase(Locale.ROOT));
                if (read.size() == 1)
                    byColumn.putIfAbsent(
                            MEASURE + read.iterator().next(), m.get("name").toString());
            }
        List<Map<String, Object>> dims = (List<Map<String, Object>>) cube.get("dimensions");
        put(dimensions, dims);
        if (dims != null)
            for (Map<String, Object> d : dims)
                if (d.get("name") != null
                        && d.get("expression") != null
                        && d.get("expression").toString().strip().matches("[A-Za-z_][A-Za-z0-9_]*"))
                    byColumn.putIfAbsent(
                            d.get("expression").toString().strip().toLowerCase(Locale.ROOT),
                            d.get("name").toString());
    }

    private static void put(Map<String, String> out, List<Map<String, Object>> items) {
        if (items == null) return;
        for (Map<String, Object> m : items) {
            Object name = m.get("name");
            if (name == null) continue;
            String label = null;
            if (m.get("properties") instanceof Map<?, ?> props
                    && props.get("description") != null) {
                label = props.get("description").toString().strip();
                int cut = label.indexOf('。');
                if (cut > 0) label = label.substring(0, cut);
                if (label.length() > 40) label = label.substring(0, 40) + "…";
            }
            out.put(name.toString(), label);
        }
    }
}
