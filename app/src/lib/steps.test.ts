import assert from 'node:assert/strict';
import { test } from 'node:test';
import { askedFor, commandOf, noteOf, purposeOf, continues, fromEngine, planOf, repeatedBelow, saidEarlier, stepTitle, thought } from './steps.ts';
import type { Message, ToolStep } from './types.ts';

const step = (o: Partial<ToolStep>) => ({ id: '1', name: 'run_command', arguments: '{"command":"Get-Item\\n  a"}', status: 'done', summary: 'Ran `Get-Item a` · exit 0', output: '', started_at: 0, finished_at: 1, ...o }) as ToolStep;
const msg = (o: Partial<Message>) => ({ id: 'm', role: 'assistant', content: '', created_at: 0, rounds: [], ...o }) as Message;

test('commands are named, with their text on one line beside it', () => {
  assert.equal(stepTitle(step({})), 'Ran a command');
  assert.equal(stepTitle(step({ status: 'error' })), 'A command failed');
  assert.equal(commandOf(step({})), 'Get-Item a');
  assert.equal(commandOf(step({ arguments: '{broken' })), '');
  assert.equal(stepTitle(step({ name: 'write_file', summary: 'Wrote a.txt · auto-approved' })), 'Wrote a.txt');
});

test('the user’s own messages are told from the engine’s', () => {
  assert.ok(fromEngine('[I.R.I.S. update] Bee has finished'));
  assert.ok(fromEngine('[Routine: check] go'));
  assert.ok(fromEngine('[Task from Iris — coordinator] x'));
  assert.ok(!fromEngine('[Deep research] tides'));
  assert.ok(!fromEngine('[Voice call] hi'));
  assert.ok(!fromEngine('[1] is a footnote'));
});

test('“finished its task” hides only when the reply below opens with it', () => {
  const update = msg({ role: 'user', content: '[I.R.I.S. update] Bee has finished' });
  const reply = msg({ rounds: [{ reasoning: '', content: '', tools: [step({ name: 'check_task' })] }] });
  assert.ok(repeatedBelow(update, reply));
  assert.ok(!repeatedBelow(update, msg({})));
  assert.ok(!repeatedBelow(update, undefined));
  assert.ok(!repeatedBelow(msg({ role: 'user', content: 'hi' }), reply));
});

test("a step waiting for you says so, and an approval shows all of it", () => {
  assert.equal(stepTitle(step({ status: "awaiting_approval" })), "Wants to run a command");
  assert.equal(askedFor("{\"command\":\"a\\nb\"}"), "a\nb");
  assert.equal(askedFor("{}"), "");
  assert.equal(askedFor("{bad"), "{bad");
});

test('the latest saved plan is the one shown', () => {
  const plan = (status: string, args: unknown) => step({ name: 'update_plan', status: status as ToolStep['status'], arguments: typeof args === 'string' ? args : JSON.stringify(args) });
  const round = (...tools: ToolStep[]) => ({ reasoning: '', content: '', tools });
  const one = plan('done', { steps: [{ step: 'Look', status: 'doing' }, { step: 'Build' }] });
  const two = plan('done', { steps: [{ step: 'Look', status: 'done' }, { step: 'Build', status: 'in_progress' }] });
  assert.equal(planOf([round(step({}))]), null);
  assert.deepEqual(planOf([round(one), round(two), round(plan('error', { steps: [] }))]), [{ step: 'Look', status: 'done' }, { step: 'Build', status: 'doing' }]);
  assert.equal(planOf([round(plan('done', '{broken'))]), null);
});

test('a command goes by what it is for', () => {
  const step = (status: 'done' | 'error', args: object) => ({ id: '1', name: 'run_command', status, summary: '', output: '', arguments: JSON.stringify(args) }) as unknown as ToolStep;
  const named = step('done', { command: 'Get-PSDrive C', purpose: 'Check free disk space.' });
  assert.equal(purposeOf(named.arguments), 'Check free disk space');
  assert.equal(stepTitle(named), 'Check free disk space');
  assert.equal(noteOf(named), '');
  const failed = step('error', { command: 'Get-PSDrive C', purpose: 'Check free disk space' });
  assert.equal(stepTitle(failed) + ' / ' + noteOf(failed), 'A command failed / Check free disk space');
  // Without one (older chats) its text stands next to it.
  const old = step('done', { command: 'Get-PSDrive C' });
  assert.equal(stepTitle(old) + ' / ' + noteOf(old), 'Ran a command / Get-PSDrive C');
  assert.equal(askedFor('{"action":"restart","delay_minutes":5}'), 'action: restart\ndelay minutes: 5');
});

test('thoughts are one sentence: the last whole one', () => {
  assert.equal(thought('The user wants the disk space. I should run **Get-PSDrive** first. Then may'), 'I should run Get-PSDrive first.');
  assert.equal(thought('Hm'), 'Hm');
  assert.equal(thought('The user wa', true), '');
  assert.equal(thought('The user wants a table. I sho', true), 'The user wants a table.');
  assert.equal(thought('- Check `a.txt` for the port number.\n```js\nlet a = 1.\n```'), 'Check a.txt for the port number.');
  assert.equal(thought('  \n'), '');
});

test('an answer given before the plan was ticked off is still an answer', () => {
  const round = (content: string, ...tools: ToolStep[]) => ({ reasoning: '', content, tools });
  assert.deepEqual(saidEarlier([round('Let me look.', step({})), round('Here it is: …'), round('', step({}))]).map((r) => r.content), ['Here it is: …']);
});

test('replies minutes apart read as one', () => {
  assert.ok(continues(msg({ created_at: 60_000 }), msg({})));
  assert.ok(!continues(msg({ created_at: 600_000 }), msg({})));
  assert.ok(!continues(msg({}), msg({ role: 'user' })));
});
