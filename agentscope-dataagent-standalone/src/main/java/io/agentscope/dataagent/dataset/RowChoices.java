package io.agentscope.dataagent.dataset;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * spec165, narrowed by spec170 (ADR0173): what the model chose for each word of the user, one
 * filter per word. The platform checks facts only: the word is in the user's text and the chosen
 * value is a configured wording or a name of this table. How the model matched a word to a value
 * is its own reading, recorded as such for the answer's sources; a choice the model left open,
 * several names for one word, is put to the user.
 */
final class RowChoices {
    static final String TERM = "term";
    static final String VALUE = "value";
    static final String NONE = "none";
    private static final Set<String> KINDS = Set.of(TERM, VALUE, NONE);

    private record Choice(String kind, String word, List<String> names) {}

    private final List<Choice> choices = new ArrayList<>();
    private final List<String> words = new ArrayList<>();
    private final Map<String, List<NameCatalog.Pin>> meanings = new LinkedHashMap<>();
    private final Map<String, String> chosen = new LinkedHashMap<>();
    private final Map<String, Grounding.Source> sources = new LinkedHashMap<>();
    private final Map<String, String> mapped = new LinkedHashMap<>();
    private final Map<String, String> replaced = new LinkedHashMap<>();

    /** Takes a choice filter; false when the filter is something else. */
    boolean accept(String filter) {
        String[] p = filter.split(":", 3);
        if (p.length < 3 || !KINDS.contains(p[0].strip())) return false;
        // Names may contain commas, so each filter carries one word.
        String[] sides = p[2].split("[=＝]", 2);
        String word = sides[0].strip();
        if (word.isEmpty()) return false;
        String right = sides.length < 2 || sides[1].isBlank() ? word : sides[1].strip();
        choices.add(
                new Choice(
                        p[0].strip(),
                        word,
                        java.util.Arrays.stream(right.split("[|｜]"))
                                .map(String::strip)
                                .filter(v -> !v.isEmpty())
                                .toList()));
        return true;
    }

    /** The user's words that now have a meaning, in the order written. */
    List<String> words() {
        return List.copyOf(words);
    }

    /** The conditions each word stands for; empty when it only names what is counted. */
    Map<String, List<NameCatalog.Pin>> meanings() {
        return meanings;
    }

    /** The value each word was read as. */
    Map<String, String> chosen() {
        return chosen;
    }

    /** Who matched each word to its value. */
    Map<String, Grounding.Source> sources() {
        return sources;
    }

    /** The words the model matched to a value written differently, to that value. */
    Map<String, String> mapped() {
        return mapped;
    }

    /** The user's words a person configured, to the different value the model wrote for them. */
    Map<String, String> replaced() {
        return replaced;
    }

    /** Values that only say "not limited"; 全国 is a place, so it is not one of them. */
    private static final java.util.Set<String> OVERALL =
            java.util.Set.of("整体", "总体", "全部", "汇总", "合计", "总计");

    static final String ABSENT = "本表的业务叫法和维度值里都没有";

    /**
     * Checks every choice against facts; the text to return to the model when one does not
     * stand, or null. {@code elsewhere} names the other table and column holding a value, or
     * null.
     */
    String resolve(
            QuestionWords vocabulary,
            NameCatalog catalog,
            RowQuery.Asked asked,
            Function<String, String> elsewhere,
            boolean dated,
            java.util.function.Predicate<String> counted) {
        Map<String, String> names = new LinkedHashMap<>();
        catalog.names().keySet().forEach(n -> names.put(QuestionWords.normalize(n), n));
        List<String> missing = new ArrayList<>();
        List<String> hints = new ArrayList<>();
        for (Choice c : choices) {
            boolean said =
                    asked.question() == null || asked.now(c.word()) || asked.before(c.word());
            if (!said) return "「" + c.word() + "」不在用户的原话里。mention 照抄用户原话里的词，value 写它对应的本表原值。";
            // A date written as a choice is the period's, which the query carries.
            if (dated
                    && QuestionWords.dates(c.word())
                            .equals(List.of(QuestionWords.normalize(c.word())))) continue;
            // A word of what the table counts (付费用户) sets no condition however it is written.
            List<NameCatalog.Pin> own = vocabulary.configured(c.word());
            if (own != null ? own.isEmpty() : counted.test(c.word())) {
                add(c.word(), c.word(), List.of(), Grounding.Source.USER);
                continue;
            }
            // A person configured exactly this word, so what it means is settled: the model only
            // reads words nobody configured. A word of an earlier message may have been narrowed
            // since (“我指的是足球通”), so the model's value stands when the user says it now.
            boolean narrowed =
                    asked.question() != null
                            && !asked.now(c.word())
                            && c.names().stream().allMatch(asked::now);
            if (own != null && !narrowed) {
                String wrote = String.join("、", c.names());
                if (!NONE.equals(c.kind()) && !sameAs(own, c, vocabulary))
                    replaced.put(c.word(), wrote);
                add(
                        c.word(),
                        c.word(),
                        own,
                        named(own, c.word()) ? Grounding.Source.USER : Grounding.Source.ALIAS);
                continue;
            }
            if (c.names().size() > 1 && !NONE.equals(c.kind())) return ask(c.word(), c.names());
            // "none" says the model found no name: the word itself is looked up as written.
            String value = NONE.equals(c.kind()) ? c.word() : c.names().get(0);
            List<NameCatalog.Pin> pins = vocabulary.configured(value);
            if (pins == null) {
                String name = names.get(QuestionWords.normalize(value));
                if (name == null && OVERALL.contains(value.strip())) {
                    // The table has no total under any name: the object is simply not limited,
                    // and the query lists its parts when it has no total row.
                    add(c.word(), c.word(), List.of(), Grounding.Source.USER);
                    continue;
                }
                if (name == null) {
                    missing.add(c.word());
                    String where = elsewhere.apply(value);
                    List<String> near = vocabulary.near(value, 5);
                    if (where != null) hints.add(where);
                    else if (!near.isEmpty())
                        hints.add("「" + value + "」相近的本表名称：" + String.join("、", near) + "。");
                    continue;
                }
                value = name;
                pins = List.of(new NameCatalog.Pin(null, name));
            }
            Grounding.Source source;
            if (QuestionWords.normalize(c.word()).equals(QuestionWords.normalize(value)))
                source = Grounding.Source.USER;
            else if (pins.equals(vocabulary.configured(c.word()))) source = Grounding.Source.ALIAS;
            else {
                source = Grounding.Source.MODEL;
                mapped.put(c.word(), value);
            }
            add(c.word(), value, pins, source);
        }
        if (missing.isEmpty()) return null;
        return ABSENT
                + "「"
                + String.join("」「", missing)
                + "」，平台不给数。"
                + String.join("", hints)
                + "清单里有和它意思相同的名称（全称与简称、错字、别的说法）时，value 直接写那个名称"
                + "再查（可以先用 find_names 查候选），不必先问用户，在 assumptions 里写明对应关系。只是相关、同类或它所属的大类不算意思相同："
                + "这时如实告诉用户没有按这个说法统计的数据，可以列出相关名称供他选，不要用它们查数，也不要改查别的表凑数。";
    }

    /** Whether the model's value says what the configured word means. */
    private static boolean sameAs(List<NameCatalog.Pin> own, Choice c, QuestionWords vocabulary) {
        if (c.names().size() != 1) return false;
        String value = c.names().get(0);
        return QuestionWords.normalize(value).equals(QuestionWords.normalize(c.word()))
                || own.equals(vocabulary.configured(value))
                // The configured condition also lists the levels above the value it ends at.
                || !own.isEmpty() && named(own.subList(own.size() - 1, own.size()), value);
    }

    private static boolean named(List<NameCatalog.Pin> pins, String word) {
        return pins.stream()
                .allMatch(
                        p ->
                                QuestionWords.normalize(p.value())
                                        .equals(QuestionWords.normalize(word)));
    }

    private void add(
            String word, String value, List<NameCatalog.Pin> pins, Grounding.Source source) {
        if (!words.contains(word)) words.add(word);
        meanings.put(word, pins);
        chosen.put(word, value);
        sources.put(word, source);
    }

    private static String ask(String word, List<String> names) {
        return "平台没有查数：「"
                + word
                + "」和「"
                + String.join("」「", names)
                + "」不能确定是同一个。请先问用户“您说的“"
                + word
                + "”是指"
                + String.join("、", names)
                + (names.size() > 1 ? "中的哪一个" : "")
                + "吗？”，本轮不要给出数字，也不要改用别的写法再查；用户确认后再按同样的写法查询。";
    }
}
