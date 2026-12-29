<script lang="ts">
  // Settings → Routines, on top: the morning brief (a routine of its own kind).
  import { Play, Sunrise } from '@lucide/svelte';
  import { app } from '../app.svelte';
  import { busy } from '../press';
  import { glide } from '../motion';
  import type { Brief } from '../types';
  import Switch from './Switch.svelte';

  let { when }: { when: (ms: number | null) => string } = $props();
  let brief = $state<Brief | null>(null);
  $effect(() => {
    void app.routinesVersion;
    // (An older server doesn't know it: no card.)
    app.api?.brief().then((b) => (brief = b), () => {});
  });

  async function save(change: Partial<Brief>) {
    if (!app.api || !brief) return;
    const { on, at, days } = { ...brief, ...change };
    try {
      brief = await app.api.putBrief({ on, at, days });
    } catch (e) {
      app.error(e);
    }
  }
</script>

{#if brief}
  <div class="mb-6 rounded-2xl border border-line bg-surface px-4 py-3.5">
    <div class="flex items-start gap-3">
      <span class="grid size-[30px] shrink-0 place-items-center rounded-lg bg-accent-soft text-accent-hi"><Sunrise size={16} /></span>
      <div class="min-w-0 flex-1">
        <div class="text-[14px] leading-snug font-medium">Morning brief</div>
        <div class="mt-0.5 text-[12px] leading-snug text-faint">
          {app.mainAgent?.name ?? 'Iris'} tells you what needs you, what happened and what's coming up; with Google connected, also your day and important mail. Nothing to say, no message.
        </div>
      </div>
      <Switch on={brief.on} label="Morning brief" onclick={() => void save({ on: !brief!.on })} />
    </div>
    {#if brief.on}
      <div class="mt-3 ml-[42px] flex flex-wrap items-center gap-2.5 max-sm:ml-0">
        <input type="time" class="input w-auto!" aria-label="When it comes" value={brief.at} onchange={(e) => e.currentTarget.value && void save({ at: e.currentTarget.value })} />
        <div class="segmented" use:glide role="radiogroup" aria-label="Which days">
          {#each [['daily', 'Every day'], ['weekdays', 'Weekdays']] as const as [id, label] (id)}
            <button role="radio" aria-checked={brief.days === id} class={brief.days === id ? 'on' : ''} onclick={() => void save({ days: id })}>{label}</button>
          {/each}
        </div>
      </div>
      <div class="mt-3 ml-[42px] flex items-center gap-3 border-t border-line pt-2.5 max-sm:ml-0">
        <div class="min-w-0 flex-1 text-[11.5px] leading-relaxed text-faint">
          <div>Next: <span class="text-muted">{when(brief.next_run)}</span></div>
          {#if brief.last_result}<div>Last: <span class="text-muted">{brief.last_run ? `${when(brief.last_run)} · ` : ''}{brief.last_result}</span></div>{/if}
        </div>
        {#if brief.routine_id}
          <button class="btn-ghost px-2.5! text-[12px]!" use:busy={() => app.api?.runRoutine(brief!.routine_id!).then(() => app.toast(`Writing it: see ${app.mainAgent?.name ?? 'Iris'}'s chat`)).catch((e) => app.error(e))}>
            <Play size={13} /> Send one now
          </button>
        {/if}
      </div>
    {/if}
  </div>
{/if}
