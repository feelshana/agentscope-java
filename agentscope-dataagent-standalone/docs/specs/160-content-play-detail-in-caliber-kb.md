# spec 160: 口径知识库支持明细表（活跃下钻内容播放）

> 状态：已确认，P1–P3 本地实现完成，P4 的选表规则衔接已实现；P0（Doris 环境验证）与 P4 真实问答验收未做（2026-12-08）。对应 [ADR0161](../adr/0161-caliber-kb-detail-tables-and-single-federated-source.md)（已接受）。实现与本文设计的差异见第 15 节。

## 1. 背景与目标

业务要在一个分析主题里完成“看活跃 → 发现下降 → 找是哪些内容播放降了”，也要能直接问“××剧集前天的播放用户数”。

- 活跃、会员、考核是统计结果表，在平台 MySQL（`data_agent`，由表同步写入），已按口径问数知识库建好并验收。
- 内容播放明细 `mg_rpt.rpt_video_sence_program_play_group_2022_d` 在 Doris，每天约 77 万行。业务只用固定的 9 个汇总条件读它，剩下的“日期 × 场景 × 剧集壳”是明细。
- 不需要两类表之间的关联查询。

现在有三道限制：

1. 一个知识库只能绑一个连接（`MdlPublishService#selectWrenSource`），Wren 一个工程也只认一个连接。
2. 口径知识库整库禁用 `run_sql`，并要求每张表都有口径清单（ADR0156）。
3. 口径清单为“汇总行 + 互相包含的口径”设计，表达不了剧集这类成千上万、没有汇总行的维度。

目标：活跃（口径）和播放（明细）放在同一个分析主题里问答，口径表的严格程度不降低，播放表能用 SQL 灵活探查。

## 2. 方案总览

| 问题 | 决定 |
|---|---|
| 两个库 | 在 Doris 侧用 JDBC Catalog 挂载平台 MySQL，在 Doris 内部库建同名视图；知识库只连 Doris 一个连接（数据库联邦，平台不做多连接） |
| 一个主题两类表 | 口径知识库按表区分**口径表**和**明细表**；至少要有一张口径表 |
| 表类型谁定 | 由人声明：文档开头写“表类型：明细表”，或在页面上切换；AI 只给建议，不自动判定 |
| 明细表的硬约束 | 写在**明细声明** `details/<表>.yml`：固定条件、默认范围、粒度、不可相加指标、时间。AI 照抄文档起草，人核查 |
| 明细表的查询入口 | 平台按声明**生成** ref_sql 模型（如 `play_detail`），把固定条件写死；模型对它写 `run_sql`，原表不能直接查 |
| 软知识 | 说法、回答要求写 `knowledge/rules/`，与 ADR0158 一致；取数条件不写进规则 |
| 口径表 | 完全不变：只能用 `query_cube`，清单、视图、Cube、考核结果、门禁都照旧 |

## 3. 数据接入：Doris 挂载 MySQL

**Doris 侧（Doris 管理员执行一次）**

1. 建 JDBC Catalog，例如 `mysql_da`，用 MySQL 只读账号挂载 `data_agent`。
2. 建内部库 `dataagent_bi`。对口径知识库用到的每张 MySQL 表，建同名普通视图，列名逐一写出，不用 `SELECT *`。普通视图不存数据，每次查询都实时读 MySQL；不要建成物化视图。
3. 播放原表按原样使用；如果平台不支持跨库选表，就在 `dataagent_bi` 再建一个同名视图（P0 核实）。
4. 平台使用的 Doris 账号只授予 `dataagent_bi`、`mg_rpt` 的 SELECT 权限。

**平台侧**

- `DataSourceIntrospector#listTables` 和表注释读取改为同时列出 `TABLE` 和 `VIEW`（现在只列 `TABLE`）。
- 表同步不受影响，仍写 MySQL；写入后 Doris 立即可见。表结构变更后，要执行 `REFRESH CATALOG` 并重建视图（写进运维指引）。
- 活跃、会员、考核表由“平台数据集库的表”变为“外部数据源的表”，适用外部事实表的时间门禁。迁移时，按原有账期列登记时间窗口；不受限的表不登记。

## 4. 表类型与明细声明

### 4.1 两类表

| | 口径表 | 明细表 |
|---|---|---|
| 适用 | 统计结果表：汇总行和明细行并存，口径之间互相包含 | 在固定条件下，可以按 SQL 自由组合的表 |
| 硬约束 | 口径清单 `calibers/<表>.yml` | 明细声明 `details/<表>.yml` |
| 生成物 | 口径视图、Cube、考核结果视图 | ref_sql 查询入口模型 |
| 问数工具 | 只用 `query_cube` | 只对查询入口用 `run_sql` |
| 关系 | 不写 | 不写；不与口径表关联 |

表类型存放在明细声明是否存在：有 `details/<表>.yml` 的表是明细表，其余是口径表。表类型随草稿发布，有版本，可以回退。

### 4.2 声明方式

- **文档声明**：业务文档开头在“适用模型”之后写一行“表类型：明细表”；一份文档写多张表时写“明细表：`表名`”，没列出的表按口径表处理。上传时，平台解析这一行（同“适用模型”），生成“该表为明细表”的草稿项，由人在草稿栏确认。
- **页面切换**：口径页的表列表显示类型，可以切换。切换后，原有清单或声明转为待处理状态，重新核查后才能发布。
- **AI 只给建议**：文档有“适用模型”但没有口径条件时，起草轮提示“这张表没有口径条件，是否按明细表处理”，不自动改类型。
- **没有口径条件 ≠ 明细表**：只有人能判断这张表能否自由组合。播放表本身也带“整体”汇总行，是固定条件让它变成了明细。

### 4.3 明细声明格式（示例）

```yaml
model: rpt_video_sence_program_play_group_2022_d
entry: play_detail                 # 查询入口模型名
subject: 内容播放
description: 按日、按场景统计每个剧集壳的播放次数、播放用户数和播放时长
fixed:                             # 平台写进入口模型；查询绕不过
  province_name: 全国
  city_name: 全省
  sport_con_class_1_name: 整体
  play_type: 整体
  video_length_duration_type: 整体
  content_id: 整体
  content_name: 整体
  program_id: 整体
  program_name: 整体
columns: [dayid, scene_type_five, pid, pname, vv, vvuv, duration, over_vvuv, avg_duration]
time: {column: dayid, format: date, latest_lag_days: 2}   # 最新取前天
grain: [dayid, scene_type_five, pid]                      # 一行的唯一粒度
scope:
  - {column: scene_type_five, default: 咪咕视频APP}       # 必须筛选或分组
non_additive: [vvuv, over_vvuv, avg_duration]
routes:
  - ask: [剧集播放, 播放用户数, 播放量排名, 哪些内容播放降了, 活跃下降原因]
    note: 活跃“咪咕视频APP”对应 scene_type_five='咪咕视频APP'
```

- **起草**：文档轮（或页面发起的“起草明细声明”）由 AI 照抄文档。固定条件、默认值、不可相加指标都按文档原文填写，不凭采样改写。
- **校验**：列都存在；固定条件取值由平台对源表统计后给出提示，与口径清单的取值检查一致，只提示不拦截；`grain` 和 `non_additive` 必须是 `columns` 的子集。
- **生成入口**：平台按声明生成入口模型 `models/<entry>/metadata.yml` 和 `ref_sql.sql`，内容是 `SELECT <columns> FROM <库.表> WHERE <fixed>`。生成的入口模型不能直接修改，只能改声明。这和口径视图由清单生成是同一个思路（ADR0159）。
- **核查与验证**：在口径页的“明细表”页签逐项核查声明，再用问题验证：平台对入口模型执行 dry-plan，并在 Doris 上 EXPLAIN，不读取数据。核查和验证结论只能由人写入。

### 4.4 规则

- 明细表的硬约束（固定条件、默认范围、不可相加、最新日期）只写声明，由平台编译进选表规则 `knowledge/rules/calibers.md` 并由门禁执行。
- 说法、回答要求、示例 SQL 写 `knowledge/rules/` 或 `glossary/`，规则条件检查（`CaliberCompiler#conditionLines`）范围加上声明里的固定条件列和范围列。
- 选表规则的“问题路由”和“总表”同时列出口径表和明细表。明细表一行写明：入口模型名、只能用 `run_sql`、默认范围、不可相加指标、最新日期。

## 5. 建模流程

| 阶段 | 口径表 | 明细表 |
|---|---|---|
| 选表 | 从 Doris 连接选表或视图 | 同左 |
| 上传文档 | 文档写“适用模型” | 文档另写“表类型：明细表” |
| 初始化建模 | 只补列描述（不变） | 只补列描述 |
| 起草 | 口径轮起草清单（不变） | 文档轮起草声明，平台生成入口模型 |
| 确认框 | 只来自口径轮，按清单去重（不变） | 只来自明细声明的起草，按声明去重；同一张表不会同时出现两类提问 |
| 对话轮、答复轮 | 只修改已有清单；软知识写规则 | 只修改已有声明；软知识写规则 |
| 核查与验证 | 口径页逐行核查，问题验证 | 口径页“明细表”页签核查，问题验证（dry-plan + EXPLAIN） |
| 发布检查 | 口径表都有核查验证通过的清单 | 明细表都有核查验证通过的声明；知识库至少一张口径表；声明为口径表却没有清单时阻断，并提示“补口径或改为明细表”；声明为明细表、文档却写了口径条件时警告 |

`ModelingTurnPurpose` 不新增；资产轮、问数优化在口径知识库的行为不变。

## 6. 问数流程

1. **选表**：模型读 `get_instructions`（选表规则加软规则），按问题路由选口径表或明细表。
2. **口径表**：只用 `query_cube`，门禁不变。
3. **明细表**：只对入口模型用 `run_sql`。`WrenScopedMcpClient` 的检查按表进行，替代原来的整库拒绝：
   - 引用口径表、口径视图、口径 Cube 时拒绝（沿用 `CaliberQueryGate#checkSql`）；
   - 引用明细表的原表模型时拒绝，提示改查入口模型；
   - 对入口模型：
     - 范围列必须出现在 WHERE 中或在分组里，否则拒绝，并给出默认值写法；
     - 不可相加的列被聚合，且 GROUP BY 没覆盖 `grain` 时，拒绝；
     - 必须带时间条件，沿用现有时间门禁；“最新”按 `latest_lag_days` 计算；
     - 只读、官方 LIMIT、超时，都和现有 `run_sql` 一致。
   
   SQL 解析用已有的 JSqlParser；解析不了的语句一律拒绝，不放行。
4. **结果**：数据文件、图表、数字溯源、点赞沉淀问答，都按现有 `run_sql` 流程处理；归因、异常分析技能可以用在入口模型上（口径表仍然不支持）。
5. **活跃到播放的衔接**：
   - 活跃趋势出现明显下降时，回答末尾提示可以继续问“这天哪些内容播放下降”；
   - 场景对照写在声明的 `routes.note`；
   - 播放下降的对比 SQL（同场景、两天、按 `vv` 差值排序、新上线和下线的内容单独列出）作为示例写入软规则，点赞后进入召回。

## 7. 迁移与兼容

- 普通知识库：不变。
- 已有口径知识库：没有明细声明，所有表都是口径表，行为不变。
- 活跃知识库迁到 Doris：
  1. 新建口径知识库，连 Doris 的 `dataagent_bi`；
  2. 视图名与原表名相同，原口径清单、规则直接复用；
  3. 上传播放文档，起草明细声明；
  4. 用 spec159 验收过的会员、活跃、考核问题逐题回归，数值一致后替换旧知识库。旧知识库保留到回归通过为止。

## 8. 分期

| 期 | 内容 |
|---|---|
| P0 环境验证（先做，不改主流程） | 建 Doris Catalog 和视图；验证内容：<br>- 连通性、性能、数据实时性；<br>- 平台列出视图（只改 `listTables`）；<br>- 同一连接跨库选表；<br>- Wren 0.18 在 Doris 上编译口径视图、考核视图并返回正确结果；<br>- Doris 的 EXPLAIN 用于问题验证。<br>有一项不通过就停下，重新评估 |
| P1 表类型与声明 | `DetailDeclaration` 解析与校验、文档“表类型”解析、口径页类型切换、发布检查 |
| P2 编译与门禁 | 生成入口模型、选表规则加入明细表、`run_sql` 按表检查（范围、不可相加、原表拒绝） |
| P3 建模轮次 | 文档轮起草声明、确认框按表去重、对话轮修改声明、规则条件检查范围扩展 |
| P4 衔接与验收 | 活跃到播放的提示与示例、真实问答验收、ARCHITECTURE 第 14 章、AGENTS.md 规则更新 |

## 9. 影响面

- 后端：`DataSourceIntrospector`；新增 `DetailDeclaration`、`DetailCompiler`（或并入 `CaliberCompiler`）；`CaliberReviews#coverage`、`MdlPublishService` 发布检查；`CaliberQueryGate`、`WrenScopedMcpClient`（取消整库拒绝，改为按表检查）；`WrenProjectAccess`（`details/` 写入权限、生成的入口模型只读）；`ModelingTurnRules`、`BusinessDocumentService`（文档“表类型”解析）。
- 前端：口径页“明细表”页签与类型切换；草稿栏显示声明项。
- 数据：无 JPA 变更；表类型和声明都存工程文件。
- 文档：新增 ADR0161；ARCHITECTURE 第 14 章；AGENTS.md 第 5、6 节“口径问数知识库整库不得 run_sql”改为按表；Doris Catalog 运维指引写入 `docs/guides/`。

## 10. 验收标准

1. Given 已挂载的 Doris 视图，When 在 MySQL 补写一天活跃数据，Then Doris 视图立即查得到。
2. Given 迁移后的知识库，When 回归 spec159 验收问题，Then 会员、活跃、考核数值与 MySQL 版一致。
3. Given 播放表声明为明细表并发布，When 问“咪咕视频APP 12/1–12/7 活跃趋势”，Then 只用 `query_cube` 回答。
4. When 接着问“12/5 哪些内容播放降了”，Then 对 `play_detail` 用 `run_sql` 取同场景 12/5 与 12/4，按播放次数差值取下降最多的 20 个，新上线和下线的内容单独列出。
5. When 问“《××》前天的播放用户数”，Then 按名称匹配；命中多个 pid 时列出让用户选，不相加；没说日期时取前天。
6. When `run_sql` 直接查原表、查口径表、SQL 不带场景条件也不按场景分组、跨天对 `vvuv` 求和，Then 分别被拒绝，并给出正确写法。
7. When 口径知识库只有明细表、或明细表的声明未核查，Then 不能发布。
8. 没有 QUERY 权限的用户查不到该知识库的明细表；排队期间权限被撤销时，查询被拒绝。

## 11. 不做的事

- 不做一个知识库多连接、多 Wren 工程，也不做跨库联邦查询引擎（Trino）。
- 不做口径表与明细表的关联查询，不建关系。
- 明细表不做 View、Cube、计算字段，不接入问数优化的提议。
- 不根据文档内容自动判定表类型。
- 普通知识库不引入明细声明。

## 12. 测试要求

- `DetailDeclarationTest`：解析、校验（子集、取值提示）、生成的 ref_sql。
- `CaliberQueryGateTest` / `WrenScopedMcpClientTest`：
  - 按表拒绝 `run_sql`（口径表、口径视图、原表）；
  - 入口模型的范围检查、不可相加检查、无法解析时拒绝；
  - 多租户：看不到别人的知识库，排队后撤权。
- `CaliberReviewsTest`：至少一张口径表、声明未核查时阻断、类型与文档冲突时警告。
- `DataSourceIntrospectorTest`：列出视图。
- `BusinessDocumentServiceTest`：解析“表类型”。
- 真实验收：Doris 环境下按第 10 节逐条问答，记入 `docs/test-reports/`；需要 Doris 的测试按环境条件跳过，并注明。

## 13. 开工前待核实

- 9 个固定条件下，每天的行数及查询耗时（Doris 原生，预计没有压力）。
- Doris 版本；JDBC Catalog 的谓词下推与元数据缓存设置。
- 同一连接下，能否跨库（`dataagent_bi`、`mg_rpt`）选表。

## 14. 关联

- ADR：0128（ref_sql 资产核查）、0155、0156（被 0161 部分取代）、0158、0159、0161。
- spec：148（表同步）、149（口径资产）、153（口径页）、156（问题路由）、159（考核视图、Doris 待验证）。
- 社区参考：Wren 一个工程一个连接，多源推荐联邦引擎；Cube.dev 按 cube 声明数据源、单次查询只打一个源。调研见本 spec 讨论记录。

## 15. 实现说明（2026-12-08）

与上文设计相比，实现时做了以下调整，以本节为准：

- **查询入口是生成视图，不是 ref_sql 模型**：`CaliberCompiler#sync` 按声明生成 `views/<入口>/metadata.yml`（带 `generated_by: details/<名称>.yml`），语句为 `DetailDeclaration#statement`。这样复用口径视图已有的生成标记、不能手改、暂扣、免资产核查和时间窗口继承，不另开 ref_sql 生成链路。
- **起草放在口径轮**：口径页对文档声明为明细表的表发起“起草明细声明”，走口径轮（`ModelingTurnRules#DETAIL`）；文档轮不写 `details/`。对话与确认答复轮只改已有声明。
- **不做页面类型切换**：表类型只认文档开头的人工声明（`BusinessDocumentService#declaredDetails`）；改类型就改文档。AI 认为某表像明细表时只在回复里建议。
- **核查与验证**：一份声明在口径页是一项（`DetailDeclaration#ITEM`），状态按声明原文哈希存于 `CaliberReviews`；验证对入口生成一条示例 SQL，在草稿上 dry-plan 加 EXPLAIN，不读数据。
- **暂不做**：明细表没有“文档改了待更新”检测和取值提示。
- **测试**：`DetailDeclarationTest`、`DetailQueryGateTest`、`BusinessDocumentDeclarationTest#detailTablesAreDeclaredByThePersonInTheOpeningLines`、`WrenScopedMcpClientTest#caliberKnowledgeBasesRunSqlOnlyOnDetailEntries`。

## 16. P0 本地验收（2026-12-08）

在本机 WSL 单节点 Doris 2.1.11 上跑通，详见 [验收报告](../test-reports/20261208-spec160-doris-p0.md)。与第 3、7 节设计相比的结论：

- **挂载方式**：MySQL 表经 JDBC Catalog 挂载，再在 `dataagent_bi` 中建同名视图；播放明细为 Doris 原生表，固定条件写在 Doris 视图里。平台只连 `dataagent_bi` 一个库，只读账号只授权该库，原表访问被拒绝。
- **列注释**：Catalog 表保留列注释但没有表注释，所以建视图时在 `CREATE VIEW` 中逐列写 `COMMENT` 并写视图注释（从 MySQL 元数据生成）；平台关联时按注释加采样生成字段说明，与 MySQL 表一致。
- **方言**：Wren 0.18 以 MySQL 方言生成 SQL，不给标识符加引号，并把 `CAST(... AS BIGINT)` 转成 Doris 不支持的 `CAST(... AS SIGNED)`。已改生成 SQL：考核视图的 `role` 列（Doris 保留字）改名 `item_role`，线下考核行的整数常量不再加 CAST。其余口径视图、明细入口视图在 Doris 上 EXPLAIN 均通过。
- **问数**：活跃、会员、考核走 `query_cube`，明细归因走 `run_sql` 查 `play_detail`，口径表 `run_sql` 被门禁拒绝，结果均来自 Doris。

## 17. 补充：表类型提示、默认时间、分类播放表与归因（2026-12-08，用户确认实现）

用户在 P0 验收后提出四点，确认后实现：

1. **表类型提示**：表类型仍只认文档开头的人工声明，没声明的都是口径表。口径页概览新增“表类型”小结（前端 `tableTypeSummary`）：口径表几张、每张几个口径及示例，只能问清单里的口径指标；明细表几张及查询入口；未起草的表。口径起草轮的最终回复最后一行也提示表类型。
2. **没说时间时的默认范围**：口径表的问题没带时间时不追问、不按今天推算。日表取最近一个月（截至表中最新有数据的日期共 30 天，逐日列出），月表取最新有数据的一个月；“最新”“最近一天”只取最新一期。实现上，`query_cube` 不写 period 时，`CaliberQueryGate#defaultPeriod` 拒绝并给出具体的 period 条件，最新账期由 `CaliberLatestPeriods` 经 `DatasetService#latestValue` 读取（按用户 QUERY 权限，缓存 10 分钟）；读不到时只说明规则，不编日期。`calibers.md` 通用规则增加同样的说明。有口径清单或明细声明的表不再进入“缺日期先问”的受限事实表列表。明细表仍按声明取最新日期（如前天）。
3. **分类播放表**：场景播放日表/月表的五级场景有多级固化问题，建成口径表；场景口径按数据整理为 27 个（只有一个下级的层级与下级数据相同，合并为一个口径），日表与月表共用一张口径表。高质量播放表只有一个场景口径，同样建成口径表，便于与场景播放表走同一查询入口。内容分类用 `values` 只列有名称的取值，数字编码不作为分类。rpt 内容播放表仍是明细表。
4. **归因路径**：文档“选表”写明两步：先查场景播放日表同场景两天按内容分类的变化，再查明细表同场景的内容变化。rpt 没有内容分类，第二步只能看整个场景的内容。
5. **考核计数**：考核结果返回后平台附上按 state 统计的项数（`CaliberQueryGate#stateCounts`），结论直接引用，避免模型数错。

6. **多级口径起草**：第二轮验证中，场景播放表首次起草把五级场景写成了范围维度、只起草出 1 个口径，高质量播放表的口径也漏了 `scene_type` 条件。修正两处：文档在表说明中写明“口径：见第 N 节”，并在口径章节标题和首句点名适用的表；起草规则（`ModelingTurnRules`）新增一条：文档口径表里出现的列是口径条件，每行一个口径写进 where，不写进 scope/fixed_scope，N 行就写 N 个口径。重起草后两张场景表各 27 个口径、两张高质量表的条件为 `scene_type=咪咕视频APP`。

不改的：表类型不由 AI 判断；不做“从数据自动生成层级口径”（与“只照抄文档、建模不读数据”冲突），场景口径由人维护在文档里。
