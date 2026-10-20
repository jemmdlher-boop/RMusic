const test = require('node:test');
const assert = require('node:assert/strict');
const { AccountSync } = require('../src/account-sync');
function setup(playlists = []) {
  const store = { data: { playlists, settings: { syncDeviceId: 'device-one' } }, flush() {} };
  let session = { token: 'private', expiresAt: Date.now() + 100000, profile: { accountKey: 'alice' } };
  const vault = { get: () => session, set: value => { session = value; }, clear: () => { session = null; } };
  return { store, client: new AccountSync(store, vault, () => [{ id: 'local', file: 'C:\\private.mp3', title: 'Song', artist: 'Artist', durationMs: 1000 }]) };
}
test('uploads portable metadata, imports another device and preserves local file matching', async () => {
  const { store, client } = setup([{ id: 'mine', name: 'Local', songIds: ['local'] }]);
  client.request = async (action, method, body) => {
    const outgoing = body.changes[0];
    assert.equal(outgoing.tracks[0].file, undefined);
    assert.equal(outgoing.tracks[0].id, '');
    return { state: { playlists: [{ ...outgoing, version: 1 }, { id: 'from-android', name: 'Android', version: 1, tracks: [{ title: 'Song', artist: 'Artist' }] }] } };
  };
  await client.sync();
  assert.equal(store.data.playlists.length, 2);
  assert.deepEqual(store.data.playlists[1].songIds, ['local']);
});
test('failed sync and edits during network waits preserve local playlists', async () => {
  const { store, client } = setup([{ id: 'mine', name: 'Original', songIds: [] }]);
  client.request = async () => { store.data.playlists[0].name = 'Edited while loading'; return { state: { playlists: [] } }; };
  assert.equal(await client.sync(), false);
  assert.equal(store.data.playlists[0].name, 'Edited while loading');
  client.request = async () => { throw new Error('offline'); };
  await assert.rejects(client.sync(), /offline/);
  assert.equal(store.data.playlists[0].name, 'Edited while loading');
});
test('does not upload playlists owned by another signed-in account', async () => {
  const { store, client } = setup([{ id: 'foreign', accountOwner: 'bob', cloudId: 'bobs-list', name: 'Private Bob', songIds: [] }]);
  client.request = async (_, method, body) => { assert.equal(method, 'GET'); assert.equal(body, undefined); return { state: { playlists: [] } }; };
  await client.sync();
  assert.equal(store.data.playlists[0].name, 'Private Bob');
});
