# 当前任务 · 分析主题访问量排序
2026-12-24 · Codex · `codex/architecture-phase1` · [spec174](../specs/174-topic-chat-count.md) 已本地实施，验证见 SESSION_LOG。尚未部署，用户将在新版启动前自行执行 [平台库升级 SQL](../migrations/0181-topic-chat-count-mysql.sql)。
- 待续 · [仪表盘维护](../specs/173-dashboard-maintenance.md) 已本地提交，待真实环境验收。
- 待续 · 上期报告更新[方案](../design/20261224-report-refresh-tech-spec.md)与[离线交互稿](../design/20261224-report-refresh-ui.html)已本地提交，仅模拟，未改应用。待同事确认及真实脱敏 PPTX，再统一 spec 162 与验证范围。
**待续 · 66 版本发布**（2026-12-20，spec172、ADR0179）。复用 BI 登录和发布账号白名单，独立 Java 发布容器通过内部密钥通信。已增加网页及 SSH 批次的启动失败日志，放宽网页 Git 超时。验证见 SESSION_LOG。按用户要求仅本地提交，暂不推送或部署。待用户登录 66 后再指导首次安装和实际切换验收。

## 原任务 · 口径问数知识库的分层问数上下文（spec168，ADR0171）
2026-12-17，Claude，`develop-2.0`，未提交。用户确认 spec168 后实施：参照 Codex / Claude Code，把口径库的问数上下文改为稳定前缀 + 按需读取。
- 已实现：系统提示只放规则、表目录和人写规则（`CaliberContext#catalog`，同版本逐字节不变，约 1 万字，原 9.5 万字）；表说明 `open_table`、名称检索 `find_names` 为平台工具，每次调用复核 QUERY；当前日期放调用末尾；召回由平台在本轮首次调用做一次；口径库不再给 `wren://mdl`、官方流程和 get_instructions。只对问数助手生效，`dataagent.query.layered-context` 可关。
- 回归（`docs/test-reports/20261217-spec168-layered-context-regression.md`）：62 题，期望值直查 MySQL。旧上下文 60/62，新 61/62；每次调用输入中位 8.5 万→2 万字，耗时中位 14.0→11.3 秒。新上下文修好意甲、省测两题；“咪咕视频有多少人”从先问变成按全场景日活作答并写明，待用户定是否算错。
- 未做：查询回执精简（前端和点赞依赖）；官方 usage 技能清单仍由 harness 挂载（约 2.6 千字）；线上知识库实测。

## 上一任务 · 问数由 agent 自己理解和选表（spec165、spec166，ADR0168）
2026-12-17，Claude，`develop-2.0`。用户方向：理解、拆分、选表、对词交给 agent，平台给事实、核对、防错数。

- 已实现：按表的“按原词取数”开关（口径页 `CaliberLookupCard`、`PUT /calibers/lookup`）；打开后视图保留全部行，不再按口径 `UNION ALL`；口径带换算或考核设置的表不能打开。线上外部数据源的名称目录日表只读前天、月表只读上个月，上传表和标了 `read: full` 的表读全表。
- 已实现：全部表的资料进提示词，去掉平台提前认词的提示；`time_dimension` 写法直接接受；并列对象要求分开查；查询显示单位时只返回换算后的值（`CaliberQueryGate#valueWithUnit`）。
- 测试知识库「总部经营分析_zbjy」已打开 7 张表，5 张考核月表仍按口径取数；主知识库未改。结果见 `docs/test-reports/20261217-spec166-agent-table-selection.md`。
- 未完成：最终代码的全量真实模型回归、在浏览器点一遍新开关、线上单日读取耗时、线上知识库打开前的真实回归、至少 100 条业务人员原话。
- 已知问题：模型自己换算时长会错（分钟折年）；剧集明细时长单位被说成秒；单题回答约 18～47 秒。
- 待用户：提示词里是否去掉不能直接查的原始表字段；是否加“补考核设置”入口；“直播”是否要有默认含义。
- **并行任务** [历史会话与个人收藏](../specs/167-session-history.md) 已实现搜索、改名、置顶、批量删除、独立收藏和评价批量回显，保留清理开关。部署前在平台库执行 [0169 增量 SQL](../migrations/0169-session-history-saved-queries-mysql.sql)，保持生产 validate。详见 [会话记录](SESSION_LOG.md)。
## 上一任务 · 口径与维度在页面配置（spec163 A4，ADR0165）

2026-12-12，Claude，`develop-2.0`，未提交（含 A3 一期）。

- 用户要求：取值只来自采样，别名、口径名与组合条件只在页面配置，文档不写；取值字典入口要提升。用户确认 A4 后开发。
- 已实现：助手只起草表说明与指标，任何轮次不能改口径、`scope`、`fixed_scope`，不能写 `dimensions/`（`CaliberPageParts`）；维度页按列设用途、叫法、汇总值/默认值、上级与取值别名（`PUT /dimensions`，范围写回清单）；口径页新建、改名、删除、批量新建（`POST /rows`，保存记为本人已核对）；页签改名“口径与维度”，表卡片直达维度/口径；提示词与文档校验同步。
- 验证：dataset/session/toolkit 相关 794 项中只有 2 个本机回环错误；新增 `CaliberPageConfigTest` 6 项；前端 `calibers.test.mjs` 28 项、tsc、`npm run build` 通过。
- 待办：由用户在页面配置会员表并发布，再做真实问数验收（spec163 A4 验收 1–8）；P1 说法测试；冷启动文档（`E:/总部常规性分析/冷启动/`）中的口径与统计范围章节按 A4 改为页面配置；本地知识库遗留 `combos/` 目录可移入备份。
- 12-12 追加（Claude）：删表后清单与生成视图残留导致发布失败——移出知识库的表的清单保留但不生成、不发布（`CaliberCompiler#dormantModel/dropDormant`）；维度保存时按数据自动补上级取值（`DimensionDictionaryService#withInferredParents`）；口径总览改为按业务分组的紧凑表格，表页统一页签头。本机 MySQL `bvreport` 的 13 张表换成与 Doris 视图同形，Doris 视图改为透传（`E:/doris/scripts/bvreport-passthrough-views.sql`）；测试文档在 `E:/总部经营分析新/`。选上级列时页面即按数据预填上级取值；删除挂着扣分项的考核主指标被拒；问数门禁按人设上下级拦“取值写错层级”，空结果多维分组时提示只保留要求的分组；未改动的表“取值不在近 7 天数据”降为警告。真实问数已验证会员表支付上下级（补上级、按下级分组带上级）。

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
