#!/usr/bin/env bash
# Install only the web release worker. Never deploy or restart the application here.
set +x
set -Eeuo pipefail
umask 077
fail() { echo "安装未完成：$*" >&2; exit 1; }
base=/data/dataagent/formal-app
private="$base/.release"
root="$HOME/dataagent-release"
build="$HOME/dataagent-build"
here="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd -P)"
module="$(dirname "$here")"
[[ "$HOME" =~ ^/home/[A-Za-z0-9_.-]+$ && "$module" =~ ^/[A-Za-z0-9_./-]+$ ]] || fail '请使用正式部署账号和标准源码路径'
[[ ! -L "$base" && ! -L "$root" && ! -L "$private" && -w "$base" &&
    "$(cat "$base/.dataagent-app")" == "$base|dataagent66-formal-app" ]] || fail '请核实正式环境目录'
exec 7>>"$base/.deploy.lock"
flock -n 7 || fail '正在发布，请稍后重试'
[[ $# == 1 && "$1" =~ ^[a-zA-Z0-9_.@-]{1,96}(,[a-zA-Z0-9_.@-]{1,96})*$ ]] || fail '参数为发布人的平台登录名，逗号分隔'
users="$1"
patterns="${DATAAGENT_RELEASE_BRANCHES-*}"
[[ "$patterns" == '*' || "$patterns" =~ ^[a-zA-Z0-9_./-]+\*?(,[a-zA-Z0-9_./-]+\*?)*$ ]] || fail '无效分支范围'
fetch_timeout="${DATAAGENT_INSTALL_FETCH_TIMEOUT:-1800}"
[[ "$fetch_timeout" =~ ^[0-9]+$ ]] && (( fetch_timeout >= 60 )) || fail '无效拉取超时时间'
d() { sudo docker "$@"; }
value() {
    [[ "$(grep -c "^$1=" "$base/compose.env")" == 1 ]] || fail "缺少配置 $1"
    sed -n "s/^$1=//p" "$base/compose.env"
}
network="$(value DB_NETWORK)"
cache="$(value APP_CACHE)"
socket=/var/run/docker.sock
plugin=/usr/libexec/docker/cli-plugins/docker-compose
runtime=dataagent/runtime:20261128-wren018
builder="${DATAAGENT_BUILDER_IMAGE:-m.daocloud.io/docker.io/library/maven@sha256:f58d59b6273e785ac0a4477f6e9b5ba1d7731c75b906c0f7b34076f1851318cc}"
[[ "$(value APP_BASE)" == "$base" && "$(value DB_MODE)" == external && "$(value APP_PORT)" == 18080 &&
    "$(value APP_UID)" == "$(id -u)" && -x "$plugin" && -S "$socket" && -d "$cache/hub" &&
    -w "$build" && -w "$base/runtime.env" && ! -L "$base/runtime.env" ]] || fail '正式账号、缓存、插件或目录不符'
[[ "$(d network inspect -f '{{index .Labels "dataagent.rehearsal.base"}}' "$network")" == "$base" ]] || fail '应用专用网络不符'
d image inspect "$runtime" "$builder" >/dev/null || fail '缺少已验收的 runtime 或 Maven 构建镜像'
origin="$(cd "$module" && git config --get remote.origin.url)"
origin="${DATAAGENT_RELEASE_ORIGIN:-$origin}"
if [[ "$origin" == git@github.com:* ]]; then origin="https://github.com/${origin#git@github.com:}"; fi
[[ "$origin" =~ ^https://[a-zA-Z0-9.-]+(:[0-9]+)?/[a-zA-Z0-9_./-]+$ ]] || fail '请配置不含凭据的 HTTPS 仓库地址'
mkdir -p "$root"/{source,state,git-home} "$private" "$build/cache"
chmod 700 "$root" "$private"
[[ ! -L "$private/secret" ]] || fail '内部密钥文件无效'
if [[ ! -e "$private/secret" ]]; then
    od -An -N32 -tx1 /dev/urandom | tr -d ' \n' > "$private/secret"
fi
[[ ! -L "$private/secret" && "$(cat "$private/secret")" =~ ^[a-f0-9]{64}$ ]] || fail '内部密钥异常'
chmod 600 "$private/secret"
if [[ -f "$root/git-home/.git-credentials" ]]; then
    chmod 600 "$root/git-home/.git-credentials"
    printf '[credential]\n\thelper = store --file=%s/git-home/.git-credentials\n' "$root" > "$root/git-home/.gitconfig"
fi
uid="$(id -u):$(id -g)"
# Bootstrap a dedicated checkout directly from the remote, never from a shallow SSH workspace.
git_args=(--user "$uid" --network "$network" --mount "type=bind,source=$root/source,target=$root/source"
    --mount "type=bind,source=$root/git-home,target=$root/git-home,readonly"
    -e "HOME=$root/git-home" -e GIT_TERMINAL_PROMPT=0 -e "ORIGIN=$origin" -e "FETCH_TIMEOUT=$fetch_timeout" -w "$root/source")
echo "正在初始化发布专用仓库（首次拉取超时上限 ${fetch_timeout} 秒）…"
d run --rm --pull never "${git_args[@]}" --entrypoint bash "$runtime" -ec '
    unset HTTP_PROXY HTTPS_PROXY ALL_PROXY http_proxy https_proxy all_proxy
    if [[ ! -d .git ]]; then
        git init -q
        git remote add origin "$ORIGIN"
    fi
    [[ "$(git config --get remote.origin.url)" == "$ORIGIN" ]]
    timeout "$FETCH_TIMEOUT" git fetch --no-tags --progress origin "+refs/heads/*:refs/remotes/origin/*"
    if ! git rev-parse --verify HEAD >/dev/null 2>&1; then git checkout --detach refs/remotes/origin/develop-2.0; fi
    [[ -z "$(git status --porcelain --ignored)" ]]
' || fail '请检查容器 Git 网络、远端地址和只读凭据'
stage="$(mktemp -d "$root/worker.XXXXXX")"
mkdir "$stage/docker"
cp "$here"/{deploy-formal.sh,release-retention.sh,build-from-source.sh,build-in-container.sh,build-maven-settings.xml,application.Dockerfile,application-entrypoint.sh,formal-app.py,rehearsal-app.sh,database-preflight.py,compose.rehearsal-app.yml} "$stage/docker/"
# Reuse the existing Maven cache and pinned builder. No credentials or Docker socket in the build.
exec 9>>"$build/build.lock"
flock -n 9 || fail '构建目录正在使用'
d run --rm --pull never --user "$uid" -e HOME=/tmp -e MAVEN_CONFIG=/cache/maven \
    --mount "type=bind,source=$build/cache,target=/cache" \
    --mount "type=bind,source=$module/deployer,target=/module,readonly" \
    --mount "type=bind,source=$stage,target=/out" --entrypoint bash "$builder" -ec '
        mkdir /tmp/worker
        cp -r /module/pom.xml /module/src /tmp/worker/
        cd /tmp/worker
        mvn -B -ntp -Dmaven.repo.local=/cache/maven/repository -s /out/docker/build-maven-settings.xml -DskipTests package
        cp target/dataagent-deployer.jar /out/
    '
exec 9>&-
user_list="$(printf '%s' "$users" | sed 's/,/","/g')"
branch_list="$(printf '%s' "$patterns" | sed 's/,/","/g')"
cat > "$stage/config.json" <<EOF
{
  "Listen":"0.0.0.0:18090", "SecretFile":"$private/secret",
  "State":"$root/state", "Repo":"$root/source", "Origin":"$origin",
  "Control":"$stage", "Base":"$base", "Build":"$build", "DockerRoot":"/",
  "Users":["$user_list"], "Branches":["$branch_list"],
  "MinFreeMiB":10240, "Write":true
}
EOF
# The root overlay reports space on the Docker storage filesystem.
socket_group="$(stat -c %g "$socket")"
cp "$here/compose.release.yml" "$stage/"
# Sudo may discard environment variables. Supply only non-secret interpolation values.
printf '%s\n' "RELEASE_STAGE=$stage" "RELEASE_ROOT=$root" "APP_ROOT=$base" "BUILD_ROOT=$build" \
    "APP_CACHE=$cache" "WORKER_USER=$uid" "SOCKET_GROUP=$socket_group" "APP_NETWORK=$network" \
    "RUNTIME_IMAGE=$runtime" "COMPOSE_PLUGIN=$plugin" "BUILDER_IMAGE=$builder" > "$stage/worker.env"
d compose -p dataagent66-release --env-file "$stage/worker.env" -f "$stage/compose.release.yml" \
    up -d --pull never --wait --wait-timeout 60
tmp="$(mktemp "$base/runtime.env.XXXXXX")"
sed '/^DATAAGENT_RELEASE_\(URL\|SECRET_FILE\|USERS\|STORE\|PASSWORD_FILE\)=/d' "$base/runtime.env" > "$tmp"
printf '\nDATAAGENT_RELEASE_USERS=%s\nDATAAGENT_RELEASE_URL=http://dataagent-deployer:18090\nDATAAGENT_RELEASE_SECRET_FILE=%s/secret\n' "$users" "$private" >> "$tmp"
mv -T -- "$tmp" "$base/runtime.env"
printf '%s\n' "$stage" > "$root/current-worker"
printf '发布分支范围：%s\n' "$patterns"
echo '发布程序已启动。应用配置在下一次重建应用容器时生效，本次没有重启智能分析。'
