const fs = require('node:fs/promises');
const { createReadStream } = require('node:fs');
const { createHash } = require('node:crypto');
const { pipeline } = require('node:stream/promises');

// Only registered local audio files enter this allowlist. Paths never cross the API.
class LibrarySync {
  constructor(getLibrary, getArtwork = value => value) {
    this.getLibrary = getLibrary;
    this.getArtwork = getArtwork;
    this.cache = new Map();
    this.snapshots = new Map();
    this.building = null;
  }

  async manifest(serverId, deviceId) {
    if (this.building) throw Object.assign(new Error('busy'), { status: 409 });
    this.building = this.build(serverId);
    try {
      const snapshot = await this.building;
      this.snapshots.set(deviceId, snapshot);
      return snapshot.public;
    } finally { this.building = null; }
  }

  async build(serverId) {
    const data = structuredClone(this.getLibrary());
    const files = new Map();
    const tracks = [];
    for (const track of data.tracks || []) {
      if (!/^[a-zA-Z0-9_-]{1,100}$/.test(track.id) || typeof track.path !== 'string' ||
          !/\.(mp3|flac|wav|m4a|aac|ogg|opus|aif|aiff|wma|alac)$/i.test(track.path)) continue;
      try {
        const stat = await fs.stat(track.path);
        if (!stat.isFile()) continue;
        const stamp = `${stat.size}:${stat.mtimeMs}:${stat.ctimeMs}`;
        let cached = this.cache.get(track.path);
        if (cached?.stamp !== stamp) {
          const hash = createHash('sha256');
          for await (const chunk of createReadStream(track.path)) hash.update(chunk);
          const after = await fs.stat(track.path);
          if (`${after.size}:${after.mtimeMs}:${after.ctimeMs}` !== stamp) continue;
          cached = { stamp, hash: hash.digest('hex') };
          this.cache.set(track.path, cached);
        }
        files.set(track.id, { path: track.path, stamp, size: stat.size, hash: cached.hash });
        tracks.push({ id: track.id, title: String(track.title || '제목 없음').slice(0, 1000),
          artist: String(track.artist || '').slice(0, 1000), album: String(track.album || '').slice(0, 1000),
          duration: Number(track.duration) || 0, size: stat.size, sha256: cached.hash,
          artwork: this.getArtwork(track.artwork) });
      } catch (error) {
        if (!['ENOENT', 'EACCES', 'EPERM', 'EBUSY'].includes(error.code)) throw error;
      }
    }
    const playlists = (data.playlists || []).map(p => ({ id: p.id, name: p.name,
      trackIds: (p.trackIds || []).filter(id => files.has(id)) }));
    const result = { version: 1, serverId, tracks, playlists,
      favorites: (data.favorites || []).filter(id => files.has(id)),
      playback: { shuffle: Boolean(data.settings?.shuffle), repeat: ['off', 'all', 'one'].includes(data.settings?.repeat) ? data.settings.repeat : 'off' } };
    result.revision = createHash('sha256').update(JSON.stringify(result)).digest('hex');
    const alive = new Set([...files.values()].map(f => f.path));
    for (const key of this.cache.keys()) if (!alive.has(key)) this.cache.delete(key);
    return { public: result, files };
  }

  async download(req, res, deviceId, id, revision) {
    const snapshot = this.snapshots.get(deviceId);
    const file = snapshot?.public.revision === revision && snapshot.files.get(id);
    if (!file) return 404;
    if (!(this.getLibrary().tracks || []).some(t => t.id === id && t.path === file.path)) return 409;
    let handle;
    try {
      handle = await fs.open(file.path, 'r');
      const stat = await handle.stat();
      if (`${stat.size}:${stat.mtimeMs}:${stat.ctimeMs}` !== file.stamp) return 409;
      let start = 0;
      if (req.headers.range) {
        const range = /^bytes=(\d+)-$/.exec(req.headers.range);
        if (!range || Number(range[1]) >= file.size) return 416;
        start = Number(range[1]);
      }
      res.writeHead(start ? 206 : 200, { 'Content-Type': 'application/octet-stream',
        'Content-Length': file.size - start, 'Accept-Ranges': 'bytes', ETag: `"${file.hash}"`,
        ...(start ? { 'Content-Range': `bytes ${start}-${file.size - 1}/${file.size}` } : {}),
        'Cache-Control': 'no-store', 'X-Content-Type-Options': 'nosniff' });
      await pipeline(handle.createReadStream({ start, autoClose: false }), res);
      return 0;
    } catch (error) {
      if (['ENOENT', 'EACCES', 'EPERM'].includes(error.code)) return 409;
      throw error;
    } finally { await handle?.close(); }
  }
}

module.exports = { LibrarySync };
