import type { FormField, FormValues } from './transitionForm';
import type {
  BoardColumn,
  BoardRef,
  HistoryEntry,
  Issue,
  IssueDetail,
  JiraUser,
  Priority,
  QuickFilter,
  Sprint,
  Swimlane,
  Transition,
} from './types';

export type ToastLevel = 'info' | 'error';

export interface BoardView {
  board: BoardRef;
  columns: BoardColumn[];
  sprints: Sprint[];
  sprintId?: number;
  quickFilters: QuickFilter[];
  activeFilters: number[];
  issues: Issue[];
  site: string;
  now: string;
}

export interface TransitionRequest {
  key: string;
  transitionId: string;
  title: string;
  fields: FormField[];
  blocked: string[];
}

export type HostToBoard =
  | { type: 'loading'; message: string }
  | { type: 'error'; message: string }
  | { type: 'init'; view: BoardView }
  | { type: 'issues'; issues: Issue[]; removed: string[] }
  | { type: 'dropCard'; key: string; column: number; transitionId?: string }
  | { type: 'transitionForm'; request: TransitionRequest }
  | { type: 'moveResult'; key: string; ok: boolean; issue?: Issue; message?: string }
  | { type: 'toast'; level: ToastLevel; message: string };

export type BoardToHost =
  | { type: 'ready' }
  | { type: 'refresh' }
  | { type: 'selectSprint'; sprintId: number }
  | { type: 'setFilters'; ids: number[] }
  | { type: 'moveCard'; key: string; column: number; transitionId?: string }
  | { type: 'submitTransition'; key: string; transitionId: string; values: FormValues; comment: string }
  | { type: 'cancelTransition'; key: string }
  | { type: 'openTicket'; key: string }
  | { type: 'openBacklog' }
  | { type: 'openInBrowser'; key: string };

export interface TicketView {
  issue: IssueDetail;
  transitions: Transition[];
  priorities: Priority[];
  sprints: Sprint[];
  me?: JiraUser;
  site: string;
}

export type HostToTicket =
  | { type: 'loading' }
  | { type: 'error'; message: string }
  | { type: 'init'; view: TicketView }
  | { type: 'history'; entries: HistoryEntry[] }
  | { type: 'historyError'; message: string }
  | { type: 'users'; seq: number; users: JiraUser[] }
  | { type: 'transitionForm'; request: TransitionRequest }
  | { type: 'saving'; on: boolean }
  | { type: 'toast'; level: ToastLevel; message: string };

export type TicketPatch =
  | { field: 'summary'; value: string }
  | { field: 'description'; value: string }
  | { field: 'assignee'; value: string }
  | { field: 'priority'; value: string }
  | { field: 'points'; value: number | null }
  | { field: 'labels'; value: string[] }
  | { field: 'sprint'; value: number | 'none' };

export type TicketToHost =
  | { type: 'ready' }
  | { type: 'refresh' }
  | { type: 'patch'; patch: TicketPatch }
  | { type: 'selectTransition'; transitionId: string }
  | { type: 'submitTransition'; transitionId: string; values: FormValues; comment: string }
  | { type: 'searchUsers'; seq: number; query: string }
  | { type: 'addComment'; markdown: string }
  | { type: 'loadHistory' }
  | { type: 'openTicket'; key: string }
  | { type: 'openInBrowser' };

export interface BacklogSection {
  sprint?: Sprint;
  issues: Issue[];
}

export interface BacklogView {
  board: BoardRef;
  sections: BacklogSection[];
  backlog: Issue[];
  site: string;
}

export type HostToBacklog =
  | { type: 'loading'; message: string }
  | { type: 'error'; message: string }
  | { type: 'init'; view: BacklogView }
  | { type: 'moveResult'; key: string; ok: boolean; message?: string }
  | { type: 'issues'; issues: Issue[] }
  | { type: 'toast'; level: ToastLevel; message: string };

export type BacklogToHost =
  | { type: 'ready' }
  | { type: 'refresh' }
  | { type: 'moveToSprint'; key: string; sprintId: number | null }
  | { type: 'openTicket'; key: string }
  | { type: 'openInBrowser'; key: string };

const MAX_TEXT = 200_000;
const isRecord = (value: unknown): value is Record<string, unknown> =>
  typeof value === 'object' && value !== null && !Array.isArray(value);
const isText = (value: unknown, max = MAX_TEXT): value is string =>
  typeof value === 'string' && value.length <= max;
export const isIssueKey = (value: unknown): value is string =>
  typeof value === 'string' && /^[A-Z][A-Z0-9_]{0,30}-\d{1,9}$/.test(value);
const isIndex = (value: unknown): value is number =>
  Number.isInteger(value) && (value as number) >= 0 && (value as number) < 1000;
const isId = (value: unknown): value is number => Number.isSafeInteger(value) && (value as number) > 0;
const isTransitionId = (value: unknown): value is string =>
  typeof value === 'string' && /^\d{1,10}$/.test(value);
const isFormValues = (value: unknown): value is FormValues =>
  isRecord(value) &&
  Object.entries(value).every(
    ([name, v]) =>
      name.length <= 200 &&
      (isText(v, 10_000) || (Array.isArray(v) && v.length <= 100 && v.every((item) => isText(item, 1000)))),
  );

const isPoints = (v: unknown): boolean =>
  v === null || (typeof v === 'number' && Number.isFinite(v) && v >= 0 && v < 10_000);
const isLabels = (v: unknown): boolean =>
  Array.isArray(v) && v.length <= 100 && v.every((l) => isText(l, 255) && /^\S+$/.test(l));

const PATCH_VALUES: Record<TicketPatch['field'], (v: unknown) => boolean> = {
  summary: (v) => isText(v, 1000) && v.trim() !== '',
  description: (v) => isText(v),
  assignee: (v) => isText(v, 200) && v !== '',
  priority: (v) => isText(v, 200) && v !== '',
  points: isPoints,
  labels: isLabels,
  sprint: (v) => v === 'none' || isId(v),
};

function parsePatch(value: unknown): TicketPatch | undefined {
  if (!isRecord(value) || typeof value.field !== 'string') return undefined;
  if (!Object.hasOwn(PATCH_VALUES, value.field)) return undefined;
  const valid = PATCH_VALUES[value.field as TicketPatch['field']];
  return valid(value.value) ? ({ field: value.field, value: value.value } as TicketPatch) : undefined;
}

export function parseBoardMessage(raw: unknown): BoardToHost | undefined {
  if (!isRecord(raw)) return undefined;
  switch (raw.type) {
    case 'ready':
    case 'refresh':
    case 'openBacklog':
      return { type: raw.type };
    case 'selectSprint':
      return isId(raw.sprintId) ? { type: 'selectSprint', sprintId: raw.sprintId } : undefined;
    case 'setFilters':
      return Array.isArray(raw.ids) && raw.ids.length <= 50 && raw.ids.every(isId)
        ? { type: 'setFilters', ids: raw.ids as number[] }
        : undefined;
    case 'moveCard':
      if (!isIssueKey(raw.key) || !isIndex(raw.column)) return undefined;
      if (raw.transitionId === undefined) return { type: 'moveCard', key: raw.key, column: raw.column };
      return isTransitionId(raw.transitionId)
        ? { type: 'moveCard', key: raw.key, column: raw.column, transitionId: raw.transitionId }
        : undefined;
    case 'submitTransition':
      return isIssueKey(raw.key) &&
        isTransitionId(raw.transitionId) &&
        isFormValues(raw.values) &&
        isText(raw.comment)
        ? {
            type: 'submitTransition',
            key: raw.key,
            transitionId: raw.transitionId,
            values: raw.values,
            comment: raw.comment,
          }
        : undefined;
    case 'cancelTransition':
    case 'openTicket':
    case 'openInBrowser':
      return isIssueKey(raw.key) ? { type: raw.type, key: raw.key } : undefined;
    default:
      return undefined;
  }
}

export function parseTicketMessage(raw: unknown): TicketToHost | undefined {
  if (!isRecord(raw)) return undefined;
  switch (raw.type) {
    case 'ready':
    case 'refresh':
    case 'loadHistory':
    case 'openInBrowser':
      return { type: raw.type };
    case 'patch': {
      const patch = parsePatch(raw.patch);
      return patch ? { type: 'patch', patch } : undefined;
    }
    case 'selectTransition':
      return isTransitionId(raw.transitionId)
        ? { type: 'selectTransition', transitionId: raw.transitionId }
        : undefined;
    case 'submitTransition':
      return isTransitionId(raw.transitionId) && isFormValues(raw.values) && isText(raw.comment)
        ? {
            type: 'submitTransition',
            transitionId: raw.transitionId,
            values: raw.values,
            comment: raw.comment,
          }
        : undefined;
    default:
      return parseTicketTextMessage(raw);
  }
}

function parseTicketTextMessage(raw: Record<string, unknown>): TicketToHost | undefined {
  switch (raw.type) {
    case 'searchUsers':
      return Number.isInteger(raw.seq) && isText(raw.query, 200) && raw.query.trim() !== ''
        ? { type: 'searchUsers', seq: raw.seq as number, query: raw.query }
        : undefined;
    case 'addComment':
      return isText(raw.markdown) && raw.markdown.trim() !== ''
        ? { type: 'addComment', markdown: raw.markdown }
        : undefined;
    case 'openTicket':
      return isIssueKey(raw.key) ? { type: 'openTicket', key: raw.key } : undefined;
    default:
      return undefined;
  }
}

export function parseBacklogMessage(raw: unknown): BacklogToHost | undefined {
  if (!isRecord(raw)) return undefined;
  switch (raw.type) {
    case 'ready':
    case 'refresh':
      return { type: raw.type };
    case 'moveToSprint':
      return isIssueKey(raw.key) && (raw.sprintId === null || isId(raw.sprintId))
        ? { type: 'moveToSprint', key: raw.key, sprintId: raw.sprintId }
        : undefined;
    case 'openTicket':
    case 'openInBrowser':
      return isIssueKey(raw.key) ? { type: raw.type, key: raw.key } : undefined;
    default:
      return undefined;
  }
}

export const SWIMLANES: readonly Swimlane[] = ['none', 'epic', 'assignee'];
