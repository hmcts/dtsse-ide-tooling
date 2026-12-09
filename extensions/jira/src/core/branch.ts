const MAX_SLUG = 50;

export function branchSlug(summary: string): string {
  return summary
    .toLowerCase()
    .replace(/[^a-z0-9]+/g, '-')
    .replace(/^-+/, '')
    .slice(0, MAX_SLUG)
    .replace(/-+$/, '');
}

export function branchName(key: string, summary: string): string {
  const slug = branchSlug(summary);
  return slug ? `feat/${key}-${slug}` : `feat/${key}`;
}
