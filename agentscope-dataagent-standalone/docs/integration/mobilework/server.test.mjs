// Runs the connector as MobileWork does (a child process over stdio) against a fake platform.
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { once } from 'node:events';
import { mkdirSync, mkdtempSync, readFileSync, readdirSync, rmSync } from 'node:fs';
import { createServer } from 'node:http';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { createInterface } from 'node:readline';
import { after, before, test } from 'node:test';
import { fileURLToPath } from 'node:url';

const SERVER = fileURLToPath(new URL('./server.mjs', import.meta.url));
const TOKEN = 'aaa.bbb.ccc';
const SESSION = '11111111-2222-3333-4444-555555555555';
const TABLES = '> **结论** 共 3 项。\n\n| 考核项 | 差距 |\n|---|---:|\n| 甲 | -15.02 次 |\n| 乙 | --- |\n\n说明一\n\n| 主体 | 项数 |\n| :--- | --- |\n| 丙 | 1 |';
const LONG = `> **结论** 共 60 项。\n\n### 需关注\n\n**暂未达标（1 项）**\n\n| 考核项 | 差距 |\n|---|---|\n| 甲 | -15.02 次 |\n\n**明细**（区间 202610–202612，共 60 项）\n\n| 考核项 | 完成值 |\n|---|---|\n${
  Array.from({ length: 60 }, (_, i) => `| 第 ${i} 个比较长的考核项名称 | ${i}.5 万户 |`).join('\n')}\n\n说明一`;
const requests = [];
let platform; let base; let aborted; let logged = '';

const frame = (data) => `event:${data.type}\ndata:${JSON.stringify(data)}\n\n`;

before(async () => {
  platform = createServer(async (req, res) => {
    let body = '';
    for await (const chunk of req) body += chunk;
    const ask = JSON.parse(body);
    requests.push({ url: req.url, auth: req.headers.authorization, ...ask });
    if (req.headers.authorization !== `Bearer ${TOKEN}`) { res.statusCode = 401; return res.end(); }
    if (ask.message === '网页') { res.setHeader('Content-Type', 'text/html'); return res.end('<html></html>'); }
    res.setHeader('Content-Type', 'text/event-stream');
    if (ask.message === '报错') return res.end(frame({ type: 'error', error: '没有该分析主题的使用权限' }));
    if (ask.message === '中断') return res.end(frame({ type: 'token', data: '半截' }));
    if (ask.message === '很慢') { res.write(frame({ type: 'token', data: '…' })); res.on('close', () => aborted()); return; }
    if (ask.message === '表格' || ask.message.startsWith('很长')) {
      return res.end(frame({ type: 'token', data: ask.message === '表格' ? TABLES : LONG }) + frame({ type: 'done', sessionKey: SESSION }));
    }
    const bytes = Buffer.from(
      frame({ type: 'token', data: '我先查一下。' })
      + frame({ type: 'tool_call', toolName: 'query_cube', toolCallId: 't1' })
      + frame({ type: 'tool_result', toolName: 'query_cube', toolCallId: 't1', toolResult: '{}' })
      + frame({ type: 'token', data: '在订会员 **1.23 亿**。\n\n![会员趋势](chart://c-1)' })
      + frame({ type: 'done', sessionKey: ask.sessionKey ?? SESSION }));
    // Split inside a multi-byte character, as a real network may.
    res.write(bytes.subarray(0, 41));
    setTimeout(() => res.end(bytes.subarray(41)), 20);
  }).listen(0, '127.0.0.1');
  await once(platform, 'listening');
  base = `http://127.0.0.1:${platform.address().port}/dify/dataagent/`;
});
after(() => { platform.closeAllConnections(); platform.close(); });

function connect(env = {}, cwd = undefined) {
  const child = spawn(process.execPath, [SERVER], {
    cwd,
    env: { ...process.env, ASKDATA_BASE: base, ASKDATA_GROUP: 'g1', ASKDATA_TOKEN: TOKEN, ...env },
    stdio: ['pipe', 'pipe', 'pipe'],
  });
  child.stderr.on('data', (chunk) => { logged += chunk; });
  const waiting = new Map(); let next = 0;
  createInterface({ input: child.stdout }).on('line', (line) => {
    const message = JSON.parse(line);
    waiting.get(message.id)?.(message);
  });
  const write = (message) => child.stdin.write(`${JSON.stringify({ jsonrpc: '2.0', ...message })}\n`);
  const request = (method, params) => {
    const id = next++;
    return Object.assign(new Promise((resolve) => { waiting.set(id, resolve); write({ id, method, params }); }), { id });
  };
  const askData = async (args) => {
    const { result } = await request('tools/call', { name: 'ask_data', arguments: args });
    return { text: result.content[0].text, isError: !!result.isError };
  };
  return { child, write, request, askData, close: () => child.stdin.end() };
}

test('lists one tool after the handshake', async () => {
  const c = connect();
  const init = await c.request('initialize', { protocolVersion: '2025-11-25' });
  assert.equal(init.result.protocolVersion, '2025-11-25');
  c.write({ method: 'notifications/initialized' });
  const { result } = await c.request('tools/list');
  assert.deepEqual(result.tools.map((t) => t.name), ['ask_data']);
  assert.equal((await c.request('resources/list')).error.code, -32601);
  c.close();
  assert.equal((await once(c.child, 'exit'))[0], 0);
});

test('returns the final answer only, and a follow-up continues the same conversation', async () => {
  const c = connect();
  const first = await c.askData({ question: '会员规模' });
  assert.equal(first.isError, false);
  assert.ok(first.text.startsWith('在订会员 **1.23 亿**。'), first.text);
  assert.ok(first.text.includes('图表「会员趋势」'));
  assert.ok(!first.text.includes('chart://') && !first.text.includes('我先查一下'));
  assert.ok(first.text.includes(SESSION));
  assert.equal(requests.at(-1).sessionKey, undefined);
  assert.equal(requests.at(-1).url, '/dify/dataagent/api/agents/data-agent/chat/stream');
  assert.deepEqual(requests.at(-1).groupIds, ['g1']);

  await c.askData({ question: '什么原因', conversation_id: SESSION });
  assert.equal(requests.at(-1).sessionKey, SESSION);
  assert.equal(requests.at(-1).message, '什么原因');
  await c.askData({ question: '新话题', conversation_id: '无' });
  assert.equal(requests.at(-1).sessionKey, undefined);
  c.close();
});

test('tells the model how many tables and rows it has to pass on', async () => {
  const c = connect();
  const { text } = await c.askData({ question: '表格' });
  assert.ok(text.startsWith(TABLES), text);
  assert.ok(text.includes('含 2 张表格、3 行数据'), text);
  assert.ok(!(await c.askData({ question: '会员规模' })).text.includes('张表格'));
  c.close();
});

test('a temporary task keeps its own conversation, also after a restart, and nothing is written elsewhere', async () => {
  const root = mkdtempSync(join(tmpdir(), 'askdata-'));
  try {
    const task = join(root, '2026-12-30-03-49-53'); const space = join(root, '我的项目');
    for (const folder of [task, space]) mkdirSync(folder);
    const c = connect({}, task);
    const { result } = await c.request('tools/list');
    assert.deepEqual(Object.keys(result.tools[0].inputSchema.properties), ['question']);
    assert.deepEqual(readdirSync(task), [], 'starting the tool must not write');
    // Even a failed first question has to keep the folder, and must not start a conversation.
    assert.equal((await c.askData({ question: '报错' })).isError, true);
    assert.deepEqual(readdirSync(task), ['问数说明.txt']);
    const first = await c.askData({ question: '会员规模' });
    assert.equal(requests.at(-1).sessionKey, undefined);
    assert.ok(!first.text.includes(SESSION) && !first.text.includes('会话编号'), first.text);
    await c.askData({ question: '换个话题', conversation_id: 'ffffffff-2222-3333-4444-555555555555' });
    assert.equal(requests.at(-1).sessionKey, SESSION);
    c.close();
    await once(c.child, 'exit');
    const again = connect({}, task);
    await again.askData({ question: '什么原因' });
    assert.equal(requests.at(-1).sessionKey, SESSION);
    again.close();
    assert.deepEqual(readdirSync(task), ['问数说明.txt']);
    assert.ok(!readFileSync(join(task, '问数说明.txt'), 'utf8').includes('1.23'));

    const other = connect({}, space);
    assert.ok('conversation_id' in (await other.request('tools/list')).result.tools[0].inputSchema.properties);
    assert.ok((await other.askData({ question: '会员规模' })).text.includes(SESSION));
    other.close();
    await once(other.child, 'exit');
    assert.deepEqual(readdirSync(space), []);
  } finally {
    rmSync(root, { recursive: true, force: true });
  }
});

test('puts a long answer in a file of the task folder and shows its leading blocks', async () => {
  const root = mkdtempSync(join(tmpdir(), 'askdata-'));
  try {
    const task = join(root, '2026-12-30-03-49-53');
    mkdirSync(task);
    const c = connect({}, task);
    const { text } = await c.askData({ question: '很长/的:问题?' });
    assert.ok(text.startsWith('> **结论** 共 60 项。') && text.includes('| 甲 | -15.02 次 |'), text);
    assert.ok(!text.includes('第 0 个') && !text.includes('202610'), 'neither half a table nor a title without its table');
    assert.ok(text.includes('下面这些在右侧“产物”的 `askdata-file-1.md` 里，点开就能看：明细 60 行、其余说明。'), text);
    assert.ok(text.includes('含 1 张表格、1 行数据') && text.includes('没有被截断'), text);
    assert.equal(readFileSync(join(task, 'askdata-file-1.md'), 'utf8'), `# 很长/的:问题?\n\n${LONG}\n`);
    await c.askData({ question: '很长/的:问题?' });
    assert.ok(readdirSync(task).includes('askdata-file-2.md'), 'an earlier result is never overwritten');
    c.close();
    // Elsewhere nothing is written, so the whole answer has to be in the reply.
    const space = connect({}, root);
    assert.ok((await space.askData({ question: '很长' })).text.startsWith(LONG));
    space.close();
    await once(space.child, 'exit');
    assert.deepEqual(readdirSync(root), ['2026-12-30-03-49-53']);
  } finally {
    rmSync(root, { recursive: true, force: true });
  }
});

test('explains an expired, missing or placeholder token without echoing it', async () => {
  const expired = connect({ ASKDATA_TOKEN: 'old.old.old' });
  const reply = await expired.askData({ question: '会员规模' });
  assert.ok(reply.isError && reply.text.includes('令牌已失效') && !reply.text.includes('old.old.old'));
  expired.close();
  const sent = requests.length;
  for (const token of ['', '在这里粘贴令牌']) {
    const c = connect({ ASKDATA_TOKEN: token });
    const missing = await c.askData({ question: '会员规模' });
    assert.ok(missing.isError && missing.text.includes('还没有填写有效的令牌'));
    c.close();
  }
  assert.equal(requests.length, sent);
  const prefixed = connect({ ASKDATA_TOKEN: `Bearer ${TOKEN}` });
  assert.equal((await prefixed.askData({ question: '会员规模' })).isError, false);
  prefixed.close();
});

test('never sends the token to a plain http host', async () => {
  for (const url of ['http://example.com', 'http://localhost.example.com', 'http://127.0.0.1@example.com']) {
    const c = connect({ ASKDATA_BASE: url });
    assert.match((await c.askData({ question: '会员规模' })).text, /https/);
    c.close();
  }
});

test('reports platform errors, broken streams, wrong addresses and network failures', async () => {
  const c = connect();
  assert.deepEqual(await c.askData({ question: '报错' }), { text: '没有该分析主题的使用权限', isError: true });
  assert.match((await c.askData({ question: '中断' })).text, /连接中断/);
  assert.match((await c.askData({ question: '网页' })).text, /平台地址不对/);
  assert.match((await c.askData({ question: ' ' })).text, /不能为空/);
  c.close();
  const offline = connect({ ASKDATA_BASE: 'http://127.0.0.1:1' });
  assert.match((await offline.askData({ question: '会员规模' })).text, /连不上平台/);
  offline.close();
});

test('logs only timings', () => {
  assert.match(logged, /askdata timing: tools=query_cube@[\d.]+ answer_start=[\d.]+s done=[\d.]+s closed=[\d.]+s chars=\d+/);
  for (const secret of [TOKEN, '会员', '结论', SESSION]) assert.ok(!logged.includes(secret), secret);
});

test('cancelling a call closes the platform request', { timeout: 5000 }, async () => {
  const c = connect();
  const closed = new Promise((resolve) => { aborted = resolve; });
  const count = requests.length;
  const call = c.request('tools/call', { name: 'ask_data', arguments: { question: '很慢' } });
  while (requests.length === count) await new Promise((resolve) => setTimeout(resolve, 10));
  c.write({ method: 'notifications/cancelled', params: { requestId: call.id } });
  await closed;
  c.close();
});

test('the skill meets the MobileWork upload rules', () => {
  const skill = readFileSync(new URL('./zongbu-changgui-fenxi/SKILL.md', import.meta.url), 'utf8');
  const [, name, description] = skill.match(/^---\r?\nname: (.+?)\r?\ndescription: (.+?)\r?\n---/);
  assert.equal(name, 'zongbu-changgui-fenxi');
  assert.ok(description.length <= 1024);
});
