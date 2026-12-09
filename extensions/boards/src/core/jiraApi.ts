import { isMissingIssueError } from './errors';
import { allOf, stripOrderBy } from './jql';
import { isRaw, list, num, type Raw, str } from './json';
import { toHistory, toIssueDetail, toIssues, toSprint, toTransitions, toUser } from './raw';
import { type WithTempFile, withTempFile } from './tempFile';
import type { TwgClient } from './twgClient';
import type {
  BoardColumn,
  BoardConfig,
  BoardRef,
  HistoryEntry,
  Issue,
  IssueDetail,
  JiraUser,
  Priority,
  QuickFilter,
  Sprint,
  Transition,
} from './types';

export const DEFAULT_POINTS_FIELD = 'customfield_10034';
const SPRINT_FIELD = 'customfield_10020';
const PAGE_SIZE = 100;
const MAX_HISTORY_PAGES = 10;
const INLINE_COMMENT_LIMIT = 4000;

export interface IssuePatch {
  summary?: string;
  descriptionMarkdown?: string;
  /** `me`, `none` or an account id. */
  assignee?: string;
  priority?: string;
  points?: number | null;
  labels?: string[];
  sprint?: number | 'none';
}

export function listFields(pointsField: string): string {
  return [
    'summary',
    'status',
    'assignee',
    'priority',
    'issuetype',
    'updated',
    'parent',
    'labels',
    pointsField,
    SPRINT_FIELD,
  ].join(',');
}

/** `descriptionFile` is the path of a file holding the markdown description, which is sent by path rather than as an argument. */
export function updateArgs(
  key: string,
  patch: IssuePatch,
  pointsField = DEFAULT_POINTS_FIELD,
  descriptionFile?: string,
): string[] {
  const args = ['jira', 'workitem', 'update', '--id', key];
  if (patch.summary !== undefined) args.push('--summary', patch.summary);
  if (patch.descriptionMarkdown !== undefined && descriptionFile !== undefined)
    args.push('--description-file', descriptionFile, '--description-format', 'markdown');
  if (patch.assignee !== undefined) args.push('--assignee', patch.assignee);
  if (patch.priority !== undefined) args.push('--priority', patch.priority);
  if (patch.points === null) args.push('--field', `${pointsField}=null`);
  else if (patch.points !== undefined) args.push('--field', `${pointsField}=${patch.points}`);
  if (patch.labels !== undefined) args.push('--labels', patch.labels.join(','));
  if (patch.sprint !== undefined) args.push('--sprint', String(patch.sprint));
  return args;
}

export class JiraApi {
  private readonly pointsFields = new Map<number, string>();
  private siteProbe: Promise<string | undefined> | undefined;

  constructor(
    private readonly client: TwgClient,
    private readonly tempFile: WithTempFile = withTempFile,
  ) {}

  async currentUser(): Promise<JiraUser> {
    const { data } = await this.client.call<unknown>(['user', 'get']);
    const user = toUser(data);
    if (!user) throw new Error('twg did not return the current user.');
    return user;
  }

  /** The site twg is signed in to, from an earlier response or else one small read shared by concurrent callers. */
  siteHost(): Promise<string | undefined> {
    const known = this.client.site();
    if (known) return Promise.resolve(known);
    this.siteProbe ??= this.client
      .call([
        'jira',
        'workitem',
        'query',
        '--jql',
        'assignee = currentUser()',
        '--fields',
        'summary',
        '--limit',
        '1',
      ])
      .then(
        () => {
          this.siteProbe = undefined;
          return this.client.site();
        },
        (error: unknown) => {
          this.siteProbe = undefined;
          throw error;
        },
      );
    return this.siteProbe;
  }

  /** The story points field of a board read earlier, or the usual one. */
  pointsFieldFor(boardId: number | undefined): string {
    return (boardId === undefined ? undefined : this.pointsFields.get(boardId)) ?? DEFAULT_POINTS_FIELD;
  }

  private toBoardRef(value: unknown): BoardRef | undefined {
    if (!isRaw(value) || num(value.id) === undefined) return undefined;
    const location = isRaw(value.location) ? value.location : {};
    return {
      id: value.id as number,
      name: str(value.name) ?? String(value.id),
      type: str(value.type) ?? 'kanban',
      projectKey: str(location.projectKey),
    };
  }

  /** Boards for a project key, or whose name matches the text. */
  async searchBoards(text: string): Promise<BoardRef[]> {
    const query = text.trim();
    const isProject = /^[A-Za-z][A-Za-z0-9]+$/.test(query) && query === query.toUpperCase();
    const args = [
      'jira',
      'board',
      'query',
      isProject ? '--project' : '--name',
      query,
      '--max-results',
      '100',
    ];
    const { data } = await this.client.call<{ boards?: unknown[] }>(args);
    return list(isRaw(data) ? data.boards : []).flatMap((board) => this.toBoardRef(board) ?? []);
  }

  async board(idOrName: string | number): Promise<BoardRef> {
    const { data } = await this.client.call<unknown>(['jira', 'board', 'get', '--id', String(idOrName)]);
    const board = this.toBoardRef(list(data)[0]);
    if (!board) throw new Error(`Board ${idOrName} was not found.`);
    return board;
  }

  async boardConfig(id: number): Promise<BoardConfig> {
    const { data } = await this.client.call<Raw>(['jira', 'board', 'scope', 'query', '--id', String(id)]);
    const columnConfig = isRaw(data.columnConfig) ? data.columnConfig : {};
    const rawColumns = list(columnConfig.columns).filter(isRaw);
    const statusIds = [
      ...new Set(
        rawColumns.flatMap((c) =>
          list(c.statuses).flatMap((s) => (isRaw(s) && str(s.id) ? [s.id as string] : [])),
        ),
      ),
    ];
    const names = await this.statusNames(statusIds);
    const columns: BoardColumn[] = rawColumns
      .map((column) => {
        const ids = list(column.statuses).flatMap((s) => (isRaw(s) && str(s.id) ? [s.id as string] : []));
        return {
          name: str(column.name) ?? 'Column',
          statusIds: ids,
          statusNames: ids.map((statusId) => names.get(statusId) ?? statusId),
          max: num(column.max),
          min: num(column.min),
        };
      })
      .filter((column) => column.statusIds.length > 0);

    const filter = isRaw(data.filter) ? str(data.filter.id) : undefined;
    const filterJql = filter ? await this.filterJql(filter) : '';
    const subQuery = isRaw(data.subQuery) ? str(data.subQuery.query) : undefined;
    const estimation =
      isRaw(data.estimation) && isRaw(data.estimation.field) ? str(data.estimation.field.fieldId) : undefined;
    const location = isRaw(data.location) ? data.location : {};
    const pointsField = estimation ?? DEFAULT_POINTS_FIELD;
    this.pointsFields.set(id, pointsField);
    return {
      id,
      name: str(data.name) ?? String(id),
      type: data.type === 'scrum' ? 'scrum' : 'kanban',
      projectKey: str(location.key),
      filterJql: subQuery ? allOf([filterJql, subQuery]) : stripOrderBy(filterJql),
      pointsField,
      columns,
    };
  }

  private async filterJql(id: string): Promise<string> {
    const { data } = await this.client.call<Raw>(['jira', 'filter', 'get', id]);
    return str(data.jql) ?? '';
  }

  private async statusNames(ids: readonly string[]): Promise<Map<string, string>> {
    if (ids.length === 0) return new Map();
    const { data } = await this.client.call<unknown>([
      'jira',
      'workitem',
      'statuses',
      'query',
      ...ids.flatMap((id) => ['--id', id]),
    ]);
    const names = new Map<string, string>();
    for (const status of list(data)) {
      if (isRaw(status) && str(status.id) && str(status.name))
        names.set(status.id as string, status.name as string);
    }
    return names;
  }

  async sprints(boardId: number, states: readonly string[] = ['active', 'future']): Promise<Sprint[]> {
    const found = await Promise.all(
      states.map((state) =>
        this.client.call<{ sprints?: unknown[] }>([
          'jira',
          'board',
          'sprints',
          'query',
          '--id',
          String(boardId),
          '--state',
          state,
          '--max-results',
          '50',
        ]),
      ),
    );
    return found.flatMap(({ data }) =>
      list(isRaw(data) ? data.sprints : []).flatMap((s) => toSprint(s) ?? []),
    );
  }

  async quickFilters(boardId: number): Promise<QuickFilter[]> {
    const { data } = await this.client.call<{ quickFilters?: unknown[] }>([
      'jira',
      'board',
      'quick-filter',
      'query',
      '--board-id',
      String(boardId),
    ]);
    return list(isRaw(data) ? data.quickFilters : []).flatMap((q) => {
      if (!isRaw(q) || num(q.id) === undefined || !str(q.jql)) return [];
      return [
        {
          id: q.id as number,
          name: str(q.name) ?? String(q.id),
          jql: q.jql as string,
          description: str(q.description),
        },
      ];
    });
  }

  async query(
    jql: string,
    options: { max?: number; fields?: string; pointsField?: string } = {},
  ): Promise<Issue[]> {
    const pointsField = options.pointsField ?? DEFAULT_POINTS_FIELD;
    const max = options.max ?? 300;
    const issues: Issue[] = [];
    let cursor: string | undefined;
    do {
      const args = [
        'jira',
        'workitem',
        'query',
        '--jql',
        jql,
        '--fields',
        options.fields ?? listFields(pointsField),
        '--first',
        String(PAGE_SIZE),
      ];
      if (cursor) args.push('--after', cursor);
      const { data, pageInfo } = await this.client.call<{ issues?: unknown[] }>(args);
      issues.push(...toIssues(isRaw(data) ? data.issues : [], pointsField));
      cursor = pageInfo?.hasNextPage ? pageInfo.nextCursor : undefined;
    } while (cursor && issues.length < max);
    return issues.slice(0, max);
  }

  /**
   * Issues by key. A key is reported as missing, rather than failing the rest, only when the site says it does not exist
   * or cannot be seen; any other failure is thrown so a transient error does not read as lost tickets. It is only
   * worked out when the combined query fails, because a query that succeeds simply omits what it cannot see.
   */
  async queryKeys(keys: readonly string[]): Promise<{ issues: Issue[]; missing: string[] }> {
    try {
      const issues = await this.query(`key in (${keys.join(',')})`, { max: keys.length });
      return { issues, missing: [] };
    } catch (error) {
      if (!isMissingIssueError(error)) throw error;
    }
    const issues: Issue[] = [];
    const missing: string[] = [];
    await Promise.all(
      keys.map(async (key) => {
        try {
          const found = await this.query(`key = ${key}`, { max: 1 });
          if (found.length === 0) missing.push(key);
          issues.push(...found);
        } catch (error) {
          if (!isMissingIssueError(error)) throw error;
          missing.push(key);
        }
      }),
    );
    return { issues, missing };
  }

  async issue(key: string, pointsField = DEFAULT_POINTS_FIELD): Promise<IssueDetail> {
    const fields = [
      'summary',
      'description',
      'status',
      'assignee',
      'priority',
      'issuetype',
      'labels',
      'parent',
      pointsField,
      SPRINT_FIELD,
      'issuelinks',
      'updated',
      'reporter',
      'subtasks',
    ].join(',');
    const { data } = await this.client.call<unknown[]>([
      'jira',
      'workitem',
      'get',
      key,
      '--comments',
      '--fields',
      fields,
    ]);
    const detail = toIssueDetail(list(data)[0], pointsField);
    if (!detail) throw new Error(`${key} was not found.`);
    return detail;
  }

  /** The latest `max` changes, newest first. twg lists the changelog oldest first, so this reads to the end. */
  async history(key: string, max = 100): Promise<HistoryEntry[]> {
    const entries: HistoryEntry[] = [];
    let cursor: string | undefined;
    let pages = 0;
    do {
      const args = [
        'jira',
        'workitem',
        'changelog',
        'query',
        '--issue-id',
        key,
        '--first',
        String(PAGE_SIZE),
      ];
      if (cursor) args.push('--after', cursor);
      const { data, pageInfo } = await this.client.call<unknown>(args);
      entries.push(...toHistory(data));
      cursor = pageInfo?.hasNextPage ? pageInfo.nextCursor : undefined;
    } while (cursor && ++pages < MAX_HISTORY_PAGES);
    return entries.slice(-max).reverse();
  }

  async transitions(key: string): Promise<Transition[]> {
    const { data } = await this.client.call<unknown>(['jira', 'workitem', 'transition', '--id', key]);
    return toTransitions(data);
  }

  async transition(
    key: string,
    transitionId: string,
    options: { fieldArgs?: readonly string[]; commentMarkdown?: string } = {},
  ): Promise<void> {
    const args = [
      'jira',
      'workitem',
      'transition',
      '--id',
      key,
      '--transition-id',
      transitionId,
      ...(options.fieldArgs ?? []),
    ];
    if (options.commentMarkdown?.trim())
      args.push('--transition-comment', options.commentMarkdown, '--transition-comment-format', 'markdown');
    await this.client.call(args, { writeKey: key });
  }

  async update(key: string, patch: IssuePatch, pointsField = DEFAULT_POINTS_FIELD): Promise<void> {
    if (patch.descriptionMarkdown === undefined) {
      await this.client.call(updateArgs(key, patch, pointsField), { writeKey: key });
      return;
    }
    await this.tempFile(patch.descriptionMarkdown, (file) =>
      this.client.call(updateArgs(key, patch, pointsField, file), { writeKey: key }),
    );
  }

  async addComment(key: string, markdown: string): Promise<void> {
    const create = (body: readonly string[]) =>
      this.client.call(
        ['jira', 'workitem', 'comment', 'create', '--issue-id', key, ...body, '--body-format', 'markdown'],
        { writeKey: key },
      );
    if (markdown.length <= INLINE_COMMENT_LIMIT) await create(['--body', markdown]);
    else await this.tempFile(markdown, (file) => create(['--body-file', file]));
  }

  async priorities(): Promise<Priority[]> {
    const { data } = await this.client.call<unknown>(['jira', 'workitem', 'priorities', 'query']);
    return list(data).flatMap((p) =>
      isRaw(p) && str(p.id) && str(p.name) ? [{ id: p.id as string, name: p.name as string }] : [],
    );
  }

  async searchUsers(text: string): Promise<JiraUser[]> {
    const { data } = await this.client.call<unknown>(['user', 'search', '--name', text, '--limit', '10']);
    return list(data).flatMap((u) => toUser(u) ?? []);
  }
}
