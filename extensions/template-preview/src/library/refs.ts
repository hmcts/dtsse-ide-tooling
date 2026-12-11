import type { LibraryConfig, RefOverride } from './config';
import type { BranchSummary, PullSummary } from './github';

/** The ref a pull request is stored as. GitHub also serves the PR head, forks included, as `refs/pull/<n>/head`. */
export const pullRef = (number: number): string => `pull/${number}`;

export function pullNumber(ref: string | undefined): number | undefined {
  const match = ref === undefined ? null : /^pull\/(\d+)$/.exec(ref);
  return match ? Number(match[1]) : undefined;
}

export type RefInput = { ok: true; ref: string; pull?: number } | { ok: false; message: string };

const PR_URL = /^https:\/\/(?:www\.)?github\.com\/([^/\s]+)\/([^/\s]+)\/pull\/(\d+)(?:[/?#].*)?$/i;
const INVALID_REF = /[\s~^:?*[\\\u0000-\u001f\u007f]|\.\.|@\{|\/\/|\.lock$|^\/|\/$|^-|\.$/;

/** Reads what the user typed: a `#123`, a pull request URL of this library's repository, or a branch, tag or commit. */
export function parseRefInput(text: string, library: Pick<LibraryConfig, 'owner' | 'repo'>): RefInput {
  const value = text.trim();
  if (!value) return { ok: false, message: 'Enter a branch, tag, commit, #pull-request number or pull request URL.' };

  const url = PR_URL.exec(value);
  if (url) {
    const [, owner, repo, number] = url;
    if (owner!.toLowerCase() !== library.owner.toLowerCase() || repo!.toLowerCase() !== library.repo.toLowerCase()) {
      return { ok: false, message: `That pull request is in ${owner}/${repo}, not ${library.owner}/${library.repo}.` };
    }
    return pull(Number(number));
  }
  if (/^https?:\/\//i.test(value)) return { ok: false, message: `Expected a pull request URL like https://github.com/${library.owner}/${library.repo}/pull/123.` };

  const hash = /^#(\d+)$/.exec(value) ?? /^pull\/(\d+)$/.exec(value);
  if (hash) return pull(Number(hash[1]));

  if (INVALID_REF.test(value)) return { ok: false, message: `"${value}" isn't a valid branch, tag or commit name.` };
  return { ok: true, ref: value };
}

function pull(number: number): RefInput {
  return number > 0 ? { ok: true, ref: pullRef(number), pull: number } : { ok: false, message: 'Pull request numbers start at 1.' };
}

/** How a ref reads in the view: `PR #123: title`, or the branch, tag or commit as given. */
export function describeRef(ref: string | undefined, title?: string): string {
  if (ref === undefined) return 'default branch';
  const number = pullNumber(ref);
  if (number === undefined) return ref;
  return title ? `PR #${number}: ${title}` : `PR #${number}`;
}

export const describeLibraryRef = (library: Pick<LibraryConfig, 'ref' | 'override'>): string => describeRef(library.ref, library.override?.title);

/** The saved choices: library id (as configured) to the ref chosen for it. */
export interface Memento {
  get<T>(key: string, fallback: T): T;
  update(key: string, value: unknown): Thenable<void>;
}

const OVERRIDES_KEY = 'hmctsTemplatePreview.libraryRefs';

export class RefOverrides {
  constructor(private readonly state: Memento) {}

  all(): Record<string, RefOverride> {
    const stored = this.state.get<unknown>(OVERRIDES_KEY, {});
    if (typeof stored !== 'object' || stored === null || Array.isArray(stored)) return {};
    const out: Record<string, RefOverride> = {};
    for (const [id, value] of Object.entries(stored)) {
      const v = value as Partial<RefOverride> | null;
      if (v && typeof v.ref === 'string' && v.ref) out[id] = { ref: v.ref, ...(typeof v.title === 'string' ? { title: v.title } : {}) };
    }
    return out;
  }

  /** Choosing the configured ref again clears the override. */
  async set(id: string, override: RefOverride | undefined, configuredRef: string | undefined): Promise<void> {
    const next = { ...this.all() };
    if (override && override.ref !== configuredRef) next[id] = override;
    else delete next[id];
    await this.state.update(OVERRIDES_KEY, next);
  }
}

export type RefChoice =
  | { type: 'default' }
  | { type: 'pull'; number: number; title: string }
  | { type: 'ref'; ref: string }
  | { type: 'branches' }
  | { type: 'typed' };

export interface RefItem {
  label: string;
  description?: string;
  detail?: string;
  kind?: -1;
  alwaysShow?: boolean;
  choice?: RefChoice;
}

const SEPARATOR = -1;

const truncatedItem = (count: number, what: string, hint: string): RefItem => ({ label: `Showing the first ${count} ${what} — ${hint}` });

export function refItems(library: LibraryConfig, pulls: readonly PullSummary[] | undefined, pullsError?: string, pullsTruncated = false): RefItem[] {
  const configured = library.override ? library.configuredRef : library.ref;
  const active = library.ref;
  const items: RefItem[] = [
    {
      label: configured === undefined ? 'Default branch' : `Configured: ${describeRef(configured)}`,
      description: active === configured ? 'current' : undefined,
      detail: library.override ? 'Clears the branch or pull request chosen here' : undefined,
      choice: { type: 'default' },
    },
    { label: 'Branches...', description: 'Pick from the repository\'s branches', choice: { type: 'branches' } },
  ];
  items.push({ label: 'Open pull requests', kind: SEPARATOR });
  if (pullsError) items.push({ label: `Couldn't list pull requests: ${pullsError}` });
  else if (pulls === undefined) items.push({ label: 'Loading pull requests...' });
  else if (pulls.length === 0) items.push({ label: 'No open pull requests' });
  for (const pr of pulls ?? []) {
    items.push({
      label: `$(git-pull-request) #${pr.number} ${pr.title}`,
      description: `${pr.author} · ${pr.fork ? `${pr.headOwner}:${pr.headBranch}` : pr.headBranch}${pr.draft ? ' · draft' : ''}`,
      detail: active === pullRef(pr.number) ? 'current' : undefined,
      choice: { type: 'pull', number: pr.number, title: pr.title },
    });
  }
  if (pullsTruncated && pulls) items.push(truncatedItem(pulls.length, 'pull requests', 'type #number to use another'));
  return items;
}

export function branchItems(library: Pick<LibraryConfig, 'ref'>, branches: readonly BranchSummary[], truncated = false): RefItem[] {
  const items: RefItem[] = branches.map((branch) => ({
    label: `$(git-branch) ${branch.name}`,
    description: library.ref === branch.name ? 'current' : undefined,
    choice: { type: 'ref', ref: branch.name },
  }));
  if (truncated) items.push(truncatedItem(branches.length, 'branches', 'go back and type a name to use another'));
  return items;
}

/**
 * Adds the item for what was typed. A `#123` or pull request URL, or text that isn't a valid ref, goes first;
 * a plain name goes last so Enter picks the first matching branch or pull request rather than the typed text.
 */
export function withTypedItem<T>(items: T[], typed: T | undefined, text: string, library: Pick<LibraryConfig, 'owner' | 'repo'>): T[] {
  if (!typed) return items;
  const parsed = parseRefInput(text, library);
  return !parsed.ok || parsed.pull !== undefined ? [typed, ...items] : [...items, typed];
}

/** The item offered for what has been typed, or undefined when the text is empty. */
export function typedItem(text: string, library: Pick<LibraryConfig, 'owner' | 'repo'>): RefItem | undefined {
  if (!text.trim()) return undefined;
  const parsed = parseRefInput(text, library);
  if (!parsed.ok) return { label: '$(error) ' + parsed.message, alwaysShow: true };
  return {
    label: `$(arrow-right) Use ${parsed.pull === undefined ? text.trim() : `pull request #${parsed.pull}`}`,
    description: parsed.pull === undefined ? 'branch, tag or commit' : undefined,
    alwaysShow: true,
    choice: { type: 'typed' },
  };
}
