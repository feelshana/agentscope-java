# 数据集建仪表盘上线指引

适用于侧栏“数据集建仪表盘”（ARCHITECTURE 14.6a）：用户选自助报表中有权使用的 DataEase 数据集，经对话生成原生仪表盘，按自助报表编辑器的请求保存到自助报表。本指引只写这项功能在现有发布流程之上要多做的事；打包、BI 入口与代理的通用步骤见[单机发布手册](single-host-release.md)和[BI账号入口上线说明](../integration/bi-account-production.md)。

状态：本地连接线上自助报表实测通过；生产代理、cookie 路径与正式目录尚未现场验收。

## 1. 数据库

平台库新增一张表 `dataagent_dataease_conversation`，保存每次对话所选数据集与生成的仪表盘 ID、名称、编辑地址，不存 cookie、令牌或数据集数据。生产使用 `DATAAGENT_JPA_DDL_AUTO=validate`，缺表时应用启动失败（`missing table [dataagent_dataease_conversation]`）。

部署新版本前，在平台库执行 [20261220 迁移](../migrations/20261220-dataease-conversation-mysql.sql)。没有已有表要修改、没有数据要搬，可重复执行；末行预期为当前平台库、1、8，出现 STOP 说明连错库，先不要部署。2026-12-20 已在本地平台库结构副本上执行并以 `validate` 启动通过，同一副本删表后启动报上述缺表错误。

## 2. 配置

在外置的生产配置或运行环境变量中设置，不写入仓库：

| 变量 | 取值 | 说明 |
|---|---|---|
| `DATAAGENT_DATAEASE_ENABLED` | `true` | 打开功能；关闭时侧栏入口仍在，但接口不可用。 |
| `DATAAGENT_DATAEASE_SAVE_MODE` | `selfreport` | 按自助报表编辑器的请求新建、修改并发布仪表盘。 |
| `DATAAGENT_DATAEASE_BASE_URL` | 服务端可访问的 DataEase 地址 | 应用服务器调用 DataEase 接口用，可以是内网地址。 |
| `DATAAGENT_DATAEASE_PUBLIC_URL` | `https://dc.migu.cn/dataease` | 页面里的查看、编辑链接；`BASE_URL` 是内网地址时必须配置，否则浏览器打不开。 |
| `DATAAGENT_DATAEASE_SDAR_URL` | `https://dc.migu.cn/sdar` | 自助报表后端，用于取当前用户、可选数据集与管理权限；须是应用服务器能访问的地址。 |
| `DATAAGENT_DATAEASE_TEMPLATES` | `dataease/defaults-selfreport-20261219.json` | 从自助报表编辑器导出的图表模板，已打包在应用内。 |
| `DATAAGENT_DATAEASE_DIRECTORY_ID` | 生产自助报表目录 ID | 新建仪表盘放入的目录；开发验证用的目录不一定适用于生产，上线前与自助报表管理员确认。 |
| `DATAAGENT_DATAEASE_CHECK_VERSION` | `2.10.15` | 与自助报表所用 DataEase 版本一致。 |
| `DATAAGENT_DATAEASE_BI_SESSION_COOKIE` | `easyBiSession`（默认） | 自助报表登录 cookie 名，名称未变时不用设置。 |
| `DATAAGENT_DATAEASE_DEV_BI_SESSION`、`DATAAGENT_DATAEASE_DEV_DE_TOKEN` | 留空 | 仅本地开发使用；生产设置会让所有人以同一身份访问自助报表。 |

`selfreport` 模式不使用 DataEase 服务账号与固定操作人，`DATAAGENT_DATAEASE_USERNAME`、`PASSWORD`、`FOLDER_ID`、`OPERATOR_IDS` 不用设置。

## 3. 同域要求

平台不保存用户的自助报表凭据，而是使用浏览器里已有的登录状态：

- 后端从请求 cookie `easyBiSession` 取自助报表会话，转发给自助报表后端；
- 前端读取 DataEase 页面在本域 localStorage 中保存的 `user.token`，以 `X-DE-TOKEN` 请求头带给后端。

因此应用页面必须和自助报表同一协议、主机和端口，例如部署在 `https://dc.migu.cn/dify/dataagent/`。子域名或其他域名读不到 localStorage；cookie 的 Path 须覆盖应用路径（上线前在浏览器开发者工具核对 `easyBiSession` 的 Path）。用户须在同一浏览器打开过自助报表并登录，页面才有令牌；令牌过期时页面会提示刷新自助报表后重试。

打包时按应用前缀设置 `DATAAGENT_BASE_PATH`（如 `/dify/dataagent/`）。代理剥离前缀、关闭 SSE 缓冲，读超时不小于 600 秒（生成一版仪表盘通常约 1 分钟），示例见 BI 账号入口上线说明。

## 4. 上线后核对

1. 从自助报表进入应用，打开侧栏“数据集建仪表盘”，列表只出现当前用户在自助报表有权使用的数据集。
2. 选一个数据集新开创作页，生成一版仪表盘：右侧逐图出数，自助报表“仪表盘配置”目录中出现该仪表盘，管理人为当前用户。
3. 管理员在“更多 → 用户对话历史”切到“数据集仪表盘”，能看到这条对话，标题为仪表盘名。
4. 核对完成后，在自助报表中删除用于验证的仪表盘。
