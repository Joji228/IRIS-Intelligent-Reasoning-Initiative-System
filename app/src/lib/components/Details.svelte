<script lang="ts">
  // The part of a report below its `[details]` line: numbers, tables, sources. Folded, so the
  // chat shows what matters; one click opens it.
  import { ChevronRight } from '@lucide/svelte';
  import { untrack } from 'svelte';
  import { fold } from '../motion';
  import Markdown from './Markdown.svelte';

  let { text, live = false, shown = false }: { text: string; /** Still being written. */ live?: boolean; /** Starts open. */ shown?: boolean } = $props();
  let open = $state(untrack(() => shown));
</script>

<div class="mt-2 -ml-2">
  <button
    class="flex items-center gap-1.5 rounded-lg px-2 py-1 text-[13px] font-medium text-muted transition hover:bg-hover hover:text-text"
    onclick={() => (open = !open)}
    aria-expanded={open}
  >
    <ChevronRight size={14} class="shrink-0 text-faint transition-transform {open ? 'rotate-90' : ''}" />
    {#if live}<span class="shimmer">Writing the details…</span>{:else}Details{/if}
  </button>
</div>
{#if open}
  <div class="mt-1 border-l border-line-strong pl-4" transition:fold><Markdown {text} {live} /></div>
{/if}
