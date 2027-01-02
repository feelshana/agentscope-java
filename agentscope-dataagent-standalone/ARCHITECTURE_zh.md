
# agentscope-dataagent 架构与流程详解

> 本文档面向开发者与 AI 编码助手，基于当前代码实际实现梳理（非上游 agentscope 示例的原始版本）。
> 核心流程：**通过 Wren 进行语义建模 + 问数**——数据集组即 wren project，表结构变化只自动准备
> 基础模型草稿；建模助手（modeling-agent）经对话完善关系/模型口径/明细视图/业务规则后发布；问数助手（data-agent）
> 在已发布语义模型上按调用作用域注册官方 MCP 工具（如 `run_sql`、`recall_queries`），
> 配合 `run_python` / `render_chart` 做结果分析与展示。知识图谱构建链路已停用（见第 6 章）。
> 引用代码位置时使用「类名 + 方法名」锚点，不引用行号（行号会漂移，类名可由 SearchSymbol 定位）。

---

## 目录

1. [项目定位与分层架构](#1-项目定位与分层架构)
2. [启动装配流程](#2-启动装配流程)
3. [主流程：Wren 语义建模与问数](#3-主流程wren-语义建模与问数)
4. [问数工具链（官方 Wren MCP + Python/图表）](#4-问数工具链)
5. [数据集与知识库](#5-数据集与知识库)
6. [知识图谱（已停用）](#6-知识图谱已停用)
7. [会话管理与沙箱](#7-会话管理与沙箱)
8. [共享层](#8-共享层)
9. [通道与主动外发](#9-通道与主动外发)
10. [认证、权限、审计与用量](#10-认证权限审计与用量)
11. [前端结构](#11-前端结构)
12. [配置与启动](#12-配置与启动)
13. [关键类与文件索引](#13-关键类与文件索引)
14. [建模与问数的当前运行约束](#14-建模与问数的当前运行约束)

---

## 1. 项目定位与分层架构

dataagent 为每位数据分析师提供专属的数据 Agent，核心流程是**通过 Wren 进行语义建模 + 问数**：
上传 Excel/CSV 或关联外部数据库表即自动准备基础模型草稿（MDL，5.6），经人显式发布后才能问数；建模助手
（modeling-agent）经对话完善关系/模型口径/明细视图/业务规则后发布（3.2）；问数助手（data-agent）
在已发布语义模型上作答（3.1）。知识库（Knowledge Base）承载口径文档、表关系说明与语义术语；
知识图谱构建已停用（第 6 章）。

```
┌─────────────────────────────────────────────────────────────────────┐
│  Web 业务层（本模块 web/ 包）                                        │
│  ChatController / JWT认证 / ACL权限 / 数据集·知识库·语义建模 API /    │
│  ToolEventBus(SSE) / 审计 / 用量 / AgentCatalog(内置agent目录)        │
├─────────────────────────────────────────────────────────────────────┤
│  Agent 工具层（tools/data/ 包）                                    │
│  WrenScopedMcpClient(受限官方 MCP) + 原生文件工具                  │
│  OfficialWrenToolkit(建模) + DataAgentToolkit(render_chart)          │
│  RunPythonTool(run_python)                                           │
├─────────────────────────────────────────────────────────────────────┤
│  数据资产层（dataset/ 包）                                           │
│  DatasetService(上传导入·外部表关联) / MdlSuggestionService(LLM关系建议)│
│  MdlPublishService·MdlSeeder(MDL草稿与发布链) / SchemaGenerationService │
├─────────────────────────────────────────────────────────────────────┤
│  Runtime 层（runtime/ 包，复用 agentscope-harness/core）             │
│  DataAgentBootstrap / HarnessGateway(沙箱注入+并发门) /              │
│  SessionAgentManager / WebhookChannel / OutboundTool                 │
├─────────────────────────────────────────────────────────────────────┤
│  Agent 核心层（agentscope-core/harness 框架，跨模块复用）            │
│  ReActAgent(reasoning↔acting) / HarnessAgent / SandboxManager        │
├─────────────────────────────────────────────────────────────────────┤
│  基础设施层                                                          │
│  MySQL(数据集物理表 ds_*) / H2或MySQL(平台元数据 JPA) /              │
│  Docker沙箱(run_python) / Redis(可选分布式会话) / Git·Nacos(技能市场) │
└─────────────────────────────────────────────────────────────────────┘
```

**设计哲学**：业务层只写 Web API + 数据工具 + 数据资产服务；ReAct 循环、沙箱生命周期、
会话路由全部复用 harness/core 框架，禁止在业务层重复实现。

**多租户模型**：数据资产保留 `ownerId` 归属；数据集组织为「知识库（DatasetGroup）→ 数据集（Dataset）→ 物理表」三级。
知识库通过 QUERY/MANAGE 显式共享，创建者与全局管理员天然管理；`DatasetScope` 注入请求用户和本轮授权范围，库 owner 仅用于资源路径。私有会话、沙箱、附件与反馈不随知识库共享扩大，见 ADR 0077。

---

当前web还承载持久化与公共会话/沙箱能力，四根包存在双向引用；允许方向、历史类对及聊天/发布/导入/撤权/删除边界见[模块依赖契约](docs/reference/architecture-boundaries.md)（ADR0144）。`ArchitectureDependencyTest`按生产字节码阻止新增下层→HTTP/装配依赖及JPA数据叶节点反向依赖。通用`ExecutionTimingMiddleware`已归runtime.observability，上下文关联键归runtime.context；日志与SSE键值不变。

spec133将发布入口归MdlPublicationController，聊天选库/Inbound准备归ChatTurnPreparation；发布快照/恢复归MdlPublicationStore，纯平台清单投影归MdlManifestRenderer。单数据集删除由DatasetDeletionCleanup在平台提交后清理物理表，文件意图支持失败/重启重试。运行会话范围和转录解析归runtime.session。具体契约、故障矩阵及单进程限制见[工程验收](docs/test-reports/20261112-architecture-six-stage-acceptance.md)。

## 2. 启动装配流程

> 当前主 Agent 装配以 ADR 0069 为准：建模与问数均挂载同版本官方 Wren 技能；问数按 RuntimeContext 创建作用域 Toolkit，并通过 AgentScope 原生 MCP 注册当前授权 project 的官方工具。下述非主 data-agent 的平台能力继续保留。

### 2.1 入口

- `web/DataAgentApp.java` — `@SpringBootApplication(scanBasePackages = "io.agentscope.dataagent")`，仅启动类，无装配逻辑。
- `web/config/DataAgentConfig.java` — 全部 Spring 装配的核心。

### 2.2 模型装配与管理员选择

`DataAgentConfig` 中：

1. 容器中已存在 `Model` Bean（其他配置类提供）→ 直接使用；
2. `dataagent.openai.api-key` 非空 → 创建 `OpenAIChatModel`（任意 OpenAI 兼容端点：DeepSeek/vLLM/one-api/DashScope 兼容模式），默认关闭 thinking；
3. 否则 `dataagent.dashscope.api-key` 非空 → 创建 `DashScopeChatModel`；
4. 都没有 → 应用照常启动，但聊天端点返回「未配置模型」错误（`ChatController.NO_MODEL_MESSAGE`）。

上述顺序决定启动配置源。`ManagedModelFactory` 支持 OpenAI 兼容、DeepSeek 和 DashScope 连接；全局管理员通过 `AdminModelServiceController` 保存、测试并手动激活连接，普通用户不可访问。`ModelServiceRegistry` 将加密配置与激活版本存平台库，`SwitchingModel#onAgent` 为每轮固定快照；窗口检查等独立订阅经 `SwitchingModel#forCall` 复用该轮快照，新轮次或独立后台任务读取最新激活服务。没有故障自动切公网，失败不静默改用启动配置。

注意：Model 注入采用 `@Bean` 方法参数注入（非字段 `@Autowired`），避免与本类中 Model Bean 定义的循环依赖。

### 2.3 DataAgentBootstrap 装配

`DataAgentConfig#builderBootstrap(...)` 执行：

```
1. resolveCwd()                → dataagent.workspace，缺省为 JVM 工作目录
2. ensureAgentscopeConfig()    → ~/.agentscope/dataagent/agentscope.json 不存在则生成默认配置，
                                 并调用 WorkspaceScaffolder 生成私有层工作区种子
                                 （AGENTS.md=系统提示词、tools.json、skills/、subagents/、memory/）
3. builder.model(model)
4. builder.configureAllAgents((agentId, b) -> { ... })
                                 ← 对【每个】HarnessAgent 生效的横切配置（agent-id 感知：
                                   免沙箱 agent 走豁免分支，见 7.3）：
   - middleware: ToolNotificationMiddleware（工具事件 → ToolEventBus → SSE）
   - middleware: ModelingHitlMiddleware（仅 `modeling-agent` 安装；工程文件写入直接进入草稿、
     不再暂停确认（ADR0111），只对遗留写工具发出原生确认事件；普通问数 Agent 和读取工具不受影响）
   - middleware: DebugLoggingMiddleware（把消息写成人工可读转录：每条记录
     只有 role / type / text 三个字段；同一 session 内按消息 id 去重，因此整份文件是一条
     线性对话而不是每轮重放的历史；工具入参按 `key: value` 逐行展开（SQL 保留换行），
     工具结果反转义为真实文本，图片/音视频等媒体块只留占位符。转录 logger 按 agent 注入：
     默认 `logs/LLM.log`（LLM_DEBUG）；建模助手 modeling-agent 走独立文件
     `logs/LLM-modeling.log`（LLM_MODELING_DEBUG），建模会话与问数流量分开成两份文件。
     不经中间件链的直调 LLM 由 AgentDraftService#callModelBlocking 自己以同一结构转录：
     语义建模 AI 建议 → logs/LLM-modeling.log，agent 草稿 → logs/LLM.log）
   - middleware: 主 data-agent 使用 WrenQueryContextMiddleware 注入本轮授权发布工程目录；
     modeling-agent 使用 WrenProjectContextMiddleware 注入单库工程身份与资料位置。
     DataDynamicContextMiddleware 仅为非主问数兼容装配保留，不能恢复平台语义路由。
   - stateStore: AgentStateConfig 选取框架 MySQL 状态存储；H2 使用持久 JSON 文件
   - filesystem: DockerFilesystemSpec(IsolationScope.USER)，镜像 dataagent.sandbox.image
     —— 仅问数 agent；sandboxlessAgents（当前 = modeling-agent）显式设 LocalFilesystemSpec +
     GroupScopedMemoryNamespace（specs/029、ADR 0039：长时记忆按知识库分域——单库对话
     ns=[owner,"kb-<groupId>"]，切断 A 库建模记忆经 <memory_context> 注入 B 库），
     走本地文件系统 + 独立空工作区（见 7.3「免沙箱 agent」）
   - disableFilesystemTools() + disableShellTool()  ← 数据分析场景不需要文件/Shell 工具
   - toolResultEviction: 将 run_python 加入排除名单，保证产物元数据不被驱逐
   - modeling-agent：configureAgent("modeling-agent", ...) 编程注册建模助手（specs/013 M1、ADR 0024 D2）
     ——通用权限提示 sysPrompt、disableWorkspaceContext、maxIters=30、独立空工作区
     ~/.agentscope/dataagent/workspace-modeling-agent（免沙箱姿态，见 7.3）；
     原生文件工具与官方 CLI 权限适配由 ModelingToolkitRegistrar 后置挂载（见 2.5）；
     官方 wren skills 经 FileSystemSkillRepository 原生挂载（specs/022、ADR 0035）：
     WrenSkillsLocator 从已安装 wrenai 包 skills_content 解析目录（dataagent.wren.skills-dir 可显式指定），
     SkillFilter 白名单按 Agent 区分（DataAgentConfig#mountWrenSkills）：建模只挂 generate-mdl/enrich-context，问数只挂 usage，
     因为列出的技能会渲染进每次模型调用的系统提示词；
     load_skill_through_path 与 CLI 通道同源同文；包缺失仅 warn 降级（fail-soft，见 5.6）
5. builder.build()             → DataAgentBootstrap.Builder.build() 三阶段（见 2.4）
6. bootstrap.gateway().setUserSandboxRegistry(userSandboxRegistry)
   + bootstrap.gateway().setSandboxlessAgents(sandboxlessAgents)
                                 ← 网关在每轮 turn 注入用户专属 Docker 容器（见 7.3）；
                                 ← sandboxlessAgents（当前 = modeling-agent）跳过 borrow
7. 创建 ChatUiChannel（dmScope 默认 PER_ACCOUNT_CHANNEL_PEER：每个 conversationId 一个隔离会话）
8. bootstrap.start(webChannel)
```

### 2.4 DataAgentBootstrap.Builder.build() 三阶段

`runtime/DataAgentBootstrap.java`：

- **Phase 1 共享会话基础设施**：读取 `agentscope.json` → 主 agent 提取子 agent 条目（data-explorer、report-writer）
  → `WorkspaceManager` + `DefaultAgentManager` → `SessionStore`（元数据落平台库 `session_registry` 表，JPA）
  → `SessionAgentManager` + `ChannelManager` + `HarnessGateway`
  → 共享工具：`SessionsTool`（子 agent 派生）、`OutboundTool`（主动推送，预注册进每个 agent 的 Toolkit）。
- **Phase 2 逐个构建 HarnessAgent**：`applyFileEntry`（应用 agentscope.json 的 name/sysPrompt/maxIters/workspace/skillRepositories）
  → 注入模型与 SessionsTool → 内置上下文管理配置：
  - `toolResultEviction`：maxResultChars=4000、previewChars=500（大工具结果落盘，上下文保持精简）；
  - `compaction`：triggerMessages=80、keepMessages=20、prune protectTokens=10000（降低长会话压缩频率与成本）；
  → 应用 per-agent 与 global customizers（即 2.3 第 4 步）。
- **Phase 3 注册路由**：所有 agent 注册进 `HarnessGateway.agentRegistry`，`bindMainAgent` 指定默认 agent。

### 2.5 工具后置注册

`tools/data/DataToolkitRegistrar.java`（`@PostConstruct`）在 Bootstrap 构建完成后，
向主 agent 的 Toolkit 注册（建模助手挂载走同款 `ModelingToolkitRegistrar`，见末条）：

- `DataAgentToolkit` — 仅提供服务端图表工具（`render_chart`）；
- `AnalysisToolkit` 与 `QueryGuidanceToolkit` — 分析参数确认卡（`propose_analysis`）及问数场景引导卡（`QueryGuidanceToolkit#suggestDashboard`、`QueryGuidanceToolkit#suggestModelingUpdate`，按用户对所选库的 `MANAGE`/`QUERY` 权限与 `CALIBER`/`NORMAL` 模式返回结构化引导载荷，供 `ChatPanel` 渲染 `QueryGuidanceCard`）；
- `WrenScopedToolkitMiddleware` — 每轮按授权工程注册 `WrenScopedMcpClient`，保留官方MCP名称与schema；依赖 `WrenQueryGateway` 和当前发布工程，不再注册旧包装工具；
- `RunPythonTool(new SandboxBackedFilesystem())` — 沙箱 Python 执行工具。
  此处用独立代理实例即可：每轮调用的真实沙箱由 SandboxLifecycleMiddleware 绑定在
  RuntimeContext 上，工具调用拿到的就是同一个上下文。
- `ModelingToolkitRegistrar#registerOfficialTools` 向 modeling-agent 挂载 AgentScope 原生 FilesystemTool（list_files/read_file/write_file/edit_file/grep_files/glob_files）与 OfficialWrenToolkit 的单一 wren_cli 工具。旧 ModelingToolkit 不再注册，set/get_enrich_context_mode、关系/视图/问题专用工具与阶段剧本退出 Agent 运行时；遗留 HTTP 服务保留（ADR 0068/spec 057）。
- `WrenProjectAccess#resolve` 校验当前用户 MANAGE，从 DatasetScope/ConversationScopeRegistry 绑定单个草稿工程；`WrenProjectFilesystem` 只做路径和权限映射，委托 LocalFilesystem 执行文件操作。禁止穿越、宿主路径、符号链接和平台文件（含 `raw/docs/` 业务文档，只能由用户上传）；根目录搜索过滤平台目录，文件写入后标记草稿 DIRTY 并记入 `DraftChangeLog`（见第 14.1 节）。
- 查询前的连接绑定每次都恢复工程配置；`OfficialWrenToolkit#execute` 在工程配置和连接都未变化时复用官方 `set-profile` 的结果，权限校验每次照常执行。
- `OfficialWrenToolkit#execute` 将参数数组传给真实官方 CLI，强制 cwd/project/MDL/memory 路径；不开放任意 shell、profile 切换、连接参数或发布命令。query/dry-run 及需要执行的 Cube query 通过 `MdlPublishService#draftCliProfile` 在工作区锁内再次校验当前操作者的 MANAGE 权限，再按知识库数据集绑定连接；创建者、共享管理员与全局管理员遵循同一权限规则，排队期间撤权则拒绝执行，操作者身份不替换为库创建者；ProcessWrenCli 的 WREN_HOME 指向平台维护的 profiles，避免宿主账号的 active profile。返回退出码与原始输出；校验/编译/SQL 计划和 memory 均没有平台第二实现。 官方 build 退出码同步现有 ModelingWorkflowStore 页面记录，validate 成功单独不表示已编译；失败原样显示。query/dry-run 的临时连接绑定在调用后恢复平台工程文件。memory 索引位于知识库 runtime/modeling-memory，源示例仍在 knowledge/sql，派生二进制不进入发布。
- `ModelingHitlMiddleware#onActing` 不再拦截工程文件写入（ADR0111，修改进入草稿、发布前统一审阅），只对会生成种子样例的 memory index 等遗留写工具请求确认；显式 --no-seed 的索引仅更新派生产物。建模不允许 memory store（见第 14.2 节）。预览检查路径、内容和精确替换，不运行平台业务语义规则。Agent 写入后按官方技能执行 validate/build/dry-plan/dry-run，技术失败进入原生循环修复；build 不代替显式发布。历史 patch_file/批量卡只由兼容 HTTP 预览处理。

### 2.6 tools.json 与 MCP 挂载（WrenAI 语义层）

内置 agent 的 MCP server 声明在 `~/.agentscope/dataagent/workspace/tools.json` 的
`mcpServers` 段（当前保留 wren 演示声明：stdio 常驻子进程、指向演示 project、
`enableTools` 白名单只开 `run_sql` + `describe_schema`——M3 起问数运行期不再依赖该声明，
真实通道由 `WrenInstanceRegistry` 按知识库动态 spawn（见 4.6），演示声明保留仅作向后兼容）。

**沙箱盲点与 override 加载**：HarnessAgent 构建期本应经 `ToolsConfigLoader.load(wsManager)`
读取该文件，但 dataagent 的 agent filesystem 是沙箱态（`SandboxBackedFilesystem`），
bootstrap 期尚无沙箱容器，读取静默失败 → MCP 声明历史上从未生效。修复：
`DataAgentConfig#builderBootstrap` 用本地磁盘的
`WorkspaceManager(DataAgentBootstrap.DEFAULT_WORKSPACE_ROOT)` 显式加载 tools.json，
经 `b.toolsConfig(...)` 作为 override 传入——HarnessAgent 构建流程中 override 优先于
wsManager 读取。

**注册时机与容错**：`McpServerRegistrar.register` 在 HarnessAgent 构建线程（即 Spring
main 线程）同步执行，每个 server 经 `McpClientBuilder.buildAsync().block()` 阻塞构建
（stdio transport 直接 spawn 常驻子进程）；单个 server 失败只 warn 不中断启动，启动日志
可见 `Registered MCP server 'wren' (transport=stdio, enableTools=[...])`。

**enableTools 白名单**：per-server allowlist（`Toolkit#registration().enableTools`），
未列出的 MCP 工具不进入模型可见面。

工具职责与安全模型见 4.6；决策依据见 ADR 0018。

---

## 3. 主流程：Wren 语义建模与问数

### 3.1 问数（ADR 0069 / spec 058）

问数页（spec185）的文件、答案来源、工具调用详情与分析主题详情由 `ChatPage` 统一选择，同一时间只打开一种。点击角标可在正文旁核对对应数据，窄屏按上下分区显示。报表、账期和数值仍从该轮回执读取。

问数结束状态与来源（spec185）。`QuerySummaryMiddleware` 在框架发出 `ExceedMaxItersEvent` 后约束本轮总结依据实际回执说明缺项。只有明确的 `MAX_ITERATIONS` 总结才由 `ChatController` 的 SSE done 和会话 JSONL 传递 `stopReason` 与可选的 `maxIters`。问数页据此展示部分完成，历史缺标记时不推算。工具调用报错、查询返回截断和执行上限分别展示。长提问和出处中的原文仅在界面折叠，保留原文和复制能力。

问数页面在搜索可用时默认开启联网搜索。`DataToolkitRegistrar#registerQueryWebSearch` 独立挂载搜索工具，`ChatOptionsController#options` 按问数助手的实际挂载结果报告可用性。缺省请求仍视为未授权，`ChatController` 将显式授权放入该轮 RuntimeContext。`WrenScopedToolkitMiddleware#onModelCall` 在关闭时移除搜索工具 schema，并按本轮实际工具清单提示助手。开启后在执行计时中记录工具是否提供给模型。`WebSearchTool#webSearch` 在请求发出前复核授权。公开搜索词发送到 DeepSeek，内部指标仍来自 SQL（ADR0115、ADR0140）。

`DataAgentConfig#dataAgentBootstrap` 对主 data-agent 挂载安装版官方 skills，使用原生 HarnessAgent/ReActAgent。
`WrenQueryContextMiddleware#onSystemPrompt` 仅给出鉴权用户可用的项目 ID/名称与发布状态，不注入草稿、业务规则或自研 SQL 剧本。
`DataToolkitRegistrar#register` 只注册平台通用结果工具，并移除 harness 默认给每个 Agent 的 `web_search`（Tavily）与 `web_fetch`，配置了 DeepSeek Key 时改注册平台 `WebSearchTool`（`web_search`，只发送搜索词，不发用户原话、不取正文；建模 Agent 由 `ModelingToolkitRegistrar#registerOfficialTools` 移除两者，见 ADR0114）；问数 Agent 与其 Toolkit 由全体用户共用，只使用框架公开的中间件契约实现按次绑定，不修改 agentscope-core：`WrenQueryToolRegistrar#register` 启动时在共享 Toolkit 上为只读官方工具各注册一个不含知识库信息的 `WrenToolForwarder`；`WrenScopedToolkitMiddleware#onModelCall` 为本次调用新建只含官方 MCP 工具的 Toolkit（`Toolkit#registerMcpClient` 注册绑定当前已发布 project 的 `WrenScopedMcpClient`）存入 RuntimeContext，并把传给模型的工具列表改为"共享工具（去掉转发工具）+ 本次官方 schema"，未选库时不提供官方工具；框架从共享 Toolkit 执行转发工具，转发工具把调用交给本次作用域内的同名官方工具，权限、只读与时间门禁仍在 `WrenScopedMcpClient` 中校验。Agent 加载官方 usage，通过 listTools 发现官方 schema，
再以原始 arguments 调用 get_instructions/get_context/describe_schema/recall_queries/run_sql/query_cube 等官方工具。
只有官方已提供的工具可调用；问数服务不使用 --allow-write，store_query 不对 Agent 开放。

`WrenQueryAccess#resolve` 检查 ownerId、DatasetScope 与当前会话范围并要求已发布版本。数据集或表结构变化经 `DatasetService#markMdlDirty` 递增修订号，发布前拒绝问数并提示联系管理人员在语义建模检查发布；语义草稿修改经 `DatasetGroupService#markMdlDirty` 只标记待发布，问数继续使用已发布快照（ADR0128）。`DatasetService#updateDescription/updateColumnDescriptions`经`DatasetMetadataDraftSync#update`按平台数据集映射同步已有模型的本次指定说明/显示名，保留公式、关系与其他草稿属性；`MdlWorkspaceService#withWorkspaceTransactionLock`持锁到事务结束，排队后复核MANAGE并以PESSIMISTIC_WRITE刷新数据集行，字段补丁基于锁后最新资料合并，失败/回滚恢复YAML及修改日志；无映射不自动建模。实际文件差异经原流程人工发布，已发布快照不变。`saveKnowledge`仍只标记草稿；`refreshSample`仅当观测字段名/类型与原记录一致时走草稿标记，变化或无法核对则保留硬门禁。非结构编辑不覆盖旧硬门禁或自动发布，历史误标记不自动清理。
`WrenInstanceRegistry#spawn` 使用 `WrenPublishedProject#prepare` 的运行工程与发布时锁定的 profile，继续复用框架 MCP ClientWrapper。

ADR 0072 / spec 061：`ProcessWrenCli#run` 与 `WrenInstanceRegistry#spawnProject` 共用
`WrenProcessEnvironment#configure`，为平台启动的子进程加载随 JAR 打包的限行兼容资源。
只对 wrenai 0.15.0、0.18.0 仍直接追加 LIMIT 的 MySQL/Doris 连接器生效（0.18 连接器多传 dialect 参数，补丁一并接受；spec149 P0）：SQLGlot 定位最外层行数，
取原 LIMIT 与执行上限的较小值，保留 OFFSET、排序、内层限制和其它 SQL 原文。官方技能、
MDL、传给 Wren 的逻辑 SQL、N+1 截断协议及示例不修改；安装目录不打补丁。升级官方版本时重验并删除兼容资源。
`WrenInstanceRegistry#listTools` 按实例缓存成功发现的官方 schema，发布失效/进程重建时丢弃；
权限仍在每次工具调用校验，不缓存业务结果。`WrenQueryContextMiddleware#onSystemPrompt` 提醒复用
当前会话同知识库/发布版本有效的技能和元数据，仅在需要时诊断；官方按问题召回继续执行。
SELECT/WITH 只读检查保留；LIMIT/OFFSET 遵循官方参数，strict_mode 将数据查询限制在声明模型边界。
平台没有物理直查回退、Cube 路由、指标选择器、领域问题状态机或自研召回排序。

### 3.2 建模

上传/关联数据 → 基础模型草稿 → 可选文档与问题 → 官方建模技能 → 原生草稿编辑 → 官方校验/构建/查询检查 → 显式发布。
`ModelingToolkitRegistrar#registerOfficialTools` 仅注册原生文件工具、受限 delete_file 和官方 wren_cli。
`WrenProjectAccess#resolve` 将 ownerId 与唯一知识库绑定到草稿工程；业务文档在 `raw/docs/` 由 `BusinessDocumentService` 管理。
`BusinessDocumentService#put` 在新增或替换前校验正文长度，超出单份上限时提示按数据表或章节拆分。`DraftReviewController#upload` 先提取 DOCX 正文，再做同一校验。
普通/ref_sql 模型、关系、视图、Cube 和 knowledge 按同版本官方契约维护，不构建本体/KG，不修改官方 skill。
禁止越界路径、链接、宿主 shell、连接覆盖及平台配置写入。

语义资产（ADR0128、spec111、ADR0131、spec113）：页面声明 `ModelingTurnPurpose#ASSET` 的轮次才开放 `views/` 与 `models/<名称>/ref_sql.sql`，`WrenProjectAccess#path` 在其他轮次拒绝写 `ref_sql.sql`；`cubes/` 仍关闭，外部表查询拒绝规则不变。问数教练（spec114、ADR0132）：`ModelingTurnPurpose#COACH` 轮次按 `ModelingTurnRules#COACH` 逐题判断能否答对、写入 `knowledge/questions/q-coach-*.yml`，对缺口用 `SemanticAssetProposalTool`（`propose_modeling_change`，kind 为 rule/relationship/calculated_field/view）登记到 `AssetProposalStore`（`.platform/asset-proposals.json`，记录关联问题）；`QueryCoachPanel` 展示方案表，批准后规则、关系、计算字段以普通轮次写入，查询模板以资产轮次起草，再以试问轮次重新生成 SQL；`SemanticContextPanel` 并列展示编译后 MDL、规则原文（草稿新增行高亮、非官方小节标注）与已确认问答。问数教练查口径先规则、后 `raw/docs/` 文档：文档有依据时提议规则并注明出处；都没有时只用确认卡（`ModelingConfirmationService` 记录 `questionIds`），题目 SQL 留空，回答后页面先发写入确认轮次、再为关联题目发试问轮次，在题目上说明口径会先关闭关联卡。问数优化（页签名，原问数教练，spec114 第 8 节）：聚合、窗口在各题 SQL 里写，不提议查询模板（ADR0133，`SemanticAssetProposalTool` 在 COACH 轮次拒绝 kind=view）；问数优化单题工作台的保存问答步骤可把已确认问题设为知识库推荐问题（复用 spec103 接口，手动设置，取消后恢复自动生成）；COACH 轮次可只读 `views/`（`WrenProjectAccess.Project#coachTurn`）判断复用，写入只限 `knowledge/questions/`（`WrenProjectFilesystem#coachGuard`）；题目关联的确认卡未答复时任何轮次都不能写入非空 SQL（`WrenProjectFilesystem#awaitingGuard`，`ModelingConfirmationService#awaitingQuestions`）；每题写 `analysis` 列表，`MdlQuestionStore#readAnalysis` 容错读取并放在 `Review#analysis`（不进 `Question`，重新分析不使确认失效）；`QueryCoachPanel#questionState` 按关联确认卡、提议和 SQL 推出统一状态与三种结论，页面为左侧问题清单、右侧单题四步工作台（分析 → 口径/方案 → SQL → 保存问答），发布仍在草稿栏。其他轮次不提议，建模对话中用户明确要求时以 explicit 提议，`AssetProposalCards` 在助手空闲后自动发起资产轮次。资产与问答的验证经 `MdlPublishService#planDraft`（官方 dry-plan）展开 SQL，再由 `MdlBuildChecks#explainAll`（官方 dry-run，即 EXPLAIN）让数据库解析列名，不读取数据（spec149 P0：0.18 的 dry-plan 不解析列）；发布时 `MdlPublishService#dryPlanConfirmedQuestions` 对已确认问答同样追加 EXPLAIN，连接不可用只警告、不撤销确认；`MdlBuildChecks#selfReferences` 拒绝成员名与其表达式所引用列同名的 Cube 成员；`SemanticAssetService#warnings` 对依赖受限事实表、含窗口或聚合的资产给出风险提示，发布前仍保留 EXPLAIN 检查。`ModelingTurnRules#ASSET` 中默认过滤只写规则、查询模板用逻辑模型名并保留默认过滤所需列，加工表只在用户明确要求时起草；建好后在 `## Canonical tables` 追加默认使用规则，问数助手经 `get_instructions` 读到后自行选表。`SemanticAssetService#delete` 删除资产文件及提到它的规则条目（`SemanticAssetService#impact` 先列出受影响的规则和问答），只改草稿。`AssetReviewStore#assets` 把没有 `table_reference` 的模型视为加工表，SQL 未写时也列出；`SemanticAssetService#save` 要求先有 `metadata.yml`。`SemanticAssetController` 提供列表、手工编辑、核查、验证和判定，全部要求 MANAGE。页面上该页签名为"公共视图"（`SemanticAssetsPanel`），顶部说明待建设的公共资产提炼并标"建设中"，手工起草收在折叠区，已有资产的核查与验证不变。页面上的需求示例由 `AssetExampleService#examples` 按当前草稿的物理模型、字段描述、关系和已有资产让模型起草，`AssetExampleService#accept` 只保留提到本库模型的过滤、两端是已有关系的拼接，以及只读本库物理表的 SQL；结果按草稿内容缓存。`AssetReviewStore` 把结论存在工程 `.platform/asset-reviews.json` 并绑定内容哈希，内容一变即失效，不暴露给 Agent；发布时将匹配的记录固定在对应快照的私有目录，用于线上视图的验证记录查询。草稿与发布快照的工程预览都排除 `.platform/`。`AssetSqlGenerator#generate` 只基于当前资产把用户问题写成 SQL，用户可修改；`SemanticAssetService#verify` 拒绝未引用资产的 SQL，先过时间门禁（使用草稿依赖），再由 `MdlPublishService#planDraft` 在一次编译的草稿副本上逐题 dry-plan，返回展开后的 SQL，不执行查询（ADR0132），只保存结论。

`ModelingHitlMiddleware#onActing` 对工程文件写入直接放行（ADR0111），遗留写工具仍使用原生 RequireUserConfirmEvent/ConfirmResult。
同批合法写操作一次展示并可一次授权；失败操作各自返回错误，不把一个文件的失败复制给其他调用。
write_file/edit_file/delete_file 与会生成种子样例的 memory index 需写权限（`models/`、`knowledge/questions/` 为技术写入不弹卡）；--no-seed 的派生索引重建不需人确认；建模不允许 memory store。
通用授权不是第二轮业务审阅，技术校验与修复由 Agent 调用官方工具；没有问题必填或必验条件。

### 3.3 发布与 MDL

`MdlPublishService#publish` 从工程 YAML 组装官方输入，执行官方 strict validate/build 与 view/ref_sql/Cube 查询检查，再复制快照并提升版本。
官方 target/mdl.json 是引擎事实；不物理化 ref_sql，不禁止官方允许的资产依赖。
ref_sql 的内容和依赖是否可执行由官方引擎判断，须写物理全限定名。任何检查失败保留旧发布快照，官方 build 不自动替换在线版本。
新增或修改的 View、ref_sql 模型未通过人工核查和问题验证时，`AssetReviewStore#publishIssues` 拒绝发布；发布时 `AssetReviewStore#writeWindows` 在快照旁写入确认的时间列。

撤销视图的最后一个草稿文件时清理其空目录。发布读取跳过已有的空视图目录，含文件且缺少定义的视图继续阻塞发布。草稿弹窗可查看该视图的剩余文件和规则、问答引用。确认移除时由 `SemanticAssetService#removeIncompleteView` 在工作区锁内复核管理权限、草稿状态与引用摘要，再处理该视图和引用规则。
模型目录与 MDL 可视化属于只读投影，元数据旧实体与旧 HTTP 为兼容保留，不参与主 Agent 的语义决策。

---

## 4. 问数工具链

### 4.1 原始官方调用与通用产物

`WrenScopedMcpClient#listTools` 返回原始官方工具 schema，AgentScope 将其转换为原生 `McpTool`；`WrenScopedMcpClient#callTool` 原样透传官方参数与输出，唯一例外是查询结果：`WrenScopedMcpClient#compactRows` 把对象行改写为按列顺序的数组并去掉缩进，值、行数和其他字段不变，减少模型读取的字符数。共享 Agent Toolkit 不保存用户或 project 绑定。
run_sql/query_cube 成功结果由 `WrenScopedMcpClient#callTool` 经 `QueryDataFiles#note` 写成会话沙箱 `data/<sha12>.csv`（经 ArtifactStore 按需恢复，失败只降级提示），并在结果末尾附「数据文件」行，回执仍在首行（spec101）。未截断的多行结果还由 `WrenScopedMcpClient#columnTotals` 附上各数值列的逐列合计（`WrenScopedMcpClient#nonAdditiveColumns` 按 SQL 最外层 SELECT 排除去重计数、平均、极值和比率列），回答中的合计只能引用它或聚合 SQL，模型不在正文里自行相加。CSV不超过10MiB并提供下载链接，普通查询也会保存；只保存附件，不因此创建沙箱。`RunPythonTool#literalRows` 统计代码中的行形字面量，超过 `MAX_LITERAL_ROWS` 时拒绝执行，迫使 Python 读取数据文件而不是抄写结果。
主问数的绘图选择由 `DataAgentConfig` 的问数规则指导模型。无数据时不画图，单值、少量结果和明细默认用文字或表格。有查询数据文件且适合出图时优先用 `run_python` 一次读 CSV 并生成 PNG，普通出图失败直接走备用路径。明确要求交互图，或 Python 无法出图且已有结果足够时，使用 `render_chart`。换绘图工具时复用已有查询结果。分析技能继续使用固定脚本，提示词要求每题最多调用 2 次 `run_python`。正文原样引用工具返回的图片或图表地址。`ChartBuilder#build(columns, rows, question, Spec)` 接受可选的图表类型、x/y/y2/series/labels，未指定时推断：日期列且≥3 行优先折线，ID 类数值列视为维度，无问题时标题取指标名。get_instructions、list_knowledge、
recall_queries、describe_model 与 describe_cube 均由官方 MCP 提供，平台不再提供第二套知识读取或召回工具；口径问数知识库例外，见下段。

口径问数知识库的分层上下文（spec168/ADR0171，仅问数助手，`dataagent.query.layered-context`）：`WrenQueryContextMiddleware#onSystemPrompt` 去掉通用的问数执行边界，只附已授权知识库、受限表日期规则（对象统计表的查询入口除外）和 `CaliberContext#catalog`（查法步骤、只含选表信息的表目录、通用规则、考核规则、人写的 knowledge/rules 中全库生效的部分；只对某张表生效的行由 `TableRules` 拆出，随该表的 `open_table` 返回），同一发布版本逐字节不变；不附官方 `wren_workflow`、`wren://mdl`。当前日期由 `WrenQueryContextMiddleware#onModelCall` 放在每次调用末尾。`WrenScopedMcpClient#listTools` 只给 `query_cube`、`run_sql` 与平台工具 `compute`（见下段）、`open_table`（`CaliberContext#table`：从发布快照生成的表说明；按原词取数的表由 `CaliberRows#guide` 直接从口径清单与维度设置生成，指标、可拆维度、时间与查询写法各说一次且只用 `scope`/`groupBy` 一种写法，再附业务叫法与名称清单；其他表仍取 Cube 说明、指标、维度与统计范围取值）、`find_names`（`CaliberContext#find`：在口径、业务叫法、名称目录与取值别名中按字面、包含、一字之差查候选）；两个平台工具每次调用都重新校验 QUERY 权限，不经过 Wren。`WrenScopedToolkitMiddleware#onModelCall` 在本轮第一次调用时由平台执行一次 `recall_queries`（`WrenScopedMcpClient#recalled`），有命中才放进调用末尾。

取数受控、计算放开（spec171 P2，ADR0176，仅分层上下文）：一个 `WrenScopedMcpClient` 实例只服务一轮，内含 `ResultTables`；每次成功的 `query_cube`/`run_sql` 结果由 `ResultTables#parse` 读成表，经 `WrenScopedMcpClient#withCoordinates` 把本次查询固定的条件（`Grounding` 中非分组的列与原值）补成常量列，按顺序登记为 q1、q2……，回执后附 `ComputeTool#registered` 说明表名和列。平台工具 `compute`（`ComputeTool#call`）只接受一条 SELECT/WITH，按 SQL 中出现的表名取本轮结果表，由 `ComputeEngine#run` 在每次新建的内存 DuckDB 中装入后执行：先关闭外部访问与扩展自动加载、限制线程与内存并锁定配置，再装表；文件读取函数、写入、设置等语句在执行前由 `ComputeEngine#check` 拒绝；超时取消，结果保留上限与官方查询一致。结果登记为 c1、c2……，返回 `[COMPUTE_RECEIPT]`（SQL、输入表、行数）与结果表。`ComputeTool#reminders` 只提醒不阻断：对口径结果求和（去重人数不可相加）、聚合时未排除“全部”等汇总行、SQL 里抄写了数字。环比、占比、排名、跨表对比、归因拆解的变化排序都由模型用 `compute` 写 SQL，口径提示、`CaliberCompiler` 生成的规则和归因下钻规则不再指向 `run_python`（`run_python` 仍用于出图与分析技能）。 内嵌计算组件在本机加载失败时（原生库的 `LinkageError` 会被 Reactor 当作 JVM 致命错误吞掉、工具调用永不返回），`ComputeEngine#run` 把建立连接、装入结果和执行放在同一个工作线程上限时完成（启动 30 秒加执行 10 秒），加载报错或启动超时都转成拒绝并记住，此后不再列出 `compute`；分层知识库非分析轮的查询结果只给下载链接，不再提示用 `run_python` 读取数据文件（`QueryDataFiles#note`）。

分析思路（spec171 P3，ADR0176，仅分层上下文）：业务人员在建模对话中描述的分析流程，由建模助手按原话整理写入 `knowledge/rules/playbooks.md`（每条“## 分析思路：标题”，含适用、步骤、每步“对到：”的表名与列名、结论要求）；`WrenProjectAccess#path` 只允许用户对话与答复轮写这个文件。`Playbooks#read` 解析发布快照，`CaliberContext#catalog` 只列标题与适用场景，`CaliberContext#humanRules` 不再附全文。`PlaybookCheck#check` 只核对事实：步骤里写的名称是哪张表（汇总指标表/对象统计表）、哪个指标或维度（模型列按 Cube 维度表达式或指标聚合的列对到成员），附表的限制（组合表可能拆不开、对象统计表只用 run_sql、必须写的日期列与范围、不可相加列、名称目录采样期），不按措辞猜对应，结果不阻止保存；`PlaybookController#list`（MANAGE）把草稿的分析思路与核对结果给业务规则页。问数时 `WrenScopedMcpClient` 在有分析思路时提供 `open_playbook`（全文 + 核对）与 `playbook_step`（`PlaybookRun#step`：完成的步骤须引用本轮结果表，跳过的步骤须写原因，乱序只提醒），`WrenScopedToolkitMiddleware` 在每次模型调用末尾附未记录的步骤（`PlaybookRun#reminder`）；页面从结果中的 `[PLAYBOOK_STEPS]` 显示步骤清单。`RowQuery` 拒绝“没有按某维度拆开的数据”时列出这个对象在本表能拆开的维度，供分析步骤换维度。
`WrenQueryContextMiddleware#onSystemPrompt` 经 `WrenQueryGateway#workflowPrompt` 读取所选库 MCP 实例的官方 `wren_workflow` 提示，原文附在问数系统提示中；官方提示第 1 步要读取的 `wren://mdl` 资源（编译后 MDL JSON）经 `WrenQueryGateway#mdlResource` 读出，也附在其后，与 MCP 宿主附加资源的做法一致，只由 `WrenInstanceRegistry#unescapedJson` 把 `\uXXXX` 转义还原为中文，JSON 内容不变（建模页"模型"页签的"编译后的 MDL"经 `MdlPublishService#compiled` 只读展示同一份 `published/target/mdl.json`，草稿看 `workspace/target/mdl.json`）；提示要求每个会话首次查询某库前先调用官方 `get_instructions`（官方第 2 步），读取默认过滤与默认用表规则；`WrenInstanceRegistry` 自建与框架相同的 stdio 客户端以保留 SDK 的提示与资源读取能力，两者按实例缓存、重新发布后随实例重建，读取失败不阻断本轮。 附入提示词前，`CaliberCompiler#withoutGenerated` 略去平台生成的口径视图与考核视图（这些视图不允许 `run_sql`，其 SQL 占大部分篇幅）；只影响提示词，发布与执行使用的 MDL 不变。
推荐问题（spec103）：`RecommendedQuestionService` 在发布后后台为每个知识库生成 1 个推荐问题，存于 `dataagent_dataset_group.recommended_question`。带日期的事实表由平台确定日期：上传表经 `TableProvisioner#dateRange`（时间列按 `TemporalCondition#sortable` 转换）取实际起止日期，外部表取"最近一个月"或更短的查询窗口；模型只选表和指标名，平台拼成"`日期` 每天的`指标`"；没有带日期事实表时退回 `QuestionSuggestionService`。`GET /api/dataset-groups/{id}/recommended-question`（需 QUERY）供问数页在新会话、单知识库、输入为空时回填，建模试问面板显示同一条。建模者可直接填写推荐问题（`RecommendedQuestionSetting`：口径页顶栏与问数优化"更多"菜单的"问数首页推荐设置"，任意分组可用），经 `POST .../modeling/questions/recommended` 保存为手动推荐，不要求先在问数优化中确认，口径问数知识库同样可用；清空或"恢复自动推荐"交回自动生成。
分析技能（spec102/ADR0121）：`AnalysisSkills#materialize` 启动时把 `classpath:analysis-skills/` 复制为只读技能仓库挂到问数助手（白名单 usage + attribution/anomaly/forecast）。问数请求可带 `analysis`/`analysisParams`，`ChatController#analysisTurn` 校验后经 `ConversationScopeRegistry#putAnalysis` 写入本轮 `AnalysisTurn`；`AnalysisSkillMiddleware#onSystemPrompt` 按"待确认 / 已确认"注入本轮指令。待确认轮次助手调用 `propose_analysis`（`AnalysisToolkit`，页面渲染为参数确认卡），`WrenScopedMcpClient#callTool` 与 `RunPythonTool#runPython` 拒绝查询和计算；已确认轮次取数后由 `RunPythonTool` 安装固定脚本并在沙箱运行，回执 `queryType=ANALYSIS`，`AnswerQueryMemory` 不保存为样例。`GET /api/dataset-groups/{id}/analysis-capabilities`（`AnalysisController`，需 QUERY）按 `MdlCatalog#hasTimeColumn` 决定方法是否可用；"继续分析"按钮由前端 `analysisSuggestions` 按最后一次查询结果的固定规则计算。

分析轮次的 `run_sql` 由 `WrenScopedMcpClient#callTool` 固定使用官方最大行数；结果超过阈值时模型只看摘要，完整数据写入文件；被截断的结果不生成文件，脚本不会用不完整的数据计算。普通问数不受影响。
问题范围、时间粒度、JOIN、DISTINCT、视图与 Cube 的选择遵循官方技能，不由平台正则路由。

取数核查由 `QueryGuidanceToolkit#checkQueryDimension` 使用本轮官方查询的空结果或发布清单的取值拒绝。`WrenScopedMcpClient#checkDimension` 在同库同版本内最多调用一次官方工具，保留原查询的账期和其他筛选。口径模式只核查单账期、单口径下已定义的范围维度。普通模式只核查带其他筛选的单表等值条件，派生查询仍过原只读和时间检查。核查结果只用于说明范围，不生成业务查询回执。`QueryGuidanceToolkit#suggestModelingUpdate` 依据本轮平台证据出卡。用户明确提到的口径经发布清单校验确认缺失，或实际数据含有用户所问但发布清单未登记的取值时，才提供维护入口。

问答正文由 `DataAgentConfig#QUERY_EFFICIENCY_RULES` 的回答呈现要求约束。普通问数首段直接给结论，仅对少量关键数字和对应对象、单位加粗，图表与明细之后简述必要口径、并列规则及实际数据边界。用户要求详细报告时按请求展开。前端沿用原有 Markdown 渲染，格式提示在服务重新加载后生效。

继续分析的日期识别也接受 `dt` 等日期列中的 `yyyyMMdd` 分区值。前端按有效日期归一化后计算点数，决定是否展示归因、异常检测或趋势预测入口。

### 4.2 点赞与官方 memory

外层可选 answer_question 仅标注用于最终答案的业务查询，不传入官方 arguments；诊断查询省略。
服务端成功结果附 WREN_QUERY_RECEIPT，将真实 groupId/question/SQL/limit 与执行记录关联。
`AnswerQueryMemory#candidates` 从服务器会话中选取当轮成功且标注的查询，排除失败、无标注和其他 owner 的回执。
一条 SQL 只回答子问题时标注该子问题，避免局部 SQL 冒充完整用户问题。点赞是用户认可最终结果，不证明算法绝对正确。

`AnswerQueryMemory#feedback` 只在 UP 后用官方 memory store 写入 knowledge/sql；DOWN 仅记反馈，失败可重试，不自动修订语义资产。

语义建模页的 SQL 问答对模块由 `SqlQaExampleService` 统一读取两类官方 Markdown 源：建模工作区
`knowledge/sql` 与当前用户知识库的点赞源 `runtime/liked-examples/knowledge/sql`。建模源修改后须重新发布，
点赞源修改后重建官方 memory index；接口按 owner/group 隔离并限制文件名。视图资产路径由
`MdlWorkspaceReader#read` 返回实际存在的 `sql.yml`，缺失时回退 `metadata.yml`，避免页面读取派生的不存在文件。
问答对删除沿用相同的来源隔离；点赞来源删除后重新执行官方 memory index。
SQL 原样保存，不二次添加 LIMIT。`WrenPublishedProject#prepare` 合并发布源码与隔离的点赞源码，
`WrenPublishedProject#indexed` 按源码摘要调用官方 memory index --no-seed，索引改变时不复用旧模型/示例内容。

建模问答只来自用户逐题确认（第 14.2 节）：确认后由 `MdlQuestionStore#decide` 写入草稿 `knowledge/sql`，页面显式发布后进入问数工程；问题列表和 schema 索引本身不代表存在问答。`WrenPublishedProject#mergeExamples` 保留已发布文件名，为点赞来源生成不冲突的派生文件名（默认 `liked-` 前缀），原始 Markdown 内容不变；只同步派生目录，避免两类中文问题都生成 `query.md` 时覆盖。每次部署修正派生文件并清除不再由来源提供的副本，索引仍由官方实现负责。

`AnswerQueryMemory#candidates` 优先匹配调用 ID；历史回合缺 ID 时按业务问题、工具类型与实际 SQL 核对所有候选，不因同题的首条 SQL 不同而漏存。有调用但内容不匹配、诊断、失败及其他用户知识库回执均排除；完全缺失调用输入时才采用服务端成功回执。显式再次点赞可重试此前空候选，已保存状态仍保持幂等。

问数工具展示由 `ToolCallBlock`/`ToolInspector` 解析外层调用的 `tool_name` 显示中文操作名；`WrenToolResult` 展示官方 `nl_query/sql_query` 问答卡、查询行表格及模型/Cube结构，并保留空值、截断提示、SQL回执和产物说明。ToolCallBlock 与 ToolInspector 共用 inspectResult 判断调用错误，Python非零退出码不会在轨迹中标成功。详情按工具类型展示：模型目录/字段表、Markdown业务规则、SQL行表、Python输出与文件、图表预览及输入数据表；数值仅对齐不重算，未知字段/原始回执仍可查。原始响应可展开复制，JSON字符串只按 JSON 语义解码，不修改 SQL 转义；SSE 与存储原文不变。参见 spec 063。
线上 recall_queries/get_context 使用该同一工程的官方 memory；无平台评分、中文词项算法或可信等级扩展。
CLI/依赖/多语言模型不可用时明确返回错误；普通 SQL 查询仍可执行。

### 4.3 保留的数据分析能力




ADR0087/spec075：前端 `isWrenTool` 同时识别官方原生名称与兼容网关，`parseWrenResult` 解析查询回执、JSON及附件说明；解析失败不视为历史截断。真实结果截断以官方字段为准。`WrenInstanceRegistry#callAuthorized` / `doCall` 记录 queueMs、prepareMs、executeMs 和结果字符数，`OfficialWrenToolkit#execute` 记录CLI耗时，用于区分等待与执行；日志不额外记录SQL或行值。无选库时 `WrenScopedToolkitMiddleware#onAgent` 继续普通聊天，不因Reactive空完成跳过执行。基础建模按一批关联文件集中validate/build，不再要求执行已禁止的Cube命令；官方技能原文不变。

DataAgentToolkit 的 render_chart 与沙箱 run_python 继续复用现有 ArtifactStore、SandboxManager 和 AgentScope 执行。
MCP 返回的 columns/rows 与截断信息保持原样；CSV 是通用传输，不引入 SQL 编译、指标口径或领域规划。
spec129已移除无生产装配的旧WrenToolkit/WrenMcpToolkit及证据物化链路，条件集成测试迁到WrenScopedMcpClient；问数技能只引用官方Wren工具名。SqlExampleRecall与KG历史兼容链路本轮保留。

---

## 5. 数据集与知识库

分析主题访问量（[ADR0181](docs/adr/0181-topic-chat-count.md)）按所有用户已受理的单主题问数轮次累计。普通与流式请求共用 `ChatTurnPreparation#buildInbound` 注册的入场回调，排队后复核通过才原子递增 `dataagent_dataset_group.chat_count`，不改主题更新时间。`KnowledgeBaseAccessService#page` 在分析主题列表支持按访问量降序分页，问数选库保持原顺序。

只读MDL职责按spec131拆分：`MdlReadService#preview/compiled/view`独立完成文件差异、编译文本与结构投影；`MdlPublishService`保留同名委托入口及原构造器，写链路/锁顺序不变。13个共享结果record归`MdlTypes`，工作区解析器不再依赖发布服务类型，HTTP JSON字段保持。架构检查禁止读组件进入发布/播种及工作区、文件、仓库写入；读取错误、缺失和限额行为沿用原实现。

构建后校验按spec132由包级`MdlBuildChecks`执行View/ref_sql、Cube检查及CLI诊断；只接收原协调器选定的目录、Snapshot与外部源，不选源、不授权或拿锁。`MdlPublishService`仍按原次序validate/build → SQL资产 → Cube → 已确认问答计划检查 → 快照/版本/事件，临时连接文件沿用finally清理；dry-plan问题状态修改与scratch生命周期保留在原协调流程。

> 当前语义事实为 workspace 工程 YAML 与 published 官方快照。运行问数工程合并发布 knowledge 和点赞 knowledge/sql；不从平台关系/Cube/术语实体重新构造线上语义。业务文档上传只保存资料，不触发旧 DocEnhanceService；增强在官方对话中进行。历史服务/API 保留兼容，不是主 Agent 流程。

### 5.1 概念模型

```
DatasetGroup（知识库，ownerId 隔离）
 ├── DatasetKnowledge（知识文档：口径、表关系、业务约束，一组一份）
 ├── Dataset（数据集）
 │    ├─ origin=上传: 物理表 ds_<owner8>_<dataset8>_<name> 落在 dataagent.dataset.datasource 指向的 MySQL
 │    └─ origin=datasource: 外部库已有表的只读关联（不复制数据）
 ├── DatasetRelation（表间关系边：SAME_COLUMN/SUFFIX/DOC）
 ├── SemanticBusinessRule（ownerId + groupId 隔离的审阅台账；生效面为组工作区
 │    knowledge/rules/*.md，specs/019 §7）
 ├── DocEnhanceTask / DocEnhanceProposal（文档差异分析任务与待审提案）
 └── KnowledgeGraph（历史 KG 表：已停用，见第 6 章）
SemanticView（命名 SQL 视图：单条 SELECT/WITH，工作区 views/<name>/ 文件，见 5.6）
ExternalDataSource（用户配置的外部 JDBC 连接，可选采样）
```

知识库详情与空库采用状态条和统一数据表；数据集详情沿用原始资料及预览 API，`DatasetController#toColumnVO` 返回既有 `ColumnSchema.displayName` 别名。`DatasetService#updateColumnDescriptions` 兼容显示名及说明更新；详情字段页只提交业务说明，四列表头区分物理名称、原始表头、类型与说明，不用别名冒充原始表头。资料更新仍标记需建模并显式发布，不改物理名称/类型或线上工程（spec125）。元数据走 JPA；默认 MySQL，h2 profile 使用 `~/.agentscope-dataagent/db.*` 文件库；切换数据库需匹配驱动、SQL和方言，上传表仍落独立的数据集 MySQL。

### 5.2 上传导入流程

`DatasetService#ingest`（API：`POST /api/datasets`，multipart）：

```
1. 校验知识库归属 + 同名冲突 + 文件类型（.xlsx/.xls/.csv）
2. DatasetImportService#importFile：EasyExcel/CSV 流式解析 → TypeInferrer 类型推断
   → TableProvisioner 在数据集 MySQL 中建 ds_ 前缀物理表并写入数据
3. SchemaGenerationService#generateSchema：AI 生成表描述、列业务描述与简短中文显示名
   （结合 JDBC 注释、低基数列采样值）
4. 元数据落 DatasetEntity（含 columnSchemaJson）→ registry.add(toDataSource)
5. Controller 在单次上传或整批上传完成后调用 BaselineMdlService，只准备基础模型草稿，不发布
```

`DatasetService#rebuildRegistry`（@PostConstruct）：启动时从 JPA 重建内存 DataSourceRegistry，数据集跨重启存活。

ADR 0078 / spec 067：`DatasetUploadProperties` 统一大小、文件数量、解析规模和并发策略，前端通过 `DatasetController#uploadPolicy` 读取；`DatasetUploadAdmission#acquire` 限制单进程在途文件、同库同名重复和上传编号复用。`DatasetUploadIntake` 将内容暂存磁盘，超限/取消清理；导入以有限在途批次写入，失败回滚物理表及元数据。浏览器 `uploadQueue` 调度文件，服务端满额 429，不构建持久等待队列。`DatasetController#uploadStatuses` 校验库管理权限，仅返回当前上传者的状态；数据导入成功与基础模型草稿准备结果分别反馈，支持部分成功和草稿待处理。

### 5.3 外部数据源关联

`ExternalDataSourceController`（`/api/datasources`）经`ExternalDataSourceService`管理独立 JDBC 连接（spec135/ADR0146），允许多个用户配置相同目标。列表在数据库筛可见源后批量查询创建人、权限及绑定库数，不逐源检测连接。USE可枚举库表并向自己可管理的知识库关联；MANAGE另可配置，创建人及全局管理员同等拥有授权、停用与删除权。内置示例始终不可治理，仅开放当前内置库表白名单。密码不返回HTTP，USE也不返回地址/账号。

`DatasetService#associateTables`先核对数据源 USE 和知识库 MANAGE，在平台事务外读取外部结构和样本。落库时锁住源和主题行，复核授权、源配置和已有关联，数据归知识库所有者。内存注册在提交成功后更新。成员、配置和删除沿用数据源行锁。撤销成员保留已提交的知识库绑定，后续刷新、发布和问数按知识库权限读取。数据源停用由直连、发布选源及 `WrenQueryAccess#resolve` 阻断，官方工具缓存与排队后仍复核。有关联时禁止删除及切换目标或账号，允许密码轮换。连接变更提交后重建 Wren profile 并回收依赖实例，profile 用临时文件替换，授权独立于回收结果。单进程回收不承诺取消已提交数据库语句。

平台表`dataagent_datasource_grant`存USE/MANAGE，`dataagent_datasource_audit`仅存操作者/对象/动作/角色，无凭据。按ADR0147，数据源密码沿用原字段存储，不做启动转换、不扩容密码列、不新增密钥；模型服务原有加密独立保留。已有环境先执行0146平台迁移，仅增加enabled和授权/审计表；密码仍不返回HTTP，Wren运行profile按原方式使用服务端凭据。

`ExternalDataSourceEntity#enabled`同时声明Java初值与SQL ColumnDefault(true)，防止开发环境自动补非空布尔列时旧连接被初始化停用；不自动改写已有停用状态，正式环境仍执行0146迁移。关联弹窗保留停用选项禁用，全部停用时明确提示启用位置；异常旧数据须核对默认值/历史审计后定向修复，不以绕过requireActive恢复可用。

`ExternalDataSourceController`（`/api/datasources`）管理用户级 JDBC 连接；测试连接、新建和修改时由 `DataSourceIntrospector#connectionError` 检查引擎，只接受 MySQL 8.0 及以上或 Doris（按 `@@version_comment` 识别），否则拒绝保存（ADR0113）；问数与建模提示要求 SQL 用 MySQL 8.0 语法、日期范围写成日期常量，以便时间门禁由规则判断； `DatasetService#associateTables` 把外部库已有表关联进知识库（`DataSourceIntrospector#listTables` 同时列出基表和普通视图，供 Doris 经 JDBC Catalog 挂载其他库时按视图建模，spec160）：`DataSourceIntrospector` 读取列元数据/表注释，可选通过 `DatasetSampling#read` 每表一次 LIMIT 1000 有界读取，在内存提取每列最多20个观察值，再经 `SchemaGenerationService` 生成字段说明与中文显示名，生成不可用时可从简短的中文列注释取名。`MdlSeeder` 给新入模列写入 `properties.displayName`，`KnowledgeBaseBrowseService` 从已发布 MDL 投影显示名。SQL 仍使用原字段名。`origin=datasource`，删除时不 drop 物理表。页面逐表调用 `DatasetGroupController#associate`（`publish=false`）以显示真实采样进度，全部完成后以空表列表、`publish=true` 统一生成一次基础 MDL。  Wren 知识库当前只允许关联同一个 MySQL 外部数据源，拒绝与上传表混合、跨多个外部源或关联 PostgreSQL。`DatasetService#prepareAssociatedTables` 在任何 repository/registry 写入前完成整批表名、 重复项、已有关联、字段元数据与描述预检；结构准备失败时整批不写入，采样失败只记录 FAILED，不阻断结构关联。全部准备成功后再统一 持久化并注册，Controller 最后只触发一次基础 MDL 发布。

ADR 0080/spec 068：关联不再执行 COUNT(*) 或逐列 DISTINCT。外部表 API rowCount 为 null（包括历史外部记录），UI 显示总行数未统计；上传文件保留准确行数。摘要存入 DatasetEntity.sampleSummaryJson，对应可空 LONGTEXT 列 sample_summary_json，包含时间、范围、NULL 数、截断后的样本内不同值数和状态。MySQL 投影每值最多257字符，内存保留256字符并标记截断，二进制列不取内容。每次采样30秒语句超时、最多1000行，无失败全表回退。上传沿用导入中的每列最多10个非空样例，不新增数据库查询，未知NULL数/基数以-1表示。

`DatasetService#refreshSample` 提供 MANAGE 受限的 POST /api/datasets/{id}/sample-refresh。鉴权后在平台事务外读取样本，写入前锁住数据源和数据集，复核权限、源配置、表关联和样本版本，合并最新的已确认表角色。失败保留上次可用摘要，成功标记草稿待发布。新资料在下一次草稿读取或 reconcile 时生成，不直接改变已发布版本。

`DatasetSampleDocuments#sync` 生成官方目录内 数据库中的结构化采样摘要；不生成 knowledge/rules/data-sampling.md 或 get_instructions 采样注入；平台文件禁止原生或兼容写入口覆盖，不修改安装版 skills 或 target/mdl.json。`MdlSeeder#reconcile` 在发布前同步资料；`WrenProjectAccess#resolve` 在当前授权库的工作区锁内同步。列 description 只保存生成的业务含义，不再拼接样例值（样例在采样摘要中），业务含义充分确认后才由官方建模流程写 [enum]，样本不证明完整枚举或关系唯一性。

`WrenProjectContextMiddleware#onSystemPrompt` 每次构造上下文时提供通用约束及最多6000字符摘要，完整资料按需读取；`WrenProjectContextMiddleware#relationCandidates` 按字段命名（`xxx_id` → 名为 xxx 或以 _xxx 结尾的表的 id）列出候选关系，与类型和采样值格式无关，由建模助手逐条向用户确认；不会用“首次已发送”进程标记丢失恢复会话上下文。`WrenQueryContextMiddleware#onSystemPrompt` 仅注入通用约束，官方 get_instructions 读取已发布的采样规则和限长摘要（24000字符）；不注入草稿资料。提示约束不能保证模型必然遵循，也不是数据库端成本硬限制。必要的准确聚合和业务验证仍通过官方 Wren 运行。

### 5.4 历史台账与兼容接口

历史关系服务、术语口径台账与问题确认兼容接口已退出主流程，原说明见 [docs/archive/architecture-legacy.md](docs/archive/architecture-legacy.md)。

### 5.6 数据集组 → WrenAI 语义层发布流（M1/M2/M3 已实施）

产品形态（ADR 0029）：**数据集组 == wren project**。表结构变化只自动准备基础模型草稿，不改变线上版本，重新发布前拒绝问数（3.1）；
语义建模页、业务文档和对话建模在草稿上完善关系、术语与业务规则，由人显式发布后才用于问数。

```
上传 / 批量上传 / 外部表关联 / 删除数据集
  → BaselineMdlService#publishAfterDatasetChange（方法名沿用旧称，实际不发布）
  → MdlPublishService#prepareModeling：MdlSeeder#reconcile 播种对账
     （新数据集播种模型文件、缺失列追加、删除清理），版本号与 published/ 不变
  → WrenQueryGateway#invalidate；数据集全部删除时清除工程与发布产物，状态回到 NONE

语义建模页显式发布（MdlPublicationController#mdlPublish，助手运行中拒绝）
  → MdlPublishService#publish → doPublish：
     播种对账与资产核查 → 连接选择与预检 → 拷贝工作区到 staging
     → 口径清单与对象统计表声明的核查门禁（CaliberReviews#stage）
     → wren context validate --strict → wren context build
     → View、ref_sql dry-run → Cube `cube query --sql-only`
     → 已确认问答 dry-plan 与 EXPLAIN → 名称目录（RowCatalogs#write）
     → MdlPublicationStore#install 替换 published/ 与 mdl.json → version +1
  → 发布事件使旧实例失效并准备检索，下一次查询按新快照重新 spawn
```
工作区即真相（specs/019 拍板）：文件变更即时进入工作区草稿，发布时快照当前工作区。

**发布串行化（per-group 互斥，2026-10-03）**：`MdlPublishService#prepareModeling`、`publish` 与
`validate` 全程持有组级 `ReentrantLock`。原因：并发上传会各自触发草稿准备，发布与校验又共用同一
staging 目录及固定的 `published.next`/`mdl.json.next` 路径，无锁时会互相删除正在使用的工程文件
（实证错误：`wren_project.yml not found or empty`）。锁对象不驱逐（驱逐会破坏互斥）。
守卫：`MdlPublishServiceTest#concurrentBaselinePublishesAndValidateAreSerialisedPerGroup`。

**自动基线发布（specs/015，已退出主流程）**：`MdlPublishService#publishBaseline` 及按请求 tick 合并
发布的逻辑（`assembledAtTicks`）仍保留并有测试，但生产代码已无调用方；数据集变化只走上面的草稿准备。

**实施进度（specs/010）**：**M1 已落地**——`MdlSuggestionService`（`refreshRelations` =
LLM 建议合并去重 + `probeJoinType` 唯一性探测（规则边重建已随 ADR 0046 退役）；人审
`confirmRelation`/`rejectRelation`/`addManualRelation`；旧 Cube API 返回 410）、
`SemanticModelingController`（`/api/dataset-groups/{id}/modeling`，每端点先经
`DatasetGroupService#getGroup` 做多租户 404 校验）、前端 `SemanticModelingPage`
（`DatasetGroupPage` 第五 Tab「语义建模」）；新表 `dataagent_semantic_cube`、
`DatasetRelationEntity.status/joinType` 与 `DatasetGroupEntity.mdlState/mdlVersion/mdlPublishedAt`
已随 M1 加列（5.4）。

**M2 已落地**（ADR 0019）——`MdlPublishService`（`preview` 纯内存拼装 + 快照 diff 对比；
`validate` 本地校验短路 → `wren context validate --strict`；`publish` = validate →
`context build` → `published/` 快照 → `mdl.json` → 组状态 PUBLISHED、版本 +1，任一步
失败旧快照与版本保持不变；`deleteArtifacts` 删知识库级联）、`WrenCli`/`WrenProperties`
（配置 `dataagent.wren.*`；类型经 `wren utils parse-types` 归一化禁手写，ADR 0018 D2）、
MDL 三端点 `GET /mdl` / `POST /mdl/validate` / `POST /mdl/publish`、前端
`MdlPublishPanel`（YAML 行级 diff + 验证/发布，失败横幅「已发布版本保持不变」）。
存量库兼容（M1 加列回填）：`ddl-auto=update` 只加列不回填，M1 之前创建的组行
`mdl_version` 为 NULL——加载 primitive int 字段即抛 JpaSystemException（知识库列表接口
500）。启动时 `DatasetGroupService#assignOrphans` 先调
`DatasetGroupRepository#backfillMdlDefaults`（原生 SQL 回填 `mdl_version=0`、
`mdl_state='NONE'`）再加载任何组实体；守卫 `DatasetGroupMdlBackfillTest`（先证明 NULL
行必炸，再证明回填后可加载）。
**M3 + Wren-only 收敛已落地**（ADR 0020、0029；当前原生MCP见第14章）——`WrenScopedMcpClient` 提供
官方 `describe_model` / `run_sql` / `recall_queries`；`WrenInstanceRegistry` 管理 per-group
`wren serve mcp` 实例池（按需 spawn、空闲回收、发布后 invalidate、传输失败重建）；
`WrenProfileHome` 托管连接档案；`MdlCatalog` + `DataDynamicContextMiddleware` 仅渲染轻量逻辑目录；
旧物理直查工具与 JDBC connector 已删除。
**M4 已落地**（ADR 0021）——外部数据源组发布链路：`MdlPublishService#selectWrenSource`
发布期解析组连接目标（全上传 → 默认 profile；单一 MySQL 外部源 → `ext-<id>`；混合/多源/
源已删/非 MySQL → 结构化中文错误拒绝发布）、`WrenSourceProber`/`JdbcWrenSourceProber`
发布期连通性预检（information_schema 验证表存在，连接超时 8s，失败拒绝并报表名）、
`WrenProfileHome#ensureAll` profiles.yml 幂等全量重建（发布路径重渲染，单一事实源是数据库）、
`published/wren-source.properties` 快照连接钉入 + `WrenInstanceRegistry#resolveSnapshotProfile`
spawn 读取（缺失回落默认，M3 存量组零迁移）、`官方 run_sql` 入口 LIMIT/OFFSET 硬门（历史实现，已由 ADR0069 起改为遵循官方 LIMIT/OFFSET）
（wrenai `_apply_limit` 无条件尾部叠加的 1064 坑，工具描述同步禁止）；守卫：
`MdlPublishServiceTest`（混合组拒绝/多源拒绝/源删拒绝/非 MySQL 拒绝/预检失败不落快照/
ext marker 钉入）、`WrenProfileHomeTest`（多条目渲染/无库名空串/非 MySQL 跳过/DB 收敛）、
`WrenInstanceRegistryTest`（marker读取/缺失回落/畸形回落）；当前只读SQL与权限由`OfficialWrenToolkitTest`、`WrenScopedMcpClientTest`守卫。PostgreSQL 外部源发布与跨实例 JOIN 明确不做（ADR 0021）。

**specs/019 读面切换已落地（YAML-first，ADR 0033 M4）**——关系确认写面改写工程
`relationships.yml`：`MdlSuggestionService#persistConfirmedRelation` 按「无序模型对 +
条件列互为子集」定位同一条，命中 `replaceEntryBlock` 文本手术（首个 `- ` 行固定顶层缩进，
仅同缩进行算条目起点，条目内嵌套序列不误计）、未命中尾部追加，幂等重复确认与交换方向
重确认都是原地替换；DB `DatasetRelationEntity` 降级为候选建议队列，REJECTED 不动文件。
问数注入切工作区文件源：业务规则 `DatasetService#semanticBusinessRulesText` →
`MdlWorkspaceReader#readKnowledgeRules`（官方 load_knowledge_rules 语义，按组分节），
语义视图 `DatasetService#semanticViewsText` → 工作区 `views/`（`DataDynamicContextMiddleware`
视图小节同步改口径「工程 views/ 文件，官方 run_sql 可直接按视图名查询」）；
`ModelingToolkit#listBusinessRules` 切文件源，`DocEnhanceService` 退出建模工具链；
DocEnhance 规则采纳双写（见 5.7）。守卫：`MdlSuggestionServiceTest`（幂等确认/交换重确认
替换不重复/拒绝不动文件/复合键生长）、`MdlWorkspaceReaderTest#readKnowledgeRules*`、
`ModelingToolkitTest`（listBusinessRules 读文件 + 外组拒绝 + 退役守卫）、
`DataDynamicContextMiddlewareTest`（标题与空源回归）。

**对话式建模入口（ADR 0069/spec 058）**：modeling-agent 是通用 AgentScope 执行器。DataAgentConfig#MODELING_SCRIPT 每轮都发送，只放官方技能入口、覆盖官方默认行为的平台规则（Cube/View、问答对、Auto-pilot、用户描述、规则来源、关系基数、时间窗口）、文件与校验方式、工具已强制的边界（各一句）以及中文与回复写法；WrenProjectContextMiddleware#onSystemPrompt 注入项目身份与资料位置，并按 `ModelingTurnPurpose` 选择上下文：`ModelingTurnRules#forPurpose` 给出本轮任务要求与回复篇幅，自动建模和用户对话才附表来源与探查边界、命名候选关系和新增表，试问和用户对话才附逐表时间策略与时间条件写法，不注入平台建模状态/阶段。工程文件清单同时说明空目录、有无业务文档、采样结论所在位置，自动建模与文档更新轮次据此跳过官方技能 Step 1–4 中的工程检查（context show、memory status、翻找 raw/）；建模与问数的每次模型调用末尾追加中文输出提醒（`WrenQueryContextMiddleware#LANGUAGE_REMINDER`）；建模 Agent 的会话压缩按消息数与 token 数单独设置（`DataAgentConfig#MODELING_COMPACT_TOKENS`），避免多轮建模在轮次中途触发摘要。WrenSkillsLocator 挂载安装版官方技能，技能不可用时经 wren_cli skills list/get 读取官方内容。文件预览由 SemanticModelingController#workspacePreview 分派原生 write_file/edit_file 与历史 patch_file/批量卡；确认卡展示实际前后内容与 diff，不宣称写入前已完成官方语义检查。ChatController#confirmModeling 复用原生 ConfirmResult 恢复工具执行。模型、关系、视图、SQL 定义模型与 Cube 由官方契约和技能指导，平台不强制资产推荐路由。最终发布是页面显式动作，草稿 build 不更新线上版本；原生 edit_file 展示实际变更内容。

以下遗留 HTTP 能力及历史 ADR 说明不代表当前 Agent 注册工具或固定步骤：


**语义视图（specs/011 M2 → specs/019 文件化，ADR 0027/0033；定位回归见 specs/035/ADR 0043）**：复杂
口径（跨表 JOIN/窗口/CTE/复合过滤）的 agent 首选载体（对齐官方 enrich-context sink 决策树）——建模
对话经 `create_view` 写 views/<name>/ 双文件（HITL 闸门 + scratch 三道预检 validate+build+dry-plan），
方言绑定风险由「工具描述函数对照表 + `requireViewSql` 黑名单附替代写法 + 发布链逐视图 dry-run」三层
机制化解；轻量口径仍可经 `write_file` 手工写入。事实源为工作区
`views/<name>/{metadata.yml,sql.yml}`（`statement` 块标量承载 SQL，`create_view` 渲染 `|-` 字面块；
建模对话经 `create_view` 写入并过 HITL 三重闸）。视图名与 model/cube 名经 `sanitizeIdentifier` 归一后
互斥；wren 引擎 `queryable_names` 含视图名，`官方 run_sql` 可直接按视图名查询。概览注入
`DatasetService#semanticViewsText` 渲染工程 `views/` 文件，每视图在名称与描述下附一行折叠、
超 400 字截断的 `SQL: <statement>`（上游 `_describe_view` 对齐：SQL 原文即视图的 schema，
问数模型免 describe 即得输出列；specs/020，ADR 0034）（`[KNOWLEDGE_BASE_OVERVIEW]`
「语义视图」小节；specs/019 §7 起以工作区文件为事实源；specs/037 起 REST 写侧与对话写侧同权——
`createView` 等 CRUD 在工作区锁内镜像写/删对应工程文件（文件写先于 DB 落库，
绝不单边写，ADR 0045））；
语义建模页视图卡片不变；业务术语不再是平台实体，见 14.1"业务术语"。

**派生模型（ref_sql 模型）**：`models/<name>/{metadata.yml, ref_sql.sql}`由官方工程解析；平台读取器解析refSql/refSqlPath，页面展示对应资产。当前发布规则以3.3和14章为准，平台不改写官方`target/mdl.json`，不把逻辑引用物化为物理表。spec129删除已退出发布链的RefSqlMaterializer及其测试；历史方案见specs/034、035和ADR0043，已由ADR0069取代。

**发布语义与状态机（specs/019 M2，发布链 v2）**：

- 事实源唯一：语义资产以工作区工程文件为准，HITL 确认写入即生效；发布 = 全量校验 + 快照 + 版本。
  BASELINE/SEMANTIC 双模式与 DRAFT 草稿已退役（DB 语义实体停止作为事实源）；specs/037 起读侧同源
  （模型/视图页签同读工作区）且 REST 写侧（视图 CRUD）同步镜像工作区文件，
  文件写先于 DB 落库，DB 与工作区不再分叉（ADR 0045）。
- 发布链（`MdlPublishService#doPublish`）：工作区对账与资产核查 → 连接选择/预检 → staging → 官方validate/build → SQL资产计划检查 → 存量Cube的SQL转换检查 → 已确认问题dry-plan → 原子快照。工程校验失败保留旧发布版本；失效问题暂不进入问答示例，不阻断模型发布。无平台ref_sql物化步骤；基础建模不生成Cube，存量兼容分支仍保留。
- 状态为 `NONE`、`DIRTY`（有待发布变更）、`PUBLISHED`、`FAILED`；`INITIALIZING` 只由已退出主流程的 `publishBaseline` 写入。
  首次发布失败进入 `FAILED`；已有快照时发布失败仍为 `PUBLISHED`，记录错误并保留旧快照和版本。空知识库删除全部工件并回到 `NONE`。
- 发布使用 `published.next` / `mdl.json.next` 预构建和原子替换；替换异常时恢复 previous 备份。
- 实例热加载不可行，发布成功后必须 `WrenQueryGateway#invalidate`，下一次查询重新 spawn。
- 业务规则与知识读取统一使用官方 get_instructions/list_knowledge；历史知识库不迁移，由上线前清理。

### 5.7 文档驱动语义增强（specs/014，ADR 0028）

当前 ADR 0068 流程：语义文档经 `DatasetGroupController#uploadKnowledge` 保存，上传不再自动调用
`DocEnhanceService#triggerAnalyzeQuietly`，避免旧版分析与通用建模 Agent 并行。助手通过当前工程 raw 资料和官方 enrich-context 技能完成增强。
以下为旧版手动兼容流程：增强失败只把任务置为 FAILED，不回滚文档。手动重跑和审阅端点位于
`/api/dataset-groups/{id}/modeling/enhance`，所有入口先以 ownerId + groupId 校验租户归属。

`DocEnhanceService#buildPrompt` 把当前表结构、关系、View 和组级业务规则与文档原文
同时交给模型；模型逐条返回 `NEW` / `PARTIAL` / `CONFLICT` / `COVERED`。`COVERED` 不落提案，
其余保存为 `DocEnhanceProposalEntity`（spec100 起不再产生 `TERM`），类型为 `BUSINESS_RULE` / `RELATIONSHIP` /
`CUBE` / `VIEW` / `MANUAL_FIX`。表和列引用在服务端重新解析；无法安全解析的 payload 降级为
`MANUAL_FIX`。同一 ownerId + groupId 下，PENDING 或 ADOPTED 指纹用于抑制重复提案。

采纳必须由用户在 `SemanticModelingPage` 的“文档语义增强”卡片逐条执行：Term、Relationship、
View 复用 `MdlSuggestionService` 的既有写入路径，Business Rule 由
`DocEnhanceService#createBusinessRule` **双写**（specs/019 §7）：先经 `MdlWorkspaceService`
写组工作区 `knowledge/rules/<sanitizeIdentifier(name)>.md`（问数生效面；同名文件自动追加
`_2.._99` 后缀，不覆盖既有规则），再保存 `SemanticBusinessRuleEntity` 审阅台账（同名校验、
ADOPTED 状态）；文件写入失败则整个采纳中止，DB 不留已采纳行。`CONFLICT` 与 `MANUAL_FIX`
只展示，不允许直接采纳。Relationship、View 采纳后标记 MDL DIRTY 并立即执行
`MdlPublishService#validate`，失败不关闭提案；Term 与 Business Rule 无需发布。规则注入经
`DatasetService#semanticBusinessRulesText` 按 ownerId 过滤组后由
`MdlWorkspaceReader#readKnowledgeRules` 按组分节（【组名】）渲染，
`DataDynamicContextMiddleware` 每轮加入 `[KNOWLEDGE_BASE_OVERVIEW]` 的「业务规则」小节。

不上传文档时，用户可把同样正文粘贴到建模对话。`MODELING_SCRIPT` 要求先调用
`list_modeling_state`、`list_terms`、`list_business_rules` 比较现状，再按内容形态选写面
（业务规则 → `write_file` 写 `knowledge/`；结构变更 → 模型/Cube/视图 YAML）；
已覆盖不重复创建、部分覆盖说明差异、冲突先询问。Calculated Column 直接写在模型 YAML 的
列上（`is_calculated: true` + `expression`），无需独立写入实体。

---

### 建模流程快照接口

`ModelingWorkflowController#snapshot` 提供 `GET /api/dataset-groups/{groupId}/modeling/workflow`：principal → modeling-agent RUN 鉴权 → DatasetScope → ownerId 校验，文件/JPA 调用位于 boundedElastic。scope 缺失、会话范围之外或他人知识库均拒绝。工程校验状态是平台文件，agent 不能通过 write_file/patch_file 写入。
`ModelingWorkflowService#snapshot` 逐表核对映射和基础模型文件。关联中断时，工作台引导继续准备，开始自动建模前通过 `MdlPublicationController#mdlInitialize` 重试生成基础草稿。

已发布的知识库按当前数据集 ID 与发布目录对比，工作流返回未进入发布版本的表。数据集页与页头用同一个增量入口。自动建模产生模型草稿或当前批次的建模对话记录了结构校验通过时，普通问数进入草稿审阅，口径问数继续逐表起草、核对和验证。对话有待确认工具调用时直接恢复本轮对话。发布按钮仍执行完整发布校验。返回或刷新后按当前状态恢复，删除新增表时重新计算范围，发布覆盖全部新增表后收起指引。历史导入记录独立保留。

### 管理员表同步

全局管理员经 `AdminTableSyncController` 配置单表同步。`TableSyncWorker` 调度任务，`TableSyncTargetStore` 保存目标连接。目标表由人工建表，Python 执行器只向源发送固定 SELECT。按日或按月的任务可在配置 JSON 中保存一个源端等值条件。筛选字段由源表元数据校验，值绑定参数，目标 DDL 只使用勾选列。日期试查用实际筛选条件取所选日期列的至多三条样本。执行器逐期查询匹配行，日期列无索引时查询可能扫描源表。专用目标镜像按业务周期替换，目标行和进度按全量或单个日／月分别事务提交，行数和体积上限也按事务计算。目标表按照既有授权流程关联到知识库。执行边界见 [ADR0154](docs/adr/0154-table-sync-manual-ddl.md)。

新任务默认使用符合规则的源表名，执行器按任务保存的目标名检查同步标记和表结构。任务详情从已有配置投影列名、类型、筛选和日期规则。预览生成建表 SQL，执行查询按周期构建。目标命名见 [ADR0160](docs/adr/0160-table-sync-target-naming.md)。

日报计划滚动刷新前两个完整日，月报计划支持每月刷新上月或每日刷新上月和当月。月报频率存放在现有任务配置，可调整普通源索引而保留任务字段映射。调度、写入和目标表身份继续使用既有数据库结构。

## 6. 知识图谱（已停用）

知识图谱构建链路已停用：平台不再从知识文档与数据集 schema 中提炼实体/关系三元组，跨表关系与
Schema Linking 职责由 Wren 语义层承接（`relationships.yml` / Cube / View，见 3.2 与 5.6）。
时间线：上传自动建图先于 2026-10-04 废弃（ADR 0038）；随后手动构建与查询链路一并停用（ADR 0040），
不再是任何现行主流程的一部分。

代码与数据表保留（未删除）：`dataset/KnowledgeGraphService`（`triggerBuild` / `semanticContext`）、
`KnowledgeGraphController`（`/api/dataset-groups/{id}/kg`）、`knowledge_graph_*` 系列 JPA 表、
前端 `KnowledgeGraphView`/`KgBuildConfigModal` 与「知识图谱」Tab——仅供历史数据查看，
日常建模与问数不经过该链路。

---

## 7. 会话管理与沙箱

### 7.0 通用建模工程权限边界（ADR 0068）

建模仍免容器沙箱，但不能使用任意宿主文件和 shell。通用文件工具每次按用户/单知识库范围解析工程；原生技能读取复用 Harness，不允许借工具参数跨工程或选择全局连接。ModelingHitlMiddleware 管写权限确认，官方技能管 Grill/Auto-pilot 的业务澄清，二者不合并。官方 build 修改草稿 target；线上快照仅经显式平台发布更新。官方 memory store 的标准 NL/SQL 文件经发布后由 MdlCatalog#confirmedExamples 读取，问数复用现有官方召回链，不再要求平台专用 verified/validation_id 标记；问数反馈保存策略仍遵循 ADR 0065/0066。

### 7.1 会话隔离与并发

- `gateKey = MsgContext.canonicalKey()`，由 (channelId, userId, agentId, conversationId) 决定——
  每用户每会话互相不可见的实现。
- chatui 通道默认 `DmScope.PER_ACCOUNT_CHANNEL_PEER`：conversationId 流入 `MsgContext.group`，
  实现 ChatGPT 式多会话。
- `HarnessGateway#withGatedTurn/withGatedStream`：同一 gateKey 同一时刻仅一个 turn，以 using 在完成、错误和取消时关闭 lease；交互准入繁忙明确提示，不静默丢弃。
- `contextKeyToSessionKey`：gateKey→sessionKey 内存映射；启动时 `restorePersistedMainSessions`
  从持久化会话存储恢复（平台库 `session_registry` 表，受 SessionResetPolicy 新鲜度过滤）。

ADR 0078：`ChatController#stream/send` 在问数执行前经 `ChatCapacity#execute` 分配单进程/每用户执行或等待名额，建模豁免；SSE capacity 通知 queued/running。等待不创建沙箱、不占工作线程，支持等待和执行超时。排队后执行仍复核当前知识库权限。`ChatCapacity.Lease#operation` 使 Python 真实退出前保留预算。其他通道不经过 ChatController 的该准入。资源门锁不替代租户隔离，也不是多副本全局预算。

### 7.2 会话状态持久化

- 对话上下文：每轮结束由 ReActAgent 写入框架 `AgentStateStore`。`AgentStateConfig` 在 MySQL 使用平台库 `dataagent_agent_state`，生产缺表或身份列非 binary 排序规则时拒绝启动；H2 使用实际 HOME 下按数据库 URL 摘要隔离的 JSON 文件。自定义 Bean 可替换默认存储，Redis 协调不是默认状态存储。建模 HITL 的
  `replyId` 和 `ToolCallState.ASKING` 同样保存在该状态中，刷新后由 session 探测接口恢复卡片。
- 重置/删除：`SessionAgentManager` 清理框架状态，展示历史不能替代 Agent 上下文；重启时必须保留匹配的平台库、持久 HOME、工作区、附件和模型主密钥。
- 会话元数据：`SessionStore` 落平台库 `session_registry` 表（JPA；网关启动时经 `restorePersistedMainSessions` 恢复 MAIN 会话路由）。
- 长会话控制：toolResultEviction（4000 字符驱逐大结果，run_python 豁免）+ compaction（80 触发/保留 20）。
- 斜杠命令：`/new`（新 conversationId）、`/reset`（清当前会话历史）、`/identity`、`/dock_<channel> <id>`（身份链接）。

### 7.3 每用户沙箱

`web/workspace/UserSandboxRegistry.java`：

- 键：`(userId, agentId)` → 一个长存 Docker 容器（镜像 `dataagent.sandbox.image`，
  内置 Python3 + pandas/matplotlib/scipy/numpy + Noto CJK 字体，`--network=none`）。
- `borrow()` 取用（无则创建并启动），`peek()` 只读探测（UI 文件树避免冷启动），
  `invalidate(userId, agentId)` 失效重建（userId 传 null 时对全用户生效），下次 borrow 重建容器并投影最新共享层。
- 空闲回收：`dataagent.sandbox.idle-ttl-min`（默认 15min），轮询 `eviction-poll-sec`（默认 60s）。
- ADR 0078：默认最多 16 容器；满额按 LRU 驱逐无活动 lease 的空闲容器，跨 key 驱逐移出 compute 以避免死锁。Docker exec 用 setsid 进程组支持取消，Python 的 timeout 使用 foreground；沙箱镜像需同步更新。控制记录通过 `UserControlFilesystem` 按当前用户隔离，避免读取框架记录时批量启动沙箱。
- 工作区投影：容器启动时把宿主机共享层 `shared/agents/{agentId}/` 下的
  `AGENTS.md / skills / subagents / knowledge` 只读投影进容器（`subagents/` 仅在
  `dataagent.agent.subagents-enabled=true` 时被 harness 加载，见 12.1）。
- 网关注入：`HarnessGateway#attachUserSandboxContext` 把该容器设为
  `SandboxContext.externalSandbox`（SandboxManager Priority-1 获取路径），
  保证 agent 执行与浏览器工作区 API 读写**同一个容器**。
- **免沙箱 agent**：`HarnessGateway#setSandboxlessAgents` 登记的 id（当前 = `modeling-agent`，
  由 `DataAgentConfig` 启动接线）在 `attachUserSandboxContext` 中直接跳过 borrow——既不创建
  容器，也不受 Docker 不可用影响；其装配期同样不设 `DockerFilesystemSpec`（无沙箱 spec → 无
  SandboxLifecycleMiddleware 与兜底 defaultSandboxContext），显式设 `LocalFilesystemSpec` +
  `GroupScopedMemoryNamespace`：本地文件系统命名空间按每轮 `DatasetScope` 分域，长时记忆
  （MEMORY.md / memory 日账本 / consolidation 状态）落在 `"kb-<groupId>"` 子目录，不同知识库
  的建模对话互不可见（specs/029、ADR 0039），工作区为独立空目录
  `~/.agentscope/dataagent/workspace-modeling-agent`（守卫
  `HarnessGatewaySandboxlessTest`；免沙箱决策见 ADR 0025）。
- **部署约束**：注册表是 JVM 内存态，多副本必须按 userId 做 sticky LB，
  否则两个 Pod 会为同一用户各起一个容器（见 `DataAgentConfig` javadoc）。

### 7.4 长时记忆体系（harness 内置管线，2026-10-05 调研）

两个 agent 共用同一套 harness 长时记忆管线（平台侧零配置即全开）：`MEMORY.md`
（consolidation 合并后的结构化记忆）+ `memory/YYYY-MM-DD.md`（flush 日账本）+
`.consolidation_state`（合并进度指针）。写入三通道：模型主动 `memory_save`、
`MemoryFlushMiddleware` 每轮结束后 LLM 抽取追加日账本、`MemoryMaintenanceMiddleware` +
`MemoryConsolidator` 按 ≥30min 最小间隔合并重写 MEMORY.md；读取是每轮无条件行为：
`WorkspaceContextMiddleware#onSystemPrompt` 把 MEMORY.md 包进 `<memory_context>` 注入
system prompt（空记忆时为空标签）。排查助手"重复犯错"先看该段注入内容，注意分通道：
建模走 `logs/LLM-modeling.log`、问数走 `logs/LLM.log`。

| | 问数助手（data-agent） | 建模助手（modeling-agent） |
|---|---|---|
| 载体 | per-`(userId, agentId)` 容器**可写层**（无 volume；宿主机只投影只读共享层，见 7.3） | 宿主机 `workspace-modeling-agent/`（免沙箱本地文件系统，见 7.3） |
| 隔离 | `IsolationScope.USER` 用户级：跨全部知识库共享同一份 MEMORY.md（聊天请求 groupIds 只进 DatasetScope 用于工具可见性与动态上下文注入，不参与记忆路径） | 知识库级 `kb-<groupId>`：跨库物理隔离（specs/029、ADR 0039） |
| 持久性 | 随容器销毁丢失（空闲 `dataagent.sandbox.idle-ttl-min` 回收 / 服务重启清空 registry / marketplace 审批 `invalidate`），属"容器会话内滚动记忆" | 磁盘持久，同库跨会话长期有效 |

问数助手跨库共享是已知且可接受的现状（硬事实每轮由 [DATA_SOURCES_OVERVIEW] 等动态注入，
记忆只是偏好性软背景，且容器短命使共享窗口有限）；若后续需对齐知识库级隔离，路径为给
`DockerFilesystemSpec` 增加与 `LocalFilesystemSpec` 同名的 `namespaceFactory` 扩展点并复用
`GroupScopedMemoryNamespace`——调研全文见 specs/029 附录（2026-10-05）。

---

### 7.5 会话历史、附件与沙箱生命周期（ADR 0060、spec 052）

- 个人会话管理（ADR0169）由 SessionHistoryService#updateMetadata 维护手工标题与置顶，SessionController#batchDelete 逐条清理。SavedQueryController 独立保存每轮问题与主题，按最近使用排序，删除历史不删除收藏。AnswerFeedbackController#statuses 校验会话归属后，按批读取当前用户的 AnswerQueryMemory 文件快照，不加载消息正文。
- 展示：数据库 `session_history/session_message` 提供列表与消息分页；索引器从本地引擎日志补齐，列表不访问 Docker。
- 共享数据源授权的用户存在/管理员判断依赖 `runtime.auth.UserIdentity` 只读契约，由 `UserStore#exists/isAdministrator` 映射现有用户存储；每次读取当前角色，不新增身份缓存、账号副本或权限来源。
- 管理查阅（spec121、ADR0141）：`AdminConversationController` 默认分页展示全体用户的主会话，可按用户、标题和活动日期筛选。详情按轮返回已保存的提问、最终正文和当时知识库快照；spec136/ADR0148增加已有反馈及视觉回看。AdminHistoryPresentation仅投影图表/持久图片引用，图表接口校验同会话工具位置和图表owner，图片校验owner/session且仅允许图片类型；普通资源接口所有者边界不变。反馈一页批量只读，失败不阻断正文；不返回原始工具记录、不重新执行、不改变已读状态。管理员维护（spec122）经 `GlobalAdministratorController` 单独增减角色，`JpaUserStore` 在事务中保护最后一位管理员。带管理员声明的 API 凭证需通过当前数据库角色校验，撤权后旧凭证不再有管理员权限。
- 管理历史分类（spec143）：`HistoryAssistant`优先按会话gateKey中的明确路由标识分类，缺路由时仅对旧公开agentId回退；内部UUID、未知/自定义助手归其他。`AdminHistoryOverviewController`与`AdminHistoryQueryService`的overview/users/export共用assistantType筛选，默认query，支持modeling/dashboard/dataease/all（dataease为数据集建仪表盘，标题取DataEase对话记录中的仪表盘名，未生成时取数据集名）；USER计数用语随类型变化，全部用户去重，统计仍按会话最后活动而非单条消息时间筛选。
- `ConversationHistoryTitles`优先用会话选库快照中的知识库名，仅知识库所有者可回退当前名称；看板只读单个小型asset元数据。`SessionHistoryService#refresh`在现有有界后台索引中更新展示title；转录未变化或缺失也可更新标题，消息正文、原生上下文和活动时间不变。对象删除/缺失显示明确回退，管理列表请求不扫描文件。长用户源码默认折叠、始终纯文本；普通问数侧栏、授权、发布和会话保留策略不变。
- 管理检索（spec125、ADR0143）：`SessionHistoryService#indexBatch` 按有界批次补齐 `session_message.message_role/user_text`；正常投影写入时同步更新，仅 USER 保存检索正文。条件更新保护并发改写与删除。`AdminHistoryQueryService#page/users/export` 在数据库统一筛选标题/用户正文、所属用户与会话活动日期，聚合 USER 计数、稳定排序和分页；列表和摘要使用同一只读快照。正文整理尚未完成时返回 indexing 提示。CSV 超限拒绝并要求缩小条件，导出不包含对话正文。新接口仍校验当前全局管理员角色，旧列表 API 保持兼容。
- 续聊：引擎日志及工作区持久状态继续保留，数据库展示投影不替代引擎上下文。
- 附件：`session_artifact` 元数据加持久目录，所有者通过请求头认证读取；沙箱回收不影响已保存文件，删除或重置会话会清理附件。
- 图片展示：`Markdown` 保持渲染组件身份稳定，避免流式文字和滚动状态更新导致图片重新挂载。`AttachmentImage` 通过浏览器内存中的 `imageCache` 复用持久附件的在途下载和对象 URL，正文、右侧预览与放大图共享；超过容量时淘汰未被展示的图片，退出或重新认证时清空并取消在途请求。可覆盖的 workspace 文件仍在新预览挂载时重新读取。
- 执行：按用户和 agent 懒创建，活动租约保护回收；每次 Python 独立运行目录，最近输入有限恢复；容器资源和数量受限。
- 维护：容量保护、分段锁和分批孤立文件补偿已实施；正常历史保留任务见 ADR 0061，默认关闭并先试运行；多实例协调和对象存储尚未实施。部署参数与备份范围见 [会话与附件部署说明](docs/reference/session-history-and-artifacts.md)。

## 8. 共享层

本平台不提供用户自建/发布 agent 的能力：智能体与能力清单由平台内置——内置技能
`sql-analysis` / `chart-rendering` / `python-analysis`，内置子 agent `data-explorer` /
`report-writer`；技能可由管理员在工作区编辑（`AgentSkillsController`，`/api/agents/{agentId}/skills`）。
内置内容经共享层分发到每个用户的沙箱投影（见 7.3）。

**共享层单一事实源**：出厂内容只在 `src/main/resources/shared/`（classpath）维护；项目根 `shared/`
是运行态目录（已 gitignore），由 `SharedWorkspaceSeeder#seedSharedTree` 在每次启动时物化。
写入策略是三态的，簿记在 `shared/.seed-manifest.json`（relPath → 出厂内容 sha256）：

| 磁盘状态 | 动作 |
|---|---|
| 文件缺失或 0 字节 | 写入出厂内容（**0 字节自愈**——空 SKILL.md 会因 frontmatter 解析失败而从 `available_skills` 静默消失） |
| 与 manifest 记录一致、但出厂内容已变 | 覆盖升级（内置技能随版本演进） |
| 与 manifest 记录不一致（运营手改） | 保留不动 |
| 不在 manifest 中（历史文件） | 保留不动 |

manifest 尚不存在时（首次升级到该策略）执行一次性「采纳」：出厂路径全部按 classpath 覆盖，让历史漂移的
副本收敛。删 `.seed-manifest.json` 可重新采纳，删单个文件可只强制重新物化该文件。

---

## 9. 通道与主动外发

| 通道 | 实现 | 说明 |
|---|---|---|
| `chatui` | harness `ChatUiChannel` | 主通道，始终开启 |
| `dingtalk` | harness 扩展（可选依赖） | agentscope.json 中 opt-in |
| `webhook` | `runtime/channel/webhook/WebhookChannel` | 通用 HTTP 入站：HMAC-SHA256 签名（`WebhookSignature`）、IP 白名单；回包支持 callback / long-poll 两种模式（`WebhookCallbackController` `/api/webhook/**`，公开端点） |

**主动外发**：`OutboundTool`（预注册进每个 agent）+ `OutboundService`/`OutboundController`（`/api/outbound/send`）
+ `ChannelManager.deliver`。子 agent 完成时 `HarnessGateway#tryDispatchAnnounce` 在请求者 gate 上
调度一轮 agent turn，把 announce 文本送回来源通道/用户。

---

## 10. 认证、权限、审计与用量

分析云群组授权（ADR0162、ADR0183）在主题「成员与权限」维护。列表先用后端登录账号查群组授权，再在数据库分页，全局管理员直接查主题。单主题、列表和批量角色读取群组授权失败时告警，只使用原有个人和公开权限。权限按最高角色合并，排队后仍复核。

`IamDirectorySource#readSnapshot` 读取 `iam.resource_permission_group`，经 `iam.group_user_relation` 和 `iam.user` 解析登录账号。群组存在即启用，项目 ID 为空。缺失、空白、超长或有歧义的账号跳过并计数，异常群名显示群组 ID。用户状态字段不参与判断。`IamGroupService#syncDaily` 与全局管理员手动同步共用单实例互斥。远端只读事务完成后才在平台事务内替换快照，失败保留旧快照。存在旧版项目群组授权时拒绝替换，避免同号群组误继承。授权独立保存，移出成员或删除群组在成功同步后收回相应继承权限。

### 知识库共享（ADR 0077、0116）

`PublicKnowledgeBaseService` 仅允许当前全局管理员设置库的publicQuery，默认关闭，配置与审计同事务；已登录用户获得QUERY，显式MANAGE优先，统一列表与Wren排队后复核。关闭全员使用不删除显式成员授权。公司部门筛选由KnowledgeBaseMembershipService提供，批量授权保存具体人员快照，不随调岗自动变化。

`UserDirectoryImportService` 只按唯一账号补姓名公司部门，预览为默认，不导入密码/BI角色；保留平台ID与权限。`UserProfileController` 仅返回本人显示资料。新用户由BI首登按普通角色创建。

`AuthController#accountLogin` 在DATAAGENT_BI_ACCOUNT_LOGIN_ENABLED显式开启时接收客户端账号并签发平台JWT，不校验BI会话；用户已明确接受该信任边界，不能称作可信SSO。新模式关闭票据入口；未开启时保留原prod票据行为，生产仍禁密码。前端仅显式BI入口或无旧凭证的首次进入读取同源username/account，userName不作为账号，已有过期凭证需重新登录。按 [ADR0137](docs/adr/0137-fixed-login-token-lifetime.md)，JWT 从签发起固定 24 小时。`SessionGate` 到期后引导用户重新认证，受保护接口按签名中的到期时间校验。

`KnowledgeBaseAccessService#requireQuery/requireManage` 统一 QUERY/使用与 MANAGE/管理权限；创建者和当前全局管理员拥有管理权限。列表先按 ACL 过滤再分页，成员变更与审计同事务提交。QUERY 与 MANAGE 共用 DatasetGroupPage、DatasetDetailPage 和详情路由；DatasetGroupController#detail 使用 QUERY 投影返回相同的数据集/字段结构及服务端 canManage，QUERY 不读取未发布业务文档，DatasetService#previewForBrowsing 限制 QUERY 预览为20行并在读取后复核授权。写按钮仅管理用户显示，原 getGroup/get 与写接口继续要求 MANAGE；建模、发布、连接配置、问答对管理及成员管理不放宽。旧只读页面地址重定向到统一详情，KnowledgeBaseBrowseService 的已发布投影保留兼容。

`ConversationScopeRegistry` 按用户和会话持久化最近选择，并按用户消息保存实际范围快照。`ChatController#resolveGroupScope` 限定普通问答零/单库、建模单库；多库或全选拒绝（普通接口 400，SSE 返回 error 帧），历史多库必须重新选择，零库对话不提供 Wren 工具；`ChatTurnScope#accept` 在框架会话锁内复核并接受范围。`WrenQueryAccess` 查询共享库而不替换操作者；官方 MCP 调用与工具发现经 `WrenInstanceRegistry#callAuthorized/listToolsAuthorized` 在排队结束后再次授权。

知识库模型和数据归创建者，会话、历史、沙箱、附件及反馈状态归操作者。点赞 SQL 样例进入该库的官方 memory，保存和索引通过 `WrenPublishedProject#locked` 按知识库串行执行；不把草稿混入已发布查询工程。当前官方 Wren 建模、问数语义边界不变。

`KnowledgeBaseOperations` 跟踪运行操作、导入表及 CLI 进程，删除时停止相关操作；`KnowledgeBaseDeletionService` 持久化删除日志并支持重试。ADR 0078 在此基础上增加上传准入和 ChatCapacity，而非来源截至 32c6d292 时的取消/忙提示。`WrenInstanceRegistry#withGate` 将工具发现和查询统一为每库公平有时限门锁，保留排队后授权检查；信号量限制 MCP 实例，关闭失败保留名额并重试清理。此预算不含所有 CLI 短进程。

- **认证**：`SecurityConfig`（WebFlux Security）：`POST /api/auth/login`、actuator health/info、`/api/webhook/**` 公开；
  其余 `/api/**` 需 JWT（`JwtAuthFilter` 校验 Bearer 或 `?token=` 查询参数，后者供 `<img src>` 使用）。CORS 放开（含 Vite dev 5173）。
- **外部 AI 客户端**（spec184、ADR0187）：`AccessTokenService` 管理每人一个的接入令牌，表 `dataagent_access_token` 只存摘要，签发或续期起 30 天有效，可撤销；`AccessTokenController` 供本人在“更多 → 接入 MobileWork”页面（`MobileWorkPage`）操作。`SecurityConfig.AccessTokenFilter` 只在 `/api/mcp/{主题 ID}` 识别它，身份只有 `SCOPE_ask`、不带角色；JWT 不能访问这个地址，接入令牌访问其他接口按未登录处理。
  `McpController` 是无状态的 MCP（Streamable HTTP）地址，只有 `ask_data` 一个工具，经 `ChatController#send` 走 `data-agent`，容量、授权复核、审计和会话存储不另做。取数期间每 10 秒发一次保活；取消通知或断开连接会停止提问；会话编号随答案返回、由模型带回。过期令牌仍可连接，但提问只得到续期提示；无权限、未发布和不存在的主题返回同一句话。`McpAnswer` 把超过 1500 字的答案按整段取舍，其余给出平台会话链接。`McpSkillController` 供登录用户下载该主题的 MobileWork 技能包（`GET /api/mcp-skill/{主题 ID}`，需 QUERY 且已发布），由模板 `mobilework/SKILL.md` 填入主题名称和说明，与工具同名，不含令牌和数据。
- **前端会话**：入口 HTML 自带品牌等待画面，覆盖前端资源加载、BI 免登和首次会话校验，页面或错误提示挂载时自动收起。`SessionGate` 在受保护页面挂载前通过 `auth.me` 校验缓存令牌；`auth.apiFetch` 统一处理同源 API 的 401，只有请求使用的令牌仍为当前令牌时才清除登录状态，显示“登录状态已失效，请重新登录”。登录接口及外部资源不触发退出；403 和网络故障保留会话，首次校验网络失败提供重试。BI 免登成功后由 `entryReturn.ts` 回到原来要打开的页面，只接受站内路径；没有原地址时去“新对话”。
- **授权**：`web/share/AgentAclService` + `AgentAccessGuard`：每个 agent 按 Tier（RUN/EDIT/…）鉴权，
  Controller 入口统一 `guard.require(userId, agentId, Tier.X)`。
- **agent 目录**：`web/catalog/AgentCatalogService` 合并全局与用户可见自定义定义，复用 Agent ACL；当前仍有创建/克隆兼容 API，详见 docs/reference/agent-definition.md。主建模/问数的固定工具装配不自动套用于所有自定义 Agent。
- **审计**：`web/audit/AgentActivityStore`（RUN_SESSION 等事件，`AgentActivityController` 查询）。
- **用量**：`web/usage/UsageStore`（每 turn 记录 userId/agentId/耗时，admin 端 `/api/admin/usage/...` 聚合）。
- **AI 草稿**：`web/ai/AgentDraftService`（聊天式生成 agent 定义，`/api/agents/draft`），语义建模页 AI 建议（`dataset/MdlSuggestionService`，经 `chatBlockingModeling` 转录进 `logs/LLM-modeling.log`）也复用它；直调模型时以与 DebugLoggingMiddleware 相同的 role/type/text 结构把输入输出转录进对应文件（见 2.3）。

---

## 11. 前端结构

设计基准候选、独立样板源码和评审截图仅保留本地并由.gitignore排除，不进入产品路由、正式构建命令或发布源码；正式设计说明、spec/ADR和验证报告继续版本管理，不能把候选样板视为已批准的整站主题。

spec137：`ChatPanel`将已选库的查看与切换按钮分开，`ChatPage`懒加载`KnowledgeDataPanel`并与工具详情互斥；宽容器并排、窄容器覆盖，浏览不改对话/选库或触发Agent。面板仅调用现有`getGroupDetail/getPreview`（QUERY），库详情按需取一次，样例只在进入指定数据集时取20行；字段复用详情，不预查其他表。切库/关闭取消请求并丢弃面板缓存，管理员也只有只读操作。问数侧栏可在新标签页打开当前知识库的数据集页；当用户对当前知识库具备 `MANAGE` 权限时，同时按库模式展示「管理口径 ↗ / 去建模 ↗」新标签页快捷入口（spec155）。侧栏和知识库卡片共用 `openKnowledgeWorkspace`，详情页继续执行自身权限检查。`DatasetGroupPage` 与 `KnowledgeWorkspaceShell` 在 `canManage && fileCount > 0` 时于概览、数据集、成员和设置顶栏常驻展示「建模对话」入口，一键切入建模对话视图；`/dashboards`（`DashboardLibrary`）接收 `?create=1&groupId=...&title=...&prompt=...` 自动预选知识库与标题打开新建弹窗，创建后将需求预填进 `DashboardsPage` 输入框，仍由用户手动发送。`DatasetReadOnlyTables`与原数据集详情共用表格，编辑行为仅由原详情页显式注入；未新增后端接口、存储或权限。

登录后或点击「新建对话」进入未指定库的空白问数页时，`ChatPanel` 触发一次默认选库，`ChatOptionsController#options` 优先选择用户已获查询权限且就绪的置顶库，回退到最近更新的可问数库。问数选库下拉按更新时间倒序，全局管理员的下拉可额外置顶一个库。全局管理员问数入口隐藏示例库，知识库列表可开启「显示示例库」（spec154）。指定库入口和历史会话按原范围处理，自动选库不预填推荐问题。`ChatPanel#handleSend` 按发送时的联网开关状态提交请求，开关在当前问数页面保持用户选择。网页来源仅显示本轮工具返回且正文引用的链接（spec120）。

`DatasetsPage` 的知识库列表采用浅灰渐变背景、白色卡片及按内容宽度适配的四/三/二/一列布局。卡片汇总数据集数量、创建者账号和创建日期。「全部」卡片视图在结果末尾提供虚线创建入口，与顶部按钮共用创建表单。搜索和排序继续使用服务端接口，`listGroups` 分批取得完整的授权结果，页面先按状态、权限筛选和计数，再分页展示。详情、管理菜单和提问沿用原接口与单库路由，提问可用性仍由 `canQuery` 决定，删除待完成时沿用重试入口。样式由 `DatasetsPage.css` 管理。

`DatasetGroupPage`采用紧凑数据工作台：成员管理和单库提问位于页头，编辑信息/事实表时间范围复用原动作并收进设置菜单；模型状态仍取workflow及query preparation。五列表格合并来源类型和来源路径，计数居中、直接查看及删除菜单沿用原路由/确认。独立`DatasetGroupPage.css`和dw-source避免空库导入卡片kw-source覆盖来源标签；未知行数不转成0，QUERY不显示管理入口，上传进度与恢复逻辑不变。

`workspace-overview.css` 为知识库、语义建模入口、例行任务和更多页统一背景、页头、面板、图标底座和状态色。它通过页面类限定作用范围。语义建模入口以表格显示线上版本、待确认事项和模型统计，数据行以间距和浅阴影分隔，支持悬停时上浮及系统的减少动态效果设置。窄屏可在表格内横向滚动。搜索按名称和说明匹配，操作根据管理权限分别显示「进入建模」或「查看模型」。

`ModelingHubPage` 使用 `DatasetGroupController#page` 在权限、搜索及删除状态过滤后分页。列表加载时保留表头，知识库名称和操作随分页结果显示。随后 `ModelingHubService#summaries` 只读取当前页的已发布模型统计及有管理权限的草稿变更、待确认数量，完成后复核授权。草稿变更数来自草稿与发布快照的文件差异，不计算工作流详情。

登录首页和「新建对话」共用 `ChatPanel` 的空白页布局，标题栏和内容区沿用入口页的浅色渐变，品牌行复用 `Brand`。新手清单按账号状态出现在输入框下方，在较矮的桌面窗口里收紧留白。起步问题卡先显示问题，再显示知识库名称和共享标记，点击后选中知识库并填入问题。

`MorePage` 以独立帮助区域与响应式卡片展示入口。帮助打开 `HelpPanel`，五个管理入口使用原路由且只对全局管理员显示。

spec126：`GlobalAdministratorsPage`用现有管理员/目录接口提供本地名单过滤、搜索选择添加和行内移除确认；保留服务端授权及最后一人保护，只展示接口真实成员/部门。`HelpPanel`用原生模态抽屉提供本地搜索/分类、四步任务进度与原三项操作；重新打开和重置失败留在面板提示，成功后才关闭跳转，不修改原新手状态或资源。

`DataSourcesPage`保留原列表与逐连接检测，增加名称本地筛选，主行固定密度，失败原因按单行展开并复用`ErrorNotice`技术详情；配置/删除收于更多菜单。`DataSourceFormModal`按连接信息/访问凭据分组，在主机旁说明服务器连接，保留检测修订、SSL/采样、编辑留空密码及成功后保存规则。`SessionsSidebar`不再展示未可靠跟随主聊天已读状态的圆点；当前会话选中、批量管理和后端既有已读接口保持。

spec138取代spec134的查询记录面板与失败/中断问题回填入口，避免重复展示和不区分原因的重问引导。SQL与数据仍通过原工具执行记录查看，知识库标签、错误说明、下载、图表和反馈保持。`WrenScopedMcpClient#callTool`保留成功查询完整回执及文件引用的同轮缓存修正，命中前仍逐次授权、失败不缓存；不再生成仅供记录面板使用的queryId/queriedAt，旧历史额外字段保持兼容，不迁移会话数据。

`ScheduledTasksPage` 通过占据标题下方可用空间的白色面板展示未开放说明、日历插画及既有对话与知识库入口。空间不足时页面随内容滚动。页面不调用任务 API。

品牌由`Brand`/`BrandMark`复用同一SVG，侧栏（含收起态）、助手回答、登录入口与浏览器favicon一致；favicon由Vite处理部署前缀和内容哈希。`SessionsSidebar`历史列表独立滚动，批量模式的全选仅作用于已加载会话，底部删除栏固定并保留原确认/部分失败处理。业务术语按spec117并入语义建模“语义模型”页签的业务规则视图（`## Naming conventions`小节）；`BusinessTermsPanel`与`/terms`接口保留但页面不再挂载；旧`SemanticConfigPage`仅跳转，侧栏不再保留独立术语项。QUERY只读线上版本，MANAGE改草稿并经整个知识库草稿栏发布；编辑状态通过onEditingChange传给共享`DraftBar`的editingBlocked，保存/取消或离开编辑页后解除，不拆成独立发布流程。功能图标由`Icon`/`ProductIconPaths`统一，导航默认线性、选中实心，使用`currentColor`和24px网格；任务用calendar，设置和耗时图标含义保持。

上线前交互小修：`ChatPanel`只在用户停留底部时跟随回答，向上阅读保留位置并提供“回到最新”，历史分页保持原阅读锚点；内容和视口尺寸变化由局部观察器处理。问数和建模输入均保护中文组合输入，完成的回答可复制。回答底部“文件”合并查询数据和分析文件，可在侧栏分别预览与下载；表格保持居中、只改善可读性，不改值或精度。`EChartsBlock`对读取和渲染失败显式提示，已有表格结果才提供对应入口，重载仅GET已保存图表，不重新执行SQL。`ErrorNotice`在聊天、数据源和文件入口先显示可行动的中文提示，常见凭据脱敏的技术详情默认折叠；不改后端错误原文或SSE协议。

> 当前 SemanticModelingPage 使用四个显性入口：数据与资料、对话建模、检查与发布、查看语义模型。移除主页面独立关系推断/文档增强/DB 视图编辑；可选问题使用可增加行数的表格。聊天占主体宽度，文档紧凑显示保存状态；资产只读浏览包含模型、关系、ref_sql、视图、Cube、knowledge 和 MDL/发布快照。

ADR 0063：建模页面移除 Cube 标签、推荐、编辑和图谱卡片，展示模型、关系、视图、规则与 MDL；问题录入/验证保持可选。

**当前交互（specs/054）**：SemanticModelingPage 直接提供对话，QuestionIntakeForm 为可展开的可选表格；验证与发布面板说明问题状态不阻碍发布。ChatPanel 最终答案下方将复制与 AnswerFeedback 评价图标合为工具条（正确/不正确），以可悬停、聚焦或点击展开的“评价说明”保留普通问数/分析的提示差异；发送/停止按钮原位切换，首页和对话不常驻键盘提示。反馈保留主题紫色选择态和持久化反馈结果；不使用整块卡片和表情符号，状态、样例保存失败及重试均保留，不逐条确认工具 SQL，不阻塞下一轮问数。SSE `done.answerId` 取自原生 `AgentResultEvent` 的结果消息 ID，刷新后使用历史消息 ID 恢复反馈；`sessionKey` 仍是 conversationId。内部答案查询声明工具不展示在用户轨迹中。具体存储及权限见第 3 章。

`ModelingHitlCard` 对 `write_file.files_json` 展示一个业务方案卡，业务说明优先、逐文件完整内容折叠且复用 `ReadableCode`；按钮一次采纳整套方案或退回调整。批量卡不调用单文件 preview 接口，不提供未预检的直接编辑；调整由 agent 重新提交完整方案。单文件卡保留既有预检和编辑。采纳仅写入草稿，卡片明确引导后续问题验证、结果确认和发布，不把文档定义说成人员已验收。SSE 协议不变。

建模问题入口使用 `QuestionIntakeForm` 可增删行表格；`ModelingQuestionsPanel` 将问题 SQL 修正、模型修复提议与移出验收分开，并在操作后刷新流程快照，提供发布入口。人工编辑只操作问题实例，模型修复仍由现有建模对话和 HITL 执行，详见第 3 章与 specs/051。

React 18 + TypeScript + Vite SPA（`frontend/`），构建产物进 `classpath:/static/` 由后端托管。

页面脚本在 `main.tsx` 按页加载。外框（`AppShell`）内各页的样式有互相借用，因此由 `appStyles.ts` 按固定顺序合成一个文件（`vite.config.ts` 的 `manualChunks`），新页面的样式也要登记在里面，`app-styles.test.mjs` 会检查；创作页不在外框内，只加载自己的样式。`WebConfig` 让文件名带哈希的 `/assets/**` 缓存一年，`index.html` 每次重新读取。

- **页面**：
  - 聊天：`ChatPage`（SSE 消费 `api/chat.ts`，`ChatPanel`/`ToolCallBlock`/`EChartsBlock`/`AnswerFiles`/`Markdown` 渲染），`OntologyChatPage`
  - 配置：`configure/`（DatasetsPage、DatasetDetailPage、DatasetGroupPage（左侧导航：文件/知识图谱（已停用，历史展示）/树结构目录/语义建模；独立「关系说明文档」视图已删除，上传统一为建模页「上传语义文档」，specs/028。第五 Tab「语义建模」= 独立全屏路由 `/configure/modeling/:groupId`；`AppShell` 隐藏全局会话侧栏。specs/041 / ADR 0050 将聊天置于建模主区域，右侧为问题清单及阶段引导，顶部固定“查看模型”切换资产工作区；旧资产 URL 与选中位置保留。模型/派生模型/视图复用 `AssetYamlBrowser`，MDL 页提供当前结构图及草稿/发布工程快照。文档语义增强提案移入术语与规则详情）、SemanticConfigPage、SkillsPage、SubagentsPage、ToolsPage、ChannelsPage、SettingsPage）
  - 管理：`admin/`（Overview、Agents、Users、Channels、Instances、Sessions、Usage、Config、Debug）
  - 其他：Login、Profile、Workspace、Usage、Appearance、UserBindings
- **MDL 可视化与确认**：`MdlPublishPanel`（YAML diff + 验证/发布）、`RelationsPanel`（字段级只读 ER 图，spec106）与 `ModelingHitlCard`（写工具确认/调整；文件写工具 `write_file`/`patch_file` 走专用变更卡——服务端预检结论、行级 diff 折叠、全文/替换文本编辑、重新预检，specs/019 §5，行级 diff 由 `utils/diff.ts` 自实现）；关系确认卡使用 `ReadOnlyRelationGraph`，保持只读语义。
- **API 层**：`frontend/src/api/*.ts` 一一对应后端控制器（chat/datasets/datasources/knowledgeGraph/semantic/semanticModeling/ontology/sessions/…）。
- **工作区**：`WorkspaceFileTree` + `WorkspaceEditor` 经 `AgentWorkspaceController` 读写用户沙箱文件。

---

### 新手引导（spec104）

首次进入和重置后均显示四项新手任务：准备数据、完成建模并发布、问第一个问题、用"继续分析"完成一次分析。`OnboardingService#status` 按当前用户自有的知识库判定前两项，公共和共享知识库仍可用于问数和起步问题；后两项是 `ChatController#recordOnboarding` 在带知识库的问数请求、已确认参数的分析请求开始时于 boundedElastic 上记录的里程碑，失败不影响对话。状态存于 `dataagent_user` 的 `onboarding_*` 列：首次读取时记开始时间；按 Asia/Shanghai 自然日，当天为 `full`，次日起 `collapsed`，满 7 天或"不再显示"后 `hidden`；首次全部完成时记 `onboarding_completed_at`，当天保持 `full` 显示完成卡片，次日起 `hidden`；"重新打开"清除关闭标记并重计 7 天，保留首次完成时间和里程碑；已完成用户重开当天可见完成卡、次日隐藏。`OnboardingController`（`/api/onboarding`）只读写当前登录用户自己的状态，一次性提示 id 仅限 `follow_ups`、`analysis_params`。

前端 `api/onboarding.ts` 仅为同一登录令牌复用在途请求，按请求修订忽略迟到响应，以登录令牌为键缓存一份状态，供 `ChatPanel` 首页的清单与起步问题（可查询的已发布知识库的 spec103 推荐问题，最多 3 个，列表独立于当前选库，点击即选中题目所属知识库并填入问题，不足 3 个时用上传数据、关联外部表入口卡补足；没有可查询知识库时显示空状态）、`SessionsSidebar` 底部折叠入口、`AppShell` 挂载的 `HelpPanel`（现有更多页中的"帮助与引导"入口）以及回答下方的 `OnboardingTip` 共用。清单第 1 步并列"上传文件"和"新建数据源"，分别深链到 `/configure/datasets?create=1`、`/configure/datasources?create=1`；数据源连接测试失败时提示可先上传文件。

### 页面逐步指引与内置示例数据（spec105、ADR0122）

第 1、2 步只按用户自己拥有的知识库判定；所有用户首次与重置后均显示完整四步，共享库仍可用于问数。首页第 1 步只有"开始第一步"，由它进入逐步指引。

`state/guidedTour.ts` 保存指引位置，页面用 `tourSignal` 上报真实发生的事，每一步等待一个信号，已经发生过的信号会跳过对应步骤（如没有待整理字段）；不使用定时器，也不代替用户点击。`GuidedTour` 按 `data-tour` 标记找目标控件，遮罩只留出目标；目标不在屏幕上或处于等待阶段时只显示状态卡，不遮挡页面。建模点击步骤由 `tourLocksDraftDrawer` 按当前账号、知识库和步骤约束 `DraftBar`：收起并限制重开草稿浮层，避免覆盖目标；等待或退出引导后恢复正常查看，不改确认和发布状态。位置经 `OnboardingService#saveTour` 存入 `dataagent_user.onboarding_tour`，退出后保留，可从帮助面板继续。

`DemoDataService`（ADR0134）从应用类路径提供固定的示例订单、示例客户 Excel，默认可用。IDEA 和镜像共用模板，前端取文件后复用普通上传、建模、确认与发布。可选的只读 `demo_commerce_v1` 源由 `enabled` 和密码启用，和上传示例独立。新空库导入当前模板，已有完整旧批次保留且仍可使用，不向不完整的旧批次补入新数据。系统源仅允许两张已声明的表，归属与 QUERY/MANAGE 边界沿用 ADR0122/0124。

初次成功导入时，`DatasetService` 按文件内容识别平台内置示例，给空知识库设置示例标记。全局管理员可在「更多 → 公共知识库」人工修改标记或配置问数置顶。示例标记控制管理员发现入口的展示，库和数据仍沿用 QUERY/MANAGE 授权（ADR0157）。

`OnboardingService#reset` 只重置调用者自己：清除进度并写入 `onboarding_reset_at`，此后第 1、2 步只计这之后创建的知识库，已有知识库和数据不动。

### 当前建模工作台（ADR 0069、0075、0076）

`SemanticModelingPage` 按权限分流：MANAGE 默认进对话，列表的「查看模型」打开同库工作台。知识库卡片在新的浏览器标签页打开概览。单库的概览、数据集与详情、建模、成员和设置共用 `DatasetGroupPage` 与 `KnowledgeWorkspaceShell`。通栏显示「知识库 / 库名」和按模块切换的动作，「知识库」在本标签页返回列表。关系图、业务规则、问数优化、公共视图、资料与只读工程页归在「语义模型」。未发布空库的首批上传或关联成功后进入首次建模对话，已有数据的库补充数据后留在列表。部分失败保留导入结果和继续建模入口。关系图和建模对话依据字段确认、助手运行、待确认口径和当前工程检查显示下一步。关系图和对话的发布引导打开「变更与待办」审阅单，最终由用户明确发布。旧发布链接在同一路径跳转到关系图并打开审阅单。只读用户可浏览线上关系图、规则和已确认问答。对话与工作台通过右上角入口切换，复用同一个 `ModelingChatPanel` 实例；显式资产链接和旧地址继续定位模块（`?asset=modeling` 进对话、`?asset=qa` 进问数优化）。口径确认在对话内办理，顶栏的待处理入口也能查看和定位未审阅改动。每轮助手结束后页面自动以该轮开始时间标记改动（`/draft/items?since=`，累积到关闭高亮或切换范围），工作台把未看的标红、看过的标灰（已看记录存浏览器），与线上对比仍为黄色；只有 QUERY 时进 `SemanticReadOnlyWorkspace`，以只读模式使用同一工作台看线上版本。模型与关系经 `semanticSnapshot` 统一草稿（`/mdl/view`，仅 MANAGE）和线上（`KnowledgeBaseBrowseService#browse`，校验 QUERY）两种数据。语义模型页签是 `SemanticWorkbench`（spec117）：关系图自带可收放对象目录。目录、画布和检查清单的技术名都从开头显示，画布卡片最多预览两行。零关系的独立节点按可用画布宽度排列，选择目录模型或画布节点进入同一字段详情。模型检查把实际校验、规则和字段问题列为待核对，未关联模型作为使用建议，单表可独立问数。独立使用标记按账号和知识库保存在当前浏览器，让对应模型退出关联建议和计数，并在表属性提供恢复入口。检查入口直达字段说明、规则归类与编辑、关系配置或资产核查与验证；未关联模型的助手入口预填同库关联候选评估，用户确认发送后在建模对话中开展。模型详情以业务名和完整技术名标识对象，分段展示可搜索的字段、表属性和关联规则。用户点入单字段详情后编辑说明和属性。单条规则展示实际关联字段与规则文件章节，原文可展开。匹配到的文档段落可预览并跳转资料。业务规则使用单页分组索引，六个官方小节可定位和跨组搜索。空态展示新建入口和文件骨架。右侧切换字段和原文，文件位置与线上差异可展开，未归类条目按选定目的地移入草稿。中间为关系图（`workbenchLayout#layoutOverview`：模型为不展开的紧凑节点，连线两端标 N/1，位置只存浏览器；双击进入 `focusOf` 聚焦视图，左侧为多对一指向它的模型、右侧为它指向的模型；字段在抽屉中按普通列、日期列、衍生列、关联分组，关联字段只从 `relationships.yml` 展示；“规则与原文”另读业务文档正文 `BusinessDocumentService#content`）或业务规则视图（`ruleText`：按 `knowledge/rules/*.md` 的二级标题分组，页面句式解析成列，句式外的保留原文，自建标题归“未归类”可移到官方小节），右侧抽屉编辑。MANAGE 在草稿上直接修改：字段说明（写 `description_source: user`）、语义角色 `semanticType`、同义词 `synonyms`、显示名 `displayName`，衍生字段增删改，关系增改删，规则增改删与移动，整份模型 YAML 编辑；均经 `/draft/items`（`COLUMN`/`RELATIONSHIP`/`SEMANTIC`）或 `/draft/edit` 写同一草稿，YAML 文件在工作区锁内先过与助手相同的写入门禁（`DraftReviewController#gate` → `ModelingToolkit#previewChange`），助手运行中拒绝。“问助手”把对象上下文预填到建模对话。建模对话每轮的 `TurnResultCard` 提供“在语义模型中查看”，工作台按 `/draft/items?since=` 标出该轮改动。关系图右下角的草稿胶囊与草稿审阅共用变更数据，可定位条目和开关画布高亮。单项撤销进入草稿审阅，确认后按文件恢复，放弃全部作用于整个草稿。模型 YAML 窗口支持行差异和带行号的校验反馈。同一画布工具区提供缩放、适应、自动布局与全屏。紧凑布局（`AppShell.css`）：两级面包屑在宽屏隐藏、更深的压低，左侧主菜单通常默认展开，进入任一单库页面时切换到库内目录（`state/embedded#isKnowledgeWorkspace`）。手动收放只在本次页面运行期间生效，优先于页面默认值。登录进入对话首页时默认展开，点击「新建对话」时恢复默认展开状态。桌面侧栏的收放按钮在底部，展开时位于用户名右侧，收起后图标悬停或键盘聚焦会高亮并显示中文标签。当前模块由目录选中态标示，窄屏从目录按钮切换。版本菜单可打开工作草稿、线上只读或版本对比，共用顶栏的模型检查直接打开问题列表。全屏内提供模型检查、版本和草稿审阅入口。独立运行和门户 iframe 内均显示 DataAgent 品牌，侧栏收起时只显示品牌图标。建模对话页以对话为中心：每轮回复下方列出 AI 建模结果，待确定的口径以对话内卡片出现，试问在问数优化页签（spec117：建模流程不再试问，下一步卡显示推荐问题），助手写出的 SQL 与口径由用户核对后确认，确认正确的才会召回（不自动试运行、不查询数据），在顶栏草稿入口或对话结果卡走同一发布校验；确认、改写或归档问题时，修订号在工作区锁内递增，发布在工作区锁内读取要覆盖的修订号（`MdlQuestionStore#locked`、`MdlPublishService#doPublishLocked`），避免发布期间确认的变更留下"待发布"却无差异可发布；若仍出现该状态，草稿栏提供"重新发布"。文档修改后自动排队一条文档更新请求。助手按官方技能直接修改草稿，发布为显式操作，官方工程校验失败保留旧快照。问数始终使用已发布工程。

MANAGE 从「查看模型」打开草稿工作台，版本菜单提供线上只读查看与差异对比。普通列和日期列通过详情中的编辑入口修改，仅提交改动的属性。字段详情的四组列表独立折叠，收放状态在当前浏览器标签页按模型保留。衍生列新增与编辑共用 `CalculatedColumnDialog`，宽屏在详情左侧居中，空间不足时在页面居中。`CalculatedExpressionEditor` 支持软换行、字段名或显示名补全、字段与函数插入和撤销。表达式格式化在浏览器完成，保留 SQL 词元。字段修改沿用 `COLUMN` 草稿编辑和 Wren 校验。

spec149 在建模工作区独立显示字段整理和准备清单，准备期间暂停呈现历史对话及自动滚动。字段摘要复用字段详情接口判断哪些字段待确认，可打开指定表或直接进入待确认筛选。所有未确认表均全选且无待判断字段时，`confirmScreeningSelection` 重新读取范围并调用现有逐表确认接口。部分写入失败时刷新已保存的状态，继续确认只处理剩余表。字段确认完成后在同一位置切换到准备卡。准备卡复用资料页的 `BusinessDocumentReader`，按需读取当前草稿正文。准备卡按钮和「开始自动建模」指令共用同一套保存与检查，Tab 仅填入指令，用户发送后才执行。会话切换保持助手任务与输入，重新进入时按用户消息还原对话轮次、工具明细和已确认口径。首次建模的草稿明细集中在草稿面板，后续维护保留最近一轮的改动入口和关系图对照。首次发布经草稿栏进入原有发布流程，完成卡根据线上版本和问数准备状态提供「去问数」。已发布知识库由 `getModelingPrompts` 从当前 MDL 草稿生成本地话术，`ModelingChatPanel` 按用户选择填入输入框，由正常发送动作启动建模。问数输入框不做指标、维度联想。

首次草稿在字段与口径已确认、助手空闲且已有自动建模或口径确认改动时，可在工程记录缺失或因草稿更新过期的情况下进入发布审阅。此时发布页将检查列为发布时执行，实际失败的检查在审阅单中显示具体问题。最终发布由用户触发，`MdlPublishService#doPublishLocked` 始终对当前草稿执行完整校验。

工程与快照复用建模路径下的工程参数，由 `KnowledgeEngineeringPage` 独立加载草稿与线上文件。审阅对照保留文件路径，编译 MDL 沿用管理者权限，QUERY 从已有发布浏览接口读取允许访问的业务知识。事实表时间范围集中在设置页，建模准备自动门禁保持有效。

`SemanticModelingPage` 通过知识库卡片接口一次获取访问权限、库名和发布版本，工作台关系图收到结构化模型即显示。工作流、待确认项及字段状态独立加载，发布仍需这些状态和草稿检查就绪。原始模型文件和线上对比数据在图加载后补齐，高级内容在展开时挂载并复用已取到的工程快照。

问数优化、公共视图与资料按 spec140 采用紧凑页头和对象详情分区。`ModelingMethodFlow` 的四步是说明，不代表实时进度；`QueryCoachPanel` 保留逐题和批量处理、口径确认与SQL核对，新增问题和MDL/规则以对话层展示。`SemanticAssetsPanel` 分用途核查、工程文件与问题验证，手动起草仍交给原助手；自动整理仍未开放。`ModelingMaterials` 复用字段范围与多文档接口，以业务文档和数据表页签进入各自的目录和详情，展示字段范围和文档状态；替换/删除沿用原接口，setup布局保留。`BusinessDocumentReader` 点击后才通过现有 `getDocumentContent` 读取当前草稿正文（MANAGE），支持Markdown、Word提取正文、目录和查找；关闭/切库忽略旧响应，不复制持久存储、不改变发布或查询链路。

`MdlQuestionService#decide` 在发布锁内完成确认，发布会等确认结束，确认的问答一定进入这次发布。

`SqlQaExampleService` 保留独立 SQL 示例的结构化编辑和点赞索引失败回滚；草稿修改/删除在工作区锁内递增修订号。已有 `knowledge/questions/<id>.yml` 的 SQL 是确认结果投影，只读展示并提示回到问题列表修正/移除，禁止旧接口绕过版本检查与重新确认。

语义资产展示普通/ref_sql 模型、关系、视图、Cube、knowledge 及 MDL/工程快照；SQL 问答对区由 SqlQaExamplesPanel 管理建模与点赞来源，修改/删除遵循来源生命周期，详情见第 4.2 节及 ADR 0075/0076。工具返回通过 WrenToolResult 中文结构化展示，原文可查看。

### 历史引导界面与兼容接口（ADR 0050—0055）

以下保留历史演进及兼容组件说明；其中阶段剧本、问题必填/逐题审阅、自动文档分析等已经被上述当前流程取代，不得依据本节恢复旧 Agent 注册或发布门禁。

ADR 0054 / spec 044：`MdlPublishService#validateQuestion` 在工作区锁内复用 `MdlWorkspaceReader#read`，将问题 SQL 与当时全部视图定义目录写入 `MdlQuestionStore.Receipt.evidence`。确认与拒绝保留原快照，旧凭据缺失快照时提示重验，不用当前定义冒充历史依据；视图变化仍使旧凭据过期。`ModelingQuestionsPanel` 就地展示定义 SQL、确认人/时间，直接应用确认接口返回的 Review，并用服务端 workflow 展示下一步。建模与验证清单复用 `QuestionIntakeForm`；显式提交后通过原生 SSE 发送一次，并经原生 HITL 后才成为已保存 YAML。

ADR 0053：原生拒绝可能保留历史 ToolUseBlock 的 ASKING 状态，已处理边界以非 suspended ToolResultBlock 为准。`ModelingHitlMiddleware#onActing` 排除已处理调用后继续委托原生 acting/reasoning；`ChatController#findAskingTools` 不恢复或再次确认这些旧调用。

`ModelingChatPanel#restorePendingProposal` 在消息流与确认恢复流结束后回读原生 currentSession，把已持久化的 ASKING 提案显示到当前回复；部分恢复流只含 done 时仍可继续确认。回读不执行或批准工具，也不创建另一套确认状态机。

ADR 0052 / spec 043：预检失败卡片可“让助手修正”，`ChatController#confirmModeling` 接收仅拒绝可携带的 feedback（最多 4000 字符），仍通过原生 ConfirmResult 拒绝当前调用。框架确认恢复不保存入站文本，因此 `ModelingHitlMiddleware#onAgent` 在本次 RuntimeContext 暂存反馈，`ModelingHitlMiddleware#onReasoning` 仅在匹配的原生 DENIED 结果生成后把反馈加入会话和模型输入，避免跨调用共享。新提案仍须 HITL 与写前门禁。`BusinessDocumentGuide` 使用紧凑状态栏与原生 dialog 全文预览，查看文档不挤占聊天高度；进度栏 300px，助手回复占满可用宽度。

ADR 0051 / spec 042：`BusinessDocumentGuide` 在建模主区顶部建议先上传业务文档，再提出分析问题，无文档仍可直接对话。`SemanticModelingPage#onUploadSemanticDoc` 按真实请求显示进度、成功文件名或错误，成功后更新已保存内容；刷新通过 GroupDetail.knowledge 恢复资料状态。文档保存与异步口径分析分别显示，全文在弹窗预览；更新上传替换当前内容。顶部显著“查看语义模型”入口标注模型/关系/视图/MDL 范围。

spec 041 / ADR 0050：`SemanticModelingPage` 的对话建模阶段以聊天为主区域，右侧显示同一批问题与下一步。顶部保留数据准备、对话建模、验证确认、发布导航，以及固定“查看模型”入口。模型/派生模型/视图/术语/MDL 沿用资产 URL，在独立详情工作区浏览，返回不卸载聊天或待确认 HITL。窄屏按上下顺序展示。

spec 045 / ADR 0055：无已登记问题、无待确认原生 HITL 时，页面先展示业务文档入口和批量问题表单，隐藏聊天及重复清单入口。显式提交后展示聊天并发送一次批量请求；恢复已有问题或待确认 HITL 时直接展示聊天。新增问题仅从表单进入，对话用于口径澄清和修正。助手通过原生 HITL 保存 `knowledge/questions/*.yml`，完善 SQL，并据此创建或复用视图。已登记清单仅展示实际保存的 YAML，修改和移除通过对话预填提交。移除采用受保护 YAML 的 `archived=true` 归档，`MdlQuestionStore#readQuestions` 忽略归档项，保留原文件与审计记录；已确认示例仍按当前有效问题过滤，不把归档问题作为发布示例。

`ModelingWorkflowService#snapshot` 将所有问题计入不完整、待验证、待审阅进度，所有未确认项进入发布阻断；`ModelingQuestionsPanel` 批量验证全部完整待验问题，各结果仍逐项人工确认。服务端重新核验所有未归档问题及工程结构；忽略历史分类，内容未变化的旧确认哈希兼容有效。模型/问题变化会使旧结果失效。

`ModelSnapshotPanel` 在 MDL 详情展示草稿和已发布工程文件及差异；现位于模型页的高级查看，工程 YAML 明确标注为工程定义，不冒充编译 JSON。`MdlPublishPanel` 展示业务变更和全部问题确认，技术差异折叠。阶段接口及问题查询/验证/确认接口沿用 `api/modelingWorkflow.ts`、`api/modelingQuestions.ts`，无 SSE 变更。问数始终使用已发布版本，HITL 文件修改确认与业务结果确认分开。


## 12. 配置与启动

> Standalone 构建使用根目录 mvn test / mvn package -DskipTests，前端在 frontend/ 运行 npm run build。requirements-wren.txt 固定 wrenai 0.18.0/core 0.8.2 及 memory-onnx（spec149 P0 由 0.15.0 升级）；服务实际 CLI 环境必须安装相同依赖。多语言模型首次下载需要网络，可用官方缓存，不自研词项降级。

### 12.1 关键配置（`application.yml`，`dataagent.*` 前缀 / `DATAAGENT_*` 环境变量）

平台增量带入 `dataagent.seed-demo-users`（默认 false，显式启用 Java 本地管理员初始化，不替代 SQL 初始化开关）和 `dataagent.cors.allowed-origins`（默认 `*`，部署时指定允许来源）。JWT 密钥拒绝空值、开发占位值及不足 32 UTF-8 字节的短密钥。本轮不覆盖现有 application.yml 或部署 profile。

| 配置 | 默认 | 说明 |
|---|---|---|
| `spring.web.error.include-message` | `always` | Boot 4 错误响应保留可操作原因；旧 server.error 配置已失效，不返回堆栈 |
| `spring.datasource.hikari.maximum-pool-size` / `minimum-idle` | `10` / `5` | 平台数据库单进程连接池。环境变量 `DATAAGENT_DB_POOL_MAX`、`DATAAGENT_DB_POOL_MIN_IDLE`。 |
| `spring.datasource.hikari.connection-timeout` / `leak-detection-threshold` | `30000` / `15000` ms | 连接获取等待上限和长持有告警阈值。环境变量 `DATAAGENT_DB_POOL_CONN_TIMEOUT_MS`、`DATAAGENT_DB_POOL_LEAK_MS`。66 的应用环境变量由 `runtime.env` 传入容器。 |
| `dataagent.jwt.secret` | dev 占位 | 生产必须覆盖（≥32 字符）。JWT 签发起固定有效 24 小时，到期重新认证。 |
| `dataagent.iam.jdbc-url` / `username` / `password` | 空 | IAM 资源群组只读 MySQL 连接，由 `DATAAGENT_IAM_JDBC_URL`、`DATAAGENT_IAM_USERNAME`、`DATAAGENT_IAM_PASSWORD` 设置。未配置地址或账号时定时任务跳过。 |
| `dataagent.iam.sync-cron` | `0 0 3 * * *` | `DATAAGENT_IAM_SYNC_CRON` 按 Asia/Shanghai 调度，`-` 关闭定时同步，仍可手动同步。 |
| `dataagent.report.url-prefix` | `https://dc.migu.cn/sdar/#/reportView?id=` | 相关报表地址前缀，后接报表 ID（spec172）；环境变量 `DATAAGENT_REPORT_URL_PREFIX`，留空则只显示报表名称、不带链接。 |
| `dataagent.public-url` | 空 | 用户打开平台的地址，含部署前缀，如 `https://主机/dify/dataagent`；环境变量 `DATAAGENT_PUBLIC_URL`。只用于外部 AI 客户端答案里的会话链接（spec184），留空则不带链接，改为提示到历史会话查看。 |
| `dataagent.workspace` | JVM cwd | 运行态工作目录 |
| `dataagent.agent.name` | `data-agent` | 自动生成 `agentscope.json` 时的 agent 名；系统提示词默认用内置常量，覆盖用 `DATAAGENT_AGENT_SYS_PROMPT`（见 4.5） |
| `dataagent.agent.subagents-enabled` | false | 子代理编排（harness `agent_spawn` / `agent_send` / `task_*`）。关闭可省下每轮固定约 6.2k 字符的 `## Subagents` 提示词段与相应工具 schema；**不影响网关、会话路由与聊天**（`buildSubagentEntries` 不读该开关），内置定义也不删（ADR 0009） |
| `dataagent.openai.*` | DeepSeek 地址/名称，Key 为空 | 启动模型（任意 OpenAI 兼容端点）；页面激活连接后以管理员选择为准 |
| `dataagent.openai.stream` | `true` | `DATAAGENT_OPENAI_STREAM` 可切换模型流式/非流式请求以定位上游 EOF；前端 SSE 协议不变，关闭流式不表示连接问题已解决 |
| `dataagent.dashscope.*` | Key 为空 | 没有 OpenAI 启动 Key 时的启动配置源；不是运行时故障回退 |
| `dataagent.model-services.encryption-key` | 空 | `DATAAGENT_MODEL_ENCRYPTION_KEY`：独立 32 字节 Base64 主密钥；未提供时在实际 HOME 自动生成 model-services.key，必须与库匹配备份 |
| `dataagent.dashboard.max-output-tokens` | 32768 | `DATAAGENT_DASHBOARD_MAX_OUTPUT_TOKENS`：看板单次输出上限，允许1024至65536且须符合模型服务限制；不影响问数/建模的连接配置或上下文窗口 |
| `dataagent.auth.password-login-enabled` / `auth.bi.enabled` / `auth.bi.shared-key` | true / false / 空 | `DATAAGENT_PASSWORD_LOGIN_ENABLED`、`DATAAGENT_BI_LOGIN_ENABLED`、`DATAAGENT_BI_SHARED_KEY`；prod 强制关闭密码、启用 BI，BI 与 JWT 采用独立密钥 |
| `dataagent.web-search.*` | Key 为空即关闭 | 问数逐轮授权搜索（spec120、ADR0140）：`api-key` 只读 `DEEPSEEK_API_KEY`，另有 `enabled`、`base-url`、`timeout-seconds`、`max-results` |
| `dataagent.dashscope.*` | — | 兜底模型 |
| `dataagent.sandbox.image` | `agentscope/dataagent-sandbox:latest` | 沙箱镜像（`docker/sandbox.Dockerfile` 构建） |
| `dataagent.sandbox.max-containers` | `16` | 单进程容器上限，满额驱逐空闲实例；环境变量 DATAAGENT_SANDBOX_MAX_CONTAINERS |
| `dataagent.upload.max-file-size` / `max-selection-size` / `max-files` | `50MB` / `100MB` / `10` | 上传单文件、整批及数量上限 |
| `dataagent.upload.max-rows` / `max-columns` / `max-cells` | `500000` / `100` / `10000000` | 解析规模上限 |
| `dataagent.demo.enabled` / `samples-enabled` / `jdbc-url` / `username` / `password` | `false` / `true` / `jdbc:mysql://localhost:3306/demo_commerce_v1` / `demo_commerce_reader` / 空 | 示例文件随包，默认可用；显式设置的 `DATAAGENT_DEMO_ENABLED` 环境变量兼容控制文件开关，可用 `DATAAGENT_DEMO_SAMPLES_ENABLED` 覆盖。只读源需独立启用和密码。 |
| `dataagent.dataease.enabled` / `base-url` / `public-url` / `username` / `password` / `folder-id` | `false` / `http://localhost:8100` / 空（同 base-url） / `admin` / 空 / `0` | DataEase 对话仪表盘演示（14.6a）；服务账号调用 DataEase，仅管理员可用。 |
| `dataagent.dataease.usage-dashboards` | `3` | 每个数据集最多读取几个已有仪表盘作为口径参考；`0` 表示不读，只按字段定义和预览样本生成。环境变量 `DATAAGENT_DATAEASE_USAGE_DASHBOARDS`。 |
| `dataagent.dataease.profile-concurrency` / `profile-timeout-seconds` / `outline-wait-seconds` | `8` / `15` / `20` | 认识数据集：同时读取数、查一个字段近 30 天取值的上限（秒）、出大纲前最多等待字段和样例的时间（秒），到时没读完的按未知处理。环境变量 `DATAAGENT_DATAEASE_PROFILE_CONCURRENCY`、`DATAAGENT_DATAEASE_PROFILE_TIMEOUT_SECONDS`、`DATAAGENT_DATAEASE_OUTLINE_WAIT_SECONDS`。 |
| `dataagent.dataease.templates` | `dataease/defaults-v2.10.15.json` | 图表模板，须从用户实际打开仪表盘的编辑器导出；自助报表二开编辑器用 `dataease/defaults-selfreport-20261219.json`。 |
| `dataagent.dataease.save-mode` / `directory-id` / `operator-ids` / `check-version` | `standard` / 空 / 空 / `2.10.15` | `directory-id` 只供尚未选过目录的旧对话首次保存，新对话在页面按当前项目选目录。`selfreport` 按自助报表编辑器的请求保存：新建一次 saveCanvas 带自助报表目录与管理/查看用户，修改先 checkCanvasChange 再 updateCanvas（不带权限字段），最后发布。 |
| `dataagent.dataease.sdar-url` / `bi-session-cookie` / `dev-bi-session` / `dev-de-token` | 空 / `easyBiSession` / 空 / 空 | 自助报表后端地址与登录 cookie。平台把用户的 cookie 转发给自助报表取当前用户、可选数据集与仪表盘管理权限，DataEase 调用用自助报表页面持有的令牌；`dev-*` 仅本地开发（非同域页面拿不到 cookie）经环境变量设置，不写入共享配置。 |
| `dataagent.upload.concurrent-files` | `8` | 单进程在途文件准入，允许 1—32 |
| `dataagent.chat.max-active` / `max-active-per-user` | `16` / `2` | 问数全局/每用户执行数 |
| `dataagent.chat.max-waiting` / `max-waiting-per-user` | `16` / `1` | 全局/每用户等待数 |
| `dataagent.chat.wait-seconds` / `execution-seconds` | `30` / `600` | 等待/执行超时 |
| `dataagent.query.layered-context` | `true` | 问数助手按分层上下文读口径问数知识库（spec168/ADR0171）；false 回到整份 MDL 上下文，看板助手不受影响 |
| `dataagent.wren.max-instances` / `call-wait-seconds` | `16` / `30` | MCP 实例数与每库门锁等待秒数 |
| `dataagent.openai.http-version` | `HTTP_1_1` | 默认模型协议，环境变量 DATAAGENT_OPENAI_HTTP_VERSION |
| `dataagent.dataset.datasource.*` | 本地 MySQL `data_agent` 库 | **上传数据集物理表所在库** |
| `dataagent.wren.*` | `wren` CLI / `~/.agentscope/dataagent/mdl` / `mysql` / 180s / 1800s | WrenAI CLI 与 MDL 产物根（拼装/validate/build/发布快照，specs/010 M2，见 5.6）；`profile`/`instance-idle-seconds` 供运行期 `serve mcp` 实例池用（M3，见 4.6/ADR 0020）。M4 起 `profile` 是默认回落值——外部数据源组的实际连接由快照内 `wren-source.properties` 钉入（`ext-<datasourceId>`，发布期解析，见 4.6/ADR 0021）。`executable` 默认值按平台探测：Linux 先查 `~/.local/bin`/`/usr/local/bin`/`/usr/bin` 再回落 PATH（`pip install` 后零配置），Windows 需显式指向 venv `wren.exe`；`skills-dir` 指向 wrenai 包内官方 skills 根（specs/022、ADR 0035，空值从 executable 位置推断，失效仅 warn 降级 CLI 通道）；CLI 与 serve mcp 两处 spawn 失败统一回跨平台安装引导（`WrenProperties#resolveExecutable`/`unavailableMessage`），集群部署前置见 `docs/guides/cluster-deploy.md` |
| `dataagent.analytics.enabled` | false | 预置分析库（tenant_storage_utilization / project_info） |
| `dataagent.expose-app-db` | false | 是否把平台元数据库暴露为数据源 |
| `dataagent.session.redis.*` | 关闭 | 分布式会话（HA 必需；多副本另需 sticky LB，见 7.3） |
| `spring.datasource.*` | 本地 MySQL `dataagent_platform` | 平台元数据（JPA）；h2 profile 切文件 H2，其他数据库需同步驱动和初始化 SQL |

Boot 4 HTTP JSON缓冲使用`spring.http.codecs.max-in-memory-size=50MB`；人员导入另有5000条和字段长度校验。只读模型先转成标准集合，避免Jackson2树节点跨Boot4 HTTP序列化器变形。

`DATAAGENT_BI_ACCOUNT_LOGIN_ENABLED`（默认false）启用同源客户端账号入口，替代票据入口；`username`/`account`读取不构成BI会话验证。私有prod配置应设置该开关，浏览器前缀在构建时用DATAAGENT_BASE_PATH确定。

### Wren 记忆依赖

`requirements-wren.txt` 固定官方 CLI 与 memory-onnx 依赖。在配置的 Wren Python 环境安装该文件；Wren 默认自动选择多语言 ONNX/lancedb，首次使用需要下载模型。可由进程环境设置 WREN_MEMORY_BACKEND=lancedb、WREN_EMBEDDING_BACKEND=onnx、WREN_EMBEDDING_MODEL=paraphrase-multilingual-MiniLM-L12-v2；实际后端以 memory status 为准，依赖缺失时即使设置 lancedb 也会降级。应用不修改外部 Python 环境，不自动安装依赖。

### 12.2 构建与运行

日常用 `python scripts/check.py backend --tests 类名`、`backend --unit` 或 `frontend --files 文件名` 选测；合并/发布前 `python scripts/check.py full` 保留完整验证。13个integration类独立标记，真实环境方法标记external；CI不按标签过滤。三个恢复类现为一个完整应用测试和两个真实JPA切片，原12项仍执行，详见[spec129](docs/specs/129-test-lanes-and-legacy-cleanup.md)。

独立应用自动验证由仓库 `.github/workflows/dataagent-ci.yml` 定义：同一次 checkout 先安装直接使用的框架模块及 BOM，再对 standalone 执行 `clean verify`，使用 npm ci 并保留测试结果。汇总门禁要求三个恢复的集成类实际执行，区分条件跳过与显式禁用。测试 JVM 的 user.home 隔离至 target/test-home；完整装配集成测试使用临时工作区、H2和外部沙箱客户端替身，不操作开发者容器。触发分支、结果查看及本地复现见[CI指引](docs/guides/dataagent-ci.md)。实际 GitHub 触发和远端必需检查以仓库设置及运行记录为准，不等于自动部署。

ADR0142/spec123新增独立六表离线镜像：deploy/bi-sync/extra_schema.py维护79列DDL及固定SQL，extra_sync.py按源读取当前快照/完整业务日，私有暂存、前后计数和多重集内容校验后事务替换业务数据及账本。独立源指纹、锁、控制表和02:15调度不改旧七表；Doris缺分区或监控空快照保留目标，状态明确源可用下界与缺失区间。新任务通过docker/bi-extra-sync.sh运维，不加入Wren问数链路，不自动建知识库/安装调度。spec127新增独立只读观测：`AdminBiSyncController#extra`在boundedElastic上调用`BiSyncStatusService#extraView`，`BiExtraSyncStatus#read`只读bi_extra_sync_control固定键及独立运行锁，校验owner并投影逐表水位/缺口/快照和最近操作，不读取源或业务数据。BI页面按基础7表、扩展6表切换；核验、部分补跑、带缺口成功不视为六表全量完成。加列须显式迁移，源只读；配置及现场步骤见[新增六表同步](docs/guides/66-bi-extra-sync.md)。

extra_sync#sync_job仅对已标记的源连接中断做有限重连，重抽当前业务日/快照后重新校验发布；不重连持锁目标或控制连接。源和目标网络等待适配大日分组及流式回压，错误清理不覆盖原始错误，状态保留安全的失败阶段/日期/错误码，禁止记录驱动敏感原文。

extra_sync#run 复核沿用逐日读取的持锁目标连接记录运行状态，成功状态与核对记录同事务提交，避免独立状态连接全程空闲后无法写入。同步仍用独立连接读取暂停标记。

spec115新增`docker/deploy-formal.sh`编排既有正式发布：整轮发布锁与拉取后源码锁、目标提交入口交接、`build-from-source.sh`本次结果文件及镜像ID/revision校验、容器Python/宿主Compose适配，再调用`formal-app.py upgrade`；同版本且健康时跳过构建/重启。网络直连仅在更新子进程内生效，构建沿用原代理；默认正式18080及持久配置不变。日志记录阶段与脱敏版本，不自动初始化、迁移或安装cron，不替代页面问答验收；操作及验证状态见[日常发布](docs/guides/66-daily-release.md)。

ADR0127/spec110补充轻量同步观测与退役：AdminBiSyncController只允许全局管理员读取GET /api/admin/bi-sync，BiSyncStatusService#view在boundedElastic上复用数据集连接，只读固定控制键和运行锁，输出截止日/最近作业/固定失败摘要，不访问源库、密码文件或Shell。任务持久化last_run及暂停标记，独立观察连接在安全点检查暂停并回滚未提交部分；pause/status/resume不依赖BI源连接。cron安装器remove仅移除自己的精确任务，不能等同于正在运行的任务已停止；知识库权限/删除与同步生命周期分开，数据和进度保留，恢复无需重新初始化。没有新增应用配置项。

ADR0125/spec109增加正式外置数据库模式：rehearsal-app.sh的external准备分支使用私有DB_ENV和独立应用网络，database-preflight.py按两JDBC地址验证，不假设mysql主机或旧平台库名；旧演练模式保留。formal-app.py创建独立正式目录/候选18081，经容器健康及预检后显式接替18080，失败尝试恢复旧服务，revert-service恢复环境而非数据库数据；正式模型配置重新设置，不复制旧测试工程。deploy/bi-sync独立任务固定7业务表与私有控制表，源只读、5维表事务刷新；ADR0126确定原39列投影，ADR0139/spec119扩展报表23列/仪表盘39列（七表95列），用持锁且已暂停的显式migrate追加字段、refresh-basics事务刷新五基础表，保留原任务归属与日志进度；源/目标结构异常拒绝，跨表DDL中断可续作，补齐前不允许resume。日志仍按既有项目+时间索引分段，日数据/计数账本/项目进度同事务，汇总核对后前进表截止日。全部操作类型同步，目标日志四列不能区分查看/导出，业务口径只称操作记录数。问数仍只经已发布Wren，sync不写平台元数据或语义工程；每日任务需人工验收后安装，详见[正式切换与BI同步](docs/guides/66-formal-database-and-bi-sync.md)。

ADR0118/spec104新增源码构建交付选项：docker/update-source.sh有限重试并仅快进指定分支，默认develop-2.0，可显式设置DATAAGENT_SOURCE_BRANCH，不自动切换分支；docker/build-from-source.sh从干净明确提交归档源码，在独立Maven/JDK17容器中构建全部本地依赖及前后端，封装应用镜像并静态预检，不启停业务。正式源码构建默认使用 Wren 0.18.0 基础镜像，应用镜像预检按 requirements-wren.txt 校验依赖。最终镜像使用application-entrypoint.sh从/opt/dataagent/app运行JAR，配置与data/logs在宿主持久根，构建/运行分离；业务控制见下述演练Compose入口。前端安装命令支持构建参数覆盖，原默认install保持不变，源码发布使用ci。临时库演练由rehearsal-mysql.sh生成独立Compose、随机密码和初次完整DDL，MySQL不发布宿主端口，应用后续通过专属网络连接，配置/数据不随更新重置，不复用Dify数据库；不替代正式两库交付。详见[源码构建指引](docs/guides/66-source-build.md)。

rehearsal-app.sh与compose.rehearsal-app.yml提供演练应用控制：固定应用image ID、当前UID/GID及socket附加组，加入已有演练库网络，宿主同路径持久目录和只读离线缓存挂载；prod validate/never、独立JWT/模型密钥，不复制开发凭据。start在真实Java前验证数据库/离线向量/兄弟沙箱读写，再等HTTP健康与账号入口；upgrade候选预检失败不停止旧服务，启动失败恢复旧镜像。回退仅应用镜像，数据库/文件/配置不回退；实际现场与正式并发能力另行验收。

`docker/user-admin.sh`提供该独立MySQL部署的固定人员搜索、账号/管理员查询和角色授予/撤销。校验项目与容器标签，通过容器内现有凭据执行；角色修改使用事务行锁、最后管理员保护与本地操作审计，不改变账号ID/密码/资料。已有JWT角色不会立即失效，必须重新登录取得新角色；保护范围仅为本脚本。操作见[用户管理指引](docs/guides/user-admin.md)。

生产旧系统可选用ADR0117/spec103的同容器运行环境：docker/runtime.Dockerfile提供Java17/Python/Wren与Docker客户端，docker/runtime-entrypoint.sh复用发布包依赖预检并exec前台Java；业务tar仍由操作者构建上传，原生bin/dataagent.sh保持不变。docker/dataagent-container.sh准备/挂载宿主持久根、独立模型缓存和宿主Docker socket，以操作者UID/GID及socket附加组运行应用，分析容器仍由现有框架管理。宿主与应用项目绝对路径必须相同，供宿主daemon解析shared绑定；不启动嵌套Docker，不把socket挂载当作宿主权限隔离。停止/替换仅针对项目路径标签匹配的应用容器，不清理业务目录。隔离演练可显式覆盖沙箱镜像和实例标识，默认生产值不变；持久根需核对实际挂载与可用磁盘，不能把小容量tmpfs当业务目录。该选项当前实施与本地验证中，66完整应用/BI/并发尚未验收，操作见[66指引](docs/guides/66-anolis79-next-steps.md)。

```bash
# 构建（含前端：自动安装 Node → npm build → 后端打包）
mvn package -DskipTests

# 格式门禁（CI 必过）
mvn spotless:check

# 沙箱镜像（一次性）
docker build -f docker/sandbox.Dockerfile -t agentscope/dataagent-sandbox:latest .

# 运行
java -jar target/agentscope-dataagent-*-exec.jar   # → http://localhost:8080
```

H2 种子账号：`bob/bob`、`alice/alice`（`data-h2.sql`，幂等 MERGE）。

根 pom.xml 的编译基线为 Java 17，本项目不依赖旧多模块 `-pl agentscope-examples/...` 路径。框架改动后先安装配套 harness/OpenAI 扩展，再构建本项目；默认 Maven 流程会构建前端，已有前端构建时可使用 skip.npm/skip.installnodenpm 参数跳过。保留原 Boot exec JAR，同时按 ADR0080 生成 dataagent-<version>.tar.gz，包含 bin/conf/lib。公共默认配置及 h2 profile 保留；私有 dev/prod 的 YAML/properties 同时由 Maven resources 和 jar 插件排除，分发仅带无凭据样例。dataagent.sh 通过共享启停锁、PID/启动时间/JAR 身份管理单实例，启动前用 check-wren.py 校验固定 Wren 依赖，再等待 HTTP 健康；停止不依赖 Wren。数据位于版本父目录 data/，日志位于当前版本 logs/。发布默认重建前端，可选 frontend/build.ps1 只是提前构建包装。步骤及脚本环境变量见 [单机发布](docs/guides/single-host-release.md)。部署步骤见 [并发与发布说明](docs/guides/platform-concurrency-and-release.md)。

SQL 演示账号初始化与 Java 管理员初始化是独立开关；`dataagent.seed-demo-users` 默认 false，不代表禁用 SQL 初始化。生产环境须明确设置初始化策略和数据库配置，不能根据旧文档假设默认 H2 或自动创建管理员。

### 12.3 首次启动自动生成的文件

```
~/.agentscope/dataagent/
├── agentscope.json          ← agent 定义（main=data-agent, maxIters=20）+ 通道配置
├── workspace-modeling-agent/ ← 建模助手独立空工作区（免沙箱本地文件系统；长时记忆按
│                               知识库分域 <owner>/kb-<groupId>/，specs/029、ADR 0039，见 7.3）
└── workspace/               ← 私有层工作区种子（WorkspaceScaffolder 生成）
    ├── AGENTS.md            ← data-agent 系统提示词（可编辑；分层见 4.5）
    ├── tools.json           ← MCP server 声明（构建期本地加载 override，见 2.6）
    ├── skills/              ← 私有层技能（example-skill 示例；内置业务技能在下面的共享层）
    ├── subagents/           ← 子 agent 定义（开关关闭时不加载，见 12.1）
    └── memory/              ← 运行时长期记忆（自动管理）

${cwd}/shared/               ← 运行态共享层（SharedWorkspaceSeeder 物化，已 gitignore）
├── .seed-manifest.json      ← 出厂内容 sha256 簿记（见第 8 章）
└── agents/data-agent/
    ├── skills/              ← 内置技能（sql-analysis / chart-rendering / python-analysis）
    └── subagents/           ← 内置子 agent（data-explorer / report-writer；默认不加载，见 12.1）

~/.agentscope/dataagent/mdl/  ← MDL 产物根：<groupId>/{project,published,mdl.json} + .wren/profiles.yml（specs/010 M2/M3；published/wren-source.properties 钉入组连接选择，M4）
~/.agentscope-dataagent/db.* ← H2 平台元数据库（用户/数据集/图谱等 JPA 表）
```

---

### 12.4 表同步执行配置

管理员先在 BI 数据开发手工应用 0152，在现有平台库创建四张同步元数据表。页面保存时验证目标连接及既有同步表。目标和源凭证存平台库，API 省略密码。Java 经子进程输入管道传递连接信息，Python 环境需包含 mysqlclient。授权和试运行见[表同步运维指引](docs/guides/configurable-table-sync.md)。

## 13. 关键类与文件索引

> ADR 0081 新入口：WrenQueryAccess（权限选择）、WrenPublishedProject（发布部署/官方索引）、WrenQueryContextMiddleware（项目目录）、WrenScopedToolkitMiddleware（调用作用域 Toolkit，经 WrenToolForwarder 执行）、WrenScopedMcpClient（原始 MCP 透传）、WrenInstanceRegistry#listTools（原生发现）。验收 fixtures 位于 docs/fixtures/wren-native/，30 个固定 SQL/标准结果用于执行对照，不能等同真实 LLM 准确率。

| 关注点 | 类（锚点） |
|---|---|
| 应用入口 | `web/DataAgentApp` |
| Spring 装配/模型 | `web/config/DataAgentConfig`（`builderBootstrap`、`openaiModel`、`dashscopeModel`） |
| 安全 | `web/config/SecurityConfig`（`JwtAuthFilter`） |
| Bootstrap 三阶段 | `runtime/DataAgentBootstrap`（`Builder.build`、`applyFileEntry`） |
| 网关/沙箱注入/并发门/announce | `runtime/gateway/HarnessGateway`（`runStream`、`attachUserSandboxContext`、`setSandboxlessAgents`、`withGatedStream`、`tryDispatchAnnounce`） |
| 聊天端点/SSE/HITL 恢复 | `web/api/ChatController`（`stream`、`confirmModeling`、`currentSession`、`buildInbound`、`toAgentFrame`、`toToolFrame`） |
| 动态上下文注入 | `runtime/session/DataDynamicContextMiddleware`（`onSystemPrompt`；M3 按组分流读 `MdlCatalog`） |
| Wren 问数工具 | `tools/data/WrenScopedMcpClient`（官方MCP只读工具）与 `tools/data/DataAgentToolkit`（`renderChart`） |
| Python 沙箱工具 | `tools/data/RunPythonTool`（`runPython`） |
| 图表生成 | `tools/data/ChartBuilder`（`build`、`applyMarkLine`） |
| 工具注册 | `tools/data/DataToolkitRegistrar` |
| 数据源注册表/种子 | `tools/data/InMemoryDataSourceRegistry`、`tools/data/DataToolkitConfig` |
| 数据集生命周期 | `dataset/DatasetService`（`ingest`、`associateTables`、`rebuildRegistry`、`relationshipsText`、`semanticTermsText`、`semanticViewsText`、`relationsFor`） |
| 文件解析/导入 | `dataset/DatasetImportService`、`dataset/parser/{ExcelParser,CsvParser,TypeInferrer}` |
| AI 字段描述 | `dataset/parser/SchemaGenerationService` |
| 外部库内省 | `dataset/DataSourceIntrospector`、`dataset/TableProvisioner` |
| 语义建模（M1） | `dataset/MdlSuggestionService`（`refreshRelations`、`confirmRelation`、`addManualRelation`、`suggestCubes`、`createView` 及 specs/037 工作区镜像写、`persistConfirmedRelation`）、`web/api/SemanticModelingController` |
| 当前建模与通用 HITL | `ModelingToolkitRegistrar#registerOfficialTools`、`OfficialWrenToolkit#execute`、`WrenProjectAccess#resolve`、`WrenProjectFilesystem`、`ModelingHitlMiddleware`；前端 ModelingChatPanel/ModelingHitlCard。旧 ModelingToolkit 仅兼容源码，不是当前注册工具链 |
| 文档语义增强（specs/014） | `dataset/DocEnhanceService`（`triggerAnalyzeQuietly`、`adopt`）、`web/api/SemanticModelingController`（enhance 端点）、`web/persistence/jpa/{DocEnhanceTaskEntity,DocEnhanceProposalEntity,SemanticBusinessRuleEntity}`、前端 `pages/configure/SemanticModelingPage` |
| MDL 拼装/发布（M2 → specs/019 v2） | `dataset/MdlPublishService`（`preview`、`validate`、`publish`、`deleteArtifacts`、`view` 只读视图）、`dataset/{MdlSeeder,MdlWorkspaceService,MdlWorkspaceReader,WrenTypeNormalizer}`（播种/工作区/读面）、`dataset/{WrenCli,WrenProperties}`、前端 `components/MdlPublishPanel`、`components/modeling/{SemanticWorkbench,workbenchLayout,ruleText,semanticSnapshot}`（`ModelsPanel`、`RelationsPanel` 已不挂载） |
| Wren 运行期（M3） | `tools/data/WrenScopedMcpClient`（`callTool`）、`runtime/wren/{WrenQueryGateway,WrenInstanceRegistry}`（`call`、`invalidate`、`resolveSnapshotProfile`）、`dataset/{WrenProfileHome,MdlCatalog}` |
| 外部源发布链（M4） | `dataset/MdlPublishService`（`selectWrenSource`、`writeWrenSourceProperties`）、`dataset/{WrenSourceProber,JdbcWrenSourceProber}` |
| 知识图谱（已停用） | `dataset/KnowledgeGraphService`、`dataset/SchemaTripleExtractor`（链路停用，见第 6 章） |
| 会话管理 | `runtime/session/SessionAgentManager`、`SessionStore`、`SessionEntry` |
| 会话作用域(知识库) | `runtime/session/ConversationScopeRegistry` |
| 每用户沙箱 | `web/workspace/UserSandboxRegistry`（`borrow`、`invalidate`）、`DataAgentWorkspaceConfig` |
| 工作区种子 | `web/scaffold/WorkspaceScaffolder`、`web/workspace/SharedWorkspaceSeeder` |
| ACL 鉴权 | `web/share/{AgentAclService,AgentAccessGuard}` |
| Webhook 通道 | `runtime/channel/webhook/WebhookChannel`、`WebhookCallbackController`、`WebhookSignature` |
| 主动外发 | `runtime/outbound/{OutboundTool,OutboundService,OutboundController}` |
| 会话/工具事件历史 | `runtime/session/SessionTurnParser`、`web/toolbus/{ToolEventBus,ToolNotificationMiddleware}` |

---

> 维护约定：修改主流程/装配顺序/工具链/数据模型时，必须同步更新本文档对应章节；
> 架构取舍（为什么这么做）写到 `docs/adr/`，本文档只描述「是什么」。

## 14. 建模与问数的当前运行约束

本章只写稳定的结构与边界；具体数值（上限、批量、文案）以代码常量和测试为准。决策原因见 [ADR 索引](docs/adr/README.md)。

### 14.1 建模 Agent

| 方面 | 当前行为 | 入口 |
|---|---|---|
| 技能 | 同版本官方技能，默认 Auto-pilot；挂载后关闭 CLI skills 通道；不加载 Cube 提案参考 | `DataAgentConfig.mountWrenSkills`、`OfficialWrenToolkit#command`、`ModelingHitlMiddleware#onActing` |
| 单行分类 | 复用或更新已有计算字段，新增沿用确认卡；表达式与字段说明、别名和取值语义都维护在模型列上，不另写同义规则。独立的业务定义与默认过滤仍按原用途维护 | `DataAgentConfig.MODELING_SCRIPT`、`ModelingTurnRules#CHAT`、`ModelingTurnRules#CONFIRM` |
| 文件范围 | `cubes/`、`views/` 不读不写；`models/<模型>/` 只允许官方文件；`knowledge/sql/` 不可写；平台文件与路径逃逸拒绝 | `WrenProjectAccess#path` |
| 文件写入 | YAML 先做语法检查，失败不落盘；可整体替换已有文件；所有工程文件写入直接进入草稿，不再弹出确认卡（ADR0111）；每次写入记入 `DraftChangeLog`（来源、用户、时间）；自动建模轮次在没有业务文档时拒绝写 `knowledge/rules/`；`knowledge/caveats/` 已停用（ADR0120），写入与编辑一律拒绝、允许删除，数据事实写入表或列描述，其余推断只在当轮回复列出 | `WrenProjectFilesystem#write/edit/delete/rulesGuard`、`ModelingHitlMiddleware#onActing` |
| CLI 执行 | 参数、Cube、memory store、时间门禁在工程锁前检查；未编译或模型/视图/关系/knowledge 文件比编译结果新时先自动 `context build`（`OfficialWrenToolkit#compiledMdlStale`），助手不单独执行 build、修改前不校验，改完只执行一次 `context validate --strict`；单轮 query 上限 `MAX_QUERIES_PER_TURN`；超时结束进程树 | `OfficialWrenToolkit#execute`、`ProcessWrenCli#destroyTree` |
| 草稿与建模结果 | 修改先进草稿，不单独审阅（spec092 §7）。每轮回复下方显示"AI 建模结果"：`DraftItemService` 把本轮写入（`DraftChangeLog` 中该轮开始后的文件）与已发布快照的差异拆成条目——模型（表/列说明的前后对比）、关系（按 name）、业务语义（rules/glossary/metrics 的 Markdown 条目）、注意事项（caveats 条目），依据为来源小字；可逐条编辑，关系、业务语义、注意事项可逐条删除，模型只能编辑；模型条目的字段变化也计入语义角色、同义词、表达式的修改（spec117）；无法拆分的整段内容按整段显示。口径清单（`calibers/*.yml`）的改动拆为口径条目（`DraftItemService#caliberItems`）：按口径列出条件、单位、说明、合并方式等的前后值与生成的 Cube 口径取值，表级改动（指标、范围、路由）合为一条，原地改名合为一条并列出仍提到旧名的规则文件；口径条目只读，编辑在口径页，不进入模型画布标记。顶栏草稿入口汇总全部条目、待你确定数和新示例数，发布前自动检查，仍有待确定项时提示并可定位或跳过；可放弃全部草稿；助手运行中不可发布或编辑；多人共用一份草稿 | `DraftItemService#items/updateModel/updateColumn/addRelationship/updateRelationship/updateBullet/moveBullet`、`DraftReviewService#review/discard`、`ModelingActivity`、`DraftReviewController`、前端 `TurnResultCard`、`DraftItemsList`、`DraftBar` |
| 需要你确定的部分 | 能确定的直接写入；只有会改变统计结果的歧义才经 `request_user_confirmation` 提问（2–4 个选项、首项推荐，每轮最多 3 题，待确定上限 10）。问题存于 `.platform/confirmations/`，不发布、问数不可见；助手空闲时以对话内卡片逐题展示（选项、自己写、不采用、稍后），最后一题后一起交还，不弹窗；去掉括号说明、空白与标点后相同的问题视为重复；只有实际创建的问题计入每轮上限，选项名多于规则原文时多出的（如"其他"）被忽略；外部表的候选关系也经此由用户确定后写入 `relationships.yml`，关系问题（`topic=relationship`）另有每轮 3 个名额；答复以 `purpose=confirm` 交还助手写入规则或列描述；未确定不生效、不阻止发布 | `ModelingConfirmationTool`、`ModelingConfirmationService`、前端 `ConfirmationCards` |
| 轮次用途 | 页面随请求发送 `purpose`：`auto` 自动建模、`document` 文档更新、`question` 问题处理、`confirm` 确认答复，无用途为用户对话；`ChatController#stream` 写入 `ConversationScopeRegistry#putModelingPurpose`，`buildInbound` 放入 `ModelingTurnPurpose`，用于修改来源、外部表查询许可、规则写入约束与本轮提示词分段（`ModelingTurnRules`） | `ModelingTurnPurpose`、`ChatController#trackModeling` |
| 业务文档 | 每库多份，存于草稿 `raw/docs/<名称>.md`，随快照发布；新增、替换（旧版本存 `.platform/docs-history/`）、删除均为草稿修改；只能由用户上传，助手只读；修改后页面自动排队一条 `document` 请求，连续修改合并为一条；问数不直接读取文档 | `BusinessDocumentService`、前端 `BusinessDocumentsPanel` |
| 入口与增量建模 | spec139：新表先在建模对话中查看字段摘要，按需打开编辑器逐表整理；setup说明失焦经现有confirm=false保存，纳入选择仍显式确认，保存失败保留输入并阻止前进，adjust沿用原保存/重建边界。全部确认后进入字段/内联时间范围/可选多文档准备清单（`?start=1`），完成准备后，点击按钮或输入「开始自动建模」才发送 `purpose=auto`。已有时间策略复用；默认策略先保存成功再启动，上传表/维度/无日期不显示时间区块，逐步引导保留单独确认范围动作避免遮罩阻断。准备时文档CRUD不排队助手请求；开始后在同一会话显示过程，可切到工作台查看模型。上传数据弹窗不再附文档；已发布过的库新增表时，运行上下文列出"本次新增的表"，助手只处理新表 | `SemanticModelingPage#startModeling`、`WrenProjectContextMiddleware#newTables` |
| 业务术语 | spec100/ADR0119：每库术语即工程 `knowledge/rules/naming.md` 的官方 `## Naming conventions`，约定写法 `- "术语"（同义词："甲"、"乙"）= 解释`。`BusinessTermService` 解析并经 `DraftItemService#appendBullet`/`#updateBullet` 写草稿（运行中拒绝、锁内复核 MANAGE），`BusinessTermController` 提供 `/api/dataset-groups/{id}/terms`；页面在语义建模“语义模型”页签的业务规则视图（spec117，与其他规则同一套条目编辑）；QUERY 只读已发布版本，MANAGE 看草稿对照并经同一草稿栏发布。问数随官方 `get_instructions` 读取，平台不注入；建模提示词要求 Naming conventions 写入同一文件且不改写已有条目。来自采样或业务文档的单列名称、别称、含义、单位和示例均留在列元数据，只有会改变查询行为的独立术语或约束才写规则。平台术语表的业务读写已退役，旧物理表及数据保留，测试术语暂不迁移（`docs/migrations/0096`）。 | `BusinessTermService` |
| 字段整理 | spec093：采样后、时间范围之前每张新表必须完成字段整理（`DatasetEntity.fieldScreeningConfirmed=false`，历史数据为 null 视为已确认）。`FieldScreeningService#fields` 首次打开时用一次模型调用按字段名、类型、采样值把字段判为业务、技术或不确定（模型不可用时全部为不确定并纳入）；纳入状态、判断理由与用户说明存于 `column_schema_json`（`ColumnSchema.included/role/roleReason/descriptionSource`）。事实表时间字段锁定纳入，多表同名字段提示为关联键，每表至少纳入 1 个字段。未确认时 `ChatController` 拒绝 `purpose=auto`。`MdlSeeder#reconcile` 只写入、只补回纳入字段；用户说明写为列 `description_source: user`，提示词要求原样保留。建模后在"资料"中按表调整：草稿模型即时删列、写说明，新纳入字段由 seeder 追加，记入 `DraftChangeLog`；删除前列出引用该字段的规则、关系与问题，保存后排队一条只重建该表的请求 | `FieldScreeningService`、`FieldScreeningController`、`MdlSeeder#reconcile`、前端 `FieldScreeningPanel` |
| SQL 词法 | 单条只读 SELECT/WITH，拒绝笛卡尔积写法，允许官方 LIMIT/OFFSET；建模、问数、问题验证共用 | `OfficialWrenToolkit#requireReadOnly` |
| 运行上下文 | 授权工程、服务时间、编译状态、工程文件清单（免逐级列目录）、按表来源的查询边界（上传表与外部表都不查询，上传表附总行数，ADR0135）、外部受限表时间策略 | `WrenProjectContextMiddleware#onSystemPrompt` |
| 建模查询硬约束 | 建模的任何轮次都不执行 query，上传表与外部表相同（ADR0135）；上传表时间列的起止日期由 `DatasetService#withDateRanges` 在上传时直连数据集库统计一次并写入字段描述，总行数由上下文列出；试问轮次只用 `dry-plan` 检查 SQL 能否生成，由用户在试问面板核对 SQL 后确认；该检查在时间门禁之前，被拒的查询不调用门禁模型；`dry-plan` 只编译不读数据，不过时间门禁。受限事实表的时间条件写法由平台按采样识别的列格式（`temporal_columns.format`）与数据源生成并注入建模、问数上下文：不补零文本用 `STR_TO_DATE`/`TO_TIMESTAMP` 转换后 `>=`/`<`，补零文本、原生类型与数字日期键直接比较，不用 LIKE；门禁放行结果在进程内按知识库、规则与 SQL 复用（1 小时、500 条），同一 SQL 在试运行、确认正确与问数间判断一致 | `OfficialWrenToolkit#refuseModelingQuery`、`OfficialWrenToolkit#refuseQueryInQuestionTurn` |
| 建模页与入口 | 左侧导航"语义建模"打开知识库列表，进入建模页后左侧切换为该库的建模目录；建模助手回复面向业务人员：只用中文、过程说明一句话、最终回复按轮次控制篇幅且不列文件路径与命令（`DataAgentConfig.MODELING_SCRIPT` 回复写法）；工作台左栏提供建模目录，库名、版本和建模对话在共用顶栏。存在待发布改动时，顶栏提示下一版本、变更和待办数量，点击进入审阅并确认发布。对话在用户位于底部时随内容（含异步加载的结果卡）自动跟随；每轮回复的叙述与工具步骤折叠为一行"建模过程"（运行中显示读取资料、确定口径、写入草稿、校验编译四个阶段与最新步骤），AI 建模结果在写入时即出现，最终说明完整展示；助手空闲且无待确定问题时，对话末尾显示"下一步"卡（首建可查看模型或发布，发布后可进入问数）；页面请求按序排队，助手忙时提示排队数；提交问题不跳页。试问：推荐 3 个问题（`QuestionSuggestionService#MAX_SUGGESTIONS`）或自由提问，以 `purpose=question` 让助手写 `knowledge/questions/<ID>.yml`，助手空闲后平台自动试运行；"确认正确"写入草稿 `knowledge/sql/<ID>.md`（source: user-confirmed），发布后可召回；"不正确"时可填写原因交给助手（以 `purpose=question` 发送，允许查询外部表，助手修正口径并重写、执行本题 SQL），或自行修改本题 SQL（`MdlQuestionService#correctSql`）；SQL 变化后题目为 STALE，平台自动重新试运行并隐藏旧结果。试运行与确认正确都过时间门禁；推荐问题在用户打开试问时才生成，要求单指标、至多一个维度的简单问题 | `ModelingHubPage`、`SemanticModelingPage`、`TrialPanel`、`MdlQuestionService#validate/decide` |

问数优化、公共视图和资料（spec151）共用铺满画布的工具栏、目录与详情。问数优化用待处理与问答示例库组织问题。单题、多题均从「添加业务问题」进入同一待处理队列，空队列且没有发布事项时直接在主区录入。助手尚未写入的问题暂存于当前用户和知识库的浏览器会话，写入后以工程记录为准。问题与示例目录可收放，业务口径和 SQL 在单题详情核对。SQL 阅读框按可用视窗调整高度，长 SQL 在框内滚动。手改从当前 SQL 工具栏开始，继续使用题目修订和 dry-plan。题目旁的「边聊边核对」打开绑定原题的对话。示例库按状态和来源筛选，从已确认示例设置首页推荐时，使用应用内弹窗核对新旧问题。公共视图以待处理和视图库分类，用途核查、问题验证和发布记录沿用资产审阅记录。资料分业务文档和数据表，目录可收放。文档名称和发布状态显示在目录。查找、阅读、引用和其他管理操作与新增文档共用工具栏，右侧主区直接显示正文。文档在独立正文区按需读取当前草稿，查找可定位命中，引用将文档名和所选原文带入建模对话。新增、替换和移除在目录显示草稿状态，文件变更共用草稿审阅。数据表显示物理字段、原始表头、类型、说明与纳入状态，支持搜索和按纳入范围筛选。范围调整沿用 MANAGE 接口、引用检查和未保存离开保护。并排对话也可携带当前视图或数据表。模块工具栏按集合切换、当前对象操作和模块操作排列。目录展开时由列表展示对象名称和状态，收起或并排时工具栏显示对象名。工作台顶栏和 `DraftBar` 审阅单共用每库发布状态。草稿按对象计数，待办分开统计。已知阻断提供定位或重新检查，发布接口仍完整校验。变更按业务对象合并工程文件，复用 `ModelSnapshotPanel` 查看文件的线上与草稿对照，助手改动的未查看标记留在变更里。待办复用口径确认、问答复核与视图核查／验证状态，说明发布影响，并直接定位到对应对象。发布仍使用现有校验。

问答和视图的当前对象菜单提供单条移除。目录的「批量处理」共用勾选、数量和移除操作。勾选独立于当前查看项，切换集合或筛选清空选择。批量确认逐条展示移除、下架及视图引用影响。请求逐项使用原有接口校验，部分失败保留已完成项，余下项需重新检查。建模对话将明确的移除命令转到同一确认流程，未指定唯一题目时先选题。题目移出沿用 `MdlQuestionStore#archive`，按修订及发布状态校验。归档保留问题定义与验收记录，释放活跃题目名额。草稿差异忽略仅保留历史的归档定义，已发布示例的移除则通过草稿发布生效。问数优化额外读取「待下架」的题名和状态，题目从可核对列表移出，并在示例库及草稿栏保留发布提示。
绑定题目的对话由 `CoachConversationIntentService#interpret` 根据当前阶段、同题最近对话和最新用户消息选择动作，模型调用无工作区工具。验收以已核对题目的修订号和 `MdlQuestionService#decide` 的结果为准，并刷新详情、对话题目卡及草稿信息。只绑定题目时先打开对照供用户核对。发布意图触发知识库草稿检查，最终发布仍由用户在窗口内确认。

问数优化的工作台和建模对话共用 `useQueryCoachData` 读取问题与方案。对话的单题请求通过 `modelingQuestionId` 绑定真实问题 ID，轮次范围随请求进入网关，获准执行后才保存供工具续跑使用。Wren 草稿只允许改指定题目文件并保留题干，仅用 dry-plan 检查 SQL。共享规则、关系与计算字段通过原有方案批准；单题补问在会话中继续。历史中的题目回执使用题目 ID 查询当前状态。宽屏左题右聊，窄屏切换区域，现有草稿栏负责审核发布。

问数优化和试问提交人工判定时携带已展示的题目修订。MdlQuestionService#decide 在规划前和写入锁内核对修订，过期操作返回 409。旧客户端仍可使用原判定协议。问数优化在单题详情常驻展示当前 SQL 的确认和调整入口，查看历史 SQL 或编辑时收起确认入口。确认后保留当前题，提示到统一草稿栏检查和发布。


工作台主区随可用宽度伸展，表单与代码放大层居中。宽屏的目录、关系图与详情各自滚动，窄屏的对象目录横向滑动，并排模式以按钮切换详情与对话。工程与快照从更多菜单打开。`ReadableCode` 使用现有 sql-formatter 按需格式化 SQL 展示，保留原文切换、行号与局部滚动。复制、编辑和请求使用原始内容。

`AdvancedModelingPanel`从建模专用左栏的「工程与快照」打开只读工程窗口，保留当前页签、画布与会话。工程文件通过 `ModelSnapshotPanel` 查看草稿、发布版本与文件对照，`CompiledMdlPanel` 通过原接口查看最近一次成功构建，业务规则按版本浏览。问数详情的「核对规则与版本」展示知识库级规则、编译 MDL 和已确认示例。模型 YAML 与公共视图工程文件共用全屏工作窗和带行号的源文件编辑器，保存分别沿用原 Wren 校验和视图核查流程。

公共视图的「视图库」读取线上快照，「待处理」根据草稿任务及线上资产的待下架状态生成。两份清单经 `SemanticAssetService#catalog` 在知识库工作区锁下读取，查看线上工程文件使用线上根路径。核查、验证及判定携带视图修订，删除携带影响检查的修订。验证只展开 SQL，原 SQL、展开结果和人工判定由 `AssetReviewStore` 保存，发布时固定为对应快照的私有记录。判定完成后按题显式保存问答，替换需核对现有题目修订。统一草稿检查可定位到待核查或待验证对象。

### 14.2 用户问题验证与问答召回

问答对只来自用户确认和问数点赞，基础建模不生成。流程：

1. 自动建模轮结束、流结束并从服务端会话恢复确认状态后仍没有待处理的确认卡（`ModelingChatPanel#finishTurn` → `onTurnDone(awaitingConfirmation)`；批量确认中途的 `done` 不触发；页面还有排队的请求，如"按新文档更新口径"，时推迟到该请求完成后）且编译成功 → `SemanticModelingPage` 弹出 `VerifyQuestionsPrompt`。表单预填平台推荐问题（`QuestionSuggestionService#suggest`，接口 `GET .../modeling/questions/suggestions`，只生成问题文本，失败返回空；受限表的日期优先取采样中时间列的观察范围 `sampledRanges`，外部表无需探查也能落在有数据的区间），可编辑、删除、新增；批量上限见 `QuestionIntakeForm.MAX_QUESTIONS`。
2. 提交后页面立即切到"检查与发布"，未写入的问题显示"生成 SQL 中"；请求仍排在运行中的轮次或待确认卡之后时显示排队原因和"去处理确认卡"入口（`ModelingChatPanel#onActivityChange` 的 `AssistantState`）；Agent 为每题生成并试运行 SQL，写入 `knowledge/questions/<ID>.yml`，`ModelingChatPanel` 在该文件写入成功时即刷新列表。
3. `ModelingQuestionsPanel` 左列表右明细；确认按钮在明细中，不要求先试运行（spec091）。试运行可选：`MdlQuestionService#validate`（先过时间门禁）→ `MdlPublishService#validateQuestion`。
4. 确认 → `MdlQuestionService#decide`（时间门禁）→ `MdlQuestionStore#decide`（只读/笛卡尔积检查与资产覆盖，写 `knowledge/sql/<ID>.md`，frontmatter `source: user-confirmed`；官方索引只把 `source` 转成标签、忽略 `tags` 列表，召回结果因此显示 `source:user-confirmed`）；确认绑定问题与 SQL 哈希，并由 `QuestionDependencies#snapshot` 在收据中记下 SQL 读到的模型和资产、基于它们的资产、相关关系和提到它们的规则条目（spec112、ADR0130）。`MdlQuestionStore#list` 把快照与当前草稿比对，有差异的已确认问答状态为 `REVIEW`（口径变更待复核），`QuestionDependencies#changes` 给出原因；没有快照的历史收据以已发布版本为基线。试问面板提供"仍然正确"（重新确认）、"按新口径让助手重写"、"自己修改 SQL"。撤销、删除时移除问答。
   资产验证判定"符合预期"且勾选保存的题，经 `SemanticAssetService#verdict` → `MdlQuestionService#confirmVerified` → `MdlQuestionStore#saveVerifiedQuestion`（同名问题更新原问答）走同一确认链路，收据 `origin` 为 `asset-verify`。
5. 发布时 `MdlPublishService#dryPlanConfirmedQuestions` 对已确认 SQL 做官方 `dry-plan`：失败的题不进入快照，经 `MdlQuestionStore#revokeConfirmation` 退回并显示原因，不阻止模型发布；草稿栏以提醒列出被撤下的问题。用户手改 SQL 保存与点击确认前，`MdlQuestionService` 先经 `MdlPublishService#planDraftSql` 在草稿副本上做同样的 dry-plan，不通过即拒绝。 草稿栏按 REVIEW 状态单列待复核问答，将这些题目留在草稿里的 SQL 示例文件排除出可发布差异。只剩待复核问答时禁用发布，有其他修改时仍可发布。每条复核提示可打开问数优化中的对应题目。
   快照准备好后，`MdlQuestionStore#filterPublishedExamples` 删掉状态不是"已确认"的问题对应的问答文件（`STALE`、`REVIEW` 等），不属于任何问题的独立 SQL 示例保留；`REVIEW` 问题以 `questions-review` 提醒列在发布结果中，不阻止发布。
6. 发布快照 → 问数 `WrenPublishedProject#prepare` 合并点赞问答并索引 → `recall_queries` 召回。

问数优化的核对区同时呈现已记录的业务口径、核对依据和 SQL。并排时依据在题目区原位展开，确认保存条固定在题目区底部。公共视图从页顶进入同样的并排对话，进入时收起视图目录，关闭后恢复。问答移除统一从批量处理勾选后提交。SQL 保留当前稿、展开结果和会话中的上一稿，有上一稿时支持行级差异。展开 SQL 只做规划检查，保存示例与知识库发布为两步操作。

### 14.3 SQL 时间门禁

- 外部数据源事实表的时间窗口保存在平台数据库，不属于 MDL，保存即生效；上传表不设门禁（`FactTableWindowService`、`FactQueryWindowPolicy#rules`）。
- `factWindowDraft`统一准备清单和独立设置弹窗：未配置事实表默认UNLIMITED，仍在用户保存/开始建模前写入原策略接口；已保存LIMITED及原天数/时间列保持，不批量改写既有策略。
- `SqlWindowGate#check` 先由 `SqlWindowRules#evaluate` 判断普通写法（单个 SELECT、登记表各出现一次、时间条件为 WHERE 顶层 AND 中的字面量比较/BETWEEN/平台日期解析包装），口径与模型门禁一致；规则无法确定的 SQL（OR、NOT、子查询、CTE、相对日期、ON 中的时间条件等）才把原始 SQL 与登记配置交给无工具 LLM 逐表判断，`parse` 按逐表明细重算结论；未登记表与 `query_cube` 不覆盖（ADR0112）。已发布 View、ref_sql 模型由 `PublishedAssetWindows#derive` 按已发布 `target/mdl.json` 的依赖派生规则，窗口取依赖表最小值并实时读取配置，时间列来自核查记录，明细声明生成的查询入口不经资产核查，时间列取声明的 `time.column`（`AssetReviewStore#detailTimeColumns`）；依赖受限表却没有时间列的资产直接拒绝查询，不交给模型猜测（ADR0128）。
- 建模 CLI、问数 MCP（`WrenScopedMcpClient#callTool`）、问题验证共用 `FactQueryWindowPolicy#requireAllowed`；拒绝后本轮阻止后续 SQL；判断写入 `logs/sql-window-gate.log`。

### 14.4 问数提示

- `WrenQueryContextMiddleware`：每轮注入服务时间、授权库与时间策略；`dateRules` 只在所选库登记了受限事实表时要求"缺日期先问"，有已发布口径清单或明细声明的表（`CaliberCompiler#governedModels`）不计入；有时间的汇总指标 Cube 没有用 period 筛选时，`CaliberQueryGate#prepare` 按 `DefaultPeriods` 补日表前日或月表上月，按 period 分组时补 30 天或 12 个月（ADR0186）；`WrenScopedMcpClient` 的查询回执和工具结果注明默认范围，显式账期保持原样并继续校验；考核结果附 `CaliberQueryGate#stateCounts` 平台统计的各状态项数；口径页 `tableTypeSummary` 汇总两类表：面向用户称“汇总指标表”（口径清单，每行是预先算好的汇总数）与“对象统计表”（明细声明，原称明细表，每行是一个具体对象的统计，可按名称查找、排名）；范围超过表的最大天数（如整年）时直接请用户给出不超上限的范围，不提出拆分多次查询再汇总的方案。
- `DataAgentConfig.QUERY_EFFICIENCY_RULES`：生成 SQL 前按已发布 MDL 核对分类与标记，必要时调用官方 `describe_model`。匹配到同口径的计算字段时，语义 SQL 直接引用字段，由 Wren 展开表达式，即使召回示例或规则复述了同一口径；独立指标定义和真正的默认过滤仍按其适用范围处理。已写月日即视为给了日期；统计结果必须来自 SQL 返回值；排名只按主体分组。

- 指标与回答保真：`DataAgentConfig` 提示建模保留文档公式、阈值、分子分母及指标专属过滤，未验证标记列等价性不替代公式，不扩大为整表过滤；问数不以正确对照掩盖错误主口径，不新增未经工具计算的统计，不无证据归因。这是提示约束，不能保证模型总是遵循；独立验收方法见 [回答内容校验](docs/fixtures/answer-quality/README.md)。
- 取数说明（spec158 C）：口径 Cube 查询成功时，`CaliberQueryGate#card` 从该次查询所用的已发布清单取出所读口径的条件、单位、说明（含考核目标）、出处及本次账期、范围，`WrenScopedMcpClient#callTool` 连同发布版本写入回执 `caliber` 字段；无 QUERY 权限的查询不会执行，也就没有口径卡。前端 `CaliberCards` 在回答下方折叠展示“本次取数口径”，工具详情同样显示。`numberTrace#numberSlips` 在页面上用本轮取数结果核对正文数字：与结果恰差 10⁴ 或 10⁸ 倍（按口径单位换算后；结果行自带 `unit` 列时用行内单位，比率列不带单位；`value_unit` 只是换算值 `unit_value` 的单位，不套用到同一行的原始指标，`compute` 会改列名，两种读法都接受；后面不跟单位词的数字也可按结果自身单位比较，如表头已标“万户”的单元格）的数字给出“单位疑似换算错误”的灰字提示，run_python 打印过的数字视为有来源；只提示不改正文、不拦截，SSE 协议不变，历史回看同样生效。

### 14.5 发布后问数准备与可观测性

- 发布成功后，`WrenQueryPreparation` 在事务提交后后台准备索引并做一次只读召回预热；`QueryPreparationController#status` 返回准备状态（进程内建议值）：建模页"已发布"卡片、建模页顶部与知识库详情页轮询显示"问数准备中"直至就绪（`useQueryReadiness`），准备期间"去问数/基于此库提问"置灰；问数页在所选知识库仍在准备时于回答处显示加载提示（`ChatPanel#watchPreparation`），不影响对话流。
- `logs/execution-timing.log` 记录工具、索引、Wren 队列、门禁与 `wren_cli.*` 分段耗时；嵌套耗时不可相加。
- `PageReadTimingFilter` 在主日志写入 `[api-slow]`，记录非流式 API 的请求 ID、路由、服务端耗时、结束状态和结束时的 Hikari 活跃、空闲、等待和总连接数。口径列表的 `[caliber-read]` 进一步记录权限读取、工作区锁等待、快照、同步取值和结果组装耗时。
- 回答收尾观测：`ExecutionTimingMiddleware#onAgent`安装框架`CallTiming.Observer`，`ReActAgent#saveStateToSession`、`SessionTranscriptWriter#appendMessages`、`SandboxLifecycleMiddleware#releaseForCall`记录状态保存、会话回读/追加及沙箱收尾；`SessionTree#syncFromTranscriptStore`补充枚举分段、读取失败、唯一读入与实际合并数量。网关历史投影和`ChatController#streamAdmitted`的最后token至done组帧按requestId关联，普通问答done回传该ID。`completion.model.tail`区分最后正文与模型流结束。Observer异常不改变执行，计时仅记录阶段、耗时与计数。

### 14.6 GenBI 对话仪表盘试用版

- `DataAgentConfig#builderBootstrap` 注册独立、无Docker的 `dashboard-agent`，挂载同安装版本官方 genbi/usage 技能；`DashboardToolkitRegistrar#register` 安装原生文件工具、GenBI命令适配和调用级官方MCP转发。`ChatTurnPreparation#resolveGroupScope` 从服务器资产记录固定创建者/管理者和单库，排队入场重新检查，`DashboardTurn` 不接受模型或请求提供的任意工程路径。
- `DashboardService#create` 复制已发布语义上下文到平台MDL持久目录下 `dashboards/<id>/project`，不改知识库模型。`wren_genbi build` 调用官方 live 构建说明，Agent仅编辑 `apps/dashboard/index.html`，`verify` 经官方 register/verify 后标记内容摘要。禁止shell、profile、外部部署和编辑索引。缺少GenBI或校验失败时显式报错，不生成假成功结果。
- `DashboardQueryService#query` 以当前查看用户身份，经 `WrenQueryAccess`、只读校验、`FactQueryWindowPolicy` 和官方 `run_sql` 查询；Wren队列开始执行前重新检查看板修订与权限。单次最多1000行，截断拒绝展示为完整统计。内部live协议 `dataagent.query(sql)` 返回表格JSON，无用户/数据库凭证传入生成代码；这是官方GenBI通用网页流程的内部托管适配，不要求浏览器WASM。
- `/dashboards` 列表与 `/dashboards/:dashboardId` 工作台按路由延迟加载；左侧通过任务状态恢复原生持久会话，右侧 `DashboardPreview` 的可信外层限制子框架导航，内层HTML为只有脚本能力的opaque-origin srcdoc，CSP关闭外联、嵌套框架和表单；宿主核对消息来源/通道并限制并行查询，所有业务查询仍由服务端授权。ECharts运行库仅在实际预览时载入。生成代码和官方verify均不等于浏览器验收。
- [spec183](docs/specs/183-dashboard-edit-and-model-controls.md) 的局部修改以草稿修订和面板 ID 为准。服务端将生成任务绑定到原生 DashboardTurn，工具访问核对当前任务。DashboardPanelScope 只允许定位唯一的静态声明，读取目标和必要信息，以 edit_file 做单处替换，终态再次比较目标外内容。无法证明范围时拒绝局部操作。自动修复继承目标和检查点。失败或停止时在资产锁内核对任务和修订，尝试恢复非空旧草稿，首轮无旧稿则保留待检查内容。工作台按修订显示恢复结果，重试带回原需求。
- 旧页面可在同一脚本内先定义带固定 ID 的对象数组，再用 `forEach` 把每个对象的字段原样传给 `dataagent.panel`。定位器跳过注释和字符串，静态核对数组、回调参数和字段转发，只允许修改选中对象的指定字段。其他数组项、登记循环和共享函数保持原文。重复 ID、动态拼装、参数改写等无法确定目标的情况仍拒绝局部修改。新建面板继续使用独立声明。
- 局部读取按目标片段分页。末页附上同一脚本中能静态定位的、由 `load` 或 `render` 直接引用的 SQL、常量和函数，限量只读，不递归展开。需要变换粒度时，按已发布模型试查，再将新查询写到目标 `load`，局部筛选和绘图限定在目标容器。单轮重复读取相同完整片段时暂时隐藏 `read_file`，替换被拒后允许重读纠正。再次重复读取或连续两次替换被拒时，`DashboardTurn` 记录停止原因，`WrenScopedToolkitMiddleware#onModelCall` 阻止继续请求模型，`DashboardService#withWorkspace` 拦截迟到的文件操作。
- `DashboardGenerationService#finish` 仅对因面板范围校验失败且草稿保持或恢复到原修订的手动修改标记 `panelScopeBlocked`。工作台保留原范围重试，用户确认后才按当前修订发起独立的整页请求，携带原需求和目标说明，重建诊断并清除面板选择。新请求可编辑共享代码，仍需检查其他面板，发布需另行确认。
- 旧面板的 render 若已访问页面元素，局部改色只允许替换可识别的图表样式字面量，保留原访问和执行结构。登记名和面板标题可唯一定位时成对校验。预览和发布页优先通过 data-panel-title-for 绑定卡片标题，旧卡片只更新能唯一定位的标题文本，保留筛选器和操作按钮。
- DashboardHistoryMiddleware 只处理分析主题看板的模型输入，折叠往轮工具内容，过滤旧的只读检查、失败操作和同一修订上的临时要求。近期有效需求作为历史参考，本轮指令和工具链保留。完整会话和磁盘草稿仍是回看与编辑依据。
- `DashboardGenerationService#start` 仅根据选中面板的显式 `readOnly` 标志启用只读，旧请求默认普通对话。只读轮次隐藏写工具，资产锁内再核对任务记录，禁止编辑、构建、文件校验和自动修复。普通轮次允许提问、澄清或修改。通过工具调用、执行结果及草稿修订确认是否写入，尝试写入未生效时报告失败。未写入且有正常回答时显示草稿未修改，不触发自动修复。恢复本轮失败使用本轮检查点，结束后草稿未变再保留本人上次有效修改的撤销点。
- `WrenQueryContextMiddleware#onSystemPrompt` 在已有草稿时先核验授权，仅提供主题、版本和操作提示。`WrenScopedToolkitMiddleware#onModelCall` 暂缓注册业务查询工具。涉及指标、口径或取数时，助手调用 `open_dashboard_model`，下次模型请求复核授权并附上同一主题的正式规则、工作流和模型，仅在本轮复用。新建空白看板保持完整上下文，查询执行仍走原授权路径。
- spec147：`DashboardGenerationService#finish` 在对话正常结束且 HTML 修订变化时核对最终文件，复用相同修订的通过记录；缺少结果则进入 CHECKING，调用 `DashboardService#checkGeneratedDraft`，失败以 CHECK_FAILED 收尾。编辑者可通过 POST /api/dashboards/{id}/check 补检既有草稿，读取进度不会启动检查。工具显式校验与服务端补检在 CLI 运行期间保留项目写互斥，草稿、进度和预览可读；记录通过前再次核对内容、访问权和模型。verified.txt 兼容旧哈希，并按修订记录最近一次失败。发布仍独立复验且仅由 MANAGE 确认。
- 工作台分别展示生成任务、草稿文件检查、当前版本的浏览器预览及发布条件。预览停滞可刷新，发布确认绑定弹窗打开时的修订。任务快照可提示其他编辑者正在工作，仅返回请求者自己的对话内容。
- spec146/ADR0151：`DashboardGenerationController#start` 经RUN和资产草稿授权，由 `DashboardGenerationService#start` 在资产锁内校验请求ID/修订与单个活跃任务，服务端持有既有 `ChatController#stream` 的订阅，复用选库、原生执行、容量与绝对超时；异步进度及文件持久化经publishOn切换到boundedElastic，不阻塞网络事件线程。浏览器离开只停轮询，GET不启动模型；显式stop才取消。手动任务建检查点，自动子任务仅一次且继承检查点；恢复旧任务不自动修复。
- 当前任务 `generation.json` 和按用户哈希命名的最近终态记录在资产目录原子保存，有限回复仅为恢复视图，完整对话以原生转录为准；当前用户不可读另一管理者的需求/回复。任务活跃时禁止删除/恢复/发布/新检查点；删除包含任务文件，不允许状态写入复活已删除目录。进程身份变化的遗留非终态标INTERRUPTED，单进程预算，不承诺重启续跑或多实例调度。
- spec145/ADR0150：`DashboardQueryQueue`将同页查询按FIFO排队，仍限制并发与修订预算，换页/修订取消旧队列，派发前复核当前凭证；服务端原修订/QUERY/只读/时间门禁保持。`dashboardBridgeRuntime`兼容query(sql)，新增registerPanels及panel(load/render)运行约定，提供面板加载/空/错/独立重试、渲染容器检查及定向修改；旧HTML不冒称通过面板自检。宿主按窗口/通道/修订及字段白名单汇总查询和运行错误，源码中catch也不抹除宿主查询失败记录；自报面板状态不是业务口径证明。
- `DashboardWorkbench`保留左对话右预览，支持拖拽/键盘调整宽度、真实事件阶段、停止和带面板目标/有界不可信诊断的原生Agent修复。仅用户轮次产生新HTML且预览稳定报错后自动修复一次，首次打开/查看发布版/停止/权限或明显网络错误不触发；不新增ReAct循环或整页局部热更新。官方verify标为文件检查，客户端运行检查另列，发布仍须人工确认。
- 看板输入框提供可反复打开的快捷提示，按空看板、已有看板和当前选中面板提供话术。空看板且没有历史消息时显示首轮卡片。提示只填入输入框，已有自写内容时由用户选择追加或替换，发送沿用现有对话入口。
- 工作台紧凑顶栏只列返回/名称/状态及主操作，`DashboardMoreMenu`将信息与权限入口收拢，成员可读描述/知识库而不能编辑；窄屏版本查看移入同菜单。独立看板SVG标识、右侧真实进度及`DashboardConversationStarters`代替重复范围/进度栏，六种通用方向只填入输入框，不自动发送。回复按原Markdown排版，技术说明可展开，实际草稿变化才显示运行结果及原撤销；阅读旧回复时不强拉到底，提供回到最新。未改变SSE、模型提示或资产授权。
- 顶栏导航采用“仪表盘 › 当前名称”的Link面包屑，普通用户气泡不重复身份文字，自动修复仍明确标识；产品chart图标与其他主导航同用outline/solid切换。编辑历史继续按当前用户/Agent/看板conversationId恢复，不额外创建或清空会话；返回历史不自动触发模型。
- spec173、ADR0180。模型版本过期时允许查看、另存和撤销，禁止生成和发布。`DashboardService#syncModel` 在资产锁下准备全新工程，复制模型、关系、知识、工程配置和两份 MDL，保留当前 HTML，清除检查回执与历史标记后替换工程。工作台触发文件与运行检查，不自动调用助手或更新发布版。
- `DashboardService#duplicate` 基于最新模型复制草稿到独立未发布资产。恢复已发布版前用 `checkpoint` 留有界 HTML 快照。`restore` 按预期修订检查，只有同模型且标记仍有效才复用校验。asset.json 可选 edit 字段记录修改者、时间、恢复标记和恢复前修订。草稿详情返回显示名，恢复后提示助手重读页面，保留原生对话。
- `DashboardToolkit#testSql` 按需调用 `DashboardQueryService#sample`，与页面复用只读、时间窗口、权限、队列复查及表格处理，最多返回五行。相同 SQL 的小样本在单轮内有界复用，命中仍校验访问。诊断按失败面板优先、有界传递。
- 发布前静态对比可识别的页面标题和面板 ID，不加载第二份预览。运行检查对疑似百分比单位错误与密集图表只提示，放大复用已有图表实例。
- `DashboardService#publish` 仅MANAGE显式操作，使用期望内容摘要防止误发布；在锁内重做官方校验并复核权限，写入不可变HTML修订后原子替换资产指针。成员需QUERY且仅可读已发布修订；作者与管理者可访问草稿。元数据与版本位于平台持久卷，不依赖浏览器。单进程资产锁，不声称支持多实例并发写；旧版本暂不自动清理，删除知识库后的资产不能再通过ACL查看。
- `SessionHistoryService#transcript` 由原生会话的conversationId恢复持久选库，使用与执行时相同的KB命名空间读取本地transcript；不另建仪表盘对话存储。`SessionTurnParser#isInternalMessage` 按框架保留名/ID排除compaction摘要，历史索引每进程首读重新检查未变转录并移除已有内部投影，分页与看板展示再防御过滤；原生上下文不改，真实用户提到summary仍显示。
- `DashboardLibrary` 采用知识库共用视觉令牌与真实列表筛选；`DashboardService.View#owned` 仅投影当前用户是否创建，不暴露其他用户标识。创建知识库/名称必填、描述选填；`DashboardKnowledgePicker`在原生模态框内搜索有QUERY且已发布未清理的库，支持键盘及空态；名称按钮显式填库名、超80字截断提示，不随换库覆盖输入。资产UUID允许同名，可见同名仅提示；描述由创建请求校验后原子保存。进入工作台后由用户手动发送需求，不通过路由状态自动触发Agent；发布确认仍提交当前修订并由原服务复核。生成文档自身的主题/响应式保留，不强行套入示例模板。
- spec144：`DashboardService#updateMetadata`在资产锁内校验RUN入口后的QUERY/创建者或MANAGE、清理状态及expectedUpdatedAt，再复核授权并原子保存名称/描述；无变化不更新时间，不调用CLI/模型、不改HTML/校验/发布修订。Asset/View持久description与createdAt，新建固定创建时间，旧JSON为空/未知，后续校验发布保留；元数据即时生效，生成页面内部标题仍需对话修改并发布。
- `DashboardLibrary`对已授权列表共用搜索（名称/描述/知识库）、归属、真实状态及排序，默认最近更新，支持最近创建/名称，未知时间排末；顺序同知识库。卡片与紧凑列表共用操作/条件，视图偏好按当前用户subject隔离存本地，不参与授权；`DashboardMetadataDialog`复用原生模态框，冲突不覆盖，提供显式重新读取，卡片/列表及工作台入口仅对可编辑者开放。
- spec144追加：范围统一全部/我创建的/可管理/可使用，后两项按知识库MANAGE（canPublish）区分，与创建者仍可编辑自身草稿的canEdit独立。状态旁显示权限标签；卡片左侧知识库/真实创建人、右侧更新/创建两行日期。`DashboardController#list`只为已授权资产批量查询显示名（缺省用账号/已移除用户），`View#creatorId`仅内部投影且JSON忽略，不暴露用户凭证或全员目录；元数据保存保留列表显示名。
- `DashboardKnowledgeDrawer`通过知识库名按钮按需加载既有只读`KnowledgeDataPanel`，原资料/样例接口授权不变，无预取或新数据API；原生右侧dialog限制焦点、关闭返回触发按钮，`DatasetFieldInfo`在所属dialog内挂载/定位，兼容原普通页面。搜索仅外层圆角显示焦点，去掉内层紫框。
- `SecurityConfig#corsConfigurationSource`允许PATCH用于元数据更新，原允许来源、JWT/RUN与资源权限保持；跨源预检遗漏方法产生的403不能通过放宽资产授权绕过。
- 预览桥只增加PNG缩略图消息：限定同一窗口/通道、大小/类型，通过ECharts本地Canvas导出，不放宽CSP。封面缓存只在当前登录内存、按资产及修订隔离且有数量上限；列表不执行生成页面或批量查询，没有缓存时展示明确封面提示。查询状态仅记录本次查询完成时间，不冒称源数据更新时间。
- 列表复用知识库公共容器；新建必填选库/名称并可补描述，需求留在编辑页手动对话。`DashboardPermissions` 展示继承的QUERY/MANAGE及全局管理员规则，管理入口复用知识库成员管理，权限变更同时影响知识库问数与该库所有看板，不另建看板ACL。
- `DashboardDeletionService#delete` 经RUN与创建者/管理者校验，调用 `DashboardService#delete` 的资产锁、路径检查及持久删除标记；新入场/工具/查询/发布在标记期间拒绝。复用原生空闲会话门禁和 `SessionDeletionService#delete` 清理专属上下文/双转录/展示历史/附件/已读与选库记录，再清除独立工程和所有发布修订。`deletion-plan.json` 保存会话身份/消息快照键，部分失败/重启后仍可重试；元数据最后删除，待清理卡片只对可编辑者保留重试入口。知识库数据/模型、共享记忆及审计不随看板删除。
- 会话清理先处理附件/已读/转录/关联记录，再注销原生状态与路由；`SessionAgentManager#removeSession` 在持久登记删除成功前保留内存项，防止存储失败后失去重试身份。与其他Agent恰好共享同一conversationId时，不清除其共享会话选库键；只按精确Agent/会话过滤清理看板参与者。
- 管理员连接的 OpenAI 兼容配置沿用加密载荷，只有明确关闭并选定格式时才加思考参数。AUTO 仅识别单一匹配的 DeepSeek 或 Qwen，兼容旧配置不发参数。ModelServiceProbe 在同一模型工厂上测试文本与工具，单独的 32K / 48K / 64K 短请求仅检查参数，不写激活资格。新增连接默认超时 120 秒，现有配置保留。[66 操作与验收](docs/guides/66-dashboard-model-controls.md)
- 问数和看板通过 SwitchingModel 调用模型时，每次订阅结束写一条 `model.usage` 到执行耗时日志。记录连接 ID 和版本、首分片和总耗时、结束状态、推理信号及网关上报的用量。流式累计值取最后一次有效报告，缺失记为 null，日志不含提示词、回复正文和凭据。
- `ModelInputChars#measure` 在网关格式化前按来源统计字符串长度，`dashboard.context` 记录看板业务上下文中工作流与 MDL 所占长度。字符数用于定位输入来源，Token 以网关实际回执为准。
- 看板Agent默认申请32768输出tokens，可通过上述配置调整，不依赖上游可能为8192的默认值；`SwitchingModel`仍固定本轮服务与连接配置。框架`ReasoningContext#processChunk`识别工具输出的length截断，正常结束时`validateCompleteArguments`拒绝残缺JSON，停止该轮而不执行空参数或重复调用；中断保存仍允许记录非执行的部分上下文。`model.output`/`model.tool_arguments`记录结束原因、参数字符/分片/调用计数，`model.start`记录输出预算，不记录参数内容或凭证。
- 看板进度消费工具调用和结果，失败不再显示为页面已更新；真实写入、校验与发布仍分别确认。`ChatCapacity#execute`的绝对执行期限先正常触发截止信号以取消原生模型订阅，再向HTTP报告超时；工具事件收尾计时也用正常截止信号关闭订阅，避免只报错但后台继续运行。

### 14.6a 数据集建仪表盘（DataEase，spec176～179、187、ADR0184）

目的：用户选自助报表里的 DataEase 数据集，先定大纲、看真实数据预览，点击“保存到自助报表”、确认名称和目录后得到一张可在自助报表继续编辑的原生仪表盘，之后按点名的图修改。与 14.6 的 GenBI 看板互不依赖，不读知识库、不走 Wren。

**三条原则**：模型只写大纲，没有新建或整页保存仪表盘的工具；预览与生成用同一份大纲、同一段转换代码，生成时不再调用模型；生成前以大纲为准，生成后以仪表盘为准，大纲只留作记录。

**对话与工具**

- `DataAgentConfig#builderBootstrap` 注册免沙箱 `dataease-dashboard-agent`，`DataEaseDashboardToolkitRegistrar#register` 清空默认工具，只装 `de_dataset_fields`、`de_current_dashboard`、`de_propose_outline`、`de_edit_outline`、`de_edit_dashboard`。`de_propose_outline` 生成后拒绝，`de_edit_dashboard` 生成前拒绝，由 `DataEaseOutlineService` 检查，不靠提示词；生成后误用 `de_edit_outline` 时，`DataEaseOutlineEdit#forDashboard` 把大纲图 id 换成仪表盘图 id 后按 `de_edit_dashboard` 执行，只有大纲才有的内容（给谁看、数据集整体关联）仍拒绝。
- 范围随请求字段 `dashboardScope`（`chartId` 或 `datasetId`）进入 `ChatController`，`ChatTurnPreparation` 放入 `DataEaseTurn` 并让该 Agent 的知识库范围恒为空；本轮改动超出所选图或数据集一律拒绝。
- `DataEaseContextMiddleware` 每轮把阶段、范围、数据集摘要、现有图表放进系统提示（`DataEaseOutlineService#context`），通常一次调用就能提交大纲；不含人员字段的取值，也不含预览的查询结果。`#onModelCall` 另给用户最新一句话附一行说明（能做什么、图的现状以系统提示为准），只有模型看得到，不进对话记录：长对话里模型会沿用自己之前的说法。
- 拟第一版和以后修改用两份说明：还没有图时只给短的专用说明，模型只说每个问题用哪些字段，图型、算法、条数由 `DataEaseDrafting` 按字段和样例决定，问几件事就画几张图，不凑数；一张图被拒时逐张说明原因，保留其余的图。选中图时说的“这张图”由 `DataEaseTurn#named` 认出。
- 大纲写作期间，`ChatController` 用 SSE 帧 `tool_progress` 报告进度：模型开始思考时带 `stage`，`DataEaseOutlineProgress` 从工具参数的流式片段里解析出每张写完的图时带 `chart`（类型、标题、数据集）；页面据此逐张列出，片段解析不了时不影响结果。

**认识数据集（不计数）**

- 只有全部字段名都含汉字的数据集能选（`DataEaseFieldRules#chinese`，平台自带的“记录数”不算）：页面经 `POST /datasets/names` 分批提前核对，只读字段名；绑定和加减数据集时后端再核对一次，草稿和仪表盘已经用着的不受影响。`DataEasePace` 从平时的取数耗时记住 30 秒以上的慢数据集（进程内 24 小时），选择时提示。
- 数据集的行数无法确定，平台不对它执行 COUNT，也不为了解它而做整体统计。`DataEaseProfiles#profile` 在选中数据集时只读字段和一份固定 100 行的样例：日期按天还是按月、分类有多少种取值（最多数到 21）、多数为空的分类（`sparse`，不自动选作分组）都从样例看。样例无论多少行都不当作全部：页面和助手只说“至少几个”，不说“一共几种”。并行上限和等待时间见第 12 章，结果按用户与登录会话隔离缓存 10 分钟。
- 一个字段有哪些取值，用到筛选时才由 `DataEaseProfiles#values` 查：只在近 30 天内分组列出，不带计数；没有日期字段的只列样例里的。列表不全时，人在页面上可以自己输入取值，平台查不到就说明；助手写的取值仍须查得到，查不到时列出近期有的。
- 数据是否停更不预先判断：近 30 天没有数据由图取数后得知，页面给出“看全部数据”和“去掉这几张图”（`dataeaseOutline.ts#withoutRecent`）。饼图取到数后分类太多的，由 `DataEaseOutliner` 换成条形排行并写进“平台做了调整”。
- 排行没写条数时一律只看前 10 并写进标题；说了前几名就保留。分类有多少种以图自己取回的行数为准（`DataEaseOutlineService#sized`）：不足条数时只把标题里的“前 10”去掉，条数设置保留。
- 有先后的分组（“0-1s、1-2s、>5s”、星期、月份）按先后排、全部显示、默认柱状图：`DataEaseSteps#ordered` 只看取值本身的写法判断，看不出就不猜；写成自助报表原生的“自定义排序”（字段上 `sort=custom_sort` 加取值清单）。它在取回数据之后才排，所以不能和“前 N”共用，要前几名就改按数值排。样例里没出现的分段，由 `DataEaseOutliner#completed` 在图取到数后补进清单，不另发查询；人或助手自己写的顺序不改。
- 明细表用下拉加载（`tablePageMode=pull`），不用分页，也不合并相同的单元格（合并后同一天的日期只显示一次，看起来是空列）；条数只在人说了或点选时才限制，助手自己写的不采用；新建时有日期列就默认最新的在前，因为往下拉才会继续加载：分页时自助报表每次都会为页码执行 `SELECT COUNT(*)`。平台自己的预览同样如此，只提示“只显示前几行”。
- `DataEaseFieldRules` 按字段名与类型判断日期角色（业务发生、创建、入库）、编号类与比率类数字、人员字段；`DataEaseDatasetProfiler#masked` 给样例里的手机号、身份证号、邮箱打码。`de_dataset_fields` 复用已读到的字段与样例（`DataEaseProfiles#sampled`），另给出同数据集已有仪表盘的图表用法，读几个由 `usage-dashboards` 决定，`0` 为不参照。
- `DataEaseDateLink#of` 给出日期关联状态：`LINKABLE` 默认关联；`CREATED_ONLY`（清单类，默认看新增，不自动放全部历史的累计数）默认关联，`MONTHLY`（每月一条的汇总）默认不关联但可打开；`NO_DATE_FIELD` 不能关联。可选的日期范围只有近 7 天和近 30 天，页面与单图一致；按月、按季、按年看的图默认显示全部时间。

**大纲**

- `DataEaseOutliner` 是唯一的修改入口，助手提交（`#propose`）、助手修改与页面点选（`#apply`）走同一套规则：字段须存在且属于同一数据集、编号不求和、比率不求和、趋势须有日期字段、分类过多不画环形图、指标卡与图的数量上限。一次修改要么全部生效要么全部拒绝；整份提交时画不了的图不进大纲并逐条说明原因。清单类数据关联日期后标题改为“新增…”，取消后还原；平台自拟的标题随图表类型、分组、条数变化，用户写的标题不动。
- `DataEaseRuleOutline` 只按字段类型生成大纲，模型不可用或没给出可用大纲时由页面自动改用；样例里每个分类只出现一次的已汇总数据集，不拿“记录数”当指标。
- `DataEaseOutlineService#patch` 带版本号，与当前版本不一致返回 409；大纲按对话存 `dataagent_dataease_outline`（`JpaDataEaseOutlineStore`，保留最近 20 版供撤销），只存标题、字段名、日期设置与平台说明，不存数据、cookie 或令牌。生产 validate 前先执行 `docs/migrations/20261225-dataease-outline-mysql.sql`。
- `DataEasePreview` 在内存里把大纲转成原生图表，用当前用户的身份取数，不写入自助报表；相同查询短时缓存，键含用户与登录会话。助手提交后大纲立即显示，页面再调 `POST /outline/check?version=` 在后台按真实取数核对（分类太多的环形图换成条形图、去掉全 0 的指标），核对出的新版本不多占一步撤销；空结果自动再查一次，只缓存 10 秒。
- `DataEaseDashboardRenderer#question` 给每张图算“问的是什么”的标识，去掉名称、外观、编号和自助报表保存时补上的默认值，所以同一张图在预览里和发布后标识相同。页面据此只重取标识变了的图（`dataeaseOutline.ts#keepData`），正在取的也不重复请求。
- 每张图最后一次取数怎么结束由 `DataEaseOutcomes` 记下（有数据、没有数据、某指标全是 0、超时、失败、还在取数），生成前后都写进每轮情况和工具返回的“数据”一项；用户问某张图为什么没数据时，助手只按它回答。拟整份大纲时，默认时间里全是 0 的指标不放进指标趋势图，用户点名的保留并说明；对话里新加的指标全是 0 时，工具返回也会写明。
- 任何非日期字段都可计数或去重计数。编辑器要求这类指标是图表自己的指标字段，因此 `DataEaseCountedFields#settle` 在保存前按编辑器“转换为指标”的做法给图表建字段（`/datasetField/save`，只属于这张图，不改数据集）；建不成时保留原写法并记日志。

**生成与局部修改**

- 确认框里的名称和目录随 `POST /sessions/{id}/build` 提交，绑定数据集时不再要求目录；`GET /naming` 提前说明同名时会存成什么名字，`GET /build` 返回做到哪一步（保存、发布），以及发布后的后台核对有没有结束、发现了什么。`DataEaseOutlineService#build` 按用户看到的版本生成并发布，读回核对图表数量、数据集与日期关联后就返回；指标趋势图要重新取数才能核对，放在后台（`#check`），发现的问题补到结果卡片和对话里；同一对话重复点击只有一张仪表盘，中断后重试继续写同一张；用户在自助报表里删掉后可按大纲重新生成。
- 已生成的仪表盘只做局部修改：页面点选（`POST /edits`）与 `de_edit_dashboard` 都先经大纲同一套规则检查，再由 `DataEaseDashboardService#edit` 经 `DataEaseCanvasEditor#apply` 在原定义上只改 `DataEaseDashboardEdit` 写到的组件，图表 id 不变，筛选关联、手动样式和位置不受影响。换类型时把人改过的样式（与平台原样的差异）合并到新类型；增删图由 `DataEaseRows` 按行补位，没点名的图只改位置和大小；所在行有人手动排过时不重排。`DataEasePage` 读取含标签页、组合内的组件。
- 描述由 `DataEaseSpecReader` 严格解析，平台没有的设置（自定义颜色、地图等）在保存前拒绝并说明。变更说明只列真正变了的内容，生成前后用同一套说法（`DataEaseWords`）。
- 每次修改前的定义存 `dataagent_dataease_revision`（`JpaDataEaseRevisionStore`，每个对话最近 20 版），`DataEaseDashboardService#undo` 据此恢复并重新发布，重启后仍可撤销；之后有人在编辑器里改过时先返回 409（`CHANGED_IN_EDITOR`），人确认后才覆盖，被覆盖的版本留作下一步撤销。
- 改已保存的仪表盘先看后存：页面把同一修改同时发给 `POST /trial`（只算出改后的样子，问法没变的图不重新取数）和 `POST /edits`，保存失败恢复原图；保存完成前不接受下一次修改。生产 validate 前先执行 `docs/migrations/20261225-dataease-revision-mysql.sql`。

**单图设置**（生成前后同一套规则，全部是编辑器里能改的原生配置）

- 表格列宽：`DataEaseColumns` 用编辑器的“自定义列宽”按比例分配，长文本截断而不会把数字列挤出去；改列时，人在编辑器里调过的宽度不动，预览使用同一份宽度。加减指标时，只要原来的主指标还在，人起的图名就不改。
- 单图筛选：`DataEaseFilterRules` 按近 30 天和样例里的真实取值核对（错字给出相近的），`DataEaseChartFilter` 转成图表自己的 `customFilter`；单图时间只有近 7 天、近 30 天、跟随页面、全部时间。标题自动带上条件，标题里已写明个数时不重复；标题原来并列写着几类的，只留下条件选中的（`DataEaseWords#narrowed`，取值读不到时不改）。整页的图都按同一条件看时，页面标题同样收窄（`DataEaseOutliner#pageTitle`），大纲与已保存的仪表盘规则相同；本次另写了标题、只针对一张图或一个数据集、或页面标题在编辑器里改成与仪表盘名称不同时，页面标题不动。条件全部去掉而页面标题仍只写着那一类时，平台只提示，由助手改。
- 环比、同比用图表指标的 `compareCalc`：日、月、年可用，周、季没有；指标卡和汇总表里已放原值的同一字段不可用。按周、按季用原生日期格式。
- 拆分：堆叠类用 `extStack`，分组柱状图和折线图用 `xAxisExt`。DataEase 的拆分图不能限制条数，“前 N”由平台查出当前最多的几个，写成固定名单并告诉用户。
- 做不了的组合一律拒绝并说明原因；占比图筛到只剩一类时提醒。

**读数能力与提问引导**（spec177）

- 轴范围、最高最低点、平均线、目标线由 `DataEaseReading` 检查、写入和读回，存在图表自己的 `axisValue`、`showExtremum`、`assistLineCfg` 里，不另存一份；人在编辑器里改过的值以仪表盘为准，人加的其他线不动。一次提多项时逐项处理，做不到的放进 `refused`，不影响其余。
- 会误导的设置由平台拦住：柱、面积、条形图的轴从 0 开始；固定范围要包住现有数据；目标线超出时放宽轴；平均线写明算的范围（“日均”“前 10 平均”）。目标数值只能是用户说过的数，由 `DataEaseSaid` 对照本轮原话（`DataEaseTurn#said`），页面上直接填的不用核对。换指标、换粒度后不再成立的设置由平台去掉并说明。
- 双轴图（`DataEaseDualAxis`，`chart-mix`）从柱状图模板派生：按日期分组，正好两个指标，左轴柱、右轴线；助手只在用户要求时使用。“记录数”画不了平均线，`DataEaseOutliner#countedLike` 找每一组都与行数相等的编号字段改为计数（主键优先，个人信息字段最后），找不到就说明做不到。
- `DataEaseAbilities` 是唯一的能力清单，系统提示里的读数写法和做不到的事、每轮的现状提醒、页面的推荐与“/”清单、左侧面板的置灰原因都取自它。没有空位的说法先用同一套规则试跑，能成才给；`GET /sessions/{id}/asks` 按范围返回，只给对话本人。

- 数字写法由 `DataEaseFormats` 统一写进指标、坐标轴、标签和提示：平均值和小数金额两位小数，0～1 的比率写百分比，次数、人数不带小数；人设过的格式不动，也可以指定小数位或写出每个数。

**指标趋势图**（`indicator-trend`，spec178）

- 一张图放 1～6 个指标，每格有当前值、对比和小走势线。`DataEaseIndicatorTrend` 是描述与原生配置互转、对比规则、取数请求和结果解析的唯一位置；设置存在图表自己的 `customAttr.indicatorTrend`，在编辑器里能改。
- 默认大纲第一屏：`DataEaseRuleOutline` 给每天或每月更新的数据集推荐一张，先放次数和人数，再放数据集里已定义的公式指标（比率在前、平均值在后）；清单类和没有日期的数据集仍用指标卡。整页没有一个按天或按月更新的数据集时，由一份清单补一张只数“每天新增几条”的（`DataEaseRuleOutline#growing`）。`DataEaseOutliner` 把助手写成零散指标卡的合成一张；整页第一屏最多 8 格。`DataEaseDashboardDesigner#placeCells` 与 `DataEaseRows` 按格子数均分每一行，格子窄到对比要上下排时整行加高。助手拟的大纲由 `DataEaseOutliner#topped` 补这张图：助手没写图型，或用户没说想看什么时，放下面各图用到的数；用户没说想看什么时再补上该数据集自己的核心指标，并去掉意思重复的计数。各图都按同一条件看时，这张图带同样的条件。重新生成时原来有就保留；用户说了不要趋势图或要指标卡时不补。
- 图里固定带“截止昨天”的动态条件，看的人改页面日期也不会带出当天的半截数据。大数看合计与对比互斥；对比只有自助报表支持的五种，历史不够长时不放算不出来的；周末偏低、比率的环比含义写在指标的说明图标里。没点名大数取值和对比的修改不动这两项，人在编辑器里的选择保留。
- 自助报表按位置拆分对比列，少一列会整体错位且不报错：预览按“指标 id＋对比方式”取值；保存后由 `DataEaseDashboardService#incomplete` 核对返回的列，不齐就撤回并说明。
- 累计总数算不出环比，用户明确要看“每月新增”时才换成指标趋势图。

**外观与版式**

- `DataEaseTheme` 有简洁白、商务蓝、深色三套，改的是页面、卡片、文字、坐标轴、表格、查询组件和图表色板；人自己给文字设的颜色不动。当前外观按页面底色识别，认不出的算“自定义”，新加的图按底色深浅配色。整页配色另选（`DataEasePalette`）；单张图可换一种颜色、一套配色或只改某一类（`DataEasePaint`，写进原生的 `basicStyle.colors` 与 `seriesColor`），单独换过的图不跟着整页变。
- `DataEaseLayout` 有总览、趋势、排名三种，整页重排但保留用户加的文字；按几何位置识别，人手动排过的算“自定义”，只有明确要求换版式才重排。趋势、排名版式增删图后自动补齐。
- 换外观、换版式只能针对整页；已在屏幕上的数据按 `DataEaseDashboardRenderer#question` 的摘要复用，不重新查询。

**转成原生配置**

- `DataEaseCanvasBuilder#build` 把每张图展开成 componentData/canvasViewInfo，以编辑器导出的模板为底，由 `dataagent.dataease.templates` 选择：`dataease/defaults-v2.10.15.json` 由 `scripts/dataease/export-defaults.mjs` 导出；自助报表二开版用 `export-online-defaults.js` 从线上编辑器内存导出，再经 `normalize-online-defaults.py` 归一。富文本与查询组件模板由 `scripts/dataease/add-layout-templates.py` 提取，模板没有时不生成标题和筛选。计算字段回写前由 `#encodeCalcFields` 重新编码。
- `DataEaseDashboardDesigner` 统一排版与默认样式，全部是编辑器里能改的原生配置：72 列网格、核心指标置顶、其余按数据集分区；日期范围查询组件按各数据集自己的日期字段分别关联，默认近 30 天截至昨天（`includeToday` 才含当天）；窄图的日期标签倾斜；单指标不显示图例，多指标图例在右上；排行条形图每根条带数字，所以不画刻度和竖线，设了轴范围时由 `DataEaseReading` 恢复刻度；环形图标签在外侧，写名称和占比；只有一个指标卡时与领头图并排，单数张半宽图的最后一张占满整行；日期查询组件没有“查询”按钮，选完自动刷新；副标题写明默认统计周期与不随日期变化的部分。
- `save-mode=selfreport` 时 `DataEaseDashboardService#saveSelfReport` 照自助报表编辑器的请求保存：新建是一次带目录与权限的 `saveCanvas`；修改先 `checkCanvasChange`（旧版本以 409 拒绝，避免覆盖他人编辑），`updateCanvas` 不带权限字段；每次保存后发布，后台死锁时自动重试一次。DataEase 逐张存图且不动没传的图，所以 `#changed` 只传有变化的图。
- 读一次仪表盘定义要几秒，`#definition` 按用户缓存：修改从页面刚读过的版本开始，保存前由 `checkCanvasChange` 核对，版本不一致或因内容被拒时重读再试；保存后 `#readAhead` 在后台预读，只供页面紧接着的那一次刷新使用，之后每次打开布局都重读。

**页面取数与显示**

- 生成后由 `DataEaseDashboardRenderer` 按查看页同样的 `/chartData/getData` 请求取数，不用 iframe（第三方 iframe 拿不到 DataEase 登录）。`GET /sessions/{id}/render?data=false` 每次读最新定义，一次返回布局与图表设置清单，前端再逐图取数，由 `DeCanvas` 用 ECharts 绘制，按原生配置里的配色、柱宽、环形内外径和刻度开关（`look`、`barWidth`、`ring`、`scale`）画，与自助报表成品一致；取数期间由 `ChartSketch` 画同类型的占位图；页面可临时改查看范围，不改保存的默认值。
- 侧栏“数据集建仪表盘”（`DataEaseDashboardsPage`）是本人列表，缩略图按会话列表返回的图表类型和外观（`types`、`theme`）示意，不取数；全屏创作 `/dataease-studio`（`DataEaseStudioPage`，应用外壳之外）分三步：选数据、定大纲、生成与修改。`DatasetPicker` 按名称搜索，支持拼音（`pinyinSearch.ts`，读音取自 `pinyin-match`，匹配规则自写），点开才读字段和样例。左侧 `OutlinePanel` 始终是图表清单；选中一张图后在图上操作：`ChartTools` 的图型、颜色、标注、更多四个按钮和图下面一句可点的数据设置，鼠标停在选项上先看效果（`pagePeek.ts`），点了才改；整页外观、配色、版式、时间由画布上方的 `PageTools` 改。`TalkPane` 固定在底部：最近一次结果最多两行、能用的说法、输入框（标明这句话针对整页、某个数据集或某张图），按“/”打开 `AskCatalogue`，全部对话按需展开。`PublishDialog` 确认名称、目录和可能为空的图，保存后说明状态是待上线并给出下一步；从自助报表进来的带 `backUrl`（只接受站内路径），返回和“回到仪表盘列表”都用它，并在同域广播 `dataagent:dashboard-saved`。“在自助报表中编辑”在新标签打开编辑器，先提示怎么返回，切回时自动重读。

**身份、权限与会话**

- `standard` 模式使用配置的 DataEase 服务账号，仅平台管理员可用；`selfreport` 模式下凡能取到自助报表当前用户的平台用户都可使用，权限由自助报表判断。`DataEaseDashboardController#identity` 取同域 cookie `easyBiSession` 与页面带来的 `X-DE-TOKEN`（本地开发回退 `dev-*`），`DataEaseDashboardService#remember` 按平台用户只在内存保留最近一次；`SelfReportClient` 转发 cookie 取当前用户、可选数据集、管理权限；DataEase 调用经 `DataEaseClient#as` 使用该令牌。自助报表登录失效返回 424（`SelfReportSignedOutException`），与平台自己的 401 分开，页面保留大纲和对话，重新登录后可重试。
- 对话与数据集、仪表盘的绑定经 `DataEaseSessionStore`（表 `dataagent_dataease_conversation`，按用户隔离，并记项目 orgId 与保存目录）持久化。`#bind` 校验数据集与目录属于当前项目；`#owned` 拒绝其他用户和其他项目的对话；`#conversations` 只列当前项目的。`#delete` 先复核管理权限并删除仪表盘原件，再删本人的对话绑定与大纲；自助报表拒绝时保留对话。上线配置见 `docs/guides/dataease-dashboard-release.md`。

### 14.7 口径清单（spec149、ADR0155）

- 每张表的口径表与使用场景存于草稿 `calibers/<名称>.yml`，由 `CaliberList#parse` 解析；清单不写 `calibers` 时整表即一个统计（`CaliberList#wholeTable`，适用于只有汇总值与明细值、没有必须成组固定的列的表）：解析为一个无条件的隐含口径“整表”，门禁不要求按口径筛选、只检查范围与时间，验证问题不带口径名，口径页不可编辑该行，概览显示“不分口径”；`CaliberCompiler#compile` 按模型列生成 `views/<name>_caliber`（每口径一段 UNION ALL，标识符不加引号，因 Wren 0.18 会把视图中的双引号名转成字符串）与 `cubes/<name>_metrics`（维度 `caliber`/`caliber_system`/`caliber_rule`/`caliber_info`、账期维度 `period`、`properties.non_additive_dimension`；同表各口径单位可不同，`caliber` 取值逐个带单位，指标说明写明数值按口径单位存储、不再换算），生成文件带 `properties.generated_by`。同一列多个取值须写 `combine: sum`，否则编译拒绝，避免预统计行被静默相加。生成文件只在清单保存时由 `CaliberCompiler#sync` 重写；编译规则升级后，`MdlPublishService` 在启动时与校验/发布前调用 `CaliberCompiler#refresh` 重新生成，有变化则标记草稿待发布，不需要重新建模。模型中为文本类型的指标列在生成视图里转为数值（`CaliberCompiler#measureValue`：去空白、空串为 NULL、`DECIMAL(38, 6)`，合并口径对转换后的值求和），账期与条件列保持原值。考核目标不编译成派生口径：未写 `assess` 的旧清单中，目标按“考核目标：…；考核方式：…与目标比较；出处：…”写在口径 `note`（新起草改写 `assess`），cube 指标说明提示问数助手读 `caliber_info`、按考核方式一次查出各期并用 run_python 取平均和算完成率，期数不足时说明不足（写了 `assess` 的口径改由考核结果视图计算，见下方 spec159 条）；对话轮次新增或改动的口径必须有单位（`CaliberList#missingUnits`，原本无单位的口径不拦）。
- 页面声明的 `ModelingTurnPurpose#CALIBER` 轮次可写 `calibers/` 与改写 `knowledge/rules/`；用户对话轮与写入确认答复的 `ModelingTurnPurpose#CONFIRM` 轮（`WrenProjectAccess.Project#chatTurn`，即用户本人的话）只能修改已存在的清单，不能新建（`WrenProjectAccess#path`）；口径知识库中任何轮次都不能改清单的口径与统计范围（见下方 spec163 A4 条）。起草自动化（P6）：`SemanticModelingPage` 仅在首次发布前，于文档轮或建模轮结束后，为按文档可起草或待更新的表各排队一轮口径轮（`caliberPresentation#autoDraftable`）；已发布口径库关联新表后，数据集页提供准备入口，增量建模完成后引导到口径页逐表起草，失败重试保留该表的请求与口径轮次类型。`ModelingChatPanel` 从最近单表起草请求恢复目标表，`SemanticModelingPage` 根据清单状态展示核对或验证入口，并可返回列表选择其他待起草表。文档轮与建模轮提示词不再把各口径条件写进规则（仍可就口径待定项提问），口径轮写完清单后只问此前未问过的待定项，答复轮改清单而不写规则；`CaliberList#parse` 对各层不认识的字段报错，不静默丢弃；草稿栏列出未完成核查验证的清单并可跳到口径页。单表验证通过后，`CaliberPanel` 复用发布阻断项，优先定位下一张待验证表，其次定位待核对表；切表后按新表初始化当前步骤。`WrenProjectFilesystem#caliberGuard` 在落盘前编译校验、拒绝与手工资产同名，并由 `CaliberSources#apply` 记录行级来源（`.platform/caliber-sources.json`），文档起草改动人设定的行时拒绝并记为冲突，但只补考核设置（value、assess、where_by_period）或在空 pending 写入待确认问题的改动直接合并（`CaliberSources#onlyAddsAssessment`，ADR0165 的分工）；冲突在核对页用“采用文档版本/保留当前版本”处理（`CaliberService#resolveConflict`，`POST /conflict`，要求 MANAGE，采用前整份编译与校验）；`CaliberDocumentCheck#problems` 拒绝把文档登记在其他表的线下考核项写进本清单 offline；写入后 `CaliberCompiler#sync` 重新生成，任何轮次都不能直接写生成文件。发布与校验由 `CaliberCompiler#check` 要求生成文件与清单一致。
- 业务文档开头的"适用模型"由 `BusinessDocumentService#declaredModels` 解析（上限 `MAX_DOCUMENTS`）。`CaliberService#overview`（`CaliberController`，要求 MANAGE）给出每表状态（可起草、文档有更新、与文档一致、无对应文档；口径问数知识库中既无清单也无文档声明的表列为缺业务文档 `NO_DOCUMENT`，口径页引导上传文档并在发布检查中阻断）、行来源、冲突与取值检查：上传表由平台对清单引用的列做去重统计并按数据集行数与更新时间缓存在 `.platform/caliber-values.json`，外部表只与采样比对、不发查询。前端"口径"页签为 `CaliberPanel`，spec153 起分步呈现（地址参数 `table`、`step`、`item`、`check`）：`CaliberOverview` 按表显示起草、核对、验证、发布四阶段与唯一下一步（`caliberPresentation#caliberStage`、`#nextStep`）及选表目录；`CaliberReview` 一次核对一个口径或表说明（J/K/A），验证不符合的口径回到核对，由“让助手改这一条”预填对话（对话轮，不走照抄校验），或用 `CaliberRowForm` 按业务名表单编辑该行（`CaliberService#edit`，`CaliberController` `POST /row`，要求 MANAGE 并在工作区锁内复核；整份清单先经 `CaliberCompiler#compile` 校验，再按 `CaliberSources#apply` 记为手工编辑、`CaliberCompiler#sync` 重新生成，有冲突的行拒绝；`CaliberService.Table#columns` 提供列显示名与已统计取值）；`CaliberVerify` 在整表核对后逐题展开并判定，不执行查询；`CaliberPublishDrawer` 按 `caliberPresentation#publishCheck` 分阻断、提示、已就绪。口径知识库的发布数据（`useKnowledgeReleaseData`）同时读取口径概览，未完成时 `releaseDecision` 给出 `caliber` 阻断，草稿栏与概览“下一步”跳到发布检查。
- 核查与发布（P2）：`CaliberReviews`（`.platform/caliber-reviews.json`）把表说明与每行的核查、验证结论绑定内容哈希，改一行只让该行失效。`CaliberService#review` 记录人对表说明和所选行的核查（有冲突的行拒绝），`CaliberService#verify` 为已核查行生成一个问题与固定的 Cube 查询（首个度量、按口径筛选、按时间粒度），经 `MdlPublishService#planDraftCubeQueries` 在草稿副本上 `cube query --sql-only` 展开并 EXPLAIN，不执行；`CaliberService#verdict` 只接受最近一次展开成功且之后未改的行。各操作在工作区锁内再次校验 MANAGE。发布与校验在暂存副本上执行 `CaliberReviews#stage`：发布时未全部通过的清单是 `calibers-blocked` 错误，整个知识库不发布并列出未完成项（`CaliberReviews#blockers`）；草稿校验（含文档增强后的校验）仍把它退回已发布版本并以 `calibers-held` 警告返回；非清单生成的 Cube 不发布，以 `calibers-held` 警告返回，草稿栏单独提示；口径页按 `CaliberService.Table#published`（NONE/CURRENT/OLDER）显示问数当前用的版本，并逐项列出挡住整张清单发布的行与未判定的验证；`MdlPublishService#shipped` 让试跑与发布元数据只覆盖暂存中留下的视图与 Cube。`CaliberCompiler#ruleWarnings` 对规则中写出清单列条件的行给出"疑似口径漏进规则"警告。生成视图不进入公共视图核查（`AssetReviewStore#assets`）。验证结果同时给出该口径在视图中的取数段（`CaliberCompiler#segment`），供人核对实际条件。
- 问数（P4）：`CaliberCompiler#writeRules` 由清单生成平台文件 `knowledge/rules/calibers.md`（平台独占；分层上下文的问数不读它，读 `CaliberContext#catalog`。业务规则页的“选表目录”经 `CaliberService#queryCatalog`、`CaliberService#queryTable` 显示已发布版本的同一份目录与表说明，需 MANAGE，不显示草稿），内容与格式见下方“问题路由与选表规则（spec156）”；发布暂存中按实际发布的清单重写。`WrenScopedMcpClient` 在 `query_cube` 执行前调用 `CaliberQueryGate#check`：由清单生成的指标必须按 `caliber` 筛选或分组、只能用 in/eq，口径名必须在清单中，否则拒绝并返回最接近的口径（前缀加权），不改写参数、不路由。Wren 把 `query_cube` 的时间范围展开为左闭右开，`CubeTimeRangeCheck#check` 对所有指标拒绝结束日期不晚于开始日期的空范围，并返回下一周期首日作为正确结束日期；生成指标的时间维度说明同样写明这一点。受限事实表对 `query_cube` 的时间维度门禁与口径编辑入口尚未实施。
- 统计结果一行一值（P7-1）：口径表每行是预先算好的结果，任何结果都只取一行。`CaliberCompiler#single` 把生成的度量写成"恰好一行才返回值"（`CASE WHEN COUNT(*) = 1 THEN MAX(列) END`），文档允许相加的口径（`combine: sum`）在生成视图内按时间与范围列 `GROUP BY` 求和，视图仍是每口径每期每范围一行。账期原样输出：生成视图把清单的时间列直接输出为 `caliber_period`，不做日期转换；Cube 的 `period` 是普通维度，按该列原值筛选（月表 `period:eq:202610`、日表 `period:eq:20261001`），使数据库能用账期列的索引（2026-11-28，本机 MySQL 8.4 执行计划由全表扫描变为按索引查找）。没有时间维度，也就不能按更粗的粒度汇总。`CaliberQueryGate#check` 对有时间的清单拒绝 `time_dimension`，要求按 `period` 筛选或分组，只允许 eq/in/gte/gt/lte/lt，取值格式须与列的存储格式（`CaliberCompiler#periodValueMatches`）一致，筛选多个周期时必须按 `period` 分组；否则拒绝并说明逐期列出、跨周期按文档定义的那一期读取。验证问题的查询按 `caliber,period` 分组；`CaliberQueryGate#checkResult` 由 `WrenScopedMcpClient` 在 `query_cube` 返回后调用，度量为空（对应多行或该行无值）时拒绝该结果且不缓存。由清单生成的 Cube（`CaliberQueryGate#generatedCube`）的返回结果不附平台"逐列合计"，多行结果改附"不能相加"说明（`CaliberQueryGate#noSumNote`），用户要求合计时分别列出、不给合计（用户决定，2026-11-25）。选表规则补"时间"一条：不把多天、多月相加或平均，没有周、月去重数时如实说明。查询同时要口径单位 `value_unit` 时，若清单每个口径都有换算，`CaliberQueryGate#valueWithUnit` 把原始指标换成换算后的 `unit_value`，单位不会配到原始值上。
- 知识库模式（P7-2，ADR0156）：`DatasetGroupEntity#getKnowledgeMode` 为 NORMAL 或 CALIBER，由 `DatasetGroupService#createGroup` 在建库时写入（列 `knowledge_mode`，不可更新，空值按 NORMAL，迁移见 `docs/migrations/0156-knowledge-base-mode-mysql.sql`），`GroupVO.mode` 下发前端，建库对话框必选。`WrenProjectAccess.Project#caliberKb` 随项目解析：普通知识库任何轮次写 `calibers/` 都拒绝，`ModelingTurnRules#forPurpose(purpose, caliberKb)` 去掉口径清单相关段落；建模页只在口径知识库显示"口径"页签，首次发布前可自动排队口径轮。口径知识库发布时 `CaliberReviews#coverage` 要求每个表模型（不含 ref_sql）都有清单，`WrenScopedMcpClient` 对 `run_sql` 整库拒绝，`CaliberCompiler#rules` 在所有表都有清单时写明只用 `query_cube`。旧知识库中的清单不迁移、照旧按表门禁。
- 口径库轮次分工（P7-3）：口径知识库中 `WrenProjectAccess#path` 拒绝写 `knowledge/`（`knowledge/questions/` 除外）与 `relationships.yml`，口径轮只写 `calibers/`；`ModelingTurnRules#forPurpose(purpose, true)` 为初始化建模、文档轮、确认答复与对话提供口径库专用要求（只补列描述、不提问；答复只写回清单；采样取值不作依据）；`ModelingConfirmationTool` 在口径库只允许口径轮与用户对话提问，口径轮问题带 `source=caliber`（卡片标"口径清单"），`WrenProjectContextMiddleware#pendingQuestions` 把未答复的问题列入口径轮上下文以免换说法重问。文档"适用模型"写原表名时由 `BusinessDocumentService#declares` 识别上传表的 `ds_<编号>_<编号>_` 前缀，对不上任何表的声明在发布阻断信息中点名（`BusinessDocumentService#unmatchedDeclarations`）。口径轮写清单时 `CaliberDocumentCheck#problems` 核对照抄：度量名称、单位、说法与业务、统计对象须在声明该表的文档中出现，口径只核对补在已有口径上的考核设置（spec163 A4 起口径名、单位、说法与范围列由人在口径页配置，不再核对），否则拒绝写入；口径轮规则同时要求起草前重新读取文档原文；用户对话与确认答复不受此限。
- 清单格式与取值（P7-4）：度量可写 `unit` 与 `period: month_to_date`（仅日表；Cube 说明写明按月问时按日查询该月、取最后一天），口径可写 `unit`（键值类表各指标单位不同）；范围 `values` 只含汇总值时报错。口径页取值（`CaliberService#values`）给人核查和编辑用，并作为取值字典的探查结果参与发布检查（见下方 spec163 A3 条），不进 Cube；范围取值基本固定，缓存于 `.platform/caliber-values.json`（含每列采样日期），不按时间过期、不随元数据变化重查。上传表在打开页面时读取清单新用到的列；外部表不自动读取，只在维度页由人逐列点“采样”时读（spec164，ADR0167），读到前用采样提示。清单有时间列时日表只读一天（`DatasetService#resolveTimeWindowPredicate` 先逐日探查前天及更早最多 7 天，`DatasetService#buildTimeWindowPredicate`），月表读最新一期，提示标记为「最新一期中未见」，不全表扫描；清单或字典已用到、但采样日没有的取值，由 `CaliberService#withRecentValues` 经 `DatasetService#recentValues` 在采样日前 31 天（月表 3 期）内定向确认，确认到的并入采样结果，不再被发布检查当作错值。提示以文档为准，发布门禁沿用核对和验证结论。
- `CaliberService#verify` 为单主题合并相同的在途验证请求。短持工作区锁复制本轮独立的草稿，锁外运行 Wren 与 EXPLAIN。完成后在锁内复核权限和草稿指纹再登记结果。人工判定按行内容和草稿修订复核验证结果。历史已判定状态保留，尚未判定的旧验证结果可重新展开。
- 多表选表与范围维度（P5，范围说明与说法来自分支 spec155）：`CaliberList.Scenario` 增加 `business`、`audience`（`CaliberList.Key`，名称与说法）与 `scope`（`CaliberList.Scope`：列、维度名、汇总值、默认值、可选取值，以及可选 `description` 与 `synonyms`），`Measure` 增加 `synonyms` 与 `isDefault`（至多一个）。`CaliberCompiler` 把范围列作为视图列输出、在 Cube 中生成同名维度并写明汇总值、默认值及范围说明/常见说法；`CaliberCompiler#rules` 生成选表索引（格式见下方 spec156 条；范围说明与说法只进 Cube，ADR0158 起不再新写，改写规则或术语），`CaliberCompiler#indexWarnings` 在多表时警告缺选表键、业务与对象相同、选表说法与口径名重名，并入 `ruleWarnings`。`CaliberQueryGate#check` 校验范围维度的取值在 `values` 与取值字典内（未列出时不校验），没提到的范围维度由 `CaliberQueryGate#completeScope` 补默认值（spec163 A3），口径或范围取值未登记需补充维护时提示调用 `QueryGuidanceToolkit#suggestModelingUpdate`；`CaliberQueryGate#checkSql` 在 `run_sql` 引用有已发布清单的原表或其生成的口径视图时拒绝（去掉字符串与注释后按标识符匹配，其他表不受影响），由 `WrenScopedMcpClient` 在执行前调用。`CaliberService` 返回表说明与范围取值检查（`scopeIssues`），口径页展示"表说明"卡片；`CaliberReviews#scenarioHash` 对空的 P5 与范围说明/常见说法字段不计入，旧清单的核查记录保持有效。
- 问题路由与选表规则（spec156，原编号 155）：清单 `scenario.routes`（`CaliberList.Route`：`ask` 用户问法、`measures` 指标名或列名、`calibers` 口径名或说法、`note` 展示要求）由解析时换成指标名与口径名，引用不存在时编译拒绝；文档起草的问法须照抄文档（`CaliberDocumentCheck`），对话与答复轮按用户原话写入；路由计入 `CaliberReviews#scenarioHash`（为空时不计入），改动使表说明核查失效。`CaliberCompiler#rules` 只回答“查哪张表”：`## 问题路由`（全部表的路由，最前）、`## Canonical tables`（每表一行：业务、统计对象、表主题、Cube、粒度、指标及说法与待确认标记、默认指标、口径及说法按所属分组、不适用）、`## 通用规则`（先路由后总表、对应多表或对不上时先问、按 Cube 说明取数、不相加、口径库只用 query_cube）；指标说明、范围默认值与时间写法只在 Cube 说明中，由门禁兜底。Cube 表级说明同步写入本表路由。`CaliberCompiler#routeConflicts` 报告同一问法路由到多张表、同表重复、或写在本表“不适用”中，`CaliberCompiler#check` 将其作为错误阻断发布，`CaliberService.Table#routeIssues` 供口径页核对区与发布检查显示。`ModelingTurnRules` 的口径轮、口径库对话与答复轮要求问法类要求写 routes，“默认指标”写成具体指标名，没有默认指标时先确认。
- 口径库的 Wren 规则（spec157，ADR0158）：硬约束（口径条件、合并方式、范围、账期、指标对应列、默认指标）只写清单；软知识（问题路由与选表补充、回答要求、说法与术语）在用户对话与答复轮写 `knowledge/rules/*.md`：路由与取数展示要求写 `general.md` 的 `## Canonical tables`，说法与术语写 `naming.md` 的 `## Naming conventions`，只用业务规则页能识别的标准小节（`knowledge/glossary/` 仍允许写入），基础建模与文档轮仍不写。`WrenProjectAccess` 放开上述路径，`calibers.md`（平台生成）与 `relationships.yml` 仍拒绝。`CaliberCompiler#conditionLines` 按清单的条件列、范围列、固定范围列与时间列检测“列 = 取值”“列 IN (…)”（含反引号写法）：`WrenProjectFilesystem#conditionGuard`（助手写入与编辑）和 `DraftItemService`（页面编辑）拒绝新增此类行；已有的由 `CaliberCompiler#ruleConditions` 在发布时作为错误阻断。`CaliberCompiler#ruleReferences` 对规则中反引号标出的名称与 口径「…」 对照清单和模型列，不存在时作提示。两者经 `CaliberService.Table` 的 `ruleConditions`、`ruleReferences`（整库级）供口径页发布检查显示一次；口径库不再把“疑似口径漏进规则”作为警告重复列出。选表规则通用规则写明人写规则同样适用、与索引不一致时先问；对应多张表时先问、不各查一遍并列作答；差值、增幅、环比、同比、占比、倍数等由 run_python 读取 query_cube 的数据文件计算（可多次 query_cube 取齐原值），不心算、不用 run_sql 代算，run_python 不可用时只列原值（`CaliberCompiler` 生成的 `calibers.md`，通用提示词中“基础统计在 SQL 中完成”对口径库让位于此）。业务规则页（`ruleText#isRuleFile`）不列出平台生成的 `calibers.md`，`DraftItemService` 拒绝页面修改它。口径库的业务规则页（`ruleText#sectionsFor`）只提供“问题路由”（`## Canonical tables`）与“术语”（`## Naming conventions`）两类，其他分类仅在已有规则时显示；页首以可折叠只读区展示平台生成的选表规则（选表总表与通用规则）；“移到”和新增菜单同样只给这两类。同表其他口径都写了某条件列而某口径没写时，`CaliberCompiler#conditionGaps` 经 `ruleWarnings` 提示（写“不限”即消除），不阻断；轮次规则要求新增口径时逐列写全、缺的先问，软知识不写进清单说明文字，用户已说清的问法直接写规则。轮次规则不再引导新写 `scenario.routes` 与范围说明、说法（已有字段照常编译），文档里“问到某说法查本表”照抄进 `use_for`。
- 取值字典与取值理解（spec163 A3，ADR0164；来源按 A4 修订）：每份清单可有同名草稿 `dimensions/<名称>.yml`（`DimensionDictionary#parse`：按列登记用途 `role`（condition/off，页面上 condition 显示为“筛选条件”）、显示名 `label`、用户叫法 `words`、上级列 `parent`、探查设置 `probe`，按取值登记别名、说明、上级取值、隐藏与保留；`DimensionDictionary#conflicts` 拒绝别名重复、别名等于其他取值、一个叫法指两列）。只由口径页“维度”写入，`WrenProjectAccess#path` 对助手一律拒写。采样（spec164，ADR0167）：维度页每列一个“采样/重新采样”按钮（`POST /dimensions/sample` → `CaliberService#sampleColumn`，锁外读一列、锁内复核后替换该列取值、失败原因与采样日期），采样取值同时写入维度设置该列的 `sampled`/`sampled_on`（`DimensionDictionaryService#sample`，页面保存时保留），随发布上线；时间列与标为不使用的列不采样，不提供整表采样；默认取值也在“维度”页设：组合表（有 `lookup`）的筛选条件列与统计范围列存清单 `lookup.defaults`（`DimensionDictionaryService#withDefaults`，取汇总值时不写），其他表的统计范围列存 `scope.default`，“口径”页只显示、保存时不改它；每列超过 `VALUE_LIMIT` 个取值记为过多；读取失败或超时按列记录原因（`DatasetService#readFailure`），页面显示“采样失败：原因”，与“取值超过 500 个”“尚未采样”区分。层级：范围列设了上级列后，保存时 `DimensionDictionaryService#chainColumns` 连成从上到下的层级，变化的层级经 `CaliberService#hierarchyCombos`（`DatasetService#distinctCombos`，与采样同一天、只取层级列，条件为清单第一个口径、固定范围及层级外各范围维度的默认值（`CaliberService#defaultConditions`），上限 `CaliberService#COMBO_LIMIT`）读出组合，存入字典 `chains`，读取失败则不保存；`POST /dimensions/chains/sample` 重读全部层级。页面“层级”区以树展示组合，`DimensionDictionaryService#shape` 标出跨层同名、只有同名下级、多个上级；不再按取值登记上级取值。编译：`CaliberCompiler#scopeMember` 把叫法、可选取值及别名（隐藏值不列）、上级维度、汇总值写进 Cube 维度说明，范围可选取值为旧清单 `values` 与已登记别名取值的并集（`CaliberCompiler#scopeValues`；页面保存的范围没有 `values`，说明只列已登记别名的取值，门禁只校验别名）。门禁：`CaliberQueryGate#scope` 对别名拒绝并给出原值写法，按人设的上下级，取值属于相邻层级（如二级取值写在三级上）时拒绝并指出正确维度；空结果且同时按多个范围维度分组时，`CaliberQueryGate#emptyScopeNote` 提示只保留用户要求的分组；问数时 `calibers.md` 的“统计范围取值”（`CaliberCompiler#scopeValueLines`，去掉汇总值与隐藏值，单列超过 `CaliberCompiler#LISTED_VALUES` 个只列有别名的）给出各范围维度的原值，由模型把简称、别称、错字对到原值；Cube 维度说明同样列出；门禁以采样取值为准校验（`CaliberCompiler#scopeValues`），不在其中时拒绝并给出最接近的原值；已登记的别名由 `CaliberQueryGate#resolveAliases` 直接换成原值，并在结果后附“取值说明（平台）”。`CaliberQueryGate#relocate` 再把写在某级的取值移到组合表里它出现的最高一级（用户点名了上级时不移）；`CaliberQueryGate#completeScope` 在校验通过后补齐 filters：分组且未筛选的维度排除汇总值（`not_in`）；筛了下级明细值时，组合表中上级路径唯一则上级取具体值（`CaliberQueryGate#chainUppers`），否则上级排除汇总值并分组（逐级补到最上层）；已分组或取明细值的最低一级以下的层级取汇总值；其余未提到的范围维度补默认值。归因（用户决定，2026-12-12）：口径知识库不用“指标归因”技能（`ChatController#rejectCaliberAttribution` 拒绝，前端不提供该选项），改为逐级下钻：问数提示词（`DataAgentConfig#QUERY_EFFICIENCY_RULES`）要求问“为什么变化”时在同一轮内先查两期总数，再按各范围维度最上一级分组，每层两期结果先用 `run_python` 算出变化并排序，固定变化最大的取值逐级拆到最细一级，只有同名下级的取值（Cube 维度说明列出）不再往下拆；结果按范围维度分组时，`CaliberQueryGate#groupedScopeNote` 由 `WrenScopedMcpClient` 附在结果后，说明不含总数、各组不能相加、总数另查一次不分组的结果，并按人设的上下级给出下一级的拆分写法；`RunPythonTool` 计算环境不可用时提示只列原值、不心算。发布：`DimensionProbe#stageIssues` 在 `CaliberReviews#stage` 中删除无清单的孤立字典，字典解析、与清单矛盾或登记了模型没有的列为错误，口径条件、汇总值、默认值或已登记别名的取值不在最近 7 天数据中为错误（人勾选“保留”放行；清单与维度设置都与已发布版本相同的表降为警告，数据变化不阻断其他表发布）。
- 口径与维度在页面配置（spec163 A4，ADR0165）：业务文档只提供表说明与指标，口径轮（`ModelingTurnRules#CALIBER`）只起草这些内容，新清单是整表清单；口径（名称、分组、条件、说法、含义、单位、可相加）与统计范围（`scenario.scope`、`scenario.fixed_scope`）只由人在“口径与维度”页配置，`WrenProjectFilesystem#caliberGuard` 用 `CaliberPageParts#agentViolation` 比较写入前后，任何轮次有变化即拒绝，有页面配置内容的清单助手不能删除；考核设置只能补在已有同名口径上。维度页（`DimensionDictionaryService#view/save`，`PUT /dimensions` 按列提交）列出全部候选列（`DimensionProbe#candidates`：清单与字典用到的列及模型其余列，排除度量与时间列），取值只来自采样（`CaliberService#values` 对 `DimensionProbe#profiled` 的列读取，标为不使用的列不读）；保存时统计范围写回清单 `scenario.scope`（新维度名 `<列名>_dim`，不写 `values`），其余写字典，编译并 `DimensionProbe#crossCheck` 通过后落盘，若表说明此前已核对则由 `CaliberService#stampReviewed` 记为保存人重新核对。口径页（`CaliberService#saveRows`，`POST /rows`）新建、改名、修改、删除与按取值批量新建口径，保存前整份编译并由 `CaliberService#rowProblems` 拒绝口径名或说法重复、条件完全相同且取同一指标列（`CaliberList#twinProblems`，发布检查同样阻断；表单可为口径选“指标列”写 `value.measure`，同一条件的时长、占比等口径以此区分）、与取值别名冲突，`CaliberSources#apply` 记为手工编辑，所存行由 `CaliberService#stampReviewed` 记为保存人已核对、仍需验证。两接口要求 MANAGE 并在工作区锁内复核。上级列只能选已采样的范围列，上级取值由层级组合表给出（见上方 spec164 采样与层级）。页面结构：`CaliberOverview` 按业务分组、每张表一行，只给一个状态（`caliberPresentation#tableStatus`）和下一步操作；进入表后 `CaliberStepper` 是统一页头，页签“表说明 | 维度 | 口径 | 验证”经 URL 切换（`CaliberReview`、`CaliberDimensions`、`CaliberRows`、`CaliberVerify`）。移出知识库的表（模型已删除）：其清单与明细声明保留在草稿，`CaliberCompiler#dormantModel` 识别后 `CaliberCompiler#sync` 删除其生成的 View/Cube 并给出警告，`CaliberReviews#stage` 经 `CaliberCompiler#dropDormant` 不发布它们，`CaliberCompiler#check` 与口径总览跳过；表加回后自动恢复。
- 汇总与明细混合的表（spec180，ADR0185）：`TableMix#read` 在关联、上传、重新采样时读一期数据（日表从前天起、月表从上个月起，都没有时取表内最新一期），一次扫描标出每个文本列是否既有汇总值又有其他取值，结果存在采样 JSON 的 `mix`；读不到为 UNKNOWN，不当成普通表。起草时 `WrenProjectFilesystem#caliberGuard` 拒绝为混合表新建明细声明，`TableMixDraft#fill` 在整表清单写入后填 `lookup` 和条件列；发布时 `RowCatalogs#write` 按声明的账期与固定条件复查，仍混合则阻断。已有的表由人经 `PUT /calibers/mix` 切换（`CaliberService#combine` 把明细声明改写为清单，需重新核对和验证）或保持现状（记在 `.platform/table-mix-kept.json`），`POST /calibers/mix/detect` 补查早先关联的表。问数时对象没有汇总行、只有各组成项的，`NameCatalog#parts` 判定后逐项列出并说明没有总数；同名处于不同上级下仍列出请用户选。
- 按用户原词取数（spec165 P1，ADR0168）：清单根键 `lookup`（`CaliberList.Lookup`：汇总值、默认值、业务叫法、读取方式）由人经 `PUT /calibers/lookup`（`CaliberService#saveLookup`，MANAGE 校验、持锁后复核）开关（混合表由平台填写），助手不能写，去掉即恢复按口径取数。打开后 `CaliberRows#view` 生成保留来源表全部行的单段视图，`CaliberRows#cube` 以真实列为维度，度量仍为“恰好一行才返回值”。发布时 `RowCatalogs#write` 读维度列与指标生成 `name-catalogs/<清单>.json`（`NameCatalog`，只存取值与存在的组合；与其余各列几乎完全交叉的一列——如省份——由 `NameCatalog#factorable` 识别后单独存储为取值集合，组合数至少减到四分之一时才拆，JSON 带 `version`，旧格式仍可读，定位结果与不拆时一致，spec170），并用 `RowCatalogs#check` 核对：漏登记维度、口径会取到另一行的阻止发布，多处同名给出提醒；上传表和写了 `read: full` 的表读全表；其余外部数据源的表由 `DatasetService#recentRows` 只读一期：日表读前天，月表读上个月，没有数据时依次往前（日表共试 7 天，月表共试 3 个月），都没有则不能发布。只读一期时，对不上名称的拒绝信息会写明按哪一期核对（`RowQuery#seen`）。开关在口径页“口径”页签（`CaliberLookupCard`），保存为草稿，验证并发布后生效。问数时 `WrenQueryContextMiddleware` 在系统提示的 MDL 之后附上名称清单（`CaliberRows#choices`：业务、统计对象、业务叫法、维度值与别名，不含层级；一组取值过多时不列）；同一段还逐表列出统计对象、查法、日表或月表、指标和常见问法，含未打开 `lookup` 的指标表、考核结果和对象统计表，由模型自己拆问题、选表、对词，平台不再逐句给提示（spec166）。Wren 标准的 `time_dimension` 由 `CaliberQueryGate#timeAsPeriod` 换算成 `period`。模型在 `filters` 写 `term:eq:原词`（业务叫法）、`value:eq:原词=维度值` 或 `none:eq:原词`（新写法见下方 scope），`RowChoices#resolve` 只核对事实：原词出自本轮原话（追问可沿用上文，下钻可用本轮结果中出现的名称）、原值是本表的业务叫法或名称目录中的名称；原值不存在时附最接近的本表名称，或由 `RowQuery#elsewhere` 指出它在哪张表的哪一列（未打开 `lookup` 的表按口径名指出）；模型给多个候选时先问用户；字面不同的对应采用并要求回答写明（ADR0170），记为“模型理解”。`RowQuery#prepare` 在现有组合中取其他条件最少的一行并补齐全部维度条件；没有该组合，或唯一的行还受用户没提到的条件限制时，拒绝并说明可查什么；多处同名时逐处各查一次、不相加；分组时排除汇总值并同时返回不拆分的总数。没说时间时由 `WrenScopedMcpClient#latest` 按 `RowQuery#latestProbes` 逐期点查（日表从前天、月表从上月往前，最多 7 天或 3 个月，找到即停，不按账期排序扫全表，本轮缓存），都没有数据时用名称目录的采样期并在说明中注明；走势取最近 30 天（月表 12 个月）。附带查询经 `WrenQueryGateway#callAuthorized` 执行，每次复核撤权。口径分组名默认视为“表统计的对象”，原话里的这个词不再加条件；但分组名与名称目录中的某个取值同名时（如分组名“咪咕视频”同时是产品取值），`RowQuery#own` 不把它当统计对象，仍按该取值筛选，纯体系名（如“全场景”）不受影响。
- 原话核对（spec171，ADR0176，取代 spec170 的字面交代检查）：选表、对词与拆分对象由模型决定，平台不扫描原话理解用户。模型写的条件值必须是本表精确的维度值或业务叫法（`RowChoices#resolve`），否则拒绝并附本表较小维度的全部原值（`RowQuery#choices`），较大维度提示用 `find_names`；mention 必须出现在原话里；用户写了日期而查询没有 `period` 时拒绝（`QuestionCoverage#of` 只用于识别日期）。原话中模型没有用上的词由模型自己判断，只把它在 `ignore` 中声明的词记为“未使用”并要求回答开头说明；漏用的风险由评测（`scripts/qa/eval.py`）衡量。核对无状态：同一查询总得到同一结果，不再累计拒绝次数或升级为“请用户补充”。按口径取数的表（视图按口径 `UNION ALL`，带派生列 `caliber`）同样接受 `scope`：`value` 须为精确口径名或其同义词，由 `CaliberQueryGate#scoped` 写成 `caliber:eq:`（几个口径写 `caliber:in:` 并按口径分组）；`analysis`、`assumptions`、`separate`、空的 `scope`/`groupBy` 不影响取数，直接去掉，只有非空 `groupBy` 拒绝并点名；没有口径清单的 Cube 只接受官方参数。回执 `grounding` 在构造查询时记录每个维度的来源：用户原词、别名、模型理解、业务叫法带出、平台补全的上级、表默认值、汇总、按此分组；账期以日期书写（`Grounding#periodText`），不带运算符。
- 结构化查询参数（spec169，ADR0172）：口径问数知识库的 `query_cube` 由 `WrenScopedMcpClient#withPlan` 在官方参数之外增加 `scope`（每项为用户原词 `mention`、本表原值 `value`、可省略的维度 `column`）、`groupBy`、`analysis`、`assumptions`、`separate`；`PlanArgs#read` 在 `RowQuery#prepare` 入口把它们翻译成上面的选择条件与分组后去掉，Wren 收不到这些键。原值、原词须出自原话、漏写名称、组合与口径门禁照旧核对；只属于一个维度的取值不必写维度，写了维度时由 `PlanArgs#pin` 核对该维度确有此值。原话中没写进参数的词按上一条“原话核对”拦一次；属于另一个对象时写进 `separate`；`assumptions` 要求回答开头写明，`analysis` 不参与筛选。旧的 `term/value/none/said/ignore/rest` 写法仍接受。`find_names` 的候选池含维度名并注明“按它拆开写 groupBy”；已发布 Cube 说明中的旧取数写法由 `CaliberContext#cubeText` 读取时换成指向“查询写法（scope）”。`dimensions` 与 `groupBy` 认同样的写法（维度名、来源列、中文名），账期检查按翻译后的分组判断（`PlanArgs#grouped`），多期未按账期分组时提示写 `groupBy`。完全相同的取数调用失败两次后，`WrenScopedMcpClient` 本轮不再把它发给 Wren，并在错误后要求改参数或用已有数据作答；其他查询和拒绝原因不受影响。用户原词就是人配置的业务叫法时（`RowChoices#resolve`），一律按人配置的条件取数，不采用模型写的其他原值，并在取值说明中告诉模型；该词来自上文、而用户本轮已说出模型所写的原值时，按本轮的说法。
- 答案溯源（spec170，ADR0173）：`RowQuery#prepare` 产出 `Grounding`（表、每个条件的原词、列、原值与来源类型——用户原词、别名、模型理解、平台补全的上级、表默认值——未使用的词、账期及依据、名称目录采样期），`WrenScopedMcpClient#queryResponse` 写入回执 `grounding`；附带查询（不拆分的总数、同名的其他位置）各自写进回执 `companions`（标签、参数、结果行），回执另带本次参数 `args`。口径表结果为空时说明“组合存在、该账期没有数据”，不建议 `check_query_dimension`。前端 `answerSources#citeNumbers` 把答案中的数字对到本轮查询单元格（按显示精度取整）、单位换算（含结果行自带的单位列，如考核结果 `unit`）或两格之差/比/占比、文本单元格中的数（如目标原文）、`compute` 结果表与 `run_python` 输出，分为查询、换算、计算、未核对四类，`CitedAnswer` 在数字后加角标（`Markdown` 渲染表格时先剔除角标再判断完成率进度条和达标状态徽章；角标由 CSS 画出、不是文字，复制数字时不会带上）并打开只读来源面板（数据行高亮、口径卡、原话中条件词与未使用词标注、条件来源、表/账期/采样期/文档/发布版本、折叠的技术详情），回答操作栏“来源”打开查询和计算清单，可从明细返回清单。不提供改条件重查，模型不写引用标记。
- 相关报表（spec172）：`DatasetEntity` 的 `report_name`、`report_id` 由人在数据集详情页配置（`DatasetService#updateReport`，MANAGE，不标记草稿、不影响发布）。查询成功后 `RelatedReports#describe` 用 `QuerySources#of` 从已发布快照反查实际读取的原始表：指标 Cube 取其口径清单的 `model`，对象统计表入口取声明的 `model`，考核 Cube 按结果行或筛选中的口径名对到各自清单（没有口径名的计数按主体、考核项、角色、所属主指标筛选缩小范围，线下填报项没有表），连同当时的报表名称与 ID 写入回执 `sources`、`offline`；反查失败只记日志，不影响查询。前端 `answerTables` 在回答操作栏按物理表去重计数，点击“原始表”查看报表链接和可复制的表名，没有报表时注明未关联，来源列表和面板也写原始表，不写中间 Cube 名；`tablesBehind` 按数字所在行定位来源面板中的原始表与报表，`compute` 结果按回执 `inputs` 追到原查询。链接为 `GET /api/report-link` 返回的地址前缀加报表 ID，在新标签页打开；报表权限由 BI 判断。普通知识库的自由 SQL 不带报表。
- 考核结果（spec159 P1，ADR0159）：口径可选写 `where_by_period`（`CaliberList.PeriodWhere`，按账期分段的条件，各段按时间先后、不重叠、首尾相接，与 `where` 不重列）、`value`（`CaliberList.Value`：所取度量、存储形态 `monthly`/`ytd_cumulative`、展示单位、换算系数，系数可写分数如 `1/600000`）与 `assess`（`CaliberList.Assess`：主体、考核项、主指标/扣分项及其主指标、考核方式 avg/sum/latest/any_reach、考核窗口、目标、方向 `>=`/`<=`）；解析时由 `CaliberList#periods` 按账期格式校验，三者计入 `CaliberSources#hash`（未写时不计入，旧核查记录有效）。明细段：分段条件生成一个 `(账期 BETWEEN … AND 条件) OR …` 项（`CaliberCompiler#filters`，账期列保持原值），清单中有口径写 `value` 时视图增加 `caliber_value`（换算后、`DECIMAL(38, 6)`）与 `caliber_unit`，Cube 增加度量 `unit_value` 与维度 `value_unit`；没有新字段的清单编译结果与之前逐字一致。考核段：Wren 0.18 的视图不能引用视图，`CaliberAssessment#compile` 直接对各模型为每个考核口径生成一行（与明细段共用取数条件，范围列取默认值，内层按账期一行、外层按方式聚合：区间平均、各期相加、年内累计取窗口内最新一期、任一期取最好值），全知识库合并为 `views/assessment_view` 与 `cubes/assessment_results`（`generated_by: calibers`），输出完成值、目标、目标原文 `target_text`、方向、状态（已达标——含 `>=` 下累计已超目标而区间未结束、未达标、进行中·暂达标、进行中·暂未达标、无数据、平台无数据——表中从无该口径的行）、完成率（仅 `>=`）、实到/表内已到/应到账期数、最新账期与归组列 `main_group`（扣分项取其主指标、主指标取自身，问数按它把主指标与扣分项一起列出）；清单顶层可写 `offline`（`CaliberList.Offline`：不由平台统计的考核项，只有主体、考核项、角色、主指标与目标原文），`CaliberAssessment#offlineRow` 为其生成无取数的常量行，状态恒为平台无数据，与主指标同组列出，`CaliberDocumentCheck` 同样要求其各格能在文档中找到，并由 `CaliberDocumentCheck#offlineRows` 读出文档中带“口径名”“登记表”列的表格里登记为本表的行，未写进 `offline` 的拒绝写入；“按文档更新”核对无差异时口径轮也把清单原样写回一次，使 `CaliberSources` 记下最新文档版本，否则该表会一直显示“文档有更新”；视图列加 `a_` 前缀避免与 Cube 成员同名，不用 `||`。扣分项的 `main` 须是知识库内写了 `assess` 的主指标、考核口径名全库唯一，否则 `CaliberCompiler#sync`/`#check` 报错；`CaliberCompiler#writeAssessment` 在发布暂存中按实际发布的清单重写。问数：`CaliberCompiler#rules` 有考核口径时增加 `## 考核结果`（考核类问题先查考核 Cube、直接引用、平台算不出的数如实说明；原因与建议可依据同组指标和逐期走势推断，须注明是推断、需业务验证，ADR0166）；`CaliberQueryGate#check` 要求读完成值、目标、完成率时按 `caliber` 分组或筛选单个口径，计数度量可按任意列分组；`#checkResult` 不拒绝考核 Cube 的空值（即无数据），回执附 `CaliberQueryGate#assessmentNote` 代替“不能相加”说明；`#checkSql` 拒绝对 `assessment_view` 写 SQL。起草（P3）：业务文档按 `docs/samples/caliber-assessment/考核文档模板.md` 每行写一个考核口径，`ModelingTurnRules#CALIBER` 规定文档用词到枚举的固定对应（主指标→main、区间平均→avg、不低于→">=" 等），格子留空或用词不在对应里时不写 `value`/`assess` 并提问；确认轮与对话轮只改已有口径的 `value`/`assess`，不再把目标写进 `note`；`CaliberDocumentCheck` 把分段条件列计入已用条件列，并要求主体、考核项、主指标、展示单位、换算系数、考核区间、分段账期与取值、目标都能在文档中找到。验证试算（EXPLAIN 评估后执行，P2）与前端考核表格（P4）尚未实施。
- 对象统计表（spec160，ADR0161；原称明细表，代码与声明目录仍用 detail）：口径知识库中由人在业务文档开头声明“对象统计表：`表名`”（旧写法“明细表：`表名`”同样识别；或“表类型：对象统计表”，`BusinessDocumentService#declaredDetails`）的表，不写口径清单，改写明细声明 `details/<名称>.yml`（`DetailDeclaration#parse`：模型、入口名、主题、固定条件、可用列、时间列与“最新”滞后天数、粒度、必须筛选的范围及默认值、不可相加列、问题路由）。口径轮按 `ModelingTurnRules#DETAIL` 起草（`WrenProjectFilesystem#detailGuard` 要求能编译、文档确有声明、该表没有口径清单），对话与答复轮只改已有声明。`CaliberCompiler#sync` 按声明生成带生成标记的入口视图 `views/<入口>/`（`DetailDeclaration#statement`：所列列 + 写死的固定条件，不能手改、不进资产核查），并把明细表写进 `knowledge/rules/calibers.md` 的“明细表”小节与问题路由。口径页把声明作为一项核查、验证（`CaliberService#verifyDetail` 对入口生成一条示例 SQL，草稿上 dry-plan 加 EXPLAIN，不读数据）；`CaliberReviews#stage` 暂扣或阻断未通过的声明，`CaliberReviews#coverage` 要求每张表有清单或声明、至少一张口径表、一张表不能两者都有。问数时 `WrenScopedMcpClient#callTool` 在口径知识库对 `run_sql` 调 `DetailQueryGate#check`：没有已发布明细表时沿用整库拒绝；否则只允许引用入口视图（原表、口径表、口径视图拒绝），并用 JSqlParser 检查时间列条件、范围列筛选或分组、不可相加列的 SUM/AVG 须按粒度分组或以等值条件固定，`yyyymm`、`yyyymmdd` 时间列与格式不符的取值比较（如月表写 `20261001`）一并拒绝，解析不了的一律拒绝。发布时 `RowCatalogs#write` 按与名称目录相同的取期规则（日表从前天起、月表从上个月起）经 `DatasetService#detailValues` 只读各文本列的去重取值与组合，写入 `name-catalogs/detail.<名称>.json`（`DetailValues`），读不到只提示、不阻断发布；`CaliberContext#table` 在 `open_table` 中附声明的补充说明和按首个必须指定列分组的实际取值，取值过多的列只列名。`DataSourceIntrospector#listTables` 同时列出视图，供 Doris 经 JDBC Catalog 挂载其他库、在同一库建带列注释的视图后在一个连接内选表；已在 Doris 2.1.11 本地验收（spec160 §16）。生成的口径、考核与明细视图 SQL 须同时兼容 MySQL 与 Doris：列名避开 Doris 保留字（考核视图用 `item_role`），不写会被 Wren 转成 `SIGNED` 的整数 CAST。

### 14.8 默认日期与普通知识库的取值（spec181、ADR0186）

- 默认日期只有 `DefaultPeriods` 一处规则：日表前日，月表上月；`RowQuery`、`CaliberQueryGate`、`DetailDeclaration`、`DatasetService` 共用。没有数据时往前试 7 天或 3 个月，回执写明换成了哪一期；只有按 period 分组才取 30 天或 12 个月。文档明确写了其他天数的对象统计表仍按文档。
- 所查账期没有数据时，`WrenScopedMcpClient` 返回“没有数据”和最新一期，不再报“对应了多行”；真正对应多行仍拒绝。所查日期不晚于默认日期时不再试查最新一期。
- 没说的范围没有汇总行时，`RowQuery` 另查一次逐项结果，不反问；对象统计表把必须筛选的列写进 SELECT 也算满足。
- 普通知识库的取值：关联、上传、重新采样时读一期文本列的不同取值，存在采样 JSON 的 `values`；发布时 `RowCatalogs#writeValues` 写成 `name-catalogs/values.<模型名>.json`，问数只读已发布内容。编号、长文本、超限的列写明原因；上传表没有采样取值时发布时现读。
- 普通知识库问数：`WrenQueryContextMiddleware` 附各表取值与默认日期，取值多的列用 `find_names` 查；查询为空时回执附相近的实际取值。统计表的 `run_sql` 没写时间则退回并给出写法；逐条记录的表没有默认日期；登记了受限事实表的仍先问日期。
- 普通知识库超过 8 张表时，`ModelDirectory` 用表目录代替整份 `wren://mdl`，字段由官方 `describe_model` 读取，平台在其返回后附该表取值。

## 15. 正式环境发布

[ADR0179](docs/adr/0179-release-container.md)、[ADR0182](docs/adr/0182-release-branches.md) 和 [spec175](docs/specs/175-version-release.md)。版本发布通过 DeploymentController 复核 JWT 对应账号是否在发布名单内。独立 Java 发布容器在应用专用网络接受带内部密钥的 HTTP 请求。Source#branches 默认读本地跟踪分支，手动刷新异步读取远端并在内存保留最近成功的候选列表。手输和选择分支共用 Settings#allows 校验，Source#fetchTarget 单独从远端拉取，列表不参与准入。安装默认开放全部合规分支，可按环境收窄。按确认提交和安装时控制脚本部署，与 SSH 共用正式锁。任务在应用替换期间继续，启动失败先按批次保存候选容器日志，再尝试恢复原镜像。日志原文分页，服务日志默认 500 行并支持时间范围。文件摘要有界，不新增业务表。见[手册](docs/guides/66-web-release.md)。
