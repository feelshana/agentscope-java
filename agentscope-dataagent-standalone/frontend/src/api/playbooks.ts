import { apiFetch, getToken } from './auth';

/** spec171 P3: what one name of a playbook step maps to in the published tables. */
export interface PlaybookMapped { name: string; kind: string; table: string; label: string | null; note: string | null }
export interface PlaybookStepCheck { number: number; text: string; mapped: PlaybookMapped[]; findings: string[]; ok: boolean }
export interface PlaybookItem {
  title: string;
  applies: string;
  conclusion: string;
  /** Whether questions already use this exact text. */
  published: boolean;
  steps: PlaybookStepCheck[];
  findings: string[];
}

/** The draft's playbooks with the platform's check against the published tables; needs MANAGE. */
export async function getPlaybooks(groupId: string): Promise<PlaybookItem[]> {
  const token = getToken();
  const response = await apiFetch(`/api/dataset-groups/${encodeURIComponent(groupId)}/playbooks`, {
    headers: token ? { Authorization: `Bearer ${token}` } : {},
  });
  if (!response.ok) {
    const detail = await response.json().catch(() => ({})) as { message?: string; detail?: string };
    throw new Error(detail.message || detail.detail || `读取分析思路失败（${response.status}）`);
  }
  return response.json() as Promise<PlaybookItem[]>;
}
