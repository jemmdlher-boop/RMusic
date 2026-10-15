/* RMusic independent provider. No converter/proxy services are contacted. */
var extension = (function () {
  'use strict';
  var ID = 'rmusic-spotify-youtube';
  var settings = {}, token = '', expires = 0;
  function initialize(value) { settings = value || {}; token = ''; expires = 0; return true; }
  function json(response) {
    if (!response || response.error) throw new Error('provider_unavailable: conexión al proveedor');
    if (response.statusCode === 401) throw new Error('provider_auth_required: configura Spotify');
    if (response.statusCode === 429) throw new Error('provider_rate_limited');
    if (response.statusCode < 200 || response.statusCode >= 300) throw new Error('provider_http_' + response.statusCode);
    return JSON.parse(response.body);
  }
  function accessToken() {
    if (settings.spotifyAccessToken) return String(settings.spotifyAccessToken);
    if (token && Date.now() < expires) return token;
    if (!settings.spotifyClientId || !settings.spotifyClientSecret) throw new Error('spotify_configuration_required: configura Client ID y Client Secret');
    var result = json(http.post('https://accounts.spotify.com/api/token',
      'grant_type=client_credentials&client_id=' + encodeURIComponent(settings.spotifyClientId) + '&client_secret=' + encodeURIComponent(settings.spotifyClientSecret),
      {'Content-Type': 'application/x-www-form-urlencoded'}));
    if (!result.access_token) throw new Error('provider_auth_required: Spotify');
    token = result.access_token; expires = Date.now() + Math.max(0, Number(result.expires_in) - 60) * 1000;
    return token;
  }
  function spotify(path, retried) {
    var response = http.get('https://api.spotify.com/v1/' + path, {Authorization: 'Bearer ' + accessToken()});
    if (response.statusCode === 401 && !retried && !settings.spotifyAccessToken) { token = ''; return spotify(path, true); }
    return json(response);
  }
  function validID(value) {
    value = String(value || '');
    if (!/^[A-Za-z0-9]{22}$/.test(value)) throw new Error('invalid_spotify_id');
    return value;
  }
  function track(item, album) {
    album = item.album || album || {};
    return {id: item.id, spotify_id: item.id, name: item.name,
      artists: (item.artists || []).map(function (a) { return a.name; }).join(', '),
      album_name: album.name || '', album_id: album.id || '',
      cover_url: (album.images || [])[0] ? album.images[0].url : '',
      duration_ms: Number(item.duration_ms || 0), isrc: (item.external_ids || {}).isrc || '',
      explicit: !!item.explicit, track_number: item.track_number, disc_number: item.disc_number,
      release_date: album.release_date || '', provider_id: ID, item_type: 'track'};
  }
  function getTrack(id) { return track(spotify('tracks/' + validID(id))); }
  function customSearch(query, options) {
    if (!String(query || '').trim()) return [];
    var limit = Math.min(10, Math.max(1, Number((options || {}).limit) || 10));
    var data = spotify('search?type=track&limit=' + limit + '&market=' + encodeURIComponent(settings.market || 'MX') + '&q=' + encodeURIComponent(query));
    return ((data.tracks || {}).items || []).filter(Boolean).map(function (t) { return track(t); });
  }
  function searchTracks(query, limit) { var rows = customSearch(query, {limit: limit}); return {tracks: rows, total: rows.length}; }
  function pages(page, album) {
    var rows = [], count = 0;
    while (page) {
      if (++count > 50) throw new Error('collection_too_large');
      rows = rows.concat((page.items || []).map(function (v) { return v.track || v.item || v; }).filter(function (v) { return v && v.id && v.type !== 'episode'; }).map(function (v) { return track(v, album); }));
      if (!page.next) break;
      if (page.next.indexOf('https://api.spotify.com/v1/') !== 0) throw new Error('invalid_pagination_url');
      page = spotify(page.next.slice('https://api.spotify.com/v1/'.length));
    }
    return rows;
  }
  function getAlbum(id) {
    var a = spotify('albums/' + validID(id));
    return {id: a.id, name: a.name, artists: (a.artists || []).map(function(v) { return v.name; }).join(', '), cover_url: (a.images[0] || {}).url || '', total_tracks: a.total_tracks, tracks: pages(a.tracks, a), provider_id: ID};
  }
  function getPlaylist(id) {
    var p = spotify('playlists/' + validID(id));
    return {id: p.id, name: p.name, cover_url: ((p.images || [])[0] || {}).url || '', tracks: pages(p.tracks || p.items), provider_id: ID};
  }
  function text(value) { return value && (value.simpleText || (value.runs || []).map(function(r) { return r.text; }).join('')) || ''; }
  function normalize(s) { return String(s || '').toLowerCase().replace(/[^a-z0-9\u00c0-\u024f]+/g, ' ').trim(); }
  function overlap(a, b) {
    var words = normalize(a).split(' ').filter(Boolean), target = ' ' + normalize(b) + ' ';
    return words.length ? words.filter(function(w) { return target.indexOf(' ' + w + ' ') >= 0; }).length / words.length : 0;
  }
  function context() { return {client: {clientName: 'WEB_REMIX', clientVersion: '1.20261014.03.00', hl: 'es', gl: settings.market || 'MX'}}; }
  function youtube(method, body) {
    body.context = context();
    return json(http.post('https://music.youtube.com/youtubei/v1/' + method, JSON.stringify(body), {'Content-Type': 'application/json', Origin: 'https://music.youtube.com'}));
  }
  function candidates(metadata) {
    var result = youtube('search', {query: metadata.name + ' ' + metadata.artists, params: 'EgWKAQIIAWoKEAkQBRAKEAMQBA%3D%3D'}), rows = [], seen = {};
    function walk(node) {
      if (!node || typeof node !== 'object') return;
      var row = node.musicResponsiveListItemRenderer;
      if (row) {
        var columns = (row.flexColumns || []).map(function(c) { return text((c.musicResponsiveListItemFlexColumnRenderer || {}).text); });
        var video = ((row.playlistItemData || {}).videoId) || (((row.overlay || {}).musicItemThumbnailOverlayRenderer || {}).content || {}).videoId;
        var duration = 0;
        function findID(n) { if (!n || typeof n !== 'object') return; if (n.watchEndpoint && n.watchEndpoint.videoId) video = video || n.watchEndpoint.videoId; Object.keys(n).forEach(function(k) { if (typeof n[k] === 'object') findID(n[k]); }); }
        findID(row);
        (row.fixedColumns || []).forEach(function(c) { var parts = text((c.musicResponsiveListItemFixedColumnRenderer || {}).text).split(':'); if (parts.length >= 2) duration = parts.reduce(function(a,b) { return a * 60 + Number(b); }, 0) * 1000; });
        var titleScore = overlap(metadata.name, columns[0]), artistScore = overlap(metadata.artists, columns.slice(1).join(' '));
        if (video && /^[\w-]{11}$/.test(video) && !seen[video] && titleScore >= 0.7 && artistScore >= 0.5 && (!duration || !metadata.duration_ms || Math.abs(duration - metadata.duration_ms) < Math.max(15000, metadata.duration_ms * 0.08))) {
          seen[video] = true; rows.push({id: video, score: titleScore * 3 + artistScore + (duration ? 1 : 0)});
        }
      }
      Object.keys(node).forEach(function(k) { if (typeof node[k] === 'object') walk(node[k]); });
    }
    walk(result);
    return rows.sort(function(a,b) { return b.score - a.score; }).slice(0, 3);
  }
  function directFormats(player) {
    var status = player.playabilityStatus || {};
    if (status.status !== 'OK') throw new Error('verification_required: YouTube ' + (status.reason || status.status || 'sin acceso'));
    return ((player.streamingData || {}).adaptiveFormats || []).filter(function(f) {
      return /^audio\//.test(f.mimeType || '') && /^https:\/\/[^/]+\.googlevideo\.com\//.test(f.url || '') && !/[?&]n=/.test(f.url) && !f.signatureCipher && !f.cipher;
    }).sort(function(a,b) { return Number(/^audio\/mp4/.test(b.mimeType)) - Number(/^audio\/mp4/.test(a.mimeType)) || (b.bitrate || 0) - (a.bitrate || 0); });
  }
  function download(id, quality, outputPath) {
    try {
      var metadata = getTrack(id), matches = candidates(metadata), last = 'audio_match_not_found';
      for (var i = 0; i < matches.length; i++) {
        var formats;
        try { formats = directFormats(youtube('player', {videoId: matches[i].id})); } catch (e) { last = e.message; continue; }
        for (var j = 0; j < formats.length; j++) {
          var f = formats[j], transfer = file.download(f.url, outputPath, {headers: {}, chunked: true, chunkSize: 1048576});
          if (transfer && transfer.success) return {success: true, file_path: outputPath, actual_extension: /^audio\/mp4/.test(f.mimeType) ? 'm4a' : 'webm', title: metadata.name, artist: metadata.artists, duration_ms: metadata.duration_ms};
          last = 'audio_transfer_failed';
        }
        if (!formats.length) last = 'direct_audio_unavailable: YouTube requiere resolución de firma o sesión';
      }
      return {success: false, error_message: last};
    } catch (e) { return {success: false, error_message: e.message}; }
  }
  function checkAvailability(isrc, title, artist, options) {
    var id = options && (options.spotifyId || options.spotify_id);
    if (!id) return {available: false, reason: 'Se requiere spotify_id para conservar la identidad del catálogo'};
    return {available: true, track_id: validID(id)};
  }
  function getHomeFeed() { return {sections: [{id: 'spotify', title: 'Descubre música', items: customSearch('year:' + new Date().getFullYear(), {limit: 10})}]}; }
  return {initialize: initialize, searchTracks: searchTracks, customSearch: customSearch, getTrack: getTrack, getAlbum: getAlbum, getPlaylist: getPlaylist, getHomeFeed: getHomeFeed, checkAvailability: checkAvailability, download: download};
})();
if (typeof registerExtension === 'function') registerExtension(extension);
