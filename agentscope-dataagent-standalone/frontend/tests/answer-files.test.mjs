import test from 'node:test';
import assert from 'node:assert/strict';
import React from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import { answerSources } from '../src/utils/answerSources';
import { filesForAnswer, FileList } from '../src/components/AnswerFiles';
import { readTextSample } from '../src/components/answerFilePreview';

globalThis.window = { location: new URL('https://dataagent.test') };
const path = '/api/artifacts/91a3378a-f591-4f39-81e9-86b4e4a92f50/content';
const other = '/api/artifacts/74bee28e-e206-40bf-8f5e-936a29e389b2/content';
const query = (href, sources = []) => ({
  name: 'query_cube',
  result: `[WREN_QUERY_RECEIPT]${JSON.stringify({ sources })}\n` +
    '{"columns":["日活人数"],"rows":[[80],[90]],"truncated":true}\n' +
    `**数据文件：** data/result.csv（30 行 × 1 列，供下载）\n[下载查询数据](${href})`,
});
const python = (url, name = '每日趋势.png', type = 'image') => ({
  name: 'run_python',
  result: `### artifact:${name}\n- type: ${type}\n- size: 10\n` + (url ? `- path: ${url}\n` : ''),
});
const collect = tools => filesForAnswer(tools, answerSources(tools));
const markup = files => renderToStaticMarkup(React.createElement(FileList, { files }));

test('the saved query file keeps its receipt, row count and limit; a join is not named for its first table', () => {
  const table = { table: 'daily_users', reportName: '日活日报' };
  const [single, joint] = collect([query(path, [table]), query(other, [table, { table: 'daily_time' }])]);
  assert.equal(single.title, table.reportName);
  assert.equal(single.rows, '30');
  assert.deepEqual(single.query.rows, [[80], [90]]);
  assert.match(single.query.limits[0], /仅返回前 2 行/);
  assert.equal(joint.title, '查询结果 2');
});

test('deduplicate canonical download addresses but preserve same-name outputs from separate steps', () => {
  const deployed = process.env.DATAAGENT_TEST_BASE_PATH.slice(0, -1) + path;
  const files = collect([python(path), python(deployed + '?token=discard'), python(other)]);
  assert.deepEqual(files.map(f => f.href), [path, other]);
  const html = markup(files);
  assert.match(html, /分析步骤 1/);
  assert.match(html, /分析步骤 3/);
  assert.equal((html.match(/aria-label="下载 每日趋势.png"/g) ?? []).length, 2);
  assert.doesNotMatch(html, /<img|discard|\/api\//);
});

test('unsafe file paths are not offered, even with a malformed authority', () => {
  for (const url of ['https://outside.test/file', '//outside.test/image.png', '/api/auth/me', '/\\[invalid']) {
    assert.deepEqual(collect([query(url), python(url)]), []);
  }
  assert.equal(collect([python('/workspace/session/image.png')])[0].href.includes('workspace/file/binary'), true);
});

test('a failed step retains its output, and unsaved files do not offer fake downloads', () => {
  const failed = python(path);
  failed.result = '### exit_code: 1\n' + failed.result;
  const html = markup(collect([failed, python(undefined, 'aborted.txt', 'text')]));
  assert.match(html, /生成的文件可能不完整/);
  assert.match(html, /文件未保存/);
  assert.doesNotMatch(html, /下载 aborted.txt/);
  assert.match(html, /下载 每日趋势.png/);
});

test('legacy inline receipts still work, unknown binaries only offer a download', () => {
  const old = python(undefined, '分析.md', 'text');
  old.result = JSON.stringify(old.result + '- content:\n```\n本期示例\n```\n');
  const html = markup(collect([old, python(other, 'summary.zip', 'binary')]));
  assert.match(html, /下载 分析.md/);
  assert.match(html, /下载 summary.zip/);
  assert.equal((html.match(/>预览</g) ?? []).length, 1);
});

test('preview cancels a long response at the byte bound without a broken UTF-8 tail', async () => {
  let cancelled = false;
  const body = new ReadableStream({
    start(controller) {
      controller.enqueue(new TextEncoder().encode('x'.repeat(65535) + '后续内容'));
    },
    cancel() { cancelled = true; },
  });
  const sample = await readTextSample(new Response(body));
  assert.equal(cancelled, true);
  assert.equal(sample.clipped, true);
  assert.equal(sample.text, 'x'.repeat(65535));
  assert.deepEqual(await readTextSample(new Response('中文')), { text: '中文', clipped: false });
});
