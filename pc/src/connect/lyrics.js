const fs = require('node:fs/promises');
const path = require('node:path');
const crypto = require('node:crypto');

function parseLrc(text = '') {
  const offset = Number(text.match(/\[offset:([+-]?\d+)\]/i)?.[1] || 0) / 1000;
  const lines = [];
  for (const raw of text.split(/\r?\n/)) {
    const stamps = [...raw.matchAll(/\[(\d+):(\d{2})(?:[.:](\d+))?\]/g)];
    const words = raw.replace(/\[[^\]]*\]/g, '').replace(/<\d+:\d+(?:\.\d+)?>/g, '').trim();
    for (const stamp of stamps) {
      const time = Number(stamp[1]) * 60 + Number(stamp[2]) + Number(`0.${stamp[3] || 0}`) + offset;
      lines.push({ time: Math.max(0, time), text: words });
    }
  }
  return lines.sort((a, b) => a.time - b.time);
}

class LyricsService {
  constructor(directory, engine, request = fetch) {
    this.directory = directory;
    this.engine = engine;
    this.request = request;
    this.pending = new Map();
  }
  get(item) {
    const key = crypto.createHash('sha256').update(JSON.stringify([item.source, item.id, item.name || item.title, item.artists || item.artist, item.duration_ms])).digest('hex');
    if (!this.pending.has(key)) this.pending.set(key, this.load(item, key).finally(() => this.pending.delete(key)));
    return this.pending.get(key);
  }
  async load(item, key) {
    const file = path.join(this.directory, `${key}.json`);
    try {
      const cached = JSON.parse(await fs.readFile(file, 'utf8'));
      if (cached.lines?.length || Date.now() - cached.checkedAt < 3600000) return cached;
    } catch {}
    const title = String(item.name || item.title || '');
    const artist = String(item.artists || item.artist || '');
    const durationMs = Number(item.duration_ms || item.durationMs || 0);
    let text = '', plain = '', source = '';
    try {
      const query = new URLSearchParams({ track_name: title, artist_name: artist, duration: String(Math.round(durationMs / 1000)) });
      const response = await this.request(`https://lrclib.net/api/get?${query}`, {
        signal: AbortSignal.timeout(6500), headers: { 'User-Agent': 'RMusic-Roku/1.0' }
      });
      if (response.ok) {
        const record = await response.json();
        text = record.syncedLyrics || ''; plain = record.plainLyrics || ''; source = 'LRCLIB';
      }
    } catch {}
    if (!parseLrc(text).length) {
      try {
        const result = await this.engine.call('lyrics', {
          spotifyID: item.source === 'spotify-web' ? String(item.id) : String(item.spotify_id || ''),
          title, artist, durationMs
        }, 22000);
        if (parseLrc(result?.lyrics || '').length) { text = result.lyrics; source = result.source || 'RMusic'; }
        else if (!plain) plain = result?.lyrics || '';
      } catch {}
    }
    const lines = parseLrc(text);
    const result = { lines, synced: lines.length > 0, plain: lines.length ? '' : plain, source, checkedAt: Date.now() };
    await fs.mkdir(this.directory, { recursive: true });
    await fs.writeFile(file, JSON.stringify(result)).catch(() => {});
    return result;
  }
}
module.exports = { LyricsService, parseLrc };
