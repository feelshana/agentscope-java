# 66 分析云资源群组同步

适用 [spec161](../specs/161-iam-group-knowledge-access.md) 和 [ADR0183](../adr/0183-iam-resource-group-sync.md)。应用使用独立的只读 IAM 连接。群组授权保存在智能分析平台，分析云的资源权限不随成员同步导入。

## 1. 切换前

平台库已有 [0162](../migrations/0162-iam-group-access-mysql.sql) 的三张表时，无需改表。首次切换前在平台库查看存量。

```sql
SELECT
  (SELECT COUNT(*) FROM dataagent_iam_group) AS groups_total,
  (SELECT COUNT(*) FROM dataagent_iam_group_member) AS memberships,
  (SELECT COUNT(*) FROM dataagent_knowledge_base_group_grant) AS grants_total;
```

三项为零时直接继续。若用过旧版，先核对每个主题的旧群组授权并在「成员与权限」撤销，记录需要重新授予的业务群组及角色。新旧目录的群组 ID 可能重合。切换期间暂停群组授权，核对新目录后再按组名、成员和业务范围授权。新应用遇到未撤销的旧授权会停止同步并保留原数据。

IAM 账号需要能读取 `iam.resource_permission_group(id, group_name)`、`iam.group_user_relation(group_id, user_id)`、`iam.user(id, account_name)`。已有 BI 用户同步账号是否可用，取决于它对前两张表的读权限。用拟配置的只读账号在 IAM 执行以下查询，对照分析云页面。仅显示群名与人数。

```sql
SELECT g.id, g.group_name,
       COUNT(DISTINCT r.user_id) AS members,
       COUNT(DISTINCT u.id) AS matched_users,
       COUNT(DISTINCT NULLIF(LOWER(TRIM(u.account_name)), '')) AS accounts
FROM iam.resource_permission_group g
LEFT JOIN iam.group_user_relation r ON r.group_id = g.id
LEFT JOIN iam.`user` u ON u.id = r.user_id
GROUP BY g.id, g.group_name
ORDER BY g.id DESC;
```

## 2. 在发布应用前配置

使用 66 原部署账号，在无人发布时编辑正式应用的 `runtime.env`，保留原有设置和文件权限。应用容器需能访问 IAM MySQL。不要把私有配置、密码或完整连接串放进代码、聊天或日志。

```bash
cd /data/dataagent/formal-app
grep -E '^DATAAGENT_IAM_' runtime.env | cut -d= -f1
vi runtime.env
```

每个键保留一行。将示例值改为实际地址和只读账号。密码可用单引号包住，避免 Compose 展开其中的美元符号。含单引号时按 Compose env 文件规则转义。

```dotenv
DATAAGENT_IAM_JDBC_URL=jdbc:mysql://<IAM主机>:<端口>/iam
DATAAGENT_IAM_USERNAME=<只读账号>
DATAAGENT_IAM_PASSWORD='<密码>'
```

默认每天北京时间 03:00 同步。可选设置 `DATAAGENT_IAM_SYNC_CRON=-` 暂停定时任务，手动同步仍可用。无需额外安装 cron，也无需更改发布器、BI 六表任务或平台库连接。

在「更多 → 版本发布」检查 `develop-2.0`，确认目标提交包含本次修复，再开始部署。新建的应用容器会读取配置。单纯重启进程不重读 env 文件。若已部署同一提交后才补配，按 [同版容器重建流程](66-web-release.md#2-首次安装) 在维护窗口操作。

## 3. 验收

1. 等发布成功且服务健康，用全局管理员打开「分析主题 → 成员与权限 → 分析云群组」，点「立即同步」。该操作刷新所有主题共用的群组目录，不会自动添加授权。
2. 核对更新时间、群组数和成员数。找不到用户、账号空白、超长或不唯一的成员会被跳过并计数。对比时以当前源库为准。有差异先查原因再授权。
3. 选择测试主题和已核实的群组，先授予「问数」，用仅从该组获得权限的普通账号验证；撤销后复查。公开主题、个人授权、其他群组授权和全局管理员角色可能让账号继续可见。
4. 次日 03:00 后核对更新时间。运行日志按 `[iam-sync] actor=scheduler` 定位。应用停机错过任务或同步失败时由管理员手动补做。失败期间仍按上次成功快照鉴权，紧急撤权可直接撤销主题的群组授权。

## 回退注意事项

旧版会读取项目群组。已授权资源群组后需先核对并撤销相关群组授权，再停用 IAM 连接并回退应用。切勿用旧版「立即同步」覆盖已授权的资源群组目录。个人授权保持独立。
