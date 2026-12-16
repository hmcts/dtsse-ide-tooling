import { describe, expect, it } from 'vitest';
import {
  applyDropdownFilters,
  buildFilterOptions,
  buildLanes,
  chooseMove,
  columnCounts,
  columnForTransition,
  columnIndexOf,
  daysLeft,
  filterIssues,
  initials,
  NO_VALUE,
  OptimisticMoves,
  pickTransition,
  startTransition,
  wipState,
} from '../src/core/board';
import type { BoardConfig, Issue, Transition } from '../src/core/types';

const config: BoardConfig = {
  id: 1,
  name: 'B',
  type: 'scrum',
  filterJql: '',
  columns: [
    { name: 'To Do', statusIds: ['1', '2'], statusNames: ['Open', 'Ready'] },
    { name: 'Doing', statusIds: ['3', '4'], statusNames: ['In Progress', 'Review'], max: 2 },
    { name: 'Done', statusIds: ['5'], statusNames: ['Closed'] },
  ],
};

function issue(key: string, statusId: string, extra: Partial<Issue> = {}): Issue {
  return {
    key,
    id: key,
    summary: `Summary of ${key}`,
    type: { name: 'Story', subtask: false },
    status: { id: statusId, name: `S${statusId}`, category: 'new' },
    labels: [],
    sprints: [],
    updated: '2026-01-01T00:00:00.000+0000',
    ...extra,
  };
}

const transition = (id: string, toName: string): Transition => ({
  id,
  name: toName,
  toName,
  category: '',
  fields: [],
});

describe('columns', () => {
  it('maps a status to its column', () => {
    expect(columnIndexOf(config, '2')).toBe(0);
    expect(columnIndexOf(config, '4')).toBe(1);
    expect(columnIndexOf(config, '99')).toBe(-1);
  });

  it('counts the cards in each column, ignoring unmapped statuses', () => {
    expect(
      columnCounts(config, [issue('A-1', '1'), issue('A-2', '3'), issue('A-3', '4'), issue('A-4', '99')]),
    ).toEqual([1, 2, 0]);
    expect(columnCounts(config, [issue('A-1', '1')], () => 2)).toEqual([0, 0, 1]);
  });

  it('reports the wip state against the column maximum', () => {
    expect(wipState(5, {})).toBe('none');
    expect(wipState(1, { max: 2 })).toBe('ok');
    expect(wipState(2, { max: 2 })).toBe('at');
    expect(wipState(3, { max: 2 })).toBe('over');
  });
});

describe('swimlanes', () => {
  const epic = { key: 'E-1', summary: 'Epic one', epic: true };
  const issues = [
    issue('A-1', '1', { parent: epic, assignee: { accountId: 'u1', displayName: 'Zed Z' } }),
    issue('A-2', '3', { parent: epic }),
    issue('A-3', '5', { assignee: { accountId: 'u2', displayName: 'Amy A' } }),
    issue('A-4', '99'),
  ];

  it('puts every card in one lane without swimlanes and drops cards the board does not show', () => {
    const lanes = buildLanes(config, issues, 'none');
    expect(lanes).toHaveLength(1);
    expect(lanes[0]?.cells.map((c) => c.map((i) => i.key))).toEqual([['A-1'], ['A-2'], ['A-3']]);
  });

  it('returns one empty lane when there are no cards', () => {
    expect(buildLanes(config, [], 'none')).toEqual([{ id: 'all', label: '', cells: [[], [], []] }]);
  });

  it('groups by epic with the cards without one last', () => {
    const lanes = buildLanes(config, issues, 'epic');
    expect(lanes.map((l) => l.label)).toEqual(['E-1 Epic one', 'No epic']);
    expect(lanes[0]?.cells.map((c) => c.length)).toEqual([1, 1, 0]);
    expect(lanes[1]?.cells.map((c) => c.length)).toEqual([0, 0, 1]);
  });

  it('groups by assignee, sorted by name, with unassigned last', () => {
    const lanes = buildLanes(config, issues, 'assignee');
    expect(lanes.map((l) => l.label)).toEqual(['Amy A', 'Zed Z', 'Unassigned']);
  });

  it('uses the column a pending move chose', () => {
    const lanes = buildLanes(config, [issues[0] as Issue], 'none', () => 2);
    expect(lanes[0]?.cells.map((c) => c.length)).toEqual([0, 0, 1]);
  });
});

describe('filterIssues', () => {
  const issues = [
    issue('ABC-1', '1', { summary: 'Fix the login', assignee: { accountId: 'u', displayName: 'Robin Lee' } }),
    issue('ABC-2', '1', { labels: ['Welsh'], priority: { id: '1', name: '2-High' } }),
    issue('ABC-3', '1', { type: { name: 'Bug', subtask: false } }),
  ];

  it('matches key, summary, assignee, label, priority and type, ignoring case', () => {
    expect(filterIssues(issues, 'login').map((i) => i.key)).toEqual(['ABC-1']);
    expect(filterIssues(issues, 'abc-2').map((i) => i.key)).toEqual(['ABC-2']);
    expect(filterIssues(issues, 'ROBIN').map((i) => i.key)).toEqual(['ABC-1']);
    expect(filterIssues(issues, 'welsh').map((i) => i.key)).toEqual(['ABC-2']);
    expect(filterIssues(issues, '2-high').map((i) => i.key)).toEqual(['ABC-2']);
    expect(filterIssues(issues, 'bug').map((i) => i.key)).toEqual(['ABC-3']);
    expect(filterIssues(issues, 'nothing')).toEqual([]);
  });

  it('returns every card for blank text', () => {
    expect(filterIssues(issues, '  ')).toHaveLength(3);
  });
});

describe('dropdown filters', () => {
  const epicA = { key: 'E-2', summary: 'Alpha', epic: true };
  const epicB = { key: 'E-1', summary: 'Beta', epic: true };
  const robin = { accountId: 'u2', displayName: 'Robin Lee' };
  const alex = { accountId: 'u1', displayName: 'Alex Kay' };
  const issues = [
    issue('A-1', '1', { parent: epicA, assignee: robin }),
    issue('A-2', '1', { parent: epicA, assignee: alex, type: { name: 'Bug', subtask: false } }),
    issue('A-3', '1', { parent: epicB, type: { name: 'Bug', subtask: false } }),
    issue('A-4', '1', { assignee: robin }),
  ];
  const keys = (list: Issue[]) => list.map((i) => i.key);

  it('builds sorted, deduplicated options with none entries first', () => {
    const options = buildFilterOptions(issues);
    expect(options.epic).toEqual([
      { value: NO_VALUE, label: 'No epic' },
      { value: 'E-1', label: 'E-1 Beta' },
      { value: 'E-2', label: 'E-2 Alpha' },
    ]);
    expect(options.type.map((o) => o.value)).toEqual(['Bug', 'Story']);
    expect(options.assignee).toEqual([
      { value: NO_VALUE, label: 'Unassigned' },
      { value: 'u1', label: 'Alex Kay' },
      { value: 'u2', label: 'Robin Lee' },
    ]);
  });

  it('omits the none entries when every issue has an epic and an assignee', () => {
    const options = buildFilterOptions([issues[0] as Issue, issues[1] as Issue]);
    expect(options.epic.map((o) => o.value)).toEqual(['E-2']);
    expect(options.assignee.map((o) => o.value)).toEqual(['u1', 'u2']);
  });

  it('has no options for no issues', () => {
    expect(buildFilterOptions([])).toEqual({ epic: [], type: [], assignee: [] });
  });

  it('keeps a selected value that no issue has any more', () => {
    const options = buildFilterOptions([issues[0] as Issue], {
      epic: 'E-9',
      type: 'Task',
      assignee: NO_VALUE,
    });
    expect(options.epic.map((o) => o.value)).toContain('E-9');
    expect(options.type.map((o) => o.value)).toContain('Task');
    expect(options.assignee[0]).toEqual({ value: NO_VALUE, label: 'Unassigned' });
  });

  it('shows a selected value that is gone under the label it was picked with', () => {
    const options = buildFilterOptions(
      [],
      { epic: 'E-9', assignee: 'u9' },
      { epic: 'E-9 Gone', assignee: 'Sam Old' },
    );
    expect(options.epic).toEqual([{ value: 'E-9', label: 'E-9 Gone' }]);
    expect(options.assignee).toEqual([{ value: 'u9', label: 'Sam Old' }]);
  });

  it('treats a parent that is not an epic as no epic', () => {
    const story = { key: 'S-1', summary: 'Parent story', epic: false };
    const subtask = issue('A-5', '1', { parent: story });
    expect(buildFilterOptions([subtask]).epic).toEqual([{ value: NO_VALUE, label: 'No epic' }]);
    expect(applyDropdownFilters([subtask], { epic: NO_VALUE })).toEqual([subtask]);
    expect(applyDropdownFilters([subtask], { epic: 'S-1' })).toEqual([]);
    const lanes = buildLanes(config, [subtask], 'epic');
    expect(lanes.map((lane) => lane.label)).toEqual(['No epic']);
  });

  it('takes the epic of a sub-task from its loaded parent story', () => {
    const story = issue('S-1', '1', { parent: { key: 'E-7', summary: 'Seven', epic: true } });
    const subtask = issue('S-2', '1', { parent: { key: 'S-1', summary: 'Story', epic: false } });
    const orphan = issue('S-3', '1', { parent: { key: 'S-9', summary: 'Unloaded', epic: false } });
    const all = [story, subtask, orphan];
    expect(buildFilterOptions(all).epic.map((o) => o.value)).toEqual([NO_VALUE, 'E-7']);
    expect(applyDropdownFilters(all, { epic: 'E-7' }).map((i) => i.key)).toEqual(['S-1', 'S-2']);
    expect(applyDropdownFilters([subtask], { epic: 'E-7' }, all)).toEqual([subtask]);
    expect(applyDropdownFilters(all, { epic: NO_VALUE })).toEqual([orphan]);
    const lanes = buildLanes(config, [subtask], 'epic', undefined, all);
    expect(lanes.map((lane) => lane.id)).toEqual(['E-7']);
  });

  it('returns every issue when no filter is set', () => {
    expect(applyDropdownFilters(issues, {})).toHaveLength(4);
  });

  it('filters by epic, type and assignee, including none', () => {
    expect(keys(applyDropdownFilters(issues, { epic: 'E-2' }))).toEqual(['A-1', 'A-2']);
    expect(keys(applyDropdownFilters(issues, { epic: NO_VALUE }))).toEqual(['A-4']);
    expect(keys(applyDropdownFilters(issues, { type: 'Bug' }))).toEqual(['A-2', 'A-3']);
    expect(keys(applyDropdownFilters(issues, { assignee: NO_VALUE }))).toEqual(['A-3']);
    expect(keys(applyDropdownFilters(issues, { assignee: 'u2' }))).toEqual(['A-1', 'A-4']);
  });

  it('combines the filters with each other and with the text filter', () => {
    expect(keys(applyDropdownFilters(issues, { epic: 'E-2', type: 'Bug' }))).toEqual(['A-2']);
    expect(applyDropdownFilters(issues, { epic: 'E-1', assignee: 'u1' })).toEqual([]);
    const byText = filterIssues(issues, 'a-');
    expect(keys(applyDropdownFilters(byText, { assignee: 'u2', epic: 'E-2' }))).toEqual(['A-1']);
  });
});

describe('pickTransition', () => {
  const current = { id: '1', name: 'Open', category: 'new' };
  const transitions = [
    transition('11', 'Review'),
    transition('12', 'in progress'),
    transition('13', 'Closed'),
  ];

  it('does nothing when the card is already in the column', () => {
    expect(pickTransition(config.columns[0]!, current, transitions)).toEqual({ kind: 'same' });
  });

  it('chooses the first of the column statuses that a transition reaches, in the column order', () => {
    const choice = pickTransition(config.columns[1]!, current, transitions);
    expect(choice).toMatchObject({ kind: 'transition', transition: { id: '12' } });
    const onlyReview = pickTransition(config.columns[1]!, current, [transition('11', 'Review')]);
    expect(onlyReview).toMatchObject({ transition: { id: '11' } });
  });

  it('refuses a column that no transition reaches', () => {
    expect(pickTransition(config.columns[2]!, current, [transition('11', 'Review')])).toEqual({
      kind: 'none',
    });
    expect(pickTransition(config.columns[2]!, current, [])).toEqual({ kind: 'none' });
  });
});

describe('chooseMove', () => {
  const current = { id: '1', name: 'Open', category: 'new' };
  const transitions = [transition('11', 'Review'), transition('12', 'in progress')];

  it('falls back to the first reachable status without a chosen transition', () => {
    expect(chooseMove(config.columns[1]!, current, transitions)).toMatchObject({
      transition: { id: '12' },
    });
  });

  it('uses the chosen transition, even for a column the card is already in', () => {
    expect(chooseMove(config.columns[1]!, current, transitions, '11')).toMatchObject({
      kind: 'transition',
      transition: { id: '11' },
    });
    const sameColumn = { id: '2', name: 'in progress', category: 'indeterminate' };
    expect(chooseMove(config.columns[1]!, sameColumn, transitions, '11')).toMatchObject({
      transition: { id: '11' },
    });
  });

  it('refuses a chosen transition the issue no longer offers', () => {
    expect(chooseMove(config.columns[1]!, current, transitions, '99')).toEqual({ kind: 'none' });
  });
});

describe('OptimisticMoves', () => {
  it('moves a card at once, then settles or rolls back', () => {
    const moves = new OptimisticMoves();
    const card = issue('A-1', '1');
    expect(moves.columnFor(config, card)).toBe(0);
    moves.begin('A-1', 2);
    expect(moves.isPending('A-1')).toBe(true);
    expect(moves.columnFor(config, card)).toBe(2);
    expect([...moves.pendingKeys()]).toEqual(['A-1']);
    expect(moves.rollback('A-1')).toBe(true);
    expect(moves.columnFor(config, card)).toBe(0);
    expect(moves.rollback('A-1')).toBe(false);
    moves.begin('A-1', 1);
    moves.settle('A-1');
    expect(moves.isPending('A-1')).toBe(false);
  });

  it('holds a move whose re-read failed until a later read confirms it', () => {
    const moves = new OptimisticMoves();
    moves.holdUnconfirmed('A-1');
    expect(moves.isPending('A-1')).toBe(false);
    moves.begin('A-1', 2);
    moves.holdUnconfirmed('A-1');
    moves.confirm(['B-2']);
    expect(moves.isPending('A-1')).toBe(true);
    moves.confirm(['A-1']);
    expect(moves.isPending('A-1')).toBe(false);
    moves.begin('A-2', 1);
    moves.holdUnconfirmed('A-2');
    moves.begin('A-3', 1);
    moves.holdUnconfirmed('A-3');
    moves.rollback('A-3');
    moves.confirmAll();
    expect(moves.isPending('A-2')).toBe(false);
    moves.begin('A-4', 1);
    moves.holdUnconfirmed('A-4');
    moves.begin('A-4', 2);
    moves.confirmAll();
    expect(moves.isPending('A-4')).toBe(true);
  });

  it('keeps a pending card in its new column when a poll brings the old status back, and shows the confirmed status afterwards', () => {
    const moves = new OptimisticMoves();
    moves.begin('A-1', 2);
    expect(moves.columnFor(config, issue('A-1', '1'))).toBe(2);
    moves.settle('A-1');
    expect(moves.columnFor(config, issue('A-1', '5'))).toBe(2);
  });
});

describe('sprint helpers', () => {
  const now = new Date('2026-01-10T12:00:00Z');

  it('counts whole days left, never below zero', () => {
    expect(daysLeft('2026-01-13T12:00:00Z', now)).toBe(3);
    expect(daysLeft('2026-01-13T13:00:00Z', now)).toBe(4);
    expect(daysLeft('2025-01-01T00:00:00Z', now)).toBe(0);
    expect(daysLeft(undefined, now)).toBeUndefined();
    expect(daysLeft('garbage', now)).toBeUndefined();
  });

  it('takes initials from the first and last name', () => {
    expect(initials('Alex Morgan')).toBe('AM');
    expect(initials('alex')).toBe('A');
    expect(initials('Mary Jane van Dyke')).toBe('MD');
    expect(initials('')).toBe('');
    expect(initials(undefined)).toBe('');
  });
});

describe('transition helpers', () => {
  const transition = (id: string, toName: string, category: string): Transition => ({
    id,
    name: `Go ${toName}`,
    toName,
    category,
    fields: [],
  });
  const config = {
    columns: [
      { name: 'Open', statusIds: ['1'], statusNames: ['To Do'] },
      { name: 'Doing', statusIds: ['2', '3'], statusNames: ['In Progress', 'In Review'] },
    ],
  };

  it('places a transition in the column holding its target status, ignoring case', () => {
    expect(columnForTransition(config, transition('1', 'in review', 'In Progress'))).toBe(1);
    expect(columnForTransition(config, transition('2', 'Closed', 'Done'))).toBe(-1);
  });

  it('starts work with the first transition into an In Progress status', () => {
    const list = [
      transition('1', 'Closed', 'Done'),
      transition('2', 'In Progress', 'In Progress'),
      transition('3', 'In Review', 'In Progress'),
    ];
    expect(startTransition(list)?.id).toBe('2');
    expect(startTransition([transition('1', 'Closed', 'Done')])).toBeUndefined();
  });
});
