-- 数据集建仪表盘（DataEase 对话仪表盘，ARCHITECTURE 14.6a）对话记录表。新版本启动前，在已有 MySQL 平台库执行。
-- 平台库通常为 dataagent_platform；不在上传数据集库 data_agent 执行。整份脚本使用同一连接。
-- 只在表不存在时创建，可重复执行；已有同名表不会重建或修改，请核对末尾的结构输出。
-- 生产使用 DATAAGENT_JPA_DDL_AUTO=validate，缺这张表时应用启动校验会失败。
-- 表中只存对话所选数据集、所属自助报表项目与保存目录、生成的仪表盘 ID/名称/编辑地址，不存 cookie、令牌或数据集数据。

SELECT DATABASE() AS platform_database, VERSION() AS mysql_version;

-- 用平台库特有的 session_history 表确认没有选错库。
SELECT COUNT(*) INTO @has_history
FROM information_schema.tables
WHERE table_schema = DATABASE() AND table_name = 'session_history' AND table_type = 'BASE TABLE';

SET @dataease_ddl = IF(@has_history = 1,
'CREATE TABLE IF NOT EXISTS dataagent_dataease_conversation (
    conv_key         VARCHAR(320)  NOT NULL,
    user_id          VARCHAR(128)  NOT NULL,
    conversation_id  VARCHAR(128)  NOT NULL,
    datasets         TEXT          NOT NULL,
    dashboard_id     VARCHAR(64)   NULL,
    dashboard_name   VARCHAR(191)  NULL,
    edit_url         VARCHAR(512)  NULL,
    org_id           VARCHAR(64)   NULL,
    directory_id     VARCHAR(64)   NULL,
    directory_name   VARCHAR(512)  NULL,
    updated_at       DATETIME(6)   NOT NULL,
    PRIMARY KEY (conv_key),
    KEY ix_dataease_conv_user (user_id, updated_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci',
'SELECT ''STOP: session_history not found. Check the selected platform database.'' AS warning');
PREPARE dataease_stmt FROM @dataease_ddl;
EXECUTE dataease_stmt;
DEALLOCATE PREPARE dataease_stmt;

-- 核对字段定义。预期 11 行。
SELECT column_name, column_type, is_nullable
FROM information_schema.columns
WHERE table_schema = DATABASE() AND table_name = 'dataagent_dataease_conversation'
ORDER BY ordinal_position;

-- 预期 2 行：PRIMARY(conv_key)、ix_dataease_conv_user(user_id,updated_at)。
SELECT index_name, non_unique, GROUP_CONCAT(column_name ORDER BY seq_in_index) AS indexed_columns
FROM information_schema.statistics
WHERE table_schema = DATABASE() AND table_name = 'dataagent_dataease_conversation'
GROUP BY index_name, non_unique
ORDER BY index_name;

-- 最后一行。预期为当前平台库、1、11。若不符合预期或出现 STOP，请先不要部署。
SELECT DATABASE() AS platform_database, @has_history AS has_session_history,
       COUNT(*) AS dataease_columns
FROM information_schema.columns
WHERE table_schema = DATABASE() AND table_name = 'dataagent_dataease_conversation';
