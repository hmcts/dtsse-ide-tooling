import * as vscode from 'vscode';
import { errorText } from '../core/errors';
import { browseUrl } from '../core/format';
import { backlogJql, sprintJql } from '../core/jql';
import {
  type BacklogToHost,
  type BacklogView,
  type HostToBacklog,
  parseBacklogMessage,
} from '../core/messages';
import type { BoardRef, Issue } from '../core/types';
import { WebviewHost } from './panel';
import type { JiraService } from './service';

interface Dependencies {
  context: vscode.ExtensionContext;
  service: JiraService;
  openTicket: (key: string, boardId?: number) => void;
}

export class BacklogPanels {
  private readonly sessions = new Map<number, BacklogSession>();

  constructor(private readonly deps: Dependencies) {}

  open(board: BoardRef): void {
    const existing = this.sessions.get(board.id);
    if (existing) return existing.host.panel.reveal();
    const session = new BacklogSession(this.deps, board);
    this.sessions.set(board.id, session);
    session.host.onDidDispose(() => this.sessions.delete(board.id));
  }

  applyIssue(issue: Issue): void {
    for (const session of this.sessions.values()) session.host.post({ type: 'issues', issues: [issue] });
  }

  dispose(): void {
    for (const session of [...this.sessions.values()]) session.host.dispose();
  }
}

class BacklogSession {
  readonly host: WebviewHost<BacklogToHost, HostToBacklog>;

  constructor(
    private readonly deps: Dependencies,
    private readonly board: BoardRef,
  ) {
    this.host = new WebviewHost<BacklogToHost, HostToBacklog>(deps.context, deps.service.output, {
      viewType: 'hmctsBoards.backlog',
      title: `Backlog: ${board.name}`,
      script: 'backlog.js',
      parse: parseBacklogMessage,
      onMessage: (message) => this.handle(message),
    });
  }

  private get api() {
    return this.deps.service.api;
  }

  private async handle(message: BacklogToHost): Promise<void> {
    switch (message.type) {
      case 'ready':
      case 'refresh':
        return this.load();
      case 'moveToSprint':
        return this.move(message.key, message.sprintId);
      case 'openTicket':
        return this.deps.openTicket(message.key, this.board.id);
      case 'openInBrowser':
        void vscode.env.openExternal(vscode.Uri.parse(browseUrl(this.deps.service.site, message.key)));
    }
  }

  private async load(): Promise<void> {
    this.host.post({ type: 'loading', message: 'Loading the backlog' });
    try {
      const { service } = this.deps;
      const config = await service.guard('backlog', () => this.api.boardConfig(this.board.id));
      if (config.type !== 'scrum') throw new Error('Only scrum boards have a backlog with sprints.');
      const sprints = await service.guard('backlog', () => this.api.sprints(config.id));
      const [backlog, ...sections] = await service.guard('backlog', () =>
        Promise.all([
          this.api.query(backlogJql(config), { pointsField: config.pointsField, max: 500 }),
          ...sprints.map((s) => this.api.query(sprintJql(config, s.id), { pointsField: config.pointsField })),
        ]),
      );
      const view: BacklogView = {
        board: this.board,
        sections: sprints.map((sprint, index) => ({ sprint, issues: sections[index] ?? [] })),
        backlog: backlog ?? [],
        site: service.site,
      };
      this.host.post({ type: 'init', view });
    } catch (error) {
      this.host.post({ type: 'error', message: errorText(error) });
    }
  }

  private async move(key: string, sprintId: number | null): Promise<void> {
    try {
      await this.deps.service.guard('move', () => this.api.update(key, { sprint: sprintId ?? 'none' }));
      this.host.post({ type: 'moveResult', key, ok: true });
    } catch (error) {
      this.host.post({ type: 'moveResult', key, ok: false, message: errorText(error) });
    }
  }
}
