import { useRef, useState } from 'react';
import { editRecommendedQuestion, getRecommendedTrialQuestion, regenerateRecommendedQuestion } from '../../api/modelingQuestions';
import type { RecommendedQuestion } from '../../api/modelingQuestions';
import Icon from '../Icon';

const message = (e: unknown) => e instanceof Error ? e.message : String(e);

/** One line, at most 200 characters (RecommendedQuestionService#MAX_QUESTION_CHARS). */
export const validRecommendedQuestion = (text: string) => {
  const t = text.trim();
  return t.length > 0 && t.length <= 200 && !/[\r\n]/.test(t);
};

/**
 * spec103: sets the knowledge base's query-page recommended question directly. The text is the
 * modeler's own and is not checked against confirmed questions, so caliber knowledge bases, which
 * have no query-optimization review, can set one too.
 */
export default function RecommendedQuestionSetting({ groupId }: { groupId: string }) {
  const dialog = useRef<HTMLDialogElement>(null);
  const [current, setCurrent] = useState<RecommendedQuestion | null>(null);
  const [text, setText] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');

  const open = async () => {
    setError('');
    dialog.current?.showModal();
    try {
      const value = await getRecommendedTrialQuestion(groupId);
      setCurrent(value);
      setText(value.question ?? '');
    } catch (e) { setError(message(e)); }
  };
  const save = async (question: string | null) => {
    setBusy(true); setError('');
    try {
      const value = question === null ? await regenerateRecommendedQuestion(groupId) : await editRecommendedQuestion(groupId, question.trim());
      setCurrent(value);
      setText(value.question ?? '');
      dialog.current?.close();
    } catch (e) { setError(message(e)); } finally { setBusy(false); }
  };
  const changed = text.trim() !== (current?.question ?? '').trim();

  return <>
    <button type="button" className="da-btn" onClick={() => void open()}><Icon name="settings" size="sm" />问数首页推荐</button>
    <dialog ref={dialog} className="mo-form-dialog qc-recommend-dialog" aria-labelledby={`rq-title-${groupId}`}
      onCancel={event => { if (busy) event.preventDefault(); }}>
      <header className="mo-dialog-head"><strong id={`rq-title-${groupId}`}>问数首页推荐设置</strong>
        <button type="button" className="da-btn da-btn-sm" aria-label="关闭" disabled={busy}
          onClick={() => dialog.current?.close()}><Icon name="close" size="sm" /></button></header>
      <div className="mo-dialog-body">
        <p className="da-small">用户在问数页新建对话并选择此分析主题时，空输入框会预填这道题。直接填写即可，保存后立即生效，不需要先在问数优化中确认。</p>
        <input className="da-input" aria-label="问数首页推荐问题" value={text} maxLength={200} disabled={busy}
          placeholder="例如：咪咕视频 2026 年考核指标完成情况"
          onChange={event => { setError(''); setText(event.target.value); }} />
        {current?.manual === false && current.question && <p className="da-small">当前为系统自动生成。</p>}
        {text.trim() !== '' && !validRecommendedQuestion(text) && <p className="mo-error" role="status">推荐问题须为一行，最多 200 字。</p>}
        {error && <p role="alert" className="mo-error">{error}</p>}
      </div>
      <footer className="mo-dialog-footer">
        <button type="button" className="da-btn" disabled={busy} onClick={() => void save(null)}>恢复自动推荐</button>
        <button type="button" className="da-btn da-btn-primary" disabled={busy || !validRecommendedQuestion(text) || !changed}
          onClick={() => void save(text)}>{busy ? '保存中…' : '保存推荐问题'}</button>
      </footer>
    </dialog>
  </>;
}
