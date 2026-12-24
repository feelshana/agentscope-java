package io.agentscope.dataagent.dataset;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * spec170 (ADR0173): which stretches of the user's question the model's query does not account
 * for. A stretch is accounted for when the query writes it (a scope word, a split, a period), when
 * it is one of the table's own words (what it counts, its indicators, its dimensions), when the
 * model's analysis or assumptions quote it, or when it is a word of asking. Nothing is read for
 * its meaning: the rest is put to the model once, and an unchanged query then stands with the
 * stretch reported as unused.
 */
final class QuestionCoverage {

    /** Shorter leftovers are grammar, not a condition left out. */
    private static final int SHORTEST = 2;

    /** Verbs and time words any question about numbers may carry. */
    private static final Set<String> VERBS =
            Set.of(
                    "达到", "到达", "出现", "发生", "变成", "成为", "来看", "来说", "一下", "时候", "什么时候", "哪天", "哪一天",
                    "哪个月", "那天", "当天", "之后", "之前", "以后", "以前", "开始", "结束", "又", "再", "了吗", "多了",
                    "少了", "怎么", "回事", "具体", "大概", "大约", "左右", "情况下", "期间", "这段", "峰值", "高峰", "低谷",
                    "谷值", "顶峰", "峰", "谷");

    private static final Set<String> FILLERS = fillerSet();

    private static Set<String> fillerSet() {
        Set<String> out = new LinkedHashSet<>(QuestionWords.fillers());
        out.addAll(VERBS);
        return out;
    }

    private static final int LONGEST_FILLER =
            FILLERS.stream().mapToInt(String::length).max().orElse(1);

    private QuestionCoverage() {}

    /** The stretches not accounted for, and the dates said without a period. */
    record Gaps(List<String> words, List<String> dates) {
        boolean none() {
            return words.isEmpty() && dates.isEmpty();
        }
    }

    /**
     * @param written the words the query and the table account for, matched wherever they stand
     * @param quoted free texts of the model (analysis, assumptions, separate) whose stretches of
     *     the question are accounted for
     * @param dated whether the query carries a period, accounting for the dates of the question
     * @param names the table's names and wordings that set a condition: a stretch running into
     *     one is reported as that name (自主 of 自主付费用户 is 自主付费)
     */
    static Gaps of(
            String question,
            Collection<String> written,
            Collection<String> quoted,
            boolean dated,
            Collection<String> names,
            Collection<String> mentions) {
        String q = QuestionWords.normalize(question);
        int n = q.length();
        boolean[] covered = new boolean[n];
        for (int i = 0; i < n; i++) if (!Character.isLetterOrDigit(q.charAt(i))) covered[i] = true;
        List<String> words = new ArrayList<>();
        for (String w : written) {
            String x = QuestionWords.normalize(w);
            if (!x.isEmpty()) words.add(x);
        }
        // Longer words first, so 黄金会员 is taken whole before 会员.
        words.sort((a, b) -> b.length() - a.length());
        for (String w : words)
            for (int at = q.indexOf(w); at >= 0; at = q.indexOf(w, at + 1))
                mark(covered, at, at + w.length());
        // 高质量直播播放用户: a mention written inside one of the table's words leaves it whole.
        for (String w : words)
            for (String m : mentions) {
                String x = QuestionWords.normalize(m);
                if (x.isEmpty() || w.length() < SHORTEST + 1) continue;
                for (int k = 1; k < w.length(); k++) {
                    String split = w.substring(0, k) + x + w.substring(k);
                    for (int at = q.indexOf(split); at >= 0; at = q.indexOf(split, at + 1))
                        mark(covered, at, at + split.length());
                }
            }
        List<String> dates = new ArrayList<>();
        for (int[] t : QuestionWords.times(q)) {
            if (t[2] == 0 || dated) mark(covered, t[0], t[1]);
            else if (!allCovered(covered, t[0], t[1])) {
                dates.add(q.substring(t[0], t[1]));
                mark(covered, t[0], t[1]);
            }
        }
        StringBuilder said = new StringBuilder();
        for (String t : quoted) if (t != null) said.append(QuestionWords.normalize(t)).append('\n');
        String text = said.toString();
        for (int i = 0; i < n; i++) {
            if (covered[i]) continue;
            int end = i;
            for (int j = i + SHORTEST; j <= n; j++)
                if (text.contains(q.substring(i, j))) end = j;
                else break;
            if (end > i) mark(covered, i, end);
        }
        Set<String> left = new LinkedHashSet<>();
        for (int i = 0; i < n; ) {
            if (covered[i]) {
                i++;
                continue;
            }
            int j = i;
            while (j < n && !covered[j]) j++;
            String run = q.substring(i, j);
            if (run.length() >= SHORTEST && !fillers(run)) {
                List<String> named = overlapping(q, i, j, names);
                if (named.isEmpty()) left.add(trim(run));
                else left.addAll(named);
            }
            i = j;
        }
        return new Gaps(List.copyOf(left), dates);
    }

    /** The names written in the question across {@code [from, to)}, longest first. */
    private static List<String> overlapping(String q, int from, int to, Collection<String> names) {
        List<String> out = new ArrayList<>();
        for (String name : names) {
            String w = QuestionWords.normalize(name);
            if (w.length() < SHORTEST) continue;
            for (int at = q.indexOf(w); at >= 0; at = q.indexOf(w, at + 1))
                if (at < to && at + w.length() > from) {
                    out.add(name);
                    break;
                }
        }
        out.sort((a, b) -> b.length() - a.length());
        // 自主付费 already says 自主: shorter names inside a reported one are dropped.
        List<String> kept = new ArrayList<>();
        for (String w : out)
            if (kept.stream()
                    .noneMatch(
                            k -> QuestionWords.normalize(k).contains(QuestionWords.normalize(w))))
                kept.add(w);
        return kept;
    }

    private static void mark(boolean[] covered, int from, int to) {
        for (int i = from; i < to && i < covered.length; i++) covered[i] = true;
    }

    private static boolean allCovered(boolean[] covered, int from, int to) {
        for (int i = from; i < to; i++) if (!covered[i]) return false;
        return true;
    }

    /** Single characters that are grammar wherever they stand. */
    private static final String GRAMMAR = "的了吗呢吧啊呀么是有在和与及或也都还又就才把被将对从到至按以为这那各每中里内上下";

    /**
     * Whether the run is made of asking and linking words only. Single characters alone do not
     * make one unless they are grammar: 个人 is two fillers but a word of its own.
     */
    private static boolean fillers(String run) {
        int n = run.length();
        boolean[] any = new boolean[n + 1];
        boolean[] word = new boolean[n + 1];
        boolean[] grammar = new boolean[n + 1];
        any[n] = grammar[n] = true;
        for (int i = n - 1; i >= 0; i--)
            for (int len = 1; len <= LONGEST_FILLER && i + len <= n; len++) {
                String piece = run.substring(i, i + len);
                if (!FILLERS.contains(piece)) continue;
                any[i] |= any[i + len];
                word[i] |= len > 1 && any[i + len] || word[i + len];
                grammar[i] |=
                        (len > 1 || GRAMMAR.indexOf(piece.charAt(0)) >= 0) && grammar[i + len];
            }
        return word[0] || grammar[0];
    }

    /** A leftover without the asking words around it: 的台球 is 台球, 会员有多少 is 会员. */
    private static String trim(String run) {
        String out = run;
        boolean cut = true;
        while (cut) {
            cut = false;
            for (int len = Math.min(LONGEST_FILLER, out.length() - SHORTEST); len >= 1; len--) {
                if (FILLERS.contains(out.substring(0, len))) {
                    out = out.substring(len);
                    cut = true;
                    break;
                }
                if (FILLERS.contains(out.substring(out.length() - len))) {
                    out = out.substring(0, out.length() - len);
                    cut = true;
                    break;
                }
            }
        }
        return out;
    }
}
