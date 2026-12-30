import test from 'node:test';
import assert from 'node:assert/strict';
import { answerSources, answerTables, citeNumbers, groupReports, sourceCatalog, tablesBehind } from '../src/utils/answerSources.ts';
import { reportUrlPrefix } from '../src/api/reports.ts';
import { reportHref, reportIdFrom, validReportId } from '../src/utils/reportLink.ts';

const query = (extra, data, name) => ({ name: 'query_cube',
  result: `[WREN_QUERY_RECEIPT]${JSON.stringify({ tool: 'query_cube', sql: '', args: { cube: 'x' }, ...extra })}\n${JSON.stringify(data)}`
    + (name ? `\n\n**结果表（平台）：** ${name}（1 行，列：n）。` : '') });
const member = { table: 'vip_d', reportName: '会员日报', reportId: 'a1' };
const active = { table: 'active_d', reportName: '活跃日报', reportId: 'b2' };

test('grouped tables count physical names, keep distinct reports and deduplicate caliber names', () => {
  const sources = answerSources([
    query({ sources: [{ ...active, calibers: ['活跃'] }, { table: 'vip_d' }] }, { rows: [[1]] }),
    query({ sources: [{ ...active, calibers: ['上月活跃'] }] }, { rows: [[2]] }),
    query({ sources: [{ ...active, reportName: '渠道日报', reportId: 'c3', calibers: ['活跃'] }] }, { rows: [[3]] }),
    query({ sources: [{ table: 'vip_d', reportName: '会员日报' }, { table: 'vip_d', reportName: '会员明细' }] }, { rows: [[4]] }),
  ]);
  const tables = groupReports(answerTables(sources).tables);
  assert.deepEqual(tables.map(t => [t.name, t.count, t.reports.map(r => r.reportName)]),
    [['active_d', 2, ['活跃日报', '渠道日报']], ['vip_d', 0, ['会员日报', '会员明细']]]);
});

test('the catalog preserves receipt indices and includes both sides of a cross-query comparison', () => {
  const sources = answerSources([query({}, { rows: [[1]] }), query({ sources: [active] }, { rows: [[2]] }),
    query({ sources: [member] }, { rows: [[3]] })]);
  const catalog = sourceCatalog(sources, [{ source: 3, basis: [{ source: 2, row: 0 }, { source: 3, row: 0 }] }]);
  assert.deepEqual(catalog.map(s => s.id), [2, 3]);
  assert.deepEqual(groupReports(answerTables(catalog).tables).map(t => t.name), ['active_d', 'vip_d']);
});

test('no report button for offline input, empty answers or a file alone', () => {
  const sources = answerSources([query({ offline: ['提交数'] }, { columns: [], rows: [] }),
    { name: 'run_python', result: '### artifact: file.txt' }]);
  const catalog = sourceCatalog(sources, []);
  assert.deepEqual(catalog.map(s => s.id), [1]);
  assert.deepEqual(answerTables(catalog), { tables: [], offline: 1 });
  assert.deepEqual(sourceCatalog(sources.slice(1), []), []);
  assert.deepEqual(sourceCatalog([], []), []);
});

test('a pasted report address gives its id and only safe ids become links', () => {
  const id = '98622ba2f92b11f1ae1220658ed79c57';
  assert.equal(reportIdFrom(` https://dc.migu.cn/sdar/#/reportView?id=${id} `), id);
  assert.equal(reportIdFrom(`https://dc.migu.cn/sdar/#/reportView?tab=1&id=${id}&x=2`), id);
  assert.equal(reportIdFrom(id), id);
  assert.equal(validReportId(reportIdFrom('https://dc.migu.cn/sdar/#/home')), false);
  const prefix = 'https://dc.migu.cn/sdar/#/reportView?id=';
  assert.equal(reportHref(prefix, id), prefix + id);
  assert.equal(reportHref('', id), undefined);
  assert.equal(reportHref('javascript:alert(1)//', id), undefined);
  assert.equal(reportHref(prefix, 'a&b'), undefined);
});

test('an answer lists each source table once, with or without a report', () => {
  const sources = answerSources([
    query({ sources: [member] }, { columns: ['n'], rows: [[100]] }),
    query({ sources: [member] }, { columns: ['n'], rows: [[200]] }),
    query({ sources: [{ table: 'plain_d' }] }, { columns: ['n'], rows: [[300]] }),
  ]);
  assert.deepEqual(answerTables(sources).tables.map(t => [t.table, t.reportName, t.reportId]),
    [['vip_d', '会员日报', 'a1'], ['plain_d', undefined, undefined]]);
});

test('an assessment number has the report of its own item', () => {
  const [source] = answerSources([query({
    sources: [{ ...member, calibers: ['付费活跃', '播时用户'] }, { ...active, calibers: ['推荐转化率'] }],
    offline: ['爆款数量'],
  }, { columns: ['caliber', 'unit', 'actual_value', 'target_text'],
    rows: [['付费活跃', '万户', 2295.53, '9万户'], ['推荐转化率', '%', 9.19, '2%'], ['爆款数量', '', null, '57部']] })]);
  const all = answerTables([source]);
  assert.deepEqual(all.tables.map(t => [t.table, t.calibers.length]), [['vip_d', 2], ['active_d', 1]]);
  assert.equal(all.offline, 1);
  const cite = (answer, text) => citeNumbers(answer, [source]).find(c => c.text.startsWith(text));
  assert.deepEqual(tablesBehind(source, cite('推荐转化率 9.19%。', '9.19')).tables.map(t => t.reportId), ['b2']);
  assert.deepEqual(tablesBehind(source, { start: 0, end: 1, text: '57', kind: 'query', source: 1, cell: { row: 2, column: 3 } }), { tables: [], offline: ['爆款数量'] });
  // Without the item in the row, every table the query read is named.
  assert.equal(tablesBehind(source).tables.length, 2);
});

test('a calculation leads back to the queries it read, through other calculations', () => {
  const compute = (name, inputs) => ({ name: 'compute',
    result: `[COMPUTE_RECEIPT]${JSON.stringify({ tool: 'compute', name, inputs, sql: 'SELECT 1' })}\n{"columns":["d"],"rows":[[77]]}` });
  const sources = answerSources([
    query({ sources: [member] }, { columns: ['n'], rows: [[100]] }, 'q1'),
    query({ sources: [active] }, { columns: ['n'], rows: [[23]] }, 'q2'),
    compute('c1', ['q1', 'q2']), compute('c2', ['c1']), compute('c3', ['q2']),
  ]);
  assert.deepEqual(answerTables([sources[3]]).tables.map(t => t.reportId), ['a1', 'b2']);
  assert.deepEqual(answerTables([sources[4]]).tables.map(t => t.reportId), ['b2']);
});

test('a difference written by the model has the reports of both figures', () => {
  const sources = answerSources([
    query({ sources: [member] }, { columns: ['n'], rows: [[5000]] }),
    query({ sources: [active] }, { columns: ['n'], rows: [[3766]] }),
  ]);
  const cite = citeNumbers('分别是 5000 和 3766，相差 1234。', sources).find(c => c.text.startsWith('1234'));
  assert.deepEqual(tablesBehind(sources[0], cite, sources).tables.map(t => t.reportId), ['a1', 'b2']);
});

test('answers saved before reports existed stay as they were', () => {
  const [source] = answerSources([query({}, { columns: ['n'], rows: [[1]] })]);
  assert.deepEqual(answerTables([source]), { tables: [], offline: 0 });
  assert.deepEqual(tablesBehind(source), { tables: [], offline: [] });
});

test('the report address is asked for as the signed-in user', async () => {
  const saved = Object.fromEntries(['window', 'sessionStorage', 'fetch'].map(k => [k, Object.getOwnPropertyDescriptor(globalThis, k)]));
  try {
    globalThis.sessionStorage = { getItem: key => key === 'dataagent_token' ? 't1' : null };
    globalThis.window = { location: new URL('http://localhost/') };
    // Like the server: without the credential there is no address, and links lose their target.
    globalThis.fetch = async (_url, init) => new Headers(init?.headers).get('Authorization') === 'Bearer t1'
      ? new Response(JSON.stringify({ urlPrefix: 'https://bi/#/r?id=' })) : new Response(null, { status: 403 });
    assert.equal(await reportUrlPrefix(), 'https://bi/#/r?id=');
  } finally {
    for (const [k, d] of Object.entries(saved)) if (d) Object.defineProperty(globalThis, k, d); else delete globalThis[k];
  }
});
