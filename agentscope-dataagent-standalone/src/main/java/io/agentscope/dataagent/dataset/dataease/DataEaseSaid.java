package io.agentscope.dataagent.dataset.dataease;

import java.math.BigDecimal;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Whether somebody named a number. A target line on a published page is taken seriously, so the
 * assistant may draw one only at a number the user wrote: "1500", "1,500", "50 万", "一千五".
 */
final class DataEaseSaid {
    private static final Pattern DIGITS =
            Pattern.compile(
                    "(?<![\\d.])(-?\\d{1,3}(?:[,，]\\d{3})+(?:\\.\\d+)?|-?\\d+(?:\\.\\d+)?)\\s*(百万|千万|百亿|千亿|[百千万亿kKwWmM%％])?");

    /** "一条线", "第一张" and "百分比" hold no number anybody set a target at. */
    private static final Pattern WORDS =
            Pattern.compile("(?<!第)(?![百千万亿点半])[零〇一二两三四五六七八九十百千万亿点半]++(?![条张个根份])");

    private static final String NUMERALS = "零一二三四五六七八九";

    private DataEaseSaid() {}

    static boolean says(String text, BigDecimal number) {
        if (text == null || number == null) return false;
        Matcher m = DIGITS.matcher(text);
        while (m.find()) {
            BigDecimal n = new BigDecimal(m.group(1).replaceAll("[,，]", ""));
            if (same(n, number)) return true;
            if (m.group(2) == null) continue;
            BigDecimal unit = unit(m.group(2));
            if (same(n.multiply(unit), number)) return true;
        }
        m = WORDS.matcher(text);
        while (m.find()) {
            BigDecimal n = spoken(m.group());
            if (n != null && same(n, number)) return true;
        }
        return false;
    }

    private static boolean same(BigDecimal a, BigDecimal b) {
        return a.compareTo(b) == 0;
    }

    private static BigDecimal unit(String unit) {
        return switch (unit) {
            case "百" -> BigDecimal.valueOf(100);
            case "千", "k", "K" -> BigDecimal.valueOf(1_000);
            case "万", "w", "W" -> BigDecimal.valueOf(10_000);
            case "百万", "m", "M" -> BigDecimal.valueOf(1_000_000);
            case "千万" -> BigDecimal.valueOf(10_000_000);
            case "亿" -> BigDecimal.valueOf(100_000_000);
            case "百亿" -> BigDecimal.valueOf(10_000_000_000L);
            case "千亿" -> BigDecimal.valueOf(100_000_000_000L);
            default -> new BigDecimal("0.01");
        };
    }

    /** "一千五" is 1500 and "一万二" is 12000: a last digit counts in tens of the unit before. */
    static BigDecimal spoken(String words) {
        int point = words.indexOf('点');
        if (point >= 0) {
            // "一点五亿": the part before the unit is a decimal.
            String unit = words.replaceAll("^.*?([百千万亿]*)$", "$1");
            String digits = words.substring(point + 1, words.length() - unit.length());
            BigDecimal whole = point == 0 ? null : spoken(words.substring(0, point));
            if (whole == null || digits.isEmpty()) return null;
            StringBuilder out = new StringBuilder(whole.toPlainString()).append('.');
            for (char c : digits.toCharArray()) {
                int d = digit(c);
                if (d < 0) return null;
                out.append(d);
            }
            BigDecimal n = new BigDecimal(out.toString());
            for (char c : unit.toCharArray()) n = n.multiply(unit(String.valueOf(c)));
            return n;
        }
        long total = 0;
        long section = 0;
        long digit = -1;
        long last = 1;
        boolean zero = false;
        for (char c : words.toCharArray()) {
            int d = digit(c);
            if (d >= 0) {
                if (digit >= 0 && digit != 0) return null;
                digit = d;
                zero |= d == 0;
                continue;
            }
            if (c == '半') {
                section += last / 2;
                digit = -1;
                continue;
            }
            long unit = c == '十' ? 10 : unit(String.valueOf(c)).longValue();
            if (unit >= 10_000) {
                section = (section + Math.max(digit, 0)) * unit;
                if (section == 0) return null;
                total += section;
                section = 0;
            } else section += (digit < 0 ? 1 : digit) * unit;
            last = unit;
            digit = -1;
            zero = false;
        }
        if (digit > 0) section += last > 10 && !zero ? digit * (last / 10) : digit;
        return BigDecimal.valueOf(total + section);
    }

    private static int digit(char c) {
        if (c == '两') return 2;
        if (c == '〇') return 0;
        return NUMERALS.indexOf(c);
    }
}
