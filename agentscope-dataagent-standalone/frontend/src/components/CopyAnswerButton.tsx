import React, { useEffect, useState } from 'react';
import Icon from './Icon';
import { copyText } from '../utils/clipboard';
import './ConversationPolish.css';

/** Copies an answer or a question; `label` names what is copied (回答 by default). */
export default function CopyAnswerButton({ text, label = '回答' }: { text: string; label?: string }) {
  const [status, setStatus] = useState<'idle' | 'copied' | 'failed'>('idle');
  const [busy, setBusy] = useState(false);
  useEffect(() => { setStatus('idle'); }, [text]);
  useEffect(() => {
    if (status !== 'copied') return;
    const timer = setTimeout(() => setStatus('idle'), 2500);
    return () => clearTimeout(timer);
  }, [status]);
  return <div className="da-answer-copy">
    <button type="button" className="answer-action-button" aria-label={status === 'copied' ? '已复制' : `复制${label}`} data-tooltip={status === 'copied' ? '已复制' : `复制${label}`} disabled={busy || !text.trim()} onClick={async () => {
      setBusy(true);
      try { await copyText(text); setStatus('copied'); }
      catch { setStatus('failed'); }
      finally { setBusy(false); }
    }}><Icon name={status === 'copied' ? 'check' : 'copy'} /></button>
    <span className={status === 'failed' ? 'da-copy-error' : 'da-visually-hidden'} role="status" aria-live="polite">{status === 'failed' ? `浏览器未允许复制，请选择${label}文字手动复制。` : status === 'copied' ? `${label}已复制到剪贴板` : ''}</span>
  </div>;
}
