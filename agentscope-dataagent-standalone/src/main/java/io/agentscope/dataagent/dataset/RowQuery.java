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
    private static final int MONTHS = 12;

    private RowQuery() {}

    /**
     * What the user wrote: the current question, what they wrote before, and names shown to them
     * by earlier queries of this turn (a drill-down picks one of those). A null question skips the
     * comparison with the original words. {@code latest} is the table's newest period right now;
     * without it the newest period at publication is used.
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

    /**
     * The query that reads the newest period of a table with lookup: its overall row, newest
     * first. Null when the Cube has no lookup, or {@code unlessDated} and the query says when.
     */
    public static Map<String, Object> latestQuery(
            Path published, Map<String, Object> args, boolean unlessDated) {
        if (args == null
                || unlessDated
                        && CaliberList.texts(args.get("filters")).stream()
                                .anyMatch(f -> f.startsWith(CaliberCompiler.PERIOD + ":")))
            return null;
        String cube = CaliberList.text(args.get("cube"));
        String listPath = CaliberQueryGate.listPath(published, cube);
        CaliberList list = listPath == null ? null : CaliberQueryGate.list(published, listPath);
        if (list == null || list.lookup() == null) return null;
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
        out.put("order_by", List.of(CaliberCompiler.PERIOD + ":desc"));
        out.put("limit", 1);
        return out;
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

    /**
     * Another table explains the whole question, with words the called one does not have: the
     * called table would answer with a near name. Null when the choice of table stands.
     */
    static String belongsElsewhere(Path published, String calledPath, String question) {
        if (question == null || question.isBlank()) return null;
        Map<String, String> lists = CaliberCompiler.lists(published);
        Set<String> known = null;
        for (Map.Entry<String, String> e : lists.entrySet()) {
            if (e.getKey().equals(calledPath)) continue;
            CaliberList list = CaliberList.parse(e.getKey(), e.getValue()).list();
            if (list == null || list.lookup() == null) continue;
            RowCatalogs.Loaded loaded = RowCatalogs.load(published, e.getKey());
            if (loaded == null) continue;
            DimensionDictionary dict = DimensionDictionary.read(published, e.getKey());
            QuestionWords.Reading r =
                    vocabulary(published, e.getKey(), list, dict, loaded.catalog(), Map.of())
                            .read(question);
            if (!r.complete()
                    || r.conditionTokens().isEmpty()
                    || r.tokens().stream().noneMatch(t -> t.role() == QuestionWords.Role.SUBJECT)
                    || r.tokens().stream().anyMatch(t -> t.role() == QuestionWords.Role.ELSEWHERE))
                continue;
            if (known == null) known = known(published, calledPath, lists);
            Set<String> words = known;
            List<String> missing =
                    r.conditionTokens().stream()
                            .map(QuestionWords.Token::text)
                            .filter(t -> words.stream().noneMatch(w -> w.contains(t)))
                            .distinct()
                            .toList();
            if (!missing.isEmpty())
                return "本表没有用户说的「"
                        + String.join("」「", missing)
                        + "」，不能换成相近的口径或取值来查。"
                        + list.cubeName()
                        + " 能对上用户这句话里的全部词，请改用它。";
        }
        return null;
    }

    private static final int SHORTEST_INDICATOR = 4;

    /** Asks for a number of each object rather than of what they share. */
    private static final java.util.regex.Pattern EACH =
            java.util.regex.Pattern.compile("分别|各(?:有|是|自|为)?(?:多少|几)|各自");

    /** Shorter, a product's name alone would pass for an indicator of that product. */
    private static final int SHORTEST_ABBREVIATED = 6;

    /**
     * The indicator of a table without lookup that the question writes out, or null. A wording
     * this table reads as well (a product's name) says nothing about the other table.
     */
    static String indicator(Path published, String question, QuestionWords here) {
        String asked = QuestionWords.normalize(question);
        StringBuilder object = new StringBuilder();
        for (QuestionWords.Token t : new QuestionWords(Set.of(), Map.of()).read(question).tokens())
            if (t.role() == QuestionWords.Role.UNKNOWN) object.append(t.text());
        for (Map.Entry<String, String> e : CaliberCompiler.lists(published).entrySet()) {
            CaliberList list = CaliberList.parse(e.getKey(), e.getValue()).list();
            if (list == null || list.lookup() != null) continue;
            for (CaliberList.Caliber c : list.calibers()) {
                List<String> said = new ArrayList<>(c.synonyms());
                said.add(c.name());
                for (String name : said) {
                    String w = QuestionWords.normalize(name);
                    if (w.length() < SHORTEST_INDICATOR
                            || here != null && here.read(name).complete()) continue;
                    if (asked.contains(w)
                            || object.length() >= SHORTEST_ABBREVIATED
                                    && QuestionWords.inOrder(object.toString(), w))
                        return list.cubeName() + " 的口径「" + c.name() + "」";
                }
            }
        }
        return null;
    }

    /**
     * Whether the question lists whole objects side by side: 小屏会员和省侧会员, one condition each and
     * every one naming what is counted. 小屏钻石会员和黄金会员 is not: 小屏 may limit both.
     */
    private static boolean parallel(QuestionWords words, QuestionWords.Reading r) {
        Map<Integer, List<String>> conditions = new LinkedHashMap<>();
        for (QuestionWords.Token t : r.conditionTokens())
            conditions.computeIfAbsent(t.part(), p -> new ArrayList<>()).add(t.text());
        return conditions.size() > 1
                && conditions.entrySet().stream()
                        .allMatch(
                                e ->
                                        e.getValue().size() == 1
                                                && (words.namesSubject(e.getValue().get(0))
                                                        || r.tokens().stream()
                                                                .anyMatch(
                                                                        t ->
                                                                                t.part()
                                                                                                == e
                                                                                                        .getKey()
                                                                                        && t.role()
                                                                                                == QuestionWords
                                                                                                        .Role
                                                                                                        .SUBJECT
                                                                                        && words
                                                                                                .namesSubject(
                                                                                                        t
                                                                                                                .text()))));
    }

    private static final Set<String> SPLITTING =
            Set.of(
                    "按", "按照", "各", "各个", "每个", "每种", "各种", "各类", "拆", "拆开", "拆分", "细分", "分组", "分布",
                    "构成");

    /** Every word the called table, or the assessment result, is asked by. */
    private static Set<String> known(Path published, String calledPath, Map<String, String> lists) {
        Set<String> out = new LinkedHashSet<>();
        for (Map.Entry<String, String> e : lists.entrySet()) {
            CaliberList list = CaliberList.parse(e.getKey(), e.getValue()).list();
            if (list == null) continue;
            boolean assessed = list.calibers().stream().anyMatch(c -> c.assess() != null);
            if (!e.getKey().equals(calledPath)
                    && !(CaliberAssessment.OWNER.equals(calledPath) && assessed)) continue;
            DimensionDictionary dict = DimensionDictionary.read(published, e.getKey());
            RowCatalogs.Loaded loaded =
                    list.lookup() == null ? null : RowCatalogs.load(published, e.getKey());
            if (loaded != null) {
                out.addAll(loaded.catalog().names().keySet());
                out.addAll(CaliberRows.wordings(list, dict).keySet());
            }
            out.addAll(CaliberRows.subject(list.scenario()));
            for (CaliberList.Caliber c : list.calibers()) {
                out.add(c.name());
                out.addAll(c.synonyms());
                if (c.group() != null) out.add(c.group());
                c.where().values().forEach(out::addAll);
            }
            for (CaliberList.Scope s : list.scenario().scope()) {
                out.add(CaliberCompiler.label(s));
                out.addAll(s.synonyms());
                for (String v : dict.values(s.column())) {
                    out.add(v);
                    DimensionDictionary.Value value = dict.value(s.column(), v);
                    if (value != null) out.addAll(value.aliases());
                }
            }
        }
        Set<String> normalized = new LinkedHashSet<>();
        out.forEach(w -> normalized.add(QuestionWords.normalize(w)));
        return normalized;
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
                                + "」。业务叫法写 term:eq:原词，维度值写 value:eq:原词=维度值，由平台确定条件；时间写 period。");
        }
        List<String> grouped = new ArrayList<>();
        List<String> plain = new ArrayList<>();
        for (String d : CaliberList.texts(args.get("dimensions"))) {
            CaliberRows.Dimension of =
                    dimensions.stream().filter(x -> x.name().equals(d)).findFirst().orElse(null);
            if (of != null) grouped.add(of.column());
            else plain.add(d);
        }

        QuestionWords plainWords = vocabulary(published, listPath, list, dict, catalog, Map.of());
        Map<String, String> standard = list.lookup().defaults();
        if (asked.question() != null) {
            QuestionWords.Reading own = plainWords.read(asked.question());
            NameCatalog.Location meant = catalog.locate(own.conditions(), standard);
            choices.sayAsAsked(
                    plainWords,
                    asked,
                    added -> {
                        List<NameCatalog.Pin> both = new ArrayList<>(own.conditions());
                        both.addAll(added);
                        if (meant.kind() != NameCatalog.Kind.ONE
                                || !meant.equals(catalog.locate(both, standard))) return null;
                        return meant.equals(catalog.locate(added, standard))
                                ? own.conditionTokens().stream()
                                        .map(QuestionWords.Token::text)
                                        .toList()
                                : List.of();
                    });
        }
        String misread = choices.resolve(plainWords, catalog, asked);
        if (misread != null) {
            String indicator =
                    asked.question() == null
                            ? null
                            : indicator(published, asked.question(), plainWords);
            return refuse(
                    args,
                    indicator == null
                            ? misread + (misread.startsWith(RowChoices.ABSENT) ? seen(loaded) : "")
                            : "本表没有用户说的全部词，用户问的是 " + indicator + "，请改查那张表，不要用本表的数代替。");
        }
        words.get(SAID).addAll(choices.words());
        QuestionWords vocabulary =
                choices.meanings().isEmpty()
                        ? plainWords
                        : vocabulary(published, listPath, list, dict, catalog, choices.meanings());
        List<NameCatalog.Pin> pins = new ArrayList<>();
        List<String> used = new ArrayList<>();
        List<String> carried = new ArrayList<>();
        for (String phrase : words.get(SAID)) {
            QuestionWords.Reading r = vocabulary.read(phrase);
            if (!r.complete())
                return refuse(args, unexplained(vocabulary, catalog, dimensions, r.unexplained()));
            if (r.conditionTokens().isEmpty()
                    && r.tokens().stream().anyMatch(t -> t.role() == QuestionWords.Role.ELSEWHERE))
                return refuse(args, "「" + phrase + "」不是本表的说法，请改用说明里包含它的表，或去掉这个词。");
            for (QuestionWords.Token t : r.conditionTokens()) {
                if (asked.question() != null && !asked.now(t.text())) {
                    if (!asked.before(t.text()))
                        return refuse(
                                args,
                                "「"
                                        + t.text()
                                        + "」不在用户的原话里。等号左边只能写用户说过的词，不能换说法或自行补充；对不上时先问用户指的是什么。");
                    carried.add(t.text());
                }
                if (!used.contains(t.text())) used.add(t.text());
                pins.addAll(t.word().conditions());
            }
        }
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
        if (asked.question() != null) {
            String refusal =
                    uncovered(
                            vocabulary,
                            catalog,
                            dimensions,
                            asked.question(),
                            pins,
                            words.get(REST),
                            words.get(IGNORE),
                            notes);
            if (refusal != null) return refuse(args, refusal);
            List<NameCatalog.Pin> said =
                    placed(vocabulary, catalog, dimensions, dict, asked.question(), pins);
            pins.clear();
            pins.addAll(said);
        }

        Map<String, String> defaults = list.lookup().defaults();
        NameCatalog.Location place = catalog.locate(pins, defaults);
        String object = used.isEmpty() ? "整体" : String.join("、", used);
        if (place.kind() == NameCatalog.Kind.NONE)
            return refuse(
                    args, missing(list, dict, catalog, defaults, used, vocabulary) + seen(loaded));
        boolean several = place.kind() == NameCatalog.Kind.SEVERAL;
        if (several && (!grouped.isEmpty() || place.cells().size() > MAX_PLACES))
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
                    narrowed(
                            list,
                            dict,
                            catalog,
                            defaults,
                            pins,
                            place.cells().get(0),
                            used,
                            plainWords);
            if (narrowed != null) return refuse(args, narrowed);
        }

        CaliberQueryGate.DefaultPeriod period = null;
        if (periods.isEmpty()) {
            List<String> dates =
                    asked.question() == null ? List.of() : QuestionWords.dates(asked.question());
            if (!dates.isEmpty())
                return refuse(
                        args,
                        "用户说了时间「"
                                + String.join("」「", dates)
                                + "」，请在 filters 中加上 period 条件后重查，写法见本指标 period 维度的说明。");
            period =
                    defaultPeriod(
                            list.scenario().time(),
                            loaded,
                            asked.latest() == null ? loaded.last() : asked.latest(),
                            plain.contains(CaliberCompiler.PERIOD));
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
        if (!grouped.isEmpty()) {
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
                return refuse(
                        args,
                        "表里没有把「"
                                + object
                                + "」"
                                + (grouped.size() > 1 ? "同时" : "")
                                + "按"
                                + labels(dimensions, grouped)
                                + "拆开的数据。"
                                + (able.isEmpty()
                                        ? "去掉分组可以查总数。"
                                        : "每次只按一个维度时，可以按" + labels(dimensions, able) + "拆开。")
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
        if (several) {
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
        } else
            notes.add(
                    "统计范围："
                            + RowCatalogs.label(list, dict, cell)
                            + (used.isEmpty() ? "" : "（按用户原词“" + String.join("”“", used) + "”）")
                            + "。回答时用业务语言写明统计范围。");
        if (!carried.isEmpty()) notes.add("「" + String.join("、", carried) + "」沿用上文，回答时写明。");
        return new CaliberQueryGate.PreparedQuery(main, period, null, notes, companions);
    }

    /**
     * A name standing in several columns, with the one the user named: "播放类型是直播", or
     * "播放类型的那个" after being shown both places.
     */
    private static List<NameCatalog.Pin> placed(
            QuestionWords vocabulary,
            NameCatalog catalog,
            List<CaliberRows.Dimension> dimensions,
            DimensionDictionary dict,
            String question,
            List<NameCatalog.Pin> pins) {
        List<QuestionWords.Token> tokens = vocabulary.read(question).tokens();
        if (tokens.stream().anyMatch(t -> SPLITTING.contains(t.text()))) return List.copyOf(pins);
        Set<String> named = new LinkedHashSet<>();
        for (CaliberRows.Dimension d : dimensions) {
            Set<String> called = new LinkedHashSet<>();
            CaliberRows.called(d, dict).stream()
                    .filter(w -> CaliberRows.SPLIT_BY.stream().noneMatch(w::startsWith))
                    .forEach(w -> called.add(QuestionWords.normalize(w)));
            if (tokens.stream()
                    .anyMatch(
                            t ->
                                    t.role() == QuestionWords.Role.SUBJECT
                                            && called.contains(t.text()))) named.add(d.column());
        }
        List<NameCatalog.Pin> out = new ArrayList<>();
        for (NameCatalog.Pin p : pins) {
            Set<String> held = p.column() != null ? Set.of() : catalog.columnsOf(p);
            List<String> at = held.stream().filter(named::contains).toList();
            out.add(
                    held.size() > 1 && at.size() == 1
                            ? new NameCatalog.Pin(at.get(0), p.value())
                            : p);
        }
        return out;
    }

    /** Without a time: the latest period, or the recent run up to it when asked by period. */
    private static CaliberQueryGate.DefaultPeriod defaultPeriod(
            CaliberList.Time time, RowCatalogs.Loaded loaded, String last, boolean byPeriod) {
        if (!byPeriod) return new CaliberQueryGate.DefaultPeriod(time.grain(), last, last);
        LocalDate to = CaliberList.Periods.parse(time, last);
        if (to == null)
            return new CaliberQueryGate.DefaultPeriod(time.grain(), loaded.first(), last);
        LocalDate from =
                "month".equals(time.grain())
                        ? to.withDayOfMonth(1).minusMonths(MONTHS - 1L)
                        : to.minusDays(CaliberQueryGate.DEFAULT_DAYS - 1L);
        return new CaliberQueryGate.DefaultPeriod(
                time.grain(), CaliberCompiler.periodValue(time, from), last);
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

    /** Compares the question with the words the model passed; null when nothing was left out. */
    private static String uncovered(
            QuestionWords vocabulary,
            NameCatalog catalog,
            List<CaliberRows.Dimension> dimensions,
            String question,
            List<NameCatalog.Pin> pins,
            List<String> rest,
            List<String> ignored,
            List<String> notes) {
        QuestionWords.Reading r = vocabulary.read(question);
        List<String> left = rest.stream().map(QuestionWords::normalize).toList();
        List<String> skipped = ignored.stream().map(QuestionWords::normalize).toList();
        List<String> unknown = new ArrayList<>();
        List<String> unused = new ArrayList<>();
        Set<Integer> foreign = foreign(r, pins);
        Set<String> dropped = new LinkedHashSet<>();
        boolean phrases = r.tokens().stream().map(QuestionWords.Token::part).distinct().count() > 1;
        for (QuestionWords.Token t : r.tokens()) {
            if (foreign.contains(t.part())) continue;
            // 电视端 of another table, written in front of this table's subject, limits it too.
            if (t.role() == QuestionWords.Role.ELSEWHERE && r.qualifies(t)) {
                if (left.stream().anyMatch(s -> s.contains(t.text()))) dropped.add(t.text());
                else unknown.add(t.text());
                continue;
            }
            if (t.role() != QuestionWords.Role.UNKNOWN) continue;
            // The model judges what a word is for; the answer says what was not counted by.
            if (skipped.stream().anyMatch(s -> s.contains(t.text()))
                    || phrases && left.stream().anyMatch(s -> s.contains(t.text())))
                dropped.add(t.text());
            else if (r.qualifies(t) || r.inPhrase(t)) unknown.add(t.text());
            else unused.add(t.text());
        }
        if (!unknown.isEmpty())
            return unexplained(vocabulary, catalog, dimensions, unknown)
                    + "以上针对限定数据范围的词。如果某个词只是口语、语气或展示要求，加一条 "
                    + IGNORE
                    + ":in:词；如果它属于这句话里另一个要单独查的问题，加一条 "
                    + REST
                    + ":in:词；然后重查。真正限定范围的词不能这样处理。";
        Set<Integer> parts = new LinkedHashSet<>();
        Set<Set<String>> columns = new LinkedHashSet<>();
        pins.forEach(p -> columns.add(catalog.columnsOf(p)));
        for (QuestionWords.Token t : r.conditionTokens())
            if (pins.containsAll(t.word().conditions())) parts.add(t.part());
        boolean parallel = parallel(vocabulary, r);
        if (parallel && parts.size() > 1 && EACH.matcher(question).find()) {
            List<String> objects =
                    r.conditionTokens().stream()
                            .filter(t -> parts.contains(t.part()))
                            .map(QuestionWords.Token::text)
                            .distinct()
                            .toList();
            if (objects.size() > 1)
                return "用户并列问「"
                        + String.join("」「", objects)
                        + "」各是多少，写在同一次查询里取到的是同时满足它们的那一部分。请每个对象单独查一次，每次 filters 只写其中一个。";
        }
        Set<String> others = new LinkedHashSet<>();
        List<String> omitted = new ArrayList<>();
        List<String> elsewhere = new ArrayList<>();
        for (QuestionWords.Token t : r.conditionTokens()) {
            if (pins.containsAll(t.word().conditions())) continue;
            if (foreign.contains(t.part())) {
                elsewhere.add(t.text());
                continue;
            }
            // Two names filling the same single column are two objects, asked one by one.
            boolean alternative =
                    t.word().conditions().stream()
                            .map(catalog::columnsOf)
                            .allMatch(c -> c.size() == 1 && columns.contains(c));
            if (alternative) {
                others.add(t.text());
                continue;
            }
            boolean apart = !parts.contains(t.part()) && !parts.isEmpty();
            // The only limit of its phrase: in 大屏钻石会员和黄金会员 the first word may limit both.
            boolean alone =
                    r.conditionTokens().stream().filter(x -> x.part() == t.part()).count() == 1;
            if (apart && alone && !together(catalog, pins, t.word().conditions()))
                others.add(t.text());
            else if (phrases && left.contains(t.text()) || apart && parallel)
                elsewhere.add(t.text());
            else omitted.add(t.text());
        }
        if (!omitted.isEmpty())
            return "用户原话里的「"
                    + String.join("」「", omitted)
                    + "」没有写进 filters。请照这个完整的词补上后重查（业务叫法写 term:eq:原词，维度值写 value:eq:原词=维度值）；"
                    + "只有它限定的是另一个要单独查询的对象时，才保留本次的 filters，再加一条 \""
                    + REST
                    + ":in:"
                    + String.join(",", omitted)
                    + "\" 后重查。";
        if (!others.isEmpty())
            notes.add(
                    "原话中的「"
                            + String.join("、", others)
                            + "」是另外的对象，各自单独查询、分别列出。几个对象的人数可能重叠：不相加，用户问一共、合计时说明不能相加，也不写出相加的数。");
        if (!elsewhere.isEmpty())
            notes.add("原话中的「" + String.join("、", elsewhere) + "」没有用在本次结果里，回答时不要写成本次的统计范围。");
        if (!dropped.isEmpty())
            notes.add("「" + String.join("」「", dropped) + "」没有参与取数。其中如有用户想要的统计范围，回答时必须说明这个数没有按它统计。");
        if (!unused.isEmpty())
            notes.add("未使用的词：「" + String.join("、", unused) + "」，回答末尾告诉用户这些词没有参与取数。");
        return null;
    }

    /**
     * The stretches of the question that ask another table: they use its words, and a different
     * stretch asks this one. A condition of this query written only there keeps them in.
     */
    private static Set<Integer> foreign(QuestionWords.Reading r, List<NameCatalog.Pin> pins) {
        Map<Integer, List<QuestionWords.Token>> parts = new LinkedHashMap<>();
        for (QuestionWords.Token t : r.tokens())
            parts.computeIfAbsent(t.part(), p -> new ArrayList<>()).add(t);
        Set<String> own = new LinkedHashSet<>();
        Set<Integer> out = new LinkedHashSet<>();
        boolean asks = false;
        for (Map.Entry<Integer, List<QuestionWords.Token>> p : parts.entrySet()) {
            if (p.getValue().stream().anyMatch(t -> t.role() == QuestionWords.Role.ELSEWHERE)) {
                out.add(p.getKey());
                continue;
            }
            asks |= p.getValue().stream().anyMatch(t -> t.role() == QuestionWords.Role.SUBJECT);
            p.getValue().stream()
                    .filter(t -> t.role() == QuestionWords.Role.CONDITION)
                    .forEach(t -> own.add(t.text()));
        }
        if (!asks) return Set.of();
        out.removeIf(
                p ->
                        parts.get(p).stream()
                                .anyMatch(
                                        t ->
                                                t.role() == QuestionWords.Role.CONDITION
                                                        && !own.contains(t.text())
                                                        && pins.containsAll(
                                                                t.word().conditions())));
        return out;
    }

    /**
     * Whether the data has anything both sets of conditions are true of. Names listed side by side
     * that no row carries together, 咪咕快游 and 咪咕音乐, can only be two objects.
     */
    private static boolean together(
            NameCatalog catalog, List<NameCatalog.Pin> a, List<NameCatalog.Pin> b) {
        List<NameCatalog.Pin> both = new ArrayList<>(a);
        both.addAll(b);
        return catalog.locate(both, Map.of()).kind() != NameCatalog.Kind.NONE;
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
        // Small dimensions are listed so the user can pick a name the data has.
        Map<String, Set<String>> names = new LinkedHashMap<>();
        catalog.names()
                .forEach(
                        (name, in) ->
                                in.forEach(
                                        c ->
                                                names.computeIfAbsent(c, k -> new LinkedHashSet<>())
                                                        .add(name)));
        List<String> choices = new ArrayList<>();
        for (CaliberRows.Dimension d : dimensions) {
            Set<String> values = names.getOrDefault(d.column(), Set.of());
            if (values.size() > 1 && values.size() <= 8)
                choices.add(d.label() + "：" + String.join("、", values));
        }
        if (!choices.isEmpty())
            out.append("本表可选的范围有 ").append(String.join("；", choices)).append("。");
        return out.append("请告诉用户这个词对不上数据，列出可能的意思让他选择，本次不给出统计数。").toString();
    }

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
            List<String> used,
            QuestionWords vocabulary) {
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
            QuestionWords vocabulary) {
        StringBuilder out =
                new StringBuilder("表里没有同时满足「")
                        .append(String.join("」「", used))
                        .append("」的数据，不是人数为 0，也不能用相近的数代替。");
        List<String> able = new ArrayList<>();
        for (int drop = 0; used.size() > 1 && drop < used.size(); drop++) {
            List<NameCatalog.Pin> pins = new ArrayList<>();
            for (int i = 0; i < used.size(); i++)
                if (i != drop) pins.addAll(vocabulary.read(used.get(i)).conditions());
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
                        .filter(d -> columns.contains(d.column()))
                        .map(CaliberRows.Dimension::label)
                        .toList());
    }

    private static CaliberQueryGate.PreparedQuery refuse(Map<String, Object> args, String refusal) {
        return new CaliberQueryGate.PreparedQuery(args, null, refusal);
    }
}
