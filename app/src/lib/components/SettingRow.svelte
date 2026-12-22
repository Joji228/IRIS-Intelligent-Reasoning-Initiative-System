<script lang="ts">
  // One setting in a `.rows` card: what it is on the left, its switch or choice on the right.
  import type { Snippet } from 'svelte';
  let { title, hint = '', wide = false, children }: { title: string; hint?: string; /** The control gets its own line on phones. */ wide?: boolean; children?: Snippet } = $props();
</script>

<div class="flex items-center gap-x-5 gap-y-2.5 px-4 py-3.5 {wide ? 'max-sm:flex-col max-sm:items-stretch' : ''}">
  <div class="min-w-0 flex-1">
    <div class="text-[13.5px] font-medium">{title}</div>
    {#if hint}<div class="mt-0.5 text-[12px] leading-snug text-faint">{hint}</div>{/if}
  </div>
  {@render children?.()}
</div>
