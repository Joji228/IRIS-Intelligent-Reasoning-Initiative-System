<script lang="ts">
  // The main screen's few lines: who waits for the user, who is at work, and what came in since
  // they last looked. Nothing going on: nothing here.
  import { ChevronRight } from '@lucide/svelte';
  import { app } from '../app.svelte';
  import { fold } from '../motion';
  import { plain } from '../text';
  import { listTime } from '../time';
  import type { Agent } from '../types';
  import AgentAvatar from './AgentAvatar.svelte';

  type Line = { agent: Agent; tone: 'warn' | 'busy' | 'new'; text: string; at: number };

  const lines = $derived.by(() => {
    const rank = { warn: 0, new: 1, busy: 2 };
    const out: Line[] = [];
    for (const agent of app.orderedAgents) {
      const p = app.previews[agent.id];
      if (app.isWaiting(agent.id)) out.push({ agent, tone: 'warn', text: 'Needs your OK', at: 0 });
      else if (app.isWorking(agent.id)) out.push({ agent, tone: 'busy', text: app.statusLine(agent.id), at: 0 });
      else if (app.unread[agent.id] && p?.role === 'assistant') {
        const text = plain(p.text) || 'Sent something to look at';
        out.push({ agent, tone: p.question ? 'warn' : 'new', text: p.question ? `Asks: ${text}` : text, at: p.created_at });
      }
    }
    return out.sort((a, b) => rank[a.tone] - rank[b.tone] || b.at - a.at);
  });
</script>

{#if lines.length}
  <div class="mt-6 flex flex-col" aria-label="What's new">
    {#each lines as l (l.agent.id)}
      <div transition:fold>
        <button class="group flex w-full items-center gap-3 rounded-xl px-3 py-2 text-left transition hover:bg-hover/60" onclick={() => app.openAgent(l.agent.id)}>
          <AgentAvatar agent={l.agent} size={26} working={l.tone === 'busy'} waiting={app.isWaiting(l.agent.id)} activity={app.activityOf(l.agent.id)} still />
          <span class="w-28 shrink-0 truncate text-[13.5px] font-medium">{l.agent.name}</span>
          <span class="min-w-0 flex-1 truncate text-[13px] {l.tone === 'warn' ? 'font-medium text-warn' : l.tone === 'busy' ? 'shimmer' : 'text-muted'}">{l.text}</span>
          {#if l.at}<span class="shrink-0 text-[11.5px] text-faint">{listTime(l.at)}</span>{/if}
          <ChevronRight size={14} class="shrink-0 text-faint opacity-0 transition group-hover:opacity-100" />
        </button>
      </div>
    {/each}
  </div>
{/if}
