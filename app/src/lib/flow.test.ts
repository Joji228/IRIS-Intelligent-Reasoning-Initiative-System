import assert from 'node:assert/strict';
import { test } from 'node:test';
import { mend, nextWords } from './flow.ts';

test('nothing is lost, whatever the pieces', () => {
  for (const text of ['', 'Hi', 'Καλημέρα! '.repeat(80), 'x'.repeat(500), '👩‍💻🎉'.repeat(60), 'a\nb  c\t'.repeat(40)]) {
    let shown = '';
    let left = text;
    let turns = 0;
    while (left) {
      const [now, later] = nextWords(left);
      assert.ok(now.length > 0);
      assert.ok(!/[\uD800-\uDBFF]$/.test(now), 'cut an emoji in half');
      shown += now;
      left = later;
      assert.ok(++turns < 60);
    }
    assert.equal(shown, text);
  }
});

test('words stay whole, and all of it comes when asked', () => {
  const [now, later] = nextWords('one two three four five six seven');
  assert.match(now, /\s$/);
  assert.match(later, /^\w/);
  assert.deepEqual(nextWords('one two three four five six seven', true), ['one two three four five six seven', '']);
});

test('marks that are not closed yet do not show', () => {
  assert.equal(mend('This is **very impor'), 'This is **very impor**');
  assert.equal(mend('This is **very important*'), 'This is **very important**');
  assert.equal(mend('This is **very**'), 'This is **very**');
  assert.equal(mend('This is **'), 'This is ');
  assert.equal(mend('Run `npm te'), 'Run `npm te`');
  assert.equal(mend('Run `'), 'Run ');
  assert.equal(mend('See [the docs](https://exa'), 'See the docs');
  assert.equal(mend('See [the do'), 'See the do');
  assert.equal(mend('See [the docs](https://example.com)'), 'See [the docs](https://example.com)');
  assert.equal(mend('| Name | Size |\n|---'), '');
  assert.equal(mend('| Name | Size |\n|---|---|\n| a'), '| Name | Size |\n|---|---|\n| a');
  assert.equal(mend('```js\nlet a = `x'), '```js\nlet a = `x');
  assert.equal(mend('- one\n- **two'), '- one\n- **two**');
  assert.equal(mend('2 * 3 is six'), '2 * 3 is six');
});
