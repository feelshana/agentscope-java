-- Run once on the existing platform database before starting the new version.
ALTER TABLE dataagent_dataset_group
    ADD COLUMN chat_count BIGINT NOT NULL DEFAULT 0 COMMENT '累计问数对话次数';
