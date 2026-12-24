package io.agentscope.dataagent.dataset;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * spec172: the source tables a successful query of a caliber knowledge base read, derived from the
 * published snapshot only. A caliber Cube reads its list's model, a detail entry its declaration's
 * model, and the assessment Cube one model per assessed caliber. What cannot be told is left out.
 */
public final class QuerySources {
    private QuerySources() {}

    /**
     * One source table; {@code calibers} names the assessment rows read from it and is empty for
     * every other query.
     */
    public record Table(String schema, String table, List<String> calibers) {}

    /** The tables read, plus the assessment items filled in offline, which have no table. */
    public record Result(List<Table> tables, List<String> offline) {
        static final Result NONE = new Result(List.of(), List.of());

        public boolean empty() {
            return tables.isEmpty() && offline.isEmpty();
        }
    }

    /** {@code payload} is the result in compact form, columns and rows. */
    public static Result of(Path published, String tool, Map<String, Object> args, String payload) {
        if (published == null || args == null) return Result.NONE;
        if ("run_sql".equals(tool)) return details(published, CaliberList.text(args.get("sql")));
        if (!"query_cube".equals(tool)) return Result.NONE;
        if (CaliberQueryGate.assessmentCube(published, args.get("cube")))
            return assessment(published, args, payload);
        String cube = CaliberList.text(args.get("cube"));
        if (cube == null || !cube.matches("[A-Za-z0-9_]{1,128}")) return Result.NONE;
        Map<String, Object> meta =
                CaliberQueryGate.read(
                        published.resolve("cubes").resolve(cube).resolve("metadata.yml"));
        Map<String, Object> props = meta == null ? null : CaliberList.map(meta.get("properties"));
        String path =
                props == null ? null : CaliberList.text(props.get(CaliberCompiler.GENERATED_BY));
        CaliberList list = path == null ? null : CaliberQueryGate.list(published, path);
        return list == null
                ? Result.NONE
                : new Result(List.of(table(published, list.model(), List.of())), List.of());
    }

    private static Result details(Path published, String sql) {
        if (sql == null) return Result.NONE;
        Set<String> names = PublishedAssetWindows.names(sql);
        List<Table> tables = new ArrayList<>();
        for (DetailDeclaration d : DetailDeclaration.compiled(published).values())
            if (names.contains(d.entry().toLowerCase(java.util.Locale.ROOT)))
                tables.add(table(published, d.model(), List.of()));
        return new Result(List.copyOf(tables), List.of());
    }

    private record Item(
            String caliber, String owner, String item, String role, String main, String model) {}

    /**
     * The rows shown name their calibers. A count names none, so its items are those the filters
     * on owner, item, role and main leave; other filters only ever make the true set smaller.
     */
    private static Result assessment(Path published, Map<String, Object> args, String payload) {
        List<Item> items = items(published);
        List<String> filters = CaliberList.texts(args.get("filters"));
        Set<String> named = new LinkedHashSet<>(CaliberQueryGate.rowValues(payload, "caliber"));
        if (named.isEmpty()) named.addAll(CaliberQueryGate.values(filters, "caliber"));
        Map<String, List<String>> byModel = new LinkedHashMap<>();
        List<String> offline = new ArrayList<>();
        for (Item i : items) {
            boolean read =
                    named.isEmpty()
                            ? allows(filters, "owner", i.owner())
                                    && allows(filters, "item", i.item())
                                    && allows(filters, "item_role", i.role())
                                    && allows(filters, "main_group", i.main())
                            : named.contains(i.caliber());
            if (!read) continue;
            if (i.model() == null) offline.add(i.caliber());
            else byModel.computeIfAbsent(i.model(), k -> new ArrayList<>()).add(i.caliber());
        }
        List<Table> tables = new ArrayList<>();
        byModel.forEach((model, calibers) -> tables.add(table(published, model, calibers)));
        return new Result(List.copyOf(tables), List.copyOf(offline));
    }

    private static boolean allows(List<String> filters, String dimension, String value) {
        List<String> picked = CaliberQueryGate.values(filters, dimension);
        return picked.isEmpty() || picked.contains(value);
    }

    private static List<Item> items(Path published) {
        List<Item> out = new ArrayList<>();
        Path directory = published.resolve("calibers");
        if (!Files.isDirectory(directory)) return out;
        List<Path> files;
        try (Stream<Path> listed = Files.list(directory)) {
            files = listed.sorted().toList();
        } catch (IOException e) {
            return out;
        }
        for (Path file : files) {
            CaliberList list = CaliberQueryGate.list(published, "calibers/" + file.getFileName());
            if (list == null) continue;
            for (CaliberList.Caliber c : list.calibers())
                if (c.assess() != null)
                    out.add(
                            new Item(
                                    c.name(),
                                    c.assess().owner(),
                                    c.assess().item(),
                                    CaliberAssessment.roleText(c.assess().role()),
                                    c.assess().main() == null ? c.name() : c.assess().main(),
                                    list.model()));
            for (CaliberList.Offline o : list.offline())
                out.add(
                        new Item(
                                o.name(),
                                o.owner(),
                                o.item(),
                                CaliberAssessment.roleText(o.role()),
                                o.main() == null ? o.name() : o.main(),
                                null));
        }
        return out;
    }

    private static Table table(Path published, String model, List<String> calibers) {
        Map<String, Object> meta =
                model.matches("[\\p{L}\\p{N}_-]+")
                        ? CaliberQueryGate.read(
                                published.resolve("models").resolve(model).resolve("metadata.yml"))
                        : null;
        Map<String, Object> reference =
                meta == null ? null : CaliberList.map(meta.get("table_reference"));
        String table = reference == null ? null : CaliberList.text(reference.get("table"));
        String schema = reference == null ? null : CaliberList.text(reference.get("schema"));
        return new Table(schema, table == null ? model : table, List.copyOf(calibers));
    }
}
