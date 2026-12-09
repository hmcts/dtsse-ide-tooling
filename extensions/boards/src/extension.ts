import * as vscode from 'vscode';
import { BacklogPanels } from './adapters/backlogPanel';
import { BoardPanels } from './adapters/boardPanel';
import { BoardDirectory } from './adapters/boards';
import { CardActions } from './adapters/cardActions';
import { JiraService } from './adapters/service';
import { readSettings } from './adapters/settings';
import { TicketPanels } from './adapters/ticketPanel';
import { JiraTree, type Node, RecentTickets } from './adapters/tree';
import { parseCardContext } from './core/cardContext';
import { boardUrl, browseUrl } from './core/format';
import { isIssueKey } from './core/messages';
import type { BoardRef, Sprint } from './core/types';

export function activate(context: vscode.ExtensionContext): void {
  const output = vscode.window.createOutputChannel('HMCTS Boards');
  const service = new JiraService(output);
  const boards = new BoardDirectory(service);
  const recent = new RecentTickets(context.globalState);
  const tree = new JiraTree(service, boards, recent);

  const boardById = async (id: number): Promise<BoardRef> =>
    boards.resolve(id).then((b) => b ?? Promise.reject(new Error(`Board ${id} was not found.`)));

  const sprintsFor = async (key: string, boardId: number | undefined): Promise<Sprint[]> => {
    const candidates =
      boardId !== undefined
        ? [await boardById(boardId)]
        : (await boards.starred()).filter((b) => b.projectKey === key.split('-')[0]);
    const scrum = candidates.find((b) => b.type === 'scrum');
    return scrum ? service.api.sprints(scrum.id) : [];
  };

  const tickets = new TicketPanels({
    context,
    service,
    remember: (key) => {
      recent.add(key);
      tree.refreshRecent();
    },
    sprintsFor,
  });
  const openTicket = (key: string, boardId?: number) => tickets.open(key, boardId);
  const backlogs = new BacklogPanels({ context, service, openTicket });
  const openBacklog = (boardId: number) => void boardById(boardId).then((b) => backlogs.open(b));
  const boardPanels = new BoardPanels({ context, service, openTicket, openBacklog });

  const cardActions = new CardActions({ service, boards: boardPanels, backlogs });

  const nodeBoard = (node: Node | undefined): BoardRef | undefined =>
    node && (node.kind === 'board' || node.kind === 'sprint' || node.kind === 'backlog')
      ? node.board
      : undefined;

  const pickBoard = async (): Promise<BoardRef | undefined> => {
    const starred = await boards.starred();
    if (starred.length === 0) return boards.promptAdd();
    const picked = await vscode.window.showQuickPick(
      starred.map((b) => ({ label: b.name, description: b.type, board: b })),
      { placeHolder: 'Choose a board' },
    );
    return picked?.board;
  };

  const openUrl = (url: string) => vscode.env.openExternal(vscode.Uri.parse(url));
  const urlOf = (arg: unknown): string | undefined => {
    const card = parseCardContext(arg);
    if (card) return browseUrl(readSettings().site, card.issueKey);
    const node = arg as Node | undefined;
    if (node?.kind === 'issue') return browseUrl(readSettings().site, node.key);
    const board = nodeBoard(node);
    return board ? boardUrl(readSettings().site, board.projectKey, board.id) : undefined;
  };

  const view = vscode.window.createTreeView('hmctsBoards.tree', { treeDataProvider: tree });

  context.subscriptions.push(
    output,
    service,
    tree,
    view,
    { dispose: () => boardPanels.dispose() },
    { dispose: () => tickets.dispose() },
    { dispose: () => backlogs.dispose() },
    service.auth.onDidChange((state) => {
      if (state === 'ready') tree.refresh();
    }),
    vscode.workspace.onDidChangeConfiguration((event) => {
      if (event.affectsConfiguration('hmctsBoards')) tree.refresh();
    }),
    vscode.commands.registerCommand('hmctsBoards.refresh', async () => {
      await service.auth.check();
      tree.refresh();
    }),
    vscode.commands.registerCommand('hmctsBoards.signIn', () => service.auth.signIn()),
    vscode.commands.registerCommand('hmctsBoards.addBoard', async () => {
      const board = await boards.promptAdd();
      if (board) tree.refresh();
    }),
    vscode.commands.registerCommand('hmctsBoards.removeBoard', async (node?: Node) => {
      const board = nodeBoard(node);
      if (board) await boards.remove(board.id);
    }),
    vscode.commands.registerCommand('hmctsBoards.openBoard', async (node?: Node) => {
      const board = nodeBoard(node) ?? (await pickBoard());
      if (board) boardPanels.open(board, node?.kind === 'sprint' ? node.sprint.id : undefined);
    }),
    vscode.commands.registerCommand('hmctsBoards.openBacklog', async (node?: Node) => {
      const board = nodeBoard(node) ?? (await pickBoard());
      if (board) backlogs.open(board);
    }),
    vscode.commands.registerCommand('hmctsBoards.openTicket', async (arg?: unknown) => {
      const card = typeof arg === 'string' ? undefined : parseCardContext(arg);
      const key =
        typeof arg === 'string'
          ? arg
          : (card?.issueKey ??
            (await vscode.window.showInputBox({
              title: 'Open Ticket',
              prompt: 'Ticket key, such as HDPI-1234',
              validateInput: (value) =>
                isIssueKey(value.trim().toUpperCase()) ? undefined : 'Enter a key such as HDPI-1234',
            })));
      const normalised = key?.trim().toUpperCase();
      if (normalised && isIssueKey(normalised)) openTicket(normalised, card?.boardId);
    }),
    vscode.commands.registerCommand('hmctsBoards.openInBrowser', (arg?: unknown) => {
      const url = urlOf(arg);
      if (url) void openUrl(url);
    }),
    ...cardActions.register(),
    vscode.commands.registerCommand('hmctsBoards.copyLink', async (arg?: unknown) => {
      const url = urlOf(arg);
      if (url) await vscode.env.clipboard.writeText(url);
    }),
  );

  void service.auth.check();
}
