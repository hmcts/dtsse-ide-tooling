import { existsSync, readFileSync, statSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { describe, expect, it } from 'vitest';
import { withTempFile } from '../src/core/tempFile';

describe('withTempFile', () => {
  it('writes a private file in the temp directory and removes it after the task', async () => {
    let seen = '';
    await withTempFile('hello', async (path) => {
      seen = path;
      expect(path.startsWith(tmpdir())).toBe(true);
      expect(readFileSync(path, 'utf8')).toBe('hello');
      expect(statSync(path).mode & 0o777).toBe(0o600);
    });
    expect(existsSync(seen)).toBe(false);
  });

  it('removes the file when the task fails, and uses a new name each time', async () => {
    const paths: string[] = [];
    for (let i = 0; i < 2; i++) {
      await expect(
        withTempFile('x', async (path) => {
          paths.push(path);
          throw new Error('boom');
        }),
      ).rejects.toThrow('boom');
    }
    expect(paths[0]).not.toBe(paths[1]);
    expect(paths.some((path) => existsSync(path))).toBe(false);
  });
});
