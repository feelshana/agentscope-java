package io.agentscope.dataagent.dataset.dataease;

import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Filter;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardSpec.Measure;
import io.agentscope.dataagent.dataset.dataease.DataEaseOutline.Item;
import java.util.Comparator;
import java.util.List;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Chart titles the platform writes itself: for charts nobody named, and where a setting changes
 * what a number means. A total that turns into "new in this period" must not keep its old name.
 */
final class DataEaseWords {
    private static final Pattern TOTAL = Pattern.compile("[（(](累计|截至[^）)]*|新增)[）)]");

    /** The number in "10 个", "前 10" and "Top 10". */
    private static final Pattern COUNT =
            Pattern.compile("(?i)(?<=(?:前|top) ?)\\d+|(?<![\\d.])\\d+(?= ?个)");

    private static final Pattern TOP =
            Pattern.compile("(?i)\\s*[（(]?(前|top)\\s*\\d+\\s*(名|位|个|条)?[）)]?");
    private static final Pattern RECORDS = Pattern.compile("(日志|记录|流水|明细|详情)?(表|数据集|数据)?$");
    private static final Pattern LIST = Pattern.compile("(清单|列表|名单|信息|台账|维度|维)?(表|数据集|数据)?$");

    private static final Pattern PERIOD =
            Pattern.compile(
                    "[（(]?(最?近|过去)\\s*(\\d+|[一二两三四五六七八九十]+|半)\\s*个?\\s*(天|日|周|星期|月|季度|年)(内|以来)?的?[）)]?");

    /** What stands between the kinds a title lists. */
    private static final String AND = "\\s*(?:以及|[、，,/&＋+与和及])\\s*";

    private DataEaseWords() {}

    /** What one row of the dataset is counted as: "操作次数" for a log, "用户数" for a list. */
    static String rows(String dataset) {
        String name = dataset == null ? "" : dataset.trim();
        boolean events = DataEaseFieldRules.events(name);
        String subject =
                (events ? RECORDS : LIST)
                        .matcher(name)
                        .replaceFirst("")
                        .replaceAll("[_\\-\\s]+$", "");
        if (subject.isEmpty() || subject.length() > 12) return events ? "次数" : "总数";
        // "销售_门店_相关" is a name for a table, not for the things in it.
        if (subject.contains("_")) return events ? "次数" : "数量";
        return subject + (events ? "次数" : "数");
    }

    static String measure(Measure m, String dataset) {
        if (m.label() != null && !m.label().isBlank()) return m.label().trim();
        if (m.compare() != null)
            return measure(new Measure(m.field(), m.agg(), null), dataset)
                    + DataEaseCompare.word(m.compare());
        if (DataEaseProfiles.ROWS.equals(m.field())) return rows(dataset);
        String agg = m.agg() == null ? "" : m.agg();
        String name = DataEaseFieldRules.plain(m.field());
        return switch (agg) {
            case "count_distinct" -> count(DataEaseFieldRules.subject(m.field()));
            case "count" -> name + "记录数";
            case "avg" -> name.startsWith("平均") ? name : "平均" + name;
            case "max" -> "最大" + name;
            case "min" -> "最小" + name;
            default -> name;
        };
    }

    private static String count(String subject) {
        return subject.endsWith("数") ? subject : subject + "数";
    }

    /** A plain title from the chart's own settings. */
    static String title(Item i, String dataset, boolean dateFirst) {
        String what =
                i.measures().isEmpty() ? rows(dataset) : measure(i.measures().get(0), dataset);
        if (DataEaseDualAxis.is(i.type()) && i.measures().size() == 2)
            what += "与" + measure(i.measures().get(1), dataset);
        if (i.key()) return what;
        String by = i.dimensions().isEmpty() ? "" : i.dimensions().get(0);
        if ("table-info".equals(i.type())) return dataset.endsWith("明细") ? dataset : dataset + "明细";
        if (dateFirst)
            return every(i.granularity())
                    + what
                    + (i.series() == null
                            ? ""
                            : "（按" + DataEaseFieldRules.subject(i.series()) + "）");
        String subject = DataEaseFieldRules.subject(by);
        // "jg_name" reads as a name only with room around it.
        boolean code = subject.matches("[\\x20-\\x7e]+");
        String gap = code ? " " : "";
        // Counted rows need no name; a share of anything else has to say of what.
        boolean rows =
                i.measures().isEmpty() || DataEaseProfiles.ROWS.equals(i.measures().get(0).field());
        if (i.type().startsWith("pie"))
            return rows
                    ? subject + gap + "占比"
                    : (code ? "各 " + subject + " 的" : "各" + subject) + what + "占比";
        if ("table-normal".equals(i.type())) return subject + gap + "汇总";
        return (code ? "各 " + subject + " 的" : "各" + subject)
                + what
                + (i.series() == null ? "" : "（按" + DataEaseFieldRules.subject(i.series()) + "）")
                + (i.limit() == null ? "" : "前 " + i.limit());
    }

    // ---- a chart's own conditions ----

    /** What the conditions leave, short enough for a title: "外协", "近 7 天"; empty for none. */
    static String only(List<Filter> filters) {
        List<String> all =
                filters.stream().map(DataEaseWords::only).filter(s -> !s.isEmpty()).toList();
        String text = String.join("，", all);
        return text.length() > 24 ? "已筛选" : text;
    }

    /** Too many values to list in a title: it says how many instead. */
    private static boolean many(Filter f) {
        List<String> values = f.values() == null ? List.of() : f.values();
        return values.size() > 1 && (values.size() > 3 || String.join("、", values).length() > 14);
    }

    /** What a ring was called, for the ranking that is drawn instead. */
    static String ranking(String title) {
        return title.replaceAll("占比|构成|分布", "排行");
    }

    /** "人数最多的 10 个部门" and "部门前 10" already say that there are 10. */
    private static boolean counts(String title, int n) {
        return COUNT.matcher(title).results().anyMatch(m -> m.group().equals("" + n));
    }

    /** The title with another number where it counted the values of its condition; null if it did not. */
    static String recounted(String title, List<Filter> was, List<Filter> now) {
        if (was.size() != 1 || now.size() != 1 || !many(was.get(0)) || !many(now.get(0)))
            return null;
        int n = was.get(0).values().size();
        if (!counts(title, n)) return null;
        return COUNT.matcher(title)
                .replaceAll(
                        m ->
                                m.group().equals("" + n)
                                        ? "" + now.get(0).values().size()
                                        : m.group());
    }

    private static String only(Filter f) {
        String name = DataEaseFieldRules.subject(f.field());
        List<String> values = f.values() == null ? List.of() : f.values();
        String listed = String.join("、", values);
        if (many(f))
            // "10 个 bm_name" helps nobody who reads the page.
            listed =
                    name.matches("[\\x20-\\x7e]+")
                            ? "其中 " + values.size() + " 个"
                            : values.size() + " 个" + name;
        return switch (f.op()) {
            case DataEaseChartFilter.IN -> number(values) ? plainName(f) + "为 " + listed : listed;
            case DataEaseChartFilter.NOT_IN -> "不含" + listed;
            case DataEaseChartFilter.CONTAINS -> "含“" + listed + "”";
            case DataEaseChartFilter.NOT_CONTAINS -> "不含“" + listed + "”";
            case DataEaseChartFilter.RECENT -> "近 " + listed + " 天";
            case "gt" -> plainName(f) + "大于 " + listed;
            case "lt" -> plainName(f) + "小于 " + listed;
            case "ge" -> plainName(f) + "不小于 " + listed;
            case "le" -> plainName(f) + "不大于 " + listed;
            default -> "";
        };
    }

    /** "用户类型是外协、发布时间近 7 天", for telling people what a change did. */
    static String conditions(List<Filter> filters) {
        return String.join(
                "，",
                filters.stream()
                        .map(
                                f ->
                                        DataEaseChartFilter.NOT_EMPTY.equals(f.op())
                                                ? "「" + f.field() + "」不为空"
                                                : "「" + f.field() + "」" + relation(f))
                        .toList());
    }

    private static String relation(Filter f) {
        List<String> values = f.values();
        String listed =
                values.size() > 5
                        ? String.join("、", values.subList(0, 5)) + " 等 " + values.size() + " 个"
                        : String.join("、", values);
        return switch (f.op()) {
            case DataEaseChartFilter.IN -> "为" + listed;
            case DataEaseChartFilter.NOT_IN -> "不为" + listed;
            case DataEaseChartFilter.CONTAINS -> "含“" + listed + "”";
            case DataEaseChartFilter.NOT_CONTAINS -> "不含“" + listed + "”";
            case DataEaseChartFilter.RECENT -> "近 " + listed + " 天";
            case "gt" -> "大于 " + listed;
            case "ge" -> "不小于 " + listed;
            case "lt" -> "小于 " + listed;
            default -> "不大于 " + listed;
        };
    }

    private static boolean number(List<String> values) {
        return values.stream().allMatch(v -> v.matches("-?[\\d.]+"));
    }

    private static String plainName(Filter f) {
        return DataEaseFieldRules.plain(f.field());
    }

    /** Whether a title already says what the conditions leave. */
    static boolean says(String title, List<Filter> filters) {
        String t = title.replace(" ", "");
        for (Filter f : filters) {
            String text = only(f).replace(" ", "");
            if (text.isEmpty() || t.contains(text)) continue;
            if (DataEaseChartFilter.IN.equals(f.op())
                    && many(f)
                    && counts(title, f.values().size())) continue;
            if (!DataEaseChartFilter.IN.equals(f.op())
                    || !f.values().stream().allMatch(v -> t.contains(v.replace(" ", ""))))
                return false;
        }
        return true;
    }

    /**
     * A title without the kinds its conditions leave out: "正式与外协人数" of 外协 alone is "外协人数". It
     * names what is left already, so nothing would be added to it, and it would go on promising both.
     * Only a list that names a kind that stays is shortened.
     *
     * @param known the values of a field, null when they could not be read
     */
    static String narrowed(
            String title, List<Filter> filters, Function<String, List<String>> known) {
        String out = title;
        for (Filter f : filters) {
            boolean in = DataEaseChartFilter.IN.equals(f.op());
            if (!in && !DataEaseChartFilter.NOT_IN.equals(f.op())) continue;
            // Looking values up may take a while; most titles list nothing.
            if (!Pattern.compile(AND).matcher(out).find()
                    || f.values().stream().noneMatch(out::contains)) continue;
            List<String> all = known.apply(f.field());
            if (all == null) continue;
            String any =
                    Stream.concat(all.stream(), f.values().stream())
                            .filter(v -> v != null && !v.isBlank())
                            .distinct()
                            .sorted(Comparator.comparing(String::length).reversed())
                            .map(Pattern::quote)
                            .collect(Collectors.joining("|", "(?:", ")"));
            Pattern one = Pattern.compile(any);
            out =
                    Pattern.compile(any + "(?:" + AND + any + ")+")
                            .matcher(out)
                            .replaceAll(
                                    m -> {
                                        List<String> named =
                                                one.matcher(m.group())
                                                        .results()
                                                        .map(r -> r.group())
                                                        .toList();
                                        List<String> stay =
                                                named.stream()
                                                        .filter(v -> f.values().contains(v) == in)
                                                        .toList();
                                        return java.util.regex.Matcher.quoteReplacement(
                                                stay.isEmpty() || stay.size() == named.size()
                                                        ? m.group()
                                                        : String.join("、", stay));
                                    });
        }
        return out;
    }

    /** A number that covers only some rows says which. */
    static String filtered(String title, List<Filter> filters) {
        String text = only(filters);
        if (text.isEmpty() || says(title, filters)) return title;
        return title.endsWith("）")
                ? title.substring(0, title.length() - 1) + "，" + text + "）"
                : title + "（" + text + "）";
    }

    /** The title without what {@link #filtered} added. */
    static String unfiltered(String title, List<Filter> filters) {
        String text = only(filters);
        if (text.isEmpty()) return title;
        String alone = "（" + text + "）";
        if (title.endsWith(alone)) return title.substring(0, title.length() - alone.length());
        String more = "，" + text + "）";
        return title.endsWith(more)
                ? title.substring(0, title.length() - more.length()) + "）"
                : title;
    }

    // ---- what a change did, the same words before and after the dashboard exists ----

    static String turnedInto(String type) {
        return "换成"
                + switch (type) {
                    case "indicator" -> "指标卡";
                    case DataEaseIndicatorTrend.TYPE -> "指标趋势图";
                    case "line" -> "基础折线图";
                    case "area" -> "面积图";
                    case "bar" -> "基础柱状图";
                    case "bar-horizontal" -> "基础条形图";
                    case "pie" -> "饼图";
                    case "pie-donut" -> "环形图";
                    case "table-info" -> "明细表";
                    case "table-normal" -> "汇总表";
                    case "bar-stack" -> "堆叠柱状图";
                    case "bar-group" -> "分组柱状图";
                    case "bar-stack-horizontal" -> "堆叠条形图";
                    case "area-stack" -> "堆叠面积图";
                    case DataEaseDualAxis.TYPE -> "柱线组合图";
                    default -> type;
                };
    }

    static String groupedBy(String type, java.util.List<String> dimensions) {
        if (dimensions.isEmpty()) return "不再分组";
        String names = String.join("、", dimensions);
        return "table-info".equals(type) ? "显示的列改为「" + names + "」" : "按「" + names + "」分组";
    }

    static String measuring(java.util.List<String> measures) {
        return measures.isEmpty() ? "不显示指标" : "指标改为「" + String.join("、", measures) + "」";
    }

    static String showing(Integer limit) {
        return limit == null || limit == 0 ? "显示全部" : "只显示前 " + limit;
    }

    /** How a chart's groups or a table's rows are put in order. */
    static String sorted(Item i, DataEaseOutliner.Data d) {
        var sort = i.sort();
        if (sort == null) return "按默认顺序排列";
        boolean up = "asc".equals(sort.order());
        if (sort.inSequence() && !DataEaseOutliner.open(i)) return "按指定的顺序排列「" + sort.field() + "」";
        if (sort.inSequence() || up && d.profile().textDates().contains(sort.field()))
            return "按「" + sort.field() + "」的先后排列";
        if (d.date(sort.field())) return up ? "最早的在前" : "最新的在前";
        String by =
                i.measures().stream()
                        .filter(m -> sort.field().equals(m.field()))
                        .findFirst()
                        .map(m -> measure(m, d.name()))
                        .orElse(sort.field());
        return "按「" + by + "」从" + (up ? "小到大" : "大到小") + "排列";
    }

    static String every(String granularity) {
        return switch (granularity == null ? "" : granularity) {
            case "week" -> "每周";
            case "month" -> "每月";
            case "quarter" -> "每季度";
            case "year" -> "每年";
            default -> "每日";
        };
    }

    /** "每日访问次数" of a chart that now groups by month reads "每月访问次数". */
    static String regrouped(String title, String granularity) {
        String unit = every(granularity).substring(1);
        return title.replaceAll("每(季度|[日天周月季年])", "每" + unit)
                .replaceAll("按(季度|[日天周月季年])", "按" + unit);
    }

    /** The title of a ranking the platform cut off by itself: it has to say so. */
    static String ranked(String title, int limit) {
        if (TOP.matcher(title).find()) return limited(title, limit);
        return counts(title, limit) ? title : title + "前 " + limit;
    }

    /** Keeps the number in "前 10" or "Top 10" true; null when everything is shown. */
    static String limited(String title, Integer limit) {
        if (!TOP.matcher(title).find()) return title;
        if (limit == null) {
            String all = TOP.matcher(title).replaceAll("").trim();
            return all.isEmpty() ? title : all;
        }
        return title.replaceAll("(?i)(前|top)(\\s*)\\d+", "$1$2" + limit);
    }

    /**
     * "近 30 天访问量" is wrong as soon as someone picks other dates. Fields whose own name holds
     * a period, like "近30天未登录数", keep it.
     */
    static String withoutPeriod(String title, java.util.List<String> fields) {
        if (fields.stream().anyMatch(f -> PERIOD.matcher(f).find())) return title;
        String rest =
                PERIOD.matcher(title).replaceAll("").replaceAll("^[\\s·、，,]+|[\\s·、，,]+$", "");
        return rest.length() < 2 ? title : rest;
    }

    static String withoutTotal(String title) {
        return TOTAL.matcher(title).replaceAll("").trim();
    }

    /** Whether a title already says which rows it covers. */
    static boolean saysRange(String title) {
        return title.matches(".*(累计|截至|全部|历史|至今).*");
    }

    /** "用户总数（累计）" counted within a period is "新增用户数". */
    static String added(String title, boolean kpi) {
        if (title.contains("新增")) return withoutTotal(title);
        String base = withoutTotal(title).replace("累计", "");
        if (!kpi) return base + "（新增）";
        base = base.replaceAll("总(数|量)$", "$1").replaceAll("^总", "");
        return "新增" + base;
    }

    static final String ALL_OF_THEM = "一共有多少";

    private static final String NEW_ONES = "新增了多少";

    /** The platform's own question to a number, which is about new rows or about all of them. */
    static String howMany(String question, boolean fresh) {
        return ALL_OF_THEM.equals(question) || NEW_ONES.equals(question)
                ? fresh ? NEW_ONES : ALL_OF_THEM
                : question;
    }

    /** 1857 as "1,857", at most two decimals. */
    static String number(Number n) {
        java.text.DecimalFormat f =
                new java.text.DecimalFormat(
                        "#,##0.##",
                        java.text.DecimalFormatSymbols.getInstance(java.util.Locale.ROOT));
        f.setRoundingMode(java.math.RoundingMode.HALF_UP);
        return f.format(n);
    }
}
