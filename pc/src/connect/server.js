const http = require('node:http');
const fs = require('node:fs');
const path = require('node:path');
const os = require('node:os');
const crypto = require('node:crypto');
const dgram = require('node:dgram');
const { Engine } = require('./engine');
const { StreamPool } = require('./stream');
const { LyricsService } = require('./lyrics');
const { ArtworkService } = require('./artwork');
const { SharedStateStore, MAX_STATE_BYTES } = require('./cloud-state');

const ROOT = path.resolve(__dirname, '..');
const DATA = process.env.RMUSIC_ROKU_DATA || path.join(ROOT, '.data');
const PORT = Number(process.env.PORT || process.env.RMUSIC_ROKU_PORT || 8766);
const HOST = process.env.RMUSIC_HOST || '0.0.0.0';
fs.mkdirSync(DATA, { recursive: true });
const tokenFile = path.join(DATA, 'access-key.txt');
const configuredKey = String(process.env.RMUSIC_ACCESS_KEY || '').trim();
const key = configuredKey || (fs.existsSync(tokenFile) ? fs.readFileSync(tokenFile, 'utf8').trim() : crypto.randomBytes(16).toString('hex'));
if (!configuredKey && !fs.existsSync(tokenFile)) fs.writeFileSync(tokenFile, key, { mode: 0o600 });
const engineExecutable = process.env.RMUSIC_ENGINE_EXECUTABLE || path.join(ROOT, 'vendor', process.platform === 'win32' ? 'rmusic-backend.exe' : 'rmusic-backend');
const engine = new Engine(engineExecutable, {
  RMUSIC_DATA_DIR: path.join(DATA, 'engine'),
  RMUSIC_MASTER_KEY: crypto.createHash('sha256').update(key).digest('base64'),
  RMUSIC_BUNDLED_EXTENSIONS: process.env.RMUSIC_BUNDLED_EXTENSIONS || path.join(ROOT, 'vendor', 'extensions')
});
const pool = new StreamPool(path.join(DATA, 'cache'));
const lyrics = new LyricsService(path.join(DATA, 'lyrics'), engine);
const artwork = new ArtworkService(path.join(DATA, 'artwork'));
const shared = new SharedStateStore(path.join(DATA, 'shared'));
const catalog = new Map();
const preparing = new Map();
const playbackFailures = new Map();
let providers = [];
const preferredMetadataSource = String(process.env.RMUSIC_METADATA_PROVIDER || 'spotify-web').trim();
let metadataSource = preferredMetadataSource;
let metadataSources = [];

const typeOf = item => {
  const type = String(item?.item_type || item?.type || item?.kind || 'track').toLowerCase();
  if (type.startsWith('album') || type === 'release') return 'album';
  if (type.startsWith('artist')) return 'artist';
  if (type.startsWith('playlist')) return 'playlist';
  return 'track';
};
const imageOf = item => {
  const image = item?.artwork || item?.cover_url || item?.images || item?.cover || item?.image_url;
  return typeof image === 'string' ? image : Array.isArray(image) ? image[0]?.url || image[0] : image?.url || '';
};
function remember(item, source = metadataSource) {
  if (!item?.id) return null;
  const kind = typeOf(item);
  const id = `${source}:${kind}:${item.id}`;
  const original = { ...item, source, item_type: kind };
  catalog.delete(id); catalog.set(id, original);
  while (catalog.size > 2500) catalog.delete(catalog.keys().next().value);
  return { id, kind, title: String(item.title || item.name || 'Sin titulo'),
    artist: String(item.artist || item.artists || item.album_artist || ''), art: imageOf(item),
    duration_ms: Number(item.duration_ms || item.durationMs || 0) };
}
async function metadataCall(action, payload = {}) {
  let lastError;
  for (const source of metadataSources) {
    try {
      const data = await engine.call(action, { ...payload, provider: source });
      const usable = action === 'home' ? Array.isArray(data?.sections) && data.sections.some(s => s?.items?.length)
        : action === 'search' ? (Array.isArray(data) ? data.length > 0 : Array.isArray(data?.items) && data.items.length > 0)
        : true;
      if (usable) return { source, data };
      lastError = new Error(`${source} no entregó resultados.`);
    }
    catch (error) {
      lastError = error;
      if (process.env.RMUSIC_ROKU_DEBUG) console.log(`[metadata] ${source}/${action}: ${errorText(error)}`);
    }
  }
  try { return { source: 'catalog-fallback', data: await fallbackCatalog(action, payload) }; }
  catch (error) { throw lastError || error || new Error('No hay una extensión de catálogo disponible.'); }
}
const fallbackItem = item => ({
  id: String(item.trackId || item.id || ''), item_type: 'track',
  name: item.trackName || item.name || '', artist: item.artistName || item.artist || '',
  album_name: item.collectionName || item.albumName || '',
  artwork: String(item.artworkUrl100 || item.artworkUrl || '').replace(/100x100bb/g, '600x600bb'),
  duration_ms: Number(item.trackTimeMillis || 0)
});
async function fallbackCatalog(action, payload) {
  let url;
  if (action === 'home') url = 'https://rss.marketingtools.apple.com/api/v2/mx/music/most-played/50/songs.json';
  else if (action === 'search') url = `https://itunes.apple.com/search?country=MX&media=music&entity=song&limit=50&term=${encodeURIComponent(payload.query || '')}`;
  else throw new Error('Catálogo alterno no disponible.');
  const response = await fetch(url, { signal: AbortSignal.timeout(15000), headers: { 'User-Agent': 'RMusic/1.0' } });
  if (!response.ok) throw new Error(`Catálogo alterno HTTP ${response.status}.`);
  const json = await response.json();
  const raw = action === 'home' ? json?.feed?.results || [] : json?.results || [];
  const items = raw.map(fallbackItem).filter(item => item.id && item.name);
  return action === 'home' ? { sections: [{ title: 'Éxitos en México', items }] } : { items };
}
const trackItems = data => {
  const output = [];
  for (const field of ['tracks', 'track_list', 'top_tracks', 'songs', 'items']) {
    const values = data?.[field];
    if (Array.isArray(values)) output.push(...values.map(value => value?.track || value?.item || value));
    else if (Array.isArray(values?.items)) output.push(...values.items);
  }
  if (!output.length && Array.isArray(data?.albums)) output.push(...data.albums.flatMap(album => album.tracks || []));
  return output.filter(item => item?.id && typeOf(item) === 'track');
};
function requestFor(item) {
  const source = item.source;
  return { source, provider_track_id: source === 'catalog-fallback' ? '' : String(item.id),
    spotify_id: source === 'spotify-web' ? String(item.id) : String(item.spotify_id || ''),
    deezer_id: source === 'deezer' ? String(item.id) : String(item.deezer_id || ''),
    tidal_id: source === 'tidal-web' ? String(item.id) : String(item.tidal_id || ''),
    qobuz_id: source === 'qobuz-web' ? String(item.id) : String(item.qobuz_id || ''),
    track_name: item.name || item.title || '', artist_name: item.artists || item.artist || '',
    album_name: item.album_name || item.album || '', isrc: item.isrc || '',
    duration_ms: Number(item.duration_ms || item.durationMs || 0) };
}
async function resolve(item, candidate = 0, retry = 0) {
  const request = requestFor(item);
  const candidates = providers.filter(p => p.enabled && p.has_download_provider && p.status !== 'error')
    .sort((a, b) => {
      const rank = id => id === request.source ? 0 : id === 'soundcloud' ? 1 : id === 'ytmusic-spotiflac' ? 2 : 3;
      return rank(a.id) - rank(b.id);
    });
  let last;
  for (let index = Math.min(candidate, candidates.length - 1); index < candidates.length; index++) {
    const provider = candidates[index];
    // Alternate SoundCloud matches can use a wider retry range, while native
    // extension stream resolvers accept only candidates 0..2.
    const skip = Math.min(2, Math.max(0, retry));
    const started = Date.now();
    try {
      const stream = await engine.call('stream', { provider: provider.id,
        request: { ...request, stream_skip_candidates: skip } }, 60000);
      if (stream?.url) {
        if (process.env.RMUSIC_ROKU_DEBUG) console.log(`[audio] ${provider.id} resuelto en ${Date.now() - started} ms`);
        return { ...stream, provider: provider.id };
      }
    } catch (error) {
      last = error;
      if (process.env.RMUSIC_ROKU_DEBUG) console.log(`[audio] ${provider.id} fallo en ${Date.now() - started} ms: ${errorText(error)}`);
    }
  }
  if (item.source === 'ytmusic-spotiflac') {
    const directory = path.join(DATA, 'download-fallback', crypto.randomUUID());
    try {
      fs.mkdirSync(directory, { recursive: true });
      const download = await engine.call('download', { request: {
        contract_version: 1, service: 'ytmusic-spotiflac', source: item.source,
        download_provider: 'ytmusic-spotiflac', provider_track_id: String(item.id),
        spotify_id: String(item.spotify_id || ''), track_name: item.name || item.title || '',
        artist_name: item.artists || item.artist || '', album_name: item.album_name || item.album || '',
        isrc: item.isrc || '', cover_url: imageOf(item), duration_ms: Number(item.duration_ms || item.durationMs || 0),
        item_id: crypto.randomUUID(), output_dir: directory, quality: 'best',
        use_extensions: true, use_fallback: false, filename_format: '{title}'
      } }, 240000);
      if (download?.success && download.file_path && fs.existsSync(download.file_path)) {
        return { file_path: download.file_path, temporary_root: directory, provider: 'ytmusic-download' };
      }
      throw new Error(download?.error || 'La extensión no entregó el archivo temporal.');
    } catch (error) {
      fs.rmSync(directory, { recursive: true, force: true });
      last = error;
    }
  }
  throw last || new Error('Ninguna fuente activa entrego audio.');
}
function warm(id) {
  if (preparing.has(id)) return preparing.get(id);
  const previous = playbackFailures.get(id);
  if (previous && previous.until > Date.now()) return Promise.reject(previous.error);
  playbackFailures.delete(id);
  const item = catalog.get(id);
  if (!item || typeOf(item) !== 'track') return Promise.reject(new Error('Cancion no disponible.'));
  const promise = pool.prepare(id, (candidate, retry) => resolve(item, candidate, retry))
    .catch(error => {
      playbackFailures.set(id, { error, until: Date.now() + 30000 });
      while (playbackFailures.size > 100) playbackFailures.delete(playbackFailures.keys().next().value);
      throw error;
    }).finally(() => preparing.delete(id));
  preparing.set(id, promise);
  return promise;
}
const send = (res, status, data) => {
  const body = JSON.stringify(data);
  res.writeHead(status, { 'Content-Type': 'application/json; charset=utf-8',
    'Content-Length': Buffer.byteLength(body), 'Cache-Control': 'no-store',
    'Access-Control-Allow-Origin': '*', 'Access-Control-Allow-Headers': 'Content-Type',
    'Access-Control-Allow-Methods': 'GET, PUT, POST, OPTIONS' });
  res.end(body);
};
const errorText = error => String(error?.message || '').includes('provider_auth_required')
  ? 'YouTube requiere verificar el acceso desde el servidor. Tu conexión a Internet no es el problema.'
  : error?.message || 'Error desconocido.';
const originFor = req => {
  const configured = String(process.env.RMUSIC_PUBLIC_ORIGIN || '').replace(/\/+$/, '');
  if (configured) return configured;
  const protocol = String(req.headers['x-forwarded-proto'] || 'http').split(',')[0].trim();
  return `${protocol}://${req.headers.host}`;
};
async function readJson(req) {
  const chunks = [];
  let size = 0;
  for await (const chunk of req) {
    size += chunk.length;
    if (size > MAX_STATE_BYTES + 4096) throw new Error('Solicitud demasiado grande.');
    chunks.push(chunk);
  }
  if (!chunks.length) return {};
  try { return JSON.parse(Buffer.concat(chunks).toString('utf8')); }
  catch { throw new Error('JSON no válido.'); }
}
async function route(req, res) {
  try {
    const url = new URL(req.url, `http://${req.headers.host || 'localhost'}`);
    if (url.pathname === '/healthz') { send(res, 200, { ok: true, service: 'RMusic Cloud' }); return; }
    const parts = url.pathname.split('/').filter(Boolean);
    if (parts[0] !== key) { send(res, 404, { error: 'Direccion incorrecta.' }); return; }
    if (req.method === 'OPTIONS') { res.writeHead(204, {
      'Access-Control-Allow-Origin': '*', 'Access-Control-Allow-Headers': 'Content-Type',
      'Access-Control-Allow-Methods': 'GET, PUT, POST, OPTIONS'
    }); res.end(); return; }
    if (parts[1] === 'visual' && /^[a-f0-9]{64}\.jpg$/.test(parts[2] || '')) {
      const file = path.join(DATA, 'artwork', parts[2]);
      if (!fs.existsSync(file)) { send(res, 404, { error: 'Fondo no disponible.' }); return; }
      res.writeHead(200, { 'Content-Type': 'image/jpeg', 'Cache-Control': 'private, max-age=86400' });
      fs.createReadStream(file).pipe(res); return;
    }
    if (process.env.RMUSIC_ROKU_DEBUG) console.log(`[api] ${req.socket.remoteAddress} ${parts[1] || ''}/${parts[2] || ''}`);
    if (parts[1] === 'audio') {
      if (req.method !== 'GET' && req.method !== 'HEAD') { send(res, 405, { error: 'Metodo no permitido.' }); return; }
      const session = pool.sessions.get(parts[2]);
      if (!session) { send(res, 404, { error: 'Audio vencido.' }); return; }
      await session.serve(req, res); return;
    }
    const action = parts[2];
    if (parts[1] !== 'api') { send(res, 404, { error: 'Ruta no encontrada.' }); return; }
    if (action === 'health') {
      send(res, 200, { ok: true, service: 'RMusic Cloud', api: 1, sync: true,
        metadata_source: metadataSource, audio_bridge: 'progressive' });
      return;
    }
    if (action === 'sync') {
      const profile = url.searchParams.get('profile') || 'default';
      if (req.method === 'GET') { send(res, 200, await shared.read(profile)); return; }
      if (req.method === 'PUT' || req.method === 'POST') {
        const body = await readJson(req);
        try {
          send(res, 200, await shared.write(profile, body.state || {}, body.revision ?? null));
        } catch (error) {
          if (error.code === 'REVISION_CONFLICT') { send(res, 409, { error: error.message, ...error.current }); return; }
          throw error;
        }
        return;
      }
      send(res, 405, { error: 'Metodo no permitido.' }); return;
    }
    if (req.method !== 'GET') { send(res, 405, { error: 'Metodo no permitido.' }); return; }
    if (action === 'lyrics' || action === 'visual') {
      const item = catalog.get(url.searchParams.get('id') || '');
      if (!item) { send(res, 404, { error: 'Cancion no disponible.' }); return; }
      if (action === 'lyrics') { send(res, 200, await lyrics.get(item)); return; }
      const image = imageOf(item);
      if (!image) { send(res, 200, { url: '', accent: '0x6d8dffff' }); return; }
      const visual = await artwork.get(image);
      send(res, 200, { url: `${originFor(req)}/${key}/visual/${visual.key}.jpg`, accent: visual.accent }); return;
    }
    if (action === 'home') {
      const loaded = await metadataCall('home');
      const feed = loaded.data;
      const sections = (feed?.sections || []).slice(0, 10).map(section => ({
        title: section.title || 'Descubre',
        items: (section.items || []).slice(0, 20).map(item => remember(item, loaded.source)).filter(Boolean)
      })).filter(section => section.items.length);
      send(res, 200, { sections });
      const first = sections.flatMap(section => section.items).find(item => item.kind === 'track');
      if (first) void warm(first.id).catch(() => {});
      return;
    }
    if (action === 'search') {
      const query = (url.searchParams.get('q') || '').trim().slice(0, 160);
      if (!query) { send(res, 200, { items: [] }); return; }
      const loaded = await metadataCall('search', { query, options: { limit: 60 } });
      const result = loaded.data;
      const items = (Array.isArray(result) ? result : result?.items || []).map(item => remember(item, loaded.source)).filter(Boolean);
      const filter = url.searchParams.get('type') || 'all';
      send(res, 200, { items: filter === 'all' ? items : items.filter(item => item.kind === filter) });
      const first = items.find(item => item.kind === 'track');
      if (first) void warm(first.id).catch(() => {});
      return;
    }
    if (action === 'detail') {
      const id = url.searchParams.get('id') || '';
      const item = catalog.get(id);
      if (!item || typeOf(item) === 'track') { send(res, 404, { error: 'Coleccion no encontrada.' }); return; }
      const data = await engine.call('metadata', { provider: item.source, kind: typeOf(item), item: String(item.id) });
      const tracks = trackItems(data).map(track => remember(track, item.source)).filter(Boolean);
      send(res, 200, { title: item.name || item.title || '', items: tracks });
      if (tracks[0]) void warm(tracks[0].id).catch(() => {});
      return;
    }
    if (action === 'warm' || action === 'play' || action === 'resolve') {
      let id = url.searchParams.get('id') || '';
      const packed = url.searchParams.get('track') || '';
      if (!id && packed) {
        try {
          const incoming = JSON.parse(packed);
          if (incoming.id && catalog.has(incoming.id)) id = incoming.id;
          else {
            const source = incoming.source || metadataSource;
            const originalId = String(incoming.provider_track_id || incoming.id || '');
            const remembered = remember({ ...incoming, id: originalId, name: incoming.title || incoming.name,
              artists: incoming.artist || incoming.artists, artwork: incoming.art || incoming.artwork }, source);
            id = remembered?.id || '';
          }
        } catch {}
      }
      if (action === 'warm') { void warm(id).catch(() => {}); send(res, 200, { ok: true }); return; }
      const session = await warm(id);
      send(res, 200, { url: `${originFor(req)}/${key}/audio/${session.id}`, mime: session.mime, title: catalog.get(id)?.name || catalog.get(id)?.title || '' });
      return;
    }
    send(res, 404, { error: 'Ruta no encontrada.' });
  } catch (error) { if (!res.headersSent) send(res, 502, { error: errorText(error) }); else res.end(); }
}

async function main() {
  await engine.ready;
  providers = await engine.call('providers');
  if (!Array.isArray(providers)) providers = [];
  if (process.env.RMUSIC_ROKU_DEBUG) console.log('[fuentes]', providers.filter(p => p.enabled).map(p => `${p.id}:${p.has_download_provider}`).join(', '));
  const availableMetadata = providers.filter(p => p.enabled && p.has_metadata_provider && p.status !== 'error');
  // Keep YouTube Music metadata on Roku and let the bridge choose a playable
  // audio source without surfacing provider verification as a network error.
  const priority = id => id === preferredMetadataSource ? 0
    : id === 'ytmusic-spotiflac' ? 1 : id === 'spotify-web' ? 2 : 3;
  metadataSources = availableMetadata.sort((a, b) => priority(a.id) - priority(b.id)).map(p => p.id);
  if (!metadataSources.length) metadataSources = [preferredMetadataSource, 'spotify-web'];
  metadataSource = metadataSources[0];
  const server = http.createServer((req, res) => { void route(req, res); });
  server.listen(PORT, HOST, () => {
    if (process.env.RMUSIC_PUBLIC_ORIGIN) console.log(`  ${originFor({ headers: { host: `localhost:${PORT}` } })}/${key}`);
    console.log('RMusic Roku Nuevo listo. Direcciones para configurar en la TV:');
    for (const interfaces of Object.values(os.networkInterfaces())) for (const entry of interfaces || []) {
      if (entry.family === 'IPv4' && !entry.internal) console.log(`  http://${entry.address}:${PORT}/${key}`);
    }
  });
  const udp = dgram.createSocket({ type: 'udp4', reuseAddr: true });
  udp.bind(() => udp.setBroadcast(true));
  const advertise = () => {
    for (const entries of Object.values(os.networkInterfaces())) for (const entry of entries || []) {
      if (entry.family !== 'IPv4' || entry.internal) continue;
      const packet = Buffer.from(JSON.stringify({ service: 'rmusic-connect', version: 1,
        name: os.hostname(), device: 'pc', priority: 100, url: `http://${entry.address}:${PORT}/${key}` }));
      udp.send(packet, 8765, '255.255.255.255', () => {});
    }
  };
  const advertiseTimer = setInterval(advertise, 1500); advertiseTimer.unref(); advertise();
  async function shutdown() { clearInterval(advertiseTimer); udp.close(); server.close(); await pool.close(); engine.close(); }
  process.on('SIGINT', () => { void shutdown(); });
  process.on('SIGTERM', () => { void shutdown(); });
}
if (require.main === module) main().catch(error => { console.error(error); process.exitCode = 1; engine.close(); });
module.exports = { main, typeOf, imageOf, trackItems, requestFor };
