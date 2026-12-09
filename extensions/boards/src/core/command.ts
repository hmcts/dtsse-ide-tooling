import { delimiter, join } from 'node:path';

export function splitCommand(commandLine: string): { command: string; args: string[] } {
  const [command = '', ...args] = commandLine.trim().split(/\s+/);
  return { command, args };
}

export function findOnPath(
  command: string,
  pathEnv: string | undefined,
  exists: (candidate: string) => boolean,
  extensions: string[] = [''],
): string | undefined {
  if (command === '') return undefined;
  if (command.includes('/') || command.includes('\\')) return exists(command) ? command : undefined;
  for (const dir of (pathEnv ?? '').split(delimiter)) {
    if (dir === '') continue;
    for (const extension of extensions) {
      const candidate = join(dir, command + extension);
      if (exists(candidate)) return candidate;
    }
  }
  return undefined;
}
