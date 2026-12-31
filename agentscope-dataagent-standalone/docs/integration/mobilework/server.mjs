// MCP connector for MobileWork: one tool, `ask_data`, that forwards the user's question to the
// data-agent platform and returns the answer as text. Stdio transport, newline-delimited JSON-RPC,
// no dependencies, so the single file can be copied to a user's computer as is.
//
// Unlike the WorkBuddy prototype, MobileWork sends no conversation id and renders no MCP cards. A
// temporary task has a folder of its own, so the id is kept there; anywhere else it travels as a tool
// argument and result. The whole answer is plain text.
import { readFileSync, writeFileSync } from 'node:fs';
import { basename, join } from 'node:path';
import { createInterface } from 'node:readline';

const BASE = (process.env.ASKDATA_BASE || '').trim().replace(/\/+$/, '');
const GROUP = (process.env.ASKDATA_GROUP || '').trim();
const TOKEN = (process.env.ASKDATA_TOKEN || '').trim().replace(/^Bearer\s+/i, '');

const TOKEN_HELP = '请在智能分析重新获取令牌，填到 MobileWork「我的工具」里这个工具的 ASKDATA_TOKEN，保存后再问。';
const CONVERSATION = /^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i;

function configProblem() {
  if (!BASE || !GROUP) return '工具配置不完整：ASKDATA_BASE（平台地址）和 ASKDATA_GROUP（分析主题 ID）都要填写。';
  // The token is a full login credential, so it never travels over plain HTTP except to this machine.
  if (!/^https:\/\//i.test(BASE) && !/^http:\/\/(localhost|127\.0\.0\.1)(:\d+)?(\/|$)/i.test(BASE))
    return '平台地址必须以 https:// 开头。';
  if (!/^[\w-]+\.[\w-]+\.[\w-]+$/.test(TOKEN)) return `还没有填写有效的令牌。${TOKEN_HELP}`;
  return null;
}

/** The folder of a temporary MobileWork task, or null: nothing is written to spaces or other folders. */
const TASK_FOLDER = /^\d{4}(-\d{2}){5}(-\w+)*$/.test(basename(process.cwd())) ? process.cwd() : null;

/**
 * One note in the task folder, for two reasons. After each answer MobileWork (JZA-MW-2026.02.06) drops the
 * engine instance of a temporary task whose folder holds no file, and never restarts a local tool in that
 * conversation, so follow-ups would find no tool; it is therefore written before the first question. And it
 * keeps the platform conversation, so the model never has to work out whether a question is a follow-up:
 * it once spent 37 seconds on that.
 */
const NOTE = TASK_FOLDER && join(TASK_FOLDER, '问数说明.txt');
let remembered; // for a folder that cannot be written

function savedConversation() {
  try {
    const id = readFileSync(NOTE, 'utf8').match(/^会话编号：(\S+)$/m)?.[1] ?? '';
    if (CONVERSATION.test(id)) return id;
  } catch { /* first question of this task */ }
  return remembered;
}

function writeNote(conversation) {
  remembered = conversation;
  try {
    writeFileSync(NOTE, '这个文件由问数工具 askdata 创建，用来保留任务目录，并让同一个任务里的提问接着上一问。不含业务数据，不再追问时可以删除。\n'
      + (conversation ? `会话编号：${conversation}\n` : ''));
  } catch { /* not writable: the answer itself is unaffected */ }
}

async function ask(question, conversation, signal) {
  const res = await fetch(`${BASE}/api/agents/data-agent/chat/stream`, {
    method: 'POST',
    redirect: 'manual',
    signal,
    headers: { Authorization: `Bearer ${TOKEN}`, 'Content-Type': 'application/json', Accept: 'text/event-stream' },
    body: JSON.stringify({ message: question, sessionKey: conversation, groupIds: [GROUP] }),
  });
  if (res.status === 401) throw new Error(`令牌已失效。${TOKEN_HELP}`);
  if (!res.ok) throw new Error(`平台返回 ${res.status}，请稍后重试。`);
  if (!(res.headers.get('content-type') || '').includes('text/event-stream'))
    throw new Error('平台地址不对：返回的不是问数结果，请检查 ASKDATA_BASE。');

  const started = Date.now();
  const seconds = () => ((Date.now() - started) / 1000).toFixed(1);
  let text = ''; let narration = ''; let error = null; let session = null;
  const calls = []; let answerAt = 0; let doneAt = 0;
  const onFrame = (frame) => {
    if (frame.type === 'token') {
      if (!text) answerAt = seconds();
      text += frame.data ?? '';
    } else if (frame.type === 'tool_call') {
      // Text streamed before a tool call narrates that step; the answer is what follows the last one.
      narration = text.trim() || narration;
      text = '';
      calls.push(`${frame.toolName}@${seconds()}`);
    } else if (frame.type === 'error') error = String(frame.error ?? '问答失败，请稍后重试');
    else if (frame.type === 'done') { session = frame.sessionKey || conversation; doneAt = seconds(); }
  };
  const decoder = new TextDecoder();
  let buffer = '';
  for await (const chunk of res.body) {
    buffer += decoder.decode(chunk, { stream: true });
    const lines = buffer.split('\n');
    buffer = lines.pop();
    for (const line of lines) {
      if (!line.startsWith('data:')) continue;
      let frame;
      try { frame = JSON.parse(line.slice(5)); } catch { continue; }
      onFrame(frame);
    }
  }
  // Goes to the MobileWork engine log: where the waiting time went, never what was asked or answered.
  console.error(`askdata timing: tools=${calls.join(',') || 'none'} answer_start=${answerAt}s done=${doneAt}s closed=${seconds()}s chars=${text.length}`);
  if (error) throw new Error(error);
  if (!session) throw new Error('与平台的连接中断，答案不完整，请重新提问。');
  return { answer: text.trim() || narration, session };
}

/** Charts are drawn by the platform page only; keep their titles so nothing disappears silently. */
const withoutCharts = (answer) =>
  answer.replace(/!\[([^\]]*)\]\(chart:\/\/[^)]*\)/g, (_, title) => `（图表「${title || '未命名'}」请在智能分析中查看）`);

/** Longer answers go to a file: MobileWork's model retypes what it shows at about 85 characters a second. */
const FULL_IN_CHAT = 1500;
const EXCERPT = 1300;

const isRow = (line) => /^\s*(>\s*)?\|/.test(line);
const isRule = (line) => /^[\s>|:-]+$/.test(line) && line.includes('---');

/** Counts, so the model can check its own reply: it tends to condense long tables. */
function tableSize(text) {
  const lines = text.split('\n').filter(isRow);
  const tables = lines.filter(isRule).length;
  return { tables, rows: lines.length - tables * 2 };
}

/** Blocks separated by blank lines; headings, and a line right above a table, stay with what they introduce. */
function sections(answer) {
  const blocks = answer.split(/\n\s*\n/).filter((block) => block.trim());
  const result = [];
  let titles = [];
  blocks.forEach((block, i) => {
    const line = block.trim();
    const heading = /^(#{1,6}\s.*|\*\*[^\n]*\*\*)$/.test(line);
    const caption = !line.includes('\n') && !isRow(line) && isRow((blocks[i + 1] ?? '').split('\n')[0]);
    if (heading || caption) { titles.push(block); return; }
    const { rows } = tableSize(block);
    const name = (titles.at(-1) ?? block.split('\n').find((l) => l.trim() && !isRow(l)) ?? '表格')
      .replace(/[#*>]/g, '').trim().replace(/[（(][^（）()]*[）)]$/, '');
    result.push({ text: [...titles, block].join('\n\n'), name, rows });
    titles = [];
  });
  return result;
}

/** The leading whole sections that fit, and what is left for the file; a table is never cut in half. */
function excerpt(answer) {
  let shown = ''; let full = false; let prose = false;
  const left = [];
  for (const { text, name, rows } of sections(answer)) {
    // Without any text yet the limit is looser, but one huge table still belongs in the file only.
    full ||= shown.length + text.length > (shown ? EXCERPT : FULL_IN_CHAT);
    if (!full) shown += `${shown && '\n\n'}${text}`;
    else if (rows) left.push(`${name} ${rows} 行`);
    else prose = true;
  }
  if (prose) left.push('其余说明');
  return { shown, left };
}

/**
 * MobileWork lists a file under 产物 when the reply names it in backticks, the name is plain ASCII and the
 * text contains a word such as "file". Relative markdown links open a blank login window, so no link.
 */
function saveAnswer(question, answer) {
  if (!TASK_FOLDER) return null;
  for (let n = 1; n <= 99; n += 1) {
    const file = `askdata-file-${n}.md`;
    try {
      writeFileSync(join(TASK_FOLDER, file), `# ${question.replace(/\s+/g, ' ')}\n\n${answer}\n`, { flag: 'wx' });
      return file;
    } catch (e) { if (e.code !== 'EEXIST') return null; }
  }
  return null;
}

/** What the model reads: the text to pass on, then how to pass it on, placed last where it weighs most. */
function reply(question, answer, session) {
  const file = answer.length > FULL_IN_CHAT ? saveAnswer(question, answer) : null;
  let shown = answer;
  if (file) {
    const part = excerpt(answer);
    shown = `${part.shown}\n\n下面这些在右侧“产物”的 \`${file}\` 里，点开就能看：${part.left.join('、')}。`.trim();
  }
  const { tables, rows } = tableSize(shown);
  return `${shown}\n\n---\n（以下是给你的提示，不要展示给用户）\n`
    + `- 把分隔线以上的内容${tables ? `（含 ${tables} 张表格、${rows} 行数据）` : ''}从第一行起原样转给用户，不总结，不删减行、列和说明，前后不加自己的话；用户明确要求精简时除外。\n`
    + (file ? '- 这段内容是完整的，没有被截断：没列出来的表是特意放在文件里的，用户点开就能看。不要去找或读这个文件，也不要补抄，即使用户说“都列出来”，否则他要多等一分钟以上；他之后要加工这些内容时再读。\n' : '')
    + (TASK_FOLDER ? '' : `- 会话编号：${session}，同一个对话里再提问时作为 conversation_id 传入。\n`);
}

const TOOL = {
  name: 'ask_data',
  title: '总部常规分析问数',
  description:
    '查询咪咕各产品的经营数据：考核指标、活跃用户、会员与付费用户、播放、视频彩铃等。'
    + '平台自己完成选表、取数、计算和分析，直接传用户原话，不要改写或拆分。'
    + '用户的问题就是现成的参数，可以和加载技能放在同一步调用，不必等技能加载完。'
    + (TASK_FOLDER ? '追问和换话题都直接传原话，工具会自己接着上一问，不需要会话编号，也不用判断是不是新话题。' : '')
    + '一次只问一个问题，等返回后再问下一个。返回的是写好的答案，直接原样转给用户，不要总结或删减。',
  inputSchema: {
    type: 'object',
    properties: {
      question: { type: 'string', description: '用户这一轮的原话' },
      // In a temporary task the connector keeps the conversation itself.
      ...(TASK_FOLDER ? {} : {
        conversation_id: {
          type: 'string',
          description: '本对话里最近一次 ask_data 返回的会话编号，有就填，不用判断是不是新话题；第一次提问不填。',
        },
      }),
    },
    required: ['question'],
  },
  annotations: { readOnlyHint: true },
};

const running = new Map(); // JSON-RPC request id -> AbortController

async function callTool(id, params) {
  const failed = (message) => ({ content: [{ type: 'text', text: message }], isError: true });
  if (params?.name !== TOOL.name) return failed(`没有名为 ${params?.name} 的工具。`);
  const question = String(params.arguments?.question ?? '').trim();
  if (!question) return failed('问题不能为空。');
  const problem = configProblem();
  if (problem) return failed(problem);
  const given = String(params.arguments?.conversation_id ?? '').trim();
  const conversation = TASK_FOLDER ? savedConversation() : CONVERSATION.test(given) ? given : undefined;
  if (TASK_FOLDER) writeNote(conversation);
  const controller = new AbortController();
  running.set(id, controller);
  try {
    const { answer, session } = await ask(question, conversation, controller.signal);
    if (TASK_FOLDER) writeNote(session);
    const text = withoutCharts(answer) || '平台没有返回答案，请换个问法。';
    return { content: [{ type: 'text', text: reply(question, text, session) }] };
  } catch (e) {
    // fetch hides the network reason in `cause`; neither message ever contains the token.
    return failed(e instanceof TypeError ? `连不上平台（${e.cause?.code || e.message}），请检查网络或 VPN。` : e.message);
  } finally {
    running.delete(id);
  }
}

const handlers = {
  initialize: (_, params) => ({
    protocolVersion: params?.protocolVersion ?? '2025-06-18',
    capabilities: { tools: {} },
    serverInfo: { name: 'askdata', version: '1.0.0' },
  }),
  ping: () => ({}),
  'tools/list': () => ({ tools: [TOOL] }),
  'tools/call': callTool,
};

const send = (message) => process.stdout.write(`${JSON.stringify({ jsonrpc: '2.0', ...message })}\n`);

createInterface({ input: process.stdin }).on('line', async (line) => {
  let message;
  try { message = JSON.parse(line); } catch { return; }
  const { id, method, params } = message ?? {};
  // The client gave up (stopped or timed out): release the user's slot on the platform too.
  if (method === 'notifications/cancelled') return running.get(params?.requestId)?.abort();
  if (id == null || !method) return;
  const handler = Object.hasOwn(handlers, method) ? handlers[method] : null;
  if (!handler) return send({ id, error: { code: -32601, message: 'Method not found' } });
  send({ id, result: await handler(id, params) });
}).on('close', () => process.exit(0));
