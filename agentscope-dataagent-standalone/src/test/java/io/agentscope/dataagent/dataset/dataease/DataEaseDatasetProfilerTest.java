package io.agentscope.dataagent.dataset.dataease;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class DataEaseDatasetProfilerTest {
    private final ObjectMapper json = new ObjectMapper();

    private JsonNode fields() throws Exception {
        return json.readTree(
                """
                {"dimensionList":[
                  {"id":"1","name":"操作时间","groupType":"d","deType":1},
                  {"id":"2","name":"模块名称","groupType":"d","deType":0},
                  {"id":"3","name":"页面URL","groupType":"d","deType":0}],
                 "quotaList":[
                  {"id":"4","name":"操作人_copy","groupType":"q","deType":0}]}
                """);
    }

    /** Shape of /datasetData/previewData: rows keyed by dataeaseName. */
    private JsonNode preview() throws Exception {
        return json.readTree(
                """
                {"data":{"fields":[
                   {"name":"操作时间","dataeaseName":"f_t"},{"name":"模块名称","dataeaseName":"f_m"},
                   {"name":"页面URL","dataeaseName":"f_u"},{"name":"操作人_copy","dataeaseName":"f_o"}],
                  "data":[
                   {"f_t":"2026-12-18 09:10:00","f_m":"报表集","f_u":"https://dc.migu.cn/a/very/long/page/path/1","f_o":"张三"},
                   {"f_t":"2026-12-17 10:00:00","f_m":"报表集","f_u":"https://dc.migu.cn/a/very/long/page/path/2","f_o":null},
                   {"f_t":"2026-12-16 11:00:00","f_m":"工作流定义","f_u":"https://dc.migu.cn/a/very/long/page/path/3","f_o":"李四"}]}}
                """);
    }

    @Test
    void describesFieldsWithWhatThePreviewSampleShows() throws Exception {
        List<Map<String, Object>> out = DataEaseDatasetProfiler.fields(fields(), preview());

        Map<String, Object> time = out.get(0);
        assertThat(time).containsEntry("role", "维度").containsEntry("type", "日期");
        assertThat(time).containsEntry("样本最早", "2026-12-16 11:00:00");
        assertThat(time).containsEntry("样本最晚", "2026-12-18 09:10:00");
        assertThat(time).containsEntry("含时分", true);
        assertThat(out.get(1)).containsEntry("样本不同值", 2);
        assertThat((List<?>) out.get(2).get("样例")).allMatch(v -> v.toString().endsWith("…"));
        Map<String, Object> person = out.get(3);
        assertThat(person).containsEntry("role", "指标").containsEntry("样本空值", 1);
    }

    @Test
    void examplesDoNotNameAnyone() {
        assertThat(DataEaseDatasetProfiler.masked("13800001234")).isEqualTo("138****1234");
        assertThat(DataEaseDatasetProfiler.masked("张三 13800001234（工作）"))
                .isEqualTo("张三 138****1234（工作）");
        assertThat(DataEaseDatasetProfiler.masked("zhang.san@example.com"))
                .isEqualTo("z***@example.com");
        assertThat(DataEaseDatasetProfiler.masked("110101199001011234"))
                .isEqualTo("110*************34");
        // Numbers that only look long: ids, timestamps and dates stay readable.
        for (String plain :
                List.of("1333635684577185792", "1766300000000", "2026-12-18 09:10:00", "20261218"))
            assertThat(DataEaseDatasetProfiler.masked(plain)).isEqualTo(plain);
    }

    @Test
    void withoutPreviewOnlyFieldDefinitionsAreGiven() throws Exception {
        List<Map<String, Object>> out = DataEaseDatasetProfiler.fields(fields(), null);
        assertThat(out).hasSize(4).allMatch(m -> !m.containsKey("样例"));
    }

    @Test
    void readsOnlyChartsOfTheDatasetFromExistingDashboards() throws Exception {
        JsonNode dv =
                json.readTree(
                        """
                        {"name":"大数据平台看板_使用情况","canvasViewInfo":{
                          "a":{"tableId":"900","type":"area","title":"用户数","xAxis":[{"name":"操作时间"}],
                               "yAxis":[{"name":"操作人_copy","summary":"count_distinct"}]},
                          "b":{"tableId":"901","type":"bar","title":"别的数据集","xAxis":[],"yAxis":[]},
                          "c":{"tableId":"900","type":"rich-text","title":"标题"},
                          "d":{"tableId":"900","type":"bar-horizontal","title":"Top 页面","resultMode":"custom",
                               "resultCount":10,"xAxis":[{"name":"页面URL"}],"yAxis":[{"name":"记录数*","summary":"count"}]}}}
                        """);

        List<Map<String, Object>> usage =
                DataEaseDatasetProfiler.usage(dv, "900", new ArrayList<>());

        assertThat(usage).extracting(m -> m.get("图表")).containsExactly("用户数", "Top 页面");
        assertThat(usage.get(0).get("measures")).isEqualTo(List.of("操作人_copy:count_distinct"));
        assertThat(usage.get(1)).containsEntry("limit", 10);
    }
}
