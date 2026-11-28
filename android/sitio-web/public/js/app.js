// Utilidades compartidas: API, construcción segura del DOM (sin innerHTML con datos), sesión y animaciones.
export async function api(path, { method = 'GET', body, headers = {} } = {}) {
  const init = { method, headers: { Accept: 'application/json', ...headers }, credentials: 'same-origin' };
  if (method !== 'GET') init.headers['X-RMusic'] = '1';
  if (body !== undefined) { init.headers['Content-Type'] = 'application/json'; init.body = JSON.stringify(body); }
  const response = await fetch(path, init);
  const data = response.status === 204 ? {} : await response.json().catch(() => ({}));
  if (!response.ok) { const error = new Error(data.error || `Error ${response.status}`); error.status = response.status; throw error; }
  return data;
}

export function el(tag, attrs = {}, ...children) {
  const node = document.createElement(tag);
  for (const [key, value] of Object.entries(attrs || {})) {
    if (value === false || value == null) continue;
    if (key === 'class') node.className = value;
    else if (key === 'text') node.textContent = value;
    else if (key.startsWith('on')) node.addEventListener(key.slice(2), value);
    else node.setAttribute(key, value === true ? '' : value);
  }
  for (const child of children.flat()) if (child != null && child !== false) node.append(child instanceof Node ? child : String(child));
  return node;
}

export const $ = (selector, root = document) => root.querySelector(selector);

export function formatBytes(bytes) {
  if (!bytes) return '—';
  return bytes >= 1048576 ? `${(bytes / 1048576).toFixed(1)} MB` : `${Math.round(bytes / 1024)} KB`;
}
export function formatDate(iso) {
  if (!iso) return '—';
  return new Date(iso).toLocaleDateString('es', { day: 'numeric', month: 'long', year: 'numeric' });
}
export function starsNode(rating, label = true) {
  const node = el('span', { class: 'stars', role: 'img', 'aria-label': `${rating ?? 0} de 5 estrellas` }, '★★★★★');
  node.style.setProperty('--pct', `${((rating ?? 0) / 5) * 100}%`);
  if (!label) node.removeAttribute('aria-label');
  return node;
}

export function setMessage(node, text, kind = 'error') {
  node.textContent = text || '';
  node.className = `msg ${text ? kind : ''}`;
}

let toastTimer;
export function toast(text) {
  let node = $('.toast');
  if (!node) { node = el('div', { class: 'toast', role: 'status', 'aria-live': 'polite' }); document.body.append(node); }
  node.textContent = text;
  requestAnimationFrame(() => node.classList.add('show'));
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => node.classList.remove('show'), 3200);
}

/** Pide un enlace firmado (caduca en minutos) y arranca la descarga sin mostrar el enlace. */
export async function startDownload(button) {
  const original = button.textContent;
  button.disabled = true;
  button.textContent = 'Preparando…';
  try {
    const { url, versionName } = await api('/api/download', { method: 'POST' });
    const link = el('a', { href: url, download: '', class: 'sr-only', tabindex: '-1' });
    document.body.append(link);
    link.click();
    link.remove();
    toast(`Descargando RMusic ${versionName}…`);
  } catch (error) {
    if (error.status === 401) location.href = '/entrar.html?volver=' + encodeURIComponent(location.pathname);
    else toast(error.message);
  } finally {
    button.disabled = false;
    button.textContent = original;
  }
}

let mePromise;
export const me = () => (mePromise ??= api('/api/me').catch(() => ({ user: null })));

async function setupNav() {
  const nav = $('#nav-session');
  if (!nav) return;
  const { user } = await me();
  nav.replaceChildren();
  if (!user) {
    nav.append(el('a', { href: '/entrar.html', 'aria-current': location.pathname === '/entrar.html' ? 'page' : null }, 'Entrar'));
    return;
  }
  if (user.role === 'admin') nav.append(el('a', { href: '/admin.html', 'aria-current': location.pathname === '/admin.html' ? 'page' : null }, 'Administrar'));
  nav.append(el('a', { href: '/cuenta.html', 'aria-current': location.pathname === '/cuenta.html' ? 'page' : null }, 'Mi cuenta'));
  nav.append(el('a', { href: '#', onclick: async (event) => {
    event.preventDefault();
    await api('/api/auth/logout', { method: 'POST' }).catch(() => {});
    location.href = '/';
  } }, 'Salir'));
}

function setupMotion() {
  const top = $('.top');
  if (top) {
    const onScroll = () => top.classList.toggle('scrolled', scrollY > 8);
    addEventListener('scroll', onScroll, { passive: true });
    onScroll();
  }
  const items = document.querySelectorAll('.reveal');
  if (!('IntersectionObserver' in window)) { items.forEach((i) => i.classList.add('in')); return; }
  const observer = new IntersectionObserver((entries) => {
    for (const entry of entries) if (entry.isIntersecting) { entry.target.classList.add('in'); observer.unobserve(entry.target); }
  }, { rootMargin: '0px 0px -8% 0px' });
  items.forEach((item) => observer.observe(item));
}

export function observeReveal(node) {
  node.classList.add('reveal');
  requestAnimationFrame(() => requestAnimationFrame(() => node.classList.add('in')));
}

setupMotion();
setupNav();
const year = $('#year');
if (year) year.textContent = String(new Date().getFullYear());
