<script lang="ts">
  // A step that waits for the user slides up here, at the bottom of the window right above the
  // message box: what the agent wants, why it asks, and the command itself. One at a time; the
  // open chat's own steps come first, then those of agents you aren't looking at.
  import { ArrowUpRight, Check, ChevronRight, ShieldCheck, X } from '@lucide/svelte';
  import { backOut, cubicIn, cubicOut } from 'svelte/easing';
  import { app } from '../app.svelte';
  import { motionOff } from '../still';
  import { askedFor, purposeOf } from '../steps';
  import { tip } from '../tooltip';
  import type { PendingApproval } from '../types';
  import AgentAvatar from './AgentAvatar.svelte';
  import DiffText from './DiffText.svelte';

  const openThread = $derived(app.view.kind === 'agent' ? app.view.threadId : null);
  const waiting = $derived([
    ...app.pendingApprovals.filter((a) => a.thread_id === openThread),
    ...app.pendingApprovals.filter((a) => a.thread_id !== openThread),
  ]);

  // Which one shows: the first, unless the user looked at another.
  let picked = $state<string | null>(null);
  const index = $derived(Math.max(0, waiting.findIndex((a) => a.id === picked)));
  // The one just decided stays a moment, to show what was chosen.
  let decided = $state<{ a: PendingApproval; ok: boolean } | null>(null);
  const card = $derived(decided?.a ?? waiting[index]);
  const agent = $derived(card ? app.agent(card.agent_id) : undefined);
  const purpose = $derived(card ? purposeOf(card.arguments) : '');
  const text = $derived(card ? askedFor(card.arguments) : '');
  // For I.R.I.S.'s own code the detail is the change itself; for any other step it's a warning
  // about it, which must never take the place of what would be sent.
  const change = $derived(card?.tool.startsWith('code_') ? card.detail : null);
  const warning = $derived(change ? null : card?.detail);

  // It may slide in right where the user is about to click: the buttons wake up a moment later.
  let ready = $state(false);
  $effect(() => {
    if (!card?.id) return;
    ready = false;
    const t = setTimeout(() => (ready = true), 350);
    return () => clearTimeout(t);
  });

  function decide(ok: boolean) {
    if (!ready || decided || !card) return;
    const a = card;
    decided = { a, ok };
    void app.decide(a.id, ok);
    setTimeout(() => (decided = null), motionOff() ? 0 : 650);
  }

  async function allowSafe() {
    if (!ready || decided || !agent) return;
    // An agent that another one created follows its creator's setting.
    const target = (agent.created_by && app.agent(agent.created_by)) || agent;
    const id = target.id;
    decide(true);
    await app.setAgentAuto(id, 'careful');
  }

  const len = (ms: number) => (motionOff() ? 0 : ms);
  /** Makes room and rises with a small bounce; going, it sinks and gives the room back. */
  function rise(node: HTMLElement) {
    const h = node.offsetHeight;
    return {
      duration: len(420),
      css: (t: number) => `height:${cubicOut(t) * h}px;opacity:${Math.min(1, t * 2.5)};transform:translateY(${(1 - backOut(t)) * 36}px) scale(${0.96 + 0.04 * cubicOut(t)})`,
    };
  }
  function sink(node: HTMLElement) {
    const h = node.offsetHeight;
    return { duration: len(240), css: (t: number) => `height:${cubicOut(t) * h}px;opacity:${t};transform:translateY(${cubicIn(1 - t) * 28}px)` };
  }
  /** From one card to the next: the old one leaves to the left as the new one comes in. */
  const swap = (_: HTMLElement, { from }: { from: number }) => ({
    duration: len(260),
    css: (t: number) => `opacity:${t};transform:translateX(${(1 - cubicOut(t)) * from}px)`,
  });
</script>

{#if card}
  <div class="origin-bottom" in:rise out:sink role="alertdialog" aria-label="{agent?.name ?? 'An agent'} asks for your approval">
    <div class="pb-2.5">
      <div class="dock relative grid overflow-hidden rounded-[22px] border border-line-strong bg-elevated shadow-[var(--shadow-pop)]" class:yes={decided?.ok} class:no={decided && !decided.ok}>
        {#key card.id}
          <div class="col-start-1 row-start-1 min-w-0 p-3.5 pb-3" in:swap={{ from: 30 }} out:swap={{ from: -30 }}>
            <div class="flex items-start gap-3">
              <div class="pt-0.5">
                <AgentAvatar {agent} size={38} waiting={!decided} mood={decided ? (decided.ok ? 'happy' : undefined) : undefined} />
              </div>
              <div class="min-w-0 flex-1">
                <div class="truncate text-[12px] text-faint">{agent?.name ?? 'An agent'} {card.tool === 'run_command' ? 'wants to run a command' : 'asks'}</div>
                <div class="text-[15px] leading-snug font-semibold break-words">{purpose || (card.tool === 'run_command' ? 'Run a command' : card.summary)}</div>
                {#if card.reason}<div class="mt-0.5 text-[13px] leading-snug text-warn">{card.reason}</div>{/if}
              </div>
              <div class="-mt-1 -mr-1 flex shrink-0 items-center">
                {#if waiting.length > 1 && !decided}
                  <button class="flex items-center gap-0.5 rounded-lg px-2 py-1 text-[12px] text-faint tabular-nums hover:bg-hover hover:text-text" onclick={() => (picked = waiting[(index + 1) % waiting.length].id)} use:tip={'Next one'} aria-label="Show the next one">
                    {index + 1} of {waiting.length} <ChevronRight size={13} />
                  </button>
                {/if}
                {#if card.thread_id !== openThread}
                  <button class="rounded-lg p-1.5 text-faint hover:bg-hover hover:text-text" onclick={() => app.openThread(card.agent_id, card.thread_id)} use:tip={'Open the chat'} aria-label="Open the chat">
                    <ArrowUpRight size={15} />
                  </button>
                {/if}
              </div>
            </div>

            <!-- In full: nobody should approve a cut-off command -->
            {#if warning}<div class="selectable mt-3 text-[13px] leading-snug break-words text-muted">{warning}</div>{/if}
            {#if change}
              <div class="mt-3"><DiffText text={change} maxHeight="14rem" /></div>
            {:else if text}
              <pre class="selectable mt-3 max-h-28 overflow-auto rounded-xl bg-code px-3 py-2 font-mono text-[12px] leading-relaxed whitespace-pre-wrap text-muted scroll-thin">{text}</pre>
            {/if}

            <div class="mt-3 flex items-center gap-2">
              {#if agent && card.tool === 'run_command' && !app.autoFor(agent)}
                <button class="-ml-1 flex min-w-0 items-center gap-1.5 rounded-lg px-2 py-1.5 text-[12.5px] text-faint transition hover:bg-hover hover:text-text" onclick={allowSafe} use:tip={'Approve this one, and from now on it asks only when something needs you'}>
                  <ShieldCheck size={14} class="shrink-0" /> <span class="truncate">Switch to Auto</span>
                </button>
              {/if}
              <span class="flex-1"></span>
              <button class="btn-ghost" onclick={() => decide(false)}>Deny</button>
              <button class="btn-primary px-5!" onclick={() => decide(true)}>Approve</button>
            </div>
          </div>
        {/key}
        {#if decided}
          <!-- What was chosen, over the card for a moment -->
          <div class="verdict absolute inset-0 grid place-items-center bg-elevated/85">
            <span class="stamp flex items-center gap-2 text-[15px] font-semibold {decided.ok ? 'text-success' : 'text-muted'}">
              <span class="grid size-7 place-items-center rounded-full {decided.ok ? 'bg-success/15' : 'bg-hover'}">
                {#if decided.ok}<Check size={16} strokeWidth={2.8} />{:else}<X size={16} strokeWidth={2.8} />{/if}
              </span>
              {decided.ok ? 'Approved' : 'Denied'}
            </span>
          </div>
        {/if}
      </div>
    </div>
  </div>
{/if}

<style>
  /* A soft amber edge that breathes twice when it arrives, then rests. */
  .dock {
    border-color: color-mix(in srgb, var(--c-warn) 32%, var(--c-line-strong));
    transition: border-color 0.25s;
  }
  .dock::before {
    content: '';
    position: absolute;
    inset: 0;
    z-index: 1;
    border-radius: inherit;
    box-shadow: inset 0 0 0 1.5px var(--c-warn);
    opacity: 0;
    pointer-events: none;
    animation: call-out 1.1s ease-in-out 0.25s 2;
  }
  .dock.yes {
    border-color: color-mix(in srgb, var(--c-success) 45%, transparent);
  }
  .dock.no {
    border-color: var(--c-line-strong);
  }
  .verdict {
    animation: verdict-in 0.16s ease-out;
  }
  .stamp {
    animation: stamp 0.34s cubic-bezier(0.3, 1.6, 0.5, 1);
  }
  @keyframes call-out {
    50% { opacity: 0.75; }
  }
  @keyframes verdict-in {
    from { opacity: 0; }
  }
  @keyframes stamp {
    from { transform: scale(0.7); opacity: 0; }
  }
</style>
