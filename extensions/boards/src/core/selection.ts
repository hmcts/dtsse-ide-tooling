import { columnIndexOf } from './board';
import type { BoardConfig, Issue } from './types';

export function toggleSelection(selection: ReadonlySet<string>, key: string): Set<string> {
  const next = new Set(selection);
  if (!next.delete(key)) next.add(key);
  return next;
}

/** The keys from the anchor to the clicked card, inclusive, in the order given; just the clicked card when the anchor is not in that order. */
export function rangeSelection(
  order: readonly string[],
  anchor: string | undefined,
  key: string,
): Set<string> {
  const from = anchor === undefined ? -1 : order.indexOf(anchor);
  const to = order.indexOf(key);
  if (from < 0 || to < 0) return new Set([key]);
  return new Set(order.slice(Math.min(from, to), Math.max(from, to) + 1));
}

/** The selection limited to the keys still shown, or the same set when nothing was dropped. */
export function pruneSelection(
  selection: ReadonlySet<string>,
  visible: Iterable<string>,
): ReadonlySet<string> {
  const shown = new Set(visible);
  const kept = [...selection].filter((key) => shown.has(key));
  return kept.length === selection.size ? selection : new Set(kept);
}

/** The keys a drag carries: the whole selection when the dragged card is in it, otherwise the card alone. */
export function dragKeys(selection: ReadonlySet<string>, key: string): string[] {
  return selection.has(key) ? [...selection] : [key];
}

export interface DropPlan {
  /** Keys to send through the single-card move. */
  move: string[];
  /** Keys already in the target column. */
  skip: string[];
  /** Keys that are not on the board or are already being updated. */
  unavailable: string[];
}

export function planMultiDrop(
  keys: readonly string[],
  issues: ReadonlyMap<string, Issue>,
  config: BoardConfig,
  column: number,
  busy: ReadonlySet<string>,
  columnFor: (issue: Issue) => number = (issue) => columnIndexOf(config, issue.status.id),
): DropPlan {
  const plan: DropPlan = { move: [], skip: [], unavailable: [] };
  for (const key of keys) {
    const issue = issues.get(key);
    if (!issue || busy.has(key)) plan.unavailable.push(key);
    else if (columnFor(issue) === column) plan.skip.push(key);
    else plan.move.push(key);
  }
  return plan;
}

/** Collects the outcomes of the moves in one multi-card drop so the failures are reported once, when the last one settles. */
export class MoveBatch {
  private readonly open = new Set<string>();
  private readonly failures: string[] = [];

  start(keys: Iterable<string>): void {
    this.open.clear();
    this.failures.length = 0;
    for (const key of keys) this.open.add(key);
  }

  has(key: string): boolean {
    return this.open.has(key);
  }

  /** The report for the whole batch once its last move settles and at least one failed with a message. */
  settle(key: string, message: string | undefined): string | undefined {
    if (!this.open.delete(key)) return undefined;
    if (message) this.failures.push(message);
    if (this.open.size > 0 || this.failures.length === 0) return undefined;
    const report =
      this.failures.length === 1
        ? this.failures[0]
        : `${this.failures.length} cards did not move. ${this.failures.join(' ')}`;
    this.failures.length = 0;
    return report;
  }
}
