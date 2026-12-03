import assert from 'node:assert/strict';
import test from 'node:test';
import {
  dashboardCreateHref,
  formatModelingFeedbackText,
  modelingHandoffLinks,
  parseDashboardCreateSearch,
  parseGuidancePayload,
} from '../src/utils/queryGuidance';

test('parseGuidancePayload extracts dashboard handoff and builds create URL round-trip', () => {
  const payload = parseGuidancePayload(
    'suggest_dashboard',
    JSON.stringify({
      type: 'dashboard_handoff',
      groupId: 'kb-1',
      groupName: '总部常规分析',
      title: '会员经营分析看板',
      prompt: '围绕会员规模、活跃趋势与分渠道结构搭建大屏',
      highlights: ['会员规模概览', '渠道趋势对比'],
    }),
  );
  assert.ok(payload && payload.type === 'dashboard_handoff');
  assert.equal(payload.groupId, 'kb-1');
  assert.equal(payload.groupName, '总部常规分析');
  assert.deepEqual(payload.highlights, ['会员规模概览', '渠道趋势对比']);

  const href = dashboardCreateHref(payload);
  assert.ok(href.startsWith('/dashboards?'));
  const prefill = parseDashboardCreateSearch(new URLSearchParams(href.slice('/dashboards?'.length)));
  assert.equal(prefill.open, true);
  assert.equal(prefill.groupId, 'kb-1');
  assert.equal(prefill.title, '会员经营分析看板');
  assert.equal(prefill.prompt, '围绕会员规模、活跃趋势与分渠道结构搭建大屏');
});

test('modelingHandoffLinks routes caliber vs normal KBs for managers and hides links for query users', () => {
  const caliberManager = parseGuidancePayload(
    'suggest_modeling_update',
    JSON.stringify({
      type: 'modeling_handoff',
      groupId: 'kb-cal',
      groupName: '总部常规分析',
      kbMode: 'CALIBER',
      canManage: true,
      target: 'calibers',
      issueSummary: '渠道范围尚未登记「省侧渠道」',
    }),
  );
  assert.ok(caliberManager && caliberManager.type === 'modeling_handoff');
  const calLinks = modelingHandoffLinks(caliberManager, '查一下省侧渠道会员数');
  assert.equal(calLinks?.primaryLabel, '前往「口径」核对修改');
  assert.equal(calLinks?.primaryHref, '/configure/datasets/kb-cal/modeling?asset=calibers&mode=board');
  assert.equal(calLinks?.chatLabel, '打开建模对话');
  assert.ok(calLinks?.chatHref.startsWith('/configure/datasets/kb-cal/modeling?asset=calibers&mode=chat&prompt='));
  const decodedPrompt = new URLSearchParams(calLinks.chatHref.split('?')[1]).get('prompt');
  assert.ok(decodedPrompt?.includes('渠道范围尚未登记「省侧渠道」'));
  assert.ok(decodedPrompt?.includes('原提问：查一下省侧渠道会员数'));
  assert.ok(decodedPrompt?.includes('我的处理意见是：'));

  const normalManager = parseGuidancePayload(
    'suggest_modeling_update',
    JSON.stringify({
      type: 'modeling_handoff',
      groupId: 'kb-norm',
      groupName: '零售分析',
      kbMode: 'NORMAL',
      canManage: true,
      target: 'rules',
      issueSummary: '需补充渠道映射规则',
    }),
  );
  assert.ok(normalManager && normalManager.type === 'modeling_handoff');
  const normLinks = modelingHandoffLinks(normalManager);
  assert.equal(normLinks?.primaryLabel, '前往「业务规则」修改');
  assert.equal(normLinks?.primaryHref, '/configure/datasets/kb-norm/modeling?asset=semantic&view=rules&mode=board');

  const queryOnly = parseGuidancePayload(
    'suggest_modeling_update',
    JSON.stringify({
      type: 'modeling_handoff',
      groupId: 'kb-cal',
      groupName: '总部常规分析',
      kbMode: 'CALIBER',
      canManage: false,
      target: 'calibers',
      issueSummary: '渠道范围尚未登记「省侧渠道」',
    }),
  );
  assert.ok(queryOnly && queryOnly.type === 'modeling_handoff');
  assert.equal(modelingHandoffLinks(queryOnly), null);
  const feedback = formatModelingFeedbackText(queryOnly, '10月省侧发展会员数是多少？');
  assert.ok(feedback.includes('总部常规分析'));
  assert.ok(feedback.includes('10月省侧发展会员数是多少？'));
  assert.ok(feedback.includes('渠道范围尚未登记「省侧渠道」'));
});

test('parseGuidancePayload ignores error strings and unrelated tools', () => {
  assert.equal(parseGuidancePayload('suggest_modeling_update', 'error: 当前对话未选择知识库'), null);
  assert.equal(parseGuidancePayload('run_sql', '{"type":"dashboard_handoff"}'), null);
});
