# spec 168：问数上下文分层与按需加载（口径问数知识库）

状态：已确认（2026-12-17），本地实施完成，真实模型回归见 [测试报告](../test-reports/20261217-spec168-layered-context-regression.md)。配套 [ADR0171](../adr/0171-layered-query-context-for-caliber-kb.md)。依据：[2026-12-17 上下文拆解报告](../test-reports/20261217-qa-context-trace-member-table.md)。

## 背景与目标

本机会员表实测，一道题调用模型 3 次，每次带 94,875 字系统提示：73% 是 `wren://mdl` 原文（原表禁止查询，Cube 也全量给出）；选表清单在系统提示和 `get_instructions` 里各一份且说法矛盾；口径库禁用的 run_sql 规则仍在；秒级时间戳位于第 6 千字，后面的内容每轮都无法用前缀缓存；高基数维度值全部铺进提示。表越多越糟，准确率和耗时都受影响。

目标：参照 Codex、Claude Code 的上下文工程，把口径问数知识库的问数上下文改成**“稳定前缀 + 目录常驻 + 细节按需 + 平台核对”**，模型自己选表、对词（ADR0170 方向不变），平台只给事实、检查和诚实返回。

借鉴的做法：

| 做法 | 来源 | 本方案对应 |
|---|---|---|
| 稳定前缀：后一次请求以前一次为完整前缀，易变内容放最后 | Codex 智能体循环 | 第 1 层字节稳定，时间等放第 4 层 |
| 常驻说明短小、技能只放名称与描述，正文按需加载 | Claude Code 的 CLAUDE.md 与 Skills，Codex 的 AGENTS.md | 第 1 层只放规则与表目录 |
| 不预载，用工具即时读取 | Claude Code 按需读文件 | `open_table` 读表卡片 |
| 工具少而清楚、返回精简、报错可操作 | Anthropic《Writing effective tools for agents》 | 工具集收敛为 4 个，错误直接给正确写法 |
| 上下文有限，信息越多回忆越差 | Anthropic《Effective context engineering》 | 每层设字数预算，用测试守住 |
| 旧工具结果清理、长会话压缩 | Claude Code、harness | 复用 harness 的 ToolResultEviction 与 Compaction |
| 高基数取值用检索，不全量罗列 | Snowflake Cortex Search、Databricks entity matching | `find_names` |
| 用固定题集度量 | Genie benchmarks、Anthropic 工具评测 | 问数回归集 |

## 方案概述

只作用于建库时选定的**口径问数知识库**；普通知识库沿用现有上下文（ADR0069 官方流程），不在本 spec 内。

### 1. 四层上下文

| 层 | 内容 | 何时变化 | 预算 |
|---|---|---|---|
| 1 稳定前缀（系统提示，`CaliberContext#catalog`） | 角色与回答写法；**口径问数规则包**（取代通用的“问数执行边界”“时间条件写法”“官方问数流程”、Wren usage 技能目录）；**表目录**：每张表一行（业务 × 统计对象 × 粒度 × 查法 × 指标名与说法 × 口径名 × 不适用）、问题路由；人写的 `knowledge/rules/` 软规则原文 | 知识库发布新版本时 | 13 张表 ≤ 2 万字 |
| 2 表卡片（`open_table` 按需） | 该表指标及说法、默认指标；口径名称、也叫、条件摘要；范围维度（列、汇总值、默认值、层级）；**低基数维度**全部取值，**高基数维度**只给取值个数与少量代表值；时间写法与默认期；`query_cube` 或对象统计表 `run_sql` 的写法和示例；考核表附考核结果说明 | 同上 | 单表 ≤ 4 千字 |
| 3 按词检索（`find_names` 按需） | 在该表名称目录里查词：字面、包含、别名、编辑距离，返回候选名称、所在维度与层级路径；只给候选，不替模型决定 | 每次调用 | 每次 ≤ 30 个候选 |
| 4 易变尾部（每次模型调用的最后一条系统消息） | 当前日期（精确到日）、所选知识库与版本、受限表、联网是否开启、语言提醒；轮次开始时平台召回的**已确认问答**（命中才放） | 每轮 | ≤ 2 千字 |

- 只对问数助手开启（看板助手共用中间件但不开启），配置项 `dataagent.query.layered-context`（默认 true）关闭即回到原上下文，用于新旧对比与回退。
- 不再注入 `wren://mdl` 原文，也不再要求先调 `get_instructions`。表目录由口径清单生成，与现在的 `calibers.md` 是同一份数据源，只生成一种格式。
- 表卡片由 `CaliberContext#table` 从已发布快照（口径清单、取值字典、名称目录、生成的 Cube）确定地生成，同一版本内容不变；已上线的知识库不用重新发布即可使用。同一会话中读过的表卡片仍在历史里，不重复读取（与 Claude Code 读文件相同）。
- 高、低基数的阈值是代码常量，不写进文档。名称目录过滤纯数字编码和重复项；“也叫”过滤与名称相同的别名。

### 2. 工具集（口径问数知识库）

| 工具 | 作用 | 变化 |
|---|---|---|
| `open_table(table)` | 读表卡片 | 新增，平台工具，只读已发布快照，按本轮范围与 QUERY 权限校验 |
| `find_names(table, words)` | 查名称候选 | 新增，读名称目录；只对打开按原词取数的表和高基数维度有意义 |
| `query_cube` | 取数 | 不变（RowQuery、CaliberQueryGate 等门禁不变）。查询回执仍随结果返回：点赞写入问答、前端解析都依赖它，精简留待前端改为读事件后再做 |
| `run_sql` | 只查对象统计表的查询入口 | 不变 |
| `run_python`、`render_chart` | 计算与出图 | 不变 |

`get_instructions`、`recall_queries`、`describe_cube`、`describe_model` 等官方工具在口径问数知识库中不再暴露给模型（召回由平台在轮次开始时执行）。官方 MCP 仍是唯一执行通道，查询边界不变。

### 3. 典型时序

“12月5日足球会员有多少”：模型看目录选会员表 → `open_table` → `query_cube`（`term:eq:足球会员`）→ 回答，共 3 次模型调用，与现在相同；第二次问同一张表时省去 `open_table`，只要 2 次。

### 4. 规则卫生

- 每条事实只有一个来源：选表看目录，表内写法看卡片，硬约束由门禁执行。门禁已能拦截的（不相加、默认期、一行一值），提示里只保留一句，详细说明放在门禁的报错中，报错直接给正确写法。
- 新增 `QueryContextBudgetTest`：生成口径问数知识库的四层内容，断言各层字数预算；断言第 1 层不含 `run_sql` 原表写法、`dry_run`、`describe_model`、`check_query_dimension` 等口径库禁用的用法；断言同一知识库版本两次生成的第 1 层逐字节相同。
- 复用 harness 的 `ToolResultEvictionMiddleware` 与 `ConversationCompactor` 处理旧轮的大结果，不自写清理逻辑。

### 5. 问数回归集

`scripts/qa/build_caliber_set.py` 从已发布知识库和 MySQL 源表生成题集（每个口径的期望值按口径条件和统计范围默认值直接查源表，不经过被测平台），另加人工核对过的按原词取数、无此取值、需先问、考核、对象统计表与多对象题；本地题集为 `docs/fixtures/caliber-qa-regression-zbjy.json`。`scripts/qa/run_caliber_set.py` 经问数接口跑真实模型并按字面打分，输出准确率、每题工具调用数和耗时，失败题保留完整回答与调用供人复核。本 spec 的验收和以后的提示词改动都用它。

## 影响面

- 后端：`WrenQueryContextMiddleware`（按知识库类型分支装配四层）；`DataAgentConfig#QUERY_EFFICIENCY_RULES` 拆成通用部分与口径问数规则包；`CaliberCompiler`（生成表目录与表卡片，`calibers.md` 改由同一数据生成）；`CaliberRows#choices` 并入表卡片；新增 `tools/data` 下的 `open_table`、`find_names`；`WrenScopedToolkitMiddleware`（口径库的工具集、联网提示只发一次）；`WrenScopedMcpClient`（给模型的结果精简）。
- 前端：无（查询回执事件不变）。
- 数据：发布快照新增表卡片文件；不改数据库表结构。
- 文档：ARCHITECTURE_zh.md 第 14 章问数上下文与工具链；ADR 索引；AGENTS.md 第 1 节问数工具描述。

## 验收标准

1. Given 本机测试库（13 张表），When 问一道会员问题，Then 第 1 层 ≤ 2 万字，单次模型调用输入比现在降 70% 以上，日志中没有 `wren://mdl` 原文和 `get_instructions` 调用。
2. Given 同一知识库版本连续两轮提问，When 比较两轮第 1 层，Then 逐字节相同；当前时间只出现在第 4 层。
3. Given 回归集（不少于 60 题，覆盖 13 张表、考核、对象统计表、无此取值、需先问、多表并列），When 新旧上下文各跑一遍真实模型，Then 新方案准确率不低于旧方案，且平均模型调用次数不增加。
4. Given 用户问高基数维度中不在表卡片里的取值（如“意大利甲级联赛”），When 模型调用 `find_names` 或直接 `query_cube`，Then 能按意甲取数并写明对应；问“台球会员”时如实回答没有。
5. Given 用户无该知识库 QUERY 权限或本轮未选该库，When 调用 `open_table` 或 `find_names`，Then 拒绝且不泄露表名以外的任何内容；排队后撤权同样拒绝。
6. Given 普通（非口径问数）知识库，When 问数，Then 上下文与工具集与现在一致。

## 不做的事

- 不改普通知识库的问数上下文，不改建模助手的上下文。
- 不改门禁、取数逻辑和查询边界；不新增物理 SQL 通道。
- 不做向量检索；`find_names` 只用字面、包含、别名、编辑距离，后续视回归结果再议。
- 不改官方 Wren 技能文件。

## 测试要求

- `QueryContextBudgetTest`（预算、禁用用法、字节稳定）。
- `open_table`、`find_names` 的越权用例：看不到别人的知识库；null scope 不扩权；排队后撤权拒绝。
- 表卡片生成：低、高基数维度的取值展示；别名去重；数字编码过滤。
- 回归集脚本跑真实模型，报告写入 `docs/test-reports/`。

## 实施顺序

1. 表目录、表卡片生成与预算测试（不改运行时，可比对内容）。
2. `open_table`、`find_names` 与权限测试。
3. 中间件切换口径问数知识库的四层装配与工具集，结果精简。
4. 回归集新旧对比，通过后更新 ARCHITECTURE 与 AGENTS，spec 移入 `done/`。

## 关联

- ADR：[0171](../adr/0171-layered-query-context-for-caliber-kb.md)；落实 ADR0158 决策 4 中“整份注入 `wren://mdl` 只在表少时保留，阈值与实现由后续 spec 决定”。
- spec166 “全部表的资料进提示词”调整为全部表的**目录**进提示词，细节按需读取，选表仍由模型完成。
- 参考：[Effective context engineering for AI agents](https://www.anthropic.com/engineering/effective-context-engineering-for-ai-agents)、[Writing effective tools for agents](https://www.anthropic.com/engineering/writing-tools-for-agents)、[Unrolling the Codex agent loop](https://openai.com/index/unrolling-the-codex-agent-loop)、[Cortex Analyst 与 Cortex Search](https://docs.snowflake.com/en/user-guide/snowflake-cortex/cortex-analyst/cortex-analyst-search-integration)、[Genie knowledge store](https://docs.databricks.com/en/genie/knowledge-store)。
