const test = require('node:test');
const assert = require('node:assert/strict');
const { CloudSync } = require('../src/cloud-sync');

test('first upload preserves local edits and other devices state', async () => {
  const store = { data: { playlists: [], favorites: ['local'], history: [], playCounts: {} },
    flush() { assert.fail('Upload must not replace the local library'); } };
  const client = new CloudSync(store);
  client.request = async (method, body) => {
    if (method !== 'PUT') return { revision: 7, state: { pc: { favorites: ['old'] }, rokuFavorites: ['roku'] } };
    assert.equal(body.revision, 7);
    assert.deepEqual(body.state.pc.favorites, ['local']);
    assert.deepEqual(body.state.rokuFavorites, ['roku']);
    return { revision: 8, state: body.state };
  };
  assert.equal(await client.push(), true);
  assert.deepEqual(store.data.favorites, ['local']);
});
