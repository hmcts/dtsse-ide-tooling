import { basename } from 'node:path';
import * as vscode from 'vscode';
import { errorText } from '../core/errors';

interface GitRepository {
  readonly rootUri: vscode.Uri;
  fetch(options?: { remote?: string }): Promise<void>;
  getBranch(name: string): Promise<unknown>;
  createBranch(name: string, checkout: boolean, ref?: string): Promise<void>;
  checkout(treeish: string): Promise<void>;
}

interface GitApi {
  readonly repositories: GitRepository[];
  getRepository(uri: vscode.Uri): GitRepository | null;
}

const BASE_REFS = ['origin/HEAD', 'origin/master', 'origin/main'];
const BLOCKED_BY_CHANGES = ['DirtyWorkTree', 'WorktreeContainsChanges'];

async function gitApi(): Promise<GitApi | undefined> {
  const extension = vscode.extensions.getExtension<{ getAPI(version: 1): GitApi }>('vscode.git');
  if (!extension) return undefined;
  const exports = extension.isActive ? extension.exports : await extension.activate();
  return exports.getAPI(1);
}

/** The repository holding the active editor's file, else the only open repository, else the one the user picks. */
export async function chooseRepository(): Promise<GitRepository | undefined> {
  const api = await gitApi();
  if (!api || api.repositories.length === 0) return undefined;
  const file = vscode.window.activeTextEditor?.document.uri;
  const owning = file?.scheme === 'file' ? api.getRepository(file) : null;
  if (owning) return owning;
  if (api.repositories.length === 1) return api.repositories[0];
  const picked = await vscode.window.showQuickPick(
    api.repositories.map((repository) => ({
      label: basename(repository.rootUri.fsPath),
      description: repository.rootUri.fsPath,
      repository,
    })),
    { placeHolder: 'Choose the repository', matchOnDescription: true },
  );
  return picked?.repository;
}

async function exists(repository: GitRepository, ref: string): Promise<boolean> {
  try {
    await repository.getBranch(ref);
    return true;
  } catch {
    return false;
  }
}

async function baseRef(repository: GitRepository): Promise<string | undefined> {
  for (const ref of BASE_REFS) if (await exists(repository, ref)) return ref;
  return undefined;
}

/** Creates the branch from the remote default branch and checks it out, or offers to check out one that already exists. */
export async function createBranch(repository: GitRepository, name: string): Promise<boolean> {
  try {
    if (await exists(repository, name)) {
      const answer = await vscode.window.showInformationMessage(
        `${name} already exists in ${basename(repository.rootUri.fsPath)}.`,
        'Check out',
      );
      if (answer !== 'Check out') return false;
      await repository.checkout(name);
      return true;
    }
    await vscode.window.withProgress(
      { location: vscode.ProgressLocation.Window, title: `Creating ${name}` },
      async () => {
        await repository.fetch({ remote: 'origin' });
        const ref = await baseRef(repository);
        if (!ref) throw new Error('No origin/HEAD, origin/master or origin/main to branch from.');
        await repository.createBranch(name, true, ref);
      },
    );
    void vscode.window.showInformationMessage(`Checked out ${name}.`);
    return true;
  } catch (error) {
    const code = (error as { gitErrorCode?: string }).gitErrorCode;
    const blocked = code !== undefined && BLOCKED_BY_CHANGES.includes(code);
    void vscode.window.showErrorMessage(
      blocked
        ? `Cannot check out ${name}: uncommitted changes would be overwritten. Commit or stash them first.`
        : `Could not create ${name}: ${errorText(error)}`,
    );
    return false;
  }
}
