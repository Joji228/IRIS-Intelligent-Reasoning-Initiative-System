<script lang="ts">
  // The agent's to-do list for a longer job, ticked off as it goes. Once the reply is over
  // it folds into one line.
  import { Check, ChevronRight, Circle, CircleSlash, ListChecks, LoaderCircle } from '@lucide/svelte';
  import { fold } from '../motion';
  import type { PlanStep } from '../steps';

  let { plan, live }: { plan: PlanStep[]; live: boolean } = $props();
  let chosen = $state<boolean | null>(null);
  const done = $derived(plan.filter((s) => s.status === 'done' || s.status === 'skipped').length);
  const open = $derived(chosen ?? live);
</script>

<div class="my-1.5 -ml-2">
  <button
    class="flex max-w-full items-center gap-2 rounded-lg px-2 py-1 text-left text-[13px] transition hover:bg-hover"
    onclick={() => (chosen = !open)}
    aria-expanded={open}
  >
    <ListChecks size={14} class="shrink-0 {live ? 'text-accent-hi' : 'text-faint'}" />
    <span class="font-medium {live ? 'text-text' : 'text-muted'}">Plan</span>
    <span class="text-[12.5px] text-faint tabular-nums">{done} of {plan.length} done</span>
    <ChevronRight size={14} class="shrink-0 text-faint transition-transform {open ? 'rotate-90' : ''}" />
  </button>
  {#if open}
    <ul class="mt-0.5 mb-1.5 ml-[15px] space-y-1 border-l border-line-strong pl-3.5" transition:fold>
      {#each plan as s, i (i)}
        <li class="flex items-start gap-2 text-[13.5px] {s.status === 'doing' ? 'text-text' : s.status === 'todo' ? 'text-muted' : 'text-faint'}">
          <span class="mt-[3px] shrink-0">
            {#if s.status === 'done'}<Check size={14} class="text-success" />
            {:else if s.status === 'skipped'}<CircleSlash size={14} />
            {:else if s.status === 'doing' && live}<LoaderCircle size={14} class="animate-spin text-accent-hi" />
            {:else}<Circle size={14} />{/if}
          </span>
          <span class={s.status === 'skipped' ? 'line-through' : ''}>{s.step}</span>
        </li>
      {/each}
    </ul>
  {/if}
</div>
