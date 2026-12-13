import { createServer } from 'node:http';
import { readFile } from 'node:fs/promises';

const port = Number(process.env.PORT || 4173);
const types = { html: 'text/html; charset=utf-8', css: 'text/css; charset=utf-8', js: 'text/javascript; charset=utf-8', bin: 'application/octet-stream' };
const site = new URL('../', import.meta.url);
createServer(async (request, response) => {
  if (!['GET', 'HEAD'].includes(request.method)) return response.writeHead(405).end();
  let path = request.url.split('?')[0];
  if (path === '/' || path === '/demo') return response.writeHead(302, { Location: '/demo/' }).end();
  if (path === '/demo/') path += 'index.html';
  if (!/^\/(?:demo\/(?:index\.html|demo\.css|demo\.js)|dist\/(?:chunks\/)?[\w.-]+\.(?:js|bin))$/.test(path)) {
    return response.writeHead(404).end();
  }
  try {
    const data = await readFile(new URL('.' + path, site));
    response.writeHead(200, {
      'Content-Type': types[path.split('.').pop()], 'Content-Length': data.length,
      'X-Content-Type-Options': 'nosniff', 'Cache-Control': 'no-cache',
    });
    response.end(request.method === 'HEAD' ? null : data);
  } catch {
    response.writeHead(404).end();
  }
}).listen(port, '127.0.0.1', function () {
  console.log('AniLuma4K · http://127.0.0.1:' + this.address().port + '/demo/');
});
