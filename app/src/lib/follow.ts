// Keeps a scrolling box on its newest text until the user scrolls up to read;
// back at the bottom, it follows again.
//
// Only the user can stop it (wheel, touch, keys, dragging the scroll bar).
// The view also moves up by itself, when text above is replaced by something
// shorter ("Thinking…" goes, steps fold into one line), and that must not count.

/** Still "at the bottom" this close to it, in px. */
const NEAR = 60;
/** A scroll this soon after a wheel, touch or key press is the user's, in ms. */
const GESTURE = 700;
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

  /** Go to the newest text and stay with it. */
  stick = () => {
    this.pinned = true;
    this.lastGesture = -Infinity;
    this.jumpUntil = -Infinity;
    this.toBottom();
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
      if (e.deltaY < 0) gesture();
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
    const onscroll = () => {
      const top = box.scrollTop;
      const byUser = this.held || performance.now() - this.lastGesture < GESTURE;
      if (top < this.lastTop - 2 && byUser) {
        // Stays the user's while it glides on (touch, smooth wheels).
        gesture();
        this.pinned = false;
      } else if (this.bottom && performance.now() > this.jumpUntil) {
        this.pinned = true;
      }
      this.lastTop = top;
      if (this.pinned) {
        if (this.bottom) this.onaway(false);
        else this.toBottom();
      } else this.onaway(!this.bottom);
    };
    const observer = new ResizeObserver(() => {
      if (this.pinned) this.toBottom();
      else this.onaway(!this.bottom);
    });
    observer.observe(box);
    observer.observe(content);
    const passive = { passive: true };
    box.addEventListener('scroll', onscroll, passive);
    box.addEventListener('wheel', onwheel, passive);
    box.addEventListener('touchmove', gesture, passive);
    box.addEventListener('pointerdown', onpointerdown, passive);
    window.addEventListener('pointerup', onpointerup, passive);
    window.addEventListener('pointercancel', onpointerup, passive);
    window.addEventListener('keydown', onkeydown, passive);
    return () => {
      observer.disconnect();
      box.removeEventListener('scroll', onscroll);
      box.removeEventListener('wheel', onwheel);
      box.removeEventListener('touchmove', gesture);
      box.removeEventListener('pointerdown', onpointerdown);
      window.removeEventListener('pointerup', onpointerup);
      window.removeEventListener('pointercancel', onpointerup);
      window.removeEventListener('keydown', onkeydown);
      this.box = null;
    };
  }
}

/** `use:follow={live}`: a small box (one child) that follows its text while `live`. */
export function follow(box: HTMLElement, live: boolean) {
  const f = new Follower();
  f.pinned = live;
  const stop = f.attach(box, box.firstElementChild as HTMLElement);
  if (live) f.stick();
  return {
    update(now: boolean) {
      if (now && !live) f.stick();
      live = now;
    },
    destroy: stop,
  };
}
