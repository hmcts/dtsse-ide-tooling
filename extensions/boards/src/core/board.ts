import type { BoardColumn, BoardConfig, Issue, ParentRef, StatusRef, Swimlane, Transition } from './types';

export function columnIndexOf(config: BoardConfig, statusId: string): number {
  return config.columns.findIndex((column) => column.statusIds.includes(statusId));
}

export function filterIssues(issues: readonly Issue[], text: string): Issue[] {
  const needle = text.trim().toLowerCase();
  if (!needle) return [...issues];
  return issues.filter((issue) =>
    [
      issue.key,
      issue.summary,
      issue.assignee?.displayName,
      issue.type.name,
      issue.priority?.name,
      ...issue.labels,
    ]
      .filter((part): part is string => !!part)
      .some((part) => part.toLowerCase().includes(needle)),
  );
}

/** Value of a dropdown filter that selects the issues with no epic or no assignee. */
export const NO_VALUE = '\u0000none';

export interface DropdownFilters {
  epic?: string;
  type?: string;
  assignee?: string;
}

export interface FilterOption {
  value: string;
  label: string;
}

export interface FilterOptions {
  epic: FilterOption[];
  type: FilterOption[];
  assignee: FilterOption[];
}

/** The epic an issue belongs to: its parent when that is an epic, or else its parent's epic when the parent is among the loaded issues. */
function epicOf(issue: Issue, loaded: ReadonlyMap<string, Issue>): ParentRef | undefined {
  const { parent } = issue;
  if (!parent) return undefined;
  if (parent.epic) return parent;
  const above = loaded.get(parent.key)?.parent;
  return above?.epic ? above : undefined;
}

const byKey = (issues: readonly Issue[]): Map<string, Issue> => new Map(issues.map((i) => [i.key, i]));

/** Issues matching every dropdown filter that is set. */
export function applyDropdownFilters(
  issues: readonly Issue[],
  filters: DropdownFilters,
  loaded: readonly Issue[] = issues,
): Issue[] {
  const { epic, type, assignee } = filters;
  const lookup = byKey(loaded);
  return issues.filter(
    (issue) =>
      (epic === undefined || (epicOf(issue, lookup)?.key ?? NO_VALUE) === epic) &&
      (type === undefined || issue.type.name === type) &&
      (assignee === undefined || (issue.assignee?.accountId ?? NO_VALUE) === assignee),
  );
}

function optionList(
  labels: Map<string, string>,
  none: { label: string; present: boolean } | undefined,
  selected: string | undefined,
  selectedLabel: string | undefined,
): FilterOption[] {
  if (selected !== undefined && selected !== NO_VALUE && !labels.has(selected))
    labels.set(selected, selectedLabel ?? selected);
  const list = [...labels].map(([value, label]) => ({ value, label }));
  list.sort((a, b) => a.label.localeCompare(b.label));
  if (none && (none.present || selected === NO_VALUE)) list.unshift({ value: NO_VALUE, label: none.label });
  return list;
}

/** The choices for each dropdown, from the loaded issues. A selected value no issue has any more is kept, under the label it was picked with, so it can be seen and cleared. */
export function buildFilterOptions(
  issues: readonly Issue[],
  selected: DropdownFilters = {},
  selectedLabels: DropdownFilters = {},
): FilterOptions {
  const epics = new Map<string, string>();
  const types = new Map<string, string>();
  const assignees = new Map<string, string>();
  const lookup = byKey(issues);
  let noEpic = false;
  let unassigned = false;
  for (const issue of issues) {
    const epic = epicOf(issue, lookup);
    if (epic) epics.set(epic.key, `${epic.key} ${epic.summary}`);
    else noEpic = true;
    types.set(issue.type.name, issue.type.name);
    if (issue.assignee) assignees.set(issue.assignee.accountId, issue.assignee.displayName);
    else unassigned = true;
  }
  return {
    epic: optionList(epics, { label: 'No epic', present: noEpic }, selected.epic, selectedLabels.epic),
    type: optionList(types, undefined, selected.type, selectedLabels.type),
    assignee: optionList(
      assignees,
      { label: 'Unassigned', present: unassigned },
      selected.assignee,
      selectedLabels.assignee,
    ),
  };
}

export interface Lane {
  id: string;
  label: string;
  cells: Issue[][];
}

function laneOf(
  issue: Issue,
  swimlane: Swimlane,
  loaded: ReadonlyMap<string, Issue>,
): { id: string; label: string } {
  if (swimlane === 'epic') {
    const epic = epicOf(issue, loaded);
    return epic ? { id: epic.key, label: `${epic.key} ${epic.summary}` } : { id: '', label: 'No epic' };
  }
  if (swimlane === 'assignee') {
    return issue.assignee
      ? { id: issue.assignee.accountId, label: issue.assignee.displayName }
      : { id: '', label: 'Unassigned' };
  }
  return { id: 'all', label: '' };
}

/** Issues grouped into swimlanes of one cell per column, in the order given. `columnFor` lets a pending move place a card early. */
export function buildLanes(
  config: BoardConfig,
  issues: readonly Issue[],
  swimlane: Swimlane,
  columnFor: (issue: Issue) => number = (issue) => columnIndexOf(config, issue.status.id),
  loaded: readonly Issue[] = issues,
): Lane[] {
  const lanes = new Map<string, Lane>();
  const lookup = byKey(loaded);
  for (const issue of issues) {
    const column = columnFor(issue);
    if (column < 0) continue;
    const { id, label } = laneOf(issue, swimlane, lookup);
    let lane = lanes.get(id);
    if (!lane) {
      lane = { id, label, cells: config.columns.map(() => []) };
      lanes.set(id, lane);
    }
    lane.cells[column]?.push(issue);
  }
  const ordered = [...lanes.values()];
  if (swimlane === 'none')
    return ordered.length ? ordered : [{ id: 'all', label: '', cells: config.columns.map(() => []) }];
  return ordered.sort((a, b) => Number(a.id === '') - Number(b.id === '') || a.label.localeCompare(b.label));
}

export type WipState = 'none' | 'ok' | 'at' | 'over';

export function wipState(count: number, column: Pick<BoardColumn, 'max'>): WipState {
  if (column.max === undefined) return 'none';
  if (count > column.max) return 'over';
  return count === column.max ? 'at' : 'ok';
}

export function columnCounts(
  config: BoardConfig,
  issues: readonly Issue[],
  columnFor?: (issue: Issue) => number,
): number[] {
  const counts = config.columns.map(() => 0);
  for (const issue of issues) {
    const column = columnFor ? columnFor(issue) : columnIndexOf(config, issue.status.id);
    if (column >= 0) counts[column] = (counts[column] ?? 0) + 1;
  }
  return counts;
}

export type DropChoice = { kind: 'same' } | { kind: 'transition'; transition: Transition } | { kind: 'none' };

/** The transition that moves an issue into a column: the first, in the column's status order, that the issue can reach. */
export function pickTransition(
  column: BoardColumn,
  current: StatusRef,
  transitions: readonly Transition[],
): DropChoice {
  if (column.statusIds.includes(current.id)) return { kind: 'same' };
  for (const name of column.statusNames) {
    const transition = transitions.find((t) => t.toName.toLowerCase() === name.toLowerCase());
    if (transition) return { kind: 'transition', transition };
  }
  return { kind: 'none' };
}

/** The move for a drop: the transition the user chose when there is one, otherwise the first that reaches the column. */
export function chooseMove(
  column: BoardColumn,
  current: StatusRef,
  transitions: readonly Transition[],
  transitionId?: string,
): DropChoice {
  if (transitionId === undefined) return pickTransition(column, current, transitions);
  const transition = transitions.find((t) => t.id === transitionId);
  return transition ? { kind: 'transition', transition } : { kind: 'none' };
}

/** Cards moved before the site has confirmed it; a failed move puts the card back by forgetting it. */
export class OptimisticMoves {
  private readonly pending = new Map<string, number>();
  private readonly unconfirmed = new Set<string>();

  begin(key: string, column: number): void {
    this.unconfirmed.delete(key);
    this.pending.set(key, column);
  }

  settle(key: string): void {
    this.pending.delete(key);
    this.unconfirmed.delete(key);
  }

  /** The move succeeded on the site but the fresh issue could not be read: the position holds until a later read confirms it. */
  holdUnconfirmed(key: string): void {
    if (this.pending.has(key)) this.unconfirmed.add(key);
  }

  /** Releases held moves for the keys; the issues those reads carry now say where the cards belong. */
  confirm(keys: Iterable<string>): void {
    for (const key of keys) if (this.unconfirmed.has(key)) this.settle(key);
  }

  confirmAll(): void {
    this.confirm([...this.unconfirmed]);
  }

  rollback(key: string): boolean {
    this.unconfirmed.delete(key);
    return this.pending.delete(key);
  }

  isPending(key: string): boolean {
    return this.pending.has(key);
  }

  pendingKeys(): Set<string> {
    return new Set(this.pending.keys());
  }

  columnFor(config: BoardConfig, issue: Issue): number {
    return this.pending.get(issue.key) ?? columnIndexOf(config, issue.status.id);
  }
}

export function daysLeft(endDate: string | undefined, now: Date): number | undefined {
  if (!endDate) return undefined;
  const end = Date.parse(endDate);
  if (Number.isNaN(end)) return undefined;
  return Math.max(0, Math.ceil((end - now.getTime()) / 86_400_000));
}

export function initials(name: string | undefined): string {
  const parts = (name ?? '').split(/\s+/).filter(Boolean);
  if (parts.length === 0) return '';
  const first = parts[0] ?? '';
  const last = parts.length > 1 ? (parts[parts.length - 1] ?? '') : '';
  return `${first[0] ?? ''}${last[0] ?? ''}`.toUpperCase();
}

/** The column a transition lands in, matched by status name like a drop, or -1 when the board has no such column. */
export function columnForTransition(config: Pick<BoardConfig, 'columns'>, transition: Transition): number {
  const name = transition.toName.toLowerCase();
  return config.columns.findIndex((column) => column.statusNames.some((s) => s.toLowerCase() === name));
}

/** The first transition into an In Progress status, which is how a ticket is started. */
export function startTransition(transitions: readonly Transition[]): Transition | undefined {
  return transitions.find((t) => t.category.toLowerCase() === 'in progress');
}
