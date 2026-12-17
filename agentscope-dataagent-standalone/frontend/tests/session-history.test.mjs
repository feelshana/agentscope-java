import test from 'node:test';
import assert from 'node:assert/strict';
import { createFeedbackReader } from '../src/utils/feedbackReader.ts';
import { pendingTopics, selectLoaded, updateHistory, mergeHistory } from '../src/utils/sessionHistory.ts';

test('check only unique visible topics and distinguish unavailable from unchecked', () => {
  const rows = [null, 'seen', 'gone', 'old', 'old', 'shared'].map(groupId => ({ groupId }));
  assert.deepEqual(pendingTopics(rows, { seen: {}, gone: null }), ['old', 'shared']);
});

test('rapid scrolling can enqueue at most nine distinct topics at a time', () => {
  const rows = Array.from({ length: 200 }, (_, i) => ({ groupId: String(i) }));
  const first = pendingTopics(rows, {});
  assert.equal(first.length, 9);
  const checked = Object.fromEntries(first.map(id => [id, null]));
  assert.deepEqual(pendingTopics(rows, checked), rows.slice(9, 18).map(row => row.groupId));
});

test('select all retains manual pins and respects the total cap across pages', () => {
  const pinned = new Set(['pin']);
  const loaded = Array.from({ length: 110 }, (_, i) => String(i));
  const { next, limited } = selectLoaded(pinned, loaded, true);
  assert.equal(next.size, 100);
  assert.ok(limited);
  assert.ok(next.has('pin'));
  assert.equal(next.has('99'), false);
  assert.deepEqual(selectLoaded(next, loaded, false).next, pinned);
  assert.equal(pinned.size, 1);
});

test('edits preserve page two, move pins and remove old search hits', () => {
  const rows = Array.from({length: 32}, (_, i) => ({
    sessionKey: 's'+i, conversationId: 'c'+i, title: '历史 '+i, pinned: false, lastActivityMs: 80-i,
  }));
  const edit = {...rows[26], title: '新名称'};
  const next = updateHistory(rows,'c26',edit,'');
  assert.equal(next[26],edit);
  assert.equal(next.length,32);
  assert.equal(updateHistory(rows,'c26',edit,'历史').length,31);
  const pinned = updateHistory(next,'c26',{...edit,pinned:true,pinnedAtMs:123},'');
  assert.equal(pinned[0].sessionKey,'s26');
  assert.deepEqual(updateHistory(pinned,'c26',edit,''),next);
  const merged = mergeHistory(next,[{...rows[12],lastActivityMs:90},...rows.slice(0,12)]);
  assert.equal(merged.length,32);
  assert.equal(merged[26],edit);
  assert.equal(updateHistory(merged,'c26',undefined,'').length,31);
});

test('one feedback read for twelve answers, deduplicated and session scoped', async () => {
  const calls = [];
  const reader = createFeedbackReader(async ids => {
    calls.push(ids);
    return Object.fromEntries(ids.map(id => [id,{vote:id === '1' ? 'UP' : null}]));
  });
  const values = await Promise.all([...Array.from({length:12},(_,i)=>reader.read(String(i))),reader.read('1')]);
  assert.deepEqual(calls.map(c => c.length),[12]);
  assert.equal(values[12].vote,'UP');
  assert.equal(values[0].vote,null);
  await Promise.all(Array.from({length:101},(_,i)=>reader.read(String(i))));
  assert.deepEqual(calls.map(c => c.length),[12,50,50,1]);
});

test('cancel queued feedback on navigation, retry without caching failures', async () => {
  let calls = 0;
  const reader = createFeedbackReader(async () => {
    if (++calls === 1) throw new Error('offline');
    return {a:{vote:'DOWN'}};
  });
  const stale = reader.read('a');
  reader.cancel();
  await assert.rejects(stale, { name:'AbortError' });
  assert.equal(calls,0);
  await assert.rejects(reader.read('a'), /offline/);
  assert.equal((await reader.read('a')).vote,'DOWN');
});
