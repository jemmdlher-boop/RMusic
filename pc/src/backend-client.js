const { spawn } = require('node:child_process');
const { randomUUID } = require('node:crypto');
const { createInterface } = require('node:readline');

class BackendClient {
  constructor(executable, environment) {
    this.pending = new Map();
    this.ready = new Promise((resolve, reject) => {
      this.resolveReady = resolve;
      this.rejectReady = reject;
    });
    this.process = spawn(executable, [], {
      windowsHide: true,
      stdio: ['pipe', 'pipe', 'pipe'],
      env: { ...process.env, ...environment }
    });
    this.process.once('error', error => this.fail(error));
    this.process.once('exit', (code, signal) => this.fail(new Error(`El motor de extensiones terminó (${code ?? signal}).`)));
    createInterface({ input: this.process.stdout }).on('line', line => this.receive(line));
    createInterface({ input: this.process.stderr }).on('line', line => {
      if (line.trim()) console.error('[extension-engine]', line);
    });
  }

  fail(error) {
    this.rejectReady(error);
    for (const { reject, timer } of this.pending.values()) {
      clearTimeout(timer);
      reject(error);
    }
    this.pending.clear();
  }

  receive(line) {
    if (!line.startsWith('RMUSIC_RESPONSE:')) return;
    let message;
    try { message = JSON.parse(line.slice('RMUSIC_RESPONSE:'.length)); }
    catch { return; }
    if (message.id === 'ready') {
      message.ok ? this.resolveReady() : this.rejectReady(new Error(message.error));
      return;
    }
    const pending = this.pending.get(message.id);
    if (!pending) return;
    clearTimeout(pending.timer);
    this.pending.delete(message.id);
    message.ok ? pending.resolve(message.result) : pending.reject(new Error(message.error || 'La extensión no respondió.'));
  }

  async call(action, payload = {}, timeoutMs = 90000) {
    await this.ready;
    if (!this.process.stdin.writable) throw new Error('El motor de extensiones no está disponible.');
    const id = randomUUID();
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        this.pending.delete(id);
        this.process.stdin.write(JSON.stringify({ id: randomUUID(), action: 'cancel-request', payload: { id } }) + '\n');
        reject(new Error('La extensión tardó demasiado en responder.'));
      }, timeoutMs);
      this.pending.set(id, { resolve, reject, timer });
      this.process.stdin.write(JSON.stringify({ id, action, payload }) + '\n');
    });
  }

  close() {
    if (!this.process.killed) this.process.kill();
  }
}

module.exports = { BackendClient };
