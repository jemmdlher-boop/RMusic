const {test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const source = fs.readFileSync(require('node:path').join(__dirname, '../extension/index.js'), 'utf8');
const id = '1234567890123456789012';
function runtime(player) {
  const calls = [];
  const song = {id, name:'Example Song', artists:[{name:'Example Artist'}], duration_ms:180000, album:{name:'Album', images:[]}};
  const ctx = {http:{get(url) {calls.push(url); return {statusCode:200, body:JSON.stringify(url.includes('/search?') ? {tracks:{items:[song]}} : song)};}, post(url) {calls.push(url); return {statusCode:200, body:JSON.stringify(url.endsWith('/search') ? {contents:[{musicResponsiveListItemRenderer:{playlistItemData:{videoId:'abcdefghijk'}, flexColumns:[{musicResponsiveListItemFlexColumnRenderer:{text:{runs:[{text:'Example Song'}]}}},{musicResponsiveListItemFlexColumnRenderer:{text:{runs:[{text:'Example Artist'}]}}}]}}]} : player)};}}, file:{download(url) {calls.push(url); return {success:true};}}};
  vm.createContext(ctx); vm.runInContext(source, ctx); ctx.extension.initialize({spotifyAccessToken:'test-token'});
  return {e:ctx.extension, calls};
}
test('catalog preserves Spotify identity and downloads matched direct audio', () => {
  const {e,calls} = runtime({playabilityStatus:{status:'OK'}, streamingData:{adaptiveFormats:[{mimeType:'audio/mp4', url:'https://r1.googlevideo.com/videoplayback?expire=123'}]}});
  assert.equal(e.customSearch('example', {})[0].spotify_id, id);
  const result = e.download(id, 'best', 'test.m4a');
  assert.equal(result.success,true); assert.equal(result.title,'Example Song');
  assert.ok(calls.some(u=>u.includes('googlevideo.com')));
  assert.ok(calls.every(u=>/^https:\/\/(api\.spotify\.com|music\.youtube\.com|r1\.googlevideo\.com)\//.test(u)));
});
test('verification is surfaced without attempting a transfer', () => {
  const {e,calls} = runtime({playabilityStatus:{status:'LOGIN_REQUIRED', reason:'Sign in'}});
  assert.match(e.download(id,'best','test').error_message,/verification_required/);
  assert.ok(!calls.some(u=>u.includes('googlevideo.com')));
});
test('ciphered or throttled formats are never returned as playable', () => {
  const {e} = runtime({playabilityStatus:{status:'OK'}, streamingData:{adaptiveFormats:[{mimeType:'audio/mp4',url:'https://r1.googlevideo.com/videoplayback?n=encrypted'},{mimeType:'audio/mp4',signatureCipher:'s=encrypted'}]}});
  assert.match(e.download(id,'best','test').error_message,/direct_audio_unavailable/);
});
test('missing credentials and malformed IDs produce actionable errors', () => {
  const {e} = runtime({}); e.initialize({});
  assert.throws(()=>e.customSearch('song',{}),/spotify_configuration_required/);
  assert.throws(()=>e.getTrack('../private'),/invalid_spotify_id/);
});
test('registers with the native extension loader', () => {
  let registered;
  const ctx={registerExtension(value){registered=value;}};
  vm.createContext(ctx); vm.runInContext(source,ctx);
  assert.equal(typeof registered.customSearch,'function');
  assert.equal(typeof registered.download,'function');
});
