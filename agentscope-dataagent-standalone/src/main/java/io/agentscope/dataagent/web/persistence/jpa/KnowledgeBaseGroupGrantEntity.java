package io.agentscope.dataagent.web.persistence.jpa;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.time.Instant;
import java.util.UUID;

/** A topic grant that survives refreshes of the IAM directory. */
@Entity
@Table(
        name = "dataagent_knowledge_base_group_grant",
        indexes = @Index(name = "ix_kb_iam_group_id", columnList = "iam_group_id,group_id"),
        uniqueConstraints =
                @UniqueConstraint(
                        name = "uq_kb_iam_group",
                        columnNames = {"group_id", "iam_group_id"}))
public class KnowledgeBaseGroupGrantEntity {
    // Legacy project groups and resource groups have overlapping numeric IDs.
    public static final String RESOURCE_PREFIX = "resource:";

    @Id
    @Column(length = 64)
    private String id = RESOURCE_PREFIX + UUID.randomUUID();

    @Column(name = "group_id", length = 64, nullable = false)
    private String groupId;

    @Column(name = "iam_group_id", nullable = false)
    private Long iamGroupId;

    @Column(length = 16, nullable = false)
    private String role;

    @Column(name = "granted_by", length = 128, nullable = false)
    private String grantedBy;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected KnowledgeBaseGroupGrantEntity() {}

    public KnowledgeBaseGroupGrantEntity(String groupId, Long iamGroupId) {
        this.groupId = groupId;
        this.iamGroupId = iamGroupId;
    }

    public void grant(String role, String actor) {
        this.role = role;
        grantedBy = actor;
        updatedAt = Instant.now();
    }
}
