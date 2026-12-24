# 对话生成 DataEase 仪表盘

2026-12-24 · Claude · `develop-2.0`，代码已提交到本地，未推送。

## 已完成

- `83f13b9e` 锁定 `tokenizers`，避免全新安装 Wren 后问答召回报错。
- `525d1c60` 放开数据集数量；对话修改只动点名的图，不支持的要求保存前拒绝。线上 4 张测试仪表盘已复测，见[测试报告](../test-reports/20261224-dataease-dashboard-no-reference.md)。
- 业界调研与改进方案：[dataease-dashboard-generation-research.md](../reference/dataease-dashboard-generation-research.md)。

## 下一步（待用户确认）

1. 第一步：修掉筛选按钮被截、日期重叠、当天数据不全、删图留白等默认样式问题（修缺陷，不写 spec）。
2. 在大模型服务页面配置模型，实测平台助手的真实对话；此前描述都由测试者代写。
3. 第二步起（数据摘要与分析大纲、主题、更多修改能力）先写 spec，确认后再写代码。

## 未验证

- 平台模型的选图、选字段和多轮修改；非管理员账号；完整 `clean verify`；66 镜像上的 `tokenizers` 预检。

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

线上测试用的临时驱动程序在系统临时目录，断电后可能丢失；对应场景已有单元测试 `DataEaseCanvasEditorTest`、`DataEaseSelfReportSaveTest`。

## 之前的任务

- [合入架构开发分支](archive/CURRENT_TASK-20261224-phase1-merge.md)
