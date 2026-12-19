// Replays DataEase's "drag a chart onto a new light dashboard" flow (component-list.ts
// findNewComponentFromList -> dvMain.addComponent -> canvasStyle.adaptCurThemeCommonStyle) and
// prints the resulting component and chart view for each supported chart type.
import { BASE_VIEW_CONFIG, COLOR_CASES } from '@/views/chart/components/editor/util/chart'
import { findNewComponentFromList } from '@/custom-component/component-list'
import { DEFAULT_CANVAS_STYLE_DATA_LIGHT } from '@/views/chart/components/editor/util/dataVisualization'
import { adaptCurThemeCommonStyle } from '@/utils/canvasStyle'
import { store } from '@/store/modules/data-visualization/dvMain'

const copy = (o: any) => JSON.parse(JSON.stringify(o))
// Mirrors setupDefaultOptions of the chart classes under views/chart/components/js/panel/charts.
const setup: Record<string, (c: any) => void> = {
  bar: c => { c.senior.functionCfg.emptyDataStrategy = 'ignoreData' },
  'bar-horizontal': c => {
    if (!['left', 'middle', 'right'].includes(c.customAttr.label.position)) c.customAttr.label.position = 'middle'
    c.senior.functionCfg.emptyDataStrategy = 'ignoreData'
  },
  area: c => { c.senior.functionCfg.emptyDataStrategy = 'ignoreData' },
  pie: c => {
    const label = c.customAttr.label
    if (!['inner', 'outer'].includes(label.position)) label.position = 'outer'
    c.customAttr.label = { ...label, show: true, showDimension: true, showProportion: true, reserveDecimalCount: 2 }
    c.customStyle.legend.show = false
  },
  indicator: c => {
    const colors = COLOR_CASES[0].colors
    c.customAttr.basicStyle.colors = colors
    c.customAttr.indicator.color = colors[0]
    c.customAttr.indicatorName.color = colors[1]
  }
}
setup['pie-donut'] = setup.pie

store.canvasStyleData = copy(DEFAULT_CANVAS_STYLE_DATA_LIGHT)
const types = ['bar', 'bar-horizontal', 'line', 'area', 'pie', 'pie-donut', 'indicator', 'table-info', 'table-normal']
const out: any = { canvasStyle: copy(DEFAULT_CANVAS_STYLE_DATA_LIGHT), types: {} }
for (const type of types) {
  const component = findNewComponentFromList('UserView', type, { value: 'light' })
  component.id = 'template'
  const view = { ...copy(BASE_VIEW_CONFIG), id: component.id, type, render: component.render,
    isPlugin: false, plugin: { isPlugin: false } }
  setup[type]?.(view)
  view.title = component.name
  store.canvasViewInfo = { [component.id]: view }
  adaptCurThemeCommonStyle(component)
  out.types[type] = { component, view }
}
console.log(JSON.stringify(out))
