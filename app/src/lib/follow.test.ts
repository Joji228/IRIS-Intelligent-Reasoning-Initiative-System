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
