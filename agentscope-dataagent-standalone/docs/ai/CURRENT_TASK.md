# 分析主题看板局部修改与模型连接

2026-12-29 · Codex · `codex/architecture-phase1` → `develop-2.0`，用户自行发布 66。

- [spec183](../specs/183-dashboard-edit-and-model-controls.md) 已实现。重点检查 DashboardGenerationService、DashboardPanelScope、DashboardHistoryMiddleware、ManagedModelFactory、ModelServiceProbe 和工作台重试入口。
- 已在本地跑过完整验证、补充回归和模拟接口浏览器流程。合并前对最终暂存内容执行 `python scripts/check.py full`。受环境限制的真实模型、Docker 和 Wren 验收以现场为准。
- 下一步按[66 指引](../guides/66-dashboard-model-controls.md)核对连接、单面板修改及恢复。保留原预算，待真实网关和长输出验证后再决定是否调整。未部署，未变更线上配置。
- [上轮数据集建仪表盘和口径问数交接](archive/CURRENT_TASK-before-dashboard-controls-20261229.md)，其中的待办仍保留。
