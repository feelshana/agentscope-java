import React, { lazy, Suspense, useCallback, useEffect, useRef, useState } from 'react';
import { useOutletContext } from 'react-router-dom';
import { ACTIVE_AGENT_ID } from '../api/activeAgent';
import ChatHeader from '../components/ChatHeader';
import ChatPanel from '../components/ChatPanel';
import ToolInspector from '../components/ToolInspector';
import { toast } from '../components/Toast';
import { ToolInspectPayload } from '../components/ToolCallBlock';
import { ShellOutletContext } from '../components/EditTierGate';
import { knowledgePath, modelingPath, openKnowledgeWorkspace } from './configure/knowledgeWorkspaceRoutes';
import '../components/KnowledgeDataPanel.css';

const KnowledgeDataPanel = lazy(() => import('../components/KnowledgeDataPanel'));

const PANEL_MIN = 300;

export default function ChatPage() {
  const ctx = useOutletContext<ShellOutletContext>();
  const [title, setTitle] = useState('');
  const [inspectorId, setInspectorId] = useState<string | null>(null);
  const [inspectorPayload, setInspectorPayload] = useState<ToolInspectPayload | null>(null);
  const [panelW, setPanelW] = useState(420);
  const [knowledgeId, setKnowledgeId] = useState<string | null>(null);
  const dragging = useRef(false);

  const onMouseMove = useCallback((e: MouseEvent) => {
    if (!dragging.current) return;
    const max = Math.round(window.innerWidth * 0.6);
    const w = window.innerWidth - e.clientX;
    setPanelW(Math.max(PANEL_MIN, Math.min(max, w)));
  }, []);

  const stopDrag = useCallback(() => { dragging.current = false; }, []);

  useEffect(() => {
    window.addEventListener('mousemove', onMouseMove);
    window.addEventListener('mouseup', stopDrag);
    return () => {
      window.removeEventListener('mousemove', onMouseMove);
      window.removeEventListener('mouseup', stopDrag);
    };
  }, [onMouseMove, stopDrag]);

  const handleInspect = useCallback((t: ToolInspectPayload) => {
    setKnowledgeId(null);
    setInspectorId(prev => {
      if (prev === t.id) {
        setInspectorPayload(null);
        return null;
      }
      setInspectorPayload(t);
      return t.id;
    });
  }, []);

  const handleToolResolved = useCallback((t: ToolInspectPayload | null) => {
    setInspectorPayload(t);
  }, []);

  const browseKnowledge = useCallback((id: string | null) => {
    setKnowledgeId(id);
    if (id) { setInspectorId(null); setInspectorPayload(null); }
  }, []);
  const closeKnowledge = useCallback(() => {
    setKnowledgeId(null);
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
      <div className="da-chat-page-body">
        <div className="da-chat-main-pane">
          <ChatPanel
            agentId={ACTIVE_AGENT_ID}
            onSessionUpdate={ctx.bumpSidebar}
            onTitle={setTitle}
            onInspect={handleInspect}
            inspectorId={inspectorId}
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
        {inspectorPayload && (
          <>
            <div
              className="da-tool-panel-divider"
              title="拖动调整宽度"
              onMouseDown={() => { dragging.current = true; }}
              style={{
                width: 5, flexShrink: 0, cursor: 'col-resize',
                borderLeft: '1px solid var(--da-border)',
                background: 'transparent',
              }}
            />
            <div className="da-tool-panel-host" style={{
              width: panelW, flexShrink: 0, minHeight: 0,
              background: 'var(--da-surface)',
              borderLeft: '1px solid var(--da-border)',
            }}>
              <ToolInspector
                tool={inspectorPayload}
                onClose={() => { setInspectorId(null); setInspectorPayload(null); }}
              />
            </div>
          </>
        )}
      </div>
    </div>
  );
}
