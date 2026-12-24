import React, { useEffect, useId, useRef, useState } from 'react';
import Icon from '../../components/Icon';

export const mainBranch = 'develop-2.0';

// Match Settings.valid. The deployer still enforces the configured scope and fetches the exact head.
export function validBranch(name: string) {
  return /^[a-zA-Z0-9_][a-zA-Z0-9_./-]{0,190}$/.test(name) &&
    name !== 'HEAD' && !name.includes('..') && !name.endsWith('.') &&
    name.split('/').every((part) => part && !part.startsWith('.') && !part.endsWith('.lock'));
}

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
  disabled: boolean;
  onChange: (branch: string) => void;
};

export default function ReleaseBranchPicker({ branches, current, value, disabled, onChange }: Props) {
  const id = useId();
  const input = useRef<HTMLInputElement>(null);
  const [open, setOpen] = useState(false);
  const [filtering, setFiltering] = useState(false);
  const [active, setActive] = useState('');
  const options = open ? matchingBranches(branches, current, filtering ? value : '') : [];
  const expanded = open && !disabled && options.length > 0;
  const index = options.indexOf(active);
  useEffect(() => {
    if (index >= 0) document.getElementById(`${id}-${index}`)?.scrollIntoView({ block: 'nearest' });
  }, [index, id]);

  function show() {
    setFiltering(false);
    setActive('');
    setOpen(true);
  }
  function pick(name: string) {
    if (name !== value) onChange(name);
    setOpen(false);
  }
  return (
    <div className="rel-branch" onBlur={(e) => {
      if (!e.currentTarget.contains(e.relatedTarget)) setOpen(false);
    }}>
      <div className="rel-branch-field">
        <input ref={input} role="combobox" aria-label="发布分支" placeholder="输入或选择远程分支"
          autoComplete="off" autoCapitalize="off" spellCheck={false} disabled={disabled}
          title={value} value={value} aria-expanded={expanded} aria-autocomplete="list"
          aria-controls={expanded ? id : undefined} aria-invalid={!!value && !validBranch(value)}
          aria-activedescendant={index >= 0 ? `${id}-${index}` : undefined}
          onFocus={(e) => { e.target.select(); show(); }}
          onClick={() => { if (!open) show(); }}
          onChange={(e) => {
            setFiltering(true);
            setActive('');
            setOpen(true);
            onChange(e.target.value);
          }}
          onKeyDown={(e) => {
            if (e.nativeEvent.isComposing) return;
            if (e.key === 'Escape' && open) setOpen(false);
            else if (e.key === 'Enter' && open) pick(index >= 0 ? active : value);
            else if (e.key === 'ArrowDown' || e.key === 'ArrowUp') {
              const list = open ? options : matchingBranches(branches, current, '');
              if (!open) show();
              const step = e.key === 'ArrowDown' ? 1 : -1;
              const next = index < 0 ? (step > 0 ? 0 : list.length - 1) : index + step;
              setActive(list[next] ?? '');
            } else return;
            e.preventDefault();
          }} />
        <button type="button" className="rel-branch-trigger" aria-label="展开分支列表"
          tabIndex={-1} aria-expanded={expanded} disabled={disabled || !branches.length}
          onMouseDown={(e) => e.preventDefault()}
          onClick={() => {
            input.current?.focus();
            if (expanded) setOpen(false);
            else show();
          }}>
          <Icon name="chevron" size="sm" />
        </button>
      </div>
      {expanded && (
        <div className="rel-branch-menu">
          <div id={id} role="listbox" aria-label="远程分支" className="rel-branch-options">
            {options.map((name, i) => (
              <button key={name} id={`${id}-${i}`} type="button" role="option" tabIndex={-1}
                aria-selected={value === name} className={index === i ? 'is-active' : ''}
                onMouseDown={(e) => e.preventDefault()} onClick={() => pick(name)}>
                <span>{name}</span>
                {name === current && <small>运行中</small>}
                {name === value && <Icon name="check" size="sm" />}
              </button>
            ))}
          </div>
          <p>{options.length} 个候选分支 · 可直接输入完整分支名</p>
        </div>
      )}
    </div>
  );
}
