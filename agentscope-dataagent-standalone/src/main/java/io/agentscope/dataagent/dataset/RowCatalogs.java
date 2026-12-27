package io.agentscope.dataagent.dataset;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.agentscope.dataagent.dataset.MdlTypes.MdlIssue;
import io.agentscope.dataagent.web.persistence.jpa.DatasetEntity;
import io.agentscope.dataagent.web.persistence.jpa.DatasetRepository;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;

/**
 * spec165: reads the tables answered by the user's words when the knowledge base is published, and
 * ships each one's name catalog next to its Cube. Only dimension values and which combinations
 * exist are kept; a number is always queried again.
 */
@Component
public class RowCatalogs {
    private static final ObjectMapper JSON = new ObjectMapper();
    static final String DIRECTORY = "name-catalogs";
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    /** A table beyond this is not a summary table and is not read whole. */
    static final int MAX_ROWS = 1_000_000;

    /** Share of combinations with clashing default numbers above which a column must be missing. */
    private static final double MAX_CONFLICTS = 0.05;

    /** A published catalog and the first and last period its rows cover. */
    public record Loaded(NameCatalog catalog, String first, String last) {}

    private record Cached(String stamp, Loaded loaded) {}

    private static final Map<Path, Cached> CACHE =
            new LinkedHashMap<>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<Path, Cached> eldest) {
                    return size() > 64;
                }
            };

    private final DatasetService datasets;
    private final DatasetRepository repository;

    public RowCatalogs(@Lazy DatasetService datasets, DatasetRepository repository) {
        this.datasets = datasets;
        this.repository = repository;
    }

    /**
     * Writes the catalog of every list with {@code lookup} of the project about to ship. An error
     * stops the release; the published version stays in use.
     */
    public List<MdlIssue> write(String groupId, Path project, Path target) {
        List<MdlIssue> issues = new ArrayList<>();
        for (Map.Entry<String, String> e : CaliberCompiler.lists(project).entrySet()) {
            CaliberCompiler.Compiled compiled =
                    CaliberCompiler.compile(project, e.getKey(), e.getValue());
            if (!compiled.ok() || compiled.list().lookup() == null) continue;
            CaliberList list = compiled.list();
            DatasetEntity table =
                    repository.findByGroupId(groupId).stream()
                            .filter(d -> list.model().equalsIgnoreCase(d.getTableName()))
                            .findFirst()
                            .orElse(null);
            if (table == null) {
                issues.add(issue("error", e.getKey() + "：找不到模型 " + list.model() + " 对应的数据表"));
                continue;
            }
            DimensionDictionary dict = DimensionDictionary.read(project, e.getKey());
            List<NameCatalog.Row> rows = read(table, list, dict);
            if (rows == null) {
                issues.add(issue("error", e.getKey() + "：读取数据表生成名称目录失败，请稍后重试"));
                continue;
            }
            if (rows.isEmpty()) {
                issues.add(
                        issue(
                                "error",
                                e.getKey()
                                        + (onePeriod(table, list)
                                                ? "：日表最近 7 天（从前天起）、月表最近 3 个月（从上个月起）都没有数据，无法生成名称目录"
                                                : "：数据表没有数据，无法生成名称目录")));
                continue;
            }
            NameCatalog catalog = catalog(list, dict, rows);
            List<MdlIssue> found = check(e.getKey(), list, dict, catalog);
            issues.addAll(found);
            if (found.stream().anyMatch(i -> "error".equals(i.severity()))) continue;
            store(target, e.getKey(), catalog, rows);
        }
        issues.addAll(writeDetails(groupId, project, target));
        writeValues(groupId, project, target);
        return issues;
    }

    /**
     * spec181: ships the sampled values of every table read by SQL. Tables with a caliber list or
     * a declaration have their own catalog; columns the model leaves out are not shipped.
     */
    private void writeValues(String groupId, Path project, Path target) {
        Set<String> governed = CaliberCompiler.governedModels(project);
        Map<String, String> models = new LinkedHashMap<>();
        CaliberService.datasetMapping(project.resolveSibling("workspace"))
                .forEach((model, id) -> models.put(id, model));
        CaliberService.datasetMapping(project).forEach((model, id) -> models.put(id, model));
        for (DatasetEntity d : repository.findByGroupId(groupId)) {
            String model = models.getOrDefault(d.getId(), d.getTableName());
            if (model == null || governed.contains(model.toLowerCase(java.util.Locale.ROOT)))
                continue;
            DatasetSampling.Summary sample = DatasetSampling.decode(d.getSampleSummaryJson());
            CaliberCompiler.ModelColumns columns = CaliberCompiler.modelColumns(project, model);
            if (sample == null || columns == null) continue;
            // An uploaded table cannot be sampled again, and reading it here is cheap.
            ColumnValues read =
                    sample.values() == null && !"datasource".equals(d.getOrigin())
                            ? datasets.columnValues(d, sample)
                            : sample.values();
            if (read == null) continue;
            ColumnValues values = read.only(columns.types().keySet());
            if (!values.isEmpty()) ColumnValues.store(target, model, values);
        }
    }

    /**
     * Reads the values of every object statistics table. They only help write conditions, so a
     * table that cannot be read ships without them and is reported.
     */
    private List<MdlIssue> writeDetails(String groupId, Path project, Path target) {
        List<MdlIssue> issues = new ArrayList<>();
        for (Map.Entry<String, DetailDeclaration> e :
                DetailDeclaration.compiled(project).entrySet()) {
            DetailDeclaration d = e.getValue();
            DatasetEntity table =
                    repository.findByGroupId(groupId).stream()
                            .filter(t -> d.model().equalsIgnoreCase(t.getTableName()))
                            .findFirst()
                            .orElse(null);
            CaliberCompiler.ModelColumns model = CaliberCompiler.modelColumns(project, d.model());
            // spec180: the type is decided by the data the release will query.
            if (table != null && !TableMix.kept(project.resolveSibling("workspace"), d.model())) {
                TableMix mix =
                        datasets.tableMix(
                                table,
                                new CaliberList.Time(
                                        d.time().column(),
                                        "yyyymm".equals(d.time().format()) ? "month" : "day",
                                        d.time().format()),
                                d.fixed());
                if (mix != null && mix.isMixed()) {
                    issues.add(
                            issue(
                                    "error",
                                    e.getKey()
                                            + "：同一列里既有汇总值又有明细："
                                            + mix.describe()
                                            + "，不能按对象统计表查询。请在口径页点“改为组合表”，或点“保持现状”后再发布"));
                    continue;
                }
            }
            List<String> columns =
                    model == null ? List.of() : DetailValues.textColumns(d, model.types());
            if (columns.isEmpty()) continue;
            DetailValues values =
                    table == null
                            ? null
                            : datasets.detailValues(table, d, columns, LocalDate.now(ZONE));
            if (values == null || values.period() == null)
                issues.add(
                        issue(
                                "warning",
                                e.getKey()
                                        + (values == null
                                                ? "：读取取值失败，问数时看不到各列实际取值，可稍后重新发布"
                                                : "：日表最近 7 天（从前天起）、月表最近 3"
                                                        + " 个月（从上个月起）都没有数据，问数时看不到各列实际取值")));
            else DetailValues.store(target, e.getKey(), values);
        }
        return issues;
    }

    static void store(
            Path target, String listPath, NameCatalog catalog, List<NameCatalog.Row> rows) {
        ObjectNode out = catalog.toJson(JSON);
        TreeSet<String> periods = new TreeSet<>();
        rows.forEach(r -> periods.add(r.period()));
        out.put("first", periods.first()).put("last", periods.last());
        try {
            Path file = file(target, listPath);
            Files.createDirectories(file.getParent());
            JSON.writeValue(file.toFile(), out);
        } catch (IOException ex) {
            throw new DatasetException("写入名称目录失败：" + ex.getMessage(), ex);
        }
    }

    /** A large external table gives its names from one period unless a person asks for all. */
    private static boolean onePeriod(DatasetEntity table, CaliberList list) {
        return "datasource".equals(table.getOrigin())
                && !CaliberList.Lookup.FULL.equals(list.lookup().read());
    }

    private List<NameCatalog.Row> read(
            DatasetEntity table, CaliberList list, DimensionDictionary dict) {
        List<String> columns = new ArrayList<>();
        columns.add(list.scenario().time().column());
        List<CaliberRows.Dimension> dimensions = CaliberRows.dimensions(list, dict);
        dimensions.forEach(d -> columns.add(d.column()));
        list.scenario().measures().forEach(m -> columns.add(m.column()));
        Map<String, String> fixed = list.scenario().fixedScope();
        List<List<String>> rows =
                onePeriod(table, list)
                        ? datasets.recentRows(
                                table,
                                columns,
                                fixed,
                                list.scenario().time(),
                                LocalDate.now(ZONE),
                                MAX_ROWS)
                        : datasets.rows(table, columns, fixed, MAX_ROWS);
        if (rows == null) return null;
        List<NameCatalog.Row> out = new ArrayList<>(rows.size());
        for (List<String> r : rows)
            if (r.get(0) != null)
                out.add(
                        new NameCatalog.Row(
                                r.get(0),
                                r.subList(1, 1 + dimensions.size()),
                                r.subList(1 + dimensions.size(), r.size())));
        return out;
    }

    static NameCatalog catalog(
            CaliberList list, DimensionDictionary dict, List<NameCatalog.Row> rows) {
        List<String> names = new ArrayList<>();
        Map<String, Set<String>> totals = new LinkedHashMap<>();
        for (CaliberRows.Dimension d : CaliberRows.dimensions(list, dict)) {
            names.add(d.column());
            totals.put(d.column(), d.totals());
        }
        return NameCatalog.of(
                new NameCatalog.Shape(
                        names,
                        totals,
                        list.scenario().measures().stream()
                                .map(CaliberList.Measure::column)
                                .toList()),
                rows);
    }

    /** What a person has to know or fix before questions are answered from the catalog. */
    static List<MdlIssue> check(
            String path, CaliberList list, DimensionDictionary dict, NameCatalog catalog) {
        List<MdlIssue> out = new ArrayList<>();
        CaliberList.Measure primary = list.scenario().defaultMeasure();
        String main = (primary == null ? list.scenario().measures().get(0) : primary).column();
        Set<NameCatalog.Cell> clashing = new LinkedHashSet<>();
        Set<NameCatalog.Cell> minor = new LinkedHashSet<>();
        for (NameCatalog.Conflict c : catalog.conflicts())
            (c.measure().equals(main) ? clashing : minor).add(c.cell());
        if (clashing.size() > catalog.size() * MAX_CONFLICTS)
            out.add(
                    issue(
                            "error",
                            path
                                    + "："
                                    + clashing.size()
                                    + " 个组合在同一账期有多个不同的数，多半有维度列没登记为条件或统计范围。例如："
                                    + label(list, dict, clashing.iterator().next())));
        else {
            clashing.addAll(minor);
            if (!clashing.isEmpty())
                out.add(
                        issue(
                                "warning",
                                path
                                        + "："
                                        + clashing.size()
                                        + " 个组合在同一账期有多个不同的数，问到时不给数。例如："
                                        + label(list, dict, clashing.iterator().next())));
        }
        for (CaliberList.Caliber c : list.calibers()) {
            if (list.wholeTable()) break;
            NameCatalog.Location l =
                    catalog.locate(CaliberRows.pins(list, dict, c), list.lookup().defaults());
            if (l.kind() != NameCatalog.Kind.ONE)
                out.add(
                        issue(
                                "warning",
                                path
                                        + "：口径「"
                                        + c.name()
                                        + (l.kind() == NameCatalog.Kind.NONE
                                                ? "」在表里没有对应的行，问到时说明没有"
                                                : "」对应多处，问到时逐个列出")));
            else if (!sameRow(list, c, l.cells().get(0), catalog))
                out.add(
                        issue(
                                "error",
                                path
                                        + "：口径「"
                                        + c.name()
                                        + "」按原词会取到另一行（"
                                        + label(list, dict, l.cells().get(0))
                                        + "），请核对口径条件"));
        }
        List<String> names =
                catalog.ambiguities(list.lookup().defaults()).stream()
                        .map(NameCatalog.Ambiguity::name)
                        .toList();
        if (!names.isEmpty())
            out.add(
                    issue(
                            "warning",
                            path
                                    + "：这些名称在表里有多处，问到时会全部列出；要指定默认含义请登记业务叫法："
                                    + String.join("、", names)));
        return out;
    }

    /** Whether the located row meets every condition the caliber writes, summary values too. */
    private static boolean sameRow(
            CaliberList list, CaliberList.Caliber c, NameCatalog.Cell cell, NameCatalog catalog) {
        for (Map.Entry<String, List<String>> w : c.where().entrySet()) {
            if (w.getValue().contains(list.unrestricted())) continue;
            if (catalog.written(cell, w.getKey()).stream().noneMatch(w.getValue()::contains))
                return false;
        }
        return true;
    }

    /** A combination in business words: the columns it sets; the rest are summaries. */
    static String label(CaliberList list, DimensionDictionary dict, NameCatalog.Cell cell) {
        List<String> parts = new ArrayList<>();
        for (CaliberRows.Dimension d : CaliberRows.dimensions(list, dict)) {
            String v = cell.value(d.column());
            if (v != null) parts.add(d.label() + "=" + (v.isEmpty() ? "（空）" : v));
        }
        return parts.isEmpty() ? "各维度均为汇总" : String.join("，", parts) + "，其余为汇总";
    }

    private static Path file(Path root, String listPath) {
        String name = listPath.substring(listPath.lastIndexOf('/') + 1).replace(".yml", ".json");
        return root.resolve(DIRECTORY).resolve(name);
    }

    /** The published catalog of a list, or null when the release has none. */
    static Loaded load(Path published, String listPath) {
        Path file = file(published, listPath).toAbsolutePath().normalize();
        try {
            if (!Files.isRegularFile(file)) return null;
            String stamp = Files.getLastModifiedTime(file).toMillis() + ":" + Files.size(file);
            synchronized (CACHE) {
                Cached c = CACHE.get(file);
                if (c != null && c.stamp().equals(stamp)) return c.loaded();
            }
            var in = JSON.readTree(file.toFile());
            Loaded loaded =
                    new Loaded(
                            NameCatalog.fromJson(in),
                            in.path("first").asText(),
                            in.path("last").asText());
            synchronized (CACHE) {
                CACHE.put(file, new Cached(stamp, loaded));
            }
            return loaded;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static MdlIssue issue(String level, String message) {
        return new MdlIssue(level, message, "name-catalog");
    }
}
