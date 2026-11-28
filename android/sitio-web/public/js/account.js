import { api, el, $, formatBytes, formatDate, setMessage, startDownload, me, toast, starsNode } from './app.js';

const session = await me();
if (!session.user) location.replace('/entrar.html?volver=/cuenta.html');
else {
  $('#hello').textContent = `Hola, ${session.user.name}`;
  const devices = $('#devices');
  devices.replaceChildren(...(session.devices.length ? session.devices.map((d) => el('li', {}, `${d.device || 'Android'} · último uso ${formatDate(new Date(d.lastUsed).toISOString())}`))
    : [el('li', {}, 'Ninguno todavía.')]));
  if (session.review) {
    const status = { visible: 'publicada', pending: 'esperando aprobación', hidden: 'oculta por moderación' }[session.review.status];
    $('#my-review').replaceChildren(starsNode(session.review.rating), ` ${session.review.title || ''} (${status})`);
  }
  api('/api/public/summary').then(({ release }) => {
    $('#dl-info').textContent = release
      ? `RMusic ${release.versionName} · ${formatBytes(release.sizeBytes)} · publicada el ${formatDate(release.publishedAt)}`
      : 'Todavía no hay ninguna versión publicada.';
    $('#download').disabled = !release;
  });
}

$('#download').addEventListener('click', (event) => startDownload(event.currentTarget));

$('#revoke').addEventListener('click', async () => {
  if (!confirm('¿Cerrar la sesión de la app en todos tus teléfonos? Tendrás que volver a entrar desde la app para actualizar.')) return;
  try { await api('/api/me/devices/revoke', { method: 'POST' }); $('#devices').replaceChildren(el('li', {}, 'Ninguno.')); toast('Sesiones cerradas.'); }
  catch (error) { toast(error.message); }
});

$('#password-form').addEventListener('submit', async (event) => {
  event.preventDefault();
  const msg = $('#pass-msg');
  try {
    await api('/api/me/password', { method: 'POST', body: { current: $('#current').value, password: $('#new').value } });
    event.target.reset();
    setMessage(msg, 'Contraseña cambiada. Se cerraron tus otras sesiones.', 'ok');
  } catch (error) { setMessage(msg, error.message); }
});
