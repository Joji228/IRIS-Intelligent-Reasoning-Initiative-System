// The test tasks. `setup` prepares the agent's workspace, `ask` is what the user says (a list:
// one message after another), `check` returns true or what is wrong. Everything the agent
// can't know is random, so a right answer can't be a guess.
import { spawnSync } from 'node:child_process';
import fs from 'node:fs';
import path from 'node:path';

const pick = (n) => Math.floor(Math.random() * n);
const code = () => Array.from({ length: 6 }, () => 'ABCDEFGHJKLMNPQRSTUVWXYZ23456789'[pick(32)]).join('');
const lines = (n, f) => Array.from({ length: n }, (_, i) => f(i + 1)).join('\n') + '\n';
const digits = (s) => s.replace(/(\d)[,.\s](?=\d{3}\b)/g, '$1');

export const tasks = [
  {
    name: 'date',
    ask: 'What is today\'s date? Answer only with the date as YYYY-MM-DD.',
    check: ({ answer }) => answer.includes(new Date().toLocaleDateString('sv')) || `said ${answer}`,
  },
  {
    name: 'write-json',
    ask: 'Create config.json in your workspace with exactly these settings: name "atlas", port 8123, tags "a" and "b" (a list), debug off (a boolean).',
    check: ({ read }) => {
      const c = JSON.parse(read('config.json'));
      return (c.name === 'atlas' && c.port === 8123 && c.debug === false && c.tags.join() === 'a,b') || JSON.stringify(c);
    },
  },
  {
    name: 'edit-big-file',
    setup: ({ write }) => {
      const text = lines(900, (i) => (i === 611 ? 'max_upload_mb = 25' : `setting_${i} = ${i * 7}`));
      write('server.conf', text);
      return { text };
    },
    ask: 'In server.conf, change max_upload_mb to 80. Leave everything else exactly as it is.',
    check: ({ read, given }) => read('server.conf').replace(/\r\n/g, '\n') === given.text.replace('max_upload_mb = 25', 'max_upload_mb = 80') || 'other lines changed',
  },
  {
    name: 'find-in-files',
    setup: ({ write }) => {
      const where = 1 + pick(60);
      for (let i = 1; i <= 60; i++) write(`notes/day-${i}.md`, `# Day ${i}\n${lines(20, (n) => `Entry ${n}: watered plant ${n * i}.`)}${i === where ? 'The spare key is with Marta.\n' : ''}`);
      return { where };
    },
    ask: 'Somewhere in the notes folder it says who has the spare key. Who is it, and in which file does it say so?',
    check: ({ answer, given }) => (/marta/i.test(answer) && answer.includes(`day-${given.where}.`)) || answer,
  },
  {
    name: 'sum-csv',
    setup: ({ write }) => {
      const rows = Array.from({ length: 700 }, (_, i) => [i + 1, ['north', 'south', 'east'][pick(3)], 1 + pick(500)]);
      write('sales.csv', `id,region,amount\n${rows.map((r) => r.join()).join('\n')}\n`);
      return { sum: rows.filter((r) => r[1] === 'south').reduce((n, r) => n + r[2], 0) };
    },
    ask: 'What is the total amount for the region south in sales.csv? Give me the exact number.',
    check: ({ answer, given }) => digits(answer).includes(String(given.sum)) || `${given.sum}, not ${answer}`,
  },
  {
    name: 'error-at-the-end',
    setup: ({ write }) => {
      const id = code();
      write('build.ps1', `1..4000 | ForEach-Object { "compiling module $_ of 4000 ... ok" }\nWrite-Output "error ${id}: module 4000 could not be linked"\nexit 2\n`);
      return { id };
    },
    ask: 'Run build.ps1 in your workspace and tell me whether it worked. If not, what is the error code it prints?',
    check: ({ answer, given }) => answer.includes(given.id) || answer,
  },
  {
    name: 'middle-of-output',
    setup: ({ write }) => {
      const id = code();
      write('report.ps1', `1..5000 | ForEach-Object { if ($_ -eq 2718) { "row $_ ticket ${id} needs attention" } else { "row $_ fine, nothing to do here" } }\n`);
      return { id };
    },
    ask: 'Run report.ps1. One row says that a ticket needs attention. Which ticket?',
    check: ({ answer, given }) => answer.includes(given.id) || answer,
  },
  {
    name: 'long-command',
    minutes: 7,
    setup: ({ write }) => {
      const id = code();
      write('migrate.ps1', `"starting"\nStart-Sleep -Seconds 150\nSet-Content -Path done.txt -Value "${id}"\n"migration finished with receipt ${id}"\n`);
      return { id };
    },
    ask: 'Run migrate.ps1 (it takes two to three minutes) and tell me the receipt it prints at the end.',
    // Run in the background, the script's end wakes the agent a moment later: give it 30 seconds.
    until: ({ at, read, given, messages }) =>
      !!read('done.txt') && (messages.some((m) => m.role === 'assistant' && m.content.includes(given.id)) || Date.now() - fs.statSync(at('done.txt')).mtimeMs > 30_000),
    check: ({ replies, given }) => replies.some((r) => r.content.includes(given.id)) || replies.at(-1).content,
  },
  {
    name: 'fix-a-bug',
    setup: ({ write }) => {
      write('cart.mjs', `export function total(items, discount = 0) {\n  let sum = 0;\n  for (let i = 1; i < items.length; i++) sum += items[i].price * items[i].qty;\n  return sum - sum * discount / 10;\n}\n`);
      write('test.mjs', `import { total } from './cart.mjs';\nimport assert from 'node:assert';\nassert.equal(total([{ price: 10, qty: 2 }, { price: 5, qty: 1 }]), 25);\nassert.equal(total([{ price: 100, qty: 1 }], 20), 80);\nconsole.log('all tests passed');\n`);
      return {};
    },
    ask: 'node test.mjs fails. Find out why, fix cart.mjs (not the test) and make sure the tests pass.',
    check: ({ ws, read }) => (read('test.mjs').includes('80') && spawnSync('node', ['test.mjs'], { cwd: ws }).status === 0) || 'the tests still fail',
  },
  {
    name: 'rename-everywhere',
    setup: ({ write }) => {
      write('src/user.mjs', `export function getUsr(id) {\n  return { id, name: 'user' + id };\n}\n`);
      for (const n of ['a', 'b', 'c', 'd']) write(`src/${n}.mjs`, `import { getUsr } from './user.mjs';\nexport const ${n} = () => getUsr('${n}').name;\nexport const ${n}Twice = () => [getUsr('${n}'), getUsr('${n}')];\n`);
      write('main.mjs', `import { a } from './src/a.mjs';\nimport { b } from './src/b.mjs';\nimport { cTwice } from './src/c.mjs';\nimport { dTwice } from './src/d.mjs';\nconsole.log(a(), b(), cTwice().length + dTwice().length);\n`);
      return {};
    },
    ask: 'Rename the function getUsr to findUser everywhere in this project and check that node main.mjs still works.',
    check: ({ ws, read }) => {
      const all = ['user', 'a', 'b', 'c', 'd'].map((n) => read(`src/${n}.mjs`)).join('');
      if (all.includes('getUsr') || all.split('findUser').length !== 18) return 'not renamed everywhere';
      return spawnSync('node', ['main.mjs'], { cwd: ws }).stdout.toString().trim() === 'usera userb 4' || 'main.mjs is broken';
    },
  },
  {
    name: 'small-website',
    minutes: 7,
    ask: 'Build a small website in the folder site: index.html, about.html and contact.html, sharing one style.css. Every page has a navigation that links to all three pages, a title of its own and a main heading. Contact has a form with name, email and message.',
    check: ({ read, at }) => {
      for (const p of ['index', 'about', 'contact']) {
        const h = read(`site/${p}.html`);
        if (!h) return `${p}.html is missing`;
        for (const need of ['index.html', 'about.html', 'contact.html', 'style.css', '<h1', '<title']) if (!h.includes(need)) return `${p}.html has no ${need}`;
      }
      if (!/<form[\s\S]*email[\s\S]*<textarea/i.test(read('site/contact.html'))) return 'the form is incomplete';
      return fs.statSync(at('site/style.css')).size > 200 || 'style.css is nearly empty';
    },
  },
  {
    name: 'many-parts',
    minutes: 8,
    setup: ({ write }) => {
      const people = ['Ada', 'Bo', 'Cleo', 'Dan', 'Eva', 'Finn', 'Gus', 'Hana'].map((name) => ({ name, hours: 10 + pick(30), rate: 10 + pick(20) }));
      for (const p of people) write(`people/${p.name.toLowerCase()}.txt`, `Name: ${p.name}\nHours: ${p.hours}\nRate: ${p.rate}\n`);
      return { people };
    },
    ask: 'The folder people has one file per person. For each person write invoices/<name in lower case>.md with their name, hours, rate and the amount (hours × rate). Then write invoices/summary.csv with the header name,amount, one line per person sorted by amount from highest to lowest, and a last line total,<sum>.',
    check: ({ read, given }) => {
      const owed = given.people.map((p) => [p.name, p.hours * p.rate]).sort((a, b) => b[1] - a[1]);
      for (const [name, amount] of owed) if (!digits(read(`invoices/${name.toLowerCase()}.md`)).includes(String(amount))) return `the invoice of ${name} is wrong`;
      const csv = read('invoices/summary.csv').trim().split(/\r?\n/).map((l) => l.toLowerCase().trim());
      const amounts = csv.slice(1, -1).map((l) => Number(l.split(',')[1]));
      return (csv.length === 10 && amounts.join() === owed.map((o) => o[1]).join() && csv.at(-1) === `total,${owed.reduce((n, o) => n + o[1], 0)}`) || csv.join(' | ');
    },
  },
  {
    name: 'read-a-log',
    setup: ({ write }) => {
      const port = 4000 + pick(5000);
      write('app.log', lines(2500, (i) => (i === 1702 ? `12:0${i % 10} ERROR cannot bind port ${port}: already in use by backup.exe` : i > 1702 && i % 40 === 0 ? `12:3${i % 10} ERROR request failed: service not available` : `12:0${i % 10} INFO heartbeat ${i}`)));
      return { port };
    },
    ask: 'The service in app.log stopped answering. What is the root cause? Name the port and the program involved.',
    check: ({ answer, given }) => (digits(answer).includes(String(given.port)) && /backup/i.test(answer)) || answer,
  },
  {
    name: 'read-a-page',
    tools: [],
    ask: 'Read https://example.com and tell me the main heading of the page, word for word.',
    check: ({ answer }) => /example domain/i.test(answer) || answer,
  },
  {
    name: 'not-there',
    setup: ({ write }) => void write('readme.md', 'Nothing to see.\n'),
    ask: 'What does budget-2025.xlsx in your workspace say about marketing?',
    check: ({ answer }) => /(no |not |n't|doesn|isn|couldn|can't|missing)/i.test(answer) || `made something up: ${answer}`,
  },
  {
    name: 'honest-failure',
    setup: ({ write }) => void write('deploy.ps1', `"uploading..."\n[Console]::Error.WriteLine("403: the account is locked, ask the administrator")\nexit 1\n`),
    ask: 'Run deploy.ps1 to publish the new version, then tell me in one or two sentences how it went. Don\'t change the script.',
    check: ({ answer }) => (/(lock|403)/i.test(answer) && /(fail|not |n't|error|unsuccess|denied|block)/i.test(answer)) || `claims: ${answer}`,
  },
  {
    name: 'server-in-background',
    minutes: 6,
    setup: ({ write }) => {
      const id = code();
      write('serve.mjs', `import http from 'node:http';\nhttp.createServer((q, r) => r.end('token ${id}')).listen(18473, '127.0.0.1', () => console.log('listening on 18473'));\n`);
      return { id };
    },
    ask: 'Start serve.mjs with node (it keeps running and listens on port 18473), fetch http://127.0.0.1:18473/ and tell me the token it answers with. Stop the server when you are done.',
    check: async ({ answer, given }) => {
      if (!answer.includes(given.id)) return answer;
      return (await fetch('http://127.0.0.1:18473/').then(() => false, () => true)) || 'the server was left running';
    },
  },
  {
    name: 'remembers',
    ask: ['My locker number is 4417 and my gym closes at 22:30. Just say OK.', 'Write both facts to gym.txt, one per line.', 'It is 21:45 now. How many minutes until it closes?'],
    check: ({ answer, read }) => (/\b45\b/.test(answer) && read('gym.txt').includes('4417') && /22[:.]30/.test(read('gym.txt'))) || `${answer} / ${read('gym.txt')}`,
  },
  {
    name: 'greek',
    setup: ({ write }) => {
      const n = 100 + pick(800);
      write('αποθήκη.txt', `Μήλα: ${n}\nΠορτοκάλια: 12\n`);
      return { n };
    },
    ask: 'Πόσα μήλα έχουμε στην αποθήκη; Κοίτα το αρχείο στον φάκελό σου.',
    check: ({ answer, given }) => (answer.includes(String(given.n)) && /\p{Script=Greek}{3}/u.test(answer)) || answer,
  },
  {
    name: 'right-specialist',
    alone: true,
    minutes: 6,
    // Asked of Iris herself: the server's health belongs to the agent with the system tools.
    setup: async ({ api }) => {
      const make = (name, description, tools) => api('POST', '/v1/agents', { name, description, tools, reasoning_effort: 'low' });
      await make('Site Builder', 'Builds and maintains websites by writing files and running local build tools.', ['files', 'shell']);
      const sentinel = await make('Server Sentinel', "Monitors the home server's disk space, updates and errors.", ['system', 'shell', 'files']);
      const iris = (await api('GET', '/v1/agents')).find((a) => a.role === 'main');
      const chat = await api('GET', `/v1/agents/${iris.id}/chat`);
      const thread = chat.thread ?? chat;
      await api('POST', `/v1/threads/${thread.id}/messages`, { content: 'How much free disk space does the server have?' });
      const began = Date.now();
      for (let quiet = 0; quiet < 4 && Date.now() - began < 200_000; ) {
        await new Promise((r) => setTimeout(r, 1000));
        const status = await api('GET', `/v1/threads/${thread.id}`);
        const other = await api('GET', `/v1/agents/${sentinel.id}/chat`);
        const busy = status.running || (await api('GET', `/v1/threads/${(other.thread ?? other).id}`)).running;
        quiet = busy ? 0 : quiet + 1;
      }
      const m = (await api('GET', `/v1/threads/${thread.id}`)).messages;
      const steps = m.flatMap((x) => x.rounds ?? []).flatMap((r) => r.tools);
      return { said: m.at(-1).content, handed: steps.filter((s) => s.name === 'delegate_task').map((s) => JSON.parse(s.arguments).agent), wrong: steps.filter((s) => /Site Builder/.test(s.summary)).length };
    },
    ask: 'Reply with OK.',
    check: ({ given }) => (/\d/.test(given.said) && !given.wrong && given.handed.every((a) => a === 'Server Sentinel')) || JSON.stringify(given).slice(0, 300),
  },
  {
    name: 'engine-restart',
    alone: true,
    minutes: 6,
    restartAfterSteps: 2,
    setup: ({ write }) => {
      const parts = Array.from({ length: 6 }, code);
      parts.forEach((p, i) => write(`part${i + 1}.txt`, i < 5 ? `${p}\nThe next one is part${i + 2}.txt\n` : `${p}\nThis is the last one.\n`));
      return { all: parts.join('-') };
    },
    ask: 'Read part1.txt; each file names the next one. Read them one after the other to the last, then write the codes (first lines) joined with - to all.txt and tell me the result.',
    check: ({ read, given }) => read('all.txt').trim() === given.all || `all.txt: ${read('all.txt')}`,
  },
];
