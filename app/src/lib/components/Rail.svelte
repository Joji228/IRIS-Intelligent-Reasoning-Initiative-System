<script lang="ts">
  import { PanelLeftClose, PanelLeftOpen, Plus, Search, Settings, TriangleAlert } from '@lucide/svelte';
  import { tick } from 'svelte';
  import { flip } from 'svelte/animate';
  import { app, RAIL_DEFAULT, RAIL_LIST, RAIL_LIST_DEFAULT } from '../app.svelte';
  import { layout } from '../layout.svelte';
  import { tip } from '../tooltip';
  import type { Agent } from '../types';
  import AgentAvatar from './AgentAvatar.svelte';
  import AgentRow from './AgentRow.svelte';
  import { MAX_AGENTS } from '../types';

  const isHome = $derived(app.view.kind === 'home');
  const activeAgentId = $derived(app.view.kind === 'agent' ? app.view.agentId : null);
  const main = $derived(app.orderedAgents.find((a) => a.role === 'main'));
  const others = $derived(app.orderedAgents.filter((a) => a.role !== 'main'));

  // Wide enough, the bar is a chat list: name, last message, time. Narrow, just the orbs.
  const list = $derived(layout.list);

  const label = (agent: Agent) => {
    const waiting = app.isWaiting(agent.id);
    const working = app.isWorking(agent.id);
    return (
      (agent.role === 'main' ? `${agent.name} · Chief of Staff` : agent.role === 'temp' ? `${agent.name} · one-off` : agent.name) +
      (waiting ? ' · needs your approval' : working ? ' · working…' : '')
    );
  };

  // ---- drag to reorder (Iris stays first) ----
  // Pointer events rather than HTML drag and drop: the desktop window takes
  // those for dropping files.
  // ($state only because the list's branches rebind it; nothing renders from it.)
  const slots = $state<Record<string, HTMLElement>>({});
  let pressed: { id: string; y: number; grab: number } | null = null;
  let dragging = $state<string | null>(null);
  // How far the dragged orb sits from its slot: it follows the pointer exactly.
  let dragDy = $state(0);
  let justDragged = false;

  const centerOf = (id: string) => {
    const r = slots[id]?.getBoundingClientRect();
    return r ? r.top + r.height / 2 : 0;
  };

  function onpointerdown(e: PointerEvent, agent: Agent) {
    if (e.button !== 0 || agent.role === 'main') return;
    pressed = { id: agent.id, y: e.clientY, grab: e.clientY - centerOf(agent.id) };
    (e.currentTarget as HTMLElement).setPointerCapture(e.pointerId);
  }

  function onpointermove(e: PointerEvent) {
    if (!pressed) return;
    if (!dragging) {
      if (Math.abs(e.clientY - pressed.y) < 4) return;
      dragging = pressed.id;
    }
    const ids = others.map((a) => a.id);
    const rest = ids.filter((id) => id !== dragging);
    // Insert before the first orb whose middle is below the pointer.
    const at = rest.filter((id) => {
      const r = slots[id]?.getBoundingClientRect();
      return r && r.top + r.height / 2 < e.clientY;
    }).length;
    const next = [...rest];
    next.splice(at, 0, dragging);
    if (next.join() !== ids.join()) app.setOrbOrder(next);
    // Measure after the reorder: the slot may have moved.
    const id = dragging;
    void tick().then(() => {
      if (dragging === id && pressed) dragDy = e.clientY - pressed.grab - centerOf(id);
    });
    dragDy = e.clientY - pressed.grab - centerOf(dragging);
  }

  function onpointerup() {
    justDragged = !!dragging;
    pressed = null;
    dragging = null;
    dragDy = 0;
  }

  function open(agent: Agent) {
    // The click that ends a drag doesn't open the chat.
    if (justDragged) {
      justDragged = false;
      return;
    }
    app.openAgent(agent.id);
  }

  // ---- resizing the bar ----
  let resizing = $state(false);
  let resizeFrom = { x: 0, width: 0 };

  function startResize(e: PointerEvent) {
    resizing = true;
    resizeFrom = { x: e.clientX, width: app.railWidth };
    (e.currentTarget as HTMLElement).setPointerCapture(e.pointerId);
  }
  function moveResize(e: PointerEvent) {
    if (resizing) app.setRailWidth(resizeFrom.width + e.clientX - resizeFrom.x, false);
  }
  function endResize() {
    if (!resizing) return;
    resizing = false;
    // In between, neither names nor orbs fit well: snap to one of the two.
    app.setRailWidth(app.railWidth < RAIL_LIST ? RAIL_DEFAULT : app.railWidth);
  }
</script>

{#snippet orb(agent: Agent)}
  {@const active = activeAgentId === agent.id}
  {@const working = app.isWorking(agent.id)}
  {@const waiting = app.isWaiting(agent.id)}
  <span
    class="absolute top-1/2 left-0 w-[3px] -translate-y-1/2 rounded-r-full bg-text transition-all {active ? 'h-6' : 'h-0'}"
  ></span>
  <button
    class="touch-none rounded-[14px] {dragging === agent.id
      ? 'relative z-10 scale-110 cursor-grabbing drop-shadow-[0_8px_14px_rgb(0_0_0/0.45)]'
      : 'transition hover:scale-[1.04] active:scale-95'} {active ? '' : 'opacity-85 hover:opacity-100'}"
    style:translate={dragging === agent.id ? `0 ${dragDy}px` : undefined}
    onclick={() => open(agent)}
    onpointerdown={(e) => onpointerdown(e, agent)}
    {onpointermove}
    {onpointerup}
    onpointercancel={onpointerup}
    oncontextmenu={(e) => {
      e.preventDefault();
      app.openAgentMenu(agent, e.clientX, e.clientY);
    }}
    use:tip={dragging || working || waiting ? '' : label(agent)}
    aria-label={agent.name}
  >
    <AgentAvatar
      {agent}
      size={40}
      {working}
      {waiting}
      mood={app.moods[agent.id]}
      activity={app.activityOf(agent.id)}
      detail={app.detailOf(agent.id)}
      unread={app.unread[agent.id]}
      sleepy={app.sleepy}
      speech={!dragging}
    />
  </button>
{/snippet}

{#snippet row(agent: Agent)}
  <button
    class="block w-full touch-none rounded-xl {dragging === agent.id ? 'relative z-10 cursor-grabbing bg-elevated shadow-[0_10px_24px_rgb(0_0_0/0.4)]' : ''}"
    style:translate={dragging === agent.id ? `0 ${dragDy}px` : undefined}
    onclick={() => open(agent)}
    onpointerdown={(e) => onpointerdown(e, agent)}
    {onpointermove}
    {onpointerup}
    onpointercancel={onpointerup}
    oncontextmenu={(e) => {
      e.preventDefault();
      app.openAgentMenu(agent, e.clientX, e.clientY);
    }}
    title={app.isWorking(agent.id) ? app.detailOf(agent.id) : undefined}
    aria-label={agent.name}
    aria-current={activeAgentId === agent.id ? 'page' : undefined}
  >
    <AgentRow {agent} active={activeAgentId === agent.id} />
  </button>
{/snippet}

<nav
  class="relative flex h-full shrink-0 flex-col border-r border-line bg-rail pt-3 pb-2 {list ? 'items-stretch px-2' : 'items-center'}"
  style:width="{app.railWidth}px"
>
  <!-- Home, search and folding the list -->
  {#if list}
    <div class="mb-2 flex items-center gap-0.5">
      <button
        class="flex min-w-0 flex-1 items-center gap-2.5 rounded-xl px-2.5 py-1.5 text-left transition {isHome ? 'bg-hover' : 'hover:bg-hover/60'}"
        onclick={() => app.goHome()}
        aria-label="Home"
      >
        <img src="/iris.png" alt="" class="size-7 rounded-lg" />
        <span class="truncate text-[14px] font-semibold tracking-tight">I.R.I.S.</span>
      </button>
      {@render tool(Search, 'Search chats (Ctrl K)', () => (app.modal = { kind: 'search' }))}
      {@render tool(PanelLeftClose, 'Hide the names', () => app.setRailWidth(RAIL_DEFAULT))}
    </div>
  {:else}
    <div class="relative mb-2 flex w-full justify-center">
      {#if isHome}<span class="absolute top-1/2 left-0 h-6 w-[3px] -translate-y-1/2 rounded-r-full bg-text"></span>{/if}
      <button class="rounded-xl transition active:scale-95" onclick={() => app.goHome()} use:tip={'Home'} aria-label="Home">
        <img src="/iris.png" alt="I.R.I.S." class="size-9 rounded-xl" />
      </button>
    </div>
  {/if}

  <!-- Agents: Iris, then the rest in the user's order (drag to reorder) -->
  <div class="flex w-full flex-1 flex-col overflow-x-hidden overflow-y-auto pt-1 pb-1 scroll-none {list ? 'gap-0.5' : 'items-center gap-2.5'}">
    {#if main}
      <div class="relative flex w-full shrink-0 justify-center">{#if list}{@render row(main)}{:else}{@render orb(main)}{/if}</div>
    {/if}
    {#each others as agent (agent.id)}
      <div class="relative flex w-full shrink-0 justify-center" bind:this={slots[agent.id]} animate:flip={{ duration: agent.id === dragging ? 0 : 110 }}>
        {#if list}{@render row(agent)}{:else}{@render orb(agent)}{/if}
      </div>
    {/each}
    {#if app.agents.length < MAX_AGENTS}
      <button
        class="flex shrink-0 items-center rounded-xl text-faint transition hover:bg-hover/60 hover:text-text {list ? 'w-full gap-3 px-2.5 py-2 text-[13px]' : 'size-10 justify-center'}"
        onclick={() => app.summonAgent()}
        use:tip={list ? '' : 'New agent'}
        aria-label="New agent"
      >
        <span class="flex justify-center {list ? 'w-[34px]' : ''}"><Plus size={18} /></span>
        {#if list}New agent{/if}
      </button>
    {/if}
  </div>

  <!-- Bottom: what went wrong (only then), and Settings -->
  <div class="mt-2 flex flex-col {list ? 'gap-0.5' : 'items-center gap-1'}">
    {#if app.problems.length}
      <button
        class="relative flex items-center rounded-xl text-danger transition hover:bg-danger-soft {list ? 'w-full gap-3 px-2.5 py-2 text-[13px]' : 'size-10 justify-center'}"
        onclick={() => (app.modal = { kind: 'problems' })}
        use:tip={list ? '' : app.problems.length === 1 ? '1 problem needs a look' : `${app.problems.length} problems need a look`}
        aria-label="Problems"
      >
        <span class="flex justify-center {list ? 'w-[34px]' : ''}"><TriangleAlert size={17} /></span>
        {#if list}{app.problems.length === 1 ? '1 problem' : `${app.problems.length} problems`}{/if}
        {#if !list}<span class="absolute top-1.5 right-1.5 size-2 rounded-full bg-danger"></span>{/if}
      </button>
    {/if}
    {#if !list}
      {@render tool(PanelLeftOpen, 'Show the names', () => app.setRailWidth(RAIL_LIST_DEFAULT))}
      {@render tool(Search, 'Search chats (Ctrl K)', () => (app.modal = { kind: 'search' }))}
      {@render tool(Settings, 'Settings', () => (app.modal = { kind: 'settings' }))}
    {:else}
      <button
        class="flex w-full items-center gap-3 rounded-xl px-2.5 py-2 text-[13px] text-muted transition hover:bg-hover/60 hover:text-text"
        onclick={() => (app.modal = { kind: 'settings' })}
      >
        <span class="flex w-[34px] justify-center"><Settings size={17} /></span>Settings
      </button>
    {/if}
  </div>

  <!-- Drag the edge to resize; double-click goes back to the usual width -->
  <!-- svelte-ignore a11y_no_static_element_interactions -->
  <div
    class="absolute top-0 -right-1 z-20 h-full w-2 cursor-col-resize touch-none transition-colors {resizing ? 'bg-accent/40' : 'hover:bg-line-strong'}"
    onpointerdown={startResize}
    onpointermove={moveResize}
    onpointerup={endResize}
    onpointercancel={endResize}
    ondblclick={() => app.setRailWidth(RAIL_LIST_DEFAULT)}
  ></div>
</nav>

{#snippet tool(Icon: typeof Search, name: string, action: () => void)}
  <button class="grid size-9 shrink-0 place-items-center rounded-xl text-faint transition hover:bg-hover hover:text-text" onclick={action} use:tip={name} aria-label={name}>
    <Icon size={17} />
  </button>
{/snippet}
