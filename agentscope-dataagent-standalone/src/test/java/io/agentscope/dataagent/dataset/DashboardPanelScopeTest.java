package io.agentscope.dataagent.dataset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.dataagent.tools.data.DashboardFilesystem;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DashboardPanelScopeTest {
    private static final String TARGET =
            """
            dataagent.panel({
              title:"省份活跃", id:'pv', kind:'chart', element:document.getElementById('pv'),
              load:async({query})=>query(`SELECT province, dau FROM active WHERE day=${date()}`),
              render(rows,element){ /* }) */ draw(element, rows, 'bar') }
            });
            """;
    private static final String PAGE =
            "<html><script>const shared=42;\n"
                    + "dataagent.registerPanels([{id:'pv',title:'省份活跃'},{id:'b', title:'其他'}]);\n"
                    + TARGET
                    + "dataagent.panel({id:'b', title:'其他',render(){draw('bar')}});\n"
                    + "</script></html>";

    private static String legacyPage() {
        StringBuilder others = new StringBuilder();
        for (int i = 1; i <= 16; i++) {
            others.append("{id:'extra")
                    .append(i)
                    .append("',title:'其他',kind:'chart',load:readRows,render:draw},\n");
        }
        return """
        <html><script>
        var PANEL_HANDLES = {};
        var PANELS = [
          /* 日活跃趋势 */
          {id:'ua_trend', title:'日活跃用户趋势', kind:'chart',
           load:function(){return sqlUaTrend();},
           render:function(res,el){renderChart(el,{color:'#3166CD',data:rowsOf(res)});}},
          /* 省份活跃分布 */
          {id:'ua_province', title:'省份活跃分布', kind:'chart',
           load:function(){return SQL_UA_PROVINCE;},
           render:function(res,el){renderChart(el,{color:'#3166CD',data:rowsOf(res)});}},
          %s
        ];
        async function setup() {
          await dataagent.registerPanels(PANELS.map(function(p){ return {id:p.id, title:p.title}; }));
          PANELS.forEach(function(p){
            var el = document.getElementById(p.id);
            PANEL_HANDLES[p.id] = dataagent.panel({
              id: p.id, title: p.title, element: el, kind: p.kind, load: p.load, render: p.render
            });
          });
        }
        setup();
        </script></html>
        """
                .formatted(others);
    }

    @Test
    void legacyLoopScopesReadsAndEditsToOneOfEighteenLiteralEntries() {
        String page = legacyPage().replace("\n", "\r\n");
        String trend = "ua_trend";
        String province = "ua_province";
        DashboardPanelScope.validate(page, page, trend);
        DashboardPanelScope.validate(page, page, province);
        assertThat(DashboardPanelScope.read(page, trend, 0, 0))
                .contains("日活跃用户趋势", "sqlUaTrend()", "renderChart")
                .doesNotContain("ua_province", "SQL_UA_PROVINCE", "extra", "PANEL_HANDLES");
        assertThat(DashboardPanelScope.read(page, province, 0, 0))
                .contains("省份活跃分布", "SQL_UA_PROVINCE")
                .doesNotContain("ua_trend", "sqlUaTrend", "extra", "PANEL_HANDLES");

        String renamed = DashboardPanelScope.replace(page, province, "省份活跃分布", "各省活跃用户分布");
        DashboardPanelScope.validate(page, renamed, province);
        assertThat(renamed).isEqualTo(page.replace("title:'省份活跃分布'", "title:'各省活跃用户分布'"));
        String recolored = DashboardPanelScope.replace(page, trend, "#3166CD", "#7856D8");
        DashboardPanelScope.validate(page, recolored, trend);
        assertThat(recolored).isEqualTo(page.replaceFirst("#3166CD", "#7856D8"));
    }

    @Test
    void protectsExistingDomAccessButAllowsLiteralChartStylesOnOneLegacyPanel() {
        String hint = "var hint=document.getElementById('ua_trend_hint');";
        String chart =
                "renderChart(el,{color:['#2563eb','#16a34a','#f59e0b'],series:[{type:'line',smooth:true}]});";
        String page =
                legacyPage()
                        .replace(
                                "renderChart(el,{color:'#3166CD',data:rowsOf(res)});",
                                hint + chart);
        String color = DashboardPanelScope.replace(page, "ua_trend", "#2563eb", "#7856D8");
        assertThat(color).isEqualTo(page.replaceFirst("#2563eb", "#7856D8"));
        String after =
                DashboardPanelScope.replace(
                        color, "ua_trend", "type:'line',smooth:true", "type:'bar',smooth:false");
        DashboardPanelScope.validate(page, after, "ua_trend");
        assertThat(after).containsOnlyOnce("#7856D8").containsOnlyOnce("type:'bar'");
        for (String change :
                new String[] {
                    "var hint=document.getElementById('ua_province');",
                    hint + "hint.remove();",
                    hint + "window.other=1;",
                    hint + "document.getElementById('other');",
                    hint + "PANELS[1].title='bad';",
                    "",
                    "var hint=globalThis.document;"
                }) {
            assertThatThrownBy(() -> DashboardPanelScope.replace(page, "ua_trend", hint, change))
                    .isInstanceOf(DatasetException.class);
            assertThatThrownBy(
                            () ->
                                    DashboardPanelScope.validate(
                                            page, after.replace(hint, change), "ua_trend"))
                    .isInstanceOf(DatasetException.class);
        }
        for (String replacement :
                new String[] {
                    "newValue",
                    "'blue'+run()",
                    "'red',fn()",
                    "window.color",
                    "'red';hint.remove();'"
                }) {
            assertThatThrownBy(
                            () ->
                                    DashboardPanelScope.replace(
                                            page, "ua_trend", "'#2563eb'", replacement))
                    .isInstanceOf(DatasetException.class);
        }
        String decoy = page.replace(hint, hint + "const s=\"{color:'red'}\";");
        assertThatThrownBy(() -> DashboardPanelScope.replace(decoy, "ua_trend", "red", "blue"))
                .isInstanceOf(DatasetException.class);
    }

    @Test
    void titleChangeKeepsOnlyThisPanelsRegistrationAndConfigurationInSync() {
        String page = PAGE.replace("title:'其他'", "title:'省份活跃'");
        String renamed =
                DashboardPanelScope.replace(page, "pv", "title:\"省份活跃\"", "title:\"各省活跃用户分布\"");
        DashboardPanelScope.validate(page, renamed, "pv");
        assertThat(renamed)
                .isEqualTo(
                        page.replace("id:'pv',title:'省份活跃'", "id:'pv',title:'各省活跃用户分布'")
                                .replace("title:\"省份活跃\"", "title:\"各省活跃用户分布\""));
        assertThat(DashboardPanelScope.replace(page, "pv", "title:'省份活跃'", "title:'各省活跃用户分布'"))
                .isEqualTo(renamed);
        String sameQuotes = PAGE.replace("title:\"省份活跃\"", "title:'省份活跃'");
        String paired = DashboardPanelScope.replace(sameQuotes, "pv", "title:'省份活跃'", "title:'分省'");
        assertThat(paired).isEqualTo(sameQuotes.replace("title:'省份活跃'", "title:'分省'"));
        DashboardPanelScope.validate(sameQuotes, paired, "pv");
        assertThatThrownBy(
                        () ->
                                DashboardPanelScope.validate(
                                        page, page.replace("title:\"省份活跃\"", "title:\"不同\""), "pv"))
                .isInstanceOf(DatasetException.class);
    }

    @Test
    void legacyLoopProtectsTheRegistrationAndOtherPanelsOnEditAndFinalValidation() {
        String page = legacyPage();
        for (String original :
                new String[] {"PANEL_HANDLES", "sqlUaTrend()", "ua_province", "title:p.title"}) {
            assertThatThrownBy(
                            () ->
                                    DashboardPanelScope.replace(
                                            page, "ua_province", original, "other"))
                    .as("edit %s", original)
                    .isInstanceOf(DatasetException.class);
            assertThatThrownBy(
                            () ->
                                    DashboardPanelScope.validate(
                                            page, page.replace(original, "other"), "ua_province"))
                    .as("final validation %s", original)
                    .isInstanceOf(DatasetException.class);
        }
    }

    @Test
    void legacyLoopRejectsAmbiguityAndMismatchedForwardingBeforeGeneration() {
        String page = legacyPage();
        for (String invalid :
                new String[] {
                    page.replace("'extra1'", "'ua_province'"),
                    page.replace("'ua_province'", "getPanelId()"),
                    page.replace("id: p.id", "id: other.id"),
                    page.replace("render: p.render", "render: other.render"),
                    page.replace("PANELS.forEach", "other.forEach"),
                    page.replace("setup() {", "setup(PANELS) {"),
                    page.replace("var el =", "p = replacement; var el ="),
                    page.replace("var el =", "p.id = 'other'; var el ="),
                    page.replace("var el =", "PANELS.push(extra); var el ="),
                    page.replace("var el =", "PANELS = other; var el ="),
                    page.replace("var el =", "var PANELS = []; var el ="),
                    page.replace("var PANELS = [", "var PANELS = [...extra,"),
                    page.replace("];", "].filter(Boolean);"),
                    page.replace("dataagent.panel({", "/* dataagent.panel({ */ draw({"),
                    page.replace(
                            "setup();", "setup(); dataagent.panel({id:'ua_province',title:'其他'});")
                }) {
            assertThatThrownBy(() -> DashboardPanelScope.validate(invalid, invalid, "ua_province"))
                    .as("invalid forwarding in %s", invalid)
                    .isInstanceOfSatisfying(
                            DatasetException.class,
                            error -> assertThat(error.status()).isEqualTo(409));
        }
    }

    @Test
    void legacyLoopIgnoresDecoysAndDoesNotAllowNewAccessToOtherEntries() {
        String page =
                legacyPage()
                        .replace("var PANELS =", "/* var PANELS = []; */ const PANELS =")
                        .replace(
                                "PANELS.forEach(function(p){",
                                """
                                const sample = 'PANELS.forEach(function(p){ dataagent.panel({id:p.id}) });';
                                PANELS.forEach(p => { prepareElement(p.id); });
                                PANELS.forEach((p) => {
                                """);
        DashboardPanelScope.validate(page, page, "ua_province");
        assertThat(DashboardPanelScope.replace(page, "ua_province", "#3166CD", "#7856D8"))
                .containsOnlyOnce("#7856D8");
        assertThatThrownBy(
                        () ->
                                DashboardPanelScope.replace(
                                        page,
                                        "ua_province",
                                        "return SQL_UA_PROVINCE;",
                                        "PANELS.forEach(q => q.title = 'bad'); return"
                                                + " SQL_UA_PROVINCE;"))
                .isInstanceOf(DatasetException.class);
    }

    @Test
    void readAndEditOnlyTheSelectedPanelAmongEighteen() {
        String page = PAGE;
        for (int n = 1; n <= 16; n++) {
            page =
                    page.replace(
                            "</script>",
                            "dataagent.panel({id:'extra"
                                    + n
                                    + "', render(){draw('bar')}});</script>");
        }
        assertThat(DashboardPanelScope.read(page, "pv", 0, 0))
                .contains("省份活跃", "SELECT province", "render(")
                .doesNotContain("extra", "shared", "其他");
        String query = "province, day, dau";
        String next = DashboardPanelScope.replace(page, "pv", "province, dau", query);
        next =
                DashboardPanelScope.replace(
                        next,
                        "pv",
                        "draw(element, rows, 'bar')",
                        "const s=document.createElement('select');element.append(s);"
                            + "s.onchange=()=>draw(element,rows.filter(r=>r.province===s.value),'line')");
        next = DashboardPanelScope.replace(next, "pv", "title:'省份活跃'", "title:'分省趋势'");
        DashboardPanelScope.validate(page, next, "pv");
        assertThat(next)
                .contains("title:'分省趋势'", query, "s.onchange")
                .endsWith(page.substring(page.indexOf("dataagent.panel({id:'b'")));
    }

    @Test
    void scopeDoesNotFollowQuotesCommentsNestedIdsOrAnotherPanel() {
        String sample =
                "<script> // dataagent.panel({id:'pv'})\n"
                        + "const fake=\"dataagent.panel({id:'pv'})\";\n"
                        + "dataagent.panel(el, {load:()=>({id:'pv'}),'id':'other',render(){}});"
                        + "dataagent.panel(el2, {render(){draw(')'.replace(/[),']/g,''))},"
                        + " /* chart */ 'id':'pv'});</script>";
        assertThat(DashboardPanelScope.read(sample, "pv", 0, 0))
                .contains("draw(')'.replace")
                .doesNotContain("other", "fake");
        assertThatThrownBy(
                        () ->
                                DashboardPanelScope.validate(
                                        PAGE, PAGE.replace("shared=42", "shared=43"), "pv"))
                .isInstanceOf(DatasetException.class);
        assertThatThrownBy(
                        () ->
                                DashboardPanelScope.validate(
                                        PAGE, PAGE.replace("'bar'", "'line'"), "pv"))
                .isInstanceOf(DatasetException.class);
        assertThatThrownBy(() -> DashboardPanelScope.replace(PAGE, "pv", PAGE, TARGET))
                .isInstanceOf(DatasetException.class);
        assertThatThrownBy(
                        () ->
                                DashboardPanelScope.replace(
                                        PAGE, "pv", "getElementById('pv')", "getElementById('b')"))
                .isInstanceOf(DatasetException.class);
        assertThatThrownBy(
                        () ->
                                DashboardPanelScope.replace(
                                        PAGE,
                                        "pv",
                                        "draw(element, rows, 'bar')",
                                        "document.getElementById('b').remove()"))
                .isInstanceOf(DatasetException.class);
        assertThatThrownBy(() -> DashboardPanelScope.replace(PAGE, "pv", "省份活跃", "新名字"))
                .hasMessageContaining("多个匹配");
        assertThatThrownBy(
                        () ->
                                DashboardPanelScope.replace(
                                        PAGE, "pv", "province, dau", "province </script><script>"))
                .isInstanceOf(DatasetException.class);
    }

    @Test
    void ambiguousOrUnsupportedShapesFailClosed() {
        for (String page :
                new String[] {
                    PAGE.replace(TARGET, TARGET + TARGET),
                    PAGE.replace(TARGET, ""),
                    PAGE.replace(TARGET, "dataagent.panel({id:myId, title:'pv'})"),
                    PAGE.replace(TARGET, "dataagent.panel({id:'pv', ...other})"),
                    PAGE.replace(TARGET, "dataagent.panel({id:'pv',render(){)")
                }) {
            assertThatThrownBy(() -> DashboardPanelScope.validate(page, page, "pv"))
                    .isInstanceOf(DatasetException.class)
                    .hasMessageContaining("取消面板选择");
        }
    }

    @Test
    void scopedFileToolsBlockWholeWritesAndBatchChangesAndPreserveLineEndings(@TempDir Path root)
            throws Exception {
        String path = "apps/dashboard/index.html";
        Path file = root.resolve(path);
        Files.createDirectories(file.getParent());
        String original = PAGE.replace("\n", "\r\n");
        Files.writeString(file, original);
        var service = mock(DashboardService.class);
        var ctx = mock(RuntimeContext.class);
        var workspace = new DashboardService.Workspace(null, root, "pv");
        when(service.file(eq(workspace), eq(path), anyBoolean())).thenReturn(file);
        when(service.withWorkspace(eq(ctx), any()))
                .thenAnswer(
                        call ->
                                call.<Function<DashboardService.Workspace, ?>>getArgument(1)
                                        .apply(workspace));
        when(service.editPage(eq(ctx), any()))
                .thenAnswer(
                        call ->
                                call.<Function<DashboardService.Workspace, ?>>getArgument(1)
                                        .apply(workspace));
        var fs = new DashboardFilesystem(service);
        assertThat(fs.read(ctx, path, 0, 1).fileData().content())
                .contains("offset=1")
                .doesNotContain("其他");
        assertThat(fs.write(ctx, path, "<html>new</html>").isSuccess()).isFalse();
        assertThat(fs.edit(ctx, path, "bar", "line", true).isSuccess()).isFalse();
        assertThat(fs.edit(ctx, path, "shared", "bad", false).isSuccess()).isFalse();
        assertThat(Files.readString(file)).isEqualTo(original);
        assertThat(fs.edit(ctx, path, "bar", "line", false).isSuccess()).isTrue();
        assertThat(Files.readString(file)).isEqualTo(original.replaceFirst("bar", "line"));
    }
}
