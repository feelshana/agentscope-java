import test from 'node:test';
import assert from 'node:assert/strict';
import { connectFields, connectName, daysLeft } from '../src/utils/mobileworkConnect.ts';
import { downloadSkill, issueAccessToken, renewAccessToken } from '../src/api/accessToken.ts';

const TOPIC = '5a0e2712-6af2-4a05-99dd-88590de2430d';
const values = (token, topic = TOPIC) => Object.fromEntries(connectFields('https://data.example.com', '/dify/dataagent', topic, token).map(f => [f.label, f.value]));

test('the fields carry the deployment prefix, the topic and the whole header value', () => {
  assert.deepEqual(values('dak_x'), {
    '连接器名称': 'askdata-5a0e',
    'API 地址': `https://data.example.com/dify/dataagent/api/mcp/${TOPIC}`,
    '请求头名称': 'Authorization',
    '请求头的值': 'Bearer dak_x',
    '超时（毫秒）': '300000',
  });
  assert.notEqual(values('dak_x', '6b1f')['连接器名称'], values('dak_x')['连接器名称']);
});

test('without a token on screen the header value is empty, never a half-filled one', () => {
  assert.equal(values(null)['请求头的值'], '');
});

test('the days left round up and stop at zero', () => {
  const now = Date.parse('2026-12-30T02:00:00Z');
  assert.equal(daysLeft('2027-01-29T02:00:00Z', now), 30);
  assert.equal(daysLeft('2026-12-30T03:00:00Z', now), 1);
  assert.equal(daysLeft('2026-12-30T01:00:00Z', now), 0);
});

test('creating and renewing are separate requests and a refusal shows the server reason', async () => {
  const saved = { fetch: globalThis.fetch, sessionStorage: globalThis.sessionStorage, window: globalThis.window };
  globalThis.window = { location: { origin: 'https://data.example.com', href: 'https://data.example.com/' } };
  const calls = [];
  globalThis.sessionStorage = { getItem: () => 'signed-in', setItem() {}, removeItem() {} };
  globalThis.fetch = async (url, init) => {
    calls.push(`${init.method} ${String(url).replace(/^.*\/api/, '/api')}`);
    return calls.length === 1
      ? new Response(JSON.stringify({ exists: true, token: 'dak_x' }), { status: 200 })
      : new Response(JSON.stringify({ message: '还没有接入令牌，请先生成' }), { status: 404 });
  };
  try {
    assert.equal((await issueAccessToken()).token, 'dak_x');
    await assert.rejects(renewAccessToken(), /还没有接入令牌/);
    assert.deepEqual(calls, ['POST /api/access-token', 'POST /api/access-token/renew']);
  } finally { Object.assign(globalThis, saved); }
});

test('the skill package is requested for the chosen topic and saved under the name of the tool', async () => {
  const saved = { fetch: globalThis.fetch, sessionStorage: globalThis.sessionStorage, window: globalThis.window, document: globalThis.document };
  const { createObjectURL, revokeObjectURL } = URL;
  globalThis.window = { location: { origin: 'https://data.example.com', href: 'https://data.example.com/' } };
  globalThis.sessionStorage = { getItem: () => 'signed-in', setItem() {}, removeItem() {} };
  const links = [];
  globalThis.document = { createElement: () => { const link = { click() { links.push(link.download); }, remove() {} }; return link; }, body: { appendChild() {} } };
  URL.createObjectURL = () => 'blob:x'; URL.revokeObjectURL = () => {};
  const calls = [];
  globalThis.fetch = async (url, init) => {
    calls.push([String(url).replace(/^.*\/api/, '/api'), new Headers(init.headers).get('Authorization')]);
    return calls.length === 1 ? new Response('zip', { status: 200 })
      : new Response(JSON.stringify({ message: '这个分析主题不存在' }), { status: 404 });
  };
  try {
    await downloadSkill(TOPIC, connectName(TOPIC));
    assert.deepEqual(calls[0], [`/api/mcp-skill/${TOPIC}`, 'Bearer signed-in']);
    assert.deepEqual(links, ['askdata-5a0e.zip']);
    assert.equal(connectName(TOPIC), values('dak_x')['连接器名称']);
    await assert.rejects(downloadSkill(TOPIC, 'x'), /这个分析主题不存在/);
    assert.equal(links.length, 1);
  } finally { Object.assign(globalThis, saved); Object.assign(URL, { createObjectURL, revokeObjectURL }); }
});
