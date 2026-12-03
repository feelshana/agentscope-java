package io.agentscope.dataagent.tools.data;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;
import io.agentscope.dataagent.dataset.DatasetException;
import io.agentscope.dataagent.dataset.DatasetGroupService;
import io.agentscope.dataagent.dataset.KnowledgeBaseAccessService;
import io.agentscope.dataagent.dataset.WrenQueryAccess;
import io.agentscope.dataagent.web.persistence.jpa.DatasetGroupEntity;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * spec155: read-only navigation and semantic maintenance handoff cards for {@code data-agent}.
 * Renders structured interactive cards in the chat panel instead of fabricating UI menu paths or
 * assembling multi-SQL text pseudo-dashboards.
 */
public final class QueryGuidanceToolkit {

    public static final String SUGGEST_DASHBOARD = "suggest_dashboard";
    public static final String SUGGEST_MODELING_UPDATE = "suggest_modeling_update";
    public static final String CHECK_QUERY_DIMENSION = "check_query_dimension";

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int MAX_TITLE = 60;
    private static final int MAX_PROMPT = 1000;
    private static final int MAX_SUMMARY = 400;
    private static final int MAX_HIGHLIGHTS = 4;

    private final WrenQueryAccess queryAccess;
    private final DatasetGroupService datasetGroupService;

    public QueryGuidanceToolkit(
            WrenQueryAccess queryAccess, DatasetGroupService datasetGroupService) {
        this.queryAccess = queryAccess;
        this.datasetGroupService = datasetGroupService;
    }

    @Tool(
            name = SUGGEST_DASHBOARD,
            description =
                    """
                    当用户在问数对话中明确要求搭建整套数据分析大屏、仪表盘、监控看板或多图表看板页面时调用，\
                    由页面向用户展示「前往创建仪表盘」卡片（自动预选当前知识库并带入需求）。\
                    仅针对整页看板或大屏需求使用；单张图表（如折线图、柱状图、饼图）不要调用本工具，照常在对话内绘图。\
                    调用后用 1～2 句说明可在独立仪表盘工作台一键生成整页看板并结束本轮回复，不要执行多条 SQL 拼凑文字版看板。\
                    """)
    public String suggestDashboard(
            RuntimeContext context,
            @ToolParam(name = "title", description = "建议的仪表盘中文名称，简洁直观，不超过 30 字，如 咪咕视频会员经营看板")
                    String title,
            @ToolParam(name = "prompt", description = "带入仪表盘工作台的完整看板搭建需求（保留用户关注的核心指标、维度或业务主题）")
                    String prompt,
            @ToolParam(
                            name = "highlights",
                            description = "建议看板涵盖的 2～4 个核心板块简述（可选）",
                            required = false)
                    List<String> highlights) {
        DatasetGroupEntity group = selectedGroup(context);
        String defaultTitle =
                group != null && group.getName() != null && !group.getName().isBlank()
                        ? group.getName() + "分析看板"
                        : "数据分析看板";
        String cleanTitle = cap(blankTo(title, defaultTitle), MAX_TITLE);
        String cleanPrompt = cap(blankTo(prompt, cleanTitle), MAX_PROMPT);
        List<String> cleanHighlights =
                highlights == null
                        ? List.of()
                        : highlights.stream()
                                .filter(s -> s != null && !s.isBlank())
                                .map(s -> cap(s.strip(), 80))
                                .limit(MAX_HIGHLIGHTS)
                                .toList();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("type", "dashboard_handoff");
        if (group != null) {
            out.put("groupId", group.getId());
            out.put("groupName", group.getName());
        }
        out.put("title", cleanTitle);
        out.put("prompt", cleanPrompt);
        if (!cleanHighlights.isEmpty()) out.put("highlights", cleanHighlights);
        out.put(
                "message",
                "已向用户展示「前往创建仪表盘」引导卡片。请用 1～2 句说明仪表盘工作台支持整页多图联动生成，点击卡片即可带入当前知识库与需求，然后结束回复，不要执行多条 SQL"
                        + " 拼凑文字版看板。");
        return toJson(out);
    }

    @Tool(
            name = CHECK_QUERY_DIMENSION,
            description =
                    "本轮问数筛选无记录或明确取值未登记时，核查原查询中一个范围维度的实际取值。平台固定原账期、指标及其他条件，至多核查一次。仅用于核查，不替用户改变口径。")
    public Mono<String> checkQueryDimension(
            RuntimeContext context,
            @ToolParam(name = "dimension", description = "原查询中需要核查的范围字段或维度名") String dimension) {
        return Mono.fromCallable(
                        () -> {
                            var client =
                                    context == null ? null : context.get(WrenScopedMcpClient.class);
                            return client == null
                                    ? "本轮没有可核查的知识库查询。"
                                    : client.checkDimension(dimension);
                        })
                .subscribeOn(Schedulers.boundedElastic())
                .onErrorResume(DatasetException.class, e -> Mono.just(e.getMessage()))
                .onErrorReturn("范围取值核查未完成，当前无法确定原因。");
    }

    @Tool(
            name = SUGGEST_MODELING_UPDATE,
            description =
                    """
                    用户明确要查询的口径已由本轮发布清单校验确认缺失，或 check_query_dimension 返回 configuration_gap_confirmed=true 时调用。\
                    平台按实际证据出卡。取值歧义先澄清，空结果、数据覆盖不足、日期缺失、权限或查询失败都不构成配置缺口。\
                    有卡片时按返回证据说明差异；无证据时说明核查结果或限制。\
                    """)
    public String suggestModelingUpdate(RuntimeContext context) {
        DatasetGroupEntity group = selectedGroup(context);
        if (group == null) {
            return "error: 当前对话未选择知识库，无法生成口径与规则维护引导。";
        }
        var client = context.get(WrenScopedMcpClient.class);
        String evidence;
        try {
            evidence = client == null ? null : client.maintenanceEvidence(group.getId());
        } catch (DatasetException e) {
            evidence = null;
        }
        if (evidence == null) return "本轮尚无证据确认口径配置缺口。请根据实际查询结果说明情况，不引导修改口径。";
        String summary = cap(evidence, MAX_SUMMARY);
        String userId = context == null ? null : context.getUserId();
        boolean canManage = canManage(userId, group);
        boolean caliberMode = group.isCaliberMode();
        String resolvedTarget = caliberMode ? "calibers" : "rules";
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("type", "modeling_handoff");
        out.put("groupId", group.getId());
        out.put("groupName", group.getName());
        out.put(
                "kbMode",
                caliberMode ? DatasetGroupEntity.MODE_CALIBER : DatasetGroupEntity.MODE_NORMAL);
        out.put("canManage", canManage);
        out.put("target", resolvedTarget);
        out.put("issueSummary", summary);
        out.put(
                "message",
                canManage
                        ? "已向用户展示口径/规则维护引导卡片（当前用户具备管理权限，卡片已提供直达修改页与「建模对话」的按钮）。请用 1～2"
                                + " 句说明具体差异原因，不要自行编造页面路径，然后结束回复。"
                        : "已向用户展示口径反馈卡片（当前用户仅具问数权限，卡片已提供一键复制诊断说明发给知识库管理员的按钮）。请用 1～2"
                                + " 句说明当前知识库尚未登记该口径或取值、需由知识库管理员补充发布后再查询，不要引导用户自行进入建模页。");
        return toJson(out);
    }

    private DatasetGroupEntity selectedGroup(RuntimeContext context) {
        if (queryAccess == null || context == null) return null;
        try {
            List<DatasetGroupEntity> visible = queryAccess.visible(context);
            return visible == null || visible.isEmpty() ? null : visible.get(0);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private boolean canManage(String userId, DatasetGroupEntity group) {
        if (datasetGroupService == null || userId == null || userId.isBlank() || group == null)
            return false;
        try {
            if (datasetGroupService.deletionPending(group.getId())) return false;
            return datasetGroupService.roles(userId, List.of(group)).get(group.getId())
                    == KnowledgeBaseAccessService.Role.MANAGE;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static String blankTo(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value.strip();
    }

    private static String cap(String value, int max) {
        if (value == null) return "";
        return value.length() <= max ? value : value.substring(0, max);
    }

    private static String toJson(Map<String, Object> payload) {
        try {
            return JSON.writeValueAsString(payload);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize guidance payload", e);
        }
    }
}
