import { describe, expect, it } from 'vitest';
import { branchName, branchSlug } from '../src/core/branch';

describe('branchSlug', () => {
  it('keeps lowercase letters, digits and single hyphens', () => {
    expect(branchSlug('Add "Sign in" page (v2)!')).toBe('add-sign-in-page-v2');
    expect(branchSlug('  --Fix   the__bug--  ')).toBe('fix-the-bug');
    expect(branchSlug('Ünïcode café')).toBe('n-code-caf');
  });

  it('caps the length without leaving a trailing hyphen', () => {
    const slug = branchSlug('word '.repeat(30));
    expect(slug.length).toBeLessThanOrEqual(50);
    expect(slug.endsWith('-')).toBe(false);
    expect(branchSlug(`${'a'.repeat(49)} b`)).toBe('a'.repeat(49));
  });

  it('is empty when nothing usable remains', () => {
    expect(branchSlug('!!!')).toBe('');
  });
});

describe('branchName', () => {
  it('prefixes the key', () => {
    expect(branchName('HDPI-12', 'Add the thing')).toBe('feat/HDPI-12-add-the-thing');
  });

  it('is the key alone without a usable summary', () => {
    expect(branchName('HDPI-12', '???')).toBe('feat/HDPI-12');
  });
});
