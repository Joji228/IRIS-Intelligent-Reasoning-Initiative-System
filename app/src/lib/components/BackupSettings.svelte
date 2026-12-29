<script lang="ts">
  // Settings → Backups & undo: how far back the daily backups go, making one now, putting one
  // back, a second folder; and what agents changed lately, with Undo.
  import { ArchiveRestore, CalendarClock, FilePen, LoaderCircle, Redo2, Undo2, Brain, BookOpen, Settings2, TriangleAlert } from '@lucide/svelte';
  import { app } from '../app.svelte';
  import { glide } from '../motion';
  import { clockTime, dayLabel, newDay, relativeTime } from '../time';
  import { fileSize } from '../format';
  import { type Backup, type BackupStatus, type Change } from '../types';
  import SettingRow from './SettingRow.svelte';

  let status = $state<BackupStatus | null>(null);
  let changes = $state<Change[]>([]);
  let folder = $state('');
  let saving = $state(false);
  let making = $state(false);
  let all = $state(false);
  // Putting one back is asked twice: the first click opens the explanation.
  let picked = $state<Backup | null>(null);
  let restoring = $state(false);

  const kinds: Record<Backup['kind'], string> = {
    auto: 'daily',
    manual: 'made by you',
    safety: 'before a restore',
    upgrade: 'before an update',
  };
  const icons = { file: FilePen, memory: Brain, skill: BookOpen, setting: Settings2, routine: CalendarClock };
  const shown = $derived(all ? (status?.list ?? []) : (status?.list ?? []).slice(0, 5));

  function take(s: BackupStatus) {
    // (Not while the user is typing another folder.)
    if (!status || folder === status.copy_to) folder = s.copy_to;
    status = s;
    app.backupsChosen = s.chosen;
  }
  async function load() {
    if (!app.api) return;
    try {
      take(await app.api.backups());
    } catch (e) {
      app.error(e);
    }
  }
  $effect(() => {
    void app.backupsVersion;
    void load();
  });
  $effect(() => {
    void app.changesVersion;
    app.api?.changes().then((c) => (changes = c), () => {});
  });

  async function save(update: { keep?: BackupStatus['keep']; copy_to?: string }) {
    if (!app.api) return;
    saving = true;
    try {
      const s = await app.api.putBackupSettings(update);
      if (update.copy_to !== undefined) folder = s.copy_to;
      take(s);
    } catch (e) {
      app.error(e);
    } finally {
      saving = false;
    }
  }
  async function make() {
    if (!app.api) return;
    making = true;
    try {
      take(await app.api.makeBackup());
      app.toast('Backup made and checked');
    } catch (e) {
      app.error(e);
    } finally {
      making = false;
    }
  }
  async function restore() {
    if (!app.api || !picked) return;
    restoring = true;
    try {
      await app.api.restoreBackup(picked.id);
      app.toast(`Everything is back to ${when(picked)}`);
      picked = null;
    } catch (e) {
      app.error(e);
    } finally {
      restoring = false;
      void load();
    }
  }
  const when = (b: Backup) => `${dayLabel(b.created_at)}, ${clockTime(b.created_at)}`;
  const count = (n: number, one: string) => `${n} ${one}${n === 1 ? '' : 's'}`;
</script>

<h3 class="text-[15px] font-semibold">Backups</h3>
<p class="mb-3 text-[12.5px] text-faint">Every night I.R.I.S. saves your chats, agents, memory, skills and settings, and checks the copy.</p>

{#if status}
  {#if status.error || status.copy_error}
    <div class="mb-3 flex items-start gap-2 rounded-xl border border-danger/25 bg-danger-soft/40 px-3.5 py-2.5 text-[12.5px]">
      <TriangleAlert size={14} class="mt-0.5 shrink-0 text-danger" />
      {status.error ? `The last backup failed: ${status.error}` : `The backup is fine, but the second copy failed: ${status.copy_error}`}
    </div>
  {/if}
  <div class="rows">
    <SettingRow title="Keep backups for" hint="Older ones are thinned out: the last days, then one a week, then one a month." wide>
      <div class="segmented max-sm:self-start" use:glide role="radiogroup" aria-label="Keep backups for">
        {#each [['week', 'A week'], ['month', 'A month'], ['year', 'A year'], ['off', 'Off']] as const as [id, label] (id)}
          <button role="radio" aria-checked={status.keep === id} class={status.keep === id ? 'on' : ''} disabled={saving} onclick={() => save({ keep: id })}>{label}</button>
        {/each}
      </div>
    </SettingRow>
    <SettingRow
      title={status.list.length ? `Last backup: ${relativeTime(status.list[0].created_at).replace('Yesterday', 'yesterday')}` : 'No backup yet'}
      hint={[status.next ? `Next one ${newDay(status.next, Date.now()) ? 'tomorrow' : 'today'} at ${clockTime(status.next)}` : 'Daily backups are off', `${fileSize(status.bytes)} in all`].join(' · ')}
    >
      <button class="btn-outline shrink-0" disabled={making || status.running} onclick={make}>
        {#if making || status.running}<LoaderCircle size={14} class="animate-spin" />{/if} Back up now
      </button>
    </SettingRow>
  </div>

  {#if picked}
    <div class="mt-3 rounded-xl border border-warn/40 bg-warn/10 p-4 text-[13px]">
      <div class="font-semibold">Go back to {when(picked)}?</div>
      <p class="mt-1.5 text-muted">
        Chats, agents, memory, skills, routines and settings become what they were then. Anything newer goes away. Agents that are working are stopped.
      </p>
      <p class="mt-1.5 text-muted">
        First I.R.I.S. makes a backup of how things are now, so you can come back. Your devices, API keys, saved logins and the files in agents' folders stay as they are.
      </p>
      <div class="mt-3 flex gap-2">
        <button class="btn-primary" disabled={restoring} onclick={restore}>
          {#if restoring}<LoaderCircle size={14} class="animate-spin" /> Restoring…{:else}Yes, restore it{/if}
        </button>
        <button class="btn-ghost" disabled={restoring} onclick={() => (picked = null)}>Cancel</button>
      </div>
    </div>
  {/if}

  {#if status.list.length}
    <div class="rows mt-3">
      {#each shown as b (b.id)}
        <div class="flex items-center gap-3 px-4 py-2.5">
          <div class="min-w-0 flex-1">
            <div class="truncate text-[13px] font-medium">{when(b)}</div>
            <div class="truncate text-[12px] text-faint">
              {[kinds[b.kind], count(b.messages, 'message'), fileSize(b.bytes), !b.here ? 'only in the second folder' : b.copied ? 'two copies' : ''].filter(Boolean).join(' · ')}
            </div>
          </div>
          <button class="btn-ghost h-8! shrink-0 px-2.5! text-[12.5px]!" disabled={restoring} onclick={() => (picked = b)}><ArchiveRestore size={14} /> Restore</button>
        </div>
      {/each}
    </div>
    {#if status.list.length > 5}
      <button class="mt-2 text-[12.5px] text-accent-hi hover:underline" onclick={() => (all = !all)}>{all ? 'Show fewer' : `Show all ${status.list.length}`}</button>
    {/if}
  {/if}

  <div class="mt-3 rounded-xl border border-line bg-surface p-4">
    <label class="text-[13.5px] font-medium" for="backup-folder">A second copy</label>
    <p class="mt-0.5 mb-2.5 text-[12px] leading-snug text-faint">
      Backups on the server's own disk are lost if that disk dies. Name a folder on another drive of the server and each backup is copied there too.
      Chats in it can be read by anyone who can open the folder.
    </p>
    <div class="flex gap-2">
      <input id="backup-folder" class="input font-mono text-[13px]" bind:value={folder} placeholder="D:\IRIS backups" spellcheck="false" />
      {#if folder.trim() !== status.copy_to}
        <button class="btn-primary shrink-0" disabled={saving} onclick={() => save({ copy_to: folder })}>Save</button>
      {:else if status.copy_to}
        <button class="btn-outline shrink-0" disabled={saving} onclick={() => save({ copy_to: '' })}>Turn off</button>
      {/if}
    </div>
  </div>
  <p class="hint">
    Not in the backups, for safety: API keys, saved logins, connected services and which devices may sign in. On this server they stay in place; on a new one you enter them again.
    The files in agents' own folders aren't in them either. Chats you delete stay in older backups until those are gone.
  </p>
{:else}
  <div class="py-6 text-center text-faint"><LoaderCircle size={18} class="mx-auto animate-spin" /></div>
{/if}

<h3 class="mt-8 text-[15px] font-semibold" id="settings-undo">Undo</h3>
<p class="mb-3 text-[12.5px] text-faint">
  What agents changed in the last 30 days, and what you changed in their memory: files in their folders, memory, skills, settings and routines. Commands, sent messages and what they did on websites can't be undone.
</p>
{#if changes.length}
  <div class="rows">
    {#each changes as c (c.id)}
      {@const Icon = icons[c.kind] ?? FilePen}
      <div class="flex items-center gap-3 px-4 py-2.5">
        <Icon size={15} class="shrink-0 text-faint" />
        <div class="min-w-0 flex-1">
          <div class="truncate text-[13px] {c.undone ? 'text-faint line-through' : ''}">{c.title}</div>
          <div class="truncate text-[12px] text-faint">{c.agent_id ? (app.agent(c.agent_id)?.name ?? 'removed agent') : 'You'} · {relativeTime(c.created_at)}{c.undone ? ' · undone' : ''}</div>
        </div>
        <button class="btn-ghost h-8! shrink-0 px-2.5! text-[12.5px]!" disabled={app.undoing === c.id} onclick={() => app.undo(c.id, c.undone)}>
          {#if c.undone}<Redo2 size={14} /> Put back{:else}<Undo2 size={14} /> Undo{/if}{app.undoAnyway === c.id ? ' anyway' : ''}
        </button>
      </div>
    {/each}
  </div>
{:else}
  <div class="rounded-xl border border-line px-4 py-5 text-center text-[12.5px] text-faint">Nothing to undo.</div>
{/if}
