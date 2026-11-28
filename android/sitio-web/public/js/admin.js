import { api, el, $, formatBytes, formatDate, starsNode, setMessage, me, toast } from './app.js';

const session = await me();
if (!session.user) location.replace('/entrar.html?volver=/admin.html');
else if (session.user.role !== 'admin') location.replace('/cuenta.html');

// ---------- pestañas accesibles (flechas izquierda/derecha) ----------
const tabs = [...document.querySelectorAll('[role="tab"]')];
function selectTab(tab) {
  for (const t of tabs) {
    const selected = t === tab;
    t.setAttribute('aria-selected', String(selected));
    t.tabIndex = selected ? 0 : -1;
    $(`#${t.getAttribute('aria-controls')}`).hidden = !selected;
  }
  tab.focus();
}
tabs.forEach((tab, i) => {
  tab.addEventListener('click', () => selectTab(tab));
  tab.addEventListener('keydown', (e) => {
    if (e.key === 'ArrowRight') selectTab(tabs[(i + 1) % tabs.length]);
    if (e.key === 'ArrowLeft') selectTab(tabs[(i - 1 + tabs.length) % tabs.length]);
  });
});

let data;
async function refresh() {
  data = await api('/api/admin/overview');
  $('#limit').textContent = `máx. ${data.limits.maxApkMb} MB`;
  $('#pkg').textContent = data.limits.expectedPackage;
  if (data.signer) $('#signer').textContent = data.signer;
  renderReleases();
  renderReviews();
  renderUsers();
  renderInvites();
}

async function act(promise, done) {
  try { await promise; if (done) toast(done); await refresh(); } catch (error) { toast(error.message); }
}

// ---------- versiones ----------
function renderReleases() {
  const box = $('#releases');
  if (!data.releases.length) { box.replaceChildren(el('p', { class: 'muted' }, 'Aún no hay versiones. Sube la primera APK de publicación.')); return; }
  box.replaceChildren(...data.releases.map((r) => {
    const notes = el('textarea', { class: 'input', id: `notes-${r.id}`, maxlength: '4000' });
    notes.value = r.notes;
    return el('article', { class: 'card row' },
      el('div', { class: 'row-head' }, el('h3', {}, `RMusic ${r.versionName}`), el('span', { class: 'badge dim' }, `código ${r.versionCode}`),
        r.published ? el('span', { class: 'badge' }, 'Publicada') : el('span', { class: 'badge coral' }, 'Borrador'),
        el('span', { class: 'muted' }, `${formatBytes(r.sizeBytes)} · subida ${formatDate(r.createdAt)} · ${r.downloads} descargas`)),
      el('p', { class: 'mono' }, `SHA-256 ${r.sha256}`),
      el('div', { class: 'field' }, el('label', { for: `notes-${r.id}` }, 'Notas de la versión (se muestran en el sitio y en la app)'), notes),
      el('div', { class: 'row-actions' },
        el('button', { class: 'btn small', type: 'button', onclick: () => act(api(`/api/admin/releases/${r.id}`, { method: 'PATCH', body: { notes: notes.value } }), 'Notas guardadas.') }, 'Guardar notas'),
        r.published
          ? el('button', { class: 'btn small', type: 'button', onclick: () => act(api(`/api/admin/releases/${r.id}`, { method: 'PATCH', body: { published: false } }), 'Versión retirada.') }, 'Retirar')
          : el('button', { class: 'btn primary small', type: 'button', onclick: () => {
            if (confirm(`¿Publicar RMusic ${r.versionName}? Las apps instaladas mostrarán el aviso de actualización.`))
              act(api(`/api/admin/releases/${r.id}`, { method: 'PATCH', body: { published: true, notes: notes.value } }), 'Versión publicada.');
          } }, 'Publicar'),
        el('button', { class: 'btn danger small', type: 'button', onclick: () => {
          if (confirm(`¿Eliminar RMusic ${r.versionName} y su APK del servidor? No se puede deshacer.`))
            act(api(`/api/admin/releases/${r.id}`, { method: 'DELETE' }), 'Versión eliminada.');
        } }, 'Eliminar')));
  }));
}

function upload(file) {
  const msg = $('#upload-msg');
  setMessage(msg, '');
  if (!/\.apk$/i.test(file.name)) return setMessage(msg, 'Elige un archivo .apk.');
  if (file.size > data.limits.maxApkMb * 1048576) return setMessage(msg, `El archivo supera ${data.limits.maxApkMb} MB.`);
  const progress = $('#upload-progress');
  const bar = $('#upload-bar');
  progress.hidden = false;
  // XMLHttpRequest permite mostrar el progreso real de la subida.
  const xhr = new XMLHttpRequest();
  xhr.open('POST', '/api/admin/releases');
  xhr.setRequestHeader('Content-Type', 'application/vnd.android.package-archive');
  xhr.setRequestHeader('X-RMusic', '1');
  xhr.setRequestHeader('X-File-Name', encodeURIComponent(file.name));
  xhr.upload.onprogress = (e) => {
    if (!e.lengthComputable) return;
    const pct = Math.round((e.loaded / e.total) * 100);
    bar.firstElementChild.style.width = `${pct}%`;
    bar.setAttribute('aria-valuenow', String(pct));
    $('#upload-label').textContent = pct < 100 ? `Subiendo… ${pct} %` : 'Verificando la APK…';
  };
  xhr.onload = async () => {
    progress.hidden = true;
    bar.firstElementChild.style.width = '0';
    const body = JSON.parse(xhr.responseText || '{}');
    if (xhr.status >= 200 && xhr.status < 300) {
      setMessage(msg, `RMusic ${body.versionName} (${body.versionCode}) subida como borrador. Revisa las notas y publícala.`, 'ok');
      await refresh();
    } else setMessage(msg, body.error || `Error ${xhr.status}`);
  };
  xhr.onerror = () => { progress.hidden = true; setMessage(msg, 'Se perdió la conexión durante la subida.'); };
  xhr.send(file);
}

const input = $('#apk');
const zone = $('#dropzone');
input.addEventListener('change', () => { if (input.files[0]) upload(input.files[0]); input.value = ''; });
zone.addEventListener('dragover', (e) => { e.preventDefault(); zone.classList.add('over'); });
zone.addEventListener('dragleave', () => zone.classList.remove('over'));
zone.addEventListener('drop', (e) => { e.preventDefault(); zone.classList.remove('over'); if (e.dataTransfer.files[0]) upload(e.dataTransfer.files[0]); });

// ---------- reseñas ----------
const STATUS = { visible: ['Visible', ''], pending: ['Pendiente', 'coral'], hidden: ['Oculta', 'magenta'] };
function renderReviews() {
  const box = $('#reviews');
  if (!data.reviews.length) { box.replaceChildren(el('p', { class: 'muted' }, 'Sin reseñas todavía.')); return; }
  box.replaceChildren(...data.reviews.map((r) => {
    const reply = el('textarea', { class: 'input', id: `reply-${r.id}`, maxlength: '1000' });
    reply.value = r.reply;
    const [label, tone] = STATUS[r.status];
    const setStatus = (status, done) => () => act(api(`/api/admin/reviews/${r.id}`, { method: 'PATCH', body: { status } }), done);
    return el('article', { class: 'card row' },
      el('div', { class: 'row-head' }, el('strong', {}, r.author), el('span', { class: 'muted' }, r.email), starsNode(r.rating),
        el('span', { class: `badge ${tone}` }, label), el('span', { class: 'muted' }, formatDate(r.updatedAt))),
      r.title ? el('h3', {}, r.title) : null,
      el('p', { class: 'notes' }, r.body),
      el('div', { class: 'field' }, el('label', { for: `reply-${r.id}` }, 'Respuesta pública (opcional)'), reply),
      el('div', { class: 'row-actions' },
        el('button', { class: 'btn small', type: 'button', onclick: () => act(api(`/api/admin/reviews/${r.id}`, { method: 'PATCH', body: { reply: reply.value } }), 'Respuesta guardada.') }, 'Guardar respuesta'),
        r.status !== 'visible' ? el('button', { class: 'btn primary small', type: 'button', onclick: setStatus('visible', 'Reseña visible.') }, 'Mostrar') : null,
        r.status !== 'hidden' ? el('button', { class: 'btn small', type: 'button', onclick: setStatus('hidden', 'Reseña oculta.') }, 'Ocultar') : null,
        el('button', { class: 'btn danger small', type: 'button', onclick: () => {
          if (confirm('¿Eliminar esta reseña definitivamente?')) act(api(`/api/admin/reviews/${r.id}`, { method: 'DELETE' }), 'Reseña eliminada.');
        } }, 'Eliminar')));
  }));
}

// ---------- usuarios ----------
function renderUsers() {
  $('#users tbody').replaceChildren(...data.users.map((u) => {
    const self = u.id === session.user.id;
    const patch = (body, done, ask) => () => { if (!ask || confirm(ask)) act(api(`/api/admin/users/${u.id}`, { method: 'PATCH', body }), done); };
    return el('tr', {},
      el('td', {}, el('strong', {}, u.name), el('br'), el('span', { class: 'muted' }, u.email)),
      el('td', {}, u.role === 'admin' ? 'Administrador' : 'Usuario'),
      el('td', {}, u.active ? el('span', { class: 'badge' }, 'Activo') : el('span', { class: 'badge magenta' }, 'Desactivado')),
      el('td', {}, String(u.devices)),
      el('td', {}, String(u.downloads)),
      el('td', {}, el('div', { class: 'row-actions' },
        self ? el('span', { class: 'muted' }, '(tú)') : [
          el('button', { class: 'btn small', type: 'button', onclick: patch({ active: !u.active }, u.active ? 'Cuenta desactivada.' : 'Cuenta activada.',
            u.active ? `¿Desactivar a ${u.email}? Perderá el acceso y se cerrarán sus sesiones.` : null) }, u.active ? 'Desactivar' : 'Activar'),
          el('button', { class: 'btn small', type: 'button', onclick: patch({ role: u.role === 'admin' ? 'user' : 'admin' }, 'Rol cambiado.',
            u.role === 'admin' ? null : `¿Hacer administrador a ${u.email}?`) }, u.role === 'admin' ? 'Quitar admin' : 'Hacer admin'),
          u.devices ? el('button', { class: 'btn small', type: 'button', onclick: patch({ revokeDevices: true }, 'Teléfonos desvinculados.') }, 'Cerrar sesión en la app') : null,
        ])));
  }));
}

// ---------- invitaciones ----------
function renderInvites() {
  $('#invites tbody').replaceChildren(...data.invites.map((i) => {
    const state = i.usedAt ? `Usada por ${i.usedBy || 'cuenta eliminada'}` : i.expiresAt < Date.now() ? 'Caducada' : `Válida hasta ${formatDate(new Date(i.expiresAt).toISOString())}`;
    return el('tr', {}, el('td', {}, i.label || '—'), el('td', {}, i.role === 'admin' ? 'Administrador' : 'Usuario'), el('td', {}, state),
      el('td', {}, i.usedAt ? '' : el('button', { class: 'btn danger small', type: 'button', onclick: () => act(api(`/api/admin/invites/${i.id}`, { method: 'DELETE' }), 'Invitación anulada.') }, 'Anular')));
  }));
}

$('#invite-form').addEventListener('submit', async (event) => {
  event.preventDefault();
  try {
    const { link } = await api('/api/admin/invites', { method: 'POST', body: { label: $('#inv-label').value, days: Number($('#inv-days').value), role: $('#inv-role').value } });
    $('#inv-link').textContent = link;
    $('#inv-result').hidden = false;
    await refresh();
  } catch (error) { toast(error.message); }
});
$('#inv-copy').addEventListener('click', async () => {
  try { await navigator.clipboard.writeText($('#inv-link').textContent); toast('Enlace copiado.'); } catch { toast('Selecciona el enlace y cópialo manualmente.'); }
});

if (session.user?.role === 'admin') refresh().catch((error) => toast(error.message));
