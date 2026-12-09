import * as vscode from 'vscode';
import { scrubAgentEnv } from '../core/env';
import { isAuthError, TwgError } from '../core/errors';
import type { TwgClient } from '../core/twgClient';
import { readSettings } from './settings';

export type AuthState = 'unknown' | 'ready' | 'signedOut' | 'noCli';

/** Whether twg can reach Jira, and the terminal that signs in. */
export class Auth implements vscode.Disposable {
  private current: AuthState = 'unknown';
  private notified = false;
  private signingIn: Promise<void> | undefined;
  private readonly changed = new vscode.EventEmitter<AuthState>();
  readonly onDidChange = this.changed.event;

  constructor(private readonly client: TwgClient) {}

  get state(): AuthState {
    return this.current;
  }

  private set(state: AuthState): void {
    if (state === this.current) return;
    this.current = state;
    void vscode.commands.executeCommand('setContext', 'hmctsJira.state', state);
    this.changed.fire(state);
  }

  async check(): Promise<AuthState> {
    try {
      this.set((await this.client.isSignedIn()) ? 'ready' : 'signedOut');
    } catch (error) {
      this.set(error instanceof TwgError && error.kind === 'missingCli' ? 'noCli' : 'signedOut');
    }
    if (this.current === 'ready') this.notified = false;
    return this.current;
  }

  /** Called with any error from a twg call; shows the sign-in prompt once when the error is about authentication. */
  handle(error: unknown): void {
    if (error instanceof TwgError && error.kind === 'missingCli') return this.set('noCli');
    if (!isAuthError(error)) return;
    this.set('signedOut');
    if (this.notified) return;
    this.notified = true;
    void vscode.window
      .showWarningMessage('You are not signed in to Jira through twg.', 'Sign In')
      .then((choice) => {
        if (choice) void this.signIn();
      });
  }

  signIn(): Promise<void> {
    this.signingIn ??= this.runSignIn().finally(() => {
      this.signingIn = undefined;
    });
    return this.signingIn;
  }

  private async runSignIn(): Promise<void> {
    const env: Record<string, string | null> = {};
    const clean = scrubAgentEnv(process.env);
    for (const name of Object.keys(process.env)) if (!(name in clean)) env[name] = null;
    const terminal = vscode.window.createTerminal({
      name: 'twg login',
      shellPath: readSettings().twgPath,
      shellArgs: ['login'],
      env,
    });
    terminal.show();
    let closed = false;
    const close = vscode.window.onDidCloseTerminal((t) => {
      if (t === terminal) closed = true;
    });
    try {
      for (let attempt = 0; attempt < 200 && !closed; attempt++) {
        await new Promise((resolve) => setTimeout(resolve, 3000));
        if ((await this.check()) === 'ready') {
          void vscode.window.showInformationMessage('Signed in to Jira.');
          return;
        }
      }
      await this.check();
    } finally {
      close.dispose();
    }
  }

  dispose(): void {
    this.changed.dispose();
  }
}
