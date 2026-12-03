import { normalizeChartReferences } from './answerRefs';
import AnswerContent from './AnswerContent';
import KnowledgeScopeLabel from './KnowledgeScopeLabel';
import { publishedSnapshot } from './modeling/semanticSnapshot';
import { roleOf } from './modeling/workbenchLayout';
import { getKnowledgeBaseBrowse, type KnowledgeBaseBrowse } from '../api/semanticModeling';
import { singleKnowledgeSelection, SINGLE_KNOWLEDGE_NOTICE } from '../utils/singleKnowledgeSelection';
import React, { useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react';
import { createPortal } from 'react-dom';
import { useLocation, useSearchParams } from 'react-router-dom';
import { uniqueStarterQuestions } from '../utils/chatProvenance';
import { analysisCapabilities, ANALYSIS_NAMES, chatOptions, currentSession, recommendedQuestion, stream } from '../api/chat';
import type { AnalysisCapabilities, AnalysisMethod, KnowledgeScope } from '../api/chat';
import { AnalysisFollowUps, AnalysisMenu, AnalysisParamsCard, METHOD_PLACEHOLDERS } from './AnalysisPanel';
import type { MethodChoice } from './AnalysisPanel';
import { analysisSuggestions } from '../utils/analysisSuggestions';
import { TurnEntry, messagePage } from '../api/sessions';
import ToolCallBlock, { ToolInspectPayload, ToolRetryGroup } from './ToolCallBlock';
import TaskTrace from './TaskTrace';
import { groupTraceNodes, summarizeTrace, type TraceSummary } from '../utils/chatTrace';
import ChartBlock from './ChartBlock';
import EChartsBlock, { ChartPayload } from './EChartsBlock';
import EmptyIllustration from './EmptyIllustration';
import LandingExamples from './LandingExamples';
import { NoKnowledgeBaseNotice, OnboardingChecklist, OnboardingTip, StarterQuestions } from './Onboarding';
import { refreshOnboarding, useOnboarding } from '../api/onboarding';
import { tourSignal } from '../state/guidedTour';
import { currentUserProfile, getToken } from '../api/auth';
import type { OnboardingStatus } from '../api/onboarding';
import Icon from './Icon';
import Brand from './Brand';
import OntologyGraphView from './OntologyGraphView';
import type { OntologyGraphData } from '../api/ontology';
import Markdown from './Markdown';
import QueryDataDownloads from './QueryDataDownloads';
import { citedChartIds, queryDataFiles } from './answerRefs';
import PythonArtifactsPanel from './PythonArtifactsPanel';
import { pythonImageResolver } from './PythonCodeBlock';
import AnswerFeedback from './AnswerFeedback';
import CopyAnswerButton from './CopyAnswerButton';
import ErrorNotice from './ErrorNotice';
import QueryGuidanceCard from './QueryGuidanceCard';
import { parseGuidancePayload } from '../utils/queryGuidance';
import { isNearBottom, isSendKey, splitFailedAnswer } from '../utils/chatInteraction';
import { inspectResult, tableData } from '../utils/toolInspectorPresentation';
import { extractVegaSpec } from '../utils/charts';
import { listGroupPage, listGroupCards, DatasetGroup, GroupPage, type KnowledgeMode } from '../api/datasets';
import { listOntologies, OntologyEntry } from '../api/ontologies';
import { getQueryPreparation, preparationPhase } from '../api/modelingWorkflow';
import { citedWebSources, explicitlyRequestsWebSearch } from '../utils/webSearch';

type Role = 'user' | 'assistant' | 'system';

interface ToolEntry {
  id: string;
  name: string;
  callId?: string;
  parentCallId?: string;
  requestId?: string;
  runId?: string;
  callSeq?: number;
  resultSeq?: number;
  input?: string;
  result?: string;
}

/** One ordered step of the execution trace: a narration/thinking text or a tool call. */
type TraceNode =
  | { kind: 'text'; id: string; text: string }
  | { kind: 'tool'; id: string; tool: ToolEntry };

interface Message {
  knowledgeScope?: KnowledgeScope;
  webSearchRetry?: { text: string; groupIds: string[]; analysis?: AnalysisMethod; analysisParams?: Record<string, unknown> };
  id: string;
  answerId?: string;
  role: Role;
  text: string;
  tools: ToolEntry[];
  trace: TraceNode[];
  pending?: boolean;
  capacityMessage?: string;
  /** The selected knowledge base's query engine is still preparing after a publish. */
  preparingMessage?: string;
  /** True only when the turn was interrupted and produced no usable answer. */
  failed?: boolean;
  interrupted?: boolean;
  /** Timestamp (ms) when the assistant turn started streaming. */
  startedAtMs?: number;
  /** Elapsed time (ms) from start to done. */
  elapsedMs?: number;
}

interface SessionMsgs {
  messages: Message[];
  busy: boolean;
}

const S: Record<string, React.CSSProperties> = {
  root: { display: 'flex', flexDirection: 'column', height: '100%', minHeight: 0, background: 'var(--da-canvas-bg)' },
  thread: { flex: 1, overflowY: 'auto', padding: '28px 36px', display: 'flex', flexDirection: 'column', gap: 18 },
  threadInner: {
    width: '100%', maxWidth: 960, margin: '0 auto',
    display: 'flex', flexDirection: 'column', gap: 18,
  },
  empty: { color: 'var(--da-text-muted)', fontSize: '0.95rem', textAlign: 'center', marginTop: 100 },
  bubble: {
    maxWidth: '78%', padding: '12px 16px', borderRadius: 8,
    fontSize: '0.95rem', lineHeight: 1.6, whiteSpace: 'pre-wrap', wordBreak: 'break-word',
  },
  user: {
    alignSelf: 'flex-end',
    background: 'var(--da-primary)',
    color: '#fdfdff',
    boxShadow: '0 1px 2px rgba(16, 24, 40, 0.12)',
  },
  assistant: {
    alignSelf: 'flex-start', background: 'var(--da-surface)', color: 'var(--da-text)',
    border: '1px solid var(--da-border)',
    boxShadow: 'var(--da-shadow-card)',
  },
  system: {
    alignSelf: 'center', background: 'transparent', color: 'var(--da-text-muted)',
    fontSize: '0.85rem', fontStyle: 'italic',
  },
  composerWrap: {
    padding: '0 36px 20px',
    display: 'flex',
    justifyContent: 'center',
    flexShrink: 0,
  },
  textarea: {
    width: '100%',
    boxSizing: 'border-box',
    padding: '4px 2px',
    background: 'transparent',
    border: 'none',
    color: 'var(--da-text)',
    fontSize: 14,
    resize: 'none',
    minHeight: 48,
    maxHeight: 200,
    lineHeight: 1.6,
    outline: 'none',
    fontFamily: 'inherit',
  },
  composerBar: {
    display: 'flex',
    alignItems: 'center',
    flexWrap: 'wrap',
  },
  picker: {
    position: 'absolute',
    bottom: 'calc(100% + 6px)',
    left: 0,
    background: 'var(--da-surface)',
    border: '1px solid var(--da-border)',
    borderRadius: 'var(--da-radius-lg)',
    boxShadow: 'var(--da-shadow-pop)',
    padding: 6,
    minWidth: 220,
    maxHeight: 240,
    overflowY: 'auto',
    zIndex: 30,
    display: 'flex',
    flexDirection: 'column',
    gap: 2,
  },

};

let counter = 0;
const nextId = () => `m${Date.now().toString(36)}-${counter++}`;

const STORAGE_PREFIX = 'claw_chat_session:';
const storageKey = (agentId: string) => `${STORAGE_PREFIX}${agentId}`;

/** Prefer the current profile's display name; fall back to the account when unavailable. */
function landingGreeting(displayName?: string): string {
  const hour = new Date().getHours();
  const part = hour < 6 ? '夜深了' : hour < 11 ? '早上好' : hour < 13 ? '中午好' : hour < 18 ? '下午好' : '晚上好';
  let name = displayName?.trim() || '';
  if (!name) {
    try {
      const bytes = atob((getToken() ?? '').split('.')[1].replace(/-/g, '+').replace(/_/g, '/'));
      const payload = JSON.parse(new TextDecoder().decode(Uint8Array.from(bytes, c => c.charCodeAt(0))));
      name = (payload.username as string) || (payload.sub as string) || '';
    } catch { /* no name: greeting only */ }
  }
  return name ? `${part}，${name}` : part;
}

/** Tool names that should never be shown in the UI (framework plumbing, not user-facing). */
const HIDDEN_TOOL_PATTERNS = ['load_skill_through_path'];

function isHiddenTool(name: string): boolean {
  const lower = name.toLowerCase();
  return HIDDEN_TOOL_PATTERNS.some(p => lower.includes(p.toLowerCase()));
}

/** Extract the server-built chart payload (chartId or inline option) from a render_chart result. */
function chartPayloadFromTool(t: ToolEntry): ChartPayload | null {
  const raw = t.result ?? t.input;
  if (!raw) return null;
  try {
    let v: unknown = JSON.parse(raw);
    if (typeof v === 'string') v = JSON.parse(v);
    const obj = v as ChartPayload;
    if (obj && obj.chart === 'echarts' && (obj.option || obj.chartId)) return obj;
  } catch {
    /* not a chart payload */
  }
  return null;
}

/** Extract ontology graph payload from show_ontology_graph tool result. */
function ontologyGraphPayload(t: ToolEntry): OntologyGraphData | null {
  const raw = t.result ?? t.input;
  if (!raw) return null;
  try {
    let v: unknown = JSON.parse(raw);
    if (typeof v === 'string') v = JSON.parse(v);
    const obj = v as any;
    if (obj && obj.type === 'ontology_graph' && obj.nodes) return obj as OntologyGraphData;
  } catch {
    /* not an ontology payload */
  }
  return null;
}

/** Splits a turn's ordered trace into gray trace rows and answer-area visuals (charts). */
function AnswerChart({ payload, tool, tools, onInspect }: {
  payload: ChartPayload; tool: ToolEntry; tools: ToolEntry[]; onInspect?: (tool: ToolInspectPayload) => void;
}) {
  const query = useMemo(() => onInspect ? [...tools].reverse().find(item => {
    if (!item.result) return false;
    const result = inspectResult(item.name, item.result);
    return result.state !== 'error' && !result.historyTruncated && !!tableData(result.data);
  }) : undefined, [tools, onInspect]);
  return <EChartsBlock payload={payload} onViewData={query && onInspect ? () => onInspect(query) : undefined}
    onInspect={onInspect ? () => onInspect(tool) : undefined} />;
}

function splitToolRender(
  m: Message,
  onInspect?: (t: ToolInspectPayload) => void,
  userQuestion?: string,
): { trace: React.ReactNode[]; answer: React.ReactNode[]; charts: Map<string, React.ReactNode>; summary: TraceSummary } {
  const trace: React.ReactNode[] = [];
  const answer: React.ReactNode[] = [];
  // Charts by id: the answer text may cite them in place (![…](chart://id)).
  const charts = new Map<string, React.ReactNode>();
  const traceOptions = { turnFinished: !m.pending, turnFailed: !!m.failed || !!m.interrupted };
  const grouped = groupTraceNodes(m.trace, traceOptions);
  const summary = summarizeTrace(m.trace, traceOptions);

  for (const item of grouped) {
    if (item.kind === 'text') {
      trace.push(
        <div key={item.id} className="da-trace-text">{item.text}</div>,
      );
      continue;
    }
    if (item.kind === 'retry_group') {
      trace.push(
        <div key={item.id} style={item.parentCallId ? { marginLeft: 16, paddingLeft: 8, borderLeft: '2px solid var(--da-border)' } : undefined}>
          <ToolRetryGroup
            toolName={item.toolName}
            input={item.input}
            tools={item.tools}
            recovered={item.recovered}
            finished={!m.pending}
            onInspect={onInspect}
          />
        </div>,
      );
      continue;
    }
    const t = item.tool;
    const key = item.id + (t.result ? '-done' : '');
    trace.push(
      <div key={key} style={t.parentCallId ? { marginLeft: 16, paddingLeft: 8, borderLeft: '2px solid var(--da-border)' } : undefined}>
        <ToolCallBlock
          toolName={t.name}
          toolCallId={t.id}
          input={t.input}
          result={t.result}
          finished={!m.pending}
          recovered={item.recovered}
          onInspect={onInspect}
        />
      </div>,
    );
  }

  for (const node of m.trace) {
    if (node.kind !== 'tool') continue;
    const t = node.tool;
    const isChartTool = t.name.toLowerCase().includes('render_chart');
    const isOntologyTool = t.name.toLowerCase().includes('show_ontology_graph');
    const chartPayload = isChartTool ? chartPayloadFromTool(t) : null;
    const ontologyPayload = isOntologyTool ? ontologyGraphPayload(t) : null;
    const spec = !chartPayload && !ontologyPayload ? extractVegaSpec(t.name, t.input) : null;
    const key = node.id + (t.result ? '-done' : '');
    if (isChartTool && t.result && !chartPayload && !spec) {
      answer.push(<ErrorNotice key={`${key}-warn`} error="图表返回的内容无法显示" context="chart">
        {onInspect && <button type="button" className="da-btn da-btn-sm" onClick={() => onInspect(t)}>查看图表详情</button>}
      </ErrorNotice>);
    }
    if (chartPayload) {
      const chart = <AnswerChart key={`${key}-chart`} payload={chartPayload} tool={t} tools={m.tools} onInspect={onInspect} />;
      if (chartPayload.chartId) charts.set(chartPayload.chartId, chart);
      answer.push(chart);
    }
    if (ontologyPayload) {
      answer.push(
        <OntologyGraphView
          key={`${key}-onto`}
          data={ontologyPayload}
          highlight={(ontologyPayload as any).highlight}
        />,
      );
    }
    const guidancePayload = parseGuidancePayload(t.name, t.result);
    if (guidancePayload) {
      answer.push(<QueryGuidanceCard key={`${key}-guidance`} payload={guidancePayload} userQuestion={userQuestion} />);
    }
    if (!chartPayload && !ontologyPayload && !guidancePayload && spec) answer.push(<ChartBlock key={`${key}-spec`} spec={spec} onInspect={onInspect ? () => onInspect(t) : undefined} />);
  }
  return { trace, answer, charts, summary };
}

function turnsToMessages(turns: TurnEntry[]): Message[] {
  const out: Message[] = [];
  let cur: Message | null = null;
  for (const t of turns) {
    const role = String(t.role).toUpperCase();
    if (role === 'USER') {
      out.push({ id: t.id, role: 'user', text: t.content ?? '', tools: [], trace: [], knowledgeScope: t.knowledgeScope });
      cur = null;
    } else if (role === 'TOOL') {
      if (t.toolName && isHiddenTool(t.toolName)) continue;
      if (t.toolName === 'run_python' && t.toolResult) {
        const isEvicted = t.toolResult.includes('Tool output was too large');
        console.log(`[turnsToMessages] loaded run_python result: len=${t.toolResult.length}, evicted=${isEvicted}, preview=[${t.toolResult.substring(0, 300)}]`);
      }
      if (!cur) {
        cur = { id: `${t.id}-host`, role: 'assistant', text: '', tools: [], trace: [] };
        out.push(cur);
      }
      const name = t.toolName ?? 'tool';
      if (t.toolResult != null) {
        // A tool_result turn: attach to the most recent same-name call still awaiting
        // a result, so tool_use + tool_result pairs render as ONE row.
        let idx = -1;
        for (let i = cur.tools.length - 1; i >= 0; i--) {
          if (cur.tools[i].name === name && cur.tools[i].result === undefined) { idx = i; break; }
        }
        if (idx >= 0) {
          const targetId = cur.tools[idx].id;
          const updated: ToolEntry = {
            ...cur.tools[idx],
            result: t.toolResult,
            input: cur.tools[idx].input ?? (t.toolInput ?? undefined),
          };
          cur.tools = cur.tools.map((e, i) => (i === idx ? updated : e));
          cur.trace = cur.trace.map(n => (n.kind === 'tool' && n.id === targetId ? { ...n, tool: updated } : n));
        } else {
          // Flush any pre-tool assistant narration before appending a new tool step so trace order
          // matches live streaming (narration above tools, never appended after them).
          if (cur.text.trim()) {
            cur.trace = [...cur.trace, { kind: 'text', id: `${cur.id}-n${cur.trace.length}`, text: cur.text }];
            cur.text = '';
          }
          const entry: ToolEntry = { id: t.id, name, input: t.toolInput ?? undefined, result: t.toolResult };
          cur.tools = [...cur.tools, entry];
          cur.trace = [...cur.trace, { kind: 'tool', id: t.id, tool: entry }];
        }
      } else {
        if (cur.text.trim()) {
          cur.trace = [...cur.trace, { kind: 'text', id: `${cur.id}-n${cur.trace.length}`, text: cur.text }];
          cur.text = '';
        }
        // A tool_use turn: create the row; its result arrives on a later turn.
        const entry: ToolEntry = { id: t.id, name, input: t.toolInput ?? undefined };
        cur.tools = [...cur.tools, entry];
        cur.trace = [...cur.trace, { kind: 'tool', id: t.id, tool: entry }];
      }
    } else if (role === 'ASSISTANT') {
      if (!cur) {
        cur = { id: t.id, role: 'assistant', text: '', tools: [], trace: [] };
        out.push(cur);
      }
      // A previous assistant segment that is now superseded was pre-tool narration,
      // so keep it in the trace; only the last segment stays as the formal answer.
      if (cur.text) {
        cur.trace = [...cur.trace, { kind: 'text', id: `${cur.id}-n${cur.trace.length}`, text: cur.text }];
      }
      cur.id = t.id;
      cur.answerId = t.id;
      cur.text = t.content ?? '';
    }
  }
  for (const m of out) {
    if (m.role === 'assistant' && (m.text.includes('[error]') || m.text.includes('[错误]'))) m.failed = true;
  }
  return out;
}

export interface ChatPanelProps {
  agentId: string;
  /** Called after each successful message turn so the sessions sidebar can refresh. */
  onSessionUpdate?: () => void;
  /** Reports the conversation title (first user question; '' when new). */
  onTitle?: (title: string) => void;
  /** Opens a tool call's input/result in the side inspector panel. */
  onInspect?: (t: ToolInspectPayload) => void;
  /** ID of the tool currently open in the inspector; ChatPanel syncs its latest result. */
  inspectorId?: string | null;
  /** Called with the resolved tool payload whenever inspectorId's tool updates. */
  onToolResolved?: (t: ToolInspectPayload | null) => void;
  onBrowseKnowledge?: (id: string | null) => void;
  browsingKnowledgeId?: string | null;
}

export default function ChatPanel({
  agentId,
  onSessionUpdate,
  onTitle,
  onInspect,
  inspectorId,
  onToolResolved,
  onBrowseKnowledge,
  browsingKnowledgeId,
}: ChatPanelProps) {
  const token = getToken();
  const [greetingProfile, setGreetingProfile] = useState<{ token: string; displayName?: string } | null>(null);
  useEffect(() => {
    if (!token) return;
    const controller = new AbortController();
    void currentUserProfile(controller.signal).then(profile => {
      if (!controller.signal.aborted && getToken() === token) {
        setGreetingProfile({ token, displayName: profile.displayName });
      }
    }).catch(() => {});
    return () => controller.abort();
  }, [token]);
  const [searchParams, setSearchParams] = useSearchParams();
  const location = useLocation();
  const [sessionMsgs, setSessionMsgs] = useState<Map<string, SessionMsgs>>(new Map());
  const [input, setInput] = useState('');
  const [restoring, setRestoring] = useState(true);
  const [historyError, setHistoryError] = useState<string | null>(null);
  const [olderLoading, setOlderLoading] = useState(false);
  const [historyCursors, setHistoryCursors] = useState<Record<string, number | null>>({});
  const historyTurns = useRef(new Map<string, TurnEntry[]>());
  const olderRequest = useRef(false);
  const preserveScroll = useRef<{ height: number; top: number } | null>(null);
  const followBottom = useRef(true);
  const lastScroll = useRef({ top: 0, height: 0, client: 0 });
  const composing = useRef(false);
  const threadContentRef = useRef<HTMLDivElement | null>(null);
  const [showLatest, setShowLatest] = useState(false);
  const curKey = searchParams.get('session');
  const messages = curKey ? (sessionMsgs.get(curKey)?.messages ?? []) : [];
  const activeHistoryKey = useRef(curKey);
  activeHistoryKey.current = curKey;
  const busy = curKey ? (sessionMsgs.get(curKey)?.busy ?? false) : false;
  const isLanding = !restoring && !curKey && messages.length === 0;
  const [groups, setGroups] = useState<DatasetGroup[]>([]);
  const [groupPage, setGroupPage] = useState(0);
  const [groupTotal, setGroupTotal] = useState(0);
  const [groupSearch, setGroupSearch] = useState('');
  const [groupLoading, setGroupLoading] = useState(false);
  const [groupError, setGroupError] = useState<string | null>(null);
  // Page-local metadata only: leaving this page discards it and refreshes permissions next time.
  const groupPages = useRef(new Map<string, GroupPage>());
  const groupRequests = useRef(new Map<string, Promise<GroupPage>>());
  const groupControllers = useRef(new Set<AbortController>());
  const [groupNames, setGroupNames] = useState<Record<string, string>>({});
  const [groupModes, setGroupModes] = useState<Record<string, KnowledgeMode>>({});
  const [selectedGroups, setSelectedGroups] = useState<string[]>(() => {
    const raw = searchParams.get('groups');
    return singleKnowledgeSelection(raw?.split(',')).groupIds;
  });
  const selectAllGroups = false;
  const [scopeNotice, setScopeNotice] = useState<string | null>(() => singleKnowledgeSelection(searchParams.get('groups')?.split(',')).needsSelection ? SINGLE_KNOWLEDGE_NOTICE : null);
  const selectionByConversation = useRef(new Map<string, string[]>());
  const allSelectionByConversation = useRef(new Map<string, boolean>());
  const [scopeRestoring, setScopeRestoring] = useState(false);
  const [groupPickerOpen, setGroupPickerOpen] = useState(false);
  const [highlightedGroupId, setHighlightedGroupId] = useState<string | null>(null);
  const [ontologies, setOntologies] = useState<OntologyEntry[]>([]);
  const [selectedOntology, setSelectedOntology] = useState<string | null>(null);
  const [ontologyPickerOpen, setOntologyPickerOpen] = useState(false);
  /** Which picker is currently active (the other is frozen). Default: knowledge-base. */
  const [chatMode, setChatMode] = useState<'kb' | 'ontology'>('kb');
  const threadRef = useRef<HTMLDivElement | null>(null);
  const inputRef = useRef<HTMLTextAreaElement | null>(null);
  const groupPickerRef = useRef<HTMLDivElement | null>(null);
  const groupPopoverRef = useRef<HTMLDivElement | null>(null);
  const [groupPickerPosition, setGroupPickerPosition] = useState<React.CSSProperties>({});
  const ontologyPickerRef = useRef<HTMLDivElement | null>(null);
  const abortRef = useRef<Map<string, AbortController>>(new Map());
  const onTitleRef = useRef(onTitle);
  onTitleRef.current = onTitle;

  /** Mutually-exclusive effective agent: ontology mode overrides knowledge-base mode. */
  const effectiveAgentId = selectedOntology ? `ontology-${selectedOntology}` : agentId;
  /** Whether each button is frozen (non-interactive for its own picker, but clickable to switch mode). */
  const kbFrozen = chatMode === 'ontology';
  const browseGroupId = agentId === 'data-agent' && !kbFrozen && !scopeRestoring && !restoring && selectedGroups.length === 1 ? selectedGroups[0] : null;
  useEffect(() => {
    if (browsingKnowledgeId && browsingKnowledgeId !== browseGroupId) onBrowseKnowledge?.(browseGroupId);
  }, [browseGroupId, browsingKnowledgeId, onBrowseKnowledge]);
  const ontologyFrozen = chatMode === 'kb';

  useEffect(() => {
    if (!groupPickerOpen) return;
    const closePicker = (event: PointerEvent) => {
      if (!groupPickerRef.current?.contains(event.target as Node) && !groupPopoverRef.current?.contains(event.target as Node)) {
        setGroupPickerOpen(false);
      }
    };
    document.addEventListener('pointerdown', closePicker);
    return () => document.removeEventListener('pointerdown', closePicker);
  }, [groupPickerOpen]);

  useLayoutEffect(() => {
    if (!groupPickerOpen) return;
    function positionPicker() {
      const rect = groupPickerRef.current?.getBoundingClientRect();
      if (!rect) return;
      const headerBottom = document.querySelector('main')?.getBoundingClientRect().top ?? 0;
      const topBoundary = Math.max(16, headerBottom + 84);
      const above = rect.top - topBoundary - 10;
      const below = window.innerHeight - rect.bottom - 26;
      const openBelow = below >= 380 || below > above;
      setGroupPickerPosition({
        position: 'fixed', left: Math.max(16, Math.min(rect.left, window.innerWidth - 360)),
        ...(openBelow ? { top: rect.bottom + 10, bottom: 'auto' } : { bottom: window.innerHeight - rect.top + 10, top: 'auto' }),
        maxHeight: Math.max(180, Math.min(480, openBelow ? below : above)),
      });
    }
    positionPicker();
    window.addEventListener('resize', positionPicker);
    window.addEventListener('scroll', positionPicker, true);
    return () => { window.removeEventListener('resize', positionPicker); window.removeEventListener('scroll', positionPicker, true); };
  }, [groupPickerOpen]);

  useEffect(() => {
    if (!ontologyPickerOpen) return;
    const closePicker = (event: PointerEvent) => {
      if (!ontologyPickerRef.current?.contains(event.target as Node)) {
        setOntologyPickerOpen(false);
      }
    };
    document.addEventListener('pointerdown', closePicker);
    return () => document.removeEventListener('pointerdown', closePicker);
  }, [ontologyPickerOpen]);

  // Mutual exclusivity: switching mode clears the other side's selection.
  useEffect(() => {
    if (chatMode === 'ontology') { setSelectedGroups([]); setScopeNotice(null); setGroupPickerOpen(false); }
  }, [chatMode]);
  useEffect(() => {
    if (chatMode === 'kb') { setSelectedOntology(null); setOntologyPickerOpen(false); }
  }, [chatMode]);

  useEffect(() => {
    if (!inspectorId || !onToolResolved) return;
    for (const m of messages) {
      for (const t of m.tools) {
        if (t.id === inspectorId) {
          onToolResolved({ id: t.id, name: t.name, input: t.input, result: t.result });
          return;
        }
      }
    }
  }, [messages, inspectorId, onToolResolved]);

  useEffect(() => {
    let cancelled = false;
    listOntologies()
      .then(list => { if (!cancelled) setOntologies(list); })
      .catch(() => undefined);
    return () => { cancelled = true; };
  }, []);

  useEffect(() => {
    const controllers = groupControllers.current;
    const pages = groupPages.current;
    const requests = groupRequests.current;
    return () => {
      controllers.forEach(controller => controller.abort());
      controllers.clear(); pages.clear(); requests.clear();
    };
  }, []);

  useEffect(() => {
    if (!groupPickerOpen) return;
    let active = true;
    const search = groupSearch.trim().toLowerCase();
    const key = JSON.stringify([search, groupPage]);
    const applyPage = (result: GroupPage) => {
      setGroups(result.items); setGroupTotal(result.total);
      setGroupNames(prev => ({ ...prev, ...Object.fromEntries(result.items.map(g => [g.id, g.name])) }));
      setGroupModes(prev => ({ ...prev, ...Object.fromEntries(result.items.filter(g => g.mode).map(g => [g.id, g.mode!])) }));
      setGroupLoading(false); setGroupError(null);
    };
    // Only search locally if the unfiltered first page contains the entire accessible list.
    const all = groupPages.current.get(JSON.stringify(['', 0]));
    if (all && all.total <= all.items.length) {
      const matching = all.items.filter(g => !search || `${g.name}\n${g.description ?? ''}`.toLowerCase().includes(search));
      applyPage({ items: matching.slice(groupPage * 20, (groupPage + 1) * 20), total: matching.length, page: groupPage, size: 20 });
      return;
    }
    const cached = groupPages.current.get(key);
    if (cached) { applyPage(cached); return; }
    setGroups([]); setGroupTotal(0); setGroupLoading(true); setGroupError(null);
    const timer = window.setTimeout(() => {
      let request = groupRequests.current.get(key);
      if (!request) {
        const controller = new AbortController();
        groupControllers.current.add(controller);
        request = listGroupPage({ page: groupPage, size: 20, search, listing: 'CHAT' }, controller.signal)
          .then(result => {
            if (!controller.signal.aborted) {
              groupPages.current.set(key, result);
              // Bound search metadata while keeping the unfiltered page for local search.
              if (groupPages.current.size > 32) {
                const oldest = [...groupPages.current.keys()].find(k => k !== JSON.stringify(['', 0]));
                if (oldest) groupPages.current.delete(oldest);
              }
            }
            return result;
          }).finally(() => {
            groupRequests.current.delete(key);
            groupControllers.current.delete(controller);
          });
        groupRequests.current.set(key, request);
      }
      request
        .then(result => {
          if (active) applyPage(result);
        }).catch(e => { if (active) setGroupError(e instanceof Error ? e.message : String(e)); })
        .finally(() => { if (active) setGroupLoading(false); });
    }, search ? 200 : 0);
    // Closing the menu keeps an in-flight request reusable; unmounting aborts it.
    return () => { active = false; window.clearTimeout(timer); };
  }, [groupPickerOpen, groupPage, groupSearch]);

  function openGroupPicker() {
    groupPages.current.clear();
    setGroupPickerOpen(true);
  }

  const selectedGroupKey = selectedGroups.join(',');
  useEffect(() => {
    const ids = selectedGroupKey.split(',').filter(Boolean);
    if (ids.length !== 1) return;
    const cached = new Map([...groupPages.current.values()].flatMap(page => page.items.map(g => [g.id, g] as const)));
    if (ids.every(id => cached.has(id))) {
      setGroupNames(prev => ({ ...prev, ...Object.fromEntries(ids.map(id => [id, cached.get(id)!.name])) }));
      setGroupModes(prev => ({ ...prev, ...Object.fromEntries(ids.filter(id => cached.get(id)?.mode).map(id => [id, cached.get(id)!.mode!])) }));
      return;
    }
    const controller = new AbortController();
    listGroupCards(ids, controller.signal).then(result => {
      if (!controller.signal.aborted) {
        setGroupNames(prev => ({ ...prev, ...Object.fromEntries(result.map(g => [g.id, g.name])) }));
        setGroupModes(prev => ({ ...prev, ...Object.fromEntries(result.filter(g => g.mode).map(g => [g.id, g.mode!])) }));
      }
    }).catch(() => { /* A revoked selection remains pinned and the server refuses new reads. */ });
    return () => controller.abort();
  }, [selectedGroupKey]);

  const persistSession = useCallback((key: string | null) => {
    if (key) {
      try { localStorage.setItem(storageKey(effectiveAgentId), key); } catch { /* ignore quota */ }
    } else {
      try { localStorage.removeItem(storageKey(effectiveAgentId)); } catch { /* ignore */ }
    }
  }, [effectiveAgentId]);

  // On agent or URL session change: switch display to the target session.
  // If we already have messages cached (e.g., from background streaming), show them immediately.
  // Otherwise fetch from backend. Streaming in other sessions continues undisturbed.
  const urlSession = searchParams.get('session');
  const urlGroups = searchParams.get('groups');
  const newChatKey = effectiveAgentId === 'data-agent' && !urlSession && !urlGroups ? location.key : null;
  const [settledNewChatKey, setSettledNewChatKey] = useState<string | null>(null);
  const [automaticSelection, setAutomaticSelection] = useState<{ key: string; groupId: string } | null>(null);
  const manualChoiceKey = useRef<string | null>(null);
  const [webSearchAvailable, setWebSearchAvailable] = useState<boolean | null>(null);
  const [webSearchPreference, setWebSearchPreference] = useState(true);
  const webSearchEnabled = webSearchAvailable === true && webSearchPreference;
  const checkedChatOptions = useRef(false);
  const defaultGroupPending = newChatKey !== null && settledNewChatKey !== newChatKey;
  const automaticGroupId = automaticSelection?.key === newChatKey ? automaticSelection.groupId : null;

  function chooseGroup(groupIds: string[]) {
    setHighlightedGroupId(null);
    manualChoiceKey.current = newChatKey;
    setSettledNewChatKey(newChatKey);
    setAutomaticSelection(null);
    setSelectedGroups(groupIds);
    setScopeNotice(null);
  }

  useEffect(() => {
    if (!urlSession) {
      const restored = singleKnowledgeSelection(urlGroups?.split(','));
      setSelectedGroups(restored.groupIds);
      setScopeNotice(restored.needsSelection ? SINGLE_KNOWLEDGE_NOTICE : null);
    }
  }, [urlSession, urlGroups, newChatKey]);
  useEffect(() => {
    if (effectiveAgentId !== 'data-agent' || (!newChatKey && checkedChatOptions.current)) return;
    const controller = new AbortController();
    let active = true;
    const timeout = window.setTimeout(() => controller.abort(), 8000);
    chatOptions(newChatKey !== null, controller.signal).then(options => {
      if (!active) return;
      checkedChatOptions.current = true;
      setWebSearchAvailable(options.webSearchAvailable);
      const group = options.defaultGroup;
      if (newChatKey && group && manualChoiceKey.current !== newChatKey) {
        setGroupNames(prev => ({ ...prev, [group.id]: group.name }));
        setAutomaticSelection({ key: newChatKey, groupId: group.id });
        setSelectedGroups([group.id]);
      }
    }).catch(() => {
      if (active && !checkedChatOptions.current) setWebSearchAvailable(false);
    }).finally(() => {
      window.clearTimeout(timeout);
      if (active && newChatKey) setSettledNewChatKey(newChatKey);
    });
    return () => {
      active = false;
      window.clearTimeout(timeout);
      controller.abort();
    };
  }, [effectiveAgentId, newChatKey]);
  useEffect(() => {
    if (newChatKey) setInput('');
  }, [newChatKey]);
  useEffect(() => {
    if (!urlSession) { setScopeRestoring(false); return; }
    const controller = new AbortController();
    setScopeRestoring(true);
    currentSession(effectiveAgentId, urlSession, controller.signal).then(session => {
      if (controller.signal.aborted) return;
      const scope = session.groupIds ?? selectionByConversation.current.get(urlSession) ?? [];
      const restored = singleKnowledgeSelection(scope, session.allGroups ?? allSelectionByConversation.current.get(urlSession) ?? false);
      selectionByConversation.current.set(urlSession, restored.groupIds);
      allSelectionByConversation.current.set(urlSession, false);
      setSelectedGroups(restored.groupIds);
      setScopeNotice(restored.needsSelection ? SINGLE_KNOWLEDGE_NOTICE : null);
    }).catch(() => { /* History stays readable; the server checks scope again when sending. */ })
      .finally(() => { if (!controller.signal.aborted) setScopeRestoring(false); });
    return () => controller.abort();
  }, [effectiveAgentId, urlSession]);

  useEffect(() => {
    let cancelled = false;
    setInput('');

    // No URL session → landing page. Don't auto-restore from localStorage;
    // a session is only created when the user sends the first message.
    if (!urlSession) {
      setRestoring(false);
      return;
    }

    async function run() {
      const key = urlSession!;
      if (cancelled) return;

      if (key && sessionMsgs.has(key)) {
        setRestoring(false);
        return;
      }

      setRestoring(true);
      try {
        const page = await messagePage(effectiveAgentId, key);
        if (cancelled) return;
        const list = page.items;
        historyTurns.current.set(key, list);
        setHistoryCursors(prev => ({ ...prev, [key!]: page.nextBefore }));
        setHistoryError(null);
        setSessionMsgs(prev => {
          const next = new Map(prev);
          next.set(key!, { messages: turnsToMessages(list), busy: false });
          return next;
        });
      } catch {
        if (!cancelled) setHistoryError('历史消息加载失败，请重新打开此会话重试');
      }
      if (!cancelled) setRestoring(false);
    }
    run();
    return () => { cancelled = true; };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [effectiveAgentId, urlSession]);

  useLayoutEffect(() => {
    followBottom.current = true;
    lastScroll.current = { top: 0, height: 0, client: 0 };
    composing.current = false;
    preserveScroll.current = null;
    setShowLatest(false);
  }, [effectiveAgentId, curKey]);

  useLayoutEffect(() => {
    const node = threadRef.current;
    if (!node) return;
    if (preserveScroll.current) {
      node.scrollTop = preserveScroll.current.top + node.scrollHeight - preserveScroll.current.height;
      preserveScroll.current = null;
      followBottom.current = isNearBottom(node);
    } else if (followBottom.current) node.scrollTo({ top: node.scrollHeight });
    lastScroll.current = { top: node.scrollTop, height: node.scrollHeight, client: node.clientHeight };
    setShowLatest(!isNearBottom(node));
  }, [messages]);

  useEffect(() => {
    const thread = threadRef.current;
    const content = threadContentRef.current;
    if (!thread || !content) return;
    // Images, charts and late result cards may grow without changing message state.
    const observer = new ResizeObserver(() => {
      if (followBottom.current) {
        thread.scrollTo({ top: thread.scrollHeight });
        lastScroll.current = { top: thread.scrollTop, height: thread.scrollHeight, client: thread.clientHeight };
      }
      setShowLatest(!isNearBottom(thread));
    });
    observer.observe(content);
    observer.observe(thread);
    return () => observer.disconnect();
  }, [curKey, isLanding]);

  async function loadOlderMessages() {
    const key = curKey;
    const before = key ? historyCursors[key] : null;
    if (!key || before == null || olderRequest.current || busy || restoring) return;
    olderRequest.current = true; setOlderLoading(true); setHistoryError(null);
    try {
      const page = await messagePage(effectiveAgentId, key, before);
      if (activeHistoryKey.current !== key) return;
      const previous = historyTurns.current.get(key) ?? [];
      const seen = new Set(previous.map(t => t.id));
      const combined = [...page.items.filter(t => !seen.has(t.id)), ...previous];
      const oldIds = new Set(turnsToMessages(previous).map(m => m.id));
      historyTurns.current.set(key, combined);
      if (threadRef.current) preserveScroll.current = { height: threadRef.current.scrollHeight, top: threadRef.current.scrollTop };
      setSessionMsgs(prev => {
        const next = new Map(prev);
        const current = next.get(key);
        if (current) next.set(key, { ...current, messages: [...turnsToMessages(combined), ...current.messages.filter(m => !oldIds.has(m.id))] });
        return next;
      });
      setHistoryCursors(prev => ({ ...prev, [key]: page.nextBefore }));
    } catch { if (activeHistoryKey.current === key) setHistoryError('加载更早消息失败，请重试'); }
    finally { olderRequest.current = false; setOlderLoading(false); }
  }

  useEffect(() => {
    if (isLanding) inputRef.current?.focus();
  }, [isLanding]);

  useEffect(() => {
    const firstUser = messages.find(m => m.role === 'user');
    onTitleRef.current?.(firstUser ? firstUser.text.replace(/\s+/g, ' ').trim().slice(0, 40) : '');
  }, [messages]);

  useEffect(() => {
    return () => {
      abortRef.current.forEach(ac => ac.abort());
    };
  }, []);

  const kbSelectionLocked = effectiveAgentId === 'modeling-agent' && !!urlSession && messages.length > 0;
  const ordinaryChat = effectiveAgentId === 'data-agent' && !selectAllGroups && selectedGroups.length === 0;
  const canSend = useMemo(
    () => !busy && !restoring && !scopeRestoring && !defaultGroupPending && !scopeNotice
      && !!effectiveAgentId && (effectiveAgentId !== 'data-agent' || webSearchAvailable !== null) && input.trim().length > 0,
    [busy, restoring, scopeRestoring, defaultGroupPending, scopeNotice, effectiveAgentId, webSearchAvailable, input],
  );

  // spec102: analysis methods run on one knowledge base whose model has a time field.
  const [analysisMethod, setAnalysisMethod] = useState<MethodChoice>('auto');
  const [analysisCaps, setAnalysisCaps] = useState<{ groupId: string; caps: AnalysisCapabilities | null } | null>(null);
  const analysisGroup = effectiveAgentId === 'data-agent' && !selectAllGroups && selectedGroups.length === 1 ? selectedGroups[0] : null;
  useEffect(() => {
    if (!analysisGroup) return;
    const ac = new AbortController();
    analysisCapabilities(analysisGroup, ac.signal)
      .then(caps => setAnalysisCaps({ groupId: analysisGroup, caps }))
      .catch(() => { if (!ac.signal.aborted) setAnalysisCaps({ groupId: analysisGroup, caps: null }); });
    return () => ac.abort();
  }, [analysisGroup]);
  const analysisDisabledReason = !analysisGroup
    ? '分析方法一次只针对一个知识库，请只选择一个知识库'
    : analysisCaps?.groupId !== analysisGroup ? '正在读取知识库信息…'
      : !analysisCaps.caps ? '暂时无法读取知识库信息'
        : analysisCaps.caps.reason;
  useEffect(() => { if (analysisDisabledReason) setAnalysisMethod('auto'); }, [analysisDisabledReason]);

  // spec103: a new conversation on one knowledge base starts with its recommended question in the
  // input. Only an empty input (or the previous recommendation) is replaced; typing wins.
  const prefilled = useRef<{ groupId: string; question: string } | null>(null);
  const freshConversation = messages.length === 0;
  useEffect(() => {
    if (!analysisGroup || !freshConversation || restoring || defaultGroupPending || automaticGroupId === analysisGroup) return;
    const ac = new AbortController();
    recommendedQuestion(analysisGroup, ac.signal).then(question => {
      if (!question || ac.signal.aborted) return;
      setInput(current => {
        if (current.trim() !== '' && (current !== prefilled.current?.question || prefilled.current.groupId === analysisGroup)) return current;
        prefilled.current = { groupId: analysisGroup, question };
        return question;
      });
    }).catch(() => undefined);
    return () => ac.abort();
  }, [analysisGroup, freshConversation, restoring, defaultGroupPending, automaticGroupId]);
  const showingRecommendation = freshConversation && !!input && input === prefilled.current?.question;

  // spec104: starter questions come from queryable knowledge bases regardless of selection.
  const onboarding = useOnboarding();
  // Milestones are recorded server-side when a turn starts; re-read once the turn has finished.
  const wasBusy = useRef(false);
  useEffect(() => {
    if (wasBusy.current && !busy) void refreshOnboarding(true);
    wasBusy.current = busy;
  }, [busy]);
  const pickStarter = (starter: OnboardingStatus['starters'][number]) => {
    chooseGroup([starter.groupId]);
    if (browseGroupId && browseGroupId !== starter.groupId) setHighlightedGroupId(starter.groupId);
    setGroupNames(prev => ({ ...prev, [starter.groupId]: starter.groupName }));
    prefilled.current = { groupId: starter.groupId, question: starter.question };
    setInput(starter.question);
    inputRef.current?.focus();
  };

  /**
   * The first question after a publish waits while the knowledge base's query engine prepares
   * (index, start, warm-up, about half a minute). The reply says so instead of a silent spinner;
   * the status is advisory and never affects the stream.
   */
  async function watchPreparation(convId: string, replyId: string, groupIds: string[], signal: AbortSignal) {
    const setPreparing = (text: string | undefined) => setSessionMsgs(prev => {
      const cur = prev.get(convId);
      if (!cur) return prev;
      const next = new Map(prev);
      next.set(convId, { ...cur, messages: cur.messages.map(m => m.id === replyId ? { ...m, preparingMessage: text } : m) });
      return next;
    });
    for (let round = 0; round < 60 && !signal.aborted; round++) {
      let phase: string | null = null;
      try {
        const states = await Promise.all(groupIds.map(id => getQueryPreparation(id)));
        phase = states.map(s => preparationPhase(s.state)).find(Boolean) ?? null;
      } catch { return; }
      if (signal.aborted) return;
      if (!phase) { if (round > 0) setPreparing(undefined); return; }
      setPreparing(`正在加载最新发布的知识库（${phase}），准备完成后继续问数…`);
      await new Promise(resolve => setTimeout(resolve, 2000));
    }
  }

  /**
   * Sends the composer text, or — from an analysis card or follow-up button (spec102) — a fixed
   * text with that turn's analysis choice. A plain send carries the composer's method once.
   */
  async function handleSend(override?: { text: string; analysis?: AnalysisMethod; analysisParams?: Record<string, unknown>; groupIds?: string[]; webSearch?: boolean }) {
    if (override ? busy || restoring || scopeRestoring || !effectiveAgentId : !canSend) return;
    followBottom.current = true;
    setShowLatest(false);
    setGroupPickerOpen(false);
    tourSignal('asked');
    const text = override ? override.text : input.trim();
    if (!override) setInput('');
    const analysis = effectiveAgentId !== 'data-agent' ? undefined
      : override ? override.analysis : analysisMethod !== 'auto' && !analysisDisabledReason ? analysisMethod : undefined;
    const analysisParams = override?.analysisParams;
    const groupIds = override?.groupIds ?? selectedGroups;
    const webSearch = effectiveAgentId === 'data-agent' && webSearchAvailable === true
      && (override?.webSearch ?? webSearchEnabled);
    if (!override) setAnalysisMethod('auto');
    const nowMs = Date.now();
    const userMsg: Message = { id: nextId(), role: 'user', text, tools: [], trace: [], knowledgeScope: { groupIds, allGroups: selectAllGroups, groupNames } };
    const webSearchRetry = effectiveAgentId === 'data-agent' && webSearchAvailable === true && !webSearch
      && explicitlyRequestsWebSearch(text) ? { text, groupIds, analysis, analysisParams } : undefined;
    const replyMsg: Message = { id: nextId(), role: 'assistant', text: '', tools: [], trace: [], pending: true, startedAtMs: nowMs, webSearchRetry };

    // Use the URL conversationId as the Map key — stable across session switches.
    let convId = urlSession;
    if (!convId) {
      convId = (typeof crypto !== 'undefined' && crypto.randomUUID)
        ? crypto.randomUUID()
        : `conv-${Date.now()}-${Math.random().toString(36).slice(2, 10)}`;
      selectionByConversation.current.set(convId, groupIds);
      allSelectionByConversation.current.set(convId, selectAllGroups);
      const next = new URLSearchParams(searchParams);
      next.set('session', convId);
      setSearchParams(next, { replace: true });
    }

    const ac = new AbortController();
    abortRef.current.set(convId, ac);
    setSessionMsgs(prev => {
      const next = new Map(prev);
      const cur = next.get(convId) ?? { messages: [], busy: false };
      next.set(convId, { messages: [...cur.messages, userMsg, replyMsg], busy: true });
      return next;
    });
    let lastToolEventSeq = -1;
    if (effectiveAgentId === 'data-agent' && !selectAllGroups && groupIds.length)
      void watchPreparation(convId, replyMsg.id, groupIds, ac.signal);

    // Bump sidebar after a short delay so the new session entry is picked up while streaming.
    // The backend creates the session synchronously before streaming starts, so 500ms is safe.
    const bumpTimer = setTimeout(() => onSessionUpdate?.(), 500);

    try {
      for await (const evt of stream(effectiveAgentId, {
        message: text,
        sessionKey: convId,
        groupIds: selectAllGroups ? undefined : groupIds,
        allGroups: selectAllGroups,
        ...(webSearch ? { webSearch: true } : {}),
        ...(analysis ? { analysis, analysisParams } : {}),
      }, ac.signal)) {
        const isToolEvent = evt.type === 'tool_call' || evt.type === 'tool_result';
        if (isToolEvent) {
          const seq = evt.seq;
          if (typeof seq !== 'number' || !Number.isSafeInteger(seq) || seq <= lastToolEventSeq) continue;
          lastToolEventSeq = seq;
        }
        if (evt.type === 'capacity') {
          setSessionMsgs(prev => {
            const cur = prev.get(convId);
            if (!cur) return prev;
            const next = new Map(prev);
            next.set(convId, { ...cur, messages: cur.messages.map(m => m.id === replyMsg.id
              ? { ...m, capacityMessage: evt.state === 'queued' ? evt.message || '排队中，正在等待执行名额…' : undefined } : m) });
            return next;
          });
        } else if (evt.type === 'scope' && evt.knowledgeScope) {
          const scope = evt.knowledgeScope;
          selectionByConversation.current.set(convId, scope.groupIds);
          allSelectionByConversation.current.set(convId, scope.allGroups);
          setGroupNames(prev => ({ ...prev, ...scope.groupNames }));
          setSessionMsgs(prev => {
            const cur = prev.get(convId);
            if (!cur) return prev;
            const next = new Map(prev);
            next.set(convId, { ...cur, messages: cur.messages.map(m => m.id === userMsg.id ? { ...m, knowledgeScope: scope } : m) });
            return next;
          });
        } else if (evt.type === 'token') {
          const chunk = evt.data ?? '';
          setSessionMsgs(prev => {
            const next = new Map(prev);
            const cur = next.get(convId);
            if (!cur) return prev;
            next.set(convId, { ...cur, messages: cur.messages.map(m => m.id === replyMsg.id ? { ...m, text: m.text + chunk } : m) });
            return next;
          });
        } else if (evt.type === 'tool_call') {
          // Skip framework-internal tools that should not appear in the UI.
          if (evt.toolName && isHiddenTool(evt.toolName)) {
            continue;
          }
          const entry: ToolEntry = {
            id: `${evt.toolName ?? 'tool'}-${Date.now()}-${Math.random().toString(36).slice(2, 7)}`,
            name: evt.toolName ?? 'tool',
            callId: evt.toolCallId,
            parentCallId: evt.parentToolCallId,
            requestId: evt.requestId,
            runId: evt.runId,
            callSeq: evt.seq,
            input: evt.toolInput,
          };
          // Text streamed before a tool call is pre-tool narration: move it into the
          // trace so the in-progress view shows the reasoning, not a half answer.
          setSessionMsgs(prev => {
            const next = new Map(prev);
            const cur = next.get(convId);
            if (!cur) return prev;
            next.set(convId, {
              ...cur,
              messages: cur.messages.map(m => {
                if (m.id !== replyMsg.id) return m;
                const trace = m.text.trim()
                  ? [...m.trace, { kind: 'text' as const, id: `${m.id}-n${m.trace.length}`, text: m.text }]
                  : [...m.trace];
                return { ...m, text: '', trace: [...trace, { kind: 'tool' as const, id: entry.id, tool: entry }], tools: [...m.tools, entry] };
              }),
            });
            return next;
          });
        } else if (evt.type === 'tool_result') {
          // Skip results for hidden tools.
          if (evt.toolName && isHiddenTool(evt.toolName)) continue;
          setSessionMsgs(prev => {
            const next = new Map(prev);
            const cur = next.get(convId);
            if (!cur) return prev;
            next.set(convId, {
              ...cur,
              messages: cur.messages.map(m => {
                if (m.id !== replyMsg.id) return m;
                const tools = [...m.tools];
                let matchedId: string | null = null;
                if (evt.toolCallId) {
                  for (let i = tools.length - 1; i >= 0; i--) {
                    if (tools[i].callId === evt.toolCallId && tools[i].result === undefined) {
                      tools[i] = {
                        ...tools[i],
                        requestId: evt.requestId,
                        runId: evt.runId,
                        result: evt.toolResult,
                        resultSeq: evt.seq,
                      };
                      matchedId = tools[i].id;
                      break;
                    }
                  }
                }
                if (matchedId) {
                  const matchedTool = tools.find(t => t.id === matchedId);
                  const trace = m.trace.map(n =>
                    n.kind === 'tool' && n.id === matchedId && matchedTool ? { ...n, tool: matchedTool } : n,
                  );
                  return { ...m, tools, trace };
                }
                const unmatched: ToolEntry = {
                  id: `${evt.toolName ?? 'tool'}-result-${evt.seq}`,
                  name: evt.toolName ?? 'tool',
                  callId: evt.toolCallId,
                  parentCallId: evt.parentToolCallId,
                  requestId: evt.requestId,
                  runId: evt.runId,
                  resultSeq: evt.seq,
                  result: evt.toolResult,
                };
                return {
                  ...m,
                  tools: [...tools, unmatched],
                  trace: [...m.trace, { kind: 'tool' as const, id: unmatched.id, tool: unmatched }],
                };
              }),
            });
            return next;
          });
        } else if (evt.type === 'done') {
          persistSession(convId);
          if (evt.groupIds) {
            selectionByConversation.current.set(convId, evt.groupIds);
            allSelectionByConversation.current.set(convId, evt.allGroups ?? false);
            if (activeHistoryKey.current === convId) {
              const restored = singleKnowledgeSelection(evt.groupIds, evt.allGroups ?? false);
              setSelectedGroups(restored.groupIds); setScopeNotice(restored.needsSelection ? SINGLE_KNOWLEDGE_NOTICE : null);
            }
          }
          setSessionMsgs(prev => {
            const next = new Map(prev);
            const cur = next.get(convId);
            if (!cur) return prev;
            next.set(convId, {
              ...cur,
              messages: cur.messages.map(m => m.id === replyMsg.id
                ? { ...m, answerId: evt.answerId, pending: false, elapsedMs: m.startedAtMs ? Date.now() - m.startedAtMs : undefined }
                : m),
              busy: false,
            });
            return next;
          });
        } else if (evt.type === 'error') {
          setSessionMsgs(prev => {
            const next = new Map(prev);
            const cur = next.get(convId);
            if (!cur) return prev;
            next.set(convId, {
              ...cur,
              messages: cur.messages.map(m => m.id === replyMsg.id
                ? { ...m, pending: false, failed: true, text: m.text + (m.text ? '\n' : '') + `[错误] ${evt.error ?? '未知错误'}`, elapsedMs: m.startedAtMs ? Date.now() - m.startedAtMs : undefined }
                : m),
              busy: false,
            });
            return next;
          });
        }
      }
      onSessionUpdate?.();
    } catch (e: unknown) {
      // Don't show error message when the stream was intentionally aborted (e.g., user clicked stop)
      const isAbort = e instanceof DOMException && e.name === 'AbortError';
      if (!isAbort) {
        const msg = e instanceof Error ? e.message : '连接中断';
        setSessionMsgs(prev => {
          const next = new Map(prev);
          const cur = next.get(convId);
          if (!cur) return prev;
          next.set(convId, {
            ...cur,
            messages: cur.messages.map(m => m.id === replyMsg.id
              ? { ...m, pending: false, failed: true, text: m.text + (m.text ? '\n' : '') + `[错误] ${msg}`, elapsedMs: m.startedAtMs ? Date.now() - m.startedAtMs : undefined }
              : m),
            busy: false,
          });
          return next;
        });
      }
    } finally {
      clearTimeout(bumpTimer);
      // A completed turn may already have been followed by another send.
      if (abortRef.current.get(convId) === ac) {
        // Every termination path releases the composer, including abort and truncated streams.
        setSessionMsgs(prev => {
          const cur = prev.get(convId);
          if (!cur) return prev;
          const next = new Map(prev);
          next.set(convId, { ...cur, busy: false, messages: cur.messages.map(m =>
            m.id === replyMsg.id && m.pending
              ? { ...m, pending: false, interrupted: ac.signal.aborted,
                  elapsedMs: m.startedAtMs ? Date.now() - m.startedAtMs : undefined }
              : m) });
          return next;
        });
        abortRef.current.delete(convId);
      }
      inputRef.current?.focus();
    }
  }

  function handleKeyDown(e: React.KeyboardEvent<HTMLTextAreaElement>) {
    if (isSendKey({ key: e.key, shiftKey: e.shiftKey, isComposing: e.nativeEvent.isComposing, keyCode: e.nativeEvent.keyCode }, composing.current)) {
      e.preventDefault();
      handleSend();
    }
  }

  useEffect(() => {
    const textarea = inputRef.current;
    if (!textarea) return;
    const minimum = isLanding ? 84 : 48;
    textarea.style.height = '0px';
    const height = Math.min(200, Math.max(minimum, textarea.scrollHeight));
    textarea.style.height = `${height}px`;
    textarea.style.overflowY = textarea.scrollHeight > 200 ? 'auto' : 'hidden';
  }, [input, isLanding, curKey]);

  const suggestionGroup = !kbFrozen && !scopeRestoring ? analysisGroup : null;
  const [suggestionModel, setSuggestionModel] = useState<KnowledgeBaseBrowse | null>(null);
  const [suggestionCaret, setSuggestionCaret] = useState<number | null>(null);
  const [suggestionIndex, setSuggestionIndex] = useState(0);
  useEffect(() => {
    let active = true;
    setSuggestionModel(null);
    setSuggestionCaret(null);
    if (suggestionGroup) {
      void getKnowledgeBaseBrowse(suggestionGroup).then(model => {
        if (active) setSuggestionModel(model);
      }).catch(() => {});
    }
    return () => { active = false; };
  }, [suggestionGroup]);

  const suggestionSnapshot = useMemo(() => suggestionModel ? publishedSnapshot(suggestionModel) : null, [suggestionModel]);
  const prefix = suggestionCaret === null ? '' : input.slice(0, suggestionCaret);
  const fragment = prefix.match(/[\p{L}\p{N}_]+$/u)?.[0].slice(-32) ?? '';
  const suggestions = !busy && !restoring && fragment && suggestionModel?.id === suggestionGroup
    && suggestionModel.publishedVersion > 0 && suggestionSnapshot
    ? suggestionSnapshot.models.flatMap(model => model.columns.flatMap(column => {
        const label = column.displayName || column.name;
        const terms = [label, column.name, ...(column.synonyms ?? [])];
        const match = Array.from({ length: fragment.length }, (_, i) => fragment.slice(i))
          .find(suffix => terms.some(term => typeof term === 'string' && term.toLowerCase().startsWith(suffix.toLowerCase())));
        if (!match || match === label) return [];
        const metric = roleOf(model, column, suggestionSnapshot.relations).role === 'MEASURE';
        return [{ model: model.name, field: column.name, label, match, kind: metric ? '指标' : '维度' }];
      })).sort((left, right) => right.match.length - left.match.length).slice(0, 8)
    : [];
  const activeSuggestion = suggestions[suggestionIndex] ?? suggestions[0];
  function insertSuggestion(item: (typeof suggestions)[number]) {
    if (suggestionCaret === null) return;
    const start = suggestionCaret - item.match.length;
    setInput(input.slice(0, start) + item.label + input.slice(suggestionCaret));
    setSuggestionCaret(null);
    requestAnimationFrame(() => {
      inputRef.current?.focus();
      inputRef.current?.setSelectionRange(start + item.label.length, start + item.label.length);
    });
  }

  const composerContent = (
    <>
      <textarea
        ref={inputRef}
        style={{ ...S.textarea, ...(isLanding ? { minHeight: 84, fontSize: 15 } : {}) }}
        value={input}
        aria-autocomplete="list"
        aria-controls={suggestions.length ? 'chat-field-suggestions' : undefined}
        aria-activedescendant={activeSuggestion ? `chat-field-option-${suggestions.indexOf(activeSuggestion)}` : undefined}
        onChange={e => {
          setInput(e.target.value);
          setSuggestionCaret(composing.current ? null : e.target.selectionStart);
          setSuggestionIndex(0);
        }}
        onKeyDown={event => {
          if (!composing.current && !event.nativeEvent.isComposing && activeSuggestion) {
            if (event.key === 'ArrowDown' || event.key === 'ArrowUp') {
              event.preventDefault();
              const step = event.key === 'ArrowDown' ? 1 : -1;
              setSuggestionIndex((suggestions.indexOf(activeSuggestion) + step + suggestions.length) % suggestions.length);
              return;
            }
            if (event.key === 'Enter' && !event.shiftKey) {
              event.preventDefault();
              insertSuggestion(activeSuggestion);
              return;
            }
            if (event.key === 'Escape') {
              event.preventDefault();
              setSuggestionCaret(null);
              return;
            }
          }
          if (event.key.startsWith('Arrow') || event.key === 'Home' || event.key === 'End') setSuggestionCaret(null);
          handleKeyDown(event);
        }}
        onClick={() => setSuggestionCaret(null)}
        onCompositionStart={() => { composing.current = true; setSuggestionCaret(null); }}
        onCompositionEnd={event => {
          composing.current = false;
          setSuggestionCaret(event.currentTarget.selectionStart);
          setSuggestionIndex(0);
        }}
        onBlur={() => { composing.current = false; setSuggestionCaret(null); }}
        placeholder={restoring ? '加载会话…' : ordinaryChat ? '输入问题；选择知识库后可查询数据…' : METHOD_PLACEHOLDERS[analysisMethod] ?? '输入查询、分析、预测数据问题…'}
        disabled={restoring}
      />
      {suggestions.length > 0 && <div className="da-field-suggestions" id="chat-field-suggestions" role="listbox" aria-label="指标和维度">
        {suggestions.map((item, index) => <button key={`${item.model}:${item.field}`} type="button"
          id={`chat-field-option-${index}`} role="option" tabIndex={-1} aria-selected={item === activeSuggestion}
          onMouseDown={event => event.preventDefault()} onClick={() => insertSuggestion(item)}>
          <strong>{item.label}</strong><span>{item.kind} · {item.model}</span>
        </button>)}
      </div>}
      {showingRecommendation && (
        <div style={{ fontSize: 12, color: 'var(--da-text-muted)', padding: '0 2px 6px' }}>
          推荐问题，可直接发送或修改
        </div>
      )}
      <div className="da-chat-composer-bar" style={S.composerBar}>
        <div ref={groupPickerRef} style={{ position: 'relative' }}>
          <div className={browseGroupId && onBrowseKnowledge ? 'da-kb-combo' : undefined}>
          {browseGroupId && highlightedGroupId === browseGroupId && (
            <span
              key={browseGroupId}
              aria-hidden="true"
              className="da-kb-switch-highlight"
              onAnimationEnd={() => setHighlightedGroupId(null)}
            />
          )}
          {browseGroupId && onBrowseKnowledge && <button type="button" className="da-kb-view" data-tooltip="查看知识库详情" aria-label="查看知识库详情" aria-expanded={browsingKnowledgeId === browseGroupId} aria-controls="chat-knowledge-data" onClick={() => { setGroupPickerOpen(false); onBrowseKnowledge(browsingKnowledgeId === browseGroupId ? null : browseGroupId); }}><Icon name="book" size="sm" /></button>}
          <button
            type="button"
            className={`da-kb-select${!kbFrozen && (selectedGroups.length || selectAllGroups || selectedOntology) ? ' is-selected' : ''}${groupPickerOpen ? ' is-open' : ''}`}
            onClick={() => {
              if (kbFrozen) setChatMode('kb');
              else if (groupPickerOpen) setGroupPickerOpen(false);
              else openGroupPicker();
            }}
            disabled={kbSelectionLocked || restoring || scopeRestoring || busy}
            aria-expanded={groupPickerOpen}
            aria-controls="chat-knowledge-picker"
            title={kbSelectionLocked ? '建模会话使用当前知识库' : busy ? '回答完成后可调整知识库' : kbFrozen ? '点击切换回知识库模式' : '最多选一个知识库；未选时仅普通聊天'}
          >
            {!(browseGroupId && onBrowseKnowledge) && <span className="da-kb-select-icon"><Icon name="book" size="sm" /></span>}
            <span className="da-kb-select-label">
            {selectedOntology
              ? '知识库'
              : selectAllGroups ? '全部知识库'
                : selectedGroups.length > 1 ? '知识库'
                  : selectedGroups.length ? groupNames[selectedGroups[0]] || '已选知识库'
                  : defaultGroupPending ? '正在选择知识库…' : '选择知识库'}</span>
            {!kbFrozen && !selectAllGroups && selectedGroups.length === 1 && groupModes[selectedGroups[0]] === 'CALIBER' && (
              <span className="da-kb-mode-badge is-caliber" title="口径问数：严格按已发布口径回答">口径</span>
            )}
            {!kbFrozen && !selectAllGroups && selectedGroups.length > 1 && <span className="da-kb-select-count">{selectedGroups.length}</span>}
            {selectAllGroups && <span className="da-kb-select-count">全选</span>}
            <span className="da-kb-select-chevron"><Icon name="chevron" size="sm" /></span>
          </button>
          </div>
          {groupPickerOpen && createPortal(
            <div ref={groupPopoverRef} id="chat-knowledge-picker" className="da-kb-picker" style={groupPickerPosition} role="dialog" aria-label="选择本轮知识库" onKeyDown={e => { if (e.key === 'Escape') { setGroupPickerOpen(false); groupPickerRef.current?.querySelector<HTMLButtonElement>('[aria-controls="chat-knowledge-picker"]')?.focus(); } }}>
              {scopeNotice && <div className="da-small" role="alert" style={{ padding: 8, color: 'var(--da-danger)' }}>{scopeNotice}</div>}
              <div className="da-kb-picker-heading"><span>查询范围</span><small>单知识库</small></div>
              <div className="da-kb-picker-search"><Icon name="search" size="sm" /><input autoFocus aria-label="搜索可使用的知识库" placeholder="搜索知识库" value={groupSearch} onChange={e => { setGroupSearch(e.target.value); setGroupPage(0); }} /></div>
              {groupError && <div className="da-small" role="alert" style={{ padding: 8, color: 'var(--da-danger)' }}>{groupError}</div>}
              <div className="da-kb-picker-list">
              {!groupLoading && groups.map(g => (
                <label key={g.id} className={`da-kb-picker-item${selectAllGroups || selectedGroups.includes(g.id) ? ' is-checked' : ''}`}>
                  <input
                    type="radio"
                    name="chat-knowledge-scope"
                    checked={g.canQuery && (selectAllGroups || selectedGroups.includes(g.id))}
                    disabled={!g.canQuery || selectAllGroups}
                    onChange={e => {
                      if (e.target.checked) chooseGroup([g.id]);
                    }}
                  />
                  <span className="da-kb-picker-item-icon"><Icon name="book" size="sm" /></span>
                  <span className="da-kb-picker-item-text">
                    <span className="da-kb-picker-item-name">
                      {g.name}
                      {g.mode === 'CALIBER' && <span className="da-kb-mode-badge is-caliber">口径</span>}
                    </span>
                    <small>创建人：{g.ownerUsername}</small>
                  </span>
                </label>
              ))}
              {groupLoading && <div className="da-small" style={{ padding: 8 }}>加载中…</div>}
              {!groupLoading && groupTotal > 20 && <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 8, padding: 8 }}>
                <button className="da-btn da-btn-sm" disabled={groupPage === 0} onClick={() => setGroupPage(p => p - 1)}>上一页</button><span className="da-small">{groupPage + 1} / {Math.ceil(groupTotal / 20)}</span><button className="da-btn da-btn-sm" disabled={(groupPage + 1) * 20 >= groupTotal} onClick={() => setGroupPage(p => p + 1)}>下一页</button>
              </div>}
              {!groupLoading && groups.length === 0 && (
                <div className="da-small" style={{ padding: 6 }}>
                  暂无知识库
                </div>
              )}
              </div>
              <div className="da-kb-picker-footer">
                <button className="da-kb-picker-clear" onClick={() => chooseGroup([])}>清空选择</button>
                <span>{selectAllGroups ? '全部可用' : selectedGroups.length ? `已选 ${selectedGroups.length} 个` : '普通聊天'}</span>
                <button className="da-btn da-btn-primary da-btn-sm" onClick={() => setGroupPickerOpen(false)}>完成</button>
              </div>
            </div>
          , document.body)}
        </div>
        {effectiveAgentId === 'data-agent' && (
          <button type="button"
            className={`da-kb-select da-web-search${webSearchEnabled ? ' is-selected' : ''}`}
            aria-pressed={webSearchEnabled}
            disabled={webSearchAvailable !== true}
            title={webSearchAvailable === null ? '正在检查联网搜索'
              : !webSearchAvailable ? '联网搜索暂不可用'
                : '开关保持当前状态。开启时，之后发送的消息允许联网，公开搜索词会发送给 DeepSeek。'}
            onClick={() => setWebSearchPreference(enabled => !enabled)}
          >
            <Icon name="globe" size="sm" />
            <span>{webSearchAvailable === false ? '联网搜索不可用' : '联网搜索'}</span>
          </button>
        )}
        {scopeNotice && <button className="da-btn da-btn-sm" onClick={openGroupPicker}>重新选择知识库</button>}
        {effectiveAgentId === 'data-agent' && !ordinaryChat && (
          <span className="da-chat-composer-analysis">
            <AnalysisMenu value={analysisMethod} onChange={setAnalysisMethod} disabledReason={analysisDisabledReason}
              disabled={busy || restoring} />
          </span>
        )}
        <button
          className="da-composer-submit"
          data-state={busy ? 'stop' : 'send'}
          aria-label={busy ? '停止生成' : '发送'}
          data-tooltip={busy ? '停止生成' : '发送'}
          data-tour="chat-send"
          onClick={busy && curKey ? () => abortRef.current.get(curKey)?.abort() : () => handleSend()}
          disabled={!busy && !canSend}
        >
          <span className="da-composer-submit-face">{busy ? <Icon name="stop" /> : <Icon name="arrowUp" />}</span>
        </button>
      </div>
    </>
  );

  const starters = useMemo(() => uniqueStarterQuestions(onboarding?.starters ?? []), [onboarding?.starters]);

  if (isLanding) {
    return (
      <div style={{ ...S.root, background: 'transparent' }}>
        <div className={`da-landing-wrap${onboarding?.stage === 'full' ? ' has-guide' : ''}`}>
          <div className="da-landing-greeting">
            <div className="da-landing-brand">
              <Brand />
              <span className="da-landing-brand-caption">你的大数据智囊团</span>
            </div>
            <h1 className="da-landing-title">{landingGreeting(greetingProfile?.token === token ? greetingProfile.displayName : undefined)}</h1>
            <p aria-live="polite">{browseGroupId
              ? groupNames[browseGroupId] ? `今天想了解「${groupNames[browseGroupId]}」里的什么数据？` : '今天想了解当前知识库里的什么数据？'
              : '选择知识库，用自然语言查询数据、分析变化或生成报告'}</p>
          </div>
          <div className="da-composer-glow">
            <div className="da-composer-shell da-composer">
              {composerContent}
            </div>
          </div>
          {agentId === 'data-agent' ? onboarding && <>
            {onboarding.stage === 'full' && <OnboardingChecklist status={onboarding}
              onAsk={starters.length ? () => pickStarter(starters[0]) : () => inputRef.current?.focus()} />}
            {onboarding.queryable || starters.length > 0
              ? <StarterQuestions starters={starters} onPick={pickStarter} />
              : onboarding.stage !== 'full' && <NoKnowledgeBaseNotice unpublished={onboarding.unpublished} />}
          </> : <LandingExamples />}
        </div>
      </div>
    );
  }

  return (
    <div style={S.root}>
      <div className="da-chat-thread-region">
      <div style={S.thread} ref={threadRef} onScroll={e => {
        const node = e.currentTarget;
        const previous = lastScroll.current;
        // Content removal or a larger viewport can clamp scrollTop without user input.
        if (node.scrollTop < previous.top - 1 && node.scrollHeight >= previous.height && node.clientHeight <= previous.client) followBottom.current = false;
        else if (isNearBottom(node)) followBottom.current = true;
        lastScroll.current = { top: node.scrollTop, height: node.scrollHeight, client: node.clientHeight };
        setShowLatest(!isNearBottom(node));
        if (e.currentTarget.scrollTop < 80 && !historyError) void loadOlderMessages();
      }}>
        <div style={S.threadInner} ref={threadContentRef}>
        {historyError && <div role="alert">{historyError}</div>}
        {curKey && historyCursors[curKey] != null && <button className="da-btn da-btn-ghost da-btn-sm"
          disabled={olderLoading || busy} onClick={() => void loadOlderMessages()}>
          {olderLoading ? '加载中…' : '加载更早消息'}</button>}
        {restoring && messages.length === 0 && (
          <div style={{ display: 'flex', flexDirection: 'column', gap: 14, maxWidth: '70%' }}>
            <div className="da-skeleton da-skeleton-block" style={{ width: '45%' }} />
            <div className="da-skeleton da-skeleton-block" style={{ width: '80%', alignSelf: 'flex-end' }} />
            <div className="da-skeleton da-skeleton-block" style={{ width: '65%' }} />
          </div>
        )}
        {!restoring && messages.length === 0 && curKey && (
          <EmptyIllustration
            variant="doc"
            caption="开始一段新对话；输入 /reset 可清空当前会话"
          />
        )}
        {messages.map((m, idx) => {
          const prevUserQuestion = m.role === 'assistant'
            ? [...messages.slice(0, idx)].reverse().find(prev => prev.role === 'user')?.text
            : undefined;
          const { trace, answer: visuals, charts, summary } = splitToolRender(m, onInspect, prevUserQuestion);
          const failure = m.failed ? splitFailedAnswer(m.text) : null;
          const answerText = failure ? failure.answer : m.text;
          const webSources = m.pending || m.failed ? [] : citedWebSources(answerText, m.tools);
          const queryFiles = m.pending ? [] : queryDataFiles(m.tools.map(t => t.result));
          const hasPythonResults = !m.pending && m.tools.some(t => t.name === 'run_python' && t.result);
          // A chart the text cites is drawn where it is cited, not again below the answer.
          const cited = citedChartIds(normalizeChartReferences(answerText ?? '', charts.keys()));
          const inlineCharts = new Map([...charts].filter(([id]) => cited.has(id)));
          const inline = new Set(inlineCharts.values());
          const answer = visuals.filter(v => !inline.has(v));
          return (
            <div
              key={m.id}
              className={`da-bubble-row ${m.role === 'user' ? 'user' : 'agent'} da-enter`}
            >
              {m.role === 'user' ? (
                <div className="da-user-turn"><div className="da-bubble user">{m.text}</div><KnowledgeScopeLabel scope={m.knowledgeScope} /></div>
              ) : (
                <div className="da-agent-turn">
                  <div className="da-agent-header">
                    <Brand className="da-agent-brand" />
                  </div>
                  <TaskTrace
                    interrupted={m.interrupted}
                    running={!!m.pending}
                    active={trace.length > 0}
                    hasError={!!m.failed}
                    hadToolErrors={m.tools.some(t => t.result?.startsWith('error:') === true)}
                    stepCount={summary.stepCount}
                    recoveredRetryCount={summary.recoveredRetryCount}
                    unrecoveredErrorCount={summary.unrecoveredErrorCount}
                    elapsedMs={m.elapsedMs}
                  >
                    {trace}
                  </TaskTrace>
                  <div className="da-answer">
                    {answerText
                      ? <AnswerContent
                          charts={inlineCharts}
                          resolveImage={answerText.includes('![') ? pythonImageResolver(m.tools) : undefined}
                        >{answerText}</AnswerContent>
                      : m.pending
                        ? m.capacityMessage || m.preparingMessage
                          ? <div role="status" style={{ color: 'var(--da-text-muted)', fontSize: 14 }}>{m.capacityMessage || m.preparingMessage}</div>
                          : <div className="da-typing"><span /><span /><span /></div>
                        : null}
                    {failure && <ErrorNotice error={failure.error} context="chat" />}
                    {m.webSearchRetry && !m.pending && !m.failed && m.id === messages[messages.length - 1]?.id
                      && webSearchAvailable === true && (
                      <button type="button" className="da-btn da-btn-sm" disabled={busy || scopeRestoring}
                        onClick={() => m.webSearchRetry && handleSend({ ...m.webSearchRetry, webSearch: true })}>
                        仅本次联网重试
                      </button>
                    )}
                    {webSources.length > 0 && (
                      <details className="da-web-sources">
                        <summary>网页来源（{webSources.length}）</summary>
                        <ul>{webSources.map(source => (
                          <li key={source.url}><a href={source.url} target="_blank" rel="noreferrer">{source.title}</a></li>
                        ))}</ul>
                      </details>
                    )}
                    {answer}
                    {!m.pending && (queryFiles.length > 0 || hasPythonResults) && (
                      <div className="da-answer-artifacts">
                        <QueryDataDownloads files={queryFiles} />
                        {hasPythonResults && <PythonArtifactsPanel tools={m.tools} onInspect={onInspect} />}
                      </div>
                    )}
                    {agentId === 'data-agent' && !m.pending && (() => {
                      // spec102: an analysis proposal renders as its card; other answers may get
                      // follow-up analyses chosen by a fixed rule on their last query result.
                      const proposal = [...m.tools].reverse().find(t => t.name === 'propose_analysis' && t.result && !t.result.startsWith('error:'));
                      const latest = m.id === messages[messages.length - 1]?.id;
                      if (proposal) return (<>
                        <AnalysisParamsCard input={proposal.input} disabled={busy || !latest}
                          onStart={(method, params) => handleSend({ text: `按确认的参数开始${ANALYSIS_NAMES[method]}`, analysis: method, analysisParams: params })}
                          onCancel={() => handleSend({ text: '不做分析，按普通问数回答我上面的问题' })} />
                        {latest && <OnboardingTip tip="analysis_params">参数已按你的问题预填。不确定时直接点“开始分析”，结果里会说明用了哪些参数。</OnboardingTip>}
                      </>);
                      if (m.failed || !curKey) return null;
                      const methods = analysisSuggestions(m.tools);
                      return <>
                        <AnalysisFollowUps methods={methods} disabled={busy || !!analysisDisabledReason}
                          onPick={method => handleSend({ text: `对上面的结果做${ANALYSIS_NAMES[method]}`, analysis: method })} />
                        {latest && methods.length > 0 && !analysisDisabledReason && <OnboardingTip tip="follow_ups">想知道为什么变化、有没有异常或未来走势？点上面的按钮，确认参数后即可继续分析并生成图表。</OnboardingTip>}
                      </>;
                    })()}
                    {!m.pending && !m.failed && answerText.trim() && (
                      agentId === 'data-agent' && curKey && m.text.trim()
                        && !m.tools.some(t => (t.name === 'propose_analysis' || t.name === 'suggest_dashboard' || t.name === 'suggest_modeling_update') && t.result && !t.result.startsWith('error:'))
                        ? <AnswerFeedback agentId={agentId} session={curKey} answerId={m.answerId} text={m.text}
                            analysis={m.tools.some(t => t.result?.includes('"queryType":"ANALYSIS"') === true)}
                            copyAction={<CopyAnswerButton text={answerText} />} />
                        : <div className="da-answer-tools"><CopyAnswerButton text={answerText} /></div>
                    )}
                  </div>
                </div>
              )}
            </div>
          );
        })}
        </div>
      </div>
      {showLatest && <div className="da-chat-jump"><button type="button" className="da-chat-jump-button" aria-label="回到最新" onClick={() => {
        followBottom.current = true;
        threadRef.current?.scrollTo({ top: threadRef.current.scrollHeight });
        setShowLatest(false);
      }}><Icon name="arrowDown" /></button><span className="da-chat-jump-hint" aria-hidden="true">回到最新</span></div>}
      </div>
      <div style={S.composerWrap} className="da-composerwrap">
        <div className="da-composer-glow">
          <div className="da-composer-shell da-composer">
            {composerContent}
          </div>
        </div>
      </div>
    </div>
  );
}
