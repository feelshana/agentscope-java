/*
 * Copyright 2024-2026 the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.agentscope.dataagent.tools.data;

import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.dataagent.dataset.WrenProjectAccess;
import io.agentscope.dataagent.dataset.WrenProjectAccess.Project;
import io.agentscope.harness.agent.filesystem.AbstractFilesystem;
import io.agentscope.harness.agent.filesystem.local.LocalFilesystem;
import io.agentscope.harness.agent.filesystem.model.EditResult;
import io.agentscope.harness.agent.filesystem.model.FileDownloadResponse;
import io.agentscope.harness.agent.filesystem.model.FileUploadResponse;
import io.agentscope.harness.agent.filesystem.model.GlobResult;
import io.agentscope.harness.agent.filesystem.model.GrepMatch;
import io.agentscope.harness.agent.filesystem.model.GrepResult;
import io.agentscope.harness.agent.filesystem.model.LsResult;
import io.agentscope.harness.agent.filesystem.model.ReadResult;
import io.agentscope.harness.agent.filesystem.model.WriteResult;
import io.agentscope.harness.agent.filesystem.util.FilesystemUtils;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Tenant path adapter for the harness's native file operations; no YAML or semantic decisions. */
public final class WrenProjectFilesystem implements AbstractFilesystem {
    private final WrenProjectAccess access;

    public WrenProjectFilesystem(WrenProjectAccess access) {
        this.access = access;
    }

    private LocalFilesystem delegate(Project project) {
        return new LocalFilesystem(project.root(), true, 10);
    }

    private String checked(Project project, String path, boolean write) {
        Path resolved = access.path(project, path, write);
        String relative = project.root().relativize(resolved).toString().replace('\\', '/');
        return relative.isBlank() ? "." : relative;
    }

    @Override
    public LsResult ls(RuntimeContext context, String path) {
        try {
            Project p = access.resolve(context);
            access.checkTree(p);
            LsResult result = delegate(p).ls(context, checked(p, path, false));
            if (!result.isSuccess()) return result;
            return LsResult.success(
                    result.entries().stream().filter(f -> readable(p, f.path())).toList());
        } catch (RuntimeException e) {
            return LsResult.fail(e.getMessage());
        }
    }

    @Override
    public ReadResult read(RuntimeContext context, String path, int offset, int limit) {
        try {
            Project p = access.resolve(context);
            return delegate(p).read(context, checked(p, path, false), offset, limit);
        } catch (RuntimeException e) {
            return ReadResult.fail(e.getMessage());
        }
    }

    /**
     * Returns a Chinese, line-precise YAML syntax error for .yml/.yaml content, or null. Broken
     * YAML is rejected at write time instead of surfacing later as an official validate crash.
     */
    static String yamlError(String path, String content) {
        String lower = path == null ? "" : path.toLowerCase(java.util.Locale.ROOT);
        if (!(lower.endsWith(".yml") || lower.endsWith(".yaml")) || content == null) return null;
        try {
            for (Object document : new org.yaml.snakeyaml.Yaml().loadAll(content)) {
                // 2026-12-06: six model files were written as one quoted string, which parses
                // as valid YAML but leaves the model without columns.
                if (document != null
                        && !(document instanceof java.util.Map)
                        && !(document instanceof java.util.List))
                    return "YAML 结构错误，未保存本次修改：整份内容被解析成一个字符串或数值，而不是键值结构。"
                            + "直接写 `name: …`、`columns:` 等键，不要用引号包住整份内容，也不要写转义的 \\n；修正后在原文件上重新提交。";
            }
            return null;
        } catch (org.yaml.snakeyaml.error.MarkedYAMLException e) {
            var mark = e.getProblemMark();
            return "YAML 语法错误，未保存本次修改："
                    + (mark == null
                            ? ""
                            : "第 " + (mark.getLine() + 1) + " 行第 " + (mark.getColumn() + 1) + " 列，")
                    + e.getProblem()
                    + "。多行描述请写成 `description: |` 块格式且每行缩进一致，[enum]/[null] 等标记行放在块内；修正后在原文件上重新提交。";
        } catch (RuntimeException e) {
            return "YAML 语法错误，未保存本次修改：" + e.getMessage();
        }
    }

    static final String RULES_NEED_EVIDENCE =
            "自动建模没有业务文档依据，不能写入业务规则（knowledge/rules/），未保存本次修改。确实需要用户决定、且会改变统计结果的口径，用"
                    + " request_user_confirmation 向用户提问；数据事实写入相关表或列的描述；其余推断不写入工程，在本轮回复中列出。";

    static final String CAVEATS_RETIRED =
            "knowledge/caveats/ 已停用，问数不会读取，未保存本次修改。数据事实（格式、取值范围、覆盖时间段、重复行、跨表关联情况）写入相关表或列的描述；"
                    + "会改变统计结果的口径用 request_user_confirmation 向用户提问；其余推断不写入工程，在本轮回复中列出。";

    /**
     * ADR0111: with no confirmation card, inference must not become a business rule. Turns the
     * page started as automatic modeling may write rules only when a business document exists.
     * ADR0116: knowledge/caveats/ is retired (queries never read it); existing files may still be
     * deleted, but nothing new is written there.
     */
    private static String rulesGuard(RuntimeContext context, Project p, String relative) {
        if (relative.toLowerCase(java.util.Locale.ROOT).startsWith("knowledge/caveats/"))
            return CAVEATS_RETIRED;
        if (!relative.toLowerCase(java.util.Locale.ROOT).startsWith("knowledge/rules/"))
            return null;
        var purpose =
                context == null
                        ? null
                        : context.get(io.agentscope.dataagent.dataset.ModelingTurnPurpose.class);
        if (purpose == null || !purpose.auto()) return null;
        return io.agentscope.dataagent.dataset.BusinessDocumentService.hasDocuments(p.root())
                ? null
                : RULES_NEED_EVIDENCE;
    }

    /**
     * A date range inside an asset silently limits every query built on it. The assistant kept
     * copying dates from examples despite the prompt, so its writes are refused here; a person
     * who really means a fixed business period can still edit the asset by hand (ADR0128).
     */
    private static String assetDateGuard(Project p, String relative, String content) {
        if (!p.assetTurn()) return null;
        if (!relative.toLowerCase(java.util.Locale.ROOT)
                .matches("views/.*|models/[^/]+/ref_sql\\.sql")) return null;
        var dates = io.agentscope.dataagent.dataset.AssetReviewStore.fixedDates(content);
        return dates.isEmpty()
                ? null
                : "未写入：资产定义不能写固定日期（"
                        + String.join("、", dates)
                        + "），否则所有查询都只能看到这段时间。请去掉日期条件，并输出时间列，由查询时过滤；"
                        + "如果这确实是业务口径，在回复中说明，由用户在公共视图页手工修改。";
    }

    static final String COACH_WRITES_QUESTIONS_ONLY =
            "未写入：问数优化本轮只分析和提议，只能写 knowledge/questions/<ID>.yml；规则、关系、计算字段用 propose_modeling_change"
                    + " 提议，口径不明用 request_user_confirmation 提问，用户批准或答复后由后续轮次写入。";

    static final String AWAITING_ANSWER =
            "未写入：这道题的口径还在等用户答复确认卡，sql 保持为空，definition 的\"假设\"行写\"待确认口径\"；用户答复后平台会自动重新生成 SQL。";

    /**
     * spec114: the coach only analyses and proposes. On 2026-11-03 it wrote a business rule on a
     * confirmation it claimed to have received four seconds after asking, so writes are limited.
     */
    private static String coachGuard(Project p, String relative) {
        if (!p.coachTurn()) return null;
        return relative.matches("knowledge/questions/[A-Za-z0-9_-]{1,64}\\.yml")
                ? null
                : COACH_WRITES_QUESTIONS_ONLY;
    }

    private static String questionTextGuard(Project project, String original, String next) {
        if (project.questionId() == null) return null;
        try {
            var yaml =
                    new com.fasterxml.jackson.databind.ObjectMapper(
                            new com.fasterxml.jackson.dataformat.yaml.YAMLFactory());
            var content = yaml.readTree(next);
            if (content == null
                    || !content.path("question").isTextual()
                    || content.path("question").asText().isBlank()) return "问数优化题目须包含原问题文本";
            if (original == null) return null;
            var previous = yaml.readTree(original);
            if (previous != null && previous.path("question").equals(content.path("question")))
                return null;
            return "请保留原问题文本，修改这道题的业务口径和 SQL";
        } catch (java.io.IOException e) {
            return "无法核对原问题文本，请检查问题 YAML";
        }
    }

    /**
     * spec114: the meaning comes before the SQL. The card withdraws a guessed SQL, but the
     * assistant wrote it back in the same turn (2026-11-03), so a linked question keeps an empty
     * SQL until the card is answered or dismissed.
     */
    private static String awaitingGuard(Project p, String relative, String content) {
        var match =
                java.util.regex.Pattern.compile("knowledge/questions/([A-Za-z0-9_-]{1,64})\\.yml")
                        .matcher(relative);
        if (!match.matches() || content == null) return null;
        if (!io.agentscope.dataagent.dataset.ModelingConfirmationService.awaitingQuestions(p.root())
                .contains(match.group(1))) return null;
        try {
            var node =
                    new com.fasterxml.jackson.databind.ObjectMapper(
                                    new com.fasterxml.jackson.dataformat.yaml.YAMLFactory())
                            .readTree(content);
            return node != null && !node.path("sql").asText("").isBlank() ? AWAITING_ANSWER : null;
        } catch (java.io.IOException e) {
            return null;
        }
    }

    /**
     * spec157 (ADR0158): in a caliber knowledge base a rule or glossary file must not spell out a
     * row condition; conditions live only in the caliber lists. Lines already there are left to
     * the publish check. Returns null when accepted.
     */
    static String conditionGuard(Project p, String relative, String before, String after) {
        if (!p.caliberKb()
                || !io.agentscope.dataagent.dataset.CaliberCompiler.isKnowledgeFile(relative))
            return null;
        List<String> added =
                io.agentscope.dataagent.dataset.CaliberCompiler.newConditionLines(
                        p.root(), before, after);
        if (added.isEmpty()) return null;
        return "未写入：规则和术语里不能写取数条件（"
                + String.join("；", added)
                + "）。口径条件、范围取值、账期只写口径清单 calibers/<名称>.yml；规则里只写口径名、指标名和说法，例如“问 NBA"
                + " 会员时列出口径「NBA球队通」和「NBA联盟通」”。";
    }

    /**
     * spec149: a caliber list is the single source of its generated View and Cube. A change must
     * compile against the models, must not take over a hand-written asset's name, and must not
     * overwrite rows a person set (recorded as conflicts instead). Returns null when accepted.
     */
    static String caliberGuard(
            RuntimeContext context,
            Project p,
            String relative,
            String before,
            String after,
            java.util.function.Function<String, io.agentscope.dataagent.dataset.TableMix> mixes) {
        if (io.agentscope.dataagent.dataset.DetailDeclaration.isPath(relative))
            return detailGuard(p, relative, after, mixes);
        if (!relative.startsWith(io.agentscope.dataagent.dataset.CaliberList.DIRECTORY + "/"))
            return null;
        String model = null;
        if (after != null) {
            var compiled =
                    io.agentscope.dataagent.dataset.CaliberCompiler.compile(
                            p.root(), relative, after);
            if (!compiled.ok())
                return "未写入：口径清单有问题，请修正后重写：\n- " + String.join("\n- ", compiled.errors());
            // spec173: the data decides the type before the document does.
            var mix = mixes.apply(compiled.list().model());
            boolean mixed = mix != null && mix.isMixed();
            if (mixed && compiled.list().scenario().time() == null)
                return "未写入：" + compiled.list().model() + " 是汇总与明细混合的表，scenario 要写 time（账期列）。";
            // spec160: a person declared this table a detail table; its constraints go to
            // details/, never into a caliber list.
            if (!p.chatTurn()
                    && !mixed
                    && !io.agentscope.dataagent.dataset.BusinessDocumentService.detailModels(
                                    p.root(), List.of(compiled.list().model()))
                            .isEmpty())
                return "未写入：业务文档把 "
                        + compiled.list().model()
                        + " 声明为对象统计表，请按明细声明格式写 details/<名称>.yml，不写口径清单。";
            for (String generated : List.of(compiled.viewPath(), compiled.cubePath())) {
                Path existing = p.root().resolve(generated);
                if (Files.isRegularFile(existing)
                        && !io.agentscope.dataagent.dataset.CaliberCompiler.isGeneratedPath(
                                p.root(), generated))
                    return "未写入：" + generated + " 已是手工建设的资产，请在口径清单中另写 name 避免同名。";
            }
            model = compiled.list().model();
            // spec163 A4: calibers and scope are set by a person on the caliber page only.
            String pageOwned =
                    io.agentscope.dataagent.dataset.CaliberPageParts.agentViolation(
                            before == null
                                    ? null
                                    : io.agentscope.dataagent.dataset.CaliberList.parse(
                                                    relative, before)
                                            .list(),
                            compiled.list());
            if (pageOwned != null) return pageOwned;
            if (p.chatTurn()) {
                var previous =
                        before == null
                                ? null
                                : io.agentscope.dataagent.dataset.CaliberList.parse(
                                                relative, before)
                                        .list();
                List<String> unitless =
                        io.agentscope.dataagent.dataset.CaliberList.missingUnits(
                                previous, compiled.list());
                if (!unitless.isEmpty())
                    return "未写入：口径「"
                            + String.join("」「", unitless)
                            + "」没有单位。请写口径的 unit（或为每个指标写 unit），只用用户原话或业务文档给出的单位；"
                            + "用户没说时先用 request_user_confirmation 问清，不要猜。";
            }
            // spec149 P7-3: a document draft copies its documents; the user's own words in chat
            // or answers are not held to them.
            if (!p.chatTurn()) {
                var columns =
                        io.agentscope.dataagent.dataset.CaliberCompiler.modelColumns(
                                p.root(), model);
                List<String> problems =
                        io.agentscope.dataagent.dataset.CaliberDocumentCheck.problems(
                                compiled.list(),
                                io.agentscope.dataagent.dataset.BusinessDocumentService
                                        .declaringText(p.root(), model),
                                columns == null ? java.util.Set.of() : columns.types().keySet());
                if (!problems.isEmpty())
                    return "未写入：口径清单与业务文档不一致，请修正后重写：\n- " + String.join("\n- ", problems);
            }
        } else if (before != null) {
            var parsed = io.agentscope.dataagent.dataset.CaliberList.parse(relative, before);
            model = parsed.list() == null ? null : parsed.list().model();
            if (parsed.list() != null
                    && io.agentscope.dataagent.dataset.CaliberPageParts.agentViolation(
                                    null, parsed.list())
                            != null) return "未删除：这份清单有人在口径页配置的口径或统计范围，助手不能删除；需要删除时请用户在口径页操作。";
        }
        return io.agentscope.dataagent.dataset.CaliberSources.apply(
                p.root(),
                relative,
                before,
                after,
                // spec149 P6: a chat edit is the person's own change; documents never overwrite it.
                p.chatTurn()
                        ? io.agentscope.dataagent.dataset.CaliberSources.CHAT
                        : io.agentscope.dataagent.dataset.CaliberSources.DOCUMENT,
                context == null ? p.ownerId() : context.getUserId(),
                model == null
                        ? java.util.Map.of()
                        : io.agentscope.dataagent.dataset.BusinessDocumentService.documentsFor(
                                p.root(), model));
    }

    /**
     * 2026-11-25: a model's columns are the table's fields, generated by the platform from the
     * sampled schema. The assistant may describe them but not add one the table does not have (a
     * document named a "city_name" the table lacks; the caliber View built on it would fail). New
     * calculated columns and ref_sql models are allowed. Returns null when accepted.
     */
    static String modelColumnGuard(Path root, String relative, String before, String after) {
        java.util.regex.Matcher m =
                java.util.regex.Pattern.compile("models/([^/]+)/metadata\\.yml").matcher(relative);
        if (!m.matches() || before == null || after == null) return null;
        if (Files.isRegularFile(root.resolve("models").resolve(m.group(1)).resolve("ref_sql.sql")))
            return null;
        java.util.Set<String> known = new java.util.HashSet<>();
        for (Map<String, Object> c : modelColumns(before)) {
            Object name = c.get("name");
            if (name != null) known.add(String.valueOf(name).toLowerCase(java.util.Locale.ROOT));
        }
        if (known.isEmpty()) return null;
        List<String> added = new java.util.ArrayList<>();
        for (Map<String, Object> c : modelColumns(after)) {
            Object name = c.get("name");
            if (name == null
                    || known.contains(String.valueOf(name).toLowerCase(java.util.Locale.ROOT)))
                continue;
            if (Boolean.TRUE.equals(c.get("is_calculated"))
                    || "true".equalsIgnoreCase(String.valueOf(c.get("is_calculated")))) continue;
            added.add(String.valueOf(name));
        }
        if (added.isEmpty()) return null;
        return "未写入：模型 "
                + m.group(1)
                + " 的列只能来自表的实际字段，"
                + String.join("、", added)
                + " 不在模型中。业务文档提到但表里没有的字段不要加进模型（在最终说明中告诉用户表里缺这些字段）；需要计算得出的列写 is_calculated: true 和"
                + " expression；被取消纳入的字段请用户在字段整理中重新纳入。";
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> modelColumns(String yaml) {
        try {
            Object parsed =
                    new com.fasterxml.jackson.databind.ObjectMapper(
                                    new com.fasterxml.jackson.dataformat.yaml.YAMLFactory())
                            .readValue(yaml, Object.class);
            if (parsed instanceof Map<?, ?> map && map.get("columns") instanceof List<?> cols) {
                List<Map<String, Object>> out = new java.util.ArrayList<>();
                for (Object col : cols)
                    if (col instanceof Map<?, ?> c) out.add((Map<String, Object>) c);
                return out;
            }
        } catch (java.io.IOException | RuntimeException e) {
            // Broken YAML is reported by yamlError; this guard only reads well-formed models.
        }
        return List.of();
    }

    /**
     * spec160: a detail declaration must compile against its model, must not take over a
     * hand-written asset's name, and its table cannot also have a caliber list. Outside chat it
     * is drafted only for a table a document declares a detail table (a person decides the type).
     */
    static String detailGuard(
            Project p,
            String relative,
            String after,
            java.util.function.Function<String, io.agentscope.dataagent.dataset.TableMix> mixes) {
        if (after == null) return null;
        var compiled =
                io.agentscope.dataagent.dataset.DetailDeclaration.compile(
                        p.root(), relative, after);
        if (!compiled.ok())
            return "未写入：明细声明有问题，请修正后重写：\n- " + String.join("\n- ", compiled.errors());
        var d = compiled.declaration();
        // spec173: whatever the document calls it, summary rows next to detail rows are found by
        // value combinations; an existing declaration stays editable until a person switches it.
        var mix = mixes.apply(d.model());
        if (mix != null) mix = mix.without(d.fixed().keySet());
        if (mix != null && mix.isMixed() && !Files.isRegularFile(p.root().resolve(relative)))
            return "未写入："
                    + d.model()
                    + " 的同一列里既有汇总值又有明细："
                    + mix.describe()
                    + "。平台按维度组合表处理，请改写口径清单 calibers/<名称>.yml（表说明、time 与指标），不写明细声明；汇总值和条件列由平台填写。";
        Path existing = p.root().resolve(compiled.viewPath());
        if (Files.isRegularFile(existing)
                && !io.agentscope.dataagent.dataset.CaliberCompiler.isGeneratedPath(
                        p.root(), compiled.viewPath()))
            return "未写入：" + compiled.viewPath() + " 已是手工建设的资产，请在明细声明中另写 entry 避免同名。";
        for (var list : io.agentscope.dataagent.dataset.CaliberCompiler.compiledLists(p.root()))
            if (list.model().equalsIgnoreCase(d.model()))
                return "未写入：" + d.model() + " 已有口径清单，一张表不能同时是汇总指标表和对象统计表。";
        for (var other :
                io.agentscope.dataagent.dataset.DetailDeclaration.compiled(p.root()).entrySet())
            if (!other.getKey().equals(relative)
                    && (other.getValue().model().equalsIgnoreCase(d.model())
                            || other.getValue().entry().equalsIgnoreCase(d.entry())))
                return "未写入：" + other.getKey() + " 已声明了同一张表或同名的查询入口。";
        if (!p.chatTurn()
                && io.agentscope.dataagent.dataset.BusinessDocumentService.detailModels(
                                p.root(), List.of(d.model()))
                        .isEmpty())
            return "未写入：业务文档没有把 "
                    + d.model()
                    + " 声明为对象统计表（文档开头写“对象统计表：`表名`”）。表类型由人决定，请按口径清单格式写"
                    + " calibers/<名称>.yml，或在回复中提示用户在文档中声明。";
        return null;
    }

    /**
     * spec173: a new list of a mixed table gets its summary values and condition columns from the
     * platform. When that does not compile the list stays as written and the page offers the
     * switch.
     */
    private void mixFill(Project p, String relative) {
        if (!relative.startsWith(io.agentscope.dataagent.dataset.CaliberList.DIRECTORY + "/"))
            return;
        var list =
                io.agentscope.dataagent.dataset.CaliberList.parse(
                                relative, readQuietly(p.root().resolve(relative)))
                        .list();
        if (list == null) return;
        try {
            io.agentscope.dataagent.dataset.TableMixDraft.fill(
                    p.root(), relative, access.mix(p, list.model()));
        } catch (io.agentscope.dataagent.dataset.DatasetException e) {
            org.slf4j.LoggerFactory.getLogger(WrenProjectFilesystem.class)
                    .warn("Combination settings of {} not filled: {}", relative, e.getMessage());
        }
    }

    /** Regenerates caliber Views and Cubes (and detail entries) after a list changed. */
    private static void caliberSync(Project p, String relative) {
        if (relative.startsWith(io.agentscope.dataagent.dataset.CaliberList.DIRECTORY + "/")
                || relative.startsWith(
                        io.agentscope.dataagent.dataset.DimensionDictionary.DIRECTORY + "/")
                || io.agentscope.dataagent.dataset.DetailDeclaration.isPath(relative))
            io.agentscope.dataagent.dataset.CaliberCompiler.sync(p.root());
    }

    /** Annotates the draft diff with the turn's source and user (never blocks the write). */
    private static void recordChange(RuntimeContext context, Project p, String relative) {
        var purpose =
                context == null
                        ? null
                        : context.get(io.agentscope.dataagent.dataset.ModelingTurnPurpose.class);
        io.agentscope.dataagent.dataset.DraftChangeLog.record(
                p.root(),
                relative,
                purpose == null
                        ? io.agentscope.dataagent.dataset.ModelingTurnPurpose.CHAT
                        : purpose.value(),
                context == null ? p.ownerId() : context.getUserId());
    }

    @Override
    public WriteResult write(RuntimeContext context, String path, String content) {
        try {
            Project p = access.resolve(context);
            String invalid = yamlError(path, content);
            if (invalid != null) return WriteResult.fail(invalid);
            return access.locked(
                    p,
                    () -> {
                        String relative = checked(p, path, true);
                        String refused = coachGuard(p, relative);
                        if (refused == null) refused = rulesGuard(context, p, relative);
                        if (refused == null) refused = assetDateGuard(p, relative, content);
                        if (refused == null) refused = awaitingGuard(p, relative, content);
                        Path file = p.root().resolve(relative);
                        if (refused == null)
                            refused =
                                    modelColumnGuard(
                                            p.root(), relative, readQuietly(file), content);
                        if (refused == null)
                            refused =
                                    caliberGuard(
                                            context,
                                            p,
                                            relative,
                                            readQuietly(file),
                                            content,
                                            m -> access.mix(p, m));
                        if (refused == null)
                            refused = conditionGuard(p, relative, readQuietly(file), content);
                        if (refused == null && p.questionId() != null)
                            refused = questionTextGuard(p, readQuietly(file), content);
                        if (refused != null) return WriteResult.fail(refused);
                        WriteResult result;
                        if (Files.isRegularFile(file)) {
                            // Whole-file replacement of an existing project file: the native
                            // tool refuses it, but the path, permission and YAML checks above
                            // already apply and the review page shows the full diff (ADR0111).
                            try {
                                Files.writeString(file, content, StandardCharsets.UTF_8);
                                result = WriteResult.ok(relative);
                            } catch (java.io.IOException e) {
                                result = WriteResult.fail("写入文件失败：" + e.getMessage());
                            }
                        } else {
                            result = delegate(p).write(context, relative, content);
                        }
                        if (result.isSuccess()) {
                            mixFill(p, relative);
                            caliberSync(p, relative);
                            access.changed(p);
                            recordChange(context, p, relative);
                        }
                        return result;
                    });
        } catch (RuntimeException e) {
            return WriteResult.fail(e.getMessage());
        }
    }

    @Override
    public EditResult edit(
            RuntimeContext context, String path, String oldString, String newString, boolean all) {
        try {
            Project p = access.resolve(context);
            return access.locked(
                    p,
                    () -> {
                        String relative = checked(p, path, true);
                        String refused = coachGuard(p, relative);
                        if (refused == null) refused = rulesGuard(context, p, relative);
                        if (refused != null) return EditResult.fail(refused);
                        Path file = p.root().resolve(relative);
                        String original = readQuietly(file);
                        EditResult result =
                                delegate(p).edit(context, relative, oldString, newString, all);
                        if (!result.isSuccess()) return result;
                        String edited = readQuietly(file);
                        String invalid = yamlError(relative, edited);
                        if (invalid == null) invalid = assetDateGuard(p, relative, edited);
                        if (invalid == null) invalid = awaitingGuard(p, relative, edited);
                        if (invalid == null)
                            invalid = modelColumnGuard(p.root(), relative, original, edited);
                        if (invalid == null)
                            invalid =
                                    caliberGuard(
                                            context,
                                            p,
                                            relative,
                                            original,
                                            edited,
                                            m -> access.mix(p, m));
                        if (invalid == null)
                            invalid = conditionGuard(p, relative, original, edited);
                        if (invalid == null) invalid = questionTextGuard(p, original, edited);
                        if (invalid != null) {
                            // Restore the previous bytes so a broken edit never lands on disk.
                            try {
                                if (original != null)
                                    Files.writeString(file, original, StandardCharsets.UTF_8);
                            } catch (java.io.IOException restore) {
                                return EditResult.fail(
                                        invalid + "（恢复原文件失败：" + restore.getMessage() + "）");
                            }
                            return EditResult.fail(invalid);
                        }
                        caliberSync(p, relative);
                        access.changed(p);
                        recordChange(context, p, relative);
                        return result;
                    });
        } catch (RuntimeException e) {
            return EditResult.fail(e.getMessage());
        }
    }

    private static String readQuietly(Path file) {
        try {
            return Files.isRegularFile(file)
                    ? Files.readString(file, StandardCharsets.UTF_8)
                    : null;
        } catch (java.io.IOException e) {
            return null;
        }
    }

    private boolean readable(Project p, String path) {
        try {
            access.path(p, path, false);
            return true;
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    /** Searches only exposed roots so protected platform files are never read by the native search. */
    private List<String> searchRoots(Project p, String path) {
        String relative = checked(p, path, false);
        if (!relative.isBlank() && !relative.equals(".")) return List.of(relative);
        LsResult listed = delegate(p).ls(RuntimeContext.empty(), ".");
        if (!listed.isSuccess()) throw new IllegalArgumentException(listed.error());
        return listed.entries().stream()
                .filter(f -> readable(p, f.path()))
                .map(f -> checked(p, f.path(), false))
                .toList();
    }

    @Override
    public GrepResult grep(RuntimeContext context, String pattern, String path, String glob) {
        try {
            Project p = access.resolve(context);
            access.checkTree(p);
            List<GrepMatch> matches = new ArrayList<>();
            for (String root : searchRoots(p, path)) {
                GrepResult result = delegate(p).grep(context, pattern, root, glob);
                if (!result.isSuccess()) return result;
                matches.addAll(
                        result.matches().stream().filter(m -> readable(p, m.path())).toList());
            }
            return GrepResult.success(matches);
        } catch (RuntimeException e) {
            return GrepResult.fail(e.getMessage());
        }
    }

    @Override
    public GlobResult glob(RuntimeContext context, String pattern, String path) {
        try {
            Project p = access.resolve(context);
            access.checkTree(p);
            // Globbing reads metadata only. Filtering the native result preserves root files
            // and root-relative patterns without exposing protected platform entries.
            GlobResult result = delegate(p).glob(context, pattern, checked(p, path, false));
            if (!result.isSuccess()) return result;
            return GlobResult.success(
                    result.matches().stream().filter(f -> readable(p, f.path())).toList());
        } catch (RuntimeException e) {
            return GlobResult.fail(e.getMessage());
        }
    }

    public String preflight(RuntimeContext context, ToolUseBlock tool) {
        try {
            Project p = access.resolve(context);
            var r = preview(p, tool.getName(), tool.getInput());
            return r.ok() ? null : r.error();
        } catch (RuntimeException e) {
            return e.getMessage();
        }
    }

    public ModelingToolkit.PreviewResult preview(
            String owner, String group, String name, Map<String, Object> input) {
        return preview(access.resolve(owner, group), name, input);
    }

    private ModelingToolkit.PreviewResult preview(
            Project p, String name, Map<String, Object> input) {
        return access.locked(
                p,
                () -> {
                    try {
                        if (input == null || !(input.get("path") instanceof String path))
                            throw new IllegalArgumentException("缺少文件路径");
                        Path file = access.path(p, path, true);
                        String old =
                                Files.isRegularFile(file)
                                        ? Files.readString(file, StandardCharsets.UTF_8)
                                        : "";
                        String next;
                        if (name.equals("write_file")) {
                            // Existing files are replaced as a whole; the preview diff shows old
                            // and new content for approval.
                            if (Files.isDirectory(file))
                                throw new IllegalArgumentException("目标是目录，不能写入文件");
                            if (!(input.get("content") instanceof String content))
                                throw new IllegalArgumentException("缺少文件内容");
                            next = content;
                        } else if (name.equals("edit_file")) {
                            if (!Files.isRegularFile(file))
                                throw new IllegalArgumentException("待修改文件不存在");
                            if (!(input.get("old_string") instanceof String original)
                                    || original.isEmpty()
                                    || !(input.get("new_string") instanceof String replacement))
                                throw new IllegalArgumentException("缺少有效替换内容");
                            Object[] result =
                                    FilesystemUtils.performStringReplacement(
                                            old.replace("\r\n", "\n").replace("\r", "\n"),
                                            original.replace("\r\n", "\n").replace("\r", "\n"),
                                            replacement.replace("\r\n", "\n").replace("\r", "\n"),
                                            Boolean.TRUE.equals(input.get("replace_all")));
                            if (result.length == 1)
                                throw new IllegalArgumentException(String.valueOf(result[0]));
                            next = String.valueOf(result[0]);
                        } else if (name.equals("delete_file")) {
                            if (Files.isDirectory(file)) {
                                try (var entries = Files.list(file)) {
                                    if (entries.findAny().isPresent())
                                        throw new IllegalArgumentException("只允许删除文件或空目录，请先逐个撤回文件");
                                }
                            }
                            next = "";
                        } else
                            throw new IllegalArgumentException(
                                    "只支持通用 write_file / edit_file / delete_file");
                        if (!name.equals("delete_file")) {
                            String invalid = yamlError(path, next);
                            if (invalid != null) throw new IllegalArgumentException(invalid);
                        }
                        return new ModelingToolkit.PreviewResult(true, null, old, next);
                    } catch (Exception e) {
                        return new ModelingToolkit.PreviewResult(false, e.getMessage(), "", "");
                    }
                });
    }

    @Override
    public boolean exists(RuntimeContext c, String path) {
        try {
            Project p = access.resolve(c);
            return Files.exists(access.path(p, path, false));
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    @Override
    public WriteResult delete(RuntimeContext c, String path) {
        try {
            Project p = access.resolve(c);
            if (p.questionId() != null) return WriteResult.fail("本轮用于修正问题，不能删除题目");
            return access.locked(
                    p,
                    () -> {
                        try {
                            Path file = access.path(p, path, true);
                            if (Files.isDirectory(file)) {
                                try (var entries = Files.list(file)) {
                                    if (entries.findAny().isPresent())
                                        return WriteResult.fail("只允许删除文件或空目录");
                                }
                            }
                            String relative = checked(p, path, true);
                            String refused = coachGuard(p, relative);
                            if (refused == null) refused = rulesGuard(c, p, relative);
                            if (refused == null && Files.isRegularFile(file))
                                refused =
                                        caliberGuard(
                                                c, p, relative, readQuietly(file), null, m -> null);
                            if (refused != null) return WriteResult.fail(refused);
                            WriteResult result = delegate(p).delete(c, relative);
                            if (result.isSuccess()) {
                                caliberSync(p, relative);
                                access.changed(p);
                                recordChange(c, p, relative);
                            }
                            return result;
                        } catch (java.io.IOException e) {
                            return WriteResult.fail(e.getMessage());
                        }
                    });
        } catch (RuntimeException e) {
            return WriteResult.fail(e.getMessage());
        }
    }

    @io.agentscope.core.tool.Tool(
            name = "delete_file",
            description = "撤回当前授权草稿工程的文件或空目录，适用于官方检查失败后的修正；不能删除平台文件或递归删除目录。修改进入草稿，由用户发布前统一审阅。")
    public String deleteFile(
            RuntimeContext context,
            @io.agentscope.core.tool.ToolParam(name = "path", description = "当前工程相对文件或空目录路径")
                    String path) {
        WriteResult result = delete(context, path);
        return result.isSuccess() ? "已撤回工程文件：" + path : "error: " + result.error();
    }

    @Override
    public WriteResult move(RuntimeContext c, String from, String to) {
        return WriteResult.fail("工程移动未开放");
    }

    @Override
    public List<FileUploadResponse> uploadFiles(
            RuntimeContext c, List<Map.Entry<String, byte[]>> files) {
        throw new UnsupportedOperationException("请使用平台上传入口");
    }

    @Override
    public List<FileDownloadResponse> downloadFiles(RuntimeContext c, List<String> paths) {
        throw new UnsupportedOperationException("请使用 read_file");
    }
}
