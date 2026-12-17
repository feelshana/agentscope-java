import React from 'react';
import { useSearchParams } from 'react-router-dom';
import { useHistoryState } from './SessionState';
import { SessionActions } from './SessionActions';
import { ShellNavigationToggle } from './ShellNavigation';

export interface ChatHeaderProps {
  /** Current conversation title (first user question); empty for a new conversation. */
  title: string;
}

/**
 * Conversation header: shows the current conversation title (blank "新对话" until the first
 * question). Session IDs stay in the URL for routing and are not shown as page content.
 */
export default function ChatHeader({ title }: ChatHeaderProps) {
  const [params] = useSearchParams();
  const id = params.get('session');
  const state = useHistoryState();
  const entry = id ? state.meta[id] : null;
  return (
    <div className="da-chat-header" style={S.root}>
      <ShellNavigationToggle />
      {id ? <SessionActions key={id} header id={id} title={entry?.title || title || '新对话'} pinned={!!entry?.pinned} />
        : <span style={S.title}>新对话</span>}
    </div>
  );
}

const S: Record<string, React.CSSProperties> = {
  root: {
    display: 'flex',
    alignItems: 'center',
    gap: 12,
    height: 'var(--da-shell-header-height)',
    boxSizing: 'border-box',
    padding: '0 24px',
    borderBottom: '1px solid var(--da-border)',
    backdropFilter: 'blur(8px)',
    WebkitBackdropFilter: 'blur(8px)',
    flexShrink: 0,
  },
  titleBlock: { display: 'flex', flexDirection: 'column', minWidth: 0, flex: 1 },
  title: {
    fontSize: 16,
    fontWeight: 600,
    lineHeight: '24px',
    color: 'var(--da-text)',
    letterSpacing: '-0.01em',
    overflow: 'hidden',
    textOverflow: 'ellipsis',
    whiteSpace: 'nowrap',
  },
};
