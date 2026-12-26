# 数据集建仪表盘：先定大纲再生成

2026-12-25 · Claude · `develop-2.0`。默认样式和 spec176 的 P1、P2、P3 已分批提交，合并远端 `develop-2.0` 后一起推送。

## 已完成

- 提交 `83f13b9e`（锁定 `tokenizers`）、`525d1c60`（放开数据集数量、只动点名的图）、`1194a7e1`（调研）。
- 默认样式修复：筛选卡、日期标签、默认截至昨天、图例、千分位、增删后补位、样例脱敏。
- [spec176](../specs/176-dataease-outline-first-dashboard.md) 经用户确认，写了 ADR0184，P1 已实现：数据体检、大纲（一键、逐个数据集、点选改、对话改）、日期关联、真实数据预览、点击后生成、规则版大纲、生成后点选修改。
- 线上实测主要流程并修复发现的问题，见[测试报告](../test-reports/20261224-dataease-dashboard-no-reference.md)“先定大纲再生成”。
- 接入真实模型（Deepseek-v4.1-flash）实测并优化：50 多轮对话没有一轮报错；生成后每次修改从约 26 秒降到约 10～12 秒；修复项见同一报告“真实模型实测”。
- 用户要求“做到 P3”，并说明日期只要近 7 天和近 30 天。P2（单图筛选、环比同比、按周按季、拆分、撤销记录存库）和 P3（三套外观、三种版式）已实现，线上看图和编辑器打开核对通过，见同一报告“P2 修改能力与 P3 外观版式”。

## 下一步

1. 用普通账号重跑 spec176 第 7 节验收第 1、9、13 条，这是上线前最大的未知。
2. 按 spec176 第 7 节做固定题集的效果评测。

合并后的完整 `clean verify` 已通过：后端 1723 项，0 失败，23 项按条件跳过；前端三个前缀各 309 项。

## 上线前要做

- 平台库执行 `docs/migrations/20261225-dataease-outline-mysql.sql` 和 `docs/migrations/20261225-dataease-revision-mysql.sql`，缺表时 validate 启动失败。

## 未验证

- 普通账号；其他模型；在自助报表编辑器里改动后保存再回来对话；66 镜像上的 `tokenizers` 预检。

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

- [合入架构开发分支](archive/CURRENT_TASK-20261224-phase1-merge.md)

## 并行任务 · 默认日期统一、提示词按需给、普通库取值（spec178，ADR0186，2026-12-26，Claude，已提交）
前三批代码完成，结果见 SESSION_LOG。第四批只写了[指南对照清单](../test-reports/20261226-migu-guide-mapping.md)和组合指标草稿（spec179）；清单第一部分已写入测试知识库并发布（第 39 版）。待用户：5 处口径冲突由业务确认；爱看等缺表找数据同事；上线后抽查日表是否取到前日（本机数据停在 12 月 5 日）。

## 并行任务 · 汇总与明细混合的表走维度组合表（spec177，ADR0185，2026-12-26，Claude）
已完成并合并到 `develop-2.0`。23 张新表已全部接入测试知识库（第 36 版，62 题回归 60 过），结果见 SESSION_LOG。待办：`compute` 拦截不可相加列的合计与占比，用户决定暂不处理；待业务和数据方答复的问题见方案文档第 9 节。

## 并行任务 · 人配叫法优先、表说明只留一种写法（2026-12-26，Claude）
已完成，与 spec177 同一次提交；`check.py full` 1597 项通过（23 项条件测试跳过）。测试知识库已发布第 37 版。结果见 SESSION_LOG。用户决定暂不做点赞沉淀。

## 并行任务 · 答案带出相关报表（spec172，2026-12-23，Claude）
本地已实现并通过测试。待用户：平台库执行 `docs/migrations/0172-dataset-related-report-mysql.sql`，发布后给 13 张表配置报表并真实问数验收；新表与 5 个视图方案未定，不在范围内。
