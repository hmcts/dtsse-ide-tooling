export interface TicketBrief {
  key: string;
  summary: string;
  type: string;
  status: string;
  descriptionMarkdown: string;
}

const MAX_DESCRIPTION = 6000;

export function buildClaudePrompt(ticket: TicketBrief): string {
  const description = ticket.descriptionMarkdown.trim();
  const body =
    description.length > MAX_DESCRIPTION
      ? `${description.slice(0, MAX_DESCRIPTION).trimEnd()}\n\n[Description truncated; the full text is in Jira.]`
      : description;
  return [
    `Jira ticket ${ticket.key}: ${ticket.summary}`,
    `Type: ${ticket.type}`,
    `Status: ${ticket.status}`,
    '',
    'Description:',
    body || '(none)',
    '',
    `Implement ${ticket.key} in this repository. Read the code first and tell me your plan before making changes.`,
  ].join('\n');
}

export function claudeTerminalName(key: string): string {
  return `Claude: ${key}`;
}
