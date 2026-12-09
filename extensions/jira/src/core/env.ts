const KEEP = /^(SSH_AGENT|GPG_AGENT|SSH_AUTH_SOCK)/i;
const NAMED = new Set(['CLAUDECODE', 'CLAUDE_AGENT_SDK_VERSION', 'TWG_AGENT_DEFAULTS', 'AGENT', 'AI_AGENT']);

function isAgentMarker(name: string): boolean {
  if (KEEP.test(name)) return false;
  return NAMED.has(name) || name.startsWith('CLAUDE_CODE') || /(^|_)AGENT($|_)/i.test(name);
}

/** A copy of the environment without the variables that make twg behave as if an agent called it. */
export function scrubAgentEnv(env: NodeJS.ProcessEnv): NodeJS.ProcessEnv {
  const clean: NodeJS.ProcessEnv = {};
  for (const [name, value] of Object.entries(env)) {
    if (!isAgentMarker(name)) clean[name] = value;
  }
  return clean;
}
