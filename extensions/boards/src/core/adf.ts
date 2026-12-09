interface Mark {
  type?: string;
  attrs?: Record<string, unknown>;
}

interface AdfNode {
  type?: string;
  text?: string;
  content?: unknown[];
  attrs?: Record<string, unknown>;
  marks?: Mark[];
}

const asNode = (value: unknown): AdfNode | undefined =>
  typeof value === 'object' && value !== null && !Array.isArray(value) ? (value as AdfNode) : undefined;

const children = (node: AdfNode): AdfNode[] =>
  (Array.isArray(node.content) ? node.content : []).flatMap((child) => asNode(child) ?? []);

const attr = (node: AdfNode, name: string): string | undefined => {
  const value = node.attrs?.[name];
  return typeof value === 'string' || typeof value === 'number' ? String(value) : undefined;
};

export function escapeHtml(text: string): string {
  return text
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&#39;');
}

/** Only web and mail links are kept; anything else (javascript:, data:, file:) is dropped. */
export function safeUrl(url: unknown): string | undefined {
  if (typeof url !== 'string') return undefined;
  const trimmed = url.trim();
  return /^(https?:\/\/|mailto:)/i.test(trimmed) ? trimmed : undefined;
}

function dateText(timestamp: string | undefined): string {
  const millis = Number(timestamp);
  return Number.isFinite(millis) && timestamp ? new Date(millis).toISOString().slice(0, 10) : '';
}

function inlineText(node: AdfNode): string | undefined {
  switch (node.type) {
    case 'text':
      return node.text ?? '';
    case 'mention':
      return attr(node, 'text') ?? `@${attr(node, 'id') ?? 'user'}`;
    case 'emoji':
      return attr(node, 'text') ?? attr(node, 'shortName') ?? '';
    case 'status':
      return attr(node, 'text') ?? '';
    case 'date':
      return dateText(attr(node, 'timestamp'));
    case 'inlineCard':
      return attr(node, 'url') ?? '';
    case 'media':
    case 'mediaInline':
      return '[attachment]';
    default:
      return undefined;
  }
}

function htmlText(node: AdfNode): string {
  const raw = inlineText(node) ?? '';
  let html = escapeHtml(raw);
  if (node.type === 'mention') html = `<span class="mention">${html}</span>`;
  else if (node.type === 'status') html = `<span class="lozenge">${html}</span>`;
  else if (node.type === 'inlineCard') {
    const url = safeUrl(raw);
    html = url ? `<a href="${escapeHtml(url)}" rel="noreferrer noopener">${html}</a>` : html;
  } else if (node.type === 'media' || node.type === 'mediaInline')
    html = `<span class="media">${html}</span>`;
  for (const mark of node.marks ?? []) {
    switch (mark.type) {
      case 'strong':
        html = `<strong>${html}</strong>`;
        break;
      case 'em':
        html = `<em>${html}</em>`;
        break;
      case 'code':
        html = `<code>${html}</code>`;
        break;
      case 'strike':
        html = `<s>${html}</s>`;
        break;
      case 'underline':
        html = `<u>${html}</u>`;
        break;
      case 'subsup':
        html = mark.attrs?.type === 'sup' ? `<sup>${html}</sup>` : `<sub>${html}</sub>`;
        break;
      case 'link': {
        const url = safeUrl(mark.attrs?.href);
        if (url) html = `<a href="${escapeHtml(url)}" rel="noreferrer noopener">${html}</a>`;
        break;
      }
    }
  }
  return html;
}

function htmlNodes(nodes: AdfNode[]): string {
  return nodes.map(htmlNode).join('');
}

function htmlNode(node: AdfNode): string {
  const inner = () => htmlNodes(children(node));
  switch (node.type) {
    case 'doc':
      return inner();
    case 'paragraph':
      return `<p>${inner()}</p>`;
    case 'heading': {
      const level = Math.min(6, Math.max(1, Number(attr(node, 'level')) || 1));
      return `<h${level}>${inner()}</h${level}>`;
    }
    case 'bulletList':
      return `<ul>${inner()}</ul>`;
    case 'orderedList':
      return `<ol>${inner()}</ol>`;
    case 'listItem':
      return `<li>${inner()}</li>`;
    case 'taskList':
      return `<ul class="tasks">${inner()}</ul>`;
    case 'taskItem': {
      const done = attr(node, 'state') === 'DONE';
      return `<li><input type="checkbox" disabled${done ? ' checked' : ''}> ${inner()}</li>`;
    }
    case 'codeBlock':
      return `<pre><code>${escapeHtml(
        children(node)
          .map((c) => c.text ?? '')
          .join(''),
      )}</code></pre>`;
    case 'blockquote':
      return `<blockquote>${inner()}</blockquote>`;
    case 'panel': {
      const kind = (attr(node, 'panelType') ?? 'info').replace(/[^a-z]/gi, '');
      return `<div class="panel panel-${kind}">${inner()}</div>`;
    }
    case 'rule':
      return '<hr>';
    case 'hardBreak':
      return '<br>';
    case 'table':
      return `<table>${inner()}</table>`;
    case 'tableRow':
      return `<tr>${inner()}</tr>`;
    case 'tableHeader':
      return `<th>${inner()}</th>`;
    case 'tableCell':
      return `<td>${inner()}</td>`;
    case 'expand':
    case 'nestedExpand':
      return `<details><summary>${escapeHtml(attr(node, 'title') ?? 'Details')}</summary>${inner()}</details>`;
    case 'mediaSingle':
    case 'mediaGroup':
      return `<p>${inner()}</p>`;
    default:
      return inlineText(node) === undefined ? inner() : htmlText(node);
  }
}

/** Renders a site's rich-text document format (ADF) document to HTML that is safe to assign to innerHTML. */
export function adfToHtml(doc: unknown): string {
  const node = asNode(doc);
  return node ? htmlNode(node) : '';
}

const escapeMarkdown = (text: string): string => text.replace(/([\\*_`[\]<])/g, '\\$1');

const LIST_OR_QUOTE_START = /^( {0,3})(\d{1,9}[.)]|#{1,6}|[-+>])(?=\s|$)/;
const RULE_LINE = /^( {0,3})(-{3,}|={3,})\s*$/;

/** Escapes what would turn a line of plain paragraph text into a list, heading, quote, rule or table row. */
function escapeLineStart(line: string): string {
  const marker = LIST_OR_QUOTE_START.exec(line);
  if (marker) {
    const [whole, space = '', token = ''] = marker;
    const escaped = /^\d/.test(token) ? `${token.slice(0, -1)}\\${token.slice(-1)}` : `\\${token}`;
    return space + escaped + line.slice(whole.length);
  }
  if (RULE_LINE.test(line) || line.startsWith('|') || line.startsWith('>')) return `\\${line}`;
  return line;
}

function markdownText(node: AdfNode): string {
  const raw = inlineText(node) ?? '';
  const isText = node.type === 'text';
  const codeMark = node.marks?.some((m) => m.type === 'code');
  let md = isText && !codeMark ? escapeMarkdown(raw) : raw;
  for (const mark of node.marks ?? []) {
    switch (mark.type) {
      case 'strong':
        md = `**${md}**`;
        break;
      case 'em':
        md = `_${md}_`;
        break;
      case 'code':
        md = `\`${md}\``;
        break;
      case 'strike':
        md = `~~${md}~~`;
        break;
      case 'link': {
        const url = safeUrl(mark.attrs?.href);
        if (url) md = `[${md}](${url})`;
        break;
      }
    }
  }
  return md;
}

function markdownInline(nodes: AdfNode[]): string {
  return nodes
    .map((node) => {
      if (node.type === 'hardBreak') return '  \n';
      return inlineText(node) === undefined ? markdownInline(children(node)) : markdownText(node);
    })
    .join('');
}

const indent = (text: string, prefix: string): string =>
  text
    .split('\n')
    .map((line, index) => (index === 0 || line === '' ? line : prefix + line))
    .join('\n');

function markdownBlock(node: AdfNode, ordinal = 0): string {
  const blocks = (parent: AdfNode) =>
    children(parent)
      .map((c) => markdownBlock(c))
      .join('');
  switch (node.type) {
    case 'doc':
    case 'mediaSingle':
    case 'mediaGroup':
      return blocks(node);
    case 'paragraph':
      return `${markdownInline(children(node)).split('\n').map(escapeLineStart).join('\n')}\n\n`;
    case 'heading':
      return `${'#'.repeat(Math.min(6, Math.max(1, Number(attr(node, 'level')) || 1)))} ${markdownInline(children(node))}\n\n`;
    case 'bulletList':
    case 'taskList':
      return `${children(node)
        .map((c) => markdownBlock(c))
        .join('')}\n`;
    case 'orderedList':
      return `${children(node)
        .map((c, i) => markdownBlock(c, i + 1))
        .join('')}\n`;
    case 'listItem': {
      const marker = ordinal ? `${ordinal}. ` : '- ';
      return `${marker}${indent(
        children(node)
          .map((c) => markdownBlock(c).trimEnd())
          .join('\n'),
        ' '.repeat(marker.length),
      )}\n`;
    }
    case 'taskItem': {
      const box = attr(node, 'state') === 'DONE' ? '[x]' : '[ ]';
      return `- ${box} ${markdownInline(children(node))}\n`;
    }
    case 'codeBlock': {
      const language = attr(node, 'language') ?? '';
      return `\`\`\`${language}\n${children(node)
        .map((c) => c.text ?? '')
        .join('')}\n\`\`\`\n\n`;
    }
    case 'blockquote':
    case 'panel':
      return `${blocks(node)
        .trim()
        .split('\n')
        .map((line) => `> ${line}`.trimEnd())
        .join('\n')}\n\n`;
    case 'rule':
      return '---\n\n';
    case 'table': {
      const rows = children(node).map((row) =>
        children(row).map((cell) =>
          markdownInline(children(cell).flatMap((p) => children(p))).replace(/\|/g, '\\|'),
        ),
      );
      if (rows.length === 0) return '';
      const width = Math.max(...rows.map((r) => r.length));
      const line = (cells: string[]) =>
        `| ${Array.from({ length: width }, (_, i) => cells[i] ?? '').join(' | ')} |`;
      const [head = [], ...body] = rows;
      return `${[line(head), line(Array(width).fill('---')), ...body.map(line)].join('\n')}\n\n`;
    }
    default:
      return inlineText(node) === undefined ? blocks(node) : `${markdownText(node)}\n\n`;
  }
}

/** Renders a site's rich-text document format (ADF) document as markdown, for editing. Structure that markdown cannot hold is flattened. */
export function adfToMarkdown(doc: unknown): string {
  const node = asNode(doc);
  return node
    ? markdownBlock(node)
        .replace(/\n{3,}/g, '\n\n')
        .trim()
    : '';
}

const SAFE_BLOCKS = new Set([
  'doc',
  'paragraph',
  'heading',
  'bulletList',
  'orderedList',
  'listItem',
  'codeBlock',
  'blockquote',
  'rule',
  'hardBreak',
  'text',
  'table',
  'tableRow',
  'tableHeader',
  'tableCell',
]);
const SAFE_MARKS = new Set(['strong', 'em', 'code', 'strike', 'link']);
const CELL_TYPES = new Set(['tableHeader', 'tableCell']);

function markIsSafe(mark: Mark): boolean {
  if (!mark.type || !SAFE_MARKS.has(mark.type)) return false;
  return mark.type !== 'link' || safeUrl(mark.attrs?.href) !== undefined;
}

/** A table cell holds one single-line paragraph, since the markdown rendering flattens anything more and a line break would split the row. */
function cellIsSimple(node: AdfNode): boolean {
  const parts = children(node);
  return (
    parts.length <= 1 &&
    parts.every(
      (part) =>
        part.type === 'paragraph' &&
        children(part).every((inline) => inline.type !== 'hardBreak' && !inline.text?.includes('\n')),
    )
  );
}

function nodeIsMarkdownSafe(node: AdfNode): boolean {
  if (!node.type || !SAFE_BLOCKS.has(node.type)) return false;
  if (!(node.marks ?? []).every(markIsSafe)) return false;
  if (node.type === 'codeBlock' && children(node).some((c) => c.type !== 'text')) return false;
  if (CELL_TYPES.has(node.type) && !cellIsSimple(node)) return false;
  return children(node).every(nodeIsMarkdownSafe);
}

/**
 * True when adfToMarkdown carries the whole document, so editing it as markdown and saving loses nothing.
 * Media, mentions, panels, expands, dates, task lists, colours and the like are not carried.
 */
export function adfIsMarkdownSafe(doc: unknown): boolean {
  if (doc === undefined || doc === null || doc === '') return true;
  const node = asNode(doc);
  return node !== undefined && nodeIsMarkdownSafe(node);
}
