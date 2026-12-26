import { FormEvent, KeyboardEvent, useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { useHref, useSearchParams } from 'react-router-dom';
import Markdown from '../components/Markdown';
import DeCanvas, { DeCanvasSkeleton } from '../components/dataease/DeCanvas';
import Icon, { DesIconName } from '../components/dataease/DesIcon';
import AskCatalogue, { Say } from '../components/dataease/AskCatalogue';
import OutlinePanel from '../components/dataease/OutlinePanel';
import { stream } from '../api/chat';
import { turns } from '../api/sessions';
import {
  DATAEASE_AGENT_ID, DataEaseAsk, DataEaseAsks, DataEaseChart, DataEaseConversation, DataEaseDataset, DataEaseDirectory, DataEaseError, DataEaseSession,
  DataEaseStatus, DatasetProfile, DeChartData, DeRender, OutlineEdit, OutlineView, bindDataEaseSession, buildDataEaseDashboard,
  dataEaseAsks, dataEaseChartData, dataEaseConversationName, dataEaseConversations, dataEaseDatasets, dataEaseDirectories, dataEaseEditUrl,
  dataEaseOutline, dataEaseProfile, dataEaseSession, dataEaseStatus, dataEaseViewUrl, editDataEaseDashboard, editDataEaseOutline,
  outlineChartData, renderDataEaseDashboard, renderDataEaseOutline, startDataEaseOutline, undoDataEaseDashboard, undoDataEaseOutline,
} from '../api/dataease';
import { replay, selfReportProjectName, unscoped } from '../utils/dataeaseAssist';
import {
  ChartState, PAGE, Result, Scope, builtItems, chartIcon, chartState, editedResult, keepData, pageState, profileText, refusals, requestScope, scopeKey, scopeOf, slotOf,
} from '../utils/dataeaseOutline';
import './DataEaseStudio.css';

type Msg = { id: string; role: 'user' | 'assistant' | 'note' | 'error'; text: string; scope?: string; steps?: string[]; live?: boolean };
type Range = { from: string; to: string };
/** What is under way; one thing at a time, so that no change meets another. */
type Work = 'bind' | 'draft' | 'chat' | 'edit' | 'build' | 'undo' | null;
/** left: how many things the platform did not do, counted by it and not by the assistant. */
type Last = Result & { text?: string; tone?: 'ok' | 'no'; left?: number };
/** A chart of the outline that is being written. */
type Drafted = { type: string; title: string; dataset: string };

const TOOL_NAMES: Record<string, string> = {
  de_dataset_fields: '读取字段与样例',
  de_propose_outline: '拟大纲',
  de_edit_outline: '修改大纲',
  de_current_dashboard: '读取当前仪表盘',
  de_edit_dashboard: '局部修改并发布仪表盘',
  // Conversations from before the outline.
  de_save_dashboard: '保存并发布仪表盘',
};
const OUTLINE_TOOLS = new Set(['de_propose_outline', 'de_edit_outline']);
const STEPS = ['选数据', '定大纲', '生成与修改'];
const PHASES = [
  { key: 'check', label: '查看数据', detail: '行数、日期范围和分类数量' },
  { key: 'write', label: '拟大纲', detail: '正在想每个数据集画哪些图' },
  { key: 'preview', label: '取数预览', detail: '用真实数据画出来，不写入自助报表' },
] as const;
type Phase = typeof PHASES[number]['key'];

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

/** What the last change did and what it left out. */
function LastResult({ last, onUndo }: { last: Last; onUndo?: () => void }) {
  const undo = onUndo && <button type="button" className="des-link" onClick={onUndo}>撤销</button>;
  if (last.text) {
    return (
      <div className={`des-last ${last.tone === 'no' ? 'is-no' : ''}`} role="status">
        {!!last.left && <p className="des-last-no"><b>有 {last.left} 项没有做</b></p>}
        <Markdown>{last.text}</Markdown>{last.tone === 'ok' && undo}
      </div>
    );
  }
  return (
    <div className={`des-last ${last.ok.length ? '' : 'is-no'}`} role="status">
      <ul className="des-last-items">
        {last.ok.map(t => <li key={t}><Icon name="check" size={13} /><span>{t}</span></li>)}
        {last.no.map(t => <li key={t} className="is-no"><Icon name="warn" size={13} /><span>{last.ok.length ? `没有改：${t}` : t}</span></li>)}
      </ul>
      {last.ok.length > 0 && undo}
    </div>
  );
}

/** Full-screen workspace: pick datasets, agree on an outline over real data, make the dashboard, refine it. */
export default function DataEaseStudioPage() {
  const [params, setParams] = useSearchParams();
  const libraryHref = useHref('/dataease-dashboards');
  const [status, setStatus] = useState<DataEaseStatus | null>(null);
  const [datasets, setDatasets] = useState<DataEaseDataset[] | null>(null);
  // Where the dashboard is filed: a directory of the current self-report project.
  const [dirs, setDirs] = useState<DataEaseDirectory[] | null>(null);
  const [dirRequired, setDirRequired] = useState(false);
  const [dir, setDir] = useState('');
  const [chosen, setChosen] = useState<string[]>([]);
  const [profiles, setProfiles] = useState<Record<string, DatasetProfile | 'loading' | 'error'>>({});
  const [query, setQuery] = useState('');
  const [want, setWant] = useState('');
  const [repick, setRepick] = useState(false);
  const [conversationId, setConversationId] = useState(() => params.get('c') || crypto.randomUUID());
  const [session, setSession] = useState<DataEaseSession | null>(null);
  const [view, setView] = useState<OutlineView | null>(null);
  const [charts, setCharts] = useState<DataEaseChart[]>([]);
  const [scope, setScope] = useState<Scope>(PAGE);
  const [tab, setTab] = useState<'plan' | 'chat'>('plan');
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
  const [editHint, setEditHint] = useState(false);
  /** What can be said about what is picked, as the server found it. */
  const [asks, setAsks] = useState<(DataEaseAsks & { about: string }) | null>(null);
  const [catalogue, setCatalogue] = useState(false);
  /** Changes made by clicking, done or refused: boxes then show what the chart has. */
  const [turn, setTurn] = useState(0);
  const [opening, setOpening] = useState(!!params.get('c'));
  const abort = useRef<AbortController | null>(null);
  const skipped = useRef(false);
  const alive = useRef(true);
  const bottom = useRef<HTMLDivElement | null>(null);
  const newest = useRef<HTMLLIElement | null>(null);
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
  const step = picking ? 0 : built ? 2 : 1;
  const items = useMemo(() => (built ? builtItems(charts) : outline?.charts ?? []), [built, charts, outline]);
  const states = useMemo(() => {
    const out: Record<string, ChartState> = {};
    for (const b of page?.blocks ?? []) if (b.chart) out[b.chart.viewId] = chartState(b.chart);
    return out;
  }, [page]);

  const adopt = useCallback((v: OutlineView) => { viewRef.current = v; setView(v); }, []);
  const loadHistory = useCallback(() => { dataEaseConversations().then(setHistory).catch(() => undefined); }, []);

  // Layout first, then every chart on its own: charts appear as DataEase answers each one.
  const drawGen = useRef(0);
  /** Resolves once the new layout is on screen; the charts fill in one by one after that. */
  const draw = useCallback(async (id: string, finished: boolean, range: Range | null, keep = false) => {
    const gen = ++drawGen.current;
    setRendering(true);
    setRenderError('');
    try {
      const read: DeRender = finished ? await renderDataEaseDashboard(id, range ?? undefined, true) : await renderDataEaseOutline(id, range);
      if (gen !== drawGen.current) return;
      const layout = keep ? keepData(read, pageRef.current) : read;
      setPage(layout);
      if (finished) setCharts(layout.charts ?? []);
      if (finished && !range) setOpened(layout.range ? { from: layout.range.from, to: layout.range.to } : null);
      void Promise.all(layout.blocks.filter(b => b.chart?.pending).map(async b => {
        const meta = b.chart!;
        let data: DeChartData;
        try {
          data = await (finished ? dataEaseChartData(id, meta.viewId, range) : outlineChartData(id, meta.viewId, range));
        } catch (e) {
          data = { viewId: meta.viewId, type: meta.type, title: meta.title, error: words(e) };
        }
        if (gen !== drawGen.current) return;
        setPage(cur => (cur ? { ...cur, blocks: cur.blocks.map(x => (x.chart?.viewId === meta.viewId ? { ...x, chart: { ...data, key: meta.key } } : x)) } : cur));
      })).then(() => { if (gen === drawGen.current) setRendering(false); });
    } catch (e) {
      if (gen !== drawGen.current) return;
      if (isGone(words(e))) setPage(null);
      setRenderError(words(e));
      setRendering(false);
    }
  }, []);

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
    adopt(v);
    await (drawn && v.built ? drawn : draw(id, v.built, range, keep));
    return v;
  }, [adopt, draw]);

  const clear = useCallback(() => {
    drawGen.current++;
    viewRef.current = null;
    setView(null); setCharts([]); setPage(null); setScope(PAGE); setLast(null); setMessages([]); setTab('plan');
    setViewRange(null); setOpened(null); setError(''); setRenderError(''); setRendering(false); setRepick(false); setEditHint(false); setWork(null);
  }, []);

  const open = useCallback(async (id: string) => {
    abort.current?.abort();
    clear();
    setDrawer(false);
    setOpening(true);
    setConversationId(id);
    current.current = id;
    setParams({ c: id }, { replace: true });
    try {
      const s = await dataEaseSession(id);
      if (current.current !== id) return;
      setSession(s);
      if (!s) return;
      const [v, stored] = await Promise.all([dataEaseOutline(id), turns(DATAEASE_AGENT_ID, id).catch(() => [])]);
      if (current.current !== id) return;
      // Chosen but never started, for example before there were outlines.
      const ready = v.built || v.outline ? v : await startDataEaseOutline(id, 'empty');
      if (current.current !== id) return;
      adopt(ready);
      setMessages(restore(stored));
      void draw(id, ready.built, null);
    } catch (e) {
      if (current.current !== id) return;
      setError(words(e));
      // Another project's conversation: start a new one here instead of half-opening it.
      if (words(e).includes('另一个项目')) {
        setSession(null);
        setConversationId(crypto.randomUUID());
        setParams({}, { replace: true });
      }
    } finally {
      setOpening(false);
    }
  }, [adopt, clear, draw, setParams]);

  // Everything on the picker belongs to the project the self-report session is in right now.
  const loader = useRef<AbortController | null>(null);
  const loadProject = useCallback(() => {
    loader.current?.abort();
    const controller = new AbortController();
    loader.current = controller;
    const { signal } = controller;
    const fail = (e: unknown) => { if (!signal.aborted) setError(words(e)); };
    dataEaseStatus(signal).then(s => {
      if (signal.aborted) return;
      setStatus(s);
      if (!s.enabled || !s.allowed) { setOpening(false); return; }
      loadHistory();
      dataEaseDatasets(signal).then(list => { if (!signal.aborted) setDatasets(list); }).catch(fail);
      dataEaseDirectories(signal).then(d => {
        if (signal.aborted) return;
        setDirRequired(d.required); setDirs(d.directories); setDir(cur => cur || (d.last ?? ''));
      }).catch(fail);
    }).catch(e => { if (!signal.aborted) { fail(e); setOpening(false); } });
  }, [loadHistory]);

  const refreshProject = () => {
    setError(''); setChosen([]); setProfiles({}); setHistory([]);
    setDatasets(null); setDirs(null); setDir('');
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

  useEffect(() => { if (tab === 'chat') bottom.current?.scrollIntoView({ block: 'end', behavior: 'smooth' }); }, [messages, tab]);
  useEffect(() => { newest.current?.scrollIntoView({ block: 'nearest' }); }, [drafted]);
  useEffect(() => {
    if (!busy) return;
    const t = window.setInterval(() => setNow(Date.now()), 500);
    return () => window.clearInterval(t);
  }, [busy]);
  useEffect(() => {
    const name = built ? page?.name : outline?.title;
    document.title = name ? `${name} · AI 搭建仪表盘` : 'AI 搭建仪表盘';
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
  useEffect(() => { setCatalogue(false); }, [about]);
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
  back.current = () => { if (editing.current && !busy && built) void reload(conversationId, viewRange).catch(e => setRenderError(words(e))); };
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

  const visible = useMemo(() => {
    const list = datasets ?? [];
    const q = query.trim().toLowerCase();
    const hit = q ? list.filter(d => `${d.path} ${d.name}`.toLowerCase().includes(q)) : list;
    return hit.slice(0, 120);
  }, [datasets, query]);

  /** Starts the check of a dataset and follows it until every question is answered. */
  const check = async (id: string) => {
    setProfiles(prev => ({ ...prev, [id]: 'loading' }));
    try {
      for (let i = 0; i < 30 && alive.current; i++) {
        const p = await dataEaseProfile(id);
        setProfiles(prev => ({ ...prev, [id]: p }));
        if (p.complete) return;
        await new Promise(r => window.setTimeout(r, 2000));
      }
    } catch {
      setProfiles(prev => ({ ...prev, [id]: 'error' }));
    }
  };

  const toggle = (d: DataEaseDataset) => {
    if (chosen.includes(d.id)) { setChosen(prev => prev.filter(x => x !== d.id)); return; }
    setChosen(prev => [...prev, d.id]);
    if (!profiles[d.id] || profiles[d.id] === 'error') void check(d.id);
  };

  const fresh = () => {
    abort.current?.abort();
    clear();
    setConversationId(crypto.randomUUID());
    setParams({}, { replace: true });
    setSession(null); setChosen([]); setWant(''); setDrawer(false);
  };

  const failed = async (e: unknown) => {
    setLast({ ok: [], no: [words(e)] });
    // Someone changed it first: show theirs before going on.
    if (e instanceof DataEaseError && e.status === 409) await reload(conversationId, viewRange).catch(() => undefined);
  };

  /** Words for the assistant. With `fill`, blocks it leaves empty are filled from field types. */
  const ask = async (sentence: string, where: Scope = scope, fill?: { datasetId?: string }) => {
    const text = sentence.trim();
    const before = viewRef.current;
    if (!text || !before) return;
    const id = conversationId;
    const whole = !!fill && !fill.datasetId;
    setError(''); setLast(null); setInput('');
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
        return v.outline?.version ?? null;
      } catch {
        return null;
      }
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
        } else if (event.type === 'tool_result' && event.toolResult && !event.toolResult.startsWith('error')) {
          if (event.toolName === 'de_edit_dashboard') wrote = true;
          if (event.toolName === 'de_edit_dashboard' || OUTLINE_TOOLS.has(event.toolName ?? '')) left = refusals(event.toolResult).length;
          if (OUTLINE_TOOLS.has(event.toolName ?? '')) {
            wrote = true;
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
    patch(m => ({ ...m, live: false }));
    if (problem) setMessages(prev => [...prev, { id: nextId(), role: 'error', text: problem }]);
    try {
      const drawn = await shown;
      if (current.current !== id) return;
      const at = viewRef.current;
      // Nothing but words came after the outline on screen: no need to draw it once more.
      const same = drawn !== null && !at?.built && at?.outline?.version === drawn;
      let v = same ? at : await reload(id, before.built ? viewRange : null, before.built);
      const target = fill?.datasetId;
      const empty = !!v?.outline && !v.built && !v.outline.charts.some(c => !target || c.dataset === target);
      const stopped = controller.signal.aborted && !skipped.current;
      if (fill && empty && !stopped) {
        v = await startDataEaseOutline(id, 'rules', target);
        if (current.current !== id) return;
        adopt(v);
        void draw(id, false, null);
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
        loadHistory();
      }
    }
  };

  /** Binds the chosen datasets; then the assistant drafts everything, or people go block by block. */
  const begin = async (mode: 'auto' | 'step') => {
    if (!chosen.length || busy || (dirRequired && !dir)) return;
    setError('');
    setWork('bind');
    const id = conversationId;
    try {
      const s = await bindDataEaseSession(id, chosen, dir);
      const v = await startDataEaseOutline(id, 'empty');
      if (current.current !== id) return;
      setSession(s);
      adopt(v);
      setRepick(false);
      setTab('plan');
      setLast(null);
      setParams({ c: id }, { replace: true });
      loadHistory();
      setWork(null);
      if (mode === 'auto') {
        const topic = want.trim();
        await ask(topic ? `按这些数据集拟一份大纲。我想看：${topic}` : '按这些数据集拟一份大纲，挑最值得看的图。', PAGE, {});
      } else {
        const first = v.blocks.find(b => !v.outline?.charts.some(c => c.dataset === b.id));
        setScope(first ? { kind: 'dataset', id: first.id } : PAGE);
        void draw(id, false, null);
      }
    } catch (e) {
      setError(words(e));
      setWork(null);
    }
  };

  // Leaving a text box saves it, and the click that left it often is the next change or "make it":
  // changes line up instead of blocking each other.
  const line = useRef<Promise<void>>(Promise.resolve());
  const [settling, setSettling] = useState(false);
  const edit = (change: OutlineEdit) => {
    if (busy && work !== 'edit') return;
    setWork('edit');
    line.current = line.current.then(() => apply(change));
  };
  const apply = async (change: OutlineEdit) => {
    const at = viewRef.current;
    if (!at || current.current !== conversationId) return;
    setWork('edit');
    setStarted(Date.now()); setNow(Date.now());
    try {
      if (at.built) {
        setLast(editedResult(await editDataEaseDashboard(conversationId, change)));
        await reload(conversationId, viewRange, true);
      } else {
        const v = await editDataEaseOutline(conversationId, at.outline!.version, change);
        adopt(v);
        setLast({ ok: v.changed, no: v.refused });
        // A new default period is what people want to see now.
        const range = change.dateFilter || change.dateFilterOn !== undefined ? null : viewRange;
        setViewRange(range);
        void draw(conversationId, false, range);
      }
    } catch (e) {
      await failed(e);
    } finally {
      setWork(null);
      setTurn(n => n + 1);
    }
  };

  const undo = async () => {
    if (busy) return;
    setWork('undo');
    setStarted(Date.now()); setNow(Date.now());
    try {
      if (built) {
        setSession(await undoDataEaseDashboard(conversationId));
        await reload(conversationId, viewRange, true);
        setLast({ ok: ['已撤销上一步，恢复后的版本已重新发布'], no: [] });
      } else {
        const v = await undoDataEaseOutline(conversationId, outline!.version);
        adopt(v);
        setLast({ ok: v.changed, no: [] });
        void draw(conversationId, false, viewRange);
      }
    } catch (e) {
      await failed(e);
    } finally {
      setWork(null);
    }
  };

  const build = async () => {
    if (busy && work !== 'edit' || settling) return;
    setSettling(true);
    await line.current;
    setSettling(false);
    const ready = viewRef.current?.outline;
    if (!ready?.charts.length || viewRef.current?.built) return;
    setWork('build');
    setStarted(Date.now()); setNow(Date.now());
    try {
      const made = await buildDataEaseDashboard(conversationId, ready.version);
      setScope(PAGE);
      setViewRange(null);
      await reload(conversationId, null);
      setLast({ ok: [`「${made.dashboardName}」已生成并发布到自助报表。之后每次修改都会立即发布，可以撤销`], no: made.problems });
      setMessages(prev => [...prev, { id: nextId(), role: 'note', text: '仪表盘已生成并发布。' }]);
      loadHistory();
    } catch (e) {
      await failed(e);
    } finally {
      setWork(null);
    }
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
  const send = (e?: FormEvent) => { e?.preventDefault(); if (!busy && !fillIn(input)) void ask(input); };
  /** A sentence from the list: done at once, or put into the box to be completed. */
  const pick = (a: DataEaseAsk) => {
    setCatalogue(false);
    if (a.why || busy) return;
    if (a.edit) { edit(a.edit); return; }
    setInput(a.say);
    fillIn(a.say);
  };
  const closeCatalogue = useCallback(() => { setCatalogue(false); composer.current?.focus(); }, []);
  const type = (text: string) => {
    // "、" is what the same key gives with a Chinese input method.
    if (!input && (text === '/' || text === '、')) { setCatalogue(true); return; }
    setInput(text);
  };
  const onKey = (e: KeyboardEvent<HTMLTextAreaElement>) => {
    if (e.key === 'Enter' && !e.shiftKey && !e.nativeEvent.isComposing) { e.preventDefault(); send(); }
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
  const doing = drafted.length && phase === 'write' ? `已写好 ${drafted.length} 张图` : null;
  const name = built ? page?.name || session?.dashboardName || '' : outline?.title ?? '';
  const seen = pageState(Object.values(states));
  const root = session?.dashboardId && status?.editorRoot ? status.editorRoot : null;
  const live = messages.find(m => m.live);
  const scopeItem = scope.kind === 'chart' ? items.find(i => i.id === scope.id) : null;
  const scopeBlock = scope.kind === 'dataset' ? view?.blocks.find(b => b.id === scope.id) : null;
  const canUndo = built ? !!page?.undoable : outline?.undoTo != null;
  // Right after a change its result stands above: fewer sentences, as what to do next.
  const followUp = tab === 'plan' && !!last;
  const chips = (mine?.recommended ?? []).slice(0, followUp ? 2 : 3);
  // Only what this chart can really have, and nothing the buttons above already say.
  const fits = (mine?.all ?? []).filter(a => a.edit && !a.why && !chips.some(c => c.say === a.say)).slice(0, 2).map(a => a.say);
  const placeholder = scopeItem ? `说说「${scopeItem.title}」怎么改${fits.length ? `，如：${fits.join('、')}` : ''}`
    : scopeBlock ? `想从「${scopeBlock.name}」看什么，如：${scopeBlock.suggestions[0]?.title ?? '各类别的排行'}`
      : built ? '说说整个页面怎么改，如：默认看近 7 天' : '说说整个页面怎么改，如：默认看近 7 天、精简到 8 张图';

  const aboutText = scopeItem ? `图：${scopeItem.title}` : scopeBlock ? `数据集：${scopeBlock.name}` : '整个页面';

  const picker = (
    <main className="des-pick">
      <div className="des-pick-hero">
        <h1>{repick ? '加减数据集' : '选择要分析的数据'}</h1>
        <p>{repick ? '留下的数据集，已经做好的图不会变；去掉的数据集，它的图会一起去掉。' : '选一个或多个数据集，先看一份用真实数据画的大纲，改到满意再生成仪表盘。'}</p>
        <label className="des-search">
          <Icon name="search" />
          <input value={query} onChange={e => setQuery(e.target.value)} placeholder={datasets ? `在 ${datasets.length} 个数据集中搜索名称或目录` : '正在读取数据集…'} aria-label="搜索数据集" autoFocus />
        </label>
        {error && !chosen.length && <div className="des-banner des-pick-banner" role="alert">{error}</div>}
      </div>
      {status?.selfReport && !repick && (
        <div className="des-project">
          <span>当前项目</span><b title={project}>{project || '自助报表未返回'}</b>
          <button type="button" className="des-btn des-btn-ghost des-btn-sm" onClick={refreshProject} disabled={busy}>刷新</button>
          <small>数据集、保存目录和最近的仪表盘都来自这个项目；在自助报表右上角切换项目后，点“刷新”。</small>
        </div>
      )}
      {history.length > 0 && !query && !repick && (
        <section className="des-recent">
          <h2>继续最近的仪表盘</h2>
          <div className="des-recent-row">
            {history.slice(0, 4).map(c => (
              <button key={c.conversationId} type="button" className="des-recent-card" onClick={() => void open(c.conversationId)}>
                <span className="des-recent-icon"><Icon name="grid" size={14} /></span>
                <span className="des-recent-text"><b>{!c.dashboardId && <em className="des-lib-draft">草稿</em>}{dataEaseConversationName(c)}</b><small>{c.datasets.map(d => d.name).join('、')} · {when(c.updatedAt)}</small></span>
              </button>
            ))}
          </div>
        </section>
      )}
      <section className="des-pick-list">
        <h2>数据集{query ? `（${visible.length}）` : ''}</h2>
        {datasets === null ? (
          <div className="des-pick-grid">{Array.from({ length: 12 }, (_, i) => <div key={i} className="des-ds is-ghost" />)}</div>
        ) : datasets.length === 0 ? (
          <div className="des-muted des-pad">{status?.selfReport
            ? `${project ? `当前项目「${project}」` : '自助报表当前项目'}里没有你可用的数据集。如果之前能看到，请在自助报表右上角切回原来的项目，再点上方“刷新”。`
            : '没有可用的数据集。'}</div>
        ) : visible.length === 0 ? (
          <div className="des-muted des-pad">没有匹配“{query}”的数据集。</div>
        ) : (
          <div className="des-pick-grid" role="group" aria-label="数据集">
            {visible.map(d => {
              const on = chosen.includes(d.id);
              const p = profiles[d.id];
              const text = typeof p === 'object' ? profileText(p) : null;
              return (
                <button key={d.id} type="button" className={`des-ds ${on ? 'is-on' : ''}`} aria-pressed={on} onClick={() => toggle(d)} title={d.path ? `${d.path} / ${d.name}` : d.name}>
                  <span className="des-ds-icon"><Icon name="table" size={16} /></span>
                  <span className="des-ds-name">{d.name}</span>
                  {d.path && <span className="des-ds-path">{d.path}</span>}
                  <span className={`des-ds-meta is-${text?.tone ?? 'plain'}`} title={typeof p === 'object' ? p.reason ?? undefined : undefined}>
                    {text ? text.text : p === 'loading' ? '正在查看数据…' : p === 'error' ? '暂时读不到，仍可选用' : ''}
                  </span>
                  {on && <span className="des-ds-check"><Icon name="check" size={12} /></span>}
                </button>
              );
            })}
          </div>
        )}
        {datasets && datasets.length > visible.length && !query && <div className="des-muted des-pad">共 {datasets.length} 个，这里显示前 {visible.length} 个，可搜索查找。</div>}
      </section>
      <div className={`des-tray ${chosen.length || repick ? 'is-up' : ''}`}>
        <div className="des-tray-chips">
          {chosen.map(id => {
            const d = datasets?.find(x => x.id === id) ?? bound?.find(x => x.id === id);
            return <span key={id} className="des-chip">{d?.name ?? id}<button type="button" aria-label="移除" onClick={() => setChosen(prev => prev.filter(x => x !== id))}><Icon name="close" size={12} /></button></span>;
          })}
          <span className="des-muted">已选 {chosen.length} 个</span>
          {error && <span className="des-error-inline" role="alert">{error}</span>}
        </div>
        {repick ? <>
          <button type="button" className="des-btn des-btn-lg" disabled={busy} onClick={() => { setRepick(false); setError(''); }}>取消</button>
          <button type="button" className="des-btn des-btn-primary des-btn-lg" disabled={!chosen.length || busy} onClick={() => void begin('step')}>{busy ? '正在更新…' : '完成'}</button>
        </> : <>
          <input className="des-want" value={want} onChange={e => setWant(e.target.value)} maxLength={200} placeholder="想看什么（可以不填），如：平台用得怎么样，哪些模块最热门" aria-label="想看什么" />
          {dirRequired && (
            <label className="des-dir" title={dirs?.find(d => d.id === dir)?.path ?? ''}>
              <span>保存到</span>
              <select value={dir} onChange={e => setDir(e.target.value)} aria-label="保存到自助报表的目录">
                <option value="">{dirs === null ? '读取目录中…' : '选择自助报表目录'}</option>
                {dirs?.map(d => <option key={d.id} value={d.id}>{d.path}</option>)}
              </select>
            </label>
          )}
          <button type="button" className="des-btn des-btn-lg" disabled={!chosen.length || busy || (dirRequired && !dir)} onClick={() => void begin('step')}>逐个数据集来做</button>
          <button type="button" className="des-btn des-btn-primary des-btn-lg" disabled={!chosen.length || busy || (dirRequired && !dir)} onClick={() => void begin('auto')}><Icon name="spark" />{busy ? '正在准备…' : '一键生成大纲'}</button>
        </>}
      </div>
    </main>
  );

  return (
    <div className="des-app">
      <header className="des-top">
        <a className="des-back" href={libraryHref} title="返回我的仪表盘"><Icon name="back" /></a>
        <div className="des-logo"><Icon name="spark" size={14} /></div>
        <div className="des-top-name">
          <strong title={name}>{name || '新建仪表盘'}</strong>
          <span>{gone ? '已在自助报表中删除' : built ? '已保存并发布到自助报表' : bound ? '大纲自动保存，仪表盘还没生成' : 'AI 搭建仪表盘'}</span>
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

      {opening ? (
        <div className="des-center"><div className="des-spinner" /><span>正在打开，要先读取各数据集的字段…</span></div>
      ) : picking ? picker : !view ? (
        <div className="des-center"><span>{error || '没有读到这个对话的大纲'}</span><button type="button" className="des-btn" onClick={() => void open(conversationId)}>重试</button></div>
      ) : (
        <div className="des-work">
          <aside className="des-chat">
            <div className="des-tabs" role="tablist">
              <button type="button" role="tab" aria-selected={tab === 'plan'} onClick={() => setTab('plan')}>{built ? '图表' : '大纲'}</button>
              <button type="button" role="tab" aria-selected={tab === 'chat'} onClick={() => setTab('chat')}>对话</button>
            </div>
            {tab === 'plan' ? (
              <div className="des-plan-scroll">
                <OutlinePanel view={view} items={items} built={built} title={name} range={built ? opened : null} look={built ? { theme: page?.theme ?? null, layout: page?.layout ?? null } : null} states={states} scope={scope} aids={mine?.aids ?? null} cells={mine?.cells ?? null} turn={turn} busy={busy && work !== 'edit' || gone}
                  onScope={talkAbout} onEdit={edit}
                  onFill={id => void ask('给这个数据集配一组图，挑最值得看的。', { kind: 'dataset', id }, { datasetId: id })}
                  onDatasets={() => { setChosen(bound!.map(d => d.id)); bound!.forEach(d => { if (!profiles[d.id]) void check(d.id); }); setRepick(true); }} />
              </div>
            ) : (
              <div className="des-chat-scroll">
                {!messages.length && <p className="des-muted">还没有对话。在下面说要怎么改，左上角可以选说的是哪一块。</p>}
                {messages.map(m => {
                  if (m.role === 'user') return <div key={m.id} className="des-msg is-user"><div className="des-bubble">{m.scope && <span className="des-scope">{m.scope}</span>}{m.text}</div></div>;
                  if (m.role === 'note') return <div key={m.id} className="des-note" role="status"><Icon name="check" size={12} />{m.text}</div>;
                  if (m.role === 'error') return <div key={m.id} className="des-msg-error" role="alert">{m.text}</div>;
                  if (!m.text && !m.steps?.length && !m.live) return null;
                  return (
                    <div key={m.id} className="des-msg is-assistant">
                      <span className="des-avatar"><Icon name="spark" size={14} /></span>
                      <div className="des-bubble">
                        {!!m.steps?.length && (
                          <ul className="des-tools">
                            {m.steps.map((s, i) => <li key={i} className={m.live && i === m.steps!.length - 1 ? 'is-live' : ''}><Icon name={m.live && i === m.steps!.length - 1 ? 'spark' : 'check'} size={12} />{s}</li>)}
                          </ul>
                        )}
                        {m.text ? <Markdown>{m.text}</Markdown> : m.live ? <span className="des-typing"><i /><i /><i /></span> : null}
                      </div>
                    </div>
                  );
                })}
                <div ref={bottom} />
              </div>
            )}
            {tab === 'plan' && (work === 'chat' ? <div className="des-last is-live" role="status"><span className="des-dot" />{doing ?? live?.steps?.[live.steps.length - 1] ?? '正在想'}… {elapsed}s</div>
              : last && <LastResult last={last} onUndo={canUndo && !busy ? () => void undo() : undefined} />)}
            {catalogue && <AskCatalogue about={aboutText} asks={mine?.all ?? null} busy={busy} onPick={pick} onClose={closeCatalogue} />}
            {chips.length > 0 && !gone && (
              <div className="des-asks" aria-label="可以这样说">
                {followUp && <span>接着可以</span>}
                {chips.map(a => <button key={a.say} type="button" className={a.edit ? '' : 'is-fill'} disabled={busy} title={a.edit ? '点一下直接改，可以撤销' : '填好空位再发送'} onClick={() => pick(a)}><Say text={a.say} /></button>)}
              </div>
            )}
            <form className="des-composer" onSubmit={send}>
              <div className="des-talk">对
                <select value={scopeKey(scope)} onChange={e => setScope(scopeOf(e.target.value))} disabled={busy} aria-label="这句话说的是哪一块">
                  <option value="">整个页面</option>
                  {view.blocks.map(b => <option key={b.id} value={`dataset:${b.id}`}>数据集：{b.name}</option>)}
                  {scopeItem && <option value={scopeKey(scope)}>只改：{scopeItem.title}</option>}
                </select>说
              </div>
              <textarea ref={composer} value={input} onChange={e => type(e.target.value)} onKeyDown={onKey} rows={2} placeholder={placeholder} aria-label="对话输入" disabled={gone} />
              <div className="des-composer-bar">
                <button type="button" className="des-link" disabled={gone} aria-expanded={catalogue} onMouseDown={e => e.stopPropagation()} onClick={() => setCatalogue(v => !v)}><Icon name="bulb" size={13} />能怎么说</button>
                <span className="des-hint">按 / 查看全部说法，Enter 发送</span>
                {work === 'chat' || work === 'draft'
                  ? <button type="button" className="des-send is-stop" onClick={() => abort.current?.abort()} aria-label="停止"><i /></button>
                  : <button type="submit" className="des-send" disabled={!input.trim() || busy} aria-label="发送"><Icon name="send" /></button>}
              </div>
            </form>
          </aside>

          <section className="des-stage">
            <div className="des-stage-bar">
              <span className={`des-pill ${built ? 'is-ok' : 'is-preview'}`}>{built ? '已发布，每次修改立即生效' : '预览：真实数据，还没写入自助报表'}</span>
              {work !== 'draft' && !gone && <span className={`des-pill is-${seen.tone}`}>{seen.text}</span>}
              <span className="des-push" />
              <button type="button" className="des-btn des-btn-ghost" onClick={() => void undo()} disabled={busy || gone || !canUndo}
                title={!canUndo ? '还没有可撤销的修改' : built && page?.undoLabel ? `撤销：${page.undoLabel}` : '恢复到上一步'}><Icon name="undo" />撤销</button>
              {built ? root && !gone && <>
                <a className="des-btn des-btn-ghost" href={dataEaseViewUrl(root, session!.dashboardId!)} target="_blank" rel="noreferrer"><Icon name="eye" />查看页</a>
                <div className="des-menu-wrap">
                  <button type="button" className="des-btn" disabled={busy} aria-expanded={editHint} onClick={() => setEditHint(v => !v)}><Icon name="edit" />在自助报表中编辑</button>
                  {editHint && (
                    <div className="des-edit-hint" role="dialog" aria-label="在自助报表中编辑">
                      <p>编辑器会在新标签页打开。改完先在那边保存发布，再关闭那个标签页，就回到这里；本页会自动刷新。</p>
                      <div>
                        <button type="button" className="des-btn des-btn-sm" onClick={() => setEditHint(false)}>取消</button>
                        <a className="des-btn des-btn-primary des-btn-sm" href={dataEaseEditUrl(root, session!.dashboardId!)} target="_blank" rel="noreferrer" onClick={() => { editing.current = true; setEditHint(false); }}>打开编辑器</a>
                      </div>
                    </div>
                  )}
                </div>
              </> : !built && <button type="button" className="des-btn des-btn-primary" disabled={busy && work !== 'edit' || settling || !outline?.charts.length} onClick={() => void build()}>{work === 'build' ? `正在生成… ${elapsed}s` : settling ? '正在保存修改…' : '生成仪表盘'}</button>}
            </div>
            {work === 'draft' ? (
              <div className="des-progress-wrap">
                <div className="des-progress-card">
                  <div className="des-progress-head"><strong>正在拟大纲</strong><span>{elapsed}s</span></div>
                  <ol className="des-phases">
                    {PHASES.map((p, i) => (
                      <li key={p.key} className={i < phaseAt ? 'is-done' : i === phaseAt ? 'is-active' : ''}>
                        <i>{i < phaseAt ? <Icon name="check" size={12} /> : i === phaseAt ? <span className="des-dot" /> : null}</i>
                        <div><b>{p.label}</b><span>{p.key === 'write' && doing ? doing : p.detail}</span></div>
                      </li>
                    ))}
                  </ol>
                  {drafted.length > 0 && (
                    <ul className="des-drafted" aria-label="已写好的图">
                      {drafted.map((c, i) => (
                        <li key={i} ref={i === drafted.length - 1 ? newest : undefined}>
                          <Icon name={(chartIcon(c.type) ?? 'grid') as DesIconName} size={14} /><b title={c.title}>{c.title}</b>
                          {view.blocks.length > 1 && <small title={c.dataset}>{view.blocks.find(b => b.id === c.dataset)?.name ?? c.dataset}</small>}
                        </li>
                      ))}
                    </ul>
                  )}
                  {phase !== 'preview' && <button type="button" className="des-btn des-btn-sm" onClick={() => { skipped.current = true; abort.current?.abort(); }}>不等了，按字段类型生成</button>}
                </div>
                <DeCanvasSkeleton />
              </div>
            ) : gone ? (
              <div className="des-center">
                <span>这个仪表盘已在自助报表中删除。</span>
                <button type="button" className="des-btn des-btn-primary" disabled={busy} onClick={() => void again()}>回到大纲，重新生成</button>
              </div>
            ) : page ? (
              <div className="des-board">
                {(busy || rendering) && <div className="des-bar" />}
                {built && (work === 'edit' || work === 'undo' || work === 'chat') && (
                  <div className="des-status-pill"><span className="des-dot" />{work === 'undo' ? '正在恢复上一版并重新发布' : '正在修改并发布'}… {elapsed}s</div>
                )}
                {renderError && <div className="des-banner">{renderError} <button type="button" onClick={() => void draw(conversationId, built, viewRange)}>重试</button></div>}
                <div className="des-board-scroll">
                  {page.blocks.length ? <>
                    <DeCanvas page={page} loading={busy} selected={scope.kind === 'chart' ? scope.id : null}
                      onSelect={busy ? undefined : c => setScope(c ? { kind: 'chart', id: c.viewId } : PAGE)} onRange={changeRange}
                      onUnbound={busy ? undefined : (id, right) => edit({ update: [{ id, [right ? 'axisRight' : 'axis']: {} }] })}
                      note={built ? undefined : '只改变这里的预览范围；默认时间在左边大纲里改。'} />
                    <div className="des-board-foot">图表数据由自助报表按当前时间范围实时查询；点一张图可以只改它。</div>
                  </> : <div className="des-ghost">还没有图。在左边选一个数据集，说想看什么，或点一个推荐的图。</div>}
                </div>
              </div>
            ) : (
              <div className="des-center">
                {renderError ? <><span>{renderError}</span><button type="button" className="des-btn" onClick={() => void draw(conversationId, built, viewRange)}>重试</button></>
                  : <><div className="des-spinner" /><span>{built ? '正在读取仪表盘…' : '正在准备预览…'}</span></>}
              </div>
            )}
          </section>
        </div>
      )}
    </div>
  );
}
