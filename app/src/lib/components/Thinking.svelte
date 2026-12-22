<script lang="ts">
  // The model's thoughts. Usually one quiet line: the sentence it is at, or was last at.
  // With Settings → Look & chat → "Show full thinking", all of them, foldable.
  import { ChevronRight, Sparkles } from '@lucide/svelte';
  import { fade } from 'svelte/transition';
  import { untrack } from 'svelte';
  import { app } from '../app.svelte';
  import { fold } from '../motion';
  import { motionOff } from '../still';
  import { thought } from '../steps';

  let { text, live }: { text: string; live: boolean } = $props();

  /** Each sentence stays at least this long, so the line can be read, in ms. */
  const HOLD = 1400;
  let line = $state(untrack(() => thought(text, live)));
  let since = 0;
  $effect(() => {
    const next = thought(text, live);
    if (next === untrack(() => line)) return;
    const show = () => {
      line = next;
      since = performance.now();
    };
    const wait = live ? since + HOLD - performance.now() : 0;
    if (wait <= 0) return show();
    const timer = setTimeout(show, wait);
    return () => clearTimeout(timer);
  });

  let folded = $state(false);
</script>

{#if app.fullThinking && (text.trim() || live)}
  <div class="mb-2 text-[13px]">
    <button class="-ml-2 flex items-center gap-2 rounded-lg px-2 py-1 text-faint transition hover:bg-hover hover:text-muted" onclick={() => (folded = !folded)} aria-expanded={!folded}>
      <Sparkles size={14} class="shrink-0 {live ? 'text-accent-hi' : ''}" />
      <span class={live ? 'shimmer' : ''}>{live ? 'Thinking…' : 'Thoughts'}</span>
      <ChevronRight size={14} class="shrink-0 transition-transform {folded ? '' : 'rotate-90'}" />
    </button>
    {#if !folded && text.trim()}
      <div class="selectable mt-0.5 ml-[6px] border-l border-line-strong pl-4 leading-relaxed whitespace-pre-wrap text-muted" style="overflow-wrap: anywhere" transition:fold>{text.trim()}</div>
    {/if}
  </div>
{:else if !app.fullThinking && (line || live)}
  <div class="mb-1.5 flex max-w-full items-center gap-2 py-1 text-[13px] text-faint" title={line}>
    <Sparkles size={14} class="shrink-0 {live ? 'text-accent-hi' : ''}" />
    {#key line}
      <span class="min-w-0 truncate {live ? 'shimmer' : ''}" in:fade={{ duration: live && !motionOff() ? 220 : 0 }}>{line || 'Thinking…'}</span>
    {/key}
  </div>
{/if}
