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

import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardService;
import io.agentscope.dataagent.dataset.dataease.DataEaseOutlineService;
import io.agentscope.dataagent.runtime.DataAgentBootstrap;
import jakarta.annotation.PostConstruct;
import org.springframework.stereotype.Component;

/** Leaves the DataEase assistant with only its own tools: no files, shell, web or Wren. */
@Component
public class DataEaseDashboardToolkitRegistrar {
    private final DataAgentBootstrap bootstrap;
    private final DataEaseDashboardService dashboards;
    private final DataEaseOutlineService outlines;
    private final ObjectMapper json;

    public DataEaseDashboardToolkitRegistrar(
            DataAgentBootstrap bootstrap,
            DataEaseDashboardService dashboards,
            DataEaseOutlineService outlines,
            ObjectMapper json) {
        this.bootstrap = bootstrap;
        this.dashboards = dashboards;
        this.outlines = outlines;
        this.json = json;
    }

    @PostConstruct
    public void register() {
        var agent = bootstrap.agents().get(DataEaseDashboardService.AGENT_ID);
        if (agent == null) throw new IllegalStateException("DataEase 仪表盘Agent未装配");
        var toolkit = agent.getDelegate().getToolkit();
        new java.util.ArrayList<>(toolkit.getToolNames()).forEach(toolkit::removeTool);
        toolkit.registerTool(new DataEaseDashboardToolkit(dashboards, outlines, json));
    }
}
