import { copyFile, mkdir } from 'node:fs/promises';
import { join } from 'node:path';
import * as esbuild from 'esbuild';

const watch = process.argv.includes('--watch');
// Only the two webview bundles and their CSS, as the JetBrains plugin needs them.
const webviewOnly = process.argv.includes('--webview');
const outdir = process.argv.find((arg) => arg.startsWith('--outdir='))?.slice('--outdir='.length) ?? 'dist';

const common = { bundle: true, sourcemap: true, logLevel: 'info' };
const webviews = [
  ['src/webview/picker.ts', 'notify-picker.js'],
  ['src/webview/editor.ts', 'notify-editor.js'],
].map(([entry, file]) => ({
  ...common,
  entryPoints: [entry],
  outfile: join(outdir, file),
  platform: 'browser',
  format: 'iife',
  target: 'es2022',
}));
const configs = webviewOnly
  ? webviews
  : [
      {
        ...common,
        entryPoints: ['src/extension.ts'],
        outfile: join(outdir, 'extension.js'),
        platform: 'node',
        format: 'cjs',
        target: 'node20',
        external: ['vscode'],
      },
      ...webviews,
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

await mkdir(outdir, { recursive: true });
await copyFile('media/webview.css', join(outdir, 'webview.css'));
await copyFile('media/notify.css', join(outdir, 'notify.css'));

if (watch) {
  for (const config of configs) await (await esbuild.context(config)).watch();
} else {
  await Promise.all(configs.map((config) => esbuild.build(config)));
}
