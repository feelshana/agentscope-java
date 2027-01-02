import test from 'node:test';
import assert from 'node:assert/strict';
import { posix } from 'node:path';

const sources = Object.fromEntries(Object.entries({
  ...import.meta.glob('../src/**/*.{ts,tsx}', { query: '?raw', import: 'default', eager: true }),
  ...import.meta.glob('../src/**/*.css', { query: '?raw', import: 'default', eager: true }),
}).map(([path, text]) => [path.replace('../src/', ''), text]));

function importsOf(file) {
  if (file.endsWith('.css')) return [];
  return [...sources[file].matchAll(/^(?:import|export)\s+(?!type\b)(?:[^'";]*?\sfrom\s+)?'(\.[^']+)'/gm)]
    .map(match => posix.join(posix.dirname(file), match[1]))
    .map(path => [path, `${path}.ts`, `${path}.tsx`, `${path}/index.ts`, `${path}/index.tsx`].find(candidate => candidate in sources))
    .filter(Boolean);
}

/** The stylesheets a page brings without the ones loaded on demand. */
function stylesOf(file) {
  const seen = new Set();
  const visit = next => {
    if (seen.has(next)) return;
    seen.add(next);
    importsOf(next).forEach(visit);
  };
  visit(file);
  return [...seen].filter(name => name.endsWith('.css'));
}

const frame = importsOf('appStyles.ts');
const entry = stylesOf('main.tsx');

// Modeling, the theme dashboards, the studio and the deployment page are parts of their own: only they
// wear these styles, and they load them.
const ownParts = ['components/modeling/', 'pages/configure/KnowledgeEngineeringPage.css', 'pages/dashboards.css',
  'pages/DataEaseStudio.css', 'pages/admin/DeploymentPage.css', 'pages/configure/SemanticConfigPage.css',
  'components/WrenToolResult.css'];

test('a stylesheet comes with the frame unless it belongs to one part alone', () => {
  assert.equal(new Set(frame).size, frame.length, 'each is listed once');
  assert.ok(frame.length > 30);
  const unplaced = Object.keys(sources).filter(name => name.endsWith('.css') && !frame.includes(name)
    && !entry.includes(name) && !ownParts.some(part => name.startsWith(part)));
  // Loaded with one page only, a style is missing on every other page that borrows it: list it in appStyles.ts.
  assert.deepEqual(unplaced, []);
});

test('the dashboard studio does not wait for the styles of the other pages', () => {
  const studio = stylesOf('pages/DataEaseStudioPage.tsx');
  assert.ok(studio.includes('pages/DataEaseStudio.css'));
  assert.deepEqual(studio.filter(name => frame.includes(name)), []);
});
