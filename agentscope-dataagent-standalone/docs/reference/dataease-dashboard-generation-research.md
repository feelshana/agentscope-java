# 对话生成 DataEase 仪表盘：业界调研与改进方案

> 状态：第一步已完成（2026-12-25），第二步起按 spec176 实现，见下文。分支 `develop-2.0`。
> 范围：选几个数据集 → 对话生成仪表盘 → 对话修改 → 样式美观。人工在配置页改过之后再对话修改，本方案先不考虑。
> 当前实现见 [ARCHITECTURE_zh.md](../../ARCHITECTURE_zh.md) 14.6a，线上实测见[测试报告](../test-reports/20261224-dataease-dashboard-no-reference.md)。

## 1. 结论

1. **技术路线不用换。** 模型写精简描述、平台转成 DataEase 原生图表、修改时只动点名的组件，这与 AWS Quick、Grafana、NL2Dashboard 的做法一致。
2. **差距在画图之前和画完之后。** 画之前没有认真看数据、没有先想清楚要回答什么；画完之后没有检查图是否有数、是否好看。
3. **WorkBuddy、Claude、Codex 可借鉴的是思路，不是产物。** 它们直接写 HTML，自由度高，但不能在 DataEase 里继续改。平台让模型先产出“分析大纲”，再由平台转成原生图表。
4. **不少“做不到”是平台没接，不是 DataEase 没有。** 模板里已有单图筛选、同环比、分组、堆叠、右侧坐标轴、辅助线、阈值样式的配置位置。

## 2. 业界做法

| 产品 | 生成 | 修改 | 检查与样式 |
|---|---|---|---|
| AWS Quick | 选 1～3 个数据集 → 分析字段和列统计 → 给出可编辑的大纲（筛选、分页、每页图表）→ 生成原生分析 | 知道当前选中的图；指代不清先问是哪张；改不了就原样不动并说明原因；建议一次提一个修改 | 展示所写的计算公式，说明改动会掩盖什么；仍提醒用户看画布核对 |
| Grafana Assistant | 先给大纲（标签页、行、面板、变量）→ 只读预览 → 确认生成 | 改动先出现在打开的页面上，保存才生效；可撤销 | 生成时检查面板是否有数据，报告配置错误 |
| Databricks Genie Code | 复杂任务先列计划、必要时提问，用户批准后执行 | 改图、改页、改筛选、改数据集 | 自动修正错误；“美化”一次调整配色、布局、间距 |
| ThoughtSpot SpotterViz | 找数据源 → 列业务问题 → 生成并分组排版，无需批准 | 可针对单图、分组、整页改 | 对话改主题色、标签、条件格式；保留最近 10 个检查点 |
| Power BI Copilot | 选语义模型后按提示直接出页 | 增、改、删图，可撤销 | 不支持改样式 |
| 阿里 Quick BI（12-24 实测，各一次） | 小Q搭建约 15 秒，选字段差；AIPro 147 秒，内容好 | AIPro 一句话三处全部改对 | AIPro 说明哪些已核验、哪些没把握，有版本记录 |
| Superset MCP | 先逐张建图，再拼成仪表盘 | 图表默认先预览后保存；可按 id 移动组件；可恢复历史版本 | 批量操作先整体校验，出错不部分保存；主题用设计变量 |
| Metabase、Lightdash | 支持经 MCP 或智能体建仪表盘 | 改动可走 Git 审核 | 依赖已定义好的指标 |
| Vizro-MCP | 取组件的 JSON 结构 → 写配置 → 必须校验 | 未见单独的修改工具 | 校验通过后给预览链接 |
| DataEase SQLBot | 问数出图，再逐张加入仪表板；资料中未见整页生成 | — | — |

研究：[NL2Dashboard](https://arxiv.org/html/2601.06126v1)（2026-01）用“中间描述 + 固定模板 + 增、删、换、改四种原子操作”，70 个修改任务全部完成，对照模型失败的主要原因是空间位置出错、漏做和误删；让视觉模型看图提意见，0～1 轮就够。样本只有 10 张表，质量由模型打分，只能作参考。

## 3. 通用智能体的思路

| 环节 | Claude（官方数据技能） | Codex（官方 Data Analytics 插件） | 我们现在 |
|---|---|---|---|
| 先弄清要什么 | 目的、受众、关键指标、筛选维度 | 同样先写简报；缺的信息会明显改变结果才问，否则写明假设继续 | 不问，按固定配方直接生成 |
| 看数据 | 行数、粒度、日期范围、空值率、不同值数、分布、异常 | 比较各数据源的新鲜度、粒度、覆盖，用实际查询核对 | 只看预览前 100 行，且没有排序 |
| 定结构 | 2～4 个指标卡 → 1～3 张主图 → 明细 | 结论先行：指标 → 走势 → 拆解 → 明细；全局筛选要少 | 相近，但所有数据集一个样 |
| 定样式 | 颜色只表达数据；一个强调色，其余用灰；同一对象颜色固定；不用双轴 | 可把品牌规范做成技能 | 只有一套蓝色 |
| 交付前检查 | 渲染出来看一遍，查标签重叠和溢出 | 重算影响最大的数字，检查渲染结果，给出“可分享/有保留/需修改” | 只有规则提醒，不取数、不看图 |

WorkBuddy：官方概览页只说明自主规划和执行；分析、版式、配色怎么打包进技能，读到的资料都没有写。教程里提到先出计划再执行、对话中改单张图，未经核实。平台与它的对接见[已有调研](workbuddy-integration-research.md)，与本方案无关。

## 4. 我们的问题

以下来自测试仪表盘的线上页面（浏览器 1536 宽）。

**看着像坏了（应先修）**

1. 日期筛选卡高度不够，“查询”按钮只露出一条边，还出现滚动条。
2. 三图并排时，横轴日期带年份，挤在一起分不清。
3. “近 30 天”含当天，当天数据不全，趋势线末尾从 751 掉到 23。
4. 删除一张图后留下半屏空白；新增的图不进对应区块，单独占满页尾一整行，两根柱子铺满全屏。
5. 数字标签没有千分位（2507137），坐标轴却有。

**不够好看**

6. 5 个指标卡排成 3 + 2，上下宽度不一；指标卡只有一个数，没有对比和单位。
7. 只有一个指标的图也带图例；新增图的图例显示“记录数”。
8. 选 10 个数据集时，副标题把名称全部列出，占满一行。
9. 所有图一种蓝色渐变，看不出重点。

**内容和修改**

10. 模型只看到前 100 行样本，不知道真实的日期范围和不同值数量：写了 “Top 10” 的图实际只有 6 项。
11. 提示词要求“不另行推断字段含义”、按固定配方生成，限制了分析思路。
12. 单图筛选、同环比、按周、分组堆叠、换配色都还不支持，只能拒绝。
13. 撤销记录只在内存里，服务重启就没了。
14. 用户维表的样例含手机号，会原样发给模型。

另外，个别数据集查询要二十多秒，属于数据集本身的速度，不是仪表盘的问题。

## 5. 方案

目标流程：

```
选数据集 → 数据摘要（平台查）→ 分析大纲（模型写，用户可改）→ 平台生成原生仪表盘 → 平台逐图取数检查 → 视觉检查一轮 → 发布
                                                                  ↑ 对话修改：只动点名的图（已完成）
```

### 第一步：修掉“看着像坏了”和不好看的默认样式（修缺陷，不写 spec）

- 第 4 节 1～9：筛选卡高度、日期短格式、默认截至昨天、千分位、去掉单指标图例、指标卡一行放齐、副标题写“共 N 个数据集”。
- 增删后自动补位：平台记下自己上次排的位置，没有人动过就重新排齐，新图放进对应区块；有人手动移动过则保持现在的做法。
- 样例里的手机号、邮箱、证件号先脱敏再给模型。

> 完成情况（2026-12-25）：以上均已实现并在线上核对，见[测试报告](../test-reports/20261224-dataease-dashboard-no-reference.md)“默认样式修复”。与原计划有两处不同：
> - 编辑器没有日期短格式，改为在非通栏图上倾斜日期标签。
> - 不记录“上次排的位置”，改为看所在位置是不是整齐的行：整齐就补位，不整齐就留在原处。

> 第二步到第四步已整理成完整的产品和技术方案，以 [spec176](../specs/176-dataease-outline-first-dashboard.md) 为准，P1、P2、P3 均已实现；下面保留调研时的原始设想。

### 第二步：先想清楚再画（写 spec）

- **数据摘要**：平台用 DataEase 的取数接口查每个数据集的行数、日期范围、各维度不同值数量、主要指标的量级，限时、并行、缓存；查不到就标明未知，不猜。
- **分析大纲**：模型先写结构化大纲——给谁看、回答哪几个问题、每个问题用哪张图和哪个指标、分几个区块、哪张是主图。信息不足时写明假设，不连环追问。
- 大纲显示在对话里，用户可以直接生成，也可以先改一句。保存即发布，所以先看大纲比生成后返工更稳。
- **生成后检查**：逐图取数，发现空图、报错、只有一两个点、量级悬殊，自动修正一次；仍不行就告诉用户哪张图有问题。

### 第三步：美观（写 spec，可与第二步并行）

- 3 套主题（商务蓝、清爽、深色），每套固定底色、卡片、强调色和分类色顺序，用脚本检查对比度和色弱可辨。
- 3 种版式：经营总览、趋势监控、排名对比，由大纲决定用哪一种；主图放大，其余图降低存在感。
- 指标卡带环比和单位。
- 生成后截图，让视觉模型检查重叠、截断、留白，最多改一轮。需要支持图片的模型。
- “换个配色”“更商务一点”只切换主题，不让模型逐项写颜色。

### 第四步：把常见修改要求接上（写 spec）

- 按顺序：单图筛选 → 同环比 → 按周 → 分组与堆叠 → 辅助线与条件样式。都用 DataEase 原生配置，先从线上编辑器导出样例再实现。
- 历史版本存进数据库，可以恢复到任意一版，并显示每版改了哪些图。

### 不做

- 让模型直接写 HTML 或直接写 DataEase 的完整配置。前者不能二次编辑，后者一张图约 530 项，容易出错。
- 双轴图、地图、词云、上传图片仿制。

## 6. 怎么验收

- 准备 10 组数据集和约 30 条修改指令，固定下来反复跑。
- 记录：一次生成可直接用的比例、空图或报错的比例、修改完成率、没点名的图是否变化（目标为 0）、耗时。
- 同一组数据集让 Claude、Codex、WorkBuddy 各生成一份 HTML，只比较“选了什么指标、讲了什么、怎么排”，作为大纲的参考答案。
- **前提**：本机还没有配置模型，平台助手的真实效果从未测过。这是目前最大的未知，应在第二步之前补上。

## 7. 下一步优化（2026-12-26）

依据：参考仪表盘“冷启节目看板”逐个组件对照、三张验收仪表盘的线上页面、已有的 26 份大纲、同类产品文档。按“对看的人有多大用”排序，第 1 项已写成方案，其余待用户决定。

### 7.1 先做

| 顺序 | 做什么 | 为什么 | 大小 |
|---|---|---|---|
| 1 | **第一屏带走势和对比**：[spec178](../specs/178-dataease-indicator-trend.md) | 现在的指标卡只有一个数，看不出好坏 | 中 |
| 2 | **数据集说明**：每个数据集记一份可编辑的说明，写明必须先选的条件、字段的业务名称、常用指标；生成和修改时都照着做 | 参考仪表盘 11 张图里有 8 张固定筛了“分组 id”，漏筛会算错，而且看不出来 | 中 |
| 3 | **字段说人话**：分组字段的英文名换成业务名称，空分类显示“未填写” | 26 份大纲里 150 处分组有 67 处是英文字段名，发布出去的标题是“各 jg_name 的分析云用户数”，分类里有 `null` | 小，名称存在第 2 项里 |
| 4 | **页面查询条件**：日期之外，再加部门、类型这类下拉条件 | 参考仪表盘有 5 个查询条件，我们只有日期。看的人想看自己部门时，现在只能找人改图 | 中 |

第 2 项最值得尽早做。Databricks 的[知识库](https://docs.databricks.com/aws/genie/knowledge-store)和 Power BI 的 [AI 说明](https://learn.microsoft.com/power-bi/create-reports/copilot-prepare-data-ai)都让懂数据的人先写好业务含义和规则，再让模型用。我们现在每次都让模型从字段名猜。

### 7.2 再做

| 做什么 | 说明 |
|---|---|
| 占比、比率指标 | 条形图显示占比；没有现成公式时，在图里建“人均”这类计算字段 |
| 条件颜色 | 低于目标标红。规则由用户给，平台不猜涨跌好坏 |
| 数字能追到来源 | 点一张图，看到用了哪个字段、怎么统计、筛了什么、数据到哪天 |
| 口径说明文字、双折线双轴图 | 参考仪表盘里有，我们做不了 |
| 异常提醒和定期推送 | Tableau Pulse 会推送摘要，ThoughtSpot 对指标做异常检测。要先查自助报表有没有推送能力 |

### 7.3 上线前必须补的把关

- 用普通账号走一遍完整流程。
- 固定题集放进仓库，每次改动后自动打分。
- 查清 CI 从 12 月 7 日起没有运行的原因。

### 7.4 不建议做

- 自动写进仪表盘的结论文字：数据每天变，写死的文字第二天就过时。结论可以放在对话里回答。
- 追图表数量，或者让模型自由选颜色和排版。
- 手机上的编辑页。手机上看仪表盘由自助报表负责。

## 8. 资料来源

- AWS Quick：[对话修改](https://aws.amazon.com/blogs/machine-learning/build-and-refine-dashboards-through-conversation-in-aws-quick/)、[生成与大纲](https://aws.amazon.com/blogs/machine-learning/generate-dashboards-from-natural-language-prompts-in-amazon-quick/)
- [Databricks Genie Code](https://docs.databricks.com/aws/en/dashboards/manage/dashboard-agent)、[Power BI Copilot](https://learn.microsoft.com/en-us/power-bi/create-reports/copilot-create-reports)、[SpotterViz](https://docs.thoughtspot.com/cloud/latest/spotter-viz)、[Grafana Assistant](https://grafana.com/docs/grafana-cloud/machine-learning/assistant/guides/dashboarding/)
- [Superset MCP](https://superset.apache.org/user-docs/using-superset/using-ai-with-superset/)、[Metabase 61](https://dev.to/metabase/metabase-61-ai-fun-police-build-questions-and-dashboards-with-mcp-and-much-more-4850)、[Lightdash](https://docs.lightdash.com/guides/ai-agents)、[Vizro-MCP](https://vizro.readthedocs.io/projects/vizro-mcp/en/latest/pages/API-reference/API-reference/)、[SQLBot 发布记录](https://github.com/dataease/SQLBot/releases)
- Claude 数据技能：[build-dashboard](https://raw.githubusercontent.com/anthropics/knowledge-work-plugins/main/data/skills/build-dashboard/SKILL.md)、[explore-data](https://raw.githubusercontent.com/anthropics/knowledge-work-plugins/main/data/skills/explore-data/SKILL.md)、[data-visualization](https://raw.githubusercontent.com/anthropics/knowledge-work-plugins/main/data/skills/data-visualization/SKILL.md)
- Codex：[数据插件说明](https://help.openai.com/en/articles/20001518-using-the-data-plugin-in-chatgpt-work-and-codex)、[插件源码](https://github.com/openai/plugins/tree/main/plugins/data-analytics)
- 2026-12-26 补充：[Quick BI 指标趋势图](https://help.aliyun.com/zh/quick-bi/user-guide/configure-an-indicator-trend-chart)、[Tableau Pulse 指标](https://help.tableau.com/current/online/en-us/pulse_create_metrics.htm)、[Metabase 时间对比](https://www.metabase.com/learn/metabase-basics/querying-and-dashboards/time-series/time-series-comparisons)、[Databricks Genie 知识库](https://docs.databricks.com/aws/genie/knowledge-store)、[Power BI 为 AI 准备数据](https://learn.microsoft.com/power-bi/create-reports/copilot-prepare-data-ai)、[ThoughtSpot KPI 图](https://docs.thoughtspot.com/cloud/latest/chart-kpi)和[异常摘要](https://docs.thoughtspot.com/cloud/latest/liveboard-ai-highlights)
- WorkBuddy：[官方概览](https://www.codebuddy.cn/docs/workbuddy/Overview)

没有查到可靠资料：帆软、观远、火山 DataWind 的对话搭建细节（只有营销文章）；DashChat 论文文件过大未读。上述产品除阿里 Quick BI 外都只读了文档，没有实测。
