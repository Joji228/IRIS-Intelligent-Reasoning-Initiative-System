<script lang="ts">
  import { openUrl } from '@tauri-apps/plugin-opener';
  import { inDesktopApp } from '../connection';
  import { mend } from '../flow';
  import { markdownBlocks, renderMarkdown } from '../markdown';
  import { splitVisuals } from '../visual';
  import Visual from './Visual.svelte';

  let { text, live = false }: { text: string; /** Still being written. */ live?: boolean } = $props();
  // ```visual blocks become cards; the rest is Markdown. Most replies are one part.
  // Each block of it is rendered once: while a reply is written only its last block changes,
  // so what is above keeps its place, its selection and its scrolled code.
  let rendered = new Map<string, string>();
  const parts = $derived.by(() => {
    const kept = new Map<string, string>();
    const html = (raw: string) => {
      const done = kept.get(raw) ?? rendered.get(raw) ?? renderMarkdown(raw);
      kept.set(raw, done);
      return done;
    };
    const segments = splitVisuals(text);
    const out = segments.map((p, i) => {
      if (p.kind !== 'md') return p;
      const blocks = markdownBlocks(p.text);
      if (live && i === segments.length - 1 && blocks.length) blocks.push(mend(blocks.pop()!));
      return { kind: p.kind, blocks: blocks.map(html) };
    });
    rendered = kept;
    return out;
  });

  // Copy buttons in code blocks, and links that open in the real browser
  // instead of navigating the app window.
  async function onclick(e: MouseEvent) {
    const target = e.target as HTMLElement;
    const copy = target.closest('[data-copy]') as HTMLButtonElement | null;
    if (copy) {
      const code = copy.closest('.codeblock')?.querySelector('pre')?.textContent ?? '';
      await navigator.clipboard.writeText(code);
      copy.textContent = 'Copied';
      setTimeout(() => (copy.textContent = 'Copy'), 1500);
      return;
    }
    const link = target.closest('a') as HTMLAnchorElement | null;
    if (link?.href) {
      e.preventDefault();
      if (!/^https?:/i.test(link.href)) return;
      if (inDesktopApp) await openUrl(link.href);
      else window.open(link.href, '_blank', 'noopener');
    }
  }
</script>

<!-- svelte-ignore a11y_click_events_have_key_events, a11y_no_static_element_interactions -->
<div class="md selectable {live ? 'live' : ''}" {onclick}>
  {#each parts as part, i (i)}
    {#if part.kind === 'md'}
      {#each part.blocks as block, b (b)}{@html block}{/each}
    {:else}
      {#key part.closed ? part.html : ''}
        <Visual title={part.title} html={part.html} closed={part.closed} />
      {/key}
    {/if}
  {/each}
</div>
