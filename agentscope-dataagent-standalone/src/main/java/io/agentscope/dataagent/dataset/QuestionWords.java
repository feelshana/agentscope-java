package io.agentscope.dataagent.dataset;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * spec165: accounts for every word of a question. Each stretch of the text is a wording people
 * confirmed, a name in the data, or words that carry no condition; what is left has no basis, and
 * a question with such words gets no number. It never guesses by meaning.
 */
public final class QuestionWords {

    /** Where a word's reading comes from. */
    public enum Basis {
        /** A wording a person confirmed; it may carry no condition (a measure's wording). */
        CONFIRMED,
        /** The name as the data writes it. */
        NAME,
        /** The only name with this text in brackets or at its start. */
        PART,
        /** The only name with these characters in this order, beginning alike. */
        SHORT
    }

    public record Word(String text, Basis basis, List<NameCatalog.Pin> conditions) {}

    /** What one stretch of the text is. */
    public enum Role {
        /** Sets a condition on this table. */
        CONDITION,
        /** This table's own vocabulary without a condition: measures, audience, column labels. */
        SUBJECT,
        /** Vocabulary of another table of the project. */
        ELSEWHERE,
        /** Asking, time and grammar: true for any subject. */
        ASKING,
        /** Punctuation or a connector: what follows may be about another object. */
        SPLIT,
        UNKNOWN
    }

    /** {@code part} counts the stretches between splits, so words of one phrase share it. */
    public record Token(String text, Role role, Word word, int part) {}

    /** {@code unexplained} keeps each unbroken stretch that has no basis. */
    public record Reading(List<Word> words, List<String> unexplained, List<Token> tokens) {
        public List<NameCatalog.Pin> conditions() {
            return words.stream().flatMap(w -> w.conditions().stream()).toList();
        }

        public boolean complete() {
            return unexplained.isEmpty();
        }

        public List<Token> conditionTokens() {
            return tokens.stream().filter(t -> t.role() == Role.CONDITION).toList();
        }

        /** Whether an unexplained stretch sits in a phrase naming this table's objects. */
        public boolean inPhrase(Token unknown) {
            return tokens.stream()
                    .anyMatch(t -> t.part() == unknown.part() && named(t) && t != unknown);
        }

        /** Whether an unexplained stretch directly qualifies one of this table's words. */
        public boolean qualifies(Token unknown) {
            int at = tokens.indexOf(unknown);
            return near(at, -1) || near(at, 1);
        }

        /** Whether an unexplained stretch is written right in front of this table's subject. */
        public boolean modifiesSubject(Token unknown) {
            for (int i = tokens.indexOf(unknown) + 1; i > 0 && i < tokens.size(); i++) {
                if (PARTICLES.contains(tokens.get(i).text())) continue;
                return tokens.get(i).role() == Role.SUBJECT;
            }
            return false;
        }

        private boolean near(int at, int step) {
            for (int i = at + step; i >= 0 && i < tokens.size(); i += step) {
                if (PARTICLES.contains(tokens.get(i).text())) continue;
                return named(tokens.get(i));
            }
            return false;
        }

        private static boolean named(Token t) {
            return t.role() == Role.CONDITION || t.role() == Role.SUBJECT;
        }
    }

    private static final Set<String> PARTICLES = Set.of("的", "了", "类");

    /** Words of asking, true for any subject. Subject words are confirmed per table instead. */
    private static final Set<String> ASKING =
            words(
                    "大家 咱们 我们 你们 两边 双方 多长 多久 请问 请 麻烦 帮我 帮忙 给我 告诉我 我想知道 我想看 我想 我要 想知道 想看 想问 再问 问一下"
                        + " 问下 问 再 看下 看看 看一下 看 查下 查一下 查询 查看 查 统计一下 统计 分析一下 分析下 分析 列出 列一下 展示 显示 给出"
                        + " 说明 介绍 总结 对比一下 比较一下",
                    "有多少 多少 是多少 有几个 几个 多少人 多少个 多少户 几 哪个 哪些 哪类 哪种 哪一个 什么 怎么样 怎样 如何 为什么 为何 原因"
                            + " 什么原因 是否 有没有 吗 呢 吧 啊 呀 么",
                    "的 了 是 有 在 中 里 内 下 上 被 把 将 由 对 于 从 到 至 按 按照 根据 以 用 就 就是 也 都 还 又 才 只 仅 要 会"
                            + " 能 可以 那 那么 那个 这 这个 这些 那些 它 其 其中 之 之间 为 说的是 指的是 我说的是 我是说 算",
                    "各 各个 各类 各种 每个 每类 每种 所有 全部的 整体 总体 总共 一共 合计 总计 总数 总量 总的 总 分别 单独 逐个 拆开"
                            + " 拆分 细分 分组 分布 构成 明细 类 类别 类型 种类 维度 口径 指标",
                    "数 数量 人数 用户 用户数 用户量 人 个 户 万 亿 数据 数值 数字 情况 表现 规模 量 结果 报表 表格 表 图 图表 折线图"
                            + " 柱状图 饼图",
                    "走势 趋势 变化 变化情况 波动 增长 增加 上涨 上升 涨 下降 减少 下滑 下跌 跌 降 增 减 增幅 降幅 涨幅 跌幅 增长率 变化率 幅度 加起来"
                        + " 加在一起 相加 之和 差 差值 差异 差距 相差 高 低 大 小 多 少 最高 最低 最大 最小 最多 最少 较高 较低 排名 排行 排序 排"
                        + " 前几 第一 占比 占 比例 比重 份额 倍 几倍 环比 同比 平均 均值 日均 月均 归因 贡献 百分比 百分点",
                    "比 比较 对比 相比 较 与此 高于 低于 超过 不到 更 更高 更低 更多 更少");

    /** "All of it": no condition, unless the table has a wording of its own for it. */
    private static final Set<String> WHOLE = words("全场景 全渠道 全平台 全体 全量");

    private static final Set<String> CONNECTORS =
            words("和 与 跟 及 以及 还有 还是 或 或者 另外 同时 然后 vs pk 比 对比 相比");

    private static final String NUMBER = "(?:\\d+|[一二两三四五六七八九十几]+)";

    /** Stretches that say when; the query's own period filter carries them. */
    private static final Pattern TIME =
            Pattern.compile(
                    "\\d{4}[-/.年]\\d{1,2}[-/.月]\\d{1,2}[日号]?"
                            + "|\\d{4}[-/.]\\d{1,2}(?!\\d)"
                            + "|(?:\\d{4}年|今年|去年|前年|明年)?(?:底|初|末)?"
                            + NUMBER
                            + "月份?(?:底|初|末|上旬|中旬|下旬)?(?:"
                            + NUMBER
                            + "[日号]?(?!\\d))?"
                            + "|20\\d{6}|20\\d{4}(?!\\d)|20\\d{2}年?"
                            + "|"
                            + NUMBER
                            + "[日号]"
                            + "|(?:最近|近|过去|前|后|连续|这|上)"
                            + NUMBER
                            + "个?(?:天|日|周|月|季度|年|期)"
                            + "|第?"
                            + NUMBER
                            + "季度|q[1-4]|(?:上|下)半年"
                            + "|(?:上|本|这|当|下)个?(?:月|周|季度|年|日|天)(?:底|初|末)?"
                            + "|(?:今|昨|前|明|当)(?:天|日)|今年|去年|前年|同期"
                            + "|(?:月|年|季|周)(?:底|初|末|度)|每(?:天|日|月|周|年)|逐(?:日|月|天)"
                            + "|(?:前|top)\\d+(?:名|个|位|大)?"
                            + "|截至|截止|目前|当前|现在|最新|最近|近期|至今|为止|以来|期间|日期|时间|账期|月份|周");

    private static final Pattern DATE =
            Pattern.compile("^(?:\\d{4}年)?\\d{1,2}(?:月|[日号])|^20\\d{2}|^[一二三四五六七八九十]+月");

    private static final Pattern BRACKETS = Pattern.compile("\\(([^()]+)\\)");
    private static final Pattern PUNCTUATION =
            Pattern.compile("[\\s\\p{Punct}，。？！、；：“”‘’（）【】《》…—~～·]+");
    private static final int SHORTEST_PART = 2;
    private static final int SHORTEST_ABBREVIATION = 3;

    private final Map<String, List<NameCatalog.Pin>> confirmed = new LinkedHashMap<>();
    private final Map<String, String> names = new LinkedHashMap<>();
    private final Map<String, Set<String>> bracketed = new LinkedHashMap<>();
    private final Set<String> elsewhere = new LinkedHashSet<>();
    private int longest = 1;

    /**
     * @param names values of the table's columns
     * @param confirmed wordings people confirmed for this table; an empty list is a word that sets
     *     no condition
     */
    public QuestionWords(Set<String> names, Map<String, List<NameCatalog.Pin>> confirmed) {
        this(names, confirmed, Set.of());
    }

    /**
     * @param elsewhere vocabulary of the project's other tables, so a question about two tables
     *     leaves no unexplained word
     */
    public QuestionWords(
            Set<String> names,
            Map<String, List<NameCatalog.Pin>> confirmed,
            Collection<String> elsewhere) {
        confirmed.forEach(
                (word, pins) -> {
                    if (!normalize(word).isEmpty())
                        this.confirmed.put(normalize(word), List.copyOf(pins));
                });
        for (String name : names) {
            String key = normalize(name);
            if (key.isEmpty()) continue;
            this.names.putIfAbsent(key, name);
            Matcher m = BRACKETS.matcher(key);
            while (m.find())
                if (m.group(1).length() >= SHORTEST_PART)
                    bracketed.computeIfAbsent(m.group(1), k -> new LinkedHashSet<>()).add(name);
        }
        for (String w : elsewhere)
            if (normalize(w).length() >= SHORTEST_PART) this.elsewhere.add(normalize(w));
        for (Set<String> keys :
                List.of(
                        this.confirmed.keySet(),
                        this.names.keySet(),
                        bracketed.keySet(),
                        this.elsewhere))
            for (String k : keys) longest = Math.max(longest, k.length());
    }

    /** The conditions of a configured wording, or null; words without a condition are not one. */
    List<NameCatalog.Pin> configured(String word) {
        List<NameCatalog.Pin> pins = confirmed.get(normalize(word));
        return pins == null || pins.isEmpty() ? null : pins;
    }

    /** Every configured wording that sets a condition. */
    List<String> configuredWords() {
        return confirmed.entrySet().stream()
                .filter(e -> !e.getValue().isEmpty())
                .map(Map.Entry::getKey)
                .toList();
    }

    public Reading read(String question) {
        String text = normalize(question);
        List<Token> tokens = new ArrayList<>();
        StringBuilder rest = new StringBuilder();
        Map<Integer, Integer> halves = new LinkedHashMap<>();
        int part = 0;
        int i = 0;
        while (i < text.length()) {
            Word w = wordAt(text, i);
            // The 12 of "12月5日" is not short for a name starting with 12.
            if (w != null && Character.isDigit(text.charAt(i))) {
                Matcher when = TIME.matcher(text).region(i, text.length());
                if (when.lookingAt() && when.end() - i > w.text().length()) w = null;
            }
            Role role = null;
            int n = 0;
            Integer half = halves.get(i);
            int frame = half != null ? half : w == null ? frameAt(text, i, halves) : 0;
            if (frame > 0) {
                role = Role.SUBJECT;
                n = frame;
                w = null;
            } else if (w != null) {
                role = w.conditions().isEmpty() ? Role.SUBJECT : Role.CONDITION;
                n = w.text().length();
            } else {
                Matcher p = PUNCTUATION.matcher(text).region(i, text.length());
                Matcher t = TIME.matcher(text).region(i, text.length());
                int other = longestAt(elsewhere, text, i);
                int asking = longestAt(ASKING, text, i);
                int time = t.lookingAt() ? t.end() - i : 0;
                int connector = longestAt(CONNECTORS, text, i);
                int whole = longestAt(WHOLE, text, i);
                if (time > 0 && time >= other && time >= asking) {
                    role = Role.ASKING;
                    n = time;
                } else if (p.lookingAt()) {
                    role = Role.SPLIT;
                    n = p.end() - i;
                } else if (whole > 0 && (whole >= other || wordAt(text, i + whole) != null)) {
                    role = Role.ASKING;
                    n = whole;
                } else if (other > 0 && other >= asking) {
                    role = Role.ELSEWHERE;
                    n = other;
                } else if (connector > 0 && connector >= asking) {
                    role = Role.SPLIT;
                    n = connector;
                } else if (asking > 0) {
                    role = Role.ASKING;
                    n = asking;
                }
            }
            if (role == null) {
                rest.append(text.charAt(i++));
                continue;
            }
            flush(rest, tokens, part);
            tokens.add(new Token(text.substring(i, i + n), role, w, part));
            if (role == Role.SPLIT) part++;
            i += n;
        }
        flush(rest, tokens, part);
        tokens = qualifiers(tokens);
        return new Reading(
                tokens.stream().map(Token::word).filter(java.util.Objects::nonNull).toList(),
                tokens.stream().filter(t -> t.role() == Role.UNKNOWN).map(Token::text).toList(),
                List.copyOf(tokens));
    }

    /**
     * Single characters that only ask when they stand alone; next to each other they may spell a
     * qualifier (个人, 大户) and are then left unexplained.
     */
    private static final String LONE = "人个户万亿高低大小多少中上下内里前总各增减涨跌降差倍占表图量数";

    private static List<Token> qualifiers(List<Token> tokens) {
        List<Token> out = new ArrayList<>();
        for (int i = 0; i < tokens.size(); ) {
            int end = i;
            StringBuilder run = new StringBuilder();
            while (end < tokens.size()
                    && tokens.get(end).role() == Role.ASKING
                    && tokens.get(end).text().length() == 1
                    && LONE.contains(tokens.get(end).text())) run.append(tokens.get(end++).text());
            if (end - i >= 2) {
                out.add(new Token(run.toString(), Role.UNKNOWN, null, tokens.get(i).part()));
                i = end;
            } else out.add(tokens.get(i++));
        }
        return out;
    }

    /**
     * A subject word with conditions written inside it: 高质量直播播放用户 is 高质量播放用户 of 直播, so
     * neither half is left without a basis. Returns the length of the half starting here and
     * records where the other one is.
     */
    private int frameAt(String text, int from, Map<Integer, Integer> halves) {
        for (Map.Entry<String, List<NameCatalog.Pin>> e : confirmed.entrySet()) {
            String w = e.getKey();
            if (!e.getValue().isEmpty()) continue;
            for (int k = w.length() - SHORTEST_PART; k >= SHORTEST_PART; k--) {
                if (!text.startsWith(w.substring(0, k), from)) continue;
                int at = from + k;
                for (Word c = at < text.length() ? wordAt(text, at) : null;
                        c != null && !c.conditions().isEmpty();
                        c = at < text.length() ? wordAt(text, at) : null) at += c.text().length();
                if (at == from + k || !text.startsWith(w.substring(k), at)) continue;
                halves.put(at, w.length() - k);
                return k;
            }
        }
        return 0;
    }

    /**
     * The dates a question writes out, such as 12月5日 or 2026年; not 最近 or 昨天, which follow the
     * table's newest period.
     */
    static List<String> dates(String question) {
        String text = normalize(question);
        List<String> out = new ArrayList<>();
        Matcher m = TIME.matcher(text);
        while (m.find()) if (DATE.matcher(m.group()).find()) out.add(m.group());
        return out;
    }

    /** spec170: the words any question has besides its conditions: asking, analysis, linking. */
    static Set<String> fillers() {
        Set<String> out = new java.util.LinkedHashSet<>(ASKING);
        out.addAll(CONNECTORS);
        out.addAll(WHOLE);
        out.addAll(PARTICLES);
        return out;
    }

    /**
     * spec170: the stretches of a normalized text that say when, as {start, end, 1 if it names a
     * date else 0}; "最新" or "目前" name no date.
     */
    static List<int[]> times(String normalized) {
        List<int[]> out = new ArrayList<>();
        Matcher m = TIME.matcher(normalized);
        while (m.find())
            if (m.end() > m.start())
                out.add(new int[] {m.start(), m.end(), DATE.matcher(m.group()).find() ? 1 : 0});
        return out;
    }

    /** Whether a written date names a month as a whole rather than a day. */
    static boolean wholeMonth(String date) {
        return !date.matches(".*([日号]|月份?\\d+)$")
                && !date.matches("20\\d{6}")
                && !date.matches("\\d{4}[-/.年]\\d{1,2}[-/.月]\\d{1,2}");
    }

    /** Names and wordings sharing text with an unexplained word, closest first. */
    public List<String> near(String word, int limit) {
        String w = normalize(word);
        record Scored(String name, int score) {}
        List<Scored> scored = new ArrayList<>();
        Map<String, String> all = new LinkedHashMap<>(names);
        confirmed.forEach(
                (k, pins) -> {
                    if (!pins.isEmpty()) all.putIfAbsent(k, k);
                });
        all.forEach(
                (key, name) -> {
                    int common = common(key, w);
                    if (common >= Math.min(2, w.length())) scored.add(new Scored(name, common));
                });
        return scored.stream()
                .sorted(java.util.Comparator.comparingInt(Scored::score).reversed())
                .limit(limit)
                .map(Scored::name)
                .toList();
    }

    /** The longest wording or name starting here; only then the start of a single name. */
    private Word wordAt(String text, int from) {
        for (int n = Math.min(longest, text.length() - from); n > 0; n--) {
            String s = text.substring(from, from + n);
            if (confirmed.containsKey(s)) return new Word(s, Basis.CONFIRMED, confirmed.get(s));
            if (names.containsKey(s)) return word(s, Basis.NAME, names.get(s));
            Set<String> in = bracketed.get(s);
            if (in != null && in.size() == 1) return word(s, Basis.PART, in.iterator().next());
        }
        for (int n = Math.min(longest, text.length() - from); n >= SHORTEST_ABBREVIATION; n--) {
            String s = text.substring(from, from + n);
            if (names.keySet().stream().anyMatch(k -> k.startsWith(s))) break;
            if (namesSubject(s)) continue;
            List<String> of = names.keySet().stream().filter(k -> abbreviates(s, k)).toList();
            if (of.size() == 1) return word(s, Basis.SHORT, names.get(of.get(0)));
        }
        for (int n = Math.min(longest, text.length() - from); n >= SHORTEST_PART; n--) {
            String s = text.substring(from, from + n);
            if (s.chars().allMatch(Character::isDigit)) continue;
            if (longestAt(ASKING, s, 0) > 0 || longestAt(elsewhere, s, 0) > 0) continue;
            List<String> starts = names.keySet().stream().filter(k -> k.startsWith(s)).toList();
            if (starts.size() == 1) return word(s, Basis.PART, names.get(starts.get(0)));
            // Several names start this way: which one is meant is the user's to say.
            if (starts.size() > 1) return null;
        }
        return null;
    }

    /**
     * Whether the text holds one of the table's own subject words: 足球会员 is not short for
     * 足球通会员, since 会员 is what the whole table counts.
     */
    boolean namesSubject(String text) {
        return confirmed.entrySet().stream()
                .anyMatch(e -> e.getValue().isEmpty() && text.contains(e.getKey()));
    }

    /** Three characters or more, in the name's order, with the same beginning and end. */
    static boolean abbreviates(String s, String name) {
        if (s.length() < SHORTEST_ABBREVIATION
                || name.length() <= s.length()
                || s.charAt(0) != name.charAt(0)
                || s.charAt(s.length() - 1) != name.charAt(name.length() - 1)) return false;
        return inOrder(s, name);
    }

    /** Whether the name holds these characters in this order. */
    static boolean inOrder(String s, String name) {
        int at = 0;
        for (int i = 0; i < name.length() && at < s.length(); i++)
            if (name.charAt(i) == s.charAt(at)) at++;
        return at == s.length();
    }

    private static Word word(String text, Basis basis, String name) {
        return new Word(text, basis, List.of(new NameCatalog.Pin(null, name)));
    }

    private static int longestAt(Set<String> words, String text, int from) {
        int best = 0;
        for (String s : words) if (s.length() > best && text.startsWith(s, from)) best = s.length();
        return best;
    }

    private static void flush(StringBuilder rest, List<Token> out, int part) {
        if (!rest.isEmpty()) out.add(new Token(rest.toString(), Role.UNKNOWN, null, part));
        rest.setLength(0);
    }

    private static int common(String a, String b) {
        int best = 0;
        for (int i = 0; i < b.length(); i++)
            for (int j = i + best + 1; j <= b.length() && a.contains(b.substring(i, j)); j++)
                best = j - i;
        return best;
    }

    private static Set<String> words(String... groups) {
        Set<String> out = new LinkedHashSet<>();
        for (String g : groups) out.addAll(List.of(g.split(" ")));
        return Set.copyOf(out);
    }

    /** Full-width forms, case and spaces do not change a name. */
    static String normalize(String text) {
        if (text == null) return "";
        return Normalizer.normalize(text, Normalizer.Form.NFKC)
                .replaceAll("\\s+", "")
                .toLowerCase(Locale.ROOT);
    }
}
