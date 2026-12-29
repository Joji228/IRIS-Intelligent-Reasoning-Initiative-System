<script lang="ts">
  // Asked once, on the first start (or the first one after the update that brought backups):
  // how far back should the daily backups go? Closing it keeps a week.
  import { ArchiveRestore, LoaderCircle } from '@lucide/svelte';
  import { app } from '../app.svelte';
  import Modal from './Modal.svelte';

  const choices = [
    { id: 'week', label: 'A week', hint: 'The last 7 days' },
    { id: 'month', label: 'A month', hint: 'The last 7 days, then one a week' },
    { id: 'year', label: 'A year', hint: 'The same, then one a month. Still small on the disk' },
  ] as const;
  let saving = $state<string | null>(null);

  async function choose(keep: 'week' | 'month' | 'year') {
    if (saving || !app.api) return;
    saving = keep;
    try {
      await app.api.putBackupSettings({ keep });
      app.backupsChosen = true;
      app.toast(`Daily backups: kept for a ${keep}`);
    } catch (e) {
      app.error(e);
      app.backupsChosen = true; // asked again on the next start
    } finally {
      saving = null;
    }
  }
</script>

<Modal title="How long should backups be kept?" onclose={() => choose('week')} width={460}>
  <div class="px-4 py-5 md:px-6">
    <div class="mb-4 flex items-start gap-3 text-[13px] text-muted">
      <ArchiveRestore size={18} class="mt-0.5 shrink-0 text-accent-hi" />
      <p>I.R.I.S. saves your chats, agents, memory and settings every night, so you can go back if something goes wrong. How far back?</p>
    </div>
    <div class="space-y-2">
      {#each choices as c (c.id)}
        <button
          class="flex w-full items-center gap-3 rounded-xl border border-line-strong bg-surface px-4 py-3 text-left transition hover:bg-elevated"
          disabled={!!saving}
          onclick={() => choose(c.id)}
        >
          <span class="min-w-0 flex-1">
            <span class="block text-[14px] font-medium">{c.label}</span>
            <span class="block text-[12.5px] text-faint">{c.hint}</span>
          </span>
          {#if saving === c.id}<LoaderCircle size={15} class="animate-spin text-faint" />{/if}
        </button>
      {/each}
    </div>
    <p class="mt-3 text-[12px] text-faint">You can change it any time in Settings → Backups & undo. API keys and saved logins are never in a backup.</p>
  </div>
</Modal>
