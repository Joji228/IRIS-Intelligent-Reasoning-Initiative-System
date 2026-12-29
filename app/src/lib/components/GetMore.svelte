<script lang="ts">
  // Home, after the guided setup: what else can be connected, each one tap away. What is on gets a
  // tick; closing the card (or having it all) puts it away on every device.
  import { Check, ChevronRight, Mail, Mic, Smartphone, Sunrise, X } from '@lucide/svelte';
  import { app, type SettingsTab } from '../app.svelte';
  import { fold } from '../motion';

  let done = $state<Record<string, boolean> | null>(null);
  // Looked at again whenever Settings closes.
  $effect(() => {
    const api = app.api;
    if (app.modal || !api) return;
    void Promise.allSettled([api.linkStatus(), api.google(), api.brief(), api.voice()]).then(([link, google, brief, voice]) => {
      done = {
        phone: link.status === 'fulfilled' && link.value.enabled,
        google: google.status === 'fulfilled' && google.value.connected,
        brief: brief.status === 'fulfilled' && brief.value.on,
        voice: voice.status === 'fulfilled' && voice.value.available,
      };
    });
  });

  const items: { id: string; tab: SettingsTab; icon: typeof Mail; title: string; text: string }[] = [
    { id: 'phone', tab: 'remote', icon: Smartphone, title: 'Use it on your phone', text: 'Reach your agents from anywhere' },
    { id: 'google', tab: 'connections', icon: Mail, title: 'Connect Gmail and Calendar', text: 'Agents can look things up for you' },
    { id: 'brief', tab: 'routines', icon: Sunrise, title: 'Get a morning brief', text: 'What needs you today, in one message' },
    { id: 'voice', tab: 'voice', icon: Mic, title: 'Talk instead of typing', text: 'Dictate, or call an agent' },
  ];
  const all = $derived(!!done && items.every((i) => done![i.id]));

  async function close() {
    try {
      if (app.api) app.setup = await app.api.putSetup({ tips: false });
    } catch (e) {
      app.error(e);
    }
  }
</script>

{#if done && !all}
  <section class="mt-9" transition:fold aria-labelledby="more-title">
    <div class="flex items-center justify-between pb-1.5 pl-1">
      <h2 id="more-title" class="text-[12.5px] font-medium text-muted">Get more out of I.R.I.S.</h2>
      <button class="grid size-8 place-items-center rounded-lg text-faint transition hover:bg-hover hover:text-text" onclick={close} aria-label="Close these suggestions"><X size={14} /></button>
    </div>
    <div class="rows overflow-hidden">
      {#each items as i (i.id)}
        <button class="flex w-full items-center gap-3 px-4 py-3 text-left transition hover:bg-hover/60" onclick={() => (app.modal = { kind: 'settings', tab: i.tab })}>
          <i.icon size={17} class="shrink-0 {done[i.id] ? 'text-faint' : 'text-accent-hi'}" />
          <span class="min-w-0 flex-1">
            <span class="block text-[13.5px] font-medium {done[i.id] ? 'text-faint' : ''}">{i.title}</span>
            {#if !done[i.id]}<span class="block truncate text-[12px] text-faint">{i.text}</span>{/if}
          </span>
          {#if done[i.id]}<Check size={16} class="shrink-0 text-success" aria-label="Done" />{:else}<ChevronRight size={15} class="shrink-0 text-faint" />{/if}
        </button>
      {/each}
    </div>
  </section>
{/if}
