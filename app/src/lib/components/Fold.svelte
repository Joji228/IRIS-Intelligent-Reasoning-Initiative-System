<script lang="ts">
  // Settings most people never need, one click away.
  import { ChevronRight } from '@lucide/svelte';
  import type { Snippet } from 'svelte';
  import { fold } from '../motion';
  let { label, hint = '', children }: { label: string; hint?: string; children: Snippet } = $props();
  let open = $state(false);
</script>

<div class="mt-6">
  <button class="-ml-2 flex max-w-full items-center gap-2 rounded-lg px-2 py-1.5 text-[13px] text-muted transition hover:bg-hover hover:text-text" onclick={() => (open = !open)} aria-expanded={open}>
    <ChevronRight size={15} class="shrink-0 transition-transform {open ? 'rotate-90' : ''}" />
    <span class="shrink-0 font-medium">{label}</span>
    {#if hint}<span class="truncate text-[12px] text-faint">{hint}</span>{/if}
  </button>
  {#if open}<div class="pt-3" transition:fold>{@render children()}</div>{/if}
</div>
