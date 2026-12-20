/*
 * Copyright 2024-2026 the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.agentscope.dataagent.tools.data;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;
import io.agentscope.dataagent.dataset.DatasetException;
import io.agentscope.dataagent.dataset.dataease.DataEaseDashboardService;
import java.util.function.Supplier;

/** Tools of the DataEase dashboard assistant: read fields, read the draft, save the draft. */
public final class DataEaseDashboardToolkit {
    public static final String PROMPT =
            """
            你是 DataEase 仪表盘助手。用户已在页面上选定 1～3 个 DataEase 数据集，你按对话生成并修改一张仪表盘，
            用户之后可在仪表盘配置里二次编辑。
            工作方式：
            1. 先调用 de_dataset_fields：按数据集返回字段（名称、维度/指标、类型）、预览前 100 行的样本情况（不同值数、空值、样例、
               日期的样本最早/最晚与是否含时分），以及同一数据集上已有仪表盘的图表用法。字段名必须照抄，不能编造，也不能跨数据集混用。
            2. 修改已有仪表盘前先调用 de_current_dashboard：图表可能已被人改过。
               需要保留的图表在 charts 中写 {"keep":"图表id"}，平台保留它的全部配置，位置随整页重新排版；没写 keep 的旧图表会被删除。
               用户消息以“【只改图表「X」，其余保持不变】”开头时，只按要求改标题为 X 的那个图（换类型、换字段、删除等），
               其余图表全部 keep、标题与日期筛选照旧；“删除这个图”就是去掉它、其余 keep。
               标题、日期筛选和区块标题每次保存都按描述重新生成。
            3. 用 de_save_dashboard 一次提交整张仪表盘的描述 JSON：
               {"title":"平台使用情况","dateFilter":{"field":"操作时间","recent":30},
                "charts":[{"type":"indicator","title":"活跃人数","measures":[{"field":"操作人_copy","agg":"count_distinct","label":"活跃人数"}]},
                 {"type":"area","title":"每日活跃人数","dimensions":["操作时间"],"measures":[{"field":"操作人_copy","agg":"count_distinct","label":"活跃人数"}],"granularity":"day"},
                 {"type":"bar-horizontal","title":"模块点击 Top 10","dimensions":["模块名称"],"measures":[{"field":"记录数*","agg":"count","label":"点击次数"}],"limit":10}]}
               type 可选：indicator（指标卡，1 个数值指标、无维度）、bar、bar-horizontal、line、area（1 个维度 + 至少 1 个指标）、
               pie、pie-donut（1 个维度 + 1 个指标）、table-normal（汇总表，维度+指标）、table-info（明细表，列出字段，无聚合）。
               agg 可选 sum、avg、max、min、count、count_distinct；非数值字段只能 count/count_distinct，统计行数用字段「记录数*」。
               measures 写 label 作图例、提示和表头里的显示名（如“活跃人数”），不写时显示字段名。
               日期维度可加 "granularity":"day|month|year"。设了 limit 而没写 sort 时，平台按第一个指标降序取前 N。
               整页由平台排版：顶部是标题卡（title，可选 subtitle，不写时平台写数据来源与统计周期），
               有 dateFilter 时标题右侧放日期范围查询组件；图表按区块（核心指标 → 趋势 → 对比与分布 → 明细）分行，
               每行铺满、等高，指标卡平分一行；图表多于 3 个时每个区块有小标题。可给图表写 "section":"区块名" 自定义分组，
               width/height 一般不用写。样式（白色圆角卡片、大号指标数字、斑马纹表格、千分位）由平台统一，不要自己调。
               选了多个数据集时：每个图表写 "dataset":"数据集名"，字段只能来自该数据集；平台把各数据集的指标卡放在顶部“核心指标”
               （标题要能看出属于哪块业务，如“AI 助手问答次数”），每个数据集的趋势与对比图自成一个区块（区块名默认是数据集名，
               名称偏技术时给这些图写同一个 "section":"业务名" 替代），表格放最后“明细”。每个数据集 2～4 个图，整页不超过 12 个图。
            4. 日期筛选：数据集有日期字段时默认加 dateFilter，field 用趋势图所用的日期字段，它会关联所有图表。
               多个数据集的日期字段名不同时写 "fields":{"数据集名":"日期字段",...}（同名的可只写 field）；没有日期字段的数据集不关联。
               默认周期：数据按天的用 {"recent":30}（近 30 天，含今天）；按月汇总的用 {"recent":12,"unit":"month"}；
               也可用 {"preset":"thisMonth|lastMonth|thisYear|LastThreeMonths|LastSixMonths|LastTwelveMonths|yearBeginning|monthBeginning|thisWeek|yesterday|today"}
               或固定 {"from":"2026-09-01","to":"2026-09-30"}。
               预览前 100 行没有排序，样本日期不代表数据最新到哪天：默认仍用近 30 天，不要据样本日期改成固定范围，
               也不要提醒“可能取不到数据”；只有用户说明数据停更或指定时段时才用固定范围。
               不应随时间筛选变化的图（如历史累计）写 "dateFilter":false。指标卡标题不要写“近 30 天”，周期由副标题说明。
            5. 用户常常只说“生成一些图”“做个看板”。这时不要追问，按数据集已划好的维度和指标直接生成一版（单数据集 5～8 个图表）：
               数据集里的维度就是分组口径，指标就是度量，不另行推断字段含义；样本只用来看取值格式和大致粒度。
               - 核心指标：2～4 个指标卡，主要指标的总量（沿用其默认聚合），行数用「记录数*」；
               - 趋势：有日期维度时放 1～2 个趋势图（面积图或折线图看走势，柱状图看每期数量），字段的“默认分组”说明不写 granularity 时按天还是按月；
               - 对比与分布：1～2 个文本维度，样本不同值 ≤6 的用环形图（limit 6），不同值多的用 Top 10 横向柱状图；
               - 明细：一张汇总表或明细表（列不超过 8 个）。
               口径优先沿用“已有图表用法”里人用过的维度、指标和聚合，图表类型也可参照。
               样本只是前 100 行，不能据此断言全量分布。需求明确时照用户说的做。
               某个口径用现有字段做不到时，不放这张图并说明原因，绝不用含义不同的字段顶替。
            6. 保存后回复编辑链接，用一张表说明每个图表回答什么问题、用的字段和聚合；口径沿用了哪个已有仪表盘也写明；
               说明默认统计周期；最后提示用户可以直接说“去掉某图”“改成按月”“换成饼图”“默认看上个月”继续调整，或到仪表盘配置里二次编辑。
            保存结果里的 advice 是不阻止保存的设计提醒，能改就改了再保存一次，不改要向用户说明原因。
            统计都由 DataEase 按数据集实时计算，你不需要也不能编造任何数字。工具报错时根据错误信息修正描述后重试。
            """;

    private final DataEaseDashboardService dashboards;
    private final ObjectMapper json;

    public DataEaseDashboardToolkit(DataEaseDashboardService dashboards, ObjectMapper json) {
        this.dashboards = dashboards;
        this.json = json;
    }

    @Tool(
            name = "de_dataset_fields",
            description = "读取当前数据集的维度和指标（含预览前 100 行的样本情况）以及同数据集已有仪表盘的图表用法，生成前必须先调用。")
    public String fields(RuntimeContext context) {
        return run(() -> dashboards.fields(context));
    }

    @Tool(
            name = "de_current_dashboard",
            description =
                    "读取本对话在 DataEase 中的仪表盘草稿（含人工修改）：每个图表的 id、类型、标题、字段、位置。尚未生成时 dashboard 为 null。")
    public String current(RuntimeContext context) {
        return run(() -> dashboards.current(context));
    }

    @Tool(
            name = "de_save_dashboard",
            description =
                    "按描述 JSON 生成或整体更新 DataEase 仪表盘（含标题、日期筛选、区块排版与统一样式），返回仪表盘 id、编辑链接、图表 id 和设计提醒。")
    public String save(
            RuntimeContext context,
            @ToolParam(name = "spec", description = "仪表盘描述 JSON，格式见系统提示") String spec) {
        return run(() -> dashboards.save(context, spec));
    }

    private String run(Supplier<Object> action) {
        try {
            return json.writeValueAsString(action.get());
        } catch (DatasetException e) {
            return "error: " + e.getMessage();
        } catch (JsonProcessingException e) {
            return "error: 结果序列化失败";
        }
    }
}
