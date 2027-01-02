package io.agentscope.dataagent.dataset.dataease;

import com.fasterxml.jackson.databind.JsonNode;
import io.agentscope.dataagent.dataset.DatasetException;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * Sets of chart colours that go with every look of a page. Neighbours stay apart for people who
 * cannot tell red from green, on a white card as well as on a dark one.
 */
enum DataEasePalette {
    /** The colours that belong to the look itself. */
    FOLLOW("follow", "跟随外观", null, null),
    FOREST(
            "forest",
            "森林",
            List.of("#1E8E6A", "#E0A030", "#3E7CC9", "#C2553A", "#8AA32E", "#7B5EA7"),
            List.of("#1E8E6A", "#C98F22", "#3E7CC9", "#C2553A", "#8AA32E", "#8A6DB8")),
    WARM(
            "warm",
            "暖阳",
            List.of("#D9622B", "#3F7FBF", "#D9A21B", "#9A4F8F", "#3E9C7A", "#7A66C9"),
            List.of("#D9622B", "#4A8AC9", "#C08D14", "#B05FA4", "#3E9C7A", "#8673D6")),
    VIOLET(
            "violet",
            "紫韵",
            List.of("#7A4FC9", "#1FA39A", "#E08A2E", "#C94F86", "#4C86D9", "#8C9A2E"),
            List.of("#8D66DB", "#1FA39A", "#CF7D22", "#CE5A8F", "#4C86D9", "#8C9A2E"));

    private static final int COLORS = 9;

    /** Colours closer than this in red, green and blue together look the same in a chart. */
    private static final int APART = 90;

    private final String id;
    private final String label;
    private final List<String> light;
    private final List<String> dark;

    DataEasePalette(String id, String label, List<String> light, List<String> dark) {
        this.id = id;
        this.label = label;
        this.light = light;
        this.dark = dark;
    }

    String id() {
        return id;
    }

    String label() {
        return label;
    }

    /** As many colours as a look has of its own; the last ones are only for charts of many parts. */
    List<String> colors(DataEaseTheme look) {
        if (light == null) return look.palette();
        List<String> out = new ArrayList<>(look == DataEaseTheme.DARK ? dark : light);
        for (String more : look.palette())
            if (out.size() < COLORS && out.stream().allMatch(c -> apart(c, more))) out.add(more);
        for (String more : look.palette())
            if (out.size() < COLORS && !out.contains(more)) out.add(more);
        return List.copyOf(out);
    }

    private static boolean apart(String a, String b) {
        int[] x = DataEaseTheme.rgb(a);
        int[] y = DataEaseTheme.rgb(b);
        return Math.abs(x[0] - y[0]) + Math.abs(x[1] - y[1]) + Math.abs(x[2] - y[2]) >= APART;
    }

    /** By id or by its Chinese name; null for anything else. */
    static DataEasePalette known(String wanted) {
        String w = wanted == null ? "" : wanted.trim().replaceAll("(配色|色系)$", "");
        return Stream.of(values())
                .filter(p -> p.id.equalsIgnoreCase(w) || p.label.equals(w))
                .findFirst()
                .orElse(null);
    }

    /** The one asked for; the look's own when nothing is asked for. */
    static DataEasePalette named(String wanted) {
        if (wanted == null || wanted.isBlank()) return FOLLOW;
        DataEasePalette p = known(wanted);
        if (p != null) return p;
        throw new DatasetException("没有配色「" + wanted.trim() + "」，palette 可选：" + choices(), 400);
    }

    static String choices() {
        return String.join("、", Stream.of(values()).map(p -> p.id + "（" + p.label + "）").toList());
    }

    /** The set a list of colours was made from; the look's own when it is none of these. */
    static DataEasePalette of(JsonNode colors) {
        for (DataEasePalette p : values())
            if (p.light != null && (starts(colors, p.light) || starts(colors, p.dark))) return p;
        return FOLLOW;
    }

    private static boolean starts(JsonNode colors, List<String> with) {
        if (colors == null || colors.size() < with.size()) return false;
        for (int i = 0; i < with.size(); i++)
            if (!java.util.Arrays.equals(
                    DataEaseTheme.rgb(with.get(i)), DataEaseTheme.rgb(colors.get(i).asText())))
                return false;
        return true;
    }
}
