<script lang="ts" module>
  // Quiet orbs near the mouse look at it: one listener for all of them, at most ~12 times
  // a second. A finger has no hover, so touch doesn't count.
  type Watcher = (x: number, y: number) => void;
  const watchers = new Set<Watcher>();
  let lastLook = 0;
  function onPointer(e: PointerEvent) {
    if (e.pointerType !== 'mouse' || e.timeStamp - lastLook < 80) return;
    lastLook = e.timeStamp;
    for (const w of watchers) w(e.clientX, e.clientY);
  }
  function watchPointer(w: Watcher) {
    if (!watchers.size) window.addEventListener('pointermove', onPointer, { passive: true });
    watchers.add(w);
    return () => {
      watchers.delete(w);
      if (!watchers.size) window.removeEventListener('pointermove', onPointer);
    };
  }
</script>

<script lang="ts">
  // An agent's face: a small planet in the agent's color with eyes and an orbiting ring
  // (2D take on the I.R.I.S. orb). Its state (thinking, searching, reading, working, waiting,
  // done, failed, asleep...) sets the faces it morphs between and how it moves; with nothing
  // to do it rests, and now and then does something small (ACTS in orbs.ts). Rail orbs also
  // get a speech bubble saying what they do.
  //
  // How it is built, so that nothing snaps or drifts apart:
  // - looking somewhere is one pose: the eyes go first, the head follows (`lookOf`), always
  //   by transition, so any face leads smoothly to any other;
  // - acts and state movements sit on their own layers (.orb-mood the body, .orb-turn the
  //   face on the sphere, .orb-hoop the ring) and start and end at rest;
  // - the face is cut to the planet's edge, so it can turn right round it.
  import { onDestroy, untrack } from 'svelte';
  import { FileText, Globe, Hourglass, Search, Sparkles, SquareTerminal, Users } from '@lucide/svelte';
  import type { Agent, Mood } from '../types';
  import { ACTS, FACES, HOLD, NUDGES, POKES, POOLS, lookOf, orbState, phrases, pickAct, type Act, type Face, type FaceName, type OrbState } from '../orbs';
  import { isStill, motionOff, onStill } from '../still';

  let {
    agent,
    size = 40,
    working = false,
    waiting = false,
    mood,
    activity,
    detail = '',
    unread = false,
    sleepy = false,
    speech = false,
    still = false,
  }: {
    agent?: Pick<Agent, 'name' | 'color'> & { id?: string };
    size?: number;
    working?: boolean;
    waiting?: boolean;
    mood?: Mood;
    /** What the agent is doing ("thinking", a tool name, "waiting"). */
    activity?: string;
    /** That step in words, shown under the bubble's phrase. */
    detail?: string;
    /** It has a reply the user hasn't read: it nudges. */
    unread?: boolean;
    /** The user is away: an idle orb dozes off. */
    sleepy?: boolean;
    /** Shows a speech bubble beside the orb (rail orbs). */
    speech?: boolean;
    /** A plain picture that never moves. For places that show many orbs at once (every
     *  message in a chat): each moving orb costs the window drawing time, seen or not. */
    still?: boolean;
  } = $props();

  const color = $derived(agent?.color || '#c4b5fd');
  // (Its shades are mixed from this one color in the styles below, for each theme.)

  const uid = $props.id();
  const showRing = $derived(size >= 26);
  const effects = $derived(size >= 26);

  const orbMode: OrbState = $derived(orbState({ activity, mood, working, waiting, unread, sleepy }));

  // Waking up: a stretch and wide eyes when a dozing orb gets going again.
  let waking = $state(false);
  let prevState: OrbState | null = null;
  let wakeTimer: ReturnType<typeof setTimeout> | undefined;
  $effect(() => {
    const s = orbMode;
    if (prevState === 'sleeping' && s !== 'sleeping') {
      waking = true;
      clearTimeout(wakeTimer);
      wakeTimer = setTimeout(() => (waking = false), 1300);
    }
    prevState = s;
  });

  // The face: cycles through the state's pool, morphing from one to the next.
  let faceIdx = $state(0);
  $effect(() => {
    const s = orbMode;
    const pool = POOLS[s];
    faceIdx = 0;
    if (still || pool.length < 2 || motionOff()) return;
    let t: ReturnType<typeof setTimeout>;
    const next = () => {
      const hold = (HOLD[s] ?? 2200) * (0.75 + Math.random() * 0.6);
      t = setTimeout(() => {
        // Nobody looking (lib/still.ts): keep the face, check again later.
        if (isStill()) return next();
        // Reading sweeps left-right in order; everything else picks freely.
        if (s === 'reading' || s === 'celebrate') faceIdx = (faceIdx + 1) % pool.length;
        else {
          let i = Math.floor(Math.random() * pool.length);
          if (i === faceIdx) i = (i + 1) % pool.length;
          faceIdx = i;
        }
        next();
      }, hold);
    };
    next();
    return () => clearTimeout(t);
  });

  // Now and then a small act (orbs.ts): a movement, and the faces that go with it.
  let act = $state<Act | null>(null);
  let actFace = $state<FaceName | null>(null);
  let actTimers: ReturnType<typeof setTimeout>[] = [];
  function endAct() {
    actTimers.forEach(clearTimeout);
    actTimers = [];
    act = null;
    actFace = null;
  }
  function play(a: Act, done?: () => void) {
    endAct();
    act = a;
    for (const [at, name] of a.faces ?? []) {
      if (at) actTimers.push(setTimeout(() => (actFace = name), at));
      else actFace = name;
    }
    actTimers.push(
      setTimeout(() => {
        endAct();
        done?.();
      }, a.ms),
    );
  }
  const quiet = $derived(orbMode === 'idle' || orbMode === 'unread');
  $effect(() => {
    const s = orbMode;
    untrack(endAct);
    if (still || s === 'sleeping' || motionOff()) return;
    let t: ReturnType<typeof setTimeout>;
    const next = () => {
      const wait = s === 'idle' ? 4000 + Math.random() * 9000 : s === 'unread' ? 2500 + Math.random() * 4000 : 1600 + Math.random() * 3800;
      t = setTimeout(() => {
        // Nobody looking (lib/still.ts), or it was just poked: later.
        if (isStill() || act) return next();
        // Busy orbs have their own movement: they only blink.
        play(s === 'idle' ? pickAct(ACTS, Math.random()) : s === 'unread' ? pickAct(NUDGES, Math.random()) : ACTS[0], next);
      }, wait);
    };
    next();
    return () => {
      clearTimeout(t);
      untrack(endAct);
    };
  });
  /** Pressing a quiet orb: it reacts. */
  function poke() {
    if (still || !quiet || motionOff()) return;
    play(pickAct(POKES, Math.random()));
  }

  // A quiet orb looks at the mouse when it comes near, and away again once it rests.
  let gaze = $state<[number, number] | null>(null);
  $effect(() => {
    if (still || !quiet) return;
    let rest: ReturnType<typeof setTimeout>;
    const off = watchPointer((x, y) => {
      if (!root || motionOff()) return;
      const r = root.getBoundingClientRect();
      const dx = x - (r.left + r.width / 2);
      const dy = y - (r.top + r.height / 2);
      const d = Math.hypot(dx, dy);
      if (!r.width || d > 170 + r.width) {
        if (gaze) gaze = null;
        return;
      }
      const pull = Math.min(1, d / (r.width * 0.9)) / (d || 1);
      const to: [number, number] = [Math.round(dx * pull * 8) / 8, Math.round(dy * pull * 8) / 8];
      if (!gaze || gaze[0] !== to[0] || gaze[1] !== to[1]) gaze = to;
      clearTimeout(rest);
      rest = setTimeout(() => (gaze = null), 1800);
    });
    return () => {
      off();
      clearTimeout(rest);
      gaze = null;
    };
  });

  const looking = $derived(gaze && !waking && !actFace ? gaze : null);
  const face: Face = $derived(
    waking
      ? FACES.wide
      : actFace
        ? FACES[actFace]
        : looking
          ? FACES.neutral
          : FACES[POOLS[orbMode][faceIdx % POOLS[orbMode].length]],
  );
  const head = $derived(looking ? ([looking[0] * 2.6, looking[1] * 2, 0] as const) : lookOf(face));
  // Turned to the side, a face on a sphere looks narrower.
  const headT = $derived(`translate(${head[0]}px, ${head[1]}px) rotate(${head[2]}deg) scaleX(${1 - Math.abs(head[0]) * 0.025})`);
  const eyesT = $derived(looking ? `translate(${looking[0] * 1.9}px, ${looking[1] * 1.6}px)` : 'none');

  const eyeT = (e: Face['l']) => `translate(${e[3]}px, ${e[4]}px) rotate(${e[2]}deg) scale(${e[0]}, ${e[1]})`;
  const browT = (rot: number, lift: number) => `translate(0px, ${lift}px) rotate(${rot}deg)`;

  // ---- speech bubble -------------------------------------------------
  // Pops up when the agent starts a new step, then folds into a small chip
  // after a few seconds; hovering the orb opens it again. Waiting for the
  // user stays open.
  const lines = $derived(phrases(orbMode, activity));
  const stepKey = $derived(`${orbMode}|${activity ?? ''}|${detail}`);
  let phraseIdx = $state(0);
  let open = $state(false);
  let hovered = $state(false);
  let openTimer: ReturnType<typeof setTimeout> | undefined;
  $effect(() => {
    if (!speech) return;
    void stepKey;
    phraseIdx = 0;
    clearTimeout(openTimer);
    if (!lines.length) {
      open = false;
      return;
    }
    open = true;
    if (orbMode !== 'waiting') {
      const ms = orbMode === 'celebrate' || orbMode === 'unread' || orbMode === 'spawn' ? 2600 : 5200;
      openTimer = setTimeout(() => (open = false), ms);
    }
  });
  // Long steps: the phrase changes now and then while it's open.
  $effect(() => {
    if (!speech || !(open || hovered) || lines.length < 2) return;
    const t = setInterval(() => { if (!isStill()) phraseIdx = (phraseIdx + 1) % lines.length; }, 3200);
    return () => clearInterval(t);
  });
  const showBubble = $derived(speech && lines.length > 0 && (open || hovered) && orbMode !== 'sleeping');
  const busy = $derived(!['idle', 'sleeping', 'unread', 'celebrate', 'failed', 'spawn'].includes(orbMode));

  // Small chip on the orb while the bubble is folded: an icon for the step.
  const chip = $derived.by(() => {
    if (!speech || showBubble || !busy) return null;
    if (orbMode === 'thinking') return { kind: 'dots' as const };
    if (orbMode === 'waiting') return { kind: 'icon' as const, icon: Hourglass, warn: true };
    const icon =
      orbMode === 'team'
        ? Users
        : orbMode === 'designing'
          ? Sparkles
          : activity === 'run_command'
            ? SquareTerminal
            : activity?.includes('file') || orbMode === 'reading'
              ? FileText
              : activity === 'web_fetch' || activity?.startsWith('browser_')
                ? Globe
                : Search;
    return { kind: 'icon' as const, icon, warn: false };
  });

  // The bubble lives on <body> (the rail scrolls and transforms its orbs),
  // following the orb while it's shown.
  let root: HTMLDivElement | undefined = $state();
  let bubbleEl: HTMLDivElement | undefined = $state();
  let pos = $state({ x: 0, y: 0, left: false, hidden: false });
  $effect(() => {
    if (!showBubble || !root) return;
    let raf = 0;
    const place = () => {
      raf = 0;
      const r = root!.getBoundingClientRect();
      const w = bubbleEl?.offsetWidth ?? 180;
      const left = r.right + 10 + w > window.innerWidth - 6;
      // The orb isn't on screen (its bar is hidden, as on a phone in a chat):
      // no bubble pinned to the corner.
      const hidden = r.width === 0 && r.height === 0;
      const x = left ? r.left - 10 : r.right + 8;
      const y = r.top + r.height / 2;
      if (x !== pos.x || y !== pos.y || left !== pos.left || hidden !== pos.hidden) pos = { x, y, left, hidden };
      // Follows the orb each frame, but not while nobody is looking (lib/still.ts).
      if (!isStill()) raf = requestAnimationFrame(place);
    };
    place();
    const off = onStill((s) => {
      if (!s && !raf) place();
    });
    return () => {
      off();
      cancelAnimationFrame(raf);
    };
  });
  function portal(node: HTMLElement) {
    document.body.appendChild(node);
    return { destroy: () => node.remove() };
  }
  onDestroy(() => {
    clearTimeout(openTimer);
    clearTimeout(wakeTimer);
    endAct();
  });
</script>

<div
  bind:this={root}
  class="orb relative shrink-0 rounded-full st-{orbMode} {act ? `act-${act.name}` : ''}"
  class:is-waking={waking}
  class:is-still={still}
  style:width="{size}px"
  style:height="{size}px"
  style:--c={color}
  onpointerenter={() => (hovered = true)}
  onpointerleave={() => (hovered = false)}
  onpointerdown={poke}
  role="presentation"
>
  <svg viewBox="0 0 64 64" class="orb-body h-full w-full overflow-visible" aria-hidden="true">
    <defs><clipPath id={uid}><circle cx="32" cy="31" r="21.5" /></clipPath></defs>
    <g class="orb-mood">
      <g class="orb-pose">
        {#if showRing}
          <!-- back half of the ring, behind the body, and the star while it is back there -->
          <g class="orb-hoop">
            <g transform="rotate(-14 32 37)">
              <path class="orb-ring back" d="M 4 37 A 28 8.5 0 0 1 60 37" />
              <g class="orb-orbit behind"><path class="orb-sparkle" d="M57 27.6 L58.4 31.7 L62.5 33.1 L58.4 34.5 L57 38.6 L55.6 34.5 L51.5 33.1 L55.6 31.7 Z" /></g>
            </g>
          </g>
        {/if}
        <!-- the planet: lit from the top left, a darker band, a soft shine -->
        <circle class="shell" cx="32" cy="31" r="21.5" />
        <path class="shade" d="M50.5 20 A21.5 21.5 0 1 1 13.6 42.2 A25 25 0 0 0 50.5 20 Z" />
        <ellipse class="band" cx="34" cy="34" rx="20" ry="15" transform="rotate(-28 34 34)" />
        <path class="shine" d="M16.6 24.5 A17.5 17.5 0 0 1 27.5 14.4" />
        <!-- The face: moves across the sphere, never past its edge -->
        <g clip-path="url(#{uid})">
          <g class="orb-turn">
            <g class="orb-head" style:transform={headT}>
              <circle class="face" cx="30.5" cy="33" r="14.5" />
              <g class="orb-eyes" style:transform={eyesT}>
                {#each [{ e: face.l, cx: 26.2 }, { e: face.r, cx: 36 }] as { e, cx }, i (i)}
                  <g class="orb-eye" style:transform={eyeT(e)} style:transform-origin="{cx}px 31.3px">
                    <g class="orb-blink" style:transform-origin="{cx}px 31.3px">
                      <!-- the eye's glow: a paler, larger eye behind it -->
                      <rect
                        x={cx - 3.9}
                        y="25.5"
                        width="7.8"
                        height="11.6"
                        rx="3.9"
                        class="eye-part glow"
                        style:opacity={face.eyes === 'open' ? 0.2 : 0}
                      />
                      <rect
                        x={cx - 2.8}
                        y="26.6"
                        width="5.6"
                        height="9.4"
                        rx="2.8"
                        fill="white"
                        class="eye-part"
                        style:opacity={face.eyes === 'open' ? 1 : 0}
                      />
                    </g>
                    <path
                      d="M{cx - 3} 32.6 Q{cx} 27.4 {cx + 3} 32.6"
                      fill="none"
                      stroke="white"
                      stroke-width="2.6"
                      stroke-linecap="round"
                      class="eye-part"
                      style:opacity={face.eyes === 'happy' ? 1 : 0}
                    />
                    <path
                      d="M{cx - 2.9} 32 Q{cx} 34.6 {cx + 2.9} 32"
                      fill="none"
                      stroke="white"
                      stroke-width="2.2"
                      stroke-linecap="round"
                      class="eye-part"
                      style:opacity={face.eyes === 'closed' ? 1 : 0}
                    />
                    {#if face.eyes === 'star'}
                      <path
                        class="eye-new"
                        d="M{cx} 26.2 L{cx + 1.4} 29.9 L{cx + 5} 31.3 L{cx + 1.4} 32.7 L{cx} 36.4 L{cx - 1.4} 32.7 L{cx - 5} 31.3 L{cx - 1.4} 29.9 Z"
                        fill="white"
                      />
                    {:else if face.eyes === 'cross'}
                      <path
                        class="eye-new"
                        d="M{cx - 2.6} 28.7 L{cx + 2.6} 33.9 M{cx + 2.6} 28.7 L{cx - 2.6} 33.9"
                        fill="none"
                        stroke="white"
                        stroke-width="2.3"
                        stroke-linecap="round"
                      />
                    {/if}
                  </g>
                {/each}
              </g>
              {#if act?.name === 'yawn'}<ellipse class="orb-mouth" cx="31" cy="41" rx="2.7" ry="3.3" />{/if}
              <g class="orb-brows" fill="none" stroke="white" stroke-width="1.8" stroke-linecap="round" style:opacity={face.brows ? 1 : 0}>
                <path
                  d="M23.2 23.8 L28.6 23.8"
                  class="orb-brow"
                  style:transform={browT(face.brows?.[0] ?? 0, face.brows?.[2] ?? 1.5)}
                  style:transform-origin="25.9px 23.8px"
                />
                <path
                  d="M33.6 23.8 L39 23.8"
                  class="orb-brow"
                  style:transform={browT(face.brows?.[1] ?? 0, face.brows?.[2] ?? 1.5)}
                  style:transform-origin="36.3px 23.8px"
                />
              </g>
            </g>
          </g>
        </g>
        {#if showRing}
          <!-- front half of the ring and its star -->
          <g class="orb-hoop">
            <g transform="rotate(-14 32 37)">
              <path class="orb-ring" d="M 4 37 A 28 8.5 0 0 0 60 37" stroke-linecap="round" />
              <g class="orb-orbit front"><path class="orb-sparkle" d="M57 27.6 L58.4 31.7 L62.5 33.1 L58.4 34.5 L57 38.6 L55.6 34.5 L51.5 33.1 L55.6 31.7 Z" /></g>
            </g>
          </g>
        {/if}
      </g>
    </g>

    {#if effects}
      {#if act?.name === 'comet'}
        <!-- a shooting star passes overhead; the eyes follow it -->
        <g class="fx-comet"><path class="tint" d="M0 -1.5 L-15 2.6 L0 1.5 Z" opacity="0.55" /><circle class="ink" r="2" /></g>
      {:else if act?.name === 'hum'}
        {#each [0, 1] as i (i)}
          <g class="fx-note ink" style:animation-delay="{i * 0.9}s" style:--dx="{i ? 5 : 11}px">
            <ellipse cx="49" cy="17" rx="2.3" ry="1.8" transform="rotate(-18 49 17)" />
            <path d="M50.9 16.6 V8.6 Q51.4 11 54.4 11.6" fill="none" stroke="var(--ink)" stroke-width="1.3" stroke-linecap="round" />
          </g>
        {/each}
      {/if}
      {#if orbMode === 'thinking'}
        <!-- thought dots drifting up -->
        <g class="fx fx-think ink">
          <circle cx="47" cy="15" r="1.5" />
          <circle cx="51.5" cy="10" r="2" />
          <circle cx="57" cy="4.5" r="2.6" />
        </g>
      {:else if orbMode === 'sleeping'}
        <g class="fx fx-zzz ink" font-family="ui-sans-serif, system-ui" font-weight="700">
          <text x="46" y="16" font-size="8">z</text>
          <text x="46" y="16" font-size="8">z</text>
          <text x="46" y="16" font-size="8">z</text>
        </g>
      {:else if orbMode === 'compacting'}
        <!-- old messages dropping in, one after the other -->
        <g class="fx fx-pack ink">
          {#each [22, 27, 24] as x, i (i)}<rect {x} y="-3" width={i === 1 ? 12 : 17} height="3" rx="1.5" style:animation-delay="{i * 0.45}s" />{/each}
        </g>
      {:else if orbMode === 'failed'}
        <path class="fx fx-sweat" d="M47 14 Q44 19.5 47 21 Q50 19.5 47 14 Z" />
      {:else if orbMode === 'celebrate' || orbMode === 'spawn'}
        <g class="fx fx-burst ink">
          {#each [[-1, -1], [1, -1.2], [1.3, 0.4], [-1.3, 0.3], [0, -1.5], [0.6, 1.2]] as [dx, dy], i (i)}
            <path
              d="M32 27 L33.2 29.8 L36 31 L33.2 32.2 L32 35 L30.8 32.2 L28 31 L30.8 29.8 Z"
              style:--dx="{dx * 25}px"
              style:--dy="{dy * 22}px"
              style:animation-delay="{120 + i * 35}ms"
              class:tint={i % 2}
            />
          {/each}
        </g>
      {:else if orbMode === 'unread'}
        <g class="fx fx-ping">
          <circle cx="53" cy="11" r="4.2" class="tint" />
          <circle cx="53" cy="11" r="4.2" class="ping-ring" />
        </g>
      {/if}
    {/if}
  </svg>
  {#if orbMode === 'waiting'}
    <span class="waiting-ring"></span>
  {:else if busy}
    <span class="working-ring"></span>
  {/if}
  {#if chip}
    <span class="orb-chip" class:warn={chip.kind === 'icon' && chip.warn}>
      {#if chip.kind === 'dots'}
        <span class="dots"><i></i><i></i><i></i></span>
      {:else}
        <chip.icon size={9} strokeWidth={2.6} />
      {/if}
    </span>
  {/if}
</div>

{#if showBubble && !pos.hidden}
  <div
    use:portal
    bind:this={bubbleEl}
    class="orb-speech"
    class:left={pos.left}
    class:warn={orbMode === 'waiting'}
    class:good={orbMode === 'celebrate'}
    class:bad={orbMode === 'failed'}
    style:left="{pos.x}px"
    style:top="{pos.y}px"
    style:--orb={color}
  >
    {#key phraseIdx}
      <span class="speech-line">{lines[phraseIdx % lines.length]}</span>
    {/key}
    {#if detail && busy}
      <span class="speech-detail">{detail}</span>
    {/if}
  </div>
{/if}

<style>
  /* The shades, all from the agent's one color. On a light page the planet needs more body
     and its ring and sparkles need ink; the face stays dark in both, so the eyes read. */
  .orb {
    --shell: color-mix(in srgb, var(--c) 82%, #14141f);
    --band: color-mix(in srgb, var(--c) 62%, #0b0b14);
    --face: color-mix(in srgb, var(--c) 24%, #0b0b14);
    --ring: var(--c);
    --ring-back: color-mix(in srgb, var(--c) 48%, #101018);
    --ink: #fff;
    --tear: #9fd8ff;
  }
  :global([data-theme='light']) .orb:not(:global([data-theme='dark'] *)) {
    --shell: color-mix(in oklab, var(--c) 90%, #3a2f7a);
    --band: color-mix(in oklab, var(--c) 72%, #2a2358);
    --face: color-mix(in oklab, var(--c) 26%, #1c1838);
    --ring: color-mix(in oklab, var(--c) 66%, #2f2768);
    --ring-back: color-mix(in oklab, var(--c) 78%, #6a62a0);
    --ink: color-mix(in oklab, var(--c) 48%, #2f2768);
    --tear: #3b9fdd;
  }
  /* The same, keeping each color's own hue: deeper and richer, never gray. */
  @supports (color: oklch(from red l c h)) {
    :global([data-theme='light']) .orb:not(:global([data-theme='dark'] *)) {
      --shell: oklch(from var(--c) calc(l - 0.06) calc(c * 1.15) h);
      --band: oklch(from var(--c) calc(l - 0.17) calc(c * 1.25) h);
      --face: oklch(from var(--c) 0.27 calc(c * 0.6) h);
      --ring: oklch(from var(--c) calc(l - 0.21) calc(c * 1.4) h);
      --ring-back: oklch(from var(--c) calc(l - 0.09) calc(c * 1.1) h);
      --ink: oklch(from var(--c) calc(l - 0.29) calc(c * 1.5) h);
    }
  }
  .shell { fill: var(--shell); }
  .band { fill: var(--band); }
  .face { fill: var(--face); }
  .shade { fill: #06060f; opacity: 0.16; }
  .shine { fill: none; stroke: #fff; stroke-width: 2.6; stroke-linecap: round; opacity: 0.42; }
  .glow { fill: #fff; }
  .orb-ring { fill: none; stroke: var(--ring); stroke-width: 2.4; }
  .orb-ring.back { stroke: var(--ring-back); }
  .orb-sparkle, .ink { fill: var(--ink); }
  .tint { fill: var(--ring); }
  .fx-sweat { fill: var(--tear); }
  .ping-ring { fill: none; stroke: var(--ring); stroke-width: 1.6; }

  .orb-sparkle,
  .fx,
  .fx * {
    transform-box: fill-box;
    transform-origin: center;
  }
  .orb-mood,
  .orb-pose,
  .orb-hoop,
  .orb-orbit,
  .orb-turn,
  .orb-head,
  .orb-eyes,
  .orb-mouth,
  .orb-eye,
  .orb-blink,
  .orb-brow {
    transform-box: view-box;
  }
  /* The body stands on its underside, so it squashes against the ground; the ring turns
     about its own middle; the head about the planet's. */
  .orb-mood, .orb-pose { transform-origin: 32px 52.5px; }
  .orb-hoop, .orb-orbit { transform-origin: 32px 37px; }
  .orb-turn, .orb-head, .orb-eyes { transform-origin: 30.5px 32px; }
  .orb-mouth { transform-origin: 31px 41px; fill: #fff; }
  .eye-new {
    transform-box: fill-box;
    transform-origin: center;
    animation: eye-new 0.36s cubic-bezier(0.3, 1.5, 0.5, 1);
  }
  /* One pose to the next: the eyes lead, the head and the body follow. */
  .orb-eye,
  .orb-brow,
  .orb-eyes {
    transition: transform 0.26s cubic-bezier(0.3, 1.2, 0.5, 1);
  }
  .orb-head {
    transition: transform 0.55s cubic-bezier(0.3, 1.15, 0.45, 1) 0.03s;
  }
  .orb-pose {
    transition: transform 0.6s cubic-bezier(0.3, 1.2, 0.4, 1);
  }
  .eye-part,
  .orb-brows {
    transition: opacity 0.16s ease;
  }
  .orb-ring, .orb-sparkle {
    transition: opacity 0.6s ease;
  }
  /* The star has two copies, one in front of the planet and one behind it. */
  .orb-orbit.front { --star: orb-star-front; }
  .orb-orbit.behind { --star: orb-star-behind; opacity: 0; }
  /* Pressed: it gives a little. */
  :global(button:active) .st-idle .orb-pose {
    transform: scale(1.05, 0.93);
  }

  /* Busy orbs hover: the whole picture moves (on the graphics card), it isn't drawn again.
     An idle one rests between its acts, or the window would redraw all day long; pointing
     at it (or its row) sets it afloat. */
  .orb-body {
    animation: orb-float 4.2s ease-in-out infinite;
  }
  :is(.st-idle, .st-unread, .st-failed) .orb-body {
    animation: none;
  }
  .st-idle:hover .orb-body,
  :global(button:hover) .st-idle .orb-body {
    animation: orb-float 3.2s ease-in-out infinite;
  }
  .act-drift .orb-body { animation: orb-float 4.2s ease-in-out; }

  /* The small acts (orbs.ts), each played once ------------------------- */
  .act-blink .orb-blink { animation: orb-blink 0.26s; }
  .act-blink2 .orb-blink { animation: orb-blink 0.26s 2; }
  .act-twinkle .orb-sparkle { animation: orb-twinkle 1.1s ease-in-out; }
  .act-tilt .orb-mood { animation: orb-tilt 1.8s; }
  .act-tilt .orb-hoop { animation: hoop-tilt 1.8s; }
  .act-orbit .orb-orbit { animation: orbit 1.9s linear, var(--star) 1.9s linear; }
  .act-hop .orb-mood { animation: orb-hop 0.9s; }
  .act-hop .orb-hoop { animation: hoop-hop 0.9s; }
  .act-hula .orb-hoop { animation: hoop-hula 2.4s; }
  .act-hula .orb-mood { animation: orb-hula 2.4s; }
  .act-peek .orb-turn { animation: orb-duck 2.1s; }
  .act-yawn .orb-mood { animation: orb-yawn 2.5s; }
  .act-yawn .orb-mouth { animation: orb-mouth 2.5s; }
  .act-doze .orb-turn { animation: orb-nod 2.9s; }
  .act-doze .orb-mood { animation: orb-startle 2.9s; }
  .act-spin .orb-turn { animation: orb-turnaround 1.3s; }
  .act-spin .orb-hoop { animation: hoop-spin 1.3s; }
  .act-hum .orb-mood { animation: orb-hum 2.6s; }
  .act-sneeze .orb-mood { animation: orb-sneeze 1.3s; }
  .act-sneeze .orb-hoop { animation: hoop-sneeze 1.3s; }
  .act-squish .orb-mood { animation: orb-squish 0.75s; }
  .act-squish .orb-hoop { animation: hoop-hop 0.75s; }
  .act-nudge .orb-mood { animation: orb-nudge 1.1s; }
  .act-nudge .orb-hoop { animation: hoop-hop 1.1s; }

  /* What it is up to --------------------------------------------------- */
  /* The star runs round the ring while there is work: slowly to think, faster to do. */
  :is(.st-thinking, .st-reading, .st-reviewing, .st-searching, .st-working, .st-team, .st-designing) .orb-orbit {
    animation: orbit 2.2s linear infinite, var(--star) 2.2s linear infinite;
  }
  .st-thinking .orb-orbit, .st-reviewing .orb-orbit { animation-duration: 3.6s; }
  .st-working .orb-orbit { animation-duration: 1.6s; }
  /* Thinking: sways as it ponders. */
  .st-thinking .orb-mood { animation: orb-muse 5s ease-in-out infinite; }
  /* Working: small, steady nods, like someone typing. */
  .st-working .orb-mood { animation: orb-work 1.2s ease-in-out infinite; }
  /* Handing out work: turns to everyone round it. */
  .st-team .orb-turn { animation: orb-turnaround 3.6s infinite; animation-delay: 0.5s; }
  .st-spin .orb-turn { animation: orb-turnaround 1.3s 2; }
  .st-spin .orb-hoop { animation: hoop-spin 1.3s 2; }
  /* Summing up the chat: old messages drop in, it presses them small. */
  .st-compacting .orb-mood { animation: orb-squeeze 1.5s infinite; }
  .st-compacting .orb-hoop { animation: hoop-hop 1.5s infinite; }
  .fx-pack rect { opacity: 0; animation: pack 1.5s infinite; }
  /* Checking a command before it runs: leans in, squinting. */
  .st-reviewing .orb-pose { transform: rotate(6deg) scale(1.03); }
  /* Waiting for the user: a patient little bounce, then a pause. */
  .st-waiting .orb-mood { animation: orb-wait 2.4s infinite; }
  .st-waiting .orb-hoop { animation: hoop-wait 2.4s infinite; }
  /* Taking on its job: can't wait to start. */
  .st-designing .orb-mood { animation: orb-hop 1.8s infinite; }
  .st-designing .orb-hoop { animation: hoop-hop 1.8s infinite; }
  /* Done: two hops, the star races round, sparks fly. */
  .st-celebrate .orb-mood { animation: orb-hop 0.8s 2; }
  .st-celebrate .orb-hoop { animation: hoop-hop 0.8s 2; }
  .st-celebrate .orb-orbit { animation: orbit 0.8s linear 2, var(--star) 0.8s linear 2; }
  /* Failed: shakes its head and slumps, the ring droops. */
  .st-failed .orb-pose { transform: translateY(1.5px) scale(1.04, 0.94); }
  .st-failed .orb-turn { animation: orb-shake 0.9s 0.1s; }
  .st-failed .orb-hoop { animation: hoop-droop 0.8s forwards; }
  /* Asleep: slow breaths, the ring dims. */
  .st-sleeping .orb-body { animation: orb-breathe 5s ease-in-out infinite; transform-origin: 50% 82%; }
  .st-sleeping .orb-pose { transform: translateY(1.5px) rotate(-5deg); }
  .st-sleeping .orb-ring { opacity: 0.3; }
  .st-sleeping .orb-sparkle { opacity: 0.35; }
  .st-spawn .orb-mood { animation: orb-spawn 1.1s; }
  .st-spawn .orb-hoop { animation: hoop-spawn 1.1s; }
  .st-spawn .orb-orbit { animation: orbit 1.1s linear, var(--star) 1.1s linear; }
  .is-waking .orb-mood { animation: orb-startle-now 1s; }
  .is-waking .orb-hoop { animation: hoop-hop 1s; }

  /* Effects ------------------------------------------------------------ */
  .fx-think circle {
    animation: think-dot 1.8s ease-in-out infinite;
    opacity: 0;
  }
  .fx-think circle:nth-child(2) {
    animation-delay: 0.25s;
  }
  .fx-think circle:nth-child(3) {
    animation-delay: 0.5s;
  }
  .fx-zzz text {
    animation: zzz 3.6s ease-out infinite;
    opacity: 0;
  }
  .fx-zzz text:nth-child(2) {
    animation-delay: 1.2s;
  }
  .fx-zzz text:nth-child(3) {
    animation-delay: 2.4s;
  }
  .fx-sweat {
    animation: sweat 1.9s ease-in infinite;
  }
  .fx-burst path {
    animation: burst 0.95s backwards;
    opacity: 0;
  }
  .fx-comet { opacity: 0; animation: comet 1.5s cubic-bezier(0.45, 0.1, 0.6, 0.9); }
  .fx-note { opacity: 0; animation: note 1.6s ease-out; }
  .ping-ring {
    animation: ping 1.6s ease-out 3 both;
  }

  /* Chip on the orb (bottom right) while the bubble is folded ----------- */
  .orb-chip {
    position: absolute;
    right: -3px;
    bottom: -3px;
    display: flex;
    height: 17px;
    min-width: 17px;
    align-items: center;
    justify-content: center;
    padding: 0 3px;
    border-radius: 999px;
    background: var(--c-hover);
    color: var(--c-text);
    box-shadow: 0 0 0 2px var(--c-rail);
    animation: pop-in 0.25s cubic-bezier(0.3, 1.5, 0.5, 1);
  }
  .orb-chip.warn {
    background: color-mix(in srgb, var(--c-warn) 24%, var(--c-elevated));
    color: var(--c-warn);
  }
  .dots {
    display: flex;
    gap: 1.5px;
  }
  .dots i {
    width: 2.6px;
    height: 2.6px;
    border-radius: 50%;
    background: currentColor;
    animation: dot 1.1s ease-in-out infinite;
  }
  .dots i:nth-child(2) {
    animation-delay: 0.15s;
  }
  .dots i:nth-child(3) {
    animation-delay: 0.3s;
  }

  /* Speech bubble (on <body>, beside the orb) --------------------------- */
  .orb-speech {
    position: fixed;
    z-index: 60;
    display: flex;
    max-width: 230px;
    flex-direction: column;
    gap: 1px;
    padding: 6px 10px 6px;
    border: 1px solid color-mix(in srgb, var(--orb) 35%, transparent);
    border-radius: 12px;
    border-top-left-radius: 4px;
    background: color-mix(in srgb, var(--orb) 10%, var(--c-surface));
    color: var(--c-text);
    box-shadow: 0 8px 22px rgb(0 0 0 / 0.38);
    pointer-events: none;
    transform: translateY(-50%);
    transform-origin: left center;
    animation: speech-in 0.32s cubic-bezier(0.3, 1.5, 0.5, 1);
  }
  .orb-speech.left {
    transform: translate(-100%, -50%);
    transform-origin: right center;
    border-top-left-radius: 12px;
    border-top-right-radius: 4px;
  }
  .orb-speech.warn {
    border-color: color-mix(in srgb, var(--c-warn) 50%, transparent);
  }
  .orb-speech.good {
    border-color: color-mix(in srgb, var(--c-success) 55%, transparent);
  }
  .orb-speech.bad {
    border-color: color-mix(in srgb, var(--c-danger, #f87171) 55%, transparent);
  }
  .speech-line {
    font-size: 12.5px;
    font-weight: 600;
    line-height: 1.3;
    white-space: nowrap;
    animation: line-in 0.3s ease-out;
  }
  .speech-detail {
    overflow: hidden;
    font-size: 11px;
    line-height: 1.3;
    color: var(--c-faint);
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  /* The star's way round the ring: across the front, then (`behind`) past the back. */
  @keyframes orbit {
    0% { transform: translate(0.0px, 0.0px) scale(1.00); }
    6.25% { transform: translate(2.9px, 3.2px) scale(1.06); }
    12.5% { transform: translate(1.7px, 6.5px) scale(1.11); }
    18.75% { transform: translate(-3.6px, 9.4px) scale(1.17); }
    25% { transform: translate(-12.2px, 11.5px) scale(1.20); }
    31.25% { transform: translate(-22.7px, 12.4px) scale(1.22); }
    37.5% { transform: translate(-33.6px, 12.0px) scale(1.21); }
    43.75% { transform: translate(-43.1px, 10.4px) scale(1.18); }
    50% { transform: translate(-49.9px, 7.8px) scale(1.14); }
    56.25% { transform: translate(-52.9px, 4.6px) scale(1.08); }
    62.5% { transform: translate(-51.7px, 1.3px) scale(1.02); }
    68.75% { transform: translate(-46.4px, -1.6px) scale(0.97); }
    75% { transform: translate(-37.8px, -3.7px) scale(0.94); }
    81.25% { transform: translate(-27.3px, -4.6px) scale(0.92); }
    87.5% { transform: translate(-16.4px, -4.2px) scale(0.93); }
    93.75% { transform: translate(-6.9px, -2.6px) scale(0.95); }
    100% { transform: translate(0.0px, 0.0px) scale(1.00); }
  }
  @keyframes -global-orb-star-front {
    0%, 60% { opacity: 1; }
    63%, 94% { opacity: 0; }
    97%, 100% { opacity: 1; }
  }
  @keyframes -global-orb-star-behind {
    0%, 60% { opacity: 0; }
    63%, 94% { opacity: 1; }
    97%, 100% { opacity: 0; }
  }
  @keyframes orb-float {
    0%, 100% { transform: translateY(0); }
    50% { transform: translateY(-3%); }
  }
  @keyframes orb-breathe {
    0%, 100% { transform: none; }
    50% { transform: scale(1.025, 1.045); }
  }
  /* Lids fall fast and open slower. */
  @keyframes orb-blink {
    0% { transform: none; animation-timing-function: ease-in; }
    35%, 48% { transform: scaleY(0.08); animation-timing-function: ease-out; }
    100% { transform: none; }
  }
  @keyframes orb-twinkle {
    0%, 100% { transform: none; }
    30% { transform: scale(0.35) rotate(-30deg); }
    62% { transform: scale(1.55) rotate(90deg); }
  }
  /* A jump with weight: crouch, up slowing, down speeding, a squash, settle. */
  @keyframes orb-hop {
    0% { transform: none; animation-timing-function: ease-in-out; }
    16% { transform: scale(1.09, 0.88); animation-timing-function: cubic-bezier(0.2, 0.7, 0.4, 1); }
    42% { transform: translateY(-8px) scale(0.97, 1.04); animation-timing-function: cubic-bezier(0.6, 0, 0.8, 0.4); }
    64% { transform: scale(0.98, 1.03); animation-timing-function: ease-out; }
    73% { transform: scale(1.08, 0.9); animation-timing-function: ease-in-out; }
    87% { transform: scale(0.985, 1.02); animation-timing-function: ease-in-out; }
    100% { transform: none; }
  }
  /* The ring is loose: it comes along a moment later. */
  @keyframes hoop-hop {
    0%, 16% { transform: none; animation-timing-function: ease-out; }
    32% { transform: translateY(3px) rotate(-3deg); animation-timing-function: ease-in-out; }
    56% { transform: translateY(-2.6px) rotate(5deg); animation-timing-function: ease-in; }
    76% { transform: translateY(2.2px) rotate(-4deg); animation-timing-function: ease-in-out; }
    90% { transform: translateY(-0.6px) rotate(1.5deg); }
    100% { transform: none; }
  }
  @keyframes orb-squish {
    0% { transform: none; animation-timing-function: ease-out; }
    22% { transform: scale(1.14, 0.8); animation-timing-function: ease-in-out; }
    48% { transform: translateY(-2.5px) scale(0.94, 1.08); animation-timing-function: ease-in-out; }
    72% { transform: scale(1.04, 0.96); animation-timing-function: ease-in-out; }
    100% { transform: none; }
  }
  @keyframes orb-nudge {
    0% { transform: none; animation-timing-function: ease-in-out; }
    14% { transform: scale(1.07, 0.91); animation-timing-function: ease-out; }
    34% { transform: translateY(-5px) rotate(-8deg); animation-timing-function: ease-in-out; }
    54% { transform: translateY(-3px) rotate(8deg); animation-timing-function: ease-in; }
    70% { transform: scale(1.06, 0.93) rotate(-2deg); animation-timing-function: ease-in-out; }
    100% { transform: none; }
  }
  @keyframes orb-tilt {
    0%, 100% { transform: none; animation-timing-function: cubic-bezier(0.3, 1.2, 0.4, 1); }
    28%, 66% { transform: rotate(10deg); animation-timing-function: ease-in-out; }
  }
  @keyframes hoop-tilt {
    0%, 100% { transform: none; animation-timing-function: ease-in-out; }
    20% { transform: rotate(-8deg); }
    42%, 66% { transform: rotate(3deg); }
    82% { transform: rotate(6deg); }
  }
  /* Swings its ring like a hoop, hips the other way. */
  @keyframes hoop-hula {
    0%, 100% { transform: none; animation-timing-function: ease-in-out; }
    14% { transform: rotate(20deg); animation-timing-function: ease-in-out; }
    32% { transform: rotate(-9deg); animation-timing-function: ease-in-out; }
    50% { transform: rotate(20deg); animation-timing-function: ease-in-out; }
    68% { transform: rotate(-9deg); animation-timing-function: ease-in-out; }
    84% { transform: rotate(8deg); animation-timing-function: ease-in-out; }
  }
  @keyframes orb-hula {
    0%, 100% { transform: none; animation-timing-function: ease-in-out; }
    14%, 50% { transform: translateX(-1.6px) rotate(-4deg); animation-timing-function: ease-in-out; }
    32%, 68% { transform: translateX(1.6px) rotate(4deg); animation-timing-function: ease-in-out; }
    84% { transform: translateX(-0.6px) rotate(-1.5deg); animation-timing-function: ease-in-out; }
  }
  /* Slides down inside the planet behind its ring, checks both ways, comes back up. */
  @keyframes orb-duck {
    0% { transform: none; animation-timing-function: ease-in-out; }
    22%, 68% { transform: translateY(10px); animation-timing-function: cubic-bezier(0.3, 1.4, 0.5, 1); }
    88%, 100% { transform: none; }
  }
  @keyframes orb-yawn {
    0% { transform: none; animation-timing-function: ease-in-out; }
    18% { transform: scale(1.04, 0.95); animation-timing-function: ease-in-out; }
    42%, 62% { transform: scale(0.95, 1.09) rotate(-3deg); animation-timing-function: ease-in-out; }
    80% { transform: scale(1.03, 0.97); animation-timing-function: ease-in-out; }
    100% { transform: none; }
  }
  @keyframes orb-mouth {
    0%, 16% { transform: scale(0); animation-timing-function: ease-in-out; }
    42%, 62% { transform: none; animation-timing-function: ease-in-out; }
    78%, 100% { transform: scale(0); }
  }
  /* Nods off, lower and lower... */
  @keyframes orb-nod {
    0% { transform: none; animation-timing-function: ease-in-out; }
    24% { transform: translateY(2.5px); animation-timing-function: ease-in-out; }
    34% { transform: translateY(1.2px); animation-timing-function: ease-in-out; }
    66% { transform: translateY(6px) rotate(6deg); animation-timing-function: cubic-bezier(0.2, 1.3, 0.4, 1); }
    76%, 100% { transform: none; }
  }
  /* ...and starts awake. */
  @keyframes orb-startle {
    0%, 66% { transform: none; animation-timing-function: ease-out; }
    72% { transform: translateY(-5px) scale(0.94, 1.08); animation-timing-function: ease-in; }
    82% { transform: scale(1.07, 0.92); animation-timing-function: ease-in-out; }
    92% { transform: scale(0.99, 1.01); }
    100% { transform: none; }
  }
  @keyframes orb-startle-now {
    0% { transform: none; animation-timing-function: ease-out; }
    28% { transform: translateY(-5px) scale(0.93, 1.1); animation-timing-function: ease-in; }
    56% { transform: scale(1.07, 0.92); animation-timing-function: ease-in-out; }
    80% { transform: scale(0.99, 1.02); }
    100% { transform: none; }
  }
  /* The face goes off one side of the planet and comes back on the other. */
  @keyframes orb-turnaround {
    0%, 6% { transform: none; animation-timing-function: cubic-bezier(0.5, 0, 0.9, 0.7); }
    34% { transform: translateX(30px) scaleX(0.4); animation-timing-function: step-end; }
    40% { transform: translateX(-33px) scaleX(0.4); animation-timing-function: cubic-bezier(0.1, 0.4, 0.3, 1); }
    82% { transform: translateX(1.4px); animation-timing-function: ease-in-out; }
    94%, 100% { transform: none; }
  }
  @keyframes hoop-spin {
    0%, 100% { transform: none; animation-timing-function: ease-in-out; }
    30% { transform: rotate(9deg); animation-timing-function: ease-in-out; }
    66% { transform: rotate(-7deg); animation-timing-function: ease-in-out; }
    86% { transform: rotate(2deg); }
  }
  @keyframes orb-hum {
    0%, 100% { transform: none; animation-timing-function: ease-in-out; }
    12%, 48%, 84% { transform: rotate(-6deg); animation-timing-function: ease-in-out; }
    30%, 66% { transform: rotate(6deg); animation-timing-function: ease-in-out; }
  }
  /* Breathes in, in... and out. */
  @keyframes orb-sneeze {
    0% { transform: none; animation-timing-function: ease-in-out; }
    22% { transform: scale(0.97, 1.05); animation-timing-function: ease-in-out; }
    30% { transform: scale(0.98, 1.03); animation-timing-function: ease-in-out; }
    50% { transform: scale(0.93, 1.11) rotate(-4deg); animation-timing-function: ease-in; }
    58% { transform: scale(1.15, 0.8) rotate(7deg); animation-timing-function: ease-out; }
    76% { transform: scale(0.97, 1.04); animation-timing-function: ease-in-out; }
    100% { transform: none; }
  }
  @keyframes hoop-sneeze {
    0%, 52% { transform: none; animation-timing-function: ease-out; }
    64% { transform: translateY(-3px) rotate(16deg); animation-timing-function: ease-in-out; }
    78% { transform: rotate(-8deg); animation-timing-function: ease-in-out; }
    90% { transform: rotate(3deg); }
    100% { transform: none; }
  }
  @keyframes orb-muse {
    0%, 50%, 100% { transform: none; }
    25% { transform: rotate(-4deg); }
    75% { transform: rotate(4deg); }
  }
  @keyframes orb-work {
    0%, 50%, 100% { transform: none; }
    22% { transform: scale(1.02, 0.965); }
    72% { transform: scale(1.012, 0.98); }
  }
  @keyframes orb-squeeze {
    0%, 100% { transform: none; animation-timing-function: ease-in-out; }
    14% { transform: scale(0.97, 1.05); animation-timing-function: cubic-bezier(0.6, 0, 0.8, 0.5); }
    38%, 52% { transform: scale(1.12, 0.8); animation-timing-function: ease-out; }
    70% { transform: scale(0.97, 1.04); animation-timing-function: ease-in-out; }
  }
  @keyframes orb-wait {
    0% { transform: none; animation-timing-function: ease-in-out; }
    8% { transform: scale(1.05, 0.94); animation-timing-function: cubic-bezier(0.2, 0.7, 0.4, 1); }
    22% { transform: translateY(-4.5px); animation-timing-function: cubic-bezier(0.6, 0, 0.8, 0.4); }
    34% { transform: scale(1.05, 0.94); animation-timing-function: ease-in-out; }
    46%, 100% { transform: none; }
  }
  @keyframes hoop-wait {
    0%, 8% { transform: none; animation-timing-function: ease-out; }
    17% { transform: translateY(1.8px); animation-timing-function: ease-in-out; }
    30% { transform: translateY(-1.6px) rotate(3deg); animation-timing-function: ease-in-out; }
    42% { transform: translateY(1px) rotate(-2deg); animation-timing-function: ease-in-out; }
    54%, 100% { transform: none; }
  }
  @keyframes orb-shake {
    0%, 100% { transform: none; animation-timing-function: ease-in-out; }
    18%, 58% { transform: translateX(-3.5px) scaleX(0.95); animation-timing-function: ease-in-out; }
    38%, 78% { transform: translateX(3.5px) scaleX(0.95); animation-timing-function: ease-in-out; }
  }
  @keyframes hoop-droop {
    0% { transform: none; animation-timing-function: ease-in; }
    55% { transform: translateY(5px) rotate(15deg); animation-timing-function: ease-in-out; }
    75% { transform: translateY(3.4px) rotate(10deg); animation-timing-function: ease-in-out; }
    100% { transform: translateY(4px) rotate(12deg); }
  }
  /* Appears as a dot, pops to full size; its ring opens after it. */
  @keyframes orb-spawn {
    0% { transform: translateY(-12px) scale(0); animation-timing-function: cubic-bezier(0.2, 0.7, 0.4, 1); }
    38% { transform: translateY(-9px) scale(1.02, 1.06); animation-timing-function: cubic-bezier(0.6, 0, 0.8, 0.4); }
    56% { transform: scale(1.12, 0.86); animation-timing-function: ease-out; }
    76% { transform: translateY(-1.5px) scale(0.97, 1.04); animation-timing-function: ease-in-out; }
    100% { transform: none; }
  }
  @keyframes hoop-spawn {
    0%, 40% { opacity: 0; transform: scale(0.72) rotate(-50deg); animation-timing-function: cubic-bezier(0.2, 0.8, 0.4, 1); }
    52% { opacity: 1; }
    72% { transform: scale(1.08) rotate(8deg); animation-timing-function: ease-in-out; }
    88% { transform: scale(0.98) rotate(-3deg); }
    100% { transform: none; }
  }
  /* A message drops in and is gone as the body closes on it. */
  @keyframes pack {
    0% { opacity: 0; transform: translateY(-6px); animation-timing-function: ease-in; }
    12% { opacity: 0.95; }
    34% { opacity: 0.95; transform: translateY(12px) scaleX(0.8); }
    40%, 100% { opacity: 0; transform: translateY(15px) scaleX(0.4); }
  }
  @keyframes eye-new {
    from { transform: scale(0.2) rotate(-45deg); }
  }
  /* Overhead from left to right in a flat arc. */
  @keyframes comet {
    0% { opacity: 0; transform: translate(-10px, 12px) rotate(-22deg); }
    14% { opacity: 1; }
    50% { transform: translate(32px, 0) rotate(0deg); }
    84% { opacity: 1; }
    100% { opacity: 0; transform: translate(76px, 13px) rotate(24deg); }
  }
  @keyframes note {
    0% { opacity: 0; transform: translate(0, 4px); }
    22% { opacity: 1; }
    45% { transform: translate(calc(var(--dx) * 0.8), -4px); }
    70% { opacity: 1; }
    100% { opacity: 0; transform: translate(calc(var(--dx) * 0.6), -14px); }
  }
  @keyframes think-dot {
    0% { opacity: 0; transform: translateY(2px) scale(0.6); }
    35%, 70% { opacity: 0.95; transform: translateY(0) scale(1); }
    100% { opacity: 0; transform: translateY(-2px) scale(0.9); }
  }
  @keyframes zzz {
    0% { opacity: 0; transform: translate(0, 0) scale(0.6); }
    25% { opacity: 0.9; }
    100% { opacity: 0; transform: translate(9px, -14px) scale(1.25); }
  }
  @keyframes sweat {
    0% { opacity: 0; transform: translateY(-2px); }
    20%, 70% { opacity: 0.95; }
    100% { opacity: 0; transform: translateY(5px); }
  }
  /* Sparks leave from the planet's edge, not from its face. */
  @keyframes burst {
    0% { opacity: 0; transform: translate(calc(var(--dx) * 0.5), calc(var(--dy) * 0.5)) scale(0.2); animation-timing-function: cubic-bezier(0.1, 0.7, 0.3, 1); }
    18% { opacity: 1; }
    60% { opacity: 1; transform: translate(var(--dx), var(--dy)) scale(1.15) rotate(70deg); animation-timing-function: ease-in; }
    100% { opacity: 0; transform: translate(calc(var(--dx) * 1.06), calc(var(--dy) * 1.06 + 4px)) scale(0.2) rotate(120deg); }
  }
  @keyframes ping {
    0% { transform: scale(1); opacity: 0.9; }
    100% { transform: scale(2.2); opacity: 0; }
  }
  @keyframes pop-in {
    from { transform: scale(0); }
    to { transform: scale(1); }
  }
  @keyframes speech-in {
    from { opacity: 0; scale: 0.6; }
    to { opacity: 1; scale: 1; }
  }
  @keyframes line-in {
    from { opacity: 0; translate: 0 3px; }
    to { opacity: 1; translate: 0 0; }
  }
  @keyframes dot {
    0%, 100% { opacity: 0.35; transform: translateY(0); }
    40% { opacity: 1; transform: translateY(-1.5px); }
  }

  .orb.is-still,
  .orb.is-still * {
    animation: none !important;
    transition: none !important;
  }

  /* Motion setting (Settings → Look & chat): "system" follows Windows'
     reduce-motion signal, "off" always stops the orbs. */
  @media (prefers-reduced-motion: reduce) {
    :global(:root[data-motion='system']) .orb *,
    :global(:root[data-motion='system']) .orb-chip *,
    :global(:root[data-motion='system']) .orb-speech {
      animation: none !important;
      transition: none !important;
    }
  }
  :global(:root[data-motion='off']) .orb *,
  :global(:root[data-motion='off']) .orb-chip *,
  :global(:root[data-motion='off']) .orb-speech {
    animation: none !important;
    transition: none !important;
  }
</style>
