import { describe, expect, it } from 'vitest';
import { allOf, backlogJql, boardJql, myWorkJql, quoteJql, sprintJql, stripOrderBy } from '../src/core/jql';
import type { BoardConfig } from '../src/core/types';

const scrum: BoardConfig = {
  id: 1,
  name: 'S',
  type: 'scrum',
  filterJql: 'project = X',
  columns: [
    { name: 'A', statusIds: ['1', '2'], statusNames: [] },
    { name: 'B', statusIds: ['3'], statusNames: [] },
  ],
};
const kanban: BoardConfig = { ...scrum, type: 'kanban' };

describe('jql', () => {
  it('strips a trailing order by', () => {
    expect(stripOrderBy('project = X ORDER BY Rank ASC')).toBe('project = X');
    expect(stripOrderBy('project = X order  by updated')).toBe('project = X');
    expect(stripOrderBy('summary ~ "order by x"')).toBe('summary ~ "order by x"');
    expect(stripOrderBy('summary ~ "a order by x"')).toBe('summary ~ "a order by x"');
    expect(stripOrderBy('a in (1) order by Rank')).toBe('a in (1)');
    expect(stripOrderBy('  project = X  \n ORDER\tBY\tRank  ')).toBe('project = X');
    expect(stripOrderBy('project = X order by')).toBe('project = X order by');
    expect(stripOrderBy('reorder by x order  by')).toBe('reorder by x order  by');
    expect(stripOrderBy('x = 1 ORDER BY a, order by b')).toBe('x = 1');
    expect(stripOrderBy('order by x')).toBe('');
    expect(stripOrderBy('ORDER BY Rank ASC')).toBe('');
    expect(stripOrderBy('project = X ORDER BY "Story Points" DESC')).toBe('project = X');
    expect(stripOrderBy("project = X ORDER BY 'Story Points' DESC, Rank")).toBe('project = X');
    expect(stripOrderBy('(a = 1)order by Rank')).toBe('(a = 1)');
    expect(stripOrderBy('summary ~ "say \\"order by x\\"" order by Rank')).toBe(
      'summary ~ "say \\"order by x\\""',
    );
    expect(stripOrderBy("summary ~ 'order by' ORDER BY Rank")).toBe("summary ~ 'order by'");
    expect(stripOrderBy('x = 1')).toBe('x = 1');
    expect(stripOrderBy(`${' order'.repeat(20_000)} x`).length).toBeGreaterThan(0);
  });

  it('combines clauses with and, skipping blanks', () => {
    expect(allOf(['a = 1 ORDER BY Rank', undefined, '', ' ', 'b = 2 OR c = 3'])).toBe(
      '(a = 1) AND (b = 2 OR c = 3)',
    );
    expect(allOf([])).toBe('');
  });

  it('quotes text', () => {
    expect(quoteJql('a "b" \\c')).toBe('"a \\"b\\" \\\\c"');
  });

  it('builds the jql for a sprint with quick filters and the poll window', () => {
    const jql = boardJql(scrum, {
      sprintId: 9,
      quickFilters: [{ id: 1, name: 'Mine', jql: 'assignee = currentUser()' }],
      updatedWithin: '2m',
    });
    expect(jql).toBe(
      '(project = X) AND (assignee = currentUser()) AND (sprint = 9) AND (updated >= -2m) ORDER BY Rank ASC',
    );
  });

  it('builds the jql for a scrum board without a chosen sprint and a kanban board limited to its columns', () => {
    expect(boardJql(scrum)).toBe('(project = X) ORDER BY Rank ASC');
    expect(boardJql(kanban, { sprintId: 9 })).toBe(
      '(project = X) AND (status in (1, 2, 3)) AND (statusCategory != Done OR updated >= -14d) ORDER BY Rank ASC',
    );
    expect(boardJql({ ...kanban, columns: [] })).toBe(
      '(project = X) AND (statusCategory != Done OR updated >= -14d) ORDER BY Rank ASC',
    );
  });

  it('builds the sprint, backlog and my work queries', () => {
    expect(sprintJql(scrum, 4)).toBe('(project = X) AND (sprint = 4) ORDER BY Rank ASC');
    expect(backlogJql(scrum)).toBe(
      '(project = X) AND (sprint is EMPTY OR (sprint not in openSprints() AND sprint not in futureSprints())) AND (statusCategory != Done) ORDER BY Rank ASC',
    );
    expect(myWorkJql()).toBe('assignee = currentUser() AND statusCategory != Done ORDER BY updated DESC');
  });
});
