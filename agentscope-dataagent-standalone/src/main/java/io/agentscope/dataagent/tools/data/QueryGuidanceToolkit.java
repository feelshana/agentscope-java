package io.agentscope.dataagent.tools.data;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;
import io.agentscope.dataagent.dataset.DatasetGroupService;
import io.agentscope.dataagent.dataset.KnowledgeBaseAccessService;
import io.agentscope.dataagent.dataset.WrenQueryAccess;
import io.agentscope.dataagent.web.persistence.jpa.DatasetGroupEntity;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * spec155: read-only navigation and semantic maintenance handoff cards for {@code data-agent}.
 * Renders structured interactive cards in the chat panel instead of fabricating UI menu paths or
 * assembling multi-SQL text pseudo-dashboards.
 */
public final class QueryGuidanceToolkit {

    public static final String SUGGEST_DASHBOARD = "suggest_dashboard";
    public static final String SUGGEST_MODELING_UPDATE = "suggest_modeling_update";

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
            name = SUGGEST_MODELING_UPDATE,
            description =
                    """
                    当问数遇到当前知识库的口径定义缺失、范围维度取值未登记、登记取值存在错别字（如口径登记值与用户说法不一致）\
                    或业务规则待补充，需要维护知识库的「口径」或「业务规则」才能准确回答时调用，由页面按当前用户权限展示对应的修改入口或管理员反馈卡片。\
                    普通查无数据（如某日期确实无记录）、缺少日期条件或 SQL 语法错误不要调用。\
                    调用后用 1～2 句如实说明差异原因即可，禁止自行编造前端菜单路径或按钮名称。\
                    """)
    public String suggestModelingUpdate(
            RuntimeContext context,
            @ToolParam(
                            name = "issue_summary",
                            description = "用一两句业务语言概括需要核对或补充的口径/规则问题，如：渠道范围目前仅登记了「省测渠道」，尚未登记「省侧渠道」")
                    String issueSummary,
            @ToolParam(
                            name = "target",
                            description = "建议维护的对象：calibers（口径/范围取值）或 rules（业务规则/字段说明），不确定可省略",
                            required = false)
                    String target) {
        DatasetGroupEntity group = selectedGroup(context);
        if (group == null) {
            return "error: 当前对话未选择知识库，无法生成口径与规则维护引导。";
        }
        String summary = cap(blankTo(issueSummary, "当前知识库的口径或业务规则需补充核对后再查询"), MAX_SUMMARY);
        String userId = context == null ? null : context.getUserId();
        boolean canManage = canManage(userId, group);
        boolean caliberMode = group.isCaliberMode();
        String resolvedTarget =
                caliberMode
                        ? "calibers"
                        : ("calibers".equalsIgnoreCase(target == null ? "" : target.strip())
                                ? "calibers"
                                : "rules");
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
