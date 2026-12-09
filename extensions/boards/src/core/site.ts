/** A site given as a bare host name or a URL, reduced to the host name. */
export function normaliseSite(value: unknown): string | undefined {
  if (typeof value !== 'string') return undefined;
  const host = value
    .trim()
    .replace(/^https?:\/\//i, '')
    .replace(/\/.*$/, '');
  return host || undefined;
}

/** The configured override wins; otherwise the site twg reported. */
export function resolveSite(override: string, captured: string | undefined): string | undefined {
  return normaliseSite(override) ?? captured;
}
