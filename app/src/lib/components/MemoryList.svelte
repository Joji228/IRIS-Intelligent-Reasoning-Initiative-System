<script lang="ts">
  // What is remembered, fact by fact, with where each came from: about the user (shared by all
  // agents) or an agent's own notes. In Settings → Personality & memory and the agent editor.
  import { Check, LoaderCircle, Pencil, Plus, Trash2, X } from '@lucide/svelte';
  import { app } from '../app.svelte';
  import { ApiError } from '../api';
  import { fold } from '../motion';
  import { busy } from '../press';
  import { relativeTime } from '../time';
  import { tip } from '../tooltip';
  import type { MemoryEntry, MemoryPage } from '../types';

  let { target, empty, placeholder }: { target: string; empty: string; placeholder: string } = $props();

  let page = $state<MemoryPage | null>(null);
  let old = $state(false);
  let editing = $state<string | null>(null);
  let text = $state('');
  let adding = $state(false);

  // Again whenever something was learned, forgotten or undone.
  $effect(() => {
    void app.changesVersion;
    const of = target;
    app.api?.memoryPage(of).then(
      (p) => of === target && (page = p),
      (e) => (e instanceof ApiError && e.status === 404 ? (old = true) : app.error(e)),
    );
  });

  async function save(was: string, now: string) {
    try {
      page = await app.api!.editMemory(target, was, now.trim());
      editing = null;
      adding = false;
      if (!now.trim()) app.toast('Forgotten');
    } catch (e) {
      app.error(e);
    }
  }

  const from = (e: MemoryEntry) =>
    [e.agent_id ? (app.agent(e.agent_id)?.name ?? 'removed agent') : e.edited ? 'You' : '', e.at ? relativeTime(e.at) : 'saved before dates were kept', e.agent_id && e.edited ? 'reworded by you' : '']
      .filter(Boolean)
      .join(' · ');

  function open(e: MemoryEntry) {
    app.modal = null;
    void app.openMessage(e.agent_id, e.message_id);
  }
  const focus = (el: HTMLElement) => el.focus();
</script>

{#snippet box(was: string)}
  <form
    class="flex items-start gap-2 px-4 py-2.5"
    onsubmit={(ev) => {
      ev.preventDefault();
      if (text.trim()) void save(was, text);
    }}
  >
    <textarea
      class="input min-h-10 flex-1 resize-y py-2! text-[13px]! leading-relaxed"
      rows="2"
      aria-label={was ? 'Reword it' : 'Something to remember'}
      {placeholder}
      bind:value={text}
      use:focus
      onkeydown={(ev) => {
        if (ev.key === 'Enter' && !ev.shiftKey) {
          ev.preventDefault();
          ev.currentTarget.form?.requestSubmit();
        } else if (ev.key === 'Escape') {
          ev.stopPropagation();
          editing = null;
          adding = false;
        }
      }}
    ></textarea>
    <button type="submit" class="rounded-lg p-2 text-accent-hi hover:bg-hover disabled:opacity-40" disabled={!text.trim()} aria-label="Save" use:tip={'Save'}><Check size={16} /></button>
    <button type="button" class="rounded-lg p-2 text-faint hover:bg-hover hover:text-text" aria-label="Cancel" use:tip={'Cancel'} onclick={() => ((editing = null), (adding = false))}><X size={16} /></button>
  </form>
{/snippet}

{#if old}
  <div class="rounded-xl border border-line px-4 py-5 text-center text-[12.5px] text-faint">Update I.R.I.S. on the server to see this here.</div>
{:else if !page}
  <div class="py-6 text-center text-faint"><LoaderCircle size={18} class="mx-auto animate-spin" /></div>
{:else}
  <div class="rows">
    {#each page.entries as e (e.text)}
      {#if editing === e.text}
        {@render box(e.text)}
      {:else}
        <div class="flex items-start gap-2 px-4 py-2.5">
          <div class="min-w-0 flex-1">
            <div class="selectable text-[13px] leading-relaxed wrap-anywhere">{e.text}</div>
            <div class="text-[12px] text-faint">
              {from(e)}{#if e.message_id && app.agent(e.agent_id)}{' · '}<button type="button" class="text-accent-hi hover:underline" onclick={() => open(e)}>Open the chat</button>{/if}
            </div>
          </div>
          <button type="button" class="rounded-lg p-2 text-faint hover:bg-hover hover:text-text" aria-label="Reword: {e.text}" use:tip={'Reword'} onclick={() => ((text = e.text), (adding = false), (editing = e.text))}><Pencil size={14} /></button>
          <button type="button" class="rounded-lg p-2 text-faint hover:bg-hover hover:text-danger" aria-label="Forget: {e.text}" use:tip={'Forget'} use:busy={() => save(e.text, '')}><Trash2 size={14} /></button>
        </div>
      {/if}
    {:else}
      {#if !adding}<div class="px-4 py-5 text-center text-[12.5px] text-faint">{empty}</div>{/if}
    {/each}
    {#if adding}<div transition:fold>{@render box('')}</div>{/if}
  </div>
  <div class="mt-1.5 flex flex-wrap items-center gap-x-3 gap-y-1">
    <span class="flex-1 text-[11.5px] text-faint tabular-nums">{page.used} of {page.limit} characters</span>
    {#if !adding}
      <button type="button" class="btn-ghost h-8! px-2.5! text-[12.5px]!" onclick={() => ((text = ''), (editing = null), (adding = true))}><Plus size={14} /> Add</button>
    {/if}
  </div>
  {#if page.forgotten}
    <p class="mt-1 text-[12px] text-faint">
      {page.forgotten === 1 ? '1 forgotten fact stays' : `${page.forgotten} forgotten facts stay`} forgotten: agents can't save {page.forgotten === 1 ? 'it' : 'them'} again unless you ask.
      <button type="button" class="text-accent-hi hover:underline" use:busy={() => app.api!.clearForgotten().catch((e) => app.error(e))}>Let agents learn {page.forgotten === 1 ? 'it' : 'them'} again</button>
    </p>
  {/if}
{/if}
