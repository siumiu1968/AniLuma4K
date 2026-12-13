import { build } from 'esbuild';
import { copyFile, mkdir, readFile, writeFile } from 'node:fs/promises';
import { createHash } from 'node:crypto';
import { fileURLToPath } from 'node:url';

process.chdir(fileURLToPath(new URL('../', import.meta.url)));
const weights = await readFile('src/aiHdrAgcm.bin');
if (createHash('sha256').update(weights).digest('hex') !== '30d6a6f8cd8e0234627956255d5f983a8a83aa812dc46b7008537ee284e9f6df') {
  throw new Error('Unexpected AGCM weights. See NOTICE.md for provenance.');
}
await mkdir('dist', { recursive: true });
await build({
  entryPoints: ['src/index.js', 'src/aiHdrModel.worker.js'],
  outdir: 'dist', bundle: true, splitting: true, platform: 'browser', format: 'esm',
  chunkNames: 'chunks/[name]-[hash]', target: 'es2022', legalComments: 'inline',
  banner: { js: '/*! AniLuma4K | MIT | See THIRD-PARTY-NOTICES.txt in the distribution. */' },
});
await copyFile('src/index.d.ts', 'dist/index.d.ts');
await writeFile('dist/aiHdrAgcm.bin', weights);
await copyFile('LICENSE', 'dist/LICENSE');
const notices = await Promise.all(['Anime4K', 'Anime4K-WebGPU', 'HDRTVNet-plus'].map(async name =>
  name + '\n\n' + await readFile('licenses/' + name + '.txt', 'utf8')));
await writeFile('dist/THIRD-PARTY-NOTICES.txt', notices.join('\n\n'));
