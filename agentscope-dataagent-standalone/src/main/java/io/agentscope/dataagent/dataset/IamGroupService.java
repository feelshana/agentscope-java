package io.agentscope.dataagent.dataset;

import io.agentscope.dataagent.web.persistence.jpa.DatasetGroupRepository;
import io.agentscope.dataagent.web.persistence.jpa.KnowledgeBaseGroupGrantEntity;
import io.agentscope.dataagent.web.persistence.jpa.KnowledgeBaseGroupGrantRepository;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

@Service
public class IamGroupService {
    private static final Logger log = LoggerFactory.getLogger(IamGroupService.class);

    private final KnowledgeBaseAccessService access;
    private final DatasetGroupRepository topics;
    private final KnowledgeBaseGroupGrantRepository grants;
    private final IamDirectorySource source;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final AtomicBoolean syncing = new AtomicBoolean();
    private volatile String syncError;

    IamGroupService(
            KnowledgeBaseAccessService access,
            DatasetGroupRepository topics,
            KnowledgeBaseGroupGrantRepository grants,
            IamDirectorySource source,
            JdbcTemplate jdbc,
            PlatformTransactionManager transactionManager) {
        this.access = access;
        this.topics = topics;
        this.grants = grants;
        this.source = source;
        this.jdbc = jdbc;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    public record Group(
            String id,
            String name,
            String projectId,
            boolean enabled,
            long memberCount,
            String role) {}

    public record Directory(
            List<Group> groups, boolean syncConfigured, Instant lastSyncedAt, String syncError) {}

    public record SyncResult(int groups, int members, int skipped, Instant syncedAt) {}

    public Directory list(String actor, String topicId) {
        access.requireManage(actor, topicId);
        var groups =
                jdbc.query(
                        """
                        SELECT g.iam_group_id, g.group_name, g.project_id, g.enabled, a.role,
                               (SELECT COUNT(*) FROM dataagent_iam_group_member m WHERE m.iam_group_id = g.iam_group_id) AS members
                        FROM dataagent_iam_group g
                        LEFT JOIN dataagent_knowledge_base_group_grant a
                          ON a.iam_group_id = g.iam_group_id AND a.group_id = ?
                        WHERE g.enabled = TRUE OR a.id IS NOT NULL
                        UNION ALL
                        SELECT a.iam_group_id, NULL, NULL, FALSE, a.role, 0
                        FROM dataagent_knowledge_base_group_grant a
                        WHERE a.group_id = ? AND NOT EXISTS (
                            SELECT 1 FROM dataagent_iam_group g WHERE g.iam_group_id = a.iam_group_id
                        )
                        ORDER BY group_name, iam_group_id
                        """,
                        (rs, row) ->
                                new Group(
                                        rs.getString("iam_group_id"),
                                        rs.getString("group_name"),
                                        rs.getString("project_id"),
                                        rs.getBoolean("enabled"),
                                        rs.getLong("members"),
                                        rs.getString("role")),
                        topicId,
                        topicId);
        boolean admin = access.isAdmin(actor);
        Timestamp latest =
                jdbc.queryForObject(
                        "SELECT MAX(synced_at) FROM dataagent_iam_group", Timestamp.class);
        return new Directory(
                groups,
                admin && source.configured(),
                latest == null ? null : latest.toInstant(),
                admin ? syncError : null);
    }

    @Transactional
    public void grant(String actor, String topicId, long iamGroupId, String role) {
        lockAndRequireManage(actor, topicId);
        if (role == null || !Set.of("QUERY", "MANAGE").contains(role)) {
            throw new DatasetException("权限只能为 QUERY 或 MANAGE", 400);
        }
        if (jdbc.queryForList(
                        "SELECT iam_group_id FROM dataagent_iam_group WHERE iam_group_id = ? AND"
                                + " enabled = TRUE",
                        Long.class,
                        iamGroupId)
                .isEmpty()) {
            throw new DatasetException("分析云群组不存在或已停用", 404);
        }
        var grant =
                grants.findByGroupIdAndIamGroupId(topicId, iamGroupId)
                        .orElseGet(() -> new KnowledgeBaseGroupGrantEntity(topicId, iamGroupId));
        grant.grant(role, actor);
        grants.save(grant);
        log.info(
                "[iam-group-grant] topic={} group={} role={} actor={}",
                topicId,
                iamGroupId,
                role,
                actor);
    }

    @Transactional
    public void revoke(String actor, String topicId, long iamGroupId) {
        lockAndRequireManage(actor, topicId);
        grants.findByGroupIdAndIamGroupId(topicId, iamGroupId).ifPresent(grants::delete);
        log.info("[iam-group-revoke] topic={} group={} actor={}", topicId, iamGroupId, actor);
    }

    private void lockAndRequireManage(String actor, String topicId) {
        topics.lockById(topicId).orElseThrow(() -> new DatasetException("知识库不存在或未授权", 404));
        access.requireManage(actor, topicId);
    }

    public SyncResult sync(String actor) {
        if (!access.isAdmin(actor)) throw new DatasetException("仅全局管理员可同步分析云群组", 403);
        if (!source.configured()) throw new DatasetException("尚未配置 IAM 只读连接", 409);
        return refresh(actor);
    }

    @Scheduled(cron = "${dataagent.iam.sync-cron:0 0 3 * * *}", zone = "Asia/Shanghai")
    public Mono<Void> syncDaily() {
        // Spring subscribes to the same publisher on every tick. Defer all JDBC work.
        return Mono.<Void>fromRunnable(
                        () -> {
                            if (!source.configured()) return;
                            try {
                                refresh("scheduler");
                            } catch (DatasetException e) {
                                log.warn(
                                        "[iam-sync] scheduled refresh skipped or failed: {}",
                                        e.getMessage());
                            }
                        })
                .subscribeOn(Schedulers.boundedElastic());
    }

    private SyncResult refresh(String actor) {
        if (!syncing.compareAndSet(false, true)) throw new DatasetException("分析云群组正在同步", 409);
        try {
            var snapshot = source.read();
            Instant now = Instant.now();
            transaction.executeWithoutResult(status -> replaceDirectory(snapshot, now));
            syncError = null;
            log.info(
                    "[iam-sync] actor={} groups={} memberships={} skipped={}",
                    actor,
                    snapshot.groups().size(),
                    snapshot.members().size(),
                    snapshot.skipped());
            return new SyncResult(
                    snapshot.groups().size(), snapshot.members().size(), snapshot.skipped(), now);
        } catch (SQLException e) {
            syncError = "读取 IAM 失败，原数据已保留";
            log.warn(
                    "[iam-sync] actor={} sqlState={} code={}",
                    actor,
                    e.getSQLState(),
                    e.getErrorCode());
            throw new DatasetException(syncError, 502);
        } catch (DatasetException e) {
            syncError = e.getMessage();
            throw e;
        } catch (RuntimeException e) {
            syncError = "保存 IAM 群组失败，原数据已保留";
            log.warn("[iam-sync] actor={} error={}", actor, e.getClass().getSimpleName());
            throw new DatasetException(syncError, 500);
        } finally {
            syncing.set(false);
        }
    }

    private void replaceDirectory(IamDirectorySource.Snapshot snapshot, Instant now) {
        if (Boolean.TRUE.equals(
                jdbc.queryForObject(
                        "SELECT EXISTS (SELECT 1 FROM dataagent_knowledge_base_group_grant"
                                + " WHERE id NOT LIKE ?)",
                        Boolean.class,
                        KnowledgeBaseGroupGrantEntity.RESOURCE_PREFIX + "%"))) {
            throw new DatasetException("存在旧版群组授权，请核对并撤销旧授权后重新同步，原数据已保留", 409);
        }
        jdbc.update("DELETE FROM dataagent_iam_group_member");
        jdbc.update("DELETE FROM dataagent_iam_group");
        jdbc.batchUpdate(
                "INSERT INTO dataagent_iam_group (iam_group_id, group_name, project_id, enabled,"
                        + " synced_at) VALUES (?, ?, NULL, TRUE, ?)",
                snapshot.groups().stream()
                        .map(g -> new Object[] {g.id(), g.name(), Timestamp.from(now)})
                        .toList());
        if (!snapshot.members().isEmpty()) {
            jdbc.batchUpdate(
                    "INSERT INTO dataagent_iam_group_member (id, iam_group_id, iam_user_id,"
                            + " account_name) VALUES (?, ?, ?, ?)",
                    snapshot.members().stream()
                            .map(
                                    m ->
                                            new Object[] {
                                                m.key(), m.groupId(), m.userId(), m.accountName()
                                            })
                            .toList());
        }
    }
}
