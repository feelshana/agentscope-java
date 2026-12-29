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
