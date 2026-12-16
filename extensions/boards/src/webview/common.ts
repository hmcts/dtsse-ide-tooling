import { initials } from '../core/board';
import type { TransitionRequest } from '../core/messages';
import { type FormValues, missingRequired } from '../core/transitionForm';
import type { Issue, JiraUser } from '../core/types';
import { el } from './dom';

export interface VsCodeApi<Out> {
  postMessage(message: Out): void;
}

declare function acquireVsCodeApi<Out>(): VsCodeApi<Out>;
export const getApi = <Out>(): VsCodeApi<Out> => acquireVsCodeApi<Out>();

export function typeIcon(type: Issue['type']): HTMLElement {
  const name = type.name.toLowerCase();
  const kind = name.includes('bug')
    ? 'bug'
    : name.includes('epic')
      ? 'epic'
      : type.subtask
        ? 'subtask'
        : name === 'story'
          ? 'story'
          : name === 'task'
            ? 'task'
            : 'other';
  const glyph = {
    bug: 'B',
    epic: 'E',
    subtask: 'S',
    story: 'U',
    task: 'T',
    other: type.name.slice(0, 1).toUpperCase(),
  }[kind];
  return el('span', { class: `type-icon type-${kind}`, title: type.name }, glyph);
}

export function avatar(user: JiraUser | undefined): HTMLElement {
  return el(
    'span',
    { class: 'avatar', title: user?.displayName ?? 'Unassigned' },
    user ? initials(user.displayName) : '?',
  );
}

const PRIORITY_BY_NAME: Record<string, number> = { highest: 1, high: 2, medium: 3, low: 4, lowest: 5 };
const PRIORITY_GLYPH = ['', '↑↑', '↑', '=', '↓', '↓↓'];

export function priorityBadge(priority: Issue['priority']): HTMLElement | undefined {
  if (!priority) return undefined;
  const digit = /^(\d)/.exec(priority.name)?.[1];
  const named = Object.entries(PRIORITY_BY_NAME).find(([word]) =>
    priority.name.toLowerCase().includes(word),
  )?.[1];
  const level = Math.min(5, Math.max(1, Number(digit) || named || 3));
  return el('span', { class: `prio prio-${level}`, title: priority.name }, PRIORITY_GLYPH[level]);
}

export function showToast(level: 'info' | 'error', message: string): void {
  const toast = el('div', { class: `toast ${level}`, role: level === 'error' ? 'alert' : 'status' }, message);
  document.body.append(toast);
  setTimeout(() => toast.remove(), level === 'error' ? 8000 : 2500);
}

export function formatDate(iso: string): string {
  const time = Date.parse(iso);
  return Number.isNaN(time) ? '' : new Date(time).toLocaleString();
}

/** A modal form for the fields a transition asks for, and an optional comment. */
export function transitionDialog(
  request: TransitionRequest,
  onSubmit: (values: FormValues, comment: string) => void,
  onCancel: () => void,
): () => void {
  const values: FormValues = {};
  const overlay = el('div', { class: 'overlay' });
  const close = () => overlay.remove();
  const cancel = () => {
    close();
    onCancel();
  };

  const body = el(
    'div',
    { class: 'dialog', role: 'dialog', 'aria-modal': 'true', 'aria-label': request.title },
    el('h2', {}, request.title),
  );
  if (request.blocked.length > 0) {
    body.append(
      el(
        'div',
        { class: 'banner error' },
        `This change needs ${request.blocked.join(', ')}, which cannot be entered here. Make it on the site.`,
      ),
      el('div', { class: 'actions' }, el('button', { type: 'button', class: 'primary' }, 'Close')),
    );
    const closeButton = body.querySelector('button');
    closeButton?.addEventListener('click', cancel);
    overlay.addEventListener('keydown', (event) => {
      if (event.key === 'Escape') {
        event.stopPropagation();
        cancel();
      }
    });
    overlay.append(body);
    document.body.append(overlay);
    closeButton?.focus();
    return close;
  }

  for (const field of request.fields.filter((f) => f.kind !== 'unsupported')) {
    const id = `field-${field.id}`;
    let input: HTMLInputElement | HTMLSelectElement;
    if (field.kind === 'select' || field.kind === 'multiselect') {
      const select = el('select', { id, multiple: field.kind === 'multiselect' });
      if (field.kind === 'select') select.append(el('option', { value: '' }, 'Choose...'));
      for (const option of field.options) select.append(el('option', { value: option.id }, option.label));
      select.addEventListener('change', () => {
        values[field.id] =
          field.kind === 'multiselect' ? [...select.selectedOptions].map((o) => o.value) : select.value;
      });
      input = select;
    } else {
      const type = field.kind === 'number' ? 'number' : field.kind === 'date' ? 'date' : 'text';
      const text = el('input', { id, type });
      text.addEventListener('input', () => {
        values[field.id] = text.value;
      });
      input = text;
    }
    body.append(
      el(
        'div',
        { class: 'field' },
        el('label', { for: id }, field.label, field.required && el('span', { class: 'req' }, ' *')),
        input,
      ),
    );
  }

  const comment = el('textarea', { id: 'transition-comment', rows: '3', placeholder: 'Optional, markdown' });
  body.append(el('div', { class: 'field' }, el('label', { for: 'transition-comment' }, 'Comment'), comment));
  const error = el('div', { class: 'banner error', hidden: true, role: 'alert' });
  const submit = el('button', { type: 'button', class: 'primary' }, 'Move');
  const cancelButton = el('button', { type: 'button' }, 'Cancel');
  body.append(error, el('div', { class: 'actions' }, cancelButton, submit));

  submit.addEventListener('click', () => {
    const missing = missingRequired(request.fields, values);
    if (missing.length > 0) {
      error.hidden = false;
      error.textContent = `Fill in ${missing.map((f) => f.label).join(', ')}.`;
      return;
    }
    close();
    onSubmit(values, comment.value);
  });
  cancelButton.addEventListener('click', cancel);
  overlay.addEventListener('keydown', (event) => {
    if (event.key === 'Escape') {
      event.stopPropagation();
      cancel();
    }
  });
  overlay.append(body);
  document.body.append(overlay);
  body.querySelector<HTMLElement>('select, input, textarea')?.focus();
  return close;
}

/** A failure banner that keeps a Refresh button, so the page is never a dead end. */
export function errorView(message: string, onRetry: () => void): HTMLElement {
  const retry = el('button', { type: 'button', title: 'Try again' }, 'Refresh');
  retry.addEventListener('click', onRetry);
  return el(
    'div',
    { class: 'error-view' },
    el('div', { class: 'row' }, el('span', { class: 'grow' }), retry),
    el('div', { class: 'banner error', role: 'alert' }, message),
  );
}
