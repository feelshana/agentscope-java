-- Apply to the platform database before deploying spec154 with ddl-auto=validate.
-- NULL example classification means the administrator has not made an explicit decision.
ALTER TABLE dataagent_dataset_group
    ADD COLUMN example_knowledge_base BIT(1) NULL,
    ADD COLUMN admin_query_pin TINYINT NULL,
    ADD UNIQUE KEY ux_dataagent_group_admin_query_pin (admin_query_pin);
