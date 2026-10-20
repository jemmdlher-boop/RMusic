const fs = require('node:fs/promises');
const path = require('node:path');
const crypto = require('node:crypto');
const { pathToFileURL } = require('node:url');

const AUDIO = new Set(['.mp3', '.m4a', '.aac', '.flac', '.wav', '.ogg', '.opus', '.wma']);
const idFor = file => crypto.createHash('sha256').update(file.toLowerCase()).digest('hex');

async function walk(folder, output = [], depth = 0) {
  if (depth > 12 || output.length > 30000) return output;
  let entries;
  try { entries = await fs.readdir(folder, { withFileTypes: true }); }
  catch { return output; }
  for (const entry of entries) {
    const full = path.join(folder, entry.name);
    if (entry.isDirectory()) await walk(full, output, depth + 1);
    else if (entry.isFile() && AUDIO.has(path.extname(entry.name).toLowerCase())) output.push(full);
  }
  return output;
}

class Library {
  constructor(state, directory) {
    this.state = state;
    this.artworkDir = path.join(directory, 'artwork');
  }
  async song(file) {
    let stats;
    try { stats = await fs.stat(file); }
    catch { return null; }
    const id = idFor(file);
    const cached = this.state.data.metadata[id];
    if (cached && cached.size === stats.size && cached.mtime === stats.mtimeMs) return cached.song;
    let common = {}, format = {};
    try {
      const metadata = await import('music-metadata');
      ({ common, format } = await metadata.parseFile(file, { duration: true, skipCovers: false }));
    } catch {}
    let artwork = null;
    const picture = common.picture?.[0];
    if (picture && picture.data.length < 5 * 1024 * 1024) {
      await fs.mkdir(this.artworkDir, { recursive: true });
      const extension = picture.format?.includes('png') ? 'png' : 'jpg';
      const cover = path.join(this.artworkDir, `${id}.${extension}`);
      await fs.writeFile(cover, picture.data).catch(() => {});
      artwork = pathToFileURL(cover).href;
    }
    const song = {
      id: `local:${id}`, file, url: pathToFileURL(file).href,
      title: common.title || path.basename(file, path.extname(file)),
      artist: common.artist || 'Artista desconocido',
      album: common.album || 'Álbum desconocido',
      durationMs: Math.round((format.duration || 0) * 1000),
      artwork, dateAdded: stats.birthtimeMs || stats.mtimeMs,
      kind: 'track', downloaded: true
    };
    this.state.data.metadata[id] = { size: stats.size, mtime: stats.mtimeMs, song };
    return song;
  }
  async scan() {
    const paths = new Set(this.state.data.files);
    for (const folder of this.state.data.folders) {
      for (const file of await walk(folder)) paths.add(file);
    }
    const all = [...paths].filter(file => AUDIO.has(path.extname(file).toLowerCase()));
    const songs = [];
    let cursor = 0;
    async function worker(library) {
      while (cursor < all.length) {
        const file = all[cursor++];
        const song = await library.song(file);
        if (song) songs.push(song);
      }
    }
    await Promise.all(Array.from({ length: Math.min(4, all.length) }, () => worker(this)));
    this.state.save();
    return songs.sort((a, b) => a.title.localeCompare(b.title, 'es'));
  }
  async addFiles(files) {
    this.state.data.files = [...new Set([...this.state.data.files, ...files])];
    this.state.save();
    return this.scan();
  }
  async addFolder(folder) {
    this.state.data.folders = [...new Set([...this.state.data.folders, folder])];
    this.state.save();
    return this.scan();
  }
  remove(file) {
    this.state.data.files = this.state.data.files.filter(item => item !== file);
    this.state.data.folders = this.state.data.folders.filter(folder => !file.toLowerCase().startsWith((folder + path.sep).toLowerCase()));
    delete this.state.data.metadata[idFor(file)];
    this.state.save();
  }
}

module.exports = { Library, AUDIO, idFor };
