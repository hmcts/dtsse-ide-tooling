import { accessSync, constants } from 'node:fs';
import * as vscode from 'vscode';
import { startTransition } from '../core/board';
import { branchName } from '../core/branch';
import { type CardContext, parseCardContext } from '../core/cardContext';
import { buildClaudePrompt, claudeTerminalName } from '../core/claudePrompt';
import { findOnPath, splitCommand } from '../core/command';
import { errorText } from '../core/errors';
import type { IssuePatch } from '../core/jiraApi';
import { fieldArgs, formFields, needsForm, unsupportedRequired } from '../core/transitionForm';
import type { Issue, JiraUser, Transition } from '../core/types';
import type { BacklogPanels } from './backlogPanel';
import type { BoardPanels } from './boardPanel';
import { chooseRepository, createBranch } from './git';
import type { JiraService } from './service';
import { readSettings } from './settings';
import { promptRequiredFields } from './transitionPrompt';

const SEARCH_DEBOUNCE_MS = 300;

interface Dependencies {
  service: JiraService;
  boards: BoardPanels;
  backlogs: BacklogPanels;
}

function executable(candidate: string): boolean {
  try {
    accessSync(candidate, constants.X_OK);
    return true;
  } catch {
    return false;
  }
}

/** The right-click actions on a board card or backlog row. */
export class CardActions {
  constructor(private readonly deps: Dependencies) {}

  private get api() {
    return this.deps.service.api;
  }

  /** Runs an action for the card, reporting any failure as a notification. */
  private run(
    label: string,
    handler: (card: CardContext) => Promise<void>,
  ): (arg?: unknown) => Promise<void> {
    return async (arg) => {
      const card = parseCardContext(arg);
      if (!card) return;
      try {
        await handler(card);
      } catch (error) {
        this.deps.service.output.appendLine(`${label}: ${errorText(error)}`);
        void vscode.window.showErrorMessage(`${label} ${card.issueKey} failed: ${errorText(error)}`);
      }
    };
  }

  register(): vscode.Disposable[] {
    const command = (id: string, label: string, handler: (card: CardContext) => Promise<void>) =>
      vscode.commands.registerCommand(`hmctsBoards.card.${id}`, this.run(label, handler));
    return [
      command('copyKey', 'Copy', (c) => this.copy(c.issueKey)),
      command('copySummary', 'Copy', async (c) => {
        const issue = await this.read(c);
        await this.copy(`${issue.key} ${issue.summary}`);
      }),
      command('moveTo', 'Move', (c) => this.moveTo(c)),
      command('assignMe', 'Assign', (c) => this.edit(c, 'Assigning', { assignee: 'me' })),
      command('unassign', 'Unassign', (c) => this.edit(c, 'Unassigning', { assignee: 'none' })),
      command('assignTo', 'Assign', (c) => this.assignTo(c)),
      command('setPoints', 'Set points on', (c) => this.setPoints(c)),
      command('setPriority', 'Set priority on', (c) => this.setPriority(c)),
      command('addComment', 'Comment on', (c) => this.addComment(c)),
      command('createBranch', 'Create branch for', (c) => this.createBranch(c)),
      command('startWork', 'Start work on', (c) => this.startWork(c)),
      command('startWithClaude', 'Start Claude on', (c) => this.startWithClaude(c)),
    ];
  }

  private async copy(text: string): Promise<void> {
    await vscode.env.clipboard.writeText(text);
    vscode.window.setStatusBarMessage(`Copied ${text}`, 3000);
  }

  private async read(card: CardContext): Promise<Issue> {
    const pointsField = this.api.pointsFieldFor(card.boardId);
    const [issue] = await this.deps.service.guard('card', () =>
      this.api.query(`key = ${card.issueKey}`, { max: 1, pointsField }),
    );
    if (!issue) throw new Error(`${card.issueKey} was not found.`);
    return issue;
  }

  /** Re-reads the ticket and updates it in every open board and backlog. */
  private async refresh(card: CardContext): Promise<void> {
    const fresh = await this.read(card);
    this.deps.boards.applyIssue(fresh);
    this.deps.backlogs.applyIssue(fresh);
  }

  private progress<T>(title: string, task: () => Promise<T>): Thenable<T> {
    return vscode.window.withProgress({ location: vscode.ProgressLocation.Window, title }, task);
  }

  private async edit(card: CardContext, title: string, patch: IssuePatch): Promise<void> {
    await this.progress(`${title} ${card.issueKey}`, async () => {
      await this.deps.service.guard('card edit', () =>
        this.api.update(card.issueKey, patch, this.api.pointsFieldFor(card.boardId)),
      );
      await this.refresh(card);
    });
  }

  private async moveTo(card: CardContext): Promise<void> {
    const transitions = await this.deps.service.guard('transitions', () =>
      this.api.transitions(card.issueKey),
    );
    const picked = await vscode.window.showQuickPick(
      transitions.map((transition) => ({
        label: transition.toName,
        description: transition.name === transition.toName ? undefined : transition.name,
        transition,
      })),
      { title: `Move ${card.issueKey} to`, placeHolder: 'Choose the new status' },
    );
    if (picked) await this.transition(card, picked.transition);
  }

  /** From a board the move is handed to that board, so it is optimistic, asks for required fields and rolls back like a drop. */
  private async transition(card: CardContext, transition: Transition): Promise<void> {
    if (card.view === 'board' && this.deps.boards.dropViaMenu(card.boardId, card.issueKey, transition))
      return;
    const title = `${card.issueKey}: ${transition.name}`;
    let args: string[] = [];
    if (needsForm(transition)) {
      const fields = formFields(transition);
      const blocked = unsupportedRequired(fields).map((f) => f.label);
      if (blocked.length > 0) throw new Error(`${blocked.join(', ')} must be set on the site.`);
      const values = await promptRequiredFields(title, fields);
      if (!values) return;
      args = fieldArgs(fields, values);
    }
    await this.progress(`Moving ${card.issueKey}`, async () => {
      await this.deps.service.guard('transition', () =>
        this.api.transition(card.issueKey, transition.id, { fieldArgs: args }),
      );
      await this.refresh(card);
    });
  }

  private async assignTo(card: CardContext): Promise<void> {
    const user = await this.pickUser(`Assign ${card.issueKey} to`);
    if (user) await this.edit(card, 'Assigning', { assignee: user.accountId });
  }

  private pickUser(title: string): Promise<JiraUser | undefined> {
    const pick = vscode.window.createQuickPick<vscode.QuickPickItem & { user: JiraUser }>();
    pick.title = title;
    pick.placeholder = 'Type a name to search';
    return new Promise((resolve) => {
      let timer: ReturnType<typeof setTimeout> | undefined;
      let latest = 0;
      pick.onDidChangeValue((value) => {
        clearTimeout(timer);
        if (value.trim().length < 2) return;
        timer = setTimeout(async () => {
          const seq = ++latest;
          pick.busy = true;
          const users = await this.deps.service
            .guard('users', () => this.api.searchUsers(value.trim()))
            .catch(() => []);
          if (seq !== latest) return;
          pick.items = users.map((user) => ({ label: user.displayName, description: user.email, user }));
          pick.busy = false;
        }, SEARCH_DEBOUNCE_MS);
      });
      pick.onDidAccept(() => {
        resolve(pick.selectedItems[0]?.user);
        pick.hide();
      });
      pick.onDidHide(() => {
        clearTimeout(timer);
        resolve(undefined);
        pick.dispose();
      });
      pick.show();
    });
  }

  private async setPoints(card: CardContext): Promise<void> {
    const issue = await this.read(card);
    const answer = await vscode.window.showInputBox({
      title: `Story points for ${card.issueKey}`,
      prompt: 'A number, or leave empty to clear',
      value: issue.points?.toString() ?? '',
      validateInput: (value) =>
        value.trim() === '' || (!Number.isNaN(Number(value)) && Number(value) >= 0)
          ? undefined
          : 'Enter a number, or leave empty to clear',
    });
    if (answer === undefined) return;
    await this.edit(card, 'Updating', { points: answer.trim() === '' ? null : Number(answer) });
  }

  private async setPriority(card: CardContext): Promise<void> {
    const priorities = await this.deps.service.guard('priorities', () => this.api.priorities());
    const picked = await vscode.window.showQuickPick(
      priorities.map((p) => ({ label: p.name })),
      { title: `Priority for ${card.issueKey}` },
    );
    if (picked) await this.edit(card, 'Updating', { priority: picked.label });
  }

  private async addComment(card: CardContext): Promise<void> {
    const text = await vscode.window.showInputBox({
      title: `Comment on ${card.issueKey}`,
      prompt: 'Markdown',
      validateInput: (value) => (value.trim() ? undefined : 'Write a comment'),
    });
    if (!text) return;
    await this.progress(`Commenting on ${card.issueKey}`, async () => {
      await this.deps.service.guard('comment', () => this.api.addComment(card.issueKey, text));
      await this.refresh(card);
    });
    vscode.window.setStatusBarMessage(`Commented on ${card.issueKey}`, 3000);
  }

  private async createBranch(card: CardContext): Promise<void> {
    const issue = await this.read(card);
    const repository = await chooseRepository();
    if (!repository) {
      void vscode.window.showWarningMessage('No Git repository is open.');
      return;
    }
    await createBranch(repository, branchName(issue.key, issue.summary));
  }

  private async startWork(card: CardContext): Promise<void> {
    const issue = await this.read(card);
    await this.edit(card, 'Assigning', { assignee: 'me' });
    if (issue.status.category === 'indeterminate') {
      vscode.window.setStatusBarMessage(`${card.issueKey} is already in progress`, 3000);
    } else {
      const transitions = await this.deps.service.guard('transitions', () =>
        this.api.transitions(card.issueKey),
      );
      const start = startTransition(transitions);
      if (start) await this.transition(card, start);
      else void vscode.window.showInformationMessage(`${card.issueKey} has no In Progress transition.`);
    }
    await this.createBranch(card);
  }

  private async startWithClaude(card: CardContext): Promise<void> {
    const name = claudeTerminalName(card.issueKey);
    const existing = vscode.window.terminals.find((terminal) => terminal.name === name);
    if (existing) {
      existing.show();
      return;
    }
    const { command, args } = splitCommand(readSettings().claudeCommand);
    const extensions = process.platform === 'win32' ? ['', '.exe', '.cmd', '.bat'] : [''];
    const resolved = findOnPath(command, process.env.PATH, executable, extensions);
    if (!resolved) {
      void vscode.window.showErrorMessage(
        `Can't find '${command}' on PATH. Install @hmcts-cft/hai-cli (npm install -g @hmcts-cft/hai-cli), or change hmctsBoards.claudeCommand.`,
      );
      return;
    }
    const detail = await this.deps.service.guard('ticket', () =>
      this.api.issue(card.issueKey, this.api.pointsFieldFor(card.boardId)),
    );
    const repository = await chooseRepository();
    const prompt = buildClaudePrompt({
      key: detail.key,
      summary: detail.summary,
      type: detail.type.name,
      status: detail.status.name,
      descriptionMarkdown: detail.descriptionMarkdown,
    });
    const terminal = vscode.window.createTerminal({
      name,
      shellPath: resolved,
      shellArgs: [...args, prompt],
      cwd: repository?.rootUri ?? vscode.workspace.workspaceFolders?.[0]?.uri,
    });
    terminal.show();
  }
}
