# 问数平台接入 WorkBuddy：调研与本地原型

> 状态：调研与本地原型，2026-12-21，分支 `feature/metric-ontology`。未立项，未写 spec / ADR。
> 进入正式开发前须先写 spec，并写 ADR：涉及对外暴露问数能力、外部客户端鉴权和多租户边界。
> 原型代码在 [docs/integration/workbuddy/](../integration/workbuddy/)，不随应用打包。
> 接入中国移动 MobileWork 的试用版另见[安装说明](../integration/mobilework/README.md)：它不传会话编号、不显示卡片，做法与本文不同。

## 1. 目标

在腾讯 WorkBuddy 里直接问经营数据。WorkBuddy 不理解我们的表和口径，整个问数过程对它是黑盒：
- 它只负责把用户原话交给平台；
- 平台返回的结论、问数过程、表格和图表在 WorkBuddy 里原样展示；
- 追问能接上同一个平台会话的上下文。

## 2. WorkBuddy 的事实（5.13.2，Windows）

| 项 | 观察 |
|---|---|
| 安装 | 官方安装包。装到 `%LOCALAPPDATA%\Programs` 时启动报“应用无法安全启动”，改装到其他盘正常。窗口进程为 `workbuddy-app.exe` |
| 自定义 MCP | 「专家·技能·连接器 → 连接器 → 自定义连接器 → 添加 MCP Server」，写入 `~/.workbuddy/mcp.json`。首次需点“信任”，开关可重启服务 |
| 协议 | 客户端协议版本 2025-11-25；声明支持 MCP Apps（`io.modelcontextprotocol/ui`），mimeType `text/html;profile=mcp-app` |
| 卡片 | 工具与结果带 `_meta.ui.resourceUri`（同时识别 `"ui/resourceUri"`）即渲染卡片。每次调用会 `resources/read` 两次。卡片有高度上限，内部可滚动 |
| 卡片能力 | 资源 `_meta.ui.csp.connectDomains` 放行后，卡片能访问本机接口；卡片内 `ui/message` 能以用户身份发下一句话，触发新一次工具调用 |
| 调用上下文 | 每次 `tools/call` 带 `_meta["workbuddy.ai/conversationId"]`、`requestId`、`messageId`、`mode` |
| 技能 | 本地技能在 `~/.workbuddy/skills/<名称>/SKILL.md`，保存即生效，在“已安装技能”中可开关 |
| 入口 | `@` 只列资料库文件；`+ → 连接器` 只列市场连接器，不含自定义 MCP；`+ → 技能` 列本地技能 |

## 3. 原型结构

| 文件 | 作用 |
|---|---|
| `server.mjs` | Node、无依赖、stdio JSON-RPC 的 MCP 服务。只有一个工具 `ask_data`（入参 `question`：用户原话）和一个卡片资源 `ui://askdata/answer.html` |
| `widget.html` | 卡片：结论 Markdown（表格、`chart://` 图表用 ECharts 渲染）、可展开的“问数过程”（每步工具中文名、前置说明、入参、结果）、耗时与步数 |
| `SKILL.md` | 技能 `zongbu-wenshu`：description 写明哪些问题归它（咪咕各产品的考核、活跃、会员、收入、趋势、原因及追问），正文要求原话交给 `ask_data`、不联网、不反问、只用一两句总结 |

调用链：WorkBuddy 提问 → 技能识别 → `ask_data` → `POST /api/agents/data-agent/chat/stream`（`message`、`sessionKey`、`groupIds`）→ 读 SSE（`tool_call`、`tool_result`、`token`、`done`、`error`）→ 收集步骤、最终答案与 `chart://` 图表（`GET /api/charts/{id}`）→ `structuredContent` 交给卡片。

要点：
- 会话：WorkBuddy 的 conversationId 直接作为平台 `sessionKey`，同一 WorkBuddy 对话就是同一平台会话，追问由平台接上下文。
- 答案：只取最后一次工具调用之后的文字作为结论，之前的文字作为对应步骤的说明。
- 工具结果文本告诉 WorkBuddy“答案已在卡片中完整展示，无需重复数字”，避免它重新编数字。
- 本机辅助 HTTP（`127.0.0.1:18765`）给卡片提供 ECharts 脚本，并带用户令牌代理平台图片。
- 有 `progressToken` 时发送进度通知。

## 4. 验证结果（本地平台 + 测试知识库「总部经营分析_zbjy」）

两组连续追问：考核情况 → 哪些没达标 → 分析原因；咪咕视频会员规模 → 哪些会员发展较快 → 什么原因。

| 情况 | 结果 |
|---|---|
| 首问点名平台 | 6 问全部走 `ask_data`，追问原话透传并接上上下文；单问 10～39 秒，2～20 步 |
| 不点名、未装技能 | WorkBuddy 先做全应用搜索，再反问，最后联网搜索作答，拿不到平台数据 |
| 不点名、装技能 | 两组 6 问全部自动路由到 `ask_data`；卡片下 WorkBuddy 只补一句总结 |
| 结论一致性 | 考核“85 项、已达标 10、暂未达标 4”、会员规模“约 1.78 亿”与平台页面一致 |

发现的问题：
- 同一问题两次回答的比较口径可能不同：会员“哪些发展较快”在平台页面按相邻两天比较，在 WorkBuddy 那次按当月累计比较，结论不同。这是平台问数的稳定性问题，与接入无关。
- 命令行实测“咪咕考核指标情况”一次，摘要写“已达标 5 项”，与表格合计不一致；其他几次正确。
- 卡片高度受限，长答案需在卡片内滚动。

未验证：非咪咕问题是否会误路由到技能；“专家”绑定方式；在另一台机器、另一个 WorkBuddy 账号安装连接器包。

演示视频 `WorkBuddy接入能力演示.mp4`（2 分 12 秒，带配音）放在仓库根目录，未纳入版本库。

## 5. 正式版设想（待 spec / ADR 确认）

- 平台以远程 MCP 服务（Streamable HTTP）对外提供 `ask_data` 与卡片资源，不再在用户本机启动进程，也不需要本机辅助 HTTP。
- 用户在 WorkBuddy 里选择技能即可使用，不做任何配置；连接器与技能一起打包，经 WorkBuddy 开放平台上架（据调研审核约 7 个工作日）。
- 鉴权：外部客户端代表平台用户调用，权限沿用平台账号、知识库 QUERY 与审计，不能用共享令牌；令牌获取方式（OAuth 或平台签发的个人令牌）待定。
- 选库：一个技能对应一个分析主题（知识库），或由平台按用户可见知识库选择，待定。
- 平台侧无需改问数链路：`ask_data` 只是聊天流式接口的另一个入口，权限与范围仍由 `ChatController` 一路校验。

## 6. 本地复现

1. 启动平台，用有权限的账号登录，把 `/api/auth/login` 返回的 token 存为 `docs/integration/workbuddy/token.txt`（已被 `.gitignore` 忽略，不要提交）。
2. 需要图表时先在 `frontend/` 执行 `npm install`，让 `node_modules/echarts` 存在；或用 `ASKDATA_ECHARTS` 指向其他 `echarts.min.js`。
3. WorkBuddy 添加自定义 MCP Server：

```json
{
  "mcpServers": {
    "askdata": {
      "command": "node",
      "args": ["<仓库>/docs/integration/workbuddy/server.mjs"],
      "env": { "ASKDATA_GROUP": "<知识库 ID>", "ASKDATA_BASE": "http://localhost:8080" }
    }
  }
}
```

   本次实测用的是不带 `env` 的写法（当时知识库 ID 写在代码默认值里）；`env` 是 MCP 客户端的通用写法，在 WorkBuddy 里未单独验证。
4. 把 `SKILL.md` 复制到 `~/.workbuddy/skills/zongbu-wenshu/SKILL.md`。
5. 新建任务直接提问；调用记录写在同目录 `server.log`（可用 `ASKDATA_LOG` 改路径）。
