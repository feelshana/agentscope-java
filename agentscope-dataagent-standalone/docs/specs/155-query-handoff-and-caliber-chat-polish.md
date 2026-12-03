# spec155：问数场景引导卡片、建模对话入口外露与口径对话协同

状态：本地实现、前后端单测构建与「总部常规分析」全链路实测通过，待用户体验，2026-12-02。

## 规则与验收

1. **大屏/仪表盘需求分流与带上下文创建**：用户在问数对话中明确提出搭建数据分析大屏、仪表盘或监控看板需求时，`data-agent` 不再在聊天区用多段 SQL + Markdown 拼凑文字版“伪大屏”，而是调用只读引导工具 `suggest_dashboard`，以 1～2 句说明引导至独立「仪表盘」工作台，并在回答区渲染交互式卡片。点击主按钮「前往创建仪表盘」跳转 `/dashboards?create=1&groupId=...&title=...&prompt=...`，自动展开创建弹窗、预选当前知识库与建议标题，创建成功后自动将生成需求预填进仪表盘工作台输入框；单张图表请求（如折线图、柱状图）继续在问数对话内直接绘制。
2. **口径/规则缺失或不一致时的权限感知引导**：当 `data-agent` 遇到维度取值未登记、口径缺失或语义规则与库内真实数据不一致导致门禁拦截或查无数据时，调用 `suggest_modeling_update` 输出结构化诊断引导卡片，禁止编造不存在的前端菜单路径：
   - 当前用户对该知识库具备 `MANAGE` 权限（库管理员/创建人/全局管理员）时，按知识库模式（`CALIBER` / `NORMAL`）提供精准新标签页深链（口径库「前往『口径』核对修改 ↗」、普通库「前往『业务规则』修改 ↗」）及「打开建模对话 ↗」。
   - 当前用户仅具备 `QUERY` 权限时，不展示无权编辑的建模入口，改为提示由知识库管理员维护口径并提供「复制问题说明」一键复制（含知识库名、原问题与诊断摘要）。
3. **「建模对话」与口径管理入口外露**：
   - 知识库工作区顶栏（`DatasetGroupPage`）在用户有 `MANAGE` 权限且已有数据集文件时，于「概览」「数据集」「成员与权限」「设置」各页签均常驻展示「建模对话」按钮，一键切入建模对话视图；进入 `/modeling` 页签后沿用工作台自身切换条，避免重复渲染。
   - 问数页右侧知识库侧栏（`KnowledgeDataPanel`）在当前用户有 `MANAGE` 权限且知识库未处于待删除状态时，在「查看数据集 ↗」旁新增「管理口径 ↗」（口径库）或「去建模 ↗」（普通库）快捷入口。
4. **口径清单维度语义增强与自由对话改口径**：
   - `calibers/<model>.yml` 的 `scenario.scope` 维度项支持可选 `description`（业务含义说明）与 `synonyms`（业务常见说法列表），通过 `CaliberList` schema 校验。
   - `CaliberCompiler` 编译生成的 Cube 维度描述与 `knowledge/rules/calibers.md` 同时包含 `scenario.description` 及 `scope` 的说明与常见说法，确保 `get_instructions` 能将业务俗称（如“省侧发展 = 渠道取值为省侧渠道”）传递给 `data-agent`。
   - `ModelingTurnRules` 明确在自由建模对话中，用户补充维度值含义、指出错别字（如“省测”改“省侧”）或增补口径时，无需先在口径页点击单行修改按钮，`modeling-agent` 直接更新对应 `calibers/<model>.yml` 并引导用户在口径页核对验证后发布。

## 影响面及验证

涉及 `tools/data/`（`QueryGuidanceToolkit`、`DataToolkitRegistrar`、`CaliberQueryGate`）、`dataset/caliber/`（`CaliberList`、`CaliberCompiler`）、`dataset/wren/`（`ModelingTurnRules`）、`web/config/DataAgentConfig` 及前端 `ChatPanel`、`DashboardLibrary`、`DashboardsPage`、`DatasetGroupPage`、`KnowledgeDataPanel`。无数据库 DDL 变更。通过前后端单测、静态构建、架构与文档门禁及本地知识库「对话改口径 → 核对验证 → 发布 → 问数出数」全链路实测验收，并同步 [ARCHITECTURE_zh.md](../../ARCHITECTURE_zh.md)。
