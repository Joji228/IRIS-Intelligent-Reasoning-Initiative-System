<script lang="ts">
  import { Archive, ArrowDown, ChevronLeft, CornerDownRight, Ellipsis, ListOrdered, LoaderCircle, Paperclip, Phone, X } from '@lucide/svelte';
  import { fold, pop } from '../motion';
  import { call } from '../call/call.svelte';
  import { Follower } from '../follow';
  import { continues, fromEngine, repeatedBelow } from '../steps';
  import { tip } from '../tooltip';
  import { dayLabel, newDay } from '../time';
  import ChatControls from './ChatControls.svelte';
  import { setContext, tick } from 'svelte';
  import { app } from '../app.svelte';
  import { VISUAL_SEND } from '../visual';
  // Visual cards in replies can answer for the user (a tapped choice, a filled form).
  setContext(VISUAL_SEND, (text: string) => void app.send(text));
  import AgentAvatar from './AgentAvatar.svelte';
  import ApprovalDock from './ApprovalDock.svelte';
  import CompactNote from './CompactNote.svelte';
  import CreditBadge from './CreditBadge.svelte';
  import Composer from './Composer.svelte';
  import Markdown from './Markdown.svelte';
  import MessageItem from './MessageItem.svelte';

  const agent = $derived(app.currentAgent);
  const threadId = $derived(app.view.kind === 'agent' ? app.view.threadId : null);
  const running = $derived(app.isRunning(threadId));
  // How full this conversation is: the latest reply that reported it.
  const contextUsed = $derived.by(() => {
    for (let i = app.messages.length - 1; i >= 0; i--) {
      // Compacted since that reply: its size no longer applies (the next reply shows the new one).
      if (app.messages[i].created_at <= (app.thread?.summary_until ?? 0)) return 0;
      const n = app.messages[i].context_tokens;
      if (n != null) return n;
    }
    return 0;
  });
  const compacting = $derived(app.thread ? app.compacting[app.thread.id] : undefined);

  // Where older messages were compacted into a summary (shown as a divider).
  const summaryUntil = $derived(app.thread?.summary_until ?? 0);
  const firstKept = $derived(summaryUntil ? app.messages.findIndex((m) => m.created_at > summaryUntil) : -1);
  let showSummary = $state(false);

  let scroller = $state<HTMLDivElement>();
  let content = $state<HTMLDivElement>();
  let composer = $state<Composer>();
  // Follows new text, tool steps and the queue until the user scrolls up to read.
  // `away`: the "Latest" button shows, the view is off the newest text.
  let away = $state(false);
  const follower = new Follower((v) => (away = v));

  $effect(() => {
    if (scroller && content) return follower.attach(scroller, content);
  });

  // Jump to the bottom and focus the input whenever another thread opens.
  $effect(() => {
    void threadId;
    void tick().then(() => {
      follower.stick();
      composer?.focus();
    });
  });

  // Sending a message always brings the view back down. (Its id, not "the last
  // message is mine": the reply's placeholder can arrive in the same moment.)
  // Only among the newest few: older messages being loaded must not count.
  const mine = $derived(app.messages.slice(-3).filter((m) => m.role === 'user' && !fromEngine(m.content)).at(-1)?.id);
  $effect(() => {
    if (mine) void tick().then(() => follower.stick(true));
  });

  // An older message opened from search: stop following and let the view go there.
  $effect(() => {
    if (app.readingOlder) follower.release();
  });

  // Older messages load when the top of what's there comes near. What's being read stays where it is.
  let top = $state<HTMLDivElement>();
  $effect(() => {
    if (!top || !scroller) return;
    const box = scroller;
    const observer = new IntersectionObserver((entries) => entries.some((e) => e.isIntersecting) && void more(), { root: box, rootMargin: '600px 0px 0px 0px' });
    observer.observe(top);
    return () => observer.disconnect();
    async function more() {
      const height = box.scrollHeight;
      const at = box.scrollTop;
      if (!(await app.loadOlder())) return;
      await tick();
      box.scrollTop = Math.max(box.scrollTop, at + box.scrollHeight - height);
    }
  });

  /** The message on screen right above number `i`. */
  function shownBefore(i: number) {
    let j = i - 1;
    while (j >= 0 && repeatedBelow(app.messages[j], app.messages[j + 1])) j--;
    return app.messages[j];
  }

  // Starters that fit the agent: Iris runs the team; a specialist gets asked
  // to do the job it was made for.
  const suggestions = $derived(
    agent?.role === 'new'
      ? [
          'Keep an eye on this server: disk space, updates and errors.',
          'Check every morning whether my websites are up and fast.',
          'Research topics in depth and give me sourced summaries.',
          'Help me write and polish emails.',
        ]
      : agent?.role === 'main'
      ? [
          'What can you and the team do for me?',
          'What do you remember about me?',
          'Put a small team on researching a topic for me.',
          'Which model are you running on?',
        ]
      : [
          'What can you help me with?',
          ...(agent?.description ? [`Go ahead and do your job: ${agent.description}`] : []),
          'What do you remember from earlier?',
        ],
  );
</script>

{#if agent}
  <section class="flex h-full flex-col">
    <!-- Header -->
    <header class="flex h-14 shrink-0 items-center gap-1 pr-2 pl-1.5 md:px-4">
      <button class="-mr-1.5 rounded-lg p-1.5 text-muted hover:bg-hover hover:text-text md:hidden" onclick={() => app.goHome()} aria-label="Back">
        <ChevronLeft size={22} />
      </button>
      <!-- Who this is; a click edits the agent. The line below shows only while something is going on. -->
      <button
        class="-ml-1.5 flex min-w-0 items-center gap-2.5 rounded-xl py-1 pr-2.5 pl-1.5 text-left transition hover:bg-hover"
        onclick={() => (app.modal = { kind: 'agent', agentId: agent.id })}
        use:tip={agent.description ? `${agent.description} · click to edit` : 'Edit agent'}
        data-tip-side="bottom"
        aria-label={`Edit ${agent.name}`}
      >
        <AgentAvatar
          {agent}
          size={30}
          working={app.isWorking(agent.id)}
          waiting={app.isWaiting(agent.id)}
          mood={app.moods[agent.id]}
          activity={app.activityOf(agent.id)}
        />
        <span class="min-w-0">
          <span class="block truncate text-[14.5px] leading-tight font-semibold">{agent.name}</span>
          {#if app.isWaiting(agent.id)}
            <span class="block truncate text-[11.5px] font-medium text-warn">Needs your OK</span>
          {:else if app.isWorking(agent.id)}
            <span class="shimmer block truncate text-[11.5px]" title={app.detailOf(agent.id)}>{app.statusLine(agent.id)}</span>
          {/if}
        </span>
      </button>
      <div class="flex-1"></div>
      <ChatControls {agent} used={contextUsed} />
      <!-- The credit lives on Home; here only when it runs low -->
      {#if app.creditLow}<div class="max-md:hidden"><CreditBadge /></div>{/if}
      <!-- Call: green with a beating dot while on a call with this agent -->
      <button
        class="relative grid size-9 shrink-0 place-items-center rounded-full transition {call.agent?.id === agent.id
          ? 'bg-success/15 text-success'
          : 'text-muted hover:bg-hover hover:text-text'}"
        onclick={() => app.startCall(agent)}
        disabled={app.conn !== 'online'}
        use:tip={call.agent?.id === agent.id ? 'Back to the call' : `Call ${agent.name}`}
        aria-label={`Call ${agent.name}`}
      >
        <Phone size={16} />
        {#if call.agent?.id === agent.id}<span class="absolute top-1 right-1 size-2 animate-pulse rounded-full bg-success"></span>{/if}
      </button>
      <button
        class="grid size-9 shrink-0 place-items-center rounded-full text-muted transition hover:bg-hover hover:text-text"
        onclick={(e) => {
          const r = (e.currentTarget as HTMLElement).getBoundingClientRect();
          app.openAgentMenu(agent, r.right - 210, r.bottom + 4);
        }}
        use:tip={'More'}
        aria-label="More"
      >
        <Ellipsis size={17} />
      </button>
    </header>

    <!-- Messages -->
    <div class="relative min-h-0 flex-1">
    <div bind:this={scroller} class="h-full overflow-y-auto scroll-thin">
      <div bind:this={content} class="flex min-h-full flex-col">
      {#if app.loadingThread && app.messages.length === 0}
        <div class="flex flex-1 items-center justify-center text-faint">
          <LoaderCircle size={20} class="animate-spin" />
        </div>
      {:else if app.messages.length === 0}
        <div class="flex flex-1 flex-col items-center justify-center px-4 pb-16 text-center md:px-6 animate-fade-in">
          <AgentAvatar {agent} size={76} />
          <h2 class="mt-5 text-2xl font-semibold tracking-tight">{agent.role === 'new' ? 'What should I do?' : `How can ${agent.name} help?`}</h2>
          {#if agent.description}<p class="mt-1.5 text-[14px] text-muted">{agent.description}</p>{/if}
          <div class="mt-7 flex w-full max-w-md flex-col">
            {#each suggestions as s}
              <button
                class="rounded-xl px-4 py-2.5 text-[13.5px] text-muted transition hover:bg-hover hover:text-text"
                onclick={() => composer?.fill(s)}>{s}</button
              >
            {/each}
          </div>
        </div>
      {:else}
        <div class="mx-auto flex w-full max-w-[46rem] flex-col gap-5 px-4 pt-3 pb-8 md:px-6">
          {#if app.older}
            {#key app.messages[0].id}<div bind:this={top} class="flex h-6 justify-center text-faint"><LoaderCircle size={16} class="animate-spin" /></div>{/key}
          {/if}
          {#each app.messages as message, i (message.id)}
            {#if i === 0 || newDay(app.messages[i - 1].created_at, message.created_at)}
              <div class="flex justify-center">
                <span class="py-1 text-[11.5px] text-faint">
                  {dayLabel(message.created_at)}
                </span>
              </div>
            {/if}
            {#if i === firstKept && app.thread?.summary && (i > 0 || !app.older)}
              <!-- Where the chat was compacted: a full-width divider, so it's easy to spot -->
              <div class="flex flex-col items-center gap-2">
                <div class="flex w-full items-center gap-3">
                  <span class="h-px flex-1 bg-line"></span>
                  <button
                    class="flex items-center gap-2 rounded-full px-3 py-1 text-[12px] text-faint transition hover:bg-hover hover:text-text"
                    onclick={() => (showSummary = !showSummary)}
                    aria-expanded={showSummary}
                  >
                    <Archive size={13} />
                    <span>{app.older + firstKept} earlier {app.older + firstKept === 1 ? 'message' : 'messages'} summarized</span>
                    <span class="text-faint">·</span>
                    <span class="font-medium">{showSummary ? 'Hide' : 'Show'} summary</span>
                  </button>
                  <span class="h-px flex-1 bg-line"></span>
                </div>
                {#if showSummary}
                  <div class="w-full rounded-xl border border-line bg-surface/60 px-4 py-3 text-[13px] text-muted" transition:fold>
                    <Markdown text={app.thread.summary} />
                  </div>
                {/if}
              </div>
            {/if}
            {#if !repeatedBelow(message, app.messages[i + 1])}
              <MessageItem {message} {agent} isLast={i === app.messages.length - 1} grouped={continues(message, shownBefore(i))} />
            {/if}
          {/each}
          {#if compacting}<CompactNote {...compacting} />{/if}
        </div>
      {/if}
      </div>
    </div>
    {#if away}
      <button
        class="absolute bottom-3 left-1/2 flex -translate-x-1/2 items-center gap-1.5 rounded-full border border-line-strong bg-elevated px-3 py-1.5 text-[12px] text-muted shadow-[var(--shadow-pop)] transition hover:text-text"
        transition:pop={{ from: 'bottom' }}
        onclick={() => follower.stick(true)}
      >
        <ArrowDown size={13} /> Latest
      </button>
    {/if}
    </div>

    <!-- Composer -->
    <div class="shrink-0 px-2 pb-[max(0.5rem,env(safe-area-inset-bottom))] md:px-6 md:pb-5">
      <div class="mx-auto w-full max-w-[46rem] md:px-1">
        {#if threadId && app.queues[threadId]?.length}
          {@const queue = app.queues[threadId]}
          <div class="mb-2 max-h-40 overflow-y-auto rounded-2xl border border-line bg-surface/80 p-1.5 scroll-thin animate-fade-in">
            <div class="flex items-center gap-1.5 px-2 pt-0.5 pb-1 text-[11.5px] text-faint">
              <ListOrdered size={12} />
              {queue.length} queued · {running ? `sends when ${agent.name} finishes` : 'sending…'}
            </div>
            {#each queue as q, i (q.id)}
              <div class="group flex items-center gap-2 rounded-xl px-2 py-1.5 hover:bg-hover">
                <span class="w-4 shrink-0 text-center text-[11px] text-faint tabular-nums">{i + 1}</span>
                <span class="min-w-0 flex-1 truncate text-[13px]">{q.content || 'Files'}</span>
                {#if q.attachments.length}
                  <span class="flex shrink-0 items-center gap-0.5 text-[11px] text-faint"><Paperclip size={11} />{q.attachments.length}</span>
                {/if}
                <button
                  class="flex shrink-0 items-center gap-1 rounded-full bg-hover px-2.5 py-0.5 text-[11.5px] font-medium text-text transition hover:bg-line-strong"
                  onclick={() => app.steerQueued(threadId, q.id)}
                  use:tip={`Stop what ${agent.name} is doing and answer this now`}
                  data-tip-side="top"
                >
                  <CornerDownRight size={12} /> Send now
                </button>
                <button
                  class="shrink-0 rounded-md p-1 text-faint transition hover:bg-hover hover:text-text"
                  onclick={() => app.removeQueued(threadId, q.id)}
                  use:tip={'Remove from the queue'}
                  data-tip-side="top"
                  aria-label="Remove from the queue"
                >
                  <X size={13} />
                </button>
              </div>
            {/each}
          </div>
        {/if}
        <ApprovalDock />
        <Composer
          bind:this={composer}
          agentId={agent.id}
          placeholder="Message {agent.name}…"
          {running}
          disabled={app.conn !== 'online'}
        />
      </div>
    </div>
  </section>
{/if}
