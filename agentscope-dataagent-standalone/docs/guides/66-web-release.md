# 66 网页发布安装与交接

本轮为代码交付，未在 66 执行。免发布密码，保留[原 SSH 命令](66-daily-release.md)。无需新增数据库、主机 JRE、证书、Nginx 路径、对外端口或系统服务。

## 1. 开通前

- 截图确认 Docker 26.1.4、Compose 2.27.1、插件、运行镜像和正式容器存在，应用、构建及源码目录可写。安装会创建 `$HOME/dataagent-release`。尚未验证 Maven 镜像、容器到 Git 的连通性、依赖下载及公司的生产审计要求。
- 由有部署权限的账号操作。独立容器可控制宿主机 Docker，须确认公司允许常驻程序代表网页用户执行发布。只允许可信开发者推送可发布分支。内部 HTTP 依赖现有正式应用专用 Docker 网络隔离，不能把不可信容器接入该网络。
- 先让同事完成回归。代码合入 `develop-2.0` 后，按下方顺序操作。第一步只更新部署源码，第二步安装发布程序，第三步才部署应用。已有目标提交时原脚本会跳过重建，处理方式见下文。
- 安装使用原构建流程的 Maven 镜像、运行镜像和缓存，禁止隐式拉镜像。私有仓库需为容器准备有读取权限的 HTTPS 凭据。GitHub SSH 地址自动转换为 HTTPS。内网不同地址可在安装时指定 `DATAAGENT_RELEASE_ORIGIN`，地址不能带密码。需要凭据时按公司规范在 `$HOME/dataagent-release/git-home/.git-credentials` 配置专用只读凭据，目录权限 700，文件 600。该文件为明文，勿复制个人 SSH 目录或把令牌写进命令、仓库和截图。

## 2. 首次安装

在 66 以原部署账号执行。将示例 `alice,bob` 换成实际平台登录名，逗号间不能有空格。只在无人发布时使用已核准的干净源码目录。

```bash
(
  set -eu
  cd "$HOME/dataagent-source/agentscope-java"
  test "$(git symbolic-ref --short HEAD)" = develop-2.0
  test -z "$(git status --porcelain)"
  git fetch origin refs/heads/develop-2.0:refs/remotes/origin/develop-2.0
  git merge --ff-only refs/remotes/origin/develop-2.0
  test "$(git rev-parse HEAD)" = "$(git rev-parse refs/remotes/origin/develop-2.0)"
  bash agentscope-dataagent-standalone/docker/install-release.sh 'alice,bob'
)
```

安装器检查网络标签、目录、运行账号和镜像，在独立仓库取远端历史，使用独立构建容器打包发布程序，启动 Compose 项目 `dataagent66-release`，检查容器内部监听。最后仅更新正式 `runtime.env` 的发布相关配置。不会替换应用。若失败先看终端错误，不要继续发布。配置变更在正式应用容器重建后生效。

```bash
bash "$HOME/dataagent-source/agentscope-java/agentscope-dataagent-standalone/docker/deploy-formal.sh"
```

若应用已是相同提交并跳过，优先等下次真实发布。需要立即生效时，在维护窗口核对当前镜像与配置一致后使用下面的命令重建同版应用。期间有短暂中断，单纯 restart 不会重读 env，直接 Compose 重建没有升级脚本的自动恢复保障。

```bash
(
  set -eu
  cd /data/dataagent/formal-app
  exec 7>>.deploy.lock
  flock -n 7
  test "$(sudo docker inspect -f '{{.Image}}' dataagent66-formal-app-app-1)" = "$(sed -n 's/^APP_IMAGE=//p' compose.env)"
  sudo docker compose -p dataagent66-formal-app --env-file compose.env -f compose.yml up -d --no-deps --pull never --wait --wait-timeout 240 app
)
```

### 已安装的环境升级到全分支选择

网页发布只更新业务应用。若旧页面获取分支超时，先在 66 用原部署账号执行以下命令升级独立发布器。确认当前没有发布任务，执行期间不要发起其他发布。仅对推送人员受信任的仓库启用全分支。

```bash
(
  set -eu
  cd "$HOME/dataagent-source/agentscope-java/agentscope-dataagent-standalone"
  DATAAGENT_SOURCE_BRANCH=develop-2.0 DATAAGENT_GIT_NETWORK=direct bash docker/update-source.sh
  users="$(sed -n 's/^DATAAGENT_RELEASE_USERS=//p' /data/dataagent/formal-app/runtime.env)"
  DATAAGENT_RELEASE_BRANCHES='*' bash docker/install-release.sh "$users"
)
```

此操作复用已配置的登录名和内部密钥，只替换独立发布容器。若首次使用了自定义 `DATAAGENT_RELEASE_ORIGIN` 或构建镜像，升级时沿用原值。重新进入旧版发布页，此时空请求已能读取安装时拉取的本地分支。选择 `develop-2.0`，检查更新，核对提交和风险后部署主应用。等应用健康后刷新网页，确认可手输分支并直接检查。

## 3. 登录访问

正常从 BI 登录，账号在配置名单（`DATAAGENT_RELEASE_USERS`）内的用户直接进入「更多 → 版本发布」即可查看状态、日志和执行发布，无需额外发布密码或浏览器登记。调整名单时重新执行 `install-release.sh '账号1,账号2'` 并重建应用容器生效。

## 4. 日常操作

首次安装或重装时，独立仓库拉取默认最多等 30 分钟，可通过 `DATAAGENT_INSTALL_FETCH_TIMEOUT` 指定秒数（至少 60）。日常网页手动刷新分支最多等 Git 180 秒，检查更新时后台拉取目标分支最多 10 分钟。对比完成后有 5 分钟确认，慢网拉取不占确认时间。

- 默认填入 `develop-2.0`。可从本地候选中选择，也可直接输入完整分支名（例如 `feature/metric-ontology`）并点击「检查更新」。无需等待列表刷新。请勿填写 origin 前缀、提交号或仓库地址。变更分支后须重新检查。
- 「刷新分支」后台读取远端，成功后替换候选，失败保留原列表。列表仅供选择，实际检查始终从远端拉取指定分支。新安装默认 `DATAAGENT_RELEASE_BRANCHES='*'`，仅接受服务端校验通过的远程分支名。需要限制发布范围时安装时显式指定，例如 `DATAAGENT_RELEASE_BRANCHES='develop-2.0,feature/*'`。全量通配符必须单独使用。已有安装继续遵守原配置。
- 先检查变更和迁移 SQL，需要时由人单独执行 SQL。确认后发布检查时的完整提交。若目标分支尚无发布页面，部署成功后入口会消失，后续使用 SSH 回主线。
- 构建失败保留原服务。替换失败会尝试恢复原镜像，结果核实后显示原版本是否健康。手动回退只换应用镜像，数据库、配置和文件保持原状。失联先等健康检查，持续失联用 SSH 看现状，不要盲目重复发布。
- 新版本启动失败后，进入「版本发布 → 发布历史」，打开对应记录，在「日志来源」中选择「启动失败日志」。这里显示恢复旧版前采集的候选容器最后 150 行。仅在该批次留有文件时显示。预检、编译失败或未采集到日志时，先查同一记录的「发布日志」。此前未关联批次的历史文件仍在服务器上查阅。
- 发布器、控制脚本或名单变化后，重新用已审核代码执行安装。普通业务更新不用重装。安装版本保存在 `~/dataagent-release/worker.*`，当前路径记录在 `current-worker`，安装目录不属于应用镜像的自动清理范围。历史摘要在 `state/history.json`。操作详情和日志见[设计说明](../design/20261220-version-release-tech-spec.md)。
- 停用前确认没有发布任务，执行下列操作仅停止发布程序。正式应用移除 runtime.env 中的三项发布配置并在维护窗口重建后，入口隐藏。保留历史和原 SSH 渠道。

```bash
stage="$(cat "$HOME/dataagent-release/current-worker")"
sudo docker compose -p dataagent66-release --env-file "$stage/worker.env" -f "$stage/compose.release.yml" stop deployer
```
