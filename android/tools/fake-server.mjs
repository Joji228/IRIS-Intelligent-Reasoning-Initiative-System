// A made-up I.R.I.S. server (relay and engine in one) for trying the Android app on an emulator:
// invented agents and chats, no model, no keys, nothing leaves this computer.
//
//   cd relay && npm install          (once: it brings the `ws` package)
//   node android/tools/fake-server.mjs [port]
//   adb reverse tcp:8931 tcp:8931
//   In the app (debug or preview build): relay http://127.0.0.1:8931, any code of 6+ letters.
//
// What a message to an agent does depends on its words: "card", "details", "plan", "steps",
// "approve", "leak", "change", "question", "long", "fail". GET /do/<what> plays the rest: freeze (the line goes dead
// without a word), thaw, drop, offline, online, approve, compact, unread, ask, low, credit, reset.

import http from 'node:http';
import { createRequire } from 'node:module';
import { webcrypto as wc } from 'node:crypto';

const { WebSocketServer } = createRequire(new URL('../../relay/package.json', import.meta.url))('ws');
const PORT = Number(process.argv[2] ?? 8931);
const wait = (ms) => new Promise((r) => setTimeout(r, ms));
const now = () => Date.now();
const MIN = 60_000, HOUR = 60 * MIN, DAY = 24 * HOUR;

// ---- made-up data ------------------------------------------------------------------------

let n = 0;
/** Ids sort by time, like the engine's. */
const id = (at = now()) => at.toString(16).padStart(12, '0') + (++n).toString(16).padStart(6, '0');
const agent = (key, name, color, description, more = {}) => ({
  id: key, name, color, description, avatar: '', system_prompt: `You are ${name}.`, provider: '', model: '', reasoning_effort: '',
  tools: ['files', 'shell'], role: '', created_by: '', auto_approve: false, auto_full: false, created_at: now() - 30 * DAY + ++n, updated_at: now(), ...more,
});
const agents = [
  agent('a-main', 'Iris', '#c4b5fd', 'Runs the team', { role: 'main' }),
  agent('a-shop', 'Shopkeeper', '#a7f3d0', 'Watches the orders of a small bike shop'),
  agent('a-cards', 'Chartist', '#fde68a', 'Draws cards for everything'),
  agent('a-long', 'Librarian of Extraordinarily Long Names', '#bae6fd', 'Keeps a very long reading list and talks about every book on it at great length'),
  agent('a-new', 'Garden', '#d9f99d', 'Plans what to plant and when', { created_by: 'a-main' }),
];

const step = (name, args, summary, output = 'ok', status = 'done', more = {}) => ({
  id: id(), name, arguments: JSON.stringify(args), status, summary, output, started_at: now() - 1800, finished_at: status === 'running' || status === 'awaiting_approval' ? null : now(), ...more,
});
const cmd = (command, purpose, output = 'ok', status = 'done') => step('run_command', { purpose, command }, purpose, output, status);
const message = (thread, role, content, at, more = {}) => ({
  id: id(at), thread_id: thread, role, content, reasoning: '', rounds: [], status: 'complete', error: null, model: role === 'assistant' ? 'deepseek-flash' : null,
  prompt_tokens: role === 'assistant' ? 18200 : null, completion_tokens: role === 'assistant' ? 420 : null, context_tokens: role === 'assistant' ? 41000 : null, created_at: at, attachments: [], ...more,
});

const card = (i) => {
  const kinds = [
    ['Orders this week', '<div class="grid"><div class="stat"><span class="value">128</span><span class="label">Orders</span></div><div class="stat"><span class="value">€4,310</span><span class="label">Sales</span></div><div class="stat"><span class="value">3</span><span class="label">Returns</span></div></div><div data-chart="bar" data-labels="Mon,Tue,Wed,Thu,Fri,Sat,Sun" data-values="12,18,15,22,27,24,10"></div>'],
    ['Where visitors come from', '<div data-chart="donut" data-labels="Search,Social,Direct" data-values="54,28,18" data-unit="%" data-center="1.2k"></div>'],
    ['Temperature by day', '<p>Mild all week, a little cooler at the weekend.</p><div data-chart="line" data-labels="Mon,Tue,Wed,Thu,Fri,Sat" data-values="17,19,18,21,16,14" data-unit="°"></div>'],
    ['Pick a tyre', '<p>Which one should go on the front page?</p><div class="choices"><button data-send="Road tyre">Road tyre</button><button data-send="Gravel tyre">Gravel tyre</button><button data-send="City tyre">City tyre</button></div>'],
    ['Stock check', '<table><tr><th>Part</th><th>Left</th><th>Order</th></tr>' + ['Chains', 'Pedals', 'Bells', 'Saddles', 'Lights', 'Locks', 'Pumps', 'Tubes', 'Grips'].map((p, k) => `<tr><td>${p}</td><td>${(k * 7 + i) % 40}</td><td>${k % 3 ? 'No' : 'Yes'}</td></tr>`).join('') + '</table>'],
    ['The whole picture', '<div class="grid"><div class="stat"><span class="value">92%</span><span class="label">On time</span></div><div class="stat"><span class="value">4.7</span><span class="label">Rating</span></div></div><div data-chart="hbar" data-labels="Road,Gravel,City,Kids,Electric" data-values="44,38,31,12,27"></div><div data-chart="area" data-labels="Jan,Feb,Mar,Apr,May,Jun" data-values="20,24,31,40,52,61"></div><table><tr><th>Month</th><th>Sales</th></tr>' + ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun'].map((m, k) => `<tr><td>${m}</td><td>€${20 + k * 8}k</td></tr>`).join('') + '</table>'],
  ];
  const [title, html] = kinds[i % kinds.length];
  return `\`\`\`visual ${title}\n${html}\n<!-- ${i} -->\n\`\`\``;
};

const PROSE = `The shop did **well** this week. Most orders came in on *Friday*, and the new gravel tyres are close to selling out.

- Order 20 more gravel tyres before Monday
- Two customers asked about \`tubeless\` kits
- The [spring catalogue](https://example.com/catalogue) needs one more photo

1. Check the stock
2. Send the order
3. Tell the customers`;
const TABLE = `Here is how the three suppliers compare:

| Supplier | Price | Delivery | Rating |
|---|---|---|---|
| Northwind | €18.40 | 2 days | Good |
| Wheel & Co | €17.90 | 5 days | Fair |
| Ridgeline | €21.00 | 1 day | **Best** |

> Ridgeline costs more, but nothing has ever arrived late.`;
const CODE = `This script counts the orders of a day:

\`\`\`python
from collections import Counter

def orders_per_day(rows):
    """How many orders came in on each day."""
    return Counter(row["date"][:10] for row in rows if row["status"] != "cancelled")
\`\`\`

Run it with \`python count.py orders.csv\`.`;
const REPORT = `**All good.** The shop is running normally and nothing needs you today.

- 14 orders went out this morning
- The gravel tyres are nearly gone: order more by Monday

[details]
| Check | Result |
|---|---|
| Website | up, 210 ms |
| Payments | 14 of 14 went through |
| Backup | last night, 1.2 GB |

Sources: the order list, the site monitor and last night's backup log.
[/details]`;
const REPLIES = [PROSE, TABLE, CODE, REPORT, 'Done. The page is updated and live.', 'Yes, that works. I moved it to **Tuesday at 10:00** and told the supplier.'];
const ASKS = ['How did the shop do this week?', 'Compare the tyre suppliers for me', 'Can you write a script that counts orders per day?', 'Give me the morning report', 'Update the opening hours on the site', 'Move the delivery to Tuesday please'];

const WORK = () => [
  { reasoning: 'The user wants the state of the shop. I should look at the orders first. Then I will check the stock.', content: '', tools: [cmd('Import-Csv orders.csv | Measure-Object', 'Counting this week\'s orders', 'Count : 128'), step('read_file', { path: 'stock.csv' }, 'Read stock.csv', 'Chains,14\nPedals,7')] },
  { reasoning: 'The gravel tyres are low.', content: '', tools: [step('web_search', { query: 'gravel tyre price' }, 'Searched the web for “gravel tyre price”', '3 results'), step('edit_file', { path: 'orders.csv' }, 'Edited orders.csv', 'ok', 'done', { change_id: 'c1' })] },
];
/** A reply with its work folded under it. */
const worked = (thread, text, at) => message(thread, 'assistant', text, at, { rounds: [...WORK(), { reasoning: 'Now I can answer.', content: text, tools: [] }] });

const chats = new Map(); // agent id -> { thread, messages }
function chat(agentId, build) {
  const thread = { id: `t-${agentId}`, agent_id: agentId, title: 'Chat', created_at: now() - 20 * DAY, updated_at: now(), summary: '', summary_until: 0 };
  const messages = build(thread.id);
  thread.updated_at = messages.at(-1)?.created_at ?? thread.created_at;
  chats.set(agentId, { thread, messages });
}
const talk = (t, count, reply) => {
  const out = [];
  for (let i = 0; i < count; i++) {
    const at = now() - (count - i) * 3 * HOUR;
    out.push(message(t, 'user', ASKS[i % ASKS.length], at));
    out.push(reply(i, at + 40_000));
  }
  return out;
};
function seed() {
  chat('a-main', (t) => talk(t, 80, (i, at) => (i % 3 ? worked(t, REPLIES[i % REPLIES.length], at) : message(t, 'assistant', REPLIES[i % REPLIES.length], at))));
  {
    const m = chats.get('a-main').messages.at(-1); // it learned something, and forgot something
    m.rounds = [{ reasoning: '', content: '', tools: [
      step('memory', { action: 'add', target: 'user', content: 'Likes short answers, in plain words' }, 'Saved to USER.md: “Likes short answers, in plain words”', 'ok', 'done', { change_id: 'c2' }),
      step('memory', { action: 'remove', target: 'user', old: 'opens at 10' }, 'Removed from USER.md: “The shop opens at 10”', 'ok', 'done', { change_id: 'c4' }),
    ] }, { reasoning: '', content: m.content, tools: [] }];
  }
  chat('a-shop', (t) => talk(t, 3, (i, at) => worked(t, REPLIES[(i + 3) % REPLIES.length], at)));
  chat('a-cards', (t) => talk(t, 24, (i, at) => message(t, 'assistant', `Here it is, drawn:\n\n${card(i)}\n\nTell me if you want it by month instead.`, at)));
  chat('a-long', (t) => talk(t, 2, (i, at) => message(t, 'assistant', Array(6).fill(PROSE).join('\n\n'), at)));
  chat('a-new', () => []);
}
seed();

const running = new Map(); // thread -> { run, stop }
const queues = {};
const approvals = new Map();
let problems = [{ id: 'p1', kind: 'routine', agent_id: 'a-shop', thread_id: 't-a-shop', routine_id: 'r1', title: 'Morning check failed', detail: 'The site took too long to answer', created_at: now() - HOUR }];
const backup = (i, kind = 'auto', more = {}) => ({ id: 'b' + i + kind, kind, created_at: now() - i * DAY, bytes: Math.round(1_900_000 - i * 9000), version: '0.4.8', agents: 4, messages: 812 - Math.round(i * 9), here: true, copied: false, ...more });
// (GET /do/ask: as on the first start, when nobody has said how long to keep them.)
let backups = { keep: 'week', chosen: true, copy_to: '', running: false, error: '', copy_error: '', next: now() + 9 * HOUR, bytes: 13_400_000, free: 4e10, list: [0, 1, 2, 3, 4, 5, 6].map((i) => backup(i + 0.4)) };
let changes = [
  { id: 'c1', kind: 'file', agent_id: 'a-shop', title: 'Edited orders.csv', created_at: now() - 20 * MIN, undone: false },
  { id: 'c2', kind: 'memory', agent_id: 'a-main', title: 'Saved to USER.md: “Likes short answers, in plain words”', created_at: now() - 3 * HOUR, undone: false },
  { id: 'c4', kind: 'memory', agent_id: '', title: 'Forgot “The shop opens at 10”', created_at: now() - 4 * HOUR, undone: false },
  { id: 'c3', kind: 'setting', agent_id: 'a-main', title: 'Changed the response style (again changed since)', created_at: now() - DAY, undone: false },
];
const learnedIn = () => ({ agent_id: 'a-main', thread_id: 't-a-main', message_id: chats.get('a-main').messages.at(-1).id });
const memory = {
  user: [
    { text: 'Runs a small bike shop', at: null, agent_id: '', thread_id: '', message_id: '', edited: false },
    { text: 'Likes short answers, in plain words', at: now() - 3 * HOUR, ...learnedIn(), edited: false },
    { text: 'Prefers °C and euros', at: now() - 2 * DAY, ...learnedIn(), edited: true },
  ],
  'a-main': [{ text: 'The shop opens at 9', at: now() - DAY, ...learnedIn(), edited: false }],
};
let forgotten = 1;
let credit = '7.42';
const google = { ready: false, connected: false, email: '', mail: false, calendar: false, send: false, change: false, since: null, problem: '' };
let googleWants = {}, googleState = '';
const quiet = { on: false, from: '22:00', to: '08:00', approvals: true, active: false, until: null, offset: -new Date().getTimezoneOffset() };
const brief = { on: false, at: '08:00', days: 'daily', routine_id: null, next_run: null, last_run: null, last_result: '' };
/** GET /do/night and /do/morning: quiet hours begin and end. */
const night = (active) => (Object.assign(quiet, { on: true, active, until: active ? now() + 6 * HOUR : null }), emit({ type: 'quiet_changed', quiet }));
let compaction = { other: 64000, main: 256000, steps: [32000, 64000, 128000, 256000] };
let reasoning = { effort: 'high' };
let limits = { daily_tokens: 2_000_000, weekly_tokens: 0, used_today: 640_000, used_this_week: 2_100_000 };
let style = { preset: 'balanced', custom: '' };
let auto = { mode: 'off' };
let fallback = { enabled: false, provider: '', model: '' };
const routines = [
  { id: 'r1', agent_id: 'a-shop', name: 'Morning check', schedule: 'daily 08:00', kind: 'prompt', body: 'Check the shop and report', notify: 'failure', enabled: true, next_run: now() + 9 * HOUR, last_run: now() - 15 * HOUR, last_result: 'All good', created_at: now() - 9 * DAY },
];
let devices = [{ id: 'd1', name: 'Phone', created_at: now() - 9 * DAY, last_seen_at: now(), local: false }, { id: 'd0', name: 'The server', created_at: now() - 40 * DAY, last_seen_at: now(), local: true }];

const of = (thread) => [...chats.values()].find((c) => c.thread.id === thread);
const isQuestion = (m) => m?.rounds?.at(-1)?.tools.some((t) => t.name === 'ask_user');
const preview = ({ thread, messages }) => {
  const m = messages.at(-1);
  if (!m) return null;
  const q = isQuestion(m);
  return { agent_id: thread.agent_id, role: m.role, text: (q ? JSON.parse(m.rounds.at(-1).tools.at(-1).arguments).question : m.content).slice(0, 160), created_at: m.created_at, question: q };
};

// ---- replies ----------------------------------------------------------------------------

const links = new Set();
// (A phone that only waits for notifications says which events it wants.)
const emit = (e) => links.forEach((l) => (!l.only || l.only.includes(e.type)) && l.seal({ t: 'ev', e }));

async function reply(thread, words) {
  const c = of(thread);
  const agentId = c.thread.agent_id;
  const m = message(thread, 'assistant', '', now(), { status: 'streaming', rounds: [{ reasoning: '', content: '', tools: [] }] });
  c.messages.push(m);
  let stopped = false;
  const run = { agent_id: agentId, thread_id: thread, message_id: m.id, activity: 'thinking', detail: '' };
  running.set(thread, { run, stop: () => (stopped = true) });
  const activity = (a, detail = '') => {
    Object.assign(run, { activity: a, detail });
    emit({ type: 'run_activity', thread_id: thread, agent_id: agentId, activity: a, detail });
  };
  const progress = () => emit({ type: 'message_progress', thread_id: thread, message_id: m.id, rounds: m.rounds });
  const say = async (text, kind = 'content', pace = 45) => {
    const round = m.rounds.length - 1;
    for (const part of text.match(/[\s\S]{1,14}/g) ?? []) {
      if (stopped) return;
      m.rounds[round][kind] += part;
      m[kind] += part;
      emit({ type: 'message_delta', thread_id: thread, message_id: m.id, round, content: '', reasoning: '', [kind]: part });
      await wait(pace);
    }
  };
  const work = async (s, ms = 1500) => {
    if (stopped) return;
    m.rounds.at(-1).tools.push({ ...s, status: 'running', finished_at: null, output: '' });
    activity(s.name, s.summary);
    progress();
    await wait(ms);
    m.rounds.at(-1).tools.splice(-1, 1, { ...s, started_at: now() - ms, finished_at: now() });
    progress();
  };
  const next = () => {
    if (stopped) return;
    m.rounds.push({ reasoning: '', content: '', tools: [] });
    activity('thinking');
    progress();
  };
  emit({ type: 'run_started', thread_id: thread, agent_id: agentId, message_id: m.id });

  const has = (w) => words.toLowerCase().includes(w);
  void (async () => {
    await wait(400);
    await say('The user asks about the shop. I should look at the newest orders first. Then I can say what matters today. ', 'reasoning', 60);
    if (has('plan')) {
      const items = ['Count the orders', 'Check the stock', 'Write to the supplier', 'Report back'];
      for (let i = 0; i <= items.length && !stopped; i++) {
        m.rounds.at(-1).tools.push(step('update_plan', { steps: items.map((s, k) => ({ step: s, status: k < i ? 'done' : k === i ? 'doing' : 'todo' })) }, 'Updated the plan'));
        progress();
        if (i < items.length) await work(cmd('Get-Content orders.csv', items[i]), 1600);
      }
      next();
    }
    if (has('steps')) {
      await work(cmd('Import-Csv orders.csv | Measure-Object', 'Counting this week\'s orders', 'Count : 128'));
      await work(step('read_file', { path: 'stock.csv' }, 'Reading stock.csv', 'Chains,14'));
      next();
      await say('The stock is low. I will look up the price. ', 'reasoning', 60);
      await work(step('web_search', { query: 'gravel tyre price' }, 'Searching the web for “gravel tyre price”', '3 results'), 2500);
      next();
    }
    if (has('approve')) {
      const s = cmd('Restart-Service -Name "ShopSync" -Force', 'Restarting the shop sync');
      m.rounds.at(-1).tools.push({ ...s, status: 'awaiting_approval', approval_id: 'ap-' + s.id, finished_at: null, output: '' });
      const ok = await ask({ id: 'ap-' + s.id, agent_id: agentId, thread_id: thread, message_id: m.id, tool: 'run_command', arguments: s.arguments, summary: 'Restarting the shop sync', reason: 'It stops a service for a few seconds.', created_at: now() }, activity, progress, () => stopped);
      m.rounds.at(-1).tools.splice(-1, 1, { ...s, status: ok ? 'done' : 'denied', output: ok ? 'Restarted' : '' });
      progress();
      next();
    }
    // Approvals that aren't commands: a search that may carry private text, a big change to I.R.I.S. itself.
    const other = has('leak')
      ? { s: step('web_search', { query: `is order 100200300400 paid ${'and is this long private note about the shop safe '.repeat(4)}` }, 'Searching the web for “is order 100200300400 paid…”', '2 results'),
          reason: 'It may be sending your private text to a website.',
          detail: 'This contains text that also appears in your files, chats, memory or connected services, in a reply that has read web pages or connected services. A planted instruction may be sending it away. Approve only if you meant this.' }
      : has('change')
        ? { s: step('code_apply', { message: 'Sort the orders by day' }, 'Apply and test: Sort the orders by day', 'All checks passed'),
            reason: 'This changes I.R.I.S. itself.',
            detail: 'orders.rs | 6500 +++---\n' + Array.from({ length: 6500 }, (_, i) => `${'+- '[i % 3]}  let day_${i} = by_day(${i});`).join('\n') + '\n+// the last line' }
        : null;
    if (other) {
      const { s, ...more } = other;
      m.rounds.at(-1).tools.push({ ...s, status: 'awaiting_approval', approval_id: 'ap-' + s.id, finished_at: null, output: '' });
      const ok = await ask({ id: 'ap-' + s.id, agent_id: agentId, thread_id: thread, message_id: m.id, tool: s.name, arguments: s.arguments, summary: s.summary, ...more, created_at: now() }, activity, progress, () => stopped);
      m.rounds.at(-1).tools.splice(-1, 1, { ...s, status: ok ? 'done' : 'denied', output: ok ? s.output : '' });
      progress();
      next();
    }
    if (has('question')) {
      m.rounds.at(-1).tools.push(step('ask_user', { question: 'Which tyre should go on the front page?', options: ['Road tyre', 'Gravel tyre', 'City tyre'], allow_other: true }, 'Asked a question'));
      progress();
    } else if (has('fail')) {
      Object.assign(m, { status: 'error', error: 'The provider took too long to answer.' });
    } else {
      await say(has('card') ? `Here is the week at a glance.\n\n${card(5)}\n\nSales keep growing.` : has('details') ? REPORT : has('long') ? Array(5).fill(`${PROSE}\n\n${TABLE}\n\n${CODE}`).join('\n\n') : PROSE);
    }
    if (stopped) m.status = 'cancelled';
    else if (m.status === 'streaming') m.status = 'complete';
    running.delete(thread);
    c.thread.updated_at = now();
    emit({ type: 'message_completed', message: m });
    emit({ type: 'run_finished', thread_id: thread, agent_id: agentId, message_id: m.id, status: m.status });
    const q = queues[thread]?.shift();
    if (q) {
      if (!queues[thread].length) delete queues[thread];
      emit({ type: 'queue_changed', thread_id: thread, queue: queues[thread] ?? [] });
      post(thread, q.content);
    }
  })();
  return m;
}

async function ask(a, activity, progress, stopped) {
  let decide;
  const decided = new Promise((r) => (decide = r));
  approvals.set(a.id, { a, decide });
  activity('waiting');
  progress();
  emit({ type: 'approval_requested', approval: a });
  const ok = await Promise.race([decided, (async () => { while (!stopped()) await wait(200); return false; })()]);
  approvals.delete(a.id);
  emit({ type: 'approval_resolved', approval_id: a.id });
  activity('thinking');
  return ok;
}

function post(thread, content, attachments = []) {
  const c = of(thread);
  if (running.has(thread)) {
    const q = { id: id(), content, attachments, created_at: now() };
    (queues[thread] ??= []).push(q);
    emit({ type: 'queue_changed', thread_id: thread, queue: queues[thread] });
    return { queued: q };
  }
  const user = message(thread, 'user', content, now(), { attachments });
  c.messages.push(user);
  emit({ type: 'message_created', message: user });
  const m = reply(thread, content);
  return m.then((assistant_message) => ({ user_message: user, assistant_message }));
}

// A third argument shows what someone new sees: `new` (nothing asked yet), `nokey` (no AI either), `setup` (the guided setup is still to do).
const MODE = process.argv[3] ?? '';
let aiReady = !['nokey', 'setup'].includes(MODE);
const setup = { done: MODE !== 'setup', tips: !!MODE, name: MODE && MODE !== 'setup' ? 'Alex' : '' };
if (MODE) { for (const c of chats.values()) c.messages.length = 0; problems.length = 0; }

// ---- the API ------------------------------------------------------------------------------

const usage = () => Array.from({ length: 30 }, (_, i) => {
  const input = Math.round((Math.sin(i / 3) + 1.4) * 300_000);
  return { day: new Date(now() - (29 - i) * DAY).toISOString().slice(0, 10), tokens: input + 20_000, input, cached: Math.round(input * 0.8), output: 20_000, cost: input / 9e6, estimated: false, unpriced: 0 };
});

async function api(method, path, body) {
  const url = new URL(path, 'http://x');
  const p = url.pathname.replace(/^\/v1/, '').split('/').filter(Boolean);
  const key = `${method} /${p.join('/')}`;
  const put = (v, set) => (method === 'PUT' ? (set({ ...v, ...body }), { ...v, ...body }) : v);
  switch (key.replace(/^(GET|PUT) |^(POST|DELETE) (?=\/google)/, '')) {
    case '/agents': return agents;
    case '/status': return { running: [...running.values()].map((r) => r.run), online: true, queues, backups_chosen: backups.chosen, ai_ready: aiReady, setup };
    case '/setup':
      for (const k of ['done', 'tips', 'name']) if (body[k] !== undefined) setup[k] = body[k];
      if (body.keep) backups.chosen = true;
      return emit({ type: 'setup_changed', setup }), setup;
    case 'POST /setup/connect': return (aiReady = true), emit({ type: 'providers_changed' }), { model: 'deepseek-flash' };
    case '/changes': return changes;
    case '/tools': return [];
    case '/approvals': return [...approvals.values()].map((x) => x.a);
    case '/threads': return [...chats.values()].map((c) => c.thread);
    case '/providers': return [{ id: 'deepseek', name: 'DeepSeek', base_url: '', default_model: 'deepseek-flash', has_key: aiReady, key_source: aiReady ? 'file' : 'none' }];
    case '/providers/deepseek/balance': return { currency: 'USD', total: credit, available: Number(credit) > 0 };
    case '/providers/deepseek/models': return ['deepseek-flash', 'deepseek-v4-pro'];
    case '/previews': return [...chats.values()].map(preview).filter(Boolean);
    case '/problems': return problems;
    case '/settings/model': return { provider: 'deepseek', provider_name: 'DeepSeek', model: 'deepseek-flash', context_window: 1_000_000 };
    case '/settings/reasoning': return put(reasoning, (v) => (reasoning = v));
    case '/settings/limits': return put(limits, (v) => (limits = v));
    case '/settings/compaction': return put(compaction, (v) => (compaction = v));
    case '/settings/style': return put(style, (v) => (style = v));
    case '/settings/auto': return put(auto, (v) => (auto = v));
    case '/settings/fallback': return put(fallback, (v) => (fallback = v));
    case '/settings/search': return { provider: 'auto', has_tavily_key: false, active: 'duckduckgo' };
    case '/usage/daily': return { days: usage(), currency: 'USD', cache_rate: 0.8, prices: { model: 'deepseek-flash', cached: 0.02, input: 0.2, output: 0.4 } };
    case '/update': return { current: '0.0.0', latest: null, available: false, auto_check: true, error: null, install: { phase: 'idle', percent: 0, error: '' }, last_update: null };
    case '/routines': return routines;
    case '/google':
      if (method === 'DELETE') return (Object.assign(google, { connected: false, email: '', mail: false, calendar: false, send: false, change: false, since: null, problem: '' }), { revoked: true });
      return google;
    case '/google/app': return Object.assign(google, { ready: true });
    // "Google's page" here goes straight back to where the browser is expected.
    case '/google/start':
      googleWants = body;
      googleState = String(Math.random()).slice(2);
      console.log(`google sign-in: port ${body.port ?? 9}, state ${googleState}`);
      return { url: `http://127.0.0.1:${process.argv[2] ?? 8931}/do/google?port=${body.port ?? 9}&state=${googleState}` };
    case '/google/finish': {
      if (!body.address?.includes(`state=${googleState}`)) return null;
      const { mail, calendar, send, change } = googleWants;
      setTimeout(() => emit({ type: 'google_changed' }), 50);
      return Object.assign(google, { connected: true, email: 'you@example.com', mail, calendar, send, change, since: now(), problem: '' });
    }
    case '/google/check': return Object.assign(google, { problem: '' });
    case '/quiet': return method === 'PUT' ? Object.assign(quiet, body, { active: false }) : quiet;
    case '/brief': return method === 'PUT' ? Object.assign(brief, body, { routine_id: 'r-brief', next_run: body.on ? now() + 7 * HOUR : null }) : brief;
    case '/devices': return devices;
    case '/link': return { enabled: true, url: `http://127.0.0.1:${PORT}`, connected: true, has_relay_key: true, public_key: publicKey };
    case '/audit': return WORK().flatMap((r) => r.tools).map((t) => ({ id: t.id, agent_id: 'a-shop', tool: t.name, arguments: t.arguments, status: 'done', summary: t.summary, started_at: now() - 5 * MIN, duration_ms: 900 }));
    case '/skills': return [{ name: 'Order parts', description: 'How to order from the suppliers', body: '1. Check the stock\n2. Send the order' }];
    case '/mcp': return [{ name: 'calendar', transport: 'http', command: '', args: [], url: 'https://example.com/mcp', enabled: true, auto_approve: [], connected: true, error: null, tools: [{ name: 'list_events', description: 'Lists events', read_only: true }] }];
    case '/vault': return [{ id: 'v1', name: 'Supplier shop', site: 'example.com', username: 'shop', has_password: true, notes: '' }];
    case '/voice': return { available: true, provider: 'groq', model: 'whisper', limits: { limit: 2000, remaining: 1950, resets_at: Math.floor(now() / 1000) + 3600 } };
    case '/search': {
      const q = (url.searchParams.get('q') ?? '').toLowerCase();
      return [...chats.values()].flatMap((c) => c.messages.map((m) => ({ c, m }))).filter(({ m }) => m.content.toLowerCase().includes(q)).slice(-30).reverse().map(({ c, m }) => {
        const at = m.content.toLowerCase().indexOf(q);
        const from = Math.max(0, at - 60);
        return { message_id: m.id, thread_id: c.thread.id, agent_id: c.thread.agent_id, agent_name: agents.find((a) => a.id === c.thread.agent_id).name, role: m.role, created_at: m.created_at,
          snippet: `${from ? '…' : ''}${m.content.slice(from, at)}«${m.content.slice(at, at + q.length)}»${m.content.slice(at + q.length, at + 90)}…` };
      });
    }
  }
  const [what, one, more, item, last] = p;
  if (what === 'memory') {
    if (one === 'forgotten') return (forgotten = 0), emit({ type: 'changes_changed' }), null;
    const list = (memory[one] ??= []);
    if (method === 'POST') {
      const at = list.findIndex((e) => e.text === body.old);
      if (body.old && at < 0) throw 400;
      if (!body.new) list.splice(at, 1), forgotten++;
      else if (at < 0) list.push({ text: body.new, at: now(), agent_id: '', thread_id: '', message_id: '', edited: true });
      else Object.assign(list[at], { text: body.new, at: now(), edited: true });
      setTimeout(() => emit({ type: 'changes_changed' }), 50);
    }
    return { entries: list, used: list.reduce((n, e) => n + e.text.length + 3, 0), limit: one === 'user' ? 2000 : 3000, forgotten };
  }
  if (what === 'backups') {
    if (method === 'PUT') Object.assign(backups, body, { chosen: true });
    if (method === 'POST') {
      await wait(1500);
      backups.list.unshift(backup(0, more ? 'safety' : 'manual', { id: id() }));
      if (more) return emit({ type: 'lagged', missed: 0 }), backups.list[0];
      emit({ type: 'backups_changed' });
    }
    return backups;
  }
  if (what === 'changes') {
    const c = changes.find((x) => x.id === one);
    if (!c) throw 404;
    if (c.id === 'c3' && !body.force) throw 409;
    c.undone = !body.redo;
    for (const chat of chats.values()) for (const m of chat.messages) if (m.rounds.some((r) => r.tools.some((t) => t.change_id === one))) {
      for (const t of m.rounds.flatMap((r) => r.tools)) if (t.change_id === one) t.undone = c.undone;
      emit({ type: 'message_progress', thread_id: m.thread_id, message_id: m.id, rounds: m.rounds });
    }
    emit({ type: 'changes_changed' });
    return c;
  }
  if (what === 'agents' && one === 'blank') {
    const a = agent('a-' + id(), 'New agent', '#fed7aa', '', { role: 'new' });
    agents.push(a);
    chat(a.id, () => []);
    emit({ type: 'agent_updated', agent: a });
    return a;
  }
  if (what === 'agents' && more === 'chat') {
    const c = chats.get(one);
    if (item === 'clear') c.messages.length = 0;
    if (item === 'compact') return (await compact(one), { ...c, running: false });
    const size = Number(url.searchParams.get('last') || 0), before = url.searchParams.get('before');
    const upTo = before ? c.messages.filter((m) => m.id < before) : c.messages;
    const part = size ? upTo.slice(-size) : upTo;
    return { thread: c.thread, messages: part, running: running.has(c.thread.id), older: upTo.length - part.length };
  }
  if (what === 'agents' && method === 'PATCH') {
    const a = Object.assign(agents.find((x) => x.id === one), body);
    emit({ type: 'agent_updated', agent: a });
    return a;
  }
  if (what === 'agents' && method === 'DELETE') {
    agents.splice(agents.findIndex((a) => a.id === one), 1);
    chats.delete(one);
    emit({ type: 'agent_deleted', agent_id: one });
    return null;
  }
  if (what === 'approvals') return approvals.get(one)?.decide(body.approve), null;
  if (what === 'messages') return [...chats.values()].flatMap((c) => c.messages).find((m) => m.id === one);
  if (what === 'problems') return (problems = one === 'dismiss' ? [] : problems.filter((x) => x.id !== one)), emit({ type: 'problems_changed' }), null;
  if (what === 'devices') return (devices = devices.filter((d) => d.id !== one)), null;
  if (what === 'routines') return routines.find((r) => r.id === one) && Object.assign(routines.find((r) => r.id === one), body ?? {});
  if (what === 'threads') {
    const c = of(one);
    if (!c) throw 404;
    if (more === 'messages' && last === 'edit') {
      const at = c.messages.findIndex((m) => m.id === item);
      for (const m of c.messages.splice(at + 1)) emit({ type: 'message_deleted', thread_id: one, message_id: m.id });
      c.messages[at] = { ...c.messages[at], content: body.content };
      emit({ type: 'message_created', message: c.messages[at] });
      return { user_message: c.messages[at], assistant_message: await reply(one, body.content) };
    }
    if (more === 'messages') return post(one, body.content, body.attachments);
    if (more === 'stop') return running.get(one)?.stop(), null;
    if (more === 'regenerate') {
      const m = c.messages.pop();
      emit({ type: 'message_deleted', thread_id: one, message_id: m.id });
      return { assistant_message: await reply(one, c.messages.at(-1)?.content ?? '') };
    }
    if (more === 'queue') {
      queues[one] = (queues[one] ?? []).filter((q) => q.id !== item);
      if (last === 'steer') running.get(one)?.stop();
      emit({ type: 'queue_changed', thread_id: one, queue: queues[one] });
      return null;
    }
    return { ...c, running: running.has(one), older: 0 };
  }
  throw 404;
}

async function compact(agentId, ms = 6000) {
  const c = chats.get(agentId);
  const base = { type: 'compacting', thread_id: c.thread.id, agent_id: agentId };
  emit({ ...base, active: true, summarized: 0 });
  await wait(ms);
  const at = c.messages.at(-7);
  Object.assign(c.thread, { summary: 'The shop sells bikes and parts. **Gravel tyres** sell best.', summary_until: at?.created_at ?? 0 });
  emit({ type: 'thread_updated', thread: c.thread });
  emit({ ...base, active: false, summarized: Math.max(0, c.messages.length - 6) });
}

// ---- the relay and the sealed link -------------------------------------------------------

const s = wc.subtle;
const ECDH = { name: 'ECDH', namedCurve: 'P-256' };
const raw = async (k) => Buffer.from(await s.exportKey('raw', k));
const identity = await s.generateKey(ECDH, true, ['deriveBits']);
const publicKey = (await raw(identity.publicKey)).toString('base64url');
const iv = (k) => {
  const b = Buffer.alloc(12);
  b.writeBigUInt64BE(BigInt(k), 4);
  return b;
};
let frozen = false;
let serverOnline = true;

class Link {
  sent = 0;
  signed = false;
  out = Promise.resolve();
  in = Promise.resolve();
  constructor(ws) {
    this.ws = ws;
    ws.on('message', (d) => (this.in = this.in.then(() => this.receive(String(d))).catch(() => ws.terminate())));
    ws.on('close', () => links.delete(this));
  }
  /** Frozen: open, but nothing comes or goes, like after a sleep. */
  dead = false;
  async receive(text) {
    if (this.dead) return;
    if (!serverOnline) return this.ws.send('{"relay":"offline"}');
    const m = JSON.parse(text);
    if (m.t === 'hello') {
      const eph = await s.generateKey(ECDH, true, ['deriveBits']);
      const mine = await raw(eph.publicKey), theirs = Buffer.from(m.epk, 'base64url');
      const pub = await s.importKey('raw', theirs, ECDH, false, []);
      const dh = async (k) => Buffer.from(await s.deriveBits({ name: 'ECDH', public: pub }, k, 256));
      const hkdf = await s.importKey('raw', Buffer.concat([await dh(identity.privateKey), await dh(eph.privateKey)]), 'HKDF', false, ['deriveBits']);
      const okm = await s.deriveBits({ name: 'HKDF', hash: 'SHA-256', salt: Buffer.from('iris-link-v1'), info: Buffer.concat([theirs, mine]) }, hkdf, 512);
      this.recvKey = await s.importKey('raw', okm.slice(0, 32), 'AES-GCM', false, ['decrypt']);
      this.sendKey = await s.importKey('raw', okm.slice(32), 'AES-GCM', false, ['encrypt']);
      return this.ws.send(JSON.stringify({ t: 'welcome', v: 1, epk: mine.toString('base64url') }));
    }
    const msg = JSON.parse(Buffer.from(await s.decrypt({ name: 'AES-GCM', iv: iv(m.s), additionalData: Buffer.from('c2s') }, this.recvKey, Buffer.from(m.b, 'base64'))));
    if (!this.signed) {
      this.signed = true;
      this.only = msg.only;
      links.add(this);
      console.log(new Date().toISOString().slice(11, 23), 'signed in', msg.only ? `(only ${msg.only})` : '');
      return this.seal({ t: 'signed_in', device: 'Emulator', token: 'made-up' });
    }
    if (msg.t === 'ping') return this.seal({ t: 'pong' });
    if (msg.t !== 'req') return;
    if (msg.method !== 'GET') console.log(new Date().toISOString().slice(11, 23), msg.method, msg.path);
    let res;
    try {
      const body = await api(msg.method, msg.path, msg.body);
      res = { status: 200, body: JSON.stringify(body ?? null) };
    } catch (e) {
      if (e !== 409) console.error(msg.method, msg.path, e);
      res = { status: typeof e === 'number' ? e : 500, body: JSON.stringify({ error: e === 404 ? 'not found' : e === 409 ? 'it was changed again since then' : String(e) }) };
    }
    return this.seal({ t: 'res', id: msg.id, ...res });
  }
  seal(msg) {
    const text = JSON.stringify(msg);
    return (this.out = this.out.then(async () => {
      const k = ++this.sent;
      const ct = await s.encrypt({ name: 'AES-GCM', iv: iv(k), additionalData: Buffer.from('s2c') }, this.sendKey, Buffer.from(text));
      const frame = JSON.stringify({ s: k, b: Buffer.from(ct).toString('base64') });
      if (this.dead || this.ws.readyState !== 1) return;
      this.ws.send(frame);
      tally.messages++;
      tally.bytes += frame.length;
    }));
  }
}

/** What went out to the phone since the last look (any /do/... answer says it). */
let tally = { messages: 0, bytes: 0 };

const doing = {
  tally: () => {},
  freeze: () => links.forEach((l) => (l.dead = true)), // new connections work again
  drop: () => links.forEach((l) => l.ws.terminate()),
  offline: () => ((serverOnline = false), links.forEach((l) => l.ws.send('{"relay":"offline"}'))),
  online: () => ((serverOnline = true), wss.clients.forEach((c) => c.send('{"relay":"online"}'))),
  approve: () => reply('t-a-shop', 'approve'),
  unread: () => reply('t-a-shop', 'details'),
  ask: () => { backups.chosen = false; emit({ type: 'lagged', missed: 0 }); },
  night: () => night(true),
  morning: () => night(false),
  question: () => reply('t-a-shop', 'question'),
  long: () => reply('t-a-main', 'long'),
  compact: () => compact('a-shop'),
  low: () => (credit = '0.31'),
  credit: () => (credit = '7.42'),
  nocredit: () => (credit = 'x'),
  reset: () => seed(), // the chats as they were at the start
};
const server = http.createServer((q, r) => {
  const [, dir, what] = q.url.split('/');
  // The end of the made-up Google page: back to where the browser is expected.
  if (dir === 'do' && what.startsWith('google?')) {
    const q2 = new URL(q.url, 'http://x').searchParams;
    r.writeHead(302, { location: `http://127.0.0.1:${q2.get('port')}/?state=${q2.get('state')}&code=made-up` });
    return void r.end();
  }
  if (dir === 'do' && doing[what]) doing[what]();
  r.setHeader('content-type', 'application/json');
  r.end(JSON.stringify({ key: publicKey, online: serverOnline, links: links.size, sent: tally }));
  if (dir === 'do') tally = { messages: 0, bytes: 0 };
});
const wss = new WebSocketServer({ server });
wss.on('connection', (ws) => new Link(ws));
server.listen(PORT, '127.0.0.1', () => console.log(`made-up I.R.I.S. on http://127.0.0.1:${PORT}`));
