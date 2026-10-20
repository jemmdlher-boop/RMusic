const http = require('node:http');
const fs = require('node:fs');
const fsp = require('node:fs/promises');
const path = require('node:path');
const crypto = require('node:crypto');
const { once } = require('node:events');

const CHUNK = 1024 * 1024;
// Verify that the next range works before playback, then keep downloading.
// This avoids waiting for the entire song while catching broken first-range URLs.
const START_BUFFER = CHUNK + 64 * 1024;
const delay = ms => new Promise(resolve => setTimeout(resolve, ms));

class StreamSession {
  constructor(directory, resolver) {
    this.id = crypto.randomUUID();
    this.token = crypto.randomBytes(24).toString('hex');
    this.file = path.join(directory, `${this.id}.part`);
    this.resolver = resolver;
    this.available = 0;
    this.total = null;
    this.contentType = 'audio/mp4';
    this.error = null;
    this.done = false;
    this.closed = false;
    this.waiters = new Set();
    this.source = null;
    this.handle = null;
  }
  signal() {
    for (const waiter of this.waiters) waiter();
    this.waiters.clear();
  }
  async waitFor(predicate) {
    while (!predicate() && !this.error && !this.closed) {
      await new Promise(resolve => {
        this.waiters.add(resolve);
        setTimeout(() => { this.waiters.delete(resolve); resolve(); }, 1000);
      });
    }
    if (this.error) throw this.error;
  }
  async start() {
    await fsp.mkdir(path.dirname(this.file), { recursive: true });
    this.handle = await fsp.open(this.file, 'w+');
    this.source = await this.resolver(0);
    void this.fill().catch(error => { this.error = error; this.signal(); });
  }
  async refreshSource(candidate) {
    const next = await this.resolver(candidate);
    if (this.available > 0 && this.source.provider && next.provider !== this.source.provider) {
      throw new Error('La fuente de audio cambió de proveedor durante la reproducción.');
    }
    this.source = next;
  }
  async fill() {
    let retries = 0;
    while (!this.closed && !this.done) {
      try {
        const target = Math.min(this.source.chunk_size || CHUNK, CHUNK);
        const start = this.available;
        const end = this.total == null ? start + target - 1 : Math.min(this.total - 1, start + target - 1);
        if (this.total != null && start >= this.total) { this.done = true; break; }
        const headers = { ...this.source.headers, Range: `bytes=${start}-${end}`, 'Accept-Encoding': 'identity' };
        const response = await fetch(this.source.url, { headers, signal: AbortSignal.timeout(35000), redirect: 'follow' });
        if ([401, 403, 404, 410].includes(response.status)) {
          await response.body?.cancel().catch(() => {});
          // Once audio bytes have been delivered, switching candidates can
          // splice WebM and MP4 together. Refresh the same candidate instead.
          await this.refreshSource(this.available === 0 ? Math.min(retries + 1, 2) : 0);
          throw new Error(`La fuente rechazó el bloque (${response.status}).`);
        }
        if (!response.ok) throw new Error(`El servidor de audio respondió ${response.status}.`);
        if (start > 0 && response.status !== 206) throw new Error('La fuente no admite continuar el audio.');
        const range = response.headers.get('content-range');
        const length = Number(response.headers.get('content-length'));
        const total = range?.match(/bytes\s+\d+-\d+\/(\d+)/i)?.[1];
        const rangeStart = range?.match(/bytes\s+(\d+)-/i)?.[1];
        if (response.status === 206 && Number(rangeStart) !== start) {
          await response.body?.cancel().catch(() => {});
          throw new Error('La fuente devolvió un bloque de audio incorrecto.');
        }
        if (this.total != null && total && Number(total) !== this.total) {
          await response.body?.cancel().catch(() => {});
          throw new Error('La fuente cambió el tamaño del audio durante la reproducción.');
        }
        const type = response.headers.get('content-type');
        if (this.available > 0 && type && this.contentType !== type) {
          await response.body?.cancel().catch(() => {});
          throw new Error('La fuente cambió el formato del audio durante la reproducción.');
        }
        if (total) this.total = Number(total);
        else if (response.status === 200 && Number.isFinite(length) && length > 0) this.total = length;
        if (type && !type.includes('text/html') && !type.includes('application/json')) this.contentType = type;
        this.signal();
        const reader = response.body?.getReader();
        if (!reader) throw new Error('La fuente no entregó audio.');
        let received = 0;
        for (;;) {
          const { value, done } = await reader.read();
          if (done) break;
          if (!value?.length) continue;
          await this.handle.write(value, 0, value.length, this.available);
          this.available += value.length;
          received += value.length;
          this.signal();
        }
        if (!received) throw new Error('El bloque de audio llegó vacío.');
        if (response.status === 200 || (this.total != null && this.available >= this.total)) this.done = true;
        retries = 0;
      } catch (error) {
        if (this.closed) break;
        retries++;
        if (retries > 3) throw error;
        if (retries >= 2) await this.refreshSource(this.available === 0 ? Math.min(retries - 1, 2) : 0).catch(() => {});
        await delay(Math.min(6000, retries * 700));
      }
    }
    this.signal();
  }
  async serve(req, res) {
    try {
      await this.waitFor(() => this.available > 0 || this.done);
      const match = /^bytes=(\d+)-(\d*)$/i.exec(req.headers.range || '');
      const start = match ? Number(match[1]) : 0;
      const requestedEnd = match && match[2] ? Number(match[2]) : start + CHUNK - 1;
      if (this.total != null && start >= this.total) {
        res.writeHead(416, { 'Content-Range': `bytes */${this.total}` }).end();
        return;
      }
      const end = this.total != null ? Math.min(requestedEnd, this.total - 1) : requestedEnd;
      const headers = { 'Content-Type': this.contentType, 'Accept-Ranges': 'bytes', 'Cache-Control': 'no-store' };
      if (this.total != null) {
        headers['Content-Range'] = `bytes ${start}-${end}/${this.total}`;
        headers['Content-Length'] = String(end - start + 1);
        res.writeHead(206, headers);
      } else {
        res.writeHead(200, headers);
      }
      let position = start;
      const buffer = Buffer.allocUnsafe(64 * 1024);
      while (!res.destroyed && position <= end) {
        await this.waitFor(() => this.available > position || this.done);
        if (this.available <= position) break;
        const size = Math.min(buffer.length, this.available - position, end - position + 1);
        const { bytesRead } = await this.handle.read(buffer, 0, size, position);
        if (!bytesRead) break;
        position += bytesRead;
        if (!res.write(buffer.subarray(0, bytesRead))) await once(res, 'drain');
      }
      res.end();
    } catch (error) {
      if (!res.headersSent) res.writeHead(502, { 'Content-Type': 'text/plain' });
      res.end(error.message);
    }
  }
  async close() {
    this.closed = true;
    this.signal();
    await this.handle?.close().catch(() => {});
    await fsp.rm(this.file, { force: true }).catch(() => {});
  }
}

class StreamServer {
  constructor(directory) {
    this.directory = directory;
    this.sessions = new Map();
    this.byTrack = new Map();
    this.server = http.createServer((req, res) => this.route(req, res));
  }
  async start() {
    await fsp.mkdir(this.directory, { recursive: true });
    this.server.listen(0, '127.0.0.1');
    await once(this.server, 'listening');
    this.port = this.server.address().port;
  }
  async create(resolver, trackKey) {
    const cached = trackKey && this.byTrack.get(trackKey);
    if (cached && !cached.closed && !cached.error) return this.address(cached);
    let lastError;
    // Each candidate is downloaded into a separate file. A rejected source
    // can never contaminate the bytes sent to Chromium's media decoder.
    for (let candidate = 0; candidate < 3; candidate++) {
      const session = new StreamSession(this.directory, retry => resolver(Math.min(candidate + retry, 2)));
      this.sessions.set(session.id, session);
      try {
        await session.start();
        await session.waitFor(() => session.done ||
          (session.total != null && session.available >= Math.min(START_BUFFER, session.total)));
        if (!session.available || (session.done && session.total != null && session.available !== session.total)) {
          throw new Error('La canción no se recibió correctamente.');
        }
        if (trackKey) this.byTrack.set(trackKey, session);
        while (this.sessions.size > 3) {
          const [oldest] = this.sessions.keys();
          const stale = this.sessions.get(oldest);
          this.sessions.delete(oldest);
          for (const [key, value] of this.byTrack) if (value === stale) this.byTrack.delete(key);
          void stale?.close();
        }
        return this.address(session);
      } catch (error) {
        lastError = error;
        this.sessions.delete(session.id);
        await session.close();
      }
    }
    throw lastError || new Error('No se pudo preparar la canción.');
  }
  address(session) {
    return { url: `http://127.0.0.1:${this.port}/audio/${session.id}/${session.token}`, id: session.id };
  }
  route(req, res) {
    if (req.method !== 'GET') { res.writeHead(405).end(); return; }
    const [, , id, token] = req.url.split('/');
    const session = this.sessions.get(id);
    if (!session || token !== session.token) { res.writeHead(404).end(); return; }
    void session.serve(req, res);
  }
  async close() {
    this.server.close();
    await Promise.all([...this.sessions.values()].map(session => session.close()));
    this.sessions.clear();
    this.byTrack.clear();
  }
}

module.exports = { StreamServer };
