package io.agentscope.dataagent.tools.data;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.agentscope.dataagent.dataset.Grounding;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** spec171 P2: computing over this turn's results, and nothing else. */
class ComputeToolTest {

    /** 咪咕视频APP channel_level1 active users, 12/04 and 12/05 (the real data of the design). */
    private static ResultTables channels() {
        ResultTables results = new ResultTables();
        results.addQuery(
                List.of("channel", "period", "active"),
                List.of(
                        List.of("线上酬金类", "20261204", 5347136L),
                        List.of("线上酬金类", "20261205", 6058475L),
                        List.of("运营类", "20261204", 5728669L),
                        List.of("运营类", "20261205", 5674320L),
                        List.of("全部", "20261204", 11035394L),
                        List.of("全部", "20261205", 11685814L)),
                "query_cube:active_metrics",
                true);
        return results;
    }

    private static Map<String, Object> sql(String sql) {
        return Map.of("sql", sql);
    }

    @Test
    void aWindowFunctionComputesTheChangeOfEachChannel() throws Exception {
        ResultTables results = channels();
        String text =
                ComputeTool.call(
                        Map.of(
                                "sql",
                                """
                                SELECT channel, active - LAG(active) OVER (PARTITION BY channel ORDER BY period) AS diff
                                FROM q1 WHERE channel <> '全部' QUALIFY diff IS NOT NULL ORDER BY diff DESC
                                """,
                                "purpose",
                                "各渠道日活环比"),
                        results);
        assertThat(text)
                .startsWith("[COMPUTE_RECEIPT]")
                .contains("\"name\":\"c1\"", "\"inputs\":[\"q1\"]");
        ResultTables.Table c1 = results.get("c1");
        assertThat(c1.rows()).containsExactly(List.of("线上酬金类", 711339L), List.of("运营类", -54349L));
        assertThat(c1.finished()).isTrue();
        // A computed table is read like a query.
        ComputeTool.call(sql("SELECT channel FROM c1 ORDER BY diff DESC LIMIT 1"), results);
        assertThat(results.get("c2").rows()).containsExactly(List.of("线上酬金类"));
    }

    @Test
    void twoResultsAreJoined() throws Exception {
        ResultTables results = channels();
        results.addQuery(
                List.of("period", "play_users"),
                List.of(List.of("20261205", 10563855L)),
                "query_cube:play_metrics",
                true);
        ComputeTool.call(
                sql(
                        "SELECT a.period, a.active, p.play_users, ROUND(p.play_users * 1.0 /"
                            + " a.active, 4) AS r FROM q1 a JOIN q2 p ON a.period = p.period WHERE"
                            + " a.channel = '全部'"),
                results);
        assertThat(results.get("c1").rows())
                .containsExactly(List.of("20261205", 11685814L, 10563855L, 0.904));
    }

    @Test
    void nothingButOneQueryOverTheResultsRuns() {
        ResultTables results = channels();
        for (String bad :
                List.of(
                        "SELECT * FROM read_csv('C:/Windows/win.ini')",
                        "COPY q1 TO 'out.csv'",
                        "SELECT 1 FROM q1; SELECT 2 FROM q1",
                        "SET enable_external_access = true",
                        "ATTACH 'x.db'",
                        "CREATE TABLE t AS SELECT * FROM q1",
                        "INSTALL httpfs"))
            assertThatThrownBy(() -> ComputeTool.call(sql(bad), results))
                    .as(bad)
                    .isInstanceOf(ComputeEngine.ComputeException.class);
        // A number written into the SQL is not a result: some table must be read.
        assertThatThrownBy(() -> ComputeTool.call(sql("SELECT 650420 / 11035394.0"), results))
                .hasMessageContaining("只能对本轮结果表计算", "q1（channel、period、active）");
        // A file path read as a table is stopped by the engine itself.
        assertThatThrownBy(
                        () ->
                                ComputeTool.call(
                                        sql("SELECT * FROM q1, 'C:/Windows/win.ini' AS f"),
                                        results))
                .isInstanceOf(ComputeEngine.ComputeException.class);
        // Mistakes come back with the tables that exist.
        assertThatThrownBy(() -> ComputeTool.call(sql("SELECT nope FROM q1"), results))
                .hasMessageContaining("计算 SQL 出错", "q1（channel、period、active）");
        assertThatThrownBy(() -> ComputeTool.call(sql("SELECT 1"), new ResultTables()))
                .hasMessageContaining("还没有查询结果");
    }

    @Test
    void addingCaliberResultsAndAggregatingSummaryRowsAreRemindedNotBlocked() throws Exception {
        ResultTables results = channels();
        String text =
                ComputeTool.call(
                        sql("SELECT period, SUM(active) AS s FROM q1 GROUP BY period"), results);
        assertThat(text).contains("去重统计", "含汇总值「全部」");
        assertThat(results.get("c1")).isNotNull();
        String excluded =
                ComputeTool.call(
                        sql("SELECT MAX(active) AS m FROM q1 WHERE channel <> '全部'"), results);
        assertThat(excluded).doesNotContain("含汇总值", "去重统计");
        // A number copied into the SQL is pointed back to the table; periods are not numbers.
        String typed =
                ComputeTool.call(
                        sql(
                                "SELECT active * 100.0 / 11685814 AS r FROM q1 WHERE period ="
                                        + " 20261205"),
                        results);
        assertThat(typed).contains("直接写了数字 11685814");
        assertThat(ComputeTool.typedNumber("SELECT * FROM q1 WHERE period >= 20261201 LIMIT 10"))
                .isNull();
    }

    @Test
    void queryResultsCarryTheirWholeCoordinate() {
        var parsed =
                ResultTables.parse(
                        "{\"columns\":[\"period\",\"daily_active_users\"],\"rows\":[[\"20261204\",11035394],[\"20261205\",11685814]]}");
        var grounding =
                new Grounding(
                        "active_metrics",
                        List.of(
                                new Grounding.Condition(
                                        "咪咕视频APP",
                                        "四级平台分类",
                                        "咪咕视频APP",
                                        Grounding.Source.USER.label()),
                                new Grounding.Condition(
                                        null, "省份", "全部", Grounding.Source.SUMMARY.label()),
                                new Grounding.Condition(
                                        null, "渠道", "各取值", Grounding.Source.GROUPED.label())),
                        List.of(),
                        null,
                        "20261204、20261205",
                        Grounding.PERIOD_ASKED);
        var with = WrenScopedMcpClient.withCoordinates(parsed, grounding);
        assertThat(with.columns()).containsExactly("period", "daily_active_users", "四级平台分类", "省份");
        assertThat(with.rows().get(0)).containsExactly("20261204", 11035394L, "咪咕视频APP", "全部");
        // Object rows and arrays read the same.
        var objects =
                ResultTables.parse(
                        "{\"columns\":[\"a\",\"b\"],\"rows\":[{\"a\":\"x\",\"b\":1.5}]}");
        assertThat(objects.rows()).containsExactly(List.of("x", 1.5));
    }

    @Test
    void theRegistryNamesTablesInOrderAndKeepsTheLatest() {
        ResultTables results = new ResultTables();
        for (int i = 0; i < ResultTables.MAX_TABLES + 2; i++)
            results.addQuery(List.of("v"), List.of(List.of((Object) (long) i)), "q", false);
        assertThat(results.all()).hasSize(ResultTables.MAX_TABLES);
        assertThat(results.get("q1")).isNull();
        assertThat(results.get("q42")).isNotNull();
        assertThat(results.named("SELECT * FROM Q42 JOIN q41 USING (v)"))
                .extracting(ResultTables.Table::name)
                .containsExactly("q42", "q41");
    }

    @Test
    void aNativeLibraryThatCannotLoadIsRefusedAndWithdrawnInsteadOfHanging() throws Exception {
        try {
            assertThatThrownBy(
                            () ->
                                    ComputeEngine.open(
                                            () -> {
                                                throw new UnsatisfiedLinkError("libduckdb_java.so");
                                            }))
                    .isInstanceOf(ComputeEngine.ComputeException.class)
                    .hasMessageContaining("计算环境不可用")
                    .hasMessageContaining("不要再调用 compute");
            assertThat(ComputeEngine.unavailable()).contains("libduckdb_java.so");
            // Later calls are refused at once, even the ones whose class init would now fail.
            assertThatThrownBy(() -> ComputeTool.call(sql("SELECT * FROM q1"), channels()))
                    .isInstanceOf(ComputeEngine.ComputeException.class)
                    .hasMessageContaining("计算环境不可用");
        } finally {
            ComputeEngine.resetAvailability();
        }
        assertThat(ComputeTool.call(sql("SELECT * FROM q1"), channels()))
                .contains("[COMPUTE_RECEIPT]");
    }

    @Test
    void anEngineThatBlocksWhileStartingAnswersWithinTheLimitAndIsWithdrawn() throws Exception {
        ResultTables results = channels();
        List<ResultTables.Table> inputs = results.named("SELECT * FROM q1");
        long began = System.nanoTime();
        try {
            assertThatThrownBy(
                            () ->
                                    ComputeEngine.run(
                                            "SELECT * FROM q1",
                                            inputs,
                                            () -> {
                                                Thread.sleep(60_000);
                                                return null;
                                            },
                                            java.time.Duration.ofMillis(200)))
                    .isInstanceOf(ComputeEngine.ComputeException.class)
                    .hasMessageContaining("计算环境不可用");
            assertThat(java.time.Duration.ofNanos(System.nanoTime() - began))
                    .isLessThan(ComputeEngine.TIMEOUT.plusSeconds(5));
            assertThat(ComputeEngine.unavailable()).contains("did not start");
        } finally {
            ComputeEngine.resetAvailability();
        }
    }

    @Test
    void anEngineThatFailsToLinkInsideTheWorkerIsRefused() throws Exception {
        List<ResultTables.Table> inputs = channels().named("SELECT * FROM q1");
        try {
            assertThatThrownBy(
                            () ->
                                    ComputeEngine.run(
                                            "SELECT * FROM q1",
                                            inputs,
                                            () -> {
                                                throw new NoClassDefFoundError(
                                                        "Could not initialize class"
                                                                + " org.duckdb.DuckDBNative");
                                            },
                                            ComputeEngine.STARTUP))
                    .isInstanceOf(ComputeEngine.ComputeException.class)
                    .hasMessageContaining("计算环境不可用");
        } finally {
            ComputeEngine.resetAvailability();
        }
    }
}
