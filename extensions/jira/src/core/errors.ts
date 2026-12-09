export type TwgErrorKind = 'auth' | 'missingCli' | 'command' | 'parse' | 'timeout';

export class TwgError extends Error {
  constructor(
    readonly kind: TwgErrorKind,
    message: string,
    readonly details: { exitCode?: number; code?: string; statusCode?: number } = {},
  ) {
    super(message);
    this.name = 'TwgError';
  }
}

export function isAuthError(error: unknown): boolean {
  return error instanceof TwgError && error.kind === 'auth';
}

export function errorText(error: unknown): string {
  return error instanceof Error ? error.message : String(error);
}
