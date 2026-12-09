import { describe, expect, it } from 'vitest';
import { findOnPath, splitCommand } from '../src/core/command';

describe('splitCommand', () => {
  it('splits on whitespace', () => {
    expect(splitCommand(' hai --bg ')).toEqual({ command: 'hai', args: ['--bg'] });
  });
});

describe('findOnPath', () => {
  const has =
    (...found: string[]) =>
    (candidate: string) =>
      found.includes(candidate);

  it('finds a command in the first directory that has it', () => {
    expect(findOnPath('hai', '/a:/b:/c', has('/b/hai', '/c/hai'))).toBe('/b/hai');
  });

  it('tries extensions and skips empty entries', () => {
    expect(findOnPath('hai', ':/a', has('/a/hai.cmd'), ['', '.cmd'])).toBe('/a/hai.cmd');
  });

  it('checks a path as given', () => {
    expect(findOnPath('/x/hai', '/a', has('/x/hai'))).toBe('/x/hai');
    expect(findOnPath('/x/hai', '/a', has())).toBeUndefined();
  });

  it('finds nothing for an empty command or a missing one', () => {
    expect(findOnPath('', '/a', has('/a/'))).toBeUndefined();
    expect(findOnPath('hai', undefined, has('/a/hai'))).toBeUndefined();
  });
});
