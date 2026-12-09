import { describe, expect, it } from 'vitest';
import { TwgError } from '../src/core/errors';
import { JiraApi, listFields, updateArgs } from '../src/core/jiraApi';
import { data, fakeClient, fixture, when } from './helpers';

const statuses = when('jira workitem statuses query', (args) =>
  data(args.flatMap((a, i) => (args[i - 1] === '--id' ? [{ id: a, name: `Status ${a}` }] : []))),
);

describe('JiraApi', () => {
  it('reads the board configuration: columns from the scope, status names, filter jql and the points field', async () => {
    const client = fakeClient(
      when('jira board scope query', () => fixture('board-scope.json')),
      when('jira filter get 11079', () => data({ jql: 'project = VIBE ORDER BY Rank ASC' })),
      statuses,
    );
    const config = await new JiraApi(client).boardConfig(718);
    expect(config).toMatchObject({
      id: 718,
      name: 'Cath Scrum Board',
      type: 'scrum',
      projectKey: 'VIBE',
      pointsField: 'customfield_10034',
    });
    expect(config.filterJql).toBe('project = VIBE');
    expect(config.columns.map((c) => c.name)).toEqual([
      'To Do',
      'In Progress',
      'Code Review',
      'Ready for test',
      'In test',
      'Ready for sign off',
      'Done',
    ]);
    expect(config.columns[1]).toMatchObject({
      statusIds: ['10198', '10300', '3', '10085'],
      statusNames: ['Status 10198', 'Status 10300', 'Status 3', 'Status 10085'],
    });
    expect(
      client.calls.find((c) => c.args.includes('statuses'))?.args.filter((a) => /^\d+$/.test(a)),
    ).toHaveLength(11);
  });

  it('combines the board sub query, keeps wip limits, skips empty columns and treats other board types as kanban', async () => {
    const raw = {
      data: {
        id: 5,
        name: 'K',
        type: 'simple',
        filter: { id: '9' },
        subQuery: { query: 'fixVersion is EMPTY' },
        estimation: { type: 'field', field: { fieldId: 'customfield_99' } },
        columnConfig: {
          columns: [
            { name: 'Backlog', statuses: [] },
            { name: 'Doing', max: 3, min: 1, statuses: [{ id: '7' }] },
            { statuses: [{ id: '8' }] },
          ],
        },
      },
    };
    const api = new JiraApi(
      fakeClient(
        when('jira board scope query', () => raw),
        when('jira filter get 9', () => data({ jql: 'project = K order by rank' })),
        statuses,
      ),
    );
    const config = await api.boardConfig(5);
    expect(config.type).toBe('kanban');
    expect(config.filterJql).toBe('(project = K) AND (fixVersion is EMPTY)');
    expect(config.columns).toEqual([
      { name: 'Doing', statusIds: ['7'], statusNames: ['Status 7'], max: 3, min: 1 },
      { name: 'Column', statusIds: ['8'], statusNames: ['Status 8'], max: undefined, min: undefined },
    ]);
    expect(api.pointsFieldFor(5)).toBe('customfield_99');
    expect(api.pointsFieldFor(6)).toBe('customfield_10034');
    expect(api.pointsFieldFor(undefined)).toBe('customfield_10034');
  });

  it('handles a board with no filter and no columns', async () => {
    const api = new JiraApi(fakeClient(when('jira board scope query', () => data({ id: 1 }))));
    expect(await api.boardConfig(1)).toMatchObject({
      name: '1',
      filterJql: '',
      columns: [],
      pointsField: 'customfield_10034',
    });
  });

  it('lists sprints by state and quick filters', async () => {
    const client = fakeClient(
      when('jira board sprints query --id 718 --state active', () => fixture('sprints-active.json')),
      when('jira board sprints query --id 718 --state future', () =>
        data({
          sprints: [
            { id: 2, name: 'Next', state: 'future' },
            { id: 3, state: 'bogus' },
          ],
        }),
      ),
      when('jira board quick-filter query', () => fixture('quick-filters.json')),
    );
    const api = new JiraApi(client);
    const sprints = await api.sprints(718);
    expect(sprints.map((s) => [s.id, s.name, s.state])).toEqual([
      [997, 'Cath Sprint 3', 'active'],
      [2, 'Next', 'future'],
    ]);
    expect(sprints[0]).toMatchObject({ endDate: '2025-11-11T09:00:00.000Z', goal: undefined });
    const filters = await api.quickFilters(718);
    expect(filters.map((f) => f.name)).toEqual([
      'Assigned to me',
      'Recently Updated',
      'Deployed to production',
    ]);
    expect(filters[0]?.jql).toBe('assignee = currentUser()');
  });

  it('searches boards by project key or by name and gets one board', async () => {
    const boards = {
      data: {
        boards: [{ id: 1, name: 'A', type: 'scrum', location: { projectKey: 'ABC' } }, { name: 'no id' }],
      },
    };
    const client = fakeClient(
      when('jira board query', () => boards),
      when('jira board get --id 1', () => data([boards.data.boards[0]])),
      when('jira board get --id 404', () => data([])),
    );
    const api = new JiraApi(client);
    expect(await api.searchBoards('ABC')).toEqual([{ id: 1, name: 'A', type: 'scrum', projectKey: 'ABC' }]);
    await api.searchBoards('my board');
    expect(client.calls[0]?.args).toContain('--project');
    expect(client.calls[1]?.args).toContain('--name');
    expect((await api.board(1)).name).toBe('A');
    await expect(api.board(404)).rejects.toThrow('not found');
  });

  it('queries issues in the flattened shape and follows the cursor', async () => {
    const page = fixture('workitem-query.json');
    const calls: string[][] = [];
    const client = fakeClient((args) => {
      calls.push([...args]);
      return args.includes('--after')
        ? data({ issues: [page.data.issues[0]] })
        : data(page.data, { hasNextPage: true, nextCursor: 'cur' });
    });
    const issues = await new JiraApi(client).query('project = HDPI');
    expect(issues).toHaveLength(5);
    expect(calls[0]).toContain(listFields('customfield_10034'));
    expect(calls[1]?.slice(-2)).toEqual(['--after', 'cur']);
    const first = issues[0];
    expect(first).toMatchObject({
      key: 'HDPI-10444',
      type: { name: 'Sub-task', subtask: true },
      status: { name: 'Closed', category: 'done' },
      priority: { name: '3-Medium' },
    });
    expect(first?.parent).toMatchObject({ key: 'HDPI-10388', epic: false });
    expect(first?.sprints[0]).toMatchObject({ id: 22840, state: 'active' });
    expect(first?.assignee?.email).toMatch(/@example\.test$/);
  });

  it('stops paging at the limit', async () => {
    const page = fixture('workitem-query.json');
    const client = fakeClient(() => data(page.data, { hasNextPage: true, nextCursor: 'cur' }));
    const issues = await new JiraApi(client).query('x', { max: 6 });
    expect(issues).toHaveLength(6);
    expect(client.calls).toHaveLength(2);
  });

  it('copes with a result that has no issues', async () => {
    const api = new JiraApi(fakeClient(() => data({})));
    expect(await api.query('x')).toEqual([]);
  });

  it('reads an issue with its description, comments and history', async () => {
    const client = fakeClient(
      when('jira workitem get HDPI-10444', () => fixture('workitem-get.json')),
      when('jira workitem changelog query', (args) =>
        args.includes('--after') ? data([]) : fixture('changelog.json'),
      ),
    );
    const api = new JiraApi(client);
    const detail = await api.issue('HDPI-10444');
    expect(detail.comments).toHaveLength(4);
    expect(detail.comments[0]?.bodyHtml).toContain('<p>');
    expect(detail.labels).toEqual(['Feature-Enhancement', 'Incident']);
    expect(client.calls[0]?.args).toContain('--comments');
    const history = await api.history('HDPI-10444');
    expect(history).toHaveLength(5);
    expect(history[4]?.items[0]).toMatchObject({ field: 'status', from: 'New', to: 'In QA' });
  });

  it('throws when an issue is missing', async () => {
    await expect(new JiraApi(fakeClient(() => data([]))).issue('A-1')).rejects.toThrow('not found');
  });

  it('reads transitions with their screen fields', async () => {
    const api = new JiraApi(
      fakeClient(when('jira workitem transition --id VIBE-759', () => fixture('transitions.json'))),
    );
    const transitions = await api.transitions('VIBE-759');
    const closed = transitions.find((t) => t.toName === 'Closed');
    expect(closed?.category).toBe('Done');
    const resolution = closed?.fields.find((f) => f.id === 'resolution');
    expect(resolution).toMatchObject({ required: true, schemaType: 'resolution' });
    expect(resolution?.allowed.length).toBeGreaterThan(0);
    const fix = closed?.fields.find((f) => f.id === 'fixVersions');
    expect(fix).toMatchObject({ required: false, schemaType: 'array', itemsType: 'version' });
    expect(fix?.allowed[0]).toMatchObject({ label: 'September' });
  });

  it('transitions with fields and a markdown comment, as a write to that issue', async () => {
    const client = fakeClient(() => data({}));
    const api = new JiraApi(client);
    await api.transition('A-1', '41', {
      fieldArgs: ['--field', 'resolution={"id":"1"}'],
      commentMarkdown: 'Done **now**',
    });
    expect(client.calls[0]).toEqual({
      args: [
        'jira',
        'workitem',
        'transition',
        '--id',
        'A-1',
        '--transition-id',
        '41',
        '--field',
        'resolution={"id":"1"}',
        '--transition-comment',
        'Done **now**',
        '--transition-comment-format',
        'markdown',
      ],
      options: { writeKey: 'A-1' },
    });
    await api.transition('A-1', '11', { commentMarkdown: '  ' });
    expect(client.calls[1]?.args).toEqual([
      'jira',
      'workitem',
      'transition',
      '--id',
      'A-1',
      '--transition-id',
      '11',
    ]);
  });

  it('updates, comments, and reads priorities and users', async () => {
    const client = fakeClient(
      when('jira workitem priorities query', () => fixture('priorities.json')),
      when('user search', () => fixture('user-search.json')),
      when('user get', () => data({ accountId: 'me', name: 'Me' })),
      () => data({}),
    );
    const api = new JiraApi(client);
    await api.update('A-1', { summary: 'S' });
    await api.addComment('A-1', 'hi');
    expect(client.calls[0]?.options).toEqual({ writeKey: 'A-1' });
    expect(client.calls[1]).toEqual({
      args: [
        'jira',
        'workitem',
        'comment',
        'create',
        '--issue-id',
        'A-1',
        '--body',
        'hi',
        '--body-format',
        'markdown',
      ],
      options: { writeKey: 'A-1' },
    });
    expect((await api.priorities())[0]).toEqual({ id: '10000', name: '1-Highest' });
    expect((await api.searchUsers('li'))[0]?.displayName).toBeTruthy();
    expect(await api.currentUser()).toMatchObject({ accountId: 'me', displayName: 'Me' });
    await expect(new JiraApi(fakeClient(() => data(null))).currentUser()).rejects.toThrow();
  });
});

describe('JiraApi siteHost', () => {
  it('uses the site already captured without calling twg', async () => {
    const client = fakeClient();
    client.reportedSite = 'known.example.net';
    expect(await new JiraApi(client).siteHost()).toBe('known.example.net');
    expect(client.calls).toHaveLength(0);
  });

  it('makes one read-only call when no site is known yet', async () => {
    const client = fakeClient(
      when('jira workitem query', () => {
        client.reportedSite = 'probed.example.net';
        return data({ issues: [] });
      }),
    );
    expect(await new JiraApi(client).siteHost()).toBe('probed.example.net');
    expect(client.calls).toHaveLength(1);
    expect(client.calls[0]?.args.slice(0, 3)).toEqual(['jira', 'workitem', 'query']);
  });

  it('stays unknown when the probe reports no site', async () => {
    const client = fakeClient(when('jira workitem query', () => data({ issues: [] })));
    expect(await new JiraApi(client).siteHost()).toBeUndefined();
  });

  it('shares one call between concurrent callers', async () => {
    const client = fakeClient(
      when('jira workitem query', () => {
        client.reportedSite = 'probed.example.net';
        return data({ issues: [] });
      }),
    );
    const api = new JiraApi(client);
    const sites = await Promise.all([api.siteHost(), api.siteHost()]);
    expect(sites).toEqual(['probed.example.net', 'probed.example.net']);
    expect(client.calls).toHaveLength(1);
  });

  it('probes again after a failure', async () => {
    let attempts = 0;
    const client = fakeClient(
      when('jira workitem query', () => {
        attempts += 1;
        if (attempts === 1) throw new Error('offline');
        client.reportedSite = 'probed.example.net';
        return data({ issues: [] });
      }),
    );
    const api = new JiraApi(client);
    await expect(api.siteHost()).rejects.toThrow('offline');
    expect(await api.siteHost()).toBe('probed.example.net');
  });
});

describe('JiraApi history', () => {
  const entry = (n: number) => ({ id: String(n), author: { displayName: 'A' }, created: '', items: [] });
  const pages = (total: number, size: number) =>
    when('jira workitem changelog query', (args) => {
      const after = args.indexOf('--after');
      const start = after < 0 ? 0 : Number(args[after + 1]);
      const end = Math.min(total, start + size);
      return data(
        Array.from({ length: end - start }, (_, i) => entry(start + i + 1)),
        { hasNextPage: end < total, nextCursor: String(end) },
      );
    });

  it('reads to the end of the changelog and returns the latest entries, newest first', async () => {
    const client = fakeClient(pages(250, 100));
    const history = await new JiraApi(client).history('A-1', 100);
    expect(client.calls).toHaveLength(3);
    expect(history).toHaveLength(100);
    expect(history[0]?.id).toBe('250');
    expect(history[99]?.id).toBe('151');
  });

  it('stops after the page cap', async () => {
    const client = fakeClient(pages(100_000, 100));
    await new JiraApi(client).history('A-1', 5);
    expect(client.calls).toHaveLength(10);
  });
});

describe('JiraApi queryKeys', () => {
  const failing = (key: string) =>
    when('jira workitem query', (args) => {
      const jql = args[args.indexOf('--jql') + 1] ?? '';
      if (jql.includes(key)) throw new TwgError('command', 'Issue does not exist');
      return data({ issues: [{ key: jql.replace('key = ', ''), fields: {} }] });
    });

  it('uses one query when it succeeds', async () => {
    const client = fakeClient(
      when('jira workitem query', () => data({ issues: [{ key: 'A-1', fields: {} }] })),
    );
    const result = await new JiraApi(client).queryKeys(['A-1', 'A-2']);
    expect(client.calls).toHaveLength(1);
    expect(result.issues.map((i) => i.key)).toEqual(['A-1']);
    expect(result.missing).toEqual([]);
  });

  it('falls back to one read per key and reports the ones that fail', async () => {
    const client = fakeClient(failing('NOPE-1'));
    const result = await new JiraApi(client).queryKeys(['A-1', 'NOPE-1', 'A-2']);
    expect(result.missing).toEqual(['NOPE-1']);
    expect(result.issues.map((i) => i.key).sort()).toEqual(['A-1', 'A-2']);
  });

  it('does not treat an auth failure as a missing key', async () => {
    const client = fakeClient(() => {
      throw new TwgError('auth', 'not signed in');
    });
    await expect(new JiraApi(client).queryKeys(['A-1'])).rejects.toThrow('not signed in');
  });

  it('rethrows other failures met while reading single keys', async () => {
    let calls = 0;
    const client = fakeClient(() => {
      throw calls++ === 0 ? new TwgError('command', 'Issue does not exist') : new TwgError('timeout', 'slow');
    });
    await expect(new JiraApi(client).queryKeys(['A-1'])).rejects.toThrow('slow');
  });

  it('keeps the keys when the query fails for a reason other than a missing issue', async () => {
    for (const error of [
      new TwgError('command', 'Service unavailable', { statusCode: 503 }),
      new TwgError('command', 'Too many requests', { statusCode: 429 }),
      new TwgError('command', 'twg exited with 1'),
      new TwgError('timeout', 'slow'),
    ]) {
      const client = fakeClient(() => {
        throw error;
      });
      await expect(new JiraApi(client).queryKeys(['A-1'])).rejects.toBe(error);
      expect(client.calls).toHaveLength(1);
    }
  });

  it('treats a 404 or a permission error as a missing key', async () => {
    const client = fakeClient(
      when('jira workitem query', (args) => {
        const jql = args[args.indexOf('--jql') + 1] ?? '';
        if (jql.includes(',')) throw new TwgError('command', 'Not found', { statusCode: 404 });
        if (jql.includes('B-2')) throw new TwgError('command', 'You do not have permission to see it');
        return data({ issues: jql.includes('A-1') ? [{ key: 'A-1', fields: {} }] : [] });
      }),
    );
    const result = await new JiraApi(client).queryKeys(['A-1', 'B-2', 'C-3']);
    expect(result.issues.map((i) => i.key)).toEqual(['A-1']);
    expect(result.missing.sort()).toEqual(['B-2', 'C-3']);
  });
});

describe('JiraApi text sent by file', () => {
  const recorder = () => {
    const files: { text: string; path: string; removed: boolean }[] = [];
    const tempFile = async <T>(text: string, task: (path: string) => Promise<T>): Promise<T> => {
      const file = { text, path: `/tmp/f${files.length}.md`, removed: false };
      files.push(file);
      try {
        return await task(file.path);
      } finally {
        file.removed = true;
      }
    };
    return { files, tempFile };
  };

  it('sends a description by file and removes the file afterwards', async () => {
    const client = fakeClient(() => data({}));
    const { files, tempFile } = recorder();
    await new JiraApi(client, tempFile).update('A-1', { descriptionMarkdown: '# D' });
    expect(files).toEqual([{ text: '# D', path: '/tmp/f0.md', removed: true }]);
    expect(client.calls[0]?.args).toEqual([
      'jira',
      'workitem',
      'update',
      '--id',
      'A-1',
      '--description-file',
      '/tmp/f0.md',
      '--description-format',
      'markdown',
    ]);
  });

  it('removes the file when the call fails, and makes none when there is no description', async () => {
    const { files, tempFile } = recorder();
    const failing = fakeClient(() => {
      throw new Error('boom');
    });
    await expect(new JiraApi(failing, tempFile).update('A-1', { descriptionMarkdown: 'x' })).rejects.toThrow(
      'boom',
    );
    expect(files[0]?.removed).toBe(true);
    const client = fakeClient(() => data({}));
    await new JiraApi(client, tempFile).update('A-1', { summary: 'S' });
    expect(files).toHaveLength(1);
  });

  it('sends a short comment inline and a long one by file', async () => {
    const client = fakeClient(() => data({}));
    const { files, tempFile } = recorder();
    const api = new JiraApi(client, tempFile);
    await api.addComment('A-1', 'short');
    expect(client.calls[0]?.args).toContain('--body');
    expect(files).toHaveLength(0);
    const long = 'x'.repeat(5000);
    await api.addComment('A-1', long);
    expect(client.calls[1]?.args).toEqual([
      'jira',
      'workitem',
      'comment',
      'create',
      '--issue-id',
      'A-1',
      '--body-file',
      '/tmp/f0.md',
      '--body-format',
      'markdown',
    ]);
    expect(files).toEqual([{ text: long, path: '/tmp/f0.md', removed: true }]);
  });
});

describe('updateArgs', () => {
  it('builds one flag per changed field, sending text as markdown', () => {
    expect(
      updateArgs(
        'A-1',
        {
          summary: 'S',
          descriptionMarkdown: '# D',
          assignee: 'me',
          priority: '2-High',
          points: 3,
          labels: ['a', 'b'],
          sprint: 12,
        },
        undefined,
        '/tmp/d.md',
      ),
    ).toEqual([
      'jira',
      'workitem',
      'update',
      '--id',
      'A-1',
      '--summary',
      'S',
      '--description-file',
      '/tmp/d.md',
      '--description-format',
      'markdown',
      '--assignee',
      'me',
      '--priority',
      '2-High',
      '--field',
      'customfield_10034=3',
      '--labels',
      'a,b',
      '--sprint',
      '12',
    ]);
  });

  it('sets points through the given field', () => {
    expect(updateArgs('A-1', { points: 0.5 }, 'customfield_9').slice(-2)).toEqual([
      '--field',
      'customfield_9=0.5',
    ]);
  });

  it('clears the sprint, the points and the assignee', () => {
    expect(updateArgs('A-1', { sprint: 'none', points: null, assignee: 'none' }, 'customfield_9')).toEqual([
      'jira',
      'workitem',
      'update',
      '--id',
      'A-1',
      '--assignee',
      'none',
      '--field',
      'customfield_9=null',
      '--sprint',
      'none',
    ]);
  });
});
