import test from 'node:test';
import assert from 'node:assert/strict';
import { modelServiceDraft, changeModelProvider, probeOutput, testModelService } from '../src/api/modelServices.ts';
import { appPath } from '../src/api/paths.ts';

const oldService = {
  id: 'service-a', revision: 3, name: 'fixture', provider: 'OPENAI',
  modelName: 'gateway-alias', baseUrl: 'https://internal.invalid/v2', endpointPath: '/complete',
  stream: true, external: false, disableThinking: true, timeoutSeconds: 60, temperature: 0,
};

test('only new connections get the new timeout and old inert switches remain inactive', () => {
  assert.equal(modelServiceDraft().timeoutSeconds, 120);
  const draft = modelServiceDraft(oldService);
  assert.equal(draft.disableThinking, false);
  assert.equal(draft.timeoutSeconds, 60);
  assert.equal(draft.apiKey, '');
  for (const thinkingFormat of ['AUTO', 'QWEN', 'DEEPSEEK']) {
    const edited = modelServiceDraft({ ...oldService, thinkingFormat });
    assert.equal(edited.disableThinking, true);
    assert.equal(edited.thinkingFormat, thinkingFormat);
  }
});

test('changing providers never replaces an internal endpoint or redirects an entered key', () => {
  for (const provider of ['DEEPSEEK', 'QWEN', 'OPENAI']) {
    const edited = changeModelProvider(modelServiceDraft(oldService), provider);
    assert.equal(edited.baseUrl, oldService.baseUrl);
    assert.equal(edited.endpointPath, oldService.endpointPath);
    assert.equal(edited.external, false);
    const pending = changeModelProvider({ ...modelServiceDraft(), apiKey: 'synthetic' }, provider);
    assert.equal(pending.baseUrl, '');
  }
});

test('parameter probe uses a separate authorized API and never sends connection credentials', async t => {
  const calls = [];
  const original = globalThis.fetch;
  globalThis.window = { location: new URL('https://example.invalid/') };
  globalThis.sessionStorage = { getItem: () => 'session' };
  globalThis.fetch = async (target, options) => {
    calls.push([target.pathname, options.method, JSON.parse(options.body), options.headers.Authorization]);
    return Response.json({ success: true });
  };
  t.after(() => { globalThis.fetch = original; delete globalThis.window; delete globalThis.sessionStorage; });
  await testModelService(oldService);
  await probeOutput(oldService, 49152);
  assert.deepEqual(calls, [
    [appPath('/api/admin/model-services/service-a/test'), 'POST', { revision: 3 }, 'Bearer session'],
    [appPath('/api/admin/model-services/service-a/probe-output'), 'POST', { revision: 3, maxOutputTokens: 49152 }, 'Bearer session'],
  ]);
});
