<script lang="ts">
  // The chat being summarized: a line across the chat with a little stack of messages that keeps
  // folding into one, then for a few seconds how many were folded. (Where it happened stays
  // marked by the "earlier messages summarized" divider.)
  import { Check } from '@lucide/svelte';
  import { slide } from 'svelte/transition';
  import { motionOff } from '../still';

  let { active, summarized }: { active: boolean; summarized: number } = $props();
  const len = (ms: number) => (motionOff() ? 0 : ms);
</script>

<div class="flex items-center gap-3 py-1" in:slide={{ duration: len(260) }} out:slide={{ duration: len(260) }} role="status">
  <span class="line" class:active></span>
  <span class="flex items-center gap-2.5 text-[12.5px]">
    {#if active}
      <svg class="fold" viewBox="0 0 20 20" width="18" height="18" aria-hidden="true">
        {#each [0, 1, 2, 3] as i (i)}<rect x="3" y={2.5 + i * 4} width={i % 2 ? 10 : 14} height="2.4" rx="1.2" style:--to="{(1.5 - i) * 4}px" style:--wait="{i * 60}ms" />{/each}
      </svg>
      <span class="shimmer">Summarizing older messages…</span>
    {:else}
      <span class="done grid size-[18px] place-items-center rounded-full bg-success/15 text-success"><Check size={11} strokeWidth={3} /></span>
      <span class="text-muted">{summarized} older {summarized === 1 ? 'message' : 'messages'} summarized</span>
    {/if}
  </span>
  <span class="line right" class:active></span>
</div>

<style>
  .line {
    position: relative;
    height: 1px;
    flex: 1;
    overflow: hidden;
    background: var(--c-line);
  }
  /* A light runs along the line towards the middle, from both sides. */
  .line.active::after {
    content: '';
    position: absolute;
    inset: 0;
    width: 45%;
    background: linear-gradient(90deg, transparent, var(--c-accent-hi));
    animation: inward 1.6s cubic-bezier(0.5, 0, 0.6, 1) infinite;
  }
  .line.right {
    transform: scaleX(-1);
  }
  .fold rect {
    fill: var(--c-accent-hi);
    animation: fold 1.6s cubic-bezier(0.6, 0, 0.2, 1) var(--wait) infinite;
  }
  .done {
    animation: pop 0.35s cubic-bezier(0.3, 1.7, 0.5, 1);
  }
  @keyframes inward {
    from { transform: translateX(-100%); }
    to { transform: translateX(225%); }
  }
  @keyframes fold {
    0%, 15% { transform: none; opacity: 1; }
    55%, 75% { transform: translateY(var(--to)); opacity: 0.85; }
    100% { transform: none; opacity: 1; }
  }
  @keyframes pop {
    from { transform: scale(0.3); }
  }
</style>
