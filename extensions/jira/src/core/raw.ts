import { adfIsMarkdownSafe, adfToHtml, adfToMarkdown } from './adf';
import type {
  AllowedValue,
  ChangeItem,
  Comment,
  HistoryEntry,
  Issue,
  IssueDetail,
  IssueLink,
  JiraUser,
  ParentRef,
  Sprint,
  SprintRef,
  Transition,
  TransitionField,
} from './types';

type Raw = Record<string, unknown>;

const isRaw = (value: unknown): value is Raw =>
  typeof value === 'object' && value !== null && !Array.isArray(value);
const str = (value: unknown): string | undefined => (typeof value === 'string' ? value : undefined);
const num = (value: unknown): number | undefined => (typeof value === 'number' ? value : undefined);
const list = (value: unknown): unknown[] => (Array.isArray(value) ? value : []);

export function toUser(value: unknown): JiraUser | undefined {
  if (!isRaw(value)) return undefined;
  const accountId = str(value.accountId);
  if (!accountId) return undefined;
  return {
    accountId,
    displayName: str(value.displayName) ?? str(value.name) ?? accountId,
    email: str(value.emailAddress) ?? str(value.email),
  };
}

function toParent(value: unknown): ParentRef | undefined {
  if (!isRaw(value)) return undefined;
  const key = str(value.key);
  if (!key) return undefined;
  const fields = isRaw(value.fields) ? value.fields : {};
  const type = isRaw(fields.issuetype) ? fields.issuetype : {};
  const level = num(type.hierarchyLevel) ?? 0;
  return {
    key,
    summary: str(fields.summary) ?? key,
    type: str(type.name),
    epic: level > 0 || str(type.name)?.toLowerCase() === 'epic',
  };
}

function toSprintRef(value: unknown): SprintRef | undefined {
  if (!isRaw(value)) return undefined;
  const id = num(value.id);
  if (id === undefined) return undefined;
  return { id, name: str(value.name) ?? String(id), state: str(value.state) ?? 'unknown' };
}

/** Reads an issue from `workitem query` (fields flattened onto the issue) or from the agile endpoints (fields under `fields`). */
export function toIssue(raw: unknown, pointsField = 'customfield_10034'): Issue | undefined {
  if (!isRaw(raw)) return undefined;
  const key = str(raw.key);
  if (!key) return undefined;
  const f: Raw = isRaw(raw.fields) ? raw.fields : raw;
  const status = isRaw(f.status) ? f.status : {};
  const category = isRaw(status.statusCategory) ? status.statusCategory : {};
  const type = isRaw(f.issuetype) ? f.issuetype : {};
  const priority = isRaw(f.priority) ? f.priority : undefined;
  return {
    key,
    id: str(raw.id) ?? key,
    summary: str(f.summary) ?? '',
    type: { name: str(type.name) ?? 'Task', subtask: type.subtask === true },
    status: {
      id: str(status.id) ?? '',
      name: str(status.name) ?? 'Unknown',
      category: str(category.key) ?? 'indeterminate',
    },
    priority:
      priority && str(priority.name)
        ? { id: str(priority.id) ?? '', name: str(priority.name) as string }
        : undefined,
    assignee: toUser(f.assignee),
    points: num(f[pointsField]),
    labels: list(f.labels).filter((label): label is string => typeof label === 'string'),
    parent: toParent(f.parent),
    sprints: list(f.customfield_10020).flatMap((s) => toSprintRef(s) ?? []),
    updated: str(f.updated) ?? '',
  };
}

export function toIssues(rawList: unknown, pointsField?: string): Issue[] {
  return list(rawList).flatMap((raw) => toIssue(raw, pointsField) ?? []);
}

export function toSprint(value: unknown): Sprint | undefined {
  if (!isRaw(value)) return undefined;
  const id = num(value.id);
  const state = str(value.state);
  if (id === undefined || (state !== 'active' && state !== 'future' && state !== 'closed')) return undefined;
  return {
    id,
    name: str(value.name) ?? String(id),
    state,
    startDate: str(value.startDate),
    endDate: str(value.endDate),
    goal: str(value.goal) || undefined,
  };
}

function toComment(value: unknown): Comment | undefined {
  if (!isRaw(value)) return undefined;
  const id = str(value.id);
  if (!id) return undefined;
  return {
    id,
    author: toUser(value.author) ?? { accountId: '', displayName: 'Unknown' },
    created: str(value.created) ?? '',
    updated: str(value.updated) ?? '',
    bodyHtml: adfToHtml(value.body),
    bodyMarkdown: adfToMarkdown(value.body),
  };
}

function toLink(value: unknown): IssueLink | undefined {
  if (!isRaw(value)) return undefined;
  const type = isRaw(value.type) ? value.type : {};
  const outward = isRaw(value.outwardIssue) ? value.outwardIssue : undefined;
  const other = outward ?? (isRaw(value.inwardIssue) ? value.inwardIssue : undefined);
  const key = str(other?.key);
  if (!other || !key) return undefined;
  const fields = isRaw(other.fields) ? other.fields : {};
  const status = isRaw(fields.status) ? fields.status : {};
  return {
    direction: (outward ? str(type.outward) : str(type.inward)) ?? str(type.name) ?? 'relates to',
    type: str(type.name) ?? '',
    key,
    summary: str(fields.summary) ?? '',
    status: str(status.name) ?? '',
  };
}

export function toIssueDetail(raw: unknown, pointsField?: string): IssueDetail | undefined {
  const issue = toIssue(raw, pointsField);
  if (!issue || !isRaw(raw)) return undefined;
  const f: Raw = isRaw(raw.fields) ? raw.fields : raw;
  const commentBlock = isRaw(f.comment) ? f.comment : {};
  const comments = list(f.comments).length > 0 ? list(f.comments) : list(commentBlock.comments);
  return {
    ...issue,
    descriptionHtml: adfToHtml(f.description),
    descriptionMarkdown: adfToMarkdown(f.description),
    descriptionEditable: adfIsMarkdownSafe(f.description),
    reporter: toUser(f.reporter),
    links: list(f.issuelinks).flatMap((l) => toLink(l) ?? []),
    subtasks: list(f.subtasks).flatMap((s) => {
      if (!isRaw(s) || !str(s.key)) return [];
      const fields = isRaw(s.fields) ? s.fields : {};
      const status = isRaw(fields.status) ? fields.status : {};
      return [{ key: s.key as string, summary: str(fields.summary) ?? '', status: str(status.name) ?? '' }];
    }),
    comments: comments.flatMap((c) => toComment(c) ?? []),
  };
}

function toAllowed(value: unknown): AllowedValue | undefined {
  if (!isRaw(value)) return undefined;
  const label = str(value.name) ?? str(value.value) ?? str(value.label);
  const id = str(value.id) ?? label;
  return id && label ? { id, label } : undefined;
}

function toTransitionField(value: unknown): TransitionField | undefined {
  if (!isRaw(value)) return undefined;
  const id = str(value.fieldId) ?? str(value.id);
  if (!id) return undefined;
  const schema = isRaw(value.schema) ? value.schema : {};
  return {
    id,
    name: str(value.fieldName) ?? str(value.name) ?? id,
    required: value.required === true,
    schemaType: str(schema.type) ?? 'string',
    itemsType: str(schema.items),
    allowed: list(value.allowedValues).flatMap((a) => toAllowed(a) ?? []),
  };
}

export function toTransitions(data: unknown): Transition[] {
  const transitions = isRaw(data) ? list(data.transitions) : [];
  return transitions.flatMap((t) => {
    if (!isRaw(t) || !str(t.id)) return [];
    const toName = str(t.toName) ?? str(t.name) ?? '';
    return [
      {
        id: t.id as string,
        name: str(t.name) ?? toName,
        toName,
        category: str(t.category) ?? '',
        fields: list(t.fields).flatMap((field) => toTransitionField(field) ?? []),
      },
    ];
  });
}

export function toHistory(data: unknown): HistoryEntry[] {
  return list(data).flatMap((entry) => {
    if (!isRaw(entry) || !str(entry.id)) return [];
    const items: ChangeItem[] = list(entry.items).flatMap((item) => {
      if (!isRaw(item) || !str(item.field)) return [];
      return [
        {
          field: item.field as string,
          from: str(item.fromString) ?? undefined,
          to: str(item.toString) ?? undefined,
        },
      ];
    });
    return [
      {
        id: entry.id as string,
        author: toUser(entry.author) ?? { accountId: '', displayName: 'Unknown' },
        created: str(entry.created) ?? '',
        items,
      },
    ];
  });
}
