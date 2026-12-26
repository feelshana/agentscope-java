# spec 178: 默认日期统一、提示词按需给、普通知识库取值可查

状态：进行中，用户 2026-12-26 确认方案。决策见 [ADR0186](../adr/0186-one-default-date-and-published-values.md)。

## 背景与目标

没说日期时三类表各用一套规则，提示词也互相矛盾；所查日期没有数据时平台误报“对应了多行”，模型反复重试；普通知识库的模型只看得到每列三个例子；系统提示约 3.1 万字，其中表目录约 1.8 万字；《咪咕视频数据分析指南》里能配的口径还没有配。

## 方案概述

1. **答对**：`DefaultPeriods` 是唯一的默认日期规则，`RowQuery`、`CaliberQueryGate`、`DetailDeclaration`、`DatasetService` 共用；只有按 period 分组才取一段时间；空账期按“没有数据”返回并附最新一期；按口径取数的表也接受 `groupBy`；“整体”不当作取值；32 道口语题加入回归。
2. **普通库取值**：关联、上传、重新采样时按一期读取文本列取值，存进采样 JSON，发布时写成取值文件；问数随表说明列出，取值多的用 `find_names` 查；统计表的 `run_sql` 没写时间时退回并给出写法。
3. **提示词与提速**：目录只留选表所需信息；只对某张表生效的规则随 `open_table` 给；去掉用不到的技能说明；普通库表多时先给目录；能分别列出时不反问；所查日期不晚于默认日期时不再试查最新一期。
4. **指南落地**：逐条核对指南，配置能配的内容；涉及爱看的答案注明“不含爱看”；列出缺表清单。

## 影响面

- 后端：`dataset/`、`tools/data/WrenScopedMcpClient`、`runtime/session/WrenQueryContextMiddleware`、`web/config/DataAgentConfig`
- 前端：无
- 数据：采样 JSON 增加可空字段，不加数据库列；发布工程增加取值文件
- 文档：ARCHITECTURE_zh.md 第 14 章、AGENTS.md 第 6 节

## 验收标准（Given-When-Then，可测试）

1. Given 任一日表或月表，When 用户没说日期，Then 查前日或上月；1 日、月末、跨年、2 月结果都正确。
2. Given 前日没有数据，When 用户没说日期，Then 用最近有数据的一期，并写明前日暂无数据。
3. Given 所查账期没有数据，When 平台返回，Then 说明没有数据和最新一期，不说对应了多行；确实对应多行时仍拒绝。
4. Given 普通知识库已采样并发布，When 用户问例子以外的取值，Then 模型能查到原值并取数。
5. Given 用户没有知识库的 QUERY 权限或排队时被撤权，When 查取值，Then 拒绝。
6. Given 62 道原题与 32 道口语题，When 改后重跑，Then 答对数和选表数不低于改前（61、30）。

## 不做的事（明确排除项）

- 不开发跨表相加的组合指标，等爱看的表接入后另写 spec。
- 不做点赞沉淀，不拦截 `compute` 里不可相加的人数，不接量质构效表，不给只读账号加权限。
- 不由平台代替模型选表或选取值。

## 测试要求

- `DefaultPeriodsTest` 固定日期；取值的超限、编号列、读取失败、采样关闭；越权与排队撤权。

## 关联

- ADR：[0186](../adr/0186-one-default-date-and-published-values.md)
