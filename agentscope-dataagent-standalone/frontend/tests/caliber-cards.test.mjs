import test from 'node:test';
import assert from 'node:assert/strict';
import React from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import CaliberCards, { caliberCards } from '../src/components/CaliberCards.tsx';

const receipt = (caliber) => `[WREN_QUERY_RECEIPT]${JSON.stringify({ groupId: 'g', tool: 'query_cube', caliber })}\n{"columns":["kpi_amount"],"rows":[[284089.04]]}`;
const card = (period) => ({
  subject: '考核指标', list: 'calibers/kpi.yml', version: 7, period,
  scopes: [{ label: '省份', value: '全国' }],
  calibers: [{ name: '日均总Token数', condition: 'index_name=日均总Token数（万）', unit: '万',
    note: '考核目标：40亿；考核方式：Q4月均与目标比较', document: '考核指标口径.md' }],
});

test('the calibers of an answer merge across its queries and show unit, target and source', () => {
  const items = caliberCards([receipt(card('202610')), receipt(card('202611')), '{"rows":[]}', undefined]);
  assert.equal(items.length, 1);
  assert.deepEqual(items[0].periods, ['202610', '202611']);
  const html = renderToStaticMarkup(React.createElement(CaliberCards, { items }));
  assert.match(html, /本次取数口径（1）/);
  assert.match(html, /日均总Token数（单位：万）/);
  assert.match(html, /index_name=日均总Token数（万）/);
  assert.match(html, /202610；202611/);
  assert.match(html, /省份：全国/);
  assert.match(html, /考核目标：40亿/);
  assert.match(html, /考核指标口径.md · 发布版本 v7/);
});

test('answers without caliber queries show no card', () => {
  assert.deepEqual(caliberCards(['[WREN_QUERY_RECEIPT]{"tool":"run_sql"}\n{"rows":[]}']), []);
  assert.equal(renderToStaticMarkup(React.createElement(CaliberCards, { items: [] })), '');
});
