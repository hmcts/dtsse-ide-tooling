import * as vscode from 'vscode';
import { type FormField, type FormValues, visibleFields } from '../core/transitionForm';

const isNumber = (value: string): string | undefined =>
  value.trim() !== '' && !Number.isNaN(Number(value)) ? undefined : 'Enter a number';
const isDate = (value: string): string | undefined =>
  /^\d{4}-\d{2}-\d{2}$/.test(value.trim()) ? undefined : 'Enter a date as YYYY-MM-DD';

async function askOne(title: string, field: FormField): Promise<string | string[] | undefined> {
  const options = field.options.map((o) => ({ label: o.label, id: o.id }));
  switch (field.kind) {
    case 'select':
      return (await vscode.window.showQuickPick(options, { title, placeHolder: field.label }))?.id;
    case 'multiselect': {
      const picked = await vscode.window.showQuickPick(options, {
        title,
        placeHolder: field.label,
        canPickMany: true,
      });
      return picked?.map((o) => o.id);
    }
    case 'number':
      return vscode.window.showInputBox({ title, prompt: field.label, validateInput: isNumber });
    case 'date':
      return vscode.window.showInputBox({ title, prompt: field.label, validateInput: isDate });
    default:
      return vscode.window.showInputBox({
        title,
        prompt: field.label,
        validateInput: (v) => (v.trim() ? undefined : 'Required'),
      });
  }
}

/** Asks for each required field in turn; `undefined` when the user backs out of any of them. */
export async function promptRequiredFields(
  title: string,
  fields: readonly FormField[],
): Promise<FormValues | undefined> {
  const values: FormValues = {};
  for (const field of visibleFields(fields).filter((f) => f.required)) {
    const answer = await askOne(title, field);
    if (answer === undefined) return undefined;
    values[field.id] = answer;
  }
  return values;
}
