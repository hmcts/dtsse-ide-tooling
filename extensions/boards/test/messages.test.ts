import { describe, expect, it } from 'vitest';
import { isIssueKey, parseBacklogMessage, parseBoardMessage, parseTicketMessage } from '../src/core/messages';

describe('isIssueKey', () => {
  it('accepts jira keys only', () => {
    expect(isIssueKey('HDPI-123')).toBe(true);
    expect(isIssueKey('A1_B-9')).toBe(true);
    for (const bad of [
      'hdpi-1',
      'HDPI-',
      'HDPI-1; rm',
      'HDPI-1 --x',
      '-1',
      '',
      5,
      undefined,
      'A'.repeat(40) + '-1',
    ])
      expect(isIssueKey(bad)).toBe(false);
  });
});

describe('parseBoardMessage', () => {
  it('accepts well formed messages', () => {
    expect(parseBoardMessage({ type: 'ready' })).toEqual({ type: 'ready' });
    expect(parseBoardMessage({ type: 'refresh', extra: 1 })).toEqual({ type: 'refresh' });
    expect(parseBoardMessage({ type: 'openBacklog' })).toEqual({ type: 'openBacklog' });
    expect(parseBoardMessage({ type: 'selectSprint', sprintId: 5 })).toEqual({
      type: 'selectSprint',
      sprintId: 5,
    });
    expect(parseBoardMessage({ type: 'setFilters', ids: [1, 2] })).toEqual({
      type: 'setFilters',
      ids: [1, 2],
    });
    expect(parseBoardMessage({ type: 'moveCard', key: 'A-1', column: 2 })).toEqual({
      type: 'moveCard',
      key: 'A-1',
      column: 2,
    });
    expect(parseBoardMessage({ type: 'moveCard', key: 'A-1', column: 2, transitionId: '31' })).toEqual({
      type: 'moveCard',
      key: 'A-1',
      column: 2,
      transitionId: '31',
    });
    expect(parseBoardMessage({ type: 'openTicket', key: 'A-1' })).toEqual({ type: 'openTicket', key: 'A-1' });
    expect(parseBoardMessage({ type: 'openInBrowser', key: 'A-1' })).toEqual({
      type: 'openInBrowser',
      key: 'A-1',
    });
    expect(parseBoardMessage({ type: 'cancelTransition', key: 'A-1' })).toEqual({
      type: 'cancelTransition',
      key: 'A-1',
    });
    expect(
      parseBoardMessage({
        type: 'submitTransition',
        key: 'A-1',
        transitionId: '41',
        values: { r: '1', m: ['1', '2'] },
        comment: 'c',
      }),
    ).toEqual({
      type: 'submitTransition',
      key: 'A-1',
      transitionId: '41',
      values: { r: '1', m: ['1', '2'] },
      comment: 'c',
    });
  });

  it('rejects anything else', () => {
    const bad: unknown[] = [
      null,
      'ready',
      [],
      {},
      { type: 'nope' },
      { type: 'selectSprint', sprintId: '5' },
      { type: 'selectSprint', sprintId: -1 },
      { type: 'setFilters', ids: 'x' },
      { type: 'setFilters', ids: ['1'] },
      { type: 'moveCard', key: 'a-1', column: 1 },
      { type: 'moveCard', key: 'A-1', column: -1 },
      { type: 'moveCard', key: 'A-1', column: 1.5 },
      { type: 'moveCard', key: 'A-1' },
      { type: 'moveCard', key: 'A-1', column: 1, transitionId: 'x' },
      { type: 'openTicket', key: 'A-1 ; ls' },
      { type: 'submitTransition', key: 'A-1', transitionId: 'x', values: {}, comment: '' },
      { type: 'submitTransition', key: 'A-1', transitionId: '1', values: { a: 5 }, comment: '' },
      { type: 'submitTransition', key: 'A-1', transitionId: '1', values: { a: [1] }, comment: '' },
      { type: 'submitTransition', key: 'A-1', transitionId: '1', values: [], comment: '' },
      { type: 'submitTransition', key: 'A-1', transitionId: '1', values: {}, comment: 5 },
    ];
    for (const message of bad) expect(parseBoardMessage(message), JSON.stringify(message)).toBeUndefined();
  });
});

describe('parseTicketMessage', () => {
  it('accepts each message', () => {
    expect(parseTicketMessage({ type: 'ready' })).toEqual({ type: 'ready' });
    expect(parseTicketMessage({ type: 'loadHistory' })).toEqual({ type: 'loadHistory' });
    expect(parseTicketMessage({ type: 'openInBrowser' })).toEqual({ type: 'openInBrowser' });
    expect(parseTicketMessage({ type: 'refresh' })).toEqual({ type: 'refresh' });
    expect(parseTicketMessage({ type: 'selectTransition', transitionId: '11' })).toEqual({
      type: 'selectTransition',
      transitionId: '11',
    });
    expect(
      parseTicketMessage({ type: 'submitTransition', transitionId: '11', values: {}, comment: '' }),
    ).toEqual({ type: 'submitTransition', transitionId: '11', values: {}, comment: '' });
    expect(parseTicketMessage({ type: 'searchUsers', seq: 3, query: 'al' })).toEqual({
      type: 'searchUsers',
      seq: 3,
      query: 'al',
    });
    expect(parseTicketMessage({ type: 'addComment', markdown: 'hi' })).toEqual({
      type: 'addComment',
      markdown: 'hi',
    });
    expect(parseTicketMessage({ type: 'openTicket', key: 'B-2' })).toEqual({
      type: 'openTicket',
      key: 'B-2',
    });
  });

  it('accepts each kind of patch', () => {
    const patch = (p: unknown) => parseTicketMessage({ type: 'patch', patch: p });
    expect(patch({ field: 'summary', value: 'S' })).toEqual({
      type: 'patch',
      patch: { field: 'summary', value: 'S' },
    });
    expect(patch({ field: 'description', value: '' })).toBeTruthy();
    expect(patch({ field: 'assignee', value: 'none' })).toBeTruthy();
    expect(patch({ field: 'priority', value: '2-High' })).toBeTruthy();
    expect(patch({ field: 'points', value: null })).toBeTruthy();
    expect(patch({ field: 'points', value: 3 })).toBeTruthy();
    expect(patch({ field: 'labels', value: ['a', 'b'] })).toBeTruthy();
    expect(patch({ field: 'sprint', value: 'none' })).toBeTruthy();
    expect(patch({ field: 'sprint', value: 7 })).toBeTruthy();
  });

  it('rejects malformed patches and messages', () => {
    const patch = (p: unknown) => parseTicketMessage({ type: 'patch', patch: p });
    for (const bad of [
      null,
      { field: 'summary', value: '  ' },
      { field: 'summary', value: 5 },
      { field: 'summary', value: 'x'.repeat(1001) },
      { field: 'description', value: 5 },
      { field: 'assignee', value: '' },
      { field: 'priority', value: '' },
      { field: 'points', value: -1 },
      { field: 'points', value: Number.NaN },
      { field: 'points', value: '3' },
      { field: 'labels', value: ['has space'] },
      { field: 'labels', value: 'a' },
      { field: 'sprint', value: 0 },
      { field: 'sprint', value: 'later' },
      { field: 'status', value: 'x' },
    ]) {
      expect(patch(bad), JSON.stringify(bad)).toBeUndefined();
    }
    for (const bad of [
      { type: 'selectTransition', transitionId: 'abc' },
      { type: 'selectTransition' },
      { type: 'searchUsers', seq: 'x', query: 'a' },
      { type: 'searchUsers', seq: 1, query: ' ' },
      { type: 'addComment', markdown: '  ' },
      { type: 'addComment', markdown: 5 },
      { type: 'openTicket', key: 'x' },
      { type: 'submitTransition', transitionId: '1', values: { a: 1 }, comment: '' },
      { type: 'nope' },
      'x',
    ]) {
      expect(parseTicketMessage(bad), JSON.stringify(bad)).toBeUndefined();
    }
  });
});

describe('parseBacklogMessage', () => {
  it('accepts moves to a sprint or the backlog', () => {
    expect(parseBacklogMessage({ type: 'moveToSprint', key: 'A-1', sprintId: 4 })).toEqual({
      type: 'moveToSprint',
      key: 'A-1',
      sprintId: 4,
    });
    expect(parseBacklogMessage({ type: 'moveToSprint', key: 'A-1', sprintId: null })).toEqual({
      type: 'moveToSprint',
      key: 'A-1',
      sprintId: null,
    });
    expect(parseBacklogMessage({ type: 'ready' })).toEqual({ type: 'ready' });
    expect(parseBacklogMessage({ type: 'refresh' })).toEqual({ type: 'refresh' });
    expect(parseBacklogMessage({ type: 'openTicket', key: 'A-1' })).toEqual({
      type: 'openTicket',
      key: 'A-1',
    });
    expect(parseBacklogMessage({ type: 'openInBrowser', key: 'A-1' })).toEqual({
      type: 'openInBrowser',
      key: 'A-1',
    });
  });

  it('rejects the rest', () => {
    for (const bad of [
      null,
      1,
      { type: 'moveToSprint', key: 'A-1', sprintId: 'none' },
      { type: 'moveToSprint', key: 'A-1', sprintId: 0 },
      { type: 'moveToSprint', key: 'bad', sprintId: 1 },
      { type: 'moveToSprint', key: 'A-1' },
      { type: 'openTicket', key: 1 },
      { type: 'other' },
    ]) {
      expect(parseBacklogMessage(bad), JSON.stringify(bad)).toBeUndefined();
    }
  });
});
