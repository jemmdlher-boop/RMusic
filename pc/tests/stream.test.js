const { test } = require('node:test');
const assert = require('node:assert/strict');
const http = require('node:http');
const os = require('node:os');
const path = require('node:path');
const fs = require('node:fs/promises');
const { once } = require('node:events');
const { StreamServer } = require('../src/stream');

test('el reproductor entrega audio completo y acepta rangos desde la copia temporal', async () => {
  const audio = Buffer.alloc(2 * 1024 * 1024 + 1000);
  for (let i = 0; i < audio.length; i++) audio[i] = i % 251;
  const origin = http.createServer((request, response) => {
    const start = Number(request.headers.range?.match(/^bytes=(\d+)-/)?.[1] || 0);
    const end = Math.min(audio.length - 1, Number(request.headers.range?.match(/-(\d+)$/)?.[1] || audio.length - 1));
    response.writeHead(206, {
      'Content-Type': 'audio/mpeg',
      'Content-Range': `bytes ${start}-${end}/${audio.length}`,
      'Content-Length': end - start + 1
    });
    response.end(audio.subarray(start, end + 1));
  });
  origin.listen(0, '127.0.0.1');
  await once(origin, 'listening');
  const directory = await fs.mkdtemp(path.join(os.tmpdir(), 'rmusic-stream-test-'));
  const proxy = new StreamServer(directory);
  try {
    await proxy.start();
    const session = await proxy.create(async () => ({
      url: `http://127.0.0.1:${origin.address().port}/audio`,
      headers: {}, chunk_size: 1024 * 1024
    }));
    const first = await fetch(session.url, { headers: { Range: 'bytes=0-65535' } });
    assert.equal(first.status, 206);
    assert.deepEqual(Buffer.from(await first.arrayBuffer()), audio.subarray(0, 65536));
    const later = await fetch(session.url, { headers: { Range: 'bytes=1100000-1165535' } });
    assert.equal(later.status, 206);
    assert.deepEqual(Buffer.from(await later.arrayBuffer()), audio.subarray(1100000, 1165536));
    const end = await fetch(session.url, { headers: { Range: `bytes=${audio.length - 1000}-${audio.length - 1}` } });
    assert.deepEqual(Buffer.from(await end.arrayBuffer()), audio.subarray(audio.length - 1000));
  } finally {
    await proxy.close();
    origin.close();
    await fs.rmdir(directory);
  }
});

test('inicia con los primeros tramos y completa el resto mientras reproduce', async () => {
  const chunk = 1024 * 1024;
  const audio = Buffer.alloc(3 * chunk, 57);
  let releaseRemainder;
  const remainder = new Promise(resolve => { releaseRemainder = resolve; });
  const origin = http.createServer(async (request, response) => {
    const start = Number(request.headers.range?.match(/^bytes=(\d+)-/)?.[1] || 0);
    const end = Math.min(audio.length - 1, Number(request.headers.range?.match(/-(\d+)$/)?.[1] || audio.length - 1));
    response.writeHead(206, {
      'Content-Type': 'audio/mpeg',
      'Content-Range': `bytes ${start}-${end}/${audio.length}`,
      'Content-Length': end - start + 1
    });
    if (start === chunk) {
      response.write(audio.subarray(start, start + 128 * 1024));
      await remainder;
      response.end(audio.subarray(start + 128 * 1024, end + 1));
    } else response.end(audio.subarray(start, end + 1));
  });
  origin.listen(0, '127.0.0.1');
  await once(origin, 'listening');
  const directory = await fs.mkdtemp(path.join(os.tmpdir(), 'rmusic-stream-start-'));
  const proxy = new StreamServer(directory);
  try {
    await proxy.start();
    const session = await Promise.race([
      proxy.create(async () => ({ url: `http://127.0.0.1:${origin.address().port}/audio`, headers: {} })),
      new Promise((_, reject) => setTimeout(() => reject(new Error('Esperó a que se descargara toda la canción')), 4000))
    ]);
    assert.equal(proxy.sessions.get(session.id).done, false);
    const first = await fetch(session.url, { headers: { Range: 'bytes=0-65535' } });
    assert.deepEqual(Buffer.from(await first.arrayBuffer()), audio.subarray(0, 65536));
    releaseRemainder();
    const rest = await fetch(session.url, { headers: { Range: `bytes=${chunk + 128 * 1024}-${audio.length - 1}` } });
    assert.deepEqual(Buffer.from(await rest.arrayBuffer()), audio.subarray(chunk + 128 * 1024));
  } finally {
    releaseRemainder();
    await proxy.close();
    origin.close();
    await fs.rmdir(directory);
  }
});

test('descarta una fuente incompleta y prepara una alternativa sin mezclar audio', async () => {
  const audio = Buffer.alloc(2 * 1024 * 1024 + 1500, 83);
  const origin = http.createServer((request, response) => {
    const start = Number(request.headers.range?.match(/^bytes=(\d+)-/)?.[1] || 0);
    if (request.url === '/bad' && start > 0) { response.writeHead(403).end(); return; }
    const end = Math.min(audio.length - 1, Number(request.headers.range?.match(/-(\d+)$/)?.[1] || audio.length - 1));
    response.writeHead(206, {
      'Content-Type': 'audio/mpeg',
      'Content-Range': `bytes ${start}-${end}/${audio.length}`,
      'Content-Length': end - start + 1
    });
    response.end(audio.subarray(start, end + 1));
  });
  origin.listen(0, '127.0.0.1');
  await once(origin, 'listening');
  const directory = await fs.mkdtemp(path.join(os.tmpdir(), 'rmusic-stream-fallback-'));
  const proxy = new StreamServer(directory);
  try {
    await proxy.start();
    const session = await proxy.create(async candidate => ({
      url: `http://127.0.0.1:${origin.address().port}/${candidate ? 'good' : 'bad'}`,
      provider: 'test', headers: {}, chunk_size: 1024 * 1024
    }), 'fallback-track');
    const full = await fetch(session.url, { headers: { Range: `bytes=0-${audio.length - 1}` } });
    assert.deepEqual(Buffer.from(await full.arrayBuffer()), audio);
    assert.equal((await proxy.create(() => { throw new Error('debe usar la caché'); }, 'fallback-track')).url, session.url);
  } finally {
    await proxy.close();
    origin.close();
    await fs.rmdir(directory);
  }
});
