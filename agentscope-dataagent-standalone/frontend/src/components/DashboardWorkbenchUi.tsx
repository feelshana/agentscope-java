import { useEffect, useId, useRef, useState } from 'react';
import Icon, { IconName } from './Icon';

/** A dashboard-shaped mark distinguishes this assistant without changing the shared brand. */
export function DashboardAssistantMark({ small = false }: { small?: boolean }) {
  return <span className={`dashboard-assistant-mark${small ? ' is-small' : ''}`} aria-hidden="true"><svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.65" strokeLinecap="round" strokeLinejoin="round"><rect x="3.5" y="3.5" width="6.5" height="6.5" rx="1.6" /><rect x="13" y="3.5" width="7.5" height="4.5" rx="1.4" /><rect x="3.5" y="13" width="6.5" height="7.5" rx="1.6" /><path d="M13.5 20v-5.5M17 20v-8.5M20.5 20v-3.5" /></svg></span>;
}

export function DashboardMoreMenu({ canEdit, disabled, onInfo, onPermissions, versionAction, onCopy, onRestore }: {
  canEdit: boolean; disabled: boolean; onInfo: () => void; onPermissions: () => void; onCopy?: () => void; onRestore?: () => void; versionAction?: { label: string; onClick: () => void };
}) {
  const [open, setOpen] = useState(false);
  const root = useRef<HTMLDivElement>(null), trigger = useRef<HTMLButtonElement>(null), menu = useRef<HTMLDivElement>(null);
  const id = useId();
  useEffect(() => {
    if (!open) return;
    const outside = (event: PointerEvent) => { if (!root.current?.contains(event.target as Node)) setOpen(false); };
    const escape = (event: KeyboardEvent) => { if (event.key === 'Escape') { event.preventDefault(); setOpen(false); trigger.current?.focus(); } };
    const frame = requestAnimationFrame(() => menu.current?.querySelector<HTMLButtonElement>('button:not(:disabled)')?.focus());
    document.addEventListener('pointerdown', outside); document.addEventListener('keydown', escape);
    return () => { cancelAnimationFrame(frame); document.removeEventListener('pointerdown', outside); document.removeEventListener('keydown', escape); };
  }, [open]);
  const choose = (action: () => void) => { setOpen(false); trigger.current?.focus(); action(); };
  return <div className="dashboard-more" ref={root}>
    <button ref={trigger} type="button" className="dashboard-more-trigger dashboard-icon-button" aria-label="看板更多操作" title="更多操作" aria-haspopup="menu" aria-expanded={open} aria-controls={open ? id : undefined} onClick={() => setOpen(value => !value)} onKeyDown={event => { if (event.key === 'ArrowDown' || event.key === 'ArrowUp') { event.preventDefault(); setOpen(true); } }}><Icon name="moreHorizontal" /></button>
    {open && <div ref={menu} id={id} role="menu" aria-label="看板操作" className="dashboard-more-menu" onKeyDown={event => {
      if (event.key === 'Tab') { setOpen(false); return; }
      if (!['ArrowDown', 'ArrowUp', 'Home', 'End'].includes(event.key)) return;
      event.preventDefault(); const items = Array.from(menu.current?.querySelectorAll<HTMLButtonElement>('button:not(:disabled)') || []);
      const visible = items.filter(item => item.offsetParent !== null), index = visible.indexOf(document.activeElement as HTMLButtonElement);
      visible[event.key === 'Home' ? 0 : event.key === 'End' ? visible.length - 1 : (index + (event.key === 'ArrowDown' ? 1 : -1) + visible.length) % visible.length]?.focus();
    }}>
      <button type="button" role="menuitem" disabled={canEdit && disabled} onClick={() => choose(onInfo)}><Icon name={canEdit ? 'edit' : 'info'} size="sm" /><span>{canEdit ? '编辑信息' : '看板信息'}<small>{canEdit ? '名称与描述' : '描述与数据来源'}</small></span></button>
      <button type="button" role="menuitem" onClick={() => choose(onPermissions)}><Icon name="shield" size="sm" /><span>访问权限<small>查看成员访问范围</small></span></button>
      {onCopy && <button type="button" role="menuitem" disabled={disabled} onClick={() => choose(onCopy)}><Icon name="edit" size="sm" /><span>另存为新仪表盘</span></button>}
      {onRestore && <button type="button" role="menuitem" disabled={disabled} onClick={() => choose(onRestore)}><Icon name="link" size="sm" /><span>恢复至已发布版本</span></button>}
      {versionAction && <button type="button" role="menuitem" className="dashboard-more-version" disabled={disabled} onClick={() => choose(versionAction.onClick)}><Icon name="link" size="sm" /><span>{versionAction.label}</span></button>}
    </div>}
  </div>;
}

type WorkbenchPrompt = { title: string; icon: IconName; prompt: string; readOnly?: boolean };

const STARTERS: (WorkbenchPrompt & { detail: string })[] = [
  { title: '业务总览', detail: '核心指标 · 趋势 · 排名', icon: 'chart', prompt: '基于当前知识库，生成一张业务总览看板，包含可用的核心指标、趋势和排名。先核实数据范围和指标口径，再选择合适的图表。' },
  { title: '趋势变化', detail: '按日、周或月看变化', icon: 'graph', prompt: '帮我生成一张趋势分析看板，先查看当前知识库有哪些可分析的时间字段和指标，再选择合适的日、周或月粒度，展示趋势与关键变化。' },
  { title: '结构对比', detail: '区域 · 渠道 · 类别', icon: 'sliders', prompt: '基于当前知识库可用的分类维度，生成一张结构对比看板。选择适合的区域、渠道或类别，对比核心指标的分布与占比；只使用已有数据。' },
  { title: 'Top 排名', detail: '找出表现最突出的对象', icon: 'list', prompt: '帮我生成一张排名分析看板，基于当前知识库选择有意义的指标与对象，展示Top排名、贡献占比和明细，并说明排序依据与统计范围。' },
  { title: '异常波动', detail: '发现变化 · 定位线索', icon: 'search', prompt: '基于当前知识库生成一张波动分析看板，展示关键指标随时间的变化，并按已有维度对比。仅在数据支持时标注异常，不把波动直接解释为因果。' },
  { title: '帮我选方向', detail: '从当前数据中寻找灵感', icon: 'compose', prompt: '先看看这个知识库的数据范围和可用指标，推荐几个有价值的看板方向，简要说明各自适合解决什么问题，暂时不用生成页面。' },
];

export function DashboardConversationStarters({ onPick, disabled }: { onPick: (text: string) => void; disabled: boolean }) {
  return <div className="dashboard-chat-welcome"><h2>从一个问题，开始一张看板</h2><p>选个方向，补充你的想法。</p><div className="dashboard-starter-grid">{STARTERS.map(item => <button type="button" key={item.title} disabled={disabled} onClick={() => onPick(item.prompt)}><span className="dashboard-starter-icon"><Icon name={item.icon} size="sm" /></span><strong>{item.title}</strong><small>{item.detail}</small></button>)}</div><span className="dashboard-starter-hint">点选填入输入框，修改后即可发送</span></div>;
}

const EDIT_PROMPTS: WorkbenchPrompt[] = [
  { title: '下一个分析方向', icon: 'search', prompt: '基于当前看板和知识库，推荐三个值得延伸的分析方向，说明各自能回答什么业务问题、需要哪些数据。先给建议，暂不修改看板。' },
  { title: '改成趋势看板', icon: 'graph', prompt: '把当前看板改成以趋势为主，突出核心指标随时间的变化。沿用已确认的统计口径，根据数据覆盖选择日、周或月粒度。' },
  { title: '优化布局和配色', icon: 'sliders', prompt: '优化当前看板的布局、配色和图表可读性，优先突出核心指标，保留现有数据来源、查询和统计口径。' },
  { title: '补充对比分析', icon: 'chart', prompt: '检查现有指标和维度，给当前看板补充一项最有价值的对比分析。先核实对比对象、统计范围和数据覆盖，再添加合适的图表，保留现有面板。' },
];

const PANEL_PROMPTS: WorkbenchPrompt[] = [
  { title: '只读检查', icon: 'search', readOnly: true, prompt: '只读检查选中的面板。请说明当前标题、展示方式和筛选条件，不修改草稿。' },
  { title: '优化图表样式', icon: 'sliders', prompt: '只优化选中面板的样式和标签可读性，保留现有数据、指标口径和其他面板。' },
  { title: '改进图表表达', icon: 'chart', prompt: '核对选中面板的数据及分析目标，选择更合适的图表类型或排序方式，只调整这个面板，保留统计口径。' },
];

export function DashboardPromptPicker({ scope, disabled, open, pending, canAppend, onToggle, onDismiss, onPick, onApply }: {
  scope: 'create' | 'board' | 'panel';
  disabled: boolean;
  open: boolean;
  pending?: string;
  canAppend: boolean;
  onToggle: () => void;
  onDismiss: () => void;
  onPick: (text: string, readOnly?: boolean) => void;
  onApply: (mode: 'append' | 'replace') => void;
}) {
  const id = useId();
  const root = useRef<HTMLDivElement>(null);
  const trigger = useRef<HTMLButtonElement>(null);
  const content = useRef<HTMLElement>(null);
  const visible = open && !disabled;
  const prompts = scope === 'board' ? EDIT_PROMPTS : scope === 'panel' ? PANEL_PROMPTS : STARTERS;

  useEffect(() => {
    if (!visible) return;
    const outside = (event: PointerEvent) => {
      if (!root.current?.contains(event.target as Node)) onDismiss();
    };
    document.addEventListener('pointerdown', outside);
    return () => document.removeEventListener('pointerdown', outside);
  }, [visible, onDismiss]);

  useEffect(() => {
    if (visible) content.current?.querySelector<HTMLButtonElement>('[data-prompt-focus]:not(:disabled)')?.focus();
  }, [visible, pending]);

  const close = () => { onDismiss(); trigger.current?.focus(); };
  return <div className="dashboard-prompt-control" ref={root}
    onBlur={event => { if (visible && event.relatedTarget && !event.currentTarget.contains(event.relatedTarget)) onDismiss(); }}
    onKeyDown={event => { if (visible && event.key === 'Escape') { event.stopPropagation(); close(); } }}>
    <button ref={trigger} type="button" className="dashboard-prompt-trigger" disabled={disabled}
      aria-expanded={visible} aria-controls={visible ? id : undefined} onClick={onToggle}>
      <span className="dashboard-prompt-mark" aria-hidden="true">✧</span>快捷提示
    </button>
    {visible && <section ref={content} id={id} className="dashboard-prompt-popover" aria-label="快捷提示">
      <header><strong>{pending ? '使用这条提示' : scope === 'panel' ? '当前面板的提示' : '快捷提示'}</strong>
        <button type="button" className="dashboard-prompt-close" aria-label="关闭快捷提示" onClick={close}><Icon name="close" size="sm" /></button>
      </header>
      {pending ? <>
        <p className="dashboard-prompt-text">{pending}</p>
        {!canAppend && <p className="dashboard-prompt-limit">追加后将超过 12,000 字，请缩短输入后再追加。</p>}
        <div className="dashboard-prompt-actions">
          <button type="button" data-prompt-focus={!canAppend ? '' : undefined} onClick={() => onApply('replace')}>替换草稿</button>
          <button type="button" data-prompt-focus={canAppend ? '' : undefined} disabled={!canAppend} onClick={() => onApply('append')}>追加到末尾</button>
        </div>
      </> : <div className="dashboard-prompt-choices">{prompts.map((item, index) =>
        <button key={item.title} type="button" data-prompt-focus={index === 0 ? '' : undefined} onClick={() => onPick(item.prompt, item.readOnly)}>
          <Icon name={item.icon} size="sm" />{item.title}
        </button>)}</div>}
    </section>}
  </div>;
}
