package io.agentscope.dataagent.dataset;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/** Locates literal helper options without evaluating dashboard JavaScript. Unknown shapes fail closed. */
public final class DashboardPanelScope {
    public static final String PANEL_END = "【目标面板读取完毕】";

    /** Distinguish a scope refusal from a recoverable exact-text mismatch. */
    public static final class ScopeViolation extends DatasetException {
        private ScopeViolation() {
            super("无法确认修改仅限于目标面板。请缩小修改范围，或取消面板选择后按整页范围修改。", 409);
        }
    }

    private static final Pattern SCRIPT = Pattern.compile("(?is)<!--.*?-->|<script\\b[^>]*>");
    private static final Pattern END = Pattern.compile("(?i)</script\\s*>");
    private static final Pattern CALL =
            Pattern.compile("dataagent\\s*\\.\\s*(panel|registerPanels)\\s*\\(");
    private static final Pattern KEY =
            Pattern.compile("\\s*(?:async\\s+)?(['\"]?)([a-zA-Z_$][\\w$]*)\\1\\s*(?=[:(]|$)");
    private static final Pattern ID = Pattern.compile(":\\s*(['\"`])([a-zA-Z0-9_-]{1,80})\\1\\s*");
    private static final String IDENT = "[a-zA-Z_$][\\w$]*";
    private static final Pattern LOOP =
            Pattern.compile(
                    ("(?<![\\w$.])(%1$s)\\s*\\.\\s*forEach\\s*\\(\\s*(?:async\\s+)?"
                         + "(?:function\\s*\\(\\s*(%1$s)\\s*\\)|(?:\\(\\s*(%1$s)\\s*\\)|(%1$s))\\s*=>)\\s*\\{")
                            .formatted(IDENT));
    private static final Pattern ARRAY_USE =
            Pattern.compile(
                    "\\s*\\.\\s*(?:(?:map|forEach|filter|find|findIndex|some|every|reduce|slice)\\s*\\(|length\\b(?!\\s*=(?!=)))");
    private static final Pattern FIELD_READ =
            Pattern.compile(
                    "\\s*\\.\\s*" + IDENT + "(?![\\w$])(?!\\s*(?:=(?!=)|[+*/%-]=|\\+\\+|--))");
    private static final Pattern FORWARDED =
            Pattern.compile(":\\s*(" + IDENT + ")\\s*\\.\\s*(" + IDENT + ")\\s*");
    private static final Pattern OUTSIDE =
            Pattern.compile(
                    "\\b(?:dataagent\\s*\\.\\s*(?:panel|registerPanels)|document\\s*\\.\\s*(?!createElement\\b|createTextNode\\b)\\w+|window\\s*\\.\\s*\\w+|globalThis\\b)|(?i:</?(?:script|html|style)\\b)");
    private static final Set<String> EDITABLE = Set.of("title", "load", "render", "kind");
    private static final Pattern VISUAL_PROPERTY =
            Pattern.compile(
                    "\\s*(['\"]?)(color|backgroundColor|borderColor|shadowColor|type|symbol|position|"
                        + "lineWidth|borderWidth|fontSize|fontWeight|opacity|smooth|show)\\1\\s*:\\s*");
    private static final Pattern STYLE_LITERAL =
            Pattern.compile(
                    "(['\"])(?:#[a-fA-F0-9]{3,8}|[a-zA-Z][\\w-]{0,40}|rgba?\\([\\d.,"
                            + " %]+\\))\\1|true|false|\\d+(?:\\.\\d+)?");
    private static final Pattern SIMPLE_TITLE =
            Pattern.compile(":\\s*(['\"`])([^'\"`\\\\\\r\\n]{1,120})\\1");
    private final String html;
    private final String id;
    private final List<Span> blocks = new ArrayList<>();
    private final List<Span> fields = new ArrayList<>();
    private final List<Integer> titles = new ArrayList<>();
    private Span panelScript;
    private int load = -1;
    private int render = -1;
    private boolean found;
    private boolean registered;
    private String arrayName;

    private record Span(int start, int end) {}

    private static DatasetException unsafe() {
        return new ScopeViolation();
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
            boolean hadPanel = found;
            locate(pos, end.start());
            if (!hadPanel && found) panelScript = new Span(pos, end.start());
            pos = end.end();
        }
        if (!found || fields.isEmpty() || (arrayName != null && registered)) throw unsafe();
    }

    /** The same check applies to every edit and to the complete turn before accepting its draft. */
    public static void validate(String before, String after, String panelId) {
        var base = new DashboardPanelScope(before, panelId);
        if (!before.equals(after) && !base.syncTitle(base.check(after)).equals(after))
            throw unsafe();
    }

    private DashboardPanelScope check(String after) {
        var next = new DashboardPanelScope(after, id);
        if (fields.size() != next.fields.size()
                || blocks.size() != next.blocks.size()
                || render != next.render
                || !titles.equals(next.titles)
                || !Objects.equals(arrayName, next.arrayName)) throw unsafe();
        int a = 0, b = 0;
        for (int i = 0; i < fields.size(); i++) {
            Span old = fields.get(i);
            Span change = next.fields.get(i);
            if (!html.substring(a, old.start).equals(after.substring(b, change.start)))
                throw unsafe();
            String left = html.substring(old.start, old.end);
            String right = after.substring(change.start, change.end);
            if (!left.equals(right)) {
                if (arrayName != null && reference(arrayName).matcher(right).find()) throw unsafe();
                if (OUTSIDE.matcher(left).find() || OUTSIDE.matcher(right).find()) {
                    if (i != render || !renderStructure(old).equals(next.renderStructure(change)))
                        throw unsafe();
                }
            }
            a = old.end;
            b = change.end;
        }
        if (!html.substring(a).equals(after.substring(b))) throw unsafe();
        return next;
    }

    /**
     * A legacy renderer may already read e.g. a hint element. Compare its entire source
     * except literal presentation values in object properties. Never mask code, selectors,
     * comments, embedded JS strings or expressions inside the palette.
     */
    private String renderStructure(Span field) {
        var out = new StringBuilder();
        var property = VISUAL_PROPERTY.matcher(html);
        var literal = STYLE_LITERAL.matcher(html);
        int unchanged = field.start;
        for (int p = field.start; p < field.end; ) {
            int prev = p;
            char ch = html.charAt(p);
            if ((ch == '{' || ch == ',') && property.region(p + 1, field.end).lookingAt()) {
                int value = property.end();
                boolean palette = "color".equals(property.group(2)) && html.startsWith("[", value);
                if (palette) value++;
                while (value < field.end) {
                    while (value < field.end && Character.isWhitespace(html.charAt(value))) value++;
                    if (!literal.region(value, field.end).lookingAt()) break;
                    int end = literal.end();
                    while (end < field.end && Character.isWhitespace(html.charAt(end))) end++;
                    if (end == field.end
                            || (html.charAt(end) != ','
                                    && html.charAt(end) != (palette ? ']' : '}'))) break;
                    out.append(html, unchanged, value).append('\0');
                    unchanged = literal.end();
                    p = unchanged;
                    if (!palette || html.charAt(end) != ',') break;
                    value = end + 1;
                }
            }
            if (p == prev) p = token(p, field.end, 0);
        }
        out.append(html, unchanged, field.end);
        return out.toString();
    }

    public static String replace(String html, String id, String old, String replacement) {
        var scope = new DashboardPanelScope(html, id);
        if (old == null || old.isBlank() || replacement == null) throw unsafe();
        int at = -1;
        for (Span block : scope.blocks) {
            int index = html.indexOf(old, block.start);
            if (index < 0 || index + old.length() > block.end) continue;
            int again = html.indexOf(old, index + 1);
            boolean duplicate = again >= 0 && again + old.length() <= block.end;
            // The registry and panel often contain exactly the same title property.
            // Only a full property match in both known title slots is unambiguous.
            if (!duplicate && at >= 0 && scope.pairedTitleMatch(old, at, index)) continue;
            if (at >= 0 || duplicate) throw new DatasetException("目标面板内有多个匹配，请补充上下文后只替换一处", 409);
            at = index;
        }
        if (at < 0) throw new DatasetException("目标面板未匹配到原文，请重读目标片段，不可修改其他面板或共享代码", 409);
        String candidate = html.substring(0, at) + replacement + html.substring(at + old.length());
        var next = scope.check(candidate);
        return scope.syncTitle(next);
    }

    private String titleValue(int index) {
        Span field = fields.get(index);
        return html.substring(field.start, field.end);
    }

    private boolean pairedTitleMatch(String original, int first, int second) {
        if (titles.size() != 2) return false;
        var key = KEY.matcher(original);
        if (!key.lookingAt() || !"title".equals(key.group(2))) return false;
        Span a = fields.get(titles.get(0)), b = fields.get(titles.get(1));
        return first + key.end() == a.start
                && first + original.length() == a.end
                && second + key.end() == b.start
                && second + original.length() == b.end;
    }

    /** Keep the two literal declarations of the same panel aligned, without editing markup. */
    private String syncTitle(DashboardPanelScope next) {
        if (titles.size() != 2) return next.html;
        int first = titles.get(0), second = titles.get(1);
        boolean a = !titleValue(first).equals(next.titleValue(first));
        boolean b = !titleValue(second).equals(next.titleValue(second));
        if (!a && !b) return next.html;
        var source = SIMPLE_TITLE.matcher(next.titleValue(a ? first : second));
        int other = a ? second : first;
        var target = SIMPLE_TITLE.matcher(next.titleValue(other));
        if (!source.matches()
                || !target.matches()
                || source.group(2).contains("${")
                || target.group(2).contains("${")) throw unsafe();
        if (source.group(2).equals(target.group(2))) return next.html;
        if (a && b) throw unsafe();
        int start = next.fields.get(other).start;
        String result =
                next.html.substring(0, start + target.start(2))
                        + source.group(2)
                        + next.html.substring(start + target.end(2));
        check(result);
        return result;
    }

    /** Offset and limit address only target snippets. The last page's appendix is never editable. */
    public static String read(String html, String id, int offset, int limit) {
        return new DashboardPanelScope(html, id).page(offset, limit);
    }

    private String page(int offset, int limit) {
        var fragments = new ArrayList<String>();
        for (Span block : blocks) fragments.add(html.substring(block.start, block.end));
        String[] lines = String.join("\n\n", fragments).split("\n", -1);
        int start = Math.max(0, offset);
        if (start >= lines.length) throw new DatasetException("读取位置超过目标面板片段范围");
        StringBuilder text = new StringBuilder("仅展示目标面板 " + id + " 的独立片段，以下片段在原文件中不一定相邻。\n");
        for (int i = start; i < lines.length; i++) {
            if ((limit > 0 && i - start >= limit) || lines[i].length() + text.length() > 24000) {
                if (i == start) throw new DatasetException("面板单行源码过长，请先取消面板选择并拆分代码");
                text.append("后续片段请用 read_file offset=").append(i).append(" 继续读取。");
                return text.toString();
            }
            text.append(lines[i]).append('\n');
        }
        if (load >= 0 || render >= 0) {
            int from = panelScript.start;
            var code = masked(from, panelScript.end);
            var uses = new StringBuilder();
            for (int index : new int[] {load, render}) {
                if (index < 0) continue;
                Span field = fields.get(index);
                uses.append(code, field.start - from, field.end - from).append('\n');
            }
            DashboardPanelDependencies.append(
                    text,
                    html,
                    from,
                    code,
                    fields.get(load >= 0 ? load : render).start - from,
                    uses);
        }
        return text.append(PANEL_END).toString();
    }

    private void locate(int start, int end) {
        var call = CALL.matcher(html);
        var calls = new ArrayList<Span>();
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
                } else if (!registry && capture(options, false) == null) {
                    calls.add(options);
                }
            } else i = token(i, end, 0);
        }
        if (!calls.isEmpty()) locateLoops(start, end, calls);
    }

    private StringBuilder masked(int start, int end) {
        // Keep original offsets. Strings and comments must not manufacture bindings or loops.
        var code = new StringBuilder(html.substring(start, end));
        for (int i = start; i < end; ) {
            int next = token(i, end, 0);
            if (next > i + 1) {
                char mask = html.startsWith("//", i) || html.startsWith("/*", i) ? ' ' : '#';
                for (int j = i; j < next; j++) code.setCharAt(j - start, mask);
            }
            i = next;
        }
        return code;
    }

    /** Older pages pass each literal configuration through a shared registration loop.
     * Only the selected array entry is editable. The loop and registry stay unchanged. */
    private void locateLoops(int start, int end, List<Span> calls) {
        var code = masked(start, end);
        var loop = LOOP.matcher(code);
        int first = 0;
        while (loop.find()) {
            int body = start + loop.end() - 1;
            while (first < calls.size() && calls.get(first).start <= body) first++;
            if (first == calls.size()) break;
            int close = balanced(body, end, 0, null);
            String name = loop.group(1);
            String item =
                    loop.group(2) != null
                            ? loop.group(2)
                            : Objects.requireNonNullElse(loop.group(3), loop.group(4));
            for (int i = first; i < calls.size() && calls.get(i).end < close; i++) {
                if (!forwards(calls.get(i), item)) continue;
                // A reassigned or shadowed callback argument cannot identify the array entry.
                var refs = reference(item).matcher(code).region(loop.end(), close - start);
                var read = FIELD_READ.matcher(code);
                while (refs.find()) {
                    if (!read.region(refs.end(), close - start).lookingAt()) throw unsafe();
                }
                captureArray(code, start, name, loop.start());
            }
        }
    }

    private static Pattern reference(String name) {
        return Pattern.compile("(?<![\\w$.])" + Pattern.quote(name) + "(?![\\w$])");
    }

    private void captureArray(CharSequence code, int start, String name, int loop) {
        // Require a single literal binding, without aliases, parameter shadowing or later writes.
        var declaration =
                Pattern.compile("\\b(?:const|let|var)\\s+(" + Pattern.quote(name) + ")\\s*=\\s*\\[")
                        .matcher(code);
        if (!declaration.find() || declaration.end() > loop) throw unsafe();
        var refs = reference(name).matcher(code);
        var use = ARRAY_USE.matcher(code);
        while (refs.find()) {
            if (refs.start() != declaration.start(1)
                    && !use.region(refs.end(), code.length()).lookingAt()) throw unsafe();
        }
        var entries = new ArrayList<Span>();
        int after = balanced(start + declaration.end() - 1, start + loop, 0, entries) - start;
        while (after < loop && Character.isWhitespace(code.charAt(after))) after++;
        if (after == loop || code.charAt(after) != ';') throw unsafe();
        var ids = new HashSet<String>();
        for (Span entry : entries) {
            String key = capture(entry, false);
            if (key == null || !ids.add(key)) throw unsafe();
            if (id.equals(key)) arrayName = name;
        }
    }

    private boolean forwards(Span options, String item) {
        if (html.charAt(options.start) != '{') return false;
        var props = new ArrayList<Span>();
        if (balanced(options.start, options.end, 0, props) != options.end) return false;
        var names = new HashSet<String>();
        for (Span prop : props) {
            var key = KEY.matcher(html).region(prop.start, prop.end);
            if (!key.lookingAt() || !names.add(key.group(2))) return false;
            String name = key.group(2);
            if ("element".equals(name)) continue;
            var value = FORWARDED.matcher(html).region(key.end(), prop.end);
            if (!value.matches() || !item.equals(value.group(1)) || !name.equals(value.group(2)))
                return false;
        }
        return names.containsAll(Set.of("id", "title", "load", "render"));
    }

    private String capture(Span block, boolean registry) {
        if (html.charAt(block.start) != '{') return null;
        List<Span> props = new ArrayList<>();
        if (balanced(block.start, block.end, 0, props) != block.end) return null;
        var names = new HashSet<String>();
        var values = new ArrayList<Span>();
        String literalId = null;
        boolean ambiguous = false;
        int titleIndex = -1, loadIndex = -1, renderIndex = -1;
        for (Span prop : props) {
            var key = KEY.matcher(html).region(prop.start, prop.end);
            if (!key.lookingAt() || !names.add(key.group(2))) ambiguous = true;
            else if ("id".equals(key.group(2))) {
                var literal = ID.matcher(html).region(key.end(), prop.end);
                if (literal.matches()) literalId = literal.group(2);
            } else if (registry ? "title".equals(key.group(2)) : EDITABLE.contains(key.group(2))) {
                if ("title".equals(key.group(2))) titleIndex = values.size();
                if ("load".equals(key.group(2))) loadIndex = values.size();
                if ("render".equals(key.group(2))) renderIndex = values.size();
                values.add(new Span(key.end(), prop.end));
            }
        }
        if (!id.equals(literalId)) return ambiguous ? null : literalId;
        if (ambiguous || (registry ? registered : found)) throw unsafe();
        if (!registry && CALL.matcher(html).region(block.start, block.end).find()) throw unsafe();
        if (registry) registered = true;
        else found = true;
        blocks.add(block);
        if (titleIndex >= 0) titles.add(fields.size() + titleIndex);
        if (loadIndex >= 0) load = fields.size() + loadIndex;
        if (renderIndex >= 0) render = fields.size() + renderIndex;
        fields.addAll(values);
        return literalId;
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
