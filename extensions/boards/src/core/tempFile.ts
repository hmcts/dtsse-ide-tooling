import { randomUUID } from 'node:crypto';
import { rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';

/** Writes text to a private file for a CLI that reads it by path, and removes the file once the task is done. */
export type WithTempFile = <T>(text: string, task: (path: string) => Promise<T>) => Promise<T>;

export const withTempFile: WithTempFile = async (text, task) => {
  const path = join(tmpdir(), `hmcts-boards-${randomUUID()}.md`);
  await writeFile(path, text, { encoding: 'utf8', mode: 0o600, flag: 'wx' });
  try {
    return await task(path);
  } finally {
    await rm(path, { force: true });
  }
};
