import { useCallback, useEffect, useRef, useState, type ReactNode } from 'react';
import { judgeCalibers, verifyCalibers } from '../../api/calibers';
import type { CaliberCheck, CaliberTable } from '../../api/calibers';
import Icon from '../Icon';
import { conditionLines, formatWhereConditions, isRedundantConditionText, stepProgress, whereClause } from './caliberPresentation';
import CaliberStepper from './CaliberStepper';

const message = (e: unknown) => e instanceof Error ? e.message : String(e);
const typing = (target: EventTarget | null) => target instanceof HTMLElement
  && (target.isContentEditable || ['INPUT', 'TEXTAREA', 'SELECT'].includes(target.tagName));
type CaseState = 'pass' | 'fail' | 'todo' | 'error';
const STATE: Record<CaseState, { mark: string; label: string }> = {
  pass: { mark: '✓', label: '符合' }, fail: { mark: '✕', label: '不符合 · 已退回核对' },
  todo: { mark: '', label: '待判定' }, error: { mark: '!', label: '展开失败' },
};

/**
 * spec153 verification: one generated question per caliber, expanded on the draft and checked by the
 * database without running it (ADR0132). The person compares the conditions and judges each one;
 * "does not match" sends the caliber back to review.
 */
export default function CaliberVerify({ groupId, table, item, onItem, onReplace, onBack, onReview, onCheck, onPublish, onDimensions, onCalibers, completionAction, completionMessage }: {
  onPublish?: () => void;
  onDimensions?: () => void;
  onCalibers?: () => void;
  completionAction: ReactNode;
  completionMessage: string;
  groupId: string;
  table: CaliberTable;
  item: string | null;
  onItem: (item: string) => void;
  onReplace: (table: CaliberTable) => void;
  onBack: () => void;
  onReview: (item: string | null) => void;
  onCheck: () => void;
}) {
  const [checks, setChecks] = useState<CaliberCheck[] | null>(null);
  const [busy, setBusy] = useState('');
  const [error, setError] = useState('');
  // A judged case shows its verdict; buttons come back only when the person chooses to judge again.
  const [rejudge, setRejudge] = useState<string | null>(null);
  const progress = stepProgress(table);
  const reviewedAll = progress.reviewed === progress.reviewTotal && table.conflicts.length === 0;
  const listPath = table.listPath;

  const names = table.rows.filter(r => r.review !== 'REVIEW_PENDING').map(r => r.name);
  const namesKey = names.join('\n');

  const run = useCallback(async (allNames?: string[]) => {
    if (!listPath) return;
    setBusy('verify'); setError(''); setChecks(null);
    try {
      const target = allNames && allNames.length > 0 ? allNames : undefined;
      setChecks(await verifyCalibers(groupId, listPath, target));
    } catch (e) { setError(message(e)); } finally { setBusy(''); }
  }, [groupId, listPath]);
  const started = useRef(false);
  const waiting = table.rows.some(r => r.review === 'VERIFY_PENDING' || r.review === 'PROBLEM');
  useEffect(() => {
    // Only auto-expand when there are unverified/problem calibers; fully passed tables open instantly
    // and let the user expand the latest compiled SQL on demand instead of blocking for ~20s.
    if (started.current || !reviewedAll || !names.length || !waiting) return;
    started.current = true;
    void run();
  }, [reviewedAll, waiting, namesKey, run]); // eslint-disable-line react-hooks/exhaustive-deps

  const stateOf = (name: string): CaseState => {
    const check = checks?.find(c => c.caliber === name);
    if (check?.error) return 'error';
    const review = table.rows.find(r => r.name === name)?.review;
    return review === 'PASSED' ? 'pass' : review === 'PROBLEM' ? 'fail' : 'todo';
  };
  const current = names.find(n => n === item) ?? names.find(n => stateOf(n) === 'todo') ?? names[0] ?? null;
  const check = checks?.find(c => c.caliber === current) ?? null;
  const row = table.rows.find(r => r.name === current) ?? null;
  const counts = { pass: 0, fail: 0, todo: 0, error: 0 };
  names.forEach(n => counts[stateOf(n)]++);
  const total = names.length || 1;
  const finished = names.length > 0 && counts.todo === 0 && counts.error === 0;
  const judging = !!current && !!check && !check.error && (stateOf(current) === 'todo' || rejudge === current);

  const judge = async (verdict: 'EXPECTED' | 'PROBLEM') => {
    if (!listPath || !current || !check || check.error || busy) return;
    setBusy('judge'); setError('');
    try {
      const next = await judgeCalibers(groupId, listPath, { [current]: verdict });
      onReplace(next);
      setRejudge(null);
      const after = names.indexOf(current);
      const following = [...names.slice(after + 1), ...names.slice(0, after)]
        .find(n => next.rows.find(r => r.name === n)?.review === 'VERIFY_PENDING' && checks?.some(c => c.caliber === n && !c.error));
      if (following) onItem(following);
    } catch (e) { setError(message(e)); } finally { setBusy(''); }
  };

  const move = (delta: number) => {
    if (!names.length) return;
    const at = Math.max(0, names.indexOf(current ?? ''));
    onItem(names[(at + delta + names.length) % names.length]);
  };
  const keys = useRef({ move, judge, judging });
  keys.current = { move, judge, judging };
  useEffect(() => {
    const onKey = (event: KeyboardEvent) => {
      if (event.ctrlKey || event.metaKey || event.altKey || typing(event.target)) return;
      const key = event.key.toLowerCase();
      if (key === 'j') { event.preventDefault(); keys.current.move(1); }
      else if (key === 'k') { event.preventDefault(); keys.current.move(-1); }
      else if (key === 'y' && keys.current.judging) { event.preventDefault(); void keys.current.judge('EXPECTED'); }
      else if (key === 'n' && keys.current.judging) { event.preventDefault(); void keys.current.judge('PROBLEM'); }
    };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, []);

  const compiledWhere = check ? whereClause(check.segment) : null;
  const wherePredicates = formatWhereConditions(compiledWhere);
  const rowLines = row ? conditionLines(row) : [];
  const showRowCondition = !!row?.condition && !isRedundantConditionText(row.condition, rowLines);

  return <div className="cw-step-page">
    <CaliberStepper table={table} step="verify" onBack={onBack} onCheck={onCheck} onPublish={onPublish} onDimensions={onDimensions} onCalibers={onCalibers}
      onStep={next => { if (next === 'review') onReview(current); }}
      extraAction={<span className="cw-verify-shield"><Icon name="shield" size="sm" />仅编译校验，不扫描业务数据</span>} />
    {error && <div role="alert" className="da-alert da-alert-error">{error}</div>}
    {!reviewedAll ? <div className="da-card sm-empty">
      <p>还有 {progress.reviewTotal - progress.reviewed} 项未核对{table.conflicts.length ? `、${table.conflicts.length} 个冲突` : ''}。全部核对后再验证，验证问题按核对过的内容生成。</p>
      <button type="button" className="da-btn da-btn-primary" onClick={() => onReview(null)}>回到核对</button></div>
    : <div className="cw-review">
      <aside className="cw-queue" aria-label="验证问题">
        <div className="cw-verify-head">
          <div className="cw-verify-title"><strong>验证问题</strong><span className="mo-grow" />
            <button type="button" className="da-btn da-btn-sm" disabled={!!busy} onClick={() => void run(names)}>
              {busy === 'verify' ? '展开中…' : checks ? '重新展开' : '展开全部 SQL'}</button></div>
          <div className="cw-bar" role="img" aria-label={`符合 ${counts.pass}，不符合 ${counts.fail}，待判定 ${counts.todo + counts.error}`}>
            <span className="cw-bar-pass" style={{ width: `${(counts.pass / total) * 100}%` }} />
            <span className="cw-bar-fail" style={{ width: `${(counts.fail / total) * 100}%` }} /></div>
          <div className="da-small">符合 {counts.pass} · 不符合 {counts.fail} · 待判定 {counts.todo + counts.error}</div>
        </div>
        <div className="cw-queue-list">
          {names.map(n => {
            const s = stateOf(n);
            const c = checks?.find(x => x.caliber === n);
            return <button key={n} type="button" className={`cw-case cw-case-${s} ${n === current ? 'cw-queue-on' : ''}`} aria-current={n === current} onClick={() => onItem(n)}>
              <span className="cw-case-dot" aria-hidden="true">{STATE[s].mark}</span>
              <span className="cw-case-text">
                <span>{c?.question ?? n}</span>
                <span className="da-small">{c?.question ? `${n} · ${STATE[s].label}` : STATE[s].label}</span>
              </span>
            </button>;
          })}
        </div>
      </aside>

      <main className="cw-detail">
        <div className="cw-detail-body">
          {!current ? <p className="da-small">没有可验证的口径。</p>
          : busy === 'verify' && !check ? <div className="cw-verify-wait" role="status">
              <span className="cw-verify-wait-icon" aria-hidden="true"><span className="da-spinner" /></span>
              <h2>正在准备验证问题</h2>
              <p>系统正在按已核对的口径生成问题，并展开、校验 SQL。口径较多时，准备可能需要一点时间。</p>
              <p>准备好后，问题会自动显示。届时可逐题对照取数条件，判定是否符合口径。</p>
            </div>
          : stateOf(current) === 'pass' && !check ? <div className="cw-row">
              <div className="cw-row-title"><h2>{current}</h2><span className="mo-pill mo-green">已判定符合</span></div>
              <div className="cw-verify-passed-box">
                <p>{row?.verifiedBy ? `${row.verifiedBy} 已完成验证并判定符合。` : '已完成验证并判定符合。'}如口径发生改动，将自动重新进入核对与验证流程。</p>
                <button type="button" className="da-btn da-btn-sm" disabled={!!busy} onClick={() => void run([current])}>
                  {busy === 'verify' ? '正在展开…' : '展开查看编译 SQL'}</button>
              </div>
              {row && <section className="cw-block cw-compare-card" aria-label="口径要求">
                <div className="cw-compare-head"><h3>口径要求</h3><span className="da-small">已核对的业务定义</span></div>
                {showRowCondition && <p className="cw-condition-text">{row.condition}</p>}
                <dl className="cw-conditions">{rowLines.map(line => <div key={line.column} className={line.unrestricted ? 'cw-unrestricted' : ''}>
                  <dt><code>{line.column}</code></dt>
                  <dd><span className={`cw-cond-val-pill${line.unrestricted ? ' is-unrestricted' : ''}`}>{line.text}</span></dd>
                </div>)}</dl>
              </section>}
            </div>
          : !check ? <p className="da-small">点「展开全部 SQL」为口径生成验证问题。</p>
          : <div className="cw-row">
            <div className="da-small">验证口径「{check.caliber}」· 仅展开并经数据库语法校验，不执行查询</div>
            <div className="cw-row-title"><h2>{check.question}</h2>
              <span className={`mo-pill ${stateOf(current) === 'pass' ? 'mo-green' : stateOf(current) === 'todo' ? 'mo-amber' : 'cw-pill-problem'}`}>{STATE[stateOf(current)].label}</span></div>
            {check.error ? <div role="alert" className="da-alert da-alert-error">查询展开失败：{check.error}。回到核对修改口径，或让助手修正清单。</div> : <>
              <div className="cw-compare">
                <section className="cw-block cw-compare-card" aria-label="口径要求">
                  <div className="cw-compare-head"><h3>口径要求</h3><span className="da-small">已核对的业务定义</span></div>
                  {showRowCondition && <p className="cw-condition-text">{row?.condition}</p>}
                  <dl className="cw-conditions">{rowLines.map(line => <div key={line.column} className={line.unrestricted ? 'cw-unrestricted' : ''}>
                    <dt><code>{line.column}</code></dt>
                    <dd><span className={`cw-cond-val-pill${line.unrestricted ? ' is-unrestricted' : ''}`}>{line.text}</span></dd>
                  </div>)}</dl>
                </section>
                <section className="cw-block cw-compare-card cw-compare-sql" aria-label="编译 WHERE 条件">
                  <div className="cw-compare-head"><h3>编译 WHERE 条件</h3><span className="da-small">已自动过滤内部标签列</span></div>
                  {wherePredicates.length > 0 ? <ul className="cw-where-list">
                    {wherePredicates.map((predicate, idx) => <li key={idx}><code>{predicate}</code></li>)}
                  </ul> : <p className="cw-where-empty">无 WHERE 过滤条件（直接按口径取整表汇总）。</p>}
                </section>
              </div>
              <details className="cw-generated">
                <summary className="da-small">查看底层查询与展开 SQL（仅用于技术复核）</summary>
                <div className="cw-sql-stack">
                  <div><span className="da-small">平台生成的查询</span><pre className="cw-sql">{check.query}</pre></div>
                  {check.expanded && <div><span className="da-small">展开后的完整 SQL</span><pre className="cw-sql">{check.expanded}</pre></div>}
                  <div><span className="da-small">查询模板原始片段</span><pre className="cw-sql">{check.segment}</pre></div>
                </div>
              </details>
            </>}
          </div>}
          {finished && <div className="cw-done" role="status">
            这张表的口径都已判定{counts.fail ? `，${counts.fail} 个不符合，已退回核对，修改后重新核对和验证。` : '，全部符合。'}
            {!counts.fail && completionMessage}</div>}
        </div>
        <footer className="cw-actions">
          {judging ? <>
            <span className="da-small cw-keys"><kbd>K</kbd> 上一题　<kbd>J</kbd> 下一题　<kbd>Y</kbd> 符合　<kbd>N</kbd> 不符合</span>
            <span className="mo-grow" />
            {rejudge === current && <button type="button" className="da-btn" disabled={!!busy} onClick={() => setRejudge(null)}>取消</button>}
            <button type="button" className="da-btn cw-btn-danger" disabled={!!busy} onClick={() => void judge('PROBLEM')}>不符合，退回核对</button>
            <button type="button" className="da-btn da-btn-primary" disabled={!!busy} onClick={() => void judge('EXPECTED')}>
              {busy === 'judge' ? '提交中…' : '符合，下一题'}</button>
          </> : <>
            <span className="da-small cw-keys"><kbd>K</kbd> 上一题　<kbd>J</kbd> 下一题{current && stateOf(current) !== 'todo' ? ` · 「${current}」${STATE[stateOf(current)].label}` : ''}</span>
            <span className="mo-grow" />
            {current && check && !check.error && stateOf(current) !== 'todo' &&
              <button type="button" className="da-btn" onClick={() => setRejudge(current)}>重新判定</button>}
            {finished && counts.fail > 0 && <button type="button" className="da-btn da-btn-primary" onClick={() => onReview(null)}>去修改</button>}
            {finished && counts.fail === 0 && completionAction}
          </>}
        </footer>
      </main>
    </div>}
  </div>;
}
