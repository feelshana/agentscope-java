import React, { lazy, Suspense, useCallback, useEffect, useLayoutEffect, useRef, useState } from 'react';
import { useOutletContext, useSearchParams } from 'react-router-dom';
import { ACTIVE_AGENT_ID } from '../api/activeAgent';
import ChatHeader from '../components/ChatHeader';
import ChatPanel from '../components/ChatPanel';
import ToolInspector from '../components/ToolInspector';
import { SourcePanel, type SourceDetail } from '../components/CitedAnswer';
import { toast } from '../components/Toast';
import { ToolInspectPayload } from '../components/ToolCallBlock';
import { ShellOutletContext } from '../components/EditTierGate';
import { knowledgePath, modelingPath, openKnowledgeWorkspace } from './configure/knowledgeWorkspaceRoutes';
import '../components/KnowledgeDataPanel.css';

const KnowledgeDataPanel = lazy(() => import('../components/KnowledgeDataPanel'));

const PANEL_MIN = 300;
type DetailPane = { kind: 'tool'; tool: ToolInspectPayload }
  | { kind: 'source'; detail: SourceDetail }
  | { kind: 'knowledge'; groupId: string };

export default function ChatPage() {
  const ctx = useOutletContext<ShellOutletContext>();
  const [title, setTitle] = useState('');
  const [pane, setPane] = useState<DetailPane | null>(null);
  const session = useSearchParams()[0].get('session');
  const inspector = pane?.kind === 'tool' ? pane.tool : null;
  const source = pane?.kind === 'source' ? pane.detail : undefined;
  const knowledgeId = pane?.kind === 'knowledge' ? pane.groupId : null;
  const [panelW, setPanelW] = useState(420);
  const dragging = useRef(false);
  const anchor = useRef<{ trigger: HTMLButtonElement; thread: HTMLElement; top: number } | null>(null);

  useLayoutEffect(() => { anchor.current = null; setPane(null); }, [session]);

  // Reflow can push the selected figure out of view. Don't jump back to a
  // citation the reader has already scrolled away from.
  const rememberPosition = useCallback((trigger?: HTMLButtonElement) => {
    anchor.current = null;
    const thread = trigger?.closest<HTMLElement>('.da-chat-scroll');
    if (!trigger || !thread) return;
    const rect = trigger.getBoundingClientRect();
    const bounds = thread.getBoundingClientRect();
    if (rect.bottom > bounds.top && rect.top < bounds.bottom) {
      anchor.current = { trigger, thread, top: rect.top };
    }
  }, []);

  useLayoutEffect(() => {
    const a = anchor.current;
    if (!dragging.current) anchor.current = null;
    if (!a?.trigger.isConnected) return;
    const bounds = a.thread.getBoundingClientRect();
    const rect = a.trigger.getBoundingClientRect();
    const top = Math.max(bounds.top, Math.min(a.top, bounds.bottom - rect.height - 20));
    a.thread.scrollTop += rect.top - top;
    a.trigger.scrollIntoView({ block: 'nearest', inline: 'nearest' });
  }, [source, panelW]);

  const onMouseMove = useCallback((e: MouseEvent) => {
    if (!dragging.current) return;
    const max = Math.round(window.innerWidth * 0.6);
    const w = window.innerWidth - e.clientX;
    setPanelW(Math.max(PANEL_MIN, Math.min(max, w)));
  }, []);

  const stopDrag = useCallback(() => {
    if (dragging.current) anchor.current = null;
    dragging.current = false;
  }, []);

  useEffect(() => {
    window.addEventListener('mousemove', onMouseMove);
    window.addEventListener('mouseup', stopDrag);
    window.addEventListener('blur', stopDrag);
    return () => {
      window.removeEventListener('mousemove', onMouseMove);
      window.removeEventListener('mouseup', stopDrag);
      window.removeEventListener('blur', stopDrag);
    };
  }, [onMouseMove, stopDrag]);

  const handleInspect = useCallback((t: ToolInspectPayload) => {
    setPane(prev => prev?.kind === 'tool' && prev.tool.id === t.id ? null : { kind: 'tool', tool: t });
  }, []);

  const handleToolResolved = useCallback((t: ToolInspectPayload | null) => {
    setPane(prev => prev?.kind === 'tool' && prev.tool.id === t?.id ? { kind: 'tool', tool: t } : prev);
  }, []);

  const inspectSource = useCallback((detail: SourceDetail) => {
    rememberPosition(detail.trigger);
    setPane(prev => prev?.kind === 'source' && prev.detail.trigger === detail.trigger ? null : { kind: 'source', detail });
  }, [rememberPosition]);
  const closeSource = useCallback(() => {
    rememberPosition(source?.trigger);
    setPane(null);
    source?.trigger.focus({ preventScroll: true });
  }, [source, rememberPosition]);
  const browseKnowledge = useCallback((id: string | null) => {
    setPane(id ? { kind: 'knowledge', groupId: id } : null);
  }, []);
  const closeKnowledge = useCallback(() => {
    setPane(null);
    requestAnimationFrame(() => document.querySelector<HTMLButtonElement>('.da-kb-view')?.focus({ preventScroll: true }));
  }, []);

  const openKnowledgeDatasets = (groupId: string) => {
    if (!openKnowledgeWorkspace(`${knowledgePath(groupId)}?section=datasets`)) {
      toast('浏览器未能打开新标签页，请允许弹出窗口后重试。');
    }
  };

  const openKnowledgeModeling = (groupId: string, mode?: 'CALIBER' | 'NORMAL') => {
    const asset = mode === 'CALIBER' ? 'calibers' : 'semantic';
    if (!openKnowledgeWorkspace(`${modelingPath(groupId)}?asset=${asset}&mode=board`)) {
      toast('浏览器未能打开新标签页，请允许弹出窗口后重试。');
    }
  };

  return (
    <div style={{ display: 'flex', flexDirection: 'column', height: '100%', minHeight: 0 }}>
      <ChatHeader title={title} />
      <div className={`da-chat-page-body${source ? ' has-source' : ''}`}>
        <div className="da-chat-main-pane">
          <ChatPanel
            agentId={ACTIVE_AGENT_ID}
            onSessionUpdate={ctx.bumpSidebar}
            onTitle={setTitle}
            onInspect={handleInspect}
            inspectorId={inspector?.id}
            activeSource={source}
            onSource={inspectSource}
            onToolResolved={handleToolResolved}
            onBrowseKnowledge={browseKnowledge}
            browsingKnowledgeId={knowledgeId}
          />
        </div>
        {knowledgeId && (
          <div className="da-knowledge-panel-host">
            <Suspense fallback={<div className="kdp-state" role="status">加载分析主题面板…</div>}>
              <KnowledgeDataPanel key={knowledgeId} groupId={knowledgeId} onClose={closeKnowledge}
                onOpenDatasets={() => openKnowledgeDatasets(knowledgeId)}
                onOpenModeling={mode => openKnowledgeModeling(knowledgeId, mode)} />
            </Suspense>
          </div>
        )}
        {(inspector || source) && (
          <>
            <div
              className="da-tool-panel-divider"
              title="拖动调整宽度"
              onMouseDown={event => {
                if (event.button !== 0) return;
                // Native drag selection would select the conversation and scroll it away.
                event.preventDefault();
                rememberPosition(source?.trigger);
                dragging.current = true;
              }}
              style={{
                width: 5, flexShrink: 0, cursor: 'col-resize',
                borderLeft: '1px solid var(--da-border)',
                background: 'transparent',
              }}
            />
            <div className={source ? 'da-source-host' : 'da-tool-panel-host'} style={{
              width: panelW, flexShrink: 0, minHeight: 0,
              background: 'var(--da-surface)',
              borderLeft: '1px solid var(--da-border)',
            }}>
              {source && <SourcePanel key={JSON.stringify([source.answerId, source.view, source.view === 'citation' && source.index])}
                detail={source} onClose={closeSource} />}
              {inspector && <ToolInspector tool={inspector} onClose={() => setPane(null)} />}
            </div>
          </>
        )}
      </div>
    </div>
  );
}
