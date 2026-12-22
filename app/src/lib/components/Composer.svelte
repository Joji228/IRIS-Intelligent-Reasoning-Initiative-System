<script lang="ts">
  import { tick } from 'svelte';
  import { Archive, ArrowUp, FileText, LoaderCircle, Mic, Paperclip, Plus, Square, Telescope, X } from '@lucide/svelte';
  import { pop } from '../motion';
  import { app } from '../app.svelte';
  import { inWebLink } from '../connection';
  import { draftFor, putBack } from '../drafts.svelte';
  import { tip } from '../tooltip';
  import { voice } from '../voice.svelte';

  // The message box: one rounded pill (add, text, mic, send).
  // Thinking and approvals live in the chat's header.
  let {
    agentId,
    placeholder,
    running,
    disabled = false,
    onsend,
  }: {
    agentId: string;
    placeholder: string;
    running: boolean;
    disabled?: boolean;
    /** Sends somewhere else than the open chat (Home: to Iris). */
    onsend?: (text: string, files: File[]) => Promise<boolean | undefined>;
  } = $props();

  // What's typed and attached belongs to the agent, not to this box (lib/drafts.svelte.ts).
  // Anything that finishes later holds on to the draft it started with, since the user
  // may have moved on to another agent by then.
  const draft = $derived(draftFor(agentId));
  // A long placeholder ("Message Server Sentinel…") would wrap and be cut off in a narrow box:
  // there it becomes just "Message…" (about 8px per character at this size).
  let boxWidth = $state(0);
  const shownPlaceholder = $derived(boxWidth && placeholder.length * 8 > boxWidth - 12 ? 'Message…' : placeholder);
  let input: HTMLTextAreaElement;
  // Deep research for the next message: the agent reads many sources and
  // writes a cited report. Matches the engine's chat::RESEARCH_PREFIX.
  const RESEARCH_PREFIX = '[Deep research]';

  $effect(() => {
    if (app.api && voice.available === null && voice.canRecord) {
      app.api.voice().then((s) => (voice.available = s.available)).catch(() => (voice.available = false));
    }
  });

  async function mic() {
    if (voice.transcribing) return;
    if (!voice.recording) {
      try {
        await voice.start();
      } catch {
        app.toast('The microphone is not available here', 'error');
      }
      return;
    }
    if (!app.api) return voice.cancel();
    const d = draft;
    try {
      const said = await voice.finish(app.api);
      if (said) {
        d.text = d.text.trim() ? `${d.text.trimEnd()} ${said}` : said;
        d.dictated = true;
        queueMicrotask(() => {
          autosize();
          input?.focus();
        });
      }
    } catch (e) {
      app.error(e);
    }
  }
  let picker = $state<HTMLInputElement>();
  // The + menu: attach, or make the next message a deep research.
  let adding = $state(false);
  let addMenu = $state<HTMLDivElement>();
  // Through the relay a file grows to about 1.8x its size and the relay drops
  // frames over 32 MB, so files that big would vanish without a word: say so up front.
  const MAX_MB = inWebLink ? 16 : 20;
  const MAX_FILE = MAX_MB * 1024 * 1024;
  const ACCEPT =
    'image/png,image/jpeg,image/gif,image/webp,.txt,.md,.csv,.tsv,.json,.xml,.yaml,.yml,.toml,.ini,.log,.html,.htm,.css,.js,.ts,.py,.rs,.ps1,.sh,.bat,.sql,.pdf';

  function addFiles(list: FileList | File[] | null) {
    for (const f of Array.from(list ?? [])) {
      if (f.size > MAX_FILE) app.toast(`${f.name} is larger than ${MAX_MB} MB`, 'error');
      else if (draft.files.length < 10) draft.files.push(f);
    }
    input?.focus();
  }

  // Pasting a screenshot attaches it.
  function onpaste(e: ClipboardEvent) {
    const pasted = Array.from(e.clipboardData?.files ?? []);
    if (pasted.length) {
      e.preventDefault();
      addFiles(pasted.map((f, i) => (f.name && f.name !== 'image.png' ? f : new File([f], `pasted-${Date.now()}-${i}.png`, { type: f.type }))));
    }
  }

  function ondrop(e: DragEvent) {
    if (e.dataTransfer?.files.length) {
      e.preventDefault();
      addFiles(e.dataTransfer.files);
    }
  }

  let previews = $state.raw<(string | null)[]>([]);
  $effect(() => {
    const urls = draft.files.map((f) => (f.type.startsWith('image/') ? URL.createObjectURL(f) : null));
    previews = urls;
    return () => urls.forEach((u) => u && URL.revokeObjectURL(u));
  });

  export function focus() {
    input?.focus();
  }

  export function fill(value: string) {
    draft.text = value;
    queueMicrotask(() => {
      autosize();
      input?.focus();
    });
  }

  function autosize() {
    if (!input) return;
    input.style.height = 'auto';
    input.style.height = `${Math.min(input.scrollHeight, 240)}px`;
  }

  // The box fits the text of whichever agent is open.
  $effect(() => {
    void draft;
    tick().then(autosize);
  });

  // Slash commands: typed in the box, run by the app instead of being sent.
  const COMMANDS = [{ name: '/compact', hint: 'Summarize older messages now, to free up context', icon: Archive }];
  const suggestions = $derived(
    draft.text.startsWith('/') && !/\s/.test(draft.text.trim()) ? COMMANDS.filter((c) => c.name.startsWith(draft.text.trim().toLowerCase())) : [],
  );
  let picked = $state(0);
  $effect(() => {
    if (picked >= suggestions.length) picked = 0;
  });

  function runCommand(name: string) {
    draft.text = '';
    queueMicrotask(autosize);
    if (name === '/compact') void app.compactChat(agentId);
  }

  async function submit() {
    const d = draft;
    const value = d.text.trim();
    if ((!value && d.files.length === 0) || disabled) return;
    const command = COMMANDS.find((c) => c.name === value.toLowerCase());
    if (command && d.files.length === 0) {
      runCommand(command.name);
      return;
    }
    const sending = [...d.files];
    const deep = d.research && !!value;
    if (voice.recording) voice.cancel();
    voice.autoSpeak = d.dictated;
    d.dictated = false;
    d.text = '';
    d.files = [];
    d.research = false;
    queueMicrotask(autosize);
    const ok = await (onsend ?? app.send.bind(app))(deep ? `${RESEARCH_PREFIX} ${value}` : value, sending);
    if (!ok) {
      // keep what the user typed and attached if sending failed
      putBack(d, value, sending, deep);
      tick().then(autosize);
    }
  }

  function onkeydown(e: KeyboardEvent) {
    if (suggestions.length && !e.isComposing) {
      if (e.key === 'ArrowDown' || e.key === 'ArrowUp') {
        e.preventDefault();
        picked = (picked + (e.key === 'ArrowDown' ? 1 : suggestions.length - 1)) % suggestions.length;
        return;
      }
      if (e.key === 'Tab' || (e.key === 'Enter' && !e.shiftKey)) {
        e.preventDefault();
        runCommand(suggestions[picked].name);
        return;
      }
    }
    if (e.key === 'Enter' && !e.shiftKey && !e.isComposing) {
      e.preventDefault();
      submit();
    }
  }
</script>

<svelte:window
  onpointerdown={(e) => adding && !addMenu?.contains(e.target as Node) && (adding = false)}
  onkeydown={(e) => e.key === 'Escape' && (adding = false)}
/>

<!-- svelte-ignore a11y_no_static_element_interactions -->
<div
  class="group relative rounded-[26px] border border-line-strong bg-surface transition focus-within:border-faint/50"
  {ondrop}
  ondragover={(e) => e.preventDefault()}
>
  {#if suggestions.length}
    <!-- Slash commands (Enter or Tab runs the highlighted one) -->
    <div class="absolute right-3 bottom-full left-3 mb-2 overflow-hidden rounded-2xl border border-line-strong bg-elevated p-1 shadow-[var(--shadow-pop)]" transition:pop={{ from: 'bottom' }} role="listbox">
      {#each suggestions as c, i (c.name)}
        <button
          class="flex w-full items-center gap-2.5 rounded-xl px-3 py-2 text-left {i === picked ? 'bg-hover' : 'hover:bg-hover/60'}"
          role="option"
          aria-selected={i === picked}
          onmousedown={(e) => e.preventDefault()}
          onclick={() => runCommand(c.name)}
        >
          <c.icon size={15} class="shrink-0 text-accent-hi" />
          <span class="font-mono text-[13px] text-text">{c.name}</span>
          <span class="min-w-0 truncate text-[12px] text-faint">{c.hint}</span>
        </button>
      {/each}
    </div>
  {/if}
  {#if draft.files.length}
    <div class="flex flex-wrap gap-2 px-3 pt-3">
      {#each draft.files as f, i (i)}
        <div class="group/chip relative flex items-center gap-2 rounded-xl border border-line bg-elevated py-1.5 pr-7 pl-1.5 text-[12px]">
          {#if previews[i]}
            <img src={previews[i]} alt="" class="h-9 w-9 rounded-lg object-cover" />
          {:else}
            <span class="flex h-9 w-9 items-center justify-center rounded-lg bg-accent-soft text-accent-hi"><FileText size={16} /></span>
          {/if}
          <span class="max-w-40 truncate">{f.name}</span>
          <button
            class="absolute top-1 right-1 rounded-md p-0.5 text-faint hover:bg-hover hover:text-text"
            onclick={() => draft.files.splice(i, 1)}
            aria-label="Remove {f.name}"
          >
            <X size={12} />
          </button>
        </div>
      {/each}
    </div>
  {/if}
  <div class="flex items-end gap-1 p-1.5">
    <input
      bind:this={picker}
      type="file"
      multiple
      accept={ACCEPT}
      class="hidden"
      onchange={(e) => {
        addFiles((e.currentTarget as HTMLInputElement).files);
        (e.currentTarget as HTMLInputElement).value = '';
      }}
    />
    <div class="relative shrink-0" bind:this={addMenu}>
      <button
        class="grid size-9 place-items-center rounded-full transition hover:bg-hover hover:text-text {adding ? 'bg-hover text-text' : 'text-muted'}"
        onclick={() => (adding = !adding)}
        {disabled}
        use:tip={adding ? '' : 'Attach files, deep research'}
        data-tip-side="top"
        aria-label="Add"
        aria-expanded={adding}
      >
        <Plus size={19} class="transition-transform {adding ? 'rotate-45' : ''}" />
      </button>
      {#if adding}
        <div class="absolute bottom-full left-0 z-20 mb-2 w-72 rounded-2xl border border-line-strong bg-elevated p-1.5 shadow-[var(--shadow-pop)]" transition:pop={{ from: 'bottom left' }} role="menu">
          {@render addItem(Paperclip, 'Photos or files', 'You can also paste or drop them', () => picker?.click())}
          {@render addItem(Telescope, 'Deep research', 'Reads many sources, writes a cited report; slower', () => {
            draft.research = true;
            input?.focus();
          })}
        </div>
      {/if}
    </div>
    {#if draft.research}
      <button
        class="flex h-9 shrink-0 items-center gap-1.5 rounded-full bg-accent-soft px-3 text-[12.5px] font-medium text-accent-hi transition hover:opacity-80"
        onclick={() => (draft.research = false)}
        use:tip={'Deep research for the next message · click to turn off'}
        data-tip-side="top"
        aria-label="Turn off deep research"
      >
        <Telescope size={14} /><span class="max-sm:hidden">Research</span><X size={12} />
      </button>
    {/if}
    <textarea
      bind:this={input}
      bind:value={draft.text}
      oninput={autosize}
      {onkeydown}
      {onpaste}
      rows="1"
      placeholder={shownPlaceholder}
      bind:clientWidth={boxWidth}
      disabled={disabled}
      class="block max-h-60 min-h-9 min-w-0 flex-1 resize-none bg-transparent px-1.5 py-[7px] text-[14.5px] leading-[22px] text-text placeholder:text-faint focus:outline-none scroll-thin"
    ></textarea>
    {#if voice.available && voice.canRecord}
      <button
        class="flex h-9 w-9 shrink-0 items-center justify-center rounded-full transition {voice.recording
          ? 'animate-pulse bg-danger-soft text-danger'
          : 'text-muted hover:bg-hover hover:text-text'}"
        onclick={mic}
        {disabled}
        use:tip={voice.recording ? 'Stop and turn it into text' : voice.transcribing ? 'Turning it into text…' : 'Speak (the reply is read aloud)'}
        data-tip-side="top"
        aria-pressed={voice.recording}
        aria-label={voice.recording ? 'Stop recording' : 'Speak'}
      >
        {#if voice.transcribing}<LoaderCircle size={16} class="animate-spin" />{:else if voice.recording}<Square size={12} fill="currentColor" />{:else}<Mic size={17} />{/if}
      </button>
    {/if}
    {#if running && !draft.text.trim() && draft.files.length === 0}
      <button
        class="flex h-9 w-9 shrink-0 items-center justify-center rounded-full bg-text text-bg transition hover:opacity-85"
        onclick={() => app.stop()}
        use:tip={'Stop'}
        data-tip-side="top"
        aria-label="Stop"
      >
        <Square size={13} fill="currentColor" />
      </button>
    {:else}
      <button
        class="flex h-9 w-9 shrink-0 items-center justify-center rounded-full transition {(draft.text.trim() || draft.files.length) && !disabled
          ? 'bg-text text-bg hover:opacity-85'
          : 'bg-hover text-faint'}"
        onclick={submit}
        disabled={(!draft.text.trim() && draft.files.length === 0) || disabled}
        use:tip={running ? 'Queue: sends when the current reply ends' : 'Send'}
        data-tip-side="top"
        aria-label="Send"
      >
        <ArrowUp size={18} strokeWidth={2.4} />
      </button>
    {/if}
  </div>
</div>

{#snippet addItem(Icon: typeof Plus, name: string, hint: string, action: () => void)}
  <button
    class="flex w-full items-center gap-3 rounded-xl px-3 py-2 text-left transition hover:bg-hover"
    role="menuitem"
    onclick={() => {
      adding = false;
      action();
    }}
  >
    <Icon size={16} class="shrink-0 text-muted" />
    <span class="min-w-0"><span class="block text-[13px]">{name}</span><span class="block text-[11.5px] text-faint">{hint}</span></span>
  </button>
{/snippet}
