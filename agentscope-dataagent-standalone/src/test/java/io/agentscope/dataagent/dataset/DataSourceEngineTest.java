package io.agentscope.dataagent.dataset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.agentscope.dataagent.web.persistence.jpa.ExternalDataSourceEntity;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import org.junit.jupiter.api.Test;

class DataSourceEngineTest {
    @Test
    void mysqlEightAndDorisAreSupportedButOlderMysqlIsNot() {
        assertThat(DataSourceIntrospector.engineError("8.0.35", "MySQL Community Server - GPL"))
                .isNull();
        assertThat(DataSourceIntrospector.engineError("9.1.0", "MySQL Community Server - GPL"))
                .isNull();
        // Doris reports a 5.7-compatible version; its comment identifies it.
        assertThat(DataSourceIntrospector.engineError("5.7.99", "Doris version doris-2.1.7-rc03"))
                .isNull();
        assertThat(DataSourceIntrospector.engineError("5.7.44-log", "MySQL Community Server (GPL)"))
                .contains("5.7.44-log", "低于 8.0", "MySQL 8.0 及以上或 Doris");
        assertThat(DataSourceIntrospector.engineError("5.7.28-log", "MySQL Community Server (GPL)"))
                .contains("5.7.28-log", "低于 8.0");
        assertThat(DataSourceIntrospector.engineError("unknown", null)).contains("无法识别数据库版本");
    }

    @Test
    void nonMysqlKindsAreRefusedWithoutConnecting() {
        var introspector = new DataSourceIntrospector(new ExternalDataSourcePolicy(""));
        var postgres =
                new ExternalDataSourceEntity(
                        "s", "alice", "pg", "postgresql", "jdbc:postgresql://db/x", "u", "p", true);
        assertThat(introspector.connectionError(postgres))
                .isEqualTo(DataSourceIntrospector.UNSUPPORTED);
    }

    @Test
    void viewsAreListedBesideTablesSoFederatedSourcesCanBeModeled() throws Exception {
        Connection connection = mock(Connection.class);
        DatabaseMetaData metadata = mock(DatabaseMetaData.class);
        ResultSet rows = mock(ResultSet.class);
        when(connection.getMetaData()).thenReturn(metadata);
        when(metadata.getTables(
                        eq("dataagent_bi"),
                        eq("dataagent_bi"),
                        anyString(),
                        eq(new String[] {"TABLE", "VIEW"})))
                .thenReturn(rows);
        when(rows.next()).thenReturn(true, true, false);
        when(rows.getString("TABLE_NAME"))
                .thenReturn("rpt_video_sence_program_play_group_2022_d", "sync_hhweb_active_d");
        when(rows.getString("TABLE_TYPE")).thenReturn("TABLE", "VIEW");
        when(rows.getString("REMARKS")).thenReturn("内容播放明细", " ");
        var introspector =
                new DataSourceIntrospector(new ExternalDataSourcePolicy("")) {
                    @Override
                    public Connection open(ExternalDataSourceEntity ds) {
                        return connection;
                    }
                };

        var tables = introspector.listTables(null, "dataagent_bi");

        assertThat(tables)
                .containsExactly(
                        new DataSourceIntrospector.TableInfo(
                                "rpt_video_sence_program_play_group_2022_d", "TABLE", "内容播放明细"),
                        new DataSourceIntrospector.TableInfo("sync_hhweb_active_d", "VIEW", null));
    }
}
