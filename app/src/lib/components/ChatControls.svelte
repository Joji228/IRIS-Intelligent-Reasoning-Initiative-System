<script lang="ts">
  // The chat's one settings button: how hard the agent thinks, how much it may run without
  // asking, and how full the chat is. The ring on it fills as the chat gets longer.
  // Thinking and model change the app-wide default (the same as Settings → Models), unless
  // this agent has its own (set in its editor): then only that one.
  import { Archive } from '@lucide/svelte';
  import { glide, pop } from '../motion';
  import { app, type AutoMode } from '../app.svelte';
  import { formatTokens, knownContextWindow, modelName, modelVersion } from '../format';
  import { tip } from '../tooltip';
  import { reasoningLabel, type Agent } from '../types';
  import EffortSlider from './EffortSlider.svelte';
  import Select from './Select.svelte';
  import UsageBar from './UsageBar.svelte';

  let { agent, used }: { agent: Agent; /** Tokens of context in use. */ used: number } = $props();

  let open = $state(false);
  let root = $state<HTMLDivElement>();

  // ---- thinking and model
  const ownModel = $derived(!!(agent.provider && agent.model));
  const ownReasoning = $derived(!!agent.reasoning_effort);
  const current = $derived(ownModel ? { provider: agent.provider, model: agent.model } : app.defaultModel);
  const effort = $derived(ownReasoning ? agent.reasoning_effort : app.reasoningDefault);
  // Every provider's models as "provider model", plus the one in use if its list lacks it.
  const key = (provider: string, model: string) => `${provider}\n${model}`;
  const models = $derived.by(() => {
    const list = app.chatProviders.flatMap((p) => (app.modelOptions[p.id] ?? []).map((m) => ({ value: key(p.id, m), label: modelName(m) })));
    if (current?.model && !list.some((o) => o.value === key(current.provider, current.model))) list.unshift({ value: key(current.provider, current.model), label: modelName(current.model) });
    return list;
  });
  $effect(() => {
    if (open && app.providers.length && Object.keys(app.modelOptions).length === 0) void app.loadModelOptions();
  });
  function pickModel(value: string) {
    const [provider, model] = value.split('\n');
    if (ownModel) void app.setAgentModel(agent.id, provider, model);
    else void app.setDefaultModel(provider, model);
  }
  function pickEffort(level: string) {
    if (ownReasoning) void app.setAgentReasoning(agent.id, level);
    else void app.setReasoningDefault(level);
  }

  // ---- running without asking: the stronger of the agent's own mode and its creator's applies
  const modes: { id: AutoMode; short: string; label: string; hint: string }[] = [
    { id: 'off', short: 'Ask', label: 'Asks first', hint: 'Every command waits for your approval.' },
    { id: 'careful', short: 'Auto', label: 'Auto', hint: "Ordinary work runs by itself. It asks only for what can't be undone, your secrets, security, money, or anything off-task." },
    { id: 'full', short: 'Full auto', label: 'Full auto', hint: 'Runs without interruptions. Only dangerous things ask you: wiping data, shutting down, security, secrets, money.' },
  ];
  const rank = (m: AutoMode) => modes.findIndex((x) => x.id === m);
  const own = $derived(app.autoModeOf(agent));
  const creator = $derived(agent.created_by ? app.agent(agent.created_by) : undefined);
  const inherited = $derived(creator ? app.autoModeOf(creator) : 'off');
  const effective = $derived(modes[Math.max(rank(own), rank(inherited))]);

  // ---- how full the chat is: up to where the engine compacts it by itself, not the whole
  // window (on a 1M model the ring would sit near empty right up to that moment)
  const total = $derived(ownModel ? knownContextWindow(agent.model) : (app.defaultModel?.context_window ?? null));
  const compactAt = $derived(app.compactAtFor(agent, total));
  const pct = $derived(Math.min(100, (used / compactAt) * 100));
  const C = 2 * Math.PI * 7;
  const stroke = $derived(pct >= 90 ? 'var(--c-danger)' : pct >= 70 ? 'var(--c-warn)' : 'var(--c-muted)');

  function toggle() {
    open = !open;
    if (open) void app.refreshLimits();
  }
</script>

<svelte:window
  onpointerdown={(e) => {
    // (The model list opens outside this panel, on the page itself.)
    const t = e.target as HTMLElement;
    if (open && root && !root.contains(t) && !t.closest('[role="listbox"]')) open = false;
  }}
  onkeydown={(e) => e.key === 'Escape' && (open = false)}
/>

<div class="relative" bind:this={root}>
  <button
    class="flex h-9 items-center gap-2 rounded-full pr-3 pl-2 max-sm:px-2 text-[12.5px] whitespace-nowrap transition hover:bg-hover hover:text-text {open ? 'bg-hover text-text' : 'text-muted'}"
    onclick={toggle}
    disabled={app.conn !== 'online'}
    use:tip={open ? '' : `Thinking: ${reasoningLabel(effort)} · Commands: ${effective.label} · chat ${Math.round(pct)}% full`}
    data-tip-side="bottom"
    aria-label="Chat settings"
    aria-expanded={open}
  >
    <svg viewBox="0 0 20 20" class="size-[18px] -rotate-90" aria-hidden="true">
      <circle cx="10" cy="10" r="7" fill="none" stroke="var(--c-line-strong)" stroke-width="2.4" />
      <circle
        cx="10"
        cy="10"
        r="7"
        fill="none"
        {stroke}
        stroke-width="2.4"
        stroke-linecap="round"
        stroke-dasharray={C}
        stroke-dashoffset={C * (1 - Math.max(pct, used > 0 ? 2 : 0) / 100)}
        class="transition-[stroke-dashoffset] duration-500"
      />
    </svg>
    <span class="max-sm:hidden">{effort ? reasoningLabel(effort) : 'Auto thinking'}<span class="mx-1.5 text-faint">·</span>{effective.label}</span>
  </button>

  {#if open}
    <div
      class="absolute top-full right-0 z-30 mt-2 w-[21rem] space-y-5 rounded-2xl border border-line-strong bg-elevated p-4 shadow-[var(--shadow-pop)] max-sm:fixed max-sm:top-14 max-sm:right-3 max-sm:left-3 max-sm:w-auto"
      transition:pop={{ from: 'top right' }}
      role="dialog"
      aria-label="Chat settings"
    >
      <section>
        <h3 class="mb-2 flex justify-between text-[12.5px] font-medium">Thinking <span class="font-normal text-faint">{ownReasoning ? `${agent.name} only` : 'all agents'}</span></h3>
        <!-- An agent with its own level: the pill goes back to the default; otherwise it's the model's Auto -->
        <EffortSlider
          value={effort}
          model={current?.model}
          onchange={pickEffort}
          autoLabel={ownReasoning ? 'Default' : 'Auto'}
          autoHint={ownReasoning ? `Like all agents (${reasoningLabel(app.reasoningDefault)})` : 'The model decides'}
          autoLevel={app.reasoningDefault}
        />
        {#if models.length > 1 && current}
          <div class="mt-3">
            <Select class="py-2! text-[13px]" label="Model" value={key(current.provider, current.model)} options={models} onchange={pickModel} />
            {#if ownModel}
              <button class="mt-1.5 text-[12px] text-accent-hi hover:underline" onclick={() => app.setAgentModel(agent.id, '', '')}>
                Use the default ({modelVersion(app.defaultModel?.model ?? '') ?? app.defaultModel?.model ?? 'none'})
              </button>
            {/if}
          </div>
        {/if}
      </section>

      <section>
        <h3 class="mb-2 flex justify-between text-[12.5px] font-medium">
          Running commands <span class="font-normal text-faint">{agent.name}{agent.role === 'main' ? ' and its team' : ''}</span>
        </h3>
        <div class="segmented w-full" use:glide role="radiogroup" aria-label="Running commands">
          {#each modes as m (m.id)}
            <button class="flex-1 {own === m.id ? 'on' : ''}" role="radio" aria-checked={own === m.id} onclick={() => own !== m.id && app.setAgentAuto(agent.id, m.id)}>{m.short}</button>
          {/each}
        </div>
        <p class="mt-2 text-[12px] leading-snug text-faint">
          {modes[rank(own)].hint}
          {#if creator && rank(inherited) > rank(own)}{creator.name}'s setting ({effective.label}) applies here too, since it created this agent.{/if}
        </p>
      </section>

      <section>
        <UsageBar label="Chat length" {used} limit={compactAt} hint={`At ${formatTokens(compactAt)} older messages become a summary.`} />
        {#if app.limits?.daily_tokens}
          <div class="mt-3"><UsageBar label="Daily limit" used={app.limits.used_today} limit={app.limits.daily_tokens} hint="Resets at midnight" /></div>
        {/if}
        {#if app.limits?.weekly_tokens}
          <div class="mt-3"><UsageBar label="Weekly limit" used={app.limits.used_this_week} limit={app.limits.weekly_tokens} hint="Resets on Monday" /></div>
        {/if}
        <button
          class="mt-2 flex items-center gap-1.5 text-[12.5px] text-muted transition hover:text-text disabled:opacity-50"
          disabled={app.isWorking(agent.id)}
          onclick={() => {
            open = false;
            void app.compactChat(agent.id);
          }}><Archive size={13} /> Summarize older messages now</button
        >
      </section>
    </div>
  {/if}
</div>
