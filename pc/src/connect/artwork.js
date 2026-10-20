const fs = require('node:fs/promises');
const path = require('node:path');
const crypto = require('node:crypto');
const sharp = require('sharp');

class ArtworkService {
  constructor(directory, request = fetch) { this.directory = directory; this.request = request; this.pending = new Map(); }
  get(url) {
    const key = crypto.createHash('sha256').update('v2:' + url).digest('hex');
    if (!this.pending.has(key)) this.pending.set(key, this.load(url, key).finally(() => this.pending.delete(key)));
    return this.pending.get(key);
  }
  async load(url, key) {
    const file = path.join(this.directory, `${key}.jpg`);
    const meta = path.join(this.directory, `${key}.json`);
    try { await fs.access(file); return JSON.parse(await fs.readFile(meta, 'utf8')); } catch {}
    const response = await this.request(url, { signal: AbortSignal.timeout(8000) });
    if (!response.ok) throw new Error('Portada no disponible.');
    const buffer = Buffer.from(await response.arrayBuffer());
    if (buffer.length > 12 * 1024 * 1024) throw new Error('Portada demasiado grande.');
    const pixels = await sharp(buffer).resize(40, 40, { fit: 'cover' }).removeAlpha().raw().toBuffer();
    const bins = new Map();
    for (let i = 0; i < pixels.length; i += 3) {
      const values = [pixels[i], pixels[i + 1], pixels[i + 2]];
      const maximum = Math.max(...values), minimum = Math.min(...values);
      if (maximum < 55 || maximum - minimum < 25) continue;
      const bin = values.map(n => Math.floor(n / 32)).join(',');
      const weight = (maximum - minimum) / 255;
      const entry = bins.get(bin) || { weight: 0, r: 0, g: 0, b: 0 };
      entry.weight += weight; entry.r += values[0] * weight; entry.g += values[1] * weight; entry.b += values[2] * weight;
      bins.set(bin, entry);
    }
    const best = [...bins.values()].sort((a, b) => b.weight - a.weight)[0];
    const rgb = best ? { r: Math.round(best.r / best.weight), g: Math.round(best.g / best.weight), b: Math.round(best.b / best.weight) } : { r: 120, g: 145, b: 155 };
    const accent = '0x' + [rgb.r, rgb.g, rgb.b].map(n => Math.max(65, Math.min(210, n)).toString(16).padStart(2, '0')).join('') + 'ff';
    await fs.mkdir(this.directory, { recursive: true });
    await sharp(buffer).resize(960, 540, { fit: 'cover' }).blur(45).modulate({ brightness: 0.65, saturation: 0.65 }).jpeg({ quality: 82 }).toFile(file);
    const result = { key, accent };
    await fs.writeFile(meta, JSON.stringify(result));
    return result;
  }
}
module.exports = { ArtworkService };
