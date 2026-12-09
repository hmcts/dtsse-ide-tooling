import { describe, expect, it } from 'vitest';
import { boardUrl, browseUrl, relativeTime } from '../src/core/format';

describe('format', () => {
  const now = new Date('2026-01-10T12:00:00Z');

  it('describes elapsed time', () => {
    expect(relativeTime('2026-01-10T11:59:50Z', now)).toBe('just now');
    expect(relativeTime('2026-01-10T11:30:00Z', now)).toBe('30m ago');
    expect(relativeTime('2026-01-10T07:00:00Z', now)).toBe('5h ago');
    expect(relativeTime('2026-01-07T12:00:00Z', now)).toBe('3d ago');
    expect(relativeTime('2025-06-01T12:00:00Z', now)).toBe('2025-06-01');
    expect(relativeTime('nope', now)).toBe('');
    expect(relativeTime('2026-01-11T12:00:00Z', now)).toBe('just now');
  });

  it('builds links', () => {
    expect(browseUrl('x.atlassian.net', 'A-1')).toBe('https://x.atlassian.net/browse/A-1');
    expect(boardUrl('x.atlassian.net', 'ABC', 7)).toBe(
      'https://x.atlassian.net/jira/software/projects/ABC/boards/7',
    );
    expect(boardUrl('x.atlassian.net', undefined, 7)).toBe('https://x.atlassian.net');
  });
});
