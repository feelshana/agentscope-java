# 数据集建仪表盘：先定大纲再生成

2026-12-25 · Claude · `develop-2.0`。默认样式和 spec176 的 P1、P2、P3 已分批提交，合并远端 `develop-2.0` 后一起推送。

## 已完成

- 提交 `83f13b9e`（锁定 `tokenizers`）、`525d1c60`（放开数据集数量、只动点名的图）、`1194a7e1`（调研）。
- 默认样式修复：筛选卡、日期标签、默认截至昨天、图例、千分位、增删后补位、样例脱敏。
- [spec176](../../specs/176-dataease-outline-first-dashboard.md) 经用户确认，写了 ADR0184，P1 已实现：数据体检、大纲（一键、逐个数据集、点选改、对话改）、日期关联、真实数据预览、点击后生成、规则版大纲、生成后点选修改。
- 线上实测主要流程并修复发现的问题，见[测试报告](../../test-reports/20261224-dataease-dashboard-no-reference.md)“先定大纲再生成”。
- 接入真实模型（Deepseek-v4.1-flash）实测并优化：50 多轮对话没有一轮报错；生成后每次修改从约 26 秒降到约 10～12 秒；修复项见同一报告“真实模型实测”。
- 用户要求“做到 P3”，并说明日期只要近 7 天和近 30 天。P2（单图筛选、环比同比、按周按季、拆分、撤销记录存库）和 P3（三套外观、三种版式）已实现，线上看图和编辑器打开核对通过，见同一报告“P2 修改能力与 P3 外观版式”。
- 用户确认 [spec177](../../specs/177-dataease-reading-aids-and-asking.md) 后已全部实现：轴范围、最高最低点、平均线、目标线、双轴，由平台拦住会误导的设置；一份能力清单同时用于提示词、推荐说法、“/”清单和拒绝说明。真实模型固定题集 45/45，三套外观和编辑器往返在线上核对通过，见同一报告“读数能力与提问引导”。
- 用户确认 [spec178](../../specs/178-dataease-indicator-trend.md) 后已实现指标趋势图：默认大纲第一屏推荐，对话和面板都能改，保存后核对数据列；线上生成、编辑器往返、三套外观、撤销核对通过，见同一报告“指标趋势图”。
- 以新用户身份走完整个流程后，用户要求先修“让人干等、会误导人”的六个问题，不改页面结构。已修复并线上复测，见同一报告“等待与误导修复”。
- 第二次走完整个流程后，用户要求修条数误判、明细表、发布后锁页面、整页重取，页面样式不动。已修复并线上复测，见同一报告“条数误判、明细表、发布后锁页面和整页重取”。
- 用户要求补界面细节：左侧“排序”设置、有先后的分组按先后排、发布卡片自动收起。已实现并线上核对，见同一报告“排序设置、按先后排和发布卡片自动收起”。
- 用户要求这一轮以页面美观为主。创作页和新生成看板的默认样式已打磨，预览与成品逐张对照一致，见同一报告“页面美观”。

## 下一步

1. spec177、spec178、等待与误导修复、spec179 第一步、条数误判等四处修复、排序等界面细节和页面美观都已分批提交到本地 `develop-2.0`，**未推送**。提交和推送都要等用户发话。
2. 用普通账号重跑 spec176 第 7 节验收第 1、9、13 条，并看一遍 spec177、spec178 的推荐和改图，这是上线前最大的未知。
3. [spec179](../../specs/179-dataease-creation-flow.md) 第一步已实现并提交到本地：不再对数据集计数、选数据页（只搜名称，支持拼音，不做创建人）、左侧面板、发布确认，见同一报告“选数据、左侧面板和发布确认”。第二步是字段叫法，要建一张表：先由用户决定同项目共用还是只对自己生效，再写 ADR0185，然后动代码。第三批（缩略图、入口命名、配色等）没有安排。用户 2026-12-26 说明：年同比不用管，不做和年有关的测试。
4. **用户明确：数据集行数无法确定，不能执行 count。** 平台只读字段、固定条数的样例和近 30 天的取值，以后也不要为了解数据集发统计查询。

各批定稿后的完整 `clean verify` 都通过，数字见测试报告各节。最近一次（页面美观后）：后端 1822 项，0 失败，23 项按条件跳过；前端三个前缀各 337 项通过。

[调研文档第 7 节](../../reference/dataease-dashboard-generation-research.md)的其他优化项用户说先不动；下一项建议是数据集说明。

## 上线前要做

- 平台库执行 `docs/migrations/20261225-dataease-outline-mysql.sql` 和 `docs/migrations/20261225-dataease-revision-mysql.sql`，缺表时 validate 启动失败。

## 未验证

- 普通账号；其他模型；手机宽度（创作页是桌面两栏布局）；66 镜像上的 `tokenizers` 预检。

## 断电或重启后恢复（Windows 本机）

程序装在 E 盘，数据和代码不受断电影响，但 MySQL 和应用不会自动启动。断电前最好先正常关闭 MySQL：

```powershell
E:\mysql\server\bin\mysqladmin.exe --defaults-file=E:/mysql/root-client.cnf shutdown
```

1. 启动 MySQL，窗口保持打开：

```powershell
E:\mysql\server\bin\mysqld.exe --defaults-file=E:/mysql/my.ini
```

2. 在应用根目录另开一个 PowerShell，设置自助报表连接并启动。登录信息从本机的令牌文件读取，不写入仓库；令牌过期后先更新该文件。不需要仪表盘功能时，只执行 `HF_HOME` 那一行和最后一行：

```powershell
$env:HF_HOME = 'E:/hf-cache'
$t = Get-Content -Raw '<本机令牌文件路径>'
$env:DATAAGENT_DATAEASE_DEV_BI_SESSION = [regex]::Match($t, '(?m)^\s*easyBiSession\s*=\s*(\S+)').Groups[1].Value
$env:DATAAGENT_DATAEASE_DEV_DE_TOKEN = [regex]::Match($t, '(?m)^\s*user\.token\.v\s*=\s*(\S+)').Groups[1].Value
$env:DATAAGENT_DATAEASE_ENABLED = 'true'
$env:DATAAGENT_DATAEASE_SAVE_MODE = 'selfreport'
$env:DATAAGENT_DATAEASE_BASE_URL = 'https://dc.migu.cn/dataease'
$env:DATAAGENT_DATAEASE_PUBLIC_URL = 'https://dc.migu.cn/dataease'
$env:DATAAGENT_DATAEASE_SDAR_URL = 'https://dc.migu.cn/sdar'
$env:DATAAGENT_DATAEASE_TEMPLATES = 'dataease/defaults-selfreport-20261219.json'
$env:DATAAGENT_DATAEASE_USAGE_DASHBOARDS = '0'
java '-Djdk.net.unixdomain.tmpdir=E:/tmp/uds' '-Dfile.encoding=UTF-8' -jar target/agentscope-dataagent-2.0.3-SNAPSHOT-exec.jar --spring.profiles.active=dev --spring.config.additional-location=optional:file:src/main/resources/
```

3. 打开 http://127.0.0.1:8080 。`USAGE_DASHBOARDS=0` 表示不参照已有仪表盘，要恢复默认就不设这一项。

线上测试用的临时驱动程序在系统临时目录，断电后可能丢失；对应场景已有单元测试 `DataEaseOutlinerTest`、`DataEaseOutlineServiceTest`、`DataEaseCanvasEditorTest`、`DataEaseSelfReportSaveTest`。

## 之前的任务

- [合入架构开发分支](CURRENT_TASK-20261224-phase1-merge.md)

## 并行任务 · 口径问数优化（2026-12-26，Claude，已合并到 `develop-2.0`）
spec181、ADR0186（默认日期、普通库取值）：待业务确认 5 处口径冲突，爱看等缺表找数据同事，上线后抽查日表是否取到前日；清单见[指南对照](../../test-reports/20261226-migu-guide-mapping.md)，组合指标 spec182 仍是草稿。 spec180、ADR0185（混合表走组合表）：23 张新表已接入测试知识库，线上步骤见 SESSION_LOG 中的上线资料包；`compute` 拦截不可相加列、点赞沉淀，用户决定暂不做。 spec172（答案带出相关报表）：平台库执行 `docs/migrations/0172-dataset-related-report-mysql.sql` 后，给 13 张表配置报表并真实问数验收。
