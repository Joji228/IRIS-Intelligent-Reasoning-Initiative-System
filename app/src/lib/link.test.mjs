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
const realInterval = globalThis.setInterval;
globalThis.setInterval = (fn, ms = 0, ...a) => realInterval(fn, ms / 50, ...a);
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
/** What reached the engine after the sign-in, and whether it takes its time with requests. */
let asked = [];
let slow = false;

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
  /** The line died without a word (the PC slept): the browser still calls it open, and
   *  closing it takes long, because the far end never agrees. */
  die() {
    this.gone = true;
    this.close = () => (this.readyState = 2);
  }
  async send(data) {
    if (this.gone) return;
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
      this.in = await s.importKey('raw', okm.slice(0, 32), 'AES-GCM', false, ['decrypt']);
      this.out = await s.importKey('raw', okm.slice(32), 'AES-GCM', false, ['encrypt']);
      return this.say(JSON.stringify({ t: 'welcome', v: 1, epk: url(mine) }));
    }
    if (engine === 'drop') return this.close();
    if (engine === 'answer' && this.sent === 0) return this.seal({ t: 'signed_in', device: 'd' });
    const msg = JSON.parse(Buffer.from(await s.decrypt({ name: 'AES-GCM', iv: iv(m.s), additionalData: Buffer.from('c2s') }, this.in, Buffer.from(m.b, 'base64'))));
    asked.push(msg);
    if (msg.t === 'ping' && engine !== 'silent') await this.seal({ t: 'pong' });
    if (msg.t === 'req' && !slow) await this.seal({ t: 'res', id: msg.id, status: 200, body: '"ok"' });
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
  asked = [];
  slow = false;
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
  assert.equal(sockets.filter((w) => !w.gone && w.readyState < 2).length, 0, 'stopping closes every socket');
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

/** Makes the clock jump, as a sleep does. */
async function asleep(ms, run) {
  const real = Date.now;
  Date.now = () => real() + ms;
  try {
    await run();
  } finally {
    Date.now = real;
  }
}

test('back from a sleep with a dead line, it reconnects at once', () =>
  connection(async (c, opens) => {
    await c.start();
    sockets[0].die();
    await asleep(3600e3, async () => {
      c.nudge();
      await until('online again', () => opens() === 2 && c.state === 'online', 400);
    });
  }));

test('back after a minute with a dead line, it asks first and then reconnects', () =>
  connection(async (c, opens) => {
    await c.start();
    sockets[0].die();
    await asleep(60e3, async () => {
      c.nudge();
      await until('online again', () => opens() === 2 && c.state === 'online', 400); // 3 s, 50 times faster, and the handshake
    });
  }));

test('back from a sleep with a line that still works, it stays', () =>
  connection(async (c, opens) => {
    await c.start();
    await asleep(60e3, async () => {
      c.nudge();
      await wait(200);
    });
    assert.equal(opens(), 1);
    assert.equal(sockets.length, 1);
  }));

test('a message sent into a dead line after a sleep still arrives, once', () =>
  connection(async (c) => {
    await c.start();
    sockets[0].die();
    await asleep(3600e3, async () => assert.equal((await c.request('POST', '/v1/x', {})).status, 200));
    assert.equal(asked.filter((m) => m.t === 'req').length, 1);
  }));

test('a line that dies while the user is there is noticed', () =>
  connection(async (c, opens) => {
    await c.start();
    sockets[0].die();
    assert.equal((await c.request('GET', '/v1/x')).status, 200);
    assert.equal(opens(), 2);
  }));

test('a slow answer is waited for', () =>
  connection(async (c, opens) => {
    await c.start();
    slow = true;
    const answer = c.request('POST', '/v1/x', {});
    await wait(1500); // 75 s
    assert.equal(opens(), 1);
    await sockets[0].seal({ t: 'res', id: asked.find((m) => m.t === 'req').id, status: 200 });
    assert.equal((await answer).status, 200);
  }));

test('a request on a dropped connection does not wait forever', () =>
  connection(async (c) => {
    await c.start();
    slow = true;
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
