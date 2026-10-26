// Opt-in real-device check. Build both debug APKs and connect one USB-debugging phone first.
// Uses an isolated PC profile and separate Android test preferences; never logs invitations/tokens.
const { _electron: electron } = require('playwright');
const { spawn, execFile } = require('node:child_process');
const { promisify } = require('node:util');
const fs = require('node:fs/promises');
const os = require('node:os');
const path = require('node:path');
const { pathToFileURL } = require('node:url');
const assert = require('node:assert/strict');
const root = path.resolve(__dirname, '..');
// Build with -Pverification=true first: the companion test package never touches the personal app's data.
const phonePackage = 'io.github.mistle0108.musicplayer.verification';
const adb = path.join(process.env.ANDROID_HOME || path.join(process.env.LOCALAPPDATA, 'Android', 'Sdk'), 'platform-tools', 'adb.exe');
const exec = promisify(execFile);

async function until(operation, predicate, timeout = 20000, label = 'connection') {
  const deadline = Date.now() + timeout;
  do {
    const value = await operation();
    if (predicate(value)) return value;
    await new Promise(resolve => setTimeout(resolve, 250));
  } while (Date.now() < deadline);
  throw new Error(`Timed out waiting for ${label}. Check the private-network firewall rule and phone Wi-Fi.`);
}

async function main() {
  for (const apk of ['app/build/outputs/apk/debug/app-debug.apk', 'app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk']) {
    await exec(adb, ['-d', 'install', '-r', path.join(root, 'android', apk)], { windowsHide: true });
  }
  const api = (await exec(adb, ['-d', 'shell', 'getprop', 'ro.build.version.sdk'], { windowsHide: true })).stdout.trim();
  if (Number(api) >= 37) await exec(adb, ['-d', 'shell', 'pm', 'grant', phonePackage, 'android.permission.ACCESS_LOCAL_NETWORK'], { windowsHide: true });
  const profile = await fs.mkdtemp(path.join(os.tmpdir(), 'music-phone-check-'));
  let instance, child;
  try {
    const wav = Buffer.alloc(44 + 22050 * 2 * 180);
    wav.write('RIFF'); wav.writeUInt32LE(wav.length - 8, 4); wav.write('WAVEfmt ', 8);
    wav.writeUInt32LE(16, 16); wav.writeUInt16LE(1, 20); wav.writeUInt16LE(1, 22);
    wav.writeUInt32LE(22050, 24); wav.writeUInt32LE(44100, 28); wav.writeUInt16LE(2, 32); wav.writeUInt16LE(16, 34);
    wav.write('data', 36); wav.writeUInt32LE(wav.length - 44, 40);
    const audioFile = path.join(profile, 'playback-check.wav');
    await fs.writeFile(audioFile, wav);
    await fs.writeFile(path.join(profile, 'library.json'), JSON.stringify({ tracks: [{ id: 'connection-check',
      path: audioFile, url: pathToFileURL(audioFile).href, title: '통신 중 재생 확인', artist: '테스트', album: '테스트',
      duration: 180, format: 'WAV', artwork: '', addedAt: 1 }],
      playlists: [{ id: 'fixture-playlist', name: '테스트 플리', trackIds: ['connection-check', 'connection-check'] }],
      favorites: ['connection-check'], settings: {} }), 'utf8');
    instance = await electron.launch({ args: [root], env: { ...process.env, MUSIC_PLAYER_TEST_DATA: profile } });
    const page = await instance.firstWindow();
    const errors = [];
    page.on('pageerror', error => errors.push(error.message));
    await page.locator('.track-row').dblclick();
    await page.waitForFunction(() => !document.querySelector('audio').paused && document.querySelector('audio').currentTime > .1);
    console.log('PC_PLAYBACK_READY');
    const settingsOpened = instance.waitForEvent('window');
    await page.locator('#open-settings').click();
    const settings = await settingsOpened;
    settings.on('pageerror', error => errors.push(error.message));
    await settings.locator('#sync-tab').click();
    await settings.locator('#sync-start').waitFor({ state: 'visible' });
    await until(() => settings.locator('#sync-start').isEnabled(), Boolean, 20000, 'private network addresses');
    await settings.locator('#sync-start').click();
    await until(() => settings.evaluate(() => window.player.syncState()), state => {
      if (state.error) throw new Error('PC server: ' + state.error);
      return state.running;
    }, 20000, 'HTTPS server start');
    console.log('PC_TLS_SERVER_READY');
    await settings.locator('#sync-invite').click();
    await settings.locator('#sync-qr').waitFor({ state: 'visible' });
    const invitation = await settings.locator('#sync-payload').inputValue();
    const qrBox = await settings.locator('#sync-qr').boundingBox();
    const viewport = await settings.evaluate(() => ({ width: innerWidth, height: innerHeight }));
    assert.ok(qrBox.width >= 350 && qrBox.height >= 350);
    assert.ok(Math.abs(qrBox.width - qrBox.height) < 0.1);
    assert.ok(qrBox.x >= 0 && qrBox.y >= 0 && qrBox.x + qrBox.width <= viewport.width && qrBox.y + qrBox.height <= viewport.height);
    const qrImage = await settings.locator('#sync-qr').screenshot();
    const verification = path.join(root, 'android', '.gradle', 'verification');
    await fs.mkdir(verification, { recursive: true });
    await fs.writeFile(path.join(verification, 'qr-display.png'), qrImage);
    const qrPng = qrImage.toString('base64');
    await settings.locator('#sync-qr-close').click();
    await settings.locator('#sync-copy').click();
    assert.equal(await settings.evaluate(async () => (await navigator.clipboard.readText()) === document.querySelector('#sync-payload').value), true);
    await settings.locator('#sync-show-qr').click();
    const { generate } = require('selfsigned');
    const unrelated = await generate([{ name: 'commonName', value: 'Unrelated test PC' }], { keyType: 'ec', algorithm: 'sha256' });
    const unrelatedCertificate = new (require('node:crypto').X509Certificate)(unrelated.cert).raw.toString('base64');
    let instrumentOutput = '';
    let finished = false;
    const instrument = new Promise((resolve, reject) => {
      // No host shell. Quote for adb's remote shell without logging the short-lived payload.
      const quoted = "'" + invitation.replace(/'/g, "'\\''") + "'";
      child = spawn(adb, ['-d', 'shell', 'am', 'instrument', '-w', '-e', 'pairing', quoted,
        '-e', 'class', 'io.github.mistle0108.musicplayer.ConnectionTest',
        '-e', 'unrelatedCertificate', unrelatedCertificate,
        '-e', 'qrPng', qrPng,
        phonePackage + '.test/androidx.test.runner.AndroidJUnitRunner'], { windowsHide: true });
      child.stdout.on('data', data => { instrumentOutput += data.toString(); });
      child.stderr.on('data', data => { instrumentOutput += data.toString(); });
      child.on('error', reject);
      child.on('close', code => { finished = true; resolve(code); });
    });
    instrument.catch(() => {});
    const pending = await until(() => settings.evaluate(() => window.player.syncState()), state => {
      if (finished && !state.pending) throw new Error('Phone instrumentation failed before requesting approval: ' + instrumentOutput.replace(/\{[^\n]+\}/g, '[redacted]'));
      return Boolean(state.pending);
    }, 20000, 'phone pairing request');
    assert.ok(pending.pending.name);
    await settings.locator('#sync-approve').click();
    const exit = await instrument;
    assert.equal(exit, 0);
    if (!/OK \(3 tests\)/.test(instrumentOutput)) throw new Error('Phone verification failed: ' + instrumentOutput);
    const audio = await page.locator('audio').evaluate(element => ({ paused: element.paused, time: element.currentTime, error: element.error?.code }));
    assert.equal(audio.paused, false);
    assert.ok(audio.time > 1);
    assert.equal(audio.error, undefined);
    assert.deepEqual(errors, []);
    await settings.locator('#sync-stop').click();
    await until(() => settings.evaluate(() => window.player.syncState()), state => !state.running);
    assert.equal(await page.locator('audio').evaluate(element => element.paused), false);
    console.log('PHONE_LAN_TLS_PAIR_DOWNLOAD_PERSIST_PIN_REJECTION_OK');
    console.log('DISPLAYED_QR_DECODE_AND_MANUAL_INPUT_VALIDATION_OK');
    console.log('PC_PLAYBACK_AND_RENDERER_DURING_TRANSFER_OK');
    console.log('SERVER_STOP_WITHOUT_STOPPING_PLAYBACK_OK');
    console.log('OFFLINE_MUSIC_LIBRARY_QUEUE_AND_NOTIFICATION_ACTIONS_OK');
  } finally {
    if (child && !child.killed) child.kill();
    if (instance) await instance.close();
    assert.equal(path.dirname(profile).toLowerCase(), path.resolve(os.tmpdir()).toLowerCase());
    assert.ok(path.basename(profile).startsWith('music-phone-check-'));
    await fs.rm(profile, { recursive: true, force: true });
  }
  await exec(adb, ['-d', 'shell', 'am', 'start', '-n', phonePackage + '/io.github.mistle0108.musicplayer.MainActivity'], { windowsHide: true });
}

main().catch(error => { console.error(error.message); process.exitCode = 1; });
