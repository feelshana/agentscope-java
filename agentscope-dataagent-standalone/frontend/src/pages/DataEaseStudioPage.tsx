import { Suspense, lazy, useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { useHref, useSearchParams } from 'react-router-dom';
import type { CanvasTools } from '../components/dataease/DeCanvas';
import ToolPop, { ChartButtons, ChartSentence, Tool, changeable } from '../components/dataease/ChartTools';
import { InlineText } from '../components/dataease/controls';
import DraftWait, { Drafted } from '../components/dataease/DraftWait';
import Icon from '../components/dataease/DesIcon';
import DatasetPicker, { Look } from '../components/dataease/DatasetPicker';
import OutlinePanel from '../components/dataease/OutlinePanel';
import { PageButtons, PagePop, PageSet, PageTool } from '../components/dataease/PageTools';
import PublishDialog, { Made, MadeCard } from '../components/dataease/PublishDialog';
import TalkPane, { Last, Msg } from '../components/dataease/TalkPane';
import { stream } from '../api/chat';
import { turns } from '../api/sessions';
import {
  DATAEASE_AGENT_ID, DataEaseAsk, DataEaseAsks, DataEaseChart, DataEaseConversation, DataEaseDataset, DataEaseDirectory, DataEaseError, DataEaseLooks, DataEaseSession,
  DataEaseStatus, DatasetNames, DeChartData, DeRender, OutlineEdit, OutlineItem, OutlineView, bindDataEaseSession, buildDataEaseDashboard, checkDataEaseOutline,
  dataEaseAsks, dataEaseBuildStage, dataEaseChartData, dataEaseConversationName, dataEaseConversations, dataEaseDatasetNames, dataEaseDatasets, dataEaseDirectories, dataEaseEditUrl,
  dataEaseLooks, dataEaseOutline, dataEaseProfile, dataEaseSession, dataEaseStatus, dataEaseViewUrl, editDataEaseDashboard, editDataEaseOutline,
  outlineChartData, renderDataEaseDashboard, renderDataEaseOutline, startDataEaseOutline, tryDataEaseEdit, undoDataEaseDashboard, undoDataEaseOutline,
} from '../api/dataease';
import { replay, selfReportProjectName, unscoped } from '../utils/dataeaseAssist';
import { barred, Foreign, foreignText, MOST_DATASETS, RENAME } from '../utils/datasetPick';
import { backAddress, tellSaved } from '../utils/entryReturn';
import {
  ChartState, PAGE, Result, Scope, answered, builtItems, changedCharts, chartState, editedResult, keepData, maybeEmpty, nextTrouble, pageState, periodChoice, rangeText,
  didChange, refusals, requestScope, scopeKey, silentMeasures, slotOf, triedEdit, troubled,
} from '../utils/dataeaseOutline';
import { Peek, ownPaint, peeked, standIn, themeOf, tried } from '../utils/pagePeek';
import './DataEaseStudio.css';

// Drawing charts is half of what there is to read, and choosing datasets does not need it.
const readCanvas = () => import('../components/dataease/DeCanvas');
const DeCanvas = lazy(readCanvas);

type Range = { from: string; to: string };
/** What is under way; one thing at a time, so that no change meets another. */
type Work = 'bind' | 'draft' | 'chat' | 'edit' | 'build' | 'undo' | null;
/** Everything that can be open at a button or word; one of them at a time. */
type Open = Tool | { key: PageTool; at?: undefined };
const PAGE_TOOLS = ['look', 'layout', 'days'];
/** What a change did, for a moment, next to where it was made. */
type Toast = { text: string; tone: 'ok' | 'no'; undo: boolean };
interface EditOptions { stay?: boolean; held?: Peek }

const TOOL_NAMES: Record<string, string> = {
  de_dataset_fields: '读取字段与样例',
  de_propose_outline: '拟大纲',
  de_edit_outline: '修改大纲',
  de_current_dashboard: '读取当前仪表盘',
  de_edit_dashboard: '修改仪表盘',
  // Conversations from before the outline.
  de_save_dashboard: '保存仪表盘',
};
const OUTLINE_TOOLS = new Set(['de_propose_outline', 'de_edit_outline']);
const STEPS = ['选数据', '定大纲', '生成与修改'];
const PHASES = [
  { key: 'check', label: '查看数据', detail: '字段和 100 行样例' },
  { key: 'write', label: '拟大纲', detail: '正在想每个数据集画哪些图' },
  { key: 'preview', label: '取数预览', detail: '用真实数据画出来，不写入自助报表' },
] as const;
type Phase = typeof PHASES[number]['key'];

/** Instead of a version: the finished dashboard is on screen as the change left it. */
const SAVED = -1;

let seq = 0;
const nextId = () => `m${Date.now().toString(36)}${(seq++).toString(36)}`;
const words = (e: unknown) => String((e as Error).message);
const isGone = (message: string) => message.includes('已在自助报表中删除');

function when(ms: number) {
  const d = new Date(ms);
  if (Number.isNaN(d.getTime())) return '';
  const today = new Date();
  const same = d.toDateString() === today.toDateString();
  return same ? `今天 ${d.toLocaleTimeString('zh-CN', { hour: '2-digit', minute: '2-digit' })}`
    : d.toLocaleString('zh-CN', { month: 'numeric', day: 'numeric', hour: '2-digit', minute: '2-digit' });
}

/** Stored turns as chat messages, each tool step attached to the reply it led to. */
function restore(stored: Parameters<typeof replay>[0]): Msg[] {
  const out: Msg[] = [];
  for (const line of replay(stored, TOOL_NAMES)) {
    const last = out[out.length - 1];
    if (line.role === 'user') {
      const u = unscoped(line.text);
      out.push({ id: nextId(), role: 'user', text: u.text, scope: u.chart ? `只改：${u.chart}` : undefined });
    } else if (line.role === 'tool') {
      if (last?.role === 'assistant' && !last.text) last.steps = [...(last.steps ?? []), line.text];
      else out.push({ id: nextId(), role: 'assistant', text: '', steps: [line.text] });
    } else if (last?.role === 'assistant' && !last.text) last.text = line.text;
    else out.push({ id: nextId(), role: 'assistant', text: line.text });
  }
  return out;
}

function projectName(projectId?: string) {
  try {
    return selfReportProjectName(projectId, Object.entries(localStorage) as [string, string][]);
  } catch {
    return projectId ? `项目 ${projectId}` : '';
  }
}

/** The way into self-report's own editor, with what to know before going there. */
function EditMenu({ url, busy, onGo }: { url: string; busy: boolean; onGo: () => void }) {
  const [open, setOpen] = useState(false);
  return (
    <div className="des-menu-wrap">
      <button type="button" className="des-btn" disabled={busy} aria-expanded={open} onClick={() => setOpen(v => !v)}><Icon name="edit" />在自助报表中编辑</button>
      {open && (
        <div className="des-edit-hint" role="dialog" aria-label="在自助报表中编辑">
          <p>编辑器会在新标签页打开。改完先在那边保存，再关闭那个标签页，就回到这里；本页会自动刷新。</p>
          <div>
            <button type="button" className="des-btn des-btn-sm" onClick={() => setOpen(false)}>取消</button>
            <a className="des-btn des-btn-primary des-btn-sm" href={url} target="_blank" rel="noreferrer" onClick={() => { onGo(); setOpen(false); }}>打开编辑器</a>
          </div>
        </div>
      )}
    </div>
  );
}

/** One question before something that cannot be seen coming. */
function Ask({ title, text, yes, no, onYes, onNo }: { title: string; text: string; yes: string; no: string; onYes: () => void; onNo: () => void }) {
  const box = useRef<HTMLDialogElement | null>(null);
  useEffect(() => { const node = box.current; node?.showModal(); return () => node?.close(); }, []);
  return (
    <dialog ref={box} className="des-publish" aria-label={title} onCancel={e => { e.preventDefault(); onNo(); }}>
      <form method="dialog" onSubmit={e => { e.preventDefault(); onYes(); }}>
        <h2>{title}</h2><p>{text}</p>
        <footer><button type="button" className="des-btn" autoFocus onClick={onNo}>{no}</button><button type="submit" className="des-btn des-btn-primary">{yes}</button></footer>
      </form>
    </dialog>
  );
}

/** Full-screen workspace: pick datasets, agree on an outline over real data, make the dashboard, refine it. */
export default function DataEaseStudioPage() {
  const [params, setParams] = useSearchParams();
  const library = useHref('/dataease-dashboards');
  // The list in self-report somebody came from; kept in the address, so that a reload still knows it.
  const [list] = useState(() => backAddress(window.location.search));
  const libraryHref = list ?? library;
  const [status, setStatus] = useState<DataEaseStatus | null>(null);
  const [datasets, setDatasets] = useState<DataEaseDataset[] | null>(null);
  // Where the dashboard is filed: a directory of the current self-report project.
  const [dirs, setDirs] = useState<DataEaseDirectory[] | null>(null);
  const [dirRequired, setDirRequired] = useState(false);
  const [lastDir, setLastDir] = useState('');
  const [chosen, setChosen] = useState<string[]>([]);
  const [profiles, setProfiles] = useState<Record<string, Look>>({});
  const [foreign, setForeign] = useState<Foreign>({});
  const [slow, setSlow] = useState<string[]>([]);
  /** A new list of datasets starts over with what is known about them. */
  const [listing, setListing] = useState(0);
  const [repick, setRepick] = useState(false);
  const [conversationId, setConversationId] = useState(() => params.get('c') || crypto.randomUUID());
  const [session, setSession] = useState<DataEaseSession | null>(null);
  const [view, setView] = useState<OutlineView | null>(null);
  const [charts, setCharts] = useState<DataEaseChart[]>([]);
  const [scope, setScope] = useState<Scope>(PAGE);
  const [lastScope, setLastScope] = useState(scope);
  const [last, setLast] = useState<Last | null>(null);
  const [history, setHistory] = useState<DataEaseConversation[]>([]);
  const [drawer, setDrawer] = useState(false);
  const [messages, setMessages] = useState<Msg[]>([]);
  const [input, setInput] = useState('');
  const [work, setWork] = useState<Work>(null);
  const [phase, setPhase] = useState<Phase>('check');
  const [drafted, setDrafted] = useState<Drafted[]>([]);
  const [started, setStarted] = useState(0);
  const [now, setNow] = useState(Date.now());
  const [error, setError] = useState('');
  const [page, setPage] = useState<DeRender | null>(null);
  const pageRef = useRef<DeRender | null>(null);
  pageRef.current = page;
  const [rendering, setRendering] = useState(false);
  const [renderError, setRenderError] = useState('');
  const [viewRange, setViewRange] = useState<Range | null>(null);
  const [opened, setOpened] = useState<Range | null>(null);
  /** Asking under which name and where to make the dashboard; failure: why the last try did not work. */
  const [publishing, setPublishing] = useState(false);
  const [failure, setFailure] = useState('');
  const [made, setMade] = useState<Made & { id: string } | null>(null);
  /** Since when the finished dashboard is checked in the background; 0 when it is not. */
  const [checking, setChecking] = useState(0);
  /** The chart a change was about, to go to; a new object for every change. */
  const [spot, setSpot] = useState<{ id: string } | null>(null);
  /** What can be said about what is picked, as the server found it. */
  const [asks, setAsks] = useState<(DataEaseAsks & { about: string }) | null>(null);
  /** Changes made by clicking, done or refused: boxes then show what the chart has. */
  const [turn, setTurn] = useState(0);
  const [open_, setOpen] = useState<Open | null>(null);
  /** What the pointer is on, drawn as if it were chosen; nothing is asked or saved for it. */
  const [peek, setPeek] = useState<Peek | null>(null);
  const peekRef = useRef(peek);
  peekRef.current = peek;
  const [looks, setLooks] = useState<DataEaseLooks | null>(null);
  const [renaming, setRenaming] = useState<string | null>(null);
  const [toast, setToast] = useState<Toast | null>(null);
  /** Undoing would take back what somebody did in the editor: asked first. */
  const [touched, setTouched] = useState('');
  /** A change the assistant makes to the finished dashboard is on screen before it is saved. */
  const [trying, setTrying] = useState(false);
  /** What was asked for is saved and on screen; only the assistant's closing words are still to come. */
  const [landed, setLanded] = useState(false);
  const [opening, setOpening] = useState(!!params.get('c'));
  const abort = useRef<AbortController | null>(null);
  const skipped = useRef(false);
  const alive = useRef(true);
  const composer = useRef<HTMLTextAreaElement | null>(null);
  const viewRef = useRef<OutlineView | null>(null);
  // Answers for a conversation that is no longer open are dropped.
  const current = useRef(conversationId);
  current.current = conversationId;

  const busy = work !== null;
  const bound = session?.datasets?.length ? session.datasets : null;
  const built = !!view?.built;
  const gone = built && isGone(renderError);
  const picking = !bound || repick;
  const outline = view?.outline ?? null;
  // Published is published, also while the finished page is still being read.
  const published = built || !!made;
  const step = picking ? 0 : published ? 2 : 1;
  const items = useMemo(() => (built ? builtItems(charts) : outline?.charts ?? []), [built, charts, outline]);
  const itemsRef = useRef(items);
  itemsRef.current = items;
  const chartsRef = useRef(charts);
  chartsRef.current = charts;
  const states = useMemo(() => {
    const out: Record<string, ChartState> = {};
    for (const b of page?.blocks ?? []) if (b.chart) out[b.chart.viewId] = chartState(b.chart);
    return out;
  }, [page]);

  /** Puts the conversation into the address without losing the way back. */
  const address = useCallback((c: string | null) => {
    setParams({ ...(c ? { c } : {}), ...(list ? { backUrl: list } : {}) }, { replace: true });
  }, [list, setParams]);

  /** What to do once more after the self-report login is there again; nothing on the page is lost meanwhile. */
  const [signedOut, setSignedOut] = useState<{ again: () => void } | null>(null);
  const expired = useCallback((e: unknown, again: () => void) => {
    if (!(e instanceof DataEaseError) || !e.signedOut) return false;
    setSignedOut({ again });
    return true;
  }, []);

  const adopt = useCallback((v: OutlineView) => { viewRef.current = v; setView(v); }, []);
  const loadHistory = useCallback(() => { dataEaseConversations().then(setHistory).catch(() => undefined); }, []);

  // What the page looked like before a change: once the new one is there, go to what is different.
  const watch = useRef<OutlineItem[] | null>(null);
  useEffect(() => {
    const was = watch.current;
    if (!was || !page || (!built && page.version !== outline?.version)) return;
    const changed = changedCharts(was, items);
    if (!changed.length) return;
    watch.current = null;
    // A whole page that is new is read from its top.
    if (changed.length > 3) return;
    setSpot({ id: scope.kind === 'chart' && changed.includes(scope.id) ? scope.id : changed[0] });
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [page, items]);

  // Layout first, then every chart on its own: charts appear as DataEase answers each one.
  const drawGen = useRef(0);
  /** The finished dashboard before its last change made here, to show at once when that is undone. */
  const earlier = useRef<{ page: DeRender; charts: DataEaseChart[]; range: Range | null } | null>(null);
  /** Changes picked while an earlier one was still being read back. */
  const queued = useRef(0);
  /** Reads under way by their question: a page drawn anew meanwhile waits for them instead of asking again. */
  const asking = useRef(new Map<string, Promise<DeChartData>>());
  const fetchChart = useCallback(async (id: string, finished: boolean, meta: DeChartData, range: Range | null) => {
    const question = `${id}|${meta.key ?? meta.viewId}`;
    let read = asking.current.get(question);
    if (!read) {
      read = (finished ? dataEaseChartData(id, meta.viewId, range) : outlineChartData(id, meta.viewId, range))
        .catch(e => ({ viewId: meta.viewId, type: meta.type, title: meta.title, error: words(e) }))
        .finally(() => asking.current.delete(question));
      asking.current.set(question, read);
    }
    const data = await read;
    if (current.current !== id) return;
    // The page may be another one by now: the numbers belong to whichever chart still asks for them.
    setPage(cur => (cur ? { ...cur, blocks: cur.blocks.map(x => (x.chart?.pending && x.chart.viewId === meta.viewId && x.chart.key === meta.key ? { ...x, chart: answered(x.chart, data) } : x)) } : cur));
  }, []);
  /** Resolves once the new layout is on screen; the charts fill in one by one after that. */
  const draw = useCallback(async (id: string, finished: boolean, range: Range | null, keep = false) => {
    const gen = ++drawGen.current;
    setRendering(true);
    setRenderError('');
    try {
      const read: DeRender = finished ? await renderDataEaseDashboard(id, range ?? undefined, true) : await renderDataEaseOutline(id, range);
      if (gen !== drawGen.current) return;
      // An outline's charts know by their key whether anything about their data has changed.
      const layout = standIn(keep || !finished ? keepData(read, pageRef.current) : read, pageRef.current, peekRef.current);
      setPage(layout);
      // A change picked meanwhile stays on screen: this reading does not know it yet.
      if (!queued.current) setPeek(cur => (cur?.held ? null : cur));
      if (finished) setCharts(layout.charts ?? []);
      if (finished && !range) setOpened(layout.range ? { from: layout.range.from, to: layout.range.to } : null);
      void Promise.all(layout.blocks.filter(b => b.chart?.pending).map(b => fetchChart(id, finished, b.chart!, range)))
        .then(() => { if (gen === drawGen.current) setRendering(false); });
    } catch (e) {
      if (gen !== drawGen.current) return;
      setRendering(false);
      if (expired(e, () => void redraw.current(id, finished, range, keep))) return;
      if (isGone(words(e))) setPage(null);
      setRenderError(words(e));
    }
  }, [expired, fetchChart]);
  const redraw = useRef(draw);
  redraw.current = draw;

  /** Asks once more for a chart that did not get its data. */
  const retry = (viewId: string) => {
    const meta = page?.blocks.find(b => b.chart?.viewId === viewId)?.chart;
    if (!meta) return;
    setPage(cur => (cur ? { ...cur, blocks: cur.blocks.map(b => (b.chart?.viewId === viewId ? { ...b, chart: { ...b.chart, pending: true, error: undefined } } : b)) } : cur));
    void fetchChart(conversationId, built, meta, viewRange);
  };

  /**
   * Reads what is there now, after a change made here, by the assistant or in the editor.
   * keep: charts the change did not touch are not asked for their data again.
   */
  const reload = useCallback(async (id: string, range: Range | null, keep = false): Promise<OutlineView | null> => {
    // A finished dashboard is redrawn meanwhile: reading it takes the longest.
    const drawn = viewRef.current?.built ? draw(id, true, range, keep) : null;
    const [s, v] = await Promise.all([dataEaseSession(id), dataEaseOutline(id)]);
    if (current.current !== id) return null;
    setSession(s);
    // Just published: the outline stays in the panel until the dashboard's own charts are read.
    const turned = v.built && !!viewRef.current && !viewRef.current.built;
    if (!turned) adopt(v);
    await (drawn && v.built ? drawn : draw(id, v.built, range, keep));
    if (current.current !== id) return null;
    if (turned) adopt(v);
    return v;
  }, [adopt, draw]);

  const clear = useCallback(() => {
    drawGen.current++;
    earlier.current = null;
    viewRef.current = null;
    watch.current = null;
    setSpot(null); setPublishing(false); setFailure(''); setMade(null); setChecking(0);
    setOpen(null); setPeek(null); setRenaming(null); setToast(null); setTouched(''); setTrying(false); setLanded(false);
    setView(null); setCharts([]); setPage(null); setScope(PAGE); setLast(null); setMessages([]);
    setViewRange(null); setOpened(null); setError(''); setRenderError(''); setRendering(false); setRepick(false); setWork(null);
  }, []);

  const open = useCallback(async (id: string) => {
    abort.current?.abort();
    clear();
    setDrawer(false);
    setOpening(true);
    setConversationId(id);
    current.current = id;
    address(id);
    try {
      const s = await dataEaseSession(id);
      if (current.current !== id) return;
      setSession(s);
      if (!s) return;
      // Its layout does not wait for the outline beside it.
      const early = s.dashboardId ? draw(id, true, null) : null;
      const [v, stored] = await Promise.all([dataEaseOutline(id), turns(DATAEASE_AGENT_ID, id).catch(() => [])]);
      if (current.current !== id) return;
      // Chosen but never started, for example before there were outlines.
      const ready = v.built || v.outline ? v : await startDataEaseOutline(id, 'empty');
      if (current.current !== id) return;
      adopt(ready);
      setMessages(restore(stored));
      if (!early || !ready.built) void draw(id, ready.built, null);
      // Reloaded while a new dashboard was still being checked: what that finds must not get lost.
      if (ready.built) dataEaseBuildStage(id).then(s => { if (s.checking && current.current === id) setChecking(Date.now()); }).catch(() => undefined);
    } catch (e) {
      if (current.current !== id) return;
      if (expired(e, () => void reopen.current(id))) return;
      setError(words(e));
      // Another project's conversation: start a new one here instead of half-opening it.
      if (words(e).includes('另一个项目')) {
        setSession(null);
        setConversationId(crypto.randomUUID());
        address(null);
      }
    } finally {
      setOpening(false);
    }
  }, [address, adopt, clear, draw, expired]);
  const reopen = useRef(open);
  reopen.current = open;

  // Everything on the picker belongs to the project the self-report session is in right now.
  const loader = useRef<AbortController | null>(null);
  const loadDirs = useCallback((signal?: AbortSignal) => dataEaseDirectories(signal).then(d => {
    if (signal?.aborted) return;
    setDirRequired(d.required); setDirs(d.directories); setLastDir(d.last ?? '');
  }), []);
  const loadProject = useCallback(() => {
    loader.current?.abort();
    const controller = new AbortController();
    loader.current = controller;
    const { signal } = controller;
    const fail = (e: unknown) => { if (!signal.aborted && !expired(e, () => again_.current())) setError(words(e)); };
    dataEaseStatus(signal).then(s => {
      if (signal.aborted) return;
      setStatus(s);
      if (!s.enabled || !s.allowed) { setOpening(false); return; }
      loadHistory();
      dataEaseDatasets(signal).then(list => { if (!signal.aborted) setDatasets(list); }).catch(fail);
      // Only needed once a dashboard is made: read again then, if it does not work now.
      loadDirs(signal).catch(() => undefined);
    }).catch(e => { if (!signal.aborted) { fail(e); setOpening(false); } });
  }, [expired, loadDirs, loadHistory]);
  const again_ = useRef(loadProject);
  again_.current = loadProject;

  const refreshProject = () => {
    setError(''); setChosen([]); setProfiles({}); setForeign({}); setSlow([]); setListing(n => n + 1); setHistory([]);
    setDatasets(null); setDirs(null); setLastDir('');
    loadProject();
  };

  useEffect(() => {
    alive.current = true;
    const c = params.get('c');
    if (c) void open(c);
    loadProject();
    return () => { alive.current = false; loader.current?.abort(); abort.current?.abort(); };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  useEffect(() => {
    if (!busy) return;
    const t = window.setInterval(() => setNow(Date.now()), 500);
    return () => window.clearInterval(t);
  }, [busy]);
  useEffect(() => {
    const name = built ? page?.name : outline?.title;
    document.title = name ? `${name} · AI 生成仪表盘` : 'AI 生成仪表盘';
  }, [built, page?.name, outline?.title]);
  // A chart that is gone cannot be talked about any more.
  useEffect(() => { if (scope.kind === 'chart' && !busy && items.length && !items.some(i => i.id === scope.id)) setScope(PAGE); }, [scope, items, busy]);

  // What can be said follows what is picked and what the page looks like now.
  const about = `${conversationId}|${scopeKey(scope)}`;
  const known = !!view && view.blocks.every(b => b.complete);
  const ready = !!view && !busy && !picking && !gone && (!built || charts.length > 0);
  useEffect(() => {
    if (!ready) return;
    const stop = new AbortController();
    dataEaseAsks(conversationId, requestScope(scope), stop.signal)
      .then(a => setAsks({ ...a, about }))
      // Suggestions are a help, not a need: without them everything else goes on.
      .catch(() => { if (!stop.signal.aborted) setAsks({ recommended: [], all: [], about }); });
    return () => stop.abort();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [ready, about, known, charts, outline?.version]);
  const mine = asks?.about === about ? asks : null;

  // Slow dataset checks go on after the outline is there; pick up what they found.
  const waiting = !!view && !built && !busy && view.blocks.some(b => !b.complete);
  const polls = useRef(0);
  useEffect(() => { polls.current = 0; }, [conversationId]);
  useEffect(() => {
    if (!waiting || polls.current >= 30) return;
    const t = window.setTimeout(() => {
      polls.current++;
      dataEaseOutline(conversationId).then(v => {
        const had = viewRef.current;
        if (current.current !== conversationId || !had?.outline || !v.outline) return;
        if (v.outline.version === had.outline.version) adopt(v);
      }).catch(() => undefined);
    }, 3000);
    return () => window.clearTimeout(t);
  }, [waiting, view, conversationId, adopt]);

  // Back from the editor tab: show what was changed there.
  const editing = useRef(false);
  const back = useRef<() => void>(() => undefined);
  back.current = () => { if (!editing.current || busy || !built) return; earlier.current = null; void reload(conversationId, viewRange).catch(e => setRenderError(words(e))); };
  useEffect(() => {
    let at = 0;
    const seen = () => {
      if (document.visibilityState !== 'visible' || Date.now() - at < 2000) return;
      at = Date.now();
      back.current();
    };
    document.addEventListener('visibilitychange', seen);
    window.addEventListener('focus', seen);
    return () => { document.removeEventListener('visibilitychange', seen); window.removeEventListener('focus', seen); };
  }, []);

  // By the time datasets are chosen, what draws their charts is there.
  useEffect(() => { if (datasets || conversationId && opening) readCanvas().catch(() => undefined); }, [datasets, conversationId, opening]);

  const kept = useMemo(() => (bound ?? []).map(d => d.id), [bound]);
  /** What the names of fields told; a dataset chosen meanwhile that turns out to be no choice is taken back. */
  const named = useCallback((found: DatasetNames[]) => {
    setSlow(prev => { const more = found.filter(f => f.slow && !prev.includes(f.id)).map(f => f.id); return more.length ? [...prev, ...more] : prev; });
    setForeign(prev => ({ ...prev, ...Object.fromEntries(found.filter(f => f.foreign || !prev[f.id]).map(f => [f.id, f.foreign])) }));
  }, []);
  useEffect(() => {
    const out = chosen.filter(id => barred(id, foreign, kept));
    if (!out.length) return;
    setChosen(prev => prev.filter(id => !out.includes(id)));
    setError(out.map(id => `「${datasets?.find(d => d.id === id)?.name ?? '这个数据集'}」不能选，有 ${foreignText(foreign[id]!)}。`).join('') + RENAME);
  }, [chosen, datasets, foreign, kept]);

  /** Starts the check of a dataset and follows it until every question is answered. */
  const check = async (id: string, again: boolean) => {
    setProfiles(prev => ({ ...prev, [id]: 'loading' }));
    try {
      if (again) named(await dataEaseDatasetNames([id], true));
      for (let i = 0; i < 30 && alive.current; i++) {
        const p = await dataEaseProfile(id);
        setProfiles(prev => ({ ...prev, [id]: p }));
        if (p.foreign) named([{ id, foreign: p.foreign, slow: p.slow }]);
        if (p.complete) return;
        await new Promise(r => window.setTimeout(r, 2000));
      }
    } catch (e) {
      setProfiles(prev => ({ ...prev, [id]: 'error' }));
      expired(e, () => void check(id, again));
    }
  };

  const toggle = (d: DataEaseDataset) => {
    setError('');
    if (chosen.includes(d.id)) { setChosen(prev => prev.filter(x => x !== d.id)); return; }
    if (barred(d.id, foreign, kept) || chosen.length >= MOST_DATASETS) return;
    setChosen(prev => [...prev, d.id]);
    look(d);
  };
  const look = (d: DataEaseDataset, again = false) => { if (again || !profiles[d.id] || profiles[d.id] === 'error') void check(d.id, again); };

  const fresh = () => {
    abort.current?.abort();
    clear();
    setConversationId(crypto.randomUUID());
    address(null);
    setSession(null); setChosen([]); setDrawer(false);
  };

  const failed = async (e: unknown, again: () => void) => {
    if (expired(e, again)) return;
    setLast({ ok: [], no: [words(e)] });
    // People are looking at the chart they clicked, not at the chat.
    setToast({ text: words(e), tone: 'no', undo: false });
    // Someone changed it first: show theirs before going on.
    if (e instanceof DataEaseError && e.status === 409) await reload(conversationId, viewRange, true).catch(() => undefined);
  };

  /** Words for the assistant. With `fill`, blocks it leaves empty are filled from field types. */
  const ask = async (sentence: string, where: Scope = scope, fill?: { datasetId?: string }) => {
    const text = sentence.trim();
    const before = viewRef.current;
    if (!text || !before) return;
    const id = conversationId;
    const whole = !!fill && !fill.datasetId;
    watch.current = items;
    setError(''); setLast(null); setInput(''); setMade(null);
    setWork(whole ? 'draft' : 'chat');
    setStarted(Date.now()); setNow(Date.now());
    setPhase('check');
    setDrafted([]);
    const replyId = nextId();
    const label = where.kind === 'chart' ? items.find(i => i.id === where.id)?.title : where.kind === 'dataset' ? before.blocks.find(b => b.id === where.id)?.name : '';
    setMessages(prev => [...prev, { id: nextId(), role: 'user', text, scope: label ? `${where.kind === 'chart' ? '只改' : '数据集'}：${label}` : undefined },
      { id: replyId, role: 'assistant', text: '', steps: [], live: true }]);
    const patch = (f: (m: Msg) => Msg) => setMessages(prev => prev.map(m => (m.id === replyId ? f(m) : m)));
    const controller = new AbortController();
    abort.current = controller;
    skipped.current = false;
    let answer = '';
    let problem = '';
    let wrote = false;
    let left = 0;
    let call = '';
    // The outline is shown as soon as it is saved; the assistant's closing words may take longer.
    let shown: Promise<number | null> = Promise.resolve(null);
    const show = async () => {
      try {
        const v = await dataEaseOutline(id);
        if (current.current !== id) return null;
        adopt(v);
        if (whole) setWork(w => (w === 'draft' ? 'chat' : w));
        void draw(id, v.built, null);
        settle(id, v, null);
        return v.outline?.version ?? null;
      } catch {
        return null;
      }
    };
    // A finished dashboard: what the change will look like is there long before it is saved.
    const ahead = before.built ? tryOut(id, viewRange) : null;
    /** The dashboard as it is after the change; true when that is what is on screen. */
    const saved = async () => {
      ahead?.over();
      setLanded(true);
      try { return await reload(id, viewRange, true) ? SAVED : null; } catch { return null; }
    };
    try {
      for await (const event of stream(DATAEASE_AGENT_ID, { message: text, sessionKey: id, groupIds: [], dashboardScope: requestScope(where) }, controller.signal)) {
        if (event.type === 'token' && event.data) {
          answer += event.data;
          const t = answer;
          patch(m => ({ ...m, text: t }));
          setPhase(p => (p === 'check' ? 'write' : p));
        } else if (event.type === 'tool_progress' && !event.chart) {
          setPhase(p => (p === 'check' ? 'write' : p));
        } else if (event.type === 'tool_progress' && event.chart) {
          const { chart } = event;
          // A second try starts over.
          const again = event.toolCallId !== call;
          call = event.toolCallId ?? '';
          setDrafted(prev => [...(again ? [] : prev), chart]);
          setPhase(p => (p === 'check' ? 'write' : p));
        } else if (event.type === 'tool_call' && event.toolName) {
          const name = TOOL_NAMES[event.toolName] || event.toolName;
          // Words before a tool call lead up to it; the reply is what comes after the last one.
          answer = '';
          patch(m => ({ ...m, text: '', steps: [...(m.steps ?? []), name] }));
          setPhase(p => (p === 'check' ? 'write' : p));
          const wanted = event.toolName === 'de_edit_dashboard' ? triedEdit(event.toolInput) : null;
          if (wanted) ahead?.show(wanted, requestScope(where), text);
        } else if (event.type === 'tool_result' && event.toolName === 'de_edit_dashboard' && event.toolResult?.startsWith('error')) {
          ahead?.back();
        } else if (event.type === 'tool_result' && event.toolResult && !event.toolResult.startsWith('error')) {
          if (event.toolName === 'de_edit_dashboard') {
            const did = didChange(event.toolResult);
            wrote ||= did;
            if (did) shown = saved();
            else ahead?.back();
          }
          if (event.toolName === 'de_edit_dashboard' || OUTLINE_TOOLS.has(event.toolName ?? '')) left = refusals(event.toolResult).length;
          if (OUTLINE_TOOLS.has(event.toolName ?? '')) {
            wrote ||= didChange(event.toolResult);
            setPhase('preview');
            shown = show();
          }
        } else if (event.type === 'error') problem = event.error || event.message || '执行失败';
        // The connection may stay open for a while after the last word; the turn is over all the same.
        if (event.type === 'done') break;
      }
    } catch (e) {
      if (!controller.signal.aborted) problem = words(e);
    }
    if (current.current !== id) return;
    if (!wrote) ahead?.back();
    patch(m => ({ ...m, live: false }));
    if (problem) setMessages(prev => [...prev, { id: nextId(), role: 'error', text: problem }]);
    try {
      const drawn = await shown;
      if (current.current !== id) return;
      const at = viewRef.current;
      // Nothing but words came after the outline on screen: no need to draw it once more.
      // The numbers may have been looked at meanwhile, which makes another version of it.
      const same = drawn === SAVED ? !!at?.built : drawn !== null && !at?.built && (at?.outline?.version ?? 0) >= drawn;
      let v = same ? at : await reload(id, before.built ? viewRange : null, before.built);
      const target = fill?.datasetId;
      const empty = !!v?.outline && !v.built && !v.outline.charts.some(c => !target || c.dataset === target);
      const stopped = controller.signal.aborted && !skipped.current;
      if (fill && empty && !stopped) {
        v = await startDataEaseOutline(id, 'rules', target);
        if (current.current !== id) return;
        adopt(v);
        void draw(id, false, null);
        settle(id, v, null);
        const reason = skipped.current ? '' : problem ? `助手没有给出大纲（${problem.replace(/[。.]+$/, '')}），` : '助手没有给出可用的大纲，';
        const note = `${reason}${target ? '这一块' : '这份大纲'}按字段类型生成，可以直接改。`;
        setLast({ ok: [note + v.changed.join('；')], no: v.refused });
        setMessages(prev => [...prev, { id: nextId(), role: 'note', text: note }]);
      } else if (stopped) setLast(wrote ? null : { ok: [], no: ['已停止'] });
      else if (problem) setLast({ ok: [], no: [problem] });
      else if (answer.trim()) setLast({ ok: [], no: [], text: answer.trim(), tone: wrote ? 'ok' : 'no', left });
    } catch (e) {
      setLast({ ok: [], no: [words(e)] });
    } finally {
      if (current.current === id) {
        setWork(null);
        setLanded(false);
        loadHistory();
      }
    }
  };

  /** Binds the chosen datasets; then the assistant drafts everything, or people go block by block. */
  const begin = async (mode: 'auto' | 'step', topic: string) => {
    if (!chosen.length || busy) return;
    setError('');
    setWork('bind');
    const id = conversationId;
    try {
      const s = await bindDataEaseSession(id, chosen);
      const v = await startDataEaseOutline(id, 'empty');
      if (current.current !== id) return;
      setSession(s);
      adopt(v);
      setRepick(false);
      setLast(null);
      address(id);
      loadHistory();
      setWork(null);
      if (mode === 'auto') {
        await ask(topic ? `按这些数据集拟一份大纲。我想看：${topic}` : '按这些数据集拟一份大纲。', PAGE, {});
      } else {
        // A dataset that was just added is what comes next; on a new page people say what it is about.
        const first = repick ? v.blocks.find(b => !v.outline?.charts.some(c => c.dataset === b.id)) : null;
        setScope(first ? { kind: 'dataset', id: first.id } : PAGE);
        void draw(id, false, null);
        window.requestAnimationFrame(() => composer.current?.focus());
      }
    } catch (e) {
      if (!expired(e, () => void begin(mode, topic))) setError(words(e));
      setWork(null);
    }
  };

  // Leaving a text box saves it, and the click that left it often is the next change or "make it":
  // changes line up instead of blocking each other.
  const line = useRef<Promise<void>>(Promise.resolve());
  const [settling, setSettling] = useState(false);
  const edit = (change: OutlineEdit, { stay = false, held }: EditOptions = {}) => {
    // The finished dashboard takes one change after the other: each is saved and published.
    if (busy && (work !== 'edit' || built)) return;
    setMade(null);
    setToast(null);
    setRenaming(null);
    if (!stay) setOpen(null);
    setPeek(held ? { ...held, held: true } : null);
    setWork('edit');
    queued.current++;
    line.current = line.current.then(() => { queued.current--; return apply(change); });
  };
  const apply = async (change: OutlineEdit) => {
    const at = viewRef.current;
    if (!at || current.current !== conversationId) return;
    watch.current = itemsRef.current;
    setWork('edit');
    setStarted(Date.now()); setNow(Date.now());
    const ahead = at.built ? tryOut(conversationId, viewRange) : null;
    try {
      if (at.built) {
        ahead!.show(change);
        const done = await editDataEaseDashboard(conversationId, change);
        ahead!.over();
        told(editedResult(done));
        // Saved, and on screen already: reading it back does not keep anybody waiting.
        setWork(w => (w === 'edit' ? null : w));
        await reload(conversationId, viewRange, true);
      } else {
        const v = await editDataEaseOutline(conversationId, at.outline!.version, change);
        adopt(v);
        told({ ok: v.changed, no: v.refused });
        // A new default period is what people want to see now.
        const range = change.dateFilter || change.dateFilterOn !== undefined ? null : viewRange;
        setViewRange(range);
        void draw(conversationId, false, range);
        settle(conversationId, v, range);
      }
    } catch (e) {
      ahead?.back();
      setPeek(null);
      await failed(e, () => edit(change));
    } finally {
      setWork(w => (w === 'edit' && !queued.current ? null : w));
      setTurn(n => n + 1);
    }
  };
  /** A change made by clicking is said next to the page; only what was not done stays to be read. */
  const told = (r: Result) => {
    setLast(r.no.length ? { ok: r.ok, no: r.no } : null);
    if (r.no.length) setToast({ text: r.no[0], tone: 'no', undo: r.ok.length > 0 });
    else if (r.ok.length) setToast({ text: r.ok.length > 2 ? `${r.ok.slice(0, 2).join('；')} 等 ${r.ok.length} 处` : r.ok.join('；'), tone: 'ok', undo: true });
  };
  useEffect(() => {
    if (!toast) return;
    const t = window.setTimeout(() => setToast(null), toast.tone === 'ok' ? 6000 : 12000);
    return () => window.clearTimeout(t);
  }, [toast]);

  /** Shows changes to the finished dashboard before they are saved, and takes them back when that fails. */
  const tryOut = (id: string, range: Range | null) => {
    // Only the answer to the newest question may change the page, and none once the change is settled.
    let asked = 0;
    const start = pageRef.current && { page: pageRef.current, charts: chartsRef.current, range };
    let was: { page: DeRender; charts: DataEaseChart[] } | null = null;
    return {
      show: (change: OutlineEdit | string, where?: { chartId?: string; datasetId?: string }, said?: string) => {
        const mine = ++asked;
        tryDataEaseEdit(id, change, range, where, said).then(r => {
          const now = pageRef.current;
          if (mine !== asked || current.current !== id || !now) return;
          was ??= { page: now, charts: chartsRef.current };
          // An earlier change that is still being read back would take this one off the screen.
          drawGen.current++;
          setRendering(false);
          setPage(tried(r, now));
          if (r.charts) setCharts(r.charts);
          setPeek(null);
          setTrying(true);
        }).catch(() => undefined); // The change itself says what is wrong with it.
      },
      /** Saved: what is on screen is what there is, also when reading it again fails. */
      over: () => { asked++; was = null; earlier.current = start; setTrying(false); },
      back: () => {
        asked++;
        setTrying(false);
        if (was && current.current === id) { watch.current = null; setPage(was.page); setCharts(was.charts); }
        was = null;
      },
    };
  };

  /**
   * The outline is on screen; now its numbers are looked at, which takes as long as its slowest
   * dataset. Something changed here meanwhile is looked at with that change.
   */
  const settle = (id: string, v: OutlineView, range: Range | null) => {
    const version = v.outline?.version;
    if (v.built || version === undefined || !v.outline!.charts.length) return;
    checkDataEaseOutline(id, version).then(n => {
      const now = viewRef.current;
      if (current.current !== id || now?.built || now?.outline?.version !== version || !n.outline || n.built || n.outline.version === version) return;
      adopt(n);
      void draw(id, false, range);
    }).catch(() => undefined);
  };

  const undo = async (overwrite = false) => {
    if (busy) return;
    setMade(null);
    setToast(null);
    setTouched('');
    setOpen(null);
    setPeek(null);
    watch.current = items;
    setWork('undo');
    setStarted(Date.now()); setNow(Date.now());
    // What is undone is the change that is being read back right now.
    await line.current;
    const what = built ? pageRef.current?.undoLabel : undefined;
    const now = pageRef.current && { page: pageRef.current, charts: chartsRef.current };
    const then = built && earlier.current?.range === viewRange ? earlier.current : null;
    earlier.current = null;
    try {
      if (built) {
        if (then) { drawGen.current++; setRendering(false); setPage(then.page); setCharts(then.charts); setTrying(true); }
        setSession(await undoDataEaseDashboard(conversationId, overwrite));
        setTrying(false);
        if (then) { setLanded(true); setLast(null); }
        await reload(conversationId, viewRange, true);
        setLast(null);
      } else {
        const v = await undoDataEaseOutline(conversationId, outline!.version);
        adopt(v);
        setLast(null);
        void draw(conversationId, false, viewRange);
      }
      setToast({ text: what ? `已撤销：${what}` : '已撤销上一步', tone: 'ok', undo: false });
      // The reply above it still says that the change was made.
      setMessages(prev => (prev.length ? [...prev, { id: nextId(), role: 'note', text: what ? `已撤销：${what}` : '已撤销上一步' }] : prev));
    } catch (e) {
      if (then && now) { setPage(now.page); setCharts(now.charts); }
      if (e instanceof DataEaseError && e.touched) setTouched(words(e));
      else await failed(e, () => void undo(overwrite));
    } finally {
      setTrying(false);
      setLanded(false);
      setWork(null);
    }
  };

  const openPublish = () => {
    setFailure('');
    setPublishing(true);
    if (dirs === null) loadDirs().catch(e => setFailure(`没有读到保存目录：${words(e)}`));
  };
  const publish = async (name: string, directoryId: string) => {
    if (busy && work !== 'edit' || settling) return;
    const id = conversationId;
    setSettling(true);
    await line.current;
    setSettling(false);
    const ready = viewRef.current?.outline;
    if (!ready?.charts.length || viewRef.current?.built) return;
    watch.current = null;
    setFailure('');
    setWork('build');
    setStarted(Date.now()); setNow(Date.now());
    try {
      const done = await buildDataEaseDashboard(id, ready.version, name, directoryId || undefined);
      if (current.current !== id) return;
      setPublishing(false);
      setMade({ id: done.dashboardId, name: done.dashboardName, directory: dirs?.find(d => d.id === directoryId)?.path ?? '', problems: done.problems, checking: done.checking });
      setChecking(done.checking ? Date.now() : 0);
      setLast(null);
      setScope(PAGE);
      setViewRange(null);
      setMessages(prev => [...prev, { id: nextId(), role: 'note', text: [`「${done.dashboardName}」已保存到自助报表。`, ...(done.problems.length ? [`保存后核对发现：${done.problems.join('；')}`] : [])].join('') }]);
      loadHistory();
      tellSaved(done.dashboardId, done.dashboardName);
      // The preview's numbers hold for the dashboard: it asks the same.
      await reload(id, null, true).catch(e => setRenderError(words(e)));
    } catch (e) {
      if (current.current !== id) return;
      // Nothing was written: the dialog stays open with what was filled in.
      setFailure(words(e));
      // Changed or made somewhere else meanwhile: show how it is now before going on.
      if (e instanceof DataEaseError && e.status === 409) {
        const v = await reload(id, viewRange, true).catch(() => null);
        if (v?.built) { setPublishing(false); setLast({ ok: [], no: [words(e)] }); }
      }
    } finally {
      if (current.current === id) setWork(null);
    }
  };

  // The card is about what was done; whoever turns to a chart goes on, and what the card says is in the conversation too.
  // It goes in the same step: later it would move the chart away from where the page has just scrolled to.
  if (scope !== lastScope) {
    setLastScope(scope);
    if (scope.kind === 'chart') setMade(null);
  }

  // Nobody waits for the check: what it finds is added to the card, and to the conversation in case that was closed.
  useEffect(() => {
    if (!checking) return;
    let on = true;
    const t = window.setInterval(() => {
      const late = Date.now() - checking > 180_000;
      dataEaseBuildStage(conversationId).then(s => {
        if (!on || s.checking && !late) return;
        on = false;
        setChecking(0);
        setMade(cur => cur && { ...cur, checking: false, problems: [...cur.problems, ...s.problems] });
        if (s.problems.length) setMessages(prev => [...prev, { id: nextId(), role: 'note', text: `保存后核对发现：${s.problems.join('；')}` }]);
      }).catch(() => { if (on && late) setChecking(0); });
    }, 3000);
    return () => { on = false; window.clearInterval(t); };
  }, [checking, conversationId]);

  const canUndo = built ? !!page?.undoable : outline?.undoTo != null;
  // Colours and looks to choose from are the same for every page: read once, when there is one.
  const wantLooks = !!view && !looks;
  useEffect(() => {
    if (!wantLooks) return;
    const stop = new AbortController();
    dataEaseLooks(stop.signal).then(setLooks).catch(() => undefined);
    return () => stop.abort();
  }, [wantLooks]);

  const picked = scope.kind === 'chart' ? items.find(i => i.id === scope.id) : undefined;
  const block = picked && view?.blocks.find(b => b.id === picked.dataset);
  // Something that belongs to one chart goes when another one is picked.
  const pickedId = picked?.id ?? null;
  useEffect(() => { setOpen(cur => (cur && !PAGE_TOOLS.includes(cur.key) ? null : cur)); setRenaming(null); setPeek(null); }, [pickedId]);
  /** Nothing can be changed right now: something else is under way, or the last change is not saved yet. */
  const off = gone || busy && (work !== 'edit' || built);
  const openTool = open_ && !PAGE_TOOLS.includes(open_.key) ? open_ as Tool : null;
  const openPage = open_ && PAGE_TOOLS.includes(open_.key) ? open_.key as PageTool : null;
  const openAt = (t: Open | null) => { setPeek(cur => (cur?.held ? cur : null)); setOpen(t); };
  const peekAt = (p: Peek | null) => setPeek(cur => (!p && cur?.held ? cur : p));
  const filterOn = built ? items.some(i => i.dateFilter) || !!opened : !!outline?.dateFilter.enabled;
  const drawn = useMemo(() => page && peeked(page, peek, looks), [page, peek, looks]);
  const pageSet: PageSet = {
    theme: built ? page?.theme ?? null : outline?.theme ?? null, palette: (built ? page?.palette : outline?.palette) ?? 'follow', layout: built ? page?.layout ?? null : outline?.layout ?? null,
    days: built ? (opened ? rangeText(opened) : null) : outline?.dateFilter.enabled ? periodChoice(outline.dateFilter).label : null,
  };
  const tools: CanvasTools = {
    buttons: id => (picked?.id === id && changeable(picked, block) ? <ChartButtons item={picked} off={off} open={openTool} onOpen={openAt} /> : null),
    title: id => {
      if (picked?.id !== id || !changeable(picked, block)) return null;
      return renaming === id
        ? <InlineText className="des-title-edit" value={picked.title} label="图的标题" max={60} disabled={off} focus onSave={title => { if (title) edit({ update: [{ id, title }] }); }} onDone={() => setRenaming(null)} />
        : <button type="button" className="des-title-name" title={`${picked.title}\n点一下改名`} disabled={off} onClick={() => setRenaming(id)}>{picked.title}</button>;
    },
    words: (id, on) => {
      const item = items.find(i => i.id === id);
      const mineBlock = item && view?.blocks.find(b => b.id === item.dataset);
      if (!item || !mineBlock || !changeable(item, mineBlock)) return on ? <p className="des-words">这张图是在自助报表里做的，请在自助报表里改。</p> : null;
      const silent = silentMeasures(page?.blocks.find(b => b.chart?.viewId === id)?.chart);
      const left = item.measures.filter(m => !silent.includes((m.label || m.field).replace(/\*$/, '')) && !silent.includes(m.label || m.field));
      return <>
        {silent.length > 0 && <div className="des-cut is-foot" role="note">「{silent.join('、')}」全是 0，可能没有填
          {on && <button type="button" className="des-link" disabled={off} onClick={e => { e.stopPropagation(); edit(left.length && left.length < item.measures.length ? { update: [{ id, measures: left }] } : { remove: [id] }); }}>{left.length && left.length < item.measures.length ? '去掉它' : '删掉这张图'}</button>}</div>}
        <ChartSentence item={item} block={mineBlock} filterOn={filterOn} cells={on ? mine?.cells ?? null : null} picked={on} off={off} open={openTool} onOpen={openAt} />
      </>;
    },
  };

  // Short cuts for what is on the page; while somebody types, keys are letters.
  const keys = useRef<(e: KeyboardEvent) => void>(() => undefined);
  keys.current = e => {
    const t = e.target as HTMLElement | null;
    if (e.defaultPrevented || e.isComposing || picking || publishing || drawer || touched || t?.closest?.('input, textarea, select, [contenteditable="true"], dialog')) return;
    if ((e.ctrlKey || e.metaKey) && !e.shiftKey && !e.altKey && e.key.toLowerCase() === 'z') { if (canUndo && !off) { e.preventDefault(); void undo(); } return; }
    if (e.ctrlKey || e.metaKey || e.altKey || !picked) return;
    if (e.key === 'Escape') setScope(PAGE);
    else if (e.key === 'Delete' && !off) { e.preventDefault(); edit({ remove: [picked.id] }); }
  };
  useEffect(() => {
    const key = (e: KeyboardEvent) => keys.current(e);
    window.addEventListener('keydown', key);
    return () => window.removeEventListener('keydown', key);
  }, []);

  const goTo = (id: string) => { setScope({ kind: 'chart', id }); setSpot({ id }); };
  /** Goes to a chart without data, each time to the next one. */
  const lookAtTrouble = () => {
    const next = nextTrouble(troubled(items, states), scope.kind === 'chart' ? scope.id : null);
    if (next) goTo(next);
  };

  /** The dashboard was deleted in self-report: go on from its outline. */
  const again = async () => {
    setWork('undo');
    try {
      const v = await startDataEaseOutline(conversationId, 'empty');
      adopt(v);
      setLast(null);
      void draw(conversationId, false, null);
    } catch (e) {
      setRenderError(words(e));
    } finally {
      setWork(null);
    }
  };

  const changeRange = (r: Range) => { setViewRange(r); void draw(conversationId, built, r); };
  /** Selects the gap of a sentence, so that typing fills it in. */
  const fillIn = (text: string) => {
    const slot = slotOf(text);
    window.requestAnimationFrame(() => { composer.current?.focus(); if (slot) composer.current?.setSelectionRange(...slot); });
    return !!slot;
  };
  const send = () => { if (!busy && !fillIn(input)) void ask(input); };
  /** A sentence from the list: done at once, or put into the box to be completed. */
  const pick = (a: DataEaseAsk) => {
    if (a.why || busy) return;
    if (a.edit) { edit(a.edit); return; }
    setInput(a.say);
    fillIn(a.say);
  };
  const talkAbout = (s: Scope) => { setScope(s); if (s.kind === 'dataset') composer.current?.focus(); };

  if (status && (!status.enabled || !status.allowed)) {
    return (
      <div className="des-app"><div className="des-blocked">
        <h2>暂时无法使用</h2>
        <p>{!status.enabled ? '未启用 DataEase 对接：请在服务端配置 dataagent.dataease.*。'
          : status.selfReport ? (status.reason || '请先登录自助报表，再从自助报表进入。') : '数据集建仪表盘目前仅对平台管理员开放。'}</p>
        <div className="des-blocked-actions">
          {status.selfReport && status.enabled && <button type="button" className="des-btn des-btn-primary" onClick={() => window.location.reload()}>重试</button>}
          <a className="des-btn" href={libraryHref}>返回</a>
        </div>
      </div></div>
    );
  }

  const project = status?.selfReport ? projectName(status.projectId) : '';
  const elapsed = Math.max(0, Math.round((now - started) / 1000));
  const phaseAt = PHASES.findIndex(p => p.key === phase);
  const doing = drafted.length && phase === 'write' ? `已想好 ${drafted.length} 张图` : null;
  const saving = built && (work === 'edit' || work === 'undo' || trying);
  const name = built ? page?.name || session?.dashboardName || '' : made?.name ?? outline?.title ?? '';
  const reading = built && !page && rendering;
  const seen = reading ? { text: '正在读取', tone: 'plain' as const } : pageState(Object.values(states));
  const root = session?.dashboardId && status?.editorRoot ? status.editorRoot : null;
  const live = messages.find(m => m.live);
  const scopeItem = picked ?? null;
  const scopeBlock = scope.kind === 'dataset' ? view?.blocks.find(b => b.id === scope.id) : null;
  const chips = (mine?.recommended ?? []).slice(0, 3);
  // Only what this chart can really have, and nothing the buttons above already say.
  const fits = (mine?.all ?? []).filter(a => a.edit && !a.why && !chips.some(c => c.say === a.say)).slice(0, 2).map(a => a.say);
  const placeholder = scopeItem ? `说说「${scopeItem.title}」怎么改${fits.length ? `，如：${fits.join('、')}` : ''}`
    : scopeBlock ? `想从「${scopeBlock.name}」看什么，如：${scopeBlock.suggestions[0]?.title ?? '各类别的对比'}`
      : built ? '说说整个页面怎么改，如：默认看近 7 天' : '说说整个页面怎么改，如：默认看近 7 天、精简到 8 张图';

  const aboutText = scopeItem ? `图：${scopeItem.title}` : scopeBlock ? `数据集：${scopeBlock.name}` : '整个页面';

  const period = outline?.dateFilter.enabled ? `默认看${periodChoice(outline.dateFilter).label}` : '不放日期筛选，显示全部数据';
  const waitingFor = items.filter(i => (states[i.id] ?? 'pending') === 'pending').length;

  const picker = (
    <DatasetPicker key={`${repick ? 'repick' : conversationId}|${listing}`} datasets={datasets} known={bound ?? []} chosen={chosen} looks={profiles} foreign={foreign} slow={slow} kept={kept} recent={history} repick={repick} busy={busy} error={error}
      project={status?.selfReport ? (
        <div className="des-project">
          <span>当前项目</span><b title={project}>{project || '自助报表未返回'}</b>
          <button type="button" className="des-link" onClick={refreshProject} disabled={busy}>刷新</button>
          <small>在自助报表右上角切换项目后，点“刷新”。</small>
        </div>
      ) : null}
      empty={status?.selfReport
        ? `${project ? `当前项目「${project}」` : '自助报表当前项目'}里没有你可用的数据集。如果之前能看到，请在自助报表右上角切回原来的项目，再点上方“刷新”。`
        : '没有可用的数据集。'}
      onNames={named} onToggle={toggle} onLook={look} onRemove={id => setChosen(prev => prev.filter(x => x !== id))} onAgain={() => { setError(''); loadProject(); }} onOpen={id => void open(id)}
      onBegin={(mode, topic) => void begin(mode, topic)} onCancel={() => { setRepick(false); setError(''); }} />
  );

  return (
    <div className="des-app">
      <header className="des-top">
        <a className="des-back" href={libraryHref} title={list ? '回到仪表盘列表' : '返回我的仪表盘'}><Icon name="back" /></a>
        <div className="des-logo"><Icon name="spark" size={14} /></div>
        <div className="des-top-name">
          <strong>AI 生成仪表盘</strong>
          <span>{gone ? '已在自助报表中删除' : published ? '已保存到自助报表' : bound ? '大纲自动保存，仪表盘还没生成' : opening ? '正在打开' : '新建'}</span>
        </div>
        <ol className="des-steps" aria-label="进度">
          {STEPS.map((s, i) => (
            <li key={s} className={i < step ? 'is-done' : i === step ? 'is-active' : ''} aria-current={i === step ? 'step' : undefined}>
              <i>{i < step ? <Icon name="check" size={12} /> : i + 1}</i><span>{s}</span>
            </li>
          ))}
        </ol>
        <div className="des-top-actions">
          <button type="button" className="des-btn des-btn-ghost" onClick={() => { setDrawer(v => !v); loadHistory(); }} aria-expanded={drawer}><Icon name="history" />历史</button>
          {bound && <button type="button" className="des-btn des-btn-ghost" onClick={fresh} disabled={busy}><Icon name="plus" />新建</button>}
        </div>
      </header>

      {drawer && (
        <div className="des-drawer-mask" onClick={() => setDrawer(false)}>
          <aside className="des-drawer" onClick={e => e.stopPropagation()} aria-label="历史对话">
            <div className="des-drawer-head"><strong>历史仪表盘</strong><button type="button" className="des-icon-btn" onClick={() => setDrawer(false)} aria-label="关闭"><Icon name="close" /></button></div>
            {history.length === 0 ? <div className="des-muted des-pad">还没有记录。</div> : history.map(c => (
              <button key={c.conversationId} type="button" className={`des-history ${c.conversationId === conversationId ? 'is-current' : ''}`} onClick={() => void open(c.conversationId)}>
                <span className="des-history-name">{!c.dashboardId && <em className="des-lib-draft">草稿</em>}{dataEaseConversationName(c)}</span>
                <span className="des-history-meta">{c.datasets.map(d => d.name).join('、')}</span>
                <span className="des-history-meta">{when(c.updatedAt)}</span>
              </button>
            ))}
          </aside>
        </div>
      )}

      {signedOut && (
        <div className="des-signed-out" role="alert">
          <Icon name="warn" size={15} /><span>自助报表登录已过期。请刷新自助报表页面，再点“重试”。这里的大纲和对话都还在。</span>
          <button type="button" className="des-btn des-btn-primary des-btn-sm" disabled={busy} onClick={() => { const { again } = signedOut; setSignedOut(null); again(); }}>重试</button>
        </div>
      )}

      {opening ? (
        <div className="des-center"><div className="des-spinner" /><span>正在打开，要先读取各数据集的字段…</span></div>
      ) : picking ? picker : !view ? (
        <div className="des-center"><span>{error || '没有读到这个对话的大纲'}</span><button type="button" className="des-btn" onClick={() => void open(conversationId)}>重试</button></div>
      ) : (
        <div className="des-work">
          <aside className="des-chat">
            <OutlinePanel view={view} items={items} built={built} reading={reading} title={name} range={built ? opened : null} shown={page?.range ? rangeText(page.range) : ''}
              states={states} scope={scope} busy={off}
              onScope={talkAbout} onEdit={edit}
              onFill={id => void ask('给这个数据集配一组图，挑最值得看的。', { kind: 'dataset', id }, { datasetId: id })}
              onDatasets={() => { setChosen(bound!.map(d => d.id)); setRepick(true); }} />
            <TalkPane blocks={view.blocks} scope={scope} picked={scopeItem?.title ?? null} about={aboutText} messages={messages} last={last}
              doing={work === 'chat' ? `${doing ?? live?.steps?.[live.steps.length - 1] ?? '正在想'}… ${elapsed}s` : null} talking={work === 'chat' || work === 'draft'}
              chips={chips} asks={mine?.all ?? null} input={input} box={composer} placeholder={placeholder} busy={busy} off={gone}
              onUndo={canUndo && !busy ? () => void undo() : undefined} onInput={setInput} onScope={setScope} onPick={pick} onSend={send} onStop={() => abort.current?.abort()} />
          </aside>

          <section className="des-stage">
            <div className="des-stage-bar">
              {saving ? <span className="des-pill is-preview" role="status"><span className="des-mini-spin" />{work === 'undo' ? '正在恢复上一版' : trying ? '先给你看，正在保存' : '正在存到自助报表'}… {elapsed} 秒</span>
                : <span className={`des-pill ${published ? 'is-ok' : 'is-preview'}`}>{published ? '已保存，每次修改直接生效' : '预览：真实数据，还没写入自助报表'}</span>}
              {work !== 'draft' && !gone && (seen.tone === 'warn'
                ? <button type="button" className="des-pill is-warn" title="点一下，逐张查看" onClick={lookAtTrouble}>{seen.text}</button>
                : <span className={`des-pill is-${seen.tone}`}>{seen.text}</span>)}
              <span className="des-push" />
              {items.length > 0 && !gone && work !== 'draft' && <PageButtons now={pageSet} looks={looks} off={off} open={openPage} onOpen={k => openAt(k && { key: k })} />}
              <button type="button" className="des-btn des-btn-ghost" onClick={() => void undo()} disabled={busy || gone || !canUndo}
                title={!canUndo ? '还没有可撤销的修改' : built && page?.undoLabel ? `撤销：${page.undoLabel}` : '恢复到上一步'}><Icon name="undo" />撤销</button>
              {built ? root && !gone && <>
                <a className="des-btn des-btn-ghost" href={dataEaseViewUrl(root, session!.dashboardId!)} target="_blank" rel="noreferrer"><Icon name="eye" />查看页</a>
                <EditMenu url={dataEaseEditUrl(root, session!.dashboardId!, list)} busy={busy} onGo={() => { editing.current = true; }} />
              </> : !published && (
                <button type="button" className="des-btn des-btn-primary" disabled={busy && work !== 'edit' || settling || !outline?.charts.length} onClick={openPublish}>{settling ? '正在保存修改…' : '保存到自助报表'}</button>
              )}
            </div>
            {made && !gone && <MadeCard made={made} url={status?.editorRoot ? dataEaseViewUrl(status.editorRoot, made.id) : null} onClose={() => setMade(null)} list={list} selfReport={!!status?.selfReport}
              edit={status?.editorRoot && <EditMenu url={dataEaseEditUrl(status.editorRoot, made.id, list)} busy={busy} onGo={() => { editing.current = true; }} />} />}
            {work === 'draft' ? (
              <DraftWait steps={PHASES} at={phaseAt} doing={doing} elapsed={elapsed} drafted={drafted} blocks={view.blocks} onStop={() => abort.current?.abort()}
                onSkip={phase !== 'preview' ? () => { skipped.current = true; abort.current?.abort(); } : undefined} />
            ) : gone ? (
              <div className="des-center">
                <span>这个仪表盘已在自助报表中删除。</span>
                <button type="button" className="des-btn des-btn-primary" disabled={busy} onClick={() => void again()}>回到大纲，重新生成</button>
              </div>
            ) : page ? (
              <div className="des-board"><Suspense fallback={<div className="des-center"><div className="des-spinner" /><span>正在准备画布…</span></div>}>
                {(busy || rendering) && <div className="des-bar" />}
                {renderError && <div className="des-banner">{renderError} <button type="button" onClick={() => void draw(conversationId, built, viewRange)}>重试</button></div>}
                <div className="des-board-scroll">
                  {page.blocks.length ? <>
                    <DeCanvas page={drawn ?? page} loading={busy && !trying && !landed && !peek} tools={tools} selected={scope.kind === 'chart' ? scope.id : null} spot={spot} onRetry={busy ? undefined : retry}
                      onSelect={busy ? undefined : c => setScope(c ? { kind: 'chart', id: c.viewId } : PAGE)} onRange={changeRange}
                      onUnbound={busy ? undefined : (id, right) => edit({ update: [{ id, [right ? 'axisRight' : 'axis']: {} }] })}
                      note={built ? undefined : '只改变这里的预览范围；默认时间在画布上方的“时间”里改。'} />
                    <div className="des-board-foot">图表数据由自助报表按当前时间范围实时查询；点一张图就能改它。</div>
                  </> : <div className="des-ghost">还没有图。在左边选一个数据集，说想看什么，或点一个推荐的图。</div>}
                </div>
              </Suspense></div>
            ) : (
              <div className="des-center">
                {renderError ? <><span>{renderError}</span><button type="button" className="des-btn" onClick={() => void draw(conversationId, built, viewRange)}>重试</button></>
                  : <><div className="des-spinner" /><span>{built ? '正在读取仪表盘…' : '正在准备预览…'}</span></>}
              </div>
            )}
            {toast && !gone && (
              <div className={`des-toast is-${toast.tone}`} role="status">
                <Icon name={toast.tone === 'ok' ? 'check' : 'warn'} size={14} /><span>{toast.text}</span>
                {toast.undo && canUndo && !busy && <button type="button" onClick={() => void undo()}>撤销</button>}
                <button type="button" aria-label="关闭提示" onClick={() => setToast(null)}><Icon name="close" size={12} /></button>
              </div>
            )}
          </section>
          {openTool && picked && block && !gone && <ToolPop tool={openTool} item={picked} block={block} items={items} chart={page?.blocks.find(b => b.chart?.viewId === picked.id)?.chart} aids={mine?.aids ?? null} cells={mine?.cells ?? null}
            looks={looks} theme={page ? themeOf(page) : 'light'} palette={pageSet.palette} filterOn={filterOn} built={built} off={off} turn={turn} onOpen={openAt} onPeek={peekAt} onEdit={edit}
            onRename={() => { setOpen(null); setRenaming(picked.id); }} />}
          {openPage && page && !gone && <PagePop open={openPage} now={pageSet} looks={looks} own={ownPaint(page)} off={off} onPeek={peekAt} onEdit={edit} onClose={() => openAt(null)} />}
        </div>
      )}
      {touched && <Ask title="撤销会盖掉在自助报表里的改动" text={`${touched.replace(/[。.]?$/, '。')}盖掉的那一版会留着，再撤销一次就能找回。`} yes="仍然撤销" no="不撤销" onYes={() => void undo(true)} onNo={() => setTouched('')} />}
      {publishing && outline && !built && (
        <PublishDialog conversationId={conversationId} title={outline.title} dirs={dirs} required={dirRequired} directoryId={session?.directoryId || lastDir}
          charts={items.length} datasets={(view?.blocks ?? []).filter(b => items.some(i => i.dataset === b.id)).map(b => b.name)} period={period} waiting={waitingFor} doubtful={maybeEmpty(items, states)}
          selfReport={!!status?.selfReport} busy={work === 'build' || settling} elapsed={elapsed} failed={failure}
          onLook={id => { setPublishing(false); goTo(id); }} onClose={() => setPublishing(false)} onPublish={(n, d) => void publish(n, d)} />
      )}
    </div>
  );
}
