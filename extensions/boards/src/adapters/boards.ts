import * as vscode from 'vscode';
import { errorText } from '../core/errors';
import type { BoardRef } from '../core/types';
import type { JiraService } from './service';
import { readSettings } from './settings';

/** The boards listed in hmctsBoards.boards, resolved to ids and remembered between refreshes. */
export class BoardDirectory {
  private readonly resolved = new Map<string, BoardRef>();

  constructor(private readonly service: JiraService) {}

  clear(): void {
    this.resolved.clear();
  }

  async resolve(entry: string | number): Promise<BoardRef | undefined> {
    const key = String(entry);
    const held = this.resolved.get(key);
    if (held) return held;
    try {
      const board = await this.service.guard('board', () => this.service.api.board(entry));
      this.resolved.set(key, board);
      return board;
    } catch (error) {
      this.service.output.appendLine(`Board ${key}: ${errorText(error)}`);
      return undefined;
    }
  }

  async starred(): Promise<BoardRef[]> {
    const boards = await Promise.all(readSettings().boards.map((entry) => this.resolve(entry)));
    return boards.flatMap((board) => board ?? []);
  }

  async add(board: BoardRef): Promise<void> {
    const config = vscode.workspace.getConfiguration('hmctsBoards');
    const current = config.get<(string | number)[]>('boards', []);
    if (current.some((entry) => String(entry) === String(board.id))) return;
    await config.update('boards', [...current, board.id], vscode.ConfigurationTarget.Global);
    this.resolved.set(String(board.id), board);
  }

  async remove(boardId: number): Promise<void> {
    const config = vscode.workspace.getConfiguration('hmctsBoards');
    const aliases = new Set([...this.resolved].filter(([, b]) => b.id === boardId).map(([k]) => k));
    const current = config.get<(string | number)[]>('boards', []);
    await config.update(
      'boards',
      current.filter((entry) => String(entry) !== String(boardId) && !aliases.has(String(entry))),
      vscode.ConfigurationTarget.Global,
    );
  }

  async promptAdd(): Promise<BoardRef | undefined> {
    const text = await vscode.window.showInputBox({
      title: 'Add Board',
      prompt: 'Project key (such as HDPI) or part of the board name',
      validateInput: (value) => (value.trim() === '' ? 'Enter a project key or a board name' : undefined),
    });
    if (!text) return undefined;
    let boards: BoardRef[];
    try {
      boards = await this.service.guard('board search', () => this.service.api.searchBoards(text));
    } catch (error) {
      void vscode.window.showErrorMessage(`Board search failed: ${errorText(error)}`);
      return undefined;
    }
    if (boards.length === 0) {
      void vscode.window.showInformationMessage(`No boards found for "${text}".`);
      return undefined;
    }
    const picked = await vscode.window.showQuickPick(
      boards.map((board) => ({
        label: board.name,
        description: `${board.type}${board.projectKey ? `, ${board.projectKey}` : ''}`,
        detail: `Board ${board.id}`,
        board,
      })),
      { title: 'Add Board', placeHolder: 'Choose a board' },
    );
    if (!picked) return undefined;
    await this.add(picked.board);
    return picked.board;
  }
}
