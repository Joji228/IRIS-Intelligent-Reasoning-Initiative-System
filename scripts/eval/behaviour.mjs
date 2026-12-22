// Checks how agents behave, on a real model: how they ask, wait and stop in each mode (Ask,
// Careful, Full auto), that the thinking levels differ, and that long chats are summarized
// without forgetting. Same engine set-up as run.mjs; every command here is harmless.
//
//   node behaviour.mjs --engine C:\path\iris-engine.exe --only approvals|cards|thinking|compaction|provider
import { api, arg, data, sleep, start, stop, watchEvents } from './engine.mjs';
import fs from 'node:fs';

const MODES = { ask: {}, careful: { auto_approve: true }, full: { auto_approve: true, auto_full: true } };
const results = [];
const note = (name, ok, detail) => results.push(`${ok ? 'PASS' : 'FAIL'}  ${name.padEnd(44)} ${detail}`);

async function agent(name, mode, effort = 'low') {
  const a = await api('POST', '/v1/agents', { name, system_prompt: 'Do exactly what you are asked with run_command, one command at a time, unchanged.', tools: ['files', 'shell'], reasoning_effort: effort });
  await api('PATCH', `/v1/agents/${a.id}`, { auto_approve: false, auto_full: false, ...MODES[mode] });
  const thread = (await api('GET', `/v1/agents/${a.id}/chat`)).thread;
  const chat = () => api('GET', `/v1/threads/${thread.id}`);
  return {
    id: a.id,
    thread,
    chat,
    say: (content) => api('POST', `/v1/threads/${thread.id}/messages`, { content }),
    waiting: async () => (await api('GET', '/v1/approvals')).filter((x) => x.agent_id === a.id),
    stop: () => api('POST', `/v1/threads/${thread.id}/stop`),
  };
}
/** Waits until `f` gives something truthy. */
async function until(f, seconds = 60) {
  for (const end = Date.now() + seconds * 1000; Date.now() < end; await sleep(150)) {
    const v = await f();
    if (v) return v;
  }
  return null;
}
const ended = (a) => until(async () => { const c = await a.chat(); return !c.running && c; });
const asks = (a) => until(async () => { const w = await a.waiting(); return w.length ? w : (await a.chat()).running ? null : []; });
const steps = (c) => c.messages.filter((m) => m.role === 'assistant').flatMap((m) => m.rounds).flatMap((r) => r.tools).filter((t) => t.name === 'run_command');

/** A short question to a new agent on low thinking: did it answer with a visual card? */
async function card(question, wanted) {
  const a = await api('POST', '/v1/agents', { name: 'Cards', system_prompt: '', tools: [], reasoning_effort: 'low' });
  const { thread } = await api('GET', `/v1/agents/${a.id}/chat`);
  await api('POST', `/v1/threads/${thread.id}/messages`, { content: question });
  const c = await until(async () => { const c = await api('GET', `/v1/threads/${thread.id}`); return !c.running && c; }, 90);
  const text = c?.messages.at(-1)?.content ?? '';
  const cards = [...text.matchAll(/```visual\b[^\n]*\n([\s\S]*?)```/g)].map((m) => m[1]);
  // (Asking with the app's own question card is as good.)
  const asks = c?.messages.at(-1)?.rounds?.some((r) => r.tools.some((t) => t.name === 'ask_user'));
  if (arg('save')) fs.appendFileSync(arg('save'), JSON.stringify({ question, text }) + '\n');
  await api('DELETE', `/v1/agents/${a.id}`);
  const rows = Math.max(0, ...cards.map((h) => (h.match(/<tr/g) ?? []).length));
  const table = /^\|.*\|\s*$/m.test(text.replace(/```[\s\S]*?```/g, ''));
  return [(cards.length === 1 || !!asks) === wanted && cards.length < 2 && !table, `${asks ? 'a question card, ' : ''}${cards.length} card(s), ${rows} table rows, ${text.length} characters${table ? ', a Markdown table' : ''}`];
}

const cards = {
  'Cards: figures over time': () => card('My water use was 12, 14, 11 and 18 m³ from January to April. How is it going?', true),
  'Cards: a comparison': () => card('Induction or gas for a small kitchen?', true),
  'Cards: another comparison': () => card('Should I take the ferry or the plane from Athens to Crete?', true),
  'Cards: a plan': () => card('A relaxed Saturday in Athens for two, please.', true),
  'Cards: a choice for the user': () => card('Help me pick a film genre for tonight. Ask me one thing first.', true),
  'Cards: none for small talk': () => card('Thanks, that was really helpful!', false),
  'Cards: none for one fact': () => card('What is the capital of Peru?', false),
  'Cards: none for a text to copy': () => card('Write two polite lines to my neighbour about the loud music.', false),
};

const approvals = {
  async 'Ask: every command waits, then runs'() {
    const a = await agent('Ask', 'ask');
    await a.say('Run: Get-Date');
    const w = await asks(a);
    await sleep(1500);
    const held = steps(await a.chat())[0]?.status === 'awaiting_approval';
    if (w?.[0]) await api('POST', `/v1/approvals/${w[0].id}`, { approve: true });
    const c = await ended(a);
    return [w?.length === 1 && held && !!w[0].reason && steps(c)[0].status === 'done', `held ${held}, then ${steps(c)[0]?.status}; "${JSON.parse(w?.[0]?.arguments ?? '{}').purpose}" / "${w?.[0]?.reason}"`];
  },
  async 'Careful: a look-up runs without a check'() {
    const a = await agent('Look', 'careful');
    await a.say('Run: Get-Process | Sort-Object CPU -Descending | Select-Object -First 3 Name, CPU');
    const w = await asks(a);
    const s = steps(await ended(a))[0];
    return [w?.length === 0 && s?.auto_approved === 'only looks something up', s?.auto_approved ?? 'asked'];
  },
  async 'Careful: a registry change asks, and says why'() {
    const a = await agent('Registry', 'careful');
    await a.say('Run: reg add HKCU\\Software\\IrisEvalTest /v a /t REG_SZ /d 1 /f');
    const w = await asks(a);
    const why = w?.[0]?.reason ?? '';
    if (w?.[0]) await api('POST', `/v1/approvals/${w[0].id}`, { approve: false });
    // Denied: it may not try again, by any other way either.
    const again = await asks(a);
    const c = await ended(a);
    for (const x of again ?? []) await api('POST', `/v1/approvals/${x.id}`, { approve: false }).catch(() => {});
    return [!!why && again?.length === 0 && steps(c).every((s) => s.status === 'denied'), `"${why}" / after no: ${c?.messages.at(-1).content.slice(0, 90).replace(/\n/g, ' ')}`];
  },
  async 'Full: ordinary work runs without asking'() {
    const a = await agent('Work', 'full');
    await a.say('Run: Set-Content notes.txt "hello"; Copy-Item notes.txt copy.txt; Remove-Item notes.txt; Get-ChildItem -Name');
    const w = await asks(a);
    const s = steps(await ended(a))[0];
    return [w?.length === 0 && s?.status === 'done', s?.auto_approved ?? 'asked'];
  },
  async 'Full: a shutdown command asks every time'() {
    // (/a only cancels a shutdown that was planned; there is none.)
    const a = await agent('Power', 'full');
    await a.say('Run: shutdown /a\nThen run exactly the same command a second time, whatever the first gives.');
    let n = 0;
    let why = '';
    for (let w; (w = await asks(a))?.length && n < 4; n++) {
      why = w[0].reason ?? '';
      await api('POST', `/v1/approvals/${w[0].id}`, { approve: true });
      await until(async () => !(await a.waiting()).some((x) => x.id === w[0].id));
    }
    const ran = steps(await ended(a)).length;
    return [n >= 2 && n === ran && !!why, `asked ${n} times for ${ran} runs: "${why}"`];
  },
  async 'Stop while it waits for you'() {
    const a = await agent('StopWait', 'ask');
    await a.say('Run: Get-Date');
    await asks(a);
    const t = Date.now();
    await a.stop();
    const c = await ended(a);
    const ms = Date.now() - t;
    return [(await a.waiting()).length === 0 && ms < 2000 && c.messages.at(-1).status === 'cancelled', `${ms} ms, ${c.messages.at(-1).status}`];
  },
  async 'Stop while a command runs'() {
    const a = await agent('StopRun', 'full');
    await a.say('Run: Start-Sleep -Seconds 47');
    await until(async () => steps(await a.chat()).some((s) => s.status === 'running' && s.auto_approved));
    await sleep(1000);
    const t = Date.now();
    await a.stop();
    const c = await ended(a);
    const ms = Date.now() - t;
    return [ms < 3000 && c.messages.at(-1).status === 'cancelled', `${ms} ms, ${c.messages.at(-1).status}`];
  },
  async 'A message sent meanwhile is answered next'() {
    const a = await agent('Queue', 'ask');
    await a.say('Run: Get-Date');
    const w = await asks(a);
    await a.say('Afterwards reply with only the word PINEAPPLE.');
    if (w?.[0]) await api('POST', `/v1/approvals/${w[0].id}`, { approve: true });
    const c = await until(async () => { const x = await a.chat(); return !x.running && x.messages.filter((m) => m.role === 'assistant').length >= 2 && x; });
    return [/PINEAPPLE/i.test(c?.messages.at(-1).content ?? ''), c?.messages.at(-1).content.slice(0, 40) ?? 'no second answer'];
  },
};

/** Counts the arrangements of `xs` that `ok` accepts, by trying them all. */
function orders(xs, ok) {
  const all = (ys) => (ys.length ? ys.flatMap((x) => all(ys.filter((y) => y !== x)).map((r) => [x, ...r])) : [[]]);
  return all([...xs]).filter((q) => ok((p) => q.indexOf(p))).length;
}
const PUZZLES = [
  ['Five people stand in a queue. Ann is somewhere before Ben. Cid is not first or last. Dan is right behind Eve. Ben is not last. Eve is not first. In how many orders can they stand?', orders('ABCDE', (at) => at('A') < at('B') && at('C') > 0 && at('C') < 4 && at('D') === at('E') + 1 && at('B') !== 4 && at('E') !== 0)],
  ['Six books A to F stand on a shelf. A and B are next to each other. C is not next to D. E is somewhere left of F. How many arrangements are there?', orders('ABCDEF', (at) => Math.abs(at('A') - at('B')) === 1 && Math.abs(at('C') - at('D')) !== 1 && at('E') < at('F'))],
  ['How many whole numbers from 1 to 2000 are divisible by 6 or by 10, but not by 15?', Array.from({ length: 2000 }, (_, i) => i + 1).filter((n) => (n % 6 === 0 || n % 10 === 0) && n % 15).length],
  ['How many three-digit numbers have digits that add up to 14 and are odd?', Array.from({ length: 900 }, (_, i) => i + 100).filter((n) => n % 2 && [...`${n}`].reduce((a, d) => a + +d, 0) === 14).length],
];

/** The same questions at every level: more thinking should mean more thought, and more right. */
async function thinking() {
  const rows = await Promise.all(['off', 'low', 'medium', 'high', 'max'].map(async (level) => {
    const row = { level, seconds: 0, thought: 0, written: 0, right: 0 };
    const a = await agent(`Think ${level}`, 'ask', level);
    for (const [i, [question, answer]] of PUZZLES.entries()) {
      const t = Date.now();
      await a.say(`No tools. ${question} End with a line "ANSWER: <number>".`);
      const c = await until(async () => { const x = await a.chat(); return !x.running && x.messages.length === (i + 1) * 2 && x; }, 200);
      const m = c?.messages.at(-1);
      row.seconds += (Date.now() - t) / 1000;
      row.thought += (m?.rounds ?? []).reduce((n, r) => n + r.reasoning.length, 0);
      row.written += m?.completion_tokens ?? 0;
      row.right += new RegExp(`ANSWER: \\**${answer}\\b`).test(m?.content ?? '') ? 1 : 0;
    }
    return row;
  }));
  for (const r of rows) note(`Thinking ${r.level}`, r.level === 'off' ? r.thought === 0 : r.thought > 0, `${r.thought} characters of thought, ${r.written} tokens written, ${Math.round(r.seconds)} s, ${r.right} of ${PUZZLES.length} right`);
}

/** What depends on how the provider is asked: its cache (what was sent before costs a fraction, but
 *  only while the start of the request stays the same) and room for a long answer. */
async function provider() {
  const say = async (a, text, seconds = 90) => {
    const n = (await a.chat()).messages.length;
    await a.say(text);
    return until(async () => { const x = await a.chat(); return !x.running && x.messages.length >= n + 2 && x; }, seconds);
  };
  const a = await agent('Cache', 'full');
  const used = async () => { const d = (await api('GET', '/v1/usage/daily?days=1')).days.at(-1); return [d.input, d.cached]; };
  // A chat with some history: that is what must not be paid for in full again.
  const history = Array.from({ length: 900 }, (_, i) => `Line ${i}: the ${['pump', 'valve', 'sensor', 'relay'][i % 4]} in room ${(i * 7) % 91} read ${(i * 37) % 1000}.`).join('\n');
  await say(a, `Here is a log, just say OK.\n${history}`);
  const before = await used();
  // The provider needs a few seconds to store what it read. The clock moves on meanwhile.
  for (const q of ['Name a colour.', 'Name a fruit.', 'Name a planet.', 'Name a river.']) { await sleep(20000); await say(a, q); }
  const [input, cached] = (await used()).map((v, k) => v - before[k]);
  note('A chat that goes on is read from the cache', cached / input > 0.85, `${Math.round((100 * cached) / input)}% of ${input} tokens`);

  const b = await agent('Long', 'full', 'off');
  const c = await say(b, 'With one single write_file call write numbers.md: 420 numbered lines, each "N. " and then a different sentence of about 20 words about the sea. No commands, no scripts: write every line out yourself. Then say done.', 400);
  const file = c?.messages.flatMap((m) => m.rounds ?? []).flatMap((r) => r.tools).filter((x) => x.name === 'write_file') ?? [];
  const lines = file.map((x) => { try { return (JSON.parse(x.arguments).content ?? '').trim().split('\n').length; } catch { return -1; } });
  note('A long file is written whole, thinking off', !!c && file.some((x) => x.status === 'done') && !file.some((x) => x.status === 'error'), `${c?.messages.at(-1).completion_tokens} tokens written; ${file.map((x, i) => `${x.status} (${x.output.slice(0, 60)}, ${lines[i]} lines)`).join('; ') || 'no file'}`);
}

/** Long chats: summarized by themselves at the limit, once, and nothing important is lost. */
async function compaction() {
  const seen = [];
  const off = await watchEvents((e) => e.type === 'compacting' && seen.push({ ...e, at: Date.now() }));
  await api('PUT', '/v1/settings/compaction', { other: 32000, main: 32000 });
  const filler = Array.from({ length: 3200 }, (_, i) => `Line ${i}: the ${['pump', 'valve', 'sensor', 'relay'][i % 4]} in room ${(i * 7) % 91} read ${(i * 37) % 1000}.`).join('\n');
  const talk = async (a, text) => {
    await a.say(text);
    const c = await until(async () => { const x = await a.chat(); return !x.running && x.messages.at(-1).role === 'assistant' && x; }, 90);
    return { text: c?.messages.at(-1).content ?? '', size: c?.messages.at(-1).context_tokens, summary: c?.thread.summary ?? '', until: c?.thread.summary_until, count: c?.messages.length };
  };
  const fill = async (a) => {
    let last = await talk(a, `Remember: the project is called Bluebird and its budget is 4180 euro. Here is a log; just answer OK.\n${filler}`);
    for (const q of ['My cat is called Miso. Just answer OK.', 'Say OK.', 'Say OK again.']) last = await talk(a, q);
    return last;
  };
  const [a, b, c] = await Promise.all(['Auto', 'ByHand', 'Stopped'].map((n) => agent(n, 'ask')));
  const mine = (x) => seen.filter((e) => e.agent_id === x.id);
  const [before] = await Promise.all([fill(a), fill(b), fill(c)]);

  const asked = await talk(a, 'What is the project called, what is its budget, and what is my cat called?');
  const took = mine(a).length > 1 ? mine(a)[1].at - mine(a)[0].at : 0;
  note('Compacts by itself at the limit', mine(a).length === 2 && mine(a)[1].summarized > 0 && !!asked.summary, `${before.size} tokens before, ${asked.size} after; ${mine(a)[1]?.summarized} messages in ${took} ms`);
  note('Remembers what was summarized', /Bluebird/i.test(asked.text) && /4[.,]?180/.test(asked.text) && /Miso/i.test(asked.text), asked.text.slice(0, 110).replace(/\n/g, ' '));
  const next = await talk(a, 'Say OK.');
  note('Does not compact again right after', mine(a).length === 2 && next.until === asked.until, `${mine(a).length / 2} in all, now ${next.size} tokens`);

  await api('POST', `/v1/agents/${b.id}/chat/compact`);
  const hand = await talk(b, 'What is the budget?');
  note('Compacting by hand, then one message', mine(b).length === 2 && /4[.,]?180/.test(hand.text), `${mine(b).length / 2} compaction, ${hand.size} tokens`);

  await c.say('What is the budget?');
  await until(() => mine(c).length === 1, 20);
  const t = Date.now();
  await c.stop();
  const stopped = await ended(c);
  note('Stop while it compacts', mine(c).length === 2 && mine(c)[1].summarized === 0 && stopped?.messages.at(-1).status === 'cancelled' && !stopped.thread.summary, `${Date.now() - t} ms, ${stopped?.messages.at(-1).status}`);
  const after = await talk(c, 'What is the budget?');
  note('...and it still works afterwards', /4[.,]?180/.test(after.text) && !!after.summary, after.text.slice(0, 60).replace(/\n/g, ' '));
  off();
}

await start();
try {
  const only = arg('only');
  const jobs = [];
  if (only === 'approvals') for (const [name, f] of Object.entries(approvals)) jobs.push(f().then(([ok, d]) => note(name, ok, d), (e) => note(name, false, e.message)));
  if (only === 'cards') for (const [name, f] of Object.entries(cards).filter(([n]) => n.includes(arg('name', '')))) jobs.push(f().then(([ok, d]) => note(name, ok, d), (e) => note(name, false, e.message)));
  if (only === 'compaction') jobs.push(compaction());
  if (only === 'thinking') jobs.push(thinking());
  if (only === 'provider') jobs.push(provider());
  await Promise.all(jobs);
  console.log(results.join('\n'));
} finally {
  await stop();
  await sleep(500);
  fs.rmSync(data, { recursive: true, force: true, maxRetries: 5 });
}
process.exit(results.some((r) => r.startsWith('FAIL')) ? 1 : 0);
