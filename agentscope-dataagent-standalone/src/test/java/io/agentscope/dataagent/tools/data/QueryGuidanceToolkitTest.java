package io.agentscope.dataagent.tools.data;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.dataagent.dataset.DatasetGroupService;
import io.agentscope.dataagent.dataset.KnowledgeBaseAccessService;
import io.agentscope.dataagent.dataset.WrenQueryAccess;
import io.agentscope.dataagent.web.persistence.jpa.DatasetGroupEntity;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class QueryGuidanceToolkitTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void suggestDashboardCarriesSelectedKnowledgeBaseAndHighlights() throws Exception {
        WrenQueryAccess access = mock(WrenQueryAccess.class);
        DatasetGroupService groups = mock(DatasetGroupService.class);
        RuntimeContext ctx = mock(RuntimeContext.class);
        DatasetGroupEntity group = new DatasetGroupEntity("kb-1", "owner", "总部常规分析", "会员分析");
        when(access.visible(ctx)).thenReturn(List.of(group));

        QueryGuidanceToolkit toolkit = new QueryGuidanceToolkit(access, groups);
        String raw =
                toolkit.suggestDashboard(
                        ctx,
                        "会员经营分析大屏",
                        "围绕会员规模、活跃趋势与分渠道结构制作数据分析大屏",
                        List.of("核心会员规模概览", "日活趋势对比", "分渠道明细排行"));

        JsonNode json = JSON.readTree(raw);
        assertThat(json.path("type").asText()).isEqualTo("dashboard_handoff");
        assertThat(json.path("groupId").asText()).isEqualTo("kb-1");
        assertThat(json.path("groupName").asText()).isEqualTo("总部常规分析");
        assertThat(json.path("title").asText()).isEqualTo("会员经营分析大屏");
        assertThat(json.path("prompt").asText()).contains("数据分析大屏");
        assertThat(json.path("highlights")).hasSize(3);
    }

    @Test
    void suggestModelingUpdateDistinguishesManagerAndQueryRolesAndKbMode() throws Exception {
        WrenQueryAccess access = mock(WrenQueryAccess.class);
        DatasetGroupService groups = mock(DatasetGroupService.class);
        DatasetGroupEntity caliberKb = new DatasetGroupEntity("kb-cal", "owner", "总部常规分析", null);
        caliberKb.setKnowledgeMode(DatasetGroupEntity.MODE_CALIBER);

        RuntimeContext managerCtx = mock(RuntimeContext.class);
        when(managerCtx.getUserId()).thenReturn("manager");
        when(access.visible(managerCtx)).thenReturn(List.of(caliberKb));
        when(groups.deletionPending("kb-cal")).thenReturn(false);
        when(groups.roles("manager", List.of(caliberKb)))
                .thenReturn(Map.of("kb-cal", KnowledgeBaseAccessService.Role.MANAGE));

        QueryGuidanceToolkit toolkit = new QueryGuidanceToolkit(access, groups);
        assertThat(toolkit.suggestModelingUpdate(managerCtx)).contains("尚无证据");
        WrenScopedMcpClient client = mock(WrenScopedMcpClient.class);
        when(managerCtx.get(WrenScopedMcpClient.class)).thenReturn(client);
        when(client.maintenanceEvidence("kb-cal")).thenReturn("本轮查到「省侧渠道」，发布口径尚未登记。");
        JsonNode managerCard = JSON.readTree(toolkit.suggestModelingUpdate(managerCtx));
        assertThat(managerCard.path("type").asText()).isEqualTo("modeling_handoff");
        assertThat(managerCard.path("kbMode").asText()).isEqualTo("CALIBER");
        assertThat(managerCard.path("canManage").asBoolean()).isTrue();
        // Caliber KBs always route semantic updates to calibers.
        assertThat(managerCard.path("target").asText()).isEqualTo("calibers");
        assertThat(managerCard.path("issueSummary").asText()).contains("省侧渠道");

        RuntimeContext viewerCtx = mock(RuntimeContext.class);
        when(viewerCtx.getUserId()).thenReturn("viewer");
        when(access.visible(viewerCtx)).thenReturn(List.of(caliberKb));
        when(groups.roles("viewer", List.of(caliberKb)))
                .thenReturn(Map.of("kb-cal", KnowledgeBaseAccessService.Role.QUERY));
        when(viewerCtx.get(WrenScopedMcpClient.class)).thenReturn(client);

        JsonNode viewerCard = JSON.readTree(toolkit.suggestModelingUpdate(viewerCtx));
        assertThat(viewerCard.path("canManage").asBoolean()).isFalse();
        assertThat(viewerCard.path("message").asText()).contains("知识库管理员");
    }
}
