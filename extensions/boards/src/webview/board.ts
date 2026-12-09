import { buildLanes, columnCounts, daysLeft, filterIssues, OptimisticMoves, wipState } from '../core/board';
import { cardContextJson } from '../core/cardContext';
import type { BoardToHost, BoardView, HostToBoard, TransitionRequest } from '../core/messages';
import type { BoardConfig, Issue, Swimlane } from '../core/types';
import { avatar, errorView, getApi, priorityBadge, showToast, transitionDialog, typeIcon } from './common';
import { el, mount } from './dom';

const api = getApi<BoardToHost>();
const send = (message: BoardToHost) => api.postMessage(message);
const root = document.getElementById('app') as HTMLElement;

let view: BoardView | undefined;
let config: BoardConfig | undefined;
const issues = new Map<string, Issue>();
const moves = new OptimisticMoves();
const syncing = new Set<string>();
const collapsed = new Set<string>();
let text = '';
let swimlane: Swimlane = 'none';
let dragKey: string | undefined;
let deferred = false;
let loading: string | undefined = 'Loading the board';
let failure: string | undefined;

function refresh(): void {
  failure = undefined;
  if (!view) loading = 'Loading the board';
  render();
  send({ type: 'refresh' });
}

const columnFor = (issue: Issue): number => (config ? moves.columnFor(config, issue) : -1);

function render(): void {
  if (dragKey) {
    deferred = true;
    return;
  }
  deferred = false;
  const focused = document.activeElement;
  const restore =
    focused instanceof HTMLInputElement && focused.id === 'filter-text' ? focused.selectionStart : undefined;
  if (failure) return mount(root, errorView(failure, refresh));
  if (!view || !config) return mount(root, el('div', { class: 'muted board-scroll' }, loading ?? ''));
  mount(root, page(view, config));
  if (restore !== undefined) {
    const input = document.getElementById('filter-text') as HTMLInputElement | null;
    input?.focus();
    input?.setSelectionRange(restore, restore);
  }
}

function page(current: BoardView, board: BoardConfig): HTMLElement {
  const visible = filterIssues([...issues.values()], text);
  const counts = columnCounts(board, visible, columnFor);
  const lanes = buildLanes(board, visible, swimlane, columnFor);
  const template = `repeat(${board.columns.length}, minmax(220px, 1fr))`;

  const headers = el(
    'div',
    { class: 'cols' },
    ...board.columns.map((column, index) => {
      const count = counts[index] ?? 0;
      const state = wipState(count, column);
      return el(
        'div',
        { class: 'col-head' },
        el('span', {}, column.name),
        el('span', { class: 'muted' }, String(count)),
        column.max !== undefined &&
          el('span', { class: `wip ${state}`, title: 'Maximum issues' }, `max ${column.max}`),
      );
    }),
  );
  headers.style.gridTemplateColumns = template;
  headers.style.position = 'sticky';
  headers.style.top = '0';
  headers.style.background = 'var(--vscode-editor-background)';
  headers.style.zIndex = '2';

  const body = el('div', { class: 'board-scroll' }, headers);
  for (const lane of lanes) {
    const isCollapsed = collapsed.has(lane.id);
    if (swimlane !== 'none') {
      const total = lane.cells.reduce((sum, cell) => sum + cell.length, 0);
      const title = el(
        'div',
        { class: 'lane-title', role: 'button', tabindex: '0' },
        `${isCollapsed ? '▸' : '▾'} ${lane.label} `,
        el('span', { class: 'muted' }, `(${total})`),
      );
      const toggle = () => {
        if (collapsed.has(lane.id)) collapsed.delete(lane.id);
        else collapsed.add(lane.id);
        render();
      };
      title.addEventListener('click', toggle);
      title.addEventListener('keydown', (event) => {
        if (event.key === 'Enter' || event.key === ' ') toggle();
      });
      body.append(title);
    }
    if (isCollapsed) continue;
    const cols = el('div', { class: 'cols' });
    cols.style.gridTemplateColumns = template;
    lane.cells.forEach((cell, index) => cols.append(cellElement(cell, index, board)));
    body.append(cols);
  }

  return el('div', { class: 'board-page' }, header(current), body);
}

function header(current: BoardView): HTMLElement {
  const sprint = current.sprints.find((s) => s.id === current.sprintId);
  const left = daysLeft(sprint?.endDate, new Date());

  const sprintRow = el('div', { class: 'row' });
  if (current.sprints.length > 0) {
    const select = el('select', { 'aria-label': 'Sprint' });
    for (const s of current.sprints)
      select.append(
        el('option', { value: String(s.id), selected: s.id === current.sprintId }, `${s.name} (${s.state})`),
      );
    select.addEventListener('change', () => {
      loading = 'Loading the sprint';
      send({ type: 'selectSprint', sprintId: Number(select.value) });
    });
    sprintRow.append(select);
  }
  if (sprint?.state === 'active' && left !== undefined)
    sprintRow.append(el('span', { class: 'muted' }, `${left} day${left === 1 ? '' : 's'} left`));
  if (sprint?.goal) sprintRow.append(el('span', { class: 'goal' }, `Goal: ${sprint.goal}`));
  sprintRow.append(el('span', { class: 'grow' }));
  if (current.board.type === 'scrum') {
    const backlog = el('button', { type: 'button' }, 'Backlog');
    backlog.addEventListener('click', () => send({ type: 'openBacklog' }));
    sprintRow.append(backlog);
  }
  const refreshButton = el('button', { type: 'button', title: 'Refresh the board' }, 'Refresh');
  refreshButton.addEventListener('click', refresh);
  sprintRow.append(refreshButton);

  const filterInput = el('input', {
    id: 'filter-text',
    type: 'search',
    placeholder: 'Filter cards',
    value: text,
    'aria-label': 'Filter cards',
  });
  filterInput.addEventListener('input', () => {
    text = filterInput.value;
    render();
  });
  const lane = el('select', { 'aria-label': 'Swimlanes' });
  for (const [value, label] of [
    ['none', 'No swimlanes'],
    ['epic', 'Swimlanes: epic'],
    ['assignee', 'Swimlanes: assignee'],
  ] as const) {
    lane.append(el('option', { value, selected: swimlane === value }, label));
  }
  lane.addEventListener('change', () => {
    swimlane = lane.value as Swimlane;
    render();
  });
  const filterRow = el('div', { class: 'row' }, filterInput);
  for (const filter of current.quickFilters) {
    const on = current.activeFilters.includes(filter.id);
    const chip = el(
      'button',
      {
        type: 'button',
        class: `chip${on ? ' on' : ''}`,
        title: filter.description ?? filter.jql,
        'aria-pressed': String(on),
      },
      filter.name,
    );
    chip.addEventListener('click', () => {
      const ids = on
        ? current.activeFilters.filter((id) => id !== filter.id)
        : [...current.activeFilters, filter.id];
      current.activeFilters = ids;
      send({ type: 'setFilters', ids });
    });
    filterRow.append(chip);
  }
  filterRow.append(el('span', { class: 'grow' }), lane);
  return el('div', { class: 'board-head' }, el('h1', {}, current.board.name), sprintRow, filterRow);
}

function cellElement(cell: Issue[], index: number, board: BoardConfig): HTMLElement {
  const column = board.columns[index];
  const over = column ? wipState(cell.length, column) === 'over' : false;
  const node = el('div', { class: `cell${over ? ' wip-over' : ''}`, 'data-column': String(index) });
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
    if (key) drop(key, index);
    if (deferred) render();
  });
  for (const issue of cell) node.append(card(issue));
  return node;
}

function card(issue: Issue): HTMLElement {
  const busy = syncing.has(issue.key);
  const node = el('div', {
    class: `card${busy ? ' syncing' : ''}`,
    draggable: String(!busy),
    'data-vscode-context': cardContextJson({
      issueKey: issue.key,
      boardId: view?.board.id ?? 0,
      view: 'board',
    }),
    'data-key': issue.key,
    tabindex: '0',
  });
  node.append(
    el('div', { class: 'summary' }, issue.summary),
    ...(issue.parent ? [el('div', { class: 'epic' }, `${issue.parent.key} ${issue.parent.summary}`)] : []),
    el(
      'div',
      { class: 'meta' },
      typeIcon(issue.type),
      el('span', { class: 'key' }, issue.key),
      el('span', { class: 'spacer' }),
      issue.points !== undefined &&
        el('span', { class: 'points', title: 'Story points' }, String(issue.points)),
      priorityBadge(issue.priority),
      busy
        ? el('span', { class: 'spinner', role: 'status', 'aria-label': 'Updating' })
        : avatar(issue.assignee),
    ),
  );
  node.addEventListener('dragstart', (event) => {
    dragKey = issue.key;
    event.dataTransfer?.setData('text/plain', issue.key);
    if (event.dataTransfer) event.dataTransfer.effectAllowed = 'move';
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

function drop(key: string, column: number, transitionId?: string): void {
  const issue = issues.get(key);
  if (!issue || !config || syncing.has(key)) return;
  if (transitionId === undefined && columnFor(issue) === column) return;
  moves.begin(key, column);
  syncing.add(key);
  render();
  send(
    transitionId === undefined
      ? { type: 'moveCard', key, column }
      : { type: 'moveCard', key, column, transitionId },
  );
}

function settle(key: string, ok: boolean, issue: Issue | undefined, message: string | undefined): void {
  syncing.delete(key);
  if (ok && issue) {
    moves.settle(key);
    issues.set(issue.key, issue);
  } else if (ok) {
    moves.holdUnconfirmed(key);
  } else {
    moves.rollback(key);
    if (message) showToast('error', message);
  }
  render();
}

function onInit(next: BoardView): void {
  failure = undefined;
  view = next;
  config = {
    id: next.board.id,
    name: next.board.name,
    type: next.board.type === 'scrum' ? 'scrum' : 'kanban',
    filterJql: '',
    columns: next.columns,
  };
  issues.clear();
  for (const issue of next.issues) issues.set(issue.key, issue);
  moves.confirmAll();
  for (const key of moves.pendingKeys()) if (!issues.has(key)) moves.rollback(key);
  render();
}

function onIssues(changed: Issue[], removed: string[]): void {
  moves.confirm([...changed.map((issue) => issue.key), ...removed]);
  for (const issue of changed) issues.set(issue.key, issue);
  for (const key of removed) if (!moves.isPending(key)) issues.delete(key);
  render();
}

function onTransitionForm(request: TransitionRequest): void {
  transitionDialog(
    request,
    (values, comment) =>
      send({
        type: 'submitTransition',
        key: request.key,
        transitionId: request.transitionId,
        values,
        comment,
      }),
    () => send({ type: 'cancelTransition', key: request.key }),
  );
}

function onLoading(message: string): void {
  failure = undefined;
  loading = message;
  view = undefined;
  render();
}

function onError(message: string): void {
  failure = message;
  render();
}

window.addEventListener('message', (event: MessageEvent<HostToBoard>) => {
  if (!event.origin.startsWith('vscode-webview://')) return;
  const message = event.data;
  switch (message.type) {
    case 'loading':
      return onLoading(message.message);
    case 'error':
      return onError(message.message);
    case 'init':
      return onInit(message.view);
    case 'issues':
      return onIssues(message.issues, message.removed);
    case 'dropCard':
      return drop(message.key, message.column, message.transitionId);
    case 'transitionForm':
      return onTransitionForm(message.request);
    case 'moveResult':
      return settle(message.key, message.ok, message.issue, message.message);
    case 'toast':
      return showToast(message.level, message.message);
  }
});

render();
send({ type: 'ready' });
