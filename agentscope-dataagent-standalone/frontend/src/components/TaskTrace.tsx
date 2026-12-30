import React, { useEffect, useRef, useState } from 'react';
import Icon from './Icon';
import './TaskTrace.css';

export interface TaskTraceProps {
  /** True while the assistant turn is still streaming / invoking tools. */
  running: boolean;
  /** True once at least one step (narration or tool call) has appeared. */
  active: boolean;
  /** True only when the turn was interrupted and produced no usable answer. */
  hasError?: boolean;
  /** Fallback for callers without a per-tool count. */
  hadToolErrors?: boolean;
  /** Total tool execution steps in this trace. */
  stepCount?: number;
  /** Calls with an explicit error result, regardless of later calls. */
  errorCount?: number;
  /** Confirmed iteration stop. Zero means the server did not provide the limit. */
  iterationLimit?: number | null;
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
  errorCount = 0,
  iterationLimit,
  interrupted = false,
  elapsedMs,
  children,
}: TaskTraceProps) {
  const [open, setOpen] = useState(running || hasError || interrupted);
  const userToggled = useRef(false);

  const failed = hasError || interrupted;
  const partial = !running && !failed && iterationLimit != null;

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
  } else if (partial) {
    status = '部分完成';
  } else if (errorCount > 0 || hadToolErrors) {
    status = '本轮已结束';
  } else {
    status = '已完成';
  }

  const statusClass = running ? 'running' : interrupted ? 'interrupted' : hasError ? 'failed' : partial ? 'partial' : '';

  const elapsedText = !running && elapsedMs != null
    ? formatElapsed(elapsedMs)
    : null;

  return (
    <div className="da-trace">
      <button type="button" className="da-trace-head" onClick={toggle} aria-expanded={open}>
        <span className={`da-trace-status ${statusClass}`}>{status}</span>
        {!running && stepCount > 0 && <span className="da-trace-meta">{stepCount} 步</span>}
        {elapsedText && <span className="da-trace-elapsed">{elapsedText}</span>}
        {!running && errorCount > 0 && (
          <span className="da-trace-pill warn" title="展开执行记录可查看报错详情">{errorCount} 次调用报错</span>
        )}
        <span className={`da-trace-chevron${open ? ' open' : ''}`} aria-hidden="true">
          <Icon name="chevron" size="sm" />
        </span>
      </button>
      {partial && (
        <div className="da-trace-limit" role="status">
          已达本轮执行上限{iterationLimit > 0 && `（${iterationLimit} 轮）`}。可继续追问未完成的部分。
        </div>
      )}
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
