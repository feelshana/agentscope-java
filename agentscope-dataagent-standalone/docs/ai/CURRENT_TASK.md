# 数据集建仪表盘：先定大纲再生成

2026-12-25 · Claude · `develop-2.0`。默认样式和 spec176 的 P1、P2、P3 已分批提交，合并远端 `develop-2.0` 后一起推送。

## 已完成

- 提交 `83f13b9e`（锁定 `tokenizers`）、`525d1c60`（放开数据集数量、只动点名的图）、`1194a7e1`（调研）。
- 默认样式修复：筛选卡、日期标签、默认截至昨天、图例、千分位、增删后补位、样例脱敏。
- [spec176](../specs/176-dataease-outline-first-dashboard.md) 经用户确认，写了 ADR0184，P1 已实现：数据体检、大纲（一键、逐个数据集、点选改、对话改）、日期关联、真实数据预览、点击后生成、规则版大纲、生成后点选修改。
- 线上实测主要流程并修复发现的问题，见[测试报告](../test-reports/20261224-dataease-dashboard-no-reference.md)“先定大纲再生成”。
- 接入真实模型（Deepseek-v4.1-flash）实测并优化：50 多轮对话没有一轮报错；生成后每次修改从约 26 秒降到约 10～12 秒；修复项见同一报告“真实模型实测”。
- 用户要求“做到 P3”，并说明日期只要近 7 天和近 30 天。P2（单图筛选、环比同比、按周按季、拆分、撤销记录存库）和 P3（三套外观、三种版式）已实现，线上看图和编辑器打开核对通过，见同一报告“P2 修改能力与 P3 外观版式”。
- 用户确认 [spec177](../specs/177-dataease-reading-aids-and-asking.md) 后已全部实现：轴范围、最高最低点、平均线、目标线、双轴，由平台拦住会误导的设置；一份能力清单同时用于提示词、推荐说法、“/”清单和拒绝说明。真实模型固定题集 45/45，三套外观和编辑器往返在线上核对通过，见同一报告“读数能力与提问引导”。
- 用户确认 [spec178](../specs/178-dataease-indicator-trend.md) 后已实现指标趋势图：默认大纲第一屏推荐，对话和面板都能改，保存后核对数据列；线上生成、编辑器往返、三套外观、撤销核对通过，见同一报告“指标趋势图”。

## 下一步

1. spec177、spec178 的改动已分批提交到本地 `develop-2.0`，**未推送**；推送要等用户发话。
2. 用普通账号重跑 spec176 第 7 节验收第 1、9、13 条，并看一遍 spec177、spec178 的推荐和改图，这是上线前最大的未知。

spec177 定稿后的完整 `clean verify` 已通过：后端 1755 项，0 失败，23 项按条件跳过；前端三个前缀各 319 项通过。

spec178 定稿后的完整检查：`clean verify` 通过：后端 1776 项，0 失败，23 项按条件跳过；前端三个前缀各 323 项通过。

[调研文档第 7 节](../reference/dataease-dashboard-generation-research.md)的其他优化项用户说先不动；下一项建议是数据集说明。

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

- [合入架构开发分支](archive/CURRENT_TASK-20261224-phase1-merge.md)
