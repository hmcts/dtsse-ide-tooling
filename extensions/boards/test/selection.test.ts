import { describe, expect, it } from 'vitest';
import {
  dragKeys,
  MoveBatch,
  MoveQueue,
  planMultiDrop,
  pruneSelection,
  rangeSelection,
  toggleSelection,
} from '../src/core/selection';
import type { BoardConfig, Issue } from '../src/core/types';

const config: BoardConfig = {
  id: 1,
  name: 'B',
  type: 'scrum',
  filterJql: '',
  columns: [
    { name: 'To Do', statusIds: ['1'], statusNames: ['Open'] },
    { name: 'Done', statusIds: ['5'], statusNames: ['Closed'] },
  ],
};

const issue = (key: string, statusId: string): Issue => ({
  key,
  id: key,
  summary: key,
  type: { name: 'Story', subtask: false },
  status: { id: statusId, name: `S${statusId}`, category: 'new' },
  labels: [],
  sprints: [],
  updated: '2026-01-01T00:00:00.000+0000',
});

describe('selection', () => {
  it('toggles a key in and out without changing the original', () => {
    const one = new Set(['A']);
    const two = toggleSelection(one, 'B');
    expect([...two]).toEqual(['A', 'B']);
    expect([...toggleSelection(two, 'A')]).toEqual(['B']);
    expect([...one]).toEqual(['A']);
  });

  it('selects the range between the anchor and the key in either direction', () => {
    const order = ['A', 'B', 'C', 'D'];
    expect([...rangeSelection(order, 'B', 'D')]).toEqual(['B', 'C', 'D']);
    expect([...rangeSelection(order, 'C', 'A')]).toEqual(['A', 'B', 'C']);
    expect([...rangeSelection(order, 'C', 'C')]).toEqual(['C']);
  });

  it('selects just the key when the anchor is missing or elsewhere', () => {
    expect([...rangeSelection(['A', 'B'], undefined, 'B')]).toEqual(['B']);
    expect([...rangeSelection(['A', 'B'], 'Z', 'B')]).toEqual(['B']);
    expect([...rangeSelection(['A', 'B'], 'A', 'Z')]).toEqual(['Z']);
  });

  it('prunes keys that are no longer shown and keeps the same set when none go', () => {
    const selection = new Set(['A', 'B']);
    expect(pruneSelection(selection, ['A', 'B', 'C'])).toBe(selection);
    expect([...pruneSelection(selection, ['B'])]).toEqual(['B']);
    expect(pruneSelection(selection, []).size).toBe(0);
  });

  it('drags the whole selection from a selected card and only the card otherwise', () => {
    const selection = new Set(['A', 'B']);
    expect(dragKeys(selection, 'B')).toEqual(['A', 'B']);
    expect(dragKeys(selection, 'C')).toEqual(['C']);
    expect(dragKeys(selection, 'B', new Set(['A']))).toEqual(['B']);
  });
});

describe('planMultiDrop', () => {
  const issues = new Map([
    ['A', issue('A', '1')],
    ['B', issue('B', '1')],
    ['C', issue('C', '5')],
  ]);

  it('moves cards outside the column and leaves those already in it', () => {
    expect(planMultiDrop(['A', 'B', 'C'], issues, config, 1, new Set())).toEqual({
      move: ['A', 'B'],
      missing: [],
    });
  });

  it('leaves out updating cards quietly and reports unknown ones as missing', () => {
    expect(planMultiDrop(['A', 'B', 'X'], issues, config, 1, new Set(['B']))).toEqual({
      move: ['A'],
      missing: ['X'],
    });
  });

  it('orders the moves by column and then by position on screen', () => {
    const many = new Map([
      ['A', issue('A', '1')],
      ['B', issue('B', '1')],
      ['C', issue('C', '1')],
      ['D', issue('D', '1')],
    ]);
    const columnFor = (i: Issue) => (i.key === 'D' ? 0 : 1);
    const plan = planMultiDrop(['C', 'A', 'D', 'B', 'X'], many, config, 2, new Set(), columnFor, [
      'A',
      'B',
      'C',
      'D',
    ]);
    expect(plan.move).toEqual(['D', 'A', 'B', 'C']);
    expect(plan.missing).toEqual(['X']);
  });

  it('places a card by a pending move', () => {
    const plan = planMultiDrop(['A'], issues, config, 1, new Set(), () => 1);
    expect(plan.move).toEqual([]);
  });
});

describe('MoveBatch', () => {
  it('reports the failures once the last move settles', () => {
    const batch = new MoveBatch();
    batch.start(['A', 'B', 'C']);
    expect(batch.has('A')).toBe(true);
    expect(batch.settle('A', 'A cannot move.')).toBeUndefined();
    expect(batch.settle('B', undefined)).toBeUndefined();
    expect(batch.settle('C', 'C cannot move.')).toBe('2 cards did not move. A cannot move. C cannot move.');
    expect(batch.has('A')).toBe(false);
  });

  it('reports a single failure as its own message', () => {
    const batch = new MoveBatch();
    batch.start(['A', 'B']);
    batch.settle('A', undefined);
    expect(batch.settle('B', 'B cannot move.')).toBe('B cannot move.');
  });

  it('reports nothing when every move succeeds or was cancelled, or the key is not in the batch', () => {
    const batch = new MoveBatch();
    batch.start(['A', 'B']);
    expect(batch.settle('Z', 'ignored')).toBeUndefined();
    expect(batch.settle('A', undefined)).toBeUndefined();
    expect(batch.settle('B', undefined)).toBeUndefined();
  });

  it('adds a new drop to the batch in flight and keeps its failures', () => {
    const batch = new MoveBatch();
    batch.start(['A']);
    batch.settle('A', undefined);
    batch.start(['B', 'C']);
    expect(batch.start(['D'])).toBeUndefined();
    batch.settle('B', 'B failed.');
    expect(batch.has('D')).toBe(true);
    batch.settle('C', undefined);
    expect(batch.settle('D', 'D failed.')).toBe('2 cards did not move. B failed. D failed.');
  });

  it('includes notes on cards that could not start in the report', () => {
    const batch = new MoveBatch();
    expect(batch.start(['A'], ['B is still updating.'])).toBeUndefined();
    expect(batch.settle('A', 'A failed.')).toBe('2 cards did not move. B is still updating. A failed.');
  });

  it('reports the notes at once when nothing was started', () => {
    expect(new MoveBatch().start([], ['B is still updating.'])).toBe('B is still updating.');
    expect(new MoveBatch().start([])).toBeUndefined();
  });

  it('forgets an earlier batch when a new one starts', () => {
    const batch = new MoveBatch();
    batch.start(['A', 'B']);
    batch.settle('A', 'A failed.');
    batch.settle('B', undefined);
    batch.start(['C']);
    expect(batch.settle('C', undefined)).toBeUndefined();
  });
});

describe('MoveQueue', () => {
  it('hands out one move at a time, in order, as each finishes', () => {
    const queue = new MoveQueue();
    queue.add({ key: 'A', column: 1 });
    queue.add({ key: 'B', column: 1, transitionId: '7' });
    expect(queue.next()).toEqual({ key: 'A', column: 1 });
    expect(queue.next()).toBeUndefined();
    queue.finish('B');
    expect(queue.next()).toBeUndefined();
    queue.finish('A');
    expect(queue.next()).toEqual({ key: 'B', column: 1, transitionId: '7' });
    queue.finish('B');
    expect(queue.next()).toBeUndefined();
  });

  it('removes the waiting moves for keys that fail the test', () => {
    const queue = new MoveQueue();
    for (const key of ['A', 'B', 'C']) queue.add({ key, column: 0 });
    expect(queue.removeWhere((key) => key !== 'B').map((m) => m.key)).toEqual(['A', 'C']);
    expect(queue.next()?.key).toBe('B');
  });
});
