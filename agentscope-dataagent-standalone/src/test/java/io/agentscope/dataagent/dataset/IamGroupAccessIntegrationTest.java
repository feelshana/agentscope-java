package io.agentscope.dataagent.dataset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doReturn;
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

        var query = new IamDirectorySource.Group(150, "问数组", null, true);
        var manage = new IamDirectorySource.Group(151, "管理组", 10L, true);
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
                    "CREATE TABLE iam.`group` (id BIGINT, name VARCHAR(255), project_id BIGINT,"
                            + " enabled INT)");
            statement.execute("CREATE TABLE iam.`user` (id BIGINT, account_name VARCHAR(191))");
            statement.execute("CREATE TABLE iam.user_group (group_id BIGINT, user_id BIGINT)");
            statement.execute(
                    "INSERT INTO iam.`group` VALUES (150, 'Query', NULL, 1), (151, NULL, 10, 0)");
            statement.execute("INSERT INTO iam.`user` VALUES (33, 'Other')");
            statement.execute("INSERT INTO iam.user_group VALUES (150, 22), (150, 33)");

            doReturn(IamDirectorySource.readSnapshot(statement)).when(source).read();
        }
        var synced = iam.sync("admin");
        assertThat(synced.members()).isEqualTo(1);
        assertThat(synced.skipped()).isEqualTo(1);
        assertThat(iam.list("owner", "topic").groups())
                .anyMatch(g -> g.id().equals("151") && !g.enabled() && g.name().equals("群组 151"));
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

    private void user(String id, String account, String role) {
        platformUsers.save(new UserEntity(id, account, "", role));
        when(users.findById(id))
                .thenReturn(Optional.of(new UserStore.UserRecord(id, account, "", List.of(role))));
    }
}
