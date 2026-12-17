package io.agentscope.dataagent.dataset;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * spec163 A4: the parts of a caliber list only a person sets on the caliber page — each caliber's
 * name, group, conditions, synonyms, meaning, unit and combine flag, plus the scope dimensions and
 * fixed scope. The modeling assistant drafts the table description and measures from documents
 * (and assessment settings on existing calibers) but never adds, changes or removes these parts.
 */
public final class CaliberPageParts {

    private CaliberPageParts() {}

    /** Shown to the model when a write touches page-owned parts. */
    public static final String REFUSAL =
            "未写入：口径（名称、别名、分组、含义、单位、条件、可相加）与统计范围（scenario.scope、scenario.fixed_scope）、按原词取数设置（lookup）只在口径页由人配置，助手不能新增、修改或删除。请让"
                + " calibers、scenario.scope、scenario.fixed_scope"
                + " 与原清单完全一致后重写（新清单不写这三项）；用户需要调整时，告诉用户到口径页的“口径”或“维度”中操作，并给出具体填法。";

    /** Null when the assistant's change leaves the page-owned parts as they were. */
    public static String agentViolation(CaliberList before, CaliberList after) {
        if (after == null) return null;
        return Objects.equals(shape(before), shape(after)) ? null : REFUSAL;
    }

    /** The page-owned parts of a list in a comparable form; empty for no list. */
    static Map<String, Object> shape(CaliberList list) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (list == null) {
            out.put("calibers", List.of());
            out.put("scope", List.of());
            out.put("fixed", Map.of());
            return out;
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        // The implicit whole-table row is not a person's caliber.
        if (!list.wholeTable()) for (CaliberList.Caliber c : list.calibers()) rows.add(row(c));
        out.put("calibers", rows);
        List<Map<String, Object>> scope = new ArrayList<>();
        for (CaliberList.Scope s : list.scenario().scope()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("column", s.column());
            m.put("name", s.name());
            m.put("label", s.label());
            m.put("total", s.total());
            m.put("default", s.defaultValue());
            m.put("values", s.values());
            m.put("description", s.description());
            m.put("synonyms", s.synonyms());
            scope.add(m);
        }
        out.put("scope", scope);
        out.put("fixed", new TreeMap<>(list.scenario().fixedScope()));
        if (list.lookup() != null) out.put("lookup", list.lookup());
        return out;
    }

    static Map<String, Object> row(CaliberList.Caliber c) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", c.name());
        m.put("group", c.group());
        m.put("where", new TreeMap<>(c.where()));
        m.put("synonyms", c.synonyms());
        m.put("note", c.note());
        m.put("unit", c.unit());
        m.put("combine", c.combine());
        return m;
    }
}
