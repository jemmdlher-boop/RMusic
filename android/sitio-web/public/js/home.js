import { api, el, $, formatBytes, formatDate, starsNode, setMessage, startDownload, me, toast } from './app.js';

async function load() {
  const [{ release, reviews }, session] = await Promise.all([api('/api/public/summary'), me()]);
  renderRelease(release);
  renderReviews(reviews);
  setupReviewForm(session);
}

function renderRelease(release) {
  const meta = $('#hero-meta');
  if (!release) {
    $('#r-notes').textContent = 'Todavía no hay ninguna versión publicada.';
    for (const id of ['#hero-download', '#release-download']) $(id).disabled = true;
    return;
  }
  $('#r-version').textContent = release.versionName;
  $('#r-size').textContent = formatBytes(release.sizeBytes);
  $('#r-date').textContent = formatDate(release.publishedAt);
  $('#r-notes').textContent = release.notes || 'Mejoras y correcciones.';
  $('#r-sha').textContent = `SHA-256: ${release.sha256}`;
  meta.textContent = `Versión ${release.versionName} · ${formatBytes(release.sizeBytes)} · ${formatDate(release.publishedAt)}`;
}

function renderReviews(data) {
  $('#avg').textContent = data.average != null ? data.average.toFixed(1) : '—';
  $('#avg-stars').replaceChildren(starsNode(data.average ?? 0));
  $('#avg-count').textContent = data.count === 1 ? '1 reseña' : data.count ? `${data.count} reseñas` : 'Sin reseñas todavía';
  const bars = $('#bars');
  bars.replaceChildren(...data.histogram.map(({ stars, count }) => {
    const fill = el('span', { class: 'fill' });
    const row = el('div', { class: 'bar' }, el('span', {}, `${stars}★`),
      el('span', { class: 'track', role: 'img', 'aria-label': `${count} de ${data.count} con ${stars} estrellas` }, fill), el('span', {}, String(count)));
    requestAnimationFrame(() => requestAnimationFrame(() => { fill.style.width = data.count ? `${(count / data.count) * 100}%` : '0'; }));
    return row;
  }));
  const list = $('#review-list');
  list.replaceChildren(...data.reviews.map((r) => el('article', { class: 'card review' },
    el('header', {}, el('span', { class: 'who' }, r.author), starsNode(r.rating),
      el('span', { class: 'when' }, formatDate(r.updatedAt) + (r.versionName ? ` · v${r.versionName}` : ''))),
    r.title ? el('h3', {}, r.title) : null,
    el('p', {}, r.body),
    r.reply ? el('div', { class: 'reply' }, el('strong', {}, 'Respuesta de RMusic: '), r.reply) : null)));
  if (!data.reviews.length) list.append(el('p', { class: 'muted' }, 'Sé la primera persona en opinar.'));
}

function setupReviewForm({ user, review }) {
  if (!user) { $('#review-login').hidden = false; return; }
  const card = $('#review-form-card');
  card.hidden = false;
  const form = $('#review-form');
  const msg = $('#rv-msg');
  const del = $('#rv-delete');
  if (review) {
    $('#review-form-title').textContent = 'Edita tu reseña';
    form.querySelector(`input[name="rating"][value="${review.rating}"]`).checked = true;
    $('#rv-title').value = review.title;
    $('#rv-body').value = review.body;
    del.hidden = false;
    if (review.status === 'hidden') setMessage(msg, 'Un administrador ocultó esta reseña.', 'error');
    if (review.status === 'pending') setMessage(msg, 'Tu reseña espera aprobación.', 'ok');
  }
  form.addEventListener('submit', async (event) => {
    event.preventDefault();
    const rating = Number(form.querySelector('input[name="rating"]:checked')?.value);
    if (!rating) return setMessage(msg, 'Elige una puntuación de 1 a 5 estrellas.');
    if ($('#rv-body').value.trim().length < 3) return setMessage(msg, 'Escribe tu opinión.');
    try {
      const result = await api('/api/reviews/mine', { method: 'PUT', body: { rating, title: $('#rv-title').value, body: $('#rv-body').value } });
      setMessage(msg, result.status === 'pending' ? 'Guardada. Se mostrará cuando un administrador la apruebe.' : 'Reseña publicada.', 'ok');
      del.hidden = false;
      renderReviews((await api('/api/public/summary')).reviews);
    } catch (error) { setMessage(msg, error.message); }
  });
  del.addEventListener('click', async () => {
    if (!confirm('¿Eliminar tu reseña? No se puede deshacer.')) return;
    try {
      await api('/api/reviews/mine', { method: 'DELETE' });
      form.reset();
      del.hidden = true;
      setMessage(msg, 'Reseña eliminada.', 'ok');
      renderReviews((await api('/api/public/summary')).reviews);
    } catch (error) { setMessage(msg, error.message); }
  });
}

for (const id of ['#hero-download', '#release-download']) {
  $(id).addEventListener('click', async (event) => {
    const { user } = await me();
    if (!user) { location.href = '/entrar.html?volver=/cuenta.html'; return; }
    startDownload(event.currentTarget);
  });
}

load().catch(() => toast('No se pudo cargar la información. Revisa tu conexión.'));
