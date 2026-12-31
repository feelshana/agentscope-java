-- 外部 AI 客户端（MobileWork 等）的接入令牌表（spec184、ADR0187）。新版本启动前，在已有 MySQL 平台库执行。
-- 平台库通常为 dataagent_platform；不在上传数据集库 data_agent 执行。整份脚本使用同一连接。
-- 只在表不存在时创建，可重复执行；已有同名表不会重建或修改，请核对末尾的结构输出。
-- 生产使用 DATAAGENT_JPA_DDL_AUTO=validate，缺这张表时应用启动校验会失败。
-- 表中只存令牌的 SHA-256 摘要，不存令牌本身。

SELECT DATABASE() AS platform_database, VERSION() AS mysql_version;

-- 用平台库特有的 session_history 表确认没有选错库。
SELECT COUNT(*) INTO @has_history
FROM information_schema.tables
WHERE table_schema = DATABASE() AND table_name = 'session_history' AND table_type = 'BASE TABLE';

SET @access_token_ddl = IF(@has_history = 1,
'CREATE TABLE IF NOT EXISTS dataagent_access_token (
    user_id       VARCHAR(128)  NOT NULL,
    token_hash    VARCHAR(64)   NOT NULL,
    created_at    DATETIME(6)   NOT NULL,
    expires_at    DATETIME(6)   NOT NULL,
    last_used_at  DATETIME(6)   NULL,
    PRIMARY KEY (user_id),
    UNIQUE KEY ux_access_token_hash (token_hash)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci',
'SELECT ''STOP: session_history not found. Check the selected platform database.'' AS warning');
PREPARE access_token_stmt FROM @access_token_ddl;
EXECUTE access_token_stmt;
DEALLOCATE PREPARE access_token_stmt;

-- 核对字段定义。预期 5 行。
SELECT column_name, column_type, is_nullable
FROM information_schema.columns
WHERE table_schema = DATABASE() AND table_name = 'dataagent_access_token'
ORDER BY ordinal_position;

-- 预期 2 行：PRIMARY(user_id)、ux_access_token_hash(token_hash)。
SELECT index_name, non_unique, GROUP_CONCAT(column_name ORDER BY seq_in_index) AS indexed_columns
FROM information_schema.statistics
WHERE table_schema = DATABASE() AND table_name = 'dataagent_access_token'
GROUP BY index_name, non_unique
ORDER BY index_name;

-- 最后一行。预期为当前平台库、1、5。若不符合预期或出现 STOP，请先不要部署。
SELECT DATABASE() AS platform_database, @has_history AS has_session_history,
       COUNT(*) AS access_token_columns
FROM information_schema.columns
WHERE table_schema = DATABASE() AND table_name = 'dataagent_access_token';
