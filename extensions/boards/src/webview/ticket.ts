import type { HostToTicket, TicketPatch, TicketToHost, TicketView } from '../core/messages';
import { once } from '../core/once';
import type { HistoryEntry, JiraUser } from '../core/types';
import {
  avatar,
  errorView,
  formatDate,
  getApi,
  priorityBadge,
  showToast,
  transitionDialog,
  typeIcon,
} from './common';
import { el, mount } from './dom';

const api = getApi<TicketToHost>();
const send = (message: TicketToHost) => api.postMessage(message);
const root = document.getElementById('app') as HTMLElement;

type Tab = 'comments' | 'history';

let view: TicketView | undefined;
let notice: { text: string; error: boolean } | undefined = { text: 'Loading the ticket', error: false };
let tab: Tab = 'comments';
let history: HistoryEntry[] | undefined;
let historyError: string | undefined;
let editingDescription = false;
let editingSummary = false;
let saving = false;
let users: JiraUser[] = [];
let userSeq = 0;
let userTimer: ReturnType<typeof setTimeout> | undefined;
let draftDescription = '';
let draftComment = '';

const patch = (value: TicketPatch) => send({ type: 'patch', patch: value });

function refresh(): void {
  notice = view ? undefined : { text: 'Loading the ticket', error: false };
  render();
  send({ type: 'refresh' });
}

function render(): void {
  if (notice?.error) return mount(root, errorView(notice.text, refresh));
  if (notice) return mount(root, el('div', { class: 'muted', role: 'status' }, notice.text));
  if (!view) return;
  const { issue } = view;

  const open = el('button', { type: 'button', class: 'link' }, 'Open in Browser');
  open.addEventListener('click', () => send({ type: 'openInBrowser' }));
  const refreshButton = el('button', { type: 'button', class: 'link' }, 'Refresh');
  refreshButton.addEventListener('click', refresh);
  const crumbs = el(
    'div',
    { class: 'crumbs' },
    typeIcon(issue.type),
    el('span', { class: 'key' }, issue.key),
  );
  if (issue.parent) {
    const parent = el(
      'button',
      { type: 'button', class: 'link' },
      `${issue.parent.key} ${issue.parent.summary}`,
    );
    parent.addEventListener('click', () =>
      send({ type: 'openTicket', key: (issue.parent as { key: string }).key }),
    );
    crumbs.prepend(parent, el('span', { class: 'muted' }, '/'));
  }
  crumbs.append(
    el('span', { class: 'grow' }),
    ...(saving ? [el('span', { class: 'spinner', role: 'status', 'aria-label': 'Saving' })] : []),
    refreshButton,
    open,
  );

  const main = el('div', {}, crumbs, summaryBlock(), descriptionBlock(), relatedBlock(), tabsBlock());
  mount(root, el('div', { class: 'ticket' }, main, sidebar()));
}

function summaryBlock(): HTMLElement {
  const issue = (view as TicketView).issue;
  if (!editingSummary) {
    const title = el('h1', { tabindex: '0', title: 'Click to edit' }, issue.summary);
    const edit = () => {
      editingSummary = true;
      render();
      (document.getElementById('summary-input') as HTMLInputElement | null)?.select();
    };
    title.addEventListener('click', edit);
    title.addEventListener('keydown', (event) => {
      if (event.key === 'Enter') edit();
    });
    return title;
  }
  const input = el('input', {
    id: 'summary-input',
    type: 'text',
    value: issue.summary,
    'aria-label': 'Summary',
  });
  input.style.width = '100%';
  const finish = once((save: boolean) => {
    editingSummary = false;
    const value = input.value.trim();
    if (save && value && value !== issue.summary) patch({ field: 'summary', value });
    else render();
  });
  input.addEventListener('keydown', (event) => {
    if (event.key === 'Enter') finish(true);
    if (event.key === 'Escape') finish(false);
  });
  input.addEventListener('blur', () => finish(true));
  queueMicrotask(() => input.focus());
  return input;
}

function descriptionBlock(): HTMLElement {
  const issue = (view as TicketView).issue;
  const head = el('h3', {}, 'Description');
  if (editingDescription) {
    const area = el('textarea', { rows: '12', 'aria-label': 'Description (markdown)' });
    area.value = draftDescription;
    area.addEventListener('input', () => {
      draftDescription = area.value;
    });
    const save = el('button', { type: 'button', class: 'primary' }, 'Save');
    const cancel = el('button', { type: 'button' }, 'Cancel');
    save.addEventListener('click', () => {
      editingDescription = false;
      patch({ field: 'description', value: draftDescription });
    });
    cancel.addEventListener('click', () => {
      editingDescription = false;
      render();
    });
    return el(
      'div',
      {},
      head,
      el(
        'div',
        { class: 'muted' },
        'Markdown. Formatting the ticket markdown cannot hold is flattened when you save.',
      ),
      area,
      el('div', { class: 'actions' }, cancel, save),
    );
  }
  const rendered = el('div', {
    class: 'desc rendered',
    tabindex: '0',
    title: issue.descriptionEditable ? 'Click to edit' : undefined,
  });
  rendered.innerHTML = issue.descriptionHtml || '<p class="muted">Add a description</p>';
  if (!issue.descriptionEditable) {
    const open = el('button', { type: 'button', class: 'link' }, 'Open in Browser');
    open.addEventListener('click', () => send({ type: 'openInBrowser' }));
    return el(
      'div',
      {},
      head,
      rendered,
      el('div', { class: 'muted' }, 'This description has content that cannot be edited here. ', open),
    );
  }
  const edit = (event: Event) => {
    if ((event.target as HTMLElement).closest('a')) return;
    draftDescription = issue.descriptionMarkdown;
    editingDescription = true;
    render();
  };
  rendered.addEventListener('click', edit);
  rendered.addEventListener('keydown', (event) => {
    if (event.key === 'Enter') edit(event);
  });
  return el('div', {}, head, rendered);
}

function relatedBlock(): HTMLElement {
  const { issue } = view as TicketView;
  const wrap = el('div', {});
  const entry = (prefix: string, key: string, text: string, status: string) => {
    const button = el('button', { type: 'button', class: 'link' }, key);
    button.addEventListener('click', () => send({ type: 'openTicket', key }));
    return el(
      'li',
      {},
      prefix && el('span', { class: 'muted' }, `${prefix} `),
      button,
      ` ${text} `,
      el('span', { class: 'lozenge' }, status),
    );
  };
  if (issue.subtasks.length > 0) {
    wrap.append(
      el('h3', {}, 'Subtasks'),
      el('ul', { class: 'linklist' }, ...issue.subtasks.map((s) => entry('', s.key, s.summary, s.status))),
    );
  }
  if (issue.links.length > 0) {
    wrap.append(
      el('h3', {}, 'Linked work'),
      el(
        'ul',
        { class: 'linklist' },
        ...issue.links.map((l) => entry(l.direction, l.key, l.summary, l.status)),
      ),
    );
  }
  return wrap;
}

function tabsBlock(): HTMLElement {
  const bar = el('div', { class: 'tabs', role: 'tablist' });
  for (const [id, label] of [
    ['comments', `Comments (${(view as TicketView).issue.comments.length})`],
    ['history', 'History'],
  ] as const) {
    const button = el(
      'button',
      { type: 'button', role: 'tab', class: tab === id ? 'on' : '', 'aria-selected': String(tab === id) },
      label,
    );
    button.addEventListener('click', () => {
      tab = id;
      if (id === 'history' && !history) send({ type: 'loadHistory' });
      render();
    });
    bar.append(button);
  }
  return el('div', {}, bar, tab === 'comments' ? commentsPanel() : historyPanel());
}

function commentsPanel(): HTMLElement {
  const { issue } = view as TicketView;
  const wrap = el('div', {});
  const area = el('textarea', {
    rows: '4',
    placeholder: 'Add a comment (markdown)',
    'aria-label': 'New comment',
  });
  area.value = draftComment;
  area.addEventListener('input', () => {
    draftComment = area.value;
  });
  const add = el('button', { type: 'button', class: 'primary' }, 'Comment');
  add.addEventListener('click', () => {
    const markdown = draftComment.trim();
    if (!markdown) return;
    draftComment = '';
    send({ type: 'addComment', markdown });
  });
  wrap.append(el('div', { class: 'field' }, area, el('div', { class: 'actions' }, add)));
  for (const comment of [...issue.comments].reverse()) {
    const body = el('div', { class: 'desc' });
    body.innerHTML = comment.bodyHtml;
    wrap.append(
      el(
        'div',
        { class: 'comment' },
        avatar(comment.author),
        el(
          'div',
          { class: 'body' },
          el(
            'div',
            {},
            el('span', { class: 'who' }, comment.author.displayName),
            el('span', { class: 'muted' }, ` ${formatDate(comment.created)}`),
          ),
          body,
        ),
      ),
    );
  }
  if (issue.comments.length === 0) wrap.append(el('div', { class: 'muted' }, 'No comments yet'));
  return wrap;
}

function historyPanel(): HTMLElement {
  if (historyError !== undefined) {
    const retry = el('button', { type: 'button', class: 'link' }, 'Retry');
    retry.addEventListener('click', () => {
      historyError = undefined;
      send({ type: 'loadHistory' });
      render();
    });
    return el('div', { class: 'error' }, `Could not load the history: ${historyError} `, retry);
  }
  if (!history) return el('div', { class: 'muted' }, 'Loading the history');
  if (history.length === 0) return el('div', { class: 'muted' }, 'No changes recorded');
  return el(
    'div',
    {},
    ...history.map((entry) =>
      el(
        'div',
        { class: 'history-entry' },
        el(
          'div',
          {},
          el('span', { class: 'who' }, entry.author.displayName),
          el('span', { class: 'muted' }, ` ${formatDate(entry.created)}`),
        ),
        el(
          'ul',
          { class: 'linklist' },
          ...entry.items.map((item) =>
            el(
              'li',
              {},
              `${item.field}: `,
              el('span', { class: 'muted' }, item.from || 'none'),
              ' → ',
              item.to || 'none',
            ),
          ),
        ),
      ),
    ),
  );
}

function suggestionsElement(): HTMLElement {
  const node = el('div', { id: 'suggest', class: 'suggest', hidden: users.length === 0 });
  for (const user of users) {
    const choice = el(
      'button',
      { type: 'button' },
      `${user.displayName}${user.email ? ` (${user.email})` : ''}`,
    );
    choice.addEventListener('click', () => {
      users = [];
      patch({ field: 'assignee', value: user.accountId });
    });
    node.append(choice);
  }
  return node;
}

function field(label: string, ...content: (Node | string)[]): HTMLElement {
  return el('div', { class: 'field' }, el('span', { class: 'label' }, label), ...content);
}

function sidebar(): HTMLElement {
  const { issue, transitions, priorities, sprints, me } = view as TicketView;

  const status = el(
    'select',
    { 'aria-label': 'Status' },
    el('option', { value: '', selected: true }, issue.status.name),
  );
  for (const t of transitions)
    status.append(
      el('option', { value: t.id }, `${t.toName}${t.fields.some((f) => f.required) ? '...' : ''}`),
    );
  status.addEventListener('change', () => {
    if (status.value) send({ type: 'selectTransition', transitionId: status.value });
  });

  const assignee = el(
    'div',
    {},
    el('div', {}, avatar(issue.assignee), ` ${issue.assignee?.displayName ?? 'Unassigned'}`),
  );
  const mine = el('button', { type: 'button', class: 'link' }, 'Assign to me');
  mine.addEventListener('click', () => patch({ field: 'assignee', value: 'me' }));
  const none = el('button', { type: 'button', class: 'link' }, 'Unassign');
  none.addEventListener('click', () => patch({ field: 'assignee', value: 'none' }));
  const search = el('input', { type: 'search', placeholder: 'Search people', 'aria-label': 'Search people' });
  const suggestions = suggestionsElement();
  search.addEventListener('input', () => {
    clearTimeout(userTimer);
    const query = search.value.trim();
    if (!query) return;
    userTimer = setTimeout(() => send({ type: 'searchUsers', seq: ++userSeq, query }), 250);
  });
  assignee.append(
    el(
      'div',
      { class: 'row' },
      ...(me && issue.assignee?.accountId !== me.accountId ? [mine] : []),
      ...(issue.assignee ? [none] : []),
    ),
    search,
    suggestions,
  );

  const priority = el('select', { 'aria-label': 'Priority' });
  for (const p of priorities)
    priority.append(el('option', { value: p.name, selected: p.name === issue.priority?.name }, p.name));
  priority.addEventListener('change', () => patch({ field: 'priority', value: priority.value }));

  const points = el('input', {
    type: 'number',
    min: '0',
    step: '0.5',
    value: issue.points === undefined ? '' : String(issue.points),
    'aria-label': 'Story points',
  });
  points.addEventListener('change', () =>
    patch({ field: 'points', value: points.value === '' ? null : Number(points.value) }),
  );

  const labels = el('input', {
    type: 'text',
    value: issue.labels.join(' '),
    placeholder: 'space separated',
    'aria-label': 'Labels',
  });
  labels.addEventListener('change', () =>
    patch({ field: 'labels', value: labels.value.split(/\s+/).filter(Boolean) }),
  );

  const current = issue.sprints.find((s) => s.state === 'active') ?? issue.sprints[issue.sprints.length - 1];
  let sprint: HTMLElement;
  if (sprints.length > 0) {
    const select = el(
      'select',
      { 'aria-label': 'Sprint' },
      el('option', { value: 'none', selected: !current }, 'None'),
    );
    if (current && !sprints.some((s) => s.id === current.id))
      select.append(el('option', { value: String(current.id), selected: true }, current.name));
    for (const s of sprints)
      select.append(el('option', { value: String(s.id), selected: s.id === current?.id }, s.name));
    select.addEventListener('change', () =>
      patch({ field: 'sprint', value: select.value === 'none' ? 'none' : Number(select.value) }),
    );
    sprint = select;
  } else sprint = el('span', {}, current?.name ?? 'None');

  return el(
    'div',
    { class: 'side' },
    field('Status', el('span', { class: `lozenge cat-${issue.status.category}` }, issue.status.name), status),
    field('Assignee', assignee),
    field('Priority', priority),
    field('Story points', points),
    field('Labels', labels),
    field('Sprint', sprint),
    field('Reporter', issue.reporter?.displayName ?? 'None'),
    field('Updated', formatDate(issue.updated)),
  );
}

window.addEventListener('message', (event: MessageEvent<HostToTicket>) => {
  if (!event.origin.startsWith('vscode-webview://')) return;
  const message = event.data;
  switch (message.type) {
    case 'loading':
      notice = view ? undefined : { text: 'Loading the ticket', error: false };
      saving = true;
      return render();
    case 'error':
      notice = { text: message.message, error: true };
      return render();
    case 'init':
      view = message.view;
      notice = undefined;
      saving = false;
      history = undefined;
      historyError = undefined;
      users = [];
      if (tab === 'history') send({ type: 'loadHistory' });
      return render();
    case 'history':
      history = message.entries;
      historyError = undefined;
      return render();
    case 'historyError':
      historyError = message.message;
      return render();
    case 'users':
      if (message.seq === userSeq) {
        users = message.users;
        document.getElementById('suggest')?.replaceWith(suggestionsElement());
      }
      return;
    case 'transitionForm': {
      const { request } = message;
      return transitionDialog(
        request,
        (values, comment) =>
          send({ type: 'submitTransition', transitionId: request.transitionId, values, comment }),
        () => render(),
      );
    }
    case 'saving':
      saving = message.on;
      return render();
    case 'toast':
      return showToast(message.level, message.message);
  }
});

render();
send({ type: 'ready' });
