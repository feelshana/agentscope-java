// MCP App prototype: one black-box tool `ask_data` that forwards the question to the local
// data-agent platform (/api/agents/data-agent/chat/stream), keeps one platform conversation per
// WorkBuddy conversation, and returns the real steps, answer and charts for a ui:// widget.
// No dependencies; stdio transport, newline-delimited JSON-RPC. A small HTTP helper on
// 127.0.0.1:18765 serves echarts and proxies platform images for the widget.
import { readFileSync, appendFileSync, existsSync } from 'node:fs';
import { createServer } from 'node:http';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const here = dirname(fileURLToPath(import.meta.url));
const LOG = process.env.ASKDATA_LOG || join(here, 'server.log');
const log = (...a) => appendFileSync(LOG, `[${new Date().toISOString()}] ${a.join(' ')}\n`);
const PLATFORM = process.env.ASKDATA_BASE || 'http://localhost:8080';
const GROUP = process.env.ASKDATA_GROUP || '';
const ECHARTS = process.env.ASKDATA_ECHARTS
  || join(here, '../../../frontend/node_modules/echarts/dist/echarts.min.js');
const HELPER = 'http://127.0.0.1:18765';
const URI = 'ui://askdata/answer.html';
const MIME = 'text/html;profile=mcp-app';
const uiMeta = { ui: { resourceUri: URI }, 'ui/resourceUri': URI };
const TOKEN_FILE = process.env.ASKDATA_TOKEN_FILE || join(here, 'token.txt');
const token = () => readFileSync(TOKEN_FILE, 'utf8').trim();

const LABELS = {
  wren_run_sql: '查询语义模型', wren_query_cube: '查询业务指标', query_cube: '查询业务指标',
  wren_describe_model: '查看语义模型', retrieve_evidence: '检索业务规则', read_knowledge: '读取业务规则',
  fetch_query_result: '复用查询结果', render_chart: '生成图表', run_python: '执行 Python',
  web_search: '联网搜索', check_query_dimension: '核查范围取值', open_table: '读取表说明',
  find_names: '查找名称', compute: '计算', open_playbook: '打开分析思路', playbook_step: '记录分析步骤',
  run_sql: '执行 SQL', recall_queries: '召回相似问答', get_instructions: '读取规则',
};

// Helper HTTP server: echarts for the widget, and platform images behind the user's token.
createServer(async (req, res) => {
  res.setHeader('Access-Control-Allow-Origin', '*');
  try {
    if (req.url === '/echarts.min.js') {
      res.setHeader('Content-Type', 'text/javascript');
      return res.end(readFileSync(ECHARTS));
    }
    if (req.url.startsWith('/p/')) {
      const r = await fetch(PLATFORM + req.url.slice(2), { headers: { Authorization: 'Bearer ' + token() } });
      res.statusCode = r.status;
      res.setHeader('Content-Type', r.headers.get('content-type') || 'application/octet-stream');
      return res.end(Buffer.from(await r.arrayBuffer()));
    }
    res.statusCode = 404; res.end();
  } catch (e) { log('helper error', e.message); res.statusCode = 500; res.end(); }
}).listen(18765, '127.0.0.1').on('error', (e) => log('helper listen error', e.message));

const brief = (v, n = 160) => {
  const s = typeof v === 'string' ? v : JSON.stringify(v ?? '');
  return s.length > n ? s.slice(0, n) + '…' : s;
};

async function ask(question, conversation, progress) {
  if (!GROUP) throw new Error('未配置知识库：请在连接器环境变量 ASKDATA_GROUP 中填写知识库 ID');
  const res = await fetch(PLATFORM + '/api/agents/data-agent/chat/stream', {
    method: 'POST',
    headers: { Authorization: 'Bearer ' + token(), 'Content-Type': 'application/json', Accept: 'text/event-stream' },
    body: JSON.stringify({ message: question, sessionKey: conversation, groupIds: [GROUP] }),
  });
  if (!res.ok) throw new Error(`平台返回 ${res.status}`);
  const steps = []; let text = ''; let error = null; let session = conversation;
  const dec = new TextDecoder(); let buf = '';
  for await (const chunk of res.body) {
    buf += dec.decode(chunk, { stream: true });
    let i;
    while ((i = buf.indexOf('\n')) >= 0) {
      const line = buf.slice(0, i).trim(); buf = buf.slice(i + 1);
      if (!line.startsWith('data:')) continue;
      let j; try { j = JSON.parse(line.slice(5)); } catch { continue; }
      if (j.type === 'token') text += j.data ?? '';
      else if (j.type === 'tool_call') {
        // Text streamed before a tool call is the agent's narration for that step, not answer.
        steps.push({ id: j.toolCallId, tool: j.toolName, label: LABELS[j.toolName] || j.toolName, note: text.trim(), input: brief(j.toolInput, 300) });
        text = '';
        progress(`${LABELS[j.toolName] || j.toolName}…`);
      } else if (j.type === 'tool_result') {
        const s = [...steps].reverse().find(x => (j.toolCallId ? x.id === j.toolCallId : x.tool === j.toolName) && !('result' in x));
        if (s) s.result = brief(j.toolResult, 400);
      } else if (j.type === 'error') error = String(j.error ?? JSON.stringify(j)).slice(0, 500);
      else if (j.type === 'done') session = j.sessionKey || session;
    }
  }
  const charts = {};
  for (const m of text.matchAll(/chart:\/\/([\w-]+)/g)) {
    try {
      const r = await fetch(`${PLATFORM}/api/charts/${m[1]}`, { headers: { Authorization: 'Bearer ' + token() } });
      if (r.ok) charts[m[1]] = (await r.json()).option;
    } catch (e) { log('chart fetch', m[1], e.message); }
  }
  return { question, steps, answer: text, charts, error, session, helper: HELPER };
}

const conversations = new Map(); // WorkBuddy conversation -> platform conversation

const handlers = {
  initialize: (p) => ({
    protocolVersion: p?.protocolVersion ?? '2025-06-18',
    capabilities: { tools: {}, resources: {}, extensions: { 'io.modelcontextprotocol/ui': {} } },
    serverInfo: { name: 'askdata-proto', version: '0.2.0' },
  }),
  ping: () => ({}),
  'tools/list': () => ({
    tools: [{
      name: 'ask_data',
      title: '问数',
      description: '向「总部经营分析」数据平台提问（咪咕各产品的考核指标、活跃用户、会员规模等经营数据）。平台会自己完成选表、取数、计算和出图，并记住同一对话的上下文，所以追问时直接传用户原话（如“哪些没达标”“分析原因”），不要自己补全或改写。返回的答案和图表已在卡片里展示给用户。',
      inputSchema: { type: 'object', properties: { question: { type: 'string', description: '用户原话' } }, required: ['question'] },
      _meta: uiMeta,
    }],
  }),
  'tools/call': async (p, send) => {
    const meta = p?._meta ?? {};
    const wb = meta['workbuddy.ai/conversationId'];
    const conv = (wb && conversations.get(wb)) || wb || undefined;
    const progressToken = meta.progressToken;
    let n = 0;
    const progress = (message) => progressToken != null && send({
      jsonrpc: '2.0', method: 'notifications/progress', params: { progressToken, progress: ++n, message },
    });
    const question = p?.arguments?.question ?? '';
    const t0 = Date.now();
    const a = await ask(question, conv, progress);
    if (wb) conversations.set(wb, a.session);
    a.secs = Math.round((Date.now() - t0) / 1000);
    log('answered', JSON.stringify({ question, secs: a.secs, steps: a.steps.map(s => s.tool), error: a.error, chars: a.answer.length }));
    const plain = a.answer.replace(/!\[[^\]]*\]\(chart:\/\/[^)]*\)/g, '').trim();
    return {
      content: [{ type: 'text', text: (a.error ? `平台报错：${a.error}\n` : '') + `平台答案（已在卡片中完整展示，无需重复数字）：\n${plain}` }],
      structuredContent: a,
      isError: !!a.error && !a.answer,
      _meta: uiMeta,
    };
  },
  'resources/list': () => ({ resources: [{ uri: URI, name: '问数结果卡片', mimeType: MIME }] }),
  'resources/templates/list': () => ({ resourceTemplates: [] }),
  'resources/read': (p) => ({
    contents: [{
      uri: p.uri, mimeType: MIME,
      text: readFileSync(join(here, 'widget.html'), 'utf8'),
      _meta: { ui: { csp: { connectDomains: [HELPER], resourceDomains: [HELPER] }, prefersBorder: true } },
    }],
  }),
};

const send = (m) => process.stdout.write(JSON.stringify(m) + '\n');
let buf = '';
process.stdin.setEncoding('utf8');
process.stdin.on('data', (chunk) => {
  buf += chunk;
  let i;
  while ((i = buf.indexOf('\n')) >= 0) {
    const line = buf.slice(0, i).trim(); buf = buf.slice(i + 1);
    if (!line) continue;
    let msg; try { msg = JSON.parse(line); } catch { log('bad json', line); continue; }
    log('<-', msg.method ?? 'response', msg.id ?? '', JSON.stringify(msg.params ?? {}).slice(0, 600));
    if (msg.id == null || !msg.method) continue;
    const h = handlers[msg.method];
    if (!h) { send({ jsonrpc: '2.0', id: msg.id, error: { code: -32601, message: 'Method not found' } }); continue; }
    Promise.resolve().then(() => h(msg.params, send))
      .then((result) => send({ jsonrpc: '2.0', id: msg.id, result }))
      .catch((e) => { log('error', msg.method, e.stack); send({ jsonrpc: '2.0', id: msg.id, error: { code: -32603, message: e.message } }); });
  }
});
log('started pid', process.pid, 'token file', existsSync(join(here, 'token.txt')));
