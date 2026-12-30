package io.agentscope.dataagent.dataset;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * spec168 / ADR0171: the layered query context of a caliber knowledge base, built from its
 * published snapshot. The catalog is the stable part of the system prompt (the same for one
 * published version); a table card is what {@code open_table} returns for one table; {@link
 * #find} is what {@code find_names} returns. Everything is derived from the caliber lists, the
 * dimension dictionaries, the name catalogs and the generated Cubes, so the model reads one
 * source per fact.
 */
public final class CaliberContext {

    /** A dimension whose names fit in a card lists them all; a larger one is searched. */
    static final int LISTED_IN_CARD = 100;

    /** Names shown for a dimension too large to list. */
    static final int SHOWN_WHEN_LARGE = 12;

    /** Candidates returned for one word. */
    static final int FOUND_PER_WORD = 30;

    public static final String OPEN_TABLE = "open_table";
    public static final String FIND_NAMES = "find_names";

    private static final ObjectMapper YAML = new ObjectMapper(new YAMLFactory());

    private CaliberContext() {}

    static final String STEPS =
            """

            # 口径问数：怎么查

            1. 先弄清用户问的是几件事、每件事统计的是什么，再从下面的“表目录”自己选表；一句话涉及几张表就分别查。几张表都说得通而含义不同时请用户选；哪张表都不统计用户问的内容时直接说明，不拿相近的数代替，也不用“不含”所列的表回答。
            2. 选中表后调用 open_table 读这张表的说明（同一会话里已经读过的表不用再读），按说明写 query_cube；对象统计表按说明对它的查询入口写 run_sql。
            3. 说明里没有列出、或你拿不准的名称，可以用 find_names 查这张表里有哪些相近的名称；也可以直接按说明的写法查询，由平台核对。
            4. 平台在执行时检查口径、范围、时间和不可相加，写错时报错会给出正确写法，照着改一次；用户没说产品这类范围、而它只有几个取值（不超过 6 个）时，不反问，直接逐个列出；用户没说的是哪个指标（如只问“有多少人”，付费、活跃、会员都说得通）时仍先问；平台说没有这个组合或要求先问用户时，照实告诉用户，不换条件凑数。
            5. 答案中的数字只来自本轮查询和计算的结果：每次查询结果登记为 q1、q2……，差值、环比、同比、占比、排名、跨表对比等用 compute 对这些结果表写 SQL（结果登记为 c1、c2……），不心算、不手算。几步分析时先取数、再计算，每一步都引用对应的结果表。
            """;

    // ------------------------------------------------------------------ catalog

    /** The stable part of the system prompt, or empty when nothing is published. */
    public static String catalog(Path published) {
        if (published == null) return "";
        Map<String, String> sources = CaliberCompiler.lists(published);
        Map<String, DetailDeclaration> details = DetailDeclaration.compiled(published);
        List<CaliberList> lists = CaliberCompiler.compiledLists(published);
        if (lists.isEmpty() && details.isEmpty()) return "";
        StringBuilder out = new StringBuilder(STEPS);
        out.append("\n# 表目录\n\n")
                .append(
                        "每张表一段，只写选表要看的内容；指标的字段名、时间和查询写法、只对这张表生效的业务规则，都在 open_table"
                                + " 返回的说明里。没注明查法的表用 query_cube 查，表里各分类、渠道等名称也能直接按用户的原词查。\n");
        boolean assessed = false;
        for (Map.Entry<String, String> e : sources.entrySet()) {
            CaliberList list = CaliberList.parse(e.getKey(), e.getValue()).list();
            if (list == null || !lists.contains(list)) continue;
            assessed |= assessed(list);
            DimensionDictionary dict = DimensionDictionary.read(published, e.getKey());
            CaliberRows.card(out, list, dict);
            boolean words =
                    list.lookup() != null && RowCatalogs.load(published, e.getKey()) != null;
            if (words) {
                List<String> terms = terms(list, dict);
                if (!terms.isEmpty())
                    out.append("- 业务叫法：").append(String.join("｜", terms)).append('\n');
            } else out.append("- 口径：").append(CaliberCompiler.caliberWords(list)).append('\n');
        }
        if (assessed)
            out.append("\n## ")
                    .append(CaliberAssessment.CUBE)
                    .append("（考核结果）\n- 统计对象：考核项的完成值、目标、完成率、是否达标；只问某一期的数值时查该口径所在的表\n");
        for (DetailDeclaration d : details.values()) {
            out.append("\n## ")
                    .append(d.entry())
                    .append("（对象统计表：")
                    .append(d.subject())
                    .append("）\n- 查法：run_sql，只查这个查询入口\n");
            for (DetailDeclaration.Route r : d.routes())
                out.append("- 常见问法：").append(String.join("、", r.ask())).append('\n');
        }
        Set<String> models = new LinkedHashSet<>();
        lists.forEach(
                l -> {
                    models.add(l.model());
                    models.add(l.viewName());
                });
        out.append("\n# 通用规则\n\n")
                .append(CaliberCompiler.answerRules(published, lists, details, models));
        if (assessed) out.append(CaliberCompiler.assessmentRules().replaceFirst("\n## ", "\n# "));
        String human = TableRules.read(published, humanRules(published)).shared();
        if (!human.isEmpty()) out.append("\n# 人写的业务规则\n\n").append(human);
        out.append(Playbooks.catalog(Playbooks.read(published)));
        return out.toString();
    }

    /** Hand-written rule files of the knowledge base, without the platform's own index. */
    static String humanRules(Path published) {
        Path dir = published.resolve("knowledge/rules");
        if (!Files.isDirectory(dir)) return "";
        StringBuilder out = new StringBuilder();
        try (Stream<Path> files = Files.list(dir)) {
            for (Path f : files.sorted().toList()) {
                String name = f.getFileName().toString();
                // spec171 P3: playbooks are listed by title and opened on demand.
                if (!name.endsWith(".md")
                        || name.equals("calibers.md")
                        || Playbooks.FILE.endsWith("/" + name)) continue;
                String text = Files.readString(f).strip();
                if (meaningful(text)) out.append(text).append("\n\n");
            }
        } catch (IOException e) {
            throw new DatasetException("读取业务规则失败：" + e.getMessage(), e);
        }
        return out.toString();
    }

    /** Whether a rule file says more than headings and Wren's placeholder sentence. */
    private static boolean meaningful(String text) {
        return text.lines()
                .map(String::strip)
                .anyMatch(
                        l ->
                                !l.isEmpty()
                                        && !l.startsWith("#")
                                        && !l.startsWith("Add custom rules or guidelines"));
    }

    private static boolean assessed(CaliberList list) {
        return !list.offline().isEmpty()
                || list.calibers().stream().anyMatch(c -> c.assess() != null);
    }

    // ------------------------------------------------------------------ table card

    /** What {@code open_table} returns for a table, or null when the table is not in the index. */
    public static String table(Path published, String name) {
        String card = card(published, name);
        if (card == null) return null;
        String rules = TableRules.read(published, humanRules(published)).of(name.strip());
        return rules.isEmpty() ? card : card.stripTrailing() + "\n\n## 这张表的业务规则\n\n" + rules;
    }

    private static String card(Path published, String name) {
        if (published == null || name == null || name.isBlank()) return null;
        String key = name.strip().toLowerCase(Locale.ROOT);
        if (key.equals(CaliberAssessment.CUBE) || key.equals("考核结果")) {
            String cube = cubeText(published, CaliberAssessment.CUBE_PATH);
            return cube == null
                    ? null
                    : "# "
                            + CaliberAssessment.CUBE
                            + "（考核结果）\n"
                            + cube
                            + CaliberCompiler.assessmentRules();
        }
        for (Map.Entry<String, String> e : CaliberCompiler.lists(published).entrySet()) {
            CaliberList list = CaliberList.parse(e.getKey(), e.getValue()).list();
            if (list == null || !names(list).contains(key)) continue;
            if (!CaliberCompiler.compiledLists(published).contains(list)) return null;
            return listCard(published, e.getKey(), list);
        }
        for (Map.Entry<String, DetailDeclaration> e :
                DetailDeclaration.compiled(published).entrySet()) {
            DetailDeclaration d = e.getValue();
            if (!d.entry().equalsIgnoreCase(key) && !d.model().equalsIgnoreCase(key)) continue;
            DetailValues values = DetailValues.load(published, e.getKey());
            return "# "
                    + d.entry()
                    + "（对象统计表）\n"
                    + (d.description() == null ? "" : d.description() + "\n\n")
                    + CaliberCompiler.detailRules(published, List.of(d)).strip()
                    + "\n"
                    + (values == null ? "" : values.render(d));
        }
        return null;
    }

    /** The names the model may use for a table: its Cube, model and View. */
    private static Set<String> names(CaliberList list) {
        return Set.of(
                list.cubeName().toLowerCase(Locale.ROOT),
                list.model().toLowerCase(Locale.ROOT),
                list.viewName().toLowerCase(Locale.ROOT));
    }

    private static String listCard(Path published, String key, CaliberList list) {
        StringBuilder out = new StringBuilder("# ").append(list.cubeName()).append('\n');
        DimensionDictionary dict = DimensionDictionary.read(published, key);
        RowCatalogs.Loaded loaded = list.lookup() == null ? null : RowCatalogs.load(published, key);
        // A lookup table is described from its list; its Cube only says how it is computed.
        if (loaded != null)
            out.append(CaliberRows.guide(list, dict)).append(lookupSection(list, dict, loaded));
        else {
            String cube = cubeText(published, "cubes/" + list.cubeName() + "/metadata.yml");
            if (cube != null) out.append(cube);
            out.append("\n## 口径\n").append(CaliberCompiler.caliberWords(list)).append('\n');
            String values = CaliberCompiler.scopeValueLines(list, dict);
            if (!values.isEmpty())
                out.append("\n## 统计范围取值\n\n")
                        .append(
                                "filters"
                                    + " 里的范围取值必须是下列原值。用户的词与原值字面不同、意思相同（如全称与简称、错字）时，你判断对应哪个原值并在回答中写明；能对应多个原值时先问用户；只是相关、同类或所属大类的不算对应，说明没有这个取值。\n")
                        .append(values);
        }
        return out.toString();
    }

    /** The Cube's description and members as plain lines, without SQL expressions. */
    @SuppressWarnings("unchecked")
    static String cubeText(Path published, String path) {
        Path file = published.resolve(path);
        if (!Files.isRegularFile(file)) return null;
        Map<String, Object> cube;
        try {
            cube = YAML.readValue(file.toFile(), Map.class);
        } catch (IOException e) {
            throw new DatasetException("读取指标说明失败：" + e.getMessage(), e);
        }
        StringBuilder out = new StringBuilder();
        String description = description(cube);
        if (description != null) out.append(description).append('\n');
        members(out, "指标（measures）", (List<Map<String, Object>>) cube.get("measures"));
        members(out, "维度（dimensions）", (List<Map<String, Object>>) cube.get("dimensions"));
        return out.toString();
    }

    private static void members(StringBuilder out, String title, List<Map<String, Object>> items) {
        if (items == null || items.isEmpty()) return;
        List<String> texts = new ArrayList<>();
        for (Map<String, Object> m : items) texts.add(description(m));
        String shared = sharedLastSentence(texts);
        out.append("\n## ").append(title).append('\n');
        for (int i = 0; i < items.size(); i++) {
            out.append("- ").append(items.get(i).get("name"));
            String d = texts.get(i);
            if (d != null && shared != null)
                d = d.substring(0, d.length() - shared.length()).strip();
            if (d != null && !d.isEmpty()) out.append("：").append(d);
            out.append('\n');
        }
        if (shared != null) out.append("以上各项：").append(shared).append('\n');
    }

    /** The last sentence every description ends with, said once instead of on each line. */
    static String sharedLastSentence(List<String> texts) {
        if (texts.size() < 2 || texts.stream().anyMatch(t -> t == null)) return null;
        String first = texts.get(0);
        int cut = first.lastIndexOf('。', first.length() - 2);
        if (cut < 0 || !first.endsWith("。")) return null;
        String last = first.substring(cut + 1);
        return texts.stream().allMatch(t -> t.endsWith(last) && t.length() > last.length())
                ? last
                : null;
    }

    @SuppressWarnings("unchecked")
    private static String description(Map<String, Object> node) {
        Object p = node.get("properties");
        if (!(p instanceof Map<?, ?> props)) return null;
        Object d = ((Map<String, Object>) props).get("description");
        return d == null || d.toString().isBlank() ? null : d.toString().strip();
    }

    /** spec165: how to write a lookup table's filters, with its wordings and names. */
    private static String lookupSection(
            CaliberList list, DimensionDictionary dict, RowCatalogs.Loaded loaded) {
        List<String> terms = terms(list, dict);
        Map<String, List<String>> groups = valueGroups(list, dict, loaded);
        String term = list.calibers().isEmpty() ? null : list.calibers().get(0).name();
        String value = groups.values().stream().flatMap(List::stream).findFirst().orElse(null);
        StringBuilder out =
                new StringBuilder(
                        """

                        ## 查询写法

                        用 query_cube 时，先理解用户问的是什么，再把限定统计范围的词逐个对应到本表的原值，写进 scope；具体取哪一行由平台确定，不写列条件：
                        - scope 每项写 {mention: 用户原词, value: 本表原值}。原值来自下面的“业务叫法”或“名称清单”%s；清单没列全时用 find_names 查。
                        - 用户的词就在“业务叫法”里时，value 照写这个词，平台按人配置的条件取数，不要换成名称清单里相近的名称。
                        - 用户的词和原值字面不同、意思相同（全称与简称、错字、口语叫法）时，由你判断对应哪个原值，并在 assumptions 里写明（如“话费付费按话费支付统计”）；可能是几个之一时 value 写 名称A|名称B，平台会请用户选。只是相关、同类或所属大类的不算对应，如实告诉用户没有这个取值。
                        - 同一个名称在几个维度里都有时，加 column 写明维度；只在一个维度里时省略 column。
                        - 按维度拆开看（如“按渠道”“各省”）写 groupBy，平台去掉汇总行并另给总数；同一维度有多级、没说哪一级时用最上一级。看走势时 groupBy 写 period。
                        - 趋势、峰值、对比、占比、原因这类分析要求写进 analysis，不写进 scope；语气词和展示要求什么都不用写。
                        - 业务和统计对象只用来选表，不写进 scope。用户没有限定对象时 scope 留空。一次查询对应一个对象；并列比较几个对象时每个对象各查一次，其他对象的词写进 separate。追问时把上文仍然有效的限定词一起写上。
                        - 没说时间时不写 period，由平台按默认日期规则补；说了时间在 filters 写 period 条件（见上面的“时间”），filters 里不写别的条件。
                        某个组合有没有数据以查询结果为准，不要没查就回答“没有”；平台查到几处含义不同的数时都列给用户，平台要求先问用户时不给数字。
                        """
                                .formatted(
                                        term == null && value == null
                                                ? ""
                                                : "（如 "
                                                        + (term == null
                                                                ? ""
                                                                : "{mention: "
                                                                        + term
                                                                        + ", value: "
                                                                        + term
                                                                        + "}")
                                                        + (term != null && value != null ? "、" : "")
                                                        + (value == null
                                                                ? ""
                                                                : "{mention: "
                                                                        + value
                                                                        + ", value: "
                                                                        + value
                                                                        + "}")
                                                        + "）"));
        if (!terms.isEmpty())
            out.append("\n## 业务叫法（人配置的，优先）\n").append(String.join("｜", terms)).append('\n');
        if (!groups.isEmpty()) out.append("\n## 名称清单\n");
        groups.forEach(
                (label, values) -> {
                    out.append("- ").append(label).append("：");
                    if (values.size() <= LISTED_IN_CARD) out.append(String.join("｜", values));
                    else
                        out.append("共 ")
                                .append(values.size())
                                .append(" 个，例如 ")
                                .append(String.join("｜", values.subList(0, SHOWN_WHEN_LARGE)))
                                .append("；其他名称用 find_names 查");
                    out.append('\n');
                });
        return out.toString();
    }

    /** Configured wordings: caliber names with their synonyms, then confirmed wordings. */
    static List<String> terms(CaliberList list, DimensionDictionary dict) {
        List<String> out = new ArrayList<>();
        for (CaliberList.Caliber c : list.calibers())
            if (!CaliberRows.pins(list, dict, c).isEmpty())
                out.add(CaliberCompiler.withSynonyms(c.name(), c.synonyms()));
        for (CaliberList.Wording w : list.lookup().words())
            out.add(
                    CaliberCompiler.withSynonyms(
                            w.say().get(0), w.say().subList(1, w.say().size())));
        return out;
    }

    /** The table's names by dimension family; configured wordings and codes are left out. */
    static Map<String, List<String>> valueGroups(
            CaliberList list, DimensionDictionary dict, RowCatalogs.Loaded loaded) {
        Set<String> covered = new LinkedHashSet<>();
        for (CaliberList.Caliber c : list.calibers()) {
            covered.add(QuestionWords.normalize(c.name()));
            c.synonyms().forEach(w -> covered.add(QuestionWords.normalize(w)));
        }
        list.lookup()
                .words()
                .forEach(w -> w.say().forEach(x -> covered.add(QuestionWords.normalize(x))));
        Map<String, Set<String>> labels = new LinkedHashMap<>();
        Map<String, Set<String>> names = new LinkedHashMap<>();
        Map<String, Set<String>> held = loaded.catalog().names();
        for (CaliberRows.Dimension d : CaliberRows.dimensions(list, dict)) {
            String family = CaliberRows.family(dict, d.column());
            labels.computeIfAbsent(family, f -> new LinkedHashSet<>())
                    .add(d.label().replaceAll("[一二三四五六七八九]级", ""));
            Set<String> into = names.computeIfAbsent(family, f -> new LinkedHashSet<>());
            for (Map.Entry<String, Set<String>> n : held.entrySet()) {
                if (!n.getValue().contains(d.column())
                        || covered.contains(QuestionWords.normalize(n.getKey()))
                        || code(n.getKey())
                        || d.totals().contains(n.getKey())) continue;
                DimensionDictionary.Value v = dict.value(d.column(), n.getKey());
                if (v != null && v.hidden()) continue;
                into.add(
                        CaliberCompiler.withSynonyms(
                                n.getKey(), v == null ? List.of() : v.aliases()));
            }
        }
        Map<String, List<String>> out = new LinkedHashMap<>();
        names.forEach(
                (family, values) -> {
                    if (!values.isEmpty())
                        out.put(String.join("、", labels.get(family)), List.copyOf(values));
                });
        return out;
    }

    /** A bare number is a code nobody says in a question. */
    static boolean code(String name) {
        return name.strip().matches("[0-9]+");
    }

    /** spec169: the plan properties a caliber knowledge base adds to {@code query_cube}. */
    public static Map<String, Object> planProperties() {
        return PlanArgs.schema();
    }

    // ------------------------------------------------------------------ find names

    /** A name of the table close to a word, where it sits and how close it is. */
    record Found(String name, String where, int rank) {}

    /** What {@code find_names} returns: for each word, the table's names close to it. */
    public static String find(Path published, String table, List<String> words) {
        if (published == null || table == null) return null;
        String key = table.strip().toLowerCase(Locale.ROOT);
        for (Map.Entry<String, String> e : CaliberCompiler.lists(published).entrySet()) {
            CaliberList list = CaliberList.parse(e.getKey(), e.getValue()).list();
            if (list == null || !names(list).contains(key)) continue;
            return found(pool(published, e.getKey(), list), words);
        }
        return null;
    }

    /** The candidates of each word in a pool of names. */
    static String found(Map<String, String> pool, List<String> words) {
        StringBuilder out = new StringBuilder();
        for (String word : words == null ? List.<String>of() : words) {
            if (word == null || word.isBlank()) continue;
            List<Found> found = search(pool, word.strip());
            out.append("「").append(word.strip()).append("」：");
            if (found.isEmpty()) out.append("这张表里没有相近的名称\n");
            else
                out.append(
                                String.join(
                                        "｜",
                                        found.stream()
                                                .map(f -> f.name() + "（" + f.where() + "）")
                                                .toList()))
                        .append('\n');
        }
        if (out.isEmpty()) return "请在 words 里写上要查的词。";
        return out.append("以上只是字面相近的候选，是否同一个意思由你判断；只是相关、同类或所属大类的不算对应。").toString();
    }

    /** Every name of the table a question may use, with where it is. */
    static Map<String, String> pool(Path published, String key, CaliberList list) {
        Map<String, String> out = new LinkedHashMap<>();
        DimensionDictionary dict = DimensionDictionary.read(published, key);
        for (CaliberList.Caliber c : list.calibers()) {
            out.putIfAbsent(c.name(), "口径");
            c.synonyms().forEach(w -> out.putIfAbsent(w, "口径「" + c.name() + "」的说法"));
        }
        if (list.lookup() != null)
            for (CaliberList.Wording w : list.lookup().words())
                w.say().forEach(x -> out.putIfAbsent(x, "业务叫法「" + w.say().get(0) + "」"));
        RowCatalogs.Loaded loaded = list.lookup() == null ? null : RowCatalogs.load(published, key);
        if (loaded != null) {
            Map<String, String> labels = new LinkedHashMap<>();
            for (CaliberRows.Dimension d : CaliberRows.dimensions(list, dict))
                labels.put(d.column(), d.label());
            // spec169: "渠道" names a dimension, not a value: it splits, it does not filter.
            Map<String, java.util.Set<String>> families = new LinkedHashMap<>();
            for (CaliberRows.Dimension d : CaliberRows.dimensions(list, dict))
                families.computeIfAbsent(
                                d.label().replaceAll("[一二三四五六七八九]级$", ""),
                                k -> new LinkedHashSet<>())
                        .add(d.label());
            loaded.catalog()
                    .names()
                    .forEach(
                            (name, columns) -> {
                                if (code(name)) return;
                                String where =
                                        String.join(
                                                "、",
                                                columns.stream()
                                                        .map(c -> labels.getOrDefault(c, c))
                                                        .distinct()
                                                        .toList());
                                out.putIfAbsent(name, where);
                                for (String c : columns) {
                                    DimensionDictionary.Value v = dict.value(c, name);
                                    if (v != null)
                                        v.aliases()
                                                .forEach(
                                                        a ->
                                                                out.putIfAbsent(
                                                                        a,
                                                                        where + "「" + name
                                                                                + "」的别名"));
                                }
                            });
            families.forEach(
                    (family, members) -> {
                        String levels = String.join("、", members);
                        for (String w : members) out.putIfAbsent(w, "维度名，按它拆开时写进 groupBy，不是取值");
                        out.putIfAbsent(
                                family, "维度名（" + levels + "），按它拆开时写进 groupBy，没说哪一级时用最上一级；不是取值");
                    });
        }
        for (CaliberList.Scope d : list.scenario().scope())
            for (String v : CaliberCompiler.describedValues(d, dict)) {
                out.putIfAbsent(v, CaliberCompiler.label(d));
                DimensionDictionary.Value e = dict.value(d.column(), v);
                if (e != null)
                    e.aliases()
                            .forEach(
                                    a ->
                                            out.putIfAbsent(
                                                    a,
                                                    CaliberCompiler.label(d) + "「" + v + "」的别名"));
            }
        return out;
    }

    /** Names equal to, containing, contained in or one edit away from the word, closest first. */
    static List<Found> search(Map<String, String> pool, String word) {
        String w = QuestionWords.normalize(word);
        List<Found> out = new ArrayList<>();
        pool.forEach(
                (name, where) -> {
                    String n = QuestionWords.normalize(name);
                    if (n.isEmpty()) return;
                    int rank;
                    if (n.equals(w)) rank = 0;
                    else if (n.contains(w) || w.contains(n) && n.length() >= 2) rank = 1;
                    else if (Math.min(n.length(), w.length()) >= 3 && distance(n, w) <= 1) rank = 2;
                    else if (w.length() >= 2 && nearPart(n, w)) rank = 2;
                    else if (shared(n, w) >= 0.5) rank = 3;
                    else return;
                    out.add(new Found(name, where, rank));
                });
        out.sort(Comparator.comparingInt(Found::rank).thenComparingInt(f -> f.name().length()));
        return out.size() > FOUND_PER_WORD ? out.subList(0, FOUND_PER_WORD) : out;
    }

    /** Whether some part of the name as long as the word differs from it by one character. */
    static boolean nearPart(String name, String word) {
        if (name.length() < word.length()) return false;
        // A two-character word only matches the start of a name with the same first character:
        // anything looser lists every name ending alike (篮球 for 台球).
        if (word.length() == 2 && name.charAt(0) != word.charAt(0)) return false;
        int last = word.length() > 2 ? name.length() - word.length() : 0;
        for (int i = 0; i <= last; i++)
            if (distance(name.substring(i, i + word.length()), word) <= 1) return true;
        return false;
    }

    /** Share of the shorter text's characters pairs found in the other. */
    static double shared(String a, String b) {
        String shorter = a.length() <= b.length() ? a : b;
        String longer = shorter == a ? b : a;
        if (shorter.length() < 2) return 0;
        int hit = 0;
        for (int i = 0; i + 2 <= shorter.length(); i++)
            if (longer.contains(shorter.substring(i, i + 2))) hit++;
        return (double) hit / (shorter.length() - 1);
    }

    static int distance(String a, String b) {
        int[] prev = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) prev[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            int[] cur = new int[b.length() + 1];
            cur[0] = i;
            for (int j = 1; j <= b.length(); j++)
                cur[j] =
                        Math.min(
                                Math.min(cur[j - 1] + 1, prev[j] + 1),
                                prev[j - 1] + (a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1));
            prev = cur;
        }
        return prev[b.length()];
    }
}
