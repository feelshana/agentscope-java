package io.agentscope.dataagent.tools.data;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.dataagent.dataset.DatasetException;
import io.agentscope.dataagent.dataset.PlaybookCheck;
import io.agentscope.dataagent.dataset.Playbooks;
import io.modelcontextprotocol.spec.McpSchema;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * spec171 P3 (ADR0176): the checklist of the playbooks opened in one turn. The model follows the
 * steps itself; each step it finishes or skips is recorded with {@code playbook_step}, which
 * checks the facts of the record (the step exists, a finished step cites this turn's result
 * tables, a skipped step says why) and shows the checklist. Steps still open are reminded at the
 * end of each model call, never blocked.
 */
public final class PlaybookRun {

    public static final String OPEN = "open_playbook";
    public static final String STEP = "playbook_step";

    /** Marks the checklist in a tool result, for the page. */
    static final String MARK = "[PLAYBOOK_STEPS]";

    private static final ObjectMapper JSON = new ObjectMapper();

    /** A recorded step. */
    record Record(String status, List<String> results, String note) {}

    /** One opened playbook and its records by step number. */
    private record Opened(Playbooks.Playbook playbook, Map<Integer, Record> records) {}

    private final Map<String, Opened> opened = new LinkedHashMap<>();

    public static McpSchema.Tool openSchema() {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("title", Map.of("type", "string", "description", "分析思路的标题，照抄系统提示“分析思路”里列出的标题"));
        return new McpSchema.Tool(
                OPEN,
                null,
                "打开一条分析思路的全文（适用场景、步骤、结论要求）和平台对各步骤的核对结果。问题符合某条分析思路的适用场景时先打开，再按步骤执行。",
                new McpSchema.JsonSchema("object", props, List.of("title"), false, null, null),
                null,
                null,
                null);
    }

    public static McpSchema.Tool stepSchema() {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("title", Map.of("type", "string", "description", "分析思路的标题"));
        props.put("step", Map.of("type", "integer", "description", "步骤编号"));
        props.put(
                "status",
                Map.of(
                        "type",
                        "string",
                        "enum",
                        List.of("done", "skipped"),
                        "description",
                        "done：已取数并算出这一步的结论；skipped：查询结果表明这一步做不了"));
        props.put(
                "results",
                Map.of(
                        "type",
                        "array",
                        "items",
                        Map.of("type", "string"),
                        "description",
                        "这一步用到的本轮结果表，如 [\"q3\",\"c2\"]；done 时必填"));
        props.put(
                "note",
                Map.of(
                        "type",
                        "string",
                        "description",
                        "done 时写这一步的发现（一句话，数字来自结果表）；skipped 时写做不了的原因，照查询或平台返回的事实写，如“咪咕视频APP"
                                + " 在活跃表没有按省份拆开的数据”"));
        return new McpSchema.Tool(
                STEP,
                null,
                "记录分析思路中一个步骤的执行情况，页面据此显示步骤清单。按步骤顺序记录；做不了的步骤写明原因后记为 skipped，不要不记录就跳过。",
                new McpSchema.JsonSchema(
                        "object",
                        props,
                        List.of("title", "step", "status", "note"),
                        false,
                        null,
                        null),
                null,
                null,
                null);
    }

    /** Opens a playbook of the published knowledge base and starts its checklist. */
    public synchronized String open(Path published, Map<String, Object> arguments) {
        List<Playbooks.Playbook> all = Playbooks.read(published);
        String title = text(arguments == null ? null : arguments.get("title"));
        Playbooks.Playbook p = Playbooks.find(all, title);
        if (p == null)
            throw new DatasetException(
                    all.isEmpty()
                            ? "本知识库没有配置分析思路。"
                            : "没有标题为「"
                                    + title
                                    + "」的分析思路。可用的有："
                                    + String.join(
                                            "、",
                                            all.stream().map(x -> "「" + x.title() + "」").toList())
                                    + "。",
                    400);
        opened.putIfAbsent(p.title(), new Opened(p, new LinkedHashMap<>()));
        PlaybookCheck.Result check = PlaybookCheck.check(published, p);
        return p.text()
                + "\n\n"
                + PlaybookCheck.text(check)
                + "\n"
                + "## 怎么执行\n\n"
                + "按步骤顺序做：每一步先取数，再用 compute 算出变化或排名；做完一步调用 playbook_step 记为 done（results"
                + " 写用到的结果表，note 写这一步的发现），查询结果表明做不了时记为 skipped 并照实写原因。上一步的结论决定下一步下钻哪个取值时，用上一步"
                + " compute 的结果。回答按思路的“结论”要求组织，逐步写出各步的发现或跳过原因，可以在最后补充思路以外的发现。\n"
                + checklist(p.title());
    }

    /** Records one step; refused when it cites missing tables or says nothing. */
    public synchronized String step(Map<String, Object> arguments, ResultTables results) {
        String title = text(arguments.get("title"));
        Opened o = title == null ? null : opened.get(title);
        if (o == null)
            for (Opened candidate : opened.values())
                if (Playbooks.find(List.of(candidate.playbook()), title) != null) o = candidate;
        if (o == null) throw new DatasetException("先用 open_playbook 打开这条分析思路，再记录步骤。", 400);
        int number = number(arguments.get("step"));
        Playbooks.Step step = o.playbook().step(number);
        if (step == null)
            throw new DatasetException(
                    "分析思路「" + o.playbook().title() + "」没有第 " + number + " 步。" + checklistText(o),
                    400);
        String status = text(arguments.get("status"));
        String note = text(arguments.get("note"));
        List<String> cited = new ArrayList<>();
        if (arguments.get("results") instanceof List<?> list)
            for (Object v : list)
                if (v != null && !v.toString().isBlank())
                    cited.add(v.toString().strip().toLowerCase(java.util.Locale.ROOT));
        if (!"done".equals(status) && !"skipped".equals(status))
            throw new DatasetException("status 只能是 done 或 skipped。", 400);
        if (note == null)
            throw new DatasetException(
                    "done".equals(status)
                            ? "note 写这一步的发现。"
                            : "skipped 时在 note 写明这一步做不了的原因（照查询或平台返回的事实写）。",
                    400);
        List<String> missing = cited.stream().filter(n -> results.get(n) == null).toList();
        if (!missing.isEmpty())
            throw new DatasetException(
                    "本轮没有结果表 " + String.join("、", missing) + "。results 只写本轮查询或计算登记的表名（如 q1、c1）。",
                    400);
        if ("done".equals(status) && cited.isEmpty())
            throw new DatasetException(
                    "done 的步骤要在 results 写用到的本轮结果表（如 q2、c1）；没有取数的步骤不能记为 done。", 400);
        o.records().put(number, new Record(status, List.copyOf(cited), note));
        StringBuilder out = new StringBuilder();
        List<Integer> earlier = new ArrayList<>();
        for (Playbooks.Step s : o.playbook().steps())
            if (s.number() < number && !o.records().containsKey(s.number()))
                earlier.add(s.number());
        if (!earlier.isEmpty())
            out.append("提醒（平台）：第 ")
                    .append(join(earlier))
                    .append(" 步还没有记录。分析思路要求按顺序执行，回到这些步骤执行或写明跳过原因。\n");
        return out.append(checklist(o.playbook().title())).toString();
    }

    /** The tail reminder of a model call: steps of opened playbooks not yet recorded. */
    public synchronized String reminder() {
        StringBuilder out = new StringBuilder();
        for (Opened o : opened.values()) {
            List<Integer> open = new ArrayList<>();
            for (Playbooks.Step s : o.playbook().steps())
                if (!o.records().containsKey(s.number())) open.add(s.number());
            if (open.isEmpty()) continue;
            out.append("分析思路「")
                    .append(o.playbook().title())
                    .append("」还有第 ")
                    .append(join(open))
                    .append(" 步没有记录：按顺序执行并用 playbook_step 记录；做不了的写明原因记为 skipped。回答前每一步都要有记录。\n");
        }
        return out.isEmpty() ? null : "# 分析思路进度（平台）\n" + out;
    }

    private String checklist(String title) {
        Opened o = opened.get(title);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("title", o.playbook().title());
        List<Map<String, Object>> steps = new ArrayList<>();
        for (Playbooks.Step s : o.playbook().steps()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("step", s.number());
            row.put("text", s.text());
            Record r = o.records().get(s.number());
            row.put("status", r == null ? "pending" : r.status());
            if (r != null) {
                row.put("results", r.results());
                row.put("note", r.note());
            }
            steps.add(row);
        }
        body.put("steps", steps);
        try {
            return "\n" + MARK + JSON.writeValueAsString(body) + "\n" + checklistText(o);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String checklistText(Opened o) {
        StringBuilder out = new StringBuilder("\n步骤清单：\n");
        for (Playbooks.Step s : o.playbook().steps()) {
            Record r = o.records().get(s.number());
            out.append(r == null ? "[ ] " : "done".equals(r.status()) ? "[x] " : "[-] ")
                    .append(s.number())
                    .append(". ")
                    .append(s.text());
            if (r != null) out.append(" —— ").append(r.note());
            out.append('\n');
        }
        return out.toString();
    }

    private static String join(List<Integer> numbers) {
        return String.join("、", numbers.stream().map(String::valueOf).toList());
    }

    private static int number(Object v) {
        if (v instanceof Number n) return n.intValue();
        try {
            return Integer.parseInt(String.valueOf(v).strip());
        } catch (NumberFormatException e) {
            throw new DatasetException("step 写步骤编号（整数）。", 400);
        }
    }

    private static String text(Object v) {
        if (v == null) return null;
        String s = String.valueOf(v).strip();
        return s.isEmpty() ? null : s;
    }
}
