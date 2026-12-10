package io.agentscope.dataagent.web.persistence.jpa;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/** A local snapshot of an IAM group. */
@Entity
@Table(name = "dataagent_iam_group")
public class IamGroupEntity {
    @Id
    @Column(name = "iam_group_id")
    private Long id;

    @Column(name = "group_name", nullable = false)
    private String name;

    @Column(name = "project_id")
    private Long projectId;

    @Column(nullable = false)
    private boolean enabled;

    @Column(name = "synced_at", nullable = false)
    private Instant syncedAt;

    protected IamGroupEntity() {}
}
