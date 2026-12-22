// I.R.I.S. Link, the app's side: reaching the engine through the relay with
// every message sealed end to end (the protocol is described in
// crates/engine/src/link.rs). Used by the web app and the phone app; the
// desktop app talks to the engine directly.

import type { IrisEvent } from './types';

const subtle = globalThis.crypto?.subtle;
const enc = new TextEncoder();
const dec = new TextDecoder();
const ECDH = { name: 'ECDH', namedCurve: 'P-256' } as const;

function b64urlEncode(bytes: Uint8Array): string {
  let s = '';
  for (const b of bytes) s += String.fromCharCode(b);
  return btoa(s).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}
function b64Encode(bytes: Uint8Array): string {
  let s = '';
  for (let i = 0; i < bytes.length; i += 0x8000) s += String.fromCharCode(...bytes.subarray(i, i + 0x8000));
  return btoa(s);
}
function b64Decode(s: string): Uint8Array<ArrayBuffer> {
  const bin = atob(s.replace(/-/g, '+').replace(/_/g, '/'));
  const out = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
  return out;
}
const concat = (a: Uint8Array, b: Uint8Array) => {
  const out = new Uint8Array(a.length + b.length);
  out.set(a);
  out.set(b, a.length);
  return out;
};
const nonce = (n: number) => {
  const iv = new Uint8Array(12);
  new DataView(iv.buffer).setBigUint64(4, BigInt(n));
  return iv;
};

/** What this browser remembers about its pairing. */
export interface LinkCredentials {
  /** The relay's address (https://…). */
  relay: string;
  /** The engine's public key (base64url), pinned at pairing. */
  key: string;
  /** This device's token. */
  token: string;
  device: string;
}

export interface LinkResponse {
  status: number;
  body?: string;
  b64?: string;
  ct?: string;
}

export type LinkState = 'connecting' | 'online' | 'server-offline' | 'offline';

type SignIn =
  | { t: 'auth'; token: string }
  | { t: 'pair'; code: string; name: string }
  | { t: 'login'; user: string; password: string; name: string };

const CONNECTION_LOST = 'connection lost';
/** The relay didn't pick up in this long: it can't be reached. */
const OPEN_TIMEOUT = 15_000;
/** The engine checks a password slowly on purpose, but never this slowly. */
const SIGN_IN_TIMEOUT = 20_000;
/** Nothing heard for this long: worth a look when the user comes back. */
const QUIET = 3000;
/** Longer than two pings: the page or the computer was asleep. */
const LONG_QUIET = 45_000;
/** So long that the line is surely gone. */
const DEAD_QUIET = 100_000;

/** One sealed session (a fresh one after every reconnect). */
class Session {
  private sent = 0;
  private received = 0;
  private waiters = new Map<number, (r: LinkResponse) => void>();
  private nextId = 0;
  private pendingSignIn: ((m: any) => void) | null = null;
  private dead = false;
  /** Waiting for a sign of life. */
  private listeners: ((alive: boolean) => void)[] = [];
  /** When anything last came in, and whether something did since the last ping. */
  heard = Date.now();
  answered = true;
  onEvent: (e: IrisEvent) => void = () => {};

  private constructor(
    readonly ws: WebSocket,
    private sendKey: CryptoKey,
    private recvKey: CryptoKey,
  ) {}

  /**
   * Opens the socket and does the handshake with the engine `key`. The caller gets the
   * socket at once (`onSocket`) and closes it, also when this fails.
   */
  static async open(
    relay: string,
    key: string,
    onRelay: (m: { relay: string }) => void,
    onSocket: (ws: WebSocket) => void,
  ): Promise<Session> {
    if (!subtle) throw new Error('This browser has no WebCrypto (an https page is needed).');
    const ws = new WebSocket(`${relay.replace(/^http/, 'ws').replace(/\/$/, '')}/link/client`);
    onSocket(ws);
    const first = new Promise<string>((resolve, reject) => {
      ws.onmessage = (m) => {
        const text = String(m.data);
        if (text.startsWith('{"relay"')) {
          const r = JSON.parse(text);
          onRelay(r);
          if (r.relay === 'offline') reject(new Error('server-offline'));
          return;
        }
        resolve(text);
      };
      ws.onerror = ws.onclose = () => reject(new Error('offline'));
    });
    first.catch(() => {}); // it may fail before anything waits for it
    const within = <T>(ms: number, what: string, p: Promise<T>) => {
      let timer: ReturnType<typeof setTimeout>;
      const late = new Promise<never>((_, reject) => (timer = setTimeout(() => reject(new Error(what)), ms)));
      return Promise.race([p, late]).finally(() => clearTimeout(timer));
    };
    const opened = new Promise<void>((resolve) => (ws.onopen = () => resolve()));
    // `first` only settles before the socket opens if it failed.
    await within(OPEN_TIMEOUT, 'offline', Promise.race([opened, first]));

    const mine = await subtle.generateKey(ECDH, true, ['deriveBits']);
    const myPub = new Uint8Array(await subtle.exportKey('raw', mine.publicKey));
    ws.send(JSON.stringify({ t: 'hello', v: 1, epk: b64urlEncode(myPub) }));
    const welcome = JSON.parse(await within(10_000, 'server-offline', first));
    if (welcome.t !== 'welcome') throw new Error('unexpected reply from the engine');
    const eph = b64Decode(welcome.epk);

    const dh = async (raw: Uint8Array<ArrayBuffer>) => {
      const pub = await subtle.importKey('raw', raw, ECDH, false, []);
      return new Uint8Array(await subtle.deriveBits({ name: 'ECDH', public: pub }, mine.privateKey, 256));
    };
    const ikm = concat(await dh(b64Decode(key)), await dh(eph));
    const hkdf = await subtle.importKey('raw', ikm, 'HKDF', false, ['deriveBits']);
    const okm = new Uint8Array(
      await subtle.deriveBits(
        { name: 'HKDF', hash: 'SHA-256', salt: enc.encode('iris-link-v1'), info: concat(myPub, eph) },
        hkdf,
        512,
      ),
    );
    const aes = (bytes: Uint8Array<ArrayBuffer>) => subtle.importKey('raw', bytes, 'AES-GCM', false, ['encrypt', 'decrypt']);
    const session = new Session(ws, await aes(okm.slice(0, 32)), await aes(okm.slice(32)));
    ws.onmessage = (m) => {
      const text = String(m.data);
      if (text.startsWith('{"relay"')) return onRelay(JSON.parse(text));
      session.sawLife(true);
      void session.receive(text);
    };
    // From here on a dropped connection fails whatever is waiting, the sign-in included.
    ws.onerror = null;
    ws.onclose = () => session.abort();
    if (ws.readyState !== WebSocket.OPEN) throw new Error('offline'); // it dropped during the handshake
    return session;
  }

  // Frames are sealed one at a time, so counters go out in order.
  private chain: Promise<void> = Promise.resolve();
  send(msg: object): Promise<void> {
    this.chain = this.chain.then(async () => {
      const n = ++this.sent;
      const ct = await subtle.encrypt(
        { name: 'AES-GCM', iv: nonce(n), additionalData: enc.encode('c2s') },
        this.sendKey,
        enc.encode(JSON.stringify(msg)),
      );
      if (this.ws.readyState === WebSocket.OPEN) this.ws.send(JSON.stringify({ s: n, b: b64Encode(new Uint8Array(ct)) }));
    });
    return this.chain;
  }

  private opening: Promise<void> = Promise.resolve();
  private receive(frame: string) {
    // Decrypt in arrival order (counters must go up).
    this.opening = this.opening.then(async () => {
      let msg: any;
      try {
        const f = JSON.parse(frame);
        if (typeof f.s !== 'number' || f.s <= this.received) return;
        const pt = await subtle.decrypt(
          { name: 'AES-GCM', iv: nonce(f.s), additionalData: enc.encode('s2c') },
          this.recvKey,
          b64Decode(f.b),
        );
        this.received = f.s;
        msg = JSON.parse(dec.decode(pt));
      } catch {
        this.ws.close();
        return;
      }
      if (msg.t === 'res') {
        this.waiters.get(msg.id)?.(msg);
        this.waiters.delete(msg.id);
      } else if (msg.t === 'ev') {
        this.onEvent(msg.e);
      } else if (msg.t === 'revoked') {
        // This device was removed on the server: hang up. The reconnect signs in again,
        // is refused, and sends the app back to its sign-in screen with the reason.
        this.ws.close();
      } else if (msg.t === 'signed_in' || msg.t === 'error') {
        this.pendingSignIn?.(msg);
        this.pendingSignIn = null;
      }
    });
  }

  signIn(msg: SignIn): Promise<{ t: 'signed_in'; device: string; token?: string } | { t: 'error'; error: string }> {
    return new Promise((resolve) => {
      const lost = { t: 'error', error: CONNECTION_LOST } as const;
      if (this.dead) return resolve(lost);
      const timer = setTimeout(() => {
        this.pendingSignIn = null;
        resolve(lost);
      }, SIGN_IN_TIMEOUT);
      this.pendingSignIn = (m) => {
        clearTimeout(timer);
        resolve(m);
      };
      void this.send(msg);
    });
  }

  private sawLife(alive: boolean) {
    if (alive) {
      this.heard = Date.now();
      this.answered = true;
    }
    for (const l of this.listeners.splice(0)) l(alive);
  }

  /** Asks the engine for a sign of life. */
  ping() {
    this.answered = false;
    void this.send({ t: 'ping' });
  }

  /** Whether anything comes back within `ms`: a browser can call a line open long after it died. */
  alive(ms: number): Promise<boolean> {
    if (this.dead || this.ws.readyState !== WebSocket.OPEN) return Promise.resolve(false);
    return new Promise((resolve) => {
      const timer = setTimeout(() => resolve(false), ms);
      this.listeners.push((alive) => {
        clearTimeout(timer);
        resolve(alive);
      });
      this.ping();
    });
  }

  /** Requests are waiting for their answers. */
  get busy() {
    return this.waiters.size > 0;
  }

  request(method: string, path: string, body?: unknown): Promise<LinkResponse> {
    const id = ++this.nextId;
    return new Promise((resolve) => {
      if (this.dead) return resolve({ status: 0, body: CONNECTION_LOST });
      this.waiters.set(id, resolve);
      void this.send({ t: 'req', id, method, path, body: body === undefined ? null : body });
    });
  }

  /** Fails everything still waiting (the connection dropped). */
  abort() {
    this.dead = true;
    for (const w of this.waiters.values()) w({ status: 0, body: CONNECTION_LOST });
    this.waiters.clear();
    this.sawLife(false);
    this.pendingSignIn?.({ t: 'error', error: CONNECTION_LOST });
    this.pendingSignIn = null;
  }
}

/** Opens a session and signs in once; used by the sign-in screen. */
export async function signInOnce(relay: string, key: string, msg: SignIn): Promise<LinkCredentials> {
  let serverAway = false;
  let session: Session;
  let ws: WebSocket | undefined;
  try {
    session = await Session.open(relay, key, (r) => (serverAway ||= r.relay === 'offline'), (s) => (ws = s));
  } catch (e) {
    ws?.close();
    throw new Error(
      (e as Error).message === 'server-offline' || serverAway
        ? "Your server isn't connected right now. Check that it's on and Remote access is turned on."
        : (e as Error).message === 'offline'
          ? "Can't reach the relay. Check your internet connection."
          : (e as Error).message,
    );
  }
  try {
    const res = await session.signIn(msg);
    if (res.t === 'error') {
      throw new Error(res.error === CONNECTION_LOST ? 'The connection dropped while signing in. Try again.' : res.error);
    }
    const token = res.token ?? (msg.t === 'auth' ? msg.token : '');
    return { relay, key, token, device: res.device };
  } finally {
    session.ws.close();
  }
}

/**
 * A lasting connection: reconnects by itself (new handshake, sign-in with the
 * token) and tells the app when it's back so it can refetch.
 */
export class LinkConnection {
  private session: Session | null = null;
  /** The one socket in use; an attempt whose socket isn't this one was given up. */
  private socket: WebSocket | null = null;
  private ready: Promise<Session> | null = null;
  private closed = false;
  private delay = 1000;
  private timer: ReturnType<typeof setTimeout> | undefined;
  private pingTimer: ReturnType<typeof setInterval> | undefined;
  /** When the connection attempt in progress began. */
  private tried = 0;
  state: LinkState = 'connecting';

  onEvent: (e: IrisEvent) => void = () => {};
  onOpen: () => void = () => {};
  onState: (s: LinkState) => void = () => {};
  /** The token was refused (device removed): sign in again. */
  onSignedOut: (reason: string) => void = () => {};

  constructor(readonly creds: LinkCredentials) {}

  private stateWaiters: (() => void)[] = [];

  private setState(s: LinkState) {
    if (this.state === s) return;
    this.state = s;
    this.onState(s);
    if (s === 'online') for (const w of this.stateWaiters.splice(0)) w();
  }

  /** Resolves once the link is (back) online, or after `ms`. */
  private waitOnline(ms: number): Promise<void> {
    if (this.state === 'online') return Promise.resolve();
    return new Promise((resolve) => {
      this.stateWaiters.push(resolve);
      setTimeout(resolve, ms);
    });
  }

  /** Connects (or waits for the connection in progress). */
  start(): Promise<Session> {
    if (this.ready) return this.ready;
    this.ready = this.connect();
    this.ready.catch(() => {});
    return this.ready;
  }

  private async connect(): Promise<Session> {
    this.setState('connecting');
    this.dropSocket();
    this.tried = Date.now();
    let ws: WebSocket | null = null;
    const current = () => !this.closed && this.socket === ws;
    let session: Session;
    try {
      session = await Session.open(
        this.creds.relay,
        this.creds.key,
        (r) => {
          if (!current()) return;
          if (r.relay === 'offline') {
            this.setState('server-offline');
          } else if (r.relay === 'online') {
            // The server reconnected to the relay: its old sessions are gone.
            this.restart(200);
          }
        },
        (s) => (this.socket = ws = s),
      );
    } catch (e) {
      if (!current()) throw e;
      const away = (e as Error).message === 'server-offline';
      this.setState(away ? 'server-offline' : 'offline');
      // While the server is away its socket stays open until the next try: the relay
      // says on it when the server is back.
      this.restart(this.delay, away);
      throw e;
    }
    const res = await session.signIn({ t: 'auth', token: this.creds.token });
    if (!current()) throw new Error('replaced by a newer connection');
    if (res.t === 'error') {
      if (res.error === CONNECTION_LOST) {
        this.restart();
        throw new Error(res.error);
      }
      this.closed = true;
      this.dropSocket();
      this.onSignedOut(res.error);
      throw new Error(res.error);
    }
    session.onEvent = (e) => this.onEvent(e);
    session.ws.onclose = () => {
      session.abort();
      // One that lasted (a browser cuts them when it puts a tab to sleep) comes back right
      // away; one that keeps dropping waits a little longer each time.
      if (this.session === session) this.restart(Date.now() - this.tried > 30_000 ? 100 : this.delay);
    };
    this.session = session;
    this.delay = 1000;
    clearInterval(this.pingTimer);
    // Keep-alive, and a way to notice a line that died. It counts pings, not seconds: in a
    // tab in the background this runs once a minute, which is no reason to hang up.
    let missed = 0;
    this.pingTimer = setInterval(() => {
      missed = session.answered ? 0 : missed + 1;
      if (missed >= 2) this.hangUp(session);
      else session.ping();
    }, 20_000);
    this.setState('online');
    this.onOpen();
    return session;
  }

  private dropSocket() {
    this.socket?.close();
    this.socket = null;
  }

  private restart(delay = this.delay, keepSocket = false) {
    if (this.closed) return;
    const old = this.session;
    this.session = null;
    if (!keepSocket) this.dropSocket();
    old?.abort();
    this.ready = null;
    clearInterval(this.pingTimer);
    clearTimeout(this.timer);
    if (this.state === 'online') this.setState('connecting');
    this.timer = setTimeout(() => void this.start(), delay);
    this.delay = Math.min(this.delay * 2, 15_000);
  }

  /** The line is dead: starts over at once. (Closing a dead socket and waiting for the
   *  browser to agree takes it many seconds, in which nothing would work.) */
  private hangUp(session: Session) {
    if (this.session !== session) return;
    this.delay = 1000;
    this.restart(0);
  }

  /** Makes sure the line really works; if it doesn't, starts over. */
  private async check(session: Session, ms: number): Promise<boolean> {
    const ok = await session.alive(ms);
    if (!ok) this.hangUp(session);
    return ok;
  }

  /** The user is back (the tab is shown again, the PC woke up, the network returned): a line
   *  that was quiet has to prove itself, and one that is down is tried right away. */
  nudge() {
    if (this.closed) return;
    const session = this.session;
    if (session && session.ws.readyState === WebSocket.OPEN) {
      const quiet = Date.now() - session.heard;
      // Even a tab in the background hears something every minute: no need to ask.
      if (quiet > DEAD_QUIET) return this.hangUp(session);
      // (Something big may be coming in slowly: that takes longer to answer.)
      if (quiet > QUIET) void this.check(session, session.busy && quiet < LONG_QUIET ? 10_000 : 3000);
    } else if (this.ready === null || Date.now() - this.tried > 3000) {
      this.delay = 1000;
      this.restart(0);
    }
  }

  /** A request; while the link is reconnecting it waits (up to 20 s) for it. */
  async request(method: string, path: string, body?: unknown): Promise<LinkResponse> {
    const deadline = Date.now() + 20_000;
    for (;;) {
      if (this.closed) return { status: 0, body: 'signed out' };
      const session = this.state === 'online' ? this.session : null;
      if (session && session.ws.readyState === WebSocket.OPEN) {
        // Something to do after a long silence (a sleep nobody told us about): first make sure
        // it arrives. A read is simply asked again, but a message must not get lost.
        if (method !== 'GET' && Date.now() - session.heard > LONG_QUIET && !(await this.check(session, 4000))) continue;
        const asked = Date.now();
        const late = setTimeout(() => {
          if (session.heard < asked) void this.check(session, 20_000);
        }, 10_000);
        const res = await session.request(method, path, body);
        clearTimeout(late);
        // This device was revoked: reconnecting runs the sign-in again, which
        // fails and sends the app back to its sign-in page.
        if (res.status === 401) this.restart(0);
        // Lost mid-request: a read is retried once the link is back (a write
        // may already have happened, so it isn't).
        if (res.status !== 0 || method !== 'GET' || Date.now() > deadline) return res;
      } else if (Date.now() > deadline) {
        return { status: 0, body: "Can't reach the I.R.I.S. engine" };
      }
      if (!this.ready) void this.start();
      await this.waitOnline(Math.max(0, deadline - Date.now()));
    }
  }

  stop() {
    this.closed = true;
    clearTimeout(this.timer);
    clearInterval(this.pingTimer);
    this.dropSocket();
  }
}

// ---- remembering the pairing -------------------------------------------------

const KEY = 'iris.link';

export function loadCredentials(): LinkCredentials | null {
  try {
    const saved = localStorage.getItem(KEY);
    return saved ? (JSON.parse(saved) as LinkCredentials) : null;
  } catch {
    return null;
  }
}

export function saveCredentials(c: LinkCredentials) {
  try {
    localStorage.setItem(KEY, JSON.stringify(c));
  } catch {
    /* storage unavailable: signed in for this visit only */
  }
}

export function forgetCredentials() {
  try {
    localStorage.removeItem(KEY);
  } catch {
    /* nothing to forget */
  }
}

/** The engine's key as the relay reports it (for password sign-in). */
export async function relayEngineKey(relay: string): Promise<string | null> {
  try {
    const r = await fetch(`${relay.replace(/\/$/, '')}/link/key`);
    if (!r.ok) return null;
    return ((await r.json()) as { key?: string }).key ?? null;
  } catch {
    return null;
  }
}

/** A friendly default name for this device. */
export function guessDeviceName(): string {
  const ua = navigator.userAgent;
  const phone = /Android|iPhone|iPad/i.test(ua);
  const os = /Android/i.test(ua) ? 'Android' : /iPhone|iPad/i.test(ua) ? 'iPhone' : /Windows/i.test(ua) ? 'Windows' : /Mac/i.test(ua) ? 'Mac' : /Linux/i.test(ua) ? 'Linux' : '';
  const browser = /Edg\//.test(ua) ? 'Edge' : /SamsungBrowser/.test(ua) ? 'Samsung Internet' : /Firefox\//.test(ua) ? 'Firefox' : /Chrome\//.test(ua) ? 'Chrome' : /Safari\//.test(ua) ? 'Safari' : 'Browser';
  return phone ? `${os} phone (${browser})` : `${browser} on ${os || 'a computer'}`;
}
