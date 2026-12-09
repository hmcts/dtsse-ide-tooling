export interface JiraUser {
  accountId: string;
  displayName: string;
  email?: string;
}

export interface StatusRef {
  id: string;
  name: string;
  category: string;
}

export interface SprintRef {
  id: number;
  name: string;
  state: string;
}

export interface ParentRef {
  key: string;
  summary: string;
  type?: string;
  epic: boolean;
}

export interface Issue {
  key: string;
  id: string;
  summary: string;
  type: { name: string; subtask: boolean };
  status: StatusRef;
  priority?: { id: string; name: string };
  assignee?: JiraUser;
  points?: number;
  labels: string[];
  parent?: ParentRef;
  sprints: SprintRef[];
  updated: string;
}

export interface Sprint {
  id: number;
  name: string;
  state: 'active' | 'future' | 'closed';
  startDate?: string;
  endDate?: string;
  goal?: string;
}

export interface BoardColumn {
  name: string;
  statusIds: string[];
  statusNames: string[];
  max?: number;
  min?: number;
}

export interface BoardConfig {
  id: number;
  name: string;
  type: 'scrum' | 'kanban';
  projectKey?: string;
  filterJql: string;
  pointsField?: string;
  columns: BoardColumn[];
}

export interface QuickFilter {
  id: number;
  name: string;
  jql: string;
  description?: string;
}

export interface AllowedValue {
  id: string;
  label: string;
}

export interface TransitionField {
  id: string;
  name: string;
  required: boolean;
  schemaType: string;
  itemsType?: string;
  allowed: AllowedValue[];
}

export interface Transition {
  id: string;
  name: string;
  toName: string;
  category: string;
  fields: TransitionField[];
}

export interface Comment {
  id: string;
  author: JiraUser;
  created: string;
  updated: string;
  bodyHtml: string;
  bodyMarkdown: string;
}

export interface ChangeItem {
  field: string;
  from?: string;
  to?: string;
}

export interface HistoryEntry {
  id: string;
  author: JiraUser;
  created: string;
  items: ChangeItem[];
}

export interface IssueLink {
  direction: string;
  type: string;
  key: string;
  summary: string;
  status: string;
}

export interface IssueDetail extends Issue {
  descriptionHtml: string;
  descriptionMarkdown: string;
  /** False when the description holds content that markdown cannot carry, so editing it here would lose data. */
  descriptionEditable: boolean;
  reporter?: JiraUser;
  links: IssueLink[];
  subtasks: { key: string; summary: string; status: string }[];
  comments: Comment[];
}

export interface BoardRef {
  id: number;
  name: string;
  type: string;
  projectKey?: string;
}

export interface Priority {
  id: string;
  name: string;
}

export type Swimlane = 'none' | 'epic' | 'assignee';
