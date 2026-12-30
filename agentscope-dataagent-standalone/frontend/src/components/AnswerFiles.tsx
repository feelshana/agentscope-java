import { useEffect, useId, useState } from 'react';
import { downloadFile, fetchFile, fileUrl, saveBlob } from '../api/artifacts';
import type { AnswerSource } from '../utils/answerSources';
import { inspectResult } from '../utils/toolInspectorPresentation';
import { readTextSample, type TextSample } from './answerFilePreview';
import { queryDataFiles } from './answerRefs';
import AttachmentImage from './AttachmentImage';
import Icon from './Icon';
import { artifactSrc, parseResult, type ArtifactInfo } from './PythonCodeBlock';
import './AnswerFiles.css';

export type AnswerFile = {
  title: string;
  kind: 'query' | 'analysis';
  href?: string;
  rows?: string | null;
  query?: AnswerSource;
  artifact?: ArtifactInfo;
  step?: number;
  failed?: boolean;
};

function attachmentUrl(path: string) {
  try { return fileUrl(path.trim()); } catch { return null; }
}

/** Only a shared, validated attachment address proves that two entries are the same file. */
export function filesForAnswer(tools: { name: string; result?: string }[], sources: AnswerSource[]): AnswerFile[] {
  const files: AnswerFile[] = [];
  const seen = new Set<string>();
  const queries = new Map(sources.filter(s => s.kind === 'query' && s.raw).map(s => [s.raw, s]));
  let step = 0;
  let number = 0;
  for (const { name, result } of tools) {
    if (!result) continue;
    if (name === 'run_python') {
      step++;
      if (!result.includes('### artifact:')) continue;
      const { text, state } = inspectResult(name, result);
      for (const item of parseResult(text).artifacts) {
        const href = item.path ? attachmentUrl(item.path) : undefined;
        if (!item.name || href === null || (href && seen.has(href))) continue;
        if (href) seen.add(href);
        files.push({ kind: 'analysis', title: item.name, href, artifact: { ...item, path: href },
          step, failed: state === 'error' });
      }
      continue;
    }
    if (!result.includes('[下载查询数据]')) continue;
    for (const raw of queryDataFiles([result])) {
      const href = attachmentUrl(raw.href);
      if (!href || seen.has(href)) continue;
      seen.add(href);
      const query = queries.get(result);
      const table = query?.tables?.length === 1 ? query.tables[0] : undefined;
      number++;
      const title = table?.reportName || table?.table || `查询结果 ${number}`;
      files.push({ kind: 'query', title, href, rows: raw.rows, query });
    }
  }
  return files;
}

const PREVIEW_ROWS = 50;
const CLIPPED_TEXT = /\n\.\.\.\(truncated\)\s*$/;

function metadata({ artifact, step, rows, query }: AnswerFile) {
  if (artifact) {
    const size = artifact.size > 0 ? (artifact.size / 1024).toFixed(1) + ' KB' : '';
    return [artifact.name.match(/\.([a-z0-9]{1,8})$/i)?.[1].toUpperCase(), size, `分析步骤 ${step}`]
      .filter(Boolean).join(' · ');
  }
  const period = query?.period?.replace(/(\d{4})(\d{2})(\d{2})(?!\d)/g, '$1-$2-$3').replace('至', ' 至 ');
  return ['CSV', rows && rows + ' 行', period].filter(Boolean).join(' · ');
}

function TextPreview({ file }: { file: AnswerFile }) {
  const [sample, setSample] = useState<TextSample>();
  const [error, setError] = useState('');
  useEffect(() => {
    const controller = new AbortController();
    const { signal } = controller;
    const load = async () => {
      // Python receipts already carry a bounded text excerpt, including older inline-only files.
      const inline = file.artifact?.content;
      if (inline !== undefined) {
        return { text: inline.replace(CLIPPED_TEXT, ''), clipped: CLIPPED_TEXT.test(inline) };
      }
      if (!file.href) throw new Error('附件未保存');
      return readTextSample(await fetchFile(file.href, signal));
    };
    void load().then(value => {
      if (!signal.aborted) setSample(value);
    }).catch(e => {
      if (!signal.aborted) setError(e instanceof Error && !(e instanceof TypeError)
        ? '暂时无法预览，' + e.message : '暂时无法预览，请稍后重试。');
    });
    return () => controller.abort();
  }, [file]);
  if (!sample) return <small role="status">{error || '正在加载…'}</small>;
  return <><pre>{sample.text || '文件内容为空。'}</pre>{sample.clipped && <small>仅展示文件开头。</small>}</>;
}

function Preview({ file }: { file: AnswerFile }) {
  const { query, artifact, rows } = file;
  const [broken, setBroken] = useState(false);
  if (artifact && (artifact.type === 'image' || artifact.type === 'svg')) {
    const src = file.href ?? artifactSrc(artifact);
    return !src || broken ? <small>图片无法预览。</small>
      : <AttachmentImage src={src} alt={file.title} onError={() => setBroken(true)} />;
  }
  if (!query?.columns.length || !query.rows.length) return <TextPreview file={file} />;
  const sample = query.rows.slice(0, PREVIEW_ROWS);
  return <>
    <div className="file-grid" tabIndex={0} role="region" aria-label={file.title + ' 数据预览'}>
      <table><thead><tr>{query.columns.map((column, i) => <th key={i}>{column}</th>)}</tr></thead>
        <tbody>{sample.map((row, i) => <tr key={i}>{row.map((value, j) => <td key={j}>{String(value ?? '')}</td>)}</tr>)}</tbody>
      </table>
    </div>
    {sample.length < Math.max(Number(rows) || 0, query.rows.length) && <small>仅预览前 {sample.length} 行。</small>}
    {query.limits?.map(note => <small key={note}>查询结果已截断。{note}</small>)}
  </>;
}

function FileItem({ file }: { file: AnswerFile }) {
  const [show, setShow] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const id = useId();
  const { artifact, href, title } = file;
  const image = artifact?.type === 'image' || artifact?.type === 'svg';
  const table = file.kind === 'query' || artifact?.type === 'csv';
  const available = Boolean(href || artifact?.contentB64 || artifact?.content !== undefined);
  const excerptOnly = !href && !artifact?.contentB64 && CLIPPED_TEXT.test(artifact?.content ?? '');
  const preview = image || ((table || artifact?.type === 'text') && (href || artifact?.content !== undefined));
  async function save() {
    setBusy(true);
    setError('');
    try {
      if (href) await downloadFile(href, artifact?.name);
      else if (artifact?.contentB64) saveBlob(new Blob([Uint8Array.from(atob(artifact.contentB64), c => c.charCodeAt(0))]), title);
      else if (artifact?.content !== undefined) saveBlob(new Blob([artifact.content], { type: 'text/plain;charset=utf-8' }), title);
    } catch (e) {
      setError(e instanceof Error && !(e instanceof TypeError || e instanceof DOMException) ? '下载失败，' + e.message : '下载失败，请重试。');
    } finally {
      setBusy(false);
    }
  }
  return <section className="answer-file">
    <div className="file-row">
      <span className={table ? 'file-glyph' : 'file-glyph picture'}><Icon name={image ? 'chart' : table ? 'table' : 'file'} /></span>
      <div className="file-id"><b>{title}</b><small>{metadata(file)}</small></div>
      {available ? <>
        {preview && <button type="button" aria-expanded={show} aria-controls={show ? id : undefined}
          onClick={() => setShow(!show)}>{show ? '收起' : '预览'}</button>}
        {excerptOnly ? <small>仅存片段</small> : <button type="button" aria-label={'下载 ' + title} disabled={busy} className="file-download" onClick={save}>
          <Icon name="arrowDown" size="sm" />{busy ? '下载中' : '下载'}
        </button>}
      </> : <small>文件未保存</small>}
    </div>
    {file.failed && <small>此步骤执行失败，生成的文件可能不完整。</small>}
    {error && <div role="alert">{error}</div>}
    {show && <div id={id} className="file-sample">
      {error && !!file.query?.rows.length && <small>以下预览来自对话中保存的查询结果。</small>}
      <Preview file={file} />
    </div>}
  </section>;
}

export function FileList({ files }: { files: AnswerFile[] }) {
  return <div className="answer-files">{(['query', 'analysis'] as const).map(kind => {
    const list = files.filter(f => f.kind === kind);
    return list.length > 0 && <div key={kind}>
      <h3>{kind === 'query' ? '查询数据' : '分析文件'}<span>{list.length}</span></h3>
      {list.map((file, i) => <FileItem key={file.href ?? `${i}:${file.title}`} file={file} />)}
    </div>;
  })}</div>;
}
