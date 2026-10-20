const fs = require('node:fs/promises');
const path = require('node:path');
const crypto = require('node:crypto');
const { once } = require('node:events');

const delay = ms => new Promise(resolve => setTimeout(resolve, ms));
const INITIAL_BYTES = 192 * 1024;
const REQUEST_BYTES = 1024 * 1024;

class AudioSession {
  constructor(directory, resolver) {
    this.id = crypto.randomUUID();
    this.file = path.join(directory, `${this.id}.audio`);
    this.resolver = resolver;
    this.available = 0;
    this.total = null;
    this.mime = 'audio/mp4';
    this.done = false;
    this.closed = false;
    this.error = null;
    this.waiters = new Set();
  }
  signal() { for (const notify of this.waiters) notify(); this.waiters.clear(); }
  async wait(predicate) {
    while (!predicate() && !this.error && !this.closed) {
      await new Promise(resolve => {
        this.waiters.add(resolve);
        setTimeout(() => { this.waiters.delete(resolve); resolve(); }, 500);
      });
    }
    if (this.error) throw this.error;
    if (this.closed) throw new Error('La sesion termino.');
  }
  async start() {
    await fs.mkdir(path.dirname(this.file), { recursive: true });
    this.handle = await fs.open(this.file, 'w+');
    this.source = await this.resolver(0);
    this.fill().catch(error => { this.error = error; this.signal(); });
    await this.wait(() => this.total !== null && (this.available >= Math.min(INITIAL_BYTES, this.total) || this.done));
    if (!this.available) throw new Error('No llegaron datos de audio.');
    const sample = Buffer.alloc(16);
    await this.handle.read(sample, 0, sample.length, 0);
    if (sample.subarray(0, 4).toString() === 'fLaC') this.mime = 'audio/flac';
    else if (sample.subarray(0, 4).equals(Buffer.from([0x1a, 0x45, 0xdf, 0xa3]))) this.mime = 'audio/webm';
    else if (sample.subarray(0, 3).toString() === 'ID3' || (sample[0] === 0xff && (sample[1] & 0xe0) === 0xe0)) this.mime = 'audio/mpeg';
    else if (sample.subarray(4, 8).toString() === 'ftyp') this.mime = 'audio/mp4';
  }
  async fill() {
    if (this.source.file_path) {
      let input;
      let complete = false;
      try {
        const stat = await fs.stat(this.source.file_path);
        if (!stat.isFile() || stat.size <= 0) throw new Error('El archivo temporal no contiene audio.');
        this.total = stat.size;
        this.signal();
        input = await fs.open(this.source.file_path, 'r');
        const buffer = Buffer.allocUnsafe(256 * 1024);
        while (!this.closed && this.available < this.total) {
          const { bytesRead } = await input.read(buffer, 0, Math.min(buffer.length, this.total - this.available), this.available);
          if (bytesRead <= 0) throw new Error('El archivo temporal terminó antes de tiempo.');
          let written = 0;
          while (written < bytesRead) {
            const result = await this.handle.write(buffer, written, bytesRead - written, this.available);
            if (result.bytesWritten <= 0) throw new Error('No se pudo guardar el audio temporal.');
            this.available += result.bytesWritten;
            written += result.bytesWritten;
          }
          this.signal();
        }
        complete = this.available >= this.total;
      } finally {
        await input?.close().catch(() => {});
        if (this.source.temporary_root) await fs.rm(this.source.temporary_root, { recursive: true, force: true }).catch(() => {});
        this.done = complete;
        this.signal();
      }
      return;
    }
    let failures = 0;
    while (!this.closed && !this.done) {
      const start = this.available;
      try {
        if (this.total !== null && start >= this.total) { this.done = true; break; }
        const size = Math.min(Number(this.source.chunk_size) || REQUEST_BYTES, REQUEST_BYTES);
        const end = this.total === null ? start + size - 1 : Math.min(this.total - 1, start + size - 1);
        const headers = { ...(this.source.headers || {}), Range: `bytes=${start}-${end}`, 'Accept-Encoding': 'identity' };
        const response = await fetch(this.source.url, { headers, redirect: 'follow', signal: AbortSignal.timeout(35000) });
        if ([401, 403, 404, 410].includes(response.status)) throw new Error(`Enlace vencido (${response.status}).`);
        if (!response.ok || (start > 0 && response.status !== 206)) throw new Error(`Bloque invalido (${response.status}).`);
        const range = /^bytes\s+(\d+)-(\d+)\/(\d+)$/i.exec(response.headers.get('content-range') || '');
        if (response.status === 206 && (!range || Number(range[1]) !== start)) throw new Error('El servidor entrego un rango incorrecto.');
        const length = Number(response.headers.get('content-length'));
        const total = range ? Number(range[3]) : response.status === 200 ? length : NaN;
        if (!Number.isSafeInteger(total) || total <= 0) throw new Error('La fuente no informo el tamano del audio.');
        if (this.total !== null && this.total !== total) throw new Error('La fuente cambio de archivo.');
        this.total = total;
        const mime = (response.headers.get('content-type') || '').split(';')[0].trim();
        if (mime.startsWith('audio/')) this.mime = mime;
        this.signal();
        const reader = response.body?.getReader();
        if (!reader) throw new Error('Respuesta sin audio.');
        let received = 0;
        for (;;) {
          const { done, value } = await reader.read();
          if (done) break;
          if (!value?.length) continue;
          let written = 0;
          while (written < value.length) {
            const result = await this.handle.write(value, written, value.length - written, this.available);
            if (result.bytesWritten <= 0) throw new Error('No se pudo guardar el bloque temporal.');
            this.available += result.bytesWritten;
            written += result.bytesWritten;
          }
          received += value.length;
          this.signal();
        }
        if (!received) throw new Error('Bloque vacio.');
        const expected = range ? Number(range[2]) - start + 1 : length;
        if (Number.isFinite(expected) && received < expected) throw new Error('El servidor corto el bloque antes de tiempo.');
        if (response.status === 200 || this.available >= this.total) this.done = true;
        failures = 0;
      } catch (error) {
        if (this.closed) break;
        failures++;
        if (failures > 4) throw error;
        if (failures >= 2) {
          const refreshed = await this.resolver(this.available === 0 ? Math.min(failures - 1, 2) : 0);
          if (this.available > 0 && refreshed.provider !== this.source.provider) throw new Error('La fuente cambio durante la cancion.');
          this.source = refreshed;
        }
        await delay(Math.min(3000, failures * 450));
      }
    }
    this.signal();
  }
  async serve(req, res) {
    try {
      await this.wait(() => this.total !== null && this.available > 0);
      const match = /^bytes=(\d+)-(\d*)$/i.exec(req.headers.range || '');
      const start = match ? Number(match[1]) : 0;
      if (!Number.isSafeInteger(start) || start >= this.total) { res.writeHead(416, { 'Content-Range': `bytes */${this.total}` }).end(); return; }
      const end = match && match[2] ? Math.min(Number(match[2]), this.total - 1) : this.total - 1;
      if (!Number.isSafeInteger(end) || end < start) { res.writeHead(416).end(); return; }
      const headers = { 'Content-Type': this.mime, 'Content-Length': String(end - start + 1), 'Accept-Ranges': 'bytes', 'Cache-Control': 'no-store' };
      if (match) headers['Content-Range'] = `bytes ${start}-${end}/${this.total}`;
      res.writeHead(match ? 206 : 200, headers);
      if (req.method === 'HEAD') { res.end(); return; }
      let position = start;
      const buffer = Buffer.allocUnsafe(64 * 1024);
      while (!res.destroyed && position <= end) {
        await this.wait(() => this.available > position || this.done);
        if (this.available <= position) break;
        const size = Math.min(buffer.length, this.available - position, end - position + 1);
        const { bytesRead } = await this.handle.read(buffer, 0, size, position);
        if (bytesRead <= 0) break;
        position += bytesRead;
        if (!res.write(buffer.subarray(0, bytesRead))) await once(res, 'drain');
      }
      if (position <= end && !res.destroyed) throw new Error('El audio termino antes de completar el rango.');
      res.end();
    } catch (error) {
      if (!res.headersSent) res.writeHead(502, { 'Content-Type': 'text/plain' });
      if (res.headersSent && res.statusCode < 400) res.destroy(error);
      else res.end(error.message);
    }
  }
  async close() {
    this.closed = true; this.signal();
    await this.handle?.close().catch(() => {});
    await fs.rm(this.file, { force: true }).catch(() => {});
  }
}

class StreamPool {
  constructor(directory) { this.directory = directory; this.sessions = new Map(); this.tracks = new Map(); }
  async prepare(key, resolver) {
    const cached = this.tracks.get(key);
    if (cached && !cached.error && !cached.closed) return cached;
    const attempt = async (candidate, initialRetry = 0) => {
      const session = new AudioSession(this.directory, retry => resolver(candidate, Math.max(initialRetry, retry)));
      try {
        await session.start();
        if (!['audio/mp4', 'audio/x-m4a', 'video/mp4', 'audio/mpeg', 'audio/mp3'].includes(session.mime)) {
          throw new Error('Formato no compatible con Roku.');
        }
        return session;
      } catch (error) {
        await session.close();
        throw error;
      }
    };
    const initial = [attempt(0), attempt(1)];
    let session;
    try { session = await Promise.any(initial); }
    catch {
      let last;
      for (let retry = 1; retry <= 4 && !session; retry++) {
        try { session = await attempt(0, retry); } catch (error) { last = error; }
      }
      if (!session) {
        try { session = await attempt(2); } catch (error) { throw last || error; }
      }
    }
    void Promise.allSettled(initial).then(results => {
      for (const result of results) if (result.status === 'fulfilled' && result.value !== session) void result.value.close();
    });
    this.sessions.set(session.id, session); this.tracks.set(key, session);
    while (this.sessions.size > 4) {
      const oldest = this.sessions.keys().next().value;
      const stale = this.sessions.get(oldest); this.sessions.delete(oldest);
      for (const [track, item] of this.tracks) if (item === stale) this.tracks.delete(track);
      void stale.close();
    }
    return session;
  }
  async close() { await Promise.all([...this.sessions.values()].map(item => item.close())); }
}
module.exports = { AudioSession, StreamPool };
