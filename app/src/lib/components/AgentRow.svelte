<script lang="ts">
  // One agent in the chat list: who, what it's doing or the last thing said, and when.
  import { app } from '../app.svelte';
  import { listTime } from '../time';
  import type { Agent } from '../types';
  import AgentAvatar from './AgentAvatar.svelte';

  let { agent, active = false, large = false }: { agent: Agent; active?: boolean; large?: boolean } = $props();

  const working = $derived(app.isWorking(agent.id));
  const waiting = $derived(app.isWaiting(agent.id));
  const unread = $derived(app.unread[agent.id]);
  const preview = $derived(app.previews[agent.id]);

  const line = $derived.by((): { text: string; tone: 'busy' | 'warn' | 'plain' | 'me' } => {
    if (waiting) return { text: 'Waiting for your approval', tone: 'warn' };
    if (working) return { text: app.statusLine(agent.id), tone: 'busy' };
    if (!preview) return { text: agent.description || 'No messages yet', tone: 'plain' };
    // Notes the engine posted as "user" messages read as who sent them, not "You:".
    let raw = preview.text;
    let mine = preview.role === 'user';
    const task = raw.match(/^\[Task from ([^\]—]+?)\s*(?:—[^\]]*)?\]\s*/);
    const routine = raw.match(/^\[Routine:\s*([^\]]+)\]\s*/);
    if (task) {
      raw = `${task[1].trim()}: ${raw.slice(task[0].length)}`;
      mine = false;
    } else if (routine) {
      raw = `Routine “${routine[1].trim()}”`;
      mine = false;
    } else if (/^\[I\.R\.I\.S\. [a-z]+\]/.test(raw)) {
      raw = raw.replace(/^\[I\.R\.I\.S\. [a-z]+\]\s*/, '');
      mine = false;
    }
    const text = raw
      .replace(/^\[(Deep research|Voice call)\]\s*/, '')
      .replace(/[#*_`>|]+/g, '')
      .replace(/\s+/g, ' ')
      .trim();
    return { text, tone: mine ? 'me' : 'plain' };
  });
</script>

<span class="flex w-full items-center gap-3 rounded-xl text-left {large ? 'px-3 py-2.5' : 'px-2.5 py-2'} {active ? 'bg-hover' : 'transition hover:bg-hover/60'}">
  <AgentAvatar
    {agent}
    size={large ? 42 : 34}
    {working}
    {waiting}
    mood={app.moods[agent.id]}
    activity={app.activityOf(agent.id)}
    {unread}
    sleepy={app.sleepy}
  />
  <span class="min-w-0 flex-1">
    <span class="flex items-baseline gap-2">
      <span class="truncate {large ? 'text-[15px]' : 'text-[13.5px]'} {unread ? 'font-semibold' : 'font-medium'}">{agent.name}</span>
      <span class="ml-auto shrink-0 text-[11px] {unread ? 'font-medium text-accent-hi' : 'text-faint'}">{preview ? listTime(preview.created_at) : ''}</span>
    </span>
    <span class="flex items-center gap-2 {large ? 'mt-0.5 text-[13px]' : 'text-[12px]'}">
      <span
        class="min-w-0 flex-1 truncate {line.tone === 'busy' ? 'shimmer font-medium' : line.tone === 'warn' ? 'font-medium text-warn' : unread ? 'text-text' : 'text-faint'}"
        >{line.tone === 'me' ? 'You: ' : ''}{line.text}</span
      >
      {#if unread}<span class="size-2 shrink-0 rounded-full bg-accent"></span>{/if}
    </span>
  </span>
</span>
