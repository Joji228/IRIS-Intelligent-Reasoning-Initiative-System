<script lang="ts">
  let { on, label, onclick, disabled = false }: { on: boolean; label: string; onclick: () => void; disabled?: boolean } = $props();
</script>

<button class="flex h-5 w-9 shrink-0 items-center rounded-full p-0.5 transition disabled:opacity-60 {on ? 'bg-accent' : 'bg-line-strong'}" {onclick} {disabled} role="switch" aria-checked={on} aria-label={label}>
  <span class="size-4 rounded-full bg-white transition {on ? 'translate-x-4' : ''}"></span>
</button>
