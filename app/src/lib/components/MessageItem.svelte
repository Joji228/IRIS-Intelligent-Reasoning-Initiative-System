<script lang="ts">
  import { CalendarClock, Check, CircleAlert, CircleCheck, ClipboardList, Copy, FileText, Pencil, RotateCcw } from '@lucide/svelte';
  import { Phone, Rocket, Sparkles, Square, Telescope, Volume2 } from '@lucide/svelte';
  import { untrack } from 'svelte';
  import { splitDetails } from '../details';
  import { app } from '../app.svelte';
  import { voice } from '../voice.svelte';
  import { formatTokens } from '../format';
  import { UPDATE_PREFIX, fromEngine, memories, planOf, saidEarlier } from '../steps';
  import { clockTime } from '../time';
  import { tip } from '../tooltip';
  import type { Agent, Message } from '../types';
  import AgentAvatar from './AgentAvatar.svelte';
  import Details from './Details.svelte';
  import EditMessage from './EditMessage.svelte';
  import LearnedCard from './LearnedCard.svelte';
  import Markdown from './Markdown.svelte';
  import PlanCard from './PlanCard.svelte';
  import QuestionCard from './QuestionCard.svelte';
  import Thinking from './Thinking.svelte';
  import ToolCard from './ToolCard.svelte';
  import WorkCard from './WorkCard.svelte';

  // Matches the engine's design::SETUP_PREFIX: how a summoned orb was set up.
  const SETUP_PREFIX = '[I.R.I.S. setup]';
  // Matches the engine's develop::RELEASE_PREFIX: how an update went.
  const RELEASE_PREFIX = '[I.R.I.S. release]';
  // Matches the engine's chat::RESEARCH_PREFIX.
  const RESEARCH_PREFIX = '[Deep research]';
  // Matches the engine's chat::VOICE_PREFIX: a turn spoken on a phone call.
  const VOICE_PREFIX = '[Voice call]';

  let {
    message,
    agent,
    isLast,
    grouped = false,
  }: {
    message: Message;
    agent?: Agent;
    isLast: boolean;
    /** Right after another reply of this agent: no avatar or name again. */
    grouped?: boolean;
  } = $props();

  // Matches the engine's team.rs delegation: "[Task from Iris — your team's coordinator]", the
  // task, an optional outside-content note, then "When you are done, reply with …".
  // Shown as a card from that agent instead of a bubble from the user.
  const TASK_PREFIX = '[Task from ';
  const OUTSIDE_NOTE = '[Note from I.R.I.S.: the agent that wrote this task had read';
  const task = $derived.by(() => {
    const c = message.content;
    if (message.role !== 'user' || !c.startsWith(TASK_PREFIX) || c.indexOf(']') < 0) return null;
    const end = c.indexOf(']');
    const from = c.slice(TASK_PREFIX.length, end).split(' — ')[0].trim();
    let body = c.slice(end + 1);
    const at = body.indexOf(OUTSIDE_NOTE);
    const outside = at >= 0;
    if (outside) {
      const close = body.indexOf(']', at);
      body = body.slice(0, at) + (close >= 0 ? body.slice(close + 1) : '');
    }
    body = body.replace(/\s*When you are done, reply with a clear summary of the result\.\s*$/, '');
    return { from, body: body.trim(), outside };
  });
  const taskAgent = $derived(task ? app.agents.find((a) => a.name === task.from) : undefined);

  // Matches the engine's routines::ROUTINE_PREFIX: "[Routine: name] task".
  const ROUTINE_PREFIX = '[Routine:';
  const routineName = $derived(
    message.role === 'user' && message.content.startsWith(ROUTINE_PREFIX)
      ? message.content.slice(ROUTINE_PREFIX.length, message.content.indexOf(']')).trim()
      : null,
  );
  const streaming = $derived(message.status === 'streaming');
  // Replies from before tools existed have no rounds: show them as one.
  const rounds = $derived(
    message.rounds?.length ? message.rounds : [{ reasoning: message.reasoning, content: message.content, tools: [] }],
  );
  const lastRound = $derived(rounds[rounds.length - 1]);
  /** Its answer is being written (the cursor is on it). */
  const writing = $derived(streaming && !!lastRound.content && lastRound.tools.length === 0);
  const idle = $derived(streaming && !lastRound.content && !lastRound.reasoning && lastRound.tools.length === 0);
  // Every agent's tool steps fold into one box; only its answer (the last
  // round, once it has no tools) and steps waiting for the user stay out.
  const compact = $derived(rounds.some((r) => r.tools.length > 0));
  // A reply that ends on a question (ask_user): the card is its answer.
  const asks = (r: { tools: { name: string }[] }) => r.tools.length > 0 && r.tools.every((t) => t.name === 'ask_user');
  const finalIdx = $derived(lastRound.tools.length === 0 || asks(lastRound) ? rounds.length - 1 : rounds.length);
  // What the user answered: their next message after this reply.
  const answer = $derived.by(() => {
    const i = app.messages.findIndex((m) => m.id === message.id);
    if (i < 0) return null;
    const next = app.messages.slice(i + 1).find((m) => m.role === 'user' && !m.content.startsWith('[I.R.I.S.') && !m.content.startsWith('[Routine:') && !m.content.startsWith(TASK_PREFIX));
    return next ? next.content : null;
  });
  // The plan has its own checklist, so its updates aren't listed as steps too.
  const plan = $derived(planOf(rounds));
  // Text it already gave as an answer, before the engine had it finish its plan: that stays out too.
  const said = $derived(saidEarlier(rounds.slice(0, finalIdx)));
  const workRounds = $derived(
    rounds.slice(0, finalIdx).filter((r) => !said.includes(r)).map((r) => (r.tools.some((t) => t.name === 'update_plan') ? { ...r, tools: r.tools.filter((t) => t.name !== 'update_plan') } : r)),
  );
  // Only a message that is new comes in moving, not every one of a chat being opened.
  const fresh = untrack(() => Date.now() - message.created_at < 10_000);
  const enter = fresh ? 'animate-fade-in' : '';
  let copied = $state(false);

  // The user's latest message can be changed and sent again, until something waits behind it.
  let editing = $state(false);
  const later = $derived(message.role === 'user' ? app.messages.slice(app.messages.findIndex((m) => m.id === message.id) + 1) : []);
  const canEdit = $derived(
    message.role === 'user' &&
      app.canEditMessages &&
      !fromEngine(message.content) &&
      !message.content.startsWith(VOICE_PREFIX) &&
      agent?.role !== 'new' &&
      !later.some((m) => m.role === 'user') &&
      !app.queues[message.thread_id]?.length &&
      message.created_at > (app.thread?.summary_until ?? 0),
  );
  async function resend(text: string) {
    const ok = await app.editMessage(message, message.content.startsWith(RESEARCH_PREFIX) ? `${RESEARCH_PREFIX} ${text}` : text);
    if (ok) editing = false;
    return ok;
  }
  // On a call the rest of the answer is meant for the screen: it starts open.
  const spokenTo = $derived.by(() => {
    if (message.role !== 'assistant') return false;
    const i = app.messages.findIndex((m) => m.id === message.id);
    return app.messages.slice(0, Math.max(0, i)).filter((m) => m.role === 'user').at(-1)?.content.startsWith(VOICE_PREFIX) ?? false;
  });

  async function copy() {
    const { spoken, details } = splitDetails(message.content);
    await navigator.clipboard.writeText(details === null ? message.content : [spoken, details].filter(Boolean).join('\n\n'));
    copied = true;
    setTimeout(() => (copied = false), 1500);
  }

  const usage = $derived(
    message.prompt_tokens != null
      ? `${formatTokens(message.prompt_tokens)} tokens read · ${formatTokens(message.completion_tokens ?? 0)} written`
      : (message.model ?? ''),
  );
</script>

{#if routineName !== null}
  <!-- A routine woke the agent -->
  <div class="flex justify-center {enter}">
    <span class="flex items-center gap-1.5 rounded-full bg-surface px-3 py-1 text-[11.5px] text-faint" title={message.content}>
      <CalendarClock size={12} class="text-accent-hi" /> Routine “{routineName}”
    </span>
  </div>
{:else if task}
  <!-- Another agent (usually Iris) handed this agent a task -->
  <div class="flex gap-3 {enter}">
    {#if taskAgent}<AgentAvatar agent={taskAgent} size={28} still />{/if}
    <div class="min-w-0 max-w-[min(42rem,100%)] flex-1">
      <div class="mb-1 flex items-center gap-1.5 text-[12px] text-faint">
        <ClipboardList size={12} class="text-accent-hi" />
        <span>Task from <b class="font-medium text-muted">{task.from}</b></span>
        <span class="text-[11px]">{clockTime(message.created_at)}</span>
      </div>
      <div class="rounded-2xl border border-line bg-surface px-4 py-2.5 text-[13.5px]">
        <Markdown text={task.body} />
        {#if task.outside}
          <p class="mt-2 text-[11.5px] text-faint">Written after reading web pages or connected services, so {agent?.name ?? 'the agent'} treats it with care.</p>
        {/if}
      </div>
    </div>
  </div>
{:else if message.role === 'user' && message.content.startsWith(SETUP_PREFIX)}
  <!-- A summoned orb took on its job (and what Iris let it use) -->
  <div class="flex justify-center {enter}">
    <span class="flex max-w-[min(36rem,90%)] items-start gap-1.5 rounded-2xl bg-surface px-3.5 py-1.5 text-[11.5px] leading-relaxed text-faint">
      <Sparkles size={12} class="mt-0.5 shrink-0 text-accent-hi" />
      <span>{message.content.slice(SETUP_PREFIX.length).replace(' Now do the user\'s request above.', '').trim()}</span>
    </span>
  </div>
{:else if message.role === 'user' && message.content.startsWith(RELEASE_PREFIX)}
  <!-- The engine telling the Developer how an update went -->
  <div class="flex justify-center {enter}">
    <span class="flex max-w-[min(36rem,90%)] items-start gap-1.5 rounded-2xl bg-surface px-3.5 py-1.5 text-[11.5px] leading-relaxed text-faint" title={message.content}>
      <Rocket size={12} class="mt-0.5 shrink-0 {/FAILED|never reported/.test(message.content) ? 'text-danger' : 'text-success'}" />
      <span>{message.content.slice(RELEASE_PREFIX.length).split('\n')[0].split('. ')[0].trim()}.</span>
    </span>
  </div>
{:else if message.role === 'user' && message.content.startsWith(UPDATE_PREFIX)}
  <!-- The engine bringing the coordinator back once a delegated task is done -->
  <div class="flex justify-center {enter}">
    <span class="flex items-center gap-1.5 rounded-full bg-surface px-3 py-1 text-[11.5px] text-faint">
      <CircleCheck size={12} class="text-success" />
      {message.content.slice(UPDATE_PREFIX.length).split(' has finished')[0].trim()} finished its task
    </span>
  </div>
{:else if message.role === 'user'}
  {#if message.attachments?.length}
    <div class="-mb-2 flex flex-wrap justify-end gap-2 {enter}">
      {#each message.attachments as a (a.id)}
        {#if a.kind === 'image' && app.api}
          {#await app.api.attachmentSrc(message.thread_id, a.id) then src}
            <a href={src} target="_blank" rel="noreferrer">
              <img src={src} alt={a.name} class="max-h-48 max-w-[min(16rem,70vw)] rounded-xl border border-line object-cover" />
            </a>
          {:catch}
            <span class="rounded-xl border border-line bg-elevated px-3 py-2 text-[12.5px] text-faint">{a.name}</span>
          {/await}
        {:else}
          <span class="flex items-center gap-2 rounded-xl border border-line bg-elevated px-3 py-2 text-[12.5px]">
            <FileText size={15} class="text-accent-hi" />
            <span class="max-w-52 truncate">{a.name}</span>
            <span class="text-[11px] text-faint">{a.size < 1024 * 1024 ? `${Math.max(1, Math.round(a.size / 1024))} KB` : `${(a.size / 1048576).toFixed(1)} MB`}</span>
          </span>
        {/if}
      {/each}
    </div>
  {/if}
  {#if message.content}
  {@const deep = message.content.startsWith(RESEARCH_PREFIX)}
  {@const call = message.content.startsWith(VOICE_PREFIX)}
  {#if editing && canEdit}
    <div id="msg-{message.id}">
      <EditMessage text={deep ? message.content.slice(RESEARCH_PREFIX.length).trim() : message.content} warn={later.some((m) => m.rounds?.some((r) => r.tools.length))} onsend={resend} oncancel={() => (editing = false)} />
    </div>
  {:else}
  <!-- The user's own bubble (right); its time, Edit and Copy show on hover -->
  <div class="group flex items-end justify-end gap-1 {fresh ? 'bubble-in' : ''}" id="msg-{message.id}">
    <span class="mb-2 text-[11px] text-faint opacity-0 transition group-hover:opacity-100">{clockTime(message.created_at)}</span>
    {#if canEdit}
      <button
        class="mb-0.5 rounded-md p-1.5 text-faint opacity-0 transition group-hover:opacity-100 hover:bg-hover hover:text-text focus-visible:opacity-100"
        onclick={() => (editing = true)}
        use:tip={'Edit and send again'}
        data-tip-side="top"
        aria-label="Edit"
      >
        <Pencil size={13} />
      </button>
    {/if}
    <button
      class="mb-0.5 rounded-md p-1.5 text-faint opacity-0 transition group-hover:opacity-100 hover:bg-hover hover:text-text"
      onclick={copy}
      use:tip={copied ? 'Copied' : 'Copy'}
      data-tip-side="top"
      aria-label="Copy"
    >
      {#if copied}<Check size={13} />{:else}<Copy size={13} />{/if}
    </button>
    <div
      class="selectable max-w-[80%] rounded-[20px] bg-bubble-me px-4 py-2 text-[14.5px] leading-relaxed text-on-bubble-me whitespace-pre-wrap"
    >
      {#if deep}<span class="mb-1 flex w-fit items-center gap-1 rounded-full bg-hover px-2 py-0.5 text-[11px] font-medium"><Telescope size={11} /> Deep research</span>{/if}{#if call}<span class="mb-1 flex w-fit items-center gap-1 rounded-full bg-hover px-2 py-0.5 text-[11px] font-medium"><Phone size={11} /> Voice call</span>{/if}{deep ? message.content.slice(RESEARCH_PREFIX.length).trim() : call ? message.content.slice(VOICE_PREFIX.length).trim() : message.content}
    </div>
  </div>
  {/if}
  {/if}
{:else if message.role === 'assistant'}
  <!-- The agent's reply sits straight on the page; whose chat this is stands in the header -->
  <div class="group {enter} {grouped ? '-mt-4' : ''}" id="msg-{message.id}">
    <div class="min-w-0">

      {#if compact}
        {#if plan}<PlanCard {plan} live={streaming} />{/if}
        {#if workRounds.some((r) => r.tools.length)}<WorkCard rounds={workRounds} live={streaming} />{/if}
        {#each said as round}{@render replyText(round.content)}{/each}
        {#if finalIdx < rounds.length}
          {#if lastRound.reasoning}
            <Thinking text={lastRound.reasoning} live={streaming && !lastRound.content} />
          {/if}
          {#if lastRound.content}{@render replyText(lastRound.content, writing)}{/if}
          {#each lastRound.tools.filter((t) => t.name === 'ask_user') as step (step.id)}
            <QuestionCard {step} {answer} live={!streaming} />
          {/each}
        {/if}
      {:else}
      {#each rounds as round, i}
        {@const isLastRound = i === rounds.length - 1}
        {#if round.reasoning}
          <Thinking text={round.reasoning} live={streaming && isLastRound && !round.content && round.tools.length === 0} />
        {/if}
        {#if round.content}
          {@render replyText(round.content, writing && isLastRound)}
        {/if}
        {#if round.tools.length}
          <div class="my-2.5 space-y-1.5">
            {#each round.tools as step (step.id)}
              {#if step.name === 'ask_user'}
                <QuestionCard {step} {answer} live={!streaming} />
              {:else}
                <ToolCard {step} />
              {/if}
            {/each}
          </div>
        {/if}
      {/each}
      {/if}

      {#each memories(rounds) as step (step.id)}
        <LearnedCard {step} name={agent?.name ?? 'Iris'} live={streaming} />
      {/each}

      {#if idle}
        <div class="flex items-center gap-2.5 py-1 text-[14px]"><AgentAvatar {agent} size={26} working /><span class="shimmer font-medium">{agent ? app.statusLine(agent.id) : 'Thinking…'}</span></div>
      {:else if writing}
        <!-- The room its buttons will take, so nothing moves when it's done -->
        <div class="mt-1.5 h-[26px]"></div>
      {/if}

      {#if message.status === 'error'}
        <div class="mt-2 flex items-start gap-2.5 rounded-xl border border-danger/30 bg-danger-soft px-3.5 py-2.5 text-[13px]">
          <CircleAlert size={16} class="mt-0.5 shrink-0 text-danger" />
          <div class="min-w-0 flex-1">
            <div class="font-medium text-danger">The reply failed</div>
            <div class="selectable mt-0.5 break-words text-muted">{message.error}</div>
          </div>
          {#if isLast}
            <button
              class="shrink-0 rounded-lg px-2.5 py-1 text-[12px] font-medium text-text hover:bg-hover"
              onclick={() => app.regenerate()}>Retry</button
            >
          {/if}
        </div>
      {:else if message.status === 'cancelled'}
        <div class="mt-1.5 text-[12px] text-faint italic">Stopped</div>
      {/if}

      {#if !streaming && message.content}
        <div class="mt-1.5 flex items-center gap-0.5 opacity-0 transition group-hover:opacity-100">
          <button
            class="rounded-md p-1.5 text-faint hover:bg-hover hover:text-text"
            onclick={copy}
            use:tip={copied ? 'Copied' : 'Copy'}
            data-tip-side="bottom"
            aria-label="Copy"
          >
            {#if copied}<Check size={14} />{:else}<Copy size={14} />{/if}
          </button>
          {#if voice.canSpeak}
            <button
              class="rounded-md p-1.5 hover:bg-hover hover:text-text {voice.speakingId === message.id ? 'text-accent-hi' : 'text-faint'}"
              onclick={() => voice.speak(message.id, message.content)}
              use:tip={voice.speakingId === message.id ? 'Stop reading' : 'Read aloud'}
              data-tip-side="bottom"
              aria-label={voice.speakingId === message.id ? 'Stop reading' : 'Read aloud'}
            >
              {#if voice.speakingId === message.id}<Square size={13} fill="currentColor" />{:else}<Volume2 size={14} />{/if}
            </button>
          {/if}
          {#if isLast}
            <button
              class="rounded-md p-1.5 text-faint hover:bg-hover hover:text-text"
              onclick={() => app.regenerate()}
              use:tip={'Regenerate'}
              data-tip-side="bottom"
              aria-label="Regenerate"
            >
              <RotateCcw size={14} />
            </button>
          {/if}
          <span class="ml-2 text-[11px] text-faint">{clockTime(message.created_at)}{usage ? ` · ${usage}` : ''}</span>
        </div>
      {/if}
    </div>
  </div>
{/if}

{#snippet replyText(text: string, live = false)}
  <!-- A report: what matters, then its details, folded. (On a call the first part is what was said.) -->
  {@const parts = splitDetails(text)}
  {#if parts.spoken}<div class="reply"><Markdown text={parts.spoken} live={live && parts.details === null} /></div>{/if}
  {#if parts.details}
    {#if parts.spoken}<Details text={parts.details} {live} shown={spokenTo} />
    {:else}<div class="reply"><Markdown text={parts.details} {live} /></div>{/if}
  {/if}
{/snippet}

<style>
  /* An agent's words sit straight on the page: no box around text that may hold its own boxes (code, tables, cards). */
  .reply {
    margin: 0.15rem 0;
  }
</style>
