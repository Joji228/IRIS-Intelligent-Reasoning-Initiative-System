<script lang="ts">
  // The first start: three short steps, then straight to Home. Only the AI key is needed; the rest
  // has a good answer already. Shown while the engine says the setup isn't done (its setup.rs),
  // and again from Settings → About.
  import { ArrowLeft, ArrowRight, Check, ExternalLink, Eye, EyeOff, LoaderCircle, ShieldCheck, ShieldOff, Zap } from '@lucide/svelte';
  import { openUrl } from '@tauri-apps/plugin-opener';
  import { onMount, tick, untrack } from 'svelte';
  import { app, type AutoMode } from '../app.svelte';
  import { inDesktopApp } from '../connection';
  import { fold, glide } from '../motion';
  import { knownProviders } from '../providers';
  import AgentAvatar from './AgentAvatar.svelte';
  import Select from './Select.svelte';

  // The usual four side by side, every other service in a list behind "Other".
  const usual = ['deepseek', 'openai', 'gemini', 'ollama'].map((id) => knownProviders.find((p) => p.id === id)!);
  const others = knownProviders.filter((p) => !usual.includes(p));

  const again = untrack(() => app.setup.done); // (opened from Settings)
  const iris = $derived(app.mainAgent);
  // (Opened again because no AI is connected: straight to that step.)
  let step = $state(untrack(() => (again && !app.aiConnected ? 1 : 0)));
  let name = $state(untrack(() => app.setup.name));
  let serviceId = $state('deepseek');
  const service = $derived(knownProviders.find((s) => s.id === serviceId)!);
  const inOther = $derived(others.includes(service));
  let key = $state('');
  let showKey = $state(false);
  let checking = $state(false);
  let problem = $state('');
  /** The user wants to enter another key although one works. */
  let replacing = $state(false);
  let auto = $state<AutoMode>('careful');
  let keep = $state<'week' | 'month' | 'year'>('month');
  let finishing = $state(false);
  let panel = $state<HTMLDivElement>();

  const current = $derived(app.providers.find((p) => p.id === app.defaultModel?.provider));
  const connected = $derived(app.aiConnected);
  const empty = $derived(connected && !!app.balance && (!app.balance.available || Number(app.balance.total) <= 0));
  const credit = $derived(app.balance ? `${app.balance.currency === 'USD' ? '$' : ''}${Number(app.balance.total).toFixed(2)}${app.balance.currency === 'USD' ? '' : ` ${app.balance.currency}`}` : '');

  onMount(() => {
    if (again && iris) {
      auto = app.autoModeOf(iris);
      app.api?.backups().then((b) => { if (b.keep !== 'off') keep = b.keep; }, () => {});
    }
    void focusFirst();
  });

  async function focusFirst() {
    await tick();
    // (On a phone the keyboard would cover half the step.)
    if (matchMedia('(pointer: fine)').matches) panel?.querySelector<HTMLElement>('input, [data-first]')?.focus();
  }

  function go(to: number) {
    step = to;
    problem = '';
    void focusFirst();
  }

  function choose(id: string) {
    serviceId = id;
    key = '';
    problem = '';
  }

  async function connect() {
    if (!app.api || checking) return;
    checking = true;
    problem = '';
    try {
      await app.api.setupConnect({ id: service.id, name: service.name, base_url: service.base_url, models: service.models, api_key: key.trim() });
      key = '';
      replacing = false;
      await app.reloadProviders();
      await app.refreshBalance(true);
    } catch (e) {
      problem = e instanceof Error ? e.message : String(e);
    } finally {
      checking = false;
    }
  }

  async function finish(skipped = false) {
    if (!app.api || finishing) return;
    if (again && skipped) {
      app.setupOpen = false; // (closed: nothing it asked is saved)
      return;
    }
    finishing = true;
    try {
      // Skipping keeps what is set now. The second time only what was changed counts, so agents
      // the user has set differently stay as they are.
      const mode = skipped || (again && iris && app.autoModeOf(iris) === auto) ? undefined : auto;
      app.setSetup(await app.api.putSetup({ done: true, name: name.trim(), auto: mode, keep }));
      app.backupsChosen = true; // (skipping takes the usual month, rather than asking right after)
      app.goHome();
      if (iris) app.setMood(iris.id, 'happy', 2600);
    } catch (e) {
      app.error(e);
    } finally {
      finishing = false;
    }
  }

  const modes = [
    { id: 'off', title: 'Ask me first', text: 'Every command waits for your OK.', icon: ShieldOff },
    { id: 'careful', title: 'Auto', text: 'Everyday work just runs. Anything that matters waits for you.', icon: ShieldCheck },
    { id: 'full', title: 'Full auto', text: 'Only the most dangerous commands ask.', icon: Zap },
  ] as const;
  const titles = ['Welcome', 'Connect an AI', 'Your choices'];
</script>

{#snippet out(href: string, text: string)}
  <a {href} target="_blank" rel="noopener" class="inline-flex items-center gap-1 font-medium text-accent-hi hover:underline" onclick={(e) => { if (inDesktopApp) { e.preventDefault(); void openUrl(href); } }}>{text}<ExternalLink size={12} /></a>
{/snippet}

<div class="relative flex min-h-0 flex-1 flex-col overflow-y-auto bg-bg scroll-thin">
  <div class="glow" aria-hidden="true"></div>
  <header class="relative flex h-14 shrink-0 items-center px-4">
    {#if step > 0}
      <button class="btn-ghost" onclick={() => go(step - 1)}><ArrowLeft size={15} /> Back</button>
    {/if}
    <span class="flex-1"></span>
    {#if step > 0 || again}
      <button class="btn-ghost" onclick={() => finish(true)} disabled={finishing}>{again ? 'Close' : 'Skip setup'}</button>
    {/if}
  </header>

  <div class="relative m-auto w-full max-w-[460px] px-5 pb-10" bind:this={panel}>
    {#key step}
      <section class="settings-pane" aria-labelledby="setup-title">
        {#if step === 0}
          <div class="flex flex-col items-center text-center">
            {#if iris}<AgentAvatar agent={iris} size={120} mood={app.moods[iris.id]} />{/if}
            <h1 id="setup-title" class="mt-7 text-[30px] leading-tight font-semibold tracking-tight">Hi, I'm Iris</h1>
            <p class="mt-2.5 max-w-sm text-[15px] leading-relaxed text-muted">
              I live on your computer and get things done for you, alone or with a team of agents you put together. Setting up takes about two minutes.
            </p>
          </div>
          <form class="mt-8" onsubmit={(e) => { e.preventDefault(); go(1); }}>
            <label class="label" for="s-name">What should I call you? <span class="font-normal text-faint">(optional)</span></label>
            <input id="s-name" class="input py-3! text-[15px]" bind:value={name} maxlength="40" autocomplete="given-name" placeholder="Your name" />
            <button class="btn-primary mt-4 w-full py-3! text-[14.5px]!" type="submit">Get started <ArrowRight size={16} /></button>
          </form>
        {:else if step === 1}
          <h1 id="setup-title" class="text-[25px] leading-tight font-semibold tracking-tight">Connect an AI</h1>
          <p class="mt-2 text-[14px] leading-relaxed text-muted">I need an AI to think with.{#if service.keys && (!connected || replacing)}{' '}You pay the service directly for what you use, usually cents a day.{/if}</p>

          {#if connected && !replacing}
            <div class="mt-6 flex items-center gap-3.5 rounded-2xl border border-line-strong bg-surface px-4 py-4 animate-pop-in" role="status">
              <span class="grid size-9 shrink-0 place-items-center rounded-full bg-success/15 text-success"><Check size={18} strokeWidth={2.6} /></span>
              <span class="min-w-0 flex-1">
                <span class="block text-[14.5px] font-medium">{current?.name} is connected</span>
                <span class="block truncate text-[12.5px] text-faint">{app.defaultModel?.model}{credit ? ` · ${credit} credit` : ''}</span>
              </span>
              <button class="btn-ghost shrink-0" onclick={() => { replacing = true; serviceId = knownProviders.some((s) => s.id === current?.id) ? current!.id : 'deepseek'; void focusFirst(); }}>Change</button>
            </div>
            {#if empty}
              <p class="mt-3 text-[13px] leading-relaxed text-warn">
                This account has no credit yet, so I can't answer. A few dollars last a long time.
                {#if service.credit}{@render out(service.credit, 'Add credit')}{/if}
              </p>
            {/if}
            <button class="btn-primary mt-6 w-full py-3! text-[14.5px]!" data-first onclick={() => go(2)}>Continue <ArrowRight size={16} /></button>
          {:else}
            <div class="segmented mt-6 flex! w-full" use:glide role="radiogroup" aria-label="AI service">
              {#each usual as s (s.id)}
                <button role="radio" aria-checked={serviceId === s.id} class="flex-1 px-1! py-1.5! text-[12.5px]! {serviceId === s.id ? 'on' : ''}" onclick={() => choose(s.id)}>{s.name}</button>
              {/each}
              <button role="radio" aria-checked={inOther} class="flex-1 px-1! py-1.5! text-[12.5px]! {inOther ? 'on' : ''}" onclick={() => { if (!inOther) choose('openrouter'); }}>Other</button>
            </div>
            {#if inOther}
              <div class="mt-3" transition:fold>
                <Select label="AI service" value={serviceId} options={others.map((o) => ({ value: o.id, label: o.label ?? o.name }))} onchange={choose} class="py-3!" />
              </div>
            {/if}
            <form class="mt-4" onsubmit={(e) => { e.preventDefault(); void connect(); }}>
              {#if service.keys}
                <ol class="space-y-2.5 text-[13.5px] leading-relaxed text-muted">
                  <li class="flex gap-3"><span class="num">1</span><span>{@render out(service.keys, `Open ${service.name}'s key page`)} and sign in or sign up.</span></li>
                  <li class="flex gap-3"><span class="num">2</span><span>Create a key and copy it.{#if service.credit}{' '}New here? {@render out(service.credit, 'Add credit')}{/if}</span></li>
                  <li class="flex gap-3"><span class="num">3</span><span>Paste it here:</span></li>
                </ol>
                <div class="relative mt-3">
                  <input
                    id="s-key"
                    class="input py-3! pr-11! font-mono text-[13px]"
                    type={showKey ? 'text' : 'password'}
                    bind:value={key}
                    placeholder={service.placeholder}
                    aria-label="{service.name} key"
                    aria-invalid={!!problem}
                    autocomplete="off"
                    spellcheck="false"
                  />
                  <button type="button" class="absolute top-1/2 right-1.5 grid size-9 -translate-y-1/2 place-items-center rounded-lg text-faint hover:text-text" onclick={() => (showKey = !showKey)} aria-label={showKey ? 'Hide the key' : 'Show the key'}>
                    {#if showKey}<EyeOff size={16} />{:else}<Eye size={16} />{/if}
                  </button>
                </div>
              {:else}
                <p class="text-[13.5px] leading-relaxed text-muted">
                  Free and private: the AI runs on the I.R.I.S. computer itself. It needs a strong graphics card, and small models are weaker at real work.
                  Start Ollama there first ({@render out('https://ollama.com/download', 'get it')}).
                </p>
              {/if}
              {#if problem}<p class="mt-3 text-[13px] leading-relaxed text-danger" role="alert">{problem}</p>{/if}
              <button class="btn-primary mt-4 w-full py-3! text-[14.5px]!" type="submit" disabled={checking || (!!service.keys && !key.trim())}>
                {#if checking}<LoaderCircle size={16} class="animate-spin" /> Checking…{:else}Connect{/if}
              </button>
              {#if replacing}<button type="button" class="btn-ghost mt-2 w-full" onclick={() => { replacing = false; problem = ''; }}>Keep {current?.name}</button>{/if}
            </form>
            <p class="mt-4 text-[12px] leading-relaxed text-faint">
              {#if service.keys}The key stays on your I.R.I.S. computer.{/if} A service that isn't here? Skip this and add it in Settings → Models & providers.
            </p>
          {/if}
        {:else}
          <h1 id="setup-title" class="text-[25px] leading-tight font-semibold tracking-tight">Two quick choices</h1>
          <p class="mt-2 text-[14px] leading-relaxed text-muted">You can change both any time in Settings.</p>

          <h2 class="label mt-6" id="s-auto">How much may agents do on their own?</h2>
          <div class="space-y-2" role="radiogroup" aria-labelledby="s-auto">
            {#each modes as m (m.id)}
              <button
                role="radio"
                aria-checked={auto === m.id}
                class="choice flex w-full items-center gap-3 rounded-xl border px-4 py-3 text-left {auto === m.id ? 'border-accent bg-accent-soft' : 'border-line-strong hover:bg-hover'}"
                onclick={() => (auto = m.id)}
              >
                <m.icon size={18} class="shrink-0 {auto === m.id ? 'text-accent-hi' : 'text-faint'}" />
                <span class="min-w-0 flex-1">
                  <span class="block text-[14px] font-medium">{m.title}{#if m.id === 'careful'}<span class="ml-2 text-[11.5px] font-normal text-accent-hi">Recommended</span>{/if}</span>
                  <span class="block text-[12.5px] leading-snug text-faint">{m.text}</span>
                </span>
              </button>
            {/each}
          </div>
          <p class="hint">Payments, passwords and wiping disks always ask.</p>

          <h2 class="label mt-6" id="s-keep">Keep nightly backups for</h2>
          <div class="segmented flex! w-full" use:glide role="radiogroup" aria-labelledby="s-keep">
            {#each [{ id: 'week', label: 'A week' }, { id: 'month', label: 'A month' }, { id: 'year', label: 'A year' }] as const as k (k.id)}
              <button role="radio" aria-checked={keep === k.id} class="flex-1 py-2! text-[13px]! {keep === k.id ? 'on' : ''}" onclick={() => (keep = k.id)}>{k.label}</button>
            {/each}
          </div>
          <p class="hint">Your chats, agents and memory, saved on the I.R.I.S. computer. Even a year stays small.</p>

          <button class="btn-primary mt-7 w-full py-3! text-[14.5px]!" onclick={() => finish()} disabled={finishing}>
            {#if finishing}<LoaderCircle size={16} class="animate-spin" />{/if} {connected ? 'Start using I.R.I.S.' : 'Finish'}
          </button>
        {/if}
      </section>
    {/key}

    <div class="mt-8 flex justify-center gap-1.5" role="img" aria-label="Step {step + 1} of 3: {titles[step]}">
      {#each titles as t, i (t)}<span class="h-1.5 rounded-full transition-all duration-300 {i === step ? 'w-6 bg-accent' : i < step ? 'w-1.5 bg-accent/50' : 'w-1.5 bg-line-strong'}"></span>{/each}
    </div>
  </div>
</div>

<style>
  .num {
    display: grid;
    place-items: center;
    width: 22px;
    height: 22px;
    flex-shrink: 0;
    border-radius: 999px;
    background: var(--c-hover);
    color: var(--c-text);
    font-size: 11.5px;
    font-weight: 600;
  }
  /* A soft light behind the first words. It doesn't move, so it costs nothing. */
  .glow {
    position: absolute;
    inset: 0 0 auto;
    height: 60vh;
    pointer-events: none;
    background: radial-gradient(60% 70% at 50% 0%, var(--c-accent-soft), transparent 70%);
  }
</style>
