package io.agentscope.dataagent.dataset;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/** Locates literal helper options without evaluating dashboard JavaScript. Unknown shapes fail closed. */
public final class DashboardPanelScope {
    private static final String UNSAFE = "无法安全定位唯一的目标面板，或修改涉及共享代码。请取消面板选择后说明需要调整的范围。";
    private static final Pattern SCRIPT = Pattern.compile("(?is)<!--.*?-->|<script\\b[^>]*>");
    private static final Pattern END = Pattern.compile("(?i)</script\\s*>");
    private static final Pattern CALL =
            Pattern.compile("dataagent\\s*\\.\\s*(panel|registerPanels)\\s*\\(");
    private static final Pattern KEY =
            Pattern.compile("\\s*(?:async\\s+)?(['\"]?)([a-zA-Z_$][\\w$]*)\\1\\s*(?=[:(]|$)");
    private static final Pattern ID = Pattern.compile(":\\s*(['\"`])([a-zA-Z0-9_-]{1,80})\\1\\s*");
    private static final Pattern OUTSIDE =
            Pattern.compile(
                    "\\b(?:dataagent\\s*\\.\\s*(?:panel|registerPanels)|document\\s*\\.\\s*(?!createElement\\b|createTextNode\\b)\\w+|window\\s*\\.\\s*\\w+|globalThis\\b)|(?i:</?(?:script|html|style)\\b)");
    private static final Set<String> EDITABLE = Set.of("title", "load", "render", "kind");
    private final String html;
    private final String id;
    private final List<Span> blocks = new ArrayList<>();
    private final List<Span> fields = new ArrayList<>();
    private boolean found;
    private boolean registered;

    private record Span(int start, int end) {}

    private static DatasetException unsafe() {
        return new DatasetException(UNSAFE, 409);
    }

    private DashboardPanelScope(String html, String id) {
        if (id == null || !id.matches("[a-zA-Z0-9_-]{1,80}") || html == null) throw unsafe();
        this.html = html;
        this.id = id;
        var script = SCRIPT.matcher(html);
        var end = END.matcher(html);
        int pos = 0;
        while (script.find(pos)) {
            pos = script.end();
            if (script.group().startsWith("<!--")) continue;
            if (!end.find(pos)) throw unsafe();
            locate(pos, end.start());
            pos = end.end();
        }
        if (!found || fields.isEmpty()) throw unsafe();
    }

    /** The same check applies to every edit and to the complete turn before accepting its draft. */
    public static void validate(String before, String after, String panelId) {
        var base = new DashboardPanelScope(before, panelId);
        if (!before.equals(after)) base.check(after);
    }

    private void check(String after) {
        var next = new DashboardPanelScope(after, id);
        if (fields.size() != next.fields.size() || blocks.size() != next.blocks.size())
            throw unsafe();
        int a = 0, b = 0;
        for (int i = 0; i < fields.size(); i++) {
            Span old = fields.get(i);
            Span change = next.fields.get(i);
            if (!html.substring(a, old.start).equals(after.substring(b, change.start)))
                throw unsafe();
            String left = html.substring(old.start, old.end);
            String right = after.substring(change.start, change.end);
            if (!left.equals(right)
                    && (OUTSIDE.matcher(left).find() || OUTSIDE.matcher(right).find()))
                throw unsafe();
            a = old.end;
            b = change.end;
        }
        if (!html.substring(a).equals(after.substring(b))) throw unsafe();
    }

    public static String replace(String html, String id, String old, String replacement) {
        var scope = new DashboardPanelScope(html, id);
        if (old == null || old.isBlank() || replacement == null) throw unsafe();
        int at = -1;
        for (Span block : scope.blocks) {
            int index = html.indexOf(old, block.start);
            if (index < 0 || index + old.length() > block.end) continue;
            int again = html.indexOf(old, index + 1);
            if (at >= 0 || (again >= 0 && again + old.length() <= block.end))
                throw new DatasetException("目标面板内有多个匹配，请补充上下文后只替换一处", 409);
            at = index;
        }
        if (at < 0) throw new DatasetException("目标面板未匹配到原文，请重读目标片段，不可修改其他面板或共享代码", 409);
        String candidate = html.substring(0, at) + replacement + html.substring(at + old.length());
        scope.check(candidate);
        return candidate;
    }

    /** Offset and limit refer to the virtual file made up of target snippets only. */
    public static String read(String html, String id, int offset, int limit) {
        var scope = new DashboardPanelScope(html, id);
        var fragments = new ArrayList<String>();
        for (Span block : scope.blocks) fragments.add(html.substring(block.start, block.end));
        String[] lines = String.join("\n\n", fragments).split("\n", -1);
        int start = Math.max(0, offset);
        if (start >= lines.length) throw new DatasetException("读取位置超过目标面板片段范围");
        StringBuilder text = new StringBuilder("仅展示目标面板 " + id + " 的独立片段，以下片段在原文件中不一定相邻。\n");
        for (int i = start; i < lines.length; i++) {
            if ((limit > 0 && i - start >= limit) || lines[i].length() + text.length() > 24000) {
                if (i == start) throw new DatasetException("面板单行源码过长，请先取消面板选择并拆分代码");
                text.append("后续片段请用 read_file offset=").append(i).append(" 继续读取。");
                break;
            }
            text.append(lines[i]).append('\n');
        }
        return text.toString();
    }

    private void locate(int start, int end) {
        var call = CALL.matcher(html);
        for (int i = start; i < end; ) {
            if (html.charAt(i) == 'd'
                    && (i == start || !Character.isJavaIdentifierPart(html.charAt(i - 1)))
                    && call.region(i, end).lookingAt()) {
                boolean registry = call.group(1).equals("registerPanels");
                List<Span> args = new ArrayList<>();
                i = balanced(call.end() - 1, end, 0, args);
                if (args.isEmpty()) continue;
                Span options = args.get(args.size() - 1);
                if (registry && html.charAt(options.start) == '[') {
                    var entries = new ArrayList<Span>();
                    if (balanced(options.start, options.end, 0, entries) != options.end) continue;
                    for (Span entry : entries) capture(entry, true);
                } else if (!registry) capture(options, false);
            } else i = token(i, end, 0);
        }
    }

    private void capture(Span block, boolean registry) {
        if (html.charAt(block.start) != '{') return;
        List<Span> props = new ArrayList<>();
        if (balanced(block.start, block.end, 0, props) != block.end) return;
        var names = new HashSet<String>();
        var values = new ArrayList<Span>();
        boolean match = false;
        boolean ambiguous = false;
        for (Span prop : props) {
            var key = KEY.matcher(html).region(prop.start, prop.end);
            if (!key.lookingAt() || !names.add(key.group(2))) ambiguous = true;
            else if ("id".equals(key.group(2))) {
                var literal = ID.matcher(html).region(key.end(), prop.end);
                match = literal.matches() && id.equals(literal.group(2));
            } else if (registry ? "title".equals(key.group(2)) : EDITABLE.contains(key.group(2))) {
                values.add(new Span(key.end(), prop.end));
            }
        }
        if (!match) return;
        if (ambiguous || (registry ? registered : found)) throw unsafe();
        if (!registry && CALL.matcher(html).region(block.start, block.end).find()) throw unsafe();
        if (registry) registered = true;
        else found = true;
        blocks.add(block);
        fields.addAll(values);
    }

    /** Split direct members only. Nested function calls, template expressions and comments are opaque. */
    private int balanced(int open, int end, int depth, List<Span> parts) {
        if (depth > 100) throw unsafe();
        char close =
                switch (html.charAt(open)) {
                    case '(' -> ')';
                    case '[' -> ']';
                    default -> '}';
                };
        int start = open + 1;
        for (int i = start; i < end; ) {
            char c = html.charAt(i);
            if (c == ',' || c == close) {
                if (parts != null) {
                    int last = i;
                    while (start < last) {
                        if (Character.isWhitespace(html.charAt(start))) start++;
                        else if (html.startsWith("/*", start) || html.startsWith("//", start))
                            start = token(start, last, depth);
                        else break;
                    }
                    while (last > start && Character.isWhitespace(html.charAt(last - 1))) last--;
                    if (last > start) parts.add(new Span(start, last));
                }
                if (c == close) return i + 1;
                start = ++i;
            } else if ("({[".indexOf(c) >= 0) i = balanced(i, end, depth + 1, null);
            else if (")}]".indexOf(c) >= 0) throw unsafe();
            else i = token(i, end, depth);
        }
        throw unsafe();
    }

    private int token(int i, int end, int depth) {
        char c = html.charAt(i);
        if (html.startsWith("//", i)) {
            while (i < end && html.charAt(i) != '\n' && html.charAt(i) != '\r') i++;
            return i;
        }
        if (html.startsWith("/*", i)) {
            int n = html.indexOf("*/", i + 2);
            if (n < 0 || n + 2 > end) throw unsafe();
            return n + 2;
        }
        // Patterns in match/replace callbacks may contain quotes, commas and any closing bracket.
        if (c == '/') {
            int prev = i - 1;
            while (prev >= 0 && Character.isWhitespace(html.charAt(prev))) prev--;
            if (prev >= 0 && "(:,=[!&|?;{>".indexOf(html.charAt(prev)) >= 0) {
                boolean inClass = false;
                for (int j = i + 1; j < end; j++) {
                    char next = html.charAt(j);
                    if (next == '\\') j++;
                    else if (next == '[') inClass = true;
                    else if (next == ']') inClass = false;
                    else if (next == '/' && !inClass) return j + 1;
                    else if (next == '\r' || next == '\n') break;
                }
                throw unsafe();
            }
        }
        if (c != '\'' && c != '"' && c != '`') return i + 1;
        for (int j = i + 1; j < end; j++) {
            char next = html.charAt(j);
            if (next == '\\') j++;
            else if (next == c) return j + 1;
            else if (c == '`' && html.startsWith("${", j))
                j = balanced(j + 1, end, depth + 1, null) - 1;
        }
        throw unsafe();
    }
}
