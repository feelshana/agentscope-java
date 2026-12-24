# 分析算子调研：同比、环比、占比、维度拆解贡献

2026-12-18，Claude。用途：为 [spec171](../specs/171-metric-ontology.md) P2 配方和 [ADR0176](../adr/0176-free-query-with-fact-checks-and-evals.md) 提供源码依据（ADR0174、ADR0175 已被取代）。源码只读，没有运行；本地浅克隆在 `E:/oss-ref`，不进仓库。

## 读了哪些代码

| 项目 | 许可 | 读的文件 | 学到什么 | 能否移植代码 |
|---|---|---|---|---|
| Apache Superset | Apache-2.0 | `superset/utils/pandas_postprocessing/compare.py`、`contribution.py`；`superset/models/helpers.py#processing_time_offsets`、`#join_offset_dfs` | 对比分三种：差值、变化率、比值，变化率的分母取基期绝对值；同环比是把时间范围平移后再查一次，再按维度和对齐后的时间连接；占比可以用单独一次查询得到的总数作分母（`contribution_totals`），不用各行相加 | 可以，需保留版权与来源说明 |
| Apache Pinot ThirdEye（release-0.6.0） | Apache-2.0 | `thirdeye/.../cube/data/cube/Cube.java`、`cube/cost/BalancedCostFunction.java`、`ContributionToOverallChangeCostFunction.java`、`cube/ratio/RatioCubeNode.java` | 多维归因：顶层用总数行，逐个维度算子项的变化与“占总变化的比例”，用代价函数给维度打分排序；同一层级组内保持上下级顺序，按层下钻；比率指标拆成分子和分母分别处理 | 可以；代价函数照算法移植，需保留版权与来源说明 |
| dbt MetricFlow | Apache-2.0 | `metricflow/dataflow/builder/dataflow_plan_builder.py`（`offset_window`、`offset_to_grain`） | 偏移指标的时间条件作用在输出期上，数据按偏移取；“至今累计”（月初至今）与“偏移 N 期”是两种不同算子；查询粒度不细于偏移粒度时，可以先聚合再连接 | 只借鉴设计 |
| Cube | Apache-2.0 / MIT | `packages/cubejs-schema-compiler/src/adapter/BaseQuery.ts`（`timeShiftReferences`） | 时间平移声明在指标上（`prior`/`next` + 间隔），编译成平移后的时间条件 | 只借鉴设计 |
| SuperSonic | Apache-2.0 附加商业条件（衍生作品需商业许可） | `headless/core/.../translator/parser/MetricRatioParser.java` | 环比（`RATIO_ROLL`）与同比（`RATIO_OVER`）作为聚合算子进入结构化查询，按数据库方言生成自连接 SQL；两种不能在同一次查询里混用 | **不移植代码**，只参考设计 |
| DB-GPT（ChatDB / ChatData） | MIT | `packages/dbgpt-app/src/dbgpt_app/scene/chat_db`、`chat_data` | 没有确定性的分析算子：同比、环比靠模型直接写 SQL 或 pandas。这正是本平台要避免的：绕过口径门禁，数字也没法溯源 | 不涉及 |
| WrenAI、qOntology | AGPL / 附加署名条款 | — | — | 不看、不抄 |

## 对本平台的结论

1. 本平台的表是预先统计好的：每个维度取值一行，另有“全部”汇总行，人数是去重数，各组不能相加。因此：
   - 占比的分母用“全部”汇总行，即 Superset 的 `contribution_totals` 思路，不用各组相加。
   - 归因的顶层同样用“全部”汇总行，即 ThirdEye 的 top 节点；各组变化之和可能不等于总变化，要写明。
2. 同比、环比不改写 Wren MDL、不写 SQL，用“同一组条件换一个账期再查一次”来实现（Superset 的平移再查），每次子查询都过现有的口径门禁和权限复核。
3. 归因移植 ThirdEye 的打分方法，按维度层级逐层下钻，同时限制子查询次数。
4. 算出的每个数都带公式和输入单元格，前端角标显示“平台算子”，不再依赖 `run_python`。
