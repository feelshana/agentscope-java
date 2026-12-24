# 2026-12-19 自助报表对话仪表盘往返验证

> 状态：已完成。验证对话生成的仪表盘配置能被自助报表二开 DataEase 编辑器打开、二次编辑并保存。

## 做法

1. 线上自助报表（项目 58）编辑器新建空白仪表盘，选数据集“租户_报表_相关信息”（id 1325552447002906624），抓取 `chart/listByDQ` 字段列表。
2. 本地 `DataEaseCanvasBuilder` 使用 `dataease/defaults-selfreport-20261219.json` 生成 10 张图：指标卡×2、柱状、条形、折线、面积、饼、环形、汇总表、明细表。
3. 把生成的 componentData/canvasViewInfo 放进编辑器，经编辑器自己的保存弹窗保存（目录“默认目录”、权限为本人、不对外展示）。
4. 刷新编辑器读出状态 A，与生成内容比对；在编辑器改柱状图条数 10→8、更新数据并保存，刷新读出状态 B，与 A 比对。
5. 在自助报表仪表盘列表删除测试仪表盘。

## 结果

- 10 张图全部取数渲染；数据、样式、高级（条件样式、AI 解读）面板均能打开，控制台无报错。
- 生成内容 vs A：xAxis/yAxis、customAttr、customStyle、senior 全部一致。差异只有：服务端补的视图空字段（`chartType`、`dataFrom`、`stylePriority` 等）、`sceneId` 回填、去掉 `plugin`；编辑器补组件字段 `expand`、`linkageFilters`、`resizeInnerKeep`，`style.borderRadius` 由数字迁移为对象，`_dragId` 重置为 0，网格自动上移消除空隙。
- A vs B：只有被修改的柱状图变化（`resultCount`、编辑器按指标补的 `seriesLabelFormatter`、`dataFrom`、边框色格式、`show`），以及上移后的位置、`updateTime`/`contentId`；其余 9 张图不变。
- 编辑器保存后，自助报表列表立即出现该仪表盘（创建人本人、待上线、依赖数据集 1），说明建档由二开 DataEase 的保存接口完成，对话保存走同一接口即可。

## 待改进（未改）

- 指标卡与宽图并排时布局留空，编辑器会自动上移；可让 `DataEaseCanvasBuilder` 布局按行高对齐。
- 未验证直接由平台服务端调用 `saveCanvas`（本次经编辑器弹窗保存），需按编辑器请求体补齐目录、权限等扩展字段后再测。

## 补充：保存请求抓取（同日）

在线上编辑器新建测试仪表盘“AI对话抓包测试_可删除”并修改两次，只记录接口路径、请求头名称与请求体，测完已删除。

| 场景 | 请求顺序 | 要点 |
|---|---|---|
| 新建 | `saveCanvas` → `updatePublishStatus` | 一次提交画布与 `parentIds`、`manageOperators/viewOperators`、`manageGroups/viewGroups`、`assets:"NO"`、`ttl:0`、`unit:"min"`、`description`、`subcategory:0`、`status:0`、`weight:9`、`checkVersion:"2.10.15"`、`dataState:"ready"`；发布带 `activeViewIds` |
| 重新打开后修改 | `checkCanvasChange` → `nameCheck` → `updateCanvas` → `updatePublishStatus` | `checkCanvasChange` 带打开时的 `contentId`；`updateCanvas` 带新 `contentId`，不带目录与权限字段；基本信息里的目录、权限保持不变 |

- DataEase 接口只带 `X-DE-TOKEN`；自助报表 `/sdar/rest/*` 另带 `easybisession`。`findById` 不返回目录与权限（`pid` 为 0）。
- 平台实现：`dataagent.dataease.save-mode=selfreport`，`DataEaseSelfReportSaveTest` 按上述顺序与字段断言。未在线上由平台服务端实际调用（需用户身份的 `X-DE-TOKEN`）。

## 补充：身份与权限接口（同日，只读）

- localStorage `user.uid`/`user.oid` 为 1、`user.name` 为“管理员”：自助报表以 DataEase admin 登录，`user.biuid` 才是自助报表用户 id。
- `/sdar/rest/auth/operator/get`：返回当前用户 id、项目 `orgId`；带 cookie 或请求头 `easybisession` 均通过，都不带时 `rspcode 401`。
- `/sdar/rest/dataease/model/listForSelectToBi`：返回 `{id,name,editable}` 108 条，id 与 DataEase 数据集树 108 个叶子完全一致。
- `/sdar/rest/dashboard/checkViewPermission/{id}`、`checkManagePermission/{id}`：有权限返回“校验通过”，不存在的 id 返回 `rspcode 500`。
- 未验证：非管理员账号的数据集过滤与权限拒绝时的返回。

## 补充：对话生成与还原评测（同日，线上）

平台后端以本地开发身份（`dev-bi-session`/`dev-de-token`，从用户自备文件读取）连线上自助报表；数据只用 DataEase 预览前 100 行和同数据集已有仪表盘的图表定义，不做全量统计。

**模糊需求**：数据集「分析云页面点击实时」只说“帮我生成一些图”，生成 7 个图表：访问次数、去重人数指标卡，两张按天趋势面积图，模块 Top 10、页面 Top 10、按操作人汇总表；人数口径沿用已有看板的 `操作人_copy:count_distinct`，未再用无关字段顶替。

**还原评测**：参照「大数据平台看板_使用情况」，用普通说法分两个数据集各对话一次（“看红海数据中台每天有多少人在用、访问了多少次”“看红海AI助手每天有多少人用、问了多少次”），逐项比较图表类型、维度、日期分组、指标与聚合：

| 原看板图表 | 数据集 | 生成结果 |
|---|---|---|
| 红海数据中台用户数（area，操作时间按天，操作人_copy:count_distinct） | 分析云页面点击实时 | 一致 |
| 红海数据中台访问次数（area，操作时间按天，记录数*:count） | 分析云页面点击实时 | 一致 |
| 红海AI助手用户数（bar，created_at 按天，from_end_user_id_copy:count_distinct） | Dify问答详情 | 一致（另加日期升序） |
| 红海AI助手问答次数（bar，created_at 按天，query_copy:count） | Dify问答详情 | 一致（另加日期升序） |

- 4/4 张同数据集图表的类型、维度、日期分组、指标、聚合全部一致；另多出指标卡与 Top N 等图。
- 未还原：其余 8 个数据集上的 4 张指标卡和 4 张表（一次对话只绑一个数据集）、3 个查询组件、2 个富文本标题。
- 口径来自“已有图表用法”，原看板本身就是参考来源，评测反映的是沿用已有口径的能力；无参考的数据集只靠维度指标与样本。
- 问题：助手把原看板的纵向柱说成“横向柱”（描述错误，生成正确）；已有用法会把 AI 生成的测试看板也算进去，测试看板删除后不再影响。
- 4 张测试仪表盘（AI对话联调_可删除、_可删除2、评测_大数据平台看板_可删除、评测_AI助手使用_可删除）已在自助报表列表删除，列表复核无残留。


## 排版、日期筛选与多数据集线上验证（2026-12-19 晚）

- 做法：本地页选「分析云页面点击实时」「Dify问答详情」两个数据集，说“帮我做个看板看平台使用情况（测试）”，保存到自助报表后在二开编辑器打开，读回 findById 核对。
- 结构与排版：标题卡 + 查询组件同一行；“核心指标”4 张指标卡（两个数据集各 2 张）同一行；“分析云使用情况”“AI 助手问答情况”各一个区块；“明细”放最后；每行铺满 72 列、行内等高。
- 日期筛选：动态近 30 天，编辑器显示 2026-11-20 至 2026-12-19；13 个图分别按各自数据集的日期字段（操作时间、created_at）关联，图表数据随筛选正常出数。
- 发现并修复：富文本（标题、区块标题）显示“获取数据异常”。原因是模板里富文本视图 `dataFrom` 为 `template`，编辑器会对无数据集的视图调用 getData；改为 `dataset` 后第二次保存的标题、副标题、区块标题均正常显示。
- 遗留（未改）：只有 1 行数据的汇总表占满 14 格高度，留白偏多；表格维度列表头显示原字段名（app_name）；样本只有 1 个取值的维度仍被做成 Top 10 图。助手第一次给了 13 个图（超出 12 的建议），第二次收敛到 11 个。
- 两张测试仪表盘「平台使用情况（测试）」「平台使用情况（测试2）」已在自助报表列表删除，列表总数 64→62，复核无残留。
