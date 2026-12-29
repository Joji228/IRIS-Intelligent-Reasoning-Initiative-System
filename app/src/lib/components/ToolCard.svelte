<script lang="ts">
  import {
    Ban,
    Check,
    ChevronRight,
    CircleSlash,
    Clock,
    FilePen,
    FileText,
    FolderOpen,
    Globe,
    LoaderCircle,
    Search,
    ShieldAlert,
    ShieldCheck,
    ListChecks,
    Redo2,
    Undo2,
    Send,
    SquareTerminal,
    UserMinus,
    UserPlus,
    Users,
    Wrench,
    X,
  } from '@lucide/svelte';
  import { fold } from '../motion';
  import { app } from '../app.svelte';
  import { untrack } from 'svelte';
  import DiffText from './DiffText.svelte';
  import { noteOf, stepTitle } from '../steps';
  import type { ToolStep } from '../types';

  let {
    step,
    expanded = false,
  }: {
    step: ToolStep;
    /** Starts unfolded (the only step: one click should show it all). */
    expanded?: boolean;
  } = $props();
  let open = $state(untrack(() => expanded));

  const icons: Record<string, typeof Search> = {
    web_search: Search,
    web_fetch: Globe,
    get_time: Clock,
    list_files: FolderOpen,
    read_file: FileText,
    write_file: FilePen,
    edit_file: FilePen,
    search_files: Search,
    check_command: SquareTerminal,
    run_command: SquareTerminal,
    list_agents: Users,
    create_agent: UserPlus,
    delegate_task: Send,
    check_task: ListChecks,
    dismiss_agent: UserMinus,
  };
  const Icon = $derived(icons[step.name] ?? Wrench);

  const args = $derived.by(() => {
    try {
      return JSON.parse(step.arguments || '{}') as Record<string, unknown>;
    } catch {
      return {};
    }
  });
  // Matches the engine's tools::shorten; while the step's reply still runs, this is all there is.
  const shortened = $derived(step.status !== 'running' && [(step.output ?? '').slice(0, 2000), step.arguments].some((t) => / characters in the middle not shown …\]/.test(t)));
  const command = $derived(typeof args.command === 'string' ? args.command : '');
  const duration = $derived(
    step.finished_at && step.started_at ? `${((step.finished_at - step.started_at) / 1000).toFixed(1)}s` : '',
  );
  const prettyArgs = $derived(
    Object.keys(args).length ? JSON.stringify(args, null, 2) : '',
  );
</script>

<div>
  <div class="flex items-center gap-1">
  <button class="-ml-2 flex min-w-0 max-w-[calc(100%+0.5rem)] items-center gap-2 rounded-lg px-2 py-1 text-left text-[13px] transition hover:bg-hover" onclick={() => (open = !open)} aria-expanded={open}>
    {#if step.status === 'running'}
      <LoaderCircle size={14} class="shrink-0 animate-spin text-accent-hi" />
    {:else if step.status === 'error'}
      <X size={14} class="shrink-0 text-danger" />
    {:else if step.status === 'denied'}
      <Ban size={14} class="shrink-0 text-warn" />
    {:else if step.status === 'cancelled'}
      <CircleSlash size={14} class="shrink-0 text-faint" />
    {:else}
      <Icon size={14} class="shrink-0 text-faint" />
    {/if}
    <span class="truncate {noteOf(step) ? 'shrink-0' : 'min-w-0'} {step.status === 'running' ? 'text-text' : 'text-muted'}">
      {#if step.status === 'running'}<span class="shimmer font-medium">{stepTitle(step)}</span>{:else}{stepTitle(step)}{/if}
    </span>
    {#if step.undone}<span class="shrink-0 text-[12px] text-faint">· undone</span>{/if}
    {#if noteOf(step)}<span class="min-w-0 truncate text-[12.5px] text-faint">{noteOf(step)}</span>{/if}
    {#if duration}<span class="shrink-0 text-[11.5px] text-faint tabular-nums">{duration}</span>{/if}
    <ChevronRight size={14} class="shrink-0 text-faint transition-transform {open ? 'rotate-90' : ''}" />
  </button>
    {#if step.change_id && !app.isRunning(app.thread?.id)}
      {@const id = step.change_id}
      <button class="flex shrink-0 items-center gap-1 rounded-lg px-2 py-1 text-[12px] text-faint transition hover:bg-hover hover:text-text" disabled={app.undoing === id} onclick={() => app.undo(id, step.undone)}>
        {#if step.undone}<Redo2 size={13} /> Put back{:else}<Undo2 size={13} /> Undo{/if}{app.undoAnyway === id ? ' anyway' : ''}
      </button>
    {/if}
  </div>
  {#if open}
    <div class="mt-1 mb-2.5 space-y-2" transition:fold>
      {#if step.auto_approved}
        <div class="flex items-center gap-1.5 text-[12px] text-accent-hi">
          <ShieldCheck size={13} /> Auto-approved by the safety check: {step.auto_approved}
        </div>
      {/if}
      {#if prettyArgs}
        <div>
          <div class="mb-1 text-[11.5px] text-faint">{command ? 'Command' : 'Input'}</div>
          <pre class="selectable max-h-40 overflow-auto rounded-lg bg-code px-2.5 py-2 font-mono text-[12px] whitespace-pre-wrap text-muted">{command || prettyArgs}</pre>
        </div>
      {/if}
      {#if step.output}
        <div>
          <div class="mb-1 text-[11.5px] text-faint">Result</div>
          <pre class="selectable max-h-64 overflow-auto rounded-lg bg-code px-2.5 py-2 font-mono text-[12px] whitespace-pre-wrap text-muted">{step.output}</pre>
        </div>
      {/if}
      {#if shortened}<button class="text-[12px] text-accent-hi hover:underline" onclick={() => app.loadWhole(step.id)}>Show all of it</button>{/if}
    </div>
  {/if}
</div>
