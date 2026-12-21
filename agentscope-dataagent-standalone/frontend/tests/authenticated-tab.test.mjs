import test from 'node:test';
import assert from 'node:assert/strict';
import { openAuthenticatedTab } from '../src/utils/openAuthenticatedTab.ts';
import { openKnowledgeWorkspace } from '../src/pages/configure/knowledgeWorkspaceRoutes.ts';

function mockWindow(t, open) {
  const previous = Object.getOwnPropertyDescriptor(globalThis, 'window');
  t.after(() => {
    if (previous) Object.defineProperty(globalThis, 'window', previous);
    else delete globalThis.window;
  });
  globalThis.window = { open };
}

test('studio and knowledge tabs open a same-origin blank page and detach before navigating', t => {
  const visits = [];
  mockWindow(t, (...args) => {
    assert.deepEqual(args, ['about:blank', '_blank']);
    const tab = {
      opener: globalThis.window,
      location: { replace(url) {
        assert.equal(tab.opener, null);
        visits.push(url);
      } },
    };
    return tab;
  });
  assert.equal(openAuthenticatedTab('/dataease-studio'), true);
  assert.equal(openAuthenticatedTab('/dataease-studio?c=a%2Fb%26c'), true);
  assert.equal(openKnowledgeWorkspace('/configure/datasets/123'), true);
  assert.deepEqual(visits, ['dataease-studio', 'dataease-studio?c=a%2Fb%26c', 'configure/datasets/123']
    .map(route => process.env.DATAAGENT_TEST_BASE_PATH + route));
});

test('blocked tabs signal the caller to use same-tab navigation', t => {
  mockWindow(t, () => null);
  assert.equal(openAuthenticatedTab('/dataease-studio'), false);
  assert.equal(openKnowledgeWorkspace('/configure/datasets/123'), false);
});
