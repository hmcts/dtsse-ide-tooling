import * as vscode from 'vscode';
import { errorText } from '../core/errors';
import { boardUrl, browseUrl } from '../core/format';
import { JiraApi } from '../core/jiraApi';
import { resolveSite } from '../core/site';
import { createTwgClient, type TwgClient } from '../core/twgClient';
import type { JiraUser } from '../core/types';
import { Auth } from './auth';
import { execRunner } from './runner';
import { readSettings } from './settings';

/** The twg client, the twg calls built on it and the sign-in state, shared by the tree and the webviews. */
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

  /** The site known so far, or empty before twg has answered. */
  get site(): string {
    return resolveSite(readSettings().site, this.client.site()) ?? '';
  }

  /** The site for a link, asking twg when nothing has been read yet. */
  async siteHost(): Promise<string | undefined> {
    const override = resolveSite(readSettings().site, undefined);
    if (override) return override;
    try {
      return await this.api.siteHost();
    } catch {
      return undefined;
    }
  }

  async openLink(url: Promise<string | undefined>): Promise<void> {
    const target = await url;
    if (target) await vscode.env.openExternal(vscode.Uri.parse(target));
  }

  async ticketLink(key: string): Promise<string | undefined> {
    const site = await this.siteHost();
    if (!site) {
      void vscode.window.showWarningMessage('Sign in to twg first.');
      return undefined;
    }
    return browseUrl(site, key);
  }

  async boardLink(projectKey: string | undefined, boardId: number): Promise<string | undefined> {
    const site = await this.siteHost();
    if (!site) {
      void vscode.window.showWarningMessage('Sign in to twg first.');
      return undefined;
    }
    return boardUrl(site, projectKey, boardId);
  }

  currentUser(): Promise<JiraUser | undefined> {
    this.me ??= this.api.currentUser().catch(() => {
      this.me = undefined;
      return undefined;
    });
    return this.me;
  }

  /** Runs a twg call, reporting a sign-in problem to the user and logging any failure before rethrowing it. */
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
