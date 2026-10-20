const fs = require('node:fs/promises');
const path = require('node:path');
const crypto = require('node:crypto');

const timed = text => /^\[\d{1,3}:\d{2}(?:\.\d+)?\]/m.test(text || '');

class LyricsService {
  constructor(directory, backend) {
    this.directory = directory;
    this.backend = backend;
    this.pending = new Map();
  }
  async get(song) {
    const key = crypto.createHash('sha256').update(JSON.stringify([song.id, song.title || song.name, song.artist || song.artists, song.durationMs || song.duration_ms])).digest('hex');
    if (this.pending.has(key)) return this.pending.get(key);
    const task = this.load(song, key).finally(() => this.pending.delete(key));
    this.pending.set(key, task);
    return task;
  }
  async load(song, key) {
    const file = path.join(this.directory, key + '.json');
    try {
      const cached = JSON.parse(await fs.readFile(file, 'utf8'));
      if (cached?.lyrics) return cached;
    } catch {}
    const title = song.title || song.name || '';
    const artist = song.artist || song.artists || '';
    const duration = Number(song.durationMs || song.duration_ms || 0);
    let result = null;
    if (song.file) {
      const sidecar = path.join(path.dirname(song.file), path.parse(song.file).name + '.lrc');
      try {
        const lyrics = await fs.readFile(sidecar, 'utf8');
        if (lyrics.trim()) result = { lyrics, source: 'Archivo LRC' };
      } catch {}
      if (!result) {
        try {
          const embedded = await this.backend().call('lyrics', { path: song.file, title, artist, durationMs: duration });
          if (embedded?.lyrics) result = embedded;
        } catch {}
      }
    }
    if (!result || !timed(result.lyrics)) {
      try {
        const query = new URLSearchParams({ track_name: title, artist_name: artist, duration: String(Math.round(duration / 1000)) });
        const response = await fetch(`https://lrclib.net/api/get?${query}`, { signal: AbortSignal.timeout(7000), headers: { 'User-Agent': 'RMusic-PC/2.0' } });
        if (response.ok) {
          const record = await response.json();
          result = { lyrics: record.syncedLyrics || record.plainLyrics || '', source: 'LRCLIB' };
        }
      } catch {}
    }
    if (!result || !timed(result.lyrics)) {
      try {
        const fromEngine = await this.backend().call('lyrics', {
          spotifyID: song.spotify_id || '', title, artist, durationMs: duration
        }, 25000);
        if (fromEngine?.lyrics && (timed(fromEngine.lyrics) || !result?.lyrics)) result = fromEngine;
      } catch {}
    }
    if (!result?.lyrics) result = { lyrics: '', source: '' };
    await fs.mkdir(this.directory, { recursive: true });
    await fs.writeFile(file, JSON.stringify(result)).catch(() => {});
    return result;
  }
}

module.exports = { LyricsService, timed };
