package io.agentscope.dataagent.dataset;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * spec171 P3 (ADR0176): analysis playbooks, the analysis flows a person describes in the modeling
 * chat ("活跃变化先按省份、再按渠道……"). They are soft knowledge kept in one rules file, written
 * only from the user's own words in chat or answer turns, and read by the query assistant on
 * demand. The platform never runs a playbook itself: the model follows its steps with the same
 * controlled queries and {@code compute}, and the platform keeps the checklist.
 *
 * <pre>
 * ## 分析思路：活跃用户变化归因
 * 适用：问活跃用户为什么变化
 * 步骤：
 * 1. 省份：活跃用户数按省份拆，找变化最大的省份
 *    对到：`hhweb_user_active_scene_index_2022_d_metrics` 的 `province_dim`
 * 2. ……
 * 结论：场景与剧集只说明同期关联，不说成因果
 * </pre>
 */
public final class Playbooks {

    /** The one rules file that holds playbooks. */
    public static final String FILE = "knowledge/rules/playbooks.md";

    private static final Pattern HEADING = Pattern.compile("^##\\s*分析思路\\s*[：:]\\s*(.+?)\\s*$");
    private static final Pattern STEP = Pattern.compile("^(\\d{1,2})\\s*[.、．)）]\\s*(.+)$");
    private static final Pattern REF = Pattern.compile("`([^`\\s]{1,128})`");
    private static final Pattern FIELD = Pattern.compile("^(适用|步骤|结论|对到)\\s*[：:]\\s*(.*)$");

    private Playbooks() {}

    /** One step: its number as written, its text and the names it says it maps to. */
    public record Step(int number, String text, List<String> refs) {}

    /** One playbook, with the Markdown it was parsed from. */
    public record Playbook(
            String title, String applies, List<Step> steps, String conclusion, String text) {

        public Step step(int number) {
            return steps.stream().filter(s -> s.number() == number).findFirst().orElse(null);
        }
    }

    /** The playbooks of a project root (published or draft); empty when there are none. */
    public static List<Playbook> read(Path root) {
        if (root == null) return List.of();
        Path file = root.resolve(FILE);
        if (!Files.isRegularFile(file)) return List.of();
        try {
            return parse(Files.readString(file, StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new DatasetException("读取分析思路失败：" + e.getMessage(), e);
        }
    }

    /** The playbook of this title, ignoring case and surrounding spaces, or null. */
    public static Playbook find(List<Playbook> playbooks, String title) {
        if (title == null) return null;
        String key = normalized(title);
        for (Playbook p : playbooks) if (normalized(p.title()).equals(key)) return p;
        return null;
    }

    private static String normalized(String s) {
        return s.strip()
                .replaceFirst("^分析思路\\s*[：:]\\s*", "")
                .replaceAll("[「」\"“”]", "")
                .toLowerCase(Locale.ROOT);
    }

    /** Parses every {@code ## 分析思路：} section; other text in the file is ignored. */
    public static List<Playbook> parse(String markdown) {
        List<Playbook> out = new ArrayList<>();
        if (markdown == null) return out;
        String title = null;
        List<String> body = new ArrayList<>();
        for (String line : markdown.split("\\R", -1)) {
            Matcher h = HEADING.matcher(line.strip());
            if (h.matches() || line.startsWith("## ") || line.startsWith("# ")) {
                if (title != null) out.add(section(title, body));
                title = h.matches() ? h.group(1) : null;
                body = new ArrayList<>();
                continue;
            }
            if (title != null) body.add(line);
        }
        if (title != null) out.add(section(title, body));
        return out;
    }

    private static Playbook section(String title, List<String> body) {
        String applies = "";
        String conclusion = "";
        List<Step> steps = new ArrayList<>();
        String field = null;
        int number = -1;
        StringBuilder stepText = null;
        List<String> refs = null;
        for (String raw : body) {
            String line = raw.strip().replaceFirst("^[-*]\\s+", "");
            if (line.isEmpty()) continue;
            Matcher f = FIELD.matcher(line);
            Matcher s = STEP.matcher(line);
            if (f.matches() && !f.group(1).equals("对到")) {
                if (stepText != null)
                    steps.add(new Step(number, stepText.toString(), List.copyOf(refs)));
                stepText = null;
                field = f.group(1);
                if (field.equals("适用")) applies = f.group(2).strip();
                if (field.equals("结论")) conclusion = f.group(2).strip();
                continue;
            }
            if (s.matches() && "步骤".equals(field)) {
                if (stepText != null)
                    steps.add(new Step(number, stepText.toString(), List.copyOf(refs)));
                number = Integer.parseInt(s.group(1));
                stepText = new StringBuilder(s.group(2).strip());
                refs = new ArrayList<>(refs(s.group(2)));
                continue;
            }
            if (stepText != null) {
                // A continuation of the step, such as its "对到：" line.
                refs.addAll(refs(line));
                if (!(f.matches() && f.group(1).equals("对到"))) stepText.append(' ').append(line);
                continue;
            }
            if ("适用".equals(field)) applies = (applies + " " + line).strip();
            else if ("结论".equals(field)) conclusion = (conclusion + " " + line).strip();
        }
        if (stepText != null) steps.add(new Step(number, stepText.toString(), List.copyOf(refs)));
        StringBuilder text = new StringBuilder("## 分析思路：").append(title).append('\n');
        for (String line : body) text.append(line).append('\n');
        return new Playbook(
                title, applies, List.copyOf(steps), conclusion, text.toString().strip());
    }

    private static List<String> refs(String text) {
        List<String> out = new ArrayList<>();
        Matcher m = REF.matcher(text);
        while (m.find()) if (!out.contains(m.group(1))) out.add(m.group(1));
        return out;
    }

    /** The catalog lines: title and when it applies, one per playbook. */
    public static String catalog(List<Playbook> playbooks) {
        if (playbooks.isEmpty()) return "";
        StringBuilder out =
                new StringBuilder(
                        "\n# 分析思路\n\n"
                                + "下面是业务人员配置的分析流程（只列标题与适用场景）。问题符合某条的适用场景时，先调用 open_playbook 打开全文，"
                                + "按步骤顺序执行：每一步都是取数加 compute 计算，做完或跳过一步就调用 playbook_step 记录；"
                                + "查询结果表明某一步做不了（如这个切片没有省份拆分）时写明原因后跳过，不能自行省略。"
                                + "最后可以补充思路以外的发现。\n\n");
        for (Playbook p : playbooks) {
            out.append("- 「").append(p.title()).append("」");
            if (!p.applies().isEmpty()) out.append("：").append(p.applies());
            out.append('\n');
        }
        return out.toString();
    }
}
