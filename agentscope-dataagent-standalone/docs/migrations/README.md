# 平台数据库初始化与升级

平台元数据库和上传数据集库应分别配置。上传库先建空库，由程序按上传文件动态创建 `ds_` 表。按需启用的同步控制库使用独立迁移。

本次首次上线采用SQL人员导入，按[数据库准备指引](../guides/production-database-setup.md)执行。默认库名为dataagent_platform/data_agent；通用[建库](0000-create-databases-mysql.sql)、[管理员赋权](0000-set-global-admin-mysql.sql)、[核对](0000-verify-platform-mysql.sql)SQL与完整DDL配套使用，不属于需要依次叠加的升级迁移。真实人员导入SQL单独本地交付，不入Git。

## 首次安装：空平台库

1. DBA 在目标 MySQL 建立两个逻辑库和应用账号，分别授予平台表读写、上传库建表及数据读写权限；连接变量见[单机发布手册](../guides/single-host-release.md)。
2. 在**空平台库**执行 [0000-initial-platform-mysql.sql](0000-initial-platform-mysql.sql)。该文件最初为 2026-10-26 合并候选在隔离空库生成的 37 张表结构；2026-10-30 补入推荐问题两字段，仍保留旧术语表，不包含用户、业务数据或凭据；不是增量升级脚本，不重复执行。
3. 配置 `DATAAGENT_SQL_INIT_MODE=never`、`DATAAGENT_JPA_DDL_AUTO=validate`，启动同一版本程序校验。已在独立 MySQL 空库应用此 SQL 并以 `validate` 完整启动验证；生产数据库版本、权限与备份仍需现场核对。
4. 可在启动前执行单独交付的BI人员SQL并为指定账号赋权；也可先由BI首次免登创建普通用户，再按[新账号接入说明](../integration/bi-account-production.md)准备管理员并通过接口导入。没有预置生产管理员或演示账号；已有页面须从BI入口重新进入取得新角色。

首次安装完成后**不要再执行本目录旧增量 ALTER**，完整结构已包含这些字段和表。不要将开发库数据、示例账号或模型凭据导入生产。

## 已有环境升级

外部 AI 客户端的接入令牌（spec184/ADR0187）在部署应用前，在平台库执行 [0187 增量迁移](0187-access-token-mysql.sql)：只新建 `dataagent_access_token`，只存令牌摘要，不改已有表，可重复执行。首次建库也在基础表创建后执行。核对末行为当前平台库、1、5 后再启动应用；缺这张表时 validate 启动失败。

分析主题访问量排序（ADR0181）在新版启动前，在已有平台库执行一次 [0181 增量迁移](0181-topic-chat-count-mysql.sql)。已有主题从零累计。使用最新完整 DDL 建库时已包含该字段，无需重复执行。

数据集建仪表盘的大纲（spec176/ADR0184）在部署应用前，在平台库执行 [20261225 迁移](20261225-dataease-outline-mysql.sql)：只新建大纲版本表 `dataagent_dataease_outline`，不改已有表、不搬数据，可重复执行。核对末行为当前平台库、1、5 后再启动应用；缺这张表时 validate 启动失败。

已生成仪表盘的撤销记录（spec176 P2）在部署应用前，在平台库执行 [20261225 迁移](20261225-dataease-revision-mysql.sql)：只新建 `dataagent_dataease_revision`，每个对话保留最近 20 次修改前的配置，可重复执行。核对末行为当前平台库、1、6 后再启动应用；缺这张表时 validate 启动失败。

数据集建仪表盘（ARCHITECTURE 14.6a）在部署应用前，在平台库执行 [20261220 迁移](20261220-dataease-conversation-mysql.sql)：只新建对话记录表 `dataagent_dataease_conversation`，不改已有表、不搬数据，可重复执行。核对末行为当前平台库、1、11 后再启动应用；缺这张表时 validate 启动失败。配置与同域要求见[上线指引](../guides/dataease-dashboard-release.md)。

历史会话与个人收藏（spec167/ADR0169）在部署应用前，先在平台库同一连接执行 [0169 增量迁移](0169-session-history-saved-queries-mysql.sql)。为 session_history 补四个可空列和置顶索引，新增 saved_query。首次建库也在基础表创建后执行。核对字段、索引以及末行的 1、4、13 后再启动应用。脚本只补缺失对象，已有同名对象定义不同需单独核实。

分析云群组授权（spec161/ADR0162、ADR0183）缺表的旧平台库在同一连接执行 [0162 增量迁移](0162-iam-group-access-mysql.sql)。群组授权表的主题 ID 沿用现有分析主题表的字符集和排序规则，迁移可以重跑以修正已建授权表的排序规则。已有三张表的环境切换资源群组无需改表或导入成员 SQL。先核对旧授权，再按 [66 群组指引](../guides/66-iam-resource-groups.md) 配置只读连接、部署和同步。

管理员在 BI 数据开发手工执行 [0152 同步元数据建表 SQL](0152-table-sync-mysql.sql)，在现有 `data_agent_platform` 新增四张表。权限和目标表的人工建表步骤见[表同步运维指引](../guides/configurable-table-sync.md)。

知识库类型（spec149 P7-2/ADR0156）在升级应用前执行[0156迁移](0156-knowledge-base-mode-mysql.sql)：`dataagent_dataset_group` 新增可空列 `knowledge_mode`，已有知识库保持空值（按普通问数处理），不迁移旧口径清单。

示例知识库和管理员问数置顶（spec154/ADR0157）在升级应用前执行[0157 迁移](0157-knowledge-base-presentation-mysql.sql)，为 `dataagent_dataset_group` 新增展示元数据。现有知识库初始未标记，管理者可在「更多 → 公共知识库」维护。空库使用最新完整 DDL。

共享数据源（spec135/ADR0147）在升级应用前执行[0146迁移](0146-shared-datasources-mysql.sql)：仅新增enabled和授权/审计两张表。已有连接默认启用且私有，密码存储保持原状，不做密码转换、列扩容或新增密钥。模型服务原有加密不变。只执行缺失结构，已存在enabled时不要重复ALTER；空库使用最新完整DDL，不叠加此迁移。

开发环境若由Hibernate update补enabled列，实体使用数据库ColumnDefault(true)，不能仅靠Java字段初值保证旧行启用。旧环境已出现全停用时，先核对列默认值、连接创建时间及DISABLE审计，针对确认受升级影响的旧记录备份后恢复；不得全量启用或移除前后端停用检查。已有列改默认值不会修复旧行；生产仍按0146/正式DDL升级。2026-11-18本地修复证据见[报告](../test-reports/20261118-datasource-window-fixes.md)。

先备份并对照当前实际结构逐项选择缺失迁移，不依据日期或分支名盲目执行全部 SQL。本次整合涉及的增量包括：

| 文件 | 内容 |
| --- | --- |
| [0081](0081-bi-login-mysql.sql) | BI 一次性票据 |
| [0083](0083-chart-owner-mysql.sql) | 图表所属用户 |
| [0084](0084-agent-state-mysql.sql) | 框架 Agent 状态快照 |
| [0088](0088-model-services-mysql.sql) | 加密模型配置与激活选择 |
| [0093](0093-modeling-revision-mysql.sql) | 草稿与已发布修订号 |
| [0094](0094-fact-query-window-mysql.sql) | 外部事实表时间配置 |
| [0095](0095-field-screening-mysql.sql) | 字段整理确认状态 |

每份 SQL 的适用条件优先。`dataagent_agent_state` 的身份列必须采用 binary 排序规则。数据库、发布工程、附件、HOME 下的模型加密主密钥须匹配备份；只有数据库备份不能恢复完整服务。

## BI目录与公共库（ADR0116）

已有平台库在启动新版本前一次执行[0116迁移](0116-bi-directory-public-knowledge-mysql.sql)，增加用户资料及public_query。空库执行更新后的[0000完整DDL](0000-initial-platform-mysql.sql)，不再叠加0116。上传库无需执行平台DDL。管理员首登后通过SQL赋权并重新进入，再按[导入说明](../integration/bi-account-production.md)运行预览/导入。此流程不会导入BI密码。

## 2026-10-30 同事新增能力整合

- 已有库在升级应用前先检查 `dataagent_dataset_group` 的 `recommended_question`（VARCHAR(500)）和 `recommended_question_manual`（BIT(1)），只对缺少的列执行[0097](0097-recommended-question-mysql.sql)中的对应 ALTER。两个字段都存在时跳过，不重复执行 ALTER。
- 空库使用本目录更新后的完整DDL，不叠加0097；表数仍为37，其中包含不再被应用读取的旧 `dataagent_semantic_term`。
- 用户确认保留旧术语表及数据，暂不迁移测试术语。[0096](0096-retire-semantic-term-mysql.sql)现为停用说明，不执行删除；新页面仅显示每库工程的 Naming conventions。
- `ddl-auto=validate` 不会自动加列；66当前运行旧镜像，本轮只修改本地代码/材料，未对66执行SQL或升级镜像。


## 2026-10-30 新手引导整合（spec104）

- 已有平台库在升级镜像前检查用户表的 `onboarding_started_at`、`onboarding_dismissed_at`、`onboarding_completed_at`（DATETIME(6)）、`onboarding_milestones`、`onboarding_tips_seen`（VARCHAR(200)），仅对缺少列执行[0098](0098-onboarding-mysql.sql)对应ALTER。已有正确字段不重复添加。
- 空库使用当前完整DDL，已包含推荐问题2列和引导5列，不再叠加0097/0098；仍37表。不删用户、不重建已有库、不修改BI资料或角色。
- BI人员导入SQL显式列出原字段，新引导列可空，因此现有1484人SQL继续可用，不需要重生成或改哈希。66外置prod的validate不会自动补列。

## 2026-10-31 页面逐步指引（spec105）

- 已导入过 `demo_data` 的环境执行 `0106-demo-data-visit-time-mysql.sql`，把 `visit_time` 改为 DATETIME；程序账号有改表权限时启动会自动完成，新环境不需要。
- 已有平台库升级前执行 `0105-guided-tour-mysql.sql`，增加 `onboarding_tour`、`onboarding_reset_at`；空库的完整 DDL 已包含，不再叠加。


## 2026-11-11 管理员会话检索（spec125）

已有平台库在升级前检查 `session_message` 的 `message_role`、`user_text` 及 `ix_message_role`、`ix_message_projection` 索引，仅补缺少项，见 [0143](0143-history-message-projection-mysql.sql)。空库执行更新后的完整 DDL，不叠加迁移。该变更不涉及上传数据集物理库。

66 使用 `ddl-auto=validate`，须先完成上述平台库迁移再重启新版本。启动后现有历史索引任务分批整理旧 payload；整理完成前历史页明确提示计数和正文检索尚未完整。旧消息和会话上下文保留，导出最大 5000 条，超限须缩小筛选范围。

## 2026-12-23 数据集关联报表（spec172）

已有平台库在部署前执行一次 [0172](0172-dataset-related-report-mysql.sql)，给 `dataagent_dataset` 增加 `report_name`、`report_id` 两个可空列；空库的完整 DDL 已包含，不再叠加。不涉及上传数据集物理库。
