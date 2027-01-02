package io.agentscope.dataagent.dataset.dataease;

import com.fasterxml.jackson.databind.JsonNode;
import io.agentscope.dataagent.dataset.DatasetException;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Filter;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Measure;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Sort;
import io.agentscope.dataagent.dataset.dataease.DataEaseOutlineEdit.Add;
import io.agentscope.dataagent.dataset.dataease.DataEaseOutliner.Data;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * Turns "what people want to know" into charts: which kind of chart shows it, and how its numbers
 * have to be reckoned. The assistant only says which fields a question is about; whatever follows
 * from the fields themselves is decided here, the same way every time.
 */
final class DataEaseDrafting {
    /** Words of somebody who really means the rows. */
    private static final Pattern ROWS_MEANT = Pattern.compile("行数|条数|多少条|多少行|几条|记录数");

    private DataEaseDrafting() {}

    // ---- which chart ----

    /**
     * The chart of a wish that names none, by its fields; figures become one card each. What already
     * has a type stays as it is.
     */
    static List<Add> typed(Data d, Add a) {
        if (!blank(a.type())) return List.of(a);
        List<String> dims = a.dimensions() == null ? List.of() : a.dimensions();
        List<Measure> measures = a.measures() == null ? List.of() : a.measures();
        if (dims.isEmpty() && !measures.isEmpty()) {
            List<Add> cards = new ArrayList<>();
            for (Measure m : measures)
                cards.add(
                        as(
                                a,
                                "indicator",
                                measures.size() == 1 || m == null || blank(m.label())
                                        ? a.title()
                                        : m.label(),
                                List.of(m == null ? new Measure(null, null, null) : m),
                                a.sort()));
            return cards;
        }
        if (measures.isEmpty()) return List.of(as(a, "table-info", a.title(), measures, a.sort()));
        String by = dims.isEmpty() ? null : dims.get(0);
        boolean dated = by != null && d.date(by);
        boolean split = !blank(a.series());
        if (dims.size() == 1 && measures.size() == 2 && dated && !split && apart(measures)) {
            // Columns for the amount, the line over them for what has another scale.
            boolean swap = weight(measures.get(0)) > weight(measures.get(1));
            return List.of(
                    as(
                            a,
                            DataEaseDualAxis.TYPE,
                            a.title(),
                            swap ? List.of(measures.get(1), measures.get(0)) : measures,
                            a.sort()));
        }
        // Days kept as text follow one another; no chart draws them as time.
        if (dims.size() == 1 && d.profile().textDates().contains(by))
            return List.of(as(a, "table-normal", a.title(), measures, new Sort(by, "desc")));
        String type;
        if (apart(measures) || dims.size() > 1 || !dated && measures.size() > 2)
            type = "table-normal";
        else if (dated) type = split || measures.size() > 1 ? "line" : "area";
        else if (split) type = "bar-stack";
        else if (d.profile().inOrder(by) != null) type = "bar";
        else type = ring(d, a, by, measures) ? "pie-donut" : "bar-horizontal";
        return List.of(as(a, type, a.title(), measures, a.sort()));
    }

    /** Few parts that add up to a whole, and nobody asked for the largest or the smallest. */
    private static boolean ring(Data d, Add a, String by, List<Measure> measures) {
        Integer kinds = d.profile().categories().get(by);
        String agg = measures.get(0).agg();
        return measures.size() == 1
                && kinds != null
                && kinds > 1
                && kinds <= DataEaseOutliner.PIE_VALUES
                && a.sort() == null
                && a.limit() == null
                && !"avg".equals(agg)
                && !"count_distinct".equals(agg)
                && weight(measures.get(0)) == 0;
    }

    /** Whether numbers would flatten each other on one axis: an amount next to a share, say. */
    private static boolean apart(List<Measure> measures) {
        return measures.stream().map(DataEaseDrafting::weight).distinct().count() > 1;
    }

    /** What a number is like: 0 an amount, 1 how long, 2 an average, 3 a share. */
    private static int weight(Measure m) {
        if (m == null || m.field() == null) return 0;
        if (DataEaseFieldRules.ratio(m.field())) return 3;
        if (m.agg() != null && Set.of("avg", "max", "min").contains(m.agg())) return 2;
        return DataEaseFieldRules.lasting(m.field()) && !"count_distinct".equals(m.agg()) ? 1 : 0;
    }

    static Add as(Add a, String type, String title, List<Measure> measures, Sort sort) {
        return new Add(
                type,
                title,
                a.question(),
                a.dataset(),
                a.dimensions(),
                measures,
                sort,
                a.limit(),
                a.granularity(),
                a.dateFilter(),
                a.section(),
                a.series(),
                a.filter(),
                a.axis(),
                a.axisRight(),
                a.extremes(),
                a.average(),
                a.targets(),
                a.value(),
                a.compares(),
                a.color(),
                a.colorOf(),
                a.numbers(),
                a.places());
    }

    /** The numbers all charts of a dataset are about, for the top of the page; nothing of its own. */
    static List<Measure> figures(List<DataEaseOutline.Item> charts, int most) {
        List<Measure> out = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (DataEaseOutline.Item i : charts)
            if (i.filter().isEmpty() && i.dateFilter())
                for (Measure m : i.measures())
                    if (out.size() < most && seen.add(m.field()))
                        out.add(
                                new Measure(
                                        m.field(),
                                        DataEaseFieldRules.stock(m.field()) ? "sum" : m.agg(),
                                        m.label(),
                                        null,
                                        m.percent()));
        return out;
    }

    // ---- names of fields ----

    /** The same wish with every field called what it is called in the dataset. */
    static Add named(Data d, Add a) {
        Map<String, JsonNode> own = d.byName();
        return new Add(
                a.type(),
                a.title(),
                a.question(),
                a.dataset(),
                each(a.dimensions(), f -> named(own, f)),
                each(
                        a.measures(),
                        m ->
                                new Measure(
                                        named(own, m.field()),
                                        m.agg(),
                                        m.label(),
                                        m.compare(),
                                        m.percent())),
                a.sort() == null
                        ? null
                        : new Sort(
                                named(own, a.sort().field()), a.sort().order(), a.sort().values()),
                a.limit(),
                a.granularity(),
                a.dateFilter(),
                a.section(),
                named(own, a.series()),
                each(a.filter(), f -> new Filter(named(own, f.field()), f.op(), f.values())),
                a.axis(),
                a.axisRight(),
                a.extremes(),
                a.average(),
                a.targets(),
                a.value(),
                a.compares(),
                a.color(),
                a.colorOf(),
                a.numbers(),
                a.places());
    }

    /** A name that only leaves out brackets or blanks is taken for the one field it can mean. */
    private static String named(Map<String, JsonNode> own, String wanted) {
        if (blank(wanted) || own.containsKey(wanted.trim())) return wanted;
        String bare = DataEaseFieldRules.bare(wanted);
        List<String> near =
                own.keySet().stream().filter(f -> DataEaseFieldRules.bare(f).equals(bare)).toList();
        return near.size() == 1 && !bare.isEmpty() ? near.get(0) : wanted;
    }

    private static <T> List<T> each(List<T> all, java.util.function.UnaryOperator<T> change) {
        return all == null
                ? null
                : all.stream().map(x -> x == null ? null : change.apply(x)).toList();
    }

    // ---- how numbers are reckoned ----

    /**
     * A number as it has to be reckoned in this dataset.
     *
     * @param said the user's own words, null when nobody said anything
     * @param notes takes what was changed, for people to know
     */
    static Measure reckoned(Data d, Measure m, String said, Consumer<String> notes) {
        if (m == null || blank(m.field())) return m;
        DataEaseDatasetProfile.Hints hints = d.profile().hints();
        String field = m.field().trim();
        JsonNode own = d.byName().get(field);
        if (own != null && own.path("agg").asBoolean(false)) return m;
        if (hints.shares().contains(field))
            throw new DatasetException(
                    "「" + field + "」是文字形式的百分比，不能计算；改成明细表：不写 measures，dimensions 写日期或名称再加它", 400);
        if (DataEaseProfiles.ROWS.equals(field)
                && hints.tallies().size() == 1
                && (said == null || !ROWS_MEANT.matcher(said).find())) {
            String tally = hints.tallies().get(0);
            notes.accept("把「" + tally + "」相加，没有数行数：这份数据每行已经是合计");
            return new Measure(tally, "sum", m.label(), m.compare(), m.percent());
        }
        boolean distinct = "count_distinct".equals(m.agg()) || "count".equals(m.agg());
        boolean contact = DataEaseFieldRules.contact(field);
        boolean blank = hints.blank().contains(field);
        if (!contact && !blank && !(distinct && DataEaseFieldRules.called(field))) return m;
        String instead = blank && !distinct ? null : counted(d, field);
        if (instead != null) {
            String why = blank ? "没有填值" : contact ? "是联系方式，有人没填、有人共用" : "会重名";
            notes.accept("按「" + instead + "」数，没有用「" + field + "」：它" + why);
            return new Measure(instead, "count_distinct", m.label(), m.compare(), m.percent());
        }
        if (blank)
            throw new DatasetException("「" + field + "」没有填值，数出来没有意义；换一个能区分人或对象的字段，没有就数记录数*", 400);
        if (contact)
            throw new DatasetException(
                    "「" + field + "」是联系方式，有人没填、有人共用，不能用来数人；改用账号或编号，没有就数记录数*", 400);
        return m;
    }

    /** The field that tells the same people or things apart: their number, else their account. */
    private static String counted(Data d, String field) {
        String about = DataEaseFieldRules.about(field);
        boolean person = DataEaseFieldRules.person(field);
        DataEaseDatasetProfile.Hints hints = d.profile().hints();
        String found = null;
        for (String f : d.byName().keySet()) {
            if (f.equals(field)
                    || DataEaseFieldRules.contact(f)
                    || hints.blank().contains(f)
                    || d.profile().sparse().contains(f)) continue;
            boolean number = DataEaseFieldRules.identifier(f) || ACCOUNT.matcher(f).find();
            if (!number) continue;
            if (!about.isEmpty() && about.equals(DataEaseFieldRules.about(f))) return f;
            // A phone number has no name of its own in common with the account it belongs to.
            if (found == null && person && DataEaseFieldRules.person(f)) found = f;
        }
        return DataEaseFieldRules.contact(field) || hints.blank().contains(field) ? found : null;
    }

    private static final Pattern ACCOUNT = Pattern.compile("(?i)账号$|工号$|account$|用户名$");

    /**
     * An amount there is on a day, compared between things: the average of the days, as their sum
     * counts the same thing again every day.
     */
    static Measure averaged(Measure m, Consumer<String> notes) {
        if (m == null || m.field() == null || !DataEaseFieldRules.stock(m.field())) return m;
        if (m.agg() != null && Set.of("avg", "max", "min", "count_distinct").contains(m.agg()))
            return m;
        notes.accept("「" + m.field() + "」是每天一份的存量，跨天相加会重复，改用平均");
        return new Measure(m.field(), "avg", m.label(), m.compare(), m.percent());
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
