export const LIBRARIES_SETTING = 'templateLibraries';

/** The setting's default; package.json declares the same value. */
export const DEFAULT_LIBRARIES: readonly Readonly<{ repo: string; path: string }>[] = Object.freeze([
  Object.freeze({ repo: 'hmcts/rdo-docmosis', path: 'Templates' }),
]);

export interface LibraryConfig {
  /** Identifies the library across reloads: repo, ref and path together. */
  id: string;
  owner: string;
  repo: string;
  /** Undefined means the repo's default branch. */
  ref: string | undefined;
  /** Folder prefix in the repo, without leading or trailing slashes; '' is the whole repo. */
  path: string;
  label: string;
  /** Set when a ref chosen in the view replaces the configured one; `id` then follows the chosen ref. */
  baseId?: string;
  /** The ref from the setting, which applies again when the override is cleared. */
  configuredRef?: string | undefined;
  override?: RefOverride;
}

/** A ref chosen in the view. A pull request is stored as `pull/<number>` so its head is resolved on every check. */
export interface RefOverride {
  ref: string;
  /** The pull request's title when it was chosen, for display. */
  title?: string;
}

export interface ParsedLibraries {
  libraries: LibraryConfig[];
  errors: string[];
  /** Usable entries left out because they repeat an earlier one. */
  warnings: string[];
}

const OWNER = /^[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?$/;
const REPO = /^[A-Za-z0-9._-]+$/;

export function normalisePath(value: string): string {
  return value
    .split('/')
    .filter((part) => part !== '' && part !== '.')
    .join('/');
}

export const libraryId = (owner: string, repo: string, ref: string | undefined, folder: string): string =>
  `${owner.toLowerCase()}/${repo.toLowerCase()}@${ref ?? ''}:${folder}`;

/** The id the library has without an override: what the view's items and the saved overrides are keyed by. */
export const baseIdOf = (library: LibraryConfig): string => library.baseId ?? library.id;

/**
 * Layers chosen refs over the configured libraries. An override that would make a library identical to
 * another library's configured ref, or to an earlier library, is ignored, so every id stays unique and
 * no library is hidden by another's choice.
 */
export function applyOverrides(libraries: readonly LibraryConfig[], overrides: Readonly<Record<string, RefOverride>>): LibraryConfig[] {
  const configuredIds = new Set(libraries.map((library) => library.id));
  const seen = new Set<string>();
  const out: LibraryConfig[] = [];
  for (const library of libraries) {
    const override = overrides[library.id];
    let effective: LibraryConfig =
      override && override.ref !== library.ref
        ? { ...library, id: libraryId(library.owner, library.repo, override.ref, library.path), ref: override.ref, baseId: library.id, configuredRef: library.ref, override }
        : library;
    if (effective !== library && (configuredIds.has(effective.id) || seen.has(effective.id))) effective = library;
    if (seen.has(effective.id)) continue;
    seen.add(effective.id);
    out.push(effective);
  }
  return out;
}

export function parseLibraries(raw: unknown): ParsedLibraries {
  const libraries: LibraryConfig[] = [];
  const errors: string[] = [];
  const warnings: string[] = [];
  if (raw === undefined || raw === null) return { libraries, errors, warnings };
  if (!Array.isArray(raw)) return { libraries, errors: ['expected an array of libraries'], warnings };

  const seen = new Map<string, number>();
  raw.forEach((item: unknown, index) => {
    const where = `entry ${index + 1}`;
    if (typeof item !== 'object' || item === null || Array.isArray(item)) {
      errors.push(`${where}: expected an object with a "repo"`);
      return;
    }
    const entry = item as Record<string, unknown>;
    const [owner, repo, ...rest] = typeof entry.repo === 'string' ? entry.repo.trim().split('/') : [];
    if (!owner || !repo || rest.length > 0 || !OWNER.test(owner) || !REPO.test(repo) || repo === '.' || repo === '..') {
      errors.push(`${where}: "repo" must be "owner/name"`);
      return;
    }
    for (const key of ['ref', 'path', 'label'] as const) {
      if (entry[key] !== undefined && typeof entry[key] !== 'string') {
        errors.push(`${where}: "${key}" must be a string`);
        return;
      }
    }
    const ref = (entry.ref as string | undefined)?.trim() || undefined;
    const folder = normalisePath((entry.path as string | undefined) ?? '');
    if (folder.split('/').includes('..')) {
      errors.push(`${where}: "path" can't contain ".."`);
      return;
    }
    // GitHub matches owner and repo names case-insensitively; refs and paths are case-sensitive.
    const id = libraryId(owner, repo, ref, folder);
    const first = seen.get(id);
    if (first !== undefined) {
      warnings.push(`${where} repeats entry ${first} (same repo, ref and path), so it is ignored`);
      return;
    }
    seen.set(id, index + 1);
    const label = (entry.label as string | undefined)?.trim() || `${owner}/${repo}${folder ? `/${folder}` : ''}`;
    libraries.push({ id, owner, repo, ref, path: folder, label });
  });
  return { libraries, errors, warnings };
}
