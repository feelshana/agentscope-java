import test from 'node:test';
import assert from 'node:assert/strict';
import { assetDescription, assetRows, assetTask, parseAssetBlocks } from '../src/components/modeling/assetCatalog.ts';

test('an edited or removed draft retains the published version in the catalog', () => {
  const published = { kind: 'view', name: 'sales', status: 'PUBLISHED', hash: 'online' };
  const draft = { ...published, status: 'REVIEW_PENDING', hash: 'draft' };
  const [editing] = assetRows({ draft: [draft], published: [published], incompleteViews: [] });
  assert.equal(assetTask(editing), 'REVIEW_PENDING');
  assert.equal(editing.published.hash, 'online');
  const [removing] = assetRows({ draft: [], published: [published], incompleteViews: [] });
  assert.equal(assetTask(removing), 'REMOVAL_PENDING');
  assert.equal(removing.published, published);
  const [incomplete] = assetRows({ draft: [], published: [published], incompleteViews: ['sales'] });
  assert.equal(assetTask(incomplete), 'INCOMPLETE');
});

test('business headings keep continuation lines and preserve free-form descriptions', () => {
  const description = assetDescription('业务名称：月度会员数\n用途：核对会员规模\n\n粒度：月份 × 会员口径\n风险：口径重叠\n- 人数不可相加');
  assert.equal(description.title, '月度会员数');
  assert.deepEqual(description.sections, [
    { heading: '业务用途', text: '核对会员规模' },
    { heading: '数据粒度', text: '月份 × 会员口径' },
    { heading: '使用限制', text: '口径重叠\n- 人数不可相加' },
  ]);
  assert.deepEqual(assetDescription('旧版自由格式说明').sections, [{ heading: '说明', text: '旧版自由格式说明' }]);
  assert.equal(assetDescription('用途：按月查看在订会员数，支持多个会员口径。').title, '按月查看在订会员数');
});

test('parseAssetBlocks turns raw bullet lines into structured list blocks', () => {
  assert.deepEqual(parseAssetBlocks('口径重叠\n- 人数不可跨会员类型直接相加\n- 仅覆盖 2026 年以来数据\n补充说明'), [
    { kind: 'paragraph', text: '口径重叠' },
    { kind: 'list', items: ['人数不可跨会员类型直接相加', '仅覆盖 2026 年以来数据'] },
    { kind: 'paragraph', text: '补充说明' },
  ]);
  assert.deepEqual(parseAssetBlocks('1. 按月去重\n2. 排除测试账号'), [
    { kind: 'list', items: ['按月去重', '排除测试账号'] },
  ]);
});
