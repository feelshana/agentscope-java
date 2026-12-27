package io.agentscope.dataagent.dataset;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * spec181: the tables of a large ordinary knowledge base in a few lines each, instead of the
 * whole compiled MDL on every turn. Columns are read with the official {@code describe_model}.
 */
public final class ModelDirectory {
    private static final ObjectMapper YAML = new ObjectMapper(new YAMLFactory());

    /** Up to this many tables the whole MDL is attached, as the official workflow expects. */
    static final int WHOLE = 8;

    /** Column labels shown per table, enough to tell what it holds. */
    private static final int LABELS = 12;

    private ModelDirectory() {}

    /** The directory, or null when the knowledge base is small enough to be shown whole. */
    public static String describe(Path published) {
        Path models = published == null ? null : published.resolve("models");
        if (models == null || !Files.isDirectory(models)) return null;
        List<Path> files;
        try (Stream<Path> dirs = Files.list(models)) {
            files =
                    dirs.map(d -> d.resolve("metadata.yml"))
                            .filter(Files::isRegularFile)
                            .sorted()
                            .toList();
        } catch (IOException e) {
            throw new DatasetException("读取表目录失败：" + e.getMessage(), e);
        }
        if (files.size() <= WHOLE) return null;
        StringBuilder out =
                new StringBuilder(
                        """

                        # 表目录

                        本知识库表较多，这里只列每张表是什么、有哪些字段，代替 wren://mdl 全文。先据此选表，再用 describe_model 读选中表的完整字段、类型和取值；Cube 用 list_cubes、describe_cube，View 用 get_mdl。
                        """);
        for (Path f : files) {
            Map<String, Object> model = read(f);
            out.append("\n## ").append(model.get("name")).append('\n');
            String about = property(model, "description");
            if (about != null) out.append(about.replaceAll("\\s+", " ")).append('\n');
            List<String> labels = new ArrayList<>();
            int columns = 0;
            if (model.get("columns") instanceof List<?> list)
                for (Object c : list) {
                    columns++;
                    if (!(c instanceof Map<?, ?> column) || labels.size() >= LABELS) continue;
                    String label = property(column, "displayName");
                    labels.add(label == null ? String.valueOf(column.get("name")) : label);
                }
            out.append("- 字段：").append(String.join("、", labels));
            if (columns > labels.size()) out.append(" 等 ").append(columns).append(" 个");
            out.append('\n');
        }
        Object relations =
                Files.isRegularFile(published.resolve("relationships.yml"))
                        ? read(published.resolve("relationships.yml")).get("relationships")
                        : null;
        if (relations instanceof List<?> list && !list.isEmpty()) {
            out.append("\n## 表间关系\n");
            for (Object r : list)
                if (r instanceof Map<?, ?> relation)
                    out.append("- ")
                            .append(relation.get("join_type"))
                            .append("：")
                            .append(relation.get("condition"))
                            .append('\n');
        }
        return out.toString();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> read(Path file) {
        try {
            Map<String, Object> out = YAML.readValue(file.toFile(), Map.class);
            return out == null ? Map.of() : out;
        } catch (IOException e) {
            throw new DatasetException("读取表目录失败：" + e.getMessage(), e);
        }
    }

    private static String property(Map<?, ?> node, String name) {
        Object value = node.get("properties") instanceof Map<?, ?> p ? p.get(name) : null;
        return value == null || value.toString().isBlank() ? null : value.toString().strip();
    }
}
