# spec 157: 口径知识库放开 Wren 规则写入并加护栏（ADR0158 第一步）

> 状态：已确认（2026-12-03），本地实现完成；2026-12-03 本机真实验收：建模对话把问法要求写入 general.md、清单不变，条件不全的新口径先提问；发布后问“会员活跃度”一次 query_cube 并列取 order_count 与 order_count_all_scene，问“会员入端”取 order_count_all_scene，get_instructions 返回人写规则。待提交。依据 [ADR0158](../adr/0158-caliber-hard-constraints-and-wren-rules.md) 决策 1–2。编号跳过 156：`codex/architecture-phase1` 分支已有 spec156，本分支的问题路由 spec156 合并时改为 156。

## 背景与目标

口径知识库目前禁止写 `knowledge/rules/` 与 `knowledge/glossary/`（`WrenProjectAccess` 拒绝写入，`ModelingTurnRules` 各轮提示不写），问题路由、回答要求、说法解释只能扩口径清单字段或塞进说明文字。目标：口径库可以像普通库一样写 Wren 原生规则与术语，承载软知识；决定取哪一行数的硬约束仍只在口径清单，规则里写取数条件会被拒绝。

## 方案概述

1. **写入范围**（`WrenProjectAccess`）：口径库放开 `knowledge/rules/*.md` 与 `knowledge/glossary/`；平台生成的 `knowledge/rules/calibers.md`、`views/`、`cubes/` 中的生成文件仍不可写；表间关系 `relationships.yml` 仍不写（口径库各表独立按 Cube 问数，ADR0156 不变）。
2. **护栏一：规则不得写取数条件**。口径库写入规则或术语时，按清单用到的条件列、范围列、时间列检测“列 = 取值”“列 IN (…)”及反引号包住的同类写法，命中即拒绝写入，返回“取数条件只写口径清单 calibers/<名称>.yml”。复用 `CaliberCompiler#ruleWarnings` 的检测逻辑；已发布库中已有的此类规则在发布检查中列为阻断。普通知识库行为不变。
3. **护栏二：引用检查**。规则与术语中用反引号标出的名称（指标名、Cube 名、范围维度名、列名）以及“口径「…」”形式的口径名，与草稿清单、模型列对照；不存在时在口径页与发布检查中作为提示列出（名称已改、拼写错误），不阻断。
4. **建模轮次**（`ModelingTurnRules`）：
   - 口径轮、基础建模轮、文档更新轮不变（口径轮只写清单，基础建模只写列描述）。
   - 对话轮与答复轮：改变取哪一行数的内容（口径条件、合并方式、范围取值与默认值、账期、指标对应列、默认指标）只改清单；问题路由与选表补充写 `knowledge/rules/general.md` 的 `## Canonical tables`，回答与展示要求、业务说法的解释写 `knowledge/rules/naming.md` 的 `## Naming conventions`，以用户原话为准，不写取数条件。
   - 不再引导新写 `scenario.routes` 与范围 `description`/`synonyms`；已有清单中的这些字段照常编译（ADR0158 决策 3）。
   - 确认卡：对话轮仍可提问；答复写回时按上面的去处分流。
5. **选表规则衔接**：`calibers.md` 的通用规则写明“人写的业务规则同样适用；与选表索引不一致时先问用户”。`get_instructions` 照常返回 `knowledge/rules/` 下全部文件。
6. **前端**：口径库沿用“业务规则”页（已对所有知识库可见）查看与编辑；口径页发布检查增加“规则中写了取数条件”（阻断）与“规则引用的名称不存在”（提示）两类。

同步 ARCHITECTURE_zh.md 第 14 章与 AGENTS.md 第 5 节后端第 4 条、第 6 节建模边界。

## 影响面

- 后端：`WrenProjectAccess`、`WrenProjectFilesystem`（写入前检测）、`CaliberCompiler`（检测与引用检查、通用规则文字、`check` 阻断）、`CaliberService`（表数据带规则问题）、`ModelingTurnRules`、`MdlPublishService`（发布检查）
- 前端：`caliberPresentation.ts` 发布检查、`api/calibers.ts`
- 数据：无表结构变化
- 文档：AGENTS.md、ARCHITECTURE_zh.md 第 14 章、spec 索引

## 验收标准

1. Given 口径库，When 建模对话说“问‘会员活跃’时查会员规模表，并列展示订购数和全场景订购数”，Then 写入 `knowledge/rules/general.md` 的 `## Canonical tables`，口径清单不变；发布后问数 `get_instructions` 返回该规则，问数按规则选表并一次查询两项。
2. Given 口径库，When 助手或人在规则中写 `vip_type_3 = '体育赛事'` 这类条件，Then 写入被拒绝并提示改口径清单；已有此类规则的知识库发布被阻断。
3. Given 规则中写了 `` `order_cnt` ``，而清单中没有该指标，Then 口径页与发布检查列出“规则引用的名称不存在”，不阻断发布。
4. Given 口径库，When 对话说“篮球通的条件改成 vip_type_4=篮球”，Then 只改口径清单，不写规则。
5. Given 口径库，Then `calibers.md`、生成的 View/Cube、`relationships.yml` 仍不可写；基础建模轮仍不写规则。
6. Given 普通知识库，Then 规则写入与检测行为不变。

## 不做的事

- 不收紧问数上下文中的 `wren://mdl` 注入，不做 Cube 问答记忆（ADR0158 后续步骤，另写 spec）。
- 不迁移已有的 `scenario.routes` 与范围说明、说法，不删除这些字段。
- 不放开口径库的表间关系与 `run_sql`；不改门禁。

## 测试要求

- `WrenProjectAccess`/文件工具：口径库写规则、术语成功；写取数条件被拒；写 `calibers.md`、生成文件、`relationships.yml` 被拒；普通库不受影响。
- `CaliberCompiler`：条件检测（等式、IN、反引号写法）、引用检查、`check` 对已有条件规则阻断。
- `ModelingTurnRules`：口径库对话与答复轮提示含规则去处与禁止取数条件。
- 前端 `calibers.test.mjs`：发布检查新增两类条目。
- 真实验收：本机口径库按验收 1 跑建模对话与问数，日志确认 `get_instructions` 返回人写规则。

## 关联

- ADR0158（本 spec 实施其决策 1–2）、ADR0156（部分被取代）、spec149、spec156（问题路由，原编号 155）
