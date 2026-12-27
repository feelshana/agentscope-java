# 数据集建仪表盘上线指引

适用于侧栏“数据集建仪表盘”（ARCHITECTURE 14.6a）：用户选自助报表中有权使用的 DataEase 数据集，先定大纲、看预览，点击后生成原生仪表盘，按自助报表编辑器的请求保存到自助报表。本指引只写这项功能在现有发布流程之上要多做的事；打包、BI 入口与代理的通用步骤见[单机发布手册](single-host-release.md)和[BI账号入口上线说明](../integration/bi-account-production.md)。

状态：本地连接线上自助报表实测通过；生产代理、cookie 路径与正式目录尚未现场验收。

## 1. 数据库

平台库新增一张表 `dataagent_dataease_conversation`，保存每次对话所选数据集、所属自助报表项目与保存目录，以及生成的仪表盘 ID、名称、编辑地址，不存 cookie、令牌或数据集数据。生产使用 `DATAAGENT_JPA_DDL_AUTO=validate`，缺表时应用启动失败（`missing table [dataagent_dataease_conversation]`）。

部署新版本前，在平台库执行 [20261220 迁移](../migrations/20261220-dataease-conversation-mysql.sql)。没有已有表要修改、没有数据要搬，可重复执行；末行预期为当前平台库、1、11，出现 STOP 说明连错库，先不要部署。2026-12-20 已在本地平台库结构副本上执行并以 `validate` 启动通过，同一副本删表后启动报上述缺表错误。

先定大纲再生成（spec176）另加一张表 `dataagent_dataease_outline`，每个对话保留最近 20 版大纲，只存标题、字段名和日期设置。部署包含该功能的版本前，在平台库执行 [20261225 迁移](../migrations/20261225-dataease-outline-mysql.sql)，同样只新建表、可重复执行；末行预期为当前平台库、1、5。

生成后的撤销记录再加一张表 `dataagent_dataease_revision`，每个对话保留最近 20 次修改前的仪表盘配置，不存查询结果、cookie 或令牌。同样在部署前执行 [20261225 迁移](../migrations/20261225-dataease-revision-mysql.sql)；末行预期为当前平台库、1、6。

## 2. 配置

写在生产服务器的 `conf/application-prod.yml`（由发布包 `conf/application-prod.yml.example` 复制，样例已含 `dataagent.dataease` 一段）或运行环境变量中，不写入仓库。样例默认值即下表的生产取值，地址变化时用对应环境变量覆盖：

| 变量 | 取值 | 说明 |
|---|---|---|
| `DATAAGENT_DATAEASE_ENABLED` | `true` | 打开功能；关闭时侧栏入口仍在，但接口不可用。 |
| `DATAAGENT_DATAEASE_SAVE_MODE` | `selfreport` | 按自助报表编辑器的请求新建、修改并发布仪表盘。 |
| `DATAAGENT_DATAEASE_BASE_URL` | `https://10.194.6.23/dataease` | 应用服务器调用 DataEase 接口用，可以是内网地址，见下文“经 IP 访问”。 |
| `DATAAGENT_DATAEASE_PUBLIC_URL` | `https://dc.migu.cn/dataease` | 页面里的查看、编辑链接；`BASE_URL` 是内网地址时必须配置，否则浏览器打不开。 |
| `DATAAGENT_DATAEASE_SDAR_URL` | `https://10.194.6.23/sdar` | 自助报表后端，用于取当前用户、可选数据集与管理权限；须是应用服务器能访问的地址。 |
| `DATAAGENT_DATAEASE_TEMPLATES` | `dataease/defaults-selfreport-20261219.json` | 从自助报表编辑器导出的图表模板，已打包在应用内。 |
| `DATAAGENT_DATAEASE_CHECK_VERSION` | `2.10.15` | 与自助报表所用 DataEase 版本一致。 |
| `DATAAGENT_DATAEASE_BI_SESSION_COOKIE` | `easyBiSession`（默认） | 自助报表登录 cookie 名，名称未变时不用设置。 |
| `DATAAGENT_DATAEASE_PROFILE_CONCURRENCY`、`DATAAGENT_DATAEASE_PROFILE_TIMEOUT_SECONDS`、`DATAAGENT_DATAEASE_OUTLINE_WAIT_SECONDS` | `8`、`15`、`20`（默认） | 同时读几个数据集、查一个字段近 30 天取值最多等几秒、出大纲最多等字段和样例几秒；平台不对数据集计数。自助报表查询压力大时调小第一个 |
| `DATAAGENT_DATAEASE_DEV_BI_SESSION`、`DATAAGENT_DATAEASE_DEV_DE_TOKEN` | 留空 | 仅本地开发使用；生产设置会让所有人以同一身份访问自助报表。 |

### 应用服务器经 IP 访问自助报表

生产中应用服务器不经公网域名，直接访问 dc.migu.cn 前面的 nginx（`10.194.6.23`）：`BASE_URL` 为 `https://10.194.6.23/dataease`，`SDAR_URL` 为 `https://10.194.6.23/sdar`；`PUBLIC_URL` 仍为 `https://dc.migu.cn/dataease`，否则页面里的查看、编辑链接会指向 IP，浏览器带不上自助报表登录状态。

nginx 证书通常只签给 dc.migu.cn，用 IP 访问时 Java 会拒绝证书（`No subject alternative names matching IP address`），且请求不带域名，按域名分站点的 nginx 会落到默认站点。上线前在应用服务器上不带 `-k` 核对：

```bash
curl -s -o /dev/null -w "%{http_code}\n" https://10.194.6.23/dataease/de2api/dekey
curl -s -o /dev/null -w "%{http_code}\n" https://10.194.6.23/sdar/
```

- 第一条返回 200、第二条不是 404 或连接失败：按上述 IP 配置即可。
- 报证书错误：`BASE_URL`、`SDAR_URL` 改回 `https://dc.migu.cn/dataease`、`https://dc.migu.cn/sdar`，并在应用服务器 `/etc/hosts` 加一行 `10.194.6.23 dc.migu.cn`。请求仍直连这台 nginx，证书与域名一致，不用改代码。
- 不要为此关闭证书校验。

`selfreport` 模式不使用 DataEase 服务账号与固定操作人，`DATAAGENT_DATAEASE_USERNAME`、`PASSWORD`、`FOLDER_ID`、`OPERATOR_IDS` 不用设置。

`DATAAGENT_DATAEASE_DIRECTORY_ID` 也不用设置。自助报表的目录按项目划分，同一个“默认目录”在不同项目里 ID 不同，所在层级也不同，所以不能用一个固定目录：用户发布时在确认框里从当前项目的目录中选择“保存到”哪里，同一项目下次默认选上次的目录。只有在这项改动之前开始、还没选过目录的对话，第一次保存才会用这个配置。

对话记下开始时所在的项目。用户在自助报表切换项目后，列表和“继续最近的仪表盘”只显示当前项目的仪表盘；打开其他项目的对话会提示先切回该项目。选择数据页写明当前项目，切换后点“刷新”即可；数据集和最近的仪表盘同时变空，通常是登录会话所在的项目变了（项目由自助报表会话决定，本平台不切换），而不是登录失效。

## 3. 同域要求

平台不保存用户的自助报表凭据，而是使用浏览器里已有的登录状态：

- 后端从请求 cookie `easyBiSession` 取自助报表会话，转发给自助报表后端；
- 前端读取 DataEase 页面在本域 localStorage 中保存的 `user.token`，以 `X-DE-TOKEN` 请求头带给后端。

因此应用页面必须和自助报表同一协议、主机和端口，例如部署在 `https://dc.migu.cn/dify/dataagent/`。子域名或其他域名读不到 localStorage；cookie 的 Path 须覆盖应用路径（上线前在浏览器开发者工具核对 `easyBiSession` 的 Path）。用户须在同一浏览器打开过自助报表并登录，页面才有令牌；令牌过期时页面会提示刷新自助报表后重试。

打包时按应用前缀设置 `DATAAGENT_BASE_PATH`（如 `/dify/dataagent/`）。代理剥离前缀、关闭 SSE 缓冲，读超时不小于 600 秒（生成一版仪表盘通常约 1 分钟），示例见 BI 账号入口上线说明。

## 4. 上线后核对

1. 从自助报表进入应用，打开侧栏“数据集建仪表盘”，列表只出现当前用户在自助报表有权使用的数据集。
2. 选一个数据集，拟好大纲后点“生成并发布”，在确认框里选“保存到”的目录：右侧逐图出数，自助报表中所选目录下出现该仪表盘，管理人为当前用户。
3. 管理员在“更多 → 用户对话历史”切到“数据集仪表盘”，能看到这条对话，标题为仪表盘名。
4. 在自助报表切换到另一个项目后，在选择数据页点“刷新”：“当前项目”数据集和目录换成该项目的，之前项目的仪表盘不再列出。
5. 核对完成后，在自助报表中删除用于验证的仪表盘。
