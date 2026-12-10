-- Run in the DataAgent platform database before deploying with ddl-auto=validate.
CREATE TABLE IF NOT EXISTS dataagent_iam_group (
    iam_group_id BIGINT NOT NULL PRIMARY KEY,
    group_name VARCHAR(255) NOT NULL,
    project_id BIGINT NULL,
    enabled BIT(1) NOT NULL,
    synced_at DATETIME(6) NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS dataagent_iam_group_member (
    id VARCHAR(48) NOT NULL PRIMARY KEY,
    iam_group_id BIGINT NOT NULL,
    iam_user_id BIGINT NOT NULL,
    account_name VARCHAR(191) COLLATE utf8mb4_bin NOT NULL,
    UNIQUE KEY uq_iam_group_member (iam_group_id, iam_user_id),
    KEY ix_iam_member_account (account_name, iam_group_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS dataagent_knowledge_base_group_grant (
    id VARCHAR(64) NOT NULL PRIMARY KEY,
    group_id VARCHAR(64) NOT NULL,
    iam_group_id BIGINT NOT NULL,
    role VARCHAR(16) NOT NULL,
    granted_by VARCHAR(128) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    UNIQUE KEY uq_kb_iam_group (group_id, iam_group_id),
    KEY ix_kb_iam_group_id (iam_group_id, group_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- Match the existing topic ID on upgrades. Older installations may have used
-- the MySQL server default instead of the collation in the fresh schema.
SET @iam_grant_group_id_ddl = (
    SELECT IF(
        topic.CHARACTER_SET_NAME = grant_column.CHARACTER_SET_NAME
        AND topic.COLLATION_NAME = grant_column.COLLATION_NAME,
        'DO 0',
        CONCAT(
            'ALTER TABLE `dataagent_knowledge_base_group_grant` ',
            'MODIFY COLUMN `group_id` VARCHAR(64) CHARACTER SET ',
            topic.CHARACTER_SET_NAME, ' COLLATE ', topic.COLLATION_NAME, ' NOT NULL'
        )
    )
    FROM information_schema.COLUMNS AS topic
    JOIN information_schema.COLUMNS AS grant_column ON grant_column.TABLE_SCHEMA = topic.TABLE_SCHEMA
        AND grant_column.TABLE_NAME = 'dataagent_knowledge_base_group_grant'
        AND grant_column.COLUMN_NAME = 'group_id'
    WHERE topic.TABLE_SCHEMA = DATABASE()
        AND topic.TABLE_NAME = 'dataagent_dataset_group'
        AND topic.COLUMN_NAME = 'group_id'
);
PREPARE iam_grant_group_id_statement FROM @iam_grant_group_id_ddl;
EXECUTE iam_grant_group_id_statement;
DEALLOCATE PREPARE iam_grant_group_id_statement;
