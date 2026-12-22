// Keeps a scrolling box on its newest text until the user scrolls up to read;
// back at the bottom, it follows again.
//
// Only the user can stop it (wheel, touch, keys, dragging the scroll bar).
// The view also moves up by itself, when text above is replaced by something
// shorter ("Thinking…" goes, steps fold into one line), and that must not count.
//
// It glides down as text arrives instead of jumping a line at a time, and holds still
// while the user is scrolling, touching or selecting text.
import { motionOff } from './still.ts';

/** Still "at the bottom" this close to it, in px. */
const NEAR = 60;
/** A scroll this soon after a wheel, touch or key press is the user's, in ms. */
const GESTURE = 700;
/** Nothing moves by itself this soon after the user scrolled, in ms. */
const HANDS_OFF = 150;
/** Further from the bottom than this part of the box: jump there, don't glide. */
const FAR = 0.6;
/** The glide covers about two thirds of what is left in this time, in ms (on any screen). */
const PACE = 70;
/** A folded part that hasn't grown for this long is open, in ms. */
const UNFOLD = 400;
/** How long a jump to an older message may take, in ms. */
const JUMP = 1500;
const UP_KEYS = new Set(['ArrowUp', 'PageUp', 'Home', 'Tab', ' ']);

export class Follower {
  /** Following the newest text. */
  pinned = true;
  private onaway: (away: boolean) => void;
  private box: HTMLElement | null = null;
  private lastTop = 0;
  private lastGesture = -Infinity;
  private held = false;
  private jumpUntil = -Infinity;
  private frame = 0;
  private lastFrame = 0;

  /** `onaway` hears when the view leaves the newest text for good, or returns to it. */
  constructor(onaway: (away: boolean) => void = () => {}) {
    this.onaway = onaway;
  }

  private get bottom() {
    const b = this.box;
    return !b || b.scrollHeight - b.scrollTop - b.clientHeight < NEAR;
  }

  private toBottom() {
    if (!this.box) return;
    this.box.scrollTop = this.box.scrollHeight;
    this.lastTop = this.box.scrollTop;
    this.onaway(false);
  }

  /** The user has the view right now: a finger or button down, or a scroll just made. */
  private get inUse() {
    return this.held || performance.now() - this.lastGesture < HANDS_OFF;
  }

  /** Down to the newest text, a part of the way each frame. */
  private glide() {
    if (!this.box || this.frame) return;
    if (typeof requestAnimationFrame === 'undefined') return this.toBottom();
    if (this.inUse) this.frame = requestAnimationFrame(this.step);
    else this.move();
  }

  private step = () => {
    this.frame = 0;
    if (!this.box || !this.pinned) return;
    if (this.inUse) this.glide();
    else this.move();
  };

  private move() {
    const b = this.box!;
    const left = b.scrollHeight - b.scrollTop - b.clientHeight;
    if (left < 1) return;
    if (left > b.clientHeight * FAR || document.hidden || motionOff()) return this.toBottom();
    const now = performance.now();
    const took = Math.min(50, Math.max(4, now - this.lastFrame > 200 ? 16 : now - this.lastFrame));
    this.lastFrame = now;
    const before = b.scrollTop;
    b.scrollTop = before + Math.max(1, Math.round(left * (1 - Math.exp(-took / PACE))));
    this.lastTop = b.scrollTop;
    // (As far down as it goes: a fraction of a pixel can stay on zoomed screens.)
    if (this.lastTop > before) this.frame = requestAnimationFrame(this.step);
  }

  /** Go to the newest text and stay with it. `smooth`: glide there if it's near. */
  stick = (smooth = false) => {
    this.pinned = true;
    this.lastGesture = -Infinity;
    this.jumpUntil = -Infinity;
    if (smooth) this.glide();
    else this.toBottom();
    this.onaway(false);
  };

  /** Let go: the app is about to show an older message (opened from search). */
  release = () => {
    this.pinned = false;
    this.jumpUntil = performance.now() + JUMP;
  };

  /** Starts watching `box`, whose text is in `content`. Returns the clean-up. */
  attach(box: HTMLElement, content: HTMLElement): () => void {
    this.box = box;
    this.lastTop = box.scrollTop;
    const gesture = () => (this.lastGesture = performance.now());
    const onwheel = (e: WheelEvent) => {
      // On the way back down: nothing to hold still for.
      if (e.deltaY > 0) this.lastGesture = -Infinity;
      if (e.deltaY >= 0 || e.ctrlKey) return;
      // Scrolling up inside something of its own (a long output) isn't about this box.
      for (let el = e.target as HTMLElement | null; el && el !== box; el = el.parentElement) if (el.scrollTop > 0) return;
      gesture();
      // Let go at once: a smooth wheel only starts moving a frame later, and new text
      // arriving in between would pull the view back down.
      if (box.scrollTop > 0) this.pinned = false;
    };
    const onkeydown = (e: KeyboardEvent) => {
      const typing = (e.target as HTMLElement | null)?.closest?.('input, textarea');
      if (UP_KEYS.has(e.key) && !typing) gesture();
    };
    const onpointerdown = () => (this.held = true);
    const onpointerup = () => {
      if (this.held) gesture();
      this.held = false;
    };
    // Opening something folded (details, steps): it's read from its top, so the view stays.
    // Still at the bottom once it's open: go on following.
    let opening: ReturnType<typeof setTimeout> | undefined;
    const opened = () => {
      opening = undefined;
      if (this.box !== box || this.pinned) return;
      if (this.bottom) this.pinned = true;
      else this.onaway(true);
    };
    const wait = () => {
      clearTimeout(opening);
      opening = setTimeout(opened, UNFOLD);
    };
    const onclick = (e: Event) => {
      if (!this.pinned || !(e.target as HTMLElement | null)?.closest?.('[aria-expanded]')) return;
      this.pinned = false;
      wait();
      // (Counted from when it starts to move: a busy computer takes a while to draw it.)
      if (typeof requestAnimationFrame !== 'undefined') requestAnimationFrame(() => requestAnimationFrame(() => opening && wait()));
    };
    const onscroll = () => {
      const top = box.scrollTop;
      const byUser = this.held || performance.now() - this.lastGesture < GESTURE;
      if (byUser && top < this.lastTop - (this.pinned ? 2 : 0)) {
        // Stays the user's while it glides on (touch, smooth wheels).
        gesture();
        this.pinned = false;
      } else if (this.bottom && (top > this.lastTop || !byUser) && performance.now() > this.jumpUntil) {
        this.pinned = true;
      }
      this.lastTop = top;
      if (this.pinned) {
        this.onaway(false);
        this.glide();
      } else this.onaway(!this.bottom);
    };
    const observer = new ResizeObserver(() => {
      if (opening) wait();
      if (this.pinned) this.glide();
      else this.onaway(!this.bottom);
    });
    observer.observe(box);
    observer.observe(content);
    const passive = { passive: true };
    box.addEventListener('scroll', onscroll, passive);
    box.addEventListener('wheel', onwheel, passive);
    box.addEventListener('touchmove', gesture, passive);
    box.addEventListener('pointerdown', onpointerdown, passive);
    box.addEventListener('click', onclick, passive);
    window.addEventListener('pointerup', onpointerup, passive);
    window.addEventListener('pointercancel', onpointerup, passive);
    window.addEventListener('keydown', onkeydown, passive);
    return () => {
      observer.disconnect();
      clearTimeout(opening);
      if (this.frame) cancelAnimationFrame(this.frame);
      this.frame = 0;
      box.removeEventListener('scroll', onscroll);
      box.removeEventListener('wheel', onwheel);
      box.removeEventListener('touchmove', gesture);
      box.removeEventListener('pointerdown', onpointerdown);
      box.removeEventListener('click', onclick);
      window.removeEventListener('pointerup', onpointerup);
      window.removeEventListener('pointercancel', onpointerup);
      window.removeEventListener('keydown', onkeydown);
      this.box = null;
    };
  }
}
