/** Datasets one dashboard starts with. */
export const MOST_DATASETS = 5;

/**
 * Fields without a Chinese name, by dataset: none means it can be picked. Datasets that are missing
 * have not been looked at, null stands for one whose fields could not be read.
 */
export type Foreign = Record<string, string[] | null | undefined>;

/** What to do about a dataset that cannot be picked. */
export const RENAME = '请在自助报表的数据集里把它们改成中文名，再回来重新核对。';

/** "2 个字段不是中文名：status、cost_ms". */
export function foreignText(fields: string[]): string {
  return `${fields.length} 个字段不是中文名：${fields.slice(0, 3).join('、')}${fields.length > 3 ? ' 等' : ''}`;
}

/** Whether a dataset is known to be out of the question; those in use already stay usable. */
export function barred(id: string, foreign: Foreign, kept: string[]): boolean {
  return !kept.includes(id) && !!foreign[id]?.length;
}

/** The chosen datasets nobody can vouch for yet: nothing starts before these are looked at. */
export function unchecked(chosen: string[], foreign: Foreign, kept: string[]): string[] {
  return chosen.filter(id => !kept.includes(id) && !foreign[id]);
}

/** Those that can be picked first, each part in the order it had. */
export function lastOnes<T extends { id: string }>(list: T[], foreign: Foreign, kept: string[]): T[] {
  return [...list.filter(d => !barred(d.id, foreign, kept)), ...list.filter(d => barred(d.id, foreign, kept))];
}

/** Adds a question to what was written so far. */
export function addWish(had: string, ask: string): string {
  const text = had.trim().replace(/[，,。；;]+$/, '');
  return !text ? ask : text.includes(ask) ? had : `${text}，${ask}`;
}
