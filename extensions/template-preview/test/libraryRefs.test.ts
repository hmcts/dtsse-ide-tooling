import { describe, expect, it } from 'vitest';
import { applyOverrides, parseLibraries } from '../src/library/config';
import { branchItems, describeRef, parseRefInput, pullNumber, RefOverrides, refItems, typedItem, withTypedItem } from '../src/library/refs';
import type { PullSummary } from '../src/library/github';

const lib = { owner: 'hmcts', repo: 'rdo-docmosis' };

describe('parseRefInput', () => {
  it.each([
    ['release/2', { ok: true, ref: 'release/2' }],
    ['  main ', { ok: true, ref: 'main' }],
    ['v1.2.0', { ok: true, ref: 'v1.2.0' }],
    ['0123abc4567def', { ok: true, ref: '0123abc4567def' }],
    ['#123', { ok: true, ref: 'pull/123', pull: 123 }],
    ['pull/9', { ok: true, ref: 'pull/9', pull: 9 }],
    ['https://github.com/hmcts/rdo-docmosis/pull/45', { ok: true, ref: 'pull/45', pull: 45 }],
    ['https://github.com/HMCTS/RDO-Docmosis/pull/45/files?diff=split#top', { ok: true, ref: 'pull/45', pull: 45 }],
  ])('reads %s', (text, expected) => {
    expect(parseRefInput(text, lib)).toEqual(expected);
  });

  it('rejects a pull request URL of another repository', () => {
    expect(parseRefInput('https://github.com/acme/other/pull/3', lib)).toEqual({
      ok: false,
      message: 'That pull request is in acme/other, not hmcts/rdo-docmosis.',
    });
  });

  it.each(['', '   ', '#0', 'a b', 'a..b', 'x:y', '-flag', 'branch.lock', 'https://example.com/hmcts/rdo-docmosis/pull/1', 'https://github.com/hmcts/rdo-docmosis/issues/1'])(
    'rejects %j',
    (text) => {
      expect(parseRefInput(text, lib).ok).toBe(false);
    },
  );
});

describe('describeRef', () => {
  it('names the default branch, a branch and a pull request', () => {
    expect(describeRef(undefined)).toBe('default branch');
    expect(describeRef('release')).toBe('release');
    expect(describeRef('pull/12')).toBe('PR #12');
    expect(describeRef('pull/12', 'Add notice')).toBe('PR #12: Add notice');
    expect(pullNumber('pull/12')).toBe(12);
    expect(pullNumber('pull/12/head')).toBeUndefined();
    expect(pullNumber(undefined)).toBeUndefined();
  });
});

describe('overrides layered over the configured libraries', () => {
  const { libraries } = parseLibraries([{ repo: 'acme/letters', ref: 'release', path: 'forms' }, { repo: 'acme/orders' }]);

  it('replaces the ref and the id, and remembers the configured ref', () => {
    const [letters, orders] = applyOverrides(libraries, { 'acme/letters@release:forms': { ref: 'pull/3', title: 'T' } });
    expect(letters).toMatchObject({ id: 'acme/letters@pull/3:forms', baseId: 'acme/letters@release:forms', ref: 'pull/3', configuredRef: 'release', override: { ref: 'pull/3', title: 'T' } });
    expect(orders).toBe(libraries[1]);
  });

  it('keeps a library at its configured ref when its override would collide with an earlier one', () => {
    const { libraries: pair } = parseLibraries([{ repo: 'acme/orders', ref: 'a' }, { repo: 'acme/orders', ref: 'b' }]);
    const result = applyOverrides(pair, { 'acme/orders@b:': { ref: 'a' } });
    expect(result.map((l) => l.id)).toEqual(['acme/orders@a:', 'acme/orders@b:']);
  });

  it('ignores an override equal to the configured ref', () => {
    expect(applyOverrides(libraries, { 'acme/orders@:': { ref: undefined as never } })).toEqual(libraries);
    expect(applyOverrides(libraries, { 'acme/letters@release:forms': { ref: 'release' } })).toEqual(libraries);
  });

  it('drops an override that would duplicate another library', () => {
    const twin = parseLibraries([{ repo: 'acme/a' }, { repo: 'acme/a', ref: 'x' }]).libraries;
    expect(applyOverrides(twin, { 'acme/a@:': { ref: 'x' } }).map((l) => l.id)).toEqual(['acme/a@x:']);
  });
});

describe('RefOverrides', () => {
  const memento = (initial: unknown = undefined) => {
    const data = new Map<string, unknown>(initial === undefined ? [] : [['hmctsTemplatePreview.libraryRefs', initial]]);
    return { data, get: <T>(key: string, fallback: T) => (data.get(key) as T) ?? fallback, update: async (key: string, value: unknown) => void data.set(key, value) };
  };

  it('saves and clears a choice, and clears it when the configured ref is chosen', async () => {
    const state = memento();
    const overrides = new RefOverrides(state);
    await overrides.set('a', { ref: 'pull/1', title: 'T' }, undefined);
    await overrides.set('b', { ref: 'main' }, undefined);
    expect(overrides.all()).toEqual({ a: { ref: 'pull/1', title: 'T' }, b: { ref: 'main' } });
    await overrides.set('a', undefined, undefined);
    await overrides.set('b', { ref: 'main' }, 'main');
    expect(overrides.all()).toEqual({});
  });

  it('ignores malformed stored values', () => {
    expect(new RefOverrides(memento([1, 2])).all()).toEqual({});
    expect(new RefOverrides(memento({ a: { ref: '' }, b: null, c: { ref: 'x', title: 4 } })).all()).toEqual({ c: { ref: 'x' } });
  });
});

describe('quick pick items', () => {
  const [library] = parseLibraries([{ repo: 'acme/letters' }]).libraries;
  const pulls: PullSummary[] = [
    { number: 7, title: 'Fork change', author: 'dev', headBranch: 'fix', headOwner: 'dev', fork: true, draft: false },
    { number: 8, title: 'Same repo', author: 'ann', headBranch: 'feat', headOwner: 'acme', fork: false, draft: true },
  ];

  it('offers the default branch, branches and the open pull requests', () => {
    const items = refItems(library!, pulls);
    expect(items.map((item) => item.label)).toEqual(['Default branch', 'Branches...', 'Open pull requests', '$(git-pull-request) #7 Fork change', '$(git-pull-request) #8 Same repo']);
    expect(items[0]).toMatchObject({ description: 'current', choice: { type: 'default' } });
    expect(items[2]?.kind).toBe(-1);
    expect(items[3]).toMatchObject({ description: 'dev · dev:fix', choice: { type: 'pull', number: 7, title: 'Fork change' } });
    expect(items[4]?.description).toBe('ann · feat · draft');
  });

  it('marks the current pull request and shows the configured ref when overridden', () => {
    const configured = parseLibraries([{ repo: 'acme/letters', ref: 'release' }]).libraries;
    const [overridden] = applyOverrides(configured, { 'acme/letters@release:': { ref: 'pull/8' } });
    const items = refItems(overridden!, pulls);
    expect(items[0]).toMatchObject({ label: 'Configured: release', detail: 'Clears the branch or pull request chosen here' });
    expect(items[0]?.description).toBeUndefined();
    expect(items[4]?.detail).toBe('current');
  });

  it('says why pull requests are missing', () => {
    expect(refItems(library!, undefined).at(-1)?.label).toBe('Loading pull requests...');
    expect(refItems(library!, []).at(-1)?.label).toBe('No open pull requests');
    expect(refItems(library!, undefined, 'rate limited').at(-1)?.label).toBe("Couldn't list pull requests: rate limited");
  });

  it('lists branches and offers what was typed', () => {
    expect(branchItems(library!, [{ name: 'main' }])).toEqual([{ label: '$(git-branch) main', description: undefined, choice: { type: 'ref', ref: 'main' } }]);
    expect(typedItem('', lib)).toBeUndefined();
    expect(typedItem('#12', lib)).toMatchObject({ label: '$(arrow-right) Use pull request #12', alwaysShow: true, choice: { type: 'typed' } });
    expect(typedItem('release', lib)).toMatchObject({ label: '$(arrow-right) Use release', choice: { type: 'typed' } });
    expect(typedItem('a b', lib)).toMatchObject({ label: expect.stringContaining('isn\'t a valid') });
    expect(typedItem('a b', lib)?.choice).toBeUndefined();
  });

  it('puts a plain typed name after the matches, and a #number or error before them', () => {
    const items = ['match'];
    expect(withTypedItem(items, 'typed', 'hearing', lib)).toEqual(['match', 'typed']);
    expect(withTypedItem(items, 'typed', '#12', lib)).toEqual(['typed', 'match']);
    expect(withTypedItem(items, 'typed', 'https://github.com/hmcts/rdo-docmosis/pull/4', lib)).toEqual(['typed', 'match']);
    expect(withTypedItem(items, 'typed', 'a b', lib)).toEqual(['match', 'typed']);
    expect(withTypedItem(items, undefined, '', lib)).toEqual(['match']);
  });

  it('says when a list was cut short', () => {
    expect(branchItems(library!, [{ name: 'main' }], true).at(-1)?.label).toBe('Showing the first 1 branches — go back and type a name to use another');
    expect(branchItems(library!, [{ name: 'main' }]).some((item) => !item.choice)).toBe(false);
    expect(refItems(library!, pulls, undefined, true).at(-1)?.label).toMatch(/^Showing the first 2 pull requests/);
    expect(refItems(library!, pulls).at(-1)?.choice).toBeDefined();
  });
});
