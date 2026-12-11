import * as path from 'node:path';
import * as vscode from 'vscode';
import { VIEW_TYPE } from '../previewProvider';
import { SETTING_SECTION } from '../terminalCommand';
import { ghToken, resolveToken, type Token } from './auth';
import { BlobCache } from './blobCache';
import { applyOverrides, baseIdOf, DEFAULT_LIBRARIES, libraryId, LIBRARIES_SETTING, parseLibraries, type LibraryConfig, type RefOverride } from './config';
import { baseName, FolderMap, formatSize, searchItems, type SearchItem } from './folderMap';
import { GitHubClient, GitHubError, type FetchLike, type PullSummary, type Template } from './github';
import { IndexStore, MIN_CHECK_INTERVAL_MS, type LibraryIndex } from './indexStore';
import { branchItems, describeLibraryRef, describeRef, parseRefInput, pullNumber, pullRef, refItems, RefOverrides, type RefItem } from './refs';

export const TEMPLATES_VIEW = 'hmctsTemplatePreview.templates';
export const COMMANDS = {
  open: 'hmctsTemplatePreview.openLibraryTemplate',
  search: 'hmctsTemplatePreview.searchTemplates',
  refresh: 'hmctsTemplatePreview.refreshTemplates',
  signIn: 'hmctsTemplatePreview.signInToGitHub',
  configure: 'hmctsTemplatePreview.configureTemplateLibraries',
  switchRef: 'hmctsTemplatePreview.switchLibraryRef',
};
const STATE_CONTEXT = 'hmctsTemplatePreview.templates.state';
const GITHUB_SCOPES = ['repo'];

type State = 'noLibraries' | 'signedOut' | 'loading' | 'error' | 'empty' | 'ready';

export type Node =
  | { kind: 'library'; library: LibraryConfig }
  | { kind: 'folder'; library: LibraryConfig; folder: string }
  | { kind: 'template'; library: LibraryConfig; template: Template };

export interface ViewDependencies {
  fetch?: FetchLike;
  ghToken?: () => Promise<string | undefined>;
}

interface Listing {
  index: LibraryIndex;
  map: FolderMap;
}

class SignInNeeded extends Error {}

const isUnauthorized = (error: unknown): boolean => error instanceof GitHubError && error.kind === 'unauthorized';

/** The Templates view: lists the configured libraries' templates and opens them in the preview. */
export class TemplateLibraryView implements vscode.TreeDataProvider<Node>, vscode.Disposable {
  private readonly changed = new vscode.EventEmitter<Node | undefined>();
  readonly onDidChangeTreeData = this.changed.event;
  private readonly disposables: vscode.Disposable[] = [this.changed];
  private readonly store: IndexStore;
  private readonly blobs: BlobCache;
  private readonly overrides: RefOverrides;
  private readonly listings = new Map<string, Listing>();
  private readonly errors = new Map<string, Error>();
  private readonly failedAt = new Map<string, number>();
  /** Concurrent runs can share one failed check; each failure is shown once. */
  private readonly notified = new WeakSet<Error>();
  /** Tokens GitHub answered 401 for, which the token lookup passes over. */
  private readonly rejected = new Set<string>();
  private readonly tokenOf = new WeakMap<GitHubClient, string>();
  /** One client per token, so checks made with the same token share a run in the index store. */
  private current: GitHubClient | undefined;
  private libraries: LibraryConfig[] = [];
  private configErrors: string[] = [];
  private token: Promise<Token | undefined> | undefined;
  private signedOut = false;
  private loading: Promise<void> | undefined;
  private started = false;
  private readonly view: vscode.TreeView<Node>;

  constructor(
    context: vscode.ExtensionContext,
    private readonly output: vscode.OutputChannel,
    private readonly deps: ViewDependencies = {},
  ) {
    const storage = context.globalStorageUri.fsPath;
    this.store = new IndexStore(path.join(storage, 'library-index'));
    this.blobs = new BlobCache(storage);
    this.overrides = new RefOverrides(context.workspaceState);
    this.readConfig();
    this.view = vscode.window.createTreeView(TEMPLATES_VIEW, { treeDataProvider: this, showCollapseAll: true });
    this.disposables.push(
      this.view,
      this.view.onDidChangeVisibility((event) => {
        if (event.visible) void this.revalidate(false);
      }),
      vscode.workspace.onDidChangeConfiguration((event) => {
        if (event.affectsConfiguration(`${SETTING_SECTION}.${LIBRARIES_SETTING}`)) this.reconfigure();
      }),
      vscode.authentication.onDidChangeSessions((event) => {
        if (event.provider.id !== 'github') return;
        this.token = undefined;
        if (this.started) void this.revalidate(false, true);
      }),
      vscode.commands.registerCommand(COMMANDS.open, (node?: Node) => (node?.kind === 'template' ? this.open(node.library, node.template) : undefined)),
      vscode.commands.registerCommand(COMMANDS.search, () => this.search()),
      vscode.commands.registerCommand(COMMANDS.refresh, () => this.revalidate(true)),
      vscode.commands.registerCommand(COMMANDS.switchRef, (node?: Node) => this.switchRef(node?.library)),
      vscode.commands.registerCommand(COMMANDS.signIn, () => this.signIn()),
      vscode.commands.registerCommand(COMMANDS.configure, () =>
        vscode.commands.executeCommand('workbench.action.openSettings', `${SETTING_SECTION}.${LIBRARIES_SETTING}`),
      ),
    );
    this.updateState();
  }

  dispose(): void {
    this.disposables.forEach((d) => d.dispose());
  }

  async getChildren(node?: Node): Promise<Node[]> {
    if (!node) {
      await this.loadCached();
      if (!this.started) {
        this.started = true;
        void this.revalidate(false);
      }
      const shown = this.libraries.filter((library) => this.listings.has(library.id));
      if (shown.length === 0) return [];
      if (this.libraries.length === 1) return this.folderChildren(this.libraries[0]!, '');
      return this.libraries.map((library) => ({ kind: 'library', library }));
    }
    if (node.kind === 'library') return this.folderChildren(node.library, '');
    if (node.kind === 'folder') return this.folderChildren(node.library, node.folder);
    return [];
  }

  getTreeItem(node: Node): vscode.TreeItem {
    if (node.kind === 'library') return this.libraryItem(node.library);
    if (node.kind === 'folder') {
      const item = new vscode.TreeItem(baseName(node.folder), vscode.TreeItemCollapsibleState.Collapsed);
      item.id = `${baseIdOf(node.library)}|folder|${node.folder}`;
      item.iconPath = vscode.ThemeIcon.Folder;
      item.resourceUri = vscode.Uri.file(this.blobs.file(node.library, joinPath(node.library.path, node.folder)));
      item.contextValue = 'templateFolder';
      return item;
    }
    const { library, template } = node;
    const item = new vscode.TreeItem(baseName(template.path), vscode.TreeItemCollapsibleState.None);
    item.id = `${baseIdOf(library)}|template|${template.path}`;
    item.description = formatSize(template.size);
    item.tooltip = tooltip(library, template, this.listings.get(library.id)?.index);
    item.iconPath = vscode.ThemeIcon.File;
    item.resourceUri = vscode.Uri.file(this.blobs.file(library, template.path));
    item.contextValue = 'template';
    item.command = { command: COMMANDS.open, title: 'Preview template', arguments: [node] };
    return item;
  }

  private libraryItem(library: LibraryConfig): vscode.TreeItem {
    const listing = this.listings.get(library.id);
    const error = this.errors.get(library.id);
    const item = new vscode.TreeItem(
      library.label,
      listing ? vscode.TreeItemCollapsibleState.Collapsed : vscode.TreeItemCollapsibleState.None,
    );
    item.id = `${baseIdOf(library)}|library`;
    const ref = describeLibraryRef(library);
    const icon = pullNumber(library.ref) !== undefined ? 'git-pull-request' : 'git-branch';
    item.iconPath = new vscode.ThemeIcon(error ? 'warning' : library.override ? icon : 'repo');
    item.description = error ? error.message : listing ? `${ref} · ${listing.index.templates.length}` : 'Loading...';
    item.tooltip = `${library.owner}/${library.repo}${library.path ? `/${library.path}` : ''} @ ${ref}${
      listing ? ` (${listing.index.commit.slice(0, 7)})` : ''
    }${library.override ? `\nChosen in this workspace; configured: ${describeLibraryRef({ ref: library.configuredRef })}` : ''}${error ? `\n${error.message}` : ''}`;
    item.contextValue = 'templateLibrary';
    return item;
  }

  private folderChildren(library: LibraryConfig, folder: string): Node[] {
    const listing = this.listings.get(library.id);
    if (!listing) return [];
    const { folders, files } = listing.map.children(folder);
    return [
      ...folders.map((child): Node => ({ kind: 'folder', library, folder: child })),
      ...files.map((template): Node => ({ kind: 'template', library, template })),
    ];
  }

  private readConfig(): void {
    const parsed = parseLibraries(vscode.workspace.getConfiguration(SETTING_SECTION).get<unknown>(LIBRARIES_SETTING, DEFAULT_LIBRARIES));
    this.libraries = applyOverrides(parsed.libraries, this.overrides.all());
    this.configErrors = parsed.errors;
    for (const problem of [...parsed.errors, ...parsed.warnings]) this.output.appendLine(`${SETTING_SECTION}.${LIBRARIES_SETTING}: ${problem}`);
  }

  private isConfigured(library: LibraryConfig): boolean {
    return this.libraries.some((configured) => configured.id === library.id);
  }

  private reconfigure(): void {
    this.readConfig();
    for (const id of new Set([...this.listings.keys(), ...this.errors.keys(), ...this.failedAt.keys()])) {
      if (!this.libraries.some((library) => library.id === id)) {
        this.listings.delete(id);
        this.errors.delete(id);
        this.failedAt.delete(id);
      }
    }
    this.loading = undefined;
    this.refreshView();
    if (this.started) void this.loadCached().then(() => this.revalidate(false));
  }

  /** Reads the persisted listings, without touching the network. */
  private loadCached(): Promise<void> {
    this.loading ??= Promise.all(
      this.libraries
        .filter((library) => !this.listings.has(library.id))
        .map(async (library) => {
          try {
            const index = await this.store.load(library);
            if (index) this.setListing(library, index);
          } catch (error) {
            this.output.appendLine(`Couldn't read the cached list for ${library.label}: ${message(error)}`);
          }
        }),
    ).then(() => this.updateState());
    return this.loading;
  }

  /** Ignored for a library that has been removed from the settings since its check started. */
  private setListing(library: LibraryConfig, index: LibraryIndex): void {
    if (!this.isConfigured(library)) return;
    const current = this.listings.get(library.id);
    if (current?.index.commit === index.commit && current.index.templates === index.templates) {
      current.index = index;
      return;
    }
    this.listings.set(library.id, { index, map: new FolderMap(index.templates, library.path) });
  }

  private getToken(): Promise<Token | undefined> {
    this.token ??= resolveToken(
      {
        session: async () => (await vscode.authentication.getSession('github', GITHUB_SCOPES, { silent: true }))?.accessToken,
        gh: this.deps.ghToken ?? (() => ghToken()),
      },
      this.rejected,
    );
    return this.token;
  }

  private async client(): Promise<GitHubClient | undefined> {
    const token = await this.getToken();
    this.signedOut = !token;
    if (!token) return undefined;
    if (!this.current || this.tokenOf.get(this.current) !== token.value) {
      this.current = new GitHubClient(this.deps.fetch ?? ((url, init) => globalThis.fetch(url, init)), token.value);
      this.tokenOf.set(this.current, token.value);
    }
    return this.current;
  }

  /** Stops using a token GitHub answered 401 for, so the next lookup tries the other source. */
  private reject(client: GitHubClient): void {
    const token = this.tokenOf.get(client);
    if (token) this.rejected.add(token);
    if (this.current === client) this.current = undefined;
    this.token = undefined;
  }

  /** Runs `work` with a client; after a 401, once more with the next token available. */
  private async withClient<T>(work: (client: GitHubClient) => Promise<T>): Promise<T> {
    const client = await this.client();
    if (!client) throw new SignInNeeded();
    try {
      return await work(client);
    } catch (error) {
      if (!isUnauthorized(error)) throw error;
      this.reject(client);
      const next = await this.client();
      if (!next) throw error;
      try {
        return await work(next);
      } catch (retryError) {
        if (isUnauthorized(retryError)) this.reject(next);
        throw retryError;
      }
    }
  }

  /**
   * Rechecks every library, or just `only`. `force` skips the minimum interval. Failures raise a
   * notification when the user asked, or when there is no saved list to fall back on. Each call reads
   * the libraries configured now; checks already running for them are joined in the index store.
   */
  private async revalidate(force: boolean, sessionsChanged = false, only?: LibraryConfig[]): Promise<void> {
    const retryFailed = force || sessionsChanged;
    if (this.libraries.length === 0) {
      this.updateState();
      return;
    }
    await this.loadCached();
    const due = (only ?? this.libraries).filter(
      (library) => this.isConfigured(library) && (retryFailed || Date.now() - (this.failedAt.get(library.id) ?? 0) >= MIN_CHECK_INTERVAL_MS),
    );
    if (due.length === 0) return;
    this.updateState('loading');
    if (retryFailed && this.signedOut) this.token = undefined;
    const client = await this.client();
    if (!client) {
      this.updateState();
      if (force) void this.offerSignIn('Sign in to GitHub to list the templates.');
      return;
    }
    const unlisted = new Set(due.filter((library) => !this.listings.has(library.id)).map((library) => library.id));
    let failures = await this.check(due, client, force);

    const rejected = due.filter((library) => isUnauthorized(failures.get(library)));
    if (rejected.length > 0) {
      this.reject(client);
      const next = await this.client();
      if (next) {
        const retried = await this.check(rejected, next, force);
        for (const library of rejected) failures.delete(library);
        failures = new Map([...failures, ...retried]);
        if (rejected.some((library) => isUnauthorized(retried.get(library)))) {
          this.reject(next);
          this.signedOut = true;
        }
      }
    }

    const notify = new Map<string, { failure: Error; library: LibraryConfig }>();
    for (const [library, failure] of failures) {
      if (!this.isConfigured(library)) continue;
      this.errors.set(library.id, failure);
      this.failedAt.set(library.id, Date.now());
      if (force || unlisted.has(library.id)) notify.set(failure.message, { failure, library });
    }
    this.refreshView();
    for (const { failure, library } of notify.values()) {
      if (this.notified.has(failure)) continue;
      this.notified.add(failure);
      void this.notify(failure, library);
    }
  }

  /** Checks each library with `client`, recording the listings it gets, and returns the failures. */
  private async check(libraries: LibraryConfig[], client: GitHubClient, force: boolean): Promise<Map<LibraryConfig, Error>> {
    const failures = new Map<LibraryConfig, Error>();
    await Promise.all(
      libraries.map(async (library) => {
        try {
          const result = await this.store.revalidate(library, client, { force });
          if (!this.isConfigured(library)) return;
          this.errors.delete(library.id);
          this.failedAt.delete(library.id);
          this.setListing(library, result.index);
          if (result.changed) this.output.appendLine(`${library.label}: ${result.index.templates.length} templates at ${result.index.commit.slice(0, 7)}`);
        } catch (error) {
          const failure = error instanceof Error ? error : new Error(String(error));
          failures.set(library, failure);
          if (this.isConfigured(library)) this.output.appendLine(`${library.label}: ${failure.message}`);
        }
      }),
    );
    return failures;
  }

  private refreshView(): void {
    this.changed.fire(undefined);
    this.updateState();
  }

  private updateState(override?: State): void {
    const listed = this.libraries.flatMap((library) => this.listings.get(library.id) ?? []);
    const hasListing = listed.length > 0;
    let state: State;
    if (this.libraries.length === 0) state = 'noLibraries';
    else if (hasListing) state = listed.some((listing) => listing.index.templates.length > 0) ? 'ready' : 'empty';
    else if (this.signedOut) state = 'signedOut';
    else if (override) state = override;
    else if (this.libraries.every((library) => this.errors.has(library.id))) state = 'error';
    else state = 'loading';
    void vscode.commands.executeCommand('setContext', STATE_CONTEXT, state);

    const notes: string[] = [];
    if (this.configErrors.length > 0) notes.push(`Some template libraries are misconfigured: ${this.configErrors.join('; ')}.`);
    if (hasListing && this.signedOut) notes.push('Showing the saved list. Sign in to GitHub to check for changes.');
    if (this.libraries.length === 1 || !hasListing) {
      notes.push(...new Set(this.libraries.flatMap((library) => this.errors.get(library.id)?.message ?? [])));
    }
    this.view.message = notes.length > 0 ? notes.join(' ') : undefined;
    const [only] = this.libraries;
    this.view.description = this.libraries.length === 1 && only ? describeLibraryRef(only) + (only.override ? ' (chosen here)' : '') : undefined;
  }

  private async signIn(): Promise<void> {
    try {
      const session = await vscode.authentication.getSession('github', GITHUB_SCOPES, { createIfNone: true });
      this.rejected.delete(session.accessToken);
      this.token = Promise.resolve({ value: session.accessToken, source: 'vscode' });
      this.signedOut = false;
    } catch (error) {
      void vscode.window.showErrorMessage(`HMCTS Template Preview: GitHub sign-in failed: ${message(error)}`);
      return;
    }
    await this.revalidate(true, true);
  }

  private async offerSignIn(text: string): Promise<void> {
    if ((await vscode.window.showInformationMessage(text, 'Sign in to GitHub')) === 'Sign in to GitHub') await this.signIn();
  }

  private async notify(error: Error, library?: LibraryConfig): Promise<void> {
    const text = `HMCTS Template Preview: ${error.message}`;
    if (library?.override && error instanceof GitHubError && error.kind === 'refNotFound') {
      const back = library.configuredRef === undefined ? 'Use default branch' : 'Use configured ref';
      if ((await vscode.window.showErrorMessage(text, back)) === back) await this.chooseRef(library, undefined);
    } else if (error instanceof GitHubError && error.kind === 'sso' && error.ssoUrl) {
      if ((await vscode.window.showErrorMessage(text, 'Authorise')) === 'Authorise') await vscode.env.openExternal(vscode.Uri.parse(error.ssoUrl));
    } else if (isUnauthorized(error)) {
      if ((await vscode.window.showErrorMessage(text, 'Sign in to GitHub')) === 'Sign in to GitHub') await this.signIn();
    } else {
      void vscode.window.showErrorMessage(text);
    }
  }

  private async download(library: LibraryConfig, template: Template): Promise<Uint8Array> {
    return await vscode.window.withProgress(
      {
        location: this.view.visible ? { viewId: TEMPLATES_VIEW } : vscode.ProgressLocation.Notification,
        title: `Downloading ${baseName(template.path)}`,
      },
      () => this.withClient((client) => client.blob(library.owner, library.repo, template.sha)),
    );
  }

  /**
   * Opens the cached copy when it holds the listed blob; otherwise downloads that blob first. When the
   * library's list is older than the check interval, rechecks it alongside, and if the template has
   * changed, downloads the new version over the file the preview has open.
   */
  async open(library: LibraryConfig, template: Template): Promise<void> {
    const checkedAt = this.listings.get(library.id)?.index.checkedAt ?? 0;
    const recheck = Date.now() - checkedAt >= MIN_CHECK_INTERVAL_MS ? this.revalidate(false, false, [library]) : undefined;
    try {
      const { file } = await this.blobs.ensure(library, template, () => this.download(library, template));
      await vscode.commands.executeCommand('vscode.openWith', vscode.Uri.file(file), VIEW_TYPE);
    } catch (error) {
      if (error instanceof SignInNeeded) {
        void this.offerSignIn(`Sign in to GitHub to download ${baseName(template.path)}.`);
        return;
      }
      this.output.appendLine(`Couldn't open ${library.owner}/${library.repo}/${template.path}: ${message(error)}`);
      await this.notify(error instanceof Error ? error : new Error(String(error)));
      return;
    }
    if (recheck) void recheck.then(() => this.updateOpened(library, template));
  }

  private async updateOpened(library: LibraryConfig, opened: Template): Promise<void> {
    if (!this.isConfigured(library)) return;
    const latest = this.listings.get(library.id)?.index.templates.find((template) => template.path === opened.path);
    if (!latest || latest.sha === opened.sha) return;
    try {
      await this.blobs.ensure(library, latest, () => this.download(library, latest));
    } catch (error) {
      this.output.appendLine(`Couldn't update ${library.owner}/${library.repo}/${latest.path}: ${message(error)}`);
    }
  }

  /** Asks which library when several are listed, then which branch or pull request to show for it. */
  async switchRef(chosen?: LibraryConfig): Promise<void> {
    let library = chosen && this.libraries.find((candidate) => baseIdOf(candidate) === baseIdOf(chosen));
    if (!library) {
      if (this.libraries.length === 0) {
        const choice = await vscode.window.showInformationMessage('No template libraries are configured.', 'Configure');
        if (choice === 'Configure') await vscode.commands.executeCommand(COMMANDS.configure);
        return;
      }
      if (this.libraries.length === 1) library = this.libraries[0];
      else {
        const picked = await vscode.window.showQuickPick(
          this.libraries.map((candidate) => ({ label: candidate.label, description: describeLibraryRef(candidate), library: candidate })),
          { placeHolder: 'Choose a template library' },
        );
        library = picked?.library;
      }
    }
    if (!library) return;

    const choice = await this.pickRef(library);
    if (!choice) return;
    await this.chooseRef(library, choice.override, choice.check);
  }

  /**
   * Shows `override` for `library`, or its configured ref when undefined. A ref to switch to is looked up
   * first, so one that doesn't exist is reported and the current listing stays.
   */
  private async chooseRef(library: LibraryConfig, chosen: RefOverride | undefined, check = false): Promise<void> {
    let override = chosen;
    if (override) {
      const target = libraryId(library.owner, library.repo, override.ref, library.path);
      const holder = this.libraries.find((other) => baseIdOf(other) !== baseIdOf(library) && [other.id, baseIdOf(other)].includes(target));
      if (holder) {
        void vscode.window.showErrorMessage(`HMCTS Template Preview: ${holder.label} already shows ${describeRef(override.ref, override.title)}.`);
        return;
      }
    }
    if (override && check) {
      const { ref } = override;
      try {
        const head = await this.withClient((client) => client.commit(library.owner, library.repo, ref));
        if (head.modified && head.title) override = { ...override, title: head.title };
      } catch (error) {
        if (error instanceof SignInNeeded) {
          void this.offerSignIn('Sign in to GitHub to switch branch or pull request.');
          return;
        }
        this.output.appendLine(`Couldn't switch ${library.label} to ${ref}: ${message(error)}`);
        await this.notify(error instanceof Error ? error : new Error(String(error)));
        return;
      }
    }
    await this.overrides.set(baseIdOf(library), override, library.override ? library.configuredRef : library.ref);
    this.reconfigure();
  }

  private async pickRef(library: LibraryConfig): Promise<{ override: RefOverride | undefined; check: boolean } | undefined> {
    const pick = vscode.window.createQuickPick<PickItem>();
    pick.title = `Branch or pull request of ${library.owner}/${library.repo}`;
    pick.placeholder = 'Filter the branch or pull request to use';
    pick.matchOnDescription = true;
    let pulls: PullSummary[] | undefined;
    let pullsTruncated = false;
    let pullsError: string | undefined;
    const fill = (keepActive = false): void => {
      const kept = keepActive ? pick.activeItems[0] : undefined;
      pick.items = refItems(library, pulls, pullsError, pullsTruncated).map(toQuickPickItem);
      const same = kept && pick.items.find((item) => item.label === kept.label && item.choice?.type === kept.choice?.type);
      if (same && same !== pick.items[0]) pick.activeItems = [same];
    };
    fill();
    pick.busy = true;
    void this.withClient((client) => client.pulls(library.owner, library.repo))
      .then((found) => {
        pulls = found.items;
        pullsTruncated = found.truncated;
      })
      .catch((error) => (pullsError = error instanceof SignInNeeded ? 'sign in to GitHub first' : message(error)))
      .finally(() => {
        pick.busy = false;
        fill(true);
      });

    const selected = await new Promise<PickItem | undefined>((resolve) => {
      pick.onDidAccept(() => {
        const [item] = pick.selectedItems;
        if (!item?.choice) return;
        resolve(item);
        pick.hide();
      });
      pick.onDidHide(() => resolve(undefined));
      pick.show();
    });
    pick.dispose();
    const choice = selected?.choice;
    if (!choice) return undefined;

    switch (choice.type) {
      case 'default':
        return { override: undefined, check: false };
      case 'pull':
        return { override: { ref: pullRef(choice.number), title: choice.title }, check: true };
      case 'ref':
        return { override: { ref: choice.ref }, check: true };
      case 'input': {
        const text = await vscode.window.showInputBox({
          title: `Branch or pull request of ${library.owner}/${library.repo}`,
          prompt: 'A branch, tag, commit, #pull-request number or pull request URL',
          validateInput: (value) => {
            const result = parseRefInput(value, library);
            return result.ok ? undefined : result.message;
          },
        });
        if (text === undefined) return undefined;
        const parsed = parseRefInput(text, library);
        if (!parsed.ok) return undefined;
        const title = parsed.pull === undefined ? undefined : pulls?.find((pr) => pr.number === parsed.pull)?.title;
        return { override: { ref: parsed.ref, ...(title ? { title } : {}) }, check: true };
      }
      case 'branches': {
        let branch: PickItem | undefined;
        try {
          branch = await vscode.window.showQuickPick<PickItem>(
            this.withClient((client) => client.branches(library.owner, library.repo)).then(({ items, truncated }) => branchItems(library, items, truncated).map(toQuickPickItem)),
            { placeHolder: 'Choose a branch', matchOnDescription: true },
          );
        } catch (error) {
          void vscode.window.showErrorMessage(`HMCTS Template Preview: Couldn't list branches: ${error instanceof SignInNeeded ? 'sign in to GitHub first' : message(error)}`);
          return undefined;
        }
        return branch?.choice?.type === 'ref' ? { override: { ref: branch.choice.ref }, check: true } : undefined;
      }
    }
  }

  async search(): Promise<void> {
    if (this.libraries.length === 0) {
      const choice = await vscode.window.showInformationMessage('No template libraries are configured.', 'Configure');
      if (choice === 'Configure') await vscode.commands.executeCommand(COMMANDS.configure);
      return;
    }
    await this.loadCached();
    const pick = vscode.window.createQuickPick<SearchItem>();
    pick.placeholder = 'Search templates by name or folder';
    pick.matchOnDescription = true;
    const fill = () => {
      pick.items = searchItems(
        this.libraries.flatMap((library) => {
          const listing = this.listings.get(library.id);
          return listing ? [{ library, templates: listing.index.templates }] : [];
        }),
      );
    };
    fill();
    const pending = this.revalidate(false);
    pick.busy = true;
    void pending.finally(() => {
      fill();
      pick.busy = false;
    });
    pick.onDidAccept(() => {
      const [chosen] = pick.selectedItems;
      pick.hide();
      if (chosen) void this.open(chosen.library, chosen.template);
    });
    pick.onDidHide(() => pick.dispose());
    pick.show();
  }
}

type PickItem = Omit<RefItem, 'kind'> & vscode.QuickPickItem;

const toQuickPickItem = ({ kind, ...item }: RefItem): PickItem => ({
  ...item,
  ...(kind === undefined ? {} : { kind: vscode.QuickPickItemKind.Separator }),
});

const joinPath = (prefix: string, relative: string): string => (prefix && relative ? `${prefix}/${relative}` : prefix || relative);

function tooltip(library: LibraryConfig, template: Template, index: LibraryIndex | undefined): string {
  const ref = describeLibraryRef(library);
  const commit = index ? ` (${index.commit.slice(0, 7)})` : '';
  return `${library.owner}/${library.repo}/${template.path}\n${ref}${commit} · ${formatSize(template.size)}`;
}

function message(error: unknown): string {
  return error instanceof Error ? error.message : String(error);
}
