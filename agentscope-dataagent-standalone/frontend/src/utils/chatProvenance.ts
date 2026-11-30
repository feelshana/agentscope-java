import type { OnboardingStatus } from '../api/onboarding';
import type { KnowledgeBaseBrowse } from '../api/semanticModeling';

export interface ScopedStarterResult {
  locked: boolean;
  items: OnboardingStatus['starters'];
}

function extractCaliberQuestions(browse: KnowledgeBaseBrowse | null | undefined, groupId: string, groupName: string): OnboardingStatus['starters'] {
  if (!browse || browse.id !== groupId) return [];
  const out: OnboardingStatus['starters'] = [];
  const seen = new Set<string>();
  const add = (question: string) => {
    const q = question.trim();
    if (!q || seen.has(q.toLowerCase())) return;
    seen.add(q.toLowerCase());
    out.push({ groupId, groupName, question: q, shared: false });
  };

  for (const file of browse.knowledge ?? []) {
    if (/questions\/.+\.ya?ml$/i.test(file.path)) {
      const m = file.content.match(/^\s*question:\s*["']?(.+?)["']?\s*$/m);
      if (m?.[1]) add(m[1]);
    } else if (/calibers\/.+\.ya?ml$/i.test(file.path)) {
      const subject = file.content.match(/^\s*subject:\s*["']?(.+?)["']?\s*$/m)?.[1]?.trim();
      const names = [...file.content.matchAll(/^\s*-\s+name:\s*["']?(.+?)["']?\s*$/gm)].map(m => m[1].trim()).filter(Boolean);
      if (subject && names.length) {
        add(`按口径统计${names[0]}的${subject.replace(/^统计/, '')}`);
      } else if (names.length >= 2) {
        add(`对比「${names[0]}」和「${names[1]}」的数据表现`);
      } else if (names.length === 1) {
        add(`查询「${names[0]}」的最新数据`);
      }
    }
    if (out.length >= 3) return out.slice(0, 3);
  }

  for (const model of browse.models ?? []) {
    const label = model.name.replace(/^ds_/, '');
    const cols = model.columns ?? [];
    const metric = cols.find(c => /int|decimal|float|double|numeric|bigint/i.test(c.type ?? '') && !/(^|_)id$/i.test(c.name));
    const dim = cols.find(c => !/int|decimal|float|double|numeric|bigint|date|time/i.test(c.type ?? '') && !/(^|_)id$/i.test(c.name));
    if (metric && dim) {
      add(`按${dim.displayName || dim.name}统计${label}的${metric.displayName || metric.name}`);
    } else if (dim) {
      add(`按${dim.displayName || dim.name}分布查看${label}数量`);
    } else {
      add(`统计${label}的整体数据概览`);
    }
    if (out.length >= 3) break;
  }
  return out.slice(0, 3);
}

/**
 * F35: When entering Chat scoped to a single knowledge base, lock starter questions to that KB
 * instead of leaking unrelated KBs from global onboarding starters.
 */
export function scopedStarterQuestions({
  allStarters,
  groupId,
  groupName,
  recommended,
  browse,
}: {
  allStarters: OnboardingStatus['starters'];
  groupId: string | null;
  groupName?: string | null;
  recommended?: string | null;
  browse?: KnowledgeBaseBrowse | null;
}): ScopedStarterResult {
  if (!groupId) {
    const deduped: OnboardingStatus['starters'] = [];
    const seenQuestions = new Set<string>();
    for (const starter of allStarters) {
      const key = starter.question.trim().toLowerCase();
      if (!key || seenQuestions.has(key)) continue;
      seenQuestions.add(key);
      deduped.push(starter);
    }
    return { locked: false, items: deduped };
  }
  const resolvedName = groupName?.trim() || browse?.name || allStarters.find(s => s.groupId === groupId)?.groupName || '当前知识库';
  const items: OnboardingStatus['starters'] = [];
  const seen = new Set<string>();
  const add = (entry: OnboardingStatus['starters'][number]) => {
    const key = entry.question.trim().toLowerCase();
    if (!key || seen.has(key)) return;
    seen.add(key);
    items.push({ ...entry, groupId, groupName: entry.groupName || resolvedName });
  };

  if (recommended?.trim()) {
    add({ groupId, groupName: resolvedName, question: recommended.trim(), shared: false });
  }
  for (const starter of allStarters) {
    if (starter.groupId === groupId) add(starter);
  }
  if (items.length < 3) {
    for (const derived of extractCaliberQuestions(browse, groupId, resolvedName)) {
      add(derived);
      if (items.length >= 3) break;
    }
  }
  return { locked: true, items: items.slice(0, 3) };
}
