<script lang="ts">
  // The user's latest message, being changed: sending it answers it again.
  import { onMount } from 'svelte';
  import { app } from '../app.svelte';

  let { text, warn = false, onsend, oncancel }: {
    text: string;
    /** The reply it had did something that stays done. */
    warn?: boolean;
    onsend: (text: string) => Promise<boolean>;
    oncancel: () => void;
  } = $props();

  // svelte-ignore state_referenced_locally
  let draft = $state(text);
  let sending = $state(false);
  let box = $state<HTMLTextAreaElement>();
  const ready = $derived(!!draft.trim() && draft.trim() !== text.trim() && !sending && app.conn === 'online');

  function fit() {
    if (!box) return;
    box.style.height = 'auto';
    box.style.height = `${Math.min(box.scrollHeight, 320)}px`;
  }
  onMount(() => {
    fit();
    box?.focus({ preventScroll: true });
    box?.setSelectionRange(draft.length, draft.length);
  });

  async function send() {
    if (!ready) return;
    sending = true;
    if (!(await onsend(draft.trim()))) sending = false;
  }

  function onkeydown(e: KeyboardEvent) {
    if (e.isComposing) return;
    if (e.key === 'Escape') {
      e.preventDefault();
      oncancel();
    } else if (e.key === 'Enter' && !e.shiftKey) {
      e.preventDefault();
      void send();
    }
  }
</script>

<div class="ml-auto w-full max-w-[80%] rounded-[20px] border border-line-strong bg-surface p-2 max-md:max-w-full">
  <textarea
    bind:this={box}
    bind:value={draft}
    oninput={fit}
    {onkeydown}
    rows="1"
    disabled={sending}
    aria-label="Edit your message"
    class="block w-full resize-none bg-transparent px-2 pt-1 text-[14.5px] leading-relaxed outline-none scroll-thin max-md:text-[16px]"
  ></textarea>
  <div class="mt-1.5 flex items-center justify-end gap-1.5">
    {#if warn}<span class="mr-auto min-w-0 px-2 text-[11.5px] leading-snug text-faint">What the agent already did stays done.</span>{/if}
    <button class="btn-ghost shrink-0" onclick={oncancel} disabled={sending}>Cancel</button>
    <button class="btn-primary shrink-0" onclick={send} disabled={!ready}>{sending ? 'Sending…' : 'Send'}</button>
  </div>
</div>
