import { BacklogModel } from '../core/backlog';
import { cardContextJson } from '../core/cardContext';
import type { BacklogToHost, BacklogView, HostToBacklog } from '../core/messages';
import type { Issue } from '../core/types';
import { avatar, errorView, getApi, priorityBadge, showToast, typeIcon } from './common';
import { el, mount } from './dom';

const api = getApi<BacklogToHost>();
const send = (message: BacklogToHost) => api.postMessage(message);
const root = document.getElementById('app') as HTMLElement;

let view: BacklogView | undefined;
let model: BacklogModel | undefined;
let notice: { text: string; error: boolean } | undefined = { text: 'Loading the backlog', error: false };
let dragKey: string | undefined;
let deferred = false;
const origins = new Map<string, number | null>();

function refresh(): void {
  notice = { text: 'Loading the backlog', error: false };
  render();
  send({ type: 'refresh' });
}

function render(): void {
  if (dragKey) {
    deferred = true;
    return;
  }
  deferred = false;
  if (notice?.error) return mount(root, errorView(notice.text, refresh));
  if (notice) return mount(root, el('div', { class: 'muted backlog-page', role: 'status' }, notice.text));
  if (!view || !model) return;
  const refreshButton = el('button', { type: 'button' }, 'Refresh');
  refreshButton.addEventListener('click', refresh);
  const page = el(
    'div',
    { class: 'backlog-page' },
    el('div', { class: 'row' }, el('h1', { class: 'grow' }, `${view.board.name} backlog`), refreshButton),
  );
  for (const section of model.sections) page.append(sectionElement(section.sprintId, section.issues));
  mount(root, page);
}

function sectionElement(sprintId: number | null, items: Issue[]): HTMLElement {
  const sprint = view?.sections.find((s) => s.sprint?.id === sprintId)?.sprint;
  const points = items.reduce((sum, issue) => sum + (issue.points ?? 0), 0);
  const title = sprint ? `${sprint.name} (${sprint.state})` : 'Backlog';
  const head = el(
    'div',
    { class: 'section-head' },
    el('h2', {}, title),
    el('span', { class: 'muted' }, `${items.length} issues, ${points} points`),
  );
  if (sprint?.goal) head.append(el('span', { class: 'goal' }, sprint.goal));
  const rows = el(
    'div',
    { class: 'rows' },
    ...(items.length ? items.map(row) : [el('div', { class: 'empty' }, 'Drag issues here')]),
  );
  const node = el('div', { class: 'section', 'data-sprint': String(sprintId) }, head, rows);
  node.addEventListener('dragover', (event) => {
    if (!dragKey) return;
    event.preventDefault();
    node.classList.add('over');
  });
  node.addEventListener('dragleave', (event) => {
    if (!node.contains(event.relatedTarget as Node | null)) node.classList.remove('over');
  });
  node.addEventListener('drop', (event) => {
    event.preventDefault();
    node.classList.remove('over');
    const key = dragKey;
    dragKey = undefined;
    if (key) moveTo(key, sprintId);
    if (deferred) render();
  });
  return node;
}

function row(issue: Issue): HTMLElement {
  const node = el(
    'div',
    {
      class: 'row-item',
      draggable: 'true',
      'data-key': issue.key,
      tabindex: '0',
      'data-vscode-context': cardContextJson({
        issueKey: issue.key,
        boardId: view?.board.id ?? 0,
        view: 'backlog',
      }),
    },
    typeIcon(issue.type),
    el('span', { class: 'key' }, issue.key),
    el('span', { class: 'summary', title: issue.summary }, issue.summary),
    issue.points !== undefined && el('span', { class: 'points' }, String(issue.points)),
    priorityBadge(issue.priority),
    el('span', { class: 'lozenge' }, issue.status.name),
    avatar(issue.assignee),
  );
  node.addEventListener('dragstart', (event) => {
    dragKey = issue.key;
    event.dataTransfer?.setData('text/plain', issue.key);
    node.classList.add('dragging');
  });
  node.addEventListener('dragend', () => {
    dragKey = undefined;
    node.classList.remove('dragging');
    if (deferred) render();
  });
  node.addEventListener('dblclick', () => send({ type: 'openTicket', key: issue.key }));
  node.addEventListener('keydown', (event) => {
    if (event.key === 'Enter') send({ type: 'openTicket', key: issue.key });
  });
  return node;
}

function moveTo(key: string, sprintId: number | null): void {
  const moved = model?.move(key, sprintId);
  if (!moved) return;
  origins.set(key, moved.from);
  render();
  send({ type: 'moveToSprint', key, sprintId });
}

window.addEventListener('message', (event: MessageEvent<HostToBacklog>) => {
  if (!event.origin.startsWith('vscode-webview://')) return;
  const message = event.data;
  switch (message.type) {
    case 'loading':
      notice = { text: message.message, error: false };
      return render();
    case 'error':
      notice = { text: message.message, error: true };
      return render();
    case 'init':
      view = message.view;
      model = new BacklogModel([
        ...view.sections.map((s) => ({ sprintId: s.sprint?.id ?? null, issues: s.issues })),
        { sprintId: null, issues: view.backlog },
      ]);
      origins.clear();
      notice = undefined;
      return render();
    case 'moveResult': {
      const from = origins.get(message.key);
      origins.delete(message.key);
      if (!message.ok && from !== undefined) {
        model?.move(message.key, from);
        showToast('error', message.message ?? 'The move failed.');
        render();
      }
      return;
    }
    case 'issues':
      for (const issue of message.issues) model?.replace(issue);
      return render();
    case 'toast':
      return showToast(message.level, message.message);
  }
});

render();
send({ type: 'ready' });
