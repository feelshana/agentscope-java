# 当前任务 · 合并 codex/architecture-phase1 与口径规则改造

2026-12-03，develop-2.0 合并 `codex/architecture-phase1`（工作台改版、问数引导卡片、建模入口外露、已发布口径库加表修复等）。两条线的细节见 SESSION_LOG 同期条目。

## 分支带来的能力（已有，2026-12-01 至 12-03）

- [spec154](../specs/154-knowledge-base-examples-and-chat-pin.md)：示例知识库标记与问数置顶；上线前在平台库执行 [0157](../migrations/0157-knowledge-base-presentation-mysql.sql)。
- [spec155](../specs/155-query-handoff-and-caliber-chat-polish.md)：大屏需求分流、`suggest_modeling_update` 按权限的维护引导、`check_query_dimension` 有界取值核查、建模对话与口径入口外露；口径页逐表推荐下一张、验证等待提示。
- 流程修复：业务文档超长不再静默截断（超长返回拆分建议）；增量建模、已发布库加表的进度恢复与指引；问数空结果先核查再提示维护。

## 本分支（develop-2.0）口径改造

- 账期原值筛选（`caliber_period`，`period:eq:202610`），口径页分步工作台（spec153）。
- [spec156](../specs/156-caliber-question-routes.md)（原编号 155，合并时改号）：清单 `scenario.routes` 与选表规则重构（问题路由、总表、通用规则；表内细节只在 Cube）。
- [ADR0158](../adr/0158-caliber-hard-constraints-and-wren-rules.md) / [spec157](../specs/157-caliber-kb-wren-rules.md)：硬约束只进清单，软知识写 `knowledge/rules/`、`glossary/`；规则写取数条件被拒、已有的阻断发布；本机真实验收通过。

## 合并取舍

- 分支的范围 `description`、`synonyms`：只被拼进说明文字，门禁与工具不用。保留解析与 Cube 维度说明以兼容已有清单；选表规则不再输出“范围说明”；建模提示改为说法解释写规则或术语（ADR0158 决策 3）。
- 选表规则采用 spec156 格式；分支测试中依赖旧“每表说明”的断言随之调整。

## 待办

- 合并后完整验证与浏览器复核；本机“分析”知识库有 3 张测试遗留确认卡由用户处理。
- ADR0158 后续：收紧问数上下文中 `wren://mdl` 的整份注入；Cube 问答记忆（问答对携带 `query_cube` 参数）。
- 分支遗留：接入中断后“待发布”提示与实际模型不一致需复核；普通库维护工具误指向口径页。
- 66 按新 requirements 重装 Wren 并回归；受限事实表 `query_cube` 时间维度门禁；键值类表指标名由平台补全；口径页“重新统计取值”。
- 本机启动：JVM 需 `-Djdk.net.unixdomain.tmpdir=E:/jdk-tmp -Dfile.encoding=UTF-8`；后端测试加 `JAVA_TOOL_OPTIONS=-Djdk.net.unixdomain.tmpdir=E:/jdk-tmp` 规避 loopback 报错。
