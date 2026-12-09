/** The longest gap after which a window of recent changes is no longer trusted and everything is read again. */
export const MAX_INCREMENTAL_GAP_MS = 10 * 60_000;

/**
 * Keeps slow reads from overwriting newer state: every change of what is on screen starts a new generation, and a
 * read that began in an older one is discarded. It also remembers when the screen last matched the site.
 */
export class SyncTracker {
  private current = 0;
  private syncedAt: number | undefined;

  get generation(): number {
    return this.current;
  }

  /** Starts a new generation. Nothing counts as synced until the read for it completes. */
  next(): number {
    this.syncedAt = undefined;
    return ++this.current;
  }

  isCurrent(generation: number): boolean {
    return generation === this.current;
  }

  get synced(): boolean {
    return this.syncedAt !== undefined;
  }

  /** `at` is when the read began, so anything that changed while it ran is read again next time. */
  markSynced(at: number): void {
    this.syncedAt = at;
  }

  /** Minutes to look back with `updated >= -Nm`, or undefined when a full read is needed instead. */
  windowMinutes(now: number): number | undefined {
    if (this.syncedAt === undefined || now - this.syncedAt > MAX_INCREMENTAL_GAP_MS) return undefined;
    return Math.ceil(Math.max(0, now - this.syncedAt) / 60_000) + 1;
  }
}
