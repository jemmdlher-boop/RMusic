// Prueba de extremo a extremo contra un servidor temporal (datos en una carpeta temporal).
//   npm test -- [ruta/a/release.apk] [ruta/a/debug.apk]
import { spawn, execFileSync } from 'node:child_process';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import crypto from 'node:crypto';
import { fileURLToPath } from 'node:url';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const [releaseApk, debugApk] = process.argv.slice(2);
const dataDir = fs.mkdtempSync(path.join(os.tmpdir(), 'rmusic-web-test-'));
const port = 18000 + Math.floor(Math.random() * 1000);
const base = `http://localhost:${port}`;
const adminPassword = crypto.randomBytes(12).toString('base64url');
const env = { ...process.env, DATA_DIR: dataDir, PORT: String(port), HOST: '127.0.0.1', PUBLIC_URL: base, RMUSIC_ENV_FILE: path.join(dataDir, 'none') };

let failures = 0;
const check = (ok, label) => { console.log(`${ok ? '✔' : '✘'} ${label}`); if (!ok) failures++; };

execFileSync(process.execPath, ['scripts/create-admin.js'], { cwd: root, env: { ...env, ADMIN_EMAIL: 'admin@prueba.local', ADMIN_NAME: 'Admin', ADMIN_PASSWORD: adminPassword }, stdio: 'ignore' });
const server = spawn(process.execPath, ['server/index.js'], { cwd: root, env, stdio: ['ignore', 'pipe', 'inherit'] });
await new Promise((resolve) => server.stdout.on('data', (d) => { if (String(d).includes('escuchando')) resolve(); }));

const jar = {};
async function call(who, method, url, body, headers = {}) {
  const h = { 'X-RMusic': '1', ...headers };
  if (jar[who]) h.Cookie = jar[who];
  if (body !== undefined && !(body instanceof Buffer)) { h['Content-Type'] = 'application/json'; body = JSON.stringify(body); }
  const res = await fetch(base + url, { method, headers: h, body, redirect: 'manual' });
  const cookie = res.headers.get('set-cookie');
  if (cookie) jar[who] = cookie.split(';')[0];
  const type = res.headers.get('content-type') || '';
  return { status: res.status, headers: res.headers, data: type.includes('json') ? await res.json() : await res.arrayBuffer() };
}

try {
  let r = await call('anon', 'GET', '/');
  check(r.status === 200 && r.headers.get('content-security-policy')?.includes("script-src 'self'"), 'Portada con CSP estricta');
  check((await call('anon', 'GET', '/../server/config.js')).status === 404, 'No sirve archivos fuera de public/');
  check((await call('anon', 'GET', '/api/app/latest')).status === 204, 'Sin versiones: /api/app/latest responde 204');
  check((await call('anon', 'POST', '/api/download')).status === 401, 'Descargar sin sesión → 401');
  check((await call('anon', 'POST', '/api/auth/login', { email: 'admin@prueba.local', password: 'mala-contraseña' })).status === 401, 'Contraseña errónea rechazada');
  r = await fetch(base + '/api/auth/login', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ email: 'admin@prueba.local', password: adminPassword }) });
  check(r.status === 403, 'Sin cabecera X-RMusic (posible CSRF) → 403');
  r = await call('admin', 'POST', '/api/auth/login', { email: 'admin@prueba.local', password: adminPassword });
  check(r.status === 200 && /HttpOnly/.test(r.headers.get('set-cookie')) && /SameSite=Strict/.test(r.headers.get('set-cookie')), 'Login admin con cookie HttpOnly + SameSite=Strict');

  // Invitación y registro
  r = await call('admin', 'POST', '/api/admin/invites', { label: 'Prueba', days: 1 });
  const code = new URL(r.data.link).hash.split('=')[1];
  check(Boolean(code), 'Invitación creada');
  r = await call('user', 'POST', '/api/auth/register', { code, name: 'Ana', email: 'ana@prueba.local', password: 'corta' });
  check(r.status === 400, 'Contraseña corta rechazada');
  r = await call('user', 'POST', '/api/auth/register', { code, name: 'Ana', email: 'ana@prueba.local', password: 'una-contraseña-larga' });
  check(r.status === 200, 'Registro con invitación');
  check((await call('other', 'POST', '/api/auth/register', { code, name: 'Eva', email: 'eva@prueba.local', password: 'una-contraseña-larga' })).status === 400, 'La invitación es de un solo uso');
  check((await call('user', 'GET', '/api/admin/overview')).status === 403, 'Usuario normal no entra al panel');
  check((await call('user', 'POST', '/api/admin/releases', Buffer.from('x'), { 'Content-Type': 'application/vnd.android.package-archive', 'X-File-Name': 'a.apk' })).status === 403, 'Usuario normal no puede subir APK');

  // Validación de cargas
  const fake = Buffer.alloc(4096, 1);
  r = await call('admin', 'POST', '/api/admin/releases', fake, { 'Content-Type': 'image/png', 'X-File-Name': 'x.apk' });
  check(r.status === 415, 'Tipo de contenido incorrecto → 415');
  r = await call('admin', 'POST', '/api/admin/releases', fake, { 'Content-Type': 'application/vnd.android.package-archive', 'X-File-Name': '../x.apk' });
  check(r.status === 400, 'Nombre con ruta → 400');
  r = await call('admin', 'POST', '/api/admin/releases', fake, { 'Content-Type': 'application/vnd.android.package-archive', 'X-File-Name': 'x.apk' });
  check(r.status === 422, `Archivo que no es APK → 422 (${r.data.error})`);
  check(fs.readdirSync(path.join(dataDir, 'tmp')).length === 0, 'Los temporales rechazados se borran');

  if (debugApk) {
    r = await call('admin', 'POST', '/api/admin/releases', fs.readFileSync(debugApk), { 'Content-Type': 'application/vnd.android.package-archive', 'X-File-Name': 'app-debug.apk' });
    check(r.status === 422, `APK de depuración rechazada (${r.data.error})`);
  }

  if (releaseApk) {
    const apk = fs.readFileSync(releaseApk);
    const digest = crypto.createHash('sha256').update(apk).digest('hex');
    r = await call('admin', 'POST', '/api/admin/releases', apk, { 'Content-Type': 'application/vnd.android.package-archive', 'X-File-Name': 'app-release.apk' });
    check(r.status === 200 && r.data.sha256 === digest, `APK de publicación aceptada: ${r.data.packageName} ${r.data.versionName} (${r.data.versionCode}) firma ${r.data.signatureScheme} ${String(r.data.signerSha256).slice(0, 16)}…`);
    const id = r.data.id;
    check((await call('anon', 'GET', '/api/app/latest')).status === 204, 'El borrador no se anuncia');
    r = await call('admin', 'POST', '/api/admin/releases', apk, { 'Content-Type': 'application/vnd.android.package-archive', 'X-File-Name': 'app-release.apk' });
    check(r.status === 409, 'Mismo versionCode rechazado (409)');
    await call('admin', 'PATCH', `/api/admin/releases/${id}`, { published: true, notes: 'Primera versión de prueba.' });
    r = await call('anon', 'GET', '/api/app/latest');
    check(r.status === 200 && r.data.sha256 === digest && r.data.notes === 'Primera versión de prueba.', '/api/app/latest anuncia versión, notas y SHA-256');

    // Descarga desde el sitio
    r = await call('user', 'POST', '/api/download');
    const link = new URL(r.data.url);
    r = await call('anon', 'GET', link.pathname + link.search);
    check(r.status === 200 && crypto.createHash('sha256').update(Buffer.from(r.data)).digest('hex') === digest, 'Enlace firmado entrega la APK íntegra');
    check(r.headers.get('content-disposition')?.startsWith('attachment') && r.headers.get('cache-control')?.includes('no-store'), 'Descarga como adjunto y sin caché');
    const tampered = link.search.replace(/s=([^&]+)/, (m, s) => `s=${s.slice(0, -2)}xx`);
    check((await call('anon', 'GET', link.pathname + tampered)).status === 403, 'Firma alterada → 403');
    const otherUser = link.search.replace(/u=\d+/, 'u=1');
    check((await call('anon', 'GET', link.pathname + otherUser)).status === 403, 'Cambiar el usuario del enlace → 403');
    const expired = link.search.replace(/e=\d+/, 'e=1000');
    check((await call('anon', 'GET', link.pathname + expired)).status === 403, 'Cambiar la caducidad invalida la firma');

    // Flujo de la app: login → token → enlace
    r = await fetch(base + '/api/app/login', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ email: 'ana@prueba.local', password: 'una-contraseña-larga', device: 'Pixel prueba' }) });
    const { token } = await r.json();
    check(Boolean(token), 'La app obtiene un token de dispositivo');
    r = await fetch(base + '/api/app/download-link', { method: 'POST', headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${token}` }, body: JSON.stringify({ versionCode: 999999 }) });
    check(r.status === 404, 'Versión inexistente → 404');
    r = await fetch(base + '/api/app/download-link', { method: 'POST', headers: { 'Content-Type': 'application/json', Authorization: 'Bearer falso' }, body: '{}' });
    check(r.status === 401, 'Token falso → 401');

    // Desactivar la cuenta revoca enlaces y tokens
    const users = (await call('admin', 'GET', '/api/admin/overview')).data.users;
    const ana = users.find((u) => u.email === 'ana@prueba.local');
    await call('admin', 'PATCH', `/api/admin/users/${ana.id}`, { active: false });
    check((await call('anon', 'GET', link.pathname + link.search)).status === 403, 'Cuenta desactivada: su enlace deja de valer');
    r = await fetch(base + '/api/app/download-link', { method: 'POST', headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${token}` }, body: '{}' });
    check(r.status === 401, 'Cuenta desactivada: su token de app deja de valer');
    await call('admin', 'PATCH', `/api/admin/users/${ana.id}`, { active: true });
    await call('user', 'POST', '/api/auth/login', { email: 'ana@prueba.local', password: 'una-contraseña-larga' });
  }

  // Reseñas
  check((await call('user', 'PUT', '/api/reviews/mine', { rating: 7, body: 'hola' })).status === 400, 'Puntuación fuera de 1–5 rechazada');
  r = await call('user', 'PUT', '/api/reviews/mine', { rating: 5, title: 'Genial', body: '<script>alert(1)</script> Me encanta' });
  check(r.status === 200, 'Reseña publicada');
  r = await call('anon', 'GET', '/api/public/summary');
  check(r.data.reviews.count === 1 && r.data.reviews.average === 5, 'Promedio visible: 5.0 con 1 reseña');
  const reviewId = r.data.reviews.reviews[0].id;
  await call('admin', 'PATCH', `/api/admin/reviews/${reviewId}`, { status: 'hidden', reply: 'Gracias' });
  check((await call('anon', 'GET', '/api/public/summary')).data.reviews.count === 0, 'Reseña oculta por moderación');
  await call('user', 'PUT', '/api/reviews/mine', { rating: 4, body: 'Editada' });
  check((await call('anon', 'GET', '/api/public/summary')).data.reviews.count === 0, 'Editar no vuelve visible una reseña oculta');
} catch (error) {
  console.error(error);
  failures++;
} finally {
  const exited = new Promise((resolve) => server.once('exit', resolve));
  server.kill();
  await exited;
  try { fs.rmSync(dataDir, { recursive: true, force: true, maxRetries: 5, retryDelay: 200 }); } catch { console.log(`(No se pudo borrar ${dataDir}; bórrala a mano)`); }
}
console.log(failures ? `\n${failures} comprobación(es) fallaron.` : '\nTodas las comprobaciones pasaron.');
process.exit(failures ? 1 : 0);
