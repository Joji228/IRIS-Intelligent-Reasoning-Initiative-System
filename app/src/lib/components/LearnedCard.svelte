<script lang="ts">
  // Under a reply: what the agent just saved to memory (or took out), with Undo.
  import { Brain, Redo2, Undo2 } from '@lucide/svelte';
  import { app } from '../app.svelte';
  import { learned } from '../steps';
  import type { ToolStep } from '../types';

  let { step, name, live }: { step: ToolStep; name: string; live: boolean } = $props();
  const what = $derived(learned(step));
  const id = $derived(step.change_id!);
</script>

<div class="mt-2 flex w-fit max-w-full items-start gap-2 rounded-xl border border-line bg-surface py-1.5 pr-1.5 pl-3 text-[12.5px]">
  <Brain size={14} class="mt-[5px] shrink-0 text-accent-hi" />
  <div class="min-w-0 py-[3px] leading-relaxed wrap-anywhere {step.undone ? 'text-faint line-through' : 'text-muted'}">
    <span class="font-medium {step.undone ? '' : 'text-text'}">{name} {what.verb}:</span>
    {what.text}
  </div>
  {#if !live}
    <button class="flex shrink-0 items-center gap-1 rounded-lg px-2 py-1 text-faint transition hover:bg-hover hover:text-text" disabled={app.undoing === id} onclick={() => app.undo(id, step.undone)}>
      {#if step.undone}<Redo2 size={13} /> Put back{:else}<Undo2 size={13} /> Undo{/if}{app.undoAnyway === id ? ' anyway' : ''}
    </button>
  {/if}
</div>
