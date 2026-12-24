# 将 develop-2.0 合入架构开发分支

2026-12-24 · Codex · `codex/architecture-phase1`，本地合并 `7ca84203` 和主线 `301e0856`。不推送、不回合主线、不部署。

- 保留版本发布、仪表盘模型同步与草稿维护、分析主题问数计数，以及主线的问数溯源与计算、相关报表、DataEase 仪表盘。合并文档索引，正式环境版本发布改为 [spec175](../../specs/175-version-release.md)，报表沿用 [spec172](../../specs/172-answer-related-reports.md)。
- 核对共改的路由、侧栏、数据集接口、仪表盘页、ChatTurnPreparation 和平台库初始 SQL。由合并后的前端重建 `src/main/resources/static`。隔离目录的 `mvn clean verify` 及其他检查结果见 [会话记录](../SESSION_LOG.md)。
- 若后续发布此分支，先在平台库核对 [0181 问数计数](../../migrations/0181-topic-chat-count-mysql.sql)、[0172 关联报表](../../migrations/0172-dataset-related-report-mysql.sql) 和 [DataEase 对话表](../../migrations/20261220-dataease-conversation-mysql.sql)，只补缺失项。真实 BI 登录、问数和两类仪表盘仍待环境验收。
- [两条分支之前的任务与待办](CURRENT_TASK-20261224-before-phase1-merge.md)。
