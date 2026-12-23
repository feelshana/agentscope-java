package io.agentscope.dataagent.dataset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.agentscope.dataagent.web.persistence.jpa.DatasetEntity;
import io.agentscope.dataagent.web.persistence.jpa.DatasetRepository;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** spec172: which source tables, and so which BI reports, a query of the snapshot read. */
class QuerySourcesTest {
    private static final String SECOND =
            """
            model: risk_m
            name: risk
            scenario:
              subject: 推荐考核月表
              time: {column: monthid, grain: month, format: yyyymm}
              measures:
                - {column: val, name: kpi_value, label: 指标值}
            calibers:
              - name: 推荐转化率
                where: {index_name: R}
                value: {measure: val, stored: monthly, unit: "%", scale: 100}
                assess: {owner: 视频, item: 推荐, role: main, method: latest, window: {from: 202601, to: 202612}, target: 2, op: ">="}
            """;

    @TempDir Path published;
    private DatasetRepository datasets;
    private RelatedReports reports;

    @BeforeEach
    void publish() throws Exception {
        for (String model : List.of("kpi_m", "risk_m"))
            write(
                    "models/" + model + "/metadata.yml",
                    "name: "
                            + model
                            + "\n"
                            + "table_reference: {catalog: '', schema: bv, table: T_"
                            + model
                            + "}\n"
                            + """
                            columns:
                              - {name: monthid, type: VARCHAR}
                              - {name: index_name, type: VARCHAR}
                              - {name: product, type: VARCHAR}
                              - {name: province, type: VARCHAR}
                              - {name: val, type: VARCHAR}
                            """);
        write("calibers/kpi.yml", CaliberAssessmentTest.LIST + CaliberAssessmentTest.OFFLINE);
        write("calibers/risk.yml", SECOND);
        write("models/rpt_play/metadata.yml", DetailDeclarationTest.PLAY_MODEL);
        write("details/play.yml", DetailDeclarationTest.PLAY);
        CaliberCompiler.sync(published);
        datasets = mock(DatasetRepository.class);
        reports = new RelatedReports(datasets);
        when(datasets.findByGroupId("g"))
                .thenReturn(
                        List.of(
                                dataset("bv", "t_kpi_m", "重点指标月报", "a1"),
                                dataset("bv", "t_risk_m", null, null)));
    }

    @Test
    void anOrdinaryCaliberCubeReadsTheTableOfItsList() {
        var read = cube(Map.of("cube", "kpi_metrics"), "{\"columns\":[],\"rows\":[]}");
        assertThat(read.tables())
                .containsExactly(new QuerySources.Table("bv", "T_kpi_m", List.of()));
        assertThat(read.offline()).isEmpty();
    }

    @Test
    void anAssessmentRowNamesTheTableItsCaliberComesFrom() {
        var one =
                assessment(
                        List.of("caliber:eq:推荐转化率"),
                        "{\"columns\":[\"actual_value\"],\"rows\":[[3]]}");
        assertThat(one.tables())
                .containsExactly(new QuerySources.Table("bv", "T_risk_m", List.of("推荐转化率")));

        var several =
                assessment(
                        List.of("owner:eq:视频"),
                        "{\"columns\":[\"caliber\",\"actual_value\"],\"rows\":[[\"付费活跃\",1],[\"推荐转化率\",2],[\"爆款数量\",null]]}");
        assertThat(several.tables())
                .extracting(QuerySources.Table::table, QuerySources.Table::calibers)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("T_kpi_m", List.of("付费活跃")),
                        org.assertj.core.groups.Tuple.tuple("T_risk_m", List.of("推荐转化率")));
        assertThat(several.offline()).containsExactly("爆款数量");
    }

    @Test
    void anAssessmentCountListsTheTablesItsFiltersLeave() {
        String counts = "{\"columns\":[\"state\",\"item_count\"],\"rows\":[[\"已达标\",2]]}";
        assertThat(assessment(List.of(), counts).tables())
                .extracting(QuerySources.Table::table)
                .containsExactly("T_kpi_m", "T_risk_m");
        assertThat(assessment(List.of("owner:eq:互娱"), counts).tables())
                .singleElement()
                .satisfies(t -> assertThat(t.calibers()).containsExactly("游戏付费", "健身精品"));
        // The state is only known from the data, so it does not narrow the tables.
        assertThat(assessment(List.of("state:eq:已达标"), counts).tables()).hasSize(2);
        assertThat(assessment(List.of("item_role:eq:扣分项", "owner:eq:视频"), counts).tables())
                .singleElement()
                .satisfies(t -> assertThat(t.calibers()).containsExactly("播时用户"));
    }

    @Test
    void aDetailEntryReadsItsDeclaredTable() {
        var read =
                QuerySources.of(
                        published,
                        "run_sql",
                        Map.of("sql", "SELECT pid FROM play_detail WHERE dayid = '2026-12-06'"),
                        "{}");
        assertThat(read.tables()).extracting(QuerySources.Table::table).containsExactly("rpt_play");
    }

    @Test
    void whatCannotBeToldIsLeftOut() {
        assertThat(cube(Map.of("cube", "missing"), "{}").empty()).isTrue();
        assertThat(cube(Map.of("cube", "../kpi_metrics"), "{}").empty()).isTrue();
        assertThat(QuerySources.of(null, "query_cube", Map.of("cube", "kpi"), "{}").empty())
                .isTrue();
        assertThat(
                        QuerySources.of(published, "run_sql", Map.of("sql", "SELECT 1 FROM x"), "")
                                .empty())
                .isTrue();
    }

    @Test
    void theReceiptCarriesConfiguredReportsAndNeverFailsTheQuery() {
        Map<String, Object> receipt = new LinkedHashMap<>();
        reports.describe(
                receipt,
                "g",
                published,
                "query_cube",
                Map.of("cube", "assessment_results"),
                "{\"columns\":[\"caliber\"],\"rows\":[[\"付费活跃\"],[\"推荐转化率\"]]}");
        assertThat(receipt.get("sources"))
                .isEqualTo(
                        List.of(
                                Map.of(
                                        "table", "T_kpi_m",
                                        "reportName", "重点指标月报",
                                        "reportId", "a1",
                                        "calibers", List.of("付费活跃")),
                                Map.of("table", "T_risk_m", "calibers", List.of("推荐转化率"))));
        assertThat(receipt).doesNotContainKey("offline");

        when(datasets.findByGroupId("g")).thenThrow(new IllegalStateException("db"));
        Map<String, Object> untouched = new LinkedHashMap<>();
        reports.describe(
                untouched, "g", published, "query_cube", Map.of("cube", "kpi_metrics"), "{}");
        assertThat(untouched).isEmpty();
    }

    private QuerySources.Result cube(Map<String, Object> args, String payload) {
        return QuerySources.of(published, "query_cube", args, payload);
    }

    private QuerySources.Result assessment(List<String> filters, String payload) {
        return cube(Map.of("cube", "assessment_results", "filters", filters), payload);
    }

    private static DatasetEntity dataset(String schema, String table, String name, String id) {
        DatasetEntity d = new DatasetEntity();
        d.setSchemaName(schema);
        d.setTableName(table);
        d.setReport(name, id);
        return d;
    }

    private void write(String relative, String text) throws Exception {
        Path file = published.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, text);
    }
}
