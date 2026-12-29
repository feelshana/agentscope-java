package io.agentscope.dataagent.dataset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class DashboardPanelDependenciesTest {
    private static final String SQL = "var SQL_UA_PROVINCE = 'SELECT province, dau FROM daily';";
    private static final String LEGACY =
            """
            <script>
            (function() {
              %s
              var PANELS = [
                {id:'ua_trend', title:'全国趋势', load:readTrend, render:plot},
                {id:'ua_province', title:'省份活跃分布', kind:'chart',
                 load:async function(ctx){return await ctx.query(SQL_UA_PROVINCE);},
                 render:function(res, el){plot(el,rowsOf(res),COLOR);}}
              ];
              PANELS.forEach(function(p) {
                dataagent.panel({id:p.id,title:p.title,load:p.load,render:p.render});
              });
              function rowsOf(res) { return res.rows.map(r => ({value:r[0]})); }
              const plot = (el, rows) => { el.textContent = rows.length; };
              function readTrend() { return 'unrelated'; }
            })();
            </script>
            """;

    @Test
    void providesDirectSqlAndHelpersWithoutExpandingEditScope() {
        String page = LEGACY.formatted(SQL + "\nconst COLOR='#3166CD';");
        String result = DashboardPanelScope.read(page, "ua_province", 0, 0);
        assertThat(result)
                .contains("ctx.query(SQL_UA_PROVINCE)", "省份活跃分布")
                .contains("【只读依赖】", SQL, "const COLOR=", "function rowsOf", "const plot =")
                .doesNotContain("ua_trend", "readTrend", "unrelated", "PANELS", "forEach")
                .endsWith(DashboardPanelScope.PANEL_END);
        assertThatThrownBy(() -> DashboardPanelScope.replace(page, "ua_province", SQL, ""))
                .isInstanceOf(DatasetException.class);
        assertThatThrownBy(
                        () ->
                                DashboardPanelScope.validate(
                                        page, page.replace(SQL, ""), "ua_province"))
                .isInstanceOf(DatasetException.class);
        String next =
                DashboardPanelScope.replace(
                        page,
                        "ua_province",
                        "SQL_UA_PROVINCE",
                        "'SELECT province, day, dau FROM daily'");
        assertThat(next).contains(SQL);
        assertThat(DashboardPanelScope.read(next, "ua_province", 0, 0)).doesNotContain(SQL);
    }

    @Test
    void readsWholeMultilineBindingsWithoutFollowingFurtherReferences() {
        for (String value :
                new String[] {
                    "const SQL_UA_PROVINCE = 'SELECT province, '\n + 'dau FROM daily';",
                    "let SQL_UA_PROVINCE = ['SELECT province,',\n'dau FROM daily'].join(' ');",
                    "var SQL_UA_PROVINCE = 'SELECT province, dau FROM ' + TABLE_NAME;"
                }) {
            String page = LEGACY.formatted("const TABLE_NAME = 'indirect';\n" + value);
            assertThat(DashboardPanelScope.read(page, "ua_province", 0, 0))
                    .containsOnlyOnce(value)
                    .doesNotContain("indirect", "readTrend");
        }
    }

    @Test
    void offsetsCountOnlyPanelLinesAndDependenciesAppearOnceOnTheLastPage() {
        String page = LEGACY.formatted(SQL);
        assertThat(DashboardPanelScope.read(page, "ua_province", 0, 1))
                .contains("offset=1")
                .doesNotContain(SQL, DashboardPanelScope.PANEL_END);
        assertThat(DashboardPanelScope.read(page, "ua_province", 1, 99))
                .containsOnlyOnce(SQL)
                .endsWith(DashboardPanelScope.PANEL_END);
        assertThatThrownBy(() -> DashboardPanelScope.read(page, "ua_province", 3, 1))
                .isInstanceOf(DatasetException.class);
    }

    @Test
    void omitsShadowedNamesDecoysAndUnrelatedBindings() {
        String page =
                """
                <script>const SQL_ONLY_OTHER_SCRIPT = 'otherScript';</script>
                <script>
                // const SQL_OK = 'comment';
                const decoy = "var SQL_OK = 'string';";
                const SQL_OK = `SELECT province,
                    day FROM daily`;
                function other() { const SQL_HIDDEN = 'wrongScope'; }
                const SQL_LOCAL = 'shadowed';
                const res = 'parameter';
                const prop = 'member';
                const comment = 'commentDecoy';
                var SQL_DUP = 'ambiguous1';
                var SQL_DUP = 'ambiguous2';
                dataagent.panel({
                    id:'a', title:'province',
                    load:async function(ctx) {
                      const SQL_LOCAL = 'local';
                      return ctx.query(SQL_OK, SQL_ONLY_OTHER_SCRIPT, SQL_HIDDEN, SQL_LOCAL, SQL_DUP);
                    },
                    render(res,el){ el.textContent = res.prop; /* comment */ }
                });
                </script>
                """;
        assertThat(DashboardPanelScope.read(page, "a", 0, 0))
                .contains("SELECT province", "day FROM daily")
                .doesNotContain(
                        "otherScript",
                        "'comment'",
                        "'string'",
                        "wrongScope",
                        "shadowed",
                        "parameter",
                        "member",
                        "commentDecoy",
                        "ambiguous");
    }

    @Test
    void doesNotExposeAnOuterDeclarationShadowedByAWrapperParameter() {
        String page =
                LEGACY.formatted("")
                        .replace("(function() {", SQL + "\n(function(SQL_UA_PROVINCE) {");
        assertThat(DashboardPanelScope.read(page, "ua_province", 0, 0))
                .contains("ctx.query(SQL_UA_PROVINCE)", "function rowsOf")
                .doesNotContain(SQL);
    }

    @Test
    void skipsOversizeOrPanelDefinitionsWithoutTruncatingTheRest() {
        String page =
                LEGACY.formatted(
                        "const SQL_UA_PROVINCE = 'oversize"
                                + "x".repeat(12_000)
                                + "';\n"
                                + "function COLOR(){dataagent.panel({id:'other',"
                                + " title:'hidden'});}");
        assertThat(DashboardPanelScope.read(page, "ua_province", 0, 0))
                .doesNotContain("oversize", "hidden", "function COLOR")
                .contains("function rowsOf")
                .endsWith(DashboardPanelScope.PANEL_END);
    }
}
