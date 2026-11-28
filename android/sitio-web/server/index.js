// Servidor de RMusic: sitio, cuentas, descargas firmadas, versiones, reseñas y administración.
// Sin dependencias externas: node:http + node:sqlite + node:crypto.
import http from 'node:http';
import fs from 'node:fs';
import path from 'node:path';
import zlib from 'node:zlib';
import crypto from 'node:crypto';
import { pipeline } from 'node:stream/promises';
import { config } from './config.js';
import { db, one, all, run, setting, audit } from './db.js';
import {
  hashPassword, verifyPassword, passwordProblem, sha256, randomToken, createSession, sessionUser,
  destroySession, signedDownloadPath, verifyDownload, rateLimited,
} from './security.js';
import { inspectApk, ApkError } from './apk.js';

const COOKIE = config.secureCookies ? '__Host-rmusic' : 'rmusic';
const APK_TYPE = 'application/vnd.android.package-archive';

class HttpError extends Error {
  constructor(status, message) { super(message); this.status = status; }
}

// ---------- utilidades HTTP ----------
function securityHeaders(res) {
  res.setHeader('Content-Security-Policy', "default-src 'self'; img-src 'self' data:; style-src 'self'; script-src 'self'; " +
    "connect-src 'self'; font-src 'self'; object-src 'none'; base-uri 'none'; form-action 'self'; frame-ancestors 'none'");
  res.setHeader('X-Content-Type-Options', 'nosniff');
  res.setHeader('X-Frame-Options', 'DENY');
  res.setHeader('Referrer-Policy', 'no-referrer');
  res.setHeader('Cross-Origin-Opener-Policy', 'same-origin');
  res.setHeader('Cross-Origin-Resource-Policy', 'same-origin');
  res.setHeader('Permissions-Policy', 'camera=(), microphone=(), geolocation=(), payment=(), interest-cohort=()');
  if (config.secureCookies) res.setHeader('Strict-Transport-Security', 'max-age=31536000; includeSubDomains');
}

function sendJson(res, status, body) {
  const text = JSON.stringify(body);
  res.writeHead(status, { 'Content-Type': 'application/json; charset=utf-8', 'Cache-Control': 'no-store', 'Content-Length': Buffer.byteLength(text) });
  res.end(text);
}

function clientIp(req) {
  if (config.trustProxy) {
    const forwarded = req.headers['cf-connecting-ip'] || String(req.headers['x-forwarded-for'] || '').split(',')[0].trim();
    if (forwarded) return forwarded;
  }
  return req.socket.remoteAddress || '';
}

function cookies(req) {
  const out = {};
  for (const part of String(req.headers.cookie || '').split(';')) {
    const index = part.indexOf('=');
    if (index > 0) out[part.slice(0, index).trim()] = decodeURIComponent(part.slice(index + 1).trim());
  }
  return out;
}

function setSessionCookie(res, token, maxAge) {
  const attrs = [`${COOKIE}=${token}`, 'Path=/', 'HttpOnly', 'SameSite=Strict', `Max-Age=${maxAge}`];
  if (config.secureCookies) attrs.push('Secure');
  res.setHeader('Set-Cookie', attrs.join('; '));
}

async function readJson(req, limit = 32 * 1024) {
  if (!String(req.headers['content-type'] || '').startsWith('application/json')) throw new HttpError(415, 'Se esperaba JSON.');
  let size = 0;
  const chunks = [];
  for await (const chunk of req) {
    size += chunk.length;
    if (size > limit) throw new HttpError(413, 'Solicitud demasiado grande.');
    chunks.push(chunk);
  }
  try { return JSON.parse(Buffer.concat(chunks).toString('utf8') || '{}'); } catch { throw new HttpError(400, 'JSON inválido.'); }
}

const text = (value, max) => String(value ?? '').replace(/[\u0000-\u0008\u000b\u000c\u000e-\u001f\u007f]/g, '').trim().slice(0, max);
const validEmail = (value) => /^[^\s@]{1,64}@[^\s@]{1,190}\.[^\s@]{2,}$/.test(value);

// Las peticiones con cookie que cambian datos deben venir del propio sitio (cabecera propia + Origin).
function checkSameOrigin(req) {
  if (req.headers['x-rmusic'] !== '1') throw new HttpError(403, 'Solicitud rechazada.');
  const origin = req.headers.origin;
  if (origin && origin !== config.publicUrl && !(origin.startsWith('http://localhost') && !config.secureCookies)) {
    throw new HttpError(403, 'Origen no permitido.');
  }
}

function webUser(req) {
  return sessionUser(cookies(req)[COOKIE], 'web');
}
function requireUser(req) {
  const user = webUser(req);
  if (!user) throw new HttpError(401, 'Inicia sesión para continuar.');
  return user;
}
function requireAdmin(req) {
  const user = requireUser(req);
  if (user.role !== 'admin') throw new HttpError(403, 'Solo para administradores.');
  return user;
}
function deviceUser(req) {
  const header = String(req.headers.authorization || '');
  const user = header.startsWith('Bearer ') ? sessionUser(header.slice(7).trim(), 'device') : null;
  if (!user) throw new HttpError(401, 'Inicia sesión con tu cuenta de RMusic.');
  return user;
}

// ---------- datos públicos ----------
const latestRelease = () => one('SELECT * FROM releases WHERE published = 1 ORDER BY version_code DESC LIMIT 1');

const releaseView = (r) => r && ({
  id: r.id, versionCode: r.version_code, versionName: r.version_name, sizeBytes: r.size_bytes,
  sha256: r.sha256, notes: r.notes, publishedAt: r.published_at, minSdk: r.min_sdk,
});

function reviewSummary() {
  const stats = one("SELECT COUNT(*) AS count, AVG(rating) AS average FROM reviews WHERE status = 'visible'");
  const histogram = [5, 4, 3, 2, 1].map((stars) => ({
    stars, count: one("SELECT COUNT(*) AS c FROM reviews WHERE status = 'visible' AND rating = ?", stars).c,
  }));
  const reviews = all(`SELECT r.id, r.rating, r.title, r.body, r.reply, r.version_name AS versionName, r.created_at AS createdAt,
                       r.updated_at AS updatedAt, u.name AS author FROM reviews r JOIN users u ON u.id = r.user_id
                       WHERE r.status = 'visible' ORDER BY r.updated_at DESC LIMIT 50`);
  return { count: stats.count, average: stats.average ? Math.round(stats.average * 10) / 10 : null, histogram, reviews };
}

// ---------- carga de APK (solo administradores) ----------
async function uploadApk(req, admin) {
  const type = String(req.headers['content-type'] || '').split(';')[0].trim();
  if (type !== APK_TYPE && type !== 'application/octet-stream') throw new HttpError(415, 'Solo se aceptan archivos APK.');
  let fileName = '';
  try { fileName = text(decodeURIComponent(String(req.headers['x-file-name'] || '')), 200); } catch { /* nombre inválido */ }
  if (!/^[\w.\- ()]+\.apk$/i.test(fileName)) throw new HttpError(400, 'El nombre del archivo debe terminar en .apk y no tener rutas.');
  const declared = Number(req.headers['content-length']);
  if (!declared || declared > config.maxApkBytes) throw new HttpError(413, `El archivo supera ${config.maxApkBytes / 1048576} MB.`);

  const tmp = path.join(config.tmpDir, `${randomToken(12)}.part`);
  const hash = crypto.createHash('sha256');
  let size = 0;
  try {
    await pipeline(req, async function* (source) {
      for await (const chunk of source) {
        size += chunk.length;
        if (size > config.maxApkBytes) throw new HttpError(413, 'El archivo es demasiado grande.');
        hash.update(chunk);
        yield chunk;
      }
    }, fs.createWriteStream(tmp, { mode: 0o600 }));
    if (size !== declared) throw new HttpError(400, 'La carga llegó incompleta.');

    let info;
    try { info = inspectApk(tmp); } catch (e) {
      throw new HttpError(422, e instanceof ApkError ? e.message : 'No se pudo leer la APK.');
    }
    if (info.packageName !== config.expectedPackage) throw new HttpError(422, `El paquete es ${info.packageName}; se esperaba ${config.expectedPackage}.`);
    if (!Number.isInteger(info.versionCode) || info.versionCode <= 0 || !info.versionName) throw new HttpError(422, 'La APK no declara versionCode/versionName.');
    if (info.debuggable) throw new HttpError(422, 'La APK es depurable (debuggable). Sube la compilación de publicación (release).');
    if (info.debugCertificate && !config.allowDebugSigned) throw new HttpError(422, 'La APK está firmada con el certificado de depuración. Fírmala con tu keystore de publicación.');
    const pinned = config.expectedSigner || setting('signer_sha256');
    if (pinned && pinned !== info.signerSha256) throw new HttpError(422, 'La firma de la APK no coincide con el certificado de publicación registrado.');
    const newest = one('SELECT MAX(version_code) AS v FROM releases').v || 0;
    if (info.versionCode <= newest) throw new HttpError(409, `versionCode ${info.versionCode} no es mayor que ${newest}. Súbelo en gradle.properties.`);

    const digest = hash.digest('hex');
    const stored = `${digest}.apk`;
    fs.renameSync(tmp, path.join(config.apkDir, stored));
    if (!pinned) setting('signer_sha256', info.signerSha256);
    const result = run(`INSERT INTO releases(version_code, version_name, package_name, min_sdk, size_bytes, sha256, signer_sha256, file_name, uploaded_by)
                        VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?)`, info.versionCode, text(info.versionName, 40), info.packageName,
      info.minSdk ?? null, size, digest, info.signerSha256, stored, admin.id);
    audit(admin.id, 'release.upload', `${info.versionName} (${info.versionCode}) ${fileName}`);
    return { id: Number(result.lastInsertRowid), ...info, sha256: digest };
  } finally {
    try { fs.rmSync(tmp, { force: true }); } catch { /* ya movido o en uso */ }
  }
}

// ---------- rutas ----------
const routes = [];
const route = (method, pattern, handler) => {
  const keys = [];
  const regex = new RegExp('^' + pattern.replace(/:(\w+)/g, (_, key) => { keys.push(key); return '(\\d+)'; }) + '$');
  routes.push({ method, regex, keys, handler });
};

// Público
route('GET', '/api/public/summary', () => ({ release: releaseView(latestRelease()), reviews: reviewSummary() }));

// La app consulta aquí si hay versión nueva (metadatos públicos, sin la APK).
route('GET', '/api/app/latest', (req, res) => {
  const r = latestRelease();
  if (!r) { res.writeHead(204, { 'Cache-Control': 'no-store' }); res.end(); return undefined; }
  return { packageName: r.package_name, versionCode: r.version_code, versionName: r.version_name, notes: r.notes,
    sizeBytes: r.size_bytes, sha256: r.sha256, signerSha256: r.signer_sha256, publishedAt: r.published_at, minSdk: r.min_sdk };
});

// Cuentas (sitio)
async function login(req, kind) {
  const ip = clientIp(req);
  const body = await readJson(req);
  const email = text(body.email, 254).toLowerCase();
  if (rateLimited(`login:${ip}`, 20, 15 * 60 * 1000) || rateLimited(`login:${email}`, 8, 15 * 60 * 1000)) {
    throw new HttpError(429, 'Demasiados intentos. Espera unos minutos.');
  }
  const user = one('SELECT * FROM users WHERE email = ?', email);
  const ok = await verifyPassword(String(body.password ?? ''), user?.password_hash);
  if (!ok || !user) throw new HttpError(401, 'Correo o contraseña incorrectos.');
  if (!user.active) throw new HttpError(403, 'Tu cuenta está desactivada.');
  audit(user.id, `login.${kind}`, ip);
  return { user, body };
}

route('POST', '/api/auth/login', async (req, res) => {
  checkSameOrigin(req);
  const { user } = await login(req, 'web');
  setSessionCookie(res, createSession(user.id, 'web'), 7 * 24 * 3600);
  return { ok: true, role: user.role };
});

route('POST', '/api/auth/logout', (req, res) => {
  checkSameOrigin(req);
  const user = webUser(req);
  if (user) destroySession(user.tokenHash);
  setSessionCookie(res, '', 0);
  return { ok: true };
});

route('POST', '/api/auth/register', async (req, res) => {
  checkSameOrigin(req);
  if (rateLimited(`register:${clientIp(req)}`, 10, 60 * 60 * 1000)) throw new HttpError(429, 'Demasiados intentos.');
  const body = await readJson(req);
  const invite = one('SELECT * FROM invites WHERE code_hash = ?', sha256(text(body.code, 100)));
  if (!invite || invite.used_at || invite.expires_at < Date.now()) throw new HttpError(400, 'La invitación no es válida o ya caducó.');
  const email = text(body.email, 254).toLowerCase();
  const name = text(body.name, 60);
  if (!validEmail(email)) throw new HttpError(400, 'Escribe un correo válido.');
  if (name.length < 2) throw new HttpError(400, 'Escribe tu nombre (se mostrará en tus reseñas).');
  const problem = passwordProblem(body.password);
  if (problem) throw new HttpError(400, problem);
  if (one('SELECT id FROM users WHERE email = ?', email)) throw new HttpError(409, 'Ya existe una cuenta con ese correo.');
  const passwordHash = await hashPassword(body.password);
  const created = db.prepare('INSERT INTO users(email, name, password_hash, role) VALUES(?, ?, ?, ?)').run(email, name, passwordHash, invite.role);
  const userId = Number(created.lastInsertRowid);
  run('UPDATE invites SET used_by = ?, used_at = ? WHERE code_hash = ?', userId, Date.now(), invite.code_hash);
  audit(userId, 'user.register', invite.label || '');
  setSessionCookie(res, createSession(userId, 'web'), 7 * 24 * 3600);
  return { ok: true };
});

route('GET', '/api/me', (req) => {
  const user = webUser(req);
  if (!user) return { user: null };
  const review = one('SELECT id, rating, title, body, status, reply FROM reviews WHERE user_id = ?', user.id) || null;
  const devices = all("SELECT device, created_at AS createdAt, last_used AS lastUsed FROM sessions WHERE user_id = ? AND kind = 'device' ORDER BY last_used DESC", user.id);
  return { user: { id: user.id, email: user.email, name: user.name, role: user.role }, review, devices };
});

route('POST', '/api/me/password', async (req) => {
  checkSameOrigin(req);
  const user = requireUser(req);
  const body = await readJson(req);
  const row = one('SELECT password_hash FROM users WHERE id = ?', user.id);
  if (!(await verifyPassword(String(body.current ?? ''), row.password_hash))) throw new HttpError(400, 'La contraseña actual no es correcta.');
  const problem = passwordProblem(body.password);
  if (problem) throw new HttpError(400, problem);
  run('UPDATE users SET password_hash = ? WHERE id = ?', await hashPassword(body.password), user.id);
  run('DELETE FROM sessions WHERE user_id = ? AND token_hash != ?', user.id, user.tokenHash);
  audit(user.id, 'user.password');
  return { ok: true };
});

route('POST', '/api/me/devices/revoke', (req) => {
  checkSameOrigin(req);
  const user = requireUser(req);
  run("DELETE FROM sessions WHERE user_id = ? AND kind = 'device'", user.id);
  audit(user.id, 'devices.revoke');
  return { ok: true };
});

// Descarga desde el sitio: entrega un enlace firmado de pocos minutos, ligado al usuario.
function issueLink(user, versionCode, via) {
  if (rateLimited(`link:${user.id}`, 30, 60 * 60 * 1000)) throw new HttpError(429, 'Demasiadas descargas seguidas. Inténtalo más tarde.');
  const release = versionCode
    ? one('SELECT * FROM releases WHERE version_code = ? AND published = 1', Number(versionCode))
    : latestRelease();
  if (!release) throw new HttpError(404, 'No hay ninguna versión publicada.');
  const link = signedDownloadPath(release.id, user.id);
  audit(user.id, `link.${via}`, release.version_name);
  return { url: `${config.publicUrl}${link.path}`, expiresAt: new Date(link.expires * 1000).toISOString(), versionName: release.version_name };
}

route('POST', '/api/download', async (req) => {
  checkSameOrigin(req);
  return issueLink(requireUser(req), null, 'web');
});

// App: inicio de sesión → token de dispositivo revocable; luego enlace firmado.
route('POST', '/api/app/login', async (req) => {
  const { user, body } = await login(req, 'app');
  const device = text(body.device, 80) || 'Android';
  return { token: createSession(user.id, 'device', device) };
});

route('POST', '/api/app/download-link', async (req) => {
  const user = deviceUser(req);
  const body = await readJson(req);
  return issueLink(user, body.versionCode, 'app');
});

// Reseñas propias
route('PUT', '/api/reviews/mine', async (req) => {
  checkSameOrigin(req);
  const user = requireUser(req);
  if (rateLimited(`review:${user.id}`, 20, 60 * 60 * 1000)) throw new HttpError(429, 'Demasiados cambios seguidos.');
  const body = await readJson(req);
  const rating = Number(body.rating);
  if (!Number.isInteger(rating) || rating < 1 || rating > 5) throw new HttpError(400, 'Elige de 1 a 5 estrellas.');
  const title = text(body.title, 80);
  const content = text(body.body, 1500);
  if (content.length < 3) throw new HttpError(400, 'Escribe tu opinión.');
  const status = config.reviewsNeedApproval ? 'pending' : 'visible';
  const version = latestRelease()?.version_name ?? null;
  const existing = one('SELECT id, status FROM reviews WHERE user_id = ?', user.id);
  if (existing) {
    // Una reseña oculta por moderación no se vuelve visible sola al editarla.
    const next = existing.status === 'hidden' ? 'hidden' : status;
    run(`UPDATE reviews SET rating = ?, title = ?, body = ?, status = ?, version_name = ?, updated_at = strftime('%Y-%m-%dT%H:%M:%SZ','now') WHERE id = ?`,
      rating, title, content, next, version, existing.id);
  } else {
    run('INSERT INTO reviews(user_id, rating, title, body, status, version_name) VALUES(?, ?, ?, ?, ?, ?)', user.id, rating, title, content, status, version);
  }
  audit(user.id, 'review.save', String(rating));
  return { ok: true, status: one('SELECT status FROM reviews WHERE user_id = ?', user.id).status };
});

route('DELETE', '/api/reviews/mine', (req) => {
  checkSameOrigin(req);
  const user = requireUser(req);
  run('DELETE FROM reviews WHERE user_id = ?', user.id);
  return { ok: true };
});

// ---------- administración ----------
route('GET', '/api/admin/overview', (req) => {
  requireAdmin(req);
  return {
    releases: all(`SELECT r.*, (SELECT COUNT(*) FROM downloads d WHERE d.release_id = r.id) AS downloads
                   FROM releases r ORDER BY version_code DESC`).map((r) => ({ ...releaseView(r), published: Boolean(r.published),
      createdAt: r.created_at, signerSha256: r.signer_sha256, downloads: r.downloads })),
    reviews: all(`SELECT r.id, r.rating, r.title, r.body, r.status, r.reply, r.version_name AS versionName, r.updated_at AS updatedAt,
                  u.name AS author, u.email FROM reviews r JOIN users u ON u.id = r.user_id ORDER BY (r.status = 'pending') DESC, r.updated_at DESC`),
    users: all(`SELECT u.id, u.email, u.name, u.role, u.active, u.created_at AS createdAt,
                (SELECT COUNT(*) FROM sessions s WHERE s.user_id = u.id AND s.kind = 'device') AS devices,
                (SELECT COUNT(*) FROM downloads d WHERE d.user_id = u.id) AS downloads FROM users u ORDER BY u.created_at DESC`),
    invites: all(`SELECT rowid AS id, label, role, created_at AS createdAt, expires_at AS expiresAt, used_at AS usedAt,
                  (SELECT email FROM users WHERE id = invites.used_by) AS usedBy FROM invites ORDER BY created_at DESC LIMIT 50`),
    signer: config.expectedSigner || setting('signer_sha256'),
    limits: { maxApkMb: config.maxApkBytes / 1048576, expectedPackage: config.expectedPackage },
  };
});

route('POST', '/api/admin/releases', async (req) => {
  checkSameOrigin(req);
  return uploadApk(req, requireAdmin(req));
});

route('PATCH', '/api/admin/releases/:id', async (req, res, { id }) => {
  checkSameOrigin(req);
  const admin = requireAdmin(req);
  const body = await readJson(req, 64 * 1024);
  const release = one('SELECT * FROM releases WHERE id = ?', Number(id));
  if (!release) throw new HttpError(404, 'Versión no encontrada.');
  if (body.notes !== undefined) run('UPDATE releases SET notes = ? WHERE id = ?', text(body.notes, 4000).replace(/\r\n/g, '\n'), release.id);
  if (body.published !== undefined) {
    const publish = Boolean(body.published);
    run("UPDATE releases SET published = ?, published_at = CASE WHEN ? THEN COALESCE(published_at, strftime('%Y-%m-%dT%H:%M:%SZ','now')) ELSE published_at END WHERE id = ?",
      publish ? 1 : 0, publish ? 1 : 0, release.id);
  }
  audit(admin.id, 'release.update', `${release.version_name} ${JSON.stringify({ published: body.published, notes: body.notes !== undefined })}`);
  return { ok: true };
});

route('DELETE', '/api/admin/releases/:id', (req, res, { id }) => {
  checkSameOrigin(req);
  const admin = requireAdmin(req);
  const release = one('SELECT * FROM releases WHERE id = ?', Number(id));
  if (!release) throw new HttpError(404, 'Versión no encontrada.');
  run('DELETE FROM releases WHERE id = ?', release.id);
  fs.rm(path.join(config.apkDir, path.basename(release.file_name)), { force: true }, () => {});
  audit(admin.id, 'release.delete', release.version_name);
  return { ok: true };
});

route('PATCH', '/api/admin/reviews/:id', async (req, res, { id }) => {
  checkSameOrigin(req);
  const admin = requireAdmin(req);
  const body = await readJson(req);
  const review = one('SELECT id FROM reviews WHERE id = ?', Number(id));
  if (!review) throw new HttpError(404, 'Reseña no encontrada.');
  if (body.status !== undefined) {
    if (!['visible', 'pending', 'hidden'].includes(body.status)) throw new HttpError(400, 'Estado no válido.');
    run('UPDATE reviews SET status = ? WHERE id = ?', body.status, review.id);
  }
  if (body.reply !== undefined) run('UPDATE reviews SET reply = ? WHERE id = ?', text(body.reply, 1000), review.id);
  audit(admin.id, 'review.moderate', `${id} ${body.status ?? ''}`);
  return { ok: true };
});

route('DELETE', '/api/admin/reviews/:id', (req, res, { id }) => {
  checkSameOrigin(req);
  const admin = requireAdmin(req);
  run('DELETE FROM reviews WHERE id = ?', Number(id));
  audit(admin.id, 'review.delete', id);
  return { ok: true };
});

route('POST', '/api/admin/invites', async (req) => {
  checkSameOrigin(req);
  const admin = requireAdmin(req);
  const body = await readJson(req);
  const role = body.role === 'admin' ? 'admin' : 'user';
  const days = Math.min(Math.max(Number(body.days) || 7, 1), 30);
  const code = randomToken(18);
  run('INSERT INTO invites(code_hash, label, role, created_by, created_at, expires_at) VALUES(?, ?, ?, ?, ?, ?)',
    sha256(code), text(body.label, 80), role, admin.id, Date.now(), Date.now() + days * 86400000);
  audit(admin.id, 'invite.create', `${role} ${text(body.label, 80)}`);
  // El código solo se muestra una vez: en la base de datos se guarda su hash.
  return { link: `${config.publicUrl}/registro.html#codigo=${code}`, expiresInDays: days };
});

route('DELETE', '/api/admin/invites/:id', (req, res, { id }) => {
  checkSameOrigin(req);
  requireAdmin(req);
  run('DELETE FROM invites WHERE rowid = ? AND used_at IS NULL', Number(id));
  return { ok: true };
});

route('PATCH', '/api/admin/users/:id', async (req, res, { id }) => {
  checkSameOrigin(req);
  const admin = requireAdmin(req);
  const body = await readJson(req);
  const target = one('SELECT * FROM users WHERE id = ?', Number(id));
  if (!target) throw new HttpError(404, 'Usuario no encontrado.');
  if (target.id === admin.id && (body.active === false || body.role === 'user')) throw new HttpError(400, 'No puedes quitarte tu propio acceso.');
  if (body.active !== undefined) {
    run('UPDATE users SET active = ? WHERE id = ?', body.active ? 1 : 0, target.id);
    if (!body.active) run('DELETE FROM sessions WHERE user_id = ?', target.id);
  }
  if (body.role === 'admin' || body.role === 'user') run('UPDATE users SET role = ? WHERE id = ?', body.role, target.id);
  if (body.revokeDevices) run("DELETE FROM sessions WHERE user_id = ? AND kind = 'device'", target.id);
  audit(admin.id, 'user.update', `${target.email} ${JSON.stringify(body)}`);
  return { ok: true };
});

// Descarga real: valida la firma y la caducidad del enlace y que la cuenta siga activa.
async function serveDownload(req, res, releaseId, url) {
  const userId = url.searchParams.get('u');
  const verdict = verifyDownload(releaseId, userId, url.searchParams.get('e'), url.searchParams.get('s'));
  if (verdict !== 'ok') throw new HttpError(verdict === 'expired' ? 410 : 403, verdict === 'expired' ? 'El enlace caducó. Vuelve a pedir la descarga.' : 'Enlace no válido.');
  const user = one('SELECT id, active FROM users WHERE id = ?', Number(userId));
  if (!user?.active) throw new HttpError(403, 'Cuenta sin acceso.');
  const release = one('SELECT * FROM releases WHERE id = ? AND published = 1', Number(releaseId));
  if (!release) throw new HttpError(404, 'Versión no disponible.');
  const file = path.join(config.apkDir, path.basename(release.file_name));
  const stat = fs.statSync(file);
  if (req.method === 'GET') run('INSERT INTO downloads(user_id, release_id, via, ip) VALUES(?, ?, ?, ?)', user.id, release.id,
    String(req.headers['user-agent'] || '').startsWith('RMusic/') ? 'app' : 'web', clientIp(req));
  res.writeHead(200, {
    'Content-Type': APK_TYPE,
    'Content-Length': stat.size,
    'Content-Disposition': `attachment; filename="RMusic-${release.version_name.replace(/[^\w.\-]/g, '')}.apk"`,
    'Cache-Control': 'private, no-store',
    'X-Robots-Tag': 'noindex',
  });
  if (req.method === 'HEAD') return res.end();
  await pipeline(fs.createReadStream(file), res);
}

// ---------- archivos estáticos (solo la carpeta public/) ----------
const MIME = { '.html': 'text/html; charset=utf-8', '.css': 'text/css; charset=utf-8', '.js': 'text/javascript; charset=utf-8',
  '.svg': 'image/svg+xml', '.png': 'image/png', '.jpg': 'image/jpeg', '.webp': 'image/webp', '.ico': 'image/x-icon',
  '.json': 'application/json', '.txt': 'text/plain; charset=utf-8', '.woff2': 'font/woff2', '.webmanifest': 'application/manifest+json' };
const staticCache = new Map();

function serveStatic(req, res, pathname, status = 200) {
  let rel;
  try { rel = decodeURIComponent(pathname); } catch { return false; }
  if (rel.endsWith('/')) rel += 'index.html';
  const file = path.resolve(config.publicDir, '.' + rel);
  if (!file.startsWith(config.publicDir + path.sep) || path.basename(file).startsWith('.')) return false;
  let stat;
  try { stat = fs.statSync(file); } catch { return false; }
  if (!stat.isFile()) return false;
  const ext = path.extname(file).toLowerCase();
  const key = `${file}:${stat.mtimeMs}`;
  let entry = staticCache.get(key);
  if (!entry) {
    const body = fs.readFileSync(file);
    const compressible = /text|javascript|json|svg|manifest/.test(MIME[ext] || '');
    entry = { body, br: compressible ? zlib.brotliCompressSync(body) : null, etag: `"${sha256(body).slice(0, 20)}"` };
    staticCache.set(key, entry);
  }
  const headers = { 'Content-Type': MIME[ext] || 'application/octet-stream', ETag: entry.etag,
    'Cache-Control': ext === '.html' ? 'no-cache' : 'public, max-age=86400' };
  if (status === 200 && req.headers['if-none-match'] === entry.etag) { res.writeHead(304, headers); res.end(); return true; }
  const useBr = entry.br && /\bbr\b/.test(String(req.headers['accept-encoding'] || ''));
  const body = useBr ? entry.br : entry.body;
  res.writeHead(status, { ...headers, ...(useBr ? { 'Content-Encoding': 'br', Vary: 'Accept-Encoding' } : {}), 'Content-Length': body.length });
  res.end(req.method === 'HEAD' ? undefined : body);
  return true;
}

// ---------- servidor ----------
const server = http.createServer(async (req, res) => {
  securityHeaders(res);
  const url = new URL(req.url, 'http://local');
  try {
    if (url.pathname.startsWith('/api/')) {
      for (const r of routes) {
        if (r.method !== req.method) continue;
        const match = url.pathname.match(r.regex);
        if (!match) continue;
        const params = Object.fromEntries(r.keys.map((key, i) => [key, match[i + 1]]));
        const result = await r.handler(req, res, params);
        if (result !== undefined && !res.headersSent) sendJson(res, 200, result);
        return;
      }
      throw new HttpError(404, 'Ruta no encontrada.');
    }
    const download = url.pathname.match(/^\/dl\/(\d+)$/);
    if (download && (req.method === 'GET' || req.method === 'HEAD')) return await serveDownload(req, res, download[1], url);
    if ((req.method === 'GET' || req.method === 'HEAD') && serveStatic(req, res, url.pathname)) return;
    if (!serveStatic(req, res, '/404.html', 404)) { res.writeHead(404); res.end(); }
  } catch (error) {
    const status = error instanceof HttpError ? error.status : 500;
    if (status === 500) console.error(error);
    if (!res.headersSent) {
      if (url.pathname.startsWith('/dl/')) { res.writeHead(status, { 'Content-Type': 'text/plain; charset=utf-8' }); res.end(error.message); }
      else sendJson(res, status, { error: status === 500 ? 'Error interno del servidor.' : error.message });
    } else res.destroy();
    if (status === 413 || status === 415) req.resume();
  }
});
server.requestTimeout = 30 * 60 * 1000; // cargas grandes con conexiones lentas
server.headersTimeout = 30 * 1000;
server.listen(config.port, config.host, () => {
  console.log(`RMusic web escuchando en http://${config.host}:${config.port} (público: ${config.publicUrl})`);
  if (!all("SELECT id FROM users WHERE role = 'admin' LIMIT 1").length) console.log('Aún no hay administrador: ejecuta  npm run create-admin');
});
