import { readFileSync } from 'node:fs';
import type { CallOptions, TwgClient, TwgResult } from '../src/core/twgClient';

export function fixture<T = any>(name: string): T {
  return JSON.parse(readFileSync(new URL(`./fixtures/${name}`, import.meta.url), 'utf8')) as T;
}

type Handler = (args: readonly string[]) => TwgResult<unknown> | undefined;

/** A client that answers from a list of handlers and records every call. */
export function fakeClient(
  ...handlers: Handler[]
): TwgClient & { calls: { args: readonly string[]; options?: CallOptions }[]; reportedSite?: string } {
  const calls: { args: readonly string[]; options?: CallOptions }[] = [];
  const client = {
    calls,
    reportedSite: undefined as string | undefined,
    site: () => client.reportedSite,
    async call<T>(args: readonly string[], options?: CallOptions): Promise<TwgResult<T>> {
      calls.push({ args, options });
      for (const handler of handlers) {
        const result = handler(args);
        if (result) return result as TwgResult<T>;
      }
      throw new Error(`unexpected twg call: ${args.join(' ')}`);
    },
    async isSignedIn() {
      return true;
    },
  };
  return client;
}

export const when =
  (prefix: string, respond: (args: readonly string[]) => TwgResult<unknown>): Handler =>
  (args) =>
    args.join(' ').startsWith(prefix) ? respond(args) : undefined;

export const data = (value: unknown, pageInfo?: TwgResult<unknown>['pageInfo']): TwgResult<unknown> => ({
  data: value,
  pageInfo,
});
