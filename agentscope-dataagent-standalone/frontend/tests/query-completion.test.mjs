import test from 'node:test';
import assert from 'node:assert/strict';
import { iterationLimitOf } from '../src/utils/chatInteraction.ts';

test('only an explicit iteration limit marks a partial answer, including in history', () => {
  assert.equal(iterationLimitOf({ stopReason: 'MAX_ITERATIONS', maxIters: 23 }), 23);
  for (const maxIters of [null, undefined, -3, 0, 2.5, '20']) {
    assert.equal(iterationLimitOf({ stopReason: 'MAX_ITERATIONS', maxIters }), 0);
  }
  for (const entry of [{}, { maxIters: 20 }, { stopReason: 'STOP' },
    { content: 'MAX_ITERATIONS 已达到 20 轮' }, { stopReason: 'ERROR', maxIters: 20 }]) {
    assert.equal(iterationLimitOf(entry), undefined);
  }
});
