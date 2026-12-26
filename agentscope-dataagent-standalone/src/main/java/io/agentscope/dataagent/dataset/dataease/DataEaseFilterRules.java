package io.agentscope.dataagent.dataset.dataease;

import com.fasterxml.jackson.databind.JsonNode;
import io.agentscope.dataagent.dataset.DatasetException;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Filter;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Measure;
import io.agentscope.dataagent.dataset.dataease.DataEaseOutliner.Data;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Conditions of one chart: a value has to be in the data, or the chart would silently be empty. A
 * short or slightly different word is replaced by the value it can only mean; anything else is
 * refused with what there is to choose from.
 */
final class DataEaseFilterRules {
    private static final int VALUES = 50;
    private static final int SHOWN = 12;

    private static final Map<String, String> OPS =
            Map.ofEntries(
                    Map.entry("=", "in"),
                    Map.entry("==", "in"),
                    Map.entry("eq", "in"),
                    Map.entry("!=", "not_in"),
                    Map.entry("<>", "not_in"),
                    Map.entry("not_eq", "not_in"),
                    Map.entry("neq", "not_in"),
                    Map.entry("like", "contains"),
                    Map.entry("not_like", "not_contains"),
                    Map.entry("not_null", "not_empty"),
                    Map.entry(">", "gt"),
                    Map.entry(">=", "ge"),
                    Map.entry("gte", "ge"),
                    Map.entry("<", "lt"),
                    Map.entry("<=", "le"),
                    Map.entry("lte", "le"));

    private final Data data;
    private final Consumer<String> notes;
    private final boolean typed;

    /**
     * @param typed whether people chose the values themselves: they may know one that is neither in
     *     the sample nor in the last thirty days, which the assistant could only make up
     */
    DataEaseFilterRules(Data data, Consumer<String> notes, boolean typed) {
        this.data = data;
        this.notes = notes;
        this.typed = typed;
    }

    static boolean dated(List<Filter> filters) {
        return filters.stream().anyMatch(f -> DataEaseChartFilter.RECENT.equals(f.op()));
    }

    /** The conditions that are not about time. */
    static List<Filter> undated(List<Filter> filters) {
        return filters.stream().filter(f -> !DataEaseChartFilter.RECENT.equals(f.op())).toList();
    }

    /** How many values of a field are left by the conditions; null when they do not say. */
    static Integer left(List<Filter> filters, String field) {
        for (Filter f : filters)
            if (f.field().equals(field) && DataEaseChartFilter.IN.equals(f.op()))
                return f.values().size();
        return null;
    }

    /** Stands for values about people that the assistant does not get to see. */
    static final String HIDDEN = "***";

    /** Conditions as the assistant may see them. */
    static List<Filter> hidden(List<Filter> filters) {
        return filters.stream()
                .map(
                        f ->
                                DataEaseFieldRules.person(f.field()) && !f.values().isEmpty()
                                        ? new Filter(f.field(), f.op(), List.of(HIDDEN))
                                        : f)
                .toList();
    }

    /**
     * @param had the chart's conditions so far, for those the assistant can only point at
     */
    List<Filter> settle(List<Filter> wanted, List<Filter> had) {
        List<Filter> out = new ArrayList<>();
        for (Filter f : wanted) {
            if (f == null) continue;
            if (f.field() != null && f.values() != null && f.values().contains(HIDDEN)) {
                String field = f.field().trim();
                Filter same =
                        had.stream().filter(h -> h.field().equals(field)).findFirst().orElse(null);
                if (same == null)
                    throw new DatasetException("「" + field + "」要写具体的取值，不能写 " + HIDDEN, 400);
                if (!out.contains(same)) out.add(same);
                continue;
            }
            Filter now = settle(f);
            if (!out.contains(now)) out.add(now);
        }
        return List.copyOf(out);
    }

    private Filter settle(Filter f) {
        if (f.field() == null || f.field().isBlank())
            throw new DatasetException("filter 的每个条件都要写 field", 400);
        JsonNode field = field(f.field().trim());
        String name = field.path("name").asText();
        String op = f.op() == null || f.op().isBlank() ? "in" : f.op().trim();
        op = op.toLowerCase(Locale.ROOT).replace(' ', '_');
        op = OPS.getOrDefault(op, op);
        Set<String> values = new LinkedHashSet<>();
        if (f.values() != null)
            for (String v : f.values()) if (v != null && !v.isBlank()) values.add(v.trim());
        boolean dated = DataEaseChartFilter.dated(field);
        boolean numeric = DataEaseChartFilter.numeric(field);
        if (field.path("agg").asBoolean(false))
            throw new DatasetException("「" + name + "」是算好的统计值，不能作筛选条件；" + FIRST, 400);
        if (dated
                && !List.of(DataEaseChartFilter.NOT_EMPTY, DataEaseChartFilter.RECENT).contains(op))
            throw new DatasetException(
                    DataEaseChartFilter.DAYS_ONLY
                            + "：写 {\"field\":\""
                            + name
                            + "\",\"op\":\"recent\",\"values\":[\"7\"]}",
                    400);
        switch (op) {
            case DataEaseChartFilter.NOT_EMPTY -> {
                return new Filter(name, op, List.of());
            }
            case DataEaseChartFilter.IN, DataEaseChartFilter.NOT_IN -> {
                if (values.isEmpty())
                    throw new DatasetException("「" + name + "」的条件没有写取值 values", 400);
                if (values.size() > VALUES)
                    throw new DatasetException("「" + name + "」最多选 " + VALUES + " 个取值", 400);
            }
            case DataEaseChartFilter.CONTAINS, DataEaseChartFilter.NOT_CONTAINS -> {
                if (numeric) throw new DatasetException("「" + name + "」不是文本字段，不能用 " + op, 400);
                one(name, values);
                return new Filter(name, op, List.copyOf(values));
            }
            case DataEaseChartFilter.RECENT -> {
                if (!dated) throw new DatasetException("「" + name + "」不是日期字段，不能用 recent", 400);
                var date = data.profile().date(name);
                if (date != null && date.monthly())
                    throw new DatasetException(
                            "「" + data.name() + "」每月只有一条数据，不能只看近 7 天或近 30 天，请显示全部月份", 400);
                return new Filter(name, op, List.of(days(values)));
            }
            case "gt", "ge", "lt", "le" -> {
                if (!numeric)
                    throw new DatasetException("「" + name + "」是文本字段，不能比较大小，只能选取值（in）", 400);
                one(name, values);
            }
            default ->
                    throw new DatasetException(
                            "filter 的 op 只能是 in、not_in、contains、not_contains、not_empty，"
                                    + "数字还可以用 gt、ge、lt、le，日期用 recent",
                            400);
        }
        List<String> out = new ArrayList<>();
        for (String v : values) out.add(numeric ? number(name, v) : v);
        if (!numeric) out = known(name, out);
        return new Filter(name, op, List.copyOf(out));
    }

    private static final String FIRST = "条件只能按每一行数据原有的字段筛，不能按统计结果筛，要看最高的几个请用 limit";

    private JsonNode field(String wanted) {
        Map<String, JsonNode> own = data.byName();
        JsonNode f = own.get(wanted);
        if (f == null || f.path("id").asText().equals("-1")) {
            if (f != null || wanted.equals("记录数"))
                throw new DatasetException("「" + wanted + "」是统计出来的条数，不能作筛选条件；" + FIRST, 400);
            f = DataEaseCanvasBuilder.field(own, wanted);
        }
        // Counting copies hold the same values as the field they were made from.
        JsonNode original =
                wanted.endsWith("_copy") ? own.get(wanted.replaceAll("_copy$", "")) : null;
        return original == null ? f : original;
    }

    private static void one(String name, Set<String> values) {
        if (values.size() != 1) throw new DatasetException("「" + name + "」的这个条件须且只能写 1 个值", 400);
    }

    private static String number(String name, String value) {
        try {
            return new BigDecimal(value.replace(",", "")).toPlainString();
        } catch (NumberFormatException e) {
            throw new DatasetException("「" + name + "」是数字字段，「" + value + "」不是数字", 400);
        }
    }

    private static String days(Set<String> values) {
        String said = String.join("", values).replaceAll("(?i)[近天日\\s]|days?", "");
        if (DataEaseChartFilter.DAYS.stream().noneMatch(n -> String.valueOf(n).equals(said)))
            throw new DatasetException(
                    DataEaseChartFilter.DAYS_ONLY + "，values 只能写 [\"7\"] 或 [\"30\"]", 400);
        return said;
    }

    /** Values as they are in the data. */
    private List<String> known(String name, List<String> wanted) {
        List<String> found = data.values() == null ? null : data.values().of(name);
        if (found == null) return wanted;
        boolean person = DataEaseFieldRules.person(name);
        List<String> out = new ArrayList<>();
        for (String v : wanted) {
            Set<String> all = new LinkedHashSet<>(found);
            boolean known = true;
            if (!all.contains(v)) {
                List<String> more = data.values().like(name, v);
                if (more == null) known = false;
                else all.addAll(more);
            }
            String real = all.contains(v) ? v : meant(v, List.copyOf(all));
            if (real == null || person && !real.equals(v)) {
                if (known && !typed) throw unknown(name, v, found, person);
                notes.accept("没能确认「" + name + "」里有没有「" + v + "」，请看一下图上有没有数据");
                out.add(v);
                continue;
            }
            if (!real.equals(v)) notes.accept("「" + name + "」里没有「" + v + "」，按「" + real + "」筛选");
            if (!out.contains(real)) out.add(real);
        }
        return out;
    }

    private static DatasetException unknown(
            String name, String value, List<String> found, boolean person) {
        String why = "近 30 天的「" + name + "」里没有「" + value + "」";
        // The assistant may filter by a person somebody named, but does not get to see others.
        if (person) return new DatasetException(why + "，请核对后再试", 400);
        List<String> near =
                found.size() <= SHOWN ? found : DataEaseCanvasBuilder.nearest(value, found);
        if (near.isEmpty()) near = found.stream().limit(SHOWN).toList();
        return new DatasetException(
                why
                        + (found.size() <= SHOWN ? "，近期有的是：" : "，相近的有：")
                        + String.join("、", near)
                        + "；确实要用这个取值时，请用户在这张图的“只看”里自己填",
                400);
    }

    /** The only value a word can stand for, null when there is none or more than one. */
    private static String meant(String wanted, List<String> all) {
        String w = plain(wanted);
        List<String> same = all.stream().filter(v -> plain(v).equals(w)).toList();
        if (same.size() == 1) return same.get(0);
        if (w.length() < 2) return null;
        List<String> longer = all.stream().filter(v -> plain(v).contains(w)).toList();
        if (longer.size() == 1) return longer.get(0);
        if (!longer.isEmpty()) return null;
        List<String> shorter =
                all.stream().filter(v -> plain(v).length() >= 2 && w.contains(plain(v))).toList();
        return shorter.size() == 1 ? shorter.get(0) : null;
    }

    private static String plain(String value) {
        return value.replaceAll("[\\s　]+", "").toLowerCase(Locale.ROOT);
    }

    /** Looks up what a dataset's fields hold. */
    interface Values {
        /**
         * Those of the last thirty days and of the sample, the usual ones first; there may always
         * be others. Null when they could not be read.
         */
        List<String> of(String field);

        /** Values that contain a text; null when they could not be read. */
        List<String> like(String field, String text);

        /** The groups a measure is largest for, largest first; null when they could not be read. */
        List<String> top(String field, Measure by, List<Filter> filter, int count);
    }
}
