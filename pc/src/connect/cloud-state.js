const fs = require('node:fs/promises');
const path = require('node:path');

const PROFILE = /^[a-z0-9][a-z0-9_-]{0,63}$/i;
const MAX_STATE_BYTES = 1024 * 1024;

function cleanProfile(value) {
  const profile = String(value || 'default').trim();
  if (!PROFILE.test(profile)) throw new Error('Perfil no válido.');
  return profile.toLowerCase();
}

function validateState(value) {
  if (!value || typeof value !== 'object' || Array.isArray(value)) throw new Error('Estado no válido.');
  const json = JSON.stringify(value);
  if (Buffer.byteLength(json) > MAX_STATE_BYTES) throw new Error('El estado compartido es demasiado grande.');
  return JSON.parse(json);
}

class SharedStateStore {
  constructor(directory) {
    this.directory = directory;
    this.queues = new Map();
  }

  file(profile) { return path.join(this.directory, `${cleanProfile(profile)}.json`); }

  async read(profile = 'default') {
    try {
      const stored = JSON.parse(await fs.readFile(this.file(profile), 'utf8'));
      return {
        revision: Number(stored.revision) || 0,
        updatedAt: stored.updatedAt || null,
        state: stored.state && typeof stored.state === 'object' ? stored.state : {}
      };
    } catch (error) {
      if (error.code !== 'ENOENT') throw error;
      return { revision: 0, updatedAt: null, state: {} };
    }
  }

  write(profile, state, expectedRevision = null) {
    const id = cleanProfile(profile);
    const previous = this.queues.get(id) || Promise.resolve();
    const next = previous.catch(() => {}).then(async () => {
      const current = await this.read(id);
      if (expectedRevision !== null && Number(expectedRevision) !== current.revision) {
        const error = new Error('El estado cambió en otro dispositivo.');
        error.code = 'REVISION_CONFLICT';
        error.current = current;
        throw error;
      }
      const record = {
        revision: current.revision + 1,
        updatedAt: new Date().toISOString(),
        state: validateState(state)
      };
      await fs.mkdir(this.directory, { recursive: true });
      const target = this.file(id);
      const temporary = `${target}.${process.pid}.tmp`;
      await fs.writeFile(temporary, JSON.stringify(record));
      await fs.rename(temporary, target);
      return record;
    });
    this.queues.set(id, next);
    return next.finally(() => { if (this.queues.get(id) === next) this.queues.delete(id); });
  }
}

module.exports = { SharedStateStore, cleanProfile, validateState, MAX_STATE_BYTES };
