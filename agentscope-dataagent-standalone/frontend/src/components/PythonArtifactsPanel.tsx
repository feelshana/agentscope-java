import React from 'react';
import Icon from './Icon';
import { parseResult, ArtifactInfo, deduplicateArtifacts } from './PythonCodeBlock';

interface ToolEntry {
  name: string;
  input?: string;
  result?: string;
}

interface Props {
  tools: ToolEntry[];
  onInspect?: (t: { id: string; name: string; pythonTools: ToolEntry[] }) => void;
}

export default function PythonArtifactsPanel({ tools, onInspect }: Props) {
  const { allArtifacts, pythonTools } = React.useMemo(() => {
    const raw: ArtifactInfo[] = [];
    const pyTools: ToolEntry[] = [];
    for (const t of tools) {
      if (t.name !== 'run_python' || !t.result) continue;
      pyTools.push(t);
      try {
        const parsed = parseResult(t.result);
        raw.push(...parsed.artifacts);
      } catch (e) {
        console.warn('[PythonArtifactsPanel] parseResult threw:', e, 'result preview:', t.result.substring(0, 500));
      }
    }
    return { allArtifacts: deduplicateArtifacts(raw), pythonTools: pyTools };
  }, [tools]);

  if (allArtifacts.length === 0) return null;

  return (
    <button
      type="button"
      className="da-artifact-chip is-file da-artifact-btn"
      onClick={() => onInspect?.({ id: '__python_artifacts__', name: 'run_python', pythonTools })}
      title="在右侧栏预览或下载分析文件"
      aria-label="查看分析文件"
      disabled={!onInspect}
    >
      <span className="da-artifact-chip-icon" aria-hidden="true">
        <Icon name="file" size="sm" />
      </span>
      <span className="da-artifact-chip-label">分析文件</span>
      <span className="da-artifact-chip-meta">{allArtifacts.length} 个文件</span>
      <span className="da-artifact-chip-tail" aria-hidden="true">
        <Icon name="chevron" size="sm" />
      </span>
    </button>
  );
}
