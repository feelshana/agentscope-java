import test from 'node:test';
import assert from 'node:assert/strict';
import { runInNewContext } from 'node:vm';
import { dashboardBridgeRuntime } from '../src/components/dashboardBridgeRuntime.ts';

// Exercise the actual serialized iframe script with a small card DOM, including
// the title node, its non-title siblings and the panel-state messages to its host.
function fixture({ editable = true, explicit = false, shared = false, ambiguous = false } = {}) {
  const events = [];
  class Element {
    style = {};
    dataset = {};
    isConnected = true;
    children = [];
    append(node) { this.children.push(node); }
    remove() {}
    setAttribute(key, value) { this[key] = value; }
    hasAttribute(key) { return Object.hasOwn(this, key); }
    querySelector() { return null; }
    closest(selector) { return selector.includes('.card,') ? card : null; }
    contains(node) { return this.children.includes(node); }
    compareDocumentPosition() { return 4; }
  }
  const card = new Element(), heading = new Element(), element = new Element(), other = new Element();
  const text = { nodeType: 3, data: '  旧标题  ', get textContent() { return this.data; } };
  const hint = { nodeType: 1, textContent: '单位' }, control = { nodeType: 1, textContent: '筛选' };
  heading.childNodes = [text, hint, control];
  heading.contains = node => heading.childNodes.includes(node);
  if (explicit) heading.setAttribute('data-panel-title-for', 'a');
  card.querySelectorAll = selector => selector === '[data-panel-id]'
    ? shared ? [element, other] : [element] : ambiguous ? [heading, new Element()] : [heading];
  const document = {
    documentElement: {}, createElement: () => new Element(), getElementById: () => null,
    querySelectorAll(selector) {
      const matches = selector === '[data-panel-title-for="a"]' && explicit ? [heading] : [];
      return Object.assign(matches, { item: index => matches[index] || null });
    },
  };
  const window = {};
  runInNewContext(`(${dashboardBridgeRuntime.toString()})('test', ${editable})`, {
    document, window, parent: { postMessage: message => events.push(message) },
    HTMLElement: Element, Node: { TEXT_NODE: 3, DOCUMENT_POSITION_FOLLOWING: 4 },
    addEventListener() {}, MutationObserver: class { observe() {} }, getComputedStyle: () => ({}),
    requestAnimationFrame: callback => callback(), setTimeout() {}, clearTimeout() {},
  });
  async function render(change = {}) {
    await window.dataagent.panel({ id: 'a', title: '新标题', element, load: async () => ({}), render() {}, ...change });
    return events.at(-1);
  }
  return { render, heading, text, hint, control, element, api: window.dataagent };
}

test('both previews bind a unique title without interpreting markup or replacing sibling controls', async () => {
  for (const editable of [true, false]) {
    const { render, text, heading, hint, control, element } = fixture({ editable, explicit: true, ambiguous: true });
    const title = '<b>标题</b> $&';
    const result = await render({ title });
    assert.equal(result.state, 'ready');
    assert.equal(result.warning, '');
    assert.equal(text.data, '  ' + title + '  ');
    assert.deepEqual(heading.childNodes, [text, hint, control]);
    if (editable) assert.equal(element.children.at(-1)['aria-label'], '修改面板：' + title);
  }
});

test('legacy static heading follows the panel on redraw and when a new filter returns no data', async () => {
  const { render, text } = fixture();
  assert.equal((await render()).state, 'ready');
  assert.equal(text.data.trim(), '新标题');
  assert.equal((await render({ title: '另一个标题', load: async () => ({ rows: [] }) })).state, 'empty');
  assert.equal(text.data.trim(), '另一个标题');
});

test('ambiguous headings, shared cards and a sibling with the old title are left alone', async () => {
  for (const options of [{ ambiguous: true }, { shared: true }, { duplicate: true }]) {
    const { render, text, api } = fixture(options);
    if (options.duplicate) api.registerPanels([{ id: 'b', title: '旧标题' }]);
    const result = await render();
    assert.equal(result.state, 'ready');
    assert.match(result.warning, /核对面板标题/);
    assert.equal(text.data.trim(), '旧标题');
  }
});

test('a dynamic heading changed during render is preserved alongside the chart diagnostic', async () => {
  const { render, text } = fixture();
  const result = await render({
    load: async () => ({ columns: ['留存率'], rows: [[120]] }),
    render() { text.data = '动态标题'; },
  });
  assert.match(result.warning, /核对面板标题/);
  assert.match(result.warning, /比例超出/);
  assert.equal(text.data, '动态标题');
});
