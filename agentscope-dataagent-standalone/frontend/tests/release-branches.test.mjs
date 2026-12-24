import test from 'node:test';
import assert from 'node:assert/strict';
import React from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import ReleaseBranchPicker, { matchingBranches, mainBranch } from '../src/pages/admin/ReleaseBranchPicker.tsx';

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

test('local search handles a partial name without accepting a free-form branch', () => {
  assert.deepEqual(matchingBranches(branches, mainBranch, ' METRIC- '), [feature]);
  assert.deepEqual(matchingBranches(branches, feature, 'codex/'), ['codex/architecture-phase1']);
  assert.deepEqual(matchingBranches(branches, feature, 'not-in-list'), []);
});

test('the branch trigger separates the selection from the search and disables stale choices', () => {
  const render = (props) => renderToStaticMarkup(React.createElement(ReleaseBranchPicker, {
    branches, current: mainBranch, value: feature, ...props,
  }));
  assert.match(render({}), /aria-haspopup="listbox"/);
  assert.match(render({}), /feature\/metric-ontology/);
  assert.doesNotMatch(render({}), /<datalist|<input|disabled/);
  for (const props of [{ disabled: true }, { loading: true }, { branches: [] }]) {
    assert.match(render(props), /disabled/);
  }
});
