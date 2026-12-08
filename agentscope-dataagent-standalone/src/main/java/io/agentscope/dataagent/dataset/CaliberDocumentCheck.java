package io.agentscope.dataagent.dataset;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * spec149 P7-3: a caliber list drafted from documents copies them. Words a person reads as facts
 * (metric names, units, wordings, business and audience) must appear in the declaring documents,
 * and every column the documents name for selecting rows must be used by the list. 2026-11-25: a
 * draft named an undefined metric "总订单数" with unit "笔" and dropped channel and payment columns
 * the document listed, so one result met several rows. Lists the user changed in chat are not
 * checked here; their words are the user's own.
 */
public final class CaliberDocumentCheck {
    /** A backticked name, also as the start of a condition such as `channel_type='全部'`. */
    private static final Pattern BACKTICKED = Pattern.compile("`([A-Za-z_][A-Za-z0-9_]*)");

    private CaliberDocumentCheck() {}

    /** Problems in Chinese for the drafting assistant; empty when the list copies the documents. */
    public static List<String> problems(
            CaliberList list, String documents, Set<String> modelColumns) {
        List<String> out = new ArrayList<>();
        if (list == null || documents == null || documents.isBlank()) return out;
        String text = documents;
        CaliberList.Scenario s = list.scenario();
        List<String> invented = new ArrayList<>();
        for (CaliberList.Measure m : s.measures()) {
            String where = "度量 " + m.column();
            if (m.label() != null
                    && !m.label().equalsIgnoreCase(m.column())
                    && !text.contains(m.label()))
                invented.add(where + " 的 label「" + m.label() + "」");
            if (m.unit() != null && !text.contains(m.unit()))
                invented.add(where + " 的 unit「" + m.unit() + "」");
            for (String w : m.synonyms())
                if (!text.contains(w)) invented.add(where + " 的说法「" + w + "」");
        }
        key(s.business(), "business", text, invented);
        key(s.audience(), "audience", text, invented);
        for (CaliberList.Caliber c : list.calibers()) {
            // 2026-12-08: a caliber copied from the document keeps the document's name, so a
            // stale caliber from an earlier version of the document is caught here.
            if (fromDocument(c) && !named(c.name(), text))
                invented.add("口径名「" + c.name() + "」（重新读取文档原文后照抄）");
            if (c.unit() != null && !text.contains(c.unit()))
                invented.add("口径「" + c.name() + "」的 unit「" + c.unit() + "」");
            for (String w : c.synonyms())
                if (!text.contains(w)) invented.add("口径「" + c.name() + "」的说法「" + w + "」");
            assessment(c, text, invented);
        }
        // 2026-12-06: offline assessment items are copied from the document's table as well.
        for (CaliberList.Offline o : list.offline()) {
            String at = "线下考核项「" + o.name() + "」";
            word(at + "的口径名", o.name(), text, invented);
            word(at + "的考核主体", o.owner(), text, invented);
            word(at + "的考核项", o.item(), text, invented);
            word(at + "的对应主指标", o.main(), text, invented);
            word(at + "的目标", o.target(), text, invented);
        }
        // spec156: a drafted route copies the document's wording; chat routes are not checked here.
        for (CaliberList.Route r : s.routes())
            for (String w : r.ask()) if (!text.contains(w)) invented.add("问题路由的问法「" + w + "」");
        if (!invented.isEmpty())
            out.add(
                    "以下内容在业务文档中找不到，口径清单只照抄文档："
                            + String.join("、", invented)
                            + "。文档没有定义的度量 label 写列名、description 写\"含义文档未定义，待业务确认\"，不写 unit"
                            + " 和说法；业务、统计对象和说法只写文档原文；分段条件、value 和 assess 逐格照抄文档考核表，"
                            + "文档没写的不写，写进 pending。");

        List<String> unlisted = offlineRows(text, list.model());
        Set<String> listed = new LinkedHashSet<>();
        list.offline().forEach(o -> listed.add(o.name()));
        unlisted.removeIf(listed::contains);
        if (!unlisted.isEmpty())
            out.add(
                    "文档“不由平台统计的考核项”表中登记表为 "
                            + list.model()
                            + " 的行没有写进 offline："
                            + String.join("、", unlisted)
                            + "。每行写一项 {name, owner, item, role, main, target}，逐格照抄（target"
                            + " 照抄目标原文）。");

        Set<String> used = new LinkedHashSet<>();
        s.measures().forEach(m -> used.add(m.column().toLowerCase(Locale.ROOT)));
        if (s.time() != null) used.add(s.time().column().toLowerCase(Locale.ROOT));
        s.scope().forEach(d -> used.add(d.column().toLowerCase(Locale.ROOT)));
        s.fixedScope().keySet().forEach(k -> used.add(k.toLowerCase(Locale.ROOT)));
        list.calibers()
                .forEach(
                        c ->
                                c.conditionColumns()
                                        .forEach(k -> used.add(k.toLowerCase(Locale.ROOT))));
        Set<String> missing = new LinkedHashSet<>();
        Matcher named = BACKTICKED.matcher(text);
        while (named.find()) {
            String column = named.group(1);
            String key = column.toLowerCase(Locale.ROOT);
            if (modelColumns.contains(key) && !used.contains(key)) missing.add(column);
        }
        if (!missing.isEmpty())
            out.add(
                    "文档写到的列 "
                            + String.join("、", missing)
                            + " 没有出现在口径条件、scope 或 fixed_scope 中：汇总值与明细值并存的列（如渠道、支付方式）写进 scope"
                            + " 并照抄文档的汇总值和默认值；所有口径都只取一个值的列写进 fixed_scope。漏写会让一个结果对应多行。");
        return out;
    }

    /**
     * spec159 P3: assessment cells are copied from the document's assessment table, so the owner,
     * item, main caliber, display unit, target, window, period segments and scale must all appear
     * there. Enum words (role, method, stored form, direction) map from fixed document words and
     * are not checked as text.
     */
    private static void assessment(CaliberList.Caliber c, String text, List<String> out) {
        String at = "口径「" + c.name() + "」";
        for (CaliberList.PeriodWhere p : c.whereByPeriod()) {
            word(at + "的分段账期", p.from(), text, out);
            word(at + "的分段账期", p.to(), text, out);
            p.where().values().forEach(vs -> vs.forEach(v -> word(at + "的分段取值", v, text, out)));
        }
        CaliberList.Value v = c.value();
        if (v != null) {
            word(at + "的展示单位", v.unit(), text, out);
            word(at + "的换算系数", v.scaleText(), text, out);
        }
        CaliberList.Assess a = c.assess();
        if (a == null) return;
        word(at + "的考核主体", a.owner(), text, out);
        word(at + "的考核项", a.item(), text, out);
        word(at + "的对应主指标", a.main(), text, out);
        word(at + "的考核区间", a.from(), text, out);
        word(at + "的考核区间", a.to(), text, out);
        if (a.target() != null) {
            String target = a.target().stripTrailingZeros().toPlainString();
            if (!text.contains(target) && !text.contains(a.target().toPlainString()))
                out.add(at + "的目标「" + target + "」");
        }
    }

    /**
     * 2026-12-06: names of the rows registered for a model in a document table that has a
     * 口径名 column and a 登记表 column (the offline assessment items). A drafting turn compared
     * only the assessment tables and left them out.
     */
    static List<String> offlineRows(String text, String model) {
        List<String> out = new ArrayList<>();
        int nameAt = -1;
        int tableAt = -1;
        for (String raw : text.split("\\R")) {
            String line = raw.strip();
            if (!line.startsWith("|")) {
                nameAt = -1;
                tableAt = -1;
                continue;
            }
            List<String> cells = new ArrayList<>();
            for (String c : line.substring(1).split("\\|", -1))
                cells.add(c.strip().replace("`", ""));
            if (!cells.isEmpty() && cells.get(cells.size() - 1).isEmpty())
                cells.remove(cells.size() - 1);
            if (cells.contains("口径名") && cells.contains("登记表")) {
                nameAt = cells.indexOf("口径名");
                tableAt = cells.indexOf("登记表");
                continue;
            }
            if (nameAt < 0 || cells.size() <= Math.max(nameAt, tableAt)) continue;
            if (cells.get(nameAt).matches("[-: ]*")) continue;
            if (cells.get(tableAt).equalsIgnoreCase(model)) out.add(cells.get(nameAt));
        }
        return out;
    }

    /** Whether the caliber says it was copied from a business document (not from chat). */
    private static boolean fromDocument(CaliberList.Caliber c) {
        return c.source() != null
                && c.source().get("document") != null
                && !CaliberList.WHOLE_TABLE.equals(c.name());
    }

    /**
     * Whether a table cell of the document is exactly the caliber's name: names are copied from
     * the document's caliber tables, and a mere substring (a heading or a sentence that mentions
     * the name) would let a caliber the document no longer lists pass. A split caliber
     * "原口径名-取值" (several values without a merge rule) is named by its original name.
     */
    static boolean named(String name, String text) {
        Set<String> cells = new java.util.HashSet<>();
        for (String line : text.split("\n")) {
            String row = line.strip();
            if (!row.startsWith("|")) continue;
            for (String cell : row.replaceAll("^\\||\\|$", "").split("\\|"))
                cells.add(cell.strip().replaceAll("^[`*]+|[`*]+$", ""));
        }
        if (cells.contains(name)) return true;
        int dash = name.lastIndexOf('-');
        return dash > 0 && cells.contains(name.substring(0, dash));
    }

    private static void word(String where, String value, String text, List<String> out) {
        if (value != null && !value.isBlank() && !text.contains(value))
            out.add(where + "「" + value + "」");
    }

    private static void key(CaliberList.Key key, String field, String text, List<String> out) {
        if (key == null) return;
        for (String word : key.all()) if (!text.contains(word)) out.add(field + " 的「" + word + "」");
    }
}
