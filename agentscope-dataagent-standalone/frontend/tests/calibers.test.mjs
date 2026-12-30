import test from 'node:test';
import assert from 'node:assert/strict';
import { caliberRequest, caliberSource, conditionLines, reviewProgress } from '../src/components/modeling/caliberPresentation.ts';

const table = (over) => ({ model: 'vip_m', listPath: null, subject: null, status: 'DRAFTABLE', documents: ['会员.md', '体育.md'],
  changedDocuments: [], viewName: null, cubeName: null, errors: [], rows: [], conflicts: [], ...over });

test('a new list is drafted from every declaring document', () => {
  assert.equal(caliberRequest(table({})), '请按业务文档《会员.md》、《体育.md》为模型 vip_m 起草口径清单。');
});
test('an outdated list is updated only from the changed documents and keeps other rows', () => {
  const text = caliberRequest(table({ listPath: 'calibers/vip_m.yml', status: 'OUTDATED', changedDocuments: ['体育.md'] }));
  assert.match(text, /《体育\.md》更新模型 vip_m 的口径清单 calibers\/vip_m\.yml/);
  assert.doesNotMatch(text, /会员\.md/);
  assert.match(text, /其余保持原样/);
});
test('row sources name the document they came from', () => {
  assert.equal(caliberSource({ source: { kind: 'document', document: '会员.md' } }), '文档');
  assert.equal(caliberSource({ source: { kind: 'edit', document: null } }), '手工编辑');
  assert.equal(caliberSource({ source: null }), '—');
});
test('conditions render one column per line and mark unrestricted columns', () => {
  assert.deepEqual(conditionLines({ where: { vip_type_2: ['不限'], vip_type_3: ['钻石会员', '黄金会员'] } }), [
    { column: 'vip_type_2', text: '不限', unrestricted: true },
    { column: 'vip_type_3', text: '= 钻石会员 或 黄金会员', unrestricted: false },
  ]);
});
test('columns with the same value share one line in their first position', () => {
  assert.deepEqual(conditionLines({ where: { a: ['全部'], b: ['体育赛事'], c: ['全部'], d: ['不限'], e: ['不限'] } }), [
    { column: 'a、c', text: '= 全部', unrestricted: false },
    { column: 'b', text: '= 体育赛事', unrestricted: false },
    { column: 'd、e', text: '不限', unrestricted: true },
  ]);
});
test('review progress counts passed calibers only', () => {
  assert.deepEqual(reviewProgress({ rows: [{ review: 'PASSED' }, { review: 'VERIFY_PENDING' }, { review: 'PROBLEM' }] }), { passed: 1, total: 3 });
});

test('table selection keys and scope dimensions read as one line each (spec149 P5)', async () => {
  const { keyText, scopeText } = await import('../src/components/modeling/caliberPresentation.ts');
  assert.equal(keyText({ name: '咪咕视频', synonyms: ['视频'] }), '咪咕视频（视频）');
  assert.equal(keyText({ name: '会员', synonyms: [] }), '会员');
  assert.match(keyText(null), /未写/);
  assert.equal(scopeText({ column: 'province_name', name: 'province', label: '省份', total: '全国', defaultValue: '全国', values: ['全国', '浙江'] }),
    '省份 province_name（维度 province）：汇总 全国，未指定时取 全国，取值 全国、浙江');
  assert.match(scopeText({ column: 'channel_type', name: 'channel', label: null, total: null, defaultValue: '全部', values: [] }), /^channel channel_type（维度 channel）：汇总 未写，未指定时取 全部$/);
});

test('a list ships whole, so every unfinished caliber is named as a blocker', async () => {
  const { publishBlockers } = await import('../src/components/modeling/caliberPresentation.ts');
  const rows = [{ name: '咪咕视频会员总体', review: 'VERIFY_PENDING' }, { name: '足球通', review: 'PASSED' },
    { name: '篮球通', review: 'PROBLEM' }, { name: '中超会员', review: 'REVIEW_PENDING' }, { name: 'UFC会员', review: 'PASSED' }];
  assert.deepEqual(publishBlockers({ rows, conflicts: [{ caliber: 'UFC会员' }], scenarioReviewed: false, errors: [] }),
    ['表说明待核查', '咪咕视频会员总体（待验证）', '篮球通（有问题）', '中超会员（待核查）', 'UFC会员（冲突）']);
  assert.deepEqual(publishBlockers({ rows: [{ name: '足球通', review: 'PASSED' }], conflicts: [], scenarioReviewed: true, errors: [] }), []);
});
test('the published state says what query uses for the table now', async () => {
  const { publishedText } = await import('../src/components/modeling/caliberPresentation.ts');
  assert.match(publishedText({ published: 'NONE', publishable: false }), /不能发布/);
  assert.match(publishedText({ published: 'NONE', publishable: true }), /下次发布后/);
  assert.match(publishedText({ published: 'OLDER', publishable: false }), /不能发布.*上一版/);
  assert.match(publishedText({ published: 'CURRENT', publishable: true }), /^已发布/);
});
test('cases that can be judged but have no verdict are listed', async () => {
  const { undecided } = await import('../src/components/modeling/caliberPresentation.ts');
  const checks = [{ caliber: '咪咕视频会员总体', error: null }, { caliber: '足球通', error: null }, { caliber: '篮球通', error: '展开失败' }];
  assert.deepEqual(undecided(checks, { 足球通: 'EXPECTED' }), ['咪咕视频会员总体']);
  assert.deepEqual(undecided(null, {}), []);
});

test('finished document turns queue a caliber turn per table a document declares (spec149 P6)', async () => {
  const { autoDraftable, caliberLabel, unfinishedLists } = await import('../src/components/modeling/caliberPresentation.ts');
  const tables = [
    table({ model: 'a', status: 'DRAFTABLE', documents: ['a.md'] }),
    table({ model: 'b', status: 'DRAFTABLE', documents: [] }),
    table({ model: 'c', status: 'OUTDATED', listPath: 'calibers/c.yml', documents: ['c.md'], publishable: true }),
    table({ model: 'd', status: 'CURRENT', listPath: 'calibers/d.yml', documents: ['d.md'], publishable: false }),
  ];
  assert.deepEqual(autoDraftable(tables).map(t => t.model), ['a', 'c']);
  assert.equal(caliberLabel(tables[0]), '为 a 起草口径清单');
  assert.equal(caliberLabel(tables[2]), '按文档更新 c 的口径清单');
  assert.deepEqual(unfinishedLists(tables).map(t => t.model), ['d']);
});

test('the row edit form starts from the row and refuses what cannot compile (spec153 P1.5)', async () => {
  const { rowEditOf, columnText, splitWords, editProblems, rowEditChanged } = await import('../src/components/modeling/caliberPresentation.ts');
  const r = { name: '咪咕视频APP', group: '咪咕视频', synonyms: ['咪咕视频APP', '视频APP'], where: { client_type: ['咪咕视频'], pid1: ['小屏'] },
    note: null, pending: '待定', combine: null, unit: '人', measure: null };
  const edit = rowEditOf(r);
  assert.deepEqual(edit, { group: '咪咕视频', synonyms: ['视频APP'], where: { client_type: ['咪咕视频'], pid1: ['小屏'] }, unit: '人', note: '', pending: '待定', combine: false, measure: '' });
  // A caliber that reports another measure column keeps it in the form.
  assert.equal(rowEditOf({ ...r, measure: 'vert_dur_ratio' }).measure, 'vert_dur_ratio');
  assert.equal(rowEditChanged(r, edit), false);
  edit.where.client_type.push('咪咕视讯');
  assert.equal(rowEditChanged(r, edit), true);
  assert.equal(r.where.client_type.length, 1);
  assert.match(editProblems(edit)[0], /合并统计/);
  assert.deepEqual(editProblems({ ...edit, combine: true }), []);
  assert.deepEqual(editProblems({ ...edit, where: {} }), ['至少要有一个取数条件']);
  assert.deepEqual(editProblems({ ...edit, where: { a: [' '] } }), ['条件 a 至少要有一个取值']);
  assert.equal(columnText([{ name: 'client_type', label: '产品', values: null }], 'CLIENT_TYPE'), '产品（CLIENT_TYPE）');
  assert.equal(columnText([], 'pid1'), 'pid1');
  assert.deepEqual(splitWords('视频、 咪咕视频，视频\nAPP'), ['视频', '咪咕视频', 'APP']);
});

test('the verification page shows only the WHERE clause of a caliber segment', async () => {
  const { whereClause } = await import('../src/components/modeling/caliberPresentation.ts');
  const segment = "SELECT '咪咕视频APP' AS caliber_name, 'where 说明' AS caliber_note, cnt\nFROM t\nWHERE company_name = '咪咕视讯'\n  AND pid1 = '小屏'";
  assert.equal(whereClause(segment), "WHERE company_name = '咪咕视讯'\n  AND pid1 = '小屏'");
  assert.equal(whereClause('SELECT 1 FROM t'), null);
});

// spec153: the caliber page in steps.
const listed = (over) => table({ listPath: 'calibers/m.yml', status: 'CURRENT', scenarioReviewed: true, scenario: null,
  scopeIssues: [], ruleWarnings: [], published: 'NONE', publishable: false, ...over });
const row = (name, review, over) => ({ name, review, group: null, valueIssues: [], ...over });
const scenario = (over) => ({ business: { name: '咪咕视频', synonyms: [] }, audience: { name: '会员', synonyms: [] },
  time: { column: 'stat_month', grain: 'month', format: 'yyyyMM' }, measures: [{ column: 'cnt', name: 'cnt', label: '会员数', isDefault: true }], ...over });

test('each table is in exactly one stage and a wrong verdict sends it back to review (spec153)', async () => {
  const { caliberStage, nextStep, stageCounts } = await import('../src/components/modeling/caliberPresentation.ts');
  assert.equal(caliberStage(table({})), 'draft');
  assert.equal(caliberStage(listed({ status: 'OUTDATED' })), 'draft');
  assert.equal(caliberStage(listed({ rows: [row('a', 'PASSED'), row('b', 'REVIEW_PENDING')] })), 'review');
  assert.equal(caliberStage(listed({ scenarioReviewed: false, rows: [row('a', 'PASSED')] })), 'review');
  assert.equal(caliberStage(listed({ rows: [row('a', 'PASSED'), row('b', 'PROBLEM')] })), 'review');
  assert.equal(caliberStage(listed({ rows: [row('a', 'PASSED'), row('b', 'VERIFY_PENDING')] })), 'verify');
  assert.equal(caliberStage(listed({ rows: [row('a', 'PASSED')] })), 'ready');
  assert.deepEqual(nextStep(table({})), { label: '起草口径清单', step: 'draft' });
  // A caliber knowledge base lists tables without a document; their next step is the upload.
  assert.deepEqual(nextStep(table({ status: 'NO_DOCUMENT', documents: [] })), { label: '上传业务文档', step: 'document' });
  assert.equal(caliberStage(table({ status: 'NO_DOCUMENT', documents: [] })), 'draft');
  assert.deepEqual(nextStep(listed({ status: 'OUTDATED' })), { label: '按文档更新', step: 'draft' });
  assert.deepEqual(nextStep(listed({ scenarioReviewed: false, rows: [row('a', 'REVIEW_PENDING')] })), { label: '开始核对', step: 'review' });
  assert.deepEqual(nextStep(listed({ rows: [row('a', 'PASSED'), row('b', 'REVIEW_PENDING')] })), { label: '继续核对', step: 'review' });
  assert.deepEqual(nextStep(listed({ rows: [row('b', 'PROBLEM')] })), { label: '修改有问题的口径', step: 'review' });
  assert.deepEqual(nextStep(listed({ rows: [row('b', 'VERIFY_PENDING')] })), { label: '开始验证', step: 'verify' });
  assert.deepEqual(nextStep(listed({ rows: [row('b', 'PASSED')], published: 'NONE' })), { label: '去发布', step: 'publish' });
  assert.deepEqual(nextStep(listed({ rows: [row('b', 'PASSED')], published: 'OLDER' })), { label: '去发布', step: 'publish' });
  assert.deepEqual(nextStep(listed({ rows: [row('b', 'PASSED')], published: 'CURRENT' })), { label: '查看口径', step: 'review' });
  assert.deepEqual(stageCounts([table({}), listed({ rows: [row('b', 'VERIFY_PENDING')] }), listed({ rows: [] })]), { draft: 1, review: 0, verify: 1, ready: 1 });
});

test('completed tables lead to the next verifiable table or to review while the knowledge base is blocked', async () => {
  const { nextCaliberTable } = await import('../src/components/modeling/caliberPresentation.ts');
  const done = listed({ model: 'done', rows: [row('a', 'PASSED')], ruleWarnings: ['非阻断提示'] });
  const review = listed({ model: 'review', rows: [row('a', 'REVIEW_PENDING'), row('b', 'VERIFY_PENDING')] });
  const verify = listed({ model: 'verify', rows: [row('a', 'VERIFY_PENDING')] });
  const draft = listed({ model: 'draft', status: 'OUTDATED', rows: [row('a', 'VERIFY_PENDING')] });
  assert.deepEqual(nextCaliberTable([done, review, draft, verify], done.model), {
    next: { table: verify, step: 'verify' }, remaining: 3, blocked: true,
  });
  assert.deepEqual(nextCaliberTable([done, draft, review], done.model), {
    next: { table: review, step: 'review' }, remaining: 2, blocked: true,
  });
  assert.deepEqual(nextCaliberTable([done, draft], done.model), { next: null, remaining: 1, blocked: true });
  assert.deepEqual(nextCaliberTable([done], done.model), { next: null, remaining: 0, blocked: false });
});

test('the review queue puts the table description first and moves to the next item to do (spec153)', async () => {
  const { reviewQueue, nextTodo, stepProgress, SCENARIO_ITEM } = await import('../src/components/modeling/caliberPresentation.ts');
  const t = listed({ scenario: scenario(), scenarioReviewed: false, conflicts: [{ caliber: 'c' }],
    rows: [row('a', 'PASSED', { group: '会员类型' }), row('b', 'REVIEW_PENDING'), row('c', 'REVIEW_PENDING'), row('d', 'PROBLEM'), row('e', 'REVIEW_PENDING')] });
  assert.deepEqual(reviewQueue(t, 'all').map(i => [i.id, i.state]),
    [[SCENARIO_ITEM, 'todo'], ['a', 'done'], ['b', 'todo'], ['c', 'conflict'], ['d', 'problem'], ['e', 'todo']]);
  assert.equal(reviewQueue(t, 'all')[1].group, '会员类型');
  assert.equal(reviewQueue(t, 'all')[2].group, '未分组');
  assert.deepEqual(reviewQueue(t, 'todo').map(i => i.id), [SCENARIO_ITEM, 'b', 'c', 'd', 'e']);
  assert.deepEqual(reviewQueue(t, 'problem').map(i => i.id), ['c', 'd']);
  assert.deepEqual(reviewQueue(t, 'done').map(i => i.id), ['a']);
  assert.equal(nextTodo(t, 'b'), 'e');
  assert.equal(nextTodo(t, 'e'), SCENARIO_ITEM);
  assert.equal(nextTodo(listed({ rows: [row('a', 'PASSED')] }), 'a'), null);
  assert.deepEqual(stepProgress(t), { reviewed: 2, reviewTotal: 6, passed: 1, problems: 1, verifyTotal: 5 });
});

test('the publish check blocks unfinished lists and only hints at missing values (spec153)', async () => {
  const { publishCheck, caliberReleaseBlocker, selectionDirectory } = await import('../src/components/modeling/caliberPresentation.ts');
  const unfinished = listed({ model: 'vip', subject: '会员规模', scenario: scenario({ measures: [{ column: 'cnt', name: 'cnt', label: '会员数', isDefault: false }] }),
    rows: [row('a', 'REVIEW_PENDING', { valueIssues: [{ column: 'vip_type', value: '篮球通会员', kind: 'missing' }] }), row('b', 'VERIFY_PENDING'), row('c', 'PROBLEM')] });
  const done = listed({ model: 'active', subject: '活跃用户', scenario: scenario({ audience: { name: '活跃用户', synonyms: [] } }), rows: [row('x', 'PASSED')] });
  const check = publishCheck([unfinished, done, table({ model: 'new', documents: ['n.md'] }),
    table({ model: 'bare', status: 'NO_DOCUMENT', documents: [] })]);
  assert.deepEqual(check.blocking.map(i => [i.title, i.step]), [
    ['会员规模：1 项未核对', 'review'], ['会员规模：1 个口径验证不符合', 'review'], ['会员规模：1 个口径待验证', 'verify'],
    ['new：还没有口径清单', 'draft'], ['bare：还没有业务文档', 'document']]);
  assert.deepEqual(check.hints.map(i => i.title), ['会员规模：1 项取值提示', '会员规模：没有默认指标']);
  assert.deepEqual(check.ready.map(i => i.title), ['活跃用户：口径已完成', '选表目录无重叠']);
  assert.equal(caliberReleaseBlocker([done]), null);
  assert.equal(caliberReleaseBlocker([]), null);
  assert.equal(caliberReleaseBlocker([unfinished]), '口径未完成：会员规模：1 项未核对 等 3 项');
  assert.deepEqual(selectionDirectory([unfinished]).map(d => [d.business, d.audience, d.metric, d.grain]), [['咪咕视频', '会员', '无，先问', '按月']]);
  const twin = listed({ model: 'vip2', scenario: scenario(), rows: [row('y', 'PASSED')] });
  const overlap = publishCheck([listed({ model: 'vip1', scenario: scenario(), rows: [row('z', 'PASSED')] }), twin]);
  assert.match(overlap.hints[0].title, /选表目录重叠：咪咕视频 × 会员/);
  assert.ok(!overlap.ready.some(i => i.title === '选表目录无重叠'));
});

test('recent and sampled absences retain their scope in publish hints', async () => {
  const { publishCheck } = await import('../src/components/modeling/caliberPresentation.ts');
  const done = listed({ subject: '会员规模',
    rows: [row('a', 'PASSED', { valueIssues: [{ column: 'channel', value: '省侧', kind: 'recent' }] })],
    scopeIssues: [{ column: 'province', value: '全国', kind: 'sample' }] });
  const check = publishCheck([done]);
  assert.equal(check.blocking.length, 0);
  assert.equal(check.hints[0].detail, '最新一期中未见 1 项 · 样本中未见 1 项。以业务文档为准。');
});

test('question routes read in business words and their conflicts block publishing (spec156)', async () => {
  const { publishCheck, routeText } = await import('../src/components/modeling/caliberPresentation.ts');
  const measures = [
    { column: 'cnt_zd', name: 'members', label: '主动订购数', isDefault: true, synonyms: [] },
    { column: 'cnt_zd_qcj', name: 'order_count_all_scene', label: null, isDefault: false, synonyms: [] },
  ];
  assert.equal(routeText({ ask: ['会员活跃', '会员入端'], measures: ['members', 'order_count_all_scene'], calibers: [], note: '并列展示，不相加' }, measures),
    '问“会员活跃”“会员入端”时：主动订购数（members，默认）、cnt_zd_qcj（order_count_all_scene） · 并列展示，不相加');
  assert.equal(routeText({ ask: ['NBA会员'], measures: [], calibers: ['NBA球队通', 'NBA联盟通'], note: null }, measures),
    '问“NBA会员”时：按问题选指标；口径 NBA球队通、NBA联盟通');
  const done = listed({ model: 'vip', subject: '会员规模', scenario: scenario(), rows: [row('x', 'PASSED')],
    routeIssues: ['问法「会员入端」同时路由到多张表（会员规模、活跃用户），问数无法确定查哪张；请只保留在一张表'] });
  const check = publishCheck([done]);
  assert.deepEqual(check.blocking.map(i => [i.title, i.step]), [['会员规模：问题路由冲突', 'review']]);
  assert.match(check.blocking[0].detail, /同时路由到多张表/);
});

test('rule conditions block and unknown rule names hint once for the whole knowledge base (spec157)', async () => {
  const { publishCheck } = await import('../src/components/modeling/caliberPresentation.ts');
  const shared = { ruleConditions: ['knowledge/rules/old.md 写了取数条件：“vip_type_4 = 篮球”'], ruleReferences: ['knowledge/rules/old.md 引用的 `order_cnt` 不在口径清单或模型中'] };
  const a = listed({ model: 'vip', subject: '会员规模', scenario: scenario(), rows: [row('x', 'PASSED')], ...shared });
  const b = listed({ model: 'active', subject: '活跃用户', scenario: scenario({ audience: { name: '活跃用户', synonyms: [] } }), rows: [row('y', 'PASSED')], ...shared });
  const check = publishCheck([a, b]);
  assert.deepEqual(check.blocking.map(i => i.title), ['业务规则写了取数条件']);
  assert.deepEqual(check.hints.filter(i => i.title.startsWith('业务规则')).map(i => i.title), ['业务规则引用的名称不存在']);
});

test('visual caliber table binding injects 适用模型 header only when absent', async () => {
  const { ensureCaliberModelHeader } = await import('../src/components/modeling/caliberPresentation.ts');
  assert.equal(ensureCaliberModelHeader('# 用户口径\n内容', '用户'), '适用模型：`用户`\n\n# 用户口径\n内容');
  assert.equal(ensureCaliberModelHeader('适用模型：`用户`\n\n# 用户口径', '视频'), '适用模型：`用户`\n\n# 用户口径');
  assert.equal(ensureCaliberModelHeader('适用表: 用户\n内容', '用户'), '适用表: 用户\n内容');
  assert.equal(ensureCaliberModelHeader('# 通用文档', ''), '# 通用文档');
});

test('document provenance highlights the matching caliber line and WHERE splits top-level AND clauses', async () => {
  const { findDocumentExcerpt, formatWhereConditions } = await import('../src/components/modeling/caliberPresentation.ts');
  const doc = '适用模型：`用户`\n\n| 口径名 | 条件 |\n| 活跃用户 | status = active |\n| 会员用户 | vip = 1 |';
  const hit = findDocumentExcerpt(doc, ['会员用户', 'vip']);
  assert.equal(hit.firstMatchLine, 4);
  assert.equal(hit.matchedTerm, '会员用户');
  assert.deepEqual(hit.matchIndices, [4]);
  const fallback = findDocumentExcerpt(doc, ['不存在的口径', 'status = active']);
  assert.equal(fallback.firstMatchLine, 3);
  assert.equal(fallback.matchedTerm, 'status = active');

  assert.deepEqual(
    formatWhereConditions("WHERE company_name = 'A AND B'\n  AND (vip_type = '钻石' OR vip_type = '黄金')\n  AND status = 'active'"),
    ["company_name = 'A AND B'", "(vip_type = '钻石' OR vip_type = '黄金')", "status = 'active'"],
  );
  assert.deepEqual(formatWhereConditions(null), []);
});

test('isRedundantConditionText suppresses duplicate free-text condition summaries', async () => {
  const { isRedundantConditionText } = await import('../src/components/modeling/caliberPresentation.ts');
  const lines = conditionLines({ where: { vip_type: ['无'], device: ['不限'] } });
  assert.equal(isRedundantConditionText('vip_type=无', lines), true);
  assert.equal(isRedundantConditionText("vip_type = '无'", lines), true);
  assert.equal(isRedundantConditionText('未开通 VIP 的普通注册用户', lines), false);
});

test('the rules page lists hand-written rule files only, never the generated caliber index (spec156)', async () => {
  const { isRuleFile } = await import('../src/components/modeling/ruleText.ts');
  assert.equal(isRuleFile('knowledge/rules/general.md'), true);
  assert.equal(isRuleFile('knowledge/rules/naming.md'), true);
  assert.equal(isRuleFile('knowledge/rules/calibers.md'), false);
  assert.equal(isRuleFile('knowledge/rules/sub/x.md'), false);
});

test('a caliber knowledge base offers question routes and terms, keeping sections that hold rules (spec157)', async () => {
  const { sectionsFor, SECTIONS } = await import('../src/components/modeling/ruleText.ts');
  assert.deepEqual(sectionsFor(false), SECTIONS);
  assert.deepEqual(sectionsFor(true).map(s => [s.heading, s.label]), [['Canonical tables', '问题路由'], ['Naming conventions', '术语']]);
  assert.deepEqual(sectionsFor(true, new Set(['Default filters'])).map(s => s.label), ['问题路由', '默认过滤', '术语']);
});

test('the model\'s table catalog is split into its tables and the text every question also gets', async () => {
  const { splitCatalog } = await import('../src/components/modeling/ruleText.ts');
  const { tables, rest } = splitCatalog('\n# 口径问数：怎么查\n\n1. 先选表\n\n# 表目录\n\n每张表一段。\n'
    + '\n## vip_metrics（会员（在订），按日）\n- 指标：会员数\n\n## play_detail（对象统计表：剧集）\n- 查法：run_sql\n'
    + '\n# 通用规则\n\n- 不相加\n\n# 人写的业务规则\n\n## 问题路由\n- 问活跃');
  assert.deepEqual(tables, [
    { name: 'vip_metrics', title: '会员（在订），按日', body: '- 指标：会员数' },
    { name: 'play_detail', title: '对象统计表：剧集', body: '- 查法：run_sql' },
  ]);
  assert.match(rest, /^# 口径问数：怎么查[\s\S]*# 通用规则[\s\S]*## 问题路由\n- 问活跃$/);
  assert.deepEqual(splitCatalog(''), { tables: [], rest: '' });
});

test('the overview says which tables answer only their calibers and which are detail tables (spec160 §17)', async () => {
  const { tableTypeSummary } = await import('../src/components/modeling/caliberPresentation.ts');
  const row = (name) => ({ name, group: null, condition: '', where: {}, synonyms: [], note: null, pending: null, combine: null, source: null, valueIssues: [] });
  const summary = tableTypeSummary([
    table({ model: 'active', subject: '活跃', listPath: 'calibers/active.yml', rows: [row('咪咕视频APP'), row('全场景'), row('小屏'), row('大屏')] }),
    table({ model: 'rpt', subject: '内容播放', listPath: 'details/play.yml', kind: 'DETAIL', viewName: 'play_detail', rows: [] }),
    table({ model: 'vip', subject: null, listPath: null }),
    table({ model: 'hq', subject: '高质量播放', listPath: 'calibers/hq.yml', rows: [row('整表')] }),
  ]);
  assert.deepEqual(summary.caliber, [
    { model: 'active', title: '活跃', whole: false, count: 4, examples: ['咪咕视频APP', '全场景', '小屏'] },
    { model: 'hq', title: '高质量播放', whole: true, count: 0, examples: [] },
  ]);
  assert.deepEqual(summary.detail, [{ model: 'rpt', title: '内容播放', entry: 'play_detail' }]);
  assert.deepEqual(summary.undrafted, ['vip']);
});

test('spec163 A4: batch creation names one caliber per value and skips names in use', async () => {
  const { batchRows, emptyRowEdit } = await import('../src/components/modeling/caliberPresentation.ts');
  const rows = batchRows('vip_type_6', ['足球通', '篮球通', '足球通'], '{取值}会员', emptyRowEdit(), ['篮球通会员']);
  assert.deepEqual(rows.map(r => r.name), ['足球通会员']);
  assert.deepEqual(rows[0].row.where, { vip_type_6: ['足球通'] });
  assert.equal(rows[0].original, null);
  assert.deepEqual(batchRows('c', ['x'], '前缀', emptyRowEdit(), []).map(r => r.name), ['前缀x']);
});

test('spec163 A4: dimension settings need a total for scope and one column per wording', async () => {
  const { conditionColumns, dimensionProblems, toDimensionSettings } = await import('../src/components/modeling/caliberPresentation.ts');
  const column = (over) => ({ column: 'c', label: '渠道', role: 'unset', scopeName: null, total: null, defaultValue: null, skipReason: null,
    profile: 'PROFILED', words: [], parent: null, probe: 'auto', usedBy: [], values: [], ...over });
  const value = (v, over = {}) => ({ value: v, total: false, writtenIn: [], inData: true, aliases: [], description: null, parent: null, hidden: false, keep: false, ...over });
  const columns = [
    column({ column: 'channel', role: 'scope', words: ['渠道'], values: [value('全部'), value('省专渠道', { aliases: ['省专'] })] }),
    column({ column: 'vip', role: 'condition', words: ['渠道'], values: [value('足球通'), value('旧', { hidden: true })] }),
    column({ column: 'other', role: 'off', words: ['渠道'] }),
  ];
  const problems = dimensionProblems(columns);
  assert.ok(problems.some(p => p.includes('汇总值')));
  assert.ok(problems.some(p => p.includes('叫法「渠道」')));
  assert.equal(problems.length, 2);
  const saved = toDimensionSettings(columns);
  assert.deepEqual(saved[0].values.map(v => v.value), ['省专渠道']);
  assert.equal(saved[1].total, null);
  assert.deepEqual(conditionColumns(columns).map(c => [c.name, c.values]), [['vip', ['足球通']]]);
  // spec164: upper values come from hierarchy combinations; none are saved per value.
  const cleared = toDimensionSettings([column({ column: 'l2', role: 'scope', total: '全部', parent: 'l1',
    values: [value('外部导流', { parent: '合作导流类' }), value('公共池', { parent: '公共池', aliases: ['自然池'] })] })]);
  assert.deepEqual(cleared[0].values.map(v => [v.value, v.parent]), [['公共池', null]]);
});

test('spec164: a hierarchy tree stops at summary values and marks values', async () => {
  const { chainTree } = await import('../src/components/modeling/caliberPresentation.ts');
  const chain = { columns: ['p1', 'p2', 'p3'], labels: ['一级', '二级', '三级'], day: '20261211',
    rows: [['全部', '全部', '全部'], ['赠送', '全部', '全部'], ['三方支付', '全部', '全部'], ['三方支付', '赠送', '全部'],
      ['话费', '全部', '全部'], ['话费', '话费', '全部'], ['话费', '话费', '话费']],
    crossLevel: ['赠送'], sameNameOnly: ['话费'], multiParent: [] };
  const tree = chainTree(chain, ['全部', '全部', '全部']);
  assert.deepEqual(tree.map(n => n.value), ['赠送', '三方支付', '话费']);
  assert.deepEqual(tree[1].children.map(n => n.value), ['赠送']);
  assert.ok(tree[0].marks.includes('跨层同名，按最高一级'));
  assert.deepEqual(tree[2].children[0].children.map(n => n.value), ['话费']);
  assert.ok(tree[2].marks.includes('只有同名下级，查数和归因到此为止'));
});

test('spec163 A4: each table gets one status word and tables group by business in pinyin order', async () => {
  const { tableStatus, businessGroups } = await import('../src/components/modeling/caliberPresentation.ts');
  assert.deepEqual(tableStatus(table({ status: 'NO_DOCUMENT' })), { label: '缺业务文档', tone: 'warn' });
  assert.deepEqual(tableStatus(table({})), { label: '待起草', tone: 'todo' });
  assert.deepEqual(tableStatus(listed({ rows: [row('a', 'PROBLEM')] })), { label: '1 个验证不符合', tone: 'problem' });
  assert.deepEqual(tableStatus(listed({ rows: [row('a', 'REVIEW_PENDING'), row('b', 'PASSED')] })), { label: '待核对 1/2', tone: 'todo' });
  assert.deepEqual(tableStatus(listed({ rows: [row('a', 'VERIFY_PENDING'), row('b', 'PASSED')] })), { label: '待验证 1/2', tone: 'todo' });
  assert.deepEqual(tableStatus(listed({ rows: [row('a', 'PASSED')], published: 'CURRENT' })), { label: '已发布', tone: 'ok' });
  assert.deepEqual(tableStatus(listed({ rows: [row('a', 'PASSED')], published: 'NONE' })), { label: '就绪，待发布', tone: 'ok' });
  const groups = businessGroups([
    listed({ model: 'b', subject: '会员', scenario: scenario() }),
    listed({ model: 'x', subject: '无业务' }),
    listed({ model: 'k', subject: '考核', scenario: scenario({ business: { name: '考核指标', synonyms: [] } }) }),
    listed({ model: 'a', subject: '活跃', scenario: scenario() }),
  ]);
  assert.deepEqual(groups.map(g => [g.business, g.tables.map(t => t.model)]), [['考核指标', ['k']], ['咪咕视频', ['b', 'a']], ['未写业务', ['x']]]);
});

test('spec165: lookup settings start from the scope totals and keep what was saved', async () => {
  const { lookupDraft } = await import('../src/components/modeling/caliberPresentation.ts');
  const fresh = lookupDraft(table({ scenario: { scope: [{ total: '全国' }, { total: '全部' }, { total: null }] } }));
  assert.deepEqual(fresh, { totals: ['全部', '全国'], defaults: {}, words: [], read: null });
  const saved = { totals: ['全部'], defaults: { scene: 'APP' }, words: [{ say: ['电视端'], where: { screen: '大屏' } }], read: 'full' };
  assert.deepEqual(lookupDraft(table({ lookup: saved })), saved);
});
test('defaults of filter columns are chosen on the dimensions page and saved with it', async () => {
  const { defaultChoices, namedRows, toDimensionSettings } = await import('../src/components/modeling/caliberPresentation.ts');
  const column = over => ({ column: 'bus_type', label: '付费或订购', role: 'condition', scopeName: null, total: null, defaultValue: null, skipReason: null,
    profile: 'PROFILED', words: [], parent: null, probe: 'auto', usedBy: [], values: [], ...over });
  const value = (v, over = {}) => ({ value: v, total: false, writtenIn: [], inData: true, aliases: [], description: null, parent: null, hidden: false, keep: false, ...over });
  assert.deepEqual(defaultChoices(column({ values: [value('全国', { total: true }), value('上海'), value('旧', { hidden: true })] })), { total: '全国', options: ['上海'] });
  assert.deepEqual(defaultChoices(column({ values: [value('付费'), value('订购')] })), { total: null, options: ['付费', '订购'] });
  // A saved default the sampling did not return stays visible; an unsampled column offers nothing.
  assert.deepEqual(defaultChoices(column({ defaultValue: '免费', values: [value('免费', { inData: false }), value('付费')] })).options, ['免费', '付费']);
  assert.deepEqual(defaultChoices(column({ profile: 'PENDING', values: [value('付费', { inData: null })] })).options, []);
  assert.deepEqual(toDimensionSettings([column({ defaultValue: '付费' }), column({ role: 'unset', defaultValue: '付费' })]).map(c => c.defaultValue), ['付费', null]);
  // The whole-table placeholder is not a caliber.
  assert.equal(namedRows(table({ rows: [{ name: '整表' }] })).length, 0);
});

test('a table mixing summary and detail rows asks for a decision before release (spec180)', async () => {
  const { mixText, publishCheck, unreadMix } = await import('../src/components/modeling/caliberPresentation.ts');
  const mix = { status: 'MIXED', period: '202611', columns: [{ column: 'lvl2', totals: ['全部'] }], kept: false, suggest: true };
  const detail = table({ model: 'freq', kind: 'DETAIL', listPath: 'details/freq.yml', status: 'CURRENT', scenarioReviewed: true, scopeIssues: [], ruleWarnings: [],
    rows: [{ name: '明细声明', review: 'PASSED', valueIssues: [] }], mix });
  assert.equal(mixText(detail), 'lvl2 列既有“全部”又有明细');
  assert.match(publishCheck([detail]).blocking[0].detail, /改为组合表/);
  assert.equal(publishCheck([{ ...detail, mix: { ...mix, kept: true, suggest: false } }]).blocking.length, 0);
  assert.deepEqual(unreadMix([detail, table({ model: 'old', mix: { ...mix, status: 'UNKNOWN' } }), table({ model: 'none' })]), ['old']);
});
