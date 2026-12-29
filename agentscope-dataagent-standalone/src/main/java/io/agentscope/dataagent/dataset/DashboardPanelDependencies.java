package io.agentscope.dataagent.dataset;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Pattern;

/** Bounded, non-recursive context for legacy dashboards with SQL and helpers outside the panel. */
final class DashboardPanelDependencies {
    private static final int MAX_CHARS = 12_000;
    private static final int MAX_DEFINITIONS = 12;
    private static final String IDENT = "[a-zA-Z_$][\\w$]*";
    private static final Pattern WORD = Pattern.compile(IDENT);
    private static final Pattern BINDING =
            Pattern.compile(
                    "(?<![\\w$.])(?:var|let|const|(?:async\\s+)?function)\\s+(" + IDENT + ")");
    private static final Pattern PARAMETERS =
            Pattern.compile(
                    "(?:\\bfunction\\s*+(?:"
                            + IDENT
                            + ")?\\s*|^[ \\t]*)\\([^()]*\\)"
                            + "|(?:\\([^()]*\\)|(?<![\\w$])"
                            + IDENT
                            + ")\\s*=>",
                    Pattern.MULTILINE);
    private static final Pattern BODY =
            Pattern.compile(
                    "(?:=\\s*(?:async\\s+)?(?:function\\s*\\([^()]*\\)"
                            + "|(?:\\([^()]*\\)|"
                            + IDENT
                            + ")\\s*=>)|\\([^()]*\\))\\s*\\{");
    private static final Pattern VALUE =
            Pattern.compile(
                    "=\\s*(?:[#\\w$.-]++(?:\\s*\\+\\s*[#\\w$.-]++)*+"
                            + "|\\[[#\\s,]+\\]\\s*\\.join\\(\\s*#+\\s*\\))\\s*(?:;|$)");
    private static final Pattern PANEL_CODE =
            Pattern.compile(
                    "\\bdataagent\\s*\\.\\s*(?:panel|registerPanels)\\b"
                        + "|[,{]\\s*['\"]?(?:load|render)['\"]?\\s*[:(]|(?i:</?(?:script|html|style)\\b)");

    private DashboardPanelDependencies() {}

    /** Source positions refer to the script after masking strings, regexes and comments. */
    static void append(
            StringBuilder out,
            String html,
            int base,
            CharSequence code,
            int target,
            CharSequence uses) {
        var names = references(uses);
        if (names.isEmpty()) return;
        var definitions = new HashMap<String, String>();
        var path = new ArrayDeque<Integer>();
        var binding = BINDING.matcher(code);
        int pos = 0;
        // Only the script and the lexical blocks containing this panel can provide helpers.
        advance(code, path, 0, target);
        var ancestors = new HashSet<>(path);
        excludeParameters(code, names, ancestors);
        path.clear();
        while (binding.find()) {
            String name = binding.group(1);
            if (!names.contains(name)) continue;
            advance(code, path, pos, binding.start());
            pos = binding.start();
            if (!path.isEmpty() && !ancestors.contains(path.peek())) continue;
            int end = definitionEnd(code, binding.end());
            String value = "";
            if (end > pos
                    && !(pos < target && target < end)
                    && !PANEL_CODE.matcher(html).region(base + pos, base + end).find()) {
                value = html.substring(base + pos, base + end);
            }
            // Duplicate names are ambiguous even if one declaration has an unsupported shape.
            definitions.merge(name, value, (a, b) -> "");
        }
        int count = 0;
        int remaining = MAX_CHARS;
        for (String name : names) {
            String definition = definitions.get(name);
            if (definition == null || definition.isEmpty() || definition.length() > remaining)
                continue;
            if (count == 0) out.append("\n【只读依赖】面板外的定义仅供参考，不能替换。局部取数和筛选可在本面板 load 和 render 内实现。\n");
            out.append(definition).append('\n');
            remaining -= definition.length();
            if (++count == MAX_DEFINITIONS) break;
        }
    }

    private static Set<String> references(CharSequence uses) {
        var names = new LinkedHashSet<String>();
        var words = WORD.matcher(uses);
        while (words.find()) {
            int i = words.start() - 1, j = words.end();
            while (i >= 0 && Character.isWhitespace(uses.charAt(i))) i--;
            while (j < uses.length() && Character.isWhitespace(uses.charAt(j))) j++;
            if ((i < 0 || uses.charAt(i) != '.') && (j == uses.length() || uses.charAt(j) != ':'))
                names.add(words.group());
        }
        var locals = BINDING.matcher(uses);
        while (locals.find()) names.remove(locals.group(1));
        excludeParameters(uses, names, null);
        return names;
    }

    private static void excludeParameters(
            CharSequence code, Set<String> names, Set<Integer> ancestors) {
        var args = PARAMETERS.matcher(code);
        while (args.find()) {
            if (ancestors != null) {
                int brace = args.end();
                while (brace < code.length() && Character.isWhitespace(code.charAt(brace))) brace++;
                if (!ancestors.contains(brace)) continue;
            }
            var params = WORD.matcher(args.group());
            while (params.find()) names.remove(params.group());
        }
    }

    private static void advance(CharSequence code, ArrayDeque<Integer> path, int start, int end) {
        for (int i = start; i < end; i++) {
            if (code.charAt(i) == '{') path.push(i);
            else if (code.charAt(i) == '}' && !path.isEmpty()) path.pop();
        }
    }

    /** Take only a complete scalar, joined string array or brace-delimited function. */
    private static int definitionEnd(CharSequence code, int afterName) {
        int end = Math.min(code.length(), afterName + MAX_CHARS);
        int start = afterName;
        while (start < end && Character.isWhitespace(code.charAt(start))) start++;
        var body = BODY.matcher(code).region(start, end);
        if (!body.lookingAt()) {
            var value = VALUE.matcher(code).region(start, end);
            return value.lookingAt() && (value.end() < end || end == code.length())
                    ? value.end()
                    : -1;
        }
        int depth = 1;
        for (int i = body.end(); i < end; i++) {
            if (code.charAt(i) == '{') depth++;
            if (code.charAt(i) == '}' && --depth == 0) return i + 1;
        }
        return -1;
    }
}
