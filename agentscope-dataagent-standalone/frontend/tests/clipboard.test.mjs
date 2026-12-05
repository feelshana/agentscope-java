import test from 'node:test';
import assert from 'node:assert/strict';
import { copyText } from '../src/utils/clipboard.ts';

/** A minimal document whose legacy copy command reports `result`, recording what was copied. */
function fakeDocument(result) {
  const copied = [];
  const body = { children: [], appendChild(node) { this.children.push(node); }, removeChild(node) { this.children = this.children.filter(n => n !== node); } };
  return {
    copied,
    body,
    activeElement: null,
    createElement() {
      return { value: '', style: {}, setAttribute() {}, select() {}, setSelectionRange() {} };
    },
    execCommand(command) {
      const area = body.children[body.children.length - 1];
      if (command === 'copy' && result) copied.push(area.value);
      return result;
    },
  };
}

function withGlobals(globals, run) {
  const saved = Object.fromEntries(Object.keys(globals).map(key => [key, Object.getOwnPropertyDescriptor(globalThis, key)]));
  for (const [key, value] of Object.entries(globals)) Object.defineProperty(globalThis, key, { value, configurable: true, writable: true });
  return run().finally(() => {
    for (const [key, descriptor] of Object.entries(saved)) {
      if (descriptor) Object.defineProperty(globalThis, key, descriptor);
      else delete globalThis[key];
    }
  });
}

test('a secure page copies through the async clipboard', () => {
  const written = [];
  const doc = fakeDocument(true);
  return withGlobals({
    navigator: { clipboard: { writeText: async text => { written.push(text); } } },
    window: { isSecureContext: true },
    document: doc,
  }, async () => {
    await copyText('2026年10月会员活跃度是多少');
    assert.deepEqual(written, ['2026年10月会员活跃度是多少']);
    assert.deepEqual(doc.copied, []);
  });
});

test('a plain http page falls back to the legacy copy command and cleans up', () => {
  const doc = fakeDocument(true);
  return withGlobals({
    navigator: { clipboard: undefined },
    window: { isSecureContext: false },
    document: doc,
  }, async () => {
    await copyText('问“会员入端”时查会员规模表');
    assert.deepEqual(doc.copied, ['问“会员入端”时查会员规模表']);
    assert.equal(doc.body.children.length, 0);
  });
});

test('a refused clipboard falls back, and a failed fallback rejects so the button can say so', () => {
  const doc = fakeDocument(false);
  return withGlobals({
    navigator: { clipboard: { writeText: async () => { throw new Error('denied'); } } },
    window: { isSecureContext: true },
    document: doc,
  }, async () => {
    await assert.rejects(copyText('x'), /copy failed/);
    assert.equal(doc.body.children.length, 0);
  });
});
