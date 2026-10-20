const fs = require('node:fs');

async function main() {
  const pages = await (await fetch('http://127.0.0.1:9225/json')).json();
  const page = pages.find(item => item.type === 'page' && item.title === 'RMusic');
  if (!page) throw new Error('No se encontró la ventana de RMusic.');
  const socket = new WebSocket(page.webSocketDebuggerUrl);
  await new Promise((resolve, reject) => { socket.onopen = resolve; socket.onerror = reject; });
  let id = 0;
  const pending = new Map();
  const requests = [];
  socket.onmessage = event => {
    const message = JSON.parse(event.data);
    if (message.id && pending.has(message.id)) {
      pending.get(message.id)(message);
      pending.delete(message.id);
    } else if (message.method === 'Runtime.exceptionThrown') {
      process.stderr.write(`Renderer exception: ${message.params.exceptionDetails.text}\n`);
    } else if (message.method === 'Network.requestWillBeSent' && message.params.request.url.includes('/audio/')) {
      requests.push({ url: message.params.request.url, headers: message.params.request.headers });
    } else if (message.method === 'Network.responseReceived' && message.params.response.url.includes('/audio/')) {
      requests.push({ status: message.params.response.status, headers: message.params.response.headers });
    }
  };
  function send(method, params = {}) {
    const current = ++id;
    const response = new Promise(resolve => pending.set(current, resolve));
    socket.send(JSON.stringify({ id: current, method, params }));
    return response;
  }
  await send('Runtime.enable');
  await send('Network.enable');
  const result = await send('Runtime.evaluate', { expression: `({
    title: document.title,
    page: document.getElementById('pageTitle')?.textContent,
    body: document.getElementById('content')?.innerText.slice(0, 500),
    providers: providers.length,
    providerNames: providers.map(p => p.display_name),
    songs: songs.length,
    homeSections: homeSections.length,
    backendReady: !!state.settings
  })`, returnByValue: true, awaitPromise: true });
  console.log(JSON.stringify(result.result.result.value, null, 2));
  if (process.argv.includes('--status')) {
    const status = await send('Runtime.evaluate', { expression: `({title: current && titleOf(current), position: audio.currentTime, duration: audio.duration, seeking: audio.seeking, paused: audio.paused, readyState: audio.readyState, error: audio.error?.message || ''})`, returnByValue: true });
    console.log('Status:', JSON.stringify(status.result.result.value));
  }
  if (process.argv.includes('--inspect')) {
    const sample = await send('Runtime.evaluate', { expression: `homeSections.flatMap(s => s.items).find(i => typeOf(i) === 'track')`, returnByValue: true });
    console.log('Sample track:', JSON.stringify(sample.result.result.value, null, 2));
  }
  if (process.argv.includes('--local')) {
    const local = await send('Runtime.evaluate', { expression: `play(songs[0], songs.slice(0, 3)).then(() => new Promise(resolve => setTimeout(() => resolve({title: titleOf(current), currentTime: audio.currentTime, paused: audio.paused, error: audio.error?.message || ''}), 3000)))`, returnByValue: true, awaitPromise: true });
    console.log('Local playback:', JSON.stringify(local.result.result.value));
  }
  if (process.argv.includes('--search')) {
    const search = await send('Runtime.evaluate', { expression: `searchQuery = 'Daft Punk'; setView('search'); runSearch().then(() => ({page: document.getElementById('pageTitle').textContent, results: searchResults.length, first: searchResults[0]?.name}))`, returnByValue: true, awaitPromise: true });
    console.log('Online search:', JSON.stringify(search.result.result.value));
  }
  if (process.argv.includes('--focus')) {
    const focus = await send('Runtime.evaluate', { expression: `(async () => {
      setView('search');
      const input = document.getElementById('searchInput');
      input.focus();
      input.value = 'Prueba de foco';
      input.setSelectionRange(6, 6);
      input.dispatchEvent(new Event('input', { bubbles: true }));
      await new Promise(resolve => setTimeout(resolve, 850));
      const updated = document.getElementById('searchInput');
      return { focused: document.activeElement === updated, value: updated.value,
        cursor: updated.selectionStart };
    })()`, returnByValue: true, awaitPromise: true });
    const status = focus.result.result.value;
    console.log('Search focus:', JSON.stringify(status));
    if (!status.focused || status.value !== 'Prueba de foco' || status.cursor !== 6) {
      throw new Error('El buscador perdió el foco, el texto o la posición del cursor.');
    }
  }
  if (process.argv.includes('--play')) {
    const target = process.argv[process.argv.indexOf('--target') + 1];
    const selection = process.argv.includes('--target')
      ? `(async () => { setView('search'); searchQuery = ${JSON.stringify(target)}; await runSearch(); const item = searchResults.find(i => typeOf(i) === 'track'); if (!item) throw new Error('No se encontró la canción solicitada'); await play(item, [item]); })()`
      : `play(homeSections.flatMap(s => s.items).find(i => typeOf(i) === 'track'), homeSections.flatMap(s => s.items).filter(i => typeOf(i) === 'track').slice(0, 3))`;
    const playback = await send('Runtime.evaluate', { expression: `${selection}.then(() => ({
      title: current && titleOf(current), source: audio.currentSrc, state: audio.readyState,
      error: audio.error?.message || '', duration: audio.duration
    }))`, returnByValue: true, awaitPromise: true });
    console.log('Playback:', JSON.stringify(playback.result.result.value));
    await new Promise(resolve => setTimeout(resolve, 5000));
    const progress = await send('Runtime.evaluate', { expression: `({currentTime: audio.currentTime, paused: audio.paused, error: audio.error?.message || '', duration: audio.duration})`, returnByValue: true });
    console.log('After 5s:', JSON.stringify(progress.result.result.value));
    if (process.argv.includes('--seek')) {
      const seek = await send('Runtime.evaluate', { expression: `audio.currentTime = 65; new Promise(resolve => setTimeout(() => resolve({currentTime: audio.currentTime, seeking: audio.seeking, paused: audio.paused, readyState: audio.readyState, networkState: audio.networkState, buffered: [...Array(audio.buffered.length).keys()].map(i => [audio.buffered.start(i), audio.buffered.end(i)]), seekable: [...Array(audio.seekable.length).keys()].map(i => [audio.seekable.start(i), audio.seekable.end(i)]), error: audio.error?.message || ''}), 12000))`, returnByValue: true, awaitPromise: true });
      console.log('After 65s seek:', JSON.stringify(seek.result.result.value));
      console.log('Audio HTTP requests:', JSON.stringify(requests, null, 2));
    }
  }
  const screenshot = await send('Page.captureScreenshot', { format: 'png' });
  fs.writeFileSync('work/smoke/ui.png', Buffer.from(screenshot.result.data, 'base64'));
  socket.close();
}
main().catch(error => { console.error(error); process.exitCode = 1; });
