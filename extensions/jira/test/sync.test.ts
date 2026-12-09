import { describe, expect, it } from 'vitest';
import { once } from '../src/core/once';
import { MAX_INCREMENTAL_GAP_MS, SyncTracker } from '../src/core/sync';

describe('SyncTracker', () => {
  it('discards reads that began before the latest change', () => {
    const sync = new SyncTracker();
    const first = sync.next();
    expect(sync.isCurrent(first)).toBe(true);
    const second = sync.next();
    expect(sync.isCurrent(first)).toBe(false);
    expect(sync.isCurrent(second)).toBe(true);
    expect(sync.generation).toBe(second);
  });

  it('is not synced until a read completes, and a new generation resets it', () => {
    const sync = new SyncTracker();
    expect(sync.synced).toBe(false);
    expect(sync.windowMinutes(1000)).toBeUndefined();
    sync.markSynced(0);
    expect(sync.synced).toBe(true);
    sync.next();
    expect(sync.synced).toBe(false);
  });

  it('looks back to the last sync plus a minute, and falls back to a full read after a long gap', () => {
    const sync = new SyncTracker();
    sync.markSynced(0);
    expect(sync.windowMinutes(0)).toBe(1);
    expect(sync.windowMinutes(30_000)).toBe(2);
    expect(sync.windowMinutes(60_000)).toBe(2);
    expect(sync.windowMinutes(60_001)).toBe(3);
    expect(sync.windowMinutes(5 * 60_000)).toBe(6);
    expect(sync.windowMinutes(MAX_INCREMENTAL_GAP_MS)).toBe(11);
    expect(sync.windowMinutes(MAX_INCREMENTAL_GAP_MS + 1)).toBeUndefined();
    expect(sync.windowMinutes(-5)).toBe(1);
  });
});

describe('once', () => {
  it('runs the first call only', () => {
    const seen: boolean[] = [];
    const finish = once((save: boolean) => seen.push(save));
    finish(false);
    finish(true);
    expect(seen).toEqual([false]);
  });
});
