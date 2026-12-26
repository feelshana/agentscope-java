package io.agentscope.dataagent.dataset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.agentscope.dataagent.web.persistence.jpa.DatasetEntity;
import io.agentscope.dataagent.web.persistence.jpa.DatasetGroupEntity;
import io.agentscope.dataagent.web.persistence.jpa.DatasetRepository;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * spec163 A4: calibers, scope dimensions and value aliases are configured by a person on the
 * caliber page; the assistant only drafts the table description and measures.
 */
class CaliberPageConfigTest {
    @TempDir Path home;
    private final DatasetGroupService groups = mock(DatasetGroupService.class);
    private final DatasetRepository datasets = mock(DatasetRepository.class);
    private final TableProvisioner provisioner = mock(TableProvisioner.class);
    private final MdlPublishService publisher = mock(MdlPublishService.class);
    private MdlWorkspaceService workspace;
    private CaliberService service;
    private DimensionDictionaryService dimensions;
    private Path root;

    static final String WHOLE =
            """
            model: vip_m
            name: vip
            scenario:
              subject: 会员规模
              measures:
                - {column: cnt_zd, name: members}
            """;

    @BeforeEach
    void setUp() throws Exception {
        workspace =
                new MdlWorkspaceService(
                        new WrenProperties("wren", home.toString(), "dataagent", "mysql", 10),
                        (cwd, timeout, args) -> new WrenCli.Result(0, ""));
        service = new CaliberService(groups, workspace, datasets, provisioner, publisher);
        dimensions = new DimensionDictionaryService(groups, workspace, service);
        DatasetGroupEntity kb = new DatasetGroupEntity("g", "alice", "会员", "");
        kb.setKnowledgeMode(DatasetGroupEntity.MODE_CALIBER);
        when(groups.getGroup("alice", "g")).thenReturn(kb);
        when(groups.getGroup("bob", "g")).thenThrow(new DatasetException("知识库不存在", 404));
        root = workspace.workspaceRoot("g");
        write(
                "models/vip_m/metadata.yml",
                "name: vip_m\n"
                        + "columns:\n"
                        + "  - {name: cnt_zd, type: BIGINT}\n"
                        + "  - {name: channel_type, type: VARCHAR}\n"
                        + "  - {name: vip_type_6, type: VARCHAR}\n");
        write(".platform/datasets.json", "{\"d1\": \"vip_m\"}");
        write("raw/docs/会员.md", "适用模型：`vip_m`\n");
        write("calibers/vip.yml", WHOLE);
        DatasetEntity dataset = new DatasetEntity();
        dataset.setId("d1");
        dataset.setTableName("ds_vip");
        dataset.setRowCount(10);
        dataset.setUpdatedAt(Instant.parse("2026-12-01T00:00:00Z"));
        dataset.setOrigin("upload");
        when(datasets.findByGroupId("g")).thenReturn(List.of(dataset));
    }

    private static CaliberService.RowEdit row(String value, String... synonyms) {
        return new CaliberService.RowEdit(
                null,
                List.of(synonyms),
                Map.of("vip_type_6", List.of(value)),
                null,
                null,
                null,
                false);
    }

    @Test
    void pageCreatesRenamesAndDeletesCalibersAndStampsThemReviewedByThePerson() throws Exception {
        service.saveRows(
                "alice",
                "g",
                "calibers/vip.yml",
                List.of(
                        new CaliberService.RowChange(null, "足球通", row("足球通会员", "足球"), false),
                        new CaliberService.RowChange(null, "篮球通", row("篮球通会员"), false)));
        String yaml = Files.readString(root.resolve("calibers/vip.yml"));
        assertThat(yaml).contains("足球通会员", "篮球通会员", "subject: 会员规模");
        var review = CaliberReviews.read(root).get("calibers/vip.yml");
        assertThat(review.rows().get("足球通").reviewedBy()).isEqualTo("alice");
        assertThat(review.rows().get("足球通").verifiedHash()).isNull();
        assertThat(CaliberSources.read(root).rows().get("calibers/vip.yml").get("足球通").kind())
                .isEqualTo(CaliberSources.EDIT);
        assertThat(root.resolve("cubes/vip_metrics/metadata.yml")).exists();

        service.saveRows(
                "alice",
                "g",
                "calibers/vip.yml",
                List.of(
                        new CaliberService.RowChange("篮球通", "篮球会员", row("篮球通会员"), false),
                        new CaliberService.RowChange("足球通", null, null, true)));
        yaml = Files.readString(root.resolve("calibers/vip.yml"));
        assertThat(yaml).contains("篮球会员").doesNotContain("足球通");
        review = CaliberReviews.read(root).get("calibers/vip.yml");
        assertThat(review.rows()).containsOnlyKeys("篮球会员");

        // Removing the last caliber leaves a whole-table list.
        service.saveRows(
                "alice",
                "g",
                "calibers/vip.yml",
                List.of(new CaliberService.RowChange("篮球会员", null, null, true)));
        assertThat(Files.readString(root.resolve("calibers/vip.yml"))).doesNotContain("calibers");
    }

    @Test
    void anAssessmentMainWithDeductionsUnderItCannotBeDeletedOnThePage() throws Exception {
        write(
                "models/vip_m/metadata.yml",
                "name: vip_m\n"
                        + "columns:\n"
                        + "  - {name: cnt_zd, type: BIGINT}\n"
                        + "  - {name: monthid, type: VARCHAR}\n"
                        + "  - {name: vip_type_6, type: VARCHAR}\n");
        write(
                "calibers/vip.yml",
                """
                model: vip_m
                name: vip
                scenario:
                  subject: 会员规模
                  time: {column: monthid, grain: month, format: yyyymm}
                  measures:
                    - {column: cnt_zd, name: members}
                calibers:
                  - name: 健身精品
                    where: {vip_type_6: 健身}
                    value: {measure: cnt_zd, stored: monthly, unit: 款, scale: 1}
                    assess: {owner: 互娱, item: 科创, role: main, method: latest, window: {from: 202601, to: 202612}, target: 2, op: ">="}
                offline:
                  - {name: 软硬一体, owner: 互娱, item: 科创, role: deduction, main: 健身精品, target: 1个}
                """);
        String before = Files.readString(root.resolve("calibers/vip.yml"));
        assertThatThrownBy(
                        () ->
                                service.saveRows(
                                        "alice",
                                        "g",
                                        "calibers/vip.yml",
                                        List.of(
                                                new CaliberService.RowChange(
                                                        "健身精品", null, null, true))))
                .hasMessageContaining("考核主指标")
                .hasMessageContaining("软硬一体")
                .hasMessageContaining("保留");
        assertThat(Files.readString(root.resolve("calibers/vip.yml"))).isEqualTo(before);
    }

    @Test
    void ambiguousOrReservedCalibersAreRefusedBeforeAnythingIsWritten() throws Exception {
        assertThatThrownBy(
                        () ->
                                service.saveRows(
                                        "alice",
                                        "g",
                                        "calibers/vip.yml",
                                        List.of(
                                                new CaliberService.RowChange(
                                                        null, "足球通", row("足球通会员", "体育"), false),
                                                new CaliberService.RowChange(
                                                        null, "篮球通", row("篮球通会员", "体育"), false))))
                .hasMessageContaining("说法「体育」同时指口径");
        assertThatThrownBy(
                        () ->
                                service.saveRows(
                                        "alice",
                                        "g",
                                        "calibers/vip.yml",
                                        List.of(
                                                new CaliberService.RowChange(
                                                        null, "足球通", row("足球通会员"), false),
                                                new CaliberService.RowChange(
                                                        null, "足球", row("足球通会员"), false))))
                .hasMessageContaining("条件完全相同");
        assertThatThrownBy(
                        () ->
                                service.saveRows(
                                        "alice",
                                        "g",
                                        "calibers/vip.yml",
                                        List.of(
                                                new CaliberService.RowChange(
                                                        null,
                                                        CaliberList.WHOLE_TABLE,
                                                        row("x"),
                                                        false))))
                .hasMessageContaining("保留名称");
        assertThat(Files.readString(root.resolve("calibers/vip.yml"))).isEqualTo(WHOLE);
    }

    @Test
    void othersCannotSaveAndRevocationWhileQueuedIsHonoured() throws Exception {
        var change = List.of(new CaliberService.RowChange(null, "足球通", row("足球通会员"), false));
        assertThatThrownBy(() -> service.saveRows("bob", "g", "calibers/vip.yml", change))
                .hasMessageContaining("知识库不存在");
        assertThatThrownBy(
                        () ->
                                dimensions.save(
                                        "bob",
                                        "g",
                                        "calibers/vip.yml",
                                        List.of(scope("channel_type", "全部"))))
                .hasMessageContaining("知识库不存在");
        DatasetGroupEntity kb = new DatasetGroupEntity("g", "carol", "会员", "");
        when(groups.getGroup("carol", "g"))
                .thenReturn(kb)
                .thenThrow(new DatasetException("没有管理权限", 403));
        assertThatThrownBy(() -> service.saveRows("carol", "g", "calibers/vip.yml", change))
                .hasMessageContaining("没有管理权限");
        assertThat(Files.readString(root.resolve("calibers/vip.yml"))).isEqualTo(WHOLE);
    }

    private static DimensionDictionaryService.ColumnSetting scope(String column, String total) {
        return new DimensionDictionaryService.ColumnSetting(
                column,
                DimensionDictionaryService.ROLE_SCOPE,
                "渠道",
                List.of("渠道"),
                total,
                total,
                null,
                null,
                List.of(
                        new DimensionDictionaryService.ValueSetting(
                                "省专渠道", List.of("省专"), null, null, false, false)));
    }

    @Test
    void dimensionsPageWritesScopeIntoTheListAndAliasesIntoTheDictionary() throws Exception {
        var view =
                dimensions.save(
                        "alice",
                        "g",
                        "calibers/vip.yml",
                        List.of(
                                scope("channel_type", "全部"),
                                new DimensionDictionaryService.ColumnSetting(
                                        "vip_type_6",
                                        DimensionDictionary.ROLE_CONDITION,
                                        "会员类型",
                                        List.of(),
                                        null,
                                        null,
                                        null,
                                        null,
                                        List.of())));
        String yaml = Files.readString(root.resolve("calibers/vip.yml"));
        assertThat(yaml).contains("column: channel_type", "name: channel_type_dim", "total: 全部");
        String dict = Files.readString(root.resolve("dimensions/vip.yml"));
        assertThat(dict).contains("省专渠道", "省专", "role: condition", "label: 会员类型");
        assertThat(dict).doesNotContain("total");
        assertThat(view.columns())
                .extracting(DimensionDictionaryService.Column::column)
                .containsExactly("channel_type", "vip_type_6");
        assertThat(view.columns().get(0).role()).isEqualTo(DimensionDictionaryService.ROLE_SCOPE);
        assertThat(view.columns().get(1).role()).isEqualTo(DimensionDictionary.ROLE_CONDITION);
        assertThat(Files.readString(root.resolve("cubes/vip_metrics/metadata.yml")))
                .contains("channel_type_dim", "省专");

        // A scope column cannot also be a condition, and saving without it drops the scope.
        assertThatThrownBy(
                        () ->
                                dimensions.save(
                                        "alice",
                                        "g",
                                        "calibers/vip.yml",
                                        List.of(
                                                new DimensionDictionaryService.ColumnSetting(
                                                        "nowhere", "scope", null, null, "全部", null,
                                                        null, null, null))))
                .hasMessageContaining("不是本表可用的维度列");
        dimensions.save("alice", "g", "calibers/vip.yml", List.of());
        assertThat(Files.readString(root.resolve("calibers/vip.yml"))).doesNotContain("scope");
        assertThat(root.resolve("dimensions/vip.yml")).doesNotExist();
    }

    private static DimensionDictionaryService.ColumnSetting condition(
            String column, String role, String defaultValue) {
        return new DimensionDictionaryService.ColumnSetting(
                column, role, null, List.of(), null, defaultValue, null, null, List.of());
    }

    private CaliberList savedList() throws Exception {
        return CaliberList.parse(
                        "calibers/vip.yml", Files.readString(root.resolve("calibers/vip.yml")))
                .list();
    }

    @Test
    void dimensionsPageSetsWhatACombinationTableReadsWhenTheQuestionDoesNotSay() throws Exception {
        String lookup =
                WHOLE.replace(
                                "  measures:",
                                "  time: {column: period_id, grain: month, format: yyyyMM}\n"
                                        + "  measures:")
                        + "lookup:\n  totals: [全部]\n  read: full\n";
        write(
                "models/vip_m/metadata.yml",
                Files.readString(root.resolve("models/vip_m/metadata.yml"))
                        + "  - {name: period_id, type: VARCHAR}\n");
        write("calibers/vip.yml", lookup);
        String role = DimensionDictionary.ROLE_CONDITION;
        var view =
                dimensions.save(
                        "alice",
                        "g",
                        "calibers/vip.yml",
                        List.of(
                                condition("vip_type_6", role, "足球通"),
                                new DimensionDictionaryService.ColumnSetting(
                                        "channel_type",
                                        DimensionDictionaryService.ROLE_SCOPE,
                                        null,
                                        List.of(),
                                        "全部",
                                        "省专渠道",
                                        null,
                                        null,
                                        List.of())));
        // Such a table answers from its lookup defaults, so scope columns are written there too.
        assertThat(savedList().lookup().defaults())
                .isEqualTo(Map.of("vip_type_6", "足球通", "channel_type", "省专渠道"));
        assertThat(savedList().lookup().read()).isEqualTo("full");
        assertThat(view.columns())
                .extracting(DimensionDictionaryService.Column::defaultValue)
                .containsExactlyInAnyOrder("足球通", "省专渠道");

        // The calibers page sends no defaults, so it never writes back what it showed before.
        service.saveLookup(
                "alice",
                "g",
                "calibers/vip.yml",
                new CaliberList.Lookup(List.of("全部", "合计"), null, null, null));
        assertThat(savedList().lookup().totals()).containsExactly("全部", "合计");
        assertThat(savedList().lookup().defaults())
                .isEqualTo(Map.of("vip_type_6", "足球通", "channel_type", "省专渠道"));

        // Summary values need no default, and a column no longer used for filtering keeps none.
        dimensions.save(
                "alice",
                "g",
                "calibers/vip.yml",
                List.of(condition("vip_type_6", role, "全部"), scope("channel_type", "全部")));
        assertThat(savedList().lookup().defaults()).isEmpty();
        dimensions.save(
                "alice", "g", "calibers/vip.yml", List.of(condition("vip_type_6", role, "足球通")));
        dimensions.save(
                "alice",
                "g",
                "calibers/vip.yml",
                List.of(condition("vip_type_6", DimensionDictionaryService.ROLE_UNSET, "足球通")));
        assertThat(savedList().lookup().defaults()).isEmpty();

        // A filter column without a default saves like any other.
        dimensions.save(
                "alice", "g", "calibers/vip.yml", List.of(condition("vip_type_6", role, null)));
        assertThat(savedList().lookup().defaults()).isEmpty();

        // A table answered by its calibers has no such defaults.
        write("calibers/vip.yml", WHOLE);
        dimensions.save(
                "alice", "g", "calibers/vip.yml", List.of(condition("vip_type_6", role, "足球通")));
        assertThat(savedList().lookup()).isNull();
    }

    @Test
    void savingTheScopeKeepsAReviewedTableDescriptionReviewedByTheSaver() throws Exception {
        CaliberList list = CaliberList.parse("calibers/vip.yml", WHOLE).list();
        CaliberService.stampReviewed(
                root, "calibers/vip.yml", list, java.util.Set.of(), true, "bob");
        dimensions.save("alice", "g", "calibers/vip.yml", List.of(scope("channel_type", "全部")));
        var review = CaliberReviews.read(root).get("calibers/vip.yml");
        assertThat(review.scenarioReviewedBy()).isEqualTo("alice");
        CaliberList saved =
                CaliberList.parse(
                                "calibers/vip.yml",
                                Files.readString(root.resolve("calibers/vip.yml")))
                        .list();
        assertThat(CaliberReviews.scenarioReviewed(review, saved)).isTrue();
    }

    @Test
    void assistantMayNotTouchPagePartsButMayEditTheDescription() {
        String withRows = WHOLE + "calibers:\n" + "  - {name: 足球通, where: {vip_type_6: 足球通会员}}\n";
        CaliberList before = CaliberList.parse("calibers/vip.yml", withRows).list();
        assertThat(CaliberPageParts.agentViolation(null, before))
                .isEqualTo(CaliberPageParts.REFUSAL);
        assertThat(
                        CaliberPageParts.agentViolation(
                                before,
                                CaliberList.parse(
                                                "calibers/vip.yml", withRows.replace("会员规模", "会员数"))
                                        .list()))
                .isNull();
        assertThat(
                        CaliberPageParts.agentViolation(
                                before,
                                CaliberList.parse(
                                                "calibers/vip.yml",
                                                withRows.replace("足球通会员", "足球会员"))
                                        .list()))
                .isNotNull();
        assertThat(
                        CaliberPageParts.agentViolation(
                                null, CaliberList.parse("calibers/vip.yml", WHOLE).list()))
                .isNull();
    }

    private void twoMeasures() throws Exception {
        write(
                "models/vip_m/metadata.yml",
                "name: vip_m\n"
                        + "columns:\n"
                        + "  - {name: cnt_zd, type: BIGINT}\n"
                        + "  - {name: ratio, type: DOUBLE}\n"
                        + "  - {name: vip_type_6, type: VARCHAR}\n");
        write(
                "calibers/vip.yml",
                """
                model: vip_m
                name: vip
                scenario:
                  subject: 会员规模
                  measures:
                    - {column: cnt_zd, name: members, default: true}
                    - {column: ratio, name: share}
                """);
    }

    private static CaliberService.RowEdit measured(String value, String measure) {
        return new CaliberService.RowEdit(
                null,
                List.of(),
                Map.of("vip_type_6", List.of(value)),
                null,
                null,
                null,
                false,
                measure);
    }

    @Test
    void calibersWithTheSameConditionAreTwinsOnlyWhenTheyReportTheSameMeasure() throws Exception {
        twoMeasures();
        service.saveRows(
                "alice",
                "g",
                "calibers/vip.yml",
                List.of(
                        new CaliberService.RowChange(null, "足球通", measured("足球通会员", null), false),
                        new CaliberService.RowChange(
                                null, "足球通占比", measured("足球通会员", "ratio"), false)));
        String yaml = Files.readString(root.resolve("calibers/vip.yml"));
        assertThat(yaml).contains("measure: ratio");
        CaliberList list = CaliberList.parse("calibers/vip.yml", yaml).list();
        assertThat(list.twinProblems()).isEmpty();
        assertThat(
                        service.overview("alice", "g").stream()
                                .filter(x -> "calibers/vip.yml".equals(x.listPath()))
                                .findFirst()
                                .orElseThrow()
                                .rows()
                                .stream()
                                .filter(r -> r.name().equals("足球通占比"))
                                .findFirst()
                                .orElseThrow()
                                .measure())
                .isEqualTo("ratio");
        // The default measure written out explicitly is still the same measure.
        assertThatThrownBy(
                        () ->
                                service.saveRows(
                                        "alice",
                                        "g",
                                        "calibers/vip.yml",
                                        List.of(
                                                new CaliberService.RowChange(
                                                        null,
                                                        "足球通人数",
                                                        measured("足球通会员", "cnt_zd"),
                                                        false))))
                .hasMessageContaining("条件完全相同")
                .hasMessageContaining("指标列");
    }

    @Test
    void aDocumentAddingOnlyAssessmentSettingsMergesIntoAPersonsCaliber() throws Exception {
        twoMeasures();
        service.saveRows(
                "alice",
                "g",
                "calibers/vip.yml",
                List.of(new CaliberService.RowChange(null, "足球通", measured("足球通会员", null), false)));
        String before = Files.readString(root.resolve("calibers/vip.yml"));
        String assessed =
                before.replace(
                        "    vip_type_6: 足球通会员\n",
                        "    vip_type_6: 足球通会员\n  value:\n    measure: ratio\n");
        assertThat(assessed).isNotEqualTo(before);
        assertThat(
                        CaliberSources.apply(
                                root,
                                "calibers/vip.yml",
                                before,
                                assessed,
                                CaliberSources.DOCUMENT,
                                "alice",
                                Map.of("会员.md", "h1")))
                .isNull();
        CaliberSources.State state = CaliberSources.read(root);
        assertThat(state.conflicts()).isEmpty();
        // A question the document leaves in an empty pending merges as well.
        String asked = assessed.replace("  value:\n", "  pending: 换算系数待确认\n  value:\n");
        assertThat(
                        CaliberSources.apply(
                                root,
                                "calibers/vip.yml",
                                assessed,
                                asked,
                                CaliberSources.DOCUMENT,
                                "alice",
                                Map.of("会员.md", "h1")))
                .isNull();
        state = CaliberSources.read(root);
        assertThat(state.conflicts()).isEmpty();
        assertThat(state.rows().get("calibers/vip.yml").get("足球通").kind())
                .isEqualTo(CaliberSources.EDIT);

        // Changing the condition itself is the person's call: kept as a conflict to choose.
        String moved = before.replace("足球通会员", "篮球通会员");
        assertThat(
                        CaliberSources.apply(
                                root,
                                "calibers/vip.yml",
                                before,
                                moved,
                                CaliberSources.DOCUMENT,
                                "alice",
                                Map.of("会员.md", "h1")))
                .isNotNull();
        assertThat(CaliberSources.read(root).conflicts()).hasSize(1);
    }

    @Test
    void aConflictIsSettledByKeepingTheCurrentRowOrTakingTheDocumentVersion() throws Exception {
        twoMeasures();
        service.saveRows(
                "alice",
                "g",
                "calibers/vip.yml",
                List.of(new CaliberService.RowChange(null, "足球通", measured("足球通会员", null), false)));
        String before = Files.readString(root.resolve("calibers/vip.yml"));
        String moved = before.replace("足球通会员", "篮球通会员");
        CaliberSources.apply(
                root,
                "calibers/vip.yml",
                before,
                moved,
                CaliberSources.DOCUMENT,
                "alice",
                Map.of("会员.md", "h1"));
        assertThat(CaliberSources.read(root).conflicts()).hasSize(1);
        assertThatThrownBy(
                        () ->
                                service.resolveConflict(
                                        "bob", "g", "calibers/vip.yml", "足球通", "current"))
                .isInstanceOf(DatasetException.class);

        service.resolveConflict("alice", "g", "calibers/vip.yml", "足球通", "current");
        assertThat(CaliberSources.read(root).conflicts()).isEmpty();
        assertThat(Files.readString(root.resolve("calibers/vip.yml"))).isEqualTo(before);

        CaliberSources.apply(
                root,
                "calibers/vip.yml",
                before,
                moved,
                CaliberSources.DOCUMENT,
                "alice",
                Map.of("会员.md", "h1"));
        service.resolveConflict("alice", "g", "calibers/vip.yml", "足球通", "document");
        assertThat(CaliberSources.read(root).conflicts()).isEmpty();
        assertThat(Files.readString(root.resolve("calibers/vip.yml")))
                .contains("篮球通会员")
                .doesNotContain("足球通会员");
        assertThat(CaliberSources.read(root).rows().get("calibers/vip.yml").get("足球通").kind())
                .isEqualTo(CaliberSources.DOCUMENT);
    }

    private void write(String relative, String content) throws Exception {
        Path file = root.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }
}
