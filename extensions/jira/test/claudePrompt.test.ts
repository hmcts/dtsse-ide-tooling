import { describe, expect, it } from 'vitest';
import { buildClaudePrompt, claudeTerminalName } from '../src/core/claudePrompt';

const ticket = {
  key: 'HDPI-1',
  summary: 'Add the thing',
  type: 'Story',
  status: 'To Do',
  descriptionMarkdown: '## Why\n\nBecause.',
};

describe('buildClaudePrompt', () => {
  it('states the ticket, its description and the request', () => {
    const prompt = buildClaudePrompt(ticket);
    expect(prompt).toContain('Jira ticket HDPI-1: Add the thing');
    expect(prompt).toContain('Type: Story');
    expect(prompt).toContain('Status: To Do');
    expect(prompt).toContain('## Why\n\nBecause.');
    expect(prompt).toContain('Implement HDPI-1 in this repository');
  });

  it('notes a missing description', () => {
    expect(buildClaudePrompt({ ...ticket, descriptionMarkdown: '  ' })).toContain('(none)');
  });

  it('truncates a long description', () => {
    const prompt = buildClaudePrompt({ ...ticket, descriptionMarkdown: 'x'.repeat(20000) });
    expect(prompt.length).toBeLessThan(7000);
    expect(prompt).toContain('Description truncated');
  });
});

describe('claudeTerminalName', () => {
  it('names the terminal after the ticket', () => {
    expect(claudeTerminalName('HDPI-1')).toBe('Claude: HDPI-1');
  });
});
