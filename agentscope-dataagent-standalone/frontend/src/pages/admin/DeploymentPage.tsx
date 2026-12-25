import React, { useEffect, useRef, useState } from 'react';
import { Navigate } from 'react-router-dom';
import { KnowledgeBreadcrumb } from '../../components/KnowledgeWorkspace';
import Icon from '../../components/Icon';
import ReleaseBranchPicker, { mainBranch, validBranch } from './ReleaseBranchPicker';
import {
  release,
  ReleaseError,
  useReleaseAccess,
  type Task,
  type Status,
  type Preview,
  type Logs,
  type LogWindow,
  type Operation,
  type Journal,
} from '../../api/deployment';
import './DeploymentPage.css';

const names = { DEPLOY: '部署', RESTART: '重启', ROLLBACK: '回退' };
const results: Record<string, string> = {
  RUNNING: '进行中',
  SUCCESS: '成功',
  FAILED: '失败',
  SKIPPED: '已跳过',
  UNKNOWN: '需人工核实',
  INTERRUPTED: '中断待核实',
  ORIGINAL_HEALTHY: '发布失败，原版本运行正常',
};
const phases: Record<string, string> = {
  environment: '环境检查',
  'source-update': '核对源码',
  build: '构建镜像',
  'image-validation': '验证镜像',
  upgrade: '替换应用',
  verification: '验证健康状态',
  'upgrade-failed': '替换失败',
  restart: '重启应用',
  complete: '完成',
  'already-current': '已是当前版本',
};
const when = (t?: string) =>
  t && !t.startsWith('0001')
    ? new Date(t).toLocaleString('zh-CN', {
        timeZone: 'Asia/Shanghai',
        month: '2-digit',
        day: '2-digit',
        hour: '2-digit',
        minute: '2-digit',
        hour12: false,
      })
    : '—';
const short = (s?: string) => s?.slice(0, 8) || '未知';
function uptime(start: string) {
  if (!start || start.startsWith('0001')) return '—';
  const secs = Math.max(0, Math.floor((Date.now() - Date.parse(start)) / 1000));
  return secs >= 3600
    ? Math.floor(secs / 3600) + ' 小时 ' + Math.floor((secs % 3600) / 60) + ' 分'
    : Math.floor(secs / 60) + ' 分 ' + (secs % 60) + ' 秒';
}
function Copy({ value }: { value: string }) {
  const [label, set] = useState('复制');
  return (
    <button
      disabled={!value}
      onClick={async () => {
        try {
          await navigator.clipboard.writeText(value);
          set('已复制');
        } catch {
          set('请选中文字复制');
        }
      }}
    >
      {label}
    </button>
  );
}
function Dialog({ title, close, children }: { title: string; close: () => void; children: React.ReactNode }) {
  const ref = useRef<HTMLDialogElement>(null);
  useEffect(() => {
    const d = ref.current!;
    d.showModal();
    return () => d.close();
  }, []);
  return (
    <dialog
      ref={ref}
      aria-label={title}
      onCancel={(e) => {
        e.preventDefault();
        close();
      }}
    >
      <header>
        <h2>{title}</h2>
        <button aria-label="关闭" onClick={close}>
          <Icon name="close" />
        </button>
      </header>
      {children}
    </dialog>
  );
}
const runtimeLogs = {
  app: '服务日志',
  question: '问数日志 · LLM.log',
  modeling: '建模日志 · LLM-modeling.log',
  timing: '执行耗时 · execution-timing.log',
  sql: 'SQL 校验 · sql-window-gate.log',
};
const taskLogs = {
  deploy: '发布日志',
  build: '编译日志',
  'image-build': '镜像构建',
  'image-check': '镜像自检',
};
type Cursor = { before: number; fileKey: string } | { window: LogWindow };
type ServiceRange = { minutes: number } | { from: string; to: string };
const beijingInput = (instant: number) => new Date(instant + 8 * 3600000).toISOString().slice(0, 19);
const beijingTime = (value: string) => (value.length === 16 ? value + ':00' : value) + '+08:00';

function LogView({ task }: { task?: Task }) {
  const [stream, setStream] = useState(task ? 'deploy' : 'app');
  const isService = stream === 'app';
  const [range, setRange] = useState<ServiceRange>({ minutes: 0 });
  const [period, setPeriod] = useState('0');
  const [from, setFrom] = useState(() => beijingInput(Date.now() - 3600000));
  const [to, setTo] = useState(() => beijingInput(Date.now()));
  const [rangeError, setRangeError] = useState('');
  const [first, setFirst] = useState<LogWindow>();
  const custom = isService && period === 'custom';

  const [auto, setAuto] = useState(task?.Result === 'RUNNING');
  const [refresh, setRefresh] = useState(0);
  const [pages, setPages] = useState<Cursor[]>([]);
  const [logs, setLogs] = useState<Logs>();
  const [failure, setFailure] = useState('');
  const [filter, setFilter] = useState('');
  const [missing, setMissing] = useState(false);
  const output = useRef<HTMLPreElement>(null);
  const match = useRef(0);
  const text = logs?.text ?? '';
  const cursor = pages[pages.length - 1];
  const frozen = isService && first;
  const live = !cursor && !frozen && !custom && auto;
  const latest = () => {
    setFirst(undefined);
    setPages([]);
    setRefresh((x) => x + 1);
  };
  const applyDates = (e: React.FormEvent) => {
    e.preventDefault();
    const start = beijingTime(from),
      end = beijingTime(to);
    if (!from || !to || !Number.isFinite(Date.parse(start)) || !Number.isFinite(Date.parse(end))) {
      setRangeError('请填写完整的起止时间');
      return;
    }
    if (Date.parse(start) > Date.parse(end)) {
      setRangeError('开始时间不能晚于结束时间');
      return;
    }
    if (Date.parse(start) > Date.now()) {
      setRangeError('开始时间不能晚于当前时间');
      return;
    }
    setRangeError('');
    setRange({ from: start, to: end });
    latest();
  };
  const reset = () => {
    setPeriod('0');
    setRangeError('');
    setRange({ minutes: 0 });
    latest();
  };
  useEffect(() => {
    const c = new AbortController();
    let timer: number;
    const load = async () => {
      if (!document.hidden || !live) {
        try {
          const v = await release<Logs>(
            'logs',
            {
              id: task?.ID,
              stream,
              ...(cursor ?? (isService ? (first ? { window: first } : range) : {})),
            },
            c.signal,
          );
          if (!c.signal.aborted) {
            setLogs(v);
            setFailure('');
          }
        } catch (e) {
          if (!c.signal.aborted) {
            setFailure(e instanceof ReleaseError ? e.message : '暂时无法读取日志');
          }
        }
      }
      if (live && !c.signal.aborted) timer = window.setTimeout(load, 3000);
    };
    setLogs(undefined);
    setFailure('');
    void load();
    return () => {
      c.abort();
      clearTimeout(timer);
    };
  }, [task?.ID, stream, isService, range, first, cursor, live, refresh]);

  useEffect(() => {
    match.current = 0;
    setMissing(false);
    if (output.current) output.current.scrollTop = output.current.scrollHeight;
  }, [logs]);

  const findNext = () => {
    const surface = output.current;
    const node = surface?.firstChild;
    if (!surface || !node || !filter || !text) return;
    let index = text.indexOf(filter, match.current);
    if (index < 0) index = text.indexOf(filter);
    setMissing(index < 0);
    if (index < 0) return;
    const range = document.createRange();
    range.setStart(node, index);
    range.setEnd(node, index + filter.length);
    const selection = window.getSelection();
    selection?.removeAllRanges();
    selection?.addRange(range);
    surface.scrollTop +=
      range.getBoundingClientRect().top - surface.getBoundingClientRect().top - surface.clientHeight / 2;
    match.current = index + filter.length;
  };
  return (
    <section className="rel-body">
      <div className="rel-tools">
        <select
          aria-label="日志来源"
          value={stream}
          onChange={(e) => {
            setStream(e.target.value);
            latest();
          }}
        >
          {Object.entries(task ? taskLogs : runtimeLogs).map(([v, n]) => (
            <option key={v} value={v}>
              {n}
            </option>
          ))}
          {task?.HasStartupLog && <option value="startup">启动失败日志</option>}
        </select>
        {isService && (
          <select
            aria-label="时间范围"
            value={period}
            onChange={(e) => {
              const value = e.target.value;
              setPeriod(value);
              setRangeError('');
              if (value !== 'custom') {
                setRange({ minutes: Number(value) });
                latest();
              }
            }}
          >
            <option value="0">最近 500 行</option>
            {[5, 30, 60].map((n) => (
              <option key={n} value={n}>
                最近 {n} 分钟
              </option>
            ))}
            <option value="custom">自定义时间</option>
          </select>
        )}
        <input
          type="search"
          value={filter}
          placeholder="在本页查找"
          aria-label="在本页查找"
          onChange={(e) => {
            setFilter(e.target.value);
            match.current = 0;
            setMissing(false);
          }}
          onKeyDown={(e) => {
            if (e.key === 'Enter' && !e.nativeEvent.isComposing) findNext();
          }}
        />
        <button disabled={!filter || !text} onClick={findNext}>
          查找下一个
        </button>
        {missing && <small role="status">本页未找到</small>}
        <label>
          <input
            type="checkbox"
            disabled={!!cursor || !!frozen || custom}
            checked={live}
            onChange={(e) => setAuto(e.target.checked)}
          />{' '}
          自动刷新
        </label>
        <button onClick={isService && (cursor || frozen || custom) ? reset : latest}>
          {cursor || frozen || custom ? '回到最新' : '刷新'}
        </button>
        <Copy value={text} />
      </div>
      {custom && (
        <form className="rel-tools rel-dates" onSubmit={applyDates} noValidate>
          <span>北京时间</span>
          <label>
            开始时间
            <input type="datetime-local" step="1" value={from} onChange={(e) => setFrom(e.target.value)} />
          </label>
          <label>
            结束时间
            <input type="datetime-local" step="1" value={to} onChange={(e) => setTo(e.target.value)} />
          </label>
          <button type="submit" className="primary">
            查询
          </button>
          {rangeError && <span role="alert">{rangeError}</span>}
        </form>
      )}
      {failure && <p role="alert">{failure}</p>}
      <div className="rel-tools rel-pages">
        <button
          disabled={!!failure || (isService ? !logs?.older : !logs?.before || !logs.fileKey)}
          onClick={() => {
            if (isService && logs?.older && logs.window) {
              if (!cursor) setFirst(logs.window);
              setPages([...pages, { window: logs.older }]);
            } else if (!isService && logs?.before && logs.fileKey) {
              setPages([...pages, { before: logs.before, fileKey: logs.fileKey }]);
            }
          }}
        >
          更早一页
        </button>
        <button disabled={!cursor} onClick={() => setPages(pages.slice(0, -1))}>
          更新一页
        </button>
        {isService && logs?.window && (
          <small className="rel-window">
            {logs.window.since
              ? beijingInput(Date.parse(logs.window.since)).replace('T', ' ') + ' 至 '
              : '截至 '}
            {beijingInput(Date.parse(logs.window.until)).replace('T', ' ')}（北京时间） · 第{' '}
            {pages.length + 1} 页 · {logs.lineCount} 行
            {!logs.older && logs.lineCount ? ' · 已到最早记录' : ''}
          </small>
        )}
        {!isService && <small>文件原文，每页最多 256 KiB。</small>}
        {(cursor || frozen) && <small>翻页时暂停自动刷新。</small>}
      </div>
      <pre ref={output} className="rel-log" tabIndex={0}>
        {text ||
          (!logs
            ? failure
              ? ''
              : '读取中…'
            : !logs.available
              ? '日志文件不可读或尚未生成'
              : isService
                ? '当前容器在所选时间范围内没有保留的日志'
                : '暂无日志')}
      </pre>
    </section>
  );
}
export default function DeploymentPage() {
  const access = useReleaseAccess();
  const ready = !!access;
  const [branches, setBranches] = useState<string[]>([]);
  const [branchNotice, setBranchNotice] = useState('');
  const [listing, setListing] = useState(false);
  const [listRevision, setListRevision] = useState(0);
  const [error, setError] = useState(''),
    [working, setWorking] = useState(false);
  const [tab, setTab] = useState(0),
    [page, setPage] = useState(0),
    [filter, setFilter] = useState('');
  const [state, setState] = useState<Status>(),
    [journal, setJournal] = useState<Journal>();
  const [branch, setBranch] = useState(mainBranch),
    [preview, setPreview] = useState<Preview>(),
    [checking, setChecking] = useState(false);
  const [detail, setDetail] = useState<Task>(),
    [files, setFiles] = useState(false),
    [ack, setAck] = useState(false);
  const [submitted, setSubmitted] = useState('');
  const [confirm, setConfirm] = useState<Operation>(),
    [refresh, setRefresh] = useState(0),
    [offline, setOffline] = useState('');
  const sending = useRef(false);
  const check = useRef<AbortController | null>(null);
  const reload = () => setRefresh((x) => x + 1);
  const reset = () => {
    check.current?.abort();
    setChecking(false);
    setPreview(undefined);
    setAck(false);
    setFiles(false);
  };
  const fail = (e: unknown) => {
    if (e instanceof ReleaseError && e.status === 403) {
      reset();
      setJournal(undefined);
      setState(undefined);
      setConfirm(undefined);
      setDetail(undefined);
    }
    setError(e instanceof Error ? e.message : '连接失败，请重新核实服务状态');
  };
  const app = state?.app,
    active = state?.latest?.Result === 'RUNNING';
  useEffect(() => () => check.current?.abort(), []);
  useEffect(() => {
    if (!ready) return;
    const c = new AbortController();
    const manual = listRevision > 0;
    setListing(true);
    setBranchNotice('');
    type ListResult = { branches?: string[]; refreshing?: boolean; error?: string };
    async function load() {
      try {
        let result = await release<ListResult>('branches', manual ? { refresh: true } : {}, c.signal);
        while (result.refreshing && !c.signal.aborted) {
          await new Promise((resolve) => setTimeout(resolve, 2000));
          if (c.signal.aborted) return;
          result = await release<ListResult>('branches', { poll: true }, c.signal);
        }
        if (c.signal.aborted) return;
        if (!Array.isArray(result.branches)) {
          setBranchNotice((result.error || '获取分支列表失败') + '。可直接输入分支名检查更新。');
          return;
        }
        setBranches(result.branches);
        if (manual) setBranchNotice(`已刷新，共 ${result.branches.length} 个候选分支`);
      } catch (e) {
        if (c.signal.aborted) return;
        const message = e instanceof ReleaseError ? e.message : '获取分支列表失败';
        setBranchNotice(message + '。可直接输入分支名检查更新。');
      } finally {
        if (!c.signal.aborted) setListing(false);
      }
    }
    void load();
    return () => c.abort();
  }, [ready, listRevision]);
  useEffect(() => {
    if (!ready) return;
    const c = new AbortController();
    let timer: number,
      retries = 0,
      since = 0;
    const poll = async () => {
      if (document.hidden) {
        timer = window.setTimeout(poll, 2000);
        return;
      }
      try {
        const v = await release<Status>('status', {}, c.signal);
        if (c.signal.aborted) return;
        setState(v);
        setOffline('');
        retries = 0;
        since = 0;
        if (v.busy || v.latest?.Result === 'RUNNING') timer = window.setTimeout(poll, 2000);
      } catch (e) {
        if (c.signal.aborted) return;
        if (e instanceof ReleaseError && e.status === 403) {
          fail(e);
          return;
        }
        since ||= Date.now();
        if (Date.now() - since > 600000) {
          setOffline('持续失联，请通过 SSH 核实 66 状态，勿重复提交。');
          return;
        }
        setOffline('连接暂时中断，正在重新连接。已受理的任务会在 66 继续执行。');
        timer = window.setTimeout(poll, [2000, 3000, 5000, 10000][Math.min(3, retries++)]);
      }
    };
    void poll();
    return () => {
      c.abort();
      clearTimeout(timer);
    };
  }, [ready, refresh]);
  useEffect(() => {
    if (!ready || tab === 2) return;
    const c = new AbortController();
    release<Journal>('history', { page: tab ? page : 0, level: tab ? filter : '' }, c.signal)
      .then((j) => {
        if (!c.signal.aborted) setJournal(j);
      })
      .catch((e) => {
        if (!c.signal.aborted && !active) fail(e);
      });
    return () => c.abort();
  }, [ready, tab, page, filter, refresh, state?.latest?.Result, state?.latest?.ID]);
  async function compare() {
    reset();
    setError('');
    setChecking(true);
    const c = new AbortController();
    check.current = c;
    try {
      let p = await release<Preview>('preview', { branch }, c.signal);
      while (!p.Ready && !c.signal.aborted) {
        await new Promise((r) => setTimeout(r, 1500));
        p = await release<Preview>('preview', { preview: p.ID }, c.signal);
      }
      if (!c.signal.aborted) {
        if (p.Error) setError(p.Error);
        else setPreview(p);
      }
    } catch (e) {
      if (!c.signal.aborted) fail(e);
    } finally {
      if (!c.signal.aborted) {
        setChecking(false);
        reload();
      }
    }
  }
  async function submit(e: React.FormEvent<HTMLFormElement>) {
    e.preventDefault();
    if (!confirm || sending.current) return;
    sending.current = true;
    setWorking(true);
    setError('');
    try {
      const key = Array.from(crypto.getRandomValues(new Uint8Array(16)), (b) =>
        b.toString(16).padStart(2, '0'),
      ).join('');
      const task = await release<Task>('tasks', {
        ack,
        action: confirm,
        key,
        image: app?.Image,
        preview: confirm === 'DEPLOY' ? preview?.ID : '',
        previous: confirm === 'ROLLBACK' ? app?.Previous : '',
        confirm: true,
      });
      setSubmitted(task.ID);
      setState((s) => s && { ...s, latest: task, busy: true });
      setTab(0);
      reset();
      setConfirm(undefined);
    } catch (e) {
      if (confirm) {
        setConfirm(undefined);
        reset();
        if (!(e instanceof ReleaseError) || e.status >= 500) {
          setError('尚未确认是否受理，请先刷新发布历史，勿重复提交。');
          return;
        }
      }
      fail(e);
    } finally {
      sending.current = false;
      setWorking(false);
      reload();
    }
  }
  if (access === false) return <Navigate replace to="/more" />;
  if (!access) return null;
  const locked = !state?.write || state.busy || active || !!offline || working || !app?.Image;
  const deploymentLocked = locked || checking || app?.Health !== 'healthy';
  const latest = state?.latest;
  const outdated = preview && (preview.Branch !== branch || preview.Image !== app?.Image || Date.parse(preview.Expires) < Date.now());
  const confirmation = (
    <form onSubmit={submit}>
      <label>
        <input required type="checkbox" />
        已确认目标版本、数据库和配置兼容性，允许短暂中断服务
      </label>
      <button className="primary" disabled={confirm === 'DEPLOY' ? deploymentLocked || !!outdated : locked}>
        {working ? '提交中…' : confirm && '确认' + names[confirm]}
      </button>
    </form>
  );
  return (
    <div className="kw-page workspace-overview rel-page">
      <KnowledgeBreadcrumb items={[{ label: '更多', to: '/more' }, { label: '版本发布' }]} />
      <div className="kw-scroll">
        <main className="kw-content">
          <div className="rel-row">
            <h1>
              版本发布 <small>正式环境 · 66</small>
            </h1>
            {ready && (
              <button
                onClick={() => {
                  setError('');
                  reload();
                }}
              >
                <Icon name="refresh" size="sm" />
                刷新状态
              </button>
            )}
          </div>
          {error && <p role="alert">{error}</p>}
          {offline && <p role="status">{offline}</p>}
          {!state ? (
            <p>正在核实正式容器…</p>
          ) : (
            <>
              <section className="rel-panel rel-service">
                <span className="rel-symbol">
                  <Icon name="database" />
                </span>
                <div className="rel-grow">
                  <h2>
                    智能分析服务{' '}
                    <b data-ok={app?.Health === 'healthy'}>
                      {app?.Health === 'healthy' ? '运行正常' : '待核实'}
                    </b>
                  </h2>
                  <small>
                    {state.current?.Branch || '分支未知'}　
                    <code title={app?.Revision}>{short(app?.Revision)}</code>
                  </small>
                </div>
                <div className="rel-stat">
                  <small>运行时长</small>
                  {uptime(app!.Started)}
                </div>
                <div className="rel-stat">
                  <small>上次发布 · {state.current?.User || '未知'}</small>
                  {when(state.current?.End)}
                </div>
                <button disabled={locked} onClick={() => setConfirm('RESTART')}>
                  <Icon name="refresh" size="sm" />
                  重启服务
                </button>
              </section>
              {!state.write && <p role="status">当前为只读模式，可以检查更新和查看日志。</p>}
              {latest &&
                (submitted === latest.ID || active || !['SUCCESS', 'SKIPPED'].includes(latest.Result)) && (
                  <section className="rel-panel rel-body rel-row" role="status">
                    <strong>
                      {latest.User} · {names[latest.Action]} · {phases[latest.Phase] || latest.Phase}　
                      {results[latest.Result]}
                    </strong>
                    <button onClick={() => setDetail(latest)}>查看日志</button>
                  </section>
                )}
              <nav>
                {['发布更新', '发布历史', '运行日志'].map((v, i) => (
                  <button
                    aria-pressed={i === tab}
                    key={v}
                    onClick={() => {
                      setTab(i);
                      setPage(0);
                      setFilter('');
                      setError('');
                    }}
                  >
                    {v}
                  </button>
                ))}
              </nav>
              {tab === 0 && (
                <section className="rel-panel rel-update">
                  <header>
                    <div>
                      <h2>版本更新</h2>
                      <small>
                        {preview ? '检查有效至 ' + when(preview.Expires) : '检查远端分支与当前运行版本的差异'}
                      </small>
                    </div>
                    <div className="rel-tools">
                      <ReleaseBranchPicker
                        branches={branches}
                        current={state.current?.Branch}
                        value={branch}
                        disabled={active || working}
                        onChange={(next) => {
                          reset();
                          setError('');
                          setBranch(next);
                        }}
                      />
                      <button disabled={listing || active || working} onClick={() => setListRevision((v) => v + 1)}>
                        {listing && listRevision > 0 ? '刷新中…' : '刷新分支'}
                      </button>
                      <button onClick={compare} disabled={checking || active || working || !validBranch(branch)}>
                        <Icon name="refresh" size="sm" />
                        {checking ? '检查中…' : '检查更新'}
                      </button>
                    </div>
                  </header>
                  {branchNotice && <p className="rel-branch-note" aria-live="polite">{branchNotice}</p>}
                  {branch && !validBranch(branch) && <p className="rel-branch-note" role="alert">请填写有效分支名，例如 feature/metric-ontology</p>}
                  {preview && (
                    <div className="rel-body">
                      <div className="rel-row">
                        <strong>
                          {preview.Target === app?.Revision
                            ? '已是最新版本'
                            : '新增 ' + preview.Added.length + ' 个提交'}
                          　
                          <small>
                            {short(app?.Revision)} → {short(preview.Target)}
                          </small>
                        </strong>
                        <button className="link" onClick={() => setFiles(true)}>
                          查看变更文件 ({preview.Files.length}) <Icon name="chevron" size="sm" />
                        </button>
                      </div>
                      <div className="rel-commits">
                        {[preview.Added, preview.Removed].map((group, i) =>
                          group.map((line) => (
                            <div key={line}>
                              <code>{short(line)}</code>
                              <strong>
                                {i > 0 ? '将移除 · ' : ''}
                                {line.slice(41)}
                              </strong>
                            </div>
                          )),
                        )}
                      </div>
                      {outdated ? (
                        <p role="alert">检查已失效，请重新检查更新。</p>
                      ) : !preview.Approved ? (
                        <p role="alert">该分支不在当前发布范围。</p>
                      ) : preview.Risk ? (
                        <label>
                          <input type="checkbox" checked={ack} onChange={(e) => setAck(e.target.checked)} />
                          已核对变更文件、迁移要求和版本切换影响
                        </label>
                      ) : (
                        <small>未检测到迁移、实体、配置或构建依赖变更</small>
                      )}
                    </div>
                  )}
                  <footer>
                    <small>发布会短暂重启服务，正在执行的问数可能中断。</small>
                    <button
                      className="primary"
                      disabled={
                        deploymentLocked ||
                        !preview?.Approved ||
                        outdated ||
                        preview.Target === app?.Revision ||
                        (preview.Risk && !ack)
                      }
                      onClick={() => setConfirm('DEPLOY')}
                    >
                      <Icon name="upload" size="sm" />
                      开始部署
                    </button>
                  </footer>
                </section>
              )}
              {tab === 2 ? (
                <section className="rel-panel">
                  <LogView />
                </section>
              ) : (
                <section className="rel-panel">
                  <header>
                    <h2>{tab ? '发布历史' : '最近发布'}</h2>
                    {tab ? (
                      <div className="rel-tools">
                        <select
                          aria-label="发布结果"
                          value={filter}
                          onChange={(e) => {
                            setPage(0);
                            setFilter(e.target.value);
                          }}
                        >
                          <option value="">全部结果</option>
                          {Object.entries(results).map(([k, v]) => (
                            <option key={k} value={k}>
                              {v}
                            </option>
                          ))}
                        </select>
                        <button disabled={locked || !app?.Previous} onClick={() => setConfirm('ROLLBACK')}>
                          回退上一版 {short(app?.PreviousRevision)}
                        </button>
                      </div>
                    ) : (
                      <button className="link" onClick={() => setTab(1)}>
                        全部记录 <Icon name="chevron" size="sm" />
                      </button>
                    )}
                  </header>
                  {tab === 1 && !app?.Previous && <p>尚无可验证的上一健康镜像，暂不可回退。</p>}
                  <div className="rel-table">
                    <table>
                      <thead>
                        <tr>
                          {['时间', '操作', '分支 / 版本', '操作人', '结果', '操作'].map((n) => (
                            <th key={n}>{n}</th>
                          ))}
                        </tr>
                      </thead>
                      <tbody>
                        {journal?.items.slice(0, tab ? 20 : 3).map((t) => (
                          <tr key={t.ID}>
                            <td>{when(t.Start)}</td>
                            <td>{names[t.Action]}</td>
                            <td>
                              {t.Branch} <code>{short(t.Revision)}</code>{' '}
                              {state.current?.ID === t.ID && <b>当前</b>}
                            </td>
                            <td>{t.User}</td>
                            <td>
                              <b data-ok={t.Result === 'SUCCESS'}>{results[t.Result]}</b>
                            </td>
                            <td>
                              <button className="link" onClick={() => setDetail(t)}>
                                详情
                              </button>
                            </td>
                          </tr>
                        ))}
                      </tbody>
                    </table>
                  </div>
                  {!journal?.items.length && <p>暂无匹配记录</p>}
                  {tab === 1 && (
                    <footer>
                      <button disabled={!page} onClick={() => setPage(page - 1)}>
                        上一页
                      </button>
                      第 {page + 1} 页
                      <button disabled={!journal?.more} onClick={() => setPage(page + 1)}>
                        下一页
                      </button>
                    </footer>
                  )}
                </section>
              )}
              <details>
                <summary>数据保留说明</summary>
                新批次保留当前和上一健康应用版本。构建成功后清理中间文件，失败至少保留 24
                小时。已结束的受管日志按 30 天和容量轮换。历史未登记文件、业务数据和依赖缓存不自动删除。
              </details>
              {confirm && (
                <Dialog
                  title={'确认' + names[confirm] + '正式服务'}
                  close={() => {
                    if (!working) setConfirm(undefined);
                  }}
                >
                  <div className="rel-body">
                    <p>
                      正式环境 · 66　{short(app?.Revision)} →{' '}
                      {short(
                        confirm === 'DEPLOY'
                          ? preview?.Target
                          : confirm === 'ROLLBACK'
                            ? app?.PreviousRevision
                            : app?.Revision,
                      )}
                    </p>
                    <p>
                      {confirm === 'DEPLOY'
                        ? branch + ' · 仅发布已检查的提交，不执行数据库脚本。目标版本若没有发布页面，后续须通过 SSH 操作。'
                        : confirm === 'ROLLBACK'
                          ? '只恢复应用镜像，数据库和配置保持现状。旧版若没有发布页面，需通过 SSH 核实结果。'
                          : '使用当前镜像和配置重启服务。'}
                    </p>
                    {confirmation}
                  </div>
                </Dialog>
              )}
              {preview && files && (
                <Dialog title="变更文件" close={() => setFiles(false)}>
                  <div className="rel-body">
                    <small>A 新增 · M 修改 · D 删除。迁移 SQL 仅供核对，不自动执行。未展开的内容请到仓库查看。</small>
                    {preview.Files.map((f) => (
                      <div className="rel-file" key={f}>
                        {f}
                        {preview.SQL[f] && (
                          <details>
                            <summary>查看 SQL</summary>
                            <Copy value={preview.SQL[f]} />
                            <pre>{preview.SQL[f]}</pre>
                          </details>
                        )}
                      </div>
                    ))}
                  </div>
                </Dialog>
              )}
              {detail && (
                <Dialog
                  title={names[detail.Action] + '详情 · ' + short(detail.Revision)}
                  close={() => setDetail(undefined)}
                >
                  <p>
                    {detail.User}　{when(detail.Start)}　{detail.ID}　
                    {results[latest?.ID === detail.ID ? latest.Result : detail.Result]}
                  </p>
                  <LogView key={detail.ID} task={latest?.ID === detail.ID ? latest : detail} />
                </Dialog>
              )}
            </>
          )}
        </main>
      </div>
    </div>
  );
}
