# 架构决策记录（ADR）索引

ADR 记录"为什么这样做"。规则：

- **只增不改**：已接受的 ADR 不修改决策内容；新决策取代旧决策时，新增一条 ADR 并写明取代范围。
- 2026-10-21 文档重组时，ADR 中指向已迁移文档的相对链接做了机械路径更新，决策内容未改。
- 当前代码的实际行为以 [ARCHITECTURE_zh.md](../../ARCHITECTURE_zh.md) 为准，尤其是第 14 章"建模与问数的当前运行约束"。

## 当前有效主线（按主题）

[ADR0187 接入令牌与 MCP 问数地址](0187-scoped-access-token-and-mcp-endpoint.md) · 外部 AI 客户端用只能问数、可撤销的接入令牌，登录令牌期限不变。

[ADR0186](0186-one-default-date-and-published-values.md) 没说日期时日表查前日、月表查上月，没有数据用最近一期并写明；普通知识库的维度取值由平台采样、随发布上线。

[ADR0185](0185-table-type-decided-by-data.md) 同一列既有汇总值又有明细的表由平台读数据判断，一律走维度组合表；已有的表由人在口径页切换

[ADR0184 DataEase 仪表盘先定大纲](0184-dataease-outline-first.md) · 模型只写大纲，用户点击才生成，生成后以仪表盘为准，只改点名的图。

[ADR0183 分析主题使用分析云资源群组](0183-iam-resource-group-sync.md) · 取代 ADR0162 的群组来源、首次导入和同步方式。

[ADR0182 网页发布默认列出远端分支](0182-release-branches.md) · 取代 ADR0179 的默认分支范围。

[ADR0181 分析主题累计问数次数](0181-topic-chat-count.md)

[ADR0180 仪表盘模型同步与草稿维护](0180-dashboard-maintenance.md)

[ADR0179 独立发布容器](0179-release-container.md) · 正式发布接入及分支策略。

[ADR0178 发布程序与日志](0178-java-release-worker.md) · 独立 Java 程序和原文日志，替代 ADR0177 的语言选择。

[ADR0177 正式环境版本发布](0177-version-release.md) · 网页发布与 SSH 互斥，自动回收受管产物。

[ADR0173](0173-fact-only-checks-and-platform-citations.md) 口径问数的平台核对只核事实（表名、原词出自原话、原值存在、能定位现有一行、口径账期门禁），原话未交代的片段只拦一次，不再用名称词典理解原话；答案数字由平台对到来源并加角标，只读溯源；名称目录交叉列单独存储；不说日期时日表前天、月表上月起逐期点查。

[ADR0171](0171-layered-query-context-for-caliber-kb.md) 口径问数知识库的问数上下文：系统提示只放规则与表目录（同一发布版本逐字节不变），表说明用 open_table、名称用 find_names 按需读取，日期等易变内容放在每次调用末尾，召回由平台做；不再注入 wren://mdl 与 get_instructions。

[ADR0170](0170-trust-model-choice-of-listed-name.md) 用户的词与清单名称字面不同时，按模型选的名称取数，回答写明对应关系；模型给多个候选、词属于另一张表时仍先问用户。

[ADR0168](0168-question-words-located-in-existing-rows.md) 汇总表问数由模型提取用户原词、平台逐词核对并定位条件最少的现有一行；同名多处由人确认默认；考核与普通问数共用名称和取数，规则单独一层。按表切换，实施中，未切换的表仍按下列各条。

[ADR0167](0167-dimension-sampling-by-column-and-hierarchy-combinations.md) 维度由人逐列采样（只读前天一天），上下级取值来自保存层级时采样的组合表；问数时平台按“上级取具体值、本级按问题、下级取汇总”补条件。

[ADR0166](0166-caliber-assessment-cause-inference.md) 考核指标的原因与建议可依据同组指标和逐期走势推断，须注明是推断、需业务验证；平台算不出的数仍说明不支持。

[ADR0165](0165-caliber-and-dimensions-configured-on-page.md) 口径问数知识库的口径（名称、条件、别名）与维度（用途、叫法、汇总值与默认值、取值别名）只在口径页“口径与维度”中由人配置，助手只起草表说明与指标；取值只来自平台最近 7 天采样。

[ADR0164](0164-caliber-value-dictionary.md) 口径问数知识库每份清单可有同名取值字典（取值、别名、叫法、上下级；来源已由 ADR0165 改为口径页）；平台按最近 7 天探查取值用于提示与发布检查；问数门禁对分组排除汇总值、补上级与默认值，别名须改写成原值。

[ADR0163](0163-caliber-default-period-in-query.md) 汇总指标问数未指定日期时，由平台直接补上日表含当天最近 30 天或月表上月的筛选，回执说明实际使用的账期。

[ADR0161](0161-caliber-kb-detail-tables-and-single-federated-source.md) 口径知识库按表分口径表与明细表：表类型由人在文档中声明；明细表的硬约束写明细声明，平台生成查询入口视图，`run_sql` 只查入口并检查时间、范围与不可相加；多库数据经数据库联邦归为一个连接。

[ADR0159](0159-caliber-deterministic-computation-in-generated-views.md)口径知识库把取数分段、单位换算、跨期聚合、目标比较等确定性计算下沉到平台生成的视图，模型只选口径与讲结论；口径验证在 EXPLAIN 评估后由平台试算真实数据，建模 Agent 仍不查询。

[ADR0158](0158-caliber-hard-constraints-and-wren-rules.md) 口径知识库中，决定取哪一行数的硬约束只写口径清单（编译为 View/Cube、门禁检查）；问题路由、回答要求、说法与术语等软知识写 Wren 原生 `knowledge/rules/` 与 `glossary/`，规则不得写取数条件。模式、只走 Cube、一行一值仍按 [ADR0156](0156-caliber-knowledge-base-mode.md)。

[ADR0154](0154-table-sync-manual-ddl.md) 同步控制表和目标表由 BI 数据开发手工建表，运行时仅对绑定的数据执行事务化读写。

[ADR0153](0153-table-sync-ui-connection-settings.md) 管理员直接在页面配置同步连接。

[ADR0152](0152-configurable-table-sync-boundary.md) 管理员配置单表镜像，固定源查询与独立目标写入账号，支持日、月回填及失败恢复。

[ADR0151](0151-dashboard-generation-subscription-ownership.md) 看板任务由服务端持有原ChatController/Harness订阅，任务状态恢复与显式停止分离；不新造Agent运行器。

[ADR0150](0150-dashboard-runtime-reports-and-repair.md) 补充GenBI有界查询队列、面板运行报告与单次原生修复、草稿检查点撤销；保留ADR0149的HTML/隔离/授权/显式发布边界。

[ADR0148](0148-admin-readonly-conversation-visuals.md) 将管理员会话回看扩展到逐轮知识库、原用户反馈与已保存图表/图片，通过专用只读资源接口校验用户及会话归属；不开放普通所有者接口或任意工作区文件。

[ADR0146](0146-shared-datasource-and-kb-bindings.md) 将数据源成员与已建立的知识库供数绑定分离，明确移除成员/停用的不同边界，创建人和全局管理员具有同等治理权。[ADR0147](0147-keep-datasource-password-storage.md) 按用户要求保留原数据源密码存储，不做转换或新增密钥。
[ADR0149](0149-internal-genbi-dashboard-workbench.md) 明确官方GenBI技能/CLI、内部live查询桥、隔离HTML预览与不可变版本发布边界。

[ADR0145](0145-local-resource-recovery-journals.md) 明确发布快照与单数据集删除的持久意图、提交判定、重启恢复和失败阻断。

[ADR0144](0144-incremental-package-dependency-contracts.md) 以生产字节码约束新增反向依赖，精确登记历史类对，逐次抽取职责；通用计时和上下文键归runtime。

[ADR0143](0143-history-query-projection.md) 为管理员检索复用消息投影，后台分批补齐角色与用户正文，服务端统一分页和统计。

[ADR0142](0142-bi-multisource-independent-sync.md) 为新增六表建立独立多源任务，按日原子替换保留真实重复，明确可用历史/缺失区间，不改变旧七表任务。

[ADR0139](0139-bi-asset-field-expansion.md) 将报表/仪表盘扩为23/39列（七表95列），显式迁移保留原日志进度；其余沿用ADR0125/0126。

正式双库/离线BI镜像补充：[ADR0125](0125-formal-database-and-bi-mirror.md)、[ADR0126](0126-bi-basic-fields-and-project-sync.md)；39列基础投影与既有项目索引分段，保持Wren-only与公共库权限边界。

| 主题 | 当前有效 ADR | 要点 |
|---|---|---|
| 总体路线 | [0069](0069-wren-native-modeling-and-query-agents.md)、[0068](0068-generic-modeling-agent-with-official-wren.md) | 建模与问数统一使用同版本官方 Wren skills/CLI/MCP；建模 Agent 是通用 Agent，平台只提供执行环境与服务 |
| 知识库共享与权限 | [0077](0077-shared-knowledge-official-wren-integration.md) | QUERY/MANAGE、操作者范围与官方 Wren 入口集成 |
| 建模技能与模式 | [0094](0094-official-enrich-context-and-technical-modeling-confirmation.md)、[0103](0103-source-tiered-probing-and-row-based-gate-verdict.md) | 官方 enrich-context Auto-pilot；技能挂载后关闭 CLI skills 通道 |
| 建模探查与查询 | [0106](0106-modeling-query-cap-cartesian-ban-and-cli-timeout-cleanup.md)、[0135](0135-modeling-queries-no-table-data.md) | 建模不查询任何表的数据（上传表与外部表相同）；上传表日期范围在上传时统计写入字段描述；SQL 只用 dry-plan 检查，禁止笛卡尔积 |
| 语义资产 | [0128](0128-conversational-semantic-assets.md)、[0129](0129-asset-kind-by-purpose-with-default-use-rule.md)、[0131](0131-single-modeling-conversation-and-official-asset-sinks.md)、[0132](0132-query-coach.md)、[0133](0133-query-optimization-proposes-no-views.md) | 初次建模只做基础；问数优化按常用问题分析缺口，只提议规则、关系、计算字段，查询模板（公共视图）只在用户明确要求时起草、日后从已确认问答提炼，用户批准后起草，对话中仅明确要求时起草；验证只核对展开后的 SQL、不执行；按官方去处选型（默认过滤只写规则，跨模型拼接用查询模板，指标用 Cube），加工表不作默认；写官方默认使用规则；人工核查和问题验证后发布；草稿不拦截问数；门禁覆盖资产 |
| 建模文件边界 | [0107](0107-basic-modeling-closes-cube-and-view-files.md)、[0108](0108-yaml-write-guard-model-file-layout-and-cli-timing.md)、[0110](0110-platform-handles-build-overwrite-and-conditional-date-rules.md) | Cube/View 不读不写；YAML 语法检查；models 目录限制；整文件替换；自动补编译 |
| 问答对来源 | [0109](0109-user-confirmed-questions-replace-generated-qa-pairs.md)、[0130](0130-question-review-on-context-change-and-asset-verified-questions.md) | 只来自用户逐题确认、问数点赞与资产验证确认；建模不生成；依赖口径变化的问答待复核，复核前不作示例 |
| 建模变更治理 | [0111](0111-draft-changes-reviewed-before-publish.md) | 修改直接进入草稿，发布前统一审阅；取消逐项确认卡；无文档的自动建模不写规则；caveats 已停用（[0120](0120-retire-knowledge-caveats.md)） |
| SQL 时间门禁 | [0097](0097-llm-per-table-sql-window.md)、[0098](0098-post-sampling-fact-window-confirmation.md)、[0099](0099-runtime-window-policy-and-verifiable-sql-gate.md)、[0103](0103-source-tiered-probing-and-row-based-gate-verdict.md)、[0112](0112-rule-first-sql-window-gate.md)、[0113](0113-mysql8-or-doris-sources-and-literal-date-ranges.md) | 数据库独立配置；逐表检查，普通写法由规则判断、其余交 LLM；日期范围要求写成常量；明细重算结论；上传表不设门禁 |
| 问数日期与统计 | [0102](0102-query-date-clarification-and-modeling-samples.md)、[0104](0104-upload-probe-scope-and-sql-side-aggregation.md)、[0105](0105-build-state-context-and-ranking-granularity.md)、[0110](0110-platform-handles-build-overwrite-and-conditional-date-rules.md) | 仅受限表缺日期先问；统计来自 SQL；排名按主体分组 |
| 问数分析技能 | [0121](0121-query-analysis-skills.md) | 归因/异常/预测以固定脚本执行；先确认参数再取数；派生值注明来源；分析回答不进召回 |
| 内置示例数据 | [0134](0134-bundled-onboarding-sample-files.md)、[0122](0122-builtin-demo-datasource.md)、[0124](0124-synthetic-demo-version-isolation.md) | 上传示例随应用发布；可选的合成零售示例独立版本库保留只读和权限边界 |
| 问数准备与性能 | [0100](0100-published-query-index-preparation.md)、[0101](0101-reuse-published-mcp-for-recall-warmup.md) | 发布后后台索引、召回预热、分段计时 |
| BI账号、用户目录与全员库 | [0116](0116-bi-account-and-public-knowledge.md) | 客户端账号信任；只读投影；管理员集中配置全员QUERY |
| 外部 AI 客户端接入 | [0187](0187-scoped-access-token-and-mcp-endpoint.md) | 接入令牌只在 MCP 问数地址有效，只存摘要，可续期、可撤销 |
| 登录凭证 | [0137](0137-fixed-login-token-lifetime.md) | 签发起固定 24 小时，到期重新认证 |
| 工程整合、单库与管理员 | [0114](0114-native-query-and-engineering-integration.md) | 原生建模问数优先；BI、私有图表、持久状态、人工模型切换与受限恢复 |
| 会话与附件 | [0060](0060-durable-session-history-and-artifact-lifecycle.md)、[0061](0061-configurable-history-retention.md) | 持久历史、附件生命周期、保留策略 |
| 旧系统容器部署 | [0117](0117-single-host-container-runtime.md) | Java/Python/Wren同容器，宿主持久路径与独立兄弟分析沙箱 |
| 源码构建交付 | [0118](0118-source-build-on-deployment-host.md) | GitHub明确提交，66构建容器生成应用镜像；选型已接受、实现待完成 |

知识图谱链路已停用（[0040](0040-kg-build-chain-retired-wren-semantic-core.md)），不要向该方向新增功能。

## 全部 ADR

"后续取代"列由文本中"取代/替代 ADRxxxx"的表述自动识别，可能不全；以较新 ADR 的"状态"段为准。

| 编号 | 标题 | 状态 | 后续取代 |
|---|---|---|---|
| [0001](0001-tc-style-toolchain-and-dynamic-context.md) | 问数工具链采用 TC 式「上下文预注入 + 四工具」而非「工具逐步发现」 | 已采纳 |  |
| [0002](0002-dataset-storage-and-tenant-isolation.md) | 上传数据集统一落单库 ds_ 前缀表 + 应用层越权校验 | 已采纳 |  |
| [0003](0003-per-user-sandbox-external-injection.md) | 每 (userId, agentId) 长存沙箱 + 网关 externalSandbox 注入，多副本需 sticky LB | 已采纳 |  |
| [0004](0004-knowledge-graph-dual-channel-extraction.md) | 知识图谱采用双通道抽取（schema 走确定性规则，文档走 LLM） | 已采纳 |  |
| [0005](0005-marketplace-shared-layer-and-invalidation.md) | 能力市场=「审批物化到共享层 + 沙箱失效重建」，市场源可插拔 | 已采纳 |  |
| [0006](0006-cross-table-join-first-and-batch-prepare.md) | 跨表查询「JOIN 优先、禁止结果搬运」+ prepare_data_context 批量取表 | 已采纳 |  |
| [0007](0007-prompt-layering-and-shared-single-source.md) | 提示词三层分工 + `shared/` 单一事实源与 seeder 版本化 | 已采纳 |  |
| [0008](0008-anti-probe-queries-and-count-consistency.md) | 禁「摸底查询」硬门上移 + 回答计数一致性自检 | 已采纳（2026-09-22 实施，见 [spec 002](../specs/done/002-anti-probe- |  |
| [0009](0009-subagent-orchestration-off-by-default.md) | 子代理编排默认关闭（可配置开关） | 已采纳（2026-09-22 实施，见 [spec 003](../specs/done/003-subagent-or |  |
| [0010](0010-llm-log-readable-transcript.md) | `LLM.log` 改为人工可读的消息转录（只记 role / type / text） | 已采纳（2026-09-22 实施，见 [spec 004](../specs/done/004-llm-log-rea |  |
| [0011](0011-session-isolation-and-batch-delete.md) | 会话隔离与批量删除 | 已采纳（从 data-agent-merge 合并） |  |
| [0012](0012-security-and-stability-fixes.md) | 安全修复与稳定性增强 | 已采纳（从 data-agent-merge 合并） |  |
| [0013](0013-tc-landing-page-and-semantic-config.md) | TC 式落地页与语义配置页 | 已采纳（从 data-agent-merge 合并） |  |
| [0014](0014-sandbox-session-isolation.md) | 沙箱会话目录隔离 | 已采纳（从 data-agent-merge 合并） |  |
| [0015](0015-scheduled-tasks-ui-and-crud.md) | 例行任务（Scheduled Tasks） | 已采纳 |  |
| [0016](0016-dataset-groups-list-n-plus-1-fix.md) | 知识库列表接口 N+1 查询优化 | 已采纳 |  |
| [0017](0017-datasource-modal-ui-redesign.md) | ADR-0017: 数据源管理弹窗界面优化 | 已接受 (2026-09-23) |  |
| [0018](0018-wren-semantic-layer-mcp-integration.md) | WrenAI 语义层集成（问数执行换轨与 cube 发布流） | 已采纳（实施规格 specs/010） | 部分或全部被 [ADR0029](0029-wren-only-query-and-auto-baseline-mdl.md) 取代 |
| [0019](0019-mdl-publish-and-dirty-marking.md) | MDL 拼装、验证与发布 + 脏标记（specs/010 M2） | 已采纳（实施规格 specs/010 M2） |  |
| [0020](0020-wren-runtime-and-prompt-split.md) | Wren 运行期接入——查询工具、实例池与预注入分流（specs/010 M3） | 已采纳（实施规格 specs/010 M3） |  |
| [0021](0021-runtime-dynamic-wren-profiles.md) | 运行期动态 wren 连接档案（外部数据源组发布） | 已接受（specs/010 M4） |  |
| [0022](0022-application-layer-evidence-retrieval.md) | retrieve_evidence 下沉应用层的关键词召回（简单 RAG） | 已接受（specs/011，已实施） |  |
| [0023](0023-wren-instance-call-serialization.md) | wren 实例调用按组串行化（MCP stdio transport 非线程安全） | 已接受（已实施） |  |
| [0024](0024-conversational-mdl-modeling-and-readonly-visualization.md) | 对话式语义建模与 MDL 只读可视化 | 已接受（待实施，规格见 specs/013） |  |
| [0025](0025-sandboxless-modeling-agent.md) | 元数据型 agent 免沙箱（建模助手脱离 Docker） | 已接受（已实施） |  |
| [0026](0026-cube-measure-distinct-count-closed-enum.md) | Cube 度量去重计数采用封闭枚举 DISTINCT_COUNT |  |  |
| [0027](0027-semantic-views-and-term-persistence.md) | 语义视图与口径落库（term 保存即生效 + view 发布生效双轨） |  |  |
| [0028](0028-document-driven-semantic-enrichment.md) | 文档驱动语义差异分析与人工采纳 | Accepted |  |
| [0029](0029-wren-only-query-and-auto-baseline-mdl.md) | Wren 单一问数通道与基础 MDL 自动发布 | Accepted |  |
| [0030](0030-wren-query-result-file-handoff.md) | Wren 查询结果到 Python 的文件级数据交接 | 已采纳（实施见 specs/016） | 部分或全部被 [ADR0060](0060-durable-session-history-and-artifact-lifecycle.md) 取代 |
| [0031](0031-agentscope-native-modeling-hitl.md) | 采用 AgentScope 原生中断与恢复实现建模 HITL | 已被 ADR-0111 取代（2026-10-21） | [0111](0111-draft-changes-reviewed-before-publish.md) |
| [0032](0032-view-dialect-gate-and-guard-escape.md) | 视图方言门禁、发布前 dry-run 与守卫逃生门 | 已采纳（实施规格 specs/018） | 部分或全部被 [ADR0036](0036-official-align-purge-routing-gates.md)、[ADR0043](0043-view-first-ref-sql-manual-route.md) 取代 |
| [0033](0033-yaml-first-semantic-modeling.md) | 语义资产 YAML-first（文件唯一事实源与三项拍板） | 已采纳（实施规格 specs/019） |  |
| [0034](0034-view-schema-prompt-injection-and-describe-routing.md) | 视图 schema 经 prompt 注入暴露，describe 保持逻辑模型专属并对错路由给引导文案 | 已采纳（实施规格 specs/020） |  |
| [0035](0035-modeling-knowledge-single-source-wren-skills.md) | 建模知识单一事实源上移 wren 官方 skills —— 干净 HarnessAgent 复用官方指引 | 已采纳 |  |
| [0036](0036-official-align-purge-routing-gates.md) | ADR 0036 — 问数/建模全面对齐 wren 官方形态，撤确定性路由门 |  |  |
| [0037](0037-semantic-maturity-signal-and-modeling-page-tabs.md) | ADR 0037 — 语义完善度做纯计算信号，建模页按资产分 tab + 对话建模居中大窗 |  |  |
| [0038](0038-drop-auto-kg-build-on-upload.md) | ADR 0038 — 废弃上传自动知识图谱构建；关系说明文档视图下线并入建模页 |  |  |
| [0039](0039-modeling-memory-group-scope.md) | ADR 0039 — 建模助手长时记忆按知识库隔离（自定义 NamespaceFactory） |  |  |
| [0040](0040-kg-build-chain-retired-wren-semantic-core.md) | ADR 0040 — 知识图谱构建链路整体停用；核心流程定位为 Wren 语义建模 + 问数 |  |  |
| [0041](0041-semantic-modeling-page-workbench.md) | ADR 0041 — 语义建模页工作台化：资产独立展示与对话驱动更新发布 |  |  |
| [0042](0042-ref-sql-derived-model-route.md) | ADR 0042 — 复杂口径走 ref_sql 派生模型：平台侧零改写、发布期逐模型试跑 |  |  |
| [0043](0043-view-first-ref-sql-manual-route.md) | ADR 0043 — 回归官方 sink 分工：view 为 agent 首选载体，ref_sql 降级人工载体 + 发布链物化 |  |  |
| [0044](0044-fact-dim-relation-semantics-and-one-shot-confirm.md) | 关系候选只建事实↔维与确认一次即生效 | 已采纳（实施规格 specs/036） |  |
| [0045](0045-rest-write-side-workspace-mirroring.md) | 语义资产写侧收口——REST 同步工作区与刷新链路 | 已采纳（实施规格 specs/037） |  |
| [0046](0046-llm-only-relation-judgement.md) | 表间关系判定全 LLM——规则推断层退役 | 已采纳 |  |
| [0047](0047-lazy-sandbox-and-orphan-cleanup.md) | 懒加载沙箱 + 启动时孤儿容器清理 | 已接受（已实施） | 部分或全部被 [ADR0060](0060-durable-session-history-and-artifact-lifecycle.md) 取代 |
| [0048](0048-question-driven-modeling-and-verified-examples.md) | 问题驱动建模、Wren 实查验收与已确认示例 | 已接受（用户已授权编写方案并开发） | 部分或全部被 [ADR0055](0055-question-first-unified-acceptance.md) 取代 |
| [0049](0049-guided-modeling-workflow.md) | 统一建模阶段与用户操作引导 | 已接受（用户已授权 ADR、spec 和开发） | 部分或全部被 [ADR0055](0055-question-first-unified-acceptance.md) 取代 |
| [0050](0050-conversation-first-multi-question-workbench.md) | 以对话为主的多问题建模工作台 | Accepted | 部分或全部被 [ADR0055](0055-question-first-unified-acceptance.md)、[ADR0057](0057-wren-guided-modeling-and-published-query-context.md) 取代 |
| [0051](0051-document-first-modeling-entry.md) | 业务文档优先引导与明确上传反馈 | Accepted |  |
| [0052](0052-modeling-preview-repair-feedback.md) | 建模预检失败反馈与对话空间 | 已接受 |  |
| [0053](0053-native-hitl-resolved-call-boundary.md) | 原生 HITL 的已处理调用边界 | 已接受 |  |
| [0054](0054-question-review-evidence-snapshot.md) | 验收依据随验证凭据保存 | Accepted |  |
| [0055](0055-question-first-unified-acceptance.md) | 问题优先入口与统一验收 | Accepted |  |
| [0056](0056-question-asset-coverage-and-review-journey.md) | 问题资产覆盖与建模审阅交互 | Accepted |  |
| [0057](0057-wren-guided-modeling-and-published-query-context.md) | 基于 Wren 的业务方案审阅与已发布问数上下文 | Accepted（用户于 2026-10-08 确认；实现以 specs 047–050 为准） | 部分或全部被 [ADR0058](0058-recommended-questions-and-draft-asset-acceptance.md) 取代 |
| [0058](0058-recommended-questions-and-draft-asset-acceptance.md) | 推荐问题、草稿资产依赖与业务确认边界 | Accepted（用户通过本轮讨论明确要求同步文档） |  |
| [0059](0059-query-correction-and-explicit-model-repair.md) | 查询修正与显式模型修复分离 | Accepted |  |
| [0060](0060-durable-session-history-and-artifact-lifecycle.md) | 持久会话历史、附件与受限沙箱生命周期 | 已接受（已实施；运行验收范围见 spec 052） |  |
| [0060](0060-preflight-before-business-plan-confirmation.md) | 预检先于业务方案确认 | Accepted |  |
| [0061](0061-configurable-history-retention.md) | 可配置的历史会话保留策略 | 已接受（默认关闭） |  |
| [0062](0062-wren-modeling-and-answer-feedback-memory.md) | Wren 建模流程与点赞后查询记忆 | Accepted（已实现并通过构建与自动化验证） |  |
| [0063](0063-sql-only-modeling-and-relevant-example-recall.md) | 统一 Wren SQL 与相关示例召回 | Accepted（用户已授权开发） | 部分或全部被 [ADR0069](0069-wren-native-modeling-and-query-agents.md) 取代 |
| [0064](0064-platform-query-agent-rules.md) | 问数助手统一加载平台运行规则 | Accepted（用户已授权文档和开发） |  |
| [0065](0065-liked-business-query-examples.md) | 点赞后保存成功业务查询样例 | Accepted（用户已授权文档和开发） |  |
| [0066](0066-official-cli-isolated-memory.md) | 知识库示例存储与召回统一委托官方 Wren CLI | Accepted（用户已授权文档和开发） |  |
| [0067](0067-example-feedback-status.md) | 明确展示样例保存与召回结果 | Accepted（用户已授权文档和开发） |  |
| [0068](0068-generic-modeling-agent-with-official-wren.md) | 建模 Agent 采用通用执行能力与官方 Wren | Accepted（2026-10-11 用户确认文档修改与代码开发；实施方案见 spec 057） |  |
| [0069](0069-wren-native-modeling-and-query-agents.md) | 建模与问数统一使用官方 Wren 能力 | Accepted（2026-10-11 用户确认按完整计划开始实施；阶段进度见实施计划和共享记忆） | 部分或全部被 [ADR0081](0081-native-wren-tools-and-answer-evidence.md) 取代 |
| [0070](0070-chat-capacity-and-queuing.md) | 问答并发容量控制与排队机制 | 已接受（已实施） |  |
| [0070](0070-official-mcp-query-receipts-and-autopilot-confirmation.md) | 0070-official-mcp-query-receipts-and-autopilot-confirmation.md | Accepted |  |
| [0071](0071-modeling-session-pacing.md) | 0071-modeling-session-pacing.md | Accepted |  |
| [0072](0072-wren-mysql-limit-compatibility-and-discovery-cache.md) | Wren MySQL 限行兼容与工具发现复用 | Accepted（用户要求优先修复 LIMIT，再减少冗余调用） |  |
| [0073](0073-official-wren-vector-memory.md) | 使用官方 Wren 向量记忆后端 | Accepted |  |
| [0074](0074-official-wren-only-query-tools.md) | 问数 Agent 仅使用官方 Wren 能力 | Accepted |  |
| [0075](0075-sql-qa-management-and-view-path.md) | 语义建模中的 SQL 问答对管理与视图文件路径 | 已接受（2026-10-15） |  |
| [0076](0076-sql-qa-delete-and-folded-frontmatter.md) | SQL 问答对删除与折叠 SQL 兼容 | 已接受（2026-10-15） |  |
| [0077](0077-shared-knowledge-official-wren-integration.md) | 共享权限与官方 Wren 入口集成 | 已接受，2026-10-15。用户确认以 data-agent-multiAgent-Mdl-lyf（32c6d292） |  |
| [0078](0078-platform-capacity-followup-integration.md) | 上传与问答并发后续集成及来源文档边界 | 已接受，用户要求继续合入来源分支昨天两次提交；实现与验证状态见 CURRENT_TASK。 |  |
| [0079](0079-source-history-and-current-documentation.md) | 来源提交覆盖核对与当前文档事实源 | 已接受，本轮仅核对与文档同步，不新增业务实现。 | 部分或全部被 [ADR0080](0080-bounded-sampling-and-wren-context.md) 取代 |
| [0080](0080-bounded-sampling-and-wren-context.md) | 有界采样与官方 Wren 上下文复用 | Accepted |  |
| [0080](0080-single-host-release-and-regression-tests.md) | 单机发布补充与来源回归测试 | 已接受，用户明确授权按核对建议实施。 |  |
| [0081](0081-native-wren-tools-and-answer-evidence.md) | 官方工具直接调用与业务结果证据 | Accepted（2026-10-16 用户确认三项方案并授权实施；实现状态见spec069） |  |
| [0082](0082-mdl-first-sampling-context.md) | 0082-mdl-first-sampling-context.md | Accepted（2026-10-17） |  |
| [0083](0083-time-bounded-analytical-queries.md) | 时间字段模型的聚合与 DISTINCT 必须带时间条件 | 已接受 | 部分或全部被 [ADR0088](0088-explicit-views-and-question-date-gate.md) 取代 |
| [0084](0084-mdl-driven-temporal-boundary.md) | 基于 MDL 字段语义的事实表时间边界 | 已接受 | 部分或全部被 [ADR0088](0088-explicit-views-and-question-date-gate.md) 取代 |
| [0085](0085-separate-cube-modeling-stage.md) | 将 Cube 从基础语义建模中隔离 | 已接受 |  |
| [0086](0086-disable-modeling-probes.md) | 禁用语义建模阶段的自动探测查询 | 已接受 |  |
| [0087](0087-native-tool-display-and-query-observability.md) | 原生工具展示与查询耗时可观测性 | Accepted（2026-10-17 用户要求对照日志整体优化） |  |
| [0088](0088-explicit-views-and-question-date-gate.md) | 显式视图授权、问题日期门禁与逐步计时 | 已接受（2026-10-18，用户确认实施）。 | 部分或全部被 [ADR0089](0089-lightweight-date-gate-and-native-history.md) 取代 |
| [0089](0089-lightweight-date-gate-and-native-history.md) | 轻量日期门禁，复用原生历史与确认 | 已接受，2026-10-18 用户要求精简后确认执行。取代 ADR0088 中独立视图授权记录、日期继承状态及历史资产处 |  |
| [0090](0090-query-latency-cancellation-and-date-resolution.md) | 问数耗时观测、取消释放与日期解析 | Accepted |  |
| [0094](0094-official-enrich-context-and-technical-modeling-confirmation.md) | 官方 enrich-context 与基础技术变更自动确认 | 已接受，2026-10-19 |  |
| [0097](0097-llm-per-table-sql-window.md) | 统一 SQL 逐表时间窗口门禁与文档收敛 | 已接受，2026-10-19。合并并取代 ADR0091、0092、0095、0096 的日期边界方案；按用户明确要求删 |  |
| [0098](0098-post-sampling-fact-window-confirmation.md) | 采样后先确认事实表时间范围，再启动语义建模 | 已接受，2026-10-19。补充ADR0097的采样后交互，数据库配置独立性及SQL门禁不变。实现使用“现有字段说明L |  |
| [0099](0099-runtime-window-policy-and-verifiable-sql-gate.md) | 动态窗口只作运行策略，门禁结果独立留证 | 已接受，2026-10-20。补充ADR0097/0098，并按用户最新确认替代“建模样例日期必须询问用户”的提示限制。 |  |
| [0100](0100-published-query-index-preparation.md) | 发布后提前准备官方问数索引 | 接受 |  |
| [0101](0101-reuse-published-mcp-for-recall-warmup.md) | 在实际查询MCP预热召回并公开准备状态 | 接受 |  |
| [0102](0102-query-date-clarification-and-modeling-samples.md) | 问数日期优先澄清与建模样例约束 | 已接受，2026-10-20。关联 spec088；补充 ADR0097/0099，保留其数据库配置来源、逐表检查及拒绝 | 部分或全部被 [ADR0103](0103-source-tiered-probing-and-row-based-gate-verdict.md) 取代 |
| [0103](0103-source-tiered-probing-and-row-based-gate-verdict.md) | 按表来源分层探查、门禁以逐表明细为准与 CLI 契约对齐 | 已接受，2026-10-20。关联 spec089；补充 ADR0098/0099/0102，替代 ADR0102 中“…”的部分；上传表探查部分已被 ADR0135 取代。 | 0135 |
| [0104](0104-upload-probe-scope-and-sql-side-aggregation.md) | 上传表探查按用途限定、全表验证的唯一性与问数统计在 SQL 中完成 | 已接受，2026-10-20。收窄 ADR0103 的上传表探查范围；其余 ADR0103 决策保持不变。 第 1、2 条已被 ADR0135 取代。 | 0135 |
| [0105](0105-build-state-context-and-ranking-granularity.md) | 建模上下文注入编译状态、CLI 日期输出说明与问数排名粒度 | 已接受，2026-10-20。补充 ADR0104。 |  |
| [0106](0106-modeling-query-cap-cartesian-ban-and-cli-timeout-cleanup.md) | 建模查询单轮硬上限、禁止笛卡尔积、超时进程树清理与屏蔽 Cube 参考 | 已接受，2026-10-20。补充 ADR0104/0105。ADR0104 中"探查只用软约束、不新增计数"的部分由本 |  |
| [0107](0107-basic-modeling-closes-cube-and-view-files.md) | 基础语义建模对 Cube/View 文件既不读也不写，自动建模消息与探查边界一致 | 已接受，2026-10-20。补充 ADR0085/0088/0106。ADR0085、0088 中"已有 Cube/V |  |
| [0108](0108-yaml-write-guard-model-file-layout-and-cli-timing.md) | YAML 写入语法检查、models 目录文件限制、年份规则提级与 wren_cli 分段计时 | 已接受，2026-10-20。补充 ADR0105/0106。 |  |
| [0109](0109-user-confirmed-questions-replace-generated-qa-pairs.md) | 问答对只来自用户确认，基础建模不生成问答 | 已接受，2026-10-20。实施 spec090。补充 ADR0069/0103，取代 MODELING_SCRIPT |  |
| [0110](0110-platform-handles-build-overwrite-and-conditional-date-rules.md) | 自动补编译、允许整文件替换、日期优先规则按受限表条件注入 | 已接受，2026-10-20。补充 ADR0102/0105/0108。 |  |
| [0111](0111-draft-changes-reviewed-before-publish.md) | 建模修改直接进入草稿，发布前统一审阅，取消逐项确认卡 | 已接受，2026-10-21。取代 ADR0031，修改 ADR0069/0094 确认条款。 |  |
| [0112](0112-rule-first-sql-window-gate.md) | SQL 时间门禁规则优先，模型只判断规则无法确定的 SQL | 已接受，2026-10-25。补充 ADR0097/0103：ADR0097 中"检查器仅将原始 SQL 交给无工具 LLM"改为规则优先、模型兜底；登记配置 |  |
| [0113](0113-mysql8-or-doris-sources-and-literal-date-ranges.md) | 外部数据源限定 MySQL 8.0+ 或 Doris，SQL 用 MySQL 8.0 语法与日期常量范围 | 已接受，完整有效；2026-11-02撤销ADR0123并回退5.7放开。 |  |
| [0114](0114-native-query-and-engineering-integration.md) | 单库原生问数与工程能力整合 | 已接受，2026-10-26；组合验收见 spec094 |  |
| [0115](0115-query-web-search-via-deepseek.md) | 问数助手经 DeepSeek 官方搜索 API 联网，移除 harness 默认联网工具 | 已接受，2026-10-26。实施 spec095。自动搜索的授权行为已被 ADR0140 取代。 | 0140 |
| [0116](0116-bi-account-and-public-knowledge.md) | BI账号与公共库 | 已接受 | |
| [0117](0117-single-host-container-runtime.md) | 旧系统单机运行容器 | 66环境已验收；业务验收另行安排 | |
| [0118](0118-source-build-on-deployment-host.md) | GitHub源码交付与服务器容器化构建 | 构建与演练启动完成；入口与业务待验 | |
| [0119](0119-business-terms-in-wren-naming-conventions.md) | 业务术语存入知识库工程的官方 Naming conventions，随草稿发布 | 已接受，2026-10-29。实施 spec100。 |  |
| [0120](0120-retire-knowledge-caveats.md) | 停用 knowledge/caveats/，推断不再写入工程 | 已接受，2026-10-29。修改 ADR0111 第 4 条推断去向。 |  |
| [0121](0121-query-analysis-skills.md) | 问数分析技能以固定脚本执行，参数先确认再取数 | 已接受，2026-10-29。实施 spec102。 |  |
| [0123](0123-mysql57-connection-admission-only.md) | 仅放开MySQL 5.7数据源接入 | 已撤销，2026-11-02；5.7问数WITH失败，恢复ADR0113。 | |

| [0124](0124-synthetic-demo-version-isolation.md) | 通用示例改合成订单并隔离旧库 | 已接受，2026-11-02，部分取代0122。 | |
| [0125](0125-formal-database-and-bi-mirror.md) | 独立正式运行环境与离线BI镜像 | 已接受，待现场 | 0126局部补充 |
| [0126](0126-bi-basic-fields-and-project-sync.md) | BI39列基础投影与既有项目索引同步 | 已接受，2026-11-03，现场待验 | |
| [0127](0127-bi-sync-observation-and-retirement.md) | 同步观测与停用不进入Web执行面 | 已接受，2026-11-03，补充0125/0126 | |
| [0128](0128-conversational-semantic-assets.md) | 数据开发通过对话建设语义资产，核查和问题验证后才能发布 | 已接受，2026-11-01。实施 spec111。第 2 条已被 0129 取代。 |  |
| [0129](0129-asset-kind-by-purpose-with-default-use-rule.md) | 语义资产按用途选型，并配官方默认使用规则 | 已接受，2026-11-02。调整 spec111 P1。第 1 条已被 ADR0131 取代。 | 0131 |
| [0130](0130-question-review-on-context-change-and-asset-verified-questions.md) | 口径变更后按依赖复核问答，资产验证通过的问题可存为问答 | 已接受，2026-11-03。实施 spec112。 |  |
| [0131](0131-single-modeling-conversation-and-official-asset-sinks.md) | 建模对话作为唯一说需求的入口，资产按官方去处选型 | 已接受，2026-11-03。实施 spec113；取代 ADR0129 第 1 条。 |  |
| [0132](0132-query-coach.md) | 问数教练：用常用问题驱动语义建设，提议只在这里产生 | 已接受，2026-11-03。实施 spec114 一期；取代 ADR0131 第 2 条与 ADR0128 第 5 条的执行验证。第 1、4 条提议查询模板已被 ADR0133 取代。 | 0133 |
| [0133](0133-query-optimization-proposes-no-views.md) | 问数优化不提议查询模板，公共视图改从全部已确认问答中提炼 | 已接受，2026-11-03。调整 spec114 第 8 节；取代 ADR0132 提议查询模板部分。 |  |
| [0134](0134-bundled-onboarding-sample-files.md) | 新手引导示例随应用发布 | 已接受，2026-11-04；取代 ADR0124 的上传素材与分发约定。 | |
| [0135](0135-modeling-queries-no-table-data.md) | 建模不查询任何表的数据，上传表的日期范围在上传时统计 | 已接受，2026-11-04。取代 ADR0103 上传表探查、ADR0104 第 1、2 条。 | |
| [0136](0136-active-session-renewal.md) | DataAgent 用户活动续期 | 已被 ADR0137 取代。 | 0137 |
| [0137](0137-fixed-login-token-lifetime.md) | DataAgent 登录凭证固定 24 小时 | 已接受，2026-11-05。到期重新认证。 | |
| [0138](0138-metrics-as-cubes-and-wren-0-17.md) | 升级 Wren 0.17.1，指标由 Cube 承担，取值与同义词写入 MDL | 提议，暂缓（2026-11-05 用户决定先不做）。实施 spec118；接受后取代 ADR0106、ADR0107 中资产轮次的 Cube 部分。 |  |
| [0140](0140-per-turn-web-search.md) | 问数联网由用户逐轮授权 | 已接受，2026-11-06。实施 spec120，取代 ADR0115 的自动搜索授权行为。 | |
| [0141](0141-admin-conversation-history-read-access.md) | 管理员通过独立接口查阅用户对话正文 | 已接受，2026-11-06。对应 spec121。 | |

| [0146](0146-shared-datasource-and-kb-bindings.md) | 数据源成员授权与知识库绑定分离；创建人和全局管理员同等治理 | 已接受，2026-11-13。对应spec135；密码段由0147取代。 | |
| [0147](0147-keep-datasource-password-storage.md) | 保留数据源密码存储方式；共享升级不转换密码、不新增密钥 | 已接受，2026-11-13。取代ADR0146密码段。 | |

| [0148](0148-admin-readonly-conversation-visuals.md) | 管理员只读会话回看：知识库、反馈与已保存图表图片 | 已接受，2026-11-13；取代0141仅正文限制 | |
| [0152](0152-configurable-table-sync-boundary.md) | 管理员单表同步的执行与权限边界 | 已接受，2026-11-18；对应 spec148 | 0160 部分取代 |
| [0153](0153-table-sync-ui-connection-settings.md) | 管理员在页面填写表同步连接 | 已接受，2026-11-18；部分取代 ADR0152 | |
| [0154](0154-table-sync-manual-ddl.md) | 表同步 DDL 由 BI 数据开发执行 | 已接受，2026-11-18；部分取代 ADR0152、ADR0153 | |
| [0155](0155-caliber-assets-view-plus-cube.md) | 文档口径以 View + Cube 作为可核查口径资产，问数优先 query_cube；多表时以每表口径清单为唯一事实源 | 已接受，2026-11-24；实施 spec149（P0 实施中），P1 实施后取代 ADR0107 资产轮次 cubes/ 部分并收窄实施 ADR0138 第 2 条；扩展 ADR0072 补丁至 0.18.0 | |
| [0156](0156-caliber-knowledge-base-mode.md) | 知识库分普通与口径两种模式；口径知识库只经 Cube 问数，一个结果只来自一行 | 已接受，2026-11-25；实施 spec149 P7（P7-1 本地完成），实施后部分取代 ADR0155 第 15、18–21 条 | |
| [0157](0157-knowledge-base-presentation.md) | 示例分类和问数置顶属于知识库展示元数据 | 已接受，2026-11-30；实施 spec154 | |
| [0158](0158-caliber-hard-constraints-and-wren-rules.md) | 口径知识库按“硬约束进清单、软知识进 Wren 规则”分工；放开规则写入并加护栏 | 已接受，2026-12-03；部分被 ADR0164、ADR0165、ADR0171 取代 | 部分取代 ADR0156 |
| [0159](0159-caliber-deterministic-computation-in-generated-views.md) | 口径知识库确定性计算下沉到生成的视图；口径验证经 EXPLAIN 评估后试算 | 已接受，2026-12-06；实施 spec159；部分取代 ADR0156、ADR0132、ADR0135 | |
| [0160](0160-table-sync-target-naming.md) | 同步目标表默认沿用源表名 | 已接受，2026-12-06；对应 spec148 | 部分取代 ADR0152 |
| [0161](0161-caliber-kb-detail-tables-and-single-federated-source.md) | 口径知识库按表区分口径表与明细表；多库经数据库联邦归为一个连接 | 已接受，2026-12-08；实施 spec160；部分被 ADR0185 取代 | 部分取代 ADR0156 |
| [0162](0162-iam-group-knowledge-access.md) | 分析主题复用分析云 IAM 群组授权 | 已接受，2026-12-10，实施 spec161 | 部分被 ADR0183 取代 |
| [0163](0163-caliber-default-period-in-query.md) | 汇总指标问数在本次查询补齐默认账期 | 已接受，2026-12-10，补充 spec160 | 细化 ADR0155 第 4 条 |
| [0164](0164-caliber-value-dictionary.md) | 口径问数的维度取值字典与平台取值探查 | 已接受，2026-12-12，实施 spec163 A3；部分被 ADR0165、ADR0167 取代 | 部分取代 ADR0158、ADR0135 |
| [0165](0165-caliber-and-dimensions-configured-on-page.md) | 口径与维度只在口径页由人配置，取值只来自采样 | 已接受，2026-12-12，实施 spec163 A4；部分被 ADR0167 取代 | 部分取代 ADR0164、ADR0158、ADR0156 |
| [0166](0166-caliber-assessment-cause-inference.md) | 考核指标原因与建议允许推断并注明 | 已接受，2026-12-13 | 部分取代 ADR0159 |
| [0167](0167-dimension-sampling-by-column-and-hierarchy-combinations.md) | 维度逐列单日采样，上下级取值来自层级组合表 | 已接受，2026-12-13，实施 spec164；部分被 ADR0168 取代 | 部分取代 ADR0164、ADR0165 |
| [0168](0168-question-words-located-in-existing-rows.md) | 汇总表问数按用户原话定位现有的一行 | 已接受，2026-12-15，实施 spec165；部分被 ADR0170、ADR0172 取代；部分被 ADR0185 取代 | 部分取代 ADR0163、ADR0165、ADR0167 |
| [0169](0169-session-saved-queries.md) | 个人常用查询独立保存 | 已接受，2026-12-15 | spec167 |
| [0170](0170-trust-model-choice-of-listed-name.md) | 用户的词与清单名称字面不同时采用模型的对应并写明 | 已接受，2026-12-17 | 部分取代 ADR0168 |
| [0171](0171-layered-query-context-for-caliber-kb.md) | 口径问数知识库的问数上下文改为稳定前缀、目录常驻、细节按需 | 已接受，2026-12-17；实施 spec168 | 部分取代 ADR0158 |
| [0172](0172-model-plan-grounded-query.md) | 问数入参由模型出结构化计划、检索给候选、平台核对落地 | 已接受，2026-12-18；实施 spec169；部分被 ADR0173 取代 | 部分取代 ADR0168 |
| [0173](0173-fact-only-checks-and-platform-citations.md) | 问数核对只核事实，答案来源由平台标注 | 已接受，2026-12-18；实施 spec170 | 部分取代 ADR0172 |
| [0174](0174-platform-analysis-operators.md) | 同比、环比、占比、归因由平台算子组合受控查询完成 | 已被 ADR0175 取代（提议未实施） | — |
| [0175](0175-metric-ontology-architecture.md) | 口径问数改为指标本体驱动：模型给意图与计划，本体核对、编译、计算并溯源 | 已被 ADR0176 取代（提议未实施） | 取代 ADR0174 |
| [0176](0176-free-query-with-fact-checks-and-evals.md) | 自由问数采用“语义层 + 事实检查 + 评测闭环”，不自造封闭步骤语言 | 提议，2026-12-18；spec171 | 取代 ADR0175 |
| [0185](0185-table-type-decided-by-data.md) | 汇总与明细混合的表由平台读数据判断，一律走维度组合表 | 已接受，2026-12-26；实施 spec180 | 部分取代 ADR0161、ADR0168 |
| [0186](0186-one-default-date-and-published-values.md) | 没说日期时全平台一条规则，普通知识库的维度取值由平台采样发布 | 已接受，2026-12-26；实施 spec181 | 部分取代 ADR0163 |
