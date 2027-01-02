package io.agentscope.dataagent.dataset.dataease;

import com.fasterxml.jackson.databind.JsonNode;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Measure;
import io.agentscope.dataagent.dataset.dataease.DataEaseOutlineEdit.Add;
import io.agentscope.dataagent.dataset.dataease.DataEaseOutlineEdit.Proposal;
import io.agentscope.dataagent.dataset.dataease.DataEaseOutliner.Data;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * An outline from field types and the dataset check alone, for when the model is not there: how
 * many, over time, by its most telling categories. Plain, but every chart has data behind it.
 */
final class DataEaseRuleOutline {
    private static final String ROWS = DataEaseProfiles.ROWS;

    private DataEaseRuleOutline() {}

    /** Charts of a dataset that answers slowly: every one of them is waited for. */
    static final int SLOW = 2;

    static Proposal of(List<Data> datasets, List<String> replace) {
        return of(datasets, datasets, replace, id -> false);
    }

    /** @param page all datasets of the page, those that already have charts included */
    static Proposal of(
            List<Data> page, List<Data> datasets, List<String> replace, Predicate<String> slow) {
        List<Add> charts = new ArrayList<>();
        String growing = growing(page, datasets, d -> DataEaseDateLink.of(d.profile(), null));
        int each = datasets.size() > 6 ? 2 : datasets.size() > 3 ? 3 : DataEaseOutliner.PER_DATASET;
        int cards = datasets.size() > 3 ? 1 : 2;
        int room = DataEaseOutliner.FIGURES;
        for (Data d : datasets) {
            boolean grows = d.id().equals(growing);
            boolean trend = grows || trending(d, DataEaseDateLink.of(d.profile(), null));
            int most = Math.min(room, trend ? most(datasets.size()) : cards);
            List<Add> own = charts(d, most, false, grows);
            // One chart for all key figures leaves the page as long as it was with cards.
            int all = trend ? each - cards + 1 : each;
            if (slow.test(d.id())) all = Math.min(all, SLOW);
            if (own.size() > all) own = own.subList(0, all);
            for (Add a : own)
                if (DataEaseIndicatorTrend.is(a.type())) room -= a.measures().size();
                else if ("indicator".equals(a.type())) room--;
            charts.addAll(own);
        }
        return new Proposal(null, null, null, null, charts, replace, null, null, null);
    }

    /** Key figures of one dataset, by how many share the top of the page. */
    static int most(int datasets) {
        return datasets > 6 ? 1 : datasets > 3 ? 2 : datasets > 1 ? 3 : 4;
    }

    /**
     * Whether the key figures of a dataset are worth following: it is kept by day, or it holds
     * amounts by month. Counting its months would go through all of them.
     */
    static boolean trending(Data d, DataEaseDateLink link) {
        return switch (link.state()) {
            case LINKABLE -> true;
            case MONTHLY -> !counting(d, main(d));
            default -> false;
        };
    }

    /**
     * The list of things whose new ones are followed day by day, so that a page without anything
     * kept by day has an indicator trend too; null when it needs none or has no such list.
     *
     * @param page all datasets of the page
     * @param filling those that get charts now
     */
    static String growing(
            Collection<Data> page, List<Data> filling, Function<Data, DataEaseDateLink> link) {
        if (page.stream().anyMatch(d -> trending(d, link.apply(d)))) return null;
        return filling.stream()
                .filter(d -> !d.profile().hints().idle() && link.apply(d).fresh())
                .filter(d -> !additions(d).isEmpty())
                .map(Data::id)
                .findFirst()
                .orElse(null);
    }

    /** How many things a list has more, the one number of it that came about on the day itself. */
    static List<Measure> additions(Data d) {
        List<Measure> counts = figures(d, 4).stream().filter(m -> counting(d, m)).limit(1).toList();
        // A list that carries amounts is told by those elsewhere; what is new are still its rows.
        return !counts.isEmpty() || !d.byName().containsKey(ROWS)
                ? counts
                : List.of(new Measure(ROWS, "count", null));
    }

    /** Whether a number is a count of rows or of different values, by the dataset or the chart. */
    static boolean counting(Data d, Measure m) {
        if (m == null) return false;
        JsonNode f = m.field() == null ? null : d.byName().get(m.field().trim());
        if (f != null && f.path("agg").asBoolean(false)) return text(f).contains("count(");
        String agg =
                m.agg() == null || m.agg().isBlank()
                        ? f == null ? "count" : DataEaseOutliner.usualAgg(m.field().trim(), f)
                        : m.agg().trim().toLowerCase(java.util.Locale.ROOT);
        return agg.startsWith("count");
    }

    enum Counted {
        PEOPLE,
        THINGS
    }

    /** What a plain count counts, null for any other number: a rate divides by a count, too. */
    static Counted counted(Data d, Measure m) {
        JsonNode f = d.byName().get(m.field().trim());
        boolean formula = f != null && f.path("agg").asBoolean(false);
        if (formula) {
            if (COUNTED.matcher(text(f)).matches()) return Counted.THINGS;
            if (!DISTINCT.matcher(text(f)).matches()) return null;
        } else if (!counting(d, m)) return null;
        boolean people = DataEaseFieldRules.person(m.field()) || m.field().contains("用户");
        return people && !"count".equals(m.agg()) ? Counted.PEOPLE : Counted.THINGS;
    }

    /** The number a dataset is mainly about. */
    static Measure main(Data d) {
        return measures(d).get(0);
    }

    /**
     * The charts for one dataset, most telling first.
     *
     * @param cards most key figures: cells of an indicator trend, or cards
     * @param more also what a first outline leaves out, to choose from
     */
    static List<Add> charts(Data d, int cards, boolean more) {
        return charts(d, cards, more, false);
    }

    /** @param grows see {@link #growing} */
    private static List<Add> charts(Data d, int cards, boolean more, boolean grows) {
        List<Add> out = new ArrayList<>();
        DataEaseDateLink link = DataEaseDateLink.of(d.profile(), null);
        List<Measure> measures = measures(d);
        Measure main = measures.get(0);
        boolean trend = cards > 0 && (grows || trending(d, link));
        if (trend)
            out.add(
                    new Add(
                            DataEaseIndicatorTrend.TYPE,
                            null,
                            grows ? "最近新增了多少，和之前比呢" : "最近怎么样，和之前比呢",
                            d.id(),
                            List.of(link.field()),
                            grows
                                    ? additions(d)
                                    : link.state() == DataEaseDateLink.State.MONTHLY
                                            ? figures(d, cards).stream()
                                                    .filter(m -> !counting(d, m))
                                                    .toList()
                                            : figures(d, cards),
                            null,
                            null,
                            null,
                            null));
        for (Measure m : measures) {
            if (trend || out.size() >= cards) break;
            out.add(add(d, "indicator", List.of(), m, DataEaseWords.ALL_OF_THEM));
        }
        boolean months = link.state() == DataEaseDateLink.State.MONTHLY && counting(d, main);
        if (link.linkable() && !months)
            out.add(add(d, "area", List.of(link.field()), main, "在涨还是在跌"));
        int ranked = 0;
        boolean donut = false;
        String split = null;
        Map<String, Integer> kinds = new java.util.LinkedHashMap<>(d.profile().categories());
        kinds.keySet()
                .removeIf(
                        c ->
                                DataEaseFieldRules.person(c)
                                        || quantity(d, c)
                                        || d.profile().sparse().contains(c)
                                        || d.profile().hints().single().containsKey(c)
                                        || d.profile().hints().shares().contains(c));
        // One value in the sample tells little about the rest, unless there is nothing better.
        if (kinds.values().stream().anyMatch(n -> n > 1)) kinds.values().removeIf(n -> n < 2);
        for (Map.Entry<String, Integer> c : kinds.entrySet()) {
            int values = c.getValue();
            if (split == null) split = c.getKey();
            if (d.profile().inOrder(c.getKey()) != null) {
                if (ranked++ < 2 || more)
                    out.add(add(d, "bar", List.of(c.getKey()), main, "集中在哪一段"));
            } else if (values > 1 && values <= DataEaseOutliner.PIE_VALUES) {
                if (!donut || more)
                    out.add(add(d, "pie-donut", List.of(c.getKey()), main, "由哪几类组成"));
                donut = true;
            } else if (ranked++ < 2 || more) {
                out.add(add(d, "bar-horizontal", List.of(c.getKey()), main, "哪些最多"));
            }
        }
        // One row per category: its second number is as telling as the first.
        if (split != null && measures.size() > 1 && (more || d.profile().summarized()))
            out.add(add(d, "bar-horizontal", List.of(split), measures.get(1), "哪些最多"));
        if (out.size() < 2 || more) {
            List<String> columns = DataEaseOutliner.columns(d);
            if (!columns.isEmpty())
                out.add(
                        new Add(
                                "table-info",
                                null,
                                "具体有哪些",
                                d.id(),
                                columns,
                                null,
                                null,
                                null,
                                null,
                                null));
        }
        return out;
    }

    /** An amount kept as text, such as a duration: its values are no groups, unless it has ranges. */
    private static boolean quantity(Data d, String category) {
        return DataEaseFieldRules.lasting(category) && d.profile().inOrder(category) == null;
    }

    private static Add add(Data d, String type, List<String> dims, Measure m, String question) {
        return new Add(type, null, question, d.id(), dims, List.of(m), null, null, null, null);
    }

    /**
     * What to count, most telling first: plain amounts, else the number of rows; then how many
     * people were involved.
     */
    private static List<Measure> measures(Data d) {
        return measures(d, true);
    }

    /** @param formulas whether a number the dataset's owner worked out may stand for an amount */
    private static List<Measure> measures(Data d, boolean formulas) {
        List<Measure> out = new ArrayList<>();
        Measure people = null;
        boolean rows = false;
        List<String> tallies = d.profile().hints().tallies();
        // Rows that already stand for many are told by the number they carry.
        for (String name : tallies) if (out.size() < 2) out.add(new Measure(name, "sum", null));
        for (JsonNode f : d.fields().path("quotaList")) {
            String name = f.path("name").asText();
            if (tallies.contains(name)) continue;
            int type = f.path("deType").asInt();
            if (ROWS.equals(name)) rows = true;
            else if (!formulas && f.path("agg").asBoolean(false)) continue;
            else if (people == null
                    && (name.endsWith("_copy") || name.endsWith("_数量"))
                    && DataEaseFieldRules.person(name))
                people = new Measure(name, "count_distinct", null);
            else if ((type == 2 || type == 3)
                    && DataEaseFieldRules.additive(name)
                    && out.size() < 2) out.add(new Measure(name, "sum", null));
        }
        // "How many used it" next to "how often": the log's own user id does for the first.
        if (people == null && DataEaseFieldRules.events(d.name())) people = users(d);
        // An event log counts events first, whatever numbers it carries along.
        if (rows) {
            Measure count = new Measure(ROWS, "count", null);
            if (out.isEmpty()
                    || DataEaseFieldRules.events(d.name())
                            && !d.profile().summarized()
                            && tallies.isEmpty()) out.add(0, count);
        }
        if (people != null) out.add(Math.min(1, out.size()), people);
        if (out.isEmpty()) out.add(new Measure(ROWS, "count", null));
        return out;
    }

    /**
     * The key figures of a dataset, most telling first: how many, how many people, what its owner
     * worked out in it, then other amounts. A formula in the dataset is its owner's own name for a
     * number, so it goes before the platform's count of the same.
     */
    static List<Measure> figures(Data d, int most) {
        List<Measure> plain = measures(d, false);
        List<Measure> out = new ArrayList<>();
        Measure rows = null;
        Measure people = null;
        for (JsonNode f : d.fields().path("quotaList")) {
            if (!formula(f)) continue;
            String text = text(f);
            String name = f.path("name").asText();
            if (rows == null && COUNTED.matcher(text).matches())
                rows = new Measure(name, null, null);
            if (people == null
                    && DISTINCT.matcher(text).matches()
                    && (DataEaseFieldRules.person(name) || name.contains("用户")))
                people = new Measure(name, null, null);
        }
        for (Measure m : plain) {
            boolean who = "count_distinct".equals(m.agg());
            if (ROWS.equals(m.field()) && rows != null) out.add(rows);
            else out.add(who && people != null ? people : m);
        }
        if (people != null && !out.contains(people)) out.add(Math.min(1, out.size()), people);
        int basic = 1;
        if (out.size() > 1
                && (out.get(1).equals(people) || "count_distinct".equals(out.get(1).agg())))
            basic = 2;
        for (Measure m : formulas(d)) if (!m.equals(rows) && !m.equals(people)) out.add(basic++, m);
        Set<String> seen = new HashSet<>();
        return out.stream().filter(m -> seen.add(m.field())).limit(Math.max(1, most)).toList();
    }

    private static final int FORMULAS = 2;
    private static final Pattern COUNTED = Pattern.compile("count\\((1|\\*|\\[[^\\]]+])\\)");
    private static final Pattern DISTINCT = Pattern.compile("count\\(distinct\\(?\\[[^\\]]+]\\)+");
    private static final Pattern TIME = Pattern.compile("时间|日期|(?i)date|time$");

    /**
     * Numbers the dataset's owner defined as a formula over totals: rates first, which nothing
     * else can work out right by day, then the others in the dataset's order. Plain counts are
     * left out, the platform has them already.
     */
    static List<Measure> formulas(Data d) {
        List<Measure> rates = new ArrayList<>();
        List<Measure> averages = new ArrayList<>();
        List<Measure> others = new ArrayList<>();
        for (JsonNode f : d.fields().path("quotaList")) {
            if (!formula(f)) continue;
            String text = text(f);
            String name = f.path("name").asText();
            if (COUNTED.matcher(text).matches() || DISTINCT.matcher(text).matches()) continue;
            // "平均任务时长" is no share of anything: it comes after "成功率".
            boolean average = name.contains("平均") || name.contains("均价");
            (!DataEaseFieldRules.ratio(name) ? others : average ? averages : rates)
                    .add(new Measure(name, null, null));
        }
        rates.addAll(averages);
        rates.addAll(others);
        return rates.stream().limit(FORMULAS).toList();
    }

    /** A formula DataEase can work out and compare by period: a number, without a window. */
    private static boolean formula(JsonNode f) {
        int type = f.path("deType").asInt();
        return f.path("agg").asBoolean(false)
                && (type == 2 || type == 3)
                && !TIME.matcher(f.path("name").asText()).find()
                && !text(f).contains("over(");
    }

    /** The formula without spaces; DataEase hands it out encoded. */
    private static String text(JsonNode f) {
        String raw = f.path("originName").asText("");
        try {
            String plain = new String(Base64.getDecoder().decode(raw), StandardCharsets.UTF_8);
            if (plain.contains("[") || plain.contains("(")) raw = plain;
        } catch (IllegalArgumentException e) {
            // Not encoded.
        }
        return raw.replaceAll("\\s+", "").toLowerCase(java.util.Locale.ROOT);
    }

    /** Who did it, counted by id rather than by a name two people may share. */
    private static Measure users(Data d) {
        String found = null;
        for (JsonNode f : d.fields().path("dimensionList")) {
            String name = f.path("name").asText();
            if (f.path("deType").asInt() == 1
                    || !DataEaseFieldRules.person(name)
                    || DataEaseFieldRules.contact(name)
                    || d.profile().hints().blank().contains(name)
                    || DataEaseFieldRules.dateRole(name) != DataEaseFieldRules.DateRole.BUSINESS
                    || d.profile().sparse().contains(name)) continue;
            if (DataEaseFieldRules.identifier(name))
                return new Measure(name, "count_distinct", null);
            if (found == null) found = name;
        }
        return found == null ? null : new Measure(found, "count_distinct", null);
    }
}
