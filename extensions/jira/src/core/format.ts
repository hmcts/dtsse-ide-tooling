export function relativeTime(iso: string, now: Date): string {
  const then = Date.parse(iso);
  if (Number.isNaN(then)) return '';
  const seconds = Math.max(0, Math.round((now.getTime() - then) / 1000));
  if (seconds < 60) return 'just now';
  const minutes = Math.round(seconds / 60);
  if (minutes < 60) return `${minutes}m ago`;
  const hours = Math.round(minutes / 60);
  if (hours < 24) return `${hours}h ago`;
  const days = Math.round(hours / 24);
  return days < 30 ? `${days}d ago` : iso.slice(0, 10);
}

export function browseUrl(site: string, key: string): string {
  return `https://${site}/browse/${key}`;
}

export function boardUrl(site: string, projectKey: string | undefined, boardId: number): string {
  return projectKey
    ? `https://${site}/jira/software/projects/${projectKey}/boards/${boardId}`
    : `https://${site}`;
}
