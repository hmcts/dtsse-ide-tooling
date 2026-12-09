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

/** the site saying the issue does not exist or cannot be seen, as opposed to a transient or unrelated failure. */
export function isMissingIssueError(error: unknown): boolean {
  if (!(error instanceof TwgError) || error.kind !== 'command') return false;
  return (
    error.details.statusCode === 404 ||
    /does not exist|do not have permission|no permission/i.test(error.message)
  );
}

export function errorText(error: unknown): string {
  return error instanceof Error ? error.message : String(error);
}
