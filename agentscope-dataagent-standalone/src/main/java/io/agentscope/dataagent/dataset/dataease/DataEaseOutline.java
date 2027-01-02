package io.agentscope.dataagent.dataset.dataease;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Chart;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.DateFilter;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Filter;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Measure;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Paint;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Reading;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Sort;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Trend;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * What a dashboard will show, agreed on before it is made: which charts each dataset gets and
 * whether the date filter covers them. Preview and dashboard are both made from it by {@link
 * #spec()}, so what people see is what they get. It holds names and settings only, never data.
 *
 * @param version grows with every change; a change based on an older version is refused
 * @param undoTo version undo goes back to, null when there is none
 * @param origin who wrote it last as a whole: {@link #MANUAL}, {@link #MODEL} or {@link #RULES}
 * @param lastId number of the newest chart ever added, so ids are not used twice
 * @param theme look of the page, see {@link DataEaseTheme}
 * @param layout how each block is arranged, see {@link DataEaseLayout}
 * @param palette colours of all charts, see {@link DataEasePalette}
 * @param datasets in page order
 * @param charts in page order; KPI cards of every dataset share the top of the page
 * @param notes what the platform corrected in the last change
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record DataEaseOutline(
        int version,
        Integer undoTo,
        Status status,
        String origin,
        int lastId,
        String title,
        String audience,
        Period dateFilter,
        String theme,
        String layout,
        String palette,
        List<Part> datasets,
        List<Item> charts,
        List<String> notes) {
    /** Outlines from before there were looks and layouts have neither. */
    public DataEaseOutline {
        theme = theme == null ? DataEaseTheme.LIGHT.id() : theme;
        layout = layout == null ? DataEaseLayout.OVERVIEW.id() : layout;
        palette = palette == null ? DataEasePalette.FOLLOW.id() : palette;
    }

    static final String MANUAL = "MANUAL";
    static final String MODEL = "MODEL";
    static final String RULES = "RULES";

    public enum Status {
        DRAFT,
        /** People asked for the dashboard; saving it is under way or did not finish. */
        CONFIRMED,
        BUILT
    }

    /** The page's date filter: on or off, and its default period. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Period(
            boolean enabled,
            Integer recent,
            Boolean includeToday,
            String unit,
            String preset,
            String from,
            String to) {
        static final Period DEFAULT = new Period(true, 30, null, "day", null, null, null);

        DateFilter filter(Map<String, String> fields) {
            return new DateFilter(null, fields, recent, includeToday, unit, preset, from, to);
        }

        Period on(boolean value) {
            return new Period(value, recent, includeToday, unit, preset, from, to);
        }
    }

    /**
     * A dataset's block of the page.
     *
     * @param section the block's heading
     * @param dateField date field its charts are filtered by, null without one
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Part(
            String id,
            String name,
            String section,
            String dateField,
            DataEaseDateLink.State dateState) {}

    /**
     * @param dataset dataset id
     * @param question what the chart answers, in the reader's words
     * @param dateFilter whether the page's date filter covers it
     * @param unlinkedTitle title to go back to when the date filter is taken off again
     * @param viewId id of the chart on the finished dashboard
     * @param series category field that splits every bar or line, null for none
     * @param filter conditions of this chart alone, empty for none
     * @param reading axis bounds, marked points and lines
     * @param trend what the cells of an indicator trend show, null for other charts
     * @param paint colours of this chart alone, null when it goes with the page
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Item(
            String id,
            String dataset,
            String type,
            String title,
            String question,
            List<String> dimensions,
            List<Measure> measures,
            Sort sort,
            Integer limit,
            String granularity,
            boolean dateFilter,
            String unlinkedTitle,
            String viewId,
            String series,
            List<Filter> filter,
            Reading reading,
            @JsonInclude(JsonInclude.Include.NON_NULL) Trend trend,
            @JsonInclude(JsonInclude.Include.NON_NULL) Paint paint) {
        /** Outlines from before there were reading aids have none. */
        public Item {
            filter = filter == null ? List.of() : List.copyOf(filter);
            reading = Reading.of(reading);
            trend =
                    !DataEaseIndicatorTrend.is(type)
                            ? null
                            : trend == null
                                    ? new Trend(DataEaseIndicatorTrend.LATEST, List.of())
                                    : trend;
        }

        @JsonIgnore
        boolean kpi() {
            return "indicator".equals(type);
        }

        /** Whether it belongs to the key figures at the top of the page. */
        @JsonIgnore
        boolean key() {
            return kpi() || trend != null;
        }

        /** Places it takes there: one per number. */
        @JsonIgnore
        int cells() {
            return trend != null ? Math.max(1, measures.size()) : kpi() ? 1 : 0;
        }

        /** The same chart with some settings changed. */
        Item with(Consumer<Settings> change) {
            Settings s = new Settings(this);
            change.accept(s);
            return s.item();
        }

        Item titled(String value) {
            return with(s -> s.title = value);
        }

        Item linked(boolean value, String title, String unlinkedTitle) {
            return with(
                    s -> {
                        s.dateFilter = value;
                        s.title = title;
                        s.unlinkedTitle = unlinkedTitle;
                    });
        }

        Item built(String viewId) {
            return with(s -> s.viewId = viewId);
        }

        Chart chart(String section) {
            return new Chart(
                    type,
                    title,
                    dimensions,
                    measures,
                    sort,
                    limit,
                    null,
                    null,
                    granularity,
                    section,
                    dateFilter,
                    dataset,
                    series,
                    filter,
                    reading,
                    trend,
                    paint);
        }
    }

    /** A chart's settings while they are being changed; id and dataset never do. */
    static final class Settings {
        private final String id;
        private final String dataset;
        String type;
        String title;
        String question;
        List<String> dimensions;
        List<Measure> measures;
        Sort sort;
        Integer limit;
        String granularity;
        boolean dateFilter;
        String unlinkedTitle;
        String viewId;
        String series;
        List<Filter> filter;
        Reading reading;
        Trend trend;
        Paint paint;

        private Settings(Item i) {
            id = i.id();
            dataset = i.dataset();
            type = i.type();
            title = i.title();
            question = i.question();
            dimensions = i.dimensions();
            measures = i.measures();
            sort = i.sort();
            limit = i.limit();
            granularity = i.granularity();
            dateFilter = i.dateFilter();
            unlinkedTitle = i.unlinkedTitle();
            viewId = i.viewId();
            series = i.series();
            filter = i.filter();
            reading = i.reading();
            trend = i.trend();
            paint = i.paint();
        }

        private Item item() {
            return new Item(
                    id,
                    dataset,
                    type,
                    title,
                    question,
                    dimensions,
                    measures,
                    sort,
                    limit,
                    granularity,
                    dateFilter,
                    unlinkedTitle,
                    viewId,
                    series,
                    filter,
                    reading,
                    trend,
                    paint);
        }
    }

    Part part(String datasetId) {
        for (Part p : datasets) if (p.id().equals(datasetId)) return p;
        return null;
    }

    Item item(String id) {
        for (Item i : charts) if (i.id().equals(id)) return i;
        return null;
    }

    List<Item> of(String datasetId) {
        return charts.stream().filter(i -> i.dataset().equals(datasetId)).toList();
    }

    /** The same under another name; people may choose it as late as when they publish. */
    DataEaseOutline named(String value) {
        return new DataEaseOutline(
                version,
                undoTo,
                status,
                origin,
                lastId,
                value,
                audience,
                dateFilter,
                theme,
                layout,
                palette,
                datasets,
                charts,
                notes);
    }

    DataEaseOutline status(Status value) {
        return new DataEaseOutline(
                version,
                undoTo,
                value,
                origin,
                lastId,
                title,
                audience,
                dateFilter,
                theme,
                layout,
                palette,
                datasets,
                charts,
                notes);
    }

    DataEaseOutline charts(List<Item> value) {
        return new DataEaseOutline(
                version,
                undoTo,
                status,
                origin,
                lastId,
                title,
                audience,
                dateFilter,
                theme,
                layout,
                palette,
                datasets,
                value,
                notes);
    }

    /** The same with a dashboard's own default period, null when it has no date filter. */
    DataEaseOutline notes(List<String> value) {
        return new DataEaseOutline(
                version,
                undoTo,
                status,
                origin,
                lastId,
                title,
                audience,
                dateFilter,
                theme,
                layout,
                palette,
                datasets,
                charts,
                value);
    }

    DataEaseOutline period(DateFilter f) {
        Period now =
                f == null
                        ? dateFilter.on(false)
                        : new Period(
                                true,
                                f.recent(),
                                f.includeToday(),
                                f.unit(),
                                f.preset(),
                                f.from(),
                                f.to());
        return new DataEaseOutline(
                version, undoTo, status, origin, lastId, title, audience, now, theme, layout,
                palette, datasets, charts, notes);
    }

    DataEaseOutline numbered(int version, Integer undoTo) {
        return new DataEaseOutline(
                version,
                undoTo,
                Status.DRAFT,
                origin,
                lastId,
                title,
                audience,
                dateFilter,
                theme,
                layout,
                palette,
                datasets,
                charts,
                notes);
    }

    // ---- what is drawn ----

    /** Charts in drawing order: key figures first, then block by block. */
    List<Item> drawn() {
        List<Item> out = new ArrayList<>(charts.stream().filter(Item::key).toList());
        for (Part p : datasets)
            charts.stream().filter(i -> !i.key() && i.dataset().equals(p.id())).forEach(out::add);
        return out;
    }

    /** Datasets that have at least one chart. */
    List<Part> used() {
        return datasets.stream().filter(p -> !of(p.id()).isEmpty()).toList();
    }

    /** Whether the page gets a date filter: it is on and there is a chart for it to filter. */
    boolean filtered() {
        return dateFilter.enabled() && charts.stream().anyMatch(Item::dateFilter);
    }

    /** The page in the words of the dashboard builder; charts in the order of {@link #drawn}. */
    DataEaseDashboardSpec spec() {
        boolean several = datasets.size() > 1;
        List<Chart> out = new ArrayList<>();
        for (Item i : drawn())
            out.add(
                    i.chart(
                            i.key()
                                    ? DataEaseDashboardDesigner.KPI
                                    : several ? part(i.dataset()).section() : null));
        DateFilter filter = null;
        if (filtered()) {
            Map<String, String> fields = new LinkedHashMap<>();
            for (Part p : datasets)
                if (of(p.id()).stream().anyMatch(Item::dateFilter))
                    fields.put(p.id(), p.dateField());
            filter = dateFilter.filter(fields);
        }
        return new DataEaseDashboardSpec(
                title, subtitle(filter), filter, out, theme, layout, palette);
    }

    /**
     * Where the numbers come from, the period, and which blocks the period does not touch: a total
     * that ignores the filter must not be read as one of the chosen days.
     */
    private String subtitle(DateFilter filter) {
        List<String> parts = new ArrayList<>();
        parts.add(
                "数据来源："
                        + DataEaseDashboardDesigner.sourceText(
                                used().stream().map(Part::name).toList()));
        if (filter != null) {
            parts.add("默认统计周期：" + DataEaseDashboardDesigner.periodText(filter) + "，可在右侧调整");
            List<String> fixed = new ArrayList<>();
            for (Part p : used())
                if (of(p.id()).stream().noneMatch(Item::dateFilter)) fixed.add(p.section());
            if (!fixed.isEmpty())
                parts.add(
                        "不随日期变化："
                                + (fixed.size() <= 3
                                        ? String.join("、", fixed)
                                        : String.join("、", fixed.subList(0, 3))
                                                + " 等 "
                                                + fixed.size()
                                                + " 个区块"));
        }
        return String.join("　｜　", parts);
    }
}
