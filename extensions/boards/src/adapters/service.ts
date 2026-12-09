import * as vscode from 'vscode';
import { errorText, isAuthError } from '../core/errors';
import { boardUrl, browseUrl } from '../core/format';
import { JiraApi } from '../core/jiraApi';
import { normaliseSite, resolveSite } from '../core/site';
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

  /** The site for a link, asking twg when nothing has been read yet. */
  async siteHost(): Promise<string | undefined> {
    const known = resolveSite(readSettings().site, this.client.site());
    if (known) return known;
    return normaliseSite(await this.guard('site', () => this.api.siteHost()));
  }

  async openLink(url: Promise<string | undefined>): Promise<void> {
    try {
      const target = await url;
      if (target) await vscode.env.openExternal(vscode.Uri.parse(target));
    } catch (error) {
      void vscode.window.showErrorMessage(`Could not open the link: ${errorText(error)}`);
    }
  }

  ticketLink(key: string): Promise<string | undefined> {
    return this.link((site) => browseUrl(site, key));
  }

  boardLink(projectKey: string | undefined, boardId: number): Promise<string | undefined> {
    return this.link((site) => boardUrl(site, projectKey, boardId));
  }

  private async link(build: (site: string) => string): Promise<string | undefined> {
    let site: string | undefined;
    try {
      site = await this.siteHost();
    } catch (error) {
      if (!isAuthError(error))
        void vscode.window.showErrorMessage(`Could not read the site: ${errorText(error)}`);
      return undefined;
    }
    if (!site) void vscode.window.showWarningMessage('Sign in to twg first.');
    return site ? build(site) : undefined;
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
