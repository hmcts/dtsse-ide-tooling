import { execFile } from 'node:child_process';
import { TwgError } from '../core/errors';
import type { Runner } from '../core/twgClient';

export const execRunner: Runner = (file, args, { env, timeoutMs }) =>
  new Promise((resolve, reject) => {
    const child = execFile(
      file,
      [...args],
      { env, timeout: timeoutMs, maxBuffer: 64 * 1024 * 1024, windowsHide: true },
      (error, stdout, stderr) => {
        if (!error) return resolve({ stdout, stderr, exitCode: 0 });
        const failure = error as NodeJS.ErrnoException & { killed?: boolean; signal?: string | null };
        if (failure.killed || failure.signal)
          return reject(new TwgError('timeout', `twg did not finish within ${timeoutMs / 1000}s.`));
        if (typeof failure.code === 'number') return resolve({ stdout, stderr, exitCode: failure.code });
        reject(failure);
      },
    );
    child.stdin?.end();
  });
