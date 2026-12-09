import { scrubAgentEnv } from './env';
import { TwgError } from './errors';
import { normaliseSite } from './site';

export interface RunResult {
  stdout: string;
  stderr: string;
  exitCode: number;
}

export interface RunOptions {
  env: NodeJS.ProcessEnv;
  timeoutMs: number;
}

/** Runs a program with an argument array. Resolves for any exit code; rejects only when it cannot start or times out. */
export type Runner = (file: string, args: readonly string[], options: RunOptions) => Promise<RunResult>;

export interface PageInfo {
  hasNextPage: boolean;
  nextCursor?: string;
}

export interface TwgResult<T> {
  data: T;
  pageInfo?: PageInfo;
}

export interface CallOptions {
  /** Calls that change an issue name it, so changes to one issue run one at a time in call order. */
  writeKey?: string;
}

export interface TwgClient {
  call<T = unknown>(args: readonly string[], options?: CallOptions): Promise<TwgResult<T>>;
  isSignedIn(): Promise<boolean>;
  /** The site named by the first successful response that carried one. */
  site(): string | undefined;
}

export interface TwgClientOptions {
  runner: Runner;
  twgPath?: () => string;
  env?: () => NodeJS.ProcessEnv;
  maxConcurrent?: number;
  refreshEveryMs?: number;
  timeoutMs?: number;
  now?: () => number;
}

export const OUTPUT_ARGS = ['--output', 'json', '--output-summary', 'none'] as const;

const AUTH_MESSAGE =
  /not (logged|signed) in|log ?in required|authentication required|run .?twg login|unauthori[sz]ed/i;

class Semaphore {
  private active = 0;
  private readonly waiting: (() => void)[] = [];

  constructor(private readonly max: number) {}

  async use<T>(task: () => Promise<T>): Promise<T> {
    if (this.active >= this.max) await new Promise<void>((resolve) => this.waiting.push(resolve));
    else this.active++;
    try {
      return await task();
    } finally {
      const next = this.waiting.shift();
      if (next) next();
      else this.active--;
    }
  }
}

interface Envelope {
  data?: unknown;
  pageInfo?: PageInfo;
  request?: { site?: unknown };
  ok?: boolean;
  error?: { code?: string; kind?: string; message?: string; statusCode?: number };
}

function parseEnvelope(text: string): Envelope | undefined {
  const trimmed = text.trim();
  if (!trimmed.startsWith('{')) return undefined;
  try {
    const value: unknown = JSON.parse(trimmed);
    return value && typeof value === 'object' ? (value as Envelope) : undefined;
  } catch {
    return undefined;
  }
}

function isAuthFailure(error: NonNullable<Envelope['error']>): boolean {
  const code = `${error.code ?? ''} ${error.kind ?? ''}`.toUpperCase();
  return code.includes('AUTH_REQUIRED') || error.statusCode === 401 || AUTH_MESSAGE.test(error.message ?? '');
}

export function createTwgClient(options: TwgClientOptions): TwgClient {
  const twgPath = options.twgPath ?? (() => 'twg');
  const baseEnv = options.env ?? (() => process.env);
  const pool = new Semaphore(options.maxConcurrent ?? 4);
  const refreshEveryMs = options.refreshEveryMs ?? 5 * 60_000;
  const timeoutMs = options.timeoutMs ?? 60_000;
  const now = options.now ?? Date.now;
  const writeTails = new Map<string, Promise<unknown>>();
  let site: string | undefined;
  let refreshing: Promise<void> | undefined;
  let refreshedAt = Number.NEGATIVE_INFINITY;

  const exec = async (args: readonly string[]): Promise<RunResult> => {
    try {
      return await options.runner(twgPath(), args, { env: scrubAgentEnv(baseEnv()), timeoutMs });
    } catch (error) {
      if (error instanceof TwgError) throw error;
      const code = (error as NodeJS.ErrnoException).code;
      if (code === 'ENOENT')
        throw new TwgError('missingCli', `The twg command was not found (${twgPath()}).`);
      throw new TwgError('command', error instanceof Error ? error.message : String(error));
    }
  };

  const freshAuth = (): Promise<void> => {
    if (refreshing) return refreshing;
    if (now() - refreshedAt < refreshEveryMs) return Promise.resolve();
    refreshing = exec(['auth', 'refresh'])
      .then(
        () => undefined,
        () => undefined,
      )
      .finally(() => {
        refreshedAt = now();
        refreshing = undefined;
      });
    return refreshing;
  };

  const execute = async <T>(args: readonly string[]): Promise<TwgResult<T>> => {
    await freshAuth();
    const result = await pool.use(() => exec([...args, ...OUTPUT_ARGS]));
    const envelope = parseEnvelope(result.stdout) ?? parseEnvelope(result.stderr);
    if (envelope?.ok === false || envelope?.error) {
      const error = envelope.error ?? {};
      const message = error.message ?? `twg failed (exit ${result.exitCode})`;
      const details = { exitCode: result.exitCode, code: error.code, statusCode: error.statusCode };
      throw new TwgError(isAuthFailure(error) ? 'auth' : 'command', message, details);
    }
    if (result.exitCode !== 0) {
      const text = (result.stderr || result.stdout).trim();
      const kind = AUTH_MESSAGE.test(text) ? 'auth' : 'command';
      throw new TwgError(kind, text.split('\n')[0] || `twg exited with ${result.exitCode}`, {
        exitCode: result.exitCode,
      });
    }
    if (!envelope)
      throw new TwgError('parse', 'twg returned output that is not JSON.', { exitCode: result.exitCode });
    site ??= normaliseSite(envelope.request?.site);
    return { data: envelope.data as T, pageInfo: envelope.pageInfo ?? undefined };
  };

  return {
    call<T>(args: readonly string[], callOptions: CallOptions = {}): Promise<TwgResult<T>> {
      const key = callOptions.writeKey;
      if (key === undefined) return execute<T>(args);
      const previous = writeTails.get(key) ?? Promise.resolve();
      const run = previous.then(() => execute<T>(args));
      const tail = run.then(
        () => undefined,
        () => undefined,
      );
      writeTails.set(key, tail);
      void tail.then(() => {
        if (writeTails.get(key) === tail) writeTails.delete(key);
      });
      return run;
    },

    site: () => site,

    async isSignedIn(): Promise<boolean> {
      try {
        const result = await exec(['whoami']);
        return result.exitCode === 0;
      } catch (error) {
        if (error instanceof TwgError && error.kind === 'missingCli') throw error;
        return false;
      }
    },
  };
}
