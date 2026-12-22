import assert from 'node:assert/strict';
import { test } from 'node:test';
import { ACTS, FACES, NUDGES, POKES, POOLS, lookOf, pickAct } from './orbs.ts';

test('the mascot only uses faces that exist', () => {
  const used = [...Object.values(POOLS).flat(), ...[...ACTS, ...NUDGES, ...POKES].flatMap((a) => (a.faces ?? []).map(([, f]) => f))];
  assert.deepEqual(used.filter((f) => !(f in FACES)), []);
});

test('it always finds something to do, and everything gets its turn', () => {
  for (const from of [ACTS, NUDGES, POKES]) {
    const seen = new Set(Array.from({ length: 5000 }, (_, i) => pickAct(from, i / 5000)));
    assert.equal(seen.size, from.length);
    assert.ok(from.includes(pickAct(from, 1)));
  }
});

test('its faces follow each other in time and end before the act does', () => {
  for (const a of [...ACTS, ...NUDGES, ...POKES]) {
    const at = (a.faces ?? []).map(([ms]) => ms);
    assert.deepEqual(at, [...at].sort((x, y) => x - y), a.name);
    assert.ok(at.every((ms) => ms < a.ms), a.name);
  }
});

test('it turns its head a little, never off the ball', () => {
  for (const [name, face] of Object.entries(FACES)) assert.ok(lookOf(face).every((v) => Math.abs(v) < 25), name);
});
