import { useState } from 'react';
import { DataEaseConversation, dataEaseConversationName, deleteDataEaseConversation } from '../../api/dataease';
import DataSourceDialog from '../DataSourceDialog';
import '../../pages/dashboards.css';

/** Confirms deleting a dashboard here and in self-report. */
export default function DataEaseDeleteDialog({ conversation, onClose, onDeleted }: {
  conversation: DataEaseConversation; onClose: () => void; onDeleted: () => void;
}) {
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const remove = async () => {
    if (busy) return;
    setBusy(true); setError('');
    try { await deleteDataEaseConversation(conversation.conversationId); onDeleted(); }
    catch (e) { setError(e instanceof Error ? e.message : String(e)); setBusy(false); }
  };
  return <DataSourceDialog className="dashboard-dialog" title={conversation.dashboardId ? '删除这个仪表盘？' : '删除这条记录？'} description="删除后无法恢复，也不能再继续搭建。" busy={busy} onClose={onClose}>
    <div className="dashboard-dialog-body">
      {error && <p className="dashboard-notice error" role="alert">{error}</p>}
      <div className="dashboard-publish-summary">
        <strong>{dataEaseConversationName(conversation)}{conversation.dashboardId ? '' : '（草稿）'}</strong>
        <span>{conversation.datasets.map(d => d.name).join('、')}</span>
      </div>
      {conversation.dashboardId && <p className="dashboard-permission-note">自助报表里的这个仪表盘会一起删除，其他人也将无法查看。数据集不受影响。</p>}
    </div>
    <footer className="dashboard-dialog-foot">
      <button type="button" className="dashboard-secondary clear" disabled={busy} onClick={onClose}>取消</button>
      <button type="button" className="dashboard-primary danger" disabled={busy} onClick={() => void remove()}>{busy ? '正在删除…' : '确认删除'}</button>
    </footer>
  </DataSourceDialog>;
}
