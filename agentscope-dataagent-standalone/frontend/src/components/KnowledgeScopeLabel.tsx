import type { KnowledgeScope } from '../api/chat';
import Icon from './Icon';

/** Historical selection, never inferred from the conversation's latest picker value. */
export default function KnowledgeScopeLabel({ scope, showUnknown = false }: { scope?: KnowledgeScope | null; showUnknown?: boolean }) {
  if (!scope) return showUnknown ? <div className="da-turn-scope"><Icon name="info" size="sm" />分析主题未记录</div> : null;
  const names = scope.groupIds.map(id => scope.groupNames[id] || '指定分析主题');
  return <div className="da-turn-scope" title={names.join('、')}><Icon name={names.length ? 'book' : 'chat'} size="sm" />
    {scope.allGroups ? `全部可用 · ${names.length} 个分析主题` : names.length > 1 ? names.join('、') : names[0] || '普通聊天'}
  </div>;
}
