package io.agentscope.dataagent.tools.data;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.dataagent.dataset.DashboardService;
import io.agentscope.dataagent.dataset.DashboardTurn;
import io.agentscope.dataagent.dataset.DatasetException;
import io.agentscope.dataagent.dataset.FactQueryWindowPolicy;
import io.agentscope.dataagent.dataset.WrenQueryAccess;
import io.agentscope.dataagent.runtime.wren.WrenQueryGateway;
import java.util.Map;
import org.springframework.stereotype.Service;

/** Live preview bridge to the same official MCP and SQL gates used by question answering. */
@Service
public class DashboardQueryService {
    private final DashboardService dashboards;
    private final WrenQueryAccess access;
    private final WrenQueryGateway gateway;
    private final FactQueryWindowPolicy windows;

    public DashboardQueryService(
            DashboardService dashboards,
            WrenQueryAccess access,
            WrenQueryGateway gateway,
            FactQueryWindowPolicy windows) {
        this.dashboards = dashboards;
        this.access = access;
        this.gateway = gateway;
        this.windows = windows;
    }

    public String query(String user, String id, boolean draft, String revision, String sql) {
        return execute(user, id, draft, revision, sql, null);
    }

    public String sample(RuntimeContext context, String sql) {
        var view =
                dashboards.withWorkspace(
                        context, w -> dashboards.get(context.getUserId(), w.asset().id(), true));
        return execute(
                context.getUserId(),
                view.id(),
                true,
                view.revision(),
                sql,
                context.get(DashboardTurn.class));
    }

    private static final ObjectMapper JSON = new ObjectMapper();

    public static JsonNode normalize(String result, boolean sample) {
        try {
            JsonNode json = JSON.readTree(result);
            if (json == null
                    || !json.isObject()
                    || !json.path("rows").isArray()
                    || !json.path("columns").isArray())
                throw new DatasetException("Wren未返回表格数据，请修改查询后重试", 502);
            if (!sample && json.path("truncated").asBoolean(false))
                throw new DatasetException("结果超过1000行，请聚合或缩小筛选范围，不能显示不完整统计", 422);
            // Official MCP versions return object rows or positional rows. The live
            // bridge promises positional rows so generated pages need no version branch.
            var normalized = ((com.fasterxml.jackson.databind.node.ObjectNode) json).deepCopy();
            var rows = JSON.createArrayNode();
            for (JsonNode row : json.path("rows")) {
                if (sample && rows.size() >= 5) break;
                if (row.isArray()) rows.add(row);
                else if (row.isObject()) {
                    var values = JSON.createArrayNode();
                    for (JsonNode column : json.path("columns")) {
                        String name =
                                column.isTextual() ? column.asText() : column.path("name").asText();
                        if (!row.has(name)) throw new DatasetException("查询结果的列与数据不匹配", 502);
                        values.add(row.get(name));
                    }
                    rows.add(values);
                } else throw new DatasetException("查询返回了不支持的数据格式", 502);
            }
            normalized.set("rows", rows);

            if (sample)
                return JSON.createObjectNode()
                        .put("sample", true)
                        .setAll(Map.of("columns", json.get("columns"), "rows", rows));
            return normalized;
        } catch (java.io.IOException e) {
            throw new DatasetException("查询未返回有效的表格", 502);
        }
    }

    private String execute(
            String user,
            String id,
            boolean draft,
            String revision,
            String sql,
            DashboardTurn turn) {
        if (sql == null || sql.isBlank() || sql.length() > 20000)
            throw new DatasetException("查询SQL无效或过长", 400);
        String group = dashboards.queryGroup(user, id, draft, revision);
        var context = DashboardService.context(user, group);
        OfficialWrenToolkit.requireReadOnly(sql);
        access.resolve(context, group);
        windows.requireAllowed(context, group, sql, "run_sql");
        if (turn != null)
            return turn.sample(
                    sql,
                    () ->
                            normalize(call(user, id, draft, revision, sql, group, true), true)
                                    .toString());
        return call(user, id, draft, revision, sql, group, false);
    }

    private String call(
            String user,
            String id,
            boolean draft,
            String revision,
            String sql,
            String group,
            boolean sample) {
        var context = DashboardService.context(user, group);
        var result =
                gateway.callAuthorized(
                        group,
                        "run_sql",
                        Map.of("sql", sql, "limit", sample ? 5 : 1000),
                        () -> {
                            dashboards.queryGroup(user, id, draft, revision);
                            if (sample)
                                dashboards.requireCurrentModel(
                                        user, dashboards.requireDraft(user, id));
                            access.resolve(context, group);
                        });
        if (!result.ok()) throw new DatasetException("看板查询失败：" + result.payload(), 422);
        return result.payload();
    }
}
