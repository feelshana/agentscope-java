package io.agentscope.dataagent.dataset;

import static org.assertj.core.api.Assertions.assertThat;

import io.agentscope.dataagent.web.persistence.jpa.DatasetEntity;
import io.agentscope.dataagent.web.persistence.jpa.DatasetRepository;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

/** Values of object statistics tables: read at publish, shown by open_table, periods checked. */
class DetailValuesTest {
    private static final String PATH = "details/scene.yml";

    @TempDir Path home;
    private Path published;
    private TableMix mix;

    @BeforeEach
    void publish() throws Exception {
        published = home.resolve("published");
        DetailDeclarationTest.write(
                published,
                "models/pay_scene/metadata.yml",
                """
                name: pay_scene
                table_reference: {schema: zbjy, table: pay_scene}
                columns:
                  - {name: period_id, type: VARCHAR}
                  - {name: client_name, type: VARCHAR}
                  - {name: index_name, type: VARCHAR}
                  - {name: scene_type, type: VARCHAR}
                  - {name: users_num, type: BIGINT}
                """);
        DetailDeclarationTest.write(
                published,
                PATH,
                """
                model: pay_scene
                entry: paid_user_scene
                subject: 付费用户分场景
                description: 没有总数行，总数查考核指标表
                columns: [period_id, client_name, index_name, scene_type, users_num]
                time: {column: period_id, format: yyyymm, latest_lag_days: 31}
                grain: [period_id, client_name, index_name, scene_type]
                scope:
                  - {column: client_name}
                  - {column: index_name, default: 付费活跃用户}
                non_additive: [users_num]
                """);
        CaliberCompiler.sync(published);
    }

    private DetailDeclaration declaration() {
        return DetailDeclaration.compiled(published).get(PATH);
    }

    private List<MdlTypes.MdlIssue> write(DetailValues values, List<List<String>> asked) {
        DatasetEntity table = new DatasetEntity();
        table.setTableName("pay_scene");
        DatasetRepository repository = Mockito.mock(DatasetRepository.class);
        Mockito.when(repository.findByGroupId("g")).thenReturn(List.of(table));
        DatasetService datasets =
                Mockito.mock(
                        DatasetService.class,
                        call -> {
                            if ("tableMix".equals(call.getMethod().getName())) return mix;
                            if (!"detailValues".equals(call.getMethod().getName())) return null;
                            asked.add(call.getArgument(2));
                            return values;
                        });
        return new RowCatalogs(datasets, repository).write("g", published, published);
    }

    @Test
    void publishingReadsTextColumnsAndTheCardListsThemPerProduct() {
        List<List<String>> asked = new java.util.ArrayList<>();
        DetailValues values =
                new DetailValues(
                        "202611",
                        List.of("client_name", "index_name", "scene_type"),
                        List.of(
                                List.of("咪咕悦看与云书店", "付费活跃用户", "咪咕悦看APP"),
                                List.of("咪咕视频", "付费活跃用户", "咪咕爱看APP"),
                                List.of("咪咕视频", "体育会员付费用户", "咪咕爱看APP")),
                        List.of());
        assertThat(write(values, asked)).isEmpty();
        // Neither the time column nor the measure is a value to choose from.
        assertThat(asked).containsExactly(List.of("client_name", "index_name", "scene_type"));

        assertThat(CaliberContext.table(published, "paid_user_scene"))
                .contains("没有总数行，总数查考核指标表", "平台读自 202611 这一期")
                .contains("- client_name = 咪咕悦看与云书店；index_name：付费活跃用户；scene_type：咪咕悦看APP\n")
                .contains("- client_name = 咪咕视频；index_name：付费活跃用户、体育会员付费用户；scene_type：咪咕爱看APP\n");
    }

    /** spec173: summary rows next to detail rows stop the release until a person decides. */
    @Test
    void aMixedTableDoesNotShipAsAnObjectStatisticsTableUnlessKept() {
        mix =
                new TableMix(
                        TableMix.MIXED,
                        "202611",
                        List.of(new TableMix.Column("scene_type", List.of("全部"))));
        DetailValues none = new DetailValues(null, List.of(), List.of(), List.of());
        assertThat(write(none, new java.util.ArrayList<>()))
                .singleElement()
                .satisfies(
                        i -> {
                            assertThat(i.severity()).isEqualTo("error");
                            assertThat(i.message()).contains("scene_type", "全部", "改为组合表");
                        });
        TableMix.keep(published.resolveSibling("workspace"), "pay_scene", true);
        try {
            assertThat(write(none, new java.util.ArrayList<>()))
                    .noneMatch(i -> "error".equals(i.severity()));
        } finally {
            TableMix.keep(published.resolveSibling("workspace"), "pay_scene", false);
        }
    }

    @Test
    void anUnreadableOrEmptyTableShipsWithoutValuesAndSaysSo() {
        assertThat(write(null, new java.util.ArrayList<>()))
                .singleElement()
                .satisfies(
                        i -> {
                            assertThat(i.severity()).isEqualTo("warning");
                            assertThat(i.message()).contains(PATH, "读取取值失败");
                        });
        assertThat(
                        write(
                                new DetailValues(null, List.of(), List.of(), List.of()),
                                new java.util.ArrayList<>()))
                .singleElement()
                .satisfies(i -> assertThat(i.message()).contains("都没有数据"));
        assertThat(Files.exists(published.resolve("name-catalogs/detail.scene.json"))).isFalse();
        assertThat(CaliberContext.table(published, "paid_user_scene"))
                .contains("对象统计表")
                .doesNotContain("各列实际取值");
    }

    @Test
    void columnsWithTooManyValuesAreNamedNotListed() {
        String card =
                new DetailValues(
                                "202611",
                                List.of("client_name"),
                                List.of(List.of("咪咕视频"), List.of("咪咕音乐")),
                                List.of("scene_type"))
                        .render(declaration());
        assertThat(card).contains("- client_name：咪咕视频、咪咕音乐\n", "- scene_type：取值很多");
    }

    @Test
    void periodsMustUseTheDeclaredFormat() {
        String head =
                "SELECT scene_type, users_num FROM paid_user_scene WHERE client_name = '咪咕视频' AND"
                        + " index_name = '付费活跃用户' AND ";
        for (String wrong :
                List.of(
                        "period_id >= '20261001' AND period_id <= '20261130'",
                        "period_id BETWEEN '20261001' AND '20261130'",
                        "period_id IN ('202610', '20261101')",
                        "`period_id` = '2026-11'",
                        "period_id = 20261101",
                        "period_id = '202613'"))
            assertThat(DetailQueryGate.check(published, head + wrong))
                    .as(wrong)
                    .contains("时间条件写法不对", "yyyymm", "不要据此回答没有数据");
        for (String right :
                List.of(
                        "period_id = '202611'",
                        "period_id BETWEEN '202610' AND '202611'",
                        "period_id IN ('202610', '202611')",
                        "period_id LIKE '2026%'"))
            assertThat(DetailQueryGate.check(published, head + right)).as(right).isNull();
        // A wrong period inside CASE WHEN silently gives NULL, so it is refused as well.
        assertThat(
                        DetailQueryGate.check(
                                published,
                                "SELECT scene_type, MAX(CASE WHEN period_id = '20261001' THEN"
                                        + " users_num END) AS m10 FROM paid_user_scene WHERE"
                                        + " client_name = '咪咕视频' AND index_name = '付费活跃用户' AND"
                                        + " period_id = '202611' GROUP BY scene_type"))
                .contains("20261001");
    }
}
