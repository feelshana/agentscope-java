import React, { useEffect, useMemo, useState } from 'react';
import { Link, useSearchParams } from 'react-router-dom';
import { KnowledgeBreadcrumb } from '../components/KnowledgeWorkspace';
import Icon from '../components/Icon';
import { APP_BASE } from '../api/paths';
import { AccessToken, downloadSkill, getAccessToken, issueAccessToken, renewAccessToken, revokeAccessToken } from '../api/accessToken';
import { DatasetGroup, listGroups } from '../api/datasets';
import { copyText } from '../utils/clipboard';
import { ConnectField, connectFields, connectName, daysLeft, headerValue } from '../utils/mobileworkConnect';
import './MobileWorkPage.css';

const day = new Intl.DateTimeFormat('zh-CN', { year: 'numeric', month: 'long', day: 'numeric' });
const minute = new Intl.DateTimeFormat('zh-CN', { month: 'long', day: 'numeric', hour: '2-digit', minute: '2-digit' });

function CopyRow({ field, missing }: { field: ConnectField; missing: string }) {
  const [state, setState] = useState<'idle' | 'copied' | 'failed'>('idle');
  useEffect(() => { setState('idle'); }, [field.value]);
  useEffect(() => {
    if (state !== 'copied') return;
    const timer = setTimeout(() => setState('idle'), 2500);
    return () => clearTimeout(timer);
  }, [state]);
  return <div className="mwc-row">
    <dt>{field.label}</dt>
    <dd>
      {field.value
        ? <><code>{field.value}</code>
          <button type="button" className="da-btn mwc-copy" aria-label={`复制${field.label}`} onClick={() => {
            copyText(field.value).then(() => setState('copied'), () => setState('failed'));
          }}><Icon name={state === 'copied' ? 'check' : 'copy'} size="sm" />{state === 'copied' ? '已复制' : '复制'}</button></>
        : <span className="mwc-missing">{missing}</span>}
      {field.note && field.value && <small>{field.note}</small>}
      {state === 'failed' && <small className="mwc-error" role="alert">浏览器未允许复制，请选中左侧文字手动复制。</small>}
    </dd>
  </div>;
}

function SkillDownload({ topicId, name }: { topicId: string; name: string }) {
  const [state, setState] = useState<'idle' | 'busy' | 'saved'>('idle');
  const [error, setError] = useState('');
  useEffect(() => { setState('idle'); setError(''); }, [topicId]);
  const download = async () => {
    setState('busy'); setError('');
    try { await downloadSkill(topicId, name); setState('saved'); }
    catch (e) { setError(e instanceof Error ? e.message : '技能包下载失败，请重试'); setState('idle'); }
  };
  return <>
    <button type="button" className="da-btn da-btn-primary" disabled={state === 'busy'} onClick={() => void download()}>
      <Icon name={state === 'saved' ? 'check' : 'arrowDown'} size="sm" />{state === 'busy' ? '正在下载…' : state === 'saved' ? '已下载，点这里可再次下载' : '下载技能包'}</button>
    {error && <p className="mwc-error" role="alert">{error}</p>}
  </>;
}

/** spec184: everything a business user copies into MobileWork to ask an analysis topic there. */
export default function MobileWorkPage() {
  const [params, setParams] = useSearchParams();
  const [topics, setTopics] = useState<DatasetGroup[] | null>(null);
  const [token, setToken] = useState<AccessToken | null>(null);
  const [loadError, setLoadError] = useState('');
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);
  const [confirming, setConfirming] = useState<'replace' | 'revoke' | null>(null);
  const [attempt, setAttempt] = useState(0);
  const [autoCopy, setAutoCopy] = useState<'copied' | 'failed' | null>(null);

  useEffect(() => {
    const controller = new AbortController();
    setLoadError('');
    Promise.all([listGroups(controller.signal, false, { sort: 'name' }), getAccessToken(controller.signal)])
      .then(([groups, current]) => {
        setTopics(groups.filter(group => (group.publishedVersion ?? 0) > 0 && !group.deletionPending));
        setToken(current);
      })
      .catch(e => { if (!controller.signal.aborted) setLoadError(e instanceof Error ? e.message : '加载失败，请重试'); });
    return () => controller.abort();
  }, [attempt]);

  const requested = params.get('topic');
  // Never guess between topics: a wrong one connects fine and then answers from other data.
  const topic = topics?.find(item => item.id === requested) ?? (topics?.length === 1 ? topics[0] : undefined);
  const name = topic ? connectName(topic.id) : '';
  const fields = useMemo(() => topic ? connectFields(window.location.origin, APP_BASE, topic.id, token?.token ?? null) : [],
    [topic, token?.token]);

  const run = async (action: () => Promise<AccessToken>) => {
    setBusy(true); setError('');
    try {
      const next = await action();
      // Renewing leaves the token itself unchanged, so one still on screen stays there.
      setToken(previous => ({ ...next, token: next.token ?? (next.exists && action === renewAccessToken ? previous?.token ?? null : null) }));
      setConfirming(null);
      return next;
    } catch (e) { setError(e instanceof Error ? e.message : '操作失败，请重试'); return null; }
    finally { setBusy(false); }
  };

  const issue = async () => {
    setAutoCopy(null);
    const issued = await run(issueAccessToken);
    if (issued?.token) setAutoCopy(await copyText(headerValue(issued.token)).then(() => 'copied' as const, () => 'failed' as const));
  };

  return <div className="kw-page workspace-overview mwc-page">
    <KnowledgeBreadcrumb items={[{ label: '对话', to: '/chat' }, { label: '更多', to: '/more' }, { label: '接入 MobileWork' }]} />
    <div className="kw-scroll"><div className="kw-content">
      <div className="kw-pagehead"><div className="kw-heading"><h1>接入 MobileWork</h1>
        <p>照下面填一次，就能在 MobileWork 里直接问分析主题。不用装其他软件。</p></div></div>
      {loadError ? <div className="kw-alert" role="alert">{loadError} <button type="button" className="da-btn" onClick={() => setAttempt(value => value + 1)}>重试</button></div>
        : !topics || !token ? <p role="status">加载中…</p>
        : !topics.length ? <section className="overview-surface mwc-step"><h2>还没有可以接入的分析主题</h2><p>需要先有一个已发布、并且你有使用权限的分析主题。<Link to="/configure/datasets">查看分析主题</Link></p></section>
        : <>
          <section className="overview-surface mwc-step" aria-labelledby="mwc-topic">
            <h2 id="mwc-topic"><i>1</i>选择分析主题</h2>
            <select className="da-input mwc-select" aria-labelledby="mwc-topic" value={topic?.id ?? ''}
              onChange={event => setParams({ topic: event.target.value }, { replace: true })}>
              {!topic && <option value="" disabled>请选择</option>}
              {topics.map(item => <option key={item.id} value={item.id}>{item.name}</option>)}
            </select>
            <p>要接多个主题，就换一个主题，在 MobileWork 里再添加一个工具和技能，令牌用同一个。</p>
          </section>

          <section className="overview-surface mwc-step" aria-labelledby="mwc-token">
            <h2 id="mwc-token"><i>2</i>生成接入令牌</h2>
            {!token.exists ? <>
              <p>令牌 30 天有效，只能用来问数，权限和你在这里的一样。</p>
              <button type="button" className="da-btn da-btn-primary" disabled={busy} onClick={() => void issue()}>{busy ? '正在生成…' : '生成令牌'}</button>
            </> : <>
              {token.token
                ? <p className="mwc-once" role="status"><Icon name={autoCopy === 'copied' ? 'check' : 'info'} size="sm" /><span>
                  {autoCopy === 'copied' ? '令牌已生成，并且已经复制，可以直接粘贴到 MobileWork 的“请求头的值”。中途又复制了别的内容，就在第 3 步那一行重新点“复制”。'
                    : autoCopy === 'failed' ? '令牌已生成，但浏览器没有允许自动复制，请在第 3 步“请求头的值”那一行点“复制”。' : '令牌已生成。'}
                  它只在这次显示，离开页面后不能再看。</span></p>
                : <p>你已经有一个令牌。为了安全，这里不再显示；如果没有保存，请重新生成。</p>}
              <p className={token.expired ? 'mwc-error' : undefined}>
                {token.expiresAt && (token.expired ? `${day.format(new Date(token.expiresAt))}已到期，点“续期”就能继续用。`
                  : `${day.format(new Date(token.expiresAt))}到期，还剩 ${daysLeft(token.expiresAt, Date.now())} 天。`)}
                {token.lastUsedAt ? `上次使用：${minute.format(new Date(token.lastUsedAt))}。` : '还没有使用过。'}
              </p>
              {confirming ? <div className="mwc-confirm" role="group" aria-label="确认操作">
                <span>{confirming === 'replace' ? '重新生成后，MobileWork 里现在填的令牌会立即失效，要换成新的。' : '撤销后，MobileWork 里不能再用这个令牌问数。'}</span>
                <button type="button" className="da-btn da-btn-danger" disabled={busy} onClick={() => void (confirming === 'replace' ? issue() : run(revokeAccessToken))}>{confirming === 'replace' ? '确定重新生成' : '确定撤销'}</button>
                <button type="button" className="da-btn" disabled={busy} onClick={() => setConfirming(null)}>取消</button>
              </div> : <div className="mwc-actions">
                <button type="button" className={`da-btn${token.expired ? ' da-btn-primary' : ''}`} disabled={busy} onClick={() => void run(renewAccessToken)}>续期 30 天</button>
                <button type="button" className="da-btn" disabled={busy} onClick={() => setConfirming('replace')}>重新生成</button>
                <button type="button" className="da-btn" disabled={busy} onClick={() => setConfirming('revoke')}>撤销</button>
              </div>}
              <p>续期后令牌不变，MobileWork 里不用改。</p>
            </>}
            {error && <p className="mwc-error" role="alert">{error}</p>}
          </section>

          {!topic ? <p className="mwc-note">选好分析主题后，这里会列出要填到 MobileWork 的内容。</p> : <>
          <section className="overview-surface mwc-step" aria-labelledby="mwc-fill">
            <h2 id="mwc-fill"><i>3</i>填到 MobileWork</h2>
            <p>在 MobileWork 打开“专家工作区 → 工具 → 我的工具 → 添加工具 → 创建工具”，接入方式选 <strong>Streamable HTTP</strong>，再逐项填写：</p>
            <dl className="mwc-fields">{fields.map(field => <CopyRow key={field.label} field={field}
              missing={token.exists ? '令牌只在生成时显示一次。已经填过就不用动；没有保存，请在第 2 步重新生成。' : '先完成第 2 步，令牌会显示在这里。'} />)}</dl>
            <p>其他项不用填。点“提交”后打开工具卡片上的开关，<strong>变绿才算接好</strong>；提示连接失败，多半是“请求头的值”没有粘贴上。</p>
          </section>

          <section className="overview-surface mwc-step" aria-labelledby="mwc-skill">
            <h2 id="mwc-skill"><i>4</i>添加技能</h2>
            <p>技能告诉 MobileWork 什么时候来这里取数、怎样把答案完整转给你。每个主题只用添加一次。</p>
            <SkillDownload topicId={topic.id} name={name} />
            <p>在 MobileWork 打开“专家工作区 → 技能 → 添加技能 → 上传技能 → 选择压缩包”，选刚下载的 <code>{name}.zip</code>，不用解压。在“已安装技能”里看到 <code>{name}</code>，开关是绿色就好了。</p>
          </section>

          <section className="overview-surface mwc-step" aria-labelledby="mwc-ask">
            <h2 id="mwc-ask"><i>5</i>开始提问</h2>
            <ol className="mwc-ask">
              <li>在 MobileWork 点“新建任务”。</li>
              <li>在输入框下方的“技能”里选 <code>{name}</code>。</li>
              <li>在“工具”里确认 <code>{name}</code> 是打开的。</li>
              <li>直接提问，同一个任务里可以接着追问，不用再选技能。</li>
            </ol>
            <p>换个不相干的话题，请新建任务，重新选一次技能。</p>
          </section>
          </>}
          <p className="mwc-note"><Icon name="shield" size="sm" /><span>令牌代表你本人，不要发给别人或贴到对话里。问到的数据会进入 MobileWork 的对话记录，请按公司的数据要求使用。</span></p>
        </>}
    </div></div>
  </div>;
}
