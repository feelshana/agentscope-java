# AGENTS.md — agentscope-dataagent

> AI 编码助手在本仓库工作的「宪法」，每次对话自动生效。只写**当前有效**的规则；历史演变见 ADR 索引。
> 动手前先读 [ARCHITECTURE_zh.md](ARCHITECTURE_zh.md) 相关章节；新功能先写 spec，架构取舍写 ADR。

## 1. 项目定位

基于 AgentScope（HarnessAgent + ReActAgent）的多租户数据分析 Agent 平台，核心流程是**通过 Wren 语义建模 + 问数**（数据集组即 Wren project）：

- 问数助手 `data-agent`：在授权的已发布工程上使用官方 Wren usage 技能；`WrenScopedToolkitMiddleware` 为每次调用注册受权限约束的官方 MCP 工具（`run_sql`、`recall_queries`、`get_instructions` 等，只读），配合 `render_chart` / `run_python`；口径问数知识库改为分层上下文：系统提示只放规则与表目录，表说明与名称经平台工具 `open_table`、`find_names` 按需读取，召回由平台做（ADR0171）。
- 建模助手 `modeling-agent`：通用 AgentScope Agent，使用同版本官方 Wren skills、原生文件工具和受权限约束的 `wren_cli`；工程 YAML 是唯一事实源，页面显式发布后才用于问数。
- Wren-only：没有物理 SQL 直查回退；知识图谱链路已停用，不要向 KG 方向新增功能。

## 2. 文档地图

| 位置 | 内容 | 何时读/写 |
|---|---|---|
| [ARCHITECTURE_zh.md](ARCHITECTURE_zh.md) | 当前实现：装配、主流程、工具链、数据模型；第 14 章为建模与问数的当前运行约束 | 改代码前读；改主流程/装配/工具链/数据模型后同步更新 |
| [docs/adr/README.md](docs/adr/README.md) | ADR 索引与"当前有效主线" | 做架构取舍时追加新 ADR（只增不改） |
| [docs/specs/README.md](docs/specs/README.md) | spec 索引；顶层为进行中，`done/` 为历史 | 中大功能先写 spec，确认后再写代码 |
| [docs/guides/](docs/guides/) | 部署、发布、并发与容量 | 运维与发布操作 |
| [docs/reference/](docs/reference/) | 专题参考；新人先读[关键链路导读](docs/reference/core-flows-guide.md)（建模、口径、组合表、问数八步） | 换账号上手、查专题细节 |
| [docs/ai/](docs/ai/) | 多 Agent 共享记忆（当前任务、决策、会话日志） | 每次开始/阶段完成时按 shared-memory 流程读写 |
| [docs/test-reports/](docs/test-reports/) | 日期命名的验证与复盘报告 | 记录真实验收结果 |
| `docs/migrations/`、`docs/fixtures/`、`docs/samples/` | SQL 迁移、验收脚本、样例业务资料 | 按需使用 |
| [docs/archive/](docs/archive/) | 历史资料（旧评审、旧计划、导入分支、原型） | **不作为当前依据** |

## 3. 技术栈

- 后端：Java 17 + Spring Boot 4.0.4 WebFlux + Spring Data JPA；JDBC 等阻塞调用必须 `subscribeOn(Schedulers.boundedElastic())`，禁止阻塞事件循环。
- 前端：React 18 + TypeScript + Vite（`frontend/`，构建进 `classpath:/static/`）。
- 存储：默认 MySQL 平台库（`h2` profile 切换文件 H2）；上传物理表在独立的数据集 MySQL；可选 Redis 会话协调。
- 构建：standalone 项目，根 `pom.xml` 直接构建，依赖同仓库 harness/core/OpenAI 扩展；格式门禁为 Spotless。框架变更后先在上层仓库执行 `mvn -pl agentscope-harness,agentscope-extensions/agentscope-extensions-model/agentscope-extensions-model-openai -am install -DskipTests`。

## 4. 分层纪律（最重要）

1. 业务代码只写在四个包：`web/`（API、权限、审计）、`tools/data/`（问数与建模工具）、`dataset/`（数据资产）、`runtime/`（装配、网关、通道）。
2. ReAct 循环、沙箱生命周期、会话路由、工具反射执行一律复用 `agentscope-core` / `agentscope-harness`，**禁止在业务层重新实现**。
3. 不确定框架内部行为时先查 harness/core 源码，禁止臆测框架 API。

新增依赖须通过`ArchitectureDependencyTest`；下层不得回调HTTP/应用装配，历史非JPA反向依赖按精确类对管理，不为过门禁批量放宽。职责与五条主线边界见[依赖契约](docs/reference/architecture-boundaries.md)及ADR0144。

## 5. 硬性规则

### 后端

1. **多租户与共享**：资源归属用 `ownerId`；知识库可见性经 `KnowledgeBaseAccessService` 的 QUERY/MANAGE 校验。`DatasetScope` 表示当前请求用户及本轮选库，不能把共享库 owner 当运行用户；null scope 不得扩大权限；共享写入受权限与资源锁约束，排队后复核撤权。
2. **新 HTTP 端点**：参照 `ChatController` —— `(String) auth.getPrincipal()` 取 userId → `AgentAccessGuard.require(userId, agentId, Tier.X)` → 需要时记审计/用量；数据集类接口在服务层再做 owner 校验（参照 `DatasetService#get`）。
3. **查询边界**：语义查询只经官方 MCP/CLI，只读、遵守 strict_mode 已声明模型边界，允许官方 LIMIT/OFFSET，不改写官方 MDL；禁止物理 SQL 回退或平台业务路由。`WrenQueryAccess` 校验本轮范围和 QUERY，调用前及排队后复核撤权。
4. **建模写面**：只通过原生 `write_file`/`edit_file` 和 `wren_cli` 修改当前用户有 MANAGE 的单库草稿；禁写平台文件、禁止路径逃逸、任意 shell 与 profile 切换。基础建模维护模型、关系与 knowledge，Cube/View 不读不写；口径清单 `calibers/` 与明细声明 `details/`（文档声明“对象统计表：`表名`”、且没有汇总与明细混合的表，原称明细表，ADR0161）只用于建库时选定的“口径问数”知识库（普通知识库不可写，ADR0156），由口径轮次照业务文档起草表说明与指标（首次发布前由页面自动排队，已发布库在口径页逐表发起），口径（名称、条件、说法）、统计范围与 `dimensions/` 维度设置只由人在“口径与维度”页配置，任何轮次的助手都不能写（ADR0165）；口径问数知识库中决定取哪一行数的硬约束（口径条件、范围、账期、默认指标）只写清单，问题路由、回答要求、说法等软知识只在用户对话与答复轮写 `knowledge/rules/`、`glossary/`，规则不得写取数条件，`calibers.md` 由平台生成，不写表间关系（ADR0158）；初始化建模只补列描述、不提问，其生成的 View/Cube 任何轮次不可直接改（spec149）；View、ref_sql 只在页面声明的资产轮次起草（问数优化用 `propose_modeling_change` 提议规则、关系、计算字段，不提议 View；建模对话仅在用户明确要求时提议 View 并直接起草），验证核对 dry-plan 展开的 SQL 并经 EXPLAIN 解析列名、不读取数据，核查和验证结论只能由人写入（ADR0128、ADR0132）；问答对不由建模生成；分析思路 `knowledge/rules/playbooks.md` 只在用户对话与答复轮按原话写，平台只核对步骤对到的表与成员、不阻止保存（spec171）。
5. **上传数据集物理表**：一律 `ds_` 前缀落在数据集 MySQL。
6. **知识库范围**：每轮有效授权范围同时写 `ConversationScopeRegistry` 和 RuntimeContext 的 `DatasetScope`，问数仅零/单库、建模限定单库，多库/全选拒绝；历史多库重新选择；`done.sessionKey` 是 conversationId。
7. **语言**：代码注释/Javadoc 用英文；面向 LLM 的文本（`@Tool` 描述、系统提示词、SKILL.md、图表标题、返回给模型的错误信息）用简体中文。
8. **Spring 注入**：用构造器或 `@Bean` 方法参数；多构造器时只给完整构造器标 `@Autowired`；本类内定义的 Bean 不得字段自注入。

### 前端

1. 函数组件 + TS 严格类型；新页面先看 `frontend/src/pages/` 同类页与 `components/` 复用件；不引入新 UI 组件库/图表库（图表统一 ECharts）。
2. API 调用统一走 `frontend/src/api/*.ts` 的 `apiFetch`；SSE 协议（`capacity`、`tool_call/tool_result/token/done/error`）改动必须前后端同步。
3. `done` 帧的 `sessionKey` 是 conversationId，不是存储层 sessionKey。

### 文档

1. 改主流程/装配/工具链/数据模型 → 同步更新 ARCHITECTURE_zh.md 对应章节，引用代码用「类名#方法名」，禁止写行号。
2. 架构取舍按第 7 节判断表写 ADR 并更新 [ADR 索引](docs/adr/README.md)；ADR 正文只增不改，被取代时只改状态行。
3. 改 `application.yml` 配置项 → 同步 README 配置表与 ARCHITECTURE_zh.md 第 12 章。
4. 中大功能 → 先写 `docs/specs/NNN-<name>.md`（模板 `000-template.md`），确认后再写代码；完成并验收后移入 `docs/specs/done/`。
5. 本文件只写当前有效规则，不按 ADR 逐段追加历史；过期内容直接改写或删除。
6. 规模上限（`DocsConsistencyTest` 检查）：AGENTS.md ≤ 150 行；`docs/ai/CURRENT_TASK.md` ≤ 80 行；ARCHITECTURE_zh.md 单章 ≤ 250 行。超出时先合并或删减，不提高上限。

## 6. 当前有效边界（只列稳定边界，细节见 ARCHITECTURE_zh.md 第 14 章）

- 建模：官方技能 Auto-pilot，不改官方技能文件；基础建模 Cube/View 不读不写；问答对不由建模生成；建模不查询任何表的数据（上传表与外部表相同，行数和日期范围由平台在上传时记录，ADR0135），SQL 只用 dry-plan 检查且禁止笛卡尔积。
- 建模变更治理：修改直接进入草稿，在每轮"AI 建模结果"中逐条查看、编辑，草稿栏统一发布，不逐项确认（ADR0111、spec092 §7）；例外是 View、ref_sql 须逐项核查和问题验证后才能发布（ADR0128）；初次建模只做基础；问数优化按常用问题分析缺口，只提议规则、关系、计算字段（关联靠关系，ADR0133）：默认过滤只写 `## Default filters` 规则；查询模板（公共视图）只在用户明确要求时起草、配 `## Canonical tables` 规则，日后从已确认问答提炼；加工表不作默认，问数不做平台路由（ADR0129、ADR0131）；无业务文档的自动建模不写业务规则；业务文档多份、只由用户上传。
- 问答：只来自用户逐题确认、问数点赞与资产验证确认，发布后可被召回；确认后其依赖的模型、资产、关系或规则有变化时待复核，复核前不作为示例发布（ADR0130）。
- 表类型：同一列、同一账期既有汇总值（全部、全国等整个取值）又有明细的表，由平台读数据判断，一律走维度组合表（`lookup` 由平台填写，助手不能写）；已有的表由人在口径页“改为组合表”或“保持现状”，未决定的对象统计表不能发布（ADR0185）。
- 时间门禁：外部数据源事实表窗口存平台数据库，不写入 MDL；建模、问数、问题验证共用逐表检查，已发布 View、ref_sql 继承依赖表窗口；上传表不设门禁。
- 问数：只有登记了受限事实表的库才"缺日期先问"，有已发布口径清单或明细声明的表除外：汇总指标表（有口径清单的表，清单可不分口径、整表一个统计）没说时间时由平台按服务日期在本次查询补条件：日表取前日、月表取上月，那一期没有数据时用最近一期并注明；问走势（按账期分组）时日表取 30 天、月表 12 个月，显式账期保持原样并校验（ADR0186），对象统计表（明细声明，原称明细表）按声明取最新日期；统计必须来自 SQL 返回值；口径指标先按业务×统计对象选表，`query_cube` 须按口径名筛选或分组，范围维度说了取值才筛选、“按××”分组时平台排除汇总值并联动上级、没提到的由平台补默认值，取值须为采样原值，模型据 `calibers.md` 所列取值把简称、错字选成原值，已登记别名由平台换成原值（取值只来自人逐列触发的单日采样、随发布上线，别名只在口径页配置，ADR0165）；层级维度按保存时采样的组合表补条件：上级取具体值、本级按问题、下级取汇总（ADR0167），口径名不在清单时拒绝并提示先问；有已发布口径清单的原表及其口径视图不得 `run_sql`；口径问数知识库每张表都须有清单或明细声明才能发布、至少一张汇总指标表，`run_sql` 只能查人声明的对象统计表的生成查询入口，平台检查时间条件、必须筛选的范围和不可相加列，解析不了的 SQL 一律拒绝（ADR0161）；普通知识库由平台采样取值、随发布给模型，统计表同样用默认日期、逐条记录的表没有默认日期（ADR0186）；草稿清单未全部核查验证通过时知识库不能发布（spec149）；能由 SQL 确定算出的（分段条件、换算、考核聚合与达标判断）由编译器生成到视图，考核类问题先查考核结果 Cube，模型不换算、不补算（ADR0159）；原因与建议可据同组指标和走势推断并注明（ADR0166）。
- 工程整合：模型切换为全局管理员手动操作，每轮及辅助调用固定快照；不自动切公网；会话使用框架持久存储。SQL 问题投影仅在问题列表按修订流程维护，不绕过确认。
- 容量默认值均为单进程预算，不能描述为分布式全局容量。

## 7. 每个任务的工作流（Codex 与 Claude 通用）

**开工时**先用一两句话报告：变更类型、本次文档要求（spec 要/不要、ADR 要/不要，以及理由）。用户可当场纠正。

| 变更类型 | spec | ADR | 必须同步 |
|---|---|---|---|
| 修 bug、调提示词、加校验、小优化（**默认归入此类**） | 不写 | 不写 | 测试；受影响的 ARCHITECTURE 描述；提交说明 |
| 新功能或改变用户流程，跨模块且需要验收标准 | 先写，用户确认后再写代码 | 一般不写 | 完成并验收后移入 `docs/specs/done/`，更新 spec 索引 |
| 多方案取舍且影响长期；改变系统边界、产品方向、安全/多租户、数据模型；推翻旧 ADR | 视规模 | 写（模板 `docs/adr/0000-template.md`） | 旧 ADR 只改"状态"行为"已被 ADR-xxxx 取代"；更新 ADR 索引主线 |
| 改 `application.yml` 配置项 | — | — | README 配置表、ARCHITECTURE 第 12 章 |

- **需求调整**：进行中的 spec 直接修改并说明变化；已完成的功能被推翻时，写新 spec，必要时写新 ADR 取代旧决策，不改旧 ADR 正文。
- **规则落地**：同一条规则被违反两次，就改成代码约束或测试，不在文档里加强语气。
- **文档分层**：文档写结构、边界与原因；易变的数值和细节写在代码常量与测试里。
- **完成时**：运行第 8 节验证命令（含文档一致性测试 `DocsConsistencyTest`），执行共享记忆 Checkpoint，在最终回复中说明改了什么、验证结果、未验证的部分。
- **定期清理**：用户说"整理文档"或一个里程碑结束时，按 [doc-maintenance](.agents/skills/doc-maintenance/SKILL.md) 清理。

## 8. 验证范围（日常选测，合并/发布前完整验证）

在应用根目录执行，Windows 的 Python 命令为 `python`：

```bash
python scripts/check.py backend --tests QueryDataFilesTest
python scripts/check.py backend --unit
python scripts/check.py frontend --files auth-session.test.mjs
python scripts/check.py full
```

- 日常按改动运行相关类/方法；跨模块后端改动运行单元通道，涉及持久化、HTTP或装配时追加相关integration类。前端改动运行相关文件及`npm run build`；纯文档运行DocsConsistencyTest。无需每次重复全量、打包和三个前缀。
- 合并/发布前和CI必须完整`clean verify`，包含格式、全部后端、前端三个前缀、TypeScript/Vite构建及打包；日常选测不替代此检查。命令与标签见[CI指引](docs/guides/dataagent-ci.md)。
- 真实 LLM / Docker / Wren 条件测试的跳过须注明；真实Agent行为以重启后的日志验收为准，不能以提示词断言代替。

## 9. 测试约定

- 后端测试在 `src/test/java/...` 镜像被测包结构；工具、解析器、安全相关改动必须补 JUnit 用例。
- 多租户/越权逻辑（WrenQueryAccess、WrenProjectAccess、DatasetScope、QUERY/MANAGE、ACL）变更必须覆盖「看不到别人的数据」及排队撤权。

## 10. 提交约定

Conventional Commits：`feat|fix|refactor|docs|test|chore|perf(<scope>): 摘要`，scope ∈ `web|runtime|tools|dataset|frontend|marketplace|docs`。正文写：动机 → 方案要点 → 影响面 → 已执行的验证命令。

## 11. 共享记忆协作

- 项目级 Skill：[shared-memory](.agents/skills/shared-memory/SKILL.md)；共享文件在 [docs/ai/](docs/ai/)，多个账号使用同一份项目文件。
- 开始新任务前读本文件与 `docs/ai/` 下 PROJECT_CONTEXT、CURRENT_TASK、DECISIONS、SESSION_LOG，再核对 Git 状态和代码。
- 重要阶段完成后执行 Checkpoint：更新 CURRENT_TASK（只保留当前任务）、DECISIONS，追加 SESSION_LOG。
- "继续任务"优先恢复 CURRENT_TASK 的未完成事项；"保存进度/交接任务"按 Skill 流程执行。
- 建议、待确认方案和历史测试必须标明状态；不自动提交 Git，不覆盖或回滚他人未提交修改，不记录密钥和令牌。
