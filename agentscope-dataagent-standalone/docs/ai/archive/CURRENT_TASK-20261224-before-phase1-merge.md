# 2026-12-24 合并前两条分支的任务记录

以下为各任务当时的记录，提交与验收状态以各自后续记录为准。正式环境版本发布的需求编号已统一为 spec175。

## 并行任务 · 分析主题访问量排序
2026-12-24 · Codex · `codex/architecture-phase1` · [spec174](../../specs/174-topic-chat-count.md) 已本地实施，验证见 SESSION_LOG。尚未部署，用户将在新版启动前自行执行 [平台库升级 SQL](../../migrations/0181-topic-chat-count-mysql.sql)。
- 待续 · [仪表盘维护](../../specs/173-dashboard-maintenance.md) 已本地提交，待真实环境验收。
- 待续 · 上期报告更新[方案](../../design/20261224-report-refresh-tech-spec.md)与[离线交互稿](../../design/20261224-report-refresh-ui.html)已本地提交，仅模拟，未改应用。待同事确认及真实脱敏 PPTX，再统一 spec 162 与验证范围。
**待续 · 66 版本发布**（2026-12-20，spec175、ADR0179）。复用 BI 登录和发布账号白名单，独立 Java 发布容器通过内部密钥通信。已增加网页及 SSH 批次的启动失败日志，放宽网页 Git 超时。验证见 SESSION_LOG。按用户要求仅本地提交，暂不推送或部署。待用户登录 66 后再指导首次安装和实际切换验收。

## 原任务 · 口径问数知识库的分层问数上下文（spec168，ADR0171）
2026-12-17，Claude，`develop-2.0`，未提交。用户确认 spec168 后实施：参照 Codex / Claude Code，把口径库的问数上下文改为稳定前缀 + 按需读取。
- 已实现：系统提示只放规则、表目录和人写规则（`CaliberContext#catalog`，同版本逐字节不变，约 1 万字，原 9.5 万字）；表说明 `open_table`、名称检索 `find_names` 为平台工具，每次调用复核 QUERY；当前日期放调用末尾；召回由平台在本轮首次调用做一次；口径库不再给 `wren://mdl`、官方流程和 get_instructions。只对问数助手生效，`dataagent.query.layered-context` 可关。
- 回归（`docs/test-reports/20261217-spec168-layered-context-regression.md`）：62 题，期望值直查 MySQL。旧上下文 60/62，新 61/62；每次调用输入中位 8.5 万→2 万字，耗时中位 14.0→11.3 秒。新上下文修好意甲、省测两题；“咪咕视频有多少人”从先问变成按全场景日活作答并写明，待用户定是否算错。
- 未做：查询回执精简（前端和点赞依赖）；官方 usage 技能清单仍由 harness 挂载（约 2.6 千字）；线上知识库实测。

## 并行任务 · WorkBuddy 接入调研与关键链路文档盘点（2026-12-21，Claude）

- WorkBuddy：本地原型与两组 6 问验证完成，记录见 `docs/reference/workbuddy-integration-research.md`，原型代码入库 `docs/integration/workbuddy/`（令牌与日志被忽略）；演示视频在仓库根目录，未入库。正式版（平台远程 MCP + 技能上架、外部鉴权）须先写 spec + ADR，用户未立项。
- 文档盘点：新增 `docs/reference/core-flows-guide.md`（建模、口径、组合表、问数八步导读，AGENTS 文档地图已指向）；八步评审补当前状态；ARCHITECTURE 14.7 补 14df6395 规则；PROJECT_CONTEXT 补本机环境。
- 待用户：spec 状态整理（164 已实现仍标草稿，169～171 进行中）；测试知识库在新机器上的搭建说明（数据能否入库）；是否立项 WorkBuddy 正式版。
- 较早任务段落已移至 `docs/ai/archive/CURRENT_TASK-20261221-older.md`。

## 并行任务 · 答案带出相关报表（spec172，2026-12-23，Claude）
本地已实现并通过测试。待用户：平台库执行 `docs/migrations/0172-dataset-related-report-mysql.sql`，发布后给 13 张表配置报表并真实问数验收；新表与 5 个视图方案未定，不在范围内。

## 并行任务 · 数据集建仪表盘显示当前项目（2026-12-22，Claude）
选择数据页写明自助报表当前项目，加“刷新”，空列表说明原因。相关测试与本地模拟接口页面验证通过，未连线上。待用户：发布后关掉自助报表页面再刷新，看“当前项目”是否变化，确认会话项目为何改变。

## 并行任务 · 数据集仪表盘在新标签页保留登录状态（Codex）
2026-12-21，Codex，`feature/metric-ontology`。新建与继续搭建已复用分析主题的开页方式，BI 免登录未改。三个前缀的前端测试及本地 Chrome 模拟验收通过；待 66 发布后从 BI 复测。详见 SESSION_LOG。


## 上一任务 · 取数受控、计算放开、评测闭环（spec171，ADR0176）
2026-12-18，Claude，分支 `feature/metric-ontology`；P0/P1 72eff5e9、P2 afa8fb42，P3 随本次提交并推送。用户确认第四版设计后要求写代码，顺序 P0 评测 → P1 取数受控 → P2 计算放开（DuckDB `compute`、结果登记 q/c）→ P3 分析思路。
- P0 已完成：`scripts/qa/eval.py`（run/score/compare，按数值与显示精度判“无出处数字”）、17 题步骤集 `docs/fixtures/caliber-qa-steps-zbjy.json`；基线 79 题 72 对（`logs/eval/baseline-rescored.json`，logs 不入库）。
- P1 已完成：平台不再扫描原话判断漏词（删 `dropped`、`nearby`、缺口提示与“同样的问题出现 2 次”升级）；只核对条件值是精确维度值、mention 在原话里、日期；拒绝附本表原值；`grounding` 构造时记来源，账期去运算符；口径清单表误用 scope 时给出 `caliber:eq:口径名`。
- 验证：相关后端 99 项通过；单元通道 1413 项 0 失败、32 个本机回环连接错误；79 题 72→72，被拒题 12→10，D1 修好；“咪咕游戏客户端社区化占比”一次被同一拒绝 10 次后答错，已改拒绝信息，单题重跑 3/3 正确（未触发拒绝路径）。B2（学生会员）仍错：漏用限定词由模型判断，按设计交给评测。
- 口径表也接受 `scope`（`CaliberQueryGate#scoped`，精确口径名或同义词 → `caliber:eq:`），`analysis`/`assumptions`/`separate` 不再导致拒绝；口径表 25 题实测 25/25，其中 10 次查询走 scope。
- P2 已完成：每轮查询结果登记为 q1、q2（补本次固定条件为常量列），`compute` 在内嵌 DuckDB（关外部访问、锁配置、限时限行）对结果表执行一条 SELECT，结果登记 c1、c2；提醒口径求和、汇总行、SQL 抄写数字；口径与归因提示改指 `compute`。真实模型 6 题验收 6/6（`docs/fixtures/caliber-qa-compute-zbjy.json`），全部调用 compute。
- P3 已完成：分析思路写在 `knowledge/rules/playbooks.md`（仅用户对话与答复轮），平台核对各步对到的表与成员（列按 Cube 表达式对到维度、指标）；问数 `open_playbook`/`playbook_step` 与每次调用末尾的未完成提醒，聊天页步骤清单、业务规则页“分析思路”核对；拆不开时拒绝信息列出可拆维度。验收：“咪咕视频APP活跃用户为什么涨了”4 步全部记录（省份照事实跳过、渠道 +711,339、场景、剧集），E2 由错变对。
- 未做：P3 的点赞沉淀、失败归类、纠正进别名，普通知识库接入；“平台计算”引用；统一本体索引与 `probe_members`。79 题（62 回归 + 17 步骤）P1→P2：正确 72→75（修好 E1、E4、咪咕游戏社区化占比，无退步），被拒查询 19→6，中位耗时 21.9→13.7 秒；仍错 ambiguous（没问清就按默认答）、B2（学生）、E2（省份拆不了后改拆用户类型，没拆渠道）、E3（12/6 峰值指播放表，模型查了只到 12/5 的日活表），E2 属 P3 分析思路。
- 他人未提交：`TmpPeakProbeTest.java`。

## 并行任务 · DataEase 对话仪表盘 demo（2026-12-19，Claude，未提交）

代码、单测与端到端完成（ARCHITECTURE 14.6a）：对话生成→DataEase 编辑器出数→人工改→再对话 keep 保留人工改动均已验证。待用户确认方向后写 spec、补权限映射、绑定持久化、替换图表沿用原位置。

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
- **并行任务** [历史会话与个人收藏](../../specs/167-session-history.md) 已实现搜索、改名、置顶、批量删除、独立收藏和评价批量回显，保留清理开关。部署前在平台库执行 [0169 增量 SQL](../../migrations/0169-session-history-saved-queries-mysql.sql)，保持生产 validate。详见 [会话记录](../SESSION_LOG.md)。