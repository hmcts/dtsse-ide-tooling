import type { Issue } from './types';

/** Issues by key. An issue counts as changed when its `updated` stamp differs from the one held. */
export class IssueCache {
  private readonly items = new Map<string, Issue>();

  all(): Issue[] {
    return [...this.items.values()];
  }

  get(key: string): Issue | undefined {
    return this.items.get(key);
  }

  replace(issues: readonly Issue[]): void {
    this.items.clear();
    for (const issue of issues) this.items.set(issue.key, issue);
  }

  /** Stores the issues and returns those that are new or changed, leaving the unchanged ones alone. */
  patch(issues: readonly Issue[]): Issue[] {
    const changed: Issue[] = [];
    for (const issue of issues) {
      const held = this.items.get(issue.key);
      if (held && held.updated === issue.updated) continue;
      this.items.set(issue.key, issue);
      changed.push(issue);
    }
    return changed;
  }

  /** Replaces everything with a fresh full read and reports what differs. */
  resync(full: readonly Issue[]): { changed: Issue[]; removed: string[] } {
    const fresh = new Set(full.map((issue) => issue.key));
    const removed = [...this.items.keys()].filter((key) => !fresh.has(key));
    for (const key of removed) this.items.delete(key);
    return { changed: this.patch(full), removed };
  }
}

/** Values that depend on an issue's `updated` stamp, such as a rendered ticket. */
export class VersionedCache<T> {
  private readonly items = new Map<string, { version: string; value: T }>();

  get(key: string, version: string): T | undefined {
    const held = this.items.get(key);
    return held && held.version === version ? held.value : undefined;
  }

  set(key: string, version: string, value: T): void {
    this.items.set(key, { version, value });
  }

  delete(key: string): void {
    this.items.delete(key);
  }
}
