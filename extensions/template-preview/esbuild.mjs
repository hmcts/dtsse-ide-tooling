import { copyFile, mkdir } from 'node:fs/promises';
import { createRequire } from 'node:module';
import { dirname, join } from 'node:path';
import * as esbuild from 'esbuild';
import { cliConfig } from './esbuild.cli.mjs';

const require = createRequire(import.meta.url);
const pdfjsDir = dirname(require.resolve('pdfjs-dist/package.json'));
const watch = process.argv.includes('--watch');
// `--webview --outdir=<dir>` builds only the webview, its stylesheet and the pdf.js worker into <dir>, for hosts other than VS Code.
// Those embed older Chromium builds than VS Code's Electron, so they get pdf.js's legacy build, which polyfills newer JavaScript.
const webviewOnly = process.argv.includes('--webview');
const webviewDir = process.argv.find((arg) => arg.startsWith('--outdir='))?.slice('--outdir='.length);
if (webviewOnly && !webviewDir) {
  console.error('--webview needs --outdir=<dir>');
  process.exit(1);
}

const common = { bundle: true, sourcemap: true, logLevel: 'info' };
const webviewConfig = {
  ...common,
  entryPoints: ['src/webview/main.ts'],
  outfile: 'dist/webview.js',
  platform: 'browser',
  format: 'iife',
  target: 'es2022',
};
const configs = [
  {
    ...common,
    entryPoints: ['src/extension.ts'],
    outfile: 'dist/extension.js',
    platform: 'node',
    format: 'cjs',
    target: 'node20',
    external: ['vscode'],
    // The library's run-as-a-script guard reads import.meta.url and copes with it being absent.
    logOverride: { 'empty-import-meta': 'silent' },
  },
  cliConfig('dist/cli/docmosis-cli.mjs'),
  webviewConfig,
  {
    ...common,
    entryPoints: ['test/integration/index.ts'],
    outfile: 'out-test/index.cjs',
    platform: 'node',
    format: 'cjs',
    target: 'node20',
    external: ['vscode'],
  },
];

if (webviewOnly) {
  await mkdir(webviewDir, { recursive: true });
  const legacy = join(pdfjsDir, 'legacy/build');
  await esbuild.build({ ...webviewConfig, sourcemap: false, outfile: join(webviewDir, 'webview.js'), alias: { 'pdfjs-dist': join(legacy, 'pdf.mjs') } });
  await copyFile(join(legacy, 'pdf.worker.min.mjs'), join(webviewDir, 'pdf.worker.min.mjs'));
  await copyFile('media/webview.css', join(webviewDir, 'webview.css'));
  process.exit(0);
}

await mkdir('dist', { recursive: true });
await copyFile(join(pdfjsDir, 'build/pdf.worker.min.mjs'), 'dist/pdf.worker.min.mjs');
await copyFile('media/webview.css', 'dist/webview.css');
await mkdir('dist/cli', { recursive: true });
await copyFile('cli/docmosis', 'dist/cli/docmosis');
await copyFile('cli/docmosis.cmd', 'dist/cli/docmosis.cmd');

if (watch) {
  for (const config of configs) await (await esbuild.context(config)).watch();
} else {
  await Promise.all(configs.map((config) => esbuild.build(config)));
}
