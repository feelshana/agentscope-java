package io.agentscope.dataagent.dataset.dataease;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Groups that follow one another, like "0-1s", "1-2s", ">5s" or the days of a week. Ranked by size
 * they read like a shuffled scale. The order is told from the values alone, so nothing is counted
 * for it.
 */
final class DataEaseSteps {
    private DataEaseSteps() {}

    /** One group on its scale; {@code whole} for a single value, which is no scale by itself. */
    private record Step(String value, double from, double to, boolean whole) {}

    private static final Set<String> OTHERS =
            Set.of(
                    "未知", "其他", "其它", "无", "空", "不详", "未填", "未填写", "null", "none", "unknown",
                    "other", "others", "n/a", "-");

    private static final Map<String, Double> UNITS =
            Map.ofEntries(
                    Map.entry("ms", 0.001),
                    Map.entry("毫秒", 0.001),
                    Map.entry("s", 1d),
                    Map.entry("秒", 1d),
                    Map.entry("秒钟", 1d),
                    Map.entry("m", 60d),
                    Map.entry("min", 60d),
                    Map.entry("分", 60d),
                    Map.entry("分钟", 60d),
                    Map.entry("h", 3600d),
                    Map.entry("时", 3600d),
                    Map.entry("小时", 3600d),
                    Map.entry("d", 86400d),
                    Map.entry("天", 86400d),
                    Map.entry("日", 86400d),
                    Map.entry("周", 604800d),
                    Map.entry("月", 2592000d),
                    Map.entry("个月", 2592000d),
                    Map.entry("年", 31536000d),
                    Map.entry("kb", 1024d),
                    Map.entry("mb", 1048576d),
                    Map.entry("gb", 1073741824d),
                    Map.entry("tb", 1099511627776d));

    /** Tried in this order: "千万" is no thousand. */
    private static final List<Map.Entry<String, Double>> SCALES =
            List.of(
                    Map.entry("千万", 1e7),
                    Map.entry("百万", 1e6),
                    Map.entry("亿", 1e8),
                    Map.entry("万", 1e4),
                    Map.entry("千", 1e3),
                    Map.entry("k", 1e3),
                    Map.entry("w", 1e4));

    private static final String A = "(\\d+(?:\\.\\d+)?)([a-z%\\p{IsHan}]*?)";
    private static final Pattern INTERVAL =
            Pattern.compile("[\\[(](-?∞|-?inf|[^,]*),(\\+?∞|\\+?inf|[^,]*)[\\])]");
    private static final Pattern BETWEEN = Pattern.compile(A + "(?:[-~—–−〜]{1,2}|至|到)" + A);
    private static final Pattern BELOW =
            Pattern.compile("(?:<=?|≤|小于等于|小于|低于|少于|不足|不到|不超过|不大于)" + A);
    private static final Pattern UP_TO = Pattern.compile(A + "(?:及|或)?(?:以下|以内|之内|内)");
    private static final Pattern ABOVE =
            Pattern.compile("(?:>=?|≥|大于等于|大于|高于|多于|超过|不少于|不低于|不小于)" + A);
    private static final Pattern FROM = Pattern.compile(A + "(?:(?:及|或)?(?:以上|之上)|\\+)");
    private static final Pattern ONE = Pattern.compile(A);
    private static final Pattern WEEKDAY = Pattern.compile("(?:周|星期|礼拜)([一二三四五六日天])");

    /**
     * The values one after the other, those without a place on the scale last.
     *
     * @return null when they have no order of their own
     */
    static List<String> ordered(Collection<String> values) {
        List<Step> steps = new ArrayList<>();
        List<String> others = new ArrayList<>();
        for (String v : new LinkedHashSet<>(values)) {
            if (v == null || v.isBlank()) continue;
            String plain = plain(v);
            if (OTHERS.contains(plain)) {
                others.add(v);
                continue;
            }
            Step s = step(v, plain);
            if (s == null) return null;
            steps.add(s);
        }
        // "1", "2", "3" may be codes; two stretches of a scale are none.
        if (steps.stream().filter(s -> !s.whole()).count() < 2) return null;
        steps.sort(
                Comparator.comparingDouble(Step::from)
                        .thenComparingDouble(Step::to)
                        .thenComparing(Step::value));
        List<String> out = new ArrayList<>(steps.stream().map(Step::value).toList());
        out.addAll(others);
        return List.copyOf(out);
    }

    private static String plain(String value) {
        return Normalizer.normalize(value, Normalizer.Form.NFKC)
                .toLowerCase(Locale.ROOT)
                .replaceAll("\\s+", "");
    }

    private static Step step(String value, String plain) {
        Matcher day = WEEKDAY.matcher(plain);
        if (day.matches()) {
            int at = "一二三四五六日天".indexOf(day.group(1));
            return new Step(value, Math.min(at, 6), Math.min(at, 6), false);
        }
        Matcher m = INTERVAL.matcher(plain);
        if (m.matches()) return interval(value, m.group(1), m.group(2));
        String text = plain.replaceAll("(?<=\\d),(?=\\d{3}(?!\\d))", "");
        text = text.replaceAll("^[\\[(【](.*)[\\])】]$", "$1");
        m = BETWEEN.matcher(text);
        if (m.matches()) return between(value, m);
        for (Pattern p : List.of(BELOW, UP_TO)) {
            m = p.matcher(text);
            if (m.matches()) return new Step(value, Double.NEGATIVE_INFINITY, number(m, 1), false);
        }
        for (Pattern p : List.of(ABOVE, FROM)) {
            m = p.matcher(text);
            if (m.matches()) return new Step(value, number(m, 1), Double.POSITIVE_INFINITY, false);
        }
        m = ONE.matcher(text);
        return m.matches() ? new Step(value, number(m, 1), number(m, 1), true) : null;
    }

    /** "[0,10)" and "(10,+∞)". */
    private static Step interval(String value, String from, String to) {
        Double low = from.isEmpty() || from.startsWith("-") ? -Double.MAX_VALUE : bound(from);
        Double high =
                to.isEmpty() || to.endsWith("∞") || to.endsWith("inf")
                        ? Double.MAX_VALUE
                        : bound(to);
        return low == null || high == null || low >= high
                ? null
                : new Step(value, low, high, false);
    }

    private static Double bound(String text) {
        Matcher m = ONE.matcher(text);
        return m.matches() ? number(m, 1) : null;
    }

    /** "1-5万" starts at ten thousand, "5000-1万" at five thousand. */
    private static Step between(String value, Matcher m) {
        double to = number(m, 3);
        double from = number(m, 1);
        if (m.group(2).isEmpty()) {
            double same = Double.parseDouble(m.group(1)) * factor(m.group(4));
            if (same < to) from = same;
        }
        // "2024-01" is a month, no stretch.
        return from < to ? new Step(value, from, to, false) : null;
    }

    private static double number(Matcher m, int at) {
        return Double.parseDouble(m.group(at)) * factor(m.group(at + 1));
    }

    private static double factor(String unit) {
        Double known = UNITS.get(unit);
        if (known != null) return known;
        for (var scale : SCALES) if (unit.startsWith(scale.getKey())) return scale.getValue();
        return 1;
    }
}
