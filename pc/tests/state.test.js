const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const crypto = require('node:crypto');
const { StateStore } = require('../src/state');

test('conserva biblioteca y playlists de la versión anterior de PC', () => {
  const root = fs.mkdtempSync(path.join(os.tmpdir(), 'rmusic-migrate-'));
  try {
    const oldDir = path.join(root, 'rmusic-desktop');
    const newDir = path.join(root, 'rmusic-pc');
    fs.mkdirSync(oldDir);
    fs.mkdirSync(newDir);
    const file = path.join(root, 'song.mp3');
    fs.writeFileSync(file, 'audio');
    const oldId = Buffer.from(file).toString('base64').replace(/=+$/, '');
    fs.writeFileSync(path.join(oldDir, 'library.json'), JSON.stringify({
      paths: [file], favorites: [oldId], playlists: [{ id: 7, name: 'Favoritas', songs: [oldId] }],
      counts: { [oldId]: 3 }, recent: { [oldId]: 100 }
    }));
    const store = new StateStore(newDir);
    const id = `local:${crypto.createHash('sha256').update(file.toLowerCase()).digest('hex')}`;
    assert.deepEqual(store.data.files, [file]);
    assert.deepEqual(store.data.playlists[0].songIds, [id]);
    assert.deepEqual(store.data.favorites, [id]);
    assert.equal(store.data.playCounts[id], 3);
    store.flush();
    assert.equal(new StateStore(newDir).data.playlists.length, 1);
  } finally {
    if (path.resolve(root).startsWith(path.resolve(os.tmpdir()) + path.sep) && path.basename(root).startsWith('rmusic-migrate-')) {
      fs.rmSync(root, { recursive: true, force: true });
    }
  }
});
