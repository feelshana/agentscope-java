package io.agentscope.dataagent.dataset;

import io.agentscope.dataagent.dataset.MdlTypes.MdlIssue;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * spec163 A3: which columns of a caliber list the platform profiles, and how the profile checks
 * what documents and people wrote. Time, detail (programs, authors, accounts) and region columns
 * are not profiled: their values are many or change every day. A person's setting in the value
 * dictionary wins over the platform's judgement.
 */
public final class DimensionProbe {

    private DimensionProbe() {}

    private static final Pattern TIME_NAME =
            Pattern.compile(
                    "(^|_)(dt|date|day|dayid|month|monthid|period|period_id|stat_date|statis_date|"
                            + "time|ymd|ym|yyyymm|yyyymmdd|op_time)(_|$)");
    private static final Pattern REGION_NAME =
            Pattern.compile("(^|_)(province|prov|city|county|district|region|area)(_|$)");
    private static final Pattern DETAIL_NAME =
            Pattern.compile(
                    "(^|_)(program|programme|pid|pname|author|account|content|episode|drama|"
                            + "video|uid|userid|user_id|msisdn|phone)(_|$)|_id$");
    private static final List<String> TIME_LABELS = List.of("日期", "账期", "月份", "统计日", "时间");
    private static final List<String> REGION_LABELS = List.of("省份", "地市", "城市", "区县", "地区");
    private static final List<String> DETAIL_LABELS =
            List.of("剧集", "节目", "作者", "账号", "内容ID", "内容名称", "用户ID", "手机号");

    /**
     * Why a column is not profiled ("时间列", "地域维度", "明细维度", "已设置不探查"), or null when it is.
     */
    public static String skipReason(CaliberList list, String column, DimensionDictionary dict) {
        if (column == null) return "列名为空";
        DimensionDictionary.Column written = dict == null ? null : dict.column(column);
        if (written != null && written.probe() == DimensionDictionary.Probe.ON) return null;
        if (written != null && written.probe() == DimensionDictionary.Probe.OFF) return "已设置不探查";
        String name = column.toLowerCase(Locale.ROOT);
        String label = label(list, column);
        CaliberList.Time time = list == null ? null : list.scenario().time();
        if ((time != null && column.equalsIgnoreCase(time.column()))
                || TIME_NAME.matcher(name).find()
                || contains(label, TIME_LABELS)) return "时间列";
        if (REGION_NAME.matcher(name).find() || contains(label, REGION_LABELS)) return "地域维度";
        if (DETAIL_NAME.matcher(name).find() || contains(label, DETAIL_LABELS)) return "明细维度";
        return null;
    }

    /** Condition and scope columns of a list, in order of first use. */
    public static Set<String> columns(CaliberList list) {
        Set<String> columns = new LinkedHashSet<>(list.scenario().fixedScope().keySet());
        list.scenario().scope().forEach(d -> columns.add(d.column()));
        for (CaliberList.Caliber c : list.calibers()) columns.addAll(c.where().keySet());
        return columns;
    }

    /** Columns of a list the platform profiles. */
    public static Set<String> profiled(CaliberList list, DimensionDictionary dict) {
        return profiled(list, dict, Set.of());
    }

    /**
     * spec163 A4: every column of the model that can be a dimension — the list's columns, the ones
     * a person marked as conditions, and the model's other columns except measures and the time
     * column — in model order where known.
     */
    public static Set<String> candidates(
            CaliberList list, DimensionDictionary dict, Set<String> modelColumns) {
        Set<String> skip = new java.util.TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        list.scenario().measures().forEach(m -> skip.add(m.column()));
        if (list.scenario().time() != null) skip.add(list.scenario().time().column());
        Set<String> out = new LinkedHashSet<>();
        Set<String> seen = new java.util.TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        java.util.function.Consumer<String> add =
                c -> {
                    if (c != null && !skip.contains(c) && seen.add(c)) out.add(c);
                };
        columns(list).forEach(add);
        if (dict != null) dict.columns().keySet().forEach(add);
        if (modelColumns != null) modelColumns.forEach(add);
        return out;
    }

    /** Candidate columns the platform profiles: not skipped and not left out by a person. */
    public static Set<String> profiled(
            CaliberList list, DimensionDictionary dict, Set<String> modelColumns) {
        Set<String> used = new java.util.TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        used.addAll(columns(list));
        Set<String> out = new LinkedHashSet<>();
        for (String c : candidates(list, dict, modelColumns)) {
            DimensionDictionary.Column entry = dict == null ? null : dict.column(c);
            boolean off =
                    entry != null
                            && DimensionDictionary.ROLE_OFF.equals(entry.role())
                            && !used.contains(c);
            if (!off && skipReason(list, c, dict) == null) out.add(c);
        }
        return out;
    }

    /** One written value the recent data does not contain. */
    public record Missing(String column, String value, String where, List<String> near) {
        public String message() {
            return "列 "
                    + column
                    + " 的取值「"
                    + value
                    + "」（"
                    + where
                    + "）最近 7 天的数据中没有"
                    + (near.isEmpty() ? "" : "，可能对应：" + String.join("、", near));
        }
    }

    /**
     * Written values of profiled columns that the profile lacks: caliber conditions, the fixed
     * scope, scope totals, defaults and listed values, and visible dictionary values not marked
     * {@code keep}. {@code profile} maps lower-case column names to their recent values; a column
     * without values (unread, or over the limit) is not checked.
     */
    public static List<Missing> missing(
            CaliberList list, DimensionDictionary dict, Map<String, List<String>> profile) {
        List<Missing> out = new ArrayList<>();
        if (list == null || profile == null || profile.isEmpty()) return out;
        Map<String, Map<String, String>> written = new LinkedHashMap<>();
        list.scenario().fixedScope().forEach((k, v) -> add(written, k, v, "固定范围"));
        for (CaliberList.Scope d : list.scenario().scope()) {
            if (d.total() != null) add(written, d.column(), d.total(), "范围汇总值");
            if (d.defaultValue() != null) add(written, d.column(), d.defaultValue(), "范围默认值");
            // spec163 A4: a list's own scope value lists are no longer used; sampling decides.
        }
        for (CaliberList.Caliber c : list.calibers())
            c.where()
                    .forEach(
                            (col, values) -> {
                                for (String v : values)
                                    if (!v.equals(list.unrestricted()))
                                        add(written, col, v, "口径「" + c.name() + "」的条件");
                            });
        if (dict != null)
            dict.columns()
                    .forEach(
                            (col, c) ->
                                    c.values()
                                            .forEach(
                                                    (v, e) -> {
                                                        if (!e.hidden() && !e.keep())
                                                            add(written, col, v, "已登记别名的取值");
                                                    }));
        written.forEach(
                (col, values) -> {
                    if (skipReason(list, col, dict) != null) return;
                    List<String> known = profile.get(col.toLowerCase(Locale.ROOT));
                    if (known == null) return;
                    values.forEach(
                            (v, where) -> {
                                if (known.contains(v)) return;
                                DimensionDictionary.Value e =
                                        dict == null ? null : dict.value(col, v);
                                if (e != null && e.keep()) return;
                                out.add(new Missing(col, v, where, near(known, v)));
                            });
                });
        return out;
    }

    /** Recent values no document or person wrote: candidates to register or hide. */
    public static List<String> unwritten(
            CaliberList list, DimensionDictionary dict, String column, List<String> known) {
        if (known == null) return List.of();
        Set<String> written = new LinkedHashSet<>();
        for (CaliberList.Scope d : list.scenario().scope())
            if (d.column().equalsIgnoreCase(column)) {
                if (d.total() != null) written.add(d.total());
                if (d.defaultValue() != null) written.add(d.defaultValue());
                written.addAll(d.values());
            }
        for (CaliberList.Caliber c : list.calibers())
            c.where()
                    .forEach(
                            (col, values) -> {
                                if (col.equalsIgnoreCase(column)) written.addAll(values);
                            });
        String fixed = list.scenario().fixedScope().get(column);
        if (fixed != null) written.add(fixed);
        if (dict != null) written.addAll(dict.values(column));
        List<String> out = new ArrayList<>();
        for (String v : known) if (v != null && !written.contains(v)) out.add(v);
        return out;
    }

    private static void add(
            Map<String, Map<String, String>> written, String col, String value, String where) {
        if (col == null || value == null) return;
        written.computeIfAbsent(col, k -> new LinkedHashMap<>()).putIfAbsent(value, where);
    }

    private static String label(CaliberList list, String column) {
        if (list == null) return null;
        for (CaliberList.Scope d : list.scenario().scope())
            if (d.column().equalsIgnoreCase(column)) return d.label();
        return null;
    }

    private static boolean contains(String label, List<String> words) {
        if (label == null) return false;
        for (String w : words) if (label.contains(w)) return true;
        return false;
    }

    /** Up to three known values sharing the most characters with {@code value}. */
    static List<String> near(List<String> known, String value) {
        record Score(String v, int s) {}
        List<Score> scored = new ArrayList<>();
        for (String k : known) {
            if (k == null) continue;
            int s = 0;
            for (int i = 0; i < value.length(); i++) if (k.indexOf(value.charAt(i)) >= 0) s++;
            if (s * 2 >= Math.max(1, value.length())) scored.add(new Score(k, s));
        }
        scored.sort((a, b) -> Integer.compare(b.s(), a.s()));
        return scored.stream().limit(3).map(Score::v).toList();
    }

    /**
     * Publish checks of the staged project: a dictionary must parse, sit next to a list, name the
     * list's columns, keep its aliases apart from caliber names, and every written value of a
     * profiled column must occur in the recent profile recorded in {@code draft} (or be marked
     * {@code keep}). A dictionary without a list is left out of the release.
     */
    static List<MdlIssue> stageIssues(Path draft, Path staging) {
        return stageIssues(draft, staging, null);
    }

    /**
     * Like {@link #stageIssues(Path, Path)}; a list shipping exactly as already published (list
     * and dimension settings unchanged) reports values missing from recent data as warnings, so
     * data drift on tables nobody touched never blocks publishing other changes.
     */
    static List<MdlIssue> stageIssues(Path draft, Path staging, Path published) {
        List<MdlIssue> issues = new ArrayList<>();
        Map<String, String> lists = CaliberCompiler.lists(staging);
        Path dir = staging.resolve(DimensionDictionary.DIRECTORY);
        if (Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
            try (var files = Files.list(dir)) {
                for (Path f : files.toList()) {
                    String name = f.getFileName().toString();
                    String listPath = CaliberList.DIRECTORY + "/" + name;
                    if (!name.matches("[a-z0-9_-]{1,64}\\.yml") || !lists.containsKey(listPath)) {
                        Files.deleteIfExists(f);
                        issues.add(
                                new MdlIssue(
                                        "warning",
                                        "维度设置 "
                                                + DimensionDictionary.DIRECTORY
                                                + "/"
                                                + name
                                                + " 没有对应的口径清单，本次不发布",
                                        "dimensions"));
                    }
                }
            } catch (IOException e) {
                throw new DatasetException("检查维度设置失败：" + e.getMessage(), e);
            }
        }
        for (Map.Entry<String, String> e : lists.entrySet()) {
            CaliberList.Parsed parsed = CaliberList.parse(e.getKey(), e.getValue());
            if (!parsed.ok()) continue;
            CaliberList list = parsed.list();
            String dictPath = DimensionDictionary.pathFor(e.getKey());
            DimensionDictionary dict = DimensionDictionary.EMPTY;
            Path dictFile = dictPath == null ? null : staging.resolve(dictPath);
            if (dictFile != null && Files.isRegularFile(dictFile, LinkOption.NOFOLLOW_LINKS)) {
                DimensionDictionary.Parsed p;
                try {
                    p =
                            DimensionDictionary.parse(
                                    Files.readString(dictFile, StandardCharsets.UTF_8));
                } catch (IOException ex) {
                    throw new DatasetException("读取维度设置失败：" + ex.getMessage(), ex);
                }
                List<String> errors = new ArrayList<>(p.errors());
                if (p.dictionary() != null) {
                    dict = p.dictionary();
                    errors.addAll(crossCheck(list, dict));
                    CaliberCompiler.ModelColumns model =
                            CaliberCompiler.modelColumns(staging, list.model());
                    if (model != null)
                        for (String col : dict.columns().keySet())
                            if (model.types().keySet().stream().noneMatch(col::equalsIgnoreCase))
                                errors.add("列 " + col + " 不是模型 " + list.model() + " 的列");
                }
                for (String err : errors)
                    issues.add(new MdlIssue("error", "维度设置 " + dictPath + "：" + err, "dimensions"));
                if (!errors.isEmpty()) continue;
            }
            boolean unchanged = unchangedSincePublished(staging, published, e.getKey(), dictPath);
            for (Missing m : missing(list, dict, CaliberService.profile(draft, list.model())))
                issues.add(
                        new MdlIssue(
                                unchanged ? "warning" : "error",
                                "口径清单 "
                                        + e.getKey()
                                        + "："
                                        + m.message()
                                        + (unchanged ? "。这张表与已发布版本相同，本次照常发布" : "")
                                        + "。请到这张表的“口径”里改为表中的取值；确认该取值近期确实没有数据但要保留时，到“维度”里展开该列，勾选这个取值的“保留”",
                                "dimensions"));
        }
        return issues;
    }

    static boolean unchangedSincePublished(
            Path staging, Path published, String listPath, String dictPath) {
        if (published == null) return false;
        return sameFile(staging, published, listPath)
                && (dictPath == null || sameFile(staging, published, dictPath));
    }

    private static boolean sameFile(Path a, Path b, String relative) {
        Path x = a.resolve(relative);
        Path y = b.resolve(relative);
        boolean hx = Files.isRegularFile(x, LinkOption.NOFOLLOW_LINKS);
        boolean hy = Files.isRegularFile(y, LinkOption.NOFOLLOW_LINKS);
        if (hx != hy) return false;
        if (!hx) return true;
        try {
            return Files.readString(x, StandardCharsets.UTF_8)
                    .equals(Files.readString(y, StandardCharsets.UTF_8));
        } catch (IOException e) {
            return false;
        }
    }

    /** What a dictionary must agree on with its list. */
    static List<String> crossCheck(CaliberList list, DimensionDictionary dict) {
        List<String> errors = new ArrayList<>();
        Set<String> listColumns = new LinkedHashSet<>();
        for (String c : columns(list)) listColumns.add(c.toLowerCase(Locale.ROOT));
        Set<String> scopeColumns = new LinkedHashSet<>();
        list.scenario().scope().forEach(d -> scopeColumns.add(d.column().toLowerCase(Locale.ROOT)));
        Set<String> caliberWords = new LinkedHashSet<>();
        for (CaliberList.Caliber c : list.calibers()) {
            caliberWords.add(DimensionDictionary.normalize(c.name()));
            c.synonyms().forEach(w -> caliberWords.add(DimensionDictionary.normalize(w)));
        }
        dict.columns()
                .forEach(
                        (col, c) -> {
                            boolean scope = scopeColumns.contains(col.toLowerCase(Locale.ROOT));
                            if (scope && DimensionDictionary.ROLE_CONDITION.equals(c.role()))
                                errors.add("列 " + col + " 已是统计范围，不能同时作为口径条件");
                            if (DimensionDictionary.ROLE_OFF.equals(c.role())
                                    && listColumns.contains(col.toLowerCase(Locale.ROOT)))
                                errors.add("列 " + col + " 已被口径或统计范围使用，不能设为不使用");
                            if (c.parent() != null) {
                                if (!scopeColumns.contains(col.toLowerCase(Locale.ROOT))
                                        || !scopeColumns.contains(
                                                c.parent().toLowerCase(Locale.ROOT)))
                                    errors.add("列 " + col + " 的上级列 " + c.parent() + " 必须和它都是范围列");
                                DimensionDictionary.Column up = dict.column(c.parent());
                                c.values()
                                        .forEach(
                                                (v, e) -> {
                                                    if (e.parent() != null
                                                            && up != null
                                                            && !up.values().isEmpty()
                                                            && !up.values().containsKey(e.parent())
                                                            && !isScopeValue(
                                                                    list, c.parent(), e.parent()))
                                                        errors.add(
                                                                "列 "
                                                                        + col
                                                                        + " 的取值「"
                                                                        + v
                                                                        + "」的上级「"
                                                                        + e.parent()
                                                                        + "」不是列 "
                                                                        + c.parent()
                                                                        + " 的取值");
                                                });
                            } else
                                c.values()
                                        .forEach(
                                                (v, e) -> {
                                                    if (e.parent() != null)
                                                        errors.add(
                                                                "列 "
                                                                        + col
                                                                        + " 的取值「"
                                                                        + v
                                                                        + "」写了上级取值，但该列没有写上级列"
                                                                        + " parent");
                                                });
                            c.values()
                                    .forEach(
                                            (v, e) -> {
                                                for (String a : e.aliases())
                                                    if (caliberWords.contains(
                                                            DimensionDictionary.normalize(a)))
                                                        errors.add("别名「" + a + "」和口径名或口径说法相同");
                                            });
                            for (String w : c.words())
                                if (caliberWords.contains(DimensionDictionary.normalize(w)))
                                    errors.add("说法「" + w + "」和口径名或口径说法相同");
                        });
        return errors;
    }

    private static boolean isScopeValue(CaliberList list, String column, String value) {
        for (CaliberList.Scope d : list.scenario().scope())
            if (d.column().equalsIgnoreCase(column)) return d.values().contains(value);
        return false;
    }
}
