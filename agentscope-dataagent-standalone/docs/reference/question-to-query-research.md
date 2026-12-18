# 问题到查询入参：业界做法调研与本项目设计

> 2026-12-18 调研，服务 spec169 / ADR0172（均待确认）。开源项目读的是源码（浅克隆在 `E:\research-repos`，只读未运行），商业产品读的是官方文档。Snowflake、Palantir 博客原文拒绝抓取，只用了搜索摘要，正文中标为“摘要”。

## 1. 要解决的问题

用户问题（如“咪咕视频app在12月6日达到峰值，又下降的原因分析”）要变成若干次结构化取数：表、指标、范围取值、分组、时间，外加一个分析动作。现在由 `QuestionWords` 用手写的可忽略词表加名称词典逐字读全句，没依据的字一律拒绝取数，模型只能补 `ignore`/`rest` 再试。

实测失败的表现：

- “达”“峰值”“异常”被拒，因为可忽略词表收了“到”却没收“达”。
- 列名“渠道”被拒，因为名称池里只有取值，没有列。
- 入参格式写错被拒。
- 同一条报错没有重试上限，出现过重试 42 次。
- 占比、差值要依赖沙箱才能算出来。
- 在查询返回之前，回复里就出现了编造的数字。

## 2. 开源项目源码怎么做

| 项目 | 问题 → 候选（召回） | 谁做决定 | 落地与校正 | 对不上的词 |
|---|---|---|---|---|
| **SuperSonic**（腾讯音乐，Java，语义层 ChatBI）`headless/chat` | `KeywordMapper`：HanLP 词典按**前缀加后缀**搜索，按相似度阈值过滤，取值和指标、维度分开限额；再用 `DatabaseMatchStrategy` 模糊匹配；`EmbeddingMatchStrategy` 做向量召回，之后可选**让 LLM 从召回结果中挑选**；`doDimValueAliasLogic` 把别名换回真实取值 | LLM 读 `Schema: Metrics/Dimensions/Values=[召回到的值]` 生成语义 SQL（S2SQL）；`OnePassSCSqlGenStrategy` 用多组示例**并行生成并投票**（self-consistency） | `SchemaCorrector` 依据召回结果把取值修正为原值、**由取值反推字段名**（`updateFieldNameByLinkingValue`），删除没对上的过滤值；另有 `GroupByCorrector`、`AggCorrector`、`HavingCorrector` 等规则校正 | 只是没有召回，**不拒绝**；规则写“值必须出自 Schema，不要编造” |
| **DB-GPT**（蚂蚁）`dbgpt_ext/rag/schemalinker`，`dbgpt_serve/agent/agents/expand` | Schema linking：LLM 从表摘要中选表，或做向量相似检索 | 意图识别 agent：从**定义好的意图与槽位**中选一个，提取槽位值，**缺槽位就追问用户**，追问的回答合并进原有意图（retry 目标） | 指标分析链：意图 → 指标信息 → `AnomalyDetectionAction`（基线对比阈值）→ `VolatilityAnalysisAction`（选**一个维度**，取各项基线值和当期值，**贡献率 = 该项变化 / 总变化**，排序）→ 报告 | 槽位留空并追问 |
| **WrenAI**（当前主干）`core/wren/memory` | 把 MDL 的模型、列、Cube、度量拆成条目，建索引（LanceDB 混合检索）；已确认的问答作为 memory | 编码 agent 先取上下文，再写 MDL 层 SQL | 引擎做 dry-plan 校验；仓库里有 A/B 评测（`evals/spodbtify_ab`），与具体 agent 无关 | 无门禁 |
| **SQLBot**（DataEase）`apps/terminology` | 术语：**整句包含该术语**的直接命中，加上向量相似度超过阈值的前 K 条 | 命中的术语和解释放进提示，LLM 写 SQL | 数据源权限、SQL 执行 | 无门禁 |
| **Vanna** | 用 DDL、文档和问答训练，向量召回相似内容 | LLM 写 SQL | 执行后回看结果 | 无门禁 |

**结论**：五个项目的映射、术语和取值都只用来**召回候选、提示模型**，校正和校验在模型产出之后进行。没有一家把“问题中每个字都要在词典里有依据”当成取数的前置门禁。

## 3. 商业产品文档怎么做

| 产品 | 理解与入参 | 取值落地 | 校验与信任 | 歧义与多步 |
|---|---|---|---|---|
| **Databricks Genie**（Genie Agents） | LLM 根据提示、表元数据、prompt matching 结果和报错信号生成 SQL；提供 SQL 表达式（filter、measure、field，各带同义词），官方说这比文字指令更稳定；文字指令“最后才用” | **prompt matching**：format assistance 对每列采样代表值；**entity matching** 最多 120 列，每列不超过 1,024 个不同值，只支持字符串列，例如把 `ILIKE '%Florida%'` 换成 `= 'FL'`；**列同义词**把业务说法映射到列；取值随表加入时采集，可以刷新 | trusted assets：带参数的示例 SQL 和 UC 函数，命中时标为“已验证答案”，用户可以改参数重跑；benchmarks：最多 500 题，由 LLM judge 判好坏，可附标准 SQL | 歧义靠作者写“澄清指令”（触发条件、缺什么、必须先问、示例问法）；Agent mode 做多步推理，可调子 agent（每题最多 20 次）；从点赞的回答中挖掘新的表达式和关联关系 |
| **Microsoft Fabric 数据代理 / Fabric IQ** | 问题改写后按数据源路由到 NL2SQL、NL2DAX、NL2KQL；经过改写、生成、校验、执行、格式化几个阶段；只读，结果最多 25 行 × 25 列 | 文档**没有**取值检索或语言架构的说明，靠 LLM 结合指令、描述、示例查询（每源最多 100 条）和 topics（按问题检索）；Power BI Copilot 一侧有同义词、AI data schema（缩小可见字段）和 verified answers | 治理层级：组织 > 角色 > 开发者 > 用户；Fabric IQ 本体：实体类型、属性、关系、指标（DAX 仍归语义模型）、自然语言规则，绑定到数据源；**本体本身不是查询引擎**，只作为上下文 | 最多 5 个数据源；图执行层可选，用于多跳问题 |
| **Palantir AIP**（Agent/Chatbot Studio） | 工具有 Object query（限定可见的对象类型和属性，支持过滤、聚合、链接遍历）、Function、Action（可要求用户确认）、**Request clarification**（暂停并追问） | 文档里取值落地只有“对象类型带向量属性时取最相关的 K 个”；关键词加语义的混合检索需要自己写函数（OAG 文档用 RRF 融合两路结果，摘要） | 检索上下文**每条消息都确定性地运行一次**再交给 LLM；按用户或项目权限执行；用评测和 Debugger 回看推理过程 | 本体建模原则：按人的说法命名、同一概念只有一种类型、隐藏技术类型、属性要精选而不是照搬源表 |
| **Snowflake Cortex Analyst**（摘要） | 多个 agent 协作，以语义视图为主 | 高基数维度用 Cortex Search 按用户原词检索标准值 | SQL 编译器检查，带错误修正 | 官方称准确率超过 90% |
| **Looker Conversational Analytics** | agent 决定字段、过滤、排序和行数，Looker 组装查询 | 过滤值必须精确，或用通配表达式；靠**样本值（最多 100 个）加模糊搜索**，走 suggestion API | LookML 决定关联和计算；单次最多 5,000 行 | — |
| **ThoughtSpot Spotter** | 问题先转成**搜索 token**，经语义模型校验后才生成 SQL | token 来自数据派生的词表 | 官方说法：“token 正确时 SQL 100% 正确” | — |
| **dbt MCP** | `list_metrics`、`get_dimensions`、`get_entities` 之后调 `query_metrics` | — | MetricFlow 生成 SQL | — |

**结论**：

1. **理解交给模型，计算交给引擎**是共识：Looker、ThoughtSpot、dbt、Genie 的 SQL 表达式、SuperSonic 的 S2SQL 都是这样分工。
2. **取值靠检索出候选**：Genie、Snowflake、Looker、SuperSonic、SQLBot 都这样做；最激进的 Fabric 甚至完全交给 LLM。
3. **追问是一个一等工具**：Palantir 有 Request clarification，DB-GPT 有缺槽位追问，Genie 有澄清指令。
4. **已验证的示例**（trusted assets、verified answers、示例查询）是提升准确率的主要杠杆。
5. 准确率靠**评测集**度量：Genie benchmarks、WrenAI A/B、Anthropic 的工具设计指南都这么做。

## 4. 本项目现状对照

| 能力 | 现在 | 差距 |
|---|---|---|
| 候选召回 | `CaliberContext#find`（`find_names`）：在口径名、说法、业务叫法、名称目录取值、别名中做字面相近查找 | **不含列名或维度名**（“渠道”找不到渠道一级）；不含拼音和编辑距离；一次只查一张表 |
| 门禁 | `QuestionWords` 通读全句，靠手写可忽略词表（`ASKING`、`LONE`）兜底，剩下的字一律 UNKNOWN 并拒绝 | 业界没有这种做法；词表永远补不完 |
| 入参 | `term:eq:原词=名称`、`value:eq:原词=值`、`said/rest/ignore` | 账目式格式，格式错了也被拒；不能只给取值、由平台反推列 |
| 落地 | `NameCatalog#locate` 取条件最少的现有一行；`CaliberQueryGate` 管口径、账期、不可相加 | **这部分是长处，保留**（相当于 SuperSonic 的 corrector 加 ThoughtSpot 的 token 校验） |
| 歧义 | 拒绝文字里列出可选范围 | 没有结构化追问卡；同一报错没有上限 |
| 分析 | `AnalysisToolkit` 要求用户先在页面选择分析方法；占比、差值依赖 run_python 沙箱 | 业界都由问题触发分析，计算由平台完成 |
| 数字核对 | 前端 `numberTrace#numberSlips` 只提示单位换算，不拦截 | 没有核对数字来源，查询前编造的数字也拦不住 |
| 示例 | 已确认问答由平台召回（ADR0171） | 可以借鉴 Genie 的带参数示例：命中时直接套用 |

## 5. 设计：六层分工

原则一句话：**模型负责理解和选择，平台负责候选、核对、计算和兜底。召回从不当门禁，核对只核“写下来的东西”。**

1. **知识层（本体-lite）**：沿用口径清单、维度、名称目录和表卡片。**新增列条目**：维度列的显示名和同义词进入名称池，对应 Genie 的列同义词和 SuperSonic 的 DIMENSION 词性。遵循 Palantir 的原则：一个概念只有一个名字，技术列不暴露。不引入图谱或本体推理。
2. **计划层（模型）**：每个子问题产出 `{table, measures, time, scope[{mention, column?, value}], groupBy[], analysis}`。
   - 分析词（趋势、峰值、异常、原因、占比、对比）只进 `analysis`。
   - 口语词不需要声明。
   - 多个子问题由模型拆分，平台不做路由。
3. **落地层（平台召回，模型挑选）**：`find_names` 升级为批量 `resolve_mentions`。
   - 证据依次为：精确、已确认说法或别名、列名或列同义词、包含、编辑距离或拼音、字符 n-gram。P2 再加向量，与字面结果用 RRF 融合。
   - 返回“原词 → 候选（列、值、证据）”；没有候选就如实返回“无”。
   - 参照 SuperSonic 的前缀/后缀加阈值匹配、Genie 的 entity matching、Looker 的样本值加模糊搜索、CHESS 的分层检索。
4. **核对与校正层（平台，确定性）**：
   - **硬核对**：`mention` 必须是原话的子串；取值必须是采样原值；口径、账期、不可相加、撤权复核不变；`NameCatalog#locate` 不变。
   - **自动校正**（参照 SuperSonic `SchemaCorrector`）：只给了值、值又只属于一列时，平台补上列；别名换成原值并写明。
   - **提示而非门禁**：`QuestionWords` 只保留一项，即原话中**精确命中**本表取值或说法、但计划里没有用到的词，提示一次，防止模型漏掉条件。**删除手写可忽略词表的拒绝作用。**
   - **追问工具**（参照 Palantir 和 DB-GPT）：同一原词有多个候选且证据不分高下时，返回结构化追问卡；同一条报错第二次出现时停止重试，改为追问或如实说明。
5. **分析层（平台计算）**：`analysis` 不为 none 时，平台在已取到的行上计算并返回事实。
   - 占比、差值、环比、同比。
   - 峰值和谷值的位置与幅度。
   - 异常：基线加偏离；点数不足时如实返回不足。
   - 单维度贡献：参照 DB-GPT，贡献率 = 该项变化 / 总变化，**只用于可相加的指标**；去重人数这类指标只列出各项变化，不做加和分解。
   - 多维定位（Adtributor、HotSpot、RiskLoc）只放在 P2 评估。
   - 去掉“必须在页面选择分析方法”这个前置条件。
6. **答案核对层（平台）**：本轮输出的统计数字必须能追溯到某份查询回执或平台的计算结果。
   - 第一份回执出现之前出现的统计数字一律不下发。
   - 最终答案中对不上的数字，先退回模型改一次，仍对不上就标注出来。

**闭环**：已确认问答（ADR0130）作为示例召回；参照 Genie 的带参数示例，命中时直接复用计划结构。点赞挖出的别名只能作为“待人确认”的建议（ADR0165 不变）。

## 6. 评测

- 回归集：现有 62 题，加约 40 道难题（分析类、列名类、口语、错字、多实体对比，含本文提到的全部失败题）。
- 指标：正确率、**给错数（必须为 0）**、误拒率、追问率、工具调用次数、耗时。
- 两种模式（`words`/`plan`）对同一题集各跑一次，比较结果，参照 Genie benchmarks 和 WrenAI A/B。
- 新模式先上线一段时间，同时记录旧门禁“本会拒绝”的题目，供人复核。

## 7. 来源

- 源码：[SuperSonic](https://github.com/tencentmusic/supersonic)、[DB-GPT](https://github.com/eosphoros-ai/DB-GPT)、[WrenAI](https://github.com/Canner/WrenAI)、[SQLBot](https://github.com/dataease/SQLBot)、[Vanna](https://github.com/vanna-ai/vanna)
- Databricks：[Curate an effective Genie Agent](https://docs.databricks.com/aws/en/genie/best-practices)、[Tune Genie Agent quality](https://docs.databricks.com/aws/en/genie/knowledge-store)、[Test and monitor](https://docs.databricks.com/aws/en/genie/benchmarks)、[Genie Agents concepts](https://learn.microsoft.com/en-us/azure/databricks/genie-agents/concepts)
- Microsoft：[Fabric data agent](https://learn.microsoft.com/en-us/fabric/data-science/concept-data-agent)、[data agent context](https://learn.microsoft.com/en-us/fabric/data-science/data-agent-configurations)、[Fabric IQ ontology](https://learn.microsoft.com/en-us/fabric/iq/ontology/overview)、[semantic model for data agent](https://learn.microsoft.com/fabric/data-science/data-agent-semantic-model)
- Palantir：[Logic core concepts](https://www.palantir.com/docs/foundry/logic/core-concepts/)、[Agent Studio tools](https://www.palantir.com/docs/foundry/agent-studio/tools/)、[Retrieval context](https://www.palantir.com/docs/foundry/agent-studio/retrieval-context/)、[Ontology best practices](https://www.palantir.com/docs/foundry/ontology/ontology-best-practices/)、[OAG](https://www.palantir.com/docs/foundry/ontology/ontology-augmented-generation/)
- 其他：[Looker CA 最佳实践](https://docs.cloud.google.com/looker/docs/conversational-analytics-looker-best-practices)、[ThoughtSpot Spotter](https://www.thoughtspot.com/blog/introducing-spotter-ai-analyst)、[dbt MCP 工具](https://docs.getdbt.com/docs/dbt-ai/mcp-available-tools)、[Snowflake Cortex Analyst（摘要）](https://www.snowflake.com/en/blog/engineering/snowflake-cortex-analyst-behind-the-scenes/)、[CHESS](https://arxiv.org/abs/2405.16755)、[RiskLoc 等根因定位实现](https://github.com/shaido987/riskloc)、[Anthropic：为 agent 写工具](https://anthropic.com/engineering/writing-tools-for-agents)

## 8. 补充：GitHub 本体类项目（2026-12-18，读源码）

按 GitHub 搜索结果挑了 5 个与问数相关的项目，浅克隆后只读代码、未运行：

- [qiantongtech/qOntology](https://github.com/qiantongtech/qOntology)
- [NVIDIA/auto-ontology](https://github.com/NVIDIA/auto-ontology)：BEAVER 和 BIRD-Interact 两个榜单第一。
- [ruc-datalab/EvoOntology](https://github.com/ruc-datalab/EvoOntology)
- [cosmoplat-opensource/cosmo-datamind](https://github.com/cosmoplat-opensource/cosmo-datamind)
- [lobu-ai/lobu](https://github.com/lobu-ai/lobu)：agent 记忆与工具接入平台，与问数关系不大，下文不展开。

| 项目 | 问数链路 | 值得借鉴的具体做法 |
|---|---|---|
| **auto-ontology**（`retrieval/text_to_sql/react`） | ReAct 循环只有三个工具：`retrieve`（按含义和名称检索术语、列、定义，返回结果带**真实存储的取值**和近似重复表）、`run_sql`（先检查表和列是否存在，再执行）、`submit`（交卷时必须写 `response`，问题没说清、需要自己做选择的地方写进 `assumptions`） | `submit` 上挂一组**窄而确定的守卫**，每种只拦一次，模型原样再交就放行：<br>① `requirements.py`：首次交卷时，由**模型一次性**结构化提取问题的明确要求（过滤值、年份、相对时间窗、前 N、去重、排序、占比、单位）；**要求的短语必须出现在原话里**才保留；再用宽松的确定性规则检查 SQL 是否有能力满足这些要求。<br>② `answer_numbers.py`：答案中的数字要能在结果里找到支撑（单元格、行数、列合计、短结果中的差、比、占比，允许约 1% 或按显示精度取整）；整篇答案没有一个数对得上，或者引用了“**查询前写下的未核实文字**”里的数，才拦下。<br>③ `empty_result.py`：带过滤的查询结果为空时，把**每个过滤条件单独试查**，找出哪一个对不上，并附上真实的取值。<br>④ `fanout.py`：检查连接导致的重复计数。<br>⑤ `siblings.py`：提示近似重复的表。<br>`check_answerable`：便宜的预检，看问题中的实体被语义层覆盖了多少。 |
| **EvoOntology**（人大） | MCP 两个工具：`browse_semantics`（发现相关概念）、`resolve_semantics(mentions≤5, context)` | 每个原词返回三种**状态**之一（resolved / ambiguous / unresolved），并给出覆盖度（supported / partial / unavailable）。匹配顺序：精确名称、精确别名、词元子集。未解析时提示“直接查看数据”，**不拒绝**。<br>本体的演进必须走 **Candidate 对 Parent 的配对评测**：同一数据、同一 agent、同一预算，有可复现的提升才发布。 |
| **cosmo-datamind**（卡奥斯，工业问数，思路与本平台最近） | 口径先登记、说不清先追问，答案附 SQL 和取数依据 | ① `metric_choice`：同一个叫法对应几种算法（family）时先问；统计范围（scopes）有标了默认的选项就直接用，没有默认才问。<br>② `intent_check`：比对问题提到的业务对象与查询实际引用的表，**排除用于筛选的文本值**。<br>③ `arithmetic_witness`：发现并**在数据上逐行核验**列之间的和、差、积、商关系，问数时告诉模型。<br>④ `data_grounding.value_groundings`：取值只在一到三列中出现时才采用。<br>⑤ `hallucination_eval`：“LLM 提议、数据裁决”，并量化**幻觉泄漏率**。 |
| **qOntology**（Java，544 星） | 意图路由 → 模型抽取 `{concepts, mentions, intent}` → 本体“双路召回”（向量检索本体元素，再从“建模目标”桥接到对象类型）→ 生成 Cypher → 校验 → 汇总 | Cypher 生成时要**声明用到了哪些本体元素的 ID**，校验器要求这些 ID 全部属于召回的上下文，同时限定只读和可用的关系类型。它的重点在本体建模治理（AI 抽取加证据、人工采纳日志），问数链路比较简单。 |

**本平台上的实测**：在 `bvreport.hhweb_user_active_scene_index_2022_d` 中，`active_users = new_active_users + stay_active_users` 在 2,935 行中有 2,860 行精确成立。不成立的 75 行都是“总体、全部、全国”这类汇总行，新增加存量比活跃多 0.04% 到 0.06%，因为同一用户在不同子平台分别被算作新增和存量。由此可见：

- 对去重人数这类指标，**按指标构成拆解**（活跃的变化来自新增还是存量）在数据上可以核验，比按维度做加和贡献更可靠。
- 恒等式**由平台在数据上核验后登记**，误差写进说明。

## 9. 对设计的修订

1. **核对层改成“交卷守卫”模式**（来自 auto-ontology）：
   - `QuestionWords` 改为：由模型提取问题的明确要求，平台检查要求的短语确实在原话中，再宽松地核对计划或查询是否覆盖这些要求。
   - 缺项时**只拦一次**；模型原样再交就放行，并要求写明 `assumptions`。
   - 这替代了“每个字都要有依据”，也替代了“精确命中但没用上”的提示。
2. **`resolve_mentions` 采用三态返回**（resolved / ambiguous / unresolved，来自 EvoOntology），未解析时说明“本表没有这个名称”，不拒绝取数。
3. **结果为空时逐条件试查**（来自 auto-ontology `empty_result`）：比如“端内渠道 + 话费 + 黄金会员”查不到这一行时，平台说明是哪个条件、或哪几个条件的组合没有对应的行，并给出相近的真实组合。
4. **数字核对采用 `answer_numbers` 的窄规则**：
   - 支撑来源包括单元格、行数、列合计，以及短结果中的差、比、占比。
   - “查询前写下的数字”单独拦截。
   - 年份、日期、问题里本来就有的数、排名不检查，以控制误报。
5. **指标构成恒等式**（来自 cosmo-datamind `arithmetic_witness`）：发布时由平台在数据上核验，例如“活跃 = 新增 + 存量”，并记下误差。归因分析先按构成拆解，再按维度下钻。
6. **口径默认值**：本平台“同名多处由人确认默认”与 `metric_choice` 的 family/scopes 加 default 是同一种设计，**保留**。
7. **发布要过评测门**（来自 EvoOntology）：说法、别名、示例这类知识的变更，像代码一样先在回归集上与旧版本对比，没有退步才发布。

## 10. 补充：核对层（选表、漏写条件）的业界做法（2026-12-18）

本节只讨论 spec169 之后仍用词典读原话的两处：`RowQuery#belongsElsewhere`（逐张用其他表的名称读原话，判断是否选错表）与 `RowQuery#prepare` 中的 `vocabulary` 读原话（找出模型漏写或未交代的限定词）。

### 10.1 选表

| 来源 | 谁选 | 选后怎么核对 |
|---|---|---|
| Snowflake Cortex Analyst / Agents（文档与博客摘要，博客原文 403 未读到） | 一次请求可带多个语义模型：先裁剪、向量检索取前 K 个，再由 LLM 细读后选定；不同视图描述相近会降低路由准确率；路由不跨视图关联 | 生成的语义 SQL 由编译器检查 |
| Databricks 多 Genie 监督 agent | LLM 依据各 Genie 空间的描述和路由说明选择 | 无额外核对，社区反馈主要靠描述写清楚 |
| OpenAI 内部数据 agent（原文） | 离线把表用量、人工注释、代码解析、制度文档合成上下文并做嵌入，按问题检索；上下文缺失或过期时直接查数据仓库 | 运行时只看结果是否异常（如 0 行）再调查重试；准确性靠离线评测（问题配人工标准 SQL，比对结果）；不清楚就先问，用户不答则用默认值，并在答案旁写明假设和步骤 |
| Claude Code 编辑工具 | 模型自己定位要改的文本 | `old_string` 必须在文件中存在且唯一，否则返回错误让模型改正：**平台只核对事实，不替模型判断** |
| Anthropic strict 工具调用 | — | 约束解码保证参数符合 JSON Schema（支持 `enum`），不保证语义正确 |

**结论**：选表都交给模型（检索候选 + 模型细读），没有一家在模型选完后再用词典把原话重读一遍来推翻选择。选后核对的都是事实：名称合法（enum）、取值在不在这张表、结果是否异常。

### 10.2 漏写条件

| 来源 | 怎么发现漏写 | 发现后怎么办 |
|---|---|---|
| auto-ontology `requirements.py`（源码，见第 8 节） | 首次交卷时由**模型**结构化抽取问题的明确要求，平台确认每条要求的短语出现在原话中，再宽松核对查询是否覆盖 | 只拦一次，原样再交即放行，须写 `assumptions` |
| TraceSQL（arXiv 2608.17795） | GPT-4o 把问题拆成意图项，再用 LLM 按六类探针（指标、过滤、范围、分组、排序、业务术语）逐项判断 SQL 是否体现 | 作为验证器的特征打分，非拦截 |
| PV-SQL（arXiv 2604.17653，仅检索摘要，PDF 未读到正文） | LLM 抽取问题约束，规则逐条检查 SQL，例子包括漏年份过滤、漏 LIMIT | 失败则修正 |
| ThoughtSpot | 搜索栏下方显示系统对每个词的理解，**被忽略的词显示为“--”**；Spotter 答案以 token 展示计算方式，点击可改 | 不拦截，交给用户看见并修改 |
| AmbiSQL（arXiv 2508.15276） | LLM 按分类（表/列、取值、意图、时间地点粒度等）检测歧义 | 生成选择题追问（含“放弃”“其他”），回答后改写问题再查一遍 |
| Anthropic Citations | 模型的每处引用必须指向原文位置，API 保证指针有效 | — |

**结论**：发现漏写的主流做法是“**模型逐项列出问题里的要求，平台核对两件事实：每项确实出自原话，查询确实覆盖每项**”；平台不自己判断某个词是什么意思。拦截一般只拦一次，之后改为在答案中写明假设，或把理解结果展示给用户。

### 10.3 对本项目第 1、2 步的方案（建议，待确认）

1. **去掉 `belongsElsewhere` 的词典读取**。改为事实核对：scope 的 value 本表没有、而别的表有时，回复“「v」不在本表，在 ×× 表的 ×× 列”；`cube` 必须是已发布表名（schema 可列 enum）。
2. **第 2 步改为“原话交代账”**（借 Citations 与 requirements 守卫）：
   - 模型在参数里交代原话中的每个实词：写进 `scope`（条件）、`groupBy`（拆分）、`period`（时间）、`measures` 对应的统计对象、`analysis`（不参与筛选的意图，如原因、趋势）或 `assumptions`（理解方式或不采用的理由）。
   - 平台只核对：每个 mention 是原话的子串；去掉已交代片段与标点、少量语法虚词后，原话还剩的两字以上片段即“未交代”。
   - 未交代时拦一次，列出未交代的片段；模型原样再交则放行，回答开头必须说明该词未用作条件。
   - value 是否真实存在、能否定位到一行，仍由名称目录按事实判断（不变）。
3. 与现状的区别：平台不再给每个词定角色（条件词、统计对象、别表词、不认识），手写的 `ASKING`、`LONE` 词表只剩语法虚词；领域词的理解完全交给模型。
4. 验收：62 题回归不低于 61/62；台球会员、海外会员仍不给数；峰值题调用次数不回退；统计首次查询被拦比例。

来源：[OpenAI 内部数据 agent](https://openai.com/index/inside-our-in-house-data-agent/)、[Snowflake 多语义模型](https://docs.snowflake.com/release-notes/2025/other/2025-03-26-multiple-models-cortex-analyst)、[Snowflake 语义视图最佳实践](https://www.snowflake.com/en/developers/guides/best-practices-semantic-views-cortex-analyst/)、[Databricks 多 Genie agent](https://docs.databricks.com/gcp/generative-ai/agent-framework/multi-agent-genie)、[TraceSQL](https://arxiv.org/html/2608.17795v1)、[PV-SQL](https://arxiv.org/pdf/2604.17653)、[AmbiSQL](https://arxiv.org/html/2508.15276v2)、[ThoughtSpot SearchIQ 理解展示](https://docs.thoughtspot.com/software/6.2/teach-searchiq)、[Spotter 答案 token](https://docs.thoughtspot.com/cloud/latest/spotter-error)、[Claude Citations](https://platform.claude.com/docs/en/build-with-claude/citations)、[Claude strict 工具调用](https://platform.claude.com/docs/en/agents-and-tools/tool-use/strict-tool-use)、[Anthropic：为 agent 写工具](https://www.anthropic.com/engineering/writing-tools-for-agents)、[Anthropic：构建高效 agent](https://www.anthropic.com/engineering/building-effective-agents)

## 11. 补充：答案溯源与页面展示（2026-12-18，读文档与源码）

目标：把第 2 步“平台读原话判断有没有漏写”换成“**把理解和依据摆给用户看，用户能直接改**”，平台只拦一次没交代的词。

### 11.1 商业产品

| 产品 | 每个答案展示什么 | 格式 | 用户能否直接改 |
|---|---|---|---|
| **Palantir AIP Chatbot** | 回答中的引用气泡和每条消息底部的“Sources”下拉；对象引用打开对象详情，PDF 引用打开指定页 | 模型按约定输出 `<citation><objectTypeId>…</objectTypeId><primaryKey>…</primaryKey></citation>`，或 PDF 的 `mediaSetKey/mediaItemKey/page`；工具结果默认不带引用，需提示模型 | 否；Workshop 可把选中的引用绑定到对象集变量，打开浮层 |
| **Stardog Voicebox**（本体 + 知识图谱） | 信息图标悬停显示“如何理解你的问题”；知识面板列出数据源（命名图或外部表）、用到的本体概念、文档名和页码；可看生成的 SPARQL；面包屑逐层下钻概念 | 未公开逐答案的数据结构 | 文档未提到 |
| **Snowflake Cortex Analyst** | 一段“我们把问题理解为……”文字；SQL；命中已验证查询时给出名称、问题、验证人、验证时间 | `content[]` 的 `text`/`sql`/`suggestions`，`sql.confidence.verified_query_used{name,question,sql,verified_at,verified_by}`；有歧义时返回 `suggestions` 而不给 SQL | 否，只能反馈或追问 |
| **Databricks Genie** | 查看生成的代码；命中可信资产时显示 Trusted 标记，可展开函数作者写的说明 | — | 可改可信资产的参数重跑 |
| **Microsoft Fabric 数据代理** | 可展开的执行步骤和生成的查询；步骤里列出检索到的示例；可下载诊断摘要 | — | 否 |
| **Amazon QuickSight Q** | “解释为……”：问题各部分对应到哪个字段、哪个过滤；多种理解时列出备选问题让用户选；悬停叙述文字可定位到来源图表和数值 | — | 作者可选中某个词“定义这个词”，绑定过滤或计算字段 |
| **ThoughtSpot** | 被忽略的词显示为“--”；Spotter 答案以 token 展示计算方式，点 token 弹出澄清窗 | — | 可以改 token |

### 11.2 开源源码

| 项目 | 做法 | 可用于本平台的部分 |
|---|---|---|
| **SuperSonic**（Apache 2.0，`chat-sdk/components/ChatItem/ParseTip.tsx`、`FilterItem.tsx`；后端 `SchemaElementMatch`） | 每个答案上方是“意图解析”卡：数据集、查询模式、指标、下钻维度、筛选条件、数据时间。**筛选值是下拉框**，选项来自 `queryDimensionValues` 取的真实取值；时间是区间选择器带“近7日、上月”等快捷项；改完点“重新查询”，**直接用解析结果重查，不再经过模型**。后端每个词的匹配记成 `SchemaElementMatch{element, detectWord(原词), word(词典词), offset(位置), similarity, frequency, isInherited(沿用上一轮), llmMatched(模型挑选)}` | 逐词溯源记录的字段设计；可编辑的条件卡与免模型重查 |
| **GraphRAG**（MIT，`prompts/query/*_system_prompt.py`） | 提示模型在每句话后写 `[Data: Entities (1, 7); Relationships (23)]`，最多列 5 个编号，超过写 `+more`；编号对应送进上下文的记录 | 引用标记的写法；但依赖模型照写 |
| **auto-ontology**（Apache 2.0，`react/answer_numbers.py`） | 不靠模型标注：把答案里的数字与结果单元格、行数、列合计、短结果中的差和比逐个对照，允许约 1% 或显示精度误差；排除代码段、日期、问题里本来就有的数 | **数字到单元格的确定性对照**，可直接移植为数字溯源 |
| **qOntology**（Apache 2.0 加署名条款，不复制代码） | AI 抽取本体元素时保存证据：文件、页码、章节路径、段落、表格行列、行号范围、坐标、原文和哈希；候选元素与证据多对多关联，标明证据角色 | 口径定义到业务文档段落的证据链（口径清单“出处”目前只有文档名） |
| **WrenAI**（多许可，UI 为 AGPL，不复制代码） | 答案可展开 SQL 与思考步骤 | — |

### 11.3 结论

1. 主流产品都在答案旁展示“**问题怎么被理解的**”（Snowflake、QuickSight、Stardog、ThoughtSpot、SuperSonic），本体类产品再加“**用到了哪些本体元素与出处**”（Palantir、Stardog、qOntology）。
2. 能让用户直接改理解的只有 SuperSonic 和 ThoughtSpot。本平台的使用者是业务用户，不适合让他们选条件（2026-12-18 用户确认），因此采用本体产品的**只读引用**：答案中带角标，点击查看来源，用户看到“台球”未使用即可重新提问。
3. 引用有两种做法：要求模型写标记（Palantir、GraphRAG），或平台事后对照（auto-ontology）。本平台的条件都由平台定位、数字都来自查询结果，**平台已掌握全部来源，不需要模型写标记**。
4. 本平台已有的回执（`WREN_QUERY_RECEIPT`、口径卡 `CaliberCards`、单位核对 `numberTrace`）是这套能力的雏形，缺的是逐词对应、来源类型和数字到单元格的链接。

方案见 [spec170](../specs/170-answer-provenance.md)。

来源：[Palantir 引用](https://palantir.com/docs/foundry/agent-studio/citations)、[Stardog Voicebox](https://docs.stardog.com/voicebox)、[Cortex Analyst REST API](https://docs.snowflake.com/en/user-guide/snowflake-cortex/cortex-analyst/rest-api)、[Cortex Analyst 已验证查询](https://docs.snowflake.com/en/user-guide/views-semantic/verified-query-repository)、[Genie 可信资产](https://docs.databricks.com/aws/en/genie/trusted-assets)、[Fabric 数据代理](https://learn.microsoft.com/en-us/fabric/data-science/how-to-create-data-agent)、[QuickSight Q 问答](https://docs.aws.amazon.com/ja_jp/quicksight/latest/user/gen-bi-data-q-and-a.html)、[QuickSight 纠正答案](https://docs.aws.amazon.com/quicksight/latest/user/quicksight-q-wrong-answers-corrections.html)、[ThoughtSpot 理解展示](https://docs.thoughtspot.com/software/6.2/teach-searchiq)、[SuperSonic](https://github.com/tencentmusic/supersonic)、[GraphRAG](https://github.com/microsoft/graphrag)、[auto-ontology](https://github.com/NVIDIA/auto-ontology)、[qOntology](https://github.com/qiantongtech/qOntology)、[WrenAI](https://github.com/Canner/WrenAI)
