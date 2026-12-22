<script lang="ts">
  // The model's thoughts as one quiet line: the sentence it is at, or was last at.
  import { Sparkles } from '@lucide/svelte';
  import { thought } from '../steps';

  let { text, live }: { text: string; live: boolean } = $props();
  const line = $derived(thought(text));
</script>

{#if line || live}
  <div class="mb-1.5 flex max-w-full items-center gap-2 py-1 text-[13px] text-faint" title={line}>
    <Sparkles size={14} class="shrink-0 {live ? 'text-accent-hi' : ''}" />
    <span class="min-w-0 truncate {live ? 'shimmer' : ''}">{line || 'Thinking…'}</span>
  </div>
{/if}
