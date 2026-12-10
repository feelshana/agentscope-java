import { useEffect, useState } from 'react';
import { isAdmin } from '../api/auth';
import {
  grantIamGroup, listIamGroups, revokeIamGroup, syncIamGroups,
  type IamGroup, type IamGroupDirectory, type KnowledgeBaseRole,
} from '../api/knowledgeBaseMembers';

function groupLabel(group: IamGroup) {
  return group.name?.trim() || `群组 ${group.id}`;
}

export default function KnowledgeBaseIamGrants({
  groupId,
  directory: externalDirectory,
  loadError,
  loading: externalLoading,
  onDirectoryChange,
  onChanged,
  inline = false,
}: {
  groupId: string;
  directory?: IamGroupDirectory;
  loadError?: string;
  loading?: boolean;
  onDirectoryChange?: (next: IamGroupDirectory | undefined) => void;
  onChanged?: () => void;
  inline?: boolean;
}) {
  const managed = onDirectoryChange !== undefined;
  const [localDirectory, setLocalDirectory] = useState<IamGroupDirectory>();
  const [search, setSearch] = useState('');
  const [selectedId, setSelectedId] = useState('');
  const [role, setRole] = useState<KnowledgeBaseRole>('QUERY');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const [notice, setNotice] = useState('');

  const directory = managed ? externalDirectory : localDirectory;
  const setDirectory = (next: IamGroupDirectory | undefined) => {
    if (managed) onDirectoryChange?.(next);
    else setLocalDirectory(next);
  };

  useEffect(() => {
    if (managed) return;
    const abort = new AbortController();
    void listIamGroups(groupId, abort.signal).then(result => {
      if (!abort.signal.aborted) setLocalDirectory(result);
    }).catch((err: Error) => {
      if (!abort.signal.aborted) setError(err.message);
    });
    return () => abort.abort();
  }, [groupId, managed]);

  const term = search.trim().toLowerCase();
  const available = directory?.groups.filter(group => group.enabled
    && (group.id === selectedId || groupLabel(group).toLowerCase().includes(term))) ?? [];
  const granted = directory?.groups.filter(group => group.role != null) ?? [];
  const selectedGroup = available.find(group => group.id === selectedId);
  const effectiveError = error || loadError || '';

  function select(group?: IamGroup) {
    setSelectedId(group?.id ?? '');
    setRole(group?.role ?? 'QUERY');
  }

  async function mutate(action: () => Promise<string>) {
    setBusy(true);
    setError('');
    setNotice('');
    try {
      const message = await action();
      setNotice(message);
      onChanged?.();
      try {
        setDirectory(await listIamGroups(groupId));
      } catch {
        setDirectory(undefined);
        setError('操作已完成，暂时无法重新读取群组权限。');
      }
    } catch (err) {
      setError(err instanceof Error ? err.message : '群组授权操作失败');
    } finally {
      setBusy(false);
    }
  }

  async function changeGroupRole(group: IamGroup, nextRole: KnowledgeBaseRole) {
    if (busy || !group.enabled || group.role === nextRole) return;
    await mutate(async () => {
      await grantIamGroup(groupId, group.id, nextRole);
      return `已将「${groupLabel(group)}」的权限更新为${nextRole === 'MANAGE' ? '管理' : '问数'}`;
    });
  }

  async function revokeGroup(group: IamGroup) {
    if (busy) return;
    if (!window.confirm(`撤销「${groupLabel(group)}」的群组授权？群组成员将不再通过该群组获得本主题权限。`)) return;
    await mutate(async () => {
      await revokeIamGroup(groupId, group.id);
      if (selectedId === group.id) select();
      return `已撤销「${groupLabel(group)}」的群组权限`;
    });
  }

  return <div className={inline ? 'kbw-iam-panel is-inline' : 'kbw-iam-panel'}>
    <div className="kbw-iam-syncbar">
      <span className="kbw-iam-syncmeta">
        {directory?.lastSyncedAt
          ? `群组更新时间 ${new Date(directory.lastSyncedAt).toLocaleString('zh-CN')}`
          : directory ? '尚未同步分析云群组' : '正在读取分析云群组…'}
      </span>
      {isAdmin() && <div className="kbw-iam-syncactions">
        {directory && !directory.syncConfigured && <span className="kbw-iam-pill">待配置 IAM 只读连接</span>}
        <button type="button" className="da-btn da-btn-sm" disabled={busy || !directory?.syncConfigured}
          onClick={() => void mutate(async () => {
            const result = await syncIamGroups(groupId);
            select();
            return `已同步 ${result.groups} 个群组、${result.members} 条成员关系${result.skipped ? `，跳过 ${result.skipped} 条账号异常记录` : ''}`;
          })}>立即同步</button>
      </div>}
    </div>

    {effectiveError && <div className="kbw-iam-banner is-error" role="alert">{effectiveError}</div>}
    {!effectiveError && directory?.syncError && <div className="kbw-iam-banner is-warn" role="status">上次同步失败：{directory.syncError}</div>}
    {notice && <div className="kbw-iam-banner is-ok" role="status">{notice}</div>}
    {!directory && !effectiveError && !externalLoading && <p className="kbw-iam-empty" role="status">正在读取分析云群组…</p>}

    {directory && <form className="kbw-iam-form" onSubmit={event => {
      event.preventDefault();
      if (!selectedId || busy) return;
      void mutate(async () => {
        await grantIamGroup(groupId, selectedId, role);
        select();
        return '已保存群组权限';
      });
    }}>
      <div className="kbw-iam-form-row">
        <input className="da-input kbw-iam-search" aria-label="搜索分析云群组" placeholder="搜索群组名称"
          value={search} onChange={event => { setSearch(event.target.value); select(); }} />
        <select className="da-input kbw-iam-picker" aria-label="分析云群组" value={selectedId} required disabled={busy}
          onChange={event => select(available.find(group => group.id === event.target.value))}>
          <option value="">{available.length ? '选择分析云群组' : '没有可选群组'}</option>
          {available.map(group => <option key={group.id} value={group.id}>
            {groupLabel(group)} · {group.memberCount} 人{group.role ? `（已授${group.role === 'MANAGE' ? '管理' : '问数'}）` : ''}
          </option>)}
        </select>
        <select className="da-input kbw-iam-role" aria-label="群组权限" value={role} disabled={busy}
          onChange={event => setRole(event.target.value as KnowledgeBaseRole)}>
          <option value="QUERY">问数</option>
          <option value="MANAGE">管理</option>
        </select>
        <button className="da-btn da-btn-primary" disabled={busy || !selectedId}>
          {selectedGroup?.role ? '更新权限' : '添加授权'}
        </button>
      </div>
      {role === 'MANAGE' && <p className="kbw-iam-warn">提示：授予「管理」后，群组成员可维护本主题数据与模型、给他人授权或删除主题。</p>}
    </form>}

    {directory && <div className="kw-tablewrap kbw-iam-tablewrap">
      <table className="kw-table kbw-iam-table">
        <thead>
          <tr>
            <th>已授权群组</th>
            <th>成员数</th>
            <th>权限</th>
            <th>操作</th>
          </tr>
        </thead>
        <tbody>
          {granted.length > 0 ? granted.map(group => <tr key={group.id}>
            <td title={groupLabel(group)}>
              <span className="kbw-iam-name">{groupLabel(group)}</span>
              {!group.enabled && <span className="kbw-iam-disabled-tag">已失效</span>}
            </td>
            <td className="numeric">{group.memberCount}</td>
            <td>
              <select className="kw-select kbw-iam-inline-select" aria-label={`${groupLabel(group)} 的权限`}
                value={group.role ?? 'QUERY'} disabled={busy || !group.enabled}
                onChange={event => void changeGroupRole(group, event.target.value as KnowledgeBaseRole)}>
                <option value="QUERY">问数</option>
                <option value="MANAGE">管理</option>
              </select>
            </td>
            <td className="kbw-iam-actions-cell">
              <button type="button" className="da-btn da-btn-sm" disabled={busy}
                aria-label={`撤销 ${groupLabel(group)} 的权限`}
                onClick={() => void revokeGroup(group)}>撤销</button>
            </td>
          </tr>) : <tr className="kbw-members-empty">
            <td colSpan={4}>此主题还没有群组授权，可在上方选择分析云群组进行添加。</td>
          </tr>}
        </tbody>
      </table>
    </div>}

    <p className="kbw-iam-footnote">群组及成员关系由分析云 IAM 维护，此处仅配置本主题的访问权限；个人与群组权限并存时取最高权限。</p>
  </div>;
}
