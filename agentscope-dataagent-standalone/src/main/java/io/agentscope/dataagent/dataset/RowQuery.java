package io.agentscope.dataagent.dataset;

import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * spec165: turns the user's own words of a {@code query_cube} call into the conditions of one
 * existing row. The model says which listed wording or name each word means ({@link RowChoices}),
 * never columns; every word of the question must have a basis, and a question the table cannot answer exactly is refused with what can be asked.
 */
public final class RowQuery {

    /** {@code term:eq:word=wording}: a wording people configured; the platform holds its path. */
    static final String TERM = RowChoices.TERM;

    /** {@code value:eq:word=name}: a name of the data the model chose from the listed ones. */
    static final String VALUE = RowChoices.VALUE;

    /** {@code none:eq:word}: nothing listed means this word. */
    static final String NONE = RowChoices.NONE;

    /** The pseudo filter carrying the words that limit the data. */
    static final String SAID = "said";

    /** Words of the question that belong to another query of the same answer. */
    static final String REST = "rest";

    /** Words of the question that do not limit the data. */
    static final String IGNORE = "ignore";

    private static final Set<String> SELECTING = Set.of("in", "eq");
    private static final int MAX_PLACES = 8;

    private RowQuery() {}

    /**
     * What the user wrote: the current question, what they wrote before, and names shown to them
     * by earlier queries of this turn (a drill-down picks one of those). A null question skips the
     * comparison with the original words. {@code latest} is the table's newest period right now;
     * without it the newest period at publication is used. Nothing of earlier refusals is kept:
     * the same query always meets the same answer (spec171, ADR0176).
     */
    public record Asked(String question, List<String> earlier, Set<String> shown, String latest) {
        public static final Asked NOTHING = new Asked(null, List.of(), Set.of());

        public Asked(String question, List<String> earlier, Set<String> shown) {
            this(question, earlier, shown, null);
        }

        boolean now(String word) {
            return QuestionWords.normalize(question).contains(QuestionWords.normalize(word));
        }

        boolean before(String word) {
            String w = QuestionWords.normalize(word);
            return earlier.stream().anyMatch(e -> QuestionWords.normalize(e).contains(w))
                    || shown.stream().anyMatch(s -> QuestionWords.normalize(s).equals(w));
        }
    }

    /** spec170: the periods to try without a time in the question, newest first (spec181). */
    static List<String> probedPeriods(CaliberList.Time time, LocalDate today) {
        return DefaultPeriods.candidates(time.grain(), today).stream()
                .map(day -> CaliberCompiler.periodValue(time, day))
                .toList();
    }

    /**
     * spec170: one point query per probed period on the table's overall row, newest first; the
     * first returning a row is the latest period. Empty when the Cube has no period, or {@code
     * unlessDated} and the query says when.
     */
    public static List<Map<String, Object>> latestProbes(
            Path published, Map<String, Object> args, boolean unlessDated, LocalDate today) {
        Map<String, Object> base = latestQuery(published, args, unlessDated);
        if (base == null) return List.of();
        String listPath = CaliberQueryGate.listPath(published, String.valueOf(args.get("cube")));
        CaliberList list = CaliberQueryGate.list(published, listPath);
        List<Map<String, Object>> out = new ArrayList<>();
        for (String period : probedPeriods(list.scenario().time(), today)) {
            Map<String, Object> probe = new LinkedHashMap<>(base);
            List<String> filters = new ArrayList<>();
            filters.add(CaliberCompiler.PERIOD + ":eq:" + period);
            filters.addAll(CaliberList.texts(base.get("filters")));
            probe.put("filters", filters);
            out.add(probe);
        }
        return out;
    }

    /** The period a probe from {@link #latestProbes} asks for. */
    public static String probedPeriod(Map<String, Object> probe) {
        String first = CaliberList.texts(probe.get("filters")).get(0);
        return first.substring(first.lastIndexOf(':') + 1);
    }

    /** The overall row grouped by period, before a period is chosen. */
    private static Map<String, Object> latestQuery(
            Path published, Map<String, Object> args, boolean unlessDated) {
        if (args == null
                || unlessDated
                        && CaliberList.texts(args.get("filters")).stream()
                                .anyMatch(f -> f.startsWith(CaliberCompiler.PERIOD + ":")))
            return null;
        String cube = CaliberList.text(args.get("cube"));
        String listPath = CaliberQueryGate.listPath(published, cube);
        CaliberList list = listPath == null ? null : CaliberQueryGate.list(published, listPath);
        if (list == null || list.scenario().time() == null) return null;
        if (list.lookup() == null) {
            // Grouped by period alone: a row comes back exactly when the period has any.
            CaliberList.Measure any = list.scenario().defaultMeasure();
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("cube", cube);
            out.put(
                    "measures",
                    List.of((any == null ? list.scenario().measures().get(0) : any).name()));
            out.put("dimensions", List.of(CaliberCompiler.PERIOD));
            out.put("limit", 1);
            return out;
        }
        RowCatalogs.Loaded loaded = RowCatalogs.load(published, listPath);
        if (loaded == null) return null;
        NameCatalog.Location overall = loaded.catalog().locate(List.of(), Map.of());
        if (overall.kind() != NameCatalog.Kind.ONE) return null;
        CaliberList.Measure primary = list.scenario().defaultMeasure();
        Map<String, Object> out =
                query(
                        Map.of("cube", cube),
                        List.of(CaliberCompiler.PERIOD),
                        List.of(),
                        loaded.catalog(),
                        CaliberRows.dimensions(list, DimensionDictionary.read(published, listPath)),
                        overall.cells());
        out.put(
                "measures",
                List.of((primary == null ? list.scenario().measures().get(0) : primary).name()));
        out.put("limit", 1);
        return out;
    }

    /** spec181: whether the query asks for a period after the default one. */
    public static boolean afterDefault(Path published, Map<String, Object> args, LocalDate today) {
        String listPath = CaliberQueryGate.listPath(published, CaliberList.text(args.get("cube")));
        CaliberList list = listPath == null ? null : CaliberQueryGate.list(published, listPath);
        if (list == null || list.scenario().time() == null) return false;
        String expected = DefaultPeriods.expected(list.scenario().time(), today);
        return beyondLatest(args, expected) != null;
    }

    /** A note when the query asks for periods the table does not have yet, or null. */
    public static String beyondLatest(Map<String, Object> args, String latest) {
        if (latest == null) return null;
        for (String filter : CaliberList.texts(args.get("filters"))) {
            String[] p = filter.split(":", 3);
            if (p.length < 3 || !CaliberCompiler.PERIOD.equals(p[0])) continue;
            for (String v : p[2].split(","))
                if (v.strip().length() == latest.length() && v.strip().compareTo(latest) > 0)
                    return "\n\n**数据日期（平台）：** 本表最新一期是 "
                            + latest
                            + "，晚于它的日期还没有数据。用户没说日期时，去掉 period"
                            + " 重查，平台会取最新一期；用户说的是“最近”“昨天”这类相对时间时，以最新一期和它的上一期来回答（含原因分析），并说明数据截至哪一期。";
        }
        return null;
    }

    /** A shorter word is too common to point at an indicator whose name holds it. */
    private static final int SHORTEST_INSIDE = 4;

    /**
     * spec170: the other table and column holding a value this table lacks, as a hint for the
     * model, or null. Only facts of the published catalogs; the model chooses the table.
     */
    static String elsewhere(Path published, String calledPath, String value) {
        String v = QuestionWords.normalize(value);
        for (Map.Entry<String, String> e : CaliberCompiler.lists(published).entrySet()) {
            if (e.getKey().equals(calledPath)) continue;
            CaliberList list = CaliberList.parse(e.getKey(), e.getValue()).list();
            if (list == null) continue;
            if (list.lookup() == null) {
                for (CaliberList.Caliber c : list.calibers()) {
                    List<String> said = new ArrayList<>(c.synonyms());
                    said.add(c.name());
                    // A word written inside an indicator's name points there too (总播放时长).
                    if (said.stream()
                            .map(QuestionWords::normalize)
                            .anyMatch(
                                    x ->
                                            x.equals(v)
                                                    || v.length() >= SHORTEST_INSIDE
                                                            && x.contains(v)))
                        return "「"
                                + value
                                + "」是 "
                                + list.cubeName()
                                + " 的口径「"
                                + c.name()
                                + "」，不在本表；用户问的是它时改查那张表，不要用本表的数代替。";
                }
                continue;
            }
            RowCatalogs.Loaded loaded = RowCatalogs.load(published, e.getKey());
            if (loaded == null) continue;
            for (Map.Entry<String, Set<String>> n : loaded.catalog().names().entrySet()) {
                if (!QuestionWords.normalize(n.getKey()).equals(v)) continue;
                List<CaliberRows.Dimension> dims =
                        CaliberRows.dimensions(
                                list, DimensionDictionary.read(published, e.getKey()));
                return "「"
                        + n.getKey()
                        + "」不在本表，在 "
                        + list.cubeName()
                        + " 的"
                        + labels(dims, List.copyOf(n.getValue()))
                        + "；用户问的是它时改查那张表。";
            }
        }
        return null;
    }

    static CaliberQueryGate.PreparedQuery prepare(
            Path published,
            String listPath,
            CaliberList list,
            DimensionDictionary dict,
            Map<String, Object> args,
            Asked asked) {
        RowCatalogs.Loaded loaded = RowCatalogs.load(published, listPath);
        if (loaded == null) return refuse(args, "本表的名称目录缺失，暂时不能查询，请联系知识库管理者重新发布。");
        NameCatalog catalog = loaded.catalog();
        List<CaliberRows.Dimension> dimensions = CaliberRows.dimensions(list, dict);
        // spec169: a structured plan is translated into the choices below; its words are
        // checked, the rest of the question is not read word by word.
        PlanArgs.Plan plan = PlanArgs.planned(args) ? PlanArgs.read(args, dimensions) : null;
        if (plan != null) {
            if (plan.refusal() != null) return refuse(plan.args(), plan.refusal());
            args = plan.args();
        }
        Map<String, List<String>> words = new LinkedHashMap<>();
        for (String k : List.of(SAID, REST, IGNORE)) words.put(k, new ArrayList<>());
        List<String> periods = new ArrayList<>();
        RowChoices choices = new RowChoices();
        for (String filter : CaliberList.texts(args.get("filters"))) {
            if (choices.accept(filter)) continue;
            String[] p = filter.split(":", 3);
            List<String> into = words.get(p[0].strip());
            if (CaliberCompiler.PERIOD.equals(p[0].strip())) periods.add(filter);
            else if (into != null && p.length == 3 && SELECTING.contains(p[1])) {
                for (String v : p[2].split("[,，、]")) if (!v.isBlank()) into.add(v.strip());
            } else
                return refuse(
                        args,
                        "本指标不接受列条件「"
                                + filter
                                + "」。限定范围的词写进 scope（{mention: 用户原词, value: 本表原值}），由平台确定条件；时间写"
                                + " period。");
        }
        List<String> grouped = new ArrayList<>();
        List<String> plain = new ArrayList<>();
        for (String d : CaliberList.texts(args.get("dimensions"))) {
            // Written as in groupBy: a dimension's name, column or label, or a word for the period.
            String name = PlanArgs.groupName(dimensions, d);
            if (name == null) return refuse(args, PlanArgs.unknownGroup(dimensions, d));
            CaliberRows.Dimension of =
                    dimensions.stream().filter(x -> x.name().equals(name)).findFirst().orElse(null);
            List<String> into = of == null ? plain : grouped;
            String member = of == null ? name : of.column();
            if (!into.contains(member)) into.add(member);
        }

        Map<String, String> defaults = list.lookup().defaults();
        QuestionWords vocabulary = vocabulary(published, listPath, list, dict, catalog, Map.of());
        String misread =
                choices.resolve(
                        vocabulary,
                        catalog,
                        asked,
                        v -> elsewhere(published, listPath, v),
                        !periods.isEmpty(),
                        w ->
                                QuestionCoverage.of(
                                                w,
                                                own(list, dict, catalog, dimensions),
                                                List.of(),
                                                true,
                                                Set.of(),
                                                List.of())
                                        .none());
        if (misread != null)
            return refuse(
                    args,
                    misread
                            + (misread.startsWith(RowChoices.ABSENT)
                                    ? choices(catalog, dimensions) + seen(loaded)
                                    : ""));
        // Each word of the user with the conditions it stands for, in the order written.
        Map<String, List<NameCatalog.Pin>> meant = new LinkedHashMap<>();
        Map<String, Grounding.Source> sources = new LinkedHashMap<>(choices.sources());
        Map<String, String> values = new LinkedHashMap<>(choices.chosen());
        List<String> carried = new ArrayList<>();
        for (String word : choices.words()) {
            meant.put(word, choices.meanings().get(word));
            if (asked.question() != null && !asked.now(word)) carried.add(word);
        }
        // The older writing passes the model's own phrases; each is read into this table's names.
        for (String phrase : words.get(SAID)) {
            QuestionWords.Reading r = vocabulary.read(phrase);
            List<String> unknown = new ArrayList<>(r.unexplained());
            r.tokens().stream()
                    .filter(t -> t.role() == QuestionWords.Role.ELSEWHERE)
                    .forEach(t -> unknown.add(t.text()));
            if (!unknown.isEmpty())
                return refuse(
                        args,
                        unexplained(vocabulary, catalog, dimensions, unknown)
                                + String.join(
                                        "",
                                        unknown.stream()
                                                .map(w -> elsewhere(published, listPath, w))
                                                .filter(java.util.Objects::nonNull)
                                                .toList()));
            for (QuestionWords.Token t : r.conditionTokens()) {
                if (asked.question() != null && !asked.now(t.text())) {
                    if (!asked.before(t.text()))
                        return refuse(
                                args,
                                "「"
                                        + t.text()
                                        + "」不在用户的原话里。mention 只能写用户说过的词，不能换说法或自行补充；对不上时先问用户指的是什么。");
                    carried.add(t.text());
                }
                meant.put(t.text(), t.word().conditions());
                sources.put(
                        t.text(),
                        t.word().basis() == QuestionWords.Basis.CONFIRMED
                                        && !t.word().conditions().stream()
                                                .allMatch(
                                                        c ->
                                                                QuestionWords.normalize(c.value())
                                                                        .equals(
                                                                                QuestionWords
                                                                                        .normalize(
                                                                                                t
                                                                                                        .text())))
                                ? Grounding.Source.ALIAS
                                : Grounding.Source.USER);
            }
        }
        List<NameCatalog.Pin> pins = new ArrayList<>();
        List<String> used = new ArrayList<>();
        meant.forEach(
                (word, conditions) -> {
                    if (conditions.isEmpty()) return;
                    used.add(word);
                    pins.addAll(conditions);
                });
        List<String> notes = new ArrayList<>();
        choices.mapped()
                .forEach(
                        (word, name) ->
                                notes.add(
                                        "「"
                                                + word
                                                + "」按清单名称「"
                                                + name
                                                + "」取数，这是你按意思做的对应，字面上并不相同：回答开头写明“"
                                                + word
                                                + "按"
                                                + name
                                                + "统计”，让用户能马上看出是否对上。"));
        choices.replaced()
                .forEach(
                        (word, value) ->
                                notes.add(
                                        "「"
                                                + word
                                                + "」是知识库里人配置的业务叫法，已按它的条件取数，没有用你写的「"
                                                + value
                                                + "」：回答按「"
                                                + word
                                                + "」说明统计范围，不要写成按「"
                                                + value
                                                + "」统计。"));
        List<String> unused = new ArrayList<>();
        List<String> written = new ArrayList<>();
        if (asked.question() != null) {
            written.addAll(meant.keySet());
            written.addAll(values.values());
            written.addAll(words.get(REST));
            written.addAll(words.get(IGNORE));
            written.addAll(own(list, dict, catalog, dimensions));
            // spec171: the values of a grouped column are what the query lists, so they are used.
            catalog.names()
                    .forEach(
                            (name, columns) -> {
                                if (columns.stream()
                                        .anyMatch(
                                                c ->
                                                        grouped.stream()
                                                                .anyMatch(c::equalsIgnoreCase)))
                                    written.add(name);
                            });
            Set<String> names = new LinkedHashSet<>(catalog.names().keySet());
            CaliberRows.wordings(list, dict)
                    .forEach(
                            (w, conditions) -> {
                                if (!conditions.isEmpty()) names.add(w);
                            });
            QuestionCoverage.Gaps gaps =
                    QuestionCoverage.of(
                            asked.question(),
                            written,
                            plan == null
                                    ? List.of()
                                    : java.util.Arrays.asList(
                                            plan.analysis(),
                                            plan.assumptions(),
                                            String.join(" ", words.get(REST))),
                            !periods.isEmpty(),
                            names,
                            meant.keySet());
            if (!gaps.dates().isEmpty())
                return refuse(
                        args,
                        "用户说了时间「"
                                + String.join("」「", gaps.dates())
                                + "」，请在 filters 中加上 period 条件后重查，写法见本指标 period 维度的说明。");
            // spec171 (ADR0176): the platform does not read the question word by word; what the
            // model leaves out is its own declaration, said in the answer, and measured by evals.
            unused.addAll(words.get(IGNORE));
            if (!unused.isEmpty())
                notes.add("原话中的「" + String.join("」「", unused) + "」没有用作筛选条件（未使用）：回答开头说明本次没有按它统计。");
        }
        if (plan != null) {
            String misplaced = PlanArgs.pin(plan.scope(), catalog, dimensions, pins);
            if (misplaced != null) return refuse(args, misplaced);
            notes.addAll(PlanArgs.notes(plan, choices.replaced().keySet()));
        }

        NameCatalog.Location place = catalog.locate(pins, defaults);
        String object = used.isEmpty() ? "整体" : String.join("、", used);
        if (place.kind() == NameCatalog.Kind.NONE)
            return refuse(args, missing(list, dict, catalog, defaults, used, meant) + seen(loaded));
        boolean several = place.kind() == NameCatalog.Kind.SEVERAL;
        // spec180: no summary row for the object, only its parts: list them instead of asking.
        Set<String> parts = several ? catalog.parts(place.cells(), grouped, pins) : null;
        List<NameCatalog.Cell> listed =
                parts == null
                        ? List.of()
                        : listed(catalog, place.cells(), parts, grouped, pins, defaults);
        // spec181: what one query cannot read exactly is read by several, one per level.
        List<List<NameCatalog.Cell>> blocks = parts == null ? List.of() : blocks(catalog, listed);
        if (blocks.isEmpty()) parts = null;
        if (several && parts == null && (!grouped.isEmpty() || place.cells().size() > MAX_PLACES))
            return refuse(
                    args,
                    "「"
                            + object
                            + "」在本表有 "
                            + place.cells().size()
                            + " 处，含义不同，不能替用户选：\n"
                            + places(list, dict, place.cells())
                            + "\n请列给用户选择，用户选定后把他补充的词一起写进 filters。");
        if (!several) {
            String narrowed =
                    narrowed(list, dict, catalog, defaults, pins, place.cells().get(0), used);
            if (narrowed != null) return refuse(args, narrowed);
        }

        CaliberQueryGate.DefaultPeriod period = null;
        if (periods.isEmpty()) {
            period =
                    defaultPeriod(
                            list.scenario().time(),
                            loaded,
                            asked.latest() == null ? loaded.last() : asked.latest(),
                            plain.contains(CaliberCompiler.PERIOD),
                            asked.latest() == null);
            if (period.from().equals(period.to()))
                periods.add(CaliberCompiler.PERIOD + ":eq:" + period.to());
            else {
                periods.add(CaliberCompiler.PERIOD + ":gte:" + period.from());
                periods.add(CaliberCompiler.PERIOD + ":lte:" + period.to());
            }
        }

        NameCatalog.Cell cell = place.cells().get(0);
        Map<String, Object> total = query(args, plain, periods, catalog, dimensions, List.of(cell));
        Map<String, Object> main = total;
        List<CaliberQueryGate.Companion> companions = new ArrayList<>();
        List<String> shownBy = grouped;
        if (parts != null) {
            main = query(args, plain, periods, catalog, dimensions, blocks.get(0));
            for (List<NameCatalog.Cell> more : blocks.subList(1, blocks.size()))
                companions.add(
                        new CaliberQueryGate.Companion(
                                "没有汇总行、只能列到下一级的部分",
                                query(args, plain, periods, catalog, dimensions, more)));
            List<NameCatalog.Cell> wholes =
                    place.cells().stream().filter(c -> !listed.contains(c)).toList();
            for (NameCatalog.Cell w : wholes)
                companions.add(
                        new CaliberQueryGate.Companion(
                                "不拆分的总数：" + RowCatalogs.label(list, dict, w),
                                query(args, plain, periods, catalog, dimensions, List.of(w))));
            Set<String> shown = new LinkedHashSet<>(parts);
            shown.addAll(grouped);
            shownBy = List.copyOf(shown);
            notes.add(
                    "「"
                            + object
                            + "」在表里没有总数行，上面按"
                            + labels(dimensions, shownBy)
                            + "逐个列出：回答时直接逐个给出数值，写明表里没有总数、各项可能重叠不能相加，不要自行合计，也不用再问用户指哪一个。");
        } else if (!grouped.isEmpty()) {
            List<NameCatalog.Cell> split = catalog.split(pins, defaults, grouped);
            if (split.isEmpty()) {
                List<String> able =
                        grouped.size() < 2
                                ? List.of()
                                : grouped.stream()
                                        .filter(
                                                c ->
                                                        !catalog.split(pins, defaults, List.of(c))
                                                                .isEmpty())
                                        .toList();
                // spec171 P3: the facts of what this object can be split by, so a step of an
                // analysis tries another dimension instead of giving up.
                List<String> others =
                        able.isEmpty()
                                ? dimensions.stream()
                                        .map(CaliberRows.Dimension::column)
                                        .filter(c -> !grouped.contains(c))
                                        .filter(
                                                c ->
                                                        catalog.split(pins, defaults, List.of(c))
                                                                        .size()
                                                                > 1)
                                        .toList()
                                : List.of();
                return refuse(
                        args,
                        "表里没有把「"
                                + object
                                + "」"
                                + (grouped.size() > 1 ? "同时" : "")
                                + "按"
                                + labels(dimensions, grouped)
                                + "拆开的数据。"
                                + (!able.isEmpty()
                                        ? "每次只按一个维度时，可以按" + labels(dimensions, able) + "拆开。"
                                        : others.isEmpty()
                                                ? "这个对象在本表里不能按任何维度拆开，去掉分组可以查总数。"
                                                : "它在本表里能按"
                                                        + labels(dimensions, others)
                                                        + "拆开；去掉分组可以查总数。")
                                + "用户没要求拆开时不要分组。");
            }
            main = query(args, plain, periods, catalog, dimensions, split);
            // Even a single group is shown with the value it is grouped by.
            List<String> group = new ArrayList<>(CaliberList.texts(main.get("dimensions")));
            for (CaliberRows.Dimension d : dimensions)
                if (grouped.contains(d.column()) && !group.contains(d.name())) group.add(d.name());
            main.put("dimensions", group);
            total.remove("order_by");
            total.remove("limit");
            companions.add(new CaliberQueryGate.Companion("不拆分的总数（各组可能重叠，不能用各组相加代替）", total));
        }
        if (several && parts == null) {
            notes.add(
                    "「"
                            + object
                            + "」在表里有 "
                            + place.cells().size()
                            + " 处，含义不同：回答时逐个列出位置和数值，不选其中一个，也不相加，并请用户说明指哪一个；用户用维度名说明时，把维度名和取值一起写（value:eq:维度名=取值）。第"
                            + " 1 处："
                            + RowCatalogs.label(list, dict, cell)
                            + "（上面的结果）。");
            for (int i = 1; i < place.cells().size(); i++) {
                NameCatalog.Cell next = place.cells().get(i);
                companions.add(
                        new CaliberQueryGate.Companion(
                                "第 " + (i + 1) + " 处：" + RowCatalogs.label(list, dict, next),
                                query(args, plain, periods, catalog, dimensions, List.of(next))));
            }
        } else if (parts == null)
            notes.add(
                    "统计范围："
                            + RowCatalogs.label(list, dict, cell)
                            + (used.isEmpty() ? "" : "（按用户原词“" + String.join("”“", used) + "”）")
                            + "。回答时用业务语言写明统计范围。");
        if (!carried.isEmpty()) notes.add("「" + String.join("、", carried) + "」沿用上文，回答时写明。");
        Grounding grounding =
                grounding(
                        list,
                        dimensions,
                        catalog,
                        shownBy,
                        cell,
                        meant,
                        sources,
                        defaults,
                        unused,
                        loaded,
                        periods,
                        period);
        return new CaliberQueryGate.PreparedQuery(main, period, null, notes, companions, grounding);
    }

    /**
     * spec170: where each condition of the located row came from: the user's word as written, an
     * alias, the model's reading, a configured default, or an upper level the catalog adds.
     */
    private static Grounding grounding(
            CaliberList list,
            List<CaliberRows.Dimension> dimensions,
            NameCatalog catalog,
            List<String> grouped,
            NameCatalog.Cell cell,
            Map<String, List<NameCatalog.Pin>> meant,
            Map<String, Grounding.Source> sources,
            Map<String, String> defaults,
            List<String> unused,
            RowCatalogs.Loaded loaded,
            List<String> periods,
            CaliberQueryGate.DefaultPeriod period) {
        // spec171: each dimension's source is decided here, from how its value entered the
        // query, never read back from the receipt afterwards.
        List<Grounding.Condition> conditions = new ArrayList<>();
        for (CaliberRows.Dimension d : dimensions) {
            if (grouped.stream().anyMatch(g -> g.equalsIgnoreCase(d.column()))) {
                conditions.add(
                        new Grounding.Condition(
                                null, d.label(), "各取值", Grounding.Source.GROUPED.label()));
                continue;
            }
            String v = cell.value(d.column());
            if (v == null) {
                List<String> written = catalog.written(cell, d.column());
                conditions.add(
                        new Grounding.Condition(
                                null,
                                d.label(),
                                written.isEmpty() ? "全部" : String.join("、", written),
                                Grounding.Source.SUMMARY.label()));
                continue;
            }
            String word = null;
            Grounding.Source source = null;
            for (Map.Entry<String, List<NameCatalog.Pin>> e : meant.entrySet()) {
                boolean names =
                        e.getValue().stream()
                                .anyMatch(
                                        p ->
                                                p.value().equals(v)
                                                        && (p.column() == null
                                                                || p.column()
                                                                        .equalsIgnoreCase(
                                                                                d.column())));
                if (!names) continue;
                word = e.getKey();
                Grounding.Source said = sources.getOrDefault(word, Grounding.Source.USER);
                // A wording or caliber name sets several values; only the one it spells out is
                // the user's word, the others come with it.
                source =
                        e.getValue().size() > 1
                                        && !QuestionWords.normalize(v)
                                                .equals(QuestionWords.normalize(word))
                                ? Grounding.Source.WORDING
                                : said;
                break;
            }
            if (source == null)
                source =
                        v.equals(defaults.get(d.column()))
                                ? Grounding.Source.DEFAULT
                                : Grounding.Source.UPPER;
            conditions.add(new Grounding.Condition(word, d.label(), v, source.label()));
        }
        String when;
        String basis;
        if (period == null) {
            when = Grounding.periodText(periods);
            basis = Grounding.PERIOD_ASKED;
        } else {
            when =
                    period.from().equals(period.to())
                            ? period.to()
                            : period.from() + "至" + period.to();
            basis = period.sampled() ? Grounding.PERIOD_SAMPLED : Grounding.PERIOD_DEFAULT;
        }
        String sampled =
                loaded.first().equals(loaded.last())
                        ? loaded.last()
                        : loaded.first() + "至" + loaded.last();
        return new Grounding(list.cubeName(), conditions, unused, sampled, when, basis);
    }

    /**
     * Without a time: the latest period, or the recent run up to it when asked by period. {@code
     * sampled}: no probe found it, so the catalog's sampled period stands in.
     */
    private static CaliberQueryGate.DefaultPeriod defaultPeriod(
            CaliberList.Time time,
            RowCatalogs.Loaded loaded,
            String last,
            boolean byPeriod,
            boolean sampled) {
        if (!byPeriod) return new CaliberQueryGate.DefaultPeriod(time.grain(), last, last, sampled);
        LocalDate to = CaliberList.Periods.parse(time, last);
        if (to == null)
            return new CaliberQueryGate.DefaultPeriod(time.grain(), loaded.first(), last, sampled);
        LocalDate from = DefaultPeriods.runStart(time.grain(), to);
        return new CaliberQueryGate.DefaultPeriod(
                time.grain(), CaliberCompiler.periodValue(time, from), last, sampled);
    }

    /**
     * The rows answering an object without a summary row: its parts themselves, or, split by a
     * further column, the parts' own splits and the parts that have none.
     */
    private static List<NameCatalog.Cell> listed(
            NameCatalog catalog,
            List<NameCatalog.Cell> cells,
            Set<String> parts,
            List<String> grouped,
            List<NameCatalog.Pin> pins,
            Map<String, String> defaults) {
        if (grouped.stream().allMatch(g -> parts.stream().anyMatch(g::equalsIgnoreCase)))
            return cells;
        List<NameCatalog.Cell> split = catalog.split(pins, defaults, grouped);
        if (split.isEmpty()) return List.of();
        List<NameCatalog.Cell> out = new ArrayList<>(split);
        for (NameCatalog.Cell w : cells)
            if (split.stream().noneMatch(s -> NameCatalog.within(w, s))) out.add(w);
        return out;
    }

    private static final int MAX_BLOCKS = 4;

    /**
     * The cells split so that each part is read exactly by filtering its columns: all of them, or
     * those set at the same columns together (包月's total of three products, and the 存量 and 新增
     * of the one without a total). Empty when that takes too many queries.
     */
    private static List<List<NameCatalog.Cell>> blocks(
            NameCatalog catalog, List<NameCatalog.Cell> cells) {
        if (cells.isEmpty()) return List.of();
        if (catalog.exact(cells)) return List.of(cells);
        Map<Set<String>, List<NameCatalog.Cell>> levels = new LinkedHashMap<>();
        for (NameCatalog.Cell c : cells) {
            Set<String> set = new LinkedHashSet<>();
            c.pins().forEach(p -> set.add(p.column()));
            levels.computeIfAbsent(set, k -> new ArrayList<>()).add(c);
        }
        if (levels.size() > MAX_BLOCKS || !levels.values().stream().allMatch(catalog::exact))
            return List.of();
        return levels.values().stream()
                .sorted(java.util.Comparator.comparingInt(l -> -l.size()))
                .toList();
    }

    /** Every condition of the cells, written out; a column telling them apart is also grouped. */
    private static Map<String, Object> query(
            Map<String, Object> args,
            List<String> plain,
            List<String> periods,
            NameCatalog catalog,
            List<CaliberRows.Dimension> dimensions,
            List<NameCatalog.Cell> cells) {
        List<String> filters = new ArrayList<>(periods);
        List<String> group = new ArrayList<>(plain);
        for (CaliberRows.Dimension d : dimensions) {
            Set<String> values = new LinkedHashSet<>();
            for (NameCatalog.Cell c : cells) values.addAll(catalog.written(c, d.column()));
            if (values.isEmpty()) continue;
            filters.add(
                    d.name() + (values.size() == 1 ? ":eq:" : ":in:") + String.join(",", values));
            if (cells.size() > 1 && values.size() > 1) group.add(d.name());
        }
        Map<String, Object> out = new LinkedHashMap<>(args);
        out.put("filters", filters);
        if (group.isEmpty()) out.remove("dimensions");
        else out.put("dimensions", group);
        return out;
    }

    /**
     * spec170: the words this table accounts for by itself: what it counts, its indicators,
     * dimensions and constants, and wordings that set no condition. Words that do set one (a
     * product of a table holding several) are left for the model to write.
     */
    private static Set<String> own(
            CaliberList list,
            DimensionDictionary dict,
            NameCatalog catalog,
            List<CaliberRows.Dimension> dimensions) {
        Map<String, List<NameCatalog.Pin>> wordings = CaliberRows.wordings(list, dict);
        conditions(list, catalog, wordings);
        Set<String> out = new LinkedHashSet<>();
        wordings.forEach(
                (w, pins) -> {
                    if (pins.isEmpty()) out.add(w);
                });
        for (CaliberList.Measure m : list.scenario().measures()) {
            out.add(m.name());
            if (m.label() != null) out.add(m.label());
            out.addAll(m.synonyms());
        }
        // Caliber names that set conditions are among the wordings and left for the model. A
        // group named after a value of the table (group 咪咕视频 of the 咪咕视频小屏 calibers)
        // is that value too: the user naming it asks for its rows.
        Set<String> values = new LinkedHashSet<>();
        catalog.names().keySet().forEach(n -> values.add(QuestionWords.normalize(n)));
        for (CaliberList.Caliber c : list.calibers())
            if (c.group() != null && !values.contains(QuestionWords.normalize(c.group())))
                out.add(c.group());
        for (CaliberList.Scope x : list.scenario().scope()) out.add(CaliberCompiler.label(x));
        for (CaliberRows.Dimension d : dimensions) {
            out.add(d.label());
            out.add(d.name());
        }
        // A default value the user names is a condition like any other, written by the model.
        catalog.constants().values().forEach(out::addAll);
        out.removeIf(w -> w == null || w.isBlank());
        return out;
    }

    private static String unexplained(
            QuestionWords vocabulary,
            NameCatalog catalog,
            List<CaliberRows.Dimension> dimensions,
            List<String> words) {
        StringBuilder out =
                new StringBuilder("「")
                        .append(String.join("」「", words))
                        .append("」在本表没有依据，平台不给数，也不能换成相近的词去查。");
        for (String w : words) {
            List<String> near = vocabulary.near(w, 5);
            if (!near.isEmpty())
                out.append("「")
                        .append(w)
                        .append("」相近的名称：")
                        .append(String.join("、", near))
                        .append("。");
        }
        out.append(choices(catalog, dimensions));
        return out.append("请告诉用户这个词对不上数据，列出可能的意思让他选择，本次不给出统计数。").toString();
    }

    /**
     * spec171: the exact values of the table's smaller dimensions, so a value that is not one of
     * them can be rewritten to one that is; larger dimensions are searched with find_names.
     */
    static String choices(NameCatalog catalog, List<CaliberRows.Dimension> dimensions) {
        Map<String, Set<String>> names = new LinkedHashMap<>();
        catalog.names()
                .forEach(
                        (name, in) ->
                                in.forEach(
                                        c ->
                                                names.computeIfAbsent(
                                                                c.toLowerCase(
                                                                        java.util.Locale.ROOT),
                                                                k -> new LinkedHashSet<>())
                                                        .add(name)));
        List<String> small = new ArrayList<>();
        List<String> large = new ArrayList<>();
        for (CaliberRows.Dimension d : dimensions) {
            Set<String> values =
                    names.getOrDefault(d.column().toLowerCase(java.util.Locale.ROOT), Set.of());
            if (values.size() > 1 && values.size() <= MAX_LISTED)
                small.add(d.label() + "：" + String.join("、", values));
            else if (values.size() > MAX_LISTED) large.add(d.label());
        }
        StringBuilder out = new StringBuilder();
        if (!small.isEmpty()) out.append("本表可选的值有 ").append(String.join("；", small)).append("。");
        if (!large.isEmpty()) out.append(String.join("、", large)).append("取值较多，用 find_names 查。");
        return out.toString();
    }

    /** Dimensions with at most this many values are listed in full in a refusal. */
    private static final int MAX_LISTED = 12;

    /**
     * The found row is limited by a dimension nobody named, so it counts less than the words say:
     * 话费 exists for one screen only. Upper levels of a named value and configured defaults are
     * part of its meaning and stand. Null when the row is what was asked.
     */
    private static String narrowed(
            CaliberList list,
            DimensionDictionary dict,
            NameCatalog catalog,
            Map<String, String> defaults,
            List<NameCatalog.Pin> pins,
            NameCatalog.Cell cell,
            List<String> used) {
        Set<String> named = new LinkedHashSet<>();
        for (NameCatalog.Pin held : cell.pins())
            if (pins.stream()
                    .anyMatch(
                            p ->
                                    p.value().equals(held.value())
                                            && (p.column() == null
                                                    || p.column().equalsIgnoreCase(held.column()))))
                named.add(CaliberRows.family(dict, held.column()));
        List<String> extra = new ArrayList<>();
        for (CaliberRows.Dimension d : CaliberRows.dimensions(list, dict)) {
            String v = cell.value(d.column());
            // A product column, or one without a summary value, says which row it is, not how
            // much of it.
            if (v == null
                    || named.contains(CaliberRows.family(dict, d.column()))
                    || defaults.containsKey(d.column())
                    || !catalog.hasTotal(d.column())) continue;
            extra.add(d.label() + "=" + v);
        }
        if (extra.isEmpty()) return null;
        Set<String> near = new LinkedHashSet<>();
        for (String w : used)
            for (String n : catalog.names().keySet())
                if (!QuestionWords.normalize(n).equals(QuestionWords.normalize(w))
                        && QuestionWords.normalize(n).startsWith(QuestionWords.normalize(w)))
                    near.add(n);
        String object = String.join("、", used);
        return "平台没有查数：「"
                + object
                + "」在表里只有 "
                + String.join("，", extra)
                + " 这一部分的数据，没有全部「"
                + object
                + "」的总数，用户也没有说这个限制。请如实告诉用户这一点，问他是否就看这一部分"
                + (near.isEmpty() ? "" : "，还是要查名称相近的「" + String.join("」「", near) + "」")
                + "；除此之外不要另外解释这个词的含义。用户选定后把他说的词一起写进 filters 再查。";
    }

    /** A catalog read from one period may lack a name other periods have; the answer says so. */
    private static String seen(RowCatalogs.Loaded loaded) {
        return loaded.first().equals(loaded.last())
                ? "名称是按 " + loaded.last() + " 这一期的数据核对的，只在其他日期出现过的名称会对不上，回答时写明这一点。"
                : "";
    }

    /** No row carries all the words: says which of them can be asked without another. */
    private static String missing(
            CaliberList list,
            DimensionDictionary dict,
            NameCatalog catalog,
            Map<String, String> defaults,
            List<String> used,
            Map<String, List<NameCatalog.Pin>> meant) {
        StringBuilder out =
                new StringBuilder("表里没有同时满足「")
                        .append(String.join("」「", used))
                        .append("」的数据，不是人数为 0，也不能用相近的数代替。");
        List<String> able = new ArrayList<>();
        for (int drop = 0; used.size() > 1 && drop < used.size(); drop++) {
            List<NameCatalog.Pin> pins = new ArrayList<>();
            for (int i = 0; i < used.size(); i++)
                if (i != drop) pins.addAll(meant.getOrDefault(used.get(i), List.of()));
            NameCatalog.Location l = catalog.locate(pins, defaults);
            if (l.kind() == NameCatalog.Kind.ONE)
                able.add(
                        "去掉「"
                                + used.get(drop)
                                + "」可查："
                                + RowCatalogs.label(list, dict, l.cells().get(0)));
        }
        if (!able.isEmpty()) out.append(String.join("；", able)).append("。");
        return out.append("用户用「和」「分别」并列问几个对象时，每个对象单独查一次；否则到此为止，不要去掉条件再查，直接告诉用户没有这个组合、可以查什么，由用户决定。")
                .toString();
    }

    private static QuestionWords vocabulary(
            Path published,
            String listPath,
            CaliberList list,
            DimensionDictionary dict,
            NameCatalog catalog,
            Map<String, List<NameCatalog.Pin>> chosen) {
        Set<String> elsewhere = new LinkedHashSet<>();
        for (Map.Entry<String, String> e : CaliberCompiler.lists(published).entrySet()) {
            if (e.getKey().equals(listPath)) continue;
            CaliberList other = CaliberList.parse(e.getKey(), e.getValue()).list();
            if (other == null) continue;
            elsewhere.addAll(CaliberRows.subject(other.scenario()));
            other.scenario().scope().forEach(s -> elsewhere.add(CaliberCompiler.label(s)));
            for (CaliberList.Caliber c : other.calibers()) {
                elsewhere.add(c.name());
                elsewhere.addAll(c.synonyms());
                if (c.assess() != null)
                    elsewhere.addAll(List.of("考核", "达标", "未达标", "完成率", "完成情况", "目标", "危险", "扣分"));
            }
        }
        Map<String, List<NameCatalog.Pin>> confirmed = CaliberRows.wordings(list, dict);
        conditions(list, catalog, confirmed);
        confirmed.putAll(chosen);
        return new QuestionWords(catalog.names().keySet(), confirmed, elsewhere);
    }

    /**
     * Takes back "sets no condition" from the subject words that do set one: 咪咕音乐 of a table
     * holding several products, or 体育用户, which is 用户 of the category 体育. Left as subject
     * words they would silently read the default product or the total.
     */
    private static void conditions(
            CaliberList list, NameCatalog catalog, Map<String, List<NameCatalog.Pin>> confirmed) {
        Set<String> names = new LinkedHashSet<>();
        catalog.names().keySet().forEach(n -> names.add(QuestionWords.normalize(n)));
        Set<String> products = new LinkedHashSet<>();
        if (!list.lookup().defaults().isEmpty() && list.scenario().business() != null)
            products.addAll(list.scenario().business().all());
        confirmed
                .entrySet()
                .removeIf(
                        e -> {
                            if (!e.getValue().isEmpty()) return false;
                            String w = QuestionWords.normalize(e.getKey());
                            if (names.contains(w)) return true;
                            if (products.contains(e.getKey()) && products.size() > 1) return true;
                            String object = w.replaceAll("(?:用户数|用户|人数)$", "");
                            return !object.equals(w) && names.contains(object);
                        });
    }

    private static String places(
            CaliberList list, DimensionDictionary dict, List<NameCatalog.Cell> cells) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < cells.size() && i < MAX_PLACES; i++)
            out.add((i + 1) + ". " + RowCatalogs.label(list, dict, cells.get(i)));
        return String.join("\n", out);
    }

    private static String labels(List<CaliberRows.Dimension> dimensions, List<String> columns) {
        return String.join(
                "、",
                dimensions.stream()
                        .filter(d -> columns.stream().anyMatch(c -> c.equalsIgnoreCase(d.column())))
                        .map(CaliberRows.Dimension::label)
                        .toList());
    }

    private static CaliberQueryGate.PreparedQuery refuse(Map<String, Object> args, String refusal) {
        return new CaliberQueryGate.PreparedQuery(args, null, refusal);
    }
}
