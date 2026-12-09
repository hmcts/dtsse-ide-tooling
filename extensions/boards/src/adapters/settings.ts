import * as vscode from 'vscode';

export interface Settings {
  twgPath: string;
  site: string;
  boards: (string | number)[];
  pollSeconds: number;
  claudeCommand: string;
}

export function readSettings(): Settings {
  const config = vscode.workspace.getConfiguration('hmctsBoards');
  const boards = config
    .get<unknown[]>('boards', [])
    .filter((b): b is string | number => typeof b === 'string' || typeof b === 'number');
  return {
    twgPath: config.get<string>('twgPath', 'twg').trim() || 'twg',
    site: config.get<string>('site', 'hmcts.atlassian.net').trim() || 'hmcts.atlassian.net',
    boards,
    pollSeconds: Math.max(10, config.get<number>('pollSeconds', 45)),
    claudeCommand: config.get<string>('claudeCommand', 'hai').trim() || 'hai',
  };
}
