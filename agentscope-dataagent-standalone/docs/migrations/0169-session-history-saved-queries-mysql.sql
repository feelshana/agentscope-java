-- spec167 / ADR0169  历史会话与个人收藏。新版本启动前，在已有 MySQL 平台库执行。
-- 先核对当前库（通常为 dataagent_platform），备份结构与数据，整份脚本使用同一连接。
-- 不在上传数据集库 data_agent 执行。只补缺失的列、索引和表，不删除或改写存量业务数据。
-- DDL 会隐式提交，建议低峰执行。已有同名对象不会重建，请核对末尾的结构输出。

SELECT DATABASE() AS platform_database, VERSION() AS mysql_version;

SELECT COUNT(*) INTO @has_history
FROM information_schema.tables
WHERE table_schema = DATABASE() AND table_name = 'session_history' AND table_type = 'BASE TABLE';

SELECT CONCAT_WS(', ',
    IF(COUNT(CASE WHEN column_name = 'custom_title' THEN 1 END) = 0,
       'ADD COLUMN custom_title VARCHAR(160) NULL', NULL),
    IF(COUNT(CASE WHEN column_name = 'title_source' THEN 1 END) = 0,
       'ADD COLUMN title_source VARCHAR(16) NULL', NULL),
    IF(COUNT(CASE WHEN column_name = 'pinned' THEN 1 END) = 0,
       'ADD COLUMN pinned BIT(1) NULL', NULL),
    IF(COUNT(CASE WHEN column_name = 'pinned_at_ms' THEN 1 END) = 0,
       'ADD COLUMN pinned_at_ms BIGINT NULL', NULL),
    IF(NOT EXISTS (SELECT 1 FROM information_schema.statistics
                   WHERE table_schema = DATABASE() AND table_name = 'session_history'
                     AND index_name = 'ix_session_history_pinned'),
       'ADD INDEX ix_session_history_pinned (pinned, pinned_at_ms)', NULL)
) INTO @history_changes
FROM information_schema.columns
WHERE table_schema = DATABASE() AND table_name = 'session_history';

SET @history_ddl = IF(@has_history = 1 AND @history_changes <> '',
    CONCAT('ALTER TABLE session_history ', @history_changes), 'SELECT ''SKIP session_history'' AS step');
PREPARE history_stmt FROM @history_ddl;
EXECUTE history_stmt;
DEALLOCATE PREPARE history_stmt;

SET @saved_ddl = IF(@has_history = 1,
'CREATE TABLE IF NOT EXISTS saved_query (
    id                 VARCHAR(64)   NOT NULL,
    user_id            VARCHAR(128)  NOT NULL,
    agent_id           VARCHAR(64)   NOT NULL,
    title              VARCHAR(160)  NOT NULL,
    question           VARCHAR(4000) NOT NULL,
    group_id           VARCHAR(128)  NULL,
    group_name         VARCHAR(160)  NULL,
    needs_selection    BIT(1)        NULL,
    source_session_key VARCHAR(255)  NULL,
    source_answer_id   VARCHAR(128)  NOT NULL,
    created_at_ms      BIGINT        NOT NULL,
    updated_at_ms      BIGINT        NOT NULL,
    last_used_at_ms    BIGINT        NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uq_saved_answer (user_id, agent_id, source_answer_id),
    KEY ix_saved_recent (user_id, agent_id, last_used_at_ms)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci',
'SELECT ''STOP: session_history not found. Check the selected platform database.'' AS warning');
PREPARE saved_stmt FROM @saved_ddl;
EXECUTE saved_stmt;
DEALLOCATE PREPARE saved_stmt;

-- 核对新增列和收藏表的字段定义。预期分别为 4 列、13 列。
SELECT table_name, column_name, column_type, is_nullable
FROM information_schema.columns
WHERE table_schema = DATABASE()
  AND ((table_name = 'session_history' AND column_name IN ('custom_title','title_source','pinned','pinned_at_ms'))
       OR table_name = 'saved_query')
ORDER BY table_name, ordinal_position;

-- 预期 4 行。核对索引类型和字段顺序。
SELECT table_name, index_name, non_unique, GROUP_CONCAT(column_name ORDER BY seq_in_index) AS indexed_columns
FROM information_schema.statistics
WHERE table_schema = DATABASE()
  AND ((table_name = 'session_history' AND index_name = 'ix_session_history_pinned')
       OR (table_name = 'saved_query' AND index_name IN ('PRIMARY','uq_saved_answer','ix_saved_recent')))
GROUP BY table_name, index_name, non_unique
ORDER BY table_name, index_name;

-- 最后一行。预期为当前平台库、1、4、13。若不符合预期或出现 STOP，请先不要部署。
SELECT DATABASE() AS platform_database, @has_history AS has_session_history,
       COUNT(CASE WHEN table_name = 'session_history'
                   AND column_name IN ('custom_title','title_source','pinned','pinned_at_ms') THEN 1 END) AS history_columns,
       COUNT(CASE WHEN table_name = 'saved_query' THEN 1 END) AS saved_columns
FROM information_schema.columns
WHERE table_schema = DATABASE() AND table_name IN ('session_history', 'saved_query');
