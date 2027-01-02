# 分析主题看板局部修改与模型连接

2026-12-29 · Codex · `codex/architecture-phase1` → `develop-2.0`，用户自行发布 66。

- [spec183](../specs/183-dashboard-edit-and-model-controls.md) 已实现。重点检查 DashboardGenerationService、DashboardPanelScope、DashboardHistoryMiddleware、ManagedModelFactory、ModelServiceProbe 和工作台重试入口。
- 已在本地跑过完整验证、补充回归和模拟接口浏览器流程。合并前对最终暂存内容执行 `python scripts/check.py full`。受环境限制的真实模型、Docker 和 Wren 验收以现场为准。
- 12/29 晚 66 已由用户部署 `2aeb9d811`，健康检查通过。按[66 指引](../guides/66-dashboard-model-controls.md)保存并测试 12321 v5、云网 v2（120 秒、请求关闭思考），未激活，当前仍为 12321 v4。32K、48K、64K 参数短测均返回，未验证实际长输出，未调整预算。
- 样例主题双面板草稿实测通过。停止后提示恢复原稿，点击「重试此面板」仅左卡正文变化，右卡保留，重载后文件检查通过且 2/2 显示。旧版科创副本能按省切换，使用 `PANELS.forEach` 转发的两个目标在生成前被拒。未发布验收草稿。
- 已按用户要求补固定数组兼容，局部替换只开放对应对象，保留公共注册和相邻面板。DashboardPanelScopeTest、DashboardGenerationServiceTest 共 23 项通过。用户重新部署后按指引复测科创副本的标题、线色、筛选和重载。
- [上轮数据集建仪表盘和口径问数交接](archive/CURRENT_TASK-before-dashboard-controls-20261229.md)，其中的待办仍保留。
- MobileWork 接入（[spec184](../specs/184-mobilework-connect.md)、ADR0187，Claude）首版已由用户上线：“更多 → 接入 MobileWork”页面取地址和令牌，填进 MobileWork 就能问数；接入令牌只能问数、30 天有效、可续期和撤销，登录令牌仍 24 小时。
  - 用户明确业务流程要包含选技能。页面已补技能下载（`McpSkillController`，按主题生成）、选技能步骤、生成令牌后自动复制、不再默认选第一个主题，**已提交本地，待推送和重新发布；发布前的完整检查中途停止，没有结果**，见[66 清单](../guides/66-mobilework-connect.md)。
  - 用户的 MobileWork 已接上正式工具 `askdata-5a0e`。还没试问：上传平台生成的技能包、选技能提问、追问、核对数字和链接。测试时临时关掉了用户的技能 `zongbu-changgui-fenxi` 和试用工具 `askdata`，要恢复。
  - 待定：`ask_data` 的答案里没有“部分完成”和查询截断提示。大范围推广前改为可信登录并确认数据合规。用户已搁置：平台长清单把两项未达标填成扣分项数值。
- [spec187](../specs/187-selfreport-ai-entry.md)（自助报表入口进 AI 生成，Claude）**首版已由用户上线（2027-01-02）**：管理员账号用真实模型和数据走通，结果见第 11 节。上线后用户反馈“只看某一类”后标题没改，已在本地修好（图标题、页面标题都跟着条件走，不改表、不改前端）；又按用户要求让按天的数据集自动生成时各带一张指标趋势图，只有清单时补一张看每天新增的。两项已提交，**待重新发布**。待办：普通账号验收；自助报表那边做下拉入口（带 `backUrl`）和列表刷新；固定题集用虚构数据入库；确认有多少数据集因字段是英文而不能选。
