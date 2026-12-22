// Run with: npm test
// The web app's relay connection against a fake relay and engine: no network, no real keys.
// link.ts is compiled first because Node alone can't run its constructor shorthand.

import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { webcrypto as wc } from 'node:crypto';
import ts from 'typescript';

// All of link.ts's waits run 50 times faster (20 s becomes 0.4 s).
const realTimeout = globalThis.setTimeout;
globalThis.setTimeout = (fn, ms = 0, ...a) => realTimeout(fn, ms / 50, ...a);
const wait = (ms) => new Promise((r) => realTimeout(r, ms));
const until = async (what, ok, ms = 3000) => {
  for (const end = Date.now() + ms; Date.now() < end; await wait(5)) if (ok()) return;
  assert.fail(`never happened: ${what}`);
};

const ECDH = { name: 'ECDH', namedCurve: 'P-256' };
const s = wc.subtle;
const raw = async (k) => new Uint8Array(await s.exportKey('raw', k));
const url = (b) => Buffer.from(b).toString('base64url');
const identity = await s.generateKey(ECDH, true, ['deriveBits']);
const key = url(await raw(identity.publicKey));
const iv = (n) => {
  const b = new Uint8Array(12);
  new DataView(b.buffer).setBigUint64(4, BigInt(n));
  return b;
};

/** What the engine does with the next sign-ins: answer, drop the line, or say nothing. */
let engine = 'answer';
/** Whether the engine is connected to the relay. */
let serverOnline = true;
let sockets = [];

class FakeSocket {
  static OPEN = 1;
  readyState = 0;
  sent = 0;
  constructor() {
    sockets.push(this);
    realTimeout(() => {
      if (this.readyState !== 0) return;
      this.readyState = 1;
      this.onopen?.();
    }, 1);
  }
  say(text) {
    if (this.readyState === 1) this.onmessage?.({ data: text });
  }
  close() {
    if (this.readyState === 3) return;
    this.readyState = 3;
    realTimeout(() => this.onclose?.(), 1);
  }
  async send(data) {
    const m = JSON.parse(data);
    if (!serverOnline) return this.say('{"relay":"offline"}');
    if (m.t === 'hello') {
      const eph = await s.generateKey(ECDH, true, ['deriveBits']);
      const [mine, theirs] = [await raw(eph.publicKey), new Uint8Array(Buffer.from(m.epk, 'base64url'))];
      const pub = await s.importKey('raw', theirs, ECDH, false, []);
      const dh = async (k) => Buffer.from(await s.deriveBits({ name: 'ECDH', public: pub }, k, 256));
      const ikm = Buffer.concat([await dh(identity.privateKey), await dh(eph.privateKey)]);
      const hkdf = await s.importKey('raw', ikm, 'HKDF', false, ['deriveBits']);
      const info = Buffer.concat([theirs, mine]);
      const okm = await s.deriveBits({ name: 'HKDF', hash: 'SHA-256', salt: Buffer.from('iris-link-v1'), info }, hkdf, 512);
      this.out = await s.importKey('raw', okm.slice(32), 'AES-GCM', false, ['encrypt']);
      return this.say(JSON.stringify({ t: 'welcome', v: 1, epk: url(mine) }));
    }
    if (engine === 'drop') return this.close();
    if (engine === 'answer' && this.sent === 0) await this.seal({ t: 'signed_in', device: 'd' });
  }
  async seal(msg) {
    const n = ++this.sent;
    const ct = await s.encrypt({ name: 'AES-GCM', iv: iv(n), additionalData: Buffer.from('s2c') }, this.out, Buffer.from(JSON.stringify(msg)));
    this.say(JSON.stringify({ s: n, b: Buffer.from(ct).toString('base64') }));
  }
}
globalThis.WebSocket = FakeSocket;

const js = ts.transpileModule(readFileSync(new URL('./link.ts', import.meta.url), 'utf8'), {
  compilerOptions: { target: 'ES2022', module: 'ESNext' },
}).outputText;
const { LinkConnection, signInOnce } = await import(`data:text/javascript;base64,${Buffer.from(js).toString('base64')}`);

const open = () => sockets.filter((w) => w.readyState < 2).length;
async function connection(run) {
  sockets = [];
  engine = 'answer';
  serverOnline = true;
  const c = new LinkConnection({ relay: 'https://relay.example', key, token: 't', device: 'd' });
  let opens = 0;
  c.onOpen = () => opens++;
  try {
    await run(c, () => opens);
  } finally {
    c.stop();
  }
  await wait(20);
  assert.equal(open(), 0, 'stopping closes every socket');
}

test('signs in, and comes back after the connection drops', () =>
  connection(async (c, opens) => {
    await c.start();
    assert.equal(c.state, 'online');
    sockets[0].close();
    await until('online again', () => opens() === 2 && c.state === 'online');
    assert.equal(open(), 1);
  }));

test('a connection that drops during sign-in is tried again', () =>
  connection(async (c) => {
    engine = 'drop';
    c.start().catch(() => {});
    await until('a second try', () => sockets.length >= 2);
    engine = 'answer';
    await until('online', () => c.state === 'online');
    assert.equal(open(), 1);
  }));

test('a sign-in nobody answers is given up and tried again', () =>
  connection(async (c) => {
    engine = 'silent';
    c.start().catch(() => {});
    await until('the first socket', () => sockets.length === 1);
    engine = 'silent';
    await until('a second try', () => sockets.length >= 2);
    engine = 'answer';
    await until('online', () => c.state === 'online');
    assert.equal(open(), 1);
  }));

test('while the server is away one socket is kept, and it brings the app back at once', () =>
  connection(async (c) => {
    serverOnline = false;
    c.start().catch(() => {});
    await until('several tries', () => sockets.length >= 5);
    await until('server-offline', () => c.state === 'server-offline');
    assert.ok(open() <= 1, `${open()} sockets open`);
    serverOnline = true;
    sockets.at(-1).say('{"relay":"online"}');
    await until('online', () => c.state === 'online', 150);
    assert.equal(open(), 1);
  }));

test('waking the app in the middle of a connection leaves one connection, not two', () =>
  connection(async (c, opens) => {
    c.start().catch(() => {});
    c.nudge();
    c.nudge();
    await until('online', () => c.state === 'online');
    await wait(100);
    assert.equal(opens(), 1);
    assert.equal(open(), 1);
  }));

test('a request on a dropped connection does not wait forever', () =>
  connection(async (c) => {
    await c.start();
    const answer = c.request('POST', '/v1/x', {});
    sockets[0].close();
    assert.equal((await answer).status, 0);
  }));

test('the sign-in screen gets a clear error and leaves no socket behind', async () => {
  sockets = [];
  engine = 'drop';
  serverOnline = true;
  const msg = { t: 'pair', code: 'X', name: 'n' };
  await assert.rejects(signInOnce('https://relay.example', key, msg), /dropped while signing in/);
  serverOnline = false;
  await assert.rejects(signInOnce('https://relay.example', key, msg), /isn't connected right now/);
  await wait(20);
  assert.equal(open(), 0);
});
