<script lang="ts">
  // Home: ask Iris something straight away, and see what needs you. The agents are in the
  // sidebar; where it's folded or there is none (phones), they are listed here.
  import { ArrowUpRight, Bell, KeyRound, Plus, Search, Settings, TriangleAlert, X } from '@lucide/svelte';
  import { alerts } from '../alerts.svelte';
  import { app } from '../app.svelte';
  import { layout } from '../layout.svelte';
  import { greeting } from '../time';
  import ApprovalDock from './ApprovalDock.svelte';
  import AgentAvatar from './AgentAvatar.svelte';
  import AgentRow from './AgentRow.svelte';
  import Composer from './Composer.svelte';
  import GetMore from './GetMore.svelte';
  import CreditBadge from './CreditBadge.svelte';
  import NewsList from './NewsList.svelte';
  import { MAX_AGENTS } from '../types';

  const iris = $derived(app.mainAgent);
  const working = $derived(app.agents.filter((a) => app.isWorking(a.id)));
  const unread = $derived(app.agents.filter((a) => app.unread[a.id]).length);
  const status = $derived(
    app.pendingApprovals.length
      ? `${app.pendingApprovals.length} ${app.pendingApprovals.length === 1 ? 'step waits' : 'steps wait'} for your approval`
      : working.length
        ? `${working.map((a) => a.name).join(', ')} ${working.length === 1 ? 'is' : 'are'} working`
        : unread
          ? `${unread} ${unread === 1 ? 'agent has' : 'agents have'} something new`
          : 'Everything is quiet',
  );

  // Nothing was ever asked: a few first tasks that work right away, one tap each.
  const fresh = $derived(app.previewsLoaded && !Object.keys(app.previews).length && !working.length);
  const starters = [
    'What can you do for me?',
    'Check how my computer is doing: disk space, memory and updates',
    'Find the most important news of today and sum it up in five lines',
    'Help me plan my week. Ask me what you need to know',
  ];

  // The message goes to Iris, in her chat.
  async function ask(text: string, files: File[]) {
    if (!iris) return false;
    await app.openAgent(iris.id);
    return app.send(text, files);
  }
</script>

<div class="relative flex h-full flex-col">
  <!-- Phones have no sidebar: its buttons sit up here. The credit is in the same corner as in chats. -->
  <header class="flex h-14 shrink-0 items-center gap-1 pr-2 pl-4 md:px-4">
    {#if layout.narrow}
      <img src="/iris.png" alt="" class="size-7 rounded-lg" />
      <span class="ml-1.5 text-[15px] font-semibold tracking-tight">I.R.I.S.</span>
    {/if}
    <span class="flex-1"></span>
    {#if app.aiConnected}<CreditBadge />{/if}
    {#if layout.narrow}
      <button class="grid size-10 place-items-center rounded-xl text-muted" onclick={() => (app.modal = { kind: 'search' })} aria-label="Search chats"><Search size={19} /></button>
      <button class="grid size-10 place-items-center rounded-xl text-muted" onclick={() => (app.modal = { kind: 'settings' })} aria-label="Settings"><Settings size={19} /></button>
    {/if}
  </header>
<div class="min-h-0 flex-1 overflow-y-auto scroll-thin">
  <div class="mx-auto flex min-h-full max-w-2xl flex-col px-4 pb-10 md:px-6">
    <!-- With nothing else on the page the greeting sits a little above the middle -->
    <div class={layout.list ? 'pt-[max(1rem,13vh)]' : 'pt-8 md:pt-12'}>
      {#if iris && !layout.narrow}
        <div class="mb-5 flex justify-center">
          <AgentAvatar agent={iris} size={84} working={app.isWorking(iris.id)} waiting={app.isWaiting(iris.id)} mood={app.moods[iris.id]} activity={app.activityOf(iris.id)} sleepy={app.sleepy} />
        </div>
      {/if}
      <h1 class="text-[26px] font-semibold tracking-tight md:text-center md:text-[30px]">{greeting()}{app.setup.name ? `, ${app.setup.name}` : ''}</h1>
      <p class="mt-1 text-[14px] md:text-center {app.pendingApprovals.length ? 'text-warn' : 'text-faint'}">{fresh && app.aiConnected ? 'What should we start with?' : status}</p>
    </div>

    {#if iris && !app.aiConnected}
      <!-- Without an AI nobody can answer: say so here, not in the first failed reply -->
      <button
        class="mt-6 flex w-full items-center gap-3 rounded-2xl border border-line-strong bg-surface px-4 py-3.5 text-left transition hover:bg-elevated"
        onclick={() => (app.setupOpen = true)}
      >
        <KeyRound size={18} class="shrink-0 text-accent-hi" />
        <span class="min-w-0 flex-1">
          <span class="block text-[14px] font-medium">Connect an AI to start</span>
          <span class="block text-[12.5px] text-faint">{iris.name} can't answer before that. It takes a minute.</span>
        </span>
      </button>
    {:else if iris}
      <div class="mt-6">
        <Composer agentId={iris.id} placeholder="Ask {iris.name} anything…" running={false} disabled={app.conn !== 'online'} onsend={ask} />
      </div>
      {#if fresh}
        <div class="mt-3 flex flex-col animate-fade-in" aria-label="Ideas for a first task">
          {#each starters as s (s)}
            <button class="group flex items-center gap-3 rounded-xl px-3 py-2.5 text-left text-[13.5px] text-muted transition hover:bg-hover/60 hover:text-text" disabled={app.conn !== 'online'} onclick={() => ask(s, [])}>
              <span class="min-w-0 flex-1">{s}</span>
              <ArrowUpRight size={15} class="shrink-0 text-faint transition group-hover:text-accent-hi" />
            </button>
          {/each}
        </div>
      {/if}
    {/if}

    <!-- Who has something for the user or is at work. (Without the sidebar the list below says it.) -->
    {#if layout.list}<NewsList />{/if}

    {#if alerts.offer && Object.keys(app.previews).length}
      <div class="mt-5 flex items-center justify-center gap-1 text-[12.5px] text-faint">
        <Bell size={13} class="mr-1 shrink-0" />
        <span>Want a notification when an agent is done or needs you?</span>
        <button class="shrink-0 rounded-lg px-2 py-1 font-medium text-accent-hi transition hover:bg-hover" onclick={() => void alerts.turnOn()}>Turn on</button>
        <button class="grid size-7 shrink-0 place-items-center rounded-lg transition hover:bg-hover hover:text-text" onclick={() => alerts.turnOff()} aria-label="No thanks"><X size={13} /></button>
      </div>
    {/if}

    <!-- What went wrong (what waits for the user's OK slides up at the bottom) -->
    {#if app.problems.length}
      <div class="mt-8">
          <button
            class="flex w-full items-center gap-3 rounded-2xl border border-line-strong bg-surface px-4 py-3 text-left transition hover:bg-elevated animate-fade-in"
            onclick={() => (app.modal = { kind: 'problems' })}
          >
            <TriangleAlert size={17} class="shrink-0 text-danger" />
            <span class="min-w-0 flex-1">
              <span class="block text-[13.5px] font-medium">{app.problems.length === 1 ? '1 problem needs a look' : `${app.problems.length} problems need a look`}</span>
              <span class="block truncate text-[12.5px] text-faint">{app.problems[0].title} · {app.problems[0].detail}</span>
            </span>
          </button>
      </div>
    {/if}

    {#if app.setup.tips && app.aiConnected}<GetMore />{/if}

    {#if !layout.list}
      <div class="mt-7 -mx-1.5 flex flex-col gap-0.5">
        {#each app.orderedAgents as agent (agent.id)}
          <button
            class="block w-full rounded-xl"
            onclick={() => app.openAgent(agent.id)}
            oncontextmenu={(e) => {
              e.preventDefault();
              app.openAgentMenu(agent, e.clientX, e.clientY);
            }}
            aria-label={agent.name}
          >
            <AgentRow {agent} large />
          </button>
        {/each}
        {#if app.agents.length < MAX_AGENTS}
          <button class="flex items-center gap-3 rounded-xl px-3 py-2.5 text-[14px] text-faint transition hover:bg-hover/60 hover:text-text" onclick={() => app.summonAgent()}>
            <span class="flex w-[42px] justify-center"><Plus size={19} /></span> New agent
          </button>
        {/if}
      </div>
    {/if}
  </div>
</div>
<div class="pointer-events-none absolute inset-x-0 bottom-0 px-3 pb-[max(0.5rem,env(safe-area-inset-bottom))] md:px-6 md:pb-4">
  <div class="pointer-events-auto mx-auto max-w-2xl"><ApprovalDock /></div>
</div>
</div>
