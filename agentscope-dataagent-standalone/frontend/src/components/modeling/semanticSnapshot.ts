import type { KnowledgeBaseBrowse, MdlModelView, MdlView } from '../../api/semanticModeling';

/** spec106: one shape for the draft (MANAGE) and the published version (MANAGE and QUERY). */
export interface SemanticColumn {
  name: string;
  type: string | null;
  description: string | null;
  calculated: boolean;
  expression: string | null;
  primaryKey: boolean;
  /** spec117: page-maintained properties. The published browse includes display names. */
  displayName?: string | null;
  semanticType?: string | null;
  synonyms?: string[];
  values?: string[];
  userDescribed?: boolean;
}

export interface SemanticModel {
  name: string;
  description: string | null;
  columns: SemanticColumn[];
  tableRole: string | null;
  derived: boolean;
  /** Project-relative metadata file; present only where YAML can be shown. */
  path: string | null;
}

export interface SemanticRelation {
  name: string;
  left: string;
  right: string;
  joinType: string;
  condition: string;
  sourceColumns: string[];
  targetColumns: string[];
  description: string | null;
}

export interface SemanticSnapshot {
  models: SemanticModel[];
  relations: SemanticRelation[];
}

const fromModelView = (m: MdlModelView, derived: boolean): SemanticModel => ({
  name: m.modelName,
  description: m.description,
  tableRole: m.tableRole,
  derived,
  path: m.path,
  columns: m.columns.map(c => ({
    name: c.name, type: c.type, description: c.description, calculated: c.calculated, expression: c.expression, primaryKey: c.primaryKey,
    displayName: c.displayName ?? null, semanticType: c.semanticType ?? null, synonyms: c.synonyms ?? [], values: c.values ?? [], userDescribed: !!c.userDescribed,
  })),
});

export function draftSnapshot(view: MdlView): SemanticSnapshot {
  return {
    models: [...view.models.map(m => fromModelView(m, false)), ...view.derivedModels.map(m => fromModelView(m, true))],
    relations: view.relations.map(r => ({
      name: r.name, left: r.leftModel, right: r.rightModel, joinType: r.joinType, condition: r.condition,
      sourceColumns: r.sourceColumns, targetColumns: r.targetColumns, description: r.description,
    })),
  };
}

/** The compiled MDL has only the condition; same equality terms MdlWorkspaceReader reads. */
function conditionColumns(condition: string, left: string, right: string) {
  const source: string[] = [];
  const target: string[] = [];
  for (const part of condition.split(/\s+AND\s+/i)) {
    const term = part.trim().match(/^"?([^".\s]+)"?\."?([^".\s=]+)"?\s*=\s*"?([^".\s]+)"?\."?([^".\s=]+)"?$/);
    if (!term) continue;
    if (term[1] === left && term[3] === right) { source.push(term[2]); target.push(term[4]); }
    else if (term[1] === right && term[3] === left) { source.push(term[4]); target.push(term[2]); }
  }
  return { source, target };
}

export function publishedSnapshot(browse: KnowledgeBaseBrowse): SemanticSnapshot {
  return {
    models: browse.models.map(m => ({
      name: m.name,
      description: m.description ?? null,
      tableRole: m.tableRole ?? null,
      derived: !!m.derived,
      path: `models/${m.name}/metadata.yml`,
      columns: (m.columns ?? []).map(c => ({
        name: c.name, type: c.type ?? null, displayName: c.displayName ?? null, description: c.description ?? null, calculated: !!c.isCalculated,
        semanticType: c.semanticType ?? null, synonyms: c.synonyms ?? [],
        expression: c.expression ?? null, primaryKey: !!c.isPrimaryKey || c.name === m.primaryKey,
      })),
    })),
    relations: browse.relationships.map(r => {
      const [left = '', right = ''] = r.models ?? [];
      const { source, target } = conditionColumns(r.condition ?? '', left, right);
      return { name: r.name, left, right, joinType: r.joinType ?? '', condition: r.condition ?? '', sourceColumns: source, targetColumns: target, description: r.description ?? null };
    }),
  };
}

const JOINS: Record<string, { mark: string; label: string }> = {
  MANY_TO_ONE: { mark: 'N : 1', label: '多对一' },
  ONE_TO_MANY: { mark: '1 : N', label: '一对多' },
  ONE_TO_ONE: { mark: '1 : 1', label: '一对一' },
  MANY_TO_MANY: { mark: 'N : N', label: '多对多' },
};
export const joinMark = (type: string) => JOINS[type]?.mark ?? type;
export const joinLabel = (type: string) => JOINS[type]?.label ?? type;

export const relationsOf = (snapshot: SemanticSnapshot, model: string) => snapshot.relations.filter(r => r.left === model || r.right === model);
export const unrelatedModels = (snapshot: SemanticSnapshot) => snapshot.relations.length || snapshot.models.length > 1
  ? snapshot.models.filter(m => !relationsOf(snapshot, m.name).length) : [];

/** Only what the model records; an unmarked table stays a plain model, never a guess. */
export function modelTag(model: SemanticModel, unrelated: boolean): { label: string; tone: 'fact' | 'plain' | 'warn' } {
  if (unrelated) return { label: '未关联', tone: 'warn' };
  if (model.derived) return { label: 'SQL 定义', tone: 'plain' };
  const role = model.tableRole?.toUpperCase();
  if (role === 'FACT') return { label: '事实', tone: 'fact' };
  if (role === 'DIMENSION') return { label: '维度', tone: 'plain' };
  return { label: '模型', tone: 'plain' };
}

/**
 * Visual badge for a model card and rail entry. Explicit tableRole wins; next, relational topology
 * (pure many-side -> fact, pure one-side -> dimension, bridge with time -> fact); then leading
 * description wording and time/measure heuristics for standalone models.
 */
export function modelTone(
  model: SemanticModel,
  relations: SemanticRelation[] = [],
): { tone: 'fact' | 'dim' | 'sql' | 'plain'; glyph: '事' | '维' | '算' | '表'; label: string } {
  if (model.derived) return { tone: 'sql', glyph: '算', label: 'SQL 定义' };
  const role = model.tableRole?.toUpperCase();
  if (role === 'FACT') return { tone: 'fact', glyph: '事', label: '事实表' };
  if (role === 'DIMENSION') return { tone: 'dim', glyph: '维', label: '维度表' };
  const onManySide = relations.some(
    r => (r.joinType === 'MANY_TO_ONE' && r.left === model.name) || (r.joinType === 'ONE_TO_MANY' && r.right === model.name),
  );
  const onOneSide = relations.some(
    r => (r.joinType === 'MANY_TO_ONE' && r.right === model.name) || (r.joinType === 'ONE_TO_MANY' && r.left === model.name),
  );
  if (onManySide && !onOneSide) return { tone: 'fact', glyph: '事', label: '事实表' };
  if (onOneSide && !onManySide) return { tone: 'dim', glyph: '维', label: '维度表' };
  const hasTime = model.columns.some(c => c.semanticType === 'TIME' || /DATE|TIME/i.test(c.type ?? ''));
  if (onManySide && onOneSide && hasTime) return { tone: 'fact', glyph: '事', label: '事实表' };
  const lead = (model.description ?? '').split(/[。\n]/)[0] ?? '';
  if (/(?:维度表|维表|主数据表|dimension\s*table)/i.test(lead)) return { tone: 'dim', glyph: '维', label: '维度表' };
  if (/(?:事实表|明细表|交易流水|fact\s*table)/i.test(lead)) return { tone: 'fact', glyph: '事', label: '事实表' };
  const hasMeasure = model.columns.some(
    c => c.semanticType === 'MEASURE'
      || (/DEC|NUM|DOUBLE|FLOAT|REAL/i.test(c.type ?? '') && !/(_id|编号|编码|code)$/i.test(c.name)),
  );
  if (hasTime && hasMeasure) return { tone: 'fact', glyph: '事', label: '事实表' };
  return { tone: 'plain', glyph: '表', label: '数据表' };
}

export interface GhostRelation {
  id: string;
  left: string;
  right: string;
  leftCol: string;
  rightCol: string;
  ratio: string;
  acceptRule: string;
}

/** Extracts unconfirmed AI relation suggestions from HITL confirmations for canvas ghost-edge rendering. */
export function ghostRelationsFromConfirmations(
  confirmations: { id: string; options: { label: string; rule: string }[] }[],
  models: Pick<SemanticModel, 'name'>[],
  relations: Pick<SemanticRelation, 'left' | 'right'>[],
): GhostRelation[] {
  const modelNames = new Set(models.map(m => m.name));
  const out: GhostRelation[] = [];
  for (const item of confirmations) {
    const first = item.options[0];
    if (!first) continue;
    const text = `${first.rule} ${first.label}`;
    const match = text.match(/([^\s,，。：:()（）="']+)\.([A-Za-z0-9_]+)\s*(?:=|关联)\s*([^\s,，。：:()（）="']+)\.([A-Za-z0-9_]+)/);
    if (!match) continue;
    const [, left, leftCol, right, rightCol] = match;
    if (!modelNames.has(left) || !modelNames.has(right) || left === right) continue;
    const exists = relations.some(r => (r.left === left && r.right === right) || (r.left === right && r.right === left));
    if (exists) continue;
    const ratio = /ONE_TO_MANY|一对多/.test(text) ? '1 : N'
      : /MANY_TO_MANY|多对多/.test(text) ? 'N : N'
        : /ONE_TO_ONE|一对一/.test(text) ? '1 : 1' : 'N : 1';
    out.push({ id: item.id, left, right, leftCol, rightCol, ratio, acceptRule: first.rule });
  }
  return out;
}

/** Translates raw SQL data types like VARCHAR(1024) into compact Chinese labels for canvas cards. */
export function readableColumnType(type: string | null | undefined): string {
  const raw = (type ?? '').trim();
  if (!raw) return '';
  const upper = raw.toUpperCase();
  if (/^(?:N?VAR)?CHAR|TEXT|STRING|CLOB|UUID/.test(upper)) return '文本';
  if (/^TIMESTAMP|DATETIME/.test(upper)) return '时间';
  if (/^DATE\b/.test(upper)) return '日期';
  if (/^TIME\b/.test(upper)) return '时刻';
  if (/^(?:BIG|SMALL|TINY|MEDIUM)?INT|INTEGER|SERIAL/.test(upper)) return '整数';
  if (/^(?:DEC|DECIMAL|NUM|NUMERIC|DOUBLE|FLOAT|REAL|MONEY)/.test(upper)) return '数值';
  if (/^BOOL/.test(upper)) return '布尔';
  if (/^JSON/.test(upper)) return 'JSON';
  return raw.replace(/\([^)]*\)/g, '').toLowerCase();
}
