import { describe, expect, it, vi } from 'vitest';
import { TwgError } from '../src/core/errors';
import { createTwgClient, type Runner, type RunResult } from '../src/core/twgClient';

const ok = (data: unknown, extra: object = {}): RunResult => ({
  stdout: JSON.stringify({ apiVersion: 'v2', command: 'x', data, ...extra }),
  stderr: '',
  exitCode: 0,
});

function setup(respond: (args: readonly string[]) => RunResult | Promise<RunResult> = () => ok({})) {
  const runs: { file: string; args: readonly string[]; env: NodeJS.ProcessEnv }[] = [];
  const runner: Runner = async (file, args, options) => {
    runs.push({ file, args, env: options.env });
    if (args[0] === 'auth') return { stdout: '', stderr: '', exitCode: 0 };
    return respond(args);
  };
  const client = createTwgClient({
    runner,
    twgPath: () => '/bin/twg',
    env: () => ({ HOME: '/h', CLAUDECODE: '1', TWG_AGENT_DEFAULTS: '1', SSH_AGENT_PID: '9' }),
  });
  return { client, runs, calls: () => runs.filter((r) => r.args[0] !== 'auth') };
}

describe('twgClient', () => {
  it('appends json output without a summary envelope and passes arguments as an array', async () => {
    const { client, calls } = setup(() => ok([{ summary: 'S' }]));
    const result = await client.call<{ summary: string }[]>(['jira', 'workitem', 'get', 'A-1; rm -rf /']);
    expect(result.data[0]?.summary).toBe('S');
    expect(calls()[0]?.file).toBe('/bin/twg');
    expect(calls()[0]?.args).toEqual([
      'jira',
      'workitem',
      'get',
      'A-1; rm -rf /',
      '--output',
      'json',
      '--output-summary',
      'none',
    ]);
  });

  it('captures the site from the first response that names one', async () => {
    const answers = [
      ok({}),
      ok({}, { request: { site: 'first.example.net' } }),
      ok({}, { request: { site: 'second.example.net' } }),
    ];
    const { client } = setup(() => answers.shift() ?? ok({}));
    expect(client.site()).toBeUndefined();
    await client.call(['x']);
    expect(client.site()).toBeUndefined();
    await client.call(['x']);
    await client.call(['x']);
    expect(client.site()).toBe('first.example.net');
  });

  it('returns page info', async () => {
    const { client } = setup(() => ok({ issues: [] }, { pageInfo: { hasNextPage: true, nextCursor: 'c' } }));
    expect((await client.call(['x'])).pageInfo).toEqual({ hasNextPage: true, nextCursor: 'c' });
  });

  it('removes agent markers from the child environment but keeps ssh agent variables', async () => {
    const { client, runs } = setup();
    await client.call(['x']);
    expect(runs.every((r) => r.env.CLAUDECODE === undefined && r.env.TWG_AGENT_DEFAULTS === undefined)).toBe(
      true,
    );
    expect(runs[0]?.env.HOME).toBe('/h');
    expect(runs[0]?.env.SSH_AGENT_PID).toBe('9');
  });

  it('refreshes the credentials once for a burst of parallel calls', async () => {
    const { client, runs } = setup();
    await Promise.all(Array.from({ length: 8 }, () => client.call(['x'])));
    expect(runs.filter((r) => r.args[0] === 'auth')).toHaveLength(1);
  });

  it('refreshes again after the interval and ignores a failed refresh', async () => {
    let now = 0;
    const runs: string[][] = [];
    const runner: Runner = async (_file, args) => {
      runs.push([...args]);
      if (args[0] === 'auth') throw new Error('boom');
      return ok({});
    };
    const client = createTwgClient({ runner, refreshEveryMs: 1000, now: () => now });
    await client.call(['a']);
    await client.call(['b']);
    now = 2000;
    await client.call(['c']);
    expect(runs.filter((r) => r[0] === 'auth')).toHaveLength(2);
  });

  it('runs at most four calls at once', async () => {
    let active = 0;
    let peak = 0;
    const { client } = setup(async () => {
      active++;
      peak = Math.max(peak, active);
      await new Promise((resolve) => setTimeout(resolve, 5));
      active--;
      return ok({});
    });
    await Promise.all(Array.from({ length: 12 }, () => client.call(['read'])));
    expect(peak).toBe(4);
  });

  it('runs writes to one issue one at a time, in order, while other issues proceed', async () => {
    const order: string[] = [];
    let active = 0;
    let peak = 0;
    const { client } = setup(async (args) => {
      const label = args.slice(0, 2).join('-');
      order.push(`start:${label}`);
      if (args[0] === 'one') {
        active++;
        peak = Math.max(peak, active);
      }
      await new Promise((resolve) => setTimeout(resolve, 5));
      if (args[0] === 'one') active--;
      order.push(`end:${label}`);
      return args[1] === 'fail' ? { stdout: '', stderr: 'bad', exitCode: 1 } : ok({});
    });
    const a = client.call(['one', 'first'], { writeKey: 'A-1' });
    const b = client.call(['one', 'fail'], { writeKey: 'A-1' });
    const c = client.call(['one', 'third'], { writeKey: 'A-1' });
    const other = client.call(['two', 'x'], { writeKey: 'B-2' });
    await expect(b).rejects.toBeInstanceOf(TwgError);
    await Promise.all([a, c, other]);
    expect(peak).toBe(1);
    expect(order.indexOf('end:one-first')).toBeLessThan(order.indexOf('start:one-fail'));
    expect(order.indexOf('end:one-fail')).toBeLessThan(order.indexOf('start:one-third'));
    expect(order.indexOf('start:two-x')).toBeLessThan(order.indexOf('end:one-first'));
  });

  describe('errors', () => {
    it('maps AUTH_REQUIRED to an auth error', async () => {
      const { client } = setup(() => ({
        stdout: JSON.stringify({ ok: false, error: { code: 'AUTH_REQUIRED', message: 'Sign in' } }),
        stderr: '',
        exitCode: 1,
      }));
      await expect(client.call(['x'])).rejects.toMatchObject({ kind: 'auth', message: 'Sign in' });
    });

    it('maps a 401 and a sign-in message to an auth error', async () => {
      const a = setup(() => ({
        stdout: JSON.stringify({ ok: false, error: { code: 'X', statusCode: 401, message: 'no' } }),
        stderr: '',
        exitCode: 1,
      }));
      await expect(a.client.call(['x'])).rejects.toMatchObject({ kind: 'auth' });
      const b = setup(() => ({ stdout: '', stderr: 'You are not logged in. Run twg login.', exitCode: 2 }));
      await expect(b.client.call(['x'])).rejects.toMatchObject({ kind: 'auth', details: { exitCode: 2 } });
    });

    it('maps a failed command and reads the error envelope from stderr', async () => {
      const { client } = setup(() => ({
        stdout: '',
        stderr: JSON.stringify({
          ok: false,
          error: { code: 'TWG_TOOL_EXECUTION_FAILED', message: 'Issue does not exist', statusCode: 404 },
        }),
        exitCode: 1,
      }));
      await expect(client.call(['x'])).rejects.toMatchObject({
        kind: 'command',
        message: 'Issue does not exist',
        details: { statusCode: 404 },
      });
    });

    it('reports a non-zero exit without an envelope using the first line of its output', async () => {
      const { client } = setup(() => ({ stdout: '', stderr: 'Something broke\nmore', exitCode: 3 }));
      await expect(client.call(['x'])).rejects.toMatchObject({ kind: 'command', message: 'Something broke' });
      const empty = setup(() => ({ stdout: '', stderr: '', exitCode: 4 }));
      await expect(empty.client.call(['x'])).rejects.toMatchObject({ message: 'twg exited with 4' });
    });

    it('rejects output that is not JSON', async () => {
      const { client } = setup(() => ({ stdout: 'plain text', stderr: '', exitCode: 0 }));
      await expect(client.call(['x'])).rejects.toMatchObject({ kind: 'parse' });
      const broken = setup(() => ({ stdout: '{nope', stderr: '', exitCode: 0 }));
      await expect(broken.client.call(['x'])).rejects.toMatchObject({ kind: 'parse' });
      const array = setup(() => ({ stdout: '[1]', stderr: '', exitCode: 0 }));
      await expect(array.client.call(['x'])).rejects.toMatchObject({ kind: 'parse' });
    });

    it('maps a missing program and passes timeouts and other failures through', async () => {
      const missing = createTwgClient({
        runner: async () => {
          throw Object.assign(new Error('spawn twg ENOENT'), { code: 'ENOENT' });
        },
        twgPath: () => 'twg',
      });
      await expect(missing.call(['x'])).rejects.toMatchObject({ kind: 'missingCli' });
      const timeout = createTwgClient({
        runner: async () => {
          throw new TwgError('timeout', 'slow');
        },
      });
      await expect(timeout.call(['x'])).rejects.toMatchObject({ kind: 'timeout' });
      const other = createTwgClient({
        runner: async () => {
          throw new Error('odd');
        },
      });
      await expect(other.call(['x'])).rejects.toMatchObject({ kind: 'command', message: 'odd' });
      const text = createTwgClient({
        runner: async () => {
          throw 'plain';
        },
      });
      await expect(text.call(['x'])).rejects.toMatchObject({ message: 'plain' });
    });
  });

  describe('isSignedIn', () => {
    it('is true when whoami succeeds and false when it fails', async () => {
      const yes = createTwgClient({ runner: async () => ({ stdout: '', stderr: '', exitCode: 0 }) });
      expect(await yes.isSignedIn()).toBe(true);
      const no = createTwgClient({ runner: async () => ({ stdout: '', stderr: '', exitCode: 1 }) });
      expect(await no.isSignedIn()).toBe(false);
      const odd = createTwgClient({
        runner: async () => {
          throw new Error('x');
        },
      });
      expect(await odd.isSignedIn()).toBe(false);
    });

    it('throws when twg is missing', async () => {
      const client = createTwgClient({
        runner: async () => {
          throw Object.assign(new Error('x'), { code: 'ENOENT' });
        },
      });
      await expect(client.isSignedIn()).rejects.toMatchObject({ kind: 'missingCli' });
    });
  });

  it('uses the default path and process environment', async () => {
    const runner = vi.fn<Runner>(async () => ok({}));
    await createTwgClient({ runner }).call(['x']);
    expect(runner.mock.calls.some(([file]) => file === 'twg')).toBe(true);
  });
});
