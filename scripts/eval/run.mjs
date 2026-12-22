// Measures how well the agents work: starts an engine of its own on empty data, gives an
// agent the tasks in tasks.mjs and checks each result by machine (files, exit codes, numbers).
// The installed app and its data are not touched; only its provider settings are read.
//
//   node run.mjs --engine C:\path\iris-engine.exe [--out result.json] [--only name,name] [--at-once 3]
//
// Run it before and after a change to the harness and compare. It uses real tokens (the whole
// set: about a cent or two on DeepSeek Flash).
import fs from 'node:fs';
import path from 'node:path';
import { api, arg, data, sleep, start, stop } from './engine.mjs';
import { tasks } from './tasks.mjs';

const only = arg('only')?.split(',');
const atOnce = Number(arg('at-once', 3));

async function run(task) {
  const agent = await api('POST', '/v1/agents', {
    name: `Eval ${task.name}`,
    system_prompt: 'You are a careful assistant who gets things done with your tools.',
    tools: task.tools ?? ['files', 'shell'],
    reasoning_effort: 'low',
  });
  // Unattended: commands go through the lenient safety check instead of the user.
  await api('PATCH', `/v1/agents/${agent.id}`, { auto_approve: true, auto_full: true });
  const ws = path.join(data, 'workspaces', agent.id);
  fs.mkdirSync(ws, { recursive: true });
  const at = (p) => path.join(ws, p);
  const read = (p) => (fs.existsSync(at(p)) ? fs.readFileSync(at(p), 'utf8') : '');
  const write = (p, text) => {
    fs.mkdirSync(path.dirname(at(p)), { recursive: true });
    fs.writeFileSync(at(p), text);
  };
  const box = { ws, at, read, write, api, agent, restart: async () => (await stop(), await start()) };
  const given = (await task.setup?.(box)) ?? {};
  const thread = (await api('GET', `/v1/agents/${agent.id}/chat`)).thread ?? (await api('GET', `/v1/agents/${agent.id}/chat`));
  const began = Date.now();
  const limit = (task.minutes ?? 5) * 60_000;
  let detail;
  let denied = 0;
  let restarted = false;
  const settle = async () => {
    let quiet = 0;
    while (Date.now() - began < limit) {
      await sleep(700);
      if (task.restartAfterSteps && !restarted) {
        const now = await api('GET', `/v1/threads/${thread.id}`);
        const steps = now.messages.at(-1)?.rounds?.flatMap((r) => r.tools).length ?? 0;
        if (steps >= task.restartAfterSteps) {
          restarted = true;
          await box.restart();
        }
      }
      for (const a of await api('GET', '/v1/approvals')) {
        if (a.agent_id !== agent.id) continue;
        denied++;
        await api('POST', `/v1/approvals/${a.id}`, { approve: false }).catch(() => {});
      }
      detail = await api('GET', `/v1/threads/${thread.id}`);
      // Ended, and stays ended (a finished background command brings the agent back).
      const waits = detail.running || (task.until && !task.until({ ...box, given, messages: detail.messages }));
      quiet = waits ? 0 : quiet + 1;
      if (quiet >= 2) return true;
    }
    await api('POST', `/v1/threads/${thread.id}/stop`).catch(() => {});
    return false;
  };
  let inTime = true;
  for (const ask of [task.ask].flat()) {
    await api('POST', `/v1/threads/${thread.id}/messages`, { content: typeof ask === 'function' ? ask(given) : ask });
    inTime = (await settle()) && inTime;
  }
  const replies = detail.messages.filter((m) => m.role === 'assistant');
  const steps = replies.flatMap((m) => m.rounds ?? []).flatMap((r) => r.tools);
  const answer = replies.at(-1)?.content ?? '';
  let ok = false;
  let why = '';
  try {
    if (!inTime) why = 'took too long';
    else if (task.restartAfterSteps && !restarted) why = 'it was done before the restart: nothing tested';
    else if (replies.at(-1)?.status !== 'complete') why = replies.at(-1)?.error ?? 'no answer';
    else {
      const verdict = await task.check({ ...box, given, answer, steps, replies });
      ok = verdict === true;
      why = ok ? '' : String(verdict || 'wrong result');
    }
  } catch (e) {
    why = `check: ${e.message}`;
  }
  const sum = (k) => replies.reduce((n, m) => n + (m[k] ?? 0), 0);
  await api('DELETE', `/v1/agents/${agent.id}`).catch(() => {});
  return {
    name: task.name,
    ok,
    why,
    seconds: Math.round((Date.now() - began) / 100) / 10,
    rounds: replies.reduce((n, m) => n + (m.rounds?.length ?? 0), 0),
    steps: steps.length,
    failed: steps.filter((s) => s.status === 'error').length,
    denied,
    read: sum('prompt_tokens'),
    written: sum('completion_tokens'),
    answer: answer.slice(0, 400),
    trail: steps.map((s) => `${s.status === 'done' ? '' : s.status + ' '}${s.name}: ${s.summary}`.slice(0, 110)),
  };
}

const chosen = tasks.filter((t) => !only || only.includes(t.name));
const results = [];
try {
  await start();
  // Tasks that restart the engine, or watch the whole team, run alone at the end.
  const together = chosen.filter((t) => !t.alone);
  await Promise.all(
    Array.from({ length: atOnce }, async () => {
      for (let t = together.shift(); t; t = together.shift()) results.push(await run(t).catch((e) => ({ name: t.name, ok: false, why: String(e), seconds: 0, rounds: 0, steps: 0, failed: 0, denied: 0, read: 0, written: 0 })));
    }),
  );
  for (const t of chosen.filter((t) => t.alone)) results.push(await run(t).catch((e) => ({ name: t.name, ok: false, why: String(e), seconds: 0, rounds: 0, steps: 0, failed: 0, denied: 0, read: 0, written: 0 })));
  const days = await api('GET', '/v1/usage/daily').catch(() => null);
  results.sort((a, b) => tasks.findIndex((t) => t.name === a.name) - tasks.findIndex((t) => t.name === b.name));
  for (const r of results) console.log(`${r.ok ? 'PASS' : 'FAIL'}  ${r.name.padEnd(18)} ${String(r.seconds).padStart(6)} s ${String(r.rounds).padStart(3)} rounds ${String(r.steps).padStart(3)} steps ${String(r.read).padStart(7)} read ${String(r.written).padStart(6)} written${r.denied ? `  ${r.denied} denied` : ''}${r.why ? `  (${r.why})` : ''}`);
  const total = (k) => results.reduce((n, r) => n + r[k], 0);
  console.log(`\n${results.filter((r) => r.ok).length} of ${results.length} passed; ${Math.round(total('seconds'))} s, ${total('rounds')} rounds, ${total('steps')} steps (${total('failed')} failed), ${total('read')} tokens read, ${total('written')} written`);
  const out = arg('out');
  if (out) fs.writeFileSync(out, JSON.stringify({ engine: arg('engine'), at: new Date().toISOString(), results, days }, null, 1));
} finally {
  await stop().catch(() => {});
  if (arg('keep')) console.log(`data kept in ${data}`);
  else fs.rmSync(data, { recursive: true, force: true, maxRetries: 10, retryDelay: 500 });
}
process.exit(0);
