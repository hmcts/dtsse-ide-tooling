import * as vscode from 'vscode';
import { chooseMove, columnForTransition, columnIndexOf } from '../core/board';
import { errorText } from '../core/errors';
import { browseUrl } from '../core/format';
import { boardJql } from '../core/jql';
import { type BoardToHost, type BoardView, type HostToBoard, parseBoardMessage } from '../core/messages';
import { IssueCache } from '../core/poll';
import { SyncTracker } from '../core/sync';
import {
  fieldArgs,
  formFields,
  missingRequired,
  needsForm,
  unsupportedRequired,
} from '../core/transitionForm';
import type { BoardConfig, BoardRef, Issue, QuickFilter, Sprint, Transition } from '../core/types';
import { WebviewHost } from './panel';
import type { JiraService } from './service';
import { readSettings } from './settings';

const FULL_RESYNC_EVERY = 6;
const REFRESH_AFTER_MOVE_MS = 2000;

interface Dependencies {
  context: vscode.ExtensionContext;
  service: JiraService;
  openTicket: (key: string, boardId?: number) => void;
  openBacklog: (boardId: number) => void;
}

export class BoardPanels {
  private readonly sessions = new Map<number, BoardSession>();

  constructor(private readonly deps: Dependencies) {}

  open(board: BoardRef, sprintId?: number): void {
    const existing = this.sessions.get(board.id);
    if (existing) {
      existing.reveal(sprintId);
      return;
    }
    const session = new BoardSession(this.deps, board, sprintId);
    this.sessions.set(board.id, session);
    session.onDispose(() => this.sessions.delete(board.id));
  }

  /** Starts a drop of the card into the column the transition leads to, so the move runs exactly as a drag would. */
  dropViaMenu(boardId: number, key: string, transition: Transition): boolean {
    return this.sessions.get(boardId)?.dropViaMenu(key, transition) ?? false;
  }

  applyIssue(issue: Issue): void {
    for (const session of this.sessions.values()) session.applyIssue(issue);
  }

  dispose(): void {
    for (const session of [...this.sessions.values()]) session.dispose();
  }
}

class BoardSession {
  private readonly host: WebviewHost<BoardToHost, HostToBoard>;
  private readonly cache = new IssueCache();
  private config: BoardConfig | undefined;
  private sprints: Sprint[] = [];
  private quickFilters: QuickFilter[] = [];
  private activeFilters: number[] = [];
  private sprintId: number | undefined;
  private timer: ReturnType<typeof setInterval> | undefined;
  private polls = 0;
  private polling = false;
  private readonly sync = new SyncTracker();
  private resyncNext = false;
  private refreshTimer: ReturnType<typeof setTimeout> | undefined;
  private readonly forms = new Map<string, Transition>();
  private disposed = false;

  constructor(
    private readonly deps: Dependencies,
    private readonly board: BoardRef,
    sprintId: number | undefined,
  ) {
    this.sprintId = sprintId;
    this.host = new WebviewHost<BoardToHost, HostToBoard>(deps.context, deps.service.output, {
      viewType: 'hmctsBoards.board',
      title: `Board: ${board.name}`,
      script: 'board.js',
      parse: parseBoardMessage,
      onMessage: (message) => this.handle(message),
    });
    this.host.onDidChangeVisibility((visible) => {
      if (visible) {
        this.startTimer();
        void this.poll();
      } else this.stopTimer();
    });
    this.host.onDidDispose(() => this.dispose());
  }

  reveal(sprintId: number | undefined): void {
    this.host.panel.reveal();
    if (sprintId !== undefined && sprintId !== this.sprintId) void this.selectSprint(sprintId);
  }

  dropViaMenu(key: string, transition: Transition): boolean {
    const config = this.config;
    if (!config || !this.cache.get(key)) return false;
    const column = columnForTransition(config, transition);
    if (column < 0) return false;
    this.host.panel.reveal(undefined, true);
    this.host.post({ type: 'dropCard', key, column, transitionId: transition.id });
    return true;
  }

  /** Shows a card that was changed outside the board, dropping it if it no longer belongs on the board. */
  applyIssue(fresh: Issue): void {
    const config = this.config;
    if (!config || !this.cache.get(fresh.key)) return;
    this.cache.patch([fresh]);
    if (columnIndexOf(config, fresh.status.id) >= 0)
      this.host.post({ type: 'issues', issues: [fresh], removed: [] });
    else this.host.post({ type: 'issues', issues: [], removed: [fresh.key] });
  }

  onDispose(listener: () => void): void {
    this.host.onDidDispose(listener);
  }

  private get api() {
    return this.deps.service.api;
  }

  private async handle(message: BoardToHost): Promise<void> {
    switch (message.type) {
      case 'ready':
        return this.load(true);
      case 'refresh':
        return this.load(false);
      case 'selectSprint':
        return this.selectSprint(message.sprintId);
      case 'setFilters':
        this.activeFilters = message.ids.filter((id) => this.quickFilters.some((q) => q.id === id));
        return this.loadIssues();
      case 'moveCard':
        return this.moveCard(message.key, message.column, message.transitionId);
      case 'submitTransition':
        return this.submitTransition(message.key, message.transitionId, message.values, message.comment);
      case 'cancelTransition':
        this.forms.delete(message.key);
        this.host.post({ type: 'moveResult', key: message.key, ok: false });
        return;
      case 'openTicket':
        return this.deps.openTicket(message.key, this.board.id);
      case 'openBacklog':
        return this.deps.openBacklog(this.board.id);
      case 'openInBrowser':
        void vscode.env.openExternal(vscode.Uri.parse(browseUrl(readSettings().site, message.key)));
    }
  }

  private async load(showLoading: boolean): Promise<void> {
    this.sync.next();
    if (showLoading) this.host.post({ type: 'loading', message: 'Loading the board' });
    try {
      const { service } = this.deps;
      const config = await service.guard('board', () => this.api.boardConfig(this.board.id));
      this.config = config;
      const [sprints, quickFilters] = await service.guard('board', () =>
        Promise.all([
          config.type === 'scrum' ? this.api.sprints(config.id) : Promise.resolve([]),
          this.api.quickFilters(config.id),
        ]),
      );
      this.sprints = sprints;
      this.quickFilters = quickFilters;
      this.activeFilters = this.activeFilters.filter((id) => quickFilters.some((q) => q.id === id));
      if (config.type === 'scrum' && !sprints.some((s) => s.id === this.sprintId)) {
        this.sprintId = (sprints.find((s) => s.state === 'active') ?? sprints[0])?.id;
      }
      await this.loadIssues();
      this.startTimer();
    } catch (error) {
      this.host.post({ type: 'error', message: errorText(error) });
    }
  }

  private jql(updatedWithin?: string): string {
    const config = this.config as BoardConfig;
    return boardJql(config, {
      sprintId: this.sprintId,
      quickFilters: this.quickFilters.filter((q) => this.activeFilters.includes(q.id)),
      updatedWithin,
    });
  }

  private async loadIssues(): Promise<void> {
    const config = this.config;
    if (!config) return;
    const generation = this.sync.next();
    const startedAt = Date.now();
    try {
      const issues = await this.deps.service.guard('board', () =>
        this.api.query(this.jql(), { pointsField: config.pointsField }),
      );
      if (!this.sync.isCurrent(generation)) return;
      this.sync.markSynced(startedAt);
      this.cache.replace(issues);
      this.polls = 0;
      const view: BoardView = {
        board: this.board,
        columns: config.columns,
        sprints: this.sprints,
        sprintId: this.sprintId,
        quickFilters: this.quickFilters,
        activeFilters: this.activeFilters,
        issues,
        site: readSettings().site,
        now: new Date().toISOString(),
      };
      this.host.post({ type: 'init', view });
    } catch (error) {
      if (this.sync.isCurrent(generation)) this.host.post({ type: 'error', message: errorText(error) });
    }
  }

  private async selectSprint(sprintId: number): Promise<void> {
    if (!this.sprints.some((s) => s.id === sprintId)) return;
    this.sprintId = sprintId;
    await this.loadIssues();
  }

  private startTimer(): void {
    if (this.timer || this.disposed || !this.host.visible) return;
    this.timer = setInterval(() => void this.poll(), readSettings().pollSeconds * 1000);
  }

  private stopTimer(): void {
    if (this.timer) clearInterval(this.timer);
    this.timer = undefined;
  }

  private async poll(): Promise<void> {
    const config = this.config;
    if (!config || this.polling || this.disposed || !this.host.visible || !this.sync.synced) return;
    this.polling = true;
    try {
      const generation = this.sync.generation;
      const startedAt = Date.now();
      const minutes = this.sync.windowMinutes(startedAt);
      const resync = this.resyncNext || minutes === undefined || ++this.polls % FULL_RESYNC_EVERY === 0;
      const fetched = await this.api.query(this.jql(resync ? undefined : `${minutes}m`), {
        pointsField: config.pointsField,
      });
      if (!this.sync.isCurrent(generation)) return;
      this.sync.markSynced(startedAt);
      this.resyncNext = false;
      const { changed, removed } = resync
        ? this.cache.resync(fetched)
        : { changed: this.cache.patch(fetched), removed: [] };
      if (changed.length > 0 || removed.length > 0)
        this.host.post({ type: 'issues', issues: changed, removed });
    } catch (error) {
      this.deps.service.output.appendLine(`board poll: ${errorText(error)}`);
      this.deps.service.auth.handle(error);
    } finally {
      this.polling = false;
    }
  }

  private refreshSoon(): void {
    this.resyncNext = true;
    clearTimeout(this.refreshTimer);
    this.refreshTimer = setTimeout(() => void this.poll(), REFRESH_AFTER_MOVE_MS);
  }

  private fail(key: string, message: string): void {
    this.forms.delete(key);
    this.host.post({ type: 'moveResult', key, ok: false, message });
  }

  private async moveCard(key: string, columnIndex: number, transitionId?: string): Promise<void> {
    const config = this.config;
    const issue = this.cache.get(key);
    const column = config?.columns[columnIndex];
    if (!config || !issue || !column) return this.fail(key, `${key} is not on this board.`);
    try {
      const transitions = await this.deps.service.guard('transitions', () => this.api.transitions(key));
      const choice = chooseMove(column, issue.status, transitions, transitionId);
      if (choice.kind === 'same') {
        this.host.post({ type: 'moveResult', key, ok: true, issue });
        return;
      }
      if (choice.kind === 'none')
        return this.fail(key, `${key} cannot move from ${issue.status.name} to ${column.name}.`);
      const { transition } = choice;
      if (needsForm(transition)) {
        const fields = formFields(transition);
        this.forms.set(key, transition);
        this.host.post({
          type: 'transitionForm',
          request: {
            key,
            transitionId: transition.id,
            title: `${key}: ${transition.name}`,
            fields,
            blocked: unsupportedRequired(fields).map((f) => f.label),
          },
        });
        return;
      }
      await this.runTransition(key, transition, [], '');
    } catch (error) {
      this.fail(key, errorText(error));
    }
  }

  private async submitTransition(
    key: string,
    transitionId: string,
    values: Record<string, string | string[]>,
    comment: string,
  ): Promise<void> {
    const transition = this.forms.get(key);
    if (!transition || transition.id !== transitionId)
      return this.fail(key, 'That transition is no longer open.');
    const fields = formFields(transition);
    const missing = missingRequired(fields, values);
    if (missing.length > 0) return this.fail(key, `Fill in ${missing.map((f) => f.label).join(', ')}.`);
    this.forms.delete(key);
    await this.runTransition(key, transition, fieldArgs(fields, values), comment);
  }

  private async runTransition(
    key: string,
    transition: Transition,
    args: string[],
    comment: string,
  ): Promise<void> {
    try {
      await this.deps.service.guard('transition', () =>
        this.api.transition(key, transition.id, { fieldArgs: args, commentMarkdown: comment }),
      );
    } catch (error) {
      this.fail(key, errorText(error));
      return;
    }
    await this.reportMoved(key);
  }

  /** The transition is done on the site, so a failed re-read keeps the card where it was dropped and reads again soon. */
  private async reportMoved(key: string): Promise<void> {
    let fresh: Issue | undefined;
    try {
      [fresh] = await this.api.query(`key = ${key}`, { max: 1, pointsField: this.config?.pointsField });
    } catch (error) {
      this.deps.service.output.appendLine(`board move re-read: ${errorText(error)}`);
      this.host.post({ type: 'moveResult', key, ok: true });
      this.refreshSoon();
      return;
    }
    if (fresh) this.cache.patch([fresh]);
    const config = this.config;
    const stays = fresh && config && columnIndexOf(config, fresh.status.id) >= 0;
    this.host.post({ type: 'moveResult', key, ok: true, issue: fresh });
    if (fresh && !stays) this.host.post({ type: 'issues', issues: [], removed: [key] });
  }

  dispose(): void {
    if (this.disposed) return;
    this.disposed = true;
    this.stopTimer();
    clearTimeout(this.refreshTimer);
    this.host.dispose();
  }
}
