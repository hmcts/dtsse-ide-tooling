import { describe, expect, it } from 'vitest';
import { toTransitions } from '../src/core/raw';
import {
  fieldArgs,
  formFields,
  missingRequired,
  needsForm,
  unsupportedRequired,
  visibleFields,
} from '../src/core/transitionForm';
import type { Transition, TransitionField } from '../src/core/types';
import { fixture } from './helpers';

const field = (extra: Partial<TransitionField>): TransitionField => ({
  id: 'f',
  name: 'F',
  required: false,
  schemaType: 'string',
  allowed: [],
  ...extra,
});
const transition = (...fields: TransitionField[]): Transition => ({
  id: '1',
  name: 'T',
  toName: 'T',
  category: '',
  fields,
});

describe('transition form', () => {
  const transitions = toTransitions(fixture('transitions.json').data);
  const closed = transitions.find((t) => t.toName === 'Closed') as Transition;

  it('needs a form only when the transition screen has a required field', () => {
    expect(needsForm(transitions.find((t) => t.toName === 'In Progress') as Transition)).toBe(false);
    expect(needsForm(closed)).toBe(true);
    expect(needsForm(transition(field({ required: false })))).toBe(false);
  });

  it('chooses the input for each field type', () => {
    const fields = formFields(
      transition(
        field({ id: 'sel', schemaType: 'resolution', allowed: [{ id: '1', label: 'Done' }] }),
        field({
          id: 'multi',
          schemaType: 'array',
          itemsType: 'version',
          allowed: [{ id: '2', label: 'v2' }],
        }),
        field({ id: 'arr', schemaType: 'array' }),
        field({ id: 'text', schemaType: 'string' }),
        field({ id: 'num', schemaType: 'number' }),
        field({ id: 'date', schemaType: 'date' }),
        field({ id: 'user', schemaType: 'user' }),
      ),
    );
    expect(fields.map((f) => [f.id, f.kind])).toEqual([
      ['sel', 'select'],
      ['multi', 'multiselect'],
      ['arr', 'unsupported'],
      ['text', 'text'],
      ['num', 'number'],
      ['date', 'date'],
      ['user', 'unsupported'],
    ]);
    expect(visibleFields(fields).map((f) => f.id)).toEqual(['sel', 'multi', 'text', 'num', 'date']);
  });

  it('builds the resolution of a real close transition', () => {
    const fields = formFields(closed);
    const resolution = fields.find((f) => f.id === 'resolution');
    expect(resolution?.kind).toBe('select');
    const first = resolution?.options[0];
    expect(fieldArgs(fields, { resolution: first?.id ?? '' })).toEqual([
      '--field',
      `resolution=${JSON.stringify({ id: first?.id })}`,
    ]);
    expect(missingRequired(fields, {}).map((f) => f.id)).toEqual(['resolution']);
    expect(missingRequired(fields, { resolution: first?.id ?? '' })).toEqual([]);
  });

  it('encodes each kind as json', () => {
    const fields = formFields(
      transition(
        field({ id: 'sel', schemaType: 'option', allowed: [{ id: '1', label: 'One' }] }),
        field({
          id: 'multi',
          schemaType: 'array',
          allowed: [
            { id: '2', label: 'Two' },
            { id: '3', label: 'Three' },
          ],
        }),
        field({ id: 'text', schemaType: 'string' }),
        field({ id: 'num', schemaType: 'number' }),
        field({ id: 'date', schemaType: 'date' }),
        field({ id: 'skip', schemaType: 'string' }),
        field({ id: 'user', schemaType: 'user' }),
      ),
    );
    expect(
      fieldArgs(fields, {
        sel: '1',
        multi: ['2', '3'],
        text: 'say "hi"',
        num: '2.5',
        date: '2026-01-02',
        skip: '  ',
        user: 'x',
      }),
    ).toEqual([
      '--field',
      'sel={"id":"1"}',
      '--field',
      'multi=[{"id":"2"},{"id":"3"}]',
      '--field',
      'text="say \\"hi\\""',
      '--field',
      'num=2.5',
      '--field',
      'date="2026-01-02"',
    ]);
    expect(fieldArgs(fields, { multi: [] })).toEqual([]);
  });

  it('flags required fields the form cannot show', () => {
    const fields = formFields(
      transition(
        field({ id: 'user', schemaType: 'user', required: true }),
        field({ id: 'ok', required: true }),
      ),
    );
    expect(unsupportedRequired(fields).map((f) => f.id)).toEqual(['user']);
    expect(missingRequired(fields, {}).map((f) => f.id)).toEqual(['ok']);
  });
});
