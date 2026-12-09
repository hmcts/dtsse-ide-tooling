import * as vscode from 'vscode';
import { errorText } from '../core/errors';
import { browseUrl } from '../core/format';
import type { IssuePatch } from '../core/jiraApi';
import {
  type HostToTicket,
  parseTicketMessage,
  type TicketPatch,
  type TicketToHost,
  type TicketView,
} from '../core/messages';
import { VersionedCache } from '../core/poll';
import {
  fieldArgs,
  formFields,
  missingRequired,
  needsForm,
  unsupportedRequired,
} from '../core/transitionForm';
import type { IssueDetail, Priority, Sprint, Transition } from '../core/types';
import { WebviewHost } from './panel';
import type { JiraService } from './service';

interface Dependencies {
  context: vscode.ExtensionContext;
  service: JiraService;
  remember: (key: string) => void;
  sprintsFor: (key: string, boardId: number | undefined) => Promise<Sprint[]>;
}

const details = new VersionedCache<IssueDetail>();

export function toPatch(patch: TicketPatch): IssuePatch {
  switch (patch.field) {
    case 'summary':
      return { summary: patch.value };
    case 'description':
      return { descriptionMarkdown: patch.value };
    case 'assignee':
      return { assignee: patch.value };
    case 'priority':
      return { priority: patch.value };
    case 'points':
      return { points: patch.value };
    case 'labels':
      return { labels: patch.value };
    case 'sprint':
      return { sprint: patch.value };
  }
}

export class TicketPanels {
  private readonly sessions = new Map<string, TicketSession>();

  constructor(private readonly deps: Dependencies) {}

  open(key: string, boardId?: number): void {
    const existing = this.sessions.get(key);
    if (existing) {
      existing.host.panel.reveal();
      return;
    }
    const session = new TicketSession(this.deps, key, boardId, (k, b) => this.open(k, b));
    this.sessions.set(key, session);
    session.host.onDidDispose(() => this.sessions.delete(key));
  }

  dispose(): void {
    for (const session of [...this.sessions.values()]) session.dispose();
  }
}

class TicketSession {
  readonly host: WebviewHost<TicketToHost, HostToTicket>;
  private priorities: Priority[] | undefined;
  private transitions: Transition[] = [];
  private forms = new Map<string, Transition>();
  private detail: IssueDetail | undefined;
  private remembered = false;

  constructor(
    private readonly deps: Dependencies,
    private readonly key: string,
    private readonly boardId: number | undefined,
    private readonly openOther: (key: string, boardId: number | undefined) => void,
  ) {
    this.host = new WebviewHost<TicketToHost, HostToTicket>(deps.context, deps.service.output, {
      viewType: 'hmctsBoards.ticket',
      title: key,
      script: 'ticket.js',
      parse: parseTicketMessage,
      onMessage: (message) => this.handle(message),
    });
  }

  private get api() {
    return this.deps.service.api;
  }

  private async handle(message: TicketToHost): Promise<void> {
    switch (message.type) {
      case 'ready':
        return this.load(false);
      case 'refresh':
        return this.load(true);
      case 'patch':
        return this.save(message.patch);
      case 'selectTransition':
        return this.selectTransition(message.transitionId);
      case 'submitTransition':
        return this.submitTransition(message.transitionId, message.values, message.comment);
      case 'searchUsers': {
        const users = await this.deps.service
          .guard('users', () => this.api.searchUsers(message.query))
          .catch(() => []);
        return this.host.post({ type: 'users', seq: message.seq, users });
      }
      case 'addComment':
        return this.mutate(() => this.api.addComment(this.key, message.markdown));
      case 'loadHistory': {
        try {
          const entries = await this.deps.service.guard('history', () => this.api.history(this.key));
          return this.host.post({ type: 'history', entries });
        } catch (error) {
          return this.host.post({ type: 'historyError', message: errorText(error) });
        }
      }
      case 'openTicket':
        return this.openOther(message.key, this.boardId);
      case 'openInBrowser':
        void vscode.env.openExternal(vscode.Uri.parse(browseUrl(this.deps.service.site, this.key)));
    }
  }

  private async load(force: boolean): Promise<void> {
    this.host.post({ type: 'loading' });
    try {
      const { service } = this.deps;
      const pointsField = this.api.pointsFieldFor(this.boardId);
      const [current] = await service.guard('ticket', () =>
        this.api.query(`key = ${this.key}`, { max: 1, pointsField }),
      );
      if (!current) throw new Error(`${this.key} was not found.`);
      const version = `${current.updated}|${pointsField}`;
      const cached = force ? undefined : details.get(this.key, version);
      const [detail, transitions, priorities, me] = await service.guard('ticket', () =>
        Promise.all([
          cached ? Promise.resolve(cached) : this.api.issue(this.key, pointsField),
          this.api.transitions(this.key),
          this.priorities ? Promise.resolve(this.priorities) : this.api.priorities(),
          service.currentUser(),
        ]),
      );
      details.set(this.key, version, detail);
      this.detail = detail;
      this.transitions = transitions;
      this.priorities = priorities;
      this.host.setTitle(`${detail.key}: ${detail.summary}`.slice(0, 60));
      const view: TicketView = {
        issue: detail,
        transitions,
        priorities,
        sprints: await this.deps.sprintsFor(this.key, this.boardId).catch(() => []),
        me,
        site: service.site,
      };
      this.host.post({ type: 'init', view });
      if (!this.remembered) {
        this.remembered = true;
        this.deps.remember(this.key);
      }
    } catch (error) {
      this.host.post({ type: 'error', message: errorText(error) });
    }
  }

  private async mutate(change: () => Promise<void>): Promise<void> {
    this.host.post({ type: 'saving', on: true });
    try {
      await this.deps.service.guard('ticket', change);
      details.delete(this.key);
      await this.load(true);
      this.host.post({ type: 'toast', level: 'info', message: 'Saved' });
    } catch (error) {
      this.host.post({ type: 'saving', on: false });
      this.host.post({ type: 'toast', level: 'error', message: errorText(error) });
    }
  }

  private save(patch: TicketPatch): Promise<void> {
    return this.mutate(() =>
      this.api.update(this.key, toPatch(patch), this.api.pointsFieldFor(this.boardId)),
    );
  }

  private async selectTransition(transitionId: string): Promise<void> {
    const transition = this.transitions.find((t) => t.id === transitionId);
    if (!transition) return;
    if (!needsForm(transition)) return this.mutate(() => this.api.transition(this.key, transition.id));
    const fields = formFields(transition);
    this.forms.set(transition.id, transition);
    this.host.post({
      type: 'transitionForm',
      request: {
        key: this.key,
        transitionId: transition.id,
        title: `${this.key}: ${transition.name}`,
        fields,
        blocked: unsupportedRequired(fields).map((f) => f.label),
      },
    });
  }

  private async submitTransition(
    transitionId: string,
    values: Record<string, string | string[]>,
    comment: string,
  ): Promise<void> {
    const transition = this.forms.get(transitionId);
    if (!transition) return;
    const fields = formFields(transition);
    const missing = missingRequired(fields, values);
    if (missing.length > 0) {
      this.host.post({
        type: 'toast',
        level: 'error',
        message: `Fill in ${missing.map((f) => f.label).join(', ')}.`,
      });
      return;
    }
    this.forms.delete(transitionId);
    await this.mutate(() =>
      this.api.transition(this.key, transition.id, {
        fieldArgs: fieldArgs(fields, values),
        commentMarkdown: comment,
      }),
    );
  }

  dispose(): void {
    this.host.dispose();
  }
}
