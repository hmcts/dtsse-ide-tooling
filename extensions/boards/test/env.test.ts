import { describe, expect, it } from 'vitest';
import { scrubAgentEnv } from '../src/core/env';

describe('scrubAgentEnv', () => {
  it('removes the variables that mark an agent session', () => {
    const clean = scrubAgentEnv({
      PATH: '/bin',
      CLAUDECODE: '1',
      CLAUDE_CODE_ENTRYPOINT: 'cli',
      CLAUDE_CODE_SSE_PORT: '1',
      CLAUDE_AGENT_SDK_VERSION: '1',
      TWG_AGENT_DEFAULTS: '1',
      AGENT: 'x',
      AI_AGENT: 'x',
      MY_AGENT: 'x',
      AGENT_MODE: 'x',
      FOO_AGENT_BAR: 'x',
      ai_agent: 'x',
    });
    expect(clean).toEqual({ PATH: '/bin' });
  });

  it('keeps ssh and gpg agent variables and names that merely contain the word', () => {
    const env = {
      SSH_AGENT_PID: '1',
      SSH_AUTH_SOCK: '/s',
      GPG_AGENT_INFO: 'x',
      USERAGENT: 'x',
      MAGENTA: 'x',
      HOME: '/h',
    };
    expect(scrubAgentEnv(env)).toEqual(env);
  });

  it('does not change the original', () => {
    const env = { CLAUDECODE: '1' };
    scrubAgentEnv(env);
    expect(env).toEqual({ CLAUDECODE: '1' });
  });
});
