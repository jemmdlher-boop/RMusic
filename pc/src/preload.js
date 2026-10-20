const { contextBridge, ipcRenderer } = require('electron');
const call = (channel, ...args) => ipcRenderer.invoke(channel, ...args);
contextBridge.exposeInMainWorld('rmusic', {
  initial: () => call('app:initial'),
  accountPair: () => call('account:pair'),
  accountCancel: () => call('account:cancel'),
  accountPoll: () => call('account:poll'),
  accountLogout: () => call('account:logout'),
  accountSync: () => call('account:sync'),
  addFiles: () => call('library:files'),
  addFolder: () => call('library:folder'),
  refreshLibrary: () => call('library:refresh'),
  deleteLocal: file => call('library:delete', file),
  saveState: data => call('state:save', data),
  providers: () => call('catalog:providers'),
  search: (provider, query, category) => call('catalog:search', provider, query, category),
  home: provider => call('catalog:home', provider),
  metadata: (provider, kind, id) => call('catalog:metadata', provider, kind, id),
  enableProvider: (id, enabled) => call('catalog:enable', id, enabled),
  installProvider: () => call('catalog:install'),
  removeProvider: id => call('catalog:remove', id),
  providerSettings: id => call('catalog:settings', id),
  setProviderSettings: (id, settings) => call('catalog:set-settings', id, settings),
  invokeProviderAction: (id, name) => call('catalog:invoke-action', id, name),
  authRequests: () => call('catalog:auth-requests'),
  prepareStream: item => call('stream:prepare', item),
  publishPlayback: playback => call('playback:publish', playback),
  lyrics: item => call('lyrics:get', item),
  download: (item, provider, quality) => call('downloads:add', item, provider, quality),
  cancelDownload: id => call('downloads:cancel', id),
  retryDownload: id => call('downloads:retry', id),
  removeDownload: id => call('downloads:remove', id),
  chooseDownloadFolder: () => call('downloads:folder'),
  openExternal: url => call('external:open', url),
  on: (channel, callback) => {
    if (!['app:error', 'library:changed', 'downloads:changed', 'downloads:progress', 'cloud:changed', 'playback:remote'].includes(channel)) return () => {};
    const listener = (_, payload) => callback(payload);
    ipcRenderer.on(channel, listener);
    return () => ipcRenderer.removeListener(channel, listener);
  }
});
