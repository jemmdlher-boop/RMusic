let CLOUD_URL = process.env.RMUSIC_CLOUD_SYNC_URL || '';
try { CLOUD_URL ||= require('./cloud-config').syncUrl; } catch { }
const LOCAL_URL = 'http://127.0.0.1:8766/rmusic-connect/api/sync?profile=default';
const crypto = require('node:crypto');

class CloudSync {
  constructor(store) {
    this.store = store;
    this.revision = null;
    this.remote = {};
    this.timer = null;
    this.running = Promise.resolve();
    this.deviceId = this.store.data.settings?.syncDeviceId || `pc-${crypto.randomUUID()}`;
    this.store.data.settings ||= {};
    this.store.data.settings.syncDeviceId = this.deviceId;
    this.lastPlaybackEvent = null;
  }

  async request(method = 'GET', body) {
    const controller = new AbortController();
    const timeout = setTimeout(() => controller.abort(), 15000);
    try {
      let response;
      try {
        response = await fetch(LOCAL_URL, {
          method, headers: body ? { 'Content-Type': 'application/json' } : undefined,
          body: body ? JSON.stringify(body) : undefined, signal: controller.signal
        });
        if (!response.ok && response.status !== 409) throw new Error(`RMusic Connect respondió ${response.status}`);
      } catch (_) {
        response = await fetch(CLOUD_URL, {
        method,
        headers: body ? { 'Content-Type': 'application/json' } : undefined,
        body: body ? JSON.stringify(body) : undefined,
        signal: controller.signal
        });
      }
      const value = await response.json();
      if (!response.ok) {
        const error = new Error(value.error || `RMusic Cloud respondió ${response.status}`);
        error.status = response.status;
        error.current = value;
        throw error;
      }
      return value;
    } finally { clearTimeout(timeout); }
  }

  async pull(applyLocal = true) {
    try {
      const record = await this.request();
      this.revision = record.revision;
      this.remote = record.state || {};
      if (!applyLocal || this.store.data.accountSessionActive || this.store.data.playlists?.some(item => item.accountOwner)) return true;
      const pc = this.remote.pc;
      if (!pc || typeof pc !== 'object') return false;
      if (Array.isArray(pc.playlists)) this.store.data.playlists = pc.playlists;
      if (Array.isArray(pc.favorites)) this.store.data.favorites = pc.favorites;
      if (Array.isArray(pc.history)) this.store.data.history = pc.history;
      if (pc.playCounts && typeof pc.playCounts === 'object') this.store.data.playCounts = pc.playCounts;
      this.store.flush();
      return true;
    } catch (error) {
      console.warn('[RMusic Cloud] No se pudo recuperar el estado:', error.message);
      return false;
    }
  }

  schedule() {
    clearTimeout(this.timer);
    this.timer = setTimeout(() => { this.timer = null; void this.push(); }, 900);
  }

  push() {
    if (this.store.data.accountSessionActive || this.store.data.playlists?.some(item => item.accountOwner)) return Promise.resolve(true);
    this.running = this.running.then(async () => {
      for (let attempt = 0; attempt < 2; attempt++) {
        if (this.revision === null && !await this.pull(false)) return false;
        this.remote.pc = {
          playlists: this.store.data.playlists,
          favorites: this.store.data.favorites,
          history: this.store.data.history,
          playCounts: this.store.data.playCounts,
          updatedAt: new Date().toISOString()
        };
        try {
          const saved = await this.request('PUT', { revision: this.revision, state: this.remote });
          this.revision = saved.revision;
          this.remote = saved.state || this.remote;
          return true;
        } catch (error) {
          if (error.status !== 409 || attempt) {
            console.warn('[RMusic Cloud] No se pudo sincronizar:', error.message);
            return false;
          }
          this.revision = error.current.revision;
          this.remote = error.current.state || {};
        }
      }
      return false;
    });
    return this.running;
  }

  publishPlayback(playback) {
    this.running = this.running.then(async () => {
      for (let attempt = 0; attempt < 2; attempt++) {
        if (!await this.pull(false)) return false;
        const eventId = `${this.deviceId}-${Date.now()}-${crypto.randomUUID()}`;
        this.remote.playback = { ...playback, eventId, origin: this.deviceId, updatedAt: Date.now() };
        try {
          const saved = await this.request('PUT', { revision: this.revision, state: this.remote });
          this.revision = saved.revision;
          this.remote = saved.state || this.remote;
          this.lastPlaybackEvent = eventId;
          return true;
        } catch (error) {
          if (error.status !== 409 || attempt) return false;
          this.revision = error.current.revision;
          this.remote = error.current.state || {};
        }
      }
      return false;
    });
    return this.running;
  }

  async pollPlayback() {
    try {
      const record = await this.request();
      this.revision = record.revision;
      this.remote = record.state || {};
      const playback = this.remote.playback;
      if (!playback || playback.origin === this.deviceId || playback.eventId === this.lastPlaybackEvent) return null;
      this.lastPlaybackEvent = playback.eventId;
      return playback;
    } catch { return null; }
  }
}

module.exports = { CloudSync, CLOUD_URL };
