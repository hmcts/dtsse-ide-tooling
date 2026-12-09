import * as vscode from 'vscode';
import { CLI_EXECUTABLE } from '../core/twgClient';

export interface Settings {
  cliPath: string;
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
    cliPath: config.get<string>('cliPath', '').trim() || CLI_EXECUTABLE,
    site: config.get<string>('site', '').trim(),
    boards,
    pollSeconds: Math.max(10, config.get<number>('pollSeconds', 45)),
    claudeCommand: config.get<string>('claudeCommand', 'hai').trim() || 'hai',
  };
}
