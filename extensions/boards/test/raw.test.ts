import { describe, expect, it } from 'vitest';
import { errorText, isAuthError, TwgError } from '../src/core/errors';
import {
  toHistory,
  toIssue,
  toIssueDetail,
  toIssues,
  toSprint,
  toTransitions,
  toUser,
} from '../src/core/raw';
import { fixture } from './helpers';

describe('toIssue', () => {
  it('reads the flattened shape of workitem query', () => {
    const issue = toIssue(fixture('workitem-query.json').data.issues[2]);
    expect(issue).toMatchObject({
      key: 'HDPI-10394',
      status: { name: 'In QA', category: 'indeterminate' },
      labels: expect.any(Array),
    });
  });

  it('reads the agile shape with fields, epic parents and story points', () => {
    const [issue] = toIssues(fixture('sprint-workitems.json').data.issues);
    expect(issue).toMatchObject({
      key: 'VIBE-146',
      points: 5,
      type: { name: 'Story', subtask: false },
      priority: { name: '2-High' },
    });
    expect(issue?.parent).toEqual({ key: 'VIBE-145', summary: expect.any(String), type: 'Epic', epic: true });
  });

  it('uses another points field when told to', () => {
    expect(toIssue({ key: 'A-1', customfield_9: 8, customfield_10034: 1 }, 'customfield_9')?.points).toBe(8);
  });

  it('fills in defaults for sparse issues and skips non-issues', () => {
    expect(toIssue({ key: 'A-1' })).toEqual({
      key: 'A-1',
      id: 'A-1',
      summary: '',
      type: { name: 'Task', subtask: false },
      status: { id: '', name: 'Unknown', category: 'indeterminate' },
      priority: undefined,
      assignee: undefined,
      points: undefined,
      labels: [],
      parent: undefined,
      sprints: [],
      updated: '',
    });
    expect(toIssue(null)).toBeUndefined();
    expect(toIssue({ summary: 'no key' })).toBeUndefined();
    expect(toIssues('nope')).toEqual([]);
    expect(toIssue({ key: 'A-1', parent: {} })?.parent).toBeUndefined();
    expect(toIssue({ key: 'A-1', parent: { key: 'A-0' } })?.parent).toEqual({
      key: 'A-0',
      summary: 'A-0',
      type: undefined,
      epic: false,
    });
    expect(toIssue({ key: 'A-1', customfield_10020: [{ name: 'no id' }, 'x', { id: 3 }] })?.sprints).toEqual([
      { id: 3, name: '3', state: 'unknown' },
    ]);
    expect(toIssue({ key: 'A-1', priority: { id: '1' } })?.priority).toBeUndefined();
  });
});

describe('toIssueDetail', () => {
  it('reads links, subtasks, the reporter and comments under the comment block', () => {
    const detail = toIssueDetail({
      key: 'A-1',
      description: { type: 'doc', content: [{ type: 'paragraph', content: [{ type: 'text', text: 'Hi' }] }] },
      reporter: { accountId: 'r', displayName: 'Rep' },
      issuelinks: [
        {
          type: { name: 'Blocks', outward: 'blocks', inward: 'is blocked by' },
          outwardIssue: { key: 'A-2', fields: { summary: 'Two', status: { name: 'Open' } } },
        },
        { type: { name: 'Blocks', outward: 'blocks', inward: 'is blocked by' }, inwardIssue: { key: 'A-3' } },
        { type: {}, inwardIssue: { key: 'A-4' } },
        { type: {} },
        'x',
      ],
      subtasks: [
        { key: 'A-5', fields: { summary: 'Sub', status: { name: 'Done' } } },
        { key: 'A-6' },
        {},
        'x',
      ],
      comment: {
        comments: [
          {
            id: '1',
            author: { accountId: 'a', displayName: 'A' },
            body: { type: 'doc', content: [] },
            created: 'c',
            updated: 'u',
          },
          { id: '2' },
          {},
        ],
      },
    });
    expect(detail?.descriptionHtml).toBe('<p>Hi</p>');
    expect(detail?.descriptionMarkdown).toBe('Hi');
    expect(detail?.descriptionEditable).toBe(true);
    expect(detail?.reporter?.displayName).toBe('Rep');
    expect(detail?.links.map((l) => [l.direction, l.key, l.summary, l.status])).toEqual([
      ['blocks', 'A-2', 'Two', 'Open'],
      ['is blocked by', 'A-3', '', ''],
      ['relates to', 'A-4', '', ''],
    ]);
    expect(detail?.subtasks).toEqual([
      { key: 'A-5', summary: 'Sub', status: 'Done' },
      { key: 'A-6', summary: '', status: '' },
    ]);
    expect(detail?.comments.map((c) => c.id)).toEqual(['1', '2']);
    expect(detail?.comments[1]?.author.displayName).toBe('Unknown');
  });

  it('prefers the flat comments list and tolerates a missing issue', () => {
    expect(
      toIssueDetail({
        key: 'A-1',
        comments: [{ id: '9' }],
        comment: { comments: [{ id: '1' }] },
      })?.comments.map((c) => c.id),
    ).toEqual(['9']);
    expect(toIssueDetail({ key: 'A-1' })?.comments).toEqual([]);
    expect(toIssueDetail({})).toBeUndefined();
    expect(toIssueDetail(null)).toBeUndefined();
  });
});

describe('other mappers', () => {
  it('reads users', () => {
    expect(toUser({ accountId: 'a', name: 'N', email: 'e@example.test' })).toEqual({
      accountId: 'a',
      displayName: 'N',
      email: 'e@example.test',
    });
    expect(toUser({ accountId: 'a' })?.displayName).toBe('a');
    expect(toUser({})).toBeUndefined();
    expect(toUser(null)).toBeUndefined();
  });

  it('reads sprints', () => {
    expect(toSprint({ id: 1, name: 'S', state: 'closed', goal: '' })).toMatchObject({
      id: 1,
      goal: undefined,
    });
    expect(toSprint({ id: 1, state: 'active' })?.name).toBe('1');
    expect(toSprint({ id: 1, state: 'weird' })).toBeUndefined();
    expect(toSprint({ state: 'active' })).toBeUndefined();
    expect(toSprint(null)).toBeUndefined();
  });

  it('reads transitions and history defensively', () => {
    expect(
      toTransitions({
        transitions: [
          { id: '1', name: 'Go' },
          {
            id: '2',
            toName: 'There',
            fields: [
              { id: 'x', allowedValues: [{ value: 'V' }, { name: 'N', id: '7' }, 5] },
              { name: 'no id' },
            ],
          },
          {},
          'x',
        ],
      }),
    ).toEqual([
      { id: '1', name: 'Go', toName: 'Go', category: '', fields: [] },
      {
        id: '2',
        name: 'There',
        toName: 'There',
        category: '',
        fields: [
          {
            id: 'x',
            name: 'x',
            required: false,
            schemaType: 'string',
            itemsType: undefined,
            allowed: [
              { id: 'V', label: 'V' },
              { id: '7', label: 'N' },
            ],
          },
        ],
      },
    ]);
    expect(toTransitions(null)).toEqual([]);
    expect(
      toHistory([
        {
          id: '1',
          created: 'c',
          items: [{ field: 'status', fromString: 'A', toString: 'B' }, { field: 'x' }, {}],
        },
        {},
        'x',
      ]),
    ).toEqual([
      {
        id: '1',
        author: { accountId: '', displayName: 'Unknown' },
        created: 'c',
        items: [
          { field: 'status', from: 'A', to: 'B' },
          { field: 'x', from: undefined, to: undefined },
        ],
      },
    ]);
  });
});

describe('errors', () => {
  it('describes errors', () => {
    expect(errorText(new Error('a'))).toBe('a');
    expect(errorText('b')).toBe('b');
    expect(isAuthError(new TwgError('auth', 'x'))).toBe(true);
    expect(isAuthError(new TwgError('command', 'x'))).toBe(false);
    expect(isAuthError(new Error('x'))).toBe(false);
  });
});
