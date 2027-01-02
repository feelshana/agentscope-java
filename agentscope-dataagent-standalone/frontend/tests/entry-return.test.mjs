import test from 'node:test';
import assert from 'node:assert/strict';
import { APP_BASE } from '../src/api/paths.ts';
import { dataEaseEditUrl } from '../src/api/dataease.ts';
import { afterSignIn, backAddress, signInAgain, sitePath } from '../src/utils/entryReturn.ts';

const origin = 'https://bi.example.com';
const at = path => new URL(path, origin);

test('only addresses on this site are gone back to', () => {
  assert.equal(sitePath('/sdar/#/menu4/list', origin), '/sdar/#/menu4/list');
  for (const bad of ['https://evil.example/x', '//evil.example/x', '/\\evil.example', 'javascript:alert(1)', '/\t/evil.example', 'sdar/list', '', null, undefined])
    assert.equal(sitePath(bad, origin), null, String(bad));
});

test('the way back comes from the address and is ignored when it leads away', () => {
  assert.equal(backAddress(`?c=1&backUrl=${encodeURIComponent('/sdar/#/menu4/list')}`, origin), '/sdar/#/menu4/list');
  assert.equal(backAddress(`?backUrl=${encodeURIComponent('//evil.example')}`, origin), null);
  assert.equal(backAddress('', origin), null);
});

test('after signing in people are at the page they asked for, else at the usual first one', () => {
  const studio = `${APP_BASE}/dataease-studio?c=1&backUrl=%2Fsdar%2F`;
  assert.equal(afterSignIn(at(studio)), studio);
  assert.equal(afterSignIn(at(`${APP_BASE}/bi-entry`)), `${APP_BASE}/chat`);
  assert.equal(afterSignIn(at(`${APP_BASE}/`)), `${APP_BASE}/chat`);
  assert.equal(afterSignIn(at(`${APP_BASE}/bi-entry?returnTo=${encodeURIComponent(studio)}`)), studio);
  // Never in circles, never off the site.
  assert.equal(afterSignIn(at(`${APP_BASE}/bi-entry?returnTo=${encodeURIComponent(`${APP_BASE}/bi-entry`)}`)), `${APP_BASE}/chat`);
  assert.equal(afterSignIn(at(`${APP_BASE}/bi-entry?returnTo=${encodeURIComponent('https://evil.example/')}`)), `${APP_BASE}/chat`);
});

test('signing in again comes back to the draft', () => {
  const studio = `${APP_BASE}/dataease-studio?c=1`;
  const entry = signInAgain(at(studio));
  assert.equal(entry, `${APP_BASE}/bi-entry?returnTo=${encodeURIComponent(studio)}`);
  assert.equal(afterSignIn(at(entry)), studio);
  assert.equal(signInAgain(at(`${APP_BASE}/chat`)), `${APP_BASE}/bi-entry`);
});

test('the editor is told where its back arrow leads', () => {
  assert.equal(dataEaseEditUrl('/dataease', '7', '/sdar/#/list'), '/dataease/#/dashboard?resourceId=7&backUrl=%2Fsdar%2F%23%2Flist');
  assert.equal(dataEaseEditUrl('/dataease', '7'), '/dataease/#/dashboard?resourceId=7');
});
