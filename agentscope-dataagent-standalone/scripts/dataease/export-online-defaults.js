// Captures chart templates from a customized (self-report) DataEase editor that has no source
// checkout. Steps:
//   1. Open the editor's "new dashboard" page (do not save), add one chart of each type:
//      indicator, table-normal, table-info, bar, bar-horizontal, line, area, pie, pie-donut.
//   2. Run this snippet in the editor tab's DevTools console; it downloads
//      dataease-defaults-online.json built from the editor's own in-memory defaults.
//   3. python -I scripts/dataease/normalize-online-defaults.py <downloaded.json> <version>
//      writes src/main/resources/dataease/defaults-<version>.json.
;(() => {
  const dv = document
    .querySelector('#app')
    .__vue_app__.config.globalProperties.$pinia._s.get('dataVisualization')
  const copy = x => JSON.parse(JSON.stringify(x))
  const out = { canvasStyle: copy(dv.canvasStyleData), types: {} }
  for (const component of dv.componentData) {
    out.types[component.innerType] = {
      component: copy(component),
      view: copy(dv.canvasViewInfo[component.id])
    }
  }
  const text = JSON.stringify(out, null, 2)
  if (/token|session|cookie|password/i.test(text)) throw new Error('export contains credential-like text')
  const a = document.createElement('a')
  a.href = URL.createObjectURL(new Blob([text], { type: 'application/json' }))
  a.download = 'dataease-defaults-online.json'
  document.body.appendChild(a)
  a.click()
  a.remove()
  return Object.keys(out.types)
})()
