package io.agentscope.dataagent.dataset;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * The values an object statistics table really holds, read from one period when the knowledge
 * base is published (the same period rule as a combination table's name catalog) and shown by
 * {@code open_table}, so a query writes stored values instead of the user's wording.
 *
 * @param period the period read, as the time column stores it
 * @param columns the columns listed, in declaration order
 * @param rows the combinations of {@code columns} that exist in that period
 * @param wide columns with too many values to list, e.g. program names
 */
record DetailValues(
        String period, List<String> columns, List<List<String>> rows, List<String> wide) {
    private static final ObjectMapper JSON = new ObjectMapper();

    /** A column with more values than this is named, not listed. */
    static final int MAX_VALUES = 100;

    /** Beyond this many combinations each column is listed on its own. */
    static final int MAX_ROWS = 2_000;

    /** Groups shown one by one; more groups fall back to one list per column. */
    private static final int MAX_GROUPS = 20;

    /** Text columns a query may filter on: not the time column and not a measure. */
    static List<String> textColumns(DetailDeclaration d, Map<String, String> types) {
        List<String> out = new ArrayList<>();
        for (String c : d.columns()) {
            if (c.equalsIgnoreCase(d.time().column())
                    || d.nonAdditive().stream().anyMatch(c::equalsIgnoreCase)) continue;
            String type = types.getOrDefault(c.toLowerCase(Locale.ROOT), "");
            if (type.toUpperCase(Locale.ROOT).matches(".*(CHAR|TEXT|STRING).*")) out.add(c);
        }
        return out;
    }

    static void store(Path target, String declaration, DetailValues values) {
        try {
            Path file = file(target, declaration);
            Files.createDirectories(file.getParent());
            JSON.writeValue(file.toFile(), values);
        } catch (IOException e) {
            throw new DatasetException("写入对象统计表取值失败：" + e.getMessage(), e);
        }
    }

    /** The published values of a declaration, or null when the release has none. */
    static DetailValues load(Path published, String declaration) {
        Path file = file(published, declaration);
        if (!Files.isRegularFile(file)) return null;
        try {
            return JSON.readValue(file.toFile(), DetailValues.class);
        } catch (IOException e) {
            return null;
        }
    }

    /** List names never contain a dot, so this cannot collide with a name catalog. */
    private static Path file(Path root, String declaration) {
        String name = declaration.substring(declaration.lastIndexOf('/') + 1);
        return root.resolve(RowCatalogs.DIRECTORY)
                .resolve("detail." + name.replace(".yml", ".json"));
    }

    /** The section of the table card, grouped by the first column every query must name. */
    String render(DetailDeclaration d) {
        StringBuilder out = new StringBuilder("\n## 各列实际取值\n\n");
        out.append("平台读自 ").append(period).append(" 这一期。条件必须写下面的原值；");
        out.append("用户的简称、别称或错字先换成含义对应的原值并在回答中说明，拿不准时先问。");
        out.append("这里没有的取值，不要直接说没有数据，先查所问账期有哪些取值。\n\n");
        int group = groupColumn(d);
        Map<String, List<List<String>>> groups = new TreeMap<>();
        if (group >= 0)
            for (List<String> r : rows)
                groups.computeIfAbsent(r.get(group), k -> new ArrayList<>()).add(r);
        if (groups.size() > 1 && groups.size() <= MAX_GROUPS)
            groups.forEach(
                    (value, own) -> {
                        out.append("- ").append(columns.get(group)).append(" = ").append(value);
                        for (int i = 0; i < columns.size(); i++)
                            if (i != group)
                                out.append("；")
                                        .append(columns.get(i))
                                        .append("：")
                                        .append(list(own, i));
                        out.append('\n');
                    });
        else
            for (int i = 0; i < columns.size(); i++)
                out.append("- ")
                        .append(columns.get(i))
                        .append("：")
                        .append(list(rows, i))
                        .append('\n');
        if (!wide.isEmpty())
            out.append("- ")
                    .append(String.join("、", wide))
                    .append("：取值很多，不逐个列出，按用户说的名称模糊匹配后再确认原值\n");
        return out.toString();
    }

    private int groupColumn(DetailDeclaration d) {
        if (columns.size() < 2) return -1;
        for (DetailDeclaration.Scope s : d.scope())
            for (int i = 0; i < columns.size(); i++)
                if (columns.get(i).equalsIgnoreCase(s.column())) return i;
        return -1;
    }

    private static String list(List<List<String>> rows, int column) {
        Set<String> values = new LinkedHashSet<>();
        for (List<String> r : rows) values.add(r.get(column));
        return String.join("、", values);
    }

    /** One order whatever order the database returned. */
    static List<List<String>> sorted(List<List<String>> rows) {
        Map<String, List<String>> out = new TreeMap<>();
        for (List<String> r : rows) out.put(String.join("\u0001", r), r);
        return List.copyOf(out.values());
    }
}
