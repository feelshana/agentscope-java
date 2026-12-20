package io.agentscope.dataagent.web.persistence.jpa;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import java.time.Instant;

/** One "dashboard from datasets" conversation: the chosen DataEase datasets and its dashboard. */
@Entity
@Table(
        name = "dataagent_dataease_conversation",
        indexes = {@Index(name = "ix_dataease_conv_user", columnList = "user_id,updated_at")})
public class DataEaseConversationEntity {
    @Id
    @Column(name = "conv_key", length = 320, nullable = false)
    private String key;

    @Column(name = "user_id", length = 128, nullable = false)
    private String userId;

    @Column(name = "conversation_id", length = 128, nullable = false)
    private String conversationId;

    @Column(name = "datasets", columnDefinition = "TEXT", nullable = false)
    private String datasetsJson;

    @Column(name = "dashboard_id", length = 64)
    private String dashboardId;

    @Column(name = "dashboard_name", length = 191)
    private String dashboardName;

    @Column(name = "edit_url", length = 512)
    private String editUrl;

    /** Self-report project (orgId) the conversation was started in; null for older rows. */
    @Column(name = "org_id", length = 64)
    private String orgId;

    /** Self-report directory a new dashboard is filed into, and its path for display. */
    @Column(name = "directory_id", length = 64)
    private String directoryId;

    @Column(name = "directory_name", length = 512)
    private String directoryName;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();

    protected DataEaseConversationEntity() {}

    public DataEaseConversationEntity(String key, String userId, String conversationId) {
        this.key = key;
        this.userId = userId;
        this.conversationId = conversationId;
    }

    public void update(
            String datasetsJson, String dashboardId, String dashboardName, String editUrl) {
        this.datasetsJson = datasetsJson;
        this.dashboardId = dashboardId;
        this.dashboardName = dashboardName;
        this.editUrl = editUrl;
        this.updatedAt = Instant.now();
    }

    public void place(String orgId, String directoryId, String directoryName) {
        this.orgId = orgId;
        this.directoryId = directoryId;
        this.directoryName = directoryName;
    }

    public String getOrgId() {
        return orgId;
    }

    public String getDirectoryId() {
        return directoryId;
    }

    public String getDirectoryName() {
        return directoryName;
    }

    public String getKey() {
        return key;
    }

    public String getUserId() {
        return userId;
    }

    public String getConversationId() {
        return conversationId;
    }

    public String getDatasetsJson() {
        return datasetsJson;
    }

    public String getDashboardId() {
        return dashboardId;
    }

    public String getDashboardName() {
        return dashboardName;
    }

    public String getEditUrl() {
        return editUrl;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
