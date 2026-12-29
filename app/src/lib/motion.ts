// How things come and go, the same everywhere: menus and windows grow out of where they
// belong and shrink back, folded parts slide open. All of it obeys Settings → Look & chat →
// Animations.
import { cubicInOut, cubicOut } from 'svelte/easing';
import { slide, type TransitionConfig } from 'svelte/transition';
import { motionOff } from './still';

const len = (ms: number) => (motionOff() ? 0 : ms);

/** A menu, window or note. `from`: the corner it grows out of (a CSS transform-origin). */
export function pop(_node: Element, { from = 'center', duration = 170 }: { from?: string; duration?: number } = {}): TransitionConfig {
  return {
    duration: len(duration),
    easing: cubicOut,
    css: (t) => `opacity: ${t}; transform: scale(${0.94 + 0.06 * t}); transform-origin: ${from};`,
  };
}

/** The dark layer behind a window. */
export function dim(_node: Element, { duration = 170 }: { duration?: number } = {}): TransitionConfig {
  return { duration: len(duration), css: (t) => `opacity: ${t}` };
}

/** A folded part opening in place: taller ones take a little longer. */
export function fold(node: Element): TransitionConfig {
  const ms = Math.min(300, 140 + (node as HTMLElement).offsetHeight * 0.25);
  return slide(node, { duration: len(ms), easing: cubicInOut });
}

/** A note in the corner: comes in from the side. */
export function aside(_node: Element): TransitionConfig {
  return { duration: len(220), easing: cubicOut, css: (t) => `opacity: ${t}; transform: translateX(${(1 - t) * 24}px) scale(${0.96 + 0.04 * t});` };
}

/** For a `.segmented` switch: one highlight that glides to the chosen button. */
export function glide(node: HTMLElement) {
  const pill = document.createElement('span');
  pill.className = 'segmented-pill';
  pill.setAttribute('aria-hidden', 'true');
  node.append(pill);
  let placed = false;
  const place = () => {
    const on = node.querySelector<HTMLElement>(':scope > button.on');
    if (!on || !on.offsetWidth) {
      pill.style.opacity = '0';
      placed = false;
      return;
    }
    // The first time it is just there.
    pill.style.transition = placed && !motionOff() ? '' : 'none';
    pill.style.opacity = '1';
    pill.style.width = `${on.offsetWidth}px`;
    pill.style.height = `${on.offsetHeight}px`;
    pill.style.transform = `translate(${on.offsetLeft}px, ${on.offsetTop}px)`;
    placed = true;
  };
  node.classList.add('glides');
  place();
  const changed = new MutationObserver(place);
  changed.observe(node, { subtree: true, attributes: true, attributeFilter: ['class'] });
  const resized = new ResizeObserver(() => {
    placed = false; // (another size: just there, no gliding)
    place();
  });
  resized.observe(node);
  return {
    destroy() {
      changed.disconnect();
      resized.disconnect();
      pill.remove();
    },
  };
}
