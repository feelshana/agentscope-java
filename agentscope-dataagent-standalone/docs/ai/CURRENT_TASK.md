# 当前任务 · 取数受控、计算放开、评测闭环（spec171，ADR0176）

2026-12-18，Claude，分支 `feature/metric-ontology`；P0/P1 已提交 72eff5e9，P2 随本次提交。用户确认第四版设计后要求写代码，顺序 P0 评测 → P1 取数受控 → P2 计算放开（DuckDB `compute`、结果登记 q/c）→ P3 分析思路。

- P0 已完成：`scripts/qa/eval.py`（run/score/compare，按数值与显示精度判“无出处数字”）、17 题步骤集 `docs/fixtures/caliber-qa-steps-zbjy.json`；基线 79 题 72 对（`logs/eval/baseline-rescored.json`，logs 不入库）。
- P1 已完成：平台不再扫描原话判断漏词（删 `dropped`、`nearby`、缺口提示与“同样的问题出现 2 次”升级）；只核对条件值是精确维度值、mention 在原话里、日期；拒绝附本表原值；`grounding` 构造时记来源，账期去运算符；口径清单表误用 scope 时给出 `caliber:eq:口径名`。
- 验证：相关后端 99 项通过；单元通道 1413 项 0 失败、32 个本机回环连接错误；79 题 72→72，被拒题 12→10，D1 修好；“咪咕游戏客户端社区化占比”一次被同一拒绝 10 次后答错，已改拒绝信息，单题重跑 3/3 正确（未触发拒绝路径）。B2（学生会员）仍错：漏用限定词由模型判断，按设计交给评测。
- 口径表也接受 `scope`（`CaliberQueryGate#scoped`，精确口径名或同义词 → `caliber:eq:`），`analysis`/`assumptions`/`separate` 不再导致拒绝；口径表 25 题实测 25/25，其中 10 次查询走 scope。
- P2 已完成：每轮查询结果登记为 q1、q2（补本次固定条件为常量列），`compute` 在内嵌 DuckDB（关外部访问、锁配置、限时限行）对结果表执行一条 SELECT，结果登记 c1、c2；提醒口径求和、汇总行、SQL 抄写数字；口径与归因提示改指 `compute`。真实模型 6 题验收 6/6（`docs/fixtures/caliber-qa-compute-zbjy.json`），全部调用 compute。
- 未做：P3 分析思路；前端步骤展示与“平台计算”引用；统一本体索引与 `probe_members`；79 题全量重跑对比。
- 他人未提交：`TmpPeakProbeTest.java`。

## 上一任务 · 平台只核对事实、答案数字溯源（spec170，ADR0173）

2026-12-18，Claude。`Grounding` 条件来源回执、逐期点查默认账期、名称目录省份单独存储、前端数字角标与来源面板；62 题回归见 `docs/test-reports/20261218-spec170-answer-provenance.md`。spec169（结构化入参）、spec168（分层上下文）见会话记录。

## 上一任务 · 问数由 agent 自己理解和选表（spec165、spec166，ADR0168）

2026-12-17，Claude，`develop-2.0`。用户方向：理解、拆分、选表、对词交给 agent，平台给事实、核对、防错数。

- 已实现：按表的“按原词取数”开关（口径页 `CaliberLookupCard`、`PUT /calibers/lookup`）；打开后视图保留全部行，不再按口径 `UNION ALL`；口径带换算或考核设置的表不能打开。线上外部数据源的名称目录日表只读前天、月表只读上个月，上传表和标了 `read: full` 的表读全表。
- 已实现：全部表的资料进提示词，去掉平台提前认词的提示；`time_dimension` 写法直接接受；并列对象要求分开查；查询显示单位时只返回换算后的值（`CaliberQueryGate#valueWithUnit`）。
- 测试知识库「总部经营分析_zbjy」已打开 7 张表，5 张考核月表仍按口径取数；主知识库未改。结果见 `docs/test-reports/20261217-spec166-agent-table-selection.md`。
- 未完成：最终代码的全量真实模型回归、在浏览器点一遍新开关、线上单日读取耗时、线上知识库打开前的真实回归、至少 100 条业务人员原话。
- 已知问题：模型自己换算时长会错（分钟折年）；剧集明细时长单位被说成秒；单题回答约 18～47 秒。
- 待用户：提示词里是否去掉不能直接查的原始表字段；是否加“补考核设置”入口；“直播”是否要有默认含义。
- **并行任务** [历史会话与个人收藏](../specs/167-session-history.md) 已实现搜索、改名、置顶、批量删除、独立收藏和评价批量回显，保留清理开关。部署前在平台库执行 [0169 增量 SQL](../migrations/0169-session-history-saved-queries-mysql.sql)，保持生产 validate。详见 [会话记录](SESSION_LOG.md)。
## 上一任务 · 口径问数默认日期（spec160 / ADR0163）

2026-12-10，Codex，`codex/architecture-phase1`。汇总指标 Cube 缺少账期时，按服务日期直接补参并在本次执行。日表取含当天最近 30 天并逐日分组，月表取上个月。显式条件照常校验。工具结果、回执、问数提示词以及生成的口径规则已同步。

- 后端专项 96 项、前端回执专项 24 项和 Spotless 通过。回归使用模拟 Wren。
- 额外架构门禁有一条既有失败：`IamGroupAuthorization` 到 `UserStore` 的反向依赖已存在于本次改动前的提交。

## 待续 · 口径知识库支持明细表（spec160 / ADR0161，已确认，已推送）

目标：活跃（口径表）与内容播放（明细表）放在同一个口径问数知识库，活跃变化后可下钻到播放。用户 2026-12-08 确认 spec160 / ADR0161 并要求实现。

## 状态

- 已实现：`DetailDeclaration`（`details/<名称>.yml` 解析、校验、入口视图语句、示例 SQL）、`DetailQueryGate`（口径库 `run_sql` 只放行已发布明细入口，检查时间、范围、不可相加列）、`CaliberCompiler` 生成入口视图与“明细表”规则小节、`CaliberReviews` 覆盖与暂扣、`CaliberService` 明细项核查/验证/判定、`BusinessDocumentService#declaredDetails`、写面与轮次规则、口径页“明细表”展示。
- 与 spec 原设计的差异（spec 第 15 节）：入口是生成视图而非 ref_sql；起草在口径轮；无页面类型切换，表类型只认文档开头声明；明细表暂无“文档有更新”检测和取值提示。
- 文档：ADR0161 已接受，ADR0156 状态行标部分取代，AGENTS.md、ARCHITECTURE 14.7、spec 索引已同步。
- 验证：相关后端类、前端 `calibers` / `modeling-history` 36 项、`npm run build`、DocsConsistencyTest 通过；单元通道中 28 个错误均为本机 JDK HttpClient 无法建立回环连接（模型 HTTP、联网搜索、共享数据源等类），与本改动无关。
- Doris P0 本地验收通过（`docs/test-reports/20261208-spec160-doris-p0.md`）：Doris 2.1.11 视图带列注释可选表，真实 LLM 起草清单与明细声明，发布 v1，活跃/会员/考核/播放归因问答和 run_sql 门禁均通过。为兼容 Doris，考核视图 `role` 列改名 `item_role`，线下行去掉整数 CAST。
- 未验证：MySQL 补数后 Doris 即时可见；明细门禁的真实对话拒绝。
- 第二轮（spec160 §17）已实现并本地验收：表类型提示、口径表缺时间的旧默认策略（已按 ADR0163 更新）、考核状态计数、四张分类播放表建为口径表（场景 27 口径）、两步归因；起草规则补“口径表列写进 where 不作范围”。报告第 6 节。
- 第三轮（spec160 §18）已实现并本地验收：清单可不写 calibers（整表一个统计，高质量播放表），表类型对用户改称汇总指标表 / 对象统计表（文档声明两种写法都认），口径名须照抄文档表格、起草前重读文档，只按 period 分组也走默认时间；视图注释与播放文档同步修正。报告第 7 节。
- 2026-12-09：口径取值每列只读一次、只读最新一期（不再 24 小时过期），未提交。

## 待办

- 没说周期时模型偏选日表（文档约定月表）；是否按“固定条件写在 Doris 视图、平台只认声明+白名单”精简明细声明（用户未确认）。
- 本机 Doris：`E:\doris`，WSL `Ubuntu-22.04`（`C:\wsl-probe\ext4.vhdx`），脚本在 `E:\doris\scripts`。
- 播放归因手工试算发现：rpt 内容表是 top50 样本、`pid=600999` “未知”占比大、`idx_vv` 与 `vv` 口径不同、各表日期格式不同，需写进播放文档。
- 沿用待办：spec159 P2 问题验证试算；字段整理把 `period_id` 等标为“关联”（第二次出现，需改代码）；同一维度多个 `eq` 过滤报错；业务待确认项（科创累计、健身精品、互娱产品字段）。
- 本机启动：JVM 需 `-Djdk.net.unixdomain.tmpdir=E:/jdk-tmp -Dfile.encoding=UTF-8`。

## 并行任务 · 连接池卡顿防护、口径取值和验证并发（Codex，已合入 871d91c1）

2026-12-07 Asia/Shanghai，Codex，`codex/architecture-phase1`。用户确认接手现有未提交修改，交付短事务并发保护和 HTTP 慢请求诊断。前一任务和口径考核待办见[上一检查点](archive/CURRENT_TASK-before-api-latency-20261207.md)。

- 66 的原始日志确认平台连接池出现 10 条全部活跃、请求等待后超时。连接持有者和触发操作暂无现场证据。
- 外表结构与采样在平台事务外读取，短写事务复核当前授权、源配置、重复关联和样本版本。内存注册以数据库提交为准。管理员鉴权恢复实时查角色。平台池默认最大 10，可配置，长持有告警默认 15 秒。
- 主日志新增 `[api-slow]` 和连接池快照，`[caliber-read]` 给口径总览分段计时。运行配置见架构第 12 章，日志见第 14.5 节。
- 本机最终专项含架构和文档检查共 92 项通过。后端单元通道 1256 项，Windows 符号链接用例跳过 1 项。并发覆盖使用独立内存 H2，生产 MySQL 和发布未执行。
- 原有 `shared/` 两项变更独立保留在本地工作区。

### 口径取值、验证并发与 66 池配置

- 口径取值提示区分全表、近期范围和样本。外表缓存过期、元数据或时间范围变化后，在下一次访问后台重查，旧缓存仅提供候选。
- 口径验证在独立草稿副本上执行，Wren 与 EXPLAIN 在工作区锁外运行。写回与人工判定校验草稿修订和口径内容。历史已判定状态保留，历史待判定问题可以重新展开。
- 66 MySQL 上限 2048，历史峰值 611，当时连接数 236。已由用户在 `runtime.env` 写入并回显 `DATAAGENT_DB_POOL_MAX=15`，随下次应用容器重建生效。
- 合并前 `clean verify` 通过。后端共 1338 项，其中跳过 23 项，前端三个部署前缀各 237 项通过。TypeScript 检查、Vite 构建和打包通过。线上部署和耗时复测待进行。
