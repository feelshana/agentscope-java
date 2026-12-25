package io.agentscope.dataagent.dataset.dataease;

import com.fasterxml.jackson.databind.JsonNode;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Measure;
import io.agentscope.dataagent.dataset.dataease.DataEaseOutlineEdit.Add;
import io.agentscope.dataagent.dataset.dataease.DataEaseOutlineEdit.Proposal;
import io.agentscope.dataagent.dataset.dataease.DataEaseOutliner.Data;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * An outline from field types and the dataset check alone, for when the model is not there: how
 * many, over time, by its most telling categories. Plain, but every chart has data behind it.
 */
final class DataEaseRuleOutline {
    private static final String ROWS = DataEaseProfiles.ROWS;

    private DataEaseRuleOutline() {}

    static Proposal of(List<Data> datasets, List<String> replace, LocalDate today) {
        List<Add> charts = new ArrayList<>();
        int each = datasets.size() > 6 ? 2 : datasets.size() > 3 ? 3 : DataEaseOutliner.PER_DATASET;
        int cards = datasets.size() > 3 ? 1 : 2;
        int kpis = 0;
        for (Data d : datasets) {
            List<Add> own = charts(d, today, kpis >= DataEaseOutliner.KPIS ? 0 : cards, false);
            if (own.size() > each) own = own.subList(0, each);
            kpis += (int) own.stream().filter(a -> "indicator".equals(a.type())).count();
            charts.addAll(own);
        }
        return new Proposal(null, null, null, null, charts, replace, null, null);
    }

    /** The number a dataset is mainly about. */
    static Measure main(Data d) {
        return measures(d).get(0);
    }

    /**
     * The charts for one dataset, most telling first.
     *
     * @param cards most KPI cards
     * @param more also what a first outline leaves out, to choose from
     */
    static List<Add> charts(Data d, LocalDate today, int cards, boolean more) {
        List<Add> out = new ArrayList<>();
        DataEaseDateLink link = DataEaseDateLink.of(d.profile(), null, today);
        List<Measure> measures = measures(d);
        Measure main = measures.get(0);
        for (Measure m : measures) {
            if (out.size() >= cards) break;
            out.add(add(d, "indicator", List.of(), m, "一共有多少"));
        }
        if (link.linkable()) out.add(add(d, "area", List.of(link.field()), main, "在涨还是在跌"));
        int ranked = 0;
        boolean donut = false;
        String split = null;
        for (Map.Entry<String, Integer> c : d.profile().categories().entrySet()) {
            int values = c.getValue();
            if (values < 2
                    || DataEaseFieldRules.person(c.getKey())
                    || d.profile().sparse().contains(c.getKey())) continue;
            if (split == null) split = c.getKey();
            if (values <= DataEaseOutliner.PIE_VALUES) {
                if (!donut || more)
                    out.add(add(d, "pie-donut", List.of(c.getKey()), main, "由哪几类组成"));
                donut = true;
            } else if (ranked++ < 2 || more) {
                out.add(add(d, "bar-horizontal", List.of(c.getKey()), main, "哪些最多"));
            }
        }
        // One row per category: its second number is as telling as the first.
        if (split != null && measures.size() > 1 && (more || summarized(d.profile())))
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
                                100,
                                null,
                                null));
        }
        return out;
    }

    private static Add add(Data d, String type, List<String> dims, Measure m, String question) {
        return new Add(type, null, question, d.id(), dims, List.of(m), null, null, null, null);
    }

    /** Whether the dataset holds totals already, one row for each value of a category. */
    static boolean summarized(DataEaseDatasetProfile p) {
        return p.rows() != null
                && p.categories().values().stream()
                        .anyMatch(v -> v < DataEaseDatasetProfile.MANY && v >= p.rows());
    }

    /**
     * What to count, most telling first: plain amounts, else the number of rows; then how many
     * people were involved.
     */
    private static List<Measure> measures(Data d) {
        List<Measure> out = new ArrayList<>();
        Measure people = null;
        boolean rows = false;
        for (JsonNode f : d.fields().path("quotaList")) {
            String name = f.path("name").asText();
            int type = f.path("deType").asInt();
            if (ROWS.equals(name)) rows = true;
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
            if (out.isEmpty() || DataEaseFieldRules.events(d.name()) && !summarized(d.profile()))
                out.add(0, count);
        }
        if (people != null) out.add(Math.min(1, out.size()), people);
        if (out.isEmpty()) out.add(new Measure(ROWS, "count", null));
        return out;
    }

    /** Who did it, counted by id rather than by a name two people may share. */
    private static Measure users(Data d) {
        String found = null;
        for (JsonNode f : d.fields().path("dimensionList")) {
            String name = f.path("name").asText();
            if (f.path("deType").asInt() == 1
                    || !DataEaseFieldRules.person(name)
                    || DataEaseFieldRules.dateRole(name) != DataEaseFieldRules.DateRole.BUSINESS
                    || d.profile().sparse().contains(name)) continue;
            if (DataEaseFieldRules.identifier(name))
                return new Measure(name, "count_distinct", null);
            if (found == null) found = name;
        }
        return found == null ? null : new Measure(found, "count_distinct", null);
    }
}
