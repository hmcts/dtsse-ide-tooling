import { copyFile, mkdir } from 'node:fs/promises';
import * as esbuild from 'esbuild';

const watch = process.argv.includes('--watch');

const common = { bundle: true, sourcemap: true, logLevel: 'info' };
const configs = [
  {
    ...common,
    entryPoints: ['src/extension.ts'],
    outfile: 'dist/extension.cjs',
    platform: 'node',
    format: 'cjs',
    target: 'node20',
    external: ['vscode'],
  },
  ...['board', 'ticket', 'backlog'].map((name) => ({
    ...common,
    entryPoints: [`src/webview/${name}.ts`],
    outfile: `dist/${name}.js`,
    platform: 'browser',
    format: 'iife',
    target: 'es2022',
  })),
];

await mkdir('dist', { recursive: true });
await copyFile('media/webview.css', 'dist/webview.css');

if (watch) {
  for (const config of configs) await (await esbuild.context(config)).watch();
} else {
  await Promise.all(configs.map((config) => esbuild.build(config)));
}
