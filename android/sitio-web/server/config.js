// Configuración por variables de entorno (ver .env.example). Ningún secreto vive en el código.
import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
import { fileURLToPath } from 'node:url';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');

// Carga opcional de un archivo .env local (formato CLAVE=valor). Las variables reales tienen prioridad.
const envFile = process.env.RMUSIC_ENV_FILE || path.join(root, '.env');
if (fs.existsSync(envFile)) {
  for (const line of fs.readFileSync(envFile, 'utf8').split(/\r?\n/)) {
    const match = line.match(/^\s*([A-Z0-9_]+)\s*=\s*(.*)\s*$/);
    if (match && process.env[match[1]] === undefined) process.env[match[1]] = match[2].replace(/^["']|["']$/g, '');
  }
}

const env = (name, fallback) => (process.env[name] ?? '').trim() || fallback;

const dataDir = path.resolve(root, env('DATA_DIR', 'data'));
fs.mkdirSync(path.join(dataDir, 'apks'), { recursive: true, mode: 0o700 });
fs.mkdirSync(path.join(dataDir, 'tmp'), { recursive: true, mode: 0o700 });

// Clave HMAC de los enlaces de descarga: variable DOWNLOAD_SECRET o, si falta, un archivo
// generado una vez dentro de DATA_DIR (fuera de la carpeta pública).
function downloadSecret() {
  const fromEnv = env('DOWNLOAD_SECRET', '');
  if (fromEnv) {
    if (fromEnv.length < 32) throw new Error('DOWNLOAD_SECRET debe tener al menos 32 caracteres.');
    return fromEnv;
  }
  const file = path.join(dataDir, '.download-secret');
  if (!fs.existsSync(file)) fs.writeFileSync(file, crypto.randomBytes(48).toString('base64url'), { mode: 0o600 });
  return fs.readFileSync(file, 'utf8').trim();
}

const publicUrl = env('PUBLIC_URL', 'http://localhost:8080').replace(/\/+$/, '');

export const config = {
  root,
  publicDir: path.join(root, 'public'),
  dataDir,
  apkDir: path.join(dataDir, 'apks'),
  tmpDir: path.join(dataDir, 'tmp'),
  dbFile: path.join(dataDir, 'rmusic.db'),
  host: env('HOST', '0.0.0.0'),
  port: Number(env('PORT', '8080')),
  publicUrl,
  secureCookies: publicUrl.startsWith('https://'),
  trustProxy: env('TRUST_PROXY', '0') === '1',
  downloadSecret: downloadSecret(),
  linkTtlSeconds: Number(env('DOWNLOAD_LINK_TTL', '300')),
  maxApkBytes: Number(env('MAX_APK_MB', '300')) * 1024 * 1024,
  expectedPackage: env('EXPECTED_PACKAGE', 'com.rmusic.player'),
  // Huella SHA-256 del certificado de publicación. Si se deja vacía, se fija la de la primera APK subida.
  expectedSigner: env('EXPECTED_SIGNER_SHA256', '').toLowerCase().replace(/[^0-9a-f]/g, ''),
  allowDebugSigned: env('ALLOW_DEBUG_SIGNED', '0') === '1',
  reviewsNeedApproval: env('REVIEWS_NEED_APPROVAL', '0') === '1',
};
