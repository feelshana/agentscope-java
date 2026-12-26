package io.agentscope.dataagent.dataset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** spec173: a table's type is decided by summary and detail values found in one column. */
class TableMixTest {
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 26);
    private static final CaliberList.Time MONTH =
            new CaliberList.Time("period_id", "month", "yyyymm");
    private static final String DETAIL = "details/pay_freq.yml";
    private static final String LIST = "calibers/pay_freq.yml";
    private static final TableMix MIX =
            new TableMix(
                    TableMix.MIXED, "202611", List.of(new TableMix.Column("lvl2", List.of("全部"))));

    @TempDir Path root;
    private Connection connection;

    @BeforeEach
    void open() throws Exception {
        connection = DriverManager.getConnection("jdbc:h2:mem:");
        sql(
                "CREATE TABLE t (period_id VARCHAR(8), area VARCHAR(20), kind VARCHAR(20), name"
                        + " VARCHAR(40), uv BIGINT)");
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

    private void row(String period, String area, String kind, String name) throws Exception {
        sql(
                "INSERT INTO t VALUES ('"
                        + period
                        + "','"
                        + area
                        + "','"
                        + kind
                        + "','"
                        + name
                        + "',1)");
    }

    private TableMix read(CaliberList.Time time, Map<String, String> fixed) throws Exception {
        Map<String, String> types = new LinkedHashMap<>();
        for (String c : List.of("PERIOD_ID", "AREA", "KIND", "NAME")) types.put(c, "VARCHAR(20)");
        types.put("UV", "BIGINT");
        CaliberList.Time upper =
                time == null
                        ? null
                        : new CaliberList.Time("PERIOD_ID", time.grain(), time.format());
        return TableMix.read(connection, "T", "\"", types, upper, fixed, TODAY);
    }

    @Test
    void onlyAColumnHoldingBothIsMixed() throws Exception {
        row("202611", "全国", "全部", "大屏3D用户规模(总计)");
        row("202611", "全国", "点播", "收入");
        TableMix mix = read(MONTH, Map.of());
        assertThat(mix.isMixed()).isTrue();
        assertThat(mix.period()).isEqualTo("202611");
        // 全国 alone is what the table covers; a name containing 总计 is an ordinary value.
        assertThat(mix.columns()).containsExactly(new TableMix.Column("KIND", List.of("全部")));
    }

    @Test
    void eachColumnKeepsItsOwnSummaryValues() throws Exception {
        row("202611", "全国", "总体", "a");
        row("202611", "北京", "新增", "b");
        assertThat(read(MONTH, Map.of()).columns())
                .containsExactly(
                        new TableMix.Column("AREA", List.of("全国")),
                        new TableMix.Column("KIND", List.of("总体")));
        assertThat(read(MONTH, Map.of()).totals()).containsExactly("全国", "总体");
    }

    @Test
    void summaryAndDetailInDifferentPeriodsAreNotMixed() throws Exception {
        row("202610", "全国", "全部", "a");
        row("202611", "全国", "点播", "a");
        assertThat(read(MONTH, Map.of()).status()).isEqualTo(TableMix.PLAIN);
        // Older data than the recent periods is read from its newest one.
        sql("DELETE FROM t");
        row("202401", "全国", "全部", "a");
        row("202401", "全国", "点播", "a");
        assertThat(read(MONTH, Map.of()).period()).isEqualTo("202401");
    }

    @Test
    void anEmptyTableIsNotCalledPlainAndFixedRowsAreRespected() throws Exception {
        assertThat(read(MONTH, Map.of())).isNull();
        row("202611", "全国", "全部", "a");
        row("202611", "全国", "点播", "a");
        assertThat(read(MONTH, Map.of("KIND", "点播")).status()).isEqualTo(TableMix.PLAIN);
        assertThat(read(null, Map.of()).isMixed()).isTrue();
        assertThat(MIX.without(java.util.Set.of("LVL2")).isMixed()).isFalse();
    }

    @Test
    void theAccountingPeriodIsRecognisedButNotTheRecordTime() {
        DatasetSampling.Summary sample =
                new DatasetSampling.Summary(
                        1,
                        "SUCCESS",
                        "",
                        2,
                        1000,
                        "",
                        List.of(
                                column("modify_time", "2026-12-01 00:00:00", "NATIVE"),
                                column("uv", "202611", null),
                                column("period_id", "202611", null)));
        assertThat(TableMix.timeOf(sample, Map.of("uv", "BIGINT"))).isEqualTo(MONTH);
        // An older stored sample has no finding and stays readable.
        String json = DatasetSampling.encode(sample).replace(",\"mix\":null", "");
        assertThat(TableMix.stored(json)).isNull();
        assertThat(
                        TableMix.stored(
                                DatasetSampling.encode(
                                        DatasetSampling.withRole(
                                                DatasetSampling.withMix(sample, MIX),
                                                "FACT",
                                                true))))
                .isEqualTo(MIX);
    }

    private static DatasetSampling.ColumnSample column(String name, String value, String format) {
        return new DatasetSampling.ColumnSample(name, List.of(value), 0, 1, false, false, format);
    }

    // ------------------------------------------------------------------ draft files

    private void project() throws Exception {
        DetailDeclarationTest.write(
                root,
                "models/pay_freq/metadata.yml",
                """
                name: pay_freq
                table_reference: {schema: zbjy, table: pay_freq}
                columns:
                  - {name: period_id, type: VARCHAR}
                  - {name: company_id, type: VARCHAR}
                  - {name: client_name, type: VARCHAR, properties: {displayName: 产品}}
                  - {name: index_name, type: VARCHAR}
                  - {name: lvl1, type: VARCHAR}
                  - {name: lvl2, type: VARCHAR}
                  - {name: modify_time, type: VARCHAR}
                  - {name: uv, type: BIGINT}
                """);
    }

    private static final String DECLARATION =
            """
            model: pay_freq
            entry: paid_user_freq
            subject: 付费用户分频率
            description: 每行一个产品的人数；用 SQL 查询入口按条件筛选。
            columns: [period_id, client_name, index_name, lvl1, lvl2, uv]
            time: {column: period_id, format: yyyymm, latest_lag_days: 31}
            grain: [period_id, client_name, index_name, lvl1, lvl2]
            scope:
              - {column: client_name}
              - {column: index_name, default: 付费活跃用户}
            non_additive: [uv]
            routes:
              - {ask: [付费频率拆分], note: 查本表}
            """;

    @Test
    void aDeclarationBecomesACombinationTable() throws Exception {
        project();
        DetailDeclarationTest.write(root, DETAIL, DECLARATION);
        CaliberCompiler.sync(root);
        assertThat(root.resolve("views/paid_user_freq")).exists();

        DetailDeclaration d = DetailDeclaration.compiled(root).get(DETAIL);
        assertThat(TableMixDraft.convert(root, DETAIL, d, MIX)).isEqualTo(LIST);
        assertThat(CaliberCompiler.sync(root)).isEmpty();

        assertThat(root.resolve(DETAIL)).doesNotExist();
        assertThat(root.resolve("views/paid_user_freq")).doesNotExist();
        var compiled = CaliberCompiler.compile(root, LIST, Files.readString(root.resolve(LIST)));
        assertThat(compiled.errors()).isEmpty();
        CaliberList list = compiled.list();
        assertThat(list.wholeTable()).isTrue();
        assertThat(list.lookup().totals()).containsExactly("全部");
        assertThat(list.lookup().defaults()).containsExactly(Map.entry("index_name", "付费活跃用户"));
        assertThat(list.scenario().description()).isEqualTo("每行一个产品的人数；");
        assertThat(CaliberRows.dimensions(list, DimensionDictionary.read(root, LIST)))
                .extracting(CaliberRows.Dimension::column)
                .containsExactly("client_name", "index_name", "lvl1", "lvl2");
        assertThat(DimensionDictionary.read(root, LIST).column("client_name").label())
                .isEqualTo("产品");
    }

    @Test
    void aConversionThatCannotCompileChangesNothing() throws Exception {
        project();
        String noMeasure = DECLARATION.replace(", uv]", "]").replace("non_additive: [uv]\n", "");
        DetailDeclarationTest.write(root, DETAIL, noMeasure);
        DetailDeclaration d = DetailDeclaration.parse(DETAIL, noMeasure).declaration();
        assertThatThrownBy(() -> TableMixDraft.convert(root, DETAIL, d, MIX))
                .isInstanceOf(DatasetException.class)
                .hasMessageContaining("没有数值列");
        assertThat(root.resolve(DETAIL)).exists();
        assertThat(root.resolve(LIST)).doesNotExist();
    }

    @Test
    void aNewListIsFilledOnceAndAPersonsRoleStays() throws Exception {
        project();
        String yaml =
                """
                model: pay_freq
                scenario:
                  subject: 付费用户分频率
                  time: {column: period_id, grain: month, format: yyyymm}
                  measures:
                    - {column: uv, name: users}
                """;
        DetailDeclarationTest.write(root, LIST, yaml);
        DetailDeclarationTest.write(
                root, "dimensions/pay_freq.yml", "columns:\n  index_name: {role: \"off\"}\n");
        assertThat(TableMixDraft.fill(root, LIST, null)).isFalse();
        assertThat(TableMixDraft.fill(root, LIST, new TableMix(TableMix.PLAIN, null, null)))
                .isFalse();
        assertThat(TableMixDraft.fill(root, LIST, MIX)).isTrue();
        assertThat(TableMixDraft.fill(root, LIST, MIX)).isFalse();
        CaliberList list = CaliberList.parse(LIST, Files.readString(root.resolve(LIST))).list();
        assertThat(CaliberRows.dimensions(list, DimensionDictionary.read(root, LIST)))
                .extracting(CaliberRows.Dimension::column)
                .containsExactlyInAnyOrder("client_name", "lvl1", "lvl2");
    }

    @Test
    void keepingATableIsRememberedAndCanBeTakenBack() {
        TableMix.keep(root, "Pay_Freq", true);
        assertThat(TableMix.kept(root, "pay_freq")).isTrue();
        TableMix.keep(root, "pay_freq", false);
        assertThat(TableMix.kept(root, "pay_freq")).isFalse();
    }
}
