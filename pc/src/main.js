const { app, BrowserWindow, dialog, ipcMain, shell, safeStorage } = require('electron');
const path = require('node:path');
const fs = require('node:fs');
const crypto = require('node:crypto');
const { spawn } = require('node:child_process');
const { BackendClient } = require('./backend-client');
const { StateStore } = require('./state');
const { Library } = require('./library');
const { StreamServer } = require('./stream');
const { LyricsService } = require('./lyrics');
const { CloudSync } = require('./cloud-sync');
const { AccountSync } = require('./account-sync');
let accountSync, accountSaveTimer;
function scheduleAccountSync() {
  clearTimeout(accountSaveTimer);
  accountSaveTimer = setTimeout(() => {
    void accountSync.sync().then(changed => { if (changed) send('cloud:changed', state.snapshot()); })
      .catch(error => send('app:error', error.message));
  }, 1000);
}

let window, state, cloudSync, library, backend, streamServer, lyricsService, songs = [];
let activeDownloads = 0;
let shuttingDown = false;
const downloadJobs = new Map();

const resources = (...parts) => path.join(app.isPackaged ? process.resourcesPath : path.join(__dirname, '..'), ...parts);
const send = (name, payload) => { if (window && !window.isDestroyed()) window.webContents.send(name, payload); };
const normalize = value => String(value || '').normalize('NFD').replace(/[\u0300-\u036f]/g, '').toLowerCase().replace(/[^a-z0-9]+/g, ' ').trim();

function masterKey(directory) {
  const file = path.join(directory, 'engine-key.bin');
  if (fs.existsSync(file)) {
    const content = fs.readFileSync(file);
    return (safeStorage.isEncryptionAvailable() ? safeStorage.decryptString(content) : content.toString('utf8'));
  }
  const key = crypto.randomBytes(32).toString('base64');
  fs.writeFileSync(file, safeStorage.isEncryptionAvailable() ? safeStorage.encryptString(key) : Buffer.from(key));
  return key;
}

function createWindow() {
  window = new BrowserWindow({
    width: 1360, height: 840, minWidth: 820, minHeight: 590,
    backgroundColor: '#0b1020', title: 'RMusic',
    icon: path.join(__dirname, '..', 'assets', 'icon.ico'),
    webPreferences: {
      preload: path.join(__dirname, 'preload.js'),
      nodeIntegration: false, contextIsolation: true, sandbox: false,
      webSecurity: true
    }
  });
  window.webContents.setWindowOpenHandler(({ url }) => {
    if (/^https:\/\//i.test(url)) void shell.openExternal(url);
    return { action: 'deny' };
  });
  window.loadFile(path.join(__dirname, 'index.html'));
}

function onlineRequest(item) {
  const source = item.source || state.data.settings.provider;
  return {
    source, provider_track_id: String(item.id || ''),
    spotify_id: source === 'spotify-web' ? String(item.id) : String(item.spotify_id || ''),
    deezer_id: source === 'deezer' ? String(item.id) : String(item.deezer_id || ''),
    tidal_id: source === 'tidal-web' ? String(item.id) : String(item.tidal_id || ''),
    qobuz_id: source === 'qobuz-web' ? String(item.id) : String(item.qobuz_id || ''),
    track_name: item.name || item.title || '',
    artist_name: item.artists || item.artist || '',
    album_name: item.album_name || item.album || '',
    isrc: item.isrc || '',
    duration_ms: Number(item.duration_ms || item.durationMs || 0)
  };
}

async function providers() {
  const items = await backend.call('providers');
  return Array.isArray(items) ? items : [];
}

async function resolveStream(item, retry = 0) {
  if (item.matchOnly) {
    const source = 'spotify-web';
    const found = await backend.call('search', { provider: source, query: `${item.name || item.title} ${item.artists || item.artist}`, options: { limit: 8 } });
    const candidates = Array.isArray(found) ? found : found?.items || [];
    const match = candidates.find(value => (value.item_type || value.type || 'track') === 'track');
    if (!match) throw new Error('No se encontró esta canción en el catálogo.');
    item = { ...match, source, matchOnly: false };
  }
  const request = onlineRequest(item);
  const all = await providers();
  const candidates = all.filter(p => p.enabled && p.has_download_provider && p.status !== 'error')
    .sort((a, b) => {
      const priority = id => id === request.source ? 0 : id === 'soundcloud' ? 1 : id === 'ytmusic-spotiflac' ? 2 : 3;
      return priority(a.id) - priority(b.id);
    });
  let last;
  for (const provider of candidates) {
    try {
      const resolved = await backend.call('stream', {
        provider: provider.id,
        request: { ...request, stream_skip_candidates: retry }
      }, 70000);
      return { ...resolved, provider: provider.id };
    } catch (error) { last = error; }
  }
  throw last || new Error('No hay ninguna extensión activa que pueda reproducir esta canción.');
}

function downloadFolder() {
  return state.data.settings.downloadFolder || path.join(app.getPath('music'), 'RMusic');
}

function downloadRequest(item, provider, id, quality) {
  const base = onlineRequest(item);
  return {
    contract_version: 1, service: provider, download_provider: provider,
    ...base, output_dir: downloadFolder(), item_id: id,
    quality: quality || 'best', use_extensions: true, use_fallback: false,
    filename_format: '{title}', embed_metadata: true, embed_lyrics: true,
    track_number: Number(item.track_number || 0),
    disc_number: Number(item.disc_number || 0),
    total_tracks: Number(item.total_tracks || 0),
    cover_url: item.cover_url || item.images || item.artwork || ''
  };
}

function updateDownload(job, changes) {
  Object.assign(job, changes);
  state.save();
  send('downloads:changed', state.data.downloads);
}

async function runDownload(job) {
  const list = await providers();
  const preferred = list.find(provider => provider.id === job.provider && provider.enabled && provider.has_download_provider);
  const fallback = list.find(provider => provider.id === 'ytmusic-spotiflac' && provider.enabled && provider.has_download_provider)
    || list.find(provider => provider.enabled && provider.has_download_provider);
  const provider = preferred || fallback;
  if (!provider) { updateDownload(job, { status: 'failed', error: 'Activa una extensión de descarga en Ajustes.' }); return; }
  activeDownloads++;
  updateDownload(job, { status: 'active', provider: provider.id, error: '' });
  try {
    await fs.promises.mkdir(downloadFolder(), { recursive: true });
    const result = await backend.call('download', {
      request: downloadRequest(job.item, provider.id, job.id, job.quality)
    }, 15 * 60 * 1000);
    if (!result?.success) throw new Error(result?.error || 'La extensión no pudo descargar esta canción.');
    if (!result.file_path || !fs.existsSync(result.file_path)) throw new Error('La extensión no entregó un archivo de audio válido.');
    const stat = await fs.promises.stat(result.file_path);
    if (!stat.size) throw new Error('El archivo descargado está vacío.');
    updateDownload(job, { status: 'completed', file: result.file_path, progress: 100 });
    songs = await library.addFiles([result.file_path]);
    send('library:changed', songs);
  } catch (error) {
    const cancelled = job.status === 'cancelled';
    updateDownload(job, { status: cancelled ? 'cancelled' : 'failed', error: cancelled ? '' : error.message });
  } finally {
    activeDownloads--;
    downloadJobs.delete(job.id);
    void drainDownloads();
  }
}

async function drainDownloads() {
  while (!shuttingDown && activeDownloads < 2) {
    const next = state.data.downloads.find(job => job.status === 'queued' && !downloadJobs.has(job.id));
    if (!next) break;
    downloadJobs.set(next.id, true);
    void runDownload(next);
  }
}

async function download(item, provider, quality) {
  if (!item || !item.id) throw new Error('Selecciona una canción.');
  const key = `${normalize(item.name || item.title)}|${normalize(item.artists || item.artist)}`;
  const duplicate = songs.some(song => `${normalize(song.title)}|${normalize(song.artist)}` === key);
  if (duplicate) return { duplicate: true, message: 'Esta canción ya está descargada.' };
  const existing = state.data.downloads.find(job => job.status !== 'failed' && job.status !== 'cancelled'
    && `${normalize(job.item.name || job.item.title)}|${normalize(job.item.artists || job.item.artist)}` === key);
  if (existing) return { duplicate: true, message: 'Esta canción ya está en Descargas.' };
  const job = { id: crypto.randomUUID(), item, provider, quality, status: 'queued', progress: 0, error: '', createdAt: Date.now() };
  state.data.downloads.unshift(job);
  state.save();
  send('downloads:changed', state.data.downloads);
  void drainDownloads();
  return job;
}

async function ffmpegPump() {
  const executable = app.isPackaged ? resources('tools', 'ffmpeg.exe') : require('ffmpeg-static');
  while (!shuttingDown) {
    try {
      const pending = await backend.call('ffmpeg-pending', {}, 10000);
      for (const command of Array.isArray(pending) ? pending : []) {
        const args = Array.isArray(command.arguments) ? command.arguments.map(String) : [];
        const result = await new Promise(resolve => {
          const process = spawn(executable, args, { windowsHide: true, stdio: 'ignore' });
          process.once('error', error => resolve(error.message));
          process.once('exit', code => resolve(code === 0 ? '' : `FFmpeg terminó con código ${code}.`));
        });
        await backend.call('ffmpeg-result', { id: command.command_id, success: result === '', error: result });
      }
    } catch { await new Promise(resolve => setTimeout(resolve, 1000)); }
  }
}

function registerIPC() {
  ipcMain.handle('app:initial', async () => {
    await backend.ready;
    return { state: state.snapshot(), songs, providers: await providers(), account: accountSync.status() };
  });
  ipcMain.handle('library:files', async () => {
    const result = await dialog.showOpenDialog(window, { properties: ['openFile', 'multiSelections'],
      filters: [{ name: 'Audio', extensions: ['mp3', 'm4a', 'aac', 'flac', 'wav', 'ogg', 'opus', 'wma'] }] });
    if (result.canceled) return null;
    songs = await library.addFiles(result.filePaths);
    send('library:changed', songs);
    return songs;
  });
  ipcMain.handle('library:folder', async () => {
    const result = await dialog.showOpenDialog(window, { properties: ['openDirectory'] });
    if (result.canceled) return null;
    songs = await library.addFolder(result.filePaths[0]);
    send('library:changed', songs);
    return songs;
  });
  ipcMain.handle('library:refresh', async () => {
    songs = await library.scan();
    send('library:changed', songs);
    return songs;
  });
  ipcMain.handle('library:delete', async (_, file) => {
    if (!songs.some(song => song.file === file)) throw new Error('Esta canción no está en la biblioteca.');
    await shell.trashItem(file);
    songs = await library.scan();
    send('library:changed', songs);
    return songs;
  });
  ipcMain.handle('state:save', (_, update) => {
    for (const key of ['playlists', 'favorites', 'history', 'playCounts', 'lyricOffsets']) {
      if (Array.isArray(update?.[key]) || (key === 'playCounts' && update?.[key] && typeof update[key] === 'object')
        || (key === 'lyricOffsets' && update?.[key] && typeof update[key] === 'object')) state.data[key] = update[key];
    }
    if (update?.settings && typeof update.settings === 'object') state.data.settings = { ...state.data.settings, ...update.settings };
    state.save();
    cloudSync.schedule();
    scheduleAccountSync();
    return state.snapshot();
  });
  ipcMain.handle('account:pair', () => accountSync.pair());
  ipcMain.handle('account:cancel', () => accountSync.cancelPair());
  ipcMain.handle('account:poll', async () => {
    const status = await accountSync.poll();
    state.data.accountSessionActive = status.connected;
    if (status.connected) send('cloud:changed', state.snapshot());
    return status;
  });
  ipcMain.handle('account:logout', async () => {
    const status = await accountSync.logout(); state.data.accountSessionActive = false; state.save(); return status;
  });
  ipcMain.handle('account:sync', async () => {
    await accountSync.sync(); send('cloud:changed', state.snapshot()); return accountSync.status();
  });
  ipcMain.handle('catalog:providers', () => providers());
  ipcMain.handle('catalog:search', (_, provider, query, category) =>
    backend.call('search', { provider, query, options: { limit: 40, ...(category && category !== 'all' ? { filter: category } : {}) } }));
  ipcMain.handle('catalog:home', (_, provider) => backend.call('home', { provider }));
  ipcMain.handle('catalog:metadata', (_, provider, kind, item) => backend.call('metadata', { provider, kind, item }));
  ipcMain.handle('catalog:enable', async (_, id, enabled) => { await backend.call('enable', { id, enabled }); return providers(); });
  ipcMain.handle('catalog:install', async () => {
    const result = await dialog.showOpenDialog(window, { properties: ['openFile'], filters: [{ name: 'Extensión SpotiFLAC', extensions: ['sflx'] }] });
    if (result.canceled) return null;
    const loaded = await backend.call('install', { path: result.filePaths[0] });
    await backend.call('enable', { id: loaded.id, enabled: true });
    return providers();
  });
  ipcMain.handle('catalog:remove', async (_, id) => { await backend.call('remove', { id }); return providers(); });
  ipcMain.handle('catalog:settings', (_, id) => backend.call('settings', { id }));
  ipcMain.handle('catalog:set-settings', (_, id, settings) => backend.call('set-settings', { id, settings }));
  ipcMain.handle('catalog:invoke-action', (_, id, name) => backend.call('invoke-action', { id, name }));
  ipcMain.handle('catalog:auth-requests', () => backend.call('auth-requests'));
  ipcMain.handle('stream:prepare', async (_, item) => {
    if (item?.file) return { url: item.url };
    const trackKey = `${item.source || state.data.settings.provider}:${item.id}`;
    return streamServer.create(retry => resolveStream(item, retry), trackKey);
  });
  ipcMain.handle('playback:publish', (_, playback) => cloudSync.publishPlayback(playback));
  ipcMain.handle('lyrics:get', (_, item) => lyricsService.get(item));
  ipcMain.handle('downloads:add', (_, item, provider, quality) => download(item, provider, quality));
  ipcMain.handle('downloads:cancel', async (_, id) => {
    const job = state.data.downloads.find(item => item.id === id);
    if (!job) return;
    updateDownload(job, { status: 'cancelled' });
    await backend.call('cancel-download', { id });
  });
  ipcMain.handle('downloads:retry', (_, id) => {
    const job = state.data.downloads.find(item => item.id === id);
    if (!job || !['failed', 'cancelled'].includes(job.status)) return;
    updateDownload(job, { status: 'queued', progress: 0, error: '' });
    void drainDownloads();
  });
  ipcMain.handle('downloads:remove', (_, id) => {
    state.data.downloads = state.data.downloads.filter(item => item.id !== id || item.status === 'active');
    state.save();
    send('downloads:changed', state.data.downloads);
  });
  ipcMain.handle('downloads:folder', async () => {
    const result = await dialog.showOpenDialog(window, { properties: ['openDirectory'] });
    if (result.canceled) return null;
    state.data.settings.downloadFolder = result.filePaths[0];
    state.save();
    return result.filePaths[0];
  });
  ipcMain.handle('external:open', (_, url) => /^https:\/\//i.test(url) ? shell.openExternal(url) : false);
}

app.whenReady().then(async () => {
  const directory = app.getPath('userData');
  fs.mkdirSync(directory, { recursive: true });
  process.env.RMUSIC_ACCESS_KEY = 'rmusic-connect';
  process.env.RMUSIC_ROKU_PORT = '8766';
  process.env.RMUSIC_ROKU_DATA = path.join(directory, 'connect');
  process.env.RMUSIC_ENGINE_EXECUTABLE = resources('backend', 'rmusic-backend.exe');
  process.env.RMUSIC_BUNDLED_EXTENSIONS = app.isPackaged ? resources('extensions') : resources('assets', 'extensions');
  require('./connect/server').main().catch(error => console.warn('[RMusic Connect]', error.message));
  state = new StateStore(directory);
  const sessionFile = path.join(directory, 'account-session.bin');
  const vault = {
    get() { try { return JSON.parse(safeStorage.decryptString(fs.readFileSync(sessionFile))); } catch { return null; } },
    set(value) {
      if (!safeStorage.isEncryptionAvailable()) throw new Error('Windows no pudo proteger la sesión.');
      const temporary = sessionFile + '.tmp'; fs.writeFileSync(temporary, safeStorage.encryptString(JSON.stringify(value))); fs.renameSync(temporary, sessionFile);
    },
    clear() { fs.rmSync(sessionFile, { force: true }); }
  };
  accountSync = new AccountSync(state, vault, () => songs);
  state.data.accountSessionActive = accountSync.status().connected;
  cloudSync = new CloudSync(state);
  void cloudSync.pull().then(changed => { if (changed) send('cloud:changed', state.snapshot()); });
  library = new Library(state, directory);
  lyricsService = new LyricsService(path.join(directory, 'lyrics'), () => backend);
  streamServer = new StreamServer(path.join(directory, 'stream-cache'));
  await streamServer.start();
  backend = new BackendClient(resources('backend', 'rmusic-backend.exe'), {
    RMUSIC_DATA_DIR: path.join(directory, 'engine'),
    RMUSIC_MASTER_KEY: masterKey(directory),
    RMUSIC_BUNDLED_EXTENSIONS: app.isPackaged ? resources('extensions') : resources('assets', 'extensions')
  });
  registerIPC();
  createWindow();
  songs = await library.scan();
  scheduleAccountSync();
  send('library:changed', songs);
  for (const job of state.data.downloads) if (job.status === 'active') job.status = 'queued';
  void backend.ready.then(() => { void drainDownloads(); void ffmpegPump(); }).catch(error => send('app:error', error.message));
  setInterval(async () => {
    if (!activeDownloads) return;
    try { send('downloads:progress', await backend.call('progress')); } catch {}
  }, 1000).unref();
  setInterval(async () => {
    const playback = await cloudSync.pollPlayback();
    if (playback) send('playback:remote', playback);
  }, 1500).unref();
  setInterval(() => scheduleAccountSync(), 20000).unref();
});

app.on('before-quit', () => {
  shuttingDown = true;
  state?.flush();
  backend?.close();
  void streamServer?.close();
});
app.on('window-all-closed', () => app.quit());
