package io.agentscope.dataagent.tools.data;

import static org.assertj.core.api.Assertions.assertThat;

import io.agentscope.dataagent.dataset.TableMix;
import io.agentscope.dataagent.dataset.WrenProjectAccess.Project;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Function;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** spec173: the data decides which draft file a table gets, whatever the document calls it. */
class MixedTableGuardTest {
    private static final String DETAIL =
            """
            model: freq
            entry: freq_detail
            subject: 付费频率
            columns: [period_id, lvl2, uv]
            time: {column: period_id, format: yyyymm}
            grain: [period_id, lvl2]
            """;
    private static final String LIST =
            """
            model: freq
            scenario:
              subject: 付费频率
              time: {column: period_id, grain: month, format: yyyymm}
              measures:
                - {column: uv, name: users}
            """;
    private static final Function<String, TableMix> MIXED =
            m ->
                    new TableMix(
                            TableMix.MIXED,
                            "202611",
                            List.of(new TableMix.Column("lvl2", List.of("全部"))));
    private static final Function<String, TableMix> UNREAD = m -> null;

    @TempDir Path root;
    private Project project;

    @BeforeEach
    void draft() throws Exception {
        write(
                "models/freq/metadata.yml",
                "name: freq\ncolumns:\n  - {name: period_id, type: VARCHAR}\n"
                        + "  - {name: lvl2, type: VARCHAR}\n  - {name: uv, type: BIGINT}\n");
        write("raw/docs/频率.md", "对象统计表：`freq`\n");
        project = new Project("u", "g", "库", root, false, false, true);
    }

    private void write(String path, String text) throws Exception {
        Path file = root.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, text, StandardCharsets.UTF_8);
    }

    private String guard(String path, String text, Function<String, TableMix> mixes) {
        return WrenProjectFilesystem.caliberGuard(null, project, path, null, text, mixes);
    }

    @Test
    void aMixedTableGetsAListAndNoDeclaration() {
        assertThat(guard("details/freq.yml", DETAIL, MIXED))
                .contains("lvl2", "全部", "calibers/<名称>.yml");
        assertThat(guard("calibers/freq.yml", LIST, MIXED)).isNull();
        assertThat(
                        guard(
                                "calibers/freq.yml",
                                LIST.replace(
                                        "  time: {column: period_id, grain: month, format:"
                                                + " yyyymm}\n",
                                        ""),
                                MIXED))
                .contains("time");
    }

    @Test
    void anUnreadOrPlainTableFollowsItsDocument() {
        for (Function<String, TableMix> mixes :
                List.<Function<String, TableMix>>of(
                        UNREAD, m -> new TableMix(TableMix.PLAIN, "202611", List.of()))) {
            assertThat(guard("details/freq.yml", DETAIL, mixes)).isNull();
            assertThat(guard("calibers/freq.yml", LIST, mixes)).contains("对象统计表");
        }
    }

    @Test
    void aDeclarationFixingTheColumnOrAlreadyInUseStaysEditable() throws Exception {
        String fixed =
                DETAIL.replace("period_id, lvl2, uv", "period_id, uv")
                        .replace(
                                "grain: [period_id, lvl2]",
                                "grain: [period_id]\nfixed: {lvl2: 点播}");
        assertThat(guard("details/freq.yml", fixed, MIXED)).isNull();
        write("details/freq.yml", DETAIL);
        assertThat(guard("details/freq.yml", DETAIL, MIXED)).isNull();
    }
}
