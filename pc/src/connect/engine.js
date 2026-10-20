const { spawn } = require('node:child_process');
const { createInterface } = require('node:readline');
const { randomUUID } = require('node:crypto');

class Engine {
  constructor(executable, env) {
    this.pending = new Map();
    this.ready = new Promise((resolve, reject) => { this.readyResolve = resolve; this.readyReject = reject; });
    this.child = spawn(executable, [], { windowsHide: true, stdio: ['pipe', 'pipe', 'pipe'], env: { ...process.env, ...env } });
    this.child.on('error', error => this.fail(error));
    this.child.on('exit', code => this.fail(new Error(`El motor de musica termino (${code}).`)));
    createInterface({ input: this.child.stdout }).on('line', line => this.receive(line));
    createInterface({ input: this.child.stderr }).on('line', line => { if (line.trim()) console.error('[motor]', line); });
  }
  fail(error) {
    this.readyReject(error);
    for (const pending of this.pending.values()) { clearTimeout(pending.timer); pending.reject(error); }
    this.pending.clear();
  }
  receive(line) {
    if (!line.startsWith('RMUSIC_RESPONSE:')) return;
    let data;
    try { data = JSON.parse(line.slice(16)); } catch { return; }
    if (data.id === 'ready') { data.ok ? this.readyResolve() : this.readyReject(new Error(data.error)); return; }
    const pending = this.pending.get(data.id);
    if (!pending) return;
    clearTimeout(pending.timer); this.pending.delete(data.id);
    data.ok ? pending.resolve(data.result) : pending.reject(new Error(data.error || 'La fuente no respondio.'));
  }
  async call(action, payload = {}, timeout = 45000) {
    await this.ready;
    const id = randomUUID();
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        this.pending.delete(id);
        this.child.stdin.write(JSON.stringify({ id: randomUUID(), action: 'cancel-request', payload: { id } }) + '\n');
        reject(new Error('La fuente tardo demasiado.'));
      }, timeout);
      this.pending.set(id, { resolve, reject, timer });
      this.child.stdin.write(JSON.stringify({ id, action, payload }) + '\n');
    });
  }
  close() { this.child.kill(); }
}
module.exports = { Engine };
