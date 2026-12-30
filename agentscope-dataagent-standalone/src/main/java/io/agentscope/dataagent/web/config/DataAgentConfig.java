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
package io.agentscope.dataagent.web.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import io.agentscope.core.skill.SkillFilter;
import io.agentscope.core.skill.repository.FileSystemSkillRepository;
import io.agentscope.core.state.AgentStateStore;
import io.agentscope.dataagent.dataset.DatasetContextProvider;
import io.agentscope.dataagent.dataset.MdlCatalog;
import io.agentscope.dataagent.dataset.WrenSkillsLocator;
import io.agentscope.dataagent.runtime.DataAgentBootstrap;
import io.agentscope.dataagent.runtime.config.ChannelConfigEntry;
import io.agentscope.dataagent.runtime.marketplace.GitDataAgentMarketplace;
import io.agentscope.dataagent.runtime.marketplace.LocalApprovalMarketplace;
import io.agentscope.dataagent.runtime.marketplace.NacosDataAgentMarketplace;
import io.agentscope.dataagent.runtime.marketplace.UserMarketplaceRegistry.DataAgentMarketplaceFactoryRegistration;
import io.agentscope.dataagent.runtime.session.DataDynamicContextMiddleware;
import io.agentscope.dataagent.runtime.session.GroupScopedMemoryNamespace;
import io.agentscope.dataagent.runtime.session.QuerySummaryMiddleware;
import io.agentscope.dataagent.runtime.session.WrenScopedToolkitMiddleware;
import io.agentscope.dataagent.tools.data.DataSourceRegistry;
import io.agentscope.dataagent.tools.data.ModelingToolkitRegistrar;
import io.agentscope.dataagent.web.middleware.DebugLoggingMiddleware;
import io.agentscope.dataagent.web.middleware.ModelingHitlMiddleware;
import io.agentscope.dataagent.web.persistence.jpa.DatasetGroupRepository;
import io.agentscope.dataagent.web.persistence.jpa.IdentityLinkRepository;
import io.agentscope.dataagent.web.persistence.jpa.SessionRegistryRepository;
import io.agentscope.dataagent.web.toolbus.ToolEventBus;
import io.agentscope.dataagent.web.toolbus.ToolNotificationMiddleware;
import io.agentscope.dataagent.web.workspace.UserControlFilesystem;
import io.agentscope.dataagent.web.workspace.UserSandboxRegistry;
import io.agentscope.extensions.model.dashscope.DashScopeChatModel;
import io.agentscope.extensions.model.openai.OpenAIChatModel;
import io.agentscope.harness.agent.IsolationScope;
import io.agentscope.harness.agent.filesystem.spec.LocalFilesystemSpec;
import io.agentscope.harness.agent.gateway.channel.ChannelConfig;
import io.agentscope.harness.agent.gateway.channel.DmScope;
import io.agentscope.harness.agent.gateway.channel.chatui.ChatUiChannel;
import io.agentscope.harness.agent.memory.compaction.ToolResultEvictionConfig;
import io.agentscope.harness.agent.sandbox.SandboxClient;
import io.agentscope.harness.agent.sandbox.impl.docker.DockerFilesystemSpec;
import io.agentscope.harness.agent.sandbox.impl.docker.DockerSandboxClientOptions;
import io.agentscope.harness.agent.tools.ToolsConfig;
import io.agentscope.harness.agent.tools.ToolsConfigLoader;
import io.agentscope.harness.agent.workspace.WorkspaceManager;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Spring Boot configuration for the agentscope-dataagent web module.
 *
 * <p>Assembles a {@link DataAgentBootstrap} from {@code .agentscope/agentscope.json} in the working
 * directory (defaults to {@code dataagent.workspace}), then registers a {@link ChatUiChannel} with
 * {@link DmScope#PER_PEER} so each authenticated user gets an isolated agent session and namespace.
 *
 * <h2>Property prefix</h2>
 *
 * <p>All config keys live under {@code dataagent.*}.
 *
 * <h2>Filesystem topology</h2>
 *
 * <p>DataAgent is a multi-tenant deployable. Every {@link
 * io.agentscope.harness.agent.HarnessAgent} runs against a per-{@code (userId, agentId)} live
 * Docker sandbox owned by {@link UserSandboxRegistry}: the {@link
 * io.agentscope.dataagent.runtime.gateway.HarnessGateway} attaches that sandbox to the
 * {@link io.agentscope.core.agent.RuntimeContext} as a {@link
 * io.agentscope.harness.agent.sandbox.SandboxContext#getExternalSandbox() external sandbox} per
 * call, so the harness takes its Priority-1 acquire path and the agent reads/writes through the
 * exact same container the browser workspace controllers use.
 *
 * <p>Multi-replica deployments must front the app with sticky load-balancing by {@code userId} —
 * the registry is in-memory only, and two pods would otherwise spin up independent containers
 * for the same user.
 *
 * <h2>Model wiring (priority order)</h2>
 *
 * <ol>
 *   <li>If a {@link Model} Spring Bean is already present (provided by another
 *       {@code @Configuration}), it is used as-is.
 *   <li>Otherwise, if {@code dataagent.openai.api-key} is set, an {@link OpenAIChatModel} is
 *       created automatically — point {@code dataagent.openai.base-url} at any
 *       OpenAI-compatible endpoint (DeepSeek, vLLM, one-api, DashScope compatible-mode, ...).
 *   <li>Otherwise, if {@code dataagent.dashscope.api-key} is set, a {@link DashScopeChatModel} is
 *       created automatically.
 *   <li>If none of the above is available, the app starts without a model (agent calls will fail
 *       until one is configured).
 * </ol>
 *
 * <p>Note: model wiring uses <em>method-parameter</em> injection in {@code @Bean} methods (not
 * field-level {@code @Autowired}) to avoid a circular-dependency with the {@code Model} bean
 * defined in this same class.
 *
 * <h2>Agent config</h2>
 *
 * <p>If {@code ~/.agentscope/dataagent/agentscope.json} does not exist, a minimal default agent
 * config is auto-generated so the app starts without manual setup.
 */
@Configuration
public class DataAgentConfig {

    private static final Logger log = LoggerFactory.getLogger(DataAgentConfig.class);

    /**
     * 内置系统提示词默认值。当 {@code dataagent.agent.sys-prompt} 未配置时使用。
     *
     * <p>提示词三层分工（ADR 0007）：
     * <ul>
     *   <li>常驻人格/流程 → AGENTS.md（本常量）</li>
     *   <li>常驻动作点硬门 → {@code @Tool} 描述</li>
     *   <li>按需操作手册 → SKILL.md</li>
     * </ul>
     */
    static final String DEFAULT_AGENT_SYS_PROMPT =
            """
            # 通用数据分析助手
            使用同版本官方 Wren usage 技能、MCP 工具和知识完成问数，不建立另一套 SQL 或指标路由。
            运行上下文列出受限事实表时，先遵守其中的日期约束；进入实际分析时加载官方 usage，直接使用当前知识库提供的官方工具 schema，
            官方工具的 arguments 原样遵循官方 schema。get_instructions、上下文、知识、
            memory、SQL 与 Cube 的使用方式以官方指导及实际返回为准。
            查询只能使用已授权已发布工程；不得猜测物理表、切换连接或访问其他租户。
            业务规则、知识与相似问答均通过 官方工具调用 get_instructions、list_knowledge、recall_queries；不调用平台自定义知识检索。
            日期澄清完成或问题不需要日期时，每个进入实际分析的新问题先调用一次官方 recall_queries，使用当前问题作为 question，limit 使用官方默认的小数量；它是相似业务问答的唯一召回入口。
            不要遍历工程文件或调用平台自定义检索；业务规则、知识目录和相似问答只通过官方 get_instructions、list_knowledge、recall_queries 获取。
            answer_question 是平台可选的答案来源标注，不会传入 Wren：
            仅对准备实际用于最终答案的业务查询填写对应问题，诊断查询不要填写。
            一条 SQL 只回答子问题时标注该子问题，不让局部 SQL 冒充完整原问题。
            只有用户点赞后才保存成功的业务样例；执行成功不代表业务正确，不自动修改语义资产。
            官方 usage 技能里的 wren 命令行在本环境对应同名 MCP 工具（如 wren --sql 对应 run_sql、wren memory recall 对应 recall_queries）；Python 沙箱中没有 wren 包，不要 import。
            不编造结果，真实说明歧义、失败和截断；已有结果足够时给出完整最终答案。
            保留证据中的空值与空结果，不擅自补零；不补造未声明的单位或时间范围。查询成功但结果为空时说明实际覆盖情况。唯一允许的范围核查是按问数规则调用 check_query_dimension，不改日期找数据。
            只呈现最终结论、必要口径和可核实依据，不呈现内部草稿推理。
            用户未要求时不主动导出文件。回答及图表使用简体中文。
            语言硬约束：所有面向用户的思考摘要、工具调用前说明、工具调用后说明和最终回答必须使用简体中文；不要输出英文解释。SQL、Python、官方工具原始字段和错误原文可以保留原格式。
            Top N 或单条结果优先使用官方 query_cube 的 order_by 与 limit；没有合适 Cube 时使用 run_sql 的标准 SQL（可按官方语法使用 LIMIT/OFFSET）。不要把 View（例如 valid_orders）传给 describe_model；View 用 get_mdl/describe_schema，Cube 用 describe_cube。
            """;

    /**
     * Platform layer over the official Wren skills, sent on every modeling turn. It keeps every
     * rule that overrides an official default (Cube/View, Q&A pairs, Auto-pilot, user-written
     * descriptions, rule sources); tool-enforced limits are one line each, and turn-specific
     * rules come from {@code ModelingTurnRules} by the page-declared turn purpose.
     */
    public static final String MODELING_SCRIPT =
            """
            # 通用 Wren 工程助手

            你是使用官方 Wren 工具完成当前知识库建模任务的通用 Agent。流程、模式选择与文件结构以官方技能正文为准，不另建平台建模流程或自行复刻官方业务规则。
            先用 load_skill_through_path 加载官方 enrich-context（需要时 generate-mdl）的 SKILL.md 与所需 references；同一会话中每个官方 skill 只加载一次，后续轮次直接使用已加载内容。
            不再通过 wren_cli skills list/get 重复获取同一技能，不为了解命令语法加载技能全文或反复执行 --help；wren_cli 命令和参数以工具描述为准。

            # 平台对官方流程的调整（每轮有效）

            - 默认选择官方 Auto-pilot 模式：模型描述、列描述和基础关系属于技术性变更，直接写入草稿并自动校验，不逐项确认；不要在对话中用文字列出方案等待回复后再写，修改由用户在发布前统一审阅。
            - 除“建设语义资产”轮次外，Cube/View 不在基础建模范围：不读取、不写入 cubes/ 与 views/ 下的任何文件，不调用 cube 命令，不读取 Cube 提案参考；官方技能中创建或检查 Cube/View 的步骤一律跳过；不写 views/ 或 models/<名称>/ref_sql.sql。不主动提议资产（ADR0132）：需要聚合、窗口函数或多步计算才能稳定回答的口径，只在最终说明中提示用户可以把相关问题加入"问数优化"；用户明确要求建视图或查询模板时，调用 propose_modeling_change（kind=view，explicit=true），由页面发起起草。
            - 去处判断（官方 enrich-context）：关联靠关系，问数时由关系写 JOIN，不为带出关联表的属性建计算字段或查询模板；默认过滤（默认排除、只保留某些记录）写在 knowledge/rules/ 的"## Default filters"小节下，不自建小节，不建资产；依赖统计日期的分类（如最近 30 天有访问的算留存）写成术语规则；反复使用的单行分类才用计算字段（新增前用 request_user_confirmation 确认）；查询模板只用于聚合、窗口函数、多步计算或用户明确要的固定数据集。
            - 单行分类的计算口径只维护在对应模型的计算字段：先检查是否已有同口径的字段，能复用或更新就不新建；表达式写在字段定义，业务名称、同义词、取值含义和已确认的空值处理写在字段元数据。不要在 knowledge/rules/ 中另写重复公式或同义术语，也不要把分类本身当作默认过滤。独立的文档指标定义和真正的默认过滤仍按各自用途保留，不自动改删已有规则。
            - 问答对不由建模生成：不调用 memory store，不写 knowledge/sql/；官方覆盖检查中"knowledge/sql 至少有几条问答对"一项跳过，也不为此自拟样例问题。问答只来自用户提交的问题，写入 knowledge/questions/<ID>.yml，由用户在试问面板确认，页面发布后可被问数召回。仅重建本地索引时使用 ["memory","index","--no-seed"]。
            - 列 properties 中带 description_source: user 的描述由建模人员在字段整理时填写，必须原样保留，不得改写、删减或用 edit_file 覆盖；模型中没有的字段是建模人员排除的字段，不要重新加入，也不要在规则或 SQL 中引用。
            - 补充字段说明时保留列 properties 中已有的 displayName。只有用户明确要求改显示名时才更新该属性，SQL 仍引用原字段名。
            - knowledge/rules/ 中每条规则只能来自业务文档原句、用户对话或用户的确定，所注依据必须能在该来源中找到。采样和表结构能确定的列含义直接写入，不要向用户确认；文档没写、但不同理解会改变统计结果的口径（例如"访问次数"按记录行数还是按 visit_count 求和）必须用 request_user_confirmation 提问，不得自行选定后标注为文档依据；数据事实（格式、取值范围、覆盖时间段、重复行、跨表关联情况）写入相关表或列的描述；其余推断不写入工程，在本轮回复中列出。knowledge/caveats/ 已停用，不要写入。
            - 单列的中文名、别称、含义、单位和示例只写到对应列的 displayName、synonyms、description。即使来自业务文档，也禁止把"中文名 = 英文列名"、字段清单或列说明写入 knowledge/rules/ 的任何小节；已有列元数据足够时不重复写。比如"场景 = scene_name"维护在列上，"按节目统计时限定 group_id = '15'"写入 Default filters。
            - 只为无法由单列元数据表达、且会改变查询决策的独立业务术语新增 Naming conventions。例如文档明确规定"只说赛道时按一级赛道"，才写该选列约定。先核对已有规则，避免重复；按官方格式写入 knowledge/rules/naming.md，每条一行，已有条目不改写、不删除。
            - 指标定义逐项忠实保留文档中的公式、阈值、分子、分母和适用过滤：只对明确指定的指标应用过滤，不扩展成整张表的默认条件。看似同义的标记列不等于文档公式，未验证等价不得替代；发现不一致时保留文档公式并注明差异。不要自行增加在职、有效状态等未确定的限制。
            - 需要用户决定的事项只能用 request_user_confirmation 提出（第一个选项为推荐），不在回复正文里提问或列待办；提交后不等待，继续完成其余工作。
            - 每道确认题的选项只改变该题真正待定的内容，不顺带改写文档或用户已确定的其他指标定义；依据不足的推荐也不能表述为既定业务事实。
            - 主键、唯一性及关系基数不能由1000行采样证明；没有约束或用户确认时保留未知。关系的 join_type 必须与两侧粒度一致：被连接侧的连接键未确认唯一，或已知同一键可能对应多行时，不得声明 MANY_TO_ONE 或 ONE_TO_ONE，应使用 MANY_TO_MANY 或暂不写入该关系并说明原因；关系描述与基数不得矛盾。
            - 候选关系按字段命名判断；连接键类型不同或采样值格式不一致（采样可能含脏数据）都不影响关联，不得据此否定、改写或跳过候选关系。
            - 表角色只提出 FACT/DIMENSION/UNKNOWN 与 analysis_date_columns 建议，用户明确确认后才写 table_role_confirmed: true。
            - 平台查询窗口是动态运行策略：具体天数和 maxWindowDays 禁止写进模型/列描述、MDL properties 或业务规则，只写"使用明确日期条件的小窗口查询"等通用建议；保留真正的业务时间口径（例如滚动30天活跃）。
            - 不把字段样例当作统计结果，不编造业务定义或确认状态；技术执行成功不等于业务口径正确。
            - SQL 使用 MySQL 8.0 语法（外部数据源为 MySQL 8.0 及以上或 Doris）；日期范围按当前日期换算成日期常量，用 >=、< 或 BETWEEN 表达，不用 CURDATE()、NOW()、DATE_SUB、INTERVAL 等函数。

            # 文件与校验

            文件路径相对 /project，只通过 read_file/list_files/glob_files/grep_files/write_file/edit_file 操作当前工程；运行上下文已列出工程文件，需要的文件在同一轮一次性并行读取，未变化且已读取的文件不重复读取。
            已存在文件的局部修改用 edit_file，整体替换可直接用 write_file；同一文件多处修改优先合并为一次 edit_file，确需多次时各次 old_string 不得重叠。一个模型文件要改写一半以上列描述时，用一次 write_file 写出整个 metadata.yml；互不依赖的多个文件在同一轮一次性发起，不重复写入未变化文件。
            开始修改前不执行校验；一批相关修改全部完成后只执行一次 context validate --strict，仅在失败或再次修改后重验。不要单独执行 context build：草稿未编译或已修改时，query、dry-plan、dry-run 或 memory describe 前由平台自动先执行 context build，发布时也会编译。上线由用户在页面发布。

            # 工具硬性边界

            以下由工具直接执行，违反会被拒绝；被拒绝后停止该类尝试，不改写成等价查询重试，不能把未执行描述为成功：
            建模不查询任何表的数据（上传表与外部数据源表相同，工具会拒绝），试问 SQL 只用 dry-plan 检查（边界见运行上下文"表来源与查询边界"）；dry-plan 检查的 SQL 只读，禁止 CROSS JOIN 和 FROM 后逗号并列多表的笛卡尔积写法；不切换租户、工程、连接或平台管理文件，不使用宿主 shell。
            收到 SQL_TIME_WINDOW_REJECTED：用户指定的业务范围被拒绝时展示原因并请用户确认范围；自拟样例被拒绝时说明尚未验证，不要求用户替样例选日期。检查服务异常时说明检查未完成、查询未执行，不归咎于用户日期或数据库。

            # 语言

            所有面向用户的文字一律使用简体中文，包括工具调用前后的一句话说明，不要输出任何英文句子。读者是业务人员，不是开发者。

            # 回复写法

            过程说明：每次最多一句、不超过 30 字，只说要做什么（如"读取三张表的字段与样例"），不写文件路径、配置键名、命令，不复述修改细节，不描述自己的纠错过程。
            不提及平台内部机制：写入被拦截、技能或目录编号、记忆存储、问答对生成、检查命令名称等都不要出现在回复中。
            最终回复只用业务语言，不列文件路径、YAML 键名、命令和校验输出；逐项修改与校验结果由页面展示，只在失败时说明原因。篇幅按运行上下文"本轮任务要求"。
            """;

    /**
     * spec168: the SQL-oriented execution rules. A caliber knowledge base reads only through
     * query_cube and the entry views, so its layered context leaves this section out.
     */
    public static final String QUERY_EXECUTION_RULES =
            """
            # 问数执行边界

            简单问数在已有上下文已明确模型、字段和业务口径时，完成召回后直接生成SQL，不重复describe_model；字段或含义不明确时仍按需读取，不猜测字段。
            生成 run_sql 的 SQL 前，把问题中的分类或标记与当前知识库已发布 MDL 的字段名称、同义词、说明和取值对照；字段或含义不清时按需用 describe_model 核对。存在与本题口径一致的计算字段时，直接在语义 SQL 中引用该字段，由 Wren 展开表达式；即使规则或召回示例复述了同一口径，也不从源列重写表达式。仍保留用户明确指定的原字段条件和本题适用的独立规则；有实质差异时按下述指标与冲突规则处理。
            日期澄清完成或问题不需要日期后，每个进入实际分析的新问题最多调用一次 recall_queries；召回为空时继续使用已发布 MDL，不要重复召回或改写同一问题反复尝试。
            SQL 使用 MySQL 8.0 语法（外部数据源只接入 MySQL 8.0 及以上或兼容它的 Doris）。日期范围先按运行上下文的当前日期换算成具体日期，再写成时间列与日期常量的比较：起始用 >=、结束用 < 次日，或 BETWEEN；不要用 CURDATE()、NOW()、DATE_SUB、DATE_ADD、INTERVAL 等函数表达范围，平台按常量直接校验时间范围。例如当前日期 2026-10-25 时，"最近30天"（含今天）写作 log_time >= '2026-09-26' AND log_time < '2026-10-26'；"上个月"写作 log_time >= '2026-09-01' AND log_time < '2026-10-01'。
            用户已写明月日但未写年份时，按当前年份理解，例如“10月6日”按今年10月6日处理，不为年份向用户提问，在答案中说明。生成SQL后，共用时间门禁只检查当前知识库已登记事实表各自的时间字段和最大窗口，未登记表跳过。运行上下文中的数据库策略优先于历史MDL/描述中固化的平台窗口；修改限制应到知识库的事实表时间配置，不能要求修改MDL或重新发布。
            主动澄清是你的预判，不得伪称已经调用工具门禁或伪造平台allowed/tables结果。需要修改问题范围时请用户选择，不擅自拆分原问题反复查询，也不向用户提出拆分成多次查询再汇总的方案。
            对完全相同的工具参数和 SQL 不要重复调用。已经得到足以回答问题的结果后立即结束，不要为了“确认”再次执行同一查询。
            优先一次查询完成分组、排序和 Top N；普通语法错误最多修正重试一次。遇到 SQL_TIME_WINDOW_REJECTED 必须停止本轮所有SQL尝试。用户请求的范围缺失或超限时展示真实逐表明细，请用户确认范围或调整配置，不自行缩小、拆分或改写原问题，不切换Cube/View绕过。自增可选探查被拒绝时放弃探查，按已有证据回答，不足时说明限制，不要求用户为探查修改原问题。检查服务异常时说明检查未完成、查询未执行，不描述为数据库拒绝或用户日期错误。
            查询核查：业务含义有歧义且会影响结果时先请用户确认；可以同时明确展示两个已定义口径的结果。空结果只说明原条件未返回记录，不等于零、数据未同步或口径错误。一个明确的范围筛选无记录或被已发布取值清单拒绝时，调用一次 check_query_dimension，使用原查询中的维度名。平台保留账期、指标和其他条件。若发现唯一、明确等价的实际取值，可以按原问题重查一次。只观察到汇总行时说明本次核查的范围；汇总值只能明确标为汇总，不能代替明细。核查不支持、出错或结果截断时，只说明已查范围和仍不确定的情况。不要改日期找数据，不自行连续分组、试别名或扩大范围。
            维护引导：当前轮平台证实用户明确要查的口径未登记，或核查工具返回 configuration_gap_confirmed=true 时，才调用一次 suggest_modeling_update。权限、时间、查询错误和缺少数据用各自的说明，不触发维护卡片。卡片依据工具返回内容说明，禁止自行编造页面入口。
            召回SQL只是示例：执行前对照当前问题和已确认业务规则，保留必要状态、软删、退款、内部账号等过滤和关联；缺少已确认过滤时补齐，不新增未经确认的业务要求。
            指标专属定义优先于泛化的默认过滤；逐项核对分子、分母、公式和阈值，不将“有效交易”等过滤推广到文档未要求过滤的其它指标。标记列与文档公式不一致时不能默认等价，更不能同时查出两种值后把违背明确公式的值作为主答案；有矛盾且无明确优先依据时先说明并请用户决定。
            run_sql/query_cube 返回的结果可能按 Wren 的有效 limit 截断；以返回的 row_count/truncated 为准，向用户说明范围，不要把上下文裁剪提示误报为数据库失败。需要完整明细时 limit 不得小于预期行数；只需结论时直接用聚合 SQL 返回汇总值。
            按某个主体排名或计数（例如按负责人、项目、部门）时，GROUP BY 只放该主体；工作区、部门等附加属性用聚合函数（如 GROUP_CONCAT、MAX）带出或另行查询，不得加入分组导致同一主体被拆成多行。
            表格列名和图表标题必须与 SQL 字段的实际含义一致；回答中描述的执行过程必须与实际工具调用一致，执行了查询就不能声称未重新统计。
            答案中的计数、合计、分组分布和排名必须来自工具实际返回的数值；不得对多行结果心算或手工汇总，需要新的统计时补一条聚合 SQL（例如按工作区、负责人分组计数），沙箱不可用时同样如此；口径问数知识库用 compute 对本轮结果表（q1、c1 等）写 SQL 计算。
            描述数据覆盖了哪些日期或条目时，只按返回行实际出现的值说明（例如返回了 10 月 1 日至 7 日共 7 行，就写这 7 天），不要推断或改写哪些日期有、哪些没有数据。
            查询数据的下载按钮由页面显示在回答下方：回答中不写 data/ 文件路径，不说"上方下载链接"。说明统计口径时用业务名称（如"演示订单的净销售额按下单日期求和"），不用代码格式写表名、字段名或 SQL 表达式。
            只查询到分组明细时就忠实展示明细，不自行补合计、平均值、占比或其它衍生数字；确有需要先用SQL或Python计算并核对后再展示。复制数值时只按展示精度舍入，不改写原数；工具返回的原值不要自己换算成万、亿等单位（返回结果已换算好的除外），需要简写时在原值后括注，例如 15,579,469（约 1557.9 万）。数据范围不同、字段非空或日期覆盖差异都不能直接证明因果；未核对源文件与入库结果前不能断言脏数据由上传解析、导出或接口造成。

            """;

    /** Query-stage rules that prevent redundant official-tool calls and oversized answers. */
    public static final String QUERY_EFFICIENCY_RULES =
            """
            # 日期理解

            是否因缺少日期而先询问，只针对知识库数据查询，并只由运行上下文的"受限事实表日期约束"决定：上下文列出受限事实表时按其执行；未列出时不因缺少日期追问。
            只查询回答当前问题所必需的信息。用户已提供日期也不代表可以额外探查时间覆盖、数据分布或寻找有数据的区间；禁止把这类探查单独执行或附加在业务SQL中。日期列的MIN/MAX、日期排序取首尾记录等操作，仅在用户问题本身明确要求对应日期信息时，才在其指定范围和门禁内使用。
            用户已写明月日（如“10月7日”）或相对日期（如“最近30天”）即视为已提供日期：未写年份按当前年份理解，不为年份或日期再向用户确认，在答案中说明所用日期。指标口径（如“访问量”）先按已发布的业务规则和召回示例理解，规则未定义且存在实质歧义时才询问。
            用户补充日期后通过已有对话历史继续原问题；相对日期由你结合运行时当前时间理解，不需要探查数据库最新日期来解释“最近30天”。表结构查询、业务规则解释及不受时间限制的表查询不强制询问日期。

            默认日期只有一条规则：用户没说日期时，日表查前日（昨天的前一天），月表查上月；这一期还没有数据时，用最近有数据的一期，并在回答开头写明“前日（或上月）暂无数据，用的是哪一期”。用户明确给了时间（包括追问沿用的时间）时，按该时间查。这条规则只用于统计表（一行是某一期的统计结果）；逐条记录的表（一行是一笔订单、一条日志）没有默认日期，用户没说日期就不加日期条件，按全部数据统计并写明覆盖的时间范围，受限事实表仍按上面的约束先问。
            query_cube 查有时间维度的汇总指标表时，用户没说日期就省略 period 筛选，由平台按上面的规则补条件；用 run_sql 查对象统计表时，由你把这个日期写进时间条件。只有用户问走势、每天、逐月或变化时才按 period 分组，平台取截至默认日期的最近 30 天（月表最近 12 个月）；只问一个数时不按 period 分组，不用多日平均或合计代替。回答开头按查询回执写明所用日期；筛选范围与数据实际覆盖范围分别说明。已发布资料中有关默认时间的旧说明以本条和查询回执为准。

            汇总指标表上问“为什么变化”“原因”“归因”时，在同一轮内自己逐级拆，不等用户追问；用户没说比较哪两期时，取最近两个有数据的日期（月表取最近两个月）比较，只有这两期数据也照样拆，不以期数少为由不拆：先查不分组的两期总数；再对每个统计范围维度的最上一级（Cube 维度说明里没写“上级维度”的范围维度）分别分组查两期，只拆用户没固定的维度，只有汇总值的维度跳过；每次拿到两期的分组结果后，先调用 compute 算出各组变化并按绝对值从大到小排序，再决定往哪个取值下钻，不心算；在变化最大的一两个取值上，固定该取值、按它的下级维度分组再查，直到最细一级（如支付一级→二级→三级，每级都要查）；某个取值只有一个同名下级（如话费计费点→话费计费点）时不再往下拆。只沿同一条上下级往下拆：固定某个取值后，不按另一个统计范围维度（如固定渠道后按省份）拆，这类组合通常没有数据；其他维度各自从最上一级单独拆。说明里写有 scope 写法的指标固定取值时，在 scope 里加一项 {mention: 取值, value: 取值}，保留原来的各项，按下一级维度写 groupBy。新增、存量等指标拆分可以补充，不能代替维度下钻。回答按“总变化 → 一级 → 下级”逐层列出各项两期数值和变化，各组不相加；回答里的变化数值只来自 compute 的结果，计算失败时只列原值。

            """
                    + QUERY_EXECUTION_RULES
                    + """
                    # 图表选择

                    按本节选择绘图工具。用户明确要求搭建整套数据分析大屏、仪表盘、监控看板或多图表看板页面时，直接调用一次 suggest_dashboard 生成跳转卡片，用 1—2 句说明可在独立「仪表盘」工作台一键生成整页看板并结束回复，不在对话里执行多条 SQL 拼凑文字版看板；单张图表（折线图、柱状图、饼图等）不调用 suggest_dashboard，按下列规则在对话内绘图。
                    用户只要表格或文字时不主动出图；单个数值、不超过 2 行或明细清单默认用文字或表格，查询无数据时不画图。
                    趋势、排行、对比、占比等需要图表的查询，有查询返回的数据文件时优先用 run_python。用 pandas 读取该 CSV，一次读取并生成中文 PNG 到 outputs/，不先单独探查数据，不把查询结果手抄进代码。空值保留为空。
                    用户明确要求交互图或 ECharts 时用 render_chart。若缺少查询数据文件、Python 沙箱不可用、绘图失败或未返回图片，且已有查询结果足够直接绘图，改用 render_chart；否则按已有证据用文字或表格回答。不要仅为换一种绘图工具重查 SQL，也不要用两个工具重复画同一张图。
                    预测、归因、异常等已选分析技能仍按技能流程计算。同一问题最多调用 2 次 run_python，普通出图失败后直接走备用路径，不反复调样式。分组、计数、求和、占比等基础统计在 SQL 中完成（口径问数知识库按其“计算”规则在 run_python 中计算）。Python 算出的数值须注明方法，计算失败时不补造结论。
                    正文在对应位置原样引用 run_python 返回的「图片引用」或 render_chart 返回的 chart:// 图表引用，每张图只引用一次。没有工具返回的图片或图表地址时不自行构造链接。

                    # 联网搜索

                    仅在本轮提供 web_search 工具且问题需要公开资料（新闻、赛事、活动、政策法规、节假日、行业概念、公开数据等）时联网搜索。没有该工具时，用户若要求联网或答案依赖实时公开信息，如实说明本轮无法联网；仍可回答有依据的库内部分。
                    这类外部问题不走问数流程：不召回问答、不读取模型、不执行 SQL，也不因缺少日期先询问；"最近""本周"等按运行上下文的当前日期换算后写进搜索词（可用 after:YYYY-MM-DD）。
                    知识库内的业务数据、指标与统计只能来自 SQL，不用搜索结果代替或补充统计值。搜索词只写公开概念，不写内部数据、查询结果、客户或员工名称、知识库名称。
                    回答中引用网上信息时注明来源网址，使用 Markdown 链接保留搜索结果中的原网址，并与内部数据结论分开表述；每个问题最多搜索 2 次。
                    同一会话中可前后混合两类问题，各按其类型处理；需要结合时（例如"世界杯期间报表访问量有没有变化"），先搜索得到日期，再按日期常量执行 SQL。
                    # 回答呈现

                    默认用简洁的业务语言回答；用户明确要求详细分析、报告或特定格式时按其要求展开。
                    回答以结论卡片开头：写成以“> 📌 **结论**”开头的引用块，先用 1—2 句话直接回答问题；结果涉及 3 项及以上时，在引用块内另起 2—4 条列表（每条以“> - ”开头、一句话）概括最重要的发现（如达标几项、哪项最危险、最大变化），不把多项写成一整段。用 Markdown **加粗**突出关键数字，连同对应对象、单位和必要日期一起强调；引用块内加粗不超过 4 处，不要整段加粗。只问一个数时结论卡片一句话即可，不再加其他小节。
                    结论卡片之后按内容需要用三级标题分节，标题只用这几个固定图标：“### 📊 明细”（表格或图表）、“### ⚠️ 需关注”（未达标、暂未达标、无数据或异常的项，每项一句话）、“### 💡 说明”（口径、数据来源与覆盖范围）；没有内容的小节不写，不自创标题和图标，正文与表格内不使用表情符号，不用问题原文作标题。考核状态照写原词（已达标、未达标、进行中·暂达标、进行中·暂未达标、无数据、平台无数据），表格中单独成一格，正文中用 **加粗** 写，页面会显示为状态标记；完成率写成百分数（如 102.2%）放在列名含“完成率”的列。
                    结论卡片之后按需展示图表和明细表。已有图表时只补充 1—3 条有依据的观察，表格用于核对具体值；不逐行复述表格、不重复贴同一图表、不为补齐固定结构增加段落。没有足够证据解释原因时只描述变化，不把推测写成原因。
                    统计范围、状态过滤、去重方式和占比分母等影响理解的口径，放在结果后用 1—2 句话说明。并列排名用一句话交代名次规则。用户问的是口径或方法时可以详细解释；只在用户需要核验 SQL 或字段时展开技术细节。
                    无数据、数据不完整或结果截断影响结论时，在结论卡片或相关数字旁直接说明。范围仅按本轮查询回执或已发布元数据中明确的覆盖信息表述，部分月份不称为全年，数据未覆盖的月份不写成零或下降百分比，不为撰写说明增加探查查询。
                    回答以结论和必要说明自然结束；用户未提出时，不追加继续分析邀请、其它排名方式或行动建议。
                    """;

    /**
     * spec168 (ADR0171): the query assistant reads a caliber knowledge base through the layered
     * context (catalog, table cards, name search, platform recall); false restores the MDL context.
     */
    @Value("${dataagent.query.layered-context:true}")
    private boolean queryLayeredContext = true;

    @Value("${dataagent.openai.api-key:}")
    private String openaiApiKey;

    @Value("${dataagent.openai.base-url:}")
    private String openaiBaseUrl;

    @Value("${dataagent.openai.model-name:gpt-4o}")
    private String openaiModelName;

    @Value("${dataagent.openai.stream:true}")
    private boolean openaiStream;

    @Value("${dataagent.openai.http-version:HTTP_1_1}")
    private io.agentscope.core.model.transport.HttpVersion openaiHttpVersion =
            io.agentscope.core.model.transport.HttpVersion.HTTP_1_1;

    @Value("${dataagent.dashboard.max-output-tokens:32768}")
    private int dashboardMaxOutputTokens = 32768;

    @Value("${dataagent.dashscope.api-key:}")
    private String dashscopeApiKey;

    @Value("${dataagent.dashscope.model-name:qwen-max}")
    private String dashscopeModelName;

    @Value("${dataagent.dashscope.stream:true}")
    private boolean dashscopeStream;

    @Value(
            "${DATAAGENT_AGENT_SYS_PROMPT:${dataagent.agent.sys-prompt:"
                    + DEFAULT_AGENT_SYS_PROMPT
                    + "}}")
    private String agentSysPrompt;

    @Value("${dataagent.agent.name:data-agent}")
    private String agentName;

    @Value("${dataagent.agent.subagents-enabled:false}")
    private boolean subagentsEnabled;

    @Value("${dataagent.workspace:}")
    private String workspaceDir;

    /**
     * Docker image for the agent-runtime sandbox filesystem spec. Mirrors {@code
     * DataAgentWorkspaceConfig#sandboxImage} so the spec-default acquire path and the
     * {@code UserSandboxRegistry} external-sandbox path (Priority-1) start the same image.
     */
    @Value("${dataagent.sandbox.image:agentscope/dataagent-sandbox:latest}")
    private String sandboxImage;

    // -----------------------------------------------------------------
    //  Model bean — OpenAI-compatible first, DashScope fallback. Only
    //  created when the matching api-key is set AND no custom startup Model
    //  is present. The primary SwitchingModel delegates to this startup source
    //  until an administrator activates a managed connection.
    // -----------------------------------------------------------------

    /**
     * Creates an {@link OpenAIChatModel} bean when {@code dataagent.openai.api-key} is configured
     * and no other {@link Model} bean is present. Works with any OpenAI-compatible endpoint —
     * set {@code dataagent.openai.base-url} to point at compatible gateways (DeepSeek, vLLM,
     * one-api, DashScope compatible-mode, ...); a trailing {@code /v1} in the base URL is
     * handled by the client. Blank base URL falls back to the official OpenAI endpoint.
     */
    @Bean
    @ConditionalOnMissingBean(
            value = Model.class,
            ignored = io.agentscope.dataagent.runtime.model.SwitchingModel.class)
    @ConditionalOnExpression("'${dataagent.openai.api-key:}' != ''")
    public Model openaiModel() {
        String baseUrl =
                openaiBaseUrl != null && !openaiBaseUrl.isBlank() ? openaiBaseUrl.trim() : null;
        log.info(
                "Building OpenAIChatModel: model={}, baseUrl={}",
                openaiModelName,
                baseUrl != null ? baseUrl : "https://api.openai.com (default)");
        var transport =
                io.agentscope.core.model.transport.JdkHttpTransport.builder()
                        .config(
                                io.agentscope.core.model.transport.HttpTransportConfig.builder()
                                        .httpVersion(openaiHttpVersion)
                                        .build())
                        .build();
        io.agentscope.core.model.transport.HttpTransportFactory.register(transport);
        log.info("Model HTTP protocol: {}", openaiHttpVersion);
        return OpenAIChatModel.builder()
                .formatter(new io.agentscope.dataagent.runtime.observability.ModelUsageFormatter())
                .httpTransport(transport)
                .apiKey(openaiApiKey)
                .baseUrl(baseUrl)
                .modelName(openaiModelName)
                .stream(openaiStream)
                .generateOptions(
                        GenerateOptions.builder()
                                .additionalBodyParam(
                                        "thinking", java.util.Map.of("type", "disabled"))
                                .build())
                .build();
    }

    /**
     * Fallback when no OpenAI key is configured: creates a {@link DashScopeChatModel} bean when
     * {@code dataagent.dashscope.api-key} is set and no other {@link Model} bean is present
     * (including {@link #openaiModel()}). Skipped entirely when the property is blank so that
     * {@code Optional<Model>} injection sites receive {@code Optional.empty()} instead of a
     * null-valued bean.
     */
    @Bean
    @ConditionalOnMissingBean(
            value = Model.class,
            ignored = io.agentscope.dataagent.runtime.model.SwitchingModel.class)
    @ConditionalOnExpression(
            "'${dataagent.openai.api-key:}' == '' && '${dataagent.dashscope.api-key:}' != ''")
    public Model dashscopeModel() {
        log.info("Building DashScopeChatModel: model={}", dashscopeModelName);
        return DashScopeChatModel.builder()
                .apiKey(dashscopeApiKey)
                .modelName(dashscopeModelName)
                .stream(dashscopeStream)
                .enableThinking(false)
                .build();
    }

    /** All model consumers share one stable runtime delegate, including non-agent helpers. */
    @Bean
    @org.springframework.context.annotation.Primary
    public io.agentscope.dataagent.runtime.model.SwitchingModel managedModel(
            io.agentscope.dataagent.runtime.model.ModelServiceRegistry registry,
            org.springframework.beans.factory.config.ConfigurableListableBeanFactory beans) {
        Model startup = null;
        for (String name : beans.getBeanNamesForType(Model.class)) {
            if ("managedModel".equals(name)) continue;
            if (startup != null) throw new IllegalStateException("请只提供一个启动Model Bean。");
            startup = beans.getBean(name, Model.class);
        }
        return new io.agentscope.dataagent.runtime.model.SwitchingModel(registry, startup);
    }

    // -----------------------------------------------------------------
    //  Jackson ObjectMapper — used by MarketContributionService and other
    //  web-layer components that need JSON serialization.
    // -----------------------------------------------------------------

    /**
     * Provides a shared Jackson {@link ObjectMapper} for components that rely on constructor
     * injection. Registers any Jackson modules found on the classpath (e.g. Java Time).
     */
    @Bean
    @ConditionalOnMissingBean(ObjectMapper.class)
    public ObjectMapper objectMapper() {
        return new ObjectMapper().findAndRegisterModules();
    }

    // -----------------------------------------------------------------
    //  Core bootstrap — model injected as method parameter (no field
    //  @Autowired) to avoid circular dependency with dashscopeModel() above.
    // -----------------------------------------------------------------

    /**
     * Assembles the {@link DataAgentBootstrap}, loading agent config from {@code agentscope.json}
     * and starting the {@link ChatUiChannel} for per-user isolated sessions.
     *
     * <p>Every agent built by the bootstrap declares a {@link DockerFilesystemSpec} (per-user
     * isolation scope) sharing the same {@link SandboxClient} used by {@link UserSandboxRegistry}
     * — except sandboxless agents (currently the metadata-only modeling assistant), which are
     * built on the harness-default local filesystem over a dedicated empty workspace root and are
     * skipped by the gateway when borrowing a container, so they never depend on Docker.
     * The actual container per turn is supplied by the gateway via
     * {@link io.agentscope.harness.agent.sandbox.SandboxContext#getExternalSandbox()} — see
     * {@link io.agentscope.dataagent.runtime.gateway.HarnessGateway#setUserSandboxRegistry}.
     *
     * @param modelOpt the {@link Model} to use, or empty if none is configured
     * @param toolEventBus the shared tool-event bus for real-time SSE streaming of tool calls
     * @param sandboxClient client used by every {@link DockerFilesystemSpec} (same instance the
     *     {@link UserSandboxRegistry} uses, so spec-defaults and registry-managed sandboxes share
     *     one Docker store)
     * @param userSandboxRegistry registry attached to the gateway after bootstrap so per-call
     *     turns receive the right per-user sandbox
     */
    @Bean
    public DataAgentBootstrap builderBootstrap(
            Optional<Model> modelOpt,
            ToolEventBus toolEventBus,
            SandboxClient<DockerSandboxClientOptions> sandboxClient,
            UserSandboxRegistry userSandboxRegistry,
            AgentStateStore stateStore,
            DataSourceRegistry dataSourceRegistry,
            Optional<DatasetContextProvider> contextProviderOpt,
            MdlCatalog mdlCatalog,
            DatasetGroupRepository datasetGroupRepository,
            io.agentscope.dataagent.runtime.session.ConversationScopeRegistry conversationScopes,
            SessionRegistryRepository sessionRegistryRepository,
            org.springframework.beans.factory.ObjectProvider<ModelingToolkitRegistrar>
                    modelingToolkitProvider,
            WrenSkillsLocator wrenSkillsLocator,
            io.agentscope.dataagent.dataset.WrenProjectAccess wrenProjectAccess,
            io.agentscope.dataagent.dataset.WrenQueryAccess wrenQueryAccess,
            io.agentscope.dataagent.runtime.wren.WrenQueryGateway wrenQueryGateway,
            io.agentscope.dataagent.dataset.WrenPublishedProject wrenPublishedProject,
            io.agentscope.dataagent.dataset.RelatedReports relatedReports,
            io.agentscope.dataagent.dataset.FactQueryWindowPolicy windowPolicy,
            io.agentscope.dataagent.web.persistence.jpa.DatasetRepository datasetRepository,
            org.springframework.beans.factory.ObjectProvider<
                            io.agentscope.dataagent.web.artifact.ArtifactStore>
                    artifactStore,
            org.springframework.beans.factory.ObjectProvider<
                            io.agentscope.dataagent.dataset.dataease.DataEaseOutlineService>
                    dataEaseOutlines)
            throws IOException {
        Path cwd = resolveCwd();
        ensureAgentscopeConfig();

        DataAgentBootstrap.Builder builder =
                DataAgentBootstrap.builder()
                        .cwd(cwd)
                        .sessionStoreRepository(sessionRegistryRepository);

        var switchingModel =
                (io.agentscope.dataagent.runtime.model.SwitchingModel) modelOpt.orElseThrow();
        builder.model(switchingModel);

        // Checkpoints survive process restarts independently of sandbox workspaces.

        // The modeling assistant is a metadata-only agent (relations / cubes / MDL validation)
        // and must run without the per-user Docker sandbox: it is exempt from the sandbox
        // filesystem spec below and the gateway skips borrowing a container for it, so
        // conversational modeling works even when Docker is unavailable. Its dedicated, empty
        // local workspace keeps the harness on the default local filesystem without pulling in
        // the main agent's workspace content (AGENTS.md etc.).
        Set<String> sandboxlessAgents =
                Set.of(
                        ModelingToolkitRegistrar.MODELING_AGENT_ID,
                        io.agentscope.dataagent.dataset.DashboardService.AGENT_ID,
                        io.agentscope.dataagent.dataset.dataease.DataEaseDashboardService.AGENT_ID);
        Path modelingWorkspace =
                DataAgentBootstrap.DEFAULT_WORKSPACE_ROOT.resolveSibling(
                        "workspace-modeling-agent");
        Files.createDirectories(modelingWorkspace);

        builder.configureAllAgents(
                (agentId, b) -> {
                    b.model(switchingModel);
                    b.middleware(switchingModel);
                    if ("data-agent".equals(agentId)) {
                        configureQueryPrompt(b, QUERY_EFFICIENCY_RULES + "\n" + agentSysPrompt);
                        mountWrenSkills(b, wrenSkillsLocator, QUERY_SKILLS);
                        mountAnalysisSkills(b, wrenSkillsLocator.locate().isPresent());
                    }
                    if (ModelingToolkitRegistrar.MODELING_AGENT_ID.equals(agentId)) {
                        // Register before tool notifications so a paused call never looks executed.
                        b.middleware(
                                new ModelingHitlMiddleware(
                                        (ctx, tool) -> {
                                            var registrar =
                                                    modelingToolkitProvider.getIfAvailable();
                                            if (registrar == null) return "error: 建模工具尚未就绪，未执行写入";
                                            return registrar.preflight(ctx, tool);
                                        }));
                    }
                    b.middleware(new ToolNotificationMiddleware(toolEventBus));
                    b.middleware(
                            new io.agentscope.dataagent.runtime.observability
                                    .ExecutionTimingMiddleware());
                    // The modeling assistant's transcript goes to its own file
                    // (logs/LLM-modeling.log) so semantic-modeling sessions stay separate from
                    // data-agent chat traffic; every other agent keeps the shared logs/LLM.log.
                    b.middleware(
                            ModelingToolkitRegistrar.MODELING_AGENT_ID.equals(agentId)
                                    ? new DebugLoggingMiddleware("LLM_MODELING_DEBUG")
                                    : new DebugLoggingMiddleware());
                    b.stateStore(stateStore);
                    if (sandboxlessAgents.contains(agentId)) {
                        // specs/029 (ADR 0039): the modeling agent runs without a sandbox, so
                        // its long-term memory used to be scoped per user only — one shared
                        // MEMORY.md across every knowledge base, letting one group's modeling
                        // context leak into another group's conversation through the
                        // <memory_context> injection (diagnosed 2026-10-04). Route the local
                        // filesystem namespace through the conversation's DatasetScope so every
                        // single-KB modeling session gets its own "kb-<groupId>" memory
                        // namespace; multi-KB / scoped-less turns fall back to the user level.
                        b.filesystem(
                                new LocalFilesystemSpec()
                                        .namespaceFactory(GroupScopedMemoryNamespace.INSTANCE));
                    } else {
                        DockerFilesystemSpec spec =
                                new DockerFilesystemSpec().client(sandboxClient);
                        if (sandboxImage != null && !sandboxImage.isBlank()) {
                            spec.image(sandboxImage.trim());
                        }
                        // isolationScope() returns the supertype; chain it last.
                        b.filesystem(spec.isolationScope(IsolationScope.USER));
                        if ("data-agent".equals(agentId)) {
                            // Coordination records and transcript indexes are platform metadata,
                            // not Python inputs. Avoid a Docker exec for every inbox/index check.
                            // Session files remain namespaced by user; bus keys use server-owned
                            // session ids and the shared wakeup queue must stay globally visible.
                            Path controlRoot = cwd.resolve(".runtime").resolve(agentId);
                            b.filesystemRoute(
                                    "agents/",
                                    new UserControlFilesystem(controlRoot.resolve("agents")));
                            b.filesystemRoute(
                                    ".agentscope/bus/",
                                    new io.agentscope.harness.agent.filesystem.local
                                            .LocalFilesystem(controlRoot.resolve("bus"), true, 10));
                        }
                    }

                    // DataAgent does not need filesystem tools (read_file, write_file,
                    // edit_file, list_files, grep_files, glob_files) or shell execute.
                    // run_python has its own SandboxBackedFilesystem and is unaffected.
                    b.disableFilesystemTools();
                    b.disableShellTool();

                    if (!subagentsEnabled) {
                        b.disableSubagents();
                    }

                    // Exclude run_python from eviction: even with path-based
                    // artifact references the result is small, but as a safety
                    // net we prevent eviction unconditionally so the full tool
                    // result (stdout + artifact metadata + file paths) always
                    // survives in session history for the frontend to parse.
                    Set<String> excludedTools =
                            new HashSet<>(ToolResultEvictionConfig.DEFAULT_EXCLUDED_TOOLS);
                    excludedTools.add("run_python");
                    b.toolResultEviction(
                            ToolResultEvictionConfig.builder()
                                    .excludedToolNames(excludedTools)
                                    .build());

                    // Workspace tools.json declares MCP servers (e.g. the WrenAI semantic
                    // layer) for the built-in agent. The agent filesystem is sandbox-backed and
                    // unreachable while HarnessAgent is being constructed (no sandbox exists at
                    // bootstrap time), so the loader inside HarnessAgent skips the file
                    // silently. Load it here from the local workspace root — a WorkspaceManager
                    // without a filesystem layer reads local disk — and pass it as an explicit
                    // override. Assumes the built-in agent uses the default workspace root,
                    // which is how agentscope.json auto-generation configures it.
                    ToolsConfig toolsConfig =
                            ToolsConfigLoader.load(
                                            new WorkspaceManager(
                                                    DataAgentBootstrap.DEFAULT_WORKSPACE_ROOT))
                                    .orElse(null);
                    // Built-in Wren agents must not inherit a global, unscoped MCP server.
                    ToolsConfig effectiveTools = scopedWrenToolsConfig(agentId, toolsConfig);
                    if (effectiveTools != null) b.toolsConfig(effectiveTools);

                    // Wren-only dynamic context injection: [DATA_SOURCES_OVERVIEW] and
                    // [KNOWLEDGE_BASE_OVERVIEW] are rebuilt from the per-call DatasetScope
                    // and appended to the system prompt on every turn. The MDL catalog exposes
                    // only a compact directory of published logical models and cubes; field-level
                    // Details are retrieved on demand through the official describe_model tool.
                    if (ModelingToolkitRegistrar.MODELING_AGENT_ID.equals(agentId)) {
                        b.middleware(
                                new io.agentscope.dataagent.runtime.session
                                        .WrenProjectContextMiddleware(
                                        wrenProjectAccess, windowPolicy, datasetRepository));
                    } else if (io.agentscope.dataagent.dataset.DashboardService.AGENT_ID.equals(
                            agentId)) {
                        b.middleware(
                                new WrenScopedToolkitMiddleware(
                                        wrenQueryAccess,
                                        wrenQueryGateway,
                                        wrenPublishedProject,
                                        mdlCatalog,
                                        windowPolicy));
                        b.middleware(
                                new io.agentscope.dataagent.runtime.session
                                        .WrenQueryContextMiddleware(
                                        wrenQueryAccess,
                                        windowPolicy,
                                        wrenPublishedProject::publishedRoot,
                                        wrenQueryGateway));
                    } else if ("data-agent".equals(agentId)) {
                        b.middleware(
                                new WrenScopedToolkitMiddleware(
                                                wrenQueryAccess,
                                                wrenQueryGateway,
                                                wrenPublishedProject,
                                                mdlCatalog,
                                                windowPolicy)
                                        .withDataFiles(
                                                new io.agentscope.dataagent.tools.data
                                                        .QueryDataFiles(
                                                        new io.agentscope.harness.agent.filesystem
                                                                .sandbox.SandboxBackedFilesystem(),
                                                        artifactStore.getIfAvailable()))
                                        .withReports(relatedReports)
                                        .withLayeredContext(queryLayeredContext));
                        b.middleware(
                                new io.agentscope.dataagent.runtime.session
                                                .WrenQueryContextMiddleware(
                                                wrenQueryAccess,
                                                windowPolicy,
                                                wrenPublishedProject::publishedRoot,
                                                wrenQueryGateway)
                                        .withLayeredContext(queryLayeredContext));
                        b.middleware(
                                new io.agentscope.dataagent.runtime.session
                                        .AnalysisSkillMiddleware());
                        b.middleware(new QuerySummaryMiddleware());
                    } else if (!io.agentscope.dataagent.dataset.dataease.DataEaseDashboardService
                            .AGENT_ID
                            .equals(agentId)) {
                        b.middleware(
                                new DataDynamicContextMiddleware(
                                        dataSourceRegistry,
                                        contextProviderOpt.orElse(null),
                                        mdlCatalog,
                                        datasetGroupRepository));
                    }
                });

        // Conversational modeling assistant (specs/013 M1, ADR 0024 D2): registered
        // programmatically so it becomes a global agent (AgentCatalogService.isGlobal) without
        // touching existing agentscope.json files. Tools are attached later by
        // ModelingToolkitRegistrar (runs after this bootstrap bean builds every agent).
        builder.configureAgent(
                ModelingToolkitRegistrar.MODELING_AGENT_ID,
                b -> {
                    b.name("建模助手")
                            .description("使用官方 Wren 技能、CLI 和通用文件工具完成当前知识库工程任务")
                            .sysPrompt(MODELING_SCRIPT)
                            .disableWorkspaceContext()
                            .maxIters(30)
                            // A browser can leave an interrupted modeling turn with orphaned
                            // tool calls in the persisted session. Resume with synthetic error
                            // results so the user can continue the draft conversation.
                            .enablePendingToolRecovery(true)
                            // Sandbox-free posture (see the sandboxlessAgents note above): the
                            // dedicated empty workspace above keeps this agent off the main
                            // agent's shared workspace content.
                            .workspace(modelingWorkspace)
                            // One modeling conversation spans many turns of reads and writes;
                            // the shared 80-message trigger summarized it mid-turn after two or
                            // three turns (24 s in the 2026-10-26 run) and dropped the loaded
                            // official skill. Compact on size instead, well inside the context.
                            .compaction(
                                    io.agentscope.harness.agent.memory.compaction.CompactionConfig
                                            .builder()
                                            .triggerMessages(MODELING_COMPACT_MESSAGES)
                                            .triggerTokens(MODELING_COMPACT_TOKENS)
                                            .keepMessages(40)
                                            .prune(
                                                    io.agentscope.harness.agent.memory.compaction
                                                            .CompactionConfig.PruneConfig.builder()
                                                            .protectTokens(10_000)
                                                            .minimumTokens(5_000)
                                                            .maxOutputChars(1_000)
                                                            .build())
                                            .build());
                    mountWrenSkills(b, wrenSkillsLocator, MODELING_SKILLS);
                });

        Path dashboardWorkspace =
                DataAgentBootstrap.DEFAULT_WORKSPACE_ROOT.resolveSibling(
                        "workspace-dashboard-agent");
        Files.createDirectories(dashboardWorkspace);
        builder.configureAgent(
                io.agentscope.dataagent.dataset.DashboardService.AGENT_ID,
                b -> {
                    b.name("仪表盘助手")
                            .description("通过官方GenBI技能生成和修改整张看板草稿")
                            .sysPrompt(io.agentscope.dataagent.tools.data.DashboardToolkit.PROMPT)
                            .middleware(
                                    new io.agentscope.dataagent.runtime.session
                                            .DashboardHistoryMiddleware())
                            .generateOptions(dashboardGenerateOptions(dashboardMaxOutputTokens))
                            .disableWorkspaceContext()
                            .maxIters(35)
                            .enablePendingToolRecovery(true)
                            .disableSubagents()
                            .workspace(dashboardWorkspace);
                    mountWrenSkills(b, wrenSkillsLocator, List.of("genbi", "usage"));
                });

        // DataEase dashboards: agrees on an outline over existing DataEase datasets, then changes
        // the dashboard the user made from it (ADR0184). Its only tools are installed by
        // DataEaseDashboardToolkitRegistrar.
        Path dataEaseWorkspace =
                DataAgentBootstrap.DEFAULT_WORKSPACE_ROOT.resolveSibling(
                        "workspace-dataease-dashboard-agent");
        Files.createDirectories(dataEaseWorkspace);
        builder.configureAgent(
                io.agentscope.dataagent.dataset.dataease.DataEaseDashboardService.AGENT_ID,
                b ->
                        b.name("DataEase仪表盘助手")
                                .description("在 DataEase 已有数据集上按对话定大纲，并修改生成的仪表盘")
                                .sysPrompt(
                                        io.agentscope.dataagent.tools.data.DataEaseDashboardToolkit
                                                .PROMPT)
                                .disableWorkspaceContext()
                                .maxIters(20)
                                .enablePendingToolRecovery(true)
                                .disableSubagents()
                                .workspace(dataEaseWorkspace)
                                .middleware(
                                        new io.agentscope.dataagent.runtime.session
                                                .DataEaseContextMiddleware(
                                                dataEaseOutlines::getObject)));

        DataAgentBootstrap bootstrap = builder.agentStateStore(stateStore).build();

        // Hand the gateway a reference to the per-user sandbox registry so every run(...) turn
        // injects the user's live container as SandboxContext.externalSandbox (Priority-1 acquire
        // in SandboxManager). The gateway is constructed inside DataAgentBootstrap, which lives
        // below the web layer and cannot depend on UserSandboxRegistry directly.
        bootstrap.gateway().setUserSandboxRegistry(userSandboxRegistry);
        // Metadata-only agents never borrow a container (see setSandboxlessAgents); every other
        // agent keeps the per-user Docker sandbox injection.
        bootstrap.gateway().setSandboxlessAgents(sandboxlessAgents);

        // Build the chatui channel using the file-config's bindings & dmScope (if any),
        // so admin-edited bindings in agentscope.json are honored. Falls back to
        // PER_ACCOUNT_CHANNEL_PEER so each ChatGPT-style conversation gets its own isolated
        // session (the conversationId flows through as MsgContext.group → |g: segment).
        ChannelConfigEntry ce =
                bootstrap.loadedConfig().getChannels() != null
                        ? bootstrap.loadedConfig().getChannels().get(ChatUiChannel.CHANNEL_ID)
                        : null;
        ChannelConfig configuredChatuiCfg =
                ce != null
                        ? ce.toChannelConfig(ChatUiChannel.CHANNEL_ID)
                        : ChannelConfig.builder(ChatUiChannel.CHANNEL_ID)
                                .dmScope(DmScope.PER_ACCOUNT_CHANNEL_PEER)
                                .build();
        ChannelConfig chatuiCfg = conversationScopedChatUiConfig(configuredChatuiCfg);
        ChatUiChannel webChannel = ChatUiChannel.create(chatuiCfg);
        bootstrap.start(webChannel);
        bootstrap.gateway().setConversationScopes(conversationScopes);

        log.info(
                "DataAgentBootstrap initialized: cwd={}, chatui dmScope={}, bindings={}",
                cwd,
                chatuiCfg.dmScope(),
                chatuiCfg.bindings().size());
        return bootstrap;
    }

    static GenerateOptions dashboardGenerateOptions(int maxOutputTokens) {
        if (maxOutputTokens < 1024 || maxOutputTokens > 65536) {
            throw new IllegalArgumentException("看板输出额度须在1024至65536之间，并符合当前模型服务的限制");
        }
        return GenerateOptions.builder().maxTokens(maxOutputTokens).build();
    }

    static ToolsConfig scopedWrenToolsConfig(String agentId, ToolsConfig source) {
        if (!"data-agent".equals(agentId)
                && !ModelingToolkitRegistrar.MODELING_AGENT_ID.equals(agentId)
                && !io.agentscope.dataagent.dataset.DashboardService.AGENT_ID.equals(agentId)
                && !io.agentscope.dataagent.dataset.dataease.DataEaseDashboardService.AGENT_ID
                        .equals(agentId)) return source;
        ToolsConfig scoped = new ToolsConfig();
        if (source != null) {
            scoped.setAllow(source.getAllow());
            scoped.setDeny(source.getDeny());
        }
        scoped.setMcpServers(java.util.Map.of());
        return scoped;
    }

    /**
     * Mounts the official wren skills (ADR 0035, specs/022) onto the modeling agent via the
     * harness-native skill repository, so {@code load_skill_through_path} serves the same
     * SKILL.md files the CLI channel does — the modeling playbook has a single source of truth
     * inside the installed wrenai package. Fail-soft: when the package (or its skills_content)
     * is absent the agent starts without the mount and keeps the {@code wren_skills_get} CLI
     * channel. Each agent lists only the skills its task uses: every listed skill is rendered
     * into the system prompt of every model call.
     */
    /** Modeling compaction triggers; the token trigger normally fires first. */
    static final int MODELING_COMPACT_MESSAGES = 240;

    static final int MODELING_COMPACT_TOKENS = 80_000;

    /** Querying answers with the official usage skill only. */
    static final List<String> QUERY_SKILLS = List.of("usage");

    /**
     * spec102: the built-in analysis skills sit beside the official usage skill on the query agent
     * only. They are copied from the classpath on every start, so the mounted text always matches
     * this build; the allowlist keeps every other skill off as before.
     */
    private static void mountAnalysisSkills(
            io.agentscope.harness.agent.HarnessAgent.Builder b, boolean wrenMounted) {
        Path dir =
                io.agentscope.dataagent.tools.data.AnalysisSkills.materialize(
                        DataAgentBootstrap.DEFAULT_WORKSPACE_ROOT.resolveSibling(
                                "analysis-skills"));
        if (dir == null) return;
        b.skillRepository(new FileSystemSkillRepository(dir, false));
        List<String> allowed = new java.util.ArrayList<>();
        if (wrenMounted) allowed.addAll(QUERY_SKILLS);
        allowed.addAll(io.agentscope.dataagent.tools.data.AnalysisSkills.IDS);
        b.skillFilter(SkillFilter.only(allowed.toArray(String[]::new)));
        log.info("Mounted analysis skills from {} (allowlist: {})", dir, allowed);
    }

    /** Modeling enriches a platform-created project; it never initializes one or needs usage. */
    static final List<String> MODELING_SKILLS = List.of("generate-mdl", "enrich-context");

    private static void mountWrenSkills(
            io.agentscope.harness.agent.HarnessAgent.Builder b,
            WrenSkillsLocator locator,
            List<String> skills) {
        var skillsRoot = locator.locate();
        if (skillsRoot.isEmpty()) {
            log.warn(
                    "Official wren skills directory not found (installed wrenai package missing or"
                        + " no SKILL.md inside); install requirements-wren.txt in the configured"
                        + " CLI environment. Modeling can use wren_cli skills get; querying can use"
                        + " the official MCP get_instructions tool.");
            return;
        }
        try {
            b.skillRepository(new FileSystemSkillRepository(skillsRoot.get()));
            b.skillFilter(SkillFilter.only(skills.toArray(String[]::new)));
            log.info(
                    "Mounted official wren skills from {} (allowlist: {})",
                    skillsRoot.get(),
                    skills);
        } catch (Exception e) {
            log.warn(
                    "Failed to mount official wren skills from {}: {}; restore the configured"
                            + " official CLI environment before acceptance",
                    skillsRoot.get(),
                    e.getMessage());
        }
    }

    /**
     * Registers the {@link LocalApprovalMarketplace} factory under the {@code "local"} type so
     * {@code UserMarketplaceRegistry} can hydrate per-user marketplaces backed by approved
     * contributions on disk.
     *
     * <p>The factory reads from {@code ${dataagent.shared-root}/agents/data-agent/skills} — the
     * per-agent slice for the built-in {@code data-agent}, which is the same directory the
     * per-(user, data-agent) sandbox projects in as its lower layer, so an approved skill is
     * immediately visible to every tenant of {@code data-agent} without extra wiring. Skills
     * approved for other agents live under their own {@code shared/agents/<agentId>/skills/}
     * slices and surface through those agents' own overlays; this local marketplace does not
     * cross-list them.
     */
    @Bean
    public DataAgentMarketplaceFactoryRegistration localMarketplaceFactory(
            DataAgentBootstrap bootstrap) {
        Path sharedSkills =
                bootstrap
                        .cwd()
                        .resolve("shared")
                        .resolve("agents")
                        .resolve("data-agent")
                        .resolve("skills");
        return new DataAgentMarketplaceFactoryRegistration(
                LocalApprovalMarketplace.TYPE,
                (userId, id, props, wsf) -> new LocalApprovalMarketplace(id, sharedSkills));
    }

    /**
     * Registers the {@link GitDataAgentMarketplace} factory under the {@code "git"} type. Each
     * per-user marketplace gets its own clone target under
     * {@code ${dataagent.workspace}/.cache/marketplaces/{userId}/{marketplaceId}} so distinct
     * users configuring the same upstream do not contend on a shared working copy.
     *
     * <p>Properties: {@code remoteUrl} (required), {@code branch} (optional).
     */
    @Bean
    public DataAgentMarketplaceFactoryRegistration gitMarketplaceFactory(
            DataAgentBootstrap bootstrap) {
        Path cacheRoot = bootstrap.cwd().resolve(".cache").resolve("marketplaces");
        return new DataAgentMarketplaceFactoryRegistration(
                GitDataAgentMarketplace.TYPE,
                (userId, id, props, wsf) -> {
                    String remoteUrl = stringProp(props, "remoteUrl");
                    if (remoteUrl == null || remoteUrl.isBlank()) {
                        throw new IllegalArgumentException(
                                "git marketplace '" + id + "' requires property 'remoteUrl'");
                    }
                    String branch = stringProp(props, "branch");
                    Path clone = cacheRoot.resolve(userId).resolve(id);
                    return new GitDataAgentMarketplace(id, remoteUrl, branch, clone);
                });
    }

    /**
     * Registers the {@link NacosDataAgentMarketplace} factory under the {@code "nacos"} type.
     *
     * <p>Properties: {@code serverAddr} (required), {@code namespaceId} (optional, defaults to
     * {@code "public"}), {@code username} / {@code password}, {@code accessKey} / {@code
     * secretKey}.
     */
    @Bean
    public DataAgentMarketplaceFactoryRegistration nacosMarketplaceFactory() {
        return new DataAgentMarketplaceFactoryRegistration(
                NacosDataAgentMarketplace.TYPE,
                (userId, id, props, wsf) -> {
                    String serverAddr = stringProp(props, "serverAddr");
                    if (serverAddr == null || serverAddr.isBlank()) {
                        throw new IllegalArgumentException(
                                "nacos marketplace '" + id + "' requires property 'serverAddr'");
                    }
                    return new NacosDataAgentMarketplace(
                            id,
                            serverAddr,
                            stringProp(props, "namespaceId"),
                            stringProp(props, "username"),
                            stringProp(props, "password"),
                            stringProp(props, "accessKey"),
                            stringProp(props, "secretKey"));
                });
    }

    private static String stringProp(java.util.Map<String, Object> props, String key) {
        if (props == null) return null;
        Object v = props.get(key);
        return v == null ? null : v.toString();
    }

    @Bean
    public io.agentscope.dataagent.web.identity.IdentityLinkStore identityLinkStore(
            IdentityLinkRepository repository) {
        return new io.agentscope.dataagent.web.identity.IdentityLinkStore(repository);
    }

    @Bean
    public ChatUiChannel chatUiChannel(DataAgentBootstrap bootstrap) {
        return (ChatUiChannel)
                bootstrap
                        .channelManager()
                        .getChannel(ChatUiChannel.CHANNEL_ID)
                        .orElseThrow(
                                () ->
                                        new IllegalStateException(
                                                "ChatUiChannel not registered in ChannelManager"));
    }

    // -----------------------------------------------------------------
    //  Internal helpers
    // -----------------------------------------------------------------

    static ChannelConfig conversationScopedChatUiConfig(ChannelConfig configured) {
        if (configured.dmScope() == DmScope.PER_ACCOUNT_CHANNEL_PEER) {
            return configured;
        }
        log.warn(
                "Ignoring chatui dmScope={} because browser conversation isolation requires {}",
                configured.dmScope(),
                DmScope.PER_ACCOUNT_CHANNEL_PEER);
        return ChannelConfig.builder(ChatUiChannel.CHANNEL_ID)
                .defaultAgentId(configured.defaultAgentId())
                .dmScope(DmScope.PER_ACCOUNT_CHANNEL_PEER)
                .bindings(configured.bindings())
                .build();
    }

    private Path resolveCwd() {
        if (workspaceDir != null && !workspaceDir.isBlank()) {
            return Paths.get(workspaceDir).toAbsolutePath().normalize();
        }
        return Paths.get(System.getProperty("user.dir")).toAbsolutePath().normalize();
    }

    /**
     * Auto-generates a minimal {@code ~/.agentscope/dataagent/agentscope.json} if it doesn't
     * exist, so the app can start without manual setup. The generated config defines a single
     * GLOBAL {@code data-agent} pre-wired with the {@code chatui} channel and lets the bootstrap
     * fall through to {@link DataAgentBootstrap#DEFAULT_WORKSPACE_ROOT} for the workspace
     * location.
     *
     * <p>The workspace root is the read-only shared seed (template content, default {@code
     * AGENTS.md} / {@code skills/} / {@code subagents/} / {@code knowledge/} shipped on disk).
     * {@link UserSandboxRegistry} projects it into every fresh container; user-writable files
     * live inside the container.
     */
    static void configureQueryPrompt(
            io.agentscope.harness.agent.HarnessAgent.Builder builder, String prompt) {
        // The query agent uses the packaged official Wren repository below. Do not also scan the
        // per-user sandbox workspace skills on every turn: that scan starts Docker before the
        // first Wren call and makes a failed orphan cleanup look like a slow LLM response.
        builder.sysPrompt(prompt).disableWorkspaceContext().disableDefaultWorkspaceSkills();
    }

    private void ensureAgentscopeConfig() throws IOException {
        Path configFile = DataAgentBootstrap.DEFAULT_CONFIG_PATH;
        Path workspaceRoot = DataAgentBootstrap.DEFAULT_WORKSPACE_ROOT;

        Files.createDirectories(configFile.getParent());
        Files.createDirectories(workspaceRoot);

        // Always ensure workspace scaffolding (AGENTS.md etc.) runs — safe because
        // scaffold() uses writeIfMissing internally. This fixes the case where
        // agentscope.json exists from a prior setup but AGENTS.md was never created.
        io.agentscope.dataagent.web.scaffold.WorkspaceScaffolder.scaffold(
                workspaceRoot, "Data Agent", agentSysPrompt);

        if (Files.exists(configFile)) {
            return;
        }

        String agentsJson =
                """
                {
                  "main": "data-agent",
                  "agents": {
                    "data-agent": {
                      "name": "Data Agent",
                      "description": "租户隔离的数据分析助手。连接内部 SQL 数据源，起草查询，校验结果并渲染图表。",
                      "maxIters": 20
                    }
                  },
                  "channels": {
                    "chatui": {
                      "defaultAgentId": "data-agent",
                      "dmScope": "PER_ACCOUNT_CHANNEL_PEER"
                    }
                  }
                }
                """;

        Files.writeString(configFile, agentsJson);
        log.info("Auto-generated DataAgent config at {}", configFile);
    }
}
