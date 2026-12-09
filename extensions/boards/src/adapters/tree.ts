import * as vscode from 'vscode';
import { errorText } from '../core/errors';
import { myWorkJql } from '../core/jql';
import type { BoardRef, Issue, Sprint } from '../core/types';
import type { BoardDirectory } from './boards';
import type { JiraService } from './service';

const RECENT_KEY = 'hmctsBoards.recent';
const RECENT_MAX = 15;

export type Node =
  | { kind: 'group'; id: 'mywork' | 'boards' | 'recent'; label: string }
  | { kind: 'board'; board: BoardRef; starred: boolean }
  | { kind: 'sprint'; board: BoardRef; sprint: Sprint }
  | { kind: 'backlog'; board: BoardRef }
  | { kind: 'issue'; key: string; summary: string; status?: string; boardId?: number }
  | { kind: 'message'; text: string };

export class RecentTickets {
  constructor(private readonly state: vscode.Memento) {}

  keys(): string[] {
    return this.state.get<string[]>(RECENT_KEY, []);
  }

  add(key: string): void {
    void this.state.update(RECENT_KEY, [key, ...this.keys().filter((k) => k !== key)].slice(0, RECENT_MAX));
  }

  drop(missing: readonly string[]): void {
    if (missing.length === 0) return;
    void this.state.update(
      RECENT_KEY,
      this.keys().filter((k) => !missing.includes(k)),
    );
  }
}

export class JiraTree implements vscode.TreeDataProvider<Node>, vscode.Disposable {
  private readonly changed = new vscode.EventEmitter<Node | undefined>();
  readonly onDidChangeTreeData = this.changed.event;

  constructor(
    private readonly service: JiraService,
    private readonly boards: BoardDirectory,
    private readonly recent: RecentTickets,
  ) {}

  refresh(): void {
    this.boards.clear();
    this.changed.fire(undefined);
  }

  refreshRecent(): void {
    this.changed.fire(undefined);
  }

  getTreeItem(node: Node): vscode.TreeItem {
    switch (node.kind) {
      case 'group': {
        const item = new vscode.TreeItem(node.label, vscode.TreeItemCollapsibleState.Collapsed);
        item.id = node.id;
        item.iconPath = new vscode.ThemeIcon(
          node.id === 'boards' ? 'project' : node.id === 'recent' ? 'history' : 'account',
        );
        return item;
      }
      case 'board': {
        const item = new vscode.TreeItem(
          node.board.name,
          node.board.type === 'scrum'
            ? vscode.TreeItemCollapsibleState.Collapsed
            : vscode.TreeItemCollapsibleState.None,
        );
        item.description = node.board.type;
        item.contextValue = node.starred ? 'boardStarred' : 'board';
        item.iconPath = new vscode.ThemeIcon(node.board.type === 'scrum' ? 'milestone' : 'layout');
        item.command = { command: 'hmctsBoards.openBoard', title: 'Open Board', arguments: [node] };
        return item;
      }
      case 'sprint': {
        const item = new vscode.TreeItem(node.sprint.name, vscode.TreeItemCollapsibleState.None);
        item.description = node.sprint.state;
        item.iconPath = new vscode.ThemeIcon(node.sprint.state === 'active' ? 'play' : 'circle-outline');
        item.command = { command: 'hmctsBoards.openBoard', title: 'Open Board', arguments: [node] };
        return item;
      }
      case 'backlog': {
        const item = new vscode.TreeItem('Backlog', vscode.TreeItemCollapsibleState.None);
        item.iconPath = new vscode.ThemeIcon('list-ordered');
        item.command = { command: 'hmctsBoards.openBacklog', title: 'Open Backlog', arguments: [node] };
        return item;
      }
      case 'issue': {
        const item = new vscode.TreeItem(`${node.key} ${node.summary}`, vscode.TreeItemCollapsibleState.None);
        item.description = node.status;
        item.tooltip = `${node.key}: ${node.summary}`;
        item.contextValue = 'issue';
        item.iconPath = new vscode.ThemeIcon('issues');
        item.command = { command: 'hmctsBoards.openTicket', title: 'Open Ticket', arguments: [node.key] };
        return item;
      }
      case 'message':
        return new vscode.TreeItem(node.text, vscode.TreeItemCollapsibleState.None);
    }
  }

  async getChildren(node?: Node): Promise<Node[]> {
    if (!node) {
      return [
        { kind: 'group', id: 'mywork', label: 'My work' },
        { kind: 'group', id: 'boards', label: 'Boards' },
        { kind: 'group', id: 'recent', label: 'Recent' },
      ];
    }
    try {
      if (node.kind === 'group') return await this.group(node.id);
      if (node.kind === 'board') return await this.boardChildren(node.board);
    } catch (error) {
      return [{ kind: 'message', text: errorText(error) }];
    }
    return [];
  }

  private async group(id: 'mywork' | 'boards' | 'recent'): Promise<Node[]> {
    if (id === 'mywork') {
      const issues = await this.service.guard('my work', () =>
        this.service.api.query(myWorkJql(), { max: 100 }),
      );
      return issues.length ? issues.map(issueNode) : [{ kind: 'message', text: 'Nothing assigned to you' }];
    }
    if (id === 'boards') {
      const boards = await this.boards.starred();
      return boards.length
        ? boards.map((board) => ({ kind: 'board', board, starred: true }))
        : [{ kind: 'message', text: 'Use Add Board to star a board' }];
    }
    const keys = this.recent.keys();
    if (keys.length === 0) return [{ kind: 'message', text: 'No tickets opened yet' }];
    const { issues, missing } = await this.service.guard('recent', () => this.service.api.queryKeys(keys));
    this.recent.drop(missing);
    const order = new Map(keys.map((key, index) => [key, index]));
    return issues.sort((a, b) => (order.get(a.key) ?? 0) - (order.get(b.key) ?? 0)).map(issueNode);
  }

  private async boardChildren(board: BoardRef): Promise<Node[]> {
    if (board.type !== 'scrum') return [];
    const sprints = await this.service.guard('sprints', () => this.service.api.sprints(board.id));
    return [
      ...sprints.map((sprint): Node => ({ kind: 'sprint', board, sprint })),
      { kind: 'backlog', board },
    ];
  }

  dispose(): void {
    this.changed.dispose();
  }
}

function issueNode(issue: Issue): Node {
  return { kind: 'issue', key: issue.key, summary: issue.summary, status: issue.status.name };
}
