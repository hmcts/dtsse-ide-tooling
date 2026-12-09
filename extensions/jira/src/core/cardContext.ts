import { isIssueKey } from './messages';

export type CardView = 'board' | 'backlog';

export interface CardContext {
  issueKey: string;
  boardId: number;
  view: CardView;
}

/** The value of `data-vscode-context` on a card; VS Code hands the object to the command run from the context menu. */
export function cardContextJson(context: CardContext): string {
  return JSON.stringify({
    webviewSection: 'card',
    preventDefaultContextMenuItems: true,
    ...context,
  });
}

export function parseCardContext(raw: unknown): CardContext | undefined {
  if (typeof raw !== 'object' || raw === null) return undefined;
  const { issueKey, boardId, view } = raw as Record<string, unknown>;
  if (!isIssueKey(issueKey)) return undefined;
  if (typeof boardId !== 'number' || !Number.isSafeInteger(boardId)) return undefined;
  if (view !== 'board' && view !== 'backlog') return undefined;
  return { issueKey, boardId, view };
}
