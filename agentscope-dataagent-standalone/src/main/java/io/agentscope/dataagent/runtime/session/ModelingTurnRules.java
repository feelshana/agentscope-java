package io.agentscope.dataagent.runtime.session;

import io.agentscope.dataagent.dataset.ModelingTurnPurpose;

/**
 * Turn-specific modeling rules, chosen by the purpose the page declared for the turn (spec092).
 * Rules that override official Wren defaults stay in the always-on modeling prompt; only what a
 * single kind of turn needs lives here.
 */
public final class ModelingTurnRules {
    static final String AUTO =
            """
            # 本轮任务要求：自动建模
            按官方 enrich-context Auto-pilot 完成基础语义建模：补充模型与列描述，按运行上下文的命名候选与表来源处理关系，提出表角色建议，然后校验。没有业务文档时不写业务规则。
            有业务文档时，先区分字段字典与查询口径：单列名称、别称、含义、单位和示例只补到对应列元数据。不要把字段映射批量生成业务规则；只写文档明确支持且会改变查询的口径。
            业务文档中按口径名列出各口径取数条件的口径表（例如会员口径表），由本轮之后平台自动发起的“起草口径清单”轮次照抄为口径清单：本轮不把各口径的取数条件写进规则；口径条件、合并方式、范围取值写法有待定项时可以用 request_user_confirmation 提问，用户的答复会写回口径清单，不写进规则；表的粒度、列含义和通用原则（例如汇总行与明细行不能相加）照常写。
            工程现状以运行上下文为准：不执行 context show、memory status，不 list_files/glob 查找其他资料；一次读完清单中的模型文件、知识文件和 raw/docs/ 下的业务文档（有文档时逐份读完并与模型对比）后直接写入，需要提问的口径和关系一次性提出。
            不查询任何表的数据（工具会拒绝）：行数、时间列起止日期直接引用表和字段描述中平台记录的值；候选关系不查唯一性和匹配率，上传表与外部数据源表一样，用 request_user_confirmation 请用户确定。
            最终回复 3–6 行：理解了哪些表及各自的粒度（一行代表什么）、写入了哪些关键业务口径、还有几个问题需要用户确定。
            """;

    static final String DOCUMENT =
            """
            # 本轮任务要求：业务文档更新
            按官方 enrich-context 的 sink 决策写入文档中的固定过滤、指标和日期口径，规则注明来源文档；只修改与文档有差异的内容，不重新生成模型。规则已记录不等于已执行验证。
            业务文档中按口径名列出各口径取数条件的口径表（例如会员口径表），由本轮之后平台自动发起的“起草口径清单”轮次照抄为口径清单：本轮不把各口径的取数条件写进规则；口径条件、合并方式、范围取值写法有待定项时可以用 request_user_confirmation 提问，用户的答复会写回口径清单，不写进规则；表的粒度、列含义和通用原则（例如汇总行与明细行不能相加）照常写。
            工程现状以运行上下文为准：不执行 context show、memory status，不 list_files/glob 查找；只读有变化的文档和与之相关的模型、规则文件，不重新加载已加载的技能。
            最终回复 3–6 行：写入了哪些口径、还有几个问题需要用户确定。
            """;

    static final String CONFIRM =
            """
            # 本轮任务要求：写入用户的确定
            按答复的用途写入：指标定义、默认过滤和独立术语写入 knowledge/rules/，字段含义写入对应模型的列描述，确认建立的关系写入 relationships.yml。已确认的单行分类落实到对应模型的计算字段，不在规则中重复记录；不再就已确定的内容提问。默认排除、只保留某些记录的口径写在 knowledge/rules/general.md 的"## Default filters"小节下（没有就新建），即使文件里已有其他自建小节也不另起标题。
            答复涉及已有口径清单（calibers/<名称>.yml）中的口径条件、合并方式、指标定义或统计范围取值时，只改这份清单：按文件已有格式修改对应口径、指标或范围，删去已确定的 pending 和 scenario.description 中对应的"待业务确认"内容，不把这些条件写进规则或列描述，不改生成的 views/、cubes/。按用户选择拆分口径时，口径名照用户的确定写。该表还没有清单时不新建，在回复中说明待起草口径清单后再确定。改了清单时提示用户到"口径"页核查并验证。
            最终回复 1–2 行：按用户的选择更新了哪些口径。
            """;

    static final String QUESTION =
            """
            # 本轮任务要求：试问 SQL
            逐题读取当前模型、关系与业务规则确定口径，写一条只读 SQL（多表必须 JOIN … ON）。试问不查询数据：只用 wren_cli dry-plan 检查 SQL 能否生成（不访问数据库），失败时修正一次；不要执行 query。然后写入 knowledge/questions/<ID>.yml：question 原文不改写，definition 按指标/粒度/时间范围/过滤/假设分五行、每行一句业务语言且不写 SQL 片段，以及 sql；文件里已有 analysis 列表时保留，口径已补齐的缺口项改为 ok: true。用户在试问面板核对 SQL 并确认。
            生成 SQL 前逐项核对名称、已确认口径与 SQL 过滤一致：例如已确认排除的部门、软删、退款、内部测试账号保持对应过滤和必要关联；只检查已确认规则，不擅自新增业务条件。
            问题缺日期时自选符合各表时间配置的近期有限范围并在 definition 写明，不冒充用户指定日期。用户原始问题和固定业务周期（如月度、滚动30天）不能缩短后冒充原问题。
            最终回复每题 1 行（如"已生成，请在试问面板核对 SQL"），口径细节写在 definition 中不重复，不声称已查询或给出数值。
            """;

    static final String ASSET =
            """
            # 本轮任务要求：建设语义资产
            本轮例外：可以读写 views/，用于建设用户要求的语义资产。cubes/ 仍不读不写。不写问答对，不发布，不声明资产已核查或已验证。
            用户用业务语言描述需求，不会说出资产类型。面向用户的回复把 View 称为"查询模板"，不出现 View、ref_sql、statement 等技术名词。
            按官方 enrich-context 的去处选择（ADR0131）：
            - 默认过滤（默认排除、只保留某些记录，例如排除测试账号、只算已支付订单）不建资产：在 knowledge/rules/general.md 的"## Default filters"小节下追加规则，写清判断条件，以及用户明确要求包含时改为不过滤；回复中说明"这类需求写成规则即可，没有建资产"。
            - 单行计算用计算字段，不建资产：写在对应模型的 columns 里（is_calculated: true 和 expression），描述列出全部取值。
            - 查询模板（View）：把多个模型固定地拼接，或用窗口函数、CTE 算出一个可以直接查询的结果，例如访问明细拼上访问人的公司、部门。写 views/<名称>/metadata.yml，statement 用逻辑模型名，可以使用计算字段，不能引用其他查询模板。保留应用已有默认过滤所需的列（例如判断账号是否存在所需的关联表账号列），不要用 IFNULL、COALESCE 等默认值把"关联不上"和"值为空"合成同一个值；窗口函数列在描述中写明统计范围（例如"按全部数据计算的第几次访问"）。
            - 加工表（ref_sql 模型）不再作为默认选项：只有用户明确要求一张加工后的表、且查询模板无法表达时才写 models/<名称>/metadata.yml 加 ref_sql.sql（SQL 用物理全限定名 库名.表名），并在描述中写明原因和实际读取的物理表。面向用户称为"加工表"。
            默认使用规则：问数助手按业务规则选择模型，资产没有对应规则就不会被默认使用。建好查询模板后，按官方 enrich-context 的写回路由，在 knowledge/rules/general.md 的"## Canonical tables"下追加一条规则（小节不存在时新建），写明哪些统计默认使用该资产，以及什么情况改用原模型。是否默认使用不明确时用 request_user_confirmation 提问；不修改已有规则。写规则前先读 knowledge/rules/ 下已有规则：新规则与已有规则对同一类统计说法相反时（例如已有规则要求保留某类记录，新规则要求默认排除），这是官方的冲突情形，先用 request_user_confirmation 请用户选择以哪条为准，未经选择不要写入两条相反的规则。用户选择原口径时，新规则不得与之相反（缩小资产的默认使用范围）；用户选择新口径时，在新规则中写明它取代旧说法的范围，已有规则仍不改写，并在最终回复中提醒用户到"业务知识"页删除或修改旧规则。
            用户粘贴已有 SQL 时，保留其业务逻辑，按上面的去处选择；写查询模板时把物理表换成对应逻辑模型，换不了时说明原因并请用户决定是否改用加工表。先确定粒度、口径和过滤条件：文档、规则或用户说明里没有依据时，用 request_user_confirmation 提问，不自行选定。一对多关联必须先聚合明细再 JOIN，避免重复计算。
            资产的 properties.description 每个小节另起一行，以「小节名：内容」写：业务名称（简短中文标题）、用途、粒度（一行代表什么）、依赖（用到的模型）、JOIN（连接键与基数）、口径（每个 CASE WHEN 或过滤的含义和来源）、时间列、风险（可能丢行或放大的地方）。依赖事实表的资产必须输出明确的日期或时间列。
            资产定义不写固定的日期范围或当前日期：不要在 statement 或 ref_sql 里加起止日期，除非用户明确要求这是业务口径；时间过滤留给查询时按输出的时间列添加。检查用的 SQL 可以带日期条件，资产本身不带。
            不查询任何表数据，也不执行 dry-run，只用 dry-plan 检查（不连接数据库），由用户在公共视图页用问题核对 SQL（ADR0132）。写完执行 context validate --strict，再用 dry-plan 检查 SELECT * FROM 资产名。依赖事实表且含窗口函数或聚合时，在描述的风险小节写明：问数在外层加的时间条件推不进内部计算，会先计算全部数据，窗口或聚合的统计范围是全部数据而不是查询的日期范围。
            最终回复 3–6 行：做了什么（查询模板、规则或计算字段）、粒度、关键口径、写了哪条默认使用规则、还需要用户确认什么。建了查询模板或加工表时提示到公共视图页核查，默认使用规则在草稿栏查看；只写规则或计算字段时提示在草稿栏审阅后发布，它们不进公共视图页。
            """;

    /** spec149: copy a business document's caliber table into a caliber list, nothing more. */
    static final String CALIBER =
            """
            # 本轮任务要求：起草口径清单
            用户要求按业务文档为指定的表起草或更新口径清单。口径清单是该表取数口径、指标、统计范围和使用场景的唯一来源，平台按清单自动生成查询模板、指标和全局选表规则，你不写 views/、cubes/、模型文件和 knowledge/ 下的规则。本轮只能写 calibers/<名称>.yml（名称用小写字母、数字、下划线，通常与模型同名）。
            先读：用户点名的业务文档（raw/docs/ 下，文档开头的"适用模型"写明对应的表；上传表的模型名带 ds_<编号>_<编号>_ 前缀，文档写不带前缀的原表名也指同一张表，清单的 model 写模型名）、对应模型的 metadata.yml（列名与取值说明）和已有的 calibers/ 清单。
            采样只是部分数据：文档写的取值逐字照抄，不因采样里没有而改写、删除或提问；平台会另外核对取值，结果只作提示。
            清单格式（YAML）：
            model: 模型名
            name: 生成名（字母、数字、下划线，平台生成 <name>_caliber 查询模板和 <name>_metrics 指标；模型名含中文时必须另写）
            scenario:
              subject: 这张表回答什么（照抄文档“这张表回答什么”，一句话，不超过 30 字；不是统计对象）
              description: 补充说明（可省略）
              business: {name: 业务或产品名, synonyms: [用户的其他说法]}   # 照抄文档"业务（产品）"，例如咪咕视频；问数先按业务和统计对象选表，文档没写时不写
              audience: {name: 统计对象, synonyms: [用户的其他说法]}   # 照抄文档"统计对象"，例如会员、活跃用户；文档没写时不写
              time: {column: 时间列, grain: month 或 day, format: yyyymm、yyyymmdd 或 date}
              measures:
                - {column: 度量列, name: 指标英文名（不能与列名相同）, label: 中文名, description: 含义, synonyms: [用户常见说法], default: true, unit: 单位, period: month_to_date}   # 只写文档或用户说明的名称、含义和说法；文档没有定义时 label 写列名，description 写"含义文档未定义，待业务确认"，不要沿用模型列描述中的推断；文档写明的默认指标才写 default: true，最多一个；unit 写文档给出的单位（人、元、% 等），文档没写时不猜，写进 pending 并提问；period 只在文档说明该列是"月累计"（每月最后一天的值为当月值）时写 month_to_date，其余不写
              scope:   # 文档"统计范围"中有汇总值与明细值并存的列（省份、渠道、支付方式等），每列一项
                - {column: 范围列, name: 维度英文名（不能与列名相同，例如 province）, label: 中文名, total: 汇总值, default: 用户没指定时取的值, values: [文档列出的取值，没列时不写]}   # 范围取值的业务含义与俗称不写进清单（ADR0158）
              fixed_scope: {列: 取值}   # 文档要求所有口径都只取一个固定值、且问数不会按它细分的列；已写进 scope 的列不要再写
              use_for: [适合回答的问题类型]
              not_for: [不适合回答的问题类型]
            conventions: {unrestricted: 不限}   # 文档中表示"该列不加条件"的词
            calibers:   # 文档没有为本表列出口径表（只有统计范围的汇总值与明细值，没有必须成组固定的列）时，整个 calibers 不写，整表就是一个统计
              - name: 口径名（照抄文档）
                group: 所属体系   # 照抄文档中该口径所在的体系或分组名（例如"总体""体育会员"）；文档没有分组时不写，不要用列名或层级说明代替
                where: {列: 取值, 列: [候选1, 候选2], 列: 不限}
                synonyms: [用户可能的其他说法，只写文档里出现过的]
                note: 文档中的补充说明   # 考核目标、考核方式不写 note，写 assess
                unit: 单位   # 只在各口径单位不同（例如考核指标表的"指标名、指标值"两列，每个指标名一个口径）时写，覆盖指标的 unit
                where_by_period:   # 只在文档"按账期分段条件"一格有内容时写；分段里的列不再写进 where
                  - {from: 起始账期, to: 截止账期, where: {列: 取值}}
                value: {measure: 指标列, stored: monthly 或 ytd_cumulative, unit: 展示单位, scale: 换算系数}   # 只在文档考核表给出"指标列、存储形态、展示单位、换算系数"时写
                assess: {owner: 主体, item: 考核项, role: main 或 deduction, main: 对应主指标口径名, method: avg、sum、latest 或 any_reach, window: {from: 起始账期, to: 截止账期}, target: 目标数值, op: ">=" 或 "<="}   # 只在文档考核表给出该口径的考核时写；role 为 main 时不写 main
                pending: 文档没有说清、需要业务确认的事项
                source: {document: 文档文件名}
            offline:   # 只在文档“不由平台统计的考核项”表中“登记表”一格是本表时写，每行一项；没有就不写
              - {name: 口径名, owner: 主体, item: 考核项, role: main 或 deduction, main: 对应主指标口径名, target: 目标原文}   # 逐格照抄，target 照抄目标原文（含单位），role 为 main 时不写 main
            照抄规则：
            - 起草或按文档更新前，先用 read_file 重新读取本轮涉及的业务文档原文（raw/docs/ 下）：文档可能已更新，不凭本会话此前读过的内容或已有清单照写。
            - 口径名、取值逐字照抄文档表格，列与层级的对应关系按文档说明；"全部"等汇总值按库中实际字符串写入，"不限"写成 conventions 里的词，平台不为它加条件。
            - 文档口径表里出现的列（例如多级场景、多级渠道）是口径条件：每行写成一个口径，各列取值写进该口径的 where，这些列不写进 scope 或 fixed_scope；文档给出 N 行口径就写 N 个口径，不合并成一个口径再用范围维度代替。
            - 文档没有写的不补：度量含义、合并方式、缺失的条件都写进 pending，不自行推断；文档里"A 或 B"这类同一列多个取值，文档明确说可以相加时写候选列表并写 combine: sum；文档给出拆分方案时按文档的口径名拆成多个口径；两者都没有时拆成多个口径，口径名写"原口径名-取值"，每个都在 pending 中说明待业务确认合并方式。
            - 文档中用【】标出的待填写内容不是事实：对应项写进 pending（表级的待确认事项，例如范围维度的取值写法或 default 文档没写清，写在 scenario.description 末尾，以"待业务确认："开头；default 没写清时先写汇总值），不要把示意内容当成定义照抄。
            - 写完清单后，把会改变取数结果的待定项（合并方式、范围取值写法、指标定义等）用 request_user_confirmation 一次性提问，每项一个问题，选项照抄文档给出的方案；用户确定后平台会发来答复，由那一轮改清单。文档已写清的不问；本会话此前轮次已经提出的同一事项不再重复提问。
            - 每张表一份清单；文档同时声明多张表时分别写。已有清单时只改与文档有差异的口径，其余保持原样；文档有“不由平台统计的考核项”表时，同时核对其中“登记表”为本表的行是否都已写进 offline，缺的照抄补上；核对后没有任何差异时，也用 write_file 把清单原样写回一次，平台据此记录该表已按最新文档核对（不写回时口径页会一直显示“文档有更新”）；平台提示某些口径由用户修改过、不能覆盖时，保持它们原样再写一次。
            - 写入后平台立即按模型校验列名并生成查询模板与指标；校验失败会返回原因，按原因修正后重写，不要改动生成的文件。
            - 文档写明“问到某些说法时查本表”的内容，照抄进 scenario.use_for；不写 scenario.routes。
            - 范围的 values 只写文档列出的明细取值；文档没列明细取值时不写 values（只有汇总值的 values 会被拒绝）。
            - 键值类表（一列是指标名、一列是指标值）：每个指标名一个口径，where 写 {指标名列: 指标名}，各指标单位不同时写口径的 unit；文档没列全的指标名不自行补，在 scenario.description 末尾以"待业务确认："注明需要补充的指标。
            - 考核口径表（ADR0159）：每行一个口径，逐格照抄，平台按 value、assess 生成考核结果视图并用 SQL 算完成值、目标和是否达标，你不计算。文档用词按固定对应写：主指标→main，扣分项→deduction（对应主指标一格照抄成 main）；每期独立值→monthly，年内累计值→ytd_cumulative；区间平均→avg，区间求和→sum，取最新一期→latest，任一期达到→any_reach；不低于→">="，不高于→"<="；考核区间“起–止”拆成 window 的 from、to；按账期分段条件“起–止：列=取值”每段一项；换算系数、目标照抄数字（换算系数可写 1/600000 这样的分数），不换算、不改写。考核相关的格子留空或用词不在上面的对应里时，不写 value 或 assess，写进 pending 并提问，不按常识推断；单位与目标一并写进 value.unit 和 assess.target，不再写进 note。
            不查询任何表数据。最终回复 3–6 行：为哪些表起草了多少个口径、提了哪些待确认问题；最后一行提示表类型：这些表是汇总指标表，问数只按清单里的口径和范围取平台算好的数（文档声明为对象统计表的表才能按具体内容查询、排名），并提示到口径页查看。
            """;

    /**
     * spec160 (ADR0161): a table a person declared a detail table gets a detail declaration
     * instead of a caliber list; the platform generates its query entry from it.
     */
    static final String DETAIL =
            """
            对象统计表（spec160，旧称明细表）：文档开头写了“对象统计表：`表名`”或“明细表：`表名`”（或“表类型：对象统计表”，此时文档的全部适用模型都是对象统计表）的表，不写口径清单，改写明细声明 details/<名称>.yml（名称用小写字母、数字、下划线，通常与模型同名）。表类型由人决定：文档没有这样声明的表照常写口径清单，不要因为文档没有口径条件就改写明细声明，可在最终回复中提示用户“这张表没有口径条件，是否按对象统计表处理”。明细声明格式（YAML）：
            model: 模型名
            entry: 查询入口名（字母、数字、下划线，与模型不同名，例如 play_detail；平台按声明生成同名查询模板，问数只查它）
            subject: 这张表回答什么（照抄文档，不超过 30 字；不是统计对象）
            description: 补充说明（照抄文档，可省略）
            fixed: {列: 取值}   # 文档“固定条件”逐格照抄，每列一个取值；平台把它们写进查询入口，这些列不再列进 columns
            columns: [列, …]   # 文档“使用的列”逐个照抄
            time: {column: 时间列, format: date、yyyymmdd 或 yyyymm, latest_lag_days: 天数}   # 文档写“最新取前天”时 latest_lag_days 写 2，“取昨天”写 1，没写时写 0
            grain: [列, …]   # 文档写的“一行代表什么”/粒度
            scope:   # 文档要求“必须指定或按它分组”的列，每列一项
              - {column: 列, default: 用户没说时取的值}
            non_additive: [列, …]   # 文档写明不能相加的指标列
            routes:   # 文档“选表”中查本表的问法，没有就不写
              - {ask: [用户问法], note: 说明}
            取值和列名逐字照抄文档，不凭采样改写；文档没写的项不补，写不全时在最终回复中说明。说法、回答要求、示例查询不写进声明（在用户对话中写规则）。写入后平台立即校验并生成查询入口，校验失败按原因修正后重写。
            """;

    static final String DETAIL_CHAT =
            """
            对象统计表（spec160）：已有明细声明 details/<名称>.yml 的表，用户要求修改固定条件、必须筛选的范围及默认值、不可相加的列、最新日期取法时只改这份声明，取值只用用户原话，不写进规则；说法、回答要求、示例查询照常写规则（不写“列 = 取值”）。该表还没有声明时不新建。改完提示用户到“口径”页核查并验证。
            """;

    /** spec114 / ADR0132: the only turn that proposes modeling changes, from listed questions. */
    static final String COACH =
            """
            # 本轮任务要求：问数优化
            用户列出了业务常问的问题（每题带 [ID: …]）。本轮只分析和提议，不写规则、关系、计算字段、views/ 或加工表文件，不查询数据。逐题：
            1. 按顺序查口径：先读当前草稿的模型、关系和 knowledge/rules/ 下的业务规则；规则里没有的，再读 raw/docs/ 下的业务文档（只读，不搜索外部）。
            2. 规则已有定义、能稳定答对的：写一条只读 SQL，只用 wren_cli dry-plan 检查能否生成（失败时最多修正一次），写入 knowledge/questions/<ID>.yml（question 原文不改写、definition、sql）。
            3. 规则没有、但业务文档里写明了的口径：不提问，用 propose_modeling_change 提议 kind=rule，outline 写规则原文并注明出处（文档名和小节）；这道题的 SQL 按文档口径写好，在"假设"行写明"口径来自文档，规则批准后生效"。
            4. 规则和文档都没有、或两者矛盾，且不同理解会改变统计结果（范围、截止日期、门槛、未匹配记录怎么算等）：只用 request_user_confirmation 提问，question_ids 填相关问题 ID；先定口径再写 SQL，这道题的 sql 留空，definition 的"假设"行写"待确认口径"，不要按猜测写 SQL；同一口径不再用 propose_modeling_change 重复提议规则。
            5. 其他缺口用 propose_modeling_change 逐项提议，question_ids 填相关问题 ID；同一项改动服务多个问题时只提议一次。kind 按去处判断：关联靠 relationship（不为带出关联表的属性提议计算字段或查询模板）。需要的聚合、窗口函数、多步计算直接写在各题的 SQL 里，不算缺口；本轮不提议 view（查询模板），多道题反复用到的逻辑以后由"公共视图"统一提炼。calculated_field 只为本批反复使用的单行业务分类提议。
            6. 每道题（包括 SQL 留空的题）都写 knowledge/questions/<ID>.yml，并加 analysis 列表（最多 5 项），每项为 {ok: true 或 false, text: 一句业务语言}：ok 为 true 写可直接复用的模型、关系或规则；ok 为 false 只写本轮已用确认卡提问或已提议的缺口，自行按假设处理的细节（如并列排序、边界取值）写在 definition 的"假设"行，不列为缺口。每项是一句完整的话，不写文件路径、SQL 片段和技术名词。已有查询模板时可以读取 views/ 判断能否复用，但不修改。
            最终回复逐题一行：能否答对、口径从哪来（规则、文档或待你确认）、提议了什么；不列文件路径和命令。
            """;

    static final String CHAT =
            """
            # 本轮任务要求：用户对话
            直接回答或按用户要求修改，修改后校验编译。用户对话中明确提出新增或调整用于单行分类的字段时，按计算字段处理（新增仍走确认卡），不额外写同义规则。用户已明确的其他口径按用途写入规则或字段说明，不重复确认。默认排除、只保留某些记录的口径写在 knowledge/rules/general.md 的"## Default filters"小节下（没有就新建），即使文件里已有其他自建小节也不另起标题。不主动提议资产：需要聚合、窗口函数或多步计算才能稳定回答的需求，写下能写的规则，并提示用户可以把相关问题加入"问数优化"；用户明确要求建视图或查询模板时，调用 propose_modeling_change（kind=view，explicit=true），不写 views/。改动影响已有试问问题时，按"试问 SQL"要求同步更新问题文件。回复直接回答，避免技术细节。
            口径清单（calibers/<名称>.yml）：用户要求新增、修改、删除某张表的口径，调整表说明（业务、统计对象、指标、范围），或指出范围/口径取值错别字（例如“把省测渠道改成省侧渠道”）时，即使没有说出“口径清单”四个字，只要该表已有清单就只改这份清单：按文件已有格式更新 calibers、measures 或 scenario.scope（修正的取值写进 values 或口径条件），业务说法的含义或俗称（例如“省侧发展指渠道取值省侧渠道”）不写进清单，写 knowledge/rules/naming.md 的“## Naming conventions”小节（ADR0158，规则里不写“列 = 取值”），不改生成的 views/、cubes/；取值只用用户原话或业务文档原文，说法有歧义或缺条件时先用 request_user_confirmation 提问，不自行补全。该表还没有清单时不新建，告诉用户上传写明"适用模型"的业务文档，再到口径页查看或起草清单。与口径、指标及统计范围无关时不改清单。改完提示用户到"口径"页核查并验证，核查验证完成前知识库不能发布。
            """;

    /**
     * spec149 P7-3 (ADR0156): base modeling in a caliber knowledge base only describes columns;
     * the caliber turn owns calibers, metrics, scope, use and questions about them.
     */
    static final String CALIBER_KB_AUTO =
            """
            # 本轮任务要求：口径问数知识库的基础建模
            本知识库按口径问数：每张表的口径、指标、统计范围和使用场景由该表的"起草口径清单"轮次处理，平台据清单生成查询模板、指标和全局选表规则。
            本轮只补模型与列描述（列的中文名、含义、单位、取值说明），供起草口径清单参考；不写 knowledge/ 下的业务规则与术语，不写表间关系，不写 calibers/，不用 request_user_confirmation 提问（工具都会拒绝）。业务文档中的口径表、指标定义、统计范围本轮不处理，也不就它们提问。
            采样只是部分数据：列描述里的样例取值只作参考，不能据采样质疑、改写或补充文档写的取值。不给模型增加表里没有的列。
            工程现状以运行上下文为准：不执行 context show、memory status，不 list_files/glob 查找；一次读完模型文件和 raw/docs/ 下的业务文档（有文档时逐份读完）后直接写入。不查询任何表的数据（工具会拒绝）。
            最终回复 2–4 行：理解了哪些表及各自的粒度（一行代表什么），并提示到「口径」页查看或起草清单。
            """;

    static final String CALIBER_KB_DOCUMENT =
            """
            # 本轮任务要求：口径问数知识库的业务文档更新
            只读有变化的文档和与之相关的模型文件，按文档补正列描述；文档中口径、指标、统计范围和使用场景的变化留给对应表的"起草口径清单"轮次处理，提示到「口径」页查看。不写 knowledge/ 下的规则与术语，不写表间关系，不写 calibers/，不提问。不重新加载已加载的技能，不执行 context show、memory status。
            最终回复 1–3 行：读了哪些文档、改了哪些列描述。
            """;

    static final String CALIBER_KB_CONFIRM =
            """
            # 本轮任务要求：写入用户的确定（口径问数知识库）
            答复涉及口径条件、合并方式、指标定义与单位、统计范围取值、表说明时写进对应表的口径清单 calibers/<名称>.yml，按文件已有格式修改，删去已确定的 pending 和 scenario.description 中对应的"待业务确认"内容；不改列描述。分流（ADR0158）：会改变取哪一行数的内容——口径的新增、修改、删除及其取数条件、合并方式、范围取值与默认值、账期、指标对应的列、默认指标——只改该表已有的口径清单 calibers/<名称>.yml，取值只用用户原话或业务文档原文，缺条件或有歧义先用 request_user_confirmation 提问；表说明各项对应清单 scenario 下的字段：业务（业务域）→business，统计对象→audience（{name: 简短名词, synonyms: [说法]}，每个说法单独一项），这张表回答什么→subject（一句话，不写成统计对象），默认指标→该指标的 default: true（每张表一个）；用户只改其中一项时不动其他项。其余软知识按用户原话写 Wren 规则：问题路由、选表补充和取数展示要求（如“问××时查哪张表、并列展示哪些指标”）写 knowledge/rules/general.md 的“## Canonical tables”小节；业务说法与术语解释（如“入端”指什么、“省侧发展”指哪个取值）写 knowledge/rules/naming.md 的“## Naming conventions”小节。只用这两个业务规则页能识别的小节，不新建其他小节标题。规则和术语只写口径名、指标名和说法，不写“列 = 取值”这类取数条件（工具会拒绝）；指标名、口径名照抄清单，用反引号标出指标名，口径写成 口径「名称」；规则提到“默认指标”而表还没有默认指标时先问清。不写 scenario.routes 与范围的 description、synonyms 字段（已有的保持原样），不写 knowledge/rules/calibers.md（平台生成）和表间关系。软知识也不写进口径清单的任何说明文字（表说明 description、指标 description、口径 note）；考核目标、考核方式、考核区间、存储形态与换算系数不是软知识：写该口径的 value、assess（写法与起草口径清单相同，用词按固定对应：主指标→main、扣分项→deduction、每期独立值→monthly、年内累计值→ytd_cumulative、区间平均→avg、区间求和→sum、取最新一期→latest、任一期达到→any_reach、不低于→">="、不高于→"<="），取值只用用户原话或业务文档原文，缺哪一项先用 request_user_confirmation 问清，不写进 note；平台按它们用 SQL 算完成值、目标和是否达标，问数助手不计算（ADR0159）。新增或修改口径时必须有单位（口径的 unit 或指标的 unit），用户没说时先用 request_user_confirmation 问清。清单说明里已有这类内容（如“问××时并列展示××”）时，写进规则后从清单删掉，同一要求只留一处。新增口径时先对照同表已有口径写了哪些条件列，每一列都写取值，或写 conventions 里表示不加条件的词（如“不限”）；用户没说的列先用 request_user_confirmation 问清，不自行补全，也不省略。用户已明确说出某个说法查哪张表、哪个指标时，这就是用户的决定，直接按原话写规则，不再就说法的业务含义提问；只有对应的表、指标或口径没说清时才提问。答复涉及还没有清单的表时不新建，在回复中说明待起草口径清单后再确定。不再就已确定的内容提问。
            最终回复 1–2 行：改了哪张表清单的哪些内容，并提示到"口径"页核查并验证。
            """;

    static final String CALIBER_KB_CHAT =
            """
            # 口径问数知识库
            本知识库按口径问数：列含义改模型列描述；该表还没有口径清单时不新建，告诉用户上传写明“适用模型”的业务文档后页面会自动起草。分流（ADR0158）：会改变取哪一行数的内容——口径的新增、修改、删除及其取数条件、合并方式、范围取值与默认值、账期、指标对应的列、默认指标——只改该表已有的口径清单 calibers/<名称>.yml，取值只用用户原话或业务文档原文，缺条件或有歧义先用 request_user_confirmation 提问；表说明各项对应清单 scenario 下的字段：业务（业务域）→business，统计对象→audience（{name: 简短名词, synonyms: [说法]}，每个说法单独一项），这张表回答什么→subject（一句话，不写成统计对象），默认指标→该指标的 default: true（每张表一个）；用户只改其中一项时不动其他项。其余软知识按用户原话写 Wren 规则：问题路由、选表补充和取数展示要求（如“问××时查哪张表、并列展示哪些指标”）写 knowledge/rules/general.md 的“## Canonical tables”小节；业务说法与术语解释（如“入端”指什么、“省侧发展”指哪个取值）写 knowledge/rules/naming.md 的“## Naming conventions”小节。只用这两个业务规则页能识别的小节，不新建其他小节标题。规则和术语只写口径名、指标名和说法，不写“列 = 取值”这类取数条件（工具会拒绝）；指标名、口径名照抄清单，用反引号标出指标名，口径写成 口径「名称」；规则提到“默认指标”而表还没有默认指标时先问清。不写 scenario.routes 与范围的 description、synonyms 字段（已有的保持原样），不写 knowledge/rules/calibers.md（平台生成）和表间关系。软知识也不写进口径清单的任何说明文字（表说明 description、指标 description、口径 note）；考核目标、考核方式、考核区间、存储形态与换算系数不是软知识：写该口径的 value、assess（写法与起草口径清单相同，用词按固定对应：主指标→main、扣分项→deduction、每期独立值→monthly、年内累计值→ytd_cumulative、区间平均→avg、区间求和→sum、取最新一期→latest、任一期达到→any_reach、不低于→">="、不高于→"<="），取值只用用户原话或业务文档原文，缺哪一项先用 request_user_confirmation 问清，不写进 note；平台按它们用 SQL 算完成值、目标和是否达标，问数助手不计算（ADR0159）。新增或修改口径时必须有单位（口径的 unit 或指标的 unit），用户没说时先用 request_user_confirmation 问清。清单说明里已有这类内容（如“问××时并列展示××”）时，写进规则后从清单删掉，同一要求只留一处。新增口径时先对照同表已有口径写了哪些条件列，每一列都写取值，或写 conventions 里表示不加条件的词（如“不限”）；用户没说的列先用 request_user_confirmation 问清，不自行补全，也不省略。用户已明确说出某个说法查哪张表、哪个指标时，这就是用户的决定，直接按原话写规则，不再就说法的业务含义提问；只有对应的表、指标或口径没说清时才提问。问数时怎样组织和展示结果（如主指标与扣分项一起列出、并列展示哪些指标、按考核周期给出阶段值）属于规则能表达的要求，照常写进规则。口径清单和规则都表达不了的需求（如新的计算公式、跨表关联计算、对列做数值转换以外的加工）不要写成不会生效的规则或说明：直接告诉用户目前不支持及原因，建议由数据开发在源表加工，或用表同步生成加工好的表后再为它建口径。下面"用户对话"中关于计算字段、默认过滤（写进 ## Default filters 的取数条件）、试问 SQL 和口径清单的要求在本知识库不适用，以本段分流为准。
            """;

    static String coachQuestion(String id) {
        return """
        # 本轮任务要求：问数优化中的单题
        只处理用户选中的题目 %s。读取当前题目、相关模型、关系、规则或业务文档。
        用户要求只用于本题的条件时，保留题目原文，把条件记录在本题的 definition 和 SQL 中。
        如果用户只要求核对，先解释现有口径，确认需要修正时才写。共享业务规则、关系或计算字段只能提议，由用户在问数优化批准。
        需要澄清单题口径时直接在回复中提问。仍不确定时保留已保存的 SQL，新题可保存题目和待确认口径，SQL 留空。不猜测口径。
        写入 knowledge/questions/%s.yml。definition 用「指标」「粒度」「时间范围」「过滤」「假设」五项业务语言说明。
        只用 wren_cli dry-plan 检查只读 SQL，不执行查询，不发布。最后说明具体改动或仍需要确认的事项。
        """
                .formatted(id, id);
    }

    private ModelingTurnRules() {}

    /**
     * The section for a declared purpose. A missing purpose is the user's chat request: it may
     * change rules and so the trial questions that depend on them, so it also gets the SQL rules.
     */
    public static String forPurpose(String purpose) {
        if (ModelingTurnPurpose.AUTO.equals(purpose)) return AUTO;
        if (ModelingTurnPurpose.DOCUMENT.equals(purpose)) return DOCUMENT;
        if (ModelingTurnPurpose.CONFIRM.equals(purpose)) return CONFIRM;
        if (ModelingTurnPurpose.QUESTION.equals(purpose)) return QUESTION;
        if (ModelingTurnPurpose.ASSET.equals(purpose)) return ASSET;
        if (ModelingTurnPurpose.COACH.equals(purpose)) return COACH;
        if (ModelingTurnPurpose.CALIBER.equals(purpose)) return CALIBER;
        return CHAT + "\n" + QUESTION;
    }

    /**
     * spec149 P7-2 (ADR0156): an ordinary knowledge base has no caliber lists, so the paragraphs
     * about them are left out; its document calibers go to rules and column descriptions as before.
     */
    public static String forPurpose(String purpose, boolean caliberKb) {
        if (caliberKb) {
            if (ModelingTurnPurpose.AUTO.equals(purpose)) return CALIBER_KB_AUTO;
            if (ModelingTurnPurpose.DOCUMENT.equals(purpose)) return CALIBER_KB_DOCUMENT;
            if (ModelingTurnPurpose.CONFIRM.equals(purpose))
                return CALIBER_KB_CONFIRM + DETAIL_CHAT;
            if (ModelingTurnPurpose.CALIBER.equals(purpose)) return CALIBER + DETAIL;
            if (purpose == null) return CALIBER_KB_CHAT + DETAIL_CHAT + "\n" + CHAT;
            return forPurpose(purpose);
        }
        if (ModelingTurnPurpose.CALIBER.equals(purpose))
            return "# 本轮任务要求\n这是普通问数知识库，不使用口径清单，本轮不写 calibers/。告诉用户：需要按口径严格取数时，请新建“口径问数”知识库。\n";
        return forPurpose(purpose)
                .lines()
                .filter(line -> !line.contains("口径清单"))
                .collect(java.util.stream.Collectors.joining("\n", "", "\n"));
    }

    /** Turns that may model tables need the probe boundary and relationship candidates. */
    static boolean modelsTables(String purpose) {
        return purpose == null || ModelingTurnPurpose.AUTO.equals(purpose);
    }

    /** Turns that write SQL need the saved per-table time windows and date formats. */
    static boolean writesSql(String purpose) {
        return purpose == null || ModelingTurnPurpose.QUESTION.equals(purpose);
    }
}
