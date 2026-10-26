const https = require('node:https');
const os = require('node:os');
const fs = require('node:fs/promises');
const path = require('node:path');
const { execFile } = require('node:child_process');
const { promisify } = require('node:util');
const { randomBytes, randomUUID, createHash, timingSafeEqual, X509Certificate } = require('node:crypto');

const digest = value => createHash('sha256').update(value).digest('hex');
const secret = () => randomBytes(32).toString('base64url');
const matches = (value, hash) => typeof value === 'string' && value.length <= 256 &&
  typeof hash === 'string' && hash.length === 64 && timingSafeEqual(Buffer.from(digest(value)), Buffer.from(hash));
const isLan = ip => /^(10\.|192\.168\.|172\.(1[6-9]|2\d|3[01])\.)/.test(ip);
const testFile = Buffer.from('Music Player HTTPS connection test\n'.repeat(8192));
const testHash = digest(testFile);

async function listAddresses() {
  let profiles = null;
  if (process.platform === 'win32') {
    const { stdout } = await promisify(execFile)('powershell.exe', ['-NoProfile', '-NonInteractive', '-Command',
      "[Console]::OutputEncoding = [System.Text.UTF8Encoding]::new($false); Get-NetConnectionProfile | Select-Object InterfaceAlias,@{Name='Category';Expression={$_.NetworkCategory.ToString()}} | ConvertTo-Json -Compress"], { windowsHide: true, timeout: 10000 });
    const parsed = stdout.trim() ? JSON.parse(stdout) : [];
    profiles = new Map((Array.isArray(parsed) ? parsed : [parsed]).map(p => [p.InterfaceAlias, p.Category]));
  }
  return Object.entries(os.networkInterfaces()).flatMap(([name, entries]) => entries
    .filter(entry => entry.family === 'IPv4' && !entry.internal && isLan(entry.address) &&
      (!profiles || ['Private', 'DomainAuthenticated'].includes(profiles.get(name))))
    .map(entry => ({ name, address: entry.address })));
}

class SyncServer {
  constructor({ directory, protect = value => value, unprotect = value => value, now = Date.now, getLibrary = () => ({}), getArtwork = () => null }) {
    this.library = new (require('./library-sync.cjs').LibrarySync)(getLibrary, getArtwork);
    this.directory = directory;
    this.protect = protect;
    this.unprotect = unprotect;
    this.now = now;
    this.server = null;
    this.pending = null;
    this.invite = null;
    this.rates = new Map();
    this.writeQueue = Promise.resolve();
    this.transfers = new Set();
  }

  async save() {
    const snapshot = this.protect(JSON.stringify(this.identity));
    const file = path.join(this.directory, 'identity.json');
    this.writeQueue = this.writeQueue.catch(() => {}).then(async () => {
      await fs.mkdir(this.directory, { recursive: true });
      await fs.writeFile(`${file}.tmp`, snapshot, { mode: 0o600 });
      await fs.rename(`${file}.tmp`, file);
    });
    return this.writeQueue;
  }

  async start(host, port = 0) {
    if (this.server) throw new Error('이미 실행 중입니다.');
    if (!isLan(host) && host !== '127.0.0.1') throw new Error('로컬 네트워크 주소만 사용할 수 있습니다.');
    let identity;
    try {
      identity = JSON.parse(this.unprotect(await fs.readFile(path.join(this.directory, 'identity.json'), 'utf8')));
      const cert = new X509Certificate(identity.cert);
      if (!cert.checkIP(host) || Date.parse(cert.validTo) <= this.now() + 86400000 ||
          typeof identity.id !== 'string' || !identity.devices || typeof identity.key !== 'string') identity = null;
    } catch (error) {
      if (error.code !== 'ENOENT') throw new Error('연결 인증정보를 읽지 못했습니다. 기존 파일을 확인해주세요.');
    }
    if (!identity) {
      const { generate } = require('selfsigned');
      const pems = await generate([{ name: 'commonName', value: 'Music Player' }], {
        algorithm: 'sha256', keyType: 'ec', curve: 'P-256',
        notBeforeDate: new Date(this.now() - 60000),
        notAfterDate: new Date(this.now() + 365 * 86400000),
        extensions: [
          { name: 'basicConstraints', cA: false },
          { name: 'keyUsage', digitalSignature: true },
          { name: 'extKeyUsage', serverAuth: true },
          { name: 'subjectAltName', altNames: [{ type: 7, ip: host }] }
        ]
      });
      identity = { id: randomUUID(), key: pems.private, cert: pems.cert, devices: {} };
    }
    this.identity = identity;
    await this.save();
    this.host = host;
    const server = https.createServer({ key: identity.key, cert: identity.cert, minVersion: 'TLSv1.2', handshakeTimeout: 5000 },
      (req, res) => this.handle(req, res).catch(() => {
        if (!res.headersSent && !res.destroyed) this.json(res, 500, { error: 'internal_error' });
        else res.destroy();
      }));
    server.maxConnections = 16;
    server.maxHeadersCount = 30;
    server.headersTimeout = 10000;
    server.requestTimeout = 10000;
    server.keepAliveTimeout = 5000;
    server.on('error', () => {}); // Bind errors reject below; later socket failures must not crash the player.
    await new Promise((resolve, reject) => {
      server.once('error', reject);
      server.listen(port, host, () => { server.removeListener('error', reject); resolve(); });
    });
    this.server = server;
    this.port = server.address().port;
    this.invite = null;
    this.pending = null;
    this.rates.clear();
    return this.state();
  }

  async stop() {
    const server = this.server;
    this.server = null;
    this.invite = null;
    this.pending = null;
    if (server) {
      const closed = new Promise(resolve => server.close(resolve));
      server.closeAllConnections();
      await closed;
    }
    await this.writeQueue;
    this.library.snapshots.clear();
  }

  state() {
    const pending = this.pending && this.pending.expires > this.now() && this.pending.status === 'pending'
      ? { id: this.pending.id, name: this.pending.name } : null;
    return { running: Boolean(this.server), address: this.server ? `https://${this.host}:${this.port}` : '',
      pending, devices: Object.entries(this.identity?.devices || {}).map(([id, d]) => ({ id, name: d.name })) };
  }

  createInvite() {
    if (!this.server) throw new Error('먼저 서버를 켜주세요.');
    if (this.pending?.expires > this.now() && this.pending.status !== 'denied') throw new Error('현재 연결 요청을 먼저 처리해주세요.');
    this.pending = null;
    const token = secret();
    this.invite = { hash: digest(token), expires: this.now() + 120000 };
    return JSON.stringify({ type: 'music-player-pair', version: 1, url: `https://${this.host}:${this.port}`,
      serverId: this.identity.id, fingerprint: digest(new X509Certificate(this.identity.cert).raw),
      certificate: new X509Certificate(this.identity.cert).raw.toString('base64'), invite: token });
  }

  async approve(id, allowed) {
    const pending = this.pending;
    if (!pending || pending.id !== id || pending.status !== 'pending' || pending.expires <= this.now()) throw new Error('만료된 연결 요청입니다.');
    if (allowed) {
      if (Object.keys(this.identity.devices).length >= 8) throw new Error('등록된 기기를 먼저 해제해주세요.');
      pending.token = secret();
      pending.deviceId = randomUUID();
      this.identity.devices[pending.deviceId] = { name: pending.name, hash: digest(pending.token) };
      try { await this.save(); } catch (error) { delete this.identity.devices[pending.deviceId]; throw error; }
      // stop() may run while the encrypted state is being saved.
      if (this.pending !== pending || !this.server) {
        delete this.identity.devices[pending.deviceId];
        await this.save();
        throw new Error('서버가 종료되었습니다. 다시 연결해주세요.');
      }
    }
    pending.status = allowed ? 'approved' : 'denied';
  }

  async revoke(id) {
    if (!this.identity?.devices[id]) return;
    delete this.identity.devices[id];
    this.library.snapshots.delete(id);
    if (this.pending?.deviceId === id) this.pending = null;
    for (const transfer of this.transfers) if (transfer.deviceId === id) transfer.res.destroy();
    await this.save();
  }

  json(res, status, value) {
    res.writeHead(status, { 'Content-Type': 'application/json; charset=utf-8', 'Cache-Control': 'no-store',
      'X-Content-Type-Options': 'nosniff' });
    res.end(JSON.stringify(value));
  }

  async body(req) {
    if (Number(req.headers['content-length']) > 4096) throw new Error('body_limit');
    let bytes = 0;
    const chunks = [];
    for await (const chunk of req) {
      bytes += chunk.length;
      if (bytes > 4096) throw new Error('body_limit');
      chunks.push(chunk);
    }
    return JSON.parse(Buffer.concat(chunks).toString('utf8'));
  }

  async handle(req, res) {
    // Do not expose browser, proxy or arbitrary-file APIs.
    if (req.headers.origin || req.headers.host !== `${this.host}:${this.port}`) return this.json(res, 403, { error: 'forbidden' });
    const remote = req.socket.remoteAddress;
    if (remote !== '127.0.0.1' && !isLan(remote)) return this.json(res, 403, { error: 'local_only' });
    if (this.rates.size > 256) {
      for (const [key, value] of this.rates) if (value.until <= this.now()) this.rates.delete(key);
      if (this.rates.size > 256) return this.json(res, 429, { error: 'rate_limit' });
    }
    let rate = this.rates.get(remote);
    if (!rate || rate.until <= this.now()) { rate = { count: 0, pair: 0, until: this.now() + 60000 }; this.rates.set(remote, rate); }
    if (++rate.count > 3000) return this.json(res, 429, { error: 'rate_limit' });
    const route = req.url;
    const token = /^Bearer ([A-Za-z0-9_-]{43})$/.exec(req.headers.authorization || '')?.[1];
    if (route === '/api/v1/pair' && req.method === 'POST') {
      if (++rate.pair > 10) return this.json(res, 429, { error: 'rate_limit' });
      let body;
      try { body = await this.body(req); } catch { return this.json(res, 400, { error: 'invalid_request' }); }
      if (!body || !this.invite || this.invite.expires <= this.now() || !matches(body.invite, this.invite.hash)) return this.json(res, 403, { error: 'invalid_invite' });
      if (this.pending?.expires > this.now()) return this.json(res, 409, { error: 'pair_busy' });
      if (typeof body.name !== 'string' || !body.name.trim() || body.name.length > 80 || /[\x00-\x1f]/.test(body.name)) return this.json(res, 400, { error: 'invalid_name' });
      this.invite = null;
      const pollSecret = secret();
      this.pending = { id: randomUUID(), pollHash: digest(pollSecret), name: body.name.trim(), status: 'pending', expires: this.now() + 120000 };
      return this.json(res, 202, { id: this.pending.id, pollSecret });
    }
    if (/^\/api\/v1\/pair\/[a-f0-9-]{36}$/.test(route) && req.method === 'GET') {
      const pending = this.pending;
      if (!pending || route !== `/api/v1/pair/${pending.id}` || pending.expires <= this.now() || !matches(token, pending.pollHash)) return this.json(res, 403, { error: 'pair_expired' });
      if (pending.status === 'approved') {
        this.pending = null;
        return this.json(res, 200, { status: 'approved', token: pending.token, deviceId: pending.deviceId, serverId: this.identity.id });
      }
      return this.json(res, 200, { status: pending.status });
    }
    const device = Object.entries(this.identity.devices).find(([, d]) => matches(token, d.hash));
    if (!device) return this.json(res, 401, { error: 'unauthorized' });
    if (route === '/api/v1/status' && req.method === 'GET') return this.json(res, 200, {
      version: 1, serverId: this.identity.id, capabilities: ['connection-test', 'library-sync'], test: { size: testFile.length, sha256: testHash }
    });
    if (route === '/api/v1/library' && req.method === 'GET') {
      try { return this.json(res, 200, await this.library.manifest(this.identity.id, device[0])); }
      catch (error) { if (error.status === 409) return this.json(res, 409, { error: 'sync_busy' }); throw error; }
    }
    const music = /^\/api\/v1\/files\/([a-zA-Z0-9_-]{1,100})\?revision=([a-f0-9]{64})$/.exec(route);
    if (music && req.method === 'GET') {
      if (this.transfers.size >= 2) return this.json(res, 429, { error: 'transfer_limit' });
      const transfer = { deviceId: device[0], res };
      this.transfers.add(transfer);
      res.once('close', () => this.transfers.delete(transfer));
      try {
        const status = await this.library.download(req, res, device[0], music[1], music[2]);
        if (status) this.json(res, status, { error: status === 409 ? 'library_changed' : 'file_unavailable' });
      } finally { this.transfers.delete(transfer); }
      return;
    }
    if (route === '/api/v1/test-file' && req.method === 'GET') {
      if (this.transfers.size >= 2) return this.json(res, 429, { error: 'transfer_limit' });
      const transfer = { deviceId: device[0], res };
      this.transfers.add(transfer);
      res.once('close', () => this.transfers.delete(transfer));
      res.writeHead(200, { 'Content-Type': 'application/octet-stream', 'Content-Length': testFile.length,
        'Cache-Control': 'no-store', 'X-Content-Type-Options': 'nosniff' });
      return res.end(testFile);
    }
    return this.json(res, 404, { error: 'not_found' });
  }
}

module.exports = { SyncServer, listAddresses };
