import test from 'node:test';
import assert from 'node:assert/strict';
import {
  brokenRefs, canonicalText, filterText, normalizeLegacyTerm, parseRuleFile, publishedRuleVersion, ruleIndex, ruleKey, ruleRefs, ruleWorkspaceTitle, sectionOf, termText,
} from '../src/components/modeling/ruleText.ts';
import { cardRows, focusOf, joinEnds, layoutOverview, layoutWorkbench, roleOf } from '../src/components/modeling/workbenchLayout.ts';
import { ghostRelationsFromConfirmations, modelTone, readableColumnType } from '../src/components/modeling/semanticSnapshot.ts';

const models = [
  { name: '演示订单', columns: [{ name: 'order_id' }, { name: 'customer_id' }, { name: 'order_status' }, { name: 'net_revenue' }] },
  { name: '演示客户', columns: [{ name: 'customer_id' }, { name: 'region' }, { name: 'member_level' }] },
];

test('rules are read by section and bullets keep the text the backend matches', () => {
  const md = '# 业务规则\n\n## Default filters\n\n- 统计「订单数、销售额」时：排除已取消订单（例外：用户明确要求包含时不排除）\n- 营收排除内部账号\n  内部账号见 dept 字段\n\n## 区域划分\n\n- 华东含上海、江苏\r\n';
  const rules = parseRuleFile('knowledge/rules/general.md', md);
  assert.equal(rules.length, 3);
  assert.deepEqual(rules[0].filter, { scope: '订单数、销售额', condition: '排除已取消订单', exception: '用户明确要求包含时不排除' });
  assert.equal(rules[1].filter, undefined, 'a bullet outside the shape stays raw');
  assert.equal(rules[1].text, '营收排除内部账号\n内部账号见 dept 字段');
  assert.deepEqual(rules.map(rule => rule.line), [5, 6, 11]);
  assert.equal(rules[2].heading, '区域划分');
  assert.equal(sectionOf(rules[2].heading), null, 'a self-made heading is 未归类');
  assert.equal(sectionOf('Naming conventions').label, '术语');
});

test('rule comparison distinguishes moves and avoids matching ambiguous titles', () => {
  const path = 'knowledge/rules/general.md';
  const online = parseRuleFile(path, '## Default filters\n- 统计「订单」时：取已确认订单\n- 每月汇总单独读取\n');
  const draft = parseRuleFile(path, '## Default filters\n- 统计「订单」时：取有效订单\n\n## Metrics\n- 每月汇总单独读取\n');
  assert.equal(publishedRuleVersion(draft[0], draft, online), online[0]);
  assert.equal(publishedRuleVersion(draft[1], draft, online), online[1]);
  assert.notEqual(ruleKey(draft[1]), ruleKey(online[1]));

  const another = parseRuleFile(path, '## Default filters\n- 统计「订单」时：取下单总数\n')[0];
  assert.equal(publishedRuleVersion(draft[0], [...draft, another], online), undefined);
  assert.equal(publishedRuleVersion(draft[0], draft, [...online, another]), undefined);
});

test('the rule index separates the opening from the rest without changing the stored sentence', () => {
  const [structured, policy, legacy, long] = parseRuleFile('p.md', [
    '## Default filters', '- 统计「订单」时：取有效订单', '- 全国总量，按实际业务口径汇总后排除试用账号',
    '## Naming conventions', '- 【篮球通】= 一级【全部】、二级不限', '- 很长的原文连续书写并且在开头没有标点因此需要按字数截断',
  ].join('\n'));
  assert.deepEqual(ruleIndex(structured), { anchor: '订单', summary: '取有效订单' });
  assert.deepEqual(ruleIndex(policy), { anchor: '全国总量', summary: '，按实际业务口径汇总后排除试用账号' });
  assert.equal(ruleIndex(legacy).anchor, '【篮球通】');
  const { anchor, summary } = ruleIndex(long);
  assert.equal(anchor.length, 20);
  assert.equal(anchor + summary, long.text);
});

test('the suggested legacy term rewrite preserves its meaning after changing the opening', () => {
  const path = 'knowledge/rules/naming.md';
  const heading = 'Naming conventions';
  const meaning = '一级【全部】、二级不限，明细按客户去重。';
  const rule = normalizeLegacyTerm(path, heading, '【篮球通】＝ ' + meaning);
  assert.equal(rule.text, '"篮球通" = ' + meaning);
  assert.equal(rule.term.meaning, meaning);
  assert.equal(normalizeLegacyTerm(path, heading, '【篮球通】= 一级\n二级'), undefined);
  assert.equal(normalizeLegacyTerm(path, heading, '还有【篮球通】= 一级'), undefined);
  assert.equal(normalizeLegacyTerm(path, 'Default filters', '【篮球通】= 一级'), undefined);
});

test('the page shapes round-trip through the parser', () => {
  const filter = filterText({ scope: '有效订单', condition: "排除已取消订单（演示订单.order_status <> '已取消'）", exception: '' });
  const [f] = parseRuleFile('p.md', `## Default filters\n- ${filter}\n`);
  assert.deepEqual(f.filter, { scope: '有效订单', condition: "排除已取消订单（演示订单.order_status <> '已取消'）", exception: '' });

  const term = termText({ term: '金卡客户', synonyms: ['金卡会员', '金卡客户', ' '], meaning: "演示客户.member_level = '金卡会员'" });
  assert.equal(term, `"金卡客户"（同义词："金卡会员"）= 演示客户.member_level = '金卡会员'`);
  const [t] = parseRuleFile('p.md', `## Naming conventions\n- ${term}\n`);
  assert.deepEqual(t.term, { term: '金卡客户', synonyms: ['金卡会员'], meaning: "演示客户.member_level = '金卡会员'" });

  const canonical = canonicalText({ scope: '客户订单分析', target: '客户订单明细' });
  const [c] = parseRuleFile('p.md', `## Canonical tables\n- ${canonical}\n`);
  assert.deepEqual(c.canonical, { scope: '客户订单分析', target: '客户订单明细' });
});

test('referenced fields are qualified names or unique bare columns', () => {
  assert.deepEqual(ruleRefs("演示订单.order_status <> '已取消'", models), ['演示订单.order_status']);
  assert.deepEqual(ruleRefs('按 region 统计', models), ['演示客户.region']);
  // customer_id belongs to both models, so a bare mention names neither.
  assert.deepEqual(ruleRefs('按 customer_id 关联', models), []);
  const qualified = [{ name: 'orders', columns: [{ name: 'amount' }, { name: 'amount_net' }] }];
  assert.deepEqual(ruleRefs('按orders.amount_net统计', qualified), ['orders.amount_net']);
  assert.deepEqual(ruleRefs('按daily_orders.amount_net统计', qualified), []);
  assert.deepEqual(brokenRefs('演示订单.paid 与 演示订单.order_id', models), ['演示订单.paid']);
});

const snapshot = {
  models: [
    { name: '演示订单', description: null, tableRole: 'FACT', derived: false, path: 'models/演示订单/metadata.yml', columns: [
      { name: 'order_id', type: 'VARCHAR', description: '编号', calculated: false, expression: null, primaryKey: true },
      { name: 'customer_id', type: 'VARCHAR', description: null, calculated: false, expression: null, primaryKey: false },
      { name: 'paid_amount', type: 'DECIMAL', description: null, calculated: false, expression: null, primaryKey: false },
      { name: 'order_time', type: 'TIMESTAMP', description: null, calculated: false, expression: null, primaryKey: false },
      { name: 'net_revenue', type: 'DECIMAL', description: null, calculated: true, expression: 'paid_amount - 1', primaryKey: false, semanticType: 'MEASURE' },
    ] },
    { name: '演示客户', description: null, tableRole: 'DIMENSION', derived: false, path: null, columns: [
      { name: 'customer_id', type: 'VARCHAR', description: null, calculated: false, expression: null, primaryKey: true },
      { name: 'region', type: 'VARCHAR', description: null, calculated: false, expression: null, primaryKey: false },
    ] },
  ],
  relations: [{ name: 'r', left: '演示订单', right: '演示客户', joinType: 'MANY_TO_ONE', condition: '演示订单.customer_id = 演示客户.customer_id', sourceColumns: ['customer_id'], targetColumns: ['customer_id'], description: null }],
};

test('a card lists keys and plain columns, then calculated, then related models', () => {
  const rows = cardRows(snapshot.models[0], snapshot.relations);
  assert.deepEqual(rows.map(r => `${r.kind}:${r.name}`), ['pk:order_id', 'plain:customer_id', 'plain:paid_amount', 'plain:order_time', 'calc:net_revenue', 'rel:演示客户']);
  const layout = layoutWorkbench(snapshot, new Set(), {});
  const orders = layout.cards.find(c => c.model.name === '演示订单');
  const customers = layout.cards.find(c => c.model.name === '演示客户');
  assert.ok(orders.x < customers.x, 'the many side is laid out left of the one side');
  assert.equal(layout.edges.length, 1);
  assert.deepEqual(joinEnds('MANY_TO_ONE'), ['N', '1']);
  const moved = layoutWorkbench(snapshot, new Set(), { 演示客户: { x: 900, y: 400 } });
  assert.equal(moved.cards.find(c => c.model.name === '演示客户').x, 900);
});

test('a recorded role wins; otherwise the role is inferred and marked as such', () => {
  const [orders] = snapshot.models;
  const role = name => roleOf(orders, orders.columns.find(c => c.name === name), snapshot.relations);
  assert.deepEqual(role('net_revenue'), { role: 'MEASURE', inferred: false });
  assert.deepEqual(role('customer_id'), { role: 'IDENTIFIER', inferred: true });
  assert.deepEqual(role('paid_amount'), { role: 'MEASURE', inferred: true });
  assert.deepEqual(role('order_time'), { role: 'TIME', inferred: true });
});

test('the overview keeps models folded and the focus splits neighbours by direction', () => {
  const overview = layoutOverview(snapshot, {});
  assert.equal(overview.nodes.length, 2);
  assert.equal(overview.edges.length, 1);
  const orders = overview.nodes.find(n => n.model.name === '演示订单');
  const customers = overview.nodes.find(n => n.model.name === '演示客户');
  assert.ok(orders.x < customers.x);
  const fromOrders = focusOf(snapshot, '演示订单');
  assert.deepEqual(fromOrders.outgoing.map(l => [l.model.name, l.centerColumns, l.otherColumns]), [['演示客户', ['customer_id'], ['customer_id']]]);
  assert.equal(fromOrders.incoming.length, 0);
  const fromCustomers = focusOf(snapshot, '演示客户');
  assert.deepEqual(fromCustomers.incoming.map(l => l.model.name), ['演示订单'], 'many orders point into one customer');
  assert.equal(fromCustomers.outgoing.length, 0);
  assert.equal(focusOf(snapshot, '不存在'), null);
});

test('modelTone distinguishes fact, dimension, inferred fact and plain models without false dimension labels', () => {
  const [orders, customers] = snapshot.models;
  assert.equal(modelTone(orders, snapshot.relations).glyph, '事');
  assert.equal(modelTone(customers, snapshot.relations).glyph, '维');
  assert.equal(modelTone({ ...orders, tableRole: null }, snapshot.relations).glyph, '事');
  assert.equal(modelTone({ ...customers, tableRole: null }, []).glyph, '表');
  assert.equal(modelTone({ ...orders, tableRole: null }, []).glyph, '事');
  assert.equal(modelTone({ ...customers, derived: true }, []).glyph, '算');
});

test('readableColumnType maps raw SQL data types to concise Chinese labels', () => {
  assert.equal(readableColumnType('VARCHAR(1024)'), '文本');
  assert.equal(readableColumnType('BIGINT'), '整数');
  assert.equal(readableColumnType('DECIMAL(18, 2)'), '数值');
  assert.equal(readableColumnType('DOUBLE PRECISION'), '数值');
  assert.equal(readableColumnType('TIMESTAMP WITH TIME ZONE'), '时间');
  assert.equal(readableColumnType('DATE'), '日期');
  assert.equal(readableColumnType('BOOLEAN'), '布尔');
  assert.equal(readableColumnType(null), '');
});

test('modelTone classifies intermediate transaction fact tables and ghostRelationsFromConfirmations extracts pending edges', () => {
  const orderHeader = {
    name: '订单', description: '订单表', tableRole: null, derived: false, path: null,
    columns: [
      { name: 'order_id', type: 'INT', description: null, calculated: false, expression: null, primaryKey: true },
      { name: 'customer_id', type: 'INT', description: null, calculated: false, expression: null, primaryKey: false },
      { name: 'order_date', type: 'DATE', description: null, calculated: false, expression: null, primaryKey: false },
    ],
  };
  const productDim = {
    name: '商品', description: '商品主数据，供订单明细表关联查询', tableRole: null, derived: false, path: null,
    columns: [
      { name: 'product_id', type: 'INT', description: null, calculated: false, expression: null, primaryKey: true },
      { name: 'price', type: 'DECIMAL(10,2)', description: null, calculated: false, expression: null, primaryKey: false },
    ],
  };
  const starRels = [
    { name: 'r1', left: '订单明细', right: '订单', joinType: 'MANY_TO_ONE', condition: '订单明细.order_id = 订单.order_id', sourceColumns: ['order_id'], targetColumns: ['order_id'], description: null },
    { name: 'r2', left: '订单', right: '客户', joinType: 'MANY_TO_ONE', condition: '订单.customer_id = 客户.customer_id', sourceColumns: ['customer_id'], targetColumns: ['customer_id'], description: null },
    { name: 'r3', left: '订单明细', right: '商品', joinType: 'MANY_TO_ONE', condition: '订单明细.product_id = 商品.product_id', sourceColumns: ['product_id'], targetColumns: ['product_id'], description: null },
  ];
  assert.equal(modelTone(orderHeader, starRels).glyph, '事');
  assert.equal(modelTone(productDim, starRels).glyph, '维', 'pure 1-side dimension stays 维 even when description mentions 明细表');

  const ghosts = ghostRelationsFromConfirmations(
    [
      { id: 'c1', options: [{ label: '订单明细.product_id = 商品.product_id，多对一', rule: '订单明细.product_id = 商品.product_id, join_type 为 MANY_TO_ONE' }] },
      { id: 'c2', options: [{ label: '订单.customer_id = 客户.customer_id，多对一', rule: '订单.customer_id = 客户.customer_id' }] },
    ],
    [{ name: '订单明细' }, { name: '商品' }, { name: '订单' }, { name: '客户' }],
    starRels.slice(0, 2),
  );
  assert.equal(ghosts.length, 1);
  assert.deepEqual(ghosts[0], {
    id: 'c1', left: '订单明细', right: '商品', leftCol: 'product_id', rightCol: 'product_id', ratio: 'N : 1',
    acceptRule: '订单明细.product_id = 商品.product_id, join_type 为 MANY_TO_ONE',
  });
});

test('ruleWorkspaceTitle cleans punctuation, preserves Chinese enumerations, avoids unclosed parens, and truncates cleanly', () => {
  const [punct, bold, paren, term, long] = parseRuleFile('knowledge/rules/general.md', [
    '## Default filters',
    '- 全国、各省默认汇总时仅统计已激活且非试用的正式会员数据',
    '- **净销售额**：成交金额减去已退款订单金额后的实际入账口径',
    '- 统计销售相关指标（销售总额、有效订单数、客单价、复购率）时默认排除已取消和已退款订单',
    '- 「视频钻石会员」= 一级【全部】、二级【标准会员】、三级【钻石会员】',
    '- 这是一条非常非常长的业务口径描述用来验证工作区列表标题会在超长时优雅省略而不是硬截断在半个词中间',
  ].join('\n'));
  const t1 = ruleWorkspaceTitle(punct);
  assert.ok(!t1.includes('· 、') && t1.startsWith('全国、各省默认汇总'), `unexpected title: ${t1}`);
  const t2 = ruleWorkspaceTitle(bold);
  assert.ok(!t2.includes('**'), `must strip markdown bold markers: ${t2}`);
  const t3 = ruleWorkspaceTitle(paren);
  assert.ok(!t3.includes('（') || t3.includes('）'), `must not leave unclosed parenthesis: ${t3}`);
  const t4 = ruleWorkspaceTitle(term);
  assert.ok(t4.includes('二级【标准会员】'), `should keep distinguishing term detail: ${t4}`);
  const t5 = ruleWorkspaceTitle(long);
  assert.ok(t5.endsWith('…'), `long title should end with ellipsis: ${t5}`);
});
