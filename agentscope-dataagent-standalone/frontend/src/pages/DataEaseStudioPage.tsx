import { FormEvent, KeyboardEvent, useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { useHref, useSearchParams } from 'react-router-dom';
import Markdown from '../components/Markdown';
import DeCanvas, { DeCanvasSkeleton, PickedChart } from '../components/dataease/DeCanvas';
import { stream } from '../api/chat';
import { turns } from '../api/sessions';
import {
  DATAEASE_AGENT_ID, DATAEASE_MAX_DATASETS, DataEaseConversation, DeChartData, dataEaseChartData, DataEaseDataset, DataEaseDatasetSummary,
  DataEaseSession, DataEaseStatus, DeRender, bindDataEaseSession, dataEaseConversations, dataEaseDatasetSummary,
  dataEaseDatasets, dataEaseDirectories, DataEaseDirectory, dataEaseSession, dataEaseStatus, dataEaseViewUrl, renderDataEaseDashboard, undoDataEaseDashboard,
} from '../api/dataease';
import { CHART_ONLY, INSTRUCTIONS, replay, scoped, selfReportProjectName, starterQuestions, unscoped } from '../utils/dataeaseAssist';
import './DataEaseStudio.css';

type Msg = { id: string; role: 'user' | 'assistant' | 'note' | 'error'; text: string; steps?: string[]; live?: boolean };
type Summaries = Record<string, DataEaseDatasetSummary | 'loading' | 'error'>;

const TOOL_NAMES: Record<string, string> = {
  de_dataset_fields: '读取字段与样例',
  de_current_dashboard: '读取当前仪表盘',
  de_save_dashboard: '保存并发布仪表盘',
};
const STEPS = ['选择数据', '理解数据', '生成仪表盘', '对话调整'];
const PHASES = [
  { key: 'read', label: '读懂数据', detail: '读取字段、样例和已有看板的口径' },
  { key: 'design', label: '设计页面', detail: '挑选指标、图表类型与布局' },
  { key: 'save', label: '保存并发布', detail: '写入自助报表，之后可在仪表盘配置中继续编辑' },
  { key: 'render', label: '读取数据', detail: '按默认时间范围查询每个图表' },
] as const;
type Phase = typeof PHASES[number]['key'] | 'done';

let seq = 0;
const nextId = () => `m${Date.now().toString(36)}${(seq++).toString(36)}`;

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
    if (line.role === 'user') out.push({ id: nextId(), role: 'user', text: line.text });
    else if (line.role === 'tool') {
      if (last?.role === 'assistant' && !last.text) last.steps = [...(last.steps ?? []), line.text];
      else out.push({ id: nextId(), role: 'assistant', text: '', steps: [line.text] });
    } else if (last?.role === 'assistant' && !last.text) last.text = line.text;
    else out.push({ id: nextId(), role: 'assistant', text: line.text });
  }
  return out;
}

function Icon({ name, size = 16 }: { name: 'back' | 'history' | 'plus' | 'undo' | 'eye' | 'edit' | 'search' | 'check' | 'table' | 'send' | 'spark' | 'close' | 'trend' | 'rank' | 'pie' | 'grid'; size?: number }) {
  const d: Record<string, string> = {
    back: 'M15 18l-6-6 6-6', history: 'M3 12a9 9 0 1 0 3-6.7M3 4v5h5M12 7v5l3 2', plus: 'M12 5v14M5 12h14', undo: 'M9 14L4 9l5-5M4 9h11a5 5 0 0 1 0 10h-3',
    eye: 'M2 12s4-7 10-7 10 7 10 7-4 7-10 7S2 12 2 12zM12 15a3 3 0 1 0 0-6 3 3 0 0 0 0 6z', edit: 'M12 20h9M16.5 3.5a2.1 2.1 0 0 1 3 3L7 19l-4 1 1-4z',
    search: 'M11 19a8 8 0 1 0 0-16 8 8 0 0 0 0 16zM21 21l-4.3-4.3', check: 'M20 6L9 17l-5-5', table: 'M3 5h18v14H3zM3 10h18M9 10v9',
    send: 'M5 12h14M13 6l6 6-6 6', spark: 'M12 3l1.8 5.4L19 10l-5.2 1.6L12 17l-1.8-5.4L5 10l5.2-1.6z', close: 'M6 6l12 12M18 6L6 18',
    trend: 'M3 17l6-6 4 4 8-8M15 7h6v6', rank: 'M4 6h10M4 12h16M4 18h7', pie: 'M12 3v9h9A9 9 0 1 1 12 3z', grid: 'M4 4h7v7H4zM13 4h7v7h-7zM4 13h7v7H4zM13 13h7v7h-7z',
  };
  return <svg width={size} height={size} viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true"><path d={d[name]} /></svg>;
}

function starterIcon(q: string): 'trend' | 'rank' | 'pie' | 'grid' {
  if (q.includes('走势') || q.includes('趋势')) return 'trend';
  if (q.includes('排行')) return 'rank';
  if (q.includes('占比') || q.includes('对比')) return 'pie';
  return 'grid';
}

function projectName(projectId?: string) {
  try {
    return selfReportProjectName(projectId, Object.entries(localStorage) as [string, string][]);
  } catch {
    return projectId ? `项目 ${projectId}` : '';
  }
}

/** Full-screen workspace: pick datasets, let the assistant build a DataEase dashboard, refine it by chat. */
export default function DataEaseStudioPage() {
  const [params, setParams] = useSearchParams();
  const libraryHref = useHref('/dataease-dashboards');
  const [status, setStatus] = useState<DataEaseStatus | null>(null);
  const [datasets, setDatasets] = useState<DataEaseDataset[] | null>(null);
  // Where the first save files the dashboard: a directory of the current self-report project.
  const [dirs, setDirs] = useState<DataEaseDirectory[] | null>(null);
  const [dirRequired, setDirRequired] = useState(false);
  const [dir, setDir] = useState('');
  const [chosen, setChosen] = useState<string[]>([]);
  const [summaries, setSummaries] = useState<Summaries>({});
  const [query, setQuery] = useState('');
  const [conversationId, setConversationId] = useState(() => params.get('c') || crypto.randomUUID());
  const [session, setSession] = useState<DataEaseSession | null>(null);
  const [facts, setFacts] = useState<DataEaseDatasetSummary[]>([]);
  const [history, setHistory] = useState<DataEaseConversation[]>([]);
  const [drawer, setDrawer] = useState(false);
  const [messages, setMessages] = useState<Msg[]>([]);
  const [input, setInput] = useState('');
  const [busy, setBusy] = useState(false);
  const [phase, setPhase] = useState<Phase>('done');
  const [started, setStarted] = useState(0);
  const [undoing, setUndoing] = useState(false);
  const [now, setNow] = useState(Date.now());
  const [error, setError] = useState('');
  const [page, setPage] = useState<DeRender | null>(null);
  const [rendering, setRendering] = useState(false);
  const [renderError, setRenderError] = useState('');
  const [viewRange, setViewRange] = useState<{ from: string; to: string } | null>(null);
  const [picked, setPicked] = useState<PickedChart | null>(null);
  const [menu, setMenu] = useState(false);
  const [opening, setOpening] = useState(!!params.get('c'));
  const abort = useRef<AbortController | null>(null);
  const bottom = useRef<HTMLDivElement | null>(null);
  const composer = useRef<HTMLTextAreaElement | null>(null);

  const bound = session?.datasets?.length ? session.datasets : null;
  const hasDashboard = Boolean(session?.dashboardId);
  const gone = renderError.includes('已在自助报表中删除');
  const asked = messages.filter(m => m.role === 'user').length;
  const step = !bound ? 0 : !hasDashboard ? (busy ? 2 : 1) : asked > 1 ? 3 : 2;

  const loadHistory = useCallback(() => { dataEaseConversations().then(setHistory).catch(() => undefined); }, []);

  const loadFacts = useCallback(async (s: DataEaseSession) => {
    const list = await Promise.all(s.datasets.map(d => dataEaseDatasetSummary(d.id).catch(() => null)));
    setFacts(list.filter((x): x is DataEaseDatasetSummary => !!x));
  }, []);

  // Layout first, then every chart on its own: charts appear as DataEase answers each one.
  const drawGen = useRef(0);
  const pageRef = useRef<DeRender | null>(null);
  pageRef.current = page;
  const draw = useCallback(async (id: string, range: { from: string; to: string } | null, keepLayout = false) => {
    const gen = ++drawGen.current;
    setRendering(true);
    setRenderError('');
    try {
      const current = pageRef.current;
      const layout: DeRender = keepLayout && current
        ? {
          ...current,
          range: current.range && range ? { ...current.range, from: range.from, to: range.to, label: (range as { label?: string }).label ?? '自定义范围' } : current.range,
          blocks: current.blocks.map(b => (b.chart ? { ...b, chart: { viewId: b.chart.viewId, type: b.chart.type, title: b.chart.title, colors: b.chart.colors, pending: true } } : b)),
        }
        : await renderDataEaseDashboard(id, range ?? undefined, true);
      if (gen !== drawGen.current) return;
      setPage(layout);
      setPicked(cur => (cur && layout.blocks.some(b => b.chart?.viewId === cur.viewId) ? cur : null));
      await Promise.all(layout.blocks.filter(b => b.chart).map(async b => {
        const meta = b.chart!;
        let data: DeChartData;
        try {
          data = await dataEaseChartData(id, meta.viewId, range);
        } catch (e) {
          data = { viewId: meta.viewId, type: meta.type, title: meta.title, error: String((e as Error).message) };
        }
        if (gen !== drawGen.current) return;
        setPage(cur => (cur ? { ...cur, blocks: cur.blocks.map(x => (x.chart?.viewId === meta.viewId ? { ...x, chart: data } : x)) } : cur));
      }));
    } catch (e) {
      if (gen !== drawGen.current) return;
      const msg = String((e as Error).message);
      if (msg.includes('已在自助报表中删除')) setPage(null);
      setRenderError(msg);
    } finally {
      if (gen === drawGen.current) setRendering(false);
    }
  }, []);

  const open = useCallback(async (id: string) => {
    abort.current?.abort();
    setDrawer(false);
    setError('');
    setOpening(true);
    setConversationId(id);
    setParams({ c: id }, { replace: true });
    setPicked(null);
    setPage(null);
    setViewRange(null);
    setMessages([]);
    // The layout is read alongside the conversation: DataEase's findById is the slow step.
    void draw(id, null);
    try {
      const [s, stored] = await Promise.all([dataEaseSession(id), turns(DATAEASE_AGENT_ID, id).catch(() => [])]);
      setSession(s);
      if (!s?.dashboardId) {
        drawGen.current++;
        setPage(null);
        setRenderError('');
        setRendering(false);
      }
      if (s) {
        void loadFacts(s);
        setMessages(restore(stored));
      }
    } catch (e) {
      const message = String((e as Error).message);
      setError(message);
      if (message.includes('另一个项目')) {
        // Another project's conversation: start a new one here instead of half-opening it.
        drawGen.current++;
        setPage(null); setRenderError(''); setRendering(false);
        setConversationId(crypto.randomUUID());
        setParams({}, { replace: true });
      }
    } finally {
      setOpening(false);
    }
  }, [draw, loadFacts, setParams]);

  // Everything on the picker belongs to the project the self-report session is in right now.
  const loader = useRef<AbortController | null>(null);
  const loadProject = useCallback(() => {
    loader.current?.abort();
    const controller = new AbortController();
    loader.current = controller;
    const { signal } = controller;
    const fail = (e: unknown) => { if (!signal.aborted) setError(String((e as Error).message)); };
    dataEaseStatus(signal).then(s => {
      if (signal.aborted) return;
      setStatus(s);
      if (!s.enabled || !s.allowed) { setOpening(false); return; }
      loadHistory();
      dataEaseDatasets(signal).then(list => { if (!signal.aborted) setDatasets(list); }).catch(fail);
      dataEaseDirectories(signal).then(d => {
        if (signal.aborted) return;
        setDirRequired(d.required); setDirs(d.directories); setDir(d.last ?? '');
      }).catch(fail);
    }).catch(e => { if (!signal.aborted) { fail(e); setOpening(false); } });
  }, [loadHistory]);

  const refreshProject = () => {
    setError(''); setChosen([]); setSummaries({}); setHistory([]);
    setDatasets(null); setDirs(null); setDir('');
    loadProject();
  };

  useEffect(() => {
    const c = params.get('c');
    if (c) void open(c);
    loadProject();
    return () => loader.current?.abort();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  useEffect(() => { bottom.current?.scrollIntoView({ block: 'end', behavior: 'smooth' }); }, [messages]);
  useEffect(() => {
    if (!busy) return;
    const t = window.setInterval(() => setNow(Date.now()), 500);
    return () => window.clearInterval(t);
  }, [busy]);
  useEffect(() => {
    document.title = page?.name ? `${page.name} · AI 搭建仪表盘` : 'AI 搭建仪表盘';
  }, [page?.name]);

  const visible = useMemo(() => {
    const list = datasets ?? [];
    const q = query.trim().toLowerCase();
    const hit = q ? list.filter(d => `${d.path} ${d.name}`.toLowerCase().includes(q)) : list;
    return hit.slice(0, 120);
  }, [datasets, query]);

  const starters = useMemo(() => starterQuestions(facts.map(f => ({ name: f.name, dimensions: f.dimensions, measures: f.measures, dateFields: f.dateFields }))), [facts]);
  const viewUrl = session?.dashboardId && status?.editorRoot ? dataEaseViewUrl(status.editorRoot, session.dashboardId) : null;

  const toggle = (d: DataEaseDataset) => {
    if (chosen.includes(d.id)) { setChosen(prev => prev.filter(x => x !== d.id)); return; }
    if (chosen.length >= DATAEASE_MAX_DATASETS) return;
    setChosen(prev => [...prev, d.id]);
    if (!summaries[d.id] || summaries[d.id] === 'error') {
      setSummaries(prev => ({ ...prev, [d.id]: 'loading' }));
      dataEaseDatasetSummary(d.id)
        .then(s => setSummaries(prev => ({ ...prev, [d.id]: s })))
        .catch(() => setSummaries(prev => ({ ...prev, [d.id]: 'error' })));
    }
  };

  const fresh = () => {
    abort.current?.abort();
    setConversationId(crypto.randomUUID());
    setParams({}, { replace: true });
    setSession(null); setFacts([]); setChosen([]); setMessages([]); setPage(null); setPicked(null);
    setViewRange(null); setError(''); setRenderError(''); setDrawer(false); setBusy(false); setPhase('done');
  };

  const begin = async () => {
    if (!chosen.length || busy || (dirRequired && !dir)) return;
    setError('');
    setBusy(true);
    try {
      const s = await bindDataEaseSession(conversationId, chosen, dir);
      setSession(s);
      setParams({ c: conversationId }, { replace: true });
      const known = chosen.map(id => summaries[id]).filter((x): x is DataEaseDatasetSummary => typeof x === 'object');
      if (known.length === chosen.length) setFacts(known); else void loadFacts(s);
      setMessages([{ id: nextId(), role: 'assistant', text: '' }]);
      loadHistory();
    } catch (e) {
      setError(String((e as Error).message));
    } finally {
      setBusy(false);
    }
  };

  const ask = async (words: string, target: PickedChart | null = picked) => {
    const text = words.trim();
    if (!text || busy || !bound) return;
    const message = scoped(text, target?.title);
    setError('');
    setInput('');
    setMenu(false);
    setBusy(true);
    setStarted(Date.now());
    setPhase(hasDashboard ? 'design' : 'read');
    const replyId = nextId();
    setMessages(prev => [...prev.filter(m => !(m.role === 'assistant' && !m.text && !m.steps?.length)),
      { id: nextId(), role: 'user', text: message }, { id: replyId, role: 'assistant', text: '', steps: [], live: true }]);
    const patch = (f: (m: Msg) => Msg) => setMessages(prev => prev.map(m => (m.id === replyId ? f(m) : m)));
    const controller = new AbortController();
    abort.current = controller;
    let saved = false;
    let answer = '';
    try {
      for await (const event of stream(DATAEASE_AGENT_ID, { message, sessionKey: conversationId, groupIds: [] }, controller.signal)) {
        if (event.type === 'token' && event.data) {
          answer += event.data;
          const t = answer;
          patch(m => ({ ...m, text: t }));
          setPhase(p => (p === 'read' ? 'design' : p));
        } else if (event.type === 'tool_call' && event.toolName) {
          const label = TOOL_NAMES[event.toolName] || event.toolName;
          patch(m => ({ ...m, steps: [...(m.steps ?? []), label] }));
          if (event.toolName === 'de_save_dashboard') setPhase('save');
          else if (event.toolName === 'de_dataset_fields') setPhase(p => (p === 'done' ? p : 'read'));
        } else if (event.type === 'tool_result' && event.toolName === 'de_save_dashboard') {
          if (event.toolResult && !event.toolResult.startsWith('error')) saved = true;
          else setPhase('design');
        } else if (event.type === 'error') {
          setMessages(prev => [...prev, { id: nextId(), role: 'error', text: event.error || event.message || '执行失败' }]);
        }
      }
    } catch (err) {
      if (!controller.signal.aborted) setMessages(prev => [...prev, { id: nextId(), role: 'error', text: String((err as Error).message) }]);
    } finally {
      patch(m => ({ ...m, live: false }));
      const s = await dataEaseSession(conversationId).catch(() => null);
      if (s) setSession(s);
      if (saved && s?.dashboardId) {
        setPhase('render');
        await draw(conversationId, viewRange);
      }
      setPhase('done');
      setBusy(false);
      loadHistory();
      composer.current?.focus();
    }
  };

  const undo = async () => {
    if (busy || !page?.undoable) return;
    setBusy(true);
    setUndoing(true);
    setStarted(Date.now());
    setError('');
    try {
      setSession(await undoDataEaseDashboard(conversationId));
      setMessages(prev => [...prev, { id: nextId(), role: 'note', text: '已撤销上一轮修改，仪表盘恢复到之前的版本。' }]);
      await draw(conversationId, viewRange);
    } catch (e) {
      setError(String((e as Error).message));
    } finally {
      setBusy(false);
      setUndoing(false);
    }
  };

  const changeRange = (r: { from: string; to: string }) => { setViewRange(r); void draw(conversationId, r, true); };
  const send = (e?: FormEvent) => { e?.preventDefault(); void ask(input); };
  const onKey = (e: KeyboardEvent<HTMLTextAreaElement>) => {
    if (e.key === 'Enter' && !e.shiftKey && !e.nativeEvent.isComposing) { e.preventDefault(); send(); }
  };

  if (status && (!status.enabled || !status.allowed)) {
    return (
      <div className="des-app"><div className="des-blocked">
        <h2>暂时无法使用</h2>
        <p>{!status.enabled ? '未启用 DataEase 对接：请在服务端配置 dataagent.dataease.*。'
          : status.selfReport ? (status.reason || '请先登录自助报表，再从自助报表进入。') : '数据集建仪表盘目前仅对平台管理员开放。'}</p>
        <a className="des-btn" href={libraryHref}>返回</a>
      </div></div>
    );
  }

  const project = status?.selfReport ? projectName(status.projectId) : '';
  const elapsed = Math.max(0, Math.round((now - started) / 1000));
  const phaseAt = PHASES.findIndex(p => p.key === phase);
  const title = page?.name || session?.dashboardName || (bound ? bound.map(d => d.name).join(' + ') : '新建仪表盘');

  return (
    <div className="des-app">
      <header className="des-top">
        <a className="des-back" href={libraryHref} title="返回我的仪表盘"><Icon name="back" /></a>
        <div className="des-logo"><Icon name="spark" size={14} /></div>
        <div className="des-top-name">
          <strong title={title}>{title}</strong>
          <span>{gone ? '已在自助报表中删除' : hasDashboard ? '已保存并发布到自助报表' : 'AI 搭建仪表盘'}</span>
        </div>
        <ol className="des-steps" aria-label="进度">
          {STEPS.map((s, i) => (
            <li key={s} className={i < step ? 'is-done' : i === step ? 'is-active' : ''}>
              <i>{i < step ? <Icon name="check" size={12} /> : i + 1}</i><span>{s}</span>
            </li>
          ))}
        </ol>
        <div className="des-top-actions">
          <button type="button" className="des-btn des-btn-ghost" onClick={() => { setDrawer(v => !v); loadHistory(); }} aria-expanded={drawer}><Icon name="history" />历史</button>
          {bound && <button type="button" className="des-btn des-btn-ghost" onClick={fresh} disabled={busy}><Icon name="plus" />新建</button>}
          {hasDashboard && !gone && <>
            <span className="des-divider" />
            <button type="button" className="des-btn des-btn-ghost" onClick={() => void undo()} disabled={busy || !page?.undoable}
              title={page?.undoable ? `可撤销 ${page.undoable} 步` : '本次打开后还没有可撤销的修改'}><Icon name="undo" />撤销</button>
            {viewUrl && <a className="des-btn" href={viewUrl} target="_blank" rel="noreferrer"><Icon name="eye" />查看页</a>}
            {session?.editUrl && <a className="des-btn des-btn-primary" href={session.editUrl} target="_blank" rel="noreferrer"><Icon name="edit" />去编辑</a>}
          </>}
        </div>
      </header>

      {drawer && (
        <div className="des-drawer-mask" onClick={() => setDrawer(false)}>
          <aside className="des-drawer" onClick={e => e.stopPropagation()} aria-label="历史对话">
            <div className="des-drawer-head"><strong>历史仪表盘</strong><button type="button" className="des-icon-btn" onClick={() => setDrawer(false)} aria-label="关闭"><Icon name="close" /></button></div>
            {history.length === 0 ? <div className="des-muted des-pad">还没有记录。</div> : history.map(c => (
              <button key={c.conversationId} type="button" className={`des-history ${c.conversationId === conversationId ? 'is-current' : ''}`} onClick={() => void open(c.conversationId)}>
                <span className="des-history-name">{c.dashboardName || '尚未生成'}</span>
                <span className="des-history-meta">{c.datasets.map(d => d.name).join('、')}</span>
                <span className="des-history-meta">{when(c.updatedAt)}</span>
              </button>
            ))}
          </aside>
        </div>
      )}

      {opening ? (
        <div className="des-center"><div className="des-spinner" /><span>正在打开…</span></div>
      ) : !bound ? (
        <main className="des-pick">
          <div className="des-pick-hero">
            <h1>选择要分析的数据</h1>
            <p>从你有查看权限的数据集中选 1～{DATAEASE_MAX_DATASETS} 个。AI 会先读懂字段，再为你搭建一个可在「仪表盘配置」里继续编辑的仪表盘。</p>
            <label className="des-search">
              <Icon name="search" />
              <input value={query} onChange={e => setQuery(e.target.value)} placeholder={`在 ${datasets?.length ?? 0} 个数据集中搜索名称或目录`} aria-label="搜索数据集" autoFocus />
            </label>
            {error && !chosen.length && <div className="des-banner des-pick-banner" role="alert">{error}</div>}
          </div>
          {status?.selfReport && (
            <div className="des-project">
              <span>当前项目</span><b title={project}>{project || '自助报表未返回'}</b>
              <button type="button" className="des-btn des-btn-ghost des-btn-sm" onClick={refreshProject} disabled={busy}>刷新</button>
              <small>数据集、保存目录和最近的仪表盘都来自这个项目；在自助报表右上角切换项目后，点“刷新”。</small>
            </div>
          )}
          {history.length > 0 && !query && (
            <section className="des-recent">
              <h2>继续最近的仪表盘</h2>
              <div className="des-recent-row">
                {history.slice(0, 4).map(c => (
                  <button key={c.conversationId} type="button" className="des-recent-card" onClick={() => void open(c.conversationId)}>
                    <span className="des-recent-icon"><Icon name="grid" size={14} /></span>
                    <span className="des-recent-text"><b>{c.dashboardName || '尚未生成'}</b><small>{c.datasets.map(d => d.name).join('、')} · {when(c.updatedAt)}</small></span>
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
                  const full = !on && chosen.length >= DATAEASE_MAX_DATASETS;
                  const s = summaries[d.id];
                  return (
                    <button key={d.id} type="button" className={`des-ds ${on ? 'is-on' : ''}`} aria-pressed={on} disabled={full} onClick={() => toggle(d)} title={d.path ? `${d.path} / ${d.name}` : d.name}>
                      <span className="des-ds-icon"><Icon name="table" size={16} /></span>
                      <span className="des-ds-name">{d.name}</span>
                      {d.path && <span className="des-ds-path">{d.path}</span>}
                      <span className="des-ds-meta">
                        {typeof s === 'object' ? <>维度 {s.dimensions.length} · 指标 {s.measures.length}{s.dateFields.length ? ' · 含日期' : ''}</>
                          : s === 'loading' ? '读取字段中…' : s === 'error' ? '字段读取失败' : ''}
                      </span>
                      {on && <span className="des-ds-check"><Icon name="check" size={12} /></span>}
                    </button>
                  );
                })}
              </div>
            )}
            {datasets && datasets.length > visible.length && !query && <div className="des-muted des-pad">共 {datasets.length} 个，这里显示前 {visible.length} 个，可搜索查找。</div>}
          </section>
          <div className={`des-tray ${chosen.length ? 'is-up' : ''}`}>
            <div className="des-tray-chips">
              {chosen.map(id => {
                const d = datasets?.find(x => x.id === id);
                return <span key={id} className="des-chip">{d?.name ?? id}<button type="button" aria-label="移除" onClick={() => setChosen(prev => prev.filter(x => x !== id))}><Icon name="close" size={12} /></button></span>;
              })}
              <span className="des-muted">已选 {chosen.length}/{DATAEASE_MAX_DATASETS} · 只读取字段定义和预览前 100 行，不做全量统计</span>
            </div>
            {dirRequired && (
              <label className="des-dir" title={dirs?.find(d => d.id === dir)?.path ?? ''}>
                <span>保存到</span>
                <select value={dir} onChange={e => setDir(e.target.value)} aria-label="保存到自助报表的目录">
                  <option value="">{dirs === null ? '读取目录中…' : '选择自助报表目录'}</option>
                  {dirs?.map(d => <option key={d.id} value={d.id}>{d.path}</option>)}
                </select>
              </label>
            )}
            {error && <span className="des-error-inline">{error}</span>}
            <button type="button" className="des-btn des-btn-primary des-btn-lg" disabled={!chosen.length || busy || (dirRequired && !dir)} onClick={() => void begin()}>{busy ? '正在读取…' : '下一步：理解数据'}</button>
          </div>
        </main>
      ) : (
        <div className="des-work">
          <aside className="des-chat">
            <div className="des-chat-scroll">
              <div className="des-msg is-assistant">
                <span className="des-avatar"><Icon name="spark" size={14} /></span>
                <div className="des-bubble">
                  {facts.length ? <>我读懂了 <b>{facts.map(f => f.name).join('、')}</b>：共 {facts.reduce((s, f) => s + f.dimensions.length, 0)} 个维度、{facts.reduce((s, f) => s + f.measures.length, 0)} 个指标{facts.some(f => f.dateFields.length) ? '，可按日期看走势' : ''}。告诉我你想看什么，或直接点右侧的推荐分析。</>
                    : <>正在读取 {bound.map(d => d.name).join('、')} 的字段…</>}
                </div>
              </div>
              {messages.filter(m => !(m.role === 'assistant' && !m.text && !m.steps?.length && !m.live)).map(m => {
                if (m.role === 'user') {
                  const u = unscoped(m.text);
                  return (
                    <div key={m.id} className="des-msg is-user">
                      <div className="des-bubble">{u.chart && <span className="des-scope">只改：{u.chart}</span>}{u.text}</div>
                    </div>
                  );
                }
                if (m.role === 'note') return <div key={m.id} className="des-note" role="status"><Icon name="check" size={12} />{m.text}</div>;
                if (m.role === 'error') return <div key={m.id} className="des-msg-error" role="alert">{m.text}</div>;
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
              {error && <div className="des-msg-error" role="alert">{error}</div>}
              <div ref={bottom} />
            </div>
            <form className="des-composer" onSubmit={send}>
              {picked && (
                <div className="des-target">
                  <span>只改图表</span><b title={picked.title}>{picked.title}</b>
                  <button type="button" onClick={() => setPicked(null)} aria-label="取消选中"><Icon name="close" size={12} /></button>
                </div>
              )}
              <textarea ref={composer} value={input} onChange={e => setInput(e.target.value)} onKeyDown={onKey} rows={3}
                placeholder={picked ? `说说「${picked.title}」要怎么改` : hasDashboard ? '继续说要怎么改，或点右侧图表只改那一个' : '一句话说需求，如：看看每天有多少人在用，哪些模块最热门'}
                aria-label="对话输入" />
              <div className="des-composer-bar">
                {hasDashboard && (
                  <div className="des-menu-wrap">
                    <button type="button" className="des-btn des-btn-ghost des-btn-sm" onClick={() => setMenu(v => !v)} aria-expanded={menu}><Icon name="spark" size={14} />指令</button>
                    {menu && (
                      <div className="des-menu" role="menu" aria-label="指令中心">
                        {INSTRUCTIONS.map(g => (
                          <div key={g.group} className="des-menu-group">
                            <span>{g.group}</span>
                            <div>{g.items.map(item => (
                              <button key={item} type="button" disabled={busy || (CHART_ONLY.has(item) && !picked)} onClick={() => void ask(item)}>{item}</button>
                            ))}</div>
                          </div>
                        ))}
                        <p>{picked ? `图表类指令只作用于「${picked.title}」。` : '在右侧点选一个图表，才能用图表类指令。'}</p>
                      </div>
                    )}
                  </div>
                )}
                <span className="des-hint">Enter 发送，Shift+Enter 换行</span>
                {busy
                  ? <button type="button" className="des-send is-stop" onClick={() => abort.current?.abort()} aria-label="停止"><i /></button>
                  : <button type="submit" className="des-send" disabled={!input.trim()} aria-label="发送"><Icon name="send" /></button>}
              </div>
            </form>
          </aside>

          <section className="des-stage">
            {(busy && phase !== 'done' && !page) ? (
              <div className="des-progress-wrap">
                <div className="des-progress-card">
                  <div className="des-progress-head"><strong>正在生成仪表盘</strong><span>{elapsed}s</span></div>
                  <ol className="des-phases">
                    {PHASES.map((p, i) => (
                      <li key={p.key} className={i < phaseAt ? 'is-done' : i === phaseAt ? 'is-active' : ''}>
                        <i>{i < phaseAt ? <Icon name="check" size={12} /> : i === phaseAt ? <span className="des-dot" /> : null}</i>
                        <div><b>{p.label}</b><span>{p.detail}</span></div>
                      </li>
                    ))}
                  </ol>
                </div>
                <DeCanvasSkeleton />
              </div>
            ) : page ? (
              <div className="des-board">
                {(busy || rendering) && <div className="des-bar" />}
                {busy && (undoing || phase !== 'done') && (
                  <div className="des-status-pill"><span className="des-dot" />{undoing ? '正在恢复上一版并重新发布' : PHASES[Math.max(0, phaseAt)]?.label ?? '处理中'}… {elapsed}s</div>
                )}
                {renderError && <div className="des-banner">{renderError} <button type="button" onClick={() => void draw(conversationId, viewRange)}>重试</button></div>}
                <div className="des-board-scroll">
                  <DeCanvas page={page} loading={rendering || busy} selected={picked?.viewId ?? null}
                    onSelect={busy ? undefined : setPicked} onRange={changeRange}
                    onQuick={(c, action) => void ask(action, c)} />
                  <div className="des-board-foot">图表数据由自助报表按当前时间范围实时查询；点选图表可以只改它。</div>
                </div>
              </div>
            ) : hasDashboard ? (
              <div className="des-center">
                {renderError ? <><span>{renderError}</span>{!renderError.includes('已在自助报表中删除') && <button type="button" className="des-btn" onClick={() => void draw(conversationId, viewRange)}>重试</button>}</>
                  : <><div className="des-spinner" /><span>正在读取仪表盘…</span></>}
              </div>
            ) : (
              <div className="des-understand">
                <h2>AI 对数据的理解</h2>
                <p className="des-muted">只读取字段定义与预览前 100 行；指标的统计方式会沿用这些数据集已有看板的口径。</p>
                <div className="des-facts">
                  {(facts.length ? facts : bound.map(d => null as DataEaseDatasetSummary | null)).map((f, i) => (
                    <div key={f?.id ?? i} className="des-fact">
                      {f ? <>
                        <div className="des-fact-head"><span className="des-ds-icon"><Icon name="table" size={16} /></span><b>{f.name}</b>
                          <span className="des-muted">{f.dashboards ? `已有 ${f.dashboards} 个看板在用` : '尚无看板使用'}</span></div>
                        <div className="des-fact-row"><span className="des-fact-key">维度</span><div>{f.dimensions.slice(0, 16).map(x => <span key={x} className="des-tag is-dim">{x}</span>)}{f.dimensions.length > 16 && <span className="des-muted"> 等 {f.dimensions.length} 个</span>}</div></div>
                        <div className="des-fact-row"><span className="des-fact-key">指标</span><div>{f.measures.slice(0, 16).map(x => <span key={x} className="des-tag is-measure">{x}</span>)}{f.measures.length > 16 && <span className="des-muted"> 等 {f.measures.length} 个</span>}</div></div>
                        <div className="des-fact-row"><span className="des-fact-key">日期</span><div>{f.dateFields.length ? f.dateFields.map(x => <span key={x} className="des-tag is-date">{x}</span>) : <span className="des-muted">没有日期字段，不加日期筛选</span>}</div></div>
                      </> : <div className="des-fact-ghost" />}
                    </div>
                  ))}
                </div>
                {starters.length > 0 && <>
                  <h2>推荐分析</h2>
                  <div className="des-starters">
                    {starters.map(q => (
                      <button key={q} type="button" onClick={() => void ask(q, null)} disabled={busy}>
                        <span className={`des-starter-icon is-${starterIcon(q)}`}><Icon name={starterIcon(q)} /></span>
                        <span>{q}</span>
                      </button>
                    ))}
                  </div>
                </>}
              </div>
            )}
          </section>
        </div>
      )}
    </div>
  );
}
