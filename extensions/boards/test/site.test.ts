import { describe, expect, it } from 'vitest';
import { browseUrl } from '../src/core/format';
import { normaliseSite, resolveSite } from '../src/core/site';

describe('site', () => {
  it('reduces a URL or host to a host name', () => {
    expect(normaliseSite('https://x.example.net/browse/A-1')).toBe('x.example.net');
    expect(normaliseSite(' x.example.net ')).toBe('x.example.net');
    expect(normaliseSite('')).toBeUndefined();
    expect(normaliseSite(undefined)).toBeUndefined();
  });

  it('prefers the override, then the captured site, then nothing', () => {
    expect(resolveSite('o.example.net', 'c.example.net')).toBe('o.example.net');
    expect(resolveSite('', 'c.example.net')).toBe('c.example.net');
    expect(resolveSite('  ', undefined)).toBeUndefined();
  });

  it('builds browse links from the resolved site', () => {
    const key = 'A-1';
    expect(browseUrl(resolveSite('o.example.net', 'c.example.net') ?? '', key)).toBe(
      'https://o.example.net/browse/A-1',
    );
    expect(browseUrl(resolveSite('', 'c.example.net') ?? '', key)).toBe('https://c.example.net/browse/A-1');
  });
});
