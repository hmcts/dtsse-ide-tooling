import * as vscode from 'vscode';
import { errorText } from '../core/errors';
import { JiraApi } from '../core/jiraApi';
import { createTwgClient, type TwgClient } from '../core/twgClient';
import type { JiraUser } from '../core/types';
import { Auth } from './auth';
import { execRunner } from './runner';
import { readSettings } from './settings';

/** The twg client, the the site calls built on it and the sign-in state, shared by the tree and the webviews. */
export class JiraService implements vscode.Disposable {
  readonly client: TwgClient;
  readonly api: JiraApi;
  readonly auth: Auth;
  private me: Promise<JiraUser | undefined> | undefined;

  constructor(readonly output: vscode.OutputChannel) {
    this.client = createTwgClient({ runner: execRunner, twgPath: () => readSettings().twgPath });
    this.api = new JiraApi(this.client);
    this.auth = new Auth(this.client);
  }

  get site(): string {
    return readSettings().site;
  }

  currentUser(): Promise<JiraUser | undefined> {
    this.me ??= this.api.currentUser().catch(() => {
      this.me = undefined;
      return undefined;
    });
    return this.me;
  }

  /** Runs a the site call, reporting a sign-in problem to the user and logging any failure before rethrowing it. */
  async guard<T>(label: string, task: () => Promise<T>): Promise<T> {
    try {
      return await task();
    } catch (error) {
      this.output.appendLine(`${label}: ${errorText(error)}`);
      this.auth.handle(error);
      throw error;
    }
  }

  dispose(): void {
    this.auth.dispose();
  }
}
