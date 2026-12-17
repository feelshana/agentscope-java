package io.agentscope.dataagent.dataset;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * spec165: what the model chose from the listed wordings and names, one filter per word of the
 * user. What the text itself settles is settled by the platform whichever way the model wrote it:
 * a configured wording, a name, a table's own subject word. Only a word the text does not settle
 * takes the model's choice: a listed name it chose by meaning (意甲 for 意大利甲级联赛) is used, and
 * the answer has to say which name stood for the user's word. Only a choice the model left open,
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
    private final Map<String, String> mapped = new LinkedHashMap<>();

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

    /** The user's words that now have a meaning. */
    List<String> words() {
        return List.copyOf(words);
    }

    Map<String, List<NameCatalog.Pin>> meanings() {
        return meanings;
    }

    /** The user's words the model read as a listed name the text does not settle, to that name. */
    Map<String, String> mapped() {
        return mapped;
    }

    static final String ABSENT = "本表的业务叫法和维度值里都没有";

    /**
     * Listed wordings the user did not say, read as the words they did say when the row is the
     * same: 全场景 added to a question about the whole, or 甲视频大屏 for 大屏. {@code same} gives
     * the user's words, or null when the wording would change the row.
     */
    void sayAsAsked(
            QuestionWords vocabulary,
            RowQuery.Asked asked,
            java.util.function.Function<List<NameCatalog.Pin>, List<String>> same) {
        choices.removeIf(
                c -> {
                    if (asked.now(c.word()) || asked.before(c.word())) return false;
                    List<NameCatalog.Pin> pins = vocabulary.configured(c.word());
                    List<String> said = pins == null ? null : same.apply(pins);
                    if (said != null) said.forEach(w -> add(w, null));
                    return said != null;
                });
    }

    /** Checks every choice; the text to return to the model when one does not stand, or null. */
    String resolve(QuestionWords vocabulary, NameCatalog catalog, RowQuery.Asked asked) {
        Map<String, String> names = new LinkedHashMap<>();
        catalog.names().keySet().forEach(n -> names.put(QuestionWords.normalize(n), n));
        List<QuestionWords.Token> written = new ArrayList<>();
        if (asked.question() != null) written.addAll(vocabulary.read(asked.question()).tokens());
        List<String> missing = new ArrayList<>();
        for (Choice c : choices) {
            List<String> settled = settled(vocabulary, written, c.word());
            boolean said =
                    asked.question() == null || asked.now(c.word()) || asked.before(c.word());
            if (!said && (settled == null || settled.equals(List.of(c.word()))))
                return "「" + c.word() + "」不在用户的原话里。等号左边写用户说过的词，右边写它对应的清单名称，例如 value:eq:用户的词=清单名称。";
            if (settled != null) {
                // "播放类型=直播" says where 直播 is: the name must not be lost with the label.
                if (settled.isEmpty() && c.names().size() == 1) {
                    String name = c.names().get(0);
                    boolean known =
                            vocabulary.configured(name) != null
                                    || names.containsKey(QuestionWords.normalize(name));
                    if (known
                            && !QuestionWords.normalize(name)
                                    .equals(QuestionWords.normalize(c.word()))) {
                        if (asked.question() != null && !asked.now(name) && !asked.before(name))
                            return ask(c.word(), List.of(name));
                        add(name, null);
                        continue;
                    }
                }
                settled.forEach(w -> add(w, null));
                continue;
            }
            if (NONE.equals(c.kind())) {
                missing.add(c.word());
                continue;
            }
            if (c.names().size() > 1) return ask(c.word(), c.names());
            String chosen = c.names().get(0);
            List<NameCatalog.Pin> pins = vocabulary.configured(chosen);
            if (pins == null) {
                String name = names.get(QuestionWords.normalize(chosen));
                if (name == null) {
                    missing.add(c.word());
                    continue;
                }
                pins = List.of(new NameCatalog.Pin(null, name));
            }
            boolean confirmed = asked.question() != null && !asked.now(c.word());
            if (!confirmed && !writes(c.word(), chosen, vocabulary, names)) {
                // Another table's own wording means that table's thing: not read as a name here.
                if (vocabulary.read(c.word()).tokens().stream()
                        .anyMatch(t -> t.role() == QuestionWords.Role.ELSEWHERE))
                    return ask(c.word(), List.of(chosen));
                mapped.put(c.word(), chosen);
            }
            add(c.word(), pins);
        }
        if (missing.isEmpty()) return null;
        return ABSENT
                + "「"
                + String.join("」「", missing)
                + "」，平台不给数。清单里有和它意思相同的名称（全称与简称、错字、别的说法）时，直接写成"
                + " value:eq:原词=清单名称 再查，不必先问用户，回答写明对应关系。只是相关、同类或它所属的大类不算意思相同："
                + "这时如实告诉用户没有按这个说法统计的数据，可以列出相关名称供他选，不要用它们查数，也不要改查别的表凑数。";
    }

    private void add(String word, List<NameCatalog.Pin> pins) {
        if (!words.contains(word)) words.add(word);
        if (pins != null) meanings.put(word, pins);
    }

    /**
     * The words the text itself settles for a choice: the longer wording of the question it is
     * part of (足球 of 足球会员), or what it reads as. Empty when it only names the table's
     * subject; null when the text does not settle it.
     */
    private static List<String> settled(
            QuestionWords vocabulary, List<QuestionWords.Token> written, String word) {
        String w = QuestionWords.normalize(word);
        QuestionWords.Reading own = vocabulary.read(word);
        for (QuestionWords.Token t : written)
            if (t.word() != null
                    && (t.text().contains(w)
                            || own.complete()
                                    && !own.conditions().isEmpty()
                                    && own.conditions().equals(t.word().conditions())))
                return t.role() == QuestionWords.Role.CONDITION ? List.of(t.text()) : List.of();
        // 话费付费 of "话费付费用户" runs into the next word: take the words it covers.
        for (int from = 0; from < written.size(); from++) {
            StringBuilder text = new StringBuilder();
            List<String> covered = new ArrayList<>();
            for (int i = from; i < written.size(); i++) {
                QuestionWords.Token t = written.get(i);
                if (t.role() == QuestionWords.Role.UNKNOWN
                        || t.role() == QuestionWords.Role.ELSEWHERE) break;
                text.append(t.text());
                if (t.role() == QuestionWords.Role.CONDITION) covered.add(t.text());
                if (text.length() >= w.length()) {
                    if (text.toString().startsWith(w)) return covered;
                    break;
                }
            }
        }
        // Another table's word says nothing here: it is not the same as having no condition.
        if (!own.complete()
                || own.tokens().stream().anyMatch(t -> t.role() == QuestionWords.Role.ELSEWHERE))
            return null;
        return own.conditionTokens().stream().map(QuestionWords.Token::text).toList();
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

    /**
     * Whether the word is the chosen name itself as people shorten it: the whole name, its only
     * start or bracketed part, or its characters in order, and no other name reads the same way.
     */
    private static boolean writes(
            String word, String chosen, QuestionWords vocabulary, Map<String, String> names) {
        String w = QuestionWords.normalize(word).replace("的", "");
        String n = QuestionWords.normalize(chosen);
        if (w.equals(n)) return true;
        if (w.length() < 2 || !shortens(vocabulary, w, n)) return false;
        for (String other : names.keySet())
            if (!other.equals(n) && (other.equals(w) || shortens(vocabulary, w, other)))
                return false;
        for (String other : vocabulary.configuredWords())
            if (!other.equals(n)
                    && shortens(vocabulary, w, other)
                    && !java.util.Objects.equals(
                            vocabulary.configured(other), vocabulary.configured(n))) return false;
        return true;
    }

    private static boolean shortens(QuestionWords vocabulary, String w, String name) {
        return name.startsWith(w)
                || name.contains("(" + w + ")")
                || !vocabulary.namesSubject(w) && QuestionWords.abbreviates(w, name);
    }
}
