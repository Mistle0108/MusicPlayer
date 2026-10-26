const { test } = require('node:test');
const assert = require('node:assert/strict');
const https = require('node:https');
const fs = require('node:fs/promises');
const path = require('node:path');
const os = require('node:os');
const { createHash } = require('node:crypto');
const { SyncServer } = require('../sync-server.cjs');

function request(server, route, { method = 'GET', token, body, headers = {}, ca = server.identity.cert } = {}) {
  return new Promise((resolve, reject) => {
    const payload = body === undefined ? null : JSON.stringify(body);
    const req = https.request({ hostname: server.host, port: server.port, path: route, method, ca,
      agent: false, headers: { ...(token ? { Authorization: `Bearer ${token}` } : {}),
        ...(payload ? { 'Content-Type': 'application/json', 'Content-Length': Buffer.byteLength(payload) } : {}), ...headers } }, res => {
      const chunks = [];
      res.on('data', chunk => chunks.push(chunk));
      res.on('end', () => {
        const bytes = Buffer.concat(chunks);
        resolve({ status: res.statusCode, bytes, json: res.headers['content-type']?.includes('application/json') ? JSON.parse(bytes) : null });
      });
      res.on('error', reject);
    });
    req.on('error', reject);
    req.end(payload);
  });
}

test('library sync transfers registered files, preserves playlist duplicates, rejects stale versions and supports ranges', async () => {
  const directory = await fs.mkdtemp(path.join(os.tmpdir(), 'music-library-sync-'));
  const file = path.join(directory, 'fixture.wav');
  const bytes = Buffer.from('local music fixture');
  await fs.writeFile(file, bytes);
  const library = { tracks: [{ id: 'track-one', path: file, title: '음악', artist: '가수' },
    { id: 'missing', path: path.join(directory, 'missing.mp3') }],
    playlists: [{ id: 'playlist', name: '내 플리', trackIds: ['track-one', 'track-one', 'missing'] }], favorites: ['track-one'], settings: { shuffle: true, repeat: 'one' } };
  const server = new SyncServer({ directory, getLibrary: () => library });
  try {
    await server.start('127.0.0.1');
    const invitation = JSON.parse(server.createInvite());
    const pending = (await request(server, '/api/v1/pair', { method: 'POST', body: { invite: invitation.invite, name: 'fixture' } })).json;
    await server.approve(pending.id, true);
    const { token } = (await request(server, `/api/v1/pair/${pending.id}`, { token: pending.pollSecret })).json;
    assert.equal((await request(server, '/api/v1/library')).status, 401);
    const manifest = (await request(server, '/api/v1/library', { token })).json;
    assert.equal(manifest.tracks.length, 1);
    assert.equal(JSON.stringify(manifest).includes(directory), false);
    assert.equal(manifest.tracks[0].sha256, createHash('sha256').update(bytes).digest('hex'));
    assert.deepEqual(manifest.playlists[0].trackIds, ['track-one', 'track-one']);
    assert.deepEqual(manifest.favorites, ['track-one']);
    assert.deepEqual(manifest.playback, { shuffle: true, repeat: 'one' });
    const route = `/api/v1/files/track-one?revision=${manifest.revision}`;
    assert.equal((await request(server, route)).status, 401);
    assert.deepEqual((await request(server, route, { token })).bytes, bytes);
    const range = await request(server, route, { token, headers: { Range: 'bytes=6-' } });
    assert.equal(range.status, 206); assert.deepEqual(range.bytes, bytes.subarray(6));
    assert.equal((await request(server, route, { token, headers: { Range: 'bytes=999999-' } })).status, 416);
    assert.equal((await request(server, `/api/v1/files/unknown?revision=${manifest.revision}`, { token })).status, 404);
    assert.equal((await request(server, '/api/v1/library', { token })).json.revision, manifest.revision);
    await fs.writeFile(file, Buffer.from('changed content'));
    assert.equal((await request(server, route, { token })).status, 409);
    const changed = (await request(server, '/api/v1/library', { token })).json;
    assert.notEqual(changed.revision, manifest.revision);
    assert.equal((await request(server, route, { token })).status, 404);
    library.tracks = [];
    assert.equal((await request(server, `/api/v1/files/track-one?revision=${changed.revision}`, { token })).status, 409);
    await server.revoke(Object.keys(server.identity.devices)[0]);
    assert.equal((await request(server, '/api/v1/library', { token })).status, 401);
  } finally { await server.stop(); await fs.rm(directory, { recursive: true, force: true }); }
});

test('HTTPS pairing enforces identity, approval, bounded input, revocation and expiry', { timeout: 30000 }, async t => {
  const directory = await fs.mkdtemp(path.join(os.tmpdir(), 'music-sync-test-'));
  let now = Date.now();
  const server = new SyncServer({ directory, now: () => now });
  try {
    await server.start('127.0.0.1');
    await t.test('no unauthenticated status, browser access or untrusted certificate', async () => {
      assert.equal((await request(server, '/api/v1/status')).status, 401);
      assert.equal((await request(server, '/api/v1/status', { headers: { Origin: 'https://example.com' } })).status, 403);
      await assert.rejects(request(server, '/api/v1/status', { headers: { Host: 'example.com' } }), /altnames|certificate/i);
      await assert.rejects(request(server, '/api/v1/status', { ca: null }), /self-signed|certificate/i);
    });
    let token, deviceId;
    await t.test('a one-use invitation requires explicit approval and a secret to poll', async () => {
      const invite = JSON.parse(server.createInvite());
      assert.equal(invite.fingerprint.length, 64);
      assert.equal((await request(server, '/api/v1/pair', { method: 'POST', body: { invite: 'wrong', name: 'phone' } })).status, 403);
      assert.equal((await request(server, '/api/v1/pair', { method: 'POST', body: { invite: invite.invite, name: 'x'.repeat(81) } })).status, 400);
      const pending = (await request(server, '/api/v1/pair', { method: 'POST', body: { invite: invite.invite, name: '<script>phone</script>' } })).json;
      const route = `/api/v1/pair/${pending.id}`;
      assert.equal((await request(server, route)).status, 403);
      assert.equal((await request(server, route, { token: pending.pollSecret })).json.status, 'pending');
      assert.equal((await request(server, '/api/v1/pair', { method: 'POST', body: { invite: invite.invite, name: 'replay' } })).status, 403);
      assert.throws(() => server.createInvite());
      await server.approve(pending.id, true);
      const approved = (await request(server, route, { token: pending.pollSecret })).json;
      token = approved.token; deviceId = approved.deviceId;
      assert.equal(approved.status, 'approved');
      assert.equal(approved.serverId, invite.serverId);
      assert.equal((await request(server, route, { token: pending.pollSecret })).status, 403);
      const disk = await fs.readFile(path.join(directory, 'identity.json'), 'utf8');
      assert.ok(!disk.includes(token) && !disk.includes(invite.invite) && !disk.includes(pending.pollSecret));
    });
    await t.test('authenticated downloads match size and hash; arbitrary paths do not exist', async () => {
      const status = (await request(server, '/api/v1/status', { token })).json;
      const file = await request(server, '/api/v1/test-file', { token });
      assert.equal(file.status, 200);
      assert.equal(file.bytes.length, status.test.size);
      assert.equal(createHash('sha256').update(file.bytes).digest('hex'), status.test.sha256);
      for (const route of ['/api/v1/tracks/../../library.json', '/api/v1/test-file?path=C:/Windows/win.ini', '/api/v1/%2e%2e/identity.json']) {
        assert.equal((await request(server, route, { token })).status, 404);
      }
      assert.equal((await request(server, '/api/v1/test-file', { method: 'POST', token })).status, 404);
    });
    await t.test('server identity and device survive restart; revocation rejects the old token', async () => {
      const identity = server.identity.id;
      await server.stop();
      await server.start('127.0.0.1');
      assert.equal(server.identity.id, identity);
      assert.equal((await request(server, '/api/v1/status', { token })).status, 200);
      await server.revoke(deviceId);
      assert.equal((await request(server, '/api/v1/status', { token })).status, 401);
    });
    await t.test('expired and denied invitations cannot grant access; rejection allows a new invitation', async () => {
      const expired = JSON.parse(server.createInvite());
      now += 121000;
      assert.equal((await request(server, '/api/v1/pair', { method: 'POST', body: { invite: expired.invite, name: 'phone' } })).status, 403);
      const invite = JSON.parse(server.createInvite());
      const pending = (await request(server, '/api/v1/pair', { method: 'POST', body: { invite: invite.invite, name: 'phone' } })).json;
      await server.approve(pending.id, false);
      const denied = await request(server, `/api/v1/pair/${pending.id}`, { token: pending.pollSecret });
      assert.equal(denied.json.status, 'denied');
      assert.equal(denied.json.token, undefined);
      assert.doesNotThrow(() => server.createInvite());
    });
    await t.test('pair attempts are rate limited and oversized input is rejected', async () => {
      now += 61000;
      assert.equal((await request(server, '/api/v1/pair', { method: 'POST', body: { name: 'x'.repeat(5000) } })).status, 400);
      for (let i = 0; i < 9; i++) await request(server, '/api/v1/pair', { method: 'POST', body: {} });
      assert.equal((await request(server, '/api/v1/pair', { method: 'POST', body: {} })).status, 429);
    });
  } finally {
    await server.stop();
    assert.equal(path.dirname(directory).toLowerCase(), path.resolve(os.tmpdir()).toLowerCase());
    assert.ok(path.basename(directory).startsWith('music-sync-test-'));
    await fs.rm(directory, { recursive: true, force: true });
  }
});

