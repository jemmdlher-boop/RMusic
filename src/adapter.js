// Spotify IDs remain authoritative across requests and isolated runtimes.
var extension = (function () {
  var ID = 'rmusic-spotify-youtube';
  function stamp(value) {
    if (!value || typeof value !== 'object') return value;
    if (Array.isArray(value)) return value.map(stamp);
    var result = {};
    Object.keys(value).forEach(function(k) { result[k] = stamp(value[k]); });
    if (result.id || result.provider_id) result.provider_id = ID;
    if (result.id && (result.item_type === 'track' || result.type === 'track' || result.duration_ms)) result.spotify_id = result.id;
    return result;
  }
  function metadata(method) { return function() { return stamp(__spotify[method].apply(__spotify, arguments)); }; }
  function normalized(v) { return String(v || '').toLowerCase().replace(/[^a-z0-9\u00c0-\u024f]+/g, ' ').trim(); }
  function overlap(a,b) {
    var words = normalized(a).split(' ').filter(Boolean), target = ' ' + normalized(b) + ' ';
    return words.length ? words.filter(function(w) { return target.indexOf(' ' + w + ' ') >= 0; }).length / words.length : 0;
  }
  function matches(track, rows) {
    return (rows || []).filter(function(r) {
      return /^[A-Za-z0-9_-]{11}$/.test(r.id || '') && overlap(track.name,r.name || r.title) >= 0.7 && overlap(track.artists,r.artists || r.artist) >= 0.5 &&
        (!r.duration_ms || !track.duration_ms || Math.abs(r.duration_ms-track.duration_ms) < Math.max(15000,track.duration_ms*0.08));
    }).sort(function(a,b) {
      function score(r) { return overlap(track.name,r.name || r.title)*3 + overlap(track.artists,r.artists || r.artist) - Math.min(1,Math.abs((r.duration_ms || track.duration_ms || 0)-(track.duration_ms || 0))/15000); }
      return score(b)-score(a);
    }).slice(0,3);
  }
  function download(id, quality, output, progress) {
    try {
      if (!/^[A-Za-z0-9]{22}$/.test(id || '')) throw new Error('invalid_spotify_id');
      var track = __spotify.getTrack(id);
      if (!track || !track.name || !track.artists) throw new Error('spotify_metadata_unavailable');
      var rows = matches(track,__youtube.search(track.artists+' '+track.name)), last;
      if (!rows.length) return {success:false,error_type:'not_found',error_message:'No hay coincidencia fiable en YouTube Music'};
      for (var i=0;i<rows.length;i++) {
        try { last = __youtube.directDownload(rows[i].id,output,track.cover_url || ''); } catch(e) { last={success:false,error_message:String(e.message || e)}; }
        if (last && last.success) {
          last.title=track.name; last.artist=track.artists; last.album=track.album_name;
          last.isrc=track.isrc; last.cover_url=track.cover_url; last.duration_ms=track.duration_ms;
          return last;
        }
      }
      return last || {success:false,error_type:'direct_audio_unavailable',error_message:'YouTube no entregó audio directo'};
    } catch(e) { return {success:false,error_type:'provider_error',error_message:String(e.message || e)}; }
  }
  return {
    initialize:function(s) { __spotify.initialize({}); __youtube.provider.initialize({poTokenMode:s && s.manualGvsPoToken?'manual':'off',manualGvsPoToken:s && s.manualGvsPoToken || '',logLevel:s && s.logLevel || 'warn'}); return true; },
    cleanup:function() { __spotify.cleanup(); __youtube.provider.cleanup(); },
    customSearch:metadata('customSearch'),searchTracks:metadata('searchTracks'),getTrack:metadata('getTrack'),getAlbum:metadata('getAlbum'),getArtist:metadata('getArtist'),getPlaylist:metadata('getPlaylist'),getHomeFeed:metadata('getHomeFeed'),getBrowseCategories:metadata('getBrowseCategories'),handleUrl:metadata('handleUrl'),enrichTrack:metadata('enrichTrack'),
    checkAvailability:function(isrc,title,artist,options) { var id=options && options.spotify_id; return /^[A-Za-z0-9]{22}$/.test(id || '')?{available:true,track_id:id}:{available:false,reason:'spotify_id_required'}; },
    download:download
  };
})();
registerExtension(extension);
