// Auto-scroll (follow.ts) against a stand-in for a scrolling box.
import assert from 'node:assert/strict';
import { beforeEach, test } from 'node:test';
import { Follower } from './follow.ts';

let resized = () => {};
const win = new EventTarget();
Object.assign(globalThis, {
  window: win,
  ResizeObserver: class {
    constructor(cb: () => void) {
      resized = cb;
    }
    observe() {}
    disconnect() {}
  },
});

class Box extends EventTarget {
  clientHeight = 500;
  scrollHeight = 2000;
  top = 0;
  get scrollTop() {
    return this.top;
  }
  set scrollTop(v: number) {
    this.top = Math.max(0, Math.min(v, this.scrollHeight - this.clientHeight));
  }
  /** The content's height changes; a browser keeps the position inside it. */
  size(h: number, tell = true) {
    this.scrollHeight = h;
    this.scrollTop = this.top;
    if (tell) resized();
    this.dispatchEvent(new Event('scroll'));
  }
  wheel(dy: number) {
    this.dispatchEvent(Object.assign(new Event('wheel'), { deltaY: dy }));
    this.scrollTop = this.top + dy;
    this.dispatchEvent(new Event('scroll'));
  }
  get behind() {
    return this.scrollHeight - this.top - this.clientHeight;
  }
}

let box: Box, f: Follower, away: boolean;
beforeEach(() => {
  box = new Box();
  away = false;
  f = new Follower((v) => (away = v));
  f.attach(box as unknown as HTMLElement, {} as HTMLElement);
  f.stick();
});

test('follows text as it grows', () => {
  for (let h = 2000; h < 4000; h += 90) box.size(h);
  assert.equal(box.behind, 0);
});

test('text that shrinks and grows again does not stop it', () => {
  box.size(1700, false); // the browser moved the view up by itself
  box.size(2400);
  assert.equal(box.behind, 0);
  assert.equal(away, false);
});

test('scrolling up stops it, even by a little, and offers the way back', () => {
  box.wheel(-30);
  box.size(2600);
  assert.equal(box.top, 1470);
  assert.equal(away, true);
  f.stick();
  assert.equal(box.behind, 0);
  assert.equal(away, false);
});

test('scrolling back to the bottom follows again', () => {
  box.wheel(-600);
  box.size(2600);
  box.wheel(5000);
  box.size(3000);
  assert.equal(box.behind, 0);
});

test('a jump to an older message is left alone', () => {
  f.release();
  box.scrollTop = 1480; // the first bit of a smooth scroll, still near the bottom
  box.dispatchEvent(new Event('scroll'));
  box.scrollTop = 300;
  box.dispatchEvent(new Event('scroll'));
  box.size(2100);
  assert.equal(box.top, 300);
});

test('a wheel turned up lets go at once, before the view has moved', () => {
  box.dispatchEvent(Object.assign(new Event('wheel'), { deltaY: -100 }));
  box.size(2300); // new text, a frame before the smooth wheel starts
  assert.equal(box.top, 1500);
  box.scrollTop = 1499; // its first, tiny step must not count as "back at the bottom"
  box.dispatchEvent(new Event('scroll'));
  box.size(2400);
  assert.equal(box.top, 1499);
});

test('glides to new text, and holds still while the view is in use', () => {
  let frames: (() => void)[] = [];
  const run = (n: number) => {
    for (let i = 0; i < n && frames.length; i++) frames.shift()!();
  };
  Object.assign(globalThis, {
    requestAnimationFrame: (cb: () => void) => frames.push(cb),
    cancelAnimationFrame: () => (frames = []),
    document: { hidden: false, documentElement: { dataset: { motion: 'always' } } },
  });
  try {
    box.size(2100);
    assert.ok(box.top > 1500 && box.top < 1600);
    run(120);
    assert.equal(box.behind, 0);
    box.dispatchEvent(new Event('pointerdown')); // selecting text
    box.size(2200);
    run(20);
    assert.equal(box.top, 1600);
    // Far behind (a chat just opened): there at once.
    win.dispatchEvent(new Event('pointerup'));
    f.stick();
    box.size(9000);
    run(1);
    assert.equal(box.behind, 0);
  } finally {
    for (const k of ['requestAnimationFrame', 'cancelAnimationFrame', 'document']) delete (globalThis as Record<string, unknown>)[k];
  }
});

/** A click on something that folds. */
const unfold = () => box.dispatchEvent(Object.defineProperty(new Event('click'), 'target', { value: { closest: (s: string) => s === '[aria-expanded]' } }));

test('opening something folded keeps its place, and it follows again from the bottom', async () => {
  unfold();
  box.scrollHeight = 2900;
  resized();
  assert.equal(box.top, 1500);
  await new Promise((r) => setTimeout(r, 450));
  resized();
  assert.equal(box.top, 1500);
  assert.equal(away, true);
  // A small one, with the newest text still in view: go on following.
  f.stick();
  unfold();
  box.scrollHeight += 20;
  resized();
  await new Promise((r) => setTimeout(r, 450));
  box.size(3400);
  assert.equal(box.behind, 0);
});
