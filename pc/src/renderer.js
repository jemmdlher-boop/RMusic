const $ = id => document.getElementById(id);
const api = window.rmusic;
const audio = $('audio');
let state = {}, songs = [], providers = [], view = 'home', detail = null;
let homeSections = [], homeLoading = false, searchResults = [], searchQuery = '', category = 'all';
let searchLoading = false, downloadTab = 'active', selected = new Map(), displayed = new Map();
let localQuery = '', detailQuery = '';
let current = null, queue = [], queueIndex = -1, playVersion = 0, lyrics = null, lyricLines = [], lyricLine = -1;
let preparing = false;
let applyingRemotePlayback = false;
let progress = {}, toastTimer, searchTimer, loadingDetail = false;
const esc = value => String(value ?? '').replace(/[&<>"']/g, char => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[char]);
const safeUrl = value => /^(https:\/\/|file:\/\/|data:image\/)/i.test(String(value || '')) ? String(value) : '';
const formatTime = ms => { const s = Math.floor(Math.max(0, Number(ms) || 0) / 1000); return `${Math.floor(s / 60)}:${String(s % 60).padStart(2, '0')}`; };
const normalize = value => String(value || '').normalize('NFD').replace(/[\u0300-\u036f]/g, '').toLowerCase().replace(/[^a-z0-9]+/g, ' ').trim();
const typeOf = item => {
  const type = String(item?.item_type || item?.type || item?.kind || 'track').toLowerCase();
  if (type.startsWith('album') || type === 'release') return 'album';
  if (type.startsWith('artist')) return 'artist';
  if (type.startsWith('playlist')) return 'playlist';
  return 'track';
};
const titleOf = item => item?.title || item?.name || 'Sin título';
const artistOf = item => item?.artist || item?.artists || item?.album_artist || 'Artista desconocido';
const albumOf = item => item?.album || item?.album_name || '';
const artOf = item => {
  const image = item?.artwork || item?.cover_url || item?.images || item?.cover || item?.image_url;
  if (typeof image === 'string') return safeUrl(image);
  if (Array.isArray(image)) return safeUrl(image[0]?.url || image[0]);
  return safeUrl(image?.url);
};
const keyOf = item => item?.file ? item.id : `${item?.source || state.settings?.provider}:${typeOf(item)}:${item?.id}`;
const localMatch = item => songs.find(song => normalize(song.title) === normalize(titleOf(item)) && normalize(song.artist) === normalize(artistOf(item)));
const isDownloaded = item => !!item?.file || !!localMatch(item);
const playlistItems = playlist => (playlist?.songIds || []).map(id =>
  songs.find(song => song.id === id) || playlist?.onlineItems?.[id]).filter(Boolean);
const provider = () => providers.find(item => item.id === state.settings?.provider && item.enabled)
  || providers.find(item => item.enabled && item.has_metadata_provider);
const record = item => { const key = keyOf(item); displayed.set(key, item); return esc(key); };
const art = (item, className = 'card-art') => `<div class="${className}">${artOf(item) ? `<img src="${esc(artOf(item))}" alt="">` : '♫'}</div>`;
const card = item => `<article class="music-card ${selected.has(keyOf(item)) ? 'selected' : ''}" data-key="${record(item)}" tabindex="0">${art(item)}<strong>${esc(titleOf(item))}</strong><span>${esc(artistOf(item))}</span></article>`;
const row = item => `<article class="track-row ${selected.has(keyOf(item)) ? 'selected' : ''}" data-key="${record(item)}" tabindex="0">${art(item, 'row-art')}<div class="row-main"><strong>${esc(titleOf(item))}</strong><span>${esc(artistOf(item))}${albumOf(item) ? ' · ' + esc(albumOf(item)) : ''}</span></div><span class="row-status">${isDownloaded(item) && !item.file ? 'Descargada' : ''}</span><div class="row-actions"><span class="row-duration">${formatTime(item.durationMs || item.duration_ms)}</span><button class="icon-button row-menu" data-action="item-menu" data-key="${esc(keyOf(item))}" title="Más acciones">⋯</button></div></article>`;
const section = (label, items) => items?.length ? `<section><div class="section-head"><h2>${esc(label)}</h2></div><div class="grid">${items.map(card).join('')}</div></section>` : '';
const empty = (title, text, icon = '♫') => `<div class="empty"><div class="big">${icon}</div><h2>${esc(title)}</h2><p>${esc(text)}</p></div>`;
const action = (label, name, className = 'secondary') => `<button class="${className}" data-action="${name}">${label}</button>`;

function toast(message) {
  const element = $('toast');
  element.textContent = message;
  element.classList.remove('hidden');
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => element.classList.add('hidden'), 4200);
}

function render() {
  const focusedInput = document.activeElement;
  const focusedSearchId = ['searchInput', 'localSearchInput', 'detailSearchInput'].includes(focusedInput?.id)
    ? focusedInput.id : null;
  const selection = focusedSearchId ? {
    start: focusedInput.selectionStart,
    end: focusedInput.selectionEnd,
    direction: focusedInput.selectionDirection
  } : null;
  displayed = new Map();
  const titles = { home: 'Inicio', search: 'Buscar música', songs: 'Canciones', albums: 'Álbumes',
    playlists: 'Playlists', downloads: 'Descargas', extensions: 'Extensiones', settings: 'Ajustes' };
  $('pageTitle').textContent = detail ? titleOf(detail.item) : titles[view] || 'RMusic';
  $('pageEyebrow').textContent = detail ? (detail.online ? 'Música en línea' : 'Tu biblioteca') : 'RMusic';
  $('backButton').style.visibility = detail ? 'visible' : 'hidden';
  document.querySelectorAll('.nav').forEach(button => button.classList.toggle('active', button.dataset.view === view && !detail));
  $('pageActions').innerHTML = detail ? detailActions() : viewActions();
  $('content').innerHTML = detail ? renderDetail() : ({
    home: renderHome, search: renderSearch, songs: renderSongs, albums: renderAlbums,
    playlists: renderPlaylists, downloads: renderDownloads, extensions: renderExtensions,
    settings: renderSettings
  }[view] || renderHome)();
  if (view === 'search' && !detail) {
    const input = $('searchInput');
    input.value = searchQuery;
    input.addEventListener('input', () => {
      searchQuery = input.value.slice(0, 200);
      clearTimeout(searchTimer);
      searchTimer = setTimeout(() => { if (searchQuery.trim()) void runSearch(); }, 450);
    });
    input.addEventListener('keydown', event => { if (event.key === 'Enter') void runSearch(); });
  }
  for (const [id, target, update] of [
    ['localSearchInput', 'localTrackList', value => { localQuery = value; return songs; }],
    ['detailSearchInput', 'detailTrackList', value => { detailQuery = value; return detail?.items || []; }]
  ]) {
    const input = $(id);
    if (!input) continue;
    input.value = id === 'localSearchInput' ? localQuery : detailQuery;
    input.addEventListener('input', () => {
      const source = update(input.value.slice(0, 150));
      const query = normalize(input.value);
      $(target).innerHTML = source.filter(item => normalize(`${titleOf(item)} ${artistOf(item)} ${albumOf(item)}`).includes(query)).map(row).join('')
        || '<p class="muted">No hay canciones que coincidan.</p>';
    });
  }
  if (focusedSearchId) {
    const input = $(focusedSearchId);
    if (input) {
      input.focus({ preventScroll: true });
      if (selection.start !== null && selection.end !== null) {
        input.setSelectionRange(selection.start, selection.end, selection.direction || 'none');
      }
    }
  }
}

function viewActions() {
  if (view === 'songs') return action('＋ Agregar', 'import-files') + action('↻', 'refresh');
  if (view === 'playlists') return action('＋ Nueva playlist', 'new-playlist', 'primary');
  if (view === 'extensions') return action('＋ Instalar .sflx', 'install-extension');
  return '';
}
function detailActions() {
  if (!detail) return '';
  const kind = typeOf(detail.item);
  if (kind === 'album' || kind === 'playlist') return action('▶ Escuchar', 'play-all', 'primary')
    + (detail.online ? action('↓ Descargar álbum/lista', 'download-all') : '')
    + (!detail.online && kind === 'playlist' ? action('⋯', 'playlist-menu') : '');
  return '';
}

function renderHome() {
  const recent = (state.history || []).map(key => songs.find(song => keyOf(song) === key)).filter(Boolean).slice(0, 8);
  const recentMix = recent.length ? recent : songs.slice(0, 8);
  const playlists = (state.playlists || []).slice(0, 6).map(item => ({
    id: item.id, name: item.name, artists: `${item.songIds.length} canciones`, item_type: 'playlist', local: true
  }));
  const featured = homeSections.map(sectionData => section(sectionData.title, sectionData.items)).join('');
  return `<div class="hero"><div><span class="eyebrow">BIENVENIDO A RMUSIC</span><h2>Tu música en Windows</h2><p>Escucha tus canciones, playlists y álbumes desde un solo lugar.</p>${action('Explorar música', 'go-search', 'primary')}</div><div class="hero-graphic">♫</div></div>
    ${selectionBar()}
    ${section('Escuchado recientemente', recentMix)}
    ${section('Tus playlists', playlists)}
    ${homeLoading ? '<div class="banner">Cargando recomendaciones…</div>' : featured || '<div class="footer-note">Busca música o importa canciones para comenzar.</div>'}`;
}
function renderSearch() {
  const filters = [
    ['all', 'Todo'], ['track', 'Canciones'], ['album', 'Álbumes'], ['artist', 'Artistas'], ['playlist', 'Playlists']
  ];
  const shown = category === 'all' ? searchResults : searchResults.filter(item => typeOf(item) === typeOf({ item_type: category }));
  const grouped = category === 'all'
    ? ['artist', 'album', 'playlist', 'track'].map(kind => section(
      ({ artist: 'Artistas', album: 'Álbumes', playlist: 'Playlists', track: 'Canciones' })[kind],
      shown.filter(item => typeOf(item) === kind).slice(0, kind === 'track' ? 24 : 12)
    )).join('')
    : category === 'track' ? `<div class="track-list">${shown.map(row).join('')}</div>` : section(filters.find(([id]) => id === category)?.[1] || '', shown);
  return `<div class="search-wrap"><span class="search-symbol">⌕</span><input class="search-field" id="searchInput" placeholder="Canción, álbum o artista" aria-label="Buscar música"><button class="icon-button search-clear" data-action="clear-search">×</button></div>
    <div class="tabs">${filters.map(([id, label]) => `<button class="tab ${category === id ? 'active' : ''}" data-action="category" data-category="${id}">${label}</button>`).join('')}</div>
    ${selectionBar()}
    ${searchLoading ? '<div class="banner">Buscando música…</div>' : ''}
    ${searchQuery.trim() ? grouped || (!searchLoading ? empty('Sin resultados', 'Prueba con otro nombre o cambia de proveedor en Ajustes.', '⌕') : '') : empty('Descubre música', 'Escribe un artista, canción, álbum o playlist.', '⌕')}`;
}
function renderSongs() {
  const filtered = songs.filter(item => normalize(`${titleOf(item)} ${artistOf(item)} ${albumOf(item)}`).includes(normalize(localQuery)));
  return songs.length ? `<p class="muted">${songs.length} canciones en este equipo. Usa el menú de cada canción para seleccionarla o eliminarla.</p><div class="search-wrap"><span class="search-symbol">⌕</span><input class="search-field" id="localSearchInput" placeholder="Buscar en tus canciones" aria-label="Buscar en tus canciones"></div>${selectionBar()}<div class="track-list" id="localTrackList">${filtered.map(row).join('') || '<p class="muted">No hay canciones que coincidan.</p>'}</div>`
    : empty('Tu biblioteca está vacía', 'Agrega archivos o una carpeta para ver tus canciones aquí.');
}
function renderAlbums() {
  const groups = new Map();
  for (const song of songs) {
    const key = `${normalize(song.album)}|${normalize(song.artist)}`;
    if (!groups.has(key)) groups.set(key, { id: key, name: song.album, artists: song.artist, artwork: song.artwork, item_type: 'album', local: true, songs: [] });
    groups.get(key).songs.push(song);
  }
  return groups.size ? section('En tu biblioteca', [...groups.values()]) : empty('No hay álbumes', 'Importa música para organizar tus álbumes.');
}
function renderPlaylists() {
  const list = (state.playlists || []).map(playlist => {
    const first = playlistItems(playlist)[0];
    return { id: playlist.id, name: playlist.name, artists: `${playlist.songIds.length} canciones`,
      artwork: first?.artwork, item_type: 'playlist', local: true };
  });
  return list.length ? section('Creadas por ti', list) : empty('Crea tu primera playlist', 'Agrupa tus canciones favoritas y escúchalas de corrido.', '▤');
}
function renderDownloads() {
  const tabs = [['active', 'En curso'], ['completed', 'Descargadas'], ['failed', 'No se pudieron descargar']];
  const jobs = (state.downloads || []).filter(job => downloadTab === 'active'
    ? ['queued', 'active'].includes(job.status) : downloadTab === 'completed'
      ? job.status === 'completed' : ['failed', 'cancelled'].includes(job.status));
  return `<div class="tabs">${tabs.map(([id, label]) => `<button class="tab ${downloadTab === id ? 'active' : ''}" data-action="download-tab" data-tab="${id}">${label}</button>`).join('')}</div>
    ${jobs.length ? jobs.map(job => {
      const currentProgress = progress?.items?.[job.id];
      const percent = job.status === 'completed' ? 100 : Math.max(0, Math.min(100, Math.round((currentProgress?.progress || 0) * 100)));
      return `<div class="download-row">${art(job.item, 'row-art')}<div><strong>${esc(titleOf(job.item))}</strong><small>${esc(artistOf(job.item))} · ${job.status === 'queued' ? 'En espera' : job.status === 'active' ? `${percent}% · ${esc(currentProgress?.stage || 'Descargando')}` : job.status === 'completed' ? 'Descargada' : esc(job.error || 'Cancelada')}</small>${job.status === 'active' ? `<div class="download-progress"><div style="width:${percent}%"></div></div>` : ''}</div><div class="row-actions">${job.status === 'active' || job.status === 'queued' ? `<button class="quiet" data-action="cancel-download" data-id="${esc(job.id)}">Cancelar</button>` : job.status === 'failed' || job.status === 'cancelled' ? `<button class="secondary" data-action="retry-download" data-id="${esc(job.id)}">Reintentar</button><button class="quiet" data-action="remove-download" data-id="${esc(job.id)}">Eliminar</button>` : `<button class="quiet" data-action="play-downloaded" data-id="${esc(job.id)}">Escuchar</button>`}</div></div>`;
    }).join('') : empty('No hay canciones aquí', downloadTab === 'active' ? 'Las descargas en curso aparecerán en esta pestaña.' : downloadTab === 'completed' ? 'Las canciones descargadas aparecerán aquí.' : 'Las descargas fallidas aparecerán aquí.', '↓')}`;
}
function renderExtensions() {
  return `<p class="muted">Estas son las extensiones incluidas con RMusic. Activa las que quieras usar para buscar, escuchar o descargar.</p>${providers.map(item => `<div class="extension-row"><div class="extension-name"><strong>${esc(item.display_name || item.name)}</strong><small>${esc(item.description || '')} · v${esc(item.version || '')}</small></div><button class="quiet" data-action="extension-settings" data-id="${esc(item.id)}">Configurar</button><input type="checkbox" class="switch" data-action="extension-toggle" data-id="${esc(item.id)}" ${item.enabled ? 'checked' : ''} aria-label="Activar ${esc(item.display_name)}"></div>`).join('')}`;
}
let accountStatus = null;
async function pairAccount() {
  const pair = await api.accountPair();
  dialogView('Vincular tu cuenta', `<p>En Android abre Ajustes → Cuenta → Vincular PC o Roku e introduce:</p><h2 id="accountPairCode">${esc(pair.userCode)}</h2><p>Este código caduca en 10 minutos. Autoriza solo tu propio dispositivo.</p>`, [{ label: 'Cancelar', action: () => api.accountCancel() }]);
  const poll = async () => {
    if (!$('accountPairCode') || $('dialog').classList.contains('hidden')) return;
    if (Date.now() > pair.expiresAt) { $('dialog').classList.add('hidden'); toast('El código caducó. Solicita otro.'); return; }
    try {
      const status = await api.accountPoll();
      if (status.connected) { accountStatus = status; $('dialog').classList.add('hidden'); render(); toast('Cuenta vinculada. Playlists recuperadas.'); return; }
      setTimeout(poll, 5000);
    } catch (error) { $('dialog').classList.add('hidden'); toast(error.message); }
  };
  setTimeout(poll, 5000);
}
function renderSettings() {
  const settings = state.settings || {};
  return `<div class="settings-list">
    <div class="setting-row"><div><strong>Cuenta de RMusic</strong><small>${esc(accountStatus?.connected ? accountStatus.profile?.email : 'Vincula esta PC desde tu Android para recuperar tus playlists.')}</small></div>${action(accountStatus?.connected ? 'Cerrar sesión' : 'Vincular cuenta', accountStatus?.connected ? 'account-logout' : 'account-pair')}</div>
    ${accountStatus?.connected ? `<div class="setting-row"><div><strong>Playlists de tu cuenta</strong><small>Se sincronizan automáticamente mientras RMusic está abierto.</small></div>${action('Sincronizar', 'account-sync')}</div>` : ''}
    <div class="setting-row"><div><strong>Proveedor principal</strong><small>Se usa para Inicio y búsqueda; el nombre no aparece en esas pantallas.</small></div><select id="providerSelect">${providers.filter(item => item.enabled && item.has_metadata_provider).map(item => `<option value="${esc(item.id)}" ${settings.provider === item.id ? 'selected' : ''}>${esc(item.display_name)}</option>`).join('')}</select></div>
    <div class="setting-row"><div><strong>Color dinámico</strong><small>Usar los colores de la portada actual como fondo.</small></div><input class="switch" type="checkbox" data-setting="dynamicColor" ${settings.dynamicColor ? 'checked' : ''}></div>
    <div class="setting-row"><div><strong>Desenfoque de portada</strong><small>Fondo ambiental en el reproductor completo.</small></div><input class="switch" type="checkbox" data-setting="blur" ${settings.blur ? 'checked' : ''}></div>
    <div class="setting-row"><div><strong>Letras automáticas</strong><small>Buscar la letra de la canción al reproducirla.</small></div><input class="switch" type="checkbox" data-setting="automaticLyrics" ${settings.automaticLyrics ? 'checked' : ''}></div>
    <div class="setting-row"><div><strong>Carpeta de descargas</strong><small>${esc(settings.downloadFolder || 'Música\\RMusic')}</small></div>${action('Elegir carpeta', 'download-folder')}</div>
    <div class="setting-row"><div><strong>Actualizar biblioteca</strong><small>Volver a leer archivos y carpetas agregadas.</small></div>${action('Actualizar', 'refresh')}</div>
  </div>`;
}

function selectionBar() {
  if (!selected.size) return '';
  return `<div class="selection-bar"><strong>${selected.size} seleccionada${selected.size === 1 ? '' : 's'}</strong><div>${action('＋ Playlist', 'add-selected-playlist')}${detail && !detail.online && typeOf(detail.item) === 'playlist' ? action('Quitar de playlist', 'remove-selected-playlist') : ''}${[...selected.values()].some(item => !isDownloaded(item)) ? action('↓ Descargar', 'download-selected') : ''}${[...selected.values()].some(item => item.file) ? action('Eliminar archivos', 'delete-selected') : ''}${action('Cancelar', 'clear-selection', 'quiet')}</div></div>`;
}

function renderDetail() {
  const item = detail.item, kind = typeOf(item);
  const entries = detail.items || [];
  return `<div class="detail-hero">${art(item, 'detail-art card-art')}<div><span class="muted">${kind === 'playlist' ? 'PLAYLIST' : kind === 'album' ? 'ÁLBUM' : 'ARTISTA'}</span><h2>${esc(titleOf(item))}</h2><p>${esc(artistOf(item))} · ${entries.length} canciones</p>${loadingDetail ? '<span class="muted">Cargando canciones…</span>' : ''}</div></div>
    ${selectionBar()}
    ${entries.length ? `<div class="search-wrap"><span class="search-symbol">⌕</span><input class="search-field" id="detailSearchInput" placeholder="Buscar dentro de ${kind === 'playlist' ? 'esta playlist' : 'este álbum'}" aria-label="Buscar canciones aquí"></div><div class="track-list" id="detailTrackList">${entries.filter(entry => normalize(`${titleOf(entry)} ${artistOf(entry)} ${albumOf(entry)}`).includes(normalize(detailQuery))).map(row).join('') || '<p class="muted">No hay canciones que coincidan.</p>'}</div>` : !loadingDetail ? empty('No hay canciones disponibles', 'Prueba otra playlist o actualiza los resultados.') : ''}`;
}

function detailItems(data) {
  const output = [];
  for (const name of ['tracks', 'track_list', 'top_tracks', 'songs', 'items']) {
    const values = data?.[name];
    if (Array.isArray(values)) output.push(...values.map(value => value?.track || value?.item || value));
    if (values && typeof values === 'object' && Array.isArray(values.items)) output.push(...values.items);
  }
  if (Array.isArray(data?.albums) && !output.length) output.push(...data.albums.flatMap(album => album.tracks || []));
  return output.filter(item => item && item.id && typeOf(item) === 'track');
}

async function openItem(item) {
  if (typeOf(item) === 'track') { await play(item, visibleTracks()); return; }
  if (item.local) {
    const entries = typeOf(item) === 'playlist'
      ? playlistItems(state.playlists.find(playlist => playlist.id === item.id))
      : songs.filter(song => normalize(song.album) === normalize(item.name) && normalize(song.artist) === normalize(item.artists));
    detail = { item, online: false, items: entries };
    detailQuery = '';
    selected.clear();
    render();
    return;
  }
  detail = { item, online: true, items: [] };
  detailQuery = '';
  loadingDetail = true;
  selected.clear();
  render();
  try {
    const data = await api.metadata(item.source || provider()?.id, typeOf(item), String(item.id));
    if (!detail || detail.item !== item) return;
    detail.items = detailItems(data).map(track => ({ ...track, source: item.source || provider()?.id }));
    if (data?.name) detail.item = { ...item, ...data, source: item.source };
  } catch (error) { toast(error.message); }
  finally { loadingDetail = false; render(); }
}

function visibleTracks() {
  if (detail) return detail.items || [];
  if (view === 'songs') return songs;
  if (view === 'search') return searchResults.filter(item => typeOf(item) === 'track');
  if (view === 'home') return homeSections.flatMap(sectionData => sectionData.items).filter(item => typeOf(item) === 'track');
  return songs;
}

async function loadHome() {
  const source = provider()?.id;
  if (!source) { homeSections = []; render(); return; }
  homeLoading = true;
  if (view === 'home') render();
  try {
    const feed = await api.home(source);
    homeSections = (feed?.sections || []).map(sectionData => ({
      title: sectionData.title || 'Descubre',
      items: (sectionData.items || []).filter(item => item.id).slice(0, 20)
        .map(item => ({ ...item, item_type: item.item_type || item.type || 'track', source }))
    })).filter(sectionData => sectionData.items.length).slice(0, 12);
  } catch (error) { homeSections = []; if (view === 'home') toast('No se pudieron cargar las recomendaciones. Puedes usar la búsqueda.'); }
  finally { homeLoading = false; if (view === 'home' && !detail) render(); }
}

async function runSearch() {
  if (!searchQuery.trim()) { searchResults = []; render(); return; }
  const source = provider()?.id;
  if (!source) { toast('Activa una extensión de búsqueda en Extensiones.'); return; }
  const query = searchQuery.trim();
  searchLoading = true;
  render();
  try {
    const filter = provider()?.search_behavior?.filters?.find(item => typeOf({ item_type: item.id }) === category)?.id;
    const result = await api.search(source, query, category === 'all' ? 'all' : filter || category);
    if (query !== searchQuery.trim()) return;
    searchResults = (Array.isArray(result) ? result : result?.items || []).filter(item => item.id)
      .map(item => ({ ...item, item_type: item.item_type || item.type || 'track', source }));
  } catch (error) { searchResults = []; toast(error.message); }
  finally { searchLoading = false; if (view === 'search' && !detail) render(); }
}

function setView(next) {
  view = next;
  detail = null;
  selected.clear();
  render();
  if (next === 'home' && !homeSections.length && !homeLoading) void loadHome();
}

function updateAmbient() {
  const cover = current && artOf(current);
  const ambient = $('ambient');
  ambient.classList.toggle('has-art', !!cover && !!state.settings?.dynamicColor);
  ambient.style.setProperty('--ambient-image', cover ? `url("${cover.replace(/["\\]/g, '')}")` : 'none');
  $('fullBackground').style.backgroundImage = cover && state.settings?.blur ? `url("${cover.replace(/["\\]/g, '')}")` : 'none';
}

function updatePlayer() {
  const title = current ? titleOf(current) : 'Elige una canción';
  const artist = current ? artistOf(current) : 'RMusic para Windows';
  $('miniTitle').textContent = $('nowTitle').textContent = $('fullTitle').textContent = title;
  $('miniArtist').textContent = $('nowArtist').textContent = $('fullArtist').textContent = artist;
  $('fullAlbum').textContent = current ? albumOf(current) : '';
  for (const id of ['miniArt', 'nowArtwork', 'fullArt']) {
    const element = $(id);
    element.innerHTML = current && artOf(current) ? `<img src="${esc(artOf(current))}" alt="Portada">` : '♫';
  }
  const playing = current && !audio.paused;
  $('playButton').textContent = $('fullPlay').textContent = preparing ? '…' : playing ? 'Ⅱ' : '▶';
  $('playButton').title = $('fullPlay').title = preparing ? 'Preparando la canción completa' : playing ? 'Pausar' : 'Reproducir';
  $('fullFavorite').textContent = current && state.favorites?.includes(keyOf(current)) ? '♥ Me gusta' : '♡ Me gusta';
  $('fullDownload').textContent = current && isDownloaded(current) ? '✓ Descargada' : '↓ Descargar';
  $('fullDownload').disabled = !current || isDownloaded(current);
  $('shuffleButton').classList.toggle('on', !!state.settings?.shuffle);
  $('fullShuffle').classList.toggle('on', !!state.settings?.shuffle);
  $('repeatButton').classList.toggle('on', state.settings?.repeat !== 'off');
  $('fullRepeat').classList.toggle('on', state.settings?.repeat !== 'off');
  $('repeatButton').title = $('fullRepeat').title = state.settings?.repeat === 'one' ? 'Repetir una canción' : state.settings?.repeat === 'all' ? 'Repetir todas' : 'Sin repetición';
  $('queuePreview').innerHTML = queue.slice(Math.max(0, queueIndex), queueIndex + 8).map((item, offset) =>
    `<div class="queue-item ${offset === 0 ? 'active' : ''}">${esc(titleOf(item))} · ${esc(artistOf(item))}</div>`).join('');
  updateAmbient();
  updateProgress();
}

const syncTrack = item => ({
  id: String(item?.id || ''), source: item?.source || '', title: titleOf(item),
  artist: artistOf(item), album: albumOf(item), art: artOf(item),
  duration_ms: Number(item?.durationMs || item?.duration_ms || 0)
});

async function publishPlayback(playing) {
  if (!current || applyingRemotePlayback) return;
  await api.publishPlayback({ track: syncTrack(current), playing, positionMs: Math.round((audio.currentTime || 0) * 1000) });
}

async function play(item, list, broadcast = true) {
  if (!item) return;
  const resolved = item.file ? item : localMatch(item) || item;
  const normalizedQueue = (list?.length ? list : [item]).filter(entry => typeOf(entry) === 'track')
    .map(entry => entry.file ? entry : localMatch(entry) || entry);
  queue = normalizedQueue.length ? normalizedQueue : [resolved];
  queueIndex = Math.max(0, queue.findIndex(entry => keyOf(entry) === keyOf(resolved)));
  current = resolved;
  const version = ++playVersion;
  preparing = true;
  audio.pause();
  audio.removeAttribute('src');
  audio.load();
  updatePlayer();
  try {
    const stream = await api.prepareStream(resolved);
    if (version !== playVersion) return;
    audio.src = stream.url;
    audio.load();
    audio.currentTime = 0;
    await audio.play();
    if (version !== playVersion) return;
    preparing = false;
    updatePlayer();
    const key = keyOf(resolved);
    state.history = [key, ...(state.history || []).filter(value => value !== key)].slice(0, 70);
    state.playCounts[key] = (state.playCounts[key] || 0) + 1;
    persist();
    if (state.settings?.automaticLyrics) void loadLyrics(resolved, version);
    if (broadcast) void publishPlayback(true);
  } catch (error) {
    if (version === playVersion) {
      preparing = false;
      toast(error.message || 'No se pudo reproducir esta canción.');
      updatePlayer();
    }
  }
}

function togglePlay() {
  if (preparing) return;
  if (!current) { const first = visibleTracks()[0]; if (first) void play(first, visibleTracks()); return; }
  if (audio.paused) {
    void audio.play().then(() => publishPlayback(true)).catch(error => toast(error.message));
  } else {
    audio.pause();
    void publishPlayback(false);
  }
}

async function applyRemotePlayback(playback) {
  const remote = playback?.track;
  if (!remote) return;
  const remoteTitle = remote.title || remote.name || '';
  const remoteArtist = remote.artist || remote.artists || '';
  if (!remoteTitle) return;
  applyingRemotePlayback = true;
  try {
    const same = current && normalize(titleOf(current)) === normalize(remoteTitle)
      && normalize(artistOf(current)) === normalize(remoteArtist);
    if (!same) {
      let item = localMatch({ ...remote, title: remoteTitle, artist: remoteArtist });
      if (!item) {
        const source = provider()?.id;
        if (!source) return;
        const result = await api.search(source, `${remoteTitle} ${remoteArtist}`.trim(), 'tracks');
        const items = (Array.isArray(result) ? result : result?.items || []).filter(entry => typeOf(entry) === 'track');
        item = items.find(entry => normalize(titleOf(entry)) === normalize(remoteTitle)) || items[0];
        if (item) item = { ...item, source };
      }
      if (!item) return;
      await play(item, [item], false);
    }
    if (Number.isFinite(playback.positionMs) && Math.abs(audio.currentTime * 1000 - playback.positionMs) > 5000) {
      audio.currentTime = Math.max(0, playback.positionMs / 1000);
    }
    if (playback.playing === false) audio.pause();
    else if (audio.paused) await audio.play();
    updatePlayer();
  } catch (error) { toast(error.message || 'No se pudo sincronizar la reproducción.'); }
  finally { applyingRemotePlayback = false; }
}
function next(ended = false) {
  if (!queue.length) return;
  if (ended && state.settings?.repeat === 'one') { audio.currentTime = 0; void audio.play(); return; }
  if (state.settings?.shuffle && queue.length > 1) queueIndex = (queueIndex + 1 + Math.floor(Math.random() * (queue.length - 1))) % queue.length;
  else queueIndex++;
  if (queueIndex >= queue.length) {
    if (state.settings?.repeat === 'all') queueIndex = 0;
    else { queueIndex = queue.length - 1; audio.pause(); updatePlayer(); return; }
  }
  void play(queue[queueIndex], queue);
}
function previous() {
  if (audio.currentTime > 3) { audio.currentTime = 0; return; }
  if (queueIndex > 0) void play(queue[queueIndex - 1], queue);
  else audio.currentTime = 0;
}

function parseLyrics(text) {
  return String(text || '').split(/\r?\n/).flatMap(line => {
    const markers = [...line.matchAll(/\[(\d{1,3}):(\d{2})(?:\.(\d{1,3}))?\]/g)];
    const words = line.replace(/\[[^\]]*\]/g, '').trim();
    if (!markers.length || !words) return [];
    return markers.map(match => ({ time: Number(match[1]) * 60000 + Number(match[2]) * 1000 + Number((match[3] || '').padEnd(3, '0')), text: words }));
  }).sort((a, b) => a.time - b.time);
}
async function loadLyrics(item, version) {
  lyrics = null; lyricLines = []; lyricLine = -1;
  updateLyrics();
  try {
    const result = await api.lyrics(item);
    if (version !== playVersion) return;
    lyrics = result;
    lyricLines = parseLyrics(result?.lyrics);
    updateLyrics();
  } catch {}
}
function updateLyrics() {
  const offset = state.lyricOffsets?.[current ? keyOf(current) : ''] || 0;
  const position = audio.currentTime * 1000 + offset;
  const index = lyricLines.findLastIndex(line => line.time <= position);
  if (index === lyricLine && lyricLines.length) return;
  lyricLine = index;
  $('activeVerse').textContent = lyricLines[index]?.text || (!lyrics?.lyrics ? 'La letra aparecerá aquí' : lyrics.lyrics.replace(/\[[^\]]*\]/g, '').trim().split('\n').find(Boolean) || 'Sin letra sincronizada');
  $('nextVerse').textContent = lyricLines[index + 1]?.text || '';
}
function updateProgress() {
  const duration = Number.isFinite(audio.duration) ? audio.duration : (current?.durationMs || current?.duration_ms || 0) / 1000;
  const position = Number.isFinite(audio.currentTime) ? audio.currentTime : 0;
  const ratio = duration > 0 ? Math.max(0, Math.min(1000, Math.round(position / duration * 1000))) : 0;
  $('seekBar').value = $('fullSeek').value = ratio;
  $('elapsed').textContent = $('fullElapsed').textContent = formatTime(position * 1000);
  $('remaining').textContent = $('fullRemaining').textContent = '-' + formatTime(Math.max(0, duration - position) * 1000);
  updateLyrics();
  if ('mediaSession' in navigator && current) navigator.mediaSession.setPositionState?.({
    duration: duration || 1, playbackRate: 1, position: Math.min(position, duration || 1)
  });
}

function persist() {
  void api.saveState({
    playlists: state.playlists, favorites: state.favorites, history: state.history,
    playCounts: state.playCounts, lyricOffsets: state.lyricOffsets, settings: state.settings
  }).catch(error => toast(error.message));
}

function dialogView(title, body, buttons) {
  $('dialog').innerHTML = `<div class="dialog-card"><h2>${esc(title)}</h2>${body}<div class="dialog-actions">${buttons.map((button, index) =>
    `<button class="${button.primary ? 'primary' : 'secondary'}" data-dialog="${index}">${esc(button.label)}</button>`).join('')}</div></div>`;
  $('dialog').classList.remove('hidden');
  $('dialog').onclick = event => {
    const button = event.target.closest('[data-dialog]');
    if (!button) { if (event.target === $('dialog')) $('dialog').classList.add('hidden'); return; }
    $('dialog').classList.add('hidden');
    const action = buttons[Number(button.dataset.dialog)].action;
    if (action) void action();
  };
}

function itemMenu(item) {
  const choices = [
    { label: 'Seleccionar', action: () => toggleSelection(item) },
    { label: 'Agregar a playlist', action: () => addToPlaylist([item]) }
  ];
  if (!isDownloaded(item)) choices.push({ label: 'Descargar', action: () => void downloadItem(item) });
  if (detail && !detail.online && typeOf(detail.item) === 'playlist') {
    choices.push({ label: 'Quitar de playlist', action: () => removeFromPlaylist([item]) });
  }
  if (item.file) choices.push({ label: 'Eliminar archivo', action: () => confirmDelete([item]) });
  dialogView(titleOf(item), `<p>${esc(artistOf(item))}</p>`, choices);
}
function toggleSelection(item) {
  const key = keyOf(item);
  selected.has(key) ? selected.delete(key) : selected.set(key, item);
  render();
}
function confirmDelete(items) {
  dialogView('Eliminar canciones', `<p>¿Quieres enviar ${items.length} archivo${items.length === 1 ? '' : 's'} a la Papelera?</p>`, [
    { label: 'Cancelar' }, { label: 'Eliminar', primary: true, action: async () => {
      for (const item of items.filter(item => item.file)) {
        try { songs = await api.deleteLocal(item.file); }
        catch (error) { toast(error.message); }
      }
      selected.clear(); render();
    }}
  ]);
}
function createPlaylist(items = []) {
  dialogView('Nueva playlist', '<input id="playlistName" maxlength="70" placeholder="Nombre de la playlist">', [
    { label: 'Cancelar' }, { label: 'Crear', primary: true, action: () => {
      const name = $('playlistName').value.trim();
      if (!name) return toast('Escribe un nombre para la playlist.');
      const songIds = [...new Set(items.map(keyOf))];
      const onlineItems = Object.fromEntries(items.filter(item => !item.file).map(item => [keyOf(item), item]));
      state.playlists.push({ id: crypto.randomUUID(), name, songIds, onlineItems });
      selected.clear(); persist(); render();
    }}
  ]);
}
function addToPlaylist(items) {
  if (!state.playlists.length) return createPlaylist(items);
  dialogView('Agregar a playlist', `<select id="playlistChoice">${state.playlists.map(playlist =>
    `<option value="${esc(playlist.id)}">${esc(playlist.name)}</option>`).join('')}</select>`, [
    { label: 'Cancelar' }, { label: 'Agregar', primary: true, action: () => {
      const playlist = state.playlists.find(item => item.id === $('playlistChoice').value);
      if (!playlist) return;
      for (const item of items) {
        const id = keyOf(item);
        if (!playlist.songIds.includes(id)) playlist.songIds.push(id);
        if (!item.file) {
          playlist.onlineItems ||= {};
          playlist.onlineItems[id] = item;
        }
      }
      persist(); selected.clear(); render(); toast('Canciones agregadas a la playlist.');
    }}
  ]);
}

function removeFromPlaylist(items) {
  if (!detail || detail.online || typeOf(detail.item) !== 'playlist') return;
  const playlist = state.playlists.find(entry => entry.id === detail.item.id);
  if (!playlist) return;
  const keys = new Set(items.map(keyOf));
  playlist.songIds = playlist.songIds.filter(id => !keys.has(id));
  for (const key of keys) delete playlist.onlineItems?.[key];
  detail.items = playlistItems(playlist);
  selected.clear(); persist(); render();
  toast('Canciones quitadas de la playlist.');
}

async function downloadItem(item) {
  try {
    const result = await api.download(item, item.source || provider()?.id, 'best');
    toast(result?.message || 'Canción agregada a Descargas.');
    if (view === 'downloads') render();
  } catch (error) { toast(error.message); }
}

function playlistMenu() {
  if (!detail || typeOf(detail.item) !== 'playlist' || detail.online) return;
  const playlist = state.playlists.find(item => item.id === detail.item.id);
  if (!playlist) return;
  dialogView(playlist.name, '<p>Administra esta playlist.</p>', [
    { label: 'Renombrar', action: () => {
      dialogView('Renombrar playlist', `<input id="renamePlaylist" maxlength="70" value="${esc(playlist.name)}">`, [
        { label: 'Cancelar' }, { label: 'Guardar', primary: true, action: () => {
          const name = $('renamePlaylist').value.trim();
          if (!name) return;
          playlist.name = name; detail.item.name = name; persist(); render();
        }}
      ]);
    }},
    { label: 'Eliminar', action: () => {
      dialogView('Eliminar playlist', '<p>Las canciones permanecerán en tu biblioteca.</p>', [
        { label: 'Cancelar' }, { label: 'Eliminar', primary: true, action: () => {
          state.playlists = state.playlists.filter(item => item.id !== playlist.id);
          detail = null; persist(); render();
        }}
      ]);
    }}
  ]);
}

async function extensionSettings(id) {
  const extension = providers.find(item => item.id === id);
  if (!extension) return;
  let currentSettings = {};
  try { currentSettings = await api.providerSettings(id); } catch (error) { toast(error.message); }
  const fields = (extension.settings || []).map(setting => {
    const value = currentSettings?.[setting.key] ?? setting.default ?? '';
    const input = setting.type === 'select'
      ? `<select data-extension-setting="${esc(setting.key)}">${(setting.options || []).map(option =>
        `<option value="${esc(option)}" ${String(value) === String(option) ? 'selected' : ''}>${esc(option)}</option>`).join('')}</select>`
      : `<input type="${setting.secret ? 'password' : 'text'}" data-extension-setting="${esc(setting.key)}" value="${esc(value)}">`;
    return `<label><strong>${esc(setting.label || setting.key)}</strong>${input}<small class="muted">${esc(setting.description || '')}</small></label>`;
  }).join('');
  dialogView(extension.display_name || id, fields || '<p>Esta extensión no tiene opciones adicionales.</p>', [
    { label: 'Cancelar' }, { label: 'Guardar', primary: true, action: async () => {
      const settings = { ...currentSettings };
      $('dialog').querySelectorAll('[data-extension-setting]').forEach(input => { settings[input.dataset.extensionSetting] = input.value; });
      try { await api.setProviderSettings(id, settings); toast('Configuración guardada.'); }
      catch (error) { toast(error.message); }
    }}
  ]);
}

function showLyricsDialog() {
  const text = lyrics?.lyrics || '';
  const body = lyricLines.length
    ? `<div id="lyricsScroll" style="max-height:55vh;overflow:auto;display:grid;gap:11px">${lyricLines.map((line, index) =>
      `<div data-lyric-line="${index}" style="padding:9px;border-radius:9px;cursor:pointer">${esc(line.text)}</div>`).join('')}</div><p class="muted">Pulsa un verso para ir a ese punto. Fuente: ${esc(lyrics?.source || 'desconocida')}</p>`
    : `<div style="white-space:pre-wrap;max-height:55vh;overflow:auto">${esc(text || 'No se encontró letra para esta canción.')}</div>`;
  dialogView('Letra de ' + titleOf(current), body, [{ label: 'Cerrar' }]);
  $('dialog').querySelectorAll('[data-lyric-line]').forEach(element => {
    element.onclick = () => {
      const line = lyricLines[Number(element.dataset.lyricLine)];
      if (line) audio.currentTime = Math.max(0, (line.time - (state.lyricOffsets[keyOf(current)] || 0)) / 1000);
    };
  });
  updateLyrics();
}

function synchronizeLyrics() {
  if (!current) return;
  const key = keyOf(current);
  const offset = Number(state.lyricOffsets[key] || 0);
  dialogView('Sincronizar letra', `<p>Si la letra va adelantada, usa −. Si va atrasada, usa +.</p><input id="lyricOffset" type="number" step="0.5" min="-30" max="30" value="${offset / 1000}"><small class="muted">Ajuste en segundos</small>`, [
    { label: 'Restablecer', action: () => { state.lyricOffsets[key] = 0; persist(); lyricLine = -1; updateLyrics(); } },
    { label: 'Guardar', primary: true, action: () => {
      const seconds = Number($('lyricOffset').value);
      if (!Number.isFinite(seconds)) return;
      state.lyricOffsets[key] = Math.round(Math.max(-30, Math.min(30, seconds)) * 1000);
      persist(); lyricLine = -1; updateLyrics();
    }}
  ]);
}

async function handleAction(button) {
  const name = button.dataset.action;
  const id = button.dataset.id;
  const item = displayed.get(button.dataset.key);
  try {
    switch (name) {
      case 'account-pair': await pairAccount(); break;
      case 'account-logout': accountStatus = await api.accountLogout(); render(); break;
      case 'account-sync': accountStatus = await api.accountSync(); toast('Playlists sincronizadas.'); render(); break;
      case 'import-files': songs = await api.addFiles() || songs; render(); break;
      case 'refresh': songs = await api.refreshLibrary(); render(); toast('Biblioteca actualizada.'); break;
      case 'new-playlist': createPlaylist(); break;
      case 'go-search': setView('search'); $('searchInput')?.focus(); break;
      case 'clear-search': searchQuery = ''; searchResults = []; render(); $('searchInput')?.focus(); break;
      case 'category': category = button.dataset.category; render(); if (searchQuery.trim()) await runSearch(); break;
      case 'item-menu': if (item) itemMenu(item); break;
      case 'play-all': if (detail?.items?.length) await play(detail.items[0], detail.items); break;
      case 'download-all': if (detail?.items?.length) { for (const track of detail.items) await api.download(track, track.source || provider()?.id, 'best'); toast('Canciones agregadas a Descargas.'); } break;
      case 'playlist-menu': playlistMenu(); break;
      case 'add-selected-playlist': addToPlaylist([...selected.values()]); break;
      case 'download-selected': for (const track of selected.values()) if (!isDownloaded(track)) await api.download(track, track.source || provider()?.id, 'best'); selected.clear(); render(); toast('Canciones agregadas a Descargas.'); break;
      case 'remove-selected-playlist': removeFromPlaylist([...selected.values()]); break;
      case 'delete-selected': confirmDelete([...selected.values()]); break;
      case 'clear-selection': selected.clear(); render(); break;
      case 'download-tab': downloadTab = button.dataset.tab; render(); break;
      case 'cancel-download': await api.cancelDownload(id); break;
      case 'retry-download': await api.retryDownload(id); break;
      case 'remove-download': await api.removeDownload(id); break;
      case 'play-downloaded': {
        const job = state.downloads.find(value => value.id === id);
        const local = songs.find(song => song.file === job?.file);
        if (local) await play(local, songs); else toast('El archivo ya no está en la biblioteca.');
        break;
      }
      case 'download-folder': {
        const folder = await api.chooseDownloadFolder();
        if (folder) { state.settings.downloadFolder = folder; render(); }
        break;
      }
      case 'install-extension': {
        const updated = await api.installProvider();
        if (updated) { providers = updated; render(); }
        break;
      }
      case 'extension-settings': await extensionSettings(id); break;
    }
  } catch (error) { toast(error.message); }
}

function bind() {
  $('navigation').onclick = event => {
    const button = event.target.closest('[data-view]');
    if (button) setView(button.dataset.view);
  };
  $('backButton').onclick = () => { detail = null; selected.clear(); render(); };
  $('importFiles').onclick = () => void api.addFiles().then(result => { if (result) { songs = result; render(); } }).catch(error => toast(error.message));
  $('importFolder').onclick = () => void api.addFolder().then(result => { if (result) { songs = result; render(); } }).catch(error => toast(error.message));
  $('pageActions').onclick = event => {
    const button = event.target.closest('[data-action]');
    if (button) void handleAction(button);
  };
  $('content').onclick = event => {
    const button = event.target.closest('[data-action]');
    if (button) { void handleAction(button); return; }
    const element = event.target.closest('[data-key]');
    if (!element) return;
    const item = displayed.get(element.dataset.key);
    if (!item) return;
    if (event.ctrlKey || event.metaKey || event.shiftKey || selected.size) { toggleSelection(item); return; }
    void openItem(item);
  };
  $('content').onkeydown = event => {
    if (event.key !== 'Enter' || event.target.tagName !== 'ARTICLE') return;
    const item = displayed.get(event.target.dataset.key);
    if (item) void openItem(item);
  };
  $('content').oncontextmenu = event => {
    const element = event.target.closest('[data-key]');
    const item = element && displayed.get(element.dataset.key);
    if (!item) return;
    event.preventDefault();
    itemMenu(item);
  };
  $('content').onchange = async event => {
    if (event.target.dataset.action === 'extension-toggle') {
      try {
        providers = await api.enableProvider(event.target.dataset.id, event.target.checked);
        render(); if (event.target.checked && !homeSections.length) void loadHome();
      } catch (error) { toast(error.message); render(); }
    }
    if (event.target.dataset.setting) {
      state.settings[event.target.dataset.setting] = event.target.checked;
      persist(); updateAmbient();
    }
    if (event.target.id === 'providerSelect') {
      state.settings.provider = event.target.value;
      homeSections = []; searchResults = [];
      persist(); void loadHome();
    }
  };
  $('miniOpen').onclick = () => { if (current) $('fullPlayer').classList.remove('hidden'); };
  $('miniOpen').onkeydown = event => { if (event.key === 'Enter') $('miniOpen').click(); };
  $('closeFull').onclick = () => $('fullPlayer').classList.add('hidden');
  $('playButton').onclick = $('fullPlay').onclick = togglePlay;
  $('prevButton').onclick = $('fullPrev').onclick = previous;
  $('nextButton').onclick = $('fullNext').onclick = () => next();
  $('fullMore').onclick = () => { if (current) itemMenu(current); };
  $('fullFavorite').onclick = () => {
    if (!current) return;
    const key = keyOf(current);
    state.favorites = state.favorites || [];
    state.favorites = state.favorites.includes(key) ? state.favorites.filter(id => id !== key) : [...state.favorites, key];
    persist(); updatePlayer();
  };
  $('fullDownload').onclick = () => { if (current && !isDownloaded(current)) void downloadItem(current); };
  $('fullLyrics').onclick = showLyricsDialog;
  $('syncLyrics').onclick = synchronizeLyrics;
  $('nowButton').onclick = () => $('nowPanel').classList.toggle('hidden');
  $('closeNowPanel').onclick = () => $('nowPanel').classList.add('hidden');
  $('shuffleButton').onclick = $('fullShuffle').onclick = () => {
    state.settings.shuffle = !state.settings.shuffle; persist(); updatePlayer();
  };
  $('repeatButton').onclick = $('fullRepeat').onclick = () => {
    state.settings.repeat = ({ off: 'all', all: 'one', one: 'off' })[state.settings.repeat || 'off'];
    persist(); updatePlayer();
  };
  $('volumeBar').oninput = () => { audio.volume = Number($('volumeBar').value) / 100; };
  for (const id of ['seekBar', 'fullSeek']) {
    $(id).oninput = () => {
      if (Number.isFinite(audio.duration) && audio.duration > 0) audio.currentTime = audio.duration * Number($(id).value) / 1000;
    };
  }
  audio.ontimeupdate = updateProgress;
  audio.onloadedmetadata = updateProgress;
  audio.onplay = audio.onpause = updatePlayer;
  audio.onended = () => next(true);
  audio.onerror = () => { if (current) toast('La fuente de audio no respondió. Prueba otra canción o proveedor.'); updatePlayer(); };
  document.addEventListener('keydown', event => {
    if (event.key === 'Escape') {
      if ($('accountPairCode')) void api.accountCancel();
      if (!$('dialog').classList.contains('hidden')) $('dialog').classList.add('hidden');
      else if (!$('fullPlayer').classList.contains('hidden')) $('fullPlayer').classList.add('hidden');
      else if (detail) { detail = null; render(); }
    }
    if ((event.ctrlKey || event.metaKey) && event.key.toLowerCase() === 'f') {
      event.preventDefault(); setView('search'); $('searchInput')?.focus();
    }
    if (event.code === 'Space' && !['INPUT', 'TEXTAREA', 'SELECT', 'BUTTON'].includes(document.activeElement?.tagName)) {
      event.preventDefault(); togglePlay();
    }
  });
  api.on('library:changed', updated => { songs = updated; render(); });
  api.on('cloud:changed', updated => {
    state = { ...state, ...updated };
    render();
  });
  api.on('playback:remote', playback => { void applyRemotePlayback(playback); });
  api.on('downloads:changed', jobs => { state.downloads = jobs; if (view === 'downloads' && !detail) render(); });
  api.on('downloads:progress', updated => { progress = updated; if (view === 'downloads' && downloadTab === 'active') render(); });
  api.on('app:error', message => toast(message));
  if ('mediaSession' in navigator) {
    navigator.mediaSession.setActionHandler('play', () => void audio.play());
    navigator.mediaSession.setActionHandler('pause', () => audio.pause());
    navigator.mediaSession.setActionHandler('previoustrack', previous);
    navigator.mediaSession.setActionHandler('nexttrack', () => next());
    navigator.mediaSession.setActionHandler('seekto', event => { if (event.seekTime != null) audio.currentTime = event.seekTime; });
  }
}

async function init() {
  bind();
  $('content').innerHTML = '<div class="banner">Iniciando RMusic…</div>';
  try {
    const initial = await api.initial();
    accountStatus = initial.account;
    state = initial.state;
    songs = initial.songs;
    providers = initial.providers;
    state.playlists ||= [];
    state.favorites ||= [];
    state.history ||= [];
    state.playCounts ||= {};
    state.downloads ||= [];
    state.lyricOffsets ||= {};
    audio.volume = 0.8;
    render(); updatePlayer();
    void loadHome();
  } catch (error) {
    $('content').innerHTML = empty('No se pudo iniciar RMusic', error.message);
  }
}
void init();
