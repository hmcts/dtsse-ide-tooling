import { describe, expect, it } from 'vitest';
import { IssueCache, VersionedCache } from '../src/core/poll';
import type { Issue } from '../src/core/types';

const issue = (key: string, updated: string, summary = key): Issue => ({
  key,
  id: key,
  summary,
  type: { name: 'Task', subtask: false },
  status: { id: '1', name: 'Open', category: 'new' },
  labels: [],
  sprints: [],
  updated,
});

describe('IssueCache', () => {
  it('reports only new and changed issues when patched', () => {
    const cache = new IssueCache();
    cache.replace([issue('A-1', 't1'), issue('A-2', 't1')]);
    const changed = cache.patch([issue('A-1', 't1'), issue('A-2', 't2', 'renamed'), issue('A-3', 't1')]);
    expect(changed.map((i) => i.key)).toEqual(['A-2', 'A-3']);
    expect(cache.get('A-2')?.summary).toBe('renamed');
    expect(cache.all().map((i) => i.key)).toEqual(['A-1', 'A-2', 'A-3']);
  });

  it('reports nothing when the poll window brings back issues it already holds', () => {
    const cache = new IssueCache();
    cache.replace([issue('A-1', 't1')]);
    expect(cache.patch([issue('A-1', 't1')])).toEqual([]);
    expect(cache.patch([])).toEqual([]);
  });

  it('finds what changed and what left when resynced with a full read', () => {
    const cache = new IssueCache();
    cache.replace([issue('A-1', 't1'), issue('A-2', 't1'), issue('A-3', 't1')]);
    const result = cache.resync([issue('A-1', 't1'), issue('A-3', 't2'), issue('A-4', 't1')]);
    expect(result.changed.map((i) => i.key)).toEqual(['A-3', 'A-4']);
    expect(result.removed).toEqual(['A-2']);
    expect(cache.get('A-2')).toBeUndefined();
  });

  it('replaces its contents', () => {
    const cache = new IssueCache();
    cache.replace([issue('A-1', 't1')]);
    cache.replace([issue('B-1', 't1')]);
    expect(cache.all().map((i) => i.key)).toEqual(['B-1']);
  });
});

describe('VersionedCache', () => {
  it('returns a value only for the version it was stored with', () => {
    const cache = new VersionedCache<string>();
    cache.set('A-1', 'v1', 'rendered');
    expect(cache.get('A-1', 'v1')).toBe('rendered');
    expect(cache.get('A-1', 'v2')).toBeUndefined();
    expect(cache.get('B-1', 'v1')).toBeUndefined();
    cache.delete('A-1');
    expect(cache.get('A-1', 'v1')).toBeUndefined();
  });
});
