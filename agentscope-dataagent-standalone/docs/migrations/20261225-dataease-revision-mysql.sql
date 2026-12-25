-- 数据集建仪表盘：已生成仪表盘的撤销记录表（spec176 P2，ARCHITECTURE 14.6a）。新版本启动前，在已有 MySQL 平台库执行。
-- 平台库通常为 dataagent_platform；不在上传数据集库 data_agent 执行。整份脚本使用同一连接。
-- 只在表不存在时创建，可重复执行；已有同名表不会重建或修改，请核对末尾的结构输出。
-- 生产使用 DATAAGENT_JPA_DDL_AUTO=validate，缺这张表时应用启动校验会失败。
-- 每个对话保留最近 20 次修改前的仪表盘配置（gzip 压缩）：图表、排版和样式；不存查询结果、cookie 或令牌。

SELECT DATABASE() AS platform_database, VERSION() AS mysql_version;

-- 用平台库特有的 session_history 表确认没有选错库。
SELECT COUNT(*) INTO @has_history
FROM information_schema.tables
WHERE table_schema = DATABASE() AND table_name = 'session_history' AND table_type = 'BASE TABLE';

SET @revision_ddl = IF(@has_history = 1,
'CREATE TABLE IF NOT EXISTS dataagent_dataease_revision (
    conv_key    VARCHAR(320)  NOT NULL,
    version     INT           NOT NULL,
    name        VARCHAR(200)  NOT NULL,
    summary     VARCHAR(500)  NULL,
    definition  LONGBLOB      NOT NULL,
    created_at  DATETIME(6)   NOT NULL,
    PRIMARY KEY (conv_key, version)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci',
'SELECT ''STOP: session_history not found. Check the selected platform database.'' AS warning');
PREPARE revision_stmt FROM @revision_ddl;
EXECUTE revision_stmt;
DEALLOCATE PREPARE revision_stmt;

-- 核对字段定义。预期 6 行。
SELECT column_name, column_type, is_nullable
FROM information_schema.columns
WHERE table_schema = DATABASE() AND table_name = 'dataagent_dataease_revision'
ORDER BY ordinal_position;

-- 最后一行。预期为当前平台库、1、6。若不符合预期或出现 STOP，请先不要部署。
SELECT DATABASE() AS platform_database, @has_history AS has_session_history,
       COUNT(*) AS revision_columns
FROM information_schema.columns
WHERE table_schema = DATABASE() AND table_name = 'dataagent_dataease_revision';
