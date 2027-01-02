package io.agentscope.dataagent.dataset.dataease;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.agentscope.dataagent.dataset.DatasetException;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Axis;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Measure;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Reading;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Target;
import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * What helps people to read a chart: bounds of the value axis, marks on the highest and the lowest
 * point, lines at an average or a target. DataEase draws whatever it is told, also a scale that
 * makes bars vanish, so everything is checked against the chart's present numbers first. All of it
 * is stored in DataEase's own settings and read back from there: what people change in the editor
 * is what counts.
 */
final class DataEaseReading {
    /** What the user or the assistant asks for; null leaves things as they are. */
    record Wanted(
            Axis axis,
            Axis axisRight,
            Boolean extremes,
            List<String> average,
            List<Target> targets,
            Boolean numbers,
            Integer places) {
        static final Wanted NOTHING = new Wanted(null, null, null, null, null, null, null);

        boolean any() {
            return axis != null
                    || axisRight != null
                    || extremes != null
                    || average != null
                    || targets != null
                    || numbers != null
                    || places != null;
        }
    }

    enum Aid {
        AXIS,
        EXTREMES,
        AVERAGE,
        TARGET,
        DUAL,
        NUMBERS,
        PLACES
    }

    /**
     * A chart as far as its reading aids are concerned.
     *
     * @param split whether every bar or line is divided by a second category
     * @param dated whether it is drawn over time
     * @param granularity how the dates are grouped
     */
    record Shape(
            String type,
            boolean split,
            boolean dated,
            String granularity,
            Integer limit,
            List<Measure> measures) {
        boolean compares() {
            return measures.stream().anyMatch(m -> m.compare() != null && !m.compare().isBlank());
        }

        boolean dual() {
            return DataEaseDualAxis.is(type);
        }

        /** Whether the length of a mark stands for its number. */
        boolean filled() {
            return !type.equals("line");
        }
    }

    /**
     * The numbers one value axis has to show now.
     *
     * @param all one per mark: a stacked bar counts as a whole
     * @param lowest where the smallest one is, highest the same for the largest
     */
    record Numbers(List<Double> all, double min, double max, String lowest, String highest) {}

    /** Asked for more of them, a chart is harder to read than without any. */
    static final int TARGETS = 2;

    private static final Set<String> AXES =
            Set.of(
                    "line",
                    "area",
                    "bar",
                    "bar-horizontal",
                    "bar-stack",
                    "bar-group",
                    "bar-stack-horizontal",
                    "area-stack",
                    DataEaseDualAxis.TYPE);
    private static final Set<String> SINGLE = Set.of("line", "area", "bar");
    private static final Set<String> SIDEWAYS = Set.of("bar-horizontal", "bar-stack-horizontal");
    private static final Set<String> STACKED =
            Set.of("bar-stack", "bar-stack-horizontal", "area-stack");
    private static final double ROOM = 1.05;

    // ---- what a chart can have ----

    /** Why a chart cannot have an aid, with what to do instead; null when it can. */
    static String unable(Aid aid, Shape s) {
        if (aid == Aid.PLACES) return s.type().startsWith("pie") ? "饼图和环形图写的是占比，固定保留一位小数" : null;
        if (aid == Aid.NUMBERS) return unlabelled(s);
        if (s.type().startsWith("pie")) return "饼图和环形图没有坐标轴，不能设" + name(aid);
        if ("indicator".equals(s.type())) return "指标卡只有一个数，不能设" + name(aid);
        if (DataEaseIndicatorTrend.is(s.type()))
            return aid == Aid.DUAL
                    ? "指标趋势图里每个指标各有自己的走势线，不用双轴"
                    : "指标趋势图里的小走势线没有刻度，设不了" + name(aid) + "；可以加到下面按日期画的趋势图上";
        if (s.type().startsWith("table")) return "表格没有坐标轴，不能设" + name(aid);
        if (!AXES.contains(s.type())) return "这种图不能设" + name(aid);
        if (s.compares()) return "环比、同比图上是涨跌的百分比，不能设" + name(aid);
        return switch (aid) {
            case AXIS -> null;
            case EXTREMES ->
                    s.dual()
                            ? "自助报表的柱线组合图标不出最高和最低点"
                            : SIDEWAYS.contains(s.type()) && !s.split()
                                    ? "条形图标不出最高和最低点；它按大小排列，头尾两条就是"
                                    : s.split() || !SINGLE.contains(s.type())
                                            ? "按字段拆分的图每一部分都会各标一次，看不清；可以先去掉拆分"
                                            : null;
            case AVERAGE ->
                    SIDEWAYS.contains(s.type())
                            ? "横向的条形图上线名会竖着压在条上，看不清；可以换成柱状图再加线"
                            : s.split() ? "按字段拆分后，平均线算的是每一小部分的平均，不是整体的，容易误读；可以先去掉拆分" : null;
            case TARGET -> SIDEWAYS.contains(s.type()) ? "横向的条形图上线名会竖着压在条上，看不清；可以换成柱状图再加线" : null;
            case DUAL ->
                    !s.dated()
                            ? "双轴只能用在按时间画的图上：类别之间连成线，会让人误以为有走势；可以分成两张图"
                            : s.split()
                                    ? "按字段拆分的图不能再用双轴；可以先去掉拆分"
                                    : s.measures().size() != 2
                                            ? "柱线组合图正好要 2 个指标，第一个用左轴画柱子，第二个用右轴画线"
                                                    + (s.measures().size() > 2
                                                            ? "；一张图最多左右两个轴，更多指标请分成几张图"
                                                            : "")
                                            : null;
            case NUMBERS, PLACES -> null;
        };
    }

    /** Why the numbers cannot be written next to the bars or points. */
    private static String unlabelled(Shape s) {
        if (s.type().startsWith("pie")) return "饼图和环形图已经写出了每一类的占比";
        if (!AXES.contains(s.type())) return "这种图本来就写着数值";
        if (s.dual()) return "柱线组合图的柱子和线叠在一起，再写上数值会看不清";
        if (s.split()) return "拆开以后每一段都写数值会看不清；可以先去掉拆分";
        return s.measures().size() > 1 ? "一张图看几个数时，数值会叠在一起看不清" : null;
    }

    /** Whether the numbers stand there when nobody has said anything about them. */
    private static boolean usual(Shape s) {
        return "bar-horizontal".equals(s.type())
                || "bar".equals(s.type()) && s.limit() != null && s.limit() <= 12;
    }

    static String name(Aid aid) {
        return switch (aid) {
            case AXIS -> "轴的范围";
            case EXTREMES -> "最高和最低点";
            case AVERAGE -> "平均线";
            case TARGET -> "目标线";
            case DUAL -> "双轴";
            case NUMBERS -> "每个数值";
            case PLACES -> "小数位";
        };
    }

    // ---- the numbers on a chart ----

    /**
     * The numbers of a chart that was read, null when there are none.
     *
     * @param chart columns and rows as {@link DataEaseDashboardRenderer} hands them out
     */
    static Numbers numbers(String type, Map<String, Object> chart, boolean right) {
        List<Integer> measures = new ArrayList<>();
        int group = -1;
        List<?> columns = chart.get("columns") instanceof List<?> l ? l : List.of();
        for (int i = 0; i < columns.size(); i++) {
            Object role = columns.get(i) instanceof Map<?, ?> c ? c.get("role") : null;
            if ("measure".equals(role)) measures.add(i);
            else if (group < 0 && "dimension".equals(role)) group = i;
        }
        if (DataEaseDualAxis.is(type)) {
            int at = right ? 1 : 0;
            measures = measures.size() > at ? List.of(measures.get(at)) : List.of();
        }
        List<Double> all = new ArrayList<>();
        List<String> where = new ArrayList<>();
        Map<String, double[]> stacks = new LinkedHashMap<>();
        for (Object r : chart.get("rows") instanceof List<?> l ? l : List.of()) {
            if (!(r instanceof List<?> row)) continue;
            String name = group < 0 ? "" : String.valueOf(row.get(group));
            for (int i : measures) {
                if (!(row.get(i) instanceof Number n)) continue;
                double v = n.doubleValue();
                if (STACKED.contains(type))
                    stacks.computeIfAbsent(name, k -> new double[2])[v < 0 ? 1 : 0] += v;
                else {
                    all.add(v);
                    where.add(name);
                }
            }
        }
        stacks.forEach(
                (name, sums) -> {
                    all.add(sums[0]);
                    where.add(name);
                    if (sums[1] < 0) {
                        all.add(sums[1]);
                        where.add(name);
                    }
                });
        if (all.isEmpty()) return null;
        int low = 0;
        int high = 0;
        for (int i = 1; i < all.size(); i++) {
            if (all.get(i) < all.get(low)) low = i;
            if (all.get(i) > all.get(high)) high = i;
        }
        return new Numbers(all, all.get(low), all.get(high), where.get(low), where.get(high));
    }

    // ---- one change ----

    private final Shape shape;
    private final Supplier<Map<String, Object>> read;
    private final String said;
    private Map<String, Object> chart;
    private String problem;
    private boolean asked;

    /** Consequences worth knowing. */
    final Set<String> notes = new LinkedHashSet<>();

    /** What was asked for and not done, with the reason. */
    final Set<String> failed = new LinkedHashSet<>();

    /**
     * @param read reads the chart's present data; called at most once, and only when needed
     * @param said the user's own words, null when the change was made by clicking
     */
    DataEaseReading(Shape shape, Supplier<Map<String, Object>> read, String said) {
        this.shape = shape;
        this.read = read;
        this.said = said;
    }

    /** The chart's data; null when it could not be read. */
    private Map<String, Object> chart() {
        if (!asked) {
            asked = true;
            chart = read == null ? null : read.get();
            if (chart != null && (chart.get("error") != null || chart.get("rows") == null)) {
                if (chart.get("error") != null) problem = String.valueOf(chart.get("error"));
                chart = null;
            }
        }
        return chart;
    }

    private Numbers numbers(boolean right) {
        return chart() == null ? null : numbers(shape.type(), chart(), right);
    }

    /**
     * What is left of the aids after something else about the chart changed. Bounds and targets
     * are numbers of one measure counted one way; an average is worked out anew.
     *
     * @param was the chart before
     * @param wanted what is set anew anyway and needs no word about its loss
     */
    Reading carry(
            Reading had, Shape was, List<String> groupsWere, List<String> groups, Wanted wanted) {
        if (had.equals(Reading.NONE)) return had;
        boolean remeasured =
                !keys(was.measures()).equals(keys(shape.measures()))
                        || !groupsWere.equals(groups)
                        || was.dated()
                                && !String.valueOf(was.granularity())
                                        .equals(String.valueOf(shape.granularity()));
        Axis axis = unfitted(had.axis(), side(had.targets(), false));
        Axis axisRight = unfitted(had.axisRight(), side(had.targets(), true));
        List<Target> targets = had.targets();
        List<String> gone = new ArrayList<>();
        String why = null;
        if (remeasured) {
            why = "数的内容变了，原来的数值不再合适";
            if (axis != null && wanted.axis() == null
                    || axisRight != null && wanted.axisRight() == null) gone.add("固定的轴范围");
            if (!targets.isEmpty() && wanted.targets() == null) gone.add("目标线");
            axis = null;
            axisRight = null;
            targets = List.of();
        } else {
            if (axis != null && unable(Aid.AXIS, shape) != null) {
                why = unable(Aid.AXIS, shape);
                gone.add("固定的轴范围");
                axis = null;
            }
            if (!shape.dual()) {
                axisRight = null;
                if (targets.stream().anyMatch(t -> "right".equals(t.axis()))) {
                    why = "右轴没有了";
                    gone.add("右轴的目标线");
                    targets = side(targets, false);
                }
            }
            if (!targets.isEmpty() && unable(Aid.TARGET, shape) != null) {
                why = unable(Aid.TARGET, shape);
                gone.add("目标线");
                targets = List.of();
            }
        }
        List<String> average = new ArrayList<>();
        for (String name : had.average()) {
            int at = follow(was.measures(), name);
            String key = at < 0 ? null : key(shape.measures().get(at));
            if (key != null && !average.contains(key)) average.add(key);
        }
        if (!average.isEmpty() && unable(Aid.AVERAGE, shape) != null) {
            if (why == null) why = unable(Aid.AVERAGE, shape);
            gone.add("平均线");
            average.clear();
        }
        if (average.size() > 1 && !shape.dual()) average = average.subList(0, 1);
        boolean extremes = had.extremes();
        if (extremes && unable(Aid.EXTREMES, shape) != null) {
            if (why == null) why = unable(Aid.EXTREMES, shape);
            gone.add("最高和最低点");
            extremes = false;
        }
        if (!gone.isEmpty()) notes.add("去掉了" + String.join("、", gone) + "：" + why);
        axis = kept(axis, false, wanted.axis());
        axisRight = kept(axisRight, true, wanted.axisRight());
        // Decimals were chosen for the numbers there were.
        boolean same = keys(was.measures()).equals(keys(shape.measures()));
        return new Reading(
                axis,
                axisRight,
                extremes,
                average,
                targets,
                null,
                null,
                numbers(had.numbers()),
                same && unable(Aid.PLACES, shape) == null ? had.places() : null);
    }

    /** Bounds that still hold everything; a chart that outgrew them finds its own scale again. */
    private Axis kept(Axis a, boolean right, Axis wanted) {
        if (a == null || wanted != null) return a;
        try {
            return bounded(a, right);
        } catch (DatasetException e) {
            notes.add(axisName(right) + "恢复自动：" + e.getMessage());
            return null;
        }
    }

    /** Where the measure an average belongs to went: itself, else what took its place. */
    private int follow(List<Measure> was, String name) {
        int before = position(was, name);
        if (before < 0 || shape.measures().isEmpty()) return shape.measures().isEmpty() ? -1 : 0;
        String key = key(was.get(before)).trim();
        Measure m = was.get(before);
        for (int i = 0; i < shape.measures().size(); i++) {
            Measure now = shape.measures().get(i);
            if (now.field().equals(m.field()) && String.valueOf(now.agg()).equals(m.agg()))
                return i;
        }
        int same = position(shape.measures(), key);
        return same >= 0 ? same : before < shape.measures().size() ? before : 0;
    }

    /** The wish to see every number, as far as it says more than what is usual for the chart. */
    private Boolean numbers(Boolean wanted) {
        return wanted == null || unable(Aid.NUMBERS, shape) != null || wanted == usual(shape)
                ? null
                : wanted;
    }

    /** Puts what is asked for onto the chart; what cannot be done goes to {@link #failed}. */
    Reading apply(Reading now, Wanted w) {
        List<String> average = now.average();
        boolean extremes = now.extremes();
        List<Target> targets = now.targets();
        Axis axis = now.axis();
        Axis axisRight = now.axisRight();
        if (w.average() != null)
            average = attempt(() -> average(w.average(), now.average()), average);
        if (w.extremes() != null) {
            String no = w.extremes() ? unable(Aid.EXTREMES, shape) : null;
            if (no != null) failed.add(no);
            else {
                if (w.extremes() && !now.extremes()) oneOnly();
                extremes = w.extremes();
            }
        }
        if (w.targets() != null)
            targets = attempt(() -> targets(w.targets(), now.targets()), targets);
        if (w.axis() != null) axis = attempt(() -> wantedAxis(w.axis(), false), axis);
        if (w.axisRight() != null)
            axisRight = attempt(() -> wantedAxis(w.axisRight(), true), axisRight);
        Boolean numbers = now.numbers();
        if (w.numbers() != null) {
            String no = w.numbers() ? unable(Aid.NUMBERS, shape) : null;
            if (no != null) failed.add("没有写出每个数：" + no);
            else numbers = numbers(w.numbers());
        }
        Integer places = now.places();
        if (w.places() != null) {
            String no = w.places() < 0 ? null : unable(Aid.PLACES, shape);
            if (no != null) failed.add(no);
            else if (w.places() > DataEaseFormats.MOST)
                failed.add("小数位最多保留 " + DataEaseFormats.MOST + " 位");
            else places = w.places() < 0 ? null : w.places();
        }
        return new Reading(
                axis, axisRight, extremes, average, targets, null, null, numbers, places);
    }

    /** DataEase has one switch for both marks; whoever named one of them is told about the other. */
    private void oneOnly() {
        if (said == null) return;
        boolean high = HIGH.matcher(said).find();
        boolean low = LOW.matcher(said).find();
        if (high == low) return;
        notes.add((high ? "的最低点" : "的最高点") + "也会一起标出来：自助报表里最高和最低是同一个开关，不能只标一个");
    }

    private static final Pattern HIGH = Pattern.compile("最高|最大|最多|峰值|高点");
    private static final Pattern LOW = Pattern.compile("最低|最小|最少|谷值|低点");

    private <T> T attempt(Supplier<T> change, T otherwise) {
        try {
            return change.get();
        } catch (DatasetException e) {
            failed.add(e.getMessage());
            return otherwise;
        }
    }

    /** Makes room for the target lines and settles how the axis numbers are written. */
    Reading finish(Reading had, Reading r) {
        Axis axis = room(r.axis(), side(r.targets(), false), false);
        Axis axisRight = shape.dual() ? room(r.axisRight(), side(r.targets(), true), true) : null;
        return new Reading(
                axis,
                axisRight,
                r.extremes(),
                r.average(),
                r.targets(),
                decimals(had, r, false),
                shape.dual() ? decimals(had, r, true) : null,
                r.numbers(),
                r.places());
    }

    // ---- averages ----

    private List<String> average(List<String> wanted, List<String> had) {
        Set<String> out = new LinkedHashSet<>();
        for (String w : wanted) {
            if (w == null || w.isBlank() || "false".equals(w.trim())) continue;
            int at = "true".equals(w.trim()) ? 0 : position(shape.measures(), w);
            String no = unable(Aid.AVERAGE, shape);
            if (no != null) throw refused(no);
            if (at < 0)
                throw refused(
                        "图上没有指标「"
                                + w.trim()
                                + "」，平均线可选："
                                + String.join(
                                        "、",
                                        shape.measures().stream()
                                                .map(DataEaseReading::key)
                                                .toList()));
            out.add(key(shape.measures().get(at)));
        }
        if (out.size() > (shape.dual() ? 2 : 1) && out.size() > had.size())
            throw refused("一张图最多 1 条平均线，再多就看不清（柱线组合图左右各 1 条）");
        return List.copyOf(out);
    }

    /**
     * What an average line is called: it covers only what the chart shows, so "前 10 平均" must not
     * read as the average of everything.
     */
    static String averageName(Shape s, int measure) {
        Measure m = s.measures().get(measure);
        boolean counts =
                m.agg() == null || Set.of("sum", "count", "count_distinct").contains(m.agg());
        String text = "平均";
        if (s.dated() && counts)
            text =
                    switch (s.granularity() == null ? "day" : s.granularity()) {
                        case "week" -> "周均";
                        case "month" -> "月均";
                        case "quarter" -> "季均";
                        case "year" -> "年均";
                        default -> "日均";
                    };
        else if (!s.dated() && s.limit() != null) text = "前 " + s.limit() + " 平均";
        return (s.measures().size() > 1 ? key(m) : "") + text;
    }

    private static final Pattern AVERAGE_NAME = Pattern.compile("(日均|周均|月均|季均|年均|前 \\d+ 平均|平均)$");

    /** Whether the platform gave a line its name; one people chose stays. */
    private static boolean ourName(String name, String measure) {
        String rest = AVERAGE_NAME.matcher(name).replaceFirst("");
        return !rest.equals(name) && (rest.isEmpty() || rest.equals(measure));
    }

    // ---- targets ----

    private List<Target> targets(List<Target> wanted, List<Target> had) {
        List<Target> out = new ArrayList<>();
        for (Target t : wanted) {
            if (t == null) continue;
            String no = unable(Aid.TARGET, shape);
            if (no != null) throw refused(no);
            if (t.value() == null) throw refused("目标线要有一个数，请问目标是多少");
            boolean right = t.axis() != null && t.axis().matches("(?i).*(right|右).*");
            if (right && !shape.dual()) throw refused("这张图没有右轴，目标线只能画在左边的轴上");
            String axis = right ? "right" : shape.dual() ? "left" : null;
            Target before = null;
            for (Target h : had)
                if (h.value().compareTo(t.value()) == 0 && java.util.Objects.equals(h.axis(), axis))
                    before = h;
            if (before == null && said != null && !DataEaseSaid.says(said, t.value()))
                throw refused(
                        "没有加目标线：目标是多少只能由用户说，用户没有提到 "
                                + DataEaseWords.number(t.value())
                                + "；请问用户目标是多少");
            String name = t.name() == null ? "" : t.name().trim();
            if (name.isEmpty()) name = before == null ? "目标" : before.name();
            if (name.length() > 20) throw refused("目标线的名字最多 20 个字");
            out.add(new Target(t.value(), name, axis));
        }
        if (out.size() > Math.max(TARGETS, had.size()))
            throw refused("一张图最多 " + TARGETS + " 条目标线，再多就看不清");
        return List.copyOf(out);
    }

    private static List<Target> side(List<Target> targets, boolean right) {
        return targets.stream().filter(t -> right == "right".equals(t.axis())).toList();
    }

    // ---- axis bounds ----

    private Axis wantedAxis(Axis wanted, boolean right) {
        if (wanted.automatic()) return null;
        String no = unable(Aid.AXIS, shape);
        if (no != null) throw refused(no);
        if (right && !shape.dual()) throw refused("这张图没有右轴");
        if (read != null && chart() == null)
            throw refused(
                    axisName(right)
                            + "没有改：读不到这张图现在的数据，没法确认范围包得住"
                            + (problem == null ? "，请稍后再试" : "（" + problem + "）"));
        return bounded(wanted, right);
    }

    private String axisName(boolean right) {
        return axisName(shape, right);
    }

    static String axisName(Shape shape, boolean right) {
        if (shape.dual()) return right ? "右轴" : "左轴";
        return SIDEWAYS.contains(shape.type()) ? "横轴" : "纵轴";
    }

    /** Whether an axis carries bars or areas, whose length must keep its meaning. */
    private boolean filled(boolean right) {
        return shape.dual() ? !right : shape.filled();
    }

    /** Fills in a missing end and refuses bounds that hide or distort what the chart shows. */
    private Axis bounded(Axis a, boolean right) {
        Numbers n = numbers(right);
        String axis = axisName(right);
        BigDecimal min = a.min();
        BigDecimal max = a.max();
        if (min == null) min = n != null && n.min() < 0 ? below(n.min() * ROOM) : BigDecimal.ZERO;
        if (max == null) {
            if (n == null) throw refused("图上还没有数据，请把" + axis + "的最大值也写上");
            max = above(Math.max(n.max(), min.doubleValue()) * ROOM);
            if (max.compareTo(min) <= 0) max = min.add(BigDecimal.ONE);
        }
        if (min.compareTo(max) >= 0)
            throw refused(
                    axis
                            + "的最小值 "
                            + DataEaseWords.number(min)
                            + " 要小于最大值 "
                            + DataEaseWords.number(max));
        if (filled(right)) fromZero(min, n, axis);
        if (n != null && n.max() > max.doubleValue())
            throw refused(
                    "图上最高的是 "
                            + DataEaseWords.number(n.max())
                            + at(n.highest())
                            + "，"
                            + axis
                            + "的最大值至少要设到 "
                            + DataEaseWords.number(above(n.max()))
                            + "，否则高出的部分会被截掉，而且没有任何提示");
        if (n != null && n.min() < min.doubleValue())
            throw refused(
                    "图上最低的是 "
                            + DataEaseWords.number(n.min())
                            + at(n.lowest())
                            + "，"
                            + axis
                            + "的最小值不能高于它，否则线会断开；最小值最多设到 "
                            + DataEaseWords.number(below(n.min())));
        return new Axis(min, max);
    }

    private static String at(String where) {
        return where == null || where.isBlank() || "null".equals(where) ? "" : "（" + where + "）";
    }

    private void fromZero(BigDecimal min, Numbers n, String axis) {
        boolean area = shape.type().startsWith("area");
        String mark = area ? "面积" : shape.type().contains("horizontal") ? "条" : "柱子";
        if (n != null && n.min() < 0) {
            if (min.doubleValue() <= n.min()) return;
            throw refused(
                    "图上有负数，最低是 "
                            + DataEaseWords.number(n.min())
                            + at(n.lowest())
                            + "，"
                            + axis
                            + "的最小值不能高于它，否则这些"
                            + mark
                            + "会消失");
        }
        if (min.signum() <= 0) return;
        long lost = n == null ? 0 : n.all().stream().filter(v -> v < min.doubleValue()).count();
        String from = axis + "没有从 " + DataEaseWords.number(min) + " 开始：";
        if (lost > 0 && !area)
            throw refused(
                    from
                            + "有 "
                            + lost
                            + (shape.type().contains("horizontal") ? " 条" : " 根柱子")
                            + "低于它，会整个消失；柱状图和条形图要从 0 开始");
        throw refused(
                from
                        + mark
                        + (area ? "的大小" : "的长短")
                        + "就不再代表数的大小；"
                        + (shape.dated() ? "想看清细小的起伏，可以换成折线图再设" : "请从 0 开始"));
    }

    /** The bounds without those the platform had set for a target line that may be gone now. */
    private static Axis unfitted(Axis a, List<Target> targets) {
        if (a == null || targets.isEmpty()) return a;
        double high = targets.stream().mapToDouble(t -> t.value().doubleValue()).max().orElse(0);
        double low = targets.stream().mapToDouble(t -> t.value().doubleValue()).min().orElse(0);
        boolean ours =
                a.max() != null && a.max().compareTo(above(high * ROOM)) == 0
                        || a.min() != null
                                && a.min().signum() != 0
                                && a.min().compareTo(below(low, high - low)) == 0;
        return ours ? null : a;
    }

    /** The editor scales a chart by its data alone: a line above that would lie outside of it. */
    private Axis room(Axis a, List<Target> targets, boolean right) {
        if (targets.isEmpty()) return a;
        double high = targets.stream().mapToDouble(t -> t.value().doubleValue()).max().orElse(0);
        double low = targets.stream().mapToDouble(t -> t.value().doubleValue()).min().orElse(0);
        if (a != null && a.min() != null && a.max() != null) {
            BigDecimal max = high > a.max().doubleValue() ? above(high * ROOM) : a.max();
            BigDecimal min =
                    low < a.min().doubleValue() ? below(low * (low < 0 ? ROOM : 1)) : a.min();
            Axis wider = new Axis(min, max);
            if (!wider.equals(a)) widened(wider, right);
            return wider;
        }
        Numbers n = numbers(right);
        if (n == null) return null;
        double floor = filled(right) ? Math.min(0, n.min()) : n.min();
        if (high <= n.max() && low >= floor) return null;
        double top = Math.max(high, n.max());
        double bottom = Math.min(low, n.min());
        BigDecimal min =
                bottom < 0
                        ? below(bottom * ROOM)
                        : filled(right) || bottom < top / 2
                                ? BigDecimal.ZERO
                                : below(bottom, top - bottom);
        Axis made = new Axis(min, above(top * ROOM));
        widened(made, right);
        return made;
    }

    private void widened(Axis a, boolean right) {
        notes.add(
                axisName(right)
                        + "放宽到 "
                        + DataEaseWords.number(a.min())
                        + " 到 "
                        + DataEaseWords.number(a.max())
                        + "，目标线才能显示在图里");
    }

    /**
     * How many places the axis needs: an average has a dozen of them, and the line's label is
     * written like the axis. Whole numbers do once they have two digits.
     */
    private Integer decimals(Reading had, Reading r, boolean right) {
        boolean line = false;
        for (String name : r.average()) {
            int at = position(shape.measures(), name);
            line |= at >= 0 && (!shape.dual() || (at == 1) == right);
        }
        Integer before = right ? had.decimalsRight() : had.decimals();
        // Without a line of ours, how the axis is written is none of our business.
        if (!line) return had.average().isEmpty() ? before : null;
        int places = 0;
        if (before != null && had.average().equals(r.average())) places = before;
        else {
            Numbers n = numbers(right);
            double size = n == null ? 100 : Math.max(Math.abs(n.max()), Math.abs(n.min()));
            if (size < 20) places = size >= 2 ? 1 : 2;
        }
        for (Target t : side(r.targets(), right))
            places = Math.max(places, Math.min(2, t.value().scale()));
        return places;
    }

    // ---- round numbers ----

    private static final double[] ROUND = {1, 1.2, 1.5, 2, 2.5, 3, 4, 5, 6, 8, 10};

    /** The next round number that is not smaller. */
    static BigDecimal above(double v) {
        if (v == 0) return BigDecimal.ZERO;
        if (v < 0) return below(-v, true).negate();
        return round(v);
    }

    /** The next round number that is not larger. */
    static BigDecimal below(double v) {
        if (v == 0) return BigDecimal.ZERO;
        return v < 0 ? round(-v).negate() : below(v, true);
    }

    /** A round number under a trend that moves by {@code span} far away from zero. */
    private static BigDecimal below(double v, double span) {
        if (v <= 0) return below(v);
        double step = Math.pow(10, Math.floor(Math.log10(Math.max(span, v / 100))));
        return clean(Math.max(0, Math.floor(v / step - 0.5) * step));
    }

    private static BigDecimal round(double v) {
        double unit = Math.pow(10, Math.floor(Math.log10(v)));
        for (double r : ROUND) if (r * unit >= v * (1 - 1e-9)) return clean(r * unit);
        return clean(10 * unit);
    }

    private static BigDecimal below(double v, boolean positive) {
        double unit = Math.pow(10, Math.floor(Math.log10(v)));
        double best = unit;
        for (double r : ROUND) if (r * unit <= v * (1 + 1e-9)) best = r * unit;
        return clean(best);
    }

    private static BigDecimal clean(double v) {
        BigDecimal b =
                new BigDecimal(v)
                        .round(new MathContext(6, RoundingMode.HALF_UP))
                        .stripTrailingZeros();
        return b.scale() < 0 ? b.setScale(0) : b;
    }

    /** How many parts divide a range into numbers people can read. */
    static int parts(BigDecimal min, BigDecimal max) {
        double span = max.subtract(min).doubleValue();
        int whole = 0;
        for (int n : new int[] {5, 4, 6, 3, 8, 7, 9, 10, 2}) {
            double step = span / n;
            double unit = Math.pow(10, Math.floor(Math.log10(step)));
            double head = step / unit;
            for (double r : new double[] {1, 2, 2.5, 5})
                if (Math.abs(head - r) < 1e-6 && (step >= 1 ? step % 1 == 0 : true)) return n;
            if (whole == 0 && step % 1 == 0) whole = n;
        }
        return whole == 0 ? 4 : whole;
    }

    // ---- measures by name ----

    /** What the settings call a measure: its name on the chart, else the field's. */
    static String key(Measure m) {
        return m.label() == null || m.label().isBlank() ? m.field().trim() : m.label().trim();
    }

    /** A measure by any name people or the assistant use for it; -1 when there is none. */
    static int position(List<Measure> measures, String name) {
        String w = name.trim();
        List<java.util.function.Function<Measure, String>> names =
                List.of(
                        DataEaseReading::key,
                        m -> m.field().trim(),
                        m -> DataEaseFieldRules.plain(m.field()),
                        m -> DataEaseFieldRules.subject(m.field()));
        for (var by : names)
            for (int i = 0; i < measures.size(); i++)
                if (w.equals(by.apply(measures.get(i)))) return i;
        return -1;
    }

    private static Set<String> keys(List<Measure> measures) {
        Set<String> out = new java.util.HashSet<>();
        for (Measure m : measures) out.add(m.field() + "|" + m.agg() + "|" + m.compare());
        return out;
    }

    private static DatasetException refused(String why) {
        return new DatasetException(why, 400);
    }

    // ---- what a change did, in words ----

    static List<String> said(Reading old, Reading now, Shape was, Shape shape) {
        List<String> out = new ArrayList<>();
        boolean dual = shape.dual();
        String left = dual ? "左轴" : SIDEWAYS.contains(shape.type()) ? "横轴" : "纵轴";
        axisSaid(old.axis(), now.axis(), left, out);
        axisSaid(old.axisRight(), now.axisRight(), "右轴", out);
        if (old.extremes() != now.extremes()) out.add(now.extremes() ? "标出最高和最低" : "不再标最高和最低");
        List<String> had = names(old, was);
        List<String> has = names(now, shape);
        for (String n : has)
            if (!had.contains(n)) out.add((had.isEmpty() ? "加平均线「" : "平均线改为「") + n + "」");
        if (has.isEmpty() && !had.isEmpty()) out.add("去掉平均线");
        for (Target t : now.targets())
            if (!old.targets().contains(t)) out.add("加目标线「" + named(t) + "」");
        for (Target t : old.targets())
            if (!now.targets().contains(t)) out.add("去掉目标线「" + named(t) + "」");
        if (written(old, was) != written(now, shape) && unable(Aid.NUMBERS, shape) == null)
            out.add(written(now, shape) ? "写出每个数" : "不写每个数");
        if (!java.util.Objects.equals(old.places(), now.places()))
            out.add(now.places() == null ? "小数位恢复自动" : "保留 " + now.places() + " 位小数");
        return out;
    }

    /** Whether the chart says every number, asked for or by its type. */
    static boolean written(Reading r, Shape s) {
        return r.numbers() == null ? usual(s) : r.numbers();
    }

    private static String named(Target t) {
        return t.name() + " " + DataEaseWords.number(t.value());
    }

    private static List<String> names(Reading r, Shape s) {
        List<String> out = new ArrayList<>();
        for (String name : r.average()) {
            int at = position(s.measures(), name);
            if (at >= 0) out.add(averageName(s, at));
        }
        return out;
    }

    private static void axisSaid(Axis old, Axis now, String name, List<String> out) {
        if (java.util.Objects.equals(old, now)) return;
        out.add(
                now == null
                        ? name + "恢复自动"
                        : name
                                + "固定在 "
                                + DataEaseWords.number(now.min())
                                + " 到 "
                                + DataEaseWords.number(now.max()));
    }

    /** The settings in the words a change is written in, for the assistant; nothing for none. */
    static void describe(Reading r, Map<String, Object> out) {
        if (r.axis() != null) out.put("axis", r.axis());
        if (r.axisRight() != null) out.put("axisRight", r.axisRight());
        if (r.extremes()) out.put("extremes", true);
        if (!r.average().isEmpty()) out.put("average", r.average());
        if (!r.targets().isEmpty()) out.put("targets", r.targets());
        if (r.numbers() != null) out.put("numbers", r.numbers());
        if (r.places() != null) out.put("places", r.places());
    }

    // ---- DataEase's own settings ----

    /** A stored chart's shape. */
    static Shape shape(JsonNode view) {
        String type = view.path("type").asText();
        JsonNode first = view.path("xAxis").path(0);
        boolean dated = DataEaseCanvasBuilder.dateFirst(view) && !"table-info".equals(type);
        return new Shape(
                type,
                DataEaseSeries.of(view) != null,
                dated,
                dated
                        ? DataEaseCanvasBuilder.granularityOf(
                                first.path("dateStyle").asText("y_M_d"))
                        : null,
                DataEaseCanvasEditor.limited(view) ? view.path("resultCount").asInt() : null,
                measures(view));
    }

    private static List<Measure> measures(JsonNode view) {
        List<Measure> out = new ArrayList<>();
        for (JsonNode f : DataEaseDualAxis.measures(view)) {
            String label = f.path("chartShowName").asText("");
            out.add(
                    new Measure(
                            f.path("name").asText(),
                            f.path("summary").asText(""),
                            label.isBlank() ? null : label,
                            DataEaseCompare.of(f)));
        }
        return out;
    }

    /** Keeps what still fits after a change nobody checked against the chart's numbers. */
    static void carry(
            ObjectNode view,
            Reading was,
            Shape shapeWas,
            List<String> groupsWere,
            List<String> groups,
            DataEaseTheme look) {
        DataEaseReading rules = new DataEaseReading(shape(view), null, null);
        Reading left = rules.carry(was, shapeWas, groupsWere, groups, Wanted.NOTHING);
        write(view, rules.finish(was, left), look);
    }

    /** The lines whose place comes with the chart's data, as far as they decide on an answer. */
    static JsonNode asked(JsonNode view) {
        ArrayNode out = JsonNodeFactory.instance.arrayNode();
        JsonNode cfg = view.at("/senior/assistLineCfg");
        if (cfg.path("enable").asBoolean())
            for (JsonNode l : cfg.path("assistLine"))
                if (!fixed(l)) out.add(line(l.path("fieldId"), l.path("summary")));
        return out;
    }

    /** Where those lines are, by what {@link #drawn} calls them. */
    static Map<String, Object> answered(JsonNode data) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (JsonNode lines :
                List.of(
                        data.path("dynamicAssistLines"),
                        data.at("/left/dynamicAssistLines"),
                        data.at("/right/dynamicAssistLines")))
            for (JsonNode l : lines) {
                BigDecimal value = decimal(l.path("value"));
                if (value != null)
                    out.put(line(l.path("fieldId"), l.path("summary")), value.doubleValue());
            }
        return out;
    }

    private static String line(JsonNode field, JsonNode summary) {
        return field.asText() + "|" + summary.asText();
    }

    /** What the page draws besides the data: bounds, marks and every line, whoever set it. */
    static void drawn(JsonNode view, Map<String, Object> out) {
        if (!AXES.contains(view.path("type").asText())) return;
        boolean dual = DataEaseDualAxis.is(view);
        Axis left = axis(view, false);
        if (left != null) out.put("axis", left);
        Axis right = dual ? axis(view, true) : null;
        if (right != null) out.put("axisRight", right);
        if (extremes(view)) out.put("extremes", true);
        JsonNode cfg = view.at("/senior/assistLineCfg");
        List<Map<String, Object>> lines = new ArrayList<>();
        if (cfg.path("enable").asBoolean())
            for (JsonNode l : cfg.path("assistLine")) {
                Map<String, Object> one = new LinkedHashMap<>();
                one.put("name", l.path("name").asText(""));
                if (fixed(l)) {
                    BigDecimal value = decimal(l.path("value"));
                    if (value == null) continue;
                    one.put("value", value);
                } else one.put("key", line(l.path("fieldId"), l.path("summary")));
                one.put("right", dual && "right".equals(l.path("yAxisType").asText()));
                one.put("color", l.path("color").asText(""));
                one.put("type", l.path("lineType").asText("solid"));
                lines.add(one);
            }
        if (!lines.isEmpty()) out.put("lines", lines);
        Integer places = places(view, false);
        if (places != null) out.put("decimals", places);
        Integer placesRight = dual ? places(view, true) : null;
        if (placesRight != null) out.put("decimalsRight", placesRight);
    }

    /** What a stored chart shows, whoever set it. */
    static Reading read(JsonNode view) {
        Shape s = shape(view);
        Integer written = unable(Aid.PLACES, s) == null ? DataEaseFormats.places(view) : null;
        if (!AXES.contains(s.type()))
            return written == null
                    ? Reading.NONE
                    : new Reading(null, null, false, null, null, null, null, null, written);
        boolean numbers = numbers(view);
        List<String> average = new ArrayList<>();
        List<Target> targets = new ArrayList<>();
        JsonNode cfg = view.at("/senior/assistLineCfg");
        if (cfg.path("enable").asBoolean())
            for (JsonNode l : cfg.path("assistLine")) {
                boolean right = s.dual() && "right".equals(l.path("yAxisType").asText());
                if (fixed(l)) {
                    BigDecimal value = decimal(l.path("value"));
                    if (value != null)
                        targets.add(
                                new Target(
                                        value,
                                        l.path("name").asText(""),
                                        s.dual() ? right ? "right" : "left" : null));
                    continue;
                }
                int at = averaged(view, l);
                if (at >= 0 && !average.contains(key(s.measures().get(at))))
                    average.add(key(s.measures().get(at)));
            }
        return new Reading(
                axis(view, false),
                s.dual() ? axis(view, true) : null,
                extremes(view),
                average,
                targets,
                places(view, false),
                s.dual() ? places(view, true) : null,
                unable(Aid.NUMBERS, s) != null || numbers == usual(s) ? null : (Boolean) numbers,
                written);
    }

    /**
     * Puts the settings onto a chart. Only what differs is written, so a line people gave another
     * colour, or an average they renamed, keeps it; lines of other kinds are not touched at all.
     */
    static void write(ObjectNode view, Reading want, DataEaseTheme look) {
        Reading had = read(view);
        Shape s = shape(view);
        if (!java.util.Objects.equals(had.places(), want.places()))
            DataEaseFormats.places(view, want.places());
        if (!AXES.contains(s.type())) return;
        if (!java.util.Objects.equals(had.axis(), want.axis())) axis(view, false, want.axis());
        if (s.dual() && !java.util.Objects.equals(had.axisRight(), want.axisRight()))
            axis(view, true, want.axisRight());
        if (had.extremes() != want.extremes()) extremes(view, want.extremes());
        if (!java.util.Objects.equals(had.numbers(), want.numbers()))
            numbers(view, written(want, s));
        lines(view, want, s, look);
        places(view, false, want.decimals());
        if (s.dual()) places(view, true, want.decimalsRight());
    }

    /**
     * Takes off what a new type or new measures would carry along wrongly: bounds sit in another
     * place on sideways bars, marks belong to one measure. {@link #write} puts them back.
     */
    static void unset(ObjectNode view) {
        Reading had = read(view);
        if (had.axis() != null) axis(view, false, null);
        if (had.axisRight() != null) axis(view, true, null);
        if (had.extremes()) extremes(view, false);
        if (had.numbers() != null) numbers(view, usual(shape(view)));
        places(view, false, null);
        if (DataEaseDualAxis.is(view)) places(view, true, null);
    }

    private static boolean fixed(JsonNode line) {
        return "0".equals(line.path("field").asText());
    }

    private static BigDecimal decimal(JsonNode value) {
        try {
            return value.isNumber() ? value.decimalValue() : new BigDecimal(value.asText().trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** The measure an average line belongs to; -1 for lines of other kinds or of nothing. */
    private static int averaged(JsonNode view, JsonNode line) {
        if (fixed(line) || !"avg".equals(line.path("summary").asText())) return -1;
        ArrayNode all = DataEaseDualAxis.measures(view);
        for (int i = 0; i < all.size(); i++)
            if (all.get(i).path("id").asText().equals(line.path("fieldId").asText())) return i;
        return -1;
    }

    private static String axisKey(JsonNode view, boolean right) {
        return right
                ? "yAxisExt"
                : SIDEWAYS.contains(view.path("type").asText()) ? "xAxis" : "yAxis";
    }

    private static Axis axis(JsonNode view, boolean right) {
        JsonNode v = view.path("customStyle").path(axisKey(view, right)).path("axisValue");
        if (!v.isObject() || v.path("auto").asBoolean(true)) return null;
        Axis a = new Axis(decimal(v.path("min")), decimal(v.path("max")));
        return a.automatic() ? null : a;
    }

    private static void axis(ObjectNode view, boolean right, Axis a) {
        ObjectNode style = object(object(view, "customStyle"), axisKey(view, right));
        ObjectNode v = object(style, "axisValue");
        if (a == null) {
            v.put("auto", true);
            return;
        }
        // Ends somebody asked for have to be seen, also where bars usually go without a scale.
        if (style.path("axisLabel").isObject()) object(style, "axisLabel").put("show", true);
        int parts = parts(a.min(), a.max());
        v.put("auto", false);
        put(v, "min", a.min());
        put(v, "max", a.max());
        put(
                v,
                "split",
                a.max().subtract(a.min()).divide(BigDecimal.valueOf(parts), new MathContext(8)));
        // DataEase counts the numbers along the axis, not the gaps between them.
        v.put("splitCount", parts + 1);
    }

    private static void put(ObjectNode o, String key, BigDecimal n) {
        if (n.stripTrailingZeros().scale() <= 0) o.put(key, n.longValue());
        else o.put(key, n.doubleValue());
    }

    private static boolean extremes(JsonNode view) {
        JsonNode label = view.at("/customAttr/label");
        if (!label.path("show").asBoolean()) return false;
        for (JsonNode one : label.path("seriesLabelFormatter"))
            if (one.path("showExtremum").asBoolean()) return true;
        return false;
    }

    private static void extremes(ObjectNode view, boolean on) {
        ObjectNode label = object(object(view, "customAttr"), "label");
        boolean numbers = label.path("show").asBoolean();
        if (on) {
            label.put("show", true);
            if (!numbers) label.putArray("seriesLabelFormatter");
            DataEaseDashboardDesigner.labelFormats(view, view.path("type").asText());
            for (JsonNode one : label.path("seriesLabelFormatter"))
                if (one instanceof ObjectNode o) {
                    o.put("showExtremum", true);
                    // Where every bar has its number, two of them are just printed again.
                    if (!numbers) o.put("show", false);
                }
            return;
        }
        boolean any = false;
        for (JsonNode one : label.path("seriesLabelFormatter"))
            if (one instanceof ObjectNode o) {
                o.put("showExtremum", false);
                any |= o.path("show").asBoolean();
            }
        if (any) return;
        label.put("show", false);
        label.putArray("seriesLabelFormatter");
    }

    /** Whether every bar or point says its number, not just the two ends. */
    static boolean numbers(JsonNode view) {
        JsonNode label = view.at("/customAttr/label");
        if (!label.path("show").asBoolean()) return false;
        JsonNode each = label.path("seriesLabelFormatter");
        for (JsonNode one : each) if (one.path("show").asBoolean()) return true;
        return each.isEmpty();
    }

    private static void numbers(ObjectNode view, boolean on) {
        ObjectNode label = object(object(view, "customAttr"), "label");
        String type = view.path("type").asText();
        boolean marks = extremes(view);
        if (on) {
            if (!label.path("show").asBoolean()) {
                label.put("show", true);
                label.putArray("seriesLabelFormatter");
                if (!SIDEWAYS.contains(type)) label.put("position", "top");
            }
            DataEaseDashboardDesigner.labelFormats(view, type);
        }
        for (JsonNode one : label.path("seriesLabelFormatter"))
            if (one instanceof ObjectNode o) o.put("show", on);
        if (!on && !marks) {
            label.put("show", false);
            label.putArray("seriesLabelFormatter");
        }
        // Bars lying down go without a scale only where each of them says its number.
        if (SIDEWAYS.contains(type)) {
            ObjectNode scale = object(object(view, "customStyle"), "xAxis");
            object(scale, "axisLabel").put("show", !on);
            object(scale, "splitLine").put("show", !on);
        }
    }

    private static void lines(ObjectNode view, Reading want, Shape s, DataEaseTheme look) {
        JsonNode stored = view.at("/senior/assistLineCfg");
        boolean enabled = stored.path("enable").asBoolean();
        if (!enabled && !want.lines()) return;
        ArrayNode measures = DataEaseDualAxis.measures(view);
        List<ObjectNode> had = new ArrayList<>();
        // Lines somebody has switched off are not brought back.
        if (enabled)
            for (JsonNode l : stored.path("assistLine")) if (l.isObject()) had.add((ObjectNode) l);
        List<ObjectNode> out = new ArrayList<>();
        for (ObjectNode l : had)
            if (!fixed(l) && !"avg".equals(l.path("summary").asText())) out.add(l);
        for (String name : want.average()) {
            int at = position(s.measures(), name);
            if (at < 0 || at >= measures.size()) continue;
            JsonNode measure = measures.get(at);
            ObjectNode line = null;
            for (ObjectNode l : had) if (averaged(view, l) == at && line == null) line = l;
            // The line of a measure that was replaced moves on to the new one.
            for (ObjectNode l : had)
                if (line == null
                        && !fixed(l)
                        && "avg".equals(l.path("summary").asText())
                        && averaged(view, l) < 0
                        && !out.contains(l)) line = l;
            String called = averageName(s, at);
            if (line == null) line = made(view, called, look.colors().average(), "dashed");
            else if (ourName(line.path("name").asText(), shown(line.path("curField"))))
                line.put("name", called);
            line.put("field", "1");
            line.put("fieldId", measure.path("id").asText());
            line.put("summary", "avg");
            line.put("yAxisType", s.dual() && at == 1 ? "right" : "left");
            line.set("curField", measure.deepCopy());
            out.add(line);
        }
        List<ObjectNode> free =
                new ArrayList<>(had.stream().filter(DataEaseReading::fixed).toList());
        List<ObjectNode> kept = new ArrayList<>();
        for (Target t : want.targets()) kept.add(match(free, t));
        for (int i = 0; i < kept.size(); i++) {
            Target t = want.targets().get(i);
            ObjectNode line = kept.get(i);
            if (line == null)
                // The same line at another number keeps its looks.
                for (ObjectNode l : List.copyOf(free))
                    if (line == null && l.path("name").asText().equals(t.name())) {
                        line = l;
                        free.remove(l);
                    }
            if (line == null) {
                line = made(view, t.name(), look.colors().target(), "solid");
                line.put("fieldId", measures.path(0).path("id").asText());
                line.set("curField", measures.path(0).deepCopy());
            }
            line.put("name", t.name());
            line.put("field", "0");
            line.put("value", t.value().toPlainString());
            line.put("yAxisType", "right".equals(t.axis()) ? "right" : "left");
            out.add(line);
        }
        ObjectNode cfg = object(object(view, "senior"), "assistLineCfg");
        cfg.put("enable", !out.isEmpty());
        ArrayNode list = cfg.putArray("assistLine");
        out.forEach(list::add);
    }

    private static ObjectNode match(List<ObjectNode> free, Target t) {
        for (ObjectNode l : free) {
            BigDecimal v = decimal(l.path("value"));
            boolean right = "right".equals(l.path("yAxisType").asText());
            if (v == null || v.compareTo(t.value()) != 0) continue;
            if (t.axis() != null && right != "right".equals(t.axis())) continue;
            free.remove(l);
            return l;
        }
        return null;
    }

    private static ObjectNode made(ObjectNode view, String name, String color, String lineType) {
        ObjectNode l = view.objectNode();
        l.put("name", name);
        l.put("field", "0");
        l.put("fieldId", "");
        l.put("summary", "avg");
        l.put("axis", "y");
        l.put("yAxisType", "left");
        l.put("value", "0");
        l.put("lineType", lineType);
        l.put("color", color);
        l.put("fontSize", 12);
        return l;
    }

    private static String shown(JsonNode measure) {
        String label = measure.path("chartShowName").asText("");
        return DataEaseDualAxis.plain(label.isBlank() ? measure.path("name").asText() : label);
    }

    private static JsonNode format(JsonNode view, boolean right) {
        return view.path("customStyle").path(axisKey(view, right)).path("axisLabelFormatter");
    }

    /** Whether the axis is written the way the editor does it unless told otherwise, or as we do. */
    private static boolean plainFormat(JsonNode f) {
        return f.isObject()
                && Set.of("auto", "value").contains(f.path("type").asText())
                && f.path("unit").asInt(1) == 1
                && f.path("suffix").asText("").isEmpty();
    }

    private static Integer places(JsonNode view, boolean right) {
        JsonNode f = format(view, right);
        return plainFormat(f) && "value".equals(f.path("type").asText())
                ? f.path("decimalCount").asInt()
                : null;
    }

    private static void places(ObjectNode view, boolean right, Integer places) {
        if (!(format(view, right) instanceof ObjectNode f) || !plainFormat(f)) return;
        if (java.util.Objects.equals(places(view, right), places)) return;
        f.put("type", places == null ? "auto" : "value");
        f.put("decimalCount", places == null ? 2 : places);
    }

    private static ObjectNode object(ObjectNode parent, String key) {
        return parent.get(key) instanceof ObjectNode o ? o : parent.putObject(key);
    }
}
