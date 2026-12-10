package io.agentscope.dataagent.web.persistence.jpa;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

/** Materialized membership keyed by an IAM group and IAM user. */
@Entity
@Table(
        name = "dataagent_iam_group_member",
        indexes = @Index(name = "ix_iam_member_account", columnList = "account_name,iam_group_id"),
        uniqueConstraints =
                @UniqueConstraint(
                        name = "uq_iam_group_member",
                        columnNames = {"iam_group_id", "iam_user_id"}))
public class IamGroupMemberEntity {
    @Id
    @Column(length = 48)
    private String id;

    @Column(name = "iam_group_id", nullable = false)
    private Long iamGroupId;

    @Column(name = "iam_user_id", nullable = false)
    private Long iamUserId;

    @Column(name = "account_name", length = 191, nullable = false)
    private String accountName;

    protected IamGroupMemberEntity() {}
}
