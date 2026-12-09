import { describe, expect, it } from 'vitest';
import { adfIsMarkdownSafe, adfToHtml, adfToMarkdown, escapeHtml, safeUrl } from '../src/core/adf';

const doc = (...content: unknown[]) => ({ type: 'doc', version: 1, content });
const p = (...content: unknown[]) => ({ type: 'paragraph', content });
const t = (text: string, ...marks: object[]) => ({ type: 'text', text, ...(marks.length ? { marks } : {}) });

describe('adfToHtml', () => {
  it('renders paragraphs, headings and marks', () => {
    const html = adfToHtml(
      doc(
        { type: 'heading', attrs: { level: 2 }, content: [t('Title')] },
        p(
          t('a', { type: 'strong' }),
          t('b', { type: 'em' }),
          t('c', { type: 'code' }),
          t('d', { type: 'strike' }),
          t('e', { type: 'underline' }),
          t('f', { type: 'subsup', attrs: { type: 'sup' } }),
          t('g', { type: 'subsup', attrs: { type: 'sub' } }),
        ),
      ),
    );
    expect(html).toBe(
      '<h2>Title</h2><p><strong>a</strong><em>b</em><code>c</code><s>d</s><u>e</u><sup>f</sup><sub>g</sub></p>',
    );
  });

  it('clamps heading levels', () => {
    expect(adfToHtml(doc({ type: 'heading', attrs: { level: 9 }, content: [t('x')] }))).toBe('<h6>x</h6>');
    expect(adfToHtml(doc({ type: 'heading', content: [t('x')] }))).toBe('<h1>x</h1>');
  });

  it('renders lists, task lists, quotes, rules, breaks and panels', () => {
    const html = adfToHtml(
      doc(
        { type: 'bulletList', content: [{ type: 'listItem', content: [p(t('one'))] }] },
        { type: 'orderedList', content: [{ type: 'listItem', content: [p(t('two'))] }] },
        {
          type: 'taskList',
          content: [
            { type: 'taskItem', attrs: { state: 'DONE' }, content: [t('done')] },
            { type: 'taskItem', attrs: { state: 'TODO' }, content: [t('todo')] },
          ],
        },
        { type: 'blockquote', content: [p(t('q'))] },
        { type: 'rule' },
        p(t('a'), { type: 'hardBreak' }, t('b')),
        { type: 'panel', attrs: { panelType: 'warn"><script>' }, content: [p(t('w'))] },
      ),
    );
    expect(html).toContain('<ul><li><p>one</p></li></ul>');
    expect(html).toContain('<ol><li><p>two</p></li></ol>');
    expect(html).toContain(
      '<ul class="tasks"><li><input type="checkbox" disabled checked> done</li><li><input type="checkbox" disabled> todo</li></ul>',
    );
    expect(html).toContain('<blockquote><p>q</p></blockquote><hr><p>a<br>b</p>');
    expect(html).toContain('<div class="panel panel-warnscript"><p>w</p></div>');
  });

  it('renders code blocks, tables, expands and media', () => {
    const html = adfToHtml(
      doc(
        { type: 'codeBlock', attrs: { language: 'js' }, content: [t('if (a < b) {}')] },
        {
          type: 'table',
          content: [
            {
              type: 'tableRow',
              content: [
                { type: 'tableHeader', content: [p(t('H'))] },
                { type: 'tableCell', content: [p(t('C'))] },
              ],
            },
          ],
        },
        { type: 'expand', attrs: { title: '<b>x</b>' }, content: [p(t('inner'))] },
        { type: 'expand', content: [] },
        { type: 'mediaSingle', content: [{ type: 'media', attrs: { id: '1' } }] },
        { type: 'mediaGroup', content: [] },
        p({ type: 'mediaInline' }),
      ),
    );
    expect(html).toContain('<pre><code>if (a &lt; b) {}</code></pre>');
    expect(html).toContain('<table><tr><th><p>H</p></th><td><p>C</p></td></tr></table>');
    expect(html).toContain('<details><summary>&lt;b&gt;x&lt;/b&gt;</summary><p>inner</p></details>');
    expect(html).toContain('<summary>Details</summary>');
    expect(html).toContain('<span class="media">[attachment]</span>');
  });

  it('renders inline nodes: mentions, emoji, status, dates and cards', () => {
    const html = adfToHtml(
      doc(
        p(
          { type: 'mention', attrs: { id: 'abc', text: '@Alex' } },
          { type: 'mention', attrs: { id: 'abc' } },
          { type: 'mention', attrs: {} },
          { type: 'emoji', attrs: { shortName: ':smile:', text: ':)' } },
          { type: 'emoji', attrs: { shortName: ':x:' } },
          { type: 'emoji', attrs: {} },
          { type: 'status', attrs: { text: 'DONE' } },
          { type: 'date', attrs: { timestamp: '1700000000000' } },
          { type: 'date', attrs: { timestamp: 'nope' } },
          { type: 'inlineCard', attrs: { url: 'https://example.test/a?b=1&c=2' } },
          { type: 'inlineCard', attrs: { url: 'javascript:alert(1)' } },
          { type: 'inlineCard', attrs: {} },
        ),
      ),
    );
    expect(html).toContain(
      '<span class="mention">@Alex</span><span class="mention">@abc</span><span class="mention">@user</span>',
    );
    expect(html).toContain(':)');
    expect(html).toContain(':x:');
    expect(html).toContain('<span class="lozenge">DONE</span>');
    expect(html).toContain('2023-11-14');
    expect(html).toContain(
      '<a href="https://example.test/a?b=1&amp;c=2" rel="noreferrer noopener">https://example.test/a?b=1&amp;c=2</a>',
    );
    expect(html).not.toContain('href="javascript');
  });

  it('keeps only safe links', () => {
    const link = (href: unknown) => adfToHtml(doc(p(t('click', { type: 'link', attrs: { href } }))));
    expect(link('https://example.test/x')).toBe(
      '<p><a href="https://example.test/x" rel="noreferrer noopener">click</a></p>',
    );
    expect(link('mailto:a@example.test')).toContain('<a href="mailto:a@example.test"');
    for (const bad of [
      'javascript:alert(1)',
      ' JaVaScRiPt:alert(1)',
      'data:text/html,<script>',
      'file:///etc/passwd',
      '//evil.test',
      undefined,
      5,
    ]) {
      expect(link(bad)).toBe('<p>click</p>');
    }
  });

  it('escapes every piece of text and attribute', () => {
    const payload = '<img src=x onerror=alert(1)>"\'&';
    const html = adfToHtml(
      doc(
        p(t(payload)),
        p(t('l', { type: 'link', attrs: { href: 'https://example.test/"><script>alert(1)</script>' } })),
        { type: 'codeBlock', content: [t(payload)] },
        p({ type: 'mention', attrs: { text: payload } }),
        p({ type: 'status', attrs: { text: payload } }),
        { type: 'expand', attrs: { title: payload }, content: [] },
      ),
    );
    expect(html).not.toMatch(/<img|<script|onerror=alert\(1\)>/);
    expect(html).toContain('&lt;img src=x onerror=alert(1)&gt;&quot;&#39;&amp;');
    expect(html).toContain('href="https://example.test/&quot;&gt;&lt;script&gt;alert(1)&lt;/script&gt;"');
  });

  it('renders unknown nodes through their children and ignores bad input', () => {
    expect(adfToHtml(doc({ type: 'madeUp', content: [p(t('kept'))] }))).toBe('<p>kept</p>');
    expect(adfToHtml(doc({ type: 'madeUp' }, 'text', null, [], 4))).toBe('');
    expect(adfToHtml(null)).toBe('');
    expect(adfToHtml('<script>')).toBe('');
    expect(adfToHtml([])).toBe('');
    expect(adfToHtml({ type: 'text' })).toBe('');
    expect(adfToHtml({ type: 'doc', content: 'x' })).toBe('');
  });
});

describe('adfToMarkdown', () => {
  it('renders headings, paragraphs and marks, escaping markdown characters', () => {
    const md = adfToMarkdown(
      doc(
        { type: 'heading', attrs: { level: 3 }, content: [t('Head')] },
        p(
          t('plain *star* '),
          t('b', { type: 'strong' }),
          t(' '),
          t('i', { type: 'em' }),
          t(' '),
          t('c*', { type: 'code' }),
          t(' '),
          t('s', { type: 'strike' }),
          t(' '),
          t('l', { type: 'link', attrs: { href: 'https://example.test' } }),
          t(' '),
          t('x', { type: 'link', attrs: { href: 'javascript:1' } }),
        ),
      ),
    );
    expect(md).toBe('### Head\n\nplain \\*star\\* **b** _i_ `c*` ~~s~~ [l](https://example.test) x');
  });

  it('escapes text that would otherwise start a block', () => {
    const plain = (text: string) => adfToMarkdown(doc(p(t(text))));
    expect(plain('1. one')).toBe('1\\. one');
    expect(plain('2) two')).toBe('2\\) two');
    expect(plain('# heading')).toBe('\\# heading');
    expect(plain('###### six')).toBe('\\###### six');
    expect(plain('- dash')).toBe('\\- dash');
    expect(plain('+ plus')).toBe('\\+ plus');
    expect(plain('* star')).toBe('\\* star');
    expect(plain('> quote')).toBe('\\> quote');
    expect(plain('```js')).toBe('\\`\\`\\`js');
    expect(plain('---')).toBe('\\---');
    expect(plain('***')).toBe('\\*\\*\\*');
    expect(plain('___')).toBe('\\_\\_\\_');
    expect(plain('| a | b |')).toBe('\\| a | b |');
  });

  it('leaves text alone when the marker is not at the start of a line', () => {
    const plain = (text: string) => adfToMarkdown(doc(p(t(text))));
    expect(plain('see 1. one')).toBe('see 1. one');
    expect(plain('#tag')).toBe('#tag');
    expect(plain('-5 degrees')).toBe('-5 degrees');
    expect(plain('2024. a year')).toBe('2024\\. a year');
  });

  it('escapes the first text after a line break too', () => {
    const md = adfToMarkdown(doc(p(t('a'), { type: 'hardBreak' }, t('1. b'))));
    expect(md).toBe('a  \n1\\. b');
  });

  it('renders lists with nesting, task items, quotes, rules, breaks and code', () => {
    const md = adfToMarkdown(
      doc(
        {
          type: 'bulletList',
          content: [
            {
              type: 'listItem',
              content: [
                p(t('a')),
                {
                  type: 'orderedList',
                  content: [
                    { type: 'listItem', content: [p(t('b'))] },
                    { type: 'listItem', content: [p(t('c'))] },
                  ],
                },
              ],
            },
          ],
        },
        {
          type: 'taskList',
          content: [
            { type: 'taskItem', attrs: { state: 'DONE' }, content: [t('d')] },
            { type: 'taskItem', content: [t('e')] },
          ],
        },
        { type: 'blockquote', content: [p(t('q1')), p(t('q2'))] },
        { type: 'rule' },
        p(t('x'), { type: 'hardBreak' }, t('y')),
        { type: 'codeBlock', attrs: { language: 'ts' }, content: [t('const a = 1;')] },
        { type: 'codeBlock', content: [t('plain')] },
        { type: 'panel', content: [p(t('note'))] },
      ),
    );
    expect(md).toBe(
      [
        '- a',
        '  1. b',
        '  2. c',
        '',
        '- [x] d',
        '- [ ] e',
        '',
        '> q1',
        '>',
        '> q2',
        '',
        '---',
        '',
        'x  ',
        'y',
        '',
        '```ts',
        'const a = 1;',
        '```',
        '',
        '```',
        'plain',
        '```',
        '',
        '> note',
      ].join('\n'),
    );
  });

  it('renders tables, mentions and unknown nodes', () => {
    const md = adfToMarkdown(
      doc(
        {
          type: 'table',
          content: [
            {
              type: 'tableRow',
              content: [
                { type: 'tableHeader', content: [p(t('A|B'))] },
                { type: 'tableHeader', content: [p(t('C'))] },
              ],
            },
            { type: 'tableRow', content: [{ type: 'tableCell', content: [p(t('1'))] }] },
          ],
        },
        { type: 'table', content: [] },
        p({ type: 'mention', attrs: { text: '@Alex' } }, t(' '), { type: 'emoji', attrs: { text: ':)' } }),
        { type: 'mediaSingle', content: [{ type: 'media' }] },
        { type: 'madeUp', content: [p(t('inner'))] },
        { type: 'text', text: 'loose' },
        p({ type: 'inlineContainer', content: [t('nested')] }),
      ),
    );
    expect(md).toContain('| A\\|B | C |\n| --- | --- |\n| 1 |  |');
    expect(md).toContain('@Alex :)');
    expect(md).toContain('[attachment]');
    expect(md).toContain('inner');
    expect(md).toContain('loose');
    expect(md).toContain('nested');
  });

  it('returns an empty string for anything that is not a document', () => {
    expect(adfToMarkdown(undefined)).toBe('');
    expect(adfToMarkdown(doc())).toBe('');
  });
});

describe('helpers', () => {
  it('escapes html', () => {
    expect(escapeHtml(`<a href="x">'&'</a>`)).toBe('&lt;a href=&quot;x&quot;&gt;&#39;&amp;&#39;&lt;/a&gt;');
  });

  it('accepts only web and mail urls', () => {
    expect(safeUrl(' https://a.test ')).toBe('https://a.test');
    expect(safeUrl('HTTP://a.test')).toBe('HTTP://a.test');
    expect(safeUrl('ftp://a.test')).toBeUndefined();
    expect(safeUrl(null)).toBeUndefined();
  });
});

describe('adfIsMarkdownSafe', () => {
  const cell = (type: string, ...content: unknown[]) => ({ type, content });
  const row = (...cells: unknown[]) => ({ type: 'tableRow', content: cells });

  it('accepts what markdown carries', () => {
    expect(adfIsMarkdownSafe(undefined)).toBe(true);
    expect(adfIsMarkdownSafe(null)).toBe(true);
    expect(adfIsMarkdownSafe(doc())).toBe(true);
    expect(
      adfIsMarkdownSafe(
        doc(
          { type: 'heading', attrs: { level: 2 }, content: [t('H')] },
          p(
            t('a', { type: 'strong' }, { type: 'em' }),
            t('b', { type: 'code' }),
            t('c', { type: 'strike' }),
            t('d', { type: 'link', attrs: { href: 'https://x.test' } }),
            { type: 'hardBreak' },
          ),
          { type: 'bulletList', content: [{ type: 'listItem', content: [p(t('one'))] }] },
          { type: 'orderedList', content: [{ type: 'listItem', content: [p(t('two'))] }] },
          { type: 'codeBlock', attrs: { language: 'ts' }, content: [t('x')] },
          { type: 'blockquote', content: [p(t('q'))] },
          { type: 'rule' },
          { type: 'table', content: [row(cell('tableHeader', p(t('h'))), cell('tableCell', p()))] },
        ),
      ),
    ).toBe(true);
  });

  it('rejects content markdown would drop or flatten', () => {
    const unsafe: unknown[] = [
      p({ type: 'mention', attrs: { id: '1', text: '@a' } }),
      p({ type: 'emoji', attrs: { shortName: ':x:' } }),
      p({ type: 'date', attrs: { timestamp: '0' } }),
      p({ type: 'status', attrs: { text: 'x' } }),
      p({ type: 'inlineCard', attrs: { url: 'https://x.test' } }),
      { type: 'mediaSingle', content: [{ type: 'media', attrs: { id: '1' } }] },
      { type: 'panel', attrs: { panelType: 'info' }, content: [p(t('x'))] },
      { type: 'expand', attrs: { title: 'x' }, content: [p(t('x'))] },
      { type: 'taskList', content: [{ type: 'taskItem', content: [t('x')] }] },
      p(t('u', { type: 'underline' })),
      p(t('c', { type: 'textColor', attrs: { color: '#f00' } })),
      p(t('l', { type: 'link', attrs: { href: 'javascript:alert(1)' } })),
      { type: 'codeBlock', content: [{ type: 'mention' }] },
      { type: 'table', content: [row(cell('tableCell', p(t('a')), p(t('b'))))] },
      { type: 'table', content: [row(cell('tableCell', { type: 'bulletList', content: [] }))] },
      { type: 'somethingNew' },
      { type: 'table', content: [row(cell('tableCell', p(t('a'), { type: 'hardBreak' }, t('b'))))] },
      { type: 'table', content: [row(cell('tableCell', p(t('a\nb'))))] },
    ];
    for (const content of unsafe) expect(adfIsMarkdownSafe(doc(content))).toBe(false);
    expect(adfIsMarkdownSafe('plain text')).toBe(false);
  });
});
