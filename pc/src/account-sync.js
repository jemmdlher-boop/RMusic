const crypto = require('node:crypto');
const { CLOUD_URL } = require('./cloud-sync');
const digest = value => crypto.createHash('sha256').update(value).digest('hex');
const same = (a, b) => JSON.stringify(a) === JSON.stringify(b);
const text = value => String(value || '');
const content = item => ({ name: item.name || '', tracks: (item.tracks || []).map(track => ({
  source: text(track.source), id: text(track.id), title: text(track.title), artist: text(track.artist),
  album: text(track.album), art: text(track.art), durationMs: Number(track.durationMs) || 0
})), deleted: !!item.deleted });

class AccountSync {
  constructor(store, vault, songs = () => []) {
    this.store = store; this.vault = vault; this.songs = songs;
    this.pending = null; this.running = null;
  }
  status() {
    const saved = this.vault.get();
    return { connected: !!saved && saved.expiresAt > Date.now(), profile: saved?.profile || null };
  }
  async request(action, method = 'GET', body, auth = true, accountKey) {
    const saved = this.vault.get();
    if (auth && (!saved || saved.expiresAt < Date.now())) throw new Error('Vuelve a vincular este dispositivo.');
    if (accountKey && saved?.profile.accountKey !== accountKey) throw new Error('La cuenta cambió; sincronización cancelada.');
    const base = CLOUD_URL.split('/api/sync')[0];
    if (!base.startsWith('https://')) throw new Error('El servicio de cuentas requiere HTTPS.');
    const response = await fetch(base + '/api/account/' + action, {
      method, redirect: 'error', signal: AbortSignal.timeout(15000),
      headers: { ...(auth ? { Authorization: 'Bearer ' + saved.token } : {}), 'Content-Type': 'application/json' },
      body: body ? JSON.stringify(body) : undefined
    });
    const result = await response.json();
    if (!response.ok) throw new Error(result.error || 'No se pudo acceder a la cuenta.');
    return result;
  }
  async pair() {
    this.pending = await this.request('pair', 'POST', { label: 'RMusic PC' }, false);
    return { userCode: this.pending.userCode, expiresAt: Date.now() + this.pending.expiresIn * 1000 };
  }
  async poll() {
    if (!this.pending) return this.status();
    const pending = this.pending;
    const result = await this.request('poll', 'POST', { deviceCode: pending.deviceCode }, false);
    if (this.pending !== pending) return this.status();
    if (result.pending) return { connected: false, pending: true };
    this.vault.set(result); this.pending = null;
    await this.sync();
    return this.status();
  }
  cancelPair() { this.pending = null; }
  async logout() {
    try { if (this.status().connected) await this.request('logout', 'POST', {}); }
    finally { this.vault.clear(); this.pending = null; }
    return this.status();
  }
  sync() {
    if (this.running) return this.running;
    this.running = this.performSync().finally(() => { this.running = null; });
    return this.running;
  }
  async performSync() {
    if (!this.status().connected) return false;
    const accountKey = this.status().profile.accountKey;
    const snapshot = JSON.parse(JSON.stringify(this.store.data.playlists));
    this.store.data.accountBaselines ||= {};
    const baseline = this.store.data.accountBaselines[accountKey] || {};
    const changes = [];
    const localIds = new Set();
    for (const playlist of snapshot) {
      if (playlist.accountOwner && playlist.accountOwner !== accountKey) continue;
      const id = playlist.cloudId || 'pc-' + digest(String(this.store.data.settings.syncDeviceId) + ':' + playlist.id);
      localIds.add(id);
      const tracks = [];
      for (const songId of playlist.songIds || []) {
        const item = this.songs().find(song => song.id === songId) || playlist.onlineItems?.[songId];
        if (!item) continue;
        tracks.push({ source: item.file || item.matchOnly ? '' : text(item.source), id: item.file || item.matchOnly ? '' : text(item.id),
          title: item.title || item.name || '', artist: item.artist || item.artists || '', album: item.album || item.album_name || '',
          art: /^https:\/\//i.test(item.artwork || item.cover_url || item.art || '') ? item.artwork || item.cover_url || item.art : '',
          durationMs: Number(item.durationMs || item.duration_ms) || 0 });
      }
      if (tracks.length !== (playlist.songIds || []).length) continue;
      const value = content({ name: playlist.name, tracks });
      const previous = baseline[id];
      if (!previous || !same(content(previous), value)) changes.push({ ...value, id, version: previous?.version || 0,
        editId: digest(id + ':' + (previous?.version || 0) + ':' + JSON.stringify(value)) });
    }
    for (const [id, previous] of Object.entries(baseline)) {
      if (!localIds.has(id) && !previous.deleted) changes.push({ id, version: previous.version, name: previous.name, tracks: [], deleted: true,
        editId: digest('delete:' + id + ':' + previous.version) });
    }
    const response = await this.request('library', changes.length ? 'PUT' : 'GET', changes.length ? { changes } : undefined, true, accountKey);
    if (this.status().profile?.accountKey !== accountKey) return false;
    const incoming = response.state?.playlists || [];
    // Retain edits made during the request; a later pass will send them.
    if (!same(snapshot, this.store.data.playlists)) return false;
    const result = snapshot.filter(item => item.accountOwner && item.accountOwner !== accountKey);
    // Unsynchronized playlists whose tracks have not been scanned remain local.
    for (const item of snapshot) {
      const id = item.cloudId || 'pc-' + digest(String(this.store.data.settings.syncDeviceId) + ':' + item.id);
      if (!incoming.some(entry => entry.id === id) && !result.includes(item)) result.push(item);
    }
    for (const entry of incoming) {
      if (entry.deleted) continue;
      const existing = snapshot.find(item => item.cloudId === entry.id || 'pc-' + digest(String(this.store.data.settings.syncDeviceId) + ':' + item.id) === entry.id);
      const onlineItems = {}, songIds = [];
      for (const track of entry.tracks) {
        const local = this.songs().find(song => text(song.title).toLowerCase() === text(track.title).toLowerCase() && text(song.artist).toLowerCase() === text(track.artist).toLowerCase());
        if (local) { songIds.push(local.id); continue; }
        const source = track.source === 'rmusic-spotify-youtube' ? 'spotify-web' : track.source || 'spotify-web';
        const item = { id: track.id || 'match-' + digest(track.title + track.artist).slice(0, 20), source, item_type: 'track',
          name: track.title, artists: track.artist, album_name: track.album, artwork: track.art, duration_ms: track.durationMs, matchOnly: !track.id };
        const key = `${source}:track:${item.id}`;
        onlineItems[key] = item; songIds.push(key);
      }
      result.push({ id: existing?.id || entry.id, cloudId: entry.id, accountOwner: accountKey, name: entry.name, songIds, onlineItems });
    }
    this.store.data.playlists = result;
    this.store.data.accountBaselines[accountKey] = Object.fromEntries(incoming.map(item => [item.id, item]));
    this.store.flush();
    return true;
  }
}
module.exports = { AccountSync, content };
