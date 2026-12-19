// Regenerates src/main/resources/dataease/defaults-<version>.json from DataEase frontend sources,
// so generated dashboards carry exactly the defaults the DataEase editor uses for new charts.
// Usage (from the repository root, after `npm --prefix frontend install`):
//   node scripts/dataease/export-defaults.mjs E:/dataease-2.10.15 v2.10.15
import { fileURLToPath, pathToFileURL } from 'node:url'
import path from 'node:path'
import fs from 'node:fs'
import { execFileSync } from 'node:child_process'

const here = path.dirname(fileURLToPath(import.meta.url))
const root = path.resolve(here, '../..')
const [deRoot, version] = process.argv.slice(2)
if (!deRoot || !version) throw new Error('usage: export-defaults.mjs <dataease-source-root> <version>')
const SRC = path.resolve(deRoot, 'core/core-frontend/src').replace(/\\/g, '/')
const modules = path.join(root, 'frontend/node_modules')
const esbuild = await import(pathToFileURL(path.join(modules, 'esbuild/lib/main.js')).href)
const stub = name => path.join(here, 'stubs', name).replace(/\\/g, '/')
const map = {
  '@/hooks/web/useI18n': stub('i18n.ts'),
  '@/utils/utils': stub('utils.ts'),
  '@/views/visualized/data/dataset/form/util': stub('misc.ts'),
  '@/views/chart/components/js/util': stub('misc.ts'),
  '@/store/modules/data-visualization/dvMain': stub('store.ts'),
  '@/hooks/web/useEmitt': stub('store.ts'),
  '@/utils/translate': stub('store.ts'),
  'lodash-es': stub('lodash-es.ts'),
  'lodash-full': path.join(modules, 'lodash/lodash.js').replace(/\\/g, '/')
}
const alias = {
  name: 'alias',
  setup(b) {
    b.onResolve({ filter: /^(@\/|lodash-es$|lodash-full$)/ }, a => {
      if (map[a.path]) return { path: map[a.path] }
      return { path: SRC + '/' + a.path.slice(2) + (/\.\w+$/.test(a.path) ? '' : '.ts') }
    })
  }
}
const bundle = path.join(here, '.defaults.mjs')
await esbuild.build({
  entryPoints: [path.join(here, 'entry.ts')], bundle: true, platform: 'node', format: 'esm',
  outfile: bundle, plugins: [alias], logLevel: 'error', loader: { '.svg': 'empty', '.png': 'empty' }
})
const raw = JSON.parse(execFileSync(process.execPath, [bundle], { encoding: 'utf8', maxBuffer: 1 << 26 }))
fs.rmSync(bundle)
const out = { version, canvasStyle: raw.canvasStyle, types: raw.types }
const target = path.join(root, `src/main/resources/dataease/defaults-${version}.json`)
fs.writeFileSync(target, JSON.stringify(out))
console.log('wrote', target)
