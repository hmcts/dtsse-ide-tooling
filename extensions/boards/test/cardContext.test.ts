import { describe, expect, it } from 'vitest';
import { cardContextJson, parseCardContext } from '../src/core/cardContext';

describe('cardContext', () => {
  it('builds the context VS Code matches menus against and the command can read back', () => {
    const json = JSON.parse(cardContextJson({ issueKey: 'A-1', boardId: 7, view: 'board' }));
    expect(json).toMatchObject({ webviewSection: 'card', preventDefaultContextMenuItems: true });
    expect(parseCardContext(json)).toEqual({ issueKey: 'A-1', boardId: 7, view: 'board' });
  });

  it('rejects anything else', () => {
    for (const bad of [
      undefined,
      null,
      'A-1',
      {},
      { issueKey: 'a-1', boardId: 7, view: 'board' },
      { issueKey: 'A-1', boardId: '7', view: 'board' },
      { issueKey: 'A-1', boardId: 7, view: 'ticket' },
    ])
      expect(parseCardContext(bad)).toBeUndefined();
  });
});
