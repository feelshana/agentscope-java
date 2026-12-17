package io.agentscope.dataagent.dataset;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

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
        // spec163 A4: a caliber's name, unit, wordings and conditions are set on the caliber page;
        // only the assessment cells the assistant copies onto an existing caliber are checked.
        for (CaliberList.Caliber c : list.calibers()) assessment(c, text, invented);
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

        Map<String, String> registered = offlineTables(text);
        List<String> elsewhere = new ArrayList<>();
        for (CaliberList.Offline o : list.offline()) {
            String table = registered.get(o.name());
            if (table != null && !table.equalsIgnoreCase(list.model()))
                elsewhere.add(o.name() + "（登记表 " + table + "）");
        }
        if (!elsewhere.isEmpty())
            out.add(
                    "offline 只写文档“不由平台统计的考核项”表中登记表为 "
                            + list.model()
                            + " 的行，以下各项登记在其他表，从本清单的 offline 删除："
                            + String.join("、", elsewhere)
                            + "。");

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

        // spec163 A4: which columns are scope dimensions or caliber conditions is set on the
        // caliber page's dimensions tab, so document columns are no longer required in the list.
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
        offlineTables(text)
                .forEach(
                        (name, table) -> {
                            if (table.equalsIgnoreCase(model)) out.add(name);
                        });
        return out;
    }

    /** Offline assessment item name to the 登记表 the document registers it in, in order. */
    static Map<String, String> offlineTables(String text) {
        Map<String, String> out = new LinkedHashMap<>();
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
            if (!cells.get(tableAt).isBlank())
                out.putIfAbsent(cells.get(nameAt), cells.get(tableAt));
        }
        return out;
    }

    /** Whether the caliber says it was copied from a business document (not from chat). */
    private static void word(String where, String value, String text, List<String> out) {
        if (value != null && !value.isBlank() && !text.contains(value))
            out.add(where + "「" + value + "」");
    }

    private static void key(CaliberList.Key key, String field, String text, List<String> out) {
        if (key == null) return;
        for (String word : key.all()) if (!text.contains(word)) out.add(field + " 的「" + word + "」");
    }
}
