import {
  applyDropdownFilters,
  buildFilterOptions,
  buildLanes,
  columnCounts,
  type DropdownFilters,
  daysLeft,
  filterIssues,
  OptimisticMoves,
  wipState,
} from '../core/board';
import { cardContextJson } from '../core/cardContext';
import type { BoardToHost, BoardView, HostToBoard, TransitionRequest } from '../core/messages';
import {
  dragKeys,
  MoveBatch,
  MoveQueue,
  planMultiDrop,
  pruneSelection,
  rangeSelection,
  toggleSelection,
} from '../core/selection';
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
const dropdowns: DropdownFilters = {};
const dropdownLabels: DropdownFilters = {};
let swimlane: Swimlane = 'none';
let dragged: string[] = [];
let selection: ReadonlySet<string> = new Set();
let anchor: string | undefined;
const batch = new MoveBatch();
const queue = new MoveQueue();
const removedWhilePending = new Set<string>();
let openForm: { key: string; close: () => void } | undefined;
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
  if (dragged.length > 0) {
    deferred = true;
    return;
  }
  deferred = false;
  const focused = document.activeElement;
  const restoreId =
    focused instanceof HTMLElement && focused.id.startsWith('filter-') ? focused.id : undefined;
  const restore = focused instanceof HTMLInputElement ? focused.selectionStart : undefined;
  if (failure) return mount(root, errorView(failure, refresh));
  if (!view || !config) return mount(root, el('div', { class: 'muted board-scroll' }, loading ?? ''));
  mount(root, page(view, config));
  if (restoreId) {
    const target = document.getElementById(restoreId);
    target?.focus();
    if (restore != null && target instanceof HTMLInputElement) target.setSelectionRange(restore, restore);
  }
}

function page(current: BoardView, board: BoardConfig): HTMLElement {
  const loaded = [...issues.values()];
  const visible = applyDropdownFilters(filterIssues(loaded, text), dropdowns, loaded);
  const counts = columnCounts(board, visible, columnFor);
  const lanes = buildLanes(board, visible, swimlane, columnFor, loaded);
  selection = pruneSelection(
    selection,
    lanes
      .filter((lane) => !collapsed.has(lane.id))
      .flatMap((lane) => lane.cells.flat().map((issue) => issue.key)),
  );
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
  body.addEventListener('click', (event) => {
    const target = event.target;
    if (target === body || (target instanceof Element && target.classList.contains('cell')))
      select(new Set());
  });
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
  const filterRow = el('div', { class: 'row' }, filterInput, ...dropdownSelects());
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

function dropdownSelects(): HTMLSelectElement[] {
  const options = buildFilterOptions([...issues.values()], dropdowns, dropdownLabels);
  return (
    [
      ['epic', 'Epic'],
      ['type', 'Type'],
      ['assignee', 'Assignee'],
    ] as const
  ).map(([key, name]) => {
    const select = el('select', { id: `filter-${key}`, 'aria-label': name });
    select.append(el('option', { value: '', selected: dropdowns[key] === undefined }, `${name}: all`));
    for (const option of options[key])
      select.append(
        el('option', { value: option.value, selected: dropdowns[key] === option.value }, option.label),
      );
    select.addEventListener('change', () => {
      dropdowns[key] = select.value === '' ? undefined : select.value;
      dropdownLabels[key] = select.selectedOptions[0]?.textContent ?? undefined;
      render();
    });
    return select;
  });
}

function cellElement(cell: Issue[], index: number, board: BoardConfig): HTMLElement {
  const column = board.columns[index];
  const over = column ? wipState(cell.length, column) === 'over' : false;
  const node = el('div', { class: `cell${over ? ' wip-over' : ''}`, 'data-column': String(index) });
  node.addEventListener('dragover', (event) => {
    if (dragged.length === 0) return;
    event.preventDefault();
    node.classList.add('over');
  });
  node.addEventListener('dragleave', (event) => {
    if (!node.contains(event.relatedTarget as Node | null)) node.classList.remove('over');
  });
  node.addEventListener('drop', (event) => {
    event.preventDefault();
    node.classList.remove('over');
    const keys = dragged;
    dragged = [];
    if (keys.length > 0) dropMany(keys, index);
    if (deferred) render();
  });
  for (const issue of cell) node.append(card(issue));
  return node;
}

function card(issue: Issue): HTMLElement {
  const busy = syncing.has(issue.key);
  const node = el('div', {
    class: `card${busy ? ' syncing' : ''}${selection.has(issue.key) ? ' selected' : ''}`,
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
  node.addEventListener('click', (event) => {
    if (event.shiftKey) {
      const order = [...(node.parentElement?.querySelectorAll<HTMLElement>('.card') ?? [])].map(
        (card) => card.dataset.key ?? '',
      );
      if (anchor === undefined || !order.includes(anchor)) anchor = issue.key;
      select(rangeSelection(order, anchor, issue.key));
      return;
    }
    anchor = issue.key;
    select(event.ctrlKey || event.metaKey ? toggleSelection(selection, issue.key) : new Set([issue.key]));
  });
  node.addEventListener('dragstart', (event) => {
    if (!selection.has(issue.key)) {
      anchor = issue.key;
      select(new Set([issue.key]));
    }
    dragged = dragKeys(selection, issue.key, syncing);
    event.dataTransfer?.setData('text/plain', dragged.join(' '));
    if (event.dataTransfer) {
      event.dataTransfer.effectAllowed = 'move';
      if (dragged.length > 1) dragImage(event.dataTransfer, dragged.length);
    }
    for (const key of dragged) cardNode(key)?.classList.add('dragging');
  });
  node.addEventListener('dragend', () => {
    dragged = [];
    for (const dragging of document.querySelectorAll('.card.dragging')) dragging.classList.remove('dragging');
    if (deferred) render();
  });
  node.addEventListener('dblclick', () => send({ type: 'openTicket', key: issue.key }));
  node.addEventListener('keydown', (event) => {
    if (event.key === 'Enter') send({ type: 'openTicket', key: issue.key });
    if (event.key === ' ' && event.target === node) {
      event.preventDefault();
      anchor = issue.key;
      select(toggleSelection(selection, issue.key));
    }
  });
  return node;
}

const cardNode = (key: string): HTMLElement | null =>
  document.querySelector<HTMLElement>(`.card[data-key="${CSS.escape(key)}"]`);

/** Changes the selection without re-rendering, so a double-click still lands on the same card. */
function select(next: ReadonlySet<string>): void {
  selection = next;
  for (const node of document.querySelectorAll<HTMLElement>('.card'))
    node.classList.toggle('selected', selection.has(node.dataset.key ?? ''));
}

function dragImage(transfer: DataTransfer, count: number): void {
  const badge = el('div', { class: 'drag-badge' }, `${count} cards`);
  document.body.append(badge);
  transfer.setDragImage(badge, 0, 0);
  setTimeout(() => badge.remove(), 0);
}

function dropMany(keys: readonly string[], column: number): void {
  if (!config) return;
  const screen = [...document.querySelectorAll<HTMLElement>('.card')].map((node) => node.dataset.key ?? '');
  const plan = planMultiDrop(keys, issues, config, column, syncing, columnFor, screen);
  const report = batch.start(
    plan.move,
    plan.missing.map((key) => `${key} is no longer on the board.`),
  );
  if (report) showToast('error', report);
  let started = false;
  for (const key of plan.move) started = enqueueMove(key, column) || started;
  if (started) render();
  pump();
}

function drop(key: string, column: number, transitionId?: string): void {
  if (enqueueMove(key, column, transitionId)) render();
  pump();
}

/** Shows the card as moving and queues the move; it is sent when the ones before it have settled. */
function enqueueMove(key: string, column: number, transitionId?: string): boolean {
  const issue = issues.get(key);
  if (!issue || !config || syncing.has(key)) return false;
  if (transitionId === undefined && columnFor(issue) === column) return false;
  moves.begin(key, column);
  syncing.add(key);
  queue.add(transitionId === undefined ? { key, column } : { key, column, transitionId });
  return true;
}

function pump(): void {
  const move = queue.next();
  if (!move) return;
  send(
    move.transitionId === undefined
      ? { type: 'moveCard', key: move.key, column: move.column }
      : { type: 'moveCard', key: move.key, column: move.column, transitionId: move.transitionId },
  );
}

function settle(key: string, ok: boolean, issue: Issue | undefined, message: string | undefined): void {
  syncing.delete(key);
  queue.finish(key);
  if (ok && issue) {
    moves.settle(key);
    issues.set(issue.key, issue);
  } else if (ok) {
    moves.holdUnconfirmed(key);
  } else {
    moves.rollback(key);
  }
  if (removedWhilePending.has(key) && !moves.isPending(key)) {
    removedWhilePending.delete(key);
    issues.delete(key);
  }
  const refusal = ok ? undefined : message;
  const report = batch.has(key) ? batch.settle(key, refusal) : refusal;
  if (report) showToast('error', report);
  render();
  pump();
}

/** Releases moves and forms for cards the reloaded board no longer has; the rest carry on. */
function dropVanished(): void {
  if (openForm && !issues.has(openForm.key)) {
    openForm.close();
    send({ type: 'cancelTransition', key: openForm.key });
    openForm = undefined;
  }
  for (const { key } of queue.removeWhere((key) => !issues.has(key))) {
    moves.rollback(key);
    syncing.delete(key);
    const report = batch.settle(key, `${key} is no longer on the board.`);
    if (report) showToast('error', report);
  }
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
  removedWhilePending.clear();
  for (const issue of next.issues) issues.set(issue.key, issue);
  moves.confirmAll();
  dropVanished();
  for (const key of moves.pendingKeys()) if (!issues.has(key)) moves.rollback(key);
  render();
}

function onIssues(changed: Issue[], removed: string[]): void {
  moves.confirm([...changed.map((issue) => issue.key), ...removed]);
  for (const issue of changed) {
    issues.set(issue.key, issue);
    removedWhilePending.delete(issue.key);
  }
  for (const key of removed) {
    if (moves.isPending(key)) removedWhilePending.add(key);
    else issues.delete(key);
  }
  render();
}

function onTransitionForm(request: TransitionRequest): void {
  if (openForm) {
    openForm.close();
    send({ type: 'cancelTransition', key: openForm.key });
  }
  const close = transitionDialog(
    request,
    (values, comment) => {
      openForm = undefined;
      send({
        type: 'submitTransition',
        key: request.key,
        transitionId: request.transitionId,
        values,
        comment,
      });
    },
    () => {
      openForm = undefined;
      send({ type: 'cancelTransition', key: request.key });
    },
  );
  openForm = { key: request.key, close };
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

document.addEventListener('keydown', (event) => {
  if (event.key === 'Escape' && selection.size > 0 && !document.querySelector('.overlay')) select(new Set());
});
