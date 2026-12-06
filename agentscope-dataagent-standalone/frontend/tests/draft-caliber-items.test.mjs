import test from 'node:test';
import assert from 'node:assert/strict';
import React from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import { CaliberDetail } from '../src/components/modeling/DraftItemsList.tsx';

test('a changed caliber shows before → after and the generated cube value', () => {
  const html = renderToStaticMarkup(React.createElement(CaliberDetail, { item: {
    id: 'CALIBER:calibers/kpi.yml#日均总Token数', category: 'CALIBER', kind: 'MODIFIED',
    title: '日均总Token数', summary: '考核指标 口径清单',
    fields: [{ name: '单位', before: null, after: '万' }, { name: '条件', before: 'index_name=A', after: 'index_name=B' }],
    text: '生成结果：Cube 口径取值「日均总Token数（单位：万）」；该口径需在「口径」页重新核查和验证后才能发布。',
    basis: ['CHAT'], path: 'calibers/kpi.yml', editable: false, deletable: false,
  } }));
  assert.match(html, /单位<\/td><td[^>]*>万/);
  assert.match(html, /index_name=A<\/span> → index_name=B/);
  assert.match(html, /日均总Token数（单位：万）/);
  assert.match(html, /在「口径」页核查、验证后随知识库发布生效/);
});
