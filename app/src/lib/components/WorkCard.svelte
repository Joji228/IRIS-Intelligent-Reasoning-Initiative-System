<script lang="ts">
  // An agent's behind-the-scenes work (commands, files, searches, or for Iris
  // the team: creating agents, handing out tasks, waiting on them) folded into
  // one quiet line with a live status. Click it to see every step.
  import { ChevronRight, CircleAlert, LoaderCircle, ShieldAlert, Users, Wrench } from '@lucide/svelte';
  import { fold } from '../motion';
  import { app } from '../app.svelte';
  import { noteOf, stepTitle } from '../steps';
  import type { Round } from '../types';
  import AgentAvatar from './AgentAvatar.svelte';
  import Markdown from './Markdown.svelte';
  import Thinking from './Thinking.svelte';
  import ToolCard from './ToolCard.svelte';

  let { rounds, live }: { rounds: Round[]; live: boolean } = $props();
  // Folded, unless all of the thinking is to be seen: it is in here, between the steps.
  let picked = $state<boolean | null>(null);
  const open = $derived(picked ?? app.fullThinking);

  const steps = $derived(rounds.flatMap((r) => r.tools));
  const argOf = (args: string, key: string) => {
    try {
      const v = (JSON.parse(args || '{}') as Record<string, unknown>)[key];
      return typeof v === 'string' ? v.trim() : '';
    } catch {
      return '';
    }
  };
  // The agents put to work, in order, as they exist now (one-offs may be gone).
  const helpers = $derived.by(() => {
    const names: string[] = [];
    for (const s of steps) {
      const name = s.name === 'delegate_task' ? argOf(s.arguments, 'agent') : s.name === 'create_agent' ? argOf(s.arguments, 'name') : '';
      if (name && !names.some((n) => n.toLowerCase() === name.toLowerCase())) names.push(name);
    }
    return names.map((name) => ({
      name,
      agent: app.agents.find((a) => a.name.toLowerCase() === name.toLowerCase()),
    }));
  });
  const waitingOn = $derived(helpers.find((h) => h.agent && app.isWaiting(h.agent.id)));
  const workingOn = $derived(helpers.filter((h) => h.agent && app.isWorking(h.agent.id)));
  const lastStep = $derived(steps[steps.length - 1]);

  // What the steps were, in words: "9 commands, 1 file written, 2 searches".
  const KINDS: Record<string, [string, string]> = {
    run_command: ['command', 'commands'],
    write_file: ['file written', 'files written'],
    code_write: ['file written', 'files written'],
    edit_file: ['edit', 'edits'],
    code_edit: ['edit', 'edits'],
    search_files: ['file search', 'file searches'],
    check_command: ['command check', 'command checks'],
    read_file: ['file read', 'files read'],
    code_read: ['file read', 'files read'],
    list_files: ['folder listed', 'folders listed'],
    web_search: ['search', 'searches'],
    web_fetch: ['page read', 'pages read'],
    browser_open: ['page opened', 'pages opened'],
    browser_read: ['page read', 'pages read'],
    search_chats: ['chat search', 'chat searches'],
    system_status: ['health check', 'health checks'],
    app_updates: ['update check', 'update checks'],
    windows_updates: ['update check', 'update checks'],
    search_apps: ['app search', 'app searches'],
    update_apps: ['install', 'installs'],
    install_app: ['install', 'installs'],
    uninstall_app: ['removal', 'removals'],
    power: ['power action', 'power actions'],
    memory: ['memory note', 'memory notes'],
    view_image: ['image viewed', 'images viewed'],
    browser_click: ['click', 'clicks'],
    browser_type: ['entry typed', 'entries typed'],
    get_settings: ['settings look', 'settings looks'],
    change_setting: ['setting changed', 'settings changed'],
    about_iris: ['guide lookup', 'guide lookups'],
    check_task: ['task check', 'task checks'],
    request_tools: ['tool request', 'tool requests'],
  };
  const tally = $derived.by(() => {
    const counts = new Map<string, [number, [string, string]]>();
    for (const s of steps) {
      const kind = KINDS[s.name] ?? ['other step', 'other steps'];
      const key = kind[0];
      counts.set(key, [(counts.get(key)?.[0] ?? 0) + 1, kind]);
    }
    return [...counts.values()].map(([n, [one, many]]) => `${n} ${n === 1 ? one : many}`).join(', ');
  });
  const failed = $derived(steps.filter((s) => s.status === 'error' || s.status === 'denied').length);
  const asking = $derived(steps.some((s) => s.status === 'awaiting_approval'));
  // Still going: this reply is streaming, or a helper it started is busy.
  const active = $derived(live || !!waitingOn || workingOn.length > 0);
  const title = $derived(
    helpers.length
      ? `${helpers.map((h) => h.name).join(', ')} ${active ? (helpers.length > 1 ? 'are' : 'is') + ' on it' : helpers.length > 1 ? 'helped' : 'helped out'}`
      : active
        ? (lastStep ? stepTitle(lastStep) : 'Working…')
        : steps.length === 1
          ? stepTitle(steps[0])
          : `Worked through ${steps.length} steps`,
  );
  const status = $derived.by(() => {
    if (waitingOn) return `${waitingOn.name} needs your approval`;
    if (workingOn.length) {
      const h = workingOn[0];
      const what = h.agent ? app.activityOf(h.agent.id) : '';
      return `${h.name} is working${what && what !== 'thinking' ? ` · ${what.replace(/_/g, ' ')}` : '…'}`;
    }
    if (live) {
      if (helpers.length) return lastStep ? stepTitle(lastStep) : 'Working…';
      const now = lastStep ? noteOf(lastStep) : '';
      return steps.length > 1 ? `step ${steps.length}${now ? ` · ${now}` : ''}` : now;
    }
    // One step: its real outcome (a "task was stopped" summary shouldn't read "Done").
    if (!helpers.length && steps.length === 1) {
      const s = steps[0];
      if (s.name === 'run_command') return noteOf(s);
      if (s.status === 'error') return 'failed';
      if (s.status === 'denied') return 'not allowed';
      if (s.status === 'cancelled') return 'stopped';
      return '';
    }
    if (!helpers.length) return `${tally}${failed ? ` · ${failed} failed` : ''}`;
    return `${steps.length} ${steps.length === 1 ? 'step' : 'steps'}`;
  });
</script>

<!-- One quiet line: what happened, then the details dimmed next to it. A click unfolds the steps. -->
<div class="my-1.5 -ml-2">
  <button
    class="flex max-w-full items-center gap-2 rounded-lg px-2 py-1 text-left text-[13px] transition hover:bg-hover {waitingOn
      ? 'bg-warn/10'
      : ''}"
    onclick={() => (picked = !open)}
    aria-expanded={open}
  >
    {#if helpers.length}
      <span class="flex shrink-0 -space-x-1.5">
        {#each helpers.slice(0, 3) as h (h.name)}
          {#if h.agent}
            <AgentAvatar
              agent={h.agent}
              size={20}
              working={live && app.isWorking(h.agent.id)}
              waiting={app.isWaiting(h.agent.id)}
              still={!active}
            />
          {:else}
            <Users size={14} class="text-faint" />
          {/if}
        {/each}
      </span>
    {:else if asking}
      <ShieldAlert size={14} class="shrink-0 text-warn" />
    {:else if active}
      <LoaderCircle size={14} class="shrink-0 animate-spin text-accent-hi" />
    {:else if failed && steps.length === 1}
      <CircleAlert size={14} class="shrink-0 text-danger" />
    {:else}
      <Wrench size={14} class="shrink-0 text-faint" />
    {/if}
    <span class="{status ? 'max-w-[13rem] shrink-0 sm:max-w-[26rem]' : 'min-w-0'} truncate font-medium {active ? 'text-text' : 'text-muted'}">{title}</span>
    {#if status}
      <span class="min-w-0 truncate text-[12.5px] {waitingOn ? 'text-warn' : 'text-faint'}">
        {#if active && !waitingOn}<span class="shimmer">{status}</span>{:else}{status}{/if}
      </span>
    {/if}
    {#if waitingOn}<ShieldAlert size={15} class="shrink-0 text-warn" />{/if}
    <ChevronRight size={14} class="shrink-0 text-faint transition-transform {open ? 'rotate-90' : ''}" />
  </button>
  {#if open}
    <div class="mt-1 ml-[15px] border-l border-line-strong pl-3" transition:fold>
      {#each rounds as round, i (i)}
        {#if round.reasoning}<Thinking text={round.reasoning} live={live && i === rounds.length - 1 && !round.content && !round.tools.length} />{/if}
        {#if round.content}<div class="my-1.5 text-[13.5px] text-muted"><Markdown text={round.content} /></div>{/if}
        {#if round.tools.length}
          <div class="my-1">
            <!-- (A step waiting for approval is asked about above the message box.) -->
            {#each round.tools.filter((t) => t.status !== 'awaiting_approval') as step (step.id)}<ToolCard {step} expanded={steps.length === 1} />{/each}
          </div>
        {/if}
      {/each}
    </div>
  {/if}
</div>
