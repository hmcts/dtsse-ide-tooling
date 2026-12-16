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

/** The keys a drag carries: the whole selection when the dragged card is in it, otherwise the card alone. Cards still updating stay behind. */
export function dragKeys(
  selection: ReadonlySet<string>,
  key: string,
  busy: ReadonlySet<string> = new Set(),
): string[] {
  return (selection.has(key) ? [...selection] : [key]).filter((k) => !busy.has(k));
}

export interface DropPlan {
  /** Keys to send through the single-card move, by column and then by position on screen. */
  move: string[];
  /** Keys that are no longer on the board. */
  missing: string[];
}

export function planMultiDrop(
  keys: readonly string[],
  issues: ReadonlyMap<string, Issue>,
  config: BoardConfig,
  column: number,
  busy: ReadonlySet<string>,
  columnFor: (issue: Issue) => number = (issue) => columnIndexOf(config, issue.status.id),
  screen: readonly string[] = [],
): DropPlan {
  const plan: DropPlan = { move: [], missing: [] };
  const positions = new Map(screen.map((key, index) => [key, index]));
  const sortKey = new Map<string, [number, number]>();
  for (const key of keys) {
    const issue = issues.get(key);
    sortKey.set(key, [
      issue ? columnFor(issue) : Number.MAX_SAFE_INTEGER,
      positions.get(key) ?? Number.MAX_SAFE_INTEGER,
    ]);
  }
  const ordered = [...keys].sort((a, b) => {
    const [columnA = 0, positionA = 0] = sortKey.get(a) ?? [];
    const [columnB = 0, positionB = 0] = sortKey.get(b) ?? [];
    return columnA - columnB || positionA - positionB;
  });
  for (const key of ordered) {
    const issue = issues.get(key);
    if (!issue) plan.missing.push(key);
    else if (!busy.has(key) && columnFor(issue) !== column) plan.move.push(key);
  }
  return plan;
}

export interface QueuedMove {
  key: string;
  column: number;
  transitionId?: string;
}

/** Moves waiting to be sent one at a time, so the host runs one transition at once. */
export class MoveQueue {
  private readonly waiting: QueuedMove[] = [];
  private inFlight: string | undefined;

  add(move: QueuedMove): void {
    this.waiting.push(move);
  }

  /** The next move to send, once the one in flight has finished. */
  next(): QueuedMove | undefined {
    if (this.inFlight !== undefined) return undefined;
    const move = this.waiting.shift();
    this.inFlight = move?.key;
    return move;
  }

  finish(key: string): void {
    if (this.inFlight === key) this.inFlight = undefined;
  }

  /** Removes and returns the waiting moves whose key matches. */
  removeWhere(test: (key: string) => boolean): QueuedMove[] {
    const removed = this.waiting.filter((move) => test(move.key));
    for (const move of removed) this.waiting.splice(this.waiting.indexOf(move), 1);
    return removed;
  }
}

/** Collects the outcomes of the moves in one multi-card drop so the failures are reported once, when the last one settles. */
export class MoveBatch {
  private readonly open = new Set<string>();
  private readonly failures: string[] = [];

  /** Adds the moves to the batch in flight, or begins a new one. The notes are failures already known; the report comes back at once when nothing is left open. */
  start(keys: Iterable<string>, notes: readonly string[] = []): string | undefined {
    if (this.open.size === 0) this.failures.length = 0;
    for (const key of keys) this.open.add(key);
    this.failures.push(...notes);
    return this.report();
  }

  has(key: string): boolean {
    return this.open.has(key);
  }

  /** The report for the whole batch once its last move settles and at least one failed with a message. */
  settle(key: string, message: string | undefined): string | undefined {
    if (!this.open.delete(key)) return undefined;
    if (message) this.failures.push(message);
    return this.report();
  }

  private report(): string | undefined {
    if (this.open.size > 0 || this.failures.length === 0) return undefined;
    const report =
      this.failures.length === 1
        ? this.failures[0]
        : `${this.failures.length} cards did not move. ${this.failures.join(' ')}`;
    this.failures.length = 0;
    return report;
  }
}
