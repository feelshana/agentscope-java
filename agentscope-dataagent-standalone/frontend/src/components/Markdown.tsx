import React, { createContext, useContext, useEffect, useState } from 'react';
import { createPortal } from 'react-dom';
import ReactMarkdown, { Components, defaultUrlTransform } from 'react-markdown';
import remarkGfm from 'remark-gfm';
import { fileUrl, downloadFile } from '../api/artifacts';
import AttachmentImage from './AttachmentImage';
import ErrorNotice from './ErrorNotice';
import { CHART_REF } from './answerRefs';
import { CITE_REF } from '../utils/answerSources';
import { isRateColumn, isSummary, percentOf, plainText, rehypeColumns, splitStatuses, statusOf, type StatusBadge } from '../utils/answerDecor';

/**
 * Styles for rendered markdown inside chat bubbles. Kept light-themed on
 * purpose (the app is a light UI): code blocks get a pale grey background
 * instead of the usual dark terminal look.
 */
const MD_STYLE = `
.claw-md { font-size: 0.95rem; line-height: 1.75; color: inherit; min-width: 0; }
.claw-md > :first-child { margin-top: 0; }
.claw-md > :last-child { margin-bottom: 0; }
.claw-md p { margin: 0.75em 0; }
.claw-md h1, .claw-md h2, .claw-md h3, .claw-md h4, .claw-md h5, .claw-md h6 {
  margin: 1.1em 0 0.5em; line-height: 1.35; font-weight: 700; color: var(--da-text);
}
.claw-md h1 { font-size: 1.35em; }
.claw-md h2 { font-size: 1.2em; }
.claw-md h3 { font-size: 1.1em; }
.claw-md h4, .claw-md h5, .claw-md h6 { font-size: 1em; }
.claw-md ul, .claw-md ol { margin: 0.6em 0; padding-left: 1.5em; }
.claw-md li { margin: 0.3em 0; }
.claw-md code {
  background: #f1f5f9;
  border: 1px solid #e2e8f0;
  border-radius: 4px;
  padding: 0.1em 0.35em;
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  font-size: 0.88em;
}
.claw-md pre {
  background: #f8fafc;
  border: 1px solid #e2e8f0;
  border-radius: 8px;
  padding: 0.75rem 1rem;
  overflow: auto;
  max-height: 400px;
  margin: 0.8em 0;
}
.claw-md pre code { background: transparent; border: none; padding: 0; font-size: 0.85em; }
.claw-md blockquote {
  margin: 0.8em 0;
  padding: 0.5em 1em;
  border-left: 3px solid var(--da-primary);
  border-radius: 0 8px 8px 0;
  background: var(--da-surface-sunken);
  color: var(--da-text-2);
}
.claw-md blockquote p { margin: 0.3em 0; }
.claw-md-table-wrap {
  max-width: 100%;
  max-height: 480px;
  margin: 0.9em 0;
  overflow: auto;
  border: 1px solid #e5e9f0;
  border-radius: 8px;
  background: var(--da-surface);
  box-shadow: 0 1px 2px rgba(15, 23, 42, 0.04);
}
.claw-md table {
  border-collapse: separate;
  border-spacing: 0;
  font-size: 0.9em;
  min-width: 100%;
  width: 100%;
  table-layout: fixed;
}
/* Keep many-column results readable without compressing every column. */
.claw-md table:has(thead th:nth-child(5)) {
  width: max-content;
  table-layout: auto;
}
.claw-md th, .claw-md td {
  border-bottom: 1px solid #eef1f5;
  padding: 0.65em 0.9em;
  text-align: center !important;
  vertical-align: middle;
  font-variant-numeric: tabular-nums;
  line-height: 1.65;
  overflow-wrap: anywhere;
}
.claw-md th {
  position: sticky;
  top: 0;
  z-index: 1;
  background: #f8fafc;
  font-weight: 600;
  color: #64748b;
  font-size: 0.88em;
  border-bottom: 2px solid #e2e8f0;
  white-space: nowrap;
}
.claw-md tbody tr:nth-child(even) { background: #fafbfc; }
.claw-md tbody tr:hover { background: #f8fafc; }
.claw-md tbody tr:last-child td { border-bottom: none; }
.claw-md strong { color: var(--da-text); }
.claw-md a { color: var(--da-primary); }
.claw-md hr { border: none; border-top: 1px solid var(--da-border); margin: 1em 0; }
.claw-md img { max-width: 100%; }
.claw-md .claw-md-chart { margin: 14px 0; }
/* Key words read like a highlighter mark rather than plain bold. */
.claw-md strong {
  font-weight: 650;
  background: linear-gradient(transparent 62%, var(--da-primary-subtle, #e0e7ff) 62%);
  padding: 0 1px;
}
.claw-md h3 {
  display: flex; align-items: center; gap: 6px;
  margin: 1.3em 0 0.55em; padding-bottom: 6px;
  font-size: 1.02em; border-bottom: 1px solid var(--da-border, #e5e7eb);
}
.claw-md blockquote.claw-md-summary {
  margin: 0 0 1.1em;
  padding: 14px 18px 12px;
  border: 1px solid var(--da-primary-line, #c7d2fe);
  border-left: 4px solid var(--da-primary);
  border-radius: 12px;
  background: linear-gradient(135deg, var(--da-primary-subtle, #eef2ff) 0%, var(--da-surface, #fff) 85%);
  color: var(--da-text);
  box-shadow: 0 1px 3px rgba(15, 23, 42, 0.06);
  font-size: 1.02em;
}
.claw-md blockquote.claw-md-summary strong { background: none; color: var(--da-primary); font-weight: 700; }
.claw-md blockquote.claw-md-summary > p:first-child { margin-top: 0; }
.claw-md blockquote.claw-md-summary li { margin: 0.25em 0; }
.claw-md blockquote.claw-md-summary ul { margin: 0.4em 0 0.2em; padding-left: 1.2em; }
.claw-md blockquote.claw-md-summary li::marker { color: var(--da-primary); }
.claw-status {
  display: inline-flex; align-items: center; gap: 4px;
  padding: 1px 9px; border-radius: 999px;
  font-size: 0.86em; font-weight: 600; line-height: 1.7; white-space: nowrap;
  border: 1px solid transparent;
}
.claw-status-icon { font-size: 0.9em; }
.claw-status-met { color: #047857; background: #ecfdf5; border-color: #a7f3d0; }
.claw-status-unmet { color: #b91c1c; background: #fef2f2; border-color: #fecaca; }
.claw-status-running-met { color: #1d4ed8; background: #eff6ff; border-color: #bfdbfe; }
.claw-status-running-unmet { color: #b45309; background: #fffbeb; border-color: #fde68a; }
.claw-status-none { color: #64748b; background: #f8fafc; border-color: #e2e8f0; }
.claw-status-offline { color: #6d28d9; background: #f5f3ff; border-color: #ddd6fe; }
.claw-md strong .claw-status, .claw-md td .claw-status { vertical-align: middle; }
.claw-rate { display: inline-flex; align-items: center; gap: 6px; white-space: nowrap; }
.claw-rate-track { flex: 0 0 44px; height: 6px; border-radius: 999px; background: #eef1f5; overflow: hidden; }
.claw-rate-fill { display: block; height: 100%; border-radius: 999px; }
.claw-rate-ok .claw-rate-fill { background: #10b981; }
.claw-rate-low .claw-rate-fill { background: #f59e0b; }
.claw-rate-text { font-weight: 600; }
.claw-md .da-cite { font-size: 0.75em; font-weight: 600; line-height: 0; margin-left: 2px; vertical-align: super; -webkit-user-select: none; user-select: none; }
.claw-md .da-cite [data-mark]::before { content: attr(data-mark); }
.claw-md .da-cite button, .claw-md .da-cite span { border: none; background: none; padding: 0 1px; cursor: pointer; color: var(--da-primary); font: inherit; }
.claw-md .da-cite button { line-height: 1.4; min-width: 1.35em; border-radius: 3px; }
.claw-md .da-cite button:is(:hover, :focus-visible) { background: var(--da-primary-soft); }
.claw-md .da-cite button:hover { text-decoration: underline; }
.claw-md .da-cite-unverified button, .claw-md .da-cite-unverified span { color: #b45309; }
.claw-md .da-cite button[aria-pressed="true"] { color: white; background: var(--da-primary); box-shadow: 0 0 0 2px var(--da-primary-soft); }
.claw-md .da-cite-unverified button[aria-pressed="true"] { background: #b45309; }
`;

function Badge({ badge }: { badge: StatusBadge }) {
  return <span className={`claw-status claw-status-${badge.tone}`}><span className="claw-status-icon" aria-hidden>{badge.icon}</span>{badge.status}</span>;
}

/** A cited number's superscript link among rendered children. */
function isCite(child: React.ReactNode): boolean {
  return React.isValidElement<{ href?: string }>(child) && CITE_REF.test(child.props.href ?? '');
}

/**
 * The plain text of children with their citation superscripts set aside, so a cited rate still
 * gets its bar and a cited state its badge; the superscripts are drawn after the text.
 */
function textWithCites(children: React.ReactNode): { text: string | null; cites: React.ReactNode[] } {
  const list = React.Children.toArray(children);
  const cites = list.filter(isCite);
  return { text: plainText(list.filter(c => !isCite(c))), cites };
}

const keepChartUrls = (url: string) => (CHART_REF.test(url) || CITE_REF.test(url) ? url : defaultUrlTransform(url));

interface MarkdownDisplay {
  readOnly?: boolean;
  charts?: ReadonlyMap<string, React.ReactNode>;
  resolveImage?: (src: string) => string | null;
  setLightbox: (url: string) => void;
  setDownloadError: (error: string | null) => void;
  /** spec170: opens the source of a cited number; the index is the citation's. */
  onCite?: (index: number, trigger: HTMLButtonElement) => void;
  activeCitation?: number;
}

const MarkdownDisplayContext = createContext<MarkdownDisplay | null>(null);

// Keep renderer component identities stable as text and page state change.
const components: Components = {
  table: ({ children }) => <div className="claw-md-table-wrap" tabIndex={0} role="region" aria-label="回答表格，可横向滚动"><table>{children}</table></div>,
  th: ({ children }) => <th scope="col">{children}</th>,
  td: ({ node, children }) => {
    const { text, cites } = textWithCites(children);
    if (text == null) return <td>{children}</td>;
    const rate = percentOf(text);
    if (rate != null && isRateColumn(node?.properties?.dataCol as string | undefined)) {
      return <td><span className={`claw-rate ${rate >= 100 ? 'claw-rate-ok' : 'claw-rate-low'}`}>
        <span className="claw-rate-track"><span className="claw-rate-fill" style={{ width: `${Math.max(0, Math.min(rate, 100))}%` }} /></span>
        <span className="claw-rate-text">{text}{cites}</span>
      </span></td>;
    }
    return <td>{splitStatuses(text).map((part, i) => typeof part === 'string' ? part : <Badge key={i} badge={part} />)}{cites}</td>;
  },
  strong: ({ children }) => {
    const { text, cites } = textWithCites(children);
    const badge = text == null ? null : statusOf(text);
    return badge ? <><Badge badge={badge} />{cites}</> : <strong>{children}</strong>;
  },
  blockquote: ({ node, children }) => {
    const first = node?.children.find(child => child.type === 'element');
    const text = first && 'children' in first ? first.children.map(c => (c.type === 'text' ? c.value : c.type === 'element' ? c.children.map(g => (g.type === 'text' ? g.value : '')).join('') : '')).join('') : '';
    return <blockquote className={isSummary(text) ? 'claw-md-summary' : undefined}>{children}</blockquote>;
  },
  a: function MarkdownLink({ href, children, title }) {
    const { setDownloadError, readOnly, onCite, activeCitation } = useContext(MarkdownDisplayContext)!;
    const cite = CITE_REF.exec(href ?? '');
    if (cite) {
      const unverified = cite[1] === 'u';
      const label = unverified ? '未核对：本轮查询结果里没有找到这个数' : `来源 ${cite[1]}，点击查看`;
      // Plain digits in a <sup>: superscript glyphs inside it would be shrunk twice and hard to read.
      // CSS draws the mark from data-mark, so it is never text: copying 1224 cited by source 2 must not give 12242.
      const mark = unverified ? '?' : cite[1];
      return <sup className={`da-cite${unverified ? ' da-cite-unverified' : ''}`}>
        {onCite
          ? <button type="button" title={label} aria-label={label} data-mark={mark}
              aria-pressed={Number(cite[2]) === activeCitation}
              onClick={e => onCite(Number(cite[2]), e.currentTarget)} />
          : <span title={label} role="img" aria-label={label} data-mark={mark} />}
      </sup>;
    }
    if (readOnly) return <span title="历史只读内容">{children}</span>;
    const attachment = fileUrl(href ?? '');
    return <a title={title} href={attachment ?? href} rel="noopener noreferrer" onClick={attachment ? e => {
      e.preventDefault();
      setDownloadError(null);
      void downloadFile(attachment).catch(error => setDownloadError(error instanceof Error ? error.message : String(error)));
    } : undefined}>{children}</a>;
  },
  // A paragraph holding only a chart becomes a block, so the chart is not nested in a <p>.
  p: ({ node, children }) => {
    const hasChart = node?.children.some(child => child.type === 'element' && child.tagName === 'img' && CHART_REF.test(String(child.properties?.src ?? '')));
    return hasChart ? <div className="claw-md-chart">{children}</div> : <p>{children}</p>;
  },
  img: function MarkdownImage({ src, alt }) {
    const { charts, resolveImage, setLightbox, readOnly } = useContext(MarkdownDisplayContext)!;
    const reference = src ?? '';
    const chart = CHART_REF.exec(reference);
    // Never show a broken "loading" image for a chart; it is drawn here or, if not yet ready, below.
    if (chart) return <>{charts?.get(chart[1]) ?? (readOnly ? <span role="status">历史图表未保存或暂不可查看</span> : null)}</>;
    const resolved = resolveImage?.(reference);
    if (readOnly && !resolved) return <span role="status">{alt || '历史图片'}：未保存或暂不可查看</span>;
    const url = resolved ?? fileUrl(reference) ?? reference;
    return (
      <AttachmentImage
        src={url}
        alt={alt ?? ''}
        style={{ maxWidth: '100%', cursor: 'zoom-in', borderRadius: 8 }}
        onClick={() => setLightbox(url)}
        onError={(e) => {
          const img = e.currentTarget;
          // Hide broken images gracefully
          img.style.opacity = '0.3';
          img.style.border = '1px dashed #cbd5e1';
          img.title = `图片未找到: ${alt || src}`;
        }}
      />
    );
  },
};

/** Render answers with stable image components while text continues streaming. */
export default function Markdown({ children, fontSize, charts, resolveImage, readOnly, portalRoot, onCite, activeCitation }: {
  readOnly?: boolean;
  onCite?: (index: number, trigger: HTMLButtonElement) => void;
  activeCitation?: number;
  portalRoot?: Element | null;
  children: string;
  fontSize?: number | string;
  /** Rendered charts by id; a cited id is drawn in place, an unknown one is left out. */
  charts?: ReadonlyMap<string, React.ReactNode>;
  resolveImage?: (src: string) => string | null;
}) {
  const [lightbox, setLightbox] = useState<string | null>(null);
  const [downloadError, setDownloadError] = useState<string | null>(null);
  useEffect(() => {
    if (!lightbox) return;
    const close = (event: KeyboardEvent) => { if (event.key === 'Escape') { event.preventDefault(); event.stopPropagation(); setLightbox(null); } };
    window.addEventListener('keydown', close, true);
    return () => window.removeEventListener('keydown', close, true);
  }, [lightbox]);

  return (
    <MarkdownDisplayContext.Provider value={{ charts, resolveImage, setLightbox, setDownloadError, readOnly, onCite, activeCitation }}>
      <style>{MD_STYLE}</style>
      <div className="claw-md" style={fontSize != null ? { fontSize } : undefined}>
        <ReactMarkdown remarkPlugins={[remarkGfm]} rehypePlugins={[rehypeColumns]} components={components} urlTransform={keepChartUrls}>{children}</ReactMarkdown>
      </div>
      {downloadError && <ErrorNotice error={downloadError} context="file" />}
      {lightbox && createPortal(
        <div
          style={{
            position: 'fixed', inset: 0, zIndex: 9999,
            background: 'rgba(0,0,0,0.75)', display: 'flex',
            alignItems: 'center', justifyContent: 'center',
            cursor: 'zoom-out', padding: 24,
          }}
          onClick={() => setLightbox(null)}
        >
          <AttachmentImage
            src={lightbox}
            alt=""
            style={{ maxWidth: '92vw', maxHeight: '92vh', borderRadius: 8, boxShadow: '0 8px 32px rgba(0,0,0,0.4)' }}
          />
        </div>,
        portalRoot ?? document.body,
      )}
    </MarkdownDisplayContext.Provider>
  );
}
