/**
 * The page as a choice under the pointer would leave it. Nothing is asked from the server: only
 * what can be drawn with the numbers that are on screen is shown this way.
 */
import type { ChartPaint, DataEaseLooks, DeBlock, DeChartData, DeRender, OutlineBlock, OutlineItem, PageTheme } from '../api/dataease';
import { DUAL, PALETTE } from './deChart';
import { isDated } from './dataeaseOutline';

/** One chart or the whole page; held: chosen and on its way, so it stays until the real one is there. */
export type Peek = ({ id: string; type?: string; paint?: ChartPaint | null } | { id?: undefined; theme?: PageTheme; palette?: string }) & { held?: boolean };

const HEX = /^#[0-9a-f]{6}$/i;
/** Looks have their own colours; with this one the charts take them. */
export const FOLLOW = 'follow';

/** The colours charts take that go with the page. */
export function pageColors(looks: DataEaseLooks, theme: PageTheme, palette?: string): string[] {
  return looks.palettes.find(p => p.id === palette)?.colors[theme] ?? looks.themes.find(t => t.id === theme)?.colors ?? PALETTE;
}

/** The colours of a chart with these of its own. */
export function paintColors(looks: DataEaseLooks, theme: PageTheme, palette: string | undefined, paint: ChartPaint | null | undefined): string[] {
  const page = pageColors(looks, theme, palette);
  const own = paint?.color;
  if (!own) return page;
  return HEX.test(own) ? [own, ...page.filter(c => c.toLowerCase() !== own.toLowerCase())] : pageColors(looks, theme, own);
}

/** The look a page has, or for one coloured by hand the closest there is. */
export const themeOf = (page: Pick<DeRender, 'theme' | 'dark'>): PageTheme => page.theme ?? (page.dark ? 'dark' : 'light');

function painted(chart: DeChartData, paint: ChartPaint | null | undefined, looks: DataEaseLooks, theme: PageTheme, palette?: string): DeChartData {
  return {
    ...chart, colors: paintColors(looks, theme, palette, paint), partColors: paint?.parts ?? {},
    ...(chart.type === 'indicator' ? { numberColor: paint?.color && HEX.test(paint.color) ? paint.color : undefined } : {}),
  };
}

const BARS = ['bar', 'bar-horizontal'];
const ROUND = ['pie', 'pie-donut'];

/** Whether the numbers on screen are enough to draw the chart as another type. */
export function canPeekType(chart: DeChartData | undefined, item: OutlineItem, block: OutlineBlock | undefined, type: string): boolean {
  if (!chart?.rows?.length || chart.pending || chart.error || !block || item.trend || item.measures.some(m => m.compare)) return false;
  if (item.dimensions.length !== 1 || item.type === 'table-info' || item.type === 'indicator') return false;
  if (item.series) return ['bar-stack', 'bar-group', ...(isDated(item, block) ? ['line', 'area'] : ['bar-horizontal'])].includes(type);
  const one = item.measures.length === 1;
  if (isDated(item, block)) return ['line', 'area', 'bar', 'table-normal'].includes(type) || type === DUAL && item.measures.length === 2;
  return BARS.includes(type) || type === 'table-normal' || ROUND.includes(type) && one;
}

/** A split chart has types of its own. */
const SPLIT: Record<string, string> = { area: 'area-stack', 'bar-horizontal': 'bar-stack-horizontal' };

/** Drawn as another type: what belonged to the old one only goes. */
function retyped(chart: DeChartData, wanted: string): DeChartData {
  const split = !!chart.columns?.some(c => c.role === 'series');
  const type = (split && SPLIT[wanted]) || wanted;
  const { ring: _r, barWidth: _b, labels: _l, scale: _s, axis: _a, axisRight: _ar, extremes: _e, widths: _w, lines: _li, ...rest } = chart;
  return { ...rest, type, ...(type === 'bar-horizontal' ? { labels: true, scale: false } : {}) };
}

/** The page with what is being looked at; the same object when there is nothing to show. */
export function peeked(page: DeRender, peek: Peek | null, looks: DataEaseLooks | null): DeRender {
  if (!peek) return page;
  if (peek.id !== undefined) {
    const { id, type, paint } = peek;
    return {
      ...page,
      blocks: page.blocks.map(b => {
        if (b.chart?.viewId !== id) return b;
        const chart = type ? retyped(b.chart, type) : b.chart;
        return { ...b, chart: paint !== undefined && looks ? painted(chart, paint, looks, themeOf(page), page.palette) : chart };
      }),
    };
  }
  if (!looks) return page;
  const theme = peek.theme ?? themeOf(page);
  const palette = peek.palette ?? page.palette;
  const look = peek.theme ? looks.themes.find(t => t.id === theme)?.look : page.look;
  // A section's name stands on the page itself and has no box to colour.
  const box = (b: DeBlock) => (!peek.theme || !look || !b.background ? b.background : b.kind === 'text' ? look.header : look.card);
  return {
    ...page, theme, palette, look,
    ...(peek.theme ? { dark: theme === 'dark', background: look?.page ?? page.background } : {}),
    blocks: page.blocks.map(b => ({
      ...b, background: box(b),
      ...(b.chart ? { chart: { ...painted(b.chart, b.paint, looks, theme, palette), ...(peek.theme && b.chart.type === DUAL && look?.right ? { rightColor: look.right } : {}) } } : {}),
    })),
  };
}

/**
 * Another type was chosen and its numbers are on their way: the chart is drawn with those it was
 * looked at with until then, instead of going blank.
 */
export function standIn(next: DeRender, shown: DeRender | null, peek: Peek | null): DeRender {
  if (!peek?.held || peek.id === undefined || !peek.type) return next;
  const had = shown?.blocks.find(b => b.chart?.viewId === peek.id)?.chart;
  if (!had?.rows?.length || had.pending) return next;
  return { ...next, blocks: next.blocks.map(b => (b.chart?.viewId === peek.id && b.chart.pending ? { ...b, chart: { ...b.chart, columns: had.columns, rows: had.rows } } : b)) };
}

/** How many charts would stay as they are when the whole page changes its colours. */
export const ownPaint = (page: DeRender | null): number => (page?.blocks ?? []).filter(b => b.chart && b.paint).length;

/**
 * A change tried out on the finished dashboard, with the numbers that are on screen for every
 * chart that still asks the same.
 */
export function tried(next: DeRender, shown: DeRender): DeRender {
  const had = new Map(shown.blocks.flatMap(b => (b.chart ? [[b.chart.viewId, b.chart] as const] : [])));
  return {
    ...next, undoable: shown.undoable, undoLabel: shown.undoLabel,
    blocks: next.blocks.map(b => {
      const old = b.chart?.same ? had.get(b.chart.viewId) : undefined;
      if (!b.chart || !old) return b;
      const { same: _s, formats, ...chart } = b.chart;
      let n = 0;
      const columns = old.columns?.map(c => {
        if (c.role !== 'measure' || !formats) return c;
        const { percent: _p, places: _d, ...plain } = c;
        return { ...plain, ...formats[n++] };
      });
      return { ...b, chart: { ...chart, pending: old.pending, error: old.error, late: old.late, columns, rows: old.rows, cut: old.cut, cells: old.cells, lineValues: old.lineValues } };
    }),
  };
}
