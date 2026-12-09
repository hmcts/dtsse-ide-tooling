import type { BoardConfig, QuickFilter } from './types';

export function stripOrderBy(jql: string): string {
  return jql.replace(/\s+order\s+by\s[^"')]*$/i, '').trim();
}

export function quoteJql(text: string): string {
  return `"${text.replace(/\\/g, '\\\\').replace(/"/g, '\\"')}"`;
}

export function allOf(clauses: readonly (string | undefined)[]): string {
  return clauses
    .filter((clause): clause is string => !!clause && clause.trim() !== '')
    .map((clause) => `(${stripOrderBy(clause)})`)
    .join(' AND ');
}

export const RANK_ORDER = 'ORDER BY Rank ASC';

export interface BoardQuery {
  sprintId?: number;
  quickFilters?: readonly QuickFilter[];
  updatedWithin?: string;
}

export function boardJql(config: BoardConfig, query: BoardQuery = {}): string {
  const clauses: (string | undefined)[] = [config.filterJql, ...(query.quickFilters ?? []).map((q) => q.jql)];
  if (config.type === 'scrum' && query.sprintId !== undefined) clauses.push(`sprint = ${query.sprintId}`);
  if (config.type === 'kanban') {
    const ids = config.columns.flatMap((c) => c.statusIds);
    if (ids.length > 0) clauses.push(`status in (${ids.join(', ')})`);
    clauses.push('statusCategory != Done OR updated >= -14d');
  }
  if (query.updatedWithin) clauses.push(`updated >= -${query.updatedWithin}`);
  return `${allOf(clauses)} ${RANK_ORDER}`;
}

export function sprintJql(config: BoardConfig, sprintId: number): string {
  return `${allOf([config.filterJql, `sprint = ${sprintId}`])} ${RANK_ORDER}`;
}

export function backlogJql(config: BoardConfig): string {
  const notInSprint = 'sprint is EMPTY OR (sprint not in openSprints() AND sprint not in futureSprints())';
  return `${allOf([config.filterJql, notInSprint, 'statusCategory != Done'])} ${RANK_ORDER}`;
}

export function myWorkJql(): string {
  return 'assignee = currentUser() AND statusCategory != Done ORDER BY updated DESC';
}
