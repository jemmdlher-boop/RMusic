const fs = require('node:fs');
const path = require('node:path');
const crypto = require('node:crypto');

const localId = file => `local:${crypto.createHash('sha256').update(file.toLowerCase()).digest('hex')}`;
function legacyId(id) {
  try {
    const file = Buffer.from(String(id), 'base64').toString('utf8');
    return path.isAbsolute(file) ? localId(file) : null;
  } catch { return null; }
}

const defaults = () => ({
  files: [],
  folders: [],
  metadata: {},
  playlists: [],
  favorites: [],
  history: [],
  playCounts: {},
  downloads: [],
  lyricOffsets: {},
  settings: {
    provider: 'ytmusic-spotiflac',
    dynamicColor: true,
    blur: true,
    automaticLyrics: true,
    downloadFolder: '',
    shuffle: false,
    repeat: 'off'
  }
});

class StateStore {
  constructor(directory) {
    this.file = path.join(directory, 'state.json');
    try { this.data = { ...defaults(), ...JSON.parse(fs.readFileSync(this.file, 'utf8')) }; }
    catch { this.data = defaults(); }
    this.data.settings = { ...defaults().settings, ...this.data.settings };
    this.importLegacy(path.join(path.dirname(directory), 'rmusic-desktop', 'library.json'));
    this.timer = null;
  }
  importLegacy(file) {
    if (this.data.legacyImported) return;
    this.data.legacyImported = true;
    let old;
    try { old = JSON.parse(fs.readFileSync(file, 'utf8')); }
    catch { return; }
    const paths = Array.isArray(old.paths) ? old.paths.filter(item => typeof item === 'string' && fs.existsSync(item)) : [];
    this.data.files = [...new Set([...this.data.files, ...paths])];
    const oldPlaylists = Array.isArray(old.playlists) ? old.playlists : [];
    for (const playlist of oldPlaylists) {
      if (!playlist?.name || this.data.playlists.some(item => item.name === playlist.name)) continue;
      const songIds = (playlist.songs || []).map(legacyId).filter(Boolean);
      this.data.playlists.push({ id: `legacy-${playlist.id}`, name: playlist.name, songIds });
    }
    this.data.favorites = [...new Set([...this.data.favorites,
      ...(Array.isArray(old.favorites) ? old.favorites.map(legacyId).filter(Boolean) : [])])];
    for (const [id, count] of Object.entries(old.counts || {})) {
      const converted = legacyId(id);
      if (converted && Number.isFinite(Number(count))) this.data.playCounts[converted] = Number(count);
    }
    const recent = Object.entries(old.recent || {}).sort((a, b) => Number(b[1]) - Number(a[1]))
      .map(([id]) => legacyId(id)).filter(Boolean);
    this.data.history = [...new Set([...this.data.history, ...recent])].slice(0, 70);
  }
  save() {
    if (this.timer) clearTimeout(this.timer);
    this.timer = setTimeout(() => {
      this.timer = null;
      const temp = this.file + '.tmp';
      fs.writeFileSync(temp, JSON.stringify(this.data, null, 2));
      fs.renameSync(temp, this.file);
    }, 200);
  }
  flush() {
    if (this.timer) clearTimeout(this.timer);
    const temp = this.file + '.tmp';
    fs.writeFileSync(temp, JSON.stringify(this.data, null, 2));
    fs.renameSync(temp, this.file);
  }
  snapshot() {
    const { metadata, ...other } = this.data;
    return { ...other, metadata: undefined };
  }
}

module.exports = { StateStore };
