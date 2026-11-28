// Contraseñas, sesiones, enlaces firmados y límites de intentos. Solo módulos integrados de Node.
import crypto from 'node:crypto';
import { promisify } from 'node:util';
import { config } from './config.js';
import { one, run } from './db.js';

const scrypt = promisify(crypto.scrypt);
const SCRYPT = { N: 32768, r: 8, p: 1, maxmem: 96 * 1024 * 1024 };

export async function hashPassword(password) {
  const salt = crypto.randomBytes(16);
  const hash = await scrypt(password.normalize('NFKC'), salt, 32, SCRYPT);
  return `scrypt$${SCRYPT.N}$${SCRYPT.r}$${SCRYPT.p}$${salt.toString('base64url')}$${hash.toString('base64url')}`;
}

// Hash ficticio para que un correo inexistente tarde lo mismo que una contraseña errónea.
const DUMMY_HASH = 'scrypt$32768$8$1$AAAAAAAAAAAAAAAAAAAAAA$AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA';

export async function verifyPassword(password, stored) {
  const [kind, N, r, p, salt, expected] = (stored || DUMMY_HASH).split('$');
  if (kind !== 'scrypt') return false;
  const want = Buffer.from(expected, 'base64url');
  const got = await scrypt(String(password).normalize('NFKC'), Buffer.from(salt, 'base64url'), want.length,
    { N: Number(N), r: Number(r), p: Number(p), maxmem: SCRYPT.maxmem });
  return crypto.timingSafeEqual(got, want) && Boolean(stored);
}

export function passwordProblem(password) {
  if (typeof password !== 'string' || password.length < 10) return 'La contraseña debe tener al menos 10 caracteres.';
  if (password.length > 200) return 'La contraseña es demasiado larga.';
  return null;
}

export const sha256 = (value) => crypto.createHash('sha256').update(value).digest('hex');
export const randomToken = (bytes = 32) => crypto.randomBytes(bytes).toString('base64url');

const WEB_TTL = 7 * 24 * 3600 * 1000;
const DEVICE_TTL = 365 * 24 * 3600 * 1000;

export function createSession(userId, kind, device = null) {
  const token = randomToken();
  const now = Date.now();
  run('INSERT INTO sessions(token_hash, user_id, kind, device, created_at, expires_at, last_used) VALUES(?, ?, ?, ?, ?, ?, ?)',
    sha256(token), userId, kind, device, now, now + (kind === 'web' ? WEB_TTL : DEVICE_TTL), now);
  return token;
}

export function sessionUser(token, kind) {
  if (!token || token.length > 100) return null;
  const hash = sha256(token);
  const row = one(`SELECT s.expires_at, s.last_used, u.id, u.email, u.name, u.role, u.active
                   FROM sessions s JOIN users u ON u.id = s.user_id WHERE s.token_hash = ? AND s.kind = ?`, hash, kind);
  if (!row) return null;
  const now = Date.now();
  if (row.expires_at < now || !row.active) {
    run('DELETE FROM sessions WHERE token_hash = ?', hash);
    return null;
  }
  if (now - row.last_used > 3600 * 1000) run('UPDATE sessions SET last_used = ? WHERE token_hash = ?', now, hash);
  return { id: row.id, email: row.email, name: row.name, role: row.role, tokenHash: hash };
}

export function destroySession(tokenHash) {
  run('DELETE FROM sessions WHERE token_hash = ?', tokenHash);
}

// ---------- Enlaces de descarga firmados (HMAC-SHA256, caducan en minutos) ----------
const sign = (payload) => crypto.createHmac('sha256', config.downloadSecret).update(payload).digest('base64url');

export function signedDownloadPath(releaseId, userId) {
  const expires = Math.floor(Date.now() / 1000) + config.linkTtlSeconds;
  const payload = `${releaseId}.${userId}.${expires}`;
  return { path: `/dl/${releaseId}?u=${userId}&e=${expires}&s=${sign(payload)}`, expires };
}

export function verifyDownload(releaseId, userId, expires, signature) {
  if (!/^\d+$/.test(String(userId)) || !/^\d+$/.test(String(expires)) || typeof signature !== 'string') return 'invalid';
  const expected = Buffer.from(sign(`${releaseId}.${userId}.${expires}`));
  const given = Buffer.from(signature);
  if (expected.length !== given.length || !crypto.timingSafeEqual(expected, given)) return 'invalid';
  if (Number(expires) < Date.now() / 1000) return 'expired';
  return 'ok';
}

// ---------- Límite de intentos en memoria (por IP y por clave) ----------
const buckets = new Map();
export function rateLimited(key, limit, windowMs) {
  const now = Date.now();
  const bucket = buckets.get(key);
  if (!bucket || bucket.reset < now) {
    buckets.set(key, { count: 1, reset: now + windowMs });
    return false;
  }
  bucket.count += 1;
  return bucket.count > limit;
}
setInterval(() => {
  const now = Date.now();
  for (const [key, bucket] of buckets) if (bucket.reset < now) buckets.delete(key);
  run('DELETE FROM sessions WHERE expires_at < ?', now);
}, 10 * 60 * 1000).unref();
