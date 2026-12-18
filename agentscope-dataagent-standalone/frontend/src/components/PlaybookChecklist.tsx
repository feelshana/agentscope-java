import type { PlaybookChecklist as Checklist } from '../utils/playbookSteps';

const MARKS = { done: '✓', skipped: '–', pending: '○' } as const;
const STATUS = { done: '已完成', skipped: '已跳过', pending: '未记录' } as const;

/** spec171 P3: the steps of an analysis playbook and how far the answer got, like a task list. */
export default function PlaybookChecklist({ checklist, finished }: { checklist: Checklist; finished: boolean }) {
  const done = checklist.steps.filter(s => s.status !== 'pending').length;
  return <section className="da-playbook" aria-label={`分析思路：${checklist.title}`}>
    <header className="da-playbook-head">
      <strong>分析思路 · {checklist.title}</strong>
      <span className="da-small">{done}/{checklist.steps.length} 步</span>
    </header>
    <ol className="da-playbook-steps">
      {checklist.steps.map(step => {
        const missed = finished && step.status === 'pending';
        return <li key={step.step} className={`da-playbook-step is-${step.status}${missed ? ' is-missed' : ''}`}>
          <span className="da-playbook-mark" aria-label={missed ? '未执行也未写明原因' : STATUS[step.status]}>{MARKS[step.status]}</span>
          <div>
            <div>{step.step}. {step.text}</div>
            {step.note && <div className="da-small">{step.status === 'skipped' ? '跳过：' : ''}{step.note}
              {step.results && step.results.length > 0 && <span className="da-playbook-refs">（{step.results.join('、')}）</span>}</div>}
            {missed && <div className="da-small da-playbook-missed">这一步没有执行，也没有写明跳过原因</div>}
          </div>
        </li>;
      })}
    </ol>
  </section>;
}
