# 功能需求（spec）索引

spec 是一页纸的需求与验收标准，写代码之前先写（模板：[000-template.md](000-template.md)）。

- **进行中**：放在本目录顶层，实施完成并经真实验收后移入 `done/`。
- **done/**：已实施、已被后续 spec/ADR 取代或已关闭的历史 spec，状态列取自文件本身的记录。
- 架构取舍写 ADR（[../adr/README.md](../adr/README.md)），当前行为以 [ARCHITECTURE_zh.md](../../ARCHITECTURE_zh.md) 为准。

## 进行中

- [187 从自助报表的“新建仪表盘”进入 AI 生成](187-selfreport-ai-entry.md) · 首版已上线（2027-01-02），标题和指标趋势图的修正待重新发布，待普通账号和真实入口验收：不新做页面，沿用创作页；补齐登录后回到创作页、过期不丢草稿、保存后回到列表；“选数据集（最多 5 个，维度和指标都是中文的才能选）→ 自动生成或对话说方案 → 大纲 → 出图”的流程不变，问几件事就画几张图；选中一张图后的 27 个控件改成图上四个按钮和一句可点的话，并新增单张图换颜色；再缩短等待。
- [185 问数长消息、数据出处与部分完成提示](185-query-completion-and-sources.md) · 已确认，本地实施与验收。

- [184 在 MobileWork 里问分析主题](184-mobilework-connect.md) · 首版已上线，技能下载和自动复制令牌待重新发布（ADR0187）：用户在“更多 → 接入 MobileWork”页面取地址、令牌和技能包，填进 MobileWork 就能问数；令牌只能问数、30 天有效、可续期和撤销，登录令牌仍为 24 小时。

- [183 看板局部修改与模型思考控制](183-dashboard-edit-and-model-controls.md) · 已确认，待 66 环境验收。

- [182 组合指标](182-composite-metrics.md) · 草稿，未确认：几张表的数相加减（如价值用户）由平台计算；等爱看的表接入。
- [181 默认日期、提示词与普通库取值](181-query-defaults-prompts-and-values.md) · 进行中（ADR0186）：没说日期时日表查前日、月表查上月；空账期不再误报；普通知识库取值由平台采样发布；提示词按需给；指南落地。
- [180 按数据判断表类型](180-detect-mixed-summary-tables.md) · 进行中，本地已实现（ADR0185），测试知识库真实问数已通过，待用户验收：同一列既有汇总值又有明细的表一律走维度组合表，由平台探测，不再逐张判断。
- [179 建仪表盘的交互改版](179-dataease-creation-flow.md) · 第一步已实现：不再对整个数据集计数；选数据页按名称搜索、支持拼音；左侧面板以图表清单为主；发布前确认名称和目录，发布后给出结果卡片。第二步（英文字段显示中文叫法，AI 推测的由人确认）未开始，要建表，动手前先写 ADR。
- [178 指标趋势图：默认大纲的第一屏](178-dataease-indicator-trend.md) · 已实现，线上验收通过，待普通账号测试：有日期的数据集默认推荐带当前值、对比和走势的指标趋势图，可用对话修改；数据集里已定义好的指标优先使用。
- [177 仪表盘读数能力，以及让用户知道能怎么问](177-dataease-reading-aids-and-asking.md) · 已由用户确认并实现，线上验收记录见[测试报告](../test-reports/20261224-dataease-dashboard-no-reference.md)：坐标轴范围、最高最低点、平均线、目标线、双轴，全部用原生配置并由平台检查会误导的设置；一份能力清单同时用于提示词、推荐说法、“能怎么说”清单、拒绝说明和评测题；附对话能做到什么地步的全景和分期。
- [176 先定大纲，再生成 DataEase 仪表盘](176-dataease-outline-first-dashboard.md) · P1、P2、P3 均已实现（ADR0184），待普通账号验收和固定题集评测：选数据集后先出可编辑的大纲和真实数据预览，用户点击后才生成；支持一键生成和逐个数据集来做；只有带日期字段的数据集能关联日期筛选；生成后可改单图筛选、环比、按周按季、拆分、外观和版式，撤销记录存库。含可点击原型。
- [175 正式环境版本发布](175-version-release.md) · 网页发布与 SSH 互斥，自动回收受管产物。
- [174 分析主题访问量排序](174-topic-chat-count.md)
- [173 仪表盘模型同步与草稿维护](173-dashboard-maintenance.md)
- [172 答案带出相关报表](172-answer-related-reports.md) · 进行中，本地已实现，待发布后验收：每张原始表配一个报表名称和 ID，平台按实际读取的表带出报表并可点击打开；考核按口径定位到来源表；范围为现有 13 张表，不含新表。
- [171 自由问数与智能分析](171-metric-ontology.md) · 进行中，P0～P3 已实现（ADR0176，分支 feature/metric-ontology）：取数受控、计算放开、评测闭环；模型自由写 Wren 查询，平台只核事实并给可执行反馈，计算在结果上写标准 SQL（内嵌 DuckDB），数字引用到执行结果；P0 评测基线、P1 组合表检查器、P2 计算与分析、P3 分析思路与反馈闭环、P4 本体增强、P5 普通表与考核。
- [170 问数答案角标溯源](170-answer-provenance.md) · 进行中（ADR0173）：回执记录逐词对应与来源类型；答案数字由平台对到查询单元格并加角标，点击逐层查看数据行、口径、条件来源与出处（只读）；平台核对收缩为事实核对与未交代词只拦一次；名称目录把省份等交叉列单独存储并缓存名称表；不说日期时日表从前天、月表从上月逐期点查；附带查询各有回执，数字角标分查询、换算、计算三类。
- [169 问数入参改为模型出计划、检索给候选、平台核对](169-model-plan-grounded-query.md) · 进行中，最小路径已实现、待真实问数验收（ADR0172）：模型按子问题写结构化计划，分析意图单列；resolve_mentions 给带证据的取值与列名候选；平台核对原值并定位现有一行，逐词通读降为提示；占比、差值、趋势、异常由平台计算；数字核对覆盖整轮；双模式开关，用回归集决定是否切换。

- [168 问数上下文分层与按需加载](168-layered-query-context.md) · 已确认，本地实施完成（ADR0171）：口径问数知识库的问数上下文改为稳定前缀（规则包 + 表目录）、表卡片按需读取（open_table）、名称检索（find_names）、易变尾部；不再注入 wren://mdl 原文与 get_instructions，召回由平台做；设字数预算测试与问数回归集。

- [167 历史会话与常用查询](167-session-history.md) · 已确认，实施中。

- [166 由 agent 自己理解问题和选表](166-question-to-table-selection.md) · 方向已确认，实施中：全部表的资料进提示词，去掉平台提前指定表的提示，接受合理的时间与并列写法；防错核对不变。

- [165 按用户原话定位现有的一行数](165-question-words-to-existing-row.md) · 已确认（ADR0168），P0 完成，P1 会员表已接入并在测试库验证，未推广：模型只提取用户原词，平台核对每个词的依据，并在现有维度组合中取条件最少的一行；同名多处由人确认默认，有词没着落时不给数；与已放弃的 spec163 A 的区别写在文中。

- [164 维度单日采样与层级组合表](164-dimension-sampling-and-hierarchy-snapshot.md) · 草稿：维度页逐列点击采样，只查前天一天；人选上级维度后平台采出层级组合（只取层级列 DISTINCT）；问数统一为“上级具体、本级按要求、下级汇总”，同名取值按最高一级；归因逐级下钻、每层用 run_python 排序、同名下级停止、不跨维度；页面去掉上级取值列，新增层级树。

- [163 口径问数准确率提升](163-caliber-query-accuracy.md) · 草稿：A、A2（数据驱动维度组合）经会员表试点后放弃；A3 沿用口径 = 维度取值组合，补取值字典、维度取值按 7 天探查（每列最多 500 个，时间、明细、地域列不探查）、问数取值理解（按维度分组排除汇总值、上下级联动、别名门禁提示），一期已实现（ADR0164）；A4 改为口径与维度只在“口径与维度”页由人配置、取值只来自采样、助手只起草表说明与指标，P0 已实现（ADR0165），真实模型验收未做；另含选表冲突发布检查、分析配方、问题集回归。

- [162 以 PDF 为样板生成分析报告](162-pdf-template-analysis-report.md) · 草稿：需求方已确认 PDF 或 Word 作模板、换本期数据生成新报告；P0 先在问数对话中把模板放进提示词，P1 再做报告资产，PDF 只作结构与要求参考，数字只来自受检数据块，导出 PDF，下一期按新账期重生成。

- [161 分析云 IAM 群组授权](161-iam-group-knowledge-access.md) · 资源群组手动及每日同步，正式环境待验收（ADR0162、ADR0183）。

- [160 口径知识库支持明细表](160-content-play-detail-in-caliber-kb.md)：Doris 挂载平台 MySQL 归为一个连接；口径知识库按表区分口径表与明细表，明细表由人在文档中声明、口径轮照抄文档起草明细声明、平台生成查询入口视图并只对入口放开受检的 `run_sql`；活跃下降后在同一主题下钻到内容播放。已确认，本地实现完成，Doris 环境与真实 LLM 未验收（ADR0161）。

- [159 口径考核视图](159-caliber-assessment-views.md)：按账期分段条件、单位换算、跨期聚合、目标比较与达标判断下沉到生成的视图，新增考核结果 Cube；口径验证经 EXPLAIN 评估后试算真实数据。已确认；P0 的 MySQL 部分、P1（清单字段、分段条件与换算、考核结果视图与 Cube、门禁与提示）、P3（考核文档模板、样例文档、起草规则与照抄校验，按新文档重建验收库）已完成，Doris 待环境，P2、P4 未开始（ADR0159）。

- [158 对话纠错闭环](158-query-trust-and-history-review-signals.md)：口径改动进入“AI 建模结果”并展示生成的 Cube 变化；回答口径卡与数字溯源（含单位换算错误）。A、C 已实施，待真实验收。

- [155 问数场景引导卡片、建模对话入口外露与口径对话协同](155-query-handoff-and-caliber-chat-polish.md)：大屏需求分流预填创建、口径/规则问题按权限引导、知识库顶栏与问数侧栏外露建模对话、口径维度说明/常见说法及自由对话改口径；本地实现与全链路实测通过，待用户体验。

- [154 示例知识库与问数选库](154-knowledge-base-examples-and-chat-pin.md)：内置示例导入识别、管理员发现过滤、新对话优先选择有权查询的置顶库，再按更新时间选库。

- [149 多表口径资产](149-caliber-views-and-cubes.md)：每表一份口径清单（使用场景 + 口径表）为唯一事实源，生成 View + Cube；问数按场景选表、按口径 query_cube；文档多份增量上传、对话、表格三入口只改草稿，统一在口径页核查确认，行级来源与冲突由人选择。已确认；P0（Wren 0.18、列校验、Cube 成员命名）与 P1（口径清单、口径轮次、文档声明、取值检查、口径页签）、P2（逐行核查、问题验证、按表发布、手写 Cube 不发布、规则重复警告）、P4（选表规则文件、query_cube 口径名与不可相加门禁；时间维度门禁未做）本地完成，P3 未开始；P7（知识库分普通与口径两种模式、口径知识库一个结果只来自一行，ADR0156）提议待确认。
- [152 建模专用导航与关系图对象目录](152-modeling-workspace-navigation.md)
- [153 口径页分步工作台](153-caliber-review-workbench.md)：口径页拆为总览、逐条核对、问题验证与发布检查抽屉，验证不执行查询；已确认，P1（前端拆页、发布检查抽屉、草稿栏口径阻断）与 P1.5（核对页表单编辑口径行）本地完成待体验，P2 未开始。
- [156 口径知识库问题路由](156-caliber-question-routes.md)（原编号 155，与分支 spec155 撞号后改号）：口径清单新增 `scenario.routes`，文档与建模对话都可补充“问××时查哪张表、展示哪些指标”，选表规则只管“查哪张表”，按“问题路由、总表、通用规则”重新生成，表内细节留在 Cube，表间路由冲突阻断发布。已确认，本地实现完成，待真实验收。
- [157 口径知识库放开 Wren 规则写入](157-caliber-kb-wren-rules.md)：ADR0158 第一步。口径库可写 `knowledge/rules/` 与 `glossary/` 承载软知识；规则写取数条件被拒绝，引用不存在的名称作提示；对话与答复轮按“改取哪一行数改清单、其余写规则”分流。已确认，本地实现并通过本机真实验收。

- [149 对话建模与模型工作台](149-modeling-conversation-workspace.md)：对话式准备、建模和工作台切换，待产品验收。
- [150 问数优化与建模对话联动](150-query-coach-conversation.md)：单题范围、逐题工作台和并排核对，待真实知识库体验。
- [151 问数优化、公共视图与资料工作台](151-modeling-workbench-layout.md)：按已确认的交互设计实施。

- [148 管理员表同步](148-configurable-table-sync.md)：单表配置、日期试查、日／月回填、定时同步、补跑和运行观测。首版开发，待正式环境试运行。

- [147 看板草稿检查与发布状态](147-dashboard-draft-check.md)：修改后自动检查最终版本，历史草稿可手动补检，工作台显示检查、预览及发布条件。待真实知识库体验。

- [146 看板生成任务恢复](146-dashboard-generation-recovery.md)：本地实现与隔离验证完成；服务端持有原生执行订阅，补内部消息/卡片信息/CORS修复，待真实知识库体验。

- [145 对话看板可靠性第一版](145-dashboard-conversation-reliability.md)：本地实施与隔离验证完成，查询队列/面板自检/有界修复/撤销，待真实知识库体验。

- [144 仪表盘基本信息与列表管理](144-dashboard-library-management.md)：本地实现及验证完成，名称/描述、状态排序/视图及可搜索选库创建表单，待用户体验。

- [143 管理员会话历史按助手分类](143-admin-history-assistant-types.md)：本地实现与隔离验证完成，本批授权提交整合，待线上体验。

- [137 对话中的只读知识库浏览](137-chat-knowledge-browser.md)：代码与本地浏览验收完成，已授权提交/push/合入主线；复用QUERY与预览接口，无DDL，待66现场验收。

- [136 管理员只读对话回看](136-admin-conversation-replay.md)：代码与本地真实问答验收完成，本批授权推送并合入主线；无DDL，待66现场验收。

- [135 共享数据源与连接治理](135-shared-datasource-access.md)：本地实现与隔离验证完成；用户授权提交/推送/合入develop-2.0，待用户执行平台SQL及66部署验收。
- [142 零售旗舰仪表盘样板间](142-retail-dashboard-showroom.md)：合成数据、视觉概念、建库建模、真实生成修改发布及浏览器核验完成，待体验。

- [141 对话生成GenBI仪表盘](141-conversational-genbi-dashboards.md)：整张生成、内部live预览、对话修改与管理者发布，已完成本地实现及真实Agent/浏览器验收，待用户试用。

- [139 建模准备与字段整理设计落地](139-modeling-setup-design-p1.md)：用户指定p1 HTML；四屏、聚焦步骤、说明失焦保存及内嵌时间配置，本地实现与UI夹具验收完成，真实后端待复核。

- [138 撤回重复回答入口](138-remove-redundant-answer-actions.md)：用户复核后撤回spec134的查询记录与问题回填；保留完整回执缓存修正，相关回归与前端构建通过，本地未提交。

- [134 问答查询记录与失败后问题修改](134-answer-query-records-and-recovery.md)：展示方案已被spec138取代，原验收留作历史记录。


- [132 构建校验执行与发布协调分离](132-mdl-build-checks-extraction.md)：本地抽取及完整后端1100项（21条件跳过）通过；独立检查组件与边界门禁，保留锁/状态/快照写入，远端待后续。

截至spec131的本地成果已统一纳入[架构治理检查点](../test-reports/20261112-architecture-checkpoint.md)，当前完整验证通过；首次远端CI、真实环境/服务验收尚待后续。各spec中的阶段记录保留当时状态。

- [131 发布服务只读预览职责抽取](131-mdl-read-projection-extraction.md)：本地抽取完成，重点83项/干净单元1029项及旧JSON兼容通过，HTTP与发布写链路保留；首次远端CI待后续。

- [130 模块依赖契约与首批反向依赖消减](130-architecture-dependency-contracts.md)：本地实现与重点/单元/架构验证通过；生产字节码门禁、9组计时反向依赖消减与调用边界清单，首次远端CI待推送。

- [129 测试分层、上下文提速与旧链路清理](129-test-lanes-and-legacy-cleanup.md)：本地实现及clean verify通过；日常选测/完整门禁、两个JPA切片和无调用链路清理，首次远端CI待推送。

- [128 架构优化第一阶段：独立应用CI与集成测试恢复](128-architecture-phase1-ci-and-integration-tests.md)：本地实施、clean verify及Java17回归通过，首次GitHub触发待推送后验收；见[报告](../test-reports/20261112-architecture-phase1-ci-and-tests.md)。

- [127 资料同步草稿与双同步任务观测](127-metadata-draft-and-bi-task-observation.md)：已授权本地实施，待用户运行验收；不提交、push或部署。

- [126 全局管理员与帮助引导设计落地](126-admin-and-help-ios-design.md)：指定HTML已落地，本地构建/回归及隔离浏览器验证通过，待用户试用。

- [125 知识库详情与用户对话历史设计落地](125-knowledge-details-and-history-design.md)：用户已确认 HTML，本地实施及隔离验证完成，待重启后试用。

- [124 建模布局、问数联想与规则阅读](124-modeling-focus-and-query-suggestions.md)：已确认，待交互验收。

- [123 BI多源六表同步扩展](123-bi-multisource-extension.md)：本地实施和隔离验证完成，待66现场验收。

- [122 在页面维护全局管理员](122-global-administrator-management.md)：已确认，待现场验收。
- [121 管理员按用户查看对话历史](121-admin-conversation-history.md)：已确认，待现场验收。

- [120 新对话默认选库与联网开关](120-chat-entry-options.md)：已确认实施，待试用验收。

- [119 BI两对象表字段扩展](119-bi-asset-field-expansion.md)：已授权，已有同步任务显式迁移，待66现场验收。

- [115 正式环境日常发布一条命令](115-one-command-formal-deployment.md)：已授权并完成本地实现/隔离验证；待66首次现场验收。

- [110 管理员BI同步状态与服务器停用](110-bi-sync-status-and-pause.md)：已授权只读页面及服务器暂停/恢复/移除任务，待现场验收。
- [109 正式两库与BI七表镜像](109-formal-database-and-bi-mirror.md)：39列基础投影/既有项目索引分段已本地验证，待66执行验收。

| 编号 | 标题 | 状态 |
|---|---|---|
| [090](090-user-confirmed-modeling-questions.md) | spec090：基础建模不生成问答对，用户问题逐题确认后保存 | 已实施并验收；交互由 spec091 调整 |
| [091](091-modeling-interaction-flow.md) | spec091：建模全流程交互重设计（推荐问题预填、问题直接确认、流程连贯） | 已实施，待真实验收 |
| [092](092-draft-and-review-modeling-workflow.md) | spec092：建模改为"草稿 + 发布前审阅"，多业务文档，入口与增量建模 | 已实施，待真实验收 |
| [093](093-field-screening-before-modeling.md) | spec093：建模前字段整理（筛选纳入字段、补充说明） | 已实施，待真实验收 |
| [095](095-web-search-for-query.md) | spec095：问数助手联网搜索（DeepSeek 官方搜索 API） | 搜索接入沿用，授权交互由 spec120 调整 |
| [098](098-single-host-container-runtime.md) | 旧系统单机容器运行环境 | 66环境阶段已验收；业务发布验收另行安排 |
| [099](099-source-build-deployment.md) | 服务器拉取源码并构建应用镜像 | 已选型；连通性检查与设计阶段，待实施 |
| [100](100-business-terms-in-wren-naming-conventions.md) | spec100：业务术语改为知识库工程内的官方 Naming conventions | 已实施，待真实验收 |
| [101](101-query-data-files-and-visualization-tiers.md) | spec101：问数结果文件通道与可视化分层 | 已实施，待真实验收 |
| [102](102-query-analysis-skills.md) | spec102：问数分析技能（归因、异常检测、预测） | 已实施，待真实验收 |
| [103](103-recommended-question-prefill.md) | spec103：推荐问题按日期规则生成，并在问数页首次回填 | 已实施，待真实验收 |

| [104](104-new-user-onboarding.md) | 新手引导：入门清单、起步问题、帮助与一次性提示 | 已实施，整合验收中 |
| [105](105-guided-tour-and-demo-data.md) | 页面逐步指引与内置示例数据 | 已实施，待真实验收 |
| [106](106-semantic-modeling-workspace.md) | 语义建模工作台（模型、关系分开与新关系图） | 已实施，待真实验收 |
| [107](107-mysql57-external-source-compatibility.md) | 仅放开MySQL 5.7数据源接入并实测流程 | 已撤销并回退；WITH不兼容证据保留，完整兼容仅后续候选 |

| [108](108-synthetic-onboarding-demo.md) | 新手引导改用虚构订单与客户 | 已确认，实施中 |
| [111](111-conversational-semantic-assets.md) | 对话建设语义资产（View、ref_sql、Cube），核查和问题验证后发布 | P0、P1 已验收，后续分期进行中 |
| [112](112-question-review-on-context-change.md) | 口径变更后问答复核，资产验证通过的问题存为问答 | 已实施，验收见 test-reports/20261103-spec112-acceptance.md |
| [113](113-single-entry-asset-proposals.md) | 建模对话统一说需求，资产先提议后起草，按官方去处选型 | 已实施，验收见 test-reports/20261103-spec113-pre-tests.md |
| [114](114-query-coach.md) | 问数教练：列出常用问题，助手分析缺口并提议，批准后起草和核对 | 一期已实施，验收见 test-reports/20261103-spec114-phase1-acceptance.md；第 8 节问数优化交互调整已实施（20261103-spec114-section8-acceptance.md）；二期待做 |
| [117](117-semantic-model-workbench.md) | 语义模型工作台：关系图、字段三分类、结构化规则、页面直接修改 | 主体已实现，浏览器验收进行中，见 test-reports/20261105-spec117-semantic-workbench.md |
| [118](118-wren-semantic-strengthening.md) | 让 Wren 承担语义：升级 0.17.1、指标（Cube）、取值与同义词、基准评测 | 暂缓（草案保留） |

## 已完成或已关闭（done/）

| 编号 | 标题 | 文件中记录的状态 |
|---|---|---|
| [140](done/140-modeling-optimization-pages.md) | 建模各页布局、资料阅读、工程快照与共享AI图标优化 | 本阶段UI优化完成，用户确认收尾并授权本地提交；真实服务只读与隔离夹具验证，未跑真实LLM/写入/发布全链路 |
| [001](done/001-join-first-and-batch-prepare.md) | spec 001: 跨表查询 JOIN 优先 + prepare_data_context 批量取表 | — |
| [002](done/002-anti-probe-and-count-consistency.md) | spec 002: 禁「摸底查询」硬门上移 + 回答计数一致性自检 | — |
| [003](done/003-subagent-orchestration-off-by-default.md) | spec 003: 子代理编排默认关闭（`dataagent.agent.subagents-enabled`） | — |
| [004](done/004-llm-log-readable-transcript.md) | spec 004: `LLM.log` 人工可读转录（只含 role / type / text） | — |
| [005](done/005-session-isolation-and-batch-delete.md) | spec 005: 会话隔离与批量删除 | — |
| [006](done/006-security-and-stability-fixes.md) | spec 006: 安全修复与稳定性增强 | — |
| [007](done/007-tc-landing-page-and-semantic-config.md) | spec 007: TC 式落地页与语义配置页 | — |
| [008](done/008-sandbox-session-isolation.md) | spec 008: 沙箱会话目录隔离 | — |
| [009](done/009-scheduled-tasks-ui-and-crud.md) | spec 009: 例行任务（Scheduled Tasks） | — |
| [010](done/010-cube-distinct-count-measure.md) | spec 010: Cube 度量支持去重计数（DISTINCT_COUNT） | — |
| [010](done/010-semantic-modeling-and-wren-publish.md) | spec 010: 语义建模与 WrenAI 发布流（Semantic Modeling & Wren Publish） | — |
| [011](done/011-retrieve-evidence-simple-rag.md) | spec 011: retrieve_evidence 应用层关键词召回（简单 RAG） | 已实施（2026-09-29；实施先于文档，当日由 LLM.log 分析驱动，架构取舍见 ADR 0 |
| [011](done/011-semantic-enrich-and-views.md) | 011 — 语义增强对话化：文档/对话口径落库（enrich-context 平台化）与业务视图 | 待确认 |
| [012](done/012-skill-wren-routing-branch.md) | spec 012: 技能文档补齐 wren 通道分流分支 | 已实施（2026-09-29 修补；实施先于文档）。 |
| [013](done/013-conversational-mdl-modeling.md) | spec 013: 对话式语义建模与 MDL 只读可视化 | 已批准（ADR 0024），待实施。合并自「对话式建模 M1-M3 评估」与「cube 建模增强 |
| [014](done/014-doc-enhance-term-proposals.md) | spec 014: 文档驱动语义差异分析与多类型提案 | 已实施（2026-10-02） |
| [015](done/015-wren-only-auto-baseline-and-readable-modeling-ui.md) | spec 015: Wren 单通道、基础 MDL 自动发布与建模页业务化展示 | 已实施（2026-10-02） |
| [016](done/016-wren-query-result-file-handoff.md) | spec 016: Wren 查询结果到 Python 的文件级数据交接 | — |
| [017](done/017-modeling-hitl-and-query-routing.md) | spec 017: 建模 HITL 与问数路由优化 | — |
| [018](done/018-view-dialect-gate-and-guard-escape.md) | spec 018: 视图方言门禁、发布试跑与守卫逃生门 | — |
| [019](done/019-yaml-first-semantic-modeling.md) | spec 019: 语义建模 YAML-first 全量官方化 | — |
| [020](done/020-view-schema-discovery.md) | spec 020: 视图 schema 发现对齐（prompt 注入 statement + describe 错路由引导） | 已实施（2026-10-04）。诊断实证见 2026-10-04 LLM.log（知识库 8addb |
| [021](done/021-modeling-task-row-ui.md) | spec 021: 建模对话任务行化（Claude Code 式过程呈现） | 已实施（2026-10-04）。用户需求：语义建模过程参考 Qoder / Claude Code— |
| [022](done/022-wren-official-skills-mount.md) | spec 022: 建模知识上移 wren 官方 skills——原生技能仓库挂载与 MODELING_SCRIPT 协议层瘦身 | — |
| [023](done/023-write-gate-dry-plan.md) | 023 - write_file 预检追加全工程 dry-plan 门（specs/022 后续） | — |
| [024](done/024-batch-relation-confirm.md) | specs/024 — 关系决策批量多选确认（decide_relations） | — |
| [025](done/025-official-align-purge-routing-gates.md) | specs/025 — 问数/建模全面对齐 wren 官方形态，撤自研路由门 | — |
| [026](done/026-term-scope-binding.md) | specs/026 — 业务术语绑定知识库（撤全局共享） | 已确认（用户拍板「术语也是和知识库绑定，不全局共享」，推翻 specs/011 时的「方案 A 全局 |
| [027](done/027-modeling-page-tabs-chat.md) | specs/027 — 语义建模页信息架构重组：完善度标示 + 资产分 tab + 对话建模主入口 | 已实施（交互形态经用户确认：对话窗=仅居中大窗，drawer 保留为可选） |
| [028](done/028-semantic-doc-upload-and-tab-nav.md) | specs/028 — 关系说明文档下线，上传语义文档并入建模页 + tab 导航重构 + 废弃上传自动建图 | 已实施（mvn test 360 绿 + npm build 绿；G1-G4 代码面达成，运行时点检 |
| [029](done/029-modeling-memory-group-isolation.md) | specs/029 — 建模助手长时记忆按知识库（DatasetGroup）隔离 | 已实施并运行时验证通过（2026-10-04 重启后 4444/红海两库点检 G2/G3/G4 全绿 |
| [030](done/030-modeling-workbench.md) | spec 030: 语义建模页工作台化 | — |
| [034](done/034-ref-sql-derived-model.md) | spec 034: ref_sql 派生模型——复杂口径的一等载体 | — |
| [035](done/035-view-first-ref-sql-manual-route.md) | spec 035: 回归官方 sink 分工——view 为 agent 首选载体，ref_sql 降级人工载体 | — |
| [036](done/036-fact-dim-relations-and-concise-review.md) | spec 036: 关系只生成事实↔维、提案/候选精简、确认一次即生效 | — |
| [037](done/037-cube-view-consistency-and-refresh.md) | spec 037: Cube/视图「页签计数×内容」同源、REST 写侧同步工作区、刷新链路补全 | — |
| [038](done/038-lazy-sandbox-and-orphan-cleanup.md) | spec 038: 懒加载沙箱 + 启动时孤儿容器清理 | — |
| [039](done/039-question-driven-modeling.md) | spec 039：对话建模的常用问题与业务验收闭环 | — |
| [040](done/040-guided-modeling-workflow.md) | spec 040：引导式语义建模工作台 | — |
| [041](done/041-conversation-first-multi-question-workbench.md) | spec 041：对话主工作区与多问题建模 | 已实现；验证见 docs/archive/validation/2026-10-07-convers |
| [042](done/042-visible-business-document-entry.md) | spec 042：显著业务文档入口与上传反馈 | 已实现，验证见 docs/archive/validation/2026-10-07-busines |
| [043](done/043-modeling-repair-and-chat-space.md) | spec 043：建模提案修正与对话空间 | — |
| [044](done/044-question-review-evidence-and-actions.md) | spec 044：问题验收依据与清晰操作闭环 | — |
| [045](done/045-question-first-modeling.md) | spec 045：先提交问题，再对话建模，统一结果确认 | — |
| [046](done/046-modeling-assets-and-review-journey.md) | spec 046：问题资产落点与清晰的建模审阅流程 | — |
| [047](done/047-modeling-background-and-question-table.md) | spec 047: 建模业务背景与批量问题表格 | — |
| [048](done/048-business-plan-review-and-candidate-workspace.md) | spec 048: 关键业务口径确认与隔离候选工程 | — |
| [049](done/049-modeling-acceptance-and-version-publication.md) | spec 049: 业务结果验收与完整版本发布 | — |
| [050](done/050-published-context-recall-and-cube-routing.md) | spec 050: 已发布上下文、示例召回与 Cube 问数 | — |
| [051](done/051-query-correction-and-model-repair.md) | spec 051：明确的查询修正与模型修复 | — |
| [052](done/052-durable-session-history-and-artifacts.md) | spec 052: 持久会话历史与附件生命周期 | — |
| [052](done/052-preflight-and-batched-business-plan.md) | spec 052：技术自动修复与一次业务方案确认 | — |
| [053](done/053-configurable-history-retention.md) | spec 053: 可配置的历史会话保留任务 | — |
| [054](done/054-wren-modeling-and-answer-feedback-memory.md) | spec 054：可选预设问题与最终答案点赞记忆 | 已实现并通过构建与自动化验证（2026-10-09）。ADR 0062 为本规范依据；与旧 spec |
| [055](done/055-sql-only-modeling-and-example-recall.md) | spec 055：取消 Cube 与加强问数示例召回 | 代码实现与本轮验证完成（2026-10-10）。用户自行删除旧数据，本轮不迁移、不删除旧资产。 |
| [056](done/056-platform-rules-and-liked-business-memory.md) | spec 056：统一问数规则与点赞业务样例 | — |
| [057](done/057-wren-official-capability-boundary.md) | 057-wren-official-capability-boundary.md | — |
| [058](done/058-wren-native-modeling-and-query-agents.md) | spec 058：官方 Wren 建模与问数的通用 Agent 集成 | 用户已确认，实施中。详细任务和阶段验收见 [实施计划](../../archive/plans/05 |
| [059](done/059-chat-capacity-and-queuing.md) | Spec 059: 问答并发容量控制与排队 | 已实施 |
| [059](done/059-official-mcp-query-receipts-and-feedback.md) | 059-official-mcp-query-receipts-and-feedback.md | 实施中 |
| [060](done/060-modeling-session-pacing.md) | 060-modeling-session-pacing.md | 实施中 |
| [061](done/061-wren-limit-and-call-efficiency.md) | 061：Wren LIMIT 修复与调用精简 | — |
| [062](done/062-official-wren-vector-memory.md) | Spec 062：官方 Wren 向量记忆检索 | — |
| [063](done/063-query-memory-and-tool-presentation.md) | Spec 063：两类问答召回与问数工具展示 | — |
| [064](done/064-official-wren-only-query-tools.md) | spec 064：清理问数 Agent 的项目自定义工具 | — |
| [065](done/065-sql-qa-management-and-view-file.md) | SQL 问答对管理与视图文件读取 | — |
| [066](done/066-platform-increment-integration.md) | 平台增量合入分析 | 已完成适用增量移植和验证，变更留在当前分支工作区，未提交 Git。对应 ADR 0077。 |
| [067](done/067-platform-followup-integration.md) | spec 067：平台并发与失败处理后续集成 | — |
| [068](done/068-bounded-sampling-and-wren-context.md) | 068：有界采样与 Wren 样本复用 | — |
| [068](done/068-single-host-release.md) | spec 068：单机发布与来源回归补齐 | — |
| [069](done/069-native-wren-tools-and-answer-evidence.md) | spec 069：官方工具直接调用与建模、问数证据 | — |
| [070](done/070-mdl-first-sampling-context.md) | 070-mdl-first-sampling-context.md | — |
| [071](done/071-time-bounded-analytical-queries.md) | 071 时间字段查询边界 | — |
| [072](done/072-mdl-driven-temporal-boundary.md) | 072 基于 MDL 的事实模型时间边界 | — |
| [073](done/073-separate-cube-modeling-stage.md) | 073 基础语义建模与 Cube 分阶段 | — |
| [074](done/074-disable-modeling-probes.md) | 074 禁用建模自动探测 | — |
| [075](done/075-native-wren-display-and-efficiency.md) | spec 075：原生Wren展示与调用效率 | — |
| [076](done/076-explicit-views-and-question-date-gate.md) | spec076：显式视图、问数日期门禁与耗时记录 | — |
| [077](done/077-query-latency-cancellation-and-date-resolution.md) | Spec 077：问数耗时、取消恢复与月日日期解析 | — |
| [078](done/078-sql-boundary-only-date-interception.md) | spec078：SQL 执行前日期条件拦截 | — |
| [080](done/080-official-modeling-and-technical-confirmation.md) | spec080：官方建模流程与技术变更自动确认 | — |
| [081](done/081-autopilot-fact-query-window.md) | 081 — Auto-pilot 与事实表小时间窗口 | — |
| [082](done/082-external-fact-table-query-window.md) | 外部事实表问数时间范围配置 | — |
| [083](done/083-llm-per-table-sql-window.md) | spec083：统一逐表 SQL 时间窗口门禁 | — |
| [084](done/084-post-sampling-fact-window-confirmation.md) | spec084：采样后事实表时间范围确认 | — |
| [085](done/085-runtime-window-policy-and-gate-verification.md) | spec085：动态时间策略隔离与工具门禁验收 | — |
| [086](done/086-query-preparation-latency.md) | spec086：问数索引准备与分段耗时 | — |
| [087](done/087-mcp-recall-warmup-and-preparation-status.md) | spec087：实际MCP召回预热与准备状态 | — |
| [088](done/088-query-date-clarification-and-modeling-samples.md) | spec088：问数日期优先澄清与建模样例约束 | — |
| [089](done/089-source-tiered-probing-and-cli-contract.md) | spec089：按表来源分层探查、门禁明细为准与 CLI 契约对齐 | — |

| [094](done/094-native-boundary-engineering-integration.md) | 原生建模问数与工程能力整合 | 已实施并完成隔离组合验收，2026-10-26 |

- [096 BI人员与公共库](done/096-bi-directory-and-public-knowledge.md)（本地验收完成，现场BI待验）

- [097 同一知识库详情](done/097-unified-knowledge-detail.md)（本地回归及浏览器对照完成）

- [116 活跃会话续期](done/116-active-session-renewal.md)（已由固定 24 小时重新认证方案取代）

- [133 六阶段连续架构治理与统一验收](done/133-architecture-six-stage-completion.md)（本地完整验收与隔离MySQL演练完成，2026-11-12；一次本地提交，生产/远端待验）
