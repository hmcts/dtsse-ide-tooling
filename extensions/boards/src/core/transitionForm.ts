import type { AllowedValue, Transition, TransitionField } from './types';

export type FormKind = 'select' | 'multiselect' | 'text' | 'number' | 'date' | 'unsupported';

export interface FormField {
  id: string;
  label: string;
  required: boolean;
  kind: FormKind;
  options: AllowedValue[];
}

export type FormValues = Record<string, string | string[]>;

function kindOf(field: TransitionField): FormKind {
  const multiple = field.schemaType === 'array';
  if (field.allowed.length > 0) return multiple ? 'multiselect' : 'select';
  if (multiple) return 'unsupported';
  if (field.schemaType === 'string') return 'text';
  if (field.schemaType === 'number') return 'number';
  if (field.schemaType === 'date') return 'date';
  return 'unsupported';
}

export function formFields(transition: Transition): FormField[] {
  return transition.fields.map((field) => ({
    id: field.id,
    label: field.name,
    required: field.required,
    kind: kindOf(field),
    options: field.allowed,
  }));
}

/** A form is shown when the transition screen has a field that must be filled in. */
export function needsForm(transition: Transition): boolean {
  return transition.fields.some((field) => field.required);
}

/** Required fields the form cannot render, so the transition has to happen on the site. */
export function unsupportedRequired(fields: readonly FormField[]): FormField[] {
  return fields.filter((field) => field.required && field.kind === 'unsupported');
}

export function visibleFields(fields: readonly FormField[]): FormField[] {
  return fields.filter((field) => field.kind !== 'unsupported');
}

const isEmpty = (value: string | string[] | undefined): boolean =>
  value === undefined || (Array.isArray(value) ? value.length === 0 : value.trim() === '');

export function missingRequired(fields: readonly FormField[], values: FormValues): FormField[] {
  return fields.filter(
    (field) => field.required && field.kind !== 'unsupported' && isEmpty(values[field.id]),
  );
}

function encode(field: FormField, value: string | string[]): unknown {
  const ids = (Array.isArray(value) ? value : [value]).filter((v) => v !== '');
  switch (field.kind) {
    case 'select':
      return { id: ids[0] };
    case 'multiselect':
      return ids.map((id) => ({ id }));
    case 'number':
      return Number(ids[0]);
    default:
      return ids[0];
  }
}

/** `--field id=<json>` arguments for every field that has a value. */
export function fieldArgs(fields: readonly FormField[], values: FormValues): string[] {
  return fields.flatMap((field) => {
    const value = values[field.id];
    if (field.kind === 'unsupported' || isEmpty(value) || value === undefined) return [];
    return ['--field', `${field.id}=${JSON.stringify(encode(field, value))}`];
  });
}
