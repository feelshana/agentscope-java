import React, { useEffect, useId, useRef, useState } from 'react';
import Icon from '../../components/Icon';

export const mainBranch = 'develop-2.0';

export function matchingBranches(branches: string[], current: string | undefined, search: string) {
  const term = search.trim().toLowerCase();
  const rank = (name: string) => name === current ? 0 : name === mainBranch ? 1 : 2;
  return branches
    .filter((name) => name.toLowerCase().includes(term))
    .sort((a, b) => rank(a) - rank(b) || a.localeCompare(b, 'en'));
}

type Props = {
  branches: string[];
  current?: string;
  value: string;
  loading: boolean;
  disabled: boolean;
  onChange: (branch: string) => void;
};

export default function ReleaseBranchPicker({ branches, current, value, loading, disabled, onChange }: Props) {
  const id = useId();
  const trigger = useRef<HTMLButtonElement>(null);
  const [open, setOpen] = useState(false);
  const [term, setTerm] = useState('');
  const [active, setActive] = useState(0);
  const options = open ? matchingBranches(branches, current, term) : [];
  const unavailable = disabled || loading || !branches.length;
  useEffect(() => {
    if (unavailable) setOpen(false);
  }, [unavailable]);
  useEffect(() => {
    if (open) document.getElementById(`${id}-${active}`)?.scrollIntoView({ block: 'nearest' });
  }, [open, active, id, term]);

  function show() {
    setTerm('');
    setActive(0);
    setOpen(true);
  }
  function close() {
    setOpen(false);
    trigger.current?.focus();
  }
  function pick(name: string) {
    if (name !== value) onChange(name);
    close();
  }
  return (
    <div className="rel-branch" onBlur={(e) => {
      if (!e.currentTarget.contains(e.relatedTarget)) setOpen(false);
    }}>
      <button ref={trigger} type="button" className="rel-branch-trigger"
        aria-label={`发布分支，${value || '未选择'}`} title={value} aria-haspopup="listbox"
        aria-controls={open ? id : undefined} aria-expanded={open} disabled={unavailable}
        onClick={open ? close : show}
        onKeyDown={(e) => {
          if (e.key === 'ArrowDown' || e.key === 'ArrowUp') {
            e.preventDefault();
            show();
          }
        }}>
        <span>{loading ? '正在获取分支…' : value || '选择远程分支'}</span>
        <Icon name="chevron" size="sm" />
      </button>
      {open && !unavailable && (
        <div className="rel-branch-menu">
          <div className="rel-branch-search">
            <Icon name="search" size="sm" />
            <input autoFocus role="combobox" aria-label="搜索分支" placeholder="搜索分支" autoComplete="off"
              aria-controls={id} aria-expanded="true" aria-autocomplete="list"
              aria-activedescendant={options[active] ? `${id}-${active}` : undefined}
              value={term} onChange={(e) => { setTerm(e.target.value); setActive(0); }}
              onKeyDown={(e) => {
                if (e.nativeEvent.isComposing) return;
                if (e.key === 'Escape') close();
                else if (e.key === 'Enter' && options[active]) pick(options[active]);
                else if (e.key === 'ArrowDown' || e.key === 'ArrowUp') {
                  setActive((i) => Math.max(0, Math.min(options.length - 1, i + (e.key === 'ArrowDown' ? 1 : -1))));
                } else return;
                e.preventDefault();
              }} />
            <small>{options.length} 个</small>
          </div>
          <div id={id} role="listbox" aria-label="远程分支" className="rel-branch-options">
            {options.map((name, index) => (
              <button key={name} id={`${id}-${index}`} type="button" role="option" tabIndex={-1}
                aria-selected={value === name} className={active === index ? 'is-active' : ''}
                onMouseDown={(e) => e.preventDefault()} onClick={() => pick(name)}>
                <span>{name}</span>
                {name === current && <small>运行中</small>}
                {name === value && <Icon name="check" size="sm" />}
              </button>
            ))}
          </div>
          {!options.length && <p>没有匹配的远程分支</p>}
        </div>
      )}
    </div>
  );
}
