import { describe, expect, it } from 'vitest';
import { BacklogModel } from '../src/core/backlog';
import type { Issue } from '../src/core/types';

const issue = (key: string): Issue => ({
  key,
  id: key,
  summary: key,
  type: { name: 'Task', subtask: false },
  status: { id: '1', name: 'Open', category: 'new' },
  labels: [],
  sprints: [],
  updated: '',
});

describe('BacklogModel', () => {
  const make = () =>
    new BacklogModel([
      { sprintId: 1, issues: [issue('A-1'), issue('A-2')] },
      { sprintId: 2, issues: [] },
      { sprintId: null, issues: [issue('A-3')] },
    ]);

  it('moves an issue between sprints and the backlog, and back', () => {
    const model = make();
    expect(model.move('A-1', 2)).toEqual({ from: 1 });
    expect(model.move('A-3', 1)).toEqual({ from: null });
    expect(model.sections.map((s) => s.issues.map((i) => i.key))).toEqual([['A-2', 'A-3'], ['A-1'], []]);
    expect(model.move('A-3', null)).toEqual({ from: 1 });
    expect(model.sectionOf('A-3')).toBe(2);
  });

  it('does nothing for an unknown issue, an unknown sprint or the same section', () => {
    const model = make();
    expect(model.move('Z-9', 1)).toBeUndefined();
    expect(model.move('A-1', 99)).toBeUndefined();
    expect(model.move('A-1', 1)).toBeUndefined();
    expect(model.sections[0]?.issues).toHaveLength(2);
  });

  it('does not change the sections it was built from', () => {
    const source = [
      { sprintId: 1, issues: [issue('A-1')] },
      { sprintId: null, issues: [] },
    ];
    new BacklogModel(source).move('A-1', null);
    expect(source[0]?.issues).toHaveLength(1);
  });
});

describe('BacklogModel.replace', () => {
  it('swaps the issue in place and reports whether it was there', () => {
    const model = new BacklogModel([{ sprintId: null, issues: [issue('A-1'), issue('A-2')] }]);
    const edited = { ...issue('A-2'), summary: 'changed' };
    expect(model.replace(edited)).toBe(true);
    expect(model.sections[0]?.issues[1]).toBe(edited);
    expect(model.replace(issue('Z-9'))).toBe(false);
  });
});
