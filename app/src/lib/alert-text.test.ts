import assert from 'node:assert/strict';
import { test } from 'node:test';
import { allClear, approvalAlert, heldAlert, replyAlert } from './alert-text.ts';
import { splitDetails } from './details.ts';
import { plain } from './text.ts';

const reply = (content: string, more = {}) => ({ role: 'assistant' as const, status: 'complete' as const, content, error: null, rounds: [], ...more });
const asks = (question: string) => [{ reasoning: '', content: '', tools: [{ id: '1', name: 'ask_user', arguments: JSON.stringify({ question }), status: 'done' as const, summary: '', output: '' }] }] as never;

test('a report reads as its verdict, without its details', () => {
  assert.equal(plain('**All fine, 2 things to look at.**\n\n- Clean up `C:\\iris`\n- Run a [scan](https://x.y)\n\n[details]\nCPU 2%'), 'All fine, 2 things to look at. Clean up C:\\iris Run a scan');
  assert.equal(plain('Put [details] in the middle'), 'Put [details] in the middle');
  assert.equal(plain('Look:\n```visual Disk\n<b>x</b>\n```\nHalf full'), 'Look: Half full');
  assert.equal(plain('_really_ file_name_here'), 'really file_name_here');
  assert.equal(plain('one two three', 8), 'one two…');
});

test('which replies notify', () => {
  assert.deepEqual(replyAlert('Atlas', reply('**Done.** It works')), { title: 'Atlas is done', body: 'Done. It works' });
  const steps = [{ reasoning: '', content: 'Let me look.', tools: [{ name: 'run_command' }] }, { reasoning: '', content: 'Half full.', tools: [] }, { reasoning: '', content: 'All ticked off.', tools: [] }] as never;
  assert.equal(replyAlert('Atlas', reply('Let me look. Half full.', { rounds: steps }))?.body, 'Half full.');
  assert.equal(replyAlert('Atlas', reply('Done'), '[Task from Iris — your team] go'), null);
  assert.equal(replyAlert('Atlas', reply('`HEARTBEAT_OK`.')), null);
  assert.equal(replyAlert('Atlas', reply('half', { status: 'cancelled' })), null);
  assert.deepEqual(replyAlert('Atlas', reply('', { rounds: asks('Which site?') })), { title: 'Atlas has a question', body: 'Which site?' });
  assert.deepEqual(replyAlert('Atlas', reply('', { status: 'error', error: 'No credit' })), { title: "Atlas couldn't finish", body: 'No credit' });
  assert.ok(!allClear('HEARTBEAT_OK but the disk is full'));
});

test('the morning brief and what was held back', () => {
  assert.equal(replyAlert('Iris', reply('Two things'), '[Routine: Morning brief] Facts')?.title, 'Your morning brief');
  assert.equal(heldAlert([]), null);
  const one = { title: 'Atlas is done', body: 'It works' };
  assert.deepEqual(heldAlert([one]), one);
  const many = heldAlert([1, 2, 3, 4, 5].map((n) => ({ title: `Agent ${n}`, body: 'x' })))!;
  assert.equal(many.title, '5 things came in while it was quiet');
  assert.equal(many.body, 'Agent 2: x\nAgent 3: x\nAgent 4: x\nAgent 5: x\nand 1 more');
});

test('an approval says what it is for', () => {
  assert.equal(approvalAlert('Nova', { summary: 'Run a command: del x', arguments: '{"command":"del x","purpose":"Deleting x"}' }).body, 'Deleting x');
  assert.equal(approvalAlert('Nova', { summary: 'Change a setting', arguments: 'nope' }).body, 'Change a setting');
});

test('a report splits at its details line, closed or not', () => {
  assert.deepEqual(splitDetails('**Fine.**\n\n[details]\nCPU 2%\n[/details]\n'), { spoken: '**Fine.**', details: 'CPU 2%' });
  assert.deepEqual(splitDetails('Fine.\n[details]\n    code first'), { spoken: 'Fine.', details: 'code first' });
  assert.deepEqual(splitDetails('No [details] here'), { spoken: 'No [details] here', details: null });
});
