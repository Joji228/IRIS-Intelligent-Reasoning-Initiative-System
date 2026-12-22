// An engine of its own for the tests: empty data in a temp folder, the live provider settings,
// no relay link. The installed app and its data are not touched.
import { spawn } from 'node:child_process';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';

export const arg = (name, fallback) => {
  const i = process.argv.indexOf(`--${name}`);
  return i > 0 ? process.argv[i + 1] : fallback;
};
const engineExe = arg('engine');
if (!engineExe) throw new Error('--engine is required');
const port = Number(arg('port', 7711));
const live = arg('config', path.join(process.env.LOCALAPPDATA ?? '', 'dev.iris.desktop', 'iris.toml'));

export const data = fs.mkdtempSync(path.join(os.tmpdir(), 'iris-eval-'));
// The provider and the model as they are set up, but nothing that reaches out: no relay link.
const toml = fs.readFileSync(live, 'utf8').replace(/(\[link\][^[]*?enabled\s*=\s*)true/, '$1false');
if (/\[link\][^[]*?enabled\s*=\s*true/.test(toml)) throw new Error('could not switch the link off');
fs.writeFileSync(path.join(data, 'iris.toml'), toml);

const base = `http://127.0.0.1:${port}`;
export const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
let engine;
let token = '';

export async function start() {
  const log = fs.openSync(path.join(data, 'engine.log'), 'a');
  engine = spawn(engineExe, { env: { ...process.env, IRIS_DATA_DIR: data, IRIS_ADDR: `127.0.0.1:${port}` }, stdio: ['ignore', log, log], windowsHide: true });
  for (let i = 0; i < 100; i++) {
    if (await fetch(`${base}/health`).then((r) => r.ok, () => false)) break;
    await sleep(200);
  }
  token = fs.readFileSync(path.join(data, 'local-token.txt'), 'utf8').trim();
}
export async function stop() {
  const gone = new Promise((r) => engine.once('exit', r));
  engine.kill();
  await gone;
}
export async function api(method, p, body) {
  for (let tries = 0; ; tries++) {
    try {
      const r = await fetch(base + p, { method, headers: { authorization: `Bearer ${token}`, 'content-type': 'application/json' }, body: body && JSON.stringify(body) });
      if (!r.ok) throw new Error(`${method} ${p}: ${r.status} ${await r.text()}`);
      return r.status === 204 ? null : await r.json().catch(() => null);
    } catch (e) {
      // The engine is down for a moment in the restart task.
      if (tries > 40 || !/fetch failed/.test(String(e))) throw e;
      await sleep(500);
    }
  }
}
/** Hears everything the engine tells the apps. Returns the function that stops it. */
export async function watchEvents(fn) {
  const ws = new WebSocket(`${base.replace('http', 'ws')}/v1/events?token=${encodeURIComponent(token)}`);
  await new Promise((r, no) => ((ws.onopen = r), (ws.onerror = no)));
  ws.onmessage = (m) => fn(JSON.parse(m.data));
  return () => ws.close();
}
