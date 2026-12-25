import test from 'node:test';
import assert from 'node:assert/strict';
import React from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import ReleaseBranchPicker, { matchingBranches, mainBranch, validBranch } from '../src/pages/admin/ReleaseBranchPicker.tsx';

const feature = 'feature/metric-ontology';
const branches = ['wangchao_dev', feature, mainBranch, 'codex/architecture-phase1'];

test('opening the picker lists every branch, pinning only existing running and main branches', () => {
  assert.deepEqual(matchingBranches(branches, feature, ''), [feature, mainBranch, 'codex/architecture-phase1', 'wangchao_dev']);
  for (const current of [mainBranch, undefined, 'deleted']) {
    assert.deepEqual(matchingBranches(branches, current, ''), [mainBranch, 'codex/architecture-phase1', feature, 'wangchao_dev']);
  }
  assert.deepEqual(matchingBranches([feature], mainBranch, ''), [feature]);
  assert.equal(branches[0], 'wangchao_dev');
});

test('local search filters suggestions only', () => {
  assert.deepEqual(matchingBranches(branches, mainBranch, ' METRIC- '), [feature]);
  assert.deepEqual(matchingBranches(branches, feature, 'codex/'), ['codex/architecture-phase1']);
  assert.deepEqual(matchingBranches(branches, feature, 'not-in-list'), []);
});

test('a valid typed branch is independent of the suggestion list', () => {
  for (const name of [mainBranch, 'feature/new-v2.1', 'team_A/fix', 'a'.repeat(191)]) {
    assert.ok(validBranch(name), name);
  }
  for (const name of ['', 'a'.repeat(192), '--help', 'HEAD', 'feature/*', 'a//b', 'feature/', 'a..b',
    'bad name', 'a.lock/b', 'x/.git', 'a:ref', 'x;y', 'x.']) {
    assert.equal(validBranch(name), false, name);
  }
});

test('manual input stays editable when suggestions are empty or stale', () => {
  const render = (props) => renderToStaticMarkup(React.createElement(ReleaseBranchPicker, {
    branches, current: mainBranch, value: 'feature/new-branch', ...props,
  }));
  for (const props of [{}, { branches: [] }]) {
    assert.match(render(props), /<input[^>]*role="combobox"/);
    assert.match(render(props), /value="feature\/new-branch"/);
    assert.doesNotMatch(render(props), /<input[^>]*disabled/);
  }
  assert.match(render({ disabled: true }), /disabled/);
});
