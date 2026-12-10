package io.agentscope.dataagent.dataset;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Reads one consistent directory snapshot without borrowing from the platform pool. */
@Component
class IamDirectorySource {
    private static final Logger log = LoggerFactory.getLogger(IamDirectorySource.class);

    private final String jdbcUrl;
    private final String username;
    private final String password;

    IamDirectorySource(
            @Value("${dataagent.iam.jdbc-url:}") String jdbcUrl,
            @Value("${dataagent.iam.username:}") String username,
            @Value("${dataagent.iam.password:}") String password) {
        this.jdbcUrl = jdbcUrl;
        this.username = username;
        this.password = password;
    }

    boolean configured() {
        return !jdbcUrl.isBlank() && !username.isBlank();
    }

    record Group(long id, String name, Long projectId, boolean enabled) {}

    record Member(long groupId, long userId, String accountName) {
        String key() {
            return groupId + ":" + userId;
        }
    }

    record Snapshot(List<Group> groups, List<Member> members, int skipped) {}

    Snapshot read() throws SQLException {
        if (!jdbcUrl.startsWith("jdbc:mysql://")) {
            throw new DatasetException("IAM 地址须使用 MySQL JDBC URL", 400);
        }

        Properties properties = new Properties();
        properties.setProperty("user", username);
        properties.setProperty("password", password);
        properties.setProperty("connectTimeout", "10000");
        properties.setProperty("socketTimeout", "20000");

        try (Connection connection = DriverManager.getConnection(jdbcUrl, properties)) {
            connection.setReadOnly(true);
            connection.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            connection.setAutoCommit(false);
            try (Statement statement = connection.createStatement()) {
                statement.setQueryTimeout(15);
                Snapshot snapshot = readSnapshot(statement);
                connection.commit();
                return snapshot;
            }
        }
    }

    static Snapshot readSnapshot(Statement statement) throws SQLException {
        return readMembers(statement, readGroups(statement));
    }

    private static List<Group> readGroups(Statement statement) throws SQLException {
        List<Group> groups = new ArrayList<>();
        try (var rows =
                statement.executeQuery("SELECT id, name, project_id, enabled FROM iam.`group`")) {
            while (rows.next()) {
                long id = rows.getLong("id");
                String name = rows.getString("name");
                if (name == null || name.isBlank() || name.length() > 255) {
                    log.warn("[iam-sync] group={} has an invalid name; using its ID", id);
                    name = "群组 " + id;
                }
                groups.add(
                        new Group(
                                id,
                                name,
                                rows.getObject("project_id", Long.class),
                                rows.getInt("enabled") == 1));
            }
        }
        if (groups.isEmpty()) throw new DatasetException("IAM 群组清单为空，原数据已保留", 502);
        return groups;
    }

    private static Snapshot readMembers(Statement statement, List<Group> groups)
            throws SQLException {
        List<Member> members = new ArrayList<>();
        Set<Member> seen = new HashSet<>();
        int skipped = 0;
        int orphaned = 0;
        try (var rows =
                statement.executeQuery(
                        """
                        SELECT ug.group_id, ug.user_id, u.id AS account_id, u.account_name,
                               duplicates.account_key IS NOT NULL AS ambiguous
                        FROM iam.user_group ug
                        JOIN iam.`group` g ON g.id = ug.group_id AND g.enabled = 1
                        LEFT JOIN iam.`user` u ON u.id = ug.user_id
                        LEFT JOIN (
                            SELECT LOWER(TRIM(account_name)) AS account_key
                            FROM iam.`user`
                            WHERE NULLIF(TRIM(account_name), '') IS NOT NULL
                            GROUP BY LOWER(TRIM(account_name))
                            HAVING COUNT(*) > 1
                        ) duplicates ON duplicates.account_key = LOWER(TRIM(u.account_name))
                        """)) {
            while (rows.next()) {
                if (rows.getObject("account_id") == null) {
                    skipped++;
                    orphaned++;
                    continue;
                }
                String account = accountKey(rows.getString("account_name"));
                if (account.isEmpty() || account.length() > 191 || rows.getBoolean("ambiguous")) {
                    skipped++;
                    continue;
                }
                var member = new Member(rows.getLong("group_id"), rows.getLong("user_id"), account);
                if (seen.add(member)) members.add(member);
            }
        }
        if (orphaned > 0) {
            log.warn("[iam-sync] skipped {} memberships without an IAM user", orphaned);
        }
        return new Snapshot(List.copyOf(groups), List.copyOf(members), skipped);
    }

    private static String accountKey(String name) {
        return name == null ? "" : name.trim().toLowerCase(Locale.ROOT);
    }
}
