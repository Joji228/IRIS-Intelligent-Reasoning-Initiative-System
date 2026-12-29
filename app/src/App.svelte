<script lang="ts">
  import { WifiOff } from '@lucide/svelte';
  import { onMount } from 'svelte';
  import { app } from './lib/app.svelte';
  import { layout } from './lib/layout.svelte';
  import AgentCreator from './lib/components/AgentCreator.svelte';
  import AgentEditor from './lib/components/AgentEditor.svelte';
  import ChatView from './lib/components/ChatView.svelte';
  import ConnectScreen from './lib/components/ConnectScreen.svelte';
  import LinkSignIn from './lib/components/LinkSignIn.svelte';
  import Home from './lib/components/Home.svelte';
  import Rail from './lib/components/Rail.svelte';
  import Settings from './lib/components/Settings.svelte';
  import SearchPanel from './lib/components/SearchPanel.svelte';
  import ProblemsPanel from './lib/components/ProblemsPanel.svelte';
  import Setup from './lib/components/Setup.svelte';
  import BackupAsk from './lib/components/BackupAsk.svelte';
  import ContextMenu from './lib/components/ContextMenu.svelte';
  import Toasts from './lib/components/Toasts.svelte';
  import UpdateBanner from './lib/components/UpdateBanner.svelte';
  import CallView from './lib/components/CallView.svelte';
  import CallBar from './lib/components/CallBar.svelte';
  import { call } from './lib/call/call.svelte';

  onMount(() => {
    void app.start();
  });

  // The browser tab counts the agents that have something for the user.
  $effect(() => {
    document.title = app.waitingCount ? `(${app.waitingCount}) I.R.I.S.` : 'I.R.I.S.';
  });

  // Keyboard shortcuts: Ctrl+, settings, Ctrl+H home, Ctrl+K search chats.
  function onkeydown(e: KeyboardEvent) {
    if (!e.ctrlKey || e.altKey || app.modal || settingUp) return;
    const key = e.key.toLowerCase();
    if (key === 'k') {
      e.preventDefault();
      app.modal = { kind: 'search' };
    } else if (key === ',') {
      e.preventDefault();
      app.modal = { kind: 'settings' };
    } else if (key === 'h') {
      e.preventDefault();
      app.goHome();
    }
  }

  // Right-click: our own menu, except where the browser's is useful (typing,
  // or copying selected text). Orbs open their own menu before this.
  function oncontextmenu(e: MouseEvent) {
    if (e.defaultPrevented) return;
    const t = e.target as HTMLElement;
    if (t.closest('input, textarea, [contenteditable="true"]') || window.getSelection()?.toString()) return;
    e.preventDefault();
    app.openAppMenu(e.clientX, e.clientY);
  }

  const settingUp = $derived((app.conn === 'online' || app.conn === 'reconnecting') && (!app.setup.done || app.setupOpen));
  const ready = $derived(app.conn === 'online' || app.conn === 'reconnecting');
</script>

<svelte:window {onkeydown} {oncontextmenu} />

{#if ready}
  <!-- Connection trouble: a red bar across the very top -->
  {#if app.conn === 'reconnecting' || !app.online}
    <div class="flex h-7 shrink-0 items-center justify-center gap-2 bg-danger text-[12px] font-medium text-white animate-fade-in">
      <WifiOff size={13} />
      {app.conn === 'reconnecting'
        ? "Can't reach the I.R.I.S. engine. Reconnecting…"
        : `No connection to ${app.defaultModel?.provider_name ?? 'the AI provider'}: check the internet. Agents can't answer until it's back.`}
    </div>
  {/if}
  {#if settingUp}
    <Setup />
  {:else}
  <UpdateBanner />
  <!-- A call going on behind the app: a strip at the top, click to go back -->
  {#if call.active && !call.open}<CallBar />{/if}
  <div class="flex min-h-0 flex-1">
    <!-- Phones have no sidebar: Home lists the chats, a chat takes the whole screen -->
    {#if !layout.narrow}<Rail />{/if}
    <main class="relative min-w-0 flex-1 bg-bg">
      {#if app.view.kind === 'home'}
        <Home />
      {:else}
        <ChatView />
      {/if}
    </main>
  </div>
  {/if}
{:else if app.conn === 'signin'}
  <LinkSignIn />
{:else}
  <ConnectScreen />
{/if}

{#if app.modal?.kind === 'newAgent'}
  <AgentCreator />
{:else if app.modal?.kind === 'agent'}
  <AgentEditor agentId={app.modal.agentId} />
{:else if app.modal?.kind === 'settings'}
  <Settings tab={app.modal.tab} />
{:else if app.modal?.kind === 'search'}
  <SearchPanel />
{:else if app.modal?.kind === 'problems'}
  <ProblemsPanel />
{:else if app.conn === 'online' && !settingUp && !app.backupsChosen}
  <BackupAsk />
{/if}

{#if call.active && call.open}<CallView />{/if}

<Toasts />
<ContextMenu />
