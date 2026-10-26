// Opt-in UI smoke check for the isolated verification app, with its generated test library.
const { execFile } = require('node:child_process');
const { promisify } = require('node:util');
const fs = require('node:fs/promises');
const path = require('node:path');
const assert = require('node:assert/strict');
const exec = promisify(execFile);
const adb = path.join(process.env.LOCALAPPDATA, 'Android/Sdk/platform-tools/adb.exe');
const pkg = 'io.github.mistle0108.musicplayer.verification';
const output = path.resolve(__dirname, '../android/.gradle/verification');
async function command(...args) { return (await exec(adb, ['-d', ...args], { windowsHide: true, maxBuffer: 4 * 1024 * 1024 })).stdout; }
async function screen() {
  await command('shell', 'uiautomator', 'dump', '/data/local/tmp/music-ui.xml');
  const xml = await command('shell', 'cat', '/data/local/tmp/music-ui.xml');
  assert.ok(xml.includes(`package="${pkg}"`), 'Unlock the phone and leave the verification app visible');
  return xml;
}
async function tap(label, attribute = 'text') {
  const xml = await screen();
  const nodes = [...xml.matchAll(/<node\s[^>]+>/g)].map(m => m[0]).filter(n => n.includes(`${attribute}="${label}"`));
  assert.ok(nodes.length, `Missing UI control: ${label}`);
  const box = /bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"/.exec(nodes.at(-1));
  await command('shell', 'input', 'tap', String(Math.round((+box[1] + +box[3]) / 2)), String(Math.round((+box[2] + +box[4]) / 2)));
}
async function capture(name) {
  const result = await exec(adb, ['-d', 'exec-out', 'screencap', '-p'], { encoding: 'buffer', windowsHide: true, maxBuffer: 8 * 1024 * 1024 });
  await fs.writeFile(path.join(output, name + '.png'), result.stdout);
}
async function main() {
  await fs.mkdir(output, { recursive: true });
  await command('shell', 'am', 'start', '-n', pkg + '/io.github.mistle0108.musicplayer.MainActivity');
  assert.ok((await screen()).includes('폰에 저장 1곡'));
  await capture('all-music');
  await tap('즐겨찾기');
  assert.ok((await screen()).includes('통신 중 재생 확인'));
  await capture('favorites');
  await tap('플리'); await tap('테스트 플리');
  assert.equal([...(await screen()).matchAll(/text="통신 중 재생 확인"/g)].length >= 2, true);
  await capture('playlist');
  await tap('전체 재생'); await tap('통신 중 재생 확인');
  assert.ok((await screen()).includes('지금 재생 중'));
  await capture('now-playing');
  await tap('반복 꺼짐', 'content-desc');
  assert.ok((await screen()).includes('content-desc="전체 반복"'));
  await tap('전체 반복', 'content-desc');
  assert.ok((await screen()).includes('content-desc="한 곡 반복"'));
  await tap('한 곡 반복', 'content-desc');
  const shuffled = (await screen()).includes('content-desc="셔플 켜짐"');
  await tap(shuffled ? '셔플 켜짐' : '셔플 꺼짐', 'content-desc');
  assert.ok((await screen()).includes(`content-desc="${shuffled ? '셔플 꺼짐' : '셔플 켜짐'}"`));
  await tap('일시정지', 'content-desc');
  await tap('재생 대기열 · 2곡');
  assert.equal([...(await screen()).matchAll(/text="통신 중 재생 확인"/g)].length, 2);
  await capture('queue');
  await tap('뒤로', 'content-desc'); await tap('뒤로', 'content-desc');
  await tap('PC 연동');
  assert.ok((await screen()).includes('연결 QR 스캔'));
  await capture('pc-connection');
  console.log('PHONE_FOUR_TABS_PLAYLIST_DUPLICATES_PLAYER_QUEUE_SHUFFLE_REPEAT_UI_OK');
}
main().catch(error => { console.error(error.message); process.exitCode = 1; });
