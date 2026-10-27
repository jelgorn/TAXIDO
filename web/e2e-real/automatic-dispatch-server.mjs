// Isolated test-only static server and loopback API proxy for the real Spring browser test.
import http from 'node:http';
import { readFile } from 'node:fs/promises';
import { resolve, extname, sep } from 'node:path';
import { fileURLToPath, URL } from 'node:url';
import process from 'node:process';

const backend = new URL(process.env.TAXIDO_AD03_BACKEND ?? 'http://127.0.0.1:18146');
if (backend.origin !== 'http://127.0.0.1:18146') throw new Error('AD03 requires the isolated loopback fixture backend');
const root = fileURLToPath(new URL('../dist/', import.meta.url));
const types = { '.html': 'text/html', '.js': 'text/javascript', '.css': 'text/css', '.json': 'application/json', '.svg': 'image/svg+xml', '.png': 'image/png', '.woff2': 'font/woff2', '.ico': 'image/x-icon' };
const server = http.createServer(async (request, response) => {
  if (request.url.startsWith('/api/')) {
    const proxy = http.request(new URL(request.url, backend), { method: request.method, headers: { ...request.headers, host: backend.host } }, upstream => {
      response.writeHead(upstream.statusCode, upstream.headers); upstream.pipe(response);
    });
    proxy.on('error', () => { response.writeHead(503); response.end(); }); request.pipe(proxy); return;
  }
  try {
    const path = resolve(root, '.' + new URL(request.url, 'http://127.0.0.1:4191').pathname);
    if (path !== resolve(root) && !path.startsWith(root.endsWith(sep) ? root : root + sep)) { response.writeHead(400); response.end(); return; }
    let body, type;
    try { body = await readFile(path); type = types[extname(path)] ?? 'application/octet-stream'; }
    catch { body = await readFile(resolve(root, 'index.html')); type = 'text/html'; }
    response.writeHead(200, { 'Content-Type': type }); response.end(body);
  } catch { response.writeHead(500); response.end(); }
});
server.listen(4191, '127.0.0.1');
