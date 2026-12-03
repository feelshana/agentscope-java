import React, { useEffect, useRef, useState } from 'react';
import Icon from './Icon';

export interface TaskTraceProps {
  /** True while the assistant turn is still streaming / invoking tools. */
  running: boolean;
  /** True once at least one step (narration or tool call) has appeared. */
  active: boolean;
  /** True only when the turn was interrupted and produced no usable answer. */
  hasError?: boolean;
  /** True when some tools errored but the agent recovered and still answered. */
  hadToolErrors?: boolean;
  /** Total tool execution steps in this trace. */
  stepCount?: number;
  /** Failed tool calls that were subsequently recovered in this turn. */
  recoveredRetryCount?: number;
  /** Failed tool calls that did not recover in this turn. */
  unrecoveredErrorCount?: number;
  /** True when the turn was interrupted before completion. */
  interrupted?: boolean;
  /** Elapsed time in ms (shown after completion). */
  elapsedMs?: number;
  children: React.ReactNode;
}

/** A compact execution summary; failed and interrupted traces remain open for inspection. */
export default function TaskTrace({
  running,
  active,
  hasError = false,
  hadToolErrors = false,
  stepCount = 0,
  recoveredRetryCount = 0,
  unrecoveredErrorCount = 0,
  interrupted = false,
  elapsedMs,
  children,
}: TaskTraceProps) {
  const [open, setOpen] = useState(running || hasError || interrupted);
  const userToggled = useRef(false);

  const failed = hasError || interrupted;

  useEffect(() => {
    if (!userToggled.current) setOpen(running || failed);
  }, [running, failed]);

  function toggle() {
    userToggled.current = true;
    setOpen(o => !o);
  }

  let status: string;
  if (running) {
    status = active ? '执行中…' : '收到，正在处理…';
  } else if (interrupted) {
    status = '已中断';
  } else if (hasError) {
    status = '执行失败';
  } else {
    status = '已完成';
  }

  const statusTitle = !running && !interrupted && !hasError && (hadToolErrors || recoveredRetryCount > 0)
    ? '执行过程中部分步骤已自动重试并恢复'
    : undefined;

  const statusClass = running ? 'running' : interrupted ? 'interrupted' : hasError ? 'failed' : '';

  const elapsedText = !running && elapsedMs != null
    ? formatElapsed(elapsedMs)
    : null;

  return (
    <div className="da-trace">
      <button type="button" className="da-trace-head" onClick={toggle} aria-expanded={open}>
        <span className={`da-trace-status ${statusClass}`} title={statusTitle}>{status}</span>
        {!running && stepCount > 0 && <span className="da-trace-meta">{stepCount} 步</span>}
        {elapsedText && <span className="da-trace-elapsed">{elapsedText}</span>}
        {!running && !failed && unrecoveredErrorCount > 0 && (
          <span className="da-trace-pill warn">{unrecoveredErrorCount} 步未成功</span>
        )}
        {!running && !failed && unrecoveredErrorCount === 0 && recoveredRetryCount > 0 && (
          <span className="da-trace-pill retry">含 {recoveredRetryCount} 次重试</span>
        )}
        <span className={`da-trace-chevron${open ? ' open' : ''}`} aria-hidden="true">
          <Icon name="chevron" size="sm" />
        </span>
      </button>
      {open && <div className="da-trace-body">{children}</div>}
    </div>
  );
}

function formatElapsed(ms: number): string {
  if (ms < 1000) return '不到1秒';
  const sec = Math.round(ms / 1000);
  if (sec < 60) return `${sec}秒`;
  const min = Math.floor(sec / 60);
  const rem = sec % 60;
  return rem ? `${min}分${rem}秒` : `${min}分`;
}
