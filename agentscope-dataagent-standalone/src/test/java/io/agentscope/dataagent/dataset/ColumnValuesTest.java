package io.agentscope.dataagent.dataset;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** spec178 (ADR0186): the dimension values of a knowledge base without caliber lists. */
class ColumnValuesTest {
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 1);
    private static final CaliberList.Time MONTH = new CaliberList.Time("PERIOD", "month", "yyyymm");
    private static final Map<String, String> TYPES = new LinkedHashMap<>();

    static {
        for (String c : List.of("PERIOD", "AREA", "PHONE", "NOTE")) TYPES.put(c, "VARCHAR(200)");
        TYPES.put("UV", "BIGINT");
    }

    @TempDir Path root;
    private Connection connection;

    @BeforeEach
    void open() throws Exception {
        connection = DriverManager.getConnection("jdbc:h2:mem:");
        sql(
                "CREATE TABLE t (period VARCHAR(8), area VARCHAR(200), phone VARCHAR(20), note"
                        + " VARCHAR(200), uv BIGINT)");
        for (String area : List.of("华东", "华南", "西部"))
            sql("INSERT INTO t VALUES ('202611','" + area + "','13','" + "长".repeat(80) + "',1)");
        sql("INSERT INTO t VALUES ('202609','东北','13','x',1)");
    }

    @AfterEach
    void close() throws Exception {
        connection.close();
    }

    private void sql(String text) throws Exception {
        try (Statement st = connection.createStatement()) {
            st.execute(text);
        }
    }

    private static DatasetSampling.Summary sample(DatasetSampling.ColumnSample... columns) {
        return new DatasetSampling.Summary(
                1,
                "SUCCESS",
                "2026-12-01T00:00:00Z",
                100,
                1000,
                "LIMIT",
                List.of(columns),
                null,
                false,
                null);
    }

    private static DatasetSampling.ColumnSample column(String name, int distinct) {
        return new DatasetSampling.ColumnSample(name, List.of("a"), 0, distinct, false, false);
    }

    private ColumnValues read(CaliberList.Time time, DatasetSampling.Summary sample)
            throws Exception {
        return ColumnValues.read(connection, "T", "\"", TYPES, sample, time, TODAY);
    }

    @Test
    void oneFinishedPeriodIsReadAndIdentifiersAndTextsAreLeftOut() throws Exception {
        ColumnValues v = read(MONTH, sample());
        assertThat(v.period()).isEqualTo("202611");
        assertThat(v.time()).isEqualTo(MONTH);
        assertThat(v.columns())
                .containsExactly(new ColumnValues.Column("AREA", List.of("华东", "华南", "西部"), null));
    }

    @Test
    void aTableOfSingleRecordsHasNoDefaultPeriod() throws Exception {
        // Nearly every row has its own phone: rows are records, not results of a period.
        ColumnValues v = read(MONTH, sample(column("PHONE", 95)));
        assertThat(v.time()).isNull();
        assertThat(v.period()).isNull();
        assertThat(v.columns().get(0).values()).contains("东北");
        // So is a table dated by the moment something happened.
        Map<String, String> types = Map.of("PERIOD", "TIMESTAMP");
        assertThat(ColumnValues.statistics(sample(), types, MONTH)).isFalse();
    }

    @Test
    void tooManyValuesAndFailuresSayWhy() throws Exception {
        for (int i = 0; i < 201; i++)
            sql("INSERT INTO t VALUES ('202611','地市" + i + "','13','x',1)");
        assertThat(read(MONTH, sample()).columns().get(0).note()).contains("超过 200");
        Map<String, String> missing = new LinkedHashMap<>(TYPES);
        missing.put("GONE", "VARCHAR(20)");
        ColumnValues v = ColumnValues.read(connection, "T", "\"", missing, sample(), MONTH, TODAY);
        assertThat(v.columns()).last().extracting("name", "values").contains("GONE", List.of());
        assertThat(v.columns().get(v.columns().size() - 1).note()).contains("读取失败");
    }

    private void ship(ColumnValues values) {
        ColumnValues.store(root, "sales_m", values);
    }

    private static ColumnValues.Column areas(int count) {
        List<String> values = new ArrayList<>();
        for (int i = 0; i < count; i++) values.add("地市" + i);
        return new ColumnValues.Column("city", values, null);
    }

    @Test
    void thePromptListsShortColumnsAndTheDefaultPeriod() {
        assertThat(ColumnValues.describe(root, TODAY, Set.of())).isEmpty();
        ship(
                new ColumnValues(
                        "202609",
                        new CaliberList.Time("period", "month", "yyyymm"),
                        List.of(
                                new ColumnValues.Column("area", List.of("华东", "华南"), null),
                                areas(21))));
        assertThat(ColumnValues.describe(root, TODAY, Set.of()))
                .contains("取值读自 202609", "period = '202611'", "area：华东、华南", "共 21 个取值")
                .doesNotContain("地市20");
        // A table whose missing date is asked for gets no default.
        assertThat(ColumnValues.describe(root, TODAY, Set.of("SALES_M")))
                .contains("area：华东")
                .doesNotContain("202611");
    }

    @Test
    void columnsTheModelLeavesOutAreNotShipped() {
        ColumnValues v =
                new ColumnValues(
                                "202609",
                                new CaliberList.Time("period", "month", "yyyymm"),
                                List.of(areas(2)))
                        .only(Set.of("CITY"));
        assertThat(v.columns()).hasSize(1);
        assertThat(v.time()).isNull();
        assertThat(v.only(Set.of("other")).isEmpty()).isTrue();
    }

    @Test
    void aStatisticsQueryMustSayItsPeriod() {
        ship(
                new ColumnValues(
                        "202609",
                        new CaliberList.Time("period", "month", "yyyymm"),
                        List.of(areas(2))));
        String sum = "SELECT SUM(uv) FROM sales_m";
        assertThat(ColumnValues.check(root, sum, TODAY, Set.of())).contains("period = '202611'");
        assertThat(ColumnValues.check(root, sum + " WHERE city='period'", TODAY, Set.of()))
                .isNotNull();
        assertThat(ColumnValues.check(root, sum + " WHERE period='202610'", TODAY, Set.of()))
                .isNull();
        assertThat(ColumnValues.check(root, sum, TODAY, Set.of("sales_m"))).isNull();
        assertThat(ColumnValues.check(root, "SELECT 1 FROM other", TODAY, Set.of())).isNull();
        // The last candidate is the period the values came from.
        assertThat(ColumnValues.latestProbes(root, sum, TODAY))
                .extracting(DetailQueryGate.Probe::period)
                .containsExactly("202611", "202610", "202609");
    }

    @Test
    void anUnknownValueNamesTheNearOnes() {
        ship(
                new ColumnValues(
                        null,
                        null,
                        List.of(new ColumnValues.Column("area", List.of("华东", "华南"), null))));
        String from = "SELECT * FROM sales_m s WHERE ";
        assertThat(ColumnValues.nearValues(root, from + "s.area = '华东区'"))
                .contains("「华东区」不在 area", "华东")
                .contains("由你判断");
        assertThat(ColumnValues.nearValues(root, from + "area IN ('华南', '海外')"))
                .contains("「海外」", "这一列有：华东、华南")
                .doesNotContain("「华南」");
        assertThat(ColumnValues.nearValues(root, from + "area = '华东'")).isNull();
        assertThat(ColumnValues.nearValues(root, from + "uid = 'x'")).isNull();
        assertThat(ColumnValues.find(root, "SALES_M", List.of("华东区"))).contains("华东（area）");
        assertThat(ColumnValues.find(root, "other", List.of("华东区"))).isNull();
    }

    /** Many tables: the prompt lists them, values come with the table that is read. */
    @Test
    void manyTablesAreListedAndTheirValuesReadOnDemand() throws Exception {
        for (int i = 0; i <= ModelDirectory.WHOLE; i++) {
            assertThat(ModelDirectory.describe(root)).isNull();
            java.nio.file.Files.createDirectories(root.resolve("models/t" + i));
            java.nio.file.Files.writeString(
                    root.resolve("models/t" + i + "/metadata.yml"),
                    """
                    name: %s
                    columns:
                      - {name: area, type: VARCHAR, properties: {displayName: 大区, description: 很长的说明}}
                    properties: {description: 销售表}
                    """
                            .formatted(i == 0 ? "sales_m" : "t" + i));
        }
        java.nio.file.Files.writeString(
                root.resolve("relationships.yml"),
                "relationships:\n  - {join_type: MANY_TO_ONE, condition: t1.a = t2.a}\n");
        ship(
                new ColumnValues(
                        "202609",
                        new CaliberList.Time("period", "month", "yyyymm"),
                        List.of(new ColumnValues.Column("area", List.of("华东"), null))));
        assertThat(ModelDirectory.describe(root))
                .contains("## sales_m", "销售表", "字段：大区", "MANY_TO_ONE：t1.a = t2.a")
                .doesNotContain("很长的说明");
        assertThat(ColumnValues.describe(root, TODAY, Set.of()))
                .contains("period = '202611'")
                .doesNotContain("华东");
        assertThat(ColumnValues.describeTable(root, "sales_m", TODAY, Set.of()))
                .contains("area：华东", "period = '202611'");
        assertThat(ColumnValues.describeTable(root, "t1", TODAY, Set.of())).isEmpty();
    }
}
