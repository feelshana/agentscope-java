# 关键链路导读：建模、口径、维度组合表与问数八步

> 2026-12-21 盘点，面向换账号或新加入的协作者。本文只做导读：用白话串起四条主线，指出权威文档与入口类。
> 细节以 [ARCHITECTURE_zh.md](../../ARCHITECTURE_zh.md) 与各 ADR 为准；两者不一致时以代码和 ARCHITECTURE 为准，并修正本文。

## 0. 阅读顺序

1. [AGENTS.md](../../AGENTS.md)：硬性规则与当前边界（第 5、6 节）。
2. [docs/ai/PROJECT_CONTEXT.md](../ai/PROJECT_CONTEXT.md)、[CURRENT_TASK.md](../ai/CURRENT_TASK.md)：长期背景与正在做的事。
3. 本文，再按主题读下表的权威文档。
4. [ADR 索引](../adr/README.md)的“当前有效主线”，了解每个边界为什么这样定。

先分清两类知识库（`DatasetGroupEntity#getKnowledgeMode`，建库时选定、不可改，ADR0156）：
- 普通知识库（NORMAL）：官方 Wren 建模与问数，模型自己写 SQL。
- 口径问数知识库（CALIBER）：表是预先算好的统计结果，靠口径清单取数，平台核对事实、补全条件。下面第 2～4 节都只针对这一类。

## 1. 建模过程

| 环节 | 白话 | 权威文档 | 入口 |
|---|---|---|---|
| 接入数据 | 上传 Excel/CSV 落数据集库 `ds_` 表，或关联外部数据源 | ARCHITECTURE 5.2、5.3 | `DatasetService` |
| 采样与字段整理 | 采样字段说明、表角色；每张新表先整理字段；外部事实表确认时间窗口 | ARCHITECTURE 14.1“字段整理”、14.3；spec093 | `FieldScreeningService` |
| 自动基础建模 | 官方技能 Auto-pilot 补模型、关系、列描述，不提问、不查数据 | ARCHITECTURE 3.2、14.1；ADR0135 | `ModelingToolkitRegistrar`、`WrenProjectAccess` |
| 文档与对话 | 用户上传业务文档、在对话里补规则与术语；会改变统计结果的歧义才提问 | ARCHITECTURE 14.1“业务文档”“需要你确定的部分” | `BusinessDocumentService` |
| 草稿与发布 | 所有修改进草稿，每轮看“AI 建模结果”，统一发布；官方 strict validate/build | ARCHITECTURE 3.3；spec092、ADR0111 | `MdlPublishService#publish` |
| 轮次分工 | 页面声明用途（自动、文档、问题、确认、资产、口径），不同轮次能写的目录不同 | ARCHITECTURE 14.1“轮次用途”、14.7 | `ModelingTurnPurpose`、`ModelingTurnRules` |

## 2. 口径处理（口径问数知识库）

一句话：业务文档给出表说明与指标，人定口径，平台编译成视图和 Cube，问数时只按清单取数。

- 谁写什么（ADR0165）：
  - 口径轮的助手照业务文档起草表说明与指标，新清单是整表清单；
  - 口径（名称、条件、说法）、统计范围、维度设置只由人在“口径与维度”页配置，助手不能写；
  - 硬约束（条件、范围、账期、默认指标）只写清单，软知识（路由、回答要求、说法）写 `knowledge/rules/`（ADR0158）。
- 三类表：汇总指标表（有口径清单）、对象统计表（文档声明，入口受 `DetailQueryGate` 约束，ADR0161）、考核结果（`where_by_period` 等，ADR0159）。
- 发布前：每行核查、验证通过（`CaliberReviews`）；每张表都要有清单或声明；发布时生成名称目录。
- 编译：`CaliberCompiler` 生成视图、Cube 与平台独占的 `knowledge/rules/calibers.md`；度量“恰好一行才返回值”。
- 权威文档：ARCHITECTURE 14.7；spec149、153、159、160、163；ADR0155、0156、0158、0161、0165、0168。
- 入口：`CaliberList`（清单解析）、`CaliberService`（页面接口、核查验证）、`CaliberCompiler`、`CaliberRows`。

## 3. 维度组合表（稀疏组合表）

数据形状：每行是一个维度组合的预算结果，汇总行（取值“全部”等）与明细行混在一张表，组合稀疏，人数是去重数，不能相加。

- 名称目录：发布时只读一期（日表前天、月表上月），记录每列取值与存在的组合；省份这类近乎全交叉的列单独存储（`RowCatalogs#write`、`NameCatalog`）。
- 定位一行：含用户全部条件、其他条件最少的现有组合；没提到的维度取汇总值或默认值；“按××”分组时排除汇总值并另给总数；组合不存在就拒绝并说明可查什么（`RowQuery#prepare`、`NameCatalog#locate`）。
- 层级：维度页逐列单日采样，保存层级组合表；上级取具体值、本级按问题、下级取汇总（spec164、ADR0167，`DimensionDictionary`、`DimensionProbe`）。
- 与 OLAP 的对照（All 成员、默认成员、不可加度量）：[本体设计 §4.1](ontology-architecture-design.md)。
- 规模实测（4,420 与 141,440 组合）：[八步链路评审 §第 5 步规模实测](caliber-query-pipeline-review.md)。

## 4. 问数八步（口径表一次 `query_cube`）

八步的拆分和业界对照见 [caliber-query-pipeline-review.md](caliber-query-pipeline-review.md)。那份是 2026-12-18 按 spec170 定的结论，第 2 步后来被 spec171（ADR0176）改掉了。当前状态如下：

| 步 | 当前做法 | 入口 |
|---|---|---|
| 1 选表 | 模型自己选表，平台不再判定选错表；值不在本表而在别表时指出在哪张表哪一列 | `RowQuery#elsewhere` |
| 2 漏写检查 | spec171 删除：平台不扫描原话判断漏词，只核对 mention 出自原话、日期合法 | `RowChoices#resolve` |
| 3 核对条件 | 条件值必须是本表精确维度值或业务叫法；不对时附最近的真实名称 | `RowChoices#resolve` |
| 4 再读一遍 | 已删除 | — |
| 5 定位一行 | 见第 3 节；分组名与取值同名时仍按取值筛选（14df6395） | `RowQuery#prepare`、`RowQuery#own` |
| 6 拼查询 | `scope`/`groupBy` 结构化参数；没说时间时取前日或上月（`DefaultPeriods`），没有数据再逐期往前点查 | `CaliberQueryGate`、`WrenScopedMcpClient#latest` |
| 7 执行与回执 | 回执带 `Grounding`（每个条件的原词、列、原值与来源类型），答案数字带角标、可点开看来源 | `WrenScopedMcpClient`、`Grounding`（spec170、ADR0173） |
| 8 沉淀与召回 | 未做：点赞存结构化参数、召回 | — |

查完之后：
- `compute`：在内嵌 DuckDB 上对本轮结果表写一条 SELECT（`ComputeTool`、`ComputeEngine`）。
- 分析思路：用户配置的 `knowledge/rules/playbooks.md`，问数时 `open_playbook` 逐步执行（`Playbooks`、`PlaybookRun`）。
- 权威文档：ARCHITECTURE 14.7“原话核对”“结构化查询参数”“答案溯源”；spec169、170、171；ADR0172、0173、0176。

## 5. 怎么验证

- 单元测试：`RowQueryTest`、`RowQueryGroupTest`、`NameCatalogTest`、`CaliberQueryGateTest`、`CaliberCompilerTest` 等，按第 8 节命令运行（见 AGENTS.md）。
- 真实模型回归：`scripts/qa/eval.py`（run/score/compare），题集在 `docs/fixtures/caliber-qa-*-zbjy.json`，结果与复盘写在 `docs/test-reports/`。
- 排查：`logs/LLM.log`（问数转录）、`logs/LLM-modeling.log`（建模转录）、`logs/execution-timing.log`（耗时）。

## 6. 本次盘点发现的缺口（2026-12-21）

| 缺口 | 处理 |
|---|---|
| 四条主线分散在 ARCHITECTURE、reference、spec 里，没有统一入口 | 本文补上，AGENTS.md 文档地图已指向本文 |
| 八步评审的“决定”列停在 spec170，第 2 步已被 spec171 改掉 | 已在该文开头加当前状态说明 |
| 14df6395（分组名与取值同名）没写进 ARCHITECTURE | 已补到 14.7“按用户原词取数” |
| spec 状态没跟上：164 已实现仍标“草稿”，169～171 标“进行中”，163 标“草稿” | 待用户确认验收后按 doc-maintenance 整理，本次未改 |
| ARCHITECTURE 14.7 每条是一整段长文，新人难读 | 建议整理文档时拆成小节，本次未改 |
| PROJECT_CONTEXT 的本机环境是另一台机器（wrenai 0.15） | 已补当前机器环境 |
| 测试知识库「总部经营分析_zbjy」在新机器上怎么搭（业务数据、导入、建库顺序）没有成文 | 待补，需要用户确认数据能否放进仓库 |
