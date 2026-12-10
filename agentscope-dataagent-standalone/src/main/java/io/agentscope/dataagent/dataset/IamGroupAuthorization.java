package io.agentscope.dataagent.dataset;

import io.agentscope.dataagent.dataset.KnowledgeBaseAccessService.Role;
import io.agentscope.dataagent.web.auth.UserStore.UserRecord;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

/** Optional reads from the local IAM snapshot. A failed read contributes no grant. */
@Component
public class IamGroupAuthorization {
    private static final Logger log = LoggerFactory.getLogger(IamGroupAuthorization.class);
    private static final String GRANTS =
            """
            SELECT DISTINCT a.group_id, a.role
            FROM dataagent_iam_group_member m
            JOIN dataagent_iam_group g ON g.iam_group_id = m.iam_group_id AND g.enabled = TRUE
            JOIN dataagent_knowledge_base_group_grant a ON a.iam_group_id = g.iam_group_id
            WHERE m.account_name = :account AND a.role IN ('QUERY', 'MANAGE')
            """;

    private final NamedParameterJdbcTemplate jdbc;

    public IamGroupAuthorization(JdbcTemplate jdbc) {
        this.jdbc = new NamedParameterJdbcTemplate(jdbc);
    }

    Map<String, Role> roles(UserRecord user) {
        return read(user, GRANTS, new MapSqlParameterSource());
    }

    Map<String, Role> roles(UserRecord user, List<String> topicIds) {
        if (topicIds.isEmpty()) return Map.of();
        return read(
                user,
                GRANTS + " AND a.group_id IN (:topicIds)",
                new MapSqlParameterSource("topicIds", topicIds));
    }

    private Map<String, Role> read(UserRecord user, String sql, MapSqlParameterSource parameters) {
        if (user.username() == null || user.username().isBlank()) return Map.of();
        parameters.addValue("account", user.username().toLowerCase(Locale.ROOT));
        try {
            return jdbc.query(
                    sql,
                    parameters,
                    rows -> {
                        Map<String, Role> result = new HashMap<>();
                        while (rows.next()) {
                            String role = rows.getString(2);
                            if (Role.MANAGE.name().equals(role)) {
                                result.put(rows.getString(1), Role.MANAGE);
                            } else if (Role.QUERY.name().equals(role)) {
                                result.putIfAbsent(rows.getString(1), Role.QUERY);
                            }
                        }
                        return result;
                    });
        } catch (DataAccessException e) {
            log.warn(
                    "[iam-grant-read] using existing topic permissions; error={}, cause={}",
                    e.getClass().getSimpleName(),
                    e.getMostSpecificCause().getClass().getSimpleName());
            return Map.of();
        }
    }
}
