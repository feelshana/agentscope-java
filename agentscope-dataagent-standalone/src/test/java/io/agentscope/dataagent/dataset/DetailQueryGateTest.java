package io.agentscope.dataagent.dataset;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** spec160 (ADR0161): run_sql in a caliber knowledge base reads only detail entries, safely. */
class DetailQueryGateTest {
    @TempDir Path published;

    @BeforeEach
    void publish() throws Exception {
        DetailDeclarationTest.write(
                published, "models/rpt_play/metadata.yml", DetailDeclarationTest.PLAY_MODEL);
        DetailDeclarationTest.write(
                published, "models/active/metadata.yml", DetailDeclarationTest.ACTIVE_MODEL);
        DetailDeclarationTest.write(published, "calibers/active.yml", DetailDeclarationTest.ACTIVE);
        DetailDeclarationTest.write(published, "details/play.yml", DetailDeclarationTest.PLAY);
        CaliberCompiler.sync(published);
    }

    @Test
    void withoutPublishedDetailTablesRunSqlStaysClosed() throws Exception {
        java.nio.file.Files.delete(published.resolve("details/play.yml"));
        assertThat(DetailQueryGate.check(published, "SELECT 1"))
                .isEqualTo(DetailQueryGate.CALIBER_ONLY);
        assertThat(DetailQueryGate.check(null, "SELECT 1")).isEqualTo(DetailQueryGate.CALIBER_ONLY);
    }

    @Test
    void acceptsQueriesThatKeepTheDeclaration() {
        assertThat(
                        DetailQueryGate.check(
                                published,
                                "SELECT pid, pname, SUM(vv) AS plays FROM play_detail WHERE dayid ="
                                    + " '2026-12-06' AND scene_type_five = '咪咕视频APP' GROUP BY pid,"
                                    + " pname ORDER BY plays DESC LIMIT 20"))
                .isNull();
        // Day and scene pinned by equality, so each pid sums one row.
        assertThat(
                        DetailQueryGate.check(
                                published,
                                "SELECT pname, SUM(vvuv) FROM play_detail WHERE dayid ="
                                    + " '2026-12-06' AND scene_type_five = '咪咕视频APP' GROUP BY pid,"
                                    + " pname"))
                .isNull();
        // Two days side by side, the comparison of spec160 §6.
        assertThat(
                        DetailQueryGate.check(
                                published,
                                "WITH t AS (SELECT * FROM play_detail WHERE dayid IN ('2026-12-04',"
                                    + " '2026-12-05') AND scene_type_five = '咪咕视频APP') SELECT pid,"
                                    + " MAX(CASE WHEN dayid = '2026-12-05' THEN vvuv END) -"
                                    + " MAX(CASE WHEN dayid = '2026-12-04' THEN vvuv END) AS diff"
                                    + " FROM t GROUP BY pid ORDER BY diff LIMIT 20"))
                .isNull();
        // Grouping by the scope column is as good as filtering it.
        assertThat(
                        DetailQueryGate.check(
                                published,
                                "SELECT scene_type_five, SUM(vv) FROM play_detail"
                                        + " WHERE dayid BETWEEN '2026-12-01' AND '2026-12-07'"
                                        + " GROUP BY scene_type_five"))
                .isNull();
    }

    @Test
    void refusesTheRawTableCaliberTablesAndUnparsableSql() {
        assertThat(
                        DetailQueryGate.check(
                                published, "SELECT * FROM rpt_play WHERE dayid = '2026-12-06'"))
                .contains("对象统计表的原表", "play_detail");
        assertThat(DetailQueryGate.check(published, "SELECT cnt FROM active"))
                .contains("汇总指标表只能用 query_cube");
        assertThat(DetailQueryGate.check(published, "SELECT * FROM active_caliber"))
                .contains("汇总指标表只能用 query_cube");
        assertThat(
                        DetailQueryGate.check(
                                published,
                                "SELECT * FROM play_detail p JOIN active a ON 1 = 1"
                                        + " WHERE dayid = '2026-12-06' AND scene_type_five = 'x'"))
                .contains("active");
        assertThat(DetailQueryGate.check(published, "SELECT FROM WHERE")).contains("无法解析");
    }

    @Test
    void refusesMissingTimeOrScopeAndSumsOfNonAdditiveColumns() {
        assertThat(
                        DetailQueryGate.check(
                                published,
                                "SELECT pid FROM play_detail WHERE scene_type_five = '咪咕视频APP'"))
                .contains("必须带时间条件 dayid");
        assertThat(
                        DetailQueryGate.check(
                                published,
                                "SELECT pid FROM play_detail WHERE dayid = '2026-12-06'"))
                .contains("必须筛选或按 scene_type_five 分组", "咪咕视频APP");
        // spec181: listed next to each row, the range needs no condition.
        assertThat(
                        DetailQueryGate.check(
                                published,
                                "SELECT scene_type_five, pid FROM play_detail WHERE dayid ="
                                        + " '2026-12-06'"))
                .isNull();
        // A literal mentioning the column does not count as a condition.
        assertThat(
                        DetailQueryGate.check(
                                published,
                                "SELECT pid FROM play_detail WHERE dayid = '2026-12-06'"
                                        + " AND pname = 'scene_type_five'"))
                .contains("scene_type_five");
        assertThat(
                        DetailQueryGate.check(
                                published,
                                "SELECT pid, SUM(vvuv) FROM play_detail"
                                        + " WHERE dayid BETWEEN '2026-12-01' AND '2026-12-07'"
                                        + " AND scene_type_five = '咪咕视频APP' GROUP BY pid"))
                .contains("vvuv 不可相加", "dayid");
        assertThat(
                        DetailQueryGate.check(
                                published,
                                "SELECT SUM(t.vvuv) FROM (SELECT * FROM play_detail WHERE dayid ="
                                        + " '2026-12-06' AND scene_type_five = 'x') t"))
                .contains("vvuv 不可相加");
    }
}
