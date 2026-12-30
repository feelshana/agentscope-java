import React, { useId, useLayoutEffect, useRef, useState } from 'react';
import Icon from './Icon';
import './LongQuestion.css';

/** Measure wrapped lines, including short questions with many line breaks. Keep the source text intact. */
export default function LongQuestion({ text, compact = false, children, onToggle }: {
  text: string;
  compact?: boolean;
  children?: React.ReactNode;
  onToggle?: () => void;
}) {
  const contentId = useId();
  const body = useRef<HTMLDivElement>(null);
  const [overflows, setOverflows] = useState(false);
  const [expanded, setExpanded] = useState(false);
  const lines = compact ? 4 : 8;

  useLayoutEffect(() => {
    const node = body.current!;
    function measure() {
      const height = parseFloat(getComputedStyle(node).lineHeight);
      const long = node.scrollHeight > Math.round(height * lines);
      setOverflows(long);
      if (!long) setExpanded(false);
    }
    measure();
    const observer = new ResizeObserver(measure);
    observer.observe(node);
    return () => observer.disconnect();
  }, [lines, text]);

  return (
    <div className={compact ? 'da-question compact' : 'da-question'}>
      <div id={contentId} className="da-question-body" ref={body}
        style={expanded ? undefined : { maxHeight: `${lines}lh` }}
        tabIndex={expanded ? 0 : undefined} data-expanded={expanded}>
        {children ?? text}
      </div>
      {overflows && <button type="button" className="da-question-toggle"
        aria-controls={contentId} aria-expanded={expanded}
        onClick={() => {
          onToggle?.();
          body.current!.scrollTop = 0;
          setExpanded(value => !value);
        }}>
        {expanded ? '收起' : '展开全文'}<Icon name="chevron" size="sm" />
        <span>{text.length.toLocaleString('zh-CN')} 字符</span>
      </button>}
    </div>
  );
}
