import type { BoardConfig, QuickFilter } from './types';

const isSpace = (char: string | undefined): boolean => char !== undefined && char.trim() === '';

/** Index just past `word` and the whitespace after it, or -1 when `word` and at least one space do not start at `from`. */
function skipWord(lower: string, from: number, word: string): number {
  if (!lower.startsWith(word, from)) return -1;
  let at = from + word.length;
  if (!isSpace(lower[at])) return -1;
  while (isSpace(lower[at])) at++;
  return at;
}

/** Drops the ORDER BY clause, which starts at the first ORDER BY outside quotes and runs to the end. */
export function stripOrderBy(jql: string): string {
  const lower = jql.toLowerCase();
  let quote: string | undefined;
  for (let at = 0; at < lower.length; at++) {
    const char = lower[at];
    if (quote) {
      if (char === '\\') at++;
      else if (char === quote) quote = undefined;
    } else if (char === '"' || char === "'") {
      quote = char;
    } else if (char === 'o' && (at === 0 || isSpace(lower[at - 1]) || lower[at - 1] === ')')) {
      const afterOrder = skipWord(lower, at, 'order');
      if (afterOrder !== -1 && skipWord(lower, afterOrder, 'by') !== -1) return jql.slice(0, at).trim();
    }
  }
  return jql.trim();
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
