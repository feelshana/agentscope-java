import { useState } from 'react';
import { downloadFile, fileUrl } from '../api/artifacts';
import Icon from './Icon';
import type { QueryDataFile } from './answerRefs';

export default function QueryDataDownloads({ files }: { files: QueryDataFile[] }) {
  const [busy, setBusy] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  if (files.length === 0) return null;
  return (
    <>
      {files.map((f, i) => {
        const url = fileUrl(f.href);
        if (!url) return null;
        const loading = busy === f.href;
        return (
          <button
            key={f.href}
            type="button"
            className="da-artifact-chip is-data"
            disabled={busy !== null}
            title="导出本次查询结果 CSV 文件"
            onClick={() => {
              setBusy(f.href); setError(null);
              void downloadFile(url).catch(e => setError(e instanceof Error ? e.message : '下载失败，请重试')).finally(() => setBusy(null));
            }}
          >
            <span className="da-artifact-chip-icon" aria-hidden="true">
              {loading ? <span className="da-spinner da-spinner-sm" /> : <Icon name="table" size="sm" />}
            </span>
            <span className="da-artifact-chip-label">
              {loading ? '正在导出…' : `下载查询数据${files.length > 1 ? ` ${i + 1}` : ''}`}
            </span>
            {!loading && f.rows && <span className="da-artifact-chip-meta">{f.rows} 行</span>}
            {!loading && (
              <span className="da-artifact-chip-tail" aria-hidden="true">
                <Icon name="arrowDown" size="sm" />
              </span>
            )}
          </button>
        );
      })}
      {error && <span role="alert" style={{ fontSize: 12, color: 'var(--da-warn)' }}>{error}</span>}
    </>
  );
}
