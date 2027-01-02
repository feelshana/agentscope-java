package io.agentscope.dataagent.dataset.dataease;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * How the last read of each chart ended, in words for the assistant. It cannot see the page, and
 * without this it guesses why a chart stays empty.
 */
final class DataEaseOutcomes {
    private static final Duration KEEP = Duration.ofMinutes(10);
    private static final int MOST = 3000;

    private record Last(String text, Instant at) {}

    private final Clock clock;
    private final Map<String, Last> all = new ConcurrentHashMap<>();

    DataEaseOutcomes(Clock clock) {
        this.clock = clock;
    }

    /** A read of this question began. */
    void started(String question) {
        if (all.size() > MOST) all.values().removeIf(l -> old(l));
        all.put(question, new Last(null, clock.instant()));
    }

    /** @param read the chart as it came back, null when it could not even be asked for */
    void ended(String question, Map<String, Object> read) {
        if (read == null) all.remove(question);
        else all.put(question, new Last(say(read), clock.instant()));
    }

    /** What is known about this question's last answer; null when nobody asked it lately. */
    String of(String question) {
        Last l = all.get(question);
        if (l == null || old(l)) return null;
        if (l.text() != null) return l.text();
        return "还在取数，已经等了 " + Duration.between(l.at(), clock.instant()).toSeconds() + " 秒";
    }

    private boolean old(Last l) {
        return !l.at().plus(KEEP).isAfter(clock.instant());
    }

    static String say(Map<String, Object> read) {
        if (read.get("error") != null) {
            String error = String.valueOf(read.get("error"));
            return DataEaseClient.timedOut(error)
                    ? "取数超时：数据集查询太慢，到时间还没返回。和日期、字段、图的设置都无关"
                    : "取数失败：" + error;
        }
        List<?> rows = read.get("rows") instanceof List<?> l ? l : List.of();
        List<String> blank = blank(read);
        List<String> zero = zero(read);
        if (empty(read)) return "没有数据";
        String out = "有数据，" + rows.size() + " 行";
        if (!zero.isEmpty()) out += "，但「" + String.join("、", zero) + "」全是 0";
        if (!blank.isEmpty()) out += "，但「" + String.join("、", blank) + "」全是空的";
        List<String> none = DataEaseIndicatorTrend.without(read);
        if (!none.isEmpty())
            out += "，但「" + DataEaseIndicatorTrend.names(none) + "」是空的：还没有更早的数据可以对比";
        return out;
    }

    /** Whether a read went well and brought nothing to draw. */
    static boolean empty(Map<String, Object> read) {
        if (read.get("error") != null) return false;
        int measures = measures(read).size();
        return !(read.get("rows") instanceof List<?> rows)
                || rows.isEmpty()
                || measures > 0 && blank(read).size() == measures;
    }

    /** Places of the measures among the columns. */
    private static List<Integer> measures(Map<String, Object> read) {
        List<Integer> out = new ArrayList<>();
        if (read.get("columns") instanceof List<?> columns)
            for (int c = 0; c < columns.size(); c++)
                if (columns.get(c) instanceof Map<?, ?> m && "measure".equals(m.get("role")))
                    out.add(c);
        return out;
    }

    /** Names of the measures that came back without a single number. */
    private static List<String> blank(Map<String, Object> read) {
        return named(read, false);
    }

    /** Names of the measures that are nothing but zero. */
    static List<String> zero(Map<String, Object> read) {
        return named(read, true);
    }

    private static List<String> named(Map<String, Object> read, boolean zero) {
        List<String> out = new ArrayList<>();
        List<Boolean> flat = flat(read);
        List<Integer> at = measures(read);
        for (int m = 0; m < at.size(); m++)
            if (flat.get(m) != null && flat.get(m) == zero)
                out.add(
                        String.valueOf(
                                ((Map<?, ?>) ((List<?>) read.get("columns")).get(at.get(m)))
                                        .get("label")));
        return out;
    }

    /**
     * Per measure whether it shows nothing: true when all its numbers are zero, false when there is
     * no number at all, null when there is something to see.
     */
    static List<Boolean> flat(Map<String, Object> read) {
        List<Boolean> out = new ArrayList<>();
        List<?> rows = read.get("rows") instanceof List<?> l ? l : List.of();
        for (int c : measures(read)) {
            boolean seen = false;
            boolean something = rows.isEmpty();
            for (Object r : rows) {
                Object v = r instanceof List<?> row && row.size() > c ? row.get(c) : null;
                if (v == null) continue;
                seen = true;
                if (!(v instanceof Number n) || n.doubleValue() != 0) something = true;
            }
            out.add(something ? null : Boolean.valueOf(seen));
        }
        return out;
    }
}
