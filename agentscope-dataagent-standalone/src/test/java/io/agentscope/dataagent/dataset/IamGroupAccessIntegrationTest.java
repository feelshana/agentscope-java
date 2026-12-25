package io.agentscope.dataagent.dataset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.agentscope.dataagent.web.DataAgentApp;
import io.agentscope.dataagent.web.auth.UserStore;
import io.agentscope.dataagent.web.persistence.jpa.DatasetGroupEntity;
import io.agentscope.dataagent.web.persistence.jpa.DatasetGroupRepository;
import io.agentscope.dataagent.web.persistence.jpa.KnowledgeBaseGrantEntity;
import io.agentscope.dataagent.web.persistence.jpa.KnowledgeBaseGrantRepository;
import io.agentscope.dataagent.web.persistence.jpa.UserEntity;
import io.agentscope.dataagent.web.persistence.jpa.UserEntityRepository;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@DataJpaTest
@ContextConfiguration(classes = DataAgentApp.class)
@Import({IamGroupService.class, IamGroupAuthorization.class, KnowledgeBaseAccessService.class})
@TestPropertySource(
        properties = {"spring.sql.init.mode=never", "spring.jpa.hibernate.ddl-auto=create-drop"})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Tag("integration")
class IamGroupAccessIntegrationTest {
    @Autowired private IamGroupService iam;
    @Autowired private KnowledgeBaseAccessService access;
    @Autowired private DatasetGroupRepository topics;
    @Autowired private UserEntityRepository platformUsers;
    @Autowired private KnowledgeBaseGrantRepository directGrants;
    @Autowired private JdbcTemplate jdbc;
    @MockitoBean private IamDirectorySource source;
    @MockitoBean private KnowledgeBaseOperations operations;
    @MockitoBean private UserStore users;

    @Test
    void listAndQueuedAccessFollowLocalSnapshotAndHighestRole() throws Exception {
        var topic = topics.save(new DatasetGroupEntity("topic", "owner", "分析主题", null));
        topics.save(new DatasetGroupEntity("private", "someone", "其他主题", null));
        user("owner", "owner", "user");
        user("local-actor", "Analyst.One", "user");
        user("other", "other", "user");
        user("admin", "admin", "admin");

        var query = new IamDirectorySource.Group(150, "问数组");
        var manage = new IamDirectorySource.Group(151, "管理组");
        var rows =
                List.of(
                        new IamDirectorySource.Member(150, 22, "analyst.one"),
                        new IamDirectorySource.Member(151, 22, "analyst.one"));
        var accepted = new IamDirectorySource.Snapshot(List.of(query, manage), rows, 0);
        when(source.configured()).thenReturn(true);
        when(source.read()).thenReturn(accepted);
        assertThatThrownBy(() -> iam.sync("owner")).isInstanceOf(DatasetException.class);
        assertThat(iam.sync("admin").members()).isEqualTo(2);
        assertThat(iam.list("owner", "topic").groups())
                .extracting(IamGroupService.Group::memberCount)
                .containsExactly(1L, 1L);
        assertThatThrownBy(() -> iam.grant("other", "topic", 150, "QUERY"))
                .isInstanceOf(DatasetException.class);

        iam.grant("owner", "topic", 150, "QUERY");
        assertThat(access.page("local-actor", 0, 20, "", "name", false).getContent())
                .extracting(DatasetGroupEntity::getId)
                .containsExactly("topic");
        assertThat(access.page("local-actor", 0, 20, "", "name", true)).isEmpty();
        assertThat(access.page("other", 0, 20, "", "name", false)).isEmpty();
        assertThat(access.requireQuery("local-actor", "topic").getId()).isEqualTo("topic");
        assertThatThrownBy(() -> access.requireManage("local-actor", "topic"))
                .isInstanceOf(DatasetException.class);

        var personal = new KnowledgeBaseGrantEntity("topic", "local-actor");
        personal.grant("QUERY", "owner");
        directGrants.save(personal);
        iam.grant("owner", "topic", 151, "MANAGE");
        assertThat(access.roles("local-actor", List.of(topic)))
                .containsEntry("topic", KnowledgeBaseAccessService.Role.MANAGE);
        assertThat(access.page("local-actor", 0, 20, "", "name", true).getContent())
                .extracting(DatasetGroupEntity::getId)
                .containsExactly("topic");

        when(source.read()).thenThrow(new SQLException("offline"));
        assertThatThrownBy(() -> iam.sync("admin")).isInstanceOf(DatasetException.class);
        assertThat(iam.list("admin", "topic").syncError()).contains("原数据已保留");
        assertThat(access.requireManage("local-actor", "topic").getId()).isEqualTo("topic");

        Runnable queuedRead = () -> access.requireQuery("local-actor", "topic");
        try (var iamConnection = DriverManager.getConnection("jdbc:h2:mem:iam-refresh;MODE=MySQL");
                var statement = iamConnection.createStatement()) {
            statement.execute("CREATE SCHEMA iam");
            statement.execute(
                    "CREATE TABLE iam.resource_permission_group (id BIGINT, group_name"
                            + " VARCHAR(255))");
            statement.execute("CREATE TABLE iam.`user` (id BIGINT, account_name VARCHAR(191))");
            statement.execute(
                    "CREATE TABLE iam.group_user_relation (group_id BIGINT, user_id BIGINT)");
            assertThatThrownBy(() -> IamDirectorySource.readSnapshot(statement))
                    .isInstanceOf(DatasetException.class)
                    .hasMessageContaining("清单为空");
            statement.execute(
                    "INSERT INTO iam.resource_permission_group VALUES (150, 'Query'), (152, NULL)");
            statement.execute(
                    "INSERT INTO iam.`user` VALUES (33, ' Other '), (44, 'Dup'), (55, 'dup '), (66,"
                            + " '')");
            statement.execute(
                    "INSERT INTO iam.group_user_relation VALUES (150, 22), (150, 33), (150, 33),"
                            + " (150, 44), (150, 66), (151, 33)");

            doReturn(IamDirectorySource.readSnapshot(statement)).when(source).read();
        }
        var synced = iam.sync("admin");
        assertThat(synced.members()).isEqualTo(1);
        assertThat(synced.skipped()).isEqualTo(3);
        assertThat(iam.list("owner", "topic").groups())
                .containsExactlyInAnyOrder(
                        new IamGroupService.Group("150", "Query", null, true, 1, "QUERY"),
                        new IamGroupService.Group("151", null, null, false, 0, "MANAGE"),
                        new IamGroupService.Group("152", "群组 152", null, true, 0, null));
        assertThat(access.requireQuery("other", "topic").getId()).isEqualTo("topic");
        jdbc.execute(
                "ALTER TABLE dataagent_iam_group_member RENAME TO unavailable_iam_group_member");
        try {
            assertThat(access.page("admin", 0, 20, "", "name", false).getTotalElements())
                    .isEqualTo(2);
            assertThat(access.page("local-actor", 0, 20, "", "name", false).getContent())
                    .extracting(DatasetGroupEntity::getId)
                    .containsExactly("topic");
            assertThat(access.roles("local-actor", List.of(topic)))
                    .containsEntry("topic", KnowledgeBaseAccessService.Role.QUERY);
            assertThat(access.requireQuery("local-actor", "topic").getId()).isEqualTo("topic");
            assertThat(access.page("other", 0, 20, "", "name", false)).isEmpty();
            assertThatThrownBy(() -> access.requireQuery("other", "topic"))
                    .isInstanceOf(DatasetException.class);
        } finally {
            jdbc.execute(
                    "ALTER TABLE unavailable_iam_group_member RENAME TO"
                            + " dataagent_iam_group_member");
        }
        assertThat(access.roles("local-actor", List.of(topic)))
                .containsEntry("topic", KnowledgeBaseAccessService.Role.QUERY);
        queuedRead.run();
        directGrants.delete(personal);
        assertThatThrownBy(queuedRead::run).isInstanceOf(DatasetException.class);
        assertThat(access.page("local-actor", 0, 20, "", "name", false)).isEmpty();
        iam.revoke("owner", "topic", 151);
        assertThat(iam.list("owner", "topic").groups()).noneMatch(g -> g.id().equals("151"));
    }

    @Test
    void dailyRefreshIsDeferredAndRecoversAfterFailure() throws Exception {
        user("sync-admin", "sync-admin", "admin");
        topics.save(new DatasetGroupEntity("sync-topic", "sync-admin", "Sync", null));
        var tick = iam.syncDaily();
        tick.block(Duration.ofSeconds(5));
        verify(source, never()).read();
        assertThatThrownBy(() -> iam.sync("sync-admin")).hasMessageContaining("尚未配置");

        var group = new IamDirectorySource.Group(89, "Test group");
        var member = new IamDirectorySource.Member(89, 500, "tester");
        var initial = new IamDirectorySource.Snapshot(List.of(group), List.of(member), 0);
        var emptyGroup = new IamDirectorySource.Snapshot(List.of(group), List.of(), 0);
        when(source.configured()).thenReturn(true);
        when(source.read())
                .thenAnswer(
                        invocation -> {
                            assertThatThrownBy(() -> iam.sync("sync-admin"))
                                    .hasMessageContaining("正在同步");
                            return initial;
                        })
                .thenThrow(new SQLException("offline"))
                .thenReturn(new IamDirectorySource.Snapshot(List.of(group, group), List.of(), 0))
                .thenReturn(emptyGroup);
        try {
            tick.block(Duration.ofSeconds(5));
            var first = iam.list("sync-admin", "sync-topic");
            assertThat(first.lastSyncedAt()).isNotNull();
            assertThat(first.groups())
                    .contains(new IamGroupService.Group("89", "Test group", null, true, 1, null));
            for (String reason : List.of("读取 IAM 失败", "保存 IAM 群组失败")) {
                tick.block(Duration.ofSeconds(5));
                var failed = iam.list("sync-admin", "sync-topic");
                assertThat(failed.syncError()).contains(reason);
                assertThat(failed.groups()).isEqualTo(first.groups());
                assertThat(failed.lastSyncedAt()).isEqualTo(first.lastSyncedAt());
            }
            tick.block(Duration.ofSeconds(5));
            var restored = iam.list("sync-admin", "sync-topic");
            assertThat(restored.syncError()).isNull();
            assertThat(restored.groups())
                    .contains(new IamGroupService.Group("89", "Test group", null, true, 0, null));
        } finally {
            topics.deleteById("sync-topic");
            jdbc.update("DELETE FROM dataagent_iam_group_member WHERE iam_group_id = 89");
            jdbc.update("DELETE FROM dataagent_iam_group WHERE iam_group_id = 89");
        }
    }

    @Test
    @Transactional
    void overlappingLegacyGrantBlocksDirectorySwitch() throws Exception {
        user("upgrade-admin", "upgrade-admin", "admin");
        jdbc.update(
                "INSERT INTO dataagent_iam_group (iam_group_id, group_name, enabled, synced_at)"
                        + " VALUES (35, 'Legacy', TRUE, CURRENT_TIMESTAMP)");
        jdbc.update(
                "INSERT INTO dataagent_knowledge_base_group_grant (id, group_id, iam_group_id,"
                    + " role, granted_by, updated_at) VALUES ('old-id', 'old-topic', 35, 'MANAGE',"
                    + " 'owner', CURRENT_TIMESTAMP)");
        when(source.configured()).thenReturn(true);
        when(source.read())
                .thenReturn(
                        new IamDirectorySource.Snapshot(
                                List.of(new IamDirectorySource.Group(35, "New")), List.of(), 0));
        assertThatThrownBy(() -> iam.sync("upgrade-admin"))
                .isInstanceOf(DatasetException.class)
                .hasMessageContaining("旧版群组授权");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT group_name FROM dataagent_iam_group WHERE iam_group_id ="
                                        + " 35",
                                String.class))
                .isEqualTo("Legacy");
    }

    private void user(String id, String account, String role) {
        platformUsers.save(new UserEntity(id, account, "", role));
        when(users.findById(id))
                .thenReturn(Optional.of(new UserStore.UserRecord(id, account, "", List.of(role))));
    }
}
