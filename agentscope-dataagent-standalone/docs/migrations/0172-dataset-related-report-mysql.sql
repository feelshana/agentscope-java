-- Apply to the platform database before deploying spec172 with ddl-auto=validate.
-- Both columns stay NULL until someone configures the table's related BI report.
ALTER TABLE dataagent_dataset
    ADD COLUMN report_name VARCHAR(200) NULL,
    ADD COLUMN report_id VARCHAR(64) NULL;
