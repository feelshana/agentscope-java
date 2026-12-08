# 当前任务 · 口径知识库支持明细表（spec160 / ADR0161，已确认，本地实现完成，未提交）

目标：活跃（口径表）与内容播放（明细表）放在同一个口径问数知识库，活跃变化后可下钻到播放。用户 2026-12-08 确认 spec160 / ADR0161 并要求实现。

## 状态

- 已实现（未提交）：`DetailDeclaration`（`details/<名称>.yml` 解析、校验、入口视图语句、示例 SQL）、`DetailQueryGate`（口径库 `run_sql` 只放行已发布明细入口，检查时间、范围、不可相加列）、`CaliberCompiler` 生成入口视图与“明细表”规则小节、`CaliberReviews` 覆盖与暂扣、`CaliberService` 明细项核查/验证/判定、`BusinessDocumentService#declaredDetails`、写面与轮次规则、口径页“明细表”展示。
- 与 spec 原设计的差异（spec 第 15 节）：入口是生成视图而非 ref_sql；起草在口径轮；无页面类型切换，表类型只认文档开头声明；明细表暂无“文档有更新”检测和取值提示。
- 文档：ADR0161 已接受，ADR0156 状态行标部分取代，AGENTS.md、ARCHITECTURE 14.7、spec 索引已同步。
- 验证：相关后端类、前端 `calibers` / `modeling-history` 36 项、`npm run build`、DocsConsistencyTest 通过；单元通道中 28 个错误均为本机 JDK HttpClient 无法建立回环连接（模型 HTTP、联网搜索、共享数据源等类），与本改动无关。
- Doris P0 本地验收通过（`docs/test-reports/20261208-spec160-doris-p0.md`）：Doris 2.1.11 视图带列注释可选表，真实 LLM 起草清单与明细声明，发布 v1，活跃/会员/考核/播放归因问答和 run_sql 门禁均通过。为兼容 Doris，考核视图 `role` 列改名 `item_role`，线下行去掉整数 CAST。
- 未验证：MySQL 补数后 Doris 即时可见；明细门禁的真实对话拒绝。
- 第二轮（spec160 §17）已实现并本地验收：表类型提示、口径表缺时间默认最近一个月（`CaliberQueryGate#defaultPeriod` + `CaliberLatestPeriods`）、考核状态计数、四张分类播放表建为口径表（场景 27 口径）、两步归因；起草规则补“口径表列写进 where 不作范围”。报告第 6 节。
- 第三轮（spec160 §18）已实现并本地验收：清单可不写 calibers（整表一个统计，高质量播放表），表类型对用户改称汇总指标表 / 对象统计表（文档声明两种写法都认），口径名须照抄文档表格、起草前重读文档，只按 period 分组也走默认时间；视图注释与播放文档同步修正。报告第 7 节。

## 待办

- 待办：没说周期时模型偏选日表（文档约定月表）；是否按“固定条件写在 Doris 视图、平台只认声明+白名单”精简明细声明（用户未确认）。
- 本机 Doris：`E:\doris`，WSL `Ubuntu-22.04`（`C:\wsl-probe\ext4.vhdx`），脚本在 `E:\doris\scripts`。
- 播放归因手工试算发现：rpt 内容表是 top50 样本、`pid=600999` “未知”占比大、`idx_vv` 与 `vv` 口径不同、各表日期格式不同，需写进播放文档。
- 沿用待办：spec159 P2 问题验证试算；字段整理把 `period_id` 等标为“关联”（第二次出现，需改代码）；同一维度多个 `eq` 过滤报错；业务待确认项（科创累计、健身精品、互娱产品字段）。
- 本机启动：JVM 需 `-Djdk.net.unixdomain.tmpdir=E:/jdk-tmp -Dfile.encoding=UTF-8`。
