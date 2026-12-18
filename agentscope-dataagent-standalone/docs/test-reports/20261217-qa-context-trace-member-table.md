# 2026-12-17 问数上下文拆解：会员表（多条件口径 + 采样维度值 + 按原词取数）

状态：分析报告，优化项均为**建议，待确认**，未改代码。

## 1. 测试对象与问题

- 知识库：本机「总部经营分析_zbjy」已发布 v19（13 张表，2 张打开按原词取数）。
- 表：`hhweb_video_vip_more_dimension_d`（会员日表）。口径为六级业务类型组合（如“足球会员”= 独立业务包/体育赛事/足球/足球通），维度值经采样，打开按原词取数。
- 模型：平台当前配置的真实模型；日志 `logs/LLM.log`。

| 问题 | 调用 | 耗时 | 结果 |
|---|---|---|---|
| 12月5日足球会员有多少 | get_instructions + recall_queries → query_cube ×1 | 14.2 s | 8,766,253，写明按足球通口径统计。正确 |
| 12月5日大屏端内渠道的黄金会员有多少，按支付方式看 | get_instructions → query_cube ×1（带 pay_type1_dim 分组） | 11.4 s | 平台判定无此组合（黄金会员只在一级业务类型=全部下存在），如实告知并给出可查方向。正确 |

两题都答对、都只查了一次。下面的问题不在准确性，而在**给模型的上下文又大又杂**，这是后续准确性和速度的隐患。

## 2. 每一步给了模型什么

一题共 3 次模型调用（选工具 → 写 query_cube → 写回答），每次都带完整系统提示。

### 2.1 系统提示（每次调用 94,875 字）

| 段落 | 字数 | 占比 | 对本题是否需要 |
|---|---:|---:|---|
| 日期理解、问数执行边界、图表选择、联网搜索、回答呈现 | 约 6,400 | 7% | 部分需要；“问数执行边界”大半讲 run_sql 写法 |
| 当前服务时间（精确到秒）、已授权知识库 | 约 160 | — | 需要，但位置靠前（见 3.4） |
| 时间条件写法（6 张表的 SQL 时间写法 + 时间策略 JSON） | 1,601 | 2% | 不需要：口径问数库汇总表不能 run_sql |
| 受限事实表缺日期先问 | 385 | — | 只对明细表需要 |
| 官方问数流程（Wren 原文：读 mdl → dry_run → run_sql） | 738 | 1% | 与口径问数规则冲突 |
| **资源 wren://mdl 原文 JSON** | **69,355** | **73%** | 大部分不需要：13 个物理模型 25,164 字（原表禁止查询）；13 个 Cube 46,805 字，本题只用会员 Cube 7,719 字 |
| 用户的话对应到哪些数据（两张按原词取数表的业务叫法与维度值、对象统计表） | 约 6,300 | 7% | 需要，是本题的核心 |
| 采样使用约束、Available Skills（含 Wren CLI usage 技能说明） | 约 2,900 | 3% | 基本不需要 |

### 2.2 工具结果

- `get_instructions`：11,730 字，即口径索引全文。其中选表总表、取值规则与系统提示里的“用户的话对应到哪些数据”**重复且格式不同**。两题都调用了一次。
- `recall_queries`：空。第 1 题调用了，第 2 题没调用，行为不一致。
- `query_cube`：约 780 字。查询回执 JSON（含 groupId、清单路径、版本号等内部字段）+ 数据 + 数据文件路径 + 平台取值说明。
- 每个工具结果后面都追加了一条系统消息“本轮联网搜索未开启……”，两题共 6 次。

### 2.3 模型实际写的参数

- 第 1 题：`term:eq:足球会员`、`period:eq:20261205`。
- 第 2 题：`term:eq:黄金会员`、`value:eq:大屏=咪咕视频(大屏)`、`value:eq:端内=自主付费`、`period:eq:20261205`，并按 `pay_type1_dim` 分组。

模型用的写法与“用户的话对应到哪些数据”完全一致，基本没用到 mdl 原文。

## 3. 发现的问题

1. **上下文 73% 是用不上的 mdl 原文。** 口径问数库禁止对原表、汇总表写 SQL，但 13 个物理模型的全部列定义都在提示里；13 个 Cube 也全量给出，包括与会员无关的考核 Cube。每题 3 次调用，相当于每题输入约 30 万字。
2. **同一件事说了两遍，且说法不一致。** 选表总表在系统提示和 `get_instructions` 中各有一份。口径索引写“不逐一列出”，系统提示却列全了；取值规则一处要求“选意思最接近的”，一处要求“意思相同才对应”。
3. **口径问数库里混着 run_sql 时代的规则。** 时间 SQL 写法、dry_run、check_query_dimension、GROUP BY 写法、“补一条聚合 SQL”等，与“汇总表只用 query_cube”直接冲突。模型目前靠后出现的规则压住了前面的，但这是不稳定因素。
4. **提示前部有秒级时间戳。** “当前服务时间”位于第 6,402 字，精确到秒，之后的约 8.8 万字每轮都不同前缀，无法利用模型服务的前缀缓存，直接影响耗时与成本。
5. **高基数维度全部铺进提示。** 会员表六级业务类型合并成一行约 60 个值；活跃表“平台分类”约 90 个值，混有 `102338` 等纯数字编码，业务一行产品名重复两遍。维度再多或再大，这种做法会线性膨胀。
6. **重复的系统消息与内部字段。** “联网搜索未开启”每次工具调用后重发；查询回执里的 groupId、清单路径、版本号对模型无用。
7. **示例召回不稳定。** `recall_queries` 时调时不调，多一次往返，且多数时候为空。

## 4. 业界做法对照

| 产品 | 做法 | 对应本平台 |
|---|---|---|
| Databricks Genie | 空间只放策展过的表；**format assistance** 给每列少量代表值，**entity matching** 为“用户会点名的列”存最多 1,024 个去重值，查询前把用户词与之匹配；配合 trusted assets / benchmarks 评测 | 维度值清单 = entity matching；缺固定评测集 |
| Snowflake Cortex Analyst | 低基数维度（约 10 个以内）在语义模型里写 sample_values；高基数或常变的维度挂 **Cortex Search 服务**，生成 SQL 前做相似检索，只把检索到的固定数量取值交给模型；`is_enum` 标记完整枚举；Verified Query Repository 作示例 | 高基数维度不应全量进提示，改为检索；`is_enum` 类似我们的“完整清单” |
| Palantir AIP | Ontology 作语义层；“找上下文”是首要问题，检索做成工具（object query / semantic search），由模型按需调用，系统提示只放少量固定对象 | 维度值查找做成工具，模型自己搜、自己挑，平台核对 |
| DB-GPT / C3 / RB-SQL 等 Text-to-SQL | **schema linking**：先选相关表和列，只把命中的表放进提示；论文指出全量 schema 进提示既贵又降准确率 | mdl 全量 → 先选表，再给该表的 Cube 说明 |
| Codex / Claude Code 类编码 agent | 渐进披露：系统提示只放技能名与一句话描述，正文按需加载；规则文件短而无冲突；稳定内容在前，易变内容在后以利缓存 | 系统提示瘦身、按知识库类型裁剪规则、时间戳后移 |

共同点：**提示里只放目录，细节按需取；高基数取值靠检索不靠罗列；规则按场景裁剪不叠加；用固定题集度量准确率。**

## 5. 优化建议（按收益排序，均待确认）

| # | 建议 | 预期效果 | 风险与代价 |
|---|---|---|---|
| 1 | 口径问数库不再注入 wren://mdl 原文；系统提示只放一张表目录（业务 × 统计对象 × 粒度 × 指标 × 口径名），选中表后由 query_cube 的说明或一个“看表说明”工具返回该 Cube 的维度与指标 | 系统提示约 9.5 万字 → 约 2 万字；每题输入降 70% 以上 | 多数题要多一次工具调用；按原词取数表的写法已在提示里，影响小 |
| 2 | 口径问数库的选表总表只保留一份（系统提示），`get_instructions` 只返回提示里没有的内容（如人写的 general.md）；统一取值规则为“意思相同才对应” | 去掉 1.2 万字重复与矛盾；省一次往返 | 需同步 calibers.md 生成逻辑与提示 |
| 3 | 按知识库类型裁剪规则：口径问数库去掉 run_sql 时间写法、dry_run、check_query_dimension、官方 run_sql 流程与 Wren CLI 技能 | 去掉约 6 千字冲突规则 | 需逐条核对哪些仍对对象统计表的 run_sql 生效 |
| 4 | 当前时间移到系统提示末尾，并只精确到分钟或日期 | 前缀缓存可命中，延迟与成本下降 | 几乎无 |
| 5 | 高基数维度（超过约 20 个取值）不进提示，只给维度名和几个代表值；新增“查名称”工具（字面 + 相似检索名称目录，返回候选及其层级路径），模型自己搜、自己挑，平台照旧核对 | 提示不随维度规模膨胀；和“让 agent 自己识别”一致 | 多一次工具调用；需评测检索召回 |
| 6 | 名称目录过滤纯数字编码与重复项；“也叫”过滤与名称相同的别名 | 去噪 | 无 |
| 7 | “联网搜索未开启”每轮只发一次；查询回执只给模型业务字段（口径、条件、期数），内部字段留在日志 | 少量篇幅 | 无 |
| 8 | 示例召回改为平台在轮次开始时做一次，命中才注入提示，不让模型决定调不调 | 行为稳定，省一次往返 | 需设相似度阈值 |
| 9 | 建立固定评测集（题目 + 期望数值 + 期望工具参数），每次发布前自动跑，报告准确率 | 准确率可度量，对标 Genie benchmarks / Snowflake VQR | 需维护题集 |

建议先做 4、6、7（小改动、无风险），再做 1–3（系统提示瘦身，需跑一轮真实回归），5 和 9 写 spec 后再做。

## 6. 未验证

- 线上日志未读，线上系统提示规模按同一代码推断。
- 优化后的准确率与耗时变化未测。

## 参考

- Databricks Genie：[Knowledge store](https://docs.databricks.com/en/genie/knowledge-store)、[Sample values](https://docs.databricks.com/gcp/genie/sample-values)、[Tune quality](https://docs.databricks.com/gcp/en/genie/tune-quality)
- Snowflake：[Cortex Analyst 与 Cortex Search 集成](https://docs.snowflake.com/en/user-guide/snowflake-cortex/cortex-analyst/cortex-analyst-search-integration)、[Semantic view 建模最佳实践](https://docs.snowflake.com/en/user-guide/views-semantic/best-practices-modeling)、[Sample values 与 enum](https://docs.snowflake.com/en/release-notes/2026/other/2026-06-25-semantic-views-sample-values)、[Verified Query Repository](https://docs.snowflake.com/en/user-guide/views-semantic/verified-query-repository)
- Palantir：[Ontology-augmented generation](https://www.palantir.com/docs/foundry/ontology/ontology-augmented-generation/)、[Agent Studio tools](https://palantir.com/docs/foundry/agent-studio/tools)
- Text-to-SQL schema linking：[RB-SQL](https://arxiv.org/html/2407.08273v1)、[C3](https://arxiv.org/pdf/2307.07306)、[LinkAlign](https://arxiv.org/html/2503.18596v4)
